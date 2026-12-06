package uk.gegc.quizmaker.features.live.application;

import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress;

import java.util.UUID;

/** Internal port for the due-round worker. The caller cannot supply the clock or bypass the deadline. */
public interface LiveRoundExpiry {
    LiveRoundProgress closeDue(UUID sessionId, UUID commandId, long expectedVersion);
}
