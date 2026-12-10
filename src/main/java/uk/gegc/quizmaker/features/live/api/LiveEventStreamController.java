package uk.gegc.quizmaker.features.live.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.WebAsyncUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import uk.gegc.quizmaker.features.live.application.LiveEventSubscription;
import uk.gegc.quizmaker.features.live.application.LiveEventTransport;
import uk.gegc.quizmaker.features.live.application.LiveResumeService;
import uk.gegc.quizmaker.features.live.config.LiveJoinProperties;

import java.io.IOException;
import java.util.UUID;
import java.util.function.Function;

import static uk.gegc.quizmaker.features.live.api.LiveAdmissionController.GRANT_HEADER;
import static uk.gegc.quizmaker.features.live.api.LiveAdmissionController.PREFIX;

@RestController
@Tag(name = "Live Quiz")
@ConditionalOnProperty(name = {LiveEventSubscription.ENABLED, LiveJoinProperties.ENABLED,
        LiveResumeService.HTTP_ENABLED, "quizmaker.live.outbox.enabled"}, havingValue = "true")
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "200", description = "SSE stream. Each ROUND_STATE_CHANGED frame carries one JSON LiveStreamEvent. Comments mark readiness and keep the connection alive.",
        content = @Content(mediaType = MediaType.TEXT_EVENT_STREAM_VALUE, schema = @Schema(implementation = LiveEventStreamController.LiveStreamEvent.class),
                examples = @ExampleObject(value = """
                        id: 2c427de8-f844-42aa-95c5-a9e20dbce458
                        event: ROUND_STATE_CHANGED
                        data: {"eventId":"2c427de8-f844-42aa-95c5-a9e20dbce458","sequence":2,"formatVersion":1,"type":"ROUND_STATE_CHANGED"}

                        """)))
@ApiResponse(responseCode = "400", description = "Invalid resource identifier",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = LiveResumeController.LiveResumeProblem.class)))
@ApiResponse(responseCode = "401", description = "Authentication required",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = LiveResumeController.LiveResumeProblem.class)))
@ApiResponse(responseCode = "404", description = "Session or current access unavailable",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = LiveResumeController.LiveResumeProblem.class)))
@ApiResponse(responseCode = "503", description = "Live authority temporarily unavailable",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = LiveResumeController.LiveResumeProblem.class)))
public class LiveEventStreamController {
    public static final String PARTICIPANT = PREFIX + "/{sessionId}/events";
    public static final String HOST = PREFIX + "/{sessionId}/host/{quizId}/events";
    private static final String OPEN_STREAM = LiveEventStreamController.class.getName() + ".openStream";
    private static final String RECOVERY = " Online only. After connecting and after a gap or disconnect, use the corresponding HTTP snapshot or resume operation for authoritative state. The stream does not replay history. An expired login, loss of access or an unavailable stream may end the connection.";
    private final LiveEventSubscription subscriptions;

    public LiveEventStreamController(LiveEventSubscription subscriptions) {
        this.subscriptions = subscriptions;
    }

    @GetMapping(path = PARTICIPANT, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(operationId = "streamLiveParticipantEvents", summary = "Subscribe to current individual Live round notifications",
            description = "Requires the authenticated account's active membership and original current Live join grant for this exact session. Access is checked again before delivery." + RECOVERY,
            parameters = @Parameter(name = GRANT_HEADER, in = ParameterIn.HEADER, required = true,
                    description = "Original Live membership grant", schema = @Schema(type = "string", minLength = 43, maxLength = 43)))
    public ResponseEntity<SseEmitter> participant(@PathVariable UUID sessionId, HttpServletRequest request) {
        return open(request, sink ->
                subscriptions.participant(sessionId, accessToken(request), LiveRequestPrivacy.grant(request), sink));
    }

    @GetMapping(path = HOST, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(operationId = "streamLiveHostEvents", summary = "Subscribe to hosted individual Live round notifications",
            description = "Requires the recorded host, current quiz ownership and QUIZ_UPDATE throughout the subscription." + RECOVERY)
    public ResponseEntity<SseEmitter> host(@PathVariable UUID sessionId, @PathVariable UUID quizId,
                                            HttpServletRequest request) {
        return open(request, sink -> subscriptions.host(quizId, sessionId, accessToken(request), sink));
    }

    private static String accessToken(HttpServletRequest request) {
        var authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        return authorization != null && authorization.startsWith("Bearer ") ? authorization.substring(7) : null;
    }

    public static boolean isCompletionDispatch(HttpServletRequest request) {
        // MVC redispatches the completed response without rerunning the controller.
        return request.getDispatcherType() == DispatcherType.ASYNC
                && ("GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod()))
                && request.getRequestURI().equals(request.getAttribute(OPEN_STREAM))
                && WebAsyncUtils.getAsyncManager(request).hasConcurrentResult();
    }

    private static ResponseEntity<SseEmitter> open(HttpServletRequest request,
                                                   Function<LiveEventSubscription.Sink, Runnable> subscribe) {
        // Heartbeats verify current access and detect closed sockets on idle rounds.
        var emitter = new SseEmitter(0L);
        var detach = subscribe.apply(new StreamSink(emitter));
        emitter.onCompletion(detach);
        emitter.onTimeout(detach);
        emitter.onError(failure -> detach.run());
        request.setAttribute(OPEN_STREAM, request.getRequestURI());
        return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM)
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header("X-Accel-Buffering", "no")
                .body(emitter);
    }

    private record StreamSink(SseEmitter emitter) implements LiveEventSubscription.Sink {
        @Override public void ready() { send(SseEmitter.event().comment("ready")); }
        @Override public void keepAlive() { send(SseEmitter.event().comment("keep-alive")); }

        @Override
        public void event(LiveEventTransport.Event event) {
            send(SseEmitter.event().id(event.eventId().toString()).name(event.type().name())
                    .data(new LiveStreamEvent(event.eventId(), event.sequence(), event.formatVersion(), event.type()),
                            MediaType.APPLICATION_JSON));
        }

        @Override public void close() { emitter.complete(); }

        private void send(SseEmitter.SseEventBuilder frame) {
            try {
                emitter.send(frame);
            } catch (IOException failure) {
                throw new IllegalStateException("Live stream write did not complete");
            }
        }
    }

    public record LiveStreamEvent(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID eventId,
                                  @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "2") long sequence,
                                  @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "1", maximum = "1") int formatVersion,
                                  @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LiveEventTransport.Type type) {
        @Override public String toString() { return "LiveStreamEvent[" + type + "]"; }
    }
}
