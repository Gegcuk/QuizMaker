package uk.gegc.quizmaker.features.assignment.application;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAdministration.AccessEntry;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;

/** Trusted installation integration. All checks use the persisted assignment scope and join the caller transaction. */
public interface AssignmentAdministrationAuthority {
    /** Holds current authority through commit. Role or membership alone cannot grant resource authority. */
    boolean allows(Head assignment, UUID actor, PermissionName permission);

    /** Batched current active-account and applicable membership checks, protected through commit. */
    Set<UUID> lockEligibleUsers(Head assignment, Set<UUID> candidates);

    /**
     * Effective independent grants for the exact assignment, including personal assignments.
     * Preserve the source of exact-assignment and inherited organization rights.
     * Order by stable ID (unsigned UUID order), strictly after the cursor.
     */
    List<AccessEntry> independentGrants(Head assignment, UUID after, int limit);

    AuditPolicy auditPolicy(Head assignment);

    record AuditPolicy(UUID installationId, int version, Instant retainedUntil) { }
}
