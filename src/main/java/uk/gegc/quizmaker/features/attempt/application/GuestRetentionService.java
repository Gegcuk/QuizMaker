package uk.gegc.quizmaker.features.attempt.application;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Resource;

/** Internal A30 maintenance. An expired credential never supplies authority to run these commands. */
public interface GuestRetentionService {
    int POLICY_VERSION = 1;

    Preview preview(Scope scope, Kind kind, UUID after, int limit);
    Working remove(Command command);
    Replay replay(Scope scope, UUID restoreId, long expectedPosition);

    enum Kind {
        ENTRY, ACCESS, BINDING, SECURITY;
        public Duration period() { return Duration.ofDays(this == SECURITY ? 90 : 30); }
    }
    enum Event { INVITED, CONSUMED, CLOSED, EXCHANGED, ISSUED, FIRST_USE, ROTATED, WITHDRAWN }
    enum Outcome { APPLIED, PENDING, CONFLICT }
    enum Backup { PENDING }

    record Scope(UUID installationId, UUID organizationId, Resource resource) {
        @Override public String toString() { return "GuestScope[redacted]"; }
    }

    /** Source time is the captured expiry for bindings and the individual fact time for security. */
    record Source(Kind kind, UUID id, int version, Instant at, String digest) {
        @Override public String toString() { return "GuestSource[redacted]"; }
    }
    record Target(Source source, long protectionVersion) { }
    record Preview(List<Target> eligible, int pending, UUID next) {
        public Preview { eligible = List.copyOf(eligible); }
        @Override public String toString() { return "GuestPreview[redacted]"; }
    }
    record Command(UUID id, Scope scope, Target target) {
        @Override public String toString() { return "GuestRemoval[redacted]"; }
    }
    record Change(Command command, UUID actorId, int policyVersion, Instant removedAt) {
        @Override public String toString() { return "GuestChange[redacted]"; }
    }
    record Working(Outcome outcome, Instant removedAt, Instant backupDeadline, Backup backup) {
        public static Working applied(Instant at) {
            return new Working(Outcome.APPLIED, at, at.plus(Duration.ofDays(30)), Backup.PENDING);
        }
    }
    record Replay(Outcome outcome, long position, boolean complete, Working original) { }
}
