package uk.gegc.quizmaker.features.attempt.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.webmvc.core.configuration.MultipleOpenApiSupportConfiguration;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.cors.CorsConfigurationSource;
import uk.gegc.quizmaker.features.attempt.application.OfflineFinalReplayService;
import uk.gegc.quizmaker.features.attempt.application.OfflineFinalReplayService.*;
import uk.gegc.quizmaker.features.attempt.application.impl.OfflineFinalReplayServiceImpl;
import uk.gegc.quizmaker.features.attempt.config.OfflineFinalReplayProperties;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands.Type;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.Execution;
import uk.gegc.quizmaker.features.auth.application.AuthSessionMetricsService;
import uk.gegc.quizmaker.features.auth.application.AuthSessionService;
import uk.gegc.quizmaker.features.auth.infra.security.*;
import uk.gegc.quizmaker.shared.api.docs.ApiDiscoveryController;
import uk.gegc.quizmaker.shared.api.docs.ApiDocumentationService;
import uk.gegc.quizmaker.shared.config.OpenApiConfig;
import uk.gegc.quizmaker.shared.config.OpenApiGroupConfig;
import uk.gegc.quizmaker.shared.config.SecurityConfig;
import uk.gegc.quizmaker.shared.exception.RateLimitExceededException;
import uk.gegc.quizmaker.shared.util.TrustedProxyUtil;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = {OfflineFinalReplayController.class, ApiDiscoveryController.class})
@TestPropertySource(properties = OfflineFinalReplayProperties.ENABLED + "=true")
@Import({SecurityConfig.class, OfflineFinalReplayErrorHandler.class, OpenApiConfig.class, OpenApiGroupConfig.class,
        ApiDocumentationService.class, SpringDocConfiguration.class, SpringDocWebMvcConfiguration.class,
        MultipleOpenApiSupportConfiguration.class, OfflinePackageDownloadOpenApiContractTest.DocConfig.class})
class OfflineFinalReplayOpenApiContractTest {
    private static final String PATH = OfflineFinalReplayController.PATH;
    private static final UUID ATTEMPT = UUID.randomUUID();
    private static final UUID PACKAGE = UUID.randomUUID();
    private static final UUID ANSWER = UUID.randomUUID();
    private static final UUID SUBMIT = UUID.randomUUID();
    private static final String QUEUE = """
            {"version":1,"commands":[{"version":1,"sequence":1,"commandId":"%s","type":"SUBMIT_ANSWER",
            "formItemId":"%s","expectedStateVersion":1,"response":{"type":"TRUE_FALSE","answer":true}},
            {"version":1,"sequence":2,"commandId":"%s","type":"SUBMIT_ATTEMPT","expectedStateVersion":2,"completionConfirmed":true}]}
            """.formatted(ANSWER, UUID.randomUUID(), SUBMIT);

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean OfflineFinalReplayService replay;
    @MockitoBean AuthSessionService sessions;
    @MockitoBean AuthSessionMetricsService authMetrics;
    @MockitoBean(name = "corsConfigurationSource") CorsConfigurationSource cors;
    @MockitoBean TrustedProxyUtil proxy;
    @MockitoBean CustomOAuth2UserService oauthUsers;
    @MockitoBean OAuth2AuthenticationSuccessHandler oauthSuccess;
    @MockitoBean OAuth2AuthenticationFailureHandler oauthFailure;
    @MockitoBean OAuth2LoginAuthorizationRequestResolver oauthResolver;
    @MockitoBean OAuth2AuthorizationRequestContextRepository oauthRequests;

    @Test void anonymousCannotReachReplay() throws Exception {
        mvc.perform(post(PATH, ATTEMPT, PACKAGE).contentType("application/json").content(QUEUE))
                .andExpect(status().isUnauthorized()).andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        verifyNoInteractions(replay);
    }

    @Test @WithMockUser void rejectsOversizedAndMalformedQueuesAndExtraFieldsOnSubmit() throws Exception {
        when(replay.replay(any())).thenAnswer(invocation -> {
            invocation.<Request>getArgument(0).readBatch().get();
            throw new AssertionError("Invalid body reached command processing");
        });
        expectStatus(QUEUE.replace("\"sequence\":1", "\"sequence\":1,\"sequence\":2"), 400);
        expectStatus(QUEUE.replace("\"completionConfirmed\":true", "\"completionConfirmed\":true,\"answers\":[]"), 400);
        expectStatus(QUEUE.replace("\"completionConfirmed\":true", "\"completionConfirmed\":\"true\""), 400);
        expectStatus(QUEUE.replace("SUBMIT_ATTEMPT", "SAVE_DRAFT"), 422);
        expectStatus(QUEUE.replace("\"version\":1", "\"version\":2"), 422);
        expectStatus(" ".repeat(5 * 1024 * 1024 + 1), 413);
    }

