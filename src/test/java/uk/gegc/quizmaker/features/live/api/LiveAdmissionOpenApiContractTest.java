package uk.gegc.quizmaker.features.live.api;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.core.configuration.MultipleOpenApiSupportConfiguration;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.method.HandlerMethod;
import uk.gegc.quizmaker.features.attempt.api.ResponseAcceptanceJsonConfig;
import uk.gegc.quizmaker.features.auth.application.AuthSessionMetricsService;
import uk.gegc.quizmaker.features.auth.application.AuthSessionService;
import uk.gegc.quizmaker.features.auth.infra.security.CustomOAuth2UserService;
import uk.gegc.quizmaker.features.auth.infra.security.OAuth2AuthenticationFailureHandler;
import uk.gegc.quizmaker.features.auth.infra.security.OAuth2AuthenticationSuccessHandler;
import uk.gegc.quizmaker.features.auth.infra.security.OAuth2AuthorizationRequestContextRepository;
import uk.gegc.quizmaker.features.auth.infra.security.OAuth2LoginAuthorizationRequestResolver;
import uk.gegc.quizmaker.features.live.application.LiveAdmissionService;
import uk.gegc.quizmaker.features.live.config.LiveJoinProperties;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.shared.api.docs.ApiDiscoveryController;
import uk.gegc.quizmaker.shared.api.docs.ApiDocumentationService;
import uk.gegc.quizmaker.shared.config.CorsConfig;
import uk.gegc.quizmaker.shared.config.OpenApiConfig;
import uk.gegc.quizmaker.shared.config.OpenApiGroupConfig;
import uk.gegc.quizmaker.shared.config.SecurityConfig;
import uk.gegc.quizmaker.shared.util.TrustedProxyUtil;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static uk.gegc.quizmaker.features.live.api.LiveAdmissionController.GRANT_HEADER;

@WebMvcTest(controllers = {LiveAdmissionController.class, ApiDiscoveryController.class})
@TestPropertySource(properties = LiveJoinProperties.ENABLED + "=true")
@Import({SecurityConfig.class, CorsConfig.class, LiveAdmissionErrorHandler.class, LiveJoinJsonConfig.class,
        OpenApiConfig.class, OpenApiGroupConfig.class,
        ApiDocumentationService.class, SpringDocConfiguration.class, SpringDocWebMvcConfiguration.class,
        MultipleOpenApiSupportConfiguration.class, LiveAdmissionOpenApiContractTest.DocConfig.class})
