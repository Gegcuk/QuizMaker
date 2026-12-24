package uk.gegc.quizmaker.features.attempt.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionService.Change;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionService.Scope;

/** Authenticated committed evidence independent of the database being restored. */
public interface OfflineRestoreControl {
    /**
     * Return empty only for a positively identified live or unaffected attempt. For restores,
     * verify the exact scope, snapshot, lineage, complete ordered removal history, and core
     * attempt recovery (answers, receipts and command uniqueness) before supplying a window.
     * Independently certify the committed issuance and retained sequence history, including
     * positive proof of no issuance or no bindings. A deletion coverage report alone cannot
     * certify either. Pin the decision through the transaction and use preloaded evidence.
     */
    Optional<Window> lockWindow(UUID attemptId, UUID subjectId);

    /**
     * Return the authenticated change at this one-based position. Verify the original target and
     * removal time. Independently verify any claim that the exact target was absent from the
     * snapshot. For historical revocations with no event ID on the removal fact, supply the exact
     * original security event ID from the independent journal. Missing proof must fail.
     */
    Entry entry(Window window, long position);

    /** Return the verified command bound to this exact package and sequence in the operations proof. */
    Sequence sequence(Window window, long sequence);

    record Window(UUID restoreId, UUID snapshotId, UUID lineageId, UUID evidenceId, Scope scope, long changes,
                  Operations operations) {
        @Override public String toString() { return "OfflineRestoreWindow[redacted]"; }
    }

    /** Empty issuance is an authenticated positive fact. Retained sequences are contiguous from one. */
    record Operations(UUID evidenceId, Optional<Issuance> issuance, long lastSequence) {
        @Override public String toString() { return "OfflineRestoreOperations[redacted]"; }
    }

    record Issuance(UUID packageId, UUID commandId, UUID formId, int manifestVersion,
                    Instant issuedAt, Instant expiresAt) {
        @Override public String toString() { return "OfflineRestoreIssuance[redacted]"; }
    }

    record Sequence(UUID evidenceId, UUID packageId, long number, UUID commandId) {
        @Override public String toString() { return "OfflineRestoreSequence[redacted]"; }
    }

    record Entry(UUID evidenceId, long position, Change change, boolean verifiedAbsent, UUID revocationEventId) {
        @Override public String toString() { return "OfflineRestoreEntry[redacted]"; }
    }
}
