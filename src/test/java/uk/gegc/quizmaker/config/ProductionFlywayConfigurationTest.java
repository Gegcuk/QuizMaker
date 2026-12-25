package uk.gegc.quizmaker.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.autoconfigure.flyway.FlywayProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Fail-closed Flyway configuration")
class ProductionFlywayConfigurationTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("runtimePropertyFiles")
    @DisplayName("uses immutable ordered history and disables destructive recovery")
    void runtimeConfigurationUsesStrictFlywayPolicy(String profile, Path propertyFile) throws IOException {
        FlywayProperties properties = bind(load(propertyFile));

        assertThat(properties.isEnabled()).as(profile).isTrue();
        assertThat(properties.isValidateOnMigrate()).as(profile).isTrue();
        assertThat(properties.isValidateMigrationNaming()).as(profile).isTrue();
        assertThat(properties.isFailOnMissingLocations()).as(profile).isTrue();
        assertThat(properties.isCleanDisabled()).as(profile).isTrue();
        assertThat(properties.isBaselineOnMigrate()).as(profile).isFalse();
        assertThat(properties.isOutOfOrder()).as(profile).isFalse();
    }

    @Test
    @DisplayName("leaves migration and history decisions to Spring Boot and Flyway")
    void applicationSourceContainsNoRepairOrPreMigrationBusinessDdl() throws IOException {
        try (Stream<Path> paths = Files.walk(Path.of("src/main/java"))) {
            for (Path source : paths.filter(path -> path.toString().endsWith(".java")).toList()) {
                assertThat(Files.readString(source))
                        .as("unsafe Flyway startup override in %s", source)
                        .doesNotContain("FlywayMigrationStrategy", ".repair(",
                                "CREATE TABLE IF NOT EXISTS quiz_generation_jobs");
            }
        }
    }

    @Test
    @DisplayName("checks a candidate before switching traffic and drains before retirement")
    void deploymentChecksCandidateHealthBeforeHandoffAndRetirement() throws IOException {
        String workflow = Files.readString(Path.of(".github/workflows/deploy-backend.yml"));
        String rollout = Files.readString(Path.of("server/backend/rollout_backend.py"));
        int candidateStart = rollout.indexOf("candidate = run([*compose");
        int candidateHealth = rollout.indexOf("wait_for_ready(candidate)");
        int routeSwitch = rollout.indexOf("switch(next_port, old_workers)");
        int routeVerification = rollout.indexOf("verify_route(next_port, candidate)");
        int drain = rollout.indexOf("drained_workers = wait_for_drain(old_workers, next_port, candidate)");
        int finalRouteVerification = rollout.indexOf("verify_route(next_port, candidate)", drain);
        int healthyBackendRetirement = rollout.indexOf("remove_if_drained(previous, drained_workers)");

        assertThat(candidateStart).isNotNegative().isLessThan(candidateHealth);
        assertThat(candidateHealth).isLessThan(routeSwitch);
        assertThat(routeSwitch).isLessThan(routeVerification);
        assertThat(routeVerification).isLessThan(drain);
        assertThat(drain).isLessThan(finalRouteVerification);
        assertThat(finalRouteVerification).isLessThan(healthyBackendRetirement);
        for (String deploymentSource : new String[]{workflow, rollout}) {
            assertThat(deploymentSource).doesNotContain("flyway:repair", "flyway.repair");
        }
    }

    private static Stream<Arguments> runtimePropertyFiles() {
        return Stream.of(
                Arguments.of("default", Path.of("src/main/resources/application.properties")),
                Arguments.of("production", Path.of("server/backend/application-prod.properties"))
        );
    }

    private static FlywayProperties bind(Properties properties) {
        Map<String, Object> source = new LinkedHashMap<>();
        properties.stringPropertyNames().forEach(name -> source.put(name, properties.getProperty(name)));
        return new Binder(new MapConfigurationPropertySource(source))
                .bind("spring.flyway", Bindable.of(FlywayProperties.class))
                .orElseThrow(() -> new IllegalStateException("Flyway properties were not bound"));
    }

    private static Properties load(Path path) throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(path)) {
            properties.load(reader);
        }
        return properties;
    }
}
