package uk.gegc.quizmaker.features.quiz.api;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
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
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioAuthoringException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraphValidationException;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

import java.net.URI;

@RestControllerAdvice(assignableTypes = QuizScenarioAuthoringController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class QuizScenarioAuthoringErrorHandler {
    @ExceptionHandler(PublicationException.class)
    public ResponseEntity<ProblemDetail> publicationFailure(PublicationException failure, HttpServletRequest request) {
        return switch (failure.reason()) {
            case INVALID_INPUT, UNSUPPORTED_VERSION -> invalid(request);
            case UNAUTHENTICATED -> problem(HttpStatus.UNAUTHORIZED, ErrorTypes.UNAUTHORIZED,
                    "Authentication is required.", "UNAUTHENTICATED", null, request);
            case UNAVAILABLE -> problem(HttpStatus.NOT_FOUND, ErrorTypes.RESOURCE_NOT_FOUND,
                    "The scenario or required author authority is unavailable.", "UNAVAILABLE", null, request);
            case COMMAND_CONFLICT -> problem(HttpStatus.CONFLICT, ErrorTypes.IDEMPOTENCY_CONFLICT,
                    "The command ID was already used with different inputs.", "COMMAND_CONFLICT", null, request);
            case STALE_PUBLICATION -> problem(HttpStatus.CONFLICT, ErrorTypes.OPTIMISTIC_LOCK_CONFLICT,
                    "The expected flat publication has changed.", "STALE_PUBLICATION", null, request);
            case PERSISTENCE_UNAVAILABLE, UNKNOWN_OUTCOME -> problem(HttpStatus.SERVICE_UNAVAILABLE,
                    ErrorTypes.PROCESSING_FAILED, "The operation could not be confirmed. Repeat the same request.",
                    failure.reason().name(), null, request);
            default -> problem(HttpStatus.INTERNAL_SERVER_ERROR, ErrorTypes.PROCESSING_FAILED,
                    "The scenario could not be processed.", "INTERNAL_ERROR", null, request);
        };
    }

    @ExceptionHandler(ScenarioAuthoringException.class)
    public ResponseEntity<ProblemDetail> invalidScenario(ScenarioAuthoringException failure, HttpServletRequest request) {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, ErrorTypes.INVALID_ARGUMENT,
                "The scenario graph, question or preview step is invalid.", failure.reason().name(), failure.path(), request);
    }

    @ExceptionHandler(ScenarioGraphValidationException.class)
    public ResponseEntity<ProblemDetail> invalidGraph(ScenarioGraphValidationException failure, HttpServletRequest request) {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, ErrorTypes.INVALID_ARGUMENT,
                "The scenario graph is invalid.", failure.reason().name(), failure.path(), request);
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class, MethodArgumentNotValidException.class,
            HttpMessageNotReadableException.class})
    public ResponseEntity<ProblemDetail> invalid(HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, ErrorTypes.INVALID_ARGUMENT,
                "The scenario request is invalid.", "INVALID_INPUT", null, request);
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, URI type, String detail, String code,
                                                          String path, HttpServletRequest request) {
        var body = ProblemDetailBuilder.create(status, type, status.getReasonPhrase(), detail, request);
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(new QuizScenarioAuthoringController.ScenarioProblem(body, "QUIZ_SCENARIO_" + code, path));
    }
}
