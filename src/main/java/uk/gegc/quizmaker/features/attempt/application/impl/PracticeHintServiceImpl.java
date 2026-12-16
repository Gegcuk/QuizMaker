package uk.gegc.quizmaker.features.attempt.application.impl;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.function.Supplier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.*;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException;
import uk.gegc.quizmaker.features.attempt.domain.model.trace.ExecutionTrace.*;
import uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository;
import uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput;
import static uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException.require;

@Service
@ConditionalOnProperty(name = "quizmaker.attempts.practice-feedback-enabled", havingValue = "true")
public class PracticeHintServiceImpl implements PracticeHintService {
    private final TransactionTemplate read;
    private final AuthenticatedSubjectResolver identity;
    private final AttemptAccessService access;
    private final AttemptReadFactsService facts;
    private final AttemptLifecycleService lifecycle;
    private final AcceptedResponseRepository answers;
    private final CommandReceiptService receipts;
    private final ExecutionTraceService trace;
    private final PracticeFeedback practice;
    private final MeterRegistry metrics;

    public PracticeHintServiceImpl(AuthenticatedSubjectResolver identity, AttemptAccessService access,
            AttemptReadFactsService facts, AttemptLifecycleService lifecycle, AcceptedResponseRepository answers,
            CommandReceiptService receipts, ExecutionTraceService trace, PracticeFeedback practice,
            MeterRegistry metrics, PlatformTransactionManager manager) {
        this.identity = identity;
        this.access = access;
        this.facts = facts;
        this.lifecycle = lifecycle;
        this.answers = answers;
        this.receipts = receipts;
        this.trace = trace;
        this.practice = practice;
        this.metrics = metrics;
        read = AttemptTransactions.readCommitted(manager);
        read.setReadOnly(true);
    }

    @Override public Result request(Command c) {
        AttemptTransactions.requireCompatible(read.getTransactionManager(), true);
        try {
            require(c != null && c.attemptId() != null && c.formItemId() != null
                    && c.expectedStateVersion() >= 1 && c.key() != null, INVALID_INPUT);
            var subject = read.execute(status -> {
                try { return identity.resolve(c.attemptId()); }
                catch (RuntimeException failure) { throw AttemptCommandFailures.translate(failure); }
            });
            var input = JsonNodeFactory.instance.objectNode().put("formItemId", c.formItemId().toString());
            var request = new CommandReceipt.Request(1, subject.userId(), c.attemptId(), CommandReceipt.Operation.REQUEST_HINT,
                    c.formItemId(), c.expectedStateVersion(), c.key(), CanonicalCommandInput.fingerprint(1, input));
            class Invocation {
                String text;
                ResponseAcceptanceException failure;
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
                    lifecycle.lock(c.attemptId());
                    return access.requireAccess(c.attemptId(), AttemptAccessService.Operation.ANSWER);
                }), id -> call.checked(() -> {
                    var saved = facts.read(c.attemptId(), AttemptReadFactsService.Purpose.ACCEPT_RESPONSE);
                    require(saved.access().stateVersion() == c.expectedStateVersion(), STALE);
                    call.text = practice.hint(saved, c.formItemId(), null);
                    trace.append(new Scope(c.attemptId(), saved.access().policySnapshotId(), saved.form().id()),
                            new Event(1, id, Type.HINT_REQUESTED, Actor.PARTICIPANT,
                                    new Data(id, c.formItemId(), null, null, ReasonCode.DELIVERED)));
                    observeAfterCommit("delivered");
                    // Like a language selection, the hint does not transition answer collection.
                    return new CommandReceipt.Acknowledgement(1, c.attemptId(), id, saved.access().stateVersion());
                }), stored -> call.checked(() -> {
                    var ack = stored.acknowledgement();
                    require(ack.attemptId().equals(c.attemptId()) && ack.resultId().equals(stored.id())
                            && ack.stateVersion() == c.expectedStateVersion(), CORRUPT);
                    var saved = facts.read(c.attemptId(), AttemptReadFactsService.Purpose.ACCEPT_RESPONSE);
                    call.text = practice.hint(saved, c.formItemId(), stored.id());
                    observeAfterCommit("replayed");
                    return null;
                }));
            } catch (ReceiptException failure) {
                if (call.failure != null && (failure.reason() == ReceiptException.Reason.ACCESS_DENIED
                        || failure.reason() == ReceiptException.Reason.COMMAND_DENIED)) throw call.failure;
                throw failure;
            }
            return new Result(c.attemptId(), c.formItemId(), result.receipt().acknowledgement().stateVersion(),
                    result.replayed(), call.text);
        } catch (RuntimeException failure) {
            var safe = AttemptCommandFailures.translate(failure);
            observe(AttemptCommandFailures.outcome(safe));
            throw safe;
        }
    }

    private void observeAfterCommit(String outcome) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { observe(outcome); }
        });
    }

    private void observe(String outcome) {
        try { metrics.counter("quizmaker.attempt.hint", "outcome", outcome).increment(); }
        catch (RuntimeException ignored) { /* Metrics never determine the command outcome. */ }
    }
}
