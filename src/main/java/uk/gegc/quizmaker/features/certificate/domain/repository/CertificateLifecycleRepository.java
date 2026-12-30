package uk.gegc.quizmaker.features.certificate.domain.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.activity.ActivityContract.Classification;
import uk.gegc.quizmaker.features.certificate.application.CertificateLifecycleService.Binding;
import uk.gegc.quizmaker.features.certificate.application.CertificateLifecycleService.Clarified;
import uk.gegc.quizmaker.features.certificate.application.CertificateLifecycleService.ReasonCode;
import uk.gegc.quizmaker.features.certificate.application.CertificateLifecycleService.Transition;

public interface CertificateLifecycleRepository {
    enum Status { VALID, EXPIRED, REVOKED, SUPERSEDED }

    record Certificate(UUID id, Binding binding, UUID resultId, long resultVersion, Instant expiresAt,
                       boolean current, UUID replacementId, UUID revocationEventId) {
        public Status statusAt(Instant now) {
            if (replacementId != null) return Status.SUPERSEDED;
            if (!current) return Status.REVOKED;
            return expiresAt != null && !now.isBefore(expiresAt) ? Status.EXPIRED : Status.VALID;
        }
        @Override public String toString() { return "Certificate[redacted]"; }
    }

    record RecordedTransition(UUID requestedCertificateId, UUID resultId, long resultVersion,
                              Transition transition, ReasonCode reason, UUID restoredFromEventId) {
        @Override public String toString() { return "RecordedCertificateTransition[redacted]"; }
    }

    record UnchangedReceipt(UUID requestedCertificateId, UUID certificateId) {
        @Override public String toString() { return "CertificateUnchangedReceipt[redacted]"; }
    }

    record RecordedClarification(UUID evidenceId, UUID revocationEventId, Clarified clarification) {
        @Override public String toString() { return "RecordedCertificateClarification[redacted]"; }
    }

    Optional<Certificate> find(UUID certificateId);
    Optional<Certificate> current(Binding binding);
    Optional<Certificate> latest(Binding binding);
    Optional<Classification> resultActivity(UUID resultId, Binding binding);
    Optional<RecordedTransition> transition(UUID eventId);
    Optional<UnchangedReceipt> unchanged(UUID eventId);
    boolean close(UUID certificateId);
    boolean retireLatest(UUID certificateId);
    void record(UUID eventId, RecordedTransition transition);
    void recordUnchanged(UUID eventId, UnchangedReceipt receipt);
    Optional<RecordedClarification> clarification(UUID revocationEventId);
    void record(RecordedClarification clarification);
}
