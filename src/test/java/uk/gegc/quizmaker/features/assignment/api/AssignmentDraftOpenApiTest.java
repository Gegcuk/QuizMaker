package uk.gegc.quizmaker.features.assignment.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.models.GroupedOpenApi;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.core.configuration.MultipleOpenApiSupportConfiguration;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.cors.CorsConfigurationSource;
import uk.gegc.quizmaker.features.assignment.application.AssignmentPublicationService;
import uk.gegc.quizmaker.features.assignment.application.AssignmentStopService;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Snapshot;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Status;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Captured;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Publish;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Result;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Save;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentStop;
import uk.gegc.quizmaker.features.auth.application.AuthSessionMetricsService;
import uk.gegc.quizmaker.features.auth.application.AuthSessionService;
import uk.gegc.quizmaker.features.auth.infra.security.*;
import uk.gegc.quizmaker.shared.api.docs.ApiDiscoveryController;
import uk.gegc.quizmaker.shared.api.docs.ApiDocumentationService;
import uk.gegc.quizmaker.shared.config.OpenApiConfig;
import uk.gegc.quizmaker.shared.config.OpenApiGroupConfig;
import uk.gegc.quizmaker.shared.config.SecurityConfig;
import uk.gegc.quizmaker.shared.util.TrustedProxyUtil;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static uk.gegc.quizmaker.features.assignment.api.AssignmentDraftController.PATH;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.*;

@WebMvcTest(controllers = {AssignmentDraftController.class, AssignmentPublishController.class, AssignmentStopController.class,
        ApiDiscoveryController.class})
@TestPropertySource(properties = {AssignmentDraftController.ENABLED_PROPERTY + "=true",
        AssignmentPublishController.ENABLED_PROPERTY + "=true", AssignmentStopController.ENABLED_PROPERTY + "=true"})
@Import({SecurityConfig.class, AssignmentDraftErrorHandler.class, AssignmentPublishErrorHandler.class,
        AssignmentStopErrorHandler.class, AssignmentDraftJsonConfig.class, AssignmentDraftOpenApi.class,
        OpenApiConfig.class, OpenApiGroupConfig.class, ApiDocumentationService.class, SpringDocConfiguration.class,
        SpringDocWebMvcConfiguration.class, MultipleOpenApiSupportConfiguration.class, AssignmentDraftOpenApiTest.Docs.class})
