package uk.gegc.quizmaker.features.conversion.application;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.AudioChunk;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.ConfigurationRef;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.DispatchState;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Failure;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Invocation;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Outcome;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.ProviderTranscript;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Request;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Result;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.UnknownAcceptance;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.CONTRACT_VERSION;

class MediaTranscriptionServiceContractTest {
    private static final Instant STAGE_DEADLINE = Instant.parse("2026-12-11T12:10:00Z");
    private static final String LECTURE_TEXT = "Synthetic lecture transcript about cell division.";
    private static final String PRIVATE_PROVIDER_DETAIL = "Synthetic private provider exception detail";

    @Test
    void interchangeableProvidersReturnTextAndPhysicalDispatchEvidence() {
        Request first = request();
        Request second = new Request(new Invocation(CONTRACT_VERSION, first.invocation().stageId(), UUID.randomUUID()),
                first.chunk(), new ConfigurationRef(UUID.randomUUID(), 1), first.deadline());
        FakeIndexedProvider indexedProvider = new FakeIndexedProvider(Map.of(first.chunk().audioRevisionId(), LECTURE_TEXT));
        FakeTransport transport = new FakeTransport(null);
        MediaTranscriptionService remoteProvider = new FakeRemoteProvider(transport, false);

        Result indexedResult = indexedProvider.transcribe(first);
        Result remoteResult = remoteProvider.transcribe(second);

        assertThat(indexedResult).isEqualTo(new Result(first.invocation(), DispatchState.DISPATCHED,
                new ProviderTranscript(LECTURE_TEXT)));
        assertThat(remoteResult).isEqualTo(new Result(second.invocation(), DispatchState.DISPATCHED,
                new ProviderTranscript(LECTURE_TEXT)));
        assertThat(indexedResult.invocation().stageId()).isEqualTo(remoteResult.invocation().stageId());
        assertThat(indexedResult.invocation().dispatchId()).isNotEqualTo(remoteResult.invocation().dispatchId());
        assertThat(indexedProvider.requests).containsExactly(first);
        assertThat(transport.requests).containsExactly(second);
        assertThat(transport.requests.get(0).deadline()).isEqualTo(STAGE_DEADLINE);
        assertThat(transport.requests.get(0).configuration()).isEqualTo(second.configuration());
        assertThat(transport.requests.get(0).chunk()).isEqualTo(first.chunk());
    }

    @ParameterizedTest
    @MethodSource("remoteOutcomes")
    void classifiesTransportOutcomeWithoutRetryingOrLeakingProviderExceptions(RemoteFault fault,
                                                                              DispatchState expectedDispatch,
                                                                              Outcome expectedOutcome) {
        Request request = request();
        FakeTransport transport = new FakeTransport(fault);
        MediaTranscriptionService provider = new FakeRemoteProvider(transport, false);

        Result result = provider.transcribe(request);

        assertThat(transport.requests).containsExactly(request);
        assertThat(result.invocation()).isEqualTo(request.invocation());
        assertThat(result.dispatchState()).isEqualTo(expectedDispatch);
        assertThat(result.outcome()).isSameAs(expectedOutcome);
        assertThat(result.toString()).doesNotContain(PRIVATE_PROVIDER_DETAIL, request.invocation().dispatchId().toString());
    }

    private static Stream<Arguments> remoteOutcomes() {
        return Stream.of(
                Arguments.of(RemoteFault.INVALID_MEDIA, DispatchState.DISPATCHED, Failure.INVALID_INPUT),
                Arguments.of(RemoteFault.TEMPORARY_REJECTION, DispatchState.DISPATCHED, Failure.TEMPORARY_FAILURE),
                Arguments.of(RemoteFault.PERMANENT_REJECTION, DispatchState.DISPATCHED, Failure.PERMANENT_FAILURE),
                Arguments.of(RemoteFault.ACKNOWLEDGEMENT_LOST, DispatchState.DISPATCHED, UnknownAcceptance.INSTANCE),
                Arguments.of(RemoteFault.CANCELLED_AFTER_HANDOFF, DispatchState.DISPATCHED, UnknownAcceptance.INSTANCE),
                Arguments.of(RemoteFault.HANDOFF_UNCERTAIN, DispatchState.UNKNOWN, UnknownAcceptance.INSTANCE));
    }

