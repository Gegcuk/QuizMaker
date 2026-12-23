package uk.gegc.quizmaker.features.result.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.result.application.ResultNoticeEventFacts;
import uk.gegc.quizmaker.features.result.application.ResultNoticeMailGateway;
import uk.gegc.quizmaker.features.result.application.ResultNoticeMailService;
import uk.gegc.quizmaker.features.result.application.ResultNoticeService.Content;
import uk.gegc.quizmaker.features.result.application.ResultNoticeService.Receipt;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultEventException;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.Channel;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.Outcome;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.State;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNotificationEvent.Kind;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeMailRepository;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeMailRepository.Due;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeRepository;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.shared.security.AppPermissionEvaluator;

import static uk.gegc.quizmaker.features.result.domain.model.notification.ResultEventException.Reason.*;

@Service
public class ResultNoticeMailServiceImpl implements ResultNoticeMailService {
    private final ResultNoticeRepository notices;
    private final ResultNoticeMailRepository mail;
    private final ResultNoticeIntake intake;
    private final ResultNoticeRetentionGuard retention;
    private final Optional<ResultNoticeEventFacts> source;
    private final Optional<ResultNoticeMailGateway> provider;
    private final AppPermissionEvaluator principal;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final PlatformTransactionManager transactions;
    private final TransactionTemplate tx;

    public ResultNoticeMailServiceImpl(ResultNoticeRepository notices, ResultNoticeMailRepository mail,
            Optional<ResultNoticeEventFacts> source, Optional<ResultNoticeMailGateway> provider,
            AppPermissionEvaluator principal, Clock clock, PlatformTransactionManager transactions, MeterRegistry metrics,
            ResultNoticeIntake intake, ResultNoticeRetentionGuard retention) {
        this.notices = notices;
        this.mail = mail;
        this.intake = intake;
        this.retention = retention;
        this.source = source;
        this.provider = provider;
        this.principal = principal;
        this.clock = clock;
        this.metrics = metrics;
        this.transactions = transactions;
        this.tx = AttemptTransactions.readCommitted(transactions);
    }

    @Override public void setPreference(Channel channel, boolean enabled) {
        ResultEventException.require(channel != null, INVALID_INPUT);
        execute(() -> {
            UUID recipient = authenticated();
            mail.lockHandoff(recipient, channel);
            notices.lockRecipient(recipient);
            ResultEventException.require(retention.available(recipient, null), UNAVAILABLE);
            var now = clock.instant();
            if (enabled) {
                if (mail.enabledSince(recipient, channel).isEmpty()) mail.setPreference(recipient, channel, now);
            } else {
                mail.setPreference(recipient, channel, null);
                mail.cancelChannel(recipient, channel, now);
            }
            return null;
        });
    }

    @Override public List<State> runDue(int limit) {
        ResultEventException.require(limit >= 1 && limit <= 500, INVALID_INPUT);
        requireDispatchBoundary();
        var now = clock.instant();
        var candidates = execute(() -> mail.due(now, limit, List.of()));
        recordOldestDue(now);
        var outcomes = new ArrayList<State>();
        int unused = 0;
        for (var candidate : candidates) {
            if (dispatchDue(candidate, outcomes)) unused++;
        }
        if (unused > 0) {
            // One bounded refill keeps progress in this run. Persisted positions let later
            // runs continue through a longer prefix of failing rows, even after restart.
            var visited = candidates.stream().map(Due::id).toList();
            int remaining = unused;
            for (var candidate : execute(() -> mail.due(now, remaining, visited))) {
                dispatchDue(candidate, outcomes);
            }
        }
        return List.copyOf(outcomes);
    }

    private boolean dispatchDue(Due candidate, List<State> outcomes) {
        var providerCalled = new AtomicBoolean();
        try {
            outcomes.add(dispatch(candidate.id(), false, () -> providerCalled.set(true)));
        } catch (DeliveryBusy busy) {
            // Contention after page selection frees a slot without changing the locked work.
            return true;
        } catch (ResultEventException failure) {
            count("unknown", failure.reason().name().toLowerCase(Locale.ROOT));
            if (failure.reason() == UNAVAILABLE && !providerCalled.get()) {
                try {
                    execute(() -> {
                        var current = find(candidate.id());
                        // Defer only the scan position. The restore and display checks still
                        // guard reservation and handoff without changing the saved retry.
                        if (!retention.suppressed(current.recipientId(), current.eventId())) {
                            mail.yieldPosition(candidate, clock.instant());
                        }
                        return null;
                    });
                } catch (ResultEventException unavailable) {
                    count("unknown", "queue_position_unavailable");
                }
                return true;
            }
        }
        return false;
    }

