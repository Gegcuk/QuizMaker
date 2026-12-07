package uk.gegc.quizmaker.features.live.api;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import uk.gegc.quizmaker.features.live.domain.model.LiveResponseException;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

@RestControllerAdvice(assignableTypes = LiveResponseController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
class LiveResponseErrorHandler {
    @ExceptionHandler({MethodArgumentNotValidException.class, MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class})
    ResponseEntity<ProblemDetail> invalid(HttpServletRequest request) {
        return failure(new LiveResponseException(LiveResponseException.Reason.INVALID), request);
    }

    @ExceptionHandler(LiveResponseException.class)
    ResponseEntity<ProblemDetail> failure(LiveResponseException failure, HttpServletRequest request) {
        var status = switch (failure.reason()) {
            case INVALID -> HttpStatus.BAD_REQUEST;
            case UNAUTHENTICATED -> HttpStatus.UNAUTHORIZED;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case COMMAND_CONFLICT, ROUND_CONFLICT, WINDOW_CLOSED -> HttpStatus.CONFLICT;
            case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        var type = switch (status) {
            case UNAUTHORIZED -> ErrorTypes.UNAUTHORIZED;
            case NOT_FOUND -> ErrorTypes.RESOURCE_NOT_FOUND;
            case SERVICE_UNAVAILABLE -> ErrorTypes.PROCESSING_FAILED;
            default -> ErrorTypes.INVALID_ARGUMENT;
        };
        var detail = switch (failure.reason()) {
            case INVALID -> "Invalid Live response command";
            case UNAUTHENTICATED -> "Authentication is required";
            case NOT_FOUND -> "Live membership is unavailable";
            case COMMAND_CONFLICT -> "Live response command conflicts";
            case ROUND_CONFLICT -> "Live response does not target the current round version";
            case WINDOW_CLOSED -> "Live response window is closed";
            case UNAVAILABLE -> "Live response operation is temporarily unavailable";
        };
        var problem = ProblemDetailBuilder.create(status, type, status.getReasonPhrase(), detail, request);
        if (status == HttpStatus.CONFLICT) problem.setProperty("code", failure.reason().name());
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore().cachePrivate()).body(problem);
    }
}
