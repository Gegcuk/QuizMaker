package uk.gegc.quizmaker.features.attempt.api;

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
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import uk.gegc.quizmaker.features.attempt.application.SectionProgressService;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionCommandException;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress.Phase;
import uk.gegc.quizmaker.features.auth.application.AuthSessionMetricsService;
import uk.gegc.quizmaker.features.auth.application.AuthSessionService;
import uk.gegc.quizmaker.features.auth.infra.security.*;
import uk.gegc.quizmaker.shared.api.docs.ApiDiscoveryController;
import uk.gegc.quizmaker.shared.api.docs.ApiDocumentationService;
import uk.gegc.quizmaker.shared.config.OpenApiConfig;
import uk.gegc.quizmaker.shared.config.OpenApiGroupConfig;
import uk.gegc.quizmaker.shared.config.SecurityConfig;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = {SectionProgressController.class, ApiDiscoveryController.class},
        properties = {"quizmaker.attempts.section-commands-enabled=true", "quizmaker.attempts.submission-enabled=true"})
@Import({SecurityConfig.class, SectionProgressErrorHandler.class, ResponseAcceptanceJsonConfig.class, OpenApiConfig.class,
        OpenApiGroupConfig.class, ApiDocumentationService.class, SpringDocConfiguration.class, SpringDocWebMvcConfiguration.class,
        MultipleOpenApiSupportConfiguration.class, SectionProgressOpenApiTest.DocConfig.class})
