package uk.gegc.quizmaker.features.quiz.domain.model.revision;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.JsonNode;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraphValidationException.Reason.INVALID_CONDITION;

/** Rules over accepted occurrences and earned points in one delivered prefix. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.EXISTING_PROPERTY, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = ScenarioPredicate.Selection.class, name = "SELECTION"),
        @JsonSubTypes.Type(value = ScenarioPredicate.Points.class, name = "POINTS"),
        @JsonSubTypes.Type(value = ScenarioPredicate.Group.class, name = "GROUP")
})
public sealed interface ScenarioPredicate {
    enum SelectionOperator { IS, CONTAINS, ANY, ALL, EXACT }
    enum Comparison { LT, LTE, EQ, GTE, GT }
    enum Junction { ALL, ANY }

    record Selection(UUID nodeId, SelectionOperator operator, List<UUID> optionIds) implements ScenarioPredicate {
        @Override @JsonProperty("type")
        public String type() { return "SELECTION"; }

        @Override public boolean matches(Evidence evidence) {
            var selected = evidence.selections().get(nodeId);
            return switch (operator) {
                case IS -> selected.equals(Set.of(optionIds.get(0)));
                case CONTAINS -> selected.contains(optionIds.get(0));
                case ANY -> optionIds.stream().anyMatch(selected::contains);
                case ALL -> selected.containsAll(optionIds);
                case EXACT -> selected.size() == optionIds.size() && selected.containsAll(optionIds);
            };
        }
        @Override public String toString() { return "ScenarioSelection[redacted]"; }
    }

    record Points(Comparison operator, BigDecimal points) implements ScenarioPredicate {
        @Override @JsonProperty("type")
        public String type() { return "POINTS"; }

        @Override public boolean matches(Evidence evidence) {
            int difference = evidence.points().compareTo(points);
            return switch (operator) {
                case LT -> difference < 0;
                case LTE -> difference <= 0;
                case EQ -> difference == 0;
                case GTE -> difference >= 0;
                case GT -> difference > 0;
            };
        }
        @Override public String toString() { return "ScenarioPoints[redacted]"; }
    }

    record Group(Junction operator, List<ScenarioPredicate> predicates) implements ScenarioPredicate {
        @Override @JsonProperty("type")
        public String type() { return "GROUP"; }

        @Override public boolean matches(Evidence evidence) {
            return switch (operator) {
                case ALL -> predicates.stream().allMatch(rule -> rule.matches(evidence));
                case ANY -> predicates.stream().anyMatch(rule -> rule.matches(evidence));
            };
        }
        @Override public String toString() { return "ScenarioGroup[redacted]"; }
    }

    record Evidence(Map<UUID, Set<UUID>> selections, BigDecimal points) {
        @Override public String toString() { return "ScenarioEvidence[redacted]"; }
    }

    record Requirements(Map<UUID, Set<Selection>> selections, boolean points) {
        @Override public String toString() { return "ScenarioRequirements[redacted]"; }
    }

    @JsonProperty("type") String type();
    boolean matches(Evidence evidence);

    static Set<UUID> selectedOptions(QuestionType type, JsonNode stableResponse) {
        if (type == QuestionType.MCQ_SINGLE) return Set.of(UUID.fromString(stableResponse.path("selectedOptionId").textValue()));
        if (type != QuestionType.MCQ_MULTI) return null;
        var ids = new HashSet<UUID>();
        stableResponse.path("selectedOptionIds").forEach(value -> ids.add(UUID.fromString(value.textValue())));
        return Set.copyOf(ids);
    }

    static Requirements validate(ScenarioPredicate predicate, String path) {
        var selections = new HashMap<UUID, Set<Selection>>();
        boolean points = inspect(predicate, path, selections, 1, new int[1]);
        selections.replaceAll((node, values) -> Set.copyOf(values));
        return new Requirements(Map.copyOf(selections), points);
    }

    private static boolean inspect(ScenarioPredicate predicate, String path,
            Map<UUID, Set<Selection>> selections, int depth, int[] count) {
        require(predicate != null && depth <= 8 && ++count[0] <= 64, path);
        if (predicate instanceof Selection selection) {
            var ids = selection.optionIds();
            require(selection.nodeId() != null && selection.operator() != null && ids != null
                    && ids.size() <= 100 && ids.stream().noneMatch(java.util.Objects::isNull)
                    && new HashSet<>(ids).size() == ids.size(), path);
            switch (selection.operator()) {
                case IS, CONTAINS -> require(ids.size() == 1, path);
                case ANY, ALL -> require(!ids.isEmpty(), path);
                case EXACT -> { }
            }
            selections.computeIfAbsent(selection.nodeId(), ignored -> new HashSet<>()).add(selection);
            return false;
        }
        if (predicate instanceof Points points) {
            // Exact decimal points from the saved scorer, with bounded precision and exponent.
            require(points.operator() != null && points.points() != null && points.points().signum() >= 0
                    && points.points().scale() >= 0 && points.points().scale() <= 12
                    && points.points().precision() <= 18, path);
            return true;
        }
        var group = (Group) predicate;
        require(group.operator() != null && group.predicates() != null && group.predicates().size() >= 2
                && group.predicates().size() <= 64, path);
        boolean points = false;
        for (var child : group.predicates()) points |= inspect(child, path, selections, depth + 1, count);
        return points;
    }

    private static void require(boolean valid, String path) {
        if (!valid) throw new ScenarioGraphValidationException(INVALID_CONDITION, path);
    }
}
