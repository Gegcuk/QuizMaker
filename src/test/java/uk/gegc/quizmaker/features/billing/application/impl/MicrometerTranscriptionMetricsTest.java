package uk.gegc.quizmaker.features.billing.application.impl;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;
import uk.gegc.quizmaker.features.billing.application.TranscriptionMetrics;
import uk.gegc.quizmaker.features.billing.application.TranscriptionMetrics.BillingOutcome;
import uk.gegc.quizmaker.features.billing.application.TranscriptionMetrics.StageOutcome;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.DispatchState;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Failure;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Invocation;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Outcome;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.ProviderProvenance;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.ProviderTranscript;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Result;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.UnknownAcceptance;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps.AudioDuration;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static uk.gegc.quizmaker.features.billing.application.TranscriptionMetrics.Attempt.INITIAL;
import static uk.gegc.quizmaker.features.billing.application.TranscriptionMetrics.Attempt.PLATFORM_RETRY;
import static uk.gegc.quizmaker.features.billing.application.TranscriptionMetrics.Occurrence.FIRST;
import static uk.gegc.quizmaker.features.billing.application.TranscriptionMetrics.Occurrence.REPLAY;
import static uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.DispatchState.DISPATCHED;
import static uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.DispatchState.NOT_DISPATCHED;

class MicrometerTranscriptionMetricsTest {
    private static final String PREFIX = "quizmaker.transcription.";
    private static final ProviderTranscript TEXT = new ProviderTranscript("Private lecture",
            new ProviderProvenance("private-model", "private-request"));
    private final UUID stageId = UUID.randomUUID();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final TranscriptionMetrics metrics = new MicrometerTranscriptionMetrics(registry);

    @AfterEach
    void closeRegistry() {
        registry.close();
    }

    @Test
    void providerAttemptsAndDeliveryCannotSettleOrRepriceTheThirtyMinuteOffer() {
        var offer = offer(1_800_000, 300);
        metrics.offered(FIRST, offer);
        metrics.provider(FIRST, INITIAL, result(DISPATCHED, TEXT), Duration.ofMillis(250), 73L);
        metrics.provider(FIRST, INITIAL, result(DISPATCHED, Failure.TEMPORARY_FAILURE), Duration.ofSeconds(2), null);
        var retry = result(DISPATCHED, TEXT);
        metrics.provider(FIRST, PLATFORM_RETRY, retry, Duration.ofSeconds(3), 29L);
        metrics.provider(REPLAY, PLATFORM_RETRY, retry, Duration.ofSeconds(3), 29L);

        assertAttempt("INITIAL", "DISPATCHED", "TRANSCRIPT", "reported", 250);
        assertAttempt("INITIAL", "DISPATCHED", "TEMPORARY_FAILURE", "absent", 2_000);
        assertAttempt("PLATFORM_RETRY", "DISPATCHED", "TRANSCRIPT", "reported", 3_000);
        assertSummary("provider.tokens", 73, "attempt", "INITIAL");
        assertSummary("provider.tokens", 29, "attempt", "PLATFORM_RETRY");
        assertThat(registry.find(PREFIX + "stage.duration").timer()).isNull();
        assertUnsettled();

        metrics.stageFinished(FIRST, StageOutcome.DELIVERED, Duration.ofSeconds(42));
        metrics.stageFinished(REPLAY, StageOutcome.DELIVERED, Duration.ofSeconds(42));
        var stage = registry.get(PREFIX + "stage.duration").tag("outcome", "DELIVERED").timer();
        assertThat(stage.count()).isOne();
        assertThat(stage.totalTime(TimeUnit.SECONDS)).isEqualTo(42);
        assertSummary("source.seconds", 1_800);
        assertSummary("billing.tokens", 300, "fact", "offered");
        assertUnsettled();

        metrics.settled(FIRST, 300);
        assertSummary("billing.tokens", 300, "fact", "settled");
        assertReplay("provider");
        assertReplay("stage");
    }

