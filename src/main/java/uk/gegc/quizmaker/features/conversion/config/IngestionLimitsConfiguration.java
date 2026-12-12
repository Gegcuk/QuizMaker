package uk.gegc.quizmaker.features.conversion.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.util.HashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({RecordingLimitsProperties.class, LinkLimitsProperties.class})
class IngestionLimitsConfiguration {
    private static final Set<String> RECORDING_KEYS = Set.of("max-duration-minutes", "max-bytes", "stage-budget-minutes");
    private static final Set<String> LINK_KEYS = Set.of("connect-timeout-ms", "read-timeout-ms", "max-redirects");

    IngestionLimitsConfiguration(ConfigurableEnvironment environment) {
        // Reject aliases within one source, preserving normal precedence between different sources.
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (source instanceof EnumerablePropertySource<?> properties) {
                validateNames(properties, RecordingLimitsProperties.PREFIX, RECORDING_KEYS);
                validateNames(properties, LinkLimitsProperties.PREFIX, LINK_KEYS);
            }
        }
    }

    private static void validateNames(EnumerablePropertySource<?> properties, String prefix, Set<String> keys) {
        boolean environment = properties instanceof SystemEnvironmentPropertySource;
        String start = environment ? prefix.toUpperCase(Locale.ROOT).replace('.', '_') + "_" : prefix + ".";
        Set<String> seen = new HashSet<>();
        for (String name : properties.getPropertyNames()) {
            if (!name.startsWith(start)) {
                continue;
            }
            String suffix = name.substring(start.length());
            String key = keys.stream()
                    .filter(candidate -> matches(candidate, suffix, environment))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Unknown " +
                            (environment ? "environment key" : "property") + " under " + start));
            if (!seen.add(key)) {
                throw new IllegalArgumentException("Conflicting keys for " + prefix + "." + key);
            }
        }
    }

    private static boolean matches(String key, String suffix, boolean environment) {
        if (environment) {
            // Boot skips unknown environment keys. Accept only the two spellings its binder reads.
            String upper = key.toUpperCase(Locale.ROOT);
            return suffix.equals(upper.replace("-", "")) || suffix.equals(upper.replace('-', '_'));
        }
        return ConfigurationPropertyName.of(key).equals(ConfigurationPropertyName.adapt(suffix, '.'));
    }

    // Bind text first: an explicit blank must fail instead of disappearing during numeric conversion.
    static Optional<Integer> positiveInteger(String key, String value) {
        if (value == null) {
            return Optional.empty();
        }
        if (!value.isEmpty() && value.length() <= 10 && value.chars().allMatch(c -> c >= '0' && c <= '9')) {
            long number = Long.parseLong(value);
            if (number > 0 && number <= Integer.MAX_VALUE) {
                return Optional.of((int) number);
            }
        }
        throw new IllegalArgumentException(key + " requires a positive decimal integer within the 32-bit range");
    }
}
