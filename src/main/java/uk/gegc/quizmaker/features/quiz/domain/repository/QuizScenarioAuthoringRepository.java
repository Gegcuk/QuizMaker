package uk.gegc.quizmaker.features.quiz.domain.repository;

import java.util.Optional;
import java.util.UUID;

/** Author-command identity, separate from the immutable scenario graph's revision identity. */
public interface QuizScenarioAuthoringRepository {
    record Receipt(UUID revisionId, byte[] requestHash) {}

    Optional<Receipt> receipt(UUID quizId, UUID actorId, UUID commandId);

    boolean published(UUID quizId, UUID revisionId);

    void record(UUID quizId, UUID actorId, UUID commandId, Receipt receipt);
}
