package uk.gegc.quizmaker.features.quiz.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Valid;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.SortDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import uk.gegc.quizmaker.shared.api.advice.RedactRequestValues;
import uk.gegc.quizmaker.shared.security.annotation.RequirePermission;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import uk.gegc.quizmaker.features.attempt.api.dto.AttemptDto;
import uk.gegc.quizmaker.features.attempt.api.dto.AttemptStatsDto;
import uk.gegc.quizmaker.features.attempt.application.AttemptService;
import uk.gegc.quizmaker.features.document.api.dto.ProcessDocumentRequest;
import uk.gegc.quizmaker.features.document.application.DocumentProcessingService;
import uk.gegc.quizmaker.features.document.application.DocumentValidationService;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.api.dto.*;
import uk.gegc.quizmaker.features.quiz.application.ModerationService;
import uk.gegc.quizmaker.features.quiz.application.QuizExportService;
import uk.gegc.quizmaker.features.quiz.application.imports.QuizImportService;
import uk.gegc.quizmaker.features.quiz.api.dto.imports.ImportSummaryDto;
import uk.gegc.quizmaker.features.quiz.api.dto.imports.QuizImportRequest;
import uk.gegc.quizmaker.features.quiz.api.dto.export.QuizExportFilter;
import uk.gegc.quizmaker.features.quiz.config.QuizImportProperties;
import uk.gegc.quizmaker.features.quiz.domain.model.ExportFormat;
import uk.gegc.quizmaker.features.quiz.domain.model.export.ExportFile;
import uk.gegc.quizmaker.features.quiz.infra.ExportMediaTypeResolver;
import uk.gegc.quizmaker.features.quiz.application.QuizGenerationJobService;
import uk.gegc.quizmaker.features.quiz.application.QuizService;
import uk.gegc.quizmaker.features.quiz.domain.model.QuizImportOptions;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.features.quiz.domain.model.GenerationStatus;
import uk.gegc.quizmaker.features.quiz.domain.model.QuizGenerationJob;
import uk.gegc.quizmaker.features.quiz.domain.model.Visibility;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizGenerationJobRepository;
import uk.gegc.quizmaker.features.result.api.dto.LeaderboardEntryDto;
import uk.gegc.quizmaker.features.result.api.dto.QuizResultSummaryDto;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.shared.api.advice.GlobalExceptionHandler;
import uk.gegc.quizmaker.shared.exception.ForbiddenException;
import uk.gegc.quizmaker.shared.exception.ResourceNotFoundException;
import uk.gegc.quizmaker.shared.exception.UnauthorizedException;
import uk.gegc.quizmaker.shared.exception.ValidationException;
import uk.gegc.quizmaker.shared.rate_limit.RateLimitService;
import uk.gegc.quizmaker.shared.util.TrustedProxyUtil;
import uk.gegc.quizmaker.shared.validation.GenerationLanguagePolicy;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;


@Tag(name = "Quizzes", description = "Operations for creating, reading, updating, deleting and associating quizzes.")
@RestController
@RequestMapping("/api/v1/quizzes")
@RequiredArgsConstructor
@Validated
@Slf4j
public class QuizController {
    private static final String GENERATION_QUEUE_DESCRIPTION = " Optional queuePosition (1-based), jobsAhead, and queuePositionAsOf describe a single global FIFO admission snapshot. "
            + "Earlier interrupted work eligible for recovery counts ahead; already running jobs are never preempted. "
            + "Positions can increase after recovery and are not completion estimates. All three fields are null after admission, "
            + "for terminal/legacy/inconsistent jobs, or when the optional queue read fails; the existing status remains available. "
            + "Only the authenticated owner's numeric positions are returned, without other users or job details.";
    private static final String GENERATION_STATUS_QUEUED_EXAMPLE = """
            {"jobId":"d290f1ee-6c54-4b01-90e6-d701748f0851","status":"PENDING",
             "progressPercentage":0.0,"queuePosition":2,"jobsAhead":1,"queuePositionAsOf":"2026-10-20T12:00:00Z"}
            """;

    private static final String GENERATION_EXECUTION_DESCRIPTION = " Accepted jobs wait in global FIFO order, without user or tier priority. "
            + "Default limits are four active jobs and two concurrent chunks per job; completion order may differ. "
            + "AI generation has a five-minute deadline from first execution, excluding queue wait and retained across restart. "
            + "On expiry, strictly more than 80% validated coverage may complete under the existing billing tariff; otherwise the job fails without charge. "
            + "Invalid generation settings return a 400 problem without echoing supplied values. After acceptance, "
            + "check generation status for a safe failure description. "
            + "Finalization can finish after the deadline. Jobs already started before this policy was introduced retain their previous deadline behavior. "
            + "One account shares three accepted starts across document, text, and upload in the 60 seconds from its first accepted start. "
            + "The account can have one active job, including a queued job. Authorized exact retries return the existing job without consuming a start.";

    private static final String GENERATION_START_LIMIT_EXAMPLE = """
            {"type":"https://quizzence.com/docs/errors/rate-limit-exceeded","title":"Rate Limit Exceeded",
             "status":429,"detail":"Three quiz-generation jobs have already been accepted in this minute.","retryAfterSeconds":15}
            """;

    private static final String BULK_QUIZ_UPDATE_REQUEST_EXAMPLE = """
            {
              "quizIds": [
                "d290f1ee-6c54-4b01-90e6-d701748f0851",
                "f3e2d1c0-b9a8-4765-8432-10fedcba9876"
              ],
              "update": {
                "visibility": "PRIVATE",
                "timerEnabled": false
              }
            }
            """;

    private static final String BULK_QUIZ_UPDATE_RESULT_EXAMPLE = """
            {
              "successfulIds": ["d290f1ee-6c54-4b01-90e6-d701748f0851"],
              "failures": {
                "f3e2d1c0-b9a8-4765-8432-10fedcba9876": "Quiz not found"
              }
            }
            """;

    private static final String GENERATION_JOBS_PAGE_EXAMPLE = """
            {
              "content": [
                {
                  "jobId": "d290f1ee-6c54-4b01-90e6-d701748f0851",
                  "status": "PROCESSING",
                  "totalChunks": 5,
                  "processedChunks": 5,
                  "progressPercentage": 99.0,
                  "currentChunk": "Finalizing generated quiz",
                  "totalTasks": 10,
                  "completedTasks": 10,
                  "lastCompletedType": null,
                  "estimatedCompletion": "2026-07-21T23:20:00",
                  "errorMessage": null,
                  "totalQuestionsGenerated": 8,
                  "elapsedTimeSeconds": 120,
                  "estimatedTimeRemainingSeconds": 180,
                  "generatedQuizId": null,
                  "startedAt": "2026-07-21T23:15:00",
                  "completedAt": null,
                  "billingReservationId": null,
                  "reservationExpiresAt": null,
                  "billingEstimatedTokens": null,
                  "billingCommittedTokens": null,
                  "billingState": null,
                  "inputPromptTokens": null,
                  "estimationVersion": null,
                  "coverage": {
                    "outcome": "PARTIAL",
                    "thresholdPercent": 80,
                    "requested": 10,
                    "accepted": 9,
                    "missing": 1,
                    "discarded": 2,
                    "types": [
                      {"questionType": "MCQ_SINGLE", "requested": 5, "accepted": 5, "missing": 0},
                      {"questionType": "FILL_GAP", "requested": 5, "accepted": 4, "missing": 1}
                    ]
                  }
                }
              ],
              "totalPages": 1,
              "totalElements": 1,
              "size": 20,
              "number": 0,
              "sort": {"sorted": true, "unsorted": false, "empty": false},
              "first": true,
              "last": true,
              "numberOfElements": 1,
              "empty": false,
              "pageable": {
                "pageNumber": 0,
                "pageSize": 20,
                "offset": 0,
                "sort": {"sorted": true, "unsorted": false, "empty": false},
                "paged": true,
                "unpaged": false
              }
            }
            """;

