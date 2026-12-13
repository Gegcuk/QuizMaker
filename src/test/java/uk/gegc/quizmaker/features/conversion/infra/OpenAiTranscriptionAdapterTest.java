package uk.gegc.quizmaker.features.conversion.infra;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.AudioChunk;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.ConfigurationRef;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Failure;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Invocation;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Outcome;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.ProviderProvenance;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.ProviderTranscript;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Request;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Result;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.UnknownAcceptance;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.PreparedAudio;
import uk.gegc.quizmaker.features.conversion.application.RecordingConverter;
import uk.gegc.quizmaker.features.conversion.application.TranscriptionDispatchAuthority;
import uk.gegc.quizmaker.features.conversion.application.TranscriptionDispatchAuthority.Decision;
import uk.gegc.quizmaker.features.conversion.application.TranscriptionDispatchAuthority.Permit;
import uk.gegc.quizmaker.features.conversion.application.TranscriptionDispatchAuthority.Withheld;
import uk.gegc.quizmaker.features.conversion.application.TranscriptionTransport;
import uk.gegc.quizmaker.features.conversion.application.impl.DefaultMediaTranscriptionService;
import uk.gegc.quizmaker.features.conversion.config.RecordingLimitsProperties;
import uk.gegc.quizmaker.features.conversion.config.RecordingMimeProperties;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.CONTRACT_VERSION;
import static uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.DispatchState.DISPATCHED;
import static uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.DispatchState.NOT_DISPATCHED;
import static uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.DispatchState.UNKNOWN;
import static uk.gegc.quizmaker.features.conversion.infra.OpenAiTranscriptionConfiguration.CONFIGURATION;
import static uk.gegc.quizmaker.features.conversion.infra.OpenAiTranscriptionConfiguration.MAX_FILE_BYTES;

class OpenAiTranscriptionAdapterTest {
    private static final Instant DEADLINE = Instant.parse("2026-12-12T12:10:00Z");
    private static final Clock AT_1200 = Clock.fixed(DEADLINE.minus(Duration.ofMinutes(10)), ZoneOffset.UTC);
    private static final Clock AT_1209 = Clock.fixed(DEADLINE.minusSeconds(60), ZoneOffset.UTC);
    private static final String PATH = "/v1/audio/transcriptions";
    private static final String SUCCESS = "{\"text\":\"A synthetic lecture about the Moon.\"}";
    private static final String INCOMPLETE_TRANSCRIPT = "{\"text\":\"unfinished";
    private static final String RATE_LIMIT = "{\"error\":{\"code\":\"rate_limit_exceeded\"}}";
    private static final String INSUFFICIENT_QUOTA = "{\"error\":{\"code\":\"insufficient_quota\"}}";
    private static final byte[] AUDIO = wave(8_000);
    private final UUID recording = UUID.randomUUID();
    private final UUID stage = UUID.randomUUID();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger opened = new AtomicInteger();
    private final List<Request> claims = new ArrayList<>();
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final PreparedAudioSource source = request -> {
        opened.incrementAndGet();
        return prepared(request.chunk(), AUDIO);
    };
    private final TranscriptionDispatchAuthority grant = fresh(request -> {
        claims.add(request);
        return Permit.GRANTED;
    });
    private HttpServer server;
    private URI endpoint;

    @AfterEach
    void closeServer() {
        metrics.close();
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void sendsOnlyThePreparedAudioAndModelAndKeepsReturnedProvenance() throws IOException {
        var received = new AtomicReference<byte[]>();
        var contentType = new AtomicReference<String>();
        var method = new AtomicReference<String>();
        var path = new AtomicReference<String>();
        var authenticated = new AtomicReference<Boolean>();
        start(exchange -> {
            received.set(exchange.getRequestBody().readAllBytes());
            contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            method.set(exchange.getRequestMethod());
            path.set(exchange.getRequestURI().toString());
            authenticated.set("Bearer synthetic".equals(exchange.getRequestHeaders().getFirst("Authorization")));
            exchange.getResponseHeaders().set("x-request-id", "provider-reference");
            respond(exchange, 200, "{\"text\":\"Lunar phase 🌒\",\"model\":\"reported-revision\"}");
        });
        Request request = request(1);
        var adapter = adapter(AT_1209, source, grant);

        Result result = adapter.transcribe(request);

        assertThat(result).isEqualTo(new Result(request.invocation(), DISPATCHED,
                new ProviderTranscript("Lunar phase 🌒", new ProviderProvenance("reported-revision", "provider-reference"))));
        assertThat(claims).containsExactly(request);
        assertThat(calls).hasValue(1);
        assertThat(method).hasValue("POST");
        assertThat(path).hasValue(PATH);
        assertThat(authenticated).hasValue(true);
        assertThat(contentType.get()).startsWith("multipart/form-data; boundary=");
        String boundary = contentType.get().substring(contentType.get().indexOf('=') + 1);
        byte[] prefix = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n"
                + "gpt-transcribe\r\n--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n"
                + "Content-Type: audio/wav\r\n\r\n").getBytes(US_ASCII);
        byte[] suffix = ("\r\n--" + boundary + "--\r\n").getBytes(US_ASCII);
        assertThat(received.get()).isEqualTo(ByteBuffer.allocate(prefix.length + AUDIO.length + suffix.length)
                .put(prefix).put(AUDIO).put(suffix).array());
        assertThat(result.toString()).doesNotContain("Lunar", "reported-revision", "provider-reference",
                request.invocation().dispatchId().toString());
        var timer = metrics.get("quizmaker.transcription.invocation").timer();
        assertThat(timer.count()).isOne();
        assertThat(timer.getId().getTags()).extracting(tag -> tag.getKey() + "=" + tag.getValue())
                .containsExactlyInAnyOrder("version=1", "dispatch=DISPATCHED", "outcome=TRANSCRIPT");
    }

