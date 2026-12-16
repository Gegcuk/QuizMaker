package uk.gegc.quizmaker.features.attempt.application.impl;

import com.fasterxml.jackson.databind.*;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.attempt.api.dto.ParticipantAttemptView;
import uk.gegc.quizmaker.features.attempt.application.AttemptReadFactsService.Facts;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.response.*;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatch.AcceptedItem;
import uk.gegc.quizmaker.features.attempt.domain.repository.PracticeFeedbackRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.PracticeFeedbackRepository.*;
import uk.gegc.quizmaker.features.question.application.contract.v1.BaselineQuestionContracts;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.*;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;
import static uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException.require;

/** Invoked only in the authorized command/read transaction. Never selects a terminal release. */
@Component
@ConditionalOnProperty(name = "quizmaker.attempts.practice-feedback-enabled", havingValue = "true")
public final class PracticeFeedback {
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private static final Set<QuestionType> BASELINE = EnumSet.of(QuestionType.MCQ_SINGLE, QuestionType.MCQ_MULTI,
            QuestionType.TRUE_FALSE, QuestionType.FILL_GAP, QuestionType.ORDERING);
    private final PracticeFeedbackRepository store;
    private final PracticeLanguageProjection languages;
    private final MeterRegistry metrics;

    public PracticeFeedback(PracticeFeedbackRepository store, PracticeLanguageProjection languages, MeterRegistry metrics) {
        this.store = store;
        this.languages = languages;
        this.metrics = metrics;
    }