    @Test
    void cancellationBeforeDispatchAndMissingPreparedAudioProduceNoDispatchEvidence() {
        Request request = request();
        FakeTransport transport = new FakeTransport(null);
        MediaTranscriptionService cancelled = new FakeRemoteProvider(transport, true);
        FakeIndexedProvider missingAudio = new FakeIndexedProvider(Map.of());

        assertThat(cancelled.transcribe(request)).isEqualTo(new Result(request.invocation(),
                DispatchState.NOT_DISPATCHED, Failure.CANCELLED_BEFORE_DISPATCH));
        assertThat(missingAudio.transcribe(request)).isEqualTo(new Result(request.invocation(),
                DispatchState.NOT_DISPATCHED, Failure.INVALID_INPUT));
        assertThat(transport.requests).isEmpty();
        assertThat(missingAudio.requests).isEmpty();
    }

    @Test
    void rejectsUnknownVersionAndInvalidAudioMetadataBeforeDispatch() {
        Request request = request();
        UUID recording = request.chunk().recordingId();
        UUID audio = request.chunk().audioRevisionId();
        assertThatIllegalArgumentException().isThrownBy(() ->
                new Invocation(CONTRACT_VERSION + 1, request.invocation().stageId(), request.invocation().dispatchId()))
                .withMessage("Unsupported transcription contract version");
        assertThatIllegalArgumentException().isThrownBy(() -> new AudioChunk(recording, 0, audio, 1, Duration.ofSeconds(1)));
        assertThatIllegalArgumentException().isThrownBy(() -> new AudioChunk(recording, 1, audio, 0, Duration.ofSeconds(1)));
        assertThatIllegalArgumentException().isThrownBy(() -> new AudioChunk(recording, 1, audio, 1, Duration.ZERO));
        assertThatIllegalArgumentException().isThrownBy(() -> new AudioChunk(recording, 1, audio, 1, Duration.ofSeconds(-1)));
        assertThatIllegalArgumentException().isThrownBy(() -> new ConfigurationRef(request.configuration().id(), 0));
        assertThatNullPointerException().isThrownBy(() -> new Request(request.invocation(), request.chunk(),
                request.configuration(), null)).withMessage("deadline");
    }

    @Test
    void contradictoryDispatchEvidenceCannotBeConstructed() {
        Invocation invocation = request().invocation();
        assertThatIllegalArgumentException().isThrownBy(() -> new Result(invocation, DispatchState.NOT_DISPATCHED,
                new ProviderTranscript(LECTURE_TEXT)));
        assertThatIllegalArgumentException().isThrownBy(() -> new Result(invocation, DispatchState.NOT_DISPATCHED,
                UnknownAcceptance.INSTANCE));
        assertThatIllegalArgumentException().isThrownBy(() -> new Result(invocation, DispatchState.UNKNOWN,
                Failure.TEMPORARY_FAILURE));
        assertThatIllegalArgumentException().isThrownBy(() -> new Result(invocation, DispatchState.DISPATCHED,
                Failure.CANCELLED_BEFORE_DISPATCH));
        assertThatIllegalArgumentException().isThrownBy(() -> new Result(invocation, DispatchState.DISPATCHED,
                Failure.DEADLINE_BEFORE_DISPATCH));
    }

