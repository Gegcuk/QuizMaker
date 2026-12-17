package uk.gegc.quizmaker.features.result.application;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNotificationEvent.Kind;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNotificationEvents.Total;

/** Internal application boundary. Participant operations derive identity from the current principal. */
public interface ResultNoticeService {
    enum Receipt { CREATED, ALREADY_PROCESSED, INELIGIBLE, DEFERRED, SOURCE_UNAVAILABLE, INVALID_EVIDENCE, UNAVAILABLE }

    /** Resolves source identity server-side. DEFERRED commits a prefix without acknowledging the requested event. */
    Receipt consume(UUID eventId);

    /** Outside any caller transaction. Each item commits independently. A cursor continues this pass only. */
    Batch consumePage(UUID after, int limit);

    Optional<Notice> read(UUID eventId);
    Optional<Notice> markRead(UUID eventId);

    record Batch(List<Receipt> receipts, UUID nextCursor) {
        public Batch { receipts = List.copyOf(receipts); }
    }

    record Notice(UUID eventId, UUID attemptId, UUID targetId, Kind kind, Instant occurredAt, Instant readAt,
                  Content content) {
        public Notice(UUID eventId, UUID attemptId, UUID targetId, Kind kind, Instant occurredAt, Instant readAt) {
            this(eventId, attemptId, targetId, kind, occurredAt, readAt, null);
        }

        public Notice withContent(Content content) {
            return new Notice(eventId, attemptId, targetId, kind, occurredAt, readAt, content);
        }

        @Override public String toString() { return "ResultNotice[kind=" + kind + "]"; }
    }
    record Content(URI resultLink, Total score, String participantReason) {
        public Content forEvent(Kind kind) {
            String reason = switch (kind) {
                case CERTIFICATE_REVOKED -> participantReason == null
                        ? "Причина отзыва сейчас недоступна" : participantReason;
                case CERTIFICATE_REASON_CLARIFIED -> participantReason;
                default -> null;
            };
            return new Content(resultLink, kind == Kind.TOTAL_SCORE_CHANGED ? score : null, reason);
        }
        @Override public String toString() { return "ResultNoticeContent[redacted]"; }
    }
}
