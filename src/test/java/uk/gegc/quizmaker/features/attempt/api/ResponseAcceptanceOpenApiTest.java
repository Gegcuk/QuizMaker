package uk.gegc.quizmaker.features.attempt.api;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.core.configuration.MultipleOpenApiSupportConfiguration;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.HttpEntityMethodProcessor;
import uk.gegc.quizmaker.features.attempt.api.dto.AttemptFormResponse;
import uk.gegc.quizmaker.features.attempt.application.AttemptDeliveryService;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService;
import uk.gegc.quizmaker.features.attempt.application.AccommodationInspectionService;
import uk.gegc.quizmaker.features.attempt.application.PracticeHintService;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands;
import uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.ParticipantForm;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent;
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

@WebMvcTest(controllers = {PracticeHintController.class, ResponseAcceptanceController.class, ResponseBatchController.class,
        PublicPracticeStartController.class, FormalExamStartController.class, FormalExamOpportunityController.class,
        AccommodatedExamController.class, AccommodationInspectionController.class,
        ApiDiscoveryController.class})
@TestPropertySource(properties = {"quizmaker.attempts.practice-feedback-enabled=true", "quizmaker.attempts.response-acceptance-enabled=true",
        "quizmaker.attempts.response-batch-enabled=true", "quizmaker.attempts.practice-flow-enabled=true",
        "quizmaker.attempts.formal-exam-flow-enabled=true", "quizmaker.attempts.accommodation-api-enabled=true"})
@Import({SecurityConfig.class, ResponseBatchErrorHandler.class, ResponseBatchJsonConfig.class, ResponseAcceptanceErrorHandler.class, ResponseAcceptanceJsonConfig.class, OpenApiConfig.class, OpenApiGroupConfig.class, ApiDocumentationService.class,
        SpringDocConfiguration.class, SpringDocWebMvcConfiguration.class, MultipleOpenApiSupportConfiguration.class,
        ResponseAcceptanceOpenApiTest.DocConfig.class})
