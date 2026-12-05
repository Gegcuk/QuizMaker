package uk.gegc.quizmaker.features.attempt.application.offline;

public final class OfflineContractException extends RuntimeException {
    public enum Reason {
        INVALID, UNSUPPORTED_VERSION, DENIED, INELIGIBLE, EXPIRED, LIMIT, SEQUENCE_GAP,
        UNAVAILABLE, CONFLICT, STALE_STATE
    }

    private final Reason reason;

    public OfflineContractException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() { return reason; }

    public static void require(boolean valid, Reason reason) {
        if (!valid) throw new OfflineContractException(reason);
    }
}
