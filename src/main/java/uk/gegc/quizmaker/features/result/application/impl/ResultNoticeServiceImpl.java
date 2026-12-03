package uk.gegc.quizmaker.features.result.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.time.Clock;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.Execution;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptAccessRepository;
import uk.gegc.quizmaker.features.quiz.application.QuizPracticeSourceService;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.features.result.application.ResultNoticeService;
import uk.gegc.quizmaker.features.result.application.ResultNoticeEventFacts;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.Channel;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.State;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeMailRepository;
import uk.gegc.quizmaker.features.result.application.ResultNotificationEventReader;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultEventException;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNotificationEvent;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNotificationEvent.Kind;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeRepository;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeRepository.Recipient;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.shared.security.AppPermissionEvaluator;

import static uk.gegc.quizmaker.features.result.domain.model.notification.ResultEventException.Reason.*;

@Service
public class ResultNoticeServiceImpl implements ResultNoticeService {
    private final ResultNotificationEventReader events;
    private final ResultNoticeRepository notices;
    private final AttemptAccessRepository attempts;
    private final QuizPracticeSourceService quizzes;
    private final AppPermissionEvaluator principal;
    private final Optional<ResultNoticeEventFacts> additionalSource;
    private final ResultNoticeMailRepository mail;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final PlatformTransactionManager transactions;
    private final TransactionTemplate tx;

    public ResultNoticeServiceImpl(ResultNotificationEventReader events, ResultNoticeRepository notices,
            AttemptAccessRepository attempts, QuizPracticeSourceService quizzes, AppPermissionEvaluator principal,
            Clock clock, MeterRegistry metrics, PlatformTransactionManager transactions,
            Optional<ResultNoticeEventFacts> additionalSource, ResultNoticeMailRepository mail) {
        this.events = events;
        this.notices = notices;
        this.attempts = attempts;
        this.quizzes = quizzes;
        this.principal = principal;
        this.additionalSource = additionalSource;
        this.mail = mail;
        this.clock = clock;
        this.metrics = metrics;
        this.transactions = transactions;
        this.tx = AttemptTransactions.readCommitted(transactions);
    }

    @Override public Receipt consume(UUID eventId) {
        ResultEventException.require(eventId != null, INVALID_INPUT);
        return inTransaction(() -> events.find(eventId).map(this::consumeOpening)
                .orElseGet(() -> additionalSource.flatMap(source -> source.findAuthorized(eventId))
                        .map(fact -> consumeAdditional(eventId, fact)).orElse(Receipt.SOURCE_UNAVAILABLE)));
    }

    @Override public Batch consumePage(UUID after, int limit) {
        var page = events.scan(after, limit);
        return new Batch(page.events().stream().map(item -> consume(item.id())).toList(), page.nextCursor());
    }

    private Receipt consumeOpening(ResultNotificationEvent event) {
        var recipient = notices.firstReleaseRecipient(event.targetId()).orElseThrow(() -> new ResultEventException(CORRUPT));
        if (!eligible(recipient)) return Receipt.INELIGIBLE;
        return save(event, recipient, null);
    }

    private Receipt consumeAdditional(UUID eventId, ResultNoticeEventFacts.Fact fact) {
        ResultEventException.require(fact.event().id().equals(eventId) && fact.event().kind() != Kind.RESULT_OPENED
                && ((fact.event().kind() == Kind.CERTIFICATE_REASON_CLARIFIED) == (fact.clarifiedEventId() != null)), CORRUPT);
        return save(fact.event(), fact.recipient(), fact);
    }

    private Receipt save(ResultNotificationEvent event, Recipient recipient, ResultNoticeEventFacts.Fact fact) {
        notices.lockRecipient(recipient.userId());
        if (notices.processed(event.id())) return Receipt.ALREADY_PROCESSED;
        notices.saveNotice(recipient, new Notice(event.id(), recipient.attemptId(), event.targetId(),
                event.kind(), event.occurredAt(), null), fact == null ? null : fact.clarifiedEventId());
        if (fact != null) queueMail(fact);
        notices.acknowledge(event.id());
        return Receipt.CREATED;
    }

