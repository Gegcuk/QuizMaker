package uk.gegc.quizmaker.features.conversion.infra;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector;
import uk.gegc.quizmaker.features.conversion.config.RecordingLimitsProperties;
import uk.gegc.quizmaker.features.conversion.infra.FfmpegAudioExtractor.Stopped;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Clock;

/** Check the selected audio through the same local decoder as conversion, without a transcription stage. */
@Component
public final class FfmpegRecordingInspector implements RecordingInspector {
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
    public Result inspect(Request request, InputStream input) {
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
            return switch (stopped.status) {
                case INVALID_SOURCE -> Failure.INVALID_SOURCE;
                case INVALID_EVIDENCE -> Failure.INVALID_CONTEXT;
                case DEADLINE -> Failure.DEADLINE;
                case CANCELLED -> Failure.CANCELLED;
                default -> Failure.UNAVAILABLE;
            };
        } catch (IOException | RuntimeException unavailable) {
            return Failure.UNAVAILABLE;
        }
    }
}
