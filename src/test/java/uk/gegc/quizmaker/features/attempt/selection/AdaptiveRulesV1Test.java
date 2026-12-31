package uk.gegc.quizmaker.features.attempt.selection;

import org.assertj.core.api.ThrowableAssert;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveRulesV1;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveStrategy;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveStrategy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelectionException;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelectionException.Reason;
import uk.gegc.quizmaker.features.question.domain.model.DifficultyLevel;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveCoverage;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveStrategyConfig;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveStrategyConfig.*;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.*;

class AdaptiveRulesV1Test {
    private static final UUID ALGEBRA = id(1), GEOMETRY = id(2);
    private static final Reference REF = new Reference(id(3), id(4), id(5));
    private static final Requirement MEDIUM = new Requirement(ALGEBRA, 3, List.of());
    private static final AdaptiveStrategyConfig CLASSIC = rules(MEDIUM);
    private final AdaptiveStrategy strategy = new AdaptiveRulesV1();

    private static UUID id(int n) { return new UUID(0, n); }

    private static DifficultyLevel level(int grade) { return new DifficultyLevel(DifficultyLevel.V1, grade); }

    private static Candidate item(int n, int grade, UUID... topics) {
        // IDs run in the opposite order from the authored positions, which deliberately have gaps.
        return new Candidate(id(200 - n), n * 3, id(300 + n), id(400 + n), level(grade), Set.of(topics));
    }

    private static List<Candidate> pool(int count) {
        return IntStream.range(0, count).mapToObj(i -> item(i, 3, ALGEBRA)).toList();
    }

    private static AdaptiveStrategyConfig rules(Requirement rule) {
        return new AdaptiveStrategyConfig(1, rule, rule, rule, List.of(), null);
    }

    private static Accepted answer(int position, Candidate candidate, boolean hit) {
        return new Accepted(REF.attemptId(), id(500 + position), candidate.sourceItemId(), position, hit);
    }

    private static Input input(AdaptiveStrategyConfig config, List<Candidate> items, Set<UUID> excluded,
                               List<Accepted> answers) {
        return new Input(1, REF, config, new Bank(REF.quizRevisionId(), 1, items), excluded, answers);
    }

    private static Input classic(String bits) {
        var items = pool(21);
        var answers = IntStream.range(0, bits.length())
                .mapToObj(i -> answer(i, items.get(i), bits.charAt(i) == '1')).toList();
        return input(CLASSIC, items, Set.of(), answers);
    }

    private static void rejected(ThrowableAssert.ThrowingCallable call, Reason reason) {
        assertThatThrownBy(call).isInstanceOfSatisfying(QuestionSelectionException.class, failure -> {
            assertThat(failure.reason()).isEqualTo(reason);
            assertThat(failure).hasMessage("Question selection rejected: " + reason).hasNoCause();
        });
    }

    @Test
    void exactPathUsesLastAnswerAndPriorityBeforeAuthoredPositionRegardlessOfInputOrder() {
        var first = item(7, 3, ALGEBRA);
        var hard = item(6, 4, ALGEBRA);
        var easy = item(5, 2, ALGEBRA);
        var reserve = item(3, 1, ALGEBRA);
        var low = new Requirement(ALGEBRA, 2, List.of(1, 5));
        var config = new AdaptiveStrategyConfig(1, MEDIUM, new Requirement(ALGEBRA, 4, List.of()), low,
                List.of(id(401)), null);
        var bank = new ArrayList<>(List.of(item(0, 2, GEOMETRY), item(1, 2, ALGEBRA), item(2, 5, ALGEBRA),
                reserve, item(4, 2, ALGEBRA), easy, hard, first, item(8, 3, ALGEBRA), item(9, 1, ALGEBRA)));
        var excluded = Set.of(id(404));
        var accepted = List.of(answer(0, first, true), answer(1, hard, false), answer(2, easy, false));
        var path = List.of(first, hard, easy, reserve);
        var reasons = List.of(SelectionReason.FIRST, SelectionReason.AFTER_CORRECT,
                SelectionReason.AFTER_INCORRECT, SelectionReason.AFTER_INCORRECT);
        var random = new Random(569);
        for (int permutation = 0; permutation < 50; permutation++) {
            Collections.shuffle(bank, random);
            for (int i = 0; i < path.size(); i++) {
                var prefix = accepted.subList(0, i);
                var request = input(config, bank, excluded, prefix);
                var evidence = new Evidence(1, 1, REF, config.fingerprint(REF.quizRevisionId()),
                        prefix.stream().map(Accepted::responseId).toList());
                var expected = new Selected(evidence, path.get(i).sourceItemId(), reasons.get(i),
                        i == 3 ? 2 : path.get(i).difficulty().grade(), path.get(i).difficulty().grade());
                assertThat(strategy.decide(request)).isEqualTo(expected);
                assertThat(new AdaptiveRulesV1().decide(request)).isEqualTo(expected);
            }
        }
    }

