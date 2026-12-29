package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.AttemptSubjectService;
import uk.gegc.quizmaker.features.attempt.application.AuthenticatedSubjectResolver;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityService;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityService.AuthorizedWork;
import uk.gegc.quizmaker.features.attempt.application.GuestCredentialTransport;
import uk.gegc.quizmaker.features.attempt.application.GuestCredentialTransport.Presentation;
import uk.gegc.quizmaker.features.attempt.application.ParticipantSubjectResolver;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Grant;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Resource;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Scope;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Target;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubjectException;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubjectLookup.GuestBound;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.ParticipantResolutionException;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.ParticipantResolutionException.Reason;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.SubjectResolutionException;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;

import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;

import static uk.gegc.quizmaker.features.attempt.domain.model.subject.ParticipantResolutionException.Reason.DENIED;
import static uk.gegc.quizmaker.features.attempt.domain.model.subject.ParticipantResolutionException.Reason.UNAVAILABLE;

@Service
public class ParticipantSubjectResolverImpl implements ParticipantSubjectResolver {
    private final GuestCapabilityService capabilities;
    private final AttemptSubjectService subjects;
    private final AuthenticatedSubjectResolver authenticated;
    private final TransactionTemplate authenticatedRead;
    private final TransactionTemplate guestRead;
    private final MeterRegistry metrics;

    public ParticipantSubjectResolverImpl(GuestCapabilityService capabilities, AttemptSubjectService subjects,
                                          AuthenticatedSubjectResolver authenticated,
                                          PlatformTransactionManager manager, MeterRegistry metrics) {
        this.capabilities = capabilities;
        this.subjects = subjects;
        this.authenticated = authenticated;
        this.authenticatedRead = AttemptTransactions.readCommitted(manager);
        this.authenticatedRead.setReadOnly(true);
        this.guestRead = AttemptTransactions.readCommitted(manager);
        this.metrics = metrics;
    }

    @Override
    public Guest resolveGuestStart(Resource resource, GuestCredentialTransport transport) {
        return resolve(() -> {
            require(resource != null);
            var presentation = presentation(transport);
            require(hasGuestEvidence(presentation) && !hasAuthenticatedContext(presentation));
            return inReadCommitted(guestRead, () -> {
                var grant = capabilities.resolve(Target.start(resource), () -> presentation);
                return new Guest(grant.subject(), grant.target());
            });
        });
    }

    @Override
    public ResolvedSubject resolveAttempt(UUID serverAttemptId, Target target, GuestCredentialTransport transport) {
        return resolve(() -> {
            requireAttemptTarget(serverAttemptId, target);
            var presentation = presentation(transport);
            if (!hasGuestEvidence(presentation)) {
                return inReadCommitted(authenticatedRead, () -> new Authenticated(authenticated.resolve(serverAttemptId)));
            }
            require(!hasAuthenticatedContext(presentation));
            return inReadCommitted(guestRead, () -> {
                var grant = capabilities.resolve(target, () -> presentation);
                requireMatchingBinding(serverAttemptId, grant);
                return new Guest(grant.subject(), grant.target());
            });
        });
    }

    @Override
    public <T> T withGuestAttempt(UUID serverAttemptId, GuestCredentialTransport transport, Supplier<Target> target,
                                  AuthorizedWork<T> work) {
        return resolve(() -> {
            require(serverAttemptId != null && target != null && work != null);
            var presentation = presentation(transport);
            require((presentation.cookie() == null) != (presentation.header() == null));
            require(!hasAuthenticatedContext(presentation));
            return inReadCommitted(guestRead, () -> {
                var expected = target.get();
                requireAttemptTarget(serverAttemptId, expected);
                return capabilities.withAccess(expected, () -> presentation, grant -> {
                    requireMatchingBinding(serverAttemptId, grant);
                    return work.run(grant);
                });
            });
        });
    }

    private static void requireAttemptTarget(UUID attemptId, Target target) {
        require(attemptId != null && target != null && target.scope() != Scope.START);
        require(target.scope() != Scope.EXECUTE || attemptId.equals(target.id()));
    }

    private static <T> T inReadCommitted(TransactionTemplate transaction, Supplier<T> work) {
        AttemptTransactions.requireCompatible(transaction.getTransactionManager(), !transaction.isReadOnly());
        return transaction.execute(status -> work.get());
    }

    private static Presentation presentation(GuestCredentialTransport transport) {
        require(transport != null);
        Presentation presentation;
        try {
            presentation = transport.current();
        } catch (RuntimeException failure) {
            throw new ParticipantResolutionException(UNAVAILABLE);
        }
        require(presentation != null);
        return presentation;
    }

    private static boolean hasGuestEvidence(Presentation presentation) {
        return presentation.cookie() != null || presentation.header() != null;
    }

    private static boolean hasAuthenticatedContext(Presentation presentation) {
        var current = SecurityContextHolder.getContext().getAuthentication();
        return presentation.authenticated()
                || (current != null && current.isAuthenticated() && !(current instanceof AnonymousAuthenticationToken));
    }

    private void requireMatchingBinding(UUID attemptId, Grant grant) {
        if (!(subjects.read(attemptId) instanceof GuestBound bound)) {
            throw new ParticipantResolutionException(DENIED);
        }
        var subject = bound.subject();
        require(attemptId.equals(subject.attemptId())
                && subject.guest().equals(grant.subject())
                && subject.entryId().equals(grant.entryId())
                && subject.resource().equals(grant.target().resource()));
    }

    private static void require(boolean valid) {
        if (!valid) throw new ParticipantResolutionException(DENIED);
    }

    private <T> T resolve(Supplier<T> work) {
        try {
            T result = work.get();
            observe("resolved");
            return result;
        } catch (ParticipantResolutionException failure) {
            observe(failure.reason().name().toLowerCase(Locale.ROOT));
            throw failure;
        } catch (GuestAccessException failure) {
            throw rejected(failure.reason() == GuestAccessException.Reason.UNAVAILABLE ? UNAVAILABLE : DENIED);
        } catch (AttemptSubjectException failure) {
            throw rejected(failure.reason() == AttemptSubjectException.Reason.PERSISTENCE_UNAVAILABLE
                    ? UNAVAILABLE : DENIED);
        } catch (SubjectResolutionException failure) {
            throw rejected(failure.reason() == SubjectResolutionException.Reason.UNAVAILABLE ? UNAVAILABLE : DENIED);
        } catch (AttemptTransactionException failure) {
            observe("invalid_transaction");
            throw failure;
        } catch (DatabaseConflictException | DataAccessException | TransactionException failure) {
            var conflict = DatabaseConflictException.from(failure);
            if (conflict.isPresent()) {
                observe(conflict.get().outcome());
                throw conflict.get();
            }
            throw rejected(UNAVAILABLE);
        }
    }

    private ParticipantResolutionException rejected(Reason reason) {
        observe(reason.name().toLowerCase(Locale.ROOT));
        return new ParticipantResolutionException(reason);
    }

    private void observe(String outcome) {
        try {
            metrics.counter("quizmaker.attempt.participant.resolution", "outcome", outcome).increment();
        } catch (RuntimeException ignored) {
            // Metrics must preserve the resolution outcome.
        }
    }
}
