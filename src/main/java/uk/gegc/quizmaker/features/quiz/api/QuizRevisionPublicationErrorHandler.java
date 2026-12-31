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
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.HandlerMapping;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveCoverage;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

import java.net.URI;

@RestControllerAdvice(assignableTypes = {QuizRevisionPublicationController.class,
        CompletionActivityPublicationController.class, AdaptivePublicationController.class})
@Order(Ordered.HIGHEST_PRECEDENCE)
public class QuizRevisionPublicationErrorHandler {
    @ExceptionHandler(AdaptiveCoverage.ProofUnavailable.class)
    public ResponseEntity<ProblemDetail> unavailable(AdaptiveCoverage.ProofUnavailable failure, HttpServletRequest request) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED,
                "Coverage could not be established within the verification budget.", "ADAPTIVE_PROOF_UNAVAILABLE", request);
    }

    @ExceptionHandler(AdaptiveCoverage.Insufficient.class)
    public ResponseEntity<ProblemDetail> insufficient(AdaptiveCoverage.Insufficient failure, HttpServletRequest request) {
        var response = problem(HttpStatus.UNPROCESSABLE_ENTITY, ErrorTypes.INVALID_ARGUMENT,
                "A permitted route cannot reach its normal stop.", "ADAPTIVE_INSUFFICIENT", request);
        response.getBody().setProperty("gap", AdaptivePublicationController.Gap.from(failure.gap()));
        return response;
    }

    @ExceptionHandler(PublicationException.class)
    public ResponseEntity<ProblemDetail> publicationFailure(PublicationException failure, HttpServletRequest request) {
        var target = request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE);
        boolean activity = target instanceof HandlerMethod h && CompletionActivityPublicationController.class.isAssignableFrom(h.getBeanType());
        boolean adaptive = target instanceof HandlerMethod h && AdaptivePublicationController.class.isAssignableFrom(h.getBeanType());
        return switch (failure.reason()) {
            case INVALID_INPUT -> invalidInput(request);
            case UNAUTHENTICATED -> problem(HttpStatus.UNAUTHORIZED, ErrorTypes.UNAUTHORIZED,
                    "Authentication is required to publish a quiz.", "UNAUTHENTICATED", request);
            case UNAVAILABLE -> problem(HttpStatus.NOT_FOUND, ErrorTypes.RESOURCE_NOT_FOUND,
                    "Quiz publication is unavailable.", "UNAVAILABLE", request);
            case INVALID_CONTENT -> problem(HttpStatus.UNPROCESSABLE_ENTITY, ErrorTypes.INVALID_ARGUMENT,
                    adaptive ? "The adaptive configuration or source is unsupported."
                            : activity ? "The activity requirements or source cannot be published."
                            : "The question order or draft content cannot be published.", "INVALID_CONTENT", request);
            case COMMAND_CONFLICT -> problem(HttpStatus.CONFLICT, ErrorTypes.IDEMPOTENCY_CONFLICT,
                    "The command ID was already used with different inputs.", "COMMAND_CONFLICT", request);
            case STALE_PUBLICATION -> problem(HttpStatus.CONFLICT, ErrorTypes.OPTIMISTIC_LOCK_CONFLICT,
                    "The expected publication version does not match.", "STALE_PUBLICATION", request);
            case IMAGE_UNAVAILABLE -> problem(HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED,
                    "Required retained media is unavailable.", "IMAGE_UNAVAILABLE", request);
            case PERSISTENCE_UNAVAILABLE -> problem(HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED,
                    "Publication could not be saved. Retry the same command.", "PERSISTENCE_UNAVAILABLE", request);
            case UNKNOWN_OUTCOME -> problem(HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED,
                    "Publication outcome is unknown. Retry with the same command ID and identical inputs.", "UNKNOWN_OUTCOME", request);
            case UNSUPPORTED_VERSION -> adaptive || activity
                    ? problem(HttpStatus.UNPROCESSABLE_ENTITY, ErrorTypes.INVALID_ARGUMENT,
                            adaptive ? "The adaptive strategy version is unsupported." : "The activity policy version is unsupported.",
                            "UNSUPPORTED_VERSION", request)
                    : internalError(request);
            case TRANSACTION_NOT_ALLOWED, INVALID_RETAINED_REVISION -> internalError(request);
        };
    }

    private ResponseEntity<ProblemDetail> internalError(HttpServletRequest request) {
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, ErrorTypes.PROCESSING_FAILED,
                "Quiz publication could not be processed.", "INTERNAL_ERROR", request);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ProblemDetail> invalidInput(HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, ErrorTypes.INVALID_ARGUMENT,
                "The publication request is invalid.", "INVALID_INPUT", request);
    }

    private ResponseEntity<ProblemDetail> problem(HttpStatus status, URI type, String detail, String code,
                                                  HttpServletRequest request) {
        var body = ProblemDetailBuilder.create(status, type, status.getReasonPhrase(), detail, request);
        body.setProperty("code", "QUIZ_PUBLICATION_" + code);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore()).body(body);
    }
}
