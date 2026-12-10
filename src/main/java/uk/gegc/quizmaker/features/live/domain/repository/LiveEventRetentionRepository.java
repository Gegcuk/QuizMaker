package uk.gegc.quizmaker.features.live.domain.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.live.domain.model.LiveEventHoldReason;

public interface LiveEventRetentionRepository {
    LocalDateTime databaseTime();

    Optional<Cursor> lockCursor();
    List<Candidate> expiredPage(LocalDateTime cutoff, Position after, int limit);
    void saveCursor(Cursor cursor);
    Optional<LocalDateTime> oldestExpired(LocalDateTime cutoff);

    boolean lockSession(UUID sessionId, boolean skipLocked);
    boolean activeHold(UUID sessionId, LocalDateTime now);
    boolean lockAcknowledgedStream(Candidate candidate);
    boolean lockEvent(Candidate candidate);
    void deleteEvent(Candidate candidate);

    boolean lockOperatorGrant(UUID actorId);
    Optional<Hold> hold(UUID sessionId, UUID holdId);
    Optional<Audit> audit(UUID sessionId, UUID commandId);
    void insertHold(UUID sessionId, UUID holdId, LiveEventHoldReason reason, LocalDateTime now, LocalDateTime endsAt);
    void renewHold(UUID sessionId, UUID holdId, LocalDateTime endsAt);
    void releaseHold(UUID sessionId, UUID holdId, LocalDateTime now);
    void appendAudit(UUID sessionId, UUID commandId, Audit audit, LocalDateTime now);

    record Position(LocalDateTime queuedAt, UUID eventId) { }
    record Cursor(Position after, LocalDateTime through) { }
    record Candidate(Position position, UUID sessionId, long sequence) { }
    record Hold(LiveEventHoldReason reason, LocalDateTime endsAt, LocalDateTime releasedAt) { }
    enum Operation { PLACE, RENEW, RELEASE }
    record Audit(UUID holdId, UUID actorId, Operation operation, LiveEventHoldReason reason, LocalDateTime endsAt) { }
}
