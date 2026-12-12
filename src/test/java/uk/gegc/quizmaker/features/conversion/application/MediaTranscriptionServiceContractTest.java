package uk.gegc.quizmaker.features.conversion.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.InvalidTypeIdException;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.ProviderProvenance;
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
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.CONTRACT_VERSION;

class MediaTranscriptionServiceContractTest {
    private static final Instant STAGE_DEADLINE = Instant.parse("2026-12-11T12:10:00Z");
    private static final String LECTURE_TEXT = "Synthetic lecture transcript about cell division.";
    private static final String PRIVATE_PROVIDER_DETAIL = "Synthetic private provider exception detail";
    private static final String REPORTED_MODEL = "synthetic-transcription-2026-12-01";
    private static final String PROVIDER_REQUEST_ID = "synthetic-provider-request-id";
    private static final ObjectMapper RESULT_JSON = new ObjectMapper();

    @Test
    void interchangeableProvidersReturnTextAndPhysicalDispatchEvidence() throws JsonProcessingException {
        Request first = request();
        Request second = new Request(new Invocation(CONTRACT_VERSION, first.invocation().stageId(), UUID.randomUUID()),
                first.chunk(), new ConfigurationRef(UUID.randomUUID(), 1), first.deadline());
        FakeIndexedProvider indexedProvider = new FakeIndexedProvider(Map.of(first.chunk().audioRevisionId(), LECTURE_TEXT));
        FakeTransport transport = new FakeTransport(null);
        MediaTranscriptionService remoteProvider = new FakeRemoteProvider(transport, false);

        Result indexedResult = roundTrip(indexedProvider.transcribe(first));
        Result remoteResult = roundTrip(remoteProvider.transcribe(second));

        assertThat(indexedResult).isEqualTo(new Result(first.invocation(), DispatchState.DISPATCHED,
                new ProviderTranscript(LECTURE_TEXT)));
        assertThat(remoteResult).isEqualTo(new Result(second.invocation(), DispatchState.DISPATCHED,
                new ProviderTranscript(LECTURE_TEXT, new ProviderProvenance(REPORTED_MODEL, PROVIDER_REQUEST_ID))));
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
                                                                              Outcome expectedOutcome)
            throws JsonProcessingException {
        Request request = request();
        FakeTransport transport = new FakeTransport(fault);
        MediaTranscriptionService provider = new FakeRemoteProvider(transport, false);

        Result result = roundTrip(provider.transcribe(request));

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

    @ParameterizedTest
    @MethodSource("serializableOutcomes")
    void restoresOutcomeAndDispatchEvidence(String outcomeType, DispatchState dispatchState, Outcome outcome)
            throws JsonProcessingException {
        Invocation invocation = request().invocation();
        Result result = new Result(invocation, dispatchState, outcome);
        String serialized = RESULT_JSON.writeValueAsString(result);

        Result restored = RESULT_JSON.readValue(serialized, Result.class);

        assertThat(RESULT_JSON.readTree(serialized).path("outcome").has(outcomeType)).isTrue();
        assertThat(restored.invocation()).isEqualTo(invocation);
        assertThat(restored.dispatchState()).isSameAs(dispatchState);
        assertThat(restored.outcome()).isExactlyInstanceOf(outcome.getClass()).isEqualTo(outcome);
    }

    private static Stream<Arguments> serializableOutcomes() {
        return Stream.of(
                Arguments.of("TRANSCRIPT", DispatchState.DISPATCHED, new ProviderTranscript(LECTURE_TEXT)),
                Arguments.of("TRANSCRIPT", DispatchState.DISPATCHED,
                        new ProviderTranscript(LECTURE_TEXT, new ProviderProvenance(REPORTED_MODEL, PROVIDER_REQUEST_ID))),
                Arguments.of("TRANSCRIPT", DispatchState.DISPATCHED,
                        new ProviderTranscript(LECTURE_TEXT, new ProviderProvenance(REPORTED_MODEL, null))),
                Arguments.of("TRANSCRIPT", DispatchState.DISPATCHED,
                        new ProviderTranscript(LECTURE_TEXT, new ProviderProvenance(null, PROVIDER_REQUEST_ID))),
                Arguments.of("FAILURE", DispatchState.DISPATCHED, Failure.TEMPORARY_FAILURE),
                Arguments.of("FAILURE", DispatchState.DISPATCHED, Failure.PERMANENT_FAILURE),
                Arguments.of("FAILURE", DispatchState.NOT_DISPATCHED, Failure.INVALID_INPUT),
                Arguments.of("UNKNOWN_ACCEPTANCE", DispatchState.DISPATCHED, UnknownAcceptance.INSTANCE),
                Arguments.of("UNKNOWN_ACCEPTANCE", DispatchState.UNKNOWN, UnknownAcceptance.INSTANCE));
    }

    @Test
    void rejectsUnknownSerializedOutcomeType() {
        Result result = new Result(request().invocation(), DispatchState.DISPATCHED, UnknownAcceptance.INSTANCE);
        ObjectNode serialized = RESULT_JSON.valueToTree(result);
        serialized.putObject("outcome").put("UNRECOGNIZED", "INSTANCE");

        assertThatExceptionOfType(InvalidTypeIdException.class)
                .isThrownBy(() -> RESULT_JSON.treeToValue(serialized, Result.class))
                .withMessageContaining("UNRECOGNIZED");
    }

    @Test
    void representsAbsentProvenanceByOmissionAndRejectsEmptyProvenance() throws JsonProcessingException {
        Result result = new Result(request().invocation(), DispatchState.DISPATCHED, new ProviderTranscript(LECTURE_TEXT));
        String serialized = RESULT_JSON.writeValueAsString(result);

        assertThat(RESULT_JSON.readTree(serialized).path("outcome").path("TRANSCRIPT").has("provenance")).isFalse();
        assertThatIllegalArgumentException().isThrownBy(() -> new ProviderProvenance(null, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new ProviderProvenance(" ", PROVIDER_REQUEST_ID));
        assertThatIllegalArgumentException().isThrownBy(() -> new ProviderProvenance(REPORTED_MODEL, " "));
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
        ProviderProvenance provenance = new ProviderProvenance(REPORTED_MODEL, PROVIDER_REQUEST_ID);
        ProviderTranscript transcript = new ProviderTranscript(LECTURE_TEXT, provenance);
        Result result = new Result(request.invocation(), DispatchState.DISPATCHED, transcript);

        String diagnostics = List.of(request, request.invocation(), request.configuration(), request.chunk(),
                transcript, provenance, result).toString();

        assertThat(diagnostics).doesNotContain(LECTURE_TEXT, REPORTED_MODEL, PROVIDER_REQUEST_ID,
                request.deadline().toString(),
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

    private static Result roundTrip(Result result) throws JsonProcessingException {
        return RESULT_JSON.readValue(RESULT_JSON.writeValueAsString(result), Result.class);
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
                FakeReply reply = transport.send(request);
                return new Result(request.invocation(), DispatchState.DISPATCHED,
                        new ProviderTranscript(reply.text(), new ProviderProvenance(reply.model(), reply.requestId())));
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

    private record FakeReply(String text, String model, String requestId) { }

    private static final class FakeTransport {
        private final RemoteFault fault;
        private final List<Request> requests = new ArrayList<>();

        private FakeTransport(RemoteFault fault) {
            this.fault = fault;
        }

        private FakeReply send(Request request) {
            requests.add(request);
            if (fault != null) {
                throw new FakeProviderException(fault);
            }
            return new FakeReply(LECTURE_TEXT, REPORTED_MODEL, PROVIDER_REQUEST_ID);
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
