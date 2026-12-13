package uk.gegc.quizmaker.features.conversion.infra;

import org.apache.commons.io.input.BoundedInputStream;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Request;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Result;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.SequenceInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** Local handoff for the duration of a synchronous adapter call. Never a checkpoint or dispatch permit. */
@Component
public final class PreparedWaveSource implements PreparedAudioSource {
    static final int SAMPLE_RATE = 16_000;
    static final int FRAME_BYTES = 2;
    static final int HEADER_BYTES = 44;
    private static final int NANOS_PER_FRAME = 1_000_000_000 / SAMPLE_RATE;

    private final ConcurrentMap<Request, Slice> active = new ConcurrentHashMap<>();

    private record Slice(Path pcm, long startByte) { }

    static Duration duration(long frames) {
        return Duration.ofNanos(Math.multiplyExact(frames, NANOS_PER_FRAME));
    }

    Result transcribe(MediaTranscriptionService service, Request request, Path pcm, long startFrame) {
        Slice slice = new Slice(pcm, Math.multiplyExact(startFrame, FRAME_BYTES));
        if (active.putIfAbsent(request, slice) != null) {
            throw new IllegalStateException("Audio revision already in use");
        }
        try {
            return service.transcribe(request);
        } finally {
            active.remove(request, slice);
        }
    }

    @Override
    public Optional<PreparedAudio> open(Request request) throws IOException {
        Slice slice = active.get(request);
        if (slice == null) {
            return Optional.empty();
        }

        int bytes = Math.toIntExact(request.chunk().encodedBytes() - HEADER_BYTES);
        var channel = FileChannel.open(slice.pcm());
        try {
            channel.position(slice.startByte());
            var samples = BoundedInputStream.builder().setInputStream(Channels.newInputStream(channel))
                    .setMaxCount(bytes).setPropagateClose(true).get();
            var wave = new SequenceInputStream(new ByteArrayInputStream(header(bytes)), samples);
            return Optional.of(new PreparedAudio(request.chunk(), Format.WAV, wave));
        } catch (IOException | RuntimeException failure) {
            channel.close();
            throw failure;
        }
    }

    // RIFF/WAVE, mono signed 16-bit PCM. The file bound includes this header.
    private static byte[] header(int bytes) {
        return ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0x46464952).putInt(bytes + 36).putInt(0x45564157) // RIFF, size, WAVE
                .putInt(0x20746d66).putInt(16).putShort((short) 1).putShort((short) 1) // fmt, PCM, mono
                .putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * FRAME_BYTES)
                .putShort((short) FRAME_BYTES).putShort((short) 16)
                .putInt(0x61746164).putInt(bytes).array(); // data
    }
}
