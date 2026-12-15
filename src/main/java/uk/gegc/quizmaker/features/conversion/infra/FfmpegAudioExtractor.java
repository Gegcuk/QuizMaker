package uk.gegc.quizmaker.features.conversion.infra;

import lombok.extern.slf4j.Slf4j;
import com.fasterxml.jackson.databind.ObjectMapper;
import uk.gegc.quizmaker.features.conversion.application.AudioTrackDiscovery;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps.AudioDuration;
import uk.gegc.quizmaker.features.conversion.application.RecordingConverter.Status;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector.Request;
import uk.gegc.quizmaker.features.conversion.config.RecordingLimitsProperties;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static uk.gegc.quizmaker.features.conversion.application.RecordingConverter.Status.*;
import static uk.gegc.quizmaker.features.conversion.infra.PreparedWaveSource.FRAME_BYTES;
import static uk.gegc.quizmaker.features.conversion.infra.PreparedWaveSource.SAMPLE_RATE;

/** One private, seekable working directory per conversion. Decode completely before the first dispatch. */
@Slf4j
final class FfmpegAudioExtractor implements AutoCloseable {
    private static final String MOV = "mov,mp4,m4a,3gp,3g2,mj2";
    private static final String WEBM = "matroska,webm";
    private static final String FORMATS = "mp3,wav," + MOV + "," + WEBM;

    private final Path directory;
    private final Request request;
    private final Clock clock;
    private final RecordingLimitsProperties limits;
    private final RecordingCaps caps;

