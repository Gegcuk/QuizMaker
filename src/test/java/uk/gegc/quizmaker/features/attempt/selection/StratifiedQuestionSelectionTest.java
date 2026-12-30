package uk.gegc.quizmaker.features.attempt.selection;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.PolicyValidationException;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.StratifiedQuotas;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.StratifiedQuotas.Bucket;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.StratifiedQuotas.Share;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.AtomicGroup;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.Configuration;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.Input;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.Item;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.SeedMaterial;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.SelectionContext;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelectionException;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.RandomQuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StratifiedQuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StratifiedQuestionSelection.Allocation;
import uk.gegc.quizmaker.features.attempt.infra.selection.SelectionEvidenceJson;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelectionException.Reason.INSUFFICIENT_CANDIDATES;
import static uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelectionException.Reason.SEARCH_LIMIT;
import static uk.gegc.quizmaker.features.attempt.domain.model.policy.PolicyValidationException.Reason.INVALID_VALUE;

class StratifiedQuestionSelectionTest {
    private static final Bucket JAVA = new Bucket(id(100), null);
    private static final Bucket SPRING = new Bucket(id(200), null);
    private static final Bucket EASY = new Bucket(null, 2);
    private static final Bucket MEDIUM = new Bucket(null, 3);
    private static final Bucket HARD = new Bucket(null, 4);
    private static final SeedMaterial SEED = new SeedMaterial(7, new byte[32]);

    @Test void overlappingTopicsFillOnlyOnePlaceAndUseTheFeasibleAssignmentInEitherDirection() {
        for (var dedicated : List.of(JAVA, SPRING)) {
            var other = dedicated.equals(JAVA) ? SPRING : JAVA;
            var bank = new ArrayList<Item>();
            IntStream.rangeClosed(1, 5).forEach(i -> bank.add(item(i, null, dedicated.topicId())));
            IntStream.rangeClosed(6, 9).forEach(i -> bank.add(item(i, null, other.topicId())));
            bank.add(item(10, null, JAVA.topicId(), SPRING.topicId()));
            var config = config(10, new Share(SPRING, 5_000), new Share(JAVA, 5_000));
            var actual = RandomQuestionSelection.select(input(config, bank, List.of()), SEED);
            assertThat(actual.itemIds()).hasSize(10).doesNotHaveDuplicates();
            assertThat(actual.evidence().allocation()).contains(new Allocation(id(10), other));
            Collections.reverse(bank);
            assertThat(RandomQuestionSelection.select(input(config, bank, List.of()), SEED)).isEqualTo(actual);
            assertThat(SelectionEvidenceJson.decode(SelectionEvidenceJson.encode(actual.evidence())))
                    .isEqualTo(actual.evidence());
        }
    }

    @Test void largestRemaindersPreserveTheTotalAndBreakEqualTiesByCanonicalBucketOrder() {
        var bank = List.of(item(1, 2), item(2, 2), item(3, 2), item(4, 2), item(5, 3), item(6, 3), item(7, 4));
        var seven = config(7, new Share(HARD, 2_000), new Share(EASY, 5_000), new Share(MEDIUM, 3_000));
        var allocation = RandomQuestionSelection.select(input(seven, bank, List.of()), SEED).evidence().allocation();
        assertThat(allocation.stream().filter(place -> place.bucket().equals(EASY))).hasSize(4);
        assertThat(allocation.stream().filter(place -> place.bucket().equals(MEDIUM))).hasSize(2);
        assertThat(allocation.stream().filter(place -> place.bucket().equals(HARD))).hasSize(1);

        var one = config(1, new Share(MEDIUM, 5_000), new Share(EASY, 5_000));
        assertThat(RandomQuestionSelection.select(input(one, bank, List.of()), SEED).evidence().allocation())
                .allSatisfy(place -> assertThat(place.bucket()).isEqualTo(EASY)).hasSize(1);
    }

    @Test void selectionFindsAWholeCaseOrLeavesItOutWithoutInventingDifficulty() {
        var bank = List.of(item(1, 2), item(2, 3), item(3, 4), item(4, null));
        var atomic = List.of(new AtomicGroup(1, List.of(id(1), id(2))));
        var caseOnly = config(2, new Share(EASY, 5_000), new Share(MEDIUM, 5_000));
        assertThat(RandomQuestionSelection.select(input(caseOnly, bank, atomic), SEED).itemIds())
                .containsExactly(id(1), id(2));
        var outsideCase = config(1, new Share(HARD, 10_000));
        assertThat(RandomQuestionSelection.select(input(outsideCase, bank, atomic), SEED).itemIds())
                .containsExactly(id(3));
        var wouldSplitCase = config(2, new Share(EASY, 5_000), new Share(HARD, 5_000));
        assertThatThrownBy(() -> RandomQuestionSelection.select(input(wouldSplitCase, bank, atomic), SEED))
                .isInstanceOfSatisfying(QuestionSelectionException.class, e -> assertThat(e.reason()).isEqualTo(INSUFFICIENT_CANDIDATES));
    }

