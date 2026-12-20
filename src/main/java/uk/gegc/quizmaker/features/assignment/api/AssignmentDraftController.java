package uk.gegc.quizmaker.features.assignment.api;

import io.swagger.v3.oas.annotations.Operation;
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
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.assignment.application.AssignmentPublicationService;

import java.net.URI;
import java.util.UUID;

import static uk.gegc.quizmaker.features.assignment.api.AssignmentDraftDto.*;

@RestController
@ConditionalOnProperty(name = AssignmentDraftController.ENABLED_PROPERTY, havingValue = "true")
@RequestMapping(value = AssignmentDraftController.PATH, produces = MediaType.APPLICATION_JSON_VALUE)
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "400", description = "Malformed request, invalid ID or missing required field.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "401", description = "Authentication required.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "404", description = "Assignment absent or unavailable to the current actor and scope.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "500", description = "Retained assignment evidence is inconsistent.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "503", description = "Draft storage or a required source is unavailable.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
public class AssignmentDraftController {
    public static final String ENABLED_PROPERTY = "quizmaker.assignments.drafts-enabled";
    static final String PATH = "/api/v1/assignments";
    private static final String DRAFT = "/{assignmentId}/draft";

    private static final String CONFIGURATION_EXAMPLE = """
            {
              "scope": {"kind": "PERSONAL", "organizationId": null},
              "quizRevisionId": "22222222-2222-4222-8222-222222222222",
              "contentSchemaVersion": 1,
              "policy": {"schemaVersion": 1, "presetId": "FREE_PRACTICE", "presetVersion": 1},
              "audience": {"schemaVersion": 1, "kind": "ROSTER",
                "sourceVersionId": "33333333-3333-4333-8333-333333333333", "memberIds": []},
              "availability": {"opensAt": "2026-12-08T09:00:00Z", "closesAt": null},
              "capacity": {"limit": null, "enforcement": null},
              "guests": {"enabled": false, "displayName": "NONE", "email": "NONE"}
            }
            """;
    private static final String CREATE_EXAMPLE = """
            {"assignmentId": "44444444-4444-4444-8444-444444444444",
             "commandId": "55555555-5555-4555-8555-555555555555", "configuration":
            """ + CONFIGURATION_EXAMPLE + "}";
    private static final String FORMAL_CREATE_EXAMPLE = """
            {"assignmentId":"44444444-4444-4444-8444-444444444444",
             "commandId":"55555555-5555-4555-8555-555555555555",
             "configuration":{
               "scope":{"kind":"PERSONAL"},
               "quizRevisionId":"22222222-2222-4222-8222-222222222222","contentSchemaVersion":1,
               "policy":{"schemaVersion":1,"presetId":"FORMAL_EXAM","presetVersion":1,
                 "formalExam":{"attemptLimit":1,"cooldownSeconds":0,"examTimeZone":"Europe/London",
                   "policyReleaseConfigurationId":"88888888-8888-4888-8888-888888888888"}},
               "audience":{"schemaVersion":1,"kind":"ROSTER","sourceVersionId":"33333333-3333-4333-8333-333333333333",
                 "memberIds":["66666666-6666-4666-8666-666666666666"]},
               "availability":{"opensAt":"2026-12-18T09:00:00Z","closesAt":"2026-12-18T18:00:00Z"},
               "capacity":{},"guests":{"enabled":false,"displayName":"NONE","email":"NONE"}
             }}
            """;
    private static final String REPLACE_EXAMPLE = """
            {"commandId": "66666666-6666-4666-8666-666666666666", "expectedVersion": 1, "configuration":
            """ + CONFIGURATION_EXAMPLE + "}";
    private static final String SCENARIO_CREATE_EXAMPLE = """
            {"assignmentId":"44444444-4444-4444-8444-444444444444",
             "commandId":"55555555-5555-4555-8555-555555555555",
             "configuration":{
               "scope":{"kind":"PERSONAL"},
               "quizRevisionId":"22222222-2222-4222-8222-222222222222","contentSchemaVersion":4,
               "policy":{"schemaVersion":1,"presetId":"ASSIGNED_SCENARIO","presetVersion":1,
                 "scenario":{"attemptLimit":1,"requireAllAnswers":true}},
               "audience":{"schemaVersion":1,"kind":"ROSTER","sourceVersionId":"33333333-3333-4333-8333-333333333333",
                 "memberIds":["66666666-6666-4666-8666-666666666666"]},
               "availability":{"closesAt":"2026-12-19T18:00:00Z"},
               "capacity":{},"guests":{"enabled":false,"displayName":"NONE","email":"NONE"}
             }}
            """;
    private static final String ACTIVITY_CREATE_EXAMPLE = """
            {"assignmentId":"44444444-4444-4444-8444-444444444444",
             "commandId":"55555555-5555-4555-8555-555555555555",
             "configuration":{
               "scope":{"kind":"PERSONAL"},
               "quizRevisionId":"22222222-2222-4222-8222-222222222222","contentSchemaVersion":1,
               "policy":{"schemaVersion":1,"presetId":"ASSIGNED_COMPLETION_ACTIVITY","presetVersion":1,
                 "completionActivityPublicationId":"11111111-1111-4111-8111-111111111111"},
               "audience":{"schemaVersion":1,"kind":"ROSTER","sourceVersionId":"33333333-3333-4333-8333-333333333333",
                 "memberIds":["66666666-6666-4666-8666-666666666666"]},
               "availability":{"closesAt":"2026-12-22T18:00:00Z"},
               "capacity":{},"guests":{"enabled":false,"displayName":"NONE","email":"NONE"}
             }}
            """;
    private static final String VIEW_EXAMPLE = """
            {"assignmentId": "44444444-4444-4444-8444-444444444444",
             "draftId": "77777777-7777-4777-8777-777777777777", "version": 1, "draftNumber": 1,
             "recordedAt": "2026-12-01T10:00:00Z", "configuration":
            """ + CONFIGURATION_EXAMPLE + "}";
    private static final String DRAFT_AUTHORITY = "Requires an active authenticated account with current ASSIGNMENT_CREATE "
            + "for this assignment through scoped ownership authority or an active assignment-scoped management grant. ";
    private static final String RETRY = "Retry an uncertain outcome with the same command ID and identical input. "
            + "An authorized exact replay returns the original draft and assignment version. ";

