package uk.gegc.quizmaker.features.attempt.application;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ItemFeedback;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;

/** Immediate-lock, online, authenticated fixed-form answers with optional item feedback. Terminal grading is separate.
 * <p>V2 composition requires actual READ_COMMITTED; standalone owners set it explicitly.
 * See {@link uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions}
 * for ownership, rejection and JPA caller obligations. Legacy contracts are separate.
 */
public interface ResponseAcceptanceService {
    Result accept(Command command);
    /** Internal scenario command. Public controllers call the fixed-form operation. */
    interface Scenario { Result acceptBranch(Command command); }
    record Command(UUID attemptId, UUID formItemId, long expectedStateVersion, CommandReceipt.Key key,
                   QuestionType type, JsonNode response) {
        @Override public String toString() { return "ResponseAcceptanceCommand[redacted]"; }
    }
    record Result(UUID attemptId, UUID acceptedResponseId, long stateVersion, boolean replayed, ItemFeedback feedback) {
        public Result(UUID attemptId, UUID acceptedResponseId, long stateVersion, boolean replayed) {
            this(attemptId, acceptedResponseId, stateVersion, replayed, null);
        }
        @Override public String toString() { return "ResponseAcceptanceResult"; }
    }
}
