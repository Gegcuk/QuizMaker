package uk.gegc.quizmaker.features.attempt.application.impl;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.application.AttemptAccessService.Access;
import uk.gegc.quizmaker.features.attempt.application.AttemptAccessService.Operation;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraft;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraftException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.CompletionFacts;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.LifecycleException;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AnswerChangeMode;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.ReceiptException;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionCommandException;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicyException;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress.Phase;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress.Step;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress.Transition;
import uk.gegc.quizmaker.features.attempt.domain.model.snapshot.PolicySnapshotException;
import uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTiming;
import uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTimingException;
import uk.gegc.quizmaker.features.attempt.domain.repository.*;
import uk.gegc.quizmaker.features.attempt.infra.policy.SectionExecutionPolicyFormat;
import uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput;
import uk.gegc.quizmaker.features.question.application.QuestionContractRegistry;

import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionCommandException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionCommandException.require;

@Service
public class SectionProgressServiceImpl implements SectionProgressService {
    private final AuthenticatedSubjectResolver identity;
    private final AttemptAccessService access;
    private final AttemptAccessRepository bindings;
    private final AttemptExpiryRepository expiry;
    private final AttemptLifecycleService lifecycle;
    private final StructuredFormRepository forms;
    private final SectionExecutionPolicyRepository policies;
    private final PolicySnapshotService snapshots;
    private final AttemptTimingService timing;
    private final Optional<SectionClockAuthority> clocks;
    private final AcceptedResponseRepository answers;
    private final AnswerDraftRepository drafts;
    private final QuestionContractRegistry contracts;
    private final SubmissionResponseFinalizer finalizer;
    private final SectionProgressRepository progress;
    private final CommandReceiptService receipts;
    private final SectionExecutionPolicyFormat format = new SectionExecutionPolicyFormat();
    private final TransactionTemplate read;
    private final TransactionTemplate write;
    private final Clock clock;
    private final MeterRegistry metrics;

    public SectionProgressServiceImpl(AuthenticatedSubjectResolver identity, AttemptAccessService access,
            AttemptAccessRepository bindings, AttemptExpiryRepository expiry, AttemptLifecycleService lifecycle,
            StructuredFormRepository forms, SectionExecutionPolicyRepository policies, PolicySnapshotService snapshots,
            AttemptTimingService timing, Optional<SectionClockAuthority> clocks, AcceptedResponseRepository answers,
            AnswerDraftRepository drafts, QuestionContractRegistry contracts, SubmissionResponseFinalizer finalizer,
            SectionProgressRepository progress,
            CommandReceiptService receipts, PlatformTransactionManager manager, Clock clock, MeterRegistry metrics) {
        this.identity = identity;
        this.access = access;
        this.bindings = bindings;
        this.expiry = expiry;
        this.lifecycle = lifecycle;
        this.forms = forms;
        this.policies = policies;
        this.snapshots = snapshots;
        this.timing = timing;
        this.clocks = clocks;
        this.answers = answers;
        this.drafts = drafts;
        this.contracts = contracts;
        this.finalizer = finalizer;
        this.progress = progress;
        this.receipts = receipts;
        this.clock = clock;
        this.metrics = metrics;
        this.read = AttemptTransactions.readCommitted(manager);
        this.read.setReadOnly(true);
        this.write = AttemptTransactions.readCommitted(manager);
    }

    @Override public View read(UUID attemptId) {
        require(attemptId != null, INVALID_INPUT);
        return inTransaction(read, () -> {
            var evidence = evidence(access.requireSectionAccess(attemptId, Operation.VIEW));
            var state = current(evidence);
            var active = state.activeSection(evidence.sections());
            var actions = List.<Action>of();
            if (evidence.access().canCreateAttempt() && (state.phase() == Phase.ACTIVE || state.phase() == Phase.WAITING)) {
                boolean continuing = state.phase() == Phase.WAITING;
                var section = evidence.sections().get(state.closedCount());
                if (permitted(evidence, section, continuing, now())) {
                    actions = List.of(continuing ? Action.CONTINUE_SECTION : Action.SUBMIT_SECTION);
                }
            }
            return new View(attemptId, state.version(), state.phase(), active, actions);
        });
    }

    @Override public Result submit(Submission command) {
        require(command != null && command.sectionId() != null, INVALID_INPUT);
        return execute(command.attemptId(), command.sectionId(), command.expectedVersion(), command.completionConfirmed(),
                command.key(), CommandReceipt.Operation.SUBMIT_SECTION);
    }

