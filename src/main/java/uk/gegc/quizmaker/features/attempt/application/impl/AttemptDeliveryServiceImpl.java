package uk.gegc.quizmaker.features.attempt.application.impl;

import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands;
import uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;

import static uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.Reason.INACTIVE;

@Service
public class AttemptDeliveryServiceImpl implements AttemptDeliveryService {
    private record Delivery(View view, @Nullable Instant sequentialStartedAt) { }

    private final AttemptReadFactsService facts;
    private final TransactionTemplate transaction;
    private final MeterRegistry metrics;
    private final java.time.Clock clock;
    private final ParticipantViewMediaReader media;
    private final PracticeLanguageProjection languages;

    public AttemptDeliveryServiceImpl(AttemptReadFactsService facts, PlatformTransactionManager manager, MeterRegistry metrics,
                                     java.time.Clock clock, PracticeLanguageProjection languages) {
        this(facts, manager, metrics, clock, null, languages);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public AttemptDeliveryServiceImpl(AttemptReadFactsService facts, PlatformTransactionManager manager, MeterRegistry metrics,
                                     java.time.Clock clock, @org.springframework.lang.Nullable ParticipantViewMediaReader media,
                                     PracticeLanguageProjection languages) {
        this.facts = facts; this.metrics = metrics; this.clock = clock;
        this.media = media == null ? new InitialParticipantViewMediaReader() : media;
        this.languages = languages;
        this.transaction = AttemptTransactions.readCommitted(manager);
        this.transaction.setReadOnly(true);
    }

    @Override public View read(UUID attemptId) {
        AttemptTransactions.requireCompatible(transaction.getTransactionManager(), false);
        Timer.Sample timer = Timer.start();
        String outcome = "unavailable";
        try {
            var result = ParticipantViewMediaReader.withCurrentImages(media, current -> {
                var receivedAt = clock.instant();
                return transaction.execute(status -> {
                    try { return readAuthorized(attemptId, receivedAt, current); }
                    catch (RuntimeException failure) { throw AttemptReadFailures.translate(failure); }
                });
            });
            outcome = "delivered";
            if (result.sequentialStartedAt() != null) recordActiveAge(result.sequentialStartedAt());
            return result.view();
        } catch (RuntimeException failure) {
            var safe = AttemptReadFailures.translate(failure);
            outcome = safe.reason().name().toLowerCase(Locale.ROOT);
            throw safe;
        } finally {
            try { timer.stop(Timer.builder("quizmaker.attempt.delivery")
                    .tags("version", "1", "outcome", outcome).register(metrics)); }
            catch (RuntimeException ignored) { /* telemetry cannot change delivery or expose content */ }
        }
    }

    private void recordActiveAge(Instant startedAt) {
        // Sample execution age only for the final authorized delivery.
        try {
            DistributionSummary.builder("quizmaker.attempt.delivery.active.age")
                    .baseUnit("seconds").tag("version", "1").register(metrics)
                    .record(Math.max(0, Duration.between(startedAt, clock.instant()).toSeconds()));
        } catch (RuntimeException ignored) { /* optional telemetry never changes disclosure */ }
    }

    private Delivery readAuthorized(UUID attemptId, Instant receivedAt, ParticipantViewMediaReader current) {
        var saved = facts.read(attemptId, AttemptReadFactsService.Purpose.ACTIVE_DELIVERY, receivedAt);
        var granted = saved.access();
        var state = granted.lifecycle().state();
        if (state.execution() != AttemptLifecycle.Execution.IN_PROGRESS) throw new AttemptDeliveryException(INACTIVE);
        var participant = ParticipantFormProjector.project(saved.form(), saved.revision(), saved.order(), saved.contracts());
        participant = new uk.gegc.quizmaker.features.attempt.domain.model.form.ParticipantForm(participant.id(), participant.schemaVersion(),
                participant.items().stream().filter(i -> saved.visible(i.id())).toList());
        var visible = participant.items().stream().map(uk.gegc.quizmaker.features.attempt.domain.model.form.ParticipantForm.Item::id)
                .collect(java.util.stream.Collectors.toSet());
        var images = ParticipantFormMedia.read(current, attemptId, saved.form(), saved.revision(), participant, visible, false);
        var localized = languages.apply(saved, participant, null);
        var context = new AttemptCommands.Context(AttemptCommands.Access.VERIFIED, saved.policy(), state,
                granted.stateVersion(), null, null);
        var view = new View(attemptId, granted.stateVersion(), localized.form(), saved.oneAtATime()
                ? CurrentItemDelivery.actions(saved) : AttemptCommands.allowedActions(context).actions(),
                saved.oneAtATime() ? saved.navigation().cursor() : null, images, localized.language(), localized.originalItems());
        return new Delivery(view, saved.oneAtATime() ? granted.lifecycle().startedAt() : null);
    }
}
