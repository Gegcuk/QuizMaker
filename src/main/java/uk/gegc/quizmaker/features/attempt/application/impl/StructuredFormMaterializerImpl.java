package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.FormOptionOrderService;
import uk.gegc.quizmaker.features.attempt.application.ParticipantFormProjector;
import uk.gegc.quizmaker.features.attempt.application.StructuredFormMaterializer;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedFormException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FormMaterializationException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout;
import uk.gegc.quizmaker.features.attempt.domain.model.ordering.AuthoredQuestionOrder;
import uk.gegc.quizmaker.features.attempt.domain.model.ordering.OptionOrderException;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.SelectionMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.SelectionPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicyException;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelectionException;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StructuredQuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.repository.SectionExecutionPolicyRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.FixedFormRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.StructuredFormRepository;
import uk.gegc.quizmaker.features.attempt.infra.policy.SectionExecutionPolicyFormat;
import uk.gegc.quizmaker.features.question.application.QuestionRevisionContractService;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.form.FormMaterializationException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.form.FormMaterializationException.require;

@Service
public class StructuredFormMaterializerImpl implements StructuredFormMaterializer {
    private final QuizRevisionRepository revisions;
    private final QuestionRevisionContractService contracts;
    private final SectionExecutionPolicyRepository policies;
    private final FormOptionOrderService orders;
    private final StructuredFormRepository layouts;
    private final FixedFormRepository forms;
    private final MeterRegistry metrics;
    private final TransactionTemplate write;
    private final TransactionTemplate read;
    private final SectionExecutionPolicyFormat format = new SectionExecutionPolicyFormat();

    public StructuredFormMaterializerImpl(QuizRevisionRepository revisions, QuestionRevisionContractService contracts,
                                          SectionExecutionPolicyRepository policies, FormOptionOrderService orders,
                                          StructuredFormRepository layouts, FixedFormRepository forms, PlatformTransactionManager manager,
                                          MeterRegistry metrics) {
        this.revisions = revisions;
        this.contracts = contracts;
        this.policies = policies;
        this.orders = orders;
        this.layouts = layouts;
        this.forms = forms;
        this.metrics = metrics;
        this.write = AttemptTransactions.readCommitted(manager);
        this.read = AttemptTransactions.readCommitted(manager);
        this.read.setReadOnly(true);
    }

    @Override
    public Materialized materialize(UUID ownerId, Command command) {
        AttemptTransactions.requireCompatible(write.getTransactionManager(), true);
        boolean standalone = !TransactionSynchronizationManager.isActualTransactionActive();
        try {
            return write.execute(status -> {
                try {
                    return materializeWithinTransaction(ownerId, command, standalone);
                } catch (DataAccessException | TransactionException failure) {
                    throw persistenceFailure(failure);
                }
            });
        } catch (DataAccessException | TransactionException failure) {
            var safeFailure = persistenceFailure(failure);
            record(failureOutcome(safeFailure));
            throw safeFailure;
        } catch (RuntimeException failure) {
            record(failureOutcome(failure));
            throw failure;
        }
    }

