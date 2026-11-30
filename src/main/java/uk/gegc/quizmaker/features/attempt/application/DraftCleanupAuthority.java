package uk.gegc.quizmaker.features.attempt.application;

import java.util.Optional;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.DraftCleanup.Candidate;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.DraftCleanup.Eligibility;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.LifecycleState;

/**
 * Trusted source of present cleanup authority, retention eligibility and absence of applicable holds.
 * Called under the attempt lifecycle lock, in the same RC transaction as deletion. Implementations
 * must keep the evidence current through commit, including protection against a concurrent hold,
 * and return empty for unknown provenance, unresolved finalization or missing authority.
 * No external I/O or independent transaction is supported.
 */
public interface DraftCleanupAuthority {
    Optional<Eligibility> currentEligibility(Candidate draft, LifecycleState attempt);
}
