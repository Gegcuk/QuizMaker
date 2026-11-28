package uk.gegc.quizmaker.features.attempt.application.impl;

import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.*;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.*;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AnswerChangeMode;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.*;
import uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTiming;
import uk.gegc.quizmaker.features.attempt.domain.model.trace.ExecutionTrace;
import uk.gegc.quizmaker.features.attempt.domain.repository.*;
import uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput;
import static uk.gegc.quizmaker.features.attempt.domain.model.draft.DraftCommandException.*;

@Service
public class DraftCommandServiceImpl implements DraftCommandService {
    private final AuthenticatedSubjectResolver identity;
    private final AttemptAccessService access;
    private final AttemptReadFactsService facts;
    private final AttemptLifecycleService lifecycle;
    private final AnswerDraftRepository binding;
    private final AnswerDraftStore drafts;
    private final CommandReceiptService receipts;
    private final DraftCommandResultRepository results;
    private final ExecutionTraceService trace;
    private final TransactionTemplate read;
    private final MeterRegistry metrics;
    private final java.time.Clock clock;
    private final boolean editableEnabled;
    private final boolean draftHttpEnabled;
    private final boolean submissionHttpEnabled;

    public DraftCommandServiceImpl(AuthenticatedSubjectResolver identity, AttemptAccessService access,
            AttemptReadFactsService facts, AttemptLifecycleService lifecycle, AnswerDraftRepository binding,
            AnswerDraftStore drafts, CommandReceiptService receipts, DraftCommandResultRepository results,
            ExecutionTraceService trace, PlatformTransactionManager manager, MeterRegistry metrics, java.time.Clock clock,
            @Value("${quizmaker.attempts.editable-responses-enabled:false}") boolean editableEnabled,
            @Value("${quizmaker.attempts.draft-commands-enabled:false}") boolean draftHttpEnabled,
            @Value("${quizmaker.attempts.submission-enabled:false}") boolean submissionHttpEnabled) {
        this.identity = identity; this.access = access; this.facts = facts; this.lifecycle = lifecycle;
        this.binding = binding; this.drafts = drafts; this.receipts = receipts; this.results = results;
        this.editableEnabled = editableEnabled;
        this.draftHttpEnabled = draftHttpEnabled;
        this.submissionHttpEnabled = submissionHttpEnabled;
        this.trace = trace; this.read = AttemptTransactions.readCommitted(manager); this.read.setReadOnly(true); this.metrics = metrics; this.clock = clock;
    }

    @Override public Result execute(Command c) {
        AttemptTransactions.requireCompatible(read.getTransactionManager(), true);
        String outcome = "unavailable";
        try {
            var receivedAt = clock.instant();
            require(c != null && (c.operation() == AttemptCommands.Type.SAVE_DRAFT || c.operation() == AttemptCommands.Type.DELETE_DRAFT)
                    && c.attemptId() != null && c.formItemId() != null && c.expectedStateVersion() >= 0
                    && c.expectedDraftVersion() >= 0 && c.expectedDraftVersion() < Long.MAX_VALUE && c.key() != null, Reason.INVALID_INPUT);
            boolean delete = c.operation() == AttemptCommands.Type.DELETE_DRAFT;
            boolean hasValue = c.response() != null;
            require(hasValue == (c.type() != null), Reason.INVALID_INPUT);
            require(delete ? !hasValue && c.intent() == null : switchValueAllowed(c.intent(), hasValue), Reason.INVALID_INPUT);
            var subject = read.execute(status -> {
                try { return identity.resolve(c.attemptId()); }
                catch (RuntimeException failure) { throw translate(failure); }
            });
            var stable = hasValue ? StableResponseNormalizer.canonical(c.type(), c.response()) : null;
            var input = JsonNodeFactory.instance.objectNode().put("expectedDraftVersion", c.expectedDraftVersion());
            if (hasValue) input.put("type", c.type().name()).set("response", stable);
            if (c.intent() != null) input.put("intent", c.intent().name());
            var request = new CommandReceipt.Request(1, subject.userId(), c.attemptId(), c.operation(), c.formItemId(),
                    c.expectedStateVersion(), c.key(), CanonicalCommandInput.fingerprint(1, input));
            class Invocation {
                DraftCommandException failure;
                <T> T checked(Supplier<T> work) {
                    try { return work.get(); }
                    catch (RuntimeException rejected) { failure = translate(rejected); throw failure; }
                }
            }
            var call = new Invocation();
            CommandReceipt.Result result;
            try {
                result = receipts.execute(request, () -> call.checked(() -> {
                    require(binding.lockSubject(subject.userId(), c.attemptId()), Reason.NOT_FOUND);
                    // Same root-before-content order as acceptance/submission; kept through receipt commit.
                    lifecycle.lock(c.attemptId());
                    return access.requireAccess(c.attemptId(), AttemptAccessService.Operation.ANSWER);
                }), id -> call.checked(() -> mutate(c, subject.userId(), stable, id, receivedAt)));
            } catch (ReceiptException failure) {
                if (call.failure != null && (failure.reason() == ReceiptException.Reason.ACCESS_DENIED
                        || failure.reason() == ReceiptException.Reason.COMMAND_DENIED)) throw call.failure;
                throw failure;
            }
            var ack = result.receipt().acknowledgement();
            // Immutable extension, committed with the draft/receipt. A failed read is safely retried
            // with the same key, including after process restart or a later draft update.
            var saved = read.execute(status -> call.checked(() -> results.read(ack.resultId())
                    .orElseThrow(() -> new DraftCommandException(Reason.CORRUPT))));
            require(saved.commandId().equals(result.receipt().id()) && saved.attemptId().equals(c.attemptId())
                    && saved.formItemId().equals(c.formItemId()) && ack.attemptId().equals(c.attemptId())
                    && matchesVersion(c, delete, ack.stateVersion()) && saved.draftVersion() == c.expectedDraftVersion() + 1
                    && saved.status() == (delete ? AnswerDraft.Status.DELETED : AnswerDraft.Status.PRESENT), Reason.CORRUPT);
            outcome = result.replayed() ? "replayed" : delete ? "deleted" : "saved";
            return new Result(saved.attemptId(), saved.formItemId(), ack.stateVersion(), saved.draftVersion(), saved.status(), result.replayed());
        } catch (RuntimeException failure) {
            var safe = translate(failure); outcome = safe.reason().name().toLowerCase(Locale.ROOT); throw safe;
        } finally {
            try { metrics.counter("quizmaker.attempt.draft.command", "version", "1", "operation",
                    c != null && c.operation() == AttemptCommands.Type.DELETE_DRAFT ? "delete" : "save", "outcome", outcome).increment(); }
            catch (RuntimeException ignored) { /* optional telemetry never changes command authority */ }
        }
    }

