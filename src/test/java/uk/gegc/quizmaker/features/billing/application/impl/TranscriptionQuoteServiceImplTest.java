package uk.gegc.quizmaker.features.billing.application.impl;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import uk.gegc.quizmaker.features.billing.application.BillingProperties;
import uk.gegc.quizmaker.features.billing.application.TranscriptionMetrics;
import uk.gegc.quizmaker.features.billing.application.TranscriptionMetrics.Occurrence;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote.Confirmation;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote.Source;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteAuthority;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteJson;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteService;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteService.Confirm;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteService.Failure;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteService.Rejected;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps.AudioDuration;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector.Verified;
import uk.gegc.quizmaker.features.conversion.config.RecordingLimitsProperties;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TranscriptionQuoteServiceImplTest {
    private static final Instant UPLOADED = Instant.parse("2026-12-14T14:00:00Z");
    private static final Instant EXPIRES = UPLOADED.plus(1, ChronoUnit.DAYS);
    private static final Instant NOW = UPLOADED.plusSeconds(900);
    private static final UUID OWNER = UUID.randomUUID();
    private static final UUID RECORDING = UUID.randomUUID();
    private static final UUID REVISION = UUID.randomUUID();

    private final Stage stage = new Stage();

    @Test
    void originalDeadlineAndPriceSurviveRateChangeAndRestart() throws Exception {
        var service = service(NOW, "10");
        var offer = service.quote(RECORDING);
        assertThat(offer.amount()).isEqualTo(304);
        assertThat(offer.issuedAt()).isEqualTo(NOW);
        assertThat(offer.source().expiresAt()).isEqualTo(EXPIRES);
        assertThat(offer.source().audioStream()).isEqualTo(1);
        assertThat(offer.source().duration()).isEqualTo(new AudioDuration(87_360_000, 48_000));
        stage.offer = restore(offer, TranscriptionQuote.class);

        var changed = service(EXPIRES.minusNanos(1), "27");
        assertThat(changed.quote(RECORDING)).isEqualTo(offer);
        var command = new Confirm(RECORDING, offer.offerId(), UUID.randomUUID());
        var first = changed.confirm(command);
        assertThat(first.replay()).isFalse();
        assertThat(first.confirmation().commandId()).isEqualTo(command.commandId());
        assertThat(first.confirmation().quote()).isEqualTo(offer);
        assertThat(first.confirmation().confirmedAt()).isEqualTo(EXPIRES.minusNanos(1));

        // Only the stage supplies a committed receipt. Rebuild from its retained facts alone.
        var restored = restore(first.confirmation(), Confirmation.class);
        stage.committed = restored;
        stage.offer = restored.quote();
        stage.source = restored.quote().source();
        var replay = service(EXPIRES.plusSeconds(3600), null).confirm(command);
        assertThat(replay.replay()).isTrue();
        assertThat(replay.confirmation()).isEqualTo(first.confirmation());
        assertThat(replay.confirmation().quote().amount()).isEqualTo(304);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 1})
    void expiryRejectsFirstConfirmationAndDoesNotExtendOrReplaceTheOffer(long nanosAfterExpiry) {
        stage.offer = service(NOW, "10").quote(RECORDING);
        var command = commandFor(stage.offer);
        var service = service(EXPIRES.plusNanos(nanosAfterExpiry), "20");
        rejected(Failure.EXPIRED, () -> service.confirm(command));
        rejected(Failure.EXPIRED, () -> service.quote(RECORDING));
        stage.offer = null;
        rejected(Failure.EXPIRED, () -> service.quote(RECORDING));
    }

    @Test
    void deadlineReachedWhileResolvingStageEvidencePreventsFirstConfirmation() {
        stage.offer = service(NOW, "10").quote(RECORDING);
        var command = commandFor(stage.offer);
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(invocation -> stage.lookedUp ? EXPIRES : EXPIRES.minusNanos(1));
        var service = new TranscriptionQuoteServiceImpl(new BillingProperties(), clock, Optional.of(stage));
        rejected(Failure.EXPIRED, () -> service.confirm(command));
        assertThat(stage.lookedUp).isTrue();
    }

    @Test
    void missingRateBlocksOnlyFreshOffersAndNoAmountWraps() {
        var unconfigured = service(NOW, null);
        rejected(Failure.RATE_MISSING, () -> unconfigured.quote(RECORDING));
        rejected(Failure.PRICE_OVERFLOW, () -> service(NOW, Long.toString(Long.MAX_VALUE)).quote(RECORDING));
        stage.offer = service(NOW, "10").quote(RECORDING);
        assertThat(unconfigured.quote(RECORDING)).isEqualTo(stage.offer);
        assertThat(unconfigured.confirm(commandFor(stage.offer)).confirmation().quote()).isEqualTo(stage.offer);
    }

    @Test
    void differentEncodingsAndPostConfirmationProviderWorkCannotChangeThePrice() throws Exception {
        var caps = new RecordingCaps(new RecordingLimitsProperties(null, null, null));
        var audio = new Verified(Format.MP3, "audio/mpeg", 0, 28_800_000, caps.checkDuration(79_380_000, 44_100));
        var video = new Verified(Format.MP4, "video/mp4", 1, 180_000_000, caps.checkDuration(86_400_000, 48_000));

        for (var inspected : new Verified[]{audio, video}) {
            UUID recording = UUID.randomUUID();
            stage.source = Source.inspected(OWNER, recording, UUID.randomUUID(), inspected, UPLOADED, EXPIRES);
            stage.offer = null;
            stage.committed = null;
            var service = service(NOW, "10");
            stage.offer = service.quote(recording);
            var command = commandFor(stage.offer);
            stage.committed = service.confirm(command).confirmation();
            assertThat(stage.committed.quote().amount()).isEqualTo(300);
            assertThat(stage.committed.quote().source().duration()).isEqualTo(inspected.duration());

            // Simulate downstream usage only after consent. Rounding 901 s and 899 s separately would cost 301.
            var chunks = inspected == audio ? new int[]{1800} : new int[]{901, 899};
            assertThat(chunks).hasSize(inspected == audio ? 1 : 2);
            for (int seconds : chunks) {
                stage.recordProviderUsage(seconds, inspected == audio ? 180 : 240);
            }
            var replay = service(NOW.plusSeconds(60), "22").confirm(command);
            assertThat(replay.replay()).isTrue();
            assertThat(replay.confirmation()).isEqualTo(stage.committed);
            assertThat(replay.confirmation().quote().amount()).isEqualTo(300);
        }
        assertThat(stage.providerSeconds).isEqualTo(3600);
        assertThat(stage.providerTokens).isEqualTo(660);
    }

    @Test
    void currentAccessIsCheckedForIssueReadConfirmationAndReplay() {
        var service = service(NOW, "10");
        stage.authorized = false;
        rejected(Failure.DENIED, () -> service.quote(RECORDING));
        stage.authorized = true;
        stage.offer = service.quote(RECORDING);
        var command = commandFor(stage.offer);
        stage.actor = UUID.randomUUID();
        rejected(Failure.DENIED, () -> service.quote(RECORDING));
        rejected(Failure.DENIED, () -> service.confirm(command));
        stage.actor = OWNER;
        stage.committed = service.confirm(command).confirmation();
        stage.authorized = false;
        rejected(Failure.DENIED, () -> service(EXPIRES, "10").confirm(command));
        stage.authorized = true;
        assertThat(service(EXPIRES, "10").confirm(command).replay()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"revision", "track", "duration", "owner", "deadline"})
    void rejectsAnOfferThatNoLongerMatchesTheAuthorizedSelection(String change) {
        var service = service(NOW, "10");
        stage.offer = service.quote(RECORDING);
        var command = commandFor(stage.offer);
        var original = stage.source;
        stage.actor = change.equals("owner") ? UUID.randomUUID() : OWNER;
        long shift = change.equals("deadline") ? 1 : 0;
        stage.source = new Source(stage.actor, RECORDING, change.equals("revision") ? UUID.randomUUID() : REVISION,
                change.equals("track") ? 0 : 1, change.equals("duration") ? new AudioDuration(1, 1) : original.duration(),
                UPLOADED.plusSeconds(shift), EXPIRES.plusSeconds(shift));
        rejected(Failure.STALE_SOURCE, () -> service.quote(RECORDING));
        rejected(Failure.STALE_SOURCE, () -> service.confirm(command));
    }

    @Test
    void changedBodyOrCommandCanNeverReuseConsentEvenAfterExpiry() {
        var service = service(NOW, "10");
        var offer = service.quote(RECORDING);
        var command = commandFor(offer);
        rejected(Failure.CONFLICT, () -> service.confirm(command));
        stage.offer = offer;
        var changed = new Confirm(RECORDING, UUID.randomUUID(), command.commandId());
        rejected(Failure.CONFLICT, () -> service.confirm(changed));
        stage.committed = service.confirm(command).confirmation();
        var late = service(EXPIRES.plusSeconds(1), "42");
        rejected(Failure.CONFLICT, () -> late.confirm(changed));
        rejected(Failure.CONFLICT, () -> late.confirm(commandFor(offer)));
        rejected(Failure.DENIED, () -> late.confirm(new Confirm(UUID.randomUUID(), offer.offerId(), command.commandId())));
        assertThat(late.confirm(command).confirmation()).isSameAs(stage.committed);
    }

    @Test
    void sameCommandIdCannotConsumeASecondValidOfferForAnotherRecording() {
        var service = service(NOW, "10");
        stage.offer = service.quote(RECORDING);
        var original = commandFor(stage.offer);
        var committed = service.confirm(original).confirmation();

        UUID other = UUID.randomUUID();
        stage.source = new Source(OWNER, other, UUID.randomUUID(), 0, new AudioDuration(60, 1), UPLOADED, EXPIRES);
        stage.offer = null;
        stage.offer = service.quote(other);
        assertThat(stage.offer.amount()).isEqualTo(10);
        var changed = new Confirm(other, stage.offer.offerId(), original.commandId());
        stage.committed = committed;
        rejected(Failure.CONFLICT, () -> service.confirm(changed));
        stage.committed = null;
        assertThat(service.confirm(commandFor(stage.offer)).confirmation().quote()).isEqualTo(stage.offer);
    }

    @Test
    void timeBeforeUploadOrBeforeIssuanceIsNotEvidenceOfAValidWindow() {
        rejected(Failure.STALE_SOURCE, () -> service(UPLOADED.minusNanos(1), "10").quote(RECORDING));
        stage.offer = service(NOW, "10").quote(RECORDING);
        rejected(Failure.STALE_SOURCE, () -> service(UPLOADED, "10").confirm(commandFor(stage.offer)));
    }

    @Test
    void unresolvedLookupNeverLooksLikeANewConfirmationOrRevealsPrivateDetails() {
        var service = service(NOW, "10");
        stage.offer = service.quote(RECORDING);
        var command = commandFor(stage.offer);
        stage.committed = service.confirm(command).confirmation();
        stage.unavailable = true;
        var failure = assertThrows(Rejected.class, () -> service.confirm(command));
        assertThat(failure.reason()).isEqualTo(Failure.UNAVAILABLE);
        assertThat(failure).hasNoCause().hasMessage("UNAVAILABLE");
        stage.unavailable = false;
        var decision = service.confirm(command);
        assertThat(decision.replay()).isTrue();
        var rendering = String.join(" ", stage.forConfirmation(command).orElseThrow().toString(),
                stage.source.toString(), stage.offer.toString(), command.toString(), decision.toString(), failure.toString());
        assertThat(rendering).doesNotContain(OWNER.toString(), RECORDING.toString(), REVISION.toString(),
                stage.offer.offerId().toString(), command.commandId().toString(), "304", "87360000");
    }

    @Test
    void springPricesTheAuthorizedSelectionWithTheExplicitlyBoundRate() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
                .withPropertyValues("billing.transcription.tokens-per-minute=12")
                .withBean(TranscriptionQuoteAuthority.class, () -> stage)
                .withBean(Clock.class, () -> Clock.fixed(NOW, ZoneOffset.UTC))
                .withUserConfiguration(BillingProperties.class, TranscriptionQuoteServiceImpl.class)
                .run(context -> {
                    var quote = context.getBean(TranscriptionQuoteService.class).quote(RECORDING);
                    assertThat(quote.tokensPerMinute()).isEqualTo(12);
                    assertThat(quote.amount()).isEqualTo(364);
                });
    }

    @Test
    void onlyTheStageObservationPublishesTheStoredOfferAmount() {
        new ApplicationContextRunner()
                .withBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new)
                .withBean(BillingProperties.class)
                .withBean(TranscriptionQuoteAuthority.class, () -> stage)
                .withBean(Clock.class, () -> Clock.fixed(NOW, ZoneOffset.UTC))
                .withUserConfiguration(TranscriptionQuoteServiceImpl.class, MicrometerTranscriptionMetrics.class)
                .run(context -> {
                    var registry = context.getBean(SimpleMeterRegistry.class);
                    var quotes = context.getBean(TranscriptionQuoteService.class);
                    var metrics = context.getBean(TranscriptionMetrics.class);
                    stage.offer = TranscriptionQuote.issue(stage.source, NOW, 12);
                    var stored = quotes.quote(RECORDING);
                    assertThat(registry.getMeters()).isEmpty();
                    metrics.offered(Occurrence.FIRST, stored);
                    metrics.offered(Occurrence.REPLAY, quotes.quote(RECORDING));
                    var observed = registry.get("quizmaker.transcription.billing.tokens").tag("fact", "offered").summary();
                    assertThat(observed.count()).isOne();
                    assertThat(observed.totalAmount()).isEqualTo(364);
                });
    }

    @Test
    void springWithoutARecordingAuthorityDoesNotEnableQuotes() {
        new ApplicationContextRunner()
                .withBean(BillingProperties.class)
                .withBean(Clock.class, () -> Clock.fixed(NOW, ZoneOffset.UTC))
                .withUserConfiguration(TranscriptionQuoteServiceImpl.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(TranscriptionQuoteService.class);
                    var service = context.getBean(TranscriptionQuoteService.class);
                    rejected(Failure.UNAVAILABLE, () -> service.quote(RECORDING));
                });
    }

    private TranscriptionQuoteService service(Instant now, String rate) {
        var billing = new BillingProperties();
        billing.getTranscription().setTokensPerMinute(rate);
        return new TranscriptionQuoteServiceImpl(billing, Clock.fixed(now, ZoneOffset.UTC), Optional.of(stage));
    }

    private static Confirm commandFor(TranscriptionQuote quote) {
        return new Confirm(quote.source().recordingId(), quote.offerId(), UUID.randomUUID());
    }

    private static <T> T restore(T value, Class<T> type) throws Exception {
        byte[] saved = TranscriptionQuoteJson.newMapper().writeValueAsBytes(value);
        return TranscriptionQuoteJson.restore(saved, type);
    }

    private static void rejected(Failure expected, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(Rejected.class,
                failure -> assertThat(failure.reason()).isEqualTo(expected));
    }

    /** Contract double for the authorized selection and stage evidence, with no ledger or persistence. */
    private static final class Stage implements TranscriptionQuoteAuthority {
        private UUID actor = OWNER;
        private boolean authorized = true;
        private boolean unavailable;
        private boolean lookedUp;
        private Source source = new Source(OWNER, RECORDING, REVISION, 1,
                new AudioDuration(87_360_000, 48_000), UPLOADED, EXPIRES);
        private TranscriptionQuote offer;
        private Confirmation committed;
        private int providerSeconds;
        private int providerTokens;

        @Override
        public Optional<State> forQuote(UUID recordingId) {
            return authorized ? Optional.of(new State(actor, source, offer, committed)) : Optional.empty();
        }

        @Override
        public Optional<State> forConfirmation(Confirm command) {
            lookedUp = true;
            if (unavailable) {
                throw new IllegalStateException("Unresolved receipt for " + command.commandId());
            }
            return forQuote(command.recordingId());
        }

        private void recordProviderUsage(int seconds, int tokens) {
            providerSeconds += seconds;
            providerTokens += tokens;
        }
    }
}
