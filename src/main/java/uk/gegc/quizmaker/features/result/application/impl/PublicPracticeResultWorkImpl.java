package uk.gegc.quizmaker.features.result.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.result.application.AutomaticResultService;
import uk.gegc.quizmaker.features.result.application.ImmediateResultReleaseService;
import uk.gegc.quizmaker.features.result.application.PublicPracticeResultWork;
import uk.gegc.quizmaker.features.result.domain.model.AutomaticResultException;
import uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException;
import uk.gegc.quizmaker.features.result.domain.repository.PublicPracticeResultWorkRepository;
import uk.gegc.quizmaker.features.result.domain.repository.PublicPracticeResultWorkRepository.Pending;

@Service
public class PublicPracticeResultWorkImpl implements PublicPracticeResultWork {
    private final PublicPracticeResultWorkRepository pending;
    private final AutomaticResultService grading;
    private final ImmediateResultReleaseService release;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate scan;

    public PublicPracticeResultWorkImpl(PublicPracticeResultWorkRepository pending, AutomaticResultService grading,
            ImmediateResultReleaseService release, Clock clock, MeterRegistry metrics, PlatformTransactionManager manager) {
        this.pending = pending;
        this.grading = grading;
        this.release = release;
        this.clock = clock;
        this.metrics = metrics;
        this.scan = AttemptTransactions.readCommitted(manager);
        scan.setReadOnly(true);
        scan.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override public Cursor processBatch(int limit, Cursor after) {
        if (limit < 1 || limit > MAX_BATCH) throw new IllegalArgumentException("Invalid public practice result batch size");
        final var page = scan.execute(status -> pending.pending(limit, after));
        for (Pending item : page) {
            observeAge(item);
            process(item);
        }
        // Failed and busy records stay durable. Move past them and revisit after wrapping the scan.
        return page.size() == limit ? page.get(page.size() - 1).cursor() : null;
    }

    private void process(Pending item) {
        var id = item.cursor().submissionId();
        String outcome = "unavailable";
        try {
            if (item.needsGrade()) grading.finalizePublicPractice(id);
            var result = release.releasePublicPractice(id);
            outcome = result.replayed() ? "replayed" : "released";
        } catch (AutomaticResultException failure) {
            outcome = failure.reason().name().toLowerCase(Locale.ROOT);
        } catch (ResultReleaseException failure) {
            outcome = failure.reason().name().toLowerCase(Locale.ROOT);
        } finally {
            try { metrics.counter("quizmaker.practice.result.work", "version", "1", "outcome", outcome).increment(); }
            catch (RuntimeException ignored) { /* Telemetry must not affect durable work. */ }
        }
    }

    private void observeAge(Pending item) {
        try {
            long age = Math.max(0, Duration.between(item.cursor().createdAt(), clock.instant()).toMillis());
            metrics.timer("quizmaker.practice.result.pending.age", "version", "1").record(age, TimeUnit.MILLISECONDS);
        } catch (RuntimeException ignored) { /* Telemetry must not affect durable work. */ }
    }
}
