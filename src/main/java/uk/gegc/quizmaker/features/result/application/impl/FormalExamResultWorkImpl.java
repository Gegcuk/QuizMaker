package uk.gegc.quizmaker.features.result.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.result.application.AutomaticResultService;
import uk.gegc.quizmaker.features.result.application.FormalExamResultWork;
import uk.gegc.quizmaker.features.result.application.ScheduledResultReleaseService;
import uk.gegc.quizmaker.features.result.domain.model.AutomaticResultException;
import uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException;
import uk.gegc.quizmaker.features.result.domain.repository.ScheduledReleaseRepository;

@Service
public class FormalExamResultWorkImpl implements FormalExamResultWork {
    private final ScheduledReleaseRepository pending;
    private final AutomaticResultService grades;
    private final ScheduledResultReleaseService releases;
    private final MeterRegistry metrics;
    private final TransactionTemplate scan;

    public FormalExamResultWorkImpl(ScheduledReleaseRepository pending, AutomaticResultService grades,
            ScheduledResultReleaseService releases, MeterRegistry metrics, PlatformTransactionManager transactions) {
        this.pending = pending;
        this.grades = grades;
        this.releases = releases;
        this.metrics = metrics;
        scan = AttemptTransactions.readCommitted(transactions);
        scan.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        scan.setReadOnly(true);
    }

    @Override public Cursor prepareBatch(int limit, Cursor after) {
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("Invalid formal result batch size");
        var page = scan.execute(status -> pending.pendingFormalExams(limit, after));
        for (var cursor : page) prepare(cursor);
        return page.size() == limit ? page.get(page.size() - 1) : null;
    }

    private void prepare(Cursor cursor) {
        String outcome = "unavailable";
        try {
            // Each worker owns its commit. The intent remains discoverable until registration
            // commits, including across a restart after grading or a lost acknowledgement.
            var result = grades.finalizeSubmission(cursor.submissionId());
            releases.registerFormalExam(cursor.submissionId(), result.id());
            outcome = "registered";
        } catch (AutomaticResultException failure) {
            outcome = failure.reason().name().toLowerCase(Locale.ROOT);
        } catch (ResultReleaseException failure) {
            outcome = failure.reason().name().toLowerCase(Locale.ROOT);
        } finally {
            try { metrics.counter("quizmaker.result.formal.prepare", "version", "1", "outcome", outcome).increment(); }
            catch (RuntimeException ignored) { /* Optional telemetry is independent of committed work. */ }
        }
    }
}
