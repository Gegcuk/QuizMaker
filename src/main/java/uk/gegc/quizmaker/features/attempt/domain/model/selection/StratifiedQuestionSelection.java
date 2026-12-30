package uk.gegc.quizmaker.features.attempt.domain.model.selection;

import uk.gegc.quizmaker.features.attempt.domain.model.policy.StratifiedQuotas;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.StratifiedQuotas.Bucket;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.AtomicGroup;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.Configuration;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.Input;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.Item;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.policy.StratifiedQuotas.BASIS_POINTS;
import static uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelectionException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelectionException.require;

/** Exact quotas over authorized immutable candidate metadata. Each question fills one quota. */
public final class StratifiedQuestionSelection {
    private static final Comparator<Allocation> ALLOCATION_ORDER = Comparator.comparing(a -> a.itemId().toString());

    private StratifiedQuestionSelection() { }

    public record Allocation(UUID itemId, Bucket bucket) {
        public Allocation { require(itemId != null && bucket != null, INVALID_RESULT); }
        @Override public String toString() { return "StratifiedAllocation[redacted]"; }
    }

    static List<Allocation> validateAllocation(Configuration config, List<Allocation> allocation) {
        var quotas = config.quotas();
        var capacities = capacities(quotas, config.count());
        var actual = new HashMap<Bucket, Integer>();
        var items = new HashSet<UUID>();
        require(allocation.size() == config.count(), INVALID_RESULT);
        for (var entry : allocation) {
            require(entry != null && items.add(entry.itemId()), INVALID_RESULT);
            actual.merge(entry.bucket(), 1, Integer::sum);
        }
        for (int index = 0; index < capacities.size(); index++) {
            require(actual.getOrDefault(quotas.shares().get(index).bucket(), 0).equals(capacities.get(index)),
                    INVALID_RESULT);
        }
        return allocation.stream().sorted(ALLOCATION_ORDER).toList();
    }

    static List<Allocation> allocate(Input input, List<UUID> ranked) {
        var config = input.configuration();
        var quotas = config.quotas();
        var capacities = capacities(quotas, config.count());
        var items = new HashMap<UUID, Item>();
        input.eligibleItems().forEach(item -> items.put(item.id(), item));
        var candidates = ranked.stream().map(id -> candidate(items.get(id), quotas, capacities)).toList();
        var groups = input.atomicGroups().stream().map(AtomicGroup::itemIds)
                .sorted(Comparator.comparing(ids -> ids.get(0).toString())).toList();

        // First solve the ordinary matching. Branch only on cases that it splits. Requiring or
        // excluding the entire case covers every possible valid solution of that branch.
        var pending = new ArrayDeque<CaseChoices>();
        pending.push(new CaseChoices(Set.of(), Set.of()));
        while (!pending.isEmpty()) {
            var choices = pending.pop();
            if (choices.required().size() > config.count()) continue;
            var solution = match(candidates, capacities, choices, config.count());
            if (solution.size() != config.count()) continue;
            var split = splitCase(groups, solution.keySet());
            if (split.isEmpty()) return solution.entrySet().stream().map(entry ->
                    new Allocation(entry.getKey(), quotas.shares().get(entry.getValue()).bucket())).toList();
            pending.push(new CaseChoices(choices.required(), with(choices.excluded(), split)));
            pending.push(new CaseChoices(with(choices.required(), split), choices.excluded()));
        }
        throw new QuestionSelectionException(INSUFFICIENT_CANDIDATES);
    }