    @Test
    void lowFundsThenTopUpAndCommittedSettlementRemainSeparateEvenOnReplay() {
        var offer = offer(1_820_000, 304);
        metrics.offered(FIRST, offer);
        metrics.billing(FIRST, BillingOutcome.INSUFFICIENT_FUNDS);
        metrics.billing(REPLAY, BillingOutcome.INSUFFICIENT_FUNDS);
        assertUnsettled();

        // The stage rereads its frozen offer after a top-up. The reservation has no debit yet.
        metrics.offered(REPLAY, offer);
        metrics.billing(FIRST, BillingOutcome.RESERVED);
        metrics.billing(FIRST, BillingOutcome.PENDING);
        assertUnsettled();
        metrics.settled(FIRST, 304);
        metrics.settled(REPLAY, 304);

        assertSummary("source.seconds", 1_820);
        assertSummary("billing.tokens", 304, "fact", "offered");
        assertSummary("billing.tokens", 304, "fact", "settled");
        assertBilling("INSUFFICIENT_FUNDS");
        assertBilling("RESERVED");
        assertBilling("PENDING");
        assertReplay("offer");
        assertReplay("billing");
        assertReplay("settlement");
        assertThat(registry.find(PREFIX + "provider.duration").timer()).isNull();
    }

    @ParameterizedTest
    @EnumSource(value = DispatchState.class, names = {"DISPATCHED", "UNKNOWN"})
    void uncertainAcceptanceDoesNotCreateUsageDeliveryOrDebit(DispatchState dispatch) {
        metrics.provider(FIRST, INITIAL, result(dispatch, UnknownAcceptance.INSTANCE), Duration.ofMillis(80), null);
        metrics.billing(FIRST, BillingOutcome.UNKNOWN);
        assertAttempt("INITIAL", dispatch.name(), "UNKNOWN_ACCEPTANCE", "absent", 80);
        assertBilling("UNKNOWN");
        assertThat(registry.getMeters()).hasSize(2);
    }

    @Test
    void missingUsageIsDifferentFromAnExplicitZeroAndPreDispatchFailure() {
        metrics.provider(FIRST, INITIAL, result(NOT_DISPATCHED, Failure.DEADLINE_BEFORE_DISPATCH),
                Duration.ofMillis(10), null);
        metrics.provider(FIRST, INITIAL, result(DISPATCHED, TEXT), Duration.ofMillis(21), null);
        assertThat(registry.find(PREFIX + "provider.tokens").summary()).isNull();
        metrics.provider(FIRST, INITIAL, result(DISPATCHED, TEXT), Duration.ofMillis(33), 0L);
        assertAttempt("INITIAL", "NOT_DISPATCHED", "DEADLINE_BEFORE_DISPATCH", "absent", 10);
        assertAttempt("INITIAL", "DISPATCHED", "TRANSCRIPT", "absent", 21);
        assertAttempt("INITIAL", "DISPATCHED", "TRANSCRIPT", "reported", 33);
        assertSummary("provider.tokens", 0, "attempt", "INITIAL");
        assertUnsettled();
    }

    @Test
    void expiryCancellationAndDefinitiveFailureNeverEmitSettledAmounts() {
        metrics.billing(FIRST, BillingOutcome.EXPIRED);
        metrics.stageFinished(FIRST, StageOutcome.CANCELLED, Duration.ofSeconds(1));
        metrics.stageFinished(FIRST, StageOutcome.DEFINITIVE_FAILURE, Duration.ofSeconds(5));
        metrics.billing(FIRST, BillingOutcome.RELEASED);
        assertBilling("EXPIRED");
        assertBilling("RELEASED");
        assertThat(registry.get(PREFIX + "stage.duration").tag("outcome", "CANCELLED")
                .timer().totalTime(TimeUnit.SECONDS)).isOne();
        assertThat(registry.get(PREFIX + "stage.duration").tag("outcome", "DEFINITIVE_FAILURE")
                .timer().totalTime(TimeUnit.SECONDS)).isEqualTo(5);
        assertUnsettled();
    }

