package uk.gegc.quizmaker.features.quiz.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.CacheControl;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.quiz.application.AdaptivePublicationService;
import uk.gegc.quizmaker.features.quiz.application.AdaptivePublicationService.Draft;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveCoverage;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveStrategyConfig;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveStrategyConfig.Requirement;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/quizzes/{quizId}/publications/adaptive")
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "400", description = "Malformed request", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "404", description = "Quiz, sources or topic scope unavailable", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "422", description = "Unsupported rules, invalid bank or unmet requirement (gap)", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "500", description = "Invalid retained evidence", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "503", description = "Check unavailable or outcome unknown. Retry identical inputs", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
public class AdaptivePublicationController {
    private static final String AUTH = "Online only. Requires owner QUIZ_UPDATE or QUIZ_MODERATE/QUIZ_ADMIN. "
            + "Public publication requires moderation. Other authors’ sources require moderation or QUESTION_ADMIN. "
            + "Topics require TAG_READ/TAG_ADMIN and current scope access. ";
    private static final String HASH = "^[0-9a-f]{64}$";
    private static final String SAMPLE = """
            "quizRevisionId":"3ca35091-d961-484a-8529-2350672c2202","quizPublicationVersion":1,
            "configuration":{"version":1,"excludedQuestionRevisionIds":[],
            "first":{"topicId":"38b0b24f-4dbf-43a8-b1f2-c32945721f24","difficulty":2,"reserves":[]},
            "afterCorrect":{"topicId":"38b0b24f-4dbf-43a8-b1f2-c32945721f24","difficulty":2,"reserves":[]},
            "afterIncorrect":{"topicId":"38b0b24f-4dbf-43a8-b1f2-c32945721f24","difficulty":2,"reserves":[]}}
            """;
    private final AdaptivePublicationService publications;

    public AdaptivePublicationController(AdaptivePublicationService publications) { this.publications = publications; }

