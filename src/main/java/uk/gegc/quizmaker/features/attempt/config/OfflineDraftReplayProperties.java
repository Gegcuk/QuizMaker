package uk.gegc.quizmaker.features.attempt.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(OfflineDraftReplayProperties.PREFIX)
public record OfflineDraftReplayProperties(@Positive int maxItems, @Positive int maxPackageBytes,
        @Positive @Max(10000) int requestsPerWindow, @Positive @Max(86400) int windowSeconds) {
    public static final String PREFIX = "quizmaker.attempts.offline-draft-replay";
    public static final String ENABLED = PREFIX + ".enabled";
}
