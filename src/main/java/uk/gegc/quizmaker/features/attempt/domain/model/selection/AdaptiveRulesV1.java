package uk.gegc.quizmaker.features.attempt.domain.model.selection;

import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveStrategyConfig;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveStrategyConfig.Requirement;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelectionException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelectionException.require;

/** Deterministic mastery selection. No I/O, mutable service state, randomness or client input. */
public final class AdaptiveRulesV1 implements AdaptiveStrategy {
    @Override
    public Decision decide(Input input) {
        require(input != null, INVALID_INPUT);
        var config = input.configuration();
        // A valid staged publication may stop after one answer. Never apply mastery rules to it.
        require(config.version() == 1, UNSUPPORTED_STRATEGY_VERSION);
        var answers = input.accepted();
        require(answers.size() <= AdaptiveStrategyConfig.MAX, INVALID_INPUT);

        var excluded = exclusions(input);
        var candidates = input.bank().candidates();
        var responses = new HashSet<UUID>();
        Requirement rule = config.first();
        SelectionReason reason = SelectionReason.FIRST;
        int correct = 0;
        // Reconstruct the exact prefix from the original bank, never a newly filtered remainder.
        // At most 20 passes, with a bounded (four-grade) reserve list.
        for (int i = 0; i < answers.size(); i++) {
            var answer = answers.get(i);
            require(answer.attemptId().equals(input.reference().attemptId()) && answer.position() == i
                    && responses.add(answer.responseId()), INVALID_INPUT);
            var expected = choose(candidates, excluded, rule);
            require(expected != null && expected.sourceItemId().equals(answer.sourceItemId()), INVALID_INPUT);
            excluded.add(expected.questionRevisionId());
            if (answer.correct()) correct++;
            int count = i + 1;
            boolean mastered = AdaptiveStrategyConfig.reachedMastery(count, correct);
            if (mastered || count == AdaptiveStrategyConfig.MAX) {
                require(count == answers.size(), INVALID_INPUT);
                return new Stopped(evidence(input), mastered ? StopReason.MASTERY : StopReason.ITEM_LIMIT);
            }
            rule = answer.correct() ? config.afterCorrect() : config.afterIncorrect();
            reason = answer.correct() ? SelectionReason.AFTER_CORRECT : SelectionReason.AFTER_INCORRECT;
        }

        return next(input, excluded, rule, reason);
    }

    /** Check only the proposed suffix using the same ordering, exclusions and reserve priorities. */
    public static boolean matchesSelection(Input input, Selected proposed) {
        var config = input.configuration();
        require(config.version() == 1, UNSUPPORTED_STRATEGY_VERSION);
        var excluded = exclusions(input);
        var answers = input.accepted();
        if (answers.isEmpty()) return proposed.equals(next(input, excluded, config.first(), SelectionReason.FIRST));
        var used = new HashSet<UUID>();
        for (var answer : answers) used.add(answer.sourceItemId());
        for (var candidate : input.bank().candidates()) {
            if (used.remove(candidate.sourceItemId())) excluded.add(candidate.questionRevisionId());
        }
        if (!used.isEmpty()) return false;
        boolean correct = answers.get(answers.size() - 1).correct();
        return proposed.equals(next(input, excluded, correct ? config.afterCorrect() : config.afterIncorrect(),
                correct ? SelectionReason.AFTER_CORRECT : SelectionReason.AFTER_INCORRECT));
    }

    private static Set<UUID> exclusions(Input input) {
        var excluded = new HashSet<>(input.configuration().excludedQuestionRevisionIds());
        excluded.addAll(input.excludedAtStart());
        validateSupply(input.bank().candidates(), excluded);
        return excluded;
    }

    private static Decision next(Input input, Set<UUID> excluded, Requirement rule, SelectionReason reason) {
        var selected = choose(input.bank().candidates(), excluded, rule);
        if (selected == null) return new NoEligibleItem(evidence(input));
        return new Selected(evidence(input), selected.sourceItemId(), reason,
                rule.difficulty(), selected.difficulty().grade());
    }

    private static void validateSupply(List<Candidate> candidates, Set<UUID> excluded) {
        var missing = new HashSet<>(excluded);
        for (var candidate : candidates) {
            // Match AdaptiveCoverage: exclusions are exact question revisions, never item IDs.
            if (!missing.remove(candidate.questionRevisionId())) require(candidate.difficulty() != null, INVALID_ITEM);
        }
        require(missing.isEmpty(), UNKNOWN_ITEM);
    }

    private static Candidate choose(List<Candidate> candidates, Set<UUID> excluded, Requirement rule) {
        Candidate reserve = null;
        int best = rule.reserves().size();
        // The bank is in ascending authoredPosition. Keep the first item at each priority.
        for (var candidate : candidates) {
            if (excluded.contains(candidate.questionRevisionId()) || !candidate.topicIds().contains(rule.topicId()))
                continue;
            int grade = candidate.difficulty().grade();
            if (grade == rule.difficulty()) return candidate;
            int priority = rule.reserves().indexOf(grade);
            if (priority >= 0 && priority < best) {
                best = priority;
                reserve = candidate;
            }
        }
        return reserve;
    }

    private static Evidence evidence(Input input) {
        return new Evidence(input.version(), input.configuration().version(), input.reference(),
                input.configuration().fingerprint(input.reference().quizRevisionId()),
                input.accepted().stream().map(Accepted::responseId).toList());
    }
}
