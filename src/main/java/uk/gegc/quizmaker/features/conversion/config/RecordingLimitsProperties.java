package uk.gegc.quizmaker.features.conversion.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** Whole-recording limits, independent of document staging and the adapter's per-request file limit. */
@ConfigurationProperties(prefix = RecordingLimitsProperties.PREFIX, ignoreUnknownFields = false)
public final class RecordingLimitsProperties {
    static final String PREFIX = "quizmaker.ingestion.recording.limits";

    private final Duration maxDuration;
    private final long maxBytes;
    private final Duration stageBudget;

    public RecordingLimitsProperties(String maxDurationMinutes, String maxBytes, String stageBudgetMinutes) {
        maxDuration = Duration.ofMinutes(approved("max-duration-minutes", maxDurationMinutes, 120));
        this.maxBytes = approved("max-bytes", maxBytes, 250_000_000);
        stageBudget = Duration.ofMinutes(approved("stage-budget-minutes", stageBudgetMinutes, 10));
    }

    private static int approved(String name, String value, int expected) {
        String key = PREFIX + "." + name;
        if (IngestionLimitsConfiguration.positiveInteger(key, value).orElse(expected) != expected) {
            throw new IllegalArgumentException(key + " must equal " + expected);
        }
        return expected;
    }

    public Duration maxDuration() {
        return maxDuration;
    }

    public long maxBytes() {
        return maxBytes;
    }

    /** Maximum from first execution. Subsequent chunks and resumed work use the original absolute deadline. */
    public Duration stageBudget() {
        return stageBudget;
    }
}
