package uk.gegc.quizmaker.features.live.domain.repository;

import uk.gegc.quizmaker.features.live.domain.model.LiveSession;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface LiveSessionRepository {
    Optional<LiveSession> findCreated(UUID hostId, UUID commandId);

    LiveSession insertOrFindCreated(LiveSession candidate, UUID commandId);

    Optional<LiveSession> read(UUID quizId, UUID sessionId, UUID hostId);

    Optional<StartState> lockForStart(UUID quizId, UUID sessionId, UUID hostId);

    void start(LiveSession current, UUID commandId, Instant startedAt);

    record StartState(LiveSession session, UUID commandId) { }
}
