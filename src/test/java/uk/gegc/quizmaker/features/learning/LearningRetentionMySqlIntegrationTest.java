package uk.gegc.quizmaker.features.learning;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.support.AbstractTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.auth.application.AuthSessionService;
import uk.gegc.quizmaker.features.category.domain.model.Category;
import uk.gegc.quizmaker.features.category.domain.repository.CategoryRepository;
import uk.gegc.quizmaker.features.learning.application.LearningDueSelectionService;
import uk.gegc.quizmaker.features.learning.application.LearningHistorySelectionService;
import uk.gegc.quizmaker.features.learning.application.LearningRestoreControl;
import uk.gegc.quizmaker.features.learning.application.LearningRestoreControl.Erasure;
import uk.gegc.quizmaker.features.learning.application.LearningRestoreControl.Receipt;
import uk.gegc.quizmaker.features.learning.application.LearningRetention;
import uk.gegc.quizmaker.features.learning.application.LearningRetentionAuthority;
import uk.gegc.quizmaker.features.learning.application.impl.LearningRecoveryGate;
import uk.gegc.quizmaker.features.learning.application.impl.LearningRetentionServiceImpl;
import uk.gegc.quizmaker.features.learning.application.LearningRetention.Recovery;
import uk.gegc.quizmaker.features.learning.domain.model.LearningHistorySelection;
import uk.gegc.quizmaker.features.learning.domain.model.LearningRetentionException;
import uk.gegc.quizmaker.features.learning.domain.model.LearningSession;
import uk.gegc.quizmaker.features.learning.infra.repository.JdbcLearningErasureGraph;
import uk.gegc.quizmaker.features.learning.infra.repository.JdbcLearningRetention;
import uk.gegc.quizmaker.features.question.api.dto.CreateQuestionRequest;
import uk.gegc.quizmaker.features.question.application.QuestionContracts;
import uk.gegc.quizmaker.features.question.application.QuestionService;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.application.QuizRevisionPublicationService;
import uk.gegc.quizmaker.features.quiz.domain.model.Quiz;
import uk.gegc.quizmaker.features.quiz.domain.model.QuizStatus;
import uk.gegc.quizmaker.features.quiz.domain.model.Visibility;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRepository;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import io.micrometer.core.instrument.MeterRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static uk.gegc.quizmaker.features.learning.application.LearningRestoreControl.Evidence.*;
import uk.gegc.quizmaker.features.learning.application.LearningRetention.Blocker;
import uk.gegc.quizmaker.features.learning.application.LearningRetention.Backup;
import uk.gegc.quizmaker.features.learning.application.LearningRetention.Preview;
import uk.gegc.quizmaker.features.learning.application.LearningRetention.Progress;
import uk.gegc.quizmaker.features.learning.application.LearningRetention.Scope;
import uk.gegc.quizmaker.features.learning.application.LearningRetention.State;
import uk.gegc.quizmaker.features.learning.application.LearningRetention.Step;
import static uk.gegc.quizmaker.features.learning.domain.model.LearningRetentionException.Reason.*;

@Tag("db-serial")
@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = LearningRetentionMySqlIntegrationTest.SchemaCleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@TestPropertySource(properties = {
        "spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate",
        "quizmaker.learning.sessions-enabled=true", "quizmaker.learning.sets-enabled=true",
        "quizmaker.learning.nested-sessions-enabled=true", "quizmaker.learning.custom-plans-enabled=true",
        "quizmaker.learning.custom-reviews-enabled=true", "quizmaker.learning.due.max-batch-size=20"
})
class LearningRetentionMySqlIntegrationTest {
    private static final String CATALOG = "learning_1048_" + UUID.randomUUID().toString().replace("-", "");
    private static final String SNAPSHOT = CATALOG + "_snapshot";
    private static final String UPGRADE = CATALOG + "_upgrade";
    private static final String ROOT = "/api/v1/learning";
    private static final UUID INSTALLATION = UUID.randomUUID();
    private static final UUID OPERATOR = UUID.randomUUID();
    private static final TestClock CLOCK = new TestClock();
    private static final Installation INSTALL = new Installation();
    private static final List<String> SNAPSHOT_TABLES = List.of(
            "learning_session", "learning_session_create_receipt", "learning_form", "learning_form_item",
            "learning_form_option", "learning_history_mistake", "learning_history_result", "learning_session_start",
            "learning_session_response", "learning_schedule_slot", "learning_schedule_cycle", "learning_fsrs_state",
            "learning_schedule_receipt", "learning_review_event", "learning_cycle_session", "learning_enrollment",
            "learning_enrollment_item", "learning_plan", "learning_plan_version", "learning_plan_quiz_default",
            "learning_plan_question_override", "learning_custom_state", "learning_plan_command",
            "learning_custom_stage", "learning_custom_change", "learning_set_graph", "learning_set",
            "learning_set_member", "learning_set_command", "learning_retention_fence",
            "learning_retention_request", "learning_retention_step", "learning_retention_replay");

    @TestBean(name = "clock", methodName = "testClock") Clock applicationClock;
    @TestBean(name = "authAdmissionClock", methodName = "testClock") Clock admissionClock;
    @org.springframework.boot.test.context.TestConfiguration
    static class ControlConfig {
        @org.springframework.context.annotation.Bean LearningRetentionAuthority authority() { return INSTALL::grant; }
        @org.springframework.context.annotation.Bean LearningRestoreControl restore() { return INSTALL; }
    }

