package uk.gegc.quizmaker.features.attempt.domain.model.preset;

import java.time.Duration;
import java.time.Instant;

import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;

/** The published assignment supplies the clock and applicable completion and attempt settings. */
public final class AssignedScenarioPreset {
    private AssignedScenarioPreset() { }

    public static ResolvedAttemptPolicy bind(ContentPolicy content, AttemptLimitPolicy attempts,
            Instant closesAt, boolean requireAllAnswers) {
        if (content == null || content.revisionSchemaVersion() != QuizRevision.SCENARIO_FORMAT
                || content.formMode() != FormMode.PROGRESSIVE || content.sections() != SectionMode.IMPLICIT_FLAT
                || content.cases() != CaseMode.NOT_CONFIGURED || closesAt == null || attempts == null
                || !Duration.ZERO.equals(attempts.cooldown())
                || (attempts.maximumAttempts() != null && attempts.maximumAttempts() <= 0)) {
            throw new IllegalArgumentException("Invalid assigned scenario policy");
        }
        var base = BuiltInPracticePreset.V1.bindContent(content);
        var submission = base.submission();
        return new ResolvedAttemptPolicy(base.schemaVersion(), content, base.questionSelection(), base.questionOrdering(),
                base.answerOrdering(), base.delivery(), base.navigation(), new SubmissionPolicy(false, false,
                requireAllAnswers, true, submission.mode(), submission.retries(), submission.finalSubmitPayload(), submission.unanswered()),
                base.answerChange(), base.disclosure(), base.hints(),
                new TimingPolicy(TimingMode.TOTAL_ATTEMPT, null, closesAt), base.pause(), attempts,
                base.access(), base.grading(), base.review(), base.results(), base.accessibility(), base.integrity());
    }
}
