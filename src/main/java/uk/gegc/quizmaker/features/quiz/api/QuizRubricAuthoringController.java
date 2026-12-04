package uk.gegc.quizmaker.features.quiz.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion;
import uk.gegc.quizmaker.features.question.domain.model.contract.RubricContract;
import uk.gegc.quizmaker.features.question.domain.model.contract.RubricValidationException;
import uk.gegc.quizmaker.features.quiz.application.QuizRubricAuthoring;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static io.swagger.v3.oas.annotations.media.Schema.AdditionalPropertiesValue.FALSE;
import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON_VALUE;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.Reason.INVALID_CONTENT;

@RestController
@RequestMapping(path = "/api/v1/quizzes/{quizId}/questions/{questionId}/rubrics", produces = APPLICATION_JSON_VALUE)
@Tag(name = "Quizzes")
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "400", description = "Invalid command or identifier",
        content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "401", description = "Authentication required",
        content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "404", description = "The requested resource or current owner authority is unavailable",
        content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "500", description = "Stored rubric publication failed an integrity check",
        content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "503", description = "Persistence unavailable or write outcome unknown",
        content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
public class QuizRubricAuthoringController {
    private static final String OWNER = "Online only. Requires current ownership of the quiz and question source "
            + "and both QUIZ_UPDATE and QUESTION_UPDATE. ";
    private static final String DRAFT_EXAMPLE = """
            {"commandId":"11111111-1111-4111-8111-111111111111","expectedVersion":0,
             "sourceQuizRevisionId":"22222222-2222-4222-8222-222222222222",
             "sourceQuestionRevisionId":"33333333-3333-4333-8333-333333333333",
             "scoringContract":{"id":"question.rubric","version":1},
             "rubric":{"version":1,"unit":"QUESTION_MAX_BASIS_POINTS",
             "response":{"id":"question.open.response","version":1},"criteria":[
              {"id":"44444444-4444-4444-8444-444444444444","weightBasisPoints":10000,"levels":[
               {"id":"55555555-5555-4555-8555-555555555555","awardBasisPoints":10000}]}]}}
            """;
    private static final String PUBLISH_EXAMPLE =
            "{\"commandId\":\"66666666-6666-4666-8666-666666666666\",\"draftVersion\":1}";
    private final QuizRubricAuthoring authoring;

    public QuizRubricAuthoringController(QuizRubricAuthoring authoring) {
        this.authoring = authoring;
    }

