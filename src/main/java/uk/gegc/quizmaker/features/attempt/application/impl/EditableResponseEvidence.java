package uk.gegc.quizmaker.features.attempt.application.impl;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import uk.gegc.quizmaker.features.attempt.application.AttemptReadFactsService.Facts;
import uk.gegc.quizmaker.features.attempt.application.StableResponseNormalizer;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraft;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraftException;
import uk.gegc.quizmaker.features.attempt.domain.repository.AnswerDraftRepository;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.application.contract.ResolvedQuestionContracts;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;

import static uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraftException.Reason.CORRUPT;

final class EditableResponseEvidence {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

    private EditableResponseEvidence() { }

    record Item(AnswerDraft draft, QuestionType questionType, ObjectNode participantValue) {
        @Override public String toString() { return "EditableResponseEvidence.Item[redacted]"; }
    }

    static Map<UUID, Item> read(AnswerDraftRepository drafts, Facts facts) {
        var items = facts.form().items().stream()
                .collect(Collectors.toMap(item -> item.id(), item -> item.sourceItemId()));
        var questions = facts.revision().items().stream()
                .collect(Collectors.toMap(QuizRevision.Item::id, QuizRevision.Item::question));
        var result = new HashMap<UUID, Item>();
        for (var draft : drafts.explicitResponses(facts.access().attemptId())) {
            var ref = draft.reference();
            var question = questions.get(items.get(ref.formItemId()));
            var contract = question == null ? null : facts.contracts().get(question.id());
            if (!ref.attemptId().equals(facts.access().attemptId()) || !ref.formId().equals(facts.form().id())
                    || question == null || !ref.questionRevisionId().equals(question.id()) || contract == null
                    || !ref.responseContract().equals(contract.response().version())
                    || draft.status() != AnswerDraft.Status.PRESENT || draft.intent() == AnswerDraft.Intent.DRAFT)
                throw new AnswerDraftException(CORRUPT);
            var participantValue = restore(draft, question, contract);
            if (result.put(ref.formItemId(), new Item(draft, question.type(), participantValue)) != null)
                throw new AnswerDraftException(CORRUPT);
        }
        return result;
    }

    static ObjectNode restore(AnswerDraft draft, QuestionRevision question, ResolvedQuestionContracts contract) {
        try {
            return draft.normalizedResponse() == null ? null
                    : StableResponseNormalizer.restore(question, contract, JSON.readTree(draft.normalizedResponse()));
        } catch (java.io.IOException | RuntimeException invalid) {
            throw new AnswerDraftException(CORRUPT);
        }
    }
}
