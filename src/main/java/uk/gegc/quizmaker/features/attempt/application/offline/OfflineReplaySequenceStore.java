package uk.gegc.quizmaker.features.attempt.application.offline;

import java.util.OptionalLong;
import java.util.UUID;

/** Uses the caller's transaction and package lock. The ordinary command store owns results. */
public interface OfflineReplaySequenceStore {
    long next(UUID packageId);

    OptionalLong sequenceOf(UUID packageId, UUID commandId);

    void append(UUID packageId, long sequence, UUID commandId);
}