    @Test
    void distinctPrivateInputsShareExactlyTheSameBoundedMeters() {
        for (int i = 1; i <= 25; i++) {
            var offer = offer(60_001, 11, i);
            var text = new ProviderTranscript("Private lecture " + i,
                    new ProviderProvenance("model-" + i, "request-" + i));
            metrics.offered(FIRST, offer);
            metrics.billing(FIRST, BillingOutcome.RESERVED);
            metrics.provider(FIRST, INITIAL, result(DISPATCHED, text), Duration.ofSeconds(2), 80L);
            metrics.stageFinished(FIRST, StageOutcome.DELIVERED, Duration.ofSeconds(9));
            metrics.settled(FIRST, 11);
            metrics.settled(REPLAY, 11);
        }
        assertThat(registry.getMeters()).hasSize(8);
        assertTags("source.seconds");
        assertTags("billing.tokens", Tag.of("fact", "offered"));
        assertTags("billing.tokens", Tag.of("fact", "settled"));
        assertTags("billing.outcomes", Tag.of("outcome", "RESERVED"));
        assertTags("provider.duration", Tag.of("attempt", "INITIAL"), Tag.of("dispatch", "DISPATCHED"),
                Tag.of("outcome", "TRANSCRIPT"), Tag.of("usage", "reported"));
        assertTags("provider.tokens", Tag.of("attempt", "INITIAL"));
        assertTags("stage.duration", Tag.of("outcome", "DELIVERED"));
        assertTags("replays", Tag.of("event", "settlement"));
        assertThat(registry.get(PREFIX + "source.seconds").summary().max()).isEqualTo(60.001);
        assertThat(registry.get(PREFIX + "billing.tokens").tag("fact", "offered").summary().count()).isEqualTo(25);
    }

    @Test
    void invalidSamplesCannotInventUsageOrASettlement() {
        metrics.provider(FIRST, INITIAL, result(DISPATCHED, TEXT), Duration.ofMillis(10), -1L);
        metrics.provider(FIRST, INITIAL, result(NOT_DISPATCHED, Failure.INVALID_INPUT), Duration.ZERO, 42L);
        metrics.provider(FIRST, INITIAL, result(DISPATCHED, TEXT), Duration.ofSeconds(-1), 1L);
        metrics.stageFinished(FIRST, StageOutcome.DELIVERED, Duration.ofSeconds(-1));
        metrics.settled(FIRST, 0);
        metrics.settled(FIRST, -1);
        assertAttempt("INITIAL", "DISPATCHED", "TRANSCRIPT", "absent", 10);
        assertAttempt("INITIAL", "NOT_DISPATCHED", "INVALID_INPUT", "absent", 0);
        assertThat(registry.getMeters()).hasSize(2);
    }

    @Test
    void brokenRegistryCannotInterruptTheStageOrExposeDiagnostics() {
        var stage = new RecordingStage(metrics);
        var attempted = new ArrayList<String>();
        registry.config().meterFilter(new MeterFilter() {
            @Override
            public Meter.Id map(Meter.Id id) {
                attempted.add(id.getName());
                throw new IllegalStateException("private storage path " + stageId);
            }
        });
        Logger logger = (Logger) LoggerFactory.getLogger(MicrometerTranscriptionMetrics.class);
        var logs = new ListAppender<ILoggingEvent>();
        logs.start();
        logger.addAppender(logs);
        try {
            var unknown = result(DispatchState.UNKNOWN, UnknownAcceptance.INSTANCE);
            assertThat(stage.dispatch(unknown)).isSameAs(unknown);
            stage.replay(unknown);
            assertThat(stage.calls).containsExactly("dispatch");

            // A different recording can finish while the first dispatch is unresolved.
            var independent = new RecordingStage(metrics);
            independent.deliveredAndSettled(offer(1_820_000, 304));
            assertThat(independent.calls).containsExactly("deliver", "settle:304");
            assertThat(stage.calls).containsExactly("dispatch");
            assertThat(attempted).containsExactly(PREFIX + "provider.duration", PREFIX + "replays",
                    PREFIX + "billing.tokens", PREFIX + "billing.outcomes", PREFIX + "stage.duration",
                    PREFIX + "billing.tokens");
            assertThat(logs.list).singleElement().satisfies(event -> {
                assertThat(event.getFormattedMessage()).isEqualTo("Could not record a transcription metric");
                assertThat(event.getArgumentArray()).isNullOrEmpty();
                assertThat(event.getThrowableProxy()).isNull();
            });
        } finally {
            logger.detachAppender(logs);
            logs.stop();
        }
    }

