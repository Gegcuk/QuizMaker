package uk.gegc.quizmaker.features.attempt.application.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import uk.gegc.quizmaker.features.attempt.application.ProgressiveFormAppendPort;
import uk.gegc.quizmaker.features.attempt.application.StableResponseNormalizer;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.domain.model.form.ProgressiveFormAppend;
import uk.gegc.quizmaker.features.attempt.domain.model.form.ProgressiveFormAppendPlanner;
import uk.gegc.quizmaker.features.attempt.domain.model.ordering.AnswerOptionOrder;
import uk.gegc.quizmaker.features.attempt.domain.model.ordering.FormOptionOrder;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveDecisionException;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveHistory;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveRulesV1;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveStrategy.*;
import uk.gegc.quizmaker.features.attempt.domain.repository.AdaptiveDecisionRepository;
import uk.gegc.quizmaker.features.question.application.contract.ResolvedQuestionContracts;
import uk.gegc.quizmaker.features.question.application.contract.v1.SupportedQuestionContracts;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveStrategyConfig;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;

import java.util.*;
import java.util.stream.Collectors;

import static uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveDecisionException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveDecisionException.require;

/** Invocation-local immutable revision and verified prefix. Never used to recover a saved result. */
final class AdaptiveSelectionWork implements ProgressiveFormAppendPort {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private final AdaptiveDecisionRepository store;
    private final FixedForm form;
    private final FormOptionOrder order;
    private final Map<UUID, QuizRevision.Item> items;
    private final Map<UUID, ResolvedQuestionContracts> bindings;

    AdaptiveSelectionWork(AdaptiveDecisionRepository store, FixedForm form, FormOptionOrder order, QuizRevision revision,
                          Map<UUID, ResolvedQuestionContracts> bindings) {
        this.store = store;
        this.form = form;
        this.order = order;
        this.items = revision.items().stream().collect(Collectors.toMap(QuizRevision.Item::id, i -> i));
        this.bindings = bindings;
    }

    private ResolvedQuestionContracts binding(UUID source) {
        var item = items.get(source);
        require(item != null, CORRUPT);
        var pair = bindings.get(item.question().id());
        require(pair != null && pair.binding().equals(SupportedQuestionContracts.binding(item.question())), CORRUPT);
        return pair;
    }

    record VerifiedAnswers(List<Accepted> accepted, AdaptiveHistory.ResponseRef latest) { }

    VerifiedAnswers accepted(AdaptiveHistory.Scope scope, AdaptiveHistory history, UUID lastResponse) {
        var answers = store.answers(scope);
        require(answers.size() == form.items().size(), STALE);
        var orders = order.items().stream().collect(Collectors.toMap(FormOptionOrder.Item::formItemId, i -> i));
        var accepted = new ArrayList<Accepted>();
        for (int i = 0; i < answers.size(); i++) {
            var answer = answers.get(i);
            var item = form.items().get(i);
            var pair = binding(item.sourceItemId());
            require(item.id().equals(answer.item()) && pair.binding().equals(orders.get(item.id()).binding())
                    && pair.binding().questionRevisionId().equals(answer.question())
                    && pair.binding().response().equals(answer.contract()), CORRUPT);
            if (i == answers.size() - 1) require(answer.reference().id().equals(lastResponse), CONFLICT);
            var question = items.get(item.sourceItemId()).question();
            try {
                var response = JSON.readTree(answer.normalized());
                pair.response().validate(question, response);
                StableResponseNormalizer.validateAcceptedBinding(question, pair, response);
                var score = pair.scoring().score(question, response);
                boolean correct = score.earned().compareTo(score.possible()) == 0;
                if (i + 1 < history.count()) {
                    // The next selection records how this answer was interpreted at the time.
                    var prior = history.steps().get(i + 1);
                    var reason = correct ? SelectionReason.AFTER_CORRECT : SelectionReason.AFTER_INCORRECT;
                    require(answer.reference().equals(prior.response()) && reason.name().equals(prior.reason()), CORRUPT);
                }
                accepted.add(new Accepted(scope.attempt(), answer.reference().id(), item.sourceItemId(), i, correct));
            } catch (JsonProcessingException | RuntimeException invalid) { throw new AdaptiveDecisionException(CORRUPT); }
        }
        return new VerifiedAnswers(List.copyOf(accepted), answers.isEmpty() ? null : answers.get(answers.size() - 1).reference());
    }

