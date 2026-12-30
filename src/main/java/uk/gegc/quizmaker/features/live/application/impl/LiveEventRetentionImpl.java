package uk.gegc.quizmaker.features.live.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.live.application.LiveEventRetention;
import uk.gegc.quizmaker.features.live.application.LiveRetentionService;
import uk.gegc.quizmaker.features.live.domain.repository.LiveEventRetentionRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveEventRetentionRepository.Cursor;

@Service
@ConditionalOnProperty(name = "quizmaker.live.event-retention.enabled", havingValue = "true")
public class LiveEventRetentionImpl implements LiveEventRetention {
    private static final String METRIC_PREFIX = "quizmaker.live.event.retention.";

    private final LiveEventRetentionRepository repository;
    private final LiveRetentionService retention;
    private final TransactionTemplate transaction;
    private final MeterRegistry metrics;
    private final AtomicLong oldestExpiredAge = new AtomicLong();

    public LiveEventRetentionImpl(LiveEventRetentionRepository repository,
                                  PlatformTransactionManager transactions, MeterRegistry metrics,
                                  LiveRetentionService retention) {
        this.retention = retention;
        this.repository = repository;
        this.metrics = metrics;
        transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        metrics.gauge(METRIC_PREFIX + "oldest.seconds", oldestExpiredAge);
    }

    @Override
    public int poll(int batchSize) {
        if (batchSize < 1 || batchSize > MAX_BATCH_SIZE) throw new IllegalArgumentException("Invalid Live retention batch size");
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Live event retention requires transaction ownership");
        }
        var batch = transaction.execute(status -> expire(batchSize));
        if (batch == null) return 0;

        oldestExpiredAge.set(batch.oldestAgeSeconds());
        record("examined", batch.examined());
        record("expired", batch.expired());
        record("held", batch.held());
        record("blocked", batch.blocked());
        return batch.expired();
    }

    private Batch expire(int limit) {
        var cursor = repository.lockCursor().orElse(null);
        if (cursor == null) return null;
        var now = repository.databaseTime();
        var cutoff = now.minusDays(RETENTION_DAYS);
        // Finish the current scan before adding rows that aged into eligibility during that scan.
        var through = cursor.through() != null && cursor.through().isBefore(cutoff) ? cursor.through() : cutoff;
        var page = repository.expiredPage(through, cursor.after(), limit);
        int expired = 0;
        int held = 0;
        int blocked = 0;
        for (var candidate : page) {
            // Match the writer's session -> stream -> event lock order. Busy work is revisited after wrap.
            if (!repository.lockSession(candidate.sessionId(), true)) {
                blocked++;
            } else if (repository.activeHold(candidate.sessionId(), now)) {
                held++;
            } else if (!repository.lockAcknowledgedStream(candidate) || !repository.lockEvent(candidate)) {
                blocked++;
            } else if (retention.expire(candidate)) {
                expired++;
            } else {
                blocked++;
            }
        }
        var next = page.size() == limit ? new Cursor(page.get(page.size() - 1).position(), through) : new Cursor(null, null);
        if (!next.equals(cursor)) repository.saveCursor(next);
        long age = repository.oldestExpired(cutoff).map(oldest -> Duration.between(oldest, now).toSeconds()).orElse(0L);
        return new Batch(page.size(), expired, held, blocked, age);
    }

    private void record(String outcome, int count) {
        if (count == 0) return;
        try {
            metrics.counter(METRIC_PREFIX + "events", "outcome", outcome).increment(count);
        } catch (RuntimeException ignored) {
            // The deletion and scan position have committed independently of telemetry.
        }
    }

    private record Batch(int examined, int expired, int held, int blocked, long oldestAgeSeconds) { }
}
