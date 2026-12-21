package uk.gegc.quizmaker.features.question.domain.repository;

import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.DifficultyLevel;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface QuestionBulkUpdateRepository {
    List<UUID> memberships(UUID questionId, boolean lock);
    List<UUID> activeQuizOwners(List<UUID> quizIds, boolean lock);
    Optional<Question> question(UUID questionId, boolean lock);
    boolean tagsExist(List<UUID> tagIds, boolean lock);
    int addMissingTags(UUID questionId, List<UUID> tagIds);
    void updateMetadata(UUID questionId, Difficulty difficulty, DifficultyLevel level);

    record Question(UUID confirmedOwner, Difficulty difficulty, DifficultyLevel difficultyLevel) { }
}
