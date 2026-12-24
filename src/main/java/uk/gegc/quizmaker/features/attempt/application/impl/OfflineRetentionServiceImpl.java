package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.AttemptLifecycleService;
import uk.gegc.quizmaker.features.attempt.application.OfflineRestoreControl;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionAuthority;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionAuthority.Grant;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionAuthority.Operation;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionAuthority.Protection;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionService;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageStore;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcOfflineRetentionRepository;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcOfflineRetentionRepository.PackageState;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcOfflineRetentionRepository.SecurityEvent;

import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.require;

@Service
public class OfflineRetentionServiceImpl implements OfflineRetentionService {
    private static final Duration METADATA_RETENTION = Duration.ofDays(30);
    private static final Duration SECURITY_RETENTION = Duration.ofDays(90);
    private static final int MAX_PAGE = 100;
    private final JdbcOfflineRetentionRepository store;
    private final OfflinePackageStore packages;
    private final AttemptLifecycleService lifecycle;
    private final Optional<OfflineRetentionAuthority> authority;
    private final Optional<OfflineRestoreControl> restore;
    private final OfflineRetentionGuard guard;
    private final ExecutionAuditService audit;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate tx;

    public OfflineRetentionServiceImpl(JdbcOfflineRetentionRepository store, OfflinePackageStore packages,
            AttemptLifecycleService lifecycle, Optional<OfflineRetentionAuthority> authority,
            Optional<OfflineRestoreControl> restore, OfflineRetentionGuard guard, ExecutionAuditService audit,
            Clock clock, MeterRegistry metrics, PlatformTransactionManager manager) {
        this.store = store;
        this.packages = packages;
        this.lifecycle = lifecycle;
        this.authority = authority;
        this.restore = restore;
        this.guard = guard;
        this.audit = audit;
        this.clock = clock;
        this.metrics = metrics;
        tx = AttemptTransactions.readCommitted(manager);
    }

    @Override
    public Preview preview(Scope scope, UUID packageId, UUID afterEvent, int limit) {
        validate(scope);
        require(packageId != null && limit > 0 && limit <= MAX_PAGE, INVALID);
        return execute(() -> {
            if (!authorizedPractice(scope, Operation.PREVIEW)) return new Preview(List.of(), 1, null);
            var grant = grant(scope, Operation.PREVIEW, null);
            guard.requireReady(scope.attemptId(), scope.subjectId());
            if (!clear(grant)) return new Preview(List.of(), 1, null);
            var pkg = store.packageState(scope.attemptId());
            if (!bound(scope, packageId, pkg)) return new Preview(List.of(), 1, null);
            var eligible = new ArrayList<Target>();
            int pending = 0;
            Instant now = now();
            if (afterEvent == null && pkg.isPresent()) {
                var state = pkg.orElseThrow();
                Action action = state.payload() ? Action.EXPIRE_PAYLOAD : Action.REMOVE_METADATA;
                var target = new Target(packageId, state.version(), action, state.expires(), null);
                if (due(target, now)) {
                    if (supported(state) && clear(grant(scope, Operation.PREVIEW, target))) eligible.add(target);
                    else pending++;
                }
            }
            var events = store.events(packageId, afterEvent, limit + 1);
            for (var event : events.subList(0, Math.min(limit, events.size()))) {
                var target = new Target(packageId, event.version(), Action.REMOVE_SECURITY, event.at(), event.id());
                if (due(target, now)) {
                    if (known(event) && clear(grant(scope, Operation.PREVIEW, target))) eligible.add(target);
                    else pending++;
                }
            }
            return new Preview(eligible, pending, events.size() > limit ? events.get(limit).id() : null);
        });
    }

    @Override
    public Working remove(Command command) {
        require(command != null && command.id() != null, INVALID);
        validate(command.scope());
        var target = command.target();
        require(validTarget(target) && target.action() != Action.REVOKE, INVALID);
        var result = execute(() -> removeInTransaction(command));
        observe("working", result.outcome(), target);
        return result;
    }

    private Working removeInTransaction(Command command) {
        var scope = command.scope();
        var target = command.target();
        if (!authorizedPractice(scope, Operation.REMOVE)) return Working.unsuccessful(Outcome.PENDING);
        var grant = grant(scope, Operation.REMOVE, target);
        guard.requireReady(scope.attemptId(), scope.subjectId());
        if (grant.policyVersion() != POLICY_VERSION) return Working.unsuccessful(Outcome.PENDING);
        var prior = store.change(scope.attemptId(), command.id());
        if (prior.isPresent()) {
            var change = prior.orElseThrow();
            return change.command().equals(command) && change.actorId().equals(grant.actorId())
                    ? Working.applied(change.removedAt())
                    : Working.unsuccessful(Outcome.CONFLICT);
        }
        Instant at = now();
        var pkg = store.packageState(scope.attemptId());
        if (!clear(grant) || !due(target, at) || !bound(scope, target.packageId(), pkg)
                || !eligible(target, pkg) || !store.apply(scope, target, at)) {
            return Working.unsuccessful(Outcome.PENDING);
        }
        store.record(new Change(command, grant.actorId(), grant.policyVersion(), at));
        audit(command, grant, scope);
        return Working.applied(at);
    }

