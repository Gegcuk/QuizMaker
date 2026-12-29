package uk.gegc.quizmaker.features.certificate.application;

import java.time.Instant;
import java.util.UUID;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Scope;

/** Internal consumer of committed correction evidence. Results are provisional inside a caller-owned transaction. */
public interface CertificateLifecycleService {
    record Binding(UUID assignmentId, UUID publicationId, UUID participantId, Scope scope) {
        @Override public String toString() { return "CertificateBinding[redacted]"; }
    }

    record Correction(int version, UUID certificateId, Binding binding, UUID resultEventId) {
        @Override public String toString() { return "CertificateCorrection[redacted]"; }
    }

    record Clarification(int version, UUID certificateId, Binding binding, UUID revocationEventId, UUID evidenceId) {
        @Override public String toString() { return "CertificateClarification[redacted]"; }
    }

    enum Outcome { REVOKED, SUPERSEDED, REISSUED, UNCHANGED, STALE }
    enum ReasonCode { NO_LONGER_ELIGIBLE_AFTER_RECALCULATION, RESULT_TECHNICALLY_INVALIDATED, RESULT_INVALIDATED }
    enum Rejection { INVALID_INPUT, UNSUPPORTED_VERSION, DENIED, CONFLICT, NOT_READY, IN_PROGRESS, RETRYABLE, UNAVAILABLE }

    record Transition(Outcome outcome, UUID certificateId, UUID replacementId, Instant recordedAt) {
        @Override public String toString() { return "CertificateTransition[outcome=" + outcome + "]"; }
    }

    record Clarified(ReasonCode reason, Instant recordedAt) { }

    final class Rejected extends RuntimeException {
        private final Rejection reason;

        public Rejected(Rejection reason) {
            super("Certificate lifecycle: " + reason, null, false, true);
            this.reason = reason;
        }

        public Rejection reason() { return reason; }
    }

    Transition apply(Correction command);
    Clarified clarify(Clarification command);
}
