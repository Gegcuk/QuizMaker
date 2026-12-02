package uk.gegc.quizmaker.features.attempt.application.impl;

import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.application.AttemptAccessService.NavigationAccess;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands;
import uk.gegc.quizmaker.features.attempt.domain.model.navigation.*;
import uk.gegc.quizmaker.features.attempt.domain.model.navigation.FlatNavigation.Cursor;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.*;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionCommandException;
import uk.gegc.quizmaker.features.attempt.domain.model.trace.ExecutionTrace;
import uk.gegc.quizmaker.features.attempt.domain.repository.*;
import uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput;
import uk.gegc.quizmaker.features.question.application.QuestionContractRegistry;
import uk.gegc.quizmaker.features.quiz.application.QuizCaseContentReader;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;
import static uk.gegc.quizmaker.features.attempt.domain.model.navigation.NavigationException.*;

@Service
public class NavigationServiceImpl implements NavigationService {
    private final AuthenticatedSubjectResolver identity;
    private final AttemptAccessService access;
    private final AttemptReadFactsService facts;
    private final SectionNavigation sectionNavigation;
    private final AttemptLifecycleService lifecycle;
    private final AcceptedResponseRepository answers;
    private final NavigationRepository navigation;
    private final CommandReceiptService receipts;
    private final ExecutionTraceService trace;
    private final TransactionTemplate read;
    private final MeterRegistry metrics;
    private final java.time.Clock clock;

    public NavigationServiceImpl(AuthenticatedSubjectResolver identity, AttemptAccessService access, AttemptReadFactsService facts,
            SectionProgressService sections,
            AttemptLifecycleService lifecycle, AcceptedResponseRepository answers, NavigationRepository navigation,
            CommandReceiptService receipts, ExecutionTraceService trace, QuizCaseContentReader caseContent,
            QuizRevisionRepository revisions, FormOptionOrderRepository orders, QuestionContractRegistry contracts,
            PlatformTransactionManager manager, MeterRegistry metrics, java.time.Clock clock) {
        this.identity = identity; this.access = access; this.facts = facts; this.lifecycle = lifecycle; this.answers = answers;
        this.navigation = navigation; this.receipts = receipts; this.trace = trace; this.metrics = metrics; this.clock = clock;
        this.sectionNavigation = new SectionNavigation(sections, answers, navigation, trace, caseContent, revisions, orders, contracts);
        this.read = AttemptTransactions.readCommitted(manager); this.read.setReadOnly(true);
    }

    @Override public Result navigate(Command c) { return execute(c, false, null); }

    @Override public Result next(NextCommand c) {
        require(c != null, Reason.INVALID_INPUT);
        return execute(new Command(c.attemptId(), null, c.expectedStateVersion(), c.expectedNavigationVersion(), c.key()),
                true, c.expectedSectionVersion());
    }

