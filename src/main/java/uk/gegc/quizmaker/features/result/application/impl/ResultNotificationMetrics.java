package uk.gegc.quizmaker.features.result.application.impl;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gegc.quizmaker.features.result.application.ResultNoticeService.Receipt;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfiguration.Trigger;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNotificationEventRepository.Pending;

@Component
public class ResultNotificationMetrics {
    private final MeterRegistry registry;
    private final Clock clock;
    private final AtomicReference<Map<String, Long>> pending = new AtomicReference<>();

    public ResultNotificationMetrics(MeterRegistry registry, Clock clock) {
        this.registry = registry;
        this.clock = clock;
        for (String mode : List.of("immediate", "manual", "scheduled", "unknown")) {
            Gauge.builder("quizmaker.result.notification.pending", pending, snapshot -> {
                var counts = snapshot.get();
                return counts == null ? Double.NaN : counts.getOrDefault(mode, 0L).doubleValue();
            }).tag("mode", mode).register(registry);
        }
    }

    static void written(MeterRegistry registry, Trigger trigger) {
        try {
            registry.counter("quizmaker.result.notification.written", "mode", trigger.name().toLowerCase(Locale.ROOT)).increment();
        } catch (RuntimeException ignored) { /* Telemetry cannot alter a committed release. */ }
    }

    void afterConsumption(String mode, Receipt result, Instant occurredAt) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                record(mode, result, occurredAt);
            }
        });
    }

    void recordFailure(String mode, Receipt result) {
        record(mode, result, null);
    }

    void updatePending(List<Pending> rows) {
        pending.set(rows.stream().collect(Collectors.toUnmodifiableMap(Pending::mode, Pending::count)));
    }

    private void record(String mode, Receipt result, Instant occurredAt) {
        try {
            registry.counter("quizmaker.result.notification.consume", "mode", mode,
                    "outcome", result.name().toLowerCase(Locale.ROOT)).increment();
            if (result == Receipt.CREATED) {
                var lag = Duration.between(occurredAt, clock.instant());
                registry.timer("quizmaker.result.notification.consumption.lag", "mode", mode)
                        .record(lag.isNegative() ? Duration.ZERO : lag);
            }
        } catch (RuntimeException ignored) { /* Telemetry cannot alter a batch outcome. */ }
    }
}
