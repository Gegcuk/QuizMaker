package uk.gegc.quizmaker.features.assignment.domain.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentStop.*;
import uk.gegc.quizmaker.features.attempt.domain.model.trace.ExecutionTrace;

public interface AssignmentStopRepository {
    Receipt reserve(Reservation reservation);
    Optional<Receipt> lock(Command command, UUID actor);
    Optional<Receipt> lockBulk(UUID assignmentId);
    void revoke(UUID assignmentId, long version, Instant at);
    Optional<BoundAttempt> attempt(UUID assignmentId, UUID attemptId);
    Optional<BoundAttempt> nextAttempt(UUID assignmentId, UUID after);
    Optional<ExecutionTrace.Scope> traceScope(UUID attemptId);
    void recordAttempt(UUID stopId, UUID assignmentId, BoundAttempt attempt, long stateVersion, UUID auditId);
    void saveProgress(UUID stopId, UUID lastAttemptId, Outcome outcome);
}
