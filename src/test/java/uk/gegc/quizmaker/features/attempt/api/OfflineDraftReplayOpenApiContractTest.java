package uk.gegc.quizmaker.features.attempt.api;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import uk.gegc.quizmaker.features.attempt.application.OfflineDraftReplayService;
import uk.gegc.quizmaker.features.attempt.application.OfflineDraftReplayService.*;
import uk.gegc.quizmaker.features.attempt.application.impl.OfflineDraftReplayServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineReplayContract.Cursor;
import uk.gegc.quizmaker.features.attempt.config.OfflineDraftReplayProperties;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraft.Status;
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

@WebMvcTest(controllers = {OfflineDraftReplayController.class, ApiDiscoveryController.class})
@TestPropertySource(properties = OfflineDraftReplayProperties.ENABLED + "=true")
@Import({SecurityConfig.class, OfflineDraftReplayErrorHandler.class, OpenApiConfig.class, OpenApiGroupConfig.class,
        ApiDocumentationService.class, SpringDocConfiguration.class, SpringDocWebMvcConfiguration.class,
        MultipleOpenApiSupportConfiguration.class, OfflinePackageDownloadOpenApiContractTest.DocConfig.class})
class OfflineDraftReplayOpenApiContractTest {
    private static final String PATH = OfflineDraftReplayController.PATH;
    private static final UUID ATTEMPT = UUID.randomUUID();
    private static final UUID PACKAGE = UUID.randomUUID();
    private static final UUID COMMAND = UUID.randomUUID();
    private static final UUID ITEM = UUID.randomUUID();
    private static final String SAVE = """
            {"version":1,"commands":[{"version":1,"sequence":1,"commandId":"%s","type":"SAVE_DRAFT",
            "formItemId":"%s","expectedStateVersion":1,"expectedDraftVersion":0,
            "response":{"type":"TRUE_FALSE","answer":true}}]}
            """.formatted(COMMAND, ITEM);

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean OfflineDraftReplayService replay;
    @MockitoBean AuthSessionService sessions;
    @MockitoBean AuthSessionMetricsService authMetrics;
    @MockitoBean(name = "corsConfigurationSource") CorsConfigurationSource cors;
    @MockitoBean TrustedProxyUtil proxy;
    @MockitoBean CustomOAuth2UserService oauthUsers;
    @MockitoBean OAuth2AuthenticationSuccessHandler oauthSuccess;
    @MockitoBean OAuth2AuthenticationFailureHandler oauthFailure;
    @MockitoBean OAuth2LoginAuthorizationRequestResolver oauthResolver;
    @MockitoBean OAuth2AuthorizationRequestContextRepository oauthRequests;

    @Test void requiresAuthenticationBeforeReplay() throws Exception {
        mvc.perform(post(PATH, ATTEMPT, PACKAGE).contentType("application/json").content(SAVE))
                .andExpect(status().isUnauthorized()).andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        verifyNoInteractions(replay);
    }

    @Test @WithMockUser void boundsAndValidatesTheWholeRequestBeforeTheService() throws Exception {
        when(replay.replay(any())).thenAnswer(invocation -> {
            invocation.<Request>getArgument(0).readBatch().get();
            throw new AssertionError("Invalid body reached command processing");
        });
        String unsupported = SAVE.replace("SAVE_DRAFT", "SUBMIT_ATTEMPT");
        String duplicate = SAVE.replace("\"sequence\":1", "\"sequence\":1,\"sequence\":2");
        String coerced = SAVE.replace("\"type\":\"TRUE_FALSE\",\"answer\":true", "\"type\":\"OPEN\",\"answer\":3");
        mvc.perform(post(PATH, ATTEMPT, PACKAGE).contentType("application/json").content(unsupported))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(post(PATH, ATTEMPT, PACKAGE).contentType("application/json").content(duplicate))
                .andExpect(status().isBadRequest());
        mvc.perform(post(PATH, ATTEMPT, PACKAGE).contentType("application/json").content(coerced))
                .andExpect(status().isBadRequest());
        mvc.perform(post(PATH, ATTEMPT, PACKAGE).contentType("application/json").content(" ".repeat(5 * 1024 * 1024 + 1)))
                .andExpect(status().isPayloadTooLarge());
    }

