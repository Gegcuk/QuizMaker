package uk.gegc.quizmaker.features.attempt.audit.application;

import java.util.function.Supplier;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.Evidence;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.Fact;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit.Operation;

public interface ExecutionAuditService {
    /** Joins the existing writable execution transaction. Evidence is provisional until it commits. */
    Evidence record(Fact fact);

    /** The reader enforces ordinary access. Only a successful read can produce its evidence. */
    <T> T read(Operation operation, Supplier<T> authorizedRead, Supplier<Fact> resolvedEvidence);

    /** A mandatory read whose projection and evidence are resolved together under the same grants. */
    <T> T read(Operation operation, Supplier<AuditedRead<T>> authorizedRead);

    record AuditedRead<T>(T projection, Fact evidence) {
        @Override public String toString() { return "AuditedRead[redacted]"; }
    }
}
