package uk.gegc.quizmaker.features.attempt.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionService;
import uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionService.Edge;
import uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionService.Failure;
import uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionService.HistoryPage;
import uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionService.InspectionException;
import uk.gegc.quizmaker.features.quiz.api.QuizScenarioAuthoringController.ScoreCondition;
import uk.gegc.quizmaker.features.quiz.application.QuizScenarioAuthoring.Score;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraph;

@RestController
@SecurityRequirement(name = "bearerAuth")
@ConditionalOnProperty(name = "quizmaker.attempts.scenario-inspection-enabled", havingValue = "true")
@ApiResponse(responseCode = "400", description = "Invalid path or page parameters",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ScenarioInspectionController.InspectionProblem.class)))
@ApiResponse(responseCode = "401", description = "Authentication required",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "404", description = "Missing resource or current scoped access",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ScenarioInspectionController.InspectionProblem.class)))
@ApiResponse(responseCode = "409", description = "Retained evidence is unavailable or inconsistent",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ScenarioInspectionController.InspectionProblem.class)))
@ApiResponse(responseCode = "503", description = "Storage or mandatory local audit temporarily unavailable",
        content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ScenarioInspectionController.InspectionProblem.class)))
public class ScenarioInspectionController {
    private final ScenarioInspectionService inspection;

    public ScenarioInspectionController(ScenarioInspectionService inspection) { this.inspection = inspection; }

    @GetMapping(value = "/api/v1/quizzes/{quizId}/publications/scenarios/{revisionId}/graph", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "inspectPublishedScenarioGraph", summary = "Inspect a saved scenario graph",
            description = """
                    Online, Cache-Control: no-store. Current exact quiz and source authority or an explicit installation-scoped
                    operator grant is required. Every page requires durable audit. The page contains authored nodes followed
                    by edges ordered by source UUID and authored edge position. Use nextOffset with the same quiz and revision.
                    A DEFAULT edge has no condition. Version 1 conditions have score and optional priority; version 2 uses a typed
                    predicate and optional priority. Lower numeric priority wins. A graph grant supplies no learner history access.
                    """)
    @ApiResponse(responseCode = "200", description = "Page of the specified immutable graph",
            content = @Content(schema = @Schema(implementation = GraphResponse.class), examples = @ExampleObject(value = """
                    {"revisionId":"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa","graphVersion":2,
                     "entryNodeId":"11111111-1111-4111-8111-111111111111","nodeCount":3,"edgeCount":2,
                     "nodes":[{"id":"11111111-1111-4111-8111-111111111111","authoredPosition":0,"type":"ITEM",
                               "itemId":"33333333-3333-4333-8333-333333333333"}],"edges":[],"nextOffset":1}
                    """)))
    public ResponseEntity<GraphResponse> graph(@PathVariable UUID quizId, @PathVariable UUID revisionId,
            @Parameter(schema = @Schema(type = "integer", format = "int32", minimum = "0", defaultValue = "0"))
            @RequestParam(defaultValue = "0") int offset,
            @Parameter(schema = @Schema(type = "integer", format = "int32", minimum = "1", maximum = "100", defaultValue = "100"))
            @RequestParam(defaultValue = "100") int limit) {
        var page = inspection.graph(quizId, revisionId, offset, limit);
        return noStore(new GraphResponse(page.revisionId(), page.graphVersion(), page.entryNodeId(), page.nodeCount(),
                page.edgeCount(), page.nodes().stream().map(InspectedNode::from).toList(),
                page.edges().stream().map(InspectedEdge::from).toList(), page.nextOffset()));
    }

