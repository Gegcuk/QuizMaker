package uk.gegc.quizmaker.features.quiz.application;

import java.util.Optional;
import java.util.UUID;

/** Current quiz-owner authority and immutable published content for the internal Live service. */
public interface QuizLiveSourceService {
    Optional<UUID> lockHost(UUID quizId);

    boolean hasPublishedFlatContent(UUID quizId, UUID revisionId);
}
