package uk.gegc.quizmaker.features.question.domain.model.contract;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.question.domain.model.contract.RubricValidationException.Reason.*;

/** Immutable scoring metadata. Each award is a share of the question's maximum score. */
public record RubricContract(int version, Unit unit, ContractVersion response, List<Criterion> criteria) {
    public static final int VERSION = 1;
    public static final int FULL_WEIGHT = 10_000;
    public static final int MAX_CRITERIA = 64;
    public static final int MAX_LEVELS_PER_CRITERION = 32;
    public static final ContractVersion SCORING_CONTRACT = new ContractVersion("question.rubric", 1);

    public RubricContract {
        require(version == VERSION, UNSUPPORTED_VERSION);
        require(unit == Unit.QUESTION_MAX_BASIS_POINTS, INVALID_UNIT);
        require(response != null, MISSING_RESPONSE_CONTRACT);
        var criteriaSnapshot = boundedSnapshot(criteria, MAX_CRITERIA, INVALID_CRITERION_COUNT);

        var criterionIds = new HashSet<UUID>();
        var levelIds = new HashSet<UUID>();
        int totalWeight = 0;
        for (Criterion criterion : criteriaSnapshot) {
            require(criterion != null, INVALID_CRITERION_ID);
            require(criterionIds.add(criterion.id()), DUPLICATE_CRITERION_ID);
            totalWeight += criterion.weightBasisPoints();
            for (Level level : criterion.levels()) {
                require(levelIds.add(level.id()), DUPLICATE_LEVEL_ID);
            }
        }
        require(totalWeight == FULL_WEIGHT, INVALID_TOTAL_WEIGHT);
        criteria = criteriaSnapshot.stream().sorted(Comparator.comparing(criterion -> criterion.id().toString())).toList();
    }

    /** Checks rubric presence and exact version binding. Runtime contract resolution still belongs to #598. */
    public static void validateBinding(QuestionContractBinding binding, Optional<RubricContract> rubric) {
        require(binding != null && rubric != null, INVALID_BINDING);
        if (SCORING_CONTRACT.id().equals(binding.scoring().id())) {
            require(SCORING_CONTRACT.equals(binding.scoring()), UNSUPPORTED_SCORING_VERSION);
            RubricContract definition = rubric.orElseThrow(() -> new RubricValidationException(MISSING_RUBRIC));
            require(definition.response().equals(binding.response()), INCOMPATIBLE_RESPONSE_CONTRACT);
        } else {
            require(rubric.isEmpty(), UNEXPECTED_RUBRIC);
        }
    }

    @Override
    public String toString() {
        return "RubricContract[version=" + version + ", criteria=" + criteria.size() + "]";
    }

    public enum Unit {
        QUESTION_MAX_BASIS_POINTS
    }

    public record Criterion(UUID id, int weightBasisPoints, List<Level> levels) {
        public Criterion {
            require(id != null, INVALID_CRITERION_ID);
            require(weightBasisPoints > 0 && weightBasisPoints <= FULL_WEIGHT, INVALID_WEIGHT);
            var levelsSnapshot = boundedSnapshot(levels, MAX_LEVELS_PER_CRITERION, INVALID_LEVEL_COUNT);

            boolean fullAwardAvailable = false;
            for (Level level : levelsSnapshot) {
                require(level != null, INVALID_LEVEL_ID);
                require(level.awardBasisPoints() <= weightBasisPoints, INVALID_LEVEL_AWARD);
                fullAwardAvailable |= level.awardBasisPoints() == weightBasisPoints;
            }
            require(fullAwardAvailable, UNATTAINABLE_CRITERION_WEIGHT);
            levels = levelsSnapshot.stream().sorted(Comparator.comparing(level -> level.id().toString())).toList();
        }

        @Override
        public String toString() {
            return "RubricCriterion[levels=" + levels.size() + "]";
        }
    }

    public record Level(UUID id, int awardBasisPoints) {
        public Level {
            require(id != null, INVALID_LEVEL_ID);
            require(awardBasisPoints >= 0 && awardBasisPoints <= FULL_WEIGHT, INVALID_LEVEL_AWARD);
        }

        @Override
        public String toString() {
            return "RubricLevel[redacted]";
        }
    }

    private static <T> List<T> boundedSnapshot(List<T> items, int limit, RubricValidationException.Reason invalidCount) {
        require(items != null, invalidCount);
        var snapshot = new ArrayList<T>();
        for (T item : items) {
            require(snapshot.size() < limit, invalidCount);
            snapshot.add(item);
        }
        require(!snapshot.isEmpty(), invalidCount);
        return snapshot;
    }

    private static void require(boolean valid, RubricValidationException.Reason reason) {
        if (!valid) {
            throw new RubricValidationException(reason);
        }
    }
}
