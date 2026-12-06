package uk.gegc.quizmaker.features.live.api;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.INVALID;

@RestControllerAdvice(assignableTypes = LiveAdmissionController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
class LiveAdmissionErrorHandler {
    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class})
    ResponseEntity<ProblemDetail> invalid(HttpServletRequest request) {
        return failure(new LiveAdmissionException(INVALID), request);
    }

    @ExceptionHandler(LiveAdmissionException.class)
    ResponseEntity<ProblemDetail> failure(LiveAdmissionException failure, HttpServletRequest request) {
        var error = switch (failure.reason()) {
            case INVALID -> new Error(HttpStatus.BAD_REQUEST, ErrorTypes.INVALID_ARGUMENT, "Invalid Live join request");
            case UNAUTHENTICATED -> new Error(HttpStatus.UNAUTHORIZED, ErrorTypes.UNAUTHORIZED, "Authentication is required");
            case NOT_FOUND -> new Error(HttpStatus.NOT_FOUND, ErrorTypes.RESOURCE_NOT_FOUND, "Live admission is unavailable");
            case FULL -> new Error(HttpStatus.CONFLICT, ErrorTypes.INVALID_ARGUMENT, "Live lobby is full");
            case CLOSED -> new Error(HttpStatus.CONFLICT, ErrorTypes.INVALID_ARGUMENT, "Live lobby is closed to new participants");
            case COMMAND_CONFLICT -> new Error(HttpStatus.CONFLICT, ErrorTypes.INVALID_ARGUMENT, "Membership already has a different admission command");
            case RATE_LIMITED -> new Error(HttpStatus.TOO_MANY_REQUESTS, ErrorTypes.RATE_LIMIT_EXCEEDED, "Live join quota exceeded");
            case UNAVAILABLE, UNSUPPORTED_TRANSACTION -> new Error(HttpStatus.SERVICE_UNAVAILABLE,
                    ErrorTypes.PROCESSING_FAILED, "Live admission is temporarily unavailable");
        };
        var problem = ProblemDetailBuilder.create(error.status(), error.type(), error.status().getReasonPhrase(),
                error.detail(), request);
        if (error.status() == HttpStatus.CONFLICT) problem.setProperty("code", failure.reason().name());
        var response = ResponseEntity.status(error.status()).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore().cachePrivate());
        if (error.status() == HttpStatus.TOO_MANY_REQUESTS) {
            response.header(HttpHeaders.RETRY_AFTER, Long.toString(failure.retryAfterSeconds()));
        }
        return response.body(problem);
    }

    private record Error(HttpStatus status, URI type, String detail) { }
}
