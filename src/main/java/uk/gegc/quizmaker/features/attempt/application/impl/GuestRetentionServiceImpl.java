package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.GuestRestoreControl;
import uk.gegc.quizmaker.features.attempt.application.GuestRestoreControl.*;
import uk.gegc.quizmaker.features.attempt.application.GuestRetentionAuthority;
import uk.gegc.quizmaker.features.attempt.application.GuestRetentionAuthority.*;
import uk.gegc.quizmaker.features.attempt.application.GuestRetentionService;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException;
import uk.gegc.quizmaker.features.attempt.domain.repository.GuestRetentionRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.GuestRetentionRepository.*;

import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException.require;

@Service
public class GuestRetentionServiceImpl implements GuestRetentionService {
    private static final Working PENDING = new Working(Outcome.PENDING, null, null, null);
    private static final Working CONFLICTING = new Working(Outcome.CONFLICT, null, null, null);
    private final GuestRetentionRepository store;
    private final GuestRetentionAuthority authority;
    private final GuestRestoreControl restore;
    private final GuestRecoveryGuard guard;
    private final ExecutionAuditService audit;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public GuestRetentionServiceImpl(GuestRetentionRepository store, List<GuestRetentionAuthority> authorities,
            List<GuestRestoreControl> controls, GuestRecoveryGuard guard, ExecutionAuditService audit,
            Clock clock, MeterRegistry metrics, PlatformTransactionManager manager) {
        this.store = store;
        authority = authorities.size() == 1 ? authorities.get(0) : null;
        restore = controls.size() == 1 ? controls.get(0) : null;
        this.guard = guard;
        this.audit = audit;
        this.clock = clock;
        this.metrics = metrics;
        transaction = AttemptTransactions.readCommitted(manager);
    }

    @Override public Preview preview(Scope scope, Kind kind, UUID after, int limit) {
        require(kind != null && limit > 0 && limit <= 50, DENIED);
        return execute(scope, Operation.PREVIEW, grant -> {
            var at = now();
            var rows = store.page(scope.resource(), kind, after, limit + 1, at);
            var page = rows.subList(0, Math.min(rows.size(), limit));
            var next = rows.size() > limit ? page.get(limit - 1).source().id() : null;
            if (grant.policyVersion() != POLICY_VERSION) return new Preview(List.of(), page.size(), next);
            Map<UUID, Control> controls = page.isEmpty() ? Map.of()
                    : authority.controls(scope, page.stream().map(Row::source).toList());
            int pending = 0;
            var eligible = new ArrayList<Target>();
            for (var row : page) {
                var source = row.source();
                if (!valid(source)) {
                    pending++;
                } else if (due(source, at)) {
                    var control = controls.get(source.id());
                    if (clear(control) && !row.protectedReference()) eligible.add(new Target(source, control.version()));
                    else {
                        pending++;
                        pendingAge(Duration.between(source.at().plus(kind.period()), at));
                    }
                }
            }
            return new Preview(eligible, pending, next);
        });
    }

    @Override public Working remove(Command command) {
        require(valid(command), DENIED);
        var scope = command.scope();
        return execute(scope, Operation.REMOVE, grant -> {
            if (grant.policyVersion() != POLICY_VERSION) return PENDING;
            var receipt = store.receipt(command.id());
            var target = command.target();
            var source = target.source();
            if (receipt.isPresent()) return acknowledge(command, grant, receipt.get());
            var control = authority.controls(scope, List.of(source)).get(source.id());
            if (!clear(control) || control.version() != target.protectionVersion()) return PENDING;
            var at = now();
            if (!due(source, at) || !matches(scope, source, at)) return PENDING;
            store.retire(scope.resource(), source);
            try {
                store.record(new Change(command, grant.actorId(), POLICY_VERSION, at));
            } catch (DuplicateKeyException collision) {
                // Publication locks do not serialize the same command ID across publications.
                throw new ReceiptCollision();
            }
            audit(scope, grant, command.id());
            return Working.applied(at);
        }, grant -> acknowledge(command, grant, store.receipt(command.id()).orElseThrow()));
    }

    private static final class ReceiptCollision extends RuntimeException { }

    private Working acknowledge(Command command, Grant grant, Change saved) {
        if (grant.policyVersion() != POLICY_VERSION) return PENDING;
        if (!command.equals(saved.command()) || !grant.actorId().equals(saved.actorId())) return CONFLICTING;
        var source = command.target().source();
        require(valid(saved) && store.lock(command.scope().resource(), source.kind(), source.id(), now()).isEmpty(), UNAVAILABLE);
        return Working.applied(saved.removedAt());
    }

