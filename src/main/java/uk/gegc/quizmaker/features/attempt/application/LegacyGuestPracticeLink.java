package uk.gegc.quizmaker.features.attempt.application;

import java.time.Instant;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.EntryMode;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Resource;

/** #623 passes a server-resolved legacy link after validating its existing access material. */
public interface LegacyGuestPracticeLink {
    Evidence lock(UUID trustedLinkId, Resource authorizedPractice);

    record Evidence(UUID linkId, Resource practice, EntryMode mode, Instant legacyExpiresAt) {
        @Override public String toString() { return "LegacyGuestPracticeEvidence[redacted]"; }
    }
}
