package uk.gegc.quizmaker.features.billing.application;

import org.springframework.lang.Nullable;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote.Confirmation;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote.Source;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteService.Confirm;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The recording owner service resolves the current authenticated principal, TRANSCRIPTION_CREATE,
 * scope and ownership for every operation. Deny with empty, including on replay. Never accept
 * caller-supplied snapshots. Protect the facts through the caller's commit.
 */
public interface TranscriptionQuoteAuthority {
    /** Supply the inspected selection and any existing offer. Only an eligible selection may get a new offer. */
    Optional<State> forQuote(UUID recordingId);

    /**
     * Serialize confirmations for the same owner and command ID across offers before the
     * balance check. Protect the requested offer against competing commands as well.
     * After waiting, read the current committed receipt even under an older transaction
     * snapshot. A rolled-back attempt leaves the command available for a valid confirmation.
     * Include the original receipt even when its command ID was reused with another offer.
     * Replays can use retained metadata after original-file cleanup. Never report an uncertain
     * commit as a missing receipt. Unavailable or unresolved evidence must stop processing.
     */
    Optional<State> forConfirmation(Confirm command);

    record State(UUID actorId, Source source, @Nullable TranscriptionQuote offer, @Nullable Confirmation committed) {
        public State {
            Objects.requireNonNull(actorId, "actorId");
            Objects.requireNonNull(source, "source");
        }

        @Override public String toString() { return "TranscriptionQuoteState[redacted]"; }
    }
}
