package uk.gegc.quizmaker.features.assignment.api;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

@RestControllerAdvice(assignableTypes = AssignmentAttemptAdjustmentController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AssignmentAttemptAdjustmentErrorHandler {
    @ExceptionHandler(AssignmentPublicationException.class)
    ResponseEntity<ProblemDetail> rejected(AssignmentPublicationException failure, HttpServletRequest request) {
        return switch (failure.reason()) {
            case INVALID_INPUT -> invalid(request);
            case UNAUTHENTICATED -> problem(HttpStatus.UNAUTHORIZED, ErrorTypes.UNAUTHORIZED, "Authentication required.", request);
            case FORBIDDEN -> problem(HttpStatus.FORBIDDEN, ErrorTypes.ACCESS_DENIED, "Attempt adjustment permission required.", request);
            case UNAVAILABLE -> problem(HttpStatus.NOT_FOUND, ErrorTypes.RESOURCE_NOT_FOUND, "Assignment, learner or committed start unavailable.", request);
            case STALE -> problem(HttpStatus.CONFLICT, ErrorTypes.OPTIMISTIC_LOCK_CONFLICT, "Assignment version is stale.", request);
            case CONFLICT -> problem(HttpStatus.CONFLICT, ErrorTypes.IDEMPOTENCY_CONFLICT, "Command key or restored start already used.", request);
            case INVALID_REFERENCE -> problem(HttpStatus.UNPROCESSABLE_ENTITY, ErrorTypes.INVALID_ARGUMENT,
                    "The current assignment does not accept a new formal exam adjustment.", request);
            case CORRUPT -> problem(HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED,
                    "Required exam evidence is unavailable. Retry the original command after it has been restored.", request);
            default -> problem(HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED,
                    "Outcome unavailable. Retry the original Idempotency-Key and body.", request);
        };
    }

    @ExceptionHandler({AssignmentDraftJsonConfig.InvalidAssignmentFields.class, MethodArgumentNotValidException.class,
            HttpMessageNotReadableException.class, MissingRequestHeaderException.class})
    ResponseEntity<ProblemDetail> invalid(HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, ErrorTypes.INVALID_ARGUMENT, "Invalid attempt adjustment input.", request);
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, URI type, String detail, HttpServletRequest request) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).cacheControl(CacheControl.noStore())
                .body(ProblemDetailBuilder.create(status, type, status.getReasonPhrase(), detail, request));
    }
}
