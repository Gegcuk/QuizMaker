package uk.gegc.quizmaker.features.learning.application.impl;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Objects;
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
import uk.gegc.quizmaker.features.learning.application.LearningRestoreControl.Erasure;
import uk.gegc.quizmaker.features.learning.application.LearningRestoreControl.Receipt;
import uk.gegc.quizmaker.features.learning.application.LearningRestoreControl.Window;
import uk.gegc.quizmaker.features.learning.application.LearningRetention;
import uk.gegc.quizmaker.features.learning.application.LearningRetentionAuthority;
import uk.gegc.quizmaker.features.learning.application.LearningRetentionAuthority.Action;
import uk.gegc.quizmaker.features.learning.application.LearningRetentionAuthority.Grant;
import uk.gegc.quizmaker.features.learning.domain.model.LearningRetentionException;
import uk.gegc.quizmaker.features.learning.infra.repository.JdbcLearningErasureGraph;
import uk.gegc.quizmaker.features.learning.infra.repository.JdbcLearningRetention;
import uk.gegc.quizmaker.features.learning.infra.repository.JdbcLearningRetention.Checkpoint;
import uk.gegc.quizmaker.features.learning.infra.repository.JdbcLearningRetention.Status;
import uk.gegc.quizmaker.features.learning.infra.repository.JdbcLearningRetention.Work;

import static uk.gegc.quizmaker.features.learning.application.LearningRestoreControl.Evidence.*;
import static uk.gegc.quizmaker.features.learning.application.LearningRetentionAuthority.Protection.CLEAR;
import static uk.gegc.quizmaker.features.learning.application.LearningRetentionAuthority.Protection.UNKNOWN;
import static uk.gegc.quizmaker.features.learning.domain.model.LearningRetentionException.Reason.*;
import static uk.gegc.quizmaker.features.learning.domain.model.LearningRetentionException.require;

@Service
public class LearningRetentionServiceImpl implements LearningRetention {
    private static final Status EMPTY = new Status(0, 0, null, null);
    private static final int POLICY = 1;
    private static final int RECEIPT_PAGE = 16;
    private final JdbcLearningRetention store;
    private final JdbcLearningErasureGraph graph;
    private final LearningRecoveryGate gate;
    private final Optional<LearningRetentionAuthority> authority;
    private final ExecutionAuditService audit;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate tx;

    public LearningRetentionServiceImpl(JdbcLearningRetention store, JdbcLearningErasureGraph graph,
            LearningRecoveryGate gate, Optional<LearningRetentionAuthority> authority, ExecutionAuditService audit,
            Clock clock, MeterRegistry metrics, PlatformTransactionManager transactions) {
        this.store = store;
        this.graph = graph;
        this.gate = gate;
        this.authority = authority;
        this.audit = audit;
        this.clock = clock;
        this.metrics = metrics;
        tx = AttemptTransactions.readCommitted(transactions);
        tx.setTimeout(15);
        if (authority.isPresent()) {
            Gauge.builder("quizmaker.learning.retention.oldest_pending_ms", this, LearningRetentionServiceImpl::oldestPendingMillis)
                    .register(metrics);
        }
    }

    @Override public Preview preview(Scope scope) {
        return run(scope, "preview", () -> {
            var grant = grant(scope, Action.PREVIEW, null, null);
            require(gate.window(scope.learnerId()).isEmpty(), UNAVAILABLE);
            var fence = store.lock(scope.learnerId(), false, false);
            var blocker = blocker(grant);
            if (blocker == null) {
                blocker = fence.workId() == null ? graph.blocker(scope.learnerId(), false) : Blocker.CHANGED;
            }
            return new Preview(fence.version(), blocker == null ? graph.counts(scope.learnerId()) : Map.of(), blocker);
        });
    }

    @Override public Progress erase(Step step) {
        require(step != null && step.requestId() != null && step.previewVersion() != null
                && step.position() >= 0 && step.position() < Long.MAX_VALUE, INVALID_INPUT);
        return run(step.scope(), "erase", () -> eraseStep(step));
    }