    @GetMapping(value = "/api/v2/attempts/{attemptId}/branch-history", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "inspectAssignedScenarioHistory", summary = "Inspect a committed learner route",
            description = """
                    Online, Cache-Control: no-store. Requires current graph rights and a separate ATTEMPT_BRANCH_HISTORY_READ
                    grant for the exact assignment, organization and learner. Every page requires durable audit. The initial
                    request omits through and uses offset=0. Continue using nextOffset and the original through. They delimit
                    the committed transition prefix in ascending form version, including initial delivery. Progress and version
                    fields describe current committed state. Rule links refer to edges in revisionId; evidence references carry
                    no answer content. WAITING_FOR_ANSWER marks a current item whose answer is required to advance, including
                    when a later rule references it. TERMINAL_READY requires
                    explicit submission; SUBMITTED and EXPIRED reflect committed terminal outcomes. No participant access.
                    """)
    @ApiResponse(responseCode = "200", description = "Page of decisions and bounded evidence references",
            content = @Content(schema = @Schema(implementation = HistoryPage.class), examples = @ExampleObject(value = """
                    {"quizId":"bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb","revisionId":"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
                     "graphVersion":2,"assignmentPublicationId":"cccccccc-cccc-4ccc-8ccc-cccccccccccc",
                     "progress":"WAITING_FOR_ANSWER","stateVersion":1,"formVersion":1,"through":1,"decisions":[{
                     "stateVersionBefore":1,"formVersionBefore":0,"fromNodeId":null,
                     "toNodeId":"11111111-1111-4111-8111-111111111111","deliveredItemId":"44444444-4444-4444-8444-444444444444",
                     "transitions":[],"evidence":[]}],"nextOffset":null}
                    """)))
    public ResponseEntity<HistoryPage> history(@PathVariable UUID attemptId,
            @Parameter(schema = @Schema(type = "integer", format = "int32", minimum = "0", defaultValue = "0"))
            @RequestParam(defaultValue = "0") int offset,
            @Parameter(schema = @Schema(type = "integer", format = "int32", minimum = "1"))
            @RequestParam(required = false) Integer through,
            @Parameter(schema = @Schema(type = "integer", format = "int32", minimum = "1", maximum = "100", defaultValue = "100"))
            @RequestParam(defaultValue = "100") int limit) {
        return noStore(inspection.history(attemptId, offset, through, limit));
    }

    private static <T> ResponseEntity<T> noStore(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<InspectionProblem> invalidInput() {
        return problem(new InspectionException(Failure.INVALID_PAGE));
    }

    @ExceptionHandler(InspectionException.class)
    ResponseEntity<InspectionProblem> problem(InspectionException failure) {
        var status = switch (failure.failure()) {
            case INVALID_PAGE -> HttpStatus.BAD_REQUEST;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case EVIDENCE_UNAVAILABLE -> HttpStatus.CONFLICT;
            case TEMPORARILY_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(new InspectionProblem(status, "SCENARIO_INSPECTION_" + failure.failure().name()));
    }

    @Schema(name = "ScenarioInspectionProblem")
    static final class InspectionProblem extends ProblemDetail {
        private final String code;

        InspectionProblem(HttpStatus status, String code) {
            super(status.value());
            setTitle(status.getReasonPhrase());
            this.code = code;
        }

        @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
        public String getCode() { return code; }
    }

    @Schema(name = "PublishedScenarioGraphPage")
    public record GraphResponse(UUID revisionId, int graphVersion, UUID entryNodeId, int nodeCount, int edgeCount,
                                List<InspectedNode> nodes, List<InspectedEdge> edges,
                                @Schema(types = {"integer", "null"}, format = "int32") Integer nextOffset) {
        @Override public String toString() { return "PublishedScenarioGraphPage[redacted]"; }
    }

    @Schema(name = "InspectedScenarioNode")
    public record InspectedNode(UUID id, int authoredPosition, ScenarioGraph.NodeType type,
                               @Schema(types = {"string", "null"}, format = "uuid") UUID itemId) {
        static InspectedNode from(ScenarioGraph.Node node) {
            return new InspectedNode(node.id(), node.authoredPosition(), node.type(), node.itemId());
        }
    }

    @Schema(name = "InspectedScenarioEdge")
    public record InspectedEdge(UUID id, UUID from, UUID to, int position, ScenarioGraph.EdgeType type,
                                @JsonInclude(JsonInclude.Include.NON_NULL) ScoreCondition condition) {
        static InspectedEdge from(Edge edge) {
            var rule = edge.rule();
            return new InspectedEdge(edge.id(), edge.from(), edge.to(), edge.position(), edge.type(),
                    rule == null ? null : new ScoreCondition(rule.version(), rule.score() == null ? null : Score.valueOf(rule.score()),
                            rule.priority(), rule.predicate()));
        }
        @Override public String toString() { return "InspectedScenarioEdge[redacted]"; }
    }
}
