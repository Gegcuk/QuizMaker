package uk.gegc.quizmaker.features.attempt.domain.model.preset;

import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Code;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/** Exact executable policy for an authenticated FORMAL_EXAM/v1 assignment. */
public final class FormalAssignmentPreset {
    private FormalAssignmentPreset() { }

    public static ResolvedAttemptPolicy bind(ContentPolicy content, AttemptLimitPolicy attempts, Instant closesAt) {
        return bind(content, attempts, closesAt, Duration.ofSeconds(FormalExamPolicy.RULES.durationSeconds()));
    }

    public static ResolvedAttemptPolicy bindAccommodation(ContentPolicy content, AttemptLimitPolicy attempts,
            Instant closesAt, Duration duration) {
        long base = FormalExamPolicy.RULES.durationSeconds();
        if (Arrays.stream(Code.values()).noneMatch(code ->
                Duration.ofSeconds((base * (100 + code.percentage()) + 99) / 100).equals(duration))) {
            throw new IllegalArgumentException("Invalid formal accommodation duration");
        }
        return bind(content, attempts, closesAt, duration);
    }

    private static ResolvedAttemptPolicy bind(ContentPolicy content, AttemptLimitPolicy attempts,
            Instant closesAt, Duration duration) {
        if (content == null || attempts == null || closesAt == null
                || content.sections() != SectionMode.IMPLICIT_FLAT || content.formMode() != FormMode.PRECOMPUTED
                || attempts.mode() != AttemptLimitMode.FIXED_COUNT || attempts.maximumAttempts() < 1
                || attempts.cooldown().getNano() != 0) {
            throw new IllegalArgumentException("Invalid formal assignment policy");
        }
        var rules = FormalExamPolicy.RULES;
        return new ResolvedAttemptPolicy(1, content,
                SelectionPolicy.from(QuestionSelection.Configuration.randomCount(rules.questionCount())),
                new QuestionOrderingPolicy(QuestionOrder.AUTHORED, 1),
                new AnswerOrderingPolicy(AnswerOrder.AUTHORED, 1), new DeliveryPolicy(rules.delivery()),
                new NavigationPolicy(rules.navigation(), new NavigationRules(1, rules.allowSkip(), rules.allowBacktrack())),
                new SubmissionPolicy(false, false, false, true, SubmissionMode.SINGLE_AND_ATOMIC_BATCH,
                        RetrySemantics.IDENTICAL_REPLAY_CHANGED_CONFLICT, FinalSubmitPayload.NONE,
                        UnansweredPolicy.NO_CREDIT_WITHOUT_ACCEPTANCE),
                new AnswerChangePolicy(AnswerChangeMode.LOCK_ON_ACCEPTANCE),
                new DisclosurePolicy(Arrays.stream(DisclosureCategory.values())
                        .map(category -> new DisclosureRule(category, ReleaseMoment.NEVER)).toList()),
                new HintPolicy(HintMode.DISABLED, HintSource.AUTHORED),
                new TimingPolicy(rules.timing(), duration, closesAt),
                new PausePolicy(rules.pause()), attempts,
                new AccessPolicy(rules.participant(), AccessValidation.SERVER_REVALIDATED_AT_START_AND_READ),
                new GradingPolicy(rules.grading(), ScoreUnits.EXACT_POINTS_WITH_INTEGER_BASIS_POINTS),
                new ReviewPolicy(ReviewAvailability.DISABLED, List.of(), ReviewWindow.WHILE_ACCOUNT_AND_RESULT_RETAINED),
                new ResultPolicy(false, rules.passBasisPoints(), ResultSelectionMode.NOT_CONFIGURED,
                        LeaderboardMode.DISABLED, CertificateMode.DISABLED),
                new AccessibilityPolicy(AccommodationMode.NOT_CONFIGURED),
                new IntegrityPolicy(FormEvidence.EXACT_PERSISTED_IDENTITIES_AND_ORDER,
                        EngineBinding.IMMUTABLE, VersionHandling.REJECT_UNKNOWN));
    }
}