    @Override public Result continueSection(Continuation command) {
        require(command != null, INVALID_INPUT);
        return execute(command.attemptId(), command.attemptId(), command.expectedVersion(), false,
                command.key(), CommandReceipt.Operation.CONTINUE_SECTION);
    }

    private Result execute(UUID attemptId, UUID target, long expected, boolean confirmed, CommandReceipt.Key key,
                           CommandReceipt.Operation operation) {
        require(attemptId != null && expected >= 0 && key != null, INVALID_INPUT);
        var receivedAt = now();
        boolean continuing = operation == CommandReceipt.Operation.CONTINUE_SECTION;
        return inTransaction(write, () -> {
            var subject = identity.resolveCurrent(attemptId);
            require(answers.lockOwnBinding(subject.userId(), attemptId), NOT_FOUND);
            lifecycle.lock(attemptId);
            // Hold current participant/resource authorization through receipt lookup and all writes.
            var evidence = evidence(access.requireSectionAccess(attemptId, Operation.ANSWER));
            var input = JsonNodeFactory.instance.objectNode();
            if (!continuing) input.put("completionConfirmed", confirmed);
            var request = new CommandReceipt.Request(1, subject.userId(), attemptId, operation, target, expected,
                    key, CanonicalCommandInput.fingerprint(1, input));
            var receipt = executeReceipt(request, evidence, continuing, confirmed, receivedAt);
            var saved = progress.byCommand(attemptId, receipt.receipt().id()).orElseThrow(() -> new SectionCommandException(CORRUPT));
            var acknowledgement = receipt.receipt().acknowledgement();
            require(saved.progress().version() == expected + 1
                    && saved.transition() == (continuing ? Transition.OPENED : Transition.SUBMITTED)
                    && (continuing || target.equals(saved.sectionId()))
                    && attemptId.equals(acknowledgement.attemptId())
                    && saved.commandId().equals(acknowledgement.resultId()), CORRUPT);
            return result(evidence, saved, receipt.replayed());
        });
    }

    private CommandReceipt.Result executeReceipt(CommandReceipt.Request request, Evidence evidence, boolean continuing,
                                                  boolean confirmed, Instant receivedAt) {
        var denial = new java.util.concurrent.atomic.AtomicReference<SectionCommandException>();
        try {
            // The enclosing transaction has already performed and locked authorization.
            return receipts.execute(request, () -> { }, commandId -> {
                try {
                    var previous = progress.latest(evidence.access().attemptId());
                    var state = current(evidence, previous);
                    require(state.version() == request.expectedVersion(), STALE);
                    require(state.phase() == (continuing ? Phase.WAITING : Phase.ACTIVE), INACTIVE);
                    var section = evidence.sections().get(state.closedCount());
                    if (!continuing) state.requireActive(request.targetId(), evidence.sections());
                    require(previous.isEmpty() || !receivedAt.isBefore(previous.get().effectiveAt()), STALE);
                    require(permitted(evidence, section, continuing, receivedAt), INACTIVE);
                    if (!continuing) completeResponses(evidence, section, confirmed, false, receivedAt);
                    var next = continuing ? state.open() : state.close(evidence.sections().size(), false);
                    progress.append(step(evidence, commandId, section,
                            continuing ? Transition.OPENED : Transition.SUBMITTED, next, receivedAt));
                    return new CommandReceipt.Acknowledgement(1, request.contextId(), commandId, evidence.access().stateVersion());
                } catch (RuntimeException failure) {
                    var rejected = safe(failure);
                    denial.set(rejected);
                    throw rejected;
                }
            });
        } catch (ReceiptException failure) {
            if (failure.reason() == ReceiptException.Reason.COMMAND_DENIED && denial.get() != null) throw denial.get();
            throw failure;
        }
    }

