package uk.gegc.quizmaker.features.attempt.application;

import uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveStrategy.StopReason;

import java.util.UUID;

/**
 * Internal, online only. The start/answer owner supplies a writable RC transaction and the
 * original command on retry. Results remain provisional until commit and never authorize delivery.
 */
public interface AdaptiveDecisionService {
    Result decide(Command command);

    /** acceptedResponseId is null only at admission. No caller-selected item, score or user ID. */
    record Command(UUID attemptId, UUID formId, UUID decisionId, long expectedStateVersion,
                   int expectedFormVersion, UUID acceptedResponseId) {
        @Override public String toString() { return "AdaptiveCommand[redacted]"; }
    }

    record Result(UUID decisionId, int strategyVersion, String configurationFingerprint, int formVersion,
                  UUID formItemId, StopReason stop, boolean replayed) {
        @Override public String toString() { return "AdaptiveResult[redacted]"; }
    }

    /**
     * #1149 supplies exactly one current authority, including for replay. Lock the actual adaptive
     * start binding, applicable resource grants, installation and membership through commit.
     * Verify delivery for a new answer before acceptance. Never infer authority from a form ID.
     */
    interface Authority {
        Grant lock(UUID attemptId, UUID authenticatedUser);
    }

    record Grant(UUID ownerId, UUID quizId, UUID revisionId, UUID configurationId, UUID formId, UUID policySnapshotId) {
        @Override public String toString() { return "AdaptiveGrant[redacted]"; }
    }
}
