package uk.gegc.quizmaker.features.live.application;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import uk.gegc.quizmaker.features.live.domain.repository.LiveEventRetentionRepository.Candidate;

/** Internal, online only. The server rechecks every preview target and every receipt. */
public interface LiveRetentionService {
    int VERSION = 1;
    Preview preview(Scope scope, Kind kind, UUID after, int limit);
    Working remove(Command command);
    Replay replay(Scope scope, UUID restoreId, long expectedPosition);

    /** Called only by the event sweep, under its session, stream and event locks. */
    boolean expire(Candidate candidate);

    enum Kind { EVENT, MEMBER, ROUNDS }
    enum Purpose { RAW, PERSONAL, FORMAL, UNKNOWN }
    enum Outcome { APPLIED, PENDING, CONFLICT }
    enum Backup { PENDING }

    record Scope(UUID installationId, UUID organizationId, UUID sessionId) {
        @Override public String toString() { return "LiveScope[redacted]"; }
    }
    record Source(Kind kind, UUID id, long version, Instant at, String digest) {
        @Override public String toString() { return "LiveSource[redacted]"; }
    }
    record Target(Source source, Purpose purpose, long controlVersion) { }
    record Preview(List<Target> eligible, int pending, UUID next) {
        public Preview { eligible = List.copyOf(eligible); }
        @Override public String toString() { return "LivePreview[redacted]"; }
    }
    record Command(UUID id, Scope scope, Target target) {
        @Override public String toString() { return "LiveRemoval[redacted]"; }
    }
    record Change(Command command, UUID actorId, int policyVersion, Instant removedAt) {
        @Override public String toString() { return "LiveChange[redacted]"; }
    }
    record Working(Outcome outcome, Instant removedAt, Instant backupDeadline, Backup backup) {
        public static Working applied(Instant at) {
            return new Working(Outcome.APPLIED, at, at.plus(Duration.ofDays(30)), Backup.PENDING);
        }
    }
    record Replay(Outcome outcome, long position, boolean complete, Working original) { }

    final class Failure extends RuntimeException {
        public enum Reason { DENIED, UNAVAILABLE }
        public Failure(Reason reason) { super(reason.name()); }
    }
}
