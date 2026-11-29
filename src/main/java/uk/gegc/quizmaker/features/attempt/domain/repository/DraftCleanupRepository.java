package uk.gegc.quizmaker.features.attempt.domain.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.DraftCleanup.Candidate;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.DraftCleanup.Progress;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.LifecycleState;

/** Internal persistence under the cleanup service's transaction. No answer payloads are loaded. */
public interface DraftCleanupRepository {
    void beginSweep(UUID sweepId, UUID attemptId);
    Optional<Progress> lockProgress(UUID sweepId, UUID attemptId);
    void saveProgress(UUID sweepId, Progress progress);
    List<Candidate> scan(UUID attemptId, UUID afterItem, int limit);
    boolean hasExactAcceptedResponse(Candidate draft);
    boolean hasResolvedSubmission(Candidate draft, LifecycleState attempt);
    boolean deleteExact(Candidate draft);
}
