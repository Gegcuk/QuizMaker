package uk.gegc.quizmaker.features.certificate.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService;
import uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService.IssuanceEligibility;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.AssignmentClassificationUnavailable;
import uk.gegc.quizmaker.features.certificate.application.CertificateIssuanceService;
import uk.gegc.quizmaker.features.certificate.domain.repository.CertificateIssuanceRepository;
import uk.gegc.quizmaker.features.certificate.domain.repository.CertificateIssuanceRepository.ResultActivity;
import uk.gegc.quizmaker.features.result.application.FormalResultReleased;
import uk.gegc.quizmaker.features.result.application.ResultSelectionVersionApplied;
import uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException;
import uk.gegc.quizmaker.shared.transaction.TransactionCallbacks;

@Service
public class CertificateIssuanceServiceImpl implements CertificateIssuanceService {
    private final CertificateIssuanceRepository repository;
    private final FormalExamOpportunityService opportunities;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate read;
    private final TransactionTemplate write;

    public CertificateIssuanceServiceImpl(CertificateIssuanceRepository repository,
            FormalExamOpportunityService opportunities, Clock clock, MeterRegistry metrics,
            PlatformTransactionManager transactions) {
        this.repository = repository;
        this.opportunities = opportunities;
        this.clock = clock;
        this.metrics = metrics;
        read = independent(transactions);
        read.setReadOnly(true);
        write = independent(transactions);
    }

    @EventListener
    public void recordRelease(FormalResultReleased event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) throw unavailable();
        safely(() -> {
            var release = event.release();
            if (repository.enqueue(release)) {
                wakeAfterCommit(release.id());
            }
            return null;
        });
    }

    @EventListener
    public void recordResultVersion(ResultSelectionVersionApplied event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) throw unavailable();
        safely(() -> {
            repository.enqueueUpdatedResult(event.resultId());
            return null;
        });
    }

    private void wakeAfterCommit(UUID releaseId) {
        TransactionCallbacks.afterCommit(() -> attempt(releaseId));
    }

    @Override public Cursor runBatch(int limit, Cursor after) {
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("Invalid certificate work batch size");
        var page = safely(() -> read.execute(status -> safely(() -> repository.due(now(), limit, after))));
        for (var item : page) {
            if (item.runnable()) attempt(item.cursor().releaseId());
        }
        return page.size() == limit ? page.get(page.size() - 1).cursor() : null;
    }

    private void attempt(UUID releaseId) {
        Outcome outcome;
        try {
            outcome = write.execute(status -> {
                try {
                    return issue(releaseId);
                } catch (AssignmentClassificationUnavailable blocked) {
                    throw blocked;
                } catch (RuntimeException failure) {
                    throw unavailable();
                }
            });
        } catch (AssignmentClassificationUnavailable blocked) {
            // Roll the eligibility transaction back before recording why this work is parked.
            outcome = waitForActivity(releaseId, blocked);
        } catch (RuntimeException failure) {
            // The release has committed. Pending work is still present after rollback.
            outcome = Outcome.UNAVAILABLE;
        }
        try {
            metrics.counter("quizmaker.certificate.issuance", "version", "1",
                    "outcome", outcome.name().toLowerCase(Locale.ROOT)).increment();
        } catch (RuntimeException ignored) { /* Observations cannot affect committed issuance. */ }
    }

    private Outcome issue(UUID releaseId) {
        var found = repository.dueCandidate(releaseId, now());
        if (found.isEmpty()) return Outcome.NO_CANDIDATE;
        var candidate = found.get();
        var assignment = candidate.publication().assignmentId();
        var participant = candidate.subject().userId();
        if (repository.exists(assignment, participant)) return complete(releaseId, Outcome.REPLAYED);
        requireGraded(candidate.resultId());

        // Finality, selection and the release are rechecked under the same guard
        // used by competing starts. Do not acquire the work row before this guard.
        var eligibility = opportunities.evaluateIssuance(candidate.publication(), candidate.subject(), null);
        if (repository.exists(assignment, participant)) return complete(releaseId, Outcome.REPLAYED);
        if (eligibility instanceof IssuanceEligibility.Eligible eligible) {
            var proof = eligible.proof();
            // An ordinary retake can wake issuance for a previously selected result.
            if (!proof.resultId().equals(candidate.resultId())) requireGraded(proof.resultId());
            repository.insert(UUID.randomUUID(), proof, now());
            return complete(releaseId, Outcome.ISSUED);
        }
        if (eligibility instanceof IssuanceEligibility.Deferred deferred) {
            repository.defer(releaseId, deferred.dueAt());
            return Outcome.DEFERRED;
        }
        if (eligibility == IssuanceEligibility.Waiting.PENDING) return Outcome.PENDING;
        if (eligibility == IssuanceEligibility.Waiting.APPROVAL_REQUIRED) {
            return complete(releaseId, Outcome.APPROVAL_REQUIRED);
        }
        return complete(releaseId, Outcome.INELIGIBLE);
    }

    private void requireGraded(UUID resultId) {
        var result = repository.resultActivity(resultId).orElseThrow(CertificateIssuanceServiceImpl::unavailable);
        if (result.activity() != ResultActivity.GRADED) {
            throw new AssignmentClassificationUnavailable(result.attemptId(), result.activity() == ResultActivity.UNGRADED);
        }
    }

    private Outcome waitForActivity(UUID releaseId, AssignmentClassificationUnavailable blocked) {
        try {
            boolean parked = Boolean.TRUE.equals(write.execute(status ->
                    safely(() -> repository.waitForActivity(releaseId, blocked.attemptId()))));
            if (!parked) return Outcome.NO_CANDIDATE;
            return blocked.ungraded() ? Outcome.EXCLUDED_UNGRADED : Outcome.EXCLUDED_UNKNOWN_ACTIVITY;
        } catch (RuntimeException failure) {
            return Outcome.UNAVAILABLE;
        }
    }

    private Outcome complete(UUID releaseId, Outcome outcome) {
        repository.complete(releaseId);
        return outcome;
    }

    private Instant now() { return CommandReceipt.time(clock.instant()); }

    private static TransactionTemplate independent(PlatformTransactionManager transactions) {
        var template = AttemptTransactions.readCommitted(transactions);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    private static <T> T safely(Supplier<T> work) {
        try { return work.get(); }
        catch (RuntimeException failure) { throw unavailable(); }
    }

    private static ResultReleaseException unavailable() {
        return new ResultReleaseException(ResultReleaseException.Reason.UNAVAILABLE);
    }

    private enum Outcome {
        ISSUED, REPLAYED, INELIGIBLE, EXCLUDED_UNGRADED, EXCLUDED_UNKNOWN_ACTIVITY,
        APPROVAL_REQUIRED, PENDING, DEFERRED, NO_CANDIDATE, UNAVAILABLE
    }
}
