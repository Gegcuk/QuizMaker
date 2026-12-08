package uk.gegc.quizmaker.features.live.domain.model;

public final class LiveRosterException extends RuntimeException {
    private final Reason reason;

    public LiveRosterException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    public enum Reason { INVALID, UNAUTHENTICATED, NOT_FOUND, CONFLICT, UNAVAILABLE }
}
