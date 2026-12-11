package uk.gegc.quizmaker.features.attempt.audit.domain;

public final class ExecutionAuditException extends RuntimeException {
    public enum Reason { CONFLICT, DENIED, UNAVAILABLE, CORRUPT_EVIDENCE, INCOMPATIBLE_TRANSACTION }

    private final Reason reason;

    public ExecutionAuditException(Reason reason) {
        super("Execution audit " + reason.name().toLowerCase(java.util.Locale.ROOT));
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
