package uk.gegc.quizmaker.features.conversion.infra;

import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.infra.FfmpegAudioExtractor.Stopped;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static uk.gegc.quizmaker.features.conversion.application.RecordingConverter.Status.INVALID_SOURCE;

/** Inspect the staged MP4/M4A without retaining media, per-packet entries or a map of untrusted track IDs. */
final class IsoMediaIndex {
    private static final int MOOF = 0x6d6f6f66;
    private static final int TRAF = 0x74726166;
    private static final int TFHD = 0x74666864;
    private static final int TRUN = 0x7472756e;

    @FunctionalInterface
    interface Budget {
        void check() throws Stopped;
    }

    private final Path file;
    private final Budget budget;
    private final long movieScale;
    private final long firstFragment;

    // Walk box boundaries without buffering media, allowing multiple moof/mdat pairs.
    IsoMediaIndex(Path file, Format format, Budget budget) throws IOException, Stopped {
        this.file = file;
        this.budget = budget;
        long size = Files.size(file);
        long left = size;
        long firstOffset = -1;
        long scale = 0;
        boolean media = false;
        try (var input = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            Box first = readBox(input, left);
            if (first.type() != 0x66747970 || first.payload() < 8) { // ftyp
                throw new Stopped(INVALID_SOURCE);
            }
            String brand = new String(input.readNBytes(4), ISO_8859_1);
            boolean matches = format == Format.M4A ? brand.equals("M4A ")
                    : brand.matches("isom|iso[0-9]|mp4[12]|avc1|dash|M4V ");
            if (!matches) {
                throw new Stopped(INVALID_SOURCE);
            }
            input.skipNBytes(first.payload() - 4);
            left -= first.size();
            while (left > 0) {
                Box box = readBox(input, left);
                if (box.type() == 0x6d6f6f76) { // moov
                    scale = movieTimescale(input, box.payload());
                } else {
                    if (box.type() == MOOF && firstOffset < 0) {
                        firstOffset = size - left;
                    }
                    media |= box.type() == 0x6d646174; // mdat
                    input.skipNBytes(box.payload());
                }
                left -= box.size();
            }
        }
        if (!media || scale == 0) {
            throw new Stopped(INVALID_SOURCE);
        }
        movieScale = scale;
        firstFragment = firstOffset;
    }

    long movieScale() {
        return movieScale;
    }

    private long movieTimescale(DataInputStream input, long left) throws IOException, Stopped {
        while (left > 0) {
            Box child = readBox(input, left);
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

    // FFprobe supplies the selected stream's container ID only after the initial structural checks.
    // Revisit just the fragment headers, skipping media payloads regardless of their declared size.
    long fragmentSamples(String streamId) throws IOException, Stopped {
        if (firstFragment < 0) {
            return 0;
        }
        long trackId = Long.decode(streamId);
        if (trackId <= 0 || trackId > 0xffff_ffffL) {
            throw new Stopped(INVALID_SOURCE);
        }
        long total = 0;
        long left = Files.size(file) - firstFragment;
        try (var input = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            input.skipNBytes(firstFragment);
            while (left > 0) {
                Box box = readBox(input, left);
                if (box.type() == MOOF) {
                    total += movieFragment(input, box.payload(), trackId);
                } else {
                    input.skipNBytes(box.payload());
                }
                left -= box.size();
            }
        }
        return total;
    }

    private long movieFragment(DataInputStream input, long left, long trackId) throws IOException, Stopped {
        long samples = 0;
        while (left > 0) {
            Box box = readBox(input, left);
            if (box.type() == TRAF) {
                samples += trackFragment(input, box.payload(), trackId);
            } else {
                input.skipNBytes(box.payload());
            }
            left -= box.size();
        }
        return samples;
    }

    private long trackFragment(DataInputStream input, long left, long trackId) throws IOException, Stopped {
        long id = 0;
        long samples = 0;
        while (left > 0) {
            Box box = readBox(input, left);
            left -= box.size();
            if (box.type() != TFHD && box.type() != TRUN) {
                input.skipNBytes(box.payload());
                continue;
            }
            // Both full boxes start with version/flags and an unsigned track ID or sample count.
            if (box.payload() < 8) {
                throw new Stopped(INVALID_SOURCE);
            }
            int flags = input.readInt();
            int version = flags >>> 24;
            long value = Integer.toUnsignedLong(input.readInt());
            if (box.type() == TFHD) {
                // An optional 64-bit base offset and up to four 32-bit default fields.
                int extra = ((flags & 1) == 0 ? 0 : 8) + 4 * Integer.bitCount(flags & 0x3a);
                if (version != 0 || id != 0 || value == 0 || box.payload() < 8 + extra) {
                    throw new Stopped(INVALID_SOURCE);
                }
                id = value;
            } else {
                // Data offset and first-sample flags precede zero to four words per sample.
                long extra = 4L * Integer.bitCount(flags & 0x5) + 4L * value * Integer.bitCount(flags & 0xf00);
                if (version > 1 || id == 0 || box.payload() < 8 + extra) {
                    throw new Stopped(INVALID_SOURCE);
                }
                if (id == trackId) {
                    samples += value;
                }
            }
            input.skipNBytes(box.payload() - 8);
        }
        if (id == 0) {
            throw new Stopped(INVALID_SOURCE);
        }
        return samples;
    }

    private record Box(int type, long size, long payload) { }

    private Box readBox(DataInputStream input, long left) throws IOException, Stopped {
        budget.check();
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
