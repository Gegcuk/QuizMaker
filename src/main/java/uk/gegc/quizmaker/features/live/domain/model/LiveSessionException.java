package uk.gegc.quizmaker.features.live.domain.model;

public final class LiveSessionException extends RuntimeException {
    public enum Reason {
        INVALID, NOT_FOUND, UNSUPPORTED_CONTENT, UNSUPPORTED_TRANSACTION, CONFLICT, TEAM_ROSTER_NOT_READY, UNAVAILABLE
    }

    private final Reason reason;

    public LiveSessionException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() { return reason; }
}
