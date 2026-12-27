package uk.gegc.quizmaker.features.assignment.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRecoveryGuard;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRestoreControl;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRestoreControl.Window;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRetentionAuthority;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRetentionAuthority.*;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRetentionService;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Snapshot;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Status;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.repository.AccommodationRetentionRepository;
import uk.gegc.quizmaker.features.assignment.domain.repository.AccommodationRetentionRepository.Chain;
import uk.gegc.quizmaker.features.assignment.domain.repository.AccommodationRetentionRepository.Checkpoint;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentPublicationRepository;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.*;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;
import static uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTiming.isRepresentableTime;

@Service
public class AccommodationRetentionServiceImpl implements AccommodationRetentionService {
    private static final Working PENDING = new Working(Outcome.PENDING, null, null, null);
    private static final Working CONFLICTING = new Working(Outcome.CONFLICT, null, null, null);
    private final AssignmentPublicationRepository publications;
    private final AccommodationRetentionRepository store;
    private final Optional<AccommodationRetentionAuthority> authority;
    private final Optional<AccommodationRestoreControl> restore;
    private final AccommodationRecoveryGuard guard;
    private final ExecutionAuditService audit;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public AccommodationRetentionServiceImpl(AssignmentPublicationRepository publications, AccommodationRetentionRepository store,
            List<AccommodationRetentionAuthority> authorities, List<AccommodationRestoreControl> controls,
            AccommodationRecoveryGuard guard, ExecutionAuditService audit, Clock clock, MeterRegistry metrics,
            PlatformTransactionManager manager) {
        this.publications = publications;
        this.store = store;
        authority = authorities.size() == 1 ? Optional.of(authorities.get(0)) : Optional.empty();
        restore = controls.size() == 1 ? Optional.of(controls.get(0)) : Optional.empty();
        this.guard = guard;
        this.audit = audit;
        this.clock = clock;
        this.metrics = metrics;
        transaction = AttemptTransactions.readCommitted(manager);
    }

    @Override public Preview preview(Scope scope, UUID publication, UUID after, int limit) {
        require(publication != null && limit > 0 && limit <= 50, INVALID_INPUT);
        return execute(scope, Operation.PREVIEW, access -> {
            var rows = store.chains(scope.assignmentId(), publication, after, null, limit + 1);
            var page = rows.subList(0, Math.min(limit, rows.size()));
            var next = rows.size() > limit ? page.get(limit - 1).grantId() : null;
            var source = source(access.head(), publication);
            if (source == null || access.grant().policyVersion() != POLICY_VERSION)
                return new Preview(List.of(), page.size(), next);
            var ids = page.stream().map(Chain::grantId).collect(Collectors.toUnmodifiableSet());
            var controls = ids.isEmpty() ? Map.<UUID, Control>of() : access.authority().controls(scope, publication, ids);
            var eligible = new ArrayList<Target>();
            int pending = 0;
            var now = now();
            for (var row : page) {
                Control control = controls.get(row.grantId());
                if (!source.valid(row)) pending++;
                else if (due(source.close(), now)) {
                    if (clear(control)) eligible.add(source.target(row, control.version()));
                    else pending++;
                }
            }
            if (pending > 0 && due(source.close(), now)) pendingAge(Duration.between(source.close().plus(RETENTION), now));
            return new Preview(eligible, pending, next);
        });
    }

    @Override public Working remove(Command command) {
        require(valid(command), INVALID_INPUT);
        var scope = command.scope();
        return execute(scope, Operation.REMOVE, access -> {
            if (access.grant().policyVersion() != POLICY_VERSION) return PENDING;
            var receipt = store.receipt(command.id());
            if (receipt.isPresent()) {
                var saved = receipt.get();
                if (!saved.command().equals(command) || !saved.actorId().equals(access.grant().actorId())) return CONFLICTING;
                require(valid(saved) && store.absent(scope.assignmentId(), command.target().grantId()), CORRUPT);
                return Working.applied(saved.removedAt());
            }
            var target = command.target();
            var protection = access.authority().controls(scope, target.publicationId(), Set.of(target.grantId())).get(target.grantId());
            if (!clear(protection) || protection.version() != target.protectionVersion()
                    || !matches(access.head(), target)) return PENDING;
            var at = now();
            if (!due(target.close(), at)) return PENDING;
            store.retire(scope.assignmentId(), target);
            store.record(new Change(command, access.grant().actorId(), POLICY_VERSION, at));
            audit(scope, access.grant(), command.id());
            return Working.applied(at);
        });
    }

