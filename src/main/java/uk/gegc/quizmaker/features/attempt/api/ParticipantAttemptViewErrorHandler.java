package uk.gegc.quizmaker.features.attempt.api;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException;

/** Only the new typed read failure; legacy errors and unrelated controller methods retain their advice. */
@RestControllerAdvice(assignableTypes = ParticipantAttemptViewController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ParticipantAttemptViewErrorHandler {
    @ExceptionHandler({ResponseAcceptanceJsonConfig.InvalidRequest.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ProblemDetail> invalidId(Exception failure, HttpServletRequest request) {
        if (failure instanceof MethodArgumentTypeMismatchException mismatch && !"readbackItemId".equals(mismatch.getName())) {
            return new AttemptDeliveryErrorHandler().invalidId(request);
        }
        return AttemptDeliveryErrorHandler.invalidReadback(request);
    }

    @ExceptionHandler(AttemptDeliveryException.class)
    public ResponseEntity<ProblemDetail> handle(AttemptDeliveryException failure, HttpServletRequest request) {
        return new AttemptDeliveryErrorHandler().handle(failure, request);
    }
}
