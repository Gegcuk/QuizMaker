package uk.gegc.quizmaker.features.billing.application.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gegc.quizmaker.features.ai.application.PromptTemplateService;
import uk.gegc.quizmaker.features.billing.application.BillingProperties;
import uk.gegc.quizmaker.features.billing.application.EstimationService;
import uk.gegc.quizmaker.features.billing.application.TranscriptionBillingService;
import uk.gegc.quizmaker.features.billing.application.TranscriptionBillingService.Failure;
import uk.gegc.quizmaker.features.billing.application.TranscriptionBillingService.Receipt;
import uk.gegc.quizmaker.features.billing.application.TranscriptionBillingService.Rejected;
import uk.gegc.quizmaker.features.billing.application.TranscriptionBillingService.Resolution;
import uk.gegc.quizmaker.features.billing.application.TranscriptionOutcomeAuthority;
import uk.gegc.quizmaker.features.billing.application.TranscriptionOutcomeAuthority.Fact;
import uk.gegc.quizmaker.features.billing.application.TranscriptionOutcomeAuthority.Outcome;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote.Confirmation;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote.Source;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteAuthority;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteAuthority.State;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteJson;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteService;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteService.Confirm;
import uk.gegc.quizmaker.features.billing.domain.model.TokenTransactionType;
import uk.gegc.quizmaker.features.billing.domain.repository.TranscriptionBillingRepository;
import uk.gegc.quizmaker.features.billing.domain.repository.TranscriptionBillingRepository.Funds;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps.AudioDuration;
import uk.gegc.quizmaker.features.document.domain.repository.DocumentChunkRepository;
import uk.gegc.quizmaker.features.document.domain.repository.DocumentRepository;
import uk.gegc.quizmaker.features.user.application.TranscriptionAccess;
import uk.gegc.quizmaker.shared.exception.ForbiddenException;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static uk.gegc.quizmaker.features.billing.application.TranscriptionBillingService.State.PENDING;
import static uk.gegc.quizmaker.features.billing.application.TranscriptionBillingService.State.RELEASED;
import static uk.gegc.quizmaker.features.billing.application.TranscriptionBillingService.State.SETTLED;
import static uk.gegc.quizmaker.features.billing.application.TranscriptionBillingService.State.UNKNOWN;
import static uk.gegc.quizmaker.features.billing.domain.model.TokenTransactionType.COMMIT;
import static uk.gegc.quizmaker.features.billing.domain.model.TokenTransactionType.RELEASE;
import static uk.gegc.quizmaker.features.billing.domain.model.TokenTransactionType.RESERVE;

class TranscriptionBillingServiceImplTest {
    private static final Instant UPLOADED = Instant.parse("2026-12-14T14:00:00Z");
    private static final Instant OFFERED = UPLOADED.plusSeconds(900);
    private static final Instant EXPIRES = Instant.parse("2026-12-15T14:00:00Z");
    private static final AudioDuration LECTURE = new AudioDuration(87_360_000, 48_000);

    private final UUID owner = UUID.randomUUID();
    private final Clock clock = mock(Clock.class);
    private final TranscriptionAccess access = mock(TranscriptionAccess.class);
    private final BillingProperties properties = new BillingProperties();
    private final Stage stage = new Stage();
    private final Ledger ledger = new Ledger(owner);
    private final TranscriptionQuoteService quotes =
            new TranscriptionQuoteServiceImpl(properties, clock, Optional.of(stage));
    private final EstimationService estimates = new EstimationServiceImpl(properties, mock(DocumentRepository.class),
            mock(DocumentChunkRepository.class), mock(PromptTemplateService.class),
            new GenerationTariffServiceImpl(properties), quotes);
    private final TranscriptionBillingService billing =
            new TranscriptionBillingServiceImpl(access, quotes, Optional.of(stage), ledger, clock);

    @BeforeEach
    void setUp() {
        properties.getTranscription().setTokensPerMinute("10");
        when(access.requireCreator()).thenReturn(owner);
        when(clock.instant()).thenReturn(OFFERED);
    }

