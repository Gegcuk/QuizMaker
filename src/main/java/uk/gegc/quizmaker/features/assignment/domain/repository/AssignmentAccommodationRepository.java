package uk.gegc.quizmaker.features.assignment.domain.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.ReasonCode;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.Terms;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.Version;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Scope;

/** Versions also serve as durable command receipts in the caller's transaction. */
public interface AssignmentAccommodationRepository {
    Optional<Version> current(UUID assignmentId, UUID grantId);
    Optional<Receipt> receipt(UUID assignmentId, UUID actorId, UUID commandId);
    boolean containsEquivalentGrant(UUID assignmentId, Scope scope, UUID exceptGrant, Terms terms);
    void append(Version version, UUID actorId, UUID commandId, String fingerprint, ReasonCode reason, Instant recordedAt);

    record Receipt(Version version, String fingerprint) {
        @Override public String toString() { return "AccommodationReceipt[redacted]"; }
    }
}
