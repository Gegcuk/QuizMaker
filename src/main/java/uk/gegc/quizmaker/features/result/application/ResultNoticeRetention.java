package uk.gegc.quizmaker.features.result.application;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public interface ResultNoticeRetention {
    Page preview(Scope scope, UUID afterDelivery, int limit);
    boolean eligible(Scope scope, Target target);
    Outcome remove(Command command);
    CancellationPage closeSuppressed(Command removal, UUID afterDelivery, int limit);
    boolean replay(Scope scope, UUID restoreId, int limit);
    Progress progress(Command command);

    enum Kind { CLAIM_DETAIL, MAIL_DETAIL, NOTICE, RECIPIENT }
    enum Outcome { APPLIED, PENDING, CONFLICT }
    enum Stage { COMPLETE, PENDING, NOT_APPLICABLE }

    record Scope(UUID installation, UUID organization, UUID recipient) {
        public Scope {
            Objects.requireNonNull(installation);
            Objects.requireNonNull(recipient);
        }
        @Override public String toString() { return "ResultNoticeRetentionScope[redacted]"; }
    }

    /**
     * Exact stored identity. For diagnostics the reference is the parent delivery or its event,
     * with the delivery's source version and completion time. For an in-app notice it is the
     * related result/certificate and occurrence time. Timestamps use the stored microsecond
     * precision. A recipient uses its immutable account ID.
     */
    record Target(Kind kind, UUID id, UUID reference, long version, Instant at) {
        public Target {
            Objects.requireNonNull(kind);
            Objects.requireNonNull(id);
            Objects.requireNonNull(reference);
            if (version < 1 || (kind == Kind.RECIPIENT) != (at == null)
                    || (kind == Kind.RECIPIENT && (!id.equals(reference) || version != 1))
                    || (kind == Kind.NOTICE && version != 1)
                    || (at != null && at.getNano() % 1_000 != 0)) {
                throw new IllegalArgumentException("Invalid notification retention target");
            }
        }
        public boolean diagnostic() { return kind == Kind.CLAIM_DETAIL || kind == Kind.MAIL_DETAIL; }
        @Override public String toString() { return "ResultNoticeRetentionTarget[" + kind + "]"; }
    }

    record Command(UUID id, Scope scope, Target target) {
        public Command {
            Objects.requireNonNull(id);
            Objects.requireNonNull(scope);
            Objects.requireNonNull(target);
        }
        @Override public String toString() { return "ResultNoticeRetentionCommand[redacted]"; }
    }

    record Change(Command command, Instant erasedAt) {
        public Change {
            Objects.requireNonNull(command);
            Objects.requireNonNull(erasedAt);
            if (erasedAt.getNano() % 1_000 != 0) throw new IllegalArgumentException("Invalid notification erasure time");
        }
        @Override public String toString() { return "ResultNoticeRetentionChange[redacted]"; }
    }

    record Page(List<Target> eligible, UUID nextDelivery) {
        public Page { eligible = List.copyOf(eligible); }
        @Override public String toString() { return "ResultNoticeRetentionPage[redacted]"; }
    }

    record CancellationPage(int cancelled, UUID nextDelivery) {
        @Override public String toString() { return "ResultNoticeCancellationPage[redacted]"; }
    }

    record Progress(Stage working, Stage replay, Stage backup, Instant erasedAt, Instant backupDeadline) { }
}
