package uk.gegc.quizmaker.features.conversion;

import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.assertj.core.api.Assertions.assertThat;

/** Synthetic inputs shared by upload validation and the recording workflow. */
public final class RecordingSamples {
    private RecordingSamples() {}

    /** Sparse 16 kHz mono PCM with a distinct little-endian sample at the start of each second. */
    public static void writeWave(Path source, int size, int samples) throws IOException {
        int padding = size - 52 - samples * 2;
        if (padding < 0 || padding % 2 != 0) throw new IllegalArgumentException("Invalid RIFF padding");
        try (var wave = new RandomAccessFile(source.toFile(), "rw")) {
            wave.setLength(0);
            wave.write(ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                    .put("RIFF".getBytes(US_ASCII)).putInt(size - 8).put("WAVEfmt ".getBytes(US_ASCII))
                    .putInt(16).putShort((short) 1).putShort((short) 1).putInt(16_000).putInt(32_000)
                    .putShort((short) 2).putShort((short) 16).put("JUNK".getBytes(US_ASCII)).putInt(padding).array());
            wave.seek(44 + padding);
            wave.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                    .put("data".getBytes(US_ASCII)).putInt(samples * 2).array());
            long pcmStart = wave.getFilePointer();
            wave.setLength(size);
            for (int frame = 0; frame < samples; frame += 16_000) {
                wave.seek(pcmStart + 2L * frame);
                wave.writeShort(Short.reverseBytes((short) (frame / 16_000 + 1)));
            }
        }
    }

    public static byte[] recording(Path root, Format format, boolean video, int audioTracks) throws Exception {
        var args = new ArrayList<>(List.of("ffmpeg", "-nostdin", "-v", "error"));
        if (video) {
            args.addAll(List.of("-f", "lavfi", "-i", "color=s=32x32:d=0.5"));
        }
        for (int i = 0; i < audioTracks; i++) {
            String tone = i == 0 ? "frequency=440:duration=0.5" : "frequency=880:duration=0.75";
            args.addAll(List.of("-f", "lavfi", "-i", "sine=" + tone + ":sample_rate=16000"));
        }
        for (int i = 0; i < audioTracks + (video ? 1 : 0); i++) {
            args.addAll(List.of("-map", Integer.toString(i)));
        }
        if (video) {
            args.addAll(List.of("-c:v", format == Format.WEBM ? "libvpx-vp9" : "mpeg4", "-threads", "1"));
        }
        String filename = "synthetic." + format.name().toLowerCase(Locale.ROOT);
        if (format == Format.MP4 && audioTracks > 0) {
            args.addAll(List.of("-metadata:s:a:0", "language=eng"));
            if (audioTracks == 2) args.addAll(List.of("-metadata:s:a:1", "language=rus"));
        }
        args.add(filename);
        var builder = new ProcessBuilder(args).directory(root.toFile())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().clear();
        Process process = builder.start();
        try {
            assertThat(process.waitFor(90, TimeUnit.SECONDS)).isTrue();
            assertThat(process.exitValue()).as("Generate %s", filename).isZero();
            return Files.readAllBytes(root.resolve(filename));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().onExit().join();
            }
        }
    }
}
