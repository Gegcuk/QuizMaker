package uk.gegc.quizmaker.features.result.application;

import java.time.Instant;
import java.util.UUID;

/** Reads committed work only. A lost scan position can safely restart from the head. */
public interface PublicPracticeResultWork {
    int MAX_BATCH = 100;

    ScanPosition processBatch(int limit, ScanPosition position);

    /** The upper bound is captured once per pass so continuous arrivals cannot keep it open. */
    record ScanPosition(Cursor after, Cursor through) { }

    record Cursor(Instant createdAt, UUID submissionId) {
        @Override public String toString() { return "PublicPracticeResultCursor[redacted]"; }
    }
}
