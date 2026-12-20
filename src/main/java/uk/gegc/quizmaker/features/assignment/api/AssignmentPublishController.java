package uk.gegc.quizmaker.features.assignment.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.assignment.application.AssignmentPublicationService;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Publish;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;

import java.util.UUID;

import static uk.gegc.quizmaker.features.assignment.api.AssignmentPublishDto.*;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.INVALID_INPUT;

@RestController
@ConditionalOnProperty(name = {AssignmentDraftController.ENABLED_PROPERTY, AssignmentPublishController.ENABLED_PROPERTY},
        havingValue = "true")
@RequestMapping(value = AssignmentDraftController.PATH, produces = MediaType.APPLICATION_JSON_VALUE)
@SecurityRequirement(name = "bearerAuth")
public class AssignmentPublishController {
    public static final String ENABLED_PROPERTY = "quizmaker.assignments.publication-enabled";
    static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    private static final String VERSION_EXAMPLE = """
            {"assignmentId":"44444444-4444-4444-8444-444444444444",
             "publicationId":"77777777-7777-4777-8777-777777777777", "version":8, "publicationNumber":1,
             "quizRevisionId":"22222222-2222-4222-8222-222222222222", "publishedAt":"2026-12-01T10:00:00Z",
             "validationFindings":[]}
            """;

    private static final String FORMAL_VERSION_EXAMPLE = """
            {"assignmentId":"44444444-4444-4444-8444-444444444444",
             "publicationId":"77777777-7777-4777-8777-777777777777","version":8,"publicationNumber":1,
             "quizRevisionId":"22222222-2222-4222-8222-222222222222","publishedAt":"2026-12-01T10:00:00Z",
             "validationFindings":[],"formalExam":{"presetId":"FORMAL_EXAM","presetVersion":1,"questionCount":20,
              "selectionVersion":"selection-seed-v1","durationSeconds":1800,"passBasisPoints":7000,"attemptLimit":1,
              "cooldownSeconds":0,"examTimeZone":"Europe/London","closesAt":"2026-12-18T18:00:00Z",
              "release":{"configurationId":"88888888-8888-4888-8888-888888888888","publicationVersion":1,
               "ruleVersion":1,"source":"POLICY","trigger":"SCHEDULED","categories":["TOTAL_SCORE","PASS_FAIL"],
               "schedule":{"instant":"2026-12-18T18:00:00Z","localTime":"2026-12-18T18:00:00","zoneId":"Europe/London","offset":"Z"}}}}
            """;
    private static final String EARLY_RELEASE_EXAMPLE = """
            {"type":"https://quizzence.com/docs/errors/invalid-argument","title":"Unprocessable Entity","status":422,
             "detail":"Results are scheduled before the exam closes. Choose the earliest release time shown or a later time.",
             "validationFindings":["RELEASE_BEFORE_EXAM_CLOSE"],
             "releaseTimeFinding":{"field":"release.schedule.localTime","earliestReleaseAt":"2026-12-18T18:00:00Z",
              "examTimeZone":"Europe/London"}}
            """;
    private static final String PERSONAL_MANUAL_RELEASE_EXAMPLE = """
            {"type":"https://quizzence.com/docs/errors/invalid-argument","title":"Unprocessable Entity","status":422,
             "detail":"Manual result release requires an organizational assignment. Choose scheduled release for this personal assignment.",
             "validationFindings":["MANUAL_RELEASE_REQUIRES_ORGANIZATION"]}
            """;
    private static final String CAPACITY_FIXED_EXAMPLE = """
            {"type":"https://quizzence.com/docs/errors/invalid-argument","title":"Unprocessable Entity","status":422,
             "detail":"Keep the published participant limit and enforcement mode when publishing a correction.",
             "validationFindings":["CAPACITY_FIXED"]}
            """;

    private final AssignmentPublicationService assignments;

    public AssignmentPublishController(AssignmentPublicationService assignments) {
        this.assignments = assignments;
    }

