package uk.gegc.quizmaker.features.attempt.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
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
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.util.AntPathMatcher;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityExchange;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityExchange.Rejected;
import uk.gegc.quizmaker.features.attempt.application.GuestCapabilityExchange.Transport;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Family;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Resource;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestCredential;
import uk.gegc.quizmaker.features.auth.application.AuthSessionMetricsService;
import uk.gegc.quizmaker.features.auth.application.AuthSessionService;
import uk.gegc.quizmaker.features.auth.infra.security.CustomOAuth2UserService;
import uk.gegc.quizmaker.features.auth.infra.security.OAuth2AuthenticationFailureHandler;
import uk.gegc.quizmaker.features.auth.infra.security.OAuth2AuthenticationSuccessHandler;
import uk.gegc.quizmaker.features.auth.infra.security.OAuth2AuthorizationRequestContextRepository;
import uk.gegc.quizmaker.features.auth.infra.security.OAuth2LoginAuthorizationRequestResolver;
import uk.gegc.quizmaker.shared.api.docs.ApiDiscoveryController;
import uk.gegc.quizmaker.shared.api.docs.ApiDocumentationService;
import uk.gegc.quizmaker.shared.config.CorsConfig;
import uk.gegc.quizmaker.shared.config.OpenApiConfig;
import uk.gegc.quizmaker.shared.config.OpenApiGroupConfig;
import uk.gegc.quizmaker.shared.config.SecurityConfig;
import uk.gegc.quizmaker.shared.util.TrustedProxyUtil;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static uk.gegc.quizmaker.features.attempt.api.GuestCapabilityExchangeController.*;

@WebMvcTest(controllers = {GuestCapabilityExchangeController.class, ApiDiscoveryController.class})
@TestPropertySource(properties = {
        "quizmaker.attempts.guest-exchange-enabled=true",
        "app.security.enable-forwarded-headers=true",
        "app.security.trusted-proxies=127.0.0.1",
        "app.cors.allowed-origins=https://example.test"
})
@Import({SecurityConfig.class, CorsConfig.class, TrustedProxyUtil.class, OpenApiConfig.class, OpenApiGroupConfig.class,
        ResponseAcceptanceJsonConfig.class, ApiDocumentationService.class, SpringDocConfiguration.class, SpringDocWebMvcConfiguration.class,
        MultipleOpenApiSupportConfiguration.class, GuestCapabilityExchangeOpenApiTest.DocConfig.class})
