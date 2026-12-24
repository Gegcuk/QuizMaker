package uk.gegc.quizmaker.features.attempt.application;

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
     * An interval with zero changes requires positive coverage. Pin the decision through the
     * transaction and fail closed if evidence is incomplete. Use preloaded evidence without I/O.
     */
    Optional<Window> lockWindow(UUID attemptId, UUID subjectId);

    /**
     * Return the authenticated change at this one-based position. Verify the original target and
     * removal time. Independently verify any claim that the exact target was absent from the
     * snapshot. Missing positions must fail. Never derive proof from restored rows.
     */
    Entry entry(Window window, long position);

    record Window(UUID restoreId, UUID snapshotId, UUID lineageId, UUID evidenceId, Scope scope, long changes) {
        @Override public String toString() { return "OfflineRestoreWindow[redacted]"; }
    }

    record Entry(UUID evidenceId, long position, Change change, boolean verifiedAbsent) {
        @Override public String toString() { return "OfflineRestoreEntry[redacted]"; }
    }
}
