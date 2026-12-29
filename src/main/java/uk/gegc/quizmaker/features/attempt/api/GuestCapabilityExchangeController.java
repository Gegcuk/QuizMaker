package uk.gegc.quizmaker.features.attempt.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityExchange;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityExchange.Rejected;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityExchange.Transport;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Family;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Resource;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;
import uk.gegc.quizmaker.shared.util.TrustedProxyUtil;

@RestController
@ConditionalOnProperty(name = GuestCapabilityExchangeController.ENABLED, havingValue = "true")
public class GuestCapabilityExchangeController {
    public static final String PATH = "/api/v2/attempts/guest-capabilities/exchange";
    public static final String ENABLED = "quizmaker.attempts.guest-exchange-enabled";
    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    public static final String ACCESS_HEADER = "X-Guest-Access";
    public static final String ACCESS_COOKIE = "__Secure-quizmaker-guest-start";
    private static final String PROBLEM = MediaType.APPLICATION_PROBLEM_JSON_VALUE;
    private final GuestCapabilityExchange exchange;
    private final TrustedProxyUtil proxies;
    private final Clock clock;

    public GuestCapabilityExchangeController(GuestCapabilityExchange exchange, TrustedProxyUtil proxies, Clock clock) {
        this.exchange = exchange;
        this.proxies = proxies;
        this.clock = clock;
    }

