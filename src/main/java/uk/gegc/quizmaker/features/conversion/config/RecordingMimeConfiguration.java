package uk.gegc.quizmaker.features.conversion.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.util.HashSet;
import java.util.Set;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RecordingMimeProperties.class)
class RecordingMimeConfiguration {
    private static final String ENV_PREFIX = "QUIZMAKER_INGESTION_RECORDING_MIME_";
    private static final Set<String> WHOLE_LIST_NAMES = Set.of("ALLOWEDTYPES", "ALLOWEDTYPES_", "ALLOWED_TYPES");

    RecordingMimeConfiguration(ConfigurableEnvironment environment) {
        // Spring Boot excludes systemEnvironment from its unknown-property check.
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (source instanceof SystemEnvironmentPropertySource variables) {
                validateNames(variables);
            }
        }
    }

    private static void validateNames(SystemEnvironmentPropertySource variables) {
        Set<String> remaining = new HashSet<>();
        for (String name : variables.getPropertyNames()) {
            if (name.startsWith(ENV_PREFIX)) {
                remaining.add(name.substring(ENV_PREFIX.length()));
            }
        }

        // Spring can silently prefer one alias or the whole list over indexed entries.
        if (remaining.stream().anyMatch(WHOLE_LIST_NAMES::contains)) {
            if (remaining.size() > 1) {
                throw conflictingKeys();
            }
            return;
        }

        // Each consecutive index may use exactly one supported spelling.
        for (int index = 0; !remaining.isEmpty(); index++) {
            int before = remaining.size();
            remaining.remove("ALLOWEDTYPES_" + index);
            remaining.remove("ALLOWEDTYPES_" + index + "_");
            remaining.remove("ALLOWED_TYPES_" + index);
            int matches = before - remaining.size();
            if (matches > 1) {
                throw conflictingKeys();
            }
            if (matches == 0) {
                throw new IllegalArgumentException("Unknown recording MIME environment key or missing list index. "
                        + "Use " + ENV_PREFIX + "ALLOWEDTYPES or consecutive indices starting at zero.");
            }
        }
    }

    private static IllegalArgumentException conflictingKeys() {
        return new IllegalArgumentException("Conflicting recording MIME environment keys. "
                + "Set " + ENV_PREFIX + "ALLOWEDTYPES alone or use one name per index starting at zero.");
    }
}