    @Override public Replay replay(Scope scope, UUID restoreId, long expectedPosition) {
        require(restoreId != null && expectedPosition >= 0, DENIED);
        return execute(scope, Operation.REPLAY, grant -> {
            var window = guard.maintenance(scope, true).orElseThrow();
            require(restoreId.equals(window.restoreId()), UNAVAILABLE);
            var binding = GuestRecoveryGuard.binding(window);
            var saved = store.checkpoint(scope.resource(), restoreId).orElse(new Checkpoint(binding, 0, false));
            long position = saved.position();
            require(binding.equals(saved.binding()) && position >= 0 && position <= window.steps()
                    && (!saved.verified() || position == window.steps()), UNAVAILABLE);
            if (expectedPosition > position) return new Replay(Outcome.CONFLICT, position, false, null);
            if (grant.policyVersion() != POLICY_VERSION) return new Replay(Outcome.PENDING, position, false, null);
            if (expectedPosition < position) {
                var previous = step(window, expectedPosition + 1);
                Working original = null;
                if (previous instanceof Removal removal) {
                    var change = removal.change();
                    require(store.receipt(change.command().id()).filter(change::equals).isPresent(), UNAVAILABLE);
                    original = Working.applied(change.removedAt());
                }
                return new Replay(Outcome.APPLIED, position, saved.verified(), original);
            }
            if (saved.verified()) return new Replay(Outcome.APPLIED, position, true, null);
            Working original = null;
            if (position < window.steps()) {
                var step = step(window, position + 1);
                if (step instanceof Removal removal) {
                    if (!replayRemoval(window, removal)) return new Replay(Outcome.PENDING, position, false, null);
                    original = Working.applied(removal.change().removedAt());
                } else if (step instanceof Security event) {
                    store.reconcile(event);
                }
                position++;
            }
            boolean complete = position == window.steps() && restore.verifyRemaining(window);
            if (complete || position != saved.position()) {
                audit(scope, grant, window.evidenceId());
                store.save(scope.resource(), restoreId, new Checkpoint(binding, position, complete));
            }
            return new Replay(complete || position != saved.position() ? Outcome.APPLIED : Outcome.PENDING,
                    position, complete, original);
        });
    }

    private Step step(Window window, long position) {
        var step = restore.step(window, position);
        require(step != null && window.evidenceId().equals(step.evidenceId()) && step.position() == position
                && window.scope().equals(step.scope()), UNAVAILABLE);
        if (step instanceof Removal removal) {
            require(valid(removal.change()) && removal.snapshot() != null
                    && removal.scope().equals(removal.change().command().scope()), UNAVAILABLE);
        } else if (step instanceof Security event) {
            require(event.kind() != null && event.sourceId() != null && event.eventId() != null
                    && precise(event.at()) && !event.at().isAfter(now()), UNAVAILABLE);
        }
        return step;
    }

    private boolean replayRemoval(Window window, Removal removal) {
        var change = removal.change();
        var command = change.command();
        var scope = command.scope();
        var source = command.target().source();
        var control = authority.controls(scope, List.of(source)).get(source.id());
        // A scheduling hold cannot undo a prior committed removal. Preservation conflicts still block replay.
        if (!clear(control) && !(control != null && control.version() > 0
                && control.protection() == Protection.SCHEDULING_HOLD)) return false;
        var existing = store.receipt(command.id());
        require(existing.isEmpty() || existing.get().equals(change), UNAVAILABLE);
        if (removal.snapshot().isPresent()) {
            var before = removal.snapshot().get();
            require(existing.isEmpty(), UNAVAILABLE);
            if (!valid(before) || before.kind() != source.kind() || !before.id().equals(source.id())
                    || !before.at().equals(source.at())) return false;
            if (source.equals(before)) {
                if (!matches(scope, source, now())) return false;
            } else if (!confirmedTransition(window, removal, before, source)) {
                return false;
            }
            store.retire(scope.resource(), source);
        } else {
            require(store.lock(scope.resource(), source.kind(), source.id(), now()).isEmpty(), UNAVAILABLE);
        }
        if (existing.isEmpty()) store.record(change);
        return true;
    }

    private boolean confirmedTransition(Window window, Removal removal, Source before, Source source) {
        if (source.kind() != Kind.ENTRY && source.kind() != Kind.ACCESS) return false;
        var facts = restore.transitions(window, removal);
        if (facts == null || facts.isEmpty() || facts.size() > 3) return false;
        for (var fact : facts.entrySet()) {
            if (fact.getKey() == null || !precise(fact.getValue())
                    || fact.getValue().isAfter(removal.change().removedAt())) return false;
            boolean applicable = switch (fact.getKey()) {
                case CLOSED, CONSUMED -> source.kind() == Kind.ENTRY;
                case ROTATED, FIRST_USE, WITHDRAWN -> source.kind() == Kind.ACCESS;
                default -> false;
            };
            if (!applicable) return false;
        }
        return store.lockTransition(window.scope().resource(), before, source, facts);
    }

