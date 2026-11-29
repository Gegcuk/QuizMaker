package uk.gegc.quizmaker.features.question.api.translation;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uk.gegc.quizmaker.features.question.application.QuestionTranslationService;

import static uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.*;

@RestController
@RequestMapping(path = "/api/v1/questions/{questionId}/revisions/{questionRevisionId}/translations",
        produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Questions")
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "400", description = "Invalid request or unsupported language code",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuestionTranslationController.QuestionTranslationProblemDetail.class)))
@ApiResponse(responseCode = "401", description = "Authentication required",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuestionTranslationController.QuestionTranslationProblemDetail.class)))
@ApiResponse(responseCode = "404", description = "Source, translation, or current owner authority is unavailable",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuestionTranslationController.QuestionTranslationProblemDetail.class)))
@ApiResponse(responseCode = "500", description = "Stored translation or source evidence is invalid",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuestionTranslationController.QuestionTranslationProblemDetail.class)))
@ApiResponse(responseCode = "503", description = "Persistence unavailable. Retry writes with the same command and inputs.",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuestionTranslationController.QuestionTranslationProblemDetail.class)))
public class QuestionTranslationController {
    private static final String OWNER = "Online only. Requires the active recorded question-source owner and QUESTION_UPDATE. ";
    private static final String LANGUAGE = "Language is an exact lowercase ISO 639-1 code with no default. ";
    private final QuestionTranslationService translations;

    public QuestionTranslationController(QuestionTranslationService translations) {
        this.translations = translations;
    }

    @GetMapping("/manifest")
    @Operation(operationId = "getQuestionTranslationManifest", summary = "Read the source material required for translation",
            description = OWNER + "Each field is tied to the exact published question revision. Image-only items have no ITEM_TEXT field. "
                    + "The manifest can contain private authored answer text, hints and explanations.")
    @ApiResponse(responseCode = "200", description = "Versioned source material required for translation",
            content = @Content(schema = @Schema(implementation = TranslationManifestResponse.class)))
    public ResponseEntity<TranslationManifestResponse> manifest(@PathVariable UUID questionId,
            @PathVariable UUID questionRevisionId) {
        return privateResponse(new TranslationManifestResponse(questionId, questionRevisionId, SCHEMA_VERSION,
                translations.manifest(questionId, questionRevisionId)));
    }

    @GetMapping
    @Operation(operationId = "listQuestionTranslationLanguages", summary = "List the latest saved version per language",
            description = OWNER + "One entry per saved ISO 639-1 language, ordered by language code. Includes incomplete versions.")
    @ApiResponse(responseCode = "200", description = "Latest version metadata for each saved language",
            content = @Content(schema = @Schema(implementation = TranslationLanguagesResponse.class)))
    public ResponseEntity<TranslationLanguagesResponse> languages(@PathVariable UUID questionId,
            @PathVariable UUID questionRevisionId) {
        return privateResponse(new TranslationLanguagesResponse(questionId, questionRevisionId,
                translations.languages(questionId, questionRevisionId)));
    }

    @GetMapping("/{language}")
    @Operation(operationId = "getCurrentQuestionTranslation", summary = "Read the latest saved translation",
            description = OWNER + LANGUAGE + "Returns the most recent author version, which may be incomplete.")
    @ApiResponse(responseCode = "200", description = "Latest saved author version",
            content = @Content(schema = @Schema(implementation = QuestionTranslationResponse.class)))
    public ResponseEntity<QuestionTranslationResponse> current(@PathVariable UUID questionId,
            @PathVariable UUID questionRevisionId,
            @Parameter(description = LANGUAGE, schema = @Schema(pattern = "[a-z]{2}", example = "es")) @PathVariable String language) {
        return privateResponse(response(questionId, questionRevisionId, translations.current(questionId, questionRevisionId, language)));
    }

    @GetMapping("/{language}/versions/{translationVersionId}")
    @Operation(operationId = "getQuestionTranslationVersion", summary = "Read an exact saved translation version",
            description = OWNER + LANGUAGE + "A later edit cannot change this version.")
    @ApiResponse(responseCode = "200", description = "Exact immutable author version",
            content = @Content(schema = @Schema(implementation = QuestionTranslationResponse.class)))
    public ResponseEntity<QuestionTranslationResponse> version(@PathVariable UUID questionId,
            @PathVariable UUID questionRevisionId,
            @Parameter(description = LANGUAGE, schema = @Schema(pattern = "[a-z]{2}", example = "es")) @PathVariable String language,
            @PathVariable UUID translationVersionId) {
        return privateResponse(response(questionId, questionRevisionId,
                translations.read(questionId, questionRevisionId, language, translationVersionId)));
    }

