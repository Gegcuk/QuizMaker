package uk.gegc.quizmaker.features.question.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.core.configuration.MultipleOpenApiSupportConfiguration;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import uk.gegc.quizmaker.features.attempt.api.AttemptController;
import uk.gegc.quizmaker.features.attempt.api.AttemptOpenApiSchema;
import uk.gegc.quizmaker.features.attempt.application.AttemptService;
import uk.gegc.quizmaker.features.question.application.QuestionBulkDeleteService;
import uk.gegc.quizmaker.features.question.application.QuestionBulkUpdateService;
import uk.gegc.quizmaker.features.question.application.QuestionBulkUpdateService.Item;
import uk.gegc.quizmaker.features.question.application.QuestionBulkUpdateService.Outcome;
import uk.gegc.quizmaker.features.question.application.QuestionContracts;
import uk.gegc.quizmaker.features.question.application.QuestionCopyException;
import uk.gegc.quizmaker.features.question.application.QuestionCopyService;
import uk.gegc.quizmaker.features.question.application.QuestionSchemaService;
import uk.gegc.quizmaker.features.question.application.QuestionService;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.shared.api.docs.ApiDiscoveryController;
import uk.gegc.quizmaker.shared.api.docs.ApiDocumentationService;
import uk.gegc.quizmaker.shared.config.OpenApiConfig;
import uk.gegc.quizmaker.shared.config.OpenApiGroupConfig;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

@WebMvcTest(controllers = {QuestionController.class, QuestionCopyController.class, QuestionBulkUpdateController.class,
        QuestionBulkDeleteController.class,
        AttemptController.class, ApiDiscoveryController.class})
@Import({OpenApiConfig.class, OpenApiGroupConfig.class, ApiDocumentationService.class,
        SpringDocConfiguration.class, SpringDocWebMvcConfiguration.class, MultipleOpenApiSupportConfiguration.class,
        QuestionContractsOpenApiTest.SpringDocTestConfig.class, QuestionCopyJsonConfig.class, QuestionBulkUpdateJsonConfig.class})
