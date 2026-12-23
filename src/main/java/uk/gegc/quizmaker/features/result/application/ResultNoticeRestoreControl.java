package uk.gegc.quizmaker.features.result.application;

import java.util.Objects;
import java.util.List;
import java.util.UUID;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetention.Change;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetention.Scope;

/** Trusted control and committed history, independent of the database being restored. */
public interface ResultNoticeRestoreControl {
    /**
     * Pin every authenticated recovery window affecting this recipient through the caller's transaction.
     * Return an empty list only for a positively identified live or unaffected scope. Missing or
     * unverifiable context must throw. Reads use preloaded metadata and perform no remote I/O.
     */
    List<Window> lockWindows(UUID recipient);

    /**
     * Return the authenticated committed fact at the exact position of this snapshot window.
     * Verify its lineage, scope and target version against trusted commit history, independently
     * of any supplied export. A gap must throw. Absence is positive evidence about this snapshot.
     */
    Entry entry(Window window, long position);

    /**
     * Pin independent evidence that this exact restore window's mail queue, intake receipts and
     * single-use manual retry receipts were reconciled against committed delivery history,
     * including uncertain handoffs. Confirm both spent and unused manual retries against that
     * history. The erasure journal cannot certify delivery. Keep this decision stable through the
     * transaction and fence changes against provider handoff. Use preloaded evidence without remote I/O.
     */
    boolean deliveryReconciled(Window window);

    record Window(UUID restoreId, UUID snapshotId, UUID lineageId, UUID evidenceId, Scope scope,
                  long after, long through) {
        public Window {
            Objects.requireNonNull(restoreId);
            Objects.requireNonNull(snapshotId);
            Objects.requireNonNull(lineageId);
            Objects.requireNonNull(evidenceId);
            Objects.requireNonNull(scope);
            if (after < 0 || through < after) throw new IllegalArgumentException("Invalid recovery interval");
        }
        @Override public String toString() { return "ResultNoticeRestoreWindow[redacted]"; }
    }

    record Entry(long position, Change change, boolean verifiedAbsent) {
        @Override public String toString() { return "ResultNoticeRestoreEntry[redacted]"; }
    }
}
