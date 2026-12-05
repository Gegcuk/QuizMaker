package uk.gegc.quizmaker.features.attempt.api;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import uk.gegc.quizmaker.features.attempt.api.dto.OfflineDraftReplayResponse;
import uk.gegc.quizmaker.features.attempt.application.OfflineDraftReplayService.Failure;
import uk.gegc.quizmaker.features.attempt.application.OfflineDraftReplayService.Reason;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;
import uk.gegc.quizmaker.shared.exception.RateLimitExceededException;

@RestControllerAdvice(assignableTypes = OfflineDraftReplayController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class OfflineDraftReplayErrorHandler {
    @ExceptionHandler(Failure.class)
    ResponseEntity<ProblemDetail> replayFailure(Failure failure, HttpServletRequest request) {
        var mapping = switch (failure.reason()) {
            case MALFORMED -> new Error(HttpStatus.BAD_REQUEST, ErrorTypes.INVALID_ARGUMENT, "Malformed replay request");
            case INVALID -> new Error(HttpStatus.UNPROCESSABLE_ENTITY, ErrorTypes.INVALID_ARGUMENT, "Invalid draft command");
            case LIMIT -> new Error(HttpStatus.PAYLOAD_TOO_LARGE, ErrorTypes.INVALID_ARGUMENT, "Replay limit exceeded");
            case UNAUTHENTICATED -> new Error(HttpStatus.UNAUTHORIZED, ErrorTypes.UNAUTHORIZED, "Authentication is required");
            case UNAVAILABLE -> new Error(HttpStatus.NOT_FOUND, ErrorTypes.RESOURCE_NOT_FOUND, "Offline package is unavailable");
            case EXPIRED -> new Error(HttpStatus.GONE, ErrorTypes.RESOURCE_NOT_FOUND, "Offline package expired");
            case CONFLICT, SEQUENCE_GAP, STALE -> new Error(HttpStatus.CONFLICT, ErrorTypes.INVALID_ARGUMENT,
                    "Draft replay stopped. Reconcile the queue with the server before continuing");
            case FAILED -> new Error(HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED,
                    "Draft replay is temporarily unavailable. Retry the identical queue if the outcome is unknown");
        };
        var problem = problem(mapping, failure.reason().name(), request);
        if (failure.progress() != null) problem.setProperty("progress", OfflineDraftReplayResponse.from(failure.progress()));
        return response(mapping.status()).body(problem);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ProblemDetail> invalidIdentifier(HttpServletRequest request) {
        return replayFailure(new Failure(Reason.MALFORMED), request);
    }

    @ExceptionHandler(RateLimitExceededException.class)
    ResponseEntity<ProblemDetail> limit(RateLimitExceededException failure, HttpServletRequest request) {
        var mapping = new Error(HttpStatus.TOO_MANY_REQUESTS, ErrorTypes.RATE_LIMIT_EXCEEDED,
                "Offline draft replay quota exceeded");
        return response(mapping.status()).header(HttpHeaders.RETRY_AFTER, Long.toString(failure.getRetryAfterSeconds()))
                .body(problem(mapping, "THROTTLED", request));
    }

    private static ProblemDetail problem(Error mapping, String code, HttpServletRequest request) {
        var result = ProblemDetailBuilder.create(mapping.status(), mapping.type(), mapping.status().getReasonPhrase(),
                mapping.detail(), request);
        result.setProperty("code", code);
        return result;
    }

    private static ResponseEntity.BodyBuilder response(HttpStatus status) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store");
    }

    private record Error(HttpStatus status, URI type, String detail) { }
}
