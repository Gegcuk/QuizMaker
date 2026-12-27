package uk.gegc.quizmaker.features.assignment.application;

import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRetentionService.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;

/** Trusted, transaction-pinned, independently durable evidence. No network I/O under assignment locks. */
public interface AccommodationRestoreControl {
    /** Empty only for positively verified live/unaffected scopes. Bind even an empty journal to its exact snapshot. */
    Optional<Window> lockWindow(Head head);

    /** Authenticate one ordered change and the full grant and link digest from the independent snapshot, or proven absence. */
    Entry entry(Window window, long position);

    /**
     * Verify complete retained inventory against independent committed authority, including revocations,
     * supersessions, receipts, attempt links and the assignment lineage. An older surviving active grant
     * must never substitute for a revoked version. Fail closed until missing retained facts are reconciled.
     */
    boolean verifyRemaining(Window window);

    record Window(Scope scope, UUID restoreId, UUID snapshotId, UUID lineageId, UUID evidenceId, long changes) {
        public String binding() {
            // A checkpoint produced with link-only evidence cannot authorize a restored grant chain.
            return String.join("/", "a31-v2", scope.installationId().toString(), String.valueOf(scope.organizationId()),
                    snapshotId.toString(), lineageId.toString(), evidenceId.toString(), Long.toString(changes));
        }
        @Override public String toString() { return "AccommodationRestoreWindow[redacted]"; }
    }
    record Entry(UUID evidenceId, long position, Change change, Optional<Target> snapshot) {
        @Override public String toString() { return "AccommodationRestoreEntry[redacted]"; }
    }
}
