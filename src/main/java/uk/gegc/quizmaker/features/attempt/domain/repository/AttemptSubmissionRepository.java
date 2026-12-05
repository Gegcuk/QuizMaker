package uk.gegc.quizmaker.features.attempt.domain.repository;

import java.time.Instant;
import java.util.UUID;

/** Immutable retained submission and durable finalization intent; no external dispatch. */
public interface AttemptSubmissionRepository {
    void insert(Submission value);
    void enqueue(Submission value);

    /** Bounded read of the exact voluntary submission referenced by an authorized command replay. */
    boolean matchesVoluntaryReceipt(UUID commandId, UUID attemptId, UUID submissionId, long stateVersion);

    /** Bounded read of evidence matching a previously authorized terminal participant view. */
    boolean hasVoluntarySubmission(UUID attemptId, UUID formId, UUID quizRevisionId, long stateVersion, Instant submittedAt);

    record Submission(UUID id, UUID attemptId, UUID formId, UUID policySnapshotId, UUID quizRevisionId,
                      UUID commandId, long stateVersion, int acceptedCount, int unansweredCount, Instant at, Cause cause) {
        public Submission(UUID id, UUID attemptId, UUID formId, UUID policySnapshotId, UUID quizRevisionId,
                UUID commandId, long stateVersion, int acceptedCount, int unansweredCount, Instant at) {
            this(id, attemptId, formId, policySnapshotId, quizRevisionId, commandId, stateVersion, acceptedCount, unansweredCount, at, Cause.VOLUNTARY);
        }
        @Override public String toString() { return "AttemptSubmission[redacted]"; }
    }
    enum Cause { VOLUNTARY, EXPIRY }
}
