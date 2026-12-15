package uk.gegc.quizmaker.features.recording.api;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import uk.gegc.quizmaker.features.recording.application.RecordingStatusService;
import uk.gegc.quizmaker.features.recording.application.RecordingStatusService.Failure;
import uk.gegc.quizmaker.features.recording.application.RecordingStatusService.ReadFailure;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

import java.net.URI;

@RestControllerAdvice(assignableTypes = RecordingStatusController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty(name = RecordingStatusService.ENABLED, havingValue = "true")
@Slf4j
public class RecordingStatusErrorHandler {
    @ExceptionHandler({ReadFailure.class, TransactionException.class, DataAccessException.class})
    ResponseEntity<ProblemDetail> handle(RuntimeException failure, HttpServletRequest request) {
        var reason = failure instanceof ReadFailure read ? read.reason() : Failure.UNAVAILABLE;
        log.debug("Recording status outcome={}", reason);
        var error = switch (reason) {
            case INVALID_ID -> new Error(HttpStatus.BAD_REQUEST, ErrorTypes.INVALID_ARGUMENT, "Invalid recording ID");
            case UNAUTHENTICATED -> new Error(HttpStatus.UNAUTHORIZED, ErrorTypes.UNAUTHORIZED, "Authentication required");
            case FORBIDDEN -> new Error(HttpStatus.FORBIDDEN, ErrorTypes.ACCESS_DENIED, "Transcription permission required");
            case NOT_FOUND -> new Error(HttpStatus.NOT_FOUND, ErrorTypes.RESOURCE_NOT_FOUND, "Recording not found");
            case UNAVAILABLE -> new Error(HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED,
                    "Recording status unavailable");
        };
        var problem = ProblemDetailBuilder.create(error.status(), error.type(), error.status().getReasonPhrase(),
                error.detail(), request);
        return ResponseEntity.status(error.status()).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore().cachePrivate()).body(problem);
    }

    private record Error(HttpStatus status, URI type, String detail) { }
}
