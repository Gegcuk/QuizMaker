package uk.gegc.quizmaker.features.assignment.domain.model;

import java.time.Instant;
import java.util.UUID;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.INVALID_INPUT;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;

public final class AssignmentStop {
    private AssignmentStop() { }

    public enum Operation { REVOKE, CANCEL_ONE, CANCEL_ALL }
    public enum Reason { INCORRECT_ASSIGNMENT, VERIFIED_TECHNICAL_FAILURE }

    /** The actor is resolved from the authenticated session, never from this command. */
    public record Command(UUID assignmentId, UUID commandId, long expectedVersion, Operation operation,
                          UUID attemptId, Reason reason, boolean confirmed) {
        public Command {
            require(assignmentId != null && commandId != null && expectedVersion > 0 && operation != null, INVALID_INPUT);
            require((operation == Operation.CANCEL_ONE) == (attemptId != null), INVALID_INPUT);
            require((operation != Operation.REVOKE) == (reason != null && confirmed), INVALID_INPUT);
            require(operation != Operation.REVOKE || (reason == null && !confirmed), INVALID_INPUT);
        }
        @Override public String toString() { return "AssignmentStopCommand[operation=" + operation + "]"; }
    }

    public record Outcome(long version, boolean complete, long cancelledCount, long skippedCount) { }

    public record Receipt(UUID id, String fingerprint, UUID publicationId, UUID resumesId,
                          UUID lastAttemptId, Outcome outcome) {
        @Override public String toString() { return "AssignmentStopReceipt[redacted]"; }
    }

    public record Reservation(UUID id, UUID actor, Command command, UUID publicationId, String fingerprint,
                              long resultVersion, Instant recordedAt, UUID resumesId) {
        @Override public String toString() { return "AssignmentStopReservation[redacted]"; }
    }

    public record BoundAttempt(UUID attemptId, UUID publicationId) {
        @Override public String toString() { return "AssignmentBoundAttempt[redacted]"; }
    }
}
