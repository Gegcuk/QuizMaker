package uk.gegc.quizmaker.features.result.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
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
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultEventException;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.Channel;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.Outcome;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.State;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeMailRepository;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeRepository;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.shared.security.AppPermissionEvaluator;

import static uk.gegc.quizmaker.features.result.domain.model.notification.ResultEventException.Reason.*;

@Service
public class ResultNoticeMailServiceImpl implements ResultNoticeMailService {
    private final ResultNoticeRepository notices;
    private final ResultNoticeMailRepository mail;
    private final Optional<ResultNoticeEventFacts> source;
    private final Optional<ResultNoticeMailGateway> provider;
    private final AppPermissionEvaluator principal;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final PlatformTransactionManager transactions;
    private final TransactionTemplate tx;

    public ResultNoticeMailServiceImpl(ResultNoticeRepository notices, ResultNoticeMailRepository mail,
            Optional<ResultNoticeEventFacts> source, Optional<ResultNoticeMailGateway> provider,
            AppPermissionEvaluator principal, Clock clock, PlatformTransactionManager transactions, MeterRegistry metrics) {
        this.notices = notices;
        this.mail = mail;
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
        var outcomes = new ArrayList<State>();
        for (var id : execute(() -> mail.due(clock.instant(), limit))) {
            try {
                outcomes.add(dispatch(id, false));
            } catch (ResultEventException failure) {
                count("unknown", failure.reason().name().toLowerCase(Locale.ROOT));
            }
        }
        return List.copyOf(outcomes);
    }

    @Override public State manualRetry(UUID mailId) {
        requireDispatchBoundary();
        return dispatch(mailId, true);
    }

    private State dispatch(UUID mailId, boolean manual) {
        Claim claim;
        try {
            claim = execute(() -> claim(mailId, manual));
        } catch (InvalidMailContent invalid) {
            return execute(() -> quarantine(invalid));
        }
        if (claim.message() == null) return claim.work().state();
        var outcome = mail.handoff(claim.work(), () -> send(claim));
        return outcome.isPresent() ? complete(claim.work(), outcome.get()) : cancelBeforeHandoff(claim.work());
    }

    private Outcome send(Claim claim) {
        try {
            var outcome = provider.orElseThrow().send(claim.work().claimId(), claim.message());
            return outcome == null ? Outcome.UNKNOWN : outcome;
        } catch (RuntimeException failure) {
            return Outcome.UNKNOWN;
        }
    }

    private State cancelBeforeHandoff(ResultNoticeMail submitted) {
        return execute(() -> {
            var current = lock(submitted.id());
            if (current.state() != State.CLAIMED || !submitted.claimId().equals(current.claimId())
                    || !(current.suppressed() || superseded(current))) return current.state();
            var now = clock.instant();
            var cancelled = current.cancelBeforeHandoff(now);
            mail.recordOutcome(submitted.claimId(), State.CANCELLED.name(), now);
            saveState(cancelled);
            return cancelled.state();
        });
    }

    @Override public State reconcile(UUID mailId) {
        requireDispatchBoundary();
        var work = execute(() -> find(mailId));
        if (!work.unresolved()) return work.state();
        Outcome outcome;
        try {
            outcome = provider.orElseThrow().reconcile(work.claimId());
        } catch (RuntimeException failure) {
            outcome = Outcome.UNKNOWN;
        }
        return complete(work, outcome == null ? Outcome.UNKNOWN : outcome);
    }

    @Override public int clearExpiredDiagnostics(int limit) {
        ResultEventException.require(limit >= 1 && limit <= 500, INVALID_INPUT);
        return execute(() -> {
            var cutoff = clock.instant().minus(90, ChronoUnit.DAYS);
            int attempts = mail.clearAttemptsBefore(cutoff, limit);
            return attempts == limit ? attempts : attempts + mail.clearDiagnosticsBefore(cutoff, limit - attempts);
        });
    }