    @Test
    void reservesMayBeNonAdjacentInEitherDirectionButNeverImplicitOrOffTopic() {
        var low = item(1, 1, ALGEBRA);
        var high = item(2, 5, ALGEBRA);
        var stock = List.of(item(0, 2, ALGEBRA), low, high, item(3, 3, GEOMETRY));
        for (var order : List.of(List.of(1, 5), List.of(5, 1))) {
            var config = rules(new Requirement(ALGEBRA, 3, order));
            var expected = order.get(0) == 1 ? low : high;
            var pick = (Selected) strategy.decide(input(config, stock, Set.of(), List.of()));
            assertThat(pick.sourceItemId()).isEqualTo(expected.sourceItemId());
            assertThat(pick.selectedGrade()).isEqualTo(order.get(0));
            var next = strategy.decide(input(config, stock, Set.of(), List.of(answer(0, expected, false))));
            assertThat(((Selected) next).selectedGrade()).isEqualTo(order.get(1));
        }
        assertThat(strategy.decide(input(CLASSIC, stock, Set.of(), List.of()))).isInstanceOf(NoEligibleItem.class);
        assertThat(strategy.decide(input(CLASSIC, List.of(), Set.of(), List.of()))).isInstanceOf(NoEligibleItem.class);
    }

    @Test
    void thresholdIsCumulativeAndTheFirstStopEndsThePathEvenWithExtraStock() {
        assertThat(strategy.decide(classic("1111"))).isInstanceOf(Selected.class);
        assertThat(strategy.decide(classic("11100"))).isInstanceOf(Selected.class);
        assertThat(strategy.decide(classic("111001111"))).isInstanceOf(Selected.class);
        for (String bits : List.of("11110", "11111", "1110011111", "0000" + "1".repeat(16))) {
            var stop = (Stopped) strategy.decide(classic(bits));
            assertThat(stop.reason()).isEqualTo(StopReason.MASTERY);
            assertThat(stop.evidence().acceptedResponseIds()).hasSize(bits.length());
            assertThat(strategy.decide(classic(bits))).isEqualTo(stop);
        }
        assertThat(strategy.decide(classic("0".repeat(19)))).isInstanceOf(Selected.class);
        var limit = (Stopped) strategy.decide(classic("0".repeat(8) + "1".repeat(12)));
        assertThat(limit.reason()).isEqualTo(StopReason.ITEM_LIMIT);
        assertThat(limit.evidence().acceptedResponseIds()).hasSize(20);
    }

    @ParameterizedTest
    @ValueSource(strings = {"111100", "111101", "11100111110", "000000000000000000000"})
    void rejectsHistoryBeyondTheFirstStopEvenIfTheFinalRatioWouldPermitContinuation(String bits) {
        rejected(() -> strategy.decide(classic(bits)), Reason.INVALID_INPUT);
    }

    @Test
    void everyGeneratedTrajectoryMatchesAnIndependentIntegerOracleUntilItsFirstStop() {
        var random = new Random(685);
        var pool = pool(20);
        for (int trial = 0; trial < 100; trial++) {
            var answers = new ArrayList<Accepted>();
            int correct = 0;
            while (true) {
                var result = strategy.decide(input(CLASSIC, pool, Set.of(), answers));
                int n = answers.size();
                if (n >= 5 && 5 * correct >= 4 * n) {
                    assertThat(((Stopped) result).reason()).isEqualTo(StopReason.MASTERY);
                    break;
                }
                if (n == 20) {
                    assertThat(((Stopped) result).reason()).isEqualTo(StopReason.ITEM_LIMIT);
                    break;
                }
                assertThat(((Selected) result).sourceItemId()).isEqualTo(pool.get(n).sourceItemId());
                boolean hit = random.nextInt(10) < trial % 11;
                if (hit) correct++;
                answers.add(answer(n, pool.get(n), hit));
            }
        }
    }