    FfmpegAudioExtractor(Path root, Request request, Clock clock, RecordingLimitsProperties limits) throws IOException {
        this.request = request;
        this.clock = clock;
        this.limits = limits;
        this.caps = new RecordingCaps(limits);
        directory = Files.createTempDirectory(root, "recording-",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    }

    Path pcm() {
        return directory.resolve("audio.pcm");
    }

    record Extraction(long measuredBytes, AudioDuration duration, long pcmFrames) { }

    private long stage(InputStream source) throws IOException, Stopped, RecordingCaps.Rejected {
        try (var output = Files.newOutputStream(directory.resolve("input"))) {
            return caps.copy(source, output, this::checkBudget);
        }
    }

    AudioTrackDiscovery.Result discover(InputStream source) throws IOException, Stopped, RecordingCaps.Rejected {
        long bytes = stage(source);
        var tracks = run(new ProcessBuilder("ffprobe", "-v", "error", "-protocol_whitelist", "file",
                "-format_whitelist", FORMATS, "-select_streams", "a", "-show_entries",
                "stream=index:stream_tags=language", "-of", "json", "input"), Probe.CATALOG, report -> {
            // Bound untrusted tag output in memory and drain the pipe even on overflow.
            int capacity = 1 << 20;
            byte[] json = report.readNBytes(capacity + 1);
            if (json.length > capacity) {
                report.transferTo(java.io.OutputStream.nullOutputStream());
                throw new IOException("Oversized probe report");
            }
            var streams = new ObjectMapper().readTree(json).path("streams");
            if (!streams.isArray()) throw new IOException("Missing stream report");
            var result = new ArrayList<AudioTrackDiscovery.Track>();
            for (var stream : streams) {
                if (!stream.path("index").isIntegralNumber()) throw new IOException("Missing stream index");
                String code = stream.path("tags").path("language").asText("").toLowerCase(Locale.ROOT);
                result.add(new AudioTrackDiscovery.Track(result.size(),
                        code.matches("[a-z]{2,3}") && !code.equals("und") ? code : null));
            }
            return result;
        });
        checkBudget();
        if (tracks.isEmpty()) throw new Stopped(INVALID_SOURCE);
        return new AudioTrackDiscovery.Result(tracks, bytes, null);
    }

    Extraction extract(InputStream source) throws IOException, Stopped, RecordingCaps.Rejected {
        long measuredBytes = stage(source);

        boolean webm = request.format() == Format.WEBM;
        AudioInput audio = webm ? selectWebm() : new AudioInput("input", request.audioStream());
        StreamInfo info = inspect(audio);
        long maxFrames = limits.maxDuration().toSeconds() * SAMPLE_RATE;
        long maxBytes = (maxFrames + info.paddingFrames()) * FRAME_BYTES;
        // Leave room for an excess frame. A truncated output must never be mistaken for an exact-limit input.
        var decoded = run(new ProcessBuilder("ffmpeg", "-nostdin", "-v", "error", "-xerror", "-err_detect", "explode",
                "-protocol_whitelist", "file", "-format_whitelist", FORMATS, "-i", audio.file(),
                "-map", "0:a:" + audio.stream(), "-vn", "-sn", "-dn", "-map_metadata", "-1",
                "-af", DecodedSamples.filter(info.sampleRate(), webm),
                "-ac", "1", "-ar", Integer.toString(SAMPLE_RATE), "-c:a", "pcm_s16le",
                "-f", "s16le", "-fs", Long.toString(maxBytes + FRAME_BYTES), "audio.pcm"),
                stream -> DecodedSamples.read(stream, webm));
        long bytes = Files.size(pcm());
        if (bytes == 0 || bytes % FRAME_BYTES != 0) {
            throw new Stopped(INVALID_SOURCE);
        }
        long frames = bytes / FRAME_BYTES;
        // Detect output stopped by -fs before comparing the decoder and the resampler.
        long minimumFrames = frames - info.paddingFrames();
        if (minimumFrames > 0) {
            caps.checkDuration(minimumFrames, SAMPLE_RATE);
        }
        long samples = decoded.count();
        if (samples <= 0 || Math.abs(rescale(samples, info.sampleRate(), SAMPLE_RATE) - frames) > 1) {
            throw new Stopped(UNAVAILABLE);
        }
        if (webm) {
            // Gaps count toward the limit but do not add audio to the quote or the dispatched PCM.
            caps.checkDuration(decoded.timelineTicks(), info.sampleRate());
        }
        return measure(info, measuredBytes, samples, frames);
    }

    private Extraction measure(StreamInfo info, long measuredBytes, long samples, long frames)
            throws IOException, Stopped, RecordingCaps.Rejected {
        AudioDuration presentation = info.presentation();
        if (presentation != null) {
            long expected = rescale(presentation.ticks(), presentation.ticksPerSecond(), SAMPLE_RATE);
            // AAC tail padding can hide a leading synchronization gap in the total frame count.
            // Measure that gap independently, after checking the unadjusted presentation cap.
            if (info.fragmented() && (info.paddingFrames() > 0 || expected - frames > info.toleranceFrames())) {
                long gap = initialGapTicks(info.sampleRate(), presentation.ticksPerSecond());
                presentation = caps.checkDuration(presentation.ticks() - gap, presentation.ticksPerSecond());
                expected = rescale(presentation.ticks(), presentation.ticksPerSecond(), SAMPLE_RATE);
            }
            if (expected <= 0 || expected - frames > info.toleranceFrames()
                    || frames - expected > info.paddingFrames() + info.toleranceFrames()) {
                throw new Stopped(INVALID_SOURCE);
            }
            // Only AAC can have a padded final access unit beyond the presentation edit.
            if (info.paddingFrames() > 0) {
                frames = Math.min(frames, expected);
                if (endsAfterPresentation(samples, info.sampleRate(), presentation)) {
                    return new Extraction(measuredBytes, presentation, frames);
                }
            }
        }
        AudioDuration duration = caps.checkDuration(samples, info.sampleRate());
        return new Extraction(measuredBytes, duration, frames);
    }

    private static boolean endsAfterPresentation(long samples, int sampleRate, AudioDuration presentation) {
        var decoded = BigInteger.valueOf(samples).multiply(BigInteger.valueOf(presentation.ticksPerSecond()));
        var presented = BigInteger.valueOf(presentation.ticks()).multiply(BigInteger.valueOf(sampleRate));
        return decoded.compareTo(presented) > 0;
    }

    private static long rescale(long ticks, int from, int to) {
        return BigDecimal.valueOf(ticks).multiply(BigDecimal.valueOf(to))
                .divide(BigDecimal.valueOf(from), 0, RoundingMode.HALF_UP).longValueExact();
    }

    private record StreamInfo(int sampleRate, AudioDuration presentation, long paddingFrames,
                              long toleranceFrames, boolean fragmented) { }

    // A muxer can stretch the first interval to align tracks, or include AAC priming that the
    // decoder skips. Measure elapsed time and decoded samples over the same two-packet prefix.
    private long initialGapTicks(int rate, int ticksPerSecond) throws IOException, Stopped {
        Path report = directory.resolve("streams");
        run(new ProcessBuilder("ffprobe", "-v", "error", "-protocol_whitelist", "file",
                "-format_whitelist", MOV, "-select_streams", "a:" + request.audioStream(),
                "-read_intervals", "%+#2", "-show_entries",
                "packet=pts_time:packet_side_data=:frame=pts_time,nb_samples:frame_side_data=",
                "-of", "compact", "input").redirectOutput(report.toFile()));
        try {
            var lines = Files.readAllLines(report);
            var packet = lines.stream().filter(line -> line.startsWith("packet|")).findFirst();
            var frames = lines.stream().filter(line -> line.startsWith("frame|")).toList();
            if (packet.isEmpty() || frames.isEmpty() || frames.size() > 2) {
                return 0;
            }
            var start = new BigDecimal(field(packet.get(), "pts_time"));
            var end = new BigDecimal(field(frames.get(frames.size() - 1), "pts_time"));
            // A discarded priming packet produces no frame before the first audible sample.
            int samples = frames.size() == 1 ? 0 : Integer.parseInt(field(frames.get(0), "nb_samples"));
            var sampleRate = BigDecimal.valueOf(rate);
            var gap = end.subtract(start).multiply(sampleRate).subtract(BigDecimal.valueOf(samples));
            if (samples < 0 || gap.signum() <= 0) {
                return 0;
            }
            return gap.multiply(BigDecimal.valueOf(ticksPerSecond))
                    .divide(sampleRate, 0, RoundingMode.HALF_UP).longValueExact();
        } catch (ArithmeticException | NumberFormatException invalid) {
            throw new Stopped(INVALID_SOURCE);
        }
    }

    private record AudioInput(String file, int stream) {}

    private AudioInput selectWebm() throws IOException, Stopped {
        Path input = directory.resolve("input");
        List<String> fields = streamFields("input", Probe.CATALOG);
        try (InputStream stream = Files.newInputStream(input)) {
            if (!fields.contains("format|format_name=" + WEBM)
                    || !webm(stream.readNBytes(4096), Files.size(input))) throw new Stopped(INVALID_SOURCE);
        }
        long tracks = fields.stream().filter(FfmpegAudioExtractor::isAudio).count();
        if (request.audioStream() >= tracks) throw new Stopped(INVALID_SOURCE);
        if (tracks == 1) return new AudioInput("input", 0);

        // Copy only the requested packets before enabling stream analysis. Opus needs the decoder's
        // native rate to apply end padding, even when the container advertises the encoder input rate.
        String selected = "selected.webm";
        run(new ProcessBuilder("ffmpeg", "-nostdin", "-v", "error", "-xerror", "-err_detect", "explode",
                "-protocol_whitelist", "file", "-format_whitelist", WEBM, "-nofind_stream_info", "-copyts",
                "-i", "input", "-map", "0:a:" + request.audioStream(),
                "-map_metadata", "-1", "-map_metadata:s", "-1", "-map_chapters", "-1",
                "-c:a", "copy", "-avoid_negative_ts", "disabled", "-fs", Long.toString(limits.maxBytes() + 1),
                "-f", "webm", selected));
        // An output stopped by -fs must never become evidence for a shorter recording.
        if (Files.size(directory.resolve(selected)) > limits.maxBytes()) throw new Stopped(UNAVAILABLE);
        Files.delete(input); // Release the staged copy before allocating PCM. Storage is never modified.
        return new AudioInput(selected, 0);
    }

    private static boolean isAudio(String line) {
        return line.startsWith("stream|") && line.contains("|codec_type=audio");
    }

    private List<String> streamFields(String file, Probe probe) throws IOException, Stopped {
        Path report = directory.resolve("streams");
        // Select structural fields only. Never pass source names, provider settings or user metadata to the command.
        run(new ProcessBuilder("ffprobe", "-v", "error", "-protocol_whitelist", "file",
                "-format_whitelist", FORMATS, "-show_entries",
                "stream=codec_type,codec_name,duration_ts,time_base,sample_rate,id,nb_frames,channels,bits_per_sample"
                        + ":stream_disposition=attached_pic:format=format_name",
                "-of", "compact", file).redirectOutput(report.toFile()), probe, stream -> null);
        List<String> fields = Files.readAllLines(report);
        boolean video = fields.stream().anyMatch(line -> line.startsWith("stream|") && line.contains("|codec_type=video")
                && !line.contains("|disposition:attached_pic=1"));
        if (video && request.mime().strip().regionMatches(true, 0, "audio/", 0, 6)) {
            throw new Stopped(INVALID_SOURCE);
        }
        return fields;
    }

    private StreamInfo inspect(AudioInput audio) throws IOException, Stopped, RecordingCaps.Rejected {
        Path input = directory.resolve(audio.file());
        IsoMediaIndex index = switch (request.format()) {
            case MP4, M4A -> new IsoMediaIndex(input, request.format(), this::checkBudget);
            default -> null;
        };
        Probe probe = request.format() == Format.WEBM ? Probe.SELECTED_AUDIO : Probe.CATALOG;
        List<String> fields = streamFields(audio.file(), probe);
        String selected = fields.stream().filter(FfmpegAudioExtractor::isAudio)
                .skip(audio.stream()).findFirst().orElseThrow(() -> new Stopped(INVALID_SOURCE));
        // FFmpeg shares demuxers across related containers. Verify the source family as well.
        boolean supported = switch (request.format()) {
            case WAV -> fields.contains("format|format_name=wav");
            case MP3 -> fields.contains("format|format_name=mp3") && selected.contains("|codec_name=mp3|");
            case M4A, MP4 -> fields.contains("format|format_name=" + MOV);
            case WEBM -> fields.contains("format|format_name=" + WEBM);
        };
        if (!supported) {
            throw new Stopped(INVALID_SOURCE);
        }
        if (request.format() == Format.MP3) {
            long end = Mp3FrameIndex.validatedAudioEnd(input);
            if (end < 0) {
                throw new Stopped(INVALID_SOURCE);
            }
            // Some decoders treat trailing tags as audio packets. Trim only the private staged copy.
            if (end < Files.size(input)) {
                try (var copy = Files.newByteChannel(input, StandardOpenOption.WRITE)) {
                    copy.truncate(end);
                }
            }
        }
        long fragmentSamples = index == null ? 0 : checkIndexedAudio(selected, index);
        try {
            int rate = Integer.parseInt(field(selected, "sample_rate"));
            if (rate <= 0) {
                throw new Stopped(INVALID_SOURCE);
            }
            if (index != null && !selected.contains("|duration_ts=N/A")) {
                String[] base = field(selected, "time_base").split("/");
                int numerator = Integer.parseInt(base[0]);
                if (base.length != 2 || numerator <= 0) {
                    throw new Stopped(INVALID_SOURCE);
                }
                // FFprobe's decimal duration and the 16 kHz transport both lose source ticks.
                long ticks = Math.multiplyExact(Long.parseLong(field(selected, "duration_ts")), numerator);
                AudioDuration presentation = caps.checkDuration(ticks, Integer.parseInt(base[1]));
                // Every ISO track must fit its timeline. Only AAC and ALAC use the edit checks below.
                boolean alac = selected.contains("|codec_name=alac|");
                if (!alac && !selected.contains("|codec_name=aac|")) {
                    return new StreamInfo(rate, null, 0, 0, false);
                }
                // One movie tick plus one output frame for resampling. Neither extends the duration cap.
                long tolerance = 1 + (SAMPLE_RATE + index.movieScale() - 1) / index.movieScale();
                // HE-AAC can emit up to 2048 output samples per access unit.
                long padding = alac ? 0 : (2048L * SAMPLE_RATE + rate - 1) / rate;
                return new StreamInfo(rate, presentation, padding, tolerance, fragmentSamples > 0);
            }
            return new StreamInfo(rate, null, 0, 0, false);
        } catch (ArithmeticException | NumberFormatException invalid) {
            throw new Stopped(INVALID_SOURCE);
        }
    }

    private long checkIndexedAudio(String selected, IsoMediaIndex index) throws IOException, Stopped {
        String declared = field(selected, "nb_frames");
        try {
            // nb_frames covers the initial sample table only. A hybrid track uses both indexes.
            long initial = "N/A".equals(declared) ? 0 : Integer.toUnsignedLong(Integer.parseUnsignedInt(declared));
            long fragments = index.fragmentSamples(field(selected, "id"));
            if (initial == 0 && fragments == 0) {
                throw new Stopped(INVALID_SOURCE);
            }
            long pcmPrefix = initialPcmBytes(selected, initial);
            // The index describes physical samples, including those hidden by edits. Only the real
            // decoder should apply the presentation edits. Stream sizes instead of retaining packets.
            PacketTotals actual = run(new ProcessBuilder("ffprobe", "-v", "error", "-protocol_whitelist", "file",
                    "-format_whitelist", MOV, "-ignore_editlist", "1", "-select_streams", "a:" + request.audioStream(),
                    "-show_entries", "packet=size:packet_side_data=", "-of", "default=nw=1:nk=1", "input"),
                    stream -> PacketTotals.read(stream, pcmPrefix));
            if (actual.count() < initial + fragments && actual.afterPcmPrefix() < fragments) {
                throw new Stopped(INVALID_SOURCE);
            }
            return fragments;
        } catch (NumberFormatException | ArithmeticException malformed) {
            throw new Stopped(INVALID_SOURCE);
        }
    }

    // Only the initial table can describe individual PCM frames grouped into larger packets.
    // Each fragment run still counts packets, even when the first part uses that convention.
    private static long initialPcmBytes(String selected, long initial) throws Stopped {
        if (initial == 0 || !field(selected, "codec_name").startsWith("pcm_")) {
            return 0;
        }
        int channels = Integer.parseInt(field(selected, "channels"));
        int bits = Integer.parseInt(field(selected, "bits_per_sample"));
        if (channels <= 0 || bits <= 0 || bits % 8 != 0) {
            return 0;
        }
        return Math.multiplyExact(initial, (long) channels * (bits / 8));
    }

    private record PacketTotals(long count, long afterPcmPrefix) {
        static PacketTotals read(InputStream input, long pcmPrefix) throws IOException {
            long count = 0;
            long bytes = 0;
            long prefixPackets = 0;
            // The only selected field is an integer packet size. No payload, side data or tags.
            try (var reader = new BufferedReader(new InputStreamReader(input, ISO_8859_1))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    int size = Integer.parseInt(line);
                    if (size > 0) {
                        count++;
                        bytes = Math.addExact(bytes, size);
                        if (bytes == pcmPrefix) {
                            prefixPackets = count;
                        }
                    }
                }
            }
            // A grouped prefix must end exactly on a packet boundary before any runs can count.
            return new PacketTotals(count, prefixPackets == 0 ? -1 : count - prefixPackets);
        }
    }

