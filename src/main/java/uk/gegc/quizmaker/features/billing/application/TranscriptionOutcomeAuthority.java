package uk.gegc.quizmaker.features.billing.application;

import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote.Confirmation;

import java.util.Objects;
import java.util.UUID;

/**
 * Trusted local stage reader for billing recovery. Resolve the committed operation bound to this
 * reservation, including its scope and exact confirmation. Hold that decision through commit.
 * A provider response without publication is PENDING, an uncertain commit is UNKNOWN.
 * Only durable owner-readable publication supplies a transcript ID. A winning terminal fact
 * (including its version) is immutable even after later commands, cleanup or cancellation.
 * Missing or inaccessible evidence must fail the read. No remote calls under these locks.
 */
@FunctionalInterface
public interface TranscriptionOutcomeAuthority {
    Fact read(UUID reservationId);

    enum Outcome { PENDING, UNKNOWN, DELIVERED, CANCELLED, DEFINITIVE_FAILURE }

    record Fact(Confirmation confirmation, Outcome outcome, long version, UUID transcriptId) {
        public Fact {
            Objects.requireNonNull(confirmation);
            Objects.requireNonNull(outcome);
            if (version < 0 || (outcome == Outcome.DELIVERED) != (transcriptId != null)) {
                throw new IllegalArgumentException("Invalid transcription outcome");
            }
        }

        @Override public String toString() { return "TranscriptionFact[redacted]"; }
    }
}
