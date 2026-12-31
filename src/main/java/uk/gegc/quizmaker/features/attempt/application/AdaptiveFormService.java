package uk.gegc.quizmaker.features.attempt.application;

import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveStrategyConfig;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Internal only. The start owner authorizes the subject and locks its allowance and exclusions
 * in the same writable RC transaction. A command replay reads its existing form, never starts again.
 * No participant command, decision or delivery is enabled by this boundary.
 */
public interface AdaptiveFormService {
    record Binding(UUID configurationId, UUID revisionId, AdaptiveStrategyConfig configuration) {
        @Override public String toString() { return "AdaptiveBinding[redacted]"; }
    }

    /** Invoked inside the admission transaction. Unavailable eligibility must never mean an empty exclusion set. */
    interface Eligibility {
        Set<UUID> lockExcludedQuestionRevisions(UUID revisionId);
    }

    Binding create(UUID quizId, UUID revisionId, long publicationVersion, UUID configurationId,
                   UUID newFormId, Eligibility eligibility);

    /** Authorized reads use the exact binding, including after a later publication. */
    Optional<Binding> read(UUID quizId, UUID revisionId, UUID formId);
}