    private Progress eraseStep(Step step) {
        var scope = step.scope();
        var grant = grant(scope, Action.ERASE, step.requestId(), step.previewVersion());
        UUID learner = scope.learnerId();
        store.serializeErasure(learner);
        var restored = gate.window(learner);
        if (restored.isPresent()) return recoveredReceipt(step, grant, restored.orElseThrow());
        var fence = store.lock(learner, true, true);
        var saved = store.work(step.requestId());
        var blocker = blocker(grant);
        if (saved.isPresent()) {
            var work = saved.orElseThrow();
            require(matches(work, step, grant.actorId()), CONFLICT);
            var replay = store.receipt(step);
            if (replay.isPresent() && blocker != Blocker.UNCLASSIFIED) return progress(replay.orElseThrow(), null);
            if (blocker != null) return progress(work.status(), blocker);
            require(step.position() == work.status().nextStep() && work.status().completedAt() == null
                    && step.requestId().equals(fence.workId()) && work.version().equals(fence.version()), CONFLICT);
        } else {
            require(step.position() == 0, CONFLICT);
            if (blocker != null) return progress(EMPTY, blocker);
            if (!fence.version().equals(step.previewVersion()) || fence.workId() != null) {
                return progress(EMPTY, Blocker.CHANGED);
            }
            blocker = graph.blocker(learner, false);
            if (blocker != null) return progress(EMPTY, blocker);
            store.create(step, grant.actorId(), now());
            store.mark(learner, fence.version(), step.requestId());
        }

        var prior = saved.map(JdbcLearningRetention.Work::status).orElse(EMPTY);
        var batch = graph.eraseBatch(learner, saved.map(JdbcLearningRetention.Work::phase).orElse(0));
        Instant at = now();
        var original = prior.firstErasedAt() != null ? prior.firstErasedAt() : batch.removed() > 0 ? at : null;
        var status = new Status(step.position() + 1, Math.addExact(prior.removedRows(), batch.removed()), original,
                batch.complete() ? at : null);
        store.advance(step, batch.phase(), status, at);
        if (batch.removed() > 0) recordAudit(scope, step.requestId(), grant);
        if (batch.complete()) store.mark(learner, UUID.randomUUID(), null);
        return progress(status, null);
    }

    @Override public Progress progress(Scope scope, UUID requestId) {
        require(requestId != null, INVALID_INPUT);
        return run(scope, "progress", () -> {
            var grant = grant(scope, Action.STATUS, requestId, null);
            gate.window(scope.learnerId()).ifPresent(window -> requireRecovered(window, scope, requestId));
            var work = store.work(requestId)
                    .filter(value -> value.scope().equals(scope) && value.actor().equals(grant.actorId()))
                    .orElseThrow(() -> new LearningRetentionException(UNAVAILABLE));
            return progress(work.status(), work.status().completedAt() == null ? blocker(grant) : null);
        });
    }

    private Progress recoveredReceipt(Step step, Grant grant, Window window) {
        requireRecovered(window, step.scope(), step.requestId());
        require(grant.policyVersion() == POLICY && grant.protection() != UNKNOWN, UNAVAILABLE);
        var work = store.work(step.requestId()).orElseThrow(() -> new LearningRetentionException(UNAVAILABLE));
        require(matches(work, step, grant.actorId()), CONFLICT);
        require(step.position() < work.status().nextStep(), CONFLICT);
        return progress(store.receipt(step).orElseThrow(() -> new LearningRetentionException(UNAVAILABLE)), null);
    }

    private void requireRecovered(Window window, Scope scope, UUID requestId) {
        require(window.scope().equals(scope) && window.erasure() != null
                && window.erasure().requestId().equals(requestId) && gate.complete(window), UNAVAILABLE);
    }

    private static boolean matches(Work work, Step step, UUID actor) {
        return work.scope().equals(step.scope()) && work.version().equals(step.previewVersion())
                && work.actor().equals(actor);
    }

    @Override public Recovery replay(Scope scope, UUID restoreId) {
        require(restoreId != null, INVALID_INPUT);
        return run(scope, "replay", () -> replayStep(scope, restoreId));
    }

