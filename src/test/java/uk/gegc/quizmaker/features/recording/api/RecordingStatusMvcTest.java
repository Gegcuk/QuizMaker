package uk.gegc.quizmaker.features.recording.api;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.read.ListAppender;
import ch.qos.logback.core.spi.FilterReply;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.slf4j.helpers.MessageFormatter;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.access.intercept.RequestMatcherDelegatingAuthorizationManager;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.method.HandlerMethod;
import uk.gegc.quizmaker.BaseIntegrationTest;
import uk.gegc.quizmaker.features.ai.application.AiQuizGenerationService;
import uk.gegc.quizmaker.features.billing.application.InternalBillingService;
import uk.gegc.quizmaker.features.billing.application.TranscriptionBillingService;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps.AudioDuration;
import uk.gegc.quizmaker.features.quiz.application.query.LinkFetchStateReader;
import uk.gegc.quizmaker.features.quiz.application.query.SourceProgress;
import uk.gegc.quizmaker.features.quiz.application.query.SourceProgressService;
import uk.gegc.quizmaker.features.quiz.application.query.SourceProgressService.Failure;
import uk.gegc.quizmaker.features.recording.api.dto.RecordingStatus;
import uk.gegc.quizmaker.features.recording.application.RecordingRestoreContext;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.*;
import uk.gegc.quizmaker.features.recording.application.RecordingStatusService;
import uk.gegc.quizmaker.features.recording.application.impl.RecordingStatusServiceImpl;
import uk.gegc.quizmaker.features.user.domain.model.RoleName;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.repository.RoleRepository;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.shared.api.docs.ApiDocumentationService;
import uk.gegc.quizmaker.shared.config.OpenApiGroupConfig;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static uk.gegc.quizmaker.features.recording.api.RecordingStatusController.PATH;

@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = RecordingStatusService.ENABLED + "=true")
@Import(RecordingStatusMvcTest.Fixtures.class)
class RecordingStatusMvcTest extends BaseIntegrationTest {
    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {
        @Bean RecordingRestoreContext liveRecordings() {
            return owner -> List.of();
        }
        @Bean StateFixture recordingStateReader() { return new StateFixture(); }
        @Bean FetchFixture linkFetchStateReader() { return new FetchFixture(); }
    }

    static class FetchFixture implements LinkFetchStateReader {
        Snapshot snapshot;
        UUID lastActor;

        @Override public Optional<Snapshot> read(UUID actorId, UUID fetchId) {
            lastActor = actorId;
            return Optional.ofNullable(snapshot).filter(s -> s.fetchId().equals(fetchId));
        }
    }

    /** Deliberately returns the stored owner and scope even to a peer to exercise the service boundary. */
    static class StateFixture implements RecordingStateReader {
        Snapshot committed;
        boolean unavailable;
        final List<UUID> actors = new ArrayList<>();

        @Override public Optional<Snapshot> read(UUID actorId, UUID recordingId) {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            actors.add(actorId);
            if (unavailable) throw new IllegalStateException("private-storage-path",
                    new IllegalArgumentException("private-provider-output"));
            return Optional.ofNullable(committed).filter(s -> s.source().recordingId().equals(recordingId));
        }
    }

    @Autowired StateFixture stages;
    @Autowired FetchFixture fetches;
    @Autowired SourceProgressService progress;
    @Autowired ObjectMapper json;
    @Autowired RoleRepository roles;
    @Autowired UserRepository users;
    @Autowired Clock clock;
    @Autowired List<GroupedOpenApi> groups;
    @MockitoBean MediaTranscriptionService transcription;
    @MockitoBean InternalBillingService billing;
    @MockitoBean TranscriptionBillingService transcriptionBilling;
    @MockitoBean AiQuizGenerationService generation;

    private final UUID id = UUID.randomUUID();
    private final UUID revision = UUID.randomUUID();
    private final Scope scope = new Scope(UUID.randomUUID(), UUID.randomUUID());
    private User anna;
    private Instant uploaded;
    private Source source;

