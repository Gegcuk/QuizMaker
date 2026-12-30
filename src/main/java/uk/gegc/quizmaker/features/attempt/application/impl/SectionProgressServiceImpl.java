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
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedFormException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.CompletionFacts;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.LifecycleException;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AnswerChangeMode;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.ReceiptException;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.TimeoutScope;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionCommandException;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicyException;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress.Phase;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress.Step;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress.Transition;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionTiming;
import uk.gegc.quizmaker.features.attempt.domain.model.snapshot.PolicySnapshotException;
import uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTiming;
import uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTimingException;
import uk.gegc.quizmaker.features.attempt.domain.repository.*;
import uk.gegc.quizmaker.features.attempt.infra.policy.SectionExecutionPolicyFormat;
import uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput;
import uk.gegc.quizmaker.features.question.application.QuestionContractRegistry;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;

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
    private final SectionTimingRepository clocks;
    private final AcceptedResponseRepository answers;
    private final AnswerDraftRepository drafts;
    private final QuestionContractRegistry contracts;
    private final SubmissionResponseFinalizer finalizer;
    private final AttemptTerminalSubmission terminal;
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
            AttemptTimingService timing, SectionTimingRepository clocks, AcceptedResponseRepository answers,
            AnswerDraftRepository drafts, QuestionContractRegistry contracts, SubmissionResponseFinalizer finalizer,
            AttemptTerminalSubmission terminal, SectionProgressRepository progress,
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
        this.terminal = terminal;
        this.progress = progress;
        this.receipts = receipts;
        this.clock = clock;
        this.metrics = metrics;
        this.read = AttemptTransactions.readCommitted(manager);
        this.read.setReadOnly(true);
        this.write = AttemptTransactions.readCommitted(manager);
    }

    @Override public void initializeTiming(UUID attemptId) {
        require(attemptId != null && TransactionSynchronizationManager.isActualTransactionActive(), INVALID_INPUT);
        inTransaction(write, () -> {
            var evidence = lockParticipant(attemptId, Operation.ANSWER);
            require(current(evidence).version() == 0
                    && evidence.access().lifecycle().state().execution() == AttemptLifecycle.Execution.IN_PROGRESS, INACTIVE);
            var section = evidence.sections().get(0);
            var existing = clocks.findOpen(attemptId);
            if (existing.isPresent()) verifyTimer(evidence, Optional.empty(), section, existing.get());
            else schedule(evidence, section, evidence.access().lifecycle().startedAt(), null);
            return null;
        });
    }

    @Override public View read(UUID attemptId) {
        require(attemptId != null, INVALID_INPUT);
        return inTransaction(read, () -> {
            var evidence = evidence(access.requireSectionAccess(attemptId, Operation.VIEW));
            var previous = progress.latest(attemptId);
            var state = current(evidence, previous);
            var active = state.activeSection(evidence.sections());
            var timer = currentTimer(evidence, previous, state);
            var observedAt = now();
            var actions = List.<Action>of();
            if (evidence.access().canCreateAttempt() && (state.phase() == Phase.ACTIVE || state.phase() == Phase.WAITING)) {
                boolean continuing = state.phase() == Phase.WAITING;
                if (permitted(evidence, timer, continuing, observedAt)) {
                    actions = List.of(continuing ? Action.CONTINUE_SECTION
                            : lastSection(evidence, state) ? Action.FINISH_QUIZ : Action.SUBMIT_SECTION);
                }
            }
            return new View(attemptId, state.version(), presentedPhase(evidence, state), active, actions,
                    timingView(evidence, timer, observedAt));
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
            var evidence = lockParticipant(attemptId, subject.userId(), Operation.ANSWER);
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
                    var timer = currentTimer(evidence, previous, state);
                    require(permitted(evidence, timer, continuing, receivedAt), INACTIVE);
                    if (!continuing) {
                        require(!lastSection(evidence, state), INACTIVE);
                        completeResponses(evidence, section, confirmed, false, receivedAt);
                    }
                    var next = continuing ? state.open() : state.close(evidence.sections().size(), false);
                    var saved = step(evidence, commandId, section,
                            continuing ? Transition.OPENED : Transition.SUBMITTED, next, receivedAt);
                    progress.append(saved);
                    if (continuing && timer != null) {
                        var started = timer.startEarly(receivedAt);
                        if (started != timer) clocks.startEarly(timer, started);
                    }
                    if (!continuing) advanceTimer(evidence, saved, timer);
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
            if (bound.stratified()) bindings.verifyStratifiedForm(attempt, bound);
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
            var previous = progress.latest(attempt);
            var state = current(evidence, previous);
            require(state.version() == event.expectedVersion(), STALE);
            var timer = currentTimer(evidence, previous, state);
            var due = dueEvent(evidence, state, timer, observedAt);
            require(due.isPresent(), INACTIVE);
            require(due.get().equals(event), CONFLICT);
            return applyDue(evidence, state, timer, event, observedAt);
        });
    }

    @Override public Optional<Result> expireDue(Access captured, Instant observedAt) {
        require(captured != null && AttemptTiming.isRepresentableTime(observedAt)
                && TransactionSynchronizationManager.isActualTransactionActive(), INVALID_INPUT);
        AttemptTransactions.requireCompatible(write.getTransactionManager(), true);
        var evidence = evidence(captured);
        var previous = progress.latest(captured.attemptId());
        var state = current(evidence, previous);
        if (state.phase() == Phase.TERMINAL_REQUIRED) return previous.map(step -> result(evidence, step, true));
        var timer = currentTimer(evidence, previous, state);
        return dueEvent(evidence, state, timer, observedAt).map(event -> applyDue(evidence, state, timer, event, observedAt));
    }

    @Override public CommandReceipt.Acknowledgement finish(Access captured, AttemptSubmissionService.Command command,
            UUID commandId, Instant receivedAt) {
        requireTerminalTransaction(captured);
        var evidence = evidence(captured);
        var previous = lastStep(verifiedHistory(evidence));
        var state = current(evidence, previous);
        require(captured.stateVersion() == command.expectedStateVersion()
                && state.version() == command.expectedSectionVersion(), STALE);
        require(state.phase() == Phase.ACTIVE && lastSection(evidence, state), INACTIVE);
        state.requireActive(command.sectionId(), evidence.sections());
        require(previous.isEmpty() || !receivedAt.isBefore(previous.get().effectiveAt()), STALE);
        var timer = currentTimer(evidence, previous, state);
        require(permitted(evidence, timer, false, receivedAt), INACTIVE);
        var section = command.sectionId();
        var prepared = prepareResponses(evidence, section, state.closedCount(), command.completionConfirmed());
        var saved = step(evidence, commandId, section, Transition.SUBMITTED, state.close(evidence.sections().size(), false), receivedAt);
        progress.append(saved);
        advanceTimer(evidence, saved, timer);
        // Sample completion once and keep it at or after the section close and prior lifecycle write.
        // The same instant timestamps any newly finalized answers and the terminal tuple.
        var submittedAt = now();
        if (submittedAt.isBefore(receivedAt)) submittedAt = receivedAt;
        var updatedAt = captured.lifecycle().updatedAt();
        if (submittedAt.isBefore(updatedAt)) submittedAt = updatedAt;
        return terminal.finishSectioned(captured, evidence.layout(), commandId, prepared, submittedAt, false);
    }

    @Override public void verifyFinishReplay(Access captured, AttemptSubmissionService.Command command, UUID commandId) {
        requireTerminalTransaction(captured);
        var evidence = evidence(captured);
        var last = lastStep(verifiedHistory(evidence)).orElseThrow(() -> new SectionCommandException(CORRUPT));
        require(last.transition() == Transition.SUBMITTED && last.progress().phase() == Phase.COMPLETE
                && last.commandId().equals(commandId) && last.sectionId().equals(command.sectionId())
                && last.progress().version() - 1 == command.expectedSectionVersion()
                && !last.effectiveAt().isAfter(captured.lifecycle().submittedAt()), CORRUPT);
        require(clocks.findOpen(captured.attemptId()).isEmpty(), CORRUPT);
    }

    @Override public Optional<CommandReceipt.Acknowledgement> finishExpired(Access captured, UUID requestId, Instant observedAt) {
        requireTerminalTransaction(captured);
        var evidence = evidence(captured);
        var history = verifiedHistory(evidence);
        var step = lastStep(history).orElseThrow(() -> new SectionCommandException(CORRUPT));
        var state = step.progress();
        require(state.phase() == Phase.TERMINAL_REQUIRED && step.commandId().equals(requestId), CORRUPT);
        var predecessor = lastStep(history.subList(0, history.size() - 1));
        verifyTerminalExpiry(evidence, predecessor, step);
        if (observedAt.isBefore(step.effectiveAt())) return Optional.empty();
        // EXPIRED already closed its section and finalized eligible drafts in the journal transaction.
        var openSection = state.closedCount() < evidence.sections().size() ? step.sectionId() : null;
        var prepared = prepareResponses(evidence, openSection, state.closedCount(), false);
        return Optional.of(terminal.finishSectioned(captured, evidence.layout(), requestId, prepared, step.effectiveAt(), true));
    }

    private void verifyTerminalExpiry(Evidence evidence, Optional<Step> predecessor, Step recorded) {
        var attempt = evidence.access().attemptId();
        require(clocks.findOpen(attempt).isEmpty(), CORRUPT);
        var before = predecessor.map(Step::progress).orElseGet(SectionProgress::initial);
        SectionTiming timer = null;
        if (before.phase() == Phase.ACTIVE || before.phase() == Phase.WAITING) {
            var saved = clocks.findRetired(attempt, recorded.sectionId());
            boolean timed = evidence.policy().visibleSection(recorded.sectionId()).duration() != null;
            require(timed == saved.isPresent(), CORRUPT);
            if (timed) {
                timer = saved.orElseThrow();
                verifyTimer(evidence, predecessor, recorded.sectionId(), timer);
            }
        }
        var due = expiryEvent(evidence, before, timer)
                .orElseThrow(() -> new SectionCommandException(CORRUPT));
        require(due.eventId().equals(recorded.commandId()) && due.deadline().equals(recorded.effectiveAt())
                && due.sectionId().equals(recorded.sectionId())
                && recorded.transition() == (endsWholeAttempt(evidence, due) ? Transition.TERMINAL_DUE : Transition.EXPIRED),
                CORRUPT);
    }

    private List<Step> verifiedHistory(Evidence evidence) {
        // Each applicable section can open and close once. One extra row detects out-of-contract history.
        int limit = 2 * evidence.sections().size() + 1;
        var history = progress.history(evidence.access().attemptId(), limit);
        require(history.size() < limit, CORRUPT);
        var state = SectionProgress.initial();
        var previousAt = evidence.access().lifecycle().startedAt();
        require(previousAt != null, CORRUPT);
        for (var step : history) {
            var candidate = restore(evidence, step);
            require(!step.effectiveAt().isBefore(previousAt), CORRUPT);
            SectionProgress expected;
            try {
                expected = switch (step.transition()) {
                    case OPENED -> state.open();
                    case SUBMITTED -> state.close(evidence.sections().size(), false);
                    case EXPIRED -> state.close(evidence.sections().size(), true);
                    case TERMINAL_DUE -> state.terminalDue();
                };
            } catch (SectionCommandException invalid) {
                throw new SectionCommandException(CORRUPT);
            }
            require(candidate.equals(expected), CORRUPT);
            state = candidate;
            previousAt = step.effectiveAt();
        }
        return history;
    }

    private static Optional<Step> lastStep(List<Step> history) {
        return history.isEmpty() ? Optional.empty() : Optional.of(history.get(history.size() - 1));
    }

    private void requireTerminalTransaction(Access captured) {
        require(captured != null && captured.operation() == Operation.ANSWER
                && TransactionSynchronizationManager.isActualTransactionActive(), INVALID_INPUT);
        AttemptTransactions.requireCompatible(write.getTransactionManager(), true);
    }

    private static boolean lastSection(Evidence evidence, SectionProgress state) {
        return state.closedCount() == evidence.sections().size() - 1;
    }

    private static Phase presentedPhase(Evidence evidence, SectionProgress state) {
        return state.phase() == Phase.TERMINAL_REQUIRED
                && evidence.access().lifecycle().state().execution() == AttemptLifecycle.Execution.SUBMITTED
                ? Phase.COMPLETE : state.phase();
    }

    @Override public DeliveryEligibility checkDeliveryTiming(UUID attemptId) {
        require(attemptId != null, INVALID_INPUT);
        return inTransaction(write, () -> {
            var evidence = lockParticipant(attemptId, Operation.VIEW);
            var previous = progress.latest(attemptId);
            var state = current(evidence, previous);
            var timer = currentTimer(evidence, previous, state);
            var observedAt = now();
            var event = dueEvent(evidence, state, timer, observedAt);
            event.ifPresent(due -> applyDue(evidence, state, timer, due, observedAt));
            boolean open = state.phase() == Phase.ACTIVE || state.phase() == Phase.WAITING;
            return new DeliveryEligibility(event.isEmpty() && open && permitted(evidence, timer, false, observedAt),
                    timer == null ? null : timer.eventId());
        });
    }

    @Override public NavigationState navigationState(Access captured, Instant receivedAt) {
        require(captured != null && captured.operation() == Operation.VIEW && receivedAt != null
                && TransactionSynchronizationManager.isActualTransactionActive(), INVALID_INPUT);
        return inTransaction(write, () -> deliveryState(captured, receivedAt).navigation());
    }

    @Override public DeliveryState deliveryState(Access captured) {
        require(captured != null && captured.operation() == Operation.VIEW
                && TransactionSynchronizationManager.isActualTransactionActive(), INVALID_INPUT);
        return inTransaction(read, () -> deliveryState(captured, null));
    }

    @Override public NavigationState answerNavigation(Access captured, Instant receivedAt) {
        require(captured != null && captured.operation() == Operation.ANSWER && receivedAt != null
                && TransactionSynchronizationManager.isActualTransactionActive(), INVALID_INPUT);
        return inTransaction(read, () -> deliveryState(captured, receivedAt).navigation());
    }

    private DeliveryState deliveryState(Access captured, Instant receivedAt) {
        var evidence = evidence(captured);
        var previous = progress.latest(captured.attemptId());
        var state = current(evidence, previous);
        var timer = currentTimer(evidence, previous, state);
        var observedAt = receivedAt == null ? now() : receivedAt;
        var base = evidence.policy().resolution().global().base();
        boolean attemptOpen = state.phase() != Phase.TERMINAL_REQUIRED
                && permitted(evidence, null, false, observedAt)
                && !terminalSectionDue(evidence, state, timer, observedAt);
        var active = state.activeSection(evidence.sections());
        boolean activeOpen = attemptOpen && active != null
                && previous.map(step -> !observedAt.isBefore(step.effectiveAt())).orElse(true)
                && permitted(evidence, timer, false, observedAt);
        var navigation = new NavigationState(evidence.layout(), base.navigation(), base.delivery().mode(),
                state.closedCount(), active, attemptOpen, activeOpen, base.answerOrdering());
        return new DeliveryState(navigation, state.version(), presentedPhase(evidence, state), timingView(evidence, timer, observedAt),
                evidence.timing(), observedAt);
    }

    private static boolean terminalSectionDue(Evidence evidence, SectionProgress state, SectionTiming timer,
                                              Instant receivedAt) {
        if (timer == null || receivedAt.isBefore(timer.deadline())) return false;
        var selected = evidence.sections();
        var policy = evidence.policy();
        if (policy.expiryOutcome(selected.size() - state.closedCount(), false) == TimeoutScope.END_ATTEMPT) return true;

        // Start from the actual saved deadline, including any early continuation. Each later
        // clock is anchored to the previous effective expiry, as in the worker's handoff.
        // The selected order has already been validated against the order of the captured policy.
        var deadline = timer.deadline();
        int next = state.closedCount() + 1;
        for (var section : policy.resolution().sections()) {
            if (!selected.get(next).equals(section.sectionId())) continue;
            if (section.duration() == null) return false;
            deadline = SectionTiming.automaticDeadline(deadline, section.duration(), section.maximumBreakBeforeSection());
            if (receivedAt.isBefore(deadline)) return false;
            if (++next == selected.size()) return true;
        }
        throw new SectionCommandException(CORRUPT);
    }

    private Result applyDue(Evidence evidence, SectionProgress state, SectionTiming timer, Due event, Instant observedAt) {
        boolean terminalOnly = endsWholeAttempt(evidence, event);
        if (!terminalOnly) completeResponses(evidence, event.sectionId(), false, true, event.deadline());
        var saved = step(evidence, event.eventId(), event.sectionId(),
                terminalOnly ? Transition.TERMINAL_DUE : Transition.EXPIRED,
                terminalOnly ? state.terminalDue() : state.close(evidence.sections().size(), true), event.deadline());
        progress.append(saved);
        advanceTimer(evidence, saved, timer);
        if (saved.progress().phase() == Phase.TERMINAL_REQUIRED) expiry.removeWork(event.attemptId());
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                try {
                    metrics.timer("quizmaker.attempt.section.expiry.lag", "version", "1")
                            .record(Duration.between(event.deadline(), observedAt));
                } catch (RuntimeException ignored) { /* Metrics cannot affect authoritative state. */ }
            }
        });
        return result(evidence, saved, false);
    }

    private static boolean endsWholeAttempt(Evidence evidence, Due event) {
        return event.deadline().equals(overallDeadline(evidence))
                || evidence.policy().resolution().global().timeoutScope() == TimeoutScope.END_ATTEMPT;
    }

    @Override public void requireWritableItem(UUID attemptId, UUID formItemId, Instant receivedAt) {
        require(attemptId != null && formItemId != null && receivedAt != null
                && TransactionSynchronizationManager.isActualTransactionActive(), INVALID_INPUT);
        inTransaction(write, () -> {
            var evidence = lockParticipant(attemptId, Operation.ANSWER);
            var previous = progress.latest(attemptId);
            var state = current(evidence, previous);
            var active = state.activeSection(evidence.sections());
            require(active != null && evidence.layout().members().stream().anyMatch(item ->
                    active.equals(item.sectionId()) && formItemId.equals(item.formItemId())), NOT_FOUND);
            require(previous.isEmpty() || !receivedAt.isBefore(previous.get().effectiveAt()), STALE);
            require(permitted(evidence, currentTimer(evidence, previous, state), false, receivedAt), INACTIVE);
            return null;
        });
    }

    private Evidence lockParticipant(UUID attempt, Operation operation) {
        return lockParticipant(attempt, identity.resolveCurrent(attempt).userId(), operation);
    }

    private Evidence lockParticipant(UUID attempt, UUID subject, Operation operation) {
        require(answers.lockOwnBinding(subject, attempt), NOT_FOUND);
        lifecycle.lock(attempt);
        // Hold participant/resource authority through receipt lookup and any clock or section write.
        return evidence(access.requireSectionAccess(attempt, operation));
    }

    private void completeResponses(Evidence evidence, UUID section, boolean confirmed, boolean expired, Instant effectiveAt) {
        var prepared = prepareResponses(evidence, section, null, confirmed);
        finalizer.finalizeResponses(prepared, prepared.completion().sectionPlan(expired), effectiveAt);
    }

    /** A closure prepares one section. A terminal command accounts for the complete captured form. */
    private SubmissionResponseFinalizer.Prepared prepareResponses(Evidence evidence, UUID section,
            Integer closedCount, boolean confirmed) {
        var attempt = evidence.access().attemptId();
        var form = evidence.layout().formId();
        var accepted = new HashSet<UUID>();
        for (var reference : answers.references(attempt)) {
            require(form.equals(reference.formId()) && accepted.add(reference.formItemId()), CORRUPT);
        }
        boolean editable = evidence.policy().resolution().global().base().answerChange().mode()
                == AnswerChangeMode.EDIT_UNTIL_SECTION_SUBMISSION;
        var provisional = new HashMap<UUID, AnswerDraft>();
        var sectionDrafts = section == null ? List.<AnswerDraft>of() : drafts.explicitSectionResponses(attempt, form, section);
        for (var draft : sectionDrafts) {
            var id = draft.reference().formItemId();
            require(editable && draft.status() == AnswerDraft.Status.PRESENT
                    && draft.reference().attemptId().equals(attempt) && draft.reference().formId().equals(form)
                    && !accepted.contains(id) && provisional.put(id, draft) == null, CORRUPT);
        }
        require(accepted.isEmpty() && provisional.isEmpty() || evidence.access().lifecycle().state().answers()
                == AttemptLifecycle.AnswerCollection.IN_PROGRESS, CORRUPT);
        var toFinalize = new HashMap<UUID, AnswerDraft>();
        var items = new ArrayList<CompletionFacts.Item>();
        var closed = closedCount == null ? Set.<UUID>of() : Set.copyOf(evidence.sections().subList(0, closedCount));
        for (var member : evidence.layout().members()) {
            if (closedCount == null && !member.sectionId().equals(section)) continue;
            var id = member.formItemId();
            var draft = provisional.remove(id);
            CompletionFacts.ResponseState state;
            if (draft == null) state = accepted.remove(id) ? CompletionFacts.ResponseState.ACCEPTED : CompletionFacts.ResponseState.EMPTY;
            else if (draft.intent() == AnswerDraft.Intent.EDITABLE) {
                state = CompletionFacts.ResponseState.EDITABLE;
                toFinalize.put(id, draft);
            } else {
                require(draft.intent() == AnswerDraft.Intent.PENDING_CONFIRMATION, CORRUPT);
                state = CompletionFacts.ResponseState.PENDING_CONFIRMATION;
            }
            items.add(new CompletionFacts.Item(id, state, closed.contains(member.sectionId())
                    ? CompletionFacts.Scope.PERMANENTLY_CLOSED : CompletionFacts.Scope.APPLICABLE));
        }
        require(!items.isEmpty() && provisional.isEmpty() && (closedCount == null || accepted.isEmpty()), CORRUPT);
        var mode = editable ? CompletionFacts.FinalizationMode.EDIT_UNTIL_SECTION_SUBMISSION
                : CompletionFacts.FinalizationMode.LOCK_ON_ACCEPTANCE;
        var completion = new CompletionFacts(1, mode, section != null && evidence.policy().visibleSection(section)
                .requireAllAnswersForVoluntarySubmission(), confirmed, items);
        if (!toFinalize.isEmpty()) validateEditableResponses(attempt, form, section, toFinalize);
        return new SubmissionResponseFinalizer.Prepared(completion, toFinalize);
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
        var state = latest.map(saved -> restore(evidence, saved)).orElseGet(SectionProgress::initial);
        require(evidence.access().lifecycle().state().execution() != AttemptLifecycle.Execution.SUBMITTED
                || state.phase() == Phase.COMPLETE || state.phase() == Phase.TERMINAL_REQUIRED, CORRUPT);
        return state;
    }

    private SectionProgress restore(Evidence evidence, Step saved) {
        require(saved.attemptId().equals(evidence.access().attemptId()) && saved.formId().equals(evidence.layout().formId()), CORRUPT);
        return SectionProgress.restore(saved, evidence.sections());
    }

    private boolean permitted(Evidence evidence, SectionTiming timer, boolean continuing, Instant receivedAt) {
        if (evidence.access().lifecycle().state().execution() != AttemptLifecycle.Execution.IN_PROGRESS
                || receivedAt.isBefore(evidence.access().lifecycle().startedAt())
                || (evidence.timing() != null && evidence.timing().decide(receivedAt) != AttemptTiming.Decision.OPEN)) return false;
        return timer == null || !receivedAt.isBefore(continuing ? timer.eligibleAt() : timer.startsAt())
                && receivedAt.isBefore(timer.deadline());
    }

    private SectionTiming currentTimer(Evidence evidence, Optional<Step> previous, SectionProgress state) {
        var saved = clocks.findOpen(evidence.access().attemptId());
        boolean open = state.phase() == Phase.ACTIVE || state.phase() == Phase.WAITING;
        if (!open || evidence.policy().visibleSection(evidence.sections().get(state.closedCount())).duration() == null) {
            require(saved.isEmpty(), CORRUPT);
            return null;
        }
        var timer = saved.orElseThrow(() -> new SectionCommandException(CORRUPT));
        verifyTimer(evidence, previous, evidence.sections().get(state.closedCount()), timer);
        return timer;
    }

    private void verifyTimer(Evidence evidence, Optional<Step> previous, UUID section, SectionTiming timer) {
        var policy = evidence.policy().visibleSection(section);
        var attemptStart = evidence.access().lifecycle().startedAt();
        require(timer.formId().equals(evidence.layout().formId()) && timer.sectionId().equals(section)
                && !timer.eligibleAt().isBefore(attemptStart), CORRUPT);
        boolean first = previous.isEmpty();
        timer.verifyPolicy(policy.duration(), first ? null : policy.maximumIncomingBreak());
        if (first) {
            require(timer.startsAt().equals(attemptStart), CORRUPT);
            return;
        }
        var last = previous.orElseThrow();
        var breakEnd = timer.breakEndsAt();
        if (last.progress().phase() == Phase.WAITING) {
            require(last.effectiveAt().equals(timer.eligibleAt())
                    && (breakEnd == null || timer.startsAt().equals(breakEnd)), CORRUPT);
        } else {
            var closure = progress.byVersion(last.attemptId(), last.progress().version() - 1)
                    .orElseThrow(() -> new SectionCommandException(CORRUPT));
            var closed = restore(evidence, closure);
            require(closed.phase() == Phase.WAITING && closed.closedCount() == last.progress().closedCount()
                    && closure.effectiveAt().equals(timer.eligibleAt()), CORRUPT);
            var openedAt = last.effectiveAt();
            var expectedStart = timer.eligibleAt();
            if (breakEnd != null) expectedStart = openedAt.isBefore(breakEnd) ? openedAt : breakEnd;
            require(timer.startsAt().equals(expectedStart) && !openedAt.isBefore(timer.startsAt())
                    && openedAt.isBefore(timer.deadline()), CORRUPT);
        }
    }

    private void schedule(Evidence evidence, UUID section, Instant eligibleAt, Duration breakDuration) {
        var duration = evidence.policy().visibleSection(section).duration();
        if (duration != null) clocks.insert(SectionTiming.schedule(evidence.access().attemptId(), evidence.layout().formId(),
                section, eligibleAt, duration, breakDuration));
    }

    private void advanceTimer(Evidence evidence, Step saved, SectionTiming timer) {
        if (timer != null) clocks.retire(timer);
        var handoff = nextClock(evidence, saved);
        if (handoff != null) schedule(evidence, handoff.sectionId(), handoff.previousEffectiveClosure(), handoff.maximumBreak());
    }

    private Optional<Due> dueEvent(Evidence evidence, SectionProgress state, SectionTiming timer, Instant observedAt) {
        return expiryEvent(evidence, state, timer).filter(event -> !event.deadline().isAfter(observedAt));
    }

    private Optional<Due> expiryEvent(Evidence evidence, SectionProgress state, SectionTiming timer) {
        if (state.phase() == Phase.TERMINAL_REQUIRED
                || evidence.access().lifecycle().state().execution() != AttemptLifecycle.Execution.IN_PROGRESS)
            return Optional.empty();
        var overall = overallDeadline(evidence);
        var deadline = timer == null ? overall : timer.effectiveDeadline(overall);
        if (deadline == null) return Optional.empty();
        var attempt = evidence.access().attemptId();
        UUID event = deadline.equals(overall) ? UUID.nameUUIDFromBytes(
                ("attempt-section-overall-expiry:" + attempt).getBytes(StandardCharsets.UTF_8)) : timer.eventId();
        int index = Math.min(state.closedCount(), evidence.sections().size() - 1);
        return Optional.of(new Due(attempt, evidence.sections().get(index), state.version(), event, deadline));
    }

    private static Instant overallDeadline(Evidence evidence) {
        return evidence.timing() == null ? null : evidence.timing().effectiveDeadline();
    }

    private static TimingView timingView(Evidence evidence, SectionTiming timer, Instant observedAt) {
        if (timer == null) return null;
        var deadline = timer.effectiveDeadline(overallDeadline(evidence));
        var status = ClockStatus.RUNNING;
        if (!observedAt.isBefore(deadline)) status = ClockStatus.EXPIRED;
        else if (observedAt.isBefore(timer.eligibleAt())) status = ClockStatus.SCHEDULED;
        else if (observedAt.isBefore(timer.startsAt())) status = ClockStatus.BREAK;
        return new TimingView(status, observedAt, timer.startsAt(), deadline,
                status == ClockStatus.BREAK ? timer.breakEndsAt() : null);
    }

    private static Step step(Evidence evidence, UUID command, UUID section, Transition transition, SectionProgress state, Instant at) {
        return new Step(command, evidence.access().attemptId(), evidence.layout().formId(), section, transition, state, at);
    }

    private Result result(Evidence evidence, Step saved, boolean replay) {
        var state = restore(evidence, saved);
        var terminal = state.phase() == Phase.TERMINAL_REQUIRED ? saved.commandId() : null;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                count(replay ? "replayed" : saved.transition().name().toLowerCase(Locale.ROOT));
            }
        });
        return new Result(saved.attemptId(), saved.sectionId(), state.version(), state.phase(), saved.commandId(), replay,
                nextClock(evidence, saved), terminal);
    }

    private ClockHandoff nextClock(Evidence evidence, Step saved) {
        if (saved.progress().phase() != Phase.WAITING) return null;
        var next = evidence.policy().visibleSection(evidence.sections().get(saved.progress().closedCount()));
        return new ClockHandoff(next.sectionId(), saved.effectiveAt(), next.clockActivationAfterClosure(),
                next.maximumIncomingBreak(), next.duration());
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
        if (failure instanceof FixedFormException form && form.reason() == FixedFormException.Reason.INVALID_STORED_FORM)
            return new SectionCommandException(CORRUPT);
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
