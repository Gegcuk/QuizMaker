package uk.gegc.quizmaker.features.recording.application;

import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Source;

import java.math.BigDecimal;

public interface RecordingCleanupService {
    /** Trusted stage writer only. Join its transaction and mirror the locked fact before commit.
     * Acquire the owner and source before the stage lock. Never call this with client evidence.
     */
    void synchronize(Source source);

    /** Use the same bounded eligibility checks as sweep, without changing any facts. */
    Preview preview(Cursor after, int limit);
    record Preview(Cursor next, int examined, int eligible, int pending) {}

    /** Independent recovery worker. Resume with the last cursor, start a fresh pass at null. */
    Batch sweep(Cursor after, int limit);

    record Cursor(BigDecimal dueAt, long sequence) {
        @Override public String toString() { return "RecordingCursor[redacted]"; }
    }
    record Batch(Cursor next, int examined, int deleted, int deferred) { }
}
