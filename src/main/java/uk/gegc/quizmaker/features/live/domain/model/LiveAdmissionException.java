package uk.gegc.quizmaker.features.live.domain.model;

public final class LiveAdmissionException extends RuntimeException {
    public enum Reason {
        INVALID, UNAUTHENTICATED, NOT_FOUND, FULL, CLOSED, COMMAND_CONFLICT,
        UNSUPPORTED_TRANSACTION, RATE_LIMITED, UNAVAILABLE
    }

    private final Reason reason;
    private final long retryAfterSeconds;

    public LiveAdmissionException(Reason reason) {
        this(reason, 0);
    }

    public LiveAdmissionException(Reason reason, long retryAfterSeconds) {
        super(reason.name());
        this.reason = reason;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public Reason reason() { return reason; }

    public long retryAfterSeconds() { return retryAfterSeconds; }
}
