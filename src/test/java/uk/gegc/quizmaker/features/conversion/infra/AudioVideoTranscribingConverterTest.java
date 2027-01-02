package uk.gegc.quizmaker.features.conversion.infra;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gegc.quizmaker.features.conversion.application.DocumentConversionService;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.*;
import uk.gegc.quizmaker.features.conversion.application.MimeTypeDetector;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.application.RecordingConverter;
import uk.gegc.quizmaker.features.conversion.application.RecordingConverter.*;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector;
import uk.gegc.quizmaker.features.conversion.application.TranscriptionDispatchAuthority;
import uk.gegc.quizmaker.features.conversion.application.TranscriptionTransport;
import uk.gegc.quizmaker.features.conversion.application.impl.DefaultMediaTranscriptionService;
import uk.gegc.quizmaker.features.conversion.config.RecordingLimitsProperties;
import uk.gegc.quizmaker.features.conversion.config.RecordingMimeProperties;
import uk.gegc.quizmaker.features.conversion.domain.ConversionException;
import uk.gegc.quizmaker.features.conversion.domain.DocumentConverter;
import uk.gegc.quizmaker.features.document.application.DocumentIngestionMetrics;
import uk.gegc.quizmaker.features.document.application.DocumentProcessingLimits;
import uk.gegc.quizmaker.features.document.application.impl.DocumentValidationServiceImpl;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.DispatchState.*;
import static uk.gegc.quizmaker.features.conversion.infra.OpenAiTranscriptionConfiguration.*;

// Each invocation owns its working directory, clock and transport. Share the bounded unit pool.
@Execution(ExecutionMode.CONCURRENT)
class AudioVideoTranscribingConverterTest {
    // Keep large WAVs and long recordings from competing for heap and temporary storage.
    private static final String LARGE_RECORDING = "quizmaker.large-recording";
    private static final Instant DEADLINE = Instant.parse("2026-12-13T12:10:00Z");
    private static final String PRIVATE_TEXT = "A synthetic lecture about plate tectonics";
    private static final int FRAME_CAPACITY = (25_000_000 - 44) / 2;
    private static final StagePlan NEW = segment -> new Dispatch(UUID.randomUUID());

    @TempDir Path root;
    private Path working;
    private final PreparedWaveSource source = new PreparedWaveSource();
    private final Clock clock = mock(Clock.class);
    private final UUID recording = UUID.randomUUID();
    private final UUID revision = UUID.randomUUID();
    private final UUID stageId = UUID.randomUUID();
    private final List<Request> calls = new ArrayList<>();
    private final RecordingLimitsProperties limits = new RecordingLimitsProperties(null, null, null);
    private final RecordingMimeProperties mime = new RecordingMimeProperties(null);
    private final DocumentIngestionMetrics metrics = mock(DocumentIngestionMetrics.class);

    @BeforeEach
    void setUp() throws IOException {
        working = Files.createDirectory(root.resolve("work"));
        when(clock.instant()).thenReturn(DEADLINE.minusSeconds(600));
    }

    @AfterEach
    void releasesAllLocalResources() throws IOException {
        assertThat(working).isEmptyDirectory();
        for (Request request : calls) {
            assertThat(source.open(request)).isEmpty();
        }
    }