    @Override public State manualRetry(UUID mailId) {
        requireDispatchBoundary();
        return dispatch(mailId, true, () -> { });
    }

    private State dispatch(UUID mailId, boolean manual, Runnable beforeProviderCall) {
        var reservation = execute(() -> reserve(lockForDispatch(mailId, manual), manual));
        var work = reservation.work();
        if (!reservation.ready()) return work.state();
        Supplier<State> deliver = () -> deliver(work, manual, beforeProviderCall);
        if (manual) return mail.withHandoffLock(work.recipientId(), work.channel(), deliver);
        return mail.tryWithHandoffLock(work.recipientId(), work.channel(), deliver).orElseThrow(DeliveryBusy::new);
    }

    private State deliver(ResultNoticeMail work, boolean manual, Runnable beforeProviderCall) {
        Handoff handoff;
        try {
            handoff = execute(() -> startHandoff(work, manual));
        } catch (InvalidMailContent invalid) {
            return execute(() -> quarantine(invalid, manual));
        }
        if (handoff.message() == null) return handoff.work().state();
        beforeProviderCall.run();
        Outcome outcome;
        try {
            outcome = provider.orElseThrow().send(handoff.work().claimId(), handoff.message());
        } catch (RuntimeException failure) {
            outcome = Outcome.UNKNOWN;
        }
        return complete(handoff.work(), outcome == null ? Outcome.UNKNOWN : outcome);
    }

    @Override public State reconcile(UUID mailId) {
        requireDispatchBoundary();
        var observed = execute(() -> findForReconciliation(mailId));
        if (!observed.unresolved()) return observed.state();
        return mail.withHandoffLock(observed.recipientId(), observed.channel(), () -> {
            var work = execute(() -> findForReconciliation(mailId));
            if (!work.unresolved() || !observed.claimId().equals(work.claimId())) return work.state();
            Outcome outcome;
            try {
                outcome = provider.orElseThrow().reconcile(work.claimId());
            } catch (RuntimeException failure) {
                outcome = Outcome.UNKNOWN;
            }
            return complete(work, outcome == null ? Outcome.UNKNOWN : outcome);
        });
    }

    @Override public int clearExpiredDiagnostics(int limit) {
        ResultEventException.require(limit >= 1 && limit <= 500, INVALID_INPUT);
        return execute(() -> {
            retention.requireUnmanagedCleanup();
            var cutoff = clock.instant().minus(90, ChronoUnit.DAYS);
            int attempts = mail.clearAttemptsBefore(cutoff, limit);
            return attempts == limit ? attempts : attempts + mail.clearDiagnosticsBefore(cutoff, limit - attempts);
        });
    }

    private Reservation reserve(ResultNoticeMail work, boolean manual) {
        ResultEventException.require(retention.deliveryAvailable(work.recipientId(), work.eventId()), UNAVAILABLE);
        UUID actor = null;
        if (manual) {
            actor = authenticated();
            if (!operatorGranted(work, actor)) throw denied();
        } else if (work.state() == State.CLAIMED) {
            return new Reservation(work, true);
        }

        var now = clock.instant();
        boolean eligibleState = manual ? work.state() == State.EXHAUSTED && mail.manualActor(work.id()).isEmpty()
                : work.state() == State.PENDING && !work.nextDue().isAfter(now);
        if (!eligibleState) return new Reservation(work, false);
        if (!manual && work.channel() != Channel.SCORE && work.expired(now)) {
            return new Reservation(saveState(work.exhaust(now)), false);
        }
        if (!stillEligible(work)) return new Reservation(saveState(work.cancel(now)), false);
        if (manual) mail.recordManualAttempt(work.id(), actor, now);
        return new Reservation(recordReservation(work, now), true);
    }

