package uk.gegc.quizmaker.features.assignment.api;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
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
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

import java.net.URI;

@RestControllerAdvice(assignableTypes = AssignmentPublishController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty(name = {AssignmentDraftController.ENABLED_PROPERTY, AssignmentPublishController.ENABLED_PROPERTY},
        havingValue = "true")
public class AssignmentPublishErrorHandler {
    private final MeterRegistry metrics;

    public AssignmentPublishErrorHandler(MeterRegistry metrics) {
        this.metrics = metrics;
    }

    @ExceptionHandler(AssignmentPublicationException.class)
    ResponseEntity<ProblemDetail> publicationFailure(AssignmentPublicationException failure, HttpServletRequest request) {
        return switch (failure.reason()) {
            case INVALID_INPUT -> invalidInput(request);
            case UNAUTHENTICATED -> problem(HttpStatus.UNAUTHORIZED, ErrorTypes.UNAUTHORIZED,
                    "Authentication is required.", request);
            case FORBIDDEN -> problem(HttpStatus.FORBIDDEN, ErrorTypes.ACCESS_DENIED,
                    "The current assignment scope does not grant permission to publish.", request);
            case UNAVAILABLE -> problem(HttpStatus.NOT_FOUND, ErrorTypes.RESOURCE_NOT_FOUND,
                    "The assignment is unavailable.", request);
            case STALE -> problem(HttpStatus.CONFLICT, ErrorTypes.OPTIMISTIC_LOCK_CONFLICT,
                    "The assignment version is stale. Read the current draft before sending a new command.", request);
            case CONFLICT -> problem(HttpStatus.CONFLICT, ErrorTypes.IDEMPOTENCY_CONFLICT,
                    "The Idempotency-Key was already used with different command inputs.", request);
            case INVALID_REFERENCE -> problem(HttpStatus.UNPROCESSABLE_ENTITY, ErrorTypes.INVALID_ARGUMENT,
                    "A required assignment reference could not be validated for publication.", request);
            case INVALID_FORMAL_POLICY -> formalProblem(failure, request);
            case CAPACITY_FIXED -> validationProblem(failure,
                    "Keep the published participant limit and enforcement mode when publishing a correction.", request);
            case CORRUPT, UNSUPPORTED_TRANSACTION -> problem(HttpStatus.INTERNAL_SERVER_ERROR, ErrorTypes.PROCESSING_FAILED,
                    "The assignment could not be processed.", request);
            case PERSISTENCE_UNAVAILABLE, CAPACITY_UNAVAILABLE -> problem(HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED,
                    "Publication could not be confirmed. Retry with the original Idempotency-Key and request body.", request);
        };
    }

    private ResponseEntity<ProblemDetail> formalProblem(AssignmentPublicationException failure, HttpServletRequest request) {
        String detail = switch (failure.finding()) {
            case RELEASE_RULE_REQUIRED -> "Choose an explicit result release rule before publishing the exam.";
            case CONFLICTING_RELEASE_RULES -> "The policy and assignment specify different release configurations. Resolve the conflict before publishing.";
            case INVALID_RELEASE_RULE -> "Choose a valid manual or scheduled release configuration for this quiz revision.";
            case MANUAL_RELEASE_REQUIRES_ORGANIZATION -> "Manual result release requires an organizational assignment. Choose scheduled release for this personal assignment.";
            case RELEASE_BEFORE_EXAM_CLOSE -> "Results are scheduled before the exam closes. Choose the earliest release time shown or a later time.";
            case INVALID_EXAM_BANK -> "The saved exam revision must contain at least 20 questions using the supported automatic scoring families.";
            case ATTEMPT_POLICY_FIXED -> "The assignment-wide attempt limit and cooldown are fixed after the first committed start or adjustment. Retain both values to publish a correction.";
        };
        return validationProblem(failure, detail, request);
    }

    private ResponseEntity<ProblemDetail> validationProblem(AssignmentPublicationException failure, String detail,
            HttpServletRequest request) {
        var status = HttpStatus.UNPROCESSABLE_ENTITY;
        var body = ProblemDetailBuilder.create(status, ErrorTypes.INVALID_ARGUMENT, status.getReasonPhrase(), detail, request);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).cacheControl(CacheControl.noStore())
                .body(new AssignmentPublishDto.ValidationProblem(body, failure));
    }

    @ExceptionHandler({AssignmentDraftJsonConfig.InvalidAssignmentFields.class, MethodArgumentNotValidException.class,
            HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<ProblemDetail> invalidInput(HttpServletRequest request) {
        try {
            metrics.counter("quizmaker.assignment.publication", "operation", "publish", "outcome", "invalid_request").increment();
        } catch (RuntimeException ignored) {
            // Telemetry cannot change the validation response.
        }
        return problem(HttpStatus.BAD_REQUEST, ErrorTypes.INVALID_ARGUMENT, "The publish request is invalid.", request);
    }

    private ResponseEntity<ProblemDetail> problem(HttpStatus status, URI type, String detail, HttpServletRequest request) {
        ProblemDetail body = ProblemDetailBuilder.create(status, type, status.getReasonPhrase(), detail, request);
        if (status == HttpStatus.UNPROCESSABLE_ENTITY) body = new AssignmentPublishDto.ValidationProblem(body, null);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore()).body(body);
    }
}
