package uk.gegc.quizmaker.features.attempt.application;

import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.PresetReference;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.SourceOverrides;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;

import java.util.List;

/**
 * Pure, dark v1 resolution: no repositories, document content, clocks, random IDs or writes.
 * Callers must establish current authority and immutable revision existence before invoking it,
 * then revalidate at actual start. A result does not activate a strategy or permit an attempt.
 */
public interface AttemptPolicyResolver {
    PolicyResolution resolveFormalAssignment(ResolvedAttemptPolicy.ContentPolicy content,
            ResolvedAttemptPolicy.AttemptLimitPolicy attempts, java.time.Instant closesAt);
    PolicyResolution resolveAssignedScenario(ResolvedAttemptPolicy.ContentPolicy content,
            ResolvedAttemptPolicy.AttemptLimitPolicy attempts, java.time.Instant closesAt, boolean requireAllAnswers);
    PolicyResolution resolve(PolicyResolutionRequest request);

    /** Compose global values against an authorized sectioned revision for section resolution. */
    ResolvedAttemptPolicy resolveSectionBase(QuizRevision revision, PresetReference preset, List<SourceOverrides> overrides);

    /** Resolve scoped section settings for a caller that has already established revision authority. */
    SectionPolicyResolution resolveSections(SectionPolicyResolution.Request request);
}