    private static List<Integer> capacities(StratifiedQuotas quotas, int count) {
        var shares = quotas.shares();
        int[] places = new int[shares.size()];
        int remaining = count;
        var remainders = new ArrayList<Integer>(shares.size());
        for (int index = 0; index < places.length; index++) {
            places[index] = (int) ((long) count * shares.get(index).basisPoints() / BASIS_POINTS);
            remaining -= places[index];
            remainders.add(index);
        }
        // Stable sort keeps the canonical bucket order for equal remainders.
        remainders.sort(Comparator.<Integer>comparingLong(i -> (long) count * shares.get(i).basisPoints() % BASIS_POINTS)
                .reversed());
        for (int index = 0; index < remaining; index++) places[remainders.get(index)]++;
        return java.util.Arrays.stream(places).boxed().toList();
    }

    private static Candidate candidate(Item item, StratifiedQuotas quotas, List<Integer> capacities) {
        var buckets = new ArrayList<Integer>();
        for (int index = 0; index < capacities.size(); index++) {
            if (capacities.get(index) > 0
                    && quotas.shares().get(index).bucket().accepts(item.difficulty(), item.topics())) buckets.add(index);
        }
        return new Candidate(item.id(), buckets);
    }

    private static Map<UUID, Integer> match(List<Candidate> candidates, List<Integer> capacities,
                                             CaseChoices choices, int count) {
        var matching = new Matching(capacities);
        for (var candidate : candidates) {
            if (choices.required().contains(candidate.id()) && !matching.add(candidate)) return Map.of();
        }
        for (var candidate : candidates) {
            if (matching.size == count) break;
            if (!choices.required().contains(candidate.id()) && !choices.excluded().contains(candidate.id()))
                matching.add(candidate);
        }
        return matching.assignments();
    }

    private static List<UUID> splitCase(List<List<UUID>> groups, Set<UUID> selected) {
        for (var group : groups) {
            long included = group.stream().filter(selected::contains).count();
            if (included != 0 && included != group.size()) return group;
        }
        return List.of();
    }

    private static Set<UUID> with(Set<UUID> previous, List<UUID> additional) {
        var combined = new HashSet<>(previous);
        combined.addAll(additional);
        return combined;
    }

    private record Candidate(UUID id, List<Integer> buckets) { }
    private record CaseChoices(Set<UUID> required, Set<UUID> excluded) { }

    /** Capacitated bipartite matching. An augmenting path moves earlier dual-tag items when needed. */
    private static final class Matching {
        private final List<Integer> capacities;
        private final List<List<Candidate>> occupied;
        private int size;

        private Matching(List<Integer> capacities) {
            this.capacities = capacities;
            occupied = new ArrayList<>(capacities.size());
            capacities.forEach(ignored -> occupied.add(new ArrayList<>()));
        }

        private boolean add(Candidate candidate) {
            if (!augment(candidate)) return false;
            size++;
            return true;
        }

        private boolean augment(Candidate candidate) {
            var visited = new boolean[capacities.size()];
            var queue = new ArrayDeque<Step>();
            queue.add(new Step(candidate, null, -1, -1));
            while (!queue.isEmpty()) {
                var step = queue.removeFirst();
                for (int bucket : step.candidate().buckets()) {
                    if (visited[bucket]) continue;
                    visited[bucket] = true;
                    var members = occupied.get(bucket);
                    if (members.size() < capacities.get(bucket)) {
                        members.add(step.candidate());
                        applyPath(step);
                        return true;
                    }
                    for (int slot = 0; slot < members.size(); slot++) {
                        queue.addLast(new Step(members.get(slot), step, bucket, slot));
                    }
                }
            }
            return false;
        }

        private void applyPath(Step step) {
            for (var move = step; move.previous() != null; move = move.previous()) {
                occupied.get(move.bucket()).set(move.slot(), move.previous().candidate());
            }
        }

        private Map<UUID, Integer> assignments() {
            var assignments = new HashMap<UUID, Integer>();
            for (int bucket = 0; bucket < occupied.size(); bucket++) {
                for (var candidate : occupied.get(bucket)) assignments.put(candidate.id(), bucket);
            }
            return assignments;
        }

        private record Step(Candidate candidate, Step previous, int bucket, int slot) { }
    }
}
