package uk.gegc.quizmaker.features.quiz.application;

import java.util.Optional;
import java.util.UUID;

/** Current quiz-owner authority and immutable published content for the internal Live service. */
public interface QuizLiveSourceService {
    Optional<UUID> lockHost(UUID quizId);

    boolean hasPublishedFlatContent(UUID quizId, UUID revisionId);

    /** Metadata from the exact publication already bound to an authorized Live session. */
    Optional<Item> nextItem(UUID quizId, UUID revisionId, int afterPosition);

    record Item(UUID id, int position) { }
}
