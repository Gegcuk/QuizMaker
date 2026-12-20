package uk.gegc.quizmaker.features.quiz.domain.repository;

import uk.gegc.quizmaker.features.quiz.application.CompletionActivityPublicationService.Publication;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface CompletionActivityPublicationRepository {
    Optional<Publication> read(UUID quizId, UUID publicationId);
    Optional<Publication> lockForAssignment(UUID publicationId, UUID revisionId);
    Optional<Publication> receipt(UUID quizId, UUID actorId, UUID commandId);
    long currentVersion(UUID quizId);
    void insert(Publication publication, UUID actorId, UUID commandId, Instant publishedAt);
}
