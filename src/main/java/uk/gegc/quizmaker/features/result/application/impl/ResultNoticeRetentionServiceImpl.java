package uk.gegc.quizmaker.features.result.application.impl;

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
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRestoreControl;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRestoreControl.DiagnosticSuccessor;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRestoreControl.Window;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetention;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetentionAuthority;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetentionAuthority.Action;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetentionAuthority.Grant;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetentionAuthority.Protection;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultEventException;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.Channel;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeMailRepository;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeRepository;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeRetentionRepository;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeRetentionRepository.Checkpoint;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeRetentionRepository.ReplayDelivery;

import static uk.gegc.quizmaker.features.result.domain.model.notification.ResultEventException.Reason.*;

@Service
public class ResultNoticeRetentionServiceImpl implements ResultNoticeRetention {
    private static final int MAX_PAGE = 100;
    private static final int RETENTION_POLICY = 1;
    private final ResultNoticeRetentionRepository store;
    private final ResultNoticeRepository notices;
    private final ResultNoticeMailRepository mail;
    private final Optional<ResultNoticeRetentionAuthority> authority;
    private final Optional<ResultNoticeRestoreControl> restore;
    private final ResultNoticeRetentionGuard guard;
    private final ExecutionAuditService audit;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate tx;

    public ResultNoticeRetentionServiceImpl(ResultNoticeRetentionRepository store, ResultNoticeRepository notices,
            ResultNoticeMailRepository mail, Optional<ResultNoticeRetentionAuthority> authority,
            Optional<ResultNoticeRestoreControl> restore, ResultNoticeRetentionGuard guard,
            ExecutionAuditService audit, Clock clock, MeterRegistry metrics, PlatformTransactionManager transactions) {
        this.store = store;
        this.notices = notices;
        this.mail = mail;
        this.authority = authority;
        this.restore = restore;
        this.guard = guard;
        this.audit = audit;
        this.clock = clock;
        this.metrics = metrics;
        this.tx = AttemptTransactions.readCommitted(transactions);
    }

    @Override public Page preview(Scope scope, UUID afterDelivery, int limit) {
        validatePage(scope, limit);
        return execute(() -> {
            requireClear(grant(scope, Action.PREVIEW, null));
            guard.requireReady(scope.recipient());
            var candidates = store.scan(scope.recipient(), afterDelivery, limit + 1);
            var eligible = new ArrayList<Target>();
            int count = Math.min(limit, candidates.size());
            Instant now = now();
            for (int i = 0; i < count; i++) {
                var target = candidates.get(i).target();
                if (target != null && due(target, now) && clear(grant(scope, Action.PREVIEW, target))) {
                    eligible.add(target);
                }
            }
            return new Page(eligible, candidates.size() > limit ? candidates.get(limit - 1).deliveryId() : null);
        });
    }

    @Override public boolean eligible(Scope scope, Target target) {
        ResultEventException.require(scope != null && target != null, INVALID_INPUT);
        return execute(() -> {
            var grant = grant(scope, Action.PREVIEW, target);
            guard.requireReady(scope.recipient());
            return clear(grant) && due(target, now()) && store.matches(new Command(target.id(), scope, target));
        });
    }

    @Override public Outcome remove(Command command) {
        ResultEventException.require(command != null, INVALID_INPUT);
        return observed("working", () -> execute(() -> {
            var scope = command.scope();
            var grant = grant(scope, Action.REMOVE, command.target());
            guard.requireReady(scope.recipient());
            if (!clear(grant)) return priorOutcome(command).orElse(Outcome.PENDING);
            lock(scope.recipient());
            var prior = priorOutcome(command);
            if (prior.isPresent()) return prior.get();
            Instant now = now();
            if (!due(command.target(), now) || !store.matches(command)) return Outcome.PENDING;
            commit(new Change(command, now), grant, false);
            return Outcome.APPLIED;
        }));
    }

    private Optional<Outcome> priorOutcome(Command command) {
        return store.change(command.id()).map(prior ->
                prior.command().equals(command) ? Outcome.APPLIED : Outcome.CONFLICT);
    }

    @Override public CancellationPage closeSuppressed(Command removal, UUID afterDelivery, int limit) {
        ResultEventException.require(removal != null && removal.target().kind() == Kind.RECIPIENT, INVALID_INPUT);
        var scope = removal.scope();
        validatePage(scope, limit);
        return execute(() -> {
            requireClear(grant(scope, Action.REMOVE, removal.target()));
            guard.requireReady(scope.recipient());
            lock(scope.recipient());
            ResultEventException.require(priorOutcome(removal).filter(Outcome.APPLIED::equals).isPresent(), UNAVAILABLE);
            return closePage(scope.recipient(), afterDelivery, limit);
        });
    }

    private CancellationPage closePage(UUID recipient, UUID afterDelivery, int limit) {
        var deliveries = store.deliveryPage(recipient, afterDelivery, limit + 1);
        int count = Math.min(limit, deliveries.size());
        int cancelled = store.cancelSuppressed(recipient, deliveries.subList(0, count));
        return new CancellationPage(cancelled, deliveries.size() > limit ? deliveries.get(count - 1) : null);
    }