    @Test
    void acceptsTheExactFileLimitAndRejectsOneMoreByteBeforeOpeningStorage() throws IOException {
        var received = new AtomicReference<Long>();
        start(exchange -> {
            received.set(exchange.getRequestBody().transferTo(java.io.OutputStream.nullOutputStream()));
            respond(exchange, 200, SUCCESS);
        });
        var audio = wave(MAX_FILE_BYTES - 44);
        var adapter = adapter(AT_1209, request -> {
            opened.incrementAndGet();
            return prepared(request.chunk(), audio);
        }, grant);
        Request exact = sizedRequest(MAX_FILE_BYTES);
        Request oversized = sizedRequest(MAX_FILE_BYTES + 1L);

        assertThat(adapter.transcribe(exact)).isEqualTo(new Result(exact.invocation(), DISPATCHED,
                new ProviderTranscript("A synthetic lecture about the Moon.")));
        assertThat(received.get()).isGreaterThan((long) MAX_FILE_BYTES);
        assertThat(adapter.transcribe(oversized)).isEqualTo(
                new Result(oversized.invocation(), NOT_DISPATCHED, Failure.INVALID_INPUT));
        assertThat(opened).hasValue(1);
        assertThat(claims).containsExactly(exact);
        assertThat(calls).hasValue(1);
    }

    @Test
    void checksActualSizeExactRevisionAndConfigurationBeforeClaiming() throws IOException {
        start(exchange -> respond(exchange, 200, SUCCESS));
        var adapter = adapter(AT_1209, source, grant);
        Request original = request(1);
        for (Request request : List.of(sizedRequest(AUDIO.length - 1), sizedRequest(AUDIO.length + 1),
                new Request(original.invocation(), original.chunk(), new ConfigurationRef(CONFIGURATION.id(), 2), DEADLINE),
                new Request(original.invocation(), original.chunk(), new ConfigurationRef(UUID.randomUUID(), 1), DEADLINE))) {
            assertThat(adapter.transcribe(request)).isEqualTo(
                    new Result(request.invocation(), NOT_DISPATCHED, Failure.INVALID_INPUT));
        }
        assertThat(opened).hasValue(2);
        assertThat(adapter(AT_1209, ignored -> prepared(request(1).chunk(), AUDIO), grant).transcribe(original))
                .isEqualTo(new Result(original.invocation(), NOT_DISPATCHED, Failure.INVALID_INPUT));
        assertThat(adapter(AT_1209, ignored -> Optional.empty(), grant).transcribe(original).outcome())
                .isEqualTo(Failure.INVALID_INPUT);
        assertThat(claims).isEmpty();
        assertThat(calls).hasValue(0);
    }

    @Test
    void consumesOneSharedRetryAndNeverResendsAnAlreadyClaimedDispatch() throws IOException {
        start(exchange -> {
            exchange.getRequestBody().transferTo(java.io.OutputStream.nullOutputStream());
            if (calls.get() == 2) {
                respond(exchange, 200, SUCCESS);
            } else {
                respond(exchange, 429, RATE_LIMIT);
            }
        });
        Request first = request(1);
        Request retry = new Request(invocation(), first.chunk(), CONFIGURATION, DEADLINE);
        Request second = request(2);
        Request exhausted = new Request(invocation(), second.chunk(), CONFIGURATION, DEADLINE);
        var budget = new RecordingBudget();
        var initial = adapter(AT_1200, source, budget);

        Result rejected = initial.transcribe(first);
        assertThat(rejected).isEqualTo(new Result(first.invocation(), DISPATCHED, Failure.TEMPORARY_FAILURE));
        assertThat(calls).hasValue(1);
        budget.record(first, rejected);
        var adapter = adapter(AT_1209, source, budget);
        assertThat(adapter.transcribe(first)).isEqualTo(rejected);
        assertThat(calls).hasValue(1);
        Result success = adapter.transcribe(retry);
        assertThat(success).isEqualTo(new Result(retry.invocation(), DISPATCHED,
                new ProviderTranscript("A synthetic lecture about the Moon.")));
        budget.record(retry, success);
        assertThat(adapter.transcribe(retry)).isEqualTo(success);
        Request conflict = new Request(retry.invocation(), second.chunk(), CONFIGURATION, DEADLINE);
        assertThat(adapter.transcribe(conflict)).isEqualTo(
                new Result(retry.invocation(), NOT_DISPATCHED, Failure.PERMANENT_FAILURE));
        assertThat(calls).hasValue(2);
        var recreated = adapter(AT_1209, source, budget);
        Result secondRejection = recreated.transcribe(second);
        assertThat(secondRejection).isEqualTo(new Result(second.invocation(), DISPATCHED, Failure.TEMPORARY_FAILURE));
        assertThat(calls).hasValue(3);
        budget.record(second, secondRejection);
        assertThat(recreated.transcribe(exhausted)).isEqualTo(
                new Result(exhausted.invocation(), NOT_DISPATCHED, Failure.PERMANENT_FAILURE));
        assertThat(budget.permitted).containsExactly(first, retry, second);
        assertThat(calls).hasValue(3);
    }

