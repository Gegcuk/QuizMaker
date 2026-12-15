package uk.gegc.quizmaker.features.recording.application;

import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Source;

import java.util.UUID;

/** Local authoritative stage facts under the caller's recording lock. No remote I/O.
 * A pre-confirmation source has an explicit PENDING fact. Missing evidence must fail.
 * DELIVERED requires durable owner-readable text. FAILED means definitive technical failure.
 */
@FunctionalInterface
public interface RecordingLifecycleAuthority {
    Fact lock(Source source);

    enum Outcome { PENDING, RUNNING, UNKNOWN, FAILED, INVALID, CANCELLED, DELIVERED }

    record Fact(int schema, Source source, long version, Outcome outcome,
                boolean recoveryRequired, UUID transcriptId) {
        @Override public String toString() { return "RecordingLifecycleFact[redacted]"; }
    }
}
