package uk.gegc.quizmaker.features.assignment.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAdministrationAuthority;
import uk.gegc.quizmaker.features.assignment.application.AssignmentDeadlineService;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentDeadlineRepository;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentDeadlineRepository.Saved;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentPublicationRepository;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTiming;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Status.PUBLISHED;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.*;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;
import static uk.gegc.quizmaker.features.user.domain.model.PermissionName.ASSIGNMENT_EXTEND_DEADLINE;
import static uk.gegc.quizmaker.features.user.domain.model.PermissionName.ATTEMPT_EXTEND_TIME;

@Service
public class AssignmentDeadlineServiceImpl implements AssignmentDeadlineService {
    private final AssignmentPublicationRepository publications;
    private final AssignmentDeadlineRepository deadlines;
    private final AuthenticatedUserLookup users;
    private final List<AssignmentAdministrationAuthority> authorities;
    private final ExecutionAuditService audit;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public AssignmentDeadlineServiceImpl(AssignmentPublicationRepository publications, AssignmentDeadlineRepository deadlines,
            AuthenticatedUserLookup users, List<AssignmentAdministrationAuthority> authorities, ExecutionAuditService audit,
            Clock clock, MeterRegistry metrics, PlatformTransactionManager manager) {
        this.publications = publications;
        this.deadlines = deadlines;
        this.users = users;
        this.authorities = List.copyOf(authorities);
        this.audit = audit;
        this.clock = clock;
        this.metrics = metrics;
        this.transaction = AttemptTransactions.readCommitted(manager);
    }

    @Override public Result extend(Command command) {
        require(command != null && command.assignmentId() != null && command.commandId() != null
                && command.expectedVersion() > 0 && AttemptTiming.isRepresentableTime(command.newLimit())
                && command.reason() != null && !command.reason().isBlank() && command.reason().length() <= 256
                && (command.attemptId() == null || !command.includeActiveAttempts()), INVALID_INPUT);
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
        boolean exam = command.attemptId() == null;
        UUID actor = AssignmentActors.lockActor(users);
        var head = publications.head(command.assignmentId(), true)
                .orElseThrow(() -> new AssignmentPublicationException(UNAVAILABLE));
        require(authorities.size() == 1, UNAVAILABLE);
        var authority = authorities.get(0);
        require(authority.lockEligibleUsers(head, Set.of(actor)).contains(actor), UNAVAILABLE);
        require(authority.allows(head, actor, exam ? ASSIGNMENT_EXTEND_DEADLINE : ATTEMPT_EXTEND_TIME),
                head.ownerId().equals(actor) ? FORBIDDEN : UNAVAILABLE);
        var replay = deadlines.receipt(head.assignmentId(), actor, command.commandId());
        if (replay.isPresent()) {
            require(replay.get().command().equals(command), CONFLICT);
            return replay.get().result();
        }
        require(head.version() == command.expectedVersion(), STALE);
        require(head.publicationId() != null && !head.revoked(), INVALID_REFERENCE);
        deadlines.lockForUpdate(head.assignmentId());
        var snapshot = publications.snapshot(head.assignmentId(), head.publicationId(), PUBLISHED)
                .orElseThrow(() -> new AssignmentPublicationException(CORRUPT)).snapshot();
        var definition = snapshot.definition();
        var formal = definition.policy().formalExam();
        require(formal != null && formal.release() != null && definition.availability().closesAt() != null, INVALID_REFERENCE);
        var currentClose = publications.formalClose(head.assignmentId(), snapshot.id(), definition.availability().closesAt());
        var target = exam ? null : deadlines.attemptLimits(head.assignmentId(), snapshot.id(), command.attemptId())
                .orElseThrow(() -> new AssignmentPublicationException(UNAVAILABLE));
        var auditPolicy = authority.auditPolicy(head);
        var now = CommandReceipt.time(clock.instant());
        require(now.isBefore(currentClose), INVALID_REFERENCE);
        require(exam || target.active() && now.isBefore(target.effective()), INVALID_REFERENCE);
        var previous = exam ? currentClose : target.personal();
        require(command.newLimit().isAfter(previous), INVALID_INPUT);
        require(auditPolicy != null && auditPolicy.installationId() != null && auditPolicy.version() > 0
                && auditPolicy.retainedUntil() != null && now.isBefore(auditPolicy.retainedUntil()), PERSISTENCE_UNAVAILABLE);
        var close = exam ? command.newLimit() : currentClose;
        var release = formal.release().rule().schedule();
        var floor = deadlines.releaseFloor(head.assignmentId(), close);
        var earliestRelease = release == null ? floor : later(floor, release.instant());
        var attemptDeadline = exam ? null : earlier(command.newLimit(), target.assignment());
        var outcomes = command.includeActiveAttempts()
                ? deadlines.assessActiveAttempts(head.assignmentId(), snapshot.id(), now, close) : null;
        var result = new Result(Math.addExact(head.version(), 1), close, earliestRelease, attemptDeadline, outcomes);
        var saved = new Saved(UUID.randomUUID(), actor, command, result);
        deadlines.record(saved, snapshot.id(), now, previous);
        if (outcomes != null) deadlines.applyActiveAttemptOutcomes(saved, snapshot.id(), now);
        if (!exam) deadlines.adjustAttempt(saved, target, command.newLimit(), target.assignment());
        publications.point(head, new Head(head.assignmentId(), head.ownerId(), head.scope(), result.version(),
                head.draftId(), head.publicationId(), head.publishedDraftId(), head.revoked()));
        audit.record(new ExecutionAudit.Fact(saved.id(), new ExecutionAudit.Scope(auditPolicy.installationId(),
                head.scope().organizationId()), actor, ExecutionAudit.Purpose.GOVERNANCE,
                exam ? ExecutionAudit.Resource.ASSIGNMENT : ExecutionAudit.Resource.ATTEMPT,
                exam ? head.assignmentId() : command.attemptId(),
                exam ? ExecutionAudit.Operation.EXTEND_ASSIGNMENT_DEADLINE : ExecutionAudit.Operation.EXTEND_ATTEMPT_TIME,
                ExecutionAudit.Outcome.APPLIED, command.commandId(), auditPolicy.version(), auditPolicy.retainedUntil()));
        observeCommit(exam);
        return result;
    }

    private void observeCommit(boolean exam) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                try { metrics.counter("quizmaker.assignment.deadline.extension", "scope", exam ? "exam" : "attempt").increment(); }
                catch (RuntimeException ignored) { /* Telemetry cannot change the committed decision. */ }
            }
        });
    }

    private static Instant later(Instant a, Instant b) { return a.isAfter(b) ? a : b; }
    private static Instant earlier(Instant a, Instant b) { return a.isBefore(b) ? a : b; }
}
