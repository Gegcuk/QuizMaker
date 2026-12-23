package uk.gegc.quizmaker.features.learning.application;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.learning.application.LearningRetention.Scope;

/** Evidence independent of the primary database, already authenticated and pinned for the transaction. */
public interface LearningRestoreControl {
    /**
     * Empty is positive evidence of a live or unaffected scope. Missing, contradictory or incomplete
     * installation or snapshot authority must fail closed. A window binds one exact restored snapshot
     * and learner to complete erasure coverage, including positively verified empty coverage.
     * A committed whole-graph erasure after the snapshot covers its earlier private versions. Never
     * certify an erase for a snapshot containing newer data outside that operation's scope.
     * Retain partial commits independently and report PENDING until the exact coverage is proven.
     * A verified window cannot change. This call is transaction-local and performs no remote I/O.
     */
    Optional<Window> lockWindow(UUID learnerId);

    /**
     * Read a contiguous page of original committed receipts for the verified window's exact request.
     * The independent journal must match the scope, actor, preview version and lineage through the
     * transaction. Return a short page for a gap and never infer a missing receipt from the snapshot.
     * Use preloaded evidence without remote I/O.
     */
    List<Receipt> receipts(Window window, long position, int limit);

    enum Evidence { PENDING, VERIFIED_EMPTY, VERIFIED_ERASURE }

    record Window(UUID restoreId, UUID snapshotId, UUID lineageId, UUID evidenceId,
                  Scope scope, Evidence evidence, Erasure erasure) {
        @Override public String toString() { return "LearningRestoreWindow[redacted]"; }
    }

    /** Proven against the original committed request and progress, never inferred from restored rows. */
    record Erasure(UUID requestId, UUID actorId, UUID previewVersion, Instant startedAt,
                   long steps, long removedRows, Instant firstErasedAt, Instant completedAt) {
        @Override public String toString() { return "LearningRestoreErasure[redacted]"; }
    }

    record Receipt(long position, long removedRows, Instant recordedAt, Instant firstErasedAt, Instant completedAt) { }
}
