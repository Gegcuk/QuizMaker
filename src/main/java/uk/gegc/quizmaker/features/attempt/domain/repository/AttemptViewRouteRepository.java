package uk.gegc.quizmaker.features.attempt.domain.repository;

import java.util.UUID;

/** Bounded identity classification only; never authorizes access or reconstructs target evidence. */
public interface AttemptViewRouteRepository {
    enum Route { LEGACY, MIXED_AUTHORITY, SECTIONED, POLICY_DRIVEN }
    Route classify(UUID attemptId, UUID trustedUserId);
    boolean isPreparedSection(UUID attemptId, UUID trustedUserId);
}
