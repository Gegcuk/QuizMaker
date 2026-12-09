package uk.gegc.quizmaker.features.question.application;

import uk.gegc.quizmaker.features.question.domain.model.Difficulty;

import java.util.List;
import java.util.UUID;

public interface QuestionBulkUpdateService {
    int MAX_QUESTIONS = 50;
    int MAX_TAGS = 50;

    List<Item> update(List<UUID> questionIds, Difficulty difficulty, List<UUID> addTagIds);

    enum Outcome {
        UPDATED, UNCHANGED, NOT_FOUND, TAGS_UNAVAILABLE, CONFLICT, UNAVAILABLE
    }

    record Item(UUID questionId, Outcome outcome) {
        @Override
        public String toString() {
            return "QuestionBulkUpdateItem[" + outcome + "]";
        }
    }
}
