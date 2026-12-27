package uk.gegc.quizmaker.features.assignment.application.impl;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRecoveryGuard;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAccommodationService;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAdministrationAuthority;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.Version;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Snapshot;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentAccommodationRepository;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentAccommodationRepository.Receipt;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentPublicationRepository;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay;
import uk.gegc.quizmaker.features.attempt.domain.model.retake.RetakeEligibility;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptAllowanceRepository;
import uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.Operation.*;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.State.GRANTED;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Status.PUBLISHED;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.*;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;
import static uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTiming.isRepresentableTime;
import static uk.gegc.quizmaker.features.user.domain.model.PermissionName.ASSIGNMENT_MANAGE_ACCOMMODATIONS;

@Service
public class AssignmentAccommodationServiceImpl implements AssignmentAccommodationService {
    private final AssignmentPublicationRepository publications;
    private final AssignmentAccommodationRepository grants;
    private final AttemptAllowanceRepository allowances;
    private final AuthenticatedUserLookup users;
    private final List<AssignmentAdministrationAuthority> authorities;
    private final ExecutionAuditService audit;
    private final AccommodationRecoveryGuard recovery;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public AssignmentAccommodationServiceImpl(AssignmentPublicationRepository publications,
            AssignmentAccommodationRepository grants, AttemptAllowanceRepository allowances,
            AuthenticatedUserLookup users, List<AssignmentAdministrationAuthority> authorities,
            ExecutionAuditService audit, Clock clock, MeterRegistry metrics, PlatformTransactionManager manager,
            AccommodationRecoveryGuard recovery) {
        this.publications = publications;
        this.grants = grants;
        this.allowances = allowances;
        this.users = users;
        this.authorities = List.copyOf(authorities);
        this.audit = audit;
        this.recovery = recovery;
        this.clock = clock;
        this.metrics = metrics;
        this.transaction = AttemptTransactions.readCommitted(manager);
    }

