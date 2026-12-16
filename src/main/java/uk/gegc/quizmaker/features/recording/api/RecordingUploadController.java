package uk.gegc.quizmaker.features.recording.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.Part;
import lombok.RequiredArgsConstructor;
import org.apache.tomcat.util.http.fileupload.MultipartStream;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.conversion.config.RecordingLimitsProperties;
import uk.gegc.quizmaker.features.conversion.config.RecordingMimeProperties;
import uk.gegc.quizmaker.features.recording.api.RecordingStatusController.RecordingProblem;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Rejected;
import uk.gegc.quizmaker.features.recording.application.RecordingInspectionService.Media;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collection;
import java.util.UUID;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;
import static org.springframework.http.MediaType.*;
import static uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Failure.*;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = RecordingUploadController.ENABLED, havingValue = "true")
@SecurityRequirement(name = "bearerAuth")
public class RecordingUploadController {
    public static final String ENABLED = "quizmaker.recordings.upload-enabled";
    public static final String PATH = "/api/v1/recordings";

    private final RecordingAdmissionService admissions;
    private final RecordingMimeProperties types;
    private final RecordingLimitsProperties limits;

    @PostMapping(path = PATH, produces = APPLICATION_JSON_VALUE)
    @Operation(operationId = "uploadRecording", tags = "Recordings", summary = "Submit a private recording for inspection",
            description = """
            Online only. Requires current TRANSCRIPTION_CREATE and server-resolved owner and scope.
            Send exactly one commandId and one file. Use a nonempty multipart boundary and a complete
            closing delimiter. The servlet parser may return both parts even with an incomplete closing
            delimiter. The receipt counts the parsed file bytes. No query parameters. Maximum 250000000 file bytes,
            250065536 request bytes. Default declarations: .mp3 audio/mpeg, .m4a audio/mp4, .wav audio/wav,
            .mp4 video/mp4 or audio/mp4, .webm video/webm or audio/webm. Use bare MIME types.
            An installation can restrict this list. Content, audio tracks and the 120 minute duration limit
            are checked later. An invalid recording can still have an admission receipt.
            No QUIZ_CREATE, funds check, reservation, transcription or quiz generation at admission.
            After response loss retry with the same UUID, bytes, format and MIME. Case is normalized.
            Current access is required even for replay. An exact retry returns the original receipt even
            at quota or after expiry. It never renews access, extends expiry or queues another inspection.
            """, requestBody = @RequestBody(required = true, content = @Content(mediaType = MULTIPART_FORM_DATA_VALUE,
                    schema = @Schema(implementation = RecordingUploadRequest.class))))
    @ApiResponse(responseCode = "202", description = "Private, no-store admission receipt. Not current progress.",
            content = @Content(mediaType = APPLICATION_JSON_VALUE, schema = @Schema(implementation = RecordingUploadReceipt.class),
                    examples = @ExampleObject(value = """
                            {"recordingId":"b6a60c4c-9e64-40a7-9071-3cbb94830d13","uploadedAt":"2026-12-14T14:00:00Z",
                             "expiresAt":"2026-12-15T14:00:00Z","bytes":200000000}
                            """)))
    @ApiResponse(responseCode = "400", description = "invalid-argument — missing or empty boundary, malformed form detected by the parser, missing or duplicate part, invalid UUID or empty file",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = RecordingProblem.class)))
    @ApiResponse(responseCode = "401", description = "unauthorized — authentication required",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = RecordingProblem.class)))
    @ApiResponse(responseCode = "403", description = "access-denied — transcription permission or current scope denied",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = RecordingProblem.class)))
    @ApiResponse(responseCode = "409", description = "idempotency-conflict — changed submission, or recording-upload-busy — retry the identical request later",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = RecordingProblem.class)))
    @ApiResponse(responseCode = "413", description = "recording-size-limit-exceeded — file or request too large",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = RecordingProblem.class)))
    @ApiResponse(responseCode = "415", description = "unsupported-file-type — unsupported file declaration or request media type",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = RecordingProblem.class),
                    examples = @ExampleObject(value = """
                            {"type":"https://quizzence.com/docs/errors/unsupported-file-type","title":"Unsupported Media Type",
                             "status":415,"detail":"Unsupported recording type","instance":"/api/v1/recordings",
                             "timestamp":"2026-12-14T14:00:00Z"}
                            """)))
    @ApiResponse(responseCode = "429", description = "recording-limit-reached — unconfirmed recording quota full (default three per account)",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = RecordingProblem.class)))
    @ApiResponse(responseCode = "503", description = "processing-failed — admission unavailable or uncertain. Retry with the original command and file.",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = RecordingProblem.class)))
    public ResponseEntity<RecordingUploadReceipt> upload(HttpServletRequest request) {
        // A consumes mismatch would be handled before controller-scoped advice, with a generic error.
        String type = request.getContentType();
        if (type == null || !MULTIPART_FORM_DATA_VALUE.equalsIgnoreCase(type.split(";", 2)[0].strip())) {
            throw new UnsupportedRecording();
        }
        if (request.getQueryString() != null) throw new Rejected(INVALID_INPUT);
        if (request.getContentLengthLong() > limits.maxBytes() + RecordingUploadTransport.ENVELOPE_BYTES) {
            throw new Rejected(TOO_LARGE);
        }
        requireBoundary(type);
        var parts = parts(request);
        if (parts.size() != 2) throw new Rejected(INVALID_INPUT);
        Part file = required(parts, "file");
        Part command = required(parts, "commandId");
        if (file.getSize() == 0 || file.getSubmittedFileName() == null || command.getSubmittedFileName() != null
                || command.getSize() != 36) throw new Rejected(INVALID_INPUT);
        if (file.getSize() > limits.maxBytes()) throw new Rejected(TOO_LARGE);

        var format = RecordingMimeProperties.declaredFormat(file.getSubmittedFileName());
        if (file.getHeaders("Content-Type").size() != 1 || !types.allows(format, file.getContentType())) {
            throw new UnsupportedRecording();
        }
        try (var field = command.getInputStream(); var stream = file.getInputStream()) {
            var id = commandId(new String(field.readNBytes(37), StandardCharsets.US_ASCII));
            var receipt = admissions.admitForInspection(id, stream, new Media(format, file.getContentType()));
            var source = receipt.source();
            return ResponseEntity.accepted().cacheControl(CacheControl.noStore().cachePrivate())
                    .body(new RecordingUploadReceipt(source.recordingId(), source.uploadedAt(),
                            receipt.expiresAt(), receipt.bytes()));
        } catch (Rejected failure) {
            // A failed stream close can attach a suppressed exception with a private path.
            throw new Rejected(failure.reason());
        } catch (IOException failure) {
            throw new Rejected(UNAVAILABLE);
        }
    }

    private static void requireBoundary(String type) {
        String boundary;
        try {
            boundary = MediaType.parseMediaType(type).getParameter("boundary");
        } catch (IllegalArgumentException malformed) {
            throw new Rejected(INVALID_INPUT);
        }
        if (boundary != null && boundary.length() >= 2 && boundary.startsWith("\"") && boundary.endsWith("\"")) {
            boundary = boundary.substring(1, boundary.length() - 1);
        }
        if (boundary == null || boundary.isBlank()) throw new Rejected(INVALID_INPUT);
    }

    private static Collection<Part> parts(HttpServletRequest request) {
        try {
            return request.getParts();
        } catch (IllegalStateException tooLarge) {
            throw new Rejected(TOO_LARGE);
        } catch (ServletException malformed) {
            throw new Rejected(INVALID_INPUT);
        } catch (IOException failure) {
            // Tomcat wraps both malformed parts and temporary-file I/O in FileUploadException.
            var cause = NestedExceptionUtils.getMostSpecificCause(failure);
            if (cause instanceof MultipartStream.MalformedStreamException
                    || cause instanceof MultipartStream.IllegalBoundaryException) {
                throw new Rejected(INVALID_INPUT);
            }
            throw new Rejected(UNAVAILABLE);
        }
    }

    private static Part required(Collection<Part> parts, String name) {
        return parts.stream().filter(part -> name.equals(part.getName())).findFirst()
                .orElseThrow(() -> new Rejected(INVALID_INPUT));
    }

    private static UUID commandId(String value) {
        try {
            var id = UUID.fromString(value);
            if (id.toString().equalsIgnoreCase(value)) return id;
        } catch (IllegalArgumentException malformed) {
            // Never expose the supplied command or parser exception.
        }
        throw new Rejected(INVALID_INPUT);
    }

    static final class UnsupportedRecording extends RuntimeException { }

    public record RecordingUploadRequest(
            @Schema(requiredMode = REQUIRED, example = "f74cb0ab-bb48-490d-afb7-c50c6b0ef71e") UUID commandId,
            @Schema(requiredMode = REQUIRED, type = "string", format = "binary",
                    description = "One nonempty recording with a filename and matching Content-Type, up to 250000000 bytes.")
            String file) { }

    public record RecordingUploadReceipt(
            @Schema(requiredMode = REQUIRED) UUID recordingId,
            @Schema(requiredMode = REQUIRED) Instant uploadedAt,
            @Schema(requiredMode = REQUIRED, description = "Original unconfirmed deadline, 24 hours after upload.") Instant expiresAt,
            @Schema(requiredMode = REQUIRED, minimum = "1", maximum = "250000000") long bytes) {
        @Override public String toString() { return "RecordingUploadReceipt[redacted]"; }
    }
}
