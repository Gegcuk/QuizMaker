package uk.gegc.quizmaker.features.billing.application.impl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import uk.gegc.quizmaker.features.ai.application.PromptTemplateService;
import uk.gegc.quizmaker.features.billing.application.BillingProperties;
import uk.gegc.quizmaker.features.billing.application.EstimationService;
import uk.gegc.quizmaker.features.billing.application.GenerationTariffService;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote.Source;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteAuthority;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteAuthority.State;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteJson;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteService.Failure;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteService.Rejected;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector.Verified;
import uk.gegc.quizmaker.features.conversion.config.RecordingLimitsProperties;
import uk.gegc.quizmaker.features.document.domain.repository.DocumentChunkRepository;
import uk.gegc.quizmaker.features.document.domain.repository.DocumentRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RecordingEstimationTest {
    private static final Instant UPLOADED = Instant.parse("2026-12-14T14:00:00Z");
    private static final Instant OFFERED = UPLOADED.plusSeconds(900);
    private static final Instant EXPIRES = Instant.parse("2026-12-15T14:00:00Z");
    private final UUID owner = UUID.randomUUID();
    private final UUID recording = UUID.randomUUID();
    private final UUID revision = UUID.randomUUID();
    private final RecordingCaps caps = new RecordingCaps(new RecordingLimitsProperties(null, null, null));
    private final TranscriptionQuoteAuthority authority = mock(TranscriptionQuoteAuthority.class);
    private final GenerationTariffService generation = mock(GenerationTariffService.class);
    private final DocumentRepository documents = mock(DocumentRepository.class);
    private final DocumentChunkRepository chunks = mock(DocumentChunkRepository.class);
    private final PromptTemplateService prompts = mock(PromptTemplateService.class);

    @AfterEach
    void estimationNeverConfirmsOrStartsGenerationPricing() {
        verify(authority, never()).forConfirmation(any());
        verifyNoInteractions(generation, documents, chunks, prompts);
    }

    @ParameterizedTest
    @CsvSource({
            "MP3, audio/mpeg, 0,  28800000, 79380000, 44100, 300",
            "MP4, video/mp4,  1, 180000000, 86400000, 48000, 300",
            "MP3, audio/mpeg, 0,  29120000, 80262000, 44100, 304",
            "MP4, video/mp4,  1, 182000000, 87360000, 48000, 304",
            "MP4, video/mp4,  2,   6000000,  2880048, 48000,  11"
    })
    void audioAndVideoUseTheExactSelectedDurationAndRestoreTheSameOffer(
            Format format, String mime, int stream, long bytes, long ticks, int frequency, long expected) throws Exception {
        var verified = new Verified(format, mime, stream, bytes, caps.checkDuration(ticks, frequency));
        var source = Source.inspected(owner, recording, revision, verified, UPLOADED, EXPIRES);
        when(authority.forQuote(recording)).thenReturn(Optional.of(new State(owner, source, null, null)));

        var offer = estimates(OFFERED, "10").estimateTranscription(recording);
        assertThat(offer.amount()).isEqualTo(expected);
        assertThat(offer.source()).isEqualTo(source);
        assertThat(offer.source().audioStream()).isEqualTo(stream);
        assertThat(offer.source().duration()).isEqualTo(verified.duration());
        assertThat(offer.source().expiresAt()).isEqualTo(EXPIRES);

        // Only the stage retains offers. Reconstruct both services after a tariff change.
        byte[] saved = TranscriptionQuoteJson.newMapper().writeValueAsBytes(offer);
        var restored = TranscriptionQuoteJson.restore(saved, TranscriptionQuote.class);
        when(authority.forQuote(recording)).thenReturn(Optional.of(new State(owner, source, restored, null)));
        var changed = estimates(EXPIRES.minusNanos(1), "27");
        assertThat(changed.estimateTranscription(recording)).isEqualTo(offer);
        rejected(estimates(EXPIRES, "27"), Failure.EXPIRED);
        rejected(estimates(EXPIRES.plusNanos(1), "27"), Failure.EXPIRED);
    }

    @Test
    void previouslyConfirmedPriceIsReadFromStageEvidenceEvenWithNoCurrentRate() throws Exception {
        var source = selected(1);
        var offer = TranscriptionQuote.issue(source, OFFERED, 10);
        var receipt = new TranscriptionQuote.Confirmation(UUID.randomUUID(), offer, OFFERED.plusSeconds(1));
        var saved = TranscriptionQuoteJson.newMapper().writeValueAsBytes(receipt);
        var restored = TranscriptionQuoteJson.restore(saved, TranscriptionQuote.Confirmation.class);
        var state = new State(owner, restored.quote().source(), restored.quote(), restored);
        when(authority.forQuote(recording)).thenReturn(Optional.of(state));

        assertThat(estimates(OFFERED.plusSeconds(60), null).estimateTranscription(recording)).isEqualTo(offer);
        verify(authority).forQuote(recording);
    }

    @Test
    void aMissingSelectionOrRevokedAccessCannotReuseAPrice() {
        var estimation = estimates(OFFERED, "10");
        var source = selected(1);
        when(authority.forQuote(recording)).thenReturn(Optional.empty());
        rejected(estimation, Failure.DENIED);
        when(authority.forQuote(recording)).thenReturn(Optional.of(new State(owner, source, null, null)));
        var offer = estimation.estimateTranscription(recording);
        assertThat(offer.amount()).isEqualTo(304);
        when(authority.forQuote(recording)).thenReturn(Optional.of(new State(UUID.randomUUID(), source, offer, null)));
        rejected(estimation, Failure.DENIED);
        when(authority.forQuote(recording)).thenReturn(Optional.empty());
        rejected(estimation, Failure.DENIED);
        when(authority.forQuote(recording)).thenReturn(Optional.of(new State(owner, selected(2), offer, null)));
        rejected(estimation, Failure.STALE_SOURCE);
    }

    @Test
    void missingTariffAndUnavailableAuthorityNeverFallBackToGenerationOrDiscloseDetails() {
        var source = selected(1);
        when(authority.forQuote(recording)).thenReturn(Optional.of(new State(owner, source, null, null)));
        rejected(estimates(OFFERED, null), Failure.RATE_MISSING);
        when(authority.forQuote(recording)).thenThrow(new IllegalStateException("unavailable " + recording));
        rejected(estimates(OFFERED, "10"), Failure.UNAVAILABLE);
    }

    private Source selected(int stream) {
        return new Source(owner, recording, revision, stream, new RecordingCaps.AudioDuration(87_360_000, 48_000),
                UPLOADED, EXPIRES);
    }

    private EstimationService estimates(Instant now, String rate) {
        var properties = new BillingProperties();
        properties.getTranscription().setTokensPerMinute(rate);
        var quotes = new TranscriptionQuoteServiceImpl(properties, Clock.fixed(now, ZoneOffset.UTC), Optional.of(authority));
        return new EstimationServiceImpl(properties, documents, chunks, prompts, generation, quotes);
    }

    private void rejected(EstimationService estimation, Failure reason) {
        assertThatThrownBy(() -> estimation.estimateTranscription(recording))
                .isInstanceOfSatisfying(Rejected.class, failure -> assertThat(failure.reason()).isEqualTo(reason))
                .hasMessage(reason.name()).hasNoCause();
    }
}
