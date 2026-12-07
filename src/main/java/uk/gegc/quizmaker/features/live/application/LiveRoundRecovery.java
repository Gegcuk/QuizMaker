package uk.gegc.quizmaker.features.live.application;

import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundRepository.DuePosition;

import java.util.UUID;

/** Trusted worker entry point. Cursor position is scan progress, never authority to close a round. */
public interface LiveRoundRecovery {
    int MAX_BATCH_SIZE = 100;

    Batch runBatch(int limit, Cursor after);

    record Cursor(UUID indexedThrough, DuePosition dueThrough) { }

    record Batch(Cursor next, int indexed, int closed, int deferred, int failed) { }
}
