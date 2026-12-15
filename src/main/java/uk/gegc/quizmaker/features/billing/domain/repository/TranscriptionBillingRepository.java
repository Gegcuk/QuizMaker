package uk.gegc.quizmaker.features.billing.domain.repository;

import uk.gegc.quizmaker.features.billing.application.TranscriptionOutcomeAuthority.Fact;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote.Confirmation;
import uk.gegc.quizmaker.features.billing.domain.model.TokenTransactionType;

import java.util.Optional;
import java.util.UUID;

/** Current locking reads on the same connection as the stage command. Always lock the balance first. */
public interface TranscriptionBillingRepository {
    record Funds(long available, long reserved) {
        @Override public String toString() { return "Funds[redacted]"; }
    }

    record Hold(UUID id, Confirmation confirmation, Fact terminal) {
        public UUID owner() { return confirmation.quote().source().ownerId(); }
        public long amount() { return confirmation.quote().amount(); }
        @Override public String toString() { return "TranscriptionHold[redacted]"; }
    }

    Optional<Funds> lockFunds(UUID owner);
    Optional<Hold> lockCommand(UUID owner, UUID command);
    void create(Hold hold);
    void finish(UUID id, Fact terminal);
    void recordMovement(Hold hold, TokenTransactionType type, Funds after);
}
