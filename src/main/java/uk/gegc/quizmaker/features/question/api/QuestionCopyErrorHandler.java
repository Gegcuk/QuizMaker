package uk.gegc.quizmaker.features.question.api;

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
import uk.gegc.quizmaker.features.question.application.QuestionCopyException;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;

@RestControllerAdvice(assignableTypes = QuestionCopyController.class)
@Order(0)
public class QuestionCopyErrorHandler {
    @ExceptionHandler(QuestionCopyException.class)
    ResponseEntity<ProblemDetail> copyError(QuestionCopyException failure) {
        var status = switch (failure.reason()) {
            case INVALID -> HttpStatus.BAD_REQUEST;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case UNSUPPORTED_CONTENT -> HttpStatus.UNPROCESSABLE_ENTITY;
        };
        return problem(status, "QUESTION_COPY_" + failure.reason(), failure.getMessage());
    }

    @ExceptionHandler(DatabaseConflictException.class)
    ResponseEntity<ProblemDetail> retry() {
        return problem(HttpStatus.CONFLICT, "QUESTION_COPY_RETRY", "Retry with the original command and inputs");
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<ProblemDetail> unavailable(RuntimeException failure) {
        if (DatabaseConflictException.from(failure).isPresent()) return retry();
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "QUESTION_COPY_UNAVAILABLE",
                "Question copy persistence is temporarily unavailable");
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String code, String detail) {
        var problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("code", code);
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON).body(problem);
    }
}