class SectionProgressOpenApiTest {
    private static final String PATH = "/api/v2/attempts/{attemptId}/sections";
    private static final UUID ATTEMPT = UUID.randomUUID();
    private static final UUID SECTION = UUID.randomUUID();
    private static final String SUBMIT = "{\"expectedSectionVersion\":0,\"completionConfirmed\":true}";
    private static final String CONTINUE = "{\"expectedSectionVersion\":1}";

    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SpringDocConfigProperties.class)
    static class DocConfig {}

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean SectionProgressService sections;
    @MockitoBean AuthSessionService authSessions;
    @MockitoBean AuthSessionMetricsService authMetrics;
    @MockitoBean(name = "corsConfigurationSource") org.springframework.web.cors.CorsConfigurationSource cors;
    @MockitoBean uk.gegc.quizmaker.shared.util.TrustedProxyUtil proxy;
    @MockitoBean CustomOAuth2UserService oauthUsers;
    @MockitoBean OAuth2AuthenticationSuccessHandler oauthSuccess;
    @MockitoBean OAuth2AuthenticationFailureHandler oauthFailure;
    @MockitoBean OAuth2LoginAuthorizationRequestResolver oauthResolver;
    @MockitoBean OAuth2AuthorizationRequestContextRepository oauthRequests;

    @Test
    void absentOrDisabledFlagDoesNotRegisterController() {
        var runner = new WebApplicationContextRunner()
                .withBean(SectionProgressService.class, () -> mock(SectionProgressService.class))
                .withUserConfiguration(SectionProgressController.class);
        runner.run(context -> assertThat(context).doesNotHaveBean(SectionProgressController.class));
        runner.withPropertyValues("quizmaker.attempts.section-commands-enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(SectionProgressController.class));
    }

    @Test @WithMockUser
    void readAndExactReplayExposeOnlyAuthorizedSectionMetadata() throws Exception {
        when(sections.read(ATTEMPT)).thenReturn(new SectionProgressService.View(ATTEMPT, 1, Phase.WAITING, null,
                List.of(SectionProgressService.Action.CONTINUE_SECTION), null));
        mvc.perform(get(PATH + "/progress", ATTEMPT)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.activeSectionId").doesNotExist())
                .andExpect(jsonPath("$.sectionTiming").doesNotExist())
                .andExpect(jsonPath("$.allowedActions[0]").value("CONTINUE_SECTION"));
        var command = UUID.randomUUID();
        when(sections.submit(any())).thenReturn(new SectionProgressService.Result(ATTEMPT, SECTION, 1, Phase.WAITING,
                command, true, null, null));
        mvc.perform(post(PATH + "/{sectionId}/submit", ATTEMPT, SECTION).header("Idempotency-Key", "key")
                        .contentType("application/json").content(SUBMIT)).andExpect(status().isOk())
                .andExpect(jsonPath("$.commandId").value(command.toString()))
                .andExpect(jsonPath("$.sectionId").value(SECTION.toString()))
                .andExpect(jsonPath("$.sectionVersion").value(1))
                .andExpect(jsonPath("$.replayed").value(true))
                .andExpect(jsonPath("$.clockHandoff").doesNotExist())
                .andExpect(jsonPath("$.items").doesNotExist());
    }

    @Test @WithMockUser
    void lastSectionProgressAdvertisesTheFinalAttemptAction() throws Exception {
        when(sections.read(ATTEMPT)).thenReturn(new SectionProgressService.View(ATTEMPT, 2, Phase.ACTIVE, SECTION,
                List.of(SectionProgressService.Action.FINISH_QUIZ), null));
        mvc.perform(get(PATH + "/progress", ATTEMPT)).andExpect(status().isOk())
                .andExpect(jsonPath("$.activeSectionId").value(SECTION.toString()))
                .andExpect(jsonPath("$.allowedActions.length()").value(1))
                .andExpect(jsonPath("$.allowedActions[0]").value("FINISH_QUIZ"));
    }

    @Test @WithMockUser
    void waitingProgressShowsOnlyServerSafeTiming() throws Exception {
        var start = Instant.parse("2026-11-20T12:05:00Z");
        var server = start.minusSeconds(60);
        var deadline = start.plusSeconds(600);
        var clock = new SectionProgressService.TimingView(SectionProgressService.ClockStatus.BREAK, server, start, deadline, start);
        when(sections.read(ATTEMPT)).thenReturn(new SectionProgressService.View(ATTEMPT, 1, Phase.WAITING, null,
                List.of(SectionProgressService.Action.CONTINUE_SECTION), clock));
        var response = mvc.perform(get(PATH + "/progress", ATTEMPT)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.activeSectionId").doesNotExist())
                .andExpect(jsonPath("$.items").doesNotExist()).andReturn().getResponse();
        var data = json.readTree(response.getContentAsString()).path("sectionTiming");
        assertThat(data).isEqualTo(json.createObjectNode().put("status", "BREAK").put("serverTime", server.toString())
                .put("startsAt", start.toString()).put("effectiveDeadline", deadline.toString()).put("breakEndsAt", start.toString()));
    }

    @Test @WithMockUser
    void validationAndHiddenSectionUseBoundedProblemDetails() throws Exception {
        for (String invalid : List.of("{}", "{\"expectedSectionVersion\":\"1\"}",
                "{\"expectedSectionVersion\":1,\"sectionId\":\"another-section\"}",
                "{\"expectedSectionVersion\":1,\"expectedSectionVersion\":0}", CONTINUE + " {}")) {
            mvc.perform(post(PATH + "/continue", ATTEMPT).header("Idempotency-Key", "key")
                    .contentType("application/json").content(invalid)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("SECTION_INVALID_INPUT"));
        }
        verifyNoInteractions(sections);
        when(sections.submit(any())).thenThrow(new SectionCommandException(SectionCommandException.Reason.NOT_FOUND));
        mvc.perform(post(PATH + "/{sectionId}/submit", ATTEMPT, SECTION).header("Idempotency-Key", "key")
                        .contentType("application/json").content(SUBMIT)).andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.code").value("SECTION_NOT_FOUND"));
    }

    @Test
    void anonymousCannotReadOrContinue() throws Exception {
        mvc.perform(get(PATH + "/progress", ATTEMPT)).andExpect(status().isUnauthorized());
        mvc.perform(post(PATH + "/continue", ATTEMPT).header("Idempotency-Key", "key")
                .contentType("application/json").content(CONTINUE)).andExpect(status().isUnauthorized());
        verifyNoInteractions(sections);
    }

    @Test @WithMockUser
    void groupAndFullSpecExposeNamedContracts() throws Exception {
        for (String url : List.of("/v3/api-docs", "/v3/api-docs/attempts-v2")) {
            var spec = json.readTree(mvc.perform(get(url)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            assertThat(spec.at("/components/schemas/SectionProgressResponse/properties/sectionTiming/$ref").asText())
                    .isEqualTo("#/components/schemas/SectionTimingResponse");
            assertThat(spec.at("/components/schemas/SectionTimingResponse/properties/effectiveDeadline/format").asText())
                    .isEqualTo("date-time");
            for (String path : List.of("/progress", "/{sectionId}/submit", "/continue")) {
                boolean read = path.equals("/progress");
                var operation = spec.path("paths").path(PATH + path).path(read ? "get" : "post");
                assertThat(operation.path("security").get(0).has("bearerAuth")).isTrue();
                assertThat(operation.at("/responses/200/content/application~1json/schema/$ref").asText())
                        .isEqualTo("#/components/schemas/" + (read ? "SectionProgressResponse" : "SectionCommandAcknowledgement"));
                for (var status : List.of("400", "401", "404", "409", "422", "500", "503")) {
                    assertThat(operation.path("responses").path(status).findValuesAsText("$ref"))
                            .contains("#/components/schemas/ProblemDetail");
                }
                if (!read) {
                    var schema = path.endsWith("/submit") ? "SubmitSectionRequest" : "ContinueSectionRequest";
                    assertThat(operation.at("/requestBody/content/application~1json/schema/$ref").asText())
                            .isEqualTo("#/components/schemas/" + schema);
                    assertThat(operation.path("description").asText()).contains("ATTEMPT_CREATE");
                }
                assertExample(spec, operation.at("/responses/200/content/application~1json"));
                if (!read) assertExample(spec, operation.at("/requestBody/content/application~1json"));
            }
        }
        var summary = json.readTree(mvc.perform(get("/api/v1/api-summary")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(summary.path("groups").findValuesAsText("specUrl")).contains("/v3/api-docs/attempts-v2");
    }

    private static void assertExample(com.fasterxml.jackson.databind.JsonNode spec, com.fasterxml.jackson.databind.JsonNode content) {
        var example = content.path("example");
        if (!example.isMissingNode()) {
            assertThat(NavigationOpenApiTest.matchesFormSchema(spec, content.path("schema"), example, 0)).isTrue();
        } else {
            var examples = content.path("examples");
            assertThat(examples.isEmpty()).isFalse();
            for (var named : examples) {
                assertThat(NavigationOpenApiTest.matchesFormSchema(spec, content.path("schema"), named.path("value"), 0)).isTrue();
            }
        }
    }
}