    private boolean matches(Scope scope, Source expected, Instant at) {
        return store.lock(scope.resource(), expected.kind(), expected.id(), at)
                .filter(row -> !row.protectedReference() && expected.equals(row.source())).isPresent();
    }

    private boolean valid(Change change) {
        return change != null && change.actorId() != null && change.policyVersion() == POLICY_VERSION
                && valid(change.command()) && precise(change.removedAt()) && !change.removedAt().isAfter(now())
                && due(change.command().target().source(), change.removedAt());
    }
    private static boolean valid(Command command) {
        return command != null && command.id() != null && command.target() != null
                && command.target().protectionVersion() > 0 && valid(command.target().source());
    }
    private static boolean valid(Source source) {
        return source != null && source.id() != null && source.kind() != null && source.version() == GuestAccess.VERSION
                && precise(source.at()) && source.digest() != null && source.digest().matches("[0-9a-f]{64}");
    }
    private static boolean precise(Instant at) { return at != null && at.getNano() % 1_000 == 0; }
    private static boolean due(Source source, Instant now) { return !now.isBefore(source.at().plus(source.kind().period())); }
    private static boolean clear(Control c) { return c != null && c.version() > 0 && c.protection() == Protection.CLEAR; }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }

    private void audit(Scope scope, Grant grant, UUID correlation) {
        audit.record(new ExecutionAudit.Fact(UUID.randomUUID(), new ExecutionAudit.Scope(scope.installationId(),
                scope.organizationId()), grant.actorId(), ExecutionAudit.Purpose.GOVERNANCE,
                ExecutionAudit.Resource.GUEST_ACCESS, scope.resource().publication(),
                ExecutionAudit.Operation.ENFORCE_RETENTION, ExecutionAudit.Outcome.APPLIED,
                correlation, grant.policyVersion(), grant.auditUntil()));
    }

    private <T> T authorized(Scope scope, Operation operation, Function<Grant, T> action) {
        return transaction.execute(status -> {
            try {
                require(status.isNewTransaction() && authority != null && restore != null, UNAVAILABLE);
                var grant = authority.authorize(scope, operation);
                require(grant != null && grant.actorId() != null && grant.auditUntil() != null
                        && grant.auditUntil().isAfter(now()), DENIED);
                if (operation != Operation.REPLAY) guard.maintenance(scope, false);
                return action.apply(grant);
            } catch (ReceiptCollision collision) {
                throw collision;
            } catch (GuestAccessException failure) {
                throw new GuestAccessException(failure.reason());
            } catch (RuntimeException failure) {
                throw new GuestAccessException(UNAVAILABLE);
            }
        });
    }

    private <T> T execute(Scope scope, Operation operation, Function<Grant, T> action) {
        return execute(scope, operation, action, null);
    }

    private <T> T execute(Scope scope, Operation operation, Function<Grant, T> action, Function<Grant, T> onCollision) {
        require(scope != null && scope.resource() != null && scope.installationId() != null, DENIED);
        String outcome = "unavailable";
        try {
            T result;
            try {
                result = authorized(scope, operation, action);
            } catch (ReceiptCollision collision) {
                // The losing transaction has rolled back. Reauthorize and only read the winner.
                require(onCollision != null, UNAVAILABLE);
                result = authorized(scope, operation, onCollision);
            }
            outcome = result instanceof Working w ? w.outcome().name() : result instanceof Replay r
                    ? r.outcome().name() : result instanceof Preview p && p.pending() > 0 ? "pending" : "completed";
            return result;
        } catch (GuestAccessException failure) {
            outcome = failure.reason().name();
            throw failure;
        } catch (RuntimeException failure) {
            throw new GuestAccessException(UNAVAILABLE);
        } finally {
            try {
                metrics.counter("quizmaker.attempt.guest.retention", "operation", operation.name().toLowerCase(Locale.ROOT),
                        "outcome", outcome.toLowerCase(Locale.ROOT)).increment();
            } catch (RuntimeException ignored) { /* Observations cannot alter committed effects. */ }
        }
    }

    private void pendingAge(Duration age) {
        try { metrics.timer("quizmaker.attempt.guest.retention.pending.age").record(age); }
        catch (RuntimeException ignored) { /* Observation only. */ }
    }
}
