package uk.gegc.quizmaker.features.live.api;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.CsvSource;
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.method.HandlerMethod;
import uk.gegc.quizmaker.features.attempt.api.ResponseAcceptanceJsonConfig;
import uk.gegc.quizmaker.features.auth.application.AuthSessionMetricsService;
import uk.gegc.quizmaker.features.auth.application.AuthSessionService;
import uk.gegc.quizmaker.features.live.application.LiveEventSubscription;
import uk.gegc.quizmaker.features.live.application.LiveEventTransport;
import uk.gegc.quizmaker.features.auth.infra.security.CustomOAuth2UserService;
import uk.gegc.quizmaker.features.auth.infra.security.OAuth2AuthenticationFailureHandler;
import uk.gegc.quizmaker.features.auth.infra.security.OAuth2AuthenticationSuccessHandler;
import uk.gegc.quizmaker.features.auth.infra.security.OAuth2AuthorizationRequestContextRepository;
import uk.gegc.quizmaker.features.auth.infra.security.OAuth2LoginAuthorizationRequestResolver;
import uk.gegc.quizmaker.features.live.application.LiveAdmissionService;
import uk.gegc.quizmaker.features.live.application.LiveMembershipService;
import uk.gegc.quizmaker.features.live.application.LiveResponseService;
import uk.gegc.quizmaker.features.live.application.LiveCurrentQuestionService;
import uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent;
import uk.gegc.quizmaker.features.live.application.LiveResumeService;
import uk.gegc.quizmaker.features.live.application.LiveRosterService;
import uk.gegc.quizmaker.features.live.application.LiveStandingsService;
import uk.gegc.quizmaker.features.live.config.LiveJoinProperties;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveMembershipEnd;
import uk.gegc.quizmaker.features.live.domain.model.LiveResponseException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRosterException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress.Phase;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.Mode;
import uk.gegc.quizmaker.shared.api.docs.ApiDiscoveryController;
import uk.gegc.quizmaker.shared.api.docs.ApiDocumentationService;
import uk.gegc.quizmaker.shared.config.CorsConfig;
import uk.gegc.quizmaker.shared.config.OpenApiConfig;
import uk.gegc.quizmaker.shared.config.OpenApiGroupConfig;
import uk.gegc.quizmaker.shared.config.SecurityConfig;
import uk.gegc.quizmaker.shared.util.TrustedProxyUtil;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static uk.gegc.quizmaker.features.live.api.LiveAdmissionController.GRANT_HEADER;

@WebMvcTest(controllers = {LiveAdmissionController.class, LiveMembershipController.class, LiveResponseController.class,
        LiveResumeController.class, LiveRosterController.class, LiveStandingsController.class,
        LiveCurrentQuestionController.class, LiveEventStreamController.class, ApiDiscoveryController.class})
@TestPropertySource(properties = {LiveJoinProperties.ENABLED + "=true", LiveMembershipService.HTTP_ENABLED + "=true",
        LiveResponseService.HTTP_ENABLED + "=true", LiveResumeService.HTTP_ENABLED + "=true",
        LiveStandingsService.HTTP_ENABLED + "=true", LiveRosterService.HTTP_ENABLED + "=true",
        "quizmaker.live.sse.enabled=true", "quizmaker.live.outbox.enabled=true"})
@Import({SecurityConfig.class, CorsConfig.class, LiveAdmissionErrorHandler.class, LiveMembershipErrorHandler.class,
        LiveJoinJsonConfig.class, LiveRequestPrivacy.class,
        LiveResumeErrorHandler.class, LiveRosterErrorHandler.class, LiveStandingsErrorHandler.class, OpenApiConfig.class, OpenApiGroupConfig.class,
        ApiDocumentationService.class, SpringDocConfiguration.class, SpringDocWebMvcConfiguration.class,
        MultipleOpenApiSupportConfiguration.class, LiveAdmissionOpenApiContractTest.DocConfig.class})
class LiveAdmissionOpenApiContractTest {
    private static final String PATH = LiveAdmissionController.PREFIX + "/{sessionId}/join";
    private static final String RECONNECT = LiveAdmissionController.PREFIX + "/{sessionId}/reconnect";
    private static final String LEAVE = LiveAdmissionController.PREFIX + "/{sessionId}/leave";
    private static final String REMOVE = LiveAdmissionController.PREFIX + "/{sessionId}/memberships/{membershipId}/remove";
    private static final String RESPONSE = LiveAdmissionController.PREFIX + "/{sessionId}/responses";
    private static final String SNAPSHOT = LiveAdmissionController.PREFIX + "/{sessionId}/snapshot";
    private static final String RESUME = LiveAdmissionController.PREFIX + "/{sessionId}/resume";
    private static final String HOST_RESUME = LiveAdmissionController.PREFIX + "/{sessionId}/host/{quizId}/resume";
    private static final String ROSTER = LiveAdmissionController.PREFIX + "/{sessionId}/roster";
    private static final String HOST_ROSTER = LiveAdmissionController.PREFIX + "/{sessionId}/host/{quizId}/roster";
    private static final LiveRosterService.Paging FIRST_ROSTER_PAGE = new LiveRosterService.Paging(0, 50, null);
    private static final String CURSOR_HEADER = "X-Live-Resume-Cursor";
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
    @MockitoBean LiveMembershipService memberships;
    @MockitoBean LiveResponseService responses;
    @MockitoBean LiveResumeService resumes;
    @MockitoBean LiveCurrentQuestionService currentQuestions;
    @MockitoBean LiveRosterService rosters;
    @MockitoBean LiveStandingsService standings;
    @MockitoBean LiveEventSubscription subscriptions;
    @MockitoBean AuthSessionService authSessions;
    @MockitoBean AuthSessionMetricsService authMetrics;
    @MockitoBean TrustedProxyUtil proxy;
    @MockitoBean CustomOAuth2UserService oauthUsers;
    @MockitoBean OAuth2AuthenticationSuccessHandler oauthSuccess;
    @MockitoBean OAuth2AuthenticationFailureHandler oauthFailure;
    @MockitoBean OAuth2LoginAuthorizationRequestResolver oauthResolver;
    @MockitoBean OAuth2AuthorizationRequestContextRepository oauthRequests;

    @Test void rosterIsOptInAndBothRoutesRequireAuthentication() throws Exception {
        new ApplicationContextRunner().withUserConfiguration(LiveRosterController.class)
                .withPropertyValues(LiveJoinProperties.ENABLED + "=true")
                .withBean(LiveRosterService.class, () -> rosters)
                .run(context -> assertThat(context).doesNotHaveBean(LiveRosterController.class));
        mvc.perform(get(ROSTER, SESSION).header(GRANT_HEADER, GRANT)).andExpect(status().isUnauthorized());
        mvc.perform(get(HOST_ROSTER, SESSION, UUID.randomUUID())).andExpect(status().isUnauthorized());
        verifyNoInteractions(rosters);
    }