    @Test @WithMockUser void exposesOnlyReceiptsAndAuthorizedProgress() throws Exception {
        var confirmed = new Result(List.of(new Receipt(1, COMMAND, ITEM, 1, 1, Status.PRESENT, false)), new Cursor(2, 1));
        when(replay.replay(any())).thenAnswer(invocation -> {
            var request = invocation.<Request>getArgument(0);
            assertThat(request.readBatch().get().commands()).singleElement()
                    .satisfies(command -> assertThat(command.commandId()).isEqualTo(COMMAND));
            return confirmed;
        }).thenThrow(new Failure(Reason.CONFLICT, confirmed))
                .thenThrow(new Failure(Reason.EXPIRED)).thenThrow(new RateLimitExceededException("internal", 13));
        var post = post(PATH, ATTEMPT, PACKAGE).contentType("application/json").content(SAVE);
        mvc.perform(post).andExpect(status().isOk()).andExpect(jsonPath("$.receipts[0].draftVersion").value(1))
                .andExpect(jsonPath("$.receipts[0].response").doesNotExist());
        mvc.perform(post).andExpect(status().isConflict()).andExpect(jsonPath("$.progress.cursor.nextSequence").value(2))
                .andExpect(jsonPath("$.progress.receipts[0].commandId").value(COMMAND.toString()));
        mvc.perform(post).andExpect(status().isGone()).andExpect(jsonPath("$.progress").doesNotExist());
        mvc.perform(post).andExpect(status().isTooManyRequests()).andExpect(header().string("Retry-After", "13"));
    }

    @Test @WithMockUser void documentsOneGroupAndAnExecutableRequestExample() throws Exception {
        var offline = json.readTree(mvc.perform(get("/v3/api-docs/offline")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray());
        var operation = offline.path("paths").path(PATH).path("post");
        assertThat(operation.path("operationId").asText()).isEqualTo("replayOfflineDrafts");
        assertThat(operation.at("/security/0").has("bearerAuth")).isTrue();
        assertThat(operation.at("/requestBody/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/OfflineDraftReplayRequest");
        assertThat(offline.at("/components/schemas/OfflineDraftCommand/oneOf")).hasSize(2);
        for (String code : List.of("400", "401", "404", "409", "410", "413", "422", "429", "503")) {
            assertThat(operation.at("/responses/" + code + "/content/application~1problem+json/schema/$ref").asText())
                    .isEqualTo("#/components/schemas/OfflineDraftReplayProblem");
        }
        assertThat(operation.at("/responses/413/description").asText())
                .contains("5 MiB of JSON", "500 commands", "32 KiB of UTF-8 per text value");
        assertThat(operation.at("/responses/422/description").asText())
                .contains("Within the replay envelope limits", "10,000 Unicode code points per OPEN answer or FILL_GAP entry",
                        "65,536 UTF-8 bytes per response");
        var example = operation.at("/requestBody/content/application~1json/example");
        assertThat(example.isObject()).isTrue();
        when(replay.replay(any())).thenAnswer(invocation -> {
            assertThat(invocation.<Request>getArgument(0).readBatch().get().commands()).hasSize(1);
            return new Result(List.of(new Receipt(1, COMMAND, ITEM, 1, 1, Status.PRESENT, false)), new Cursor(2, 1));
        });
        mvc.perform(post(PATH, ATTEMPT, PACKAGE).contentType("application/json").content(example.toString()))
                .andExpect(status().isOk());
        var ordinary = json.readTree(mvc.perform(get("/v3/api-docs/attempts-v2")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray());
        assertThat(ordinary.path("paths").has(PATH)).isFalse();
        var summary = json.readTree(mvc.perform(get("/api/v1/api-summary")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray());
        assertThat(summary.path("groups").findValuesAsText("specUrl")).contains("/v3/api-docs/offline");
    }

    @Test void isOffWithoutExplicitConfiguration() {
        new ApplicationContextRunner().withUserConfiguration(OfflineDraftReplayController.class, OfflineDraftReplayServiceImpl.class)
                .run(context -> assertThat(context).doesNotHaveBean(OfflineDraftReplayController.class)
                        .doesNotHaveBean(OfflineDraftReplayService.class).doesNotHaveBean(OfflineDraftReplayProperties.class));
    }
}
