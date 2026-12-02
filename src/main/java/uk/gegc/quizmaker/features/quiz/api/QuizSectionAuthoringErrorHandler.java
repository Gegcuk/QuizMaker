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
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContentException;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

import java.net.URI;

@RestControllerAdvice(assignableTypes = QuizSectionAuthoringController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class QuizSectionAuthoringErrorHandler {
    @ExceptionHandler(CaseContentException.class)
    public ResponseEntity<ProblemDetail> failure(CaseContentException failure, HttpServletRequest request) {
        return switch (failure.reason()) {
            case INVALID_INPUT -> invalid(request);
            case UNAUTHENTICATED -> problem(HttpStatus.UNAUTHORIZED, ErrorTypes.UNAUTHORIZED,
                    "Authentication is required.", "UNAUTHENTICATED", request);
            case UNAVAILABLE, SOURCE_UNAVAILABLE -> problem(HttpStatus.NOT_FOUND, ErrorTypes.RESOURCE_NOT_FOUND,
                    "The quiz, revision or source is unavailable.", "UNAVAILABLE", request);
            case IDENTITY_CONFLICT -> problem(HttpStatus.CONFLICT, ErrorTypes.IDEMPOTENCY_CONFLICT,
                    "The revision identity was used for a different publication.", "IDENTITY_CONFLICT", request);
            case STALE_SOURCE -> problem(HttpStatus.CONFLICT, ErrorTypes.OPTIMISTIC_LOCK_CONFLICT,
                    "The saved document version does not match.", "STALE_SOURCE", request);
            case INVALID_STRUCTURE, INVALID_SELECTION, LIMIT_EXCEEDED -> problem(HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorTypes.INVALID_ARGUMENT, "The structure or case text selection is invalid.", failure.reason().name(), request);
            case CONTENT_UNAVAILABLE -> problem(HttpStatus.UNPROCESSABLE_ENTITY, ErrorTypes.PROCESSING_FAILED,
                    "The revision format or required case text is unavailable.", "CONTENT_UNAVAILABLE", request);
            case CORRUPT_STRUCTURE, TRANSACTION_NOT_ALLOWED -> problem(HttpStatus.INTERNAL_SERVER_ERROR,
                    ErrorTypes.PROCESSING_FAILED, "The quiz structure could not be processed.", "INTERNAL_ERROR", request);
            case PERSISTENCE_UNAVAILABLE -> problem(HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED,
                    "Storage temporarily unavailable. Retry the same request.", "PERSISTENCE_UNAVAILABLE", request);
            case UNKNOWN_OUTCOME -> problem(HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED,
                    "Outcome unavailable. For a publication, retry with the same revision ID and identical inputs.", "UNKNOWN_OUTCOME", request);
        };
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ProblemDetail> invalid(HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, ErrorTypes.INVALID_ARGUMENT,
                "The quiz structure request is invalid.", "INVALID_INPUT", request);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ProblemDetail> mediaType(HttpServletRequest request) {
        return problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, ErrorTypes.INVALID_ARGUMENT,
                "The publication requires application/json.", "UNSUPPORTED_MEDIA_TYPE", request);
    }

    private ResponseEntity<ProblemDetail> problem(HttpStatus status, URI type, String detail, String code,
                                                  HttpServletRequest request) {
        var body = ProblemDetailBuilder.create(status, type, status.getReasonPhrase(), detail, request);
        body.setProperty("code", "QUIZ_STRUCTURE_" + code);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore()).body(body);
    }
}
