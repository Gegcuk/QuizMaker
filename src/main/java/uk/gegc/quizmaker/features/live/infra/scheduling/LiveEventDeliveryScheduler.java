package uk.gegc.quizmaker.features.live.infra.scheduling;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import uk.gegc.quizmaker.features.live.application.LiveEventDelivery;

@Component
@ConditionalOnProperty(name = "quizmaker.live.outbox.enabled", havingValue = "true")
public class LiveEventDeliveryScheduler {
    private static final Logger log = LoggerFactory.getLogger(LiveEventDeliveryScheduler.class);
    private final LiveEventDelivery delivery;
    private final int batchSize;

    public LiveEventDeliveryScheduler(LiveEventDelivery delivery,
                                      @Value("${quizmaker.live.outbox.batch-size:16}") int batchSize) {
        if (batchSize < 1 || batchSize > LiveEventDelivery.MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("Invalid Live outbox batch size");
        }
        this.delivery = delivery;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${quizmaker.live.outbox.poll-delay:1000}", scheduler = "liveOutboxScheduler")
    public void poll() {
        try {
            delivery.deliverBatch(batchSize);
        } catch (DataAccessException | TransactionException failure) {
            log.warn("Live outbox poll did not complete because delivery storage was unavailable");
        }
    }
}
