package uk.gegc.quizmaker.features.conversion.infra;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.StreamCorruptedException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Check indexed Layer III streams without comparing rounded, gapless or estimated playback durations. */
final class Mp3FrameIndex {
    private static final int[] MPEG1_KBPS = {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320};
    private static final int[] MPEG2_KBPS = {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160};
    private static final int[] MPEG1_HZ = {44_100, 48_000, 32_000};

    private Mp3FrameIndex() { }

    static boolean matchesStream(Path path) throws IOException {
        try (var input = new DataInputStream(new BufferedInputStream(Files.newInputStream(path), 32 * 1024))) {
            long available = Files.size(path) - skipTags(input);
            input.mark(64);
            int header = input.readInt();
            int firstLength = frameLength(header);
            if (firstLength == 0) {
                // No recognized index at the stream start. Ordinary demuxer and decoder checks still apply.
                return true;
            }
            boolean mono = (header >> 6 & 3) == 3;
            boolean mpeg1 = (header >> 19 & 3) == 3;
            int sideInfo = mpeg1 ? (mono ? 17 : 32) : (mono ? 9 : 17);
            if (firstLength < 4 + sideInfo + 8) {
                return true;
            }
            input.skipNBytes(sideInfo);
            int marker = input.readInt();
            if (marker != 0x58696e67 && marker != 0x496e666f) { // Xing or Info
                return true;
            }
            int flags = input.readInt();
            if (12 + sideInfo + Integer.BYTES * Integer.bitCount(flags & 3) > firstLength) {
                return false;
            }
            long frames = (flags & 1) != 0 ? Integer.toUnsignedLong(input.readInt()) : 0;
            long bytes = (flags & 2) != 0 ? Integer.toUnsignedLong(input.readInt()) : 0;
            long limit = bytes > 0 ? bytes : available;
            if (limit > available || firstLength > limit) {
                return false;
            }

            // The index frame contributes to the byte count, but not to the audio frame count.
            // A byte count alone cannot prove the declared number of whole audio frames survived.
            input.reset();
            input.skipNBytes(firstLength);
            long consumed = firstLength;
            long count = 0;
            while (frames > 0 ? count < frames : consumed < bytes) {
                int length = frameLength(input.readInt());
                if (length == 0 || length > limit - consumed) {
                    return false;
                }
                input.skipNBytes(length - Integer.BYTES);
                consumed += length;
                count++;
            }
            return bytes == 0 || consumed == bytes;
        } catch (EOFException | StreamCorruptedException invalid) {
            return false;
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
