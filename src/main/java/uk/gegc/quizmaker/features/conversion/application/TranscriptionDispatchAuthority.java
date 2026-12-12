package uk.gegc.quizmaker.features.conversion.application;

import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Request;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Result;

import java.util.Objects;

/** The recording stage owns one shared dispatch budget across all chunks, workers and retries. */
@FunctionalInterface
public interface TranscriptionDispatchAuthority {
    /**
     * Atomically claim this exact request once, returning after the decision commits. Only the
     * stage owner may authorize a new dispatch ID following a confirmed temporary rejection.
     * Withhold the permit for cancellation, exhaustion, conflicting inputs or unresolved work.
     * An exact replay can return the original evidence without contacting the provider again.
     */
    Decision claim(Request request);

    sealed interface Decision permits Permit, Withheld { }

    enum Permit implements Decision { GRANTED }

    record Withheld(Result evidence) implements Decision {
        public Withheld {
            Objects.requireNonNull(evidence, "evidence");
        }
    }
}
