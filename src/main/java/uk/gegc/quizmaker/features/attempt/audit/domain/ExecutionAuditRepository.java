package uk.gegc.quizmaker.features.attempt.audit.domain;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.*;

public interface ExecutionAuditRepository {
    Evidence append(Fact fact, Instant now);

    Optional<Evidence> evidence(UUID factId);

    Optional<Instant> lockRetention(UUID factId, Scope scope);

    Optional<Delivery> lockDue(UUID installationId, Instant now);

    Optional<Delivery> lockDelivery(UUID factId);

    void lease(UUID factId, UUID token, Instant until);

    void finish(Delivery delivery, DeliveryState state, Instant availableAt,
                Instant firstFailureAt, int failures, String manualOutcome);

    Optional<ManualReceipt> manualReceipt(UUID commandId, Scope scope);

    ManualReceipt enqueueManual(ManualReceipt receipt);

    Incident refreshIncident(UUID installationId, Instant now, Instant laggedSince);

    record Delivery(UUID factId, DeliveryState state, UUID token, UUID manualCommandId, Instant availableAt,
                    Instant firstFailureAt, int failures) { }

    record Incident(boolean open, boolean opened) { }
}
