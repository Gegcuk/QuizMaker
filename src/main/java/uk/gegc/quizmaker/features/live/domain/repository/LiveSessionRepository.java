package uk.gegc.quizmaker.features.live.domain.repository;

import uk.gegc.quizmaker.features.live.domain.model.LiveSession;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface LiveSessionRepository {
    Instant currentTime();

    Optional<LiveSession> findCreated(UUID hostId, UUID commandId);

    LiveSession insertOrFindCreated(LiveSession candidate, UUID commandId);

    Optional<LiveSession> read(UUID quizId, UUID sessionId, UUID hostId);

    Optional<LiveSession> lockForHostSnapshot(UUID quizId, UUID sessionId, UUID hostId);

    Optional<StartState> lockForStart(UUID quizId, UUID sessionId, UUID hostId);

    Optional<LiveSession> lockForRoundExpiry(UUID sessionId);

    Optional<LiveSession> tryLockForRoundRecovery(UUID sessionId);

    LiveSession start(LiveSession current, UUID commandId);

    record StartState(LiveSession session, UUID commandId) { }
}
