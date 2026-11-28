package uk.gegc.quizmaker.features.attempt.application.impl;

import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraft;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraftException;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.CompletionFacts;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AnswerChangeMode;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.submission.AttemptSubmissionException;
import uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.AnswerDraftRepository;
import static uk.gegc.quizmaker.features.attempt.domain.model.submission.AttemptSubmissionException.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.submission.AttemptSubmissionException.Reason.*;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class AcceptedSubmissionResponseFinalizer implements SubmissionResponseFinalizer {
    private final AcceptedResponseRepository responses;
    private final AnswerDraftRepository drafts;
    private final Clock clock;

    public AcceptedSubmissionResponseFinalizer(AcceptedResponseRepository responses, AnswerDraftRepository drafts, Clock clock) {
        this.responses = responses;
        this.drafts = drafts;
        this.clock = clock;
    }

    @Override public Prepared prepare(AttemptReadFactsService.Facts facts, boolean confirmed) {
        boolean editable = facts.policy().answerChange().mode() == AnswerChangeMode.EDIT_UNTIL_FINALIZATION;
        Map<UUID, EditableResponseEvidence.Item> provisional;
        try {
            provisional = editable ? EditableResponseEvidence.read(drafts, facts) : Map.of();
        } catch (AnswerDraftException invalid) {
            throw new AttemptSubmissionException(CORRUPT);
        }
        var toFinalize = new HashMap<UUID, AnswerDraft>();
        var accepted = responses.references(facts.access().attemptId());
        var byItem = new HashMap<UUID, AcceptedResponseRepository.Reference>();
        var sources = facts.revision().items().stream().collect(Collectors.toMap(i -> i.id(), i -> i.question()));
        for (var answer : accepted) require(byItem.put(answer.formItemId(), answer) == null, CORRUPT);
        var items = new ArrayList<CompletionFacts.Item>();
        for (var item : facts.form().items()) {
            var answer = byItem.remove(item.id());
            var question = sources.get(item.sourceItemId());
            require(question != null && facts.contracts().containsKey(question.id()), CORRUPT);
            if (answer != null) require(answer.formId().equals(facts.form().id())
                    && answer.questionRevisionId().equals(question.id())
                    && answer.contract().equals(facts.contracts().get(question.id()).response().version()), CORRUPT);
            var response = provisional.get(item.id());
            require(answer == null || response == null, CORRUPT);
            var state = answer == null ? CompletionFacts.ResponseState.EMPTY : CompletionFacts.ResponseState.ACCEPTED;
            if (response != null) {
                if (response.draft().intent() == AnswerDraft.Intent.EDITABLE) {
                    state = CompletionFacts.ResponseState.EDITABLE;
                    toFinalize.put(item.id(), response.draft());
                } else {
                    state = CompletionFacts.ResponseState.PENDING_CONFIRMATION;
                }
            }
            items.add(new CompletionFacts.Item(item.id(), state, CompletionFacts.Scope.APPLICABLE));
        }
        require(byItem.isEmpty(), CORRUPT);
        var mode = editable ? CompletionFacts.FinalizationMode.EDIT_UNTIL_ATTEMPT_SUBMISSION
                : CompletionFacts.FinalizationMode.LOCK_ON_ACCEPTANCE;
        return new Prepared(new CompletionFacts(1, mode, facts.policy().submission().requireAllAnswers(),
                confirmed, items), toFinalize);
    }

    @Override public void finalizeResponses(Prepared prepared, CompletionFacts.Plan plan, Instant deadline) {
        require(prepared.editable().keySet().equals(Set.copyOf(plan.finalizeItems())), CORRUPT);
        if (plan.finalizeItems().isEmpty()) return;
        var acceptedAt = deadline == null ? CommandReceipt.time(clock.instant()) : deadline;
        for (var item : plan.finalizeItems()) {
            var draft = prepared.editable().get(item);
            var ref = draft.reference();
            // Accepted-response command IDs are unique per item. The terminal receipt and
            // submission link all of these writes in the same attempt transaction.
            responses.insert(new AcceptedResponseRepository.Value(UUID.randomUUID(), ref.attemptId(), ref.formId(),
                    item, ref.questionRevisionId(), ref.responseContract(), draft.normalizedResponse(),
                    UUID.randomUUID(), acceptedAt));
        }
    }
}