    @Test
    void rePreparingTwoSegmentsCannotSpendASecondRecordingRetry(@TempDir Path root) throws IOException {
        start(exchange -> {
            exchange.getRequestBody().transferTo(java.io.OutputStream.nullOutputStream());
            if (calls.get() == 2) {
                respond(exchange, 200, SUCCESS);
            } else {
                respond(exchange, 429, RATE_LIMIT);
            }
        });
        var budget = new RecordingBudget();
        var context = new RecordingConverter.Stage(recording, UUID.randomUUID(), Format.WAV, "audio/wav",
                0, stage, CONFIGURATION, DEADLINE);
        // 8 kHz 8-bit mono becomes 25,000,000 PCM bytes plus a header, requiring two requests.
        byte[] file = wave(6_250_000);
        RecordingConverter.StagePlan fresh = segment -> new RecordingConverter.Dispatch(UUID.randomUUID());
        var first = convert(root, context, file, budget, fresh);
        assertThat(first.parts()).hasSize(1);
        var rejected = first.parts().get(0);
        assertThat(rejected.result().outcome()).isEqualTo(Failure.TEMPORARY_FAILURE);
        assertThat(calls).hasValue(1);

        var second = convert(root, context, file, budget, fresh);
        assertThat(second.parts()).hasSize(2);
        var success = second.parts().get(0);
        var next = second.parts().get(1);
        assertThat(success.result().outcome()).isInstanceOf(ProviderTranscript.class);
        assertThat(success.segment()).isEqualTo(rejected.segment());
        assertThat(success.request().chunk().audioRevisionId()).isNotEqualTo(rejected.request().chunk().audioRevisionId());
        assertThat(next.result().outcome()).isEqualTo(Failure.TEMPORARY_FAILURE);
        assertThat(next.segment().ordinal()).isEqualTo(2);
        assertThat(calls).hasValue(3);

        var last = convert(root, context, file, budget,
                segment -> segment.ordinal() == 1 ? success : fresh.resolve(segment));
        assertThat(last.parts()).hasSize(2);
        assertThat(last.parts().get(0)).isEqualTo(success);
        var exhausted = last.parts().get(1);
        assertThat(exhausted.segment()).isEqualTo(next.segment());
        assertThat(exhausted.request().chunk().audioRevisionId()).isNotEqualTo(next.request().chunk().audioRevisionId());
        assertThat(budget.claims).containsExactly(rejected.request(), success.request(), next.request(), exhausted.request());
        assertThat(calls).hasValue(3);
        assertThat(budget.extraUsed).containsExactly(recording);
        assertThat(budget.permitted).containsExactly(rejected.request(), success.request(), next.request());
        assertThat(exhausted.result()).isEqualTo(new Result(exhausted.request().invocation(),
                NOT_DISPATCHED, Failure.PERMANENT_FAILURE));

        // Replaying the full receipt after cleanup is distinct from authorizing a fresh attempt.
        var replay = adapter(AT_1209, new PreparedWaveSource(), budget);
        assertThat(replay.transcribe(success.request())).isEqualTo(success.result());
        var conflict = new Request(success.request().invocation(), rejected.request().chunk(), CONFIGURATION, DEADLINE);
        assertThat(replay.transcribe(conflict)).isEqualTo(
                new Result(conflict.invocation(), NOT_DISPATCHED, Failure.PERMANENT_FAILURE));
        assertThat(calls).hasValue(3);
        assertThat(root).isEmptyDirectory();
    }

    @Test
    void rePreparingAPermanentlyRejectedSegmentCannotAuthorizeAnotherPost(@TempDir Path root) throws IOException {
        start(exchange -> {
            exchange.getRequestBody().transferTo(java.io.OutputStream.nullOutputStream());
            respond(exchange, 429, INSUFFICIENT_QUOTA);
        });
        var budget = new RecordingBudget();
        var context = new RecordingConverter.Stage(recording, UUID.randomUUID(), Format.WAV, "audio/wav",
                0, stage, CONFIGURATION, DEADLINE);
        RecordingConverter.StagePlan fresh = segment -> new RecordingConverter.Dispatch(UUID.randomUUID());
        var original = convert(root, context, AUDIO, budget, fresh).parts().get(0);
        assertThat(original.result()).isEqualTo(new Result(original.request().invocation(),
                DISPATCHED, Failure.PERMANENT_FAILURE));
        var repeated = convert(root, context, AUDIO, budget, fresh).parts().get(0);
        assertThat(repeated.segment()).isEqualTo(original.segment());
        assertThat(repeated.request().chunk().audioRevisionId()).isNotEqualTo(original.request().chunk().audioRevisionId());
        assertThat(budget.claims).containsExactly(original.request(), repeated.request());
        assertThat(calls).hasValue(1);
        assertThat(repeated.result()).isEqualTo(new Result(repeated.request().invocation(),
                NOT_DISPATCHED, Failure.PERMANENT_FAILURE));
        assertThat(budget.extraUsed).isEmpty();
        assertThat(root).isEmptyDirectory();
    }

    private RecordingConverter.Conversion convert(Path root, RecordingConverter.Stage context, byte[] input,
                                                  RecordingBudget budget, RecordingConverter.StagePlan plan) {
        var prepared = new PreparedWaveSource();
        var service = adapter(AT_1209, prepared, budget);
        var converter = new AudioVideoTranscribingConverter(new RecordingMimeProperties(null),
                new RecordingLimitsProperties(null, null, null), AT_1209, root, prepared, request -> {
                    Result result = service.transcribe(request);
                    if (budget.permitted.contains(request)) {
                        budget.record(request, result);
                    }
                    return result;
                });
        return converter.convert(context, new ByteArrayInputStream(input), plan);
    }

