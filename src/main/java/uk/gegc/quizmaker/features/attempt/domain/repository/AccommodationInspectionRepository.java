package uk.gegc.quizmaker.features.attempt.domain.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Grant;

public interface AccommodationInspectionRepository {
    /** Non-locking probe for authority resolution only. Revalidate against locked attempt evidence. */
    Optional<Target> target(UUID attempt);
    List<Capture> captured(UUID attempt);

    record Target(UUID attempt, UUID assignment, UUID publication, UUID organization, UUID revision, UUID learner) {
        @Override public String toString() { return "InspectionTarget[redacted]"; }
    }

    record Capture(UUID assignment, Grant grant, String hash) {
        @Override public String toString() { return "CapturedGrant[redacted]"; }
    }
}