    @PostMapping(path = "/{language}/versions", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "saveQuestionTranslationVersion", summary = "Save a new immutable translation version",
            description = OWNER + LANGUAGE + """
                    Use expectedVersion 0 for the first version in a language. Send the complete set of translated fields
                    currently available. Omitted required fields produce INCOMPLETE with missingFields. COMPLETE only
                    establishes question-level authoring completeness. It does not enable participant language selection.
                    For FILL_GAP, preserve numeric gap IDs and marker counts. A complete translation with a bank
                    must preserve each gap's original option ID. The translated answer must match that option's
                    translated label after trimming and case normalization independent of the server locale.
                    On a lost response retry the same commandId, language, expectedVersion and identical field list in the
                    same order. A command ID is scoped to the source question revision. An exact replay returns the
                    original acknowledgement even after a newer translation is saved. The request limit is 512 KiB.
                    """)
    @ApiResponse(responseCode = "200", description = "Saved translation or original exact replay",
            content = @Content(schema = @Schema(implementation = QuestionTranslationResponse.class), examples = @ExampleObject(
                    name = "Incomplete translation", value = """
                    {"questionId":"11111111-1111-4111-8111-111111111111",
                    "questionRevisionId":"22222222-2222-4222-8222-222222222222",
                    "translationVersionId":"33333333-3333-4333-8333-333333333333",
                    "schemaVersion":1,"language":"es","version":1,"status":"INCOMPLETE",
                    "createdAt":"2026-11-29T10:00:00Z",
                    "fields":[{"key":{"kind":"QUESTION_TEXT"},"text":"¿Cuál es la capital?"}],
                    "missingFields":[{"kind":"ITEM_TEXT","itemId":"44444444-4444-4444-8444-444444444444"}]}
                    """)))
    @ApiResponse(responseCode = "409", description = "Stale expected version or changed command replay",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuestionTranslationController.QuestionTranslationProblemDetail.class)))
    @ApiResponse(responseCode = "415", description = "The command requires an application/json request",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuestionTranslationController.QuestionTranslationProblemDetail.class)))
    @ApiResponse(responseCode = "422", description = "Unknown or duplicate field, invalid text, invalid gap markers, or inconsistent complete FILL_GAP content",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = QuestionTranslationController.QuestionTranslationProblemDetail.class)))
    public ResponseEntity<QuestionTranslationResponse> save(@PathVariable UUID questionId,
            @PathVariable UUID questionRevisionId,
            @Parameter(description = LANGUAGE, schema = @Schema(pattern = "[a-z]{2}", example = "es")) @PathVariable String language,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(
                    schema = @Schema(implementation = SaveQuestionTranslationRequest.class), examples = @ExampleObject(
                    value = """
                    {"commandId":"55555555-5555-4555-8555-555555555555","expectedVersion":0,
                    "fields":[{"key":{"kind":"QUESTION_TEXT"},"text":"¿Cuál es la capital?"}]}
                    """)))
            @Valid @RequestBody SaveQuestionTranslationRequest request) {
        var saved = translations.save(questionId, questionRevisionId, language,
                new Save(request.commandId(), request.expectedVersion(), request.fields()));
        return privateResponse(response(questionId, questionRevisionId, saved));
    }

    private static QuestionTranslationResponse response(UUID questionId, UUID revisionId, Version saved) {
        return new QuestionTranslationResponse(questionId, revisionId, saved.id(), SCHEMA_VERSION,
                saved.language(), saved.version(), saved.material().status(), saved.createdAt(),
                saved.material().fields(), saved.material().missingFields());
    }

    private static <T> ResponseEntity<T> privateResponse(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @Schema(name = "SaveQuestionTranslationRequest")
    public record SaveQuestionTranslationRequest(@NotNull UUID commandId,
            @Schema(minimum = "0", maximum = "2147483646") @NotNull @PositiveOrZero Integer expectedVersion,
            @NotNull @Size(max = MAX_FIELDS) List<@NotNull Field> fields) {
        @Override public String toString() { return "SaveQuestionTranslationRequest[redacted]"; }
    }

    @Schema(name = "QuestionTranslationResponse")
    public record QuestionTranslationResponse(UUID questionId, UUID questionRevisionId, UUID translationVersionId,
            int schemaVersion, String language, int version, Status status, Instant createdAt,
            List<Field> fields, List<Key> missingFields) {
        @Override public String toString() { return "QuestionTranslationResponse[redacted]"; }
    }

    @Schema(name = "TranslationManifestResponse")
    public record TranslationManifestResponse(UUID questionId, UUID questionRevisionId, int schemaVersion,
            List<RequiredField> requiredFields) {
        @Override public String toString() { return "TranslationManifestResponse[redacted]"; }
    }

    @Schema(name = "QuestionTranslationProblemDetail", description = "RFC 7807 problem with optional QuizMaker extensions.")
    public record QuestionTranslationProblemDetail(
            @Schema(format = "uri-reference") String type, String title, int status, String detail,
            @Schema(format = "uri-reference") String instance, String code, Instant timestamp) { }

    @Schema(name = "TranslationLanguagesResponse")
    public record TranslationLanguagesResponse(UUID questionId, UUID questionRevisionId, List<Language> languages) { }
}
