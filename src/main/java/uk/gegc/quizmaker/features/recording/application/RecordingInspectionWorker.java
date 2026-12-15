package uk.gegc.quizmaker.features.recording.application;

import java.time.Instant;

/** Drive from a separate worker, never in the admission request. Start a new pass at null. */
public interface RecordingInspectionWorker {
    Batch inspect(Cursor after, int limit);

    record Cursor(Instant dueAt, long sequence) {}
    record Batch(Cursor next, int examined, int published) {}
}
