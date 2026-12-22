package uk.gegc.quizmaker.features.assignment.application;

import java.util.UUID;

public interface AssignmentAttemptAdjustmentService {
    Result adjust(Command command);

    record Command(UUID assignmentId, UUID learnerId, UUID commandId, long expectedVersion,
                   long amount, UUID restoredAttemptId, String incidentReference, String reason, boolean confirmed) {
        public boolean restoration() { return restoredAttemptId != null; }

        @Override public String toString() { return "AssignmentAttemptAdjustment[redacted]"; }
    }

    /** A committed allowance receipt. Start eligibility is determined separately at admission. */
    record Result(UUID adjustmentId, long remainingAttempts) {
        @Override public String toString() { return "AssignmentAttemptAdjustmentResult[redacted]"; }
    }
}