    private static final String GENERATION_STATUS_PROCESSING_EXAMPLE = """
            {
              "jobId": "d290f1ee-6c54-4b01-90e6-d701748f0851",
              "status": "PROCESSING",
              "totalChunks": 5,
              "processedChunks": 5,
              "progressPercentage": 99.0,
              "currentChunk": "Finalizing generated quiz",
              "totalTasks": 10,
              "completedTasks": 10,
              "generatedQuizId": null,
              "coverage": {
                "outcome": "PARTIAL",
                "thresholdPercent": 80,
                "requested": 10,
                "accepted": 9,
                "missing": 1,
                "discarded": 2,
                "types": [
                  {"questionType": "MCQ_SINGLE", "requested": 5, "accepted": 5, "missing": 0},
                  {"questionType": "FILL_GAP", "requested": 5, "accepted": 4, "missing": 1}
                ]
              }
            }
            """;

    private static final String GENERATION_STATUS_FAILED_EXAMPLE = """
            {
              "jobId": "d290f1ee-6c54-4b01-90e6-d701748f0851",
              "status": "FAILED",
              "progressPercentage": 99.0,
              "currentChunk": "Generation failed coverage: 8/10 accepted",
              "errorMessage": "Generated question coverage did not exceed the required threshold",
              "generatedQuizId": null,
              "completedAt": "2026-07-21T23:20:00",
              "coverage": {
                "outcome": "FAILED_THRESHOLD",
                "thresholdPercent": 80,
                "requested": 10,
                "accepted": 8,
                "missing": 2,
                "discarded": 0,
                "types": [
                  {"questionType": "MCQ_SINGLE", "requested": 10, "accepted": 8, "missing": 2}
                ]
              }
            }
            """;

    private static final String GENERATION_STATUS_CANCELLED_EXAMPLE = """
            {
              "jobId": "d290f1ee-6c54-4b01-90e6-d701748f0851",
              "status": "CANCELLED",
              "progressPercentage": 65.0,
              "currentChunk": "Cancelled by user",
              "errorMessage": "Cancelled by user",
              "generatedQuizId": null,
              "completedAt": "2026-07-21T23:18:00",
              "coverage": null
            }
            """;

    private static final String GENERATION_STATUS_COMPLETED_EXAMPLE = """
            {
              "jobId": "d290f1ee-6c54-4b01-90e6-d701748f0851",
              "status": "COMPLETED",
              "totalChunks": 5,
              "processedChunks": 5,
              "progressPercentage": 100.0,
              "currentChunk": "Finalized",
              "totalTasks": 10,
              "completedTasks": 10,
              "generatedQuizId": "f3e2d1c0-b9a8-4765-8432-10fedcba9876",
              "completedAt": "2026-07-21T23:20:00",
              "coverage": {
                "outcome": "COMPLETE",
                "thresholdPercent": 80,
                "requested": 10,
                "accepted": 10,
                "missing": 0,
                "discarded": 1,
                "types": [
                  {"questionType": "MCQ_SINGLE", "requested": 5, "accepted": 5, "missing": 0},
                  {"questionType": "FILL_GAP", "requested": 5, "accepted": 5, "missing": 0}
                ]
              }
            }
            """;

    private static final String GENERATION_STATUS_LEGACY_EXAMPLE = """
            {
              "jobId": "d290f1ee-6c54-4b01-90e6-d701748f0851",
              "status": "COMPLETED",
              "progressPercentage": 100.0,
              "generatedQuizId": "f3e2d1c0-b9a8-4765-8432-10fedcba9876",
              "completedAt": "2026-07-01T12:00:00",
              "coverage": null
            }
            """;

    private final QuizService quizService;
    private final AttemptService attemptService;
    private final DocumentProcessingService documentProcessingService;
    private final DocumentValidationService documentValidationService;
    private final QuizGenerationJobService jobService;
    private final QuizGenerationJobRepository jobRepository;
    private final ObjectMapper objectMapper;
    private final Validator validator;
    private final RateLimitService rateLimitService;
    private final TrustedProxyUtil trustedProxyUtil;
    private final ModerationService moderationService;
    private final UserRepository userRepository;
    private final QuizExportService quizExportService;
    private final ExportMediaTypeResolver exportMediaTypeResolver;
    private final QuizImportService quizImportService;
    private final QuizImportProperties quizImportProperties;