class ResponseAcceptanceOpenApiTest {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SpringDocConfigProperties.class)
    static class DocConfig { }
    @MockitoBean PracticeHintService hints;
    @MockitoBean AttemptStartService starts;
    @MockitoBean AccommodationInspectionService inspections;
    @MockitoBean uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService opportunities;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired List<org.springdoc.core.models.GroupedOpenApi> groups;
    @MockitoBean uk.gegc.quizmaker.features.attempt.application.ResponseAcceptanceService responses;
    @MockitoBean uk.gegc.quizmaker.features.attempt.application.ResponseBatchAcceptanceService batches;
    @MockitoBean AuthSessionService authSessions;
    @MockitoBean AuthSessionMetricsService authMetrics;
    @MockitoBean(name = "corsConfigurationSource") org.springframework.web.cors.CorsConfigurationSource cors;
    @MockitoBean uk.gegc.quizmaker.shared.util.TrustedProxyUtil proxy;
    @MockitoBean CustomOAuth2UserService oauthUsers;
    @MockitoBean OAuth2AuthenticationSuccessHandler oauthSuccess;
    @MockitoBean OAuth2AuthenticationFailureHandler oauthFailure;
    @MockitoBean OAuth2LoginAuthorizationRequestResolver oauthResolver;
    @MockitoBean OAuth2AuthorizationRequestContextRepository oauthRequests;
    static final String PATH = "/api/v2/attempts/{attemptId}/responses";
    static final String EXAM_OPPORTUNITY = "/api/v2/attempts/assignments/{assignmentId}/formal/opportunity";
    static final String ACCOMMODATION = "/api/v2/attempts/assignments/{assignmentId}/formal/accommodation";
    static final String INSPECTION = "/api/v2/attempts/{attemptId}/accommodation";

    @Test void accommodationOperationsArePrivateAndDiscoverable() throws Exception {
        var matcher = new org.springframework.util.AntPathMatcher();
        for (var path : List.of(ACCOMMODATION + "/preview", ACCOMMODATION + "/start", INSPECTION)) {
            assertThat(groups.stream().filter(g -> g.getPathsToMatch().stream().anyMatch(p -> matcher.match(p, path))))
                    .extracting(org.springdoc.core.models.GroupedOpenApi::getGroup).containsExactly("attempts-v2");
            mvc.perform(path.equals(INSPECTION) ? get(path, UUID.randomUUID())
                    : post(path, UUID.randomUUID()).contentType("application/json").content("{}"))
                    .andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(starts, inspections);
        for (var doc : List.of("/v3/api-docs", "/v3/api-docs/attempts-v2")) {
            var spec = json.readTree(mvc.perform(get(doc)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            var paths = spec.path("paths");
            var preview = paths.path(ACCOMMODATION + "/preview").path("post");
            var start = paths.path(ACCOMMODATION + "/start").path("post");
            var inspection = paths.path(INSPECTION).path("get");
            assertThat(preview.at("/responses/200/content/application~1json/schema/$ref").asText()).endsWith("/FormalExamTimingOffer");
            assertThat(start.at("/requestBody/content/application~1json/schema/$ref").asText()).endsWith("/ExamTimeConfirmation");
            assertThat(start.at("/responses/200/content/application~1json/schema/oneOf").toString())
                    .contains("/AccommodatedExamStarted", "/ExamTimingConfirmationRequired");
            var outcome = start.at("/responses/200/content/application~1json");
            assertThat(outcome.at("/schema/type").asText()).isEqualTo("object");
            for (var name : List.of("started", "revised")) {
                var example = outcome.at("/examples/" + name + "/value");
                assertThat(matchesFormSchema(spec, outcome.path("schema"), example, 0)).as(name).isTrue();
            }
            for (var media : List.of(preview.at("/requestBody/content/application~1json"),
                    preview.at("/responses/200/content/application~1json"), start.at("/requestBody/content/application~1json"),
                    inspection.at("/responses/200/content/application~1json"))) {
                assertThat(matchesFormSchema(spec, media.path("schema"), media.path("example"), 0)).isTrue();
            }
            assertThat(inspection.at("/responses/200/content/application~1json/schema/$ref").asText()).endsWith("/ExamAccommodationInspection");
            assertThat(inspection.path("description").asText()).contains("ATTEMPT_ACCOMMODATION_READ");
            for (var operation : List.of(preview, start, inspection)) {
                assertThat(operation.path("security").toString()).contains("bearerAuth");
                for (var code : List.of("400", "401", "404", "422", "503"))
                    assertThat(operation.at("/responses/" + code + "/content/application~1problem+json/schema/$ref").asText()).isNotBlank();
                if (operation != inspection) {
                    assertThat(operation.path("parameters").toString()).contains("Idempotency-Key");
                    assertThat(operation.at("/responses/409/content/application~1problem+json/schema/$ref").asText())
                            .endsWith("/PublicPracticeStartProblem");
                }
            }
            assertThat(spec.at("/components/schemas/ExamAccommodationInspection/properties").fieldNames()).toIterable()
                    .containsExactlyInAnyOrder("version", "source", "overlayVersion", "nominalSeconds", "effectiveDeadline");
            assertThat(spec.at("/components/schemas/FormalExamTiming/properties").fieldNames()).toIterable()
                    .containsExactlyInAnyOrder("version", "nominalSeconds", "availableSeconds", "deadline", "cappedByClose");
        }
    }

    @Test @WithMockUser void accommodationInputsCannotDeclareIdentityGrantsOrTiming() throws Exception {
        var body = json.createObjectNode().put("publicationId", UUID.randomUUID().toString()).put("publicationNumber", 1);
        for (var endpoint : List.of("/preview", "/start")) {
            var request = body.deepCopy();
            if (endpoint.equals("/start")) request.put("offerReference", "a".repeat(64));
            for (var invalid : List.of(request.deepCopy().put("learnerId", "foreign").toString(),
                    request.deepCopy().put("grantId", "foreign").toString(), request.deepCopy().put("duration", 10).toString(),
                    request.deepCopy().put("publicationNumber", 1.5).toString(), request + " {}")) {
                mvc.perform(post(ACCOMMODATION + endpoint, UUID.randomUUID()).contentType("application/json")
                        .header("Idempotency-Key", UUID.randomUUID()).content(invalid))
                        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("START_INVALID_INPUT"));
            }
            mvc.perform(post(ACCOMMODATION + endpoint, UUID.randomUUID()).contentType("application/json").content(request.toString()))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post(ACCOMMODATION + "/start", UUID.randomUUID()).contentType("application/json")
                .header("Idempotency-Key", UUID.randomUUID()).content(body.toString())).andExpect(status().isBadRequest());
        verifyNoInteractions(starts);
    }

    @Test @WithMockUser void accommodationReferencesAndSupportTimingStayOutOfMvcDiagnostics() throws Exception {
        var reference = "a".repeat(64);
        var until = java.time.Instant.parse("2026-12-31T18:00:00Z");
        var duration = java.time.Duration.ofSeconds(2700);
        var offer = new AttemptStartService.ExamTimingOffer(
                new AttemptStartService.ExamTiming(duration, duration, until, false), reference, false);
        when(starts.previewAccommodatedExam(any())).thenReturn(offer);
        when(starts.startAccommodatedExam(any(), anyBoolean())).thenReturn(
                new AttemptStartService.ExamTimingConfirmationRequired(offer));
        when(inspections.inspect(any())).thenReturn(new AccommodationInspectionService.Inspection(
                AccommodationInspectionService.Source.ACCOMMODATION, 1, 2700, until));
        var loggers = List.of((Logger) LoggerFactory.getLogger(HttpEntityMethodProcessor.class),
                (Logger) LoggerFactory.getLogger(org.springframework.web.servlet.mvc.method.annotation.RequestResponseBodyMethodProcessor.class));
        var levels = loggers.stream().map(Logger::getLevel).toList();
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        loggers.forEach(logger -> { logger.addAppender(events); logger.setLevel(Level.TRACE); });
        try {
            var id = UUID.randomUUID();
            var body = json.createObjectNode().put("publicationId", id.toString()).put("publicationNumber", 1);
            var key = UUID.randomUUID();
            mvc.perform(post(ACCOMMODATION + "/preview", id).contentType("application/json")
                    .content(body.toString()).header("Idempotency-Key", key)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.offerReference").value(reference));
            mvc.perform(post(ACCOMMODATION + "/start", id).contentType("application/json")
                    .content(body.put("offerReference", "b".repeat(64)).toString()).header("Idempotency-Key", key))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.offer.offerReference").value(reference));
            mvc.perform(get(INSPECTION, id)).andExpect(status().isOk()).andExpect(jsonPath("$.nominalSeconds").value(2700));
            var messages = events.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages).anyMatch(m -> m.contains("ExamTimeConfirmation[redacted]"))
                    .anyMatch(m -> m.contains("FormalExamTimingOffer[redacted]"))
                    .anyMatch(m -> m.contains("ExamAccommodationInspection[redacted]"))
                    .noneMatch(m -> m.contains(reference) || m.contains("b".repeat(64)) || m.contains("2700"));
        } finally {
            for (int i = 0; i < loggers.size(); i++) {
                loggers.get(i).detachAppender(events);
                loggers.get(i).setLevel(levels.get(i));
            }
            events.stop();
        }
    }

    @Test void formalOpportunityOperationsAreDiscoverableAndDescribePrivateScores() throws Exception {
        for (var path : List.of("/v3/api-docs/attempts-v2", "/v3/api-docs")) {
            var spec = json.readTree(mvc.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            var paths = spec.path("paths");
            assertThat(paths.path(EXAM_OPPORTUNITY).path("get").path("operationId").asText())
                    .isEqualTo("readFormalExamOpportunity");
            assertThat(paths.path(EXAM_OPPORTUNITY + "/risk-offers").path("post").path("operationId").asText())
                    .isEqualTo("offerFormalExamRiskRetake");
            var finalize = paths.path(EXAM_OPPORTUNITY + "/finalize").path("post");
            assertThat(finalize.path("operationId").asText()).isEqualTo("finalizeFormalExamOpportunity");
            assertThat(finalize.path("description").asText()).contains("returns 409 when attempts are exhausted", "pass/fail disclosure");
            assertThat(finalize.at("/responses/409/content/application~1problem+json/schema/$ref").asText())
                    .endsWith("/PublicPracticeStartProblem");
            var opportunity = spec.at("/components/schemas/FormalExamOpportunity");
            assertThat(opportunity.at("/properties/currentScoreBasisPoints/maximum").asInt()).isEqualTo(10_000);
            assertThat(opportunity.at("/properties/canContinue/type").asText()).isEqualTo("boolean");
            assertThat(opportunity.at("/properties/canFinalize/type").asText()).isEqualTo("boolean");
            assertThat(opportunity.path("required").toString()).doesNotContain("\"canContinue\"", "\"canFinalize\"");
        }
        mvc.perform(get("/api/v1/api-summary")).andExpect(status().isOk())
                .andExpect(jsonPath("$.groups[?(@.specUrl == '/v3/api-docs/attempts-v2')]").isNotEmpty());
    }

    @Test @WithMockUser void formalOpportunityOmitsUnavailablePrivateScoreAndDisablesCaching() throws Exception {
        var assignment = UUID.randomUUID();
        var publication = UUID.randomUUID();
        var reference = new uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference(assignment, publication, 1);
        when(opportunities.read(reference)).thenReturn(new uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService.Progress(
                null, 1L, java.time.Instant.parse("2026-12-31T18:00:00Z"), null, null, true, false, null, null));
        mvc.perform(get(EXAM_OPPORTUNITY, assignment).param("publicationId", publication.toString()).param("publicationNumber", "1"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.remainingAttempts").value(1))
                .andExpect(jsonPath("$.currentScoreBasisPoints").doesNotExist());
    }

    @ParameterizedTest
    @MethodSource("malformedOpportunityCommands")
    @WithMockUser
    void malformedOpportunityCommandsAreRejectedBeforeCallingTheService(String endpoint, String body) throws Exception {
        mvc.perform(post(EXAM_OPPORTUNITY + endpoint, UUID.randomUUID())
                        .header("Idempotency-Key", UUID.randomUUID()).contentType("application/json").content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("START_INVALID_INPUT"));
        verifyNoInteractions(opportunities);
    }

    private static Stream<Arguments> malformedOpportunityCommands() {
        String prefix = "{\"publicationId\":\"00000000-0000-0000-0000-000000000001\",\"publicationNumber\":";
        return Stream.of("/finalize", "/risk-offers").flatMap(endpoint -> Stream.of(
                prefix + "1} {", prefix + "1} {}", prefix + "1.9}", prefix + "1,\"finalize\":false}",
                prefix + "1,\"publicationNumber\":2}")
                .map(body -> Arguments.of(endpoint, body)));
    }

    @ParameterizedTest @ValueSource(strings = {"DEBUG", "TRACE"})
    @WithMockUser
    void formalOpportunityResponsesKeepScoreAndOfferOutOfMvcLogs(String level) throws Exception {
        var assignment = UUID.randomUUID();
        var publication = UUID.randomUUID();
        var offer = UUID.randomUUID();
        var reference = new uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference(assignment, publication, 1);
        var close = java.time.Instant.parse("2026-12-31T18:00:00Z");
        var view = new uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService.Progress(
                null, 1L, close, null, null, true, false, 7341,
                new uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService.RiskOffer(offer, close));
        when(opportunities.read(reference)).thenReturn(view);
        when(opportunities.offerRisk(reference)).thenReturn(view);
        when(opportunities.finalizeOpportunity(eq(reference), any(UUID.class))).thenReturn(view);
        var logger = (Logger) LoggerFactory.getLogger(HttpEntityMethodProcessor.class);
        var originalLevel = logger.getLevel();
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        logger.setLevel(Level.valueOf(level));
        try {
            mvc.perform(get(EXAM_OPPORTUNITY, assignment).param("publicationId", publication.toString()).param("publicationNumber", "1"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.currentScoreBasisPoints").value(7341))
                    .andExpect(jsonPath("$.riskOffer.id").value(offer.toString()));
            String body = json.writeValueAsString(new FormalExamOpportunityController.Publication(publication, 1));
            for (var endpoint : List.of("/risk-offers", "/finalize")) {
                mvc.perform(post(EXAM_OPPORTUNITY + endpoint, assignment).contentType("application/json").content(body)
                                .header("Idempotency-Key", UUID.randomUUID()))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.currentScoreBasisPoints").value(7341))
                        .andExpect(jsonPath("$.riskOffer.id").value(offer.toString()));
            }
            var messages = events.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages).noneMatch(l -> l.contains("7341") || l.contains(offer.toString()));
            if ("TRACE".equals(level)) assertThat(messages.stream().filter(l -> l.contains("FormalExamOpportunity[redacted]"))).hasSize(3);
        } finally {
            logger.setLevel(originalLevel);
            logger.detachAppender(events);
            events.stop();
        }
    }
    private static final String BODY = """
            {"formItemId":"00000000-0000-0000-0000-000000000002","expectedStateVersion":1,"response":{"type":"TRUE_FALSE","answer":true}}
            """;

    private static final String BATCH_PATH = "/api/v2/attempts/{attemptId}/responses/batch";
    private static final String BATCH_BODY = """
            {"expectedStateVersion":1,"responses":[{"formItemId":"00000000-0000-0000-0000-000000000002","response":{"type":"TRUE_FALSE","answer":true}}]}
            """;

    private static final String HINT = "/api/v2/attempts/{attemptId}/hints";
    private static final String HINT_BODY = """
            {"formItemId":"00000000-0000-0000-0000-000000000002","expectedStateVersion":1}
            """;

    private static final String PUBLIC_START = "/api/v2/attempts/quizzes/{quizId}";
    private static final String START_BODY = """
            {"quizRevisionId":"00000000-0000-0000-0000-000000000002","publicationVersion":1}
            """;

    @Test void publicPracticeStartRequiresAuthentication() throws Exception {
        mvc.perform(post(PUBLIC_START, UUID.randomUUID()).contentType("application/json")
                .header("Idempotency-Key", "start").content(START_BODY)).andExpect(status().isUnauthorized());
        verifyNoInteractions(starts);
    }

    @Test @WithMockUser void publicPracticeStartRejectsUnexpectedInputBeforeTheService() throws Exception {
        String unknown = START_BODY.replace("\"publicationVersion\":1", "\"publicationVersion\":1,\"participantId\":\"ignored\"");
        mvc.perform(post(PUBLIC_START, UUID.randomUUID()).contentType("application/json")
                .header("Idempotency-Key", "start").content(unknown)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("START_INVALID_INPUT"));
        mvc.perform(post(PUBLIC_START, UUID.randomUUID()).contentType("application/json")
                .header("Idempotency-Key", "start", "repeat").content(START_BODY)).andExpect(status().isBadRequest());
        verifyNoInteractions(starts);
    }

    @Test void publicPracticeStartHasNamedSchemasInExactlyOneGroup() throws Exception {
        for (String spec : List.of("/v3/api-docs", "/v3/api-docs/attempts-v2")) {
            var tree = json.readTree(mvc.perform(get(spec)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString());
            var operation = tree.path("paths").path(PUBLIC_START).path("post");
            assertThat(operation.path("operationId").asText()).isEqualTo("startPublicPracticeAttempt");
            assertThat(operation.at("/requestBody/content/application~1json/schema/$ref").asText())
                    .endsWith("/PublicPracticeStartRequest");
            assertThat(operation.at("/responses/200/content/application~1json/schema/$ref").asText())
                    .endsWith("/PublicPracticeStartAcknowledgement");
            assertThat(operation.at("/responses/503/content/application~1problem+json/schema/$ref").asText())
                    .endsWith("/PublicPracticeStartProblem");
            var acknowledgement = tree.at("/components/schemas/PublicPracticeStartAcknowledgement");
            assertThat(acknowledgement.at("/properties/sectionProgressUrl/type").asText()).isEqualTo("string");
            assertThat(acknowledgement.path("required").toString()).doesNotContain("sectionProgressUrl");
            var sectionReplay = operation.path("responses").path("200").path("content").path("application/json")
                    .path("examples").path("Sectioned start replay").path("value");
            assertThat(sectionReplay.path("sectionProgressUrl").asText())
                    .isEqualTo("/api/v2/attempts/" + sectionReplay.path("attemptId").asText() + "/sections/progress");
            assertThat(operation.path("security").toString()).contains("bearerAuth");
        }
        mvc.perform(get("/api/v1/api-summary")).andExpect(status().isOk())
                .andExpect(jsonPath("$.groups[?(@.specUrl == '/v3/api-docs/attempts-v2')]").isNotEmpty());
        assertThat(groups.stream().filter(group -> group.getPathsToMatch().contains("/api/v2/attempts/**")))
                .extracting(org.springdoc.core.models.GroupedOpenApi::getGroup).containsExactly("attempts-v2");
    }

    @Test void hintRequiresAuthentication() throws Exception {
        mvc.perform(post(HINT, UUID.randomUUID()).contentType("application/json").header("Idempotency-Key", "hint").content(HINT_BODY))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(hints);
    }

    @Test @WithMockUser void hintReturnsOnlyAuthoredTextAndBoundedReceipt() throws Exception {
        var attempt = UUID.randomUUID();
        var item = UUID.fromString("00000000-0000-0000-0000-000000000002");
        var command = new PracticeHintService.Command(attempt, item, 1,
                uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Key.from("hint"));
        when(hints.request(command)).thenReturn(new PracticeHintService.Result(attempt, item, 1, true, "On the Seine"));
        var result = mvc.perform(post(HINT, attempt).header("Idempotency-Key","hint").contentType("application/json").content(HINT_BODY))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.hint").value("On the Seine")).andExpect(jsonPath("$.replayed").value(true))
                .andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(result).fieldNames()).toIterable()
                .containsExactlyInAnyOrder("attemptId", "formItemId", "stateVersion", "replayed", "hint");
        verify(hints).request(command);
    }

    @Test @WithMockUser void invalidHintsCannotReachTheService() throws Exception {
        for (var invalid : List.of("{}", HINT_BODY + "{}", HINT_BODY.replace(":1", ":0"),
                HINT_BODY.replace(":1", ":1.2"), HINT_BODY.replace(":1", ":1,\"override\":true"),
                HINT_BODY.replace(":1", ":1,\"expectedStateVersion\":2"))) {
            mvc.perform(post(HINT, UUID.randomUUID()).header("Idempotency-Key","hint").contentType("application/json").content(invalid))
                    .andExpect(status().isBadRequest()).andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        }
        mvc.perform(post(HINT, UUID.randomUUID()).contentType("application/json").content(HINT_BODY))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(hints);
    }

    @Test @WithMockUser void batchHasTypedAcknowledgementAndUsesOnlyTheNewCommand() throws Exception {
        var attempt=UUID.randomUUID(); var item=UUID.fromString("00000000-0000-0000-0000-000000000002"); var accepted=UUID.randomUUID();
        when(batches.acceptBatch(any())).thenReturn(new uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatch.BatchResult(
                attempt,List.of(new uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatch.AcceptedItem(item,accepted)),2,false));
        String body=mvc.perform(post(BATCH_PATH,attempt).header("Idempotency-Key","batch-key").contentType("application/json").content(BATCH_BODY))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.responses[0].acceptedResponseId").value(accepted.toString())).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("correct","score","explanation","batch-key"); verifyNoInteractions(responses);
        var capture=org.mockito.ArgumentCaptor.forClass(uk.gegc.quizmaker.features.attempt.application.ResponseBatchAcceptanceService.BatchCommand.class);
        verify(batches).acceptBatch(capture.capture()); assertThat(capture.getValue().responses()).hasSize(1);
        assertThat(capture.getValue().expectedStateVersion()).isEqualTo(1);
    }

    @Test void unauthenticatedBatchNeverInvokesTheCommand() throws Exception {
        mvc.perform(post(BATCH_PATH,UUID.randomUUID()).header("Idempotency-Key","batch-key").contentType("application/json").content(BATCH_BODY))
                .andExpect(status().isUnauthorized()); verifyNoInteractions(batches);
    }

    @ParameterizedTest @WithMockUser
    @org.junit.jupiter.params.provider.ValueSource(strings={"{", "{\"expectedStateVersion\":1,\"expectedStateVersion\":1,\"responses\":[]}",
            "{\"expectedStateVersion\":1,\"responses\":[],\"includeCorrectness\":true}",
            "{\"expectedStateVersion\":\"1\",\"responses\":[]}"})
    void malformedBatchIsSanitizedBeforeTheService(String body) throws Exception {
        mvc.perform(post(BATCH_PATH,UUID.randomUUID()).header("Idempotency-Key","batch-key").contentType("application/json").content(body))
                .andExpect(status().isBadRequest()).andExpect(content().contentType("application/problem+json"));
        verifyNoInteractions(batches);
    }

    @ParameterizedTest @WithMockUser
    @org.junit.jupiter.params.provider.ValueSource(strings={"TRUE_FALSE","MCQ_MULTI","FILL_GAP"})
    void semanticBatchResponseValidationUses422RatherThanMalformedRequest(String type) throws Exception {
        var body=json.readTree(BATCH_BODY); var response=json.createObjectNode().put("type",type);
        switch (type) {
            case "TRUE_FALSE" -> response.putNull("answer");
            case "FILL_GAP" -> response.putArray("answers").addObject().put("gapId",0).putNull("answer");
            case "MCQ_MULTI" -> {
                var ids=response.putArray("selectedOptionIds");
                for (int i=0;i<101;i++) ids.add(new UUID(0,i+1).toString());
            }
            default -> throw new AssertionError(type);
        }
        ((com.fasterxml.jackson.databind.node.ObjectNode)body.path("responses").get(0)).set("response",response);
        when(batches.acceptBatch(any())).thenThrow(new uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatchException(
                uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatchException.Reason.INVALID_ITEMS,
                List.of(new uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatchException.ItemError(0,
                        uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatchException.Code.INVALID_RESPONSE))));
        mvc.perform(post(BATCH_PATH,UUID.randomUUID()).header("Idempotency-Key","invalid-response").contentType("application/json").content(body.toString()))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.errors[0].index").value(0))
                .andExpect(jsonPath("$.errors[0].code").value("INVALID_RESPONSE"));
        verify(batches).acceptBatch(any());
    }

    @Test @WithMockUser void batchBodyAndItemLimitsReturn413BeforeInvocation() throws Exception {
        var body=json.readTree(BATCH_BODY); var array=(com.fasterxml.jackson.databind.node.ArrayNode)body.path("responses");
        var first=array.get(0).deepCopy(); for(int i=1;i<=500;i++) array.add(first);
        mvc.perform(post(BATCH_PATH,UUID.randomUUID()).header("Idempotency-Key","key").contentType("application/json").content(body.toString()))
                .andExpect(status().isPayloadTooLarge());
        mvc.perform(post(BATCH_PATH,UUID.randomUUID()).header("Idempotency-Key","key").contentType("application/json")
                .content(" ".repeat(5*1024*1024)+BATCH_BODY)).andExpect(status().isPayloadTooLarge());
        verifyNoInteractions(batches);
    }

    @Test @WithMockUser void exactBatchLimitsHaveSuccessfulControls() throws Exception {
        var attempt=UUID.randomUUID(); var single=json.readTree(BATCH_BODY);
        var many=single.deepCopy(); var responses=(com.fasterxml.jackson.databind.node.ArrayNode)many.path("responses"); responses.removeAll();
        var accepted=new java.util.ArrayList<uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatch.AcceptedItem>();
        for(int i=0;i<500;i++) {
            var item=UUID.randomUUID(); responses.addObject().put("formItemId",item.toString()).putObject("response").put("type","TRUE_FALSE").put("answer",true);
            accepted.add(new uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatch.AcceptedItem(item,UUID.randomUUID()));
        }
        when(batches.acceptBatch(any())).thenReturn(new uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatch.BatchResult(attempt,accepted,501,false));
        mvc.perform(post(BATCH_PATH,attempt).header("Idempotency-Key","maximum").contentType("application/json").content(many.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.responses.length()").value(500));
        var item=UUID.fromString("00000000-0000-0000-0000-000000000002");
        when(batches.acceptBatch(any())).thenReturn(new uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatch.BatchResult(attempt,
                List.of(new uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatch.AcceptedItem(item,UUID.randomUUID())),2,false));
        String exact=" ".repeat(5*1024*1024-BATCH_BODY.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)+BATCH_BODY;
        mvc.perform(post(BATCH_PATH,attempt).header("Idempotency-Key","exact-bytes").contentType("application/json").content(exact))
                .andExpect(status().isOk());
    }

    @Test @WithMockUser void batchErrorEnvelopeContainsOnlyIndexesAndBoundedCodes() throws Exception {
        when(batches.acceptBatch(any())).thenThrow(new uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatchException(
                uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatchException.Reason.INVALID_ITEMS,
                List.of(new uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatchException.ItemError(0,
                        uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatchException.Code.INVALID_RESPONSE))));
        mvc.perform(post(BATCH_PATH,UUID.randomUUID()).header("Idempotency-Key","key").contentType("application/json").content(BATCH_BODY))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.errors[0].index").value(0))
                .andExpect(jsonPath("$.errors[0].code").value("INVALID_RESPONSE"));
    }

    @Test @WithMockUser void batchAppearsInExactlyOneGroupAndApiSummary() throws Exception {
        String path="/api/v2/attempts/{attemptId}/responses/batch";
        var full=json.readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        var grouped=json.readTree(mvc.perform(get("/v3/api-docs/attempts-v2")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(full.path("paths").has(path)).isTrue(); assertThat(grouped.path("paths").has(path)).isTrue();
        assertThat(groups.stream().filter(g -> java.util.Arrays.stream(g.getPathsToMatch().toArray(new String[0]))
                .anyMatch(pattern -> new org.springframework.util.AntPathMatcher().match(pattern,"/api/v2/attempts/id/responses/batch"))).count()).isEqualTo(1);
        assertThat(grouped.path("paths").path(path).path("post").path("responses").has("413")).isTrue();
        assertThat(grouped.path("components").path("schemas").has("AcceptResponseBatchRequest")).isTrue();
        assertThat(grouped.path("components").path("schemas").has("ResponseBatchAcknowledgement")).isTrue();
        assertThat(grouped.path("components").path("schemas").has("ResponseBatchProblem")).isTrue();
        var operation=grouped.path("paths").path(path).path("post");
        var requestExample=operation.path("requestBody").path("content").path("application/json").path("example");
        var responseExample=operation.path("responses").path("200").path("content").path("application/json").path("example");
        assertThat(json.treeToValue(requestExample, uk.gegc.quizmaker.features.attempt.api.dto.AcceptResponseBatchRequest.class).responses()).hasSize(1);
        assertThat(json.treeToValue(responseExample, uk.gegc.quizmaker.features.attempt.api.dto.ResponseBatchAcknowledgement.class).responses()).hasSize(1);

        String summary=mvc.perform(get("/api/v1/api-summary")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(summary).contains("attempts");
    }

    @Test @WithMockUser void typedCommandReturnsOnlyBoundedAcknowledgementAndPassesStableInput() throws Exception {
        var attempt = UUID.randomUUID(); var answer = UUID.randomUUID();
        when(responses.accept(any())).thenReturn(new uk.gegc.quizmaker.features.attempt.application.ResponseAcceptanceService.Result(attempt, answer, 2, false));
        String result = mvc.perform(post(PATH, attempt).header("Idempotency-Key", "exact-key")
                        .contentType("application/json").content(BODY))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.acceptedResponseId").value(answer.toString())).andExpect(jsonPath("$.stateVersion").value(2))
                .andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(result).size()).isEqualTo(4);
        assertThat(result).doesNotContain("correct", "explanation", "score", "response", "exact-key");
        var captured = org.mockito.ArgumentCaptor.forClass(uk.gegc.quizmaker.features.attempt.application.ResponseAcceptanceService.Command.class);
        verify(responses).accept(captured.capture());
        assertThat(captured.getValue().attemptId()).isEqualTo(attempt);
        assertThat(captured.getValue().expectedStateVersion()).isEqualTo(1);
        assertThat(captured.getValue().type()).isEqualTo(QuestionType.TRUE_FALSE);
        assertThat(captured.getValue().response().path("answer").booleanValue()).isTrue();
        assertThat(captured.getValue().toString()).doesNotContain("exact-key", attempt.toString());
    }

    @ParameterizedTest @WithMockUser
    @CsvSource({"UNAUTHENTICATED,401", "NOT_FOUND,404", "STALE,409", "CONFLICT,409", "INACTIVE,409", "IN_PROGRESS,409",
            "EXPIRED,409", "INVALID_INPUT,422", "UNSUPPORTED,422", "CORRUPT,500", "RETRYABLE,503", "UNKNOWN_OUTCOME,503", "UNAVAILABLE,503"})
    void errorCodesAreSanitizedAndDocumented(String reason, int status) throws Exception {
        when(responses.accept(any())).thenThrow(new uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException(
                uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException.Reason.valueOf(reason)));
        String result = mvc.perform(post(PATH, UUID.randomUUID()).header("Idempotency-Key", "private-key")
                        .contentType("application/json").content(BODY))
                .andExpect(status().is(status)).andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("RESPONSE_" + reason))
                .andExpect(jsonPath("$.invalidField").doesNotExist()).andReturn().getResponse().getContentAsString();
        assertThat(result).doesNotContain("private-key", "Exception", "stackTrace", "Response acceptance rejected");
    }

    @Test @WithMockUser void missingKeyBadUuidMalformedUnknownAndOversizedPayloadsNeverCallService() throws Exception {
        mvc.perform(post(PATH, UUID.randomUUID()).contentType("application/json").content(BODY)).andExpect(status().isBadRequest());
        for (String invalid : List.of("{}", BODY.replace("TRUE_FALSE", "MATCHING"), BODY.replace("true", "null"),
                BODY.replace("\"expectedStateVersion\":1,", ""), BODY.replace("\"answer\":true", "\"answer\":{}"),
                BODY.replace("true", "\"true\""), BODY.replace("true", "1"), BODY.replace(":1,", ":1.5,"),
                BODY.replace("true", "true,\"answer\":false"), BODY.replace("true", "true,\"ownerId\":\"private\""),
                BODY.replace("\"type\":\"TRUE_FALSE\",\"answer\":true", "\"type\":\"FILL_GAP\",\"answers\":[{\"gapId\":1,\"answer\":123}]"),
                BODY.replace("\"type\":\"TRUE_FALSE\",\"answer\":true", "\"type\":\"FILL_GAP\",\"answers\":[{\"gapId\":1,\"answer\":true}]"),
                BODY.replace("00000000-0000-0000-0000-000000000002", "1-1-1-1-1"))) {
            mvc.perform(post(PATH, UUID.randomUUID()).header("Idempotency-Key", "key").contentType("application/json").content(invalid))
                    .andExpect(status().isBadRequest()).andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        }
        mvc.perform(post(PATH, "private-invalid-id").header("Idempotency-Key", "key").contentType("application/json").content(BODY))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("Response command could not be accepted"));
        mvc.perform(post(PATH, UUID.randomUUID()).header("Idempotency-Key", "has whitespace").contentType("application/json").content(BODY))
                .andExpect(status().isBadRequest());
        var oversized = json.readTree(BODY); ((com.fasterxml.jackson.databind.node.ObjectNode) oversized).set("response",
                json.createObjectNode().put("type", "MCQ_MULTI").set("selectedOptionIds", json.createArrayNode()));
        for (int i = 0; i < 101; i++) ((com.fasterxml.jackson.databind.node.ArrayNode) oversized.at("/response/selectedOptionIds")).add(UUID.randomUUID().toString());
        mvc.perform(post(PATH, UUID.randomUUID()).header("Idempotency-Key", "key").contentType("application/json").content(oversized.toString()))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(responses);
    }

    @Test @WithMockUser
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void malformedAnswerNeverAppearsInFrameworkDiagnostics(org.springframework.boot.test.system.CapturedOutput output) throws Exception {
        String marker = "response-raw-private-marker";
        var result = mvc.perform(post(PATH, UUID.randomUUID()).header("Idempotency-Key", "key")
                .contentType("application/json").content(BODY.replace("true", "\"" + marker + "\"")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_RESPONSE_REQUEST"))
                .andReturn().getResponse().getContentAsString();
        assertThat(result).doesNotContain(marker);
        assertThat(output.getAll()).doesNotContain(marker);
        verifyNoInteractions(responses);
    }

    @Test void unauthenticatedHttpRequestNeverReachesApplication() throws Exception {
        mvc.perform(post(PATH, UUID.randomUUID()).header("Idempotency-Key", "key").contentType("application/json").content(BODY))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(responses);
    }

    @ParameterizedTest @WithMockUser
    @org.junit.jupiter.params.provider.ValueSource(strings = {"", " Paris ", "Москва 😀"})
    void openTextIsTypedPreservedAndNeverDisclosedByItsAcknowledgement(String text) throws Exception {
        var attempt = UUID.randomUUID(); var accepted = UUID.randomUUID();
        when(responses.accept(any())).thenReturn(new uk.gegc.quizmaker.features.attempt.application.ResponseAcceptanceService.Result(attempt, accepted, 2, false));
        var body = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(BODY);
        body.putObject("response").put("type", "OPEN").put("answer", text);
        var rendered = mvc.perform(post(PATH, attempt).header("Idempotency-Key", "open-response").contentType("application/json").content(body.toString()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.acceptedResponseId").value(accepted.toString())).andReturn().getResponse().getContentAsString();
        var capture = org.mockito.ArgumentCaptor.forClass(uk.gegc.quizmaker.features.attempt.application.ResponseAcceptanceService.Command.class);
        verify(responses).accept(capture.capture());
        assertThat(capture.getValue().type()).isEqualTo(QuestionType.OPEN);
        assertThat(capture.getValue().response().path("answer").textValue()).isEqualTo(text);
        assertThat(rendered).doesNotContain("answer", "score", "correct", "explanation");
    }

    @ParameterizedTest @WithMockUser
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void complianceHttpAndBothSchemasPreserveSelectionsWithoutDisclosingThem(boolean empty) throws Exception {
        var attempt = UUID.randomUUID(); var accepted = UUID.randomUUID();
        when(responses.accept(any())).thenReturn(new uk.gegc.quizmaker.features.attempt.application.ResponseAcceptanceService.Result(attempt, accepted, 2, false));
        var body = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(BODY);
        var ids = body.putObject("response").put("type", "COMPLIANCE").putArray("selectedStatementIds");
        if (!empty) { var id = UUID.randomUUID().toString(); ids.add(id).add(id); }
        var rendered = mvc.perform(post(PATH, attempt).header("Idempotency-Key", "compliance-response").contentType("application/json").content(body.toString()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store")).andReturn().getResponse().getContentAsString();
        for (String url : List.of("/v3/api-docs", "/v3/api-docs/attempts-v2")) {
            var spec = json.readTree(mvc.perform(get(url)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            assertThat(matchesFormSchema(spec, spec.at("/components/schemas/AcceptResponseRequest"), body, 0)).as(url).isTrue();
        }
        var capture = org.mockito.ArgumentCaptor.forClass(uk.gegc.quizmaker.features.attempt.application.ResponseAcceptanceService.Command.class);
        verify(responses).accept(capture.capture()); assertThat(capture.getValue().type()).isEqualTo(QuestionType.COMPLIANCE);
        assertThat(capture.getValue().response().path("selectedStatementIds")).isEqualTo(ids);
        assertThat(rendered).doesNotContain("selectedStatementIds", "compliant", "correct", "score");
    }
    @ParameterizedTest @WithMockUser
    @org.junit.jupiter.params.provider.ValueSource(strings = {"{}", "{\"selectedStatementIds\":null}", "{\"selectedStatementIds\":[null]}",
            "{\"selectedStatementIds\":[1]}", "{\"selectedStatementIds\":[true]}", "{\"selectedStatementIds\":[\"invalid\"]}"})
    void malformedComplianceHttpNeverCallsTheWriter(String raw) throws Exception {
        var body = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(BODY);
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(raw); payload.put("type", "COMPLIANCE"); body.set("response", payload);
        mvc.perform(post(PATH, UUID.randomUUID()).header("Idempotency-Key", "invalid-compliance").contentType("application/json").content(body.toString()))
                .andExpect(status().isBadRequest()).andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        verifyNoInteractions(responses);
    }

    @ParameterizedTest @WithMockUser
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void matchingHttpInputAndBothSchemasAgreeAndAcknowledgementDisclosesNoPairs(boolean empty) throws Exception {
        var attempt = UUID.randomUUID(); var accepted = UUID.randomUUID();
        when(responses.accept(any())).thenReturn(new uk.gegc.quizmaker.features.attempt.application.ResponseAcceptanceService.Result(attempt, accepted, 2, false));
        var body = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(BODY);
        var pairs = body.putObject("response").put("type", "MATCHING").putArray("matches");
        if (!empty) pairs.addObject().put("leftId", UUID.randomUUID().toString()).put("rightId", UUID.randomUUID().toString());
        var rendered = mvc.perform(post(PATH, attempt).header("Idempotency-Key", "matching-response").contentType("application/json").content(body.toString()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store")).andReturn().getResponse().getContentAsString();
        for (String url : List.of("/v3/api-docs", "/v3/api-docs/attempts-v2")) {
            var spec = json.readTree(mvc.perform(get(url)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            assertThat(matchesFormSchema(spec, spec.at("/components/schemas/AcceptResponseRequest"), body, 0)).as(url).isTrue();
        }
        var capture = org.mockito.ArgumentCaptor.forClass(uk.gegc.quizmaker.features.attempt.application.ResponseAcceptanceService.Command.class);
        verify(responses).accept(capture.capture()); assertThat(capture.getValue().type()).isEqualTo(QuestionType.MATCHING);
        assertThat(capture.getValue().response().path("matches")).isEqualTo(pairs);
        assertThat(rendered).doesNotContain("matches", "leftId", "rightId", "correct", "score");
    }

    @ParameterizedTest @WithMockUser
    @org.junit.jupiter.params.provider.ValueSource(strings = {"{}", "{\"matches\":null}", "{\"matches\":[null]}",
            "{\"matches\":[{\"leftId\":null,\"rightId\":null}]}", "{\"matches\":[{\"leftId\":1,\"rightId\":10}]}"})
    void malformedMatchingTransportNeverCallsTheWriter(String raw) throws Exception {
        var body = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(BODY);
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(raw); payload.put("type", "MATCHING"); body.set("response", payload);
        mvc.perform(post(PATH, UUID.randomUUID()).header("Idempotency-Key", "invalid-matching").contentType("application/json").content(body.toString()))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(responses);
    }

    @ParameterizedTest @WithMockUser
    @org.junit.jupiter.params.provider.ValueSource(strings = {"{}", "{\"answer\":null}", "{\"answer\":42}", "{\"answer\":true}"})
    void malformedOpenTextCannotBeCoercedOrReachTheService(String raw) throws Exception {
        var body = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(BODY);
        var value = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(raw); value.put("type", "OPEN"); body.set("response", value);
        mvc.perform(post(PATH, UUID.randomUUID()).header("Idempotency-Key", "open-response").contentType("application/json").content(body.toString()))
                .andExpect(status().isBadRequest()).andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        verifyNoInteractions(responses);
    }

    @Test @WithMockUser void schemaUnionExamplesErrorsSecurityAndApiSummaryAreConsistent() throws Exception {
        for (String url : List.of("/v3/api-docs", "/v3/api-docs/attempts-v2")) {
            var spec = json.readTree(mvc.perform(get(url)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            var operation = spec.path("paths").path(PATH).path("post");
            assertThat(operation.path("tags")).isEqualTo(json.valueToTree(List.of("Policy-driven Attempts")));
            var schemas = spec.at("/components/schemas");
            var hint = spec.path("paths").path(HINT).path("post");
            assertThat(hint.path("operationId").asText()).isEqualTo("requestPracticeHint");
            assertThat(hint.at("/security/0/bearerAuth").isArray()).isTrue();
            for (var code : List.of("400","401","404","409","422","500","503"))
                assertThat(hint.path("responses").path(code).findValuesAsText("$ref")).contains("#/components/schemas/ProblemDetail");
            for (var part : List.of("/requestBody", "/responses/200")) {
                var media = hint.at(part + "/content/application~1json");
                assertThat(matchesFormSchema(spec, media.path("schema"), media.path("example"), 0)).isTrue();
            }
            assertThat(schemas.at("/PracticeItemFeedback/properties/correctAnswer/oneOf")).hasSize(4);
            for (var example : operation.at("/responses/200/content/application~1json/examples"))
                assertThat(matchesFormSchema(spec, schemas.path("AcceptedResponseAcknowledgement"), example.path("value"), 0)).isTrue();
            assertThat(operation.path("operationId").asText()).isEqualTo("acceptAttemptResponse");
            assertThat(operation.path("description").asText())
                    .contains("ONE_AT_A_TIME", "current delivered item", "before its saved effective deadline", "#668")
                    .doesNotContain("untimed ALL_AT_ONCE practice");
            assertThat(operation.path("security").get(0).has("bearerAuth")).isTrue();
            assertThat(operation.at("/requestBody/content/application~1json/schema/$ref").asText()).isEqualTo("#/components/schemas/AcceptResponseRequest");
            assertThat(operation.at("/responses/200/content/application~1json/schema/$ref").asText()).isEqualTo("#/components/schemas/AcceptedResponseAcknowledgement");
            for (String name : List.of("AcceptResponseRequest", "AcceptedResponseAcknowledgement", "ConfirmedResponse", "ConfirmedSingleChoice",
                    "ConfirmedMultipleChoice", "ConfirmedTrueFalse", "ConfirmedOrdering", "ConfirmedGapAnswers", "ConfirmedGapAnswer", "ConfirmedOpenAnswer", "ConfirmedMatching", "ConfirmedMatch", "ConfirmedCompliance"))
                assertThat(schemas.has(name)).as(name).isTrue();
            assertThat(schemas.at("/AcceptResponseRequest/properties/response/oneOf")).hasSize(8);
            assertThat(schemas.path("ConfirmedResponse").has("oneOf")).isFalse();
            assertThat(schemas.at("/ConfirmedResponse/discriminator/mapping")).hasSize(8);
            for (String code : List.of("400", "401", "404", "409", "500", "503"))
                assertThat(operation.path("responses").path(code).findValuesAsText("$ref")).contains("#/components/schemas/ProblemDetail");
            var invalid = operation.at("/responses/422/content/application~1problem+json");
            assertThat(invalid.at("/schema/$ref").asText()).isEqualTo("#/components/schemas/ResponseAcceptanceProblem");
            assertThat(schemas.at("/InvalidParticipantResponseField/properties/formItemId/format").asText()).isEqualTo("uuid");
            assertThat(matchesFormSchema(spec, invalid.path("schema"), invalid.at("/examples/invalidSelectedOption/value"), 0)).isTrue();
            for (var variant : List.of(
                    "{\"type\":\"MCQ_SINGLE\",\"selectedOptionId\":\"00000000-0000-0000-0000-000000000004\"}",
                    "{\"type\":\"MCQ_MULTI\",\"selectedOptionIds\":[]}", "{\"type\":\"TRUE_FALSE\",\"answer\":false}",
                    "{\"type\":\"ORDERING\",\"orderedItemIds\":[]}", "{\"type\":\"FILL_GAP\",\"answers\":[{\"gapId\":1,\"answer\":\"Paris\"}]}", "{\"type\":\"OPEN\",\"answer\":\" Paris \"}")) {
                var body = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(BODY); body.set("response", json.readTree(variant));
                assertThat(matchesFormSchema(spec, schemas.path("AcceptResponseRequest"), body, 0)).as(variant).isTrue();
                assertThat(json.treeToValue(body, uk.gegc.quizmaker.features.attempt.api.dto.AcceptResponseRequest.class).response()).isNotNull();
                body.putObject("response").put("type", "UNKNOWN");
                assertThat(matchesFormSchema(spec, schemas.path("AcceptResponseRequest"), body, 0)).isFalse();
            }
            var requestExample = operation.at("/requestBody/content/application~1json/example");
            if (requestExample.isMissingNode()) requestExample = operation.at("/requestBody/content/application~1json/examples").elements().next().path("value");
            assertThat(matchesFormSchema(spec, schemas.path("AcceptResponseRequest"), requestExample, 0)).isTrue();
            var resultExample = operation.at("/responses/200/content/application~1json/example");
            if (resultExample.isMissingNode()) resultExample = operation.at("/responses/200/content/application~1json/examples").elements().next().path("value");
            assertThat(matchesFormSchema(spec, schemas.path("AcceptedResponseAcknowledgement"), resultExample, 0)).isTrue();
        }
        var matcher = new org.springframework.util.AntPathMatcher();
        assertThat(groups.stream().filter(g -> g.getPathsToMatch().stream().anyMatch(p -> matcher.match(p, PATH)))
                .map(org.springdoc.core.models.GroupedOpenApi::getGroup)).containsExactly("attempts-v2");
        var summary = json.readTree(mvc.perform(get("/api/v1/api-summary")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(summary.path("groups").findValuesAsText("specUrl")).contains("/v3/api-docs/attempts-v2");
    }

    /** The response's schema keywords, including exclusive unions and a recursive-schema guard. */
    private static boolean matchesFormSchema(JsonNode spec, JsonNode schema, JsonNode value, int depth) {
        if (depth > 20 || schema.isMissingNode() || value.isNull()) return false;
        if (schema.has("$ref")) return matchesFormSchema(spec, spec.at(schema.path("$ref").asText().substring(1)), value, depth + 1);
        for (var part : schema.path("allOf")) if (!matchesFormSchema(spec, part, value, depth + 1)) return false;
        if (schema.has("oneOf")) {
            int matches = 0;
            for (var part : schema.path("oneOf")) if (matchesFormSchema(spec, part, value, depth + 1)) matches++;
            if (matches != 1) return false;
        }
        if (schema.has("type") && !switch (schema.path("type").asText()) {
            case "object" -> value.isObject();
            case "array" -> value.isArray();
            case "string" -> value.isTextual();
            case "integer" -> value.isIntegralNumber();
            case "number" -> value.isNumber();
            case "boolean" -> value.isBoolean();
            default -> throw new AssertionError("Add validation for the new response schema type");
        }) return false;
        if (schema.has("enum")) {
            boolean found = false;
            for (var allowed : schema.path("enum")) if (allowed.equals(value)) found = true;
            if (!found) return false;
        }
        if (schema.has("maxLength") && value.textValue().codePointCount(0, value.textValue().length()) > schema.path("maxLength").intValue()) return false;
        if (schema.has("maxItems") && value.size() > schema.path("maxItems").intValue()) return false;
        if (schema.has("minimum") && value.decimalValue().compareTo(schema.path("minimum").decimalValue()) < 0) return false;
        if (schema.has("maximum") && value.decimalValue().compareTo(schema.path("maximum").decimalValue()) > 0) return false;
        if ("uuid".equals(schema.path("format").asText())) {
            try { if (!UUID.fromString(value.asText()).toString().equals(value.asText())) return false; }
            catch (IllegalArgumentException invalid) { return false; }
        }
        for (var required : schema.path("required")) if (!value.has(required.asText())) return false;
        var fields = schema.path("properties").fields();
        while (fields.hasNext()) {
            var field = fields.next();
            if (value.has(field.getKey()) && !matchesFormSchema(spec, field.getValue(), value.path(field.getKey()), depth + 1)) return false;
        }
        if (schema.has("items")) for (var item : value)
            if (!matchesFormSchema(spec, schema.path("items"), item, depth + 1)) return false;
        return true;
    }

    @Test @WithMockUser void targetRouteHasNoLegacyV1Alias() throws Exception {
        String retired = PATH.replace("/api/v2/", "/api/v1/");
        for (String specPath : List.of("/v3/api-docs", "/v3/api-docs/attempts")) {
            String spec = mvc.perform(get(specPath)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertThat(spec).doesNotContain("\"" + retired + "\"");
        }
        mvc.perform(get(retired, UUID.randomUUID(), UUID.randomUUID()).accept("application/json"))
                .andExpect(status().isNotFound());
    }

}
