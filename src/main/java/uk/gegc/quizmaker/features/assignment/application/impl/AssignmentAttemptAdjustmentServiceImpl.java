package uk.gegc.quizmaker.features.assignment.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAdministrationAuthority;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAttemptAdjustmentService;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentAttemptAdjustmentRepository;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentAttemptAdjustmentRepository.Saved;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentPublicationRepository;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AttemptLimitMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AttemptLimitPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.retake.RetakeEligibility;
import uk.gegc.quizmaker.features.attempt.domain.model.retake.RetakeEligibility.*;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptAllowanceRepository;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Status.PUBLISHED;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.*;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;
import static uk.gegc.quizmaker.features.user.domain.model.PermissionName.ASSIGNMENT_MANAGE_ATTEMPTS;
import static uk.gegc.quizmaker.features.user.domain.model.PermissionName.ATTEMPT_RESTORE_PLATFORM_FAULT;

@Service
public class AssignmentAttemptAdjustmentServiceImpl implements AssignmentAttemptAdjustmentService {
    private final AssignmentPublicationRepository publications;
    private final AssignmentAttemptAdjustmentRepository adjustments;
    private final AttemptAllowanceRepository allowances;
    private final AuthenticatedUserLookup users;
    private final List<AssignmentAdministrationAuthority> authorities;
    private final ExecutionAuditService audit;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public AssignmentAttemptAdjustmentServiceImpl(AssignmentPublicationRepository publications,
            AssignmentAttemptAdjustmentRepository adjustments, AttemptAllowanceRepository allowances,
            AuthenticatedUserLookup users, List<AssignmentAdministrationAuthority> authorities,
            ExecutionAuditService audit, Clock clock, MeterRegistry metrics, PlatformTransactionManager manager) {
        this.publications = publications;
        this.adjustments = adjustments;
        this.allowances = allowances;
        this.users = users;
        this.authorities = List.copyOf(authorities);
        this.audit = audit;
        this.clock = clock;
        this.metrics = metrics;
        this.transaction = AttemptTransactions.readCommitted(manager);
    }

    @Override public Result adjust(Command command) {
        validate(command);
        try {
            AttemptTransactions.requireCompatible(transaction.getTransactionManager(), true);
            return transaction.execute(status -> {
                try { return apply(command); }
                catch (AssignmentPublicationException failure) { throw failure.sanitized(); }
                catch (RuntimeException failure) { throw new AssignmentPublicationException(PERSISTENCE_UNAVAILABLE); }
            });
        } catch (AttemptTransactionException failure) {
            throw new AssignmentPublicationException(UNSUPPORTED_TRANSACTION);
        } catch (AssignmentPublicationException failure) {
            throw failure.sanitized();
        } catch (RuntimeException failure) {
            throw new AssignmentPublicationException(PERSISTENCE_UNAVAILABLE);
        }
    }

