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
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundOutboxRepository.Backlog;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundOutboxRepository.DeadLetter;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundOutboxRepository.Head;

import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static uk.gegc.quizmaker.features.live.application.LiveEventTransport.CLAIM_LEASE_SECONDS;
import static uk.gegc.quizmaker.features.live.domain.repository.LiveRoundOutboxRepository.FORMAT_VERSION;

@Service
@ConditionalOnProperty(name = "quizmaker.live.outbox.enabled", havingValue = "true")
public class LiveEventDeliveryImpl implements LiveEventDelivery {
    private static final int[] RETRY_SECONDS = {1, 5, 15};
    private static final int MAX_ATTEMPTS = RETRY_SECONDS.length + 1;
    private static final String METRIC_PREFIX = "quizmaker.live.outbox.";

    private final LiveRoundOutboxRepository outbox;
    private final LiveEventTransport transport;
    private final TransactionTemplate transaction;
    private final MeterRegistry metrics;
    private final AtomicReference<Head> resumeAfter = new AtomicReference<>();

    private final AtomicReference<Backlog> backlog = new AtomicReference<>(new Backlog(0, 0, false));

    public LiveEventDeliveryImpl(LiveRoundOutboxRepository outbox, LiveEventTransport transport,
                                 PlatformTransactionManager manager, MeterRegistry metrics) {
        this.outbox = outbox;
        this.transport = transport;
        this.metrics = metrics;
        this.transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        metrics.gauge(METRIC_PREFIX + "pending.streams", backlog, sample -> sample.get().pendingStreams());
        metrics.gauge(METRIC_PREFIX + "oldest.seconds", backlog, sample -> sample.get().oldestAgeSeconds());
        metrics.gauge(METRIC_PREFIX + "quarantine.present", backlog, sample -> sample.get().quarantinePresent() ? 1 : 0);
    }

    @Override
    public int deliverBatch(int batchSize) {
        if (batchSize < 1 || batchSize > MAX_BATCH_SIZE) throw new IllegalArgumentException("Invalid Live outbox batch size");
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Live event delivery requires transaction ownership");
        }
        int processed = 0;
        var scan = new Scan(resumeAfter.getAndSet(null));
        while (processed < batchSize) {
            var work = transaction.execute(status -> takeNext(scan));
            if (work == null) break;
            processed++;
            if (work.rejection() != null) {
                record(new Completion(Outcome.DEAD_LETTER, work.rejection()));
                continue;
            }
            var result = publish(work);
            var completion = transaction.execute(status -> finish(work, result));
            if (completion != null) record(completion);
        }
        backlog.set(outbox.backlog());
        return processed;
    }

    // A scan hint only. Never claim, delay or debit an unverified session. Continue past
    // a full page of blocked rooms next poll, then wrap to the normal ready queue.
    private static final class Scan {
        private Head after;
        private int skipped;

        Scan(Head after) { this.after = after; }
    }

    private Work takeNext(Scan scan) {
        var head = outbox.lockReadyHead(scan.after).orElse(null);
        while (head != null && !outbox.available(head.sessionId())) {
            scan.after = head;
            if (++scan.skipped == MAX_BATCH_SIZE) {
                resumeAfter.set(head);
                return null;
            }
            head = outbox.lockReadyHead(scan.after).orElse(null);
        }
        if (head == null) return null;
        var stored = outbox.event(head).orElse(null);
        if (stored == null) return quarantine(head, DeadLetter.MISSING_EVENT);
        if (stored.formatVersion() != FORMAT_VERSION) return quarantine(head, DeadLetter.UNSUPPORTED_FORMAT);
        if (head.attempts() >= MAX_ATTEMPTS) return quarantine(head, DeadLetter.UNKNOWN_OUTCOME);

        var token = UUID.randomUUID();
        // If the worker disappears, reclaim after both the lease and the applicable retry delay.
        int recoveryDelay = head.attempts() < RETRY_SECONDS.length ? RETRY_SECONDS[head.attempts()] : 0;
        outbox.claim(head, token, CLAIM_LEASE_SECONDS + recoveryDelay);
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
            return new Completion(Outcome.PUBLISHED, null, outbox.acknowledge(head));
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

    private void record(Completion completion) {
        try {
            var outcome = completion.outcome();
            var reason = completion.reason();
            var format = metricFormat(reason);
            metrics.counter(METRIC_PREFIX + "delivery", "outcome", outcome.name().toLowerCase(Locale.ROOT),
                    "reason", reason == null ? "none" : reason.name().toLowerCase(Locale.ROOT),
                    "type", "round_state_changed", "format", format).increment();
            if (outcome == Outcome.PUBLISHED) {
                metrics.summary(METRIC_PREFIX + "publish.lag.seconds", "type", "round_state_changed", "format", format)
                        .record(completion.ageMicros() / 1_000_000.0);
            }
        } catch (RuntimeException ignored) {
            // Delivery evidence is already committed independently of telemetry.
        }
    }

    private static String metricFormat(DeadLetter reason) {
        if (reason == DeadLetter.UNSUPPORTED_FORMAT) return "unsupported";
        if (reason == DeadLetter.MISSING_EVENT) return "unknown";
        return Integer.toString(FORMAT_VERSION);
    }

    private enum Outcome { PUBLISHED, RETRY, UNKNOWN_RETRY, DEAD_LETTER, STALE_CLAIM }

    private record Work(Head head, UUID token, Event event, DeadLetter rejection) { }

    private record Completion(Outcome outcome, DeadLetter reason, long ageMicros) {
        private Completion(Outcome outcome, DeadLetter reason) {
            this(outcome, reason, 0);
        }
    }
}
