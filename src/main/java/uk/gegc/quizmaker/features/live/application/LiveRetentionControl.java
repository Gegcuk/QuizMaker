package uk.gegc.quizmaker.features.live.application;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.live.application.LiveRetentionService.*;

/** Trusted installation facts, locally available and pinned through commit. Never call a remote system here. */
public interface LiveRetentionControl {
    enum Operation { PREVIEW, REMOVE, SWEEP, REPLAY }
    enum Protection { CLEAR, SCHEDULING_HOLD, PRESERVATION_CONFLICT, UNKNOWN }

    /** Check the current actor (including the sweep identity), installation, tenant, owner and exact grant. */
    Grant authorize(Scope scope, Operation operation);
    record Grant(UUID actorId, int policyVersion, Instant auditUntil) {
        @Override public String toString() { return "LiveGrant[redacted]"; }
    }

    /**
     * Resolve the saved purpose independently for each exact source. For a member this includes their
     * grant, responses and scores. Rounds require separate shared-history authority. Only confirm an
     * eligible time after personal confirmation or all relevant formal periods and dependencies.
     * Change version on any change to ownership, authorization, references, preservation or eligibility.
     * Supply current protections even for a replayed removal. Missing evidence never grants erasure.
     */
    Map<UUID, Decision> decisions(Scope scope, List<Source> sources);
    record Decision(long version, Purpose purpose, Protection protection, Instant eligibleAt) { }

    /** A positively identified live session has an empty window. Unknown coverage must fail closed. */
    State lock(UUID sessionId, boolean exclusive);
    record State(Scope scope, Optional<Window> window) { }
    record Window(Scope scope, UUID restoreId, UUID snapshotId, UUID lineageId, UUID evidenceId, long steps) {
        @Override public String toString() { return "LiveRestore[redacted]"; }
    }
    /** Ordered, independently authenticated original commits, including explicit proof of absence at snapshot. */
    Step step(Window window, long position);
    record Step(Window window, long position, Change change, boolean presentAtSnapshot) { }

    /** Check complete surviving state, including grants, releases, holds, scores and dispatch positions. */
    boolean verifyRemaining(Window window);
}
