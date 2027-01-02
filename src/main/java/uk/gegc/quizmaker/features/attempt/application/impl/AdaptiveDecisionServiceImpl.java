package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.domain.model.form.ProgressiveFormAppend;
import uk.gegc.quizmaker.features.attempt.domain.model.form.ProgressiveFormAppendException;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;
import uk.gegc.quizmaker.features.attempt.domain.model.ordering.FormOptionOrder;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.*;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveHistory.*;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveStrategy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.SubjectResolutionException;
import uk.gegc.quizmaker.features.attempt.domain.model.trace.ExecutionTrace;
import uk.gegc.quizmaker.features.attempt.domain.repository.*;
import uk.gegc.quizmaker.features.question.application.QuestionRevisionContractService;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

import static uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveDecisionException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveDecisionException.require;

@Service
public class AdaptiveDecisionServiceImpl implements AdaptiveDecisionService {
    private final PlatformTransactionManager transactions;
    private final AuthenticatedSubjectResolver subjects;
    private final AcceptedResponseRepository answers;
    private final AttemptLifecycleService lifecycle;
    private final ObjectProvider<Authority> authorities;
    private final AdaptiveFormService adaptive;
    private final AdaptiveDecisionRepository store;
    private final FixedFormRepository forms;
    private final FormOptionOrderRepository orders;
    private final PolicySnapshotService snapshots;
    private final QuizRevisionRepository revisions;
    private final QuestionRevisionContractService contracts;
    private final AdaptiveStrategy strategy;
    private final ExecutionTraceService trace;
    private final MeterRegistry metrics;
    private final Clock clock;

    public AdaptiveDecisionServiceImpl(PlatformTransactionManager transactions, AuthenticatedSubjectResolver subjects,
            AcceptedResponseRepository answers, AttemptLifecycleService lifecycle, ObjectProvider<Authority> authorities,
            AdaptiveFormService adaptive, AdaptiveDecisionRepository store, FixedFormRepository forms,
            FormOptionOrderRepository orders, PolicySnapshotService snapshots, QuizRevisionRepository revisions,
            QuestionRevisionContractService contracts, AdaptiveStrategy strategy, ExecutionTraceService trace,
            MeterRegistry metrics, Clock clock) {
        this.transactions = transactions;
        this.subjects = subjects;
        this.answers = answers;
        this.lifecycle = lifecycle;
        this.authorities = authorities;
        this.adaptive = adaptive;
        this.store = store;
        this.forms = forms;
        this.orders = orders;
        this.snapshots = snapshots;
        this.revisions = revisions;
        this.contracts = contracts;
        this.strategy = strategy;
        this.trace = trace;
        this.metrics = metrics;
        this.clock = clock;
    }

    private static final class Observation {
        String version = "unknown";
        Instant stateChangedAt;
    }

