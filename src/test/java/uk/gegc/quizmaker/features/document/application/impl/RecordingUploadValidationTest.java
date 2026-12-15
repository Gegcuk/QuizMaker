package uk.gegc.quizmaker.features.document.application.impl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps.AudioDuration;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector.Failure;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector.Verified;
import uk.gegc.quizmaker.features.conversion.config.RecordingLimitsProperties;
import uk.gegc.quizmaker.features.conversion.config.RecordingMimeProperties;
import uk.gegc.quizmaker.features.conversion.infra.FfmpegRecordingInspector;
import uk.gegc.quizmaker.features.document.application.DocumentIngestionMetrics;
import uk.gegc.quizmaker.features.document.application.DocumentProcessingLimits;
import uk.gegc.quizmaker.features.document.application.DocumentValidationService;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static uk.gegc.quizmaker.features.document.application.DocumentIngestionMetrics.Outcome.*;
import static uk.gegc.quizmaker.features.document.application.DocumentIngestionMetrics.Reason.*;
import static uk.gegc.quizmaker.features.document.application.DocumentIngestionMetrics.Stage.VALIDATION;

class RecordingUploadValidationTest {
    private static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");
    private static final Instant DEADLINE = NOW.plusSeconds(60);
    private final DocumentIngestionMetrics metrics = mock(DocumentIngestionMetrics.class);
    @TempDir Path root;
    private Path work;
    private DocumentValidationService validation;

    @BeforeEach
    void setUp() throws IOException {
        work = Files.createDirectory(root.resolve("work"));
        validation = new DocumentValidationServiceImpl(DocumentProcessingLimits.defaults(), metrics,
                new RecordingMimeProperties(null), new FfmpegRecordingInspector(
                        new RecordingLimitsProperties(null, null, null), Clock.fixed(NOW, ZoneOffset.UTC), work));
    }

    @AfterEach
    void cleansUpInputProbeAndDecodedAudio() {
        assertThat(work).isEmptyDirectory();
    }

    @ParameterizedTest
    @CsvSource({"MP3,audio/mpeg", "M4A,audio/mp4", "WAV,audio/wav", "MP4,video/mp4",
            "MP4,audio/mp4", "WEBM,video/webm", "WEBM,audio/webm"})
    void verifiesTheActualRecordingAndReturnsCanonicalMetadata(Format format, String mime) throws Exception {
        byte[] content = recording(format, mime.startsWith("video/"), 1);
        var closed = new AtomicBoolean();
        var file = new MockMultipartFile("file", "private." + format.name(),
                " " + mime.toUpperCase(Locale.ROOT) + " ", content) {
            @Override public byte[] getBytes() { throw new AssertionError("Do not buffer the multipart upload"); }
            @Override public InputStream getInputStream() {
                return new ByteArrayInputStream(content) {
                    @Override public void close() { closed.set(true); }
                };
            }
        };
        assertThat(validation.validateRecordingUpload(file, 0, DEADLINE)).isInstanceOfSatisfying(Verified.class, result -> {
            assertThat(result.format()).isEqualTo(format);
            assertThat(result.mime()).isEqualTo(mime);
            assertThat(result.audioStream()).isZero();
            assertThat(result.measuredBytes()).isEqualTo(content.length);
            assertThat(result.duration().ticks() * 2).isEqualTo(result.duration().ticksPerSecond());
        });
        assertThat(closed).isTrue();
        verify(metrics).recordEvent(VALIDATION, ACCEPTED, NONE);
    }

