package uk.gegc.quizmaker.features.attempt.domain.model.selection;

import uk.gegc.quizmaker.features.attempt.domain.model.policy.StratifiedQuotas;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.StratifiedQuotas.Bucket;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.AtomicGroup;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.Configuration;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.Input;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.Item;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
    // Bound the work done under the caller's transaction, independently of machine speed.
    private static final int WORK_LIMIT = 500_000;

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
        var budget = new WorkBudget();
        var groupsByItem = new HashMap<UUID, AtomicGroup>();
        for (var group : input.atomicGroups()) {
            for (var id : group.itemIds()) groupsByItem.put(id, group);
        }
        var singletons = new ArrayList<Candidate>();
        var cases = new LinkedHashMap<AtomicGroup, List<Candidate>>();
        var eligible = new ArrayList<Candidate>();
        for (var id : ranked) {
            var candidate = candidate(items.get(id), quotas, capacities, budget);
            var group = groupsByItem.get(id);
            if (group != null) cases.computeIfAbsent(group, ignored -> new ArrayList<>()).add(candidate);
            else if (!candidate.buckets().isEmpty()) singletons.add(candidate);
            if (!candidate.buckets().isEmpty()) eligible.add(candidate);
        }
        // If any member is excluded by the quotas, the entire case is unavailable.
        var unavailable = new HashSet<UUID>();
        var usable = new ArrayList<List<Candidate>>();
        cases.forEach((group, members) -> {
            if (members.stream().anyMatch(candidate -> candidate.buckets().isEmpty())) unavailable.addAll(group.itemIds());
            else usable.add(members);
        });
        eligible.removeIf(candidate -> unavailable.contains(candidate.id()));

        boolean disjoint = eligible.stream().allMatch(candidate -> candidate.buckets().size() == 1);
        if (disjoint) {
            if (usable.stream().allMatch(StratifiedQuestionSelection::homogeneous))
                return allocations(quotas, independentBuckets(usable, singletons, capacities, budget));

            // Publication and start check the same sizes and quota vectors in the same order.
            usable.sort(Comparator.comparingInt(List::size));
            require(reachableSize(usable, singletons.size(), config.count(), budget), INSUFFICIENT_CANDIDATES);
            return allocations(quotas, disjointBuckets(usable, singletons, capacities, budget));
        }

        require(reachableSize(usable, singletons.size(), config.count(), budget), INSUFFICIENT_CANDIDATES);

        var groups = usable.stream().map(group -> group.stream().map(Candidate::id).toList()).toList();
        var relaxed = match(eligible, capacities, new CaseChoices(Set.of(), Set.of()), config.count(), budget);
        require(relaxed.size() == config.count(), INSUFFICIENT_CANDIDATES);
        if (splitCase(groups, relaxed.keySet(), budget).isEmpty()) return allocations(quotas, relaxed);

        // Overlapping topic quotas use matching with bounded branching on split cases.
        var pending = new ArrayDeque<CaseChoices>();
        pending.push(new CaseChoices(Set.of(), Set.of()));
        while (!pending.isEmpty()) {
            var choices = pending.pop();
            if (choices.required().size() > config.count()) continue;
            budget.use(1);
            var solution = match(eligible, capacities, choices, config.count(), budget);
            if (solution.size() != config.count()) continue;
            var split = splitCase(groups, solution.keySet(), budget);
            if (split.isEmpty()) return allocations(quotas, solution);
            budget.use(choices.required().size() + split.size());
            budget.use(choices.excluded().size() + split.size());
            pending.push(new CaseChoices(choices.required(), with(choices.excluded(), split)));
            pending.push(new CaseChoices(with(choices.required(), split), choices.excluded()));
        }
        throw new QuestionSelectionException(INSUFFICIENT_CANDIDATES);
    }

    /** Publication checks the same difficulty composition as start without issuing a seed. */
    public static void requireFeasible(Input input) {
        allocate(input, input.eligibleItems().stream().map(Item::id).toList());
    }

    private static List<Allocation> allocations(StratifiedQuotas quotas, Map<UUID, Integer> selected) {
        return selected.entrySet().stream().map(entry ->
                new Allocation(entry.getKey(), quotas.shares().get(entry.getValue()).bucket())).toList();
    }

    private static boolean reachableSize(List<List<Candidate>> cases, int singles, int count, WorkBudget budget) {
        if (singles >= count) return true;
        var reachable = new BitSet();
        reachable.set(0);
        for (var group : cases) {
            var size = group.size();
            if (size > count) continue;
            for (int prior = reachable.previousSetBit(count - size); prior >= 0;
                 prior = reachable.previousSetBit(prior - 1)) {
                budget.use(1);
                reachable.set(prior + size);
            }
            if (reachable.previousSetBit(count) >= count - singles) return true;
        }
        return reachable.previousSetBit(count) >= count - singles;
    }

    private static boolean homogeneous(List<Candidate> group) {
        int bucket = group.get(0).buckets().get(0);
        return group.stream().allMatch(candidate -> candidate.buckets().get(0) == bucket);
    }

    private static Map<UUID, Integer> independentBuckets(List<List<Candidate>> cases, List<Candidate> singles,
                                                         List<Integer> capacities, WorkBudget budget) {
        var buckets = new ArrayList<IndependentBucket>(capacities.size());
        capacities.forEach(count -> buckets.add(new IndependentBucket(count, new ArrayList<>(), new ArrayList<>())));
        cases.forEach(group -> buckets.get(group.get(0).buckets().get(0)).cases().add(group));
        singles.forEach(candidate -> buckets.get(candidate.buckets().get(0)).singles().add(candidate));

        var selected = new HashMap<UUID, Integer>();
        for (int index = 0; index < buckets.size(); index++) {
            for (var candidate : selectBucket(buckets.get(index), budget)) selected.put(candidate.id(), index);
        }
        return selected;
    }

    private static List<Candidate> selectBucket(IndependentBucket bucket, WorkBudget budget) {
        int target = bucket.capacity();
        var groups = bucket.cases();
        var singles = bucket.singles();
        require(target <= singles.size() + groups.stream().mapToInt(List::size).sum(), INSUFFICIENT_CANDIDATES);
        if (groups.isEmpty()) return singles.subList(0, target);

        // Keep work invariant across seeds. The stable sort preserves seed order among equal-sized cases.
        groups.sort(Comparator.comparingInt(List::size));
        var reachable = new BitSet();
        reachable.set(0);
        var lastGroup = new int[target + 1];
        for (int index = 0; index < groups.size(); index++) {
            int size = groups.get(index).size();
            if (size > target) break;
            // Descending totals keep the current whole case from being used twice.
            for (int prior = reachable.previousSetBit(target - size); prior >= 0;
                 prior = reachable.previousSetBit(prior - 1)) {
                budget.use(1);
                int next = prior + size;
                if (!reachable.get(next)) {
                    reachable.set(next);
                    lastGroup[next] = index;
                }
            }
            if (reachable.previousSetBit(target) + singles.size() >= target) break;
        }

        int caseItems = reachable.previousSetBit(target);
        int singleCount = target - caseItems;
        require(singleCount <= singles.size(), INSUFFICIENT_CANDIDATES);
        var selected = new ArrayList<>(singles.subList(0, singleCount));
        for (int remaining = caseItems; remaining > 0; ) {
            var group = groups.get(lastGroup[remaining]);
            selected.addAll(group);
            remaining -= group.size();
        }
        return selected;
    }

    private static Map<UUID, Integer> disjointBuckets(List<List<Candidate>> cases, List<Candidate> singles,
                                                       List<Integer> capacities, WorkBudget budget) {
        int quotaCount = capacities.size();
        var byComposition = new HashMap<List<Integer>, List<List<Candidate>>>();
        for (var group : cases) {
            budget.use(quotaCount);
            var used = new int[quotaCount];
            group.forEach(candidate -> used[candidate.buckets().get(0)]++);
            byComposition.computeIfAbsent(Arrays.stream(used).boxed().toList(), key -> new ArrayList<>()).add(group);
        }
        var types = byComposition.entrySet().stream().map(entry ->
                new CaseType(entry.getKey().stream().mapToInt(Integer::intValue).toArray(), entry.getValue()))
                .sorted((left, right) -> Arrays.compare(left.quotas(), right.quotas())).toList();

        var availableSingles = new int[quotaCount];
        singles.forEach(candidate -> availableSingles[candidate.buckets().get(0)]++);
        var remaining = capacities.stream().mapToInt(Integer::intValue).toArray();
        var copies = planCases(types, availableSingles, remaining, budget);

        // Equal vectors are interchangeable. Only the concrete cases and singles depend on the seed.
        var selected = new HashMap<UUID, Integer>();
        for (int type = 0; type < types.size(); type++) {
            for (var group : types.get(type).groups().subList(0, copies[type]))
                group.forEach(candidate -> selected.put(candidate.id(), candidate.buckets().get(0)));
        }
        for (var candidate : singles) {
            int bucket = candidate.buckets().get(0);
            if (remaining[bucket] > 0) {
                selected.put(candidate.id(), bucket);
                remaining[bucket]--;
            }
        }
        return selected;
    }

    private static int[] planCases(List<CaseType> types, int[] singles, int[] remaining, WorkBudget budget) {
        // Each suffix bounds the most a quota can receive from later case types and singles.
        var available = new int[types.size() + 1][];
        available[types.size()] = singles;
        for (int index = types.size() - 1; index >= 0; index--) {
            var type = types.get(index);
            available[index] = available[index + 1].clone();
            applyCopies(available[index], type, type.groups().size(), budget);
        }
        for (int bucket = 0; bucket < remaining.length; bucket++)
            require(remaining[bucket] <= available[0][bucket], INSUFFICIENT_CANDIDATES);

        var copies = new int[types.size()];
        var minimum = new int[types.size()];
        int index = 0;
        boolean forward = true;
        // One level per composition, with explicit backtracking to keep Java stack usage bounded.
        while (index >= 0 && index < types.size()) {
            var type = types.get(index);
            if (forward) {
                int maximum = type.groups().size();
                int required = 0;
                budget.use(remaining.length);
                for (int bucket = 0; bucket < remaining.length; bucket++) {
                    int contribution = type.quotas()[bucket];
                    // A zero contribution leaves the already checked suffix bound unchanged.
                    if (contribution == 0) continue;
                    maximum = Math.min(maximum, remaining[bucket] / contribution);
                    int deficit = remaining[bucket] - available[index + 1][bucket];
                    if (deficit > 0) required = Math.max(required, (deficit - 1) / contribution + 1);
                }
                copies[index] = maximum;
                minimum[index] = required;
            } else {
                applyCopies(remaining, type, copies[index], budget);
                copies[index]--;
            }
            forward = copies[index] >= minimum[index];
            if (forward) applyCopies(remaining, type, -copies[index], budget);
            index += forward ? 1 : -1;
        }
        require(index == types.size(), INSUFFICIENT_CANDIDATES);
        return copies;
    }

    private static void applyCopies(int[] totals, CaseType type, int copies, WorkBudget budget) {
        budget.use(totals.length);
        for (int bucket = 0; bucket < totals.length; bucket++) totals[bucket] += copies * type.quotas()[bucket];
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
        return Arrays.stream(places).boxed().toList();
    }

    private static Candidate candidate(Item item, StratifiedQuotas quotas, List<Integer> capacities, WorkBudget budget) {
        budget.use(capacities.size());
        var buckets = new ArrayList<Integer>();
        for (int index = 0; index < capacities.size(); index++) {
            if (capacities.get(index) > 0
                    && quotas.shares().get(index).bucket().accepts(item.difficulty(), item.topics())) buckets.add(index);
        }
        return new Candidate(item.id(), buckets);
    }

    private static Map<UUID, Integer> match(List<Candidate> candidates, List<Integer> capacities,
                                             CaseChoices choices, int count, WorkBudget budget) {
        budget.use(candidates.size());
        var matching = new Matching(capacities, budget);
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

    private static List<UUID> splitCase(List<List<UUID>> groups, Set<UUID> selected, WorkBudget budget) {
        for (var group : groups) {
            budget.use(group.size());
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
    private record IndependentBucket(int capacity, List<List<Candidate>> cases, List<Candidate> singles) { }
    private record CaseChoices(Set<UUID> required, Set<UUID> excluded) { }
    private record CaseType(int[] quotas, List<List<Candidate>> groups) { }

    private static final class WorkBudget {
        private int remaining = WORK_LIMIT;

        private void use(int units) {
            require(units <= remaining, SEARCH_LIMIT);
            remaining -= units;
        }
    }

    /** Capacitated bipartite matching. An augmenting path moves earlier dual-tag items when needed. */
    private static final class Matching {
        private final List<Integer> capacities;
        private final List<List<Candidate>> occupied;
        private final WorkBudget budget;
        private int size;

        private Matching(List<Integer> capacities, WorkBudget budget) {
            this.capacities = capacities;
            this.budget = budget;
            occupied = new ArrayList<>(capacities.size());
            capacities.forEach(ignored -> occupied.add(new ArrayList<>()));
        }

        private boolean add(Candidate candidate) {
            if (!augment(candidate)) return false;
            size++;
            return true;
        }

        private boolean augment(Candidate candidate) {
            budget.use(capacities.size());
            var visited = new boolean[capacities.size()];
            var queue = new ArrayDeque<Step>();
            queue.add(new Step(candidate, null, -1, -1));
            while (!queue.isEmpty()) {
                var step = queue.removeFirst();
                budget.use(step.candidate().buckets().size());
                for (int bucket : step.candidate().buckets()) {
                    if (visited[bucket]) continue;
                    visited[bucket] = true;
                    var members = occupied.get(bucket);
                    if (members.size() < capacities.get(bucket)) {
                        members.add(step.candidate());
                        applyPath(step);
                        return true;
                    }
                    budget.use(members.size());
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
