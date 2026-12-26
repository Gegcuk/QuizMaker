package uk.gegc.quizmaker.features.assignment.domain.model;

import java.time.Instant;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Code;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Scope;

public final class AssignmentAccommodation {
    private AssignmentAccommodation() { }

    public enum Operation { GRANT, SUPERSEDE, REVOKE }

    public enum ReasonCode { APPROVED_ADJUSTMENT, ADMINISTRATIVE_CORRECTION, NO_LONGER_APPLICABLE }

    public enum State { GRANTED, REVOKED }

    public record Terms(Code code, Instant effectiveFrom, Instant expiresAt) {
        @Override public String toString() { return "AccommodationTerms[redacted]"; }
    }

    public record Version(UUID grantId, long version, UUID assignmentId, Scope scope,
                          int overlayVersion, Operation operation, Terms terms) {
        public State state() { return operation == Operation.REVOKE ? State.REVOKED : State.GRANTED; }

        @Override public String toString() { return "AccommodationVersion[redacted]"; }
    }
}
