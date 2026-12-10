package uk.gegc.quizmaker.features.live.domain.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface LiveScoringWorkRepository {
    void enqueue(UUID responseId);

    Optional<Work> lockReady(List<UUID> excludedResponses);

    void complete(UUID responseId);

    void retryIfCurrent(Work work, int seconds);

    Optional<BackfillCursor> lockBackfill();

    List<BackfillCandidate> backfillPage(BackfillCursor cursor, int limit);

    boolean enqueueHistorical(UUID responseId);

    void advanceBackfill(UUID afterResponseId, boolean rescanRequired, boolean complete);

    record Work(UUID responseId, LocalDateTime readyAt) {}
    record BackfillCursor(UUID afterResponseId, boolean rescanRequired) {}
    record BackfillCandidate(UUID responseId, boolean needsWork) {}
}
