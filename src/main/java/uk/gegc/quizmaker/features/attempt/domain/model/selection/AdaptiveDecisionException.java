package uk.gegc.quizmaker.features.attempt.domain.model.selection;

/** Bounded internal failures. Never propagate driver text, accepted responses or selection evidence. */
public final class AdaptiveDecisionException extends RuntimeException {
    public enum Reason { INVALID, DENIED, INACTIVE, STALE, CONFLICT, CORRUPT, UNSUPPORTED, NO_ELIGIBLE_ITEM, RETRYABLE, UNAVAILABLE }
    private final Reason reason;

    public AdaptiveDecisionException(Reason reason) {
        super("Adaptive decision rejected: " + reason, null, false, false);
        this.reason = reason;
    }

    public Reason reason() { return reason; }

    public static void require(boolean valid, Reason reason) {
        if (!valid) throw new AdaptiveDecisionException(reason);
    }
}
