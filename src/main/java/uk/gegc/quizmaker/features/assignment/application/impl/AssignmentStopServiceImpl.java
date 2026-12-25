package uk.gegc.quizmaker.features.assignment.application.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAdministrationAuthority;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAdministrationAuthority.AuditPolicy;
import uk.gegc.quizmaker.features.assignment.application.AssignmentStopService;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentStop.*;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentPublicationRepository;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentStopRepository;
import uk.gegc.quizmaker.features.attempt.application.AttemptLifecycleService;
import uk.gegc.quizmaker.features.attempt.application.ExecutionTraceService;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;
import uk.gegc.quizmaker.features.attempt.domain.model.trace.ExecutionTrace;
import uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.*;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;
import static uk.gegc.quizmaker.features.user.domain.model.PermissionName.ASSIGNMENT_REVOKE;
import static uk.gegc.quizmaker.features.user.domain.model.PermissionName.ATTEMPT_EMERGENCY_CANCEL;

@Service
public class AssignmentStopServiceImpl implements AssignmentStopService {
    // Bounds work per request. Each completed item survives an interrupted request.
    private static final int ITEMS_PER_REQUEST = 16;
    private final AssignmentPublicationRepository publications;
    private final AssignmentStopRepository stops;
    private final AuthenticatedUserLookup users;
    private final List<AssignmentAdministrationAuthority> authorities;
    private final AttemptLifecycleService lifecycle;
    private final ExecutionTraceService trace;
    private final ExecutionAuditService audit;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;
    private final org.springframework.beans.factory.ObjectProvider<uk.gegc.quizmaker.features.result.application.ResultSelectionService> selection;

    public AssignmentStopServiceImpl(AssignmentPublicationRepository publications, AssignmentStopRepository stops,
            AuthenticatedUserLookup users, List<AssignmentAdministrationAuthority> authorities,
            AttemptLifecycleService lifecycle, ExecutionTraceService trace, ExecutionAuditService audit,
            ObjectMapper mapper, Clock clock, MeterRegistry metrics, PlatformTransactionManager transactions,
            org.springframework.beans.factory.ObjectProvider<uk.gegc.quizmaker.features.result.application.ResultSelectionService> selection) {
        this.publications = publications;
        this.stops = stops;
        this.users = users;
        this.authorities = List.copyOf(authorities);
        this.lifecycle = lifecycle;
        this.trace = trace;
        this.audit = audit;
        this.mapper = mapper;
        this.clock = clock;
        this.metrics = metrics;
        this.transaction = AttemptTransactions.readCommitted(transactions);
        this.selection = selection;
    }

    @Override public Outcome execute(Command command) {
        require(command != null, INVALID_INPUT);
        boolean bulk = command.operation() == Operation.CANCEL_ALL;
        require(!bulk || !TransactionSynchronizationManager.isActualTransactionActive(), UNSUPPORTED_TRANSACTION);
        try {
            AttemptTransactions.requireCompatible(transaction.getTransactionManager(), true);
        } catch (AttemptTransactionException failure) {
            throw new AssignmentPublicationException(UNSUPPORTED_TRANSACTION);
        }
        String fingerprint = fingerprint(command);
        Outcome result = inTransaction(command, () -> begin(command, fingerprint));
        for (int item = 0; bulk && !result.complete() && item < ITEMS_PER_REQUEST; item++) {
            result = inTransaction(command, () -> advance(command, fingerprint));
        }
        return result;
    }

