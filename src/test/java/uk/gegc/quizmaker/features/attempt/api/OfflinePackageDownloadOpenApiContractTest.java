package uk.gegc.quizmaker.features.attempt.api;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.models.GroupedOpenApi;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.core.configuration.MultipleOpenApiSupportConfiguration;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.HttpEntityMethodProcessor;
import org.springframework.web.cors.CorsConfigurationSource;
import uk.gegc.quizmaker.features.attempt.application.OfflinePackageDownloadService;
import uk.gegc.quizmaker.features.attempt.application.OfflinePackageService;
import uk.gegc.quizmaker.features.attempt.application.AuthenticatedSubjectResolver;
import uk.gegc.quizmaker.features.attempt.application.impl.OfflinePackageDownloadServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Header;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Protection;
import uk.gegc.quizmaker.features.attempt.config.OfflinePackageDownloadProperties;
import uk.gegc.quizmaker.features.auth.application.AuthSessionMetricsService;
import uk.gegc.quizmaker.features.auth.application.AuthSessionService;
import uk.gegc.quizmaker.features.auth.application.AuthRateLimitStore;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;
import uk.gegc.quizmaker.features.auth.infra.security.CustomOAuth2UserService;
import uk.gegc.quizmaker.features.auth.infra.security.OAuth2AuthenticationFailureHandler;
import uk.gegc.quizmaker.features.auth.infra.security.OAuth2AuthenticationSuccessHandler;
import uk.gegc.quizmaker.features.auth.infra.security.OAuth2AuthorizationRequestContextRepository;
import uk.gegc.quizmaker.features.auth.infra.security.OAuth2LoginAuthorizationRequestResolver;
import uk.gegc.quizmaker.shared.api.docs.ApiDiscoveryController;
import uk.gegc.quizmaker.shared.api.docs.ApiDocumentationService;
import uk.gegc.quizmaker.shared.config.OpenApiConfig;
import uk.gegc.quizmaker.shared.config.OpenApiGroupConfig;
import uk.gegc.quizmaker.shared.config.SecurityConfig;
import uk.gegc.quizmaker.shared.exception.RateLimitExceededException;
import uk.gegc.quizmaker.shared.util.TrustedProxyUtil;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = {OfflinePackageDownloadController.class, ApiDiscoveryController.class})
@TestPropertySource(properties = OfflinePackageDownloadProperties.ENABLED + "=true")
@Import({SecurityConfig.class, OfflinePackageDownloadErrorHandler.class, OpenApiConfig.class, OpenApiGroupConfig.class,
        ApiDocumentationService.class, SpringDocConfiguration.class, SpringDocWebMvcConfiguration.class,
        MultipleOpenApiSupportConfiguration.class, OfflinePackageDownloadOpenApiContractTest.DocConfig.class})
