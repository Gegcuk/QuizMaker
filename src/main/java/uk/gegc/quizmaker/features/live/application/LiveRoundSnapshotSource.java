package uk.gegc.quizmaker.features.live.application;

import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress.Phase;

import java.time.Instant;
import java.util.UUID;

/** Participant-safe state for a future resume consumer. No transport cursor is issued here. */
public interface LiveRoundSnapshotSource {
    /** Opens a separate read-committed operation. Call before starting a transaction or after it completes. */
    Snapshot read(UUID sessionId, String credential);

    /** Round details are present only for participants admitted by its opening. */
    record Snapshot(int formatVersion, long roundVersion, Phase phase, VisibleRound round) { }

    /** An item reference is available only for the open round. Answered refers only to the caller. */
    record VisibleRound(int number, UUID openItemId, Instant openedAt, Instant deadline, Instant closedAt,
                        boolean answered) { }
}