    @ParameterizedTest
    @CsvSource({"1800, 1, 300", "87360000, 48000, 304", "60001, 1000, 11", "1, 1, 1"})
    void reservationAndDelayedSettlementUseTheOriginalWholeRecordingPrice(long ticks, int frequency, long price) {
        var offer = offer(new AudioDuration(ticks, frequency));
        assertThat(offer.amount()).isEqualTo(price);
        properties.getTranscription().setTokensPerMinute("27");
        assertThat(estimates.estimateTranscription(offer.source().recordingId())).isEqualTo(offer);

        var command = commandFor(offer);
        var first = confirm(command);
        assertThat(first.confirmation()).isEqualTo(new Confirmation(command.commandId(), offer, OFFERED));
        ledger.check(500 - price, price, RESERVE);

        // The stage still reports its original delivery winner after a later cancellation.
        var delivered = new Fact(first.confirmation(), Outcome.DELIVERED, 7, UUID.randomUUID());
        stage.outcomes.put(first.reservationId(), delivered);
        when(clock.instant()).thenReturn(EXPIRES.plusSeconds(1));
        assertThat(billing.reconcile(first.reservationId())).isEqualTo(new Resolution(SETTLED, price, false));
        assertThat(billing.reconcile(first.reservationId())).isEqualTo(new Resolution(SETTLED, price, true));
        assertThat(billing.reserve(command)).isEqualTo(new Receipt(first.reservationId(), first.confirmation(), true));
        assertThat(ledger.hold.terminal()).isEqualTo(delivered);
        ledger.check(500 - price, 0, RESERVE, COMMIT);
    }

