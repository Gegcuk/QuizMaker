package uk.gegc.quizmaker.features.result.infra.scheduling;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.certificate.application.CertificateIssuanceService;
import uk.gegc.quizmaker.features.result.application.FormalExamResultWork;
import uk.gegc.quizmaker.features.result.application.ScheduledResultReleaseService;

@Component
@ConditionalOnProperty(name = "quizmaker.attempts.formal-exam-results-enabled", havingValue = "true")
public class FormalExamResultScheduler {
    private static final Logger log = LoggerFactory.getLogger(FormalExamResultScheduler.class);
    private final FormalExamResultWork results;
    private final ScheduledResultReleaseService releases;
    private final CertificateIssuanceService certificates;
    private final int batchSize;
    private FormalExamResultWork.Cursor pending;
    private ScheduledResultReleaseService.Cursor due;
    private CertificateIssuanceService.Cursor certificateWork;

    public FormalExamResultScheduler(FormalExamResultWork results, ScheduledResultReleaseService releases,
            CertificateIssuanceService certificates,
            @Value("${quizmaker.attempts.formal-exam-result-batch-size}") int batchSize,
            @Value("${quizmaker.attempts.formal-exam-result-poll-delay}") String pollDelay) {
        if (batchSize < 1 || batchSize > 100 || Duration.parse(pollDelay).toMillis() < 1) {
            throw new IllegalArgumentException("Invalid formal result polling configuration");
        }
        this.results = results;
        this.releases = releases;
        this.certificates = certificates;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${quizmaker.attempts.formal-exam-result-poll-delay}")
    public synchronized void poll() {
        try { pending = results.prepareBatch(batchSize, pending); }
        catch (RuntimeException failure) { log.warn("Formal exam result preparation unavailable: version=1"); }
        try { due = releases.runFormalExamBatch(batchSize, due).next(); }
        catch (RuntimeException failure) { log.warn("Formal exam scheduled release unavailable: version=1"); }
        try { certificateWork = certificates.runBatch(batchSize, certificateWork); }
        catch (RuntimeException failure) { log.warn("Formal exam certificate work unavailable: version=1"); }
    }
}