    @Override public Result change(Command command) {
        String action = command == null || command.operation() == null
                ? "unknown" : command.operation().name().toLowerCase(Locale.ROOT);
        try {
            validate(command);
            var fingerprint = fingerprint(command);
            AttemptTransactions.requireCompatible(transaction.getTransactionManager(), true);
            return transaction.execute(status -> {
                try {
                    var applied = apply(command, fingerprint);
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void afterCompletion(int status) {
                            count(action, status == STATUS_COMMITTED ? applied.outcome() : "unavailable");
                        }
                    });
                    return applied.result();
                } catch (AssignmentPublicationException failure) {
                    throw new AssignmentPublicationException(failure.reason());
                } catch (RuntimeException failure) {
                    throw new AssignmentPublicationException(PERSISTENCE_UNAVAILABLE);
                }
            });
        } catch (AssignmentPublicationException failure) {
            count(action, failure.reason().name().toLowerCase(Locale.ROOT));
            throw failure;
        } catch (RuntimeException failure) {
            count(action, "unavailable");
            throw new AssignmentPublicationException(PERSISTENCE_UNAVAILABLE);
        }
    }

    private Applied apply(Command command, String fingerprint) {
        UUID actor = AssignmentActors.lockActor(users);
        UUID assignment = command.assignmentId();
        var head = publications.headForStart(assignment)
                .orElseThrow(() -> new AssignmentPublicationException(UNAVAILABLE));
        require(authorities.size() == 1, UNAVAILABLE);
        var authority = authorities.get(0);
        if (!authority.allows(head, actor, ASSIGNMENT_MANAGE_ACCOMMODATIONS)) {
            boolean visibleOwner = actor.equals(head.ownerId()) && authority.lockEligibleUsers(head, Set.of(actor)).contains(actor);
            throw new AssignmentPublicationException(visibleOwner ? FORBIDDEN : UNAVAILABLE);
        }

        recovery.requireAccess(head);
        Version previous = command.grantId() == null ? null : current(assignment, command.grantId());
        UUID learner = previous == null ? command.learnerId() : previous.scope().participantId();
        var subjects = Set.copyOf(List.of(actor, learner));
        require(authority.lockEligibleUsers(head, subjects).containsAll(subjects), UNAVAILABLE);
        // Share the formal admission lock order. The start integration can re-read grants under this guard.
        allowances.lockAssignment(new RetakeEligibility.Scope(learner, RetakeEligibility.ContextKind.ASSIGNMENT,
                assignment, RetakeEligibility.VERSION));

        var receipt = grants.receipt(assignment, actor, command.commandId());
        UUID publication = previous == null ? head.publicationId() : previous.scope().assignmentVersionId();
        if (previous == null && receipt.isPresent() && learner.equals(receipt.get().version().scope().participantId())) {
            publication = receipt.get().version().scope().assignmentVersionId();
        }
        var snapshot = publication(head, publication, learner);
        var scope = new AccommodationOverlay.Scope(snapshot.scope().organizationId(), snapshot.id(),
                snapshot.definition().quizRevisionId(), learner);
        if (receipt.isPresent()) return replay(receipt.get(), fingerprint, scope);

        if (previous != null) {
            previous = current(assignment, previous.grantId());
            require(previous.scope().equals(scope), CORRUPT);
            require(previous.version() == command.expectedVersion(), STALE);
            require(previous.state() == GRANTED && previous.version() < Long.MAX_VALUE, CONFLICT);
        } else {
            require(head.version() == command.expectedVersion(), STALE);
        }

        Instant now = CommandReceipt.time(clock.instant());
        var version = new Version(previous == null ? UUID.randomUUID() : previous.grantId(),
                previous == null ? 1 : previous.version() + 1, assignment, scope, AccommodationOverlay.VERSION,
                command.operation(), command.terms() == null ? previous.terms() : command.terms());
        if (command.operation() != REVOKE) {
            require(!head.revoked() && snapshot.id().equals(head.publicationId()), INVALID_REFERENCE);
            var availability = snapshot.definition().availability();
            var close = publications.formalClose(assignment, snapshot.id(), availability.closesAt());
            require(now.isBefore(close) && version.terms().effectiveFrom().isBefore(close)
                    && now.isBefore(version.terms().expiresAt())
                    && (availability.opensAt() == null || version.terms().expiresAt().isAfter(availability.opensAt())),
                    INVALID_REFERENCE);
            require(previous == null || !previous.terms().equals(version.terms()), CONFLICT);
            require(!grants.containsEquivalentGrant(assignment, scope, version.grantId(), version.terms()), CONFLICT);
        }

        var auditPolicy = authority.auditPolicy(head);
        require(auditPolicy != null && auditPolicy.installationId() != null && auditPolicy.version() > 0
                && auditPolicy.retainedUntil() != null && now.isBefore(auditPolicy.retainedUntil()), CORRUPT);
        try {
            grants.append(version, actor, command.commandId(), fingerprint, command.reason(), now);
        } catch (DuplicateKeyException failure) {
            // The same actor/key can race across two different learner guards.
            return replay(grants.receipt(assignment, actor, command.commandId())
                    .orElseThrow(() -> new AssignmentPublicationException(CORRUPT)), fingerprint, scope);
        }
        audit.record(new ExecutionAudit.Fact(UUID.randomUUID(),
                new ExecutionAudit.Scope(auditPolicy.installationId(), scope.organizationId()), actor,
                ExecutionAudit.Purpose.GOVERNANCE, ExecutionAudit.Resource.ACCOMMODATION, version.grantId(),
                ExecutionAudit.Operation.CHANGE_ACCOMMODATION, ExecutionAudit.Outcome.APPLIED, command.commandId(),
                auditPolicy.version(), auditPolicy.retainedUntil()));
        return new Applied(result(version), "applied");
    }

    private Version current(UUID assignment, UUID grant) {
        return grants.current(assignment, grant).orElseThrow(() -> new AssignmentPublicationException(UNAVAILABLE));
    }

    private Snapshot publication(Head head, UUID publication, UUID learner) {
        require(publication != null, INVALID_REFERENCE);
        var snapshot = publications.snapshot(head.assignmentId(), publication, PUBLISHED)
                .orElseThrow(() -> new AssignmentPublicationException(CORRUPT)).snapshot();
        require(snapshot.scope().equals(head.scope()) && snapshot.definition().audience().memberIds().contains(learner),
                UNAVAILABLE);
        require(snapshot.definition().policy().formalExam() != null, INVALID_REFERENCE);
        return snapshot;
    }

    private static Applied replay(Receipt receipt, String fingerprint, AccommodationOverlay.Scope scope) {
        require(receipt.fingerprint().equals(fingerprint) && receipt.version().scope().equals(scope), CONFLICT);
        return new Applied(result(receipt.version()), "replayed");
    }

    private static Result result(Version version) {
        return new Result(version.grantId(), version.version(), version.state());
    }

    private static void validate(Command command) {
        require(command != null && command.assignmentId() != null && command.commandId() != null
                && command.operation() != null && command.reason() != null && command.expectedVersion() > 0, INVALID_INPUT);
        boolean creating = command.operation() == GRANT;
        require(creating == (command.grantId() == null) && creating == (command.learnerId() != null), INVALID_INPUT);
        var terms = command.terms();
        if (command.operation() == REVOKE) {
            require(terms == null, INVALID_INPUT);
        } else {
            require(terms != null && terms.code() != null && isRepresentableTime(terms.effectiveFrom())
                    && isRepresentableTime(terms.expiresAt()) && terms.effectiveFrom().isBefore(terms.expiresAt()), INVALID_INPUT);
        }
    }

    private static String fingerprint(Command command) {
        var input = JsonNodeFactory.instance.objectNode().put("operation", command.operation().name())
                .put("expectedVersion", command.expectedVersion()).put("reason", command.reason().name());
        if (command.grantId() != null) input.put("grantId", command.grantId().toString());
        if (command.learnerId() != null) input.put("learnerId", command.learnerId().toString());
        if (command.terms() != null) {
            input.put("code", command.terms().code().name()).put("effectiveFrom", command.terms().effectiveFrom().toString())
                    .put("expiresAt", command.terms().expiresAt().toString());
        }
        return CanonicalCommandInput.fingerprint(1, input).digest();
    }

    private void count(String action, String outcome) {
        try { metrics.counter("quizmaker.accommodation.command", "operation", action, "outcome", outcome).increment(); }
        catch (RuntimeException ignored) { /* Telemetry cannot affect command state. */ }
    }

    private record Applied(Result result, String outcome) { }
}
