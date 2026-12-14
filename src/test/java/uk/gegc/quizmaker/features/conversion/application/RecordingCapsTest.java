package uk.gegc.quizmaker.features.conversion.application;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps.AudioDuration;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps.Rejected;
import uk.gegc.quizmaker.features.conversion.config.RecordingLimitsProperties;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static uk.gegc.quizmaker.features.conversion.application.RecordingInspector.Failure.*;

class RecordingCapsTest {
    private static final long MAX_BYTES = 250_000_000L;
    private final RecordingCaps caps = new RecordingCaps(new RecordingLimitsProperties(null, null, null));

    @ParameterizedTest
    @ValueSource(longs = {1, 240_000_000L, MAX_BYTES, MAX_BYTES + 1, Long.MAX_VALUE})
    void copiesOnlyBoundedInputAndProbesAtMostOneExtraByte(long length) throws Exception {
        var input = new InputStream() {
            long consumed;
            int largestRequest;
            boolean eof;

            @Override public int read() { throw new AssertionError("Expected buffered reads"); }

            @Override public int read(byte[] buffer, int offset, int count) {
                largestRequest = Math.max(largestRequest, count);
                if (consumed == length) {
                    eof = true;
                    return -1;
                }
                int read = (int) Math.min(count, length - consumed);
                consumed += read;
                return read;
            }
        };
        var output = new OutputStream() {
            long written;
            @Override public void write(int value) { throw new AssertionError("Expected buffered writes"); }
            @Override public void write(byte[] buffer, int offset, int count) { written += count; }
        };
        if (length > MAX_BYTES) {
            var rejected = assertThrows(Rejected.class, () -> caps.copy(input, output, () -> { }));
            assertThat(rejected.failure()).isEqualTo(BYTE_LIMIT_EXCEEDED);
            assertThat(input.consumed).isEqualTo(MAX_BYTES + 1);
            assertThat(output.written).isPositive().isLessThanOrEqualTo(MAX_BYTES);
            assertThat(input.eof).isFalse();
        } else {
            assertThat(caps.copy(input, output, () -> { })).isEqualTo(length);
            assertThat(output.written).isEqualTo(length);
            assertThat(input.eof).isTrue();
        }
        assertThat(input.largestRequest).isBetween(1, 64 * 1024);
    }

    @Test
    void preservesShortReadsAndRejectsEmptyOrStalledInput() throws Exception {
        var shortReads = new ByteArrayInputStream(new byte[]{4, 5, 6}) {
            @Override public int read(byte[] buffer, int offset, int count) {
                return super.read(buffer, offset, 1);
            }
        };
        var output = new ByteArrayOutputStream();
        assertThat(caps.copy(shortReads, output, () -> { })).isEqualTo(3);
        assertThat(output.toByteArray()).containsExactly(4, 5, 6);
        assertThat(assertThrows(Rejected.class, () -> caps.copy(shortReads, output, () -> { })).failure())
                .isEqualTo(INVALID_SOURCE);
        var stalled = new ByteArrayInputStream(new byte[]{1}) {
            @Override public int read(byte[] buffer, int offset, int count) { return 0; }
        };
        assertThatThrownBy(() -> caps.copy(stalled, output, () -> { })).isInstanceOf(IOException.class);
    }

    @Test
    void stopsAfterABudgetFailureWithoutPublishingThePendingBuffer() {
        var checks = new AtomicInteger();
        var output = new ByteArrayOutputStream();
        var input = new ByteArrayInputStream(new byte[]{1});
        var expired = new IOException("Expired");
        assertThatThrownBy(() -> caps.copy(input, output, () -> {
            if (checks.incrementAndGet() == 2) {
                throw expired;
            }
        })).isSameAs(expired);
        assertThat(input.available()).isZero();
        assertThat(output.size()).isZero();
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 16_000, 44_100, 48_000, 1_000_000_000, Integer.MAX_VALUE})
    void preservesSourceTicksAndRejectsOneExtraTickOrSecond(int rate) throws Exception {
        long maximum = 7_200L * rate;
        for (long ticks : new long[]{1, 1_820L * rate, maximum - 1, maximum}) {
            assertThat(caps.checkDuration(ticks, rate)).isEqualTo(new AudioDuration(ticks, rate));
        }
        for (long ticks : new long[]{maximum + 1, maximum + rate, Long.MAX_VALUE}) {
            assertThat(assertThrows(Rejected.class, () -> caps.checkDuration(ticks, rate)).failure())
                    .isEqualTo(DURATION_LIMIT_EXCEEDED);
        }
    }

    @ParameterizedTest
    @CsvSource({"0,16000", "-1,16000", "1,0", "1,-1"})
    void refusesUnknownOrImpossibleMeasurements(long ticks, int rate) {
        assertThat(assertThrows(Rejected.class, () -> caps.checkDuration(ticks, rate)).failure())
                .isEqualTo(INVALID_SOURCE);
        assertThatThrownBy(() -> new AudioDuration(ticks, rate)).isInstanceOf(IllegalArgumentException.class);
    }
}
