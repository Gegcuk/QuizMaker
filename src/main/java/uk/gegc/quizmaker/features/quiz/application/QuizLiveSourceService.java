package uk.gegc.quizmaker.features.quiz.application;

import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository.BoundQuestion;

/** Current quiz-owner authority and immutable published content for the internal Live service. */
public interface QuizLiveSourceService {
    Optional<UUID> lockHost(UUID quizId);

    boolean hasPublishedFlatContent(UUID quizId, UUID revisionId);

    void prepareResponseContracts(UUID quizId, UUID revisionId);

    Optional<BoundQuestion> responseQuestion(UUID revisionId, UUID itemId);

    /** Metadata from the exact publication already bound to an authorized Live session. */
    Optional<Item> nextItem(UUID quizId, UUID revisionId, int afterPosition);

    record Item(UUID id, int position) { }
}
