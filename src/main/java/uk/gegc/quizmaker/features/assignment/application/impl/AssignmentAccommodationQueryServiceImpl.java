package uk.gegc.quizmaker.features.assignment.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRecoveryGuard;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAccommodationQueryService;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAdministrationAuthority;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.Version;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Status;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentAccommodationRepository;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentPublicationRepository;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.*;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditException;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.*;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;
import static uk.gegc.quizmaker.features.user.domain.model.PermissionName.ASSIGNMENT_MANAGE_ACCOMMODATIONS;

@Service
public class AssignmentAccommodationQueryServiceImpl implements AssignmentAccommodationQueryService {
    private final AssignmentPublicationRepository publications;
    private final AssignmentAccommodationRepository grants;
    private final AuthenticatedUserLookup users;
    private final List<AssignmentAdministrationAuthority> authorities;
    private final ExecutionAuditService audit;
    private final AccommodationGrantCursor cursors;
    private final AccommodationRecoveryGuard recovery;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public AssignmentAccommodationQueryServiceImpl(AssignmentPublicationRepository publications,
            AssignmentAccommodationRepository grants, AuthenticatedUserLookup users,
            List<AssignmentAdministrationAuthority> authorities, ExecutionAuditService audit,
            AuthRateLimitProperties keys, Clock clock, MeterRegistry metrics, PlatformTransactionManager manager,
            AccommodationRecoveryGuard recovery) {
        this.publications = publications;
        this.grants = grants;
        this.users = users;
        this.authorities = List.copyOf(authorities);
        this.audit = audit;
        this.cursors = new AccommodationGrantCursor(keys);
        this.recovery = recovery;
        this.clock = clock;
        this.metrics = metrics;
        this.transaction = AttemptTransactions.readCommitted(manager);
    }

    @Override public Grant get(UUID assignmentId, UUID grantId) {
        require(grantId != null, INVALID_INPUT);
        return read(new Query(assignmentId, grantId, null, 1, null)).items().get(0);
    }

    @Override public Page list(UUID assignmentId, UUID learnerId, int limit, String cursor) {
        require(limit > 0 && limit <= MAX_LIMIT, INVALID_INPUT);
        return read(new Query(assignmentId, null, learnerId, limit, cursor));
    }

    private Page read(Query query) {
        require(query.assignment() != null, INVALID_INPUT);
        var sample = Timer.start();
        String outcome = "unavailable";
        try {
            var result = transaction.execute(status -> {
                try {
                    // Participating failures must also mark an incompatible caller rollback-only.
                    AttemptTransactions.requireCompatible(transaction.getTransactionManager(), true);
                    return resolve(query);
                } catch (ExecutionAuditException failure) {
                    throw new ExecutionAuditException(failure.reason());
                } catch (AssignmentPublicationException failure) {
                    throw new AssignmentPublicationException(failure.reason());
                } catch (RuntimeException failure) {
                    throw new AssignmentPublicationException(PERSISTENCE_UNAVAILABLE);
                }
            });
            // A scoped denial is a committed audit outcome. Throwing inside the callback would erase it.
            if (result.failure() != null) throw new AssignmentPublicationException(result.failure());
            outcome = "accessed";
            return result.page();
        } catch (AssignmentPublicationException failure) {
            if (failure.reason() == UNAVAILABLE || failure.reason() == UNAUTHENTICATED) outcome = "denied";
            if (failure.reason() == INVALID_INPUT) outcome = "invalid";
            throw failure;
        } catch (ExecutionAuditException failure) {
            outcome = "audit_failure";
            throw new AssignmentPublicationException(PERSISTENCE_UNAVAILABLE);
        } catch (RuntimeException failure) {
            throw new AssignmentPublicationException(PERSISTENCE_UNAVAILABLE);
        } finally {
            try {
                sample.stop(Timer.builder("quizmaker.accommodation.read")
                        .tags("operation", query.single() ? "get" : "list", "outcome", outcome).register(metrics));
            } catch (RuntimeException ignored) { /* Metrics cannot affect disclosure. */ }
        }
    }

