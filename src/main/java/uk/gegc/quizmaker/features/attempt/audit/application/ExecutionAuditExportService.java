package uk.gegc.quizmaker.features.attempt.audit.application;

import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.ExportStatus;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.Scope;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.ManualExport;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.ManualReceipt;

public interface ExecutionAuditExportService {
    /** Only the configured destination receives evidence. Each poll performs bounded work. */
    void poll();

    /** Observe an overdue destination even when a sender is waiting on external I/O. */
    void monitorLag();

    ExportStatus status(UUID factId, Scope scope);

    ManualReceipt requestManualExport(ManualExport request);
}
