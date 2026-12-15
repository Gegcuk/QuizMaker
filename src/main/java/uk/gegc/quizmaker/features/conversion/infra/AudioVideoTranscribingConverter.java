package uk.gegc.quizmaker.features.conversion.infra;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.AudioChunk;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Failure;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Invocation;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Request;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Result;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.UnknownAcceptance;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps;
import uk.gegc.quizmaker.features.conversion.application.RecordingConverter;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector;
import uk.gegc.quizmaker.features.conversion.config.RecordingLimitsProperties;
import uk.gegc.quizmaker.features.conversion.config.RecordingMimeProperties;
import uk.gegc.quizmaker.features.conversion.infra.FfmpegAudioExtractor.Stopped;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

import static uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.CONTRACT_VERSION;
import static uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.DispatchState.UNKNOWN;
import static uk.gegc.quizmaker.features.conversion.infra.PreparedWaveSource.FRAME_BYTES;
import static uk.gegc.quizmaker.features.conversion.infra.PreparedWaveSource.HEADER_BYTES;
import static uk.gegc.quizmaker.features.conversion.infra.PreparedWaveSource.duration;

/** Internal recording strategy. DocumentConversionService only selects it for an explicit stage. */
@Component
public final class AudioVideoTranscribingConverter implements RecordingConverter {
    private final RecordingMimeProperties mime;
    private final RecordingLimitsProperties limits;
    private final Clock clock;
    private final Path workingRoot;
    private final PreparedWaveSource audio;
    private final MediaTranscriptionService service;

    public AudioVideoTranscribingConverter(RecordingMimeProperties mime, RecordingLimitsProperties limits,
                                           Clock clock, @Value("${java.io.tmpdir}") Path workingRoot,
                                           PreparedWaveSource audio,
                                           MediaTranscriptionService service) {
        this.mime = Objects.requireNonNull(mime);
        this.limits = Objects.requireNonNull(limits);
        this.clock = Objects.requireNonNull(clock);
        this.workingRoot = Objects.requireNonNull(workingRoot);
        this.audio = Objects.requireNonNull(audio);
        this.service = Objects.requireNonNull(service);
    }

    @Override
    public boolean supports(String filenameOrMime) {
        if (filenameOrMime == null) {
            return false;
        }
        String value = filenameOrMime.strip().toLowerCase(Locale.ROOT);
        if (mime.allowedTypes().contains(value)) {
            return true;
        }
        for (Format format : Format.values()) {
            if (value.endsWith("." + format.name().toLowerCase(Locale.ROOT))
                    && mime.allowedTypes().stream().anyMatch(type -> mime.allows(format, type))) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Conversion convert(Stage stage, InputStream input, StagePlan plan) {
        Objects.requireNonNull(stage);
        Objects.requireNonNull(input);
        Objects.requireNonNull(plan);
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Recording conversion requires a caller outside a transaction");
        }
        if (!mime.allows(stage.format(), stage.mime())) {
            return new Conversion(Status.INVALID_SOURCE, List.of());
        }
        if (!OpenAiTranscriptionConfiguration.CONFIGURATION.equals(stage.configuration())) {
            return new Conversion(Status.INVALID_EVIDENCE, List.of());
        }

        List<Part> parts = new ArrayList<>();
        var source = new RecordingInspector.Request(stage.format(), stage.mime(), stage.audioStream(), stage.deadline());
        try (var extraction = new FfmpegAudioExtractor(workingRoot, source, clock, limits)) {
            extraction.checkBudget();
            long frames = extraction.extract(input).pcmFrames();
            // Balance contiguous, non-overlapping ranges to avoid a tiny last request at the file boundary.
            int capacity = (OpenAiTranscriptionConfiguration.MAX_FILE_BYTES - HEADER_BYTES) / FRAME_BYTES;
            int count = Math.toIntExact((frames + capacity - 1) / capacity);
            long start = 0;
            for (int ordinal = 1; ordinal <= count; ordinal++) {
                extraction.checkBudget();
                long end = frames * ordinal / count;
                long length = end - start;
                Segment segment = new Segment(stage, ordinal, duration(start), duration(length),
                        HEADER_BYTES + length * FRAME_BYTES);
                Part part = resolve(segment, plan, extraction, start, parts);
                parts.add(part);
                if (part.result().outcome() == UnknownAcceptance.INSTANCE) {
                    return new Conversion(Status.UNKNOWN_ACCEPTANCE, parts);
                }
                if (part.result().outcome() instanceof Failure failure) {
                    return new Conversion(switch (failure) {
                        case DEADLINE_BEFORE_DISPATCH -> Status.DEADLINE;
                        case CANCELLED_BEFORE_DISPATCH -> Status.CANCELLED;
                        default -> Status.FAILED;
                    }, parts);
                }
                start = end;
            }
            extraction.checkBudget();
            return new Conversion(Status.COMPLETE, parts);
        } catch (RecordingCaps.Rejected rejected) {
            return new Conversion(Status.INVALID_SOURCE, parts);
        } catch (Stopped stopped) {
            return new Conversion(stopped.status, parts);
        } catch (IOException | RuntimeException unavailable) {
            return new Conversion(Status.UNAVAILABLE, parts);
        }
    }

    private Part resolve(Segment segment, StagePlan plan, FfmpegAudioExtractor extraction, long start,
                         List<Part> previous) throws Stopped {
        Decision decision = plan.resolve(segment);
        if (decision == Stop.DEADLINE) throw new Stopped(Status.DEADLINE);
        if (decision instanceof Part saved) {
            if (!segment.equals(saved.segment()) || used(previous, saved.request().invocation().dispatchId())) {
                throw new Stopped(Status.INVALID_EVIDENCE);
            }
            return saved;
        }
        if (!(decision instanceof Dispatch next) || used(previous, next.id())) {
            throw new Stopped(Status.INVALID_EVIDENCE);
        }
        extraction.checkBudget();
        Stage stage = segment.stage();
        var invocation = new Invocation(CONTRACT_VERSION, stage.stageId(), next.id());
        var chunk = new AudioChunk(stage.recordingId(), segment.ordinal(), UUID.randomUUID(),
                segment.encodedBytes(), segment.duration());
        var request = new Request(invocation, chunk, stage.configuration(), stage.deadline());
        Result result;
        try {
            result = audio.transcribe(service, request, extraction.pcm(), start);
        } catch (RuntimeException missingReceipt) {
            result = null;
        }
        // Once the adapter was entered, a missing or unrelated receipt cannot prove a safe rejection.
        if (result == null || !invocation.equals(result.invocation())) {
            result = new Result(invocation, UNKNOWN, UnknownAcceptance.INSTANCE);
        }
        return new Part(segment, request, result);
    }

    private static boolean used(List<Part> previous, UUID id) {
        return previous.stream().anyMatch(part -> id.equals(part.request().invocation().dispatchId()));
    }
}
