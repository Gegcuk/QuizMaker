package uk.gegc.quizmaker.features.live.domain.repository;

import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Round writes and current-state reads compose under the Live session row lock. */
public interface LiveRoundRepository {
    Optional<Transition> latest(UUID sessionId);

    Optional<Transition> receipt(UUID sessionId, UUID commandId);

    /** Check accepted answers and active eligibility for the current opening under the exclusive session lock. */
    boolean hasOutstandingAnswers(LiveRoundProgress opening);

    void append(Transition transition);

    Optional<UUID> lastSession();

    List<IndexEntry> recoveryIndexPage(UUID after, UUID through, int limit);

    Optional<DuePosition> lastDue();

    List<Due> due(DuePosition after, DuePosition through, int limit);

    /** Update derived recovery work while holding the same session lock as a transition. */
    void indexRecovery(UUID sessionId, long version, Instant deadline);

    record IndexEntry(UUID sessionId, boolean needsRepair) { }

    record DuePosition(Instant deadline, UUID sessionId) { }

    record Due(DuePosition position, long version, UUID commandId) { }

    enum Operation { OPEN_NEXT, HOST_CLOSE_DUE, EXPIRE, FORCE_CLOSE, HOST_CLOSE_EARLY }

    // One immutable fact serves as an acknowledgement, ordered event source and audit evidence.
    record Transition(UUID revisionId, int itemPosition, UUID commandId, Operation operation,
                      UUID actorId, String auditReason, LiveRoundProgress progress) { }
}