    private ResultNoticeMail recordReservation(ResultNoticeMail work, Instant now) {
        var reserved = saveState(work.claim(UUID.randomUUID(), now));
        mail.recordClaim(reserved, now);
        return reserved;
    }

    private Handoff startHandoff(ResultNoticeMail reservation, boolean manual) {
        var work = lockForDispatch(reservation.id(), manual);
        if (work.state() != State.CLAIMED || !reservation.claimId().equals(work.claimId())) {
            return new Handoff(work, null);
        }
        var now = clock.instant();
        var operator = mail.manualActor(work.id());
        if (!retention.deliveryAvailable(work.recipientId(), work.eventId()) || !stillEligible(work) || operator.filter(actor -> !operatorGranted(work, actor)).isPresent()) {
            return stopBeforeHandoff(work, work.cancelBeforeHandoff(now), now);
        }
        try {
            return work.channel() == Channel.SCORE ? startScoreHandoff(work, now) : startCertificateHandoff(work, now);
        } catch (ResultEventException failure) {
            if (failure.reason() == CORRUPT || failure.reason() == UNSUPPORTED) {
                throw new InvalidMailContent(work.id(), work.claimId());
            }
            throw failure;
        }
    }

    private Handoff startScoreHandoff(ResultNoticeMail work, Instant now) {
        var latest = source.orElseThrow().findLatestAuthorizedScore(work.recipientId(), work.groupId());
        if (latest.isEmpty()) return stopBeforeHandoff(work, work.cancelBeforeHandoff(now), now);
        var fact = latest.get();
        var event = fact.event();
        ResultEventException.require(event.kind() == Kind.TOTAL_SCORE_CHANGED && sameDestination(work, fact), CORRUPT);
        ResultEventException.require(event.source().version() >= work.sourceVersion(), UNAVAILABLE);

        if (event.source().version() == work.sourceVersion()) {
            ResultEventException.require(event.id().equals(work.eventId()), CORRUPT);
            return prepareHandoff(work, fact, now);
        }

        // A later correction can still belong to the original retry window if intervening
        // corrections extended it. Apply the same ordered changes as normal intake.
        var receipt = intake.storeScoreThrough(fact, source.orElseThrow());
        var current = find(work.id());
        if (receipt == Receipt.DEFERRED) {
            return new Handoff(current, null);
        }
        if (current.state() == State.CLAIMED) {
            // The newer event has its own delivery, or is ineligible under the current opt-in.
            return stopBeforeHandoff(current, current.cancelBeforeHandoff(now), now);
        }
        if (current.state() != State.PENDING) return new Handoff(current, null);
        ResultEventException.require(current.eventId().equals(event.id()), CORRUPT);
        if (current.expired(now)) return new Handoff(saveState(current.exhaust(now)), null);
        return prepareHandoff(recordReservation(current, now), fact, now);
    }

    private Handoff startCertificateHandoff(ResultNoticeMail work, Instant now) {
        var facts = source.orElseThrow();
        var found = facts.findAuthorized(work.eventId())
                .filter(fact -> fact.event().id().equals(work.eventId()) && sameDestination(work, fact));
        if (found.isEmpty()) return stopBeforeHandoff(work, work.cancelBeforeHandoff(now), now);
        var original = found.get();
        if (original.event().kind() == Kind.CERTIFICATE_REVOKED) {
            var clarification = facts.findAuthorizedClarification(work.recipientId(), work.groupId(), work.eventId());
            if (clarification.isPresent()) {
                var fact = clarification.get();
                var event = fact.event();
                ResultEventException.require(event.kind() == Kind.CERTIFICATE_REASON_CLARIFIED
                        && original.recipient().equals(fact.recipient()) && sameDestination(work, fact)
                        && original.event().targetId().equals(event.targetId())
                        && work.eventId().equals(fact.clarifiedEventId()), CORRUPT);
                intake.store(event, fact.recipient(), fact);
                var cancelled = find(work.id()).cancelBeforeHandoff(now);
                return stopBeforeHandoff(work, cancelled, now);
            }
        }
        return prepareHandoff(work, original, now);
    }

