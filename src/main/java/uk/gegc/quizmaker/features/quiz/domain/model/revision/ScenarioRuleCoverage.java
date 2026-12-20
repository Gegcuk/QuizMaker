package uk.gegc.quizmaker.features.quiz.domain.model.revision;

import java.math.BigDecimal;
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
 * when a match cannot be ruled out. Only the single-choice cells carry forward to the next fork.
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

    static final class SingleChoices {
        private final Map<UUID, ChoiceDomain> domains = new HashMap<>();
        private final int cells;

        SingleChoices(Map<UUID, Set<UUID>> optionsByNode, Map<UUID, Integer> optionCounts) {
            int position = 0;
            for (var entry : optionsByNode.entrySet()) {
                int start = position;
                var options = new HashMap<UUID, Integer>();
                for (var option : entry.getValue()) options.put(option, position++);
                // Options unmentioned anywhere in the graph share one cell.
                if (options.size() != optionCounts.getOrDefault(entry.getKey(), -1)) position++;
                domains.put(entry.getKey(), new ChoiceDomain(new Range(start, position), options));
            }
            cells = position;
        }

        BitSet initial() {
            var available = new BitSet();
            available.set(0, cells);
            return available;
        }
    }

    // Point comparisons are constant at each threshold and on each intervening open interval.
    private final Map<BigDecimal, Integer> thresholds = new TreeMap<>();
    private final Set<Object> seen = new HashSet<>();
    private final BitSet covered = new BitSet();
    private final SingleChoices choices;
    private final BitSet incoming;
    private final BitSet available;
    private final Range pointsRange;

    ScenarioRuleCoverage(List<ScenarioPredicate> predicates, SingleChoices choices, BitSet incoming) {
        this.choices = choices;
        this.incoming = incoming;
        thresholds.put(BigDecimal.ZERO, 0);
        predicates.forEach(this::collectThresholds);
        int position = choices.cells;
        for (var threshold : thresholds.entrySet()) {
            threshold.setValue(position);
            position += 2;
        }
        pointsRange = new Range(choices.cells, position);
        available = (BitSet) incoming.clone();
        available.set(pointsRange.start(), pointsRange.end());
    }

    /** Returns the possible earlier choices after this edge, or null when it cannot win. */
    BitSet winningChoices(ScenarioPredicate predicate) {
        if (!seen.add(identity(predicate))) return null;
        var bounds = bounds(predicate);
        bounds.possible().andNot(covered);
        covered.or(bounds.guaranteed());
        return projectChoices(bounds.possible());
    }

    BitSet defaultChoices() {
        var possible = all();
        possible.andNot(covered);
        return projectChoices(possible);
    }

    private BitSet projectChoices(BitSet possible) {
        possible.and(available);
        if (!pointsRange.hasSetBit(possible) || choices.domains.values().stream()
                .anyMatch(domain -> !domain.range().hasSetBit(possible))) return null;
        return possible.get(0, pointsRange.start());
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
                var domain = choices.domains.get(selection.nodeId());
                int option = domain.options().get(selection.optionIds().get(0));
                possible.clear(domain.range().start(), domain.range().end());
                if (incoming.get(option)) {
                    possible.set(option);
                    guaranteed.set(option);
                }
            }
            return new Bounds(guaranteed, possible);
        }
        if (predicate instanceof ScenarioPredicate.Points points) {
            var matches = new BitSet();
            int point = thresholds.get(points.points());
            switch (points.operator()) {
                case LT -> matches.set(pointsRange.start(), point);
                case LTE -> matches.set(pointsRange.start(), point + 1);
                case EQ -> matches.set(point);
                case GTE -> matches.set(point, pointsRange.end());
                case GT -> matches.set(point + 1, pointsRange.end());
            }
            var guaranteed = (BitSet) matches.clone();
            if (matches.nextClearBit(pointsRange.start()) == pointsRange.end()) guaranteed.or(incoming);
            if (!matches.isEmpty()) matches.or(incoming);
            return new Bounds(guaranteed, matches);
        }
        var group = (ScenarioPredicate.Group) predicate;
        boolean conjunction = group.operator() == ScenarioPredicate.Junction.ALL;
        if (conjunction && contradictsExact(group)) return new Bounds(new BitSet(), new BitSet());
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
        return (BitSet) available.clone();
    }

    private static boolean contradictsExact(ScenarioPredicate.Group conjunction) {
        var exact = new HashMap<UUID, Set<UUID>>();
        collectRequiredExact(conjunction, exact);
        return !exact.isEmpty() && !possibleWithExact(conjunction, new ScenarioPredicate.Evidence(exact, null));
    }

    private static void collectRequiredExact(ScenarioPredicate predicate, Map<UUID, Set<UUID>> exact) {
        if (predicate instanceof ScenarioPredicate.Selection selection && selection.operator() == ScenarioPredicate.SelectionOperator.EXACT) {
            exact.putIfAbsent(selection.nodeId(), Set.copyOf(selection.optionIds()));
        } else if (predicate instanceof ScenarioPredicate.Group group && group.operator() == ScenarioPredicate.Junction.ALL) {
            group.predicates().forEach(child -> collectRequiredExact(child, exact));
        }
    }

    private static boolean possibleWithExact(ScenarioPredicate predicate, ScenarioPredicate.Evidence evidence) {
        if (predicate instanceof ScenarioPredicate.Selection selection) {
            return !evidence.selections().containsKey(selection.nodeId()) || selection.matches(evidence);
        }
        if (predicate instanceof ScenarioPredicate.Group group) {
            return group.operator() == ScenarioPredicate.Junction.ALL
                    ? group.predicates().stream().allMatch(child -> possibleWithExact(child, evidence))
                    : group.predicates().stream().anyMatch(child -> possibleWithExact(child, evidence));
        }
        return true;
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
