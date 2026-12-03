package uk.gegc.quizmaker.features.result.application;

import java.time.Instant;
import java.util.List;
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

    /**
     * Read the current committed score change for this recipient and result from the source,
     * including events the notice consumer has not seen. Stabilize the current version and
     * disclosure in the caller transaction. Empty means no currently eligible score; source
     * unavailability must fail the read. Never fall back to a historical message's version.
     */
    Optional<Fact> findLatestAuthorizedScore(UUID recipientId, UUID mailGroupId);

    /**
     * Read an ordered prefix of currently authorized, committed score changes in the version
     * interval, restricted to changes after this opt-in. Include changes not yet consumed.
     * Return at most limit facts and stabilize the read in the caller transaction. Absence
     * or temporary unavailability of required source evidence must not imply a complete prefix.
     */
    List<Fact> findAuthorizedScoreChanges(UUID recipientId, UUID mailGroupId, long afterVersion,
                                         long throughVersion, Instant enabledAfter, int limit);

    /**
     * Find a committed, applicable clarification for this exact unavailable-reason revocation,
     * also when its event is unconsumed. Stabilize its authorization in the caller transaction.
     * Empty means no authorized clarification; an unavailable source must fail the read.
     */
    Optional<Fact> findAuthorizedClarification(UUID recipientId, UUID certificateId, UUID originalEventId);

    /** Only currently allowed, authoritative contents. No email/contact information belongs here. */
    Optional<ResultNoticeService.Content> content(Fact fact);

    Optional<String> deliveryAddress(Fact fact);
}
