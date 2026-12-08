package uk.gegc.quizmaker.features.live.api;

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
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveStandingsException;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

import java.net.URI;

@RestControllerAdvice(assignableTypes = LiveStandingsController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
class LiveStandingsErrorHandler {
    @ExceptionHandler({MethodArgumentTypeMismatchException.class, MethodArgumentNotValidException.class,
            HttpMessageNotReadableException.class})
    ResponseEntity<ProblemDetail> invalid(HttpServletRequest request) {
        return failure(request, HttpStatus.BAD_REQUEST, ErrorTypes.INVALID_ARGUMENT, "Invalid standings request");
    }

    @ExceptionHandler(LiveAdmissionException.class)
    ResponseEntity<ProblemDetail> admission(LiveAdmissionException failure, HttpServletRequest request) {
        return switch (failure.reason()) {
            case INVALID -> invalid(request);
            case UNAUTHENTICATED -> failure(request, HttpStatus.UNAUTHORIZED, ErrorTypes.UNAUTHORIZED, "Authentication is required");
            case NOT_FOUND -> hidden(request);
            default -> unavailable(request);
        };
    }

    @ExceptionHandler(LiveStandingsException.class)
    ResponseEntity<ProblemDetail> standings(LiveStandingsException failure, HttpServletRequest request) {
        return switch (failure.reason()) {
            case INVALID -> invalid(request);
            case NOT_FOUND -> hidden(request);
            case CONFLICT -> failure(request, HttpStatus.CONFLICT, ErrorTypes.DATA_CONFLICT, "Standings version or publication conflict");
            case UNAVAILABLE -> unavailable(request);
        };
    }

    private ResponseEntity<ProblemDetail> hidden(HttpServletRequest request) {
        return failure(request, HttpStatus.NOT_FOUND, ErrorTypes.RESOURCE_NOT_FOUND, "Live standings are unavailable");
    }

    private ResponseEntity<ProblemDetail> unavailable(HttpServletRequest request) {
        return failure(request, HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED, "Live standings are temporarily unavailable");
    }

    private ResponseEntity<ProblemDetail> failure(HttpServletRequest request, HttpStatus status, URI type, String detail) {
        var problem = ProblemDetailBuilder.create(status, type, status.getReasonPhrase(), detail, request);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore().cachePrivate()).body(problem);
    }
}
