package uk.gegc.quizmaker.features.conversion.infra;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.assertj.core.api.Assertions.assertThat;

class FfmpegDiagnosticsTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "[out#0/s16le] Error writing trailer: File too large",
            "av_interleaved_write_frame(): No space left on device",
            "audio.pcm: Permission denied",
            "input: Input/output error",
            "Cannot allocate memory",
            "Unexpected process failure"
    })
    void avoidsBlamingTheSourceForLocalOrUnknownFailures(String message) throws IOException {
        assertThat(classify(message)).isEqualTo(FfmpegDiagnostics.UNAVAILABLE);
    }

    @Test
    void drainsLongDiagnosticsAndGivesWriteFailurePrecedenceAcrossReadBoundaries() throws IOException {
        String prefix = "corrupt input packet in stream 0";
        String diagnostic = prefix + "x".repeat(4090 - prefix.length()) + "Error writing trailer"
                + "z".repeat(65536);
        assertThat(classify(diagnostic)).isEqualTo(FfmpegDiagnostics.UNAVAILABLE);
    }

    @Test
    void recognizesLateCorruptionAndDistinguishesAnEmptyStream() throws IOException {
        assertThat(classify("x".repeat(65536) + "Invalid data found when processing input"))
                .isEqualTo(FfmpegDiagnostics.INVALID_INPUT);
        assertThat(classify("")).isEqualTo(FfmpegDiagnostics.NONE);
    }

    private FfmpegDiagnostics classify(String diagnostic) throws IOException {
        var stream = new ByteArrayInputStream(diagnostic.getBytes(ISO_8859_1));
        var classification = FfmpegDiagnostics.read(stream);
        assertThat(stream.available()).isZero();
        return classification;
    }
}