    private Materialized materializeWithinTransaction(UUID ownerId, Command command, boolean standalone) {
        require(ownerId != null, REVISION_UNAVAILABLE);
        require(command != null && command.form() != null && command.policyId() != null, INVALID_INPUT);
        UUID revisionId = command.form().quizRevisionId();
        if (standalone) {
            try {
                contracts.declareScope(ownerId, Set.of(revisionId));
            } catch (ContractResolutionException failure) {
                if (failure.reason() == ContractResolutionException.Reason.REVISION_UNAVAILABLE)
                    throw new FormMaterializationException(REVISION_UNAVAILABLE);
                throw failure;
            }
        }
        var revision = revisions.findById(ownerId, revisionId)
                .orElseThrow(() -> new FormMaterializationException(REVISION_UNAVAILABLE));
        require(revision.structured(), INPUT_MISMATCH);
        var policy = capturedResolution(revisionId, command.policyId());
        var base = policy.global().base();
        require(base.questionOrdering().algorithmVersion() == AuthoredQuestionOrder.VERSION, INPUT_MISMATCH);
        var validation = StructuredQuestionSelection.validate(new StructuredQuestionSelection.Request(
                StructuredQuestionSelection.VERSION, revision, policy, command.candidates(), command.selection(),
                command.constraints()));
        require(validation.valid(), INPUT_MISMATCH);
        var selected = new HashSet<>(command.selection().itemIds());
        requireSelectionMatchesPolicy(base.questionSelection(), command, selected);
        require(command.evidence() == null || command.evidence().matchesRevision(revision), INPUT_MISMATCH);
        require(selected.size() == command.form().items().size()
                && command.form().items().stream().allMatch(item -> selected.contains(item.sourceItemId())), INPUT_MISMATCH);
        var layout = StructuredFormLayout.capture(command.form(), revision, command.policyId());

        var resolved = contracts.resolve(ownerId, revision.id());
        // The canonical form root serializes duplicate identities before recording section evidence.
        var optionOrder = orders.createOrReplay(ownerId, command.form(), base.answerOrdering());
        boolean replayed = layouts.createOrReplay(ownerId, layout);
        if (command.evidence() != null) {
            var ordered = command.form().items().stream().map(item -> item.sourceItemId()).toList();
            forms.createSelectionOrReplay(ownerId, command.form(), new QuestionSelection.Result(1, command.evidence(), ordered));
        }
        var safe = ParticipantFormProjector.projectStructured(command.form(), revision, optionOrder, resolved);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                record(replayed ? "replay" : "materialized");
            }
        });
        return new Materialized(layout, safe);
    }

    private static void requireSelectionMatchesPolicy(SelectionPolicy policy, Command command, Set<UUID> selected) {
        var evidence = command.evidence();
        require((policy.mode() == SelectionMode.STRATIFIED) == (evidence != null), INPUT_MISMATCH);
        if (evidence != null) {
            require(evidence.configuration().equals(policy.configuration())
                    && evidence.quizRevisionId().equals(command.selection().source().revisionId())
                    && evidence.revisionSchemaVersion() == command.selection().source().schemaVersion()
                    && evidence.matchesItems(command.selection().itemIds()), INPUT_MISMATCH);
        }
        if (policy.mode() == SelectionMode.MANUAL_SET) {
            require(selected.equals(Set.copyOf(policy.manualItemIds())), INPUT_MISMATCH);
            return;
        }

        // Structured validation has already established unique, revision-bound candidates and valid exclusions.
        var excluded = new HashSet<>(command.constraints().excludedItemIds());
        int eligibleCount = 0;
        for (var candidate : command.candidates().items()) {
            if (!excluded.contains(candidate.id())) eligibleCount++;
        }
        try {
            require(selected.size() == policy.configuration().selectionSize(eligibleCount)
                    && (evidence == null || evidence.matchesCandidateCount(eligibleCount)), INPUT_MISMATCH);
        } catch (QuestionSelectionException failure) {
            throw new FormMaterializationException(INPUT_MISMATCH);
        }
    }

    private SectionPolicyResolution capturedResolution(UUID revisionId, UUID policyId) {
        var stored = policies.find(revisionId, policyId)
                .orElseThrow(() -> new FormMaterializationException(INPUT_MISMATCH));
        try {
            return format.decode(stored.version(), stored.canonical(), stored.hash()).resolution();
        } catch (SectionExecutionPolicyException rejected) {
            throw new FormMaterializationException(INPUT_MISMATCH);
        }
    }

    @Override
    public Optional<StructuredFormLayout> find(UUID ownerId, UUID formId) {
        AttemptTransactions.requireCompatible(read.getTransactionManager(), false);
        if (ownerId == null || formId == null) return Optional.empty();
        try {
            return read.execute(status -> layouts.find(ownerId, formId));
        } catch (DataAccessException | TransactionException failure) {
            throw persistenceFailure(failure);
        }
    }

    private static RuntimeException persistenceFailure(RuntimeException failure) {
        var conflict = DatabaseConflictException.from(failure);
        return conflict.isPresent() ? conflict.get() : new FormMaterializationException(PERSISTENCE_UNAVAILABLE);
    }

    private static String failureOutcome(RuntimeException failure) {
        if (failure instanceof DatabaseConflictException conflict) return conflict.outcome();
        if (failure instanceof FormMaterializationException material) {
            return switch (material.reason()) {
                case INVALID_MATERIAL -> "redaction_failure";
                case PERSISTENCE_UNAVAILABLE -> "persistence_unavailable";
                default -> "rejected";
            };
        }
        if ((failure instanceof OptionOrderException order
                && order.reason() == OptionOrderException.Reason.PERSISTENCE_UNAVAILABLE)
                || (failure instanceof FixedFormException form
                && form.reason() == FixedFormException.Reason.PERSISTENCE_UNAVAILABLE)
                || (failure instanceof ContractResolutionException contract
                && contract.reason() == ContractResolutionException.Reason.PERSISTENCE_UNAVAILABLE)) {
            return "persistence_unavailable";
        }
        return "rejected";
    }

    private void record(String outcome) {
        try {
            metrics.counter("quizmaker.attempt.form.structure", "version",
                    Integer.toString(StructuredFormLayout.VERSION), "outcome", outcome).increment();
        } catch (RuntimeException ignored) {
            // Telemetry cannot change the transaction outcome.
        }
    }
}
