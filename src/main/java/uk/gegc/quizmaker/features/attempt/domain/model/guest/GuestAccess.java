package uk.gegc.quizmaker.features.attempt.domain.model.guest;

import java.time.Instant;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException.Reason.DENIED;
import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException.require;

public final class GuestAccess {
    public static final int VERSION = 1;

    private GuestAccess() { }

    public enum Family { PRACTICE, EXAM }
    public enum Scope { START, EXECUTE, RESULT, REVIEW }
    public enum EntryMode {
        PRACTICE_SHARED(Family.PRACTICE, false), PRACTICE_ONE_TIME(Family.PRACTICE, true),
        EXAM_SHARED(Family.EXAM, false), EXAM_PERSONAL(Family.EXAM, true);

        private final Family family;
        private final boolean singleExchange;

        EntryMode(Family family, boolean singleExchange) {
            this.family = family;
            this.singleExchange = singleExchange;
        }

        public Family family() { return family; }
        public boolean singleExchange() { return singleExchange; }
    }

    /** Quiz and revision for practice, assignment and publication for an exam. */
    public record Resource(Family family, UUID id, UUID publication) {
        public Resource {
            require(family != null && id != null && publication != null, DENIED);
        }

        @Override public String toString() { return "GuestResource[redacted]"; }
    }

    public record Entry(UUID id, Resource resource, EntryMode mode, Instant expiresAt, UUID legacyLinkId) {
        @Override public String toString() { return "GuestEntry[redacted]"; }
    }

    /** A pseudonymous guest can only be used in this boundary. It has no User conversion. */
    public record Subject(UUID id) {
        public Subject { require(id != null, DENIED); }

        @Override public String toString() { return "GuestSubject[redacted]"; }
    }

    public record Target(Resource resource, Scope scope, UUID id) {
        public Target {
            require(resource != null && scope != null && id != null, DENIED);
            require(scope != Scope.START || id.equals(resource.id()), DENIED);
        }

        public static Target start(Resource resource) {
            return new Target(resource, Scope.START, resource.id());
        }

        @Override public String toString() { return "GuestTarget[redacted]"; }
    }

    /** Immutable grant identity. A returned receipt is historical evidence, not current authority. */
    public record Grant(UUID id, UUID entryId, Subject subject, Target target, Instant expiresAt) {
        @Override public String toString() { return "GuestGrant[redacted]"; }
    }
}
