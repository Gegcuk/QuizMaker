package uk.gegc.quizmaker.features.attempt.domain.model.subject;

/** Internal, non-enumerating failure without transport, identity or storage diagnostics. */
public final class ParticipantResolutionException extends RuntimeException {
    public enum Reason { DENIED, UNAVAILABLE }

    private final Reason reason;

    public ParticipantResolutionException(Reason reason) {
        super("Participant unavailable", null, false, true);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
