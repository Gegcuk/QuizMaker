package uk.gegc.quizmaker.features.billing.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote.Confirmation;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote.Source;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps.AudioDuration;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TranscriptionQuoteTest {
    private static final Instant UPLOAD = Instant.parse("2026-12-14T14:00:00Z");
    private static final Instant EXPIRES = UPLOAD.plus(1, ChronoUnit.DAYS);
    private static final Instant OFFERED = UPLOAD.plusSeconds(900);
    private static final ObjectMapper JSON = new ObjectMapper().registerModule(new JavaTimeModule());

    @ParameterizedTest(name = "{0} ticks at {1} Hz cost {2} tokens")
    @CsvSource({
            "1, 1, 1", "30, 1, 5", "60, 1, 10", "60001, 1000, 11", "61, 1, 11",
            "1800, 1, 300", "1820, 1, 304", "7200, 1, 1200",
            "1, 44100, 1", "2645999, 44100, 10", "2646000, 44100, 10", "2646001, 44100, 11",
            "87360000, 48000, 304", "345600000, 48000, 1200",
            "128849018821, 2147483647, 11"
    })
    void roundsUpOnlyOnceFromTheOriginalTimeBase(long ticks, int frequency, long expected) {
        var source = source(new AudioDuration(ticks, frequency));
        var quote = TranscriptionQuote.issue(source, OFFERED, 10);
        assertThat(quote.amount()).isEqualTo(expected);
        assertThat(quote.tokensPerMinute()).isEqualTo(10);
        assertThat(quote.source()).isEqualTo(source);
        assertThat(quote.version()).isEqualTo(1);
    }

    @Test
    void allowsLargeIntermediateProductsAndRejectsOnlyAnUnrepresentableTotal() {
        assertThat(TranscriptionQuote.issue(source(new AudioDuration(2_880_000, 48_000)),
                OFFERED, Long.MAX_VALUE).amount()).isEqualTo(Long.MAX_VALUE);
        assertThatThrownBy(() -> TranscriptionQuote.issue(source(new AudioDuration(2_880_001, 48_000)),
                OFFERED, Long.MAX_VALUE)).isInstanceOf(ArithmeticException.class);
    }

    @Test
    void rejectsMissingOrOutOfBoundsMeasurementAndInvalidRate() {
        assertThatThrownBy(() -> source(null)).isInstanceOf(NullPointerException.class);
        assertThatIllegalArgumentException().isThrownBy(() -> new AudioDuration(0, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> new AudioDuration(1, -1));
        assertThatIllegalArgumentException().isThrownBy(() -> source(new AudioDuration(345_600_001, 48_000)));
        var source = source(new AudioDuration(1, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> TranscriptionQuote.issue(source, OFFERED, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> TranscriptionQuote.issue(source, OFFERED, -1));
    }

    @Test
    void rejectsImpossibleIssueAndConfirmationTimes() {
        var source = source(new AudioDuration(1, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> TranscriptionQuote.issue(source, UPLOAD.minusNanos(1), 10));
        assertThatIllegalArgumentException().isThrownBy(() -> TranscriptionQuote.issue(source, EXPIRES, 10));
        var quote = TranscriptionQuote.issue(source, OFFERED, 10);
        assertThatIllegalArgumentException().isThrownBy(() -> new Confirmation(UUID.randomUUID(), quote, OFFERED.minusNanos(1)));
        assertThatIllegalArgumentException().isThrownBy(() -> new Confirmation(UUID.randomUUID(), quote, EXPIRES));
    }

    @ParameterizedTest
    @ValueSource(strings = {"version", "amount", "tokensPerMinute", "audioStream", "duration", "expiresAt"})
    void rejectsInvalidHistoricalEvidenceEvenWhenTheOriginalFileIsGone(String invalid) {
        var quote = TranscriptionQuote.issue(source(new AudioDuration(87_360_000, 48_000)), OFFERED, 10);
        ObjectNode root = JSON.valueToTree(new Confirmation(UUID.randomUUID(), quote, OFFERED));
        ObjectNode offer = (ObjectNode) root.get("quote");
        ObjectNode source = (ObjectNode) offer.get("source");
        switch (invalid) {
            case "version" -> offer.put("version", 2);
            case "amount" -> offer.put("amount", 303);
            case "tokensPerMinute" -> offer.remove("tokensPerMinute");
            case "audioStream" -> source.remove("audioStream");
            case "duration" -> ((ObjectNode) source.get("duration")).put("ticks", 345_600_001);
            case "expiresAt" -> source.put("expiresAt", EXPIRES.plusSeconds(900).toString());
            default -> throw new AssertionError(invalid);
        }
        assertThatThrownBy(() -> JSON.treeToValue(root, Confirmation.class))
                .isInstanceOf(JsonProcessingException.class);
    }

    private Source source(AudioDuration duration) {
        return new Source(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 0, duration, UPLOAD, EXPIRES);
    }
}
