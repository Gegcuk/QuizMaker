package uk.gegc.quizmaker.features.billing.application.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.billing.application.TranscriptionBillingService;
import uk.gegc.quizmaker.features.billing.application.TranscriptionOutcomeAuthority;
import uk.gegc.quizmaker.features.billing.application.TranscriptionOutcomeAuthority.Fact;
import uk.gegc.quizmaker.features.billing.application.TranscriptionOutcomeAuthority.Outcome;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteService;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteService.Confirm;
import uk.gegc.quizmaker.features.billing.domain.repository.TranscriptionBillingRepository;
import uk.gegc.quizmaker.features.billing.domain.repository.TranscriptionBillingRepository.Funds;
import uk.gegc.quizmaker.features.billing.domain.repository.TranscriptionBillingRepository.Hold;
import uk.gegc.quizmaker.features.user.application.TranscriptionAccess;

import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.billing.domain.model.TokenTransactionType.COMMIT;
import static uk.gegc.quizmaker.features.billing.domain.model.TokenTransactionType.RELEASE;
import static uk.gegc.quizmaker.features.billing.domain.model.TokenTransactionType.RESERVE;

@Service
@RequiredArgsConstructor
public class TranscriptionBillingServiceImpl implements TranscriptionBillingService {
    private final TranscriptionAccess access;
    private final TranscriptionQuoteService quotes;
    private final Optional<TranscriptionOutcomeAuthority> outcomes;
    private final TranscriptionBillingRepository billing;
    private final Clock clock;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Receipt reserve(Confirm command) {
        Objects.requireNonNull(command);
        UUID owner = access.requireCreator();
        var decision = quotes.confirm(command);
        var confirmation = decision.confirmation();
        var source = confirmation.quote().source();
        if (!owner.equals(source.ownerId())) {
            throw new TranscriptionQuoteService.Rejected(TranscriptionQuoteService.Failure.DENIED);
        }

        var funds = billing.lockFunds(owner);
        if (decision.replay()) {
            Hold hold = billing.lockCommand(owner, command.commandId())
                    .orElseThrow(() -> new Rejected(Failure.INVALID_EVIDENCE));
            if (!hold.confirmation().equals(confirmation) || funds.isEmpty()) {
                throw new Rejected(Failure.INVALID_EVIDENCE);
            }
            return new Receipt(hold.id(), hold.confirmation(), true);
        }
        // An unrelated debit may have held the balance lock across the offer deadline.
        if (!clock.instant().isBefore(source.expiresAt())) {
            throw new TranscriptionQuoteService.Rejected(TranscriptionQuoteService.Failure.EXPIRED);
        }
        Hold hold = new Hold(UUID.randomUUID(), confirmation, null);
        if (funds.isEmpty() || funds.get().available() < hold.amount()) {
            throw new Rejected(Failure.INSUFFICIENT_FUNDS);
        }
        Funds before = funds.get();
        Funds after = new Funds(before.available() - hold.amount(), Math.addExact(before.reserved(), hold.amount()));
        // Unique keys reject duplicate commands and offers. A locking read of an absent
        // command here would gap-lock unrelated owners' inserts under REPEATABLE READ.
        billing.create(hold);
        billing.recordMovement(hold, RESERVE, after);
        return new Receipt(hold.id(), confirmation, false);
    }

    @Override
    @Transactional
    public Resolution reconcile(UUID reservationId) {
        Objects.requireNonNull(reservationId);
        Fact fact = authoritativeFact(reservationId);
        var confirmation = fact.confirmation();
        UUID owner = confirmation.quote().source().ownerId();
        Funds before = billing.lockFunds(owner).orElseThrow(() -> new Rejected(Failure.INVALID_EVIDENCE));
        Hold hold = billing.lockCommand(owner, confirmation.commandId())
                .orElseThrow(() -> new Rejected(Failure.INVALID_EVIDENCE));
        if (!hold.id().equals(reservationId) || !hold.confirmation().equals(confirmation)) {
            throw new Rejected(Failure.CONFLICT);
        }
        boolean delivered = fact.outcome() == Outcome.DELIVERED;
        if (hold.terminal() != null) {
            if (!hold.terminal().equals(fact)) throw new Rejected(Failure.CONFLICT);
            return result(delivered, hold.amount(), true);
        }
        if (before.reserved() < hold.amount()) throw new Rejected(Failure.INVALID_EVIDENCE);
        return switch (fact.outcome()) {
            case UNKNOWN -> new Resolution(State.UNKNOWN, 0, false);
            case PENDING -> new Resolution(State.PENDING, 0, false);
            case DELIVERED, CANCELLED, DEFINITIVE_FAILURE -> {
                long available = delivered ? before.available() : Math.addExact(before.available(), hold.amount());
                Funds after = new Funds(available, before.reserved() - hold.amount());
                billing.finish(hold.id(), fact);
                billing.recordMovement(hold, delivered ? COMMIT : RELEASE, after);
                yield result(delivered, hold.amount(), false);
            }
        };
    }

    private Fact authoritativeFact(UUID reservationId) {
        try {
            return Objects.requireNonNull(outcomes.orElseThrow().read(reservationId));
        } catch (RuntimeException unavailable) {
            // Missing or failed lookups cannot authorize either terminal movement.
            throw new Rejected(Failure.UNAVAILABLE);
        }
    }

    private static Resolution result(boolean delivered, long amount, boolean replay) {
        return delivered ? new Resolution(State.SETTLED, amount, replay) : new Resolution(State.RELEASED, 0, replay);
    }
}
