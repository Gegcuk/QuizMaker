package uk.gegc.quizmaker.features.conversion.application;

import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Request;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Result;

import java.util.Objects;
import java.util.Optional;

/** The recording stage owns one shared dispatch budget across all chunks, workers and retries. */
public interface TranscriptionDispatchAuthority {
    /**
     * Check current access and look up the original dispatch without reserving a call.
     * Return the saved request and result only for an authorized exact replay. Withhold
     * denied or conflicting requests without revealing the original evidence. The
     * adapter repeats this check on preparation failure to observe concurrent results.
     * Empty never grants a dispatch permit.
     */
    Optional<Withheld> lookup(Request request);

    /**
     * Recheck access, request identity and recording state atomically after preparation.
     * Claim this exact request once, returning after the decision commits. Only the
     * stage owner may authorize a new dispatch ID following a confirmed temporary rejection.
     * Identify a segment by recording ID, stage ID and ordinal across preparations.
     * A new audio revision changes the exact request but cannot reset the recording budget.
     * Withhold the permit for cancellation, exhaustion, conflicting inputs or any
     * unresolved dispatch on this recording, including one for a different chunk.
     * A granted permit with no recorded outcome remains unresolved until reconciled.
     * An exact replay can return the original evidence without contacting the provider again.
     */
    Decision claim(Request request);

    sealed interface Decision permits Permit, Withheld { }

    enum Permit implements Decision { GRANTED }

    record Withheld(Request request, Result evidence) implements Decision {
        public Withheld {
            Objects.requireNonNull(request, "request");
            Objects.requireNonNull(evidence, "evidence");
        }
    }
}
