package uk.gegc.quizmaker.features.live.domain.model;

import java.time.Instant;

/** The membership's durable lower bound for participation in a round. */
public record LiveRoundEligibility(Instant admittedAt, Long admittedRoundVersion) {
    public boolean includesOpening(long openingVersion, Instant openedAt) {
        if (admittedRoundVersion == null) {
            // Memberships written before version capture retain their timestamp interpretation.
            return !openedAt.isBefore(admittedAt);
        }
        return openingVersion > admittedRoundVersion;
    }
}
