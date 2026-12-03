package uk.gegc.quizmaker.features.quiz.domain.model.revision;

/** Bounded failures at the internal case-content boundary. */
public final class CaseContentException extends RuntimeException {
    public enum Reason {
        UNAUTHENTICATED, UNAVAILABLE, INVALID_INPUT, LIMIT_EXCEEDED, SOURCE_UNAVAILABLE,
        STALE_SOURCE, INVALID_SELECTION, IDENTITY_CONFLICT, CONTENT_UNAVAILABLE,
        TRANSACTION_NOT_ALLOWED, PERSISTENCE_UNAVAILABLE, UNKNOWN_OUTCOME,
        INVALID_STRUCTURE, CORRUPT_STRUCTURE
    }

    private final Reason reason;

    public CaseContentException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    public static void require(boolean condition, Reason reason) {
        if (!condition) throw new CaseContentException(reason);
    }
}
