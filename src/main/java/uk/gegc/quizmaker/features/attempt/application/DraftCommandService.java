package uk.gegc.quizmaker.features.attempt.application;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands.Type;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraft;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Key;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;

/** Online private drafts only. Every invocation, including replay, revalidates current authority.
 * <p>V2 composition requires actual READ_COMMITTED; standalone owners set it explicitly.
 * See {@link uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions}
 * for ownership, rejection and JPA caller obligations. Legacy contracts are separate.
 */
public interface DraftCommandService {
    enum Intent { SAVE_EDITABLE, MARK_PENDING_CONFIRMATION, CONFIRM_PROPOSAL }

    record Command(Type operation, UUID attemptId, UUID formItemId, long expectedStateVersion,
                   long expectedDraftVersion, Key key, QuestionType type, JsonNode response, Intent intent) {
        public Command(Type operation, UUID attemptId, UUID formItemId, long expectedStateVersion,
                       long expectedDraftVersion, Key key, QuestionType type, JsonNode response) {
            this(operation, attemptId, formItemId, expectedStateVersion, expectedDraftVersion, key, type, response, null);
        }
        @Override public String toString() { return "DraftCommand[redacted]"; }
    }
    record Result(UUID attemptId, UUID formItemId, long stateVersion, long draftVersion, AnswerDraft.Status status, boolean replayed) { }
    /**
     * Same semantic key after unknown commit; no automatic retry. Never accepts a response. Explicit edits advance the optimistic attempt version.
     * Joins an outer transaction when present; its result remains provisional until that transaction commits.
     */
    Result execute(Command command);

    record EditableItem(UUID formItemId, long draftVersion, AnswerDraft.Intent intent, JsonNode response) {
        @Override public String toString() { return "EditableItem[redacted]"; }
    }

    record EditableView(UUID attemptId, long stateVersion, boolean canEdit, boolean canSubmit, List<EditableItem> items) {
        public EditableView { items = List.copyOf(items); }
        @Override public String toString() { return "EditableView[redacted]"; }
    }

    EditableView readEditable(UUID attemptId);
}
