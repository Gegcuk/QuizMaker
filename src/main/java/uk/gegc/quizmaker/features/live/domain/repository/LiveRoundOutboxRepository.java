package uk.gegc.quizmaker.features.live.domain.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface LiveRoundOutboxRepository {
    int FORMAT_VERSION = 1;

    void append(UUID sessionId, long roundVersion, UUID eventId);

    default Optional<Head> lockReadyHead() { return lockReadyHead(null); }
    Optional<Head> lockReadyHead(Head after);
    boolean available(UUID sessionId);

    Optional<EventRecord> event(Head head);

    TransportAcceptance acceptForTransport(UUID sessionId, long sequence, UUID eventId, int formatVersion);

    /** Committed events up to the captured round version, with age measured by the database. */
    List<ReplayEvent> replay(UUID sessionId, long afterSequence, long throughSequence, int limit);

    void claim(Head head, UUID token, int availableInSeconds);

    boolean lockClaim(Head head, UUID token);

    /** Acknowledges a locked claim and returns its queue age in microseconds as measured by the database. */
    long acknowledge(Head head);

    void retry(Head head, int delaySeconds);

    void deadLetter(Head head, DeadLetter reason);

    Backlog backlog();

    enum DeadLetter { MISSING_EVENT, UNSUPPORTED_FORMAT, PERMANENT_FAILURE, RETRIES_EXHAUSTED, UNKNOWN_OUTCOME }

    enum TransportAcceptance { FIRST, REPEATED, MISSING, UNCONFIRMED }

    record Head(UUID sessionId, long sequence, int attempts, LocalDateTime readyAt) { }

    record EventRecord(UUID eventId, int formatVersion) { }
    record ReplayEvent(UUID eventId, long sequence, int formatVersion, long ageMicros) { }

    record Backlog(int pendingStreams, long oldestAgeSeconds, boolean quarantinePresent) { }
}
