package uk.gegc.quizmaker.features.attempt.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.repository.AccommodationInspectionRepository.Target;

/** Installation-owned support grants. Neither a role nor grant administration confers inspection access. */
public interface AccommodationInspectionAuthority {
    String PERMISSION = "ATTEMPT_ACCOMMODATION_READ";

    /**
     * Lock the current permission, organization membership, assignment visibility and exact participant/attempt
     * scope through audit commit. Return a denied decision for a known audit scope, empty for unknown scope.
     * Resolve installation and audit policy locally. The caller never supplies them.
     */
    Optional<Decision> lock(UUID actor, String permission, Target target);

    record Decision(UUID installation, UUID organization, boolean permitted, int auditVersion, Instant retainedUntil) {
        @Override public String toString() { return "AccommodationInspectionDecision[redacted]"; }
    }
}
