package uk.gegc.quizmaker.features.attempt.application;

import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.DraftCleanup.Progress;

/** Internal and unscheduled. There is no production authority installed by this slice. */
public interface DraftCleanupService {
    /**
     * Resume the same sweep with the same ID and attempt. Each inspected item commits separately.
     * Invoke without an open transaction. A transient or uncertain failure can be reconciled
     * using the same ID. Items deferred in a completed sweep may be reconsidered in a later sweep.
     */
    Progress runBatch(UUID sweepId, UUID attemptId, int limit);

    final class Failure extends RuntimeException {
        public enum Reason { INVALID, CALLER_TRANSACTION, AUTHORITY_UNAVAILABLE, CONFLICT, BUSY, RETRYABLE, UNAVAILABLE }

        private final Reason reason;

        public Failure(Reason reason) { super(reason.name()); this.reason = reason; }
        public Reason reason() { return reason; }
    }
}
