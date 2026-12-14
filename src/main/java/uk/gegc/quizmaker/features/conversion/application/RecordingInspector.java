package uk.gegc.quizmaker.features.conversion.application;

import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;

import java.io.InputStream;
import java.time.Instant;
import java.util.Objects;

/** Local inspection only. The caller owns the stream and supplies the original inspection deadline. */
@FunctionalInterface
public interface RecordingInspector {
    Result inspect(Request request, InputStream input);

    /** The expected container and MIME are claims to verify against the bytes. */
    record Request(Format format, String mime, int audioStream, Instant deadline) {
        public Request {
            Objects.requireNonNull(format);
            Objects.requireNonNull(mime);
            Objects.requireNonNull(deadline);
            if (audioStream < 0) {
                throw new IllegalArgumentException("Negative audio stream index");
            }
        }

        @Override public String toString() { return "RecordingInspectionRequest[redacted]"; }
    }

    sealed interface Result permits Verified, Failure { }

    /** Properties of the inspected bytes only. Carries no authority to read, publish or transcribe. */
    record Verified(Format format, String mime, int audioStream, long measuredBytes,
                    RecordingCaps.AudioDuration duration) implements Result {
        public Verified {
            Objects.requireNonNull(format);
            Objects.requireNonNull(mime);
            Objects.requireNonNull(duration);
            if (audioStream < 0 || measuredBytes <= 0) {
                throw new IllegalArgumentException("Invalid recording measurement");
            }
        }

        @Override public String toString() { return "VerifiedRecording[redacted]"; }
    }

    enum Failure implements Result {
        INVALID_UPLOAD, UNSUPPORTED_TYPE, INVALID_SOURCE, BYTE_LIMIT_EXCEEDED, DURATION_LIMIT_EXCEEDED,
        INVALID_CONTEXT, DEADLINE, CANCELLED, UNAVAILABLE
    }
}