    @Override @Transactional(propagation = Propagation.MANDATORY)
    public Result decide(Command command) {
        AttemptTransactions.requireCompatible(transactions, true);
        var sample = Timer.start();
        var observation = new Observation();
        try {
            var result = execute(command, observation);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    String outcome = status != STATUS_COMMITTED ? "uncommitted" : result.replayed() ? "replayed"
                            : result.stop() == null ? "decided" : "stopped";
                    observe(sample, observation, outcome);
                }
            });
            return result;
        } catch (RuntimeException failure) {
            AttemptTransactionException.preserve(failure);
            var reason = classify(failure);
            observe(sample, observation, reason.name().toLowerCase(Locale.ROOT));
            throw new AdaptiveDecisionException(reason);
        }
    }

    private Result execute(Command c, Observation observation) {
        require(c != null && c.attemptId() != null && c.formId() != null && c.decisionId() != null
                && c.expectedStateVersion() > 0 && c.expectedFormVersion() >= 0 && c.expectedFormVersion() <= 20
                && (c.expectedFormVersion() == 0) == (c.acceptedResponseId() == null), INVALID);
        var providers = authorities.stream().limit(2).toList();
        require(providers.size() == 1, DENIED);
        var user = subjects.resolveCurrent(c.attemptId()).userId();
        require(answers.lockOwnBinding(user, c.attemptId()), DENIED);
        var state = lifecycle.lock(c.attemptId());
        var grant = providers.get(0).lock(c.attemptId(), user);
        require(grant != null && c.formId().equals(grant.formId()) && grant.ownerId() != null && grant.quizId() != null
                && grant.policySnapshotId() != null && grant.revisionId() != null && grant.configurationId() != null, DENIED);
        var bound = adaptive.read(grant.quizId(), grant.revisionId(), grant.formId())
                .orElseThrow(() -> new AdaptiveDecisionException(DENIED));
        require(bound.configurationId().equals(grant.configurationId()), DENIED);
        var config = bound.configuration();
        observation.version = Integer.toString(config.version());
        var scope = new Scope(c.attemptId(), user, grant.policySnapshotId(), grant.formId(), grant.revisionId(),
                grant.configurationId(), config.version(), config.fingerprint(grant.revisionId()));
        var history = store.lock(scope);
        var form = forms.findByIds(grant.ownerId(), List.of(scope.form())).stream().findFirst()
                .orElseThrow(() -> new AdaptiveDecisionException(CORRUPT));
        history.verify(scope, form);
        var policy = snapshots.readCurrent(grant.ownerId(), scope.policy()).resolution().policy();
        require(policy.content().quizRevisionId().equals(scope.revision()), CORRUPT);
        if (history.count() == 0) {
            orders.createOrReplay(grant.ownerId(), form, new FormOptionOrder(scope.form(), 1, policy.answerOrdering(), List.of()));
        }
        var order = orders.findByIds(grant.ownerId(), List.of(scope.form())).stream().findFirst()
                .orElseThrow(() -> new AdaptiveDecisionException(CORRUPT));
        require(order.policy().equals(policy.answerOrdering()), CORRUPT);

        // A later accepted answer or append must not make the original acknowledgement stale.
        for (var step : history.steps()) {
            if (!step.decision().equals(c.decisionId())) continue;
            require(step.state() == c.expectedStateVersion() && step.position() == c.expectedFormVersion()
                    && Objects.equals(step.responseId(), c.acceptedResponseId()), CONFLICT);
            return result(scope, step, true);
        }
        require(state.state().execution() == AttemptLifecycle.Execution.IN_PROGRESS && !history.stopped(), INACTIVE);
        require(c.expectedStateVersion() == state.rowVersion() && c.expectedFormVersion() == history.count(), STALE);

        require(state.state().answers() == (history.count() == 0 ? AttemptLifecycle.AnswerCollection.NOT_STARTED
                : AttemptLifecycle.AnswerCollection.IN_PROGRESS), CORRUPT);
        observation.stateChangedAt = state.updatedAt();
        contracts.declareScope(grant.ownerId(), Set.of(scope.revision()));
        var revision = revisions.findById(grant.ownerId(), scope.revision())
                .filter(r -> r.quizId().equals(grant.quizId()) && r.flat())
                .orElseThrow(() -> new AdaptiveDecisionException(CORRUPT));
        var work = new AdaptiveSelectionWork(store, form, order, revision, contracts.resolve(grant.ownerId(), scope.revision()));
        var answers = work.accepted(scope, history, c.acceptedResponseId());
        var input = new Input(AdaptiveStrategy.VERSION, new Reference(scope.attempt(), scope.revision(), scope.configuration()),
                config, Bank.fromRevision(revision), Set.copyOf(history.exclusions()), answers.accepted());
        var decision = strategy.decide(input);
        AdaptiveSelectionWork.validate(input, decision);
        return persist(c, scope, history, answers.latest(), decision, work);
    }

    private Result persist(Command c, Scope scope, AdaptiveHistory history, ResponseRef response,
                           Decision decision, ProgressiveFormAppendPort writer) {
        String fingerprint = AdaptiveHistory.input(history.head(), scope, c.decisionId(), c.expectedStateVersion(),
                c.expectedFormVersion(), response);
        UUID traceId = UUID.randomUUID();
        Step step;
        if (decision instanceof Selected selected) {
            var item = new ProgressiveFormAppend.Item(UUID.randomUUID(), selected.sourceItemId(), c.expectedFormVersion());
            var reference = new ProgressiveFormAppend.Reference(scope.form(), scope.revision(), 1);
            var identity = new ProgressiveFormAppend.Decision(1, ProgressiveFormAppend.DecisionKind.ADAPTIVE,
                    c.decisionId(), Objects.requireNonNullElse(c.acceptedResponseId(), c.decisionId()));
            var receipt = writer.append(new ProgressiveFormAppend.Request(1, reference, c.expectedFormVersion(), identity, List.of(item)));
            require(receipt.resultingFormVersion() == c.expectedFormVersion() + 1, CORRUPT);
            step = new Step(c.decisionId(), c.expectedStateVersion(), c.expectedFormVersion(), response,
                    fingerprint, item.id(), item.sourceItemId(), selected.reason().name(), selected.requestedGrade(), selected.selectedGrade(), traceId);
        } else {
            step = new Step(c.decisionId(), c.expectedStateVersion(), c.expectedFormVersion(), response,
                    fingerprint, null, null, ((Stopped) decision).reason().name(), null, null, traceId);
        }
        trace.append(new ExecutionTrace.Scope(scope.attempt(), scope.policy(), scope.form()),
                new ExecutionTrace.Event(1, traceId, ExecutionTrace.Type.ADAPTIVE_DECIDED, ExecutionTrace.Actor.SYSTEM,
                        new ExecutionTrace.Data(c.decisionId(), step.item(), null, null, ExecutionTrace.ReasonCode.ACCEPTED)));
        store.record(scope, history, step);
        return result(scope, step, false);
    }

    private static Result result(Scope scope, Step step, boolean replay) {
        boolean stop = step.item() == null;
        return new Result(step.decision(), scope.strategy(), scope.fingerprint(), step.position() + (stop ? 0 : 1),
                step.item(), stop ? StopReason.valueOf(step.reason()) : null, replay);
    }

    private static AdaptiveDecisionException.Reason classify(RuntimeException failure) {
        if (failure instanceof AdaptiveDecisionException e) return e.reason();
        if (DatabaseConflictException.from(failure).isPresent()) return RETRYABLE;
        if (failure instanceof SubjectResolutionException e)
            return e.reason() == SubjectResolutionException.Reason.UNAVAILABLE ? UNAVAILABLE : DENIED;
        if (failure instanceof QuestionSelectionException e)
            return e.reason() == QuestionSelectionException.Reason.UNSUPPORTED_STRATEGY_VERSION ? UNSUPPORTED : CORRUPT;
        if (failure instanceof ProgressiveFormAppendException) return CORRUPT;
        return UNAVAILABLE;
    }

    private void observe(Timer.Sample sample, Observation observation, String outcome) {
        try {
            sample.stop(metrics.timer("attempt.adaptive.decision", "version", observation.version, "outcome", outcome));
            if (outcome.equals("decided") || outcome.equals("stopped")) {
                var lag = Duration.between(observation.stateChangedAt, clock.instant());
                if (!lag.isNegative()) metrics.timer("attempt.adaptive.state.to.decision", "version", observation.version).record(lag);
            }
        } catch (RuntimeException ignored) { /* Telemetry never changes a command outcome. */ }
    }
}
