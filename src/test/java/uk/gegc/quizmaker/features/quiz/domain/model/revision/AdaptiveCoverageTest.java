package uk.gegc.quizmaker.features.quiz.domain.model.revision;

import org.junit.jupiter.api.Test;
import uk.gegc.quizmaker.features.question.domain.model.DifficultyLevel;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveStrategyConfig.*;

import java.time.Instant;
import java.util.*;

import static org.assertj.core.api.Assertions.*;

class AdaptiveCoverageTest {
    private static UUID id(int i) { return new UUID(0, i); }
    private static final UUID A = id(11), B = id(12);
    private static final Requirement EASY = new Requirement(A, 2, List.of());
    private static final Stage MEDIUM = new Stage(new Requirement(null, 3, List.of()), 4, null, 3);
    private static final Stage HARD = new Stage(new Requirement(B, 4, List.of()), null, null, 5);
    private final List<QuizRevision.Item> items = new ArrayList<>();

    private void add(int number, int grade, UUID... topics) {
        var level = new DifficultyLevel(DifficultyLevel.V1, grade);
        for (int i = 0; i < number; i++) {
            int n = items.size();
            var q = new QuestionRevision(id(100 + n), id(200 + n), 1, QuestionType.TRUE_FALSE, level.legacyProjection(),
                    "Test item", "{\"answer\":true}", null, null, null, null, Instant.EPOCH, List.of(), level, Set.of(topics));
            items.add(new QuizRevision.Item(id(300 + n), n, q));
        }
    }

    private QuizRevision revision() {
        return new QuizRevision(id(1), id(2), id(3), 1, "Bank", null, Instant.EPOCH, items);
    }

    private AdaptiveCoverage check(AdaptiveStrategyConfig config) {
        return AdaptiveCoverage.evaluate(revision(), config, Set.of());
    }

    private AdaptiveStrategyConfig classic(Requirement rule) {
        return new AdaptiveStrategyConfig(1, rule, rule, rule, List.of(), null);
    }

    private AdaptiveStrategyConfig stages(Long pass, Long stop, Stage... stages) {
        return new AdaptiveStrategyConfig(2, null, null, null, List.of(), new Staircase(List.of(stages), pass, stop));
    }

    private Progress answers(AdaptiveStrategyConfig config, String pattern) {
        var p = Progress.START;
        for (char answer : pattern.toCharArray()) {
            assertThat(p.stopped()).isFalse();
            p = config.advance(p, answer == '1');
        }
        return p;
    }

    @Test void shortSuccessDoesNotExcuseAnyLongerPathOrDuplicate() {
        add(5, 2, A);
        var rules = classic(EASY);
        assertThat(check(rules).gap().position()).isEqualTo(6);
        add(14, 2, A);
        items.add(new QuizRevision.Item(id(999), items.size(), items.get(0).question()));
        assertThat(check(rules).eligibleTotal()).isEqualTo(19);
        assertThat(check(rules).sufficient()).isFalse();
        add(1, 2, A);
        assertThat(check(rules).sufficient()).isTrue();
        assertThat(AdaptiveCoverage.evaluate(revision(), rules, Set.of(id(100))).sufficient()).isFalse();
        assertThatThrownBy(() -> AdaptiveCoverage.evaluate(revision(), rules, Set.of(id(9999))))
                .isInstanceOf(PublicationException.class);
    }

    @Test void masteryStartsAtFiveAndHardLimitIsIndependentOfMastery() {
        var rules = classic(EASY);
        assertThat(answers(rules, "1111").stopped()).isFalse();
        assertThat(answers(rules, "11110").stopped()).isTrue();
        assertThat(answers(rules, "11100").stopped()).isFalse();
        assertThat(answers(rules, "0011111111").stopped()).isTrue();
        assertThat(answers(rules, "0".repeat(19)).stopped()).isFalse();
        assertThat(answers(rules, "0".repeat(20)).stopped()).isTrue();
        var medium = new Requirement(A, 3, List.of());
        var fork = new AdaptiveStrategyConfig(1, EASY, medium, HARD.requirement(), List.of(), null);
        assertThat(fork.required(answers(fork, "01"))).isEqualTo(medium);
        assertThat(fork.required(answers(fork, "10"))).isEqualTo(HARD.requirement());
    }

