package uk.gegc.quizmaker.features.live.domain.repository;

import java.util.Optional;
import java.util.UUID;

public interface LiveRoundOutboxRepository {
    int FORMAT_VERSION = 1;

    void append(UUID sessionId, long roundVersion, UUID eventId);

    Optional<Head> lockReadyHead();

    Optional<EventRecord> event(Head head);

    void claim(Head head, UUID token, int availableInSeconds);

    boolean lockClaim(Head head, UUID token);

    /** Acknowledges a locked claim and returns its queue age in microseconds as measured by the database. */
    long acknowledge(Head head);

    void retry(Head head, int delaySeconds);

    void deadLetter(Head head, DeadLetter reason);

    Backlog backlog();

    enum DeadLetter { MISSING_EVENT, UNSUPPORTED_FORMAT, PERMANENT_FAILURE, RETRIES_EXHAUSTED, UNKNOWN_OUTCOME }

    record Head(UUID sessionId, long sequence, int attempts) { }

    record EventRecord(UUID eventId, int formatVersion) { }

    record Backlog(int pendingStreams, long oldestAgeSeconds, boolean quarantinePresent) { }
}
