package uk.gegc.quizmaker.features.live.domain.model;

public final class LiveRoundScoringException extends RuntimeException {
    public enum Reason { INVALID, INVALID_EVIDENCE, UNSUPPORTED_VERSION, UNSUPPORTED_TRANSACTION, UNAVAILABLE }

    private final Reason reason;

    public LiveRoundScoringException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