    @PostMapping(value = "/{assignmentId}/publish", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "publishAssignmentDraft", summary = "Publish a private assignment draft",
            description = "Requires an active authenticated account with current ASSIGNMENT_PUBLISH for this assignment "
                    + "through scoped ownership authority or an active assignment-scoped management grant. "
                    + "The expected version refers to the assignment, independently of the publication number. "
                    + "Publishing the same draft with a fresh key and current version reuses its publication. "
                    + "After an uncertain write, retry with the original assignment ID, Idempotency-Key and body. "
                    + "An authorized exact replay returns the original acknowledgement, even after a later publication. "
                    + "Online only. Supports FREE_PRACTICE/v1, rostered FORMAL_EXAM/v1, ASSIGNED_SCENARIO/v1 and ASSIGNED_COMPLETION_ACTIVITY/v1. "
                    + "An assigned scenario uses the exact scenario revision and the saved closing instant as the attempt deadline. "
                    + "A completion activity captures its exact publication and an authenticated roster. The closing instant gates new starts. "
                    + "Publish a formal exam with one explicit revision-bound manual or scheduled release rule. "
                    + "Manual release requires an organizational assignment. Personal assignments require scheduled release. "
                    + "A scheduled instant must be at or after close. The first committed start or adjustment fixes the base attempt limit and cooldown. "
                    + "Corrections must keep the previously published participant limit and enforcement mode. Changing either returns 422 with CAPACITY_FIXED. "
                    + "Publication stores the policy and release evidence without executing either.",
            parameters = @Parameter(name = IDEMPOTENCY_KEY, in = ParameterIn.HEADER, required = true,
                    description = "One UUID per command. Reuse it with identical input for an exact retry.",
                    schema = @Schema(type = "string", format = "uuid"), example = "55555555-5555-4555-8555-555555555555"))
    @ApiResponse(responseCode = "200", description = "Immutable publication summary and validation findings.",
            content = @Content(schema = @Schema(implementation = View.class),
                    examples = {@ExampleObject(name = "Publication acknowledgement", value = VERSION_EXAMPLE),
                            @ExampleObject(name = "Formal exam publication", value = FORMAL_VERSION_EXAMPLE)}))
    @ApiResponse(responseCode = "400", description = "Malformed request, invalid ID or missing Idempotency-Key.",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "401", description = "Authentication required.",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "403", description = "A verified owner in the assignment scope lacks ASSIGNMENT_PUBLISH.",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "404", description = "Assignment absent or unavailable to the current actor and scope.",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "409", description = "Stale assignment version or a key already used with different command input.",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "422", description = "The draft could not be published, including a change to published capacity.",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ValidationProblem.class),
                    examples = {@ExampleObject(name = "Release scheduled before exam close", value = EARLY_RELEASE_EXAMPLE),
                            @ExampleObject(name = "Manual release on a personal assignment", value = PERSONAL_MANUAL_RELEASE_EXAMPLE),
                            @ExampleObject(name = "Change to published capacity", value = CAPACITY_FIXED_EXAMPLE)}))
    @ApiResponse(responseCode = "500", description = "Retained assignment evidence is inconsistent.",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "503", description = "Publication could not be confirmed. Retry with the original key and body.",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    public ResponseEntity<View> publish(@PathVariable
            @Parameter(schema = @Schema(type = "string", format = "uuid")) String assignmentId,
            @Parameter(hidden = true) @RequestHeader(name = IDEMPOTENCY_KEY, required = false) String[] keys,
            @Valid @RequestBody @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(
                    schema = @Schema(implementation = Request.class),
                    examples = @ExampleObject(name = "Publish assignment at version seven", value = "{\"expectedVersion\":7}")))
            Request request) {
        var command = new Publish(canonicalUuid(assignmentId), request.expectedVersion(), commandId(keys));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(View.from(assignments.publish(command)));
    }

    static UUID commandId(String[] values) {
        if (values == null || values.length != 1) throw new AssignmentPublicationException(INVALID_INPUT);
        return canonicalUuid(values[0]);
    }

    static UUID canonicalUuid(String value) {
        try {
            var id = UUID.fromString(value);
            if (id.toString().equalsIgnoreCase(value)) return id;
        } catch (IllegalArgumentException invalid) {
            // Report the same validation error for all malformed identifiers.
        }
        throw new AssignmentPublicationException(INVALID_INPUT);
    }
}