    private Result execute(Command c, boolean next, Long expectedSectionVersion) {
        AttemptTransactions.requireCompatible(read.getTransactionManager(), true);
        String outcome = "unavailable";
        try {
            var receivedAt = clock.instant();
            require(c != null && c.attemptId() != null && (next || c.formItemId() != null) && c.expectedStateVersion() >= 0
                    && c.key() != null && (c.expectedNavigationVersion() == null || c.expectedNavigationVersion() > 0
                            || next && expectedSectionVersion != null && c.expectedNavigationVersion() == 0)
                    && (expectedSectionVersion == null || expectedSectionVersion >= 0), Reason.INVALID_INPUT);
            var subject = read.execute(status -> {
                try { return identity.resolve(c.attemptId()); }
                catch (RuntimeException failure) { throw safe(failure); }
            });
            var input = JsonNodeFactory.instance.objectNode();
            if (next) input.put("direction", "NEXT");
            if (c.expectedNavigationVersion() != null) input.put("expectedNavigationVersion", c.expectedNavigationVersion());
            if (expectedSectionVersion != null) input.put("expectedSectionVersion", expectedSectionVersion);
            var request = new CommandReceipt.Request(1, subject.userId(), c.attemptId(), AttemptCommands.Type.NAVIGATE_TO_ITEM,
                    next ? c.attemptId() : c.formItemId(), c.expectedStateVersion(), c.key(), CanonicalCommandInput.fingerprint(1, input));
            class Invocation {
                NavigationException failure;
                NavigationAccess granted;
                <T> T checked(Supplier<T> action) {
                    try { return action.get(); } catch (RuntimeException rejected) { failure = safe(rejected); throw failure; }
                }
            }
            var call = new Invocation();
            CommandReceipt.Result executed;
            try {
                executed = receipts.execute(request, () -> call.checked(() -> {
                    require(answers.lockOwnBinding(subject.userId(), c.attemptId()), Reason.NOT_FOUND);
                    lifecycle.lock(c.attemptId());
                    call.granted = access.requireNavigationAccess(c.attemptId());
                    return call.granted;
                }), id -> call.checked(() -> {
                    if (expectedSectionVersion != null) {
                        require(call.granted.sectioned(), Reason.UNSUPPORTED);
                        return sectionNavigation.deliverFirst(c, id, expectedSectionVersion, call.granted.attempt());
                    }
                    return call.granted.sectioned() ? sectionNavigation.move(c, id, next, receivedAt, call.granted.attempt())
                            : move(c, id, next, receivedAt);
                }));
            } catch (ReceiptException failure) {
                if (call.failure != null && (failure.reason() == ReceiptException.Reason.ACCESS_DENIED
                        || failure.reason() == ReceiptException.Reason.COMMAND_DENIED)) throw call.failure;
                throw failure;
            }
            var ack = executed.receipt().acknowledgement();
            var result = read.execute(s -> call.checked(() -> navigation.result(ack.resultId(), call.granted.attempt().formId())
                    .orElseThrow(() -> new NavigationException(Reason.CORRUPT))));
            require(result.commandId().equals(executed.receipt().id()) && result.attemptId().equals(c.attemptId())
                    && (next || result.targetFormItemId().equals(c.formItemId())) && ack.attemptId().equals(c.attemptId())
                    && ack.stateVersion() == c.expectedStateVersion(), Reason.CORRUPT);
            var cursor = result.cursor();
            boolean sectioned = call.granted.sectioned();
            boolean readback = switch (result.sectionView()) {
                case ACTIVE -> {
                    require(sectioned, Reason.CORRUPT);
                    yield false;
                }
                case CLOSED_READBACK -> {
                    require(sectioned && !next && cursor == null, Reason.CORRUPT);
                    yield true;
                }
                case WHOLE_SECTION -> {
                    require(sectioned && next && expectedSectionVersion != null && cursor == null
                            && c.expectedNavigationVersion() == 0, Reason.CORRUPT);
                    yield false;
                }
                case UNRECORDED -> {
                    require(!sectioned || executed.replayed(), Reason.CORRUPT);
                    // Prior structured receipts had no view marker and returned VIEW_ATTEMPT
                    // whenever their original cursor was absent. Keep that response on replay.
                    yield sectioned && cursor == null;
                }
            };
            require(cursor == null ? !next && (readback || c.expectedNavigationVersion() == null)
                    || result.sectionView() == NavigationRepository.SectionView.WHOLE_SECTION
                    : cursor.currentFormItemId().equals(result.targetFormItemId()) && c.expectedNavigationVersion() != null
                    && ((!next && cursor.version() == c.expectedNavigationVersion()) || c.expectedNavigationVersion() < Long.MAX_VALUE
                        && cursor.version() == c.expectedNavigationVersion() + 1), Reason.CORRUPT);
            outcome = executed.replayed() ? "replayed" : "navigated";
            return new Result(result.attemptId(), result.targetFormItemId(), ack.stateVersion(), cursor,
                    executed.replayed(), readback);
        } catch (RuntimeException failure) {
            var safe = safe(failure); outcome = safe.reason().name().toLowerCase(Locale.ROOT); throw safe;
        } finally {
            try { metrics.counter("quizmaker.attempt.navigation", "version", "1", "outcome", outcome).increment(); }
            catch (RuntimeException ignored) { /* telemetry never changes command authority */ }
        }
    }