    @ParameterizedTest
    @CsvSource({"MP3,audio/mpeg", "M4A,audio/mp4", "WAV,audio/wav", "MP4,video/mp4", "WEBM,video/webm",
            "MP4,audio/mp4", "WEBM,audio/webm"})
    void preparesOnlySelectedAudioAndPassesItThroughTheRealAdapter(Format format, String type) throws Exception {
        boolean video = type.startsWith("video");
        Path file = fixture(format, video, true);
        var stage = stage(format, type);
        List<Request> permits = new ArrayList<>();
        TranscriptionDispatchAuthority authority = new TranscriptionDispatchAuthority() {
            public Optional<Withheld> lookup(Request request) { return Optional.empty(); }
            public Decision claim(Request request) {
                permits.add(request);
                return Permit.GRANTED;
            }
        };
        TranscriptionTransport transport = new TranscriptionTransport() {
            public boolean configured() { return true; }
            public boolean supports(Request request) {
                return request.configuration().equals(CONFIGURATION) && request.chunk().encodedBytes() <= MAX_FILE_BYTES;
            }
            public Result send(Request request, Format prepared, byte[] bytes) {
                calls.add(request);
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                assertThat(prepared).isEqualTo(Format.WAV);
                assertThat(bytes.length).isEqualTo(request.chunk().encodedBytes());
                assertWave(bytes, bytes.length);
                assertThat(request.chunk().duration()).isEqualTo(Duration.ofNanos((bytes.length - 44L) / 2 * 62500));
                assertThat(Arrays.copyOfRange(bytes, 44, bytes.length)).isNotEqualTo(new byte[bytes.length - 44]);
                return success(request);
            }
        };
        var metrics = new SimpleMeterRegistry();
        try (var input = Files.newInputStream(file)) {
            var adapter = new DefaultMediaTranscriptionService(Optional.of(source), Optional.of(authority),
                    transport, clock, metrics);
            RecordingConverter converter = converter(adapter);
            assertThat(converter.supports(type)).isTrue();
            assertThat(converter.supports(file.getFileName().toString().toUpperCase(Locale.ROOT))).isTrue();
            var result = converter.convert(stage, input, NEW);
            assertThat(result.status()).isEqualTo(Status.COMPLETE);
            assertThat(result.text()).isEqualTo(PRIVATE_TEXT + " 1");
            assertThat(result.parts()).hasSize(1);
            Part part = result.parts().get(0);
            assertThat(calls).containsExactly(part.request());
            assertThat(permits).containsExactlyElementsOf(calls);
            assertThat(part.segment().stage()).isEqualTo(stage);
            assertThat(part.segment().offset()).isZero();
            if (format == Format.MP4 || format == Format.M4A) {
                assertThat(part.segment().duration()).isEqualTo(Duration.ofMillis(500));
            }
            assertThat(part.request().chunk().recordingId()).isEqualTo(recording);
            assertThat(part.request().deadline()).isEqualTo(DEADLINE);
            assertThat(part.request().invocation().stageId()).isEqualTo(stageId);
            assertThat(part.result()).isEqualTo(success(part.request()));
            assertThat(result + " " + part + " " + stage).doesNotContain(PRIVATE_TEXT, "private-provenance",
                    recording.toString(), stageId.toString(), revision.toString(), file.toString());
        } finally {
            metrics.close();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    @ResourceLock(LARGE_RECORDING)
    void includesWaveHeaderInLimitAndConservesEverySampleAcrossBoundary(int extraFrame) throws Exception {
        int frames = FRAME_CAPACITY + extraFrame;
        Path file = wave(frames);
        long[] next = {0};
        RecordingConverter converter = converter(request -> {
            calls.add(request);
            int bytes = Math.toIntExact(request.chunk().encodedBytes());
            assertThat(bytes).isLessThanOrEqualTo(25_000_000);
            var different = new Request(new Invocation(1, stageId, UUID.randomUUID()), request.chunk(),
                    request.configuration(), request.deadline());
            try (var audio = source.open(request).orElseThrow(); var expected = Files.newInputStream(file)) {
                assertThat(source.open(different)).isEmpty();
                assertWave(audio.stream().readNBytes(44), bytes);
                expected.skipNBytes(44 + next[0]);
                byte[] buffer = new byte[8192];
                int read;
                while ((read = audio.stream().read(buffer)) != -1) {
                    assertThat(Arrays.equals(buffer, 0, read, expected.readNBytes(read), 0, read)).isTrue();
                    next[0] += read;
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return success(request);
        });
        Conversion result = run(converter, file, NEW);
        assertThat(result.status()).isEqualTo(Status.COMPLETE);
        assertThat(next[0]).isEqualTo(2L * frames);
        assertThat(calls).hasSize(1 + extraFrame);
        assertThat(calls).extracting(r -> r.chunk().audioRevisionId()).doesNotHaveDuplicates();
        assertThat(calls).extracting(r -> r.invocation().dispatchId()).doesNotHaveDuplicates();
        Duration end = Duration.ZERO;
        int ordinal = 1;
        for (Part part : result.parts()) {
            assertThat(part.segment().ordinal()).isEqualTo(ordinal++);
            assertThat(part.segment().offset()).isEqualTo(end);
            assertThat(part.request().deadline()).isEqualTo(DEADLINE);
            end = end.plus(part.segment().duration());
        }
        assertThat(end).isEqualTo(Duration.ofNanos(frames * 62500L));
        if (extraFrame == 0) {
            assertThat(calls.get(0).chunk().encodedBytes()).isEqualTo(25_000_000);
        } else {
            assertThat(result.text()).isEqualTo(PRIVATE_TEXT + " 1\n" + PRIVATE_TEXT + " 2");
        }
    }

    @ParameterizedTest
    @EnumSource(Fault.class)
    @ResourceLock(LARGE_RECORDING)
    void stopsAtSecondChunkAndPreservesEvidenceWithoutRetries(Fault fault) throws Exception {
        Path file = wave(2 * FRAME_CAPACITY + 1);
        var converter = converter(request -> {
            calls.add(request);
            if (request.chunk().ordinal() == 1) {
                return success(request);
            }
            return switch (fault) {
                case TEMPORARY -> new Result(request.invocation(), DISPATCHED, Failure.TEMPORARY_FAILURE);
                case UNKNOWN_REMOTE -> new Result(request.invocation(), DISPATCHED, UnknownAcceptance.INSTANCE);
                case LOST_RECEIPT -> throw new IllegalStateException("private-provenance");
                case UNRELATED -> new Result(new Invocation(1, stageId, UUID.randomUUID()), DISPATCHED,
                        new ProviderTranscript("wrong request"));
                case EXPIRED -> throw new AssertionError("Deadline already reached");
            };
        });
        var result = run(converter, file, segment -> {
            if (fault == Fault.EXPIRED && segment.ordinal() == 2) {
                when(clock.instant()).thenReturn(DEADLINE);
            }
            return NEW.resolve(segment);
        });
        assertThat(result.status()).isEqualTo(switch (fault) {
            case TEMPORARY -> Status.FAILED;
            case EXPIRED -> Status.DEADLINE;
            default -> Status.UNKNOWN_ACCEPTANCE;
        });
        assertThat(calls).hasSize(fault == Fault.EXPIRED ? 1 : 2);
        assertThat(result.parts()).extracting(Part::request).containsExactlyElementsOf(calls);
        assertThat(result.parts().get(0).result()).isEqualTo(success(calls.get(0)));
        assertThatThrownBy(result::text).isInstanceOf(IllegalStateException.class);
        if (fault != Fault.EXPIRED) {
            Result last = result.parts().get(1).result();
            assertThat(last.invocation()).isEqualTo(calls.get(1).invocation());
            assertThat(last.outcome()).isEqualTo(fault == Fault.TEMPORARY
                    ? Failure.TEMPORARY_FAILURE : UnknownAcceptance.INSTANCE);
            assertThat(last.dispatchState()).isEqualTo(fault == Fault.LOST_RECEIPT || fault == Fault.UNRELATED
                    ? UNKNOWN : DISPATCHED);
        }
        // Resolve the original request/evidence without issuing a fresh ID on an unresolved handoff.
        if (result.status() == Status.UNKNOWN_ACCEPTANCE) {
            var replay = run(converter, file, segment -> result.parts().get(segment.ordinal() - 1));
            assertThat(replay).isEqualTo(result);
            assertThat(calls).hasSize(2);
        }
    }

    private enum Fault { TEMPORARY, UNKNOWN_REMOTE, LOST_RECEIPT, UNRELATED, EXPIRED }

    @Test
    @ResourceLock(LARGE_RECORDING)
    void reusesOnlyMatchingCompletedEvidenceAndRejectsChangedSourceRevision() throws Exception {
        Path file = wave(FRAME_CAPACITY + 1);
        var converter = converter(this::recordSuccess);
        var original = run(converter, file, segment -> {
            if (segment.ordinal() == 2) {
                throw new IllegalStateException("Stage reader unavailable");
            }
            return NEW.resolve(segment);
        });
        assertThat(original.status()).isEqualTo(Status.UNAVAILABLE);
        assertThat(calls).hasSize(1);
        Part saved = original.parts().get(0);
        var resumed = run(converter, file, segment -> segment.ordinal() == 1 ? saved : NEW.resolve(segment));
        assertThat(resumed.text()).isEqualTo(PRIVATE_TEXT + " 1\n" + PRIVATE_TEXT + " 2");
        assertThat(resumed.parts().get(0)).isEqualTo(saved);
        assertThat(calls).extracting(r -> r.chunk().ordinal()).containsExactly(1, 2);
        Stage changed = new Stage(recording, UUID.randomUUID(), Format.WAV, "audio/wav", 0,
                stageId, CONFIGURATION, DEADLINE);
        try (var input = Files.newInputStream(file)) {
            var conflict = converter.convert(changed, input, segment -> saved);
            assertThat(conflict.status()).isEqualTo(Status.INVALID_EVIDENCE);
            assertThat(conflict.parts()).isEmpty();
            assertThat(calls).hasSize(2);
        }
    }

    @Test
    void acceptsUnindexedMp3WithAnEstimatedDuration() throws Exception {
        Path file = root.resolve("unindexed.mp3");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                "sine=duration=1:sample_rate=16000", "-write_xing", "0"));
        try (var input = Files.newInputStream(file)) {
            var result = converter(this::recordSuccess).convert(stage(Format.MP3, "audio/mpeg"), input, NEW);
            assertThat(result.status()).isEqualTo(Status.COMPLETE);
            assertThat(calls).hasSize(1);
        }
    }

    @ParameterizedTest
    @CsvSource({"CBR,MIDDLE", "VBR,MIDDLE", "CBR,LAST_BYTE", "VBR,LAST_BYTE"})
    void rejectsIncompleteUnindexedFramesBeforeDispatch(String encoding, String cut) throws Exception {
        Path file = unindexedMp3(encoding);
        var offsets = packetOffsets(file);
        int middle = offsets.size() / 2;
        int end = cut.equals("MIDDLE") ? (offsets.get(middle) + offsets.get(middle + 1)) / 2
                : Math.toIntExact(Files.size(file) - 1);
        Files.write(file, Arrays.copyOf(Files.readAllBytes(file), end));
        assertInvalid(converter(this::recordSuccess), file, stage(Format.MP3, "audio/mpeg"));
        assertThat(calls).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"CBR,ID3", "VBR,ID3", "CBR,APE", "VBR,APE_ID3"})
    void separatesTrailingTagsFromUnindexedFrames(String encoding, String tags) throws Exception {
        Path file = unindexedMp3(encoding);
        byte[] complete = Files.readAllBytes(file);
        var converter = converter(this::recordSuccess);
        var stage = stage(Format.MP3, "audio/mpeg");
        try (var input = Files.newInputStream(file)) {
            assertThat(converter.convert(stage, input, NEW).status()).isEqualTo(Status.COMPLETE);
        }
        assertThat(calls).hasSize(1);
        var original = calls.get(0).chunk();
        byte[] trailer = trailingTags(tags);
        Files.write(file, trailer, StandardOpenOption.APPEND);
        try (var input = Files.newInputStream(file)) {
            assertThat(converter.convert(stage, input, NEW).status()).isEqualTo(Status.COMPLETE);
        }
        assertThat(calls).hasSize(2);
        assertThat(calls.get(1).chunk().duration()).isEqualTo(original.duration());
        assertThat(calls.get(1).chunk().encodedBytes()).isEqualTo(original.encodedBytes());
        assertThat(Files.size(file)).isEqualTo(complete.length + trailer.length);

        // A complete tag must not supply a missing byte of the final audio frame.
        Files.write(file, Arrays.copyOf(complete, complete.length - 1));
        Files.write(file, trailer, StandardOpenOption.APPEND);
        assertInvalid(converter, file, stage);
        assertThat(calls).hasSize(2);
    }

    @Test
    void refusesAnApeFooterThatWouldRemoveCompleteAudioFrames() throws Exception {
        Path file = unindexedMp3("CBR");
        var offsets = packetOffsets(file);
        int middle = offsets.get(offsets.size() / 2);
        byte[] trailer = trailingTags("APE");
        int claimedSize = Math.toIntExact(Files.size(file) - middle + trailer.length);
        ByteBuffer.wrap(trailer).order(ByteOrder.LITTLE_ENDIAN).putInt(trailer.length - 32 + 12, claimedSize);
        Files.write(file, trailer, StandardOpenOption.APPEND);
        assertInvalid(converter(this::recordSuccess), file, stage(Format.MP3, "audio/mpeg"));
        assertThat(calls).isEmpty();
    }

    private Path unindexedMp3(String encoding) throws Exception {
        Path file = root.resolve("unindexed.mp3");
        boolean variable = encoding.equals("VBR");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                "sine=duration=5:sample_rate=44100", variable ? "-q:a" : "-b:a", variable ? "4" : "128k",
                "-write_xing", "0"));
        assertThat(new String(Files.readAllBytes(file), 0, 160, US_ASCII)).doesNotContain("Xing", "Info");
        return file;
    }

    private static byte[] trailingTags(String tags) {
        ByteBuffer bytes = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
        if (tags.startsWith("APE")) {
            byte[] item = ByteBuffer.allocate(18).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(4).putInt(0).put("Title\0Test".getBytes(US_ASCII)).array();
            boolean header = tags.equals("APE_ID3");
            if (header) {
                bytes.put("APETAGEX".getBytes(US_ASCII)).putInt(2000).putInt(32 + item.length)
                        .putInt(1).putInt(0xa0000000).putLong(0);
            }
            bytes.put(item).put("APETAGEX".getBytes(US_ASCII)).putInt(2000).putInt(32 + item.length)
                    .putInt(1).putInt(header ? 0x80000000 : 0).putLong(0);
        }
        if (tags.endsWith("ID3")) {
            bytes.put("TAGDemo".getBytes(US_ASCII)).put(new byte[121]);
        }
        return Arrays.copyOf(bytes.array(), bytes.position());
    }

    @ParameterizedTest
    @CsvSource({"Info,BOUNDARY", "Info,PARTIAL", "Info,LAST", "Xing,BOUNDARY", "Xing,PARTIAL", "Xing,LAST"})
    void refusesAnIndexedMp3MissingSourceFramesBeforeResolvingAnyDispatch(String tag, String cut) throws Exception {
        boolean variable = tag.equals("Xing");
        Path file = root.resolve("indexed.mp3");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                "sine=duration=5:sample_rate=44100", "-ar", variable ? "22050" : "44100",
                "-ac", variable ? "2" : "1", variable ? "-q:a" : "-b:a", variable ? "4" : "128k",
                "-write_xing", "1"));
        byte[] original = Files.readAllBytes(file);
        assertThat(new String(original, 0, 160, US_ASCII)).contains(tag);
        var converter = converter(this::recordSuccess);
        var stage = stage(Format.MP3, "audio/mpeg");
        try (var input = Files.newInputStream(file)) {
            assertThat(converter.convert(stage, input, NEW).status()).isEqualTo(Status.COMPLETE);
        }
        assertThat(calls).hasSize(1);

        var offsets = packetOffsets(file);
        int middle = offsets.size() / 2;
        int end = switch (cut) {
            case "BOUNDARY" -> offsets.get(middle);
            case "PARTIAL" -> (offsets.get(middle) + offsets.get(middle + 1)) / 2;
            case "LAST" -> offsets.get(offsets.size() - 1);
            default -> throw new AssertionError(cut);
        };
        Files.write(file, Arrays.copyOf(original, end));
        assertInvalid(converter, file, stage);
        assertThat(calls).hasSize(1);
    }

    // Ask FFprobe where actual packets start, independently of our index and frame validation.
    private List<Integer> packetOffsets(Path file) throws Exception {
        return packetOffsets(file, 0);
    }

    private List<Integer> packetOffsets(Path file, int audioStream) throws Exception {
        Path positions = root.resolve("positions");
        var builder = new ProcessBuilder("ffprobe", "-v", "error", "-select_streams", "a:" + audioStream,
                "-show_entries", "packet=pos",
                "-of", "compact", file.getFileName().toString()).directory(root.toFile())
                .redirectOutput(positions.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        runFixtureProcess(builder, file);
        var offsets = Files.readAllLines(positions).stream().filter(line -> line.startsWith("packet|pos="))
                .map(line -> Integer.parseInt(line.substring("packet|pos=".length()).split("\\|")[0])).toList();
        assertThat(offsets).hasSizeGreaterThan(file.toString().endsWith(".mp3") ? 100 : 2);
        return offsets;
    }

    @ParameterizedTest
    @ValueSource(strings = {"LAST", "HALF", "TO_EOF_LAST"})
    void rejectsAlacMissingWholePacketsBeforeAnyDispatch(String cut) throws Exception {
        Path file = alac("lecture.m4a", "+faststart");
        var offsets = packetOffsets(file);
        var stage = stage(Format.M4A, "audio/mp4");
        assertCompleteRecording(file, stage);
        int firstMissing = cut.equals("HALF") ? offsets.size() / 2 : offsets.size() - 1;
        byte[] shortened = Arrays.copyOf(Files.readAllBytes(file), offsets.get(firstMissing));
        if (cut.equals("TO_EOF_LAST")) {
            ByteBuffer.wrap(shortened).putInt(offsets.get(0) - 8, 0);
        }
        Files.write(file, shortened);
        assertRejectedRecording(file, stage);
    }

    @ParameterizedTest
    @ValueSource(strings = {"EXTENDED", "TO_EOF", "FRAGMENTED"})
    void acceptsValidBoxSizesAndMultipleMediaFragments(String variant) throws Exception {
        boolean fragmented = variant.equals("FRAGMENTED");
        Path file = alac("lecture.mp4", fragmented ? "+frag_keyframe+empty_moov+default_base_moof" : "+faststart");
        byte[] bytes = Files.readAllBytes(file);
        if (fragmented) {
            assertThat(new String(bytes, US_ASCII)).containsSubsequence("moof", "mdat", "moof", "mdat");
        } else {
            int data = packetOffsets(file).get(0);
            assertThat(new String(bytes, data - 4, 4, US_ASCII)).isEqualTo("mdat");
            var buffer = ByteBuffer.wrap(bytes);
            assertThat(buffer.getInt(data - 8)).isEqualTo(bytes.length - data + 8);
            if (variant.equals("EXTENDED")) {
                // Reuse the preceding free box to keep every media offset unchanged.
                assertThat(new String(bytes, data - 12, 4, US_ASCII)).isEqualTo("free");
                buffer.position(data - 16).putInt(1).put("mdat".getBytes(US_ASCII)).putLong(bytes.length - data + 16L);
            } else {
                buffer.putInt(data - 8, 0);
            }
            Files.write(file, bytes);
        }
        assertCompleteRecording(file, stage(Format.MP4, "audio/mp4"));
    }

    @Test
    void rejectsTruncatedVideoTailEvenWhenTheEntireAacTrackIsPresent() throws Exception {
        Path file = root.resolve("lecture.mp4");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i", "color=s=32x32:d=8",
                "-f", "lavfi", "-i", "sine=duration=5:sample_rate=44100", "-c:a", "aac", "-c:v", "mpeg4",
                "-threads", "1", "-movflags", "+faststart"));
        var stage = stage(Format.MP4, "video/mp4");
        assertCompleteRecording(file, stage);
        try (var output = Files.newByteChannel(file, StandardOpenOption.WRITE)) {
            output.truncate(output.size() - 1);
        }
        assertRejectedRecording(file, stage);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SHORT_HEADER", "SHORT_SIZE", "PAST_END", "EXTENDED_OVERFLOW", "SHORT_UUID"})
    void rejectsBrokenTrailingBoxesEvenWithCompleteAudio(String variant) throws Exception {
        Path file = alac("lecture.mp4", "+faststart");
        var tail = ByteBuffer.allocate(16);
        switch (variant) {
            case "SHORT_HEADER" -> tail.putInt(8);
            case "SHORT_SIZE" -> tail.putInt(7).put("free".getBytes(US_ASCII));
            case "PAST_END" -> tail.putInt(9).put("free".getBytes(US_ASCII));
            case "EXTENDED_OVERFLOW" -> tail.putInt(1).put("free".getBytes(US_ASCII)).putLong(-1);
            case "SHORT_UUID" -> tail.putInt(8).put("uuid".getBytes(US_ASCII));
            default -> throw new AssertionError(variant);
        }
        Files.write(file, Arrays.copyOf(tail.array(), tail.position()), StandardOpenOption.APPEND);
        assertRejectedRecording(file, stage(Format.MP4, "audio/mp4"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"aac", "alac", "libopus", "libmp3lame"})
    void verifiesIndexedAudioEvenWhenMediaDataExtendsToEof(String codec) throws Exception {
        Path file = root.resolve("lecture.mp4");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                "testsrc2=s=128x128:r=10:d=1", "-f", "lavfi", "-i", "sine=duration=20:sample_rate=48000",
                "-c:v", "mpeg4", "-threads", "1", "-c:a", codec, "-movflags", "+faststart"));
        var offsets = packetOffsets(file);
        var stage = stage(Format.MP4, "video/mp4");
        byte[] bytes = extendMdatToEof(file);
        assertThat(acceptedDuration(file, stage)).isBetween(Duration.ofMillis(19_950), Duration.ofMillis(20_050));
        Files.write(file, Arrays.copyOf(bytes, offsets.get(offsets.size() / 2)));
        assertRejectedRecording(file, stage);
    }

    @Test
    void verifiesOnlyTheChosenTrackAgainstItsOwnIndex() throws Exception {
        Path file = root.resolve("two.mp4");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error",
                "-f", "lavfi", "-i", "sine=duration=1:sample_rate=48000",
                "-f", "lavfi", "-i", "sine=duration=5:sample_rate=48000",
                "-map", "0:a", "-map", "1:a", "-c:a", "libopus", "-movflags", "+faststart"));
        var second = new Stage(recording, revision, Format.MP4, "audio/mp4", 1, stageId, CONFIGURATION, DEADLINE);
        var offsets = packetOffsets(file, 1);
        byte[] bytes = extendMdatToEof(file);
        assertThat(acceptedDuration(file, second)).isBetween(Duration.ofMillis(4950), Duration.ofMillis(5050));
        Files.write(file, Arrays.copyOf(bytes, offsets.get(offsets.size() - 1)));
        assertRejectedRecording(file, second);
    }

    @ParameterizedTest
    @CsvSource({"libopus,false", "libmp3lame,false", "libopus,true", "libmp3lame,true"})
    void verifiesLastFragmentEvenWhenMdatExtendsToEof(String codec, boolean hybrid) throws Exception {
        Path file = root.resolve("fragmented.mp4");
        String flags = hybrid ? "+frag_keyframe+skip_trailer"
                : "+frag_keyframe+empty_moov+default_base_moof+skip_trailer";
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error",
                "-f", "lavfi", "-i", "testsrc2=s=128x128:r=10:d=1",
                "-f", "lavfi", "-i", "sine=duration=19:sample_rate=48000",
                "-c:v", "mpeg4", "-threads", "1", "-c:a", codec, "-movflags", flags,
                "-frag_duration", "10000000"));
        var stage = stage(Format.MP4, "video/mp4");
        byte[] original = Files.readAllBytes(file);
        String boxes = new String(original, US_ASCII);
        assertThat(boxes.indexOf("mdat") < boxes.indexOf("moof")).isEqualTo(hybrid);
        int lastData = boxes.lastIndexOf("mdat") + 4;
        int lastRun = boxes.lastIndexOf("trun", lastData);
        assertThat(lastRun).isGreaterThan(boxes.lastIndexOf("moof", lastData));
        // Video ends at one second. The final fragment contains just one audio run.
        var offsets = packetOffsets(file);
        var tail = offsets.stream().filter(offset -> offset >= lastData).toList();
        assertThat(tail).hasSize(ByteBuffer.wrap(original).getInt(lastRun + 8)).hasSizeGreaterThan(2);
        assertThat(tail.get(0)).isEqualTo(lastData);
        Duration complete = acceptedDuration(file, stage);
        assertThat(complete).isBetween(Duration.ofMillis(18_950), Duration.ofMillis(19_050));
        byte[] toEof = extendMdatToEof(file);
        assertThat(acceptedDuration(file, stage)).isEqualTo(complete);

        int middle = tail.get(tail.size() / 2);
        Files.write(file, Arrays.copyOf(original, middle));
        assertRejectedRecording(file, stage);
        for (int end : List.of(middle, tail.get(tail.size() - 1), lastData - 8)) {
            Files.write(file, Arrays.copyOf(toEof, end));
            assertRejectedRecording(file, stage);
        }
    }

    @Test
    void countsEveryRunForTheSelectedTrackIdAcrossInterleavedFragments() throws Exception {
        Path file = root.resolve("interleaved.mp4");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error",
                "-f", "lavfi", "-i", "sine=duration=5:sample_rate=48000",
                "-f", "lavfi", "-i", "sine=duration=8:sample_rate=48000",
                "-map", "0:a", "-map", "1:a", "-c:a", "libopus",
                "-movflags", "+frag_keyframe+empty_moov+default_base_moof+skip_trailer",
                "-frag_duration", "4000000", "-frag_interleave", "10",
                "-use_stream_ids_as_track_ids", "1", "-streamid", "0:17", "-streamid", "1:42"));
        var first = stage(Format.MP4, "audio/mp4");
        var second = new Stage(recording, revision, Format.MP4, "audio/mp4", 1, stageId, CONFIGURATION, DEADLINE);
        var offsets = packetOffsets(file, 1);
        byte[] bytes = extendMdatToEof(file);
        assertThat(new String(bytes, US_ASCII)).containsSubsequence("traf", "trun", "trun", "traf", "trun", "trun");
        assertThat(acceptedDuration(file, first)).isBetween(Duration.ofMillis(4950), Duration.ofMillis(5050));
        assertThat(acceptedDuration(file, second)).isBetween(Duration.ofMillis(7950), Duration.ofMillis(8050));
        Files.write(file, Arrays.copyOf(bytes, offsets.get(offsets.size() - 1)));
        assertRejectedRecording(file, second);
    }

    @ParameterizedTest
    @CsvSource({
            "aac,25,true,false", "aac,25,true,true", "aac,25,false,false", "aac,25,false,true",
            "alac,25,true,false", "alac,25,true,true", "alac,25,false,false", "alac,25,false,true",
            "alac,10,true,false"
    })
    void acceptsUnchangedAudioAfterH264Remux(String codec, int fps, boolean bFrames, boolean hybrid) throws Exception {
        Path original = root.resolve("original.mp4");
        var encode = new ArrayList<>(List.of("ffmpeg", "-nostdin", "-v", "error",
                "-f", "lavfi", "-i", "testsrc2=s=128x128:r=" + fps + ":d=7",
                "-f", "lavfi", "-i", "sine=duration=7:sample_rate=48000",
                "-c:v", "libx264", "-threads", "1", "-c:a", codec, "-movflags", "+faststart"));
        if (!bFrames) {
            encode.addAll(List.of("-bf", "0"));
        }
        generate(original, encode);
        var stage = stage(Format.MP4, "video/mp4");
        assertThat(acceptedDuration(original, stage)).isEqualTo(Duration.ofSeconds(7));

        Path remux = root.resolve("remux.mp4");
        var copy = new ArrayList<>(List.of("ffmpeg", "-nostdin", "-v", "error", "-i", "original.mp4",
                "-map", "0", "-c", "copy", "-movflags"));
        copy.addAll(hybrid ? List.of("+frag_keyframe", "-frag_duration", "2000000")
                : List.of("+frag_keyframe+empty_moov+default_base_moof"));
        generate(remux, copy);
        var boxes = new String(Files.readAllBytes(remux), US_ASCII);
        assertThat(boxes).containsSubsequence("moof", "mdat");
        assertThat(boxes.indexOf("mdat") < boxes.indexOf("moof")).isEqualTo(hybrid);
        assertThat(packetOffsets(remux)).hasSameSizeAs(packetOffsets(original));
        assertThat(encodedAudio(remux)).isNotEmpty().isEqualTo(encodedAudio(original));

        Duration sent = acceptedDuration(remux, stage);
        // A fragmented AAC track can expose encoder priming and padding. No video delay is audio.
        assertThat(sent).isBetween(Duration.ofSeconds(7), Duration.ofMillis(codec.equals("aac") ? 7040 : 7000));
    }

    private byte[] encodedAudio(Path file) throws Exception {
        Path packets = root.resolve(file.getFileName() + ".audio");
        generate(packets, List.of("ffmpeg", "-nostdin", "-v", "error", "-ignore_editlist", "1",
                "-i", file.getFileName().toString(), "-map", "0:a:0", "-c:a", "copy", "-f", "data"));
        return Files.readAllBytes(packets);
    }

    @ParameterizedTest
    @CsvSource({"MP4,libopus", "MP4,libmp3lame", "M4A,libopus", "M4A,libmp3lame"})
    void checksTheSelectedPresentationLimitForOtherIsoAudioCodecs(Format format, String codec) throws Exception {
        Path file = root.resolve("tracks." + format.name().toLowerCase(Locale.ROOT));
        // Both tracks carry the same seven seconds of audio. Only track one has a two-hour timestamp gap.
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error",
                "-f", "lavfi", "-i", "sine=duration=7:sample_rate=48000",
                "-map", "0:a", "-map", "0:a", "-filter:a:1", "asetpts=PTS+gte(T\\,3)*7200/TB",
                "-c:a", codec, "-threads", "1", "-movflags", "+frag_keyframe+empty_moov+default_base_moof",
                "-frag_duration", "2000000", "-f", "mp4", "-brand", format == Format.M4A ? "M4A " : "isom"));
        var first = stage(format, "audio/mp4");
        assertThat(acceptedDuration(file, first)).isBetween(Duration.ofSeconds(7), Duration.ofMillis(7100));
        assertThat(calls).hasSize(1);

        var second = new Stage(recording, revision, format, "audio/mp4", 1, stageId, CONFIGURATION, DEADLINE);
        assertThat(validateUpload(file, second)).isEqualTo(RecordingInspector.Failure.DURATION_LIMIT_EXCEEDED);
        assertInvalid(converter(this::recordSuccess), file, second);
        assertThat(calls).hasSize(1);
    }

    @ParameterizedTest
    @CsvSource({"0,8080", "1,12080"})
    void selectedWebmPcmMatchesDirectDecodeAtDifferentOpusInputRates(int stream, int expectedFrames)
            throws Exception {
        Path file = root.resolve("tracks.webm");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error",
                "-f", "lavfi", "-i", "sine=duration=0.505:sample_rate=16000",
                "-f", "lavfi", "-i", "sine=frequency=880:duration=0.755:sample_rate=48000",
                "-map", "0:a", "-map", "1:a", "-c:a", "libopus", "-threads", "1"));
        Path reference = root.resolve("direct.pcm");
        generate(reference, List.of("ffmpeg", "-nostdin", "-v", "error", "-fflags", "+noparse",
                "-i", "tracks.webm", "-map", "0:a:" + stream, "-ac", "1", "-ar", "16000", "-f", "s16le"));
        byte[] expected = Files.readAllBytes(reference);
        assertThat(expected).hasSize(expectedFrames * 2);
        long originalBytes = Files.size(file);
        var stage = new Stage(recording, revision, Format.WEBM, "audio/webm", stream, stageId, CONFIGURATION, DEADLINE);
        assertThat(validateUpload(file, stage)).isInstanceOfSatisfying(RecordingInspector.Verified.class, result -> {
            assertThat(result.audioStream()).isEqualTo(stream);
            assertThat(result.measuredBytes()).isEqualTo(originalBytes);
            assertThat(result.duration().ticksPerSecond()).isEqualTo(48000);
            assertThat(result.duration().ticks()).isEqualTo(expectedFrames * 3L);
        });
        var converter = converter(request -> {
            try (var audio = source.open(request).orElseThrow()) {
                assertWave(audio.stream().readNBytes(44), expected.length + 44);
                assertThat(audio.stream().readAllBytes()).containsExactly(expected);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
            return recordSuccess(request);
        });
        try (var input = Files.newInputStream(file)) {
            assertThat(converter.convert(stage, input, NEW).status()).isEqualTo(Status.COMPLETE);
        }
        assertThat(calls).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 2})
    void rejectsOnlyTheWebmTrackWhoseTimelineExceedsTheLimitBeforeDispatch(int allowedGapSeconds) throws Exception {
        Path file = root.resolve("tracks.webm");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error",
                "-f", "lavfi", "-i", "sine=duration=7:sample_rate=48000",
                "-map", "0:a", "-map", "0:a",
                "-filter:a:0", "asetpts=PTS+gte(T\\,3)*" + allowedGapSeconds + "/TB",
                "-filter:a:1", "asetpts=PTS+gte(T\\,3)*7200/TB",
                "-c:a", "libopus", "-threads", "1"));
        var first = stage(Format.WEBM, "audio/webm");
        var second = new Stage(recording, revision, Format.WEBM, "audio/webm", 1, stageId, CONFIGURATION, DEADLINE);
        assertThat(acceptedDuration(file, first)).isEqualTo(Duration.ofSeconds(7));
        assertThat(calls).hasSize(1);
        assertThat(validateUpload(file, second)).isEqualTo(RecordingInspector.Failure.DURATION_LIMIT_EXCEEDED);
        assertInvalid(converter(this::recordSuccess), file, second);
        assertThat(calls).hasSize(1);
    }

    @Test
    void videoReorderingCannotChangeTheMeasuredAacDurationWhenPaddingMasksTheGap() throws Exception {
        Path audio = root.resolve("sound.m4a");
        generate(audio, List.of("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                "sine=duration=59.975:sample_rate=48000", "-c:a", "aac", "-movie_timescale", "48000"));
        var stage = stage(Format.MP4, "video/mp4");
        var durations = new ArrayList<RecordingInspector.Verified>();
        var sent = new ArrayList<Duration>();
        var packets = encodedAudio(audio);
        for (int bFrames : List.of(0, 3)) {
            Path video = root.resolve("video-" + bFrames + ".mp4");
            generate(video, List.of("ffmpeg", "-nostdin", "-v", "error",
                    "-f", "lavfi", "-i", "testsrc2=s=64x64:r=60:d=60", "-i", "sound.m4a",
                    "-map", "0:v", "-map", "1:a", "-c:v", "libx264", "-threads", "1", "-bf",
                    Integer.toString(bFrames), "-c:a", "copy", "-movflags",
                    "+frag_keyframe+empty_moov+default_base_moof", "-frag_duration", "2000000"));
            assertThat(encodedAudio(video)).isNotEmpty().isEqualTo(packets);
            generate(root.resolve(bFrames + ".pcm"), List.of("ffmpeg", "-nostdin", "-v", "error",
                    "-i", video.getFileName().toString(), "-map", "0:a:0", "-ac", "1", "-ar", "48000",
                    "-f", "s16le"));
            assertThat(validateUpload(video, stage)).isInstanceOfSatisfying(RecordingInspector.Verified.class,
                    durations::add);
            sent.add(acceptedDuration(video, stage));
        }
        assertThat(Files.mismatch(root.resolve("0.pcm"), root.resolve("3.pcm"))).isEqualTo(-1);
        // Decoded AAC includes padding past one minute. The fragmented track exposes 1,024 priming samples.
        assertThat(Files.size(root.resolve("0.pcm"))).isGreaterThan(60L * 48_000 * 2);
        assertThat(durations.get(0).duration().ticksPerSecond()).isEqualTo(48_000);
        assertThat(durations.get(0).duration().ticks()).isEqualTo(2_878_800 + 1_024);
        assertThat(durations.get(1).duration()).isEqualTo(durations.get(0).duration());
        assertThat(sent.get(1)).isEqualTo(sent.get(0));
    }

    @Test
    void checksSynchronizationOnTheSelectedAudioTrack() throws Exception {
        Path file = root.resolve("two.mp4");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error",
                "-f", "lavfi", "-i", "sine=duration=3:sample_rate=48000",
                "-f", "lavfi", "-i", "sine=duration=7:sample_rate=48000",
                "-map", "0:a", "-map", "1:a", "-c:a:0", "libmp3lame", "-c:a:1", "alac",
                "-movflags", "+frag_keyframe+empty_moov+default_base_moof+skip_trailer",
                "-frag_duration", "1850000", "-frag_interleave", "8"));
        var second = new Stage(recording, revision, Format.MP4, "audio/mp4", 1, stageId, CONFIGURATION, DEADLINE);
        var offsets = packetOffsets(file, 1);
        byte[] bytes = extendMdatToEof(file);
        assertThat(acceptedDuration(file, second)).isEqualTo(Duration.ofSeconds(7));
        Files.write(file, Arrays.copyOf(bytes, offsets.get(offsets.size() - 1)));
        assertRejectedRecording(file, second);
    }

    @ParameterizedTest
    @CsvSource({"47999,pcm_s16le", "48000,pcm_s16le", "48001,pcm_s16le", "48001,pcm_u8"})
    void preservesNativeDurationEvenWhenResamplingProducesIdenticalPcmLengths(int samples, String encoding)
            throws Exception {
        Path file = root.resolve("precise.wav");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi",
                "-i", "sine=sample_rate=48000:duration=2", "-af", "atrim=end_sample=" + samples, "-c:a", encoding));
        var stage = stage(Format.WAV, "audio/wav");
        assertThat(validateUpload(file, stage)).isInstanceOfSatisfying(RecordingInspector.Verified.class, verified -> {
            assertThat(verified.duration().ticks()).isEqualTo(samples);
            assertThat(verified.duration().ticksPerSecond()).isEqualTo(48_000);
        });
        assertThat(acceptedDuration(file, stage).toNanos()).isBetween(999_937_500L, 1_000_062_500L);
    }

    @Test
    @ResourceLock(LARGE_RECORDING)
    void rejectsOneExtraNativeSampleBeforeDispatchEvenIfItFitsAfterDownsampling() throws Exception {
        Path file = root.resolve("lecture.m4a");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi",
                "-i", "anullsrc=cl=mono:r=48000", "-af", "atrim=end_sample=345600001",
                "-c:a", "alac", "-movie_timescale", "48000", "-threads", "1"));
        var stage = stage(Format.M4A, "audio/mp4");
        assertThat(Files.size(file)).isLessThan(250_000_000);
        assertThat(validateUpload(file, stage)).isEqualTo(RecordingInspector.Failure.DURATION_LIMIT_EXCEEDED);
        verify(metrics).recordEvent(DocumentIngestionMetrics.Stage.VALIDATION, DocumentIngestionMetrics.Outcome.REJECTED,
                DocumentIngestionMetrics.Reason.RESOURCE_LIMIT);
        assertInvalid(converter(this::recordSuccess), file, stage);
        assertThat(calls).isEmpty();
    }

    @Test
    void stopsBeforeDispatchWhenTheReopenedSourceExceedsEitherLimit() throws Exception {
        var stage = stage(Format.WAV, "audio/wav");
        var converter = converter(this::recordSuccess);
        var file = wave(16_000);
        assertThat(validateUpload(file, stage)).isInstanceOf(RecordingInspector.Verified.class);
        try (var out = new RandomAccessFile(file.toFile(), "rw")) {
            out.setLength(250_000_001);
        }
        assertInvalid(converter, file, stage);
        assertInvalid(converter, wave(7_201 * 16_000), stage);
        assertThat(calls).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"3,0.2,7.2", "0.005,7200,7207"})
    void rejectsUnexplainedGapsAndOverLimitPresentations(String start, String gap, double duration) throws Exception {
        Path file = root.resolve("gap.mp4");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error",
                "-f", "lavfi", "-i", "color=s=32x32:r=5:d=1",
                "-f", "lavfi", "-i", "sine=duration=7:sample_rate=48000",
                "-af", "asetpts=PTS+gte(T\\," + start + ")*" + gap + "/TB",
                "-c:v", "mpeg4", "-threads", "1", "-c:a", "alac",
                "-movflags", "+frag_keyframe+empty_moov+default_base_moof", "-frag_duration", "2000000"));
        Path report = root.resolve("duration");
        var probe = new ProcessBuilder("ffprobe", "-v", "error", "-select_streams", "a:0",
                "-show_entries", "stream=duration", "-of", "default=nw=1:nk=1", "gap.mp4")
                .directory(root.toFile()).redirectOutput(report.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        runFixtureProcess(probe, file);
        // Same seven seconds of decoded audio. Only the placement and length of the timestamp gap vary.
        assertThat(Double.parseDouble(Files.readString(report).strip())).isEqualTo(duration);
        Path pcm = root.resolve("decoded.pcm");
        generate(pcm, List.of("ffmpeg", "-nostdin", "-v", "error", "-xerror", "-i", "gap.mp4",
                "-map", "0:a:0", "-ac", "1", "-ar", "16000", "-f", "s16le"));
        assertThat(Files.size(pcm)).isEqualTo(7 * 16000 * 2);
        var stage = stage(Format.MP4, "video/mp4");
        if (duration > 7200) {
            assertThat(validateUpload(file, stage)).isEqualTo(RecordingInspector.Failure.DURATION_LIMIT_EXCEEDED);
            assertInvalid(converter(this::recordSuccess), file, stage);
            assertThat(calls).isEmpty();
        } else {
            assertRejectedRecording(file, stage);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"aac", "alac"})
    void handlesEncoderPrimingInDelayedMovieHeaders(String codec) throws Exception {
        Path file = root.resolve("delayed.mp4");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error",
                "-f", "lavfi", "-i", "testsrc2=s=128x128:r=25:d=7",
                "-f", "lavfi", "-i", "sine=duration=7:sample_rate=48000",
                "-c:v", "libx264", "-threads", "1", "-c:a", codec,
                "-movflags", "+frag_keyframe+delay_moov+skip_trailer", "-frag_duration", "2000000"));
        var stage = stage(Format.MP4, "video/mp4");
        var offsets = packetOffsets(file);
        byte[] bytes = extendMdatToEof(file);
        assertThat(acceptedDuration(file, stage)).isEqualTo(Duration.ofSeconds(7));
        Files.write(file, Arrays.copyOf(bytes, offsets.get(offsets.size() - 1)));
        assertRejectedRecording(file, stage);
    }

    @Test
    void acceptsHybridMp4WithOnlyTheFirstPartInTheInitialIndex() throws Exception {
        Path file = root.resolve("hybrid.mp4");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                "sine=duration=5:sample_rate=44100", "-c:a", "alac", "-movflags", "+frag_keyframe",
                "-frag_duration", "1000000"));
        assertThat(new String(Files.readAllBytes(file), US_ASCII)).containsSubsequence("moov", "mdat", "moof", "mdat");
        assertCompleteRecording(file, stage(Format.MP4, "audio/mp4"));
    }

    @Test
    void readsVersionOneMovieClockAndRejectsZeroTimescale() throws Exception {
        Path file = root.resolve("high.m4a");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                "sine=duration=5:sample_rate=44100", "-c:a", "alac", "-movflags", "+faststart",
                "-movie_timescale", "1000000000"));
        byte[] bytes = Files.readAllBytes(file);
        int header = new String(bytes, US_ASCII).indexOf("mvhd");
        assertThat(bytes[header + 4]).isEqualTo((byte) 1);
        assertThat(ByteBuffer.wrap(bytes).getInt(header + 24)).isEqualTo(1_000_000_000);
        var stage = stage(Format.M4A, "audio/mp4");
        assertCompleteRecording(file, stage);
        ByteBuffer.wrap(bytes).putInt(header + 24, 0);
        Files.write(file, bytes);
        assertRejectedRecording(file, stage);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 14})
    void rejectsMissingFinalPacketEvenBelowOneMovieTick(int tailSamples) throws Exception {
        Path file = root.resolve("lecture.m4a");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                "sine=duration=5:sample_rate=44100", "-af", "atrim=end_sample=" + (4096 * 50 + tailSamples),
                "-c:a", "alac", "-movflags", "+faststart"));
        var offsets = packetOffsets(file);
        var stage = stage(Format.M4A, "audio/mp4");
        byte[] bytes = extendMdatToEof(file);
        assertThat(acceptedDuration(file, stage)).isBetween(Duration.ofMillis(4643), Duration.ofMillis(4645));
        Files.write(file, Arrays.copyOf(bytes, offsets.get(offsets.size() - 1)));
        assertRejectedRecording(file, stage);
    }

    @ParameterizedTest
    @CsvSource({"alac,0.15,1.5", "alac,12.15,61.5", "aac,0.15,1.5", "aac,12.15,61.5"})
    void acceptsStreamCopyEditsAtBothMovieTimescales(String codec, String start, String length) throws Exception {
        Path original = root.resolve("source.m4a");
        generate(original, List.of("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                "sine=duration=90:sample_rate=44100", "-c:a", codec, "-movflags", "+faststart"));
        var stage = stage(Format.M4A, "audio/mp4");
        List<Duration> durations = new ArrayList<>();
        List<byte[]> media = new ArrayList<>();
        for (int scale : List.of(44100, 1000)) {
            Path clip = root.resolve("clip-" + scale + ".m4a");
            generate(clip, List.of("ffmpeg", "-nostdin", "-v", "error", "-ss", start, "-t", length,
                    "-i", "source.m4a", "-c:a", "copy", "-movflags", "+faststart", "-movie_timescale",
                    Integer.toString(scale)));
            byte[] bytes = Files.readAllBytes(clip);
            var boxes = new String(bytes, US_ASCII);
            assertThat(ByteBuffer.wrap(bytes).getInt(boxes.indexOf("mvhd") + 16)).isEqualTo(scale);
            media.add(Arrays.copyOfRange(bytes, boxes.indexOf("mdat") + 4, bytes.length));
            durations.add(acceptedDuration(clip, stage));
        }
        assertThat(media.get(0)).isEqualTo(media.get(1));
        assertThat(durations.get(0).minus(durations.get(1)).abs()).isLessThanOrEqualTo(Duration.ofMillis(1));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void requiresEveryFragmentPacketEvenWithGroupedPcm(boolean hybrid) throws Exception {
        Path file = root.resolve("pcm.mp4");
        String flags = hybrid ? "+frag_keyframe+skip_trailer"
                : "+frag_keyframe+empty_moov+default_base_moof+skip_trailer";
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                "sine=duration=5:sample_rate=44100", "-c:a", "pcm_s16le", "-f", "mov", "-brand", "isom",
                "-movflags", flags, "-frag_duration", "2000000"));
        var stage = stage(Format.MP4, "audio/mp4");
        var offsets = packetOffsets(file);
        byte[] bytes = extendMdatToEof(file);
        String boxes = new String(bytes, US_ASCII);
        assertThat(boxes.indexOf("mdat") < boxes.indexOf("moof")).isEqualTo(hybrid);
        assertThat(boxes).containsSubsequence("moof", "trun", "mdat", "moof", "trun", "mdat");
        assertCompleteRecording(file, stage);
        Files.write(file, Arrays.copyOf(bytes, offsets.get(offsets.size() - 1)));
        assertRejectedRecording(file, stage);
    }

    @Test
    void countsSamplesWhenTheDemuxerGroupsPcmFrames() throws Exception {
        Path file = root.resolve("pcm.mp4");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                "sine=duration=1:sample_rate=44100", "-c:a", "pcm_s16le", "-f", "mov", "-brand", "isom",
                "-movflags", "+faststart"));
        var stage = stage(Format.MP4, "audio/mp4");
        byte[] bytes = extendMdatToEof(file);
        assertThat(acceptedDuration(file, stage)).isEqualTo(Duration.ofSeconds(1));
        var offsets = packetOffsets(file);
        Files.write(file, Arrays.copyOf(bytes, offsets.get(offsets.size() - 1)));
        assertRejectedRecording(file, stage);
    }

    private byte[] extendMdatToEof(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        int start = new String(bytes, US_ASCII).lastIndexOf("mdat") - 4;
        assertThat(start).isPositive();
        var buffer = ByteBuffer.wrap(bytes);
        assertThat(buffer.getInt(start)).isEqualTo(bytes.length - start);
        buffer.putInt(start, 0);
        Files.write(file, bytes);
        return bytes;
    }

    private Duration acceptedDuration(Path file, Stage stage) throws IOException {
        var inspection = validateUpload(file, stage);
        assertThat(inspection).isInstanceOf(RecordingInspector.Verified.class);
        var verified = (RecordingInspector.Verified) inspection;
        assertThat(verified.format()).isEqualTo(stage.format());
        assertThat(verified.mime()).isEqualTo(stage.mime());
        assertThat(verified.audioStream()).isEqualTo(stage.audioStream());
        assertThat(verified.measuredBytes()).isEqualTo(Files.size(file));
        int before = calls.size();
        try (var input = Files.newInputStream(file)) {
            var result = converter(this::recordSuccess).convert(stage, input, NEW);
            assertThat(result.status()).isEqualTo(Status.COMPLETE);
        }
        assertThat(working).isEmptyDirectory();
        assertThat(calls).hasSize(before + 1);
        Duration sent = calls.get(before).chunk().duration();
        var measured = verified.duration();
        long nanos = measured.ticks() * 1_000_000_000L / measured.ticksPerSecond();
        assertThat(Math.abs(sent.toNanos() - nanos)).isLessThanOrEqualTo(62_500);
        return sent;
    }

    private Path alac(String name, String flags) throws Exception {
        Path file = root.resolve(name);
        var args = new ArrayList<>(List.of("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                "sine=duration=5:sample_rate=44100", "-c:a", "alac", "-movflags", flags));
        if (flags.contains("empty_moov")) {
            args.addAll(List.of("-frag_duration", "1000000"));
        }
        generate(file, args);
        return file;
    }

    private RecordingInspector.Result validateUpload(Path file, Stage stage) throws IOException {
        var validation = new DocumentValidationServiceImpl(DocumentProcessingLimits.defaults(),
                metrics, mime, new FfmpegRecordingInspector(limits, clock, working));
        var upload = new MockMultipartFile("file", file.getFileName().toString(), stage.mime(), Files.readAllBytes(file));
        var result = validation.validateRecordingUpload(upload, stage.audioStream(), DEADLINE);
        assertThat(working).isEmptyDirectory();
        return result;
    }

    private void assertCompleteRecording(Path file, Stage stage) throws IOException {
        assertThat(acceptedDuration(file, stage)).isEqualTo(Duration.ofSeconds(5));
    }

    private void assertRejectedRecording(Path file, Stage stage) throws IOException {
        var inspected = validateUpload(file, stage);
        int before = calls.size();
        assertInvalid(converter(this::recordSuccess), file, stage);
        assertThat(calls).hasSize(before);
        assertThat(inspected).isEqualTo(RecordingInspector.Failure.INVALID_SOURCE);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void checksEitherIndexCountAfterALargeId3Tag(int flag) throws Exception {
        Path file = root.resolve("single-count.mp3");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                "sine=duration=1:sample_rate=11025", "-b:a", "32k", "-metadata", "comment=" + "x".repeat(5000),
                "-write_xing", "1"));
        byte[] data = Files.readAllBytes(file);
        int marker = new String(data, US_ASCII).indexOf("Info");
        assertThat(marker).isGreaterThan(4096);
        ByteBuffer index = ByteBuffer.wrap(data);
        assertThat(index.getInt(marker + 4) & 3).isEqualTo(3);
        // Keep just the frame count (flag 1) or byte count (flag 2) in the first optional field.
        index.putInt(marker + 4, flag);
        if (flag == 2) {
            index.putInt(marker + 8, index.getInt(marker + 12));
        }
        Files.write(file, data);
        assertThat(Mp3FrameIndex.validatedAudioEnd(file)).isEqualTo(data.length);
        Files.write(file, Arrays.copyOf(data, data.length - 1));
        assertInvalid(converter(this::recordSuccess), file, stage(Format.MP3, "audio/mpeg"));
        assertThat(calls).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"-1,COMPLETE", "0,DEADLINE", "1,DEADLINE"})
    void checksDeadlineAfterReadingLastRetainedPartAndKeepsItsReceipt(long nanos, Status expected) throws Exception {
        var converter = converter(this::recordSuccess);
        Path file = wave(16000);
        Part saved = run(converter, file, NEW).parts().get(0);
        var read = new AtomicBoolean();
        var result = run(converter, file, segment -> {
            assertThat(segment).isEqualTo(saved.segment());
            read.set(true);
            when(clock.instant()).thenReturn(DEADLINE.plusNanos(nanos));
            return saved;
        });
        assertThat(read).isTrue();
        assertThat(result.parts()).containsExactly(saved);
        assertThat(calls).containsExactly(saved.request());
        assertThat(result.status()).isEqualTo(expected);
        if (expected == Status.DEADLINE) {
            assertThatThrownBy(result::text).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void retainsTheFinalProviderReceiptWhenTheCallUsesUpTheDeadline() throws Exception {
        var result = run(converter(request -> {
            when(clock.instant()).thenReturn(DEADLINE);
            return recordSuccess(request);
        }), wave(16000), NEW);
        assertThat(calls).hasSize(1);
        assertThat(result.parts()).extracting(Part::result).containsExactly(success(calls.get(0)));
        assertThat(result.status()).isEqualTo(Status.DEADLINE);
    }

    @Test
    @ResourceLock(LARGE_RECORDING)
    void rejectsDuplicateDispatchIdAcrossChunks() throws Exception {
        UUID duplicate = UUID.randomUUID();
        Conversion result = run(converter(this::recordSuccess), wave(FRAME_CAPACITY + 1),
                segment -> new Dispatch(duplicate));
        assertThat(result.status()).isEqualTo(Status.INVALID_EVIDENCE);
        assertThat(result.parts()).hasSize(1);
        assertThat(calls).extracting(r -> r.invocation().dispatchId()).containsExactly(duplicate);
    }

    @Test
    @ResourceLock(LARGE_RECORDING)
    void keepsTheSelectedTrackAndExactPresentationDurationOfALongLecture() throws Exception {
        Path file = root.resolve("lecture.mp4");
        generate(file, List.of("ffmpeg", "-nostdin", "-v", "error",
                "-f", "lavfi", "-i", "color=s=32x32:r=1:d=6600",
                "-f", "lavfi", "-i", "sine=duration=0.5:sample_rate=16000",
                "-f", "lavfi", "-i", "anullsrc=r=16000:cl=mono:d=6600",
                "-map", "0:v", "-map", "1:a", "-map", "2:a", "-c:v", "mpeg4", "-threads", "1", "-c:a", "aac"));
        Stage stage = new Stage(recording, revision, Format.MP4, "video/mp4", 1, stageId, CONFIGURATION, DEADLINE);
        try (var input = Files.newInputStream(file)) {
            var result = converter(this::recordSuccess).convert(stage, input, NEW);
            assertThat(result.status()).isEqualTo(Status.COMPLETE);
            assertThat(calls).hasSize(9);
            assertThat(calls).allSatisfy(request -> {
                assertThat(request.chunk().encodedBytes()).isLessThanOrEqualTo(MAX_FILE_BYTES);
                assertThat(request.deadline()).isEqualTo(DEADLINE);
            });
            var last = result.parts().get(8).segment();
            assertThat(last.offset().plus(last.duration())).isEqualTo(Duration.ofMinutes(110));
        }
    }

    @Test
    void rejectsMissingAudioCorruptTailDisallowedAndMislabeledSourcesBeforeDispatch() throws Exception {
        var converter = converter(this::recordSuccess);
        Path silentVideo = fixture(Format.MP4, true, false);
        Path audio = wave(16_000);
        try (var file = new RandomAccessFile(audio.toFile(), "rw")) {
            file.setLength(10_000);
        }
        assertInvalid(converter, silentVideo, stage(Format.MP4, "video/mp4"));
        assertInvalid(converter, audio, stage(Format.WAV, "audio/wav"));
        assertInvalid(converter, silentVideo, stage(Format.WAV, "audio/wav"));
        Path video = fixture(Format.WEBM, true, true);
        assertInvalid(converter, video, stage(Format.WEBM, "audio/webm"));
        assertInvalid(converter, video, stage(Format.MP4, "video/mp4"));
        assertInvalid(converter, video, stage(Format.WEBM, "video/mp4"));
        var restricted = new AudioVideoTranscribingConverter(new RecordingMimeProperties(Set.of("audio/wav")),
                limits, clock, working, source, this::recordSuccess);
        assertInvalid(restricted, video, stage(Format.WEBM, "video/webm"));
        assertThat(restricted.supports("lecture.webm")).isFalse();
        assertThat(restricted.supports("audio/webm")).isFalse();
        assertThat(restricted.supports("audio/wav")).isTrue();
        try (var file = new RandomAccessFile(video.toFile(), "rw")) {
            file.setLength(file.length() - 200);
        }
        assertInvalid(converter, video, stage(Format.WEBM, "video/webm"));
        assertThat(calls).isEmpty();
    }

    @Test
    void keepsTheByteOnlyPathIneligibleAndExistingTextOutputUnchanged() throws Exception {
        DocumentConverter recordingConverter = converter(this::recordSuccess);
        assertThat(recordingConverter.supports(null)).isFalse();
        for (String filename : List.of("lecture.pdf", "notes.txt", "notes.epub", "notes.srt", "video.avi")) {
            assertThat(recordingConverter.supports(filename)).isFalse();
        }
        byte[] notes = "Private notes".getBytes(US_ASCII);
        assertThatThrownBy(() -> recordingConverter.convert(notes)).isInstanceOf(ConversionException.class);
        var existing = new DocumentConversionService(List.of(recordingConverter, new TxtPassthroughConverter()),
                new MimeTypeDetector());
        assertThat(existing.convert("notes.txt", notes).text()).isEqualTo("Private notes");
        assertThat(calls).isEmpty();
    }

    @Test
    void refusesUnknownConfigurationActiveTransactionsAndExpiredStagesBeforeReading() {
        RecordingConverter converter = converter(this::recordSuccess);
        var input = new InputStream() {
            public int read() { throw new AssertionError("Unexpected source read"); }
        };
        var stage = stage(Format.WAV, "audio/wav");
        var future = new Stage(recording, revision, Format.WAV, "audio/wav", 0, stageId,
                new ConfigurationRef(CONFIGURATION.id(), CONFIGURATION.version() + 1), DEADLINE);
        assertThat(converter.convert(future, input, NEW).status()).isEqualTo(Status.INVALID_EVIDENCE);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThatThrownBy(() -> converter.convert(stage, input, NEW)).isInstanceOf(IllegalStateException.class);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        when(clock.instant()).thenReturn(DEADLINE, DEADLINE.plusNanos(1));
        assertThat(converter.convert(stage, input, NEW).status()).isEqualTo(Status.DEADLINE);
        assertThat(converter.convert(stage, input, NEW).status()).isEqualTo(Status.DEADLINE);
        assertThat(calls).isEmpty();
    }

    @Test
    void keepsInputFailureSeparateFromInvalidMediaAndDoesNotRevealExceptionDetails() {
        var converter = converter(this::recordSuccess);
        var stage = stage(Format.MP3, "audio/mpeg");
        var unreadable = new InputStream() {
            public int read() throws IOException { throw new IOException(PRIVATE_TEXT); }
        };
        var failed = converter.convert(stage, unreadable, NEW);
        assertThat(failed.status()).isEqualTo(Status.UNAVAILABLE);
        assertThat(failed.toString()).doesNotContain(PRIVATE_TEXT);
        for (byte[] invalid : List.of(new byte[0], "not audio".getBytes(US_ASCII))) {
            assertThat(converter.convert(stage, new ByteArrayInputStream(invalid), NEW).status())
                    .isEqualTo(Status.INVALID_SOURCE);
        }
        assertThat(calls).isEmpty();
    }

    private void assertInvalid(RecordingConverter converter, Path file, Stage stage) throws IOException {
        try (var input = Files.newInputStream(file)) {
            var result = converter.convert(stage, input, segment -> {
                throw new AssertionError("Invalid input reached the dispatch plan");
            });
            assertThat(result.status()).isEqualTo(Status.INVALID_SOURCE);
            assertThat(result.parts()).isEmpty();
            assertThat(working).isEmptyDirectory();
        }
    }

    private Stage stage(Format format, String type) {
        return new Stage(recording, revision, format, type, 0, stageId, CONFIGURATION, DEADLINE);
    }

    private RecordingConverter converter(MediaTranscriptionService service) {
        return new AudioVideoTranscribingConverter(mime, limits, clock, working, source, service);
    }

    private Conversion run(RecordingConverter converter, Path file, StagePlan plan) throws IOException {
        try (var input = Files.newInputStream(file)) {
            return converter.convert(stage(Format.WAV, "audio/wav"), input, plan);
        }
    }

    private Result recordSuccess(Request request) {
        calls.add(request);
        return success(request);
    }

    private static Result success(Request request) {
        return new Result(request.invocation(), DISPATCHED, new ProviderTranscript(
                PRIVATE_TEXT + " " + request.chunk().ordinal(), new ProviderProvenance("model", "private-provenance")));
    }

    private static void assertWave(byte[] bytes, int length) {
        var buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        assertThat(new String(bytes, 0, 4, US_ASCII)).isEqualTo("RIFF");
        assertThat(buffer.getInt(4)).isEqualTo(length - 8);
        assertThat(new String(bytes, 8, 8, US_ASCII)).isEqualTo("WAVEfmt ");
        assertThat(buffer.getShort(20)).isEqualTo((short) 1);
        assertThat(buffer.getShort(22)).isEqualTo((short) 1);
        assertThat(buffer.getInt(24)).isEqualTo(16_000);
        assertThat(buffer.getShort(34)).isEqualTo((short) 16);
        assertThat(new String(bytes, 36, 4, US_ASCII)).isEqualTo("data");
        assertThat(buffer.getInt(40)).isEqualTo(length - 44);
    }

    // A sparse mono source with changing markers, including both sides of the exact frame boundary.
    private Path wave(int frames) throws IOException {
        Path file = root.resolve("synthetic.wav");
        try (var out = new RandomAccessFile(file.toFile(), "rw")) {
            var header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
            header.put("RIFF".getBytes(US_ASCII)).putInt(36 + frames * 2).put("WAVEfmt ".getBytes(US_ASCII))
                    .putInt(16).putShort((short) 1).putShort((short) 1).putInt(16_000).putInt(32_000)
                    .putShort((short) 2).putShort((short) 16).put("data".getBytes(US_ASCII)).putInt(frames * 2);
            out.write(header.array());
            out.setLength(44L + frames * 2L);
            for (int i = 0; i < frames; i += 8191) {
                out.seek(44L + i * 2L);
                out.writeShort(i);
            }
            out.seek(44L + (frames / 2 - 1) * 2L);
            out.writeInt(0x1234abcd);
        }
        return file;
    }

    private Path fixture(Format format, boolean video, boolean audio) throws Exception {
        Path file = root.resolve("lecture." + format.name().toLowerCase(Locale.ROOT));
        var command = new ArrayList<>(List.of("ffmpeg", "-nostdin", "-v", "error"));
        if (video) {
            command.addAll(List.of("-f", "lavfi", "-i", "color=s=32x32:d=0.5"));
        }
        if (audio) {
            command.addAll(List.of("-f", "lavfi", "-i", "sine=duration=0.5:sample_rate=16000"));
        }
        if (video) {
            command.addAll(List.of("-c:v", format == Format.WEBM ? "libvpx-vp9" : "mpeg4", "-threads", "1"));
        }
        generate(file, command);
        return file;
    }

    private void generate(Path file, List<String> arguments) throws Exception {
        var command = new ArrayList<>(arguments);
        command.add(file.getFileName().toString());
        var builder = new ProcessBuilder(command).directory(root.toFile())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD);
        runFixtureProcess(builder, file);
    }

    private static void runFixtureProcess(ProcessBuilder builder, Path file) throws Exception {
        builder.environment().clear();
        Process process = builder.start();
        try {
            assertThat(process.waitFor(90, TimeUnit.SECONDS)).isTrue();
            assertThat(process.exitValue()).as("Generated synthetic %s", file.getFileName()).isZero();
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().onExit().join();
            }
        }
    }
}