    private static String field(String line, String key) throws Stopped {
        return Arrays.stream(line.split("\\|")).filter(value -> value.startsWith(key + "="))
                .map(value -> value.substring(key.length() + 1)).findFirst().orElseThrow(() -> new Stopped(INVALID_SOURCE));
    }

    // Parse the EBML header, not an arbitrary "webm" string in a Matroska payload.
    private static boolean webm(byte[] prefix, long size) throws Stopped {
        ByteBuffer input = ByteBuffer.wrap(prefix);
        if (input.remaining() < 4 || input.getInt() != 0x1a45dfa3) {
            return false;
        }
        long headerSize = elementSize(input);
        if (headerSize < 0 || headerSize > input.remaining() - 5) {
            return false;
        }
        int end = input.position() + (int) headerSize;
        boolean found = false;
        while (input.position() < end) {
            if (end - input.position() < 3) {
                return false;
            }
            int id = Short.toUnsignedInt(input.getShort());
            long length = elementSize(input);
            if (length < 0 || length > end - input.position()) {
                return false;
            }
            if (id == 0x4282) {
                if (found || length != 4 || input.getInt() != 0x7765626d) {
                    return false;
                }
                found = true;
            } else {
                input.position(input.position() + (int) length);
            }
        }
        if (!found || input.getInt() != 0x18538067) {
            return false;
        }
        long segment = elementSize(input);
        return segment == -1 || segment == size - input.position();
    }

