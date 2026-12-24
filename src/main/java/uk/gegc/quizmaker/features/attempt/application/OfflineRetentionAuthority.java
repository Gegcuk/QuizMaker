package uk.gegc.quizmaker.features.attempt.application;

import java.time.Instant;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionService.Scope;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionService.Target;

/** Trusted installation authority. Use local evidence and pin scope and protections through commit. */
public interface OfflineRetentionAuthority {
    /** Reject out-of-scope operators before touching the attempt. This check takes no locks. */
    void requireScope(Scope scope, Operation operation);

    /** Verify the operator, exact practice attempt and current controls. Deny unknown authority. */
    Grant lock(Scope scope, Operation operation, Target target);

    /** Pin the ordinary access decision. A scheduling hold alone does not block participant access. */
    boolean participantAccessAllowed(UUID attemptId, UUID subjectId);

    enum Operation { PREVIEW, REMOVE, REPLAY }
    enum Protection { CLEAR, SCHEDULING_HOLD, PRESERVATION_CONFLICT, UNKNOWN }

    record Grant(UUID actorId, int policyVersion, Protection protection, Instant auditUntil) {
        @Override public String toString() { return "OfflineRetentionGrant[redacted]"; }
    }
}
