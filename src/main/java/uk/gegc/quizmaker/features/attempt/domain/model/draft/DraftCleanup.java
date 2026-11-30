package uk.gegc.quizmaker.features.attempt.domain.model.draft;

import java.time.Instant;
import java.util.UUID;

/** Content-free facts for a bounded sweep of one attempt's private drafts. */
public final class DraftCleanup {
    public static final int VERSION = 1;

    private DraftCleanup() {}

    public record Candidate(AnswerDraft.Reference reference, long version, AnswerDraft.Intent intent,
                            Instant updatedAt) {
        @Override public String toString() { return "DraftCleanup.Candidate[redacted]"; }
    }

    public enum Trigger { ACCEPTED_RESPONSE, RESOLVED_SUBMISSION }

    public record Eligibility(int version, Candidate candidate, long attemptVersion,
                              Trigger trigger, Instant eligibleAt) {
        @Override public String toString() { return "DraftCleanup.Eligibility[redacted]"; }
    }

    public record Progress(UUID afterItem, long examined, long removed, boolean complete) {
        /** Candidates examined without removal by this sweep, including rows removed by a peer. */
        public long skipped() { return examined - removed; }

        @Override public String toString() {
            return "DraftCleanup.Progress[examined=" + examined + ", removed=" + removed + ", complete=" + complete + "]";
        }
    }
}
