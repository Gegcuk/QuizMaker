package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.assignment.application.AssignmentParticipantAuthority;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.ScopeKind;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Verification;
import uk.gegc.quizmaker.features.attempt.application.AttemptAccessService;
import uk.gegc.quizmaker.features.attempt.application.AuthenticatedSubjectResolver;
import uk.gegc.quizmaker.features.attempt.application.GuestCredentialTransport;
import uk.gegc.quizmaker.features.attempt.application.ParticipantSubjectResolver;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Grant;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.Execution;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.ParticipantResolutionException;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.SubjectResolutionException;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptAccessRepository;
import uk.gegc.quizmaker.features.quiz.application.QuizPracticeSourceService;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import static uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException.Reason.*;

@Service
public class AttemptAccessServiceImpl implements AttemptAccessService {
    private final AuthenticatedSubjectResolver subjects;
    private final AttemptAccessRepository attempts;
    private final QuizPracticeSourceService quizzes;
    private final List<AssignmentParticipantAuthority> assignmentAuthorities;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;
    private final Optional<ParticipantSubjectResolver> participants;

    public AttemptAccessServiceImpl(AuthenticatedSubjectResolver subjects, AttemptAccessRepository attempts,
                                    QuizPracticeSourceService quizzes, PlatformTransactionManager transactions,
                                    MeterRegistry metrics, List<AssignmentParticipantAuthority> assignmentAuthorities) {
        this(subjects, attempts, quizzes, transactions, metrics, assignmentAuthorities, Optional.empty());
    }

    @Autowired
    public AttemptAccessServiceImpl(AuthenticatedSubjectResolver subjects, AttemptAccessRepository attempts,
                                    QuizPracticeSourceService quizzes, PlatformTransactionManager transactions,
                                    MeterRegistry metrics, List<AssignmentParticipantAuthority> assignmentAuthorities,
                                    Optional<ParticipantSubjectResolver> participants) {
        this.subjects = subjects; this.attempts = attempts; this.quizzes = quizzes; this.metrics = metrics;
        this.assignmentAuthorities = List.copyOf(assignmentAuthorities);
        this.participants = participants;
        this.transaction = new TransactionTemplate(transactions);
    }

    @Override
    public <T> T withGuestAccess(UUID attemptId, GuestOperation operation, GuestCredentialTransport transport,
                                 Function<GuestAccess, T> work) {
        String outcome = "work_failed";
        try {
            if (attemptId == null || operation == null || transport == null || work == null) {
                throw new AttemptAccessException(DENIED);
            }
            var resolver = participants.orElseThrow(() -> new AttemptAccessException(UNAVAILABLE));
            var result = resolver.withGuestAttempt(attemptId, transport,
                    () -> attempts.guestTarget(attemptId, operation.scope())
                            .orElseThrow(() -> new AttemptAccessException(DENIED)),
                    grant -> {
                        var authorized = authorizeGuest(attemptId, operation, grant);
                        try {
                            return work.apply(authorized);
                        } catch (TransactionException | DataAccessException | DatabaseConflictException failure) {
                            throw translate(failure);
                        }
                    });
            outcome = "allowed";
            return result;
        } catch (AttemptTransactionException failure) {
            outcome = "invalid_transaction";
            throw failure;
        } catch (AttemptAccessException failure) {
            outcome = failure.reason().name().toLowerCase(Locale.ROOT);
            throw failure;
        } catch (ParticipantResolutionException | GuestAccessException | TransactionException
                 | DataAccessException | DatabaseConflictException failure) {
            var safe = translate(failure);
            outcome = safe.reason().name().toLowerCase(Locale.ROOT);
            throw safe;
        } finally {
            try {
                metrics.counter("quizmaker.attempt.guest.access", "operation",
                        operation == null ? "invalid" : operation.name().toLowerCase(Locale.ROOT),
                        "outcome", outcome).increment();
            } catch (RuntimeException ignored) { /* Best-effort telemetry contains only bounded labels. */ }
        }
    }

    private GuestAccess authorizeGuest(UUID attemptId, GuestOperation operation, Grant grant) {
        try {
            var command = operation == GuestOperation.ANSWER;
            var evidence = attempts.lockGuestEvidence(attemptId, grant, command)
                    .orElseThrow(() -> new AttemptAccessException(DENIED));
            if (command && evidence.lifecycle().state().execution() == Execution.CANCELLED) {
                throw new AttemptAccessException(DENIED);
            }
            var guest = new ParticipantSubjectResolver.Guest(grant.subject(), grant.target());
            return new GuestAccess(operation, guest, attemptId, evidence.quizId(), evidence.revisionId(),
                    evidence.formId(), evidence.policySnapshotId(), evidence.contentOwnerId(), evidence.lifecycle());
        } catch (RuntimeException failure) {
            throw translate(failure);
        }
    }

    @Override public Access requireAccess(UUID attemptId, Operation operation) {
        return requireAccess(attemptId, operation, attempts::lockEvidence);
    }

    @Override public Access requireUngradedAnswerAccess(UUID attemptId) {
        return requireAccess(attemptId, Operation.ANSWER, attempts::lockUngradedEvidence);
    }

    @Override public Access requireUngradedViewAccess(UUID attemptId) {
        return requireAccess(attemptId, Operation.VIEW, attempts::lockUngradedEvidence);
    }

    @Override public Access requireBranchAccess(UUID attemptId, Operation operation) {
        return requireAccess(attemptId, operation, attempts::lockBranchEvidence);
    }

    @Override public Access requireSectionAccess(UUID attemptId, Operation operation) {
        return requireAccess(attemptId, operation, attempts::lockSectionEvidence);
    }

