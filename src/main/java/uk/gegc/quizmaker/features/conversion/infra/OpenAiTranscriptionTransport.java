package uk.gegc.quizmaker.features.conversion.infra;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.StreamingHttpOutputMessage;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Failure;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Outcome;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.ProviderProvenance;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.ProviderTranscript;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Request;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Result;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.UnknownAcceptance;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.application.TranscriptionTransport;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.DispatchState.DISPATCHED;
import static uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.DispatchState.NOT_DISPATCHED;
import static uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.DispatchState.UNKNOWN;
import static uk.gegc.quizmaker.features.conversion.infra.OpenAiTranscriptionConfiguration.CONFIGURATION;
import static uk.gegc.quizmaker.features.conversion.infra.OpenAiTranscriptionConfiguration.MAX_FILE_BYTES;

final class OpenAiTranscriptionTransport implements TranscriptionTransport {
    private static final int MAX_ERROR_BYTES = 16 * 1024;
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    private final String apiKey;
    private final URI endpoint;
    private final Clock clock;
    private final ObjectReader json;

    OpenAiTranscriptionTransport(String apiKey, Clock clock, ObjectMapper mapper, URI endpoint) {
        this.apiKey = apiKey;
        this.endpoint = endpoint;
        this.clock = clock;
        this.json = mapper.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @Override
    public boolean configured() {
        return apiKey != null && !apiKey.isBlank();
    }

    @Override
    public boolean supports(Request request) {
        return CONFIGURATION.equals(request.configuration()) && request.chunk().encodedBytes() <= MAX_FILE_BYTES;
    }

    @Override
    public Result send(Request request, Format format, byte[] bytes) {
        var invocation = request.invocation();
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Transcription transport requires a caller outside a transaction");
        }
        if (Thread.currentThread().isInterrupted()) {
            return new Result(invocation, NOT_DISPATCHED, Failure.CANCELLED_BEFORE_DISPATCH);
        }
        var handedOff = new AtomicBoolean();
        var multipart = multipart(format, bytes, handedOff);
        Duration remaining = Duration.between(clock.instant(), request.deadline());
        if (remaining.isNegative() || remaining.isZero()) {
            return new Result(invocation, NOT_DISPATCHED, Failure.DEADLINE_BEFORE_DISPATCH);
        }

        ClientHttpRequest http;
        try {
            // Keep timeout state local to this call. Spring cancels the exchange even mid-response.
            var factory = new JdkClientHttpRequestFactory(CLIENT);
            factory.setReadTimeout(remaining);
            http = factory.createRequest(endpoint, HttpMethod.POST);
            http.getHeaders().setBearerAuth(apiKey);
            http.getHeaders().set(HttpHeaders.CONTENT_TYPE, "multipart/form-data; boundary=" + multipart.boundary());
            http.getHeaders().setContentLength(multipart.length());
            ((StreamingHttpOutputMessage) http).setBody(multipart.body());
        } catch (IOException | RuntimeException invalid) {
            return new Result(invocation, NOT_DISPATCHED, Failure.PERMANENT_FAILURE);
        }

        if (!clock.instant().isBefore(request.deadline())) {
            return new Result(invocation, NOT_DISPATCHED, Failure.DEADLINE_BEFORE_DISPATCH);
        }
        ClientHttpResponse response;
        try {
            response = http.execute();
        } catch (ConnectException | UnknownHostException | HttpConnectTimeoutException unavailable) {
            return handedOff.get() ? new Result(invocation, DISPATCHED, UnknownAcceptance.INSTANCE)
                    : new Result(invocation, NOT_DISPATCHED, Failure.TEMPORARY_FAILURE);
        } catch (IOException | RuntimeException uncertain) {
            return new Result(invocation, handedOff.get() ? DISPATCHED : UNKNOWN, UnknownAcceptance.INSTANCE);
        }
        try (response; InputStream body = response.getBody()) {
            return new Result(invocation, DISPATCHED, outcome(response, body));
        } catch (IOException | RuntimeException unreadable) {
            // Response headers prove dispatch. Losing the body cannot authorize a paid retry.
            return new Result(invocation, DISPATCHED, UnknownAcceptance.INSTANCE);
        }
    }

    private record Multipart(String boundary, int length, StreamingHttpOutputMessage.Body body) { }

    private static Multipart multipart(Format format, byte[] bytes, AtomicBoolean handedOff) {
        String boundary = UUID.randomUUID().toString();
        String extension = format.name().toLowerCase(Locale.ROOT);
        String mediaType = switch (format) {
            case MP3 -> "audio/mpeg";
            case M4A, MP4 -> "audio/mp4";
            case WAV -> "audio/wav";
            case WEBM -> "audio/webm";
        };
        byte[] start = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n"
                + "gpt-transcribe\r\n--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"audio." + extension + "\"\r\n"
                + "Content-Type: " + mediaType + "\r\n\r\n").getBytes(US_ASCII);
        byte[] end = ("\r\n--" + boundary + "--\r\n").getBytes(US_ASCII);
        return new Multipart(boundary, start.length + bytes.length + end.length, out -> {
            out.write(start);
            out.write(bytes);
            out.write(end);
            out.flush();
            // The entire body reached the HTTP transport. Remote acceptance still needs a response.
            handedOff.set(true);
        });
    }

    private Outcome outcome(ClientHttpResponse response, InputStream body) throws IOException {
        int status = response.getStatusCode().value();
        if (status == 200) {
            byte[] payload = body.readNBytes(MAX_FILE_BYTES + 1);
            if (payload.length > MAX_FILE_BYTES) {
                return UnknownAcceptance.INSTANCE;
            }
            JsonNode result = json.readTree(payload);
            String text = result.path("text").textValue();
            if (text == null || (result.hasNonNull("model") && !result.get("model").isTextual())) {
                return UnknownAcceptance.INSTANCE;
            }
            String model = result.path("model").textValue();
            String requestId = response.getHeaders().getFirst("x-request-id");
            ProviderProvenance provenance = model == null && requestId == null
                    ? null : new ProviderProvenance(model, requestId);
            return new ProviderTranscript(text, provenance);
        }
        if (status == 429 || status == 503) {
            byte[] payload = body.readNBytes(MAX_ERROR_BYTES + 1);
            if (payload.length > MAX_ERROR_BYTES) {
                return UnknownAcceptance.INSTANCE;
            }
            JsonNode error = json.readTree(payload).path("error");
            String code = error.path("code").asText("");
            if (status == 429) {
                return switch (code) {
                    case "rate_limit_exceeded", "slow_down" -> Failure.TEMPORARY_FAILURE;
                    default -> Failure.PERMANENT_FAILURE;
                };
            }
            return "server_is_overloaded".equals(code) ? Failure.TEMPORARY_FAILURE : UnknownAcceptance.INSTANCE;
        }
        return switch (status) {
            case 400, 413, 415, 422 -> Failure.INVALID_INPUT;
            case 408 -> UnknownAcceptance.INSTANCE;
            default -> status >= 300 && status < 500 ? Failure.PERMANENT_FAILURE : UnknownAcceptance.INSTANCE;
        };
    }
}