    @Test void reservesFollowActualExhaustionAndAuthorOrderEvenAcrossNonAdjacentGrades() {
        add(19, 5, B, A);
        add(1, 1, A);
        var next = new Requirement(B, 5, List.of());
        var safe = new Requirement(A, 2, List.of(1, 5));
        var unsafe = new Requirement(A, 2, List.of(5, 1));
        assertThat(check(new AdaptiveStrategyConfig(1, safe, next, next, List.of(), null)).sufficient()).isTrue();
        assertThat(check(new AdaptiveStrategyConfig(1, unsafe, next, next, List.of(), null)).gap().position()).isEqualTo(20);
        assertThat(check(classic(EASY)).gap().position()).isOne();
        add(1, 2, A);
        assertThat(check(new AdaptiveStrategyConfig(1, unsafe, next, next, List.of(), null)).sufficient()).isTrue();
    }

    @Test void everyOverlappingTieMustWorkEvenWhenTotalAndPerTopicCountsLookSufficient() {
        add(1, 2, A);
        add(1, 2, A, B);
        add(18, 2, B);
        var next = new Requirement(B, 2, List.of());
        var result = check(new AdaptiveStrategyConfig(1, EASY, next, next, List.of(), null));
        assertThat(result.eligibleTotal()).isEqualTo(20);
        assertThat(result.gap()).isEqualTo(new AdaptiveCoverage.Gap(20, B, 2, List.of()));
    }

    @Test void missesDoNotResetHitsAndPromotionWinsOnTheTenthAnswer() {
        var first = new Stage(EASY, 4, 10, 2);
        var exam = stages(30L, null, first, MEDIUM, HARD);
        var boundary = answers(exam, "1010100001");
        assertThat(boundary.stopped()).isFalse();
        assertThat(boundary.stage()).isOne();
        assertThat(boundary.correct()).isZero();
        assertThat(boundary.points()).isEqualTo(8);
        assertThat(answers(exam, "1010100000").stopped()).isTrue();
        var pass = answers(exam, "1111111111");
        assertThat(pass.points()).isEqualTo(30);
        assertThat(pass.stopped()).isFalse();
        assertThat(answers(exam, "1".repeat(20)).points()).isEqualTo(80);
        var early = stages(30L, 29L, first, MEDIUM, HARD);
        assertThat(answers(early, "1111111111").stopped()).isTrue();
        assertThat(answers(stages(null, 2L, first, MEDIUM, HARD), "1").stopped()).isTrue();
        assertThat(answers(stages(null, null, first, MEDIUM, HARD), "1".repeat(20)).stopped()).isTrue();
    }

    @Test void scoreStopRequiresTheCrossingAnswerBeforeAnyEarlierStop() {
        var first = new Stage(EASY, 2, 3, 2);
        var staircase = stages(null, 8L, first, HARD).staircase();
        assertThat(staircase.reachesScoreStop(List.of(true, false, true))).isFalse();
        assertThat(staircase.reachesScoreStop(List.of(true, false, true, true))).isTrue();
        assertThat(staircase.reachesScoreStop(List.of(true, false, true, true, false))).isFalse();
        assertThat(staircase.reachesScoreStop(List.of(false, false, true, true, true))).isFalse();
        assertThat(stages(8L, null, first, HARD).staircase().reachesScoreStop(List.of(true, true, true))).isFalse();
    }

    @Test void continuationHonorsTheFirstStopAndIgnoresThePassMark() {
        var first = new Stage(EASY, 2, 3, 2);
        var staircase = stages(4L, 8L, first, HARD).staircase();
        assertThat(staircase.canContinue(List.of())).isTrue();
        assertThat(staircase.canContinue(List.of(true, false, true))).isTrue();
        assertThat(staircase.canContinue(List.of(true, false, true, true))).isFalse();
        assertThat(staircase.canContinue(List.of(true, false, true, true, false))).isFalse();
        assertThat(staircase.canContinue(List.of(false, false, true))).isFalse();

        var unlimitedScore = stages(null, null, HARD).staircase();
        assertThat(unlimitedScore.canContinue(Collections.nCopies(19, true))).isTrue();
        assertThat(unlimitedScore.canContinue(Collections.nCopies(20, true))).isFalse();
    }