class OfflinePackageDownloadOpenApiContractTest {
    private static final String PATH = "/api/v2/attempts/{attemptId}/offline-packages/{packageId}";
    private static final String MEDIA = "application/vnd.quizmaker.offline-package";
    private static final UUID ATTEMPT = UUID.randomUUID();
    private static final UUID PACKAGE = UUID.randomUUID();

    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SpringDocConfigProperties.class)
    static class DocConfig { }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired List<GroupedOpenApi> groups;
    @MockitoBean OfflinePackageDownloadService downloads;
    @MockitoBean AuthSessionService authSessions;
    @MockitoBean AuthSessionMetricsService authMetrics;
    @MockitoBean(name = "corsConfigurationSource") CorsConfigurationSource cors;
    @MockitoBean TrustedProxyUtil proxy;
    @MockitoBean CustomOAuth2UserService oauthUsers;
    @MockitoBean OAuth2AuthenticationSuccessHandler oauthSuccess;
    @MockitoBean OAuth2AuthenticationFailureHandler oauthFailure;
    @MockitoBean OAuth2LoginAuthorizationRequestResolver oauthResolver;
    @MockitoBean OAuth2AuthorizationRequestContextRepository oauthRequests;

    @Test @WithMockUser
    void rangeAndRetryReceiveTheCompleteVerifiedEnvelopeAndStableSafeHeaders() throws Exception {
        byte[] protectedBytes = new byte[32];
        protectedBytes[13] = (byte) 0x89;
        var issued = Instant.parse("2026-12-05T12:00:00Z");
        var expires = Instant.parse("2026-12-12T12:00:00Z");
        var metadata = new Header(1, PACKAGE, UUID.randomUUID(), ATTEMPT, UUID.randomUUID(),
                1, 4, issued, expires, new Protection(1, 7));
        when(downloads.download(ATTEMPT, PACKAGE)).thenReturn(new OfflinePackageService.Package(metadata, protectedBytes));

        for (String range : List.of("bytes=1-8", "bytes=999-")) {
            mvc.perform(get(PATH, ATTEMPT, PACKAGE).accept(MEDIA).header("Range", range))
                    .andExpect(status().isOk()).andExpect(content().contentType(MEDIA)).andExpect(content().bytes(protectedBytes))
                    .andExpect(header().longValue("Content-Length", protectedBytes.length))
                    .andExpect(header().string("Content-Disposition", "attachment; filename=\"quizmaker-offline-package.qmp\""))
                    .andExpect(header().string("Cache-Control", "private, no-store"))
                    .andExpect(header().string("Accept-Ranges", "none")).andExpect(header().doesNotExist("Content-Range"))
                    .andExpect(header().string("QuizMaker-Offline-Manifest-Version", "1"))
                    .andExpect(header().string("QuizMaker-Offline-Algorithm-Version", "1"))
                    .andExpect(header().string("QuizMaker-Offline-Key-Version", "7"))
                    .andExpect(header().string("QuizMaker-Offline-Expires-At", expires.toString()));
        }
    }

    @ParameterizedTest @WithMockUser
    @ValueSource(strings = {"DEBUG", "TRACE"})
    void mvcLogsTheResponseWriteWithoutFormattingTheEncryptedBytes(String level) throws Exception {
        byte[] marker = {99, -108, 57, 25, -73, 66};
        byte[] envelope = new byte[512];
        System.arraycopy(marker, 0, envelope, 0, marker.length);
        var issued = Instant.parse("2026-12-05T12:00:00Z");
        var metadata = new Header(1, PACKAGE, UUID.randomUUID(), ATTEMPT, UUID.randomUUID(),
                1, 4, issued, issued.plusSeconds(60), new Protection(1, 7));
        when(downloads.download(ATTEMPT, PACKAGE)).thenReturn(new OfflinePackageService.Package(metadata, envelope));

        var logger = (Logger) LoggerFactory.getLogger(HttpEntityMethodProcessor.class);
        var previousLevel = logger.getLevel();
        var previousAdditivity = logger.isAdditive();
        var requestThread = Thread.currentThread();
        var captured = new ListAppender<ILoggingEvent>() {
            @Override protected void append(ILoggingEvent event) {
                if (Thread.currentThread() == requestThread) super.append(event);
            }
        };
        captured.start();
        logger.addAppender(captured);
        logger.setAdditive(false);
        logger.setLevel(Level.toLevel(level));
        try {
            mvc.perform(get(PATH, ATTEMPT, PACKAGE).accept(MEDIA))
                    .andExpect(status().isOk()).andExpect(content().bytes(envelope));
            var messages = captured.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages.stream().filter(message -> message.startsWith("Writing ["))).hasSize(1);
            assertThat(messages).noneMatch(message -> message.contains("99, -108, 57, 25, -73, 66"));
        } finally {
            logger.setLevel(previousLevel);
            logger.setAdditive(previousAdditivity);
            logger.detachAppender(captured);
            captured.stop();
        }
    }

    @Test
    void unauthenticatedRequestsAreRejectedBySecurityBeforeDownload() throws Exception {
        mvc.perform(get(PATH, ATTEMPT, PACKAGE)).andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        verifyNoInteractions(downloads);
    }

    @Test @WithMockUser
    void malformedIdentifiersAreRejectedBeforeDownload() throws Exception {
        mvc.perform(get(PATH, ATTEMPT, "invalid").accept(MEDIA)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Invalid attempt or package identifier"));
        verifyNoInteractions(downloads);
    }

    @ParameterizedTest @WithMockUser
    @EnumSource(value = OfflineContractException.Reason.class,
            names = {"DENIED", "INELIGIBLE", "EXPIRED", "STALE_STATE", "UNSUPPORTED_VERSION", "LIMIT", "INVALID"})
    void unusablePackagesHaveTheSamePublicError(OfflineContractException.Reason reason) throws Exception {
        when(downloads.download(ATTEMPT, PACKAGE)).thenThrow(new OfflineContractException(reason));
        mvc.perform(get(PATH, ATTEMPT, PACKAGE).accept(MEDIA)).andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.detail").value("Offline package is unavailable"))
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(header().doesNotExist("Content-Disposition"))
                .andExpect(header().doesNotExist("QuizMaker-Offline-Expires-At"));
    }

    @Test @WithMockUser
    void quotaAndTemporaryFailureReturnSafeProblems() throws Exception {
        when(downloads.download(ATTEMPT, PACKAGE)).thenThrow(new RateLimitExceededException("internal", 17))
                .thenThrow(new OfflineContractException(OfflineContractException.Reason.UNAVAILABLE));
        mvc.perform(get(PATH, ATTEMPT, PACKAGE)).andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "17"))
                .andExpect(jsonPath("$.detail").value("Offline download quota exceeded"));
        mvc.perform(get(PATH, ATTEMPT, PACKAGE)).andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(header().doesNotExist("QuizMaker-Offline-Key-Version"))
                .andExpect(jsonPath("$.detail").value("Offline download is temporarily unavailable"));
    }

    @Test @WithMockUser
    void openApiPublishesBinaryHeadersAndProblemDetailsInTheDiscoverableAttemptsGroup() throws Exception {
        for (String url : List.of("/v3/api-docs", "/v3/api-docs/attempts-v2")) {
            var spec = json.readTree(mvc.perform(get(url)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            var operation = spec.path("paths").path(PATH).path("get");
            assertThat(operation.path("operationId").asText()).isEqualTo("downloadOfflinePackage");
            assertThat(operation.at("/security/0").has("bearerAuth")).isTrue();
            assertThat(operation.path("parameters").findValuesAsText("format")).containsExactly("uuid", "uuid");
            var response = operation.at("/responses/200");
            var binary = response.path("content").path(MEDIA).path("schema");
            assertThat(binary.path("type").asText()).isEqualTo("string");
            assertThat(binary.path("format").asText()).isEqualTo("binary");
            var headers = new ArrayList<String>();
            response.path("headers").fieldNames().forEachRemaining(headers::add);
            assertThat(headers).containsExactlyInAnyOrder(
                    "Content-Length", "Content-Disposition", "Cache-Control", "Accept-Ranges", "QuizMaker-Offline-Manifest-Version",
                    "QuizMaker-Offline-Algorithm-Version", "QuizMaker-Offline-Key-Version", "QuizMaker-Offline-Expires-At");
            for (String code : List.of("400", "401", "404", "429", "503")) {
                assertThat(operation.at("/responses/" + code + "/content/application~1problem+json/schema/$ref").asText())
                        .isEqualTo("#/components/schemas/ProblemDetail");
            }
            assertThat(operation.at("/responses/429/headers/Retry-After/schema/type").asText()).isEqualTo("integer");
        }
        var matchingGroups = groups.stream().filter(group -> group.getPathsToMatch().stream()
                        .anyMatch(pattern -> new org.springframework.util.AntPathMatcher().match(pattern, PATH)))
                .map(GroupedOpenApi::getGroup).toList();
        assertThat(matchingGroups).containsExactly("attempts-v2");
        var summary = json.readTree(mvc.perform(get("/api/v1/api-summary")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(summary.path("groups").findValuesAsText("specUrl")).contains("/v3/api-docs/attempts-v2");
    }

    @Test
    void defaultOffLeavesTheControllerAndServiceUnregisteredWithoutDownloadConfiguration() {
        new ApplicationContextRunner().withUserConfiguration(OfflinePackageDownloadController.class,
                        OfflinePackageDownloadServiceImpl.class)
                .run(context -> assertThat(context).doesNotHaveBean(OfflinePackageDownloadController.class)
                        .doesNotHaveBean(OfflinePackageDownloadService.class).doesNotHaveBean(OfflinePackageDownloadProperties.class));
    }

    @Test
    void enablingRequiresExplicitValidBounds() {
        var auth = new AuthRateLimitProperties();
        auth.setKeySecret("test-only-offline-download-quota-signing-material");
        var enabled = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
                .withUserConfiguration(OfflinePackageDownloadController.class, OfflinePackageDownloadServiceImpl.class)
                .withBean(OfflinePackageService.class, () -> mock(OfflinePackageService.class))
                .withBean(AuthenticatedSubjectResolver.class, () -> mock(AuthenticatedSubjectResolver.class))
                .withBean(AuthRateLimitStore.class, () -> mock(AuthRateLimitStore.class))
                .withBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new)
                .withBean(AuthRateLimitProperties.class, () -> auth)
                .withPropertyValues(OfflinePackageDownloadProperties.ENABLED + "=true");
        enabled.run(context -> assertThat(context.getStartupFailure()).hasStackTraceContaining("requestsPerWindow"));
        enabled.withPropertyValues("quizmaker.attempts.offline-download.max-items=12",
                        "quizmaker.attempts.offline-download.max-package-bytes=32768",
                        "quizmaker.attempts.offline-download.requests-per-window=5",
                        "quizmaker.attempts.offline-download.window-seconds=60")
                .run(context -> assertThat(context).hasSingleBean(OfflinePackageDownloadController.class)
                        .hasSingleBean(OfflinePackageDownloadService.class));
    }
}
