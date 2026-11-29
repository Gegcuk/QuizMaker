package uk.gegc.quizmaker.features.attempt.domain.model.resolution;

/** Bounded validation error suitable for metrics without grant or participant identifiers. */
public final class AccommodationOverlayException extends RuntimeException {
    public enum Reason {
        INVALID_INPUT, UNSUPPORTED_VERSION, INVALID_BASE_POLICY, SCOPE_MISMATCH, CONFLICTING_GRANT,
        UNSUPPORTED_TIMING, INVALID_TIMING, CLOSED_WINDOW, CANONICALIZATION_FAILED
    }

    private final Reason reason;

    public AccommodationOverlayException(Reason reason) {
        super("Accommodation overlay rejected: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    public static void require(boolean valid, Reason reason) {
        if (!valid) throw new AccommodationOverlayException(reason);
    }
}
