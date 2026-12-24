package uk.gegc.quizmaker.features.learning.application;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Internal executor for a confirmed erasure of one learner's private Learning graph. */
public interface LearningRetention {
    Preview preview(Scope scope);
    Progress erase(Step step);
    Progress progress(Scope scope, UUID requestId);
    Recovery replay(Scope scope, UUID restoreId);

    record Scope(UUID installationId, UUID learnerId) {
        @Override public String toString() { return "LearningRetentionScope[redacted]"; }
    }

    /** Repeat the same step after losing its acknowledgement. Advance only with nextStep. */
    record Step(Scope scope, UUID requestId, UUID previewVersion, long position) {
        @Override public String toString() { return "LearningRetentionStep[redacted]"; }
    }

    enum State { PENDING, IN_PROGRESS, COMPLETE }
    enum Blocker { ACTIVE_SESSION, UNCLASSIFIED, PROTECTED, CHANGED }
    enum Family { SESSIONS, SCHEDULES, PLANS, SETS }
    enum Backup { NOT_STARTED, PENDING_VERIFICATION }

    record Preview(UUID version, Map<Family, Long> rows, Blocker blocker) {
        public Preview { rows = Map.copyOf(rows); }
        @Override public String toString() { return "LearningRetentionPreview[redacted]"; }
    }

    record Progress(State state, Blocker blocker, long nextStep, long removedRows,
                    Instant firstErasedAt, Instant completedAt, Instant backupDeadline, Backup backup) { }

    record Recovery(State state, Instant firstErasedAt, Instant backupDeadline, Backup backup) { }
}
