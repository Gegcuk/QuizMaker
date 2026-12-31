package uk.gegc.quizmaker.features.quiz.domain.model.revision;

import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveStrategyConfig.Progress;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveStrategyConfig.Requirement;

import java.util.*;

import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.Reason.*;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.require;

/** Supply proof only. No item identity, answer, or participant-specific data leaves this check. */
public record AdaptiveCoverage(int eligibleTotal, int requiredMinimum, int maximumItems,
                               boolean sufficient, List<Count> counts, Gap gap) {
    public record Count(UUID topicId, Integer difficulty, int eligible) { }
    public record Gap(int position, UUID topicId, Integer difficulty, List<Integer> reserves) { }

    public static final class ProofUnavailable extends RuntimeException {
        private ProofUnavailable() { super("ADAPTIVE_PROOF_UNAVAILABLE"); }
    }

    public static final class Insufficient extends RuntimeException {
        private final Gap gap;
        private Insufficient(Gap gap) {
            super("ADAPTIVE_INSUFFICIENT");
            this.gap = gap;
        }
        public Gap gap() { return gap; }
    }

    public void requireSufficient() {
        if (!sufficient) throw new Insufficient(gap);
    }

    private record Pool(UUID topic, Integer difficulty) {
        boolean admits(QuestionRevision question) {
            return (topic == null || question.topicIds().contains(topic))
                    && (difficulty == null || question.difficultyLevel().grade() == difficulty);
        }
    }

    // Two questions with identical pool membership are interchangeable for every continuation.
    private static final class Stock {
        final int index;
        int remaining;
        int lastStage;
        Stock(int index) { this.index = index; }
    }

    public static AdaptiveCoverage evaluate(QuizRevision revision, AdaptiveStrategyConfig config, Set<UUID> dynamic) {
        require(revision != null && revision.flat() && config != null && dynamic != null, INVALID_CONTENT);
        var exclusions = new HashSet<>(config.excludedQuestionRevisionIds());
        exclusions.addAll(dynamic);
        var questions = new LinkedHashMap<UUID, QuestionRevision>();
        for (var item : revision.items()) {
            var q = item.question();
            var previous = questions.putIfAbsent(q.questionId(), q);
            require(previous == null || previous.id().equals(q.id()), INVALID_CONTENT);
        }
        var ids = new HashSet<UUID>();
        questions.values().forEach(q -> ids.add(q.id()));
        require(ids.containsAll(exclusions), INVALID_CONTENT);

        var pools = new LinkedHashMap<Pool, List<Stock>>();
        var choices = new LinkedHashMap<Requirement, List<List<Stock>>>();
        for (var rule : config.requirements()) {
            choices.computeIfAbsent(rule, r -> r.levels().stream()
                    .map(g -> pools.computeIfAbsent(new Pool(r.topicId(), g), key -> new ArrayList<>())).toList());
        }
        var inventory = new LinkedHashMap<List<Pool>, Stock>();
        int total = 0;
        for (var question : questions.values()) {
            if (exclusions.contains(question.id())) continue;
            require(question.difficultyLevel() != null, INVALID_CONTENT);
            var profile = pools.keySet().stream().filter(p -> p.admits(question)).toList();
            if (profile.isEmpty()) continue;
            total++;
            inventory.computeIfAbsent(profile, keys -> {
                var stock = new Stock(inventory.size());
                keys.forEach(key -> pools.get(key).add(stock));
                return stock;
            }).remaining++;
        }
        var counts = pools.entrySet().stream().map(e -> new Count(e.getKey().topic, e.getKey().difficulty,
                e.getValue().stream().mapToInt(s -> s.remaining).sum())).toList();
        var gap = new Proof(config, choices).check(Progress.START);
        var lengths = lengths(config);
        return new AdaptiveCoverage(total, lengths.getMin(), lengths.getMax(), gap == null, counts, gap);
    }

    private static IntSummaryStatistics lengths(AdaptiveStrategyConfig config) {
        var lengths = new IntSummaryStatistics();
        // Lengths describe the rules even when the supplied bank cannot execute them.
        var frontier = Set.of(Progress.START);
        while (!frontier.isEmpty()) {
            var next = new HashSet<Progress>();
            for (var progress : frontier) {
                if (progress.stopped()) lengths.accept(progress.answered());
                else {
                    next.add(config.advance(progress, false));
                    next.add(config.advance(progress, true));
                }
            }
            frontier = next;
        }
        return lengths;
    }

    private static final class Proof {
        private record State(Progress progress, List<Integer> consumed) { }
        private final AdaptiveStrategyConfig config;
        private final Map<Requirement, List<List<Stock>>> choices;
        private final Set<State> proven = new HashSet<>();
        private final List<Stock> path = new ArrayList<>();

        Proof(AdaptiveStrategyConfig config, Map<Requirement, List<List<Stock>>> choices) {
            this.config = config;
            this.choices = choices;
            if (config.staircase() != null) {
                var rules = config.requirements();
                for (int i = 0; i < rules.size(); i++)
                    for (var pool : choices.get(rules.get(i)))
                        for (var stock : pool) stock.lastStage = i;
            }
        }

        Gap check(Progress progress) {
            if (progress.stopped()) return null;
            Requirement rule = config.required(progress);
            // Past-only pools cannot affect a later stage. Keep shared pools until their last possible use.
            var state = new State(progress, path.stream().filter(s -> s.lastStage >= progress.stage())
                    .map(s -> s.index).sorted().toList());
            if (proven.contains(state)) return null;
            // Bound work on pathological overlaps. An incomplete proof never certifies a bank.
            if (proven.size() >= 100_000) throw new ProofUnavailable();
            for (var level : choices.get(rule)) {
                boolean supplied = false;
                for (var stock : level) {
                    if (stock.remaining == 0) continue;
                    supplied = true;
                    stock.remaining--;
                    path.add(stock);
                    Gap gap = check(config.advance(progress, false));
                    if (gap == null) gap = check(config.advance(progress, true));
                    if (gap != null) return gap;
                    path.remove(path.size() - 1);
                    stock.remaining++;
                }
                if (supplied) {
                    proven.add(state);
                    return null; // Lower-priority reserves are unreachable until this level is empty.
                }
            }
            return new Gap(progress.answered() + 1, rule.topicId(), rule.difficulty(), rule.reserves());
        }
    }
}
