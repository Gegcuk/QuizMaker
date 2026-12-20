package uk.gegc.quizmaker.features.quiz.domain.repository;

import org.springframework.data.domain.Page;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication.*;
import java.time.Instant;
import java.util.*;

/** Transaction-scoped scalar source reads and publication persistence; no mutable entity cache. */
public interface QuizPublicationRepository {
    Optional<Actor> actor(String principal);
    /** Locks the active account and its current permissions using only the resolved account ID. */
    Optional<Actor> actorById(UUID userId);
    boolean lockOwnedQuiz(UUID quizId, UUID ownerId);
    Optional<Draft> draft(UUID quizId, boolean exclusive);
    List<Question> lockQuestions(UUID quizId);
    Optional<Current> current(UUID quizId);
    Optional<Receipt> receipt(UUID quizId, UUID actorId, UUID commandId);
    Optional<Revision> findContent(UUID quizId, String hash);
    Optional<Revision> revision(UUID quizId, UUID revisionId);
    /** Metadata for the exact acknowledged revision, after publication authority has been checked. */
    Optional<RevisionItems> revisionItems(UUID quizId, UUID revisionId);
    void insert(Revision revision, List<Image> images);
    void pointTo(UUID quizId, Current publication);
    void record(Command command, UUID actorId, String requestHash, Current publication, Instant recordedAt);
    Page<Revision> history(UUID quizId, int page, int size);
    List<Image> images(UUID revisionId);
    /** Exact publication bindings for question revisions already authorized by the consumer. */
    List<DisplayImage> displayImages(UUID revisionId, Set<UUID> questionRevisionIds);
}
