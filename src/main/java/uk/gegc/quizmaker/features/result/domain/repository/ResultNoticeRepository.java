package uk.gegc.quizmaker.features.result.domain.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.result.application.ResultNoticeService.Notice;

public interface ResultNoticeRepository {
    record Recipient(UUID userId, UUID attemptId, UUID quizId) {
        @Override public String toString() { return "ResultNoticeRecipient[redacted]"; }
    }

    Optional<Recipient> firstReleaseRecipient(UUID resultId);
    boolean processed(UUID eventId);
    void lockRecipient(UUID userId);
    void saveNotice(Recipient recipient, Notice notice, UUID clarifiedEventId);
    boolean hasClarification(UUID originalId, UUID recipientId, UUID certificateId);
    void acknowledge(UUID eventId);
    Optional<Notice> find(UUID eventId, UUID userId);
    void markRead(UUID eventId, UUID userId, Instant readAt);
}
