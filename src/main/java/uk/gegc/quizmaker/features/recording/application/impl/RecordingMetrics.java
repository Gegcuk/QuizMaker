package uk.gegc.quizmaker.features.recording.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;

@Component
@RequiredArgsConstructor
final class RecordingMetrics {
    private final MeterRegistry registry;

    void occupied(int slots) {
        observe(() -> registry.summary("recording.admission.occupied").record(slots));
    }

    void admittedBytes(long bytes) {
        observe(() -> registry.summary("recording.admission.bytes").record(bytes));
    }

    void admission(String outcome) {
        observe(() -> registry.counter("recording.admission", "outcome", outcome).increment());
    }

    void backlog(int candidates) {
        observe(() -> registry.summary("recording.cleanup.backlog.sample").record(candidates));
    }

    void cleanup(String outcome) {
        observe(() -> registry.counter("recording.cleanup", "outcome", outcome).increment());
    }

    void recovery(String outcome, Instant started, Instant now) {
        observe(() -> registry.counter("recording.recovery", "outcome", outcome).increment());
        if (started != null) observe(() -> registry.summary("recording.removal.pending.seconds")
                .record(Math.max(0, now.getEpochSecond() - started.getEpochSecond())));
    }

    void inspections(int candidates) {
        observe(() -> registry.summary("recording.inspection.backlog.sample").record(candidates));
    }

    void inspected(String outcome, long elapsedNanos) {
        observe(() -> registry.timer("recording.inspection", "outcome", outcome)
                .record(elapsedNanos, java.util.concurrent.TimeUnit.NANOSECONDS));
    }

    void routed(String outcome, long elapsedNanos) {
        observe(() -> registry.timer("recording.routing", "outcome", outcome)
                .record(elapsedNanos, java.util.concurrent.TimeUnit.NANOSECONDS));
    }

    private static void observe(Runnable measurement) {
        try {
            measurement.run();
        } catch (RuntimeException ignored) {
            // Registration and recording failures must preserve receipts, rejections and cleanup progress.
        }
    }
}