    private Outcome begin(Command command, String fingerprint) {
        var access = authorize(command, command.operation() != Operation.CANCEL_ONE);
        Head head = access.head();
        require(head.publicationId() != null, INVALID_REFERENCE);

        var previous = stops.lock(command, access.actor());
        if (previous.isPresent()) return replay(previous.get(), fingerprint, head);

        require(head.version() == command.expectedVersion(), STALE);
        require(command.operation() != Operation.REVOKE || !head.revoked(), CONFLICT);
        var pending = command.operation() == Operation.CANCEL_ALL ? stops.lockBulk(head.assignmentId()).orElse(null) : null;
        if (pending != null) {
            require(head.revoked(), CORRUPT);
            require(!pending.outcome().complete(), CONFLICT);
        }
        long version = command.operation() == Operation.CANCEL_ONE ? head.version() : Math.addExact(head.version(), 1);
        UUID id = UUID.randomUUID();
        Instant now = now();
        var reserved = stops.reserve(new Reservation(id, access.actor(), command,
                pending == null ? head.publicationId() : pending.publicationId(), fingerprint, version, now,
                pending == null ? null : pending.id()));
        if (!id.equals(reserved.id())) return replay(reserved, fingerprint, head);

        var policy = auditPolicy(access, now);
        if (pending != null) {
            stops.revoke(head.assignmentId(), head.version(), now);
            audit(id, pending.id(), access, policy, ExecutionAudit.Resource.ASSIGNMENT, head.assignmentId(),
                    ExecutionAudit.Operation.RESUME_ASSIGNMENT_CANCELLATION);
            return acknowledgement(reserved, pending.outcome());
        }
        Outcome outcome;
        switch (command.operation()) {
            case REVOKE, CANCEL_ALL -> {
                stops.revoke(head.assignmentId(), head.version(), now);
                boolean revokeOnly = command.operation() == Operation.REVOKE;
                audit(id, id, access, policy, ExecutionAudit.Resource.ASSIGNMENT, head.assignmentId(),
                        revokeOnly ? ExecutionAudit.Operation.REVOKE_ASSIGNMENT : ExecutionAudit.Operation.CANCEL_ASSIGNMENT);
                outcome = new Outcome(version, revokeOnly, 0, 0);
            }
            case CANCEL_ONE -> {
                var attempt = stops.attempt(head.assignmentId(), command.attemptId())
                        .orElseThrow(() -> new AssignmentPublicationException(UNAVAILABLE));
                require(cancel(access, policy, id, id, attempt, false), CONFLICT);
                outcome = new Outcome(version, true, 1, 0);
            }
            default -> throw new AssignmentPublicationException(CORRUPT);
        }
        if (outcome.complete()) stops.saveProgress(id, null, outcome);
        return outcome;
    }

    private Outcome advance(Command command, String fingerprint) {
        var access = authorize(command, false);
        var head = access.head();
        var receipt = stops.lock(command, access.actor()).orElseThrow(() -> new AssignmentPublicationException(CORRUPT));
        verifyReplay(receipt, fingerprint, head);
        var root = lockProgress(receipt, head);
        var current = root.outcome();
        require(head.revoked(), CORRUPT);
        if (current.complete()) return acknowledgement(receipt, current);

        // Closing the assignment serialized with all previous starts. No new ID can appear behind this cursor.
        var attempt = stops.nextAttempt(head.assignmentId(), root.lastAttemptId());
        if (attempt.isEmpty()) {
            var completed = new Outcome(current.version(), true, current.cancelledCount(), current.skippedCount());
            stops.saveProgress(root.id(), root.lastAttemptId(), completed);
            return acknowledgement(receipt, completed);
        }
        var selected = attempt.get();
        boolean cancelled = cancel(access, auditPolicy(access, now()), root.id(), receipt.id(), selected, true);
        var result = new Outcome(current.version(), false,
                current.cancelledCount() + (cancelled ? 1 : 0), current.skippedCount() + (cancelled ? 0 : 1));
        stops.saveProgress(root.id(), selected.attemptId(), result);
        return acknowledgement(receipt, result);
    }

    private boolean cancel(Access access, AuditPolicy policy, UUID stopId, UUID executionId, BoundAttempt attempt, boolean bulk) {
        var current = lifecycle.lock(attempt.attemptId());
        var decision = AttemptLifecycle.cancel(current.state());
        if (!(decision instanceof AttemptLifecycle.Advance allowed)) {
            require(current.state().terminal(), CORRUPT);
            if (bulk) stops.recordAttempt(stopId, access.head().assignmentId(), attempt, current.rowVersion(), null);
            return false;
        }
        var scope = stops.traceScope(attempt.attemptId()).orElseThrow(() -> new AssignmentPublicationException(CORRUPT));
        var next = lifecycle.save(attempt.attemptId(), current.rowVersion(), allowed.state());
        UUID auditId = UUID.randomUUID();
        trace.append(scope, new ExecutionTrace.Event(ExecutionTrace.VERSION, auditId, ExecutionTrace.Type.ATTEMPT_CANCELLED,
                ExecutionTrace.Actor.OPERATOR, new ExecutionTrace.Data(executionId, null, current.state(), next.state(),
                ExecutionTrace.ReasonCode.CANCELLED)));
        stops.recordAttempt(stopId, access.head().assignmentId(), attempt, next.rowVersion(), auditId);
        audit(auditId, executionId, access, policy, ExecutionAudit.Resource.ATTEMPT, attempt.attemptId(),
                ExecutionAudit.Operation.CANCEL_ATTEMPT);
        var support = selection.getIfUnique();
        if (support != null) support.cancelBoundRiskIfPresent(attempt.attemptId(), auditId);
        return true;
    }

