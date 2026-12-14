package uk.gegc.quizmaker.features.billing.application;

import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote.Confirmation;

import java.util.Objects;
import java.util.UUID;

/** Internal price decisions only. No funds, provider call or generation are implied. */
public interface TranscriptionQuoteService {
    /** Return the existing live offer or propose a new one for the stage owner to store before display. */
    TranscriptionQuote quote(UUID recordingId);

    /** Check explicit consent against the exact stored offer. The stage owner serializes and commits it. */
    Decision confirm(Confirm command);

    /** Owner identity comes from the authority. The immutable offer binds the rest of the price inputs. */
    record Confirm(UUID recordingId, UUID offerId, UUID commandId) {
        public Confirm {
            Objects.requireNonNull(recordingId, "recordingId");
            Objects.requireNonNull(offerId, "offerId");
            Objects.requireNonNull(commandId, "commandId");
        }

        @Override public String toString() { return "ConfirmTranscriptionQuote[redacted]"; }
    }

    /** A replay returns the committed evidence without proposing a second reservation. */
    record Decision(Confirmation confirmation, boolean replay) {
        public Decision {
            Objects.requireNonNull(confirmation, "confirmation");
        }
    }

    enum Failure { DENIED, UNAVAILABLE, RATE_MISSING, PRICE_OVERFLOW, STALE_SOURCE, EXPIRED, CONFLICT }

    final class Rejected extends RuntimeException {
        private final Failure reason;

        public Rejected(Failure reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Failure reason() { return reason; }
    }
}