    @PostMapping(path = "/drafts", consumes = APPLICATION_JSON_VALUE)
    @Operation(operationId = "saveAuthorRubricDraft", summary = "Save the complete rubric draft",
            description = OWNER + "Use expectedVersion 0 for the first save and the most recent draft version for edits. "
                    + "The source IDs identify a question in an existing immutable quiz publication. Repeat with the "
                    + "same commandId and equivalent complete inputs to receive the original acknowledgement. "
                    + "Each valid rubric allocates exactly 10,000 basis points; criteria and levels use stable UUIDs.")
    @ApiResponse(responseCode = "200", description = "Saved draft or exact replay")
    @ApiResponse(responseCode = "409", description = "Draft version is stale or the command ID has different inputs",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "415", description = "The command requires an application/json request",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "422", description = "Invalid rubric weights, levels or stable identities",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    public ResponseEntity<RubricDraftResponse> save(@PathVariable UUID quizId, @PathVariable UUID questionId,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    schema = @Schema(implementation = SaveRubricDraftRequest.class),
                    examples = @ExampleObject(name = "Initial OPEN rubric", value = DRAFT_EXAMPLE)))
            @Valid @RequestBody SaveRubricDraftRequest request) {
        return privateResponse(RubricDraftResponse.from(authoring.save(quizId, questionId, request.command())));
    }

    @GetMapping("/drafts/current")
    @Operation(operationId = "getCurrentAuthorRubricDraft", summary = "Read the latest saved rubric draft",
            description = OWNER + "Returns the latest complete authoring input and draft version.")
    @ApiResponse(responseCode = "200", description = "Current rubric draft")
    public ResponseEntity<RubricDraftResponse> current(@PathVariable UUID quizId, @PathVariable UUID questionId) {
        return privateResponse(RubricDraftResponse.from(authoring.current(quizId, questionId)));
    }

    @PostMapping(path = "/publications", consumes = APPLICATION_JSON_VALUE)
    @Operation(operationId = "publishAuthorRubric", summary = "Publish an author-only rubric and question revision",
            description = OWNER + "Publish the current draft once using question.rubric version 1 and the exact "
                    + "response contract for its question. This operation prepares immutable evidence for later "
                    + "grading workflows. It preserves the current participant publication and automatic scoring. "
                    + "Repeat the same commandId and draftVersion to recover the original acknowledgement after an "
                    + "interruption. A new command requires an unpublished current draft. Failure saves neither "
                    + "the question revision nor its rubric publication.")
    @ApiResponse(responseCode = "200", description = "Immutable author publication or exact replay")
    @ApiResponse(responseCode = "409", description = "Draft is stale, already published, or the command ID has different inputs",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "415", description = "The command requires an application/json request",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "422", description = "Automatic-only or incompatible grading and response contract",
            content = @Content(mediaType = APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
    public ResponseEntity<RubricPublicationResponse> publish(@PathVariable UUID quizId, @PathVariable UUID questionId,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    schema = @Schema(implementation = PublishRubricRequest.class),
                    examples = @ExampleObject(name = "Publish draft 1", value = PUBLISH_EXAMPLE)))
            @Valid @RequestBody PublishRubricRequest request) {
        var command = new QuizRubricAuthoring.Publish(request.commandId(), request.draftVersion());
        return privateResponse(RubricPublicationResponse.from(authoring.publish(quizId, questionId, command)));
    }

    @GetMapping("/publications/{rubricVersionId}")
    @Operation(operationId = "getAuthorRubricPublication", summary = "Read an exact author rubric publication",
            description = OWNER + "Returns the original rubric, question revision ID and canonical SHA-256 hash.")
    @ApiResponse(responseCode = "200", description = "Immutable author rubric publication")
    public ResponseEntity<RubricPublicationResponse> read(@PathVariable UUID quizId, @PathVariable UUID questionId,
                                                          @PathVariable UUID rubricVersionId) {
        return privateResponse(RubricPublicationResponse.from(authoring.read(quizId, questionId, rubricVersionId)));
    }

    private static <T> ResponseEntity<T> privateResponse(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @Schema(additionalProperties = FALSE)
    public record SaveRubricDraftRequest(@NotNull UUID commandId, @NotNull @Min(0) @Max(Long.MAX_VALUE - 1) Long expectedVersion,
                                        @NotNull UUID sourceQuizRevisionId, @NotNull UUID sourceQuestionRevisionId,
                                        @NotNull @Valid RubricContractReference scoringContract,
                                        @NotNull @Valid AuthorRubricDefinition rubric) {
        @Override
        public String toString() {
            return "SaveRubricDraftRequest[redacted]";
        }

        QuizRubricAuthoring.Save command() {
            try {
                return new QuizRubricAuthoring.Save(commandId, expectedVersion, sourceQuizRevisionId,
                        sourceQuestionRevisionId, scoringContract.toVersion(), rubric.toContract());
            } catch (RubricValidationException failure) {
                throw new PublicationException(INVALID_CONTENT);
            }
        }
    }

    @Schema(additionalProperties = FALSE)
    public record PublishRubricRequest(@NotNull UUID commandId, @NotNull @Min(1) Long draftVersion) {
        @Override
        public String toString() {
            return "PublishRubricRequest[redacted]";
        }
    }

    @Schema(additionalProperties = FALSE)
    public record RubricContractReference(
            @NotNull @Size(max = 128) @Pattern(regexp = "[a-z][a-z0-9]*(?:[.-][a-z0-9]+)*") String id,
            @NotNull @Min(1) Integer version) {
        ContractVersion toVersion() {
            return new ContractVersion(id, version);
        }
    }

    @Schema(additionalProperties = FALSE)
    public record AuthorRubricDefinition(@NotNull @Min(1) @Max(1) Integer version, @NotNull RubricContract.Unit unit,
                                         @NotNull @Valid RubricContractReference response,
                                         @NotNull @Size(min = 1, max = 64) List<@NotNull @Valid RubricCriterion> criteria) {
        RubricContract toContract() {
            return new RubricContract(version, unit, response.toVersion(), criteria.stream().map(criterion ->
                    new RubricContract.Criterion(criterion.id(), criterion.weightBasisPoints(), criterion.levels().stream()
                            .map(level -> new RubricContract.Level(level.id(), level.awardBasisPoints())).toList())).toList());
        }
    }

    @Schema(additionalProperties = FALSE)
    public record RubricCriterion(@NotNull UUID id, @NotNull @Min(1) @Max(10_000) Integer weightBasisPoints,
                                  @NotNull @Size(min = 1, max = 32) List<@NotNull @Valid RubricLevel> levels) { }

    @Schema(additionalProperties = FALSE)
    public record RubricLevel(@NotNull UUID id, @NotNull @Min(0) @Max(10_000) Integer awardBasisPoints) { }

    public record RubricDraftResponse(long draftVersion, UUID sourceQuizRevisionId, UUID sourceQuestionRevisionId,
                                      ContractVersion scoringContract, RubricContract rubric, String rubricHash, Instant createdAt) {
        @Override
        public String toString() {
            return "RubricDraftResponse[redacted]";
        }

        static RubricDraftResponse from(QuizRubricAuthoring.Draft draft) {
            return new RubricDraftResponse(draft.version(), draft.sourceQuizRevisionId(), draft.sourceQuestionRevisionId(),
                    draft.scoringContract(), draft.rubric(), draft.rubricHash(), draft.createdAt());
        }
    }

    public record RubricPublicationResponse(UUID rubricVersionId, UUID questionRevisionId, RubricDraftResponse draft,
                                            Instant publishedAt) {
        @Override
        public String toString() {
            return "RubricPublicationResponse[redacted]";
        }

        static RubricPublicationResponse from(QuizRubricAuthoring.Published publication) {
            return new RubricPublicationResponse(publication.rubricVersionId(), publication.questionRevisionId(),
                    RubricDraftResponse.from(publication.draft()), publication.publishedAt());
        }
    }
}
