package uk.gegc.quizmaker.features.recording.api;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Rejected;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.problem.ProblemDetailBuilder;

import java.net.URI;

@RestControllerAdvice(assignableTypes = RecordingUploadController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty(name = RecordingUploadController.ENABLED, havingValue = "true")
@Slf4j
class RecordingUploadErrorHandler {
    @ExceptionHandler(RecordingUploadController.UnsupportedRecording.class)
    ResponseEntity<ProblemDetail> unsupported(HttpServletRequest request) {
        return problem(request, HttpStatus.UNSUPPORTED_MEDIA_TYPE, ErrorTypes.UNSUPPORTED_FILE_TYPE,
                "Unsupported recording type");
    }

    @ExceptionHandler(Rejected.class)
    ResponseEntity<ProblemDetail> rejected(Rejected failure, HttpServletRequest request) {
        return switch (failure.reason()) {
            case INVALID_INPUT -> problem(request, HttpStatus.BAD_REQUEST, ErrorTypes.INVALID_ARGUMENT,
                    "Provide one commandId UUID and one nonempty recording file");
            case TOO_LARGE -> problem(request, HttpStatus.PAYLOAD_TOO_LARGE, ErrorTypes.RECORDING_SIZE_LIMIT_EXCEEDED,
                    "Recording or request exceeds the upload limit");
            case DENIED -> problem(request, HttpStatus.FORBIDDEN, ErrorTypes.ACCESS_DENIED,
                    "Recording access denied");
            case CONFLICT -> problem(request, HttpStatus.CONFLICT, ErrorTypes.IDEMPOTENCY_CONFLICT,
                    "Command already used for a different submission");
            case BUSY -> problem(request, HttpStatus.CONFLICT, ErrorTypes.RECORDING_UPLOAD_BUSY,
                    "Upload in progress. Retry the same submission later");
            case LIMIT -> problem(request, HttpStatus.TOO_MANY_REQUESTS, ErrorTypes.RECORDING_LIMIT_REACHED,
                    "Unconfirmed recording limit reached");
            case UNAVAILABLE, INVALID_EVIDENCE, EXPIRED, CALLER_TRANSACTION ->
                    problem(request, HttpStatus.SERVICE_UNAVAILABLE, ErrorTypes.PROCESSING_FAILED,
                            "Recording admission unavailable. Retry the same submission later");
        };
    }

    private ResponseEntity<ProblemDetail> problem(HttpServletRequest request, HttpStatus status, URI type, String detail) {
        log.debug("Recording upload outcome={}", type);
        var problem = ProblemDetailBuilder.create(status, type, status.getReasonPhrase(), detail, request);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore().cachePrivate()).body(problem);
    }
}