    private Recovery replayStep(Scope scope, UUID restoreId) {
        var grant = grant(scope, Action.REPLAY, restoreId, null);
        var learner = scope.learnerId();
        store.serializeErasure(learner);
        var window = gate.window(learner).filter(found -> found.scope().equals(scope)
                && found.restoreId().equals(restoreId)).orElseThrow(() -> new LearningRetentionException(UNAVAILABLE));
        var proof = window.erasure();
        var original = proof == null ? null : proof.firstErasedAt();
        if (window.evidence() == PENDING || grant.policyVersion() != POLICY || grant.protection() == UNKNOWN) {
            return recovery(State.PENDING, original);
        }

        if (grant.protection() != CLEAR) {
            return recovery(gate.complete(window) ? State.COMPLETE : State.PENDING, original);
        }

        // The learner fence is still authoritative for replay when the account row has been removed.
        var fence = store.lock(learner, true, true);
        var binding = LearningRecoveryGate.binding(window);
        var prior = store.checkpoint(learner, restoreId);
        if (prior.isPresent() && !prior.orElseThrow().binding().equals(binding)) {
            var older = prior.orElseThrow();
            require(proof != null && older.receiptPosition() == 0
                    && older.binding().equals(LearningRecoveryGate.originalBinding(window)), UNAVAILABLE);
            // Normal writes may have resumed after legacy completion. Only an active restore fence
            // proves that this unfinished checkpoint still belongs to the fenced graph.
            if (older.complete() || !restoreId.equals(fence.workId())) return recovery(State.PENDING, original);
            prior = Optional.empty();
        }
        if (prior.isPresent() && prior.orElseThrow().complete()) {
            require(gate.complete(window), UNAVAILABLE);
            return recovery(State.COMPLETE, original);
        }
        if (window.evidence() == VERIFIED_EMPTY) {
            if (fence.workId() != null) return recovery(State.PENDING, null);
            store.checkpoint(learner, restoreId, new Checkpoint(binding, 0, 0, true));
            return recovery(State.COMPLETE, null);
        }

        if (prior.isEmpty()) {
            if (graph.blocker(learner, true) != null) return recovery(State.PENDING, original);
            store.mark(learner, fence.version(), restoreId);
        } else {
            require(restoreId.equals(fence.workId()), UNAVAILABLE);
        }

        var checkpoint = prior.orElse(new Checkpoint(binding, 0, 0, false));
        require(checkpoint.receiptPosition() <= proof.steps(), UNAVAILABLE);
        if (checkpoint.receiptPosition() < proof.steps()) {
            long position = recoverReceipts(window, checkpoint.receiptPosition());
            store.checkpoint(learner, restoreId, new Checkpoint(binding, 0, position, false));
            return recovery(position > checkpoint.receiptPosition() ? State.IN_PROGRESS : State.PENDING, original);
        }

        require(store.originalReceipt(proof.requestId(), proof.steps() - 1)
                .map(JdbcLearningRetention::receiptStatus).filter(finalStatus(proof)::equals).isPresent(), UNAVAILABLE);
        var batch = graph.eraseBatch(learner, checkpoint.phase());
        if (batch.removed() > 0) recordAudit(scope, restoreId, grant);
        if (batch.complete()) {
            store.saveStatus(proof.requestId(), batch.phase(), finalStatus(proof));
            store.mark(learner, UUID.randomUUID(), null);
        }
        store.checkpoint(learner, restoreId, new Checkpoint(binding, batch.phase(), proof.steps(), batch.complete()));
        return recovery(batch.complete() ? State.COMPLETE : State.IN_PROGRESS, original);
    }

    private long recoverReceipts(Window window, long position) {
        var proof = window.erasure();
        int limit = (int) Math.min(RECEIPT_PAGE, proof.steps() - position);
        var receipts = gate.receipts(window, position, limit);
        if (receipts == null || receipts.size() != limit) return position;
        var saved = store.work(proof.requestId());
        var original = new Step(window.scope(), proof.requestId(), proof.previewVersion(), 0);
        if (saved.isPresent()) {
            var work = saved.orElseThrow();
            require(matches(work, original, proof.actorId()) && proof.startedAt().equals(work.startedAt())
                    && work.status().nextStep() <= proof.steps(), UNAVAILABLE);
        } else {
            require(position == 0, UNAVAILABLE);
            store.create(original, proof.actorId(), proof.startedAt());
        }

        Receipt previous = position == 0 ? null : store.originalReceipt(proof.requestId(), position - 1)
                .orElseThrow(() -> new LearningRetentionException(UNAVAILABLE));
        for (var receipt : receipts) {
            require(validReceipt(proof, receipt, previous, position), UNAVAILABLE);
            var local = store.originalReceipt(proof.requestId(), position);
            require(local.isEmpty() || local.orElseThrow().equals(receipt), UNAVAILABLE);
            if (local.isEmpty()) store.insertReceipt(proof.requestId(), receipt);
            if (saved.isPresent() && saved.orElseThrow().status().nextStep() == position + 1) {
                require(saved.orElseThrow().status().equals(JdbcLearningRetention.receiptStatus(receipt)), UNAVAILABLE);
            }
            previous = receipt;
            position++;
        }
        return position;
    }

