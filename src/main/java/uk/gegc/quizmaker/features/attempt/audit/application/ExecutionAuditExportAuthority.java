package uk.gegc.quizmaker.features.attempt.audit.application;

import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.Scope;

public interface ExecutionAuditExportAuthority {
    /**
     * Resolves the current platform operator and their dedicated manual export grant for the
     * exact scope from trusted state. Retain that authority until the command transaction commits.
     */
    Optional<UUID> authorizeManualExport(Scope scope);
}
