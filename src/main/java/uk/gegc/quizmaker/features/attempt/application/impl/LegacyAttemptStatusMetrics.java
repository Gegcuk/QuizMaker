package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;

final class LegacyAttemptStatusMetrics {
    enum Outcome { MAPPED, UNMAPPABLE, LEGACY, MIXED_AUTHORITY }

    private LegacyAttemptStatusMetrics() { }

    static void record(MeterRegistry metrics, Outcome outcome) {
        try {
            metrics.counter("quizmaker.attempt.legacy.status", "version", "1", "outcome",
                    outcome.name().toLowerCase(Locale.ROOT)).increment();
        } catch (RuntimeException ignored) { /* telemetry never changes attempt responses */ }
    }
}