    private TranscriptionQuote offer(long milliseconds, long amount) {
        return offer(milliseconds, amount, 1);
    }

    private TranscriptionQuote offer(long milliseconds, long amount, int stream) {
        var uploaded = Instant.parse("2026-12-14T14:00:00Z");
        var source = new TranscriptionQuote.Source(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                stream, new AudioDuration(milliseconds, 1_000), uploaded, uploaded.plus(Duration.ofDays(1)));
        return new TranscriptionQuote(1, UUID.randomUUID(), source, uploaded.plusSeconds(900), 10, amount);
    }

    private Result result(DispatchState dispatch, Outcome outcome) {
        return new Result(new Invocation(MediaTranscriptionService.CONTRACT_VERSION, stageId, UUID.randomUUID()),
                dispatch, outcome);
    }

    private void assertAttempt(String attempt, String dispatch, String outcome, String usage, long milliseconds) {
        var timer = registry.get(PREFIX + "provider.duration")
                .tags("attempt", attempt, "dispatch", dispatch, "outcome", outcome, "usage", usage).timer();
        assertThat(timer.count()).isOne();
        assertThat(timer.totalTime(TimeUnit.MILLISECONDS)).isEqualTo(milliseconds);
    }

    private void assertSummary(String name, double amount, String... tags) {
        var summary = registry.get(PREFIX + name).tags(tags).summary();
        assertThat(summary.count()).isOne();
        assertThat(summary.totalAmount()).isEqualTo(amount);
    }

    private void assertTags(String name, Tag... tags) {
        var meter = registry.get(PREFIX + name).tags(List.of(tags)).meter();
        assertThat(meter.getId().getTags()).containsExactlyInAnyOrder(tags);
    }

    private void assertBilling(String outcome) {
        assertThat(registry.get(PREFIX + "billing.outcomes").tag("outcome", outcome).counter().count()).isOne();
    }

    private void assertReplay(String event) {
        assertThat(registry.get(PREFIX + "replays").tag("event", event).counter().count()).isOne();
    }

    private void assertUnsettled() {
        assertThat(registry.find(PREFIX + "billing.tokens").tag("fact", "settled").summary()).isNull();
    }

    /** A controlled event producer. The business calls occur independently of metrics delivery. */
    private static final class RecordingStage {
        private final TranscriptionMetrics metrics;
        private final List<String> calls = new ArrayList<>();

        private RecordingStage(TranscriptionMetrics metrics) {
            this.metrics = metrics;
        }

        Result dispatch(Result result) {
            calls.add("dispatch");
            metrics.provider(FIRST, INITIAL, result, Duration.ofSeconds(1), null);
            return result;
        }

        void replay(Result result) {
            metrics.provider(REPLAY, INITIAL, result, Duration.ofSeconds(1), null);
        }

        void deliveredAndSettled(TranscriptionQuote offer) {
            metrics.offered(FIRST, offer);
            metrics.billing(FIRST, BillingOutcome.RESERVED);
            calls.add("deliver");
            metrics.stageFinished(FIRST, StageOutcome.DELIVERED, Duration.ofSeconds(7));
            calls.add("settle:" + offer.amount());
            metrics.settled(FIRST, offer.amount());
        }
    }
}
