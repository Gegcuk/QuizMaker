package uk.gegc.quizmaker.features.result.application.impl;

import java.time.Clock;
import java.time.Instant;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.result.application.ResultNoticeEventFacts;
import uk.gegc.quizmaker.features.result.application.ResultNoticeService.Notice;
import uk.gegc.quizmaker.features.result.application.ResultNoticeService.Receipt;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultEventException;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.Channel;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.State;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNotificationEvent;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNotificationEvent.Kind;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeMailRepository;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeRepository;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeRepository.Recipient;

import static uk.gegc.quizmaker.features.result.domain.model.notification.ResultEventException.Reason.CORRUPT;

@Component
public class ResultNoticeIntake {
    private final ResultNoticeRepository notices;
    private final ResultNoticeMailRepository mail;
    private final Clock clock;

    public ResultNoticeIntake(ResultNoticeRepository notices, ResultNoticeMailRepository mail, Clock clock) {
        this.notices = notices;
        this.mail = mail;
        this.clock = clock;
    }

    void lockChannel(Kind kind, Recipient recipient) {
        var channel = mailChannel(kind);
        if (channel != null) mail.lockHandoff(recipient.userId(), channel);
    }

    /** Caller owns the channel lock for email-bearing events; writes join its current transaction. */
    Receipt store(ResultNotificationEvent event, Recipient recipient, ResultNoticeEventFacts.Fact fact) {
        Channel channel = mailChannel(event.kind());
        notices.lockRecipient(recipient.userId());
        if (notices.processed(event.id())) return Receipt.ALREADY_PROCESSED;
        notices.saveNotice(recipient, new Notice(event.id(), recipient.attemptId(), event.targetId(),
                event.kind(), event.occurredAt(), null), fact == null ? null : fact.clarifiedEventId());
        if (channel != null) queueMail(fact, channel);
        notices.acknowledge(event.id());
        return Receipt.CREATED;
    }

    private static Channel mailChannel(Kind kind) {
        return switch (kind) {
            case TOTAL_SCORE_CHANGED -> Channel.SCORE;
            case CERTIFICATE_REVOKED, CERTIFICATE_REASON_CLARIFIED -> Channel.CERTIFICATE;
            default -> null;
        };
    }

    private void queueMail(ResultNoticeEventFacts.Fact fact, Channel channel) {
        var event = fact.event();
        var recipient = fact.recipient().userId();
        if (event.kind() == Kind.CERTIFICATE_REVOKED
                && notices.hasClarification(event.id(), recipient, event.targetId())) return;
        var enabled = mail.enabledSince(recipient, channel);
        if (enabled.isEmpty() || !event.occurredAt().isAfter(enabled.get())) return;
        ResultEventException.require(fact.mailGroupId() != null, CORRUPT);
        var now = clock.instant();
        var intent = ResultNoticeMail.pending(event.id(), recipient, fact.mailGroupId(), channel,
                event.occurredAt(), event.source().version(), now);
        if (channel == Channel.SCORE) {
            var previous = mail.latest(recipient, channel, fact.mailGroupId());
            if (previous.isPresent() && !queueNewScore(previous.get(), intent, now)) return;
        } else if (fact.clarifiedEventId() != null) {
            // A claimed original may already have reached the provider. Suppress future retries
            // while retaining its handoff identity until acceptance can be reconciled.
            mail.find(fact.clarifiedEventId()).filter(original -> original.recipientId().equals(recipient)
                    && original.channel() == channel && original.groupId().equals(fact.mailGroupId()))
                    .ifPresent(original -> mail.update(original.cancel(now)));
        }
        mail.insert(intent);
    }

    private boolean queueNewScore(ResultNoticeMail previous, ResultNoticeMail intent, Instant now) {
        if (!intent.newerThan(previous)) return false;
        boolean reservedAutomatically = previous.state() == State.CLAIMED && mail.manualActor(previous.id()).isEmpty();
        if (previous.suppressed() || !(previous.state() == State.PENDING || reservedAutomatically)) return true;
        if (previous.expired(intent.eventAt())) {
            if (reservedAutomatically) mail.recordOutcome(previous.claimId(), State.EXHAUSTED.name(), now);
            mail.update(previous.exhaust(now));
            return true;
        }

        // Keep the delivery's cadence and deadline. Its old claim remains associated with the
        // old event and ended before handoff; a fresh reservation will own the new event.
        if (reservedAutomatically) mail.recordOutcome(previous.claimId(), State.CANCELLED.name(), now);
        mail.update(previous.consolidate(intent));
        return false;
    }
}
