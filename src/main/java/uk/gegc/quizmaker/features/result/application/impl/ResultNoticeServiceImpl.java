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
import uk.gegc.quizmaker.features.result.application.ResultNoticeService;
import uk.gegc.quizmaker.features.result.application.ResultNoticeEventFacts;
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
    private final ResultNoticeIntake intake;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final PlatformTransactionManager transactions;
    private final TransactionTemplate tx;

    public ResultNoticeServiceImpl(ResultNotificationEventReader events, ResultNoticeRepository notices,
            AttemptAccessRepository attempts, QuizPracticeSourceService quizzes, AppPermissionEvaluator principal,
            Clock clock, MeterRegistry metrics, PlatformTransactionManager transactions,
            Optional<ResultNoticeEventFacts> additionalSource, ResultNoticeIntake intake) {
        this.events = events;
        this.notices = notices;
        this.attempts = attempts;
        this.quizzes = quizzes;
        this.principal = principal;
        this.additionalSource = additionalSource;
        this.intake = intake;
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
        if (fact.event().kind() == Kind.TOTAL_SCORE_CHANGED) {
            intake.lockChannel(fact.event().kind(), fact.recipient());
            return intake.storeScoreThrough(fact, additionalSource.orElseThrow());
        }
        return save(fact.event(), fact.recipient(), fact);
    }

    private Receipt save(ResultNotificationEvent event, Recipient recipient, ResultNoticeEventFacts.Fact fact) {
        intake.lockChannel(event.kind(), recipient);
        return intake.store(event, recipient, fact);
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
        return quizzes.findParticipantAccess(recipient.userId(), recipient.quizId(), PermissionName.ATTEMPT_READ)
                .filter(grant -> grant.ownerId().equals(facts.get().contentOwnerId())).isPresent();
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
