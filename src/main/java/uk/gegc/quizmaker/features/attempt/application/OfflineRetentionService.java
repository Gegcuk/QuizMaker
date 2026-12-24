package uk.gegc.quizmaker.features.attempt.application;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface OfflineRetentionService {
    int POLICY_VERSION = 1;

    Preview preview(Scope scope, UUID packageId, UUID afterEvent, int limit);
    Working remove(Command command);
    Replay replay(Scope scope, long expectedPosition);

    enum Action { EXPIRE_PAYLOAD, REVOKE, REMOVE_METADATA, REMOVE_SECURITY }
    enum Outcome { APPLIED, PENDING, CONFLICT }
    enum Backup { PENDING }

    record Scope(UUID installationId, UUID attemptId, UUID subjectId) {
        @Override public String toString() { return "OfflineRetentionScope[redacted]"; }
    }

    record Target(UUID packageId, int version, Action action, Instant sourceAt, UUID eventId) {
        @Override public String toString() { return "OfflineRetentionTarget[redacted]"; }
    }

    record Command(UUID id, Scope scope, Target target) {
        @Override public String toString() { return "OfflineRetentionCommand[redacted]"; }
    }

    record Change(Command command, UUID actorId, int policyVersion, Instant removedAt) {
        @Override public String toString() { return "OfflineRetentionChange[redacted]"; }
    }

    record Preview(List<Target> eligible, int pending, UUID nextEvent) {
        public Preview { eligible = List.copyOf(eligible); }
        @Override public String toString() { return "OfflineRetentionPreview[redacted]"; }
    }

    record Working(Outcome outcome, Instant removedAt, Instant backupDeadline, Backup backup) {
        public static Working applied(Instant removedAt) {
            return new Working(Outcome.APPLIED, removedAt, removedAt.plus(Duration.ofDays(30)), Backup.PENDING);
        }

        public static Working unsuccessful(Outcome outcome) {
            return new Working(outcome, null, null, null);
        }
    }

    record Replay(Outcome outcome, long position, boolean complete, Working original) { }
}
