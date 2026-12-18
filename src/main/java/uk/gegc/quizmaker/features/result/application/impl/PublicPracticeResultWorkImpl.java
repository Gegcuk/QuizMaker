package uk.gegc.quizmaker.features.result.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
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

    @Override public ScanPosition processBatch(int limit, ScanPosition position) {
        if (limit < 1 || limit > MAX_BATCH) throw new IllegalArgumentException("Invalid public practice result batch size");
        var batch = scan.execute(status -> loadBatch(limit, position));
        for (Pending item : batch.items()) {
            observeAge(item);
            process(item);
        }
        return batch.next();
    }

    private record Batch(List<Pending> items, ScanPosition next) { }

    private Batch loadBatch(int limit, ScanPosition position) {
        var through = position == null ? pending.endOfPass().orElse(null) : position.through();
        if (through == null) return new Batch(List.of(), null);

        var items = pending.pending(limit, position == null ? null : position.after(), through);
        if (items.size() < limit) return new Batch(items, null);
        var last = items.get(items.size() - 1).cursor();
        // Revisit failed and busy rows on the next pass, even if arrivals filled every page.
        return new Batch(items, last.equals(through) ? null : new ScanPosition(last, through));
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
