package uk.gegc.quizmaker.features.question.contract;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion;
import uk.gegc.quizmaker.features.question.domain.model.contract.QuestionContractBinding;
import uk.gegc.quizmaker.features.question.domain.model.contract.RubricContract;
import uk.gegc.quizmaker.features.question.domain.model.contract.RubricContract.Criterion;
import uk.gegc.quizmaker.features.question.domain.model.contract.RubricContract.Level;
import uk.gegc.quizmaker.features.question.domain.model.contract.RubricValidationException;
import uk.gegc.quizmaker.features.question.domain.model.contract.RubricValidationException.Reason;
import uk.gegc.quizmaker.features.question.infra.contract.RubricContractJson;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static uk.gegc.quizmaker.features.question.application.contract.v1.SupportedQuestionContracts.OPEN_RESPONSE;
import static uk.gegc.quizmaker.features.question.application.contract.v1.SupportedQuestionContracts.OPEN_SCORING;
import static uk.gegc.quizmaker.features.question.domain.model.contract.RubricContract.Unit.QUESTION_MAX_BASIS_POINTS;
import static uk.gegc.quizmaker.features.question.domain.model.contract.RubricValidationException.Reason.*;

class RubricContractTest {
    private static final String CANONICAL_V1 = """
            {"criteria":[
            {"id":"00000000-0000-0000-0000-000000000001","levels":[
            {"awardBasisPoints":3500,"id":"00000000-0000-0000-0000-000000000010"},
            {"awardBasisPoints":6000,"id":"80000000-0000-0000-0000-000000000011"}],"weightBasisPoints":6000},
            {"id":"80000000-0000-0000-0000-000000000002","levels":[
            {"awardBasisPoints":0,"id":"00000000-0000-0000-0000-000000000012"},
            {"awardBasisPoints":4000,"id":"00000000-0000-0000-0000-000000000013"}],"weightBasisPoints":4000}],
            "response":{"id":"question.open.response","version":1},"unit":"QUESTION_MAX_BASIS_POINTS","version":1}
            """.lines().map(String::strip).collect(Collectors.joining());
    private static final String FINGERPRINT_V1 = "ace944c25ac4a2a670ed33b4033972aa23cf6feabc8e23bb018b431aeee1ae82";

    @Test
    void readsV1GoldenFixtureWithTheOriginalWeightsAwardsAndBinding() {
        var rubric = RubricContractJson.decode(CANONICAL_V1);

        assertEquals(List.of(arguments(), sources()), rubric.criteria());
        assertEquals(1, rubric.version());
        assertEquals(QUESTION_MAX_BASIS_POINTS, rubric.unit());
        assertEquals(OPEN_RESPONSE, rubric.response());
        assertEquals(CANONICAL_V1, RubricContractJson.encode(rubric));
        assertEquals(FINGERPRINT_V1, RubricContractJson.fingerprint(rubric));
        RubricContract.validateBinding(rubricBinding(OPEN_RESPONSE), Optional.of(rubric));
    }

    @Test
    void inputOrderAndLaterListChangesCannotChangeRubricIdentity() {
        var rnd = new Random(559);
        for (int i = 0; i < 32; i++) {
            var levels = new ArrayList<>(arguments().levels());
            Collections.shuffle(levels, rnd);
            var argumentCriterion = new Criterion(arguments().id(), 6000, levels);
            var criteria = new ArrayList<>(List.of(sources(), argumentCriterion));
            Collections.shuffle(criteria, rnd);
            var rubric = rubric(criteria);

            levels.clear();
            criteria.clear();
            assertEquals(FINGERPRINT_V1, RubricContractJson.fingerprint(rubric));
            assertThrows(UnsupportedOperationException.class, () -> rubric.criteria().clear());
            assertThrows(UnsupportedOperationException.class, () -> argumentCriterion.levels().clear());
        }
    }

    @Test
    void retainsTheCriteriaSnapshotItValidatedWhenTheInputChanges() {
        var fullWeight = new Criterion(id(1), 10_000, List.of(new Level(id(16), 10_000)));
        var partialWeight = new Criterion(id(1), 5000, List.of(new Level(id(16), 5000)));
        var suppliedCriteria = replacingAfterSnapshot(fullWeight, partialWeight);

        var rubric = rubric(suppliedCriteria);

        assertEquals(partialWeight, suppliedCriteria.get(0));
        assertEquals(List.of(fullWeight), rubric.criteria());
        assertEquals(rubric, RubricContractJson.decode(RubricContractJson.encode(rubric)));
    }

