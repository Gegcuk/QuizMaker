package uk.gegc.quizmaker.features.live.infra.scheduling;

import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import uk.gegc.quizmaker.features.live.application.LiveEventRetention;

@Component
@ConditionalOnProperty(name = "quizmaker.live.event-retention.enabled", havingValue = "true")
public class LiveEventRetentionScheduler {
    private static final Logger log = LoggerFactory.getLogger(LiveEventRetentionScheduler.class);
    private static final int BATCH_SIZE = 32;

    private final LiveEventRetention retention;

    public LiveEventRetentionScheduler(LiveEventRetention retention) {
        this.retention = retention;
    }

    @Scheduled(fixedDelay = 10, timeUnit = TimeUnit.SECONDS, scheduler = "liveEventRetentionExecutor")
    public void poll() {
        try {
            retention.poll(BATCH_SIZE);
        } catch (DataAccessException | TransactionException failure) {
            log.warn("Live event retention poll did not complete because storage was unavailable");
        }
    }
}
