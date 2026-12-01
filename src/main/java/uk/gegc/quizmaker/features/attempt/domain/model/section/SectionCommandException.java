package uk.gegc.quizmaker.features.attempt.domain.model.section;

/** Fixed, content-free command failure. */
public final class SectionCommandException extends RuntimeException {
    public enum Reason {
        INVALID_INPUT, UNAUTHENTICATED, NOT_FOUND, UNSUPPORTED, INCOMPLETE, CONFIRMATION_REQUIRED,
        CONFLICT, STALE, INACTIVE, IN_PROGRESS, RETRYABLE, EXPIRED, UNKNOWN_OUTCOME, UNAVAILABLE, CORRUPT
    }

    private final Reason reason;

    public SectionCommandException(Reason reason) {
        super("Section command rejected: " + reason);
        this.reason = reason;
    }

    public Reason reason() { return reason; }

    public static void require(boolean condition, Reason reason) {
        if (!condition) throw new SectionCommandException(reason);
    }
}
