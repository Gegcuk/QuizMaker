package uk.gegc.quizmaker.features.attempt.api;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import uk.gegc.quizmaker.features.attempt.api.dto.OfflineFinalReplayResponse;
import uk.gegc.quizmaker.features.attempt.application.OfflineFinalReplayService.Failure;
import uk.gegc.quizmaker.features.attempt.application.OfflineFinalReplayService.Reason;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;
import uk.gegc.quizmaker.shared.exception.RateLimitExceededException;

@RestControllerAdvice(assignableTypes = OfflineFinalReplayController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class OfflineFinalReplayErrorHandler {
    @ExceptionHandler(Failure.class)
    ResponseEntity<ProblemDetail> replayFailure(Failure failure, HttpServletRequest request) {
        var status = switch (failure.reason()) {
            case MALFORMED -> HttpStatus.BAD_REQUEST;
            case INVALID -> HttpStatus.UNPROCESSABLE_ENTITY;
            case LIMIT -> HttpStatus.PAYLOAD_TOO_LARGE;
            case UNAUTHENTICATED -> HttpStatus.UNAUTHORIZED;
            case UNAVAILABLE -> HttpStatus.NOT_FOUND;
            case EXPIRED -> HttpStatus.GONE;
            case CONFLICT, SEQUENCE_GAP, STALE -> HttpStatus.CONFLICT;
            case FAILED -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        var detail = switch (failure.reason()) {
            case UNAVAILABLE -> "Offline package is unavailable";
            case EXPIRED -> "Offline package expired";
            case CONFLICT, SEQUENCE_GAP, STALE -> "Replay stopped. Reconcile the queue with the server before continuing";
            case FAILED -> "Replay is temporarily unavailable. Retry the identical queue if the outcome is unknown";
            default -> "Offline replay request could not be processed";
        };
        var problem = problem(status, failure.reason().name(), detail, request);
        if (failure.progress() != null) problem.setProperty("progress", OfflineFinalReplayResponse.from(failure.progress()));
        return response(status).body(problem);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ProblemDetail> invalidIdentifier(HttpServletRequest request) {
        return replayFailure(new Failure(Reason.MALFORMED), request);
    }

    @ExceptionHandler(RateLimitExceededException.class)
    ResponseEntity<ProblemDetail> limit(RateLimitExceededException failure, HttpServletRequest request) {
        var status = HttpStatus.TOO_MANY_REQUESTS;
        return response(status).header(HttpHeaders.RETRY_AFTER, Long.toString(failure.getRetryAfterSeconds()))
                .body(problem(status, "THROTTLED", "Offline final replay quota exceeded", request));
    }

    private static ProblemDetail problem(HttpStatus status, String code, String detail, HttpServletRequest request) {
        var type = switch (status) {
            case UNAUTHORIZED -> ErrorTypes.UNAUTHORIZED;
            case NOT_FOUND, GONE -> ErrorTypes.RESOURCE_NOT_FOUND;
            case TOO_MANY_REQUESTS -> ErrorTypes.RATE_LIMIT_EXCEEDED;
            case SERVICE_UNAVAILABLE -> ErrorTypes.PROCESSING_FAILED;
            default -> ErrorTypes.INVALID_ARGUMENT;
        };
        var result = ProblemDetailBuilder.create(status, type, status.getReasonPhrase(), detail, request);
        result.setProperty("code", code);
        return result;
    }

    private static ResponseEntity.BodyBuilder response(HttpStatus status) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore().cachePrivate());
    }
}
