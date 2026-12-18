package uk.gegc.quizmaker.features.result.infra.scheduling;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.result.application.PublicPracticeResultWork;

@Component
@ConditionalOnProperty(name = "quizmaker.attempts.practice-flow-enabled", havingValue = "true")
public class PublicPracticeResultScheduler {
    private static final Logger log = LoggerFactory.getLogger(PublicPracticeResultScheduler.class);
    private final PublicPracticeResultWork work;
    private final int batchSize;
    private PublicPracticeResultWork.ScanPosition position;

    public PublicPracticeResultScheduler(PublicPracticeResultWork work,
            @Value("${quizmaker.attempts.practice-result-batch-size}") int batchSize,
            @Value("${quizmaker.attempts.practice-result-poll-delay}") String pollDelay) {
        if (batchSize < 1 || batchSize > PublicPracticeResultWork.MAX_BATCH
                || Duration.parse(pollDelay).toMillis() < 1) {
            throw new IllegalArgumentException("Invalid public practice result polling configuration");
        }
        this.work = work;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${quizmaker.attempts.practice-result-poll-delay}", scheduler = "publicPracticeResultExecutor")
    public synchronized void poll() {
        try { position = work.processBatch(batchSize, position); }
        catch (RuntimeException failure) { log.warn("Public practice result scan failed: version=1"); }
    }
}