class GuestCapabilityExchangeOpenApiTest {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SpringDocConfigProperties.class)
    static class DocConfig { }

    private static final Instant NOW = Instant.parse("2026-12-29T14:00:00Z");
    private static final UUID EXCHANGE_ID = UUID.fromString("fb3677a4-6b6e-4956-a75d-5b51674d7ed9");
    private static final UUID RESOURCE = UUID.fromString("f3a904cd-a2f2-45c0-a935-f694356dbf4e");
    private static final UUID PUBLICATION = UUID.fromString("a34e07ad-79fd-4273-b831-cd03ad9e3d60");
    private final GuestCredential invitation = GuestCredential.generate(GuestCredential.Kind.ENTRY);
    private final GuestCredential access = GuestCredential.generate(GuestCredential.Kind.ACCESS);

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired List<GroupedOpenApi> groups;
    @MockitoBean GuestCapabilityExchange exchange;
    @MockitoBean Clock clock;
    @MockitoBean AuthSessionService authSessions;
    @MockitoBean AuthSessionMetricsService authMetrics;
    @MockitoBean CustomOAuth2UserService oauthUsers;
    @MockitoBean OAuth2AuthenticationSuccessHandler oauthSuccess;
    @MockitoBean OAuth2AuthenticationFailureHandler oauthFailure;
    @MockitoBean OAuth2LoginAuthorizationRequestResolver oauthResolver;
    @MockitoBean OAuth2AuthorizationRequestContextRepository oauthRequests;

    @Test void anonymousWebGetsOnlyAResourceScopedCookieAndNativeGetsOnlyTheCredential() throws Exception {
        when(clock.instant()).thenReturn(NOW);
        when(exchange.exchange(any())).thenReturn(new GuestCapabilityExchange.Result(access, NOW.plusSeconds(600)));
        mvc.perform(request(Transport.WEB)).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("SameSite=Lax")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, not(containsString("Domain="))))
                .andExpect(cookie().value(ACCESS_COOKIE, access.valueForTransport()))
                .andExpect(cookie().path(ACCESS_COOKIE, "/api/v2/attempts/assignments/" + RESOURCE))
                .andExpect(cookie().maxAge(ACCESS_COOKIE, 600))
                .andExpect(cookie().secure(ACCESS_COOKIE, true))
                .andExpect(cookie().httpOnly(ACCESS_COOKIE, true))
                .andExpect(jsonPath("$.transport").value("WEB"))
                .andExpect(jsonPath("$.credential").doesNotExist())
                .andExpect(content().string(not(containsString(invitation.valueForTransport()))));
        mvc.perform(request(Transport.NATIVE)).andExpect(status().isOk())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andExpect(jsonPath("$.transport").value("NATIVE"))
                .andExpect(jsonPath("$.expiresAt").value("2026-12-29T14:10:00Z"))
                .andExpect(jsonPath("$.credential").value(access.valueForTransport()))
                .andExpect(content().string(not(containsString(invitation.valueForTransport()))));
    }

    @Test void onlyTheTrustedProxyChainSuppliesForwardedIdentity() throws Exception {
        when(exchange.exchange(any())).thenThrow(new Rejected(Rejected.Reason.DENIED));
        mvc.perform(request(Transport.NATIVE).header("X-Forwarded-For", "203.0.113.1, 192.0.2.42"))
                .andExpect(status().isNotFound());
        mvc.perform(request(Transport.NATIVE).header("X-Forwarded-For", "203.0.113.1").with(request -> {
            request.setRemoteAddr("192.0.2.43");
            return request;
        })).andExpect(status().isNotFound());
        var command = ArgumentCaptor.forClass(GuestCapabilityExchange.Command.class);
        verify(exchange, times(2)).exchange(command.capture());
        assertThat(command.getAllValues()).extracting(GuestCapabilityExchange.Command::clientIp)
                .containsExactly("192.0.2.42", "192.0.2.43");
        assertThat(command.getValue().resource()).isEqualTo(new Resource(Family.EXAM, RESOURCE, PUBLICATION));
    }

    @Test void mixedIdentityCannotTurnTheOperationIntoBearerAuthentication() throws Exception {
        when(exchange.exchange(argThat(command -> command != null && command.conflictingIdentity())))
                .thenThrow(new Rejected(Rejected.Reason.DENIED));
        mvc.perform(request(Transport.WEB).header(HttpHeaders.AUTHORIZATION, "Bearer synthetic"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("GUEST_EXCHANGE_DENIED"));
        mvc.perform(request(Transport.WEB).header(ACCESS_HEADER, access.valueForTransport()))
                .andExpect(status().isNotFound()).andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        verifyNoInteractions(authSessions);
    }

    @Test void corsPreflightAllowsTheKeyOnlyForThisOperationAndConfiguredOrigins() throws Exception {
        mvc.perform(options(PATH).header(HttpHeaders.ORIGIN, "https://example.test")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Content-Type,Idempotency-Key"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, containsString(IDEMPOTENCY_KEY)));
        mvc.perform(options(PATH).header(HttpHeaders.ORIGIN, "https://elsewhere.test")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, IDEMPOTENCY_KEY))
                .andExpect(status().isForbidden());
        verifyNoInteractions(exchange);
    }

    @ParameterizedTest
    @CsvSource({"DENIED,404", "RATE_LIMITED,429", "UNAVAILABLE,503"})
    void failuresDoNotReturnCredentialsOrResourceDetails(Rejected.Reason reason, int statusCode) throws Exception {
        when(exchange.exchange(any())).thenThrow(new Rejected(reason, statusCode == 429 ? 8 : 0));
        var result = mvc.perform(request(Transport.NATIVE)).andExpect(status().is(statusCode))
                .andExpect(content().contentType("application/problem+json"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("GUEST_EXCHANGE_" + reason.name()))
                .andExpect(jsonPath("$.instance").value(PATH))
                .andExpect(content().string(not(containsString(invitation.valueForTransport()))))
                .andExpect(content().string(not(containsString(RESOURCE.toString()))));
        if (statusCode == 429) result.andExpect(header().string(HttpHeaders.RETRY_AFTER, "8"));
        else result.andExpect(header().doesNotExist(HttpHeaders.RETRY_AFTER));
    }

    @Test void malformedInputsNeverReachTheServiceOrReflectTheBody() throws Exception {
        mvc.perform(request(Transport.WEB).header(IDEMPOTENCY_KEY, UUID.randomUUID()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("GUEST_EXCHANGE_INVALID_REQUEST"));
        mvc.perform(request(Transport.WEB).content("{\"secret\":\"" + invitation.valueForTransport() + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(not(containsString(invitation.valueForTransport()))));
        mvc.perform(request(Transport.WEB).contentType("text/plain"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("GUEST_EXCHANGE_UNSUPPORTED_MEDIA_TYPE"));
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        verifyNoInteractions(exchange);
    }

    @Test void strictJsonRejectsUnknownDuplicateNumericAndTrailingInputBeforeExchange() throws Exception {
        var valid = exchangeBody(Transport.WEB);
        var invalidBodies = List.of(
                valid.substring(0, valid.length() - 1) + ",\"unknown\":true}",
                valid + " {}",
                valid + " {",
                valid.replace("\"family\":\"EXAM\"", "\"family\":0"),
                valid.replace("\"transport\":\"WEB\"", "\"transport\":0"),
                valid.replace("\"transport\":\"WEB\"", "\"transport\":\"WEB\",\"transport\":\"NATIVE\""));
        for (var body : invalidBodies) {
            assertThat(body).isNotEqualTo(valid);
            mvc.perform(request(Transport.WEB).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("GUEST_EXCHANGE_INVALID_REQUEST"))
                    .andExpect(content().string(not(containsString(invitation.valueForTransport()))));
        }
        verifyNoInteractions(exchange);
    }

    @Test void fullAndGroupedOpenApiPublishTheSamePublicOperationAndNamedSchemas() throws Exception {
        var matcher = new AntPathMatcher();
        assertThat(groups.stream().filter(group -> group.getPathsToMatch().stream()
                .anyMatch(pattern -> matcher.match(pattern, PATH))).map(GroupedOpenApi::getGroup))
                .containsExactly("attempts-v2");
        for (var url : List.of("/v3/api-docs", "/v3/api-docs/attempts-v2")) {
            var spec = json.readTree(mvc.perform(get(url)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString());
            var operation = spec.path("paths").path(PATH).path("post");
            assertThat(operation.path("operationId").asText()).isEqualTo("exchangeGuestCapability");
            assertThat(operation.path("security").toString()).isEqualTo("[{}]");
            assertThat(operation.path("parameters").get(0).path("name").asText()).isEqualTo(IDEMPOTENCY_KEY);
            assertThat(operation.path("requestBody").path("content").path("application/json").path("schema")
                    .path("$ref").asText()).endsWith("/GuestCapabilityExchangeRequest");
            assertThat(operation.path("responses").path("200").path("content").path("application/json").path("schema")
                    .path("$ref").asText()).endsWith("/GuestCapabilityExchangeAcknowledgement");
            assertThat(operation.path("responses").path("429").path("content").path("application/problem+json")
                    .path("schema").path("$ref").asText()).endsWith("/GuestCapabilityExchangeProblem");
        }
        mvc.perform(get("/api/v1/api-summary")).andExpect(status().isOk())
                .andExpect(jsonPath("$.groups[?(@.specUrl == '/v3/api-docs/attempts-v2')]").isNotEmpty());
    }

    private MockHttpServletRequestBuilder request(Transport transport) throws Exception {
        return post(PATH).secure(true).header(IDEMPOTENCY_KEY, EXCHANGE_ID)
                .contentType("application/json").content(exchangeBody(transport));
    }

    private String exchangeBody(Transport transport) throws Exception {
        var body = new ExchangeRequest(Family.EXAM, RESOURCE, PUBLICATION, transport, invitation.valueForTransport());
        return json.writeValueAsString(body);
    }
}
