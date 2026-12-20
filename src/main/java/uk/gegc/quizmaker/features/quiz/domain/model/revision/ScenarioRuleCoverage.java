package uk.gegc.quizmaker.features.quiz.domain.model.revision;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Bounds each predicate independently over points and over each referenced single-choice occurrence.
 * A cell is guaranteed when every assignment of the other dimensions matches. It is possible
 * when a match cannot be ruled out. Independent dimensions avoid enumerating answer combinations.
 */
final class ScenarioRuleCoverage {
    private record Bounds(BitSet guaranteed, BitSet possible) { }
    private record Range(int start, int end) {
        boolean hasSetBit(BitSet bits) {
            int next = bits.nextSetBit(start);
            return next >= 0 && next < end;
        }
    }
    private record ChoiceDomain(Range range, Map<UUID, Integer> options) { }

    // Point comparisons are constant at each threshold and on each intervening open interval.
    private final Map<BigDecimal, Integer> thresholds = new TreeMap<>();
    private final Map<UUID, ChoiceDomain> choices = new HashMap<>();
    private final List<Range> domains = new ArrayList<>();
    private final Set<Object> seen = new HashSet<>();
    private final BitSet covered = new BitSet();
    private final int pointCells;
    private final int cells;

    ScenarioRuleCoverage(List<ScenarioPredicate> predicates, Map<UUID, Set<ScenarioPredicate.Selection>> selections,
                         Map<UUID, Integer> optionCounts) {
        thresholds.put(BigDecimal.ZERO, 0);
        predicates.forEach(this::collectThresholds);
        int position = 0;
        for (var threshold : thresholds.entrySet()) {
            threshold.setValue(position);
            position += 2;
        }
        pointCells = position;
        domains.add(new Range(0, pointCells));
        for (var entry : selections.entrySet()) {
            int start = position;
            var options = new HashMap<UUID, Integer>();
            for (var selection : entry.getValue()) {
                if (selection.operator() != ScenarioPredicate.SelectionOperator.IS) continue;
                var id = selection.optionIds().get(0);
                if (!options.containsKey(id)) options.put(id, position++);
            }
            if (options.isEmpty()) continue;
            // All unmentioned options behave identically. Only a known complete set can exclude them.
            if (options.size() != optionCounts.getOrDefault(entry.getKey(), -1)) position++;
            var range = new Range(start, position);
            domains.add(range);
            choices.put(entry.getKey(), new ChoiceDomain(range, options));
        }
        cells = position;
    }

    boolean canWin(ScenarioPredicate predicate) {
        if (!seen.add(identity(predicate))) return false;
        var bounds = bounds(predicate);
        bounds.possible().andNot(covered);
        covered.or(bounds.guaranteed());
        return domains.stream().allMatch(domain -> domain.hasSetBit(bounds.possible()));
    }

    boolean defaultCanWin() {
        return domains.stream().noneMatch(domain -> covered.nextClearBit(domain.start()) >= domain.end());
    }

    private void collectThresholds(ScenarioPredicate predicate) {
        if (predicate instanceof ScenarioPredicate.Points points) thresholds.put(points.points(), 0);
        else if (predicate instanceof ScenarioPredicate.Group group) group.predicates().forEach(this::collectThresholds);
    }

    private Bounds bounds(ScenarioPredicate predicate) {
        if (predicate instanceof ScenarioPredicate.Selection selection) {
            var possible = all();
            var guaranteed = new BitSet();
            if (selection.operator() == ScenarioPredicate.SelectionOperator.IS) {
                var domain = choices.get(selection.nodeId());
                int option = domain.options().get(selection.optionIds().get(0));
                possible.clear(domain.range().start(), domain.range().end());
                possible.set(option);
                guaranteed.set(option);
            }
            return new Bounds(guaranteed, possible);
        }
        if (predicate instanceof ScenarioPredicate.Points points) {
            var matches = new BitSet();
            int point = thresholds.get(points.points());
            switch (points.operator()) {
                case LT -> matches.set(0, point);
                case LTE -> matches.set(0, point + 1);
                case EQ -> matches.set(point);
                case GTE -> matches.set(point, pointCells);
                case GT -> matches.set(point + 1, pointCells);
            }
            var guaranteed = (BitSet) matches.clone();
            if (matches.nextClearBit(0) == pointCells) guaranteed.set(pointCells, cells);
            if (!matches.isEmpty()) matches.set(pointCells, cells);
            return new Bounds(guaranteed, matches);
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
