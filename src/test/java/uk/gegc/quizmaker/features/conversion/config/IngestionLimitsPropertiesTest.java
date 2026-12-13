package uk.gegc.quizmaker.features.conversion.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import uk.gegc.quizmaker.features.billing.application.InternalBillingService;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource;
import uk.gegc.quizmaker.features.conversion.application.TranscriptionTransport;
import uk.gegc.quizmaker.features.conversion.infra.OpenAiTranscriptionConfiguration;
import uk.gegc.quizmaker.features.document.application.DocumentProcessingLimits;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.util.Throwables.getStackTrace;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class IngestionLimitsPropertiesTest {
    private static final String RECORDING = "quizmaker.ingestion.recording.limits.";
    private static final String LINK = "quizmaker.ingestion.link.limits.";
    private static final String RECORDING_ENV = "QUIZMAKER_INGESTION_RECORDING_LIMITS_";
    private static final String LINK_ENV = "QUIZMAKER_INGESTION_LINK_LIMITS_";
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(IngestionLimitsConfiguration.class);

    @Test
    void bindsWholeRecordingLimitsWithoutSupplyingAnyLinkPolicy() {
        runner.withUserConfiguration(RecordingMimeConfiguration.class, DocumentProcessingLimits.class)
                .withPropertyValues("quizmaker.ingestion.recording.mime.allowed-types=video/mp4")
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(RecordingLimitsProperties.class)
                            .hasSingleBean(LinkLimitsProperties.class);
                    assertRecording(context.getBean(RecordingLimitsProperties.class));
                    LinkLimitsProperties link = context.getBean(LinkLimitsProperties.class);
                    assertThat(link.connectTimeout()).isEmpty();
                    assertThat(link.readTimeout()).isEmpty();
                    assertThat(link.maxRedirects()).isEmpty();
                    assertThat(context.getBean(RecordingMimeProperties.class).allowedTypes()).containsExactly("video/mp4");
                    assertThat(context.getBean(DocumentProcessingLimits.class).getMaxUploadBytes()).isEqualTo(157_286_400L);
                    assertThat(OpenAiTranscriptionConfiguration.MAX_FILE_BYTES).isEqualTo(25_000_000);
                });
    }

    @Test
    void bindsExplicitValuesInMinutesBytesAndMillisecondsWithoutRounding() {
        runner.withPropertyValues(RECORDING + "max-duration-minutes=120", RECORDING + "max-bytes=250000000",
                        RECORDING + "stage-budget-minutes=10", LINK + "connect-timeout-ms=1234",
                        LINK + "read-timeout-ms=5678", LINK + "max-redirects=2")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertRecording(context.getBean(RecordingLimitsProperties.class));
                    assertLink(context.getBean(LinkLimitsProperties.class));
                });
    }

    @Test
    void linkSettingsAreIndependentAndSupportThePositiveIntegerBoundary() {
        runner.withPropertyValues(LINK + "read-timeout-ms=1", LINK + "max-redirects=2147483647")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    LinkLimitsProperties link = context.getBean(LinkLimitsProperties.class);
                    assertThat(link.connectTimeout()).isEmpty();
                    assertThat(link.readTimeout()).contains(Duration.ofMillis(1));
                    assertThat(link.maxRedirects()).contains(Integer.MAX_VALUE);
                });
    }

    @ParameterizedTest
    @CsvSource({
            "recording.limits.max-duration-minutes,119", "recording.limits.max-duration-minutes,121",
            "recording.limits.max-bytes,249999999", "recording.limits.max-bytes,250000001",
            "recording.limits.max-bytes,262144000", "recording.limits.stage-budget-minutes,9",
            "recording.limits.stage-budget-minutes,11", "recording.limits.max-duration-minutes,0",
            "recording.limits.max-bytes,-1", "recording.limits.stage-budget-minutes,2147483648",
            "recording.limits.max-bytes,''", "recording.limits.stage-budget-minutes,PT10M",
            "link.limits.connect-timeout-ms,0", "link.limits.read-timeout-ms,-1",
            "link.limits.max-redirects,2147483648", "link.limits.connect-timeout-ms,9223372036854775808",
            "link.limits.read-timeout-ms,''", "link.limits.max-redirects,1.5", "link.limits.read-timeout-ms,1s"
    })
    void invalidOrChangedLimitsStopStartupInsteadOfFallingBack(String suffix, String value) {
        String property = "quizmaker.ingestion." + suffix;
        runner.withPropertyValues(property + "=" + value).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalArgumentException.class)
                    .hasStackTraceContaining(property);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {RECORDING + "stage-budget-minute", LINK + "max-redirets"})
    void rejectsUnknownPropertiesAlongsideValidSettings(String key) {
        runner.withPropertyValues(LINK + "max-redirects=2", RECORDING + "stage-budget-minutes=10", key + "=1")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasStackTraceContaining("Unknown property under " +
                            key.substring(0, key.lastIndexOf('.') + 1));
                });
    }

    @Test
    void conflictingSpellingsInOnePropertySourceCannotHideAnInvalidLimit() {
        runner.withPropertyValues(LINK + "read-timeout-ms=5678", LINK + "readTimeoutMs=0")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasStackTraceContaining("Conflicting keys for " + LINK + "read-timeout-ms");
                });
    }

    @Test
    void anOverrideInAHigherPrioritySourceStillWins() {
        runner.withPropertyValues(LINK + "read-timeout-ms=5678")
                .withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
                        new MapPropertySource("override", Map.of(LINK + "readTimeoutMs", "1234"))))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(LinkLimitsProperties.class).readTimeout()).contains(Duration.ofMillis(1234));
                });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void environmentNamesReachTheRealBinder(boolean separated) {
        withEnvironment(Map.of(
                RECORDING_ENV + (separated ? "MAX_DURATION_MINUTES" : "MAXDURATIONMINUTES"), "120",
                RECORDING_ENV + (separated ? "MAX_BYTES" : "MAXBYTES"), "250000000",
                RECORDING_ENV + (separated ? "STAGE_BUDGET_MINUTES" : "STAGEBUDGETMINUTES"), "10",
                LINK_ENV + (separated ? "CONNECT_TIMEOUT_MS" : "CONNECTTIMEOUTMS"), "1234",
                LINK_ENV + (separated ? "READ_TIMEOUT_MS" : "READTIMEOUTMS"), "5678",
                LINK_ENV + (separated ? "MAX_REDIRECTS" : "MAXREDIRECTS"), "2",
                "QUIZMAKER_INGESTION_RECORDING_OTHER", "unrelated"))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertRecording(context.getBean(RecordingLimitsProperties.class));
                    assertLink(context.getBean(LinkLimitsProperties.class));
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"MAX_DURATION_MINUTES", "MAXDURATIONMINUTES", "MAX_BYTES", "MAXBYTES",
            "STAGE_BUDGET_MINUTES", "STAGEBUDGETMINUTES"})
    void environmentCannotSilentlyResetAnInvalidRecordingLimitToItsDefault(String name) {
        withEnvironment(Map.of(RECORDING_ENV + name, "0")).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining(RECORDING);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {RECORDING_ENV + "MAX_BYTE", LINK_ENV + "REDIRECTS", LINK_ENV + "READ_TIMEOUT_MS_0"})
    void unknownEnvironmentKeysFailWithoutExposingTheirValues(String key) {
        withEnvironment(Map.of(key, "synthetic-value-to-redact", LINK_ENV + "MAXREDIRECTS", "1"))
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(getStackTrace(context.getStartupFailure()))
                            .contains("Unknown environment key").doesNotContain("synthetic-value-to-redact");
                });
    }

    @ParameterizedTest
    @CsvSource({"RECORDING,MAX_BYTES,250000000,250000000", "LINK,READ_TIMEOUT_MS,100,101"})
    void duplicateEnvironmentSpellingsFailEvenIfValuesAgree(String group, String key, String first, String other) {
        String prefix = group.equals("LINK") ? LINK_ENV : RECORDING_ENV;
        withEnvironment(Map.of(prefix + key, first, prefix + key.replace("_", ""), other))
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasStackTraceContaining("Conflicting keys for ");
                });
    }

    @Test
    void reconstructedConsumerKeepsTheSuppliedDeadlineWithoutDispatchStorageOrBilling() {
        PreparedAudioSource audio = mock(PreparedAudioSource.class);
        TranscriptionTransport transport = mock(TranscriptionTransport.class);
        InternalBillingService billing = mock(InternalBillingService.class);
        runner.withBean(PreparedAudioSource.class, () -> audio)
                .withBean(TranscriptionTransport.class, () -> transport)
                .withBean(InternalBillingService.class, () -> billing)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    Clock start = at("12:00:00");
                    RecordingLimitsProperties limits = context.getBean(RecordingLimitsProperties.class);
                    var initial = new StageConsumer(limits, start.instant().plus(limits.stageBudget()));
                    assertThat(initial.fits(Duration.ofMinutes(110), 240_000_000L)).isTrue();
                    assertThat(initial.deadline()).isEqualTo(Instant.parse("2026-10-23T12:10:00Z"));
                    assertThat(initial.remaining(start)).isEqualTo(Duration.ofMinutes(10));

                    var resumed = new StageConsumer(context.getBean(RecordingLimitsProperties.class), initial.deadline());
                    assertThat(resumed.fits(Duration.ofMinutes(110), 240_000_000L)).isTrue();
                    assertThat(resumed.remaining(at("12:09:00"))).isEqualTo(Duration.ofMinutes(1));
                    assertThat(resumed.remaining(at("12:09:59.999999999"))).isEqualTo(Duration.ofNanos(1));
                    assertThat(resumed.remaining(at("12:10:00"))).isZero();
                    assertThat(resumed.remaining(at("12:10:00.000000001"))).isZero();
                });
        verifyNoInteractions(audio, transport, billing);
    }

    private static Clock at(String time) {
        return Clock.fixed(Instant.parse("2026-10-23T" + time + "Z"), ZoneOffset.UTC);
    }

    private record StageConsumer(RecordingLimitsProperties limits, Instant deadline) {
        boolean fits(Duration duration, long bytes) {
            return duration.compareTo(limits.maxDuration()) <= 0 && bytes <= limits.maxBytes();
        }

        Duration remaining(Clock clock) {
            Duration remaining = Duration.between(clock.instant(), deadline);
            return remaining.isNegative() ? Duration.ZERO : remaining;
        }
    }

    private ApplicationContextRunner withEnvironment(Map<String, Object> variables) {
        return runner.withInitializer(context -> {
            String name = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
            context.getEnvironment().getPropertySources().replace(name, new SystemEnvironmentPropertySource(name, variables));
        });
    }

    private static void assertRecording(RecordingLimitsProperties limits) {
        assertThat(limits.maxDuration()).isEqualTo(Duration.ofMinutes(120));
        assertThat(limits.maxBytes()).isEqualTo(250_000_000L);
        assertThat(limits.stageBudget()).isEqualTo(Duration.ofMinutes(10));
    }

    private static void assertLink(LinkLimitsProperties limits) {
        assertThat(limits.connectTimeout()).contains(Duration.ofMillis(1234));
        assertThat(limits.readTimeout()).contains(Duration.ofMillis(5678));
        assertThat(limits.maxRedirects()).contains(2);
    }
}
