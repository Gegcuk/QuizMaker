package uk.gegc.quizmaker.features.conversion;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gegc.quizmaker.features.conversion.application.DocumentConversionService;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.*;
import uk.gegc.quizmaker.features.conversion.application.MimeTypeDetector;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.application.RecordingConverter;
import uk.gegc.quizmaker.features.conversion.application.RecordingConverter.*;
import uk.gegc.quizmaker.features.conversion.application.TranscriptionDispatchAuthority;
import uk.gegc.quizmaker.features.conversion.domain.DocumentConverter;
import uk.gegc.quizmaker.features.conversion.domain.UnsupportedFormatException;
import uk.gegc.quizmaker.features.conversion.infra.AudioVideoTranscribingConverter;
import uk.gegc.quizmaker.features.conversion.infra.PreparedWaveSource;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.CONTRACT_VERSION;
import static uk.gegc.quizmaker.features.conversion.infra.OpenAiTranscriptionConfiguration.CONFIGURATION;

class RecordingConversionRoutingTest {
    private static final Instant DEADLINE = Instant.parse("2026-12-13T12:10:00Z");
    private static final StagePlan NO_DISPATCH = segment -> {
        throw new AssertionError("Unexpected request for a dispatch");
    };
    @TempDir Path root;

    @ComponentScan("uk.gegc.quizmaker.features.conversion")
    static class ConversionComponents { }

