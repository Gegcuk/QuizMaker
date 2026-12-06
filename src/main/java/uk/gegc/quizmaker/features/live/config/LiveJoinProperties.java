package uk.gegc.quizmaker.features.live.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("quizmaker.live.join")
public record LiveJoinProperties(@Positive @Max(10_000) int requestsPerWindow,
                                 @Positive @Max(86_400) int windowSeconds) {
    public static final String ENABLED = "quizmaker.live.join.enabled";
}
