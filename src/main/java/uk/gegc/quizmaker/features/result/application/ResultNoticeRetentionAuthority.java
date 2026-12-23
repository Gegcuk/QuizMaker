package uk.gegc.quizmaker.features.result.application;

import java.time.Instant;
import java.util.UUID;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetention.Scope;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetention.Target;

/** Trusted installation authority. Resolve and pin the grant and protections through commit, without remote I/O. */
public interface ResultNoticeRetentionAuthority {
    /**
     * Deny unknown actors or scope. For a notice, CLEAR requires proof that its exact related
     * evidence is eligible for erasure; for a recipient it requires confirmed account erasure.
     * For preview/replay inventory (no target), verify the exact recipient and operation scope.
     * Replay of committed erasure may not be undone by a later scheduling hold.
     */
    Grant lock(Scope scope, Action action, Target target);

    /**
     * Deny display and sending during an unresolved preservation conflict (Q70).
     * A scheduling hold alone does not deny display. Pin the current decision through
     * the calling transaction. Changes affecting email must use the existing recipient
     * and channel handoff lock so they cannot overtake an already admitted send.
     */
    boolean displayAllowed(UUID recipient, UUID eventId);

    enum Action { PREVIEW, REMOVE, REPLAY, REPORT }
    enum Protection { CLEAR, SCHEDULED_HOLD, PRESERVATION_CONFLICT, UNKNOWN }
    record Grant(UUID actor, int policyVersion, Protection protection, Instant auditUntil) {
        @Override public String toString() { return "ResultNoticeRetentionGrant[redacted]"; }
    }
}
