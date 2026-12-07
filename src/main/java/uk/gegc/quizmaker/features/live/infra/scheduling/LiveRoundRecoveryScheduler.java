package uk.gegc.quizmaker.features.live.infra.scheduling;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.live.application.LiveRoundRecovery;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundException;

@Component
@ConditionalOnProperty(name = "quizmaker.live.recovery.enabled", havingValue = "true")
public class LiveRoundRecoveryScheduler {
    private static final Logger log = LoggerFactory.getLogger(LiveRoundRecoveryScheduler.class);
    private final LiveRoundRecovery recovery;
    private final int batchSize;
    private LiveRoundRecovery.Cursor cursor;

    public LiveRoundRecoveryScheduler(LiveRoundRecovery recovery,
                                      @Value("${quizmaker.live.recovery.batch-size}") int batchSize,
                                      @Value("${quizmaker.live.recovery.poll-delay}") String pollDelay) {
        if (batchSize < 1 || batchSize > LiveRoundRecovery.MAX_BATCH_SIZE
                || DurationStyle.detectAndParse(pollDelay).toMillis() < 1) {
            throw new IllegalArgumentException("Invalid Live recovery batch size or poll delay");
        }
        this.recovery = recovery;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${quizmaker.live.recovery.poll-delay}")
    public void poll() {
        try {
            cursor = recovery.runBatch(batchSize, cursor).next();
        } catch (LiveRoundException failure) {
            log.warn("Live round recovery scan did not complete: reason={}", failure.reason());
        }
    }
}
