package uk.gegc.quizmaker.features.conversion.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Optional;

/** Explicit settings only. Missing values neither authorize fetching nor imply unlimited access. */
@ConfigurationProperties(prefix = LinkLimitsProperties.PREFIX, ignoreUnknownFields = false)
public final class LinkLimitsProperties {
    static final String PREFIX = "quizmaker.ingestion.link.limits";

    private final Optional<Duration> connectTimeout;
    private final Optional<Duration> readTimeout;
    private final Optional<Integer> maxRedirects;

    public LinkLimitsProperties(String connectTimeoutMs, String readTimeoutMs, String maxRedirects) {
        connectTimeout = IngestionLimitsConfiguration.positiveInteger(PREFIX + ".connect-timeout-ms", connectTimeoutMs)
                .map(Duration::ofMillis);
        readTimeout = IngestionLimitsConfiguration.positiveInteger(PREFIX + ".read-timeout-ms", readTimeoutMs)
                .map(Duration::ofMillis);
        this.maxRedirects = IngestionLimitsConfiguration.positiveInteger(PREFIX + ".max-redirects", maxRedirects);
    }

    public Optional<Duration> connectTimeout() {
        return connectTimeout;
    }

    public Optional<Duration> readTimeout() {
        return readTimeout;
    }

    public Optional<Integer> maxRedirects() {
        return maxRedirects;
    }
}