    private enum ReplayStep { COMPLETE, ADVANCED, WAITING }

    @Override public boolean replay(Scope scope, UUID restoreId, int limit) {
        validatePage(scope, limit);
        ResultEventException.require(restoreId != null, INVALID_INPUT);
        return observed("replay", () -> {
            for (int i = 0; i < limit; i++) {
                var step = execute(() -> replayStep(scope, restoreId));
                if (step == ReplayStep.COMPLETE) return Outcome.APPLIED;
                if (step == ReplayStep.WAITING) break;
            }
            return Outcome.PENDING;
        }) == Outcome.APPLIED;
    }

    private ReplayStep replayStep(Scope scope, UUID restoreId) {
        requireReplayGrant(grant(scope, Action.REPLAY, null));
        var window = guard.windows(scope.recipient()).stream().filter(current -> current.restoreId().equals(restoreId)
                && current.scope().equals(scope)).findFirst().orElseThrow(() -> new ResultEventException(UNAVAILABLE));
        lock(scope.recipient());
        String binding = ResultNoticeRetentionGuard.binding(window);
        var checkpoint = store.checkpoint(restoreId);
        long position = checkpoint.map(Checkpoint::position).orElse(window.after());
        ResultEventException.require(position >= window.after() && position <= window.through()
                && checkpoint.map(c -> c.binding().equals(binding)).orElse(true), CORRUPT);
        var cancellation = checkpoint.map(Checkpoint::cancellationCommand);
        if (position == window.through()) {
            ResultEventException.require(cancellation.isEmpty(), CORRUPT);
            if (checkpoint.isEmpty()) {
                store.saveCheckpoint(restoreId, checkpoint, new Checkpoint(binding, position, null, null));
            }
            return ReplayStep.COMPLETE;
        }

        long next = position + 1;
        var control = restore.orElseThrow();
        var entry = control.entry(window, next);
        ResultEventException.require(entry != null && entry.position() == next && entry.change() != null, UNAVAILABLE);
        var change = entry.change();
        var command = change.command();
        var target = command.target();
        ResultEventException.require(command.scope().equals(scope) && !change.erasedAt().isAfter(now())
                && due(target, change.erasedAt()), CORRUPT);
        var grant = grant(scope, Action.REPLAY, target);
        requireReplayGrant(grant);
        var prior = store.change(command.id());
        ResultEventException.require(cancellation.isEmpty() || (target.kind() == Kind.RECIPIENT
                && cancellation.filter(command.id()::equals).isPresent() && prior.isPresent()), CORRUPT);
        ResultEventException.require(prior.map(change::equals).orElse(true), CORRUPT);
        Optional<DiagnosticSuccessor> successor = target.diagnostic()
                ? control.diagnosticSuccessor(window, change) : Optional.empty();
        UUID afterDelivery = null;
        if (successor.isPresent()) {
            if (!replayAgainstSuccessor(window, change, successor.orElseThrow())) return ReplayStep.WAITING;
            if (prior.isEmpty()) recordChange(change, grant, true);
        } else if (prior.isPresent()) {
            if (target.kind() == Kind.RECIPIENT) {
                afterDelivery = closePage(scope.recipient(), checkpoint.map(Checkpoint::afterDelivery).orElse(null),
                        MAX_PAGE).nextDelivery();
            }
        } else {
            if (target.diagnostic() && !canReplayDiagnostic(command, window)) return ReplayStep.WAITING;
            // Verified absence describes the original snapshot. Independent delivery
            // reconciliation can materialize the exact diagnostic record before replay.
            boolean present = (!entry.verifiedAbsent() || target.diagnostic()) && store.matches(command);
            ResultEventException.require(present || (entry.verifiedAbsent() && store.absent(command)), CORRUPT);
            afterDelivery = commit(change, grant, true);
        }
        var updated = afterDelivery == null ? new Checkpoint(binding, next, null, null)
                : new Checkpoint(binding, position, command.id(), afterDelivery);
        store.saveCheckpoint(restoreId, checkpoint, updated);
        return updated.position() == window.through() ? ReplayStep.COMPLETE : ReplayStep.ADVANCED;
    }

    private boolean canReplayDiagnostic(Command command, Window window) {
        return switch (store.replayDelivery(command)) {
            case CLOSED -> true;
            case NEEDS_MANUAL_RETRY_RECONCILIATION -> restore.orElseThrow().deliveryReconciled(window);
            case UNRESOLVED -> {
                if (!store.closeSuppressedReplayDelivery(command)) yield false;
                ResultEventException.require(store.replayDelivery(command) == ReplayDelivery.CLOSED, CORRUPT);
                yield true;
            }
        };
    }

    private boolean replayAgainstSuccessor(Window window, Change change, DiagnosticSuccessor successor) {
        return restore.orElseThrow().deliveryReconciled(window)
                && successor.endedAt().isAfter(change.erasedAt()) && !successor.endedAt().isAfter(now())
                && store.eraseHistoricalDiagnostic(change, successor);
    }

