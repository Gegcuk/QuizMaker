package uk.gegc.quizmaker.features.attempt.subject;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import uk.gegc.quizmaker.features.attempt.application.AttemptSubjectService;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityService;
import uk.gegc.quizmaker.features.attempt.application.GuestCredentialTransport;
import uk.gegc.quizmaker.features.attempt.application.GuestCredentialTransport.Presentation;
import uk.gegc.quizmaker.features.attempt.application.ParticipantSubjectResolver;
import uk.gegc.quizmaker.features.attempt.application.ParticipantSubjectResolver.Authenticated;
import uk.gegc.quizmaker.features.attempt.application.ParticipantSubjectResolver.Guest;
import uk.gegc.quizmaker.features.attempt.application.impl.AuthenticatedSubjectResolverImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.ParticipantSubjectResolverImpl;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Family;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Grant;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Resource;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Scope;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Subject;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Target;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubject;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubjectException;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubjectLookup.GuestBound;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubjectLookup.LegacyOrUnbound;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.GuestAttemptSubject;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.ParticipantResolutionException;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static java.util.UUID.randomUUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.subject.ParticipantResolutionException.Reason.DENIED;
import static uk.gegc.quizmaker.features.attempt.domain.model.subject.ParticipantResolutionException.Reason.UNAVAILABLE;
import static uk.gegc.quizmaker.features.attempt.subject.AuthenticatedSubjectResolverTest.*;