class AssignmentDraftOpenApiTest {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SpringDocConfigProperties.class)
    static class Docs {
        @Bean SimpleMeterRegistry assignmentMetrics() { return new SimpleMeterRegistry(); }
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired List<GroupedOpenApi> groups;
    @Autowired SimpleMeterRegistry assignmentMetrics;
    @MockitoBean AssignmentPublicationService assignments;
    @MockitoBean AssignmentStopService stops;
    @MockitoBean AuthSessionService sessions;
    @MockitoBean AuthSessionMetricsService metrics;
    @MockitoBean(name = "corsConfigurationSource") CorsConfigurationSource cors;
    @MockitoBean TrustedProxyUtil proxy;
    @MockitoBean CustomOAuth2UserService oauthUsers;
    @MockitoBean OAuth2AuthenticationSuccessHandler oauthSuccess;
    @MockitoBean OAuth2AuthenticationFailureHandler oauthFailure;
    @MockitoBean OAuth2LoginAuthorizationRequestResolver oauthResolver;
    @MockitoBean OAuth2AuthorizationRequestContextRepository oauthRequests;

    private static final String CREATE = PATH + "/drafts";
    private static final UUID ID = UUID.fromString("44444444-4444-4444-8444-444444444444");
    private static final String READ = PATH + "/" + ID + "/draft";
    private static final String PUBLISH_PATH = PATH + "/{assignmentId}/publish";
    private static final String PUBLISH = PATH + "/" + ID + "/publish";
    private static final String KEY = "Idempotency-Key";
    private static final String VALID_KEY = "55555555-5555-4555-8555-555555555555";
    private static final String PUBLISH_BODY = "{\"expectedVersion\":7}";

    @Test @WithMockUser
    void capacityDefaultsAtTheDraftBoundaryAndPublicationDocumentsTheFixedCapacityError() throws Exception {
        var grouped = specification("/v3/api-docs/assignments");
        var full = specification("/v3/api-docs");
        var source = grouped.path("paths").path(CREATE).path("post")
                .at("/requestBody/content/application~1json/examples/Formal exam/value");
        var draft = (ObjectNode) (source.isTextual() ? json.readTree(source.asText()) : source.deepCopy());
        var configuration = (ObjectNode) draft.path("configuration");
        var capacity = configuration.putObject("capacity");
        for (int limit : List.of(1, 10_000)) {
            capacity.put("limit", limit);
            var command = json.treeToValue(draft, AssignmentDraftDto.CreateRequest.class).command();
            assertThat(command.definition().capacity().enforcement().name()).isEqualTo("HARD");
            var snapshot = new Snapshot(UUID.randomUUID(), command.assignmentId(), 1, 1, Status.DRAFT,
                    UUID.randomUUID(), command.scope(), command.definition(), Instant.parse("2026-12-01T10:00:00Z"));
            var designations = new java.util.HashMap<UUID, String>();
            command.definition().audience().memberIds().forEach(id -> designations.put(id, "Fixture learner"));
            when(assignments.create(command)).thenReturn(new Result(1, new Captured(snapshot, designations), false));
            mvc.perform(post(CREATE).contentType("application/json").content(draft.toString()))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.configuration.capacity.limit").value(limit))
                    .andExpect(jsonPath("$.configuration.capacity.enforcement").value("HARD"));
            verify(assignments).create(command);
        }
        capacity.put("limit", 10_001);
        mvc.perform(post(CREATE).contentType("application/json").content(draft.toString()))
                .andExpect(status().isUnprocessableEntity());

        for (var spec : List.of(grouped, full)) {
            var publish = spec.path("paths").path(PUBLISH_PATH).path("post");
            var finding = publish.at("/responses/422/content/application~1problem+json/examples/Change to published capacity/value");
            var example = finding.isTextual() ? json.readTree(finding.asText()) : finding;
            assertThat(example.at("/validationFindings/0").asText()).isEqualTo("CAPACITY_FIXED");
        }
        when(assignments.publish(any())).thenThrow(new AssignmentPublicationException(CAPACITY_FIXED));
        mvc.perform(post(PUBLISH).header(KEY, VALID_KEY).contentType("application/json").content(PUBLISH_BODY))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.validationFindings[0]").value("CAPACITY_FIXED"));
    }

    @Test
    void assignmentStopRequiresAuthenticationBeforeTheService() throws Exception {
        mvc.perform(post(PATH + "/" + ID + "/revoke").header(KEY, VALID_KEY)
                .contentType("application/json").content(PUBLISH_BODY))
                .andExpect(status().isUnauthorized()).andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        verifyNoInteractions(stops);
    }

    @Test @WithMockUser
    void assignmentStopOperationsHaveNamedSchemasAndRunThePublishedExamples() throws Exception {
        var grouped = specification("/v3/api-docs/assignments");
        var full = specification("/v3/api-docs");
        String resource = PATH + "/{assignmentId}";
        var operations = Map.of(resource + "/revoke", "revokeAssignmentAvailability",
                resource + "/attempts/{attemptId}/emergency-cancel", "emergencyCancelAssignmentAttempt",
                resource + "/emergency-cancel", "emergencyCancelAssignment");
        for (var route : operations.entrySet()) {
            var operation = grouped.path("paths").path(route.getKey()).path("post");
            assertThat(operation.path("operationId").asText()).isEqualTo(route.getValue());
            assertThat(full.path("paths").path(route.getKey()).path("post").path("operationId").asText()).isEqualTo(route.getValue());
            assertThat(operation.at("/security/0/bearerAuth").isArray()).isTrue();
            assertThat(StreamSupport.stream(operation.path("parameters").spliterator(), false)
                    .filter(p -> KEY.equals(p.path("name").asText())).toList()).singleElement()
                    .satisfies(header -> assertThat(header.path("required").asBoolean()).isTrue());
            var request = operation.at("/requestBody/content/application~1json/schema/$ref").asText();
            assertThat(request).isEqualTo(route.getValue().equals("revokeAssignmentAvailability")
                    ? "#/components/schemas/AssignmentRevokeRequest" : "#/components/schemas/AssignmentEmergencyCancellationRequest");
            assertThat(operation.at("/responses/200/content/application~1json/schema/$ref").asText())
                    .isEqualTo("#/components/schemas/AssignmentStopAcknowledgement");
            assertThat(operation.at("/responses/404/content/application~1problem+json/schema/$ref").asText()).endsWith("/ProblemDetail");
        }
        var bulk = grouped.path("paths").path(resource + "/emergency-cancel").path("post");
        assertThat(bulk.path("description").asText()).contains("a fresh key", "assignment version", "a reason code");
        var body = example(bulk, "/requestBody/content/application~1json");
        var command = new AssignmentStop.Command(ID, UUID.fromString(VALID_KEY), 7, AssignmentStop.Operation.CANCEL_ALL,
                null, AssignmentStop.Reason.INCORRECT_ASSIGNMENT, true);
        when(stops.execute(command)).thenReturn(new AssignmentStop.Outcome(8, false, 16, 0),
                new AssignmentStop.Outcome(8, true, 17, 1));
        for (int expected : List.of(202, 200)) {
            mvc.perform(post(PATH + "/" + ID + "/emergency-cancel").header(KEY, VALID_KEY).contentType("application/json").content(body))
                    .andExpect(status().is(expected)).andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.complete").value(expected == 200)).andExpect(jsonPath("$.version").value(8));
        }
        verify(stops, times(2)).execute(command);
    }

    @Test @WithMockUser
    void assignmentStopRejectsUnconfirmedUnknownAmbiguousAndFreeTextInputBeforeDispatch() throws Exception {
        String route = PATH + "/" + ID + "/emergency-cancel";
        String valid = """
                {"expectedVersion":7,"reasonCode":"INCORRECT_ASSIGNMENT","confirmed":true}
                """;
        for (String invalid : List.of(valid.replace("true", "false"), valid.replace("7", "7.5"),
                valid.replace("\"INCORRECT_ASSIGNMENT\"", "1"), valid.replace("INCORRECT_ASSIGNMENT", "private-canary"),
                valid.replace("\"confirmed\":true", "\"confirmed\":false,\"confirmed\":true"), valid + "{}")) {
            mvc.perform(post(route).header(KEY, VALID_KEY).contentType("application/json").content(invalid))
                    .andExpect(status().isBadRequest()).andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                    .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private-canary"))));
        }
        mvc.perform(post(route).header(KEY, VALID_KEY, VALID_KEY).contentType("application/json").content(valid))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(stops);
    }

    @Test
    void assignmentOperationsRequireAuthenticationBeforeTheService() throws Exception {
        mvc.perform(post(CREATE).contentType("application/json").content("{}")).andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        mvc.perform(put(READ).contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
        mvc.perform(get(READ)).andExpect(status().isUnauthorized());
        mvc.perform(post(PUBLISH).header(KEY, VALID_KEY).contentType("application/json").content(PUBLISH_BODY))
                .andExpect(status().isUnauthorized()).andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        verifyNoInteractions(assignments);
    }

    @Test
    @WithMockUser
    void rejectsMalformedAndPrivateInputWithoutEchoOrServiceCall() throws Exception {
        var operation = specification("/v3/api-docs/assignments").path("paths").path(CREATE).path("post");
        var example = example(operation, "/requestBody/content/application~1json");
        for (String invalid : List.of("{}", "null", example + " {}", example.replace("\"commandId\"", "\"ownerId\""),
                example.replace("\"scope\"", "\"ownerId\":\"private-test-value\",\"scope\""),
                example.replace("\"schemaVersion\":1", "\"schemaVersion\":\"1\""),
                example.replace("\"presetId\":\"FREE_PRACTICE\"", "\"presetId\":1"),
                example.replace("\"enabled\":false", "\"enabled\":\"false\""),
                example.replace("\"PERSONAL\"", "0"),
                example.replace("\"scope\":{", "\"scope\":{\"kind\":\"PERSONAL\","),
                example.replace("\"2026-12-08T09:00:00Z\"", "1796710800"))) {
            mvc.perform(post(CREATE).contentType("application/json").content(invalid)).andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                    .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private-test-value"))));
        }
        mvc.perform(get(PATH + "/malformed-id/draft")).andExpect(status().isBadRequest());
        verifyNoInteractions(assignments);
    }

    @Test
    @WithMockUser
    void countsBeanValidationOncePerWriteAndKeepsMalformedJsonSeparate() throws Exception {
        var paths = specification("/v3/api-docs/assignments").path("paths");
        var create = paths.path(CREATE).path("post");
        var replace = paths.path(PATH + "/{assignmentId}/draft").path("put");
        String invalidCreate = zeroPresetVersion(create);
        String invalidReplace = zeroPresetVersion(replace);
        double createBefore = configurationRejections("create");
        double replaceBefore = configurationRejections("save");
        mvc.perform(post(CREATE).contentType("application/json").content(invalidCreate))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("The draft request is invalid."));
        mvc.perform(put(READ).contentType("application/json").content(invalidReplace))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("The draft request is invalid."));
        mvc.perform(post(CREATE).contentType("application/json").content("{")).andExpect(status().isBadRequest());
        assertThat(configurationRejections("create") - createBefore).isEqualTo(1);
        assertThat(configurationRejections("save") - replaceBefore).isEqualTo(1);
        verifyNoInteractions(assignments);
    }

    private String zeroPresetVersion(JsonNode operation) throws Exception {
        var body = json.readTree(example(operation, "/requestBody/content/application~1json"));
        ((ObjectNode) body.at("/configuration/policy")).put("presetVersion", 0);
        return body.toString();
    }

    private double configurationRejections(String operation) {
        return assignmentMetrics.find("quizmaker.assignment.publication")
                .tags("operation", operation, "outcome", "invalid_configuration").counters().stream()
                .mapToDouble(Counter::count).sum();
    }

    @Test
    @WithMockUser
    void errorsKeepDenialsAndOutagesDistinctAndPrivate() throws Exception {
        for (var entry : Map.of(UNAVAILABLE, 404, CORRUPT, 500, PERSISTENCE_UNAVAILABLE, 503).entrySet()) {
            doThrow(new AssignmentPublicationException(entry.getKey())).when(assignments).draft(ID);
            mvc.perform(get(READ)).andExpect(status().is(entry.getValue()))
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                    .andExpect(jsonPath("$.status").value(entry.getValue()))
                    .andExpect(jsonPath("$.parseError").doesNotExist());
        }
        var operation = specification("/v3/api-docs/assignments").path("paths").path(PATH + "/{assignmentId}/draft").path("put");
        var replacement = example(operation, "/requestBody/content/application~1json");
        for (var entry : Map.of(STALE, 409, CONFLICT, 409, INVALID_REFERENCE, 422).entrySet()) {
            doThrow(new AssignmentPublicationException(entry.getKey())).when(assignments).save(any());
            mvc.perform(put(READ).contentType("application/json").content(replacement)).andExpect(status().is(entry.getValue()))
                    .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                    .andExpect(jsonPath("$.status").value(entry.getValue()));
        }
    }

    @Test
    @WithMockUser
    void publishesNamedContractsAndRunnableExamplesInTheGroupAndFullSpec() throws Exception {
        var grouped = specification("/v3/api-docs/assignments");
        var full = specification("/v3/api-docs");
        var draftPath = PATH + "/{assignmentId}/draft";
        var create = grouped.path("paths").path(CREATE).path("post");
        var replace = grouped.path("paths").path(draftPath).path("put");
        var read = grouped.path("paths").path(draftPath).path("get");
        assertThat(grouped.path("paths").size()).isEqualTo(6);
        for (String path : List.of(CREATE, draftPath, PUBLISH_PATH)) {
            assertThat(full.path("paths").path(path)).isEqualTo(grouped.path("paths").path(path));
            var matcher = new AntPathMatcher();
            assertThat(groups.stream().filter(group -> group.getPathsToMatch().stream()
                    .anyMatch(pattern -> matcher.match(pattern, path))).map(GroupedOpenApi::getGroup).toList())
                    .containsExactly("assignments");
        }
        assertThat(ref(create, "/requestBody/content/application~1json")).endsWith("/CreateAssignmentDraftRequest");
        assertThat(ref(replace, "/requestBody/content/application~1json")).endsWith("/ReplaceAssignmentDraftRequest");
        assertThat(ref(create, "/responses/201/content/application~1json")).endsWith("/AssignmentDraft");
        assertThat(create.path("description").asText()).contains("replay of creation requires current ownership")
                .doesNotContain("assignment-scoped management grant");
        for (JsonNode operation : List.of(replace, read)) {
            assertThat(ref(operation, "/responses/200/content/application~1json")).endsWith("/AssignmentDraft");
            assertThat(operation.path("description").asText()).contains("scoped ownership authority", "assignment-scoped management grant");
        }
        for (JsonNode operation : List.of(create, replace, read)) {
            assertThat(operation.at("/security/0").has("bearerAuth")).isTrue();
            assertThat(operation.path("description").asText()).contains("ASSIGNMENT_CREATE");
            for (String code : List.of("400", "401", "404", "500", "503")) {
                assertThat(ref(operation, "/responses/" + code + "/content/application~1problem+json")).endsWith("/ProblemDetail");
            }
        }
        assertThat(ref(replace, "/responses/409/content/application~1problem+json")).endsWith("/ProblemDetail");
        assertThat(ref(replace, "/responses/422/content/application~1problem+json")).endsWith("/ProblemDetail");
        var schemas = grouped.at("/components/schemas");
        assertThat(schemas.at("/CreateAssignmentDraftRequest/additionalProperties").asBoolean(true)).isFalse();
        assertThat(schemas.at("/ReplaceAssignmentDraftRequest/required").toString())
                .contains("commandId", "expectedVersion", "configuration");
        assertThat(schemas.at("/AssignmentDraftAudience/properties/memberIds/uniqueItems").asBoolean()).isTrue();
        assertThat(schemas.at("/AssignmentDraft/properties/recordedAt/format").asText()).isEqualTo("date-time");
        assertThat(schemas.at("/ProblemDetail/properties/instance/format").asText()).isEqualTo("uri-reference");
        assertThat(schemas.at("/AssignmentDraftCapacity/properties/enforcement/anyOf/0/enum").toString())
                .isEqualTo("[\"HARD\",\"SOFT\"]");
        assertThat(schemas.at("/AssignmentDraftCapacity/properties/enforcement/anyOf/1/type").toString()).contains("null");

        when(assignments.create(any())).thenAnswer(call -> {
            Save command = call.getArgument(0);
            var snapshot = new Snapshot(UUID.fromString("77777777-7777-4777-8777-777777777777"), command.assignmentId(),
                    1, 1, Status.DRAFT, UUID.randomUUID(), command.scope(), command.definition(), Instant.parse("2026-12-01T10:00:00Z"));
            return new Result(1, new Captured(snapshot, Map.of()), false);
        });
        var actual = mvc.perform(post(CREATE).contentType("application/json")
                        .content(example(create, "/requestBody/content/application~1json")))
                .andExpect(status().isCreated()).andExpect(header().string("Location", READ))
                .andExpect(header().string("Cache-Control", "no-store")).andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(actual)).isEqualTo(json.readTree(example(create, "/responses/201/content/application~1json")));

        var discovery = specification("/api/v1/api-summary");
        assertThat(StreamSupport.stream(discovery.path("groups").spliterator(), false)
                .filter(group -> group.path("group").asText().equals("assignments")).toList()).singleElement()
                .satisfies(group -> assertThat(group.path("description").asText()).contains("publish immutable assignment versions"));
    }

    @Test
    @WithMockUser
    void publicationContractExampleExecutesWithTheDocumentedRequiredHeaderAndReturnsOnlyTheSummary() throws Exception {
        var grouped = specification("/v3/api-docs/assignments");
        var operation = grouped.path("paths").path(PUBLISH_PATH).path("post");
        assertThat(operation.path("operationId").asText()).isEqualTo("publishAssignmentDraft");
        assertThat(operation.at("/security/0").has("bearerAuth")).isTrue();
        assertThat(operation.path("description").asText()).contains("ASSIGNMENT_PUBLISH", "exact replay", "assignment-scoped management grant");
        assertThat(StreamSupport.stream(operation.path("parameters").spliterator(), false)
                .filter(parameter -> parameter.path("name").asText().equals("assignmentId")).toList())
                .singleElement().satisfies(parameter -> {
                    assertThat(parameter.path("in").asText()).isEqualTo("path");
                    assertThat(parameter.at("/schema/format").asText()).isEqualTo("uuid");
                });
        var requiredHeader = StreamSupport.stream(operation.path("parameters").spliterator(), false)
                .filter(parameter -> parameter.path("name").asText().equals(KEY)).toList();
        assertThat(requiredHeader).singleElement().satisfies(parameter -> {
            assertThat(parameter.path("in").asText()).isEqualTo("header");
            assertThat(parameter.path("required").asBoolean()).isTrue();
            assertThat(parameter.at("/schema/format").asText()).isEqualTo("uuid");
        });
        assertThat(ref(operation, "/requestBody/content/application~1json")).endsWith("/PublishAssignmentRequest");
        assertThat(ref(operation, "/responses/200/content/application~1json")).endsWith("/AssignmentPublicationSummary");
        assertThat(ref(operation, "/responses/422/content/application~1problem+json")).endsWith("/AssignmentPublicationValidationProblem");
        for (String code : List.of("400", "401", "403", "404", "409", "500", "503")) {
            assertThat(ref(operation, "/responses/" + code + "/content/application~1problem+json")).endsWith("/ProblemDetail");
        }
        var schemas = grouped.at("/components/schemas");
        assertThat(schemas.at("/PublishAssignmentRequest/additionalProperties").asBoolean(true)).isFalse();
        assertThat(schemas.at("/PublishAssignmentRequest/required/0").asText()).isEqualTo("expectedVersion");
        assertThat(schemas.at("/AssignmentPublicationSummary/properties/publishedAt/format").asText()).isEqualTo("date-time");
        assertThat(schemas.at("/AssignmentPublicationValidationProblem/properties/validationFindings/items/enum/0").asText())
                .isEqualTo("INVALID_REFERENCE");

        var draft = grouped.path("paths").path(CREATE).path("post");
        var setup = json.readValue(example(draft, "/requestBody/content/application~1json"), AssignmentDraftDto.CreateRequest.class).command();
        var snapshot = new Snapshot(UUID.fromString("77777777-7777-4777-8777-777777777777"), ID, 1, 1, Status.PUBLISHED,
                UUID.randomUUID(), setup.scope(), setup.definition(), Instant.parse("2026-12-01T10:00:00Z"));
        when(assignments.publish(any())).thenReturn(new Result(8, new Captured(snapshot, Map.of()), false));
        String actual = mvc.perform(post(PUBLISH).header(KEY, requiredHeader.get(0).path("example").asText())
                        .contentType("application/json").content(example(operation, "/requestBody/content/application~1json")))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(actual)).isEqualTo(json.readTree(example(operation, "/responses/200/content/application~1json")));
        verify(assignments).publish(new Publish(ID, 7, UUID.fromString(VALID_KEY)));
    }

    @Test
    @WithMockUser
    void formalExamplesAndEarlyScheduleFindingAreDiscoverableInBothSpecifications() throws Exception {
        for (String specPath : List.of("/v3/api-docs/assignments", "/v3/api-docs")) {
            var spec = specification(specPath);
            String path = "/requestBody/content/application~1json/examples/Formal exam/value";
            var request = spec.path("paths").path(CREATE).path("post").at(path);
            var command = json.readValue(request.isTextual() ? request.asText() : request.toString(),
                    AssignmentDraftDto.CreateRequest.class).command();
            assertThat(command.definition().policy().preset().id()).isEqualTo("FORMAL_EXAM");
            assertThat(command.definition().policy().formalExam().attemptLimit()).isEqualTo(1);
            assertThat(command.definition().policy().formalExam().policyReleaseConfigurationId()).isNotNull();

            var publish = spec.path("paths").path(PUBLISH_PATH).path("post");
            var response = publish.at("/responses/200/content/application~1json/examples/Formal exam publication/value");
            var value = response.isTextual() ? json.readTree(response.asText()) : response;
            assertThat(value.at("/formalExam/release/source").asText()).isEqualTo("POLICY");
            assertThat(value.at("/formalExam/release/schedule/instant").asText()).isEqualTo("2026-12-18T18:00:00Z");
            assertThat(spec.at("/components/schemas/AssignmentPublicationSummary/properties/formalExam/$ref").asText())
                    .endsWith("/PublishedFormalExam");
            var manual = publish.at("/responses/422/content/application~1problem+json/examples/Manual release on a personal assignment/value");
            var problem = manual.isTextual() ? json.readTree(manual.asText()) : manual;
            assertThat(problem.at("/validationFindings/0").asText()).isEqualTo("MANUAL_RELEASE_REQUIRES_ORGANIZATION");
        }
        when(assignments.publish(any())).thenThrow(new AssignmentPublicationException(
                OffsetDateTime.parse("2026-12-18T18:00:00Z"), "Europe/London"));
        mvc.perform(post(PUBLISH).header(KEY, VALID_KEY).contentType("application/json").content(PUBLISH_BODY))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.validationFindings[0]").value("RELEASE_BEFORE_EXAM_CLOSE"))
                .andExpect(jsonPath("$.releaseTimeFinding.field").value("release.schedule.localTime"))
                .andExpect(jsonPath("$.releaseTimeFinding.earliestReleaseAt").value("2026-12-18T18:00:00Z"))
                .andExpect(jsonPath("$.releaseTimeFinding.examTimeZone").value("Europe/London"));
    }

    @Test
    @WithMockUser
    void personalManualReleaseReturnsAnActionablePublicationFinding() throws Exception {
        when(assignments.publish(any())).thenThrow(new AssignmentPublicationException(
                AssignmentPublicationException.FormalFinding.MANUAL_RELEASE_REQUIRES_ORGANIZATION));
        mvc.perform(post(PUBLISH).header(KEY, VALID_KEY).contentType("application/json").content(PUBLISH_BODY))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.validationFindings[0]").value("MANUAL_RELEASE_REQUIRES_ORGANIZATION"))
                .andExpect(jsonPath("$.detail").value("Manual result release requires an organizational assignment. Choose scheduled release for this personal assignment."))
                .andExpect(jsonPath("$.releaseTimeFinding").doesNotExist());
    }

    @Test
    @WithMockUser
    void publicationRejectsInvalidCommandsWithoutCallingTheService() throws Exception {
        for (String body : List.of("", "{}", "null", "{\"expectedVersion\":0}", "{\"expectedVersion\":\"7\"}",
                "{\"expectedVersion\":7.0}", "{\"expectedVersion\":7,\"expectedVersion\":8}",
                PUBLISH_BODY + "{}", "{\"expectedVersion\":7,\"scope\":\"private-test-value\"}")) {
            mvc.perform(post(PUBLISH).header(KEY, VALID_KEY).contentType("application/json").content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("The publish request is invalid."));
        }
        mvc.perform(post(PUBLISH).contentType("application/json").content(PUBLISH_BODY))
                .andExpect(status().isBadRequest());
        for (String[] keys : List.of(new String[]{""}, new String[]{"5-5-5-5-5"},
                new String[]{VALID_KEY, VALID_KEY}, new String[]{VALID_KEY + "," + VALID_KEY})) {
            mvc.perform(post(PUBLISH).header(KEY, (Object[]) keys).contentType("application/json").content(PUBLISH_BODY))
                    .andExpect(status().isBadRequest()).andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        }
        mvc.perform(post(PATH + "/malformed-id/publish").header(KEY, VALID_KEY).contentType("application/json").content(PUBLISH_BODY))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(assignments);
    }

    @Test
    @WithMockUser
    void publicationReturnsSafeTypedFailures() throws Exception {
        for (var entry : Map.of(FORBIDDEN, 403, UNAVAILABLE, 404, STALE, 409, CONFLICT, 409,
                INVALID_REFERENCE, 422, CORRUPT, 500, PERSISTENCE_UNAVAILABLE, 503).entrySet()) {
            doThrow(new AssignmentPublicationException(entry.getKey())).when(assignments).publish(any());
            var response = mvc.perform(post(PUBLISH).header(KEY, VALID_KEY).contentType("application/json").content(PUBLISH_BODY))
                    .andExpect(status().is(entry.getValue())).andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                    .andExpect(jsonPath("$.status").value(entry.getValue()));
            if (entry.getKey() == INVALID_REFERENCE) response.andExpect(jsonPath("$.validationFindings[0]").value("INVALID_REFERENCE"));
            else response.andExpect(jsonPath("$.validationFindings").doesNotExist());
        }
    }

    private JsonNode specification(String path) throws Exception {
        return json.readTree(mvc.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private String example(JsonNode operation, String contentPath) throws Exception {
        var value = operation.at(contentPath + "/examples").elements().next().path("value");
        return (value.isTextual() ? json.readTree(value.asText()) : value).toString();
    }

    private static String ref(JsonNode operation, String contentPath) {
        return operation.at(contentPath + "/schema/$ref").asText();
    }
}
