package uk.gegc.quizmaker.features.attempt.application;

import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Resource;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Subject;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Target;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubject;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * Current online identity evidence. Standalone calls own READ_COMMITTED transactions. Participating
 * callers must use that isolation. Guest resolution requires a writable transaction for the
 * capability locks. Signed-in resolution supports read-only callers. Invalid composition raises
 * {@link uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException}.
 * Consumers own authorization, writes and disclosure.
 */
public interface ParticipantSubjectResolver {
    /** Resolves issued START credentials for a server-established resource before an attempt exists. */
    Guest resolveGuestStart(Resource resource, GuestCredentialTransport transport);

    /**
     * The caller supplies the existing attempt and exact operation target from trusted server facts.
     * For result and review, the caller establishes which attempt owns the target before calling.
     * Resolution must be repeated on subsequent requests and cannot authorize offline replay.
     */
    ResolvedSubject resolveAttempt(UUID serverAttemptId, Target target, GuestCredentialTransport transport);

    /**
     * Uses a server-derived guest target and holds current capability authority through local work
     * and its owning commit. The supplier runs after rejecting absent or ambiguous guest evidence.
     */
    <T> T withGuestAttempt(UUID serverAttemptId, GuestCredentialTransport transport, Supplier<Target> target,
                           GuestCapabilityService.AuthorizedWork<T> work);

    sealed interface ResolvedSubject permits Authenticated, Guest { }

    record Authenticated(AttemptSubject subject) implements ResolvedSubject {
        @Override
        public String toString() {
            return "ResolvedAuthenticatedSubject[redacted]";
        }
    }

    record Guest(Subject subject, Target target) implements ResolvedSubject {
        @Override
        public String toString() {
            return "ResolvedGuestSubject[redacted]";
        }
    }
}