    @Test
    void insufficientFundsLeaveTheOfferOpenForTheSameCommandAfterTopUp() {
        ledger.funds = new Funds(100, 0);
        var offer = offer(LECTURE);
        var command = commandFor(offer);
        assertThat(offer.amount()).isEqualTo(304);
        assertThatThrownBy(() -> billing.reserve(command)).isInstanceOfSatisfying(Rejected.class,
                error -> assertThat(error.reason()).isEqualTo(Failure.INSUFFICIENT_FUNDS));
        assertThat(ledger.hold).isNull();
        ledger.check(100, 0);

        ledger.funds = new Funds(500, 0);
        when(clock.instant()).thenReturn(EXPIRES.minusNanos(1));
        properties.getTranscription().setTokensPerMinute("25");
        var first = confirm(command);
        assertThat(first.confirmation().quote()).isEqualTo(offer);
        assertThat(billing.reserve(command)).isEqualTo(new Receipt(first.reservationId(), first.confirmation(), true));
        ledger.check(196, 304, RESERVE);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 1})
    void firstConfirmationCannotUseAnExpiredOffer(long nanosAfterExpiry) {
        var command = commandFor(offer(LECTURE));
        when(clock.instant()).thenReturn(EXPIRES.plusNanos(nanosAfterExpiry));
        quoteRejected(command, TranscriptionQuoteService.Failure.EXPIRED);
        assertThat(ledger.hold).isNull();
        ledger.check(500, 0);
    }

    @Test
    void offerExpiresWhileWaitingForTheBalance() {
        var command = commandFor(offer(LECTURE));
        when(clock.instant()).thenReturn(EXPIRES.minusNanos(1));
        ledger.onFundsLocked = () -> when(clock.instant()).thenReturn(EXPIRES);

        quoteRejected(command, TranscriptionQuoteService.Failure.EXPIRED);
        assertThat(clock.instant()).isEqualTo(EXPIRES);
        assertThat(ledger.hold).isNull();
        ledger.check(500, 0);
    }

    @Test
    void changedConsentConflictsEvenWhenFundsCannotCoverASecondOffer() {
        var command = commandFor(offer(LECTURE));
        var other = offer(LECTURE);
        var first = confirm(command);
        var changed = new Confirm(other.source().recordingId(), other.offerId(), command.commandId());
        quoteRejected(changed, TranscriptionQuoteService.Failure.CONFLICT);
        quoteRejected(new Confirm(command.recordingId(), command.offerId(), UUID.randomUUID()),
                TranscriptionQuoteService.Failure.CONFLICT);
        assertThat(billing.reserve(command)).isEqualTo(new Receipt(first.reservationId(), first.confirmation(), true));
        ledger.check(196, 304, RESERVE);
    }

    @Test
    void replayRequiresCurrentVisibilityAndPermissionEvenAfterExpiry() {
        var command = commandFor(offer(LECTURE));
        var first = confirm(command);
        when(clock.instant()).thenReturn(EXPIRES);
        stage.visible = false;
        quoteRejected(command, TranscriptionQuoteService.Failure.DENIED);
        stage.visible = true;
        assertThat(billing.reserve(command)).isEqualTo(new Receipt(first.reservationId(), first.confirmation(), true));
        when(access.requireCreator()).thenThrow(new ForbiddenException("Transcription permission required"));
        assertThatThrownBy(() -> billing.reserve(command)).isInstanceOf(ForbiddenException.class);
        ledger.check(196, 304, RESERVE);
    }

    @Test
    void reservationReplayRequiresTheOriginalConfirmationInstant() {
        var command = commandFor(offer(LECTURE));
        var first = confirm(command);
        var saved = first.confirmation();
        when(clock.instant()).thenReturn(OFFERED.plusSeconds(60));
        stage.committed = new Confirmation(saved.commandId(), saved.quote(), saved.confirmedAt().plusSeconds(1));

        assertThatThrownBy(() -> billing.reserve(command)).isInstanceOfSatisfying(Rejected.class,
                error -> assertThat(error.reason()).isEqualTo(Failure.INVALID_EVIDENCE));
        assertThat(ledger.hold.confirmation()).isEqualTo(saved);
        ledger.check(196, 304, RESERVE);

        stage.committed = new Confirmation(saved.commandId(), saved.quote(), saved.confirmedAt());
        assertThat(billing.reserve(command)).isEqualTo(new Receipt(first.reservationId(), saved, true));
        ledger.check(196, 304, RESERVE);
    }

    @ParameterizedTest
    @EnumSource(value = Outcome.class, names = {"PENDING", "UNKNOWN"})
    void unresolvedWorkKeepsTheOriginalReservationUntilPublication(Outcome outcome) {
        var command = commandFor(offer(LECTURE));
        var first = confirm(command);
        var id = first.reservationId();
        stage.outcomes.put(id, new Fact(first.confirmation(), outcome, 5, null));
        var expected = new Resolution(outcome == Outcome.UNKNOWN ? UNKNOWN : PENDING, 0, false);
        assertThat(billing.reconcile(id)).isEqualTo(expected);
        assertThat(billing.reconcile(id)).isEqualTo(expected);
        assertThat(billing.reserve(command)).isEqualTo(new Receipt(id, first.confirmation(), true));
        assertThat(ledger.hold.terminal()).isNull();
        ledger.check(196, 304, RESERVE);

        stage.outcomes.put(id, new Fact(first.confirmation(), Outcome.DELIVERED, 6, UUID.randomUUID()));
        assertThat(billing.reconcile(id)).isEqualTo(new Resolution(SETTLED, 304, false));
        ledger.check(196, 0, RESERVE, COMMIT);
    }

    @Test
    void missingOrMismatchedEvidenceCannotConsumeTheOpenReservation() {
        var first = confirm(commandFor(offer(LECTURE)));
        var id = first.reservationId();
        when(clock.instant()).thenReturn(OFFERED.plusSeconds(60));
        assertThatThrownBy(() -> billing.reconcile(id)).isInstanceOfSatisfying(Rejected.class,
                error -> assertThat(error.reason()).isEqualTo(Failure.UNAVAILABLE)).hasNoCause();
        var saved = first.confirmation();
        // Same owner, command, offer and amount, but a different confirmation instant.
        var changed = new Confirmation(saved.commandId(), saved.quote(), saved.confirmedAt().plusSeconds(1));
        var transcript = UUID.randomUUID();
        stage.outcomes.put(id, new Fact(changed, Outcome.DELIVERED, 7, transcript));
        reconcileConflict(id);
        assertThat(ledger.hold.terminal()).isNull();
        ledger.check(196, 304, RESERVE);

        stage.outcomes.put(id, new Fact(saved, Outcome.DELIVERED, 7, transcript));
        assertThat(billing.reconcile(id)).isEqualTo(new Resolution(SETTLED, 304, false));
        ledger.check(196, 0, RESERVE, COMMIT);
    }

    @Test
    void matchingDeliveryUnderADifferentReservationIdCannotSettleTheHold() {
        var first = confirm(commandFor(offer(LECTURE)));
        var delivery = new Fact(first.confirmation(), Outcome.DELIVERED, 7, UUID.randomUUID());
        // Fault injection: a valid fact is indexed under the wrong billing reference.
        var wrongId = UUID.randomUUID();
        stage.outcomes.put(wrongId, delivery);
        reconcileConflict(wrongId);
        assertThat(ledger.hold.terminal()).isNull();
        ledger.check(196, 304, RESERVE);

        stage.outcomes.put(first.reservationId(), delivery);
        assertThat(billing.reconcile(first.reservationId())).isEqualTo(new Resolution(SETTLED, 304, false));
        assertThat(ledger.hold.terminal()).isEqualTo(delivery);
        ledger.check(196, 0, RESERVE, COMMIT);
    }

    @Test
    void deliveryReplayRequiresTheSameWinningVersionAndTranscript() {
        var first = confirm(commandFor(offer(LECTURE)));
        var id = first.reservationId();
        var winner = new Fact(first.confirmation(), Outcome.DELIVERED, 7, UUID.randomUUID());
        stage.outcomes.put(id, winner);
        assertThat(billing.reconcile(id)).isEqualTo(new Resolution(SETTLED, 304, false));

        stage.outcomes.put(id, new Fact(first.confirmation(), Outcome.DELIVERED, 8, winner.transcriptId()));
        reconcileConflict(id);
        stage.outcomes.put(id, new Fact(first.confirmation(), Outcome.DELIVERED, 7, UUID.randomUUID()));
        reconcileConflict(id);
        stage.outcomes.put(id, new Fact(first.confirmation(), Outcome.DELIVERED, 7, winner.transcriptId()));
        assertThat(billing.reconcile(id)).isEqualTo(new Resolution(SETTLED, 304, true));
        assertThat(ledger.hold.terminal()).isEqualTo(winner);
        ledger.check(196, 0, RESERVE, COMMIT);
    }

    @Test
    void reloadedCancellationReplaysButADifferentReleaseReasonConflicts() throws Exception {
        var first = confirm(commandFor(offer(LECTURE)));
        var id = first.reservationId();
        var winner = new Fact(first.confirmation(), Outcome.CANCELLED, 7, null);
        stage.outcomes.put(id, winner);
        assertThat(billing.reconcile(id)).isEqualTo(new Resolution(RELEASED, 0, false));

        byte[] saved = TranscriptionQuoteJson.newMapper().writeValueAsBytes(first.confirmation());
        var restored = TranscriptionQuoteJson.restore(saved, Confirmation.class);
        var reloaded = new Fact(restored, Outcome.CANCELLED, 7, null);
        assertThat(reloaded).isNotSameAs(winner).isEqualTo(winner);
        stage.outcomes.put(id, reloaded);
        assertThat(billing.reconcile(id)).isEqualTo(new Resolution(RELEASED, 0, true));

        stage.outcomes.put(id, new Fact(restored, Outcome.DEFINITIVE_FAILURE, 7, null));
        reconcileConflict(id);
        assertThat(ledger.hold.terminal()).isEqualTo(winner);
        ledger.check(500, 0, RESERVE, RELEASE);
    }

    @ParameterizedTest
    @EnumSource(value = Outcome.class, names = {"CANCELLED", "DEFINITIVE_FAILURE"})
    void unfinishedWorkReleasesOnceAndConflictingDeliveryCannotReverseIt(Outcome outcome) {
        var first = confirm(commandFor(offer(LECTURE)));
        var id = first.reservationId();
        var winner = new Fact(first.confirmation(), outcome, 7, null);
        stage.outcomes.put(id, winner);
        assertThat(billing.reconcile(id)).isEqualTo(new Resolution(RELEASED, 0, false));
        assertThat(billing.reconcile(id)).isEqualTo(new Resolution(RELEASED, 0, true));
        ledger.check(500, 0, RESERVE, RELEASE);

        // Fault injection: the reader disagrees with the saved terminal receipt.
        stage.outcomes.put(id, new Fact(first.confirmation(), Outcome.DELIVERED, 8, UUID.randomUUID()));
        reconcileConflict(id);
        assertThat(ledger.hold.terminal()).isEqualTo(winner);
        ledger.check(500, 0, RESERVE, RELEASE);
    }

    private TranscriptionQuote offer(AudioDuration duration) {
        var source = new Source(owner, UUID.randomUUID(), UUID.randomUUID(), 1, duration, UPLOADED, EXPIRES);
        stage.selections.put(source.recordingId(), new State(owner, source, null, null));
        var offer = estimates.estimateTranscription(source.recordingId());
        stage.selections.put(source.recordingId(), new State(owner, source, offer, null));
        return offer;
    }

    private Confirm commandFor(TranscriptionQuote offer) {
        return new Confirm(offer.source().recordingId(), offer.offerId(), UUID.randomUUID());
    }

    private Receipt confirm(Confirm command) {
        var first = billing.reserve(command);
        assertThat(first.replay()).isFalse();
        stage.committed = first.confirmation();
        assertThat(ledger.hold.id()).isEqualTo(first.reservationId());
        assertThat(ledger.hold.confirmation()).isEqualTo(first.confirmation());
        return first;
    }

    private void quoteRejected(Confirm command, TranscriptionQuoteService.Failure reason) {
        assertThatThrownBy(() -> billing.reserve(command)).isInstanceOfSatisfying(TranscriptionQuoteService.Rejected.class,
                error -> assertThat(error.reason()).isEqualTo(reason));
    }

    private void reconcileConflict(UUID id) {
        assertThatThrownBy(() -> billing.reconcile(id)).isInstanceOfSatisfying(Rejected.class,
                error -> assertThat(error.reason()).isEqualTo(Failure.CONFLICT));
    }

    /** One owner's selections and single committed confirmation, independent of the billing receipt. */
    private static final class Stage implements TranscriptionQuoteAuthority, TranscriptionOutcomeAuthority {
        private final Map<UUID, State> selections = new HashMap<>();
        private final Map<UUID, Fact> outcomes = new HashMap<>();
        private Confirmation committed;
        private boolean visible = true;

        @Override
        public Optional<State> forQuote(UUID recordingId) {
            var selected = selections.get(recordingId);
            if (!visible || selected == null) return Optional.empty();
            if (committed != null && committed.quote().equals(selected.offer())) {
                return Optional.of(new State(selected.actorId(), selected.source(), selected.offer(), committed));
            }
            return Optional.of(selected);
        }

        @Override
        public Optional<State> forConfirmation(Confirm command) {
            // Also surface an earlier use of the owner's command on a different recording.
            return forQuote(command.recordingId()).map(selected ->
                    committed != null && committed.commandId().equals(command.commandId())
                            ? new State(selected.actorId(), selected.source(), selected.offer(), committed)
                            : selected);
        }

        @Override
        public Fact read(UUID reservationId) {
            return Optional.ofNullable(outcomes.get(reservationId)).orElseThrow();
        }
    }

    /** Capture the service's actual balance and movement decisions. MySQL tests cover atomicity and locking. */
    private static final class Ledger implements TranscriptionBillingRepository {
        private final UUID owner;
        private final List<TokenTransactionType> movements = new ArrayList<>();
        private Funds funds = new Funds(500, 0);
        private Hold hold;
        private Runnable onFundsLocked = () -> {};

        private Ledger(UUID owner) {
            this.owner = owner;
        }

        @Override
        public Optional<Funds> lockFunds(UUID owner) {
            if (!this.owner.equals(owner)) return Optional.empty();
            onFundsLocked.run();
            return Optional.of(funds);
        }

        @Override
        public Optional<Hold> lockCommand(UUID owner, UUID command) {
            return Optional.ofNullable(hold).filter(saved -> saved.owner().equals(owner)
                    && saved.confirmation().commandId().equals(command));
        }

        @Override
        public void create(Hold hold) {
            assertThat(this.hold).isNull();
            this.hold = hold;
        }

        @Override
        public void finish(UUID id, Fact terminal) {
            assertThat(hold.id()).isEqualTo(id);
            assertThat(hold.terminal()).isNull();
            hold = new Hold(id, hold.confirmation(), terminal);
        }

        @Override
        public void recordMovement(Hold hold, TokenTransactionType type, Funds after) {
            assertThat(hold.id()).isEqualTo(this.hold.id());
            assertThat(hold.confirmation()).isEqualTo(this.hold.confirmation());
            movements.add(type);
            funds = after;
        }

        private void check(long available, long reserved, TokenTransactionType... expected) {
            assertThat(funds).isEqualTo(new Funds(available, reserved));
            assertThat(movements).containsExactly(expected);
        }
    }
}
