package uk.gegc.quizmaker.features.live.domain.model;

public final class LiveEventHoldException extends RuntimeException {
    public enum Reason { UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, INVALID, CONFLICT }

    private final Reason reason;

    public LiveEventHoldException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
