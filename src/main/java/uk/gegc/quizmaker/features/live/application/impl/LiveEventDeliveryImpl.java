package uk.gegc.quizmaker.features.live.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.live.application.LiveEventDelivery;
import uk.gegc.quizmaker.features.live.application.LiveEventTransport;
import uk.gegc.quizmaker.features.live.application.LiveEventTransport.Event;
import uk.gegc.quizmaker.features.live.application.LiveEventTransport.Result;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundOutboxRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundOutboxRepository.DeadLetter;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundOutboxRepository.Head;

import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static uk.gegc.quizmaker.features.live.domain.repository.LiveRoundOutboxRepository.FORMAT_VERSION;

@Service
@ConditionalOnProperty(name = "quizmaker.live.outbox.enabled", havingValue = "true")
public class LiveEventDeliveryImpl implements LiveEventDelivery {
    private static final int LEASE_SECONDS = 30;
    private static final int[] RETRY_SECONDS = {1, 5, 15};
    private static final int MAX_ATTEMPTS = RETRY_SECONDS.length + 1;
    private static final String METRIC_PREFIX = "quizmaker.live.outbox.";

    private final LiveRoundOutboxRepository outbox;
    private final LiveEventTransport transport;
    private final TransactionTemplate transaction;
    private final MeterRegistry metrics;
    private final Clock clock;
    private final AtomicInteger pendingStreams = new AtomicInteger();
    private final AtomicLong oldestAgeSeconds = new AtomicLong();

    public LiveEventDeliveryImpl(LiveRoundOutboxRepository outbox, LiveEventTransport transport,
                                 PlatformTransactionManager manager, MeterRegistry metrics, Clock clock) {
        this.outbox = outbox;
        this.transport = transport;
        this.metrics = metrics;
        this.clock = clock;
        this.transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        metrics.gauge(METRIC_PREFIX + "pending.streams", pendingStreams);
        metrics.gauge(METRIC_PREFIX + "oldest.seconds", oldestAgeSeconds);
    }

    @Override
    public int deliverBatch(int batchSize) {
        if (batchSize < 1 || batchSize > MAX_BATCH_SIZE) throw new IllegalArgumentException("Invalid Live outbox batch size");
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Live event delivery requires transaction ownership");
        }
        int processed = 0;
        while (processed < batchSize) {
            var work = transaction.execute(status -> takeNext());
            if (work == null) break;
            processed++;
            if (work.rejection() != null) {
                record(Outcome.DEAD_LETTER, work.rejection(), work.head());
                continue;
            }
            var result = publish(work);
            var completion = transaction.execute(status -> finish(work, result));
            if (completion != null) record(completion.outcome(), completion.reason(), work.head());
        }
        var backlog = outbox.backlog();
        pendingStreams.set(backlog.pendingStreams());
        oldestAgeSeconds.set(backlog.oldestAgeSeconds());
        return processed;
    }

    private Work takeNext() {
        var head = outbox.lockReadyHead().orElse(null);
        if (head == null) return null;
        var stored = outbox.event(head).orElse(null);
        if (stored == null) return quarantine(head, DeadLetter.MISSING_EVENT);
        if (stored.formatVersion() != FORMAT_VERSION) return quarantine(head, DeadLetter.UNSUPPORTED_FORMAT);
        if (head.attempts() >= MAX_ATTEMPTS) return quarantine(head, DeadLetter.UNKNOWN_OUTCOME);

        var token = UUID.randomUUID();
        // If the worker disappears, reclaim after both the lease and the applicable retry delay.
        int recoveryDelay = head.attempts() < RETRY_SECONDS.length ? RETRY_SECONDS[head.attempts()] : 0;
        outbox.claim(head, token, LEASE_SECONDS + recoveryDelay);
        return new Work(head, token, new Event(stored.eventId(), head.sequence(), FORMAT_VERSION,
                LiveEventTransport.Type.ROUND_STATE_CHANGED), null);
    }

    private Work quarantine(Head head, DeadLetter reason) {
        outbox.deadLetter(head, reason);
        return new Work(head, null, null, reason);
    }

    private Result publish(Work work) {
        try {
            return transport.publish(work.head().sessionId(), work.event());
        } catch (RuntimeException uncertain) {
            // A provider exception may come after acceptance and may carry private diagnostics.
            return null;
        }
    }

    private Completion finish(Work work, Result result) {
        var head = work.head();
        if (!outbox.lockClaim(head, work.token())) return new Completion(Outcome.STALE_CLAIM, null);
        if (result == Result.ACCEPTED) {
            outbox.acknowledge(head);
            return new Completion(Outcome.PUBLISHED, null);
        }
        if (result != Result.PERMANENT_FAILURE && head.attempts() < RETRY_SECONDS.length) {
            outbox.retry(head, RETRY_SECONDS[head.attempts()]);
            return new Completion(result == null ? Outcome.UNKNOWN_RETRY : Outcome.RETRY, null);
        }
        var reason = DeadLetter.RETRIES_EXHAUSTED;
        if (result == null) reason = DeadLetter.UNKNOWN_OUTCOME;
        if (result == Result.PERMANENT_FAILURE) reason = DeadLetter.PERMANENT_FAILURE;
        outbox.deadLetter(head, reason);
        return new Completion(Outcome.DEAD_LETTER, reason);
    }

    private void record(Outcome outcome, DeadLetter reason, Head head) {
        try {
            metrics.counter(METRIC_PREFIX + "delivery", "outcome", outcome.name().toLowerCase(Locale.ROOT),
                    "reason", reason == null ? "none" : reason.name().toLowerCase(Locale.ROOT),
                    "type", "round_state_changed", "format", "1").increment();
            if (outcome == Outcome.PUBLISHED) {
                double lag = Math.max(0, Duration.between(head.queuedAt(), clock.instant()).toMillis()) / 1_000.0;
                metrics.summary(METRIC_PREFIX + "publish.lag.seconds", "type", "round_state_changed", "format", "1")
                        .record(lag);
            }
        } catch (RuntimeException ignored) {
            // Delivery evidence is already committed independently of telemetry.
        }
    }

    private enum Outcome { PUBLISHED, RETRY, UNKNOWN_RETRY, DEAD_LETTER, STALE_CLAIM }

    private record Work(Head head, UUID token, Event event, DeadLetter rejection) { }

    private record Completion(Outcome outcome, DeadLetter reason) { }
}
