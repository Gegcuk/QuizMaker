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
import uk.gegc.quizmaker.features.attempt.application.OfflineRestoreControl.Issuance;
import uk.gegc.quizmaker.features.attempt.application.OfflineRestoreControl.Window;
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
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcOfflineRetentionRepository.EventKind;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcOfflineRetentionRepository.PackageState;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcOfflineRetentionRepository.RestoredSecurityScope;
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
        if (target.action() == Action.REMOVE_SECURITY && pkg.isEmpty()
                && !store.hasSecurityBetween(target.packageId(), null, null)) {
            store.deleteRestoredSecurityScope(new RestoredSecurityScope(scope, target.packageId()));
        }
        store.record(new Change(command, grant.actorId(), grant.policyVersion(), at));
        audit(command.id(), grant, scope);
        return Working.applied(at);
    }

    @Override
    public Replay replay(Scope scope, long expectedPosition) {
        validate(scope);
        require(expectedPosition >= 0, INVALID);
        Replay result;
        try {
            result = execute(() -> replayInTransaction(scope, expectedPosition));
        } catch (RuntimeException failure) {
            recordObservation("restore", "FAILED", null);
            throw failure;
        }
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
        long finish = OfflineRetentionGuard.finish(window);
        require(position <= finish, UNAVAILABLE);
        if (expected > position) return new Replay(Outcome.CONFLICT, position, false, null);
        if (expected == finish) return new Replay(Outcome.APPLIED, position, true, null);
        long acknowledged = expected + 1;
        if (expected >= window.changes()) {
            if (expected == position) {
                if (reconcileOperation(window, acknowledged - window.changes())) {
                    audit(window.operations().evidenceId(), inventoryGrant, scope);
                }
                store.saveCheckpoint(window.restoreId(), scope.attemptId(), binding, acknowledged);
            }
            return new Replay(Outcome.APPLIED, acknowledged, acknowledged == finish, null);
        }

        var entry = restore.orElseThrow().entry(window, acknowledged);
        require(entry != null && entry.position() == acknowledged && window.evidenceId().equals(entry.evidenceId()), UNAVAILABLE);
        var change = entry.change();
        require(change != null && replayable(scope, change), UNAVAILABLE);
        var target = change.command().target();
        var issuance = window.operations().issuance().orElseThrow();
        require(target.packageId().equals(issuance.packageId()) && target.version() == issuance.manifestVersion(), UNAVAILABLE);
        var grant = grant(scope, Operation.REPLAY, target);
        if (!canReplay(grant)) return pending(position);
        if (expected == position) {
            var existing = store.change(scope.attemptId(), change.command().id());
            require(existing.isEmpty() || existing.orElseThrow().equals(change), UNAVAILABLE);
            var event = revocationEvent(entry);
            if (!applyReplay(scope, issuance, change, entry.verifiedAbsent())) return pending(position);
            event.ifPresent(this::reconcileEvent);
            store.preserveSingleUse(scope.attemptId());
            if (existing.isEmpty()) store.record(change);
            audit(change.command().id(), grant, scope);
            store.saveCheckpoint(window.restoreId(), scope.attemptId(), binding, acknowledged);
        }
        return new Replay(Outcome.APPLIED, acknowledged, false, Working.applied(change.removedAt()));
    }

    private boolean reconcileOperation(Window window, long ordinal) {
        var operations = window.operations();
        var scope = window.scope();
        var stored = packages.lockPackage(scope.attemptId());
        if (operations.issuance().isEmpty()) {
            require(stored.isEmpty() && !packages.used(scope.attemptId()), UNAVAILABLE);
            return false;
        }
        var issuance = operations.issuance().orElseThrow();
        stored.ifPresent(row -> requireMatchingIssuance(scope, issuance, row));
        if (ordinal <= operations.lastSequence()) {
            var sequence = restore.orElseThrow().sequence(window, ordinal);
            require(sequence != null && operations.evidenceId().equals(sequence.evidenceId())
                    && issuance.packageId().equals(sequence.packageId()) && sequence.number() == ordinal
                    && sequence.commandId() != null, UNAVAILABLE);
            // A missing artifact stays unavailable. No payload or sequence row is fabricated for it.
            if (stored.isPresent()) {
                var command = store.sequenceCommand(issuance.packageId(), ordinal);
                require(command.isEmpty() || sequence.commandId().equals(command.orElseThrow()), UNAVAILABLE);
                if (command.isEmpty()) {
                    store.insertSequence(issuance.packageId(), ordinal, sequence.commandId());
                    return true;
                }
            }
            return false;
        }
        long securityPosition = ordinal - operations.lastSequence();
        UUID previous = securityPosition == 1 ? null : securityEvent(window, securityPosition - 1).id();
        if (securityPosition <= operations.retainedEvents()) {
            var event = securityEvent(window, securityPosition);
            require(previous == null || previous.toString().compareTo(event.id().toString()) < 0, UNAVAILABLE);
            require(!store.hasSecurityBetween(issuance.packageId(), previous, event.id()), UNAVAILABLE);
            return reconcileEvent(event);
        }
        require(!store.hasSecurityBetween(issuance.packageId(), previous, null), UNAVAILABLE);
        return finishOperations(window, issuance, stored.isEmpty());
    }

    private SecurityEvent securityEvent(Window window, long position) {
        var operations = window.operations();
        var issuance = operations.issuance().orElseThrow();
        var proof = restore.orElseThrow().securityEvent(window, position);
        require(proof != null && operations.evidenceId().equals(proof.evidenceId()) && proof.position() == position
                && proof.eventId() != null && issuance.packageId().equals(proof.packageId())
                && issuance.manifestVersion() == proof.version() && proof.kind() != null && precise(proof.recordedAt()),
                UNAVAILABLE);
        var event = new SecurityEvent(proof.eventId(), proof.packageId(), proof.version(), proof.kind(), proof.recordedAt());
        require(known(event), UNAVAILABLE);
        return event;
    }

    private boolean finishOperations(Window window, Issuance issuance, boolean missingPackage) {
        var scope = window.scope();
        var operations = window.operations();
        require(!store.hasSequenceAfter(issuance.packageId(), operations.lastSequence()), UNAVAILABLE);
        boolean missingMarker = !packages.used(scope.attemptId());
        if (missingMarker) store.preserveSingleUse(scope.attemptId());
        var expected = new RestoredSecurityScope(scope, issuance.packageId());
        var existing = store.restoredSecurityScope(scope.attemptId());
        require(existing.isEmpty() || existing.orElseThrow().equals(expected), UNAVAILABLE);
        boolean needBinding = missingPackage && operations.retainedEvents() > 0;
        if (needBinding && existing.isEmpty()) {
            store.bindRestoredSecurityScope(expected);
            return true;
        }
        if (!needBinding && existing.isPresent()) {
            store.deleteRestoredSecurityScope(expected);
            return true;
        }
        return missingMarker;
    }

    private static void requireMatchingIssuance(Scope scope, Issuance issuance, OfflinePackageStore.Stored stored) {
        var header = stored.header();
        require(scope.subjectId().equals(header.subjectId()) && scope.attemptId().equals(header.attemptId())
                && issuance.packageId().equals(header.packageId()) && issuance.commandId().equals(stored.commandId())
                && issuance.formId().equals(header.formId()) && issuance.manifestVersion() == header.version()
                && issuance.issuedAt().equals(header.issuedAt()) && issuance.expiresAt().equals(header.expiresAt()), UNAVAILABLE);
    }

    private static Optional<SecurityEvent> revocationEvent(OfflineRestoreControl.Entry entry) {
        var change = entry.change();
        var target = change.command().target();
        if (target.action() != Action.REVOKE) {
            require(entry.revocationEventId() == null, UNAVAILABLE);
            return Optional.empty();
        }
        UUID eventId = target.eventId() == null ? entry.revocationEventId() : target.eventId();
        require(eventId != null && (entry.revocationEventId() == null || eventId.equals(entry.revocationEventId())), UNAVAILABLE);
        return Optional.of(new SecurityEvent(eventId, target.packageId(), target.version(), EventKind.REVOKED.name(),
                change.removedAt()));
    }

    private boolean reconcileEvent(SecurityEvent event) {
        var stored = store.event(event.id());
        require(stored.isEmpty() || event.equals(stored.orElseThrow()), UNAVAILABLE);
        if (stored.isPresent()) return false;
        store.insertEvent(event);
        return true;
    }

    private boolean applyReplay(Scope scope, Issuance issuance, Change change, boolean absent) {
        packages.lockPackage(scope.attemptId()).ifPresent(row -> requireMatchingIssuance(scope, issuance, row));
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
                .orElseGet(() -> store.removedMetadata(scope, packageId)
                        || store.restoredSecurityScope(scope.attemptId())
                                .filter(new RestoredSecurityScope(scope, packageId)::equals).isPresent());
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

    private void audit(UUID correlationId, Grant grant, Scope scope) {
        audit.record(new ExecutionAudit.Fact(UUID.randomUUID(), new ExecutionAudit.Scope(scope.installationId(), null),
                grant.actorId(), ExecutionAudit.Purpose.GOVERNANCE, ExecutionAudit.Resource.ATTEMPT, scope.attemptId(),
                ExecutionAudit.Operation.ENFORCE_RETENTION, ExecutionAudit.Outcome.APPLIED, correlationId,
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
                && (target.action() == Action.REVOKE
                        || (target.action() == Action.REMOVE_SECURITY) == (target.eventId() != null));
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
                @Override public void afterCommit() { recordObservation(operation, outcome.name(), target); }
            });
        } else {
            recordObservation(operation, outcome.name(), target);
        }
    }

    private void recordObservation(String operation, String outcome, Target target) {
        try {
            metrics.counter("quizmaker.offline.retention", "operation", operation, "outcome", outcome).increment();
            var observedAt = now();
            if (Outcome.PENDING.name().equals(outcome) && target != null && due(target, observedAt)) {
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