    private CommandReceipt.Acknowledgement move(Command c, UUID commandId, boolean next, java.time.Instant receivedAt) {
        var saved = facts.read(c.attemptId(), AttemptReadFactsService.Purpose.NAVIGATION, receivedAt);
        ParticipantFormProjector.project(saved.form(), saved.revision(), saved.order(), saved.contracts());
        require(saved.access().stateVersion() == c.expectedStateVersion(), Reason.STALE);
        require(!next || saved.oneAtATime(), Reason.UNSUPPORTED);
        var context = saved.navigation();
        if (saved.oneAtATime()) {
            require(c.expectedNavigationVersion() != null && c.expectedNavigationVersion() > 0, Reason.INVALID_INPUT);
            require(context.cursor().version() == c.expectedNavigationVersion(), Reason.STALE);
            // Forward delivery has no client target. Explicit navigation may only revisit a
            // current/earlier stop; every such stop was made available by canonical advancement.
            if (!next) require(context.items().indexOf(c.formItemId()) >= 0
                    && context.items().indexOf(c.formItemId()) <= context.items().indexOf(context.cursor().currentFormItemId()), Reason.NOT_FOUND);
        }
        UUID target = next ? context.next() : c.formItemId();
        context.check(target, c.expectedNavigationVersion());
        var state = saved.access().lifecycle();
        var decision = AttemptCommands.evaluate(new AttemptCommands.Command(1, AttemptCommands.Type.NAVIGATE_TO_ITEM),
                new AttemptCommands.Context(AttemptCommands.Access.VERIFIED, saved.policy(), state.state(), state.rowVersion(),
                        new AttemptCommands.ItemFacts(true, true, answers.exists(c.attemptId(), target)
                                ? uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.CompletionFacts.ResponseState.ACCEPTED
                                : uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.CompletionFacts.ResponseState.EMPTY,
                                target, saved.navigation()), null),
                new AttemptCommands.Metadata(c.expectedStateVersion(), commandId,
                        uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.CommandIdentity.FRESH));
        require(decision.outcome() == AttemptCommands.Outcome.ALLOWED, Reason.CORRUPT);
        Cursor cursor = saved.navigation().cursor();
        if (cursor != null && !cursor.currentFormItemId().equals(target)) {
            require(cursor.version() < Long.MAX_VALUE && navigation.move(c.attemptId(), cursor.version(), target), Reason.STALE);
            cursor = new Cursor(cursor.formId(), target, cursor.version() + 1);
            if (saved.oneAtATime()) trace.append(new ExecutionTrace.Scope(c.attemptId(), saved.access().policySnapshotId(), saved.form().id()),
                    new ExecutionTrace.Event(1, UUID.randomUUID(), ExecutionTrace.Type.QUESTION_DELIVERED, ExecutionTrace.Actor.PARTICIPANT,
                            new ExecutionTrace.Data(commandId, target, null, null, ExecutionTrace.ReasonCode.DELIVERED)));
        }
        navigation.record(new NavigationRepository.Result(commandId, c.attemptId(), target, cursor));
        trace.append(new ExecutionTrace.Scope(c.attemptId(), saved.access().policySnapshotId(), saved.form().id()),
                new ExecutionTrace.Event(1, UUID.randomUUID(), ExecutionTrace.Type.ITEM_NAVIGATED, ExecutionTrace.Actor.PARTICIPANT,
                        new ExecutionTrace.Data(commandId, target, null, null, ExecutionTrace.ReasonCode.NAVIGATED)));
        return new CommandReceipt.Acknowledgement(1, c.attemptId(), commandId, saved.access().stateVersion());
    }

    private static NavigationException safe(RuntimeException failure) {
        AttemptTransactionException.preserve(failure);
        if (failure instanceof NavigationException known) return new NavigationException(known.reason());
        if (failure instanceof SectionCommandException section) return new NavigationException(switch (section.reason()) {
            case INCOMPLETE, CONFIRMATION_REQUIRED -> Reason.CORRUPT;
            default -> Reason.valueOf(section.reason().name());
        });
        return new NavigationException(Reason.valueOf(AttemptCommandFailures.translate(failure).reason().name()));
    }
}