    private void queueMail(ResultNoticeEventFacts.Fact fact) {
        var event = fact.event();
        var recipient = fact.recipient().userId();
        Channel channel = switch (event.kind()) {
            case TOTAL_SCORE_CHANGED -> Channel.SCORE;
            case CERTIFICATE_REVOKED, CERTIFICATE_REASON_CLARIFIED -> Channel.CERTIFICATE;
            default -> null;
        };
        if (channel == null) return;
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
            if (previous.isPresent()) {
                if (!intent.newerThan(previous.get())) return;
                if (previous.get().state() == State.PENDING) {
                    if (!previous.get().expired(event.occurredAt())) {
                        mail.update(previous.get().consolidate(intent));
                        return;
                    }
                    mail.update(previous.get().exhaust(now));
                }
            }
        } else if (fact.clarifiedEventId() != null) {
            // A claimed original may already have reached the provider. Suppress future retries
            // while retaining its handoff identity until acceptance can be reconciled.
            mail.find(fact.clarifiedEventId()).filter(original -> original.recipientId().equals(recipient)
                    && original.channel() == channel && original.groupId().equals(fact.mailGroupId()))
                    .ifPresent(original -> mail.update(original.cancel(now)));
        }
        mail.insert(intent);
    }

    @Override public Optional<Notice> read(UUID eventId) {
        return withOwnNotice(eventId, false);
    }

    @Override public Optional<Notice> markRead(UUID eventId) {
        return withOwnNotice(eventId, true);
    }

    private Optional<Notice> withOwnNotice(UUID eventId, boolean markRead) {
        ResultEventException.require(eventId != null, INVALID_INPUT);
        return inTransaction(() -> Optional.ofNullable(principal.getCurrentUser()).map(User::getId)
                .flatMap(userId -> notices.find(eventId, userId).flatMap(notice -> {
                    return content(notice, userId).flatMap(content -> {
                        if (!markRead || notice.readAt() != null) return Optional.of(notice.withContent(content));
                        notices.markRead(eventId, userId, clock.instant());
                        return notices.find(eventId, userId).map(updated -> updated.withContent(content));
                    });
                })));
    }

    private Optional<Content> content(Notice notice, UUID userId) {
        if (notice.kind() == Kind.RESULT_OPENED) {
            return events.find(notice.eventId()).filter(event -> event.targetId().equals(notice.targetId()))
                    .flatMap(event -> notices.firstReleaseRecipient(event.targetId()))
                    .filter(recipient -> recipient.userId().equals(userId)
                            && recipient.attemptId().equals(notice.attemptId())).filter(this::eligible)
                    .map(recipient -> new Content(URI.create("/api/v2/attempts/" + recipient.attemptId()), null, null));
        }
        return additionalSource.flatMap(source -> source.findAuthorized(notice.eventId())
                .filter(fact -> fact.event().id().equals(notice.eventId())
                        && fact.event().targetId().equals(notice.targetId())
                        && fact.recipient().userId().equals(userId)
                        && fact.recipient().attemptId().equals(notice.attemptId()))
                .flatMap(source::content)).map(value -> value.forEvent(notice.kind()));
    }

    private boolean eligible(Recipient recipient) {
        var facts = attempts.lockEvidence(recipient.attemptId(), recipient.userId());
        if (facts.isEmpty() || !facts.get().quizId().equals(recipient.quizId())
                || facts.get().lifecycle().state().execution() != Execution.SUBMITTED) return false;
        try {
            return quizzes.lockParticipantAccess(recipient.userId(), recipient.quizId(), PermissionName.ATTEMPT_READ)
                    .ownerId().equals(facts.get().contentOwnerId());
        } catch (PublicationException unavailable) {
            if (unavailable.reason() == PublicationException.Reason.UNAVAILABLE) return false;
            throw unavailable;
        }
    }

    private <T> T inTransaction(Supplier<T> operation) {
        AttemptTransactions.requireCompatible(transactions, true);
        try {
            return tx.execute(status -> {
                try {
                    T result = operation.get();
                    if (result instanceof Receipt receipt) recordOutcome(receipt);
                    return result;
                } catch (ResultEventException failure) {
                    throw failure;
                } catch (RuntimeException failure) {
                    throw new ResultEventException(UNAVAILABLE);
                }
            });
        } catch (ResultEventException known) {
            throw known;
        } catch (RuntimeException failure) {
            throw new ResultEventException(UNAVAILABLE);
        }
    }

    private void recordOutcome(Receipt receipt) {
        // Like the source counter, only acknowledge outcomes after a successful database commit.
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override public void afterCommit() {
                        try {
                            metrics.counter("quizmaker.result.notice.consume", "outcome",
                                    receipt.name().toLowerCase(Locale.ROOT)).increment();
                        } catch (RuntimeException ignored) { /* Metrics cannot alter processing. */ }
                    }
                });
    }
}