    @Test
    void acceptsBothExactLimitsThenRejectsOneExtraByteDespiteTheMultipartClaim() throws Exception {
        // The RIFF data is 120 min at 16 kHz. A valid JUNK chunk brings the file to the byte cap.
        int size = 250_000_000;
        int samples = 7_200 * 16_000;
        int padding = size - 52 - samples * 2;
        Path source = root.resolve("lecture.wav");
        try (var wave = new RandomAccessFile(source.toFile(), "rw")) {
            wave.write(ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                    .put("RIFF".getBytes(US_ASCII)).putInt(size - 8).put("WAVEfmt ".getBytes(US_ASCII))
                    .putInt(16).putShort((short) 1).putShort((short) 1).putInt(16_000).putInt(32_000)
                    .putShort((short) 2).putShort((short) 16).put("JUNK".getBytes(US_ASCII)).putInt(padding).array());
            wave.seek(44 + padding);
            wave.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                    .put("data".getBytes(US_ASCII)).putInt(samples * 2).array());
            wave.setLength(size);
        }
        var closedAt = new AtomicLong();
        var upload = new MockMultipartFile("file", "lecture.wav", "audio/wav", new byte[]{1}) {
            @Override public byte[] getBytes() { throw new AssertionError("Cannot buffer a recording"); }
            @Override public InputStream getInputStream() throws IOException {
                var channel = FileChannel.open(source);
                return new FilterInputStream(Channels.newInputStream(channel)) {
                    @Override public void close() throws IOException {
                        try {
                            closedAt.set(channel.position());
                        } finally {
                            super.close();
                        }
                    }
                };
            }
        };
        assertThat(upload.getSize()).isOne();
        assertThat(validation.validateRecordingUpload(upload, 0, DEADLINE))
                .isEqualTo(new Verified(Format.WAV, "audio/wav", 0, size, new AudioDuration(samples, 16_000)));
        assertThat(closedAt).hasValue(size);
        verify(metrics).recordEvent(VALIDATION, ACCEPTED, NONE);
        Files.write(source, new byte[]{1}, StandardOpenOption.APPEND);
        assertThat(validation.validateRecordingUpload(upload, 0, DEADLINE)).isEqualTo(Failure.BYTE_LIMIT_EXCEEDED);
        assertThat(closedAt).hasValue(size + 1L);
        verify(metrics).recordEvent(VALIDATION, REJECTED, UPLOAD_SIZE);
    }

    @Test
    void distinguishesContainersSharingTheSameDeclaredMime() throws Exception {
        byte[] mp4 = recording(Format.MP4, false, 1);
        byte[] m4a = recording(Format.M4A, false, 1);
        assertInvalid("lecture.m4a", "audio/mp4", mp4);
        assertInvalid("lecture.mp4", "audio/mp4", m4a);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void discoveryUsesAudioOrdinalsAndOnlySafeLanguageCodes(int count) throws Exception {
        var inspector = new FfmpegRecordingInspector(new RecordingLimitsProperties(null, null, null),
                Clock.fixed(NOW, ZoneOffset.UTC), work);
        byte[] original = recording(Format.MP4, true, count);
        var found = inspector.discover(Format.MP4, "video/mp4", DEADLINE, new ByteArrayInputStream(original));
        if (count == 0) {
            assertThat(found.failure()).isEqualTo(Failure.INVALID_SOURCE);
            assertThat(found.tracks()).isEmpty();
        } else {
            assertThat(found.failure()).isNull();
            assertThat(found.bytes()).isEqualTo(original.length);
            assertThat(found.tracks()).hasSize(count);
            assertThat(found.tracks().get(0).stream()).isZero();
            assertThat(found.tracks().get(0).language()).isEqualTo("eng");
            if (count == 2) {
                assertThat(found.tracks().get(1).stream()).isOne();
                assertThat(found.tracks().get(1).language()).isEqualTo("rus");
            }
        }
    }

    @Test
    void validatesTheSelectedAudioTrackWithoutDefaultingToAnother() throws Exception {
        var video = new MockMultipartFile("file", "lecture.mp4", "video/mp4", recording(Format.MP4, true, 2));
        assertThat(validation.validateRecordingUpload(video, 1, DEADLINE))
                .isEqualTo(new Verified(Format.MP4, "video/mp4", 1, video.getSize(),
                        new AudioDuration(12_000, 16_000)));
        assertThat(validation.validateRecordingUpload(video, 2, DEADLINE)).isEqualTo(Failure.INVALID_SOURCE);
        verify(metrics).recordEvent(VALIDATION, REJECTED, TYPE_MISMATCH);
    }

    @Test
    void rejectsMissingAudioHiddenVideoAndMislabeledBytes() throws Exception {
        assertInvalid("lecture.mp4", "video/mp4", recording(Format.MP4, true, 0));
        byte[] webm = recording(Format.WEBM, true, 1);
        assertInvalid("lecture.webm", "audio/webm", webm);
        assertInvalid("lecture.mp4", "video/mp4", webm);
        assertInvalid("lecture.mp4", "video/mp4", "%PDF-1.7".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }

    @Test
    void rejectsARealWaveWithTheEndOfItsAudioMissing() throws Exception {
        byte[] wave = recording(Format.WAV, false, 1);
        assertInvalid("lecture.wav", "audio/wav", Arrays.copyOf(wave, wave.length / 2));
        verify(metrics).recordEvent(VALIDATION, REJECTED, TYPE_MISMATCH);
    }

    @Test
    void stopsAtTheCallerDeadlineAndNeverExtendsTheInspectionWindow() {
        var file = new MockMultipartFile("file", "lecture.mp4", "video/mp4", new byte[]{1}) {
            @Override public InputStream getInputStream() {
                return new InputStream() {
                    @Override public int read() { throw new AssertionError("Unexpected read"); }
                };
            }
        };
        assertThat(validation.validateRecordingUpload(file, 0, NOW)).isEqualTo(Failure.DEADLINE);
        assertThat(validation.validateRecordingUpload(file, 0, NOW.minusNanos(1))).isEqualTo(Failure.DEADLINE);
        assertThat(validation.validateRecordingUpload(file, 0, NOW.plusSeconds(601))).isEqualTo(Failure.INVALID_CONTEXT);
    }

    @Test
    void preservesCancellationWithoutInspectingOrClearingTheInterrupt() {
        var file = new MockMultipartFile("file", "lecture.wav", "audio/wav", new byte[]{1});
        Thread.currentThread().interrupt();
        try {
            assertThat(validation.validateRecordingUpload(file, 0, DEADLINE)).isEqualTo(Failure.CANCELLED);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void closeFailureAfterValidAudioCannotProduceAnAcceptance() throws Exception {
        byte[] content = recording(Format.WAV, false, 1);
        var valid = new MockMultipartFile("file", "lecture.wav", "audio/wav", content);
        assertThat(validation.validateRecordingUpload(valid, 0, DEADLINE))
                .isEqualTo(new Verified(Format.WAV, "audio/wav", 0, content.length, new AudioDuration(8_000, 16_000)));
        var attempted = new AtomicBoolean();
        var broken = new MockMultipartFile("file", "lecture.wav", "audio/wav", content) {
            @Override public InputStream getInputStream() {
                return new ByteArrayInputStream(content) {
                    @Override public void close() throws IOException {
                        assertThat(available()).isZero();
                        attempted.set(true);
                        throw new IOException("private storage path");
                    }
                };
            }
        };
        assertThat(validation.validateRecordingUpload(broken, 0, DEADLINE)).isEqualTo(Failure.UNAVAILABLE);
        assertThat(attempted).isTrue();
        verify(metrics).recordEvent(VALIDATION, FAILED, PROCESSING);
        verify(metrics).recordEvent(VALIDATION, ACCEPTED, NONE);
    }

    @Test
    void distinguishesLocalDecoderOutputFailureFromInvalidWave() throws Exception {
        byte[] content = recording(Format.WAV, false, 1);
        var valid = new MockMultipartFile("file", "lecture.wav", "audio/wav", content);
        var expected = new Verified(Format.WAV, "audio/wav", 0, content.length, new AudioDuration(8_000, 16_000));
        assertThat(validation.validateRecordingUpload(valid, 0, DEADLINE)).isEqualTo(expected);
        var blocked = new AtomicBoolean();
        var noOutput = new MockMultipartFile("file", "lecture.wav", "audio/wav", content) {
            @Override public InputStream getInputStream() {
                return new FilterInputStream(new ByteArrayInputStream(content)) {
                    @Override public int read(byte[] b, int off, int len) throws IOException {
                        if (!blocked.get()) {
                            // Input and probe are writable. Only the decoder output has a missing parent.
                            try (var paths = Files.list(work)) {
                                var directory = paths.findFirst().orElseThrow();
                                Files.createSymbolicLink(directory.resolve("audio.pcm"), Path.of("missing/audio.pcm"));
                            }
                            blocked.set(true);
                        }
                        return super.read(b, off, len);
                    }
                };
            }
        };
        var result = validation.validateRecordingUpload(noOutput, 0, DEADLINE);
        assertThat(blocked).isTrue();
        assertThat(result).isEqualTo(Failure.UNAVAILABLE);
        assertThat(work).isEmptyDirectory();
        verify(metrics).recordEvent(VALIDATION, FAILED, PROCESSING);
        verify(metrics, never()).recordEvent(VALIDATION, REJECTED, TYPE_MISMATCH);
        assertThat(validation.validateRecordingUpload(valid, 0, DEADLINE)).isEqualTo(expected);
    }

    @Test
    void separatesUnreadableStorageFromInvalidContentAndClosesTheInput() {
        var closed = new AtomicBoolean();
        var file = new MockMultipartFile("file", "private.wav", "audio/wav", new byte[]{1}) {
            @Override public InputStream getInputStream() {
                return new InputStream() {
                    @Override public int read() throws IOException { throw new IOException("private source path"); }
                    @Override public void close() { closed.set(true); }
                };
            }
        };
        assertThat(validation.validateRecordingUpload(file, 0, DEADLINE)).isEqualTo(Failure.UNAVAILABLE);
        assertThat(closed).isTrue();
        verify(metrics).recordEvent(VALIDATION, FAILED, PROCESSING);
    }

    private void assertInvalid(String name, String type, byte[] bytes) {
        assertThat(validation.validateRecordingUpload(new MockMultipartFile("file", name, type, bytes), 0, DEADLINE))
                .isEqualTo(Failure.INVALID_SOURCE);
        assertThat(work).isEmptyDirectory();
    }

    private byte[] recording(Format format, boolean video, int audioTracks) throws Exception {
        var args = new ArrayList<>(List.of("ffmpeg", "-nostdin", "-v", "error"));
        if (video) {
            args.addAll(List.of("-f", "lavfi", "-i", "color=s=32x32:d=0.5"));
        }
        for (int i = 0; i < audioTracks; i++) {
            args.addAll(List.of("-f", "lavfi", "-i", "sine=duration=" + (i == 0 ? "0.5" : "0.75") + ":sample_rate=16000"));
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
