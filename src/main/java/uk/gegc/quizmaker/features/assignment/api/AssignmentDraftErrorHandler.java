package uk.gegc.quizmaker.features.assignment.api;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContractException;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.PresetResolutionException;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

import java.net.URI;

@RestControllerAdvice(assignableTypes = AssignmentDraftController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AssignmentDraftErrorHandler {
    @ExceptionHandler(AssignmentPublicationException.class)
    ResponseEntity<ProblemDetail> assignmentFailure(AssignmentPublicationException failure, HttpServletRequest request) {
        return switch (failure.reason()) {
            case INVALID_INPUT -> invalidInput(request);
            case UNAUTHENTICATED -> problem(HttpStatus.UNAUTHORIZED, ErrorTypes.UNAUTHORIZED,
                    "Authentication is required.", request);
            case UNAVAILABLE -> problem(HttpStatus.NOT_FOUND, ErrorTypes.RESOURCE_NOT_FOUND,
                    "The assignment draft is unavailable.", request);
            case STALE -> problem(HttpStatus.CONFLICT, ErrorTypes.OPTIMISTIC_LOCK_CONFLICT,
                    "The assignment version is stale. Read the current draft before retrying the edit.", request);
            case CONFLICT -> problem(HttpStatus.CONFLICT, ErrorTypes.IDEMPOTENCY_CONFLICT,
                    "The command ID was already used with different inputs.", request);
            case INVALID_REFERENCE -> problem(HttpStatus.UNPROCESSABLE_ENTITY, ErrorTypes.INVALID_ARGUMENT,
                    "A required draft reference could not be validated.", request);
            case CORRUPT, UNSUPPORTED_TRANSACTION -> problem(HttpStatus.INTERNAL_SERVER_ERROR, ErrorTypes.PROCESSING_FAILED,
                    "The assignment draft could not be processed.", request);
            case PERSISTENCE_UNAVAILABLE -> problem(HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED,
                    "The assignment draft is temporarily unavailable. Retry a write with the original command ID and input.",
                    request);
        };
    }

    @ExceptionHandler({AssignmentContractException.class, PresetResolutionException.class})
    ResponseEntity<ProblemDetail> invalidConfiguration(HttpServletRequest request) {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, ErrorTypes.INVALID_ARGUMENT,
                "The draft configuration is invalid or unsupported.", request);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
            MethodArgumentTypeMismatchException.class})
    ResponseEntity<ProblemDetail> invalidInput(HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, ErrorTypes.INVALID_ARGUMENT, "The draft request is invalid.", request);
    }

    private ResponseEntity<ProblemDetail> problem(HttpStatus status, URI type, String detail, HttpServletRequest request) {
        var body = ProblemDetailBuilder.create(status, type, status.getReasonPhrase(), detail, request);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore()).body(body);
    }
}
