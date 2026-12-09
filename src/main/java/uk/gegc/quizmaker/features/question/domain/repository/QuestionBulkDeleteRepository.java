package uk.gegc.quizmaker.features.question.domain.repository;

import java.util.List;
import java.util.UUID;

public interface QuestionBulkDeleteRepository {
    List<UUID> ownedQuestions(List<UUID> questionIds, UUID ownerId, boolean lock);

    List<Membership> memberships(List<UUID> questionIds);

    List<Quiz> lockQuizzes(List<UUID> quizIds);

    boolean hasQuizHistory(List<UUID> quizIds);

    boolean hasQuestionHistory(List<UUID> questionIds);

    int markDeleted(List<UUID> questionIds);

    record Membership(UUID quizId, UUID questionId) { }

    record Quiz(UUID ownerId, boolean editableDraft) { }
}
