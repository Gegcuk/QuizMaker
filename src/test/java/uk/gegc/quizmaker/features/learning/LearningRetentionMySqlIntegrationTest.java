package uk.gegc.quizmaker.features.learning;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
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
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.auth.application.AuthSessionService;
import uk.gegc.quizmaker.features.category.domain.model.Category;
import uk.gegc.quizmaker.features.category.domain.repository.CategoryRepository;
import uk.gegc.quizmaker.features.learning.application.LearningRestoreControl;
import uk.gegc.quizmaker.features.learning.application.LearningRetention;
import uk.gegc.quizmaker.features.learning.application.LearningRetentionAuthority;
import uk.gegc.quizmaker.features.learning.application.impl.LearningRecoveryGate;
import uk.gegc.quizmaker.features.learning.application.impl.LearningRetentionServiceImpl;
import uk.gegc.quizmaker.features.learning.application.LearningRetention.Recovery;
import uk.gegc.quizmaker.features.learning.domain.model.LearningRetentionException;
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
            "learning_set_member", "learning_set_command", "learning_retention_fence");

    @TestBean(name = "clock", methodName = "testClock") Clock applicationClock;
    @TestBean(name = "authAdmissionClock", methodName = "testClock") Clock admissionClock;
    @org.springframework.boot.test.context.TestConfiguration
    static class ControlConfig {
        @org.springframework.context.annotation.Bean LearningRetentionAuthority authority() { return INSTALL::grant; }
        @org.springframework.context.annotation.Bean LearningRestoreControl restore() { return INSTALL::window; }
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
        json.writeValue(proofFile.toFile(), new LearningRestoreControl.Erasure(step.requestId(),
                step.previewVersion(), finished.firstErasedAt(), finished.completedAt()));
        restoreSnapshot();
        assertThat(count("learning_session_response", anna.id())).isEqualTo(2);
        assertThat(count("learning_retention_request", null)).isZero();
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
        var restoredProof = json.readValue(proofFile.toFile(), LearningRestoreControl.Erasure.class);
        INSTALL.windows.put(anna.id(), new LearningRestoreControl.Window(restoreId, snapshotId, lineageId,
                evidenceId, scope, VERIFIED_ERASURE, restoredProof));
        Recovery replay = recovered.replay(scope, restoreId);
        assertThat(replay.state()).isEqualTo(State.IN_PROGRESS);
        denied(anna, "/sessions/" + sid, 503);
        for (int attempt = 0; attempt < 80 && replay.state() == State.IN_PROGRESS; attempt++) {
            replay = freshExecutor().replay(scope, restoreId);
        }
        assertThat(replay.state()).isEqualTo(State.COMPLETE);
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
                evidenceId, scope, VERIFIED_ERASURE, restoredProof));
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

    private LearningRetention freshExecutor() {
        var records = new JdbcLearningRetention(sql);
        var authority = Optional.<LearningRetentionAuthority>of(INSTALL::grant);
        var gate = new LearningRecoveryGate(records, Optional.of(INSTALL::window), authority, true);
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
                for (var table : List.of("learning_retention_step", "learning_retention_request", "learning_retention_replay")) {
                    sql.update("DELETE FROM " + table);
                }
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

    private static final class Installation {
        final Set<UUID> learners = ConcurrentHashMap.newKeySet();
        final Set<UUID> protectedLearners = ConcurrentHashMap.newKeySet();
        final Set<UUID> unavailable = ConcurrentHashMap.newKeySet();
        final java.util.Map<UUID, Step> confirmed = new ConcurrentHashMap<>();
        final java.util.Map<UUID, LearningRestoreControl.Window> windows = new ConcurrentHashMap<>();

        Optional<LearningRestoreControl.Window> window(UUID learner) {
            if (unavailable.contains(learner)) throw new LearningRetentionException(UNAVAILABLE);
            return Optional.ofNullable(windows.get(learner));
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
