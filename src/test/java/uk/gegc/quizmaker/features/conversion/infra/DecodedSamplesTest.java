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
        assertThat(DecodedSamples.read(new ByteArrayInputStream(report.getBytes(ISO_8859_1)))).isEqualTo(1025);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "unexpected", COUNT + "0", COUNT + "0.5", COUNT + "private",
            COUNT + "9223372036854775807"})
    void refusesPartialOrInvalidEvidenceWithoutEchoingIt(String lastCount) {
        String report = "frame:0\n" + COUNT + "1024\nframe:1\n" + lastCount;
        var input = new ByteArrayInputStream(report.getBytes(ISO_8859_1));
        assertThatThrownBy(() -> DecodedSamples.read(input)).isInstanceOf(IOException.class)
                .hasMessageNotContaining("private").hasNoCause();
    }
}
