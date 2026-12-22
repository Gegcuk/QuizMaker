package uk.gegc.quizmaker.features.learning.application;

import java.util.UUID;
import java.util.Collection;
import uk.gegc.quizmaker.features.learning.domain.model.LearningSession.Source;

/**
 * Current Learning content authority inside the caller's transaction, including exact replays.
 * Verify access, visibility, release and applicable organization/tenant membership for the trusted
 * learner and exact immutable source; retain necessary authority protection through commit. This
 * does not grant assessment permissions or require the unused legacy repetition-enable flag.
 * The initial real scope is a learner's own published revision with current author authority.
 * A foreign revision needs a separately established exact-source grant. Missing or ambiguous
 * authority denies, including at replay. Public command integration belongs to #578/#650/#667.
 */
public interface LearningSessionSourceVerifier {
    boolean allows(UUID trustedLearnerId, Source source);

    default boolean allowsAll(UUID trustedLearnerId, Collection<Source> sources) {
        return sources.stream().allMatch(source -> allows(trustedLearnerId, source));
    }
}
