package uk.gegc.quizmaker.features.attempt.domain.model.resolution;

import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.TimingPolicy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Internal v1 contract for the timing effect of accommodation grants. */
public final class AccommodationOverlay {
    public static final int VERSION = 1;

    private AccommodationOverlay() { }

    public enum Code {
        EXTRA_TIME_25(25), EXTRA_TIME_50(50), EXTRA_TIME_100(100);

        private final int percentage;

        Code(int percentage) {
            this.percentage = percentage;
        }

        public int percentage() {
            return percentage;
        }
    }

    /** A null organization represents a trusted personal assignment scope. */
    public record Scope(UUID organizationId, UUID assignmentVersionId, UUID quizRevisionId, UUID participantId) {
        @Override public String toString() { return "AccommodationScope[redacted]"; }
    }

    /** Current, authorized grant facts supplied by the server, with an exclusive expiry if present. */
    public record Grant(int overlayVersion, UUID grantId, long grantVersion, Scope scope, Code code,
                        Instant effectiveFrom, Instant expiresAt) {
        @Override public String toString() { return "AccommodationGrant[redacted]"; }
    }

    /**
     * Server-resolved inputs. The caller supplies the authoritative scope, grant facts and time.
     * This contract does not authorize a grant, preview or start.
     */
    public record Request(int version, Scope scope, PolicyResolution basePolicy, Instant proposedStartAt,
                          Instant assignmentClosesAt, List<Grant> grants) {
        public Request {
            if (grants == null || grants.stream().anyMatch(java.util.Objects::isNull)) {
                throw new AccommodationOverlayException(AccommodationOverlayException.Reason.INVALID_INPUT);
            }
            grants = List.copyOf(grants);
        }

        @Override public String toString() { return "AccommodationRequest[redacted]"; }
    }

    public record GrantReference(UUID grantId, long grantVersion) {
        @Override public String toString() { return "AccommodationGrantReference[redacted]"; }
    }

    public record Applied(int version, Code code, List<GrantReference> grants, String hash,
                          Instant effectiveDeadline, Duration availableTime, boolean reducedTimeWarning) {
        public Applied {
            grants = List.copyOf(grants);
        }

        @Override public String toString() { return "AppliedAccommodation[redacted]"; }
    }

    /** The timing policy retains the nominal duration and absolute cap as separate values. */
    public record Result(TimingPolicy timing, Optional<Applied> applied) {
        @Override public String toString() { return "AccommodationResult[redacted]"; }
    }
}
