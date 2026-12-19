package uk.gegc.quizmaker.features.attempt.application.impl;

import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.*;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.*;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ItemFeedback;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatch.AcceptedItem;
import uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository;
import uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput;
import static uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException.require;

@Service
public class ResponseAcceptanceServiceImpl implements ResponseAcceptanceService, ResponseAcceptanceService.Scenario {
    private final TransactionTemplate read;
    private final AuthenticatedSubjectResolver identity;
    private final AttemptAccessService access;
    private final AttemptReadFactsService facts;
    private final AttemptLifecycleService lifecycle;
    private final AcceptedResponseRepository answers;
    private final CommandReceiptService receipts;
    private final ExecutionTraceService trace;
    private final Clock clock;
    private final MeterRegistry metrics;

    private final PracticeFeedback practice;
    private final SectionResponseAcceptance sectionResponses;

    public ResponseAcceptanceServiceImpl(AuthenticatedSubjectResolver identity, AttemptAccessService access,
            AttemptReadFactsService facts, AttemptLifecycleService lifecycle, AcceptedResponseRepository answers,
            CommandReceiptService receipts, ExecutionTraceService trace, Clock clock, MeterRegistry metrics, PlatformTransactionManager manager) {
        this(identity, access, facts, lifecycle, answers, receipts, trace, clock, metrics, manager, null);
    }

