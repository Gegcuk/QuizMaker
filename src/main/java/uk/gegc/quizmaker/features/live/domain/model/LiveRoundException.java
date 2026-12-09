package uk.gegc.quizmaker.features.live.domain.model;

public final class LiveRoundException extends RuntimeException {
    public enum Reason {
        INVALID, NOT_FOUND, CONFLICT, NOT_DUE, ROUND_DUE, ANSWERS_PENDING,
        UNSUPPORTED_EVENT_VERSION, UNSUPPORTED_TRANSACTION, UNAVAILABLE
    }

    private final Reason reason;

    public LiveRoundException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
