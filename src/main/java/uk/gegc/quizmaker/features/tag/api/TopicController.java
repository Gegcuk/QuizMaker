package uk.gegc.quizmaker.features.tag.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.tag.api.dto.TopicDtos.*;
import uk.gegc.quizmaker.features.tag.application.TopicService;
import uk.gegc.quizmaker.features.tag.domain.model.TopicTag;
import uk.gegc.quizmaker.features.tag.domain.model.TopicTag.Kind;

import java.util.List;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Question topics", description = "Online only. Personal ownership comes from the signed-in account. "
        + "Shared catalogues require current membership and the operation grant in that exact scope.")
@ApiResponses({
        @ApiResponse(responseCode = "400", description = "Invalid request or bounds", content = @Content(
                mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class))),
        @ApiResponse(responseCode = "401", description = "Sign in first", content = @Content(
                mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class))),
        @ApiResponse(responseCode = "404", description = "Missing or inaccessible resource or scope", content = @Content(
                mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class))),
        @ApiResponse(responseCode = "409", description = "Name, command, retirement or version conflict. Refresh current state.",
                content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class))),
        @ApiResponse(responseCode = "503", description = "Unavailable or outcome unknown. Reconcile before retrying.",
                content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
})
public class TopicController {
    static final String CATALOGUE = "/api/v1/quizzes/topics";
    static final String BINDINGS = "/api/v1/questions/{questionId}/topics";
    private final TopicService topics;

    @GetMapping(CATALOGUE)
    @Operation(summary = "Find active topics", description = "TAG_READ. Ordered by trimmed, locale-independent lowercase "
            + "name then ID. Prefix is literal. Pages start at zero.")
    @ApiResponse(responseCode = "200", description = "Active entries in this scope",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = TopicPage.class)))
    public ResponseEntity<TopicPage> list(@RequestParam Kind scope,
            @Parameter(description = "Required only for shared scopes") @RequestParam(required = false) UUID scopeId,
            @Parameter(schema = @Schema(maxLength = 50)) @RequestParam(required = false) String prefix,
            @Parameter(schema = @Schema(minimum = "0")) @RequestParam(defaultValue = "0") int page,
            @Parameter(schema = @Schema(minimum = "1", maximum = "100")) @RequestParam(defaultValue = "20") int size) {
        return ok(new TopicPage(map(topics.list(scope, scopeId, prefix, page, size)), page, size));
    }

    @PostMapping(CATALOGUE)
    @Operation(summary = "Create a topic", description = "TAG_CREATE. Names are trimmed and unique ignoring case "
            + "within the scope, including retired names. Retry identical input with the same commandId.")
    @ApiResponse(responseCode = "201", description = "Stable ID for the creation command",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = CreatedTopic.class)))
    public ResponseEntity<CreatedTopic> create(@Valid @RequestBody CreateTopicRequest body) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(new CreatedTopic(topics.create(body.scope(), body.scopeId(), body.name(), body.commandId())));
    }

    @GetMapping(CATALOGUE + "/{topicId}")
    @Operation(summary = "Read an active or retired topic", description = "Requires TAG_READ and access to this scope.")
    @ApiResponse(responseCode = "200", description = "Current topic state",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = TopicResponse.class)))
    public ResponseEntity<TopicResponse> read(@PathVariable UUID topicId) {
        return ok(TopicResponse.from(topics.read(topicId)));
    }

    @PatchMapping(CATALOGUE + "/{topicId}")
    @Operation(summary = "Rename an active topic", description = "TAG_UPDATE. Compare the current version. "
            + "Read back after a lost response. A stale version returns 409.")
    @ApiResponse(responseCode = "200", description = "Current topic state",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = TopicResponse.class)))
    public ResponseEntity<TopicResponse> rename(@PathVariable UUID topicId, @Valid @RequestBody RenameTopicRequest body) {
        return ok(TopicResponse.from(topics.rename(topicId, body.expectedVersion(), body.name())));
    }

    @PostMapping(CATALOGUE + "/{topicId}/retire")
    @Operation(summary = "Retire a topic", description = "TAG_DELETE. Keep existing bindings. Read back after "
            + "a lost response. Retirement or stale version returns 409 on retry.")
    @ApiResponse(responseCode = "200", description = "Current topic state",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = TopicResponse.class)))
    public ResponseEntity<TopicResponse> retire(@PathVariable UUID topicId, @Valid @RequestBody RetireTopicRequest body) {
        return ok(TopicResponse.from(topics.retire(topicId, body.expectedVersion())));
    }

    @GetMapping(BINDINGS)
    @Operation(summary = "Read a draft's topics, including retired entries",
            description = "Requires question ownership, QUESTION_UPDATE and TAG_READ for all topics.")
    @ApiResponse(responseCode = "200", description = "All bound topics in ID order",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = QuestionTopicsResponse.class)))
    public ResponseEntity<QuestionTopicsResponse> bindings(@PathVariable UUID questionId) {
        return ok(new QuestionTopicsResponse(map(topics.bindings(questionId))));
    }

    @PutMapping(BINDINGS)
    @Operation(summary = "Replace a draft's topics", description = "Requires question ownership, QUESTION_UPDATE "
            + "and TAG_READ for all topics. Supply unique IDs in each set. An already applied set succeeds. "
            + "Retired topics can be retained or removed. Publication freezes these IDs.")
    @ApiResponse(responseCode = "200", description = "All bound topics in ID order",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = QuestionTopicsResponse.class)))
    public ResponseEntity<QuestionTopicsResponse> replace(@PathVariable UUID questionId,
                                                           @Valid @RequestBody ReplaceQuestionTopicsRequest body) {
        return ok(new QuestionTopicsResponse(map(topics.replace(questionId, body.expectedTopicIds(), body.topicIds()))));
    }

    private static List<TopicResponse> map(List<TopicTag> tags) { return tags.stream().map(TopicResponse::from).toList(); }
    private static <T> ResponseEntity<T> ok(T body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }
}