    private Handoff prepareHandoff(ResultNoticeMail work, ResultNoticeEventFacts.Fact fact, Instant now) {
        if (!retention.deliveryAvailable(work.recipientId(), fact.event().id())) {
            return stopBeforeHandoff(work, work.cancelBeforeHandoff(now), now);
        }
        if (mail.manualActor(work.id()).isEmpty() && work.expired(now)) {
            return stopBeforeHandoff(work, work.exhaust(now), now);
        }
        var message = prepareMessage(fact);
        if (message.isEmpty()) return stopBeforeHandoff(work, work.cancelBeforeHandoff(now), now);

        // Only this committed decision makes a provider lookup meaningful. A crash earlier
        // leaves the reservation due; a crash after it leaves an ambiguous handoff.
        var sending = saveState(work.startHandoff(now));
        mail.recordHandoff(work.claimId(), now);
        return new Handoff(sending, message.get());
    }

    private Handoff stopBeforeHandoff(ResultNoticeMail reserved, ResultNoticeMail stopped, Instant now) {
        mail.recordOutcome(reserved.claimId(), stopped.state().name(), now);
        return new Handoff(saveState(stopped), null);
    }

    private boolean operatorGranted(ResultNoticeMail work, UUID actor) {
        return mail.quizForNotice(work.eventId(), work.recipientId()).filter(quiz -> mail.operatorGranted(actor, quiz)).isPresent();
    }

    private boolean stillEligible(ResultNoticeMail work) {
        return !work.suppressed() && mail.enabledSince(work.recipientId(), work.channel())
                .filter(work.eventAt()::isAfter).isPresent() && !superseded(work);
    }

    private boolean superseded(ResultNoticeMail work) {
        return work.channel() == Channel.SCORE
                && mail.latest(work.recipientId(), work.channel(), work.groupId()).filter(later -> later.newerThan(work)).isPresent();
    }

    private Optional<ResultNoticeMailGateway.Message> prepareMessage(ResultNoticeEventFacts.Fact fact) {
        var facts = source.orElseThrow();
        return facts.content(fact).flatMap(content -> facts.deliveryAddress(fact)
                .map(address -> render(fact, content.forEvent(fact.event().kind()), address)));
    }

    private static boolean sameDestination(ResultNoticeMail work, ResultNoticeEventFacts.Fact fact) {
        return fact.recipient().userId().equals(work.recipientId()) && work.groupId().equals(fact.mailGroupId());
    }

    private State quarantine(InvalidMailContent invalid, boolean manual) {
        var current = lockForDispatch(invalid.mailId, manual);
        if (current.state() != State.CLAIMED || !invalid.claimId.equals(current.claimId())) return current.state();
        var now = clock.instant();
        return stopBeforeHandoff(current, current.invalidContent(now), now).work().state();
    }

    private static ResultNoticeMailGateway.Message render(ResultNoticeEventFacts.Fact fact,
                                                         Content content, String address) {
        ResultEventException.require(!address.isBlank() && content.resultLink() != null && "https".equalsIgnoreCase(content.resultLink().getScheme())
                && content.resultLink().getHost() != null && content.resultLink().getUserInfo() == null, CORRUPT);
        var event = fact.event();
        var link = "\nOpen result: " + content.resultLink().toASCIIString();
        return switch (event.kind()) {
            case TOTAL_SCORE_CHANGED -> {
                var score = content.score();
                ResultEventException.require(score != null, CORRUPT);
                yield new ResultNoticeMailGateway.Message(address, "Your result was updated",
                        "New score: " + score.earned() + "/" + score.possible() + link);
            }
            case CERTIFICATE_REVOKED, CERTIFICATE_REASON_CLARIFIED -> {
                String reason = content.participantReason();
                ResultEventException.require(reason != null && !reason.isBlank(), CORRUPT);
                yield new ResultNoticeMailGateway.Message(address, "Certificate revoked",
                        "Certificate " + event.targetId() + " was revoked. " + reason + link);
            }
            default -> throw new ResultEventException(UNSUPPORTED);
        };
    }