    private Access authorize(Command command, boolean exclusive) {
        UUID actor = AssignmentActors.lockActor(users);
        var head = (exclusive ? publications.head(command.assignmentId(), true) : publications.headForStart(command.assignmentId()))
                .orElseThrow(() -> new AssignmentPublicationException(UNAVAILABLE));
        require(authorities.size() == 1, UNAVAILABLE);
        var authority = authorities.get(0);
        require(authority.lockEligibleUsers(head, Set.of(actor)).contains(actor), UNAVAILABLE);
        boolean needsRevoke = command.operation() != Operation.CANCEL_ONE;
        boolean needsCancel = command.operation() != Operation.REVOKE;
        require((!needsRevoke || authority.allows(head, actor, ASSIGNMENT_REVOKE))
                && (!needsCancel || authority.allows(head, actor, ATTEMPT_EMERGENCY_CANCEL)),
                head.ownerId().equals(actor) ? FORBIDDEN : UNAVAILABLE);
        return new Access(actor, head, authority);
    }

    private Outcome replay(Receipt receipt, String fingerprint, Head head) {
        verifyReplay(receipt, fingerprint, head);
        return acknowledgement(receipt, lockProgress(receipt, head).outcome());
    }

    private static void verifyReplay(Receipt receipt, String fingerprint, Head head) {
        require(receipt.fingerprint().equals(fingerprint), CONFLICT);
        require(receipt.outcome().version() <= head.version(), CORRUPT);
    }

    private Receipt lockProgress(Receipt receipt, Head head) {
        if (receipt.resumesId() == null) return receipt;
        var root = stops.lockBulk(head.assignmentId()).orElseThrow(() -> new AssignmentPublicationException(CORRUPT));
        require(receipt.resumesId().equals(root.id()) && receipt.publicationId().equals(root.publicationId())
                && root.outcome().version() < receipt.outcome().version(), CORRUPT);
        return root;
    }

    private static Outcome acknowledgement(Receipt receipt, Outcome progress) {
        return new Outcome(receipt.outcome().version(), progress.complete(), progress.cancelledCount(), progress.skippedCount());
    }

    private static AuditPolicy auditPolicy(Access access, Instant now) {
        var policy = access.authority().auditPolicy(access.head());
        require(policy != null && policy.installationId() != null && policy.version() > 0
                && policy.retainedUntil() != null && policy.retainedUntil().isAfter(now), UNAVAILABLE);
        return policy;
    }

    private void audit(UUID id, UUID command, Access access, AuditPolicy policy, ExecutionAudit.Resource resource,
                       UUID resourceId, ExecutionAudit.Operation operation) {
        audit.record(new ExecutionAudit.Fact(id, new ExecutionAudit.Scope(policy.installationId(), access.head().scope().organizationId()),
                access.actor(), ExecutionAudit.Purpose.GOVERNANCE, resource, resourceId, operation, ExecutionAudit.Outcome.APPLIED,
                command, policy.version(), policy.retainedUntil()));
    }

    private String fingerprint(Command command) {
        var input = mapper.createObjectNode().put("operation", command.operation().name())
                .put("expectedVersion", command.expectedVersion()).put("confirmed", command.confirmed());
        if (command.attemptId() != null) input.put("attempt", command.attemptId().toString());
        if (command.reason() != null) input.put("reason", command.reason().name());
        return CanonicalCommandInput.fingerprint(1, input).digest();
    }

    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }

    private Outcome inTransaction(Command command, Supplier<Outcome> work) {
        try {
            return transaction.execute(status -> {
                try {
                    var result = work.get();
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void afterCompletion(int completion) {
                            observe(command, switch (completion) {
                                case STATUS_COMMITTED -> result.complete() ? "complete" : "progress";
                                case STATUS_ROLLED_BACK -> "rolled_back";
                                default -> "unknown";
                            });
                        }
                    });
                    return result;
                } catch (AssignmentPublicationException failure) {
                    observe(command, failure.reason().name().toLowerCase(Locale.ROOT));
                    throw new AssignmentPublicationException(failure.reason());
                } catch (RuntimeException failure) {
                    // Sanitize before the transaction template can log the failure.
                    observe(command, "persistence_unavailable");
                    throw new AssignmentPublicationException(PERSISTENCE_UNAVAILABLE);
                }
            });
        } catch (AssignmentPublicationException failure) {
            throw new AssignmentPublicationException(failure.reason());
        } catch (RuntimeException failure) {
            observe(command, "unknown");
            throw new AssignmentPublicationException(PERSISTENCE_UNAVAILABLE);
        }
    }

    private void observe(Command command, String outcome) {
        try {
            metrics.counter("quizmaker.assignment.stop", "operation", command.operation().name().toLowerCase(Locale.ROOT),
                    "outcome", outcome).increment();
        } catch (RuntimeException ignored) { /* Telemetry cannot change command authority. */ }
    }

    private record Access(UUID actor, Head head, AssignmentAdministrationAuthority authority) { }
}
