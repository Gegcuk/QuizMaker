package uk.gegc.quizmaker.features.conversion.application;

import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.AudioChunk;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Request;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;
import java.util.Optional;

/** Opens the exact, already authorized audio revision prepared by the media converter. */
@FunctionalInterface
public interface PreparedAudioSource {
    /**
     * Resolve the complete recording/chunk identity within the supplied stage deadline.
     * Return empty for missing or invalid audio. The caller closes the bounded local stream.
     * The preparation owner verifies the audio format and excludes video tracks.
     */
    Optional<PreparedAudio> open(Request request) throws IOException;

    enum Format { MP3, M4A, WAV, MP4, WEBM }

    record PreparedAudio(AudioChunk chunk, Format format, InputStream stream) implements AutoCloseable {
        public PreparedAudio {
            Objects.requireNonNull(chunk, "chunk");
            Objects.requireNonNull(format, "format");
            Objects.requireNonNull(stream, "stream");
        }

        @Override public void close() throws IOException { stream.close(); }
        @Override public String toString() { return "PreparedAudio[redacted]"; }
    }
}
