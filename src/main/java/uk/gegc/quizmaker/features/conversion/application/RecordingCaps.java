package uk.gegc.quizmaker.features.conversion.application;

import uk.gegc.quizmaker.features.conversion.application.RecordingInspector.Failure;
import uk.gegc.quizmaker.features.conversion.config.RecordingLimitsProperties;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Objects;

/** Independent checks for private admission and subsequent inspection of the selected audio. */
public final class RecordingCaps {
    private final RecordingLimitsProperties limits;

    public RecordingCaps(RecordingLimitsProperties limits) {
        this.limits = Objects.requireNonNull(limits);
    }

    /**
     * Copy one recording, checking the caller's budget between reads. Borrow both streams.
     * Only a successful return proves EOF. The caller must discard partial output on any failure.
     */
    public <E extends Exception> long copy(InputStream input, OutputStream output, Checkpoint<E> budget)
            throws IOException, Rejected, E {
        byte[] buffer = new byte[32 * 1024];
        long bytes = 0;
        budget.check();
        while (true) {
            int requested = (int) Math.min(buffer.length, limits.maxBytes() - bytes + 1);
            int read = input.read(buffer, 0, requested);
            budget.check();
            if (read == -1) {
                if (bytes == 0) {
                    throw new Rejected(Failure.INVALID_SOURCE);
                }
                return bytes;
            }
            if (read <= 0 || read > requested) {
                throw new IOException("Invalid recording stream read");
            }
            bytes += read;
            if (bytes > limits.maxBytes()) {
                throw new Rejected(Failure.BYTE_LIMIT_EXCEEDED);
            }
            output.write(buffer, 0, read);
        }
    }

    @FunctionalInterface
    public interface Checkpoint<E extends Exception> {
        void check() throws E;
    }

    /** Compare in the measurement's own time base, before conversion to PCM frames or billing units. */
    public AudioDuration checkDuration(long ticks, int ticksPerSecond) throws Rejected {
        if (ticks <= 0 || ticksPerSecond <= 0) {
            throw new Rejected(Failure.INVALID_SOURCE);
        }
        if (ticks > Math.multiplyExact(limits.maxDuration().toSeconds(), ticksPerSecond)) {
            throw new Rejected(Failure.DURATION_LIMIT_EXCEEDED);
        }
        return new AudioDuration(ticks, ticksPerSecond);
    }

    /** Exact source seconds = ticks / ticksPerSecond, including rates such as 44,100 Hz. */
    public record AudioDuration(long ticks, int ticksPerSecond) {
        public AudioDuration {
            if (ticks <= 0 || ticksPerSecond <= 0) {
                throw new IllegalArgumentException("Invalid audio duration");
            }
        }
    }

    public static final class Rejected extends Exception {
        private final Failure failure;

        private Rejected(Failure failure) {
            this.failure = failure;
        }

        public Failure failure() {
            return failure;
        }
    }
}
