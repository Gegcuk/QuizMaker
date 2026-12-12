package uk.gegc.quizmaker.features.conversion.application;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Provider boundary for transcribing one prepared audio chunk. */
public interface MediaTranscriptionService {
    int CONTRACT_VERSION = 1;

    /**
     * Use the supplied stage deadline and report evidence for the supplied invocation. An invocation
     * authorizes at most one physical provider call. The stage owner resolves previous outcomes and
     * authorizes each additional dispatch with a distinct ID. An invocation ID does not imply provider
     * idempotency. Adapters must classify failures here without returning provider exceptions or bodies.
     * Local cancellation or a timeout with uncertain remote acceptance must preserve that uncertainty.
     */
    Result transcribe(Request request);

    /** The stage ID is shared by all chunks and dispatches in one transcription execution. */
    record Invocation(int contractVersion, UUID stageId, UUID dispatchId) {
        public Invocation {
            if (contractVersion != CONTRACT_VERSION) {
                throw new IllegalArgumentException("Unsupported transcription contract version");
            }
            Objects.requireNonNull(stageId, "stageId");
            Objects.requireNonNull(dispatchId, "dispatchId");
        }

        @Override public String toString() { return "TranscriptionInvocation[redacted]"; }
    }

    /**
     * Identifies immutable prepared audio and its declared encoded size and duration. The adapter
     * checks the actual bytes against the declared size and its provider's request bounds.
     */
    record AudioChunk(UUID recordingId, int ordinal, UUID audioRevisionId, long encodedBytes, Duration duration) {
        public AudioChunk {
            Objects.requireNonNull(recordingId, "recordingId");
            Objects.requireNonNull(audioRevisionId, "audioRevisionId");
            Objects.requireNonNull(duration, "duration");
            if (ordinal < 1 || encodedBytes < 1 || duration.isNegative() || duration.isZero()) {
                throw new IllegalArgumentException("Audio chunk requires positive order, byte size and duration");
            }
        }

        @Override public String toString() { return "TranscriptionAudioChunk[redacted]"; }
    }

    /** Identifies the exact adapter configuration without carrying provider credentials or settings. */
    record ConfigurationRef(UUID id, int version) {
        public ConfigurationRef {
            Objects.requireNonNull(id, "id");
            if (version < 1) {
                throw new IllegalArgumentException("Transcription configuration version must be positive");
            }
        }

        @Override public String toString() { return "TranscriptionConfiguration[redacted]"; }
    }

    /** The caller supplies the same absolute stage deadline for every chunk and retry. */
    record Request(Invocation invocation, AudioChunk chunk, ConfigurationRef configuration, Instant deadline) {
        public Request {
            Objects.requireNonNull(invocation, "invocation");
            Objects.requireNonNull(chunk, "chunk");
            Objects.requireNonNull(configuration, "configuration");
            Objects.requireNonNull(deadline, "deadline");
        }

        @Override public String toString() { return "TranscriptionRequest[redacted]"; }
    }

    /** Physical dispatch evidence. DISPATCHED alone establishes neither provider acceptance nor a charge. */
    enum DispatchState { NOT_DISPATCHED, DISPATCHED, UNKNOWN }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.WRAPPER_OBJECT)
    @JsonSubTypes({
            @JsonSubTypes.Type(value = ProviderTranscript.class, name = "TRANSCRIPT"),
            @JsonSubTypes.Type(value = Failure.class, name = "FAILURE"),
            @JsonSubTypes.Type(value = UnknownAcceptance.class, name = "UNKNOWN_ACCEPTANCE")
    })
    sealed interface Outcome permits ProviderTranscript, Failure, UnknownAcceptance { }

    /**
     * Model identity and request ID reported by the provider for this dispatch. The adapter preserves
     * returned values verbatim and leaves omitted values absent.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ProviderProvenance(String reportedModel, String providerRequestId) {
        public ProviderProvenance {
            if (reportedModel == null && providerRequestId == null) {
                throw new IllegalArgumentException("Provider provenance requires a reported model or request ID");
            }
            if ((reportedModel != null && reportedModel.isBlank())
                    || (providerRequestId != null && providerRequestId.isBlank())) {
                throw new IllegalArgumentException("Provider provenance values must be nonblank when present");
            }
        }

        @Override public String toString() { return "ProviderProvenance[redacted]"; }
    }

    /** Provider output only. Delivery requires separately committed, owner-readable text. */
    record ProviderTranscript(String text,
                              @JsonInclude(JsonInclude.Include.NON_NULL) ProviderProvenance provenance) implements Outcome {
        public ProviderTranscript {
            Objects.requireNonNull(text, "text");
        }

        public ProviderTranscript(String text) {
            this(text, null);
        }

        @Override public String toString() { return "ProviderTranscript[redacted]"; }
    }

    /** A known failure. A temporary failure alone does not authorize another paid dispatch. */
    enum Failure implements Outcome {
        INVALID_INPUT,
        TEMPORARY_FAILURE,
        PERMANENT_FAILURE,
        DEADLINE_BEFORE_DISPATCH,
        CANCELLED_BEFORE_DISPATCH
    }

    /** The provider may have accepted the call. Resolve the outcome before repeating the work. */
    enum UnknownAcceptance implements Outcome { INSTANCE }

    record Result(Invocation invocation, DispatchState dispatchState, Outcome outcome) {
        public Result {
            Objects.requireNonNull(invocation, "invocation");
            Objects.requireNonNull(dispatchState, "dispatchState");
            Objects.requireNonNull(outcome, "outcome");

            if (outcome instanceof ProviderTranscript && dispatchState != DispatchState.DISPATCHED) {
                throw new IllegalArgumentException("Provider transcript requires confirmed dispatch");
            }
            if ((dispatchState == DispatchState.UNKNOWN && outcome != UnknownAcceptance.INSTANCE)
                    || (dispatchState == DispatchState.NOT_DISPATCHED && outcome == UnknownAcceptance.INSTANCE)) {
                throw new IllegalArgumentException("Provider acceptance and dispatch evidence disagree");
            }
            if ((outcome == Failure.DEADLINE_BEFORE_DISPATCH || outcome == Failure.CANCELLED_BEFORE_DISPATCH)
                    && dispatchState != DispatchState.NOT_DISPATCHED) {
                throw new IllegalArgumentException("Pre-dispatch failure requires evidence that no call was sent");
            }
        }

        @Override public String toString() { return "TranscriptionResult[redacted]"; }
    }
}
