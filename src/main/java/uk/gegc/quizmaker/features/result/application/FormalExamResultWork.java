package uk.gegc.quizmaker.features.result.application;

import java.time.Instant;
import java.util.UUID;

/** Bounded processing of committed formal submissions. A new pass revisits unresolved work. */
public interface FormalExamResultWork {
    Cursor prepareBatch(int limit, Cursor after);

    record Cursor(Instant createdAt, UUID submissionId, boolean scheduled) {
        public Cursor(Instant createdAt, UUID submissionId) {
            this(createdAt, submissionId, true);
        }
        @Override public String toString() { return "FormalExamResultCursor"; }
    }
}
