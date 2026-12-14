package uk.gegc.quizmaker.features.billing.application.impl;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.billing.application.TranscriptionMetrics;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.DispatchState;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Failure;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.ProviderTranscript;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Result;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
@Slf4j
public final class MicrometerTranscriptionMetrics implements TranscriptionMetrics {
    private static final String PREFIX = "quizmaker.transcription.";

    private final MeterRegistry registry;
    private final AtomicBoolean failureLogged = new AtomicBoolean();

    public MicrometerTranscriptionMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    @Override
    public void provider(Occurrence occurrence, Attempt attempt, Result result, Duration elapsed,
                         @Nullable Long reportedProviderTokens) {
        observe(occurrence, "provider", () -> {
            if (attempt == null || result == null || elapsed == null || elapsed.isNegative()) {
                return;
            }
            String outcome = result.outcome() instanceof Failure failure ? failure.name()
                    : result.outcome() instanceof ProviderTranscript ? "TRANSCRIPT" : "UNKNOWN_ACCEPTANCE";
            boolean reported = result.dispatchState() == DispatchState.DISPATCHED
                    && reportedProviderTokens != null && reportedProviderTokens >= 0;
            Timer.builder(PREFIX + "provider.duration")
                    .description("Elapsed time and outcomes of transcription attempts")
                    .tags("attempt", attempt.name(), "dispatch", result.dispatchState().name(),
                            "outcome", outcome, "usage", reported ? "reported" : "absent")
                    .register(registry).record(elapsed);
            if (reported) {
                DistributionSummary.builder(PREFIX + "provider.tokens")
                        .description("Provider-reported transcription usage")
                        .baseUnit("tokens")
                        .tag("attempt", attempt.name())
                        .register(registry).record(reportedProviderTokens);
            }
        });
    }

    @Override
    public void stageFinished(Occurrence occurrence, StageOutcome outcome, Duration elapsed) {
        observe(occurrence, "stage", () -> {
            if (outcome != null && elapsed != null && !elapsed.isNegative()) {
                Timer.builder(PREFIX + "stage.duration")
                        .description("Time from first execution to a terminal transcription outcome")
                        .tag("outcome", outcome.name())
                        .register(registry).record(elapsed);
            }
        });
    }

    @Override
    public void offered(Occurrence occurrence, TranscriptionQuote quote) {
        observe(occurrence, "offer", () -> {
            if (quote != null) {
                billingTokens("offered", quote.amount());
                var duration = quote.source().duration();
                DistributionSummary.builder(PREFIX + "source.seconds")
                        .description("Selected source audio length at offer time")
                        .baseUnit("seconds")
                        .register(registry).record((double) duration.ticks() / duration.ticksPerSecond());
            }
        });
    }

    @Override
    public void billing(Occurrence occurrence, BillingOutcome outcome) {
        observe(occurrence, "billing", () -> {
            if (outcome != null) {
                Counter.builder(PREFIX + "billing.outcomes")
                        .description("Transcription billing observations without a committed debit")
                        .tag("outcome", outcome.name())
                        .register(registry).increment();
            }
        });
    }

    @Override
    public void settled(Occurrence occurrence, long committedBillingTokens) {
        observe(occurrence, "settlement", () -> {
            if (committedBillingTokens > 0) {
                billingTokens("settled", committedBillingTokens);
            }
        });
    }

    private void billingTokens(String fact, long tokens) {
        DistributionSummary.builder(PREFIX + "billing.tokens")
                .description("Whole user billing tokens on stored offers and committed settlements")
                .baseUnit("tokens")
                .tag("fact", fact)
                .register(registry).record(tokens);
    }

    private void observe(Occurrence occurrence, String event, Runnable record) {
        try {
            if (occurrence == Occurrence.FIRST) {
                record.run();
            } else if (occurrence == Occurrence.REPLAY) {
                Counter.builder(PREFIX + "replays")
                        .description("Observations identified as repeats by the recording stage")
                        .tag("event", event)
                        .register(registry).increment();
            }
        } catch (RuntimeException ignored) {
            if (failureLogged.compareAndSet(false, true)) {
                log.warn("Could not record a transcription metric");
            }
        }
    }
}