    private CommandReceipt.Acknowledgement mutate(Command c, UUID user, ObjectNode stable, UUID commandId, java.time.Instant receivedAt) {
        var saved = facts.read(c.attemptId(), AttemptReadFactsService.Purpose.DRAFT_COMMAND, receivedAt);
        ParticipantFormProjector.project(saved.form(), saved.revision(), saved.order(), saved.contracts());
        var item = saved.form().items().stream().filter(i -> i.id().equals(c.formItemId())).findFirst()
                .orElseThrow(() -> new DraftCommandException(Reason.NOT_FOUND));
        require(saved.current(item.id()), Reason.NOT_FOUND);
        require(saved.navigation().answerable(item.id()), Reason.CONFLICT);
        var question = saved.revision().items().stream().filter(i -> i.id().equals(item.sourceItemId())).findFirst()
                .orElseThrow(() -> new DraftCommandException(Reason.CORRUPT)).question();
        var contract = saved.contracts().get(question.id());
        require(contract != null, Reason.CORRUPT);
        var ref = new AnswerDraft.Reference(c.attemptId(), saved.form().id(), item.id(), question.id(), contract.response().version());
        var state = saved.access().lifecycle();
        var context = new AttemptCommands.Context(AttemptCommands.Access.VERIFIED, saved.policy(), state.state(), state.rowVersion(),
                new AttemptCommands.ItemFacts(true, true, binding.accepted(ref)
                        ? CompletionFacts.ResponseState.ACCEPTED : CompletionFacts.ResponseState.EMPTY, item.id(), saved.navigation()), null);
        var decision = AttemptCommands.evaluate(new AttemptCommands.Command(1, c.operation()), context,
                new AttemptCommands.Metadata(c.expectedStateVersion(), commandId, AttemptLifecycle.CommandIdentity.FRESH));
        require(decision.outcome() != AttemptCommands.Outcome.STALE, Reason.STALE);
        require(decision.outcome() == AttemptCommands.Outcome.ALLOWED, Reason.INACTIVE);
        boolean delete = c.operation() == AttemptCommands.Type.DELETE_DRAFT;
        boolean editable = saved.policy().answerChange().mode() == AnswerChangeMode.EDIT_UNTIL_FINALIZATION;
        require(editable ? editableEnabled && (delete || c.intent() != null) : c.intent() == null, Reason.UNSUPPORTED);
        if (stable != null) require(question.type() == c.type(), Reason.INVALID_INPUT);
        String value = stable == null ? null : StableResponseNormalizer.bind(question, contract, stable).toString();
        AnswerDraft draft = delete ? drafts.delete(user, ref, c.expectedDraftVersion())
                : editable ? saveExplicit(c, user, ref, value) : drafts.save(user, ref, c.expectedDraftVersion(), value);
        long nextVersion = state.rowVersion();
        if (editable) {
            var transition = AttemptLifecycle.evaluate(state.state(), AttemptLifecycle.Event.RESPONSE_RECORDED,
                    AttemptLifecycle.Context.fresh());
            require(transition instanceof AttemptLifecycle.Advance, Reason.INACTIVE);
            nextVersion = lifecycle.save(c.attemptId(), state.rowVersion(), ((AttemptLifecycle.Advance) transition).state()).rowVersion();
        }
        results.insert(new DraftCommandResult(commandId, c.attemptId(), item.id(), draft.version(), draft.status()));
        trace.append(new ExecutionTrace.Scope(c.attemptId(), saved.access().policySnapshotId(), saved.form().id()),
                new ExecutionTrace.Event(1, UUID.randomUUID(), delete ? ExecutionTrace.Type.DRAFT_DELETED : ExecutionTrace.Type.DRAFT_SAVED,
                        ExecutionTrace.Actor.PARTICIPANT, new ExecutionTrace.Data(commandId, item.id(), null, null,
                        delete ? ExecutionTrace.ReasonCode.DELETED : ExecutionTrace.ReasonCode.SAVED)));
        return new CommandReceipt.Acknowledgement(1, c.attemptId(), commandId, nextVersion);
    }

