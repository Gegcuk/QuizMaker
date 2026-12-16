package uk.gegc.quizmaker.features.recording.application;

import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Key;
import java.time.Instant;
import java.util.UUID;

/**
 * Resolve the current worker/operator and exact grant on the server. Lock the source's
 * temporary purpose, dependency and hold versions through commit. Changes conflicting
 * with a committed disposal intent must honor that fence. No remote calls.
 */
public interface RecordingRetentionAuthority {
    /** Only the installation worker with inventory authority over the whole queue. */
    boolean lockInventory(Action action);

    /** Require current recovery permission for this owner, installation, scope and import. */
    boolean lockReplay(RecordingRestoreContext.Window window);
    /** Re-evaluate all current dependencies, purpose and holds on each attempt.
     * A CLEAR grant after release has a new monotonic protection version. */
    Grant lock(Key key, Action action);

    enum Action { PREVIEW, REMOVE, REPLAY, REPORT }
    enum Protection { CLEAR, SCHEDULED_HOLD, PRESERVATION_CONFLICT, UNKNOWN }

    record Grant(Key key, UUID actor, int temporaryPolicy, long protectionVersion,
                 Protection protection, Instant auditUntil) {
        @Override public String toString() { return "RecordingRetentionGrant[redacted]"; }
    }
}
