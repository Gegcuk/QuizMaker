package uk.gegc.quizmaker.features.attempt.application.impl;

import java.util.*;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.*;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.submission.AttemptSubmissionException;
import uk.gegc.quizmaker.features.attempt.domain.model.trace.ExecutionTrace;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptSubmissionRepository;
import static uk.gegc.quizmaker.features.attempt.domain.model.submission.AttemptSubmissionException.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.submission.AttemptSubmissionException.Reason.*;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class AttemptTerminalSubmissionImpl implements AttemptTerminalSubmission {
    private final AttemptLifecycleService lifecycle;
    private final SubmissionResponseFinalizer finalizer;
    private final ExecutionTraceService trace;
    private final AttemptSubmissionRepository submissions;
    public AttemptTerminalSubmissionImpl(AttemptLifecycleService lifecycle, SubmissionResponseFinalizer finalizer,
            ExecutionTraceService trace, AttemptSubmissionRepository submissions) {
        this.lifecycle = lifecycle; this.finalizer = finalizer; this.trace = trace; this.submissions = submissions;
    }
    @Override public CommandReceipt.Acknowledgement finish(AttemptReadFactsService.Facts facts, long expectedVersion,
                                                         UUID commandId, SubmissionResponseFinalizer.Prepared responses) {
        return complete(facts, expectedVersion, commandId, responses, null);
    }
    @Override public CommandReceipt.Acknowledgement expire(AttemptReadFactsService.Facts facts, long expectedVersion,
            UUID commandId, SubmissionResponseFinalizer.Prepared responses, java.time.Instant deadline) {
        require(facts != null && facts.timing() != null && deadline != null
                && deadline.equals(facts.timing().effectiveDeadline()), CORRUPT);
        return complete(facts, expectedVersion, commandId, responses, deadline);
    }
    private CommandReceipt.Acknowledgement complete(AttemptReadFactsService.Facts facts, long expectedVersion,
            UUID commandId, SubmissionResponseFinalizer.Prepared responses, Instant deadline) {
        require(facts != null && responses != null && responses.completion() != null, INVALID_INPUT);
        require(facts.access().stateVersion() == expectedVersion, STALE);
        require(responses.completion().requireAllAnswers() == facts.policy().submission().requireAllAnswers(), CORRUPT);
        return complete(facts.access(), facts.form().items().stream().map(i -> i.id()).toList(),
                commandId, responses, deadline, deadline != null);
    }

    @Override public CommandReceipt.Acknowledgement finishSectioned(AttemptAccessService.Access access,
            StructuredFormLayout layout, UUID commandId, SubmissionResponseFinalizer.Prepared responses, Instant submittedAt,
            boolean expiry) {
        require(layout.formId().equals(access.formId()) && layout.revisionId().equals(access.quizRevisionId()), CORRUPT);
        require(submittedAt != null, INVALID_INPUT);
        return complete(access, layout.members().stream().map(StructuredFormLayout.Membership::formItemId).toList(),
                commandId, responses, submittedAt, expiry);
    }

    private CommandReceipt.Acknowledgement complete(AttemptAccessService.Access access, List<UUID> items,
            UUID commandId, SubmissionResponseFinalizer.Prepared responses, Instant submittedAt, boolean expiry) {
        require(commandId != null, INVALID_INPUT);
        var completion = responses.completion();
        var current = lifecycle.lock(access.attemptId());
        require(current.rowVersion() == access.stateVersion() && current.equals(access.lifecycle()), STALE);
        require(completion.items().stream().map(CompletionFacts.Item::formItemId).toList().equals(items), CORRUPT);
        var decision = expiry ? AttemptLifecycle.expire(current.state(), completion)
                : AttemptLifecycle.evaluate(current.state(), AttemptLifecycle.Event.SUBMIT,
                AttemptLifecycle.Context.submit(completion));
        if (decision instanceof AttemptLifecycle.Denied denied) throw denial(denied.reason(), completion);
        require(decision instanceof AttemptLifecycle.Advance, CONFLICT);
        var advance = (AttemptLifecycle.Advance) decision;
        // Conversion must complete in this transaction BEFORE the terminal tuple. No proposal
        // is part of finalizeItems; a conversion exception rolls back every authoritative write.
        finalizer.finalizeResponses(responses, advance.plan(), submittedAt);
        LifecycleState next;
        if (expiry) next = lifecycle.expire(current.attemptId(), current.rowVersion(), advance.state(), submittedAt);
        else if (submittedAt == null) next = lifecycle.save(current.attemptId(), current.rowVersion(), advance.state());
        else next = lifecycle.submitAt(current.attemptId(), current.rowVersion(), advance.state(), submittedAt);
        var scope = new ExecutionTrace.Scope(current.attemptId(), access.policySnapshotId(), access.formId());
        for (var event : List.of(ExecutionTrace.Type.ANSWER_LOCKED, expiry ? ExecutionTrace.Type.ATTEMPT_EXPIRED : ExecutionTrace.Type.ATTEMPT_SUBMITTED)) {
            trace.append(scope, new ExecutionTrace.Event(1, UUID.randomUUID(), event, expiry ? ExecutionTrace.Actor.SYSTEM : ExecutionTrace.Actor.PARTICIPANT,
                    new ExecutionTrace.Data(commandId, null, current.state(), next.state(),
                            event == ExecutionTrace.Type.ANSWER_LOCKED ? ExecutionTrace.ReasonCode.LOCKED : expiry ? ExecutionTrace.ReasonCode.EXPIRED : ExecutionTrace.ReasonCode.SUBMITTED)));
        }
        var value = new AttemptSubmissionRepository.Submission(UUID.randomUUID(), current.attemptId(), access.formId(),
                access.policySnapshotId(), access.quizRevisionId(), commandId, next.rowVersion(),
                completion.items().size() - advance.plan().unansweredItems().size(), advance.plan().unansweredItems().size(), next.submittedAt(),
                expiry ? AttemptSubmissionRepository.Cause.EXPIRY : AttemptSubmissionRepository.Cause.VOLUNTARY);
        submissions.insert(value);
        submissions.enqueue(value);
        return new CommandReceipt.Acknowledgement(1, current.attemptId(), value.id(), next.rowVersion());
    }
    static AttemptSubmissionException denial(LifecycleException.Reason reason, CompletionFacts completion) {
        return switch (reason) {
            case INCOMPLETE_REQUIRED_SCOPE -> new AttemptSubmissionException(INCOMPLETE, completion.items().stream()
                    .filter(i -> i.scope() == CompletionFacts.Scope.APPLICABLE && i.response() != CompletionFacts.ResponseState.ACCEPTED
                            && i.response() != CompletionFacts.ResponseState.EDITABLE)
                    .map(CompletionFacts.Item::formItemId).toList());
            case CONFIRMATION_REQUIRED -> new AttemptSubmissionException(CONFIRMATION_REQUIRED);
            case TERMINAL_STATE, NOT_STARTED -> new AttemptSubmissionException(INACTIVE);
            default -> new AttemptSubmissionException(CORRUPT);
        };
    }
}
