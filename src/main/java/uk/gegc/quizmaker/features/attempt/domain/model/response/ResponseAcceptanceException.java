package uk.gegc.quizmaker.features.attempt.domain.model.response;

import java.util.Objects;
import java.util.UUID;

/** Bounded diagnostics only: never retain input, driver exceptions or protected content. */
public final class ResponseAcceptanceException extends RuntimeException {
    public enum Reason { UNAUTHENTICATED, NOT_FOUND, INVALID_INPUT, UNSUPPORTED, CONFLICT, STALE,
        INACTIVE, IN_PROGRESS, RETRYABLE, EXPIRED, UNKNOWN_OUTCOME, UNAVAILABLE, CORRUPT }
    private final Reason reason;
    private final InvalidField invalidField;

    public ResponseAcceptanceException(Reason reason) {
        this(reason, null);
    }

    private ResponseAcceptanceException(Reason reason, InvalidField invalidField) {
        super("Response acceptance rejected: " + reason);
        this.reason = reason;
        this.invalidField = invalidField;
    }

    public Reason reason() { return reason; }
    public InvalidField invalidField() { return invalidField; }

    public static ResponseAcceptanceException invalidField(UUID visibleFormItemId, ResponseInput.Field field) {
        return new ResponseAcceptanceException(Reason.INVALID_INPUT,
                new InvalidField(Objects.requireNonNull(visibleFormItemId), Objects.requireNonNull(field)));
    }

    public ResponseAcceptanceException sanitizedCopy() {
        return new ResponseAcceptanceException(reason, invalidField);
    }

    public record InvalidField(UUID formItemId, ResponseInput.Field field) {}

    public static void require(boolean valid, Reason reason) { if (!valid) throw new ResponseAcceptanceException(reason); }
}