    @Test @WithMockUser void returnsTypedReceiptsAndOnlyAuthorizedProgress() throws Exception {
        var receipts = List.of(new Receipt(1, ANSWER, Type.SUBMIT_ANSWER, UUID.randomUUID(), 2, false),
                new Receipt(2, SUBMIT, Type.SUBMIT_ATTEMPT, UUID.randomUUID(), 3, false));
        var stopped = new Result(receipts.subList(0, 1), new Progress(2, 2, Execution.IN_PROGRESS));
        when(replay.replay(any())).thenAnswer(invocation -> {
            var request = invocation.<Request>getArgument(0);
            assertThat(request.readBatch().get().commands()).extracting(Command::commandId).containsExactly(ANSWER, SUBMIT);
            return new Result(receipts, new Progress(3, 3, Execution.SUBMITTED));
        }).thenThrow(new Failure(Reason.STALE, stopped)).thenThrow(new Failure(Reason.UNAVAILABLE))
                .thenThrow(new Failure(Reason.EXPIRED)).thenThrow(new RateLimitExceededException("test limit", 13));
        var post = post(PATH, ATTEMPT, PACKAGE).contentType("application/json").content(QUEUE);
        mvc.perform(post).andExpect(status().isOk()).andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.receipts[0].acceptedResponseId").value(receipts.get(0).resultId().toString()))
                .andExpect(jsonPath("$.receipts[1].submissionId").value(receipts.get(1).resultId().toString()))
                .andExpect(jsonPath("$.cursor.execution").value("SUBMITTED")).andExpect(jsonPath("$.receipts[0].response").doesNotExist());
        mvc.perform(post).andExpect(status().isConflict()).andExpect(jsonPath("$.progress.cursor.nextSequence").value(2));
        mvc.perform(post).andExpect(status().isNotFound()).andExpect(jsonPath("$.progress").doesNotExist());
        mvc.perform(post).andExpect(status().isGone()).andExpect(jsonPath("$.progress").doesNotExist());
        mvc.perform(post).andExpect(status().isTooManyRequests()).andExpect(header().string("Retry-After", "13"));
    }

