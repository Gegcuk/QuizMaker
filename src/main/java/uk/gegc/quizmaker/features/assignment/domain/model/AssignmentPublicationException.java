package uk.gegc.quizmaker.features.assignment.domain.model;

import java.time.OffsetDateTime;

/** Bounded internal failure vocabulary; never retain source or SQL diagnostics. */
public final class AssignmentPublicationException extends RuntimeException {
    public enum Reason { INVALID_INPUT, UNAUTHENTICATED, UNAVAILABLE, FORBIDDEN, STALE, CONFLICT, INVALID_REFERENCE, CORRUPT,
        UNSUPPORTED_TRANSACTION, PERSISTENCE_UNAVAILABLE, INVALID_FORMAL_POLICY, CAPACITY_FIXED, CAPACITY_UNAVAILABLE }
    public enum FormalFinding {
        RELEASE_RULE_REQUIRED, CONFLICTING_RELEASE_RULES, INVALID_RELEASE_RULE, RELEASE_BEFORE_EXAM_CLOSE,
        INVALID_EXAM_BANK, ATTEMPT_POLICY_FIXED, MANUAL_RELEASE_REQUIRES_ORGANIZATION
    }
    private final Reason reason;
    private final FormalFinding finding;
    private final OffsetDateTime earliestReleaseAt;
    private final String examTimeZone;

    public AssignmentPublicationException(Reason reason) { this(reason, null, null, null); }
    public AssignmentPublicationException(FormalFinding finding) { this(Reason.INVALID_FORMAL_POLICY, finding, null, null); }
    public AssignmentPublicationException(OffsetDateTime earliestReleaseAt, String examTimeZone) {
        this(Reason.INVALID_FORMAL_POLICY, FormalFinding.RELEASE_BEFORE_EXAM_CLOSE, earliestReleaseAt, examTimeZone);
    }
    private AssignmentPublicationException(Reason reason, FormalFinding finding, OffsetDateTime earliestReleaseAt, String examTimeZone) {
        super("Assignment publication rejected: " + reason);
        this.reason = reason;
        this.finding = finding;
        this.earliestReleaseAt = earliestReleaseAt;
        this.examTimeZone = examTimeZone;
    }
    public Reason reason() { return reason; }
    public FormalFinding finding() { return finding; }
    public OffsetDateTime earliestReleaseAt() { return earliestReleaseAt; }
    public String examTimeZone() { return examTimeZone; }
    public AssignmentPublicationException sanitized() {
        return new AssignmentPublicationException(reason, finding, earliestReleaseAt, examTimeZone);
    }
    public static void require(boolean condition, Reason reason) { if (!condition) throw new AssignmentPublicationException(reason); }
}
