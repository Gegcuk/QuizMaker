package uk.gegc.quizmaker.features.conversion.infra;

import lombok.extern.slf4j.Slf4j;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.application.RecordingConverter.Status;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector.Request;
import uk.gegc.quizmaker.features.conversion.config.RecordingLimitsProperties;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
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

    FfmpegAudioExtractor(Path root, Request request, Clock clock, RecordingLimitsProperties limits) throws IOException {
        this.request = request;
        this.clock = clock;
        this.limits = limits;
        directory = Files.createTempDirectory(root, "recording-",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    }

    Path pcm() {
        return directory.resolve("audio.pcm");
    }

    long extract(InputStream source) throws IOException, Stopped {
        Path input = directory.resolve("input");
        try (var output = Files.newOutputStream(input)) {
            byte[] buffer = new byte[32 * 1024];
            long bytes = 0;
            int read;
            while ((read = source.read(buffer)) != -1) {
                remaining();
                bytes += read;
                if (bytes > limits.maxBytes()) {
                    throw new Stopped(INVALID_SOURCE);
                }
                output.write(buffer, 0, read);
            }
            if (bytes == 0) {
                throw new Stopped(INVALID_SOURCE);
            }
        }

        StreamInfo info = inspect(input);
        long maxFrames = limits.maxDuration().toSeconds() * SAMPLE_RATE;
        long maxBytes = (maxFrames + info.paddingFrames()) * FRAME_BYTES;
        // Leave room for an excess frame. A truncated output must never be mistaken for an exact-limit input.
        run(new ProcessBuilder("ffmpeg", "-nostdin", "-v", "error", "-xerror", "-err_detect", "explode",
                "-protocol_whitelist", "file", "-format_whitelist", FORMATS, "-i", "input",
                "-map", "0:a:" + request.audioStream(), "-vn", "-sn", "-dn", "-map_metadata", "-1",
                "-ac", "1", "-ar", Integer.toString(SAMPLE_RATE), "-c:a", "pcm_s16le",
                "-f", "s16le", "-fs", Long.toString(maxBytes + FRAME_BYTES), "audio.pcm")
                .redirectOutput(ProcessBuilder.Redirect.DISCARD));
        long bytes = Files.size(pcm());
        if (bytes == 0 || bytes > maxBytes || bytes % FRAME_BYTES != 0) {
            throw new Stopped(INVALID_SOURCE);
        }
        long frames = bytes / FRAME_BYTES;
        if (info.presentationFrames() > 0) {
            // Edit durations are quantized on the movie clock, independently of the audio clock.
            long expected = info.presentationFrames();
            if (expected > maxFrames || expected - frames > info.toleranceFrames()
                    || frames - expected > info.paddingFrames() + info.toleranceFrames()) {
                throw new Stopped(INVALID_SOURCE);
            }
            // Only AAC can have a padded final access unit beyond the presentation edit.
            if (info.paddingFrames() > 0) {
                frames = Math.min(frames, expected);
            }
        }
        if (frames > maxFrames) {
            throw new Stopped(INVALID_SOURCE);
        }
        return frames;
    }

    private record StreamInfo(long presentationFrames, long paddingFrames, long toleranceFrames) { }

    private StreamInfo inspect(Path input) throws IOException, Stopped {
        boolean isoMedia = request.format() == Format.MP4 || request.format() == Format.M4A;
        long movieScale = isoMedia ? validateMediaBoxes(input) : 0;
        Path report = directory.resolve("streams");
        // Select structural fields only. Never pass source names, provider settings or user metadata to the command.
        run(new ProcessBuilder("ffprobe", "-v", "error", "-protocol_whitelist", "file",
                "-format_whitelist", FORMATS, "-show_entries",
                "stream=codec_type,codec_name,duration,sample_rate,nb_frames,channels,bits_per_sample"
                        + ":stream_disposition=attached_pic:format=format_name",
                "-of", "compact", "input").redirectOutput(report.toFile()));
        List<String> fields = Files.readAllLines(report);
        String selected = fields.stream().filter(line -> line.startsWith("stream|") && line.contains("|codec_type=audio"))
                .skip(request.audioStream()).findFirst().orElseThrow(() -> new Stopped(INVALID_SOURCE));
        boolean video = fields.stream().anyMatch(line -> line.startsWith("stream|") && line.contains("|codec_type=video")
                && !line.contains("|disposition:attached_pic=1"));
        if (video && request.mime().strip().regionMatches(true, 0, "audio/", 0, 6)) {
            throw new Stopped(INVALID_SOURCE);
        }
        // FFmpeg shares demuxers across related containers. Verify the source family as well.
        boolean supported = switch (request.format()) {
            case WAV -> fields.contains("format|format_name=wav");
            case MP3 -> fields.contains("format|format_name=mp3") && selected.contains("|codec_name=mp3|");
            case M4A, MP4 -> fields.contains("format|format_name=" + MOV);
            case WEBM -> {
                try (InputStream stream = Files.newInputStream(input)) {
                    yield fields.contains("format|format_name=" + WEBM) && webm(stream.readNBytes(4096), Files.size(input));
                }
            }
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
        if (isoMedia) {
            checkIndexedAudio(selected);
        }
        boolean alac = selected.contains("|codec_name=alac|");
        if (isoMedia && (alac || selected.contains("|codec_name=aac|")) && !selected.contains("|duration=N/A")) {
            try {
                long frames = new BigDecimal(field(selected, "duration")).multiply(BigDecimal.valueOf(SAMPLE_RATE))
                        .setScale(0, RoundingMode.HALF_UP).longValueExact();
                int rate = Integer.parseInt(field(selected, "sample_rate"));
                if (frames <= 0 || rate <= 0) {
                    throw new Stopped(INVALID_SOURCE);
                }
                // One movie tick plus one output frame for resampling. Neither extends the duration cap.
                long tolerance = 1 + (SAMPLE_RATE + movieScale - 1) / movieScale;
                // HE-AAC can emit up to 2048 output samples per access unit.
                return new StreamInfo(frames, alac ? 0 : (2048L * SAMPLE_RATE + rate - 1) / rate, tolerance);
            } catch (ArithmeticException | NumberFormatException invalid) {
                throw new Stopped(INVALID_SOURCE);
            }
        }
        return new StreamInfo(0, 0, 0);
    }

    private void checkIndexedAudio(String selected) throws IOException, Stopped {
        String declared = field(selected, "nb_frames");
        if ("N/A".equals(declared)) {
            // Fragmented files can have no initial sample table. Box and decode checks still apply.
            return;
        }
        try {
            long indexed = Long.parseLong(declared);
            if (indexed <= 0) {
                throw new Stopped(INVALID_SOURCE);
            }
            // The index describes physical samples, including those hidden by edits. Only the real
            // decoder should apply the presentation edits. Stream sizes instead of retaining packets.
            PacketTotals actual = run(new ProcessBuilder("ffprobe", "-v", "error", "-protocol_whitelist", "file",
                    "-format_whitelist", MOV, "-ignore_editlist", "1", "-select_streams", "a:" + request.audioStream(),
                    "-show_entries", "packet=size:packet_side_data=", "-of", "default=nw=1:nk=1", "input"));
            // A hybrid file may have more packets in later fragments than its initial index describes.
            if (actual.count() >= indexed) {
                return;
            }
            // FFprobe coalesces uncompressed PCM samples into larger packets. Compare sample
            // frames using their exact byte width, before any resampling or edit-list processing.
            if (field(selected, "codec_name").startsWith("pcm_")) {
                int channels = Integer.parseInt(field(selected, "channels"));
                int bits = Integer.parseInt(field(selected, "bits_per_sample"));
                if (channels > 0 && bits > 0 && bits % 8 == 0) {
                    long width = (long) channels * (bits / 8);
                    if (actual.bytes() % width == 0 && actual.bytes() / width >= indexed) {
                        return;
                    }
                }
            }
            throw new Stopped(INVALID_SOURCE);
        } catch (NumberFormatException malformed) {
            throw new Stopped(INVALID_SOURCE);
        }
    }

    private record PacketTotals(long count, long bytes) {
        static PacketTotals read(InputStream input) throws IOException {
            long count = 0;
            long bytes = 0;
            // The only selected field is an integer packet size. No payload, side data or tags.
            try (var reader = new BufferedReader(new InputStreamReader(input, ISO_8859_1))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    int size = Integer.parseInt(line);
                    if (size > 0) {
                        count++;
                        bytes = Math.addExact(bytes, size);
                    }
                }
            }
            return new PacketTotals(count, bytes);
        }
    }

    private record Box(int type, long size, long payload) {
        static Box read(DataInputStream input, long left) throws IOException, Stopped {
            if (left < 8) {
                throw new Stopped(INVALID_SOURCE);
            }
            long size = Integer.toUnsignedLong(input.readInt());
            int type = input.readInt();
            int header = 8;
            if (size == 1) {
                if (left < 16) {
                    throw new Stopped(INVALID_SOURCE);
                }
                size = input.readLong();
                header = 16;
            } else if (size == 0) {
                size = left;
            }
            // A uuid contains an additional 16-byte user type. Negative largesize exceeds any staged file.
            int minimum = type == 0x75756964 ? header + 16 : header;
            if (size < minimum || size > left) {
                throw new Stopped(INVALID_SOURCE);
            }
            return new Box(type, size, size - header);
        }
    }

    // Walk box boundaries without buffering media, allowing multiple moof/mdat pairs.
    private long validateMediaBoxes(Path file) throws IOException, Stopped {
        long left = Files.size(file);
        long scale = 0;
        boolean media = false;
        try (var input = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            Box first = Box.read(input, left);
            if (first.type() != 0x66747970 || first.payload() < 8) { // ftyp
                throw new Stopped(INVALID_SOURCE);
            }
            String brand = new String(input.readNBytes(4), ISO_8859_1);
            boolean matches = request.format() == Format.M4A ? brand.equals("M4A ")
                    : brand.matches("isom|iso[0-9]|mp4[12]|avc1|dash|M4V ");
            if (!matches) {
                throw new Stopped(INVALID_SOURCE);
            }
            input.skipNBytes(first.payload() - 4);
            left -= first.size();
            while (left > 0) {
                remaining();
                Box box = Box.read(input, left);
                if (box.type() == 0x6d6f6f76) { // moov
                    scale = movieTimescale(input, box.payload());
                } else {
                    media |= box.type() == 0x6d646174; // mdat
                    input.skipNBytes(box.payload());
                }
                left -= box.size();
            }
        }
        if (!media || scale == 0) {
            throw new Stopped(INVALID_SOURCE);
        }
        return scale;
    }

    private long movieTimescale(DataInputStream input, long left) throws IOException, Stopped {
        while (left > 0) {
            remaining();
            Box child = Box.read(input, left);
            if (child.type() == 0x6d766864) { // mvhd
                if (child.payload() < 16) {
                    throw new Stopped(INVALID_SOURCE);
                }
                int version = input.readUnsignedByte();
                int timestamps = version == 1 ? 16 : 8;
                if (version > 1 || child.payload() < 8 + timestamps) {
                    throw new Stopped(INVALID_SOURCE);
                }
                input.skipNBytes(3 + timestamps); // flags, creation time and modification time
                long scale = Integer.toUnsignedLong(input.readInt());
                input.skipNBytes(left - (child.size() - child.payload()) - 8 - timestamps);
                return scale;
            }
            input.skipNBytes(child.payload());
            left -= child.size();
        }
        throw new Stopped(INVALID_SOURCE);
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

    private PacketTotals run(ProcessBuilder builder) throws IOException, Stopped {
        remaining();
        // WebM already contains packet boundaries. Re-parsing padded Opus packets causes false
        // decoder diagnostics on FFmpeg 8. Keep timestamp filling and all demuxer/decoder checks.
        if (request.format() == Format.WEBM) {
            builder.command().addAll(1, List.of("-fflags", "+noparse"));
        }
        builder.directory(directory.toFile());
        builder.environment().clear();
        Process process = builder.start();
        var errors = new FutureTask<>(() -> FfmpegDiagnostics.read(process.getErrorStream()));
        var packets = new FutureTask<>(() -> PacketTotals.read(process.getInputStream()));
        boolean countPackets = builder.redirectOutput() == ProcessBuilder.Redirect.PIPE;
        try {
            startReader(errors, "recording-diagnostics");
            if (countPackets) {
                startReader(packets, "recording-packet-sizes");
            }
            process.getOutputStream().close();
            if (!process.waitFor(remaining().toNanos(), TimeUnit.NANOSECONDS)) {
                throw new Stopped(DEADLINE);
            }
            // A demuxer can report corruption and exit zero. An unexplained failure, on
            // the other hand, is insufficient evidence to blame the uploaded recording.
            var diagnostics = errors.get(remaining().toNanos(), TimeUnit.NANOSECONDS);
            if (diagnostics == FfmpegDiagnostics.INVALID_INPUT) {
                throw new Stopped(INVALID_SOURCE);
            }
            if (diagnostics != FfmpegDiagnostics.NONE || process.exitValue() != 0) {
                throw new Stopped(UNAVAILABLE);
            }
            return countPackets ? packets.get(remaining().toNanos(), TimeUnit.NANOSECONDS) : new PacketTotals(0, 0);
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
        for (Path path : List.of(pcm(), directory.resolve("streams"), directory.resolve("input"), directory)) {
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