    @PostMapping(value = "/preview", consumes = "application/json", produces = "application/json")
    @Operation(operationId = "previewAdaptiveCoverage", summary = "Check static Adaptive bank coverage",
            description = AUTH + "Non-paginated, distinct counts. A changed fingerprint or superseded publication "
                    + "is stale. No participant history or admission guarantee. Insufficient coverage returns 200.")
    @ApiResponse(responseCode = "200", description = "Coverage as of the supplied revision and rules",
            content = @Content(schema = @Schema(implementation = CoverageResponse.class), examples = @ExampleObject(value = """
                    {"fingerprint":"4350a3b27405c5b0ed0ed014df4179bd76ba3d9833399f2753db5c8c2060dd27",
                     "asOf":"2026-10-22T12:00:00Z","stale":false,"eligibleTotal":20,"requiredMinimum":5,
                     "maximumItems":20,"sufficient":true,"counts":[{"topicId":"38b0b24f-4dbf-43a8-b1f2-c32945721f24",
                     "difficulty":2,"eligible":20}]}
                    """)))
    public ResponseEntity<CoverageResponse> preview(@PathVariable UUID quizId,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    schema = @Schema(implementation = PreviewRequest.class), examples = @ExampleObject(value = "{" + SAMPLE + "}")))
            @Valid @RequestBody PreviewRequest request) {
        var result = publications.preview(new Draft(quizId, request.quizRevisionId(), request.quizPublicationVersion(),
                request.configuration().rules()), request.previousFingerprint());
        var c = result.coverage();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new CoverageResponse(result.fingerprint(),
                result.asOf(), result.stale(), c.eligibleTotal(), c.requiredMinimum(), c.maximumItems(),
                c.sufficient(), c.counts().stream().map(Count::from).toList(), Gap.from(c.gap())));
    }

    @PostMapping(consumes = "application/json", produces = "application/json")
    @Operation(operationId = "publishAdaptiveConfiguration", summary = "Publish immutable Adaptive rules",
            description = AUTH + "Rechecks coverage on the current flat revision. Use the preview fingerprint. "
                    + "Retry with the same command ID and inputs to recover the original acknowledgement. No activation.")
    @ApiResponse(responseCode = "200", description = "Published or recovered configuration",
            content = @Content(schema = @Schema(implementation = Published.class), examples = @ExampleObject(value = """
                    {"configurationId":"e926159a-55b8-4479-8f05-9471ff878a63","replayed":false,
                     "fingerprint":"4350a3b27405c5b0ed0ed014df4179bd76ba3d9833399f2753db5c8c2060dd27"}
                    """)))
    @ApiResponse(responseCode = "409", description = "Stale version, changed fingerprint or command conflict", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    public ResponseEntity<Published> publish(@PathVariable UUID quizId,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    schema = @Schema(implementation = PublishRequest.class), examples = @ExampleObject(value = """
                            {"expectedFingerprint":"4350a3b27405c5b0ed0ed014df4179bd76ba3d9833399f2753db5c8c2060dd27",
                             "commandId":"25a5c49d-aa37-40f4-90b4-ca99de117287",
                            """ + SAMPLE + "}")))
            @Valid @RequestBody PublishRequest request) {
        var saved = publications.publish(new Draft(quizId, request.quizRevisionId(), request.quizPublicationVersion(),
                request.configuration().rules()), request.commandId(), request.expectedFingerprint());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                new Published(saved.configurationId(), saved.fingerprint(), saved.replayed()));
    }

    @Schema(name = "AdaptiveCoverageRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record PreviewRequest(@NotNull UUID quizRevisionId, @NotNull @Positive Long quizPublicationVersion,
            @Valid @NotNull Configuration configuration, @Pattern(regexp = HASH) String previousFingerprint) {
        @Override public String toString() { return "AdaptiveCoverageRequest[redacted]"; }
    }

    @Schema(name = "PublishAdaptiveConfigurationRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record PublishRequest(@NotNull UUID quizRevisionId, @NotNull @Positive Long quizPublicationVersion,
            @Valid @NotNull Configuration configuration, @NotNull UUID commandId,
            @NotNull @Pattern(regexp = HASH) String expectedFingerprint) {
        @Override public String toString() { return "PublishAdaptiveConfigurationRequest[redacted]"; }
    }

    @Schema(name = "AdaptiveRequirement", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record Target(@Schema(nullable = true) UUID topicId,
            @Schema(nullable = true, description = "Grade on difficulty-scale/v1") @Min(1) @Max(5) Integer difficulty,
            @Schema(description = "Ordered distinct reserve grades after exhaustion. Empty means none.")
            @NotNull @Size(max = 4) List<@NotNull @Min(1) @Max(5) Integer> reserves) {
        static Requirement rule(Target t) { return t == null ? null : new Requirement(t.topicId, t.difficulty, t.reserves); }
    }

    @Schema(name = "AdaptiveStage", additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
            description = "Topic, grade or both. Positive points per correct answer, zero for a miss. "
                    + "Count correct answers cumulatively here. Omit correctToAdvance only on the final stage. "
                    + "An optional answerLimit counts all answers here. Promotion wins on its last slot.")
    public record Stage(@NotNull @Valid Target requirement, @Min(1) @Max(19) Integer correctToAdvance,
            @Min(1) @Max(20) Integer answerLimit, @NotNull @Positive Integer points) {
        AdaptiveStrategyConfig.Stage rule() {
            return new AdaptiveStrategyConfig.Stage(Target.rule(requirement), correctToAdvance, answerLimit, points);
        }
    }

    @Schema(name = "AdaptiveStaircase", additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
            description = "Maximum 20 answers. Optional passingPoints sets the inclusive pass mark, otherwise score "
                    + "only. Optional stopAtPoints ends the test immediately at or above this score.")
    public record Staircase(@NotNull @Size(min = 1, max = 20) List<@Valid @NotNull Stage> stages,
            @Positive Long passingPoints, @Positive Long stopAtPoints) {
        AdaptiveStrategyConfig.Staircase rules() {
            return new AdaptiveStrategyConfig.Staircase(stages.stream().map(Stage::rule).toList(), passingPoints, stopAtPoints);
        }
    }

    @Schema(name = "AdaptiveConfiguration", additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
            description = "Version 1 requires first, afterCorrect and afterIncorrect, each with topic and grade. "
                    + "Stops at 80% correct from answer 5 or at 20. Version 2 requires only staircase for progression. "
                    + "Both require a distinct list of excluded question revisions, possibly empty.")
    public record Configuration(@NotNull @Schema(allowableValues = {"1", "2"}) Integer version,
            @Valid Target first, @Valid Target afterCorrect, @Valid Target afterIncorrect,
            @NotNull List<@NotNull UUID> excludedQuestionRevisionIds, @Valid Staircase staircase) {
        AdaptiveStrategyConfig rules() {
            return new AdaptiveStrategyConfig(version, Target.rule(first), Target.rule(afterCorrect),
                    Target.rule(afterIncorrect), excludedQuestionRevisionIds, staircase == null ? null : staircase.rules());
        }
        @Override public String toString() { return "AdaptiveConfiguration[redacted]"; }
    }

    @Schema(name = "AdaptiveCoverageCount")
    public record Count(@Schema(types = {"string", "null"}, format = "uuid") UUID topicId,
            @Schema(types = {"integer", "null"}, format = "int32") Integer difficulty, int eligible) {
        static Count from(AdaptiveCoverage.Count c) { return new Count(c.topicId(), c.difficulty(), c.eligible()); }
    }
    @Schema(name = "AdaptiveCoverageGap", types = {"object", "null"})
    public record Gap(int position, @Schema(types = {"string", "null"}, format = "uuid") UUID topicId,
            @Schema(types = {"integer", "null"}, format = "int32") Integer difficulty, List<Integer> reserves) {
        static Gap from(AdaptiveCoverage.Gap g) {
            return g == null ? null : new Gap(g.position(), g.topicId(), g.difficulty(), g.reserves());
        }
    }
    @Schema(name = "AdaptiveCoverage")
    public record CoverageResponse(String fingerprint, Instant asOf, boolean stale, int eligibleTotal,
            @Schema(description = "Shortest permitted route, in answers") int requiredMinimum,
            @Schema(description = "Longest permitted route, in answers") int maximumItems,
            boolean sufficient, List<Count> counts, @Schema(nullable = true) Gap gap) {
        @Override public String toString() { return "AdaptiveCoverage[redacted]"; }
    }
    @Schema(name = "PublishedAdaptiveConfiguration")
    public record Published(UUID configurationId, String fingerprint, boolean replayed) {
        @Override public String toString() { return "PublishedAdaptiveConfiguration[redacted]"; }
    }
}