    @Test
    void retainsTheLevelsSnapshotItValidatedWhenTheInputChanges() {
        var fullAward = new Level(id(16), 10_000);
        var partialAward = new Level(id(16), 5000);
        var suppliedLevels = replacingAfterSnapshot(fullAward, partialAward);

        var criterion = new Criterion(id(1), 10_000, suppliedLevels);

        assertEquals(partialAward, suppliedLevels.get(0));
        assertEquals(List.of(fullAward), criterion.levels());
        var rubric = rubric(List.of(criterion));
        assertEquals(rubric, RubricContractJson.decode(RubricContractJson.encode(rubric)));
    }

    @Test
    void fingerprintChangesWhenAnAwardOrResponseVersionChanges() {
        var changedAward = new Criterion(arguments().id(), 6000, List.of(
                new Level(arguments().levels().get(0).id(), 3501), arguments().levels().get(1)));
        var changedResponse = new RubricContract(1, QUESTION_MAX_BASIS_POINTS,
                new ContractVersion(OPEN_RESPONSE.id(), 2), List.of(arguments(), sources()));

        assertNotEquals(FINGERPRINT_V1, RubricContractJson.fingerprint(rubric(List.of(changedAward, sources()))));
        assertNotEquals(FINGERPRINT_V1, RubricContractJson.fingerprint(changedResponse));
    }

    @Test
    void automaticQuestionAcceptsNoRubricAndRubricScoringRequiresExactResponseBinding() {
        var rubric = rubric(List.of(arguments(), sources()));
        var automatic = new QuestionContractBinding(id(99), OPEN_RESPONSE, OPEN_SCORING);
        var manual = rubricBinding(OPEN_RESPONSE);

        RubricContract.validateBinding(automatic, Optional.empty());
        RubricContract.validateBinding(manual, Optional.of(rubric));
        rejects(UNEXPECTED_RUBRIC, () -> RubricContract.validateBinding(automatic, Optional.of(rubric)));
        rejects(MISSING_RUBRIC, () -> RubricContract.validateBinding(manual, Optional.empty()));
        rejects(INCOMPATIBLE_RESPONSE_CONTRACT, () -> RubricContract.validateBinding(
                rubricBinding(new ContractVersion(OPEN_RESPONSE.id(), 2)), Optional.of(rubric)));
        rejects(INCOMPATIBLE_RESPONSE_CONTRACT, () -> RubricContract.validateBinding(
                rubricBinding(new ContractVersion("question.other.response", 1)), Optional.of(rubric)));
        rejects(UNSUPPORTED_SCORING_VERSION, () -> RubricContract.validateBinding(
                new QuestionContractBinding(id(99), OPEN_RESPONSE,
                        new ContractVersion(RubricContract.SCORING_CONTRACT.id(), 2)), Optional.of(rubric)));
        rejects(INVALID_BINDING, () -> RubricContract.validateBinding(null, Optional.empty()));
    }

    @Test
    void rejectsDuplicateIdentitiesAndInconsistentWeights() {
        var duplicateCriterion = new Criterion(arguments().id(), 4000, sources().levels());
        var duplicateLevel = new Criterion(sources().id(), 4000, List.of(
                new Level(arguments().levels().get(0).id(), 0), sources().levels().get(1)));

        rejects(DUPLICATE_CRITERION_ID, () -> rubric(List.of(arguments(), duplicateCriterion)));
        rejects(DUPLICATE_LEVEL_ID, () -> rubric(List.of(arguments(), duplicateLevel)));
        rejects(INVALID_TOTAL_WEIGHT, () -> rubric(List.of(arguments())));
        rejects(INVALID_TOTAL_WEIGHT, () -> rubric(List.of(arguments(), new Criterion(id(3), 5000,
                List.of(new Level(id(20), 5000))))));
        rejects(INVALID_WEIGHT, () -> new Criterion(id(1), 0, sources().levels()));
        rejects(INVALID_WEIGHT, () -> new Criterion(id(1), 10_001, sources().levels()));
        rejects(INVALID_LEVEL_AWARD, () -> new Level(id(10), -1));
        rejects(INVALID_LEVEL_AWARD, () -> new Criterion(id(1), 3000, sources().levels()));
        rejects(UNATTAINABLE_CRITERION_WEIGHT, () -> new Criterion(id(1), 4000, List.of(new Level(id(10), 3999))));
    }

    @Test
    void rejectsMissingFieldsAndUnknownContractVersion() {
        rejects(UNSUPPORTED_VERSION, () -> new RubricContract(2, QUESTION_MAX_BASIS_POINTS, OPEN_RESPONSE,
                List.of(arguments(), sources())));
        rejects(INVALID_UNIT, () -> new RubricContract(1, null, OPEN_RESPONSE, List.of(arguments(), sources())));
        rejects(MISSING_RESPONSE_CONTRACT, () -> new RubricContract(1, QUESTION_MAX_BASIS_POINTS, null,
                List.of(arguments(), sources())));
        rejects(INVALID_CRITERION_COUNT, () -> rubric(null));
        rejects(INVALID_CRITERION_COUNT, () -> rubric(List.of()));
        rejects(INVALID_CRITERION_ID, () -> rubric(Arrays.asList(arguments(), null)));
        rejects(INVALID_CRITERION_ID, () -> new Criterion(null, 4000, sources().levels()));
        rejects(INVALID_LEVEL_COUNT, () -> new Criterion(id(1), 4000, List.of()));
        rejects(INVALID_LEVEL_ID, () -> new Criterion(id(1), 4000, Arrays.asList(sources().levels().get(1), null)));
        rejects(INVALID_LEVEL_ID, () -> new Level(null, 0));
    }

