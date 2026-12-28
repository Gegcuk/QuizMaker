package uk.gegc.quizmaker.features.attempt.domain.model.guest;

/** Safe failure categories for internal consumers. Credential/context denials are indistinguishable. */
public final class GuestAccessException extends RuntimeException {
    public enum Reason { DENIED, CONFLICT, UNAVAILABLE }

    private final Reason reason;

    public GuestAccessException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    public static void require(boolean valid, Reason reason) {
        if (!valid) throw new GuestAccessException(reason);
    }
}
