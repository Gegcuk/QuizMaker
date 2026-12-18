package uk.gegc.quizmaker.features.assignment.api;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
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
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

@RestControllerAdvice(assignableTypes = AssignmentStopController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty(name = {AssignmentDraftController.ENABLED_PROPERTY, AssignmentStopController.ENABLED_PROPERTY}, havingValue = "true")
public class AssignmentStopErrorHandler {
    @ExceptionHandler(AssignmentPublicationException.class)
    ResponseEntity<ProblemDetail> failure(AssignmentPublicationException failure, HttpServletRequest request) {
        return switch (failure.reason()) {
            case INVALID_INPUT -> invalid(request);
            case UNAUTHENTICATED -> problem(HttpStatus.UNAUTHORIZED, ErrorTypes.UNAUTHORIZED, "Authentication is required.", request);
            case FORBIDDEN -> problem(HttpStatus.FORBIDDEN, ErrorTypes.ACCESS_DENIED,
                    "The current assignment scope does not grant the required permission.", request);
            case UNAVAILABLE -> problem(HttpStatus.NOT_FOUND, ErrorTypes.RESOURCE_NOT_FOUND,
                    "The assignment or attempt is unavailable.", request);
            case STALE -> problem(HttpStatus.CONFLICT, ErrorTypes.OPTIMISTIC_LOCK_CONFLICT, "The assignment version is stale.", request);
            case CONFLICT -> problem(HttpStatus.CONFLICT, ErrorTypes.IDEMPOTENCY_CONFLICT,
                    "The command conflicts with a recorded command or current state.", request);
            case INVALID_REFERENCE -> problem(HttpStatus.UNPROCESSABLE_ENTITY, ErrorTypes.INVALID_ARGUMENT,
                    "The assignment has no published version to stop.", request);
            case PERSISTENCE_UNAVAILABLE, CAPACITY_UNAVAILABLE -> problem(HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED,
                    "The outcome could not be confirmed. Retry with the original Idempotency-Key and body.", request);
            case CORRUPT, UNSUPPORTED_TRANSACTION, INVALID_FORMAL_POLICY, CAPACITY_FIXED -> problem(HttpStatus.INTERNAL_SERVER_ERROR,
                    ErrorTypes.PROCESSING_FAILED, "The assignment command could not be processed.", request);
        };
    }

    @ExceptionHandler({AssignmentDraftJsonConfig.InvalidAssignmentFields.class, MethodArgumentNotValidException.class,
            HttpMessageNotReadableException.class})
    ResponseEntity<ProblemDetail> invalid(HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, ErrorTypes.INVALID_ARGUMENT, "The assignment stop request is invalid.", request);
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, URI type, String detail, HttpServletRequest request) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).cacheControl(CacheControl.noStore())
                .body(ProblemDetailBuilder.create(status, type, status.getReasonPhrase(), detail, request));
    }
}
