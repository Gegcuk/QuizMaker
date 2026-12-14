package uk.gegc.quizmaker.features.conversion.infra;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;

import static java.nio.charset.StandardCharsets.ISO_8859_1;

/** Count decoded samples in the selected track's time base before downsampling for transcription. */
final class DecodedSamples {
    private static final String KEY = "lavfi.astats.Overall.Number_of_samples";

    private DecodedSamples() { }

    static String filter(int sampleRate) {
        // Pin both sides of the counter. FFmpeg may otherwise resample during a required
        // sample format conversion (e.g. unsigned 8-bit WAV) before astats sees the audio.
        String nativeRate = "aformat=sample_rates=" + sampleRate;
        return nativeRate
                + ",astats=metadata=1:reset=1:measure_perchannel=none:measure_overall=Number_of_samples"
                + ",ametadata=print:key=" + KEY + ":file=-," + nativeRate;
    }

    static long read(InputStream input) throws IOException {
        long total = 0;
        try (var reader = new BufferedReader(new InputStreamReader(input, ISO_8859_1))) {
            String header;
            while ((header = reader.readLine()) != null) {
                String count = reader.readLine();
                if (!header.startsWith("frame:") || count == null || !count.startsWith(KEY + "=")) {
                    throw new IOException("Missing decoded sample count");
                }
                long samples = new BigDecimal(count.substring(KEY.length() + 1)).longValueExact();
                if (samples <= 0) {
                    throw new IOException("Invalid decoded sample count");
                }
                total = Math.addExact(total, samples);
            }
        } catch (NumberFormatException | ArithmeticException invalid) {
            throw new IOException("Invalid decoded sample count");
        }
        return total;
    }
}
