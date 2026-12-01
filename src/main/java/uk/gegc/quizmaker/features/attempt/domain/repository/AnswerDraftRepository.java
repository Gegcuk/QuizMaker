package uk.gegc.quizmaker.features.attempt.domain.repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraft;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraft.Reference;
import uk.gegc.quizmaker.features.question.domain.model.contract.QuestionContractBinding;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;

/** Internal transactional port. AnswerDraftStore owns validation, failure translation and transaction scope. */
public interface AnswerDraftRepository {
    boolean lockSubject(UUID trustedUserId, UUID attemptId);
    Scope scope(Reference reference);
    Optional<AnswerDraft> read(Reference reference);
    /** Current explicit responses only, while the caller holds the attempt lock. */
    List<AnswerDraft> explicitResponses(UUID attemptId);
    List<AnswerDraft> explicitSectionResponses(UUID attemptId, UUID formId, UUID sectionId);
    /** Immutable question and contract evidence for editable responses, keyed by form item under the attempt lock. */
    Map<UUID, Scope> editableSectionScopes(UUID attemptId, UUID formId, UUID sectionId);
    Map<UUID, Long> draftVersions(UUID attemptId);
    boolean accepted(Reference reference);
    void insert(AnswerDraft draft);
    boolean compareAndSet(long expectedVersion, AnswerDraft draft);

    record Scope(QuestionRevision question, QuestionContractBinding binding) {
        @Override public String toString() { return "AnswerDraft.Scope[redacted]"; }
    }
}