    private State complete(ResultNoticeMail submitted, Outcome outcome) {
        return execute(() -> {
            var current = lock(submitted.id());
            retention.requireReady(current.recipientId());
            if (!current.unresolved() || !current.claimId().equals(submitted.claimId())) return current.state();
            var now = clock.instant();
            var eligible = outcome == Outcome.TEMPORARY_FAILURE
                    && (retention.suppressed(current.recipientId(), current.eventId()) || superseded(current))
                    ? current.cancel(now) : current;
            var changed = eligible.complete(outcome, mail.manualActor(current.id()).isPresent(), now);
            if (!current.equals(changed)) {
                mail.recordOutcome(submitted.claimId(), outcome.name(), now);
                saveState(changed);
            }
            return changed.state();
        });
    }

    private ResultNoticeMail saveState(ResultNoticeMail work) {
        mail.update(work);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                count(work.channel().name().toLowerCase(Locale.ROOT), work.state().name().toLowerCase(Locale.ROOT));
            }
        });
        return work;
    }

    private void count(String channel, String outcome) {
        try {
            metrics.counter("quizmaker.result.notice.mail", "channel", channel, "outcome", outcome).increment();
        } catch (RuntimeException ignored) { /* Diagnostics cannot change delivery. */ }
    }

    private void recordOldestDue(Instant now) {
        for (var channel : Channel.values()) {
            try {
                var age = execute(() -> mail.oldestDue(channel, now))
                        .map(due -> Duration.between(due, now)).orElse(Duration.ZERO);
                metrics.timer("quizmaker.result.notice.mail.oldest.due",
                        "channel", channel.name().toLowerCase(Locale.ROOT)).record(age);
            } catch (RuntimeException ignored) { /* Diagnostics cannot change delivery. */ }
        }
    }

    private ResultNoticeMail lock(UUID mailId) {
        var work = find(mailId);
        notices.lockRecipient(work.recipientId());
        return find(mailId);
    }

    private ResultNoticeMail lockForDispatch(UUID mailId, boolean manual) {
        return manual ? lock(mailId) : mail.tryLockDelivery(mailId).orElseThrow(DeliveryBusy::new);
    }

    private ResultNoticeMail findForReconciliation(UUID id) {
        var work = find(id);
        // Status lookup for an existing handoff can help establish delivery evidence.
        // It cannot reserve a new claim or hand a message to the provider.
        retention.requireReady(work.recipientId());
        return work;
    }

    private ResultNoticeMail find(UUID id) {
        ResultEventException.require(id != null, INVALID_INPUT);
        return mail.find(id).orElseThrow(ResultNoticeMailServiceImpl::denied);
    }

    private UUID authenticated() {
        return Optional.ofNullable(principal.getCurrentUser()).map(User::getId)
                .orElseThrow(ResultNoticeMailServiceImpl::denied);
    }

    private void requireDispatchBoundary() {
        // Commit the claim before interacting with any provider. An outer transaction could roll
        // the claim back after the provider accepted the message.
        ResultEventException.require(!TransactionSynchronizationManager.isActualTransactionActive()
                && source.isPresent() && provider.isPresent(), UNAVAILABLE);
    }

    private <T> T execute(Supplier<T> operation) {
        AttemptTransactions.requireCompatible(transactions, true);
        try {
            return tx.execute(status -> {
                try { return operation.get(); }
                catch (ResultEventException | InvalidMailContent | DeliveryBusy known) { throw known; }
                catch (RuntimeException failure) { throw new ResultEventException(UNAVAILABLE); }
            });
        } catch (ResultEventException | InvalidMailContent | DeliveryBusy known) {
            throw known;
        } catch (RuntimeException failure) {
            throw new ResultEventException(UNAVAILABLE);
        }
    }

    private static ResultEventException denied() { return new ResultEventException(UNAVAILABLE); }

    private static final class DeliveryBusy extends RuntimeException {
        private DeliveryBusy() { super(null, null, false, false); }
    }

    private static final class InvalidMailContent extends RuntimeException {
        private final UUID mailId;
        private final UUID claimId;

        private InvalidMailContent(UUID mailId, UUID claimId) {
            super("Invalid result notice mail content", null, false, false);
            this.mailId = mailId;
            this.claimId = claimId;
        }
    }

    private record Reservation(ResultNoticeMail work, boolean ready) { }
    private record Handoff(ResultNoticeMail work, ResultNoticeMailGateway.Message message) { }
}