    private Claim claim(UUID mailId, boolean manual) {
        var work = lock(mailId);
        UUID actor = null;
        if (manual) {
            actor = authenticated();
            var quiz = mail.quizForNotice(work.eventId(), work.recipientId()).orElseThrow(ResultNoticeMailServiceImpl::denied);
            if (!mail.operatorGranted(actor, quiz)) throw denied();
        }
        var now = clock.instant();
        boolean eligibleState = manual ? work.state() == State.EXHAUSTED && !mail.attemptedManually(mailId)
                : work.state() == State.PENDING && !work.nextDue().isAfter(now);
        if (!eligibleState) return new Claim(work, null);
        if (!manual && work.expired(now)) return changed(work.exhaust(now));
        var preference = mail.enabledSince(work.recipientId(), work.channel());
        if (preference.isEmpty() || !work.eventAt().isAfter(preference.get())) return changed(work.cancel(now));
        if (superseded(work)) return changed(work.cancel(now));
        var message = prepareMessage(work);
        if (message.isEmpty()) return changed(work.cancel(now));
        if (manual) mail.recordManualAttempt(mailId, actor, now);
        var claimed = work.claim(UUID.randomUUID(), now);
        saveState(claimed);
        mail.recordClaim(claimed);
        return new Claim(claimed, message.get());
    }

    private boolean superseded(ResultNoticeMail work) {
        return work.channel() == Channel.SCORE
                && mail.latest(work.recipientId(), work.channel(), work.groupId()).filter(later -> later.newerThan(work)).isPresent();
    }

    private Optional<ResultNoticeMailGateway.Message> prepareMessage(ResultNoticeMail work) {
        var facts = source.orElseThrow();
        try {
            return facts.findAuthorized(work.eventId()).filter(fact -> fact.event().id().equals(work.eventId())
                    && fact.recipient().userId().equals(work.recipientId()) && work.groupId().equals(fact.mailGroupId()))
                    .flatMap(fact -> facts.content(fact).flatMap(content -> facts.deliveryAddress(fact)
                            .map(address -> render(fact, content.forEvent(fact.event().kind()), address))));
        } catch (ResultEventException failure) {
            if (failure.reason() == CORRUPT || failure.reason() == UNSUPPORTED) {
                throw new InvalidMailContent(work.id(), work.eventId(), work.state());
            }
            throw failure;
        }
    }

    private State quarantine(InvalidMailContent invalid) {
        var current = lock(invalid.mailId);
        if (current.eventId().equals(invalid.eventId) && current.state() == invalid.state) {
            current = current.invalidContent(clock.instant());
            saveState(current);
        }
        return current.state();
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

    private Claim changed(ResultNoticeMail work) {
        saveState(work);
        return new Claim(work, null);
    }

    private State complete(ResultNoticeMail submitted, Outcome outcome) {
        return execute(() -> {
            var current = lock(submitted.id());
            if (!current.unresolved() || !current.claimId().equals(submitted.claimId())) return current.state();
            var now = clock.instant();
            var eligible = outcome == Outcome.TEMPORARY_FAILURE && superseded(current) ? current.cancel(now) : current;
            var changed = eligible.complete(outcome, mail.attemptedManually(current.id()), now);
            if (!current.equals(changed)) {
                mail.recordOutcome(submitted.claimId(), outcome.name(), now);
                saveState(changed);
            }
            return changed.state();
        });
    }

    private void saveState(ResultNoticeMail work) {
        mail.update(work);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                count(work.channel().name().toLowerCase(Locale.ROOT), work.state().name().toLowerCase(Locale.ROOT));
            }
        });
    }

    private void count(String channel, String outcome) {
        try {
            metrics.counter("quizmaker.result.notice.mail", "channel", channel, "outcome", outcome).increment();
        } catch (RuntimeException ignored) { /* Diagnostics cannot change delivery. */ }
    }

    private ResultNoticeMail lock(UUID mailId) {
        var work = find(mailId);
        notices.lockRecipient(work.recipientId());
        return find(mailId);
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
                catch (ResultEventException | InvalidMailContent known) { throw known; }
                catch (RuntimeException failure) { throw new ResultEventException(UNAVAILABLE); }
            });
        } catch (ResultEventException | InvalidMailContent known) {
            throw known;
        } catch (RuntimeException failure) {
            throw new ResultEventException(UNAVAILABLE);
        }
    }

    private static ResultEventException denied() { return new ResultEventException(UNAVAILABLE); }

    private static final class InvalidMailContent extends RuntimeException {
        private final UUID mailId;
        private final UUID eventId;
        private final State state;

        private InvalidMailContent(UUID mailId, UUID eventId, State state) {
            super("Invalid result notice mail content", null, false, false);
            this.mailId = mailId;
            this.eventId = eventId;
            this.state = state;
        }
    }

    private record Claim(ResultNoticeMail work, ResultNoticeMailGateway.Message message) { }
}