    public ResponseAcceptanceServiceImpl(AuthenticatedSubjectResolver identity, AttemptAccessService access,
            AttemptReadFactsService facts, AttemptLifecycleService lifecycle, AcceptedResponseRepository answers,
            CommandReceiptService receipts, ExecutionTraceService trace, Clock clock, MeterRegistry metrics, PlatformTransactionManager manager,
            @org.springframework.lang.Nullable PracticeFeedback practice) {
        this(identity, access, facts, lifecycle, answers, receipts, trace, clock, metrics, manager, practice, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ResponseAcceptanceServiceImpl(AuthenticatedSubjectResolver identity, AttemptAccessService access,
            AttemptReadFactsService facts, AttemptLifecycleService lifecycle, AcceptedResponseRepository answers,
            CommandReceiptService receipts, ExecutionTraceService trace, Clock clock, MeterRegistry metrics, PlatformTransactionManager manager,
            @org.springframework.lang.Nullable PracticeFeedback practice,
            @org.springframework.lang.Nullable SectionResponseAcceptance sectionResponses) {
        this.practice = practice;
        this.sectionResponses = sectionResponses;
        this.read = AttemptTransactions.readCommitted(manager); this.read.setReadOnly(true);
        this.identity = identity; this.access = access; this.facts = facts; this.lifecycle = lifecycle;
        this.answers = answers; this.receipts = receipts; this.trace = trace; this.clock = clock; this.metrics = metrics;
    }

    @Override public Result accept(Command c) { return accept(c, false); }

    @Override public Result acceptBranch(Command c) { return accept(c, true); }

    private Result accept(Command c, boolean branch) {
        AttemptTransactions.requireCompatible(read.getTransactionManager(), true);
        Timer.Sample timer = Timer.start(); String outcome = "unavailable";
        try {
            var receivedAt = clock.instant();
            require(c != null && c.attemptId() != null && c.formItemId() != null && c.expectedStateVersion() >= 0
                    && c.key() != null, INVALID_INPUT);
            var subject = read.execute(status -> {
                try { return identity.resolve(c.attemptId()); }
                catch (RuntimeException failure) { throw AttemptCommandFailures.translate(failure); }
            });
            boolean sectioned = !branch && sectionResponses != null && read.execute(status -> {
                try { return sectionResponses.matches(c.attemptId(), subject.userId()); }
                catch (RuntimeException failure) { throw AttemptCommandFailures.translate(failure); }
            });
            var stable = canonical(c, receivedAt, branch, sectioned);
            var input = stable.deepCopy().put("type", c.type().name());
            var request = new CommandReceipt.Request(1, subject.userId(), c.attemptId(), AttemptCommands.Type.SUBMIT_ANSWER,
                    c.formItemId(), c.expectedStateVersion(), c.key(), CanonicalCommandInput.fingerprint(1, input));
            class Invocation {
                ResponseAcceptanceException failure;
                AttemptAccessService.Access authorization;
                ItemFeedback feedback;
                <T> T checked(Supplier<T> work) {
                    try { return work.get(); }
                    catch (RuntimeException rejected) { failure = AttemptCommandFailures.translate(rejected); throw failure; }
                }
            }
            var call = new Invocation();
            CommandReceipt.Result result;
            try {
                result = receipts.execute(request, () -> call.checked(() -> {
                    require(answers.lockOwnBinding(subject.userId(), c.attemptId()), NOT_FOUND);
                    // Serialize before shared access/content reads; no shared-to-exclusive upgrade race.
                    lifecycle.lock(c.attemptId());
                    var operation = AttemptAccessService.Operation.ANSWER;
                    if (sectioned) return call.authorization = access.requireSectionAccess(c.attemptId(), operation);
                    return call.authorization = branch ? access.requireBranchAccess(c.attemptId(), operation)
                            : access.requireAccess(c.attemptId(), operation);
                }), id -> call.checked(() -> {
                    if (sectioned) {
                        var prepared = sectionResponses.prepare(c, stable, call.authorization, receivedAt);
                        return AcceptedResponseWork.persist(prepared, call.authorization, call.authorization.lifecycle(),
                                id, answers, lifecycle, trace, clock).acknowledgement();
                    }
                    return acceptFresh(c, stable, id, receivedAt, branch, value -> call.feedback = value);
                }),
                        stored -> call.checked(() -> {
                            if (!branch && !sectioned && practice != null && !call.authorization.lifecycle().state().terminal()) {
                                var ack = stored.acknowledgement();
                                require(c.attemptId().equals(ack.attemptId()), CORRUPT);
                                var item = new AcceptedItem(c.formItemId(), ack.resultId());
                                call.feedback = practice.replay(c.attemptId(), List.of(item), stored.id(), false,
                                        () -> facts.read(c.attemptId(), AttemptReadFactsService.Purpose.ACCEPT_RESPONSE))
                                        .get(c.formItemId());
                            }
                            return null;
                        }));
            } catch (ReceiptException failure) {
                if (call.failure != null && (failure.reason() == ReceiptException.Reason.ACCESS_DENIED
                        || failure.reason() == ReceiptException.Reason.COMMAND_DENIED)) throw call.failure;
                throw failure;
            }
            var ack = result.receipt().acknowledgement();
            outcome = result.replayed() ? "replayed" : "accepted";
            return new Result(ack.attemptId(), ack.resultId(), ack.stateVersion(), result.replayed(), call.feedback);
        } catch (RuntimeException failure) {
            var safe = AttemptCommandFailures.translate(failure); outcome = AttemptCommandFailures.outcome(safe); throw safe;
        } finally {
            try { timer.stop(Timer.builder("quizmaker.attempt.response").tags("version", "1", "outcome", outcome).register(metrics)); }
            catch (RuntimeException ignored) { /* optional telemetry does not change command authority */ }
        }
    }

    private ObjectNode canonical(Command command, Instant receivedAt, boolean branch, boolean sectioned) {
        try {
            return StableResponseNormalizer.canonical(command.type(), command.response());
        } catch (ResponseAcceptanceException invalid) {
            if (!invalid.needsFieldContext()) throw invalid;
            // Rejected content has no canonical command identity. Enrich it through the current
            // read authority without touching receipts or disclosing why a binding is unavailable.
            ResponseAcceptanceException associated;
            try {
                associated = read.execute(status -> {
                    var rejection = sectioned
                            ? sectionResponses.associateIfAnswerable(command,
                                    access.requireSectionAccess(command.attemptId(), AttemptAccessService.Operation.ANSWER), receivedAt, invalid)
                            : AcceptedResponseWork.associateIfAnswerable(
                                    readAnswerFacts(command, receivedAt, branch), command.formItemId(), command.type(),
                                    command.expectedStateVersion(), () -> answers.exists(command.attemptId(), command.formItemId()), invalid);
                    // Returning the diagnostic must still roll back a participating command.
                    status.setRollbackOnly();
                    return rejection;
                });
            } catch (RuntimeException unavailable) {
                throw switch (AttemptCommandFailures.translate(unavailable).reason()) {
                    case IN_PROGRESS, RETRYABLE, UNKNOWN_OUTCOME, UNAVAILABLE, CORRUPT -> invalid.withFailedFieldLookup();
                    default -> invalid;
                };
            }
            throw associated;
        }
    }

    private CommandReceipt.Acknowledgement acceptFresh(Command c, ObjectNode stable, UUID commandId, Instant receivedAt, boolean branch,
                                                      java.util.function.Consumer<ItemFeedback> feedback) {
        var saved = readAnswerFacts(c, receivedAt, branch);
        var prepared = AcceptedResponseWork.prepare(saved, c.formItemId(), c.type(), stable,
                c.expectedStateVersion(), commandId, () -> answers.exists(c.attemptId(), c.formItemId()));
        var ack = AcceptedResponseWork.persist(prepared, saved, saved.access().lifecycle(), commandId, answers, lifecycle, trace, clock).acknowledgement();
        if (!branch && practice != null) {
            var item = new AcceptedItem(c.formItemId(), ack.resultId());
            feedback.accept(practice.capture(saved, List.of(prepared), List.of(item)).get(c.formItemId()));
        }
        return ack;
    }

    private AttemptReadFactsService.Facts readAnswerFacts(Command c, Instant receivedAt, boolean branch) {
        var saved = facts.read(c.attemptId(), branch ? AttemptReadFactsService.Purpose.BRANCH_RESPONSE : AttemptReadFactsService.Purpose.ACCEPT_RESPONSE, receivedAt);
        // ALL_AT_ONCE exposes this complete fixed form; no per-item delivery cursor is invented.
        if (branch) ParticipantFormProjector.projectBranch(saved.form(), saved.revision(), saved.order(), saved.contracts());
        else ParticipantFormProjector.project(saved.form(), saved.revision(), saved.order(), saved.contracts());
        return saved;
    }
}
