package uk.gegc.quizmaker.features.quiz.domain.model.revision;

import java.math.BigDecimal;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Filters provably shadowed transitions during publication. Selection combinations are never enumerated. */
final class ScenarioRuleCoverage {
    private record Bounds(BitSet guaranteed, BitSet possible) { }

    // Point comparisons are constant at each threshold and on each intervening open interval.
    private final Map<BigDecimal, Integer> thresholds = new TreeMap<>();
    private final Set<Object> seen = new HashSet<>();
    private final BitSet covered = new BitSet();
    private final int cells;

    ScenarioRuleCoverage(List<ScenarioPredicate> predicates) {
        thresholds.put(BigDecimal.ZERO, 0);
        predicates.forEach(this::collectThresholds);
        int position = 0;
        for (var threshold : thresholds.entrySet()) {
            threshold.setValue(position);
            position += 2;
        }
        cells = position;
    }

    boolean canWin(ScenarioPredicate predicate) {
        if (!seen.add(identity(predicate))) return false;
        var bounds = bounds(predicate);
        bounds.possible().andNot(covered);
        covered.or(bounds.guaranteed());
        return !bounds.possible().isEmpty();
    }

    boolean defaultCanWin() { return covered.cardinality() < cells; }

    private void collectThresholds(ScenarioPredicate predicate) {
        if (predicate instanceof ScenarioPredicate.Points points) thresholds.put(points.points(), 0);
        else if (predicate instanceof ScenarioPredicate.Group group) group.predicates().forEach(this::collectThresholds);
    }

    private Bounds bounds(ScenarioPredicate predicate) {
        if (predicate instanceof ScenarioPredicate.Selection) return new Bounds(new BitSet(), all());
        if (predicate instanceof ScenarioPredicate.Points points) {
            var matches = new BitSet();
            int point = thresholds.get(points.points());
            switch (points.operator()) {
                case LT -> matches.set(0, point);
                case LTE -> matches.set(0, point + 1);
                case EQ -> matches.set(point);
                case GTE -> matches.set(point, cells);
                case GT -> matches.set(point + 1, cells);
            }
            return new Bounds((BitSet) matches.clone(), matches);
        }
        var group = (ScenarioPredicate.Group) predicate;
        boolean conjunction = group.operator() == ScenarioPredicate.Junction.ALL;
        var guaranteed = conjunction ? all() : new BitSet();
        var possible = conjunction ? all() : new BitSet();
        for (var child : group.predicates()) {
            var childBounds = bounds(child);
            if (conjunction) {
                guaranteed.and(childBounds.guaranteed());
                possible.and(childBounds.possible());
            } else {
                guaranteed.or(childBounds.guaranteed());
                possible.or(childBounds.possible());
            }
        }
        return new Bounds(guaranteed, possible);
    }

    private BitSet all() {
        var domain = new BitSet();
        domain.set(0, cells);
        return domain;
    }

    private static Object identity(ScenarioPredicate predicate) {
        if (predicate instanceof ScenarioPredicate.Points points)
            return new ScenarioPredicate.Points(points.operator(), points.points().stripTrailingZeros());
        if (predicate instanceof ScenarioPredicate.Selection selection)
            return List.of(selection.nodeId(), selection.operator(), Set.copyOf(selection.optionIds()));
        var group = (ScenarioPredicate.Group) predicate;
        return List.of(group.operator(), group.predicates().stream().map(ScenarioRuleCoverage::identity).collect(Collectors.toSet()));
    }
}
