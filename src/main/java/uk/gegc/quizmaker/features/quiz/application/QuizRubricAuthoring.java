package uk.gegc.quizmaker.features.quiz.application;

import uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion;
import uk.gegc.quizmaker.features.question.domain.model.contract.RubricContract;

import java.time.Instant;
import java.util.UUID;

public interface QuizRubricAuthoring {
    Draft save(UUID quizId, UUID questionId, Save command);
    Draft current(UUID quizId, UUID questionId);
    Published publish(UUID quizId, UUID questionId, Publish command);
    Published read(UUID quizId, UUID questionId, UUID rubricVersionId);

    record Save(UUID commandId, long expectedVersion, UUID sourceQuizRevisionId, UUID sourceQuestionRevisionId,
                ContractVersion scoringContract, RubricContract rubric) { }
    record Publish(UUID commandId, long draftVersion) { }
    record Draft(long version, UUID sourceQuizRevisionId, UUID sourceQuestionRevisionId,
                 ContractVersion scoringContract, RubricContract rubric, String rubricHash, Instant createdAt) { }
    record Published(UUID rubricVersionId, UUID questionRevisionId, Draft draft, Instant publishedAt) { }
}
