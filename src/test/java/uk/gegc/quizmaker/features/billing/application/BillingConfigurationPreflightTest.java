package uk.gegc.quizmaker.features.billing.application;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Billing configuration preflight")
class BillingConfigurationPreflightTest {

    @Test
    @DisplayName("binds the unchanged production billing defaults without deployment overrides")
    void preflight_withProductionConfiguration_preservesBillingDefaults() throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of("server/backend/application-prod.properties"))) {
            properties.load(reader);
        }

        preflightContext(null)
                .withInitializer(context -> {
                    // Resolve the real production placeholders without inheriting developer secrets or overrides.
                    MockEnvironment environment = new MockEnvironment();
                    environment.setActiveProfiles("config-preflight");
                    environment.getPropertySources().addLast(new PropertiesPropertySource("production", properties));
                    context.setEnvironment(environment);
                })
                .run(context -> {
                    assertThat(context.getStartupFailure()).isNull();
                    BillingProperties billing = context.getBean(BillingProperties.class);
                    assertThat(billing.getTranscription().getTokensPerMinute()).isNull();
                    assertThat(billing.getReservationTtlMinutes()).isEqualTo(120);
                    assertThat(billing.getSafetyFactor()).isEqualTo(1.2d);
                    assertThat(billing.getCurrency()).isEqualTo("usd");
                    assertThat(billing.getTokenToLlmRatio()).isEqualTo(1000L);
                    assertThat(billing.getGeneration().getTariffVersion())
                            .isEqualTo("v1-content-length-per-question-type");
                    assertThat(billing.getGeneration().getBaseTokens()).isEqualTo(3L);
                    assertThat(billing.getGeneration().getTokensPerThousandCharacters())
                            .isEqualByComparingTo("0.35");
                    BillingConfigurationPreflight.verifyConfiguredRatio(context.getEnvironment());
                });
    }

    @Test
    @DisplayName("uses the canonical default when the deployment override is absent")
    void preflight_withoutRatioOverride_usesCanonicalDefault() {
        preflightContext(null).run(context -> {
            assertThat(context.getStartupFailure()).isNull();
            assertThat(context.getBean(BillingProperties.class).getTokenToLlmRatio()).isEqualTo(1000L);
            assertThat(context.getBean(BillingProperties.class).getGeneration().getTariffVersion())
                    .isEqualTo("v1-content-length-per-question-type");
            assertThat(context.getBean(BillingProperties.class).getGeneration().getBaseTokens())
                    .isEqualTo(3L);
            assertThat(context.getBean(BillingProperties.class).getGeneration().getTokensPerThousandCharacters())
                    .isEqualByComparingTo("0.35");
            BillingConfigurationPreflight.verifyConfiguredRatio(context.getEnvironment());
        });
    }

    @Test
    void acceptsExplicitWholeTokensPerSourceMinute() {
        preflightContext(null)
                .withPropertyValues("billing.transcription.tokens-per-minute=10")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(BillingProperties.class).getTranscription().getTokensPerMinute())
                            .isEqualTo("10");
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "0", "-1", "1.0", "10.5", "1e2", "1 0", "0x10", "9223372036854775808"})
    void rejectsInvalidTranscriptionRateBeforeStartup(String rate) {
        preflightContext(null)
                .withPropertyValues("billing.transcription.tokens-per-minute=" + rate)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("billing.transcription.tokens-per-minute");
                });
    }

    @Test
    @DisplayName("accepts a positive content-length per-question-type tariff rate")
    void preflight_withValidGenerationTariffRate_acceptsTypedConfiguration() {
        preflightContext(null)
                .withPropertyValues(
                        "billing.generation.tariff-version=v1-content-length-per-question-type",
                        "billing.generation.base-tokens=5",
                        "billing.generation.tokens-per-thousand-characters=0.75"
                )
                .run(context -> {
                    assertThat(context.getStartupFailure()).isNull();
                    assertThat(context.getBean(BillingProperties.class).getGeneration().getBaseTokens()).isEqualTo(5L);
                    assertThat(context.getBean(BillingProperties.class).getGeneration().getTokensPerThousandCharacters())
                            .isEqualByComparingTo("0.75");
                });
    }

    @Test
    @DisplayName("rejects a zero content-length tariff rate before the application starts")
    void preflight_withZeroGenerationTariffRate_rejectsConfiguration() {
        preflightContext(null)
                .withPropertyValues("billing.generation.tokens-per-thousand-characters=0")
                .run(context -> {
                    assertThat(context.getStartupFailure()).isNotNull();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("billing.generation.tokens-per-thousand-characters");
                });
    }

    @Test
    @DisplayName("accepts a valid positive integer ratio")
    void preflight_withValidRatio_acceptsTypedConfiguration() {
        preflightContext("2000").run(context -> {
            assertThat(context.getStartupFailure()).isNull();
            assertThat(context.getBean(BillingProperties.class).getTokenToLlmRatio()).isEqualTo(2000L);
            BillingConfigurationPreflight.verifyConfiguredRatio(context.getEnvironment());
        });
    }

    @ParameterizedTest(name = "rejects invalid ratio [{0}]")
    @ValueSource(strings = {"0", "-1", "1.0", "9223372036854775808", " "})
    @DisplayName("rejects zero, negative, decimal, overflow, and whitespace ratios")
    void preflight_withInvalidRatio_rejectsConfiguration(String ratio) {
        Throwable failure = runPreflightAndCaptureFailure(ratio);

        assertThat(failure).isNotNull();
        assertThat(failure).hasStackTraceContaining("billing.token-to-llm-ratio");
    }

    private Throwable runPreflightAndCaptureFailure(String ratio) {
        AtomicReference<Throwable> failure = new AtomicReference<>();

        preflightContext(ratio).run(context -> {
            if (context.getStartupFailure() != null) {
                failure.set(context.getStartupFailure());
                return;
            }

            try {
                BillingConfigurationPreflight.verifyConfiguredRatio(context.getEnvironment());
            } catch (RuntimeException exception) {
                failure.set(exception);
            }
        });

        return failure.get();
    }

    private ApplicationContextRunner preflightContext(String ratio) {
        ApplicationContextRunner contextRunner = new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("config-preflight"))
                .withUserConfiguration(BillingConfigurationPreflight.PreflightConfiguration.class);

        return ratio == null
                ? contextRunner
                : contextRunner.withPropertyValues("billing.token-to-llm-ratio=" + ratio);
    }
}