    @Operation(
            summary = "Create a new quiz",
            description = "Create a new quiz. Requires QUIZ_CREATE permission. Non-moderators can only create PRIVATE/DRAFT quizzes. Returns the generated UUID of the created quiz. When categoryId is omitted or invalid, the default category configured via quiz.default-category-id is used."
    )
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            description = "Payload for creating a new quiz",
            required = true,
            content = @Content(
                    schema = @Schema(implementation = CreateQuizRequest.class)
            )
    )
    @PostMapping
    @RequirePermission(PermissionName.QUIZ_CREATE)
    public ResponseEntity<Map<String, UUID>> createQuiz(@RequestBody @Valid CreateQuizRequest request,
                                                        Authentication authentication) {
        UUID quizId = quizService.createQuiz(authentication.getName(), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("quizId", quizId));
    }

    @Operation(
            summary = "List quizzes with pagination and optional filters",
            description = "Returns a page of quizzes based on scope. Default scope shows only public quizzes. Use scope=me to see your own quizzes, scope=all for moderators to see all quizzes. Only scope=me includes the private read-only isNew field. Newly completed AI quizzes remain new until explicit POST /{quizId}/seen; historical, manual, and imported quizzes are already seen. Listing, filtering, sorting, and pagination never acknowledge. Owner lists use private revalidation that changes after acknowledgement."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Typed quiz page; isNew is present only for scope=me"),
            @ApiResponse(responseCode = "304", description = "Matching page validator; no response body", content = @Content),
            @ApiResponse(responseCode = "400", description = "Invalid pagination or filters", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "401", description = "Invalid supplied authentication", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "403", description = "Authentication required for scope=me, or moderator permission required for scope=all", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "429", description = "Existing search request limit exceeded", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "500", description = "Unable to read quiz page", content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class)))
    })
    @GetMapping
    public ResponseEntity<Page<QuizDto>> getQuizzes(
            @ParameterObject
            @PageableDefault(page = 0, size = 20)
            @SortDefault(sort = "createdAt", direction = Sort.Direction.DESC)
            Pageable pageable,

            @ParameterObject
            @ModelAttribute
            QuizSearchCriteria quizSearchCriteria,
            
            @Parameter(description = "Scope of quizzes to return: public (default), me (own quizzes), all (moderators only)")
            @RequestParam(defaultValue = "public") String scope,
            
            Authentication authentication,
            HttpServletRequest request
    ) {
        // Rate limit search endpoint: 120/min per IP
        String clientIp = trustedProxyUtil.getClientIp(request);
        rateLimitService.checkRateLimit("search-quizzes", clientIp, 120);

        Page<QuizDto> quizPage = quizService.getQuizzes(pageable, quizSearchCriteria, scope, authentication);

        // Simple weak ETag based on result set metadata
        String eTag = ("W/\"" + quizPage.getTotalElements() + ":" + quizPage.getNumber() + ":" + quizPage.getSize() + ":" + quizPage.getSort() + "\"");
        HttpHeaders cacheHeaders = new HttpHeaders();
        if ("me".equalsIgnoreCase(scope)) {
            eTag = ownerListEtag(eTag, quizPage, authentication);
            cacheHeaders.setCacheControl("private, no-cache");
        }

        String ifNoneMatch = request.getHeader("If-None-Match");
        if (ifNoneMatch != null && ifNoneMatch.equals(eTag)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).headers(cacheHeaders).eTag(eTag).build();
        }
        return ResponseEntity.ok().headers(cacheHeaders).eTag(eTag).body(quizPage);
    }

    private String ownerListEtag(String pageMetadata, Page<QuizDto> page, Authentication authentication) {
        try {
            // Include every returned DTO field: association changes need not update the quiz timestamp.
            // This is bounded list metadata, never document/source content or question bodies.
            byte[] metadata = objectMapper.writeValueAsBytes(
                    List.of(pageMetadata, authentication.getName(), page.getContent()));
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(metadata);
            return "W/\"" + HexFormat.of().formatHex(digest) + "\"";
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to serialize quiz page validator", exception);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Required SHA-256 digest unavailable", exception);
        }
    }

    @Operation(
            summary = "Get a quiz by its ID",
            description = "Returns full QuizDto; 404 if not found."
    )
    @GetMapping("/{quizId}")
    public ResponseEntity<QuizDto> getQuiz(
            @Parameter(description = "UUID of the quiz to retrieve", required = true)
            @PathVariable UUID quizId,
            Authentication authentication) {
        return ResponseEntity.ok(quizService.getQuizById(quizId, authentication));
    }

    @Operation(
            summary = "Update an existing quiz",
            description = "Update quiz details. Requires QUIZ_UPDATE permission and ownership or moderation permissions. Only provided fields will be updated."
    )
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            description = "Fields to update in the quiz",
            required = true,
            content = @Content(
                    schema = @Schema(implementation = UpdateQuizRequest.class)
            )
    )
    @PatchMapping("/{quizId}")
    @RequirePermission(PermissionName.QUIZ_UPDATE)
    public ResponseEntity<QuizDto> updateQuiz(
            @Parameter(description = "UUID of the quiz to update", required = true)
            @PathVariable UUID quizId,
            @RequestBody @Valid UpdateQuizRequest request,
            Authentication authentication
    ) {
        return ResponseEntity.ok(
                quizService.updateQuiz(authentication.getName(), quizId, request)
        );
    }

    @Operation(
            summary = "Bulk update quizzes",
            description = """
                    Update multiple quizzes in one request. Requires QUIZ_UPDATE permission and ownership or moderation permissions for each quiz.

                    Each quiz ID is processed independently. A valid request returns 200 even when one or more quiz IDs cannot be updated: `successfulIds` contains the IDs that changed and `failures` maps each unsuccessful quiz UUID to its reason. Successful updates are not rolled back because another ID failed. Retry only the returned failures after correcting their cause; this operation has no idempotency key.
                    """,
            security = @SecurityRequirement(name = "bearerAuth")
    )
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            description = "Bulk update payload",
            required = true,
            content = @Content(
                    schema = @Schema(implementation = BulkQuizUpdateRequest.class),
                    examples = @ExampleObject(name = "Update quiz visibility and timer", value = BULK_QUIZ_UPDATE_REQUEST_EXAMPLE)
            )
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Every requested quiz was updated or its individual result is listed in failures",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = BulkQuizUpdateOperationResultDto.class),
                            examples = @ExampleObject(name = "Partial success", value = BULK_QUIZ_UPDATE_RESULT_EXAMPLE)
                    )
            ),
            @ApiResponse(responseCode = "400", description = "Invalid bulk request or update fields",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "401", description = "Authentication required",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "403", description = "QUIZ_UPDATE permission is required",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    })
    @PatchMapping("/bulk-update")
    @RequirePermission(PermissionName.QUIZ_UPDATE)
    public ResponseEntity<BulkQuizUpdateOperationResultDto> bulkUpdateQuizzes(
            @RequestBody @Valid BulkQuizUpdateRequest request,
            Authentication authentication
    ) {
        BulkQuizUpdateOperationResultDto resultDto = quizService.bulkUpdateQuiz(authentication.getName(), request);
        return ResponseEntity.ok(resultDto);
    }

    @Operation(
            summary = "Delete a quiz",
            description = "Permanently delete a quiz. Requires QUIZ_DELETE permission and ownership or admin permissions."
    )
    @DeleteMapping("/{quizId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequirePermission(PermissionName.QUIZ_DELETE)
    public void deleteQuiz(
            @Parameter(description = "UUID of the quiz to delete", required = true)
            @PathVariable UUID quizId,
            Authentication authentication) {
        quizService.deleteQuizById(authentication.getName(), quizId);
    }

    @Operation(
            summary = "Bulk delete quizzes",
            description = "Delete multiple quizzes by comma-separated IDs. Requires QUIZ_DELETE permission and ownership or admin permissions for each quiz."
    )
    @DeleteMapping(params = "ids")
    @RequirePermission(PermissionName.QUIZ_DELETE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteQuizzes(
            @Parameter(description = "Comma-separated quiz IDs", required = true)
            @RequestParam("ids") List<UUID> quizIds,
            Authentication authentication
    ) {
        quizService.deleteQuizzesByIds(authentication.getName(), quizIds);
    }

    @Operation(
            summary = "Associate a question with a quiz",
            description = "Adds an existing question to the quiz. Requires QUIZ_UPDATE and destination ownership or QUIZ_MODERATE/QUIZ_ADMIN. Reuse requires recorded source ownership or QUIZ_MODERATE/QUIZ_ADMIN/QUESTION_ADMIN; QUESTION_ADMIN alone does not grant destination access. Legacy questions without recorded source ownership require explicit moderation confirmation first. Public visibility alone does not grant reuse; unavailable source authority returns 403 without adding a link."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Question associated with the quiz", content = @Content),
            @ApiResponse(responseCode = "403", description = "Missing permission or destination/source ownership",
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemDetail.class),
                            examples = @ExampleObject(name = "Source unavailable", value = """
                                    {"type":"https://quizzence.com/docs/errors/access-denied","title":"Access Denied","status":403,
                                     "detail":"Question is unavailable for reuse"}
                                    """)))
    })
    @PostMapping("/{quizId}/questions/{questionId}")
    @RequirePermission(PermissionName.QUIZ_UPDATE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void addQuestion(
            @Parameter(description = "UUID of the quiz", required = true)
            @PathVariable UUID quizId,
            @Parameter(description = "UUID of the question", required = true)
            @PathVariable UUID questionId,
            Authentication authentication
    ) {
        quizService.addQuestionToQuiz(authentication.getName(), quizId, questionId);
    }

    @Operation(
            summary = "Remove a question from a quiz",
            description = "Remove a question from a quiz. Requires QUIZ_UPDATE permission and ownership or moderation permissions."
    )
    @DeleteMapping("/{quizId}/questions/{questionId}")
    @RequirePermission(PermissionName.QUIZ_UPDATE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeQuestion(
            @Parameter(description = "UUID of the quiz", required = true)
            @PathVariable UUID quizId,
            @Parameter(description = "UUID of the question", required = true)
            @PathVariable UUID questionId,
            Authentication authentication
    ) {
        quizService.removeQuestionFromQuiz(authentication.getName(), quizId, questionId);
    }

    @Operation(
            summary = "Add a tag to a quiz",
            description = "Add a tag to a quiz. Requires QUIZ_UPDATE permission and ownership or moderation permissions."
    )
    @PostMapping("/{quizId}/tags/{tagId}")
    @RequirePermission(PermissionName.QUIZ_UPDATE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void addTag(
            @Parameter(description = "UUID of the quiz", required = true)
            @PathVariable UUID quizId,
            @Parameter(description = "UUID of the tag", required = true)
            @PathVariable UUID tagId,
            Authentication authentication
    ) {
        quizService.addTagToQuiz(authentication.getName(), quizId, tagId);
    }

    @Operation(
            summary = "Remove a tag from a quiz",
            description = "Remove a tag from a quiz. Requires QUIZ_UPDATE permission and ownership or moderation permissions."
    )
    @DeleteMapping("/{quizId}/tags/{tagId}")
    @RequirePermission(PermissionName.QUIZ_UPDATE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeTag(
            @Parameter(description = "UUID of the quiz", required = true)
            @PathVariable UUID quizId,
            @Parameter(description = "UUID of the tag", required = true)
            @PathVariable UUID tagId,
            Authentication authentication
    ) {
        quizService.removeTagFromQuiz(authentication.getName(), quizId, tagId);
    }

    @Operation(
            summary = "Change a quiz's category",
            description = "Change a quiz's category. Requires QUIZ_UPDATE permission and ownership or moderation permissions."
    )
    @PatchMapping("/{quizId}/category/{categoryId}")
    @RequirePermission(PermissionName.QUIZ_UPDATE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changeCategory(
            @Parameter(description = "UUID of the quiz", required = true)
            @PathVariable UUID quizId,
            @Parameter(description = "UUID of the new category", required = true)
            @PathVariable UUID categoryId,
            Authentication authentication
    ) {
        quizService.changeCategory(authentication.getName(), quizId, categoryId);
    }

    @Operation(
            summary = "Get aggregated quiz results summary",
            description = """
                    Returns aggregate statistics for all completed attempts of a quiz.
                    
                    **Score Values**: `averageScore`, `bestScore`, and `worstScore` are **raw point values** (not percentages).
                    Each correct answer = 1 point, so maximum possible score equals the number of questions in the quiz.
                    
                    **Pass Rate**: The `passRate` field IS a percentage (0-100) representing the ratio of attempts 
                    with ≥50% correct answers.
                    
                    **Note**: If scores appear abnormally high (e.g., 546 points for a 41-question quiz), this indicates 
                    the quiz was modified after attempts were completed, or there's data inconsistency.
                    """
    )
    @GetMapping("/{quizId}/results")
    public ResponseEntity<QuizResultSummaryDto> getQuizResults(
            @Parameter(description = "UUID of the quiz to summarize", required = true)
            @PathVariable UUID quizId,
            Authentication authentication
    ) {
        return ResponseEntity.ok(attemptService.getQuizResultSummary(quizId, authentication));
    }

    @Operation(
            summary = "Get quiz leaderboard",
            description = """
                    Retrieve top participants for a quiz ranked by their best score.
                    
                    **Score Values**: Scores are **raw point values** (not percentages), where 1 point = 1 correct answer.
                    """
    )
    @GetMapping("/{quizId}/leaderboard")
    public ResponseEntity<List<LeaderboardEntryDto>> getQuizLeaderboard(
            @Parameter(description = "UUID of the quiz", required = true)
            @PathVariable UUID quizId,
            @Parameter(description = "Maximum number of entries to return", example = "10")
            @RequestParam(name = "top", defaultValue = "10") int top,
            Authentication authentication
    ) {
        List<LeaderboardEntryDto> leaderBoardEntryDtos = attemptService.getQuizLeaderboard(quizId, top, authentication);
        return ResponseEntity.ok(leaderBoardEntryDtos);
    }

    @Operation(
            summary = "Owner-only: List attempts for a quiz",
            description = "Returns all attempts for the specified quiz. Only the quiz owner can access this endpoint.")
    @GetMapping("/{quizId}/attempts")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<List<AttemptDto>> listAttemptsForQuizOwner(
            @Parameter(description = "UUID of the quiz", required = true)
            @PathVariable UUID quizId,
            Authentication authentication
    ) {
        List<AttemptDto> attempts = attemptService.getAttemptsForQuizOwner(authentication.getName(), quizId);
        return ResponseEntity.ok(attempts);
    }

    @Operation(
            summary = "Owner-only: Attempt stats for a quiz",
            description = "Returns attempt statistics for a specific attempt belonging to the quiz. Only the quiz owner can access this endpoint.")
    @GetMapping("/{quizId}/attempts/{attemptId}/stats")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<AttemptStatsDto> getAttemptStatsForQuizOwner(
            @Parameter(description = "UUID of the quiz", required = true) @PathVariable UUID quizId,
            @Parameter(description = "UUID of the attempt", required = true) @PathVariable UUID attemptId,
            Authentication authentication
    ) {
        AttemptStatsDto stats = attemptService.getAttemptStatsForQuizOwner(authentication.getName(), quizId, attemptId);
        return ResponseEntity.ok(stats);
    }

    @Operation(
            summary = "Toggle quiz visibility",
            description = "Switch a quiz between PUBLIC and PRIVATE. Owners can set PRIVATE; PUBLIC requires QUIZ_MODERATE or QUIZ_ADMIN permissions.",
            security = @SecurityRequirement(name = "bearerAuth"),
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    required = true,
                    content = @Content(schema = @Schema(implementation = VisibilityUpdateRequest.class))
            ),
            responses = {
                    @ApiResponse(
                            responseCode = "200",
                            description = "Quiz successfully updated",
                            content = @Content(
                                    mediaType = "application/json",
                                    schema = @Schema(implementation = QuizDto.class)
                            )
                    ),
                    @ApiResponse(
                            responseCode = "400",
                            description = "Validation failure or malformed JSON",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "401",
                            description = "Unauthenticated – JWT missing/expired",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "403",
                            description = "Forbidden – owner trying to set PUBLIC or non-owner/non-moderator trying to change visibility",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "404",
                            description = "Quiz not found",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    )
            }
    )
    @PatchMapping("/{quizId}/visibility")
    @RequirePermission(value = {PermissionName.QUIZ_UPDATE, PermissionName.QUIZ_MODERATE, PermissionName.QUIZ_ADMIN}, operator = RequirePermission.LogicalOperator.OR)
    public ResponseEntity<QuizDto> updateQuizVisibility(
            @Parameter(description = "UUID of the quiz to update", required = true)
            @PathVariable UUID quizId,
            @RequestBody @Valid VisibilityUpdateRequest request,
            Authentication authentication
    ) {
        QuizDto quizDto = quizService.setVisibility(
                authentication.getName(),
                quizId,
                request.isPublic() ? Visibility.PUBLIC : Visibility.PRIVATE
        );
        return ResponseEntity.ok(quizDto);
    }

    @Operation(
            summary = "Change quiz status",
            description = "Switch a quiz status. Owners can publish privately (PRIVATE visibility) and unpublish to DRAFT. Publishing a PUBLIC quiz requires QUIZ_MODERATE or QUIZ_ADMIN permissions.",
            security = @SecurityRequirement(name = "bearerAuth"),
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    required = true,
                    content = @Content(schema = @Schema(implementation = QuizStatusUpdateRequest.class))
            ),
            responses = {
                    @ApiResponse(responseCode = "200", description = "Quiz successfully updated",
                            content = @Content(mediaType = "application/json", schema = @Schema(implementation = QuizDto.class))),
                    @ApiResponse(responseCode = "400", description = "Validation failure or illegal status transition",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
                    @ApiResponse(responseCode = "401", description = "Unauthenticated",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
                    @ApiResponse(responseCode = "403", description = "Forbidden – owner trying to publish PUBLIC quiz or non-owner/non-moderator trying to change status",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
                    @ApiResponse(responseCode = "404", description = "Quiz not found",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
            }
    )
    @PatchMapping("/{quizId}/status")
    @RequirePermission(value = {PermissionName.QUIZ_UPDATE, PermissionName.QUIZ_MODERATE, PermissionName.QUIZ_ADMIN}, operator = RequirePermission.LogicalOperator.OR)
    public ResponseEntity<QuizDto> updateQuizStatus(
            @Parameter(description = "UUID of the quiz to update", required = true)
            @PathVariable UUID quizId,
            @RequestBody @Valid QuizStatusUpdateRequest request,
            Authentication authentication
    ) {
        QuizDto quizDto = quizService.setStatus(
                authentication.getName(),
                quizId,
                request.status()
        );
        return ResponseEntity.ok(quizDto);
    }

    @Operation(
            summary = "List public quizzes",
            description = "Returns a paginated list of quizzes with PUBLIC visibility"
    )
    @GetMapping("/public")
    public ResponseEntity<Page<QuizDto>> getPublicQuizzes(
            @ParameterObject
            @PageableDefault(page = 0, size = 20)
            @SortDefault(sort = "createdAt", direction = Sort.Direction.DESC)
            Pageable pageable,
            HttpServletRequest request
    ) {
        // Rate limit public search endpoint: 120/min per IP
        String clientIp = trustedProxyUtil.getClientIp(request);
        rateLimitService.checkRateLimit("search-quizzes-public", clientIp, 120);

        Page<QuizDto> page = quizService.getPublicQuizzes(pageable);
        String eTag = ("W/\"" + page.getTotalElements() + ":" + page.getNumber() + ":" + page.getSize() + ":" + page.getSort() + "\"");
        String ifNoneMatch = request.getHeader("If-None-Match");
        if (ifNoneMatch != null && ifNoneMatch.equals(eTag)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(eTag).build();
        }
        return ResponseEntity.ok().eTag(eTag).body(page);
    }

    @Operation(
            summary = "Submit quiz for moderation review",
            description = "Creator submits the quiz for review. Transitions to PENDING_REVIEW.")
    @PostMapping("/{quizId}/submit-for-review")
    @RequirePermission(PermissionName.QUIZ_UPDATE)
    public ResponseEntity<Void> submitForReview(@PathVariable UUID quizId, Authentication authentication) {
        UUID userId = resolveAuthenticatedUserId(authentication);
        moderationService.submitForReview(quizId, userId);
        return ResponseEntity.noContent().build();
    }


    @Operation(
            summary = "Generate quiz from document using AI (Async)",
            description = "Start an asynchronous quiz generation job from uploaded document chunks using AI. The document must be owned by the authenticated user and have chunks available. Reuse the same Idempotency-Key for a retry of the same command; reusing it with material changes returns 409. Clients not yet sending the optional header remain supported, but do not receive replay guarantees. Requires QUIZ_CREATE permission." + GENERATION_EXECUTION_DESCRIPTION,
            security = @SecurityRequirement(name = "bearerAuth"),
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    required = true,
                    content = @Content(schema = @Schema(implementation = GenerateQuizFromDocumentRequest.class))
            ),
            responses = {
                    @ApiResponse(
                            responseCode = "202",
                            description = "Quiz generation job started successfully",
                            content = @Content(
                                    mediaType = "application/json",
                                    schema = @Schema(implementation = QuizGenerationResponse.class)
                            )
                    ),
                    @ApiResponse(
                            responseCode = "400",
                            description = "Validation failure or invalid request",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "401",
                            description = "Unauthenticated – JWT missing/expired",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "403",
                            description = "Authenticated user lacks QUIZ_CREATE permission",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "404",
                            description = "Document not found or not processed",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "409",
                            description = "Idempotency-Key was reused for a different command, or the user already has an active generation job",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "429",
                            description = "Shared quiz-generation start allowance exhausted",
                            headers = @Header(name = "Retry-After", description = "Whole seconds until the allowance resets",
                                    schema = @Schema(type = "integer", minimum = "1", maximum = "60", example = "15")),
                            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                                    schema = @Schema(implementation = QuizGenerationRateLimitProblem.class),
                                    examples = @ExampleObject(value = GENERATION_START_LIMIT_EXAMPLE))
                    ),
                    @ApiResponse(
                            responseCode = "503",
                            description = "The matching request is pending or cannot be resumed safely, or the start allowance is unavailable",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    )
            }
    )
    @RedactRequestValues
    @PostMapping("/generate-from-document")
    @RequirePermission(PermissionName.QUIZ_CREATE)
    public ResponseEntity<QuizGenerationResponse> generateQuizFromDocument(
            @RequestBody @Valid GenerateQuizFromDocumentRequest request,
            @Parameter(
                    description = "Optional opaque retry key, 1-128 characters. Reuse only for the same source and generation settings; retain it across reconnects and app restarts.",
                    schema = @Schema(minLength = 1, maxLength = 128),
                    example = "ios-quiz-generation-7d9bf2f0-4e62-4d90-b3e2-2b33a4d3cd21"
            )
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication authentication
    ) {
        GenerationLanguagePolicy.requireSupportedOrDefault(request.language());

        QuizGenerationResponse response = quizService.startQuizGeneration(authentication.getName(), request, idempotencyKey);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
    }

    @Operation(
            summary = "Upload document and generate quiz in one operation (Async)",
            description = "Upload a PDF, EPUB, or UTF-8 text document, process it, and start quiz generation in one operation. "
                    + "Send file, difficulty and questionsPerType as multipart fields. Use a JSON object for questionsPerType. "
                    + "Send each setting once. Existing query parameters for settings remain supported. "
                    + "The server streams the upload into bounded staging and verifies the staged content bytes; a filename and multipart content type alone never determine the accepted type. "
                    + "Client-extracted selected text is supported when sent as UTF-8 text with a .txt or .text filename. "
                    + "Reuse the same Idempotency-Key only for a retry of the same upload command; the actual file bytes and material settings are bound to the key, so a different same-size file returns 409. "
                    + "The raw upload is never stored in idempotency metadata; only a one-way source digest contributes to the command fingerprint. Requires QUIZ_CREATE permission." + GENERATION_EXECUTION_DESCRIPTION,
            security = @SecurityRequirement(name = "bearerAuth"),
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    required = true,
                    content = @Content(
                            mediaType = "multipart/form-data",
                            schema = @Schema(implementation = GenerateQuizFromUploadRequest.class)
                    )
            ),
            responses = {
                    @ApiResponse(
                            responseCode = "202",
                            description = "Document uploaded, processed, and quiz generation started",
                            content = @Content(
                                    mediaType = "application/json",
                                    schema = @Schema(implementation = QuizGenerationResponse.class)
                            )
                    ),
                    @ApiResponse(
                            responseCode = "400",
                            description = "Validation failure or invalid request",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "401",
                            description = "Unauthenticated – JWT missing/expired",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "403",
                            description = "Authenticated user lacks QUIZ_CREATE permission",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "413",
                            description = "Document exceeds the configured upload size limit",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "415",
                            description = "Detected document type is unsupported or conflicts with filename or declared content type",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "422",
                            description = "Document exceeds a server-owned extraction, page, archive, or processing-time limit",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "409",
                            description = "Idempotency-Key was reused for a different command, or the user already has an active generation job",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "429",
                            description = "Shared quiz-generation start allowance exhausted",
                            headers = @Header(name = "Retry-After", description = "Whole seconds until the allowance resets",
                                    schema = @Schema(type = "integer", minimum = "1", maximum = "60", example = "15")),
                            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                                    schema = @Schema(implementation = QuizGenerationRateLimitProblem.class),
                                    examples = @ExampleObject(value = GENERATION_START_LIMIT_EXAMPLE))
                    ),
                    @ApiResponse(
                            responseCode = "503",
                            description = "The matching request is pending, or document processing capacity or the start allowance is unavailable",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    )
            }
    )
    @RedactRequestValues
    @PostMapping(value = "/generate-from-upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequirePermission(PermissionName.QUIZ_CREATE)
    public ResponseEntity<QuizGenerationResponse> generateQuizFromUpload(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "chunkingStrategy", required = false) String chunkingStrategy,
            @Parameter(
                    description = "Maximum characters per chunk. Omit to use the 100000-character default.",
                    schema = @Schema(
                            type = "integer",
                            format = "int32",
                            minimum = "1000",
                            maximum = "100000",
                            defaultValue = "100000"
                    )
            )
            @Min(value = 1000, message = "Max chunk size must be at least 1000 characters")
            @Max(value = 100000, message = "Max chunk size must not exceed 100000 characters")
            @RequestParam(value = "maxChunkSize", required = false)
            Integer maxChunkSize,
            @RequestParam(value = "quizScope", required = false) String quizScope,
            @RequestParam(value = "chunkIndices", required = false) List<Integer> chunkIndices,
            @RequestParam(value = "chapterTitle", required = false) String chapterTitle,
            @RequestParam(value = "chapterNumber", required = false) Integer chapterNumber,
            @RequestParam(value = "quizTitle", required = false) String quizTitle,
            @RequestParam(value = "quizDescription", required = false) String quizDescription,
            @RequestParam(value = "questionsPerType", required = true) String questionsPerTypeJson,
            @RequestParam(value = "difficulty", required = true) String difficulty,
            @RequestParam(value = "estimatedTimePerQuestion", required = false) Integer estimatedTimePerQuestion,
            @RequestParam(value = "categoryId", required = false) UUID categoryId,
            @RequestParam(value = "tagIds", required = false) List<UUID> tagIds,
            @Parameter(
                    description = "Exact supported lowercase ISO 639-1 code; omit to default to en",
                    schema = @Schema(pattern = "^[a-z]{2}$", defaultValue = "en"),
                    example = "en"
            )
            @RequestParam(value = "language", required = false) String language,
            @Parameter(
                    description = "Optional opaque retry key, 1-128 characters. Reuse only for byte-identical upload content and the same generation settings.",
                    schema = @Schema(minLength = 1, maxLength = 128),
                    example = "ios-quiz-upload-7d9bf2f0-4e62-4d90-b3e2-2b33a4d3cd21"
            )
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication authentication
    ) {
        String acceptedLanguage = GenerationLanguagePolicy.requireSupportedOrDefault(language);

        var strategy = uploadOption(ProcessDocumentRequest.ChunkingStrategy.class, chunkingStrategy, "chunkingStrategy");
        // Parse questions per type from JSON string
        Map<QuestionType, Integer> questionsPerType = parseQuestionsPerType(questionsPerTypeJson);

        // Create the combined request DTO
        GenerateQuizFromUploadRequest request = new GenerateQuizFromUploadRequest(
                strategy,
                maxChunkSize,
                uploadOption(QuizScope.class, quizScope, "quizScope"),
                chunkIndices,
                chapterTitle,
                chapterNumber,
                quizTitle,
                quizDescription,
                questionsPerType,
                uploadOption(Difficulty.class, difficulty, "difficulty"),
                estimatedTimePerQuestion,
                categoryId,
                tagIds,
                acceptedLanguage
        );

        // MVC does not apply @Valid to a record assembled from individual multipart parameters.
        var violations = validator.validate(request);
        if (!violations.isEmpty()) {
            throw new ConstraintViolationException(violations);
        }
        documentValidationService.validateFileUpload(file, chunkingStrategy, maxChunkSize);

        QuizGenerationResponse response = quizService.generateQuizFromUpload(authentication.getName(), file, request, idempotencyKey);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
    }

    @Operation(
            summary = "Generate quiz from plain text (Async)",
            description = "Generate a quiz from plain text in one operation. Reuse the same Idempotency-Key only for a retry with identical text and generation settings; different same-length text returns 409. Raw text is never stored in idempotency metadata; only a one-way source digest contributes to the command fingerprint. Requires QUIZ_CREATE permission." + GENERATION_EXECUTION_DESCRIPTION,
            security = @SecurityRequirement(name = "bearerAuth"),
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    required = true,
                    content = @Content(schema = @Schema(implementation = GenerateQuizFromTextRequest.class))
            ),
            responses = {
                    @ApiResponse(
                            responseCode = "202",
                            description = "Text processed and quiz generation started",
                            content = @Content(
                                    mediaType = "application/json",
                                    schema = @Schema(implementation = QuizGenerationResponse.class)
                            )
                    ),
                    @ApiResponse(
                            responseCode = "400",
                            description = "Validation failure or invalid request",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "401",
                            description = "Unauthenticated – JWT missing/expired",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "403",
                            description = "Authenticated user lacks QUIZ_CREATE permission",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "409",
                            description = "Idempotency-Key was reused for a different command, or the user already has an active generation job",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "422",
                            description = "Text processing failed",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "429",
                            description = "Shared quiz-generation start allowance exhausted",
                            headers = @Header(name = "Retry-After", description = "Whole seconds until the allowance resets",
                                    schema = @Schema(type = "integer", minimum = "1", maximum = "60", example = "15")),
                            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                                    schema = @Schema(implementation = QuizGenerationRateLimitProblem.class),
                                    examples = @ExampleObject(value = GENERATION_START_LIMIT_EXAMPLE))
                    ),
                    @ApiResponse(
                            responseCode = "503",
                            description = "The matching request is pending or cannot be resumed safely, or the start allowance is unavailable",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    )
            }
    )
    @RedactRequestValues
    @PostMapping("/generate-from-text")
    @RequirePermission(PermissionName.QUIZ_CREATE)
    public ResponseEntity<QuizGenerationResponse> generateQuizFromText(
            @RequestBody @Valid GenerateQuizFromTextRequest request,
            @Parameter(
                    description = "Optional opaque retry key, 1-128 characters. Reuse only for identical text and the same generation settings.",
                    schema = @Schema(minLength = 1, maxLength = 128),
                    example = "ios-quiz-text-7d9bf2f0-4e62-4d90-b3e2-2b33a4d3cd21"
            )
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication authentication
    ) {
        GenerationLanguagePolicy.requireSupportedOrDefault(request.language());

        QuizGenerationResponse response = quizService.generateQuizFromText(authentication.getName(), request, idempotencyKey);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
    }

    @Operation(
            summary = "Get quiz generation job status",
            description = "Get the current status and progress of a quiz generation job. COMPLETED means the generated quiz and billing settlement were durably finalized; clients must not treat any earlier state or coverage outcome as entitled content. Coverage is optional and remains null for legacy jobs or jobs that have not reached reconciliation." + GENERATION_QUEUE_DESCRIPTION,
            security = @SecurityRequirement(name = "bearerAuth"),
            responses = {
                    @ApiResponse(
                            responseCode = "200",
                            description = "Job status retrieved successfully",
                            content = @Content(
                                    mediaType = "application/json",
                                    schema = @Schema(implementation = QuizGenerationStatus.class),
                                    examples = {
                                            @ExampleObject(name = "Waiting for admission", value = GENERATION_STATUS_QUEUED_EXAMPLE),
                                            @ExampleObject(name = "Processing at finalization", value = GENERATION_STATUS_PROCESSING_EXAMPLE),
                                            @ExampleObject(name = "Failed after work completed", value = GENERATION_STATUS_FAILED_EXAMPLE),
                                            @ExampleObject(name = "Cancelled with partial progress", value = GENERATION_STATUS_CANCELLED_EXAMPLE),
                                            @ExampleObject(name = "Durably completed", value = GENERATION_STATUS_COMPLETED_EXAMPLE),
                                            @ExampleObject(name = "Legacy job without coverage", value = GENERATION_STATUS_LEGACY_EXAMPLE)
                                    }
                            )
                    ),
                    @ApiResponse(
                            responseCode = "401",
                            description = "Unauthenticated – JWT missing/expired",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "403",
                            description = "Authenticated but not authorized to access this job",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "404",
                            description = "Generation job not found",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    )
            }
    )
    @GetMapping("/generation-status/{jobId}")
    public ResponseEntity<QuizGenerationStatus> getGenerationStatus(
            @Parameter(description = "UUID of the generation job", required = true)
            @PathVariable UUID jobId,
            Authentication authentication
    ) {
        QuizGenerationStatus status = quizService.getGenerationStatus(jobId, authentication.getName());
        return ResponseEntity.ok(status);
    }

    @Operation(
            summary = "Get generated quiz from completed job",
            description = "Retrieve the final generated quiz once the generation job is COMPLETED. COMPLETED is emitted only after the quiz and its billing settlement are durably finalized.",
            security = @SecurityRequirement(name = "bearerAuth"),
            responses = {
                    @ApiResponse(
                            responseCode = "200",
                            description = "Generated quiz retrieved successfully",
                            content = @Content(
                                    mediaType = "application/json",
                                    schema = @Schema(implementation = QuizDto.class)
                            )
                    ),
                    @ApiResponse(
                            responseCode = "401",
                            description = "Unauthenticated – JWT missing/expired",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "403",
                            description = "Authenticated but not authorized to access this quiz",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "404",
                            description = "Generation job or generated quiz not found",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "409",
                            description = "Generation job is not yet completed",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    )
            }
    )
    @GetMapping("/generated-quiz/{jobId}")
    public ResponseEntity<QuizDto> getGeneratedQuiz(
            @Parameter(description = "UUID of the generation job", required = true)
            @PathVariable UUID jobId,
            Authentication authentication
    ) {
        QuizDto quiz = quizService.getGeneratedQuiz(jobId, authentication.getName());
        return ResponseEntity.ok(quiz);
    }

    @Operation(
            summary = "Cancel quiz generation job",
            description = "Cancel an active quiz generation job. Only jobs that are in PENDING or PROCESSING status can be cancelled.",
            security = @SecurityRequirement(name = "bearerAuth"),
            responses = {
                    @ApiResponse(
                            responseCode = "200",
                            description = "Generation job cancelled successfully",
                            content = @Content(
                                    mediaType = "application/json",
                                    schema = @Schema(implementation = QuizGenerationStatus.class)
                            )
                    ),
                    @ApiResponse(
                            responseCode = "400",
                            description = "Job cannot be cancelled (already completed or failed)",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "401",
                            description = "Unauthenticated – JWT missing/expired",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "403",
                            description = "Authenticated but not authorized to cancel this job",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "404",
                            description = "Generation job not found",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    )
            }
    )
    @DeleteMapping("/generation-status/{jobId}")
    @RequirePermission(PermissionName.QUIZ_CREATE)
    public ResponseEntity<QuizGenerationStatus> cancelGenerationJob(
            @Parameter(description = "UUID of the generation job to cancel", required = true)
            @PathVariable UUID jobId,
            Authentication authentication
    ) {
        // Rate limit cancellations: 5 per minute per user to prevent abuse
        rateLimitService.checkRateLimit("quiz-generation-cancel", authentication.getName(), 5);
        
        QuizGenerationStatus status = quizService.cancelGenerationJob(jobId, authentication.getName());
        return ResponseEntity.ok(status);
    }

    @Operation(
            summary = "List user's quiz generation jobs",
            description = "Get a zero-based, paginated list of generation jobs owned by the authenticated user. Results default to 20 items ordered by startedAt descending. Each job status exposes its lifecycle state, including CANCELLED when cancellation succeeds, timing/progress information, and optional immutable coverage once reconciliation has completed. Legacy coverage remains null." + GENERATION_QUEUE_DESCRIPTION,
            security = @SecurityRequirement(name = "bearerAuth"),
            responses = {
                    @ApiResponse(
                            responseCode = "200",
                            description = "Generation jobs retrieved successfully",
                            content = @Content(
                                    mediaType = "application/json",
                                    schema = @Schema(implementation = QuizGenerationJobPageResponse.class),
                                    examples = @ExampleObject(name = "Processing generation job", value = GENERATION_JOBS_PAGE_EXAMPLE)
                            )
                    ),
                    @ApiResponse(
                            responseCode = "401",
                            description = "Unauthenticated – JWT missing/expired",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    )
            }
    )
    @GetMapping("/generation-jobs")
    public ResponseEntity<Page<QuizGenerationStatus>> getGenerationJobs(
            @ParameterObject
            @PageableDefault(page = 0, size = 20)
            @SortDefault(sort = "startedAt", direction = Sort.Direction.DESC)
            Pageable pageable,
            Authentication authentication
    ) {
        Page<QuizGenerationStatus> jobs = quizService.getGenerationJobs(authentication.getName(), pageable);
        return ResponseEntity.ok(jobs);
    }

    @Operation(
            summary = "Get generation job statistics",
            description = "Get statistics about the user's quiz generation jobs including success rates, average generation times, and job counts by status.",
            security = @SecurityRequirement(name = "bearerAuth"),
            responses = {
                    @ApiResponse(
                            responseCode = "200",
                            description = "Statistics retrieved successfully",
                            content = @Content(
                                    mediaType = "application/json",
                                    schema = @Schema(implementation = QuizGenerationJobService.JobStatistics.class)
                            )
                    ),
                    @ApiResponse(
                            responseCode = "401",
                            description = "Unauthenticated – JWT missing/expired",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    )
            }
    )
    @GetMapping("/generation-jobs/statistics")
    public ResponseEntity<QuizGenerationJobService.JobStatistics> getGenerationJobStatistics(
            Authentication authentication
    ) {
        QuizGenerationJobService.JobStatistics statistics = quizService.getGenerationJobStatistics(authentication.getName());
        return ResponseEntity.ok(statistics);
    }

    @Operation(
            summary = "Clean up stale pending jobs",
            description = "Clean up any pending jobs that have been pending for too long (10+ minutes). This is useful for clearing stuck jobs.",
            security = @SecurityRequirement(name = "bearerAuth"),
            responses = {
                    @ApiResponse(
                            responseCode = "200",
                            description = "Cleanup completed successfully",
                            content = @Content(
                                    mediaType = "application/json",
                                    schema = @Schema(implementation = String.class)
                            )
                    ),
                    @ApiResponse(
                            responseCode = "401",
                            description = "Unauthenticated – JWT missing/expired",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    )
            }
    )
    @PostMapping("/generation-jobs/cleanup-stale")
    @RequirePermission(PermissionName.QUIZ_ADMIN)
    public ResponseEntity<String> cleanupStaleJobs(Authentication authentication) {
        // Admin-only operation for cleaning up global state
        jobService.cleanupStalePendingJobs();
        return ResponseEntity.ok("Stale jobs cleaned up successfully");
    }

    @Operation(
            summary = "Force cancel a specific job",
            description = "Force cancel a specific generation job by ID. This is useful for clearing stuck jobs that can't be cancelled normally.",
            security = @SecurityRequirement(name = "bearerAuth"),
            responses = {
                    @ApiResponse(
                            responseCode = "200",
                            description = "Job cancelled successfully",
                            content = @Content(
                                    mediaType = "application/json",
                                    schema = @Schema(implementation = String.class)
                            )
                    ),
                    @ApiResponse(
                            responseCode = "401",
                            description = "Unauthenticated – JWT missing/expired",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    ),
                    @ApiResponse(
                            responseCode = "404",
                            description = "Job not found",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))
                    )
            }
    )
    @PostMapping("/generation-jobs/{jobId}/force-cancel")
    @RequirePermission(PermissionName.QUIZ_ADMIN)
    public ResponseEntity<String> forceCancelJob(
            @Parameter(description = "UUID of the job to force cancel", required = true)
            @PathVariable UUID jobId,
            Authentication authentication
    ) {
        try {
            QuizGenerationJob job = jobRepository.findById(jobId)
                    .orElseThrow(() -> new ResourceNotFoundException("Job not found: " + jobId));
            
            log.info("Force cancelling job: {} (current status: {})", jobId, job.getStatus());
            job.setStatus(GenerationStatus.CANCELLED);
            job.setErrorMessage("Force cancelled by user");
            job.setCompletedAt(LocalDateTime.now());
            jobRepository.save(job);
            
            return ResponseEntity.ok("Job " + jobId + " force cancelled successfully");
        } catch (Exception e) {
            log.error("Error force cancelling job: {}", jobId, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body("Error cancelling job: " + e.getMessage());
        }
    }

    private static <E extends Enum<E>> E uploadOption(Class<E> type, String value, String field) {
        if (value == null) return null;
        try {
            return Enum.valueOf(type, value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Choose a supported value for " + field + ".");
        }
    }

    private Map<QuestionType, Integer> parseQuestionsPerType(String questionsPerTypeJson) {
        try {
            Map<QuestionType, Integer> counts = objectMapper.readerFor(new TypeReference<Map<QuestionType, Integer>>() {})
                    .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readValue(questionsPerTypeJson);
            if (counts == null || counts.isEmpty()) {
                throw new IllegalArgumentException("Specify at least one question type in questionsPerType.");
            }
            return counts;
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("Provide questionsPerType as a JSON object with question types and counts from 1 to 10.");
        }
    }

    /**
     * Safely parses a UUID string, returning Optional.empty() if invalid.
     */
    private Optional<UUID> safeParseUuid(String uuidString) {
        if (uuidString == null || uuidString.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(uuidString));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * Resolves the authenticated user's ID from the authentication principal (username or email).
     */
    private UUID resolveAuthenticatedUserId(Authentication authentication) {
        String principal = authentication.getName();
        return safeParseUuid(principal)
                .orElseGet(() -> {
                    User user = userRepository.findByUsername(principal)
                            .or(() -> userRepository.findByEmail(principal))
                            .orElseThrow(() -> new UnauthorizedException("Unknown principal"));
                    return user.getId();
                });
    }

    @Operation(
            summary = "Archive a quiz",
            description = "Archive a quiz by setting its status to ARCHIVED. Requires QUIZ_UPDATE permission and ownership or moderation permissions."
    )
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            description = "Empty body (no request body needed)",
            required = false
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Quiz archived successfully",
                    content = @Content(schema = @Schema(implementation = QuizDto.class))),
            @ApiResponse(responseCode = "401", description = "Unauthorized",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "403", description = "Forbidden - insufficient permissions",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "404", description = "Quiz not found",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    })
    @PatchMapping("/{quizId}/archive")
    @RequirePermission(PermissionName.QUIZ_UPDATE)
    public ResponseEntity<QuizDto> archiveQuiz(
            @Parameter(description = "UUID of the quiz to archive", required = true)
            @PathVariable UUID quizId,
            Authentication authentication
    ) {
        QuizDto quiz = quizService.archiveQuiz(authentication.getName(), quizId);
        return ResponseEntity.ok(quiz);
    }

    @Operation(
            summary = "Unarchive a quiz",
            description = "Unarchive a quiz by setting its status to DRAFT. Requires QUIZ_UPDATE permission and ownership or moderation permissions."
    )
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            description = "Empty body (no request body needed)",
            required = false
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Quiz unarchived successfully",
                    content = @Content(schema = @Schema(implementation = QuizDto.class))),
            @ApiResponse(responseCode = "401", description = "Unauthorized",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "403", description = "Forbidden - insufficient permissions",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
            @ApiResponse(responseCode = "404", description = "Quiz not found",
                    content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
    })
    @PatchMapping("/{quizId}/unarchive")
    @RequirePermission(PermissionName.QUIZ_UPDATE)
    public ResponseEntity<QuizDto> unarchiveQuiz(
            @Parameter(description = "UUID of the quiz to unarchive", required = true)
            @PathVariable UUID quizId,
            Authentication authentication
    ) {
        QuizDto quiz = quizService.unarchiveQuiz(authentication.getName(), quizId);
        return ResponseEntity.ok(quiz);
    }

    @Operation(
            summary = "Export quizzes",
            description = "Export quizzes in various formats. Public scope available anonymously; scope=me requires QUIZ_READ; scope=all requires QUIZ_MODERATE or QUIZ_ADMIN."
    )
    @GetMapping(value = "/export")
    public ResponseEntity<Resource> exportQuizzes(
            @ParameterObject @ModelAttribute @Valid QuizExportRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest
    ) {
        // Enforce scope=me ownership
        UUID authorId = request.authorId();
        if ("me".equalsIgnoreCase(request.scope())) {
            if (authentication == null || !authentication.isAuthenticated()) {
                throw new UnauthorizedException("Authentication required for scope=me");
            }
            UUID authenticatedUserId = resolveAuthenticatedUserId(authentication);
            
            // Security: Enforce that authorId matches authenticated user
            // to prevent users from fetching other users' private quizzes via scope=me
            if (authorId != null && !authorId.equals(authenticatedUserId)) {
                throw new ForbiddenException("Cannot request another user's quizzes with scope=me");
            }
            
            // Always use authenticated user's ID for scope=me
            authorId = authenticatedUserId;
        }
        
        QuizExportFilter filter = new QuizExportFilter(
                request.categoryIds(), 
                request.tags(), 
                authorId, 
                request.difficulty(), 
                request.scope(), 
                request.search(), 
                request.quizIds()
        );

        // Rate limit: 30 exports per minute per IP/user
        String key = authentication != null ? authentication.getName() : trustedProxyUtil.getClientIp(httpRequest);
        rateLimitService.checkRateLimit("quizzes-export", key, 30);

        ExportFile exportFile = quizExportService.export(filter, request.format(), request.toPrintOptions(), authentication);
        InputStreamResource resource = new InputStreamResource(exportFile.contentSupplier().get());

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(exportMediaTypeResolver.contentTypeFor(request.format())))
                .header("Content-Disposition", "attachment; filename=\"" + exportFile.filename() + "\"")
                .body(resource);
    }

    @Operation(
            summary = "Import quizzes",
            description = "Import quizzes from JSON_EDITABLE or XLSX_EDITABLE exports. Requires QUIZ_CREATE permission. "
                    + "An update by ID requires authoring scope for every reused question. A different legacy category "
                    + "cannot replace an exact grade of 1 or 5. An update by content hash retains a question with "
                    + "an exact grade only when its legacy content can be matched uniquely. "
                    + "Question content must match the editable author schema for its type. For example, OPEN "
                    + "content.answer is a string. The author contract also applies after storage normalization. "
                    + "Content errors report a field in the per-quiz summary. "
                    + "These checks apply both to dry runs and to writes. "
                    + "If a write loses a concurrent update, the affected quiz reports ImportConflict. "
                    + "Reload the quiz before retrying it. Technical failures use a safe per-quiz message. "
                    + "Imported attachment.assetId and nested media.assetId values are new selection requests: "
                    + "images must be ready, available in the library, and owned by the caller unless the caller has "
                    + "MEDIA_ADMIN, ARTICLE_ADMIN, or SYSTEM_ADMIN. These checks also apply to dry runs. "
                    + "Each quiz commits atomically; invalid image selections appear in the HTTP 200 summary errors "
                    + "without persisting that quiz or its questions. Other valid items may still succeed. "
                    + "Skipped duplicates do not select images or create bindings.",
            security = @SecurityRequirement(name = "bearerAuth"),
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    required = true,
                    content = @Content(
                            mediaType = "multipart/form-data",
                            schema = @Schema(implementation = QuizImportRequest.class)
                    )
            ),
            responses = {
                    @ApiResponse(responseCode = "200", description = "Import completed",
                            content = @Content(schema = @Schema(implementation = ImportSummaryDto.class))),
                    @ApiResponse(responseCode = "400", description = "Validation failure",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
                    @ApiResponse(responseCode = "401", description = "Unauthenticated",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
                    @ApiResponse(responseCode = "403", description = "Forbidden",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class))),
                    @ApiResponse(responseCode = "413", description = "Import file too large",
                            content = @Content(schema = @Schema(implementation = ProblemDetail.class)))
            }
    )
    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequirePermission(PermissionName.QUIZ_CREATE)
    public ResponseEntity<ImportSummaryDto> importQuizzes(
            @ModelAttribute @Valid QuizImportRequest request,
            Authentication authentication
    ) {
        if (request.file() == null || request.file().isEmpty()) {
            throw new ValidationException("Import file is required");
        }

        validateImportFormat(request.format());

        rateLimitService.checkRateLimit("quizzes-import", authentication.getName(),
                quizImportProperties.getRateLimitPerMinute());

        QuizImportOptions options = new QuizImportOptions(
                request.strategy(),
                request.dryRun(),
                request.autoCreateTags(),
                request.autoCreateCategory(),
                quizImportProperties.getMaxItems()
        );

        try (var input = request.file().getInputStream()) {
            ImportSummaryDto summary = quizImportService.importQuizzes(input, request.format(), options, authentication);
            return ResponseEntity.ok(summary);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to read import file", ex);
        }
    }

    private void validateImportFormat(ExportFormat format) {
        if (format == null) {
            throw new ValidationException("Import format is required");
        }
        if (format != ExportFormat.JSON_EDITABLE && format != ExportFormat.XLSX_EDITABLE) {
            throw new ValidationException("Import format must be JSON_EDITABLE or XLSX_EDITABLE");
        }
    }
}