    private Result resolve(Query query) {
        UUID actor = AssignmentActors.lockActor(users);
        var head = publications.headForStart(query.assignment())
                .orElseThrow(() -> new AssignmentPublicationException(UNAVAILABLE));
        require(authorities.size() == 1, UNAVAILABLE);
        var authority = authorities.get(0);
        var policy = authority.auditPolicy(head);
        if (policy == null || policy.installationId() == null || policy.version() < 1
                || policy.retainedUntil() == null || !clock.instant().isBefore(policy.retainedUntil())) {
            throw new ExecutionAuditException(ExecutionAuditException.Reason.UNAVAILABLE);
        }
        var context = new Access(actor, head, policy, query.single()
                ? Operation.READ_ACCOMMODATION : Operation.LIST_ACCOMMODATIONS);
        if (!authority.allows(head, actor, ASSIGNMENT_MANAGE_ACCOMMODATIONS)
                || !authority.lockEligibleUsers(head, Set.of(actor)).contains(actor)
                || head.publicationId() == null) return deny(context, UNAVAILABLE);

        recovery.requireAccess(head);
        var snapshot = publications.snapshot(head.assignmentId(), head.publicationId(), Status.PUBLISHED)
                .orElseThrow(() -> new AssignmentPublicationException(CORRUPT)).snapshot();
        require(snapshot.scope().equals(head.scope()), CORRUPT);
        var definition = snapshot.definition();
        var roster = new HashSet<>(definition.audience().memberIds());
        if (definition.policy().formalExam() == null || (query.learner() != null && !roster.contains(query.learner())))
            return deny(context, UNAVAILABLE);

        UUID after;
        try {
            after = cursors.decode(head, actor, query.learner(), query.cursor());
        } catch (AssignmentPublicationException invalid) {
            return deny(context, INVALID_INPUT);
        }
        var versions = grants.forManagement(head.assignmentId(), snapshot.id(), query.learner(), query.grant(),
                after, query.single() ? 1 : query.limit() + 1);
        if (query.single() && versions.isEmpty()) return deny(context, UNAVAILABLE);

        var learners = new HashSet<UUID>();
        if (query.learner() != null) learners.add(query.learner());
        for (var version : versions) {
            var scope = version.scope();
            require(head.assignmentId().equals(version.assignmentId()) && snapshot.id().equals(scope.assignmentVersionId())
                    && Objects.equals(head.scope().organizationId(), scope.organizationId())
                    && definition.quizRevisionId().equals(scope.quizRevisionId())
                    && roster.contains(scope.participantId()), CORRUPT);
            learners.add(scope.participantId());
        }
        // Check the lookahead too: a next cursor must not disclose an inaccessible row.
        if (!learners.isEmpty() && !authority.lockEligibleUsers(head, learners).containsAll(learners))
            return deny(context, UNAVAILABLE);

        var items = versions.stream().limit(query.limit()).map(AssignmentAccommodationQueryServiceImpl::project).toList();
        String next = versions.size() > query.limit()
                ? cursors.encode(head, actor, query.learner(), items.get(items.size() - 1).grantId()) : null;
        var page = new Page(items, next);
        var fact = context.fact(Outcome.ACCESSED, query.single() ? items.get(0).grantId() : null);
        return new Result(audit.read(context.operation(), () -> new ExecutionAuditService.AuditedRead<>(page, fact)), null);
    }

    private Result deny(Access context, Reason failure) {
        audit.record(context.fact(Outcome.DENIED, null));
        return new Result(null, failure);
    }

    private static Grant project(Version version) {
        var terms = version.terms();
        return new Grant(version.grantId(), version.version(), version.scope().participantId(), version.state(),
                terms.code(), terms.effectiveFrom(), terms.expiresAt());
    }

    private record Query(UUID assignment, UUID grant, UUID learner, int limit, String cursor) {
        boolean single() { return grant != null; }
        @Override public String toString() { return "GrantQuery[redacted]"; }
    }

    private record Access(UUID actor, Head head, AssignmentAdministrationAuthority.AuditPolicy policy, Operation operation) {
        Fact fact(Outcome outcome, UUID grantId) {
            var event = UUID.randomUUID();
            return new Fact(event, new Scope(policy.installationId(), head.scope().organizationId()), actor,
                    Purpose.GOVERNANCE, grantId == null ? Resource.ASSIGNMENT : Resource.ACCOMMODATION,
                    grantId == null ? head.assignmentId() : grantId, operation, outcome, event,
                    policy.version(), policy.retainedUntil());
        }
        @Override public String toString() { return "GrantAccess[redacted]"; }
    }

    private record Result(Page page, Reason failure) { }
}
