package uk.gegc.quizmaker.features.assignment.domain.repository;

import java.util.UUID;

/** Assignment-wide occupancy. Writers hold the assignment head and join canonical start. */
public interface AssignmentCapacityRepository {
    boolean hasSeat(UUID assignmentId, UUID participantId);

    void lock(UUID assignmentId);

    /** Read the materialized count under the capacity lock. */
    long occupied(UUID assignmentId);

    void admit(UUID assignmentId, UUID participantId, UUID overageAttemptId);

    boolean wasOverage(UUID assignmentId, UUID participantId, UUID attemptId);
}
