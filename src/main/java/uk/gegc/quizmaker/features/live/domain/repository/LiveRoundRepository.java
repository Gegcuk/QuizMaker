package uk.gegc.quizmaker.features.live.domain.repository;

import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress;

import java.util.Optional;
import java.util.UUID;

/** Round writes and current-state reads compose under the Live session row lock. */
public interface LiveRoundRepository {
    Optional<Transition> latest(UUID sessionId);

    Optional<Transition> receipt(UUID sessionId, UUID commandId);

    void append(Transition transition);

    enum Operation { OPEN_NEXT, HOST_CLOSE_DUE, EXPIRE, FORCE_CLOSE }

    // One immutable fact serves as an acknowledgement, ordered event source and audit evidence.
    record Transition(UUID revisionId, int itemPosition, UUID commandId, Operation operation,
                      UUID actorId, String auditReason, LiveRoundProgress progress) { }
}