    private final AssignmentPublicationService assignments;

    public AssignmentDraftController(AssignmentPublicationService assignments) {
        this.assignments = assignments;
    }

    @PostMapping(value = "/drafts", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Create a private assignment draft",
            description = "Requires an active authenticated account with current ASSIGNMENT_CREATE in the requested scope. "
                    + "The client supplies a new assignment ID, and the creator becomes its owner. "
                    + "The server verifies the scope, exact content, policy and audience. The draft cannot be used to start "
                    + "an attempt. A replay of creation requires current ownership and scoped authority. " + RETRY)
    @ApiResponse(responseCode = "201", description = "Original draft acknowledgement with its Location.",
            headers = @io.swagger.v3.oas.annotations.headers.Header(name = "Location",
                    schema = @Schema(type = "string", format = "uri-reference")),
            content = @Content(schema = @Schema(implementation = View.class),
                    examples = @ExampleObject(name = "Private draft acknowledgement", value = VIEW_EXAMPLE)))
    @ApiResponse(responseCode = "409", description = "Assignment version conflict or command ID used with different inputs.",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "422", description = "Unsupported or invalid draft configuration or unavailable exact reference.",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    public ResponseEntity<View> create(@Valid @RequestBody
            @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(
                    schema = @Schema(implementation = CreateRequest.class),
                    examples = {@ExampleObject(name = "Create a draft", value = CREATE_EXAMPLE),
                            @ExampleObject(name = "Formal exam", value = FORMAL_CREATE_EXAMPLE),
                            @ExampleObject(name = "Assigned scenario", value = SCENARIO_CREATE_EXAMPLE),
                            @ExampleObject(name = "Assigned completion activity", value = ACTIVITY_CREATE_EXAMPLE)}))
            CreateRequest request) {
        var view = View.from(assignments.create(request.command()));
        return ResponseEntity.created(URI.create(PATH + "/" + view.assignmentId() + "/draft"))
                .cacheControl(CacheControl.noStore()).body(view);
    }

    @PutMapping(value = DRAFT, consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Replace the private assignment draft",
            description = DRAFT_AUTHORITY + "Send the complete configuration and current assignment version. "
                    + "The persisted scope governs authorization and cannot be replaced here. Published versions remain immutable. "
                    + RETRY)
    @ApiResponse(responseCode = "200", description = "Original draft acknowledgement.",
            content = @Content(schema = @Schema(implementation = View.class)))
    @ApiResponse(responseCode = "409", description = "Stale assignment version or command ID used with different inputs.",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "422", description = "Unsupported or invalid draft configuration or unavailable exact reference.",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    public ResponseEntity<View> replace(@PathVariable UUID assignmentId, @Valid @RequestBody
            @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(
                    schema = @Schema(implementation = ReplaceRequest.class),
                    examples = @ExampleObject(name = "Replace version one", value = REPLACE_EXAMPLE)))
            ReplaceRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(View.from(assignments.save(request.command(assignmentId))));
    }

    @GetMapping(DRAFT)
    @Operation(summary = "Read the current private assignment draft",
            description = DRAFT_AUTHORITY + "Returns the draft and the version needed to replace it. Online access only.")
    @ApiResponse(responseCode = "200", description = "Current draft.", content = @Content(
            schema = @Schema(implementation = View.class),
            examples = @ExampleObject(name = "Current private draft", value = VIEW_EXAMPLE)))
    public ResponseEntity<View> read(@PathVariable UUID assignmentId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(View.from(assignments.draft(assignmentId)));
    }
}
