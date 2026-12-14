package uk.gegc.quizmaker.features.conversion.infra;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.ISO_8859_1;

/** Native sample count and, for WebM, the selected track's span in the same time base. */
record DecodedSamples(long count, long timelineTicks) {
    private static final String KEY = "lavfi.astats.Overall.Number_of_samples";
    private static final Pattern PTS = Pattern.compile("\\spts:(-?\\d+)(?=\\s|$)");

    static String filter(int sampleRate, boolean webm) {
        // Pin both sides of the counter. FFmpeg may otherwise resample during a required
        // sample format conversion (e.g. unsigned 8-bit WAV) before astats sees the audio.
        String nativeRate = "aformat=sample_rates=" + sampleRate;
        return nativeRate
                + (webm ? ",asettb=1/sr" : "")
                + ",astats=metadata=1:reset=1:measure_perchannel=none:measure_overall=Number_of_samples"
                + ",ametadata=print:key=" + KEY + ":file=-," + nativeRate;
    }

    static DecodedSamples read(InputStream input, boolean webm) throws IOException {
        long total = 0;
        long earliest = Long.MAX_VALUE;
        long latestEnd = Long.MIN_VALUE;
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
                if (webm) {
                    // Use integer PTS, never the rounded pts_time or the whole container duration.
                    var timestamp = PTS.matcher(header);
                    if (!timestamp.find()) {
                        throw new IOException("Missing WebM frame timestamp");
                    }
                    long start = Long.parseLong(header, timestamp.start(1), timestamp.end(1), 10);
                    earliest = Math.min(earliest, start);
                    latestEnd = Math.max(latestEnd, Math.addExact(start, samples));
                }
            }
            long span = webm && total > 0 ? Math.subtractExact(latestEnd, earliest) : 0;
            return new DecodedSamples(total, span);
        } catch (NumberFormatException | ArithmeticException invalid) {
            throw new IOException("Invalid decoded audio measurement");
        }
    }
}
