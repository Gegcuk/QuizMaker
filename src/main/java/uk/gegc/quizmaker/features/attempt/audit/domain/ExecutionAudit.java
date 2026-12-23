package uk.gegc.quizmaker.features.attempt.audit.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

public final class ExecutionAudit {
    private ExecutionAudit() { }

    public enum Operation {
        OWN_RESULT_READ(false), AGGREGATE_READ(false), PUBLIC_VERIFICATION(false),
        PERSONAL_RESULT_READ(true), REPORT_EXPORT(true), PROTECTED_INVESTIGATION(true),
        RELEASE_RESULT(true), CORRECT_GRADE(true), CHANGE_ACCOMMODATION(true),
        CHANGE_PRESET(true), REPAIR_EXECUTION(true), ENFORCE_RETENTION(true),
        RESTRICT_MATERIAL(true), REVOKE_ASSIGNMENT(true), CANCEL_ASSIGNMENT(true),
        RESUME_ASSIGNMENT_CANCELLATION(true), CANCEL_ATTEMPT(true),
        CHANGE_ASSIGNMENT_ACCESS(true), TRANSFER_ASSIGNMENT(true),
        EXTEND_ASSIGNMENT_DEADLINE(true), EXTEND_ATTEMPT_TIME(true),
        GRANT_EXAM_ATTEMPTS(true), RESTORE_EXAM_ATTEMPT(true);

        private final boolean required;

        Operation(boolean required) {
            this.required = required;
        }

        public boolean requiresEvidence() {
            return required;
        }

        public boolean isRead() {
            return switch (this) {
                case OWN_RESULT_READ, AGGREGATE_READ, PUBLIC_VERIFICATION,
                        PERSONAL_RESULT_READ, REPORT_EXPORT, PROTECTED_INVESTIGATION -> true;
                default -> false;
            };
        }
    }

    public enum Purpose { RESULT_ADMINISTRATION, REPORTING, DISPUTE, OPERATIONS, GOVERNANCE }
    public enum Resource { ATTEMPT, ASSIGNMENT, RESULT, REPORT, PRESET, ACCOMMODATION, MATERIAL, NOTIFICATION, LEARNING }
    public enum Outcome { ACCESSED, APPLIED }
    public enum ExportResult { DELIVERED, TEMPORARY_FAILURE, UNEXPORTABLE }
    public enum DeliveryState { PENDING, EXHAUSTED, QUARANTINED, DELIVERED, MANUAL, SOURCE_EXPIRED }

    public record Scope(UUID installationId, UUID organizationId) {
        public Scope {
            Objects.requireNonNull(installationId);
        }
    }

    /** Resolved by an authorized in-process caller. The retention boundary comes from its source policy. */
    public record Fact(UUID id, Scope scope, UUID actorId, Purpose purpose, Resource resource, UUID resourceId,
                       Operation operation, Outcome outcome, UUID correlationId, int policyVersion,
                       Instant retainedUntil) {
        public Fact {
            Objects.requireNonNull(id);
            Objects.requireNonNull(scope);
            Objects.requireNonNull(actorId);
            Objects.requireNonNull(purpose);
            Objects.requireNonNull(resource);
            Objects.requireNonNull(resourceId);
            Objects.requireNonNull(operation);
            Objects.requireNonNull(outcome);
            Objects.requireNonNull(correlationId);
            retainedUntil = Objects.requireNonNull(retainedUntil).truncatedTo(ChronoUnit.MICROS);
            if (!operation.requiresEvidence() || policyVersion < 1
                    || (operation.isRead() && outcome != Outcome.ACCESSED)
                    || (!operation.isRead() && outcome != Outcome.APPLIED)) {
                throw new IllegalArgumentException("Invalid execution audit fact");
            }
        }
    }

    public record Evidence(Fact fact, Instant recordedAt) { }
    public record ManualExport(UUID commandId, UUID factId, Scope scope) {
        public ManualExport {
            Objects.requireNonNull(commandId);
            Objects.requireNonNull(factId);
            Objects.requireNonNull(scope);
        }
    }

    public record ExportStatus(DeliveryState state, Instant nextAttemptAt) { }

    public record ManualReceipt(ManualExport request, UUID operatorId, Instant requestedAt) { }
}
