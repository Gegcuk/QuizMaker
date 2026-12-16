package uk.gegc.quizmaker.features.recording.application;

import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Key;
import java.time.Instant;
import java.util.UUID;

/** Trusted recovery coordinator only. A replay call continues from committed progress. */
public interface RecordingRecoveryService {
    /** Called under the authorized transaction. Null scope means all account scopes for quota. */
    void requireReady(UUID owner, RecordingStateReader.Scope scope);
    /** Validate the restored stage. Return true if disposal already prevents reuse. */
    boolean requireCurrentAndCheckRemoval(RecordingStateReader.Snapshot snapshot);
    boolean replay(UUID owner, UUID restoreId, int limit);
    Progress progress(Key key);

    enum State { PENDING, COMPLETE, NOT_APPLICABLE }
    record Progress(State working, State replay, State backup, Instant erasedAt, Instant backupDeadline) {}
}
