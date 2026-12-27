package uk.gegc.quizmaker.features.attempt.api;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.HandlerMapping;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.ReceiptException;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

import java.util.Objects;

@RestControllerAdvice(assignableTypes = {PublicPracticeStartController.class, AssignedScenarioStartController.class,
        FormalExamStartController.class, FormalExamOpportunityController.class, AccommodatedExamController.class,
        CompletionActivityStartController.class, AssignedCompletionActivityController.class})
@Order(Ordered.HIGHEST_PRECEDENCE)
public class PublicPracticeStartErrorHandler {
    @ExceptionHandler(AttemptStartException.class)
    public ResponseEntity<PublicPracticeStartProblem> rejected(AttemptStartException failure, HttpServletRequest request) {
        var status = switch (failure.reason()) {
            case INVALID_INPUT -> HttpStatus.BAD_REQUEST;
            case UNAUTHENTICATED -> HttpStatus.UNAUTHORIZED;
            case ACCESS_DENIED -> HttpStatus.NOT_FOUND;
            case STALE_PUBLICATION, CONFLICT, IN_PROGRESS, EXPIRED, ACTIVE_ATTEMPT,
                    LIMIT_EXHAUSTED, COOLDOWN, ALLOWANCE_CONFLICT, ENTRY_CLOSED, CAPACITY_EXHAUSTED,
                    STALE_LANGUAGE_PREVIEW, STALE_LANGUAGE_SELECTION, NOTICE_REQUIRED -> HttpStatus.CONFLICT;
            case UNSUPPORTED_VERSION, UNSUPPORTED_CAPABILITY, UNSUPPORTED_PRESET, UNSUPPORTED_LEGACY_MODE,
                    SELECTION_REJECTED, LANGUAGE_UNAVAILABLE -> HttpStatus.UNPROCESSABLE_ENTITY;
            case STARTS_PAUSED, CONTRACT_UNAVAILABLE, MATERIAL_UNAVAILABLE, SELECTION_UNAVAILABLE,
                    RETRYABLE, PERSISTENCE_UNAVAILABLE, UNKNOWN_OUTCOME, ELIGIBILITY_UNAVAILABLE,
                    CAPACITY_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        boolean paused = failure.reason() == AttemptStartException.Reason.STARTS_PAUSED;
        String code = paused ? "TARGET_EXECUTION_TEMPORARILY_PAUSED" : "START_" + failure.reason().name();
        return response(status, code, request, paused);
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class, ResponseAcceptanceJsonConfig.InvalidRequest.class, ReceiptException.class})
    public ResponseEntity<PublicPracticeStartProblem> malformed(HttpServletRequest request) {
        return response(HttpStatus.BAD_REQUEST, "START_INVALID_INPUT", request, false);
    }

    private static ResponseEntity<PublicPracticeStartProblem> response(HttpStatus status, String code,
                                                                      HttpServletRequest request, boolean paused) {
        var type = switch (status) {
            case UNAUTHORIZED -> ErrorTypes.UNAUTHORIZED;
            case NOT_FOUND -> ErrorTypes.RESOURCE_NOT_FOUND;
            case BAD_REQUEST, UNPROCESSABLE_ENTITY -> ErrorTypes.INVALID_ARGUMENT;
            case CONFLICT -> ErrorTypes.ILLEGAL_STATE;
            default -> ErrorTypes.PROCESSING_FAILED;
        };
        String path = Objects.toString(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE), request.getRequestURI());
        String message = "Practice attempt could not be started";
        if (path.contains("/attempts/assignments/")) message = "Assigned scenario could not be started";
        if (path.endsWith("/formal")) message = "Formal exam could not be started";
        if (path.contains("/formal/accommodation/")) message = "Exam timing request could not be processed";
        if (path.contains("/activities/")) message = "Completion activity request could not be processed";
        var detail = ProblemDetailBuilder.create(status, type, status.getReasonPhrase(), message, request);
        var response = ResponseEntity.status(status).cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (paused) response.header(HttpHeaders.RETRY_AFTER, "900");
        return response.body(new PublicPracticeStartProblem(detail, code));
    }
}
