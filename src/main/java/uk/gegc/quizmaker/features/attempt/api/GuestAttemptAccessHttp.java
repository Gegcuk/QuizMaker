package uk.gegc.quizmaker.features.attempt.api;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.attempt.application.AttemptAccessService;
import uk.gegc.quizmaker.features.attempt.application.AttemptAccessService.GuestAccess;
import uk.gegc.quizmaker.features.attempt.application.AttemptAccessService.GuestOperation;
import uk.gegc.quizmaker.features.attempt.application.GuestCredentialTransport.Presentation;
import uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

import java.util.UUID;
import java.util.function.Function;

import static uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException.Reason.DENIED;

/** HTTP adapter for controllers that own a scoped guest operation. */
@Component
public class GuestAttemptAccessHttp {
    private final AttemptAccessService attempts;

    public GuestAttemptAccessHttp(AttemptAccessService attempts) {
        this.attempts = attempts;
    }

    /**
     * The consuming route chooses its operation and issuer-owned cookie name. The route also owns
     * the mutation's request validation and CSRF policy. Callers pass a projection or command,
     * never a response built before authorization. This adapter does not register a route.
     */
    public <T> ResponseEntity<?> execute(HttpServletRequest request, String cookieName, UUID attemptId,
                                          GuestOperation operation, Function<GuestAccess, T> work) {
        try {
            var presentation = presentation(request, cookieName);
            var response = attempts.withGuestAccess(attemptId, operation, () -> presentation, work);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
        } catch (AttemptAccessException failure) {
            var status = switch (failure.reason()) {
                case DENIED, UNAUTHENTICATED -> HttpStatus.NOT_FOUND;
                case IN_PROGRESS -> HttpStatus.CONFLICT;
                case RETRYABLE, UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            };
            var type = status == HttpStatus.NOT_FOUND ? ErrorTypes.RESOURCE_NOT_FOUND : ErrorTypes.PROCESSING_FAILED;
            var problem = ProblemDetailBuilder.create(status, type, status.getReasonPhrase(),
                    "Guest attempt operation could not be completed");
            problem.setProperty("code", switch (status) {
                case NOT_FOUND -> "GUEST_ATTEMPT_UNAVAILABLE";
                case CONFLICT -> "GUEST_ATTEMPT_BUSY";
                default -> "GUEST_ATTEMPT_TEMPORARILY_UNAVAILABLE";
            });
            return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .cacheControl(CacheControl.noStore()).body(problem);
        }
    }

    private static Presentation presentation(HttpServletRequest request, String cookieName) {
        if (request.getHeaders(HttpHeaders.AUTHORIZATION).hasMoreElements()) throw new AttemptAccessException(DENIED);
        var values = request.getHeaders(GuestCapabilityExchangeController.ACCESS_HEADER);
        String header = values.hasMoreElements() ? values.nextElement() : null;
        if (values.hasMoreElements()) throw new AttemptAccessException(DENIED);

        Cookie cookie = null;
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (var candidate : cookies) {
                if (!candidate.getName().equals(cookieName)) continue;
                if (cookie != null || header != null) throw new AttemptAccessException(DENIED);
                cookie = candidate;
            }
        }
        return new Presentation(cookie == null ? null : cookie.getValue(), header, false);
    }
}
