package uk.gegc.quizmaker.features.question.application;

import java.util.List;
import java.util.UUID;

public interface QuestionBulkDeleteService {
    int MAX_QUESTIONS = 50;

    int delete(List<UUID> questionIds);
}