    @Test
    void shortageAfterFiveIsBlockedUnlessTheAcceptedPrefixHasAlreadyReachedMastery() {
        var request = input(CLASSIC, pool(5), Set.of(), classic("11100").accepted());
        var blocked = strategy.decide(request);
        assertThat(blocked).isInstanceOf(NoEligibleItem.class);
        assertThat(blocked.evidence().acceptedResponseIds()).hasSize(5);
        assertThat(strategy.decide(request)).isEqualTo(blocked);
        var finished = input(CLASSIC, pool(5), Set.of(), classic("11110").accepted());
        assertThat(strategy.decide(finished)).isInstanceOf(Stopped.class);
    }

    @Test
    void validOneAnswerStaircaseIsUnsupportedBeforeAnyV1Evaluation() {
        var stage = new Stage(new Requirement(null, 2, List.of()), null, null, 2);
        var v2 = new AdaptiveStrategyConfig(2, null, null, null, List.of(),
                new Staircase(List.of(stage), 2L, 2L));
        var easy = item(1, 2, ALGEBRA);
        var fingerprint = v2.fingerprint(REF.quizRevisionId());
        var request = input(v2, List.of(easy), Set.of(), List.of(answer(0, easy, true)));
        rejected(() -> strategy.decide(request), Reason.UNSUPPORTED_STRATEGY_VERSION);
        rejected(() -> strategy.decide(input(v2, List.of(), Set.of(), List.of())), Reason.UNSUPPORTED_STRATEGY_VERSION);
        rejected(() -> strategy.decide(input(v2, pool(21), Set.of(), classic("0".repeat(21)).accepted())),
                Reason.UNSUPPORTED_STRATEGY_VERSION);
        assertThat(v2.fingerprint(REF.quizRevisionId())).isEqualTo(fingerprint);
    }

    @Test
    void realFlatRevisionCountsEachSourceOnceAcrossOccurrencesAndOverlappingTopics() {
        var items = new ArrayList<QuizRevision.Item>();
        for (var candidate : pool(20)) {
            var q = new QuestionRevision(candidate.questionRevisionId(), candidate.questionId(), 1,
                    QuestionType.TRUE_FALSE, level(3).legacyProjection(), "Private prompt", "{\"answer\":true}",
                    null, null, null, null, Instant.EPOCH, List.of(), level(3), Set.of(ALGEBRA, GEOMETRY));
            items.add(new QuizRevision.Item(candidate.sourceItemId(), candidate.authoredPosition(), q));
        }
        items.add(0, new QuizRevision.Item(id(999), 200, items.get(0).question()));
        var revision = new QuizRevision(REF.quizRevisionId(), id(8), id(9), 1, "Quiz", null, Instant.EPOCH, items);
        var other = new Requirement(GEOMETRY, 3, List.of());
        var config = new AdaptiveStrategyConfig(1, MEDIUM, other, other, List.of(), null);
        var bank = Bank.fromRevision(revision);
        assertThat(bank.candidates()).hasSize(20);
        assertThat(AdaptiveCoverage.evaluate(revision, config, Set.of()).sufficient()).isTrue();
        assertThat(AdaptiveCoverage.evaluate(revision, config, Set.of(id(419))).sufficient()).isFalse();
        for (int n = 0; n <= 20; n++) {
            var request = new Input(1, REF, config, bank, Set.of(), classic("0".repeat(n)).accepted());
            var result = strategy.decide(request);
            if (n == 20) assertThat(((Stopped) result).reason()).isEqualTo(StopReason.ITEM_LIMIT);
            else assertThat(((Selected) result).sourceItemId()).isEqualTo(id(200 - n));
        }
    }

    @Test
    void duplicateAndAmbiguousMetadataCannotBeHiddenByExclusionsOrAnEarlierMatch() {
        var c = item(0, 3, ALGEBRA);
        for (var duplicate : List.of(c,
                new Candidate(c.sourceItemId(), 2, id(11), id(12), level(3), Set.of()),
                new Candidate(id(10), 2, c.questionId(), id(12), level(3), Set.of()),
                new Candidate(id(10), 2, id(11), c.questionRevisionId(), level(3), Set.of()))) {
            rejected(() -> input(CLASSIC, List.of(c, duplicate), Set.of(c.questionRevisionId()), List.of()),
                    Reason.DUPLICATE_ITEM);
        }
        var tie = new Candidate(id(10), c.authoredPosition(), id(11), id(12), level(3), Set.of());
        rejected(() -> input(CLASSIC, List.of(c, tie), Set.of(), List.of()), Reason.DUPLICATE_POSITION);
        var missing = new Candidate(id(10), 2, id(11), id(12), null, Set.of(ALGEBRA));
        var pool = List.of(c, missing);
        rejected(() -> strategy.decide(input(CLASSIC, pool, Set.of(), List.of())), Reason.INVALID_ITEM);
        assertThat(strategy.decide(input(CLASSIC, pool, Set.of(id(12)), List.of()))).isInstanceOf(Selected.class);
    }

