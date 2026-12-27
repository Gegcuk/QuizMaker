package uk.gegc.quizmaker.features.assignment.application;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRetentionService.Scope;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;

/** Installation adapter. Use local server facts and pin the decision and all applicable holds through commit. */
public interface AccommodationRetentionAuthority {
    enum Operation { PREVIEW, REMOVE, REPLAY }
    enum Protection { CLEAR, SCHEDULING_HOLD, PRESERVATION_CONFLICT, UNKNOWN }
    record Control(long version, Protection protection) { }
    record Grant(UUID actorId, int policyVersion, Instant auditUntil) {
        @Override public String toString() { return "AccommodationRetentionGrant[redacted]"; }
    }

    /** Reject unauthorized scopes before resource lookup. Then verify current operator, tenant and ownership. */
    void requireScope(Scope scope, Operation operation);
    Grant lock(Scope scope, Head head, Operation operation);

    /** Batch checks include overlapping holds and unresolved references. A missing decision stays pending. */
    Map<UUID, Control> controls(Scope scope, UUID publication, Set<UUID> grants);

    /** Confirm the installation and current protection for ordinary use. A scheduling hold alone permits access. */
    Scope requireAccess(Head head);
}
