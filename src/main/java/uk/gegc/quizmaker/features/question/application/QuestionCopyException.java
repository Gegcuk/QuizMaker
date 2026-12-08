package uk.gegc.quizmaker.features.question.application;

public final class QuestionCopyException extends RuntimeException {
    public enum Reason {
        INVALID("The question copy command is invalid"),
        NOT_FOUND("The question copy operation is unavailable"),
        CONFLICT("The command identifier belongs to another question copy operation"),
        UNSUPPORTED_CONTENT("The source question or its retained images cannot be copied");

        private final String detail;

        Reason(String detail) {
            this.detail = detail;
        }
    }

    private final Reason reason;

    public QuestionCopyException(Reason reason) {
        super(reason.detail);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
