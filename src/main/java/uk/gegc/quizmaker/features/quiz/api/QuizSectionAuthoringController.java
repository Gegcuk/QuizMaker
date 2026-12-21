package uk.gegc.quizmaker.features.quiz.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.quiz.api.dto.AuthorQuizRevisionStructure;
import uk.gegc.quizmaker.features.quiz.api.dto.PublishSectionedQuizRequest;
import uk.gegc.quizmaker.features.quiz.application.QuizSectionAuthoring;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/quizzes/{quizId}/publications")
@Tag(name = "Quizzes")
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "400", description = "Invalid JSON, path UUID or request field",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuizSectionAuthoringController.StructureProblemDetail.class)))
@ApiResponse(responseCode = "401", description = "Authentication required",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuizSectionAuthoringController.StructureProblemDetail.class)))
@ApiResponse(responseCode = "404", description = "Quiz, revision or required authority unavailable",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuizSectionAuthoringController.StructureProblemDetail.class)))
@ApiResponse(responseCode = "500", description = "Invalid stored structure or internal failure; no content returned",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuizSectionAuthoringController.StructureProblemDetail.class)))
@ApiResponse(responseCode = "503", description = "Storage temporarily unavailable or publication outcome unknown",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuizSectionAuthoringController.StructureProblemDetail.class)))
public class QuizSectionAuthoringController {
    private static final String SECTIONS_ONLY = """
            {"revisionId":"11111111-1111-4111-8111-111111111113","baseRevisionId":"22222222-2222-4222-8222-222222222222",
             "sections":[{"title":"Grammar","questionRevisionIds":["33333333-3333-4333-8333-333333333333"],"cases":[]},
             {"title":"Vocabulary","questionRevisionIds":["33333333-3333-4333-8333-333333333334"],"cases":[]}]}
            """;
    private static final String DIRECT = """
            {"revisionId":"11111111-1111-4111-8111-111111111111","baseRevisionId":"22222222-2222-4222-8222-222222222222",
             "sections":[{"title":"Reading","questionRevisionIds":["33333333-3333-4333-8333-333333333333"],
             "cases":[{"questionRevisionIds":["33333333-3333-4333-8333-333333333333"],"atomic":true,
             "source":{"kind":"DIRECT","text":"The compass points north."}}]}]}
            """;
    private static final String DOCUMENT = """
            {"revisionId":"11111111-1111-4111-8111-111111111112","baseRevisionId":"22222222-2222-4222-8222-222222222222",
             "sections":[{"title":"Reading","questionRevisionIds":["33333333-3333-4333-8333-333333333333"],
             "cases":[{"questionRevisionIds":["33333333-3333-4333-8333-333333333333"],"atomic":true,
             "source":{"kind":"DOCUMENT","documentId":"44444444-4444-4444-8444-444444444444","sourceVersion":0,
             "ranges":[{"start":0,"end":25}]}}]}]}
            """;
    private static final String ACK = """
            {"quizId":"55555555-5555-4555-8555-555555555555","revisionId":"11111111-1111-4111-8111-111111111111",
             "revisionSchemaVersion":3}
            """;
    private static final String SECTIONS_ACK = """
            {"quizId":"55555555-5555-4555-8555-555555555555","revisionId":"11111111-1111-4111-8111-111111111113",
             "revisionSchemaVersion":2}
            """;
    private static final String STRUCTURE = """
            {"quizId":"55555555-5555-4555-8555-555555555555","revisionId":"11111111-1111-4111-8111-111111111111",
             "revisionSchemaVersion":3,"sections":[{"sectionId":"66666666-6666-4666-8666-666666666666","position":0,
             "implicit":false,"title":"Reading","items":[{"itemId":"77777777-7777-4777-8777-777777777777",
             "questionRevisionId":"33333333-3333-4333-8333-333333333333",
             "difficultyLevel":{"scaleVersion":"difficulty-scale/v1","grade":5,"label":"Very Hard","provenance":"RECORDED"}}],"cases":[{
             "caseId":"88888888-8888-4888-8888-888888888888","position":0,"atomic":true,
             "itemIds":["77777777-7777-4777-8777-777777777777"],"textVersion":1,"text":"The compass points north."}]}]}
            """;
    private final QuizSectionAuthoring authoring;

    public QuizSectionAuthoringController(QuizSectionAuthoring authoring) {
        this.authoring = authoring;
    }

