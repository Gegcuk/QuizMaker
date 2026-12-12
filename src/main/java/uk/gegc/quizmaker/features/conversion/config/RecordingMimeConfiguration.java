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

        // Keep Spring's compact and legacy spellings. Only the compact form
        // binds with a trailing underscore. The binder still owns all values.
        remaining.remove("ALLOWEDTYPES");
        remaining.remove("ALLOWEDTYPES_");
        remaining.remove("ALLOWED_TYPES");
        for (int index = 0; !remaining.isEmpty(); index++) {
            int before = remaining.size();
            remaining.remove("ALLOWEDTYPES_" + index);
            remaining.remove("ALLOWEDTYPES_" + index + "_");
            remaining.remove("ALLOWED_TYPES_" + index);
            if (remaining.size() == before) {
                throw new IllegalArgumentException("Unknown recording MIME environment key or missing list index. "
                        + "Use " + ENV_PREFIX + "ALLOWEDTYPES or consecutive indices starting at zero.");
            }
        }
    }
}
