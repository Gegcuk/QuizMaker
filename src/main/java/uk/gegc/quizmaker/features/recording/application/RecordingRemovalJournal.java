package uk.gegc.quizmaker.features.recording.application;

import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Fact;
import uk.gegc.quizmaker.features.recording.application.RecordingRestoreContext.Window;

import java.time.Instant;
import java.util.UUID;

/**
 * Independent, durable recording history. Identity is the immutable revision, one
 * disposal per generation. Reject changed facts for the same revision. Acknowledge
 * only durable writes. An unresolved intent prevents certification of coverage.
 * All methods run outside MySQL. Never use the exported journal as its own anchor.
 */
public interface RecordingRemovalJournal {
    void begin(Intent intent);
    void complete(Removal removal);
    Entry read(Window window, long position);

    /** The digest is the original admission comparison value. Never reopen a stored object to derive it.
     * The declaration is absent only for staging-only commands without inspection. */
    record Submission(UUID command, long bytes, String digest, RecordingInspectionService.Media media) {
        @Override public String toString() { return "RecordingSubmission[redacted]"; }
    }

    /** The protection version identifies the first intent. Each attempt needs a fresh, stable grant. */
    record Intent(Fact terminal, int policy, long protectionVersion, Instant startedAt, Submission submission) {
        @Override public String toString() { return "RecordingRemovalIntent[redacted]"; }
    }
    record Removal(Intent intent, Instant erasedAt) {
        @Override public String toString() { return "RecordingRemoval[redacted]"; }
    }
    enum Copy { INCLUDED, VERIFIED_EXCLUDED }
    /** Exact committed source and inspection versions in the authenticated snapshot.
     * A null source means verified absence. A null inspection means staging only. */
    record Entry(Removal removal, Fact snapshotSource, Long inspectionVersion,
                 Copy copy, String nextDigest) {
        @Override public String toString() { return "RecordingReplayEntry[redacted]"; }
    }
}
