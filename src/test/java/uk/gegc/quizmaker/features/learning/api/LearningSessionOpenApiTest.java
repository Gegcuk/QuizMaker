package uk.gegc.quizmaker.features.learning.api;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import uk.gegc.quizmaker.features.learning.application.LearningStudyService;
import uk.gegc.quizmaker.features.learning.domain.model.LearningSessionException;
import uk.gegc.quizmaker.shared.exception.RateLimitExceededException;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;
import uk.gegc.quizmaker.shared.api.problem.ErrorTypes;
import uk.gegc.quizmaker.shared.api.docs.ApiDiscoveryController;
import uk.gegc.quizmaker.shared.api.docs.ApiDocumentationService;
import uk.gegc.quizmaker.shared.config.OpenApiConfig;
import uk.gegc.quizmaker.shared.config.OpenApiGroupConfig;
import uk.gegc.quizmaker.shared.config.SecurityConfig;
import uk.gegc.quizmaker.features.auth.application.AuthSessionService;
import uk.gegc.quizmaker.features.auth.application.AuthSessionMetricsService;
import uk.gegc.quizmaker.features.auth.infra.security.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = {LearningSessionController.class, ApiDiscoveryController.class})
@TestPropertySource(properties = {"quizmaker.learning.sessions-enabled=true"})
@Import({SecurityConfig.class, LearningSessionErrorHandler.class, LearningResponseJsonConfig.class, OpenApiConfig.class, OpenApiGroupConfig.class, ApiDocumentationService.class,
        SpringDocConfiguration.class, SpringDocWebMvcConfiguration.class, MultipleOpenApiSupportConfiguration.class,
        LearningSessionOpenApiTest.DocConfig.class})
