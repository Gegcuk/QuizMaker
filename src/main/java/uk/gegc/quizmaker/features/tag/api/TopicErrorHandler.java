package uk.gegc.quizmaker.features.tag.api;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import uk.gegc.quizmaker.features.tag.domain.model.TopicTag;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

import java.net.URI;

@RestControllerAdvice(assignableTypes = TopicController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TopicErrorHandler {
    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
            MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class})
    public ResponseEntity<ProblemDetail> invalid(HttpServletRequest request) {
        return failure(new TopicTag.Failure(TopicTag.Error.INVALID), request);
    }

    @ExceptionHandler(TopicTag.Failure.class)
    public ResponseEntity<ProblemDetail> failure(TopicTag.Failure failure, HttpServletRequest request) {
        return switch (failure.error()) {
            case INVALID -> problem(HttpStatus.BAD_REQUEST, ErrorTypes.INVALID_ARGUMENT, "Invalid topic request.", failure, request);
            case UNAUTHENTICATED -> problem(HttpStatus.UNAUTHORIZED, ErrorTypes.UNAUTHORIZED, "Sign in first.", failure, request);
            case UNAVAILABLE -> problem(HttpStatus.NOT_FOUND, ErrorTypes.RESOURCE_NOT_FOUND, "Topic resource unavailable.", failure, request);
            case CONFLICT -> problem(HttpStatus.CONFLICT, ErrorTypes.OPTIMISTIC_LOCK_CONFLICT,
                    "Topic conflict. Refresh before retrying.", failure, request);
            case OFFLINE -> problem(HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED,
                    "Topic status unavailable. Check the result before retrying.", failure, request);
        };
    }

    private ResponseEntity<ProblemDetail> problem(HttpStatus status, URI type, String detail, TopicTag.Failure failure,
                                                  HttpServletRequest request) {
        var body = ProblemDetailBuilder.create(status, type, status.getReasonPhrase(), detail, request);
        body.setProperty("code", "TOPIC_" + failure.error());
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore()).body(body);
    }
}
