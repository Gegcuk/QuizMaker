package uk.gegc.quizmaker.features.billing.application;

import uk.gegc.quizmaker.features.conversion.application.RecordingCaps.AudioDuration;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector.Verified;

import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Internal, immutable offer. Version 1 prices the selected source audio in whole billing tokens.
 * Restoring it checks the captured inputs and price without consulting today's configuration.
 */
public record TranscriptionQuote(int version, UUID offerId, Source source, Instant issuedAt,
                                 long tokensPerMinute, long amount) {
    public static final int VERSION = 1;

    public TranscriptionQuote {
        Objects.requireNonNull(offerId, "offerId");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(issuedAt, "issuedAt");
        if (version != VERSION || issuedAt.isBefore(source.uploadedAt()) || !issuedAt.isBefore(source.expiresAt())) {
            throw new IllegalArgumentException("Unsupported quote version or invalid offer time");
        }
        if (amount != price(source.duration(), tokensPerMinute)) {
            throw new IllegalArgumentException("Inconsistent transcription price");
        }
    }

    public static TranscriptionQuote issue(Source source, Instant issuedAt, long tokensPerMinute) {
        return new TranscriptionQuote(VERSION, UUID.randomUUID(), source, issuedAt,
                tokensPerMinute, price(source.duration(), tokensPerMinute));
    }

    private static long price(AudioDuration duration, long rate) {
        if (rate <= 0) {
            throw new IllegalArgumentException("Transcription requires a positive rate");
        }
        // The product can exceed long even when the final price fits. Both inputs are bounded integers.
        BigInteger numerator = BigInteger.valueOf(duration.ticks()).multiply(BigInteger.valueOf(rate));
        BigInteger denominator = BigInteger.valueOf(60L * duration.ticksPerSecond());
        return numerator.add(denominator.subtract(BigInteger.ONE)).divide(denominator).longValueExact();
    }

    @Override public String toString() { return "TranscriptionQuote[redacted]"; }

    /** Private metadata from the staged revision. No stream or temporary storage handle is retained. */
    public record Source(UUID ownerId, UUID recordingId, UUID sourceRevisionId, Integer audioStream,
                         AudioDuration duration, Instant uploadedAt, Instant expiresAt) {
        public Source {
            Objects.requireNonNull(ownerId, "ownerId");
            Objects.requireNonNull(recordingId, "recordingId");
            Objects.requireNonNull(sourceRevisionId, "sourceRevisionId");
            Objects.requireNonNull(duration, "duration");
            Objects.requireNonNull(uploadedAt, "uploadedAt");
            Objects.requireNonNull(expiresAt, "expiresAt");
            // Preserve v1 bounds on reconstruction too. A missing track must never default to stream zero.
            if (audioStream == null || audioStream < 0 || duration.ticks() > 7_200L * duration.ticksPerSecond()
                    || !Duration.between(uploadedAt, expiresAt).equals(Duration.ofHours(24))) {
                throw new IllegalArgumentException("Invalid selected recording or original upload window");
            }
        }

        public static Source inspected(UUID ownerId, UUID recordingId, UUID sourceRevisionId, Verified verified,
                                       Instant uploadedAt, Instant expiresAt) {
            Objects.requireNonNull(verified, "verified");
            return new Source(ownerId, recordingId, sourceRevisionId, verified.audioStream(), verified.duration(),
                    uploadedAt, expiresAt);
        }

        @Override public String toString() { return "TranscriptionSource[redacted]"; }
    }

    /** Only the stage owner's committed copy is replay evidence. This value does not authorize dispatch. */
    public record Confirmation(UUID commandId, TranscriptionQuote quote, Instant confirmedAt) {
        public Confirmation {
            Objects.requireNonNull(commandId, "commandId");
            Objects.requireNonNull(quote, "quote");
            Objects.requireNonNull(confirmedAt, "confirmedAt");
            if (confirmedAt.isBefore(quote.issuedAt()) || !confirmedAt.isBefore(quote.source().expiresAt())) {
                throw new IllegalArgumentException("Confirmation outside the offer window");
            }
        }

        @Override public String toString() { return "TranscriptionConfirmation[redacted]"; }
    }
}