class LearningSessionOpenApiTest {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SpringDocConfigProperties.class)
    static class DocConfig { }
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired List<org.springdoc.core.models.GroupedOpenApi> groups;
    @MockitoBean LearningStudyService study;
    @MockitoBean AuthSessionService authSessions;
    @MockitoBean AuthSessionMetricsService authMetrics;
    @MockitoBean(name = "corsConfigurationSource") org.springframework.web.cors.CorsConfigurationSource cors;
    @MockitoBean uk.gegc.quizmaker.shared.util.TrustedProxyUtil proxy;
    @MockitoBean CustomOAuth2UserService oauthUsers;
    @MockitoBean OAuth2AuthenticationSuccessHandler oauthSuccess;
    @MockitoBean OAuth2AuthenticationFailureHandler oauthFailure;
    @MockitoBean OAuth2LoginAuthorizationRequestResolver oauthResolver;
    @MockitoBean OAuth2AuthorizationRequestContextRepository oauthRequests;

    private static final String ROOT = "/api/v1/learning";
    private static final String START = """
            {"commandId":"00000000-0000-4000-8000-000000000001","source":{"kind":"QUIZ_REVISION",
             "quizId":"00000000-0000-4000-8000-000000000002","quizRevisionId":"00000000-0000-4000-8000-000000000003",
             "revisionSchemaVersion":1},"configuration":{"strategy":"fsrs/v1","version":1},"limit":3}
            """;
    private static final String RESPOND = """
            {"commandId":"00000000-0000-4000-8000-000000000001","expectedSessionVersion":1,
             "sourceItemId":"00000000-0000-4000-8000-000000000002","rating":"GOOD",
             "response":{"type":"TRUE_FALSE","answer":true}}
            """;

    @Test void allLearningOperationsRequireAuthentication() throws Exception {
        mvc.perform(get(ROOT + "/sessions/" + UUID.randomUUID())).andExpect(status().isUnauthorized());
        for (var path : List.of("/sessions", "/enrollments")) {
            mvc.perform(post(ROOT + path).contentType("application/json").content(START)).andExpect(status().isUnauthorized());
        }
        mvc.perform(post(ROOT + "/sessions/" + UUID.randomUUID() + "/responses")
                .contentType("application/json").content(RESPOND)).andExpect(status().isUnauthorized());
        verifyNoInteractions(study);
    }

    @Test @WithMockUser void responseParsingRejectsAmbiguousOrCoercedInputBeforeService() throws Exception {
        String path = ROOT + "/sessions/" + UUID.randomUUID() + "/responses";
        for (String malformed : List.of(RESPOND.replace("true", "\"true\""),
                RESPOND.replace("true", "true,\"answer\":false"),
                RESPOND.replace("\"rating\":\"GOOD\"", "\"rating\":\"CONFIDENT\""),
                RESPOND.replace("\"rating\":\"GOOD\"", "\"rating\":2"),
                RESPOND.replace("\"rating\":\"GOOD\"", "\"rating\":\"2\""),
                RESPOND.replace("\"expectedSessionVersion\":1", "\"expectedSessionVersion\":\"1\""))) {
            mvc.perform(post(path).contentType("application/json").content(malformed))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
        }
        verifyNoInteractions(study);
    }

    @Test void startRejectsAnUnknownSelectorWithOnlyLearningJsonConfiguration() throws Exception {
        when(study.start(any())).thenThrow(new RateLimitExceededException("Command reached the service", 2));
        var misspelled = START.replace("\"limit\":3",
                "\"limit\":3,\"historySeletion\":{\"mode\":\"INCORRECT_ONLY\"}");
        var learningMvc = learningMvcWithPermissiveBaseline();

        learningMvc.perform(post(ROOT + "/sessions")
                        .contentType("application/json").content(misspelled))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(ErrorTypes.INVALID_ARGUMENT.toString()));
        verifyNoInteractions(study);
        learningMvc.perform(post(ROOT + "/sessions").contentType("application/json").content(START))
                .andExpect(status().isTooManyRequests());
    }

    @Test void responseRejectsTrailingContentWithOnlyLearningJsonConfiguration() throws Exception {
        when(study.respond(any())).thenThrow(new RateLimitExceededException("Command reached the service", 2));
        var learningMvc = learningMvcWithPermissiveBaseline();
        var path = ROOT + "/sessions/" + UUID.randomUUID() + "/responses";
        for (String trailing : List.of(" {", " {}")) {
            learningMvc.perform(post(path).contentType("application/json").content(RESPOND + trailing))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.type").value(ErrorTypes.INVALID_ARGUMENT.toString()));
        }
        verifyNoInteractions(study);
        learningMvc.perform(post(path).contentType("application/json").content(RESPOND))
                .andExpect(status().isTooManyRequests());
    }

    private MockMvc learningMvcWithPermissiveBaseline() {
        var baseline = json.copy().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        var converters = new ArrayList<HttpMessageConverter<?>>();
        converters.add(new MappingJackson2HttpMessageConverter(baseline));
        new LearningResponseJsonConfig(json).extendMessageConverters(converters);
        return MockMvcBuilders.standaloneSetup(new LearningSessionController(study, baseline))
                .setControllerAdvice(new LearningSessionErrorHandler())
                .setMessageConverters(converters.toArray(HttpMessageConverter<?>[]::new)).build();
    }

    @Test @WithMockUser void startRejectsNumericModeBeforeService() throws Exception {
        for (String ordinal : List.of("0", "\"0\"")) {
            String start = START.replace("\"limit\":3", """
                    "limit":1,"selection":{"mode":%s,"questionRevisionId":"00000000-0000-4000-8000-000000000004"}
                    """.formatted(ordinal));
            mvc.perform(post(ROOT + "/sessions").contentType("application/json").content(start))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
        }
        verifyNoInteractions(study);
    }

    @Test @WithMockUser void historySelectionRejectsAmbiguousInputsBeforeService() throws Exception {
        for (String malformed : List.of("{\"mode\":0}", "{\"mode\":\"DUE\"}", "{}",
                "{\"mode\":\"UNSEEN_ONLY\",\"mode\":\"INCORRECT_ONLY\"}",
                "{\"mode\":\"UNSEEN_ONLY\",\"questionRevisionId\":\"unused\"}")) {
            var request = START.replace("\"limit\":3", "\"limit\":3,\"historySelection\":" + malformed);
            mvc.perform(post(ROOT + "/sessions").contentType("application/json").content(request))
                    .andExpect(status().isBadRequest());
        }
        var both = START.replace("\"limit\":3", """
                "limit":1,"historySelection":{"mode":"UNSEEN_ONLY"},
                "selection":{"mode":"PRACTICE","questionRevisionId":"00000000-0000-4000-8000-000000000004"}
                """);
        mvc.perform(post(ROOT + "/sessions").contentType("application/json").content(both))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(study);
    }

    @Test void serializingAnOlderStartRequestOmitsTheNewSelector() throws Exception {
        var existing = json.readValue(START, LearningSessionApi.StartRequest.class);
        var olderStart = new LearningSessionApi.StartRequest(existing.commandId(), existing.source(),
                existing.configuration(), existing.limit(), existing.selection());
        assertThat(json.readTree(json.writeValueAsBytes(olderStart)).has("historySelection")).isFalse();
    }

    @Test @WithMockUser void responseRateDenialReturnsRetryAfter() throws Exception {
        when(study.respond(any())).thenThrow(new RateLimitExceededException("Learning command rate exceeded", 2));
        mvc.perform(post(ROOT + "/sessions/" + UUID.randomUUID() + "/responses")
                .contentType("application/json").content(RESPOND))
                .andExpect(status().isTooManyRequests()).andExpect(header().string("Retry-After", "2"))
                .andExpect(jsonPath("$.status").value(429));
    }

    @Test @WithMockUser void unknownStrategyAndInvalidSourceNeverReachTheService() throws Exception {
        mvc.perform(post(ROOT + "/sessions").contentType("application/json").content(START.replace("fsrs/v1","unknown")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.status").value(422));
        mvc.perform(post(ROOT + "/sessions").contentType("application/json").content(START.replace("QUIZ_REVISION","UNKNOWN")))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(study);
    }

    @Test @WithMockUser void rateAndUnavailableSourceHaveDistinctSanitizedContracts() throws Exception {
        when(study.start(any())).thenThrow(new RateLimitExceededException("Learning command rate exceeded", 2));
        mvc.perform(post(ROOT + "/sessions").contentType("application/json").content(START))
                .andExpect(status().isTooManyRequests()).andExpect(header().string("Retry-After","2"))
                .andExpect(jsonPath("$.status").value(429));
        when(study.resume(any())).thenThrow(new LearningSessionException(LearningSessionException.Reason.SOURCE_UNAVAILABLE));
        mvc.perform(get(ROOT + "/sessions/" + UUID.randomUUID())).andExpect(status().isNotFound())
                .andExpect(header().string("Cache-Control","no-store")).andExpect(jsonPath("$.status").value(404));
    }

    @Test @WithMockUser void lockWaitAndChangedCommandHaveDistinctConflictTypes() throws Exception {
        var lockWait = DatabaseConflictException.from(new java.sql.SQLException("synthetic lock wait", "HY000", 1205)).orElseThrow();
        when(study.start(any())).thenThrow(lockWait, new LearningSessionException(LearningSessionException.Reason.CONFLICT));
        var request = post(ROOT + "/sessions").contentType("application/json").content(START);
        mvc.perform(request).andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value(ErrorTypes.DATA_CONFLICT.toString()))
                .andExpect(jsonPath("$.detail").value("A concurrent operation is in progress. Retry the original request."));
        mvc.perform(request).andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value(ErrorTypes.IDEMPOTENCY_CONFLICT.toString()));
    }

    @Test @WithMockUser void learningOperationsHaveOneDiscoverableGroupAndTypedExamples() throws Exception {
        var spec = json.readTree(mvc.perform(get("/v3/api-docs/learning")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        var summary = json.readTree(mvc.perform(get("/api/v1/api-summary")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(summary.path("groups").findValuesAsText("specUrl")).containsOnlyOnce("/v3/api-docs/learning");
        var paths = spec.path("paths");
        assertThat(paths.size()).isEqualTo(4);
        var schemas = spec.at("/components/schemas");
        assertThat(schemas.path("LearningSessionSource").path("oneOf").findValuesAsText("$ref"))
                .anyMatch(ref -> ref.endsWith("/LearningQuizSource")).anyMatch(ref -> ref.endsWith("/LearningNestedSetSource"));
        var nestedSource = schemas.path("LearningNestedSetSource");
        assertThat(nestedSource.findValuesAsText("$ref")).noneMatch(ref -> ref.endsWith("/LearningSessionSource"));
        assertThat(nestedSource.at("/properties/version/minimum").intValue()).isEqualTo(1);
        assertThat(nestedSource.at("/properties/version/maximum").intValue()).isEqualTo(1);
        var nestedExample = paths.path(ROOT + "/sessions").at("/post/requestBody/content/application~1json/examples/NestedSet/value");
        assertThat(json.treeToValue(nestedExample, LearningSessionApi.StartRequest.class).source())
                .isInstanceOf(LearningSessionApi.SetSourceRef.class);
        assertThat(json.convertValue(schemas.at("/LearningSessionView/properties/status/enum"), String[].class))
                .containsExactly("ACTIVE", "COMPLETED", "SUPERSEDED");
        assertThat(json.convertValue(schemas.at("/LearningExplicitSelection/properties/mode/enum"), String[].class))
                .containsExactly("EARLY", "PRACTICE");
        assertThat(schemas.at("/StartLearningSessionRequest/properties/historySelection/$ref").asText())
                .endsWith("/LearningHistorySelection");
        assertThat(json.convertValue(schemas.at("/LearningHistorySelection/properties/mode/enum"), String[].class))
                .containsExactly("INCORRECT_ONLY", "UNSEEN_ONLY");
        for (String mode : List.of("Mistakes", "Unanswered")) {
            var example = paths.path(ROOT + "/sessions").at("/post/requestBody/content/application~1json/examples/" + mode + "/value");
            var start = json.treeToValue(example, LearningSessionApi.StartRequest.class);
            assertThat(start.domain().historySelection().name()).isEqualTo(mode.equals("Mistakes") ? "INCORRECT_ONLY" : "UNSEEN_ONLY");
        }
        var full = json.readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        var matcher = new org.springframework.util.AntPathMatcher();
        for (String path : List.of(ROOT+"/enrollments",ROOT+"/sessions",ROOT+"/sessions/{sessionId}",ROOT+"/sessions/{sessionId}/responses")) {
            String method = path.endsWith("}") ? "get" : "post";
            var operation = paths.path(path).path(method);
            var fullOperation = full.path("paths").path(path).path(method);
            assertThat(fullOperation.isObject()).isTrue();
            assertThat(operation.path("security").findValue("bearerAuth")).isNotNull();
            assertThat(groups.stream().filter(g -> g.getPathsToMatch().stream().anyMatch(p -> matcher.match(p,path)))
                    .map(org.springdoc.core.models.GroupedOpenApi::getGroup)).containsExactly("learning");
            var errorStatuses = new ArrayList<>(List.of("400", "401", "404", "409", "422", "500", "503"));
            if (method.equals("post")) errorStatuses.add("429");
            for (String status : errorStatuses) {
                String content = "/responses/" + status + "/content";
                for (JsonNode definition : List.of(operation, fullOperation)) {
                    assertThat(definition.at(content + "/application~1problem+json/schema/$ref").asText())
                            .as("%s %s response %s", method, path, status)
                            .isEqualTo("#/components/schemas/ProblemDetail");
                    assertThat(definition.at(content).has("application/json")).isFalse();
                }
            }
            String expected = path.endsWith("enrollments") ? "EnrollLearningItemsResponse"
                    : path.endsWith("responses") ? "LearningResponseAcknowledgement" : "LearningSessionView";
            assertThat(operation.path("responses").path("200").findValuesAsText("$ref")).anyMatch(s -> s.endsWith("/"+expected));
            if (!path.endsWith("}")) {
                var body = operation.at("/requestBody/content/application~1json");
                assertThat(body.path("schema").path("$ref").asText()).startsWith("#/components/schemas/");
                JsonNode example = body.path("example");
                if (example.isMissingNode()) example = body.path("examples").findValue("value");
                assertThat(example).isNotNull();
                if (path.endsWith("responses")) {
                    var sample = json.treeToValue(example, LearningSessionApi.RespondRequest.class);
                    assertThat(sample.expectedSessionVersion()).isEqualTo(1L);
                    assertThat(sample.response()).isEqualTo(new uk.gegc.quizmaker.features.attempt.api.dto.AcceptResponseRequest.Truth(true));
                    assertThat(operation.at("/responses/429/headers/Retry-After").isObject()).isTrue();
                    assertThat(body.path("schema").path("$ref").asText()).endsWith("/RespondToLearningItemRequest");
                } else {
                    assertThat(example.path("source").path("kind").asText()).isEqualTo("QUIZ_REVISION");
                }
            }
        }

    }

}
