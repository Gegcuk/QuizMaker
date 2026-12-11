package uk.gegc.quizmaker.features.result.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.result.domain.model.release.ManualRelease.Assignment;

/** Activation boundary for organizational manual release. Called inside the command's writable RC transaction. */
public interface ManualResultReleaseContext {
    /**
     * Return the installation ID only for an active actor with the dedicated manual-release permission
     * for the exact assignment and organization. Hold the authority protection through commit.
     * Ownership, grading, and general administration confer no grant. Sanitize adapter failures.
     */
    Optional<UUID> lockGrant(UUID actorId, Assignment assignment);

    /** Resolve the exact publication captured for this assignment version and its source audit cutoff. */
    Optional<CapturedRule> capturedRule(Assignment assignment);

    record CapturedRule(UUID configurationId, Instant auditRetainedUntil) {
        @Override public String toString() { return "ManualReleaseRuleReference[redacted]"; }
    }
}
