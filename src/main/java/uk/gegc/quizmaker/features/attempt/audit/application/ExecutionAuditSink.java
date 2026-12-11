package uk.gegc.quizmaker.features.attempt.audit.application;

import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.Evidence;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.ExportResult;

public interface ExecutionAuditSink {
    UUID installationId();

    /** Deliver outside a database transaction. The receiver deduplicates on fact ID, including unknown outcomes. */
    ExportResult deliver(Evidence evidence);
}