    @BeforeEach
    void setup() {
        stages.actors.clear();
        stages.unavailable = false;
        fetches.snapshot = null;
        fetches.lastActor = null;
        anna = account(RoleName.ROLE_QUIZ_CREATOR);
        uploaded = clock.instant().minusSeconds(3600).truncatedTo(ChronoUnit.SECONDS);
        source = new Source(id, revision, anna.getId(), scope, uploaded);
        commit(1, Step.INSPECTING);
    }

    @AfterEach
    void readsNeverStartPaidWork() {
        verifyNoInteractions(transcription, billing, transcriptionBilling, generation);
    }

    private User account(RoleName role) {
        var account = new User();
        account.setUsername("recording_" + UUID.randomUUID().toString().substring(0, 12));
        account.setEmail(account.getUsername() + "@example.com");
        account.setHashedPassword(UUID.randomUUID().toString());
        account.setActive(true);
        account.setRoles(Set.of(roles.findByRoleName(role.name()).orElseThrow()));
        return users.saveAndFlush(account);
    }

    private void commit(long version, Stage stage) {
        stages.committed = new Snapshot(1, scope, source, revision, version, stage);
    }

    private ResultActions poll(User account) throws Exception {
        return mockMvc.perform(get(PATH, id).with(user(account.getUsername())));
    }

