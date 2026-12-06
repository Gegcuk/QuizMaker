package uk.gegc.quizmaker.features.live.api;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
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
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.INVALID;

@RestControllerAdvice(assignableTypes = LiveMembershipController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
class LiveMembershipErrorHandler {
    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class})
    ResponseEntity<ProblemDetail> invalid(HttpServletRequest request) {
        return failure(new LiveAdmissionException(INVALID), request);
    }

    @ExceptionHandler(LiveAdmissionException.class)
    ResponseEntity<ProblemDetail> failure(LiveAdmissionException failure, HttpServletRequest request) {
        var error = switch (failure.reason()) {
            case INVALID -> new Error(HttpStatus.BAD_REQUEST, ErrorTypes.INVALID_ARGUMENT, "Invalid Live membership request");
            case UNAUTHENTICATED -> new Error(HttpStatus.UNAUTHORIZED, ErrorTypes.UNAUTHORIZED, "Authentication is required");
            case NOT_FOUND -> new Error(HttpStatus.NOT_FOUND, ErrorTypes.RESOURCE_NOT_FOUND, "Live membership is unavailable");
            case COMMAND_CONFLICT -> new Error(HttpStatus.CONFLICT, ErrorTypes.INVALID_ARGUMENT, "Live membership command conflicts");
            default -> new Error(HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED, "Live membership is temporarily unavailable");
        };
        var problem = ProblemDetailBuilder.create(error.status(), error.type(), error.status().getReasonPhrase(),
                error.detail(), request);
        if (error.status() == HttpStatus.CONFLICT) problem.setProperty("code", failure.reason().name());
        return ResponseEntity.status(error.status()).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore().cachePrivate()).body(problem);
    }

    private record Error(HttpStatus status, URI type, String detail) { }
}
