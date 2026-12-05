package uk.gegc.quizmaker.features.attempt.api;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.SubjectResolutionException;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;
import uk.gegc.quizmaker.shared.exception.RateLimitExceededException;

@RestControllerAdvice(assignableTypes = OfflinePackageDownloadController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class OfflinePackageDownloadErrorHandler {
    @ExceptionHandler(OfflineContractException.class)
    ResponseEntity<ProblemDetail> packageFailure(OfflineContractException failure, HttpServletRequest request) {
        return failure.reason() == OfflineContractException.Reason.UNAVAILABLE ? temporarilyUnavailable(request) : missing(request);
    }

    @ExceptionHandler(SubjectResolutionException.class)
    ResponseEntity<ProblemDetail> identityFailure(SubjectResolutionException failure, HttpServletRequest request) {
        return switch (failure.reason()) {
            case UNAUTHENTICATED -> problem(HttpStatus.UNAUTHORIZED, ErrorTypes.UNAUTHORIZED, "Authentication is required", request);
            case UNAVAILABLE -> temporarilyUnavailable(request);
            default -> missing(request);
        };
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ProblemDetail> invalidId(HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, ErrorTypes.INVALID_ARGUMENT, "Invalid attempt or package identifier", request);
    }

    @ExceptionHandler(RateLimitExceededException.class)
    ResponseEntity<ProblemDetail> quotaFailure(RateLimitExceededException failure, HttpServletRequest request) {
        var response = problem(HttpStatus.TOO_MANY_REQUESTS, ErrorTypes.RATE_LIMIT_EXCEEDED,
                "Offline download quota exceeded", request);
        return ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders())
                .header(HttpHeaders.RETRY_AFTER, Long.toString(failure.getRetryAfterSeconds())).body(response.getBody());
    }

    private static ResponseEntity<ProblemDetail> missing(HttpServletRequest request) {
        return problem(HttpStatus.NOT_FOUND, ErrorTypes.RESOURCE_NOT_FOUND, "Offline package is unavailable", request);
    }

    private static ResponseEntity<ProblemDetail> temporarilyUnavailable(HttpServletRequest request) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED, "Offline download is temporarily unavailable", request);
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, URI type, String detail, HttpServletRequest request) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .body(ProblemDetailBuilder.create(status, type, status.getReasonPhrase(), detail, request));
    }
}