    @Test
    void largestSupportedRubricCanRoundTripAndOversizedCollectionsAreRejected() {
        // Sixteen weights of 157 and forty-eight of 156 sum to 10,000.
        var criteria = IntStream.range(0, 64).mapToObj(i -> {
            int weight = i < 16 ? 157 : 156;
            var levels = IntStream.range(0, 32)
                    .mapToObj(j -> new Level(id(100 + i * 32L + j), j == 31 ? weight : j))
                    .toList();
            return new Criterion(id(i + 1), weight, levels);
        }).toList();
        var maximum = rubric(criteria);
        assertEquals(maximum, RubricContractJson.decode(RubricContractJson.encode(maximum)));

        var tooManyCriteria = new ArrayList<>(criteria);
        tooManyCriteria.add(new Criterion(id(65), 1, List.of(new Level(id(90), 1))));
        rejects(INVALID_CRITERION_COUNT, () -> rubric(tooManyCriteria));

        var tooManyLevels = new ArrayList<>(criteria.get(0).levels());
        tooManyLevels.add(new Level(id(90), 0));
        rejects(INVALID_LEVEL_COUNT, () -> new Criterion(id(1), 157, tooManyLevels));
    }

    @ParameterizedTest
    @MethodSource("invalidEncodings")
    void rejectsInvalidCanonicalEvidenceWithoutIncludingInput(String payload) {
        var failure = assertThrows(RubricValidationException.class, () -> RubricContractJson.decode(payload));
        assertEquals(INVALID_ENCODING, failure.reason());
        assertEquals("Rubric contract rejected: INVALID_ENCODING at rubric", failure.getMessage());
        assertNull(failure.getCause());
    }

    private static Stream<String> invalidEncodings() {
        return Stream.of(null, "null", "{", CANONICAL_V1 + "{}", " " + CANONICAL_V1,
                " ".repeat(256 * 1024 + 1),
                CANONICAL_V1.replace("QUESTION_MAX_BASIS_POINTS", "SENSITIVE_UNKNOWN_UNIT"),
                CANONICAL_V1.replace("\"awardBasisPoints\":0", "\"awardBasisPoints\":null"),
                CANONICAL_V1.replace("\"awardBasisPoints\":0", "\"awardBasisPoints\":0.5"),
                CANONICAL_V1.replace("\"awardBasisPoints\":0,", ""),
                CANONICAL_V1.replace("\"weightBasisPoints\":6000", "\"weightBasisPoints\":6000,\"weightBasisPoints\":6000"),
                CANONICAL_V1.replace("QUESTION_MAX_BASIS_POINTS\",\"version\":1", "QUESTION_MAX_BASIS_POINTS\",\"version\":2"),
                CANONICAL_V1.replace("\"criteria\":", "\"unknown\":\"SENSITIVE_UNKNOWN_FIELD\",\"criteria\":"));
    }

    private static RubricContract rubric(List<Criterion> criteria) {
        return new RubricContract(1, QUESTION_MAX_BASIS_POINTS, OPEN_RESPONSE, criteria);
    }

    private static QuestionContractBinding rubricBinding(ContractVersion response) {
        return new QuestionContractBinding(id(99), response, RubricContract.SCORING_CONTRACT);
    }

    private static Criterion arguments() {
        return new Criterion(id(1), 6000, List.of(new Level(id(16), 3500),
                new Level(new UUID(Long.MIN_VALUE, 17), 6000)));
    }

    private static Criterion sources() {
        return new Criterion(new UUID(Long.MIN_VALUE, 2), 4000, List.of(new Level(id(18), 0), new Level(id(19), 4000)));
    }

    private static UUID id(long leastSignificantBits) {
        return new UUID(0, leastSignificantBits);
    }

    private static <T> List<T> replacingAfterSnapshot(T initial, T replacement) {
        return new CopyOnWriteArrayList<>(List.of(initial)) {
            @Override
            public Iterator<T> iterator() {
                // This iterator retains the original elements while a later traversal sees the change.
                Iterator<T> snapshot = super.iterator();
                set(0, replacement);
                return snapshot;
            }
        };
    }

    private static void rejects(Reason reason, Executable invalid) {
        var failure = assertThrows(RubricValidationException.class, invalid);
        assertEquals(reason, failure.reason());
    }
}
