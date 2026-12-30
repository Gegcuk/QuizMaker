package uk.gegc.quizmaker.features.attempt.application;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.application.GuestRetentionService.Scope;
import uk.gegc.quizmaker.features.attempt.application.GuestRetentionService.Source;

/** Trusted installation port. All decisions use local server facts and stay pinned through commit. */
public interface GuestRetentionAuthority {
    enum Operation { PREVIEW, REMOVE, REPLAY }
    enum Protection { CLEAR, SCHEDULING_HOLD, PRESERVATION_CONFLICT, UNKNOWN }
    record Control(long version, Protection protection) { }
    record Grant(UUID actorId, int policyVersion, Instant auditUntil) {
        @Override public String toString() { return "GuestRetentionGrant[redacted]"; }
    }

    /** Reject a foreign operator before lookup. Check the current owner, tenant, publication and exact permission. */
    Grant authorize(Scope scope, Operation operation);

    /**
     * Batch-classify purpose, applicable expiry, retained references (including pending result grants),
     * holds and preservation obligations. Change the version on any change. Missing evidence stays pending.
     */
    Map<UUID, Control> controls(Scope scope, List<Source> sources);
}
