package uk.gegc.quizmaker.features.assignment.application.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.assignment.application.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAdministration.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.ScopeKind;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentAdministrationRepository;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentPublicationRepository;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit;
import uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.*;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;
import static uk.gegc.quizmaker.features.user.domain.model.PermissionName.*;

@Service
@PreAuthorize("isAuthenticated()")
public class AssignmentAdministrationServiceImpl implements AssignmentAdministrationService {
    private static final int MAX_PAGE_SIZE = 100;
    private static final Set<PermissionName> DELEGABLE = Set.of(ASSIGNMENT_CREATE, ASSIGNMENT_PUBLISH);
    private final AssignmentPublicationRepository publications;
    private final AssignmentAdministrationRepository repository;
    private final AuthenticatedUserLookup users;
    private final List<AssignmentAdministrationAuthority> authorities;
    private final List<AssignmentManagementAuthority> authoring;
    private final ExecutionAuditService audit;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public AssignmentAdministrationServiceImpl(AssignmentPublicationRepository publications,
            AssignmentAdministrationRepository repository, AuthenticatedUserLookup users,
            List<AssignmentAdministrationAuthority> authorities, List<AssignmentManagementAuthority> authoring,
            ExecutionAuditService audit, Clock clock, ObjectMapper mapper, MeterRegistry metrics,
            PlatformTransactionManager manager) {
        this.publications = publications;
        this.repository = repository;
        this.users = users;
        this.authorities = List.copyOf(authorities);
        this.authoring = List.copyOf(authoring);
        this.audit = audit;
        this.clock = clock;
        this.mapper = mapper;
        this.metrics = metrics;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override public Acknowledgement delegate(Command command, UUID recipient, PermissionName permission) {
        require(permission != null && DELEGABLE.contains(permission), INVALID_INPUT);
        return mutate(command, Operation.DELEGATE, recipient, Set.of(permission));
    }

    @Override public Acknowledgement revoke(Command command, UUID grantId) {
        return mutate(command, Operation.REVOKE, grantId, Set.of());
    }

    @Override public Acknowledgement transfer(Command command, UUID recipient, Set<PermissionName> retain) {
        require(retain != null && retain.stream().allMatch(p -> p != null && DELEGABLE.contains(p)), INVALID_INPUT);
        return mutate(command, Operation.TRANSFER, recipient, Set.copyOf(retain));
    }

    private Acknowledgement mutate(Command command, Operation operation, UUID target, Set<PermissionName> permissions) {
        require(command != null && command.assignmentId() != null && command.commandId() != null
                && command.expectedVersion() > 0 && target != null, INVALID_INPUT);
        return execute(operation.name().toLowerCase(Locale.ROOT), () -> {
            var actor = AssignmentActors.lockActor(users);
            var head = publications.head(command.assignmentId(), true).orElseThrow(AssignmentAdministrationServiceImpl::unavailable);
            var authority = authority();
            var permission = operation == Operation.TRANSFER ? ASSIGNMENT_TRANSFER : ASSIGNMENT_DELEGATE;
            require(isEligible(authority, head, actor) && authority.allows(head, actor, permission), UNAVAILABLE);
            var fingerprint = fingerprint(command, operation, target, permissions);
            var saved = repository.receipt(head.assignmentId(), actor, command.commandId());
            if (saved.isPresent()) {
                var receipt = saved.get();
                require(receipt.operation() == operation && receipt.fingerprint().equals(fingerprint), CONFLICT);
                require(receipt.acknowledgement().version() <= head.version(), CORRUPT);
                return receipt.acknowledgement();
            }
            require(head.version() == command.expectedVersion(), STALE);
            var policy = authority.auditPolicy(head);
            var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
            require(policy != null && policy.installationId() != null && policy.version() > 0
                    && policy.retainedUntil() != null && policy.retainedUntil().isAfter(now), UNAVAILABLE);
            var version = Math.addExact(head.version(), 1);
            UUID newOwner = operation == Operation.TRANSFER ? target : head.ownerId();
            UUID grant = switch (operation) {
                case DELEGATE -> delegate(authority, head, actor, target, permissions.iterator().next(), version);
                case REVOKE -> revoke(authority, head, actor, target, version);
                case TRANSFER -> {
                    retainAndCheckRecipient(authority, head, actor, target, permissions, version);
                    yield null;
                }
            };
            repository.updateOwnerAndVersion(head, newOwner, version);
            var result = new Acknowledgement(newOwner, version, grant);
            var auditId = UUID.randomUUID();
            var former = operation == Operation.TRANSFER
                    ? new FormerOwnerAccess(head.ownerId(), permissions.contains(ASSIGNMENT_CREATE), permissions.contains(ASSIGNMENT_PUBLISH))
                    : null;
            repository.record(head.assignmentId(), actor, command.commandId(), new Receipt(operation, fingerprint, result),
                    former, auditId, now);
            audit.record(new ExecutionAudit.Fact(auditId, new ExecutionAudit.Scope(policy.installationId(), head.scope().organizationId()),
                    actor, ExecutionAudit.Purpose.GOVERNANCE, ExecutionAudit.Resource.ASSIGNMENT, head.assignmentId(),
                    operation == Operation.TRANSFER ? ExecutionAudit.Operation.TRANSFER_ASSIGNMENT
                            : ExecutionAudit.Operation.CHANGE_ASSIGNMENT_ACCESS,
                    ExecutionAudit.Outcome.APPLIED, command.commandId(), policy.version(), policy.retainedUntil()));
            return result;
        });
    }

    private UUID delegate(AssignmentAdministrationAuthority authority, Head head, UUID actor, UUID target,
                          PermissionName permission, long version) {
        require(!head.ownerId().equals(target) && isEligible(authority, head, target), UNAVAILABLE);
        require(manages(authority, head, actor, permission), UNAVAILABLE);
        require(!repository.hasGrant(head.assignmentId(), target, permission, Source.DELEGATED), CONFLICT);
        return insert(head, actor, target, permission, Source.DELEGATED, version);
    }

    private UUID revoke(AssignmentAdministrationAuthority authority, Head head, UUID actor, UUID grantId, long version) {
        var grant = repository.grant(head.assignmentId(), grantId).orElseThrow(AssignmentAdministrationServiceImpl::unavailable);
        require(manages(authority, head, actor, grant.permission()), UNAVAILABLE);
        repository.revoke(head.assignmentId(), grant.id(), version);
        return grant.id();
    }

    private void retainAndCheckRecipient(AssignmentAdministrationAuthority authority, Head head, UUID actor, UUID recipient,
                                         Set<PermissionName> retained, long version) {
        require(!head.ownerId().equals(recipient) && isEligible(authority, head, recipient)
                && ownerAllows(head, recipient, ASSIGNMENT_CREATE), UNAVAILABLE);
        if (retained.isEmpty()) return;
        require(authority.allows(head, actor, ASSIGNMENT_DELEGATE) && isEligible(authority, head, head.ownerId()), UNAVAILABLE);
        for (var permission : retained) {
            require(manages(authority, head, actor, permission) && ownerAllows(head, head.ownerId(), permission), UNAVAILABLE);
            if (!repository.hasGrant(head.assignmentId(), head.ownerId(), permission, Source.RETAINED)) {
                insert(head, actor, head.ownerId(), permission, Source.RETAINED, version);
            }
        }
    }

    private UUID insert(Head head, UUID actor, UUID recipient, PermissionName permission, Source source, long version) {
        var grant = new Grant(UUID.randomUUID(), recipient, permission, source);
        repository.grant(head.assignmentId(), grant, actor, version);
        return grant.id();
    }

    @Override public AccessPage access(UUID assignmentId, Cursor cursor, int limit) {
        require(assignmentId != null && limit >= 1 && limit <= MAX_PAGE_SIZE, INVALID_INPUT);
        return execute("access", () -> {
            var actor = AssignmentActors.lockActor(users);
            var head = publications.headForStart(assignmentId).orElseThrow(AssignmentAdministrationServiceImpl::unavailable);
            var authority = authority();
            require(head.ownerId().equals(actor) && isEligible(authority, head, actor), UNAVAILABLE);
            if (cursor != null) {
                require(assignmentId.equals(cursor.assignmentId()) && cursor.source() != null
                        && (cursor.source() != PageSource.INHERITED || head.scope().kind() == ScopeKind.ORGANIZATION), INVALID_INPUT);
                require(cursor.version() == head.version(), STALE);
            }
            var ownerPermissions = DELEGABLE.stream().filter(p -> manages(authority, head, actor, p)).collect(Collectors.toSet());
            if (authority.allows(head, actor, ASSIGNMENT_DELEGATE)) ownerPermissions.add(ASSIGNMENT_DELEGATE);
            if (authority.allows(head, actor, ASSIGNMENT_TRANSFER)) ownerPermissions.add(ASSIGNMENT_TRANSFER);
            var participation = head.publicationId() == null ? null : publications.publishedParticipation(head);
            var after = cursor == null ? null : cursor.afterId();
            if (cursor == null || cursor.source() == PageSource.LOCAL) {
                var grants = repository.grants(assignmentId, after, limit + 1);
                var window = grants.stream().limit(limit).toList();
                if (!window.isEmpty()) {
                    var principals = window.stream().map(Grant::userId).collect(Collectors.toSet());
                    var eligible = authority.lockEligibleUsers(head, principals);
                    var entries = window.stream().filter(grant -> eligible.contains(grant.userId())).map(Grant::entry).toList();
                    Cursor next = null;
                    if (grants.size() > limit) next = cursor(head, PageSource.LOCAL, window.get(window.size() - 1).id());
                    else if (head.scope().kind() == ScopeKind.ORGANIZATION) next = cursor(head, PageSource.INHERITED, null);
                    return new AccessPage(actor, head.scope(), head.version(), ownerPermissions, participation, entries, next);
                }
                after = null;
            }
            if (head.scope().kind() != ScopeKind.ORGANIZATION) {
                return new AccessPage(actor, head.scope(), head.version(), ownerPermissions, participation, List.of(), null);
            }
            var inherited = List.copyOf(authority.inheritedGrants(head, after, limit + 1));
            verifyInherited(inherited, after, limit + 1);
            var next = inherited.size() > limit ? cursor(head, PageSource.INHERITED, inherited.get(limit - 1).id()) : null;
            return new AccessPage(actor, head.scope(), head.version(), ownerPermissions, participation,
                    inherited.stream().limit(limit).toList(), next);
        });
    }

    private static void verifyInherited(List<AccessEntry> entries, UUID after, int max) {
        require(entries.size() <= max, CORRUPT);
        for (var entry : entries) {
            require(entry.source() == Source.INHERITED_ORGANIZATION && entry.id() != null && entry.principalId() != null
                    && entry.kind() != null && !entry.permissions().isEmpty()
                    && (after == null || after.toString().compareTo(entry.id().toString()) < 0), CORRUPT);
            after = entry.id();
        }
    }

    @Override public boolean allowsManaging(Head head, UUID actor, PermissionName permission) {
        if (authorities.size() != 1 || !DELEGABLE.contains(permission)) return false;
        var authority = authority();
        return isEligible(authority, head, actor) && independentlyManages(authority, head, actor, permission);
    }

    private boolean manages(AssignmentAdministrationAuthority authority, Head head, UUID actor, PermissionName permission) {
        return head.ownerId().equals(actor) && ownerAllows(head, actor, permission)
                || independentlyManages(authority, head, actor, permission);
    }

    private boolean independentlyManages(AssignmentAdministrationAuthority authority, Head head, UUID actor,
                                         PermissionName permission) {
        return authority.allows(head, actor, permission)
                || repository.hasGrant(head.assignmentId(), actor, permission, Source.DELEGATED)
                || repository.hasGrant(head.assignmentId(), actor, permission, Source.RETAINED);
    }

    private boolean ownerAllows(Head head, UUID actor, PermissionName permission) {
        var action = permission == ASSIGNMENT_CREATE ? AssignmentManagementAuthority.Action.SAVE_DRAFT
                : AssignmentManagementAuthority.Action.PUBLISH;
        return authoring.size() == 1 && authoring.get(0).allows(
                new AssignmentManagementAuthority.Context(actor, action, head.assignmentId(), head.scope()));
    }

    private static boolean isEligible(AssignmentAdministrationAuthority authority, Head head, UUID actor) {
        return authority.lockEligibleUsers(head, Set.of(actor)).contains(actor);
    }

    private AssignmentAdministrationAuthority authority() {
        require(authorities.size() == 1, UNAVAILABLE);
        return authorities.get(0);
    }

    private String fingerprint(Command command, Operation operation, UUID target, Set<PermissionName> permissions) {
        var input = mapper.createObjectNode().put("version", 1).put("operation", operation.name())
                .put("target", target.toString()).put("expectedVersion", command.expectedVersion());
        var retained = input.putArray("permissions");
        permissions.stream().map(Enum::name).sorted().forEach(retained::add);
        return CanonicalCommandInput.fingerprint(1, input).digest();
    }

    private <T> T execute(String operation, Supplier<T> work) {
        require(!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                && Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),
                        TransactionDefinition.ISOLATION_READ_COMMITTED), UNSUPPORTED_TRANSACTION);
        try {
            return transaction.execute(status -> {
                long started = System.nanoTime();
                try {
                    T result = work.get();
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void afterCompletion(int completion) {
                            var outcome = switch (completion) {
                                case STATUS_COMMITTED -> "success";
                                case STATUS_ROLLED_BACK -> "rolled_back";
                                default -> "unknown";
                            };
                            observe(operation, outcome, started);
                        }
                    });
                    return result;
                } catch (AssignmentPublicationException failure) {
                    observe(operation, failure.reason().name().toLowerCase(Locale.ROOT), started);
                    throw failure;
                } catch (RuntimeException failure) {
                    observe(operation, "persistence_unavailable", started);
                    throw new AssignmentPublicationException(PERSISTENCE_UNAVAILABLE);
                }
            });
        } catch (AssignmentPublicationException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new AssignmentPublicationException(PERSISTENCE_UNAVAILABLE);
        }
    }

    private void observe(String operation, String outcome, long started) {
        try {
            metrics.timer("quizmaker.assignment.administration", "operation", operation, "outcome", outcome)
                    .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        } catch (RuntimeException ignored) {
            // Telemetry cannot change the outcome or expose diagnostics.
        }
    }

    private static Cursor cursor(Head head, PageSource source, UUID after) {
        return new Cursor(head.assignmentId(), head.version(), source, after);
    }

    private static AssignmentPublicationException unavailable() { return new AssignmentPublicationException(UNAVAILABLE); }
}