    private static long elementSize(ByteBuffer input) throws Stopped {
        if (!input.hasRemaining()) {
            throw new Stopped(INVALID_SOURCE);
        }
        int first = Byte.toUnsignedInt(input.get());
        int following = Integer.numberOfLeadingZeros(first) - 24;
        if (following > 7 || following > input.remaining()) {
            throw new Stopped(INVALID_SOURCE);
        }
        long size = first & (0x7f >> following);
        for (int i = 0; i < following; i++) {
            size = (size << 8) | Byte.toUnsignedInt(input.get());
        }
        return size == (1L << (7 * (following + 1))) - 1 ? -1 : size;
    }

    private void run(ProcessBuilder builder) throws IOException, Stopped {
        run(builder, stream -> null);
    }

    @FunctionalInterface
    private interface Report<T> {
        T read(InputStream input) throws IOException;
    }

    private enum Probe { CATALOG, SELECTED_AUDIO }

    private <T> T run(ProcessBuilder builder, Report<T> report) throws IOException, Stopped {
        return run(builder, Probe.SELECTED_AUDIO, report);
    }

    private <T> T run(ProcessBuilder builder, Probe probe, Report<T> report) throws IOException, Stopped {
        remaining();
        // Stream-info heuristics can decode a corrupt packet from a sibling before -select_streams
        // or -map takes effect. ISO media declares tracks in its headers. Decode only the
        // selected ordinal, including during packet checks and the later conversion pass.
        // For WebM only the catalog and stream copy skip analysis. Decode the isolated audio normally.
        if (request.format() == Format.MP4 || request.format() == Format.M4A
                || request.format() == Format.WEBM && probe == Probe.CATALOG) {
            builder.command().add(1, "-nofind_stream_info");
        }
        // WebM already contains packet boundaries. Re-parsing padded Opus packets causes false
        // decoder diagnostics on FFmpeg 8. Keep timestamp filling and all demuxer/decoder checks.
        if (request.format() == Format.WEBM) {
            builder.command().addAll(1, List.of("-fflags", "+noparse"));
        }
        builder.directory(directory.toFile());
        builder.environment().clear();
        Process process = builder.start();
        var errors = new FutureTask<>(() -> FfmpegDiagnostics.read(process.getErrorStream()));
        var output = new FutureTask<>(() -> report.read(process.getInputStream()));
        boolean piped = builder.redirectOutput() == ProcessBuilder.Redirect.PIPE;
        try {
            startReader(errors, "recording-diagnostics");
            if (piped) {
                startReader(output, "recording-measurements");
            }
            process.getOutputStream().close();
            if (!process.waitFor(remaining().toNanos(), TimeUnit.NANOSECONDS)) {
                throw new Stopped(DEADLINE);
            }
            // A demuxer can report corruption and exit zero. An unexplained failure, on
            // the other hand, is insufficient evidence to blame the uploaded recording.
            var diagnostics = errors.get(remaining().toNanos(), TimeUnit.NANOSECONDS);
            if (diagnostics == FfmpegDiagnostics.INVALID_INPUT) {
                // A successful catalog with diagnostics cannot establish that every track is unusable.
                if (probe == Probe.CATALOG && process.exitValue() == 0) throw new Stopped(UNAVAILABLE);
                throw new Stopped(INVALID_SOURCE);
            }
            if (diagnostics != FfmpegDiagnostics.NONE || process.exitValue() != 0) {
                throw new Stopped(UNAVAILABLE);
            }
            return piped ? output.get(remaining().toNanos(), TimeUnit.NANOSECONDS) : null;
        } catch (TimeoutException expired) {
            throw new Stopped(DEADLINE);
        } catch (ExecutionException unreadable) {
            throw new Stopped(UNAVAILABLE);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Stopped(CANCELLED);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().onExit().join();
            }
        }
    }

    private static void startReader(FutureTask<?> task, String name) {
        Thread reader = new Thread(task, name);
        reader.setDaemon(true);
        reader.start();
    }

    void checkBudget() throws Stopped {
        remaining();
    }

    private Duration remaining() throws Stopped {
        if (Thread.currentThread().isInterrupted()) {
            throw new Stopped(CANCELLED);
        }
        Duration left = Duration.between(clock.instant(), request.deadline());
        if (left.isNegative() || left.isZero()) {
            throw new Stopped(DEADLINE);
        }
        if (left.compareTo(limits.stageBudget()) > 0) {
            throw new Stopped(INVALID_EVIDENCE);
        }
        return left;
    }

    @Override
    public void close() {
        // Cleanup failure must not mask a provider receipt or manufacture a reason to retry.
        for (Path path : List.of(pcm(), directory.resolve("streams"), directory.resolve("selected.webm"),
                directory.resolve("input"), directory)) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException | SecurityException failure) {
                log.warn("Unable to remove a private recording conversion resource");
            }
        }
    }

    static final class Stopped extends Exception {
        final Status status;

        Stopped(Status status) {
            this.status = status;
        }
    }
}