    @Override public NavigationAccess requireNavigationAccess(UUID attemptId) {
        return authorizeAccess(attemptId, Operation.VIEW, attempts::lockNavigationEvidence, true);
    }

    private interface EvidenceLookup {
        java.util.Optional<AttemptAccessRepository.Evidence> read(UUID attemptId, UUID subject);
    }

    private Access requireAccess(UUID attemptId, Operation operation, EvidenceLookup lookup) {
        return authorizeAccess(attemptId, operation, lookup, false).attempt();
    }

    private NavigationAccess authorizeAccess(UUID attemptId, Operation operation, EvidenceLookup lookup, boolean navigationCommand) {
        Timer.Sample timer = null;
        try { timer = Timer.start(metrics); } catch (RuntimeException ignored) { /* best effort */ }
        String outcome = "unavailable";
        try {
            if (attemptId == null || operation == null) throw new AttemptAccessException(DENIED);
            var access = transaction.execute(status -> {
                try { return authorize(attemptId, operation, lookup, navigationCommand); }
                // A participating template can log a failure before the result-read boundary sees it.
                catch (RuntimeException failure) { throw translate(failure); }
            });
            outcome = "allowed";
            return access;
        } catch (RuntimeException failure) {
            var safe = translate(failure);
            outcome = safe.reason().name().toLowerCase(Locale.ROOT);
            throw safe;
        } finally {
            try {
                if (timer != null) timer.stop(Timer.builder("quizmaker.attempt.access")
                        .tags("operation", operation == null ? "invalid" : operation.name().toLowerCase(Locale.ROOT),
                                "outcome", outcome).register(metrics));
            } catch (RuntimeException ignored) { /* metrics cannot change access or disclose identity */ }
        }
    }

    private NavigationAccess authorize(UUID attemptId, Operation operation, EvidenceLookup lookup, boolean navigationCommand) {
        var subject = subjects.resolveCurrent(attemptId);
        var evidence = lookup.read(attemptId, subject.userId()).orElseThrow(() -> new AttemptAccessException(DENIED));
        var required = switch (operation) {
            case VIEW, RESULT -> PermissionName.ATTEMPT_READ;
            case ANSWER -> PermissionName.ATTEMPT_CREATE;
        };
        boolean canCreateAttempt;
        if (evidence.assignment() != null) {
            canCreateAttempt = authorizeAssignment(evidence, required, navigationCommand || operation == Operation.ANSWER);
        } else {
            var resource = quizzes.lockParticipantAccess(subject.userId(), evidence.quizId(), required);
            if (!resource.ownerId().equals(evidence.contentOwnerId())) throw new AttemptAccessException(DENIED);
            canCreateAttempt = resource.canCreateAttempt();
        }
        if (evidence.stratified()) attempts.verifyStratifiedForm(attemptId, evidence);
        var granted = new Access(attemptId, operation, evidence.quizId(), evidence.revisionId(), evidence.formId(),
                evidence.policySnapshotId(), evidence.lifecycle().rowVersion(), evidence.contentOwnerId(), evidence.lifecycle(),
                canCreateAttempt);
        return new NavigationAccess(granted, evidence.sectioned());
    }

    private boolean authorizeAssignment(AttemptAccessRepository.Evidence evidence, PermissionName required, boolean command) {
        if (assignmentAuthorities.size() != 1 || (command && evidence.lifecycle().state().execution() == Execution.CANCELLED)) {
            throw new AttemptAccessException(DENIED);
        }
        var binding = evidence.assignment();
        var grant = assignmentAuthorities.get(0).lockAttemptAccess(binding, evidence.revisionId(), required);
        var access = grant == null ? null : grant.access();
        var membership = binding.scope().kind() == ScopeKind.ORGANIZATION
                ? Verification.VERIFIED : Verification.NOT_APPLICABLE;
        if (access == null || access.resourceAccess() != Verification.VERIFIED || access.visibility() != Verification.VERIFIED
                || access.organizationMembership() != membership
                || (required == PermissionName.ATTEMPT_CREATE && !grant.canCreateAttempt())) {
            throw new AttemptAccessException(DENIED);
        }
        return grant.canCreateAttempt();
    }

    private static AttemptAccessException translate(RuntimeException failure) {
        if (failure instanceof AttemptAccessException access) return new AttemptAccessException(access.reason());
        if (failure instanceof ParticipantResolutionException participant) {
            return new AttemptAccessException(participant.reason() == ParticipantResolutionException.Reason.UNAVAILABLE
                    ? UNAVAILABLE : DENIED);
        }
        if (failure instanceof GuestAccessException guest) {
            return new AttemptAccessException(guest.reason() == GuestAccessException.Reason.UNAVAILABLE
                    ? UNAVAILABLE : DENIED);
        }
        if (failure instanceof SubjectResolutionException identity) {
            return new AttemptAccessException(switch (identity.reason()) {
                case UNAUTHENTICATED -> UNAUTHENTICATED;
                case UNAVAILABLE -> UNAVAILABLE;
                default -> DENIED;
            });
        }
        if (failure instanceof PublicationException resource) {
            return new AttemptAccessException(resource.reason() == PublicationException.Reason.PERSISTENCE_UNAVAILABLE
                    ? UNAVAILABLE : DENIED);
        }
        if (failure instanceof DataAccessException || failure instanceof TransactionException
                || failure instanceof DatabaseConflictException) {
            var conflict = DatabaseConflictException.from(failure);
            if (conflict.isPresent()) return new AttemptAccessException(
                    conflict.get().kind() == DatabaseConflictException.Kind.DEADLOCK ? RETRYABLE : IN_PROGRESS);
        }
        return new AttemptAccessException(UNAVAILABLE);
    }
}