    @Override public Result applyExpiry(Due event) {
        require(event != null && event.attemptId() != null && event.sectionId() != null && event.eventId() != null
                && event.expectedVersion() >= 0 && AttemptTiming.isRepresentableTime(event.deadline()), INVALID_INPUT);
        var observedAt = now();
        return inTransaction(write, () -> {
            var attempt = event.attemptId();
            var subject = expiry.lockSubject(attempt).orElseThrow(() -> new SectionCommandException(NOT_FOUND));
            var locked = lifecycle.lock(attempt);
            var bound = bindings.lockSectionEvidence(attempt, subject).orElseThrow(() -> new SectionCommandException(NOT_FOUND));
            require(locked.equals(bound.lifecycle()), CORRUPT);
            var evidence = evidence(new Access(attempt, Operation.ANSWER, bound.quizId(), bound.revisionId(),
                    bound.formId(), bound.policySnapshotId(), locked.rowVersion(), bound.contentOwnerId(), locked, false));
            var prior = progress.byCommand(attempt, event.eventId());
            if (prior.isPresent()) {
                var saved = prior.get();
                require((saved.transition() == Transition.EXPIRED || saved.transition() == Transition.TERMINAL_DUE)
                        && saved.progress().version() == event.expectedVersion() + 1
                        && saved.sectionId().equals(event.sectionId()) && saved.effectiveAt().equals(event.deadline()), CONFLICT);
                return result(evidence, saved, true);
            }
            require(!event.deadline().isAfter(observedAt), INACTIVE);
            var previous = progress.latest(attempt);
            var state = current(evidence, previous);
            require(state.version() == event.expectedVersion(), STALE);
            require(locked.state().execution() == AttemptLifecycle.Execution.IN_PROGRESS, INACTIVE);
            require((state.phase() == Phase.ACTIVE || state.phase() == Phase.WAITING)
                    && evidence.sections().get(state.closedCount()).equals(event.sectionId()), NOT_FOUND);
            var outer = evidence.timing() == null ? null : evidence.timing().effectiveDeadline();
            require(!event.deadline().isBefore(locked.startedAt())
                    && (previous.isEmpty() || !event.deadline().isBefore(previous.get().effectiveAt()))
                    && (outer == null || !event.deadline().isAfter(outer)), INVALID_INPUT);
            var activePolicy = evidence.policy().visibleSection(event.sectionId());
            boolean outerDue = event.deadline().equals(outer);
            require(outerDue || activePolicy.duration() != null, UNSUPPORTED);
            boolean terminalOnly = outerDue || evidence.policy().resolution().global().timeoutScope()
                    == uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.TimeoutScope.END_ATTEMPT;
            if (!terminalOnly) completeResponses(evidence, event.sectionId(), false, true, event.deadline());
            var saved = step(evidence, event.eventId(), event.sectionId(),
                    terminalOnly ? Transition.TERMINAL_DUE : Transition.EXPIRED,
                    terminalOnly ? state.terminalDue() : state.close(evidence.sections().size(), true), event.deadline());
            progress.append(saved);
            return result(evidence, saved, false);
        });
    }

    @Override public void requireWritableItem(UUID attemptId, UUID formItemId) {
        require(attemptId != null && formItemId != null && TransactionSynchronizationManager.isActualTransactionActive(), INVALID_INPUT);
        inTransaction(write, () -> {
            var subject = identity.resolveCurrent(attemptId);
            require(answers.lockOwnBinding(subject.userId(), attemptId), NOT_FOUND);
            lifecycle.lock(attemptId);
            var evidence = evidence(access.requireSectionAccess(attemptId, Operation.ANSWER));
            var active = current(evidence).activeSection(evidence.sections());
            require(active != null && evidence.layout().members().stream().anyMatch(item ->
                    active.equals(item.sectionId()) && formItemId.equals(item.formItemId())), NOT_FOUND);
            require(permitted(evidence, active, false, now()), INACTIVE);
            return null;
        });
    }

