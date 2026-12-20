package uk.gegc.quizmaker.features.quiz.api;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.models.GroupedOpenApi;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.core.configuration.MultipleOpenApiSupportConfiguration;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.AntPathMatcher;

import uk.gegc.quizmaker.features.attempt.application.AttemptService;
import uk.gegc.quizmaker.features.attempt.api.AttemptController;
import uk.gegc.quizmaker.features.attempt.api.LegacyFeedbackExamples;
import uk.gegc.quizmaker.features.attempt.api.ParticipantAttemptViewOpenApiContractTest;
import uk.gegc.quizmaker.features.question.application.QuestionContracts;
import uk.gegc.quizmaker.features.document.application.DocumentProcessingService;
import uk.gegc.quizmaker.features.document.application.DocumentValidationService;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.api.dto.BulkQuizUpdateOperationResultDto;
import uk.gegc.quizmaker.features.quiz.api.dto.BulkQuizUpdateRequest;
import uk.gegc.quizmaker.features.quiz.api.dto.GenerationTypeCoverage;
import uk.gegc.quizmaker.features.quiz.api.dto.QuizDto;
import uk.gegc.quizmaker.features.quiz.api.dto.QuizGenerationJobPageResponse;
import uk.gegc.quizmaker.features.quiz.api.dto.QuizGenerationStatus;
import uk.gegc.quizmaker.features.quiz.api.dto.QuizSeenAcknowledgement;
import uk.gegc.quizmaker.features.quiz.api.dto.ShareLinkDto;
import uk.gegc.quizmaker.features.quiz.application.ModerationService;
import uk.gegc.quizmaker.features.quiz.application.QuizExportService;
import uk.gegc.quizmaker.features.quiz.application.QuizFreshnessService;
import uk.gegc.quizmaker.features.quiz.application.QuizGenerationJobService;
import uk.gegc.quizmaker.features.quiz.application.QuizRevisionPublicationService;
import uk.gegc.quizmaker.features.quiz.application.QuizService;
import uk.gegc.quizmaker.features.quiz.application.ShareLinkService;
import uk.gegc.quizmaker.features.quiz.application.imports.QuizImportService;
import uk.gegc.quizmaker.features.quiz.config.QuizImportProperties;
import uk.gegc.quizmaker.features.quiz.domain.model.QuizStatus;
import uk.gegc.quizmaker.features.quiz.domain.model.ShareLinkScope;
import uk.gegc.quizmaker.features.quiz.domain.model.Visibility;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizGenerationJobRepository;
import uk.gegc.quizmaker.features.quiz.infra.ExportMediaTypeResolver;
import uk.gegc.quizmaker.features.quiz.infra.web.ShareLinkCookieManager;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.shared.api.docs.ApiDiscoveryController;
import uk.gegc.quizmaker.shared.api.docs.ApiDocumentationService;
import uk.gegc.quizmaker.shared.config.OpenApiConfig;
import uk.gegc.quizmaker.shared.config.OpenApiGroupConfig;
import uk.gegc.quizmaker.shared.exception.RateLimitExceededException;
import uk.gegc.quizmaker.shared.rate_limit.RateLimitService;
import uk.gegc.quizmaker.shared.util.TrustedProxyUtil;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {QuizController.class, ShareLinkController.class, QuizFreshnessController.class,
        QuizRevisionPublicationController.class, AttemptController.class, ApiDiscoveryController.class})
@Import({
        ApiDocumentationService.class,
        OpenApiConfig.class,
        OpenApiGroupConfig.class,
        QuizRevisionPublicationJsonConfig.class,
        SpringDocConfiguration.class,
        SpringDocWebMvcConfiguration.class,
        MultipleOpenApiSupportConfiguration.class,
        QuizOpenApiContractTest.SpringDocTestConfig.class
})
@DisplayName("Quiz OpenAPI contract tests")
class QuizOpenApiContractTest {
    private static final String PUBLICATION_PATH = "/api/v1/quizzes/{quizId}/publications";
    private static final UUID PUBLICATION_QUIZ = UUID.fromString("33333333-3333-4333-8333-333333333333");

    @MockitoBean
    QuizRevisionPublicationService publications;

