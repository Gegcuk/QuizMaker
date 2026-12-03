package uk.gegc.quizmaker.features.result.application;

import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNotificationEvent;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeRepository.Recipient;

/**
 * Optional authoritative source adapter. Implementations resolve committed source events and current
 * recipient access from their own facts. No correction or certificate source is registered initially.
 */
public interface ResultNoticeEventFacts {
    record Fact(ResultNotificationEvent event, Recipient recipient, UUID mailGroupId, UUID clarifiedEventId) {
        @Override public String toString() { return "ResultNoticeFact[kind=" + event.kind() + "]"; }
    }

    Optional<Fact> findAuthorized(UUID eventId);

    /** Only currently allowed, authoritative contents. No email/contact information belongs here. */
    Optional<ResultNoticeService.Content> content(Fact fact);

    Optional<String> deliveryAddress(Fact fact);
}
