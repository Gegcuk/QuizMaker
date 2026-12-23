package uk.gegc.quizmaker.features.learning.application;

import java.time.Instant;
import java.util.UUID;
import uk.gegc.quizmaker.features.learning.application.LearningRetention.Scope;

/** Installation authority for private Learning erasure. Its decisions must stay pinned through commit. */
public interface LearningRetentionAuthority {
    /**
     * Resolve the current operator and exact installation and learner. ERASE requires a confirmed
     * request for this entire private graph, bound to the request ID and preview version. Deny
     * missing or ambiguous authority. Check independently protected references and preservation
     * conflicts. An ordinary scheduling hold does not override confirmed account deletion.
     * Use local or preloaded trusted metadata without remote I/O.
     */
    Grant lock(Scope scope, Action action, UUID requestId, UUID previewVersion);

    enum Action { PREVIEW, ERASE, STATUS, REPLAY }
    enum Protection { CLEAR, PROTECTED, UNKNOWN }
    record Grant(UUID actorId, int policyVersion, Protection protection, Instant auditUntil) {
        @Override public String toString() { return "LearningRetentionGrant[redacted]"; }
    }
}
