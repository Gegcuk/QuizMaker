package uk.gegc.quizmaker.features.question.api.translation;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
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
import uk.gegc.quizmaker.features.question.domain.model.translation.TranslationException;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

import static org.springframework.http.HttpStatus.*;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = QuestionTranslationController.class)
public class QuestionTranslationErrorHandler {
    @ExceptionHandler(TranslationException.class)
    public ResponseEntity<ProblemDetail> failure(TranslationException exception, HttpServletRequest request) {
        var error = switch (exception.reason()) {
            case INVALID_INPUT -> new Error(BAD_REQUEST, ErrorTypes.INVALID_ARGUMENT, "The translation request is invalid.");
            case UNAUTHENTICATED -> new Error(UNAUTHORIZED, ErrorTypes.UNAUTHORIZED, "Authentication is required.");
            case UNAVAILABLE -> new Error(NOT_FOUND, ErrorTypes.RESOURCE_NOT_FOUND, "The question translation resource is unavailable.");
            case INVALID_CONTENT -> new Error(UNPROCESSABLE_ENTITY, ErrorTypes.INVALID_ARGUMENT, "The fields do not match the source material or its limits.");
            case COMMAND_CONFLICT -> new Error(CONFLICT, ErrorTypes.IDEMPOTENCY_CONFLICT, "The command ID was used with different inputs.");
            case STALE_VERSION -> new Error(CONFLICT, ErrorTypes.OPTIMISTIC_LOCK_CONFLICT, "The expected translation version does not match.");
            case PERSISTENCE_UNAVAILABLE -> new Error(SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED,
                    "Translation persistence is unavailable or the outcome is unknown. Retry a write with the same command ID and inputs.");
            case CORRUPT -> new Error(INTERNAL_SERVER_ERROR, ErrorTypes.PROCESSING_FAILED, "The stored translation or source evidence is invalid.");
        };
        var body = ProblemDetailBuilder.create(error.status(), error.type(), error.status().getReasonPhrase(), error.detail(), request);
        body.setProperty("code", "QUESTION_TRANSLATION_" + exception.reason().name());
        return ResponseEntity.status(error.status()).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore()).body(body);
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class,
            org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.bind.MethodArgumentNotValidException.class})
    public ResponseEntity<ProblemDetail> invalidInput(HttpServletRequest request) {
        return failure(new TranslationException(TranslationException.Reason.INVALID_INPUT), request);
    }

    private record Error(HttpStatus status, URI type, String detail) { }
}