    @Override
    public Replay replay(Scope scope, long expectedPosition) {
        validate(scope);
        require(expectedPosition >= 0, INVALID);
        var result = execute(() -> replayInTransaction(scope, expectedPosition));
        observe("restore", result.outcome(), null);
        return result;
    }

    private Replay replayInTransaction(Scope scope, long expected) {
        if (!authorizedPractice(scope, Operation.REPLAY)) return pending(expected);
        var inventoryGrant = grant(scope, Operation.REPLAY, null);
        if (!canReplay(inventoryGrant)) return pending(expected);
        var window = guard.window(scope.attemptId(), scope.subjectId()).orElseThrow(
                () -> new OfflineContractException(UNAVAILABLE));
        require(scope.equals(window.scope()), DENIED);
        var binding = OfflineRetentionGuard.binding(window);
        var checkpoint = store.checkpoint(window.restoreId(), scope.attemptId());
        require(checkpoint.isEmpty() || binding.equals(checkpoint.orElseThrow().binding()), UNAVAILABLE);
        long position = checkpoint.map(JdbcOfflineRetentionRepository.Checkpoint::position).orElse(0L);
        require(position <= window.changes(), UNAVAILABLE);
        if (expected > position) return new Replay(Outcome.CONFLICT, position, false, null);
        if (expected == window.changes()) {
            if (checkpoint.isEmpty()) store.saveCheckpoint(window.restoreId(), scope.attemptId(), binding, position);
            return new Replay(Outcome.APPLIED, position, true, null);
        }

        var entry = restore.orElseThrow().entry(window, expected + 1);
        require(entry != null && entry.position() == expected + 1 && window.evidenceId().equals(entry.evidenceId()), UNAVAILABLE);
        var change = entry.change();
        require(replayable(scope, change), UNAVAILABLE);
        var target = change.command().target();
        var grant = grant(scope, Operation.REPLAY, target);
        if (!canReplay(grant)) return pending(position);
        if (expected == position) {
            var existing = store.change(scope.attemptId(), change.command().id());
            require(existing.isEmpty() || existing.orElseThrow().equals(change), UNAVAILABLE);
            if (!applyReplay(scope, change, entry.verifiedAbsent())) return pending(position);
            store.preserveSingleUse(scope.attemptId());
            if (existing.isEmpty()) store.record(change);
            audit(change.command(), grant, scope);
            store.saveCheckpoint(window.restoreId(), scope.attemptId(), binding, position + 1);
        }
        long acknowledged = expected + 1;
        return new Replay(Outcome.APPLIED, acknowledged, acknowledged == window.changes(),
                Working.applied(change.removedAt()));
    }

    private boolean applyReplay(Scope scope, Change change, boolean absent) {
        var target = change.command().target();
        var pkg = store.packageState(scope.attemptId());
        if (pkg.isPresent()) {
            var current = pkg.orElseThrow();
            if (!supported(current) || !packageMatches(scope, target.packageId(), current)) return false;
        }
        if (target.action() == Action.REMOVE_SECURITY) {
            var event = store.event(target.eventId());
            return event.isEmpty() ? absent : eventMatches(target, event.orElseThrow())
                    && store.apply(scope, target, change.removedAt());
        }
        if (pkg.isEmpty()) return absent;
        var state = pkg.orElseThrow();
        if (!state.expires().equals(target.sourceAt())) return false;
        return switch (target.action()) {
            case REVOKE -> state.revokedAt() == null ? store.apply(scope, target, change.removedAt())
                    : state.revokedAt().equals(change.removedAt()) && !state.payload();
            case EXPIRE_PAYLOAD -> !state.payload() || store.apply(scope, target, change.removedAt());
            case REMOVE_METADATA -> !state.payload() && store.apply(scope, target, change.removedAt());
            case REMOVE_SECURITY -> throw new IllegalStateException("Expected an Offline package change");
        };
    }

    private boolean eligible(Target target, Optional<PackageState> pkg) {
        if (target.action() == Action.REMOVE_SECURITY) {
            return store.event(target.eventId()).filter(event -> eventMatches(target, event)).isPresent();
        }
        return pkg.filter(state -> supported(state) && state.expires().equals(target.sourceAt())
                && state.payload() == (target.action() == Action.EXPIRE_PAYLOAD)).isPresent();
    }

    private boolean bound(Scope scope, UUID packageId, Optional<PackageState> pkg) {
        return pkg.map(state -> supported(state) && packageMatches(scope, packageId, state))
                .orElseGet(() -> store.removedMetadata(scope, packageId));
    }

    private static boolean packageMatches(Scope scope, UUID packageId, PackageState state) {
        return scope.subjectId().equals(state.subject()) && packageId.equals(state.id());
    }

    private static boolean supported(PackageState state) {
        return state.version() == OfflinePackageContract.VERSION && state.formVersion() == OfflinePackageContract.VERSION;
    }

