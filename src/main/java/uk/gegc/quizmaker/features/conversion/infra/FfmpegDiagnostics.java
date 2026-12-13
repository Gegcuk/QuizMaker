package uk.gegc.quizmaker.features.conversion.infra;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.CharBuffer;
import java.util.Arrays;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.ISO_8859_1;

/** Reduce stderr to a failure category. Neither raw diagnostics nor exit codes are client-facing. */
enum FfmpegDiagnostics {
    NONE, INVALID_INPUT, UNAVAILABLE;

    // Exit codes differ across FFmpeg versions. A failed output or local resource takes
    // precedence over a decoder error, including when flushing a partially written file.
    private static final Pattern LOCAL = Pattern.compile(
            "error (opening output|writing|closing file|muxing|submitting a packet to the muxer)"
                    + "|file too large|no space left on device|disk quota exceeded|read-only file system"
                    + "|permission denied|input/output error|cannot allocate memory|too many open files"
                    + "|resource temporarily unavailable|audio\\.pcm:|file 'audio\\.pcm' already exists",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SOURCE = Pattern.compile(
            "invalid data|invalid (audio|packet|frame|header|sample|stream)|corrupt|truncated|partial file"
                    + "|error (while )?(decoding|parsing|reading header)|file ended prematurely|header missing"
                    + "|moov atom not found|could not find codec parameters|unsupported codec|unknown decoder"
                    + "|not on whitelist", Pattern.CASE_INSENSITIVE);

    static FfmpegDiagnostics read(InputStream stream) throws IOException {
        // Carry split markers between reads, even if a diagnostic line is arbitrarily long.
        final int overlap = 96;
        char[] buffer = new char[4096];
        boolean source = false;
        boolean local = false;
        int kept = 0;
        try (var reader = new InputStreamReader(stream, ISO_8859_1)) {
            int count;
            while ((count = reader.read(buffer, kept, buffer.length - kept)) != -1) {
                int length = kept + count;
                var window = CharBuffer.wrap(buffer, 0, length);
                local |= LOCAL.matcher(window).find();
                source |= SOURCE.matcher(window).find();
                kept = Math.min(overlap, length);
                System.arraycopy(buffer, length - kept, buffer, 0, kept);
            }
            if (kept == 0) {
                return NONE;
            }
            return source && !local ? INVALID_INPUT : UNAVAILABLE;
        } finally {
            Arrays.fill(buffer, '\0');
        }
    }
}
