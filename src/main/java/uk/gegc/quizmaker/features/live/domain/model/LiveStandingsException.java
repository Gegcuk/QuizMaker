package uk.gegc.quizmaker.features.live.domain.model;

public final class LiveStandingsException extends RuntimeException {
    public enum Reason { INVALID, NOT_FOUND, CONFLICT, UNAVAILABLE }

    private final Reason reason;

    public LiveStandingsException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
