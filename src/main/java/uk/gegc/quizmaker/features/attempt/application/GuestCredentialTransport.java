package uk.gegc.quizmaker.features.attempt.application;

import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestCredential;

import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException.Reason.DENIED;
import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException.require;

/** Adapter for trusted request context. Only one dedicated cookie or header may supply guest access. */
@FunctionalInterface
public interface GuestCredentialTransport {
    Presentation current();

    record Presentation(String cookie, String header, boolean authenticated) {
        public GuestCredential access() {
            require(!authenticated && (cookie == null) != (header == null), DENIED);
            return GuestCredential.parse(GuestCredential.Kind.ACCESS, cookie == null ? header : cookie);
        }

        @Override public String toString() { return "GuestPresentation[redacted]"; }
    }
}
