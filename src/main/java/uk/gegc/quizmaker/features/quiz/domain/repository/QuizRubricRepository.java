package uk.gegc.quizmaker.features.quiz.domain.repository;

import uk.gegc.quizmaker.features.quiz.application.QuizRubricAuthoring.Draft;
import uk.gegc.quizmaker.features.quiz.application.QuizRubricAuthoring.Published;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion;

import java.util.Optional;
import java.util.UUID;

/** Append-only authoring records. Callers authorize the source and serialize writes before use. */
public interface QuizRubricRepository {
    boolean containsSource(UUID quizId, UUID questionId, UUID quizRevisionId, UUID questionRevisionId);
    Optional<ContractVersion> boundResponse(UUID sourceQuestionRevisionId);
    Optional<Draft> current(UUID quizId, UUID questionId);
    Optional<Draft> saveReceipt(UUID quizId, UUID questionId, UUID commandId);
    Optional<Published> publicationReceipt(UUID quizId, UUID questionId, UUID commandId);
    Optional<Published> published(UUID quizId, UUID questionId, UUID rubricVersionId);
    boolean alreadyPublished(UUID quizId, UUID questionId, long draftVersion);
    void insertDraft(UUID quizId, UUID questionId, UUID commandId, UUID authorId, Draft draft);
    void insertPublication(UUID quizId, UUID questionId, UUID commandId, UUID authorId, Published publication);
}
