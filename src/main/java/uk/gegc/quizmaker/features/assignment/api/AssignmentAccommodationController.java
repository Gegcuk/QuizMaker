package uk.gegc.quizmaker.features.assignment.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Instant;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAccommodationService;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAccommodationService.Command;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.ReasonCode;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.State;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.Terms;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Code;

import static uk.gegc.quizmaker.features.assignment.api.AssignmentPublishController.IDEMPOTENCY_KEY;
import static uk.gegc.quizmaker.features.assignment.api.AssignmentPublishController.canonicalUuid;
import static uk.gegc.quizmaker.features.assignment.api.AssignmentPublishController.commandId;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.Operation.*;

@RestController
@ConditionalOnProperty(name = {AssignmentDraftController.ENABLED_PROPERTY, AssignmentAccommodationController.ENABLED_PROPERTY},
        havingValue = "true")
@RequestMapping(value = AssignmentAccommodationController.PATH, produces = MediaType.APPLICATION_JSON_VALUE)
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "200", description = "Committed grant version or authorized exact replay.",
        content = @Content(schema = @Schema(implementation = AssignmentAccommodationController.Acknowledgement.class)))
@ApiResponse(responseCode = "400", description = "Invalid input, key, code or validity window.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "401", description = "Authentication required.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "403", description = "Assignment owner lacks accommodation management permission.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "404", description = "Assignment, grant or learner unavailable in the authorized scope.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "409", description = "Stale version, changed command, or conflicting grant state.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "422", description = "The assignment cannot accept this grant change, including an interval that cannot overlap the open exam.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "503", description = "Outcome unavailable. Retry with the original key and body.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
public class AssignmentAccommodationController {
    static final String PATH = AssignmentDraftController.PATH + "/{assignmentId}/accommodation-grants";
    public static final String ENABLED_PROPERTY = "quizmaker.assignments.accommodation-grants-enabled";
    private static final String ACCESS = " Requires ASSIGNMENT_MANAGE_ACCOMMODATIONS in the exact assignment scope. "
            + "Online only. Exact replay uses one UUID Idempotency-Key and the original input, with current access rechecked.";

    private final AssignmentAccommodationService service;

    public AssignmentAccommodationController(AssignmentAccommodationService service) { this.service = service; }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "grantAssignmentAccommodation", summary = "Grant a learner extra time on a published exam",
            description = "Match the current assignment version. The server binds the current publication and quiz revision."
                    + ACCESS)
    public ResponseEntity<Acknowledgement> grant(
            @PathVariable @Parameter(schema = @Schema(type = "string", format = "uuid")) String assignmentId,
            @RequestHeader(IDEMPOTENCY_KEY) @Parameter(description = "One UUID idempotency key.") String[] keys,
            @Valid @RequestBody @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(examples =
                    @ExampleObject(name = "Grant extra time", value = """
                            {"expectedVersion":4,"learnerId":"22222222-2222-4222-8222-222222222222",
                            "code":"EXTRA_TIME_50","effectiveFrom":"2027-01-08T09:00:00Z",
                            "expiresAt":"2027-01-08T11:00:00Z","reason":"APPROVED_ADJUSTMENT"}
                            """))) GrantRequest request) {
        return execute(new Command(canonicalUuid(assignmentId), null, canonicalUuid(request.learnerId()), commandId(keys),
                request.expectedVersion(), GRANT, new Terms(request.code(), request.effectiveFrom(), request.expiresAt()),
                request.reason()));
    }

    @PostMapping(value = "/{grantId}/supersede", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "supersedeAssignmentAccommodation", summary = "Replace the current version of an accommodation grant",
            description = "Match the current grant version. The learner and published exam binding stay fixed." + ACCESS)
    public ResponseEntity<Acknowledgement> supersede(
            @PathVariable @Parameter(schema = @Schema(type = "string", format = "uuid")) String assignmentId,
            @PathVariable @Parameter(schema = @Schema(type = "string", format = "uuid")) String grantId,
            @RequestHeader(IDEMPOTENCY_KEY) @Parameter(description = "One UUID idempotency key.") String[] keys,
            @Valid @RequestBody @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(examples =
                    @ExampleObject(name = "Replace the extra-time setting", value = """
                            {"expectedVersion":1,"code":"EXTRA_TIME_25","effectiveFrom":"2027-01-08T09:00:00Z",
                            "expiresAt":"2027-01-08T11:00:00Z","reason":"ADMINISTRATIVE_CORRECTION"}
                            """))) SupersedeRequest request) {
        return execute(new Command(canonicalUuid(assignmentId), canonicalUuid(grantId), null, commandId(keys),
                request.expectedVersion(), SUPERSEDE, new Terms(request.code(), request.effectiveFrom(), request.expiresAt()),
                request.reason()));
    }

    @PostMapping(value = "/{grantId}/revoke", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "revokeAssignmentAccommodation", summary = "Revoke the current version of an accommodation grant",
            description = "Match the current grant version. Revocation preserves earlier versions and leaves started attempts intact."
                    + ACCESS)
    public ResponseEntity<Acknowledgement> revoke(
            @PathVariable @Parameter(schema = @Schema(type = "string", format = "uuid")) String assignmentId,
            @PathVariable @Parameter(schema = @Schema(type = "string", format = "uuid")) String grantId,
            @RequestHeader(IDEMPOTENCY_KEY) @Parameter(description = "One UUID idempotency key.") String[] keys,
            @Valid @RequestBody @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(examples =
                    @ExampleObject(name = "Revoke the current grant", value = """
                            {"expectedVersion":2,"reason":"NO_LONGER_APPLICABLE"}
                            """))) RevokeRequest request) {
        return execute(new Command(canonicalUuid(assignmentId), canonicalUuid(grantId), null, commandId(keys),
                request.expectedVersion(), REVOKE, null, request.reason()));
    }

    private ResponseEntity<Acknowledgement> execute(Command command) {
        var receipt = service.change(command);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Acknowledgement(receipt.grantId(), receipt.version(), receipt.state()));
    }

    @Schema(name = "AccommodationGrantRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record GrantRequest(@NotNull @Positive Long expectedVersion,
            @NotBlank @Schema(format = "uuid") String learnerId, @NotNull Code code,
            @NotNull @Schema(description = "Inclusive RFC 3339 start with microsecond precision.") Instant effectiveFrom,
            @NotNull @Schema(description = "Exclusive RFC 3339 expiry with microsecond precision.") Instant expiresAt,
            @NotNull ReasonCode reason) {
        @Override public String toString() { return "AccommodationGrantRequest[redacted]"; }
    }

    @Schema(name = "AccommodationSupersedeRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record SupersedeRequest(@NotNull @Positive Long expectedVersion, @NotNull Code code,
            @NotNull @Schema(description = "Inclusive RFC 3339 start with microsecond precision.") Instant effectiveFrom,
            @NotNull @Schema(description = "Exclusive RFC 3339 expiry with microsecond precision.") Instant expiresAt,
            @NotNull ReasonCode reason) {
        @Override public String toString() { return "AccommodationSupersedeRequest[redacted]"; }
    }

    @Schema(name = "AccommodationRevokeRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record RevokeRequest(@NotNull @Positive Long expectedVersion, @NotNull ReasonCode reason) {
        @Override public String toString() { return "AccommodationRevokeRequest[redacted]"; }
    }

    @Schema(name = "AccommodationGrantAcknowledgement")
    public record Acknowledgement(UUID grantId, long version,
            @Schema(description = "State of the committed version. GRANTED also covers future or expired validity windows.") State state) {
        @Override public String toString() { return "AccommodationGrantAcknowledgement[redacted]"; }
    }
}