    private static boolean validReceipt(Erasure proof, Receipt receipt, Receipt previous, long position) {
        if (receipt == null || receipt.position() != position || receipt.recordedAt() == null
                || receipt.recordedAt().isBefore(previous == null ? proof.startedAt() : previous.recordedAt())
                || receipt.recordedAt().isAfter(proof.completedAt())
                || receipt.removedRows() < (previous == null ? 0 : previous.removedRows())
                || receipt.removedRows() > proof.removedRows()
                || !Objects.equals(receipt.firstErasedAt(), receipt.removedRows() == 0 ? null : proof.firstErasedAt())
                || receipt.firstErasedAt() != null && receipt.recordedAt().isBefore(receipt.firstErasedAt())) {
            return false;
        }
        if (receipt.removedRows() > 0 && (previous == null || previous.removedRows() == 0)
                && !proof.firstErasedAt().equals(receipt.recordedAt())) return false;
        if (position + 1 < proof.steps()) return receipt.completedAt() == null;
        return proof.completedAt().equals(receipt.recordedAt())
                && finalStatus(proof).equals(JdbcLearningRetention.receiptStatus(receipt));
    }

    private static Status finalStatus(Erasure proof) {
        return new Status(proof.steps(), proof.removedRows(), proof.firstErasedAt(), proof.completedAt());
    }

    private double oldestPendingMillis() {
        try {
            return store.oldestPending().map(start -> Math.max(0, Duration.between(start, now()).toMillis())).orElse(0L);
        } catch (RuntimeException failure) {
            return Double.NaN;
        }
    }

    private void recordAudit(Scope scope, UUID request, Grant grant) {
        audit.record(new ExecutionAudit.Fact(UUID.randomUUID(), new ExecutionAudit.Scope(scope.installationId(), null),
                grant.actorId(), ExecutionAudit.Purpose.GOVERNANCE, ExecutionAudit.Resource.LEARNING, scope.learnerId(),
                ExecutionAudit.Operation.ENFORCE_RETENTION, ExecutionAudit.Outcome.APPLIED, request,
                grant.policyVersion(), grant.auditUntil()));
    }

    private Grant grant(Scope scope, Action action, UUID request, UUID version) {
        var grant = authority.orElseThrow(() -> new LearningRetentionException(UNAVAILABLE))
                .lock(scope, action, request, version);
        require(grant != null && grant.actorId() != null && grant.auditUntil() != null
                && grant.protection() != null, UNAVAILABLE);
        return grant;
    }

    private static Blocker blocker(Grant grant) {
        if (grant.policyVersion() != POLICY || grant.protection() == UNKNOWN) return Blocker.UNCLASSIFIED;
        return grant.protection() == CLEAR ? null : Blocker.PROTECTED;
    }

    private <T> T run(Scope scope, String operation, Supplier<T> command) {
        require(scope != null && scope.installationId() != null && scope.learnerId() != null, INVALID_INPUT);
        require(!TransactionSynchronizationManager.isActualTransactionActive(), TRANSACTION_REQUIRED);
        String outcome = "unavailable";
        try {
            var result = tx.execute(status -> {
                try { return command.get(); }
                catch (LearningRetentionException failure) { throw failure; }
                catch (RuntimeException failure) { throw new LearningRetentionException(UNAVAILABLE); }
            });
            if (result instanceof Progress progress) outcome = progress.state().name();
            else if (result instanceof Recovery recovery) outcome = recovery.state().name();
            else outcome = "previewed";
            return result;
        } catch (LearningRetentionException failure) {
            outcome = failure.reason().name();
            throw failure;
        } catch (RuntimeException failure) {
            throw new LearningRetentionException(UNAVAILABLE);
        } finally {
            try { metrics.counter("quizmaker.learning.retention", "operation", operation, "outcome", outcome).increment(); }
            catch (RuntimeException ignored) { /* Optional telemetry cannot change the outcome. */ }
        }
    }

    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }

    private static Progress progress(Status status, Blocker blocker) {
        var state = blocker != null ? State.PENDING : status.completedAt() == null ? State.IN_PROGRESS : State.COMPLETE;
        var original = status.firstErasedAt();
        return new Progress(state, blocker, status.nextStep(), status.removedRows(), original, status.completedAt(),
                deadline(original), backup(original));
    }

    private static Recovery recovery(State state, Instant original) {
        return new Recovery(state, original, deadline(original), backup(original));
    }

    private static Instant deadline(Instant original) {
        return original == null ? null : original.plus(30, ChronoUnit.DAYS);
    }

    private static Backup backup(Instant original) {
        return original == null ? Backup.NOT_STARTED : Backup.PENDING_VERIFICATION;
    }
}
