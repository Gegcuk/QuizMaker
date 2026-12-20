package uk.gegc.quizmaker.features.quiz.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.attempt.api.dto.AcceptResponseRequest;
import uk.gegc.quizmaker.features.attempt.api.dto.AttemptFormResponse;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.application.QuizScenarioAuthoring;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraph;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioPredicate;
import uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@Tag(name = "Quizzes")
@SecurityRequirement(name = "bearerAuth")
@RequestMapping(value = "/api/v1/quizzes/{quizId}/publications/scenarios", consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = MediaType.APPLICATION_JSON_VALUE)
@ApiResponse(responseCode = "400", description = "Malformed or invalid request",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuizScenarioAuthoringController.ScenarioProblem.class)))
@ApiResponse(responseCode = "401", description = "Authentication required",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "404", description = "Quiz, publication or current author authority unavailable",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuizScenarioAuthoringController.ScenarioProblem.class)))
@ApiResponse(responseCode = "422", description = "Invalid graph, question contract or preview path",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuizScenarioAuthoringController.ScenarioProblem.class)))
@ApiResponse(responseCode = "500", description = "Invalid stored evidence or internal failure",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuizScenarioAuthoringController.ScenarioProblem.class)))
@ApiResponse(responseCode = "503", description = "Storage unavailable. For publication, retry the same command ID and body.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuizScenarioAuthoringController.ScenarioProblem.class)))
public class QuizScenarioAuthoringController {
    private static final String PUBLISH_EXAMPLE = """
            {"version":1,"baseRevisionId":"11111111-1111-4111-8111-111111111111","expectedPublicationVersion":1,
             "commandId":"22222222-2222-4222-8222-222222222222","entryNodeId":"33333333-3333-4333-8333-333333333333",
             "nodes":[{"id":"33333333-3333-4333-8333-333333333333","type":"ITEM",
                       "questionRevisionId":"44444444-4444-4444-8444-444444444444"},
                      {"id":"55555555-5555-4555-8555-555555555555","type":"TERMINAL"},
                      {"id":"66666666-6666-4666-8666-666666666666","type":"TERMINAL"}],
             "edges":[{"id":"77777777-7777-4777-8777-777777777777","from":"33333333-3333-4333-8333-333333333333",
                       "to":"55555555-5555-4555-8555-555555555555","condition":{"version":1,"score":"FULL_CREDIT"}},
                      {"id":"88888888-8888-4888-8888-888888888888","from":"33333333-3333-4333-8333-333333333333",
                       "to":"66666666-6666-4666-8666-666666666666"}]}
            """;
    private static final String EXTENDED_PUBLISH_EXAMPLE = """
            {"version":2,"baseRevisionId":"11111111-1111-4111-8111-111111111111","expectedPublicationVersion":1,
             "commandId":"22222222-2222-4222-8222-222222222222","entryNodeId":"33333333-3333-4333-8333-333333333333",
             "nodes":[{"id":"33333333-3333-4333-8333-333333333333","type":"ITEM",
                       "questionRevisionId":"44444444-4444-4444-8444-444444444444"},
                      {"id":"55555555-5555-4555-8555-555555555555","type":"ITEM","routingChoice":{"prompt":"Choose a study track",
                       "options":[{"id":"11111111-1010-4010-8010-111111111111","text":"Programming"},
                                  {"id":"22222222-2020-4020-8020-222222222222","text":"Design"}]}},
                      {"id":"66666666-6666-4666-8666-666666666666","type":"TERMINAL"},
                      {"id":"77777777-7777-4777-8777-777777777777","type":"TERMINAL"}],
             "edges":[{"id":"88111111-1111-4111-8111-111111111111","from":"33333333-3333-4333-8333-333333333333",
                       "to":"55555555-5555-4555-8555-555555555555"},
                      {"id":"88222222-2222-4222-8222-222222222222","from":"55555555-5555-4555-8555-555555555555",
                       "to":"66666666-6666-4666-8666-666666666666","condition":{"version":2,"predicate":
                        {"type":"GROUP","operator":"ALL","predicates":[{"type":"POINTS","operator":"GTE","points":1},
                         {"type":"SELECTION","nodeId":"55555555-5555-4555-8555-555555555555","operator":"IS",
                          "optionIds":["11111111-1010-4010-8010-111111111111"]}]}}},
                      {"id":"88333333-3333-4333-8333-333333333333","from":"55555555-5555-4555-8555-555555555555",
                       "to":"77777777-7777-4777-8777-777777777777"}]}
            """;

    private final QuizScenarioAuthoring authoring;
    private final ObjectMapper json;

    public QuizScenarioAuthoringController(QuizScenarioAuthoring authoring, ObjectMapper json) {
        this.authoring = authoring;
        this.json = json;
    }

    @PostMapping
    @Operation(operationId = "publishQuizScenario", summary = "Publish an immutable branching scenario",
            description = """
                    Online author operation. Requires an active owner with QUIZ_UPDATE or QUIZ_MODERATE/QUIZ_ADMIN.
                    Publishing a PUBLIC quiz requires QUIZ_MODERATE/QUIZ_ADMIN. Each selected question needs current
                    source authority. Use questionRevisionIds from the exact current flat publication. Version 1
                    supports text-only questions and SCORE_IS with FULL_CREDIT or NOT_FULL_CREDIT. A missing condition
                    denotes the explicit default edge. Lowest distinct nonnegative priority wins within an overlapping
                    outcome. Graph limits are 1,024 nodes, 4,096 edges and 768 nodes per path.
                    Publication version 2 also accepts condition version 2 with a typed predicate. Use saved option UUIDs
                    and occurrence node IDs. POINTS compares earned points as exact decimals. Multiple v2 edges at a fork
                    require distinct priorities. A routingChoice is a single-choice ITEM supplied inline without an answer
                    key. Use it after the first scored item. Its options select routes and contribute no points.
                    Replay the same commandId and body after response loss. Replay checks current quiz and source
                    authority, returns the original revision, and survives replacement of the flat publication.
                    A new command against a replaced base conflicts. The ordinary publication pointer is independent.
                    """)
    @ApiResponse(responseCode = "200", description = "Committed or replayed scenario publication",
            content = @Content(schema = @Schema(implementation = PublicationResponse.class),
                    examples = @ExampleObject(value = """
                            {"quizId":"99999999-9999-4999-8999-999999999999","revisionId":"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
                             "revisionSchemaVersion":4,"replayed":false}
                            """)))
    @ApiResponse(responseCode = "409", description = "Stale flat publication or command ID conflict",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuizScenarioAuthoringController.ScenarioProblem.class)))
    public ResponseEntity<PublicationResponse> publish(@PathVariable UUID quizId,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = PublishRequest.class),
                            examples = {
                                    @ExampleObject(name = "Score-based v1 scenario", value = PUBLISH_EXAMPLE),
                                    @ExampleObject(name = "Track choice and points", value = EXTENDED_PUBLISH_EXAMPLE)
                            }))
            @Valid @RequestBody PublishRequest request) {
        var result = authoring.publish(quizId, new QuizScenarioAuthoring.Publication(request.version(),
                request.baseRevisionId(), request.expectedPublicationVersion(), request.commandId(), request.entryNodeId(),
                request.nodes().stream().map(node -> new QuizScenarioAuthoring.Node(
                        node.id(), node.type(), node.questionRevisionId(), routingChoice(node.routingChoice()))).toList(),
                request.edges().stream().map(edge -> new QuizScenarioAuthoring.Edge(
                        edge.id(), edge.from(), edge.to(), condition(edge.condition()))).toList()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new PublicationResponse(
                result.quizId(), result.revisionId(), result.revisionSchemaVersion(), result.replayed()));
    }

    @PostMapping("/{revisionId}/preview")
    @Operation(operationId = "previewQuizScenario", summary = "Try sample answers against a saved scenario",
            description = """
                    Online author operation. Requires current quiz author and question-source authority. The named
                    publication remains available to its authorized authors after a later edit. Send an empty steps
                    list to see the first item, then append each current node and its sample answer to replay the path.
                    An omitted response may advance an unconditional item whose answer is not required by a later rule.
                    A conditional fork requires a valid answer. Routing choices use MCQ_SINGLE with the shown option UUID.
                    The server evaluates saved grading contracts and returns the visited node IDs and current item or
                    terminal state. An item from a different route, excess step after terminal or invalid answer yields
                    422. Preview never stores the steps or changes assessment records.
                    """)
    @ApiResponse(responseCode = "200", description = "Current preview item or terminal state",
            content = @Content(schema = @Schema(implementation = PreviewResponse.class),
                    examples = @ExampleObject(value = """
                            {"revisionId":"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
                             "path":["33333333-3333-4333-8333-333333333333"],"terminal":false,
                             "currentItem":{"nodeId":"33333333-3333-4333-8333-333333333333","type":"TRUE_FALSE",
                                            "questionText":"The sentence is grammatical.","content":{"kind":"TRUE_FALSE"}}}
                            """)))
    public ResponseEntity<PreviewResponse> preview(@PathVariable UUID quizId, @PathVariable UUID revisionId,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = PreviewRequest.class), examples = {
                            @ExampleObject(name = "Open the first item", value = "{\"steps\":[]}"),
                            @ExampleObject(name = "Try a true or false response", value = """
                                    {"steps":[{"nodeId":"33333333-3333-4333-8333-333333333333",
                                               "response":{"type":"TRUE_FALSE","answer":true}}]}
                                    """)
                    }))
            @Valid @RequestBody PreviewRequest request) {
        var steps = request.steps().stream().map(step -> new QuizScenarioAuthoring.Step(step.nodeId(),
                step.response() == null ? null : step.response().type(),
                step.response() == null ? null : json.valueToTree(step.response()))).toList();
        var result = authoring.preview(quizId, revisionId, steps);
        var item = result.currentItem();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new PreviewResponse(
                result.revisionId(), result.path(), result.terminal(), item == null ? null
                        : new PreviewItem(item.nodeId(), item.type(), item.questionText(), AttemptFormResponse.textContent(item.content()))));
    }

    private static QuizScenarioAuthoring.Condition condition(ScoreCondition condition) {
        return condition == null ? null
                : new QuizScenarioAuthoring.Condition(condition.version(), condition.score(), condition.priority(), condition.predicate());
    }

    private static QuizScenarioAuthoring.RoutingChoice routingChoice(RoutingChoice choice) {
        return choice == null ? null : new QuizScenarioAuthoring.RoutingChoice(choice.prompt(), choice.options().stream()
                .map(option -> new ParticipantContent.Option(option.id(), option.text())).toList());
    }

    @Schema(name = "PublishQuizScenarioRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record PublishRequest(@NotNull @Min(1) @jakarta.validation.constraints.Max(2) @Schema(minimum = "1", maximum = "2") Integer version,
            @NotNull UUID baseRevisionId, @NotNull @Positive @Schema(minimum = "1") Long expectedPublicationVersion,
            @NotNull UUID commandId, @NotNull UUID entryNodeId,
            @NotNull @Size(min = 1, max = 1024) List<@NotNull @Valid GraphNode> nodes,
            @NotNull @Size(max = 4096) List<@NotNull @Valid GraphEdge> edges) {
        @Override public String toString() { return "PublishQuizScenarioRequest[redacted]"; }
    }

    @Schema(name = "QuizScenarioGraphNode", description = "ITEM uses an exact questionRevisionId or a version 2 routingChoice. ROUTING and TERMINAL omit both.")
    public record GraphNode(@NotNull UUID id, @NotNull ScenarioGraph.NodeType type, UUID questionRevisionId,
                            @Valid RoutingChoice routingChoice) {
        @Override public String toString() { return "QuizScenarioGraphNode[redacted]"; }
    }

    @Schema(name = "QuizScenarioRoutingChoice", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record RoutingChoice(@jakarta.validation.constraints.NotBlank @Size(max = 1000) String prompt,
                                @NotNull @Size(min = 2, max = 100) List<@NotNull @Valid ChoiceOption> options) {
        @Override public String toString() { return "QuizScenarioRoutingChoice[redacted]"; }
    }

    @Schema(name = "QuizScenarioRoutingOption", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record ChoiceOption(@NotNull UUID id, @jakarta.validation.constraints.NotBlank @Size(max = 1000) String text) {
        @Override public String toString() { return "QuizScenarioRoutingOption[redacted]"; }
    }

    @Schema(name = "QuizScenarioGraphEdge", description = "Omit condition for the explicit default edge.")
    public record GraphEdge(@NotNull UUID id, @NotNull UUID from, @NotNull UUID to, @Valid ScoreCondition condition) {}

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    @Schema(name = "QuizScenarioScoreCondition", description = "Version 1 requires score. Version 2 requires predicate instead.")
    public record ScoreCondition(@NotNull @Min(1) @Schema(minimum = "1", maximum = "2") Integer version,
                                 QuizScenarioAuthoring.Score score, @Min(0) @Schema(minimum = "0") Integer priority,
                                 @Schema(ref = ScenarioRulesOpenApi.PREDICATE_REF) ScenarioPredicate predicate) {
        @com.fasterxml.jackson.annotation.JsonIgnore
        @jakarta.validation.constraints.AssertTrue
        public boolean isLegacyScorePresent() { return !Integer.valueOf(1).equals(version) || score != null; }
    }

    @Schema(name = "QuizScenarioPublicationResponse", requiredProperties = {
            "quizId", "revisionId", "revisionSchemaVersion", "replayed"})
    public record PublicationResponse(@NotNull UUID quizId, @NotNull UUID revisionId,
            @Schema(minimum = "4", maximum = "4") int revisionSchemaVersion, boolean replayed) {}

    @Schema(name = "QuizScenarioPreviewRequest")
    public record PreviewRequest(@NotNull @Size(max = 768) List<@NotNull @Valid PreviewStep> steps) {
        @Override public String toString() { return "QuizScenarioPreviewRequest[redacted]"; }
    }

    @Schema(name = "QuizScenarioPreviewStep")
    public record PreviewStep(@NotNull UUID nodeId, @Valid @Schema(oneOf = {
            AcceptResponseRequest.Single.class, AcceptResponseRequest.Multiple.class, AcceptResponseRequest.Truth.class,
            AcceptResponseRequest.Ordering.class, AcceptResponseRequest.Gaps.class, AcceptResponseRequest.Open.class,
            AcceptResponseRequest.Matching.class, AcceptResponseRequest.Compliance.class
    }) AcceptResponseRequest.Response response) {
        @Override public String toString() { return "QuizScenarioPreviewStep[redacted]"; }
    }

    @Schema(name = "QuizScenarioPreviewResponse", requiredProperties = {"revisionId", "path", "terminal"})
    public record PreviewResponse(@NotNull UUID revisionId, @NotNull List<UUID> path, boolean terminal,
            @JsonInclude(JsonInclude.Include.NON_NULL) @Schema(description = "Absent at terminal.") PreviewItem currentItem) {
        @Override public String toString() { return "QuizScenarioPreviewResponse[redacted]"; }
    }

    @Schema(name = "QuizScenarioPreviewItem")
    public record PreviewItem(@NotNull UUID nodeId, @NotNull @Schema(allowableValues = {
            "MCQ_SINGLE", "MCQ_MULTI", "TRUE_FALSE", "FILL_GAP", "ORDERING", "OPEN", "MATCHING", "COMPLIANCE"})
            QuestionType type, @NotNull String questionText, @NotNull @Schema(oneOf = {
            AttemptFormResponse.Choices.class, AttemptFormResponse.TrueFalse.class, AttemptFormResponse.FillGap.class,
            AttemptFormResponse.Ordering.class, AttemptFormResponse.Open.class, AttemptFormResponse.Matching.class,
            AttemptFormResponse.Compliance.class}) AttemptFormResponse.Content content) {
        @Override public String toString() { return "QuizScenarioPreviewItem[redacted]"; }
    }

    @Schema(name = "QuizScenarioProblem", requiredProperties = "code")
    public static final class ScenarioProblem extends ProblemDetail {
        private final String code;
        private final String path;

        ScenarioProblem(ProblemDetail source, String code, String path) {
            super(source);
            this.code = code;
            this.path = path;
        }

        public String getCode() { return code; }

        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "Bounded author input path when available.")
        public String getPath() { return path; }

        @Override
        @Schema(type = "string", format = "uri-reference")
        public URI getInstance() { return super.getInstance(); }
    }
}
