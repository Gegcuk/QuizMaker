package uk.gegc.quizmaker.features.question.domain.model.translation;

public final class TranslationException extends RuntimeException {
    public enum Reason {
        INVALID_INPUT, UNAUTHENTICATED, UNAVAILABLE, INVALID_CONTENT,
        COMMAND_CONFLICT, STALE_VERSION, PERSISTENCE_UNAVAILABLE, CORRUPT
    }

    private final Reason reason;

    public TranslationException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() { return reason; }
}