class QuestionContractsOpenApiTest {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SpringDocConfigProperties.class)
    static class SpringDocTestConfig { }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean QuestionService questions;
    @MockitoBean QuestionCopyService questionCopies;
    @MockitoBean QuestionBulkUpdateService bulkUpdates;
    @MockitoBean QuestionBulkDeleteService bulkDeletes;
    @MockitoBean QuestionSchemaService questionSchemas;
    @MockitoBean AttemptService attempts;

    private static final String BULK_PATH = "/api/v1/questions/bulk-update";
    private static final String DELETE_PATH = "/api/v1/questions/bulk-delete";

    @Test
    @WithMockUser
    void bulkQuestionDeletePublishesItsOwnSchemaAndReturnsOnlyTheCount() throws Exception {
        UUID id = UUID.randomUUID();
        String body = "{\"questionIds\":[\"" + id + "\"]}";
        when(bulkDeletes.delete(List.of(id))).thenReturn(1);
        var result = mvc.perform(post(DELETE_PATH).with(csrf()).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("{\"deletedCount\":1}", org.springframework.test.json.JsonCompareMode.STRICT))
                .andReturn().getResponse();
        verify(bulkDeletes).delete(List.of(id));
        for (String url : List.of("/v3/api-docs/questions", "/v3/api-docs")) {
            var spec = json.readTree(mvc.perform(get(url)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            var operation = spec.path("paths").path(DELETE_PATH).path("post");
            assertThat(operation.path("operationId").asText()).isEqualTo("bulkDeleteQuestions");
            assertThat(operation.at("/security/0").has("bearerAuth")).isTrue();
            var request = operation.at("/requestBody/content/application~1json");
            var response = operation.at("/responses/200/content/application~1json");
            assertThat(AttemptOpenApiSchema.matches(spec, request.path("schema"), json.readTree(body))).isTrue();
            assertThat(AttemptOpenApiSchema.matches(spec, request.path("schema"),
                    request.at("/examples/Delete two draft questions/value"))).isTrue();
            assertThat(AttemptOpenApiSchema.matches(spec, response.path("schema"),
                    response.at("/examples/Two deleted questions/value"))).isTrue();
            assertThat(AttemptOpenApiSchema.matches(spec, response.path("schema"),
                    json.readTree(result.getContentAsString()))).isTrue();
            assertThat(spec.at("/components/schemas/BulkQuestionDeleteRequest/properties/questionIds/maxItems").asInt())
                    .isEqualTo(50);
            assertThat(spec.at("/components/schemas/BulkQuestionDeleteRequest/properties/questionIds/uniqueItems").asBoolean())
                    .isTrue();
            assertThat(operation.at("/responses/400/description").asText())
                    .isEqualTo("Invalid request or duplicate question IDs");
            for (String code : List.of("400", "401", "403", "404", "409", "415", "503")) {
                assertThat(operation.at("/responses/" + code + "/content/application~1problem+json/schema/$ref").asText())
                        .endsWith("/ProblemDetail");
            }
        }
        var attemptsSpec = json.readTree(mvc.perform(get("/v3/api-docs/attempts")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(attemptsSpec.path("paths").has(DELETE_PATH)).isFalse();
    }

    @Test
    @WithMockUser
    void bulkQuestionDeleteRejectsMalformedBodiesAndMediaTypesBeforeDispatch() throws Exception {
        String valid = "{\"questionIds\":[\"e52ac464-8eea-45fa-ac07-9c08150d64b1\"]}";
        for (String body : List.of("{}", "{\"questionIds\":[]}", "{\"questionIds\":[null]}",
                valid.replace("e52ac464-8eea-45fa-ac07-9c08150d64b1", "11111"),
                valid.replace("}", ",\"questionIds\":[]}"), valid.replace("}", ",\"note\":\"private marker\"}"),
                valid + " {}", " ".repeat(8193) + valid)) {
            var response = mvc.perform(post(DELETE_PATH).with(csrf()).contentType("application/json").content(body))
                    .andExpect(status().isBadRequest()).andReturn().getResponse();
            assertThat(response.getContentAsString()).doesNotContain("private marker");
        }
        mvc.perform(post(DELETE_PATH).with(csrf()).contentType("application/vnd.question+json").content(valid))
                .andExpect(status().isUnsupportedMediaType());
        verifyNoInteractions(bulkDeletes);
    }

    @Test
    @WithMockUser
    void bulkQuestionUpdatePublishesExamplesAndMatchesTheActualPartialResponse() throws Exception {
        UUID owned = UUID.randomUUID();
        UUID foreign = UUID.randomUUID();
        UUID tag = UUID.randomUUID();
        String body = """
                {"questionIds":["%s","%s"],"difficulty":"HARD","addTagIds":["%s"]}
                """.formatted(owned, foreign, tag);
        when(bulkUpdates.update(List.of(owned, foreign), Difficulty.HARD, List.of(tag)))
                .thenReturn(List.of(new Item(owned, Outcome.UPDATED), new Item(foreign, Outcome.NOT_FOUND)));
        var response = mvc.perform(patch(BULK_PATH).with(csrf()).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items[0].questionId").value(owned.toString()))
                .andExpect(jsonPath("$.items[0].outcome").value("UPDATED"))
                .andExpect(jsonPath("$.items[1].questionId").value(foreign.toString()))
                .andExpect(jsonPath("$.items[1].outcome").value("NOT_FOUND"))
                .andReturn().getResponse();
        for (String url : List.of("/v3/api-docs/questions", "/v3/api-docs")) {
            var spec = json.readTree(mvc.perform(get(url)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString());
            var patch = spec.path("paths").path(BULK_PATH).path("patch");
            var request = patch.at("/requestBody/content/application~1json");
            var success = patch.at("/responses/200/content/application~1json");
            assertThat(patch.path("operationId").asText()).isEqualTo("bulkUpdateQuestions");
            assertThat(AttemptOpenApiSchema.matches(spec, request.path("schema"), json.readTree(body))).isTrue();
            assertThat(AttemptOpenApiSchema.matches(spec, request.path("schema"),
                    request.at("/examples/Set difficulty and add a tag/value"))).isTrue();
            assertThat(AttemptOpenApiSchema.matches(spec, success.path("schema"),
                    success.at("/examples/Partial success/value"))).isTrue();
            assertThat(AttemptOpenApiSchema.matches(spec, success.path("schema"),
                    json.readTree(response.getContentAsString()))).isTrue();
            var dto = spec.at("/components/schemas/BulkQuestionUpdateRequest");
            assertThat(dto.path("additionalProperties").isBoolean()).isTrue();
            assertThat(dto.path("additionalProperties").asBoolean()).isFalse();
            assertThat(dto.at("/properties/questionIds/maxItems").asInt()).isEqualTo(50);
            assertThat(dto.at("/properties/questionIds/uniqueItems").asBoolean()).isTrue();
            var nullableDifficulty = dto.at("/properties/difficulty/anyOf");
            assertThat(nullableDifficulty.get(0).path("enum").toString()).contains("HARD", "MEDIUM", "EASY");
            assertThat(nullableDifficulty.get(1).path("type").asText()).isEqualTo("null");
            var nullableTags = dto.at("/properties/addTagIds/anyOf");
            assertThat(nullableTags.get(0).path("minItems").asInt()).isEqualTo(1);
            assertThat(nullableTags.get(0).path("maxItems").asInt()).isEqualTo(50);
            assertThat(nullableTags.get(1).path("type").asText()).isEqualTo("null");
            assertThat(dto.at("/anyOf/0/required/0").asText()).isEqualTo("difficulty");
            assertThat(dto.at("/anyOf/1/required/0").asText()).isEqualTo("addTagIds");
            assertThat(dto.at("/anyOf/0/properties/difficulty/type").asText()).isEqualTo("string");
            assertThat(dto.at("/anyOf/1/properties/addTagIds/type").asText()).isEqualTo("array");
            assertThat(patch.at("/responses/400/description").asText()).contains("duplicate IDs", "unavailable tag");
            for (String code : List.of("400", "401", "403", "415", "503")) {
                assertThat(patch.path("responses").path(code).at("/content/application~1problem+json/schema/$ref").asText())
                        .endsWith("/ProblemDetail");
            }
            assertThat(spec.path("paths").path("/api/v1/questions/{id}").has("patch")).isTrue();
        }
        var summary = mvc.perform(get("/api/v1/api-summary")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(summary).path("groups").findValuesAsText("specUrl")).contains("/v3/api-docs/questions");
    }

    @Test
    @WithMockUser
    void bulkQuestionUpdateRejectsBadShapesBeforeCallingTheService() throws Exception {
        String id = UUID.randomUUID().toString();
        String wellFormed = """
                {"questionIds":["%s"],"difficulty":"HARD"}
                """.formatted(id).trim();
        for (String body : List.of(
                wellFormed.replace("\"HARD\"", "1"),
                wellFormed.replace("\"HARD\"", "\" HARD \""),
                wellFormed.replace("\"HARD\"", "\"invalid\""),
                wellFormed.replace("\"HARD\"", "\"HARD\",\"questionText\":\"private marker\""),
                wellFormed.replace("\"HARD\"", "\"HARD\",\"difficulty\":\"EASY\""),
                wellFormed.replace("\"" + id + "\"", "null"),
                wellFormed.replace(id, "AQIDBAUGBwgJCgsMDQ4PEA=="),
                wellFormed.replace("\"" + id + "\"", ""),
                wellFormed + " {}",
                " ".repeat(8193) + wellFormed)) {
            var response = mvc.perform(patch(BULK_PATH).with(csrf()).contentType("application/json").content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400)).andReturn().getResponse();
            assertThat(response.getContentAsString()).doesNotContain("private marker");
        }
        mvc.perform(patch(BULK_PATH).with(csrf()).contentType("application/vnd.question+json").content(wellFormed))
                .andExpect(status().isUnsupportedMediaType());
        verifyNoInteractions(bulkUpdates);
    }

    @Test
    @WithMockUser
    void groupAndFullDocumentsExposeReachableAllFamilySchemasExamplesAndBoundedErrors() throws Exception {
        for (String url : new String[]{"/v3/api-docs/questions", "/v3/api-docs/attempts", "/v3/api-docs"}) {
            JsonNode spec = json.readTree(mvc.perform(get(url)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            JsonNode schemas = spec.path("components").path("schemas");
            var hotspot = schemas.path("HotspotAuthorContentV1");
            assertThat(hotspot.path("required").toString()).doesNotContain("imageDescription");
            assertThat(hotspot.at("/properties/imageDescription/maxLength").asInt()).isEqualTo(2_000);
            assertThat(hotspot.at("/properties/regions/items/properties/label/maxLength").asInt()).isEqualTo(120);
            assertThat(hotspot.at("/properties/regions/items/required").toString()).doesNotContain("label", "description");
            var hotspotSafe = schemas.path("HotspotSafeContentV1");
            assertThat(hotspotSafe.at("/properties/regions/items/properties").has("description")).isTrue();
            assertThat(hotspotSafe.at("/properties/regions/items/properties").has("correct")).isFalse();
            for (QuestionType type : QuestionType.values()) {
                for (var view : QuestionContracts.View.values()) {
                    JsonNode schema = schemas.path(QuestionContracts.name(type, view));
                    assertThat(schema.isMissingNode()).as("%s %s %s", url, type, view).isFalse();
                    assertThat(schema.path("example")).isEqualTo(QuestionContracts.example(type, view));
                    assertThat(schema.path("x-contract-version").asInt()).isEqualTo(1);
                    if (view == QuestionContracts.View.SAFE) assertThat(schema.path("additionalProperties").asBoolean()).isFalse();
                }
            }
            assertThat(schemas.path("OpenCorrectAnswerV1").at("/properties/answer/type").toString()).contains("string", "null");
            String dto = url.endsWith("questions") ? "CreateQuestionRequest" : "AnswerSubmissionRequest";
            String property = dto.startsWith("Create") ? "content" : "response";
            assertThat(schemas.path(dto).path("properties").path(property).path("anyOf")).hasSize(9);
            assertThat(schemas.path(dto).path("properties").path("contractVersion").path("enum").get(0).asInt()).isEqualTo(1);
            if (spec.path("paths").has("/api/v1/attempts/{attemptId}/answers")) {
                var operation = spec.path("paths").path("/api/v1/attempts/{attemptId}/answers").path("post");
                assertThat(operation.at("/responses/400/content/application~1problem+json/schema/$ref").asText()).endsWith("/ProblemDetail");
                assertThat(operation.at("/responses/409/content/application~1problem+json/schema/$ref").asText()).endsWith("/ProblemDetail");
                assertThat(schemas.path("AnswerReviewDto").path("anyOf")).hasSize(9);
                var participant = schemas.path("McqSingleQuestionForAttemptDtoV1");
                assertThat(participant.path("required").toString()).contains("id", "type", "safeContent", "questionText", "difficulty");
                assertThat(participant.path("example").path("id").asText()).isNotBlank();
            }
        }
        var summary = json.readTree(mvc.perform(get("/api/v1/api-summary")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(summary.path("groups").findValuesAsText("specUrl")).contains("/v3/api-docs/questions", "/v3/api-docs/attempts");
    }

    @Test
    @WithMockUser
    void questionDifficultyUsesAnOptionalTypedFieldWithoutChangingTheLegacyEnum() throws Exception {
        for (String url : List.of("/v3/api-docs/questions", "/v3/api-docs")) {
            var response = mvc.perform(get(url)).andExpect(status().isOk()).andReturn().getResponse();
            var spec = json.readTree(response.getContentAsString());
            var schemas = spec.at("/components/schemas");
            for (String name : List.of("CreateQuestionRequest", "UpdateQuestionRequest")) {
                var request = schemas.path(name);
                assertThat(request.path("required").toString()).doesNotContain("\"difficultyLevel\"");
                assertThat(request.path("properties").path("difficultyLevel").toString()).contains("DifficultyLevelInput");
                assertThat(request.at("/properties/difficulty/enum").toString()).contains("EASY", "MEDIUM", "HARD");
            }
            var input = schemas.path("DifficultyLevelInput");
            assertThat(input.at("/properties/grade/type").asText()).isEqualTo("integer");
            assertThat(input.at("/properties/grade/minimum").asInt()).isOne();
            assertThat(input.at("/properties/grade/maximum").asInt()).isEqualTo(5);
            assertThat(input.at("/properties/scaleVersion/enum/0").asText()).isEqualTo("difficulty-scale/v1");
            var update = spec.path("paths").path("/api/v1/questions/{id}").path("patch");
            assertThat(update.at("/responses/409/content/application~1problem+json/schema/$ref").asText()).endsWith("/ProblemDetail");
        }
    }

    @Test
    @WithMockUser
    void questionCopyOperationsPublishTypedContractsInQuestionsAndFullOnly() throws Exception {
        for (String url : new String[]{"/v3/api-docs/questions", "/v3/api-docs"}) {
            var spec = json.readTree(mvc.perform(get(url)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString());
            var paths = spec.path("paths");
            var base = "/api/v1/questions/{questionId}";
            var copy = paths.path(base + "/copies").path("post");
            assertThat(copy.path("operationId").asText()).isEqualTo("createQuestionCopy");
            assertThat(copy.at("/requestBody/content/application~1json/schema/$ref").asText())
                    .endsWith("/QuestionCopyCommand");
            assertThat(copy.at("/responses/201/content/application~1json/schema/$ref").asText())
                    .endsWith("/QuestionCopyResponse");
            var schemas = spec.at("/components/schemas");
            assertThat(schemas.path("QuestionCopyCommand").path("additionalProperties").isBoolean()).isTrue();
            assertThat(schemas.path("QuestionCopyCommand").path("additionalProperties").asBoolean()).isFalse();
            assertThat(schemas.path("QuestionCopyCommand").path("required").toString()).contains("quizId", "commandId");
            assertThat(schemas.path("QuestionCopyResponse").path("required").toString())
                    .contains("questionId", "sourceQuestionRevisionId");
            assertThat(copy.path("description").asText()).contains("public quiz", "exact retry",
                    "returns 409 after authorization for the requested question");
            for (String code : new String[]{"400", "401", "404", "409", "415", "422", "503"}) {
                assertThat(copy.path("responses").path(code).at("/content/application~1problem+json/schema/$ref").asText())
                        .endsWith("/ProblemDetail");
            }
            var grant = paths.path(base + "/copy-grants/{recipientId}").path("put");
            var revoke = paths.path(base + "/copy-grants/{recipientId}/revoke").path("post");
            for (var operation : List.of(copy, grant, revoke)) {
                assertThat(operation.at("/requestBody/content").properties()).extracting(Map.Entry::getKey)
                        .containsExactly("application/json");
                assertThat(operation.at("/responses/415/content/application~1problem+json/schema/$ref").asText())
                        .endsWith("/ProblemDetail");
            }
            assertThat(grant.path("responses").has("204")).isTrue();
            assertThat(revoke.path("responses").has("204")).isTrue();
            var question = schemas.path("QuestionDto");
            assertThat(question.at("/properties/copied/type").asText()).isEqualTo("boolean");
            assertThat(question.at("/properties/copied/readOnly").asBoolean()).isTrue();
            assertThat(question.at("/properties/copied/description").asText()).contains("caller created the copy");
            assertThat(question.path("required").toString()).doesNotContain("copied");
        }
        var attemptsSpec = json.readTree(mvc.perform(get("/v3/api-docs/attempts")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(attemptsSpec.path("paths").has("/api/v1/questions/{questionId}/copies")).isFalse();
    }

    @Test
    @WithMockUser
    void questionCopyBoundaryReturnsOnlyCopyAndProvenanceIdsAndAClosedScopeProblem() throws Exception {
        UUID source = UUID.randomUUID();
        UUID quiz = UUID.randomUUID();
        UUID command = UUID.randomUUID();
        UUID copy = UUID.randomUUID();
        UUID revision = UUID.randomUUID();
        var scope = new QuestionCopyService.Scope(quiz, source);
        when(questionCopies.copy(scope, command)).thenReturn(new QuestionCopyService.CopyReceipt(copy, revision))
                .thenThrow(new QuestionCopyException(QuestionCopyException.Reason.NOT_FOUND))
                .thenThrow(new QuestionCopyException(QuestionCopyException.Reason.CONFLICT));
        var body = json.createObjectNode().put("quizId", quiz.toString()).put("commandId", command.toString());
        mvc.perform(post("/api/v1/questions/{id}/copies", source).with(csrf()).contentType("application/json")
                        .content(body.toString())).andExpect(status().isCreated())
                .andExpect(jsonPath("$.questionId").value(copy.toString()))
                .andExpect(jsonPath("$.sourceQuestionRevisionId").value(revision.toString()))
                .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(post("/api/v1/questions/{id}/copies", source).with(csrf()).contentType("application/json")
                        .content(body.toString())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("QUESTION_COPY_NOT_FOUND"))
                .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(post("/api/v1/questions/{id}/copies", source).with(csrf()).contentType("application/json")
                        .content(body.toString())).andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.code").value("QUESTION_COPY_CONFLICT"))
                .andExpect(jsonPath("$.questionId").doesNotExist())
                .andExpect(jsonPath("$.sourceQuestionRevisionId").doesNotExist());
        for (String malformed : new String[]{"{}", body + " {}", body.deepCopy().put("unexpected", true).toString(),
                "{\"quizId\":\"" + quiz + "\",\"quizId\":\"" + quiz + "\",\"commandId\":\"" + command + "\"}"}) {
            mvc.perform(post("/api/v1/questions/{id}/copies", source).with(csrf()).contentType("application/json")
                            .content(malformed)).andExpect(status().isBadRequest());
        }
        verify(questionCopies, times(3)).copy(scope, command);
        verifyNoMoreInteractions(questionCopies);
    }

    @Test
    @WithMockUser
    void questionCopyCommandsUseTheStrictJsonBoundaryForEveryRoute() throws Exception {
        UUID source = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        UUID quiz = UUID.randomUUID();
        UUID command = UUID.randomUUID();
        var base = "/api/v1/questions/" + source;
        var grant = base + "/copy-grants/" + recipient;
        var body = json.createObjectNode().put("quizId", quiz.toString()).put("commandId", command.toString());
        var routes = Map.of(base + "/copies", HttpMethod.POST, grant, HttpMethod.PUT,
                grant + "/revoke", HttpMethod.POST);

        for (var route : routes.entrySet()) {
            for (String unsupported : List.of("application/vnd.quiz+json", "text/plain")) {
                mvc.perform(request(route.getValue(), route.getKey()).with(csrf())
                                .contentType(unsupported).content(body.toString()))
                        .andExpect(status().isUnsupportedMediaType())
                        .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
            }
            mvc.perform(request(route.getValue(), route.getKey()).with(csrf())
                            .contentType("application/json;charset=UTF-8").content(body + " {}"))
                    .andExpect(status().isBadRequest());
            mvc.perform(request(route.getValue(), route.getKey()).with(csrf())
                            .contentType("application/json").content(body + " ".repeat(512)))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(questionCopies);
        mvc.perform(put(grant).with(csrf()).contentType("application/json;charset=UTF-8").content(body.toString()))
                .andExpect(status().isNoContent());
        verify(questionCopies).grant(new QuestionCopyService.Scope(quiz, source), recipient, command);
    }

    @Test
    @WithMockUser
    void unsupportedVersionAndUnknownFamilyReturnSafeProblemsBeforeCallingTheService() throws Exception {
        for (String body : new String[]{
                "{\"type\":\"PRIVATE-CANARY\",\"difficulty\":\"EASY\",\"questionText\":\"Example question\",\"content\":{}}",
                "{\"type\":\"TRUE_FALSE\",\"difficulty\":\"EASY\",\"questionText\":\"Example question\",\"content\":{\"answer\":true},\"contractVersion\":2}"}) {
            var response = mvc.perform(post("/api/v1/questions").with(csrf()).contentType("application/json").content(body))
                    .andExpect(status().isBadRequest()).andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                    .andReturn().getResponse().getContentAsString();
            assertThat(response).doesNotContain("PRIVATE-CANARY", "java.lang", "parseError");
            assertThat(response.length()).isLessThan(1_000);
        }
        org.mockito.Mockito.verifyNoInteractions(questions);
    }
    @Test
    @WithMockUser
    void unknownSchemaFamilyHasABoundedProblemWithoutEchoingThePathValue() throws Exception {
        var response = mvc.perform(get("/api/v1/questions/schemas/PRIVATE-CANARY"))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(response).doesNotContain("PRIVATE-CANARY", "parseError", "java.lang");
        assertThat(response.length()).isLessThan(1_000);
    }

    @Test
    @WithMockUser
    void beanValidationFailureCannotEchoAnUnboundedClientValue() throws Exception {
        var body = json.createObjectNode().put("type", "TRUE_FALSE").put("difficulty", "EASY")
                .put("questionText", "PRIVATE-CANARY".repeat(2_000));
        body.putObject("content").put("answer", true);
        var response = mvc.perform(post("/api/v1/questions").with(csrf())
                        .contentType("application/json").content(json.writeValueAsBytes(body)))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(response).doesNotContain("PRIVATE-CANARY");
        assertThat(response.length()).isLessThan(1_000);
        org.mockito.Mockito.verifyNoInteractions(questions);
    }

    @Test
    @WithMockUser
    void batchValidationErrorsKeepBoundedFieldDiagnostics() throws Exception {
        var body = json.createObjectNode();
        var answers = body.putArray("answers");
        for (int i = 0; i < 40; i++) answers.addObject();
        var response = mvc.perform(post("/api/v1/attempts/{id}/answers/batch", java.util.UUID.randomUUID())
                        .with(csrf()).contentType("application/json").content(json.writeValueAsBytes(body)))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        var problem = json.readTree(response);
        assertThat(problem.path("fieldErrors")).hasSize(16);
        assertThat(problem.path("errorsTruncated").booleanValue()).isTrue();
        assertThat(problem.path("fieldErrors").get(0).path("field").asText()).startsWith("answers[");
        assertThat(response.length()).isLessThan(6_000);
        org.mockito.Mockito.verifyNoInteractions(attempts);
    }

}
