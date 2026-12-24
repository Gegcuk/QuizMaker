package uk.gegc.quizmaker.features.learning.domain.model;

public final class LearningRetentionException extends RuntimeException {
    public enum Reason { INVALID_INPUT, CONFLICT, UNAVAILABLE, TRANSACTION_REQUIRED }
    private final Reason reason;

    public LearningRetentionException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() { return reason; }

    public static void require(boolean valid, Reason reason) {
        if (!valid) throw new LearningRetentionException(reason);
    }
}
