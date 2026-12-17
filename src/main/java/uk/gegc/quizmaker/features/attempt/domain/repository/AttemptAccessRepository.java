package uk.gegc.quizmaker.features.attempt.domain.repository;

import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Binding;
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

    record Evidence(UUID quizId, UUID contentOwnerId, UUID revisionId, UUID formId,
                    UUID policySnapshotId, LifecycleState lifecycle, boolean sectioned, Binding formalAssignment) {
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
