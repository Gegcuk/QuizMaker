package uk.gegc.quizmaker.features.result.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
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
import static uk.gegc.quizmaker.features.result.domain.model.notification.ResultEventException.Reason.UNAVAILABLE;

@Component
public class ResultNoticeIntake {
    private static final int SCORE_PAGE_SIZE = 64;

    private final ResultNoticeRepository notices;
    private final ResultNoticeMailRepository mail;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final ResultNoticeRetentionGuard retention;

    public ResultNoticeIntake(ResultNoticeRepository notices, ResultNoticeMailRepository mail, Clock clock,
                              MeterRegistry metrics, ResultNoticeRetentionGuard retention) {
        this.notices = notices;
        this.mail = mail;
        this.clock = clock;
        this.metrics = metrics;
        this.retention = retention;
    }

    void lockChannel(Kind kind, Recipient recipient) {
        var channel = mailChannel(kind);
        if (channel != null) mail.lockHandoff(recipient.userId(), channel);
    }

    /** Apply earlier score changes before the requested one when a delivery stream exists. */
    Receipt storeScoreThrough(ResultNoticeEventFacts.Fact target, ResultNoticeEventFacts source) {
        var event = target.event();
        var recipient = target.recipient();
        ResultEventException.require(event.kind() == Kind.TOTAL_SCORE_CHANGED && target.mailGroupId() != null, CORRUPT);
        notices.lockRecipient(recipient.userId());
        if (!retention.deliveryAvailable(recipient.userId(), event.id())) return Receipt.INELIGIBLE;
        if (notices.processed(event.id())) return Receipt.ALREADY_PROCESSED;
        var enabled = mail.enabledSince(recipient.userId(), Channel.SCORE);
        var previous = mail.latest(recipient.userId(), Channel.SCORE, target.mailGroupId());
        long through = event.source().version();
        if (enabled.isEmpty() || !event.occurredAt().isAfter(enabled.get())
                || previous.isEmpty() || previous.get().sourceVersion() >= through) {
            return store(event, recipient, target);
        }

        long after = previous.get().sourceVersion();
        var facts = source.findAuthorizedScoreChanges(recipient.userId(), target.mailGroupId(), after,
                through, enabled.get(), SCORE_PAGE_SIZE);
        ResultEventException.require(facts.size() <= SCORE_PAGE_SIZE, CORRUPT);
        for (var fact : facts) {
            var change = fact.event();
            long version = change.source().version();
            ResultEventException.require(change.kind() == Kind.TOTAL_SCORE_CHANGED
                    && recipient.equals(fact.recipient()) && target.mailGroupId().equals(fact.mailGroupId())
                    && version > after && version <= through && change.occurredAt().isAfter(enabled.get()), CORRUPT);
            if (version == through) {
                ResultEventException.require(change.id().equals(event.id()), CORRUPT);
                return store(change, recipient, fact);
            }
            store(change, recipient, fact);
            after = version;
        }
        // A full prefix can advance the durable delivery without permitting a provider call.
        // A short prefix missing its requested end is an incomplete source read.
        ResultEventException.require(facts.size() == SCORE_PAGE_SIZE, UNAVAILABLE);
        long processedThrough = after;
        ResultEventException.require(mail.latest(recipient.userId(), Channel.SCORE, target.mailGroupId())
                .filter(mailItem -> mailItem.sourceVersion() >= processedThrough).isPresent(), UNAVAILABLE);
        return Receipt.DEFERRED;
    }

    /** Caller owns the channel lock for email-bearing events; writes join its current transaction. */
    Receipt store(ResultNotificationEvent event, Recipient recipient, ResultNoticeEventFacts.Fact fact) {
        Channel channel = mailChannel(event.kind());
        notices.lockRecipient(recipient.userId());
        boolean available = channel == null ? retention.available(recipient.userId(), event.id())
                : retention.deliveryAvailable(recipient.userId(), event.id());
        if (!available) return Receipt.INELIGIBLE;
        if (notices.processed(event.id())) return Receipt.ALREADY_PROCESSED;
        notices.saveNotice(recipient, new Notice(event.id(), recipient.attemptId(), event.targetId(),
                event.kind(), event.occurredAt(), null), fact == null ? null : fact.clarifiedEventId());
        if (channel != null) queueMail(fact, channel);
        notices.acknowledge(event.id());
        recordOutcome(Receipt.CREATED);
        return Receipt.CREATED;
    }

    void recordOutcome(Receipt receipt) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                try {
                    metrics.counter("quizmaker.result.notice.consume", "outcome",
                            receipt.name().toLowerCase(Locale.ROOT)).increment();
                } catch (RuntimeException ignored) { /* Metrics cannot alter processing. */ }
            }
        });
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
