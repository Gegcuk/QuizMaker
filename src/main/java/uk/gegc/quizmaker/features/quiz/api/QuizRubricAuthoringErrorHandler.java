package uk.gegc.quizmaker.features.quiz.api;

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
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

import java.net.URI;

@RestControllerAdvice(assignableTypes = QuizRubricAuthoringController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class QuizRubricAuthoringErrorHandler {
    @ExceptionHandler(PublicationException.class)
    public ResponseEntity<ProblemDetail> failure(PublicationException failure, HttpServletRequest request) {
        var reason = failure.reason();
        return switch (reason) {
            case INVALID_INPUT -> invalidInput(request);
            case UNAUTHENTICATED -> problem(HttpStatus.UNAUTHORIZED, ErrorTypes.UNAUTHORIZED, reason.name(),
                    "Authentication is required.", request);
            case UNAVAILABLE -> problem(HttpStatus.NOT_FOUND, ErrorTypes.RESOURCE_NOT_FOUND, reason.name(),
                    "Rubric authoring resource is unavailable.", request);
            case INVALID_CONTENT -> problem(HttpStatus.UNPROCESSABLE_ENTITY, ErrorTypes.INVALID_ARGUMENT, reason.name(),
                    "The rubric or its grading and response contracts are invalid.", request);
            case COMMAND_CONFLICT -> problem(HttpStatus.CONFLICT, ErrorTypes.IDEMPOTENCY_CONFLICT, reason.name(),
                    "The command ID was already used with different inputs.", request);
            case STALE_PUBLICATION -> problem(HttpStatus.CONFLICT, ErrorTypes.OPTIMISTIC_LOCK_CONFLICT, "DRAFT_CONFLICT",
                    "The draft is stale or has already been published.", request);
            case PERSISTENCE_UNAVAILABLE, UNKNOWN_OUTCOME ->
                    problem(HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED, reason.name(),
                            "Rubric authoring is temporarily unavailable. Repeat writes with identical command inputs.", request);
            default -> problem(HttpStatus.INTERNAL_SERVER_ERROR, ErrorTypes.PROCESSING_FAILED, "INTERNAL_ERROR",
                    "Rubric authoring could not be processed.", request);
        };
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ProblemDetail> invalidInput(HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, ErrorTypes.INVALID_ARGUMENT, "INVALID_INPUT",
                "The rubric authoring request is invalid.", request);
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, URI type, String code, String detail,
                                                        HttpServletRequest request) {
        var body = ProblemDetailBuilder.create(status, type, status.getReasonPhrase(), detail, request);
        body.setProperty("code", "AUTHOR_RUBRIC_" + code);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore()).body(body);
    }
}
