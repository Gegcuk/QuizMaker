package uk.gegc.quizmaker.features.live.application;

import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress;

import java.util.UUID;

/** Internal host operations. Each command revalidates the current host and quiz authority. */
public interface LiveRoundService {
    LiveRoundProgress read(UUID quizId, UUID sessionId);

    LiveRoundProgress openNext(Command command);

    LiveRoundProgress closeDue(Command command);

    LiveRoundProgress closeEarly(Command command);

    LiveRoundProgress forceClose(Command command, String reason);

    record Command(UUID quizId, UUID sessionId, UUID commandId, long expectedVersion) { }
}