    @Override public Progress progress(Command command) {
        ResultEventException.require(command != null, INVALID_INPUT);
        return execute(() -> {
            requireClear(grant(command.scope(), Action.REPORT, command.target()));
            var windows = guard.windows(command.scope().recipient());
            Stage replay = windows.isEmpty() ? Stage.NOT_APPLICABLE
                    : guard.complete(windows) ? Stage.COMPLETE : Stage.PENDING;
            var receipt = store.change(command.id()).filter(change -> change.command().equals(command));
            Instant erased = receipt.map(Change::erasedAt).orElse(null);
            if (erased != null) {
                try {
                    metrics.timer("quizmaker.result.notice.retention.pending", "stage", "backup")
                            .record(Duration.between(erased, now()));
                } catch (RuntimeException ignored) { /* Metrics do not affect progress. */ }
            }
            return new Progress(erased == null ? Stage.PENDING : Stage.COMPLETE, replay,
                    erased == null ? Stage.NOT_APPLICABLE : Stage.PENDING,
                    erased, erased == null ? null : erased.plus(30, ChronoUnit.DAYS));
        });
    }

    private void lock(UUID recipient) {
        store.lockScope(recipient);
        if (store.hasAccount(recipient)) {
            // Same channel-before-recipient order as the dispatcher. The channel lock spans
            // provider handoff on the sending side, so committed suppression fences future sends.
            mail.lockHandoff(recipient, Channel.SCORE);
            mail.lockHandoff(recipient, Channel.CERTIFICATE);
            notices.lockRecipient(recipient);
        }
    }

    private UUID commit(Change change, Grant grant, boolean replay) {
        store.erase(change);
        var command = change.command();
        var scope = command.scope();
        UUID afterDelivery = null;
        if (command.target().kind() == Kind.NOTICE) {
            store.deliveryForNotice(scope.recipient(), command.target().id())
                    .ifPresent(delivery -> store.cancelSuppressed(scope.recipient(), List.of(delivery)));
        } else if (command.target().kind() == Kind.RECIPIENT) {
            afterDelivery = closePage(scope.recipient(), null, MAX_PAGE).nextDelivery();
        }
        recordChange(change, grant, replay);
        return afterDelivery;
    }

    private void recordChange(Change change, Grant grant, boolean replay) {
        var command = change.command();
        var scope = command.scope();
        store.record(change);
        audit.record(new ExecutionAudit.Fact(replay ? UUID.randomUUID() : command.id(),
                new ExecutionAudit.Scope(scope.installation(), scope.organization()), grant.actor(),
                ExecutionAudit.Purpose.GOVERNANCE, ExecutionAudit.Resource.NOTIFICATION, command.target().id(),
                ExecutionAudit.Operation.ENFORCE_RETENTION, ExecutionAudit.Outcome.APPLIED, command.id(),
                grant.policyVersion(), grant.auditUntil()));
    }

    private Grant grant(Scope scope, Action action, Target target) {
        var grant = authority.orElseThrow(() -> new ResultEventException(UNAVAILABLE)).lock(scope, action, target);
        ResultEventException.require(grant != null && grant.actor() != null && grant.policyVersion() > 0
                && grant.auditUntil() != null && grant.protection() != null, UNAVAILABLE);
        return grant;
    }

    private static boolean clear(Grant grant) {
        return grant.policyVersion() == RETENTION_POLICY && grant.protection() == Protection.CLEAR;
    }

    private static void requireClear(Grant grant) {
        ResultEventException.require(clear(grant), UNAVAILABLE);
    }

    private static void requireReplayGrant(Grant grant) {
        ResultEventException.require(grant.policyVersion() == RETENTION_POLICY
                && (grant.protection() == Protection.CLEAR || grant.protection() == Protection.SCHEDULED_HOLD), UNAVAILABLE);
    }

    private static boolean due(Target target, Instant now) {
        return !target.diagnostic() || !target.at().isAfter(now.minus(90, ChronoUnit.DAYS));
    }

    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }

    private static void validatePage(Scope scope, int limit) {
        ResultEventException.require(scope != null && limit > 0 && limit <= MAX_PAGE, INVALID_INPUT);
    }

    private <T> T execute(Supplier<T> operation) {
        ResultEventException.require(!TransactionSynchronizationManager.isActualTransactionActive(), INVALID_INPUT);
        try {
            return tx.execute(status -> {
                try { return operation.get(); }
                catch (ResultEventException failure) { throw failure; }
                catch (RuntimeException failure) { throw new ResultEventException(UNAVAILABLE); }
            });
        } catch (ResultEventException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new ResultEventException(UNAVAILABLE);
        }
    }

    private Outcome observed(String action, Supplier<Outcome> operation) {
        try {
            var outcome = operation.get();
            count(action, outcome.name());
            return outcome;
        } catch (ResultEventException failure) {
            count(action, failure.reason().name());
            throw failure;
        }
    }

    private void count(String action, String outcome) {
        try { metrics.counter("quizmaker.result.notice.retention", "action", action, "outcome", outcome).increment(); }
        catch (RuntimeException ignored) { /* Metrics do not affect committed evidence. */ }
    }
}
