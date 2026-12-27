package uk.gegc.quizmaker.features.assignment.domain.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.ReasonCode;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.Terms;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.Version;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Scope;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Applied;

/** Versions also serve as durable command receipts in the caller's transaction. */
public interface AssignmentAccommodationRepository {
    Optional<Version> current(UUID assignmentId, UUID grantId);
    /** Latest versions in unsigned grant ID order, strictly after the cursor. Verify the complete chains. */
    List<Version> forManagement(UUID assignmentId, UUID publicationId, UUID learnerId, UUID grantId,
                                UUID after, int limit);
    /** Start retains the assignment and learner admission locks across use. Preview is advisory. */
    List<StartGrant> forStart(UUID assignmentId, Scope scope);
    void capture(UUID assignmentId, UUID attemptId, Applied applied);
    Optional<Receipt> receipt(UUID assignmentId, UUID actorId, UUID commandId);
    boolean containsEquivalentGrant(UUID assignmentId, Scope scope, UUID exceptGrant, Terms terms);
    void append(Version version, UUID actorId, UUID commandId, String fingerprint, ReasonCode reason, Instant recordedAt);

    record StartGrant(Version version, Instant previousIncreaseEndedAt) {
        @Override public String toString() { return "StartGrant[redacted]"; }
    }

    record Receipt(Version version, String fingerprint) {
        @Override public String toString() { return "AccommodationReceipt[redacted]"; }
    }
}
