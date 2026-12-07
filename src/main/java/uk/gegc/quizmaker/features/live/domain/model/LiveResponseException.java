package uk.gegc.quizmaker.features.live.domain.model;

public final class LiveResponseException extends RuntimeException {
    public enum Reason {
        INVALID, UNAUTHENTICATED, NOT_FOUND, COMMAND_CONFLICT, ROUND_CONFLICT, WINDOW_CLOSED, UNAVAILABLE
    }

    private final Reason reason;

    public LiveResponseException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() { return reason; }
}
