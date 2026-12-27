package uk.gegc.quizmaker.features.assignment.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAccommodationQueryService;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAccommodationQueryService.Grant;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.State;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Code;

import static uk.gegc.quizmaker.features.assignment.api.AssignmentPublishController.canonicalUuid;
import static uk.gegc.quizmaker.features.assignment.application.AssignmentAccommodationQueryService.DEFAULT_LIMIT;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.INVALID_INPUT;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;

@RestController
@ConditionalOnProperty(name = {AssignmentDraftController.ENABLED_PROPERTY, AssignmentAccommodationController.ENABLED_PROPERTY},
        havingValue = "true")
@RequestMapping(value = AssignmentAccommodationController.PATH, produces = MediaType.APPLICATION_JSON_VALUE)
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "400", description = "Malformed ID, invalid or repeated parameter, or invalidated cursor.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "401", description = "Authentication required.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "404", description = "Unavailable in the current scope, including insufficient permission.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "503", description = "Grant evidence or mandatory local audit unavailable. No data returned.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
public class AssignmentAccommodationQueryController {
    private static final String ACCESS = """
            Online only. Requires ASSIGNMENT_MANAGE_ACCOMMODATIONS for this assignment, current organization
            and roster access. Applies to the current exam publication. No participant self-service.
            Each request rechecks access. Successful reads and scoped denials are audited locally.
            No reasons, command details or medical information. Responses must not be cached.
            """;
    private static final String EXAMPLE = """
            {"grantId":"11111111-1111-4111-8111-111111111111","version":2,
             "learnerId":"22222222-2222-4222-8222-222222222222","state":"GRANTED","code":"EXTRA_TIME_25",
             "effectiveFrom":"2027-01-08T09:00:00Z","expiresAt":"2027-01-08T11:00:00Z"}
            """;
    private static final Set<String> FILTERS = Set.of("learnerId", "limit", "cursor");
    private final AssignmentAccommodationQueryService queries;

    public AssignmentAccommodationQueryController(AssignmentAccommodationQueryService queries) {
        this.queries = queries;
    }

    @GetMapping("/{grantId}")
    @Operation(operationId = "getAssignmentAccommodation", summary = "Read the latest version of an exam grant",
            description = ACCESS)
    @ApiResponse(responseCode = "200", description = "Latest recorded grant, including a revocation.",
            content = @Content(schema = @Schema(implementation = View.class),
                    examples = @ExampleObject(name = "Revised grant", value = EXAMPLE)))
    public ResponseEntity<View> get(
            @PathVariable @Parameter(schema = @Schema(type = "string", format = "uuid")) String assignmentId,
            @PathVariable @Parameter(schema = @Schema(type = "string", format = "uuid")) String grantId,
            HttpServletRequest request) {
        require(request.getParameterMap().isEmpty(), INVALID_INPUT);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(View.from(queries.get(canonicalUuid(assignmentId), canonicalUuid(grantId))));
    }

    @GetMapping
    @Operation(operationId = "listAssignmentAccommodations", summary = "List the latest versions of exam grants",
            description = ACCESS + """
                    Ordered by unsigned grant UUID ascending. One row per grant, including revoked and expired grants.
                    Each page uses the latest committed versions. Changes never move a grant. New grants before the
                    cursor require a fresh traversal. Omitted nextCursor means the end. Repeat each filter unchanged.
                    A changed publication, actor or learner filter invalidates the cursor. Restart without a cursor.
                    """, parameters = {
            @Parameter(name = "learnerId", in = ParameterIn.QUERY, description = "Restrict to a currently eligible roster member.",
                    schema = @Schema(type = "string", format = "uuid")),
            @Parameter(name = "limit", in = ParameterIn.QUERY, description = "Maximum grants in this page.",
                    schema = @Schema(type = "integer", minimum = "1", maximum = "50", defaultValue = "20")),
            @Parameter(name = "cursor", in = ParameterIn.QUERY, description = "Opaque nextCursor from the previous page.",
                    schema = @Schema(type = "string", minLength = 64, maxLength = 64))})
    @ApiResponse(responseCode = "200", description = "Current page, possibly empty.",
            content = @Content(schema = @Schema(implementation = Page.class),
                    examples = @ExampleObject(name = "Last page", value = "{\"items\":[" + EXAMPLE + "]}")))
    public ResponseEntity<Page> list(
            @PathVariable @Parameter(schema = @Schema(type = "string", format = "uuid")) String assignmentId,
            HttpServletRequest request) {
        var parameters = request.getParameterMap();
        require(FILTERS.containsAll(parameters.keySet())
                && parameters.values().stream().allMatch(values -> values.length == 1), INVALID_INPUT);
        String learner = request.getParameter("learnerId");
        String limit = request.getParameter("limit");
        require(limit == null || limit.matches("[1-9][0-9]?"), INVALID_INPUT);
        var result = queries.list(canonicalUuid(assignmentId), learner == null ? null : canonicalUuid(learner),
                limit == null ? DEFAULT_LIMIT : Integer.parseInt(limit), request.getParameter("cursor"));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Page(result.items().stream().map(View::from).toList(), result.nextCursor()));
    }

    @Schema(name = "AccommodationGrantView")
    public record View(@NotNull UUID grantId, long version, @NotNull UUID learnerId,
            @NotNull @Schema(description = "Recorded state. GRANTED can be future or expired.") State state,
            @NotNull Code code, @NotNull @Schema(description = "Inclusive start in UTC.") Instant effectiveFrom,
            @NotNull @Schema(description = "Exclusive end in UTC.") Instant expiresAt) {
        static View from(Grant grant) {
            return new View(grant.grantId(), grant.version(), grant.learnerId(), grant.state(), grant.code(),
                    grant.effectiveFrom(), grant.expiresAt());
        }
        @Override public String toString() { return "AccommodationGrantView[redacted]"; }
    }

    @Schema(name = "AccommodationGrantPage")
    public record Page(@NotNull List<View> items, @JsonInclude(JsonInclude.Include.NON_NULL) String nextCursor) {
        @Override public String toString() { return "AccommodationGrantPage[redacted]"; }
    }
}