    static Clock testClock() { return CLOCK; }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> url(CATALOG) + "&createDatabaseIfNotExist=true");
        properties.add("spring.datasource.username", LearningRetentionMySqlIntegrationTest::adminUser);
        properties.add("spring.datasource.password", LearningRetentionMySqlIntegrationTest::adminPassword);
    }

    public static class SchemaCleanup extends AbstractTestExecutionListener {
        @Override public int getOrder() { return 1000; }
        @Override public void afterTestClass(TestContext context) {
            database("").execute("DROP DATABASE IF EXISTS " + SNAPSHOT);
            database("").execute("DROP DATABASE IF EXISTS " + UPGRADE);
            database("").execute("DROP DATABASE IF EXISTS " + CATALOG);
        }
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate sql;
    @Autowired PlatformTransactionManager transactions;
    @Autowired UserRepository users;
    @Autowired CategoryRepository categories;
    @Autowired QuizRepository quizzes;
    @Autowired QuestionService authoring;
    @Autowired QuizRevisionPublicationService publications;
    @Autowired AuthSessionService authSessions;
    @Autowired ExecutionAuditService audit;
    @Autowired MeterRegistry metrics;
    @Autowired LearningRetention retention;
    @Autowired LearningDueSelectionService dueSelection;
    @Autowired LearningHistorySelectionService historySelection;
    @MockitoSpyBean JdbcLearningErasureGraph graph;
    @TempDir Path evidence;
    TransactionTemplate tx;

    @BeforeEach void setup() {
        CLOCK.now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        tx = new TransactionTemplate(transactions);
    }

    @AfterEach void clearInstallation() {
        INSTALL.confirmed.clear();
        INSTALL.learners.clear();
        INSTALL.protectedLearners.clear();
        INSTALL.windows.clear();
        INSTALL.histories.clear();
        INSTALL.unavailable.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void restoresPrivateLearningOnlyAfterVerifiedReplayOfAnActualErase() throws Exception {
        // Exercise the actual enrollment, mixed FSRS/custom writers, and nested session API.
        var anna = persona("anna");
        var boris = persona("boris");
        var source = published(anna);
        var custom = published(anna);
        enroll(anna, source);
        var plan = createPlan(anna).at("/plan/planId").asText();
        var binding = command(custom).put("expectedVersion", 0).put("planId", plan);
        binding.remove("configuration");
        request(anna, "/plan-bindings", binding);
        var change = command(custom).put("questionRevisionId", custom.question().toString())
                .put("action", "ENROLL").put("strategy", "CUSTOM").put("confirmed", false);
        change.remove("configuration");
        request(anna, "/plan-cycles", change);
        var child = request(anna, "/sets", id().put("name", "Private science")).path("set");
        child = member(anna, child, json.createObjectNode().put("kind", "QUIZ").set("source", memberSource(source)));
        member(anna, child, json.createObjectNode().put("kind", "QUIZ").set("source", memberSource(custom)));
        var parent = request(anna, "/sets", id().put("name", "Private study")).path("set");
        member(anna, parent, json.createObjectNode().put("kind", "SET").put("childSetId", child.path("setId").asText()));
        var start = id().put("limit", 2);
        start.putObject("source").put("kind", "NESTED_SET").put("setId", parent.path("setId").asText()).put("version", 1);
        config(start);
        var session = request(anna, "/sessions", start);
        assertThat(session.path("items").size()).isEqualTo(2);
        var scope = scope(anna);
        var active = retention.preview(scope);
        assertThat(active.blocker()).isEqualTo(Blocker.ACTIVE_SESSION);
        assertThat(retention.erase(confirm(scope, active)).blocker()).isEqualTo(Blocker.ACTIVE_SESSION);
        var sid = session.path("sessionId").asText();
        request(anna, "/sessions/" + sid + "/responses", response(session, 1));
        var second = response(read(anna, "/sessions/" + sid), 2);
        assertThat(request(anna, "/sessions/" + sid + "/responses", second).path("completed").asBoolean()).isTrue();
        assertThat(count("learning_review_event", anna.id())).isEqualTo(1);
        assertThat(count("learning_custom_change", anna.id())).isEqualTo(1);
        var otherPlan = createPlan(boris).at("/plan/planId").asText();

        var original = retention.preview(scope);
        CLOCK.now = CLOCK.now.atZone(ZoneOffset.UTC).plusMonths(25).toInstant();
        anna = refresh(anna);
        boris = refresh(boris);
        assertThat(retention.preview(scope)).isEqualTo(original);
        assertThat(read(anna, "/sessions/" + sid).path("items").size()).isEqualTo(2);
        snapshot();
        var step = confirm(scope, original);
        var finished = finish(step);
        assertThat(finished.removedRows()).isEqualTo(original.rows().values().stream().mapToLong(Long::longValue).sum());
        assertThat(retention.progress(scope, step.requestId())).isEqualTo(finished);
        assertThat(retention.preview(scope).rows().values()).allMatch(count -> count == 0);
        assertThat(finished.backup()).isEqualTo(Backup.PENDING_VERIFICATION);
        assertThat(read(boris, "/plans/" + otherPlan).path("planId").asText()).isEqualTo(otherPlan);
        assertThat(count("learning_prepared_publication", null)).isGreaterThanOrEqualTo(2);

        // Persist only the committed removal fact outside the catalog being restored.
        var proofFile = evidence.resolve("learning-erasure.json");
        json.writeValue(proofFile.toFile(), committedHistory(step));
        var originalReceipt = retention.erase(step);
        restoreSnapshot();
        assertThat(count("learning_session_response", anna.id())).isEqualTo(2);
        assertThat(new JdbcLearningRetention(sql).work(step.requestId())).isEmpty();
        var restoreId = UUID.randomUUID();
        var snapshotId = UUID.randomUUID();
        var lineageId = UUID.randomUUID();
        var evidenceId = UUID.randomUUID();
        INSTALL.unavailable.add(anna.id());
        denied(anna, "/sessions/" + sid, 503);
        INSTALL.unavailable.remove(anna.id());
        INSTALL.windows.put(anna.id(), new LearningRestoreControl.Window(restoreId, snapshotId, lineageId,
                evidenceId, scope, PENDING, null));
        denied(anna, "/plans/" + plan, 503);
        denied(anna, "/sets/" + parent.path("setId").asText() + "/items?window=DUE&limit=10", 503);
        mvc.perform(postRequest(anna, "/sessions/" + sid + "/responses", second)).andExpect(status().isServiceUnavailable());
        assertThat(count("learning_session_response", anna.id())).isEqualTo(2);

        // Fresh executor and JDBC objects read the restored catalog and trust the external coverage, not memory of the erase.
        var recovered = freshExecutor();
        assertThat(recovered.replay(scope, restoreId).state()).isEqualTo(State.PENDING);
        var restored = json.readValue(proofFile.toFile(), OriginalHistory.class);
        INSTALL.windows.put(anna.id(), new LearningRestoreControl.Window(restoreId, snapshotId, lineageId,
                evidenceId, scope, VERIFIED_ERASURE, restored.proof()));

        INSTALL.protectedLearners.add(anna.id());
        assertThat(recovered.replay(scope, restoreId).state()).isEqualTo(State.PENDING);
        assertThat(count("learning_session_response", anna.id())).isEqualTo(2);
        denied(anna, "/sessions/" + sid, 503);
        INSTALL.protectedLearners.remove(anna.id());

        // A verified cut cannot open access until its original receipt history is available.
        assertThat(recovered.replay(scope, restoreId).state()).isEqualTo(State.PENDING);
        assertThat(count("learning_session_response", anna.id())).isEqualTo(2);
        INSTALL.histories.put(step.requestId(), restored);
        assertThat(restored.proof().steps()).isGreaterThan(16);
        assertThat(recovered.replay(scope, restoreId).state()).isEqualTo(State.IN_PROGRESS);
        assertThat(new JdbcLearningRetention(sql).checkpoint(anna.id(), restoreId).orElseThrow().receiptPosition())
                .isEqualTo(16);
        assertThat(count("learning_session_response", anna.id())).isEqualTo(2);
        denied(anna, "/sessions/" + sid, 503);

        Recovery replay = finishReplay(scope, restoreId);
        assertThat(recovered.progress(scope, step.requestId())).isEqualTo(finished);
        assertThat(recovered.erase(step)).isEqualTo(originalReceipt);
        assertThat(replay.firstErasedAt()).isEqualTo(finished.firstErasedAt());
        assertThat(replay.backupDeadline()).isEqualTo(finished.backupDeadline());
        assertThat(freshExecutor().replay(scope, restoreId)).isEqualTo(replay);
        denied(anna, "/sessions/" + sid, 404);
        denied(anna, "/plans/" + plan, 404);
        assertThat(count("learning_session_response", anna.id())).isZero();
        assertThat(count("learning_review_event", anna.id())).isZero();
        assertThat(read(boris, "/plans/" + otherPlan).path("planId").asText()).isEqualTo(otherPlan);
        assertThat(read(anna, "/plans?limit=10").path("items").isEmpty()).isTrue();
        INSTALL.windows.put(anna.id(), new LearningRestoreControl.Window(restoreId, UUID.randomUUID(), lineageId,
                evidenceId, scope, VERIFIED_ERASURE, restored.proof()));
        denied(anna, "/plans?limit=10", 503);
    }

    @Test
    void rollsBackReachedDeletionAndAllowsIndependentWorkWhileTheLearnerIsLocked() throws Exception {
        var anna = persona("rollback");
        var boris = persona("independent");
        var scope = scope(anna);
        createPlan(anna);
        var outdated = retention.preview(scope);
        createPlan(anna);
        assertThat(retention.erase(confirm(scope, outdated)).blocker()).isEqualTo(Blocker.CHANGED);
        var preview = retention.preview(scope);
        var step = confirm(scope, preview);
        assertThatThrownBy(() -> retention.preview(new Scope(UUID.randomUUID(), anna.id())))
                .isInstanceOf(LearningRetentionException.class);
        INSTALL.protectedLearners.add(anna.id());
        assertThat(retention.erase(step).blocker()).isEqualTo(Blocker.PROTECTED);
        INSTALL.protectedLearners.remove(anna.id());

        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            var result = (JdbcLearningErasureGraph.Batch) invocation.callRealMethod();
            if (anna.id().equals(invocation.getArgument(0))) {
                assertThat(result.removed()).isEqualTo(2);
                assertThat(count("learning_plan_command", anna.id())).isZero();
                reached.countDown();
                if (!release.await(8, TimeUnit.SECONDS)) throw new AssertionError("Peer did not finish");
                throw new IllegalStateException("Synthetic post-delete fault");
            }
            return result;
        }).when(graph).eraseBatch(any(UUID.class), anyInt());
        var executor = Executors.newFixedThreadPool(2);
        try {
            var failure = executor.submit(() -> retention.erase(step));
            assertThat(reached.await(6, TimeUnit.SECONDS)).isTrue();
            assertThat(executor.submit(() -> createPlan(boris)).get(5, TimeUnit.SECONDS).at("/plan/planId").asText())
                    .isNotBlank();
            assertThat(count("learning_plan", boris.id())).isEqualTo(1);
            release.countDown();
            assertThatThrownBy(() -> failure.get(8, TimeUnit.SECONDS)).hasCauseInstanceOf(LearningRetentionException.class);
        } finally {
            release.countDown();
            executor.shutdownNow();
            doCallRealMethod().when(graph).eraseBatch(any(UUID.class), anyInt());
        }
        assertThat(count("learning_plan_command", anna.id())).isEqualTo(2);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM learning_retention_request WHERE request_id=UUID_TO_BIN(?)",
                Long.class, step.requestId().toString())).isZero();
        var first = retention.erase(step);
        assertThat(retention.erase(step)).isEqualTo(first);
        denied(anna, "/plans?limit=10", 503);
        INSTALL.protectedLearners.add(anna.id());
        var next = new Step(scope, step.requestId(), step.previewVersion(), first.nextStep());
        assertThat(retention.erase(next).blocker()).isEqualTo(Blocker.PROTECTED);
        assertThat(retention.progress(scope, step.requestId()).removedRows()).isEqualTo(2);
        INSTALL.protectedLearners.remove(anna.id());
        assertThat(finish(step).removedRows()).isEqualTo(preview.rows().values().stream().mapToLong(Long::longValue).sum());
        assertThat(count("learning_plan", boris.id())).isEqualTo(1);
        assertThat(sql.queryForObject("""
                SELECT COUNT(*) FROM execution_audit_fact
                WHERE correlation_id=UUID_TO_BIN(?) AND resource_type='LEARNING'
                """, Long.class, step.requestId().toString())).isEqualTo(3);
    }

    @Test
    void persistsBatchProgressAndKeepsGapsDistinctFromVerifiedEmptyCoverage() throws Exception {
        var anna = persona("many");
        var scope = scope(anna);
        for (int n = 0; n < 67; n++) {
            CLOCK.now = CLOCK.now.plusSeconds(2);
            createPlan(anna);
        }
        var step = confirm(scope, retention.preview(scope));
        var first = retention.erase(step);
        assertThat(first.removedRows()).isEqualTo(64);
        assertThat(count("learning_plan_command", anna.id())).isEqualTo(3);
        assertThat(retention.erase(step)).isEqualTo(first);
        assertThat(finish(step).removedRows()).isEqualTo(201);

        var other = persona("verified-empty");
        var plan = createPlan(other).at("/plan/planId").asText();
        var window = new LearningRestoreControl.Window(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), scope(other), VERIFIED_EMPTY, null);
        INSTALL.windows.put(other.id(), window);
        denied(other, "/plans/" + plan, 503);
        assertThat(freshExecutor().replay(scope(other), window.restoreId()).state()).isEqualTo(State.COMPLETE);
        assertThat(read(other, "/plans/" + plan).path("planId").asText()).isEqualTo(plan);
    }

    @Test
    void reconcilesTheOriginalLedgerAndBothReceiptsFromASnapshotBetweenEraseSteps() throws Exception {
        var anna = persona("intermediate");
        var scope = scope(anna);
        var plan = createPlan(anna).at("/plan/planId").asText();
        var step = confirm(scope, retention.preview(scope));
        var first = retention.erase(step);
        assertThat(first.state()).isEqualTo(State.IN_PROGRESS);
        CLOCK.now = CLOCK.now.plusSeconds(5);
        assertThat(metrics.get("quizmaker.learning.retention.oldest_pending_ms").gauge().value())
                .isGreaterThanOrEqualTo(5_000);
        snapshot();

        var next = new Step(scope, step.requestId(), step.previewVersion(), first.nextStep());
        var second = retention.erase(next);
        CLOCK.now = CLOCK.now.plusSeconds(12);
        var completed = finish(step);
        var trusted = committedHistory(step);
        assertThat(metrics.get("quizmaker.learning.retention.oldest_pending_ms").gauge().value())
                .isCloseTo(0, within(0.01));

        restoreSnapshot();
        var records = new JdbcLearningRetention(sql);
        assertThat(records.work(step.requestId()).orElseThrow().status().nextStep()).isEqualTo(first.nextStep());
        assertThat(records.receipt(next)).isEmpty();
        var window = restoredWindow(scope, trusted);
        var runner = freshExecutor();
        assertThat(runner.replay(scope, window.restoreId()).state()).isEqualTo(State.IN_PROGRESS); // receipt batch
        assertThat(runner.replay(scope, window.restoreId()).state()).isEqualTo(State.IN_PROGRESS); // actual graph write
        assertThat(count("learning_plan", anna.id())).isOne();
        INSTALL.protectedLearners.add(anna.id());
        assertThat(runner.replay(scope, window.restoreId()).state()).isEqualTo(State.PENDING);
        assertThat(count("learning_plan", anna.id())).isOne();
        denied(anna, "/plans/" + plan, 503);
        INSTALL.protectedLearners.remove(anna.id());

        // A V217 checkpoint with the original restore fence still held can continue.
        assertThat(records.checkpoint(anna.id(), window.restoreId()).orElseThrow().complete()).isFalse();
        useV217CheckpointFormat(window);
        assertThat(finishReplay(scope, window.restoreId()).backupDeadline()).isEqualTo(completed.backupDeadline());
        assertThat(freshExecutor().progress(scope, step.requestId())).isEqualTo(completed);
        assertThat(freshExecutor().erase(step)).isEqualTo(first);
        assertThat(freshExecutor().erase(next)).isEqualTo(second);
        assertThat(records.originalReceipt(step.requestId(), next.position())).contains(trusted.receipts().get(1));
        denied(anna, "/plans/" + plan, 404);
        INSTALL.windows.remove(anna.id());
        assertThat(freshExecutor().progress(scope, step.requestId())).isEqualTo(completed);
        assertThat(freshExecutor().erase(next)).isEqualTo(second);
    }

    @Test
    void completedV217CheckpointLeavesPlansCreatedAfterReplayIntact() throws Exception {
        var anna = persona("v217-complete");
        var scope = scope(anna);
        var oldPlan = createPlan(anna).at("/plan/planId").asText();
        snapshot();

        var step = confirm(scope, retention.preview(scope));
        finish(step);
        var history = committedHistory(step);
        restoreSnapshot();
        var window = restoredWindow(scope, history);
        var completed = finishReplay(scope, window.restoreId());
        denied(anna, "/plans/" + oldPlan, 404);

        var newPlan = createPlan(anna).at("/plan/planId").asText();
        assertThat(freshExecutor().replay(scope, window.restoreId())).isEqualTo(completed);
        assertThat(read(anna, "/plans/" + newPlan).path("planId").asText()).isEqualTo(newPlan);

        // Keep the committed graph and completion marker. Model the checkpoint format left by V217.
        useV217CheckpointFormat(window);
        var records = new JdbcLearningRetention(sql);
        var checkpoint = records.checkpoint(anna.id(), window.restoreId()).orElseThrow();
        assertThat(checkpoint.complete()).isTrue();
        var fence = records.lock(anna.id(), false, false);

        var replay = freshExecutor().replay(scope, window.restoreId());
        for (int attempt = 0; attempt < 20 && replay.state() == State.IN_PROGRESS; attempt++) {
            replay = freshExecutor().replay(scope, window.restoreId());
        }
        assertThat(count("learning_plan", anna.id())).as("plan created after V217 replay").isOne();
        assertThat(replay.state()).isEqualTo(State.PENDING);
        assertThat(freshExecutor().replay(scope, window.restoreId())).isEqualTo(replay);
        assertThat(records.checkpoint(anna.id(), window.restoreId())).contains(checkpoint);
        assertThat(records.lock(anna.id(), false, false)).isEqualTo(fence);
        denied(anna, "/plans/" + newPlan, 503);

        // Once the installation identifies the scope as live, its new plan remains readable.
        INSTALL.windows.remove(anna.id());
        assertThat(read(anna, "/plans/" + newPlan).path("planId").asText()).isEqualTo(newPlan);
    }

    @Test
    void disagreedCustomChangeOwnershipBlocksLiveErasureAndReplayInBothDirections() throws Exception {
        var anna = persona("owner-mismatch");
        var boris = persona("wrong-reference");
        var source = published(anna);
        var plan = createPlan(anna).at("/plan/planId").asText();
        var binding = command(source).put("expectedVersion", 0).put("planId", plan);
        binding.remove("configuration");
        request(anna, "/plan-bindings", binding);
        var custom = command(source).put("questionRevisionId", source.question().toString())
                .put("action", "ENROLL").put("strategy", "CUSTOM").put("confirmed", false);
        custom.remove("configuration");
        request(anna, "/plan-cycles", custom);
        var session = request(anna, "/sessions", command(source).put("limit", 1));
        assertThat(request(anna, "/sessions/" + session.path("sessionId").asText() + "/responses",
                response(session, 1)).path("completed").asBoolean()).isTrue();
        createPlan(boris);
        var annaScope = scope(anna);
        var borisScope = scope(boris);
        var annaStep = confirm(annaScope, retention.preview(annaScope));
        var borisStep = confirm(borisScope, retention.preview(borisScope));
        assertThat(count("learning_custom_change", anna.id())).isOne();
        // The real writer never produces this mismatch. Model a bad ownership link in an old snapshot.
        assertThat(sql.update("""
                UPDATE learning_custom_change SET learner_id=UUID_TO_BIN(?) WHERE learner_id=UUID_TO_BIN(?)
                """, boris.id().toString(), anna.id().toString())).isOne();
        for (var step : List.of(annaStep, borisStep)) {
            assertThat(retention.preview(step.scope()).blocker()).isEqualTo(Blocker.UNCLASSIFIED);
            assertThat(retention.erase(step).blocker()).isEqualTo(Blocker.UNCLASSIFIED);
        }
        assertThat(count("learning_custom_change", boris.id())).isOne();
        snapshot();

        // Establish both erasure proofs from real successful execution after correcting the live fixture.
        assertThat(sql.update("""
                UPDATE learning_custom_change SET learner_id=UUID_TO_BIN(?) WHERE learner_id=UUID_TO_BIN(?)
                """, anna.id().toString(), boris.id().toString())).isOne();
        finish(annaStep);
        finish(borisStep);
        var annaHistory = committedHistory(annaStep);
        var borisHistory = committedHistory(borisStep);
        restoreSnapshot();

        var annaWindow = restoredWindow(annaScope, annaHistory);
        var borisWindow = restoredWindow(borisScope, borisHistory);
        assertThat(freshExecutor().replay(annaScope, annaWindow.restoreId()).state()).isEqualTo(State.PENDING);
        assertThat(freshExecutor().replay(borisScope, borisWindow.restoreId()).state()).isEqualTo(State.PENDING);
        assertThat(count("learning_custom_change", boris.id())).isOne();
        assertThat(count("learning_schedule_cycle", anna.id())).isOne();
        denied(anna, "/plans/" + plan, 503);
    }

    @Test
    void managedSelectionsKeepReadOnlyTransactionsAndPinTheLearnerWithoutCreatingAFence() throws Exception {
        var anna = persona("read-only");
        var published = published(anna);
        var source = new LearningSession.Source(1, published.quiz(), published.revision(), published.schema());
        var due = new LearningDueSelectionService.Select(1, source, 1, null);
        var history = new LearningHistorySelectionService.Select(1, source, LearningHistorySelection.Mode.UNSEEN_ONLY,
                1, null);
        var scope = scope(anna);
        var step = confirm(scope, retention.preview(scope));
        var pool = Executors.newSingleThreadExecutor();
        try {
            assertThat(asPrincipal(anna, () -> dueSelection.select(due)).items()).isEmpty();
            assertThat(asPrincipal(anna, () -> historySelection.select(history)).items())
                    .extracting(LearningHistorySelection.Item::questionRevisionId).containsExactly(published.question());

            var pending = readCommitted(true).execute(status -> asPrincipal(anna, () -> {
                assertThat(dueSelection.select(due).items()).isEmpty();
                assertThat(historySelection.select(history).items()).hasSize(1);
                assertThat(count("learning_retention_fence", anna.id())).isZero();
                var erasure = pool.submit(() -> retention.erase(step));
                awaitUserLock(erasure);
                return erasure;
            }));
            assertThat(pending.get(10, TimeUnit.SECONDS).state()).isEqualTo(State.COMPLETE);

            enroll(anna, published);
            readCommitted(false).executeWithoutResult(status -> asPrincipal(anna, () -> {
                assertThat(dueSelection.select(due).items()).hasSize(1);
                assertThat(historySelection.select(history).items()).hasSize(1);
                return null;
            }));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void cycleRestartAndErasureForTheSameLearnerSerializeInBothOrders() throws Exception {
        var anna = persona("cycle-race");
        var source = published(anna);
        enroll(anna, source);
        var scope = scope(anna);
        var earlier = confirm(scope, retention.preview(scope));
        var pool = Executors.newFixedThreadPool(2);
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try {
            var restart = restart(anna, source);
            var blocked = readCommitted(false).execute(status -> {
                try {
                    request(anna, "/plan-cycles", restart);
                    var erasure = pool.submit(() -> retention.erase(earlier));
                    awaitUserLock(erasure);
                    return erasure;
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
            });
            assertThat(blocked.get(10, TimeUnit.SECONDS).blocker()).isEqualTo(Blocker.CHANGED);
            assertThat(count("learning_schedule_cycle", anna.id())).isEqualTo(2);

            var newRestart = restart(anna, source);
            var step = confirm(scope, retention.preview(scope));
            doAnswer(invocation -> {
                var batch = (JdbcLearningErasureGraph.Batch) invocation.callRealMethod();
                assertThat(batch.removed()).isPositive();
                reached.countDown();
                if (!release.await(12, TimeUnit.SECONDS)) throw new AssertionError("Cycle restart did not reach its lock");
                return batch;
            }).when(graph).eraseBatch(any(UUID.class), anyInt());

            var erasure = pool.submit(() -> retention.erase(step));
            assertThat(reached.await(8, TimeUnit.SECONDS)).isTrue();
            var replacement = pool.submit(() -> mvc.perform(postRequest(anna, "/plan-cycles", newRestart))
                    .andReturn().getResponse().getStatus());
            awaitUserLock(replacement);
            release.countDown();
            assertThat(erasure.get(10, TimeUnit.SECONDS).state()).isEqualTo(State.IN_PROGRESS);
            assertThat(replacement.get(10, TimeUnit.SECONDS)).isEqualTo(503);
            assertThat(count("learning_schedule_cycle", anna.id())).isEqualTo(2);
            assertThat(finish(step).state()).isEqualTo(State.COMPLETE);
        } finally {
            release.countDown();
            pool.shutdownNow();
            doCallRealMethod().when(graph).eraseBatch(any(UUID.class), anyInt());
        }
    }

    private ObjectNode restart(Persona owner, Source source) throws Exception {
        var cycle = read(owner, "/plan-cycles/" + source.question() + "?quizId=" + source.quiz()
                + "&quizRevisionId=" + source.revision() + "&revisionSchemaVersion=" + source.schema());
        var input = command(source).put("action", "RESTART").put("strategy", "FSRS")
                .put("questionRevisionId", source.question().toString()).put("confirmed", true);
        input.remove("configuration");
        input.putObject("expected").put("cycleId", cycle.path("cycleId").asText())
                .put("cycleVersion", cycle.path("cycleVersion").asLong()).put("sequence", cycle.path("sequence").asLong());
        return input;
    }

    private TransactionTemplate readCommitted(boolean readOnly) {
        var template = new TransactionTemplate(transactions);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        template.setReadOnly(readOnly);
        return template;
    }

    private void awaitUserLock(Future<?> operation) {
        var observer = database("");
        var deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        while (System.nanoTime() < deadline && !operation.isDone()) {
            var waiting = observer.queryForObject("""
                    SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    WHERE l.OBJECT_SCHEMA=? AND l.OBJECT_NAME='users'
                    """, Long.class, CATALOG);
            if (waiting != null && waiting > 0) return;
            try { Thread.sleep(25); }
            catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new AssertionError(failure);
            }
        }
        throw new AssertionError("The concurrent operation did not reach the learner account lock");
    }

    private OriginalHistory committedHistory(Step step) {
        var store = new JdbcLearningRetention(sql);
        var work = store.work(step.requestId()).orElseThrow();
        var status = work.status();
        assertThat(status.completedAt()).isNotNull();
        var proof = new Erasure(step.requestId(), work.actor(), work.version(), work.startedAt(), status.nextStep(),
                status.removedRows(), status.firstErasedAt(), status.completedAt());
        var receipts = new ArrayList<Receipt>();
        for (long position = 0; position < proof.steps(); position++) {
            receipts.add(store.originalReceipt(step.requestId(), position).orElseThrow());
        }
        return new OriginalHistory(proof, List.copyOf(receipts));
    }

    private static LearningRestoreControl.Window restoredWindow(Scope scope, OriginalHistory history) {
        INSTALL.histories.put(history.proof().requestId(), history);
        var window = new LearningRestoreControl.Window(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), scope, VERIFIED_ERASURE, history.proof());
        INSTALL.windows.put(scope.learnerId(), window);
        return window;
    }

    private void useV217CheckpointFormat(LearningRestoreControl.Window window) {
        var proof = window.erasure();
        var scope = window.scope();
        var legacyBinding = String.join("/", window.snapshotId().toString(), window.lineageId().toString(),
                window.evidenceId().toString(), scope.installationId().toString(), scope.learnerId().toString(),
                window.evidence().name(), proof.requestId().toString(), proof.previewVersion().toString(),
                proof.firstErasedAt().toString(), proof.completedAt().toString());
        assertThat(sql.update("""
                UPDATE learning_retention_replay SET binding=?,receipt_position=0
                WHERE restore_id=UUID_TO_BIN(?) AND learner_id=UUID_TO_BIN(?)
                """, legacyBinding, window.restoreId().toString(), scope.learnerId().toString())).isOne();
    }

    private Recovery finishReplay(Scope scope, UUID restoreId) {
        for (int i = 0; i < 80; i++) {
            var replay = freshExecutor().replay(scope, restoreId);
            assertThat(replay.state()).isNotEqualTo(State.PENDING);
            if (replay.state() == State.COMPLETE) return replay;
        }
        throw new AssertionError("Replay did not advance through verified receipt and graph batches");
    }

    private record OriginalHistory(Erasure proof, List<Receipt> receipts) { }

    private static <T> T asPrincipal(Persona owner, Supplier<T> work) {
        var principal = org.springframework.security.core.userdetails.User.withUsername(owner.name())
                .password("unused").authorities(List.of()).build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                principal, null, List.of()));
        try { return work.get(); } finally { SecurityContextHolder.clearContext(); }
    }

    @Test
    void migrationKeepsTheOriginalPendingAgeAndExistingReceipt() throws Exception {
        database("").execute("CREATE DATABASE " + UPGRADE);
        var dataSource = new DriverManagerDataSource(url(UPGRADE), adminUser(), adminPassword());
        try (var connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection,
                    new ClassPathResource("db/migration/V217__track_private_learning_erasure.sql"));
        }
        var old = new JdbcTemplate(dataSource);
        var request = UUID.randomUUID();
        var learner = UUID.randomUUID();
        var version = UUID.randomUUID();
        var started = CLOCK.now.minusSeconds(40);
        var at = java.time.LocalDateTime.ofInstant(started, ZoneOffset.UTC);
        old.update("""
                INSERT INTO learning_retention_request
                    (request_id,installation_id,learner_id,actor_id,graph_version,next_step,phase,removed_rows,first_erased_at)
                VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),1,1,1,?)
                """, request.toString(), INSTALLATION.toString(), learner.toString(), OPERATOR.toString(), version.toString(), at);
        old.update("""
                INSERT INTO learning_retention_step(request_id,position,removed_rows,first_erased_at,recorded_at)
                VALUES(UUID_TO_BIN(?),0,1,?,?)
                """, request.toString(), at, at);
        try (var connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection,
                    new ClassPathResource("db/migration/V218__reconcile_learning_erasure_receipts.sql"));
        }
        var upgraded = new JdbcLearningRetention(old);
        assertThat(upgraded.oldestPending()).contains(started);
        assertThat(upgraded.work(request).orElseThrow().startedAt()).isEqualTo(started);
        assertThat(upgraded.originalReceipt(request, 0)).contains(new Receipt(0, 1, started, started, null));
    }

    private LearningRetention freshExecutor() {
        var records = new JdbcLearningRetention(sql);
        var authority = Optional.<LearningRetentionAuthority>of(INSTALL::grant);
        var gate = new LearningRecoveryGate(records, Optional.of(INSTALL), authority, true);
        return new LearningRetentionServiceImpl(records, new JdbcLearningErasureGraph(sql), gate, authority, audit,
                CLOCK, metrics, transactions);
    }

    private Progress finish(Step step) {
        for (int i = 0; i < 80; i++) {
            var value = freshExecutor().erase(step);
            assertThat(value.state()).isNotEqualTo(State.PENDING);
            if (value.state() == State.COMPLETE) return value;
            step = new Step(step.scope(), step.requestId(), step.previewVersion(), value.nextStep());
        }
        throw new AssertionError("Erasure did not advance through its bounded stages");
    }

    private static Scope scope(Persona user) { return new Scope(INSTALLATION, user.id()); }

    private static Step confirm(Scope scope, Preview preview) {
        var step = new Step(scope, UUID.randomUUID(), preview.version(), 0);
        INSTALL.confirmed.put(step.requestId(), step);
        return step;
    }

    private void snapshot() {
        database("").execute("DROP DATABASE IF EXISTS " + SNAPSHOT);
        database("").execute("CREATE DATABASE " + SNAPSHOT);
        for (var table : SNAPSHOT_TABLES) {
            sql.execute("CREATE TABLE " + SNAPSHOT + "." + table + " LIKE " + table);
        }
        tx.executeWithoutResult(status -> SNAPSHOT_TABLES.forEach(table ->
                copyRows(table, SNAPSHOT + "." + table, table)));
    }

    private void restoreSnapshot() {
        tx.executeWithoutResult(status -> {
            // Fixture restores in bulk without enforcing FK order. Actual replay runs with all constraints enabled.
            sql.execute("SET FOREIGN_KEY_CHECKS=0");
            try {
                for (var table : SNAPSHOT_TABLES) {
                    sql.update("DELETE FROM " + table);
                    copyRows(table, table, SNAPSHOT + "." + table);
                }
            } finally {
                sql.execute("SET FOREIGN_KEY_CHECKS=1");
            }
        });
    }

    private void copyRows(String table, String destination, String source) {
        var columns = sql.queryForList("""
                SELECT column_name FROM information_schema.columns
                WHERE table_schema=DATABASE() AND table_name=? AND generation_expression=''
                ORDER BY ordinal_position
                """, String.class, table);
        var projection = String.join(",", columns);
        sql.update("INSERT INTO " + destination + " (" + projection + ") SELECT " + projection + " FROM " + source);
    }

    private long count(String table, UUID learner) {
        String query = "SELECT COUNT(*) FROM " + table;
        return learner == null ? sql.queryForObject(query, Long.class)
                : sql.queryForObject(query + " WHERE learner_id=UUID_TO_BIN(?)", Long.class, learner.toString());
    }

    private Persona persona(String label) {
        var name = label + "-" + UUID.randomUUID().toString().substring(0, 8);
        UUID id = tx.execute(status -> {
            var user = new User();
            user.setUsername(name);
            user.setEmail(name + "@example.invalid");
            user.setHashedPassword("synthetic-not-used-for-password-authentication");
            user.setActive(true);
            user.setEmailVerified(true);
            user.setRoles(new java.util.HashSet<>());
            return users.saveAndFlush(user).getId();
        });
        var role = "lret-" + UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            sql.update("INSERT INTO roles(role_name,is_default) VALUES (?,FALSE)", role);
            sql.update("""
                    INSERT INTO role_permissions(role_id,permission_id) SELECT r.role_id,p.permission_id
                    FROM roles r CROSS JOIN permissions p WHERE r.role_name=? AND p.permission_name='QUIZ_UPDATE'
                    """, role);
            sql.update("INSERT INTO user_roles(user_id,role_id) SELECT UUID_TO_BIN(?),role_id FROM roles WHERE role_name=?",
                    id.toString(), role);
        });
        INSTALL.learners.add(id);
        return refresh(new Persona(id, name, null));
    }

    private Persona refresh(Persona user) {
        return new Persona(user.id(), user.name(), authSessions.issueTokensForUser(
                users.findById(user.id()).orElseThrow()).accessToken());
    }

    private Source published(Persona owner) {
        UUID quiz = tx.execute(status -> {
            var category = new Category();
            category.setName("lret-" + UUID.randomUUID());
            categories.saveAndFlush(category);
            var draft = new Quiz();
            draft.setCreator(users.findById(owner.id()).orElseThrow());
            draft.setCategory(category);
            draft.setTitle("Synthetic study " + UUID.randomUUID());
            draft.setDescription("Synthetic source for Learning erasure");
            draft.setDifficulty(Difficulty.EASY);
            draft.setStatus(QuizStatus.DRAFT);
            draft.setVisibility(Visibility.PRIVATE);
            draft.setEstimatedTime(5);
            draft.setIsTimerEnabled(false);
            draft.setIsRepetitionEnabled(false);
            draft.setIsDeleted(false);
            return quizzes.saveAndFlush(draft).getId();
        });
        var question = new CreateQuestionRequest();
        question.setType(QuestionType.TRUE_FALSE);
        question.setDifficulty(Difficulty.EASY);
        question.setQuestionText("A synthetic study question");
        question.setContent(QuestionContracts.example(QuestionType.TRUE_FALSE, QuestionContracts.View.AUTHOR));
        question.setQuizIds(List.of(quiz));
        UUID authored = as(owner, () -> authoring.createQuestion(owner.name(), question));
        var publication = as(owner, () -> publications.publish(
                new QuizPublication.Command(1, quiz, UUID.randomUUID(), 0, List.of(authored))));
        var content = as(owner, () -> publications.read(quiz, publication.publication().revision().id())).content();
        return new Source(quiz, content.id(), content.items().get(0).question().id(), content.schemaVersion());
    }

    private void enroll(Persona user, Source source) throws Exception {
        var input = command(source);
        input.putArray("questionRevisionIds").add(source.question().toString());
        request(user, "/enrollments", input);
    }

    private JsonNode member(Persona owner, JsonNode set, JsonNode member) throws Exception {
        var input = id().put("expectedVersion", set.path("version").asLong()).put("present", true);
        input.set("member", member);
        return request(owner, "/sets/" + set.path("setId").asText() + "/members", input).path("set");
    }

    private JsonNode createPlan(Persona person) throws Exception {
        var input = id().put("expectedVersion", 0);
        var definition = input.putObject("definition").put("version", 1).put("name", "Calendar review")
                .put("mode", "FINITE").put("coefficient", 2).put("timeZone", "UTC").put("localTime", "09:00");
        definition.putArray("intervals").addObject().put("unit", "DAYS").put("value", 1);
        return request(person, "/plans", input);
    }

    private ObjectNode response(JsonNode view, int version) {
        var input = id().put("expectedSessionVersion", version).put("sourceItemId", view.path("nextItemId").asText())
                .put("rating", "GOOD");
        input.putObject("response").put("type", "TRUE_FALSE").put("answer", true);
        return input;
    }

    private ObjectNode command(Source source) {
        var input = id();
        input.set("source", source(source).put("kind", "QUIZ_REVISION"));
        config(input);
        return input;
    }

    private ObjectNode memberSource(Source source) { return source(source).put("version", 1); }

    private ObjectNode source(Source source) {
        return json.createObjectNode().put("quizId", source.quiz().toString())
                .put("quizRevisionId", source.revision().toString()).put("revisionSchemaVersion", source.schema());
    }

    private static void config(ObjectNode input) {
        input.putObject("configuration").put("strategy", "fsrs/v1").put("version", 1);
    }

    private ObjectNode id() { return json.createObjectNode().put("commandId", UUID.randomUUID().toString()); }

    private MockHttpServletRequestBuilder postRequest(Persona owner, String path, JsonNode input) {
        SecurityContextHolder.clearContext();
        return post(ROOT + path).header("Authorization", "Bearer " + owner.token())
                .contentType("application/json").content(input.toString());
    }

    private JsonNode request(Persona owner, String path, JsonNode input) throws Exception {
        return json.readTree(mvc.perform(postRequest(owner, path, input)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    private JsonNode read(Persona owner, String path) throws Exception {
        return json.readTree(getRequest(owner, path, 200));
    }

    private void denied(Persona owner, String path, int code) throws Exception {
        assertThat(getRequest(owner, path, code)).doesNotContain("A synthetic study question", "Calendar review");
    }

    private String getRequest(Persona owner, String path, int code) throws Exception {
        SecurityContextHolder.clearContext();
        return mvc.perform(get(java.net.URI.create(ROOT + path)).header("Authorization", "Bearer " + owner.token()))
                .andExpect(status().is(code)).andReturn().getResponse().getContentAsString();
    }

    private static <T> T as(Persona owner, Supplier<T> work) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                owner.name(), null, List.of()));
        try { return work.get(); } finally { SecurityContextHolder.clearContext(); }
    }

    private static String url(String catalog) {
        String port = System.getenv().getOrDefault("TEST_MYSQL_PORT", "3306");
        if (!port.matches("[0-9]{1,5}")) throw new IllegalArgumentException("Invalid disposable MySQL port");
        return "jdbc:mysql://127.0.0.1:" + port + "/" + catalog
                + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
    }

    private static String adminUser() { return System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root"); }
    private static String adminPassword() { return System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root"); }

    private static JdbcTemplate database(String catalog) {
        return new JdbcTemplate(new DriverManagerDataSource(url(catalog), adminUser(), adminPassword()));
    }

    private record Persona(UUID id, String name, String token) { }
    private record Source(UUID quiz, UUID revision, UUID question, int schema) { }

    private static final class TestClock extends Clock {
        volatile Instant now = Instant.now();
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }

    private static final class Installation implements LearningRestoreControl {
        final Set<UUID> learners = ConcurrentHashMap.newKeySet();
        final Set<UUID> protectedLearners = ConcurrentHashMap.newKeySet();
        final Set<UUID> unavailable = ConcurrentHashMap.newKeySet();
        final java.util.Map<UUID, Step> confirmed = new ConcurrentHashMap<>();
        final java.util.Map<UUID, LearningRestoreControl.Window> windows = new ConcurrentHashMap<>();

        final java.util.Map<UUID, OriginalHistory> histories = new ConcurrentHashMap<>();

        @Override public Optional<LearningRestoreControl.Window> lockWindow(UUID learner) {
            if (unavailable.contains(learner)) throw new LearningRetentionException(UNAVAILABLE);
            return Optional.ofNullable(windows.get(learner));
        }

        @Override public List<Receipt> receipts(Window window, long position, int limit) {
            var history = histories.get(window.erasure().requestId());
            if (history == null || !history.proof().equals(window.erasure())) return List.of();
            return history.receipts().stream().skip(position).limit(limit).toList();
        }

        LearningRetentionAuthority.Grant grant(Scope scope, LearningRetentionAuthority.Action action,
                                               UUID request, UUID version) {
            if (!INSTALLATION.equals(scope.installationId()) || !learners.contains(scope.learnerId())) {
                throw new LearningRetentionException(UNAVAILABLE);
            }
            if (action == LearningRetentionAuthority.Action.ERASE) {
                var approved = confirmed.get(request);
                if (approved == null || !approved.scope().equals(scope) || !approved.previewVersion().equals(version)) {
                    throw new LearningRetentionException(CONFLICT);
                }
            }
            return new LearningRetentionAuthority.Grant(OPERATOR, 1,
                    protectedLearners.contains(scope.learnerId()) ? LearningRetentionAuthority.Protection.PROTECTED
                            : LearningRetentionAuthority.Protection.CLEAR, CLOCK.now.plus(90, ChronoUnit.DAYS));
        }
    }
}
