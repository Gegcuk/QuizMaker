package uk.gegc.quizmaker.features.conversion.infra;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.conversion.application.AudioTrackDiscovery;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector;
import uk.gegc.quizmaker.features.conversion.config.RecordingLimitsProperties;
import uk.gegc.quizmaker.features.conversion.infra.FfmpegAudioExtractor.Stopped;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;

/** Check the selected audio through the same local decoder as conversion, without a transcription stage. */
@Component
public final class FfmpegRecordingInspector implements RecordingInspector, AudioTrackDiscovery {
    private final RecordingLimitsProperties limits;
    private final Clock clock;
    private final Path workingRoot;

    public FfmpegRecordingInspector(RecordingLimitsProperties limits, Clock clock,
                                    @Value("${java.io.tmpdir}") Path workingRoot) {
        this.limits = limits;
        this.clock = clock;
        this.workingRoot = workingRoot;
    }

    @Override
    public AudioTrackDiscovery.Result discover(Format format, String mime, Instant deadline, InputStream input) {
        var request = new Request(format, mime, 0, deadline);
        try (var extraction = new FfmpegAudioExtractor(workingRoot, request, clock, limits)) {
            return extraction.discover(input);
        } catch (RecordingCaps.Rejected rejected) {
            return AudioTrackDiscovery.Result.failed(rejected.failure());
        } catch (Stopped stopped) {
            return AudioTrackDiscovery.Result.failed(failure(stopped));
        } catch (IOException | RuntimeException unavailable) {
            return AudioTrackDiscovery.Result.failed(Failure.UNAVAILABLE);
        }
    }

    @Override
    public RecordingInspector.Result inspect(Request request, InputStream input) {
        try (var extraction = new FfmpegAudioExtractor(workingRoot, request, clock, limits)) {
            extraction.checkBudget();
            // A successful probe alone can miss a truncated audio stream.
            var measured = extraction.extract(input);
            extraction.checkBudget();
            return new Verified(request.format(), request.mime(), request.audioStream(),
                    measured.measuredBytes(), measured.duration());
        } catch (RecordingCaps.Rejected rejected) {
            return rejected.failure();
        } catch (Stopped stopped) {
            return failure(stopped);
        } catch (IOException | RuntimeException unavailable) {
            return Failure.UNAVAILABLE;
        }
    }

    private static Failure failure(Stopped stopped) {
        return switch (stopped.status) {
            case INVALID_SOURCE -> Failure.INVALID_SOURCE;
            case INVALID_EVIDENCE -> Failure.INVALID_CONTEXT;
            case DEADLINE -> Failure.DEADLINE;
            case CANCELLED -> Failure.CANCELLED;
            default -> Failure.UNAVAILABLE;
        };
    }
}