    private Result apply(Command command) {
        UUID actor = AssignmentActors.lockActor(users);
        var assignment = command.assignmentId();
        var learner = command.learnerId();
        var head = publications.headForStart(assignment)
                .orElseThrow(() -> new AssignmentPublicationException(UNAVAILABLE));
        require(authorities.size() == 1, UNAVAILABLE);
        var authority = authorities.get(0);
        var eligible = authority.lockEligibleUsers(head, Set.copyOf(List.of(actor, learner)));
        require(eligible.contains(actor) && eligible.contains(learner), UNAVAILABLE);
        require(authority.allows(head, actor, ASSIGNMENT_MANAGE_ATTEMPTS)
                        || (command.restoration() && authority.allows(head, actor, ATTEMPT_RESTORE_PLATFORM_FAULT)),
                head.ownerId().equals(actor) ? FORBIDDEN : UNAVAILABLE);

        require(head.publicationId() != null, INVALID_REFERENCE);
        var publication = publications.snapshot(assignment, head.publicationId(), PUBLISHED)
                .orElseThrow(() -> new AssignmentPublicationException(CORRUPT)).snapshot();
        var definition = publication.definition();
        require(definition.audience().memberIds().contains(learner), UNAVAILABLE);

        // Same head and learner guard order as formal admission. A queued request does not
        // reserve a command key or touch another learner's allowance.
        var scope = new Scope(learner, ContextKind.ASSIGNMENT, assignment, RetakeEligibility.VERSION);
        allowances.lockAssignment(scope);
        var replay = adjustments.receipt(assignment, actor, command.commandId());
        if (replay.isPresent()) return replay(command, replay.get());

        require(head.version() == command.expectedVersion(), STALE);
        var formal = definition.policy().formalExam();
        require(!head.revoked() && FormalExamPolicy.REFERENCE.equals(definition.policy().preset())
                && formal != null && formal.release() != null && definition.availability().closesAt() != null,
                INVALID_REFERENCE);
        var close = publications.formalClose(assignment, publication.id(), definition.availability().closesAt());
        var now = CommandReceipt.time(clock.instant());
        require(now.isBefore(close), INVALID_REFERENCE);

        var auditPolicy = authority.auditPolicy(head);
        require(auditPolicy != null && auditPolicy.installationId() != null && auditPolicy.version() > 0
                && auditPolicy.retainedUntil() != null && now.isBefore(auditPolicy.retainedUntil()), CORRUPT);
        var policy = new AttemptLimitPolicy(AttemptLimitMode.FIXED_COUNT, formal.attemptLimit(),
                Duration.ofSeconds(formal.cooldownSeconds()));
        var facts = allowances.readAssignment(scope, policy);
        require(assess(scope, policy, facts, now).remainingAttempts() != null, CORRUPT);

        UUID restoredPublication = null;
        if (command.restoration()) {
            var attempt = command.restoredAttemptId();
            restoredPublication = adjustments.committedStartPublication(assignment, learner, attempt)
                    .orElseThrow(() -> new AssignmentPublicationException(UNAVAILABLE));
            require(facts.adjustments().stream().noneMatch(fact -> attempt.equals(fact.restoredStartId())), CONFLICT);
        }

        var id = UUID.randomUUID();
        var updated = new ArrayList<>(facts.adjustments());
        updated.add(new Adjustment(1, id, scope, actor, id, command.restoration() ? 1 : 0, now,
                command.restoredAttemptId(), command.restoration() ? 0 : command.amount()));
        var adjusted = assess(scope, policy, new Facts(1, scope, facts.knowledge(), facts.starts(), updated), now);
        require(adjusted.remainingAttempts() != null, INVALID_INPUT);
        var result = new Result(id, adjusted.remainingAttempts());
        try {
            adjustments.record(new Saved(command, result), actor, publication.id(), restoredPublication, now);
        } catch (DuplicateKeyException failure) {
            // Same actor/key can race across different learner guards. The winner's
            // committed receipt establishes whether the payload conflicts.
            return replay(command, adjustments.receipt(assignment, actor, command.commandId())
                    .orElseThrow(() -> new AssignmentPublicationException(CORRUPT)));
        }
        adjustments.freezeTerms(assignment, publication.id());
        audit.record(new ExecutionAudit.Fact(id, new ExecutionAudit.Scope(auditPolicy.installationId(),
                head.scope().organizationId()), actor, ExecutionAudit.Purpose.GOVERNANCE,
                command.restoration() ? ExecutionAudit.Resource.ATTEMPT : ExecutionAudit.Resource.ASSIGNMENT,
                command.restoration() ? command.restoredAttemptId() : assignment,
                command.restoration() ? ExecutionAudit.Operation.RESTORE_EXAM_ATTEMPT : ExecutionAudit.Operation.GRANT_EXAM_ATTEMPTS,
                ExecutionAudit.Outcome.APPLIED, command.commandId(), auditPolicy.version(), auditPolicy.retainedUntil()));
        observeCommit(command.restoration());
        return result;
    }

    private static Assessment assess(Scope scope, AttemptLimitPolicy policy, Facts facts, Instant now) {
        return RetakeEligibility.assess(new Context(1, scope, Access.VERIFIED, Entry.OPEN,
                new Policy(1, policy.maximumAttempts(), policy.cooldown()), facts), now);
    }

    private static Result replay(Command command, Saved saved) {
        require(saved.command().equals(command), CONFLICT);
        return saved.result();
    }

    private static void validate(Command command) {
        require(command != null && command.assignmentId() != null && command.learnerId() != null
                && command.commandId() != null && command.expectedVersion() > 0 && command.confirmed()
                && command.amount() > 0 && validText(command.reason(), 256)
                && (command.restoration() ? command.amount() == 1 && validText(command.incidentReference(), 128)
                    : command.incidentReference() == null), INVALID_INPUT);
    }

    private static boolean validText(String value, int maxLength) {
        return value != null && !value.isBlank() && value.length() <= maxLength
                && value.codePoints().noneMatch(Character::isISOControl);
    }

    private void observeCommit(boolean restoration) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                try { metrics.counter("quizmaker.assignment.attempt.adjustment", "kind", restoration ? "restore" : "grant").increment(); }
                catch (RuntimeException ignored) { /* Telemetry cannot change the committed decision. */ }
            }
        });
    }
}
