package uk.gegc.quizmaker.features.attempt.domain.model.response;

import java.util.Objects;
import java.util.UUID;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;

/** Bounded diagnostics only: never retain input, driver exceptions or protected content. */
public final class ResponseAcceptanceException extends RuntimeException {
    public enum Reason { UNAUTHENTICATED, NOT_FOUND, INVALID_INPUT, UNSUPPORTED, CONFLICT, STALE,
        INACTIVE, IN_PROGRESS, RETRYABLE, EXPIRED, UNKNOWN_OUTCOME, UNAVAILABLE, CORRUPT }
    private enum FieldLookup { NONE, NEEDED, FAILED }

    private final Reason reason;
    private final FieldLookup fieldLookup;
    private final FieldContext fieldContext;

    public ResponseAcceptanceException(Reason reason) {
        this(reason, FieldLookup.NONE, null);
    }

    private ResponseAcceptanceException(Reason reason, FieldLookup fieldLookup, FieldContext fieldContext) {
        super("Response acceptance rejected: " + reason);
        this.reason = reason;
        this.fieldLookup = fieldLookup;
        this.fieldContext = fieldContext;
    }

    public Reason reason() { return reason; }

    public static ResponseAcceptanceException invalidAnswerContent() {
        return new ResponseAcceptanceException(Reason.INVALID_INPUT, FieldLookup.NEEDED, null);
    }

    public boolean needsFieldContext() {
        return fieldLookup == FieldLookup.NEEDED;
    }

    public boolean fieldLookupFailed() {
        return fieldLookup == FieldLookup.FAILED;
    }

    public ResponseAcceptanceException withFailedFieldLookup() {
        return new ResponseAcceptanceException(reason, FieldLookup.FAILED, null);
    }

    public ResponseAcceptanceException forAnswerableField(UUID formItemId, QuestionType savedType) {
        if (reason != Reason.INVALID_INPUT || savedType == QuestionType.HOTSPOT) return this;
        return new ResponseAcceptanceException(reason, FieldLookup.NONE,
                new FieldContext(Objects.requireNonNull(formItemId), Objects.requireNonNull(savedType)));
    }

    public boolean expectsFieldAssociation() {
        return fieldContext != null;
    }

    public InvalidField invalidField() {
        if (fieldContext == null) return null;
        var input = ResponseInput.forType(fieldContext.type());
        return input == null ? null : new InvalidField(fieldContext.formItemId(), input.field());
    }

    public ResponseAcceptanceException sanitizedCopy() {
        return new ResponseAcceptanceException(reason, fieldLookup, fieldContext);
    }

    private record FieldContext(UUID formItemId, QuestionType type) {}
    public record InvalidField(UUID formItemId, ResponseInput.Field field) {
        @Override public String toString() { return "InvalidField[field=" + field + "]"; }
    }

    public static void require(boolean valid, Reason reason) { if (!valid) throw new ResponseAcceptanceException(reason); }
}
