package uk.gegc.quizmaker.features.live.domain.model;

import java.time.Instant;
import java.util.UUID;

/** Committed round metadata. The item is an identity from the bound flat publication. */
public record LiveRoundProgress(UUID sessionId, long version, Phase phase, Round round) {
    public enum Phase { LOBBY, READY, OPEN, CLOSED, FINISHED }

    public record Round(int number, UUID itemId, Instant openedAt, Instant deadline, Instant closedAt) {
        public boolean openedAtOrAfter(Instant admittedAt) {
            return !openedAt.isBefore(admittedAt);
        }
    }
}