    @Test
    void diagnosticRenderingDoesNotIncludeTranscriptReferencesOrActivityTimes() {
        Request request = request();
        ProviderTranscript transcript = new ProviderTranscript(LECTURE_TEXT);
        Result result = new Result(request.invocation(), DispatchState.DISPATCHED, transcript);

        String diagnostics = List.of(request, request.invocation(), request.configuration(), request.chunk(),
                transcript, result).toString();

        assertThat(diagnostics).doesNotContain(LECTURE_TEXT, request.deadline().toString(),
                request.invocation().stageId().toString(), request.invocation().dispatchId().toString(),
                request.chunk().recordingId().toString(), request.chunk().audioRevisionId().toString(),
                request.configuration().id().toString());
        assertThat(transcript.text()).isEqualTo(LECTURE_TEXT);
    }

    private static Request request() {
        return new Request(new Invocation(CONTRACT_VERSION, UUID.randomUUID(), UUID.randomUUID()),
                new AudioChunk(UUID.randomUUID(), 1, UUID.randomUUID(), 5_500_000, Duration.ofMinutes(10)),
                new ConfigurationRef(UUID.randomUUID(), 3), STAGE_DEADLINE);
    }

    private static final class FakeIndexedProvider implements MediaTranscriptionService {
        private final Map<UUID, String> preparedTranscripts;
        private final List<Request> requests = new ArrayList<>();

        private FakeIndexedProvider(Map<UUID, String> preparedTranscripts) {
            this.preparedTranscripts = preparedTranscripts;
        }

        @Override
        public Result transcribe(Request request) {
            String transcript = preparedTranscripts.get(request.chunk().audioRevisionId());
            if (transcript == null) {
                return new Result(request.invocation(), DispatchState.NOT_DISPATCHED, Failure.INVALID_INPUT);
            }
            requests.add(request);
            return new Result(request.invocation(), DispatchState.DISPATCHED, new ProviderTranscript(transcript));
        }
    }

    private record FakeRemoteProvider(FakeTransport transport, boolean cancelledBeforeDispatch)
            implements MediaTranscriptionService {
        @Override
        public Result transcribe(Request request) {
            if (cancelledBeforeDispatch) {
                return new Result(request.invocation(), DispatchState.NOT_DISPATCHED, Failure.CANCELLED_BEFORE_DISPATCH);
            }
            try {
                return new Result(request.invocation(), DispatchState.DISPATCHED,
                        new ProviderTranscript(transport.send(request)));
            } catch (FakeProviderException error) {
                return switch (error.fault) {
                    case INVALID_MEDIA -> new Result(request.invocation(), DispatchState.DISPATCHED, Failure.INVALID_INPUT);
                    case TEMPORARY_REJECTION -> new Result(request.invocation(), DispatchState.DISPATCHED, Failure.TEMPORARY_FAILURE);
                    case PERMANENT_REJECTION -> new Result(request.invocation(), DispatchState.DISPATCHED, Failure.PERMANENT_FAILURE);
                    case ACKNOWLEDGEMENT_LOST, CANCELLED_AFTER_HANDOFF ->
                            new Result(request.invocation(), DispatchState.DISPATCHED, UnknownAcceptance.INSTANCE);
                    case HANDOFF_UNCERTAIN -> new Result(request.invocation(), DispatchState.UNKNOWN, UnknownAcceptance.INSTANCE);
                };
            }
        }
    }

    private enum RemoteFault {
        INVALID_MEDIA, TEMPORARY_REJECTION, PERMANENT_REJECTION, ACKNOWLEDGEMENT_LOST,
        CANCELLED_AFTER_HANDOFF, HANDOFF_UNCERTAIN
    }

    private static final class FakeTransport {
        private final RemoteFault fault;
        private final List<Request> requests = new ArrayList<>();

        private FakeTransport(RemoteFault fault) {
            this.fault = fault;
        }

        private String send(Request request) {
            requests.add(request);
            if (fault != null) {
                throw new FakeProviderException(fault);
            }
            return LECTURE_TEXT;
        }
    }

    private static final class FakeProviderException extends RuntimeException {
        private final RemoteFault fault;

        private FakeProviderException(RemoteFault fault) {
            super(PRIVATE_PROVIDER_DETAIL);
            this.fault = fault;
        }
    }
}
