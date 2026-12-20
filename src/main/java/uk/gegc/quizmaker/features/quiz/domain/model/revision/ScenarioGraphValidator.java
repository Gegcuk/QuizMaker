package uk.gegc.quizmaker.features.quiz.domain.model.revision;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraph.EdgeType.DEFAULT;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraph.NodeType.ITEM;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraph.NodeType.TERMINAL;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraphValidationException.Reason.*;

/** Compiles selectable routes for publication and execution. Exact replay uses the stored decision. */
public final class ScenarioGraphValidator {
    private static final int MAX_NODES = 1_024;
    private static final int MAX_EDGES = 4_096;
    private static final int MAX_PATH_NODES = 768;
    private static final int MAX_CONDITION_BYTES = 256;
    private static final int MAX_EXTENDED_CONDITION_BYTES = 16_384;
    private static final int MAX_TOTAL_CONDITION_BYTES = 256 * 1_024;
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
                    .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(24).build()).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

    private enum Visit { ACTIVE, COMPLETE }

    private record Transition(int index, int target, ScenarioGraph.Edge edge) { }
    private record RankedTransition(Transition transition, Integer priority) { }
    private record ExtendedTransition(Transition transition, Integer priority, ScenarioPredicate predicate) { }
    private record ExtendedCondition(Integer priority, ScenarioPredicate predicate) { }

    private ScenarioGraphValidator() { }

    public record StoredRule(int version, String score, Integer priority, ScenarioPredicate predicate) {
        @Override public String toString() { return "ScenarioRule[redacted]"; }
    }

    /** Reads an authored rule for inspection without evaluating it or changing the retained graph. */
    public static StoredRule readRule(ScenarioGraph.Edge edge) {
        if (edge.type() == ScenarioGraph.EdgeType.DEFAULT) return null;
        if (Integer.valueOf(1).equals(edge.conditionVersion())) {
            conditionSize(edge.condition(), "condition", MAX_CONDITION_BYTES);
            var rule = ScenarioConditionV1.parse(edge.condition(), "condition");
            return new StoredRule(1, rule.score().name(), rule.priority(), null);
        }
        if (Integer.valueOf(2).equals(edge.conditionVersion())) {
            conditionSize(edge.condition(), "condition", MAX_EXTENDED_CONDITION_BYTES);
            var rule = extendedCondition(edge.condition(), "condition");
            ScenarioPredicate.validate(rule.predicate(), "condition");
            return new StoredRule(2, null, rule.priority(), rule.predicate());
        }
        throw new ScenarioGraphValidationException(INVALID_CONDITION, "condition");
    }

    public static void validateForPublication(ScenarioGraph graph) {
        compile(graph, true, Map.of(), List.of());
    }

    public static void validateForPublication(QuizRevision revision) {
        compile(revision.scenarioGraph(), true, optionCounts(revision.items()), revision.items());
    }

    public static Routes compile(QuizRevision revision) {
        return compile(revision.scenarioGraph(), optionCounts(revision.items()));
    }

    public static Routes compile(ScenarioGraph graph) {
        return compile(graph, Map.of());
    }

    /** The option counts are for exact sealed source items whose predicates were bound at publication. */
    public static Routes compile(ScenarioGraph graph, Map<UUID, Integer> optionCounts) {
        return compile(graph, false, optionCounts, List.of());
    }

    private static Map<UUID, Integer> optionCounts(List<QuizRevision.Item> items) {
        return items.stream().collect(Collectors.toMap(QuizRevision.Item::id, item -> item.question().options().size()));
    }

    private static Routes compile(ScenarioGraph graph, boolean publishing, Map<UUID, Integer> optionCounts,
                                  List<QuizRevision.Item> publicationItems) {
        int size = graph.nodes().size();
        if (size > MAX_NODES) throw new ScenarioGraphValidationException(NODE_LIMIT, "nodes");
        if (graph.edges().size() > MAX_EDGES) throw new ScenarioGraphValidationException(EDGE_LIMIT, "edges");

        Map<UUID, Integer> indexes = new HashMap<>();
        List<List<Transition>> outgoing = new ArrayList<>(size);
        for (int node = 0; node < size; node++) {
            indexes.put(graph.nodes().get(node).id(), node);
            outgoing.add(new ArrayList<>());
        }
        for (int edge = 0; edge < graph.edges().size(); edge++) {
            var value = graph.edges().get(edge);
            outgoing.get(indexes.get(value.fromNodeId())).add(new Transition(edge, indexes.get(value.toNodeId()), value));
        }

        var routes = new HashMap<UUID, Choices>();
        var extended = new HashMap<UUID, Fork>();
        var selectable = collectSelectableTransitions(graph, outgoing, routes, extended);
        var topological = topologicalOrder(outgoing);
        int entry = indexes.get(graph.entryNodeId());
        validateDeclaredDepth(entry, outgoing, topological);
        var compiled = new Routes(routes, extended);
        var questions = publicationItems.stream().collect(Collectors.toMap(QuizRevision.Item::id, QuizRevision.Item::question));
        if (!questions.isEmpty()) compiled.validateSelectionOptions(graph, indexes, questions);
        excludeLosingTransitions(graph, selectable, extended, optionCounts, indexes, entry, topological);
        // Retained v2 graphs may contain nodes that were reachable only in an earlier analysis.
        validateSelectablePaths(graph, entry, selectable, topological, publishing || extended.isEmpty());
        validateReferences(graph, indexes, entry, selectable, topological, extended);
        if (!questions.isEmpty()) compiled.validateRoutingChoices(graph, indexes, questions);
        return compiled;
    }

    private static void excludeLosingTransitions(ScenarioGraph graph, List<List<Transition>> selectable,
            Map<UUID, Fork> extended, Map<UUID, Integer> optionCounts, Map<UUID, Integer> indexes,
            int entry, Iterable<Integer> topological) {
        if (extended.isEmpty()) return;
        var countsByNode = new HashMap<UUID, Integer>();
        var optionsByNode = new HashMap<UUID, Set<UUID>>();
        for (int node = 0; node < graph.nodes().size(); node++) {
            var fork = extended.get(graph.nodes().get(node).id());
            if (fork == null) continue;
            for (var source : fork.selections().entrySet()) {
                Integer index = indexes.get(source.getKey());
                if (index == null || graph.nodes().get(index).type() != ITEM)
                    throw new ScenarioGraphValidationException(INVALID_CONDITION, nodePath(node));
                var count = optionCounts.get(graph.nodes().get(index).itemId());
                if (count != null) countsByNode.put(source.getKey(), count);
                for (var selection : source.getValue()) {
                    if (selection.operator() == ScenarioPredicate.SelectionOperator.IS) {
                        optionsByNode.computeIfAbsent(source.getKey(), ignored -> new HashSet<>())
                                .add(selection.optionIds().get(0));
                    }
                }
            }
        }

        var choices = new ScenarioRuleCoverage.SingleChoices(optionsByNode, countsByNode);
        var arrivals = new BitSet[selectable.size()];
        arrivals[entry] = choices.initial();
        for (int node : topological) {
            var incoming = arrivals[node];
            if (incoming == null) continue;
            var fork = extended.get(graph.nodes().get(node).id());
            if (fork == null) {
                for (var next : selectable.get(node)) mergeChoices(arrivals, next.target(), incoming);
                continue;
            }
            var coverage = new ScenarioRuleCoverage(fork.rules().stream().map(ExtendedTransition::predicate).toList(),
                    choices, incoming);
            var reachable = new ArrayList<Transition>();
            for (var rule : fork.rules()) {
                var after = coverage.winningChoices(rule.predicate());
                if (after != null) {
                    reachable.add(rule.transition());
                    mergeChoices(arrivals, rule.transition().target(), after);
                }
            }
            var fallback = coverage.defaultChoices();
            if (fallback != null) {
                var transition = selectable.get(node).stream().filter(next -> next.edge().type() == DEFAULT)
                        .findFirst().orElseThrow();
                reachable.add(transition);
                mergeChoices(arrivals, transition.target(), fallback);
            }
            selectable.set(node, reachable);
        }
    }

    private static void mergeChoices(BitSet[] arrivals, int node, BitSet choices) {
        // A choice is possible after a merge if it was possible on any incoming path.
        if (arrivals[node] == null) arrivals[node] = (BitSet) choices.clone();
        else arrivals[node].or(choices);
    }

    public enum Evidence { NO_ACCEPTED_ANSWER, FULL_CREDIT, NOT_FULL_CREDIT }

    private record Choices(ScenarioGraph.Edge full, ScenarioGraph.Edge notFull, ScenarioGraph.Edge unconditional) { }
    private record Fork(List<ExtendedTransition> rules, ScenarioGraph.Edge fallback,
                        Map<UUID, Set<ScenarioPredicate.Selection>> selections, boolean points) { }

    public static final class Routes {
        private final Map<UUID, Choices> bySource;
        private final Map<UUID, Fork> extended;
        private final Set<UUID> requiredResponses;

        private Routes(Map<UUID, Choices> bySource, Map<UUID, Fork> extended) {
            this.bySource = Map.copyOf(bySource);
            this.extended = Map.copyOf(extended);
            this.requiredResponses = extended.values().stream().flatMap(fork -> fork.selections().keySet().stream())
                    .collect(Collectors.toUnmodifiableSet());
        }

        /** Empty means wait at a conditional fork. An unknown or terminal source cannot advance. */
        public Optional<ScenarioGraph.Edge> select(UUID source, Evidence evidence) {
            if (extended.containsKey(source)) {
                if (evidence == Evidence.NO_ACCEPTED_ANSWER) return Optional.empty();
                throw new IllegalArgumentException("Extended scenario evidence required");
            }
            var choices = bySource.get(source);
            if (choices == null || evidence == null) throw new IllegalArgumentException("Invalid scenario transition");
            return Optional.ofNullable(switch (evidence) {
                case NO_ACCEPTED_ANSWER -> requiredResponses.contains(source) ? null : choices.unconditional();
                case FULL_CREDIT -> choices.full();
                case NOT_FULL_CREDIT -> choices.notFull();
            });
        }

        public boolean extended(UUID node) { return extended.containsKey(node); }

        public boolean usesCurrentScore(UUID node) { return bySource.get(node).unconditional() == null; }

        public Set<UUID> selectionSources(UUID node) { return extended.get(node).selections().keySet(); }

        public boolean usesPoints(UUID node) { return extended.get(node).points(); }

        public ScenarioGraph.Edge selectExtended(UUID source, ScenarioPredicate.Evidence evidence) {
            var fork = extended.get(source);
            if (!evidence.selections().keySet().containsAll(fork.selections().keySet())
                    || fork.points() && evidence.points() == null)
                throw new IllegalArgumentException("Missing scenario evidence");
            return fork.rules().stream().filter(rule -> rule.predicate().matches(evidence))
                    .findFirst().map(rule -> rule.transition().edge()).orElse(fork.fallback());
        }

        private void validateSelectionOptions(ScenarioGraph graph, Map<UUID, Integer> indexes,
                                              Map<UUID, QuestionRevision> questions) {
            if (extended.isEmpty()) return;
            var optionsByItem = new HashMap<UUID, Set<UUID>>();
            for (int index = 0; index < graph.nodes().size(); index++) {
                var fork = extended.get(graph.nodes().get(index).id());
                if (fork == null) continue;
                for (var entry : fork.selections().entrySet()) {
                    Integer sourceIndex = indexes.get(entry.getKey());
                    if (sourceIndex == null || graph.nodes().get(sourceIndex).type() != ITEM)
                        throw new ScenarioGraphValidationException(INVALID_CONDITION, nodePath(index));
                    var source = graph.nodes().get(sourceIndex);
                    var question = questions.get(source.itemId());
                    var options = optionsByItem.computeIfAbsent(source.itemId(), ignored ->
                            question.options().stream().map(QuestionRevision.Option::id).collect(Collectors.toSet()));
                    for (var rule : entry.getValue()) {
                        var type = rule.operator() == ScenarioPredicate.SelectionOperator.IS
                                ? QuestionType.MCQ_SINGLE : QuestionType.MCQ_MULTI;
                        if (question.type() != type || !options.containsAll(rule.optionIds()))
                            throw new ScenarioGraphValidationException(INVALID_CONDITION, "edges");
                    }
                }
            }
        }

        private void validateRoutingChoices(ScenarioGraph graph, Map<UUID, Integer> indexes,
                                            Map<UUID, QuestionRevision> questions) {
            var first = graph.nodes().get(indexes.get(graph.entryNodeId()));
            while (first.type() == ScenarioGraph.NodeType.ROUTING) {
                first = graph.nodes().get(indexes.get(select(first.id(), Evidence.NO_ACCEPTED_ANSWER).orElseThrow().toNodeId()));
            }
            for (int i = 0; i < graph.nodes().size(); i++) {
                var node = graph.nodes().get(i);
                if (node.type() == ITEM && questions.get(node.itemId()).routingChoice()
                        && (graph.schemaVersion() != 2 || node.equals(first) || !extended(node.id()) && usesCurrentScore(node.id())))
                    throw new ScenarioGraphValidationException(INVALID_CONDITION_SOURCE, nodePath(i));
            }
        }
    }

    private static List<List<Transition>> collectSelectableTransitions(ScenarioGraph graph,
            List<List<Transition>> outgoing, Map<UUID, Choices> routes, Map<UUID, Fork> extended) {
        List<List<Transition>> selectable = new ArrayList<>(outgoing.size());
        int conditionBytes = 0;
        for (int nodeIndex = 0; nodeIndex < graph.nodes().size(); nodeIndex++) {
            var node = graph.nodes().get(nodeIndex);
            var transitions = outgoing.get(nodeIndex);
            if (node.type() == TERMINAL) {
                if (!transitions.isEmpty()) {
                    throw new ScenarioGraphValidationException(TERMINAL_HAS_TRANSITIONS, edgePath(transitions.get(0)));
                }
                selectable.add(List.of());
                continue;
            }

            Transition fallback = null;
            var rules = new ArrayList<ExtendedTransition>();
            Map<ScenarioConditionV1.Score, RankedTransition> winners = new EnumMap<>(ScenarioConditionV1.Score.class);
            Map<ScenarioConditionV1.Score, Set<Integer>> scorePriorities = new EnumMap<>(ScenarioConditionV1.Score.class);
            for (var transition : transitions) {
                var edge = transition.edge();
                if (edge.type() == DEFAULT) {
                    if (fallback != null) throw new ScenarioGraphValidationException(MULTIPLE_DEFAULTS, edgePath(transition));
                    fallback = transition;
                    continue;
                }

                String path = edgePath(transition) + ".condition";
                if (node.type() != ITEM) throw new ScenarioGraphValidationException(INVALID_CONDITION_SOURCE, path);
                if (edge.conditionVersion() != 1 && !(edge.conditionVersion() == 2 && graph.schemaVersion() == 2)) {
                    throw new ScenarioGraphValidationException(UNSUPPORTED_CONDITION_VERSION,
                            edgePath(transition) + ".conditionVersion");
                }
                conditionBytes += conditionSize(edge.condition(), path,
                        edge.conditionVersion() == 1 ? MAX_CONDITION_BYTES : MAX_EXTENDED_CONDITION_BYTES);
                if (conditionBytes > MAX_TOTAL_CONDITION_BYTES) {
                    throw new ScenarioGraphValidationException(TOTAL_CONDITION_SIZE_LIMIT, path);
                }
                if (edge.conditionVersion() == 2) {
                    var condition = extendedCondition(edge.condition(), path);
                    rules.add(new ExtendedTransition(transition, condition.priority(), condition.predicate()));
                    continue;
                }
                var condition = ScenarioConditionV1.parse(edge.condition(), path);
                validatePriority(scorePriorities, condition, path);
                // A second condition for the same score has an explicit priority on both edges.
                var winner = winners.get(condition.score());
                if (winner == null || condition.priority() < winner.priority()) {
                    winners.put(condition.score(), new RankedTransition(transition, condition.priority()));
                }
            }
            if (fallback == null) throw new ScenarioGraphValidationException(MISSING_DEFAULT, nodePath(nodeIndex));
            if (!rules.isEmpty()) {
                if (!winners.isEmpty()) throw new ScenarioGraphValidationException(INVALID_CONDITION, nodePath(nodeIndex));
                extended.put(node.id(), compileFork(rules, fallback.edge()));
                var possible = new ArrayList<Transition>();
                rules.forEach(rule -> possible.add(rule.transition()));
                possible.add(fallback);
                selectable.add(possible);
                continue;
            }

            var full = winners.get(ScenarioConditionV1.Score.FULL_CREDIT);
            var notFull = winners.get(ScenarioConditionV1.Score.NOT_FULL_CREDIT);
            routes.put(node.id(), new Choices(full == null ? fallback.edge() : full.transition().edge(),
                    notFull == null ? fallback.edge() : notFull.transition().edge(),
                    winners.isEmpty() ? fallback.edge() : null));

            List<Transition> possible = new ArrayList<>(ScenarioConditionV1.Score.values().length);
            for (var winner : winners.values()) possible.add(winner.transition());
            if (winners.size() < ScenarioConditionV1.Score.values().length) possible.add(fallback);
            selectable.add(possible);
        }
        return selectable;
    }

    private static int conditionSize(String value, String path, int max) {
        // For well-formed Unicode, the UTF-8 byte count is at least the UTF-16 code unit count.
        if (value.length() > max) throw new ScenarioGraphValidationException(CONDITION_SIZE_LIMIT, path);
        int bytes = value.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > max) throw new ScenarioGraphValidationException(CONDITION_SIZE_LIMIT, path);
        return bytes;
    }

    private static ExtendedCondition extendedCondition(String json, String path) {
        try {
            var value = JSON.readValue(json, ExtendedCondition.class);
            if (value != null && value.predicate() != null && (value.priority() == null || value.priority() >= 0))
                return value;
        } catch (JsonProcessingException ignored) {
            // Raw predicates are private author input.
        }
        throw new ScenarioGraphValidationException(INVALID_CONDITION, path);
    }

    private static Fork compileFork(List<ExtendedTransition> rules, ScenarioGraph.Edge fallback) {
        var priorities = new HashSet<Integer>();
        var sources = new HashMap<UUID, Set<ScenarioPredicate.Selection>>();
        boolean points = false;
        for (var rule : rules) {
            var path = edgePath(rule.transition()) + ".condition";
            if (rules.size() > 1 && (rule.priority() == null || !priorities.add(rule.priority())))
                throw new ScenarioGraphValidationException(AMBIGUOUS_CONDITIONS, path + ".priority");
            var required = ScenarioPredicate.validate(rule.predicate(), path);
            required.selections().forEach((id, entries) -> sources.computeIfAbsent(id, ignored -> new HashSet<>()).addAll(entries));
            points |= required.points();
        }
        rules.sort(Comparator.comparingInt(rule -> rule.priority() == null ? 0 : rule.priority()));
        return new Fork(List.copyOf(rules), fallback, sources, points);
    }

    private static void validateReferences(ScenarioGraph graph, Map<UUID, Integer> indexes, int entry,
            List<List<Transition>> selectable, Iterable<Integer> topological, Map<UUID, Fork> extended) {
        if (extended.isEmpty()) return;
        var commonPrefix = new BitSet[selectable.size()];
        commonPrefix[entry] = new BitSet();
        for (int i : topological) {
            var seen = commonPrefix[i];
            if (seen == null) continue;
            var node = graph.nodes().get(i);
            if (node.type() == ITEM) seen.set(i);
            var fork = extended.get(node.id());
            if (fork != null) {
                for (var source : fork.selections().keySet()) {
                    Integer index = indexes.get(source);
                    if (index == null || !seen.get(index))
                        throw new ScenarioGraphValidationException(INVALID_CONDITION, nodePath(i));
                }
            }
            for (var next : selectable.get(i)) {
                if (commonPrefix[next.target()] == null) commonPrefix[next.target()] = (BitSet) seen.clone();
                else commonPrefix[next.target()].and(seen);
            }
        }
    }

    private static void validatePriority(Map<ScenarioConditionV1.Score, Set<Integer>> scorePriorities,
                                         ScenarioConditionV1 condition, String path) {
        // In v1 two predicates can both match exactly when they test the same score outcome.
        Set<Integer> priorities = scorePriorities.computeIfAbsent(condition.score(), ignored -> new HashSet<>());
        Integer priority = condition.priority();
        if ((!priorities.isEmpty() && (priority == null || priorities.contains(null))) || !priorities.add(priority)) {
            throw new ScenarioGraphValidationException(AMBIGUOUS_CONDITIONS, path + ".priority");
        }
    }

    private static ArrayDeque<Integer> topologicalOrder(List<List<Transition>> outgoing) {
        var stack = new ArrayDeque<Integer>();
        var topological = new ArrayDeque<Integer>();
        var visits = new Visit[outgoing.size()];
        var nextEdge = new int[outgoing.size()];
        // The cycle rule applies to every declared edge, including edges that cannot win.
        for (int start = 0; start < outgoing.size(); start++) {
            if (visits[start] != null) continue;
            stack.push(start);
            visits[start] = Visit.ACTIVE;
            while (!stack.isEmpty()) {
                int node = stack.peek();
                var edges = outgoing.get(node);
                if (nextEdge[node] == edges.size()) {
                    visits[node] = Visit.COMPLETE;
                    topological.addFirst(stack.pop());
                    continue;
                }
                var transition = edges.get(nextEdge[node]++);
                int target = transition.target();
                if (visits[target] == Visit.ACTIVE) throw new ScenarioGraphValidationException(CYCLE, edgePath(transition));
                if (visits[target] == null) {
                    visits[target] = Visit.ACTIVE;
                    stack.push(target);
                }
            }
        }
        return topological;
    }

    private static void validateDeclaredDepth(int entry, List<List<Transition>> outgoing, Iterable<Integer> topological) {
        // Reverse finishing order visits all predecessors before a shared successor.
        var longest = new int[outgoing.size()];
        longest[entry] = 1;
        for (int node : topological) {
            if (longest[node] == 0) continue;
            for (var transition : outgoing.get(node)) {
                int length = longest[node] + 1;
                if (length > MAX_PATH_NODES) throw new ScenarioGraphValidationException(PATH_LIMIT, edgePath(transition));
                int target = transition.target();
                longest[target] = Math.max(longest[target], length);
            }
        }
    }

    private static void validateSelectablePaths(ScenarioGraph graph, int entry, List<List<Transition>> selectable,
                                                Iterable<Integer> topological, boolean requireAll) {
        Map<UUID, Integer> itemIndexes = new HashMap<>();
        var precedingItems = new BitSet[selectable.size()];
        precedingItems[entry] = new BitSet();
        for (int node : topological) {
            var seen = precedingItems[node];
            if (seen == null) continue;

            UUID itemId = graph.nodes().get(node).itemId();
            if (itemId != null) {
                int item = itemIndexes.computeIfAbsent(itemId, ignored -> itemIndexes.size());
                if (seen.get(item)) throw new ScenarioGraphValidationException(REPEATED_ITEM_ON_PATH, nodePath(node) + ".itemId");
                seen.set(item);
            }

            // Each bit means at least one incoming path saw that item. Merging paths preserves
            // this fact without treating items in mutually exclusive branches as a repeat.
            for (var transition : selectable.get(node)) {
                int target = transition.target();
                if (precedingItems[target] == null) precedingItems[target] = (BitSet) seen.clone();
                else precedingItems[target].or(seen);
            }
        }
        if (requireAll) {
            for (int node = 0; node < precedingItems.length; node++) {
                if (precedingItems[node] == null) throw new ScenarioGraphValidationException(UNREACHABLE_NODE, nodePath(node));
            }
        }
    }

    private static String edgePath(Transition transition) { return "edges[" + transition.index() + "]"; }

    private static String nodePath(int index) { return "nodes[" + index + "]"; }
}
