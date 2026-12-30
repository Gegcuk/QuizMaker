package uk.gegc.quizmaker.features.attempt.domain.repository;

import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout;

import java.util.Optional;
import java.util.UUID;

/** Immutable form metadata within the application service transaction. */
public interface StructuredFormRepository {
    /** The caller has written or locked the matching canonical fixed form in this transaction. */
    boolean createOrReplay(UUID ownerId, StructuredFormLayout layout);

    Optional<StructuredFormLayout> find(UUID ownerId, UUID formId);

    enum ReplayMode { FLAT, SECTIONED, STRATIFIED }

    ReplayMode replayMode(UUID ownerId, UUID attemptId, UUID formId);
}
