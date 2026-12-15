package uk.gegc.quizmaker.features.conversion.application;

import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.ConfigurationRef;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.ProviderTranscript;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Request;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Result;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.domain.ConversionException;
import uk.gegc.quizmaker.features.conversion.domain.ConversionResult;
import uk.gegc.quizmaker.features.conversion.domain.DocumentConverter;

import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/** Internal, authorized conversion only. The caller owns the exact local input stream and the stage. */
public interface RecordingConverter extends DocumentConverter {
    Conversion convert(Stage stage, InputStream input, StagePlan plan);

    @Override
    default ConversionResult convert(byte[] bytes) throws ConversionException {
        throw new ConversionException("Recording conversion requires the original stage context");
    }

    /** Trusted source revision and zero-based audio stream selection, never taken from a client filename. */
    record Stage(UUID recordingId, UUID sourceRevisionId, Format format, String mime, int audioStream,
                 UUID stageId, ConfigurationRef configuration, Instant deadline) {
        public Stage {
            Objects.requireNonNull(recordingId);
            Objects.requireNonNull(sourceRevisionId);
            Objects.requireNonNull(format);
            Objects.requireNonNull(mime);
            Objects.requireNonNull(stageId);
            Objects.requireNonNull(configuration);
            Objects.requireNonNull(deadline);
            if (audioStream < 0) {
                throw new IllegalArgumentException("Negative audio stream index");
            }
        }

        @Override public String toString() { return "RecordingStage[redacted]"; }
    }

    /** Offsets are relative to the start of the selected audio, with an exclusive end. */
    record Segment(Stage stage, int ordinal, Duration offset, Duration duration, long encodedBytes) {
        public Segment {
            Objects.requireNonNull(stage);
            if (ordinal < 1 || offset.isNegative() || duration.isNegative() || duration.isZero() || encodedBytes < 1) {
                throw new IllegalArgumentException("Invalid recording segment");
            }
        }
    }

    /**
     * The stage owner checks current access and provides exact retained evidence, a new dispatch ID
     * or a stop decision if the execution budget expires during the check.
     * An ID is not a permit. The transcription adapter still checks its dispatch authority.
     */
    @FunctionalInterface
    interface StagePlan {
        Decision resolve(Segment segment);
    }

    sealed interface Decision permits Dispatch, Part, Stop { }

    enum Stop implements Decision { DEADLINE }

    record Dispatch(UUID id) implements Decision {
        public Dispatch { Objects.requireNonNull(id); }
        @Override public String toString() { return "RecordingDispatch[redacted]"; }
    }

    record Part(Segment segment, Request request, Result result) implements Decision {
        public Part {
            var stage = segment.stage();
            var chunk = request.chunk();
            if (!stage.recordingId().equals(chunk.recordingId()) || segment.ordinal() != chunk.ordinal()
                    || !segment.duration().equals(chunk.duration()) || segment.encodedBytes() != chunk.encodedBytes()
                    || !stage.stageId().equals(request.invocation().stageId())
                    || !stage.configuration().equals(request.configuration()) || !stage.deadline().equals(request.deadline())
                    || !request.invocation().equals(result.invocation())) {
                throw new IllegalArgumentException("Inconsistent recording evidence");
            }
        }
    }

    enum Status {
        COMPLETE, INVALID_SOURCE, UNAVAILABLE, INVALID_EVIDENCE, DEADLINE, CANCELLED, FAILED, UNKNOWN_ACCEPTANCE
    }

    /** A complete conversion is provider output, never proof of publication, consent or payment. */
    record Conversion(Status status, List<Part> parts) {
        public Conversion {
            Objects.requireNonNull(status);
            parts = List.copyOf(parts);
            if (status == Status.COMPLETE && (parts.isEmpty()
                    || parts.stream().anyMatch(part -> !(part.result().outcome() instanceof ProviderTranscript)))) {
                throw new IllegalArgumentException("Incomplete recording output");
            }
        }

        public String text() {
            if (status != Status.COMPLETE) {
                throw new IllegalStateException("Only a complete conversion has combined text");
            }
            return parts.stream().map(part -> ((ProviderTranscript) part.result().outcome()).text())
                    .collect(Collectors.joining("\n"));
        }

        @Override public String toString() { return "RecordingConversion[" + status + "]"; }
    }
}
