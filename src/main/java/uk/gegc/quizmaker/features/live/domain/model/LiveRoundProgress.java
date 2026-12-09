package uk.gegc.quizmaker.features.live.domain.model;

import java.time.Instant;
import java.util.UUID;

/** Committed round metadata. The item is an identity from the bound flat publication. */
public record LiveRoundProgress(UUID sessionId, long version, Phase phase, Round round) {
    public enum Phase { LOBBY, READY, OPEN, CLOSED, FINISHED }

    public boolean includes(LiveRoundEligibility eligibility) {
        // In the v1 journal, a close immediately follows its opening.
        return round != null && eligibility.includesOpening(phase == Phase.OPEN ? version : version - 1, round.openedAt());
    }

    public record Round(int number, UUID itemId, Instant openedAt, Instant deadline, Instant closedAt) { }
}