    @Override public Replay replay(Scope scope, UUID restoreId, long expectedPosition) {
        require(restoreId != null && expectedPosition >= 0, INVALID_INPUT);
        return execute(scope, Operation.REPLAY, access -> {
            var window = guard.window(access.head(), scope).orElseThrow(() -> new AssignmentPublicationException(UNAVAILABLE));
            require(restoreId.equals(window.restoreId()), UNAVAILABLE);
            String binding = window.binding();
            var checkpoint = store.checkpoint(restoreId, scope.assignmentId()).orElse(new Checkpoint(binding, 0, false));
            long position = checkpoint.position();
            require(binding.equals(checkpoint.binding()) && position <= window.changes()
                    && (!checkpoint.verified() || position == window.changes()), CORRUPT);
            if (expectedPosition > position) return new Replay(Outcome.CONFLICT, position, false, null);
            if (access.grant().policyVersion() != POLICY_VERSION) return new Replay(Outcome.PENDING, position, false, null);
            if (expectedPosition < position) {
                var original = entry(window, expectedPosition + 1).change();
                require(store.receipt(original.command().id()).filter(original::equals).isPresent(), CORRUPT);
                return new Replay(Outcome.APPLIED, position, checkpoint.verified(), Working.applied(original.removedAt()));
            }
            if (checkpoint.verified()) return new Replay(Outcome.APPLIED, position, true, null);
            Working original = null;
            if (position < window.changes()) {
                var entry = entry(window, position + 1);
                var change = entry.change();
                var command = change.command();
                var target = command.target();
                var control = access.authority().controls(scope, target.publicationId(), Set.of(target.grantId())).get(target.grantId());
                // A scheduling hold cannot undo an already committed removal. A preservation conflict blocks replay.
                if (control == null || control.version() <= 0 || (control.protection() != Protection.CLEAR
                        && control.protection() != Protection.SCHEDULING_HOLD))
                    return new Replay(Outcome.PENDING, position, false, null);
                var existing = store.receipt(command.id());
                require(existing.isEmpty() || existing.get().equals(change), CORRUPT);
                if (entry.snapshot().isPresent()) {
                    var before = entry.snapshot().get();
                    require(existing.isEmpty() && target.grantId().equals(before.grantId())
                            && target.publicationId().equals(before.publicationId()) && before.version() <= target.version(), CORRUPT);
                    if (!matches(access.head(), before)) return new Replay(Outcome.PENDING, position, false, null);
                    store.retire(scope.assignmentId(), before);
                } else require(store.absent(scope.assignmentId(), target.grantId()), CORRUPT);
                if (existing.isEmpty()) store.record(change);
                audit(scope, access.grant(), command.id());
                original = Working.applied(change.removedAt());
                position++;
            }
            boolean complete = position == window.changes() && restore.orElseThrow().verifyRemaining(window);
            if (complete && original == null) audit(scope, access.grant(), window.evidenceId());
            store.save(restoreId, scope.assignmentId(), new Checkpoint(binding, position, complete));
            return new Replay(complete || original != null ? Outcome.APPLIED : Outcome.PENDING, position, complete, original);
        });
    }

    private AccommodationRestoreControl.Entry entry(Window window, long position) {
        var entry = restore.orElseThrow().entry(window, position);
        require(entry != null && entry.position() == position && window.evidenceId().equals(entry.evidenceId())
                && entry.snapshot() != null && valid(entry.change())
                && window.scope().equals(entry.change().command().scope()), CORRUPT);
        return entry;
    }

    private boolean matches(Head head, Target target) {
        var source = source(head, target.publicationId());
        if (source == null || target.headVersion() != head.version()) return false;
        var rows = store.chains(head.assignmentId(), target.publicationId(), null, target.grantId(), 1);
        return rows.size() == 1 && source.valid(rows.get(0))
                && target.equals(source.target(rows.get(0), target.protectionVersion()));
    }

    private Source source(Head head, UUID publication) {
        try {
            var captured = publications.snapshot(head.assignmentId(), publication, Status.PUBLISHED);
            if (captured.isEmpty()) return null;
            var snapshot = captured.get().snapshot();
            var definition = snapshot.definition();
            if (!snapshot.scope().equals(head.scope()) || !publications.matchesCapturedOwner(head, snapshot.ownerId())
                    || definition.policy().formalExam() == null || definition.policy().formalExam().release() == null) return null;
            var original = definition.availability().closesAt();
            var close = publications.formalClose(head.assignmentId(), publication, original);
            if (!isRepresentableTime(close) || close.isBefore(original)) return null;
            return new Source(snapshot, head.version(), close, Set.copyOf(definition.audience().memberIds()));
        } catch (AssignmentPublicationException failure) {
            if (failure.reason() == CORRUPT) return null;
            throw failure;
        }
    }

