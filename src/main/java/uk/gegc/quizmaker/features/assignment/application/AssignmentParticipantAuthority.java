package uk.gegc.quizmaker.features.assignment.application;

import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Binding;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Verification;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;

import java.util.UUID;

/** Trusted server port for current participant access to one exact published assignment. */
public interface AssignmentParticipantAuthority {
    /**
     * Check scoped start permission, source/assignment access, visibility and current membership
     * independently of the captured roster. Verified facts must remain protected through the caller's
     * commit. Implementations join the caller transaction and perform no external I/O.
     *
     * Discard SQL and driver diagnostics inside the adapter's own transaction boundary, before
     * an exception reaches its transaction interceptor. Preserve bounded storage and contention
     * reasons. Sanitize at the data access layer if it logs before returning errors to the adapter.
     */
    Access lockAccess(Binding binding, UUID quizRevisionId);

    /**
     * Verify the exact operation permission and current scoped access to the captured publication.
     * Also used to verify read access before starting or previewing an assigned attempt.
     * The same transaction and diagnostic rules as lockAccess apply.
     * Use the caller's existing lifecycle lock order. Do not acquire the assignment head here:
     * administrative cancellation acquires it before the lifecycle. Current participant rights
     * must come from their authoritative scope, independently of availability for new starts.
     */
    default AttemptAccess lockAttemptAccess(Binding binding, UUID quizRevisionId, PermissionName required) {
        return null;
    }

    record Access(Verification resourceAccess, Verification visibility, Verification organizationMembership) { }

    /** canCreateAttempt independently describes current answer/submit authority for view actions. */
    record AttemptAccess(Access access, boolean canCreateAttempt) { }
}
