package uk.gegc.quizmaker.features.conversion.infra;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.StreamCorruptedException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Check Layer III frame boundaries without comparing rounded or estimated playback durations. */
final class Mp3FrameIndex {
    private static final long APE_SIGNATURE = 0x4150455441474558L; // APETAGEX
    private static final int[] MPEG1_KBPS = {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320};
    private static final int[] MPEG2_KBPS = {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160};
    private static final int[] MPEG1_HZ = {44_100, 48_000, 32_000};

    private Mp3FrameIndex() { }

    /** Return the exclusive end of the audio in the staged file, or -1 for an incomplete stream. */
    static long validatedAudioEnd(Path path) throws IOException {
        try (var input = new DataInputStream(new BufferedInputStream(Files.newInputStream(path), 32 * 1024))) {
            long end = audioEnd(path);
            long available = end - skipTags(input);
            input.mark(64);
            int header = input.readInt();
            int firstLength = frameLength(header);
            if (firstLength == 0 || firstLength > available) {
                return -1;
            }
            Counts index = readIndex(input, header, firstLength);
            if (index.bytes() > 0 && index.bytes() != available) {
                return -1;
            }

            // With or without an index, each frame declares its own length, including padding.
            // A Xing/Info frame contributes to its byte count but is excluded from its frame count.
            input.reset();
            input.skipNBytes(firstLength);
            long remaining = available - firstLength;
            long count = 0;
            while (remaining > 0) {
                int length = frameLength(input.readInt());
                if (length == 0 || length > remaining) {
                    return -1;
                }
                input.skipNBytes(length - Integer.BYTES);
                remaining -= length;
                count++;
            }
            return index.frames() == 0 || count == index.frames() ? end : -1;
        } catch (EOFException | StreamCorruptedException invalid) {
            return -1;
        }
    }

    private record Counts(long frames, long bytes) { }

    private static Counts readIndex(DataInputStream input, int header, int firstLength) throws IOException {
        boolean mono = (header >> 6 & 3) == 3;
        boolean mpeg1 = (header >> 19 & 3) == 3;
        int sideInfo = mpeg1 ? (mono ? 17 : 32) : (mono ? 9 : 17);
        if (firstLength < 12 + sideInfo) {
            return new Counts(0, 0);
        }
        input.skipNBytes(sideInfo);
        int marker = input.readInt();
        if (marker != 0x58696e67 && marker != 0x496e666f) { // Xing or Info
            return new Counts(0, 0);
        }
        int flags = input.readInt();
        if (12 + sideInfo + Integer.BYTES * Integer.bitCount(flags & 3) > firstLength) {
            throw new StreamCorruptedException("Invalid MP3 index size");
        }
        long frames = (flags & 1) != 0 ? Integer.toUnsignedLong(input.readInt()) : 0;
        long bytes = (flags & 2) != 0 ? Integer.toUnsignedLong(input.readInt()) : 0;
        return new Counts(frames, bytes);
    }

    // Read fixed-size signatures at the end. Tag bytes cannot complete a truncated frame.
    private static long audioEnd(Path path) throws IOException {
        try (var file = new RandomAccessFile(path.toFile(), "r")) {
            long end = file.length();
            if (end >= 128) {
                file.seek(end - 128);
                if (file.readUnsignedByte() == 'T' && file.readUnsignedByte() == 'A' && file.readUnsignedByte() == 'G') {
                    end -= 128; // ID3v1 may follow APEv2.
                }
            }
            if (end < 32) {
                return end;
            }
            file.seek(end - 32);
            if (file.readLong() != APE_SIGNATURE) {
                return end;
            }
            int version = Integer.reverseBytes(file.readInt());
            long size = Integer.toUnsignedLong(Integer.reverseBytes(file.readInt()));
            file.readInt(); // item count
            int flags = Integer.reverseBytes(file.readInt());
            // The little-endian tag size includes the footer and excludes the optional header.
            boolean header = (flags & 0x80000000) != 0;
            long start = end - size - (header ? 32 : 0);
            if (version != 2000 || size < 32 || start < 0 || (flags & 0x60000000) != 0) {
                throw new StreamCorruptedException("Invalid APEv2 footer");
            }
            file.seek(start);
            if (header && file.readLong() != APE_SIGNATURE) {
                throw new StreamCorruptedException("Missing APEv2 header");
            }
            if (!header && frameLength(file.readInt()) > 0) {
                throw new StreamCorruptedException("APEv2 size overlaps an audio frame");
            }
            return start;
        }
    }

    private static long skipTags(DataInputStream input) throws IOException {
        long total = 0;
        while (true) {
            input.mark(10);
            if (input.readUnsignedByte() != 'I' || input.readUnsignedByte() != 'D' || input.readUnsignedByte() != '3') {
                input.reset();
                return total;
            }
            int version = input.readUnsignedByte();
            input.readUnsignedByte(); // revision
            int flags = input.readUnsignedByte();
            int size = 0;
            for (int i = 0; i < 4; i++) {
                int part = input.readUnsignedByte();
                if (part > 127) {
                    throw new StreamCorruptedException("Invalid ID3 size");
                }
                size = (size << 7) | part;
            }
            int footer = version == 4 && (flags & 0x10) != 0 ? 10 : 0;
            input.skipNBytes(size + footer);
            total += 10L + size + footer;
        }
    }

    private static int frameLength(int header) {
        int version = (header >>> 19) & 3;
        int layer = (header >>> 17) & 3;
        int bitrate = (header >>> 12) & 15;
        int rate = (header >>> 10) & 3;
        int padding = (header >>> 9) & 1;
        if (header >>> 21 != 0x7ff || layer != 1 || version == 1 || bitrate == 0 || bitrate == 15 || rate == 3) {
            return 0;
        }
        if (version == 3) {
            return 144_000 * MPEG1_KBPS[bitrate] / MPEG1_HZ[rate] + padding;
        }
        int frequency = MPEG1_HZ[rate] / (version == 2 ? 2 : 4);
        return 72_000 * MPEG2_KBPS[bitrate] / frequency + padding;
    }
}
