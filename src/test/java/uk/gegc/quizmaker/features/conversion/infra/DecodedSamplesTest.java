package uk.gegc.quizmaker.features.conversion.infra;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DecodedSamplesTest {
    private static final String COUNT = "lavfi.astats.Overall.Number_of_samples=";

    @Test
    void countsTheShortFinalFrameInsteadOfEstimatingDurationFromTimestamps() throws IOException {
        String report = "frame:0 pts:0 pts_time:0\n" + COUNT + "1024.000000\n"
                + "frame:1 pts:1024 pts_time:0.0213333\n" + COUNT + "1.000000\n";
        assertThat(DecodedSamples.read(new ByteArrayInputStream(report.getBytes(ISO_8859_1)), false).count())
                .isEqualTo(1025);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "unexpected", COUNT + "0", COUNT + "0.5", COUNT + "private",
            COUNT + "9223372036854775807"})
    void refusesPartialOrInvalidEvidenceWithoutEchoingIt(String lastCount) {
        String report = "frame:0\n" + COUNT + "1024\nframe:1\n" + lastCount;
        var input = new ByteArrayInputStream(report.getBytes(ISO_8859_1));
        assertThatThrownBy(() -> DecodedSamples.read(input, false)).isInstanceOf(IOException.class)
                .hasMessageNotContaining("private").hasNoCause();
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 1})
    void measuresWebmThroughTheLastSampleWithoutIncludingTheInitialOffset(long extraTick) throws IOException {
        // The printed seconds have insufficient precision to distinguish one sample at the limit.
        String report = "frame:0    pts:336     pts_time:0.007\n" + COUNT + "648.000000\n"
                + "frame:1    pts:" + (345_600_024 + extraTick) + " pts_time:7200\n" + COUNT + "312.000000\n";
        var decoded = DecodedSamples.read(new ByteArrayInputStream(report.getBytes(ISO_8859_1)), true);
        assertThat(decoded.count()).isEqualTo(960);
        assertThat(decoded.timelineTicks()).isEqualTo(345_600_000 + extraTick);
    }

    @Test
    void preservesOverlappingSamplesAndTheFurthestFrameEnd() throws IOException {
        String report = "frame:0 pts:-312 pts_time:-0.0065\n" + COUNT + "960\n"
                + "frame:1 pts:480 pts_time:0.01\n" + COUNT + "960\n"
                + "frame:2 pts:720 pts_time:0.015\n" + COUNT + "312\n";
        var decoded = DecodedSamples.read(new ByteArrayInputStream(report.getBytes(ISO_8859_1)), true);
        assertThat(decoded.count()).isEqualTo(2_232);
        assertThat(decoded.timelineTicks()).isEqualTo(1_752);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "pts:NOPTS", "pts:private", "pts:123invalid", "pts:9223372036854775807",
            "pts:9223372036854775700"})
    void rejectsMissingMalformedAndOverflowingWebmTiming(String timestamp) {
        String report = "frame:0 pts:-312\n" + COUNT + "960\nframe:1 " + timestamp + " pts_time:0\n" + COUNT + "1\n";
        var input = new ByteArrayInputStream(report.getBytes(ISO_8859_1));
        assertThatThrownBy(() -> DecodedSamples.read(input, true)).isInstanceOf(IOException.class)
                .hasMessageNotContaining("private").hasNoCause();
    }
}
