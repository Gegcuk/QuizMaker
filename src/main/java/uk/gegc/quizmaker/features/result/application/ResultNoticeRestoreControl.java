package uk.gegc.quizmaker.features.result.application;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetention.Change;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetention.Scope;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.State;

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

    /**
     * Pin the independently committed terminal successor of this exact diagnostic erasure in
     * this window. The successor must be of the same delivery, event, recipient and source
     * version, and its transition must follow the committed erasure. Its timestamps must
     * reflect that erasure and any later diagnostic writes. Verify the lineage and manual
     * receipt against committed history rather than deriving them from the restored rows.
     * Supply this evidence whenever the relationship is proven, including when the restored
     * row still has its old completion time. Use preloaded evidence without I/O.
     */
    default Optional<DiagnosticSuccessor> diagnosticSuccessor(Window window, Change change) {
        return Optional.empty();
    }

    record DiagnosticSuccessor(UUID eventId, State state, Instant endedAt, Instant lastAttemptAt,
                               Instant retryUntil, boolean suppressed, boolean manualRetryUsed) {
        public DiagnosticSuccessor {
            Objects.requireNonNull(eventId);
            Objects.requireNonNull(state);
            Objects.requireNonNull(endedAt);
            if (!hasDatabasePrecision(endedAt) || !hasDatabasePrecision(lastAttemptAt)
                    || !hasDatabasePrecision(retryUntil)) {
                throw new IllegalArgumentException("Invalid notification recovery timestamp");
            }
        }

        private static boolean hasDatabasePrecision(Instant at) {
            return at == null || at.getNano() % 1_000 == 0;
        }

        @Override public String toString() { return "ResultNoticeDiagnosticSuccessor[redacted]"; }
    }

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