    private void completeResponses(Evidence evidence, UUID section, boolean confirmed, boolean expired, Instant effectiveAt) {
        var attempt = evidence.access().attemptId();
        var form = evidence.layout().formId();
        var accepted = answers.references(attempt).stream().map(reference -> {
            require(form.equals(reference.formId()), CORRUPT);
            return reference.formItemId();
        }).collect(Collectors.toUnmodifiableSet());
        boolean editable = evidence.policy().resolution().global().base().answerChange().mode()
                == AnswerChangeMode.EDIT_UNTIL_SECTION_SUBMISSION;
        var provisional = new HashMap<UUID, AnswerDraft>();
        for (var draft : drafts.explicitSectionResponses(attempt, form, section)) {
            var id = draft.reference().formItemId();
            require(editable && draft.status() == AnswerDraft.Status.PRESENT
                    && draft.reference().attemptId().equals(attempt) && draft.reference().formId().equals(form)
                    && !accepted.contains(id) && provisional.put(id, draft) == null, CORRUPT);
        }
        require(accepted.isEmpty() && provisional.isEmpty() || evidence.access().lifecycle().state().answers()
                == AttemptLifecycle.AnswerCollection.IN_PROGRESS, CORRUPT);
        var toFinalize = new HashMap<UUID, AnswerDraft>();
        var items = new ArrayList<CompletionFacts.Item>();
        for (var member : evidence.layout().members()) {
            if (!member.sectionId().equals(section)) continue;
            var id = member.formItemId();
            var draft = provisional.remove(id);
            CompletionFacts.ResponseState state;
            if (draft == null) state = accepted.contains(id) ? CompletionFacts.ResponseState.ACCEPTED : CompletionFacts.ResponseState.EMPTY;
            else if (draft.intent() == AnswerDraft.Intent.EDITABLE) {
                state = CompletionFacts.ResponseState.EDITABLE;
                toFinalize.put(id, draft);
            } else {
                require(draft.intent() == AnswerDraft.Intent.PENDING_CONFIRMATION, CORRUPT);
                state = CompletionFacts.ResponseState.PENDING_CONFIRMATION;
            }
            items.add(new CompletionFacts.Item(id, state, CompletionFacts.Scope.APPLICABLE));
        }
        require(!items.isEmpty() && provisional.isEmpty(), CORRUPT);
        var mode = editable ? CompletionFacts.FinalizationMode.EDIT_UNTIL_SECTION_SUBMISSION
                : CompletionFacts.FinalizationMode.LOCK_ON_ACCEPTANCE;
        var completion = new CompletionFacts(1, mode, evidence.policy().visibleSection(section)
                .requireAllAnswersForVoluntarySubmission(), confirmed, items);
        var plan = completion.sectionPlan(expired);
        if (!toFinalize.isEmpty()) validateEditableResponses(attempt, form, section, toFinalize);
        finalizer.finalizeResponses(new SubmissionResponseFinalizer.Prepared(completion, toFinalize), plan, effectiveAt);
    }

    private void validateEditableResponses(UUID attempt, UUID form, UUID section, Map<UUID, AnswerDraft> toFinalize) {
        var scopes = drafts.editableSectionScopes(attempt, form, section);
        require(scopes.keySet().equals(toFinalize.keySet()), CORRUPT);
        toFinalize.forEach((id, draft) -> {
            var scope = scopes.get(id);
            require(scope.question().id().equals(draft.reference().questionRevisionId())
                    && scope.binding().response().equals(draft.reference().responseContract()), CORRUPT);
            EditableResponseEvidence.restore(draft, scope.question(), contracts.resolve(scope.binding()));
        });
    }

    private Evidence evidence(Access granted) {
        var layout = forms.find(granted.contentOwnerId(), granted.formId()).orElseThrow(() -> new SectionCommandException(CORRUPT));
        require(layout.revisionId().equals(granted.quizRevisionId()), CORRUPT);
        var stored = policies.find(layout.revisionId(), layout.policyId()).orElseThrow(() -> new SectionCommandException(CORRUPT));
        var policy = format.decode(stored.version(), stored.canonical(), stored.hash());
        var snapshot = snapshots.readCurrentSection(granted.contentOwnerId(), granted.policySnapshotId());
        require(policy.resolution().global().base().equals(snapshot.resolution().policy()), CORRUPT);
        require(policy.completionMode() == SectionExecutionPolicy.CompletionMode.SUBMIT_SECTION, UNSUPPORTED);
        var sections = layout.sections().stream().map(StructuredFormLayout.Section::sourceId).toList();
        var selected = Set.copyOf(sections);
        require(!sections.isEmpty() && policy.orderedSectionIds().stream().filter(selected::contains).toList().equals(sections), CORRUPT);
        return new Evidence(granted, layout, sections, policy, timing.read(granted, snapshot));
    }

    private SectionProgress current(Evidence evidence) {
        return current(evidence, progress.latest(evidence.access().attemptId()));
    }

    private SectionProgress current(Evidence evidence, Optional<Step> latest) {
        return latest.map(saved -> restore(evidence, saved)).orElseGet(SectionProgress::initial);
    }

    private SectionProgress restore(Evidence evidence, Step saved) {
        require(saved.attemptId().equals(evidence.access().attemptId()) && saved.formId().equals(evidence.layout().formId()), CORRUPT);
        return SectionProgress.restore(saved, evidence.sections());
    }

