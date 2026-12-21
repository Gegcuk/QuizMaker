package uk.gegc.quizmaker.features.result.application;

import java.time.Instant;
import java.util.UUID;

/** Bounded processing of committed D38 submissions. A new pass revisits unresolved work. */
public interface FormalExamResultWork {
    Cursor prepareBatch(int limit, Cursor after);

    record Cursor(Instant createdAt, UUID submissionId) {
        @Override public String toString() { return "FormalExamResultCursor"; }
    }
}