    @Test void liveStreamIsOptInAndPublishesTheAuthorizedSseContract() throws Exception {
        new ApplicationContextRunner().withUserConfiguration(LiveEventStreamController.class)
                .withPropertyValues(LiveJoinProperties.ENABLED + "=true", LiveResumeService.HTTP_ENABLED + "=true",
                        "quizmaker.live.outbox.enabled=true")
                .withBean(LiveEventSubscription.class, () -> subscriptions)
                .run(context -> assertThat(context).doesNotHaveBean(LiveEventStreamController.class));
        for (String path : List.of(LiveEventStreamController.PARTICIPANT, LiveEventStreamController.HOST)) {
            mvc.perform(get(path, SESSION, UUID.randomUUID()).accept(MediaType.TEXT_EVENT_STREAM))
                    .andExpect(status().isUnauthorized()).andExpect(content().contentTypeCompatibleWith("application/problem+json"));
            mvc.perform(get(path, SESSION, UUID.randomUUID()).with(request -> {
                request.setDispatcherType(DispatcherType.ASYNC);
                return request;
            }).accept(MediaType.TEXT_EVENT_STREAM)).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(subscriptions);

        var docs = json.readTree(mvc.perform(get("/v3/api-docs/live")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        var participant = docs.path("paths").path(LiveEventStreamController.PARTICIPANT).path("get");
        assertThat(participant.path("operationId").asText()).isEqualTo("streamLiveParticipantEvents");
        assertThat(participant.path("security").get(0).has("bearerAuth")).isTrue();
        assertThat(participant.path("parameters")).anySatisfy(parameter -> {
            assertThat(parameter.path("name").asText()).isEqualTo(GRANT_HEADER);
            assertThat(parameter.path("required").asBoolean()).isTrue();
        });
        var stream = participant.at("/responses/200/content/text~1event-stream");
        assertThat(stream.at("/schema/$ref").asText()).isEqualTo("#/components/schemas/LiveStreamEvent");
        assertThat(docs.path("paths").path(LiveEventStreamController.HOST).at("/get/operationId").asText())
                .isEqualTo("streamLiveHostEvents");
        assertThat(docs.at("/components/schemas/LiveStreamEvent/properties").fieldNames())
                .toIterable().containsExactlyInAnyOrder("eventId", "sequence", "formatVersion", "type");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void streamFrameAndAuthorizationArePrivateWhenAnOpenStreamCompletesOffThread(boolean host) throws Exception {
        String bearer = "synthetic-stream-bearer";
        String strayQuery = "synthetic-stream-cursor";
        UUID eventId = UUID.randomUUID();
        UUID quiz = UUID.randomUUID();
        var subscription = new java.util.concurrent.atomic.AtomicReference<LiveEventSubscription.Sink>();
        var principal = User.withUsername("stream-log-viewer").password("unused").authorities("ROLE_USER").build();
        when(authSessions.authenticateAccessToken(bearer)).thenReturn(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        org.mockito.stubbing.Answer<Runnable> open = call -> {
            LiveEventSubscription.Sink sink = call.getArgument(call.getArguments().length - 1);
            subscription.set(sink);
            sink.ready();
            sink.event(new LiveEventTransport.Event(eventId, 2L, 1, LiveEventTransport.Type.ROUND_STATE_CHANGED));
            return () -> {};
        };
        if (host) {
            when(subscriptions.host(org.mockito.ArgumentMatchers.eq(quiz), org.mockito.ArgumentMatchers.eq(SESSION),
                    org.mockito.ArgumentMatchers.eq(bearer), org.mockito.ArgumentMatchers.any())).thenAnswer(open);
        } else {
            when(subscriptions.participant(org.mockito.ArgumentMatchers.eq(SESSION), org.mockito.ArgumentMatchers.eq(bearer),
                    org.mockito.ArgumentMatchers.eq(GRANT), org.mockito.ArgumentMatchers.any())).thenAnswer(open);
        }
        var dispatcher = mvc.getDispatcherServlet();
        var logger = (Logger) LoggerFactory.getLogger(dispatcher.getClass());
        var asyncLogger = (Logger) LoggerFactory.getLogger(org.springframework.web.context.request.async.WebAsyncManager.class);
        var level = logger.getLevel();
        var asyncLevel = asyncLogger.getLevel();
        var details = dispatcher.isEnableLoggingRequestDetails();
        var appender = new ListAppender<ILoggingEvent>();
        var context = logger.getLoggerContext();
        var completionLogReached = new java.util.concurrent.atomic.AtomicBoolean();
        // Observe the debug call before the privacy filter drops it, without saving the message.
        var probe = new ch.qos.logback.classic.turbo.TurboFilter() {
            @Override public ch.qos.logback.core.spi.FilterReply decide(org.slf4j.Marker marker, Logger source,
                    Level severity, String message, Object[] arguments, Throwable failure) {
                if (source == asyncLogger && severity == Level.DEBUG && message != null
                        && message.startsWith("Async result set for ") && message.contains(SESSION.toString())) {
                    completionLogReached.set(true);
                }
                return ch.qos.logback.core.spi.FilterReply.NEUTRAL;
            }
        };
        var writer = java.util.concurrent.Executors.newSingleThreadExecutor();
        context.getTurboFilterList().add(0, probe);
        appender.start();
        logger.addAppender(appender);
        asyncLogger.addAppender(appender);
        logger.setLevel(Level.TRACE);
        asyncLogger.setLevel(Level.DEBUG);
        dispatcher.setEnableLoggingRequestDetails(true);
        try {
            var route = host ? get("/live" + LiveEventStreamController.HOST, SESSION, quiz).contextPath("/live")
                    : get(LiveEventStreamController.PARTICIPANT, SESSION).header(GRANT_HEADER, GRANT);
            var result = mvc.perform(route.header("Authorization", "Bearer " + bearer)
                            .queryParam("cursor", strayQuery).accept(MediaType.TEXT_EVENT_STREAM))
                    .andExpect(status().isOk()).andExpect(request().asyncStarted()).andReturn();
            assertThat(result.getResponse().getContentAsString()).contains(eventId.toString());
            writer.submit(subscription.get()::close).get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(completionLogReached).isTrue();
            mvc.perform(asyncDispatch(result)).andExpect(status().isOk());
            assertThat(appender.list).isNotEmpty().allSatisfy(entry ->
                    assertThat(entry.getFormattedMessage()).doesNotContain(bearer, GRANT, strayQuery,
                            SESSION.toString(), quiz.toString(), eventId.toString()));
        } finally {
            writer.shutdownNow();
            dispatcher.setEnableLoggingRequestDetails(details);
            logger.setLevel(level);
            asyncLogger.setLevel(asyncLevel);
            logger.detachAppender(appender);
            asyncLogger.detachAppender(appender);
            appender.stop();
            context.getTurboFilterList().remove(probe);
        }
    }

    @ParameterizedTest
    @CsvSource({"DEBUG,false", "DEBUG,true", "TRACE,false", "TRACE,true"})
    void rosterContinuationHidesBearerAndPageVersionInSecurityAndMvcLogs(String level, boolean details) throws Exception {
        String bearer = "synthetic-roster-authorization-log-probe";
        String version = "7".repeat(64);
        String headerControl = "visible-roster-header";
        String pseudonym = "Player 00123456789abcdefabc";
        UUID quiz = UUID.randomUUID();
        var auth = User.withUsername("roster-log-viewer").password("unused").authorities("ROLE_USER").build();
        when(authSessions.authenticateAccessToken(bearer))
                .thenReturn(UsernamePasswordAuthenticationToken.authenticated(auth, null, auth.getAuthorities()));
        var firstPage = new LiveRosterService.Paging(0, 1, null);
        var nextPage = new LiveRosterService.Paging(1, 1, version);
        when(rosters.participant(SESSION, GRANT, firstPage)).thenReturn(new LiveRosterService.ParticipantRoster(
                LiveRosterService.Visibility.INDIVIDUAL, null, new LiveRosterService.Page<>(version, 1,
                List.of(new LiveRosterService.ParticipantEntry(pseudonym, true)))));
        when(rosters.participant(SESSION, GRANT, nextPage)).thenReturn(new LiveRosterService.ParticipantRoster(
                LiveRosterService.Visibility.INDIVIDUAL, null, new LiveRosterService.Page<>(version, null,
                List.of(new LiveRosterService.ParticipantEntry(pseudonym, false)))));
        when(rosters.host(quiz, SESSION, firstPage)).thenReturn(new LiveRosterService.HostRoster(Mode.INDIVIDUAL, null,
                new LiveRosterService.Page<>(version, 1, List.of(new LiveRosterService.HostEntry(pseudonym, null)))));
        when(rosters.host(quiz, SESSION, nextPage)).thenReturn(new LiveRosterService.HostRoster(Mode.INDIVIDUAL, null,
                new LiveRosterService.Page<>(version, null, List.of(new LiveRosterService.HostEntry(pseudonym, null)))));

        var dispatcher = mvc.getDispatcherServlet();
        var loggers = List.of((Logger) LoggerFactory.getLogger(dispatcher.getClass()),
                (Logger) LoggerFactory.getLogger(FilterChainProxy.class));
        var originalLevels = loggers.stream().map(Logger::getLevel).toList();
        var originalAdditivity = loggers.stream().map(Logger::isAdditive).toList();
        boolean originalDetails = dispatcher.isEnableLoggingRequestDetails();
        var thread = Thread.currentThread();
        var captured = new ListAppender<ILoggingEvent>() {
            @Override protected void append(ILoggingEvent event) {
                if (Thread.currentThread() == thread) {
                    event.prepareForDeferredProcessing();
                    super.append(event);
                }
            }
        };
        captured.start();
        try {
            for (String path : List.of(ROSTER.replace("{sessionId}", SESSION.toString()),
                    HOST_ROSTER.replace("{sessionId}", SESSION.toString()).replace("{quizId}", quiz.toString()))) {
                boolean participant = !path.contains("/host/");
                var firstRequest = get(path).queryParam("limit", "1").header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer);
                if (participant) firstRequest.header(GRANT_HEADER, GRANT);
                var first = json.readTree(mvc.perform(firstRequest)
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
                var continuation = URI.create(path + "?offset=" + first.path("nextOffset").asInt()
                        + "&limit=1&%76ersion=" + first.path("version").asText());
                loggers.forEach(logger -> {
                    logger.addAppender(captured);
                    logger.setAdditive(false);
                    logger.setLevel(Level.toLevel(level));
                });
                dispatcher.setEnableLoggingRequestDetails(details);
                var nextRequest = get(continuation).header("authorization", "Bearer " + bearer)
                        .header("X-Roster-Log-Control", headerControl);
                if (participant) nextRequest.header(GRANT_HEADER, GRANT);
                mvc.perform(nextRequest)
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.version").value(first.path("version").asText()))
                        .andExpect(jsonPath("$.nextOffset").doesNotExist());
                loggers.forEach(logger -> logger.detachAppender(captured));
            }
            verify(authSessions, times(4)).authenticateAccessToken(bearer);
            verify(rosters).participant(SESSION, GRANT, nextPage);
            verify(rosters).host(quiz, SESSION, nextPage);
            var mvcMessages = captured.list.stream().filter(event -> event.getLoggerName().equals(loggers.get(0).getName()))
                    .map(ILoggingEvent::getFormattedMessage).toList();
            var securityMessages = captured.list.stream().filter(event -> event.getLoggerName().equals(loggers.get(1).getName()))
                    .map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(mvcMessages.stream().filter(message -> message.startsWith("GET "))).hasSize(2);
            assertThat(securityMessages.stream().filter(message -> message.startsWith("Securing GET "))).hasSize(2);
            if (details && level.equals("TRACE")) {
                assertThat(mvcMessages.stream().filter(message -> message.contains(headerControl))).hasSize(2);
            }
            assertSoftly(softly -> {
                softly.assertThat(mvcMessages.stream().anyMatch(message -> message.contains(bearer)))
                        .as("MVC never logs the authorization value").isFalse();
                softly.assertThat(mvcMessages.stream().anyMatch(message -> message.contains(version)))
                        .as("MVC never logs the returned page version").isFalse();
                softly.assertThat(securityMessages.stream().anyMatch(message -> message.contains(version) || message.contains(bearer)))
                        .as("Security never logs either request value").isFalse();
            });
        } finally {
            dispatcher.setEnableLoggingRequestDetails(originalDetails);
            for (int i = 0; i < loggers.size(); i++) {
                var logger = loggers.get(i);
                logger.detachAppender(captured);
                logger.setLevel(originalLevels.get(i));
                logger.setAdditive(originalAdditivity.get(i));
            }
            captured.stop();
        }
    }

    @Test @WithMockUser
    void rosterSerializesOnlyTheFieldsAllowedForEachViewAndDisablesCaching() throws Exception {
        String pseudonym = "Player 00123456789abcdefabc";
        String version = "1".repeat(64);
        UUID quiz = UUID.randomUUID();
        when(rosters.host(quiz, SESSION, FIRST_ROSTER_PAGE))
                .thenReturn(new LiveRosterService.HostRoster(Mode.TEAM, false,
                        new LiveRosterService.Page<>(version, null, List.of(new LiveRosterService.HostEntry(pseudonym, 2)))));
        mvc.perform(get(HOST_ROSTER, SESSION, quiz)).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("private")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().json("""
                        {"mode":"TEAM","locked":false,"version":"%s",
                         "entries":[{"pseudonym":"%s","teamNumber":2}]}
                        """.formatted(version, pseudonym), true));
        when(rosters.participant(SESSION, GRANT, FIRST_ROSTER_PAGE))
                .thenReturn(new LiveRosterService.ParticipantRoster(LiveRosterService.Visibility.SELF, null,
                        new LiveRosterService.Page<>(version, null, List.of(new LiveRosterService.ParticipantEntry(pseudonym, true)))));
        mvc.perform(get(ROSTER, SESSION).header(GRANT_HEADER, GRANT)).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().json("""
                        {"visibility":"SELF","version":"%s","entries":[{"pseudonym":"%s","self":true}]}
                        """.formatted(version, pseudonym), true));
    }

    @Test @WithMockUser
    void rosterRejectsDuplicatePageParametersAndReturnsBoundedNonEnumeratingProblems() throws Exception {
        mvc.perform(get(ROSTER, SESSION).param("limit", "1", "2")).andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        verifyNoInteractions(rosters);
        for (var reason : List.of(LiveRosterException.Reason.NOT_FOUND, LiveRosterException.Reason.CONFLICT,
                LiveRosterException.Reason.UNAVAILABLE)) {
            doThrow(new LiveRosterException(reason)).when(rosters).participant(SESSION, GRANT, FIRST_ROSTER_PAGE);
            int expected = switch (reason) {
                case NOT_FOUND -> 404;
                case CONFLICT -> 409;
                default -> 503;
            };
            mvc.perform(get(ROSTER, SESSION).header(GRANT_HEADER, GRANT)).andExpect(status().is(expected))
                    .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                    .andExpect(jsonPath("$.entries").doesNotExist())
                    .andExpect(jsonPath("$.version").doesNotExist());
        }
    }

    @ParameterizedTest @WithMockUser
    @EnumSource(value = DispatcherType.class, names = {"REQUEST", "ERROR"})
    void rosterProtectsSingleAndDuplicateGrantsInDetailedDispatcherTrace(DispatcherType dispatch) throws Exception {
        String grant = "P".repeat(43);
        String duplicate = "Q".repeat(43);
        String visibleHeader = "roster-trace-control";
        String version = "2".repeat(64);
        var nextPage = new LiveRosterService.Paging(1, 1, version);
        when(rosters.participant(SESSION, grant, FIRST_ROSTER_PAGE)).thenReturn(new LiveRosterService.ParticipantRoster(
                LiveRosterService.Visibility.INDIVIDUAL, null, new LiveRosterService.Page<>(version, 1,
                List.of(new LiveRosterService.ParticipantEntry("Player 00123456789abcdefabc", true)))));
        when(rosters.participant(SESSION, grant, nextPage)).thenReturn(new LiveRosterService.ParticipantRoster(
                LiveRosterService.Visibility.INDIVIDUAL, null, new LiveRosterService.Page<>(version, null,
                List.of(new LiveRosterService.ParticipantEntry("Player 11123456789abcdefabc", false)))));
        when(rosters.participant(SESSION, null, nextPage))
                .thenThrow(new LiveRosterException(LiveRosterException.Reason.NOT_FOUND));
        var first = json.readTree(mvc.perform(get(ROSTER, SESSION).header(GRANT_HEADER, grant))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());

        var dispatcher = mvc.getDispatcherServlet();
        var logger = (Logger) LoggerFactory.getLogger(dispatcher.getClass());
        var previousLevel = logger.getLevel();
        boolean previousAdditivity = logger.isAdditive();
        boolean previousDetails = dispatcher.isEnableLoggingRequestDetails();
        var thread = Thread.currentThread();
        var captured = new ListAppender<ILoggingEvent>() {
            @Override protected void append(ILoggingEvent event) {
                if (Thread.currentThread() == thread) {
                    event.prepareForDeferredProcessing();
                    super.append(event);
                }
            }
        };
        captured.start();
        logger.addAppender(captured);
        logger.setAdditive(false);
        logger.setLevel(Level.TRACE);
        dispatcher.setEnableLoggingRequestDetails(true);
        try {
            for (boolean duplicated : List.of(false, true)) {
                var request = get(ROSTER, SESSION).queryParam("offset", first.path("nextOffset").asText())
                        .queryParam("limit", "1").queryParam("version", first.path("version").asText())
                        .header("X-Roster-Trace-Control", visibleHeader).header("x-live-join-grant", grant)
                        .with(mockRequest -> {
                            mockRequest.setDispatcherType(dispatch);
                            return mockRequest;
                        });
                if (duplicated) request.header(GRANT_HEADER, duplicate);
                var result = mvc.perform(request);
                if (duplicated) {
                    result.andExpect(status().isNotFound()).andExpect(jsonPath("$.entries").doesNotExist());
                } else {
                    result.andExpect(status().isOk()).andExpect(jsonPath("$.entries[0].self").value(false));
                }
            }
            verify(rosters).participant(SESSION, grant, nextPage);
            verify(rosters).participant(SESSION, null, nextPage);
            var messages = captured.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages.stream().filter(message -> message.contains("GET ") && message.contains(visibleHeader)))
                    .as("DispatcherServlet logged detailed headers for both continuation requests").hasSize(2);
            assertThat(messages.stream().anyMatch(message -> message.contains(grant) || message.contains(duplicate)))
                    .as("Detailed dispatcher logs omit both grant values").isFalse();
        } finally {
            dispatcher.setEnableLoggingRequestDetails(previousDetails);
            logger.detachAppender(captured);
            logger.setLevel(previousLevel);
            logger.setAdditive(previousAdditivity);
            captured.stop();
        }
    }

    @Test @WithMockUser
    void rosterOperationsAndDistinctPageTypesAreDocumentedInLive() throws Exception {
        var spec = json.readTree(mvc.perform(get("/v3/api-docs/live")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        var paths = spec.path("paths");
        for (var route : List.of(ROSTER, HOST_ROSTER)) {
            boolean participant = route.equals(ROSTER);
            var operation = paths.path(route).path("get");
            assertThat(operation.path("operationId").asText())
                    .isEqualTo(participant ? "getLiveParticipantRoster" : "getLiveHostRoster");
            assertThat(operation.path("security").path(0).has("bearerAuth")).isTrue();
            assertThat(operation.at("/responses/200/content/application~1json/schema/$ref").asText())
                    .endsWith(participant ? "/ParticipantLiveRoster" : "/HostLiveRoster");
            assertThat(operation.at("/responses/404/content/application~1problem+json/schema/$ref").asText())
                    .endsWith("/RosterProblem");
        }
        var schemas = spec.path("components").path("schemas");
        for (String name : List.of("ParticipantLiveRoster", "HostLiveRoster")) {
            var schema = schemas.path(name);
            assertThat(schema.path("required")).anyMatch(field -> field.asText().equals("entries"));
            assertThat(schema.path("properties").path("entries").path("maxItems").asInt()).isEqualTo(100);
        }
        var participantFields = new ArrayList<String>();
        schemas.path("ParticipantLiveRosterEntry").path("properties").fieldNames().forEachRemaining(participantFields::add);
        assertThat(participantFields).containsExactlyInAnyOrder("pseudonym", "self");
        var hostFields = new ArrayList<String>();
        schemas.path("HostLiveRosterEntry").path("properties").fieldNames().forEachRemaining(hostFields::add);
        assertThat(hostFields).containsExactlyInAnyOrder("pseudonym", "teamNumber");
    }

    @Test void standingsRequireAuthenticationAndStayDisabledByDefault() throws Exception {
        new ApplicationContextRunner().withUserConfiguration(LiveStandingsController.class)
                .withPropertyValues(LiveJoinProperties.ENABLED + "=true")
                .withBean(LiveStandingsService.class, () -> standings)
                .run(context -> assertThat(context).doesNotHaveBean(LiveStandingsController.class));
        mvc.perform(get(LiveAdmissionController.PREFIX + "/{sessionId}/standings", SESSION).header(GRANT_HEADER, GRANT))
                .andExpect(status().isUnauthorized()).andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        verifyNoInteractions(standings);
    }

    @Test @WithMockUser
    void hiddenStandingsOmitEntriesVersionAndContainNoPrivateData() throws Exception {
        var paging = new LiveStandingsService.Paging(0, 50, null);
        when(standings.participant(SESSION, GRANT, paging))
                .thenReturn(new LiveStandingsService.Page(LiveStandingsService.Visibility.HIDDEN, null, null, List.of()));
        mvc.perform(get(LiveAdmissionController.PREFIX + "/{sessionId}/standings", SESSION).header(GRANT_HEADER, GRANT))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().json("{\"visibility\":\"HIDDEN\"}", true));
        when(standings.participant(SESSION, GRANT, paging))
                .thenThrow(new LiveAdmissionException(LiveAdmissionException.Reason.NOT_FOUND));
        mvc.perform(get(LiveAdmissionController.PREFIX + "/{sessionId}/standings", SESSION).header(GRANT_HEADER, GRANT))
                .andExpect(status().isNotFound()).andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.detail").value("Live standings are unavailable"));
    }

    @Test @WithMockUser
    void standingsPublicationRejectsATrailingDocumentBeforeInvokingTheCommand() throws Exception {
        UUID quiz = UUID.randomUUID();
        String version = "a".repeat(64);
        String path = LiveAdmissionController.PREFIX + "/{sessionId}/host/{quizId}/standings/publish";
        String command = """
                {"commandId":"%s","previewVersion":"%s"}
                """.formatted(COMMAND, version);
        when(standings.publish(quiz, SESSION, COMMAND, version)).thenReturn("b".repeat(64));

        mvc.perform(post(path, SESSION, quiz).contentType(MediaType.APPLICATION_JSON).content(command + "{}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.detail").value("Invalid standings request"));
        verifyNoInteractions(standings);

        mvc.perform(post(path, SESSION, quiz).contentType(MediaType.APPLICATION_JSON).content(command))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value("b".repeat(64)));
        verify(standings).publish(quiz, SESSION, COMMAND, version);
    }

    @Test @WithMockUser
    void liveOpenApiNamesTheStandingsRoutesAndResponseTypes() throws Exception {
        String base = LiveAdmissionController.PREFIX + "/{sessionId}";
        var response = mvc.perform(get("/v3/api-docs/live")).andExpect(status().isOk()).andReturn().getResponse();
        var spec = json.readTree(response.getContentAsString());
        assertThat(spec.path("paths").path(base + "/standings").path("get").path("operationId").asText())
                .isEqualTo("getLiveParticipantStandings");
        assertThat(spec.path("paths").path(base + "/host/{quizId}/standings/publish").path("post")
                .path("operationId").asText()).isEqualTo("publishLiveHostStandings");
        var schemas = spec.path("components").path("schemas");
        assertThat(schemas.has("ParticipantStandings")).isTrue();
        assertThat(schemas.has("HostStandings")).isTrue();
        assertThat(schemas.path("StandingEntry").path("properties").has("tieTimeMicros")).isTrue();
        assertThat(schemas.path("StandingEntry").path("properties").has("membershipId")).isFalse();
    }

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

    @Test void roundResponsesAreDarkByDefaultAndRequireAuthentication() throws Exception {
        new ApplicationContextRunner().withUserConfiguration(LiveResponseController.class)
                .withPropertyValues(LiveJoinProperties.ENABLED + "=true")
                .withBean(LiveResponseService.class, () -> responses)
                .run(context -> assertThat(context).doesNotHaveBean(LiveResponseController.class));
        mvc.perform(post(RESPONSE, SESSION).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(responses);
    }

    @Test void resumeIsOptInAndRequiresAuthenticationForBothRoles() throws Exception {
        new ApplicationContextRunner().withUserConfiguration(LiveResumeController.class)
                .withPropertyValues(LiveJoinProperties.ENABLED + "=true")
                .withBean(LiveResumeService.class, () -> resumes)
                .run(context -> assertThat(context).doesNotHaveBean(LiveResumeController.class));
        mvc.perform(get(SNAPSHOT, SESSION)).andExpect(status().isUnauthorized());
        mvc.perform(post(HOST_RESUME, SESSION, UUID.randomUUID())).andExpect(status().isUnauthorized());
        mvc.perform(options(RESUME, SESSION).header(HttpHeaders.ORIGIN, "http://localhost:5173")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Authorization, " + GRANT_HEADER + ", " + CURSOR_HEADER))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, containsString(CURSOR_HEADER)));
        verifyNoInteractions(resumes);
    }

    @Test void currentQuestionUsesTheExistingLiveGatesAndRequiresAuthentication() throws Exception {
        var gates = List.of(LiveJoinProperties.ENABLED, LiveResumeService.HTTP_ENABLED, LiveResponseService.HTTP_ENABLED);
        for (var disabled : gates) {
            var enabled = gates.stream().filter(gate -> !gate.equals(disabled)).map(gate -> gate + "=true")
                    .toArray(String[]::new);
            new ApplicationContextRunner().withUserConfiguration(LiveCurrentQuestionController.class)
                    .withPropertyValues(enabled)
                    .withBean(LiveCurrentQuestionService.class, () -> currentQuestions)
                    .run(context -> assertThat(context).doesNotHaveBean(LiveCurrentQuestionController.class));
        }
        mvc.perform(get(LiveCurrentQuestionController.PATH, SESSION, 2, UUID.randomUUID()).header(GRANT_HEADER, GRANT))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        verifyNoInteractions(currentQuestions);
    }

    @Test @WithMockUser void currentQuestionOpenApiDescribesEveryTextPresentationAndError() throws Exception {
        mvc.perform(get("/api/v1/api-summary")).andExpect(status().isOk())
                .andExpect(content().string(containsString("/v3/api-docs/live")));
        for (String path : List.of("/v3/api-docs/live", "/v3/api-docs")) {
            var doc = json.readTree(mvc.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            var route = doc.path("paths").path(LiveCurrentQuestionController.PATH).path("get");
            assertThat(route.path("operationId").asText()).isEqualTo("getLiveCurrentQuestion");
            assertThat(route.path("description").asText()).contains(
                    "integer id as gapId", "answer text as answer in response.answers", "send its text",
                    "FILL_GAP option UUIDs are for display");
            assertThat(doc.at("/components/schemas/LiveQuestionGap/properties/id/description").asText())
                    .contains("as gapId");
            assertThat(doc.at("/components/schemas/LiveQuestionFillGap/properties/options/description").asText())
                    .contains("selected text as answer");
            assertThat(route.path("security")).anyMatch(requirement -> requirement.has("bearerAuth"));
            assertThat(route.path("parameters")).anySatisfy(parameter -> {
                assertThat(parameter.path("name").asText()).isEqualTo(GRANT_HEADER);
                assertThat(parameter.path("in").asText()).isEqualTo("header");
                assertThat(parameter.path("required").asBoolean()).isTrue();
            });
            assertThat(route.at("/responses/200/content/application~1json/schema/$ref").asText())
                    .endsWith("/LiveCurrentQuestion");
            var example = route.at("/responses/200/content/application~1json/example");
            assertThat(example.at("/content/kind").asText()).isEqualTo("TRUE_FALSE");
            for (var code : List.of("400", "401", "404", "503")) {
                assertThat(route.at("/responses/" + code + "/content/application~1problem+json/schema/$ref").asText())
                        .endsWith("/LiveResumeProblem");
            }
            var question = doc.at("/components/schemas/LiveCurrentQuestion");
            assertThat(question.path("properties").path("type").path("enum"))
                    .extracting(JsonNode::asText)
                    .containsExactlyInAnyOrder("TRUE_FALSE", "MCQ_SINGLE", "MCQ_MULTI", "FILL_GAP", "OPEN", "COMPLIANCE");
            assertThat(question.path("properties").path("content").path("$ref").asText()).endsWith("/LiveCurrentQuestionContent");
            var union = doc.at("/components/schemas/LiveCurrentQuestionContent");
            assertThat(union.at("/discriminator/propertyName").asText()).isEqualTo("kind");
            assertThat(union.path("oneOf")).hasSize(5);
            for (var variant : union.path("oneOf")) {
                var model = doc.at(variant.path("$ref").asText().substring(1));
                assertThat(model.path("required")).anyMatch(field -> field.asText().equals("kind"));
                assertThat(model.at("/properties/kind/enum")).hasSize(1);
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"DEBUG,false,plain", "DEBUG,true,plain", "TRACE,false,plain", "TRACE,true,plain",
            "DEBUG,false,encoded", "DEBUG,true,encoded", "TRACE,false,encoded", "TRACE,true,encoded",
            "DEBUG,true,normalized", "TRACE,true,normalized"})
    @WithMockUser void currentQuestionKeepsPrivateIdsOutOfMvcDiagnostics(String level, boolean detailed,
                                                                         String spelling) throws Exception {
        boolean encoded = !spelling.equals("plain");
        boolean normalized = spelling.equals("normalized");
        UUID item = normalized ? UUID.fromString("1-2-3-4-5") : UUID.randomUUID();
        String sessionSegment = normalized ? "%20" + questionPathId(SESSION, true) + "%20" : questionPathId(SESSION, encoded);
        String itemSegment = normalized ? "1-2-3-4-5" : questionPathId(item, encoded);
        String prompt = "Synthetic prompt visible only to the authorized caller";
        when(currentQuestions.read(SESSION, 2, item, GRANT)).thenReturn(
                new LiveCurrentQuestionService.Question(1, 2, item, LiveCurrentQuestionService.Format.TRUE_FALSE,
                        prompt, new ParticipantContent.TrueFalse()));
        when(currentQuestions.read(SESSION, 3, item, GRANT)).thenThrow(
                new LiveAdmissionException(LiveAdmissionException.Reason.NOT_FOUND));
        when(currentQuestions.read(SESSION, 4, item, GRANT)).thenThrow(
                new LiveAdmissionException(LiveAdmissionException.Reason.UNAVAILABLE));
        var loggers = List.of((Logger) LoggerFactory.getLogger(mvc.getDispatcherServlet().getClass()),
                (Logger) LoggerFactory.getLogger(HandlerMethod.class),
                (Logger) LoggerFactory.getLogger("org.springframework.web.servlet.mvc.method.annotation.HttpEntityMethodProcessor"),
                (Logger) LoggerFactory.getLogger("org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping"));
        var levels = loggers.stream().map(Logger::getLevel).toList();
        var captured = new ListAppender<ILoggingEvent>();
        captured.start();
        boolean details = mvc.getDispatcherServlet().isEnableLoggingRequestDetails();
        mvc.getDispatcherServlet().setEnableLoggingRequestDetails(detailed);
        loggers.forEach(logger -> { logger.addAppender(captured); logger.setLevel(Level.toLevel(level)); });
        try {
            String route = (encoded ? "/api/v2/l%69ve" : "/api/v2/live")
                    + "/sessions/" + sessionSegment + "/rounds/{roundVersion}/items/" + itemSegment;
            mvc.perform(get(URI.create(route.replace("{roundVersion}", "2"))).header(GRANT_HEADER, GRANT))
                    .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("private")))
                    .andExpect(jsonPath("$.itemId").value(item.toString()))
                    .andExpect(jsonPath("$.questionText").value(prompt)).andExpect(jsonPath("$.content.kind").value("TRUE_FALSE"));
            for (int version : List.of(3, 4)) {
                var uri = URI.create(route.replace("{roundVersion}", Integer.toString(version)));
                mvc.perform(get(uri).header(GRANT_HEADER, GRANT))
                        .andExpect(status().is(version == 3 ? 404 : 503))
                        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                        .andExpect(jsonPath("$.instance").value(uri.getRawPath()))
                        .andExpect(jsonPath("$.questionText").doesNotExist());
            }
            mvc.perform(get(URI.create(route.replace("{roundVersion}", "not-a-version"))).header(GRANT_HEADER, GRANT))
                    .andExpect(status().isBadRequest()).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
            var messages = captured.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages).anyMatch(message -> message.contains("Completed 200"));
            assertThat(messages).anyMatch(message -> message.contains("Completed 404"));
            assertThat(messages).anyMatch(message -> message.contains("Writing [LiveCurrentQuestion[redacted]]"));
            assertThat(messages).noneMatch(message -> message.contains(prompt) || message.contains(GRANT)
                    || message.contains(SESSION.toString()) || message.contains(item.toString())
                    || message.contains(sessionSegment) || message.contains(itemSegment));
            verify(currentQuestions).read(SESSION, 2, item, GRANT);
        } finally {
            for (int i = 0; i < loggers.size(); i++) {
                loggers.get(i).detachAppender(captured);
                loggers.get(i).setLevel(levels.get(i));
            }
            mvc.getDispatcherServlet().setEnableLoggingRequestDetails(details);
            captured.stop();
        }
    }

    private static String questionPathId(UUID id, boolean encoded) {
        String value = id.toString();
        return encoded ? "%%%02X%s".formatted((int) value.charAt(0), value.substring(1)) : value;
    }

    @Test @WithMockUser void resumeOpenApiUsesNamedModelsAndAnOptionalHeader() throws Exception {
        mvc.perform(get("/api/v1/api-summary")).andExpect(status().isOk())
                .andExpect(content().string(containsString("/v3/api-docs/live")));
        for (String path : List.of("/v3/api-docs/live", "/v3/api-docs")) {
            var doc = json.readTree(mvc.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            var route = doc.path("paths").path(RESUME).path("post");
            assertThat(route.path("operationId").asText()).isEqualTo("resumeLiveParticipantState");
            assertThat(route.at("/responses/200/content/application~1json/schema/$ref").asText())
                    .endsWith("/LiveResumeResult");
            assertThat(route.at("/responses/404/content/application~1problem+json/schema/$ref").asText())
                    .endsWith("/LiveResumeProblem");
            assertThat(route.path("parameters")).anySatisfy(parameter -> {
                assertThat(parameter.path("name").asText()).isEqualTo(CURSOR_HEADER);
                assertThat(parameter.path("in").asText()).isEqualTo("header");
                assertThat(parameter.path("required").asBoolean()).isFalse();
            });
            assertThat(doc.at("/components/schemas/LiveResumeResult/properties/events/maxItems").asInt()).isEqualTo(64);
            assertThat(doc.at("/components/schemas/LiveResumeEvent/properties/formatVersion/minimum").isNumber()).isTrue();
            assertThat(doc.at("/components/schemas/LiveResumeEvent/properties/formatVersion/maximum").asInt()).isEqualTo(1);
            assertThat(doc.at("/components/schemas/LiveSnapshot/properties/round/$ref").asText()).endsWith("/LiveSnapshotRound");
            assertThat(doc.at("/components/schemas/LiveCursor/properties/expiresAt/format").asText()).isEqualTo("date-time");
            assertThat(doc.path("paths").path(HOST_RESUME).path("post").path("operationId").asText())
                    .isEqualTo("resumeLiveHostState");
        }
    }

    @ParameterizedTest
    @CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void snapshotAndResumeKeepIdentifiersAndCredentialsOutOfDetailedLogs(boolean host, boolean resume) throws Exception {
        String bearer = "synthetic-live-recovery-bearer";
        String sent = "C".repeat(66);
        String returned = "D".repeat(66);
        UUID quiz = UUID.randomUUID();
        UUID missing = UUID.randomUUID();
        UUID item = UUID.randomUUID();
        UUID event = UUID.randomUUID();
        var principal = User.withUsername("live-recovery-log-viewer").password("unused").authorities("ROLE_USER").build();
        when(authSessions.authenticateAccessToken(bearer)).thenReturn(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        var failure = new LiveAdmissionException(LiveAdmissionException.Reason.NOT_FOUND);
        var mode = resume ? LiveResumeService.Mode.REPLAY : LiveResumeService.Mode.SNAPSHOT;
        var round = new LiveResumeService.Round(1, item, Instant.EPOCH, Instant.EPOCH.plusSeconds(30), null,
                host ? null : true);
        var result = new LiveResumeService.Result(mode, new LiveResumeService.Snapshot(1, 2, Phase.OPEN, round),
                new LiveResumeService.Cursor(returned, Instant.EPOCH.plusSeconds(900)), resume
                        ? List.of(new LiveEventTransport.Event(event, 2, 1, LiveEventTransport.Type.ROUND_STATE_CHANGED))
                        : List.of());
        String cursor = resume ? sent : null;
        if (host) {
            when(resumes.host(quiz, SESSION, cursor)).thenReturn(result);
            when(resumes.host(quiz, missing, cursor)).thenThrow(failure);
        } else {
            when(resumes.participant(SESSION, GRANT, cursor)).thenReturn(result);
            when(resumes.participant(missing, GRANT, cursor)).thenThrow(failure);
        }
        var dispatcher = mvc.getDispatcherServlet();
        var handlerLog = (Logger) LoggerFactory.getLogger(HandlerMethod.class);
        var loggers = List.of((Logger) LoggerFactory.getLogger(dispatcher.getClass()), handlerLog,
                (Logger) LoggerFactory.getLogger(FilterChainProxy.class),
                (Logger) LoggerFactory.getLogger("org.springframework.web.servlet.mvc.method.annotation.HttpEntityMethodProcessor"));
        var levels = loggers.stream().map(Logger::getLevel).toList();
        var additivities = loggers.stream().map(Logger::isAdditive).toList();
        boolean details = dispatcher.isEnableLoggingRequestDetails();
        Thread requestThread = Thread.currentThread();
        var captured = new ListAppender<ILoggingEvent>() {
            @Override protected void append(ILoggingEvent event) {
                if (Thread.currentThread() == requestThread) super.append(event);
            }
        };
        var argumentCalls = new java.util.concurrent.atomic.AtomicInteger();
        var probe = new ch.qos.logback.classic.turbo.TurboFilter() {
            @Override public ch.qos.logback.core.spi.FilterReply decide(org.slf4j.Marker marker, Logger source,
                    Level severity, String message, Object[] arguments, Throwable throwable) {
                if (Thread.currentThread() == requestThread && source == handlerLog && severity == Level.TRACE
                        && message != null && message.startsWith("Arguments:")) argumentCalls.incrementAndGet();
                return ch.qos.logback.core.spi.FilterReply.NEUTRAL;
            }
        };
        var context = handlerLog.getLoggerContext();
        context.getTurboFilterList().add(0, probe);
        captured.start();
        loggers.forEach(logger -> { logger.addAppender(captured); logger.setLevel(Level.TRACE); logger.setAdditive(false); });
        dispatcher.setEnableLoggingRequestDetails(true);
        try {
            String route = LiveAdmissionController.PREFIX + "/";
            String operation = (host ? "/host/" + questionPathId(quiz, true) : "") + (resume ? "/resume" : "/snapshot");
            var okUri = URI.create(route + questionPathId(SESSION, host) + operation);
            var missingUri = URI.create(route + questionPathId(missing, host) + operation);
            var okRequest = (resume ? post(okUri) : get(okUri)).header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer);
            var missingRequest = (resume ? post(missingUri) : get(missingUri))
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer);
            if (!host) {
                okRequest.header(GRANT_HEADER, GRANT);
                missingRequest.header(GRANT_HEADER, GRANT);
            }
            if (resume) {
                okRequest.header(CURSOR_HEADER, sent);
                missingRequest.header(CURSOR_HEADER, sent);
            }
            var response = mvc.perform(okRequest).andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", containsString("no-store")))
                    .andExpect(jsonPath("$.snapshot.round.openItemId").value(item.toString()))
                    .andReturn().getResponse();
            var payload = json.readTree(response.getContentAsString());
            String actual = payload.at("/cursor/token").asText();
            assertThat(actual).isEqualTo(returned);
            assertThat(payload.path("mode").asText()).isEqualTo(mode.name());
            if (resume) assertThat(payload.at("/events/0/eventId").asText()).isEqualTo(event.toString());
            else assertThat(payload.path("events")).isEmpty();
            mvc.perform(missingRequest)
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.snapshot").doesNotExist())
                    .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                    .andExpect(jsonPath("$.instance").value(missingUri.getRawPath()));
            if (host) verify(resumes).host(quiz, SESSION, cursor);
            else verify(resumes).participant(SESSION, GRANT, cursor);
            assertThat(argumentCalls.get()).isGreaterThanOrEqualTo(2);
            var messages = captured.list.stream().map(ILoggingEvent::getFormattedMessage)
                    .map(message -> message.toLowerCase(java.util.Locale.ROOT)).toList();
            assertThat(messages).anyMatch(message -> message.contains("completed 200"));
            assertThat(messages).anyMatch(message -> message.contains("completed 404"));
            assertThat(messages).anyMatch(message -> message.contains("writing [liveresumeresult["
                    + mode.name().toLowerCase(java.util.Locale.ROOT) + "]]"));
            for (String privateValue : List.of(actual, sent, GRANT, bearer, SESSION.toString(), missing.toString(),
                    quiz.toString(), questionPathId(SESSION, host), questionPathId(missing, host), questionPathId(quiz, host),
                    item.toString(), event.toString())) {
                assertThat(messages.stream().anyMatch(message -> message.contains(privateValue.toLowerCase(java.util.Locale.ROOT))))
                        .as("Detailed logs omit private recovery values").isFalse();
            }
        } finally {
            for (int i = 0; i < loggers.size(); i++) {
                loggers.get(i).detachAppender(captured);
                loggers.get(i).setLevel(levels.get(i));
                loggers.get(i).setAdditive(additivities.get(i));
            }
            dispatcher.setEnableLoggingRequestDetails(details);
            context.getTurboFilterList().remove(probe);
            captured.stop();
        }
    }

    @Test @WithMockUser void resumeTreatsRepeatedCursorHeadersAsUnusable() throws Exception {
        when(resumes.participant(SESSION, GRANT, "")).thenReturn(new LiveResumeService.Result(
                LiveResumeService.Mode.SNAPSHOT, new LiveResumeService.Snapshot(1, 0, Phase.LOBBY, null),
                new LiveResumeService.Cursor("D".repeat(66), Instant.EPOCH.plusSeconds(900)), List.of()));
        mvc.perform(post(RESUME, SESSION).header(GRANT_HEADER, GRANT).header(CURSOR_HEADER, "A".repeat(66), "B".repeat(66)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("SNAPSHOT"));
        verify(resumes).participant(SESSION, GRANT, "");
    }

    @Test @WithMockUser void roundResponseParsesBoundedCommandsAndReturnsOnlyTheReceipt() throws Exception {
        UUID item = UUID.randomUUID();
        String answer = "{\"type\":\"TRUE_FALSE\",\"answer\":true}";
        String request = """
                {"commandId":"%s","roundNumber":1,"expectedRoundVersion":2,"itemId":"%s","response":%s}
                """.formatted(COMMAND, item, answer);
        for (String bad : List.of(request + " {}", request.replace("true", "true,\"answer\":false"),
                request.replace("\"roundNumber\":1", "\"roundNumber\":1.2"),
                request + " ".repeat(LiveResponseService.MAX_REQUEST_BYTES))) {
            mvc.perform(post(RESPONSE, SESSION).header(GRANT_HEADER, GRANT)
                            .contentType(MediaType.APPLICATION_JSON).content(bad))
                    .andExpect(status().isBadRequest()).andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        }
        verifyNoInteractions(responses);
        var command = new LiveResponseService.Command(COMMAND, 1, 2, item, json.readTree(answer));
        UUID received = UUID.randomUUID();
        when(responses.submit(SESSION, command, GRANT))
                .thenReturn(new LiveResponseService.Acknowledgement(received, 1, 2, item, Instant.EPOCH));
        when(responses.submit(SESSION, command, null))
                .thenThrow(new LiveResponseException(LiveResponseException.Reason.NOT_FOUND));
        mvc.perform(post(RESPONSE, SESSION).header(GRANT_HEADER, GRANT).contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(content().json("""
                        {"responseId":"%s","roundNumber":1,"roundVersion":2,"itemId":"%s","receivedAt":"1970-01-01T00:00:00Z"}
                        """.formatted(received, item), org.springframework.test.json.JsonCompareMode.STRICT));
        mvc.perform(post(RESPONSE, SESSION).header(GRANT_HEADER, GRANT, GRANT)
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").doesNotExist());
    }

    @ParameterizedTest @WithMockUser
    @ValueSource(strings = {"", "null"})
    void roundResponseMissingBodiesReturnOnlyThePublicProblem(String body) throws Exception {
        mvc.perform(post(RESPONSE, SESSION).header(GRANT_HEADER, GRANT)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.detail").value("Invalid Live response command"))
                .andExpect(jsonPath("$.parseError").doesNotExist())
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("LiveResponseController"))));
        verifyNoInteractions(responses);
    }

    @Test void membershipRoutesRequireExplicitActivationAndAuthentication() throws Exception {
        new ApplicationContextRunner().withUserConfiguration(LiveMembershipController.class)
                .withPropertyValues(LiveJoinProperties.ENABLED + "=true")
                .withBean(LiveMembershipService.class, () -> memberships)
                .run(context -> assertThat(context).doesNotHaveBean(LiveMembershipController.class));
        mvc.perform(post(RECONNECT, SESSION).header(GRANT_HEADER, GRANT))
                .andExpect(status().isUnauthorized()).andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        mvc.perform(post(REMOVE, SESSION, UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized()).andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        verifyNoInteractions(memberships);
    }

    @Test @WithMockUser void reconnectReturnsOnlyMembershipFactsAndDuplicateHeadersAreDenied() throws Exception {
        UUID id = UUID.randomUUID();
        when(memberships.reconnect(SESSION, GRANT)).thenReturn(new LiveMembershipService.ActiveMembership(id, Instant.EPOCH, 0));
        when(memberships.reconnect(SESSION, null)).thenThrow(new LiveAdmissionException(LiveAdmissionException.Reason.NOT_FOUND));
        mvc.perform(post(RECONNECT, SESSION).header(GRANT_HEADER, GRANT)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(content().json("""
                        {"membershipId":"%s","admittedAt":"1970-01-01T00:00:00Z","version":0}
                        """.formatted(id), org.springframework.test.json.JsonCompareMode.STRICT));
        mvc.perform(post(RECONNECT, SESSION).header(GRANT_HEADER, GRANT, GRANT)).andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.instance").value(RECONNECT.replace("{sessionId}", SESSION.toString())))
                .andExpect(jsonPath("$.code").doesNotExist());
    }

    @Test @WithMockUser void membershipCommandsValidatePayloadsAndUseTheTypedConflict() throws Exception {
        String valid = """
                {"commandId":"%s","expectedVersion":0}
                """.formatted(COMMAND);
        mvc.perform(post(LEAVE, SESSION).header(GRANT_HEADER, GRANT).contentType(MediaType.APPLICATION_JSON).content(valid + " {}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(LEAVE, SESSION).header(GRANT_HEADER, GRANT).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isBadRequest());
        mvc.perform(post(LEAVE, SESSION).header(GRANT_HEADER, GRANT).contentType(MediaType.APPLICATION_JSON)
                        .content(valid.replace("\"expectedVersion\":0", "\"expectedVersion\":0.25")))
                .andExpect(status().isBadRequest());
        mvc.perform(post(LEAVE, SESSION).header(GRANT_HEADER, GRANT).contentType(MediaType.APPLICATION_JSON)
                        .content(valid.replace("\"expectedVersion\":0", "\"expectedVersion\":-1")))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(memberships);

        var command = new LiveMembershipService.Command(COMMAND, 0);
        UUID id = UUID.randomUUID();
        when(memberships.leave(SESSION, command, GRANT))
                .thenReturn(new LiveMembershipService.EndedMembership(id, 1, LiveMembershipEnd.LEFT, Instant.EPOCH));
        mvc.perform(post(LEAVE, SESSION).header(GRANT_HEADER, GRANT).contentType(MediaType.APPLICATION_JSON).content(valid))
                .andExpect(status().isOk()).andExpect(jsonPath("$.membershipId").value(id.toString()))
                .andExpect(jsonPath("$.state").value("LEFT")).andExpect(jsonPath("$.version").value(1));

        UUID quiz = UUID.randomUUID();
        when(memberships.remove(quiz, SESSION, id, command))
                .thenThrow(new LiveAdmissionException(LiveAdmissionException.Reason.COMMAND_CONFLICT));
        mvc.perform(post(REMOVE, SESSION, id).contentType(MediaType.APPLICATION_JSON).content("""
                        {"commandId":"%s","expectedVersion":0,"quizId":"%s"}
                        """.formatted(COMMAND, quiz)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COMMAND_CONFLICT"));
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
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").doesNotExist())
                .andExpect(jsonPath("$.instance").value(PATH.replace("{sessionId}", SESSION.toString())));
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
                .andExpect(jsonPath("$.instance").value(PATH.replace("{sessionId}", SESSION.toString())))
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
    }

    @Test @WithMockUser void rateLimitUsesRetryAfter() throws Exception {
        when(admissions.join(SESSION, COMMAND, GRANT)).thenThrow(
                new LiveAdmissionException(LiveAdmissionException.Reason.RATE_LIMITED, 9));
        mvc.perform(post(PATH, SESSION).header(GRANT_HEADER, GRANT).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isTooManyRequests()).andExpect(header().string("Retry-After", "9"));
    }

    @Test void discoveryAndGroupDescribeTheSameLiveOperations() throws Exception {
        mvc.perform(get("/api/v1/api-summary")).andExpect(status().isOk())
                .andExpect(jsonPath("$.groups[?(@.group == 'live')].specUrl", hasItem("/v3/api-docs/live")));
        var grouped = json.readTree(mvc.perform(get("/v3/api-docs/live")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        var all = json.readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        var paths = grouped.path("paths");
        var actualPaths = new java.util.ArrayList<String>();
        paths.fieldNames().forEachRemaining(actualPaths::add);
        assertThat(actualPaths).containsExactlyInAnyOrder(PATH, RECONNECT, LEAVE, REMOVE, RESPONSE, SNAPSHOT, RESUME,
                HOST_RESUME, ROSTER, HOST_ROSTER, LiveCurrentQuestionController.PATH,
                LiveEventStreamController.PARTICIPANT, LiveEventStreamController.HOST,
                LiveAdmissionController.PREFIX + "/{sessionId}/host/{quizId}/snapshot",
                LiveAdmissionController.PREFIX + "/{sessionId}/standings",
                LiveAdmissionController.PREFIX + "/{sessionId}/host/{quizId}/standings",
                LiveAdmissionController.PREFIX + "/{sessionId}/host/{quizId}/standings/publish");
        var operation = paths.path(PATH).path("post");
        assertThat(operation.path("operationId").asText()).isEqualTo("joinLiveSession");
        assertThat(operation.path("description").asText())
                .contains("only rounds opened after the admission commits", "no score or tie time");
        assertThat(operation.path("responses").path("409").path("description").asText())
                .contains("CLOSED for a finished session");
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
        for (String path : List.of(RECONNECT, LEAVE, REMOVE)) {
            var lifecycle = paths.path(path).path("post");
            assertThat(lifecycle.path("operationId").asText()).isNotBlank()
                    .isEqualTo(all.path("paths").path(path).path("post").path("operationId").asText());
            assertThat(lifecycle.path("security").get(0).has("bearerAuth")).isTrue();
            for (String response : List.of("400", "401", "404", "503")) {
                assertThat(lifecycle.path("responses").path(response).path("content").has("application/problem+json"))
                        .as("%s %s", path, response).isTrue();
            }
            assertThat(lifecycle.path("responses").path("200").path("content").path("application/json")
                    .path("schema").path("$ref").asText()).endsWith(path.equals(RECONNECT)
                            ? "/LiveReconnectAcknowledgement" : "/LiveMembershipEndAcknowledgement");
        }
        var schemas = grouped.path("components").path("schemas");
        var response = paths.path(RESPONSE).path("post");
        assertThat(response.path("operationId").asText()).isEqualTo("submitLiveRoundResponse");
        assertThat(all.path("paths").path(RESPONSE).path("post").path("operationId")).isEqualTo(response.path("operationId"));
        assertThat(response.path("security").get(0).has("bearerAuth")).isTrue();
        for (String status : List.of("400", "401", "404", "409", "503")) {
            assertThat(response.path("responses").path(status).path("content").has("application/problem+json")).isTrue();
        }
        for (var specification : List.of(grouped, all)) {
            var models = specification.path("components").path("schemas");
            var joinResponses = specification.path("paths").path(PATH).path("post").path("responses");
            for (String status : List.of("400", "401", "404", "409", "429", "503")) {
                String model = status.equals("409") ? "LiveJoinConflict" : "LiveJoinProblem";
                assertThat(joinResponses.path(status).path("content").path("application/problem+json")
                        .path("schema").path("$ref").asText()).isEqualTo("#/components/schemas/" + model);
                assertThat(models.path(model).path("properties").path("instance").path("format").asText())
                        .isEqualTo("uri-reference");
            }
            var union = models.path("LiveResponseRequest").path("properties").path("response");
            assertThat(union.path("oneOf").size()).isEqualTo(9);
            assertThat(union.path("discriminator").path("propertyName").asText()).isEqualTo("type");
            assertThat(union.path("discriminator").path("mapping").size()).isEqualTo(9);
            assertThat(union.path("oneOf")).allSatisfy(variant -> {
                String ref = variant.path("$ref").asText();
                assertThat(ref).startsWith("#/components/schemas/");
                var model = models.path(ref.substring(ref.lastIndexOf('/') + 1));
                assertThat(model.path("properties").path("type").path("enum")).hasSize(1);
                assertThat(model.path("required").toString()).contains("\"type\"");
            });
            assertThat(models.path("LiveRoundResponseAcknowledgement").path("required").size()).isEqualTo(5);
        }
        for (String problemType : List.of("LiveMembershipProblem", "LiveMembershipConflict")) {
            assertThat(schemas.path(problemType).path("properties").path("instance").path("format").asText())
                    .isEqualTo("uri-reference");
        }
        for (String requestType : List.of("LiveLeaveRequest", "LiveRemoveRequest")) {
            assertThat(schemas.path(requestType).path("properties").path("expectedVersion").path("minimum").asInt(-1))
                    .isZero();
        }
    }
}