class LiveAdmissionOpenApiContractTest {
    private static final String PATH = LiveAdmissionController.PREFIX + "/{sessionId}/join";
    private static final String GRANT = "A".repeat(43);
    private static final UUID SESSION = UUID.randomUUID();
    private static final UUID COMMAND = UUID.randomUUID();
    private static final String BODY = "{\"commandId\":\"" + COMMAND + "\"}";

    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SpringDocConfigProperties.class)
    static class DocConfig { }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean LiveAdmissionService admissions;
    @MockitoBean AuthSessionService authSessions;
    @MockitoBean AuthSessionMetricsService authMetrics;
    @MockitoBean TrustedProxyUtil proxy;
    @MockitoBean CustomOAuth2UserService oauthUsers;
    @MockitoBean OAuth2AuthenticationSuccessHandler oauthSuccess;
    @MockitoBean OAuth2AuthenticationFailureHandler oauthFailure;
    @MockitoBean OAuth2LoginAuthorizationRequestResolver oauthResolver;
    @MockitoBean OAuth2AuthorizationRequestContextRepository oauthRequests;

    @Test void theOffSwitchHidesRouteAndDiscoveryByDefault() {
        new ApplicationContextRunner().withUserConfiguration(LiveAdmissionController.class, OpenApiGroupConfig.class,
                ApiDocumentationService.class).run(context -> {
            assertThat(context).doesNotHaveBean(LiveAdmissionController.class).doesNotHaveBean("liveGroup");
            assertThat(context.getBean(ApiDocumentationService.class).buildSummary().groups())
                    .noneMatch(group -> group.group().equals("live"));
        });
    }

    @Test void realSecurityRejectsUnauthenticatedJoinBeforeApplicationWork() throws Exception {
        mvc.perform(post(PATH, SESSION).header(GRANT_HEADER, GRANT).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized()).andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        verifyNoInteractions(admissions);
    }

    @Test @WithMockUser void safeAcknowledgementDoesNotRevealGrantOrAccount() throws Exception {
        UUID membership = UUID.randomUUID();
        when(admissions.join(SESSION, COMMAND, GRANT)).thenReturn(
                new LiveAdmissionService.Membership(membership, Instant.parse("2026-12-06T09:00:00.123456Z")));
        for (int replay = 0; replay < 2; replay++) {
            mvc.perform(post(PATH, SESSION).header(GRANT_HEADER, GRANT).contentType(MediaType.APPLICATION_JSON).content(BODY))
                    .andExpect(status().isOk()).andExpect(header().string("Cache-Control", containsString("no-store")))
                    .andExpect(content().json("""
                            {"membershipId":"%s","admittedAt":"2026-12-06T09:00:00.123456Z"}
                            """.formatted(membership), org.springframework.test.json.JsonCompareMode.STRICT));
        }
    }

    @Test @WithMockUser void missingGrantUsesTheSameDenialAndMalformedBodyDoesNotRunCommand() throws Exception {
        when(admissions.join(SESSION, COMMAND, null)).thenThrow(
                new LiveAdmissionException(LiveAdmissionException.Reason.NOT_FOUND));
        mvc.perform(post(PATH, SESSION).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").doesNotExist());
        mvc.perform(post(PATH, SESSION).header(GRANT_HEADER, GRANT).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(content().contentTypeCompatibleWith("application/problem+json"));
    }

    @ParameterizedTest @WithMockUser
    @ValueSource(strings = {" {}", " {", " null"})
    void aJoinWithTrailingContentIsRejectedBeforeAdmission(String trailing) throws Exception {
        mvc.perform(post(PATH, SESSION).header(GRANT_HEADER, GRANT)
                        .contentType(MediaType.APPLICATION_JSON).content(BODY + trailing))
                .andExpect(status().isBadRequest()).andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        verifyNoInteractions(admissions);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void joinJsonIsIndependentOfTheAttemptResponseAcceptanceFlag(boolean responseAcceptanceEnabled) {
        var service = mock(LiveAdmissionService.class);
        when(service.join(SESSION, COMMAND, GRANT)).thenReturn(
                new LiveAdmissionService.Membership(UUID.randomUUID(), Instant.EPOCH));
        String forwardCompatibleBody = "{\"commandId\":\"" + COMMAND + "\",\"clientVersion\":1}";
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class,
                        HttpMessageConvertersAutoConfiguration.class, WebMvcAutoConfiguration.class))
                .withUserConfiguration(ResponseAcceptanceJsonConfig.class, LiveJoinJsonConfig.class,
                        LiveAdmissionController.class, LiveAdmissionErrorHandler.class)
                .withPropertyValues(LiveJoinProperties.ENABLED + "=true",
                        "quizmaker.attempts.response-acceptance-enabled=" + responseAcceptanceEnabled)
                .withBean(LiveAdmissionService.class, () -> service)
                .run(context -> {
                    assertThat(context.containsBean("responseAcceptanceJsonConfig")).isEqualTo(responseAcceptanceEnabled);
                    var api = MockMvcBuilders.webAppContextSetup(context).build();
                    api.perform(post(PATH, SESSION).header(GRANT_HEADER, GRANT)
                                    .contentType(MediaType.APPLICATION_JSON).content(forwardCompatibleBody))
                            .andExpect(status().isOk());
                    api.perform(post(PATH, SESSION).header(GRANT_HEADER, GRANT)
                                    .contentType(MediaType.APPLICATION_JSON).content(forwardCompatibleBody + " {}"))
                            .andExpect(status().isBadRequest());
                    verify(service).join(SESSION, COMMAND, GRANT);
                });
    }

    @Test void aBrowserFromAnAllowedOriginCanSendTheGrantHeader() throws Exception {
        String origin = "http://localhost:5173";
        mvc.perform(options(PATH, SESSION).header(HttpHeaders.ORIGIN, origin)
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Authorization, Content-Type, " + GRANT_HEADER))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, containsString(GRANT_HEADER)))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, containsString("Authorization")));
        verifyNoInteractions(admissions);
    }

    @Test @WithMockUser void mvcTraceLogsResolvedArgumentsWithoutTheGrant() throws Exception {
        // A synthetic marker, since the regression must inspect actual TRACE messages.
        String marker = "trace_canary_" + "x".repeat(30);
        when(admissions.join(SESSION, COMMAND, marker)).thenReturn(
                new LiveAdmissionService.Membership(UUID.randomUUID(), Instant.EPOCH));
        var logger = (Logger) LoggerFactory.getLogger(HandlerMethod.class);
        var previousLevel = logger.getLevel();
        var previousAdditivity = logger.isAdditive();
        var thread = Thread.currentThread();
        var captured = new ListAppender<ILoggingEvent>() {
            @Override protected void append(ILoggingEvent event) {
                if (Thread.currentThread() == thread) super.append(event);
            }
        };
        captured.start();
        logger.addAppender(captured);
        logger.setAdditive(false);
        logger.setLevel(Level.TRACE);
        try {
            mvc.perform(post(PATH, SESSION).header(GRANT_HEADER, marker)
                            .contentType(MediaType.APPLICATION_JSON).content(BODY))
                    .andExpect(status().isOk());
            verify(admissions).join(SESSION, COMMAND, marker);
            var arguments = captured.list.stream().map(ILoggingEvent::getFormattedMessage)
                    .filter(message -> message.startsWith("Arguments:")).toList();
            assertThat(arguments).anyMatch(message -> message.contains(COMMAND.toString()));
            assertThat(arguments).noneMatch(message -> message.contains(marker));
        } finally {
            logger.detachAppender(captured);
            logger.setLevel(previousLevel);
            logger.setAdditive(previousAdditivity);
            captured.stop();
        }
    }

    @ParameterizedTest @WithMockUser
    @EnumSource(value = LiveAdmissionException.Reason.class, names = {"FULL", "CLOSED", "COMMAND_CONFLICT"})
    void authorizedConflictsAreExplicit(LiveAdmissionException.Reason reason) throws Exception {
        when(admissions.join(SESSION, COMMAND, GRANT)).thenThrow(new LiveAdmissionException(reason));
        mvc.perform(post(PATH, SESSION).header(GRANT_HEADER, GRANT).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(reason.name()))
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
    }

    @Test @WithMockUser void rateLimitUsesRetryAfter() throws Exception {
        when(admissions.join(SESSION, COMMAND, GRANT)).thenThrow(
                new LiveAdmissionException(LiveAdmissionException.Reason.RATE_LIMITED, 9));
        mvc.perform(post(PATH, SESSION).header(GRANT_HEADER, GRANT).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isTooManyRequests()).andExpect(header().string("Retry-After", "9"));
    }

    @Test void discoveryAndGroupDescribeTheSameSingleBoundedOperation() throws Exception {
        mvc.perform(get("/api/v1/api-summary")).andExpect(status().isOk())
                .andExpect(jsonPath("$.groups[*].group", hasItem("live")));
        var grouped = json.readTree(mvc.perform(get("/v3/api-docs/live")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        var all = json.readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        var paths = grouped.path("paths");
        assertThat(paths.size()).isOne();
        var operation = paths.path(PATH).path("post");
        assertThat(operation.path("operationId").asText()).isEqualTo("joinLiveSession");
        assertThat(all.path("paths").path(PATH).path("post").path("operationId").asText()).isEqualTo("joinLiveSession");
        assertThat(operation.path("security").get(0).has("bearerAuth")).isTrue();
        assertThat(operation.path("parameters")).anyMatch(parameter -> parameter.path("name").asText().equals(GRANT_HEADER)
                && parameter.path("in").asText().equals("header") && parameter.path("required").asBoolean());
        assertThat(operation.path("requestBody").path("content").path("application/json").path("schema").path("$ref").asText())
                .endsWith("/LiveJoinRequest");
        for (String response : List.of("200", "400", "401", "404", "409", "429", "503")) {
            assertThat(operation.path("responses").path(response).has("content")).isTrue();
        }
        assertThat(operation.path("responses").path("200").path("content").path("application/json")
                .path("schema").path("$ref").asText()).endsWith("/LiveJoinAcknowledgement");
        assertThat(operation.path("responses").path("409").path("content").path("application/problem+json")
                .path("schema").path("$ref").asText()).endsWith("/LiveJoinConflict");
    }
}
