package uk.gegc.quizmaker.features.recording.application;

import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Scope;
import java.util.List;
import java.util.UUID;

/**
 * Trusted installation control, independent of the restored database and journal export.
 * Pin the authenticated manifest through transaction completion, without remote I/O.
 * Return every affected scope for the account (quota is global). Only a positively
 * identified live database may return an empty list. Unknown context must throw.
 */
@FunctionalInterface
public interface RecordingRestoreContext {
    List<Window> lockWindows(UUID owner);

    /** A fresh import ID binds one exact snapshot to a fenced writer's complete interval. */
    record Window(UUID restoreId, UUID snapshot, UUID lineage, UUID owner, Scope scope,
                  long after, long through, String root) {
        @Override public String toString() { return "RecordingRestoreWindow[redacted]"; }
    }
}
