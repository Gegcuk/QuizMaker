package uk.gegc.quizmaker.features.quiz.domain.repository;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Scalar locking reads; no role names or cached entity relationships establish authority. */
public interface QuizPracticeSourceRepository {
    record Source(UUID ownerId, Boolean timerEnabled, UUID currentRevisionId, long publicationVersion) { }
    record RevisionSource(UUID quizId, UUID ownerId, String title) {
        @Override public String toString() { return "RevisionSource[redacted]"; }
    }
    record PublishedItem(UUID id, int position) { }
    boolean lockActiveUser(UUID userId);
    Set<String> lockPermissions(UUID userId);
    Optional<Source> lockQuiz(UUID quizId);
    Optional<Source> lockSource(UUID quizId);
    Optional<RevisionSource> lockPublishedRevision(UUID revisionId);
    Optional<RevisionSource> lockPublishedScenario(UUID revisionId);

    boolean hasPublishedStructure(UUID revisionId, UUID flatRevisionId);
    boolean hasPublishedFlatContent(UUID quizId, UUID revisionId);
    Optional<PublishedItem> nextPublishedFlatItem(UUID quizId, UUID revisionId, int afterPosition);
}