    @Test void exactWorstCaseSupplyIncludesDelayedAdvancementAndStageLimits() {
        add(10, 2, A);
        add(16, 3);
        add(11, 4, B);
        var exam = stages(30L, null, new Stage(EASY, 4, 10, 2), MEDIUM, HARD);
        assertThat(check(exam).gap().position()).isEqualTo(20);
        add(1, 4, B);
        assertThat(check(exam).sufficient()).isTrue();
        assertThat(check(exam).requiredMinimum()).isEqualTo(10);
        assertThat(check(exam).maximumItems()).isEqualTo(20);
        var unlimited = stages(80L, null, new Stage(EASY, 4, null, 2), MEDIUM, HARD);
        assertThat(check(unlimited).gap().position()).isEqualTo(11);
        add(10, 2, A);
        assertThat(check(unlimited).sufficient()).isTrue();
        var topic = new Requirement(A, null, List.of());
        assertThat(check(stages(null, null, new Stage(topic, null, 3, 1))).maximumItems()).isEqualTo(3);
    }

    @Test void rejectConflictingOrImpossibleRulesAndHandleLargeScoresExactly() {
        var first = new Stage(EASY, 4, 10, 2);
        for (Runnable invalid : List.<Runnable>of(
                () -> stages(81L, null, first, MEDIUM, HARD), () -> stages(31L, 30L, first, MEDIUM, HARD),
                () -> new Stage(EASY, 4, 3, 1), () -> new Stage(EASY, null, null, 0),
                () -> new Requirement(null, null, List.of()), () -> new Requirement(A, null, List.of(3)),
                () -> new Requirement(A, 2, List.of(2)), () -> new Requirement(A, 2, List.of(3, 3)),
                () -> stages(null, null, MEDIUM), () -> stages(null, null, HARD, HARD),
                () -> stages(1L, null, new Stage(EASY, 20, null, 1), HARD),
                () -> new AdaptiveStrategyConfig(1, EASY, EASY, EASY, List.of(A, A), null),
                () -> new AdaptiveStrategyConfig(2, EASY, null, null, List.of(), new Staircase(List.of(HARD), 2L, null)),
                () -> new AdaptiveStrategyConfig(3, EASY, EASY, EASY, List.of(), null)))
            assertThatThrownBy(invalid::run).isInstanceOf(PublicationException.class);
        var large = stages(20L * Integer.MAX_VALUE, null, new Stage(EASY, null, null, Integer.MAX_VALUE));
        assertThat(answers(large, "1".repeat(20)).points()).isEqualTo(20L * Integer.MAX_VALUE);
    }

    @Test void canonicalIdentityBindsRulesAndRevisionButIgnoresExclusionOrder() {
        var config = new AdaptiveStrategyConfig(1, EASY, EASY, EASY, List.of(A, B), null);
        assertThat(config.fingerprint(id(1))).isEqualTo("26fc76911beca203d9fd85f4a1840661de963d0c204d753a065abd8286fcde72");
        assertThat(config.fingerprint(id(1))).isEqualTo(
                new AdaptiveStrategyConfig(1, EASY, EASY, EASY, List.of(B, A), null).fingerprint(id(1)))
                .isNotEqualTo(config.fingerprint(id(2)));
        assertThat(classic(new Requirement(A, 2, List.of(5, 1))).fingerprint(A))
                .isNotEqualTo(classic(new Requirement(A, 2, List.of(1, 5))).fingerprint(A));
        assertThat(stages(30L, 40L, HARD).fingerprint(A)).isNotEqualTo(stages(30L, null, HARD).fingerprint(A));
    }
}