    private JsonNode statusFor(User account, String state) throws Exception {
        var response = poll(account).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("private")))
                .andExpect(jsonPath("$.state").value(state))
                .andExpect(jsonPath("$.recordingId").value(id.toString()))
                .andExpect(jsonPath("$.sourceRevisionId").value(revision.toString()))
                .andExpect(jsonPath("$.stageVersion").value(stages.committed.stageVersion()))
                .andExpect(jsonPath("$.expiresAt").value(uploaded.plusSeconds(86400).toString()))
                .andReturn().getResponse().getContentAsString();
        assertThat(response).doesNotContain(anna.getUsername(), anna.getId().toString(),
                scope.installationId().toString(), scope.organizationId().toString());
        return json.readTree(response);
    }

    private JsonNode problem(ResultActions result, int status, String type) throws Exception {
        var response = result.andExpect(status().is(status))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("https://quizzence.com/docs/errors/" + type))
                .andExpect(jsonPath("$.status").value(status))
                .andExpect(jsonPath("$.state").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertThat(response).doesNotContain("private-storage-path", "private-provider-output", revision.toString());
        return json.readTree(response);
    }

    @Test
    void bilingualSelectionAndTopUpKeepTheExactStoredPriceAndOriginalExpiry() throws Exception {
        jdbcTemplate.update("""
                INSERT INTO balances(user_id, available_tokens, reserved_tokens, version)
                VALUES (UUID_TO_BIN(?), 100, 0, 0)
                """, anna.getId().toString());
        var before = counts();
        var pending = statusFor(anna, "INSPECTING");
        assertThat(pending.has("transcriptionOffer")).isFalse();
        assertThat(pending.path("actions")).isEmpty();
        commit(2, new Selection(List.of(new Track(0, "en"), new Track(2, "es"))));
        var choose = statusFor(anna, "TRACK_SELECTION_REQUIRED");
        assertThat(choose.path("tracks").findValuesAsText("language")).containsExactly("en", "es");
        assertThat(choose.at("/tracks/1/stream").asInt()).isEqualTo(2);
        assertThat(choose.has("transcriptionOffer")).isFalse();
        assertThat(choose.at("/actions/0").asText()).isEqualTo("SELECT_TRACK");

        var quote = TranscriptionQuote.issue(new TranscriptionQuote.Source(anna.getId(), id, revision, 2,
                new AudioDuration(1820, 1), uploaded, uploaded.plusSeconds(86400)), uploaded.plusSeconds(900), 10);
        commit(3, new Offer(2, quote, true));
        var low = statusFor(anna, "INSUFFICIENT_FUNDS");
        assertThat(low.at("/transcriptionOffer/tokens").asLong()).isEqualTo(304);
        assertThat(low.at("/transcriptionOffer/offerId").asText()).isEqualTo(quote.offerId().toString());
        assertThat(low.at("/actions/0").asText()).isEqualTo("TOP_UP");
        assertThat(statusFor(anna, "INSUFFICIENT_FUNDS")).isEqualTo(low);
        assertBalance(100, 0);
        // Simulate a separately committed top-up before the authority refreshes eligibility.
        assertThat(jdbcTemplate.update("""
                UPDATE balances SET available_tokens=400, version=version+1 WHERE user_id=UUID_TO_BIN(?)
                """, anna.getId().toString())).isOne();
        commit(4, new Offer(2, quote, false));
        var ready = statusFor(anna, "AWAITING_TRANSCRIPTION_CONFIRMATION");
        assertThat(ready.path("transcriptionOffer")).isEqualTo(low.path("transcriptionOffer"));
        assertThat(ready.at("/actions/0").asText()).isEqualTo("CONFIRM_TRANSCRIPTION");
        assertBalance(400, 1);
        assertThat(counts()).isEqualTo(before);
    }

    private void assertBalance(long available, long version) {
        var observed = jdbcTemplate.queryForObject("""
                SELECT available_tokens, reserved_tokens, version FROM balances WHERE user_id=UUID_TO_BIN(?)
                """, (rs, row) -> List.of(rs.getLong(1), rs.getLong(2), rs.getLong(3)), anna.getId().toString());
        assertThat(observed).containsExactly(available, 0L, version);
    }

    @ParameterizedTest
    @EnumSource(Step.class)
    void everyBackgroundOutcomeIsReadableAndPollingCannotPublishOrCharge(Step state) throws Exception {
        var before = counts();
        if (state == Step.EXPIRED) {
            uploaded = clock.instant().minusSeconds(86401).truncatedTo(ChronoUnit.SECONDS);
            source = new Source(id, revision, anna.getId(), scope, uploaded);
        }
        commit(5, state);
        var result = statusFor(anna, state.name());
        assertThat(result.path("actions")).isEmpty();
        assertThat(result.has("transcriptId")).isFalse();
        assertThat(result.has("generationOffer")).isFalse();
        assertThat(result.has("reuseUntil")).isEqualTo(state == Step.DEFINITIVE_FAILURE);
        assertThat(statusFor(anna, state.name())).isEqualTo(result);
        assertThat(counts()).isEqualTo(before);
    }

    private List<Long> counts() {
        // Hibernate creates these tables. The JDBC-only transcription reserve uses Flyway V185.
        return List.of("balances", "reservations", "token_transactions", "quiz_generation_jobs").stream()
                .map(table -> jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class)).toList();
    }

    private void signIn(User account) {
        var principal = org.springframework.security.core.userdetails.User.withUsername(account.getUsername())
                .password(UUID.randomUUID().toString()).roles("USER").build();
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        SecurityContextHolder.setContext(context);
    }

    private void deniedProgress(Failure failure, Runnable read) {
        assertThatThrownBy(read::run).isInstanceOfSatisfying(SourceProgressService.ReadFailure.class, ex -> {
            assertThat(ex.reason()).isEqualTo(failure);
            assertThat(ex.getMessage()).isEqualTo(failure.name());
            assertThat(ex.getCause()).isNull();
        });
    }

    @Test
    void internalProgressPollsRespectCurrentGrantsAndOwnerWithoutStartingPaidWork() {
        var peer = account(RoleName.ROLE_QUIZ_CREATOR);
        var transcript = UUID.randomUUID();
        var offer = new GenerationOffer(transcript, UUID.randomUUID(), 45);
        var before = counts();
        var previous = SecurityContextHolder.getContext();
        try {
            SecurityContextHolder.clearContext();
            deniedProgress(Failure.UNAUTHENTICATED, () -> progress.recording(id));
            signIn(anna);
            commit(7, Step.RECONCILIATION_PENDING);
            var uncertain = progress.recording(id);
            assertThat(uncertain.activity()).isEqualTo(SourceProgress.Activity.RECONCILING);
            assertThat(uncertain.status().transcriptId()).isNull();
            assertThat(uncertain.status().actions()).isEmpty();
            commit(8, new Published(transcript, offer));
            var awaiting = progress.recording(id);
            assertThat(awaiting.step()).isEqualTo(SourceProgress.Step.GENERATION_CONFIRMATION);
            assertThat(awaiting.status().actions()).containsExactly(RecordingStatus.Action.CONFIRM_GENERATION);
            assertThat(awaiting.status().generationOffer().offerId()).isEqualTo(offer.offerId());
            assertThat(progress.recording(id)).isEqualTo(awaiting);
            signIn(peer);
            deniedProgress(Failure.NOT_FOUND, () -> progress.recording(id));
            signIn(anna);
            stages.committed = new Snapshot(1, new Scope(scope.installationId(), UUID.randomUUID()),
                    source, revision, 8, new Published(transcript, offer));
            deniedProgress(Failure.NOT_FOUND, () -> progress.recording(id));
            commit(8, new Published(transcript, offer));
            assertThat(jdbcTemplate.update("""
                    UPDATE user_roles SET role_id=(SELECT role_id FROM roles WHERE role_name='ROLE_USER')
                    WHERE user_id=UUID_TO_BIN(?)
                    """, anna.getId().toString())).isOne();
            var delivered = progress.recording(id);
            assertThat(delivered.status().transcriptId()).isEqualTo(transcript);
            assertThat(delivered.status().state()).isEqualTo(RecordingStatus.State.DELIVERED);
            assertThat(delivered.status().generationOffer()).isNull();
            assertThat(delivered.status().actions()).isEmpty();
            assertThat(jdbcTemplate.update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)",
                    anna.getId().toString())).isOne();
            deniedProgress(Failure.FORBIDDEN, () -> progress.recording(id));
            assertThat(stages.actors).containsExactly(anna.getId(), anna.getId(), anna.getId(),
                    peer.getId(), anna.getId(), anna.getId());
            assertThat(counts()).isEqualTo(before);
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    @Test
    void fetchProgressResolvesTheAuthenticatedAccountAgainAfterReconnectAndDeactivation() {
        var peer = account(RoleName.ROLE_QUIZ_CREATOR);
        var tenant = new LinkFetchStateReader.Scope(scope.installationId(), scope.organizationId());
        fetches.snapshot = new LinkFetchStateReader.Snapshot(1, anna.getId(), tenant, tenant, revision, revision,
                id, 3, SourceProgress.FetchState.FETCHED);
        var previous = SecurityContextHolder.getContext();
        try {
            signIn(anna);
            assertThat(progress.fetch(id).sourceRevisionId()).isEqualTo(revision);
            assertThat(fetches.lastActor).isEqualTo(anna.getId());
            signIn(peer);
            deniedProgress(Failure.NOT_FOUND, () -> progress.fetch(id));
            assertThat(fetches.lastActor).isEqualTo(peer.getId());
            signIn(anna);
            assertThat(jdbcTemplate.update("UPDATE users SET is_active=FALSE WHERE user_id=UUID_TO_BIN(?)",
                    anna.getId().toString())).isOne();
            deniedProgress(Failure.FORBIDDEN, () -> progress.fetch(id));
            assertThat(fetches.lastActor).isEqualTo(peer.getId());
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    @Test
    void deliveredTextSurvivesLossOfQuizRightsAndEveryPollingRequestRechecksCurrentGrants() throws Exception {
        var before = counts();
        UUID transcript = UUID.randomUUID();
        UUID generationId = UUID.randomUUID();
        commit(8, new Published(transcript, null));
        var delivered = statusFor(anna, "DELIVERED");
        assertThat(delivered.path("transcriptId").asText()).isEqualTo(transcript.toString());
        commit(9, new Published(transcript, new GenerationOffer(transcript, generationId, 45)));
        var offered = statusFor(anna, "AWAITING_GENERATION_CONFIRMATION");
        assertThat(offered.path("transcriptId")).isEqualTo(delivered.path("transcriptId"));
        assertThat(offered.at("/generationOffer/tokens").asLong()).isEqualTo(45);
        assertThat(offered.at("/generationOffer/offerId").asText()).isEqualTo(generationId.toString());
        assertThat(offered.at("/actions/0").asText()).isEqualTo("CONFIRM_GENERATION");
        assertThat(statusFor(anna, "AWAITING_GENERATION_CONFIRMATION")).isEqualTo(offered);

        assertThat(jdbcTemplate.update("""
                UPDATE user_roles SET role_id=(SELECT role_id FROM roles WHERE role_name='ROLE_USER')
                WHERE user_id=UUID_TO_BIN(?)
                """, anna.getId().toString())).isOne();
        var student = statusFor(anna, "DELIVERED");
        assertThat(student.path("transcriptId")).isEqualTo(delivered.path("transcriptId"));
        assertThat(student.has("generationOffer")).isFalse();
        assertThat(student.path("actions")).isEmpty();
        assertThat(jdbcTemplate.update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)",
                anna.getId().toString())).isOne();
        problem(mockMvc.perform(get(PATH, id).with(user(anna.getUsername()).authorities(
                new SimpleGrantedAuthority("TRANSCRIPTION_CREATE")))),
                403, "access-denied");
        assertThat(stages.actors).containsExactly(anna.getId(), anna.getId(), anna.getId(), anna.getId());
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void privateScopeAppliesOnReconnectEvenWithAnOtherwiseAuthorizedAccount() throws Exception {
        problem(mockMvc.perform(get(PATH, id)), 401, "unauthorized");
        for (var invalid : List.of("not-a-uuid", "1-2-3-4-5")) {
            problem(mockMvc.perform(get(PATH, invalid).with(user(anna.getUsername()))), 400, "invalid-argument");
        }
        assertThat(stages.actors).isEmpty();
        var other = account(RoleName.ROLE_QUIZ_CREATOR);
        var transcript = UUID.randomUUID();
        commit(5, new Published(transcript, null));
        assertThat(statusFor(anna, "DELIVERED").path("transcriptId").asText()).isEqualTo(transcript.toString());
        var denied = problem(mockMvc.perform(get(PATH, id).param("ownerId", anna.getId().toString())
                .with(user(other.getUsername()))), 404, "resource-not-found");
        assertThat(denied.toString()).doesNotContain(transcript.toString());
        for (var wrongScope : List.of(new Scope(scope.installationId(), UUID.randomUUID()),
                new Scope(UUID.randomUUID(), scope.organizationId()))) {
            stages.committed = new Snapshot(1, wrongScope, source, revision, 5, new Published(transcript, null));
            var result = problem(poll(anna), 404, "resource-not-found");
            assertThat(result.path("detail")).isEqualTo(denied.path("detail"));
        }
        stages.committed = null;
        var missing = problem(poll(anna), 404, "resource-not-found");
        assertThat(missing.path("detail")).isEqualTo(denied.path("detail"));
        assertThat(stages.actors).containsExactly(anna.getId(), other.getId(), anna.getId(), anna.getId(), anna.getId());
    }

    @Test
    void unsupportedStateAndLostReaderAreReadFailuresWhileAnOutageIsAStage() throws Exception {
        stages.committed = new Snapshot(99, scope, source, revision, 1, Step.TRANSCRIBING);
        problem(poll(anna), 503, "processing-failed");
        stages.unavailable = true;
        problem(poll(anna), 503, "processing-failed");
        stages.unavailable = false;
        commit(2, Step.PROVIDER_UNAVAILABLE);
        statusFor(anna, "PROVIDER_UNAVAILABLE");
    }

    @Test
    void disabledByDefaultIncludingDiscoveryAndTheReaderRequirement() {
        new ApplicationContextRunner().withUserConfiguration(RecordingStatusController.class,
                RecordingStatusServiceImpl.class, RecordingRequestPrivacy.class, RecordingStatusErrorHandler.class,
                RecordingUploadController.class, RecordingUploadTransport.class, RecordingUploadErrorHandler.class,
                OpenApiGroupConfig.class, ApiDocumentationService.class).run(context -> {
            assertThat(context).doesNotHaveBean(RecordingStatusController.class)
                    .doesNotHaveBean(RecordingStatusService.class)
                    .doesNotHaveBean(RecordingRequestPrivacy.class)
                    .doesNotHaveBean(RecordingStatusErrorHandler.class)
                    .doesNotHaveBean(RecordingUploadController.class)
                    .doesNotHaveBean(RecordingUploadTransport.class)
                    .doesNotHaveBean(RecordingUploadErrorHandler.class);
            assertThat(context.getBean("mediaGroup", GroupedOpenApi.class).getPathsToMatch())
                    .containsExactly("/api/v1/media/**");
            assertThat(context.getBean(ApiDocumentationService.class).buildSummary().groups())
                    .noneMatch(group -> group.description().contains("recording"));
        });
    }

    @Test
    void mediaAlonePublishesTheTypedContractAndExamples() throws Exception {
        var matcher = new AntPathMatcher();
        assertThat(groups.stream().filter(g -> g.getPathsToMatch().stream()
                .anyMatch(p -> matcher.match(p, PATH))).map(GroupedOpenApi::getGroup)).containsExactly("media");
        var summary = document("/api/v1/api-summary");
        assertThat(summary.path("groups").findValuesAsText("specUrl")).contains("/v3/api-docs/media");
        assertThat(summary.toString()).contains("private recording status");
        for (var path : List.of("/v3/api-docs/media", "/v3/api-docs")) {
            var spec = document(path);
            var operation = spec.path("paths").path(PATH).path("get");
            assertThat(operation.path("operationId").asText()).isEqualTo("getRecordingStatus");
            assertThat(operation.at("/security/0").has("bearerAuth")).isTrue();
            assertThat(operation.at("/parameters/0/schema/format").asText()).isEqualTo("uuid");
            var ok = operation.at("/responses/200/content/application~1json");
            assertThat(ok.at("/schema/$ref").asText()).isEqualTo("#/components/schemas/RecordingStatus");
            var body = json.treeToValue(ok.path("example"), RecordingStatus.class);
            assertThat(body.state()).isEqualTo(RecordingStatus.State.INSUFFICIENT_FUNDS);
            assertThat(body.transcriptionOffer().tokens()).isEqualTo(304);
            assertThat(body.actions()).containsExactly(RecordingStatus.Action.TOP_UP);
            assertThat(json.readTree(json.writeValueAsBytes(body))).isEqualTo(ok.path("example"));
            var schema = spec.at("/components/schemas/RecordingStatus");
            assertThat(schema.path("required")).extracting(JsonNode::asText).containsExactlyInAnyOrder(
                    "state", "sourceRevisionId", "recordingId", "stageVersion", "expiresAt", "actions", "tracks");
            assertThat(schema.at("/properties/state/enum")).extracting(JsonNode::asText)
                    .contains("RECONCILIATION_PENDING", "PROVIDER_UNAVAILABLE", "INVALID_SOURCE", "DELIVERED");
            for (String error : List.of("400", "401", "403", "404", "503")) {
                assertThat(operation.at("/responses/" + error + "/content/application~1problem+json/schema/$ref")
                        .asText()).isEqualTo("#/components/schemas/RecordingProblem");
            }
        }
    }

    private JsonNode document(String url) throws Exception {
        return json.readTree(mockMvc.perform(get(url).with(user(anna.getUsername())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }

    static Stream<Arguments> securityDiagnostics() {
        return Stream.of(200, 401, 404, 503).flatMap(status -> Stream.of(
                Arguments.of(status, "", "recordings", false),
                Arguments.of(status, "", "r%65cordings", false),
                Arguments.of(status, "", "r%65cordings", true),
                Arguments.of(status, "/quiz", "recordings", false),
                Arguments.of(status, "/quiz", "r%65cordings", true)));
    }

    @ParameterizedTest
    @MethodSource("securityDiagnostics")
    void securityDiagnosticsHideTheRecordingId(int status, String contextPath, String route, boolean encodeId)
            throws Exception {
        var segment = encodeId ? encodedRecordingId() : id.toString();
        var path = URI.create(contextPath + "/api/v1/" + route + "/" + segment);
        var request = get(path).contextPath(contextPath);
        var actor = status == 404 ? account(RoleName.ROLE_QUIZ_CREATOR) : anna;
        if (status != 401) request.with(user(actor.getUsername()));
        stages.unavailable = status == 503;

        var chain = (Logger) LoggerFactory.getLogger(FilterChainProxy.class);
        var authorization = (Logger) LoggerFactory.getLogger(RequestMatcherDelegatingAuthorizationManager.class);
        var loggers = List.of(chain, authorization);
        var levels = loggers.stream().map(Logger::getLevel).toList();
        var additive = loggers.stream().map(Logger::isAdditive).toList();
        var captured = new ListAppender<ILoggingEvent>();
        var thread = Thread.currentThread();
        // Observe the real logging attempts before the privacy filter. Retain only logger names.
        var attempted = new ArrayList<String>();
        var probe = new TurboFilter() {
            @Override public FilterReply decide(Marker marker, Logger logger, Level level, String message,
                                               Object[] args, Throwable failure) {
                if (Thread.currentThread() == thread && message != null
                        && (logger == chain && level == Level.DEBUG || logger == authorization && level == Level.TRACE)) {
                    String text = args == null ? message : MessageFormatter.arrayFormat(message, args).getMessage();
                    if (text.contains(id.toString())) attempted.add(logger.getName());
                }
                return FilterReply.NEUTRAL;
            }
        };
        var filters = chain.getLoggerContext().getTurboFilterList();
        filters.add(0, probe);
        captured.start();
        try {
            loggers.forEach(logger -> {
                logger.setAdditive(false);
                logger.addAppender(captured);
                logger.setLevel(logger == chain ? Level.DEBUG : Level.TRACE);
            });
            var result = mockMvc.perform(request);
            switch (status) {
                case 200 -> result.andExpect(status().isOk()).andExpect(jsonPath("$.recordingId").value(id.toString()));
                case 401 -> problem(result, 401, "unauthorized");
                case 404 -> problem(result, 404, "resource-not-found");
                case 503 -> problem(result, 503, "processing-failed");
                default -> throw new AssertionError("Unexpected test status");
            }
            if (status == 401) assertThat(stages.actors).isEmpty();
            else assertThat(stages.actors).containsExactly(actor.getId());
            assertThat(attempted).contains(chain.getName(), authorization.getName());
            var leaks = captured.list.stream().filter(event -> event.getFormattedMessage().contains(id.toString())
                            || event.getFormattedMessage().contains(segment))
                    .map(ILoggingEvent::getLoggerName).distinct().toList();
            assertThat(leaks).as("Security loggers exposing a private recording ID").isEmpty();
        } finally {
            filters.remove(probe);
            for (int i = 0; i < loggers.size(); i++) {
                loggers.get(i).detachAppender(captured);
                loggers.get(i).setLevel(levels.get(i));
                loggers.get(i).setAdditive(additive.get(i));
            }
            captured.stop();
        }
    }

    private String encodedRecordingId() {
        return "%%%02X%s".formatted((int) id.toString().charAt(0), id.toString().substring(1));
    }

    @Test
    void shortInvalidSegmentDoesNotSuppressUnrelatedSecurityDiagnostics() throws Exception {
        var chain = (Logger) LoggerFactory.getLogger(FilterChainProxy.class);
        var level = chain.getLevel();
        var additive = chain.isAdditive();
        var captured = new ListAppender<ILoggingEvent>();
        captured.start();
        try {
            chain.setAdditive(false);
            chain.addAppender(captured);
            chain.setLevel(Level.TRACE);
            problem(mockMvc.perform(get(PATH, "a").with(user(anna.getUsername()))), 400, "invalid-argument");
            // This real chain diagnostic contains the same single letter as the invalid ID.
            assertThat(captured.list).anyMatch(event -> event.getFormattedMessage().contains("Invoking AuthorizationFilter"));
            assertThat(stages.actors).isEmpty();
        } finally {
            chain.detachAppender(captured);
            chain.setLevel(level);
            chain.setAdditive(additive);
            captured.stop();
        }
    }

    @Test
    void detailedMvcDiagnosticsHideTheActualIdentifiersOnSuccessDenialAndOutage() throws Exception {
        UUID transcript = UUID.randomUUID();
        commit(6, new Published(transcript, new GenerationOffer(transcript, UUID.randomUUID(), 45)));
        var other = account(RoleName.ROLE_QUIZ_CREATOR);
        var dispatcher = mockMvc.getDispatcherServlet();
        var loggers = List.of((Logger) LoggerFactory.getLogger(dispatcher.getClass()),
                (Logger) LoggerFactory.getLogger(HandlerMethod.class),
                (Logger) LoggerFactory.getLogger("org.springframework.web.servlet.mvc.method.annotation.HttpEntityMethodProcessor"),
                (Logger) LoggerFactory.getLogger("org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping"),
                (Logger) LoggerFactory.getLogger("org.springframework.transaction.interceptor.TransactionInterceptor"));
        var levels = loggers.stream().map(Logger::getLevel).toList();
        var captured = new ListAppender<ILoggingEvent>();
        captured.start();
        boolean details = dispatcher.isEnableLoggingRequestDetails();
        dispatcher.setEnableLoggingRequestDetails(true);
        loggers.forEach(logger -> { logger.addAppender(captured); logger.setLevel(Level.TRACE); });
        try {
            String encodedId = encodedRecordingId();
            var path = URI.create("/api/v1/r%65cordings/" + encodedId);
            var response = mockMvc.perform(get(path).header("X-Private-Test", "synthetic-header-value")
                            .with(user(anna.getUsername()))).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            var actual = json.readTree(response);
            assertThat(actual.path("transcriptId").asText()).isEqualTo(transcript.toString());
            assertThat(actual.at("/generationOffer/offerId").asText()).isNotBlank();
            problem(poll(other), 404, "resource-not-found");
            stages.unavailable = true;
            problem(poll(anna), 503, "processing-failed");
            var messages = captured.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages).anyMatch(s -> s.contains("Completed 200"))
                    .anyMatch(s -> s.contains("Completed 404")).anyMatch(s -> s.contains("Completed 503"))
                    .anyMatch(s -> s.contains("Writing [RecordingStatus[redacted]]"));
            for (var value : List.of(encodedId, actual.path("recordingId").asText(),
                    actual.path("sourceRevisionId").asText(), actual.path("transcriptId").asText(),
                    actual.at("/generationOffer/offerId").asText(), "private-storage-path", "private-provider-output",
                    "synthetic-header-value")) {
                assertThat(messages).noneMatch(s -> s.contains(value));
            }
        } finally {
            for (int i = 0; i < loggers.size(); i++) {
                loggers.get(i).detachAppender(captured);
                loggers.get(i).setLevel(levels.get(i));
            }
            dispatcher.setEnableLoggingRequestDetails(details);
            captured.stop();
        }
    }
}
