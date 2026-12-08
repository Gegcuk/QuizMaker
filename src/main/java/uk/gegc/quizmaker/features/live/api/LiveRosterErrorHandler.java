package uk.gegc.quizmaker.features.live.api;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRosterException;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

import java.net.URI;

@RestControllerAdvice(assignableTypes = LiveRosterController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
class LiveRosterErrorHandler {
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ProblemDetail> invalid(HttpServletRequest request) {
        return failure(request, HttpStatus.BAD_REQUEST, ErrorTypes.INVALID_ARGUMENT, "Invalid roster request");
    }

    @ExceptionHandler(LiveRosterException.class)
    ResponseEntity<ProblemDetail> roster(LiveRosterException error, HttpServletRequest request) {
        return switch (error.reason()) {
            case INVALID -> invalid(request);
            case UNAUTHENTICATED -> failure(request, HttpStatus.UNAUTHORIZED, ErrorTypes.UNAUTHORIZED, "Authentication is required");
            case NOT_FOUND -> failure(request, HttpStatus.NOT_FOUND, ErrorTypes.RESOURCE_NOT_FOUND, "Live roster is unavailable");
            case CONFLICT -> failure(request, HttpStatus.CONFLICT, ErrorTypes.DATA_CONFLICT, "Restart at the first roster page");
            case UNAVAILABLE -> failure(request, HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED,
                    "Live roster is temporarily unavailable");
        };
    }

    private ResponseEntity<ProblemDetail> failure(HttpServletRequest request, HttpStatus status, URI type, String detail) {
        var problem = ProblemDetailBuilder.create(status, type, status.getReasonPhrase(), detail, request);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore().cachePrivate()).body(problem);
    }
}