    private boolean permitted(Evidence evidence, UUID section, boolean continuing, Instant receivedAt) {
        if (evidence.access().lifecycle().state().execution() != AttemptLifecycle.Execution.IN_PROGRESS
                || receivedAt.isBefore(evidence.access().lifecycle().startedAt())
                || (evidence.timing() != null && evidence.timing().decide(receivedAt) != AttemptTiming.Decision.OPEN)) return false;
        return evidence.policy().visibleSection(section).duration() == null
                || clocks.filter(authority -> authority.permits(evidence.access().attemptId(), section, continuing, receivedAt)).isPresent();
    }

    private static Step step(Evidence evidence, UUID command, UUID section, Transition transition, SectionProgress state, Instant at) {
        return new Step(command, evidence.access().attemptId(), evidence.layout().formId(), section, transition, state, at);
    }

    private Result result(Evidence evidence, Step saved, boolean replay) {
        var state = restore(evidence, saved);
        ClockHandoff handoff = null;
        if (state.phase() == Phase.WAITING) {
            var next = evidence.policy().visibleSection(evidence.sections().get(state.closedCount()));
            handoff = new ClockHandoff(next.sectionId(), saved.effectiveAt(), next.clockActivationAfterClosure(),
                    next.maximumIncomingBreak(), next.duration());
        }
        var terminal = state.phase() == Phase.TERMINAL_REQUIRED ? saved.commandId() : null;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                count(replay ? "replayed" : saved.transition().name().toLowerCase(Locale.ROOT));
            }
        });
        return new Result(saved.attemptId(), saved.sectionId(), state.version(), state.phase(), saved.commandId(), replay, handoff, terminal);
    }

    private <T> T inTransaction(TransactionTemplate transaction, Supplier<T> operation) {
        AttemptTransactions.requireCompatible(transaction.getTransactionManager(), !transaction.isReadOnly());
        var returned = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            return transaction.execute(status -> {
                try {
                    var result = operation.get();
                    returned.set(true);
                    return result;
                }
                catch (RuntimeException failure) { throw safe(failure); }
            });
        } catch (RuntimeException failure) {
            var safe = !transaction.isReadOnly() && returned.get() ? new SectionCommandException(UNKNOWN_OUTCOME) : safe(failure);
            count(safe.reason().name().toLowerCase(Locale.ROOT));
            throw safe;
        }
    }

    private Instant now() { return CommandReceipt.time(clock.instant()); }

    private void count(String outcome) {
        try { metrics.counter("quizmaker.attempt.section", "version", "1", "outcome", outcome).increment(); }
        catch (RuntimeException ignored) { /* Metrics cannot affect authoritative state. */ }
    }

    private static SectionCommandException safe(RuntimeException failure) {
        AttemptTransactionException.preserve(failure);
        if (failure instanceof SectionCommandException known) return known;
        if (failure instanceof LifecycleException denials) return new SectionCommandException(switch (denials.reason()) {
            case INCOMPLETE_REQUIRED_SCOPE -> INCOMPLETE;
            case CONFIRMATION_REQUIRED -> CONFIRMATION_REQUIRED;
            default -> CORRUPT;
        });
        if (failure instanceof AnswerDraftException invalid && invalid.reason() == AnswerDraftException.Reason.CORRUPT)
            return new SectionCommandException(CORRUPT);
        if (failure instanceof SectionExecutionPolicyException policy) return new SectionCommandException(
                policy.reason() == SectionExecutionPolicyException.Reason.UNSUPPORTED_VERSION ? UNSUPPORTED : CORRUPT);
        if (failure instanceof ReceiptException receipt && receipt.reason() == ReceiptException.Reason.CORRUPT_RECEIPT)
            return new SectionCommandException(CORRUPT);
        if (failure instanceof PolicySnapshotException snapshot) return new SectionCommandException(switch (snapshot.reason()) {
            case UNSUPPORTED_VERSION, UNSUPPORTED_HASH_ALGORITHM -> UNSUPPORTED;
            case SNAPSHOT_UNAVAILABLE, PERSISTENCE_UNAVAILABLE -> UNAVAILABLE;
            default -> CORRUPT;
        });
        if (failure instanceof AttemptTimingException timing) return new SectionCommandException(
                timing.reason() == AttemptTimingException.Reason.UNSUPPORTED ? UNSUPPORTED
                        : timing.reason() == AttemptTimingException.Reason.UNAVAILABLE ? UNAVAILABLE : CORRUPT);
        return new SectionCommandException(SectionCommandException.Reason.valueOf(AttemptCommandFailures.translate(failure).reason().name()));
    }

    private record Evidence(Access access, StructuredFormLayout layout, List<UUID> sections, SectionExecutionPolicy policy,
                            AttemptTiming timing) {}
}