    private void observe(String outcome, int items) {
        if (items == 0) return;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                try { metrics.counter("quizmaker.attempt.practice.feedback", "outcome", outcome).increment(items); }
                catch (RuntimeException ignored) { /* The command has already committed. */ }
            }
        });
    }

    private boolean eligible(Facts saved) {
        var policy = saved.policy();
        return saved.access().lifecycle().state().execution() == AttemptLifecycle.Execution.IN_PROGRESS
                && saved.branchProgress() == null && policy.content().revisionSchemaVersion() == 1
                && policy.questionSelection().mode() == SelectionMode.ALL && policy.timing().mode() == TimingMode.NONE
                && policy.answerChange().mode() == AnswerChangeMode.LOCK_ON_ACCEPTANCE
                && store.personal(saved.access().attemptId(), saved.revision().id());
    }

    private static Map<UUID, QuestionRevision> questions(Facts saved) {
        var sources = saved.revision().items().stream().collect(Collectors.toMap(i -> i.id(), i -> i.question()));
        var questions = new HashMap<UUID, QuestionRevision>();
        for (var item : saved.form().items()) {
            var q = sources.get(item.sourceItemId());
            require(q != null, CORRUPT);
            if (!BASELINE.contains(q.type())) continue;
            var contracts = saved.contracts().get(q.id());
            require(contracts != null && contracts.response().version().equals(BaselineQuestionContracts.response(q.type()))
                    && contracts.scoring().version().equals(BaselineQuestionContracts.scoring(q.type())), UNSUPPORTED);
            questions.put(item.id(), q);
        }
        return questions;
    }

    private static boolean authored(Facts saved, QuestionRevision q) {
        return q != null && saved.policy().hints().permitsAuthoredHint(q.hint());
    }

    String hint(Facts saved, UUID item, UUID replayId) {
        require(eligible(saved) && saved.visible(item), NOT_FOUND);
        var q = questions(saved).get(item);
        require(authored(saved, q), NOT_FOUND);
        if (replayId == null) {
            require(saved.navigation().answerable(item) && store.accepted(saved.access().attemptId(), Set.of(item)).isEmpty(), CONFLICT);
        } else {
            require(store.recordedHint(saved.access().attemptId(), item, replayId), CORRUPT);
        }
        var fields = languages.captured(saved, Set.of(q.id())).get(q.id());
        return fields == null ? q.hint() : PracticeLanguageProjection.required(fields, new Key(Kind.HINT, null, null));
    }

    // Capture the exact integer once. The normalized value already passed the frozen response contract.
    Map<UUID, ItemFeedback> capture(Facts saved, List<AcceptedResponseWork.Prepared> prepared, List<AcceptedItem> items) {
        if (!eligible(saved)) return Map.of();
        var questions = questions(saved);
        var texts = texts(saved, questions, items);
        var result = new HashMap<UUID, ItemFeedback>();
        for (int index = 0; index < prepared.size(); index++) {
            var input = prepared.get(index);
            var item = items.get(index);
            var q = questions.get(input.itemId());
            if (q == null) continue;
            require(input.itemId().equals(item.formItemId()) && q.id().equals(input.questionId()), CORRUPT);
            var scoring = saved.contracts().get(q.id()).scoring();
            var score = scoring.score(q, parse(input.normalized()));
            require(score.possible().compareTo(java.math.BigDecimal.ONE) == 0, UNSUPPORTED);
            var grade = new Grade(item.acceptedResponseId(), saved.access().policySnapshotId(),
                    scoring.version(), score.earned().intValueExact());
            var value = project(saved, q, grade, texts.get(q.id()));
            store.insert(grade);
            result.put(item.formItemId(), value);
        }
        observe("captured", result.size());
        return result;
    }

    private Map<UUID, Map<Key, String>> texts(Facts saved, Map<UUID, QuestionRevision> questions, List<AcceptedItem> items) {
        var ids = items.stream().map(i -> questions.get(i.formItemId())).filter(Objects::nonNull)
                .map(QuestionRevision::id).collect(Collectors.toSet());
        return ids.isEmpty() ? Map.of() : languages.captured(saved, ids);
    }

    Map<UUID, ItemFeedback> replay(UUID attemptId, List<AcceptedItem> items, UUID commandId, boolean batch,
                                   Supplier<Facts> loadFacts) {
        var byItem = items.stream().collect(Collectors.toMap(AcceptedItem::formItemId, item -> item));
        var accepted = store.accepted(attemptId, byItem.keySet());
        require(accepted.size() == items.size(), CORRUPT);
        // Historical and withheld acknowledgements do not depend on reloading the revision.
        if (accepted.stream().noneMatch(row -> row.grade() != null)) return Map.of();
        var saved = loadFacts.get();
        if (!eligible(saved)) return Map.of();
        var questions = questions(saved);
        var texts = texts(saved, questions, items.stream().filter(item -> saved.visible(item.formItemId())).toList());
        var result = new HashMap<UUID, ItemFeedback>();
        for (var row : accepted) {
            require(row.id().equals(byItem.get(row.itemId()).acceptedResponseId()) && row.commandId().equals(
                    batch ? ResponseBatch.itemCommand(commandId, row.itemId()) : commandId), CORRUPT);
            if (row.grade() != null && saved.visible(row.itemId()))
                result.put(row.itemId(), restore(saved, questions.get(row.itemId()), row, texts));
        }
        observe("replayed", result.size());
        return result;
    }

    List<ParticipantAttemptView.Item> resume(Facts saved, List<ParticipantAttemptView.Item> visible,
                                             boolean answerRouteEnabled, Map<UUID, Map<Key, String>> texts) {
        if (visible.isEmpty() || !eligible(saved)) return visible;
        var questions = questions(saved);
        var ids = visible.stream().map(ParticipantAttemptView.Item::id).collect(Collectors.toSet());
        var accepted = store.accepted(saved.access().attemptId(), ids).stream().collect(Collectors.toMap(Accepted::itemId, r -> r));
        var used = store.hintedItems(saved.access().attemptId());
        return visible.stream().map(item -> {
            var q = questions.get(item.id());
            if (q == null) return item;
            var row = accepted.get(item.id());
            var feedback = row == null || row.grade() == null ? null : restore(saved, q, row, texts);
            boolean open = row == null && saved.access().canCreateAttempt() && saved.navigation().answerable(item.id());
            return item.withPractice(new ParticipantAttemptView.Practice(row != null, open && answerRouteEnabled,
                    open && authored(saved, q), used.contains(item.id()), feedback));
        }).toList();
    }

    private static ItemFeedback restore(Facts saved, QuestionRevision q, Accepted row, Map<UUID, Map<Key, String>> texts) {
        require(q != null && row.formId().equals(saved.form().id()) && row.questionId().equals(q.id())
                && row.response().equals(saved.contracts().get(q.id()).response().version()), CORRUPT);
        return project(saved, q, row.grade(), texts.get(q.id()));
    }

    private static ItemFeedback project(Facts saved, QuestionRevision q, Grade grade, Map<Key, String> fields) {
        require(grade.policyId().equals(saved.access().policySnapshotId()) && grade.earned() >= 0 && grade.earned() <= 1
                && grade.scoring().equals(saved.contracts().get(q.id()).scoring().version()), CORRUPT);
        var policy = saved.policy().disclosure();
        boolean score = policy.releaseOf(DisclosureCategory.QUESTION_SCORE) == ReleaseMoment.AFTER_ACCEPTANCE;
        var explanation = policy.releaseOf(DisclosureCategory.EXPLANATION) == ReleaseMoment.AFTER_ACCEPTANCE
                && q.explanation() != null && !q.explanation().isBlank() ? q.explanation() : null;
        if (explanation != null && fields != null)
            explanation = PracticeLanguageProjection.required(fields, new Key(Kind.EXPLANATION, null, null));
        return new ItemFeedback(policy.releaseOf(DisclosureCategory.CORRECTNESS) == ReleaseMoment.AFTER_ACCEPTANCE
                ? grade.earned() == 1 : null, score ? grade.earned() : null, score ? 1 : null,
                policy.releaseOf(DisclosureCategory.CORRECT_ANSWER) == ReleaseMoment.AFTER_ACCEPTANCE ? solution(q) : null, explanation);
    }

    private static JsonNode parse(String value) {
        try { return JSON.readTree(value); }
        catch (java.io.IOException invalid) { throw new ResponseAcceptanceException(CORRUPT); }
    }

    private static ItemFeedback.Solution solution(QuestionRevision q) {
        var content = parse(q.content());
        var keys = q.options().stream().collect(Collectors.toMap(QuestionRevision.Option::sourceKey, QuestionRevision.Option::id));
        return switch (q.type()) {
            case MCQ_SINGLE, MCQ_MULTI -> {
                var ids = new ArrayList<UUID>();
                for (var option : content.required("options")) {
                    if (!option.path("correct").asBoolean()) continue;
                    var id = keys.get(option.path("id").asText());
                    require(id != null, CORRUPT);
                    ids.add(id);
                }
                require(!ids.isEmpty(), CORRUPT);
                yield new ItemFeedback.Options(ids);
            }
            case TRUE_FALSE -> new ItemFeedback.Truth(content.required("answer").booleanValue());
            case ORDERING -> {
                var explicit = content.get("correctOrder");
                var order = explicit == null ? content.path("items") : explicit;
                require(order.isArray() && !order.isEmpty() && order.size() == keys.size(), CORRUPT);
                var ids = new LinkedHashSet<UUID>();
                for (var entry : order) {
                    var key = explicit == null ? entry.path("id") : entry;
                    var id = keys.get(key.asText());
                    require(id != null && ids.add(id), CORRUPT);
                }
                yield new ItemFeedback.Ordering(List.copyOf(ids));
            }
            case FILL_GAP -> {
                var gaps = new ArrayList<ItemFeedback.Gap>();
                for (var gap : content.required("gaps"))
                    gaps.add(new ItemFeedback.Gap(gap.required("id").intValue(), gap.required("answer").textValue()));
                yield new ItemFeedback.Gaps(gaps);
            }
            default -> throw new ResponseAcceptanceException(UNSUPPORTED);
        };
    }
}
