package uk.gegc.quizmaker.features.live.application;

import java.util.UUID;

/** Accepts confirmed revisions from a trusted server-side source only. No HTTP entry point. */
public interface LiveStandingsEvidence {
    void recordRevision(UUID session, UUID response, long sourceVersion, Integer earnedPoints);
}