    static void validate(Input input, Decision decision) {
        var config = input.configuration();
        var evidence = new Evidence(input.version(), config.version(), input.reference(),
                config.fingerprint(input.reference().quizRevisionId()), input.accepted().stream().map(Accepted::responseId).toList());
        require(decision != null && evidence.equals(decision.evidence()), CORRUPT);
        if (decision instanceof NoEligibleItem) throw new AdaptiveDecisionException(NO_ELIGIBLE_ITEM);
        int count = input.accepted().size();
        if (config.version() == 1) {
            int hits = (int) input.accepted().stream().filter(Accepted::correct).count();
            boolean mastery = AdaptiveStrategyConfig.reachedMastery(count, hits);
            if (mastery || count == AdaptiveStrategyConfig.MAX) {
                require(decision instanceof Stopped stop
                        && stop.reason() == (mastery ? StopReason.MASTERY : StopReason.ITEM_LIMIT), CORRUPT);
                return;
            }
            require(decision instanceof Selected selected && AdaptiveRulesV1.matchesSelection(input, selected), CORRUPT);
            return;
        }
        var correctness = input.accepted().stream().map(Accepted::correct).toList();
        if (decision instanceof Stopped stop) {
            require(count > 0 && (stop.reason() == StopReason.ITEM_LIMIT && count == AdaptiveStrategyConfig.MAX
                    || stop.reason() == StopReason.SCORE_THRESHOLD && config.staircase().reachesScoreStop(correctness)), CORRUPT);
            return;
        }
        require(config.staircase().canContinue(correctness), CORRUPT);
        var chosen = (Selected) decision;
        var candidate = input.bank().candidates().stream().filter(i -> i.sourceItemId().equals(chosen.sourceItemId()))
                .findFirst().orElseThrow(() -> new AdaptiveDecisionException(CORRUPT));
        var reason = count == 0 ? SelectionReason.FIRST
                : input.accepted().get(count - 1).correct() ? SelectionReason.AFTER_CORRECT : SelectionReason.AFTER_INCORRECT;
        require(chosen.reason() == reason && candidate.difficulty() != null
                && candidate.difficulty().grade() == chosen.selectedGrade()
                && !input.excludedAtStart().contains(candidate.questionRevisionId())
                && !config.excludedQuestionRevisionIds().contains(candidate.questionRevisionId()), CORRUPT);
    }

    @Override public ProgressiveFormAppend.Receipt append(ProgressiveFormAppend.Request request) {
        var reference = new ProgressiveFormAppend.Reference(form.id(), form.quizRevisionId(), 1);
        var prefix = form.items().stream().map(i -> new ProgressiveFormAppend.Item(i.id(), i.sourceItemId(), i.position())).toList();
        var state = new ProgressiveFormAppend.State(1, ProgressiveFormAppend.FormKind.PROGRESSIVE, reference, prefix.size(), prefix);
        var revision = new ProgressiveFormAppend.RevisionScope(1, form.quizRevisionId(), 1, items.keySet());
        var plan = ProgressiveFormAppendPlanner.plan(state, revision, request, Optional.empty());
        var item = plan.itemsToAppend().get(0);
        var pair = binding(item.sourceItemId());
        var question = items.get(item.sourceItemId()).question();
        var ids = AnswerOptionOrder.order(form.id(), item.id(), order.policy(), question, pair.response().optionLayout(question));
        var options = new FormOptionOrder.Item(item.id(), item.sourceItemId(), pair.binding(), ids);
        store.append(form, order, new FixedForm.Item(item.id(), item.sourceItemId(), item.position()), options);
        return plan.receipt();
    }
}
