package uk.gegc.quizmaker.features.billing.application;

import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote.Confirmation;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteService.Confirm;

import java.util.UUID;

/** Internal recording workflow only. Never accept a client-supplied price, owner or billing outcome. */
public interface TranscriptionBillingService {
    /**
     * Join the stage command's transaction. Store a fresh receipt with its stage transition in that
     * same transaction. A replay recovers the original consent and must never enqueue another call.
     * Quote rejections retain their original TranscriptionQuoteService reason.
     */
    Receipt reserve(Confirm command);

    /** System operation. A wake-up supplies only a billing reference, never the result to apply. */
    Resolution reconcile(UUID reservationId);

    record Receipt(UUID reservationId, Confirmation confirmation, boolean replay) {
        @Override public String toString() { return "TranscriptionReceipt[redacted]"; }
    }

    enum State { PENDING, UNKNOWN, SETTLED, RELEASED }

    /** Only a newly committed SETTLED result may feed the settled token counter. */
    record Resolution(State state, long committedTokens, boolean replay) {
        @Override public String toString() { return "TranscriptionResolution[state=" + state + "]"; }
    }

    enum Failure { INSUFFICIENT_FUNDS, CONFLICT, INVALID_EVIDENCE, UNAVAILABLE }

    final class Rejected extends RuntimeException {
        private final Failure reason;

        public Rejected(Failure reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Failure reason() { return reason; }
    }
}