    @Test @WithMockUser void documentsOneGroupAndAnExecutableExample() throws Exception {
        var offline = getJson("/v3/api-docs/offline");
        var operation = offline.path("paths").path(PATH).path("post");
        assertThat(offline.path("paths").has(OfflineDraftReplayController.PATH)).isFalse();
        assertThat(operation.path("operationId").asText()).isEqualTo("replayOfflineResponsesAndSubmit");
        assertThat(operation.at("/security/0").has("bearerAuth")).isTrue();
        assertThat(operation.at("/requestBody/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/OfflineFinalReplayRequest");
        assertThat(offline.at("/components/schemas/OfflineFinalCommand/oneOf")).hasSize(2);
        assertThat(offline.at("/components/schemas/OfflineFinalReceipt/oneOf")).hasSize(2);
        assertThat(offline.at("/components/schemas/OfflineSubmitAttempt/properties").has("response")).isFalse();
        for (String code : List.of("400", "401", "404", "409", "410", "413", "422", "429", "503")) {
            assertThat(operation.at("/responses/" + code + "/content/application~1problem+json/schema/$ref").asText())
                    .isEqualTo("#/components/schemas/OfflineFinalReplayProblem");
        }
        assertThat(operation.at("/responses/429/headers/Retry-After/schema/type").asText()).isEqualTo("integer");
        assertThat(getJson("/v3/api-docs/attempts-v2").path("paths").has(PATH)).isFalse();
        assertThat(getJson("/api/v1/api-summary").path("groups").findValuesAsText("specUrl")).contains("/v3/api-docs/offline");
        var example = operation.at("/requestBody/content/application~1json/example");
        assertThat(example.isObject()).isTrue();
        var requestSchema = operation.at("/requestBody/content/application~1json/schema");
        assertThat(AttemptOpenApiSchema.matches(offline, requestSchema, example)).isTrue();
        when(replay.replay(any())).thenAnswer(invocation -> {
            assertThat(invocation.<Request>getArgument(0).readBatch().get().commands()).extracting(Command::type)
                    .containsExactly(Type.SUBMIT_ANSWER, Type.SUBMIT_ATTEMPT);
            return new Result(List.of(), new Progress(3, 2, Execution.SUBMITTED));
        });
        expectStatus(example.toString(), 200);
    }

    @Test @WithMockUser void commandSchemasAreClosedConcreteObjectsAndRejectInvalidQueues() throws Exception {
        var offline = getJson("/v3/api-docs/offline");
        var requestSchema = offline.path("paths").path(PATH).at("/post/requestBody/content/application~1json/schema");
        for (String name : List.of("OfflineAcceptResponse", "OfflineSubmitAttempt")) {
            var command = offline.path("components").path("schemas").path(name);
            assertThat(command.path("type").asText()).isEqualTo("object");
            assertThat(command.has("allOf")).isFalse();
            assertThat(command.path("additionalProperties").isBoolean()).isTrue();
            assertThat(command.path("additionalProperties").asBoolean()).isFalse();
            assertThat(command.path("properties").has("commandId")).isTrue();
            assertThat(command.path("properties").has("sequence")).isTrue();
        }
        var request = (ObjectNode) json.readTree(QUEUE);
        assertThat(AttemptOpenApiSchema.matches(offline, requestSchema, request)).isTrue();
        ((ObjectNode) request.at("/commands/1")).set("response", request.at("/commands/0/response"));
        assertThat(AttemptOpenApiSchema.matches(offline, requestSchema, request)).isFalse();
        ((ObjectNode) request.at("/commands/1")).remove("response");
        ((ObjectNode) request.at("/commands/0")).put("sequence", 0);
        assertThat(AttemptOpenApiSchema.matches(offline, requestSchema, request)).isFalse();
        request.putArray("commands");
        assertThat(AttemptOpenApiSchema.matches(offline, requestSchema, request)).isFalse();
    }

    @Test @WithMockUser void groupedAndFullSchemasRejectUnknownResponseFieldsExactlyLikeHttp() throws Exception {
        var specs = List.of(getJson("/v3/api-docs/offline"), getJson("/v3/api-docs"));
        when(replay.replay(any())).thenAnswer(invocation -> {
            invocation.<Request>getArgument(0).readBatch().get();
            return new Result(List.of(), new Progress(3, 3, Execution.SUBMITTED));
        });
        var option = "00000000-0000-0000-0000-000000000010";
        var right = "00000000-0000-0000-0000-000000000011";
        var responses = List.of(
                """
                {"type":"TRUE_FALSE","answer":true}
                """,
                """
                {"type":"MCQ_SINGLE","selectedOptionId":"%s"}
                """.formatted(option),
                """
                {"type":"MCQ_MULTI","selectedOptionIds":["%s"]}
                """.formatted(option),
                """
                {"type":"OPEN","answer":"Paris"}
                """,
                """
                {"type":"ORDERING","orderedItemIds":["%s"]}
                """.formatted(option),
                """
                {"type":"COMPLIANCE","selectedStatementIds":["%s"]}
                """.formatted(option),
                """
                {"type":"FILL_GAP","answers":[{"gapId":1,"answer":"Paris"}]}
                """,
                """
                {"type":"MATCHING","matches":[{"leftId":"%s","rightId":"%s"}]}
                """.formatted(option, right));

        for (String payload : responses) {
            var response = json.readTree(payload);
            var type = response.path("type").asText();
            var request = (ObjectNode) json.readTree(QUEUE);
            ((ObjectNode) request.at("/commands/0")).set("response", response);
            expectStatus(request.toString(), 200);
            for (var spec : specs) {
                assertThat(AttemptOpenApiSchema.matches(spec, finalReplayRequestSchema(spec), request))
                        .as("%s valid response", type).isTrue();
            }
            rejectAdditionalResponseField(specs, request, "/commands/0/response", type);
            if (response.has("answers")) rejectAdditionalResponseField(specs, request, "/commands/0/response/answers/0", type);
            if (response.has("matches")) rejectAdditionalResponseField(specs, request, "/commands/0/response/matches/0", type);
        }
    }

    private void rejectAdditionalResponseField(List<JsonNode> specs, ObjectNode request, String path, String type) throws Exception {
        var invalid = request.deepCopy();
        ((ObjectNode) invalid.at(path)).put("clientNote", "local only");
        expectStatus(invalid.toString(), 400);
        for (var spec : specs) {
            assertThat(AttemptOpenApiSchema.matches(spec, finalReplayRequestSchema(spec), invalid))
                    .as("%s unknown field at %s", type, path).isFalse();
        }
    }

    private static JsonNode finalReplayRequestSchema(JsonNode spec) {
        return spec.path("paths").path(PATH).at("/post/requestBody/content/application~1json/schema");
    }

    @Test void staysOffByDefault() {
        new ApplicationContextRunner().withUserConfiguration(OfflineFinalReplayController.class, OfflineFinalReplayServiceImpl.class,
                        OpenApiGroupConfig.class, ApiDocumentationService.class)
                .run(context -> assertThat(context).doesNotHaveBean(OfflineFinalReplayController.class)
                        .doesNotHaveBean(OfflineFinalReplayService.class).doesNotHaveBean(OfflineFinalReplayProperties.class)
                        .doesNotHaveBean("offlinePracticeGroup"));
    }

    private JsonNode getJson(String path) throws Exception {
        return json.readTree(mvc.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }

    private void expectStatus(String body, int status) throws Exception {
        mvc.perform(post(PATH, ATTEMPT, PACKAGE).contentType("application/json").content(body)).andExpect(status().is(status));
    }
}