    @PostMapping(path = "/structured", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "publishSectionedQuiz", summary = "Publish an immutable sectioned quiz revision",
            description = """
                    Online author operation. An active quiz owner needs QUIZ_UPDATE. QUIZ_MODERATE or QUIZ_ADMIN can publish
                    across ownership and is required for public quizzes. Current question-source authority is checked as in
                    flat publication. A document source additionally requires the caller's current ownership and its saved version.
                    Supply every question revision of the named flat publication exactly once. Use empty cases arrays for
                    sections without cases. The acknowledgement reports format 2 when all sections have no cases and format 3
                    when at least one case is present. Each case
                    captures at most 32 KiB of UTF-8; the revision captures at most 256 KiB. The order of sections, questions and
                    cases is saved. Unknown JSON fields are rejected. No participant starts or flat publication pointer changes.
                    Retry with the same revisionId and identical inputs after an unknown outcome. An exact retry rechecks
                    current quiz authority and returns the original acknowledgement without rereading the document.
                    """)
    @ApiResponse(responseCode = "200", description = "Published or original acknowledgement replayed",
            content = @Content(schema = @Schema(implementation = Acknowledgement.class), examples = {
                    @ExampleObject(name = "Committed revision", value = ACK),
                    @ExampleObject(name = "Committed sections without cases", value = SECTIONS_ACK)}))
    @ApiResponse(responseCode = "409", description = "Conflicting revision identity (QUIZ_STRUCTURE_IDENTITY_CONFLICT) or stale document version (QUIZ_STRUCTURE_STALE_SOURCE)",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuizSectionAuthoringController.StructureProblemDetail.class)))
    @ApiResponse(responseCode = "415", description = "The command requires application/json",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuizSectionAuthoringController.StructureProblemDetail.class)))
    @ApiResponse(responseCode = "422", description = "Invalid case membership, selection or passage limit",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuizSectionAuthoringController.StructureProblemDetail.class)))
    public ResponseEntity<Acknowledgement> publish(@PathVariable UUID quizId,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    schema = @Schema(implementation = PublishSectionedQuizRequest.class), examples = {
                    @ExampleObject(name = "Sections without cases", value = SECTIONS_ONLY),
                    @ExampleObject(name = "Direct text", value = DIRECT), @ExampleObject(name = "Saved document", value = DOCUMENT)}))
            @RequestBody PublishSectionedQuizRequest request) {
        var saved = authoring.publish(request.command(quizId));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Acknowledgement(saved.quizId(), saved.revisionId(), saved.revisionSchemaVersion()));
    }

    @GetMapping(path = "/{revisionId}/structure", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "readAuthorQuizRevisionStructure", summary = "Read the authored structure of one exact quiz revision",
            description = """
                    An active quiz owner needs QUIZ_UPDATE. QUIZ_MODERATE or QUIZ_ADMIN retains existing quiz publication read
                    authority. Returns saved author sections, question difficulty and case passages in order, without answer keys or source document
                    details. A published flat revision has a single implicit section. An older case without a saved passage is
                    unavailable. Online, read-only, unpaginated and Cache-Control: no-store. Does not authorize attempt delivery.
                    """)
    @ApiResponse(responseCode = "200", description = "Exact revision structure",
            content = @Content(schema = @Schema(implementation = AuthorQuizRevisionStructure.class),
                    examples = @ExampleObject(name = "Structured revision", value = STRUCTURE)))
    @ApiResponse(responseCode = "422", description = "Revision format or required case text unavailable",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuizSectionAuthoringController.StructureProblemDetail.class)))
    public ResponseEntity<AuthorQuizRevisionStructure> read(@PathVariable UUID quizId, @PathVariable UUID revisionId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(AuthorQuizRevisionStructure.from(authoring.read(quizId, revisionId)));
    }

    @Schema(name = "QuizStructureProblemDetail", description = "RFC 7807 problem with optional QuizMaker extensions.", requiredProperties = "status")
    public record StructureProblemDetail(@Schema(format = "uri-reference") String type, String title, int status,
                                         String detail, @Schema(format = "uri-reference") String instance,
                                         String code, Instant timestamp) { }

    @Schema(name = "SectionedQuizPublicationAcknowledgement",
            requiredProperties = {"quizId", "revisionId", "revisionSchemaVersion"})
    public record Acknowledgement(UUID quizId, UUID revisionId,
                                  @Schema(minimum = "2", maximum = "3") int revisionSchemaVersion) {
        @Override public String toString() { return "SectionedQuizPublicationAcknowledgement[redacted]"; }
    }
}
