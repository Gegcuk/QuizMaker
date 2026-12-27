package uk.gegc.quizmaker.features.assignment.application;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Internal only. One working command retires an entire grant chain, including its receipts and links. */
public interface AccommodationRetentionService {
    int POLICY_VERSION = 1;
    Duration RETENTION = Duration.ofDays(90);

    Preview preview(Scope scope, UUID publicationId, UUID afterGrant, int limit);
    Working remove(Command command);
    Replay replay(Scope scope, UUID restoreId, long expectedPosition);

    enum Outcome { APPLIED, PENDING, CONFLICT }
    enum Backup { PENDING }

    record Scope(UUID installationId, UUID organizationId, UUID assignmentId) {
        @Override public String toString() { return "AccommodationScope[redacted]"; }
    }
    /** linkDigest binds every immutable grant version (including the learner) and its ordered attempt links. */
    record Target(UUID publicationId, UUID grantId, long version, long headVersion, long protectionVersion,
                  Instant close, long links, String linkDigest) {
        @Override public String toString() { return "AccommodationTarget[redacted]"; }
    }
    record Preview(List<Target> eligible, int pending, UUID nextGrant) {
        public Preview { eligible = List.copyOf(eligible); }
        @Override public String toString() { return "AccommodationPreview[redacted]"; }
    }
    record Command(UUID id, Scope scope, Target target) {
        @Override public String toString() { return "AccommodationRemoval[redacted]"; }
    }
    record Change(Command command, UUID actorId, int policyVersion, Instant removedAt) {
        @Override public String toString() { return "AccommodationChange[redacted]"; }
    }
    record Working(Outcome outcome, Instant removedAt, Instant backupDeadline, Backup backup) {
        public static Working applied(Instant at) {
            return new Working(Outcome.APPLIED, at, at.plus(Duration.ofDays(30)), Backup.PENDING);
        }
    }
    record Replay(Outcome outcome, long position, boolean complete, Working original) { }
}
