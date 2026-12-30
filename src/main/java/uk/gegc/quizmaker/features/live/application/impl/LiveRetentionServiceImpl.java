package uk.gegc.quizmaker.features.live.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit;
import uk.gegc.quizmaker.features.live.application.LiveEventRetention;
import uk.gegc.quizmaker.features.live.application.LiveRetentionControl.*;
import uk.gegc.quizmaker.features.live.application.LiveRetentionService;
import uk.gegc.quizmaker.features.live.domain.repository.LiveEventRetentionRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveEventRetentionRepository.Candidate;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRetentionRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRetentionRepository.*;

import static uk.gegc.quizmaker.features.live.application.LiveRetentionService.Failure.Reason.*;

@Service
public class LiveRetentionServiceImpl implements LiveRetentionService {
    private static final Working PENDING = new Working(Outcome.PENDING, null, null, null);
    private static final Working CONFLICT = new Working(Outcome.CONFLICT, null, null, null);
    private final LiveRetentionRepository store;
    private final LiveEventRetentionRepository events;
    private final LiveRecoveryGuard guard;
    private final ExecutionAuditService audit;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public LiveRetentionServiceImpl(LiveRetentionRepository store, LiveEventRetentionRepository events,
            LiveRecoveryGuard guard, ExecutionAuditService audit, Clock clock, MeterRegistry metrics,
            PlatformTransactionManager manager) {
        this.store = store;
        this.events = events;
        this.guard = guard;
        this.audit = audit;
        this.clock = clock;
        this.metrics = metrics;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override public Preview preview(Scope scope, Kind kind, UUID after, int limit) {
        require(kind != null && limit > 0 && limit <= 50, DENIED);
        return execute(scope, Operation.PREVIEW, context -> {
            var rows = store.page(scope.sessionId(), kind, after, limit + 1);
            var page = rows.subList(0, Math.min(limit, rows.size()));
            var sources = page.stream().map(Row::source).toList();
            var decisions = guard.control().decisions(scope, sources);
            var eligible = new ArrayList<Target>();
            int pending = 0;
            boolean held = kind == Kind.EVENT && activeHold(context);
            for (var row : page) {
                var source = row.source();
                if (kind == Kind.EVENT && !due(source, context.now())) continue;
                var decision = decisions.get(source.id());
                if (!held && allowed(context, row, decision)) {
                    eligible.add(new Target(source, decision.purpose(), decision.version()));
                } else {
                    pending++;
                    if (source.at() != null && source.at().isBefore(context.now())) {
                        try { metrics.timer("quizmaker.live.retention.pending.age").record(Duration.between(source.at(), context.now())); }
                        catch (RuntimeException ignored) { /* Telemetry cannot decide eligibility. */ }
                    }
                }
            }
            return new Preview(eligible, pending, rows.size() > limit ? sources.get(limit - 1).id() : null);
        });
    }

    @Override public Working remove(Command command) {
        require(valid(command), DENIED);
        return execute(command.scope(), Operation.REMOVE, context -> {
            var receipt = store.receipt(command.id());
            if (receipt.isPresent()) return acknowledge(context, command, receipt.get());
            var target = command.target();
            var row = current(command);
            if (row == null || !target.source().equals(row.source())) return PENDING;
            var decision = decision(command.scope(), row.source());
            if (target.source().kind() == Kind.EVENT && activeHold(context)) return PENDING;
            if (!allowed(context, row, decision) || target.controlVersion() != decision.version()
                    || decision.purpose() != target.purpose()) return PENDING;
            return apply(context, command);
        }, context -> acknowledge(context, command, store.receipt(command.id()).orElseThrow()));
    }

    /** The scheduler already owns the cursor transaction and the exclusive session lock. */
    @Override public boolean expire(Candidate candidate) {
        try {
            require(TransactionSynchronizationManager.isActualTransactionActive()
                    && !TransactionSynchronizationManager.isCurrentTransactionReadOnly(), UNAVAILABLE);
            var session = candidate.sessionId();
            if (!guard.configured() || !events.lockSession(session, true)) return false;
            State state;
            try {
                state = guard.state(session, true);
            } catch (Failure missingScope) {
                return false;
            }
            if (!guard.ready(state)) return false;
            var grant = guard.control().authorize(state.scope(), Operation.SWEEP);
            if (!authorized(grant)) return false;
            var context = context(state, grant);
            var row = store.lock(session, Kind.EVENT, candidate.position().eventId()).orElse(null);
            if (row == null || row.source().version() != candidate.sequence()
                    || !row.source().at().equals(candidate.position().queuedAt().toInstant(ZoneOffset.UTC))) return false;
            var decision = decision(state.scope(), row.source());
            if (!allowed(context, row, decision) || activeHold(context)) return false;
            apply(context, new Command(UUID.randomUUID(), state.scope(),
                    new Target(row.source(), decision.purpose(), decision.version())));
            return true;
        } catch (RuntimeException failure) {
            throw new Failure(UNAVAILABLE);
        }
    }

    private boolean allowed(Context context, Row row, Decision decision) {
        if (!context.supported() || row.protectedReference() || decision == null || decision.version() <= 0
                || decision.protection() != Protection.CLEAR || !valid(row.source(), decision.purpose())
                || !due(row.source(), context.now())) return false;
        return row.source().kind() == Kind.EVENT ||
                decision.eligibleAt() != null && !decision.eligibleAt().isAfter(context.now());
    }

    private boolean activeHold(Context context) {
        return events.activeHold(context.state().scope().sessionId(), context.now().atOffset(ZoneOffset.UTC).toLocalDateTime());
    }

    private Working apply(Context context, Command command) {
        store.retire(command.scope().sessionId(), command.target().source());
        try {
            store.record(new Change(command, context.grant().actorId(), VERSION, context.now()));
        } catch (DuplicateKeyException collision) {
            throw new Collision();
        }
        audit(context, command.id());
        return Working.applied(context.now());
    }

    private Working acknowledge(Context context, Command command, Change receipt) {
        if (!command.equals(receipt.command()) || !context.grant().actorId().equals(receipt.actorId())) return CONFLICT;
        if (!context.supported()) return PENDING;
        require(valid(receipt, context) && current(command) == null, UNAVAILABLE);
        return Working.applied(receipt.removedAt());
    }

    @Override public Replay replay(Scope scope, UUID restoreId, long expectedPosition) {
        require(restoreId != null && expectedPosition >= 0, DENIED);
        return execute(scope, Operation.REPLAY, context -> {
            var window = context.state().window().orElseThrow();
            require(restoreId.equals(window.restoreId()), UNAVAILABLE);
            var binding = LiveRecoveryGuard.binding(window);
            var saved = store.progress(scope.sessionId(), restoreId).orElse(new Progress(binding, 0, false));
            long position = saved.position();
            require(binding.equals(saved.binding()) && position >= 0 && position <= window.steps()
                    && (!saved.verified() || position == window.steps()), UNAVAILABLE);
            if (expectedPosition > position) return new Replay(Outcome.CONFLICT, position, false, null);
            if (!context.supported()) return new Replay(Outcome.PENDING, position, false, null);
            if (expectedPosition < position) {
                var change = step(context, window, expectedPosition + 1).change();
                require(store.receipt(change.command().id()).filter(change::equals).isPresent()
                        && current(change.command()) == null, UNAVAILABLE);
                return new Replay(Outcome.APPLIED, position, saved.verified(), Working.applied(change.removedAt()));
            }
            if (saved.verified()) return new Replay(Outcome.APPLIED, position, true, null);
            Working original = null;
            if (position < window.steps()) {
                var step = step(context, window, position + 1);
                if (!reconcile(step)) return new Replay(Outcome.PENDING, position, false, null);
                original = Working.applied(step.change().removedAt());
                position++;
            }
            boolean verified = position == window.steps() && guard.control().verifyRemaining(window);
            if (!verified && original == null) return new Replay(Outcome.PENDING, position, false, null);
            store.save(scope.sessionId(), restoreId, new Progress(binding, position, verified));
            audit(context, window.evidenceId());
            return new Replay(Outcome.APPLIED, position, verified, original);
        });
    }

    private Step step(Context context, Window window, long position) {
        var step = guard.control().step(window, position);
        require(step != null && window.equals(step.window()) && position == step.position()
                && valid(step.change(), context), UNAVAILABLE);
        return step;
    }

    private boolean reconcile(Step step) {
        var change = step.change();
        var command = change.command();
        var target = command.target();
        var source = target.source();
        var decision = decision(command.scope(), source);
        // A scheduling hold cannot undo a committed retirement. An unresolved preservation conflict can block replay.
        if (decision == null || decision.version() < 1 || decision.purpose() != target.purpose()
                || decision.protection() != Protection.CLEAR && decision.protection() != Protection.SCHEDULING_HOLD) return false;
        var existing = store.receipt(command.id());
        require(existing.isEmpty() || existing.get().equals(change), UNAVAILABLE);
        var row = current(command);
        if (step.presentAtSnapshot()) {
            if (existing.isPresent() || row == null || row.protectedReference() || !row.source().equals(source)) return false;
            store.retire(command.scope().sessionId(), source);
        } else if (row != null) return false;
        if (existing.isEmpty()) store.record(change);
        return true;
    }

    private Row current(Command command) {
        var source = command.target().source();
        return store.lock(command.scope().sessionId(), source.kind(), source.id()).orElse(null);
    }

    private Decision decision(Scope scope, Source source) {
        return guard.control().decisions(scope, List.of(source)).get(source.id());
    }

    private static boolean valid(Change change, Context context) {
        return change != null && change.actorId() != null && change.policyVersion() == VERSION
                && valid(change.command()) && context.state().scope().equals(change.command().scope())
                && precise(change.removedAt()) && !change.removedAt().isAfter(context.now())
                && due(change.command().target().source(), change.removedAt());
    }
    private static boolean valid(Command command) {
        if (command == null || command.id() == null || command.scope() == null || command.target() == null) return false;
        var target = command.target();
        return target.controlVersion() > 0 && valid(target.source(), target.purpose())
                && (target.source().kind() != Kind.ROUNDS || target.source().id().equals(command.scope().sessionId()));
    }
    private static boolean valid(Source source, Purpose purpose) {
        return source != null && source.kind() != null && source.id() != null && source.version() > 0
                && precise(source.at()) && source.digest() != null && source.digest().matches("[0-9a-f]{64}")
                && (source.kind() == Kind.EVENT ? purpose == Purpose.RAW : purpose == Purpose.PERSONAL || purpose == Purpose.FORMAL);
    }
    private static boolean precise(Instant at) { return at != null && at.getNano() % 1_000 == 0; }
    private static boolean due(Source source, Instant at) {
        return source.at() != null && !at.isBefore(source.kind() == Kind.EVENT
                ? source.at().plus(Duration.ofDays(LiveEventRetention.RETENTION_DAYS)) : source.at());
    }

    private void audit(Context context, UUID correlation) {
        var scope = context.state().scope();
        audit.record(new ExecutionAudit.Fact(UUID.randomUUID(), new ExecutionAudit.Scope(scope.installationId(),
                scope.organizationId()), context.grant().actorId(), ExecutionAudit.Purpose.GOVERNANCE,
                ExecutionAudit.Resource.LIVE_SESSION, scope.sessionId(), ExecutionAudit.Operation.ENFORCE_RETENTION,
                ExecutionAudit.Outcome.APPLIED, correlation, VERSION, context.grant().auditUntil()));
    }

    private record Context(State state, Grant grant, Instant now) {
        boolean supported() { return grant.policyVersion() == VERSION; }
    }
    private boolean authorized(Grant grant) {
        return grant != null && grant.actorId() != null && grant.auditUntil() != null
                && grant.auditUntil().isAfter(clock.instant());
    }

    private Context context(State state, Grant grant) {
        return new Context(state, grant, events.databaseTime().toInstant(ZoneOffset.UTC));
    }

    private static final class Collision extends RuntimeException { }

    private <T> T execute(Scope scope, Operation operation, Function<Context, T> work) {
        return execute(scope, operation, work, null);
    }

    private <T> T inTransaction(Scope scope, Operation operation, Function<Context, T> work) {
        return transaction.execute(status -> {
            try {
                var grant = guard.control().authorize(scope, operation);
                require(authorized(grant) && events.lockSession(scope.sessionId(), false), DENIED);
                var state = guard.state(scope.sessionId(), true);
                require(scope.equals(state.scope()), DENIED);
                if (operation != Operation.REPLAY) require(guard.ready(state), UNAVAILABLE);
                return work.apply(context(state, grant));
            } catch (Collision | Failure known) {
                throw known;
            } catch (RuntimeException failure) {
                throw new Failure(UNAVAILABLE);
            }
        });
    }

    private <T> T execute(Scope scope, Operation operation, Function<Context, T> work, Function<Context, T> reread) {
        require(scope != null && scope.installationId() != null && scope.sessionId() != null, DENIED);
        require(!TransactionSynchronizationManager.isActualTransactionActive(), UNAVAILABLE);
        String outcome = "unavailable";
        try {
            T result;
            try {
                result = inTransaction(scope, operation, work);
            } catch (Collision collision) {
                // The global command key may race across sessions. Re-authorize after rollback.
                require(reread != null, UNAVAILABLE);
                result = inTransaction(scope, operation, reread);
            }
            outcome = result instanceof Working w ? w.outcome().name() : result instanceof Replay r ? r.outcome().name()
                    : result instanceof Preview p && p.pending() > 0 ? "pending" : "completed";
            return result;
        } catch (Failure failure) {
            outcome = failure.getMessage();
            throw failure;
        } catch (RuntimeException failure) {
            throw new Failure(UNAVAILABLE);
        } finally {
            try {
                metrics.counter("quizmaker.live.retention", "operation", operation.name().toLowerCase(Locale.ROOT),
                        "outcome", outcome.toLowerCase(Locale.ROOT)).increment();
            } catch (RuntimeException ignored) { /* Observations cannot change committed effects. */ }
        }
    }
    private static void require(boolean condition, Failure.Reason reason) {
        if (!condition) throw new Failure(reason);
    }
}
