package uk.gegc.quizmaker.features.assignment.application;

import java.time.Instant;
import java.util.UUID;

public interface AssignmentDeadlineService {
    Result extend(Command command);

    /** A null attempt identifies an assignment-wide decision. All timestamps are UTC microseconds. */
    record Command(UUID assignmentId, UUID attemptId, UUID commandId, long expectedVersion,
                   Instant newLimit, boolean includeActiveAttempts, String reason) {
        @Override public String toString() { return "AssignmentDeadlineCommand[redacted]"; }
    }

    record Result(long version, Instant examClosesAt, Instant earliestReleaseAt, Instant attemptDeadline,
                  ActiveAttemptOutcomes activeAttemptOutcomes) { }

    record ActiveAttemptOutcomes(long extended, long unchanged, long pendingExpiry) { }
}
