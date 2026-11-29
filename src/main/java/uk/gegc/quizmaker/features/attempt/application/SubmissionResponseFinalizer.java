package uk.gegc.quizmaker.features.attempt.application;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraft;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.CompletionFacts;

/**
 * Server-owned preparation/conversion boundary. Both operations join the terminal transaction.
 * #834 supplies real editable conversion before that capability can be activated. Preparation
 * alone never proves writes; proposals and arbitrary legacy drafts are never accepted implicitly.
 */
public interface SubmissionResponseFinalizer {
    record Prepared(CompletionFacts completion, Map<UUID, AnswerDraft> editable) {
        public Prepared { editable = Map.copyOf(editable); }
        @Override public String toString() { return "PreparedResponses[redacted]"; }
    }

    Prepared prepare(AttemptReadFactsService.Facts facts, boolean confirmed);
    void finalizeResponses(Prepared prepared, CompletionFacts.Plan plan, Instant deadline);
}