    private record Source(Snapshot snapshot, long headVersion, Instant close, Set<UUID> roster) {
        boolean valid(Chain row) {
            return row.supported() && Objects.equals(snapshot.scope().organizationId(), row.organizationId())
                    && snapshot.definition().quizRevisionId().equals(row.revisionId()) && roster.contains(row.learnerId());
        }
        Target target(Chain row, long protection) {
            return new Target(snapshot.id(), row.grantId(), row.version(), headVersion, protection, close, row.links(), row.linkDigest());
        }
        @Override public String toString() { return "AccommodationSource[redacted]"; }
    }

    private void audit(Scope scope, Grant grant, UUID correlation) {
        audit.record(new ExecutionAudit.Fact(UUID.randomUUID(),
                new ExecutionAudit.Scope(scope.installationId(), scope.organizationId()), grant.actorId(),
                ExecutionAudit.Purpose.GOVERNANCE, ExecutionAudit.Resource.ASSIGNMENT, scope.assignmentId(),
                ExecutionAudit.Operation.ENFORCE_RETENTION, ExecutionAudit.Outcome.APPLIED, correlation,
                grant.policyVersion(), grant.auditUntil()));
    }

    private record Access(Head head, Grant grant, AccommodationRetentionAuthority authority) { }

    private <T> T execute(Scope scope, Operation operation, Function<Access, T> work) {
        require(scope != null && scope.assignmentId() != null && scope.installationId() != null, INVALID_INPUT);
        String outcome = "unavailable";
        try {
            var result = transaction.execute(status -> {
                try {
                    // Return a durable outcome only after the owning transaction commits.
                    require(status.isNewTransaction(), UNSUPPORTED_TRANSACTION);
                    var provider = authority.orElseThrow();
                    provider.requireScope(scope, operation);
                    var locked = operation == Operation.PREVIEW ? publications.headForStart(scope.assignmentId())
                            : publications.head(scope.assignmentId(), true);
                    var head = locked.orElseThrow(() -> new AssignmentPublicationException(UNAVAILABLE));
                    require(Objects.equals(scope.organizationId(), head.scope().organizationId()), UNAVAILABLE);
                    var grant = provider.lock(scope, head, operation);
                    require(grant != null && grant.actorId() != null && grant.auditUntil() != null
                            && grant.auditUntil().isAfter(now()), UNAVAILABLE);
                    if (operation != Operation.REPLAY) guard.requireReady(head, scope);
                    return work.apply(new Access(head, grant, provider));
                } catch (AssignmentPublicationException failure) {
                    throw new AssignmentPublicationException(failure.reason());
                } catch (RuntimeException failure) {
                    throw new AssignmentPublicationException(PERSISTENCE_UNAVAILABLE);
                }
            });
            if (result instanceof Working working) outcome = working.outcome().name();
            if (result instanceof Replay replay) outcome = replay.outcome().name();
            if (result instanceof Preview preview) {
                outcome = preview.pending() == 0 ? "ready" : "pending";
                try {
                    metrics.counter("quizmaker.accommodation.retention.grants", "outcome", "eligible").increment(preview.eligible().size());
                    metrics.counter("quizmaker.accommodation.retention.grants", "outcome", "pending").increment(preview.pending());
                } catch (RuntimeException ignored) { /* Reporting is best effort. */ }
            }
            return result;
        } catch (AssignmentPublicationException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new AssignmentPublicationException(PERSISTENCE_UNAVAILABLE);
        } finally {
            try {
                metrics.counter("quizmaker.accommodation.retention", "operation", operation.name().toLowerCase(Locale.ROOT),
                        "outcome", outcome.toLowerCase(Locale.ROOT)).increment();
            } catch (RuntimeException ignored) { /* Metrics cannot change a committed outcome. */ }
        }
    }

    private void pendingAge(Duration age) {
        try { metrics.timer("quizmaker.accommodation.retention.pending.age").record(age); }
        catch (RuntimeException ignored) { /* Best effort. */ }
    }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
    private static boolean due(Instant close, Instant now) { return !now.isBefore(close.plus(RETENTION)); }
    private static boolean clear(Control c) { return c != null && c.version() > 0 && c.protection() == Protection.CLEAR; }
    private static boolean valid(Change change) {
        return change != null && valid(change.command()) && change.actorId() != null && change.policyVersion() == POLICY_VERSION
                && isRepresentableTime(change.removedAt()) && due(change.command().target().close(), change.removedAt());
    }
    private static boolean valid(Command command) {
        if (command == null || command.id() == null || command.scope() == null || command.target() == null) return false;
        var target = command.target();
        return target.publicationId() != null && target.grantId() != null && target.version() > 0 && target.headVersion() > 0
                && target.protectionVersion() > 0 && isRepresentableTime(target.close()) && target.links() >= 0
                && target.linkDigest() != null && target.linkDigest().matches("[0-9a-f]{64}");
    }
}
