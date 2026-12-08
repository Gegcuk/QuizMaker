package uk.gegc.quizmaker.features.flashcard.api;

import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import uk.gegc.quizmaker.features.flashcard.domain.Flashcards.Failure;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

@RestControllerAdvice(assignableTypes = FlashcardController.class)
@Order(0)
public class FlashcardErrors {
    @ExceptionHandler(Failure.class)
    ResponseEntity<ProblemDetail> failed(Failure failure) {
        return switch (failure.reason()) {
            case INVALID -> invalid();
            case MISSING -> problem(HttpStatus.NOT_FOUND, "The flashcard resource is unavailable.");
            case CONFLICT -> problem(HttpStatus.CONFLICT, "The command, version, or deck state conflicts with current evidence.");
            case UNAVAILABLE -> problem(HttpStatus.SERVICE_UNAVAILABLE, "Flashcard data is temporarily unavailable.");
        };
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
            MethodArgumentTypeMismatchException.class, HandlerMethodValidationException.class})
    ResponseEntity<ProblemDetail> invalid() {
        return problem(HttpStatus.BAD_REQUEST, "Invalid flashcard input.");
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String detail) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore().cachePrivate())
                .body(ProblemDetailBuilder.createSimple(status, detail));
    }
}
