package uk.gegc.quizmaker.features.attempt.domain.model.section;

public final class SectionExecutionPolicyException extends RuntimeException {
    public enum Reason {
        INVALID_INPUT, INVALID_POLICY, UNSUPPORTED_VERSION, UNAUTHENTICATED,
        NOT_FOUND, COMMAND_CONFLICT, CORRUPT_POLICY, UNAVAILABLE, UNKNOWN_OUTCOME
    }

    private final Reason reason;

    public SectionExecutionPolicyException(Reason reason) {
        super("Section execution policy: " + reason.name(), null, false, false);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    public static void require(boolean condition, Reason reason) {
        if (!condition) throw new SectionExecutionPolicyException(reason);
    }
}