    @Test
    void invalidBindingsUnknownVersionsAndMissingFactsDoNotImplyDefaults() {
        var bank = classic("").bank();
        rejected(() -> strategy.decide(null), Reason.INVALID_INPUT);
        rejected(() -> new Input(99, REF, CLASSIC, bank, Set.of(), List.of()), Reason.UNSUPPORTED_VERSION);
        rejected(() -> new Bank(REF.quizRevisionId(), 4, pool(1)), Reason.UNSUPPORTED_REVISION_VERSION);
        rejected(() -> new Input(1, REF, CLASSIC, new Bank(id(33), 1, pool(1)), Set.of(), List.of()),
                Reason.REVISION_MISMATCH);
        rejected(() -> input(null, pool(2), Set.of(), List.of()), Reason.INVALID_INPUT);
        rejected(() -> input(CLASSIC, pool(2), null, List.of()), Reason.INVALID_INPUT);
        rejected(() -> input(CLASSIC, pool(2), Set.of(), null), Reason.INVALID_INPUT);
        rejected(() -> input(CLASSIC, Arrays.asList(item(0, 3), null), Set.of(), List.of()), Reason.INVALID_ITEM);
        rejected(() -> new Accepted(REF.attemptId(), id(500), id(200), 0, null), Reason.INVALID_INPUT);
        rejected(() -> strategy.decide(input(CLASSIC, pool(2), Set.of(id(200)), List.of())), Reason.UNKNOWN_ITEM);
        var bad = new AdaptiveStrategyConfig(1, MEDIUM, MEDIUM, MEDIUM, List.of(id(300)), null);
        rejected(() -> strategy.decide(input(bad, pool(2), Set.of(), List.of())), Reason.UNKNOWN_ITEM);
    }

    @Test
    void prefixMustBeOrderedUniqueAndPossibleForThisAttemptAndExactBank() {
        var first = classic("1").accepted().get(0);
        for (var invalid : List.of(
                new Accepted(id(20), id(501), id(199), 1, false),
                new Accepted(REF.attemptId(), first.responseId(), id(199), 1, false),
                new Accepted(REF.attemptId(), id(501), first.sourceItemId(), 1, false),
                new Accepted(REF.attemptId(), id(501), id(199), 2, false),
                new Accepted(REF.attemptId(), id(501), id(198), 1, false),
                new Accepted(REF.attemptId(), id(501), id(999), 1, false))) {
            rejected(() -> strategy.decide(input(CLASSIC, pool(3), Set.of(), List.of(first, invalid))),
                    Reason.INVALID_INPUT);
        }
        rejected(() -> strategy.decide(input(CLASSIC, pool(3), Set.of(id(400)), List.of(first))), Reason.INVALID_INPUT);
        rejected(() -> strategy.decide(input(CLASSIC, pool(1), Set.of(), classic("11").accepted())), Reason.INVALID_INPUT);
    }

    @Test
    void defensiveCopiesAndDiagnosticsProtectBankHistoryAndDecision() {
        var topics = new HashSet<>(Set.of(ALGEBRA));
        var c = new Candidate(id(200), 0, id(300), id(400), level(3), topics);
        var stock = new ArrayList<>(List.of(c, item(1, 3, ALGEBRA), item(2, 3, ALGEBRA)));
        var history = new ArrayList<>(List.of(answer(0, c, true)));
        var excluded = new HashSet<>(Set.of(id(401)));
        var request = input(CLASSIC, stock, excluded, history);
        topics.clear();
        stock.clear();
        history.clear();
        excluded.clear();
        var picked = (Selected) strategy.decide(request);
        assertThat(picked.sourceItemId()).isEqualTo(id(198));
        assertThatThrownBy(() -> request.bank().candidates().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> request.accepted().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> picked.evidence().acceptedResponseIds().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(request.toString() + request.bank() + c + request.accepted() + request.reference()
                + picked + picked.evidence() + strategy.decide(classic("11111"))
                + strategy.decide(input(CLASSIC, List.of(), Set.of(), List.of())))
                .doesNotContain("00000000-", "true", "false", "MASTERY", "AFTER_CORRECT",
                        picked.evidence().configurationFingerprint());
    }
}
