package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.AttemptLifecycleService;
import uk.gegc.quizmaker.features.attempt.application.DraftCleanupAuthority;
import uk.gegc.quizmaker.features.attempt.application.DraftCleanupService;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraft.Intent;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.DraftCleanup;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.DraftCleanup.Candidate;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.DraftCleanup.Eligibility;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.DraftCleanup.Progress;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.LifecycleState;
import uk.gegc.quizmaker.features.attempt.domain.repository.DraftCleanupRepository;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;

import static uk.gegc.quizmaker.features.attempt.application.DraftCleanupService.Failure.Reason.*;

@Service
public class DraftCleanupServiceImpl implements DraftCleanupService {
    private static final int MAX_BATCH = 100;

    private final DraftCleanupRepository repository;
    private final AttemptLifecycleService lifecycle;
    private final List<DraftCleanupAuthority> authorities;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public DraftCleanupServiceImpl(DraftCleanupRepository repository, AttemptLifecycleService lifecycle,
                                   List<DraftCleanupAuthority> authorities, Clock clock, MeterRegistry metrics,
                                   PlatformTransactionManager manager) {
        this.repository = repository;
        this.lifecycle = lifecycle;
        this.authorities = List.copyOf(authorities);
        this.clock = clock;
        this.metrics = metrics;
        transaction = AttemptTransactions.readCommitted(manager);
    }

    @Override
    public Progress runBatch(UUID sweepId, UUID attemptId, int limit) {
        try {
            if (sweepId == null || attemptId == null || limit < 1 || limit > MAX_BATCH)
                throw new Failure(INVALID);
            if (TransactionSynchronizationManager.isActualTransactionActive())
                throw new Failure(CALLER_TRANSACTION);
            if (authorities.size() != 1) throw new Failure(AUTHORITY_UNAVAILABLE);

            var batch = execute(() -> loadBatch(sweepId, attemptId, limit));
            var progress = batch.progress();
            for (int index = 0; index < batch.candidates().size(); index++) {
                var draft = batch.candidates().get(index);
                var expected = progress;
                boolean last = batch.exhausted() && index == batch.candidates().size() - 1;
                progress = execute(() -> process(sweepId, attemptId, expected, draft, last));
                record(progress.removed() > expected.removed() ? "removed" : "deferred", draft);
            }
            return progress;
        } catch (Failure failure) {
            record(failure.reason().name().toLowerCase(Locale.ROOT), null);
            throw failure;
        }
    }

    private Batch loadBatch(UUID sweepId, UUID attemptId, int limit) {
        lifecycle.lock(attemptId);
        repository.beginSweep(sweepId, attemptId);
        var progress = locked(sweepId, attemptId);
        if (progress.complete()) return new Batch(progress, List.of(), true);
        var scanned = repository.scan(attemptId, progress.afterItem(), limit + 1);
        if (scanned.isEmpty()) {
            var completed = new Progress(progress.afterItem(), progress.examined(), progress.removed(), true);
            repository.saveProgress(sweepId, completed);
            return new Batch(completed, List.of(), true);
        }
        return new Batch(progress, scanned.subList(0, Math.min(limit, scanned.size())), scanned.size() <= limit);
    }

    private Progress process(UUID sweepId, UUID attemptId, Progress expected, Candidate draft, boolean last) {
        var attempt = lifecycle.lock(attemptId);
        if (!expected.equals(locked(sweepId, attemptId))) throw new Failure(CONFLICT);
        var eligibility = authorities.get(0).currentEligibility(draft, attempt);
        boolean removed = eligibility.filter(fact -> permits(fact, draft, attempt)).isPresent()
                && repository.deleteExact(draft);
        var next = new Progress(draft.reference().formItemId(), expected.examined() + 1,
                expected.removed() + (removed ? 1 : 0), last);
        repository.saveProgress(sweepId, next);
        return next;
    }

    private boolean permits(Eligibility fact, Candidate draft, LifecycleState attempt) {
        if (fact.version() != DraftCleanup.VERSION || !draft.equals(fact.candidate())
                || fact.attemptVersion() != attempt.rowVersion() || fact.trigger() == null
                || fact.eligibleAt() == null || clock.instant().isBefore(fact.eligibleAt())) return false;
        return switch (fact.trigger()) {
            case ACCEPTED_RESPONSE -> draft.intent() == Intent.DRAFT && repository.hasExactAcceptedResponse(draft);
            case RESOLVED_SUBMISSION -> attempt.state().terminal() && repository.hasResolvedSubmission(draft, attempt)
                    && (draft.intent() != Intent.EDITABLE || repository.hasExactAcceptedResponse(draft));
        };
    }

    private Progress locked(UUID sweepId, UUID attemptId) {
        return repository.lockProgress(sweepId, attemptId).orElseThrow(() -> new Failure(CONFLICT));
    }

    private <T> T execute(Supplier<T> work) {
        try {
            return transaction.execute(status -> {
                try { return work.get(); }
                catch (RuntimeException failure) { throw safe(failure); }
            });
        } catch (RuntimeException failure) {
            throw safe(failure);
        }
    }

    private static Failure safe(RuntimeException failure) {
        if (failure instanceof Failure known) return new Failure(known.reason());
        return DatabaseConflictException.from(failure)
                .map(conflict -> new Failure(conflict.kind() == DatabaseConflictException.Kind.DEADLOCK ? RETRYABLE : BUSY))
                .orElseGet(() -> new Failure(UNAVAILABLE));
    }

    private void record(String outcome, Candidate draft) {
        try {
            metrics.counter("attempt.draft.cleanup", "outcome", outcome).increment();
            if (draft != null) {
                DistributionSummary.builder("attempt.draft.cleanup.backlog.age").baseUnit("seconds")
                        .register(metrics).record(Math.max(0, Duration.between(draft.updatedAt(), clock.instant()).toSeconds()));
            }
        } catch (RuntimeException ignored) {
            // Observations are best effort. The committed checkpoint is authoritative.
        }
    }

    private record Batch(Progress progress, List<Candidate> candidates, boolean exhausted) {}
}
