package uk.gegc.quizmaker.features.result.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Internal selection evidence. Source access and participant disclosure are separate contracts. */
public final class ResultSelection {
    private ResultSelection() { }

    public enum Reason { INVALID_INPUT, NOT_READY, UNSUPPORTED, CONFLICT, CORRUPT, BUSY, UNAVAILABLE }
    public enum ContextKind { PUBLICATION, ASSIGNMENT }
    public enum Disposition { RELEASED, TECHNICALLY_INVALID, INVALID }
    public enum SelectionKind { NONE, BEST_VALID, RISK_RESULT, RESTORED, UNRESOLVED }

    public static final class Failure extends RuntimeException {
        private final Reason reason;

        public Failure(Reason reason) {
            super("Result selection: " + reason);
            this.reason = reason;
        }

        public Reason reason() { return reason; }
    }

    public record ScopeKey(UUID subjectId, UUID revisionId, ContextKind contextKind, UUID contextId,
                           long contextVersion, String policyHash, String formKey) {
        @Override public String toString() { return "ResultSelectionScope"; }
    }

    public record Location(UUID scopeId, ScopeKey scope, UUID resultId) {
        @Override public String toString() { return "ResultSelectionLocation"; }
    }

    public record Reference(UUID resultId, long version, int basisPoints) {
        @Override public String toString() { return "SelectedResultReference"; }
    }

    public record View(Reference latest, Reference best, Reference selected, SelectionKind selectionKind) {
        @Override public String toString() { return "ResultSelectionView"; }
    }

    public record SelectedVersion(UUID resultId, long version) {
        public static SelectedVersion from(Reference result) {
            return result == null ? null : new SelectedVersion(result.resultId(), result.version());
        }

        @Override public String toString() { return "SelectedResultVersion[redacted]"; }
    }

    public record CorrectionEffect(UUID scopeId, SelectedVersion before, SelectedVersion after) {
        public boolean changedSelection() { return !Objects.equals(before, after); }

        @Override public String toString() { return "ResultCorrectionEffect[redacted]"; }
    }

    /** Full authoritative version. A duplicate event id requires the exact same version and facts. */
    public record Version(UUID eventId, UUID resultId, long number, Disposition disposition, Integer basisPoints) {
        public Version {
            require(eventId != null && resultId != null && number > 0 && disposition != null, Reason.INVALID_INPUT);
            require(disposition == Disposition.RELEASED
                            ? basisPoints != null && basisPoints >= 0 && basisPoints <= 10_000
                            : basisPoints == null && number > 1,
                    Reason.INVALID_INPUT);
        }

        @Override public String toString() { return "ResultSelectionVersion"; }
    }

    /** Input from the trusted start owner after it validates policy and explicit pre-start consent. */
    public record RiskConsent(UUID id, UUID attemptId, UUID policySnapshotId, Instant acceptedAt, Instant deadline,
                              UUID predecessorId, long predecessorVersion) {
        public RiskConsent {
            require(id != null && attemptId != null && policySnapshotId != null && predecessorId != null
                    && predecessorVersion > 0 && microsecond(acceptedAt) && microsecond(deadline)
                    && acceptedAt.isBefore(deadline), Reason.INVALID_INPUT);
        }

        @Override public String toString() { return "ResultSelectionRiskConsent"; }
    }

    private static boolean microsecond(Instant value) {
        return value != null && value.getNano() % 1000 == 0;
    }

    public static void require(boolean condition, Reason reason) {
        if (!condition) throw new Failure(reason);
    }
}
