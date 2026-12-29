package uk.gegc.quizmaker.features.attempt.application;

import java.time.Instant;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Resource;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestCredential;

/** Online command that produces a START credential for a previously issued invitation. */
public interface GuestCapabilityExchange {
    Result exchange(Command command);

    enum Transport { WEB, NATIVE }

    record Command(Resource resource, String invitation, UUID exchangeId, Transport transport,
                   String clientIp, boolean conflictingIdentity) {
        @Override public String toString() { return "GuestCapabilityExchangeCommand[redacted]"; }
    }

    record Result(GuestCredential credential, Instant expiresAt) { }

    final class Rejected extends RuntimeException {
        public enum Reason { INVALID_REQUEST, DENIED, RATE_LIMITED, UNAVAILABLE }

        private final Reason reason;
        private final long retryAfterSeconds;

        public Rejected(Reason reason) { this(reason, 0); }

        public Rejected(Reason reason, long retryAfterSeconds) {
            super(reason.name());
            this.reason = reason;
            this.retryAfterSeconds = retryAfterSeconds;
        }

        public Reason reason() { return reason; }
        public long retryAfterSeconds() { return retryAfterSeconds; }
    }
}
