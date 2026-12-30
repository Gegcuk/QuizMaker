package uk.gegc.quizmaker.features.attempt.domain.repository;

import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Binding;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Grant;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Scope;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Target;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.LifecycleState;

import java.util.Optional;
import java.util.UUID;

/** Current, bounded metadata reads only. Resource/operation authorization belongs to the service. */
public interface AttemptAccessRepository {
    Optional<Evidence> lockEvidence(UUID attemptId, UUID trustedUserId);
    Optional<Evidence> lockUngradedEvidence(UUID attemptId, UUID trustedUserId);

    Optional<Evidence> lockBranchEvidence(UUID attemptId, UUID trustedUserId);
    Optional<Evidence> lockSectionEvidence(UUID attemptId, UUID trustedUserId);
    Optional<Evidence> lockNavigationEvidence(UUID attemptId, UUID trustedUserId);

    /** Non-locking lookup for the server-owned authorization target. Grants no authority. */
    Optional<Target> guestTarget(UUID attemptId, Scope scope);

    /** Called after locking current capability authority, then rechecks the bound attempt and target. */
    Optional<Evidence> lockGuestEvidence(UUID attemptId, Grant grant, boolean command);

    /** Recheck immutable allocation after the authenticated participant's current resource authorization. */
    void verifyStratifiedForm(UUID attemptId, Evidence evidence);

    record Evidence(UUID quizId, UUID contentOwnerId, UUID revisionId, UUID formId,
                    UUID policySnapshotId, LifecycleState lifecycle, boolean sectioned, Binding assignment,
                    boolean stratified) {
        public Evidence(UUID quizId, UUID contentOwnerId, UUID revisionId, UUID formId,
                        UUID policySnapshotId, LifecycleState lifecycle, boolean sectioned, Binding assignment) {
            this(quizId, contentOwnerId, revisionId, formId, policySnapshotId, lifecycle, sectioned, assignment, false);
        }
        public Evidence(UUID quizId, UUID contentOwnerId, UUID revisionId, UUID formId,
                        UUID policySnapshotId, LifecycleState lifecycle) {
            this(quizId, contentOwnerId, revisionId, formId, policySnapshotId, lifecycle, false, null);
        }
        public Evidence(UUID quizId, UUID contentOwnerId, UUID revisionId, UUID formId,
                        UUID policySnapshotId, LifecycleState lifecycle, boolean sectioned) {
            this(quizId, contentOwnerId, revisionId, formId, policySnapshotId, lifecycle, sectioned, null);
        }
        @Override public String toString() { return "AttemptAccessEvidence"; }
    }
}