    @Test
    @WithMockUser
    void quizPublicationDocumentsTheTypedCommandAndAcknowledgementInOneGroup() throws Exception {
        var spec = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs/quizzes")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        var operation = spec.path("paths").path(PUBLICATION_PATH).path("post");
        assertThat(operation.path("operationId").asText()).isEqualTo("publishQuizRevision");
        assertThat(operation.at("/security/0").has("bearerAuth")).isTrue();
        var request = operation.at("/requestBody/content/application~1json");
        var response = operation.at("/responses/200/content/application~1json");
        assertThat(request.at("/schema/$ref").asText()).isEqualTo("#/components/schemas/PublishQuizRevisionRequest");
        assertThat(response.at("/schema/$ref").asText()).isEqualTo("#/components/schemas/QuizRevisionPublicationResponse");
        var schemas = spec.at("/components/schemas");
        var commandSchema = schemas.path("PublishQuizRevisionRequest");
        assertThat(commandSchema.at("/properties/expectedPublicationVersion/format").asText()).isEqualTo("int64");
        assertThat(commandSchema.at("/properties/expectedPublicationVersion/minimum").intValue()).isZero();
        assertThat(commandSchema.at("/properties/questionOrder/uniqueItems").asBoolean()).isTrue();
        assertThat(commandSchema.at("/properties/questionOrder/items/format").asText()).isEqualTo("uuid");
        var resultSchema = schemas.path("QuizRevisionPublicationResponse");
        assertThat(resultSchema.at("/properties/publicationVersion/format").asText()).isEqualTo("int64");
        assertThat(resultSchema.at("/properties/revisionSchemaVersion/format").asText()).isEqualTo("int32");
        assertThat(resultSchema.at("/properties/questionRevisionIds/items/format").asText()).isEqualTo("uuid");
        for (String code : List.of("400", "401", "404", "409", "415", "422", "500", "503")) {
            assertThat(operation.at("/responses/" + code + "/content/application~1problem+json/schema/$ref").asText())
                    .isEqualTo("#/components/schemas/ProblemDetail");
        }
        var matcher = new AntPathMatcher();
        var effectiveGroups = groups.stream().filter(group -> group.getPathsToMatch().stream()
                        .anyMatch(pattern -> matcher.match(pattern, PUBLICATION_PATH)))
                .map(GroupedOpenApi::getGroup).toList();
        assertThat(effectiveGroups).containsExactly("quizzes");
        var summary = objectMapper.readTree(mockMvc.perform(get("/api/v1/api-summary")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(summary.path("groups").findValuesAsText("specUrl")).contains("/v3/api-docs/quizzes");

        JsonNode command = request.at("/examples/Publish an unpublished draft/value");
        JsonNode acknowledgement = response.at("/examples/First publication/value");
        assertThat(commandSchema.path("required")).extracting(JsonNode::asText)
                .containsExactlyInAnyOrder("commandId", "expectedPublicationVersion", "questionOrder");
        assertThat(resultSchema.path("required")).extracting(JsonNode::asText)
                .containsExactlyInAnyOrder("quizId", "quizRevisionId", "revisionSchemaVersion", "publicationVersion", "questionRevisionIds");
        UUID revision = UUID.fromString(acknowledgement.path("quizRevisionId").asText());
        UUID actor = UUID.fromString("66666666-6666-4666-8666-666666666666");
        var accepted = new QuizPublication.Command(1, PUBLICATION_QUIZ, UUID.fromString(command.path("commandId").asText()),
                0, List.of(UUID.fromString(command.path("questionOrder").get(0).asText())));
        var saved = new QuizPublication.Revision(revision, PUBLICATION_QUIZ, actor, 1, "a".repeat(64), Instant.EPOCH);
        when(publications.publish(accepted)).thenReturn(new QuizPublication.Result(new QuizPublication.Current(1, saved),
                false, new QuizPublication.RevisionItems(1, List.of(UUID.fromString(
                acknowledgement.path("questionRevisionIds").get(0).asText())))));
        mockMvc.perform(post(PUBLICATION_PATH, PUBLICATION_QUIZ).with(csrf())
                        .contentType("application/json").content(command.toString()))
                .andExpect(status().isOk()).andExpect(content().json(acknowledgement.toString(), true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "-1", "1.2", "\"0\"", "9223372036854775808", "\"PRIVATE_VALIDATION_PAYLOAD\""})
    @WithMockUser
    void publicationRejectsInvalidVersionsWithoutEchoingInput(String version) throws Exception {
        var invalid = """
                {"commandId":"11111111-1111-4111-8111-111111111111","expectedPublicationVersion":%s,
                 "questionOrder":["22222222-2222-4222-8222-222222222222"]}
                """.formatted(version);
        mockMvc.perform(post(PUBLICATION_PATH, PUBLICATION_QUIZ).with(csrf())
                        .contentType("application/json").content(invalid))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.code").value("QUIZ_PUBLICATION_INVALID_INPUT"))
                .andExpect(jsonPath("$.parseError").doesNotExist())
                .andExpect(jsonPath("$.fieldErrors").doesNotExist())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("PRIVATE_VALIDATION_PAYLOAD"))));
        verifyNoInteractions(publications);
    }