    @Test
    void permanentRejectionReplaysButCannotSpendTheRecordingRetry() throws IOException {
        start(exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 429, INSUFFICIENT_QUOTA);
        });
        var budget = new RecordingBudget();
        Request first = request(1);
        Result rejected = adapter(AT_1209, source, budget).transcribe(first);
        assertThat(rejected).isEqualTo(new Result(first.invocation(), DISPATCHED, Failure.PERMANENT_FAILURE));
        assertThat(calls).hasValue(1);
        budget.record(first, rejected);

        var restarted = adapter(AT_1209, source, budget);
        assertThat(restarted.transcribe(first)).isEqualTo(rejected);
        Request retry = new Request(invocation(), first.chunk(), CONFIGURATION, DEADLINE);
        assertThat(restarted.transcribe(retry)).isEqualTo(
                new Result(retry.invocation(), NOT_DISPATCHED, Failure.PERMANENT_FAILURE));
        assertThat(budget.claims).containsExactly(first, retry);
        assertThat(budget.permitted).containsExactly(first);
        assertThat(calls).hasValue(1);
    }

    @Test
    void connectionClosedAfterFullUploadDoesNotCauseASecondPhysicalPost() throws IOException {
        var received = new AtomicInteger();
        var expected = new AtomicInteger();
        start(exchange -> {
            expected.set(Integer.parseInt(exchange.getRequestHeaders().getFirst("Content-Length")));
            received.set(exchange.getRequestBody().readAllBytes().length);
            // Drop the connection before sending any response headers.
        });
        var budget = new RecordingBudget();
        Request request = request(1);
        Result result = adapter(AT_1209, source, budget).transcribe(request);
        assertThat(received.get()).isGreaterThan(AUDIO.length).isEqualTo(expected.get());
        assertUnacknowledgedUpload(request, result);
        assertThat(calls).hasValue(1);
        budget.record(request, result);

        var restarted = adapter(AT_1209, source, budget);
        assertThat(restarted.transcribe(request)).isEqualTo(result);
        Request next = request(2);
        assertThat(restarted.transcribe(next)).isEqualTo(
                new Result(next.invocation(), NOT_DISPATCHED, Failure.PERMANENT_FAILURE));
        assertReplayAtAndAfterDeadline(request, result, budget);
        assertThat(budget.claims).containsExactly(request, next);
        assertThat(budget.permitted).containsExactly(request);
        assertThat(calls).hasValue(1);
    }

    private static void assertUnacknowledgedUpload(Request request, Result result) {
        // Without headers the server can finish reading before the asynchronous writer reports handoff.
        assertThat(result).isIn(
                new Result(request.invocation(), UNKNOWN, UnknownAcceptance.INSTANCE),
                new Result(request.invocation(), DISPATCHED, UnknownAcceptance.INSTANCE));
    }

    @Test
    void unreadableResponseReplaysAtAndAfterDeadlineWithoutOpeningAudioOrClaimingAgain() throws IOException {
        var received = new AtomicInteger();
        start(exchange -> {
            received.set(exchange.getRequestBody().readAllBytes().length);
            respond(exchange, 200, INCOMPLETE_TRANSCRIPT);
        });
        var budget = new RecordingBudget();
        Request first = request(1);
        Result original = adapter(AT_1209, source, budget).transcribe(first);
        assertThat(received.get()).isGreaterThan(AUDIO.length);
        assertThat(original).isEqualTo(new Result(first.invocation(), DISPATCHED, UnknownAcceptance.INSTANCE));
        budget.record(first, original);

        assertReplayAtAndAfterDeadline(first, original, budget);
        assertThat(opened).hasValue(1);
        assertThat(budget.permitted).containsExactly(first);
        assertThat(budget.claims).containsExactly(first);
        assertThat(calls).hasValue(1);
    }

    private void assertReplayAtAndAfterDeadline(Request request, Result original, RecordingBudget budget) {
        int opens = opened.get();
        for (Instant now : List.of(DEADLINE, DEADLINE.plusSeconds(1))) {
            var restarted = adapter(Clock.fixed(now, ZoneOffset.UTC), source, budget);
            assertThat(restarted.transcribe(request)).isEqualTo(original);
        }
        assertThat(opened).hasValue(opens);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void completedDispatchReplaysWhenTemporaryAudioIsMissingOrUnavailable(boolean offline) throws IOException {
        start(exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("x-request-id", "saved-reference");
            respond(exchange, 200, SUCCESS);
        });
        Request first = request(1);
        var budget = new RecordingBudget();
        Result original = adapter(AT_1209, source, budget).transcribe(first);
        assertThat(original).isEqualTo(new Result(first.invocation(), DISPATCHED,
                new ProviderTranscript("A synthetic lecture about the Moon.", new ProviderProvenance(null, "saved-reference"))));
        budget.record(first, original);
        PreparedAudioSource removed = ignored -> {
            opened.incrementAndGet();
            if (offline) {
                throw new IOException("Temporary storage unavailable");
            }
            return Optional.empty();
        };

        var replay = new Request(first.invocation(), first.chunk(), first.configuration(), first.deadline());
        assertThat(adapter(AT_1209, removed, budget).transcribe(replay)).isEqualTo(original);
        assertThat(opened).hasValue(1);
        assertThat(budget.permitted).containsExactly(first);
        assertThat(budget.claims).containsExactly(first);
        assertThat(calls).hasValue(1);
    }

    @Test
    void replayRequiresCurrentAuthorityAndTheCompleteOriginalRequest() throws IOException {
        start(exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, SUCCESS);
        });
        var budget = new RecordingBudget();
        var adapter = adapter(AT_1209, source, budget);
        Request first = request(1);
        Result success = adapter.transcribe(first);
        assertThat(success.outcome()).isInstanceOf(ProviderTranscript.class);
        budget.record(first, success);
        var refused = new Result(first.invocation(), NOT_DISPATCHED, Failure.PERMANENT_FAILURE);
        for (Request conflict : List.of(
                new Request(first.invocation(), request(1).chunk(), CONFIGURATION, DEADLINE),
                new Request(first.invocation(), first.chunk(), new ConfigurationRef(CONFIGURATION.id(), 2), DEADLINE),
                new Request(first.invocation(), first.chunk(), CONFIGURATION, DEADLINE.plusSeconds(1)))) {
            assertThat(adapter.transcribe(conflict)).isEqualTo(refused);
        }
        budget.authorized = false;
        assertThat(adapter.transcribe(first)).isEqualTo(refused);
        assertThat(opened).hasValue(1);
        assertThat(budget.claims).containsExactly(first);
        assertThat(calls).hasValue(1);
    }

    @Test
    void lookupFailureOrAnIdOnlyMatchCannotDiscloseSavedTextOrAuthorizeAnotherDispatch() throws IOException {
        start(exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, SUCCESS);
        });
        Request first = request(1);
        Result success = adapter(AT_1209, source, grant).transcribe(first);
        assertThat(success.outcome()).isInstanceOf(ProviderTranscript.class);

        var byIdOnly = authority(ignored -> Optional.of(new Withheld(first, success)), grant::claim);
        var changed = new Request(first.invocation(), request(1).chunk(), CONFIGURATION, DEADLINE);
        assertThat(adapter(AT_1209, source, byIdOnly).transcribe(changed))
                .isEqualTo(new Result(first.invocation(), NOT_DISPATCHED, Failure.PERMANENT_FAILURE));
        var unavailable = authority(ignored -> {
            throw new IllegalStateException("private stage details");
        }, grant::claim);
        assertThat(adapter(AT_1209, source, unavailable).transcribe(first))
                .isEqualTo(new Result(first.invocation(), NOT_DISPATCHED, Failure.TEMPORARY_FAILURE));
        assertThat(opened).hasValue(1);
        assertThat(claims).containsExactly(first);
        assertThat(calls).hasValue(1);
    }

    @Test
    void claimRechecksForCompletionBetweenLookupAndDispatch() throws IOException {
        start(exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, SUCCESS);
        });
        var budget = new RecordingBudget();
        var winner = adapter(AT_1209, source, budget);
        Request request = request(1);
        PreparedAudioSource delayed = input -> {
            Result success = winner.transcribe(input);
            assertThat(success.outcome()).isInstanceOf(ProviderTranscript.class);
            budget.record(input, success);
            return source.open(input);
        };

        Result observed = adapter(AT_1209, delayed, budget).transcribe(request);
        assertThat(observed).isEqualTo(budget.outcomes.get(request));
        assertThat(budget.claims).containsExactly(request, request);
        assertThat(budget.permitted).containsExactly(request);
        assertThat(calls).hasValue(1);
    }

    private enum PreparationExit {
        MISSING, IO_FAILURE, WRONG_REVISION, TRUNCATED, INVALID_SOURCE, EXPIRED, INTERRUPTED, REVOKED
    }

    @ParameterizedTest
    @EnumSource(PreparationExit.class)
    void failedPreparationRechecksTheOtherWorkersResultWithoutClaiming(PreparationExit exit) throws Exception {
        var received = new AtomicInteger();
        start(exchange -> {
            received.set(exchange.getRequestBody().readAllBytes().length);
            // Response headers prove dispatch even when the winner cannot recover a transcript.
            respond(exchange, 200, exit == PreparationExit.IO_FAILURE ? INCOMPLETE_TRANSCRIPT : SUCCESS);
        });
        var budget = new RecordingBudget();
        Request first = request(1);
        var reading = new CountDownLatch(1);
        var saved = new CountDownLatch(1);
        var current = new AtomicReference<>(AT_1209.instant());
        var clock = org.mockito.Mockito.mock(Clock.class);
        org.mockito.Mockito.when(clock.instant()).thenAnswer(ignored -> current.get());
        PreparedAudioSource delayed = input -> {
            reading.countDown();
            try {
                assertThat(saved.await(10, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
            return switch (exit) {
                case MISSING, REVOKED -> Optional.empty();
                case IO_FAILURE -> throw new IOException("Temporary storage unavailable");
                case WRONG_REVISION -> prepared(request(1).chunk(), AUDIO);
                case TRUNCATED -> prepared(input.chunk(), new byte[1]);
                case INVALID_SOURCE -> throw new IllegalStateException("Invalid prepared audio");
                case EXPIRED -> source.open(input);
                case INTERRUPTED -> {
                    Thread.currentThread().interrupt();
                    yield source.open(input);
                }
            };
        };
        var worker = adapter(clock, delayed, budget);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var pending = executor.submit(() -> worker.transcribe(first));
            assertThat(reading.await(4, TimeUnit.SECONDS)).isTrue();
            Result winner = adapter(AT_1209, source, budget).transcribe(first);
            assertThat(received.get()).isGreaterThan(AUDIO.length);
            assertThat(winner).isEqualTo(new Result(first.invocation(), DISPATCHED,
                    exit == PreparationExit.IO_FAILURE ? UnknownAcceptance.INSTANCE
                            : new ProviderTranscript("A synthetic lecture about the Moon.")));
            budget.record(first, winner);
            if (exit == PreparationExit.EXPIRED) {
                current.set(DEADLINE);
            }
            if (exit == PreparationExit.REVOKED) {
                budget.authorized = false;
            }
            saved.countDown();

            Result expected = exit == PreparationExit.REVOKED
                    ? new Result(first.invocation(), NOT_DISPATCHED, Failure.PERMANENT_FAILURE) : winner;
            assertThat(pending.get(4, TimeUnit.SECONDS)).isEqualTo(expected);
            assertThat(budget.claims).containsExactly(first);
            assertThat(budget.permitted).containsExactly(first);
            assertThat(calls).hasValue(1);
        } finally {
            saved.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void unresolvedUploadBlocksEveryChunkOfTheRecordingUntilReconciled(boolean resultSaved) throws IOException {
        start(exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, calls.get() == 1 ? INCOMPLETE_TRANSCRIPT : SUCCESS);
        });
        var budget = new RecordingBudget();
        var adapter = adapter(AT_1209, source, budget);
        Request first = request(1);
        Result uncertain = adapter.transcribe(first);
        assertThat(uncertain).isEqualTo(new Result(first.invocation(), DISPATCHED, UnknownAcceptance.INSTANCE));
        if (resultSaved) {
            budget.record(first, uncertain);
        } else {
            // The worker stopped after sending the body but before recording any outcome.
            assertThat(budget.outcomes).doesNotContainKey(first);
        }

        var restarted = adapter(AT_1209, source, budget);
        Request replay = new Request(first.invocation(), first.chunk(), first.configuration(), first.deadline());
        Request conflict = new Request(first.invocation(), request(1).chunk(), CONFIGURATION, DEADLINE);
        var refused = new Result(first.invocation(), NOT_DISPATCHED, Failure.PERMANENT_FAILURE);
        assertThat(restarted.transcribe(conflict)).isEqualTo(refused);
        budget.authorized = false;
        assertThat(restarted.transcribe(replay)).isEqualTo(refused);
        budget.authorized = true;
        Result recovered = restarted.transcribe(replay);
        assertThat(opened).hasValue(1);
        assertThat(budget.claims).containsExactly(first);

        Request sameChunk = new Request(invocation(), first.chunk(), CONFIGURATION, DEADLINE);
        Request second = request(2);
        assertThat(restarted.transcribe(sameChunk).dispatchState()).isEqualTo(NOT_DISPATCHED);
        assertThat(restarted.transcribe(second).dispatchState()).isEqualTo(NOT_DISPATCHED);
        assertThat(calls).hasValue(1);

        // Persisting the replay must preserve uncertainty until reconciliation.
        budget.record(replay, recovered);
        Result stillBlocked = restarted.transcribe(second);
        assertThat(calls).hasValue(1);
        assertThat(stillBlocked.dispatchState()).isEqualTo(NOT_DISPATCHED);
        assertThat(recovered).isEqualTo(new Result(first.invocation(),
                resultSaved ? DISPATCHED : UNKNOWN, UnknownAcceptance.INSTANCE));
        assertThat(restarted.transcribe(first)).isEqualTo(recovered);
        assertThat(budget.permitted).containsExactly(first);

        AudioChunk otherAudio = new AudioChunk(UUID.randomUUID(), 1, UUID.randomUUID(), AUDIO.length, Duration.ofSeconds(1));
        Request independent = new Request(new Invocation(CONTRACT_VERSION, UUID.randomUUID(), UUID.randomUUID()),
                otherAudio, CONFIGURATION, DEADLINE);
        assertThat(adapter.transcribe(independent).outcome()).isInstanceOf(ProviderTranscript.class);
        assertThat(calls).hasValue(2);

        var reconciled = new Result(first.invocation(), DISPATCHED, new ProviderTranscript("Reconciled text"));
        budget.record(first, reconciled);
        assertThat(restarted.transcribe(replay)).isEqualTo(reconciled);
        Request resumed = new Request(invocation(), second.chunk(), CONFIGURATION, DEADLINE);
        assertThat(adapter.transcribe(resumed)).isEqualTo(new Result(resumed.invocation(), DISPATCHED,
                new ProviderTranscript("A synthetic lecture about the Moon.")));
        assertThat(budget.permitted).containsExactly(first, independent, resumed);
        assertThat(calls).hasValue(3);
    }

    @Test
    void refusedOrUnavailableStageCannotSendAudioOrReturnEvidenceForAnotherInvocation() throws IOException {
        start(exchange -> respond(exchange, 200, SUCCESS));
        Request request = request(1);
        var cancelled = new Result(request.invocation(), NOT_DISPATCHED, Failure.CANCELLED_BEFORE_DISPATCH);
        assertThat(adapter(AT_1209, source, fresh(input -> new Withheld(input, cancelled))).transcribe(request))
                .isEqualTo(cancelled);
        var foreign = new Result(invocation(), DISPATCHED, new ProviderTranscript("Another recording"));
        assertThat(adapter(AT_1209, source, fresh(input -> new Withheld(input, foreign))).transcribe(request))
                .isEqualTo(new Result(request.invocation(), NOT_DISPATCHED, Failure.PERMANENT_FAILURE));
        var unavailable = new Result(request.invocation(), NOT_DISPATCHED, Failure.TEMPORARY_FAILURE);
        assertThat(adapter(AT_1209, source, fresh(ignored -> {
            throw new IllegalStateException("private stage details");
        })).transcribe(request)).isEqualTo(unavailable);
        assertThat(adapter(AT_1209, ignored -> {
            throw new IOException("private storage details");
        }, grant).transcribe(request)).isEqualTo(unavailable);
        assertThat(claims).isEmpty();
        assertThat(calls).hasValue(0);
    }

    @ParameterizedTest
    @MethodSource("responses")
    void preservesKnownRejectionsAndUncertainOutcomesWithoutLeakingProviderDetails(
            int status, String payload, Outcome expected) throws IOException {
        start(exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Location", "/redirected");
            respond(exchange, status, payload);
        });
        Request request = request(1);
        Result result = adapter(AT_1209, source, grant).transcribe(request);

        assertThat(result).isEqualTo(new Result(request.invocation(), DISPATCHED, expected));
        assertThat(result.toString()).doesNotContain("private-provider-diagnostic");
        assertThat(calls).hasValue(1);
    }

    private static Stream<Arguments> responses() {
        return Stream.of(
                Arguments.of(200, "{\"text\":\"\"}", new ProviderTranscript("")),
                Arguments.of(200, "{\"text\":\"lecture\",\"model\":\"actual\"}",
                        new ProviderTranscript("lecture", new ProviderProvenance("actual", null))),
                Arguments.of(200, "{\"text\":1}", UnknownAcceptance.INSTANCE),
                Arguments.of(200, "{\"text\":\"x\",\"text\":\"y\"}", UnknownAcceptance.INSTANCE),
                Arguments.of(200, INCOMPLETE_TRANSCRIPT, UnknownAcceptance.INSTANCE),
                Arguments.of(307, "", Failure.PERMANENT_FAILURE),
                Arguments.of(400, "private-provider-diagnostic", Failure.INVALID_INPUT),
                Arguments.of(401, "private-provider-diagnostic", Failure.PERMANENT_FAILURE),
                Arguments.of(408, "private-provider-diagnostic", UnknownAcceptance.INSTANCE),
                Arguments.of(429, INSUFFICIENT_QUOTA, Failure.PERMANENT_FAILURE),
                Arguments.of(429, "{\"error\":{\"code\":\"slow_down\"}}", Failure.TEMPORARY_FAILURE),
                Arguments.of(503, "{\"error\":{\"code\":\"server_is_overloaded\"}}", Failure.TEMPORARY_FAILURE),
                Arguments.of(502, "private-provider-diagnostic", UnknownAcceptance.INSTANCE));
    }

    @Test
    void rejectsTransactionBeforeAccessingAudioOrTheProvider() throws IOException {
        start(exchange -> respond(exchange, 200, SUCCESS));
        var adapter = adapter(AT_1209, source, grant);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThatIllegalStateException().isThrownBy(() -> adapter.transcribe(request(1)))
                    .withMessageContaining("outside a transaction");
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        assertThat(opened).hasValue(0);
        assertThat(claims).isEmpty();
        assertThat(calls).hasValue(0);
    }

    @Test
    void refusedConnectionBeforeUploadIsATemporaryFailureWithNoDispatch() throws IOException {
        // Reserve the port without listening so another process cannot take it between bind and connect.
        try (var reserved = new Socket()) {
            reserved.bind(new InetSocketAddress("127.0.0.1", 0));
            endpoint = URI.create("http://127.0.0.1:" + reserved.getLocalPort() + PATH);
            Request request = request(1);
            Result result = adapter(AT_1209, source, grant).transcribe(request);

            assertThat(result).isEqualTo(new Result(request.invocation(), NOT_DISPATCHED, Failure.TEMPORARY_FAILURE));
            assertThat(opened).hasValue(1);
            assertThat(claims).containsExactly(request);
        }
    }

    @Test
    void originalDeadlineAppliesAfterReconstructionAndWhilePreparingOrClaiming() throws IOException {
        start(exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, SUCCESS);
        });
        Request first = request(1);
        assertThat(adapter(AT_1209, source, grant).transcribe(first).outcome()).isInstanceOf(ProviderTranscript.class);
        Request next = request(2);
        Result expired = new Result(next.invocation(), NOT_DISPATCHED, Failure.DEADLINE_BEFORE_DISPATCH);
        for (var instant : List.of(DEADLINE, DEADLINE.plusNanos(1))) {
            assertThat(adapter(Clock.fixed(instant, ZoneOffset.UTC), source, grant).transcribe(next)).isEqualTo(expired);
        }
        assertThat(opened).hasValue(1);
        var clock = org.mockito.Mockito.mock(Clock.class);
        var current = new AtomicReference<>(AT_1209.instant());
        org.mockito.Mockito.when(clock.instant()).thenAnswer(ignored -> current.get());
        assertThat(adapter(clock, request -> {
            current.set(DEADLINE);
            return source.open(request);
        }, grant).transcribe(next)).isEqualTo(expired);
        assertThat(claims).containsExactly(first);
        current.set(AT_1209.instant());
        assertThat(adapter(clock, source, fresh(request -> {
            current.set(DEADLINE);
            return grant.claim(request);
        })).transcribe(next)).isEqualTo(expired);
        assertThat(claims).containsExactly(first, next);
        assertThat(calls).hasValue(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void timeoutBeforeHeadersOrMidBodyRetainsUncertaintyAndStopsAdditionalDispatch(boolean headersSent)
            throws Exception {
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        start(exchange -> {
            exchange.getRequestBody().readAllBytes();
            if (headersSent) {
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write("{".getBytes(US_ASCII));
                exchange.getResponseBody().flush();
            }
            reached.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        var executor = Executors.newSingleThreadExecutor();
        var budget = new RecordingBudget();
        var clock = Clock.fixed(DEADLINE.minusMillis(900), ZoneOffset.UTC);
        var adapter = adapter(clock, source, budget);
        Request request = request(1);
        try {
            var result = executor.submit(() -> adapter.transcribe(request));
            assertThat(reached.await(4, TimeUnit.SECONDS)).isTrue();
            Result uncertain = result.get(4, TimeUnit.SECONDS);
            if (headersSent) {
                assertThat(uncertain).isEqualTo(new Result(request.invocation(), DISPATCHED, UnknownAcceptance.INSTANCE));
            } else {
                assertUnacknowledgedUpload(request, uncertain);
            }
            budget.record(request, uncertain);
            assertThat(adapter.transcribe(request)).isEqualTo(uncertain);
            Request next = new Request(invocation(), request.chunk(), CONFIGURATION, DEADLINE);
            assertThat(adapter.transcribe(next).dispatchState()).isEqualTo(NOT_DISPATCHED);
            assertThat(budget.permitted).containsExactly(request);
            assertThat(calls).hasValue(1);
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void missingStageCollaboratorsFailClosedInTheApplicationContext() {
        new ApplicationContextRunner()
                .withBean(Clock.class, () -> AT_1209)
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .withBean(SimpleMeterRegistry.class, () -> metrics)
                .withPropertyValues("spring.ai.openai.api-key=synthetic")
                .withUserConfiguration(OpenAiTranscriptionConfiguration.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(MediaTranscriptionService.class);
                    assertThat(context).doesNotHaveBean(TranscriptionTransport.class);
                    Request request = request(1);
                    assertThat(context.getBean(MediaTranscriptionService.class).transcribe(request))
                            .isEqualTo(new Result(request.invocation(), NOT_DISPATCHED, Failure.PERMANENT_FAILURE));
                });
    }

    private MediaTranscriptionService adapter(Clock clock, PreparedAudioSource audio,
                                               TranscriptionDispatchAuthority authority) {
        var transport = new OpenAiTranscriptionTransport("synthetic", clock, new ObjectMapper(), endpoint);
        return new DefaultMediaTranscriptionService(Optional.of(audio), Optional.of(authority), transport, clock, metrics);
    }

    private void start(HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + PATH);
        server.createContext("/", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                handler.handle(exchange);
            }
        });
        server.start();
    }

    private static void respond(HttpExchange exchange, int status, String payload) throws IOException {
        byte[] response = payload.getBytes(UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, response.length);
        exchange.getResponseBody().write(response);
    }

    private Request request(int ordinal) {
        var chunk = new AudioChunk(recording, ordinal, UUID.randomUUID(), AUDIO.length, Duration.ofSeconds(1));
        return new Request(invocation(), chunk, CONFIGURATION, DEADLINE);
    }

    private Request sizedRequest(long bytes) {
        var chunk = new AudioChunk(recording, 1, UUID.randomUUID(), bytes, Duration.ofMillis((bytes - 44) / 8));
        return new Request(invocation(), chunk, CONFIGURATION, DEADLINE);
    }

    private Invocation invocation() {
        return new Invocation(CONTRACT_VERSION, stage, UUID.randomUUID());
    }

    private static Optional<PreparedAudio> prepared(AudioChunk chunk, byte[] audio) {
        return Optional.of(new PreparedAudio(chunk, Format.WAV, new ByteArrayInputStream(audio)));
    }

    private static byte[] wave(int samples) {
        var buffer = ByteBuffer.allocate(44 + samples).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put("RIFF".getBytes(US_ASCII)).putInt(36 + samples).put("WAVEfmt ".getBytes(US_ASCII));
        buffer.putInt(16).putShort((short) 1).putShort((short) 1).putInt(8_000).putInt(8_000);
        buffer.putShort((short) 1).putShort((short) 8).put("data".getBytes(US_ASCII)).putInt(samples);
        return buffer.array();
    }

    private static TranscriptionDispatchAuthority fresh(Function<Request, Decision> claim) {
        return authority(ignored -> Optional.empty(), claim);
    }

    private static TranscriptionDispatchAuthority authority(Function<Request, Optional<Withheld>> lookup,
                                                            Function<Request, Decision> claim) {
        return new TranscriptionDispatchAuthority() {
            @Override
            public Optional<Withheld> lookup(Request request) {
                return lookup.apply(request);
            }

            @Override
            public Decision claim(Request request) {
                return claim.apply(request);
            }
        };
    }

    /** The test stage observes real results before deciding whether to grant another physical call. */
    private static final class RecordingBudget implements TranscriptionDispatchAuthority {
        private final List<Request> claims = new ArrayList<>();
        private final List<Request> permitted = new ArrayList<>();
        private final Map<Request, Result> outcomes = new HashMap<>();
        private final Set<UUID> extraUsed = new HashSet<>();
        private boolean authorized = true;

        @Override
        public Optional<Withheld> lookup(Request request) {
            if (!authorized) {
                return Optional.of(refuse(request));
            }
            if (outcomes.containsKey(request)) {
                return Optional.of(new Withheld(request, outcomes.get(request)));
            }
            if (permitted.contains(request)) {
                // The permit survived the worker, but there is no evidence of whether it sent the audio.
                var unresolved = new Result(request.invocation(), UNKNOWN, UnknownAcceptance.INSTANCE);
                return Optional.of(new Withheld(request, unresolved));
            }
            if (permitted.stream().anyMatch(prior -> prior.invocation().equals(request.invocation()))) {
                return Optional.of(refuse(request));
            }
            return Optional.empty();
        }

        @Override
        public Decision claim(Request request) {
            claims.add(request);
            var known = lookup(request);
            if (known.isPresent()) {
                return known.get();
            }
            UUID recording = request.chunk().recordingId();
            if (permitted.stream().anyMatch(call ->
                    call.chunk().recordingId().equals(recording) && unresolved(call))) {
                return refuse(request);
            }
            var prior = permitted.stream().filter(call -> sameSegment(call, request)).findFirst();
            if (prior.isPresent()) {
                Result original = outcomes.get(prior.get());
                if (original == null || original.outcome() != Failure.TEMPORARY_FAILURE || extraUsed.contains(recording)) {
                    return refuse(request);
                }
                extraUsed.add(recording);
            }
            permitted.add(request);
            return Permit.GRANTED;
        }

        private static boolean sameSegment(Request first, Request next) {
            return first.chunk().recordingId().equals(next.chunk().recordingId())
                    && first.invocation().stageId().equals(next.invocation().stageId())
                    && first.chunk().ordinal() == next.chunk().ordinal();
        }

        private boolean unresolved(Request call) {
            Result result = outcomes.get(call);
            return result == null || result.outcome() == UnknownAcceptance.INSTANCE;
        }

        private Withheld refuse(Request request) {
            return new Withheld(request, new Result(request.invocation(), NOT_DISPATCHED, Failure.PERMANENT_FAILURE));
        }

        void record(Request request, Result result) {
            assertThat(result.invocation()).isEqualTo(request.invocation());
            outcomes.put(request, result);
        }
    }
}