class ParticipantSubjectResolverTest {
    private final Instant expires = Instant.parse("2027-01-01T00:00:00Z");
    private final Resource resource = new Resource(Family.EXAM, randomUUID(), randomUUID());
    private final Target execution = new Target(resource, Scope.EXECUTE, randomUUID());
    private final Grant grant = new Grant(randomUUID(), randomUUID(), new Subject(randomUUID()), execution, expires);
    private final GuestCapabilityService capabilities = mock(GuestCapabilityService.class);
    private final AttemptSubjectService subjects = mock(AttemptSubjectService.class);
    private final AuthenticatedUserLookup users = mock(AuthenticatedUserLookup.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final ParticipantSubjectResolver resolver = new ParticipantSubjectResolverImpl(
            capabilities, subjects, new AuthenticatedSubjectResolverImpl(users, metrics), transactions, metrics);

    @BeforeEach
    void initializeTransactions() {
        when(transactions.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
        metrics.close();
    }

    @Test
    void delegatesOrdinarySignedInIdentityAndRedactsTheResult() {
        var user = randomUUID();
        authenticate(token(principal("alice")));
        when(users.findActiveUserId("alice")).thenReturn(Optional.of(user));

        var result = resolver.resolveAttempt(execution.id(), execution, () -> new Presentation(null, null, true));

        assertThat(result).isEqualTo(new Authenticated(AttemptSubject.authenticated(execution.id(), user)));
        assertThat(result.toString()).doesNotContain(user.toString(), execution.id().toString());
        verify(users).findActiveUserId("alice");
        verifyNoInteractions(capabilities, subjects);
        assertOwnedTransaction(true);
    }

    @Test
    void neitherAnAuthenticatedContextNorGuestEvidenceOverridesTheOther() {
        authenticate(token(principal("alice")));
        rejected(DENIED, () -> resolver.resolveAttempt(execution.id(), execution, this::guest));
        rejected(DENIED, () -> resolver.resolveGuestStart(resource, this::guest));
        SecurityContextHolder.clearContext();
        rejected(DENIED, () -> resolver.resolveAttempt(execution.id(), execution,
                () -> new Presentation(null, "synthetic", true)));
        rejected(DENIED, () -> resolver.resolveAttempt(execution.id(), execution,
                () -> new Presentation(null, null, false)));
        verifyNoInteractions(capabilities, subjects, users);
        assertThat(outcomes("denied")).isEqualTo(4);
    }

    @Test
    void anonymousSpringContextCanUseOneSnapshotOfTheDedicatedTransport() {
        authenticate(new AnonymousAuthenticationToken("test", "anonymousUser",
                List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));
        var transport = mock(GuestCredentialTransport.class);
        when(transport.current()).thenReturn(guest()).thenThrow(new IllegalStateException("second read"));
        when(capabilities.resolve(eq(execution), any())).thenAnswer(call -> {
            GuestCredentialTransport snapshot = call.getArgument(1);
            assertThat(snapshot.current()).isEqualTo(guest());
            assertThat(snapshot.current()).isEqualTo(guest());
            return grant;
        });
        when(subjects.read(execution.id())).thenReturn(new GuestBound(binding(grant.subject(), resource)));

        var result = resolver.resolveAttempt(execution.id(), execution, transport);

        assertThat(result).isEqualTo(new Guest(grant.subject(), execution));
        assertThat(result.toString()).doesNotContain(grant.subject().id().toString(), execution.id().toString(),
                resource.id().toString(), resource.publication().toString(), "synthetic");
        verify(transport).current();
        verifyNoInteractions(users);
        assertThat(outcomes("resolved")).isOne();
        assertOwnedTransaction(false);
    }

    @Test
    void mismatchedOrAbsentAttemptBindingCannotBecomeAnIdentity() {
        when(capabilities.resolve(eq(execution), any())).thenReturn(grant);
        var otherPublication = new Resource(resource.family(), resource.id(), randomUUID());
        var otherEntry = new GuestAttemptSubject(execution.id(), 1, grant.subject(), randomUUID(), resource, expires);
        when(subjects.read(execution.id())).thenReturn(new GuestBound(binding(new Subject(randomUUID()), resource)),
                new GuestBound(binding(grant.subject(), otherPublication)), new GuestBound(otherEntry),
                new LegacyOrUnbound());

        for (int attempt = 0; attempt < 4; attempt++) {
            rejected(DENIED, () -> resolver.resolveAttempt(execution.id(), execution, this::guest));
        }
        rejected(DENIED, () -> resolver.resolveAttempt(randomUUID(), execution, this::guest));
        rejected(DENIED, () -> resolver.resolveAttempt(execution.id(), Target.start(resource), this::guest));
        verify(subjects, times(4)).read(execution.id());
        verifyNoInteractions(users);
    }

    @Test
    void unavailableTransportStoreOrAuthenticatedLookupProvidesNoFallback() {
        rejected(UNAVAILABLE, () -> resolver.resolveGuestStart(resource, () -> {
            throw new IllegalStateException("private transport diagnostic");
        }));
        when(capabilities.resolve(eq(execution), any()))
                .thenThrow(new GuestAccessException(GuestAccessException.Reason.UNAVAILABLE)).thenReturn(grant);
        rejected(UNAVAILABLE, () -> resolver.resolveAttempt(execution.id(), execution, this::guest));
        verifyNoInteractions(subjects, users);
        when(subjects.read(execution.id())).thenThrow(
                new AttemptSubjectException(AttemptSubjectException.Reason.PERSISTENCE_UNAVAILABLE));
        rejected(UNAVAILABLE, () -> resolver.resolveAttempt(execution.id(), execution, this::guest));
        authenticate(token(principal("alice")));
        when(users.findActiveUserId("alice")).thenThrow(new DataAccessResourceFailureException("private database text"));
        rejected(UNAVAILABLE, () -> resolver.resolveAttempt(execution.id(), execution,
                () -> new Presentation(null, null, true)));
        verify(capabilities, times(2)).resolve(eq(execution), any());
        assertThat(outcomes("unavailable")).isEqualTo(4);
        assertThat(metrics.getMeters().stream()
                .filter(meter -> meter.getId().getName().equals("quizmaker.attempt.participant.resolution")))
                .allSatisfy(meter -> assertThat(meter.getId().getTags()).hasSize(1));
    }

    @Test
    void telemetryFailureCannotReplaceAResolutionOrDenial() {
        metrics.timer("quizmaker.attempt.participant.resolution", "outcome", "resolved");
        metrics.timer("quizmaker.attempt.participant.resolution", "outcome", "denied");
        when(capabilities.resolve(eq(execution), any())).thenReturn(grant);
        when(subjects.read(execution.id())).thenReturn(new GuestBound(binding(grant.subject(), resource)));
        assertThat(resolver.resolveAttempt(execution.id(), execution, this::guest))
                .isEqualTo(new Guest(grant.subject(), execution));
        rejected(DENIED, () -> resolver.resolveGuestStart(resource, null));
    }

    private GuestAttemptSubject binding(Subject guest, Resource boundResource) {
        return new GuestAttemptSubject(execution.id(), 1, guest, grant.entryId(), boundResource, expires);
    }

    private void assertOwnedTransaction(boolean readOnly) {
        var definition = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactions).getTransaction(definition.capture());
        assertThat(definition.getValue().getIsolationLevel()).isEqualTo(TransactionDefinition.ISOLATION_READ_COMMITTED);
        assertThat(definition.getValue().getPropagationBehavior()).isEqualTo(TransactionDefinition.PROPAGATION_REQUIRED);
        assertThat(definition.getValue().isReadOnly()).isEqualTo(readOnly);
    }

    private Presentation guest() {
        return new Presentation("synthetic", null, false);
    }

    private double outcomes(String outcome) {
        return metrics.get("quizmaker.attempt.participant.resolution").tag("outcome", outcome).counter().count();
    }

    private static void rejected(ParticipantResolutionException.Reason reason, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ParticipantResolutionException.class,
                failure -> assertThat(failure.reason()).isEqualTo(reason))
                .hasMessage("Participant unavailable").hasNoCause();
    }
}