    @PostMapping(value = PATH, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "exchangeGuestCapability", summary = "Exchange a guest invitation online",
            description = """
                    Present an invitation and its exact quiz/revision or assignment/publication context.
                    Use WEB for a resource-scoped Secure, HttpOnly, SameSite=Lax cookie. Use NATIVE for
                    a credential to keep in platform secure storage and present as X-Guest-Access to a
                    compatible guest start operation. Use an anonymous request without an Authorization
                    or X-Guest-Access header. The resulting credential grants START only.
                    The exchange creates neither an attempt nor assignment membership.
                    After a lost response, retry with the same key and body while the original grant
                    remains valid. Use separate keys for separate guests on shared invitations.
                    The two rolling 60-second allowances count requests per trusted IP and per
                    invitation fingerprint. A retry is subject to both allowances. No rate exemptions.
                    Compatible guest start and legacy-link adaptation are separate operations.
                    """)
    @Parameter(name = IDEMPOTENCY_KEY, in = ParameterIn.HEADER, required = true,
            description = "Client-generated UUIDv4. Keep it and the original input until the exchange outcome is known.",
            schema = @Schema(type = "string", format = "uuid", example = "fb3677a4-6b6e-4956-a75d-5b51674d7ed9"))
    @ApiResponse(responseCode = "200", description = "Current START credential for this committed exchange",
            headers = @Header(name = HttpHeaders.SET_COOKIE, description = "Resource-scoped guest START cookie for WEB",
                    schema = @Schema(type = "string")),
            content = @Content(schema = @Schema(implementation = Acknowledgement.class), examples = {
                    @ExampleObject(name = "Web", value = """
                            {"transport":"WEB","expiresAt":"2026-12-29T15:00:00Z"}
                            """),
                    @ExampleObject(name = "Native", value = """
                            {"transport":"NATIVE","expiresAt":"2026-12-29T15:00:00Z",
                             "credential":"ga1.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"}
                            """)}))
    @ApiResponse(responseCode = "400", description = "Malformed request or command key",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ExchangeProblem.class)))
    @ApiResponse(responseCode = "404", description = "Invitation or requested authority unavailable",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ExchangeProblem.class)))
    @ApiResponse(responseCode = "415", description = "Exchange requires an application/json request",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ExchangeProblem.class)))
    @ApiResponse(responseCode = "429", description = "Either shared allowance is exhausted",
            headers = @Header(name = HttpHeaders.RETRY_AFTER, description = "Whole seconds until both windows permit retry",
                    schema = @Schema(type = "integer", minimum = "1")),
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ExchangeProblem.class)))
    @ApiResponse(responseCode = "503", description = "Exchange temporarily unavailable or commit outcome unknown. Retain the key and body.",
            content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ExchangeProblem.class)))
    public ResponseEntity<Acknowledgement> exchange(HttpServletRequest http,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ExchangeRequest.class),
                    examples = @ExampleObject(value = """
                            {"family":"EXAM","resourceId":"f3a904cd-a2f2-45c0-a935-f694356dbf4e",
                             "publicationId":"a34e07ad-79fd-4273-b831-cd03ad9e3d60","transport":"WEB",
                             "invitation":"ge1.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"}
                            """)))
            @Valid @RequestBody ExchangeRequest request) throws HttpMediaTypeNotSupportedException {
        var mediaType = MediaType.parseMediaType(http.getContentType());
        if (!MediaType.APPLICATION_JSON.includes(mediaType)) {
            throw new HttpMediaTypeNotSupportedException(mediaType, List.of(MediaType.APPLICATION_JSON));
        }
        var resource = new Resource(request.family(), request.resourceId(), request.publicationId());
        var conflict = http.getUserPrincipal() != null || http.getHeader(HttpHeaders.AUTHORIZATION) != null
                || http.getHeader(ACCESS_HEADER) != null;
        var result = exchange.exchange(new GuestCapabilityExchange.Command(resource, request.invitation(), exchangeId(http),
                request.transport(), proxies.getClientIp(http), conflict));
        var response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        var credential = result.credential().valueForTransport();
        if (request.transport() == Transport.WEB) {
            response.header(HttpHeaders.SET_COOKIE, cookie(resource, result.expiresAt(), credential).toString());
            credential = null;
        }
        return response.body(new Acknowledgement(request.transport(), result.expiresAt(), credential));
    }

    private ResponseCookie cookie(Resource resource, Instant expiresAt, String credential) {
        var collection = resource.family() == Family.EXAM ? "assignments" : "quizzes";
        var remaining = Duration.between(clock.instant(), expiresAt);
        // Cookie Max-Age uses whole seconds. The capability store enforces the exact expiry.
        long maxAge = Math.max(0, remaining.getSeconds() + (remaining.getNano() == 0 ? 0 : 1));
        return ResponseCookie.from(ACCESS_COOKIE, credential)
                .path("/api/v2/attempts/" + collection + "/" + resource.id())
                .secure(true).httpOnly(true).sameSite("Lax")
                .maxAge(maxAge)
                .build();
    }

    private static UUID exchangeId(HttpServletRequest http) {
        var values = http.getHeaders(IDEMPOTENCY_KEY);
        if (values.hasMoreElements()) {
            var value = values.nextElement();
            if (value.length() == 36 && !values.hasMoreElements()) {
                try {
                    var id = UUID.fromString(value);
                    if (id.version() == 4 && id.variant() == 2 && id.toString().equalsIgnoreCase(value)) return id;
                } catch (IllegalArgumentException ignored) { /* Report malformed keys without reflecting their value. */ }
            }
        }
        throw new Rejected(Rejected.Reason.INVALID_REQUEST);
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            ResponseAcceptanceJsonConfig.InvalidRequest.class})
    ResponseEntity<ExchangeProblem> invalidRequest(HttpServletRequest request) {
        return rejected(new Rejected(Rejected.Reason.INVALID_REQUEST), request);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ExchangeProblem> unsupportedMediaType(HttpServletRequest request) {
        return problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "GUEST_EXCHANGE_UNSUPPORTED_MEDIA_TYPE", 0, request);
    }

    @ExceptionHandler(Rejected.class)
    ResponseEntity<ExchangeProblem> rejected(Rejected rejection, HttpServletRequest request) {
        var status = switch (rejection.reason()) {
            case INVALID_REQUEST -> HttpStatus.BAD_REQUEST;
            case DENIED -> HttpStatus.NOT_FOUND;
            case RATE_LIMITED -> HttpStatus.TOO_MANY_REQUESTS;
            case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        return problem(status, "GUEST_EXCHANGE_" + rejection.reason().name(), rejection.retryAfterSeconds(), request);
    }

    private static ResponseEntity<ExchangeProblem> problem(HttpStatus status, String code, long wait,
                                                           HttpServletRequest request) {
        var type = switch (status) {
            case NOT_FOUND -> ErrorTypes.RESOURCE_NOT_FOUND;
            case TOO_MANY_REQUESTS -> ErrorTypes.RATE_LIMIT_EXCEEDED;
            case SERVICE_UNAVAILABLE -> ErrorTypes.PROCESSING_FAILED;
            default -> ErrorTypes.INVALID_ARGUMENT;
        };
        var detail = ProblemDetailBuilder.create(status, type, status.getReasonPhrase(),
                "Guest invitation could not be exchanged", request);
        var response = ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore());
        if (wait > 0) response.header(HttpHeaders.RETRY_AFTER, Long.toString(wait));
        return response.body(new ExchangeProblem(detail, code));
    }

    @Schema(name = "GuestCapabilityExchangeRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record ExchangeRequest(@NotNull Family family, @NotNull UUID resourceId, @NotNull UUID publicationId,
            @NotNull Transport transport,
            @NotNull @Size(min = 47, max = 47) @Schema(accessMode = Schema.AccessMode.WRITE_ONLY) String invitation) {
        @Override public String toString() { return "GuestCapabilityExchangeRequest[redacted]"; }
    }

    @Schema(name = "GuestCapabilityExchangeAcknowledgement")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Acknowledgement(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Transport transport,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant expiresAt,
            @Schema(description = "Present only for NATIVE. Send in X-Guest-Access on a compatible guest start.",
                    pattern = "^ga1\\.[A-Za-z0-9_-]{43}$") String credential) {
        @Override public String toString() { return "GuestCapabilityExchangeAcknowledgement[redacted]"; }
    }

    @Schema(name = "GuestCapabilityExchangeProblem")
    public static final class ExchangeProblem extends ProblemDetail {
        private final String code;

        ExchangeProblem(ProblemDetail detail, String code) {
            super(detail);
            this.code = code;
        }

        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = {
                "GUEST_EXCHANGE_INVALID_REQUEST", "GUEST_EXCHANGE_DENIED", "GUEST_EXCHANGE_UNSUPPORTED_MEDIA_TYPE",
                "GUEST_EXCHANGE_RATE_LIMITED", "GUEST_EXCHANGE_UNAVAILABLE"})
        public String getCode() { return code; }
    }
}