    @Test void jointBucketsRequireBothDimensionsAndInvalidSharesAreRejected() {
        var javaEasy = new Bucket(JAVA.topicId(), 2);
        var springHard = new Bucket(SPRING.topicId(), 4);
        var config = config(2, new Share(javaEasy, 5_000), new Share(springHard, 5_000));
        var bank = List.of(item(1, 2, JAVA.topicId(), SPRING.topicId()), item(2, 4, JAVA.topicId(), SPRING.topicId()),
                item(3, 4, JAVA.topicId()), item(4, 2, SPRING.topicId()));
        assertThat(RandomQuestionSelection.select(input(config, bank, List.of()), SEED).itemIds())
                .containsExactly(id(1), id(2));
        assertThatThrownBy(() -> config(2, new Share(javaEasy, 5_000), new Share(javaEasy, 5_000)))
                .isInstanceOfSatisfying(PolicyValidationException.class, e -> assertThat(e.reason()).isEqualTo(INVALID_VALUE));
    }

    @Test void aSplitInTheFirstMatchingIsReplacedWithACompleteCase() {
        var bank = List.of(item(1, 2), item(2, 2), item(3, 2), item(4, 2));
        var first = RandomQuestionSelection.select(input(Configuration.randomCount(2), bank, List.of()), SEED).itemIds();
        var other = bank.stream().map(Item::id).filter(id -> !first.contains(id)).findFirst().orElseThrow();
        var group = new AtomicGroup(1, List.of(first.get(0), other));
        var config = config(2, new Share(EASY, 10_000));
        assertThat(RandomQuestionSelection.select(input(config, bank, List.of(group)), SEED).itemIds())
                .containsExactlyInAnyOrderElementsOf(group.itemIds());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void oddSizeAmongLargeAtomicPairsIsRejectedBeforeMatching(boolean mixed) {
        var bank = IntStream.rangeClosed(1, 96).mapToObj(i -> item(i, mixed ? 2 + i % 2 : 2)).toList();
        var cases = IntStream.range(0, 48).mapToObj(i -> new AtomicGroup(1, List.of(id(2 * i + 1), id(2 * i + 2)))).toList();
        var config = mixed ? config(47, new Share(EASY, 5_000), new Share(MEDIUM, 5_000))
                : config(47, new Share(EASY, 10_000));
        assertImpossibleQuickly(input(config, bank, cases));
    }

    @Test void attainableSizeCanStillHaveAnImpossibleDifficultyComposition() {
        var bank = IntStream.rangeClosed(1, 96).mapToObj(i -> item(i, i % 2 == 1 ? 2 : 3)).toList();
        var cases = IntStream.range(0, 48).mapToObj(i -> new AtomicGroup(1, List.of(id(2 * i + 1), id(2 * i + 2)))).toList();
        assertImpossibleQuickly(input(config(48, new Share(EASY, 6_000), new Share(MEDIUM, 4_000)), bank, cases));
        assertThat(RandomQuestionSelection.select(input(config(48, new Share(EASY, 5_000),
                new Share(MEDIUM, 5_000)), bank, cases), SEED).itemIds()).hasSize(48);
    }

    @ParameterizedTest
    @ValueSource(ints = {12, 20})
    void publishedHomogeneousPairsFitFiveIndependentQuotasAcrossSeeds(int pairsPerGrade) {
        int perGrade = pairsPerGrade * 2;
        var bank = IntStream.range(0, 5 * perGrade).mapToObj(i -> item(i + 1, 1 + i / perGrade)).toList();
        assertPublishedPairsAcrossSeeds(bank, pairsPerGrade);
    }

    @ParameterizedTest
    @ValueSource(ints = {12, 20})
    void publishedCycleOfMixedDifficultyPairsFitsFiveCoupledQuotasAcrossSeeds(int pairsPerType) {
        var bank = IntStream.range(0, 10 * pairsPerType).mapToObj(i -> item(i + 1, 1 + (i / 2 + i % 2) % 5)).toList();
        assertPublishedPairsAcrossSeeds(bank, pairsPerType);
    }

    private static void assertPublishedPairsAcrossSeeds(List<Item> bank, int expectedPerGrade) {
        var cases = IntStream.range(0, bank.size() / 2).mapToObj(i ->
                new AtomicGroup(1, List.of(id(2 * i + 1), id(2 * i + 2)))).toList();
        var shares = IntStream.rangeClosed(1, 5).mapToObj(grade -> new Share(new Bucket(null, grade), 2_000))
                .toArray(Share[]::new);
        var input = input(config(bank.size() / 2, shares), bank, cases);
        StratifiedQuestionSelection.requireFeasible(input);
        var forms = new HashSet<List<UUID>>();
        for (int seed = 0; seed < 12; seed++) {
            var material = new byte[32];
            new Random(seed).nextBytes(material);
            var seedMaterial = new SeedMaterial(1, material);
            var result = RandomQuestionSelection.select(input, seedMaterial);
            assertThat(RandomQuestionSelection.select(input, seedMaterial)).isEqualTo(result);
            forms.add(result.itemIds());
            assertThat(result.evidence().random().candidateCount()).isEqualTo(bank.size());
            assertThat(result.evidence().matchesAllocation(bank)).isTrue();
            for (var share : shares) {
                assertThat(result.evidence().allocation().stream().filter(place -> place.bucket().equals(share.bucket())))
                        .hasSize(expectedPerGrade);
            }
            var selected = new HashSet<>(result.itemIds());
            assertThat(cases).allSatisfy(group -> assertThat(selected.contains(group.itemIds().get(0)))
                    .isEqualTo(selected.contains(group.itemIds().get(1))));
        }
        assertThat(forms.size()).isGreaterThan(1);
    }

    @Test void aFullDifficultyBucketDoesNotConsumeTheBudgetForOtherBuckets() {
        var bank = IntStream.rangeClosed(1, 2_000).mapToObj(i -> item(i, i <= 1_500 ? 2 : 3)).toList();
        var input = input(config(1_000, new Share(EASY, 5_000), new Share(MEDIUM, 5_000)), bank, List.of());
        var selected = RandomQuestionSelection.select(input, SEED);
        assertThat(selected.itemIds()).hasSize(1_000);
        assertThat(selected.evidence().matchesAllocation(bank)).isTrue();
    }

    @Test void mixedCaseSizesDoNotTreatAnEvenTargetAsAttainable() {
        var bank = IntStream.rangeClosed(1, 160).mapToObj(i -> item(i, 2)).toList();
        var cases = new ArrayList<AtomicGroup>();
        for (int offset = 0; offset < bank.size(); offset += 8) {
            cases.add(new AtomicGroup(1, List.of(id(offset + 1), id(offset + 2), id(offset + 3))));
            cases.add(new AtomicGroup(1, IntStream.rangeClosed(offset + 4, offset + 8)
                    .mapToObj(StratifiedQuestionSelectionTest::id).toList()));
        }
        assertImpossibleQuickly(input(config(4, new Share(EASY, 10_000)), bank, cases));
    }

    @Test void boundedWorkIsDistinctFromAnImpossibleQuota() {
        var shares = IntStream.rangeClosed(1, 1_000)
                .mapToObj(i -> new Share(new Bucket(id(10_000 + i), null), 10)).toList();
        var bank = IntStream.rangeClosed(1, 1_000).mapToObj(i -> item(i, 2, id(10_000 + i))).toList();
        var input = input(Configuration.stratified(1_000, new StratifiedQuotas(1, id(604), shares)), bank, List.of());
        assertThatThrownBy(() -> StratifiedQuestionSelection.requireFeasible(input))
                .isInstanceOfSatisfying(QuestionSelectionException.class, e -> assertThat(e.reason()).isEqualTo(SEARCH_LIMIT));
        assertThatThrownBy(() -> RandomQuestionSelection.select(input, SEED))
                .isInstanceOfSatisfying(QuestionSelectionException.class, e -> assertThat(e.reason()).isEqualTo(SEARCH_LIMIT));
    }

    private static void assertImpossibleQuickly(Input input) {
        assertTimeout(Duration.ofSeconds(2), () -> {
            assertThatThrownBy(() -> StratifiedQuestionSelection.requireFeasible(input))
                    .isInstanceOfSatisfying(QuestionSelectionException.class,
                            e -> assertThat(e.reason()).isEqualTo(INSUFFICIENT_CANDIDATES));
            assertThatThrownBy(() -> RandomQuestionSelection.select(input, SEED))
                    .isInstanceOfSatisfying(QuestionSelectionException.class,
                            e -> assertThat(e.reason()).isEqualTo(INSUFFICIENT_CANDIDATES));
        });
    }

    private static Configuration config(int total, Share... shares) {
        return Configuration.stratified(total, new StratifiedQuotas(1, id(604), List.of(shares)));
    }

    private static Input input(Configuration config, List<Item> bank, List<AtomicGroup> cases) {
        return new Input(1, id(300), 1, config, bank, cases, new SelectionContext(1, id(400)));
    }

    private static Item item(int id, Integer grade, UUID... topics) { return new Item(id(id), id, grade, Set.of(topics)); }

    private static UUID id(int value) { return new UUID(0, value); }
}