    private ApplicationContextRunner components() {
        return new ApplicationContextRunner()
                .withUserConfiguration(ConversionComponents.class)
                .withPropertyValues("java.io.tmpdir=" + root)
                .withBean(Clock.class, () -> Clock.fixed(DEADLINE.minusSeconds(60), ZoneOffset.UTC))
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .withBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new);
    }

    @Test
    void registersTheRecordingConverterWithoutMakingTheByteOnlyRouteEligible() {
        components().run(context -> {
            assertThat(context).hasSingleBean(RecordingConverter.class);
            assertThat(context.getBean(RecordingConverter.class)).isInstanceOf(AudioVideoTranscribingConverter.class);
            var service = context.getBean(DocumentConversionService.class);
            assertThat(service.isSupported("lecture.mp4")).isFalse();
            assertThat(service.isSupported("video/mp4")).isFalse();
            assertThatThrownBy(() -> service.convert("lecture.mp4", new byte[0]))
                    .isInstanceOf(UnsupportedFormatException.class);
            assertThat(service.isSupported("notes.txt")).isTrue();
            assertThat(service.convert("notes.txt", "text".getBytes(UTF_8)).text()).isEqualTo("text");
            assertThat(root).isEmptyDirectory();
        });
    }

    @ParameterizedTest
    @CsvSource({"MP3,audio/mpeg", "M4A,audio/mp4", "WAV,audio/wav", "MP4,video/mp4",
            "WEBM,video/webm", "MP4,audio/mp4", "WEBM,audio/webm"})
    void routesTheOriginalStreamRevisionTrackAndBudgetOnce(Format format, String mime) {
        var stage = stage(format, mime, mime.startsWith("video/") ? 1 : 0);
        var input = unreadable();
        var document = mock(DocumentConverter.class);
        var unsupported = mock(RecordingConverter.class);
        var selected = mock(RecordingConverter.class);
        var other = mock(RecordingConverter.class);
        var service = new DocumentConversionService(List.of(document, unsupported, selected, other),
                new MimeTypeDetector());
        var saved = part(stage, 1, new ProviderTranscript("Synthetic lecture"));
        StagePlan plan = segment -> saved;
        when(selected.supports(mime)).thenReturn(true);
        when(selected.convert(stage, input, plan)).thenReturn(new Conversion(Status.COMPLETE, List.of(saved)));

        Conversion result = service.convertRecording(stage, input, plan);

        assertThat(result.text()).isEqualTo("Synthetic lecture");
        assertThat(result.parts()).containsExactly(saved);
        verify(unsupported).supports(mime);
        verify(selected).supports(mime);
        verify(selected).convert(stage, input, plan);
        verifyNoMoreInteractions(unsupported, selected);
        verifyNoInteractions(document, other);
    }

    @ParameterizedTest
    @EnumSource(value = Status.class, names = {"COMPLETE", "FAILED", "UNKNOWN_ACCEPTANCE"})
    void repeatedReadsPreserveOrderedEvidenceWithoutAnotherConversion(Status status) {
        var stage = stage(Format.MP4, "video/mp4", 0);
        var provenance = new ProviderProvenance("reported-model", "synthetic-provider-id");
        var first = part(stage, 1, new ProviderTranscript("First part", provenance));
        var last = part(stage, 2, switch (status) {
            case COMPLETE -> new ProviderTranscript("Second part");
            case FAILED -> Failure.TEMPORARY_FAILURE;
            case UNKNOWN_ACCEPTANCE -> UnknownAcceptance.INSTANCE;
            default -> throw new AssertionError(status);
        });
        var input = unreadable();
        StagePlan plan = segment -> segment.ordinal() == 1 ? first : last;
        var selected = mock(RecordingConverter.class);
        var fallback = mock(RecordingConverter.class);
        when(selected.supports(stage.mime())).thenReturn(true);
        when(selected.convert(stage, input, plan)).thenReturn(new Conversion(status, List.of(first, last)));
        var service = new DocumentConversionService(List.of(selected, fallback), new MimeTypeDetector());

        Conversion result = service.convertRecording(stage, input, plan);

        for (int read = 0; read < 2; read++) {
            assertThat(result.status()).isEqualTo(status);
            assertThat(result.parts()).containsExactly(first, last);
            if (status == Status.COMPLETE) {
                assertThat(result.text()).isEqualTo("First part\nSecond part");
            } else {
                assertThatThrownBy(result::text).isInstanceOf(IllegalStateException.class);
            }
            assertThat(result + " " + result.parts()).doesNotContain("First part", "Second part",
                    provenance.providerRequestId(), stage.sourceRevisionId().toString(),
                    last.request().invocation().dispatchId().toString());
        }
        verify(selected).supports(stage.mime());
        verify(selected).convert(stage, input, plan);
        verifyNoMoreInteractions(selected);
        verifyNoInteractions(fallback);
    }

    @Test
    void refusesMissingContextOrUnavailableConversionWithoutReadingTheSource() {
        var stage = stage(Format.WAV, "audio/wav", 0);
        var service = new DocumentConversionService(List.of(), new MimeTypeDetector());
        var input = unreadable();
        assertThatThrownBy(() -> service.convertRecording(null, input, NO_DISPATCH))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> service.convertRecording(stage, null, NO_DISPATCH))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> service.convertRecording(stage, input, null))
                .isInstanceOf(NullPointerException.class);
        assertThat(service.convertRecording(stage, input, NO_DISPATCH))
                .isEqualTo(new Conversion(Status.UNAVAILABLE, List.of()));
    }

    @Test
    void actualRouteEnforcesTheConfiguredPairTransactionAndOriginalDeadlineBeforeReading() {
        components().withPropertyValues("quizmaker.ingestion.recording.mime.allowed-types=audio/wav")
                .run(context -> {
                    var service = context.getBean(DocumentConversionService.class);
                    for (var invalid : List.of(stage(Format.MP4, "video/mp4", 0), stage(Format.MP3, "audio/wav", 0))) {
                        assertThat(service.convertRecording(invalid, unreadable(), NO_DISPATCH))
                                .isEqualTo(new Conversion(Status.INVALID_SOURCE, List.of()));
                    }
                    var stage = stage(Format.WAV, "audio/wav", 0);
                    var expired = new Stage(stage.recordingId(), stage.sourceRevisionId(), stage.format(),
                            stage.mime(), 0, stage.stageId(), stage.configuration(), DEADLINE.minusSeconds(60));
                    assertThat(service.convertRecording(expired, unreadable(), NO_DISPATCH))
                            .isEqualTo(new Conversion(Status.DEADLINE, List.of()));
                    TransactionSynchronizationManager.setActualTransactionActive(true);
                    try {
                        assertThatThrownBy(() -> service.convertRecording(stage, unreadable(), NO_DISPATCH))
                                .isInstanceOf(IllegalStateException.class);
                    } finally {
                        TransactionSynchronizationManager.setActualTransactionActive(false);
                    }
                    assertThat(root).isEmptyDirectory();
                });
    }

    @Test
    void realAdapterWithNoAuthorityCannotSendEvenWithADispatchId() {
        components().run(context -> {
            assertThat(context).doesNotHaveBean(TranscriptionDispatchAuthority.class);
            var service = context.getBean(DocumentConversionService.class);
            var dispatch = new Dispatch(UUID.randomUUID());
            var result = service.convertRecording(stage(Format.WAV, "audio/wav", 0),
                    wave(), segment -> dispatch);
            assertThat(result.status()).isEqualTo(Status.FAILED);
            assertThat(result.parts()).singleElement().satisfies(part -> {
                assertThat(part.request().invocation().dispatchId()).isEqualTo(dispatch.id());
                assertThat(part.result().dispatchState()).isEqualTo(DispatchState.NOT_DISPATCHED);
                assertThat(part.result().outcome()).isEqualTo(Failure.PERMANENT_FAILURE);
            });
            assertThat(root).isEmptyDirectory();
        });
    }

    @Test
    void realConverterHandsOffPreparedAudioAndReusesTheExactReceipt() {
        var transcription = mock(MediaTranscriptionService.class);
        components().withBean("testTranscription", MediaTranscriptionService.class, () -> transcription,
                        bean -> bean.setPrimary(true))
                .run(context -> {
                    var service = context.getBean(DocumentConversionService.class);
                    var audio = context.getBean(PreparedWaveSource.class);
                    when(transcription.transcribe(any())).thenAnswer(call -> {
                        Request request = call.getArgument(0);
                        assertThat(root).isNotEmptyDirectory();
                        try (var prepared = audio.open(request).orElseThrow()) {
                            assertThat(prepared.format()).isEqualTo(Format.WAV);
                            assertThat(prepared.stream().readAllBytes()).hasSize((int) request.chunk().encodedBytes());
                        }
                        return new Result(request.invocation(), DispatchState.DISPATCHED,
                                new ProviderTranscript("Synthetic speech", new ProviderProvenance("model", "receipt")));
                    });
                    var stage = stage(Format.WAV, "audio/wav", 0);
                    var dispatch = new Dispatch(UUID.randomUUID());
                    var result = service.convertRecording(stage, wave(), segment -> dispatch);
                    assertThat(result.status()).isEqualTo(Status.COMPLETE);
                    assertThat(result.text()).isEqualTo("Synthetic speech");
                    assertThat(result.parts()).hasSize(1);
                    var saved = result.parts().get(0);
                    assertThat(saved.segment().stage()).isEqualTo(stage);
                    assertThat(saved.request().deadline()).isEqualTo(DEADLINE);
                    assertThat(saved.request().invocation().dispatchId()).isEqualTo(dispatch.id());
                    assertThat(service.convertRecording(stage, wave(), segment -> saved)).isEqualTo(result);
                    verify(transcription).transcribe(saved.request());
                    verifyNoMoreInteractions(transcription);
                    assertThat(audio.open(saved.request())).isEmpty();
                    assertThat(root).isEmptyDirectory();
                });
    }

    private static Stage stage(Format format, String mime, int track) {
        return new Stage(UUID.randomUUID(), UUID.randomUUID(), format, mime, track, UUID.randomUUID(),
                CONFIGURATION, DEADLINE);
    }

    private static Part part(Stage stage, int ordinal, Outcome outcome) {
        var duration = Duration.ofMinutes(10);
        var segment = new Segment(stage, ordinal, duration.multipliedBy(ordinal - 1), duration, 19_200_044);
        var invocation = new Invocation(CONTRACT_VERSION, stage.stageId(), UUID.randomUUID());
        var chunk = new AudioChunk(stage.recordingId(), ordinal, UUID.randomUUID(), segment.encodedBytes(), duration);
        var request = new Request(invocation, chunk, stage.configuration(), stage.deadline());
        var state = outcome == UnknownAcceptance.INSTANCE ? DispatchState.UNKNOWN : DispatchState.DISPATCHED;
        return new Part(segment, request, new Result(invocation, state, outcome));
    }

    private static InputStream unreadable() {
        return new InputStream() {
            @Override public int read() { throw new AssertionError("Router must not buffer the source"); }
            @Override public void close() { throw new AssertionError("The caller owns the stream"); }
        };
    }

    private static InputStream wave() {
        var bytes = ByteBuffer.allocate(44 + 8_000).order(ByteOrder.LITTLE_ENDIAN);
        bytes.put("RIFF".getBytes(US_ASCII)).putInt(36 + 8_000).put("WAVEfmt ".getBytes(US_ASCII));
        bytes.putInt(16).putShort((short) 1).putShort((short) 1).putInt(8_000).putInt(8_000);
        bytes.putShort((short) 1).putShort((short) 8).put("data".getBytes(US_ASCII)).putInt(8_000);
        return new ByteArrayInputStream(bytes.array());
    }
}
