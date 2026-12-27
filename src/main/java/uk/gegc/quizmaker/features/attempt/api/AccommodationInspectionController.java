package uk.gegc.quizmaker.features.attempt.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.attempt.application.AccommodationInspectionService;
import uk.gegc.quizmaker.features.attempt.application.AccommodationInspectionService.Source;

@RestController
@Tag(name = "Attempts v2")
@SecurityRequirement(name = "bearerAuth")
@ConditionalOnProperty(name = AccommodationInspectionService.ENABLED, havingValue = "true")
public class AccommodationInspectionController {
    private final AccommodationInspectionService service;

    public AccommodationInspectionController(AccommodationInspectionService service) { this.service = service; }

    @GetMapping(value = "/api/v2/attempts/{attemptId}/accommodation", produces = "application/json")
    @Operation(operationId = "inspectExamAccommodation", summary = "Inspect the timing source for a formal attempt",
            description = "Online support only. Requires current ATTEMPT_ACCOMMODATION_READ in the exact installation, "
                    + "organization, assignment and learner scope. Each read requires local audit. No grant or answer data. "
                    + "No pagination, caching or idempotency key. Independent of result release.")
    @ApiResponse(responseCode = "200", description = "Verified timing source", content = @Content(
            schema = @Schema(implementation = SupportTiming.class), examples = @ExampleObject(value = """
                    {"version":1,"source":"ACCOMMODATION","overlayVersion":1,"nominalSeconds":2700,
                    "effectiveDeadline":"2026-11-06T18:00:00Z"}
                    """)))
    @ApiResponse(responseCode = "400", description = "Invalid identifier", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "404", description = "Attempt or scoped permission unavailable", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "422", description = "Unsupported saved version", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "503", description = "Evidence inconsistent or audit unavailable", content = @Content(
            mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    public ResponseEntity<SupportTiming> inspect(@PathVariable UUID attemptId) {
        var view = service.inspect(attemptId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new SupportTiming(1,
                view.source(), view.overlayVersion(), view.nominalSeconds(), view.effectiveDeadline()));
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "ExamAccommodationInspection")
    public record SupportTiming(@Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "1", maximum = "1") int version,
            @NotNull Source source, @Schema(description = "Present only for a captured increase.") Integer overlayVersion,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Original seconds before the close cap.") long nominalSeconds,
            @NotNull @Schema(description = "Current UTC deadline including authorized extensions.") Instant effectiveDeadline) {
        @Override public String toString() { return "ExamAccommodationInspection[redacted]"; }
    }
}
