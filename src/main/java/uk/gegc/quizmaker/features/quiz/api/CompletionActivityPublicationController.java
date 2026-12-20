package uk.gegc.quizmaker.features.quiz.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.http.CacheControl;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.quiz.application.CompletionActivityPublicationService;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/quizzes/{quizId}/publications/activities")
@SecurityRequirement(name = "bearerAuth")
public class CompletionActivityPublicationController {
    private final CompletionActivityPublicationService publications;

    public CompletionActivityPublicationController(CompletionActivityPublicationService publications) {
        this.publications = publications;
    }

    @PostMapping(consumes = "application/json", produces = "application/json")
    @Operation(operationId = "publishCompletionActivity", summary = "Publish a completion-only activity",
            description = """
                    Publish version 1 of a completion-only activity on an exact current flat quiz revision.
                    The online activity uses every question in the saved order, with free navigation and no timer.
                    Supply the required question revision IDs from the quiz publication. Other questions are optional.
                    Publication checks the current quiz publication and question-source authorities.
                    Start expectedActivityVersion at zero. Repeat the original command ID and body after a lost
                    acknowledgement. Authorized exact replay returns the original activity publication.
                    A new publication supersedes the previous activity for new starts.
                    """)
    @ApiResponse(responseCode = "200", description = "Published or recovered activity",
            content = @Content(schema = @Schema(implementation = PublicationResponse.class),
                    examples = @ExampleObject(value = """
                            {"publicationId":"e926159a-55b8-4479-8f05-9471ff878a63",
                             "quizRevisionId":"3ca35091-d961-484a-8529-2350672c2202","quizPublicationVersion":1,
                             "activityVersion":1,"policyVersion":1,"noticeVersion":1,"questionCount":2,"replayed":false}
                            """)))
    @ApiResponse(responseCode = "400", description = "Invalid request", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "404", description = "Quiz or question-source authority unavailable", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "409", description = "Stale publication or command conflict", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "422", description = "Unsupported version or invalid requirements", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "503", description = "Retry the original command after an unavailable or uncertain outcome", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    public ResponseEntity<PublicationResponse> publish(@PathVariable UUID quizId,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    schema = @Schema(implementation = PublishRequest.class), examples = @ExampleObject(value = """
                            {"policyVersion":1,"commandId":"38b0b24f-4dbf-43a8-b1f2-c32945721f24",
                             "quizRevisionId":"3ca35091-d961-484a-8529-2350672c2202","quizPublicationVersion":1,
                             "expectedActivityVersion":0,"requiredQuestionRevisionIds":["98c06f85-ebb1-4640-af5d-bb9dda35bf08"]}
                            """)))
            @Valid @RequestBody PublishRequest request) {
        var saved = publications.publish(quizId, new CompletionActivityPublicationService.Command(request.policyVersion(),
                request.commandId(), request.quizRevisionId(), request.quizPublicationVersion(),
                request.expectedActivityVersion(), request.requiredQuestionRevisionIds()));
        var p = saved.publication();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new PublicationResponse(p.id(),
                p.quizRevisionId(), p.quizPublicationVersion(), p.activityVersion(), p.policyVersion(), p.noticeVersion(),
                p.questionCount(), saved.replayed()));
    }

    @Schema(name = "PublishCompletionActivityRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record PublishRequest(@NotNull @Schema(allowableValues = "1") Integer policyVersion, @NotNull UUID commandId,
            @NotNull UUID quizRevisionId, @NotNull @Positive Long quizPublicationVersion,
            @NotNull @PositiveOrZero Long expectedActivityVersion, @NotNull List<@NotNull UUID> requiredQuestionRevisionIds) {
        @Override public String toString() { return "PublishCompletionActivityRequest[redacted]"; }
    }

    @Schema(name = "PublishedCompletionActivity")
    public record PublicationResponse(UUID publicationId, UUID quizRevisionId, long quizPublicationVersion,
            long activityVersion, int policyVersion, int noticeVersion, int questionCount, boolean replayed) {
        @Override public String toString() { return "PublishedCompletionActivity[redacted]"; }
    }
}