    private static boolean known(SecurityEvent event) {
        return event.version() == OfflinePackageContract.VERSION && switch (event.kind()) {
            case "ISSUED", "REVOKED", "COMMAND_APPLIED" -> true;
            default -> false;
        };
    }

    private static boolean eventMatches(Target target, SecurityEvent event) {
        return known(event) && target.packageId().equals(event.packageId()) && target.sourceAt().equals(event.at());
    }

    private boolean authorizedPractice(Scope scope, Operation operation) {
        authority.orElseThrow(() -> new OfflineContractException(UNAVAILABLE)).requireScope(scope, operation);
        lifecycle.lock(scope.attemptId());
        return store.practiceRevision(scope)
                .filter(revision -> packages.ownsPracticeStart(scope.attemptId(), scope.subjectId(), revision)).isPresent();
    }

    private Grant grant(Scope scope, Operation operation, Target target) {
        var result = authority.orElseThrow(() -> new OfflineContractException(UNAVAILABLE)).lock(scope, operation, target);
        require(result != null && result.actorId() != null && result.protection() != null
                && result.auditUntil() != null, DENIED);
        return result;
    }

    private static boolean clear(Grant grant) {
        return grant.policyVersion() == POLICY_VERSION && grant.protection() == Protection.CLEAR;
    }

    private static boolean canReplay(Grant grant) {
        return clear(grant) || grant.policyVersion() == POLICY_VERSION && grant.protection() == Protection.SCHEDULING_HOLD;
    }

    private static Replay pending(long position) {
        return new Replay(Outcome.PENDING, position, false, null);
    }

    private void audit(Command command, Grant grant, Scope scope) {
        audit.record(new ExecutionAudit.Fact(UUID.randomUUID(), new ExecutionAudit.Scope(scope.installationId(), null),
                grant.actorId(), ExecutionAudit.Purpose.GOVERNANCE, ExecutionAudit.Resource.ATTEMPT, scope.attemptId(),
                ExecutionAudit.Operation.ENFORCE_RETENTION, ExecutionAudit.Outcome.APPLIED, command.id(),
                grant.policyVersion(), grant.auditUntil()));
    }

    private static boolean due(Target target, Instant at) {
        return !at.isBefore(deadline(target));
    }

    private static Instant deadline(Target target) {
        return switch (target.action()) {
            case EXPIRE_PAYLOAD -> target.sourceAt();
            case REMOVE_METADATA -> target.sourceAt().plus(METADATA_RETENTION);
            case REMOVE_SECURITY -> target.sourceAt().plus(SECURITY_RETENTION);
            case REVOKE -> Instant.MIN;
        };
    }

    private static boolean replayable(Scope scope, Change change) {
        var command = change.command();
        if (command == null || command.id() == null || command.scope() == null || change.actorId() == null
                || change.policyVersion() != POLICY_VERSION || !validTarget(command.target())
                || !precise(change.removedAt()) || !due(command.target(), change.removedAt())) return false;
        var source = command.scope();
        return scope.equals(source) || command.target().action() == Action.REVOKE && source.installationId() == null
                && scope.attemptId().equals(source.attemptId()) && scope.subjectId().equals(source.subjectId());
    }

    private static boolean validTarget(Target target) {
        return target != null && target.packageId() != null && target.version() == OfflinePackageContract.VERSION
                && target.action() != null && precise(target.sourceAt())
                && (target.action() == Action.REMOVE_SECURITY) == (target.eventId() != null);
    }

    private static boolean precise(Instant instant) {
        return instant != null && instant.getNano() % 1_000 == 0;
    }

    private static void validate(Scope scope) {
        require(scope != null && scope.installationId() != null && scope.attemptId() != null
                && scope.subjectId() != null, INVALID);
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private void observe(String operation, Outcome outcome, Target target) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { recordObservation(operation, outcome, target); }
            });
        } else {
            recordObservation(operation, outcome, target);
        }
    }

    private void recordObservation(String operation, Outcome outcome, Target target) {
        try {
            metrics.counter("quizmaker.offline.retention", "operation", operation, "outcome", outcome.name()).increment();
            var observedAt = now();
            if (outcome == Outcome.PENDING && target != null && due(target, observedAt)) {
                metrics.timer("quizmaker.offline.retention.pending.age", "action", target.action().name())
                        .record(Duration.between(deadline(target), observedAt));
            }
        } catch (RuntimeException ignored) { /* Telemetry cannot change the outcome. */ }
    }

    private <T> T execute(Supplier<T> operation) {
        AttemptTransactions.requireCompatible(tx.getTransactionManager(), true);
        try {
            return tx.execute(status -> {
                try { return operation.get(); }
                catch (RuntimeException failure) { throw bounded(failure); }
            });
        } catch (RuntimeException failure) {
            throw bounded(failure);
        }
    }

    private static RuntimeException bounded(RuntimeException failure) {
        if (failure instanceof OfflineContractException rejected) return new OfflineContractException(rejected.reason());
        if (failure instanceof AttemptTransactionException composition) return new AttemptTransactionException(composition.reason());
        return new OfflineContractException(UNAVAILABLE);
    }
}
