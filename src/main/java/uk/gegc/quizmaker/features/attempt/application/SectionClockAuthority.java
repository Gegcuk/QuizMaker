package uk.gegc.quizmaker.features.attempt.application;

import java.time.Instant;
import java.util.UUID;

/** Supplied by the section-clock owner. No clock is started or inferred by reading this port. */
public interface SectionClockAuthority {
    /** Revalidate the authoritative clock and outer deadline under the caller's attempt lock. */
    boolean permits(UUID attemptId, UUID sectionId, boolean continuing, Instant receivedAt);
}