    private AnswerDraft saveExplicit(Command c, UUID user, AnswerDraft.Reference ref, String value) {
        if (c.intent() == Intent.MARK_PENDING_CONFIRMATION)
            return drafts.saveExplicit(user, ref, c.expectedDraftVersion(), value, AnswerDraft.Intent.PENDING_CONFIRMATION);
        var pending = binding.read(ref).filter(draft -> draft.intent() == AnswerDraft.Intent.PENDING_CONFIRMATION);
        if (c.intent() == Intent.CONFIRM_PROPOSAL) {
            var proposal = pending.orElseThrow(() -> new DraftCommandException(Reason.CONFLICT));
            require(proposal.version() == c.expectedDraftVersion() && proposal.normalizedResponse() != null, Reason.CONFLICT);
            value = proposal.normalizedResponse();
        } else {
            require(pending.isEmpty(), Reason.CONFLICT);
        }
        return drafts.saveExplicit(user, ref, c.expectedDraftVersion(), value, AnswerDraft.Intent.EDITABLE);
    }

    @Override public EditableView readEditable(UUID attemptId) {
        AttemptTransactions.requireCompatible(read.getTransactionManager(), false);
        require(editableEnabled && attemptId != null, Reason.NOT_FOUND);
        return read.execute(status -> {
            try {
                // The access reader holds the lifecycle row shared through this snapshot.
                var saved = facts.read(attemptId, AttemptReadFactsService.Purpose.EDITABLE_READ);
                require(saved.policy().answerChange().mode() == AnswerChangeMode.EDIT_UNTIL_FINALIZATION, Reason.NOT_FOUND);
                var responses = EditableResponseEvidence.read(binding, saved);
                var versions = binding.draftVersions(attemptId);
                var items = new ArrayList<EditableItem>();
                for (var item : saved.form().items()) {
                    if (!saved.visible(item.id())) continue;
                    var response = responses.get(item.id());
                    if (response == null) {
                        items.add(new EditableItem(item.id(), versions.getOrDefault(item.id(), 0L), null, null));
                    } else {
                        var value = response.participantValue();
                        if (value != null) value.put("type", response.questionType().name());
                        items.add(new EditableItem(item.id(), response.draft().version(), response.draft().intent(), value));
                    }
                }
                boolean open = saved.access().canCreateAttempt() && (saved.timing() == null
                        || saved.timing().decide(clock.instant()) == AttemptTiming.Decision.OPEN);
                boolean complete = !saved.policy().submission().requireAllAnswers()
                        || saved.form().items().stream().allMatch(item -> {
                            var response = responses.get(item.id());
                            return response != null && response.draft().intent() == AnswerDraft.Intent.EDITABLE;
                        });
                return new EditableView(attemptId, saved.access().stateVersion(), open && draftHttpEnabled,
                        open && complete && submissionHttpEnabled, items);
            } catch (RuntimeException failure) {
                throw translate(failure);
            }
        });
    }

    private static boolean switchValueAllowed(Intent intent, boolean hasValue) {
        if (intent == null) return hasValue;
        return switch (intent) {
            case SAVE_EDITABLE -> hasValue;
            case MARK_PENDING_CONFIRMATION -> true;
            case CONFIRM_PROPOSAL -> !hasValue;
        };
    }

    private static boolean matchesVersion(Command command, boolean delete, long version) {
        if (command.intent() != null) return version - 1 == command.expectedStateVersion();
        return version == command.expectedStateVersion() || delete && version - 1 == command.expectedStateVersion();
    }

    private static DraftCommandException translate(RuntimeException failure) {
        AttemptTransactionException.preserve(failure);
        if (failure instanceof DraftCommandException known) return new DraftCommandException(known.reason());
        if (failure instanceof AnswerDraftException draft) return new DraftCommandException(switch (draft.reason()) {
            case INVALID_INPUT -> Reason.INVALID_INPUT; case NOT_FOUND -> Reason.NOT_FOUND; case CONFLICT -> Reason.CONFLICT;
            case INACTIVE -> Reason.INACTIVE; case UNSUPPORTED -> Reason.UNSUPPORTED; case CORRUPT -> Reason.CORRUPT;
            case RETRYABLE -> Reason.RETRYABLE; case BUSY -> Reason.IN_PROGRESS; default -> Reason.UNAVAILABLE;
        });
        // Reuse the established bounded classification of shared access/receipt/response contracts.
        return new DraftCommandException(Reason.valueOf(AttemptCommandFailures.translate(failure).reason().name()));
    }
}
