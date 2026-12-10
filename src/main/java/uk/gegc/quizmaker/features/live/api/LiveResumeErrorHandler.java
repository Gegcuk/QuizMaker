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
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

import java.net.URI;

@RestControllerAdvice(assignableTypes = {LiveResumeController.class, LiveCurrentQuestionController.class, LiveEventStreamController.class})
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LiveResumeErrorHandler {
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ProblemDetail> invalid(HttpServletRequest request) {
        return failure(new LiveAdmissionException(LiveAdmissionException.Reason.INVALID), request);
    }

    @ExceptionHandler(LiveAdmissionException.class)
    ResponseEntity<ProblemDetail> failure(LiveAdmissionException failure, HttpServletRequest request) {
        var error = switch (failure.reason()) {
            case INVALID -> new Error(HttpStatus.BAD_REQUEST, ErrorTypes.INVALID_ARGUMENT, "Invalid Live state request");
            case UNAUTHENTICATED -> new Error(HttpStatus.UNAUTHORIZED, ErrorTypes.UNAUTHORIZED, "Authentication is required");
            case NOT_FOUND -> new Error(HttpStatus.NOT_FOUND, ErrorTypes.RESOURCE_NOT_FOUND, "Live state is unavailable");
            default -> new Error(HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED, "Live state is temporarily unavailable");
        };
        var problem = ProblemDetailBuilder.create(error.status(), error.type(), error.status().getReasonPhrase(),
                error.detail(), request);
        return ResponseEntity.status(error.status()).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore().cachePrivate()).body(problem);
    }

    private record Error(HttpStatus status, URI type, String detail) { }
}