    @Test @WithMockUser void authoringRoundTripsOptionalLearningShuffle() throws Exception {
        var quiz = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs/quizzes")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        for (String name : List.of("CreateQuizRequest","UpdateQuizRequest","QuizDto")) {
            assertThat(quiz.at("/components/schemas/"+name+"/properties/shuffleLearningQuestions/type").asText())
                    .isEqualTo("boolean");
        }
    }

    @Autowired
    private List<GroupedOpenApi> groups;

    @Test
    @WithMockUser(username = "author")
    void sourceReuseDenialHasAProblemContractAndOneDiscoverableGroup() throws Exception {
        UUID quiz = UUID.randomUUID(), question = UUID.randomUUID();
        org.mockito.Mockito.doThrow(new uk.gegc.quizmaker.shared.exception.ForbiddenException("Question is unavailable for reuse"))
                .when(quizService).addQuestionToQuiz("author", quiz, question);
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/v1/quizzes/{quizId}/questions/{questionId}", quiz, question)
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(status().isForbidden())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.detail").value("Question is unavailable for reuse"));
        String path = "/api/v1/quizzes/{quizId}/questions/{questionId}";
        for (String url : List.of("/v3/api-docs", "/v3/api-docs/quizzes")) {
            var spec = objectMapper.readTree(mockMvc.perform(get(url)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString());
            var operation = spec.path("paths").path(path).path("post");
            assertThat(operation.path("description").asText()).contains("recorded source ownership", "explicit moderation confirmation", "Public visibility alone");
            assertThat(operation.path("responses").has("204")).isTrue();
            assertThat(operation.at("/responses/403/content/application~1problem+json/schema/$ref").asText())
                    .isEqualTo("#/components/schemas/ProblemDetail");
            var example = operation.at("/responses/403/content/application~1problem+json/examples/Source unavailable/value");
            assertThat(objectMapper.treeToValue(example, org.springframework.http.ProblemDetail.class).getStatus()).isEqualTo(403);
            assertThat(example.path("type").asText()).isEqualTo("https://quizzence.com/docs/errors/access-denied");
        }
        var matcher = new AntPathMatcher();
        assertThat(groups.stream().filter(g -> g.getPathsToMatch().stream().anyMatch(p -> matcher.match(p, path)))
                .map(GroupedOpenApi::getGroup).toList()).containsExactly("quizzes");
        var summary = objectMapper.readTree(mockMvc.perform(get("/api/v1/api-summary")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(summary.path("groups").findValuesAsText("specUrl")).contains("/v3/api-docs/quizzes");
    }

    @ParameterizedTest
    @ValueSource(strings = {"400", "429"})
    @WithMockUser
    void sharedAnswerErrorsDescribeCookieAndRetryRequirements(String code) throws Exception {
        for (String url : List.of("/v3/api-docs/quizzes", "/v3/api-docs")) {
            var spec = specification(url);
            for (String suffix : List.of("/answers", "/answers/batch")) {
                var response = spec.path("paths").path("/api/v1/quizzes/shared/attempts/{attemptId}" + suffix)
                        .path("post").path("responses").path(code);
                assertThat(response.at("/content/application~1problem+json/schema/$ref").asText())
                        .as("%s %s %s", url, suffix, code).isEqualTo("#/components/schemas/ProblemDetail");
                if (code.equals("400")) {
                    assertThat(response.path("description").asText()).contains("missing", "share_token", "cookie", "contract version");
                } else {
                    var retry = response.at("/headers/Retry-After");
                    assertThat(retry.path("required").asBoolean()).isTrue();
                    assertThat(retry.path("description").asText()).contains("seconds");
                    assertThat(retry.at("/schema/type").asText()).isEqualTo("integer");
                    assertThat(retry.at("/schema/minimum").asInt()).isOne();
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @WithMockUser
    void sharedAnswerRateLimitReturnsDelayBeforeSubmitting(boolean batch) throws Exception {
        UUID attemptId = UUID.randomUUID();
        String token = "a".repeat(43);
        var link = new ShareLinkDto(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                ShareLinkScope.QUIZ_ATTEMPT_START, null, false, null, Instant.now());
        when(shareLinkCookieManager.getShareLinkToken(any())).thenReturn(Optional.of(token));
        when(shareLinkService.validateToken(token)).thenReturn(link);
        when(attemptService.getAttemptQuizId(attemptId)).thenReturn(link.quizId());
        when(attemptService.getAttemptShareLinkId(attemptId)).thenReturn(link.id());
        when(trustedProxyUtil.getClientIp(any())).thenReturn("192.0.2.1");
        when(shareLinkService.hashToken(token)).thenReturn("link-hash");
        doThrow(new RateLimitExceededException("Too many requests", 10))
                .when(rateLimitService).checkRateLimit("share-link-answer", "192.0.2.1|link-hash", 60);

        mockMvc.perform(post("/api/v1/quizzes/shared/attempts/{attemptId}/answers" + (batch ? "/batch" : ""), attemptId)
                        .with(csrf()).contentType("application/json")
                        .content(batch ? LegacyFeedbackExamples.MIXED_REQUEST : LegacyFeedbackExamples.COMPACT_REQUEST))
                .andExpect(status().isTooManyRequests())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(header().string("Retry-After", "10"))
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.retryAfterSeconds").value(10));
        verify(attemptService, never()).submitAnswer(any(), any(), any());
        verify(attemptService, never()).submitBatch(any(), any(), any());
    }

    @Test
    @WithMockUser
    void legacyFeedbackPreferencesAndExamplesMatchEachOwningGroupAndTheFullDocument() throws Exception {
        var full = specification("/v3/api-docs");
        for (String group : List.of("attempts", "quizzes")) {
            String prefix = group.equals("attempts") ? "/api/v1/attempts/" : "/api/v1/quizzes/shared/attempts/";
            var grouped = specification("/v3/api-docs/" + group);
            for (var spec : List.of(grouped, full)) {
                var request = spec.at("/components/schemas/AnswerSubmissionRequest");
                for (String preference : List.of("includeCorrectness", "includeCorrectAnswer", "includeExplanation")) {
                    var property = request.path("properties").path(preference);
                    assertThat(property.path("deprecated").booleanValue()).as(preference).isTrue();
                    assertThat(property.path("default")).isEqualTo(objectMapper.getNodeFactory().booleanNode(false));
                    assertThat(property.path("type")).extracting(JsonNode::asText).containsExactlyInAnyOrder("boolean", "null");
                }
                assertThat(request.path("required")).extracting(JsonNode::asText).containsExactlyInAnyOrder("questionId", "response");
                assertThat(spec.at("/components/schemas/AnswerSubmissionDto/required")).extracting(JsonNode::asText)
                        .containsExactlyInAnyOrder("answerId", "questionId", "answeredAt", "contractVersion", "correctAnswerAvailability");
                for (boolean batch : List.of(false, true)) {
                    String path = prefix + "{attemptId}/answers" + (batch ? "/batch" : "");
                    var op = spec.path("paths").path(path).path("post");
                    assertThat(groups.stream().filter(g -> g.getPathsToMatch().stream()
                            .anyMatch(pattern -> new AntPathMatcher().match(pattern, path)))
                            .map(GroupedOpenApi::getGroup).toList()).containsExactly(group);
                    for (String error : List.of("400", "404", "409", "422")) {
                        assertThat(op.at("/responses/" + error + "/content/application~1problem+json/schema/$ref").asText())
                                .as("%s %s", path, error).isEqualTo("#/components/schemas/ProblemDetail");
                    }
                    var input = op.at("/requestBody/content/application~1json");
                    var result = op.at("/responses/200/content/application~1json");
                    assertThat(input.at("/schema/$ref").asText()).endsWith(batch ? "/BatchAnswerSubmissionRequest" : "/AnswerSubmissionRequest");
                    assertThat(result.at(batch ? "/schema/items/$ref" : "/schema/$ref").asText()).endsWith("/AnswerSubmissionDto");
                    for (String example : batch ? List.of("mixed") : List.of("compact", "correctness", "full")) {
                        for (var media : List.of(input, result)) {
                            var value = media.path("examples").path(example).path("value");
                            assertThat(ParticipantAttemptViewOpenApiContractTest.matchesFormSchema(spec, media.path("schema"), value, 0))
                                    .as("%s %s", path, example).isTrue();
                        }
                        var payload = input.path("examples").path(example).path("value");
                        var value = result.path("examples").path(example).path("value");
                        if (batch) {
                            assertThat(payload.path("answers")).hasSize(2);
                            assertReceiptExample(payload.at("/answers/0"), value.get(0));
                            assertReceiptExample(payload.at("/answers/1"), value.get(1));
                            assertThat(value).hasSize(2);
                            assertThat(value.get(0).has("isCorrect")).isFalse();
                            assertThat(value.get(1).has("correctAnswer")).isTrue();
                        } else {
                            assertReceiptExample(payload, value);
                            assertThat(value.has("isCorrect")).isEqualTo(!example.equals("compact"));
                            assertThat(value.has("correctAnswer")).isEqualTo(example.equals("full"));
                            assertThat(value.has("explanation")).isEqualTo(example.equals("full"));
                        }
                    }
                }
            }
        }
    }

    private void assertReceiptExample(JsonNode request, JsonNode receipt) {
        QuestionContracts.validate(QuestionType.TRUE_FALSE, QuestionContracts.View.RESPONSE, request.path("response"));
        assertThat(receipt.path("questionId")).isEqualTo(request.path("questionId"));
        boolean correct = request.at("/response/answer").booleanValue();
        assertThat(receipt.path("score").asDouble(-1)).isEqualTo(correct ? 1.0 : 0.0);
        assertThat(receipt.has("isCorrect")).isEqualTo(request.path("includeCorrectness").asBoolean());
        if (receipt.has("isCorrect")) assertThat(receipt.path("isCorrect").booleanValue()).isEqualTo(correct);
        assertThat(receipt.has("explanation")).isEqualTo(request.path("includeExplanation").asBoolean());
        boolean solution = request.path("includeCorrectAnswer").asBoolean();
        assertThat(receipt.has("correctAnswer")).isEqualTo(solution);
        assertThat(receipt.path("correctAnswerAvailability").asText()).isEqualTo(solution ? "AVAILABLE" : "NOT_INCLUDED");
        if (solution) QuestionContracts.validate(QuestionType.TRUE_FALSE, QuestionContracts.View.CORRECT, receipt.path("correctAnswer"));
    }

    private JsonNode specification(String url) throws Exception {
        return objectMapper.readTree(mockMvc.perform(get(url)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    @Test
    @WithMockUser
    void legacyTimeoutResponsesHaveNamedContractsAndRemainDiscoverable() throws Exception {
        JsonNode full = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        var matcher = new AntPathMatcher();
        for (String groupName : List.of("attempts", "quizzes")) {
            JsonNode grouped = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs/" + groupName))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            String prefix = groupName.equals("attempts") ? "/api/v1/attempts/" : "/api/v1/quizzes/shared/attempts/";
            for (String command : List.of("answers", "complete")) {
                String path = prefix + "{attemptId}/" + command;
                JsonNode operation = grouped.path("paths").path(path).path("post");
                assertThat(operation.isMissingNode()).isFalse();
                assertThat(operation.at("/responses/422/content/application~1problem+json/schema/$ref").asText())
                        .isEqualTo("#/components/schemas/ProblemDetail");
                assertThat(operation.at("/responses/422/description").asText()).contains("timed out");
                JsonNode example = operation.at("/responses/422/content/application~1problem+json/examples/expired/value");
                assertThat(example.path("status").asInt()).isEqualTo(422);
                assertThat(example.path("detail").asText()).isEqualTo("Attempt has timed out");
                org.springframework.http.ProblemDetail problem = objectMapper.treeToValue(example, org.springframework.http.ProblemDetail.class);
                assertThat(problem.getType().toString()).isEqualTo("https://quizzence.com/docs/errors/illegal-state");
                assertThat(problem.getTitle()).isEqualTo("Illegal State");
                assertThat(operation.at("/responses/200").findValuesAsText("$ref"))
                        .contains("#/components/schemas/" + (command.equals("answers") ? "AnswerSubmissionDto" : "AttemptResultDto"));
                if (command.equals("answers")) {
                    assertThat(operation.path("requestBody").findValuesAsText("$ref"))
                            .contains("#/components/schemas/AnswerSubmissionRequest");
                }
                assertThat(full.path("paths").path(path).path("post").path("responses").has("422")).isTrue();
                assertThat(groups.stream().filter(group -> group.getPathsToMatch().stream()
                        .anyMatch(pattern -> matcher.match(pattern, prefix + "example/" + command)))
                        .map(GroupedOpenApi::getGroup).toList()).containsExactly(groupName);
            }
        }
        JsonNode summary = objectMapper.readTree(mockMvc.perform(get("/api/v1/api-summary"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(summary.path("groups").findValuesAsText("specUrl"))
                .contains("/v3/api-docs/attempts", "/v3/api-docs/quizzes");
    }

    @Test
    @WithMockUser
    void freshnessHasNamedSchemasExamplesErrorsAndOneDiscoverableGroup() throws Exception {
        JsonNode spec = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs/quizzes"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        String operationPath = "/api/v1/quizzes/{quizId}/seen";
        JsonNode operation = spec.path("paths").path(operationPath).path("post");
        assertThat(operation.isMissingNode()).isFalse();
        assertThat(operation.path("requestBody").isMissingNode()).isTrue();
        assertThat(operation.at("/responses/200/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/QuizSeenAcknowledgement");
        JsonNode schemas = spec.path("components").path("schemas");
        JsonNode marker = schemas.path("QuizDto").path("properties").path("isNew");
        assertThat(marker.path("type").asText()).isEqualTo("boolean");
        assertThat(schemas.path("QuizDto").path("required").toString()).doesNotContain("isNew");
        assertThat(marker.path("readOnly").asBoolean()).isTrue();
        assertThat(schemas.path("QuizSeenAcknowledgement").path("required").toString())
                .contains("quizId", "isNew");
        for (String status : List.of("400", "401", "403", "404", "500")) {
            assertThat(operation.path("responses").path(status).path("content")
                    .path("application/problem+json").path("schema").path("$ref").asText())
                    .isEqualTo("#/components/schemas/ProblemDetail");
        }
        JsonNode listing = spec.path("paths").path("/api/v1/quizzes").path("get");
        assertThat(listing.at("/responses/200/content/*~1*/schema/$ref").asText())
                .isEqualTo("#/components/schemas/PageQuizDto");
        assertThat(listing.path("responses").path("304").path("content").isEmpty()).isTrue();
        for (String status : List.of("400", "401", "403", "429", "500")) {
            assertThat(listing.path("responses").path(status).path("content")
                    .path("application/problem+json").path("schema").path("$ref").asText())
                    .isEqualTo("#/components/schemas/ProblemDetail");
        }
        var matcher = new AntPathMatcher();
        assertThat(groups.stream().filter(group -> group.getPathsToMatch().stream()
                .anyMatch(pattern -> matcher.match(pattern, "/api/v1/quizzes/example/seen")))
                .map(GroupedOpenApi::getGroup).toList()).containsExactly("quizzes");
        JsonNode summary = objectMapper.readTree(mockMvc.perform(get("/api/v1/api-summary"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(summary.path("groups").findValuesAsText("specUrl")).contains("/v3/api-docs/quizzes");
        JsonNode full = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(full.path("paths").has(operationPath)).isTrue();
        JsonNode examples = operation.at("/responses/200/content/application~1json/examples");
        assertThat(examples.isEmpty()).isFalse();
        var example = examples.elements().next().path("value");
        var acknowledgement = objectMapper.treeToValue(example,
                QuizSeenAcknowledgement.class);
        assertThat(acknowledgement.quizId()).isNotNull();
        assertThat(acknowledgement.isNew()).isFalse();
    }

    @Test
    @WithMockUser
    void failureReportingKeepsAllGenerationContractsInFullAndGroupedSpecs() throws Exception {
        for (String url : List.of("/v3/api-docs", "/v3/api-docs/quizzes")) {
            var document = specification(url);
            for (String source : List.of("text", "upload", "document")) {
                String operation = "/paths/~1api~1v1~1quizzes~1generate-from-" + source + "/post";
                var start = document.at(operation);
                assertThat(start.path("description").asText()).contains("without echoing supplied values");
                assertThat(start.path("security").toString()).contains("bearerAuth");
                assertThat(start.at("/responses/400/content").findValuesAsText("$ref"))
                        .contains("#/components/schemas/ProblemDetail");
                assertThat(start.at("/responses/202/content").findValuesAsText("$ref"))
                        .contains("#/components/schemas/QuizGenerationResponse");
                assertIdempotencyHeader(document, operation);
            }
            var upload = document.at("/paths/~1api~1v1~1quizzes~1generate-from-upload/post");
            assertThat(upload.at("/requestBody/content/multipart~1form-data/schema/$ref").asText())
                    .isEqualTo("#/components/schemas/GenerateQuizFromUploadRequest");
            var form = document.at("/components/schemas/GenerateQuizFromUploadRequest");
            assertThat(form.path("required")).extracting(JsonNode::asText)
                    .containsExactlyInAnyOrder("file", "questionsPerType", "difficulty");
            assertThat(form.at("/properties/file/type").asText()).isEqualTo("string");
            assertThat(form.at("/properties/file/format").asText()).isEqualTo("binary");
            for (var parameter : upload.path("parameters")) {
                if ("query".equals(parameter.path("in").asText())) {
                    assertThat(parameter.path("required").asBoolean()).isFalse();
                }
            }
            assertThat(document.at("/components/schemas/QuizGenerationStatus/properties/errorMessage/description")
                    .asText()).contains("Safe owner-facing explanation");
        }
    }

    @Test
    @WithMockUser
    void queueStatusIsDiscoverableInExactlyOneGroupAndTheFullSpecification() throws Exception {
        var full = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        var summary = objectMapper.readTree(mockMvc.perform(get("/api/v1/api-summary"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(summary.path("groups").findValuesAsText("specUrl")).contains("/v3/api-docs/quizzes");
        var matcher = new AntPathMatcher();
        for (String path : List.of("/api/v1/quizzes/generation-status/{jobId}", "/api/v1/quizzes/generation-jobs")) {
            assertThat(full.path("paths").has(path)).isTrue();
            assertThat(groups.stream().filter(group -> group.getPathsToMatch().stream()
                    .anyMatch(pattern -> matcher.match(pattern, path))).map(GroupedOpenApi::getGroup).toList())
                    .containsExactly("quizzes");
            assertThat(full.path("paths").path(path).path("get").path("security").toString()).contains("bearerAuth");
        }
        for (String field : List.of("queuePosition", "jobsAhead", "queuePositionAsOf")) {
            var property = full.at("/components/schemas/QuizGenerationStatus/properties/" + field);
            assertThat(property.isMissingNode()).isFalse();
            assertThat(property.path("nullable").asBoolean() || property.path("type").toString().contains("null")).isTrue();
        }
    }

    @Test
    @WithMockUser
    void ownerListRevalidationChangesAfterAcknowledgement() throws Exception {
        var id = UUID.randomUUID();
        var owner = UUID.randomUUID();
        var category = UUID.randomUUID();
        var now = Instant.parse("2026-10-19T12:00:00Z");
        var fresh = new QuizDto(id, owner, category, "Generated", null,
                Visibility.PRIVATE,
                Difficulty.EASY,
                QuizStatus.PUBLISHED,
                5, false, false, null, List.of(), 1, now, now, true);
        var seen = new QuizDto(id, owner, category, "Generated", null,
                fresh.visibility(), fresh.difficulty(), fresh.status(), 5, false, false, null, List.of(), 1, now, now, false);
        when(quizService.getQuizzes(any(), any(),
                eq("me"), any()))
                .thenReturn(new PageImpl<>(List.of(fresh)));
        var first = mockMvc.perform(get("/api/v1/quizzes").param("scope", "me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].isNew").value(true))
                .andReturn().getResponse();
        assertThat(first.getHeader("Cache-Control")).isEqualTo("private, no-cache");
        String validator = first.getHeader("ETag");
        mockMvc.perform(get("/api/v1/quizzes").param("scope", "me").header("If-None-Match", validator))
                .andExpect(status().isNotModified());
        when(quizService.getQuizzes(any(), any(),
                eq("me"), any()))
                .thenReturn(new PageImpl<>(List.of(seen)));
        var updated = mockMvc.perform(get("/api/v1/quizzes").param("scope", "me").header("If-None-Match", validator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].isNew").value(false))
                .andReturn().getResponse();
        assertThat(updated.getHeader("ETag")).isNotEqualTo(validator);
    }

    @ParameterizedTest(name = "owner list revalidates after changing {0}")
    @ValueSource(strings = {"title", "questionCount", "tags"})
    @WithMockUser
    void ownerListRevalidationIncludesQuizDetailsAndAssociations(String changedField) throws Exception {
        var id = UUID.randomUUID();
        var owner = UUID.randomUUID();
        var category = UUID.randomUUID();
        var now = Instant.parse("2026-10-19T12:00:00Z");
        var original = new QuizDto(id, owner, category, "Generated", null, Visibility.PRIVATE,
                Difficulty.EASY, QuizStatus.PUBLISHED, 5, false, false, null, List.of(), 1, now, now, true);
        // Association changes need not change the parent quiz's timestamp or freshness.
        var changed = new QuizDto(id, owner, category, changedField.equals("title") ? "Renamed" : original.title(),
                null, original.visibility(), original.difficulty(), original.status(), 5, false, false, null,
                changedField.equals("tags") ? List.of(UUID.randomUUID()) : List.of(),
                changedField.equals("questionCount") ? 2 : 1, now, now, true);
        when(quizService.getQuizzes(any(), any(), eq("me"), any()))
                .thenReturn(new PageImpl<>(List.of(original)));
        String validator = mockMvc.perform(get("/api/v1/quizzes").param("scope", "me"))
                .andExpect(status().isOk()).andReturn().getResponse().getHeader("ETag");
        when(quizService.getQuizzes(any(), any(), eq("me"), any()))
                .thenReturn(new PageImpl<>(List.of(changed)));

        var updated = mockMvc.perform(get("/api/v1/quizzes").param("scope", "me")
                        .header("If-None-Match", validator))
                .andExpect(status().isOk()).andReturn().getResponse();

        assertThat(updated.getHeader("ETag")).isNotEqualTo(validator);
        assertThat(objectMapper.readTree(updated.getContentAsString()).path("content").get(0))
                .isEqualTo(objectMapper.valueToTree(changed));
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SpringDocConfigProperties.class)
    static class SpringDocTestConfig {
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private QuizService quizService;

    @MockitoBean
    private QuizFreshnessService freshnessService;

    @MockitoBean
    private AttemptService attemptService;

    @MockitoBean
    private DocumentProcessingService documentProcessingService;

    @MockitoBean
    private DocumentValidationService documentValidationService;

    @MockitoBean
    private QuizGenerationJobService quizGenerationJobService;

    @MockitoBean
    private QuizGenerationJobRepository quizGenerationJobRepository;

    @MockitoBean
    private RateLimitService rateLimitService;

    @MockitoBean
    private TrustedProxyUtil trustedProxyUtil;

    @MockitoBean
    private ModerationService moderationService;

    @MockitoBean
    private UserRepository userRepository;

    @MockitoBean
    private QuizExportService quizExportService;

    @MockitoBean
    private ExportMediaTypeResolver exportMediaTypeResolver;

    @MockitoBean
    private QuizImportService quizImportService;

    @MockitoBean
    private QuizImportProperties quizImportProperties;

    @MockitoBean
    private ShareLinkService shareLinkService;

    @MockitoBean
    private ShareLinkCookieManager shareLinkCookieManager;

    @Test
    @WithMockUser
    @DisplayName("GET /v3/api-docs/quizzes publishes typed lifecycle collection and bulk-update contracts")
    void quizzesOpenApiContract() throws Exception {
        JsonNode specification = objectMapper.readTree(mockMvc.perform(get("/v3/api-docs/quizzes"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());

        assertThat(specification.path("paths").has("/api/v1/quizzes/share-links")).isTrue();
        assertThat(specification.path("paths").has("/api/v1/quizzes/generation-jobs")).isTrue();
        assertThat(specification.path("paths").has("/api/v1/quizzes/bulk-update")).isTrue();
        assertThat(specification.at("/security/0/bearerAuth").isArray()).isTrue();

        JsonNode shareLinksSchema = specification.at("/paths/~1api~1v1~1quizzes~1share-links/get/responses/200/content/application~1json/schema");
        assertThat(shareLinksSchema.path("type").asText()).isEqualTo("array");
        assertThat(shareLinksSchema.path("items").path("$ref").asText()).isEqualTo("#/components/schemas/ShareLinkDto");
        assertResponseDocumented(specification, "/paths/~1api~1v1~1quizzes~1share-links/get/responses/401");
        List<ShareLinkDto> shareLinks = strictObjectMapper().readerForListOf(ShareLinkDto.class).readValue(
                specification.at("/paths/~1api~1v1~1quizzes~1share-links/get/responses/200/content/application~1json/examples/User share links/value")
        );
        assertThat(shareLinks).hasSize(1);
        assertThat(shareLinks.get(0).oneTime()).isFalse();

        assertThat(specification.at("/paths/~1api~1v1~1quizzes~1generation-jobs/get/responses/200/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/QuizGenerationJobPageResponse");
        assertThat(specification.at("/components/schemas/QuizGenerationJobPageResponse/properties/content/items/$ref").asText())
                .isEqualTo("#/components/schemas/QuizGenerationStatus");
        assertResponseDocumented(specification, "/paths/~1api~1v1~1quizzes~1generation-jobs/get/responses/401");
        for (String field : List.of("queuePosition", "jobsAhead", "queuePositionAsOf")) {
            assertThat(specification.at("/components/schemas/QuizGenerationStatus/properties/" + field).isMissingNode()).isFalse();
            assertThat(specification.at("/components/schemas/QuizGenerationStatus/properties/" + field + "/readOnly").asBoolean()).isTrue();
            assertThat(specification.at("/components/schemas/QuizGenerationStatus/required").toString()).doesNotContain(field);
            JsonNode property = specification.at("/components/schemas/QuizGenerationStatus/properties/" + field);
            assertThat(property.path("nullable").asBoolean() || property.path("type").toString().contains("null"))
                    .as("%s accepts null in the published schema", field).isTrue();
        }
        assertThat(specification.at("/components/schemas/QuizGenerationStatus/properties/queuePosition/minimum").asInt()).isEqualTo(1);
        assertThat(specification.at("/components/schemas/QuizGenerationStatus/properties/jobsAhead/minimum").asInt()).isZero();
        assertThat(specification.at("/components/schemas/QuizGenerationStatus/properties/queuePositionAsOf/format").asText()).isEqualTo("date-time");
        assertThat(specification.at("/components/schemas/QuizGenerationStatus/properties/queuePosition/description").asText())
                .contains("Null after admission", "recovery can increase", "not a completion estimate");
        var queued = strictObjectMapper().treeToValue(specification.at(
                "/paths/~1api~1v1~1quizzes~1generation-status~1{jobId}/get/responses/200/content/application~1json/examples/Waiting for admission/value"),
                QuizGenerationStatus.class);
        assertThat(queued.status()).isEqualTo(uk.gegc.quizmaker.features.quiz.domain.model.GenerationStatus.PENDING);
        assertThat(queued.queuePosition()).isEqualTo(2);
        assertThat(queued.jobsAhead()).isEqualTo(1);
        assertThat(queued.queuePositionAsOf()).isEqualTo(java.time.Instant.parse("2026-10-20T12:00:00Z"));
        assertThat(specification.at("/components/schemas/QuizGenerationStatus/properties/status/enum").toString())
                .contains("PENDING", "PROCESSING", "COMPLETED", "FAILED", "CANCELLED");
        assertThat(specification.at("/components/schemas/QuizGenerationStatus/properties/status/description").asText())
                .contains("durably finalized");
        assertThat(specification.at("/components/schemas/QuizGenerationStatus/properties/progressPercentage/description").asText())
                .contains("0 through 99", "100 is reserved", "status, not progress alone");
        assertThat(specification.at("/components/schemas/QuizGenerationStatus/properties/coverage/$ref").asText())
                .isEqualTo("#/components/schemas/GenerationCoverage");
        assertThat(specification.at("/components/schemas/QuizGenerationStatus/required").toString())
                .doesNotContain("coverage");
        assertThat(specification.at("/components/schemas/QuizGenerationStatus/properties/coverage/description").asText())
                .contains("Null for legacy jobs", "status COMPLETED");
        assertThat(specification.at("/components/schemas/GenerationCoverage/properties/types/items/$ref").asText())
                .isEqualTo("#/components/schemas/GenerationTypeCoverage");
        assertThat(specification.at("/components/schemas/GenerationCoverage/required").toString())
                .contains("types");
        assertThat(specification.at("/components/schemas/GenerationCoverage/description").asText())
                .contains("status remains authoritative");
        assertThat(specification.at("/components/schemas/GenerationCoverage/properties/thresholdPercent/description").asText())
                .contains("greater than");
        assertThat(specification.at("/components/schemas/QuizGenerationStatus/properties/providerUsageState/description").asText())
                .contains("does not determine the customer charge");
        List<String> providerUsageStates = new ArrayList<>();
        specification.at("/components/schemas/QuizGenerationStatus/properties/providerUsageState/enum")
                .forEach(value -> providerUsageStates.add(value.asText()));
        assertThat(providerUsageStates)
                .containsExactly("NOT_RECORDED", "COMPLETE", "INCOMPLETE", "LEGACY_REVIEW");
        assertThat(specification.at("/paths/~1api~1v1~1quizzes~1generated-quiz~1{jobId}/get/description").asText())
                .contains("billing settlement");
        assertThat(specification.at("/components/schemas/QuizGenerationStatus/properties/terminal/description").asText())
                .contains("no longer active");
        assertThat(specification.at("/components/schemas/QuizGenerationStatus/properties/active/description").asText())
                .contains("pending or processing");
        QuizGenerationJobPageResponse generationJobs = strictObjectMapper().treeToValue(
                specification.at("/paths/~1api~1v1~1quizzes~1generation-jobs/get/responses/200/content/application~1json/examples/Processing generation job/value"),
                QuizGenerationJobPageResponse.class
        );
        assertThat(generationJobs.content()).hasSize(1);
        assertThat(generationJobs.content().get(0).status().name()).isEqualTo("PROCESSING");
        assertThat(generationJobs.content().get(0).completedTasks())
                .isEqualTo(generationJobs.content().get(0).totalTasks());
        assertThat(generationJobs.content().get(0).progressPercentage()).isEqualTo(99.0);
        assertThat(generationJobs.content().get(0).coverage().outcome().name()).isEqualTo("PARTIAL");
        assertThat(generationJobs.content().get(0).coverage().types())
                .extracting(GenerationTypeCoverage::questionType)
                .containsExactly(QuestionType.MCQ_SINGLE, QuestionType.FILL_GAP);
        assertThat(generationJobs.pageable().pageSize()).isEqualTo(20);

        JsonNode progressExamples = specification.at(
                "/paths/~1api~1v1~1quizzes~1generation-status~1{jobId}/get/responses/200/content/application~1json/examples"
        );
        QuizGenerationStatus processing = strictObjectMapper().treeToValue(
                progressExamples.path("Processing at finalization").path("value"), QuizGenerationStatus.class);
        QuizGenerationStatus failed = strictObjectMapper().treeToValue(
                progressExamples.path("Failed after work completed").path("value"), QuizGenerationStatus.class);
        QuizGenerationStatus cancelled = strictObjectMapper().treeToValue(
                progressExamples.path("Cancelled with partial progress").path("value"), QuizGenerationStatus.class);
        QuizGenerationStatus completed = strictObjectMapper().treeToValue(
                progressExamples.path("Durably completed").path("value"), QuizGenerationStatus.class);
        QuizGenerationStatus legacy = strictObjectMapper().treeToValue(
                progressExamples.path("Legacy job without coverage").path("value"), QuizGenerationStatus.class);

        assertThat(processing.status().name()).isEqualTo("PROCESSING");
        assertThat(processing.progressPercentage()).isEqualTo(99.0);
        assertThat(processing.coverage().outcome().name()).isEqualTo("PARTIAL");
        assertThat(processing.coverage().accepted()).isEqualTo(9);
        assertThat(failed.status().name()).isEqualTo("FAILED");
        assertThat(failed.progressPercentage()).isEqualTo(99.0);
        assertThat(failed.coverage().outcome().name()).isEqualTo("FAILED_THRESHOLD");
        assertThat(failed.coverage().accepted()).isEqualTo(8);
        assertThat(failed.coverage().thresholdPercent()).isEqualTo(80);
        assertThat(cancelled.status().name()).isEqualTo("CANCELLED");
        assertThat(cancelled.progressPercentage()).isLessThan(100.0);
        assertThat(cancelled.coverage()).isNull();
        assertThat(completed.status().name()).isEqualTo("COMPLETED");
        assertThat(completed.progressPercentage()).isEqualTo(100.0);
        assertThat(completed.generatedQuizId()).isNotBlank();
        assertThat(completed.coverage().outcome().name()).isEqualTo("COMPLETE");
        assertThat(completed.coverage().missing()).isZero();
        assertThat(legacy.status().name()).isEqualTo("COMPLETED");
        assertThat(legacy.coverage()).isNull();

        assertThat(specification.at("/paths/~1api~1v1~1quizzes~1bulk-update/patch/requestBody/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/BulkQuizUpdateRequest");
        assertThat(specification.at("/components/schemas/BulkQuizUpdateRequest/properties/update").toString())
                .contains("#/components/schemas/UpdateQuizRequest");
        assertThat(specification.at("/paths/~1api~1v1~1quizzes~1bulk-update/patch/responses/200/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/BulkQuizUpdateOperationResultDto");
        assertThat(specification.at("/components/schemas/BulkQuizUpdateOperationResultDto/properties/failures/additionalProperties/type").asText())
                .isEqualTo("string");
        assertResponseDocumented(specification, "/paths/~1api~1v1~1quizzes~1bulk-update/patch/responses/400");
        assertResponseDocumented(specification, "/paths/~1api~1v1~1quizzes~1bulk-update/patch/responses/403");
        for (String source : java.util.List.of("document", "upload", "text")) {
            var operation = specification.at("/paths/~1api~1v1~1quizzes~1generate-from-" + source + "/post");
            assertThat(operation.path("description").asText())
                    .contains("global FIFO", "four active jobs", "two concurrent chunks", "five-minute", "retained across restart", "80%",
                            "three accepted starts", "Authorized exact retries");
            var limited = operation.at("/responses/429");
            assertThat(limited.at("/headers/Retry-After/schema/type").asText()).isEqualTo("integer");
            assertThat(limited.at("/content/application~1problem+json/schema/$ref").asText())
                    .isEqualTo("#/components/schemas/QuizGenerationRateLimitProblem");
            assertThat(operation.at("/responses/503/description").asText()).contains("start allowance");
        }
        assertThat(specification.at("/components/schemas/QuizGenerationRateLimitProblem/properties/retryAfterSeconds/minimum").asInt())
                .isOne();
        assertIdempotencyHeader(specification, "/paths/~1api~1v1~1quizzes~1generate-from-document/post");
        assertIdempotencyHeader(specification, "/paths/~1api~1v1~1quizzes~1generate-from-upload/post");
        assertIdempotencyHeader(specification, "/paths/~1api~1v1~1quizzes~1generate-from-text/post");
        assertResponseDocumented(specification, "/paths/~1api~1v1~1quizzes~1generate-from-document/post/responses/400");
        assertResponseDocumented(specification, "/paths/~1api~1v1~1quizzes~1generate-from-document/post/responses/409");
        assertResponseDocumented(specification, "/paths/~1api~1v1~1quizzes~1generate-from-document/post/responses/429");
        assertResponseDocumented(specification, "/paths/~1api~1v1~1quizzes~1generate-from-document/post/responses/503");
        assertResponseDocumented(specification, "/paths/~1api~1v1~1quizzes~1generate-from-upload/post/responses/400");
        assertResponseDocumented(specification, "/paths/~1api~1v1~1quizzes~1generate-from-upload/post/responses/413");
        assertResponseDocumented(specification, "/paths/~1api~1v1~1quizzes~1generate-from-upload/post/responses/415");
        assertResponseDocumented(specification, "/paths/~1api~1v1~1quizzes~1generate-from-upload/post/responses/422");
        assertResponseDocumented(specification, "/paths/~1api~1v1~1quizzes~1generate-from-upload/post/responses/503");
        assertResponseDocumented(specification, "/paths/~1api~1v1~1quizzes~1generate-from-text/post/responses/400");
        assertLanguageSchema(specification, "GenerateQuizFromDocumentRequest");
        assertLanguageSchema(specification, "GenerateQuizFromTextRequest");
        assertLanguageSchema(specification, "GenerateQuizFromUploadRequest");
        assertThat(specification.at("/paths/~1api~1v1~1quizzes~1generate-from-upload/post/description").asText())
                .contains("streams the upload into bounded staging")
                .contains("Client-extracted selected text")
                .contains("actual file bytes")
                .contains("one-way source digest");
        JsonNode uploadChunkSize = specification.at(
                "/components/schemas/GenerateQuizFromUploadRequest/properties/maxChunkSize");
        assertThat(uploadChunkSize.path("type").asText()).isEqualTo("integer");
        assertThat(uploadChunkSize.path("minimum").asInt()).isEqualTo(1000);
        assertThat(uploadChunkSize.path("maximum").asInt()).isEqualTo(100000);
        assertThat(uploadChunkSize.path("default").asInt()).isEqualTo(100000);
        assertThat(specification.at("/components/schemas/GenerateQuizFromUploadRequest/required").toString())
                .doesNotContain("maxChunkSize");
        assertThat(specification.at("/paths/~1api~1v1~1quizzes~1generate-from-text/post/description").asText())
                .contains("identical text")
                .contains("different same-length text returns 409")
                .contains("one-way source digest");

        BulkQuizUpdateRequest bulkRequest = strictObjectMapper().treeToValue(
                specification.at("/paths/~1api~1v1~1quizzes~1bulk-update/patch/requestBody/content/application~1json/examples/Update quiz visibility and timer/value"),
                BulkQuizUpdateRequest.class
        );
        assertThat(bulkRequest.quizIds()).hasSize(2);
        assertThat(bulkRequest.update().timerEnabled()).isFalse();

        BulkQuizUpdateOperationResultDto bulkResult = strictObjectMapper().treeToValue(
                specification.at("/paths/~1api~1v1~1quizzes~1bulk-update/patch/responses/200/content/application~1json/examples/Partial success/value"),
                BulkQuizUpdateOperationResultDto.class
        );
        assertThat(bulkResult.successfulIds()).hasSize(1);
        assertThat(bulkResult.failures()).hasSize(1);
    }

    private ObjectMapper strictObjectMapper() {
        return objectMapper.copy().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    private void assertResponseDocumented(JsonNode specification, String responsePointer) {
        assertThat(specification.at(responsePointer).isMissingNode()).isFalse();
    }

    private void assertIdempotencyHeader(JsonNode specification, String operationPointer) {
        JsonNode parameters = specification.at(operationPointer + "/parameters");
        JsonNode idempotencyHeader = null;
        for (JsonNode parameter : parameters) {
            if ("Idempotency-Key".equals(parameter.path("name").asText())) {
                idempotencyHeader = parameter;
                break;
            }
        }

        assertThat(idempotencyHeader).isNotNull();
        assertThat(idempotencyHeader.path("in").asText()).isEqualTo("header");
        assertThat(idempotencyHeader.path("required").asBoolean()).isFalse();
        assertThat(idempotencyHeader.at("/schema/minLength").asInt()).isEqualTo(1);
        assertThat(idempotencyHeader.at("/schema/maxLength").asInt()).isEqualTo(128);
    }

    private void assertLanguageSchema(JsonNode specification, String requestSchema) {
        JsonNode language = specification.at("/components/schemas/" + requestSchema + "/properties/language");
        assertThat(language.path("pattern").asText()).isEqualTo("^[a-z]{2}$");
        assertThat(language.path("default").asText()).isEqualTo("en");
        assertThat(language.path("description").asText())
                .contains("supported lowercase ISO 639-1", "omit to default to en");
    }
}
