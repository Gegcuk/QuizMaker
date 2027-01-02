package uk.gegc.quizmaker.features.quiz.revision;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.MeterRegistry;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.ResultSetExtractor;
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
import org.springframework.test.context.support.AbstractTestExecutionListener;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRecoveryGuard;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRetentionService;
import uk.gegc.quizmaker.features.assignment.application.impl.AccommodationRetentionServiceImpl;
import uk.gegc.quizmaker.features.assignment.domain.repository.AccommodationRetentionRepository;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentPublicationRepository;
import uk.gegc.quizmaker.features.assignment.infra.repository.JdbcAccommodationRetentionRepository;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRetentionAuthority.Control;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRetentionAuthority.Protection;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRestoreControl.Window;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAdministrationAuthority;
import uk.gegc.quizmaker.features.assignment.application.AssignmentManagementAuthority;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAdministration.AccessEntry;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;
import uk.gegc.quizmaker.features.attempt.application.AttemptExpiryService;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptExpiryRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptTimingRepository;
import uk.gegc.quizmaker.features.result.application.AutomaticResultService;
import uk.gegc.quizmaker.features.result.application.FormalExamResultWork;
import uk.gegc.quizmaker.features.result.application.ManualResultReleaseContext;
import uk.gegc.quizmaker.features.result.application.ManualResultReleaseService;
import uk.gegc.quizmaker.features.result.application.ScheduledResultReleaseService;
import uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException;
import uk.gegc.quizmaker.features.result.domain.model.release.ManualRelease;
import uk.gegc.quizmaker.features.result.domain.repository.ScheduledReleaseRepository;
import uk.gegc.quizmaker.features.assignment.application.AssignmentParticipantAuthority;
import uk.gegc.quizmaker.features.assignment.application.AssignmentSourceVerifier;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.ScopeKind;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Binding;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Verification;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentAccommodationRepository;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay;
import uk.gegc.quizmaker.features.attempt.application.AttemptExpiryService;
import uk.gegc.quizmaker.features.attempt.application.impl.AssignedScenarioParticipantFlow;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CompletionActivityNotice;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPracticeSourceRepository;
import uk.gegc.quizmaker.features.result.application.AutomaticResultService;
import uk.gegc.quizmaker.features.result.application.FormalExamResultWork;
import uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException;
import uk.gegc.quizmaker.features.result.domain.model.release.ScheduledRelease;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import uk.gegc.quizmaker.features.auth.application.AuthSessionService;
import uk.gegc.quizmaker.features.question.application.QuestionContracts;
import uk.gegc.quizmaker.features.question.application.impl.QuestionTranslationServiceImpl;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.DifficultyLevel;
import uk.gegc.quizmaker.features.question.domain.model.Question;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRepository;
import uk.gegc.quizmaker.features.quiz.api.QuizScenarioAuthoringController;
import uk.gegc.quizmaker.features.quiz.application.QuizRubricAuthoring;
import uk.gegc.quizmaker.features.quiz.application.QuizScenarioRevisionService;
import uk.gegc.quizmaker.features.quiz.application.impl.QuizScenarioAuthoringService;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication.Command;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;
import uk.gegc.quizmaker.features.tag.application.TopicScopeAuthority;
import uk.gegc.quizmaker.features.tag.domain.model.TopicTag;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;
import uk.gegc.quizmaker.shared.security.MembershipResolver;

import java.sql.SQLException;
import uk.gegc.quizmaker.features.attempt.application.SelectionSeedSource;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.SeedRequest;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.SelectionContext;
import uk.gegc.quizmaker.features.attempt.infra.selection.HmacSelectionSeedSource;
import uk.gegc.quizmaker.features.attempt.application.AdaptiveFormService;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveCoverage;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;

import java.time.Clock;
import uk.gegc.quizmaker.features.attempt.application.AccommodationInspectionAuthority;
import uk.gegc.quizmaker.features.attempt.application.PolicySnapshotService;
import uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionAuthority;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditException;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static uk.gegc.quizmaker.features.attempt.api.ParticipantAttemptViewOpenApiContractTest.matchesFormSchema;

/** Ordinary authoring and publication through the real MVC, JWT, Flyway and MySQL boundaries. */
@Tag("db-serial")
@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(listeners = QuizPublicationHttpMySqlIntegrationTest.SchemaCleanup.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@TestPropertySource(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate",
        "stripe.price-small=", "stripe.price-medium=", "stripe.price-large=",
        "quizmaker.assignments.drafts-enabled=true", "quizmaker.assignments.publication-enabled=true",
        "quizmaker.assignments.deadline-extensions-enabled=true", "quizmaker.assignments.attempt-adjustments-enabled=true",
        "quizmaker.attempts.accommodation-api-enabled=true",
        "quizmaker.assignments.accommodation-grants-enabled=true",
        "quizmaker.results.release-configuration-enabled=true",
        "quizmaker.attempts.formal-exam-flow-enabled=true", "quizmaker.attempts.formal-exam-start-enabled=true",
        "quizmaker.attempts.formal-exam-results-enabled=true", "quizmaker.attempts.formal-exam-result-batch-size=10",
        "quizmaker.attempts.formal-exam-result-poll-delay=PT24H", "quizmaker.attempt-expiry.enabled=true",
        "quizmaker.attempt-expiry.batch-size=10", "quizmaker.attempt-expiry.poll-delay=PT24H",
        "quizmaker.attempts.flat-delivery-enabled=true", "quizmaker.attempts.navigation-commands-enabled=true",
        "quizmaker.attempts.scenario-inspection-enabled=true",
        "quizmaker.attempts.assigned-scenario-start-enabled=true", "quizmaker.attempts.branch-participant-enabled=true",
        "quizmaker.attempts.participant-view-enabled=true", "quizmaker.attempts.response-acceptance-enabled=true",
        "quizmaker.attempts.submission-enabled=true",
        "quizmaker.attempts.completion-activity-start-enabled=true", "quizmaker.attempts.ungraded-participant-enabled=true",
        "quizmaker.attempts.assigned-completion-activity-start-enabled=true",
        "logging.level.uk.gegc.quizmaker.features.auth.infra.security.JwtAuthenticationFilter=ERROR",
        "logging.level.uk.gegc.quizmaker.features.result.application.impl.QuizAnalyticsServiceImpl=WARN"})
class QuizPublicationHttpMySqlIntegrationTest {
    private static final String API = "/api/v1/quizzes";
    private static final String TRANSLATIONS = "/api/v1/questions/{questionId}/revisions/{questionRevisionId}/translations";
    private static final String PUBLICATIONS = API + "/{quizId}/publications";
    private static final String ADAPTIVE = PUBLICATIONS + "/adaptive";
    private static final String COVERAGE = ADAPTIVE + "/preview";
    private static final String ACTIVITIES = PUBLICATIONS + "/activities";
    private static final String SECTIONED = PUBLICATIONS + "/structured";
    private static final String STRUCTURE = PUBLICATIONS + "/{revisionId}/structure";
    private static final String SCENARIOS = PUBLICATIONS + "/scenarios";
    private static final String SCENARIO_PREVIEW = SCENARIOS + "/{revisionId}/preview";
    private static final String RUBRICS = API + "/{quizId}/questions/{questionId}/rubrics";
    private static final UUID D38_REVISION = new UUID(0, 900);
    private static final UUID ACCOMMODATED_REVISION = new UUID(0, 901);
    private static final UUID SCENARIO_INSTALLATION = UUID.randomUUID();
    private static final String CATALOG = "publication_http_" + UUID.randomUUID().toString().replace("-", "");
    private static final String PORT = System.getenv().getOrDefault("TEST_MYSQL_PORT", "3306");
    private static final String ADMIN_USER = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root");
    private static final String ADMIN_PASSWORD = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root");
    private static final String OPTIONS = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";

    @Autowired TopicGrants topicGrants;
    @Autowired AccommodationRetentionService retention;
    @Autowired AccommodationRetentionFixture installation;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate sql;
    @Autowired PlatformTransactionManager transactions;
    @Autowired UserRepository users;
    @Autowired QuestionRepository fixtureQuestions;
    @Autowired QuizRepository fixtureQuizzes;
    @Autowired AuthSessionService auth;
    @Autowired QuizPublicationRepository publications;
    @Autowired PublicationFaults faults;
    @Autowired MeterRegistry metrics;
    @Autowired AutowireCapableBeanFactory beans;
    @MockitoSpyBean AssignedScenarioParticipantFlow scenarioFlow;
    @MockitoSpyBean ExecutionAuditService executionAudit;
    @MockitoBean ManualResultReleaseContext manualReleaseAuthority;
    @MockitoBean(name = "noOpMembershipResolver") MembershipResolver memberships;
    private static final PublicationClock CLOCK = new PublicationClock();
    @TestBean(name = "clock", methodName = "publicationClock")
    Clock applicationClock;
    @TestBean(name = "hmacSelectionSeedSource", methodName = "d38FixtureSeed")
    SelectionSeedSource seedSource;
    private TransactionTemplate tx;

    @DynamicPropertySource
    static void ownCatalog(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> server() + CATALOG + OPTIONS + "&createDatabaseIfNotExist=true");
        properties.add("spring.datasource.username", () -> ADMIN_USER);
        properties.add("spring.datasource.password", () -> ADMIN_PASSWORD);
    }

    public static class SchemaCleanup extends AbstractTestExecutionListener {
        @Override public int getOrder() { return 1000; }

        @Override
        public void afterTestClass(TestContext ignored) {
            formalBank = null;
            admin().execute("DROP DATABASE IF EXISTS " + CATALOG + "_a31");
            admin().execute("DROP DATABASE IF EXISTS " + CATALOG);
        }
    }

    @BeforeEach
    void transactionTemplate() {
        tx = new TransactionTemplate(transactions);
    }

    @AfterEach
    void clearRequestAndFaultState() {
        installation.reset();
        topicGrants.allowed.clear();
        SecurityContextHolder.clearContext();
        faults.mode = null;
        faults.contenders = null;
        faults.reached = false;
        faults.translationMode = null;
        faults.translationContenders = null;
        faults.translationReached = false;
        faults.sectionRollback = false;
        faults.sectionReached = false;
        faults.sectionLostAcknowledgement = false;
        faults.adaptiveMode = null;
        faults.adaptiveReads = null;
        faults.adaptiveBindings = null;
        faults.adaptiveReached = false;
        faults.activityStartMode = null;
        faults.activityAttemptWritten = null;
        faults.activityMetadataReads = null;
        faults.assignedActivityWrites = null;
        faults.assignedActivityPreviewReads = null;
        faults.scenarioMode = null;
        faults.assignedStart = null;
        faults.failedScenarioStart = null;
        faults.observeBranchDecisionLock = false;
        faults.branchDecisionConflict = null;
        faults.scenarioAccessFailure = null;
        CLOCK.at(null);
        faults.scenarioWrite = null;
        faults.scenarioReads = null;
        faults.scenarioBindingQueries = null;
        faults.observeScenarioContractLock = false;
        faults.scenarioContractConflict = null;
        faults.layoutReads = null;
        faults.gatedThreads.clear();
    }

    @Test
    void legacyStartAllowsAnotherAuthorsQuestionToCommitBeforeItsTransactionEnds() throws Exception {
        var anna = author();
        var boris = author();
        var original = draft(anna, 1);
        var emptyDraft = draft(boris, 0);
        // Put the empty draft immediately beyond the started quiz in the association index.
        UUID annaQuiz = UUID.fromString("ffffffff-ffff-4fff-bfff-fffffffffff0");
        UUID borisQuiz = UUID.fromString("ffffffff-ffff-4fff-bfff-fffffffffff1");
        tx.executeWithoutResult(status -> {
            createDraftAt(original.id(), annaQuiz);
            createDraftAt(emptyDraft.id(), borisQuiz);
            assertThat(sql.update("""
                    INSERT INTO quiz_questions (quiz_id, question_id) VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?))
                    """, annaQuiz.toString(), original.questions().get(0).toString())).isOne();
        });

        var countReached = new CountDownLatch(1);
        var releaseStart = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var starting = workers.submit(() -> {
                faults.afterQuestionCount.set(() -> {
                    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
                    assertThat(count("attempts", annaQuiz)).isOne();
                    countReached.countDown();
                    assertThat(releaseStart.await(30, TimeUnit.SECONDS)).as("Release the start transaction").isTrue();
                });
                try {
                    return request(anna, post("/api/v1/attempts/quizzes/{quizId}", annaQuiz), null);
                } finally {
                    faults.afterQuestionCount.remove();
                }
            });
            assertThat(countReached.await(15, TimeUnit.SECONDS)).as("Start reached the question count after inserting its attempt")
                    .isTrue();
            assertThat(fresh(() -> count("attempts", annaQuiz))).isZero();

            var newQuestion = json.createObjectNode().put("type", "TRUE_FALSE").put("difficulty", "EASY")
                    .put("questionText", "Independent authoring question");
            newQuestion.set("content", contract(QuestionContracts.View.AUTHOR));
            newQuestion.putArray("quizIds").add(borisQuiz.toString());
            var writing = workers.submit(() -> request(boris, post("/api/v1/questions"), newQuestion));
            MvcResult created;
            try {
                created = writing.get(10, TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException failure) {
                throw new AssertionError("Boris's question write must commit while Anna's start transaction is open", failure);
            }
            UUID question = uuid(body(created, 201), "questionId");
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM quiz_questions WHERE quiz_id=UUID_TO_BIN(?) AND question_id=UUID_TO_BIN(?)
                    """, Integer.class, borisQuiz.toString(), question.toString()))).isOne();
            assertThat(fresh(() -> count("attempts", annaQuiz))).isZero();

            releaseStart.countDown();
            assertThat(body(starting.get(15, TimeUnit.SECONDS), 201).path("totalQuestions").asInt(-1)).isOne();
            assertThat(fresh(() -> count("attempts", annaQuiz))).isOne();
        } finally {
            releaseStart.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
        }
    }

    private void createDraftAt(UUID source, UUID target) {
        assertThat(sql.update("""
                INSERT INTO quizzes (quiz_id, creator_id, category_id, title, status, visibility, difficulty,
                                     version, estimated_time_min, is_repetition_enabled, is_timer_enabled)
                SELECT UUID_TO_BIN(?), creator_id, category_id, CONCAT(title, ' concurrency'), status, visibility,
                       difficulty, version, estimated_time_min, is_repetition_enabled, is_timer_enabled
                FROM quizzes WHERE quiz_id=UUID_TO_BIN(?)
                """, target.toString(), source.toString())).isOne();
    }

    @Test
    void completionActivityPublishesPreviewsAndCompletesWithoutAssessment() throws Exception {
        var anna = author("QUIZ_UPDATE", "ATTEMPT_CREATE", "ATTEMPT_READ");
        var draft = draft(anna, 2);
        var flat = publishBody(anna, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var publication = activityPublication(flat, 0);
        var saved = body(request(anna, post(ACTIVITIES, draft.id()), publication), 200);
        assertThat(body(request(anna, post(ACTIVITIES, draft.id()), publication), 200))
                .isEqualTo(((ObjectNode) saved.deepCopy()).put("replayed", true));
        String launch = activityPath(draft.id(), saved);
        var key = UUID.randomUUID();
        var forged = json.createObjectNode().put("noticeId", UUID.randomUUID().toString()).put("noticeVersion", 1);
        assertThat(body(command(anna, launch, key, forged), 409).path("code").asText()).isEqualTo("START_NOTICE_REQUIRED");
        assertThat(fresh(() -> countActivityAttempts(draft.id()))).isZero();

        var preview = body(request(anna, post(launch + "/preview"), null), 200);
        assertThat(preview.path("notice").asText()).contains("checked and discarded", "no score or grade");
        assertThat(preview.path("requiredQuestionRevisionIds")).isEqualTo(publication.path("requiredQuestionRevisionIds"));
        assertThat(body(request(anna, post(launch + "/preview"), null), 200)).isEqualTo(preview);
        assertThat(fresh(() -> countActivityAttempts(draft.id()))).isZero();

        var input = activityStart(preview);
        var started = body(command(anna, launch, key, input), 200);
        String attemptId = started.path("attemptId").asText();
        String path = "/api/v2/attempts/" + attemptId;
        var view = body(request(anna, get(path), null), 200);
        assertThat(view.path("activityKind").asText()).isEqualTo("UNGRADED");
        assertThat(view.path("items")).hasSize(2);
        assertThat(view.at("/items/0/required").asBoolean()).isTrue();
        assertThat(view.at("/items/1/required").asBoolean(true)).isFalse();
        var finish = json.createObjectNode().put("expectedStateVersion", started.path("stateVersion").asLong())
                .put("completionConfirmed", true);
        expect(command(anna, path + "/submit", UUID.randomUUID(), finish), 422);
        var answer = scenarioResponse(view.at("/items/0/question/id").asText(), started.path("stateVersion").asLong());
        var accepted = body(command(anna, path + "/responses", UUID.randomUUID(), answer), 200);
        var done = body(command(anna, path + "/submit", UUID.randomUUID(),
                finish.put("expectedStateVersion", accepted.path("stateVersion").asLong())), 200);
        assertThat(done.path("completedAt").asText()).isNotBlank();
        assertThat(body(request(anna, get(path), null), 200).path("state").asText()).isEqualTo("COMPLETED");
        for (var payload : List.of(view, accepted, done)) {
            assertThat(payload.toString()).doesNotContain("\"score\"", "\"correct\"", "\"result\"", "\"pass\"");
        }
        var counts = fresh(() -> sql.queryForMap("""
                SELECT (SELECT COUNT(*) FROM attempt_ungraded_participation
                            WHERE attempt_id=UUID_TO_BIN(?) AND normalized_response IS NULL) participation,
                       (SELECT COUNT(*) FROM attempt_accepted_response WHERE attempt_id=UUID_TO_BIN(?)) assessed_answers,
                       (SELECT COUNT(*) FROM attempt_submission WHERE attempt_id=UUID_TO_BIN(?)) assessed_submissions,
                       (SELECT COUNT(*) FROM attempt_activity_publication_binding
                            WHERE attempt_id=UUID_TO_BIN(?) AND notice_id=UUID_TO_BIN(?)) notice_binding
                """, attemptId, attemptId, attemptId, attemptId, preview.path("noticeId").asText()));
        assertThat(counts.values().stream().map(value -> ((Number) value).intValue()).toList())
                .containsExactly(1, 0, 0, 1);

        var second = body(command(anna, launch, UUID.randomUUID(), input), 200);
        assertThat(second.path("attemptId").asText()).isNotEqualTo(attemptId);
        var replacement = body(request(anna, post(ACTIVITIES, draft.id()), activityPublication(flat, 1)), 200);
        expect(command(anna, activityPath(draft.id(), replacement), UUID.randomUUID(), input), 409);
        assertThat(body(command(anna, launch, UUID.randomUUID(), input), 409).path("code").asText())
                .isEqualTo("START_STALE_PUBLICATION");
        var replay = body(command(anna, launch, key, input), 200);
        assertThat(replay.path("attemptId").asText()).isEqualTo(attemptId);
        assertThat(replay.path("stateVersion")).isEqualTo(started.path("stateVersion"));
        assertThat(replay.path("replayed").booleanValue()).isTrue();
        assertThat(body(command(anna, launch, key, forged), 409).path("code").asText()).isEqualTo("START_CONFLICT");
        assertThat(fresh(() -> countActivityAttempts(draft.id()))).isEqualTo(2);
    }

    @Test
    void completionActivityRejectsForeignNoticeAndMissingStartAuthority() throws Exception {
        var anna = author("QUIZ_UPDATE", "ATTEMPT_CREATE", "ATTEMPT_READ");
        var peer = persona("QUESTION_UPDATE", "QUIZ_MODERATE", "ATTEMPT_CREATE", "ATTEMPT_READ");
        var outsider = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var draft = draft(anna, 2);
        var flat = publishBody(anna, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var publish = activityPublication(flat, 0);
        var invalid = publish.deepCopy();
        invalid.putArray("requiredQuestionRevisionIds").add(UUID.randomUUID().toString());
        problem(request(anna, post(ACTIVITIES, draft.id()), invalid), 422, "INVALID_CONTENT");
        var repeated = publish.deepCopy();
        repeated.withArray("requiredQuestionRevisionIds").add(publish.at("/requiredQuestionRevisionIds/0").asText());
        problem(request(anna, post(ACTIVITIES, draft.id()), repeated), 422, "INVALID_CONTENT");
        assertThat(fresh(() -> count("quiz_activity_publications", draft.id()))).isZero();

        var saved = body(request(anna, post(ACTIVITIES, draft.id()), publish), 200);
        String launch = activityPath(draft.id(), saved);
        var annaNotice = body(request(anna, post(launch + "/preview"), null), 200);
        var peerNotice = body(request(peer, post(launch + "/preview"), null), 200);
        assertThat(peerNotice.path("noticeId")).isNotEqualTo(annaNotice.path("noticeId"));
        expect(request(outsider, post(launch + "/preview"), null), 404);
        expect(command(outsider, launch, UUID.randomUUID(), activityStart(annaNotice)), 404);
        expect(mvc.perform(post(launch + "/preview")).andReturn(), 401);

        var key = UUID.randomUUID();
        assertThat(body(command(peer, launch, key, activityStart(annaNotice)), 409).path("code").asText())
                .isEqualTo("START_NOTICE_REQUIRED");
        assertThat(fresh(() -> countActivityAttempts(draft.id()))).isZero();
        body(command(peer, launch, key, activityStart(peerNotice)), 200);
        fresh(() -> sql.update("""
                DELETE ur FROM user_roles ur JOIN roles r ON r.role_id=ur.role_id WHERE ur.user_id=UUID_TO_BIN(?)
                """, peer.id().toString()));
        expect(command(peer, launch, key, activityStart(peerNotice)), 404);
        assertThat(fresh(() -> countActivityAttempts(draft.id()))).isOne();
    }

    @ParameterizedTest
    @EnumSource(FaultMode.class)
    void completionActivityStartRecoversAfterReachedWrite(FaultMode mode) throws Exception {
        var anna = author("QUIZ_UPDATE", "ATTEMPT_CREATE", "ATTEMPT_READ");
        var draft = draft(anna, 2);
        var flat = publishBody(anna, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var saved = body(request(anna, post(ACTIVITIES, draft.id()), activityPublication(flat, 0)), 200);
        String launch = activityPath(draft.id(), saved);
        var input = activityStart(body(request(anna, post(launch + "/preview"), null), 200));
        var key = UUID.randomUUID();
        faults.activityStartMode = mode;
        var failed = body(command(anna, launch, key, input), 503);
        assertThat(faults.activityAttemptWritten).isNotNull();
        assertThat(failed.path("code").asText()).isEqualTo(
                mode == FaultMode.ROLLBACK ? "START_PERSISTENCE_UNAVAILABLE" : "START_UNKNOWN_OUTCOME");
        assertThat(fresh(() -> countActivityAttempts(draft.id()))).isEqualTo(mode == FaultMode.ROLLBACK ? 0 : 1);
        faults.activityStartMode = null;
        var retried = body(command(anna, launch, key, input), 200);
        assertThat(retried.path("replayed").asBoolean()).isEqualTo(mode != FaultMode.ROLLBACK);
        assertThat(uuid(retried, "attemptId").equals(faults.activityAttemptWritten)).isEqualTo(mode != FaultMode.ROLLBACK);
        assertThat(fresh(() -> countActivityAttempts(draft.id()))).isOne();
        assertThat(fresh(() -> sql.queryForObject("""
                SELECT COUNT(*) FROM attempt_activity_publication_binding WHERE attempt_id=UUID_TO_BIN(?)
                """, Integer.class, retried.path("attemptId").asText()))).isOne();
    }

    @Test
    void completionActivityIdenticalConcurrentStartsKeepOneBindingWhileIndependentEditorCommits() throws Exception {
        var anna = author("QUIZ_UPDATE", "ATTEMPT_CREATE", "ATTEMPT_READ");
        var peer = persona("QUESTION_UPDATE", "QUIZ_MODERATE", "ATTEMPT_CREATE", "ATTEMPT_READ");
        var draft = draft(anna, 2);
        var flat = publishBody(anna, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var saved = body(request(anna, post(ACTIVITIES, draft.id()), activityPublication(flat, 0)), 200);
        String launch = activityPath(draft.id(), saved);
        var input = activityStart(body(request(anna, post(launch + "/preview"), null), 200));
        var peerInput = activityStart(body(request(peer, post(launch + "/preview"), null), 200));
        UUID key = UUID.randomUUID();
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var originalConnection = new java.util.concurrent.atomic.AtomicLong();
        var workers = Executors.newFixedThreadPool(3);
        try {
            var original = workers.submit(() -> {
                faults.activityBindingCheckpoint.set(() -> {
                    originalConnection.set(sql.queryForObject("SELECT CONNECTION_ID()", Long.class));
                    reached.countDown();
                    assertThat(release.await(35, TimeUnit.SECONDS)).isTrue();
                });
                try { return command(anna, launch, key, input); }
                finally { faults.activityBindingCheckpoint.remove(); }
            });
            assertThat(reached.await(20, TimeUnit.SECONDS)).isTrue();
            assertThat(fresh(() -> countActivityAttempts(draft.id()))).isZero();

            var duplicate = workers.submit(() -> command(anna, launch, key, input));
            var waitedOn = org.awaitility.Awaitility.await().atMost(10, TimeUnit.SECONDS).until(
                    () -> sql.queryForList("""
                            SELECT l.OBJECT_NAME FROM performance_schema.data_lock_waits w
                            JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                            JOIN performance_schema.threads blocker ON blocker.THREAD_ID=w.BLOCKING_THREAD_ID
                            WHERE l.OBJECT_SCHEMA=DATABASE() AND blocker.PROCESSLIST_ID=?
                            """, String.class, originalConnection.get()), waits -> !waits.isEmpty());
            assertThat(waitedOn).containsOnly("attempt_activity_notice");
            var independent = workers.submit(() -> command(peer, launch, UUID.randomUUID(), peerInput));
            var peerAttempt = body(independent.get(12, TimeUnit.SECONDS), 200);
            assertThat(peerAttempt.path("replayed").asBoolean(true)).isFalse();
            assertThat(fresh(() -> countActivityAttempts(draft.id()))).isOne();
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT BIN_TO_UUID(user_id) FROM attempt_participant_subject WHERE attempt_id=UUID_TO_BIN(?)
                    """, String.class, peerAttempt.path("attemptId").asText()))).isEqualTo(peer.id().toString());
            release.countDown();

            var originalResult = body(original.get(20, TimeUnit.SECONDS), 200);
            var duplicateResponse = duplicate.get(20, TimeUnit.SECONDS);
            // A bounded in-flight rejection must still converge on an exact replay.
            if (duplicateResponse.getResponse().getStatus() == 409) {
                assertThat(body(duplicateResponse, 409).path("code").asText()).isEqualTo("START_IN_PROGRESS");
                duplicateResponse = command(anna, launch, key, input);
            }
            var replay = body(duplicateResponse, 200);
            assertThat(replay.path("replayed").asBoolean()).isTrue();
            assertThat(replay.path("attemptId")).isEqualTo(originalResult.path("attemptId"));
            assertThat(replay.path("attemptId")).isNotEqualTo(peerAttempt.path("attemptId"));
            assertThat(fresh(() -> countActivityAttempts(draft.id()))).isEqualTo(2);
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM attempt_activity_publication_binding b
                         JOIN attempt_ungraded_activity u ON u.attempt_id=b.attempt_id
                         JOIN attempt_form f ON f.id=u.form_id
                         JOIN quiz_revisions r ON r.id=f.quiz_revision_id WHERE r.quiz_id=UUID_TO_BIN(?)
                    """, Integer.class, draft.id().toString()))).isEqualTo(2);
        } finally {
            release.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void completionActivityPublicationReadsRemainBoundedForSeveralQuestions() throws Exception {
        var anna = author("QUIZ_UPDATE", "ATTEMPT_CREATE", "ATTEMPT_READ");
        List<Wire> measurements = new ArrayList<>();
        for (int size : List.of(2, 18, 45)) {
            var draft = draft(anna, size);
            var flat = publishBody(anna, draft.id(), UUID.randomUUID(), 0, draft.questions());
            var saved = body(request(anna, post(ACTIVITIES, draft.id()), activityPublication(flat, 0)), 200);
            String launch = activityPath(draft.id(), saved);
            faults.activityMetadataReads = measurements;
            var preview = body(request(anna, post(launch + "/preview"), null), 200);
            faults.activityMetadataReads = null;
            assertThat(preview.path("questionCount").asInt()).isEqualTo(size);
            assertThat(preview.path("requiredQuestionRevisionIds")).hasSize(1);
        }
        assertThat(measurements).hasSize(3);
        assertThat(measurements).allSatisfy(measurement -> {
            assertThat(measurement.statements()).isEqualTo(1);
            assertThat(measurement.rows()).isEqualTo(1);
            assertThat(measurement.bytes()).isLessThan(measurements.get(0).bytes() + 128);
        });
    }

    @Test
    void completionActivityRejectsInconsistentRetainedRequirementsBeforePreviewAndStart() throws Exception {
        var anna = author("QUIZ_UPDATE", "ATTEMPT_CREATE", "ATTEMPT_READ");
        var draft = draft(anna, 2);
        var flat = publishBody(anna, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var saved = body(request(anna, post(ACTIVITIES, draft.id()), activityPublication(flat, 0)), 200);
        String launch = activityPath(draft.id(), saved);
        var input = activityStart(body(request(anna, post(launch + "/preview"), null), 200));
        String publication = saved.path("publicationId").asText();
        var original = (com.fasterxml.jackson.databind.node.ArrayNode) json.readTree(sql.queryForObject("""
                SELECT required_items FROM quiz_activity_publications WHERE id=UUID_TO_BIN(?)
                """, String.class, publication));
        String otherItem = sql.queryForObject("""
                SELECT BIN_TO_UUID(id) FROM quiz_revision_items
                WHERE quiz_revision_id=UUID_TO_BIN(?) AND authored_position=1
                """, String.class, saved.path("quizRevisionId").asText());
        var crossed = original.deepCopy();
        ((ObjectNode) crossed.get(0)).put("sourceItemId", otherItem);
        var duplicate = original.deepCopy().add(original.get(0));
        var malformed = original.deepCopy().addNull();
        var key = UUID.randomUUID();
        for (var inconsistency : List.of(crossed, duplicate, malformed, original)) {
            int count = inconsistency == original ? 3 : 2;
            assertThat(sql.update("""
                    UPDATE quiz_activity_publications SET required_items=?, question_count=? WHERE id=UUID_TO_BIN(?)
                    """, inconsistency.toString(), count, publication)).isOne();
            assertThat(body(request(anna, post(launch + "/preview"), null), 503).path("code").asText())
                    .isEqualTo("START_PERSISTENCE_UNAVAILABLE");
            assertThat(body(command(anna, launch, key, input), 503).path("code").asText())
                    .isEqualTo("START_PERSISTENCE_UNAVAILABLE");
            assertThat(fresh(() -> countActivityAttempts(draft.id()))).isZero();
        }
        assertThat(sql.update("""
                UPDATE quiz_activity_publications SET required_items=?, question_count=2 WHERE id=UUID_TO_BIN(?)
                """, original.toString(), publication)).isOne();
        var recovered = body(command(anna, launch, key, input), 200);
        assertThat(recovered.path("replayed").asBoolean(true)).isFalse();
        var view = body(request(anna, get("/api/v2/attempts/" + recovered.path("attemptId").asText()), null), 200);
        assertThat(view.at("/items/0/required").asBoolean()).isTrue();
        assertThat(view.at("/items/1/required").asBoolean(true)).isFalse();
    }

    @Test
    void completionActivityUnsupportedPolicyUsesTheMatchedHandlerForBothPathSpellings() throws Exception {
        var anna = author("QUIZ_UPDATE");
        var draft = draft(anna, 2);
        var flat = publishBody(anna, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var command = activityPublication(flat, 0).put("policyVersion", 2);
        for (String segment : List.of("activities", "%61ctivities")) {
            var path = java.net.URI.create(ACTIVITIES.replace("{quizId}", draft.id().toString())
                    .replace("activities", segment));
            problem(request(anna, post(path), command), 422, "UNSUPPORTED_VERSION");
        }
        assertThat(fresh(() -> count("quiz_activity_publications", draft.id()))).isZero();
    }

    @Test
    void completionActivityOperationsAppearInTheirExactOpenApiGroups() throws Exception {
        var all = body(mvc.perform(get("/v3/api-docs")).andReturn(), 200);
        var quizzes = body(mvc.perform(get("/v3/api-docs/quizzes")).andReturn(), 200);
        var attempts = body(mvc.perform(get("/v3/api-docs/attempts-v2")).andReturn(), 200);
        String launch = "/api/v2/attempts/quizzes/{quizId}/activities/{publicationId}";
        for (var contract : List.of(all, quizzes)) {
            assertThat(contract.path("paths").path(ACTIVITIES).path("post").path("operationId").asText())
                    .isEqualTo("publishCompletionActivity");
            assertThat(contract.at("/components/schemas/PublishCompletionActivityRequest/properties/requiredQuestionRevisionIds/items/format")
                    .asText()).isEqualTo("uuid");
        }
        for (var contract : List.of(all, attempts)) {
            assertThat(contract.path("paths").path(launch + "/preview").path("post").path("operationId").asText())
                    .isEqualTo("previewCompletionActivity");
            assertThat(contract.path("paths").path(launch).path("post").path("operationId").asText())
                    .isEqualTo("startCompletionActivity");
            assertThat(contract.at("/components/schemas/StartCompletionActivityRequest/properties/noticeId/format")
                    .asText()).isEqualTo("uuid");
        }
        assertThat(quizzes.path("paths").has(launch)).isFalse();
        assertThat(attempts.path("paths").has(ACTIVITIES)).isFalse();
        var discovery = body(mvc.perform(get("/api/v1/api-summary")).andReturn(), 200);
        assertThat(discovery.toString()).contains("quizzes", "attempts-v2");
        var assigned = CompletionActivityNotice.text(1, CompletionActivityNotice.Audience.ASSIGNED);
        assertThat(assigned).contains("authorized teacher", "completion time", "out of the total",
                "cannot see your individual answers or question-by-question progress");
    }

    private ObjectNode activityPublication(JsonNode flat, long expectedVersion) {
        var request = json.createObjectNode().put("policyVersion", 1).put("commandId", UUID.randomUUID().toString())
                .put("quizRevisionId", flat.path("quizRevisionId").asText())
                .put("quizPublicationVersion", flat.path("publicationVersion").asLong())
                .put("expectedActivityVersion", expectedVersion);
        request.putArray("requiredQuestionRevisionIds").add(flat.at("/questionRevisionIds/0").asText());
        return request;
    }

    private static String activityPath(UUID quizId, JsonNode publication) {
        return "/api/v2/attempts/quizzes/" + quizId + "/activities/" + publication.path("publicationId").asText();
    }

    private ObjectNode activityStart(JsonNode preview) {
        return json.createObjectNode().put("noticeId", preview.path("noticeId").asText())
                .put("noticeVersion", preview.path("noticeVersion").asInt());
    }

    private int countActivityAttempts(UUID quizId) {
        return sql.queryForObject("""
                SELECT COUNT(*) FROM attempt_ungraded_activity a
                JOIN attempt_form f ON f.id=a.form_id JOIN quiz_revisions r ON r.id=f.quiz_revision_id
                WHERE r.quiz_id=UUID_TO_BIN(?)
                """, Integer.class, quizId.toString());
    }

    @Test
    void assignedCompletionActivityUsesRosterAndExplicitConfirmationAfterEntryCloses() throws Exception {
        var author = author("QUIZ_UPDATE");
        var teacher = persona("ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var anna = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var outsider = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var roster = new ArrayList<>(List.of(anna));
        for (int index = 1; index < 25; index++) roster.add(persona("ATTEMPT_CREATE", "ATTEMPT_READ"));
        var activity = publishCompletionActivity(author, 10, 7);
        var opens = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(3);
        var closes = opens.plusSeconds(10);
        var assignment = assignActivity(activity, teacher, roster, null, opens, closes);
        var other = assignActivity(activity, teacher, List.of(anna, outsider), null, opens, closes);

        expect(request(outsider, post(assignment.path() + "/preview"), assignment.reference()), 404);
        expect(request(anna, patch(API + "/{quizId}", activity.quizId()), json.createObjectNode().put("title", "Forbidden")), 403);
        faults.assignedActivityPreviewReads = new ArrayList<>();
        var preview = assignedPreview(assignment, anna);
        var otherPreview = assignedPreview(other, anna);
        assertThat(faults.assignedActivityPreviewReads).hasSize(2);
        assertThat(faults.assignedActivityPreviewReads.get(0).statements())
                .isPositive().isEqualTo(faults.assignedActivityPreviewReads.get(1).statements());
        assertThat(preview.path("title").asText()).isNotBlank();
        assertThat(preview.path("notice").asText()).contains("checked and discarded", "authorized teacher", "out of the total");
        assertThat(preview.path("closesAt").asText()).isEqualTo(closes.toString());
        assertThat(preview.path("questionCount").asInt()).isEqualTo(10);
        assertThat(preview.path("optionalQuestionCount").asInt()).isEqualTo(3);
        assertThat(preview.path("requiredQuestionRevisionIds")).hasSize(7);
        assertThat(preview.path("noticeId")).isNotEqualTo(otherPreview.path("noticeId"));
        assertThat(assignedCount(assignment.id())).isZero();

        var input = assignedStart(assignment, preview);
        var key = UUID.randomUUID();
        CLOCK.at(opens.minusNanos(1_000));
        assertStartProblem(command(anna, assignment.path(), key, input), 409, "START_ENTRY_CLOSED");
        CLOCK.at(opens);
        expect(command(outsider, assignment.path(), key, input), 404);
        assertStartProblem(command(anna, assignment.path(), key, assignedStart(assignment, otherPreview)), 409, "START_NOTICE_REQUIRED");
        var started = body(command(anna, assignment.path(), key, input), 200);
        assertThat(started.path("quizRevisionId").asText()).isEqualTo(activity.revision().toString());
        var attempt = started.path("attemptId").asText();
        var path = "/api/v2/attempts/" + attempt;
        var view = body(request(anna, get(path), null), 200);
        assertThat(view.path("activityKind").asText()).isEqualTo("UNGRADED");
        assertThat(view.path("items")).hasSize(10);
        var required = new ArrayList<JsonNode>();
        view.path("items").forEach(item -> { if (item.path("required").asBoolean()) required.add(item); });
        assertThat(required).hasSize(7);
        expect(command(anna, path + "/submit", UUID.randomUUID(), json.createObjectNode()
                .put("expectedStateVersion", view.path("stateVersion").asLong()).put("completionConfirmed", true)), 422);

        var otherStart = assignedStart(other, assignedPreview(other, outsider));
        CLOCK.at(closes);
        assertStartProblem(command(outsider, other.path(), UUID.randomUUID(), otherStart), 409, "START_ENTRY_CLOSED");
        CLOCK.at(closes.plusNanos(1_000));
        assertStartProblem(command(outsider, other.path(), UUID.randomUUID(), otherStart), 409, "START_ENTRY_CLOSED");
        expect(request(outsider, get(path), null), 404);
        long version = view.path("stateVersion").asLong();
        for (var item : required) {
            var accepted = body(command(anna, path + "/responses", UUID.randomUUID(),
                    scenarioResponse(item.at("/question/id").asText(), version)), 200);
            version = accepted.path("stateVersion").asLong();
        }
        assertThat(body(request(anna, get(path), null), 200).path("state").asText()).isEqualTo("IN_PROGRESS");
        var submit = json.createObjectNode().put("expectedStateVersion", version).put("completionConfirmed", true);
        var submitKey = UUID.randomUUID();
        var done = body(command(anna, path + "/submit", submitKey, submit), 200);
        assertThat(done.path("completedAt").asText()).isNotBlank();
        assertThat(body(command(anna, path + "/submit", submitKey, submit), 200).path("completedAt")).isEqualTo(done.path("completedAt"));
        assertThat(body(command(anna, assignment.path(), key, input), 200)).isEqualTo(((ObjectNode) started).deepCopy().put("replayed", true));
        assertThat(body(command(anna, assignment.path(), UUID.randomUUID(), input), 200)).isEqualTo(started);
        assertStartProblem(command(anna, assignment.path(), key, assignedStart(assignment, otherPreview)), 409, "START_CONFLICT");

        var counts = fresh(() -> sql.queryForMap("""
                SELECT JSON_LENGTH(v.audience_members) roster_size, p.question_count,
                       (SELECT COUNT(*) FROM attempt_assignment_start_binding b WHERE b.assignment_version_id=v.id) starts,
                       (SELECT COUNT(*) FROM attempt_ungraded_participation WHERE attempt_id=UUID_TO_BIN(?) AND normalized_response IS NULL) discarded,
                       (SELECT COUNT(*) FROM attempt_accepted_response WHERE attempt_id=UUID_TO_BIN(?)) assessed_answers,
                       (SELECT COUNT(*) FROM attempt_submission WHERE attempt_id=UUID_TO_BIN(?)) assessed_submissions,
                       (SELECT COUNT(*) FROM attempt_start_binding WHERE attempt_id=UUID_TO_BIN(?)) practice_allowances
                FROM assignment_versions v JOIN quiz_activity_publications p ON p.id=v.completion_activity_id
                WHERE v.id=UUID_TO_BIN(?)
                """, attempt, attempt, attempt, attempt, assignment.reference().path("assignmentPublicationId").asText()));
        assertThat(counts.values().stream().map(value -> ((Number) value).intValue()).toList())
                .containsExactly(25, 10, 1, 7, 0, 0, 0);
        assertThat(assignedCount(other.id())).isZero();

        fresh(() -> sql.update("UPDATE fixture_scenario_assignment SET current_access=FALSE WHERE assignment_id=UUID_TO_BIN(?) AND member_id=UUID_TO_BIN(?)",
                assignment.id().toString(), anna.id().toString()));
        expect(command(anna, assignment.path(), key, input), 404);
        expect(request(anna, get(path), null), 404);
        expect(command(anna, path + "/submit", submitKey, submit), 404);
    }

    private record ActivityFixture(UUID quizId, UUID revision, UUID publication, Persona author) { }

    @ParameterizedTest
    @CsvSource({"false,true", "false,false", "true,true"})
    void assignedCompletionActivityStartRecoveryAndParticipantWritesDoNotDeadlock(boolean submit, boolean exact) throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var activity = publishCompletionActivity(teacher, 2, 1);
        var assigned = assignActivity(activity, teacher, List.of(learner), null, null, Instant.now().plusSeconds(600));
        var input = assignedStart(assigned, assignedPreview(assigned, learner));
        var startKey = UUID.randomUUID();
        var started = body(command(learner, assigned.path(), startKey, input), 200);
        var attempt = started.path("attemptId").asText();
        var path = "/api/v2/attempts/" + attempt;
        var view = body(request(learner, get(path), null), 200);
        var answer = scenarioResponse(view.at("/items/0/question/id").asText(), view.path("stateVersion").asLong());
        var participantInput = submit ? json.createObjectNode().put("completionConfirmed", true).put("expectedStateVersion",
                body(command(learner, path + "/responses", UUID.randomUUID(), answer), 200).path("stateVersion").asLong()) : answer;
        var participantPath = path + (submit ? "/submit" : "/responses");
        var participantKey = UUID.randomUUID();
        var before = deadlocks();
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var lifecycleOwner = new java.util.concurrent.atomic.AtomicLong();
        var workers = Executors.newFixedThreadPool(2);
        try {
            var write = workers.submit(() -> {
                faults.assignedActivityLifecycleCheckpoint.set(() -> {
                    lifecycleOwner.set(sql.queryForObject("SELECT CONNECTION_ID()", Long.class));
                    reached.countDown();
                    assertThat(release.await(35, TimeUnit.SECONDS)).isTrue();
                });
                try { return command(learner, participantPath, participantKey, participantInput); }
                finally { faults.assignedActivityLifecycleCheckpoint.remove(); }
            });
            assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
            var reopen = workers.submit(() -> command(learner, assigned.path(), exact ? startKey : UUID.randomUUID(), input));
            org.awaitility.Awaitility.await().atMost(10, TimeUnit.SECONDS).until(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    JOIN performance_schema.threads b ON b.THREAD_ID=w.BLOCKING_THREAD_ID
                    WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='attempt_lifecycle_state' AND b.PROCESSLIST_ID=?
                    """, Integer.class, lifecycleOwner.get()) > 0);
            var noticeLocks = sql.queryForList("""
                    SELECT DISTINCT n.LOCK_MODE FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    JOIN performance_schema.threads b ON b.THREAD_ID=w.BLOCKING_THREAD_ID
                    JOIN performance_schema.data_locks n ON n.ENGINE_TRANSACTION_ID=w.REQUESTING_ENGINE_TRANSACTION_ID
                    WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='attempt_lifecycle_state' AND b.PROCESSLIST_ID=?
                      AND n.OBJECT_SCHEMA=DATABASE() AND n.OBJECT_NAME='attempt_assigned_activity_notice' AND n.LOCK_TYPE='RECORD'
                    """, String.class, lifecycleOwner.get());
            assertThat(noticeLocks).isNotEmpty().allSatisfy(mode -> assertThat(mode).startsWith("S"));
            release.countDown();
            var written = body(write.get(15, TimeUnit.SECONDS), 200);
            assertThat(written.path("stateVersion").asLong()).isEqualTo(participantInput.path("expectedStateVersion").asLong() + 1);
            var recovered = reopen.get(15, TimeUnit.SECONDS);
            assertThat(recovered.getResponse().getStatus()).as("start recovery code=%s, deadlocks=%s",
                    json.readTree(recovered.getResponse().getContentAsString()).path("code").asText(), deadlocks() - before).isEqualTo(200);
            assertThat(body(recovered, 200)).isEqualTo(((ObjectNode) started).deepCopy().put("replayed", exact));
            assertThat(deadlocks()).isEqualTo(before);
            assertThat(assignedCount(assigned.id())).isOne();
            assertThat(fresh(() -> sql.queryForObject("SELECT COUNT(*) FROM attempt_ungraded_participation WHERE attempt_id=UUID_TO_BIN(?)",
                    Integer.class, attempt))).isOne();
            var current = body(request(learner, get(path), null), 200);
            assertThat(current.path("state").asText()).isEqualTo(submit ? "COMPLETED" : "IN_PROGRESS");
            if (submit) assertThat(current.path("completedAt")).isEqualTo(written.path("completedAt"));
        } finally {
            release.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    private long deadlocks() {
        return sql.queryForObject("SELECT count FROM information_schema.innodb_metrics WHERE name='lock_deadlocks' AND status='enabled'", Long.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void assignedCompletionActivityRejectsMissingOrUnboundNoticeWhenAnAttemptExists(boolean delete) throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var activity = publishCompletionActivity(teacher, 2, 1);
        var assigned = assignActivity(activity, teacher, List.of(learner), null, null, Instant.now().plusSeconds(600));
        var input = assignedStart(assigned, assignedPreview(assigned, learner));
        var key = UUID.randomUUID();
        var started = body(command(learner, assigned.path(), key, input), 200);
        String notice = input.path("noticeId").asText();
        String mutation = delete ? "DELETE FROM attempt_assigned_activity_notice WHERE id=UUID_TO_BIN(?)"
                : "UPDATE attempt_assigned_activity_notice SET attempt_id=NULL,start_state_version=NULL WHERE id=UUID_TO_BIN(?)";
        assertThatThrownBy(() -> sql.update(mutation, notice)).isInstanceOf(org.springframework.dao.DataAccessException.class)
                .hasRootCauseMessage("Bound assigned activity notice is immutable");

        // The production trigger rejects this change. Simulate a partial restore in the suite's disposable catalog.
        String event = delete ? "DELETE" : "UPDATE";
        String trigger = "assigned_activity_notice_bound_no_" + event.toLowerCase(Locale.ROOT);
        String action = sql.queryForObject("SELECT ACTION_STATEMENT FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA=DATABASE() AND TRIGGER_NAME=?",
                String.class, trigger);
        sql.execute("DROP TRIGGER " + trigger);
        try { assertThat(sql.update(mutation, notice)).isOne(); }
        finally { sql.execute("CREATE TRIGGER " + trigger + " BEFORE " + event + " ON attempt_assigned_activity_notice FOR EACH ROW " + action); }

        expect(request(learner, get("/api/v2/attempts/" + started.path("attemptId").asText()), null), 404);
        assertStartProblem(request(learner, post(assigned.path() + "/preview"), assigned.reference()), 503, "START_PERSISTENCE_UNAVAILABLE");
        assertStartProblem(command(learner, assigned.path(), key, input), 503, "START_PERSISTENCE_UNAVAILABLE");
        assertStartProblem(command(learner, assigned.path(), UUID.randomUUID(), input), 503, "START_PERSISTENCE_UNAVAILABLE");
        assertThat(assignedCount(assigned.id())).isOne();
        assertThat(assignedReceiptCount(assigned.id())).isOne();
        assertThat(fresh(() -> countActivityAttempts(activity.quizId()))).isOne();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_assigned_activity_notice WHERE id=UUID_TO_BIN(?)",
                Integer.class, notice)).isEqualTo(delete ? 0 : 1);
        assertThat(sql.queryForObject("""
                SELECT BIN_TO_UUID(participant_id) FROM attempt_assigned_activity_entrant WHERE attempt_id=UUID_TO_BIN(?)
                """, String.class, started.path("attemptId").asText())).isEqualTo(learner.id().toString());
        if (delete) {
            // A partial restore may omit both the notice and the entrant while retaining the canonical start.
            assertThat(sql.update("DELETE FROM attempt_assigned_activity_entrant WHERE attempt_id=UUID_TO_BIN(?)",
                    started.path("attemptId").asText())).isOne();
            assertStartProblem(command(learner, assigned.path(), UUID.randomUUID(), input), 503, "START_PERSISTENCE_UNAVAILABLE");
            assertThat(assignedCount(assigned.id())).isOne();
            assertThat(assignedReceiptCount(assigned.id())).isOne();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void assignedCompletionActivityRejectsCorruptSourceBeforeDraftAndPublication(boolean wrongCount) throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var activity = publishCompletionActivity(teacher, 2, 1);
        var draft = assignedActivityDraft(activity, teacher, List.of(learner), null, null, Instant.now().plusSeconds(600));
        var original = sql.queryForObject("SELECT required_items FROM quiz_activity_publications WHERE id=UUID_TO_BIN(?)",
                String.class, activity.publication().toString());
        var corrupt = json.readTree(original).deepCopy();
        if (!wrongCount) ((ObjectNode) corrupt.get(0)).put("sourceItemId", UUID.randomUUID().toString());
        var mutation = "UPDATE quiz_activity_publications SET question_count=?, required_items=? WHERE id=UUID_TO_BIN(?)";
        assertThat(sql.update(mutation, wrongCount ? 3 : 2, corrupt.toString(), activity.publication().toString())).isOne();
        expect(request(teacher, post("/api/v1/assignments/drafts"), draft), 422);
        var id = uuid(draft, "assignmentId");
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM assignment_drafts WHERE assignment_id=UUID_TO_BIN(?)",
                Integer.class, id.toString())).isZero();

        assertThat(sql.update(mutation, 2, original, activity.publication().toString())).isOne();
        var saved = body(request(teacher, post("/api/v1/assignments/drafts"), draft), 201);
        var publishPath = "/api/v1/assignments/" + id + "/publish";
        var publishKey = UUID.randomUUID();
        var publish = json.createObjectNode().put("expectedVersion", saved.path("version").asLong());
        assertThat(sql.update(mutation, wrongCount ? 3 : 2, corrupt.toString(), activity.publication().toString())).isOne();
        var denied = body(command(teacher, publishPath, publishKey, publish), 422);
        assertThat(denied.path("validationFindings")).hasSize(1);
        assertThat(denied.at("/validationFindings/0").asText()).isEqualTo("INVALID_REFERENCE");
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM assignment_versions WHERE assignment_id=UUID_TO_BIN(?)",
                Integer.class, id.toString())).isZero();
        assertThat(sql.update(mutation, 2, original, activity.publication().toString())).isOne();
        expect(command(teacher, publishPath, publishKey, publish), 200);
    }

    @ParameterizedTest
    @EnumSource(FaultMode.class)
    void assignedCompletionActivityReconcilesReachedWriteAndExactReplay(FaultMode mode) throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var anna = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var activity = publishCompletionActivity(teacher, 2, 1);
        var assignment = assignActivity(activity, teacher, List.of(anna), null, null, Instant.now().plusSeconds(600));
        var input = assignedStart(assignment, assignedPreview(assignment, anna));
        var key = UUID.randomUUID();
        var reached = new java.util.concurrent.atomic.AtomicReference<UUID>();
        faults.assignedActivityWrites = (notice, attempt) -> {
            assertThat(notice.toString()).isEqualTo(input.path("noticeId").asText());
            assertThat(assignedCount(assignment.id())).isOne();
            assertThat(sql.queryForObject("SELECT BIN_TO_UUID(attempt_id) FROM attempt_assigned_activity_notice WHERE id=UUID_TO_BIN(?)",
                    String.class, notice.toString())).isEqualTo(attempt.toString());
            reached.set(attempt);
            if (mode == FaultMode.ROLLBACK) throw new org.springframework.dao.DataAccessResourceFailureException("Reached assigned activity binding");
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { throw new IllegalStateException("Lost assigned activity start acknowledgement"); }
            });
        };
        assertStartProblem(command(anna, assignment.path(), key, input), 503,
                mode == FaultMode.ROLLBACK ? "START_PERSISTENCE_UNAVAILABLE" : "START_UNKNOWN_OUTCOME");
        assertThat(reached.get()).isNotNull();
        int committed = mode == FaultMode.ROLLBACK ? 0 : 1;
        assertThat(assignedCount(assignment.id())).isEqualTo(committed);
        assertThat(assignedReceiptCount(assignment.id())).isEqualTo(committed);
        assertThat(fresh(() -> countActivityAttempts(activity.quizId()))).isEqualTo(committed);
        faults.assignedActivityWrites = null;
        var retry = body(command(anna, assignment.path(), key, input), 200);
        assertThat(retry.path("replayed").asBoolean()).isEqualTo(committed == 1);
        assertThat(uuid(retry, "attemptId").equals(reached.get())).isEqualTo(committed == 1);
        assertThat(assignedCount(assignment.id())).isOne();
        assertThat(assignedReceiptCount(assignment.id())).isOne();
    }

    @Test
    void assignedCompletionActivitySerializesAnEntrantWithoutBlockingARosterPeer() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var anna = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var boris = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var activity = publishCompletionActivity(teacher, 2, 1);
        var assignment = assignActivity(activity, teacher, List.of(anna, boris), null, null, Instant.now().plusSeconds(600));
        var annaInput = assignedStart(assignment, assignedPreview(assignment, anna));
        var borisInput = assignedStart(assignment, assignedPreview(assignment, boris));
        var key = UUID.randomUUID();
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var blockingConnection = new java.util.concurrent.atomic.AtomicLong();
        faults.assignedActivityWrites = (notice, attempt) -> {
            if (notice.toString().equals(annaInput.path("noticeId").asText())) {
                blockingConnection.set(sql.queryForObject("SELECT CONNECTION_ID()", Long.class));
                reached.countDown();
                assertThat(release.await(45, TimeUnit.SECONDS)).isTrue();
            }
        };
        var threads = Executors.newFixedThreadPool(4);
        try {
            var leader = threads.submit(() -> command(anna, assignment.path(), key, annaInput));
            assertThat(reached.await(18, TimeUnit.SECONDS)).isTrue();
            var replay = threads.submit(() -> command(anna, assignment.path(), key, annaInput));
            var competing = threads.submit(() -> command(anna, assignment.path(), UUID.randomUUID(), annaInput));
            var peer = threads.submit(() -> command(boris, assignment.path(), UUID.randomUUID(), borisInput));
            org.awaitility.Awaitility.await().atMost(10, TimeUnit.SECONDS).until(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    JOIN performance_schema.threads b ON b.THREAD_ID=w.BLOCKING_THREAD_ID
                    WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='attempt_assigned_activity_notice' AND b.PROCESSLIST_ID=?
                    """, Integer.class, blockingConnection.get()) >= 2);
            var peerAck = body(peer.get(12, TimeUnit.SECONDS), 200);
            assertThat(assignedCount(assignment.id())).isOne();
            assertThat(fresh(() -> sql.queryForObject("SELECT BIN_TO_UUID(participant_id) FROM attempt_assigned_activity_notice WHERE attempt_id=UUID_TO_BIN(?)",
                    String.class, peerAck.path("attemptId").asText()))).isEqualTo(boris.id().toString());
            release.countDown();
            var ack = body(leader.get(15, TimeUnit.SECONDS), 200);
            assertThat(body(replay.get(15, TimeUnit.SECONDS), 200)).isEqualTo(((ObjectNode) ack).deepCopy().put("replayed", true));
            assertThat(body(competing.get(15, TimeUnit.SECONDS), 200)).isEqualTo(ack);
            assertThat(assignedCount(assignment.id())).isEqualTo(2);
        } finally {
            release.countDown();
            threads.shutdownNow();
            assertThat(threads.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void assignedCompletionActivityRequiresExactOrganizationAndOpenApiContracts() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var anna = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var elsewhere = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var organization = UUID.randomUUID();
        enrollScenarioOrganization(anna.id(), organization);
        enrollScenarioOrganization(elsewhere.id(), UUID.randomUUID());
        when(memberships.isMemberOfOrganization(teacher.id(), organization)).thenReturn(true);
        var activity = publishCompletionActivity(teacher, 2, 1);
        var assignment = assignActivity(activity, teacher, List.of(anna, elsewhere), organization, null, Instant.now().plusSeconds(600));
        var preview = assignedPreview(assignment, anna);
        var input = assignedStart(assignment, preview);
        expect(request(elsewhere, post(assignment.path() + "/preview"), assignment.reference()), 404);
        expect(command(elsewhere, assignment.path(), UUID.randomUUID(), input), 404);
        assertStartProblem(command(anna, assignment.path(), UUID.randomUUID(),
                input.deepCopy().put("assignmentPublicationNumber", 2)), 404, "START_ACCESS_DENIED");
        var key = UUID.randomUUID();
        var started = body(command(anna, assignment.path(), key, input), 200);
        fresh(() -> sql.update("DELETE FROM fixture_scenario_organization WHERE user_id=UUID_TO_BIN(?)", anna.id().toString()));
        expect(command(anna, assignment.path(), key, input), 404);
        expect(request(anna, get("/api/v2/attempts/" + started.path("attemptId").asText()), null), 404);
        assertThat(assignedCount(assignment.id())).isOne();

        var contract = body(request(teacher, get("/v3/api-docs/attempts-v2"), null), 200);
        String template = "/api/v2/attempts/assignments/{assignmentId}/activities/{activityId}";
        for (var route : List.of(template, template + "/preview")) {
            var operation = contract.path("paths").path(route).path("post");
            assertThat(operation.path("operationId").asText()).isIn("startAssignedCompletionActivity", "previewAssignedCompletionActivity");
            assertThat(operation.at("/requestBody/content/application~1json/schema/$ref").asText()).contains("AssignedCompletionActivity");
            assertThat(operation.at("/responses/404/content/application~1problem+json/schema/$ref").asText()).endsWith("/PublicPracticeStartProblem");
            assertThat(body(request(teacher, get("/v3/api-docs"), null), 200).path("paths").path(route).path("post").path("operationId"))
                    .isEqualTo(operation.path("operationId"));
            assertThat(body(request(teacher, get("/v3/api-docs/assignments"), null), 200).path("paths").has(route)).isFalse();
        }
        assertThat(body(request(teacher, get("/api/v1/api-summary"), null), 200).toString()).contains("attempts-v2", "assignments");
    }

    @Test
    void assignedCompletionActivityPinsPublicationAndSerializesCurrentAccessChanges() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var anna = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var boris = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var activity = publishCompletionActivity(teacher, 2, 1);
        var assignment = assignActivity(activity, teacher, List.of(anna, boris), null, null, Instant.now().plusSeconds(600));
        var annaInput = assignedStart(assignment, assignedPreview(assignment, anna));
        var borisInput = assignedStart(assignment, assignedPreview(assignment, boris));
        var key = UUID.randomUUID();
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var blockingConnection = new java.util.concurrent.atomic.AtomicLong();
        faults.assignedActivityWrites = (notice, attempt) -> {
            if (notice.toString().equals(annaInput.path("noticeId").asText())) {
                blockingConnection.set(sql.queryForObject("SELECT CONNECTION_ID()", Long.class));
                reached.countDown();
                assertThat(release.await(40, TimeUnit.SECONDS)).isTrue();
            }
        };
        var threads = Executors.newFixedThreadPool(2);
        JsonNode started;
        try {
            var start = threads.submit(() -> command(anna, assignment.path(), key, annaInput));
            assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
            var revoke = threads.submit(() -> fresh(() -> sql.update("""
                    UPDATE fixture_scenario_assignment SET current_access=FALSE
                    WHERE assignment_id=UUID_TO_BIN(?) AND member_id=UUID_TO_BIN(?)
                    """, assignment.id().toString(), anna.id().toString())));
            org.awaitility.Awaitility.await().atMost(10, TimeUnit.SECONDS).until(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    JOIN performance_schema.threads b ON b.THREAD_ID=w.BLOCKING_THREAD_ID
                    WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='fixture_scenario_assignment' AND b.PROCESSLIST_ID=?
                    """, Integer.class, blockingConnection.get()) > 0);
            assertThat(assignedCount(assignment.id())).isZero();
            release.countDown();
            started = body(start.get(15, TimeUnit.SECONDS), 200);
            assertThat(revoke.get(15, TimeUnit.SECONDS)).isOne();
        } finally {
            release.countDown();
            threads.shutdownNow();
            assertThat(threads.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
        expect(command(anna, assignment.path(), key, annaInput), 404);

        var draft = body(request(teacher, get("/api/v1/assignments/{id}/draft", assignment.id()), null), 200);
        var config = (ObjectNode) draft.path("configuration").deepCopy();
        ((ObjectNode) config.path("availability")).put("closesAt", Instant.now().plusSeconds(1200).toString());
        var update = json.createObjectNode().put("commandId", UUID.randomUUID().toString())
                .put("expectedVersion", draft.path("version").asLong());
        update.set("configuration", config);
        var saved = body(request(teacher, put("/api/v1/assignments/{id}/draft", assignment.id()), update), 200);
        var current = body(command(teacher, "/api/v1/assignments/" + assignment.id() + "/publish", UUID.randomUUID(),
                json.createObjectNode().put("expectedVersion", saved.path("version").asLong())), 200);
        assertStartProblem(command(boris, assignment.path(), UUID.randomUUID(), borisInput), 409, "START_STALE_PUBLICATION");
        var replaced = new AssignedActivityFixture(assignment.id(), assignment.path(), json.createObjectNode()
                .put("assignmentPublicationId", current.path("publicationId").asText())
                .put("assignmentPublicationNumber", current.path("publicationNumber").asInt()));
        var input = assignedStart(replaced, assignedPreview(replaced, boris));
        var recent = body(command(boris, replaced.path(), UUID.randomUUID(), input), 200);
        assertThat(recent.path("attemptId")).isNotEqualTo(started.path("attemptId"));
        assertThat(recent.path("quizRevisionId")).isEqualTo(started.path("quizRevisionId"));
        assertThat(fresh(() -> sql.queryForObject("""
                SELECT BIN_TO_UUID(assignment_version_id) FROM attempt_assignment_start_binding WHERE attempt_id=UUID_TO_BIN(?)
                """, String.class, started.path("attemptId").asText())))
                .isEqualTo(assignment.reference().path("assignmentPublicationId").asText());
    }

    private ActivityFixture publishCompletionActivity(Persona author, int questions, int requirements) throws Exception {
        var draft = draft(author, questions, QuestionType.TRUE_FALSE);
        var flat = publishBody(author, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var settings = activityPublication(flat, 0);
        var required = settings.putArray("requiredQuestionRevisionIds");
        for (int index = 0; index < requirements; index++) required.add(flat.path("questionRevisionIds").get(index));
        var published = body(request(author, post(ACTIVITIES, draft.id()), settings), 200);
        return new ActivityFixture(draft.id(), uuid(flat, "quizRevisionId"), uuid(published, "publicationId"), author);
    }

    private record AssignedActivityFixture(UUID id, String path, ObjectNode reference) { }

    private AssignedActivityFixture assignActivity(ActivityFixture activity, Persona teacher, List<Persona> learners, UUID organization,
            Instant opens, Instant closes) throws Exception {
        var draft = assignedActivityDraft(activity, teacher, learners, organization, opens, closes);
        var id = uuid(draft, "assignmentId");
        var saved = body(request(teacher, post("/api/v1/assignments/drafts"), draft), 201);
        var assigned = body(command(teacher, "/api/v1/assignments/" + id + "/publish", UUID.randomUUID(),
                json.createObjectNode().put("expectedVersion", saved.path("version").asLong())), 200);
        return new AssignedActivityFixture(id, "/api/v2/attempts/assignments/" + id + "/activities/" + activity.publication(),
                json.createObjectNode().put("assignmentPublicationId", assigned.path("publicationId").asText())
                        .put("assignmentPublicationNumber", assigned.path("publicationNumber").asInt()));
    }

    private ObjectNode assignedActivityDraft(ActivityFixture activity, Persona teacher, List<Persona> learners, UUID organization,
            Instant opens, Instant closes) {
        var id = UUID.randomUUID();
        var roster = UUID.randomUUID();
        var draft = assignedScenarioDraft(id, activity.revision(), roster, learners.get(0).id(), closes);
        var configuration = (ObjectNode) draft.path("configuration");
        configuration.put("contentSchemaVersion", 1);
        if (organization != null) configuration.putObject("scope").put("kind", "ORGANIZATION").put("organizationId", organization.toString());
        if (opens != null) ((ObjectNode) configuration.path("availability")).put("opensAt", opens.toString());
        var policy = (ObjectNode) configuration.path("policy");
        policy.remove("scenario");
        policy.put("presetId", "ASSIGNED_COMPLETION_ACTIVITY").put("completionActivityPublicationId", activity.publication().toString());
        var members = ((ObjectNode) configuration.path("audience")).putArray("memberIds");
        for (var learner : learners) {
            members.add(learner.id().toString());
            allowScenarioAssignment(id, teacher.id(), learner.id(), roster, activity.revision(), organization, activity.author().id());
        }
        return draft;
    }

    private JsonNode assignedPreview(AssignedActivityFixture assignment, Persona learner) throws Exception {
        return body(request(learner, post(assignment.path() + "/preview"), assignment.reference()), 200);
    }

    private ObjectNode assignedStart(AssignedActivityFixture assignment, JsonNode preview) {
        return assignment.reference().deepCopy().put("noticeId", preview.path("noticeId").asText())
                .put("noticeVersion", preview.path("noticeVersion").asInt());
    }

    @Test
    void assignedScenarioPublishesStartsAndFinishesThroughLearnerHttp() throws Exception {
        var teacher = author("QUIZ_UPDATE", "QUESTION_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var anna = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var outsider = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var draft = draft(teacher, 3, QuestionType.TRUE_FALSE);
        var openingQuestion = draft.questions().get(0);
        var openingPrompt = "The opening statement keeps its historical difficulty.";
        body(request(teacher, patch("/api/v1/questions/{id}", openingQuestion),
                addDifficulty(difficultyQuestion(openingPrompt), 5)), 200);
        var flat = publishBody(teacher, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var scenario = scenarioCommand(flat);
        var publication = body(request(teacher, post(SCENARIOS, draft.id()), scenario), 200);
        UUID revision = uuid(publication, "revisionId");
        UUID assignment = UUID.randomUUID();
        UUID roster = UUID.randomUUID();
        var deadline = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(3_600);
        var draftRequest = assignedScenarioDraft(assignment, revision, roster, anna.id(), deadline);
        allowScenarioAssignment(assignment, teacher.id(), anna.id(), roster, revision);
        var saved = body(request(teacher, post("/api/v1/assignments/drafts"), draftRequest), 201);
        var assigned = body(command(teacher, "/api/v1/assignments/" + assignment + "/publish",
                UUID.randomUUID(), json.createObjectNode().put("expectedVersion", saved.path("version").asLong())), 200);
        var startBody = json.createObjectNode().put("publicationId", assigned.path("publicationId").asText())
                .put("publicationNumber", assigned.path("publicationNumber").asInt());
        var startPath = "/api/v2/attempts/assignments/" + assignment;
        expect(command(null, startPath, UUID.randomUUID(), startBody), 401);
        expect(command(outsider, startPath, UUID.randomUUID(), startBody), 404);
        expect(command(anna, startPath, UUID.randomUUID(), startBody.deepCopy().put("participantId", outsider.id().toString())), 400);
        scenarioProblem(request(anna, post(SCENARIO_PREVIEW, draft.id(), revision),
                json.createObjectNode().set("steps", json.createArrayNode())), 404, "UNAVAILABLE");

        UUID key = UUID.randomUUID();
        var start = body(command(anna, startPath, key, startBody), 200);
        assertThat(uuid(start, "quizRevisionId")).isEqualTo(revision);
        assertThat(Instant.parse(start.path("deadline").asText())).isEqualTo(deadline);
        assertThat(body(command(anna, startPath, key, startBody), 200))
                .isEqualTo(((ObjectNode) start).deepCopy().put("replayed", true));
        var attempt = uuid(start, "attemptId");
        var path = "/api/v2/attempts/" + attempt;
        var firstView = body(request(anna, get(path), null), 200);
        String first = firstView.at("/branchProgress/currentFormItemId").asText();
        assertThat(first).isNotBlank();
        assertThat(firstView.path("items")).hasSize(1);
        expect(request(outsider, get(path), null), 404);
        var nextPath = path + "/branch-progress/next";
        var nextRequest = json.createObjectNode().put("expectedFormVersion", 1).put("expectedStateVersion", 1);
        assertThat(body(command(anna, nextPath, UUID.randomUUID(), nextRequest), 409).path("code").asText())
                .isEqualTo("BRANCH_ANSWER_REQUIRED");
        var accepted = body(command(anna, path + "/responses", UUID.randomUUID(), scenarioResponse(first, 1)), 200);
        long answered = accepted.path("stateVersion").asLong();
        var next = body(command(anna, nextPath, UUID.randomUUID(), nextRequest.put("expectedStateVersion", answered)), 200);
        String second = next.path("formItemId").asText();
        var resumed = body(request(anna, get(path), null), 200);
        assertThat(resumed.at("/branchProgress/currentFormItemId").asText()).isEqualTo(second);
        assertThat(resumed.path("items")).hasSize(2);
        assertThat(resumed.toString()).doesNotContain(scenario.at("/nodes/2/id").asText(), "SCORE_IS");
        assertThat(body(command(anna, nextPath, UUID.randomUUID(), nextRequest.put("expectedFormVersion", 2)), 200)
                .path("outcome").asText()).isEqualTo("TERMINAL_READY");
        var submit = json.createObjectNode().put("expectedStateVersion", answered).put("completionConfirmed", true);
        var incomplete = body(command(anna, path + "/submit", UUID.randomUUID(), submit), 422);
        assertThat(incomplete.at("/missingFormItemIds/0").asText()).isEqualTo(second);
        var last = body(command(anna, path + "/responses", UUID.randomUUID(), scenarioResponse(second, answered)), 200);
        var done = body(command(anna, path + "/submit", UUID.randomUUID(),
                submit.put("expectedStateVersion", last.path("stateVersion").asLong())), 200);
        assertThat(done.path("execution").asText()).isEqualTo("SUBMITTED");
        var grade = beans.getBean(AutomaticResultService.class).finalizeSubmission(uuid(done, "submissionId"));
        assertThat(grade.items()).extracting(item -> item.formItemId().toString()).containsExactly(first, second);
        assertThat(body(command(anna, startPath, UUID.randomUUID(), startBody), 409).path("code").asText())
                .isEqualTo("START_LIMIT_EXHAUSTED");
        assertThat(fresh(() -> sql.queryForObject("""
                SELECT COUNT(*) FROM attempt_assignment_start_binding WHERE assignment_id=UUID_TO_BIN(?)
                    AND scenario_participant_id=UUID_TO_BIN(?) AND attempt_id=UUID_TO_BIN(?)
                """, Integer.class, assignment.toString(), anna.id().toString(), attempt.toString()))).isOne();
        assertThat(body(request(anna, get(path), null), 200).has("result")).isFalse();

        var revisedScenario = scenario.deepCopy().put("commandId", UUID.randomUUID().toString());
        ((ObjectNode) revisedScenario.at("/edges/0/condition")).put("score", "NOT_FULL_CREDIT");
        var revised = body(request(teacher, post(SCENARIOS, draft.id()), revisedScenario), 200);
        UUID replacement = uuid(revised, "revisionId");
        sql.update("UPDATE fixture_scenario_assignment SET revision=UUID_TO_BIN(?) WHERE assignment_id=UUID_TO_BIN(?)",
                replacement.toString(), assignment.toString());
        var replacementDraft = assignedScenarioDraft(assignment, replacement, roster, anna.id(), deadline.plusSeconds(900));
        replacementDraft.remove("assignmentId");
        replacementDraft.put("expectedVersion", assigned.path("version").asLong());
        var savedReplacement = body(request(teacher, put("/api/v1/assignments/{id}/draft", assignment), replacementDraft), 200);
        body(command(teacher, "/api/v1/assignments/" + assignment + "/publish", UUID.randomUUID(),
                json.createObjectNode().put("expectedVersion", savedReplacement.path("version").asLong())), 200);
        assertThat(body(command(anna, startPath, UUID.randomUUID(), startBody), 409).path("code").asText())
                .isEqualTo("START_STALE_PUBLICATION");
        assertThat(body(command(anna, startPath, key, startBody), 200))
                .isEqualTo(((ObjectNode) start).deepCopy().put("replayed", true));
        assertThat(body(request(anna, get(path), null), 200).path("quizRevisionId").asText()).isEqualTo(revision.toString());

        body(request(teacher, patch("/api/v1/questions/{id}", openingQuestion),
                addDifficulty(difficultyQuestion(openingPrompt), 2)), 200);
        var newFlat = publishBody(teacher, draft.id(), UUID.randomUUID(), 1, draft.questions());
        var newStructure = body(request(teacher, get(STRUCTURE, draft.id(), uuid(newFlat, "quizRevisionId")), null), 200);
        assertThat(newStructure.at("/sections/0/items/0/difficultyLevel/grade").asInt()).isEqualTo(2);
        var originalGrade = fresh(() -> sql.queryForObject("""
                SELECT q.difficulty_grade
                FROM attempt_branch_path p JOIN attempt_form_item i ON i.form_id=p.form_id
                JOIN quiz_revision_items r ON r.quiz_revision_id=i.quiz_revision_id AND r.id=i.source_item_id
                JOIN question_revisions q ON q.id=r.question_revision_id
                WHERE p.attempt_id=UUID_TO_BIN(?) AND i.id=UUID_TO_BIN(?)
                """, Integer.class, attempt.toString(), first));
        assertThat(originalGrade).isEqualTo(5);
        assertThat(body(request(anna, get(path), null), 200).toString()).doesNotContain("difficultyLevel");

        sql.update("UPDATE fixture_scenario_assignment SET current_access=FALSE WHERE assignment_id=UUID_TO_BIN(?)",
                assignment.toString());
        expect(command(anna, startPath, key, startBody), 404);
        expect(request(anna, get(path), null), 404);
        expect(request(anna, get(path + "/review"), null), 404);

        var spec = body(request(null, get("/v3/api-docs/attempts-v2"), null), 200);
        var operation = spec.path("paths").path("/api/v2/attempts/assignments/{assignmentId}").path("post");
        assertThat(operation.path("operationId").asText()).isEqualTo("startAssignedScenario");
        assertThat(operation.at("/requestBody/content/application~1json/schema/$ref").asText())
                .endsWith("/AssignedScenarioStartRequest");
        assertThat(operation.at("/responses/200/content/application~1json/schema/$ref").asText())
                .endsWith("/AssignedScenarioStartAcknowledgement");
        assertThat(operation.at("/responses/503/content/application~1problem+json/schema/$ref").asText())
                .endsWith("/PublicPracticeStartProblem");
        assertThat(operation.at("/responses/503/headers/Retry-After/schema/type").asText()).isEqualTo("integer");
        assertThat(body(request(null, get("/api/v1/api-summary"), null), 200).toString())
                .contains("/v3/api-docs/attempts-v2", "/v3/api-docs/assignments");
    }

    @Test
    void assignedScenarioStartRollsBackAndReconcilesRacesThroughTheOriginalKey() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var anna = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var boris = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var draft = draft(teacher, 3, QuestionType.TRUE_FALSE);
        var flat = publishBody(teacher, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var publication = body(request(teacher, post(SCENARIOS, draft.id()), scenarioCommand(flat)), 200);
        UUID revision = uuid(publication, "revisionId");
        UUID assignment = UUID.randomUUID();
        UUID roster = UUID.randomUUID();
        var deadline = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(3_600);
        var draftRequest = assignedScenarioDraft(assignment, revision, roster, anna.id(), deadline);
        ((com.fasterxml.jackson.databind.node.ArrayNode) draftRequest.at("/configuration/audience/memberIds")).add(boris.id().toString());
        allowScenarioAssignment(assignment, teacher.id(), anna.id(), roster, revision);
        allowScenarioAssignment(assignment, teacher.id(), boris.id(), roster, revision);
        var saved = body(request(teacher, post("/api/v1/assignments/drafts"), draftRequest), 201);
        var assigned = body(command(teacher, "/api/v1/assignments/" + assignment + "/publish",
                UUID.randomUUID(), json.createObjectNode().put("expectedVersion", saved.path("version").asLong())), 200);
        var startBody = json.createObjectNode().put("publicationId", assigned.path("publicationId").asText())
                .put("publicationNumber", assigned.path("publicationNumber").asInt());
        var path = "/api/v2/attempts/assignments/" + assignment;
        UUID key = UUID.randomUUID();

        faults.assignedStart = (id, attempt) -> {
            assertThat(id).isEqualTo(assignment);
            assertThat(sql.queryForObject("""
                    SELECT COUNT(*) FROM attempt_assignment_start_binding WHERE attempt_id=UUID_TO_BIN(?)
                    """, Integer.class, attempt.toString())).isOne();
            faults.failedScenarioStart = attempt;
            throw new org.springframework.dao.DataAccessResourceFailureException("Synthetic failure after assignment binding");
        };
        expect(command(anna, path, key, startBody), 503);
        UUID rolledBack = faults.failedScenarioStart;
        assertThat(rolledBack).isNotNull();
        assertThat(assignedCount(assignment)).isZero();
        assertThat(fresh(() -> sql.queryForObject("""
                SELECT COUNT(*) FROM attempt_branch_path WHERE attempt_id=UUID_TO_BIN(?)
                """, Integer.class, rolledBack.toString()))).isZero();
        assertThat(fresh(() -> sql.queryForObject("""
                SELECT COUNT(*) FROM attempt_timing WHERE attempt_id=UUID_TO_BIN(?)
                """, Integer.class, rolledBack.toString()))).isZero();

        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var holdOne = new java.util.concurrent.atomic.AtomicBoolean(true);
        var committedWithoutAcknowledgement = new java.util.concurrent.atomic.AtomicReference<UUID>();
        faults.assignedStart = (id, attempt) -> {
            if (id.equals(assignment) && holdOne.compareAndSet(true, false)) {
                reached.countDown();
                assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCommit() {
                        committedWithoutAcknowledgement.set(attempt);
                        throw new IllegalStateException("Synthetic loss of the committed start acknowledgement");
                    }
                });
            }
        };
        var threads = Executors.newFixedThreadPool(4);
        try {
            var leader = threads.submit(() -> command(anna, path, key, startBody));
            assertThat(reached.await(12, TimeUnit.SECONDS)).isTrue();
            var retry = threads.submit(() -> command(anna, path, key, startBody));
            var competing = threads.submit(() -> command(anna, path, UUID.randomUUID(), startBody));
            org.awaitility.Awaitility.await().atMost(10, TimeUnit.SECONDS).until(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='attempt_formal_assignment_allowance_guard'
                    """, Integer.class) > 0);
            var peer = threads.submit(() -> command(boris, path, UUID.randomUUID(), startBody));
            var peerResult = body(peer.get(12, TimeUnit.SECONDS), 200);
            assertThat(assignedCount(assignment)).isOne();
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT BIN_TO_UUID(scenario_participant_id) FROM attempt_assignment_start_binding
                    WHERE attempt_id=UUID_TO_BIN(?)
                    """, String.class, uuid(peerResult, "attemptId").toString()))).isEqualTo(boris.id().toString());
            release.countDown();
            assertThat(body(leader.get(15, TimeUnit.SECONDS), 503).path("code").asText()).isEqualTo("START_UNKNOWN_OUTCOME");
            var recovered = body(retry.get(15, TimeUnit.SECONDS), 200);
            assertThat(recovered.path("replayed").asBoolean()).isTrue();
            assertThat(uuid(recovered, "attemptId")).isEqualTo(committedWithoutAcknowledgement.get());
            assertThat(body(command(anna, path, key, startBody), 200)).isEqualTo(recovered);
            assertThat(body(competing.get(15, TimeUnit.SECONDS), 409).path("code").asText())
                    .isEqualTo("START_ACTIVE_ATTEMPT");
            assertThat(assignedCount(assignment)).isEqualTo(2);
            var worker = beans.getBean(uk.gegc.quizmaker.features.attempt.application.AttemptExpiryService.class);
            var attempt = uuid(peerResult, "attemptId");
            CLOCK.at(deadline.minus(1, ChronoUnit.MICROS));
            assertThat(worker.expire(attempt).outcome().name()).isEqualTo("NOT_DUE");
            CLOCK.at(deadline);
            var expired = worker.expire(attempt);
            assertThat(expired.outcome().name()).isEqualTo("EXPIRED");
            CLOCK.at(deadline.plus(1, ChronoUnit.MICROS));
            assertThat(worker.expire(attempt).acknowledgement()).isEqualTo(expired.acknowledgement());
            createScenarioInspectionGrants();
            allowScenarioInspection(teacher.id(), assignment, boris.id(), null);
            var history = body(request(teacher, get("/api/v2/attempts/{attemptId}/branch-history", attempt), null), 200);
            assertThat(history.path("progress").asText()).isEqualTo("EXPIRED");
            assertThat(history.path("graphVersion").asInt()).isOne();
            assertThat(history.path("decisions")).hasSize(1);
            verifyScenarioExpiryEvidence(teacher, attempt);
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM attempt_submission WHERE attempt_id=UUID_TO_BIN(?)
                    """, Integer.class, attempt.toString()))).isOne();
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM attempt_accepted_response WHERE attempt_id=UUID_TO_BIN(?)
                    """, Integer.class, attempt.toString()))).isZero();
        } finally {
            release.countDown();
            threads.shutdownNow();
            assertThat(threads.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    private void verifyScenarioExpiryEvidence(Persona teacher, UUID attempt) throws Exception {
        String path = "/api/v2/attempts/" + attempt + "/branch-history";
        String id = attempt.toString();
        int audit = scenarioHistoryAuditCount(attempt);

        assertThat(sql.update("UPDATE attempt_submission SET completion_cause='VOLUNTARY' WHERE attempt_id=UUID_TO_BIN(?)", id))
                .isOne();
        expectUnavailableHistory(teacher, path);
        assertThat(sql.update("UPDATE attempt_submission SET completion_cause='EXPIRY' WHERE attempt_id=UUID_TO_BIN(?)", id)).isOne();

        assertThat(sql.update("UPDATE attempt_expiry_receipt SET state_version=state_version+1 WHERE attempt_id=UUID_TO_BIN(?)", id))
                .isOne();
        expectUnavailableHistory(teacher, path);
        assertThat(sql.update("UPDATE attempt_expiry_receipt SET state_version=state_version-1 WHERE attempt_id=UUID_TO_BIN(?)", id))
                .isOne();

        assertThat(sql.update("DELETE FROM attempt_expiry_receipt WHERE attempt_id=UUID_TO_BIN(?)", id)).isOne();
        expectUnavailableHistory(teacher, path);
        assertThat(sql.update("UPDATE attempt_submission SET completion_cause='VOLUNTARY' WHERE attempt_id=UUID_TO_BIN(?)", id))
                .isOne();
        expectUnavailableHistory(teacher, path);
        assertThat(fresh(() -> scenarioHistoryAuditCount(attempt))).isEqualTo(audit);

        assertThat(sql.update("UPDATE attempt_submission SET completion_cause='EXPIRY' WHERE attempt_id=UUID_TO_BIN(?)", id)).isOne();
        assertThat(sql.update("""
                INSERT INTO attempt_expiry_receipt
                (attempt_id,schema_version,command_id,submission_id,state_version,effective_deadline,recorded_at)
                SELECT s.attempt_id,1,s.command_id,s.id,s.state_version,t.effective_deadline,t.effective_deadline
                FROM attempt_submission s JOIN attempt_timing t ON t.attempt_id=s.attempt_id
                WHERE s.attempt_id=UUID_TO_BIN(?)
                """, id)).isOne();
        assertThat(body(request(teacher, get(path), null), 200).path("progress").asText()).isEqualTo("EXPIRED");
    }

    private void expectUnavailableHistory(Persona teacher, String path) throws Exception {
        var failure = body(request(teacher, get(path), null), 409);
        assertThat(failure.path("code").asText()).isEqualTo("SCENARIO_INSPECTION_EVIDENCE_UNAVAILABLE");
        assertThat(failure.has("decisions")).isFalse();
    }

    private int assignedCount(UUID assignment) {
        return fresh(() -> sql.queryForObject("""
                SELECT COUNT(*) FROM attempt_assignment_start_binding WHERE assignment_id=UUID_TO_BIN(?)
                """, Integer.class, assignment.toString()));
    }

    @Test
    void pausesFreshAssignedScenarioStartsWithoutTakingAnAttemptAndKeepsReceiptsReplayable() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var assignment = publishAssignedScenario(teacher, 3, null, learner);
        var key = UUID.randomUUID();

        doReturn(false).when(scenarioFlow).enabled();
        var rejected = command(learner, assignment.path(), key, assignment.startBody());
        assertThat(body(rejected, 503).path("code").asText()).isEqualTo("TARGET_EXECUTION_TEMPORARILY_PAUSED");
        assertThat(rejected.getResponse().getHeader("Retry-After")).isEqualTo("900");
        assertThat(assignedCount(assignment.id())).isZero();
        assertThat(assignedReceiptCount(assignment.id())).isZero();

        doReturn(true).when(scenarioFlow).enabled();
        var start = body(command(learner, assignment.path(), key, assignment.startBody()), 200);
        assertThat(start.path("replayed").asBoolean()).isFalse();

        doReturn(false).when(scenarioFlow).enabled();
        assertThat(body(command(learner, assignment.path(), key, assignment.startBody()), 200))
                .isEqualTo(((ObjectNode) start).deepCopy().put("replayed", true));
        assertThat(body(command(learner, assignment.path(), UUID.randomUUID(), assignment.startBody()), 503)
                .path("code").asText()).isEqualTo("TARGET_EXECUTION_TEMPORARILY_PAUSED");
        assertThat(assignedCount(assignment.id())).isOne();
        assertThat(assignedReceiptCount(assignment.id())).isOne();
    }

    @ParameterizedTest
    @CsvSource({"1205, 409, START_IN_PROGRESS", "1213, 503, START_RETRYABLE"})
    void preservesBranchStartConflictsAndAllowsExactRetryAfterRollback(int mysqlCode, int status, String code) throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var assignment = publishAssignedScenario(teacher, 3, null, learner);
        var key = UUID.randomUUID();
        faults.assignedStart = (id, attempt) -> {
            assertThat(id).isEqualTo(assignment.id());
            assertThat(sql.queryForObject("""
                    SELECT COUNT(*) FROM attempt_assignment_start_binding WHERE attempt_id=UUID_TO_BIN(?)
                    """, Integer.class, attempt.toString())).isOne();
            faults.failedScenarioStart = attempt;
            if (mysqlCode == 1213) {
                // The first decision rechecks current authority through AttemptAccessService.
                faults.scenarioAccessFailure = new TransientDataAccessResourceException("Synthetic driver conflict",
                        new SQLException("Synthetic driver detail", "40001", mysqlCode));
            }
        };
        if (mysqlCode == 1205) {
            var dataSource = new DriverManagerDataSource(server() + CATALOG + OPTIONS, ADMIN_USER, ADMIN_PASSWORD);
            try (var blocker = dataSource.getConnection(); var lock = blocker.prepareStatement("""
                    SELECT id FROM quiz_scenario_nodes WHERE quiz_revision_id=UUID_TO_BIN(?) AND id=UUID_TO_BIN(?) FOR UPDATE
                    """)) {
                blocker.setAutoCommit(false);
                lock.setString(1, assignment.revision().toString());
                lock.setString(2, assignment.entry().toString());
                try (var rows = lock.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                }
                faults.observeBranchDecisionLock = true;
                assertStartProblem(command(learner, assignment.path(), key, assignment.startBody()), status, code);
                assertThat(faults.branchDecisionConflict).isEqualTo(DatabaseConflictException.Kind.LOCK_TIMEOUT);
                blocker.rollback();
            }
        } else {
            assertStartProblem(command(learner, assignment.path(), key, assignment.startBody()), status, code);
        }
        assertThat(faults.failedScenarioStart).isNotNull();
        assertThat(assignedCount(assignment.id())).isZero();
        assertThat(assignedReceiptCount(assignment.id())).isZero();
        assertThat(sql.queryForObject("""
                SELECT COUNT(*) FROM attempt_branch_path WHERE attempt_id=UUID_TO_BIN(?)
                """, Integer.class, faults.failedScenarioStart.toString())).isZero();
        assertThat(sql.queryForObject("""
                SELECT COUNT(*) FROM attempt_timing WHERE attempt_id=UUID_TO_BIN(?)
                """, Integer.class, faults.failedScenarioStart.toString())).isZero();

        faults.assignedStart = null;
        faults.observeBranchDecisionLock = false;
        faults.scenarioAccessFailure = null;
        var started = body(command(learner, assignment.path(), key, assignment.startBody()), 200);
        assertThat(started.path("replayed").asBoolean()).isFalse();
        assertThat(uuid(started, "attemptId")).isNotEqualTo(faults.failedScenarioStart);
        assertThat(body(command(learner, assignment.path(), key, assignment.startBody()), 200))
                .isEqualTo(((ObjectNode) started).deepCopy().put("replayed", true));
        assertThat(assignedCount(assignment.id())).isOne();
        assertThat(assignedReceiptCount(assignment.id())).isOne();
    }

    @Test
    void assignedScenarioUsesCurrentExactOrganizationMembershipForEachLearnerOperation() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var otherLearner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var organization = UUID.randomUUID();
        var otherOrganization = UUID.randomUUID();
        enrollScenarioOrganization(teacher.id(), organization);
        enrollScenarioOrganization(learner.id(), organization);
        enrollScenarioOrganization(learner.id(), otherOrganization);
        enrollScenarioOrganization(otherLearner.id(), otherOrganization);
        when(memberships.isMemberOfOrganization(teacher.id(), organization))
                .thenAnswer(call -> scenarioOrganizationMember(sql, teacher.id(), organization));
        var assignment = publishAssignedScenario(teacher, 3, organization, learner, otherLearner);

        var otherKey = UUID.randomUUID();
        assertStartProblem(command(otherLearner, assignment.path(), otherKey, assignment.startBody()), 404, "START_ACCESS_DENIED");
        var key = UUID.randomUUID();
        var started = body(command(learner, assignment.path(), key, assignment.startBody()), 200);
        var path = "/api/v2/attempts/" + uuid(started, "attemptId");
        var view = body(request(learner, get(path), null), 200);
        var version = started.path("stateVersion").asLong();
        var first = view.at("/branchProgress/currentFormItemId").asText();
        assertThat(first).isNotBlank();
        var response = scenarioResponse(first, version);
        var advance = json.createObjectNode().put("expectedFormVersion", 1).put("expectedStateVersion", version);
        var submit = json.createObjectNode().put("expectedStateVersion", version).put("completionConfirmed", true);
        assertThat(body(command(learner, path + "/branch-progress/next", UUID.randomUUID(), advance), 409)
                .path("code").asText()).isEqualTo("BRANCH_ANSWER_REQUIRED");
        assertThat(body(command(learner, assignment.path(), key, assignment.startBody()), 200))
                .isEqualTo(((ObjectNode) started).deepCopy().put("replayed", true));
        assertThat(sql.update("""
                DELETE FROM fixture_scenario_organization WHERE user_id=UUID_TO_BIN(?) AND organization_id=UUID_TO_BIN(?)
                """, learner.id().toString(), organization.toString())).isOne();

        expect(request(learner, get(path), null), 404);
        expect(command(learner, path + "/responses", UUID.randomUUID(), response), 404);
        expect(command(learner, path + "/branch-progress/next", UUID.randomUUID(), advance), 404);
        expect(command(learner, path + "/submit", UUID.randomUUID(), submit), 404);
        assertStartProblem(command(learner, assignment.path(), key, assignment.startBody()), 404, "START_ACCESS_DENIED");
        assertThat(assignedCount(assignment.id())).isOne();
        assertThat(assignedReceiptCount(assignment.id())).isOne();

        enrollScenarioOrganization(otherLearner.id(), organization);
        assertThat(body(command(otherLearner, assignment.path(), otherKey, assignment.startBody()), 200)
                .path("replayed").asBoolean()).isFalse();
        assertThat(assignedCount(assignment.id())).isEqualTo(2);
    }

    @Test
    void assignedScenarioStartAndReplayHaveBoundedSqlForDifferentGraphSizes() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var small = publishAssignedScenario(teacher, 3, null, learner);
        var large = publishAssignedScenario(teacher, 21, null, learner);
        var starts = new ArrayList<Long>();
        var replays = new ArrayList<Long>();
        for (var assignment : List.of(small, large)) {
            var key = UUID.randomUUID();
            var start = measureAssignedScenarioStart(learner, assignment, key, starts);
            assertThat(start.path("replayed").asBoolean()).isFalse();
            assertThat(measureAssignedScenarioStart(learner, assignment, key, replays))
                    .isEqualTo(((ObjectNode) start).deepCopy().put("replayed", true));
            assertThat(assignedCount(assignment.id())).isOne();
        }
        assertThat(starts).hasSize(2).containsOnly(starts.get(0));
        assertThat(replays).hasSize(2).containsOnly(replays.get(0));
        assertThat(replays.get(0)).isPositive().isLessThan(starts.get(0));
    }

    private JsonNode measureAssignedScenarioStart(Persona learner, AssignedScenarioFixture assignment,
            UUID key, List<Long> measurements) {
        var transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return transaction.execute(status -> {
            long connection = sql.queryForObject("SELECT CONNECTION_ID()", Long.class);
            var observer = admin();
            long before = statementCount(observer, connection);
            try {
                var result = body(command(learner, assignment.path(), key, assignment.startBody()), 200);
                measurements.add(statementCount(observer, connection) - before);
                return result;
            } catch (Exception failure) {
                throw new AssertionError("Could not measure the assigned scenario HTTP request", failure);
            }
        });
    }

    private static long statementCount(JdbcTemplate observer, long connection) {
        return observer.queryForObject("""
                SELECT SUM(e.COUNT_STAR)
                FROM performance_schema.threads t
                JOIN performance_schema.events_statements_summary_by_thread_by_event_name e USING (THREAD_ID)
                WHERE t.PROCESSLIST_ID=? AND e.EVENT_NAME LIKE 'statement/sql/%'
                """, Long.class, connection);
    }

    private void assertStartProblem(MvcResult result, int status, String code) throws Exception {
        var problem = body(result, status);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(problem.path("code").asText()).isEqualTo(code);
        var detail = result.getRequest().getRequestURI().contains("/activities/")
                ? "Completion activity request could not be processed" : "Assigned scenario could not be started";
        assertThat(problem.path("detail").asText()).isEqualTo(detail);
    }

    private int assignedReceiptCount(UUID assignment) {
        return sql.queryForObject("""
                SELECT COUNT(*) FROM attempt_command_receipt WHERE context_id=UUID_TO_BIN(?) AND operation='START'
                """, Integer.class, assignment.toString());
    }

    @Test
    void assignedScenarioDefaultsToOptionalAnswersAndRejectsFirstStartAtClose() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var lateLearner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var assignment = publishAssignedScenario(teacher, 3, null, false, learner, lateLearner);
        var terminal = reachAssignedScenarioTerminal(assignment, learner);
        var unconfirmed = json.createObjectNode().put("expectedStateVersion", terminal.accepted().path("stateVersion").asLong())
                .put("completionConfirmed", false);
        assertThat(body(command(learner, terminal.submitPath(), UUID.randomUUID(), unconfirmed), 422).path("code").asText())
                .isEqualTo("SUBMISSION_CONFIRMATION_REQUIRED");
        assertThat(fresh(() -> sql.queryForObject("""
                SELECT COUNT(*) FROM attempt_submission WHERE attempt_id=UUID_TO_BIN(?)
                """, Integer.class, terminal.attempt().toString()))).isZero();

        var key = UUID.randomUUID();
        var confirmed = unconfirmed.deepCopy().put("completionConfirmed", true);
        var submitted = body(command(learner, terminal.submitPath(), key, confirmed), 200);
        assertThat(body(command(learner, terminal.submitPath(), key, confirmed), 200))
                .isEqualTo(((ObjectNode) submitted).deepCopy().put("replayed", true));
        var submission = uuid(submitted, "submissionId");
        var result = beans.getBean(AutomaticResultService.class).finalizeSubmission(submission);
        assertThat(result.score().earned()).isOne();
        assertThat(result.score().possible()).isEqualTo(2);
        assertThat(result.items()).extracting(item -> item.formItemId().toString())
                .containsExactly(terminal.firstItem(), terminal.secondItem());

        try {
            for (var at : List.of(terminal.deadline(), terminal.deadline().plus(1, ChronoUnit.MICROS))) {
                CLOCK.at(at);
                var firstStart = body(command(lateLearner, assignment.path(), UUID.randomUUID(), assignment.startBody()), 409);
                assertThat(firstStart.path("code").asText()).isEqualTo("START_ENTRY_CLOSED");
            }
            assertThat(assignedCount(assignment.id())).isOne();
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM attempt_command_receipt WHERE context_id=UUID_TO_BIN(?)
                    AND user_id=UUID_TO_BIN(?) AND operation='START'
                    """, Integer.class, assignment.id().toString(), lateLearner.id().toString()))).isZero();
        } finally {
            CLOCK.at(null);
        }
    }

    @ParameterizedTest(name = "assigned scenario terminal race, submit locks first = {0}")
    @ValueSource(booleans = {true, false})
    void assignedScenarioSubmitAndExpiryCommitOneTerminalOutcome(boolean submitFirst) throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var assignment = publishAssignedScenario(teacher, 3, null, false, learner);
        var terminal = reachAssignedScenarioTerminal(assignment, learner);
        var submission = raceSubmitAndExpiry(learner, terminal.attempt(), terminal.accepted(), terminal.deadline(), submitFirst);
        assertTerminal(terminal.attempt(), submission, terminal.accepted(), terminal.firstItem(),
                1, submitFirst, terminal.deadline());
    }

    private record TerminalScenario(UUID attempt, JsonNode accepted, String firstItem, String secondItem, Instant deadline) {
        String submitPath() { return "/api/v2/attempts/" + attempt + "/submit"; }
    }

    private TerminalScenario reachAssignedScenarioTerminal(AssignedScenarioFixture assignment, Persona learner) throws Exception {
        var started = body(command(learner, assignment.path(), UUID.randomUUID(), assignment.startBody()), 200);
        var attempt = uuid(started, "attemptId");
        var path = "/api/v2/attempts/" + attempt;
        var opening = body(request(learner, get(path), null), 200);
        String firstItem = opening.at("/branchProgress/currentFormItemId").asText();
        var accepted = body(command(learner, path + "/responses", UUID.randomUUID(),
                scenarioResponse(firstItem, started.path("stateVersion").asLong())), 200);
        var advance = json.createObjectNode().put("expectedFormVersion", 1)
                .put("expectedStateVersion", accepted.path("stateVersion").asLong());
        var next = body(command(learner, path + "/branch-progress/next", UUID.randomUUID(), advance), 200);
        assertThat(next.path("outcome").asText()).isEqualTo("APPENDED");
        String secondItem = uuid(next, "formItemId").toString();
        var terminal = body(command(learner, path + "/branch-progress/next", UUID.randomUUID(),
                advance.put("expectedFormVersion", next.path("formVersion").asLong())), 200);
        assertThat(terminal.path("outcome").asText()).isEqualTo("TERMINAL_READY");
        return new TerminalScenario(attempt, accepted, firstItem, secondItem, Instant.parse(started.path("deadline").asText()));
    }

    private AssignedScenarioFixture publishAssignedScenario(Persona teacher, int questions, UUID organization,
            Persona... learners) throws Exception {
        return publishAssignedScenario(teacher, questions, organization, true, learners);
    }

    private AssignedScenarioFixture publishAssignedScenario(Persona teacher, int questions, UUID organization,
            boolean requireAllAnswers, Persona... learners) throws Exception {
        var draft = draft(teacher, questions, QuestionType.TRUE_FALSE);
        var flat = publishBody(teacher, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var scenario = scenarioCommand(flat);
        var published = body(request(teacher, post(SCENARIOS, draft.id()), scenario), 200);
        return assignScenario(teacher, uuid(published, "revisionId"), uuid(scenario, "entryNodeId"),
                organization, requireAllAnswers, learners);
    }

    private AssignedScenarioFixture assignScenario(Persona teacher, UUID revision, UUID entry, UUID organization,
            Persona... learners) throws Exception {
        return assignScenario(teacher, revision, entry, organization, true, learners);
    }

    private AssignedScenarioFixture assignScenario(Persona teacher, UUID revision, UUID entry, UUID organization,
            boolean requireAllAnswers, Persona... learners) throws Exception {
        var assignment = UUID.randomUUID();
        var roster = UUID.randomUUID();
        var deadline = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(3_600);
        var draftRequest = assignedScenarioDraft(assignment, revision, roster, learners[0].id(), deadline);
        if (!requireAllAnswers) ((ObjectNode) draftRequest.at("/configuration/policy/scenario")).remove("requireAllAnswers");
        var configuration = (ObjectNode) draftRequest.path("configuration");
        if (organization != null) {
            configuration.putObject("scope").put("kind", "ORGANIZATION").put("organizationId", organization.toString());
        }
        var members = ((ObjectNode) configuration.path("audience")).putArray("memberIds");
        for (var learner : learners) {
            members.add(learner.id().toString());
            allowScenarioAssignment(assignment, teacher.id(), learner.id(), roster, revision, organization);
        }
        var saved = body(request(teacher, post("/api/v1/assignments/drafts"), draftRequest), 201);
        var assigned = body(command(teacher, "/api/v1/assignments/" + assignment + "/publish",
                UUID.randomUUID(), json.createObjectNode().put("expectedVersion", saved.path("version").asLong())), 200);
        var startBody = json.createObjectNode().put("publicationId", assigned.path("publicationId").asText())
                .put("publicationNumber", assigned.path("publicationNumber").asInt());
        return new AssignedScenarioFixture(assignment, revision, entry, startBody);
    }

    private record AssignedScenarioFixture(UUID id, UUID revision, UUID entry, ObjectNode startBody) {
        String path() { return "/api/v2/attempts/assignments/" + id; }
    }

    private ObjectNode assignedScenarioDraft(UUID assignment, UUID revision, UUID roster, UUID member, Instant deadline) {
        var command = json.createObjectNode().put("assignmentId", assignment.toString()).put("commandId", UUID.randomUUID().toString());
        var configuration = command.putObject("configuration");
        configuration.putObject("scope").put("kind", "PERSONAL");
        configuration.put("quizRevisionId", revision.toString()).put("contentSchemaVersion", 4);
        configuration.putObject("policy").put("schemaVersion", 1).put("presetId", "ASSIGNED_SCENARIO").put("presetVersion", 1)
                .putObject("scenario").put("attemptLimit", 1).put("requireAllAnswers", true);
        configuration.putObject("audience").put("schemaVersion", 1).put("kind", "ROSTER")
                .put("sourceVersionId", roster.toString()).putArray("memberIds").add(member.toString());
        configuration.putObject("availability").put("closesAt", deadline.toString());
        configuration.putObject("capacity");
        configuration.putObject("guests").put("enabled", false).put("displayName", "NONE").put("email", "NONE");
        return command;
    }

    private ObjectNode scenarioResponse(String formItem, long version) {
        var response = json.createObjectNode().put("formItemId", formItem).put("expectedStateVersion", version);
        response.putObject("response").put("type", "TRUE_FALSE").put("answer", true);
        return response;
    }

    private MvcResult command(Persona actor, String path, UUID key, JsonNode command) throws Exception {
        return request(actor, post(path).header("Idempotency-Key", key.toString()), command);
    }

    private void allowScenarioAssignment(UUID assignment, UUID teacher, UUID member, UUID roster, UUID revision) {
        allowScenarioAssignment(assignment, teacher, member, roster, revision, null);
    }

    private void allowScenarioAssignment(UUID assignment, UUID teacher, UUID member, UUID roster, UUID revision,
            UUID organization) {
        allowScenarioAssignment(assignment, teacher, member, roster, revision, organization, teacher);
    }

    private void allowScenarioAssignment(UUID assignment, UUID teacher, UUID member, UUID roster, UUID revision,
            UUID organization, UUID sourceOwner) {
        sql.execute("""
                CREATE TABLE IF NOT EXISTS fixture_scenario_assignment (
                    assignment_id BINARY(16) NOT NULL, teacher BINARY(16) NOT NULL,
                    member_id BINARY(16) NOT NULL, roster BINARY(16) NOT NULL, revision BINARY(16) NOT NULL,
                    organization_id BINARY(16), source_owner BINARY(16) NOT NULL,
                    current_access BOOLEAN NOT NULL, PRIMARY KEY (assignment_id, member_id)
                ) ENGINE=InnoDB
                """);
        sql.execute("""
                CREATE TABLE IF NOT EXISTS fixture_formal_restore_operator (
                    assignment_id BINARY(16) NOT NULL, operator_id BINARY(16) NOT NULL,
                    PRIMARY KEY (assignment_id,operator_id)
                ) ENGINE=InnoDB
                """);
        sql.update("""
                INSERT INTO fixture_scenario_assignment VALUES
                (UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),TRUE)
                """, assignment.toString(), teacher.toString(), member.toString(), roster.toString(), revision.toString(),
                Objects.toString(organization, null), sourceOwner.toString());
    }

    private void enrollScenarioOrganization(UUID user, UUID organization) {
        sql.execute("""
                CREATE TABLE IF NOT EXISTS fixture_scenario_organization (
                    user_id BINARY(16) NOT NULL, organization_id BINARY(16) NOT NULL,
                    PRIMARY KEY (user_id, organization_id)
                ) ENGINE=InnoDB
                """);
        assertThat(sql.update("INSERT INTO fixture_scenario_organization VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?))",
                user.toString(), organization.toString())).isOne();
    }

    private static boolean scenarioOrganizationMember(JdbcTemplate sql, UUID user, UUID organization) {
        return !sql.query("""
                SELECT 1 FROM fixture_scenario_organization
                WHERE user_id=UUID_TO_BIN(?) AND organization_id=UUID_TO_BIN(?) FOR SHARE
                """, (row, index) -> true, user.toString(), organization.toString()).isEmpty();
    }

    @Test
    void scenarioPublishesAndPreviewsExactRevisionWithoutAssessmentWrites() throws Exception {
        var author = author("QUIZ_UPDATE");
        var otherAuthor = author("QUIZ_UPDATE");
        var learner = persona("ATTEMPT_CREATE");
        var draft = draft(author, 3, QuestionType.MCQ_SINGLE);
        var flat = publishBody(author, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var baseline = state(draft.id());
        var command = scenarioCommand(flat);
        var published = body(request(author, post(SCENARIOS, draft.id()), command), 200);
        UUID revision = uuid(published, "revisionId");
        assertThat(published.path("revisionSchemaVersion").asInt()).isEqualTo(4);
        assertThat(published.path("replayed").asBoolean()).isFalse();
        assertThat(state(draft.id())).isEqualTo(baseline);

        var start = json.createObjectNode();
        start.putArray("steps");
        var entry = scenarioPreview(author, draft.id(), revision, start);
        var options = entry.at("/currentItem/content/options");
        assertThat(options).hasSize(2);
        assertThat(options.get(0).path("text").asText()).isEqualTo("Paris");
        assertThat(options.get(1).path("text").asText()).isEqualTo("London");
        assertThat(entry.toString()).doesNotContain("correct", "correctOptionId", "sourceKey");
        var correct = scenarioAnswer(command, options.get(0).path("id").asText());
        var incorrect = scenarioAnswer(command, options.get(1).path("id").asText());
        var advanced = scenarioPreview(author, draft.id(), revision, correct);
        var fallback = scenarioPreview(author, draft.id(), revision, incorrect);
        assertThat(advanced.at("/currentItem/nodeId").asText()).isEqualTo(command.at("/nodes/1/id").asText());
        assertThat(fallback.at("/currentItem/nodeId").asText()).isEqualTo(command.at("/nodes/2/id").asText());
        assertThat(advanced.at("/path/0")).isEqualTo(command.path("entryNodeId"));

        var terminal = correct.deepCopy();
        terminal.withArray("steps").addObject().set("nodeId", advanced.at("/currentItem/nodeId"));
        var finished = scenarioPreview(author, draft.id(), revision, terminal);
        assertThat(finished.path("terminal").asBoolean()).isTrue();
        assertThat(finished.has("currentItem")).isFalse();
        var wrongRoute = correct.deepCopy();
        wrongRoute.withArray("steps").addObject().set("nodeId", fallback.at("/currentItem/nodeId"));
        scenarioProblem(request(author, post(SCENARIO_PREVIEW, draft.id(), revision), wrongRoute), 422, "INVALID_PREVIEW_STEP");
        var missingAnswer = json.createObjectNode();
        missingAnswer.putArray("steps").addObject().set("nodeId", command.path("entryNodeId"));
        scenarioProblem(request(author, post(SCENARIO_PREVIEW, draft.id(), revision), missingAnswer), 422, "INVALID_PREVIEW_STEP");
        var wrongOption = scenarioAnswer(command, advanced.at("/currentItem/content/options/0/id").asText());
        scenarioProblem(request(author, post(SCENARIO_PREVIEW, draft.id(), revision), wrongOption), 422, "INVALID_PREVIEW_STEP");

        for (var denied : List.of(otherAuthor, learner)) {
            scenarioProblem(request(denied, post(SCENARIOS, draft.id()), command), 404, "UNAVAILABLE");
            scenarioProblem(request(denied, post(SCENARIO_PREVIEW, draft.id(), revision), correct), 404, "UNAVAILABLE");
        }
        expect(request(null, post(SCENARIO_PREVIEW, draft.id(), revision), correct), 401);
        var reversed = new ArrayList<>(draft.questions());
        Collections.reverse(reversed);
        var edited = publishBody(author, draft.id(), UUID.randomUUID(), 1, reversed);
        var replacement = body(request(author, post(SCENARIOS, draft.id()), scenarioCommand(edited)), 200);
        assertThat(uuid(replacement, "revisionId")).isNotEqualTo(revision);
        assertThat(scenarioPreview(author, draft.id(), revision, correct)).isEqualTo(advanced);
        var replay = body(request(author, post(SCENARIOS, draft.id()), command), 200);
        assertThat(uuid(replay, "revisionId")).isEqualTo(revision);
        assertThat(replay.path("replayed").asBoolean()).isTrue();
        var changed = command.deepCopy();
        ((ObjectNode) changed.at("/edges/0/condition")).put("score", "NOT_FULL_CREDIT");
        scenarioProblem(request(author, post(SCENARIOS, draft.id()), changed), 409, "COMMAND_CONFLICT");
        scenarioProblem(request(author, post(SCENARIOS, draft.id()),
                command.deepCopy().put("commandId", UUID.randomUUID().toString())), 409, "STALE_PUBLICATION");
        assertThat(fresh(() -> count("attempts", draft.id()))).isZero();
        assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isEqualTo(2);

        // The same valid actor and payload are denied when the current source is no longer usable.
        fresh(() -> sql.update("UPDATE questions SET is_deleted=TRUE WHERE id=UUID_TO_BIN(?)", draft.questions().get(0).toString()));
        scenarioProblem(request(author, post(SCENARIOS, draft.id()), command), 404, "UNAVAILABLE");
        scenarioProblem(request(author, post(SCENARIO_PREVIEW, draft.id(), revision), correct), 404, "UNAVAILABLE");
    }

    @Test
    void scenarioVersionTwoUsesCommittedOccurrencesAndExcludesRoutingChoiceFromTheGrade(
            org.junit.jupiter.api.TestReporter reporter) throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var anna = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var outsider = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var draft = draft(teacher, 1, QuestionType.MCQ_MULTI);
        var flat = publishBody(teacher, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var questionRevision = flat.at("/questionRevisionIds/0").asText();
        var options = fresh(() -> sql.queryForList("""
                SELECT LOWER(BIN_TO_UUID(id)) FROM question_option_revisions
                WHERE question_revision_id=UUID_TO_BIN(?) ORDER BY authored_position
                """, String.class, questionRevision));
        assertThat(options).hasSize(3);
        var program = UUID.randomUUID().toString();
        var design = UUID.randomUUID().toString();
        var nodeIds = java.util.stream.IntStream.range(0, 7).mapToObj(i -> UUID.randomUUID().toString()).toList();
        var graph = json.createObjectNode().put("version", 2)
                .put("baseRevisionId", flat.path("quizRevisionId").asText())
                .put("expectedPublicationVersion", flat.path("publicationVersion").asLong())
                .put("entryNodeId", nodeIds.get(0)).put("commandId", UUID.randomUUID().toString());
        var nodes = graph.putArray("nodes");
        for (int index = 0; index < nodeIds.size(); index++) {
            var node = nodes.addObject().put("id", nodeIds.get(index));
            if (index == 1) {
                var choices = node.put("type", "ITEM").putObject("routingChoice").put("prompt", "Choose a study track").putArray("options");
                choices.addObject().put("id", program).put("text", "Programming");
                choices.addObject().put("id", design).put("text", "Design");
            } else if (index >= 5) node.put("type", "TERMINAL");
            else node.put("type", "ITEM").put("questionRevisionId", questionRevision);
        }
        var edges = graph.putArray("edges");
        scenarioEdge(edges, nodeIds, 0, 1);
        var track = scenarioEdge(edges, nodeIds, 1, 2).putObject("condition").put("version", 2)
                .putObject("predicate").put("type", "GROUP").put("operator", "ALL").putArray("predicates");
        track.add(scenarioSelection(nodeIds.get(1), "IS", program));
        track.addObject().put("type", "POINTS").put("operator", "GTE").put("points", 0);
        scenarioEdge(edges, nodeIds, 1, 3);
        scenarioEdge(edges, nodeIds, 2, 4);
        scenarioEdge(edges, nodeIds, 3, 4);
        var all = scenarioEdge(edges, nodeIds, 4, 5).putObject("condition").put("version", 2)
                .putObject("predicate").put("type", "GROUP").put("operator", "ALL").putArray("predicates");
        all.add(scenarioSelection(nodeIds.get(1), "IS", program));
        all.add(scenarioSelection(nodeIds.get(4), "ALL", options.get(0), options.get(1)));
        all.addObject().put("type", "POINTS").put("operator", "GTE").put("points", 3);
        scenarioEdge(edges, nodeIds, 4, 6);

        var noScoredEntry = graph.deepCopy();
        ((ObjectNode) noScoredEntry.at("/nodes/0")).remove("questionRevisionId");
        ((ObjectNode) noScoredEntry.at("/nodes/0")).set("routingChoice", graph.at("/nodes/1/routingChoice"));
        scenarioProblem(request(teacher, post(SCENARIOS, draft.id()), noScoredEntry), 422, "INVALID_CONDITION_SOURCE");
        var foreignOption = graph.deepCopy();
        ((com.fasterxml.jackson.databind.node.ArrayNode) foreignOption.at("/edges/1/condition/predicate/predicates/0/optionIds"))
                .set(0, json.getNodeFactory().textNode(UUID.randomUUID().toString()));
        scenarioProblem(request(teacher, post(SCENARIOS, draft.id()), foreignOption), 422, "INVALID_CONDITION");
        assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isZero();

        all.add(scenarioSelection(nodeIds.get(0), "ALL", options.get(0), options.get(1)));
        var published = body(request(teacher, post(SCENARIOS, draft.id()), graph), 200);
        var revision = uuid(published, "revisionId");
        assertThat(body(request(teacher, post(SCENARIOS, draft.id()), graph), 200).path("replayed").asBoolean()).isTrue();
        var correct = json.createObjectNode().put("type", "MCQ_MULTI");
        correct.putArray("selectedOptionIds").add(options.get(1)).add(options.get(0));
        var partial = correct.deepCopy();
        partial.putArray("selectedOptionIds").add(options.get(0));
        for (boolean programming : List.of(true, false)) {
            for (boolean threePoints : List.of(true, false)) {
                var preview = json.createObjectNode();
                var steps = preview.putArray("steps");
                steps.addObject().put("nodeId", nodeIds.get(0)).set("response", correct);
                steps.addObject().put("nodeId", nodeIds.get(1)).putObject("response").put("type", "MCQ_SINGLE")
                        .put("selectedOptionId", programming ? program : design);
                steps.addObject().put("nodeId", nodeIds.get(programming ? 2 : 3))
                        .set("response", threePoints ? correct : partial);
                steps.addObject().put("nodeId", nodeIds.get(4)).set("response", correct);
                var path = scenarioPreview(teacher, draft.id(), revision, preview).path("path");
                assertThat(path).hasSize(5);
                assertThat(path.get(4).asText()).isEqualTo(nodeIds.get(programming && threePoints ? 5 : 6));
            }
        }

        var assignment = UUID.randomUUID();
        var roster = UUID.randomUUID();
        allowScenarioAssignment(assignment, teacher.id(), anna.id(), roster, revision);
        var saved = body(request(teacher, post("/api/v1/assignments/drafts"),
                assignedScenarioDraft(assignment, revision, roster, anna.id(), Instant.now().plusSeconds(3_600).truncatedTo(ChronoUnit.SECONDS))), 201);
        var assigned = body(command(teacher, "/api/v1/assignments/" + assignment + "/publish",
                UUID.randomUUID(), json.createObjectNode().put("expectedVersion", saved.path("version").asLong())), 200);
        var start = body(command(anna, "/api/v2/attempts/assignments/" + assignment, UUID.randomUUID(),
                json.createObjectNode().put("publicationId", assigned.path("publicationId").asText())
                        .put("publicationNumber", assigned.path("publicationNumber").asInt())), 200);
        var attempt = uuid(start, "attemptId");
        var attemptPath = "/api/v2/attempts/" + attempt;
        var advancePath = attemptPath + "/branch-progress/next";
        expect(request(outsider, get(attemptPath), null), 404);
        String historyPath = attemptPath + "/branch-history";
        String graphPath = "/api/v1/quizzes/" + draft.id() + "/publications/scenarios/" + revision + "/graph";
        createScenarioInspectionGrants();
        var graphFirst = request(teacher, get(graphPath).param("limit", "2"), null);
        assertThat(graphFirst.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(body(graphFirst, 200).path("nodes")).hasSize(2);
        assertThat(body(request(teacher, get(graphPath).param("limit", "2.5"), null), 400).path("code").asText())
                .isEqualTo("SCENARIO_INSPECTION_INVALID_PAGE");
        var graphTail = body(request(teacher, get(graphPath).param("offset", "2"), null), 200);
        assertThat(graphTail.path("nodes")).hasSize(5);
        assertThat(graphTail.path("edges")).hasSize(7);
        assertThat(graphTail.path("edges").findValuesAsText("type")).contains("DEFAULT", "CONDITIONAL");
        assertThat(graphTail.path("edges").findValuesAsText("operator")).contains("GTE", "ALL", "IS");
        expect(request(teacher, get(historyPath), null), 404);
        expect(request(anna, get(graphPath), null), 404);
        expect(request(anna, get(historyPath), null), 404);
        expect(request(null, get(historyPath), null), 401);
        allowScenarioInspection(teacher.id(), assignment, anna.id(), UUID.randomUUID());
        expect(request(teacher, get(historyPath), null), 404);
        allowScenarioInspection(teacher.id(), assignment, anna.id(), null);
        var initialHistory = body(request(teacher, get(historyPath), null), 200);
        assertThat(initialHistory.path("through").asInt()).isOne();
        assertThat(initialHistory.path("progress").asText()).isEqualTo("WAITING_FOR_ANSWER");
        var scoredItems = new ArrayList<String>();
        var advanceReads = new ArrayList<Wire>();
        long stateVersion = start.path("stateVersion").asLong();
        for (int index = 0; index < 4; index++) {
            var view = body(request(anna, get(attemptPath), null), 200);
            var item = view.at("/branchProgress/currentFormItemId").asText();
            assertThat(item).isNotBlank();
            assertThat(view.toString()).doesNotContain(nodeIds.get(3), nodeIds.get(6), "GTE", "selectedOptionIds");
            var answer = index == 1 ? json.createObjectNode().put("type", "MCQ_SINGLE").put("selectedOptionId", program)
                    : correct.deepCopy();
            var response = json.createObjectNode().put("formItemId", item).put("expectedStateVersion", stateVersion);
            response.set("response", answer);
            if (index == 0 || index == 1 || index == 3) {
                assertThat(view.at("/branchProgress/canAdvance").asBoolean()).isFalse();
                var missing = json.createObjectNode().put("expectedFormVersion", index + 1).put("expectedStateVersion", stateVersion);
                assertThat(body(command(anna, advancePath, UUID.randomUUID(), missing), 409).path("code").asText())
                        .isEqualTo("BRANCH_ANSWER_REQUIRED");
                assertThat(body(request(teacher, get(historyPath), null), 200).path("progress").asText())
                        .isEqualTo("WAITING_FOR_ANSWER");
            }
            if (index == 1) {
                var forged = response.deepCopy();
                ((ObjectNode) forged.path("response")).put("selectedOptionId", options.get(0));
                assertThat(body(command(anna, attemptPath + "/responses", UUID.randomUUID(), forged), 422).path("code").asText())
                        .isEqualTo("RESPONSE_INVALID_INPUT");
            } else scoredItems.add(item);
            var answerKey = UUID.randomUUID();
            var accepted = body(command(anna, attemptPath + "/responses", answerKey, response), 200);
            assertThat(body(command(anna, attemptPath + "/responses", answerKey, response), 200).path("replayed").asBoolean()).isTrue();
            stateVersion = accepted.path("stateVersion").asLong();
            if (index == 0) {
                assertThat(body(request(teacher, get(historyPath), null), 200).path("progress").asText())
                        .isEqualTo("IN_PROGRESS");
                assertThat(body(request(anna, get(attemptPath), null), 200).at("/branchProgress/canAdvance").asBoolean())
                        .isTrue();
            }
            var nextKey = UUID.randomUUID();
            var advance = json.createObjectNode().put("expectedFormVersion", index + 1).put("expectedStateVersion", stateVersion);
            if (index == 3) {
                var tx = new TransactionTemplate(transactions);
                tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
                tx.executeWithoutResult(status -> {
                    try {
                        assertThat(body(command(anna, advancePath, nextKey, advance), 200)
                                .path("outcome").asText()).isEqualTo("TERMINAL_READY");
                    } catch (Exception failure) {
                        throw new AssertionError("Expected the real advance to reach its decision write", failure);
                    }
                    assertThat(scenarioDecisionCount(nextKey)).isOne();
                    status.setRollbackOnly();
                });
                assertThat(fresh(() -> scenarioDecisionCount(nextKey))).isZero();
            }
            var measuring = index == 1 || index == 3;
            if (measuring) faults.branchEvidenceReads = new ArrayList<>();
            JsonNode receipt;
            try {
                receipt = body(command(anna, advancePath, nextKey, advance), 200);
                if (measuring) {
                    assertThat(faults.branchEvidenceReads).hasSize(2);
                    var answers = faults.branchEvidenceReads.get(0);
                    var questions = faults.branchEvidenceReads.get(1);
                    advanceReads.add(new Wire(answers.statements() + questions.statements(),
                            answers.rows() + questions.rows(), answers.bytes() + questions.bytes()));
                }
            } finally {
                faults.branchEvidenceReads = null;
            }
            assertThat(body(command(anna, advancePath, nextKey, advance), 200)).isEqualTo(receipt);
            assertThat(receipt.path("outcome").asText()).isEqualTo(index == 3 ? "TERMINAL_READY" : "APPENDED");
        }
        assertThat(advanceReads).hasSize(2).extracting(Wire::statements).containsOnly(advanceReads.get(0).statements());
        assertThat(advanceReads.get(1).rows()).isGreaterThan(advanceReads.get(0).rows());
        reporter.publishEntry("extendedAdvanceReads", "Two and four delivered items: " + advanceReads);
        var durable = fresh(() -> sql.queryForMap("""
                SELECT LOWER(BIN_TO_UUID(d.target_node_id)) AS target, d.earlier_answer_count AS previous
                FROM attempt_branch_decision d JOIN attempt_branch_path p ON p.form_id=d.form_id
                WHERE p.attempt_id=UUID_TO_BIN(?) AND d.expected_form_version=4
                """, attempt.toString()));
        assertThat(durable).containsEntry("target", nodeIds.get(5)).containsEntry("previous", 3);
        var beforeSubmit = body(request(teacher, get(historyPath).param("limit", "2"), null), 200);
        assertThat(beforeSubmit.path("progress").asText()).isEqualTo("TERMINAL_READY");
        assertThat(beforeSubmit.path("through").asInt()).isEqualTo(5);
        var continuation = get(historyPath).param("offset", beforeSubmit.path("nextOffset").asText())
                .param("through", beforeSubmit.path("through").asText());
        var lastPage = body(request(teacher, continuation, null), 200);
        faults.scenarioInspectionReads = new ArrayList<>();
        try {
            body(request(teacher, get(historyPath).param("limit", "1"), null), 200);
            body(request(teacher, get(historyPath).param("limit", "5"), null), 200);
            var reads = faults.scenarioInspectionReads;
            assertThat(reads).hasSize(2).extracting(Wire::statements).containsOnly(reads.get(0).statements());
            assertThat(reads.get(1).rows()).isGreaterThan(reads.get(0).rows());
            reporter.publishEntry("scenarioInspectionReads", "One and five committed decisions: " + reads);
        } finally {
            faults.scenarioInspectionReads = null;
        }
        assertThat(lastPage.at("/decisions/2/toNodeId").asText()).isEqualTo(nodeIds.get(5));
        assertThat(lastPage.at("/decisions/2/transitions/0/edgeId").asText()).isEqualTo(graph.at("/edges/5/id").asText());
        assertThat(lastPage.at("/decisions/2/evidence")).hasSize(4);
        assertThat(lastPage.toString()).doesNotContain(nodeIds.get(3), nodeIds.get(6), "selectedOptionIds", "predicate");
        assertThat(lastPage.path("nextOffset").isNull()).isTrue();
        var auditCount = fresh(() -> scenarioHistoryAuditCount(attempt));
        assertThat(auditCount).isPositive();
        faults.rejectScenarioAudit = true;
        try {
            var failure = body(request(teacher, get(historyPath), null), 503);
            assertThat(failure.path("code").asText()).isEqualTo("SCENARIO_INSPECTION_TEMPORARILY_UNAVAILABLE");
            assertThat(failure.toString()).doesNotContain(nodeIds.get(5), "decisions");
            assertThat(faults.scenarioAuditReached).isTrue();
        } finally {
            faults.rejectScenarioAudit = false;
            faults.scenarioAuditReached = false;
        }
        assertThat(fresh(() -> scenarioHistoryAuditCount(attempt))).isEqualTo(auditCount);
        verifyScenarioAuditTransactionParticipation(teacher, attempt, historyPath, auditCount);
        revokeScenarioInspectionDuringRead(teacher, assignment, attempt, historyPath, auditCount);
        expect(request(teacher, get(historyPath).param("offset", "2").param("through", "5"), null), 404);
        assertThat(fresh(() -> scenarioHistoryAuditCount(attempt))).isEqualTo(auditCount + 1);
        allowScenarioInspection(teacher.id(), assignment, anna.id(), null);
        var replacement = graph.deepCopy().put("commandId", UUID.randomUUID().toString());
        var replacementRevision = uuid(body(request(teacher, post(SCENARIOS, draft.id()), replacement), 200), "revisionId");
        assertThat(replacementRevision).isNotEqualTo(revision);
        assertThat(body(request(teacher, get(historyPath), null), 200).path("revisionId").asText()).isEqualTo(revision.toString());
        var done = body(command(anna, attemptPath + "/submit", UUID.randomUUID(),
                json.createObjectNode().put("expectedStateVersion", stateVersion).put("completionConfirmed", true)), 200);
        assertThat(body(request(teacher, get(historyPath), null), 200).path("progress").asText()).isEqualTo("SUBMITTED");
        var finalizer = beans.getBean(AutomaticResultService.class);
        var submission = uuid(done, "submissionId");
        var grade = finalizer.finalizeSubmission(submission);
        assertThat(grade.score().earned()).isEqualTo(3);
        assertThat(grade.score().possible()).isEqualTo(3);
        assertThat(grade.items()).extracting(item -> item.formItemId().toString()).containsExactlyElementsOf(scoredItems);
        assertThat(finalizer.finalizeSubmission(submission)).isEqualTo(grade);
        assertThat(body(request(anna, get(attemptPath), null), 200).has("result")).isFalse();
        var pendingReview = body(request(anna, get(attemptPath + "/review"), null), 409);
        assertThat(pendingReview.toString()).doesNotContain(nodeIds.get(3), nodeIds.get(6), "selectedOptionIds");
        sql.update("""
                DELETE e FROM attempt_branch_edge e JOIN attempt_branch_decision d USING(form_id,decision_id)
                JOIN attempt_branch_path p ON p.form_id=d.form_id
                WHERE p.attempt_id=UUID_TO_BIN(?) AND d.expected_form_version=4 AND e.edge_position=0
                """, attempt.toString());
        var corrupt = body(request(teacher, get(historyPath).param("limit", "1"), null), 409);
        assertThat(corrupt.path("code").asText()).isEqualTo("SCENARIO_INSPECTION_EVIDENCE_UNAVAILABLE");
        assertThat(corrupt.has("decisions")).isFalse();
    }

    private void verifyScenarioAuditTransactionParticipation(Persona teacher, UUID attempt, String historyPath, int auditCount) {
        sql.execute("CREATE TABLE IF NOT EXISTS fixture_scenario_tx_marker (id BINARY(16) PRIMARY KEY) ENGINE=InnoDB");
        var caller = new TransactionTemplate(transactions);
        caller.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        caller.executeWithoutResult(status -> {
            try {
                body(request(teacher, get(historyPath), null), 200);
            } catch (Exception unexpected) {
                throw new AssertionError("Expected the authorized read to join the caller", unexpected);
            }
            assertThat(scenarioHistoryAuditCount(attempt)).isEqualTo(auditCount + 1);
            status.setRollbackOnly();
        });
        assertThat(fresh(() -> scenarioHistoryAuditCount(attempt))).isEqualTo(auditCount);

        for (int isolation : List.of(TransactionDefinition.ISOLATION_REPEATABLE_READ, TransactionDefinition.ISOLATION_READ_COMMITTED)) {
            String marker = UUID.randomUUID().toString();
            var outer = new TransactionTemplate(transactions);
            outer.setIsolationLevel(isolation);
            boolean compatible = isolation == TransactionDefinition.ISOLATION_READ_COMMITTED;
            faults.rejectScenarioAudit = compatible;
            try {
                assertThatThrownBy(() -> outer.executeWithoutResult(status -> {
                    assertThat(sql.update("INSERT INTO fixture_scenario_tx_marker VALUES(UUID_TO_BIN(?))", marker)).isOne();
                    try {
                        var failure = body(request(teacher, get(historyPath), null), 503);
                        assertThat(failure.path("code").asText()).isEqualTo("SCENARIO_INSPECTION_TEMPORARILY_UNAVAILABLE");
                    } catch (Exception unexpected) {
                        throw new AssertionError("Expected the inspection to return a bounded HTTP failure", unexpected);
                    }
                    assertThat(faults.scenarioAuditReached).isEqualTo(compatible);
                    assertThat(status.isRollbackOnly()).isTrue();
                })).isInstanceOf(org.springframework.transaction.UnexpectedRollbackException.class);
                assertThat(fresh(() -> sql.queryForObject("SELECT COUNT(*) FROM fixture_scenario_tx_marker WHERE id=UUID_TO_BIN(?)",
                        Integer.class, marker))).isZero();
                assertThat(fresh(() -> scenarioHistoryAuditCount(attempt))).isEqualTo(auditCount);
            } finally {
                faults.rejectScenarioAudit = false;
                faults.scenarioAuditReached = false;
            }
        }
    }

    private void revokeScenarioInspectionDuringRead(Persona teacher, UUID assignment, UUID attempt,
                                                    String path, int auditCount) throws Exception {
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var blockingConnection = new java.util.concurrent.atomic.AtomicLong();
        faults.scenarioAuditCheckpoint = () -> {
            blockingConnection.set(sql.queryForObject("SELECT CONNECTION_ID()", Long.class));
            reached.countDown();
            assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
        };
        var workers = Executors.newFixedThreadPool(2);
        try {
            var inspection = workers.submit(() -> request(teacher, get(path), null));
            assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
            var revoke = workers.submit(() -> fresh(() -> sql.update("""
                    UPDATE fixture_scenario_inspection SET allowed=FALSE WHERE assignment_id=UUID_TO_BIN(?)
                    """, assignment.toString())));
            org.awaitility.Awaitility.await().atMost(10, TimeUnit.SECONDS).until(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    JOIN performance_schema.threads b ON b.THREAD_ID=w.BLOCKING_THREAD_ID
                    WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='fixture_scenario_inspection' AND b.PROCESSLIST_ID=?
                    """, Integer.class, blockingConnection.get()) > 0);
            assertThat(fresh(() -> scenarioHistoryAuditCount(attempt))).isEqualTo(auditCount);
            release.countDown();
            body(inspection.get(15, TimeUnit.SECONDS), 200);
            assertThat(revoke.get(15, TimeUnit.SECONDS)).isOne();
        } finally {
            release.countDown();
            workers.shutdownNow();
            faults.scenarioAuditCheckpoint = null;
            assertThat(workers.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void scenarioInspectionAppearsInFullAndGroupedOpenApi() throws Exception {
        var graph = SCENARIOS + "/{revisionId}/graph";
        String history = "/api/v2/attempts/{attemptId}/branch-history";
        for (var spec : List.of("/v3/api-docs", "/v3/api-docs/quizzes", "/v3/api-docs/attempts-v2")) {
            var document = body(request(null, get(spec), null), 200);
            var paths = document.path("paths");
            if (!spec.endsWith("/attempts-v2")) {
                var operation = paths.path(graph).path("get");
                assertThat(operation.path("operationId").asText()).isEqualTo("inspectPublishedScenarioGraph");
                assertScenarioPageParameters(operation, "offset", "limit");
                assertThat(document.at("/components/schemas/InspectedScenarioNode/properties/itemId/type"))
                        .extracting(JsonNode::asText).containsExactlyInAnyOrder("string", "null");
                assertThat(document.at("/components/schemas/QuizScenarioPredicate/oneOf")).hasSize(3);
            } else assertThat(paths.has(graph)).isFalse();
            if (!spec.endsWith("/quizzes")) {
                var operation = paths.path(history).path("get");
                assertThat(operation.path("operationId").asText()).isEqualTo("inspectAssignedScenarioHistory");
                assertScenarioPageParameters(operation, "offset", "limit", "through");
                assertThat(document.at("/components/schemas/HistoryPage/properties/nextOffset/type"))
                        .extracting(JsonNode::asText).containsExactlyInAnyOrder("integer", "null");
                assertThat(operation.at("/responses/503/content/application~1problem+json/schema/$ref").asText())
                        .endsWith("/ScenarioInspectionProblem");
            } else assertThat(paths.has(history)).isFalse();
        }
        assertThat(body(request(null, get("/api/v1/api-summary"), null), 200).toString())
                .contains("/v3/api-docs/quizzes", "/v3/api-docs/attempts-v2");
    }

    private static void assertScenarioPageParameters(JsonNode operation, String... expected) {
        var types = new java.util.HashMap<String, String>();
        for (var parameter : operation.path("parameters")) {
            if ("query".equals(parameter.path("in").asText())) {
                types.put(parameter.path("name").asText(), parameter.at("/schema/type").asText());
            }
        }
        assertThat(types.keySet()).containsExactlyInAnyOrder(expected);
        assertThat(types.values()).containsOnly("integer");
    }

    @Test void scenarioInspectionChecksIndependentOperatorGrantsOnEveryPage() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var operator = persona();
        var organization = UUID.randomUUID();
        enrollScenarioOrganization(teacher.id(), organization);
        enrollScenarioOrganization(learner.id(), organization);
        when(memberships.isMemberOfOrganization(teacher.id(), organization))
                .thenAnswer(call -> scenarioOrganizationMember(sql, teacher.id(), organization));
        var assignment = publishAssignedScenario(teacher, 3, organization, learner);
        var otherAssignment = assignScenario(teacher, assignment.revision(), assignment.entry(), organization, learner);
        var start = body(command(learner, assignment.path(), UUID.randomUUID(), assignment.startBody()), 200);
        var attempt = uuid(start, "attemptId");
        var attemptPath = "/api/v2/attempts/" + attempt;
        var currentItem = body(request(learner, get(attemptPath), null), 200).at("/branchProgress/currentFormItemId").asText();
        var accepted = body(command(learner, attemptPath + "/responses", UUID.randomUUID(),
                scenarioResponse(currentItem, start.path("stateVersion").asLong())), 200);
        body(command(learner, attemptPath + "/branch-progress/next", UUID.randomUUID(), json.createObjectNode()
                .put("expectedFormVersion", 1).put("expectedStateVersion", accepted.path("stateVersion").asLong())), 200);

        String quiz = sql.queryForObject("SELECT BIN_TO_UUID(quiz_id) FROM quiz_revisions WHERE id=UUID_TO_BIN(?)",
                String.class, assignment.revision().toString());
        String graph = "/api/v1/quizzes/" + quiz + "/publications/scenarios/" + assignment.revision() + "/graph";
        String history = attemptPath + "/branch-history";
        createScenarioInspectionGrants();
        expect(request(operator, get(graph), null), 404);
        allowOperatorGraph(operator.id(), quiz, assignment.revision(), SCENARIO_INSTALLATION, organization,
                ExecutionAudit.Purpose.OPERATIONS);
        assertThat(body(request(operator, get(graph), null), 200).path("revisionId").asText())
                .isEqualTo(assignment.revision().toString());
        expect(request(operator, get(history), null), 404);
        allowScenarioInspection(operator.id(), otherAssignment.id(), learner.id(), organization, ExecutionAudit.Purpose.OPERATIONS);
        expect(request(operator, get(history), null), 404);
        allowScenarioInspection(operator.id(), assignment.id(), learner.id(), organization, ExecutionAudit.Purpose.DISPUTE);
        expect(request(operator, get(history), null), 404);

        allowScenarioInspection(operator.id(), assignment.id(), learner.id(), organization, ExecutionAudit.Purpose.OPERATIONS);
        allowOperatorGraph(operator.id(), quiz, assignment.revision(), UUID.randomUUID(), organization, ExecutionAudit.Purpose.OPERATIONS);
        expect(request(operator, get(history), null), 404);
        allowOperatorGraph(operator.id(), quiz, assignment.revision(), SCENARIO_INSTALLATION, UUID.randomUUID(),
                ExecutionAudit.Purpose.OPERATIONS);
        expect(request(operator, get(history), null), 404);
        assertThat(fresh(() -> scenarioHistoryAuditCount(attempt))).isZero();

        allowOperatorGraph(operator.id(), quiz, assignment.revision(), SCENARIO_INSTALLATION, organization,
                ExecutionAudit.Purpose.OPERATIONS);
        var first = body(request(operator, get(history).param("limit", "1"), null), 200);
        assertThat(first.path("nextOffset").asInt()).isOne();
        assertThat(first.path("through").asInt()).isEqualTo(2);
        var audit = fresh(() -> sql.queryForMap("""
                SELECT BIN_TO_UUID(actor_id) actor,BIN_TO_UUID(organization_id) organization,purpose
                FROM execution_audit_fact WHERE resource_id=UUID_TO_BIN(?) AND resource_type='ATTEMPT'
                """, attempt.toString()));
        assertThat(audit).containsEntry("actor", operator.id().toString())
                .containsEntry("organization", organization.toString()).containsEntry("purpose", "OPERATIONS");
        assertThat(sql.update("""
                DELETE FROM fixture_scenario_operator_graph WHERE actor_id=UUID_TO_BIN(?) AND revision_id=UUID_TO_BIN(?)
                """, operator.id().toString(), assignment.revision().toString())).isOne();
        expect(request(operator, get(history).param("offset", "1").param("through", "2"), null), 404);
        assertThat(fresh(() -> scenarioHistoryAuditCount(attempt))).isOne();
    }

    private void allowOperatorGraph(UUID operator, String quiz, UUID revision, UUID installation, UUID organization,
                                    ExecutionAudit.Purpose purpose) {
        assertThat(sql.update("""
                REPLACE INTO fixture_scenario_operator_graph VALUES
                (UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),?)
                """, operator.toString(), quiz, revision.toString(), installation.toString(), organization.toString(),
                purpose.name())).isPositive();
    }

    private int scenarioHistoryAuditCount(UUID attempt) {
        return sql.queryForObject("""
                SELECT COUNT(*) FROM execution_audit_fact f JOIN execution_audit_delivery d ON d.fact_id=f.fact_id
                WHERE f.resource_id=UUID_TO_BIN(?) AND f.operation='PROTECTED_INVESTIGATION'
                """, Integer.class, attempt.toString());
    }

    private void createScenarioInspectionGrants() {
        sql.execute("""
                CREATE TABLE IF NOT EXISTS fixture_scenario_inspection (
                    assignment_id BINARY(16) PRIMARY KEY, actor_id BINARY(16) NOT NULL,
                    learner_id BINARY(16) NOT NULL, organization_id BINARY(16), allowed BOOLEAN NOT NULL,
                    purpose VARCHAR(30) NOT NULL)
                ENGINE=InnoDB
                """);
        sql.execute("""
                CREATE TABLE IF NOT EXISTS fixture_scenario_operator_graph (
                    actor_id BINARY(16) NOT NULL, quiz_id BINARY(16) NOT NULL, revision_id BINARY(16) NOT NULL,
                    installation_id BINARY(16) NOT NULL, organization_id BINARY(16), purpose VARCHAR(30) NOT NULL,
                    PRIMARY KEY (actor_id,revision_id))
                ENGINE=InnoDB
                """);
    }

    private void allowScenarioInspection(UUID teacher, UUID assignment, UUID learner, UUID organization) {
        allowScenarioInspection(teacher, assignment, learner, organization, ExecutionAudit.Purpose.DISPUTE);
    }

    private void allowScenarioInspection(UUID actor, UUID assignment, UUID learner, UUID organization, ExecutionAudit.Purpose purpose) {
        sql.update("""
                INSERT INTO fixture_scenario_inspection VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),TRUE,?)
                ON DUPLICATE KEY UPDATE organization_id=VALUES(organization_id),allowed=TRUE,purpose=VALUES(purpose)
                """, assignment.toString(), actor.toString(), learner.toString(), Objects.toString(organization, null), purpose.name());
    }

    @Test void scenarioVersionTwoPublishesExactDecimalThresholdsAndRejectsUnreachableBranches() throws Exception {
        var teacher = author("QUIZ_UPDATE");
        var draft = draft(teacher, 3);
        var flat = publishBody(teacher, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var graph = scenarioCommand(flat).put("version", 2);
        var condition = ((ObjectNode) graph.at("/edges/0")).putObject("condition").put("version", 2);
        condition.putObject("predicate").put("type", "POINTS").put("operator", "GTE").put("points", 1);

        var universal = graph.deepCopy();
        ((ObjectNode) universal.at("/edges/0/condition/predicate")).put("points", 0);
        scenarioProblem(request(teacher, post(SCENARIOS, draft.id()), universal), 422, "UNREACHABLE_NODE");
        var shadowed = graph.deepCopy();
        var hidden = shadowed.withArray("nodes").addObject().put("id", UUID.randomUUID().toString())
                .put("type", "TERMINAL").path("id").asText();
        ((ObjectNode) shadowed.at("/edges/0/condition")).put("priority", 1);
        var duplicate = ((ObjectNode) shadowed.at("/edges/0")).deepCopy()
                .put("id", UUID.randomUUID().toString()).put("to", hidden);
        ((ObjectNode) duplicate.path("condition")).put("priority", 2);
        ((ObjectNode) duplicate.at("/condition/predicate")).put("points", new java.math.BigDecimal("1.00"));
        shadowed.withArray("edges").add(duplicate);
        scenarioProblem(request(teacher, post(SCENARIOS, draft.id()), shadowed), 422, "UNREACHABLE_NODE");
        assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isZero();

        for (String threshold : List.of("9", "10", "10.0", "11", "20", "100", "1.000000000001", "123456.000000000001")) {
            var input = graph.deepCopy().put("commandId", UUID.randomUUID().toString());
            var exact = new java.math.BigDecimal(threshold);
            ((ObjectNode) input.at("/edges/0/condition/predicate")).put("points", exact);
            var saved = body(request(teacher, post(SCENARIOS, draft.id()), input), 200);
            var payload = fresh(() -> sql.queryForObject("""
                    SELECT condition_payload FROM quiz_scenario_edges
                    WHERE quiz_revision_id=UUID_TO_BIN(?) AND condition_version=2
                    """, String.class, saved.path("revisionId").asText()));
            assertThat(payload).contains("\"points\":" + exact);
        }
        for (String threshold : List.of("1.0000000000001", "1234567.000000000001")) {
            var invalid = graph.deepCopy().put("commandId", UUID.randomUUID().toString());
            ((ObjectNode) invalid.at("/edges/0/condition/predicate")).put("points", new java.math.BigDecimal(threshold));
            scenarioProblem(request(teacher, post(SCENARIOS, draft.id()), invalid), 422, "INVALID_CONDITION");
        }
        assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isEqualTo(8);
    }

    @ParameterizedTest
    @ValueSource(strings = {"POINTS_DEFAULT", "POINTS_PRIORITY", "SINGLE_CHOICE"})
    void scenarioVersionTwoChecksEarlierAnswersOnSelectablePaths(String bypass) throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var draft = draft(teacher, 1, QuestionType.MCQ_SINGLE);
        var flat = publishBody(teacher, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var question = flat.at("/questionRevisionIds/0").asText();
        var correct = fresh(() -> sql.queryForObject("""
                SELECT LOWER(BIN_TO_UUID(id)) FROM question_option_revisions
                WHERE question_revision_id=UUID_TO_BIN(?) AND authored_position=0
                """, String.class, question));
        var programming = UUID.randomUUID().toString();
        var design = UUID.randomUUID().toString();
        var nodes = java.util.stream.IntStream.range(0, 7).mapToObj(i -> UUID.randomUUID().toString()).toList();
        var graph = scenarioCommandHeader(flat, nodes.get(0));
        var members = graph.putArray("nodes");
        for (int i = 0; i < nodes.size(); i++) {
            var node = members.addObject().put("id", nodes.get(i)).put("type", i < 5 ? "ITEM" : "TERMINAL");
            if (i == 1) {
                var options = node.putObject("routingChoice").put("prompt", "Choose a study track").putArray("options");
                options.addObject().put("id", programming).put("text", "Programming");
                options.addObject().put("id", design).put("text", "Design");
            } else if (i < 5) node.put("questionRevisionId", question);
        }
        var edges = graph.putArray("edges");
        scenarioEdge(edges, nodes, 0, 1);
        boolean singleChoice = bypass.equals("SINGLE_CHOICE");
        boolean shadowed = bypass.equals("POINTS_PRIORITY");
        var first = singleChoice ? scenarioSelection(nodes.get(1), "IS", programming) : scenarioPoints("GTE", 1);
        var second = singleChoice ? scenarioSelection(nodes.get(1), "IS", design) : scenarioPoints(shadowed ? "GTE" : "LT", 1);
        scenarioCondition(scenarioEdge(edges, nodes, 1, 2), 1, first);
        scenarioCondition(scenarioEdge(edges, nodes, 1, shadowed ? 4 : 3), 2, second);
        scenarioEdge(edges, nodes, 1, shadowed ? 3 : 4);
        scenarioEdge(edges, nodes, 2, 3);
        scenarioEdge(edges, nodes, 3, 4);
        scenarioCondition(scenarioEdge(edges, nodes, 4, 5), 1, scenarioSelection(nodes.get(3), "IS", correct));
        scenarioEdge(edges, nodes, 4, 6);

        var realBypass = graph.deepCopy().put("commandId", UUID.randomUUID().toString());
        if (shadowed) ((ObjectNode) realBypass.at("/edges/2/condition/predicate")).put("operator", "LT");
        else realBypass.withArray("edges").remove(2);
        scenarioProblem(request(teacher, post(SCENARIOS, draft.id()), realBypass), 422, "INVALID_CONDITION");
        assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isZero();

        var published = body(request(teacher, post(SCENARIOS, draft.id()), graph), 200);
        var revision = uuid(published, "revisionId");
        var preview = json.createObjectNode();
        var steps = preview.putArray("steps");
        for (int i = 0; i < 5; i++) steps.addObject().put("nodeId", nodes.get(i))
                .set("response", singleAnswer(i == 1 ? programming : correct));
        var sample = scenarioPreview(teacher, draft.id(), revision, preview);
        assertThat(sample.path("terminal").asBoolean()).isTrue();
        var expected = nodes.subList(0, 6);
        assertThat(sample.path("path")).extracting(JsonNode::asText).containsExactlyElementsOf(expected);
        assertAssignedScenarioPath(teacher, revision, learner, expected, steps);
    }

    private void assertAssignedScenarioPath(Persona teacher, UUID revision, Persona learner, List<String> expected, JsonNode steps)
            throws Exception {
        var assignment = assignScenario(teacher, revision, UUID.fromString(expected.get(0)), null, learner);
        assertAssignedScenarioPath(assignment, learner, expected, steps, null, List.of());
    }

    @ParameterizedTest(name = "assigned scenario conformance, reverse choice display = {0}")
    @ValueSource(booleans = {false, true})
    void scenarioConformanceMatchesPreviewAcrossCombinedRuleAndPriorityBoundaries(boolean reverseChoiceOrder) throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var draft = draft(teacher, List.of(QuestionType.MCQ_MULTI, QuestionType.TRUE_FALSE,
                QuestionType.TRUE_FALSE, QuestionType.TRUE_FALSE));
        var flat = publishBody(teacher, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var question = flat.at("/questionRevisionIds/0").asText();
        var options = fresh(() -> sql.queryForList("""
                SELECT LOWER(BIN_TO_UUID(id)) FROM question_option_revisions
                WHERE question_revision_id=UUID_TO_BIN(?) ORDER BY authored_position
                """, String.class, question));
        assertThat(options).hasSize(3);

        var ids = java.util.stream.IntStream.range(0, 9).mapToObj(i -> UUID.randomUUID().toString()).toList();
        String programming = UUID.randomUUID().toString();
        String design = UUID.randomUUID().toString();
        var choiceOrder = reverseChoiceOrder ? List.of(design, programming) : List.of(programming, design);
        var graph = scenarioCommandHeader(flat, ids.get(0));
        var nodes = graph.putArray("nodes");
        for (int index = 0; index < 5; index++) {
            var node = nodes.addObject().put("id", ids.get(index)).put("type", "ITEM");
            if (index == 1) {
                var choices = node.putObject("routingChoice").put("prompt", "Choose a study track").putArray("options");
                for (var option : choiceOrder) {
                    choices.addObject().put("id", option).put("text", option.equals(programming) ? "Programming" : "Design");
                }
            } else {
                node.put("questionRevisionId", question);
            }
        }
        for (int index = 5; index < 8; index++) {
            nodes.addObject().put("id", ids.get(index)).put("type", "ITEM")
                    .set("questionRevisionId", flat.path("questionRevisionIds").get(index - 4));
        }
        nodes.addObject().put("id", ids.get(8)).put("type", "TERMINAL");
        var edges = graph.putArray("edges");
        scenarioEdge(edges, ids, 0, 1);
        scenarioCondition(scenarioEdge(edges, ids, 1, 2), 1, scenarioSelection(ids.get(1), "IS", programming));
        scenarioEdge(edges, ids, 1, 3);
        scenarioEdge(edges, ids, 2, 3);
        scenarioEdge(edges, ids, 3, 4);
        var advanced = json.createObjectNode().put("type", "GROUP").put("operator", "ALL");
        advanced.putArray("predicates")
                .add(scenarioSelection(ids.get(1), "IS", programming))
                .add(scenarioSelection(ids.get(4), "ALL", options.get(0), options.get(1)))
                .add(scenarioPoints("GTE", 3));
        scenarioCondition(scenarioEdge(edges, ids, 4, 5), 1, advanced);
        var guided = json.createObjectNode().put("type", "GROUP").put("operator", "ANY");
        guided.putArray("predicates").add(scenarioPoints("GTE", 3)).add(scenarioSelection(ids.get(1), "IS", design));
        scenarioCondition(scenarioEdge(edges, ids, 4, 6), 2, guided);
        scenarioEdge(edges, ids, 4, 7);
        for (int index = 5; index < 8; index++) scenarioEdge(edges, ids, index, 8);
        var revision = uuid(body(request(teacher, post(SCENARIOS, draft.id()), graph), 200), "revisionId");

        var correct = json.createObjectNode().put("type", "MCQ_MULTI");
        correct.putArray("selectedOptionIds").add(options.get(0)).add(options.get(1));
        var reordered = correct.deepCopy();
        reordered.putArray("selectedOptionIds").add(options.get(1)).add(options.get(0));
        var incomplete = correct.deepCopy();
        incomplete.putArray("selectedOptionIds").add(options.get(0));
        record Route(String label, String choice, JsonNode practice, JsonNode preparation, JsonNode fork, int nextItem) {}
        var routes = List.of(
                new Route("Three points and both selections win the overlapping rule", programming, correct, incomplete, correct, 5),
                new Route("Reversed selection order keeps the same route", programming, correct, incomplete, reordered, 5),
                new Route("Two points take the default despite matching selections", programming, incomplete, incomplete, correct, 7),
                new Route("A missing selection takes the alternative at three points", programming, correct, correct, incomplete, 6),
                new Route("An equal-credit choice takes another route at three points", design, correct, correct, correct, 6),
                new Route("The design choice alone satisfies the any group", design, correct, incomplete, correct, 6));
        record StudyRun(Persona learner, JsonNode steps, List<String> path, String previewedQuestion) {}
        var runs = new ArrayList<StudyRun>();
        for (var route : routes) {
            var preview = json.createObjectNode();
            var steps = preview.putArray("steps");
            steps.addObject().put("nodeId", ids.get(0)).set("response", correct);
            var choice = scenarioPreview(teacher, draft.id(), revision, preview).at("/currentItem/content/options");
            assertThat(choice).extracting(option -> option.path("id").asText()).containsExactlyElementsOf(choiceOrder);
            steps.addObject().put("nodeId", ids.get(1)).set("response", singleAnswer(route.choice()));
            if (route.choice().equals(programming)) {
                steps.addObject().put("nodeId", ids.get(2)).set("response", route.practice());
            }
            steps.addObject().put("nodeId", ids.get(3)).set("response", route.preparation());
            steps.addObject().put("nodeId", ids.get(4)).set("response", route.fork());
            var current = scenarioPreview(teacher, draft.id(), revision, preview).path("currentItem");
            assertThat(current.path("nodeId").asText()).as(route.label()).isEqualTo(ids.get(route.nextItem()));
            assertThat(current.path("questionText").asText()).isNotBlank();
            addTrueAnswer(steps, ids.get(route.nextItem()));
            var expected = new ArrayList<String>();
            steps.forEach(step -> expected.add(step.path("nodeId").asText()));
            expected.add(ids.get(8));
            var finished = scenarioPreview(teacher, draft.id(), revision, preview);
            assertThat(finished.path("terminal").asBoolean()).as(route.label()).isTrue();
            var previewPath = new ArrayList<String>();
            finished.path("path").forEach(node -> previewPath.add(node.asText()));
            assertThat(previewPath).as(route.label()).containsExactlyElementsOf(expected);
            runs.add(new StudyRun(persona("ATTEMPT_CREATE", "ATTEMPT_READ"), steps, previewPath,
                    current.path("questionText").asText()));
        }
        assertThat(fresh(() -> sql.queryForObject("""
                SELECT COUNT(*) FROM attempt_branch_path WHERE quiz_revision_id=UUID_TO_BIN(?)
                """, Long.class, revision.toString()))).isZero();
        var roster = runs.stream().map(StudyRun::learner).toArray(Persona[]::new);
        var assignment = assignScenario(teacher, revision, UUID.fromString(ids.get(0)), null, roster);
        for (var run : runs) {
            assertAssignedScenarioPath(assignment, run.learner(), run.path(), run.steps(), run.previewedQuestion(), choiceOrder);
        }
    }

    private void assertAssignedScenarioPath(AssignedScenarioFixture assignment, Persona learner, List<String> expected,
            JsonNode steps, String previewedQuestion, List<String> choiceOrder) throws Exception {
        var started = body(command(learner, assignment.path(), UUID.randomUUID(), assignment.startBody()), 200);
        assertThat(uuid(started, "quizRevisionId")).isEqualTo(assignment.revision());
        var attempt = uuid(started, "attemptId");
        var path = "/api/v2/attempts/" + attempt;
        long stateVersion = started.path("stateVersion").asLong();
        for (int i = 0; i < steps.size(); i++) {
            var view = body(request(learner, get(path), null), 200);
            assertThat(view.path("items")).hasSize(i + 1);
            if (!choiceOrder.isEmpty() && i == 1) {
                assertThat(view.path("items").get(i).at("/content/options")).extracting(option -> option.path("id").asText())
                        .containsExactlyElementsOf(choiceOrder);
            }
            if (previewedQuestion != null && i + 1 == steps.size()) {
                assertThat(view.path("items").get(i).path("questionText").asText()).isEqualTo(previewedQuestion);
            }
            var response = json.createObjectNode().put("formItemId", view.at("/branchProgress/currentFormItemId").asText())
                    .put("expectedStateVersion", stateVersion);
            response.set("response", steps.get(i).path("response"));
            stateVersion = body(command(learner, path + "/responses", UUID.randomUUID(), response), 200)
                    .path("stateVersion").asLong();
            var next = json.createObjectNode().put("expectedFormVersion", i + 1).put("expectedStateVersion", stateVersion);
            var advancePath = path + "/branch-progress/next";
            var key = UUID.randomUUID();
            var advanced = body(command(learner, advancePath, key, next), 200);
            assertThat(advanced.path("outcome").asText()).isEqualTo(i + 1 == steps.size() ? "TERMINAL_READY" : "APPENDED");
            if (previewedQuestion != null) assertThat(body(command(learner, advancePath, key, next), 200)).isEqualTo(advanced);
        }
        var targets = fresh(() -> sql.queryForList("""
                SELECT LOWER(BIN_TO_UUID(d.target_node_id)) FROM attempt_branch_decision d
                JOIN attempt_branch_path p ON p.form_id=d.form_id
                WHERE p.attempt_id=UUID_TO_BIN(?) ORDER BY d.expected_form_version
                """, String.class, attempt.toString()));
        assertThat(targets).containsExactlyElementsOf(expected);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void scenarioVersionTwoCarriesTrackRestrictionsAndUnionsThemAtAJoin(boolean practiceByDefault) throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var draft = draft(teacher, 1);
        var flat = publishBody(teacher, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var question = flat.at("/questionRevisionIds/0");
        var programming = UUID.randomUUID().toString();
        var design = UUID.randomUUID().toString();
        var nodes = java.util.stream.IntStream.range(0, 7).mapToObj(i -> UUID.randomUUID().toString()).toList();
        var graph = scenarioCommandHeader(flat, nodes.get(0));
        var members = graph.putArray("nodes");
        for (int i = 0; i < nodes.size(); i++) {
            var node = members.addObject().put("id", nodes.get(i));
            switch (i) {
                case 0, 2, 4 -> node.put("type", "ITEM").set("questionRevisionId", question);
                case 1 -> {
                    var options = node.put("type", "ITEM").putObject("routingChoice")
                            .put("prompt", "Choose a study track").putArray("options");
                    options.addObject().put("id", programming).put("text", "Programming");
                    options.addObject().put("id", design).put("text", "Design");
                }
                case 3 -> node.put("type", "ROUTING");
                default -> node.put("type", "TERMINAL");
            }
        }
        var edges = graph.putArray("edges");
        scenarioEdge(edges, nodes, 0, 1);
        scenarioCondition(scenarioEdge(edges, nodes, 1, practiceByDefault ? 3 : 2), 1,
                scenarioSelection(nodes.get(1), "IS", practiceByDefault ? design : programming));
        scenarioEdge(edges, nodes, 1, practiceByDefault ? 2 : 3);
        scenarioEdge(edges, nodes, 2, 4);
        scenarioEdge(edges, nodes, 3, 6);
        scenarioCondition(scenarioEdge(edges, nodes, 4, 5), 1, scenarioSelection(nodes.get(1), "IS", design));
        scenarioEdge(edges, nodes, 4, 6);

        var rejected = scenarioProblem(request(teacher, post(SCENARIOS, draft.id()), graph), 422, "UNREACHABLE_NODE");
        assertThat(rejected.path("path").asText()).isEqualTo("nodes[5]");
        assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isZero();

        var joined = graph.deepCopy().put("commandId", UUID.randomUUID().toString());
        ((ObjectNode) joined.at("/edges/4")).put("to", nodes.get(4));
        var shared = uuid(body(request(teacher, post(SCENARIOS, draft.id()), joined), 200), "revisionId");
        var designSample = json.createObjectNode();
        var designSteps = designSample.putArray("steps");
        addTrueAnswer(designSteps, nodes.get(0));
        designSteps.addObject().put("nodeId", nodes.get(1)).set("response", singleAnswer(design));
        addTrueAnswer(designSteps, nodes.get(4));
        assertThat(scenarioPreview(teacher, draft.id(), shared, designSample).path("path")).extracting(JsonNode::asText)
                .containsExactly(nodes.get(0), nodes.get(1), nodes.get(3), nodes.get(4), nodes.get(5));

        ((ObjectNode) graph.at("/edges/5/condition")).set("predicate", scenarioSelection(nodes.get(1), "IS", programming));
        var published = uuid(body(request(teacher, post(SCENARIOS, draft.id()), graph), 200), "revisionId");
        assertThat(body(request(teacher, post(SCENARIOS, draft.id()), graph), 200).path("replayed").asBoolean()).isTrue();
        var programSample = json.createObjectNode();
        var programSteps = programSample.putArray("steps");
        addTrueAnswer(programSteps, nodes.get(0));
        programSteps.addObject().put("nodeId", nodes.get(1)).set("response", singleAnswer(programming));
        addTrueAnswer(programSteps, nodes.get(2));
        addTrueAnswer(programSteps, nodes.get(4));
        var expected = List.of(nodes.get(0), nodes.get(1), nodes.get(2), nodes.get(4), nodes.get(5));
        assertThat(scenarioPreview(teacher, draft.id(), published, programSample).path("path")).extracting(JsonNode::asText)
                .containsExactlyElementsOf(expected);
        assertAssignedScenarioPath(teacher, published, learner, expected, programSteps);
        assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isEqualTo(2);
    }

    @Test void scenarioVersionTwoRejectsAnExactMultiChoiceSetIncompatibleWithItsConjunction() throws Exception {
        var teacher = author("QUIZ_UPDATE");
        var draft = draft(teacher, 1, QuestionType.MCQ_MULTI);
        var flat = publishBody(teacher, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var question = flat.at("/questionRevisionIds/0");
        var options = fresh(() -> sql.queryForList("""
                SELECT LOWER(BIN_TO_UUID(id)) FROM question_option_revisions
                WHERE question_revision_id=UUID_TO_BIN(?) ORDER BY authored_position
                """, String.class, question.asText()));
        var nodes = java.util.stream.IntStream.range(0, 3).mapToObj(i -> UUID.randomUUID().toString()).toList();
        var graph = scenarioCommandHeader(flat, nodes.get(0));
        var members = graph.putArray("nodes");
        members.addObject().put("id", nodes.get(0)).put("type", "ITEM").set("questionRevisionId", question);
        nodes.subList(1, 3).forEach(id -> members.addObject().put("id", id).put("type", "TERMINAL"));
        var edges = graph.putArray("edges");
        var conjunction = json.createObjectNode().put("type", "GROUP").put("operator", "ALL");
        var predicates = conjunction.putArray("predicates");
        predicates.add(scenarioSelection(nodes.get(0), "EXACT", options.get(0)));
        predicates.add(scenarioSelection(nodes.get(0), "CONTAINS", options.get(1)));
        scenarioCondition(scenarioEdge(edges, nodes, 0, 1), 1, conjunction);
        scenarioEdge(edges, nodes, 0, 2);
        var rejected = scenarioProblem(request(teacher, post(SCENARIOS, draft.id()), graph), 422, "UNREACHABLE_NODE");
        assertThat(rejected.path("path").asText()).isEqualTo("nodes[1]");
        assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isZero();

        predicates.set(1, scenarioSelection(nodes.get(0), "CONTAINS", options.get(0)));
        var published = uuid(body(request(teacher, post(SCENARIOS, draft.id()), graph), 200), "revisionId");
        for (int answer : List.of(0, 1)) {
            var sample = json.createObjectNode();
            sample.putArray("steps").addObject().put("nodeId", nodes.get(0)).putObject("response").put("type", "MCQ_MULTI")
                    .putArray("selectedOptionIds").add(options.get(answer));
            assertThat(scenarioPreview(teacher, draft.id(), published, sample).path("path")).extracting(JsonNode::asText)
                    .containsExactly(nodes.get(0), nodes.get(answer + 1));
        }
        assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isOne();
    }

    private void addTrueAnswer(com.fasterxml.jackson.databind.node.ArrayNode steps, String node) {
        steps.addObject().put("nodeId", node).putObject("response").put("type", "TRUE_FALSE").put("answer", true);
    }

    @Test void scenarioVersionTwoRejectsUnreachableSingleChoiceTargets() throws Exception {
        double rejected = scenarioPublicationCount("graph_unreachable_node");
        double inserted = scenarioPublicationCount("inserted");
        double replayed = scenarioPublicationCount("replayed");
        var teacher = author("QUIZ_UPDATE");
        var draft = draft(teacher, 1);
        var flat = publishBody(teacher, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var nodes = java.util.stream.IntStream.range(0, 5).mapToObj(i -> UUID.randomUUID().toString()).toList();
        var programming = UUID.randomUUID().toString();
        var design = UUID.randomUUID().toString();
        var graph = scenarioCommandHeader(flat, nodes.get(0));
        var members = graph.putArray("nodes");
        members.addObject().put("id", nodes.get(0)).put("type", "ITEM")
                .set("questionRevisionId", flat.at("/questionRevisionIds/0"));
        var options = members.addObject().put("id", nodes.get(1)).put("type", "ITEM").putObject("routingChoice")
                .put("prompt", "Choose a study track").putArray("options");
        options.addObject().put("id", programming).put("text", "Programming");
        options.addObject().put("id", design).put("text", "Design");
        nodes.subList(2, nodes.size()).forEach(id -> members.addObject().put("id", id).put("type", "TERMINAL"));
        var edges = graph.putArray("edges");
        scenarioEdge(edges, nodes, 0, 1);
        scenarioEdge(edges, nodes, 1, 4);
        var programRule = scenarioSelection(nodes.get(1), "IS", programming);
        var designRule = scenarioSelection(nodes.get(1), "IS", design);
        scenarioCondition(scenarioEdge(edges, nodes, 1, 2), 1, programRule);
        scenarioCondition(scenarioEdge(edges, nodes, 1, 3), 2, designRule);
        scenarioProblem(request(teacher, post(SCENARIOS, draft.id()), graph), 422, "UNREACHABLE_NODE");

        var impossible = graph.deepCopy().put("commandId", UUID.randomUUID().toString());
        var all = json.createObjectNode().put("type", "GROUP").put("operator", "ALL");
        all.putArray("predicates").add(programRule).add(designRule);
        ((ObjectNode) impossible.at("/edges/2/condition")).set("predicate", all);
        scenarioProblem(request(teacher, post(SCENARIOS, draft.id()), impossible), 422, "UNREACHABLE_NODE");
        assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isZero();

        var marketing = UUID.randomUUID().toString();
        options.addObject().put("id", marketing).put("text", "Marketing");
        var saved = body(request(teacher, post(SCENARIOS, draft.id()), graph), 200);
        assertThat(body(request(teacher, post(SCENARIOS, draft.id()), graph), 200).path("replayed").asBoolean()).isTrue();
        var revision = uuid(saved, "revisionId");
        var preview = json.createObjectNode();
        preview.putArray("steps").addObject().put("nodeId", nodes.get(0))
                .putObject("response").put("type", "TRUE_FALSE").put("answer", true);
        preview.withArray("steps").addObject().put("nodeId", nodes.get(1)).set("response", singleAnswer(marketing));
        assertThat(scenarioPreview(teacher, draft.id(), revision, preview).path("path"))
                .extracting(JsonNode::asText).containsExactly(nodes.get(0), nodes.get(1), nodes.get(4));
        assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isOne();
        var retained = fresh(() -> beans.getBean(QuizRevisionRepository.class).findById(teacher.id(), revision)).orElseThrow();
        assertThat(beans.getBean(QuizScenarioRevisionService.class).publish(teacher.id(), retained)).isEqualTo(retained);
        assertThat(scenarioPublicationCount("graph_unreachable_node") - rejected).isEqualTo(2);
        assertThat(scenarioPublicationCount("inserted") - inserted).isEqualTo(1);
        assertThat(scenarioPublicationCount("replayed") - replayed).isEqualTo(1);
    }

    private double scenarioPublicationCount(String outcome) {
        var counter = metrics.find("quiz.revision.scenario.publish").tags("version", "2", "outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    private ObjectNode scenarioCommandHeader(JsonNode flat, String entry) {
        return json.createObjectNode().put("version", 2).put("baseRevisionId", flat.path("quizRevisionId").asText())
                .put("expectedPublicationVersion", flat.path("publicationVersion").asLong())
                .put("entryNodeId", entry).put("commandId", UUID.randomUUID().toString());
    }

    private void scenarioCondition(ObjectNode edge, int priority, ObjectNode predicate) {
        edge.putObject("condition").put("version", 2).put("priority", priority).set("predicate", predicate);
    }

    private ObjectNode scenarioPoints(String operator, int points) {
        return json.createObjectNode().put("type", "POINTS").put("operator", operator).put("points", points);
    }

    private ObjectNode singleAnswer(String id) {
        return json.createObjectNode().put("type", "MCQ_SINGLE").put("selectedOptionId", id);
    }

    private int scenarioDecisionCount(UUID key) {
        return sql.queryForObject("SELECT COUNT(*) FROM attempt_branch_decision WHERE decision_id=UUID_TO_BIN(?)",
                Integer.class, key.toString());
    }

    private ObjectNode scenarioSelection(String node, String operator, String... ids) {
        var predicate = json.createObjectNode().put("type", "SELECTION").put("nodeId", node).put("operator", operator);
        var options = predicate.putArray("optionIds");
        for (String id : ids) options.add(id);
        return predicate;
    }

    private static ObjectNode scenarioEdge(com.fasterxml.jackson.databind.node.ArrayNode edges, List<String> nodes, int from, int to) {
        return edges.addObject().put("id", UUID.randomUUID().toString()).put("from", nodes.get(from)).put("to", nodes.get(to));
    }

    @Test
    void scenarioRejectsInvalidGraphsBeforeAnyPublicationAndUsesNamedOpenApiContracts() throws Exception {
        var author = author("QUIZ_UPDATE");
        var draft = draft(author, 3);
        var flat = publishBody(author, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var command = scenarioCommand(flat);
        var missingDefault = command.deepCopy();
        missingDefault.withArray("edges").remove(1);
        scenarioProblem(request(author, post(SCENARIOS, draft.id()), missingDefault), 422, "MISSING_DEFAULT");
        var cycle = command.deepCopy();
        ((ObjectNode) cycle.at("/edges/0")).set("to", cycle.path("entryNodeId"));
        scenarioProblem(request(author, post(SCENARIOS, draft.id()), cycle), 422, "CYCLE");
        var unknown = command.deepCopy();
        ((ObjectNode) unknown.at("/edges/0/condition")).put("version", 2);
        scenarioProblem(request(author, post(SCENARIOS, draft.id()), unknown), 422, "UNSUPPORTED_CONDITION_VERSION");
        var missingScore = command.deepCopy();
        ((ObjectNode) missingScore.at("/edges/0/condition")).remove("score");
        scenarioProblem(request(author, post(SCENARIOS, draft.id()), missingScore), 400, "INVALID_INPUT");
        var invalidSource = command.deepCopy();
        var foreign = draft(author, 1);
        var foreignFlat = publishBody(author, foreign.id(), UUID.randomUUID(), 0, foreign.questions());
        ((ObjectNode) invalidSource.at("/nodes/0")).set("questionRevisionId", foreignFlat.at("/questionRevisionIds/0"));
        scenarioProblem(request(author, post(SCENARIOS, draft.id()), invalidSource), 422, "INVALID_SOURCE");
        var invalidEntry = command.deepCopy().put("entryNodeId", UUID.randomUUID().toString());
        scenarioProblem(request(author, post(SCENARIOS, draft.id()), invalidEntry), 422, "INVALID_GRAPH");
        var extra = command.deepCopy();
        ((ObjectNode) extra.at("/edges/0/condition")).put("operator", "SELECTED_OPTION");
        scenarioProblem(request(author, post(SCENARIOS, draft.id()), extra), 400, "INVALID_INPUT");
        assertThat(fresh(() -> count("quiz_revisions", draft.id()))).isOne();
        assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isZero();

        var good = request(author, post(SCENARIOS, draft.id()), command);
        assertThat(good.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        var saved = body(good, 200);
        var previewBody = json.createObjectNode();
        previewBody.putArray("steps");
        var preview = scenarioPreview(author, draft.id(), uuid(saved, "revisionId"), previewBody);
        assertThat(preview.at("/currentItem/content/kind").asText()).isEqualTo("TRUE_FALSE");
        assertThat(body(request(null, get("/api/v1/api-summary"), null), 200).toString()).contains("/v3/api-docs/quizzes");
        for (String docs : List.of("/v3/api-docs/quizzes", "/v3/api-docs")) {
            var spec = body(request(null, get(docs), null), 200);
            var publish = spec.path("paths").path(SCENARIOS).path("post");
            var simulate = spec.path("paths").path(SCENARIO_PREVIEW).path("post");
            assertThat(publish.path("operationId").asText()).isEqualTo("publishQuizScenario");
            assertThat(simulate.path("operationId").asText()).isEqualTo("previewQuizScenario");
            assertThat(publish.path("security").toString()).contains("bearerAuth");
            assertThat(simulate.path("security").toString()).contains("bearerAuth");
            assertThat(publish.at("/requestBody/content/application~1json/schema/$ref").asText()).endsWith("/PublishQuizScenarioRequest");
            assertThat(simulate.at("/requestBody/content/application~1json/schema/$ref").asText()).endsWith("/QuizScenarioPreviewRequest");
            assertThat(publish.at("/responses/200/content/application~1json/schema/$ref").asText()).endsWith("/QuizScenarioPublicationResponse");
            assertThat(simulate.at("/responses/200/content/application~1json/schema/$ref").asText()).endsWith("/QuizScenarioPreviewResponse");
            assertThat(simulate.at("/responses/422/content/application~1problem+json/schema/$ref").asText()).endsWith("/QuizScenarioProblem");
            var schemas = spec.at("/components/schemas");
            for (String name : List.of("PublishQuizScenarioRequest", "QuizScenarioScoreCondition")) {
                var version = schemas.path(name).at("/properties/version");
                assertThat(version.path("type").asText()).isEqualTo("integer");
                assertThat(version.path("minimum").isNumber()).isTrue();
                assertThat(version.path("minimum").intValue()).isOne();
                assertThat(version.path("maximum").isNumber()).isTrue();
                assertThat(version.path("maximum").intValue()).isEqualTo(2);
                assertThat(version.has("enum")).isFalse();
            }
            assertThat(schemas.at("/QuizScenarioProblem/properties/instance/format").asText()).isEqualTo("uri-reference");
            assertThat(schemas.at("/QuizScenarioPreviewItem/properties/content").toString()).doesNotContain("Hotspot");
            var example = publish.at("/requestBody/content/application~1json/examples/Score-based v1 scenario/value");
            assertThat(matchesFormSchema(spec, publish.at("/requestBody/content/application~1json/schema"), example, 0)).isTrue();
            var extendedExample = publish.at("/requestBody/content/application~1json/examples/Track choice and points/value");
            assertThat(extendedExample.path("version").asInt()).isEqualTo(2);
            assertThat(matchesFormSchema(spec, publish.at("/requestBody/content/application~1json/schema"), extendedExample, 0))
                    .as("Scenario v2 example matches %s and its predicate variants",
                            schemas.path("QuizScenarioScoreCondition")).isTrue();
            assertThat(matchesFormSchema(spec, publish.at("/responses/200/content/application~1json/schema"), saved, 0)).isTrue();
            assertThat(matchesFormSchema(spec, simulate.at("/responses/200/content/application~1json/schema"), preview, 0)).isTrue();
        }
    }

    @Test
    void scenarioRollbackAndUncertainAcknowledgementConvergeWithOriginalCommand() throws Exception {
        var author = author("QUIZ_UPDATE");
        var draft = draft(author, 3);
        var flat = publishBody(author, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var command = scenarioCommand(flat);
        faults.scenarioMode = FaultMode.ROLLBACK;
        scenarioProblem(request(author, post(SCENARIOS, draft.id()), command), 503, "PERSISTENCE_UNAVAILABLE");
        var rolledBack = faults.scenarioWrite;
        assertThat(rolledBack).isNotNull();
        assertThat(fresh(() -> count("quiz_revisions", draft.id()))).isOne();
        assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isZero();
        assertThat(fresh(() -> sql.queryForObject("""
                SELECT COUNT(*) FROM quiz_scenario_graphs WHERE quiz_revision_id=UUID_TO_BIN(?)
                """, Integer.class, rolledBack.toString()))).isZero();
        for (var question : flat.path("questionRevisionIds")) {
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM question_revision_contract_bindings WHERE question_revision_id=UUID_TO_BIN(?)
                    """, Integer.class, question.asText()))).isZero();
        }

        faults.scenarioMode = FaultMode.LOSE_ACKNOWLEDGEMENT;
        scenarioProblem(request(author, post(SCENARIOS, draft.id()), command), 503, "UNKNOWN_OUTCOME");
        var committed = faults.scenarioWrite;
        assertThat(committed).isNotEqualTo(rolledBack);
        assertThat(fresh(() -> count("quiz_revisions", draft.id()))).isEqualTo(2);
        assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isOne();
        faults.scenarioMode = null;
        var reloaded = beans.createBean(QuizScenarioAuthoringService.class);
        var username = sql.queryForObject("""
                SELECT u.username FROM users u JOIN quizzes q ON q.creator_id=u.user_id WHERE q.quiz_id=UUID_TO_BIN(?)
                """, String.class, draft.id().toString());
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(username, null, List.of()));
        try {
            var controller = new QuizScenarioAuthoringController(reloaded, json);
            var replay = controller.publish(draft.id(),
                    json.treeToValue(command, QuizScenarioAuthoringController.PublishRequest.class)).getBody();
            assertThat(replay).isNotNull();
            assertThat(replay.revisionId()).isEqualTo(committed);
            assertThat(replay.replayed()).isTrue();
        } finally {
            SecurityContextHolder.clearContext();
            beans.destroyBean(reloaded);
        }
    }

    @Test
    void scenarioConcurrentIdenticalPublicationsStoreOneRevisionAndOneReceipt() throws Exception {
        var author = author("QUIZ_UPDATE");
        var draft = draft(author, 3);
        var flat = publishBody(author, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var command = scenarioCommand(flat);
        faults.contenders = new CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> body(request(author, post(SCENARIOS, draft.id()), command), 200));
            var second = executor.submit(() -> body(request(author, post(SCENARIOS, draft.id()), command), 200));
            var firstResult = first.get(45, TimeUnit.SECONDS);
            var secondResult = second.get(45, TimeUnit.SECONDS);
            assertThat(faults.gatedThreads).hasSize(2);
            assertThat(firstResult.path("revisionId")).isEqualTo(secondResult.path("revisionId"));
            assertThat(firstResult.path("replayed").asBoolean()).isNotEqualTo(secondResult.path("replayed").asBoolean());
            assertThat(fresh(() -> count("quiz_revisions", draft.id()))).isEqualTo(2);
            assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isOne();
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void scenarioAndFlatEditSerializeWhileAnIndependentQuizCanPublish() throws Exception {
        var author = author("QUIZ_UPDATE");
        var draft = draft(author, 3);
        var flat = publishBody(author, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var command = scenarioCommand(flat);
        var otherDraft = draft(author, 1);
        var reachedGraph = new CountDownLatch(1);
        var releaseGraph = new CountDownLatch(1);
        var reachedFlatLock = new CountDownLatch(1);
        var reversed = new ArrayList<>(draft.questions());
        Collections.reverse(reversed);
        var executor = Executors.newFixedThreadPool(3);
        try {
            var scenario = executor.submit(() -> {
                faults.scenarioReceiptCheckpoint.set(() -> {
                    reachedGraph.countDown();
                    assertThat(releaseGraph.await(25, TimeUnit.SECONDS)).isTrue();
                });
                try {
                    return body(request(author, post(SCENARIOS, draft.id()), command), 200);
                } finally {
                    faults.scenarioReceiptCheckpoint.remove();
                }
            });
            assertThat(reachedGraph.await(15, TimeUnit.SECONDS)).isTrue();
            var edit = executor.submit(() -> {
                faults.draftLockCheckpoint.set(reachedFlatLock::countDown);
                try {
                    return publishBody(author, draft.id(), UUID.randomUUID(), 1, reversed);
                } finally {
                    faults.draftLockCheckpoint.remove();
                }
            });
            assertThat(reachedFlatLock.await(15, TimeUnit.SECONDS)).isTrue();
            var independent = executor.submit(() ->
                    publishBody(author, otherDraft.id(), UUID.randomUUID(), 0, otherDraft.questions()));
            assertThat(independent.get(12, TimeUnit.SECONDS).path("publicationVersion").asInt()).isOne();
            assertThat(state(otherDraft.id()).version()).isOne();
            assertThat(state(draft.id()).revisionId()).isEqualTo(uuid(flat, "quizRevisionId"));
            assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isZero();
            assertThat(edit.isDone()).isFalse();

            releaseGraph.countDown();
            var published = scenario.get(15, TimeUnit.SECONDS);
            assertThat(edit.get(15, TimeUnit.SECONDS).path("publicationVersion").asInt()).isEqualTo(2);
            assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isOne();
            assertThat(fresh(() -> sql.queryForList("""
                    SELECT BIN_TO_UUID(question_revision_id) FROM quiz_revision_items
                    WHERE quiz_revision_id=UUID_TO_BIN(?) ORDER BY authored_position
                    """, String.class, uuid(published, "revisionId").toString())))
                    .containsExactlyElementsOf(java.util.stream.StreamSupport.stream(flat.path("questionRevisionIds").spliterator(), false)
                            .map(JsonNode::asText).toList());
        } finally {
            releaseGraph.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void scenarioContractLockTimeoutIsRetryableAndPreservesDurableState(boolean preview) throws Exception {
        var author = author("QUIZ_UPDATE");
        var draft = draft(author, 3);
        var flat = publishBody(author, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var command = scenarioCommand(flat);
        var steps = json.createObjectNode();
        steps.putArray("steps");
        UUID published = preview ? uuid(body(request(author, post(SCENARIOS, draft.id()), command), 200), "revisionId") : null;
        String questionRevision = command.at("/nodes/0/questionRevisionId").asText();
        String originalBinding = bindingHash(questionRevision);
        if (preview) assertThat(originalBinding).isNotBlank();
        else assertThat(originalBinding).isNull();
        try (var holder = sql.getDataSource().getConnection()) {
            holder.setAutoCommit(false);
            String mode = preview ? " FOR UPDATE" : " FOR SHARE";
            try (var lock = holder.prepareStatement("SELECT id FROM question_revisions WHERE id=UUID_TO_BIN(?)" + mode)) {
                lock.setString(1, questionRevision);
                try (var rows = lock.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                }
                faults.observeScenarioContractLock = true;
                var failure = preview
                        ? request(author, post(SCENARIO_PREVIEW, draft.id(), published), steps)
                        : request(author, post(SCENARIOS, draft.id()), command);
                assertThat(faults.scenarioContractConflict).isEqualTo(DatabaseConflictException.Kind.LOCK_TIMEOUT);
                var problem = scenarioProblem(failure, 503, "PERSISTENCE_UNAVAILABLE");
                assertThat(problem.toString()).doesNotContain(questionRevision, "1205", "LOCK_TIMEOUT");
                assertThat(fresh(() -> count("quiz_revisions", draft.id()))).isEqualTo(preview ? 2 : 1);
                assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isEqualTo(preview ? 1 : 0);
                assertThat(fresh(() -> bindingHash(questionRevision))).isEqualTo(originalBinding);
            } finally {
                faults.observeScenarioContractLock = false;
                holder.rollback();
            }
        }

        if (preview) {
            assertThat(scenarioPreview(author, draft.id(), published, steps).at("/currentItem/nodeId"))
                    .isEqualTo(command.path("entryNodeId"));
        } else {
            var result = body(request(author, post(SCENARIOS, draft.id()), command), 200);
            assertThat(result.path("replayed").asBoolean()).isFalse();
            assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isOne();
        }
    }

    @Test
    void scenarioStoredBindingCorruptionFailsClosedUntilTheOriginalEvidenceIsRestored() throws Exception {
        var author = author("QUIZ_UPDATE");
        var draft = draft(author, 3);
        var flat = publishBody(author, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var command = scenarioCommand(flat);
        UUID published = uuid(body(request(author, post(SCENARIOS, draft.id()), command), 200), "revisionId");
        var steps = json.createObjectNode();
        steps.putArray("steps");
        var baseline = scenarioPreview(author, draft.id(), published, steps);
        String questionRevision = command.at("/nodes/0/questionRevisionId").asText();
        String savedHash = bindingHash(questionRevision);
        assertThat(savedHash).isNotBlank();
        String update = "UPDATE question_revision_contract_bindings SET binding_hash=? WHERE question_revision_id=UUID_TO_BIN(?)";
        String damagedHash = "0".repeat(64);
        assertThat(sql.update(update, damagedHash, questionRevision)).isOne();

        var next = command.deepCopy().put("commandId", UUID.randomUUID().toString());
        var damagedPreview = scenarioProblem(request(author, post(SCENARIO_PREVIEW, draft.id(), published), steps), 500, "INTERNAL_ERROR");
        var damagedPublish = scenarioProblem(request(author, post(SCENARIOS, draft.id()), next), 500, "INTERNAL_ERROR");
        assertThat(damagedPreview.toString()).doesNotContain(damagedHash, savedHash, "binding_hash", "UNSUPPORTED_QUESTION");
        assertThat(damagedPublish.toString()).doesNotContain(damagedHash, savedHash, "binding_hash", "UNSUPPORTED_QUESTION");
        assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isOne();
        assertThat(fresh(() -> count("quiz_revisions", draft.id()))).isEqualTo(2);
        assertThat(bindingHash(questionRevision)).isEqualTo(damagedHash);

        assertThat(sql.update(update, savedHash, questionRevision)).isOne();
        assertThat(scenarioPreview(author, draft.id(), published, steps)).isEqualTo(baseline);
        var restored = body(request(author, post(SCENARIOS, draft.id()), next), 200);
        assertThat(restored.path("replayed").asBoolean()).isFalse();
        assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isEqualTo(2);

        assertThat(sql.update("DELETE FROM question_revision_contract_bindings WHERE question_revision_id=UUID_TO_BIN(?)",
                questionRevision)).isOne();
        scenarioProblem(request(author, post(SCENARIO_PREVIEW, draft.id(), published), steps), 500, "INTERNAL_ERROR");
        assertThat(bindingHash(questionRevision)).isNull();
        var mixed = command.deepCopy().put("commandId", UUID.randomUUID().toString());
        body(request(author, post(SCENARIOS, draft.id()), mixed), 200);
        assertThat(bindingHash(questionRevision)).isEqualTo(savedHash);
        assertThat(scenarioPreview(author, draft.id(), published, steps)).isEqualTo(baseline);
    }

    @Test
    void scenarioValidationPathsPointToOriginalAuthorFieldsAfterEdgeSorting() throws Exception {
        var author = author("QUIZ_UPDATE");
        var draft = draft(author, 3);
        var flat = publishBody(author, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var command = scenarioCommand(flat);
        var edges = command.withArray("edges");
        var first = edges.remove(0);
        edges.add(first);
        var unsupported = command.deepCopy();
        ((ObjectNode) unsupported.at("/edges/3/condition")).put("version", 2);
        var version = scenarioProblem(request(author, post(SCENARIOS, draft.id()), unsupported), 422, "UNSUPPORTED_CONDITION_VERSION");
        assertThat(version.path("path").asText()).isEqualTo("edges[3].condition.version");
        var cycle = command.deepCopy();
        ((ObjectNode) cycle.at("/edges/3")).set("to", cycle.path("entryNodeId"));
        var cycleProblem = scenarioProblem(request(author, post(SCENARIOS, draft.id()), cycle), 422, "CYCLE");
        assertThat(cycleProblem.path("path").asText()).isEqualTo("edges[3]");
        var repeated = command.deepCopy();
        ((ObjectNode) repeated.at("/nodes/1")).set("questionRevisionId", repeated.at("/nodes/0/questionRevisionId"));
        var repeatedProblem = scenarioProblem(request(author, post(SCENARIOS, draft.id()), repeated), 422, "REPEATED_ITEM_ON_PATH");
        assertThat(repeatedProblem.path("path").asText()).isEqualTo("nodes[1].questionRevisionId");
        assertThat(fresh(() -> count("quiz_revisions", draft.id()))).isOne();
        assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isZero();
        body(request(author, post(SCENARIOS, draft.id()), command), 200);
    }

    @Test
    void scenarioPublicationBatchesInitialBindingsAndSkipsWritesForAnAlreadyBoundRevision(
            org.junit.jupiter.api.TestReporter reporter) throws Exception {
        var author = author("QUIZ_UPDATE");
        List<BindingQueries> initial = new ArrayList<>();
        List<BindingQueries> alreadyBound = new ArrayList<>();
        for (int size : List.of(3, 21)) {
            var draft = draft(author, size);
            var flat = publishBody(author, draft.id(), UUID.randomUUID(), 0, draft.questions());
            var command = scenarioCommand(flat);
            faults.scenarioBindingQueries = new ArrayList<>();
            var first = body(request(author, post(SCENARIOS, draft.id()), command), 200);
            var second = body(request(author, post(SCENARIOS, draft.id()),
                    command.deepCopy().put("commandId", UUID.randomUUID().toString())), 200);
            assertThat(uuid(second, "revisionId")).isNotEqualTo(uuid(first, "revisionId"));
            assertThat(second.path("replayed").asBoolean()).isFalse();
            assertThat(faults.scenarioBindingQueries).hasSize(2);
            initial.add(faults.scenarioBindingQueries.get(0));
            alreadyBound.add(faults.scenarioBindingQueries.get(1));
            faults.scenarioBindingQueries = null;
            assertThat(fresh(() -> count("quiz_scenario_author_receipts", draft.id()))).isEqualTo(2);
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM quiz_revision_items i JOIN question_revision_contract_bindings b
                    ON b.question_revision_id=i.question_revision_id WHERE i.quiz_revision_id=UUID_TO_BIN(?)
                    """, Integer.class, uuid(second, "revisionId").toString()))).isEqualTo(size);
        }
        assertThat(initial.get(0).selects()).isBetween(1L, 9L);
        assertThat(initial.get(0).inserts()).isOne();
        assertThat(initial.get(1)).isEqualTo(initial.get(0));
        assertThat(alreadyBound.get(0).selects()).isBetween(1L, initial.get(0).selects());
        assertThat(alreadyBound.get(0).inserts()).isZero();
        assertThat(alreadyBound.get(1)).isEqualTo(alreadyBound.get(0));
        reporter.publishEntry("scenarioPublicationSQL", "3 and 21 items: initial " + initial.get(0)
                + ", already bound " + alreadyBound.get(0));
    }

    private String bindingHash(String questionRevision) {
        return sql.query("""
                SELECT binding_hash FROM question_revision_contract_bindings WHERE question_revision_id=UUID_TO_BIN(?)
                """, (row, index) -> row.getString(1), questionRevision).stream().findFirst().orElse(null);
    }

    @Test
    void scenarioPreviewLoadsDifferentGraphSizesWithBatchedStatements(org.junit.jupiter.api.TestReporter reporter) throws Exception {
        var author = author("QUIZ_UPDATE");
        List<Wire> samples = new ArrayList<>();
        for (int size : List.of(3, 21)) {
            var draft = draft(author, size);
            var flat = publishBody(author, draft.id(), UUID.randomUUID(), 0, draft.questions());
            var saved = body(request(author, post(SCENARIOS, draft.id()), scenarioCommand(flat)), 200);
            faults.scenarioReads = new ArrayList<>();
            var start = json.createObjectNode();
            start.putArray("steps");
            scenarioPreview(author, draft.id(), uuid(saved, "revisionId"), start);
            assertThat(faults.scenarioReads).hasSize(3);
            samples.add(new Wire(faults.scenarioReads.stream().mapToLong(Wire::statements).sum(),
                    faults.scenarioReads.stream().mapToLong(Wire::rows).sum(),
                    faults.scenarioReads.stream().mapToLong(Wire::bytes).sum()));
            faults.scenarioReads = null;
        }
        assertThat(samples.get(0).statements()).isPositive().isEqualTo(samples.get(1).statements());
        assertThat(samples.get(1).rows()).isGreaterThan(samples.get(0).rows());
        assertThat(samples.get(1).bytes()).isGreaterThan(samples.get(0).bytes());
        reporter.publishEntry("scenarioPreviewSQL", "3 items " + samples.get(0) + ", 21 items " + samples.get(1));
    }

    private ObjectNode scenarioCommand(JsonNode flat) {
        var command = json.createObjectNode().put("version", 1)
                .put("baseRevisionId", flat.path("quizRevisionId").asText())
                .put("expectedPublicationVersion", flat.path("publicationVersion").asLong())
                .put("commandId", UUID.randomUUID().toString());
        var nodes = command.putArray("nodes");
        var questions = flat.path("questionRevisionIds");
        for (var question : questions) {
            nodes.addObject().put("id", UUID.randomUUID().toString()).put("type", "ITEM").set("questionRevisionId", question);
        }
        var terminal = nodes.addObject().put("id", UUID.randomUUID().toString()).put("type", "TERMINAL").path("id").asText();
        var entry = nodes.get(0).path("id").asText();
        command.put("entryNodeId", entry);
        var edges = command.putArray("edges");
        edges.addObject().put("id", UUID.randomUUID().toString()).put("from", entry)
                .put("to", nodes.get(1).path("id").asText()).putObject("condition").put("version", 1).put("score", "FULL_CREDIT");
        edges.addObject().put("id", UUID.randomUUID().toString()).put("from", entry).put("to", nodes.get(2).path("id").asText());
        for (int index = 1; index < questions.size(); index++) {
            int following = index == 1 ? 3 : index + 1;
            String next = index == 2 || following == questions.size()
                    ? terminal : nodes.get(following).path("id").asText();
            edges.addObject().put("id", UUID.randomUUID().toString())
                    .put("from", nodes.get(index).path("id").asText()).put("to", next);
        }
        return command;
    }

    private ObjectNode scenarioAnswer(JsonNode command, String optionId) {
        var preview = json.createObjectNode();
        preview.putArray("steps").addObject().put("nodeId", command.path("entryNodeId").asText())
                .putObject("response").put("type", "MCQ_SINGLE").put("selectedOptionId", optionId);
        return preview;
    }

    private JsonNode scenarioPreview(Persona author, UUID quiz, UUID revision, JsonNode payload) throws Exception {
        return body(request(author, post(SCENARIO_PREVIEW, quiz, revision), payload), 200);
    }

    private JsonNode scenarioProblem(MvcResult result, int status, String code) throws Exception {
        var failure = body(result, status);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(failure.path("code").asText()).isEqualTo("QUIZ_SCENARIO_" + code);
        assertThat(failure.toString()).doesNotContain("Exception", "checkpoint", "SQL");
        return failure;
    }

    @Test
    void publishesSectionsWithoutCasesAndRetainsUnicodeOrderAndOneReceipt() throws Exception {
        var author = author("QUIZ_UPDATE");
        var draft = draft(author, 4);
        var flat = publishBody(author, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var originalHead = state(draft.id());
        UUID revision = UUID.randomUUID();
        var command = sectionCommand(revision, flat, 2);
        command.withArray("sections").forEach(node -> ((ObjectNode) node).putArray("cases"));
        var questions = flat.path("questionRevisionIds");
        var grammar = (ObjectNode) command.at("/sections/0");
        grammar.put("title", "Grammar 🌿").put("instructions", "Choose 📖 once.");
        grammar.putArray("questionRevisionIds").add(questions.get(1)).add(questions.get(0));
        ((ObjectNode) command.at("/sections/1")).put("title", "Vocabulary");

        for (String damaged : List.of(command.toString().replace("Grammar 🌿", "Grammar \\ud800"),
                command.toString().replace("Choose 📖 once.", "Choose \\udc00 once."))) {
            var response = request(author, post(SECTIONED, draft.id()).contentType("application/json").content(damaged), null);
            structureProblem(response, 400, "INVALID_INPUT");
            assertThat(readCasePublicationCount(revision)).isZero();
            assertThat(fresh(() -> count("quiz_revisions", draft.id()))).isOne();
        }

        var ack = body(request(author, post(SECTIONED, draft.id()), command), 200);
        assertThat(ack.path("revisionSchemaVersion").asInt()).isEqualTo(2);
        assertThat(uuid(ack, "revisionId")).isEqualTo(revision);
        assertThat(body(request(author, post(SECTIONED, draft.id()), command), 200)).isEqualTo(ack);
        assertThat(readCasePublicationCount(revision)).isOne();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM quiz_revision_case_texts WHERE quiz_revision_id=UUID_TO_BIN(?)",
                Integer.class, revision.toString())).isZero();
        assertThat(state(draft.id())).isEqualTo(originalHead);

        double flatReads = authorReads("1", "found");
        double structuredReads = authorReads("2", "found");
        double unavailableReads = authorReads("unknown", "unavailable");
        body(request(author, get(STRUCTURE, draft.id(), uuid(flat, "quizRevisionId")), null), 200);
        var saved = body(request(author, get(STRUCTURE, draft.id(), revision), null), 200);
        structureProblem(request(author, get(STRUCTURE, draft.id(), UUID.randomUUID()), null), 404, "UNAVAILABLE");
        assertThat(authorReads("1", "found")).isEqualTo(flatReads + 1);
        assertThat(authorReads("2", "found")).isEqualTo(structuredReads + 1);
        assertThat(authorReads("unknown", "unavailable")).isEqualTo(unavailableReads + 1);

        assertThat(saved.path("revisionSchemaVersion").asInt()).isEqualTo(2);
        assertThat(saved.path("sections")).extracting(section -> section.path("title").asText())
                .containsExactly("Grammar 🌿", "Vocabulary");
        assertThat(saved.at("/sections/0/instructions").asText()).isEqualTo("Choose 📖 once.");
        assertThat(saved.path("sections")).allSatisfy(section -> {
            assertThat(section.path("implicit").asBoolean()).isFalse();
            assertThat(section.path("cases").isArray()).isTrue();
            assertThat(section.path("cases").isEmpty()).isTrue();
        });
        assertThat(saved.at("/sections/0/items")).extracting(item -> item.path("questionRevisionId"))
                .containsExactly(questions.get(1), questions.get(0));
        assertThat(saved.at("/sections/1/items")).extracting(item -> item.path("questionRevisionId"))
                .containsExactly(questions.get(2), questions.get(3));
        assertThat(body(request(author, get(STRUCTURE, draft.id(), revision), null), 200)).isEqualTo(saved);
    }

    @Test
    void sectionedAuthoringKeepsExactHistoricalTextAndTheFlatPublication() throws Exception {
        var author = author("QUIZ_UPDATE");
        var other = author("QUIZ_UPDATE");
        var draft = draft(author, 4);
        var flat = publishBody(author, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var flatState = state(draft.id());
        var flatView = body(request(author, get(STRUCTURE, draft.id(), uuid(flat, "quizRevisionId")), null), 200);
        assertThat(flatView.path("sections").size()).isOne();
        assertThat(flatView.at("/sections/0/implicit").asBoolean()).isTrue();
        assertThat(flatView.at("/sections/0/items")).extracting(item -> item.path("questionRevisionId"))
                .containsExactlyElementsOf(flat.path("questionRevisionIds"));

        UUID firstId = UUID.randomUUID();
        var first = sectionCommand(firstId, flat, 2);
        var ack = body(request(author, post(SECTIONED, draft.id()), first), 200);
        assertThat(uuid(ack, "revisionId")).isEqualTo(firstId);
        assertThat(ack.path("revisionSchemaVersion").asInt()).isEqualTo(3);
        double caseReads = authorReads("3", "found");
        var material = request(author, get(STRUCTURE, draft.id(), firstId), null);
        var original = body(material, 200);
        assertThat(authorReads("3", "found")).isEqualTo(caseReads + 1);
        assertThat(material.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(original.path("sections")).extracting(section -> section.path("title").asText())
                .containsExactly("Section 1", "Section 2");
        assertThat(original.at("/sections/0/cases/0/itemIds/0")).isEqualTo(original.at("/sections/0/items/0/itemId"));
        assertThat(original.at("/sections/0/items/0/questionRevisionId")).isEqualTo(flat.at("/questionRevisionIds/0"));
        assertThat(original.at("/sections/0/cases/0/text").asText()).isEqualTo("Published passage 1");

        UUID document = savedDocument(draft.id(), "First 🌿 passage. Second passage.");
        UUID secondId = UUID.randomUUID();
        var second = sectionCommand(secondId, flat, 4);
        var source = (ObjectNode) second.at("/sections/0/cases/0/source");
        source.removeAll().put("kind", "DOCUMENT").put("documentId", document.toString()).put("sourceVersion", 0);
        var ranges = source.putArray("ranges");
        ranges.addObject().put("start", 18).put("end", 33);
        ranges.addObject().put("start", 0).put("end", 17);
        faults.sectionLostAcknowledgement = true;
        structureProblem(request(author, post(SECTIONED, draft.id()), second), 503, "UNKNOWN_OUTCOME");
        assertThat(faults.sectionReached).isTrue();
        faults.sectionLostAcknowledgement = false;
        sql.update("DELETE FROM normalized_documents WHERE id=UUID_TO_BIN(?)", document.toString());
        var secondAck = body(request(author, post(SECTIONED, draft.id()), second), 200);
        assertThat(uuid(secondAck, "revisionId")).isEqualTo(secondId);
        assertThat(body(request(author, post(SECTIONED, draft.id()), second), 200)).isEqualTo(secondAck);
        assertThat(body(request(author, post(SECTIONED, draft.id()), first), 200)).isEqualTo(ack);

        faults.layoutReads = new ArrayList<>();
        assertThat(body(request(author, get(STRUCTURE, draft.id(), firstId), null), 200)).isEqualTo(original);
        var revised = body(request(author, get(STRUCTURE, draft.id(), secondId), null), 200);
        assertThat(revised.at("/sections/0/cases/0/text").asText()).isEqualTo("Second passage.\n\nFirst 🌿 passage.");
        assertThat(revised.toString()).doesNotContain(document.toString(), "sourceVersion", "explanation", "correctAnswer");
        assertThat(faults.layoutReads).extracting(Wire::statements).containsExactly(6L, 6L);
        assertThat(faults.layoutReads).allSatisfy(wire -> assertThat(wire.bytes()).isLessThan(6_000L));
        System.out.println("#632 author layout SQL for two and four sections/cases: " + faults.layoutReads);
        faults.layoutReads = null;

        expect(request(null, get(STRUCTURE, draft.id(), firstId), null), 401);
        expect(request(null, post(SECTIONED, draft.id()), first), 401);
        var missing = structureProblem(request(author, get(STRUCTURE, draft.id(), UUID.randomUUID()), null), 404, "UNAVAILABLE");
        assertThat(structureProblem(request(other, get(STRUCTURE, draft.id(), firstId), null), 404, "UNAVAILABLE"))
                .isEqualTo(missing);
        structureProblem(request(other, post(SECTIONED, draft.id()), first), 404, "UNAVAILABLE");
        var differentQuiz = draft(author, 1);
        structureProblem(request(author, get(STRUCTURE, differentQuiz.id(), firstId), null), 404, "UNAVAILABLE");
        structureProblem(request(author, post(SECTIONED, differentQuiz.id()), sectionCommand(UUID.randomUUID(), flat, 2)),
                404, "UNAVAILABLE");
        ((ObjectNode) first.at("/sections/0")).put("title", "Changed input");
        structureProblem(request(author, post(SECTIONED, draft.id()), first), 409, "IDENTITY_CONFLICT");
        assertThat(state(draft.id())).isEqualTo(flatState);
    }

    @Test
    void sectionedAuthoringRejectsMalformedAndForeignInputsAndRollsBackAnActualWrite() throws Exception {
        var author = author("QUIZ_UPDATE");
        var draft = draft(author, 2);
        var flat = publishBody(author, draft.id(), UUID.randomUUID(), 0, draft.questions());
        UUID key = UUID.randomUUID();
        var command = sectionCommand(key, flat, 1);

        var bad = command.deepCopy();
        ((ObjectNode) bad.at("/sections/0/cases/0/source")).put("text", 105);
        structureProblem(request(author, post(SECTIONED, draft.id()), bad), 400, "INVALID_INPUT");
        bad = command.deepCopy();
        ((ObjectNode) bad.at("/sections/0/cases/0")).put("atomic", "true");
        structureProblem(request(author, post(SECTIONED, draft.id()), bad), 400, "INVALID_INPUT");
        bad = command.deepCopy();
        ((ObjectNode) bad.at("/sections/0")).putArray("questionRevisionIds").add(UUID.randomUUID().toString());
        structureProblem(request(author, post(SECTIONED, draft.id()), bad), 422, "INVALID_STRUCTURE");
        var document = savedDocument(draft(author("QUIZ_UPDATE"), 1).id(), "Foreign passage");
        bad = command.deepCopy();
        var source = (ObjectNode) bad.at("/sections/0/cases/0/source");
        source.removeAll().put("kind", "DOCUMENT").put("documentId", document.toString()).put("sourceVersion", 0);
        source.putArray("ranges").addObject().put("start", 0).put("end", 7);
        structureProblem(request(author, post(SECTIONED, draft.id()), bad), 404, "UNAVAILABLE");
        source.put("documentId", savedDocument(draft.id(), "Owned passage").toString()).put("sourceVersion", 1);
        structureProblem(request(author, post(SECTIONED, draft.id()), bad), 409, "STALE_SOURCE");
        var malformedDirect = command.deepCopy();
        ((ObjectNode) malformedDirect.at("/sections/0/cases/0/source")).put("sourceVersion", 0);
        structureProblem(request(author, post(SECTIONED, draft.id()), malformedDirect), 400, "INVALID_INPUT");
        source.put("text", "Unexpected field");
        structureProblem(request(author, post(SECTIONED, draft.id()), bad), 400, "INVALID_INPUT");
        source.remove("text");
        source.putArray("ranges");
        structureProblem(request(author, post(SECTIONED, draft.id()), bad), 400, "INVALID_INPUT");
        assertThat(readCasePublicationCount(key)).isZero();

        faults.sectionRollback = true;
        structureProblem(request(author, post(SECTIONED, draft.id()), command), 503, "PERSISTENCE_UNAVAILABLE");
        assertThat(faults.sectionReached).isTrue();
        faults.sectionRollback = false;
        for (var tableAndKey : Map.of("quiz_revisions", "id", "quiz_case_content_publications", "quiz_revision_id",
                "quiz_revision_case_texts", "quiz_revision_id").entrySet()) {
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM " + tableAndKey.getKey()
                    + " WHERE " + tableAndKey.getValue() + "=UUID_TO_BIN(?)", Integer.class, key.toString())).isZero();
        }
        structureProblem(request(author, get(STRUCTURE, draft.id(), key), null), 404, "UNAVAILABLE");
        assertThat(uuid(body(request(author, post(SECTIONED, draft.id()), command), 200), "revisionId")).isEqualTo(key);
    }

    @Test
    void sectionedAuthoringPublishesNamedGroupedAndFullSchemasAndRunnableExamples() throws Exception {
        var summary = body(request(null, get("/api/v1/api-summary"), null), 200);
        assertThat(summary.toString()).contains("/v3/api-docs/quizzes");
        for (var docs : List.of("/v3/api-docs/quizzes", "/v3/api-docs")) {
            var spec = body(request(null, get(docs), null), 200);
            var operation = spec.path("paths").path(SECTIONED).path("post");
            var read = spec.path("paths").path(STRUCTURE).path("get");
            assertThat(operation.path("operationId").asText()).isEqualTo("publishSectionedQuiz");
            assertThat(read.path("operationId").asText()).isEqualTo("readAuthorQuizRevisionStructure");
            assertThat(operation.path("security").toString()).contains("bearerAuth");
            assertThat(read.path("security").toString()).contains("bearerAuth");
            assertThat(read.at("/responses/200/content/application~1json/schema/$ref").asText()).endsWith("/AuthorQuizRevisionStructure");
            assertThat(operation.at("/responses/200/content/application~1json/schema/$ref").asText())
                    .endsWith("/SectionedQuizPublicationAcknowledgement");
            assertThat(operation.at("/requestBody/content/application~1json/schema/$ref").asText()).endsWith("/PublishSectionedQuizRequest");
            assertThat(operation.at("/responses/409/content/application~1problem+json/schema/$ref").asText())
                    .endsWith("/QuizStructureProblemDetail");
            assertThat(spec.at("/components/schemas/QuizStructureProblemDetail/properties/instance/format").asText())
                    .isEqualTo("uri-reference");
            var sourceProperty = spec.at("/components/schemas/PublishQuizCase/properties/source");
            var caseSource = sourceProperty.has("$ref")
                    ? spec.at(sourceProperty.path("$ref").asText().substring(1)) : sourceProperty;
            assertThat(caseSource.at("/discriminator/propertyName").asText()).isEqualTo("kind");
            assertThat(caseSource.path("oneOf")).extracting(node -> node.path("$ref").asText())
                    .containsExactlyInAnyOrder("#/components/schemas/DirectQuizCaseText", "#/components/schemas/DocumentQuizCaseText");
            var directSchema = spec.at("/components/schemas/DirectQuizCaseText");
            var documentSchema = spec.at("/components/schemas/DocumentQuizCaseText");
            assertThat(directSchema.path("additionalProperties").isBoolean()
                    && !directSchema.path("additionalProperties").asBoolean()).as("Direct closure %s", directSchema).isTrue();
            assertThat(documentSchema.path("additionalProperties").isBoolean()
                    && !documentSchema.path("additionalProperties").asBoolean()).as("Document closure %s", documentSchema).isTrue();
            assertThat(directSchema.at("/properties/kind/enum")).as("Direct source schema %s", directSchema).extracting(JsonNode::asText)
                    .containsExactly("DIRECT");
            assertThat(documentSchema.at("/properties/kind/enum")).as("Document source schema %s", documentSchema).extracting(JsonNode::asText)
                    .containsExactly("DOCUMENT");
            var media = operation.at("/requestBody/content/application~1json");
            var examples = media.path("examples");
            assertThat(examples.size()).isEqualTo(3);
            for (var example : examples) {
                assertThat(matchesFormSchema(spec, media.path("schema"), example.path("value"), 0))
                        .as("%s source example, property %s and source variants %s %s", example.path("value"), caseSource,
                                spec.at("/components/schemas/DirectQuizCaseText"), spec.at("/components/schemas/DocumentQuizCaseText")).isTrue();
                var parsed = json.treeToValue(example.path("value"), uk.gegc.quizmaker.features.quiz.api.dto.PublishSectionedQuizRequest.class);
                assertThat(parsed.command(UUID.randomUUID()).sections()).isNotEmpty();
            }
            var directWithExtra = (ObjectNode) examples.at("/Direct text/value").deepCopy();
            ((ObjectNode) directWithExtra.at("/sections/0/cases/0/source")).put("sourceVersion", 0);
            var documentWithExtra = (ObjectNode) examples.at("/Saved document/value").deepCopy();
            ((ObjectNode) documentWithExtra.at("/sections/0/cases/0/source")).put("text", "Unexpected field");
            var documentWithoutRanges = (ObjectNode) examples.at("/Saved document/value").deepCopy();
            ((ObjectNode) documentWithoutRanges.at("/sections/0/cases/0/source")).putArray("ranges");
            for (var invalid : List.of(directWithExtra, documentWithExtra, documentWithoutRanges)) {
                assertThat(matchesFormSchema(spec, media.path("schema"), invalid, 0))
                        .as("%s rejects %s against %s %s %s %s %s", docs, invalid, caseSource, directSchema, documentSchema,
                                spec.at("/components/schemas/PublishSectionedQuizRequest"),
                                spec.at("/components/schemas/PublishQuizSection")).isFalse();
            }
            var output = read.at("/responses/200/content/application~1json");
            var example = output.at("/examples/Structured revision/value");
            assertThat(matchesFormSchema(spec, output.path("schema"), example, 0)).isTrue();
            var ack = operation.at("/responses/200/content/application~1json");
            assertThat(matchesFormSchema(spec, ack.path("schema"), ack.at("/examples/Committed revision/value"), 0))
                    .as("Acknowledgement example %s and schema %s", ack,
                            spec.at("/components/schemas/SectionedQuizPublicationAcknowledgement")).isTrue();
            assertThat(matchesFormSchema(spec, ack.path("schema"), ack.at("/examples/Committed sections without cases/value"), 0)).isTrue();
            assertThat(json.treeToValue(example,
                    uk.gegc.quizmaker.features.quiz.api.dto.AuthorQuizRevisionStructure.class).sections()).hasSize(1);
        }
        assertThat(body(request(null, get("/v3/api-docs/attempts"), null), 200).path("paths").has(SECTIONED)).isFalse();
    }

    @Test
    void sectionedAuthoringOpenApiAndHttpEnforceTheSameLowerBounds() throws Exception {
        var author = author("QUIZ_UPDATE");
        var draft = draft(author, 2);
        var flat = publishBody(author, draft.id(), UUID.randomUUID(), 0, draft.questions());
        UUID key = UUID.randomUUID();
        var valid = sectionCommand(key, flat, 1);
        ((ObjectNode) valid.at("/sections/0")).put("title", "A");
        String sourcePath = "/sections/0/cases/0/source";
        var source = (ObjectNode) valid.at(sourcePath);
        UUID document = savedDocument(draft.id(), "Owned passage");
        source.removeAll().put("kind", "DOCUMENT").put("documentId", document.toString()).put("sourceVersion", 0);
        source.putArray("ranges").addObject().put("start", 0).put("end", 1);

        var negativeVersion = valid.deepCopy();
        ((ObjectNode) negativeVersion.at(sourcePath)).put("sourceVersion", -1);
        var negativeStart = valid.deepCopy();
        ((ObjectNode) negativeStart.at(sourcePath + "/ranges/0")).put("start", -1);
        var zeroEnd = valid.deepCopy();
        ((ObjectNode) zeroEnd.at(sourcePath + "/ranges/0")).put("end", 0);
        var emptyTitle = valid.deepCopy();
        ((ObjectNode) emptyTitle.at("/sections/0")).put("title", "");
        var invalid = List.of(negativeVersion, negativeStart, zeroEnd, emptyTitle);

        for (String path : List.of("/v3/api-docs", "/v3/api-docs/quizzes")) {
            var spec = body(request(null, get(path), null), 200);
            var schema = spec.path("paths").path(SECTIONED).at("/post/requestBody/content/application~1json/schema");
            assertThat(matchesFormSchema(spec, schema, valid, 0)).as("%s accepts the lower bounds", path).isTrue();
            for (var command : invalid) {
                assertThat(matchesFormSchema(spec, schema, command, 0)).as("%s rejects %s", path, command).isFalse();
            }
        }
        for (var command : invalid) {
            structureProblem(request(author, post(SECTIONED, draft.id()), command), 400, "INVALID_INPUT");
        }
        assertThat(readCasePublicationCount(key)).isZero();
        assertThat(body(request(author, post(SECTIONED, draft.id()), valid), 200).path("revisionSchemaVersion").asInt())
                .isEqualTo(3);
    }

    @Test
    void sectionedAuthoringUsesCodePointLimitsAndRejectsBlankTitlesAndPassages() throws Exception {
        var author = author("QUIZ_UPDATE");
        var draft = draft(author, 4);
        var flat = publishBody(author, draft.id(), UUID.randomUUID(), 0, draft.questions());
        UUID key = UUID.randomUUID();
        var valid = sectionCommand(key, flat, 2);
        String title = "A".repeat(99) + "🌿";
        String instructions = "B".repeat(999) + "📖";
        String passage = " 🌿 ";
        ((ObjectNode) valid.at("/sections/0")).put("title", title).put("instructions", instructions);
        ((ObjectNode) valid.at("/sections/0/cases/0/source")).put("text", passage);
        ((ObjectNode) valid.at("/sections/1")).put("instructions", " \u2003");
        UUID sectionsOnlyKey = UUID.randomUUID();
        var sectionsOnly = valid.deepCopy().put("revisionId", sectionsOnlyKey.toString());
        sectionsOnly.withArray("sections").forEach(section -> ((ObjectNode) section).putArray("cases"));

        var longTitle = valid.deepCopy();
        ((ObjectNode) longTitle.at("/sections/0")).put("title", title + "C");
        var longInstructions = valid.deepCopy();
        ((ObjectNode) longInstructions.at("/sections/0")).put("instructions", instructions + "D");
        var invalid = new ArrayList<>(List.of(longTitle, longInstructions));
        for (String blank : List.of(" ", "\0")) {
            var blankTitle = valid.deepCopy();
            ((ObjectNode) blankTitle.at("/sections/0")).put("title", blank);
            invalid.add(blankTitle);
            var blankPassage = valid.deepCopy();
            ((ObjectNode) blankPassage.at("/sections/0/cases/0/source")).put("text", blank);
            invalid.add(blankPassage);
        }
        var unicodeBlankTitle = valid.deepCopy();
        ((ObjectNode) unicodeBlankTitle.at("/sections/0")).put("title", "\t\u2003");
        invalid.add(unicodeBlankTitle);
        var unicodeBlankPassage = valid.deepCopy();
        ((ObjectNode) unicodeBlankPassage.at("/sections/0/cases/0/source")).put("text", "\t\u2003");

        for (String path : List.of("/v3/api-docs", "/v3/api-docs/quizzes")) {
            var spec = body(request(null, get(path), null), 200);
            var schema = spec.path("paths").path(SECTIONED).at("/post/requestBody/content/application~1json/schema");
            assertThat(matchesFormSchema(spec, schema, valid, 0)).as("%s accepts emoji at both limits", path).isTrue();
            assertThat(matchesFormSchema(spec, schema, sectionsOnly, 0)).as("%s accepts sections without cases", path).isTrue();
            for (int index = 0; index < invalid.size(); index++) {
                assertThat(matchesFormSchema(spec, schema, invalid.get(index), 0))
                        .as("%s rejects invalid text fixture %s", path, index).isFalse();
            }
            assertThat(matchesFormSchema(spec, schema, unicodeBlankPassage, 0))
                    .as("%s rejects a Unicode whitespace-only passage", path).isFalse();
        }
        for (var command : invalid) {
            structureProblem(request(author, post(SECTIONED, draft.id()), command), 400, "INVALID_INPUT");
        }
        var unusablePassage = body(request(author, post(SECTIONED, draft.id()), unicodeBlankPassage), 422);
        assertThat(unusablePassage.path("code").asText()).isEqualTo("QUIZ_STRUCTURE_INVALID_SELECTION");
        assertThat(readCasePublicationCount(key)).isZero();
        assertThat(fresh(() -> count("quiz_revisions", draft.id()))).isOne();

        for (var command : List.of(valid, sectionsOnly)) {
            UUID revision = uuid(command, "revisionId");
            var ack = body(request(author, post(SECTIONED, draft.id()), command), 200);
            assertThat(ack.path("revisionSchemaVersion").asInt()).isEqualTo(revision.equals(key) ? 3 : 2);
            assertThat(body(request(author, post(SECTIONED, draft.id()), command), 200)).isEqualTo(ack);
            assertThat(readCasePublicationCount(revision)).isOne();
            var saved = body(request(author, get(STRUCTURE, draft.id(), revision), null), 200);
            assertThat(saved.at("/sections/0/title").asText()).isEqualTo(title);
            assertThat(saved.at("/sections/0/instructions").asText()).isEqualTo(instructions);
            assertThat(saved.at("/sections/1/instructions").asText()).isEqualTo(" \u2003");
            if (revision.equals(key)) assertThat(saved.at("/sections/0/cases/0/text").asText()).isEqualTo(passage);
        }
    }

    @Test
    void publicationRequiresOneCompleteJsonDocumentBeforeWriting() throws Exception {
        var author = author("QUIZ_UPDATE");
        var draft = draft(author, 1);
        var command = publicationCommand(UUID.randomUUID(), 0, draft.questions()).toString();

        for (String suffix : List.of(" {}", " {")) {
            problem(publishJson(author, draft.id(), command + suffix), 400, "INVALID_INPUT");
            assertThat(state(draft.id())).isEqualTo(new State(0, null, 0, 0));
            assertThat(fresh(() -> count("quiz_revisions", draft.id()))).isZero();
        }
        expect(request(author, post(PUBLICATIONS, draft.id()).contentType("text/plain").content(command), null), 415);
        assertThat(state(draft.id())).isEqualTo(new State(0, null, 0, 0));

        var ack = body(publishJson(author, draft.id(), command + " \n\t"), 200);
        assertAcknowledgement(ack, draft.id(), 1, draft.questions());
        assertThat(state(draft.id())).isEqualTo(new State(1, uuid(ack, "quizRevisionId"), 1, 1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"DEBUG", "TRACE"})
    void springMvcDiagnosticsDoNotLogPublicationRequestOrAcknowledgementValues(String level) throws Exception {
        var author = author("QUIZ_UPDATE");
        var draft = draft(author, 2);
        var key = UUID.randomUUID();
        var command = publicationCommand(key, 0, draft.questions());
        String invalidUuid = "PRIVATE_PUBLICATION_UUID";
        long invalidVersion = -543219876;
        var loggers = List.of((Logger) LoggerFactory.getLogger("org.springframework.web.servlet.mvc.method.annotation"),
                (Logger) LoggerFactory.getLogger("org.springframework.web.method"));
        var previousLevels = loggers.stream().map(Logger::getLevel).toList();
        var previousAdditivity = loggers.stream().map(Logger::isAdditive).toList();
        Thread requestThread = Thread.currentThread();
        var captured = new ListAppender<ILoggingEvent>() {
            @Override
            protected void append(ILoggingEvent event) {
                if (Thread.currentThread() == requestThread) {
                    event.prepareForDeferredProcessing();
                    super.append(event);
                }
            }
        };
        captured.setContext(loggers.get(0).getLoggerContext());
        captured.start();
        loggers.forEach(logger -> {
            logger.addAppender(captured);
            logger.setAdditive(false);
            logger.setLevel(Level.toLevel(level));
        });
        try {
            var ack = body(publishJson(author, draft.id(), command.toString()), 200);
            assertAcknowledgement(ack, draft.id(), 1, draft.questions());
            var malformed = command.deepCopy().put("commandId", invalidUuid);
            var invalid = command.deepCopy().put("expectedPublicationVersion", invalidVersion);
            problem(publishJson(author, draft.id(), malformed.toString()), 400, "INVALID_INPUT");
            problem(publishJson(author, draft.id(), invalid.toString()), 400, "INVALID_INPUT");
            assertThat(state(draft.id())).isEqualTo(new State(1, uuid(ack, "quizRevisionId"), 1, 1));

            var messages = captured.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages.stream().anyMatch(message -> message.contains("PublishQuizRevisionRequest[redacted]")))
                    .as("MVC recorded a diagnostic for the valid command").isTrue();
            assertThat(messages.stream().filter(message -> message.contains("Could not resolve parameter")).count())
                    .as("MVC recorded both argument failures").isEqualTo(2);
            var diagnostics = captured.list.stream().map(event -> event.getFormattedMessage() +
                    (event.getThrowableProxy() == null ? "" : ThrowableProxyUtil.asString(event.getThrowableProxy()))).toList();
            var forbidden = new ArrayList<>(List.of(key.toString(), invalidUuid, Long.toString(invalidVersion),
                    "commandId=", "questionOrder=", "expectedPublicationVersion="));
            draft.questions().forEach(id -> forbidden.add(id.toString()));
            assertThat(diagnostics.stream().noneMatch(message -> forbidden.stream().anyMatch(message::contains)))
                    .as("MVC diagnostics do not expose publication request fields").isTrue();

            var publishedIds = new ArrayList<String>();
            ack.required("questionRevisionIds").forEach(id -> publishedIds.add(id.asText()));
            assertThat(diagnostics.stream().noneMatch(message -> publishedIds.stream().anyMatch(message::contains)))
                    .as("MVC diagnostics do not expose the published question revision IDs returned in JSON").isTrue();
            assertThat(captured.list.stream().anyMatch(event -> event.getLoggerName().endsWith(".HttpEntityMethodProcessor")
                            && event.getFormattedMessage().contains("Writing [QuizRevisionPublicationResponse")))
                    .as("MVC logged a diagnostic while writing the acknowledgement").isTrue();
        } finally {
            for (int i = 0; i < loggers.size(); i++) {
                var logger = loggers.get(i);
                logger.detachAppender(captured);
                logger.setLevel(previousLevels.get(i));
                logger.setAdditive(previousAdditivity.get(i));
            }
            captured.stop();
        }
    }

    @Test
    void ordinaryAuthorPublishesInTheRequestedOrderAndCanReplayAfterAReplacement() throws Exception {
        var author = author("QUIZ_UPDATE", "ATTEMPT_CREATE", "ATTEMPT_READ");
        var moderator = persona("QUIZ_MODERATE");
        var draft = draft(author, 3);
        var changedTitle = json.createObjectNode().put("title", "Cells and their organelles");
        var savedDraft = body(request(author, patch(API + "/{quiz}", draft.id()), changedTitle), 200);
        assertThat(savedDraft.path("title").asText()).isEqualTo("Cells and their organelles");
        assertThat(state(draft.id())).isEqualTo(new State(0, null, 0, 0));

        expect(request(author, post(API + "/{quiz}/submit-for-review", draft.id()), null), 204);
        expect(request(moderator, post("/api/v1/admin/quizzes/{quiz}/approve", draft.id()), null), 204);
        assertThat(state(draft.id())).isEqualTo(new State(0, null, 0, 0));
        var started = body(request(author, post("/api/v1/attempts/quizzes/{quiz}", draft.id()),
                json.createObjectNode().put("mode", "ALL_AT_ONCE")), 201);
        assertThat(started.path("totalQuestions").asInt()).isEqualTo(3);
        UUID attempt = uuid(started, "attemptId");

        var order = List.of(draft.questions().get(2), draft.questions().get(0), draft.questions().get(1));
        UUID key = UUID.randomUUID();
        var first = publishBody(author, draft.id(), key, 0, order);
        assertAcknowledgement(first, draft.id(), 1, order);
        UUID firstRevision = uuid(first, "quizRevisionId");
        assertThat(state(draft.id())).isEqualTo(new State(1, firstRevision, 1, 1));

        var second = publishBody(author, draft.id(), UUID.randomUUID(), 1, draft.questions());
        assertAcknowledgement(second, draft.id(), 2, draft.questions());
        assertThat(uuid(second, "quizRevisionId")).isNotEqualTo(firstRevision);
        assertThat(publishBody(author, draft.id(), key, 0, order)).isEqualTo(first);
        problem(publish(author, draft.id(), key, 0, draft.questions()), 409, "COMMAND_CONFLICT");
        problem(publish(author, draft.id(), UUID.randomUUID(), 0, order), 409, "STALE_PUBLICATION");
        assertThat(state(draft.id())).isEqualTo(new State(2, uuid(second, "quizRevisionId"), 2, 2));

        var answer = json.createObjectNode().put("questionId", order.get(0).toString());
        answer.set("response", contract(QuestionContracts.View.RESPONSE));
        var feedback = body(request(author, post("/api/v1/attempts/{attempt}/answers", attempt), answer), 200);
        assertThat(feedback.path("score").doubleValue()).isEqualTo(1.0);
        assertThat(feedback.path("correctAnswerAvailability").asText()).isEqualTo("NOT_INCLUDED");
        var completed = body(request(author, post("/api/v1/attempts/{attempt}/complete", attempt), null), 200);
        assertThat(completed.path("correctCount").asInt()).isOne();
        assertThat(state(draft.id())).isEqualTo(new State(2, uuid(second, "quizRevisionId"), 2, 2));
    }

    @Test
    void quizAndQuestionAuthorityDenyWithoutDisclosingExistenceOrWritingPublicationState() throws Exception {
        var owner = author("QUIZ_UPDATE");
        var peer = author("QUIZ_UPDATE");
        var restricted = author();
        var moderator = persona("QUIZ_MODERATE", "QUIZ_UPDATE");
        var owned = draft(owner, 2);
        var foreign = draft(peer, 1);
        var noPermission = draft(restricted, 1);
        UUID key = UUID.randomUUID();
        var unauthenticated = publish(null, owned.id(), key, 0, owned.questions());
        expect(unauthenticated, 401);
        assertThat(unauthenticated.getResponse().getContentType()).startsWith("application/problem+json");

        var missing = problem(publish(owner, UUID.randomUUID(), key, 0, owned.questions()), 404, "UNAVAILABLE");
        assertThat(problem(publish(peer, owned.id(), key, 0, owned.questions()), 404, "UNAVAILABLE")).isEqualTo(missing);
        assertThat(problem(publish(restricted, noPermission.id(), key, 0, noPermission.questions()), 404, "UNAVAILABLE"))
                .isEqualTo(missing);
        problem(publish(owner, owned.id(), key, 0, List.of(owned.questions().get(0))), 422, "INVALID_CONTENT");
        problem(publish(owner, owned.id(), key, 0, List.of(owned.questions().get(0), owned.questions().get(0))),
                400, "INVALID_INPUT");
        assertThat(state(owned.id())).isEqualTo(new State(0, null, 0, 0));
        assertThat(state(noPermission.id())).isEqualTo(new State(0, null, 0, 0));

        UUID foreignQuestion = foreign.questions().get(0);
        expect(request(moderator, post(API + "/{quiz}/questions/{question}", owned.id(), foreignQuestion), null), 204);
        var combined = new ArrayList<>(owned.questions());
        combined.add(foreignQuestion);
        assertThat(problem(publish(owner, owned.id(), key, 0, combined), 404, "UNAVAILABLE")).isEqualTo(missing);
        assertThat(state(owned.id())).isEqualTo(new State(0, null, 0, 0));
        var admitted = publishBody(moderator, owned.id(), UUID.randomUUID(), 0, combined);
        assertAcknowledgement(admitted, owned.id(), 1, combined);

        // A draft can become public through existing moderation authority; its owner still cannot publish it.
        body(request(moderator, patch(API + "/{quiz}", foreign.id()),
                json.createObjectNode().put("visibility", "PUBLIC")), 200);
        assertThat(problem(publish(peer, foreign.id(), key, 0, foreign.questions()), 404, "UNAVAILABLE")).isEqualTo(missing);
        assertThat(state(foreign.id())).isEqualTo(new State(0, null, 0, 0));
        assertAcknowledgement(publishBody(moderator, foreign.id(), key, 0, foreign.questions()),
                foreign.id(), 1, foreign.questions());
        var ownerControl = draft(owner, 1);
        assertAcknowledgement(publishBody(owner, ownerControl.id(), key, 0, ownerControl.questions()),
                ownerControl.id(), 1, ownerControl.questions());
    }

    @Test
    void versionedDifficultyAuthoringValidatesNumericInputAndPreservesLegacyEdits() throws Exception {
        var teacher = author("QUIZ_UPDATE", "QUESTION_UPDATE");
        var outsider = author("QUIZ_UPDATE", "QUESTION_UPDATE");
        var quiz = draft(teacher, 0);
        var created = new ArrayList<UUID>();
        for (int grade = 1; grade <= 5; grade++) {
            var create = difficultyQuestion("Synthetic difficulty " + grade);
            create.putArray("quizIds").add(quiz.id().toString());
            addDifficulty(create, grade);
            created.add(uuid(body(request(teacher, post("/api/v1/questions"), create), 201), "questionId"));
        }
        var defaultDraft = difficultyQuestion("Default difficulty");
        defaultDraft.putArray("quizIds").add(quiz.id().toString());
        UUID defaultQuestion = uuid(body(request(teacher, post("/api/v1/questions"), defaultDraft), 201), "questionId");
        assertDifficulty(readQuestion(teacher, defaultQuestion), 3, "Medium", "RECORDED");
        var labels = List.of("Very Easy", "Easy", "Medium", "Hard", "Very Hard");
        for (int grade = 1; grade <= 5; grade++) {
            var saved = readQuestion(teacher, created.get(grade - 1));
            assertDifficulty(saved, grade, labels.get(grade - 1), "RECORDED");
            assertThat(saved.path("difficulty").asText()).isEqualTo(
                    List.of("EASY", "EASY", "MEDIUM", "HARD", "HARD").get(grade - 1));
        }

        for (int grade : List.of(1, 5)) {
            var question = created.get(grade - 1);
            var echo = difficultyQuestion("Edited through the old form").put("difficulty", grade == 1 ? "EASY" : "HARD");
            assertDifficulty(body(request(teacher, patch("/api/v1/questions/{id}", question), echo), 200),
                    grade, labels.get(grade - 1), "RECORDED");
            var conflict = difficultyQuestion("This edit must roll back").put("difficulty", "MEDIUM");
            expect(request(teacher, patch("/api/v1/questions/{id}", question), conflict), 409);
            assertThat(readQuestion(teacher, question).path("questionText").asText()).isEqualTo("Edited through the old form");

            var bulk = json.createObjectNode().put("difficulty", "MEDIUM");
            bulk.putArray("questionIds").add(question.toString());
            var response = body(request(teacher, patch("/api/v1/questions/bulk-update"), bulk), 200);
            assertThat(response.at("/items/0/outcome").asText()).isEqualTo("CONFLICT");
        }

        var harder = created.get(4);
        for (String value : List.of("0", "6", "4.5", "\"5\"", "null", "1e0")) {
            var invalid = addDifficulty(difficultyQuestion("Invalid numeric difficulty"), 5).toString()
                    .replace("\"grade\":5", "\"grade\":" + value);
            expect(request(teacher, patch("/api/v1/questions/{id}", harder)
                    .contentType("application/json").content(invalid), null), 400);
        }
        var unknown = addDifficulty(difficultyQuestion("Unknown scale"), 5);
        ((ObjectNode) unknown.path("difficultyLevel")).put("scaleVersion", "difficulty-scale/v2");
        expect(request(teacher, patch("/api/v1/questions/{id}", harder), unknown), 400);
        expect(request(teacher, patch("/api/v1/questions/{id}", harder),
                addDifficulty(difficultyQuestion("Two different grades").put("difficulty", "EASY"), 5)), 400);
        expect(request(teacher, patch("/api/v1/questions/{id}", harder),
                difficultyQuestion("Null is not omission").putNull("difficultyLevel")), 400);
        expect(request(outsider, patch("/api/v1/questions/{id}", harder),
                addDifficulty(difficultyQuestion("Wrong owner"), 2)), 403);
        assertDifficulty(readQuestion(teacher, harder), 5, "Very Hard", "RECORDED");
        var page = body(request(teacher, get("/api/v1/questions").param("quizId", quiz.id().toString()), null), 200);
        assertThat(page.path("content").findValues("difficultyLevel")).hasSize(6);

        var detached = uuid(body(request(teacher, post("/api/v1/questions"),
                addDifficulty(difficultyQuestion("A question outside any quiz"), 1)), 201), "questionId");
        assertDifficulty(readQuestion(teacher, detached), 1, "Very Easy", "RECORDED");
        expect(request(outsider, get("/api/v1/questions/{id}", detached), null), 403);
        var change = addDifficulty(difficultyQuestion("Edit by the confirmed question owner"), 4);
        expect(request(outsider, patch("/api/v1/questions/{id}", detached), change), 403);
        assertDifficulty(body(request(teacher, patch("/api/v1/questions/{id}", detached), change), 200),
                4, "Hard", "RECORDED");
        assertDifficulty(readQuestion(teacher, detached), 4, "Hard", "RECORDED");

        UUID unconfirmed = UUID.randomUUID();
        sql.update("""
                INSERT INTO questions (id, type, difficulty, question, content, source_owner_id)
                VALUES (UUID_TO_BIN(?), 'TRUE_FALSE', 'HARD', 'Legacy question without authority evidence',
                        '{"answer":true}', UUID_TO_BIN(?))
                """, unconfirmed.toString(), teacher.id().toString());
        expect(request(teacher, get("/api/v1/questions/{id}", unconfirmed), null), 403);
    }


    private ObjectNode adaptiveInput(JsonNode publication, UUID topic) {
        var input = json.createObjectNode().put("quizRevisionId", publication.path("quizRevisionId").asText())
                .put("quizPublicationVersion", publication.path("publicationVersion").asLong());
        var config = input.putObject("configuration").put("version", 1);
        config.putArray("excludedQuestionRevisionIds");
        for (var name : List.of("first", "afterCorrect", "afterIncorrect"))
            config.putObject(name).put("topicId", topic.toString()).put("difficulty", 2).putArray("reserves");
        return input;
    }

    private ObjectNode adaptiveStages(JsonNode publication, int limit) {
        var input = json.createObjectNode().put("quizRevisionId", publication.path("quizRevisionId").asText())
                .put("quizPublicationVersion", publication.path("publicationVersion").asLong());
        var config = input.putObject("configuration").put("version", 2);
        config.putArray("excludedQuestionRevisionIds");
        config.putObject("staircase").put("passingPoints", 6).putArray("stages").addObject()
                .put("points", 2).put("answerLimit", limit).putObject("requirement")
                .put("difficulty", 2).putArray("reserves");
        return input;
    }

    private ObjectNode adaptiveCommand(Persona teacher, UUID quiz, ObjectNode input) throws Exception {
        return adaptiveCommand(input, body(request(teacher, post(COVERAGE, quiz), input), 200));
    }

    private ObjectNode adaptiveCommand(ObjectNode input, JsonNode preview) {
        return input.deepCopy().put("commandId", UUID.randomUUID().toString())
                .put("expectedFingerprint", preview.path("fingerprint").asText());
    }

    @Test void adaptivePreviewCountsDistinctFrozenMetadataAndRejectsTheFirstUncoveredContinuation() throws Exception {
        var teacher = author("QUIZ_UPDATE", "TAG_CREATE", "TAG_READ");
        var topic = createTopic(teacher, newTopic("Geometry"));
        var reads = new ArrayList<Wire>();
        for (int size : List.of(6, 20)) {
            var quiz = draft(teacher, size);
            for (var id : quiz.questions())
                sql.update("INSERT INTO question_topic_bindings VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?))",
                        id.toString(), topic.toString());
            var flat = publishBody(teacher, quiz.id(), UUID.randomUUID(), 0, quiz.questions());
            sql.update("DELETE FROM question_topic_bindings WHERE question_id=UUID_TO_BIN(?)", quiz.questions().get(0).toString());
            var input = adaptiveInput(flat, topic);
            faults.adaptiveReads = reads;
            var response = request(teacher, post(COVERAGE, quiz.id()), input);
            faults.adaptiveReads = null;
            assertThat(response.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
            var preview = body(response, 200);
            assertThat(preview.path("fingerprint").asText()).matches("[0-9a-f]{64}");
            assertThat(preview.path("stale").asBoolean(true)).isFalse();
            assertThat(preview.path("eligibleTotal").asInt()).isEqualTo(size);
            assertThat(preview.path("requiredMinimum").asInt()).isEqualTo(5);
            assertThat(preview.path("maximumItems").asInt()).isEqualTo(20);
            assertThat(preview.path("sufficient").booleanValue()).isEqualTo(size == 20);
            assertThat(preview.at("/counts/0/eligible").asInt()).isEqualTo(size);
            assertThat(preview.toString()).doesNotContain("Synthetic", "answer", "questionId",
                    flat.at("/questionRevisionIds/0").asText(), quiz.questions().get(0).toString());
            var command = adaptiveCommand(teacher, quiz.id(), input);
            var publication = request(teacher, post(ADAPTIVE, quiz.id()), command);
            if (size == 6) {
                var gap = problem(publication, 422, "ADAPTIVE_INSUFFICIENT").path("gap");
                assertThat(gap).isEqualTo(preview.path("gap"));
                assertThat(gap.path("position").asInt()).isEqualTo(7);
                assertThat(fresh(() -> count("quiz_adaptive_configurations", quiz.id()))).isZero();
                assertThat(fresh(() -> count("quiz_adaptive_receipts", quiz.id()))).isZero();
                assertThat(fresh(() -> count("quiz_publications", quiz.id()))).isOne();
                continue;
            }
            var saved = body(publication, 200);
            assertThat(saved.path("fingerprint")).isEqualTo(preview.path("fingerprint"));
            assertThat(body(request(teacher, post(ADAPTIVE, quiz.id()), command), 200).path("replayed").asBoolean()).isTrue();
            revokeTopicRead(teacher);
            problem(request(teacher, post(COVERAGE, quiz.id()), input), 404, "UNAVAILABLE");
            problem(request(teacher, post(ADAPTIVE, quiz.id()), command), 404, "UNAVAILABLE");
        }
        assertThat(reads).hasSize(2);
        assertThat(reads.get(0).statements()).isEqualTo(3L).isEqualTo(reads.get(1).statements());
        assertThat(reads.get(1).rows()).isGreaterThan(reads.get(0).rows());
    }

    @Test void adaptiveThreeStagesRequireTheTenthEasyQuestionAndAllowAtMostEightyPoints() throws Exception {
        var teacher = author("QUIZ_UPDATE");
        var quiz = draft(teacher, 0).id();
        record Pool(int grade, int size) { }
        var bank = List.of(new Pool(2, 10), new Pool(3, 16), new Pool(4, 12));
        var questions = new ArrayList<UUID>();
        for (var pool : bank) {
            for (int i = 0; i < pool.size(); i++) {
                var question = addDifficulty(difficultyQuestion("Synthetic question " + questions.size()), pool.grade());
                question.putArray("quizIds").add(quiz.toString());
                questions.add(uuid(body(request(teacher, post("/api/v1/questions"), question), 201), "questionId"));
            }
        }
        var flat = publishBody(teacher, quiz, UUID.randomUUID(), 0, questions);
        var input = json.createObjectNode().put("quizRevisionId", flat.path("quizRevisionId").asText())
                .put("quizPublicationVersion", flat.path("publicationVersion").asLong());
        var config = input.putObject("configuration").put("version", 2);
        config.putArray("excludedQuestionRevisionIds");
        // With no score stop, the best route earns 4 × 2 + 4 × 3 + 12 × 5 = 80.
        config.putObject("staircase").put("passingPoints", 80).set("stages", json.readTree("""
                [
                  {"requirement":{"difficulty":2,"reserves":[]},"correctToAdvance":4,"answerLimit":10,"points":2},
                  {"requirement":{"difficulty":3,"reserves":[]},"correctToAdvance":4,"points":3},
                  {"requirement":{"difficulty":4,"reserves":[]},"points":5}
                ]
                """));

        var preview = body(request(teacher, post(COVERAGE, quiz), input), 200);
        assertThat(preview.path("sufficient").asBoolean()).isTrue();
        assertThat(preview.path("eligibleTotal").asInt()).isEqualTo(38);
        assertThat(preview.path("counts")).extracting(c -> new Pool(c.path("difficulty").asInt(), c.path("eligible").asInt()))
                .containsExactlyInAnyOrderElementsOf(bank);
        assertThat(preview.path("requiredMinimum").asInt()).isEqualTo(10);
        assertThat(preview.path("maximumItems").asInt()).isEqualTo(20);
        var saved = body(request(teacher, post(ADAPTIVE, quiz), adaptiveCommand(input, preview)), 200);
        assertThat(saved.path("fingerprint")).isEqualTo(preview.path("fingerprint"));
        assertSingleAdaptivePublication(quiz);

        var excluded = input.deepCopy();
        excluded.withArray("/configuration/excludedQuestionRevisionIds").add(flat.at("/questionRevisionIds/0"));
        var shortfall = body(request(teacher, post(COVERAGE, quiz), excluded), 200);
        assertThat(shortfall.path("sufficient").asBoolean(true)).isFalse();
        assertThat(shortfall.at("/gap/position").asInt()).isEqualTo(10);
        assertThat(shortfall.at("/gap/difficulty").asInt()).isEqualTo(2);
        var rejected = request(teacher, post(ADAPTIVE, quiz), adaptiveCommand(excluded, shortfall));
        assertThat(problem(rejected, 422, "ADAPTIVE_INSUFFICIENT").path("gap")).isEqualTo(shortfall.path("gap"));
        assertSingleAdaptivePublication(quiz);

        var impossible = input.deepCopy();
        ((ObjectNode) impossible.at("/configuration/staircase")).put("passingPoints", 81);
        problem(request(teacher, post(COVERAGE, quiz), impossible), 422, "INVALID_CONTENT");
        problem(request(teacher, post(ADAPTIVE, quiz), adaptiveCommand(impossible, preview)), 422, "INVALID_CONTENT");
        assertSingleAdaptivePublication(quiz);
    }

    private void assertSingleAdaptivePublication(UUID quiz) {
        assertThat(fresh(() -> count("quiz_adaptive_configurations", quiz))).isOne();
        assertThat(fresh(() -> count("quiz_adaptive_receipts", quiz))).isOne();
    }

    @Test void adaptiveRetirementPreservesFrozenTopicsButBlocksNewSelectionAndStillRequiresAccess() throws Exception {
        var teacher = author("QUIZ_UPDATE", "QUESTION_UPDATE", "TAG_READ", "TAG_CREATE", "TAG_DELETE");
        var quiz = draft(teacher, 6);
        var topic = createTopic(teacher, newTopic("Extra geometry"));
        expect(request(teacher, put(QUESTION_TOPICS, quiz.questions().get(0)), topicSet(List.of(), topic)), 200);
        var flat = publishBody(teacher, quiz.id(), UUID.randomUUID(), 0, quiz.questions());
        var excluded = adaptiveStages(flat, 5);
        ((ObjectNode) excluded.path("configuration")).putArray("excludedQuestionRevisionIds")
                .add(flat.at("/questionRevisionIds/0").asText());
        var command = adaptiveCommand(teacher, quiz.id(), excluded);
        var selected = adaptiveStages(flat, 1);
        ((ObjectNode) selected.at("/configuration/staircase")).put("passingPoints", 2);
        ((ObjectNode) selected.at("/configuration/staircase/stages/0/requirement")).put("topicId", topic.toString());
        var historical = adaptiveCommand(teacher, quiz.id(), selected);
        var saved = body(request(teacher, post(ADAPTIVE, quiz.id()), historical), 200);

        expect(request(teacher, post(TOPIC + "/retire", topic), json.createObjectNode().put("expectedVersion", 1)), 200);
        var preview = body(request(teacher, post(COVERAGE, quiz.id()), excluded), 200);
        assertThat(preview.path("sufficient").asBoolean()).isTrue();
        assertThat(preview.path("eligibleTotal").asInt()).isEqualTo(5);
        assertThat(preview.path("fingerprint")).isEqualTo(command.path("expectedFingerprint"));
        expect(request(teacher, post(ADAPTIVE, quiz.id()), command), 200);
        var retained = body(request(teacher, post(COVERAGE, quiz.id()), adaptiveStages(flat, 6)), 200);
        assertThat(retained.path("eligibleTotal").asInt()).isEqualTo(6);
        problem(request(teacher, post(COVERAGE, quiz.id()), selected), 422, "INVALID_CONTENT");
        problem(request(teacher, post(ADAPTIVE, quiz.id()),
                historical.deepCopy().put("commandId", UUID.randomUUID().toString())), 422, "INVALID_CONTENT");
        var replay = body(request(teacher, post(ADAPTIVE, quiz.id()), historical), 200);
        assertThat(replay.path("configurationId")).isEqualTo(saved.path("configurationId"));
        assertThat(replay.path("replayed").asBoolean()).isTrue();
        revokeTopicRead(teacher);
        problem(request(teacher, post(COVERAGE, quiz.id()), excluded), 404, "UNAVAILABLE");
        problem(request(teacher, post(ADAPTIVE, quiz.id()), command), 404, "UNAVAILABLE");
        assertThat(fresh(() -> count("quiz_adaptive_receipts", quiz.id()))).isEqualTo(2);
    }

    private void revokeTopicRead(Persona teacher) {
        assertThat(sql.update("""
                DELETE rp FROM role_permissions rp JOIN user_roles ur ON rp.role_id=ur.role_id
                JOIN permissions p ON p.permission_id=rp.permission_id
                WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name='TAG_READ'
                """, teacher.id().toString())).isOne();
    }

    @Test void adaptiveFirstPublicationBatchesContractWritesAndReusesTheExactSet(org.junit.jupiter.api.TestReporter report)
            throws Exception {
        var teacher = author("QUIZ_UPDATE");
        var first = new ArrayList<BindingQueries>();
        var existing = new ArrayList<BindingQueries>();
        for (int size : List.of(6, 20)) {
            var quiz = draft(teacher, size);
            var flat = publishBody(teacher, quiz.id(), UUID.randomUUID(), 0, quiz.questions());
            var command = adaptiveCommand(teacher, quiz.id(), adaptiveStages(flat, size));
            faults.adaptiveBindings = new ArrayList<>();
            var saved = body(request(teacher, post(ADAPTIVE, quiz.id()), command), 200);
            var replay = body(request(teacher, post(ADAPTIVE, quiz.id()), command), 200);
            assertThat(replay.path("replayed").asBoolean()).isTrue();
            assertThat(faults.adaptiveBindings).hasSize(1);
            var again = body(request(teacher, post(ADAPTIVE, quiz.id()),
                    command.deepCopy().put("commandId", UUID.randomUUID().toString())), 200);
            assertThat(again.path("configurationId")).isEqualTo(saved.path("configurationId"));
            assertThat(faults.adaptiveBindings).hasSize(2);
            first.add(faults.adaptiveBindings.get(0));
            existing.add(faults.adaptiveBindings.get(1));
            report.publishEntry("contractSqlFor" + size, faults.adaptiveBindings.toString());
            faults.adaptiveBindings = null;
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM quiz_revision_items i JOIN question_revision_contract_bindings b
                    ON b.question_revision_id=i.question_revision_id WHERE i.quiz_revision_id=UUID_TO_BIN(?)
                    """, Integer.class, flat.path("quizRevisionId").asText()))).isEqualTo(size);
        }
        assertThat(first.get(1)).isEqualTo(first.get(0));
        assertThat(first.get(0).selects()).isBetween(1L, 24L);
        assertThat(first.get(0).inserts()).isOne();
        assertThat(existing.get(1)).isEqualTo(existing.get(0));
        assertThat(existing.get(0).selects()).isBetween(1L, first.get(0).selects());
        assertThat(existing.get(0).inserts()).isZero();
    }

    @Test void adaptiveOpenApiAcceptsActualSingleDimensionCountsAndGaps() throws Exception {
        var teacher = author("QUIZ_UPDATE", "TAG_CREATE", "TAG_READ", "QUESTION_UPDATE");
        var quiz = draft(teacher, 3);
        var topic = createTopic(teacher, newTopic("Geometry"));
        for (var id : quiz.questions())
            expect(request(teacher, put(QUESTION_TOPICS, id), topicSet(List.of(), topic)), 200);
        var flat = publishBody(teacher, quiz.id(), UUID.randomUUID(), 0, quiz.questions());
        var gradeOnly = adaptiveStages(flat, 4);
        var topicOnly = gradeOnly.deepCopy();
        var requirement = (ObjectNode) topicOnly.at("/configuration/staircase/stages/0/requirement");
        requirement.remove("difficulty");
        requirement.put("topicId", topic.toString());
        var gradeGap = body(request(teacher, post(COVERAGE, quiz.id()), gradeOnly), 200);
        var topicGap = body(request(teacher, post(COVERAGE, quiz.id()), topicOnly), 200);
        var complete = body(request(teacher, post(COVERAGE, quiz.id()), adaptiveStages(flat, 3)), 200);
        for (var pointer : List.of("/counts/0", "/gap")) {
            assertThat(gradeGap.at(pointer + "/topicId").isNull()).isTrue();
            assertThat(gradeGap.at(pointer + "/difficulty").asInt()).isEqualTo(2);
            assertThat(topicGap.at(pointer + "/difficulty").isNull()).isTrue();
            assertThat(topicGap.at(pointer + "/topicId").asText()).isEqualTo(topic.toString());
        }
        var registry = com.networknt.schema.SchemaRegistry.withDefaultDialect(com.networknt.schema.SpecificationVersion.DRAFT_2020_12);
        for (var group : List.of("", "/quizzes")) {
            var spec = body(request(null, get("/v3/api-docs" + group), null), 200);
            var response = spec.path("paths").path(COVERAGE).at("/post/responses/200/content/application~1json/schema");
            assertThat(response.path("$ref").asText()).endsWith("/AdaptiveCoverage");
            ObjectNode root = response.deepCopy();
            root.set("components", spec.path("components"));
            var schema = registry.getSchema(root);
            for (var preview : List.of(gradeGap, topicGap, complete))
                assertThat(schema.validate(preview)).as("Adaptive preview in %s", group).isEmpty();
            var invalid = gradeGap.deepCopy();
            ((ObjectNode) invalid.path("gap")).put("difficulty", "invalid");
            assertThat(schema.validate(invalid)).isNotEmpty();
        }
    }

    @Test void adaptiveCommandsValidateStrictlyAndNeverLeakOtherAuthorsBanks() throws Exception {
        var teacher = author("QUIZ_UPDATE");
        var other = author("QUIZ_UPDATE");
        var quiz = draft(teacher, 5);
        var flat = publishBody(teacher, quiz.id(), UUID.randomUUID(), 0, quiz.questions());
        var input = adaptiveStages(flat, 5);
        var command = adaptiveCommand(teacher, quiz.id(), input);
        expect(request(null, post(COVERAGE, quiz.id()), input), 401);
        expect(request(null, post(ADAPTIVE, quiz.id()), command), 401);
        for (var stranger : List.of(other, author())) {
            problem(request(stranger, post(COVERAGE, quiz.id()), input), 404, "UNAVAILABLE");
            problem(request(stranger, post(ADAPTIVE, quiz.id()), command), 404, "UNAVAILABLE");
        }
        problem(request(teacher, post(ADAPTIVE, quiz.id()), command.deepCopy().put("ownerId", teacher.id().toString())),
                400, "INVALID_INPUT");
        var bad = command.deepCopy();
        ((ObjectNode) bad.path("configuration")).put("version", 999);
        problem(request(teacher, post(ADAPTIVE, quiz.id()), bad), 422, "UNSUPPORTED_VERSION");
        bad = command.deepCopy();
        ((ObjectNode) bad.at("/configuration/staircase")).put("passingPoints", 11);
        problem(request(teacher, post(ADAPTIVE, quiz.id()), bad), 422, "INVALID_CONTENT");
        ((ObjectNode) bad.at("/configuration/staircase")).put("passingPoints", 4.5);
        problem(request(teacher, post(ADAPTIVE, quiz.id()), bad), 400, "INVALID_INPUT");
        problem(request(teacher, post(ADAPTIVE, quiz.id()), command.deepCopy().put("expectedFingerprint", "f".repeat(64))),
                409, "STALE_PUBLICATION");
        assertThat(body(request(teacher, post(COVERAGE, quiz.id()),
                input.deepCopy().put("previousFingerprint", "f".repeat(64))), 200).path("stale").asBoolean()).isTrue();
        assertThat(fresh(() -> count("quiz_adaptive_configurations", quiz.id()))).isZero();
        assertThat(fresh(() -> count("quiz_adaptive_receipts", quiz.id()))).isZero();
    }

    @Test void adaptiveRacingPublishesRecoverOneBindingAndReconcileAfterTheHeadChanges() throws Exception {
        var teacher = author("QUIZ_UPDATE");
        var quiz = draft(teacher, 6);
        var flat = publishBody(teacher, quiz.id(), UUID.randomUUID(), 0, quiz.questions());
        var input = adaptiveStages(flat, 5);
        var command = adaptiveCommand(teacher, quiz.id(), input);
        faults.contenders = new CyclicBarrier(2);
        var workers = Executors.newFixedThreadPool(2);
        JsonNode original;
        try {
            var left = workers.submit(() -> body(request(teacher, post(ADAPTIVE, quiz.id()), command), 200));
            var right = workers.submit(() -> body(request(teacher, post(ADAPTIVE, quiz.id()), command), 200));
            original = left.get(45, TimeUnit.SECONDS);
            var replay = right.get(45, TimeUnit.SECONDS);
            assertThat(faults.gatedThreads).hasSize(2);
            assertThat(replay.path("configurationId")).isEqualTo(original.path("configurationId"));
            assertThat(replay.path("replayed")).isNotEqualTo(original.path("replayed"));
        } finally {
            faults.contenders = null;
            workers.shutdownNow();
            assertThat(workers.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
        }
        var another = command.deepCopy().put("commandId", UUID.randomUUID().toString());
        assertThat(body(request(teacher, post(ADAPTIVE, quiz.id()), another), 200).path("configurationId"))
                .isEqualTo(original.path("configurationId"));
        var conflict = adaptiveCommand(teacher, quiz.id(), adaptiveStages(flat, 6));
        problem(request(teacher, post(ADAPTIVE, quiz.id()), conflict.put("commandId", command.path("commandId").asText())),
                409, "COMMAND_CONFLICT");
        var order = new ArrayList<>(quiz.questions());
        java.util.Collections.reverse(order);
        publishBody(teacher, quiz.id(), UUID.randomUUID(), 1, order);
        assertThat(body(request(teacher, post(COVERAGE, quiz.id()), input), 200).path("stale").asBoolean()).isTrue();
        problem(request(teacher, post(ADAPTIVE, quiz.id()), another.put("commandId", UUID.randomUUID().toString())),
                409, "STALE_PUBLICATION");
        assertThat(body(request(teacher, post(ADAPTIVE, quiz.id()), command), 200).path("replayed").asBoolean()).isTrue();
        assertThat(fresh(() -> count("quiz_adaptive_configurations", quiz.id()))).isOne();
        assertThat(fresh(() -> count("quiz_adaptive_receipts", quiz.id()))).isEqualTo(2);
        assertThatThrownBy(() -> sql.update("UPDATE quiz_adaptive_configurations SET strategy_version=1 WHERE id=UUID_TO_BIN(?)",
                original.path("configurationId").asText())).isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    @Test void adaptiveFailuresRollBackAllWritesAndRecoverAnUnknownCommitByReceipt() throws Exception {
        var teacher = author("QUIZ_UPDATE");
        var quiz = draft(teacher, 4);
        var flat = publishBody(teacher, quiz.id(), UUID.randomUUID(), 0, quiz.questions());
        var command = adaptiveCommand(teacher, quiz.id(), adaptiveStages(flat, 4));
        faults.adaptiveMode = FaultMode.ROLLBACK;
        problem(request(teacher, post(ADAPTIVE, quiz.id()), command), 503, "PERSISTENCE_UNAVAILABLE");
        assertThat(faults.adaptiveReached).isTrue();
        assertThat(fresh(() -> count("quiz_adaptive_configurations", quiz.id()))).isZero();
        assertThat(fresh(() -> count("quiz_adaptive_receipts", quiz.id()))).isZero();
        assertThat(fresh(() -> sql.queryForObject("""
                SELECT COUNT(*) FROM quiz_revision_items i JOIN question_revision_contract_bindings b
                ON b.question_revision_id=i.question_revision_id WHERE i.quiz_revision_id=UUID_TO_BIN(?)
                """, Integer.class, flat.path("quizRevisionId").asText()))).isZero();
        faults.adaptiveMode = FaultMode.LOSE_ACKNOWLEDGEMENT;
        problem(request(teacher, post(ADAPTIVE, quiz.id()), command), 503, "UNKNOWN_OUTCOME");
        faults.adaptiveMode = null;
        assertThat(body(request(teacher, post(ADAPTIVE, quiz.id()), command), 200).path("replayed").asBoolean()).isTrue();
        assertThat(fresh(() -> count("quiz_adaptive_configurations", quiz.id()))).isOne();
        assertThat(fresh(() -> count("quiz_adaptive_receipts", quiz.id()))).isOne();
        for (var outcome : List.of("PERSISTENCE_UNAVAILABLE", "UNKNOWN_OUTCOME", "replayed"))
            assertThat(metrics.find("quiz.adaptive.configuration")
                    .tags("operation", "publish", "version", "2", "outcome", outcome).timer()).isNotNull();
        var restored = new uk.gegc.quizmaker.features.quiz.infra.repository.JdbcAdaptiveConfigurationRepository(sql);
        var receipt = fresh(() -> restored.receipt(quiz.id(), teacher.id(), uuid(command, "commandId")).orElseThrow());
        assertThat(receipt.saved().fingerprint()).isEqualTo(command.path("expectedFingerprint").asText());
        // Simulate an unreadable definition from a different writer without changing committed evidence.
        var broken = UUID.randomUUID();
        sql.update("""
                INSERT INTO quiz_adaptive_configurations
                    (id,quiz_id,quiz_revision_id,strategy_version,fingerprint,definition,published_by,published_at)
                SELECT UUID_TO_BIN(?),quiz_id,quiz_revision_id,strategy_version,REPEAT('a',64),
                       JSON_SET(definition,'$.version',999),published_by,published_at
                FROM quiz_adaptive_configurations WHERE id=UUID_TO_BIN(?)
                """, broken.toString(), receipt.saved().id().toString());
        assertThatThrownBy(() -> fresh(() -> restored.read(quiz.id(), broken)))
                .isInstanceOf(PublicationException.class).hasMessage("INVALID_RETAINED_REVISION");
    }

    @Test void adaptiveAdmissionSerializesEligibilityAndRetainsTheExactFormAfterEdits() throws Exception {
        var teacher = author("QUIZ_UPDATE");
        var quiz = draft(teacher, 5);
        var flat = publishBody(teacher, quiz.id(), UUID.randomUUID(), 0, quiz.questions());
        var revision = uuid(flat, "quizRevisionId");
        var first = UUID.fromString(flat.at("/questionRevisionIds/0").asText());
        var command = adaptiveCommand(teacher, quiz.id(), adaptiveStages(flat, 5));
        var saved = body(request(teacher, post(ADAPTIVE, quiz.id()), command), 200);
        var configuration = uuid(saved, "configurationId");
        var formId = UUID.randomUUID();
        var forms = beans.getBean(AdaptiveFormService.class);
        var rc = new TransactionTemplate(transactions);
        rc.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        assertThatThrownBy(() -> rc.execute(status -> forms.create(quiz.id(), revision, 1, configuration, formId,
                ignored -> null))).isInstanceOf(PublicationException.class).hasMessage("PERSISTENCE_UNAVAILABLE");
        var legacy = UUID.randomUUID();
        sql.update("INSERT INTO attempt_form(id,schema_version,quiz_revision_id,item_count) VALUES(UUID_TO_BIN(?),1,UUID_TO_BIN(?),0)",
                legacy.toString(), revision.toString());
        var absent = rc.execute(status -> forms.read(quiz.id(), revision, legacy));
        assertThat(absent).isEmpty();
        assertThatThrownBy(() -> rc.execute(status -> forms.read(quiz.id(), UUID.randomUUID(), legacy)))
                .isInstanceOf(PublicationException.class).hasMessage("INVALID_RETAINED_REVISION");
        // A transactional fake for the future admission owner's eligibility and allowance rows.
        sql.execute("CREATE TABLE adaptive_test_eligibility (excluded BOOLEAN NOT NULL, spent INT NOT NULL) ENGINE=InnoDB");
        sql.update("INSERT INTO adaptive_test_eligibility VALUES(FALSE,0)");
        var executor = Executors.newSingleThreadExecutor();
        try {
            AdaptiveFormService.Eligibility eligibility = exact -> {
                assertThat(exact).isEqualTo(revision);
                boolean excluded = sql.queryForObject("SELECT excluded FROM adaptive_test_eligibility FOR UPDATE", Boolean.class);
                sql.update("UPDATE adaptive_test_eligibility SET spent=spent+1");
                return excluded ? Set.of(first) : Set.of();
            };
            var blocked = rc.execute(status -> {
                sql.update("UPDATE adaptive_test_eligibility SET excluded=TRUE");
                long blocker = sql.queryForObject("SELECT CONNECTION_ID()", Long.class);
                var contender = executor.submit(() -> rc.execute(inner ->
                        forms.create(quiz.id(), revision, 1, configuration, formId, eligibility)));
                awaitDeadlineWaiters(blocker, "adaptive_test_eligibility", 1);
                return contender;
            });
            assertThatThrownBy(() -> blocked.get(15, TimeUnit.SECONDS)).hasRootCauseInstanceOf(AdaptiveCoverage.Insufficient.class);
            assertThat(sql.queryForObject("SELECT spent FROM adaptive_test_eligibility", Integer.class)).isZero();
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_form WHERE id=UUID_TO_BIN(?)",
                    Integer.class, formId.toString())).isZero();
            sql.update("UPDATE adaptive_test_eligibility SET excluded=FALSE");
            rc.executeWithoutResult(status -> {
                forms.create(quiz.id(), revision, 1, configuration, formId, eligibility);
                status.setRollbackOnly();
            });
            assertThat(sql.queryForObject("SELECT spent FROM adaptive_test_eligibility", Integer.class)).isZero();
            var binding = rc.execute(status -> forms.create(quiz.id(), revision, 1, configuration, formId, eligibility));
            assertThat(binding.configuration().fingerprint(revision)).isEqualTo(saved.path("fingerprint").asText());
            assertThat(sql.queryForObject("SELECT spent FROM adaptive_test_eligibility", Integer.class)).isOne();
            var edited = adaptiveStages(flat, 4);
            ((ObjectNode) edited.at("/configuration/staircase")).remove("passingPoints");
            var replacement = body(request(teacher, post(ADAPTIVE, quiz.id()),
                    adaptiveCommand(teacher, quiz.id(), edited)), 200);
            assertThat(uuid(replacement, "configurationId")).isNotEqualTo(configuration);
            var order = new ArrayList<>(quiz.questions());
            java.util.Collections.reverse(order);
            publishBody(teacher, quiz.id(), UUID.randomUUID(), 1, order);
            var historical = rc.execute(status -> forms.read(quiz.id(), revision, formId).orElseThrow());
            assertThat(historical).isEqualTo(binding);
            assertThat(historical.configuration().staircase().passingPoints()).isEqualTo(6L);
            assertThatThrownBy(() -> rc.execute(status -> forms.create(quiz.id(), revision, 1, configuration,
                    UUID.randomUUID(), eligibility))).isInstanceOf(PublicationException.class).hasMessage("STALE_PUBLICATION");
            assertThat(sql.queryForObject("SELECT spent FROM adaptive_test_eligibility", Integer.class)).isOne();
            assertThatThrownBy(() -> sql.update("""
                    UPDATE attempt_adaptive_configurations SET configuration_id=UUID_TO_BIN(?) WHERE form_id=UUID_TO_BIN(?)
                    """, replacement.path("configurationId").asText(), formId.toString()))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
            sql.execute("DROP TABLE adaptive_test_eligibility");
        }
    }

    @Test void adaptiveMigrationLeavesExistingPublicationsAndFormsUnbound() throws Exception {
        var owner = author("QUIZ_UPDATE");
        var quiz = draft(owner, 1);
        var flat = publishBody(owner, quiz.id(), UUID.randomUUID(), 0, quiz.questions());
        String catalog = CATALOG + "_adaptive";
        admin().execute("CREATE DATABASE " + catalog);
        try {
            var source = new DriverManagerDataSource(server() + catalog + OPTIONS, ADMIN_USER, ADMIN_PASSWORD);
            var db = new JdbcTemplate(source);
            // V238 only references these two pre-existing tables. Copy their actual column and key definitions.
            db.execute("CREATE TABLE quiz_publications LIKE " + CATALOG + ".quiz_publications");
            db.execute("CREATE TABLE attempt_form LIKE " + CATALOG + ".attempt_form");
            db.update("INSERT INTO quiz_publications SELECT * FROM " + CATALOG + ".quiz_publications WHERE quiz_id=UUID_TO_BIN(?)",
                    quiz.id().toString());
            db.update("INSERT INTO attempt_form(id,schema_version,quiz_revision_id,item_count) VALUES(UUID_TO_BIN(UUID()),1,UUID_TO_BIN(?),1)",
                    flat.path("quizRevisionId").asText());
            org.flywaydb.core.Flyway.configure().dataSource(source).baselineOnMigrate(true)
                    .baselineVersion("237").target("238").load().migrate();
            assertThat(db.queryForObject("""
                    SELECT COUNT(*) FROM attempt_form f JOIN quiz_publications p ON p.revision_id=f.quiz_revision_id
                    WHERE f.item_count=1
                    """, Integer.class)).isOne();
            for (String table : List.of("quiz_adaptive_configurations", "quiz_adaptive_receipts", "attempt_adaptive_configurations"))
                assertThat(db.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).isZero();
        } finally {
            admin().execute("DROP DATABASE " + catalog);
        }
    }

    @Test void adaptiveOperationsHaveOneDiscoverableAuthorContract() throws Exception {
        var summary = body(request(null, get("/api/v1/api-summary"), null), 200);
        assertThat(summary.toString()).contains("/v3/api-docs/quizzes");
        for (String group : List.of("", "/quizzes", "/questions", "/attempts-v2")) {
            var spec = body(request(null, get("/v3/api-docs" + group), null), 200);
            for (String path : List.of(ADAPTIVE, COVERAGE)) {
                var operation = spec.path("paths").path(path).path("post");
                if (!group.isEmpty() && !group.equals("/quizzes")) {
                    assertThat(operation.isMissingNode()).isTrue();
                    continue;
                }
                boolean preview = path.equals(COVERAGE);
                assertThat(operation.path("operationId").asText()).isEqualTo(
                        preview ? "previewAdaptiveCoverage" : "publishAdaptiveConfiguration");
                assertThat(operation.path("security").toString()).contains("bearerAuth");
                assertThat(operation.at("/requestBody/content/application~1json/schema/$ref").asText())
                        .endsWith(preview ? "/AdaptiveCoverageRequest" : "/PublishAdaptiveConfigurationRequest");
                assertThat(operation.at("/responses/200/content/application~1json/schema/$ref").asText())
                        .endsWith(preview ? "/AdaptiveCoverage" : "/PublishedAdaptiveConfiguration");
                for (String status : List.of("400", "401", "404", "422", "500", "503"))
                    assertThat(operation.at("/responses/" + status + "/content/application~1problem+json/schema/$ref")
                            .asText()).endsWith("/ProblemDetail");
                if (!preview) assertThat(operation.at("/responses/409").isMissingNode()).isFalse();
            }
        }
    }

    private static final String TOPICS = API + "/topics";
    private static final String TOPIC = TOPICS + "/{topicId}";
    private static final String QUESTION_TOPICS = "/api/v1/questions/{questionId}/topics";

    private record TopicGrant(UUID actor, TopicTag.Scope scope, TopicTag.Action action) { }
    static class TopicGrants implements TopicScopeAuthority {
        private final Set<TopicGrant> allowed = ConcurrentHashMap.newKeySet();
        public boolean allows(UUID actor, Set<TopicTag.Scope> scopes, TopicTag.Action action) {
            return scopes.stream().allMatch(scope -> allowed.contains(new TopicGrant(actor, scope, action)));
        }
    }

    private ObjectNode newTopic(String name) {
        return json.createObjectNode().put("scope", "PERSONAL_AUTHOR").put("name", name)
                .put("commandId", UUID.randomUUID().toString());
    }

    private UUID createTopic(Persona author, ObjectNode input) throws Exception {
        return uuid(body(request(author, post(TOPICS), input), 201), "topicId");
    }

    private ObjectNode topicSet(List<UUID> expected, UUID... topics) {
        var change = json.createObjectNode();
        change.set("expectedTopicIds", json.valueToTree(expected));
        change.set("topicIds", json.valueToTree(topics));
        return change;
    }

    private void rejectTopicJson(Persona owner, MockHttpServletRequestBuilder builder, String input) throws Exception {
        var rejected = request(owner, builder.contentType("application/json").content(input), null);
        var problem = body(rejected, 400);
        assertThat(rejected.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(problem.path("code").asText()).isEqualTo("TOPIC_INVALID");
        assertThat(problem.toString()).doesNotContain("Synthetic name", "JsonParseException", "Duplicate field");
    }

    @Test void topicCommandsRejectDuplicateFieldsAndTrailingInputBeforeAnyWrite() throws Exception {
        var author = author("QUESTION_UPDATE", "TAG_ADMIN");
        var question = draft(author, 1).questions().get(0);
        var command = newTopic("Synthetic name");
        String create = command.toString();
        for (var input : List.of(create + " {}", create + " {", create.replaceFirst("[{]", "{\"name\":\"extra\","),
                create.replaceFirst("[{]", "{\"unrecognized\":1,"))) {
            rejectTopicJson(author, post(TOPICS), input);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM topic_tags WHERE created_by=UUID_TO_BIN(?)",
                    Integer.class, author.id().toString())).isZero();
        }
        var topic = createTopic(author, command);
        var original = body(request(author, get(TOPIC, topic), null), 200);
        var rename = json.createObjectNode().put("name", "Updated").put("expectedVersion", 1).toString();
        var retire = json.createObjectNode().put("expectedVersion", 1).toString();
        var attach = topicSet(List.of(), topic).toString();
        for (String suffix : List.of(" {}", " {")) {
            rejectTopicJson(author, patch(TOPIC, topic), rename + suffix);
            rejectTopicJson(author, post(TOPIC + "/retire", topic), retire + suffix);
            rejectTopicJson(author, put(QUESTION_TOPICS, question), attach + suffix);
        }
        rejectTopicJson(author, patch(TOPIC, topic), rename.replaceFirst("[{]", "{\"name\":\"extra\","));
        rejectTopicJson(author, post(TOPIC + "/retire", topic), retire.replaceFirst("[{]", "{\"expectedVersion\":2,"));
        rejectTopicJson(author, put(QUESTION_TOPICS, question), attach.replaceFirst("[{]", "{\"topicIds\":[],"));
        assertThat(body(request(author, get(TOPIC, topic), null), 200)).isEqualTo(original);
        assertThat(body(request(author, get(QUESTION_TOPICS, question), null), 200).path("items")).isEmpty();
        assertThat(createTopic(author, command)).isEqualTo(topic);
    }

    @Test void topicPrefixKeepsGreekResultsWhileTypingAcrossAContextualSigma() throws Exception {
        var owner = author("TAG_CREATE", "TAG_READ");
        var topic = createTopic(owner, newTopic("ΟΣΑ"));
        for (String prefix : List.of("Ο", "ΟΣ", "οσ", "ΟΣΑ")) {
            var page = body(request(owner, get(TOPICS).param("scope", "PERSONAL_AUTHOR")
                    .param("prefix", prefix), null), 200);
            assertThat(page.path("items")).as(prefix).hasSize(1);
            assertThat(uuid(page.at("/items/0"), "topicId")).isEqualTo(topic);
        }
        var exact = createTopic(owner, newTopic("ΟΣ"));
        var result = body(request(owner, get(TOPICS).param("scope", "PERSONAL_AUTHOR")
                .param("prefix", "ΟΣ"), null), 200);
        assertThat(result.path("items")).hasSize(2);
        assertThat(uuid(result.at("/items/0"), "topicId")).isEqualTo(exact);
        assertThat(uuid(result.at("/items/1"), "topicId")).isEqualTo(topic);
    }

    @Test void topicRetirementPreservesBindingsPublicationAndCreationReceipt() throws Exception {
        var author = author("QUIZ_UPDATE", "QUESTION_UPDATE", "TAG_READ", "TAG_CREATE", "TAG_UPDATE", "TAG_DELETE");
        var quiz = draft(author, 2);
        var first = quiz.questions().get(0);
        var second = quiz.questions().get(1);
        var command = newTopic("  Java ");
        var javaId = createTopic(author, command);
        var springId = createTopic(author, newTopic("Spring"));
        var change = topicSet(List.of(), javaId, springId);
        expect(request(author, patch(TOPIC, springId), json.createObjectNode()
                .put("expectedVersion", 1.5).put("name", "Rounded")), 400);
        var attached = body(request(author, put(QUESTION_TOPICS, first), change), 200);
        assertThat(attached.path("items").size()).isEqualTo(2);
        assertThat(body(request(author, put(QUESTION_TOPICS, first), change), 200)).isEqualTo(attached);
        expect(request(author, put(QUESTION_TOPICS, first), topicSet(List.of(), springId)), 409);
        expect(request(author, put(QUESTION_TOPICS, second), topicSet(List.of(), springId, springId)), 400);
        var id = UUID.randomUUID();
        faults.mode = FaultMode.ROLLBACK;
        problem(publish(author, quiz.id(), id, 0, quiz.questions()), 503, "PERSISTENCE_UNAVAILABLE");
        assertThat(faults.reached).isTrue();
        assertThat(rubricQuestionRevisions(first)).isZero();
        faults.mode = null;
        var published = publishBody(author, quiz.id(), id, 0, quiz.questions());
        var revision = published.at("/questionRevisionIds/0").asText();
        var edit = json.createObjectNode().put("expectedVersion", 1).put("name", "SPRING");
        expect(request(author, patch(TOPIC, javaId), edit), 409);
        edit.put("name", "Java basics");
        assertThat(uuid(body(request(author, patch(TOPIC, javaId), edit), 200), "topicId")).isEqualTo(javaId);
        expect(request(author, patch(TOPIC, javaId), edit), 409);
        var retire = json.createObjectNode().put("expectedVersion", 2);
        assertThat(body(request(author, post(TOPIC + "/retire", javaId), retire), 200).path("retired").asBoolean()).isTrue();
        assertThat(createTopic(author, command)).isEqualTo(javaId);
        expect(request(author, post(TOPICS), command.deepCopy().put("name", "Another")), 409);
        expect(request(author, post(TOPICS), newTopic("JAVA BASICS")), 409);
        assertThat(body(request(author, get(TOPICS).param("scope", "PERSONAL_AUTHOR"), null), 200)
                .path("items")).hasSize(1);
        assertThat(body(request(author, get(QUESTION_TOPICS, first), null), 200).toString()).contains(javaId.toString());
        expect(request(author, put(QUESTION_TOPICS, second), topicSet(List.of(), javaId)), 409);
        assertThat(body(request(author, get(QUESTION_TOPICS, second), null), 200).path("items")).isEmpty();
        expect(request(author, put(QUESTION_TOPICS, first), topicSet(List.of(javaId, springId), javaId)), 200);
        expect(request(author, put(QUESTION_TOPICS, first), topicSet(List.of(javaId), javaId, springId)), 200);
        assertThat(publishBody(author, quiz.id(), UUID.randomUUID(), 1, quiz.questions())).isEqualTo(published);
        expect(request(author, put(QUESTION_TOPICS, first), topicSet(List.of(javaId, springId), springId)), 200);
        expect(request(author, put(QUESTION_TOPICS, first), topicSet(List.of(springId), javaId, springId)), 409);
        assertThat(publishBody(author, quiz.id(), UUID.randomUUID(), 1, quiz.questions())
                .path("publicationVersion").asInt()).isEqualTo(2);
        assertThat(publishBody(author, quiz.id(), id, 0, quiz.questions())).isEqualTo(published);
        assertThat(sql.queryForObject("SELECT topic_ids_v1 FROM question_revisions WHERE id=UUID_TO_BIN(?)",
                String.class, revision)).contains(javaId.toString(), springId.toString());
        assertThatThrownBy(() -> sql.update("DELETE FROM topic_tags WHERE id=UUID_TO_BIN(?)", javaId.toString()))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> sql.update("UPDATE question_revisions SET topic_ids_v1=NULL WHERE id=UUID_TO_BIN(?)",
                revision)).isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    @Test void topicMembershipAndUseAreIndependentOfCatalogueAuthority() throws Exception {
        var manager = author("TAG_ADMIN", "QUESTION_UPDATE");
        var teacher = author("TAG_READ", "QUESTION_UPDATE", "QUIZ_UPDATE");
        var other = author("TAG_ADMIN", "QUESTION_UPDATE");
        var quiz = draft(teacher, 2);
        var question = quiz.questions().get(0);
        var privateId = createTopic(manager, newTopic("Spring"));
        assertThat(createTopic(other, newTopic("SPRING"))).isNotEqualTo(privateId);
        var scope = new TopicTag.Scope(TopicTag.Kind.GROUP, UUID.randomUUID());
        var input = newTopic("Spring").put("scope", "GROUP").put("scopeId", scope.id().toString());
        expect(request(manager, post(TOPICS), input), 404);
        topicGrants.allowed.add(new TopicGrant(manager.id(), scope, TopicTag.Action.CREATE));
        var id = createTopic(manager, input);
        expect(request(manager, get(TOPIC, id), null), 404);
        topicGrants.allowed.add(new TopicGrant(teacher.id(), scope, TopicTag.Action.USE));
        expect(request(teacher, get(TOPICS).param("scope", "ORGANIZATION").param("scopeId", scope.id().toString()), null), 404);
        expect(request(teacher, post(TOPICS), input), 404);
        var version = json.createObjectNode().put("expectedVersion", 1);
        expect(request(teacher, patch(TOPIC, id), version.deepCopy().put("name", "Hidden")), 404);
        expect(request(teacher, post(TOPIC + "/retire", id), version), 404);
        expect(request(teacher, put(QUESTION_TOPICS, question), topicSet(List.of(), id)), 200);
        expect(request(other, get(QUESTION_TOPICS, question), null), 404);
        expect(request(other, put(QUESTION_TOPICS, question), topicSet(List.of(id))), 404);
        for (var forbidden : List.of(privateId, UUID.randomUUID())) {
            var denied = request(teacher, put(QUESTION_TOPICS, question), topicSet(List.of(id), forbidden));
            assertThat(body(denied, 404).path("code").asText()).isEqualTo("TOPIC_UNAVAILABLE");
            assertThat(denied.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(body(request(other, get(TOPIC, forbidden), null), 404).toString()).doesNotContain("Spring");
        }
        assertThat(body(request(teacher, get(TOPIC, id), null), 200).path("version").asLong()).isOne();
        var first = publishBody(teacher, quiz.id(), UUID.randomUUID(), 0, quiz.questions());
        topicGrants.allowed.clear();
        expect(request(teacher, get(QUESTION_TOPICS, question), null), 404);
        expect(request(teacher, put(QUESTION_TOPICS, question), topicSet(List.of(id))), 404);
        problem(publish(teacher, quiz.id(), UUID.randomUUID(), 1, quiz.questions()), 404, "UNAVAILABLE");
        assertThat(sql.queryForObject("SELECT BIN_TO_UUID(topic_id) FROM question_topic_bindings WHERE question_id=UUID_TO_BIN(?)",
                String.class, question.toString())).isEqualTo(id.toString());
        assertAcknowledgement(first, quiz.id(), 1, quiz.questions());
    }

    @Test void topicReplaceRollsBackRemovalOnFailureAndReconcilesAnIdenticalRetry() throws Exception {
        var owner = author("TAG_READ", "TAG_CREATE", "QUESTION_UPDATE");
        var question = draft(owner, 1).questions().get(0);
        var org = new TopicTag.Scope(TopicTag.Kind.ORGANIZATION, UUID.randomUUID());
        for (var action : List.of(TopicTag.Action.CREATE, TopicTag.Action.USE))
            topicGrants.allowed.add(new TopicGrant(owner.id(), org, action));
        var first = createTopic(owner, newTopic("Data").put("scope", "ORGANIZATION").put("scopeId", org.id().toString()));
        var next = createTopic(owner, newTopic("Data"));
        expect(request(owner, put(QUESTION_TOPICS, question), topicSet(List.of(), first)), 200);
        var command = topicSet(List.of(first), next);
        sql.execute("""
                CREATE TRIGGER interrupt_topic_change BEFORE INSERT ON question_topic_bindings
                FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='topic fixture interrupt'
                """);
        try {
            var result = body(request(owner, put(QUESTION_TOPICS, question), command), 503);
            assertThat(result.path("code").asText()).isEqualTo("TOPIC_OFFLINE");
            assertThat(result.toString()).doesNotContain("interrupt", "Data", next.toString());
            var saved = body(request(owner, get(QUESTION_TOPICS, question), null), 200);
            assertThat(uuid(saved.at("/items/0"), "topicId")).isEqualTo(first);
        } finally {
            sql.execute("DROP TRIGGER interrupt_topic_change");
        }
        for (int retry = 0; retry < 2; retry++) {
            var result = body(request(owner, put(QUESTION_TOPICS, question), command), 200);
            assertThat(result.path("items")).hasSize(1);
            assertThat(uuid(result.at("/items/0"), "topicId")).isEqualTo(next);
        }
    }

    @Test void topicConcurrentCreationReconcilesTheCommandAndRenameHasOneVersionWinner() throws Exception {
        var owner = author("TAG_CREATE", "TAG_UPDATE", "TAG_READ");
        var command = newTopic("One");
        var pool = Executors.newFixedThreadPool(2);
        try {
            var ready = new CyclicBarrier(2);
            java.util.concurrent.Callable<UUID> create = () -> {
                ready.await(10, TimeUnit.SECONDS);
                return createTopic(owner, command);
            };
            var a = pool.submit(create);
            var b = pool.submit(create);
            var topic = a.get(15, TimeUnit.SECONDS);
            assertThat(b.get(15, TimeUnit.SECONDS)).isEqualTo(topic);
            var edits = new ArrayList<java.util.concurrent.Future<Integer>>();
            for (var name : List.of("A", "B")) {
                edits.add(pool.submit(() -> {
                    ready.await(10, TimeUnit.SECONDS);
                    return request(owner, patch(TOPIC, topic), json.createObjectNode()
                            .put("expectedVersion", 1).put("name", name)).getResponse().getStatus();
                }));
            }
            assertThat(List.of(edits.get(0).get(15, TimeUnit.SECONDS), edits.get(1).get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
            assertThat(body(request(owner, get(TOPIC, topic), null), 200).path("version").asInt()).isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void topicCaseCollisionIsAtomicAndPickerUsesLiteralBoundedPrefix() throws Exception {
        var owner = author("TAG_READ", "TAG_CREATE", "TAG_UPDATE");
        var pool = Executors.newFixedThreadPool(2);
        try {
            var ready = new CyclicBarrier(2);
            var tasks = new ArrayList<java.util.concurrent.Future<Integer>>();
            for (var name : List.of("  ÉCOLE ", "école")) {
                tasks.add(pool.submit(() -> {
                    ready.await(10, TimeUnit.SECONDS);
                    return request(owner, post(TOPICS), newTopic(name)).getResponse().getStatus();
                }));
            }
            assertThat(List.of(tasks.get(0).get(15, TimeUnit.SECONDS), tasks.get(1).get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(201, 409);
        } finally {
            pool.shutdownNow();
        }
        createTopic(owner, newTopic("École_1"));
        var last = createTopic(owner, newTopic("École_2"));
        var page = body(request(owner, get(TOPICS).param("scope", "PERSONAL_AUTHOR")
                .param("prefix", "éCOLe_").param("page", "1").param("size", "1"), null), 200);
        assertThat(uuid(page.at("/items/0"), "topicId")).isEqualTo(last);
        assertThat(page.toString()).doesNotContain(owner.id().toString());
        expect(request(owner, get(TOPICS).param("scope", "PERSONAL_AUTHOR").param("size", "101"), null), 400);
        expect(request(owner, get(TOPICS).param("scope", "PERSONAL_AUTHOR").param("scopeId", owner.id().toString()), null), 400);
        expect(request(owner, get(TOPICS).param("scope", "GROUP"), null), 400);
        expect(request(owner, post(TOPICS), newTopic("test").put("scope", 0)), 400);
        expect(request(owner, post(TOPICS), newTopic("test").put("name", 1)), 400);
        expect(request(null, get(TOPICS).param("scope", "PERSONAL_AUTHOR"), null), 401);
    }

    @Test void topicScenarioReusesFrozenQuestionWithoutDisclosingPrivateCatalogueMetadata() throws Exception {
        var teacher = author("QUIZ_UPDATE", "QUESTION_UPDATE", "TAG_READ", "TAG_CREATE", "TAG_DELETE");
        var draft = draft(teacher, 3, QuestionType.MCQ_SINGLE);
        var topic = createTopic(teacher, newTopic("Private geography"));
        expect(request(teacher, put(QUESTION_TOPICS, draft.questions().get(0)), topicSet(List.of(), topic)), 200);
        var flat = publishBody(teacher, draft.id(), UUID.randomUUID(), 0, draft.questions());
        var command = scenarioCommand(flat);
        expect(request(teacher, post(TOPIC + "/retire", topic), json.createObjectNode().put("expectedVersion", 1)), 200);
        var published = body(request(teacher, post(SCENARIOS, draft.id()), command), 200);
        var revision = uuid(published, "revisionId");
        var replay = body(request(teacher, post(SCENARIOS, draft.id()), command), 200);
        assertThat(uuid(replay, "revisionId")).isEqualTo(revision);
        assertThat(replay.path("replayed").asBoolean()).isTrue();
        var start = json.createObjectNode();
        start.putArray("steps");
        assertThat(scenarioPreview(teacher, draft.id(), revision, start).toString())
                .doesNotContain(topic.toString(), "Private geography");
        assertThat(sql.queryForObject("""
                SELECT q.topic_ids_v1 FROM question_revisions q JOIN quiz_revision_items i ON i.question_revision_id=q.id
                WHERE i.quiz_revision_id=UUID_TO_BIN(?) AND q.id=UUID_TO_BIN(?)
                """, String.class, revision.toString(), flat.at("/questionRevisionIds/0").asText())).contains(topic.toString());
    }

    @Test void topicContractsAreNamedAndDiscoverableInOnlyTheirOwningGroups() throws Exception {
        var summary = body(request(null, get("/api/v1/api-summary"), null), 200);
        assertThat(summary.toString()).contains("/v3/api-docs/quizzes", "/v3/api-docs/questions");
        for (String group : List.of("", "/quizzes", "/questions")) {
            var spec = body(request(null, get("/v3/api-docs" + group), null), 200);
            var paths = spec.path("paths");
            assertThat(paths.has(QUESTION_TOPICS)).isEqualTo(!group.equals("/quizzes"));
            assertThat(paths.has(TOPICS)).isEqualTo(!group.equals("/questions"));
            for (String path : List.of(TOPICS, TOPIC, TOPIC + "/retire", QUESTION_TOPICS)) {
                if (!paths.has(path)) continue;
                for (var operation : paths.path(path)) {
                    assertThat(operation.path("security").toString()).contains("bearerAuth");
                    for (String status : List.of("400", "401", "404", "409", "503"))
                        assertThat(operation.at("/responses/" + status + "/content/application~1problem+json/schema/$ref")
                                .asText()).endsWith("/ProblemDetail");
                }
            }
            if (!group.equals("/questions")) {
                assertThat(paths.path(TOPICS).path("post").toString()).contains("CreateTopicRequest", "CreatedTopic", "201");
                assertThat(paths.path(TOPICS).path("get").toString()).contains("TopicPage", "prefix", "size", "page");
                assertThat(paths.path(TOPIC).path("patch").toString()).contains("RenameTopicRequest", "TopicResponse");
                assertThat(paths.path(TOPIC + "/retire").path("post").toString()).contains("RetireTopicRequest");
            }
            if (!group.equals("/quizzes"))
                assertThat(paths.path(QUESTION_TOPICS).path("put").toString())
                        .contains("ReplaceQuestionTopicsRequest", "QuestionTopicsResponse");
        }
    }

    @Test
    void versionedDifficultyPublicationUsesExactSnapshotsAndRollsBackReachedWrites() throws Exception {
        var teacher = author("QUIZ_UPDATE", "QUESTION_UPDATE");
        var outsider = author("QUIZ_UPDATE");
        var quiz = draft(teacher, 2);
        var question = quiz.questions().get(0);
        var prompt = "A demanding question with fixed content";
        body(request(teacher, patch("/api/v1/questions/{id}", question),
                addDifficulty(difficultyQuestion(prompt), 5)), 200);
        var first = publishBody(teacher, quiz.id(), UUID.randomUUID(), 0, quiz.questions());
        var firstId = uuid(first, "quizRevisionId");
        var firstState = state(quiz.id());
        var questionPath = "/sections/0/items/0/difficultyLevel";
        assertThat(body(request(teacher, get(STRUCTURE, quiz.id(), firstId), null), 200).at(questionPath + "/grade")
                .asInt()).isEqualTo(5);

        body(request(teacher, patch("/api/v1/questions/{id}", question),
                addDifficulty(difficultyQuestion(prompt), 4)), 200);
        var replacement = UUID.randomUUID();
        faults.mode = FaultMode.ROLLBACK;
        problem(publish(teacher, quiz.id(), replacement, 1, quiz.questions()), 503, "PERSISTENCE_UNAVAILABLE");
        assertThat(faults.reached).isTrue();
        assertThat(state(quiz.id())).isEqualTo(firstState);
        assertThat(rubricQuestionRevisions(question)).isOne();

        faults.mode = null;
        var second = publishBody(teacher, quiz.id(), replacement, 1, quiz.questions());
        assertThat(second.path("publicationVersion").asInt()).isEqualTo(2);
        assertThat(uuid(second, "quizRevisionId")).isNotEqualTo(firstId);
        var secondId = uuid(second, "quizRevisionId");
        assertThat(publishBody(teacher, quiz.id(), replacement, 1, quiz.questions())).isEqualTo(second);
        assertThat(rubricQuestionRevisions(question)).isEqualTo(2);
        body(request(teacher, patch("/api/v1/questions/{id}", question),
                addDifficulty(difficultyQuestion(prompt), 2)), 200);
        var third = publishBody(teacher, quiz.id(), UUID.randomUUID(), 2, quiz.questions());
        var thirdId = uuid(third, "quizRevisionId");

        var extra = draft(teacher, 10);
        var extraPublication = publishBody(teacher, extra.id(), UUID.randomUUID(), 0, extra.questions());
        faults.layoutReads = new ArrayList<>();
        assertThat(body(request(teacher, get(STRUCTURE, quiz.id(), firstId), null), 200).at(questionPath + "/grade")
                .asInt()).isEqualTo(5);
        assertThat(body(request(teacher, get(STRUCTURE, extra.id(), uuid(extraPublication, "quizRevisionId")), null), 200)
                .at("/sections/0/items").size()).isEqualTo(10);
        assertThat(faults.layoutReads).hasSize(2);
        assertThat(faults.layoutReads.get(0).statements()).isEqualTo(faults.layoutReads.get(1).statements());
        assertThat(faults.layoutReads.get(1).bytes()).isLessThan(6_000);
        faults.layoutReads = null;
        assertThat(body(request(teacher, get(STRUCTURE, quiz.id(), secondId), null), 200).at(questionPath + "/grade")
                .asInt()).isEqualTo(4);
        assertThat(body(request(teacher, get(STRUCTURE, quiz.id(), thirdId), null), 200).at(questionPath + "/grade")
                .asInt()).isEqualTo(2);
        structureProblem(request(outsider, get(STRUCTURE, quiz.id(), firstId), null), 404, "UNAVAILABLE");
    }

    private ObjectNode difficultyQuestion(String prompt) {
        var body = json.createObjectNode().put("type", "TRUE_FALSE").put("questionText", prompt);
        body.set("content", contract(QuestionContracts.View.AUTHOR));
        return body;
    }

    private static ObjectNode addDifficulty(ObjectNode body, int grade) {
        body.putObject("difficultyLevel").put("scaleVersion", "difficulty-scale/v1").put("grade", grade);
        return body;
    }

    private JsonNode readQuestion(Persona caller, UUID question) throws Exception {
        return body(request(caller, get("/api/v1/questions/{id}", question), null), 200);
    }

    private static void assertDifficulty(JsonNode saved, int grade, String label, String provenance) {
        var level = saved.path("difficultyLevel");
        assertThat(level.path("scaleVersion").asText()).isEqualTo("difficulty-scale/v1");
        assertThat(level.path("grade").asInt()).isEqualTo(grade);
        assertThat(level.path("label").asText()).isEqualTo(label);
        assertThat(level.path("provenance").asText()).isEqualTo(provenance);
    }

    @Test
    void aReachedWriteRollsBackAndALostCommitAcknowledgementReplaysTheDurableResult() throws Exception {
        var author = author("QUIZ_UPDATE");
        var draft = draft(author, 2);
        UUID key = UUID.randomUUID();
        faults.mode = FaultMode.ROLLBACK;
        problem(publish(author, draft.id(), key, 0, draft.questions()), 503, "PERSISTENCE_UNAVAILABLE");
        assertThat(faults.reached).isTrue();
        assertThat(state(draft.id())).isEqualTo(new State(0, null, 0, 0));
        assertThat(fresh(() -> count("quiz_revisions", draft.id()))).isZero();

        faults.mode = null;
        var first = publishBody(author, draft.id(), key, 0, draft.questions());
        assertAcknowledgement(first, draft.id(), 1, draft.questions());
        var otherOrder = List.of(draft.questions().get(1), draft.questions().get(0));
        UUID replacement = UUID.randomUUID();
        faults.reached = false;
        faults.translationMode = null;
        faults.translationContenders = null;
        faults.translationReached = false;
        faults.mode = FaultMode.LOSE_ACKNOWLEDGEMENT;
        problem(publish(author, draft.id(), replacement, 1, otherOrder), 503, "UNKNOWN_OUTCOME");
        assertThat(faults.reached).isTrue();
        var committed = state(draft.id());
        assertThat(committed).isEqualTo(new State(2, committed.revisionId(), 2, 2));
        assertThat(committed.revisionId()).isNotEqualTo(uuid(first, "quizRevisionId"));

        faults.mode = null;
        var replay = publishBody(author, draft.id(), replacement, 1, otherOrder);
        assertAcknowledgement(replay, draft.id(), 2, otherOrder);
        assertThat(uuid(replay, "quizRevisionId")).isEqualTo(committed.revisionId());
        assertThat(state(draft.id())).isEqualTo(committed);
    }

    @Test
    void concurrentDifferentOrdersFromTheSameVersionCommitExactlyOneWinner() throws Exception {
        var author = author("QUIZ_UPDATE");
        var draft = draft(author, 2);
        var reversed = List.of(draft.questions().get(1), draft.questions().get(0));
        faults.contenders = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        MvcResult first;
        MvcResult second;
        try {
            var a = pool.submit(() -> publish(author, draft.id(), UUID.randomUUID(), 0, draft.questions()));
            var b = pool.submit(() -> publish(author, draft.id(), UUID.randomUUID(), 0, reversed));
            first = a.get(75, TimeUnit.SECONDS);
            second = b.get(75, TimeUnit.SECONDS);
        } finally {
            faults.contenders = null;
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(List.of(first.getResponse().getStatus(), second.getResponse().getStatus()))
                .containsExactlyInAnyOrder(200, 409);
        boolean firstWon = first.getResponse().getStatus() == 200;
        var winner = body(firstWon ? first : second, 200);
        problem(firstWon ? second : first, 409, "STALE_PUBLICATION");
        assertAcknowledgement(winner, draft.id(), 1, firstWon ? draft.questions() : reversed);
        assertThat(state(draft.id())).isEqualTo(new State(1, uuid(winner, "quizRevisionId"), 1, 1));
    }

    @Test
    void acknowledgementSelectsOnlyOneSmallMetadataRowPerItem() throws Exception {
        var author = author("QUIZ_UPDATE");
        for (int size : List.of(2, 12)) {
            var draft = draft(author, size);
            var ack = publishBody(author, draft.id(), UUID.randomUUID(), 0, draft.questions());
            tx.executeWithoutResult(status -> {
                long connection = sql.queryForObject("SELECT CONNECTION_ID()", Long.class);
                var observer = admin();
                var before = wire(observer, connection);
                var projected = publications.revisionItems(draft.id(), uuid(ack, "quizRevisionId")).orElseThrow();
                var after = wire(observer, connection);
                long statements = after.statements() - before.statements();
                long rows = after.rows() - before.rows();
                long bytes = after.bytes() - before.bytes();
                assertThat(projected.questionRevisionIds()).hasSize(size);
                assertThat(statements).isOne();
                assertThat(rows).isEqualTo(size);
                // The text alone in the larger fixture is over 9 KB.
                assertThat(bytes).isBetween(1L, 2048L + size * 128L);
                System.out.printf("935 acknowledgement projection: %d items, %d SELECT, %d rows, %d bytes%n",
                        size, statements, rows, bytes);
            });
        }
    }

    @Test
    void translationCompletesAnImmutableAuthorVersionAndRechecksScopeOnEveryReadAndReplay() throws Exception {
        var owner = author("QUIZ_UPDATE", "QUESTION_UPDATE");
        var foreignModerator = persona("QUESTION_UPDATE", "QUESTION_ADMIN", "QUIZ_MODERATE");
        var draft = draft(owner, 1, QuestionType.MCQ_SINGLE);
        UUID question = draft.questions().get(0);
        var publication = publishBody(owner, draft.id(), UUID.randomUUID(), 0, draft.questions());
        UUID revision = UUID.fromString(publication.path("questionRevisionIds").get(0).asText());
        var sourceBefore = sql.queryForMap("SELECT question_text, content FROM question_revisions WHERE id=UUID_TO_BIN(?)",
                revision.toString());
        var manifest = body(request(owner, get(TRANSLATIONS + "/manifest", question, revision), null), 200);
        var required = manifest.path("requiredFields");
        assertThat(required).hasSizeGreaterThan(2);
        assertThat(required.get(1).path("key").path("kind").asText()).isEqualTo("ITEM_TEXT");
        assertThat(required.get(1).path("key").path("itemId").asText()).isNotBlank();

        var first = translationCommand(0);
        addTranslation(first, required.get(0).path("key"), "Pregunta traducida");
        var versionA = body(saveTranslation(owner, question, revision, "es", first), 200);
        assertThat(versionA.path("status").asText()).isEqualTo("INCOMPLETE");
        assertThat(versionA.path("missingFields")).hasSize(required.size() - 1);
        assertThat(versionA.path("missingFields").get(0)).isEqualTo(required.get(1).path("key"));
        var second = translationCommand(1);
        for (JsonNode field : required) {
            addTranslation(second, field.path("key"), "Traducción " + second.path("fields").size());
        }
        var versionB = body(saveTranslation(owner, question, revision, "es", second), 200);
        assertThat(versionB.path("status").asText()).isEqualTo("COMPLETE");
        assertThat(versionB.path("version").asInt()).isEqualTo(2);
        assertThat(versionB.path("missingFields")).isEmpty();
        var idA = uuid(versionA, "translationVersionId");
        assertThat(idA).isNotEqualTo(uuid(versionB, "translationVersionId"));
        var history = TRANSLATIONS + "/es/versions/{version}";
        assertThat(body(request(owner, get(history, question, revision, idA), null), 200)).isEqualTo(versionA);
        assertThat(body(request(owner, get(TRANSLATIONS + "/es", question, revision), null), 200)).isEqualTo(versionB);
        assertThat(body(saveTranslation(owner, question, revision, "es", first), 200)).isEqualTo(versionA);
        translationProblem(saveTranslation(owner, question, revision, "fr", first), 409, "COMMAND_CONFLICT");
        translationProblem(saveTranslation(owner, question, revision, "es", translationCommand(1)), 409, "STALE_VERSION");
        var french = body(saveTranslation(owner, question, revision, "fr", translationCommand(0)), 200);
        assertThat(french.path("version").asInt()).isOne();

        var reloaded = beans.createBean(QuestionTranslationServiceImpl.class);
        var username = sql.queryForObject("""
                SELECT u.username FROM users u JOIN quiz_publications p ON p.published_by=u.user_id
                WHERE p.revision_id=UUID_TO_BIN(?)
                """, String.class, publication.path("quizRevisionId").asText());
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(username, null, List.of()));
        try {
            assertThat(reloaded.read(question, revision, "es", idA).material().status().name()).isEqualTo("INCOMPLETE");
            assertThat(reloaded.current(question, revision, "es").id()).isEqualTo(uuid(versionB, "translationVersionId"));
        } finally {
            SecurityContextHolder.clearContext();
            beans.destroyBean(reloaded);
        }

        var languages = body(request(owner, get(TRANSLATIONS, question, revision), null), 200).path("languages");
        assertThat(languages).extracting(entry -> entry.path("language").asText()).containsExactly("es", "fr");
        assertThat(languages.get(0).path("version").asInt()).isEqualTo(2);
        assertThat(languages.get(0).has("fields")).isFalse();
        translationProblem(request(foreignModerator, get(history, question, revision, idA), null), 404, "UNAVAILABLE");
        translationProblem(saveTranslation(foreignModerator, question, revision, "es", first), 404, "UNAVAILABLE");
        translationProblem(request(owner, get(history, UUID.randomUUID(), revision, idA), null), 404, "UNAVAILABLE");
        expect(request(null, get(history, question, revision, idA), null), 401);

        sql.update("""
                DELETE rp FROM role_permissions rp JOIN permissions p ON p.permission_id=rp.permission_id
                JOIN user_roles ur ON ur.role_id=rp.role_id
                JOIN quiz_publications qp ON qp.published_by=ur.user_id
                WHERE qp.revision_id=UUID_TO_BIN(?) AND p.permission_name='QUESTION_UPDATE'
                """, publication.path("quizRevisionId").asText());
        translationProblem(request(owner, get(TRANSLATIONS + "/manifest", question, revision), null), 404, "UNAVAILABLE");
        translationProblem(saveTranslation(owner, question, revision, "es", first), 404, "UNAVAILABLE");
        assertThat(translationCount(revision)).isEqualTo(3);
        assertThat(sql.queryForMap("SELECT question_text, content FROM question_revisions WHERE id=UUID_TO_BIN(?)",
                revision.toString())).isEqualTo(sourceBefore);
    }

    @Test
    void translationContractRejectsMalformedWritesAndIsDiscoveredInQuestionsGroup() throws Exception {
        var owner = author("QUIZ_UPDATE", "QUESTION_UPDATE");
        var draft = draft(owner, 1);
        UUID question = draft.questions().get(0);
        var publication = publishBody(owner, draft.id(), UUID.randomUUID(), 0, draft.questions());
        UUID revision = UUID.fromString(publication.path("questionRevisionIds").get(0).asText());

        var invalidItem = translationCommand(0);
        addTranslation(invalidItem, json.createObjectNode().put("kind", "ITEM_TEXT").put("itemId", UUID.randomUUID().toString()),
                "Cannot attach this option");
        translationProblem(saveTranslation(owner, question, revision, "es", invalidItem), 422, "INVALID_CONTENT");
        translationProblem(saveTranslation(owner, question, revision, "ES", translationCommand(0)), 400, "INVALID_INPUT");
        var malformed = translationCommand(0).toString()
                .replace("\"expectedVersion\":0", "\"expectedVersion\":0,\"expectedVersion\":1");
        translationProblem(request(owner, post(TRANSLATIONS + "/es/versions", question, revision)
                .contentType("application/json").content(malformed), null), 400, "INVALID_INPUT");
        var numericText = translationCommand(0);
        numericText.withArray("fields").addObject().put("text", 42).putObject("key").put("kind", "QUESTION_TEXT");
        translationProblem(saveTranslation(owner, question, revision, "es", numericText), 400, "INVALID_INPUT");
        assertThat(translationCount(revision)).isZero();
        assertThat(body(saveTranslation(owner, question, revision, "es", translationCommand(0)), 200)
                .path("status").asText()).isEqualTo("INCOMPLETE");

        var summary = body(request(null, get("/api/v1/api-summary"), null), 200);
        assertThat(summary.toString()).contains("/v3/api-docs/questions");
        for (String docsPath : List.of("/v3/api-docs/questions", "/v3/api-docs")) {
            var spec = body(request(null, get(docsPath), null), 200);
            var save = spec.path("paths").path(TRANSLATIONS + "/{language}/versions").path("post");
            assertThat(save.path("operationId").asText()).isEqualTo("saveQuestionTranslationVersion");
            assertThat(save.path("security").toString()).contains("bearerAuth");
            assertThat(save.at("/requestBody/content/application~1json/schema/$ref").asText())
                    .endsWith("/SaveQuestionTranslationRequest");
            assertThat(save.at("/responses/200/content/application~1json/schema/$ref").asText())
                    .endsWith("/QuestionTranslationResponse");
            for (String status : List.of("400", "404", "409", "422")) {
                assertThat(save.at("/responses/" + status + "/content/application~1problem+json/schema/$ref").asText())
                        .endsWith("/QuestionTranslationProblemDetail");
            }
            assertThat(spec.at("/components/schemas/QuestionTranslationProblemDetail/properties/code/type").asText())
                    .isEqualTo("string");
            assertThat(spec.at("/components/schemas/QuestionTranslationProblemDetail/properties/instance/format").asText())
                    .isEqualTo("uri-reference");
            var readSchemas = Map.of("", "TranslationLanguagesResponse", "/manifest", "TranslationManifestResponse",
                    "/{language}", "QuestionTranslationResponse", "/{language}/versions/{translationVersionId}",
                    "QuestionTranslationResponse");
            readSchemas.forEach((suffix, schema) -> {
                var operation = spec.path("paths").path(TRANSLATIONS + suffix).path("get");
                assertThat(operation.at("/responses/200/content/application~1json/schema/$ref").asText())
                        .endsWith("/" + schema);
                assertThat(operation.path("security").toString()).contains("bearerAuth");
            });
            assertThat(spec.at("/components/schemas/TranslationFieldKey/properties/itemId/type"))
                    .extracting(JsonNode::asText).containsExactlyInAnyOrder("string", "null");
            assertThat(spec.at("/components/schemas/TranslationFieldKey/properties/gapId/type"))
                    .extracting(JsonNode::asText).containsExactlyInAnyOrder("integer", "null");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"tr-TR", "en"})
    void translationFillGapPreservesCorrectOptionIdentityAndUsesRootNormalization(String localeTag) throws Exception {
        var owner = author("QUIZ_UPDATE", "QUESTION_UPDATE");
        var draft = draft(owner, 0);
        var content = json.createObjectNode().put("text", "The capitals of France and Peru are {01} and {2}.");
        var gaps = content.putArray("gaps");
        gaps.addObject().put("id", 1).put("answer", "Paris");
        gaps.addObject().put("id", 2).put("answer", "Lima");
        var options = content.putArray("options");
        List.of("Rome", "Paris", "Munich", "Lima", "London", "Berlin", "Prague", "Athens").forEach(options::add);
        var source = json.createObjectNode().put("type", "FILL_GAP").put("difficulty", "EASY")
                .put("questionText", "Complete the sentence.");
        source.set("content", content);
        source.putArray("quizIds").add(draft.id().toString());
        UUID question = uuid(body(request(owner, post("/api/v1/questions"), source), 201), "questionId");
        var publication = publishBody(owner, draft.id(), UUID.randomUUID(), 0, List.of(question));
        UUID revision = UUID.fromString(publication.path("questionRevisionIds").get(0).asText());
        var manifest = body(request(owner, get(TRANSLATIONS + "/manifest", question, revision), null), 200);

        var incomplete = translationCommand(0);
        var missingAnswer = translationCommand(1);
        var swapped = translationCommand(1);
        var corrected = translationCommand(1).put("commandId", swapped.path("commandId").asText());
        var sourceFields = new ArrayList<JsonNode>();
        manifest.path("requiredFields").forEach(sourceFields::add);
        Collections.reverse(sourceFields); // The submitted order must not affect the mapping.
        for (JsonNode field : sourceFields) {
            var key = field.path("key");
            String original = field.path("sourceText").asText();
            String kind = key.path("kind").asText();
            String translated = kind.equals("GAP_TEMPLATE") ? "Las capitales de Perú y Francia son {2} y {1}." : original;
            addTranslation(missingAnswer, key, kind.equals("ITEM_TEXT") && original.equals("Paris") ? "Lyon" : translated);
            String swappedText = kind.equals("ITEM_TEXT") ? switch (original) {
                case "Paris" -> "Rome";
                case "Rome" -> "Paris";
                default -> translated;
            } : translated;
            addTranslation(swapped, key, swappedText);
            if (!original.equals("Athens")) addTranslation(incomplete, key, swappedText);
            addTranslation(corrected, key, switch (original) {
                case "Paris" -> "París";
                case "Lima" -> kind.equals("GAP_ANSWER") ? "LIMA" : " lima ";
                default -> translated;
            });
        }

        var versionA = body(saveTranslation(owner, question, revision, "es", incomplete), 200);
        assertThat(versionA.path("status").asText()).isEqualTo("INCOMPLETE");
        assertThat(versionA.path("missingFields")).hasSize(1);
        translationProblem(saveTranslation(owner, question, revision, "es", missingAnswer), 422, "INVALID_CONTENT");
        translationProblem(saveTranslation(owner, question, revision, "es", swapped), 422, "INVALID_CONTENT");
        assertThat(translationCount(revision)).isOne();
        assertThat(body(request(owner, get(TRANSLATIONS + "/es", question, revision), null), 200)).isEqualTo(versionA);

        Locale previous = Locale.getDefault();
        JsonNode versionB;
        try {
            Locale.setDefault(Locale.forLanguageTag(localeTag));
            versionB = body(saveTranslation(owner, question, revision, "es", corrected), 200);
        } finally {
            Locale.setDefault(previous);
        }
        assertThat(versionB.path("status").asText()).isEqualTo("COMPLETE");
        assertThat(versionB.path("version").asInt()).isEqualTo(2);
        assertThat(body(request(owner, get(TRANSLATIONS + "/es/versions/{id}", question, revision,
                uuid(versionB, "translationVersionId")), null), 200)).isEqualTo(versionB);
        assertThat(body(saveTranslation(owner, question, revision, "es", corrected), 200)).isEqualTo(versionB);
        assertThat(body(saveTranslation(owner, question, revision, "es", incomplete), 200)).isEqualTo(versionA);
        assertThat(translationCount(revision)).isEqualTo(2);
    }

    @Test
    void translationReachedWriteRollsBackAndLostAcknowledgementReplaysBeforeConcurrentUpdates() throws Exception {
        var owner = author("QUIZ_UPDATE", "QUESTION_UPDATE");
        var draft = draft(owner, 1);
        UUID question = draft.questions().get(0);
        var publication = publishBody(owner, draft.id(), UUID.randomUUID(), 0, draft.questions());
        UUID revision = UUID.fromString(publication.path("questionRevisionIds").get(0).asText());
        var first = translationCommand(0);

        faults.translationMode = FaultMode.ROLLBACK;
        translationProblem(saveTranslation(owner, question, revision, "es", first), 503, "PERSISTENCE_UNAVAILABLE");
        assertThat(faults.translationReached).isTrue();
        assertThat(translationCount(revision)).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM question_translation_streams WHERE question_revision_id=UUID_TO_BIN(?)",
                Integer.class, revision.toString())).isZero();
        faults.translationReached = false;
        faults.translationMode = FaultMode.LOSE_ACKNOWLEDGEMENT;
        translationProblem(saveTranslation(owner, question, revision, "es", first), 503, "PERSISTENCE_UNAVAILABLE");
        assertThat(faults.translationReached).isTrue();
        assertThat(translationCount(revision)).isOne();
        faults.translationMode = null;
        var saved = body(request(owner, get(TRANSLATIONS + "/es", question, revision), null), 200);
        assertThat(body(saveTranslation(owner, question, revision, "es", first), 200)).isEqualTo(saved);

        faults.translationContenders = new CyclicBarrier(2);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var a = workers.submit(() -> saveTranslation(owner, question, revision, "es", translationCommand(1)));
            var b = workers.submit(() -> saveTranslation(owner, question, revision, "es", translationCommand(1)));
            var outcomes = List.of(a.get(90, TimeUnit.SECONDS), b.get(90, TimeUnit.SECONDS));
            assertThat(outcomes).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(200, 409);
            var loser = outcomes.stream().filter(result -> result.getResponse().getStatus() == 409).findFirst().orElseThrow();
            translationProblem(loser, 409, "STALE_VERSION");
        } finally {
            workers.shutdownNow();
        }
        assertThat(translationCount(revision)).isEqualTo(2);
        assertThat(body(request(owner, get(TRANSLATIONS + "/es", question, revision), null), 200)
                .path("version").asInt()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"DEBUG", "TRACE"})
    void rubricMvcDiagnosticsRedactSuccessfulCommandsAndResponses(String level) throws Exception {
        var owner = author("QUIZ_UPDATE", "QUESTION_UPDATE");
        var quiz = draft(owner, 1, QuestionType.OPEN);
        UUID question = quiz.questions().get(0);
        var flat = publishBody(owner, quiz.id(), UUID.randomUUID(), 0, quiz.questions());
        var save = rubricDraft(flat, 0, 0, 6731, "question.rubric", "question.open.response");
        var publish = rubricPublication(1);

        try (var logs = new DiagnosticCapture("org.springframework.web.servlet.mvc.method.annotation", Level.toLevel(level))) {
            var saved = body(rubricSave(owner, quiz.id(), question, save), 200);
            var published = body(rubricPublish(owner, quiz.id(), question, publish), 200);
            assertThat(published.path("draft")).isEqualTo(saved);
            assertThat(saved.at("/rubric/criteria/0/levels/0/awardBasisPoints").asInt()).isEqualTo(6731);
            UUID rubricVersion = uuid(published, "rubricVersionId");
            UUID questionRevision = uuid(published, "questionRevisionId");

            var diagnostics = logs.text();
            assertThat(diagnostics).contains("SaveRubricDraftRequest[redacted]", "PublishRubricRequest[redacted]",
                    "Writing [RubricDraftResponse[redacted]", "Writing [RubricPublicationResponse[redacted]");
            assertThat(diagnostics).doesNotContain(save.path("commandId").asText(), publish.path("commandId").asText(),
                    rubricVersion.toString(), questionRevision.toString(), saved.path("rubricHash").asText(),
                    "awardBasisPoints=6731", "weightBasisPoints=6731", "sourceQuestionRevisionId=");
        }
    }

    @Test
    void rubricJdbcFailureIsSanitizedBeforeTransactionTraceAndRollsBack() throws Exception {
        var owner = author("QUIZ_UPDATE", "QUESTION_UPDATE");
        var quiz = draft(owner, 1, QuestionType.OPEN);
        UUID question = quiz.questions().get(0);
        var flat = publishBody(owner, quiz.id(), UUID.randomUUID(), 0, quiz.questions());
        var save = rubricDraft(flat, 0, 0, 6731, "question.rubric", "question.open.response");
        String privateDriverMessage = "SYNTHETIC_RUBRIC_DRIVER_PAYLOAD";
        sql.execute("CREATE TABLE rubric_failed_insert_probe (command_id BINARY(16)) ENGINE=MEMORY");
        try {
            // A test-only checkpoint survives rollback so the failure cannot pass without reaching the INSERT.
            sql.execute("""
                    CREATE TRIGGER rubric_fail_after_draft_insert AFTER INSERT ON author_rubric_drafts
                    FOR EACH ROW BEGIN
                        INSERT INTO rubric_failed_insert_probe VALUES (NEW.command_id);
                        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '%s';
                    END
                    """.formatted(privateDriverMessage));
            try (var logs = new DiagnosticCapture("org.springframework.transaction.interceptor", Level.TRACE)) {
                var failure = rubricProblem(rubricSave(owner, quiz.id(), question, save), 503, "PERSISTENCE_UNAVAILABLE");
                assertThat(failure.toString()).doesNotContain(privateDriverMessage);
                assertThat(logs.text()).contains("JdbcQuizRubricRepository.insertDraft", "Database operation failed")
                        .doesNotContain(privateDriverMessage);
            }
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM rubric_failed_insert_probe WHERE command_id=UUID_TO_BIN(?)
                    """, Integer.class, save.path("commandId").asText()))).isOne();
            assertThat(fresh(() -> count("author_rubric_drafts", quiz.id()))).isZero();
        } finally {
            sql.execute("DROP TRIGGER IF EXISTS rubric_fail_after_draft_insert");
            sql.execute("DROP TABLE rubric_failed_insert_probe");
        }
        assertThat(body(rubricSave(owner, quiz.id(), question, save), 200).path("draftVersion").asInt()).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"json", "hash", "scoring"})
    void corruptRetainedRubricReturnsAnIntegrityError(String evidence) throws Exception {
        var owner = author("QUIZ_UPDATE", "QUESTION_UPDATE");
        var quiz = draft(owner, 1, QuestionType.OPEN);
        UUID question = quiz.questions().get(0);
        var flat = publishBody(owner, quiz.id(), UUID.randomUUID(), 0, quiz.questions());
        var save = rubricDraft(flat, 0, 0, 6000, "question.rubric", "question.open.response");
        body(rubricSave(owner, quiz.id(), question, save), 200);
        var publish = rubricPublication(1);
        var ack = body(rubricPublish(owner, quiz.id(), question, publish), 200);
        UUID version = uuid(ack, "rubricVersionId");
        assertThat(body(readRubric(owner, quiz.id(), question, version), 200)).isEqualTo(ack);

        String damage = switch (evidence) {
            case "json" -> "canonical_rubric='{}'";
            case "hash" -> "rubric_hash=UNHEX(REPEAT('00',32))";
            case "scoring" -> "scoring_id='INVALID STORED CONTRACT'";
            default -> throw new IllegalArgumentException(evidence);
        };
        assertThat(sql.update("UPDATE author_rubric_drafts SET " + damage
                + " WHERE quiz_id=UUID_TO_BIN(?) AND question_id=UUID_TO_BIN(?) AND draft_version=1",
                quiz.id().toString(), question.toString())).isOne();

        rubricProblem(readRubric(owner, quiz.id(), question, version), 500, "INTERNAL_ERROR");
        rubricProblem(request(owner, get(RUBRICS + "/drafts/current", quiz.id(), question), null), 500, "INTERNAL_ERROR");
        rubricProblem(rubricPublish(owner, quiz.id(), question, publish), 500, "INTERNAL_ERROR");
        assertThat(fresh(() -> count("author_rubric_publications", quiz.id()))).isOne();
    }

    @ParameterizedTest
    @CsvSource({"question.rubric, 2", "question.open.binary, 1"})
    void publishedRubricRejectsChangedScoringContractOnReadAndExactReplay(String scoringId, int scoringVersion) throws Exception {
        var owner = author("QUIZ_UPDATE", "QUESTION_UPDATE");
        var quiz = draft(owner, 1, QuestionType.OPEN);
        UUID question = quiz.questions().get(0);
        var flat = publishBody(owner, quiz.id(), UUID.randomUUID(), 0, quiz.questions());
        body(rubricSave(owner, quiz.id(), question,
                rubricDraft(flat, 0, 0, 6000, "question.rubric", "question.open.response")), 200);
        var publish = rubricPublication(1);
        var ack = body(rubricPublish(owner, quiz.id(), question, publish), 200);
        UUID version = uuid(ack, "rubricVersionId");
        assertThat(body(readRubric(owner, quiz.id(), question, version), 200)).isEqualTo(ack);
        assertThat(body(rubricPublish(owner, quiz.id(), question, publish), 200)).isEqualTo(ack);

        assertThat(sql.update("""
                UPDATE author_rubric_drafts SET scoring_id=?, scoring_version=?
                WHERE quiz_id=UUID_TO_BIN(?) AND question_id=UUID_TO_BIN(?) AND draft_version=1
                """, scoringId, scoringVersion, quiz.id().toString(), question.toString())).isOne();
        var draft = body(request(owner, get(RUBRICS + "/drafts/current", quiz.id(), question), null), 200);
        assertThat(draft.at("/scoringContract/id").asText()).isEqualTo(scoringId);
        assertThat(draft.at("/scoringContract/version").asInt()).isEqualTo(scoringVersion);
        assertThat(draft.path("rubricHash")).isEqualTo(ack.at("/draft/rubricHash"));

        rubricProblem(readRubric(owner, quiz.id(), question, version), 500, "INTERNAL_ERROR");
        rubricProblem(rubricPublish(owner, quiz.id(), question, publish), 500, "INTERNAL_ERROR");
        assertThat(fresh(() -> count("author_rubric_publications", quiz.id()))).isOne();
        assertThat(rubricQuestionRevisions(question)).isEqualTo(2);
    }

    @Test
    void authorRubricKeepsExactHistoryAndLeavesOrdinaryPublicationInPlace() throws Exception {
        var owner = author("QUIZ_UPDATE", "QUESTION_UPDATE");
        var quiz = draft(owner, 3, QuestionType.OPEN);
        UUID question = quiz.questions().get(1);
        var flat = publishBody(owner, quiz.id(), UUID.randomUUID(), 0, quiz.questions());
        var original = state(quiz.id());
        var first = rubricDraft(flat, 1, 0, 6000, "question.rubric", "question.open.response");
        var draftV1 = body(rubricSave(owner, quiz.id(), question, first), 200);
        assertThat(draftV1.path("draftVersion").asInt()).isOne();
        assertThat(draftV1.path("rubricHash").asText()).matches("[0-9a-f]{64}");
        assertThat(body(request(owner, get(RUBRICS + "/drafts/current", quiz.id(), question), null), 200))
                .isEqualTo(draftV1);
        var commandV1 = rubricPublication(1);
        var pubV1 = body(rubricPublish(owner, quiz.id(), question, commandV1), 200);
        assertThat(pubV1.path("draft")).isEqualTo(draftV1);
        assertThat(pubV1.path("questionRevisionId")).isNotEqualTo(draftV1.path("sourceQuestionRevisionId"));

        var second = rubricDraft(flat, 1, 1, 5000, "question.rubric", "question.open.response");
        var draftV2 = body(rubricSave(owner, quiz.id(), question, second), 200);
        assertThat(body(rubricSave(owner, quiz.id(), question, first), 200)).isEqualTo(draftV1);
        rubricProblem(rubricPublish(owner, quiz.id(), question, rubricPublication(1)), 409, "DRAFT_CONFLICT");
        var pubV2 = body(rubricPublish(owner, quiz.id(), question, rubricPublication(2)), 200);
        assertThat(pubV2.path("draft")).isEqualTo(draftV2);
        assertThat(pubV2.path("questionRevisionId")).isNotEqualTo(pubV1.path("questionRevisionId"));
        assertThat(pubV2.path("rubricVersionId")).isNotEqualTo(pubV1.path("rubricVersionId"));
        assertThat(draftV2.path("rubricHash")).isNotEqualTo(draftV1.path("rubricHash"));
        assertThat(body(rubricPublish(owner, quiz.id(), question, commandV1), 200)).isEqualTo(pubV1);
        rubricProblem(rubricPublish(owner, quiz.id(), question, commandV1.deepCopy().put("draftVersion", 2)),
                409, "COMMAND_CONFLICT");
        MvcResult historical;
        var measuredReads = new ArrayList<Wire>();
        faults.rubricReads = measuredReads;
        try {
            historical = request(owner, get(RUBRICS + "/publications/{id}", quiz.id(), question,
                    uuid(pubV1, "rubricVersionId")), null);
        } finally {
            faults.rubricReads = null;
        }
        assertThat(historical.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(body(historical, 200)).isEqualTo(pubV1);
        assertThat(measuredReads).hasSize(1).allSatisfy(read -> {
            assertThat(read.statements()).isOne();
            assertThat(read.rows()).isOne();
        });
        assertThat(state(quiz.id())).isEqualTo(original);
        assertThat(fresh(() -> count("author_rubric_publications", quiz.id()))).isEqualTo(2);
        assertThat(rubricQuestionRevisions(question)).isEqualTo(3);
        assertThat(fresh(() -> sql.queryForObject("""
                SELECT COUNT(*) FROM author_rubric_publications p
                WHERE p.quiz_id=UUID_TO_BIN(?) AND
                (EXISTS (SELECT 1 FROM quiz_revision_items i WHERE i.question_revision_id=p.question_revision_id)
                 OR EXISTS (SELECT 1 FROM question_revision_contract_bindings b WHERE b.question_revision_id=p.question_revision_id))
                """, Integer.class, quiz.id().toString()))).isZero();
    }

    @Test
    void authorRubricRejectsIncompatibleScoringAndCurrentAuthorityDenials() throws Exception {
        var owner = author("QUIZ_UPDATE", "QUESTION_UPDATE");
        var other = author("QUIZ_UPDATE", "QUESTION_UPDATE");
        var limited = author("QUIZ_UPDATE");
        var quiz = draft(owner, 1, QuestionType.OPEN);
        UUID question = quiz.questions().get(0);
        var flat = publishBody(owner, quiz.id(), UUID.randomUUID(), 0, quiz.questions());
        var auto = rubricDraft(flat, 0, 0, 6000, "question.open.binary", "question.open.response");
        expect(rubricSave(null, quiz.id(), question, auto), 401);
        var denied = rubricProblem(rubricSave(other, quiz.id(), question, auto), 404, "UNAVAILABLE");
        assertThat(rubricProblem(rubricSave(other, UUID.randomUUID(), question, auto), 404, "UNAVAILABLE"))
                .isEqualTo(denied);
        var limitedQuiz = draft(limited, 1, QuestionType.OPEN);
        var limitedFlat = publishBody(limited, limitedQuiz.id(), UUID.randomUUID(), 0, limitedQuiz.questions());
        rubricProblem(rubricSave(limited, limitedQuiz.id(), limitedQuiz.questions().get(0),
                rubricDraft(limitedFlat, 0, 0, 6000, "question.rubric", "question.open.response")), 404, "UNAVAILABLE");
        rubricProblem(rubricSave(owner, quiz.id(), limitedQuiz.questions().get(0), auto), 404, "UNAVAILABLE");
        rubricProblem(rubricSave(owner, quiz.id(), question, auto.deepCopy()
                .put("sourceQuizRevisionId", UUID.randomUUID().toString())), 404, "UNAVAILABLE");
        rubricProblem(rubricSave(owner, quiz.id(), question, auto.deepCopy().put("unexpected", true)), 400, "INVALID_INPUT");
        var mint = auto.deepCopy();
        ((ObjectNode) mint.at("/rubric/criteria/0")).put("weightBasisPoints", 6001);
        ((ObjectNode) mint.at("/rubric/criteria/0/levels/0")).put("awardBasisPoints", 6001);
        rubricProblem(rubricSave(owner, quiz.id(), question, mint), 422, "INVALID_CONTENT");
        body(rubricSave(owner, quiz.id(), question, auto), 200);
        rubricProblem(rubricPublish(owner, quiz.id(), question, rubricPublication(1)), 422, "INVALID_CONTENT");
        var mismatch = rubricDraft(flat, 0, 1, 6000, "question.rubric", "question.true-false.response");
        body(rubricSave(owner, quiz.id(), question, mismatch), 200);
        rubricProblem(rubricPublish(owner, quiz.id(), question, rubricPublication(2)), 422, "INVALID_CONTENT");
        assertThat(fresh(() -> count("author_rubric_publications", quiz.id()))).isZero();
        assertThat(rubricQuestionRevisions(question)).isOne();
        var correct = rubricDraft(flat, 0, 2, 6000, "question.rubric", "question.open.response");
        body(rubricSave(owner, quiz.id(), question, correct), 200);
        var accepted = body(rubricPublish(owner, quiz.id(), question, rubricPublication(3)), 200);
        rubricProblem(request(other, get(RUBRICS + "/publications/{id}", quiz.id(), question,
                uuid(accepted, "rubricVersionId")), null), 404, "UNAVAILABLE");
    }

    @Test
    void authorRubricRollsBackTheReachedWriteAndCanReplayACommittedUnknownOutcome() throws Exception {
        var owner = author("QUIZ_UPDATE", "QUESTION_UPDATE");
        var quiz = draft(owner, 1, QuestionType.OPEN);
        UUID question = quiz.questions().get(0);
        var flat = publishBody(owner, quiz.id(), UUID.randomUUID(), 0, quiz.questions());
        body(rubricSave(owner, quiz.id(), question, rubricDraft(flat, 0, 0, 6000, "question.rubric", "question.open.response")), 200);
        var publish = rubricPublication(1);
        try {
            faults.rubricMode = FaultMode.ROLLBACK;
            rubricProblem(rubricPublish(owner, quiz.id(), question, publish), 503, "PERSISTENCE_UNAVAILABLE");
            assertThat(faults.rubricReached).isTrue();
            assertThat(fresh(() -> count("author_rubric_publications", quiz.id()))).isZero();
            assertThat(rubricQuestionRevisions(question)).isOne();
            faults.rubricMode = FaultMode.LOSE_ACKNOWLEDGEMENT;
            faults.rubricReached = false;
            rubricProblem(rubricPublish(owner, quiz.id(), question, publish), 503, "UNKNOWN_OUTCOME");
            assertThat(faults.rubricReached).isTrue();
        } finally {
            faults.rubricMode = null;
        }
        assertThat(fresh(() -> count("author_rubric_publications", quiz.id()))).isOne();
        assertThat(rubricQuestionRevisions(question)).isEqualTo(2);
        var recovered = body(rubricPublish(owner, quiz.id(), question, publish), 200);
        assertThat(uuid(recovered, "questionRevisionId")).isEqualTo(faults.rubricWrittenRevision);
    }

    @Test
    void concurrentRubricPublicationHasOneWinnerAndOneDurableRevision() throws Exception {
        var owner = author("QUIZ_UPDATE", "QUESTION_UPDATE");
        var quiz = draft(owner, 1, QuestionType.OPEN);
        UUID question = quiz.questions().get(0);
        var flat = publishBody(owner, quiz.id(), UUID.randomUUID(), 0, quiz.questions());
        body(rubricSave(owner, quiz.id(), question, rubricDraft(flat, 0, 0, 6000, "question.rubric", "question.open.response")), 200);
        var a = rubricPublication(1);
        var b = rubricPublication(1);
        faults.contenders = new CyclicBarrier(2);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var writeA = workers.submit(() -> rubricPublish(owner, quiz.id(), question, a));
            var writeB = workers.submit(() -> rubricPublish(owner, quiz.id(), question, b));
            var resultA = writeA.get(90, TimeUnit.SECONDS);
            var resultB = writeB.get(90, TimeUnit.SECONDS);
            assertThat(List.of(resultA, resultB)).extracting(result -> result.getResponse().getStatus())
                    .containsExactlyInAnyOrder(200, 409);
            boolean aWon = resultA.getResponse().getStatus() == 200;
            rubricProblem(aWon ? resultB : resultA, 409, "DRAFT_CONFLICT");
            faults.contenders = null;
            assertThat(body(rubricPublish(owner, quiz.id(), question, aWon ? a : b), 200))
                    .isEqualTo(body(aWon ? resultA : resultB, 200));
        } finally {
            faults.contenders = null;
            workers.shutdownNow();
        }
        assertThat(fresh(() -> count("author_rubric_publications", quiz.id()))).isOne();
        assertThat(rubricQuestionRevisions(question)).isEqualTo(2);
    }

    @Test
    void rubricAuthoringHasNamedGroupedContractAndValidExamples() throws Exception {
        var spec = body(request(null, get("/v3/api-docs/quizzes"), null), 200);
        var paths = spec.path("paths");
        assertThat(paths.path(RUBRICS + "/drafts/current").at("/get/operationId").asText()).isEqualTo("getCurrentAuthorRubricDraft");
        assertThat(paths.path(RUBRICS + "/publications/{rubricVersionId}").at("/get/operationId").asText())
                .isEqualTo("getAuthorRubricPublication");
        for (var path : List.of("/drafts", "/publications")) {
            var operation = paths.path(RUBRICS + path).path("post");
            assertThat(operation.path("security").get(0).has("bearerAuth")).isTrue();
            assertThat(operation.at("/responses/422/content/application~1problem+json/schema/$ref").asText())
                    .endsWith("/ProblemDetail");
            var request = operation.at("/requestBody/content/application~1json");
            assertThat(request.path("examples").size()).isOne();
            assertThat(matchesFormSchema(spec, request.path("schema"), request.path("examples").elements().next().path("value"), 0))
                    .isTrue();
            assertThat(operation.at("/responses/200/content/application~1json/schema/$ref").asText())
                    .startsWith("#/components/schemas/Rubric");
        }
        var summary = body(request(null, get("/api/v1/api-summary"), null), 200);
        assertThat(summary.toString()).contains("/v3/api-docs/quizzes");
        var attempts = body(request(null, get("/v3/api-docs/attempts"), null), 200);
        assertThat(attempts.path("paths").has(RUBRICS + "/publications")).isFalse();
    }

    private ObjectNode rubricDraft(JsonNode flat, int questionIndex, long expected, int weight,
                                   String scoringId, String responseId) {
        var command = json.createObjectNode().put("commandId", UUID.randomUUID().toString()).put("expectedVersion", expected)
                .put("sourceQuizRevisionId", flat.path("quizRevisionId").asText())
                .put("sourceQuestionRevisionId", flat.path("questionRevisionIds").get(questionIndex).asText());
        command.putObject("scoringContract").put("id", scoringId).put("version", 1);
        var rubric = command.putObject("rubric").put("version", 1).put("unit", "QUESTION_MAX_BASIS_POINTS");
        rubric.putObject("response").put("id", responseId).put("version", 1);
        var criteria = rubric.putArray("criteria");
        for (int index = 0; index < 2; index++) {
            int award = index == 0 ? weight : 10_000 - weight;
            criteria.addObject().put("id", new UUID(0, index + 1).toString()).put("weightBasisPoints", award)
                    .putArray("levels").addObject().put("id", new UUID(0, index + 3).toString()).put("awardBasisPoints", award);
        }
        return command;
    }

    private ObjectNode rubricPublication(long draftVersion) {
        return json.createObjectNode().put("commandId", UUID.randomUUID().toString()).put("draftVersion", draftVersion);
    }

    private MvcResult rubricSave(Persona actor, UUID quiz, UUID question, JsonNode command) throws Exception {
        return request(actor, post(RUBRICS + "/drafts", quiz, question), command);
    }

    private MvcResult rubricPublish(Persona actor, UUID quiz, UUID question, JsonNode command) throws Exception {
        return request(actor, post(RUBRICS + "/publications", quiz, question), command);
    }

    private MvcResult readRubric(Persona actor, UUID quiz, UUID question, UUID version) throws Exception {
        return request(actor, get(RUBRICS + "/publications/{id}", quiz, question, version), null);
    }

    private JsonNode rubricProblem(MvcResult result, int status, String code) throws Exception {
        var failure = (ObjectNode) body(result, status);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(failure.path("code").asText()).isEqualTo("AUTHOR_RUBRIC_" + code);
        assertThat(failure.toString()).doesNotContain("checkpoint", "SQL", "weightBasisPoints");
        failure.remove(List.of("instance", "timestamp"));
        return failure;
    }

    private int rubricQuestionRevisions(UUID question) {
        return fresh(() -> sql.queryForObject("SELECT COUNT(*) FROM question_revisions WHERE question_id=UUID_TO_BIN(?)",
                Integer.class, question.toString()));
    }

    private ObjectNode translationCommand(int version) {
        var command = json.createObjectNode().put("commandId", UUID.randomUUID().toString()).put("expectedVersion", version);
        command.putArray("fields");
        return command;
    }

    private void addTranslation(ObjectNode command, JsonNode key, String text) {
        command.withArray("fields").addObject().put("text", text).set("key", key);
    }

    private MvcResult saveTranslation(Persona author, UUID question, UUID revision, String language, JsonNode command) throws Exception {
        return request(author, post(TRANSLATIONS + "/{language}/versions", question, revision, language), command);
    }

    private void translationProblem(MvcResult result, int status, String code) throws Exception {
        var failure = body(result, status);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(failure.path("code").asText()).isEqualTo("QUESTION_TRANSLATION_" + code);
        assertThat(failure.path("instance").asText()).startsWith("/api/v1/questions/");
        assertThat(failure.toString()).doesNotContain("Exception", "checkpoint", "SQL");
    }

    private int translationCount(UUID revision) {
        return fresh(() -> sql.queryForObject("SELECT COUNT(*) FROM question_translation_versions WHERE question_revision_id=UUID_TO_BIN(?)",
                Integer.class, revision.toString()));
    }

    private static Wire wire(JdbcTemplate admin, long connection) {
        return admin.queryForObject("""
                SELECT SUM(e.COUNT_STAR) AS statements, SUM(e.SUM_ROWS_SENT) AS rows_sent,
                       CAST(s.VARIABLE_VALUE AS UNSIGNED) AS bytes_sent
                FROM performance_schema.threads t
                JOIN performance_schema.events_statements_summary_by_thread_by_event_name e USING (THREAD_ID)
                JOIN performance_schema.status_by_thread s USING (THREAD_ID)
                WHERE t.PROCESSLIST_ID = ? AND e.EVENT_NAME = 'statement/sql/select' AND s.VARIABLE_NAME = 'Bytes_sent'
                GROUP BY s.VARIABLE_VALUE
                """, (row, index) -> new Wire(row.getLong("statements"), row.getLong("rows_sent"),
                row.getLong("bytes_sent")), connection);
    }

    @Test
    void formalD38ThroughHttpKeepsOneAttemptAndReleasesOnlyScoreAndPassAtTheCapturedInstant() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var outsider = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var roster = new ArrayList<Persona>(List.of(learner));
        for (int i = 1; i < 10; i++) roster.add(persona("ATTEMPT_CREATE", "ATTEMPT_READ"));
        var draft = d38Draft(teacher);
        var revision = installGoldenExamBank(teacher, draft, D38_REVISION, 1000);
        var close = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(900);
        var configurationPath = API + "/" + draft.id() + "/revisions/" + revision + "/release-configurations";
        var schedule = formalSchedule(close);
        var release = body(request(teacher, post(configurationPath), schedule), 200);
        var alternative = formalSchedule(close.plusSeconds(3600)).put("expectedVersion", 1);
        var laterRelease = body(request(teacher, post(configurationPath), alternative), 200);
        var exam = publishFormalExam(teacher, roster, revision, close, uuid(release, "id"));
        var assignment = exam.assignment();
        var launch = exam.launch();
        var standardPath = "/api/v2/attempts/assignments/" + assignment;
        var startPath = standardPath + "/formal";
        var key = UUID.randomUUID();
        expect(command(null, startPath, key, launch), 401);
        expect(command(outsider, startPath, key, launch), 404);
        expect(command(learner, standardPath, key, launch), 404);
        expect(command(learner, startPath, key, launch.deepCopy().put("timerDuration", 0)), 400);
        expect(command(learner, startPath, key, launch.deepCopy().put("publicationNumber", 1.5)), 400);

        var spec = body(request(null, get("/v3/api-docs/attempts-v2"), null), 200);
        var startSpec = spec.at("/paths/~1api~1v2~1attempts~1assignments~1{assignmentId}~1formal/post");
        assertThat(startSpec.path("operationId").asText()).isEqualTo("startFormalExamAttempt");
        assertThat(startSpec.toString()).contains("FormalExamStartRequest", "FormalExamStartAcknowledgement", "application/problem+json");
        assertThat(startSpec.path("description").asText()).contains("ATTEMPT_CREATE", "Fresh starts also require current ATTEMPT_READ");
        assertThat(spec.at("/components/schemas/ParticipantResultView/properties/passed/type").asText()).isEqualTo("boolean");
        assertThat(body(request(null, get("/api/v1/api-summary"), null), 200).toString()).contains("attempts-v2");

        var started = command(learner, startPath, key, launch);
        assertThat(started.getResponse().getStatus()).as("Formal start outcome: %s",
                json.readTree(started.getResponse().getContentAsString()).path("code").asText()).isEqualTo(200);
        var start = body(started, 200);
        var attempt = uuid(start, "attemptId");
        var path = "/api/v2/attempts/" + attempt;
        assertThat(uuid(start, "quizRevisionId")).isEqualTo(revision);
        var formId = uuid(start, "formId");
        var selected = formalSelection(formId);
        assertThat(selected).containsExactlyElementsOf(java.util.stream.IntStream.of(1000, 1004, 1005, 1009, 1011,
                1013, 1014, 1015, 1017, 1018, 1020, 1023, 1024, 1025, 1027, 1028, 1032, 1034, 1036, 1039)
                .mapToObj(i -> new UUID(0, i).toString()).toList());
        assertThat(body(command(learner, startPath, key, launch), 200)).isEqualTo(((ObjectNode) start).deepCopy().put("replayed", true));
        expect(command(learner, startPath, UUID.randomUUID(), launch), 409);
        expect(request(outsider, get(path), null), 404);
        assertThat(fresh(() -> sql.queryForObject("""
                SELECT COUNT(*) FROM attempt_assignment_start_binding WHERE assignment_id=UUID_TO_BIN(?)
                """, Integer.class, assignment.toString()))).isOne();
        var peer = roster.get(1);
        var peerStart = body(command(peer, startPath, UUID.randomUUID(), launch), 200);
        var peerAttempt = uuid(peerStart, "attemptId");
        var view = body(request(learner, get(path), null), 200);
        assertThat(view.toString()).contains(close.toString());
        assertThat(view.has("result")).isFalse();

        var submission = completeD38(learner, path);

        var results = beans.getBean(uk.gegc.quizmaker.features.result.application.FormalExamResultWork.class);
        var worker = beans.getBean(uk.gegc.quizmaker.features.result.application.ScheduledResultReleaseService.class);
        results.prepareBatch(100, null);
        var resultId = fresh(() -> sql.queryForObject("""
                SELECT BIN_TO_UUID(id) FROM attempt_automatic_result WHERE submission_id=UUID_TO_BIN(?)
                """, (row, index) -> UUID.fromString(row.getString(1)), submission.toString()));
        assertThatThrownBy(() -> worker.register(submission, resultId, uuid(laterRelease, "id")))
                .isInstanceOfSatisfying(uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException.class, failure ->
                        assertThat(failure.reason()).isEqualTo(uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException.Reason.UNSUPPORTED));
        var registered = fresh(() -> sql.queryForObject("""
                SELECT LOWER(BIN_TO_UUID(configuration_id)) FROM attempt_scheduled_release WHERE submission_id=UUID_TO_BIN(?)
                """, String.class, submission.toString()));
        assertThat(registered).isEqualTo(release.path("id").asText());
        var expiry = beans.getBean(uk.gegc.quizmaker.features.attempt.application.AttemptExpiryService.class);
        try {
            CLOCK.at(close.minus(1, ChronoUnit.MICROS));
            assertThat(expiry.expire(peerAttempt).outcome())
                    .isEqualTo(uk.gegc.quizmaker.features.attempt.application.AttemptExpiryService.Outcome.NOT_DUE);
            worker.runFormalExamBatch(100, null);
            assertThat(releasedAttemptIds(attempt, peerAttempt)).isEmpty();
            assertThat(body(request(learner, get(path), null), 200).has("result")).isFalse();
            CLOCK.at(close);
            assertThat(expiry.expire(peerAttempt).outcome())
                    .isEqualTo(uk.gegc.quizmaker.features.attempt.application.AttemptExpiryService.Outcome.EXPIRED);
            assertThat(expiry.expire(attempt).outcome())
                    .isEqualTo(uk.gegc.quizmaker.features.attempt.application.AttemptExpiryService.Outcome.ALREADY_TERMINAL);
            results.prepareBatch(100, null);
            worker.runFormalExamBatch(100, null);
            assertThat(worker.execute(submission).outcome())
                    .isEqualTo(uk.gegc.quizmaker.features.result.application.ScheduledResultReleaseService.Outcome.REPLAYED);
            var visible = body(request(learner, get(path), null), 200).path("result");
            assertThat(visible.at("/totalScore/earned").asLong()).isEqualTo(14);
            assertThat(visible.at("/totalScore/possible").asLong()).isEqualTo(20);
            assertThat(visible.at("/totalScore/basisPoints").asInt()).isEqualTo(7000);
            assertThat(visible.path("passed").booleanValue()).isTrue();
            assertThat(visible.fieldNames()).toIterable().containsExactlyInAnyOrder("releaseVersion", "releasedAt", "totalScore", "passed");
            var expired = body(request(peer, get("/api/v2/attempts/" + peerAttempt), null), 200).path("result");
            assertThat(expired.at("/totalScore/earned").asLong()).isZero();
            assertThat(expired.at("/totalScore/possible").asLong()).isEqualTo(20);
            assertThat(expired.path("passed").isBoolean()).isTrue();
            assertThat(expired.path("passed").booleanValue()).isFalse();
            assertThat(releasedAttemptIds(attempt, peerAttempt))
                    .containsExactlyInAnyOrder(attempt.toString(), peerAttempt.toString());
            expect(request(outsider, get(path), null), 404);
            expect(request(learner, get(path + "/answer-key"), null), 409);
        } finally {
            CLOCK.at(null);
        }
    }

    @Test
    void accommodationD38RetainsTheWinningGrantThroughRevocationSubmissionAndScheduledRelease() throws Exception {
        var teacher = accommodationManager();
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var peer = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var draft = d38Draft(teacher);
        var revision = installGoldenExamBank(teacher, draft, ACCOMMODATED_REVISION, 2000);
        var now = CLOCK.instant().truncatedTo(ChronoUnit.SECONDS);
        CLOCK.at(now);
        var close = now.plusSeconds(3600);
        var release = body(request(teacher, post(API + "/" + draft.id() + "/revisions/" + revision
                + "/release-configurations"), formalSchedule(close)), 200);
        // Keep a spare seat so capacity cannot mask either personal admission rule.
        var exam = publishFormalExam(teacher, List.of(learner, peer), revision, close, uuid(release, "id"), null, null, 3);
        grantTime(teacher, exam, learner, "EXTRA_TIME_25", close);
        var winner = grantTime(teacher, exam, learner, "EXTRA_TIME_50", close);
        var key = UUID.randomUUID();
        var before = formalStartCounts(exam, learner);
        JsonNode offer;
        try (var responses = new DiagnosticCapture("org.springframework.web.servlet.mvc.method.annotation.HttpEntityMethodProcessor",
                Level.TRACE)) {
            offer = previewTime(learner, exam, key, 2700);
            assertThat(responses.text()).contains("FormalExamTimingOffer[redacted]");
            assertThat(responses.text().contains(offer.required("offerReference").asText())).isFalse();
        }
        assertThat(offer.at("/timing/availableSeconds").asInt()).isEqualTo(2700);
        assertThat(offer.at("/timing/cappedByClose").booleanValue()).isFalse();
        // A second tab may still hold an unconfirmed offer when the first tab finishes.
        var otherKey = UUID.randomUUID();
        var otherOffer = previewTime(learner, exam, otherKey, 2700);
        assertNoExamAdmission(exam, learner, before);
        var accepted = acceptTime(exam, offer);
        var applied = accommodationCount("applied");
        var started = startWithTime(learner, exam, key, accepted);
        assertThat(accommodationCount("applied")).isEqualTo(applied + 1);
        var attempt = uuid(started.path("start"), "attemptId");
        var path = "/api/v2/attempts/" + attempt;
        var captured = started.path("timing");
        assertThat(captured).isEqualTo(offer.path("timing"));
        assertThat(uuid(started.path("start"), "quizRevisionId")).isEqualTo(revision);
        assertThat(formalSelection(uuid(started.path("start"), "formId"))).containsExactlyElementsOf(
                java.util.stream.IntStream.of(2000, 2003, 2004, 2005, 2006, 2013, 2014, 2015, 2017, 2018,
                        2021, 2023, 2024, 2025, 2029, 2030, 2032, 2035, 2038, 2039)
                        .mapToObj(i -> new UUID(0, i).toString()).toList());
        var peerKey = UUID.randomUUID();
        var ordinary = accommodationCount("ordinary");
        var peerStart = startWithTime(peer, exam, peerKey, acceptTime(exam, previewTime(peer, exam, peerKey, 1800)));
        var peerId = uuid(peerStart.path("start"), "attemptId");
        assertThat(accommodationCount("ordinary")).isEqualTo(ordinary + 1);
        assertThat(body(request(peer, get("/api/v2/attempts/" + peerId), null), 200)
                .path("timingDetails").has("accommodation")).isFalse();
        assertThat(seats(exam)).isEqualTo(2);

        captureGrantSnapshot(exam);
        CLOCK.at(now.plusSeconds(60));
        revokeTime(teacher, exam, winner);
        var replayed = accommodationCount("replayed");
        var retry = startWithTime(learner, exam, key, accepted);
        assertThat(accommodationCount("replayed")).isEqualTo(replayed + 1);
        assertThat(retry.at("/start/replayed").booleanValue()).isTrue();
        assertThat(uuid(retry.path("start"), "attemptId")).isEqualTo(attempt);
        assertThat(retry.path("timing")).isEqualTo(captured);
        assertThat(formalLearnerBindings(exam, learner)).isOne();
        assertThat(body(command(learner, exam.startPath(), UUID.randomUUID(), exam.launch()), 409)
                .path("code").asText()).isEqualTo("START_ACTIVE_ATTEMPT");
        var resume = body(request(learner, get(path), null), 200);
        assertThat(resume.at("/timingDetails/accommodation")).isEqualTo(captured);
        assertThat(resume.at("/timingDetails/effectiveDeadline").asText()).isEqualTo(now.plusSeconds(2700).toString());
        assertThat(resume.toString()).doesNotContain(winner.toString(), "EXTRA_TIME", "APPROVED_ADJUSTMENT", "grantId");
        expect(request(peer, get(path), null), 404);
        assertThat(metrics.getMeters()).filteredOn(meter -> meter.getId().getName().contains("accommodation"))
                .isNotEmpty().allSatisfy(meter -> {
                    var labels = meter.getId().getTags().toString();
                    assertThat(labels).doesNotContain(learner.id().toString(), peer.id().toString(), attempt.toString(),
                            winner.toString(), "EXTRA_TIME", "APPROVED_ADJUSTMENT", "NO_LONGER_APPLICABLE");
                });
        assertThat(fresh(() -> sql.queryForList("""
                SELECT CONCAT(BIN_TO_UUID(attempt_id), ':', BIN_TO_UUID(grant_id), ':', grant_version, ':', overlay_version)
                FROM attempt_accommodation_grant WHERE assignment_id=UUID_TO_BIN(?)
                """, String.class, exam.assignment().toString()))).containsExactly(attempt + ":" + winner + ":1:1");
        var timings = beans.getBean(AttemptTimingRepository.class);
        var extended = fresh(() -> timings.read(attempt).orElseThrow());
        var standard = fresh(() -> timings.read(peerId).orElseThrow());
        assertThat(extended.effectiveDeadline()).isEqualTo(now.plusSeconds(2700));
        assertThat(standard.effectiveDeadline()).isEqualTo(now.plusSeconds(1800));
        var snapshots = beans.getBean(PolicySnapshotService.class);
        var grantedPolicy = snapshots.readCurrent(teacher.id(), extended.policySnapshotId()).resolution().policy();
        var ordinaryPolicy = snapshots.readCurrent(teacher.id(), standard.policySnapshotId()).resolution().policy();
        assertThat(grantedPolicy.timing()).isEqualTo(extended.policy());
        assertThat(grantedPolicy).usingRecursiveComparison().ignoringFields("timing").isEqualTo(ordinaryPolicy);
        var operator = checkAccommodationViews(exam, teacher, learner, winner, attempt, captured);

        // Only the peer is due at the ordinary deadline. The accommodated learner can still finish all 20 items.
        CLOCK.at(now.plusSeconds(1800));
        var expiry = beans.getBean(AttemptExpiryService.class);
        assertThat(expiry.expire(peerId).outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
        assertThat(expiry.expire(attempt).outcome()).isEqualTo(AttemptExpiryService.Outcome.NOT_DUE);
        var submission = completeD38(learner, path);
        var afterSubmission = formalStartCounts(exam, learner);
        assertThat(afterSubmission).containsEntry("receipts", 1L).containsEntry("bindings", 2L);
        assertThat(body(command(learner, exam.startPath(), UUID.randomUUID(), exam.launch()), 409)
                .path("code").asText()).isEqualTo("START_LIMIT_EXHAUSTED");
        assertThat(body(command(learner, exam.startPath() + "/accommodation/start", otherKey,
                acceptTime(exam, otherOffer)), 409).path("code").asText()).isEqualTo("START_LIMIT_EXHAUSTED");
        assertThat(formalStartCounts(exam, learner)).isEqualTo(afterSubmission);
        assertThat(formalLearnerBindings(exam, learner)).isOne();
        assertThat(seats(exam)).isEqualTo(2);

        beans.getBean(FormalExamResultWork.class).prepareBatch(100, null);
        var worker = beans.getBean(ScheduledResultReleaseService.class);
        CLOCK.at(close.minus(1, ChronoUnit.MICROS));
        worker.runFormalExamBatch(100, null);
        assertThat(releasedAttemptIds(attempt, peerId)).isEmpty();
        assertThat(body(request(learner, get(path), null), 200).has("result")).isFalse();
        CLOCK.at(close);
        worker.runFormalExamBatch(100, null);
        assertThat(worker.execute(submission).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.REPLAYED);
        var visible = body(request(learner, get(path), null), 200).path("result");
        assertThat(visible.fieldNames()).toIterable().containsExactlyInAnyOrder("releaseVersion", "releasedAt", "totalScore", "passed");
        assertThat(visible.at("/totalScore/earned").asInt()).isEqualTo(14);
        assertThat(visible.at("/totalScore/possible").asInt()).isEqualTo(20);
        assertThat(visible.path("passed").booleanValue()).isTrue();
        assertThat(releasedAttemptIds(attempt, peerId)).containsExactlyInAnyOrder(attempt.toString(), peerId.toString());
        expect(request(learner, get(path + "/answer-key"), null), 409);

        verifyGrantRecovery(exam, winner, teacher, learner, operator, path, visible, key, accepted);
    }

    private void captureGrantSnapshot(FormalExam exam) {
        var archive = CATALOG + "_a31";
        admin().execute("DROP DATABASE IF EXISTS " + archive);
        admin().execute("CREATE DATABASE " + archive);
        for (var table : List.of("assignment_accommodation_grant_versions", "attempt_accommodation_grant",
                "attempt_assignment_start_binding")) {
            sql.execute("CREATE TABLE " + archive + "." + table + " LIKE " + table);
            sql.update("INSERT INTO " + archive + "." + table + " SELECT * FROM " + table
                    + " WHERE assignment_id=UUID_TO_BIN(?)", exam.assignment().toString());
        }
    }

    private JdbcTemplate archiveCommittedGrants(FormalExam exam) {
        var outside = new JdbcTemplate(new DriverManagerDataSource(server() + CATALOG + "_a31" + OPTIONS, ADMIN_USER, ADMIN_PASSWORD));
        for (var table : List.of("accommodation_retirement", "assignment_accommodation_grant_versions", "attempt_accommodation_grant")) {
            var destination = table.equals("accommodation_retirement") ? table : "retained_" + table;
            outside.execute("CREATE TABLE " + destination + " LIKE " + CATALOG + "." + table);
            outside.update("INSERT INTO " + destination + " SELECT * FROM " + CATALOG + "." + table
                    + " WHERE assignment_id=UUID_TO_BIN(?)", exam.assignment().toString());
        }
        return outside;
    }

    private void restoreGrantSnapshot(FormalExam exam, JdbcTemplate archive, long changes) {
        tx.executeWithoutResult(status -> {
            sql.update("DELETE FROM accommodation_retirement WHERE assignment_id=UUID_TO_BIN(?)", exam.assignment().toString());
            for (var table : List.of("attempt_accommodation_grant", "assignment_accommodation_grant_versions")) {
                sql.update("DELETE FROM " + table + " WHERE assignment_id=UUID_TO_BIN(?)", exam.assignment().toString());
                sql.update("INSERT INTO " + table + " SELECT * FROM " + CATALOG + "_a31." + table);
            }
        });
        installation.reset();
        installation.archive = archive;
        installation.window = new Window(installation.scope(exam.assignment()), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), changes);
    }

    private void verifyGrantRecovery(FormalExam exam, UUID winner, Persona teacher, Persona learner, Persona operator,
                                     String path, JsonNode visible, UUID key, JsonNode accepted) throws Exception {
        var scope = installation.scope(exam.assignment());
        var publication = uuid(exam.launch(), "publicationId");
        var detail = accommodationPath(exam) + "/" + winner;
        var support = path + "/accommodation";
        var cutoff = exam.close().plus(90, ChronoUnit.DAYS);
        CLOCK.at(cutoff);
        var candidates = retention.preview(scope, publication, null, 10).eligible();
        assertThat(candidates).hasSize(2);
        var linked = candidates.stream().filter(row -> row.grantId().equals(winner)).findFirst().orElseThrow();
        assertThat(linked.links()).isOne();
        assertThat(linked.version()).isEqualTo(2);
        // A stale reference invalidates the preview, even when the version and link count are unchanged.
        String previous = sql.queryForObject("SELECT overlay_hash FROM attempt_accommodation_grant WHERE grant_id=UUID_TO_BIN(?)",
                String.class, winner.toString());
        sql.update("UPDATE attempt_accommodation_grant SET overlay_hash=REPEAT('0',64) WHERE grant_id=UUID_TO_BIN(?)", winner.toString());
        assertThat(retention.remove(new AccommodationRetentionService.Command(UUID.randomUUID(), scope, linked)).outcome())
                .isEqualTo(AccommodationRetentionService.Outcome.PENDING);
        sql.update("UPDATE attempt_accommodation_grant SET overlay_hash=? WHERE grant_id=UUID_TO_BIN(?)", previous, winner.toString());
        for (var target : candidates) {
            var removal = new AccommodationRetentionService.Command(UUID.randomUUID(), scope, target);
            var result = retention.remove(removal);
            assertThat(result.removedAt()).isEqualTo(cutoff);
            assertThat(result.backupDeadline()).isEqualTo(cutoff.plus(30, ChronoUnit.DAYS));
            assertThat(result.backup()).isEqualTo(AccommodationRetentionService.Backup.PENDING);
        }
        assertThat(fresh(() -> accommodationVersions(exam))).isZero();
        CLOCK.at(exam.close());
        expect(request(teacher, get(detail), null), 404);
        expect(request(operator, get(support), null), 503);
        assertThat(body(request(learner, get(path), null), 200).path("result")).isEqualTo(visible);

        // Archive only committed facts on a separate connection. Restore the older, still-active grant.
        restoreGrantSnapshot(exam, archiveCommittedGrants(exam), 2);
        assertThat(fresh(() -> accommodationVersions(exam))).isEqualTo(2);
        installation.unavailable = true;
        expect(request(teacher, get(detail), null), 503);
        var restoreId = installation.window.restoreId();
        installation.unavailable = false;
        expect(request(teacher, get(accommodationPath(exam)), null), 503);
        expect(request(operator, get(support), null), 503);
        expect(command(teacher, detail + "/revoke", UUID.randomUUID(), accommodationRevoke(1)), 503);
        expect(command(learner, exam.startPath() + "/accommodation/start", key, accepted), 503);
        var recovered = beans.createBean(AccommodationRetentionServiceImpl.class);
        CLOCK.at(cutoff.plus(7, ChronoUnit.DAYS));
        assertThat(recovered.replay(scope, restoreId, 1).outcome()).isEqualTo(AccommodationRetentionService.Outcome.CONFLICT);
        var failed = new java.util.concurrent.atomic.AtomicBoolean();
        var firstChange = installation.entry(installation.window, 1).change();
        doAnswer(invocation -> {
            var evidence = invocation.callRealMethod();
            assertThat(retirementCount(exam)).isOne();
            if (failed.compareAndSet(false, true)) throw new IllegalStateException("Reached replay write");
            return evidence;
        }).when(executionAudit).record(argThat(fact -> fact != null && firstChange.command().id().equals(fact.correlationId())));
        assertThatThrownBy(() -> recovered.replay(scope, restoreId, 0)).isInstanceOf(AssignmentPublicationException.class);
        assertThat(failed).isTrue();
        assertThat(fresh(() -> accommodationVersions(exam))).isEqualTo(2);
        assertThat(fresh(() -> retirementCount(exam))).isZero();
        for (int i = 0; i < 2; i++) {
            var replay = recovered.replay(scope, restoreId, i);
            assertThat(replay.position()).isEqualTo(i + 1);
            assertThat(replay.complete()).isFalse();
            assertThat(replay.original().removedAt()).isEqualTo(cutoff);
            assertThat(replay.original().backupDeadline()).isEqualTo(cutoff.plus(30, ChronoUnit.DAYS));
            assertThat(recovered.replay(scope, restoreId, i)).isEqualTo(replay);
        }
        assertThat(recovered.replay(scope, restoreId, 2).complete()).isFalse();
        CLOCK.at(exam.close());
        expect(request(teacher, get(detail), null), 503);
        installation.complete = true;
        assertThat(recovered.replay(scope, restoreId, 2).complete()).isTrue();
        assertThat(retention.replay(scope, restoreId, 2).complete()).isTrue();
        expect(request(teacher, get(detail), null), 404);
        assertThat(body(request(teacher, get(accommodationPath(exam)), null), 200).path("items")).isEmpty();
        var retained = body(request(learner, get(path), null), 200);
        assertThat(retained.path("result")).isEqualTo(visible);
        assertThat(retained.at("/timingDetails/accommodation/nominalSeconds").asLong()).isEqualTo(2700);
        assertThat(fresh(() -> accommodationVersions(exam))).isZero();
        assertThat(readAudit(teacher, winner, "READ_ACCOMMODATION", "ACCESSED")).isOne();
        // A successful checkpoint does not open another restore of the same database.
        installation.window = new Window(scope, restoreId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 2);
        expect(request(teacher, get(accommodationPath(exam)), null), 503);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void accommodationD38RequiresFreshConsentAfterRevocationOrExactExpiry(boolean revoked) throws Exception {
        var teacher = accommodationManager();
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var declined = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = limitedExam(teacher, learner, declined);
        var boundary = exam.close().minusSeconds(3600);
        CLOCK.at(boundary.minusSeconds(1));
        var grant = grantTime(teacher, exam, learner, "EXTRA_TIME_50", boundary);
        var discarded = grantTime(teacher, exam, declined, "EXTRA_TIME_50", boundary);
        var key = UUID.randomUUID();
        var otherKey = UUID.randomUUID();
        var before = formalStartCounts(exam, learner);
        var otherBefore = formalStartCounts(exam, declined);
        var offer = previewTime(learner, exam, key, 2700);
        var other = previewTime(declined, exam, otherKey, 2700);
        if (revoked) {
            revokeTime(teacher, exam, grant);
            revokeTime(teacher, exam, discarded);
        } else {
            CLOCK.at(boundary);
        }
        revisedTime(declined, exam, otherKey, other, 1800);
        assertThat(previewTime(declined, exam, UUID.randomUUID(), 1800).path("previousIncreaseEnded").booleanValue()).isTrue();
        assertNoExamAdmission(exam, declined, otherBefore);
        var revised = revisedTime(learner, exam, key, offer, 1800);
        assertNoExamAdmission(exam, learner, before);
        var accepted = acceptTime(exam, revised);
        var started = startWithTime(learner, exam, key, accepted);
        assertThat(started.path("timing")).isEqualTo(revised.path("timing"));
        assertThat(started.at("/start/replayed").booleanValue()).isFalse();
        var replay = startWithTime(learner, exam, key, accepted);
        assertThat(replay.at("/start/attemptId")).isEqualTo(started.at("/start/attemptId"));
        assertThat(replay.at("/start/replayed").booleanValue()).isTrue();
        expect(command(learner, exam.startPath() + "/accommodation/start", key, acceptTime(exam, offer)), 409);
        assertThat(formalStartCounts(exam, learner)).containsEntry("receipts", 1L).containsEntry("bindings", 1L)
                .containsEntry("forms", 1L);
        assertThat(seats(exam)).isOne();
        assertThat(formalLearnerBindings(exam, declined)).isZero();
    }

    @Test
    void accommodationD38RechecksEveryOfferRosterAndCloseBeforeSpendingTheSeat() throws Exception {
        var teacher = accommodationManager();
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = limitedExam(teacher, learner);
        CLOCK.at(exam.close().minusSeconds(3600));
        var quarter = grantTime(teacher, exam, learner, "EXTRA_TIME_25", exam.close());
        var half = grantTime(teacher, exam, learner, "EXTRA_TIME_50", exam.close());
        var before = formalStartCounts(exam, learner);
        var key = UUID.randomUUID();
        var offer = previewTime(learner, exam, key, 2700);
        revokeTime(teacher, exam, half);
        var changed = revisedTime(learner, exam, key, offer, 2250);
        assertNoExamAdmission(exam, learner, before);
        revokeTime(teacher, exam, quarter);
        var ordinary = revisedTime(learner, exam, key, changed, 1800);
        var input = acceptTime(exam, ordinary);
        assertNoExamAdmission(exam, learner, before);

        var route = exam.startPath() + "/accommodation/start";
        var roster = "UPDATE fixture_scenario_assignment SET current_access=? WHERE assignment_id=UUID_TO_BIN(?)";
        assertThat(sql.update(roster, false, exam.assignment().toString())).isOne();
        var denied = accommodationCount("denied");
        var lostAccess = command(learner, route, key, input);
        assertThat(body(lostAccess, 404).path("code").asText()).isEqualTo("START_ACCESS_DENIED");
        assertThat(lostAccess.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(accommodationCount("denied")).isEqualTo(denied + 1);
        assertNoExamAdmission(exam, learner, before);
        assertThat(sql.update(roster, true, exam.assignment().toString())).isOne();
        previewTime(learner, exam, key, 1800);
        CLOCK.at(exam.close());
        var closed = command(learner, route, key, input);
        assertThat(body(closed, 409).path("code").asText()).isEqualTo("START_ENTRY_CLOSED");
        assertThat(closed.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertNoExamAdmission(exam, learner, before);
    }

    @Test
    void accommodationD38CapsActualSecondsAndExpiresExactlyAtTheOriginalClose() throws Exception {
        var teacher = accommodationManager();
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = limitedExam(teacher, learner);
        CLOCK.at(exam.close().minusSeconds(1500));
        var grant = grantTime(teacher, exam, learner, "EXTRA_TIME_50", exam.close());
        var key = UUID.randomUUID();
        var offer = previewTime(learner, exam, key, 2700);
        assertThat(offer.at("/timing/availableSeconds").decimalValue()).isEqualByComparingTo("1500");
        assertThat(offer.at("/timing/cappedByClose").booleanValue()).isTrue();
        CLOCK.at(CLOCK.instant().plusMillis(250));
        var capped = accommodationCount("capped");
        var started = startWithTime(learner, exam, key, acceptTime(exam, offer));
        assertThat(accommodationCount("capped")).isEqualTo(capped + 1);
        assertThat(started.at("/timing/deadline").asText()).isEqualTo(exam.close().toString());
        assertThat(started.at("/timing/availableSeconds").decimalValue()).isEqualByComparingTo("1499.75");
        var attempt = uuid(started.path("start"), "attemptId");
        revokeTime(teacher, exam, grant);
        var expiry = beans.getBean(AttemptExpiryService.class);
        CLOCK.at(exam.close().minus(1, ChronoUnit.MICROS));
        assertThat(expiry.expire(attempt).outcome()).isEqualTo(AttemptExpiryService.Outcome.NOT_DUE);
        CLOCK.at(exam.close());
        var expired = expiry.expire(attempt);
        assertThat(expired.outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
        var repeated = expiry.expire(attempt);
        assertThat(repeated.outcome()).isEqualTo(AttemptExpiryService.Outcome.REPLAYED);
        assertThat(repeated.acknowledgement()).isNotNull().isEqualTo(expired.acknowledgement());
        assertThat(seats(exam)).isOne();
    }

    private FormalExam limitedExam(Persona teacher, Persona... learners) throws Exception {
        var draft = draft(teacher, 40);
        var revision = uuid(publishBody(teacher, draft.id(), UUID.randomUUID(), 0, draft.questions()), "quizRevisionId");
        var close = CLOCK.instant().truncatedTo(ChronoUnit.SECONDS).plusSeconds(4200);
        var release = body(request(teacher, post(API + "/" + draft.id() + "/revisions/" + revision
                + "/release-configurations"), formalSchedule(close)), 200);
        return publishFormalExam(teacher, List.of(learners), revision, close, uuid(release, "id"), null, null, 1);
    }

    private JsonNode revisedTime(Persona learner, FormalExam exam, UUID key, JsonNode previous, int seconds) throws Exception {
        var prompts = accommodationCount("confirmation_required");
        var response = command(learner, exam.startPath() + "/accommodation/start", key, acceptTime(exam, previous));
        var outcome = body(response, 200);
        assertThat(accommodationCount("confirmation_required")).isEqualTo(prompts + 1);
        assertThat(response.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(outcome.fieldNames()).toIterable().containsExactlyInAnyOrder("status", "offer");
        assertThat(outcome.path("status").asText()).isEqualTo("CONFIRMATION_REQUIRED");
        var offer = outcome.path("offer");
        assertThat(offer.path("previousIncreaseEnded").booleanValue()).isTrue();
        assertThat(offer.path("offerReference")).isNotEqualTo(previous.path("offerReference"));
        assertThat(offer.at("/timing/nominalSeconds").asInt()).isEqualTo(seconds);
        return offer;
    }

    private Persona checkAccommodationViews(FormalExam exam, Persona teacher, Persona learner, UUID grant,
                                          UUID attempt, JsonNode captured) throws Exception {
        var detail = accommodationPath(exam) + "/" + grant;
        var support = "/api/v2/attempts/" + attempt + "/accommodation";
        var operator = persona();
        sql.execute("""
                CREATE TABLE IF NOT EXISTS fixture_accommodation_inspector (
                    actor_id BINARY(16) NOT NULL, assignment_id BINARY(16) NOT NULL, publication_id BINARY(16) NOT NULL,
                    learner_id BINARY(16) NOT NULL, attempt_id BINARY(16) NOT NULL, organization_id BINARY(16),
                    PRIMARY KEY (actor_id, attempt_id)) ENGINE=InnoDB
                """);
        sql.update("""
                INSERT INTO fixture_accommodation_inspector VALUES
                (UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(UUID()))
                """, operator.id().toString(), exam.assignment().toString(), exam.launch().path("publicationId").asText(),
                learner.id().toString(), attempt.toString());
        var manager = body(request(teacher, get(detail), null), 200);
        assertThat(manager.path("state").asText()).isEqualTo("REVOKED");
        assertThat(manager.path("version").asLong()).isEqualTo(2);
        assertThat(manager.toString()).doesNotContain("reason", "NO_LONGER_APPLICABLE");
        assertThat(readAudit(teacher, grant, "READ_ACCOMMODATION", "ACCESSED")).isOne();
        expect(request(learner, get(detail), null), 404);
        expect(request(null, get(support), null), 401);
        expect(request(teacher, get(support), null), 404);
        expect(request(operator, get(support), null), 404);
        assertThat(sql.update("UPDATE fixture_accommodation_inspector SET organization_id=NULL WHERE attempt_id=UUID_TO_BIN(?)",
                attempt.toString())).isOne();
        var inspection = request(operator, get(support), null);
        var view = body(inspection, 200);
        assertThat(inspection.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(view).isEqualTo(json.createObjectNode().put("version", 1).put("source", "ACCOMMODATION")
                .put("nominalSeconds", 2700).put("effectiveDeadline", captured.path("deadline").asText()).put("overlayVersion", 1));
        expect(request(operator, get(detail), null), 404);
        assertThat(fresh(() -> sql.queryForList("""
                SELECT f.outcome FROM execution_audit_fact f JOIN execution_audit_delivery d USING (fact_id)
                WHERE f.resource_id=UUID_TO_BIN(?) AND f.operation='PROTECTED_INVESTIGATION' AND f.purpose='OPERATIONS'
                  AND f.actor_id=UUID_TO_BIN(?) AND f.installation_id=UUID_TO_BIN(?)
                """, String.class, attempt.toString(), operator.id().toString(), SCENARIO_INSTALLATION.toString())))
                .containsExactlyInAnyOrder("DENIED", "ACCESSED");
        return operator;
    }

    private UUID grantTime(Persona teacher, FormalExam exam, Persona learner, String code, Instant expires) throws Exception {
        var input = accommodationGrant(exam, learner).put("code", code).put("expiresAt", expires.toString());
        return uuid(body(command(teacher, accommodationPath(exam), UUID.randomUUID(), input), 200), "grantId");
    }

    private void revokeTime(Persona teacher, FormalExam exam, UUID grant) throws Exception {
        var path = accommodationPath(exam) + "/" + grant + "/revoke";
        assertThat(body(command(teacher, path, UUID.randomUUID(), accommodationRevoke(1)), 200)
                .path("state").asText()).isEqualTo("REVOKED");
    }

    private JsonNode previewTime(Persona learner, FormalExam exam, UUID key, int seconds) throws Exception {
        var result = command(learner, exam.startPath() + "/accommodation/preview", key, exam.launch());
        var offer = body(result, 200);
        assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(offer.at("/timing/nominalSeconds").asInt()).isEqualTo(seconds);
        return offer;
    }

    private ObjectNode acceptTime(FormalExam exam, JsonNode offer) {
        return exam.launch().deepCopy().put("offerReference", offer.required("offerReference").asText());
    }

    private JsonNode startWithTime(Persona learner, FormalExam exam, UUID key, ObjectNode input) throws Exception {
        var response = command(learner, exam.startPath() + "/accommodation/start", key, input);
        var outcome = body(response, 200);
        assertThat(response.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(outcome.path("status").asText()).isEqualTo("STARTED");
        return outcome;
    }

    private int seats(FormalExam exam) {
        return fresh(() -> sql.queryForObject("SELECT COUNT(*) FROM assignment_capacity_seat WHERE assignment_id=UUID_TO_BIN(?)",
                Integer.class, exam.assignment().toString()));
    }

    private void assertNoExamAdmission(FormalExam exam, Persona learner, Map<String, Long> before) {
        // A serialization guard may exist even when no attempt has consumed the allowance.
        var after = formalStartCounts(exam, learner);
        for (var fact : List.of("bindings", "receipts", "forms", "timings", "expiry")) {
            assertThat(after).containsEntry(fact, before.get(fact));
        }
        assertThat(seats(exam)).isZero();
    }

    private double accommodationCount(String outcome) {
        var counter = metrics.find("quizmaker.attempt.accommodation.start").tag("outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    private UUID completeD38(Persona learner, String path) throws Exception {
        String first = null;
        var delivered = new java.util.EnumMap<QuestionType, Integer>(QuestionType.class);
        for (int position = 0; position < 20; position++) {
            var form = body(request(learner, get(path + "/form"), null), 200);
            assertThat(form.path("items")).hasSize(1);
            var item = form.path("items").get(0);
            String itemId = item.path("id").asText();
            long navigationVersion = form.at("/navigation/version").asLong();
            long stateVersion = form.path("stateVersion").asLong();
            var next = json.createObjectNode().put("expectedStateVersion", stateVersion)
                    .put("expectedNavigationVersion", navigationVersion);
            if (position == 0) {
                first = itemId;
                expect(command(learner, path + "/navigation/next", UUID.randomUUID(), next), 409);
                assertThat(body(request(learner, get(path + "/form"), null), 200)).isEqualTo(form);
            }
            if (position == 1) {
                var back = next.deepCopy().put("formItemId", first);
                assertThat(body(command(learner, path + "/navigation", UUID.randomUUID(), back), 404)
                        .path("code").asText()).isEqualTo("NAVIGATION_NOT_FOUND");
                assertThat(body(request(learner, get(path + "/form"), null), 200)).isEqualTo(form);
            }
            var type = QuestionType.valueOf(item.path("type").asText());
            delivered.merge(type, 1, Integer::sum);
            var answer = json.createObjectNode().put("formItemId", itemId).put("expectedStateVersion", stateVersion);
            answer.set("response", formalAnswer(type, item.path("content"), position < 14));
            var accepted = body(command(learner, path + "/responses", UUID.randomUUID(), answer), 200);
            assertThat(accepted.has("feedback")).isFalse();
            if (position < 19) {
                next.put("expectedStateVersion", accepted.path("stateVersion").asLong());
                UUID move = UUID.randomUUID();
                var advanced = body(command(learner, path + "/navigation/next", move, next), 200);
                if (position == 0) {
                    assertThat(body(command(learner, path + "/navigation/next", move, next), 200))
                            .isEqualTo(((ObjectNode) advanced).deepCopy().put("replayed", true));
                    assertThat(body(request(learner, get(path + "/form"), null), 200).at("/items/0/id").asText())
                            .isEqualTo(advanced.path("formItemId").asText());
                }
            }
        }
        assertThat(delivered).containsExactlyInAnyOrderEntriesOf(Map.of(QuestionType.MCQ_SINGLE, 8,
                QuestionType.MCQ_MULTI, 4, QuestionType.TRUE_FALSE, 4, QuestionType.FILL_GAP, 2, QuestionType.ORDERING, 2));
        var finalView = body(request(learner, get(path), null), 200);
        var submissionBody = json.createObjectNode().put("expectedStateVersion", finalView.path("stateVersion").asLong())
                .put("completionConfirmed", true);
        var submitKey = UUID.randomUUID();
        var submitted = body(command(learner, path + "/submit", submitKey, submissionBody), 200);
        var submission = uuid(submitted, "submissionId");
        assertThat(uuid(body(command(learner, path + "/submit", submitKey, submissionBody), 200), "submissionId"))
                .isEqualTo(submission);
        return submission;
    }

    private List<String> releasedAttemptIds(UUID attempt, UUID peerAttempt) {
        return fresh(() -> sql.queryForList("""
                SELECT BIN_TO_UUID(s.attempt_id) FROM attempt_result_release p
                JOIN attempt_automatic_result r ON r.id=p.result_id
                JOIN attempt_submission s ON s.id=r.submission_id
                WHERE s.attempt_id IN (UUID_TO_BIN(?),UUID_TO_BIN(?))
                """, String.class, attempt.toString(), peerAttempt.toString()));
    }

    @Test
    void formalDeadlineExtensionKeepsOriginalTimingAndDefersAlreadyQueuedResults() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH", "ASSIGNMENT_EXTEND_DEADLINE");
        var anna = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var boris = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var early = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var late = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var outsider = persona("ASSIGNMENT_EXTEND_DEADLINE");
        var exam = publishFormalExam(teacher, List.of(anna, boris, early, late), 0);
        var close = exam.close();
        var newClose = close.plusSeconds(1800);
        var expiry = beans.getBean(AttemptExpiryService.class);
        var worker = beans.getBean(ScheduledResultReleaseService.class);
        var route = "/api/v1/assignments/" + exam.assignment() + "/deadline-extensions";
        try {
            CLOCK.at(close.minusSeconds(3000));
            var earlyAttempt = startFormal(early, exam);
            CLOCK.at(close.minusSeconds(900));
            var earlyOutcome = expiry.expire(earlyAttempt);
            assertThat(earlyOutcome.outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
            var submission = earlyOutcome.acknowledgement().resultId();
            beans.getBean(FormalExamResultWork.class).prepareBatch(100, null);
            var annaAttempt = startFormal(anna, exam);
            var borisAttempt = startFormal(boris, exam);

            CLOCK.at(close.minusSeconds(300));
            var defaultCommand = json.createObjectNode().put("expectedVersion", exam.version())
                    .put("newClosesAt", close.plusSeconds(1200).toString()).put("reason", "Network interruption");
            expect(command(null, route, UUID.randomUUID(), defaultCommand), 401);
            expect(command(outsider, route, UUID.randomUUID(), defaultCommand), 404);
            expect(command(teacher, route, UUID.randomUUID(), defaultCommand.deepCopy()
                    .put("expectedVersion", exam.version() + 0.5)), 400);
            var firstKey = UUID.randomUUID();
            var reached = new java.util.concurrent.atomic.AtomicBoolean();
            doAnswer(invocation -> {
                assertThat(sql.queryForObject("""
                        SELECT COUNT(*) FROM formal_exam_deadline_commands WHERE command_id=UUID_TO_BIN(?)
                        """, Long.class, firstKey.toString())).isOne();
                reached.set(true);
                throw new ExecutionAuditException(ExecutionAuditException.Reason.UNAVAILABLE);
            }).when(executionAudit).record(argThat(fact -> fact != null && firstKey.equals(fact.correlationId())));
            expect(command(teacher, route, firstKey, defaultCommand), 503);
            assertThat(reached).isTrue();
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM formal_exam_deadline_commands WHERE command_id=UUID_TO_BIN(?)
                    """, Long.class, firstKey.toString()))).isZero();
            doCallRealMethod().when(executionAudit).record(argThat(fact -> fact != null && firstKey.equals(fact.correlationId())));
            var first = body(command(teacher, route, firstKey, defaultCommand), 200);
            assertThat(attemptDeadline(anna, annaAttempt)).isEqualTo(close);
            var key = UUID.randomUUID();
            var include = defaultCommand.deepCopy().put("expectedVersion", first.path("version").asLong())
                    .put("newClosesAt", newClose.toString()).put("includeActiveAttempts", true);
            var changed = body(command(teacher, route, key, include), 200);
            assertThat(changed.path("examClosesAt").asText()).isEqualTo(newClose.toString());
            assertThat(body(command(teacher, route, key, include), 200)).isEqualTo(changed);
            expect(command(teacher, route, key, include.deepCopy().put("reason", "Different reason")), 409);
            expect(command(teacher, route, UUID.randomUUID(), include), 409);
            assertThat(attemptDeadline(anna, annaAttempt)).isEqualTo(close.plusSeconds(900));
            assertThat(attemptDeadline(boris, borisAttempt)).isEqualTo(close.plusSeconds(900));
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT effective_deadline FROM attempt_timing WHERE attempt_id=UUID_TO_BIN(?)
                    """, LocalDateTime.class, annaAttempt.toString())).toInstant(ZoneOffset.UTC)).isEqualTo(close);
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM formal_exam_attempt_deadlines d JOIN formal_exam_deadline_commands c ON c.id=d.decision_id
                    WHERE c.assignment_id=UUID_TO_BIN(?)
                    """, Long.class, exam.assignment().toString()))).isEqualTo(2);

            CLOCK.at(close.plusSeconds(600));
            assertThat(expiry.expire(annaAttempt).outcome()).isEqualTo(AttemptExpiryService.Outcome.NOT_DUE);
            assertThat(worker.execute(submission).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.NOT_DUE);
            assertThat(body(request(early, get("/api/v2/attempts/" + earlyAttempt), null), 200).has("result")).isFalse();
            assertThat(attemptDeadline(late, startFormal(late, exam))).isEqualTo(newClose);
            CLOCK.at(close.plusSeconds(900));
            assertThat(expiry.expire(annaAttempt).outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
            assertThat(expiry.expire(annaAttempt).outcome()).isEqualTo(AttemptExpiryService.Outcome.REPLAYED);

            CLOCK.at(newClose);
            expect(command(teacher, route, UUID.randomUUID(), include.deepCopy()
                    .put("expectedVersion", changed.path("version").asLong()).put("newClosesAt", newClose.plusSeconds(60).toString())), 422);
            assertThat(body(command(teacher, route, key, include), 200)).isEqualTo(changed);
            assertThat(worker.execute(submission).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
            assertThat(body(request(early, get("/api/v2/attempts/" + earlyAttempt), null), 200).path("result").has("totalScore")).isTrue();
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM execution_audit_fact
                    WHERE resource_id=UUID_TO_BIN(?) AND operation='EXTEND_ASSIGNMENT_DEADLINE'
                    """, Long.class, exam.assignment().toString()))).isEqualTo(2);
        } finally {
            CLOCK.at(null);
        }
    }

    @Test
    void formalPersonalDeadlineExtensionHasSeparateAuthorityAndKeepsTheExamCap() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH", "ATTEMPT_EXTEND_TIME");
        var anna = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var boris = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(teacher, List.of(anna, boris), 3600);
        var close = exam.close();
        try {
            CLOCK.at(close.minusSeconds(2400));
            var attempt = startFormal(anna, exam);
            var peer = startFormal(boris, exam);
            var root = "/api/v1/assignments/" + exam.assignment();
            var individual = json.createObjectNode().put("expectedVersion", exam.version()).put("reason", "Interrupted workstation")
                    .put("newPersonalDeadline", close.plusSeconds(1200).toString());
            expect(command(teacher, root + "/deadline-extensions", UUID.randomUUID(), json.createObjectNode()
                    .put("expectedVersion", exam.version()).put("newClosesAt", close.plusSeconds(1200).toString())
                    .put("reason", "Classroom closure")), 403);
            var changed = body(command(teacher, root + "/attempts/" + attempt + "/time-extensions",
                    UUID.randomUUID(), individual), 200);
            assertThat(changed.path("attemptDeadline").asText()).isEqualTo(close.toString());
            assertThat(changed.path("earliestReleaseAt").asText()).isEqualTo(close.plusSeconds(3600).toString());
            assertThat(attemptDeadline(anna, attempt)).isEqualTo(close);
            assertThat(attemptDeadline(boris, peer)).isEqualTo(close.minusSeconds(600));
            CLOCK.at(close.minusSeconds(600));
            var expiry = beans.getBean(AttemptExpiryService.class);
            var terminal = expiry.expire(peer);
            assertThat(terminal.outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
            expect(command(teacher, root + "/attempts/" + peer + "/time-extensions", UUID.randomUUID(),
                    individual.deepCopy().put("expectedVersion", changed.path("version").asLong())), 422);
            assertThat(expiry.expire(peer).acknowledgement()).isEqualTo(terminal.acknowledgement());

            var spec = body(request(null, get("/v3/api-docs/assignments"), null), 200);
            for (var operationPath : List.of("/api/v1/assignments/{assignmentId}/deadline-extensions",
                    "/api/v1/assignments/{assignmentId}/attempts/{attemptId}/time-extensions")) {
                var operation = spec.path("paths").path(operationPath).path("post");
                var request = operation.at("/requestBody/content/application~1json");
                assertThat(matchesFormSchema(spec, request.path("schema"), request.path("examples").elements().next().path("value"), 0))
                        .isTrue();
                assertThat(operation.at("/responses/422/content/application~1problem+json/schema/$ref").asText())
                        .endsWith("/ProblemDetail");
            }
            assertThat(body(request(null, get("/api/v1/api-summary"), null), 200).toString()).contains("/v3/api-docs/assignments");
        } finally {
            CLOCK.at(null);
        }
    }

    @Test
    void formalAttemptAdjustmentsGrantOneAndRestoreOnlyTheVerifiedStart() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH", "ASSIGNMENT_MANAGE_ATTEMPTS");
        var anna = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var boris = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var outsider = persona("ASSIGNMENT_MANAGE_ATTEMPTS");
        var exam = publishFormalExam(teacher, List.of(anna, boris), 0);
        var root = "/api/v1/assignments/" + exam.assignment();
        var grantPath = root + "/extra-attempt-grants";
        var restorePath = root + "/attempt-restorations";
        var grant = json.createObjectNode().put("expectedVersion", exam.version())
                .put("learnerId", anna.id().toString()).put("amount", 1)
                .put("reason", "One additional assessment opportunity").put("confirmed", true);
        var grantKey = UUID.randomUUID();
        try {
            CLOCK.at(exam.close().minusSeconds(7200));
            var lost = startFormal(anna, exam);
            var peer = startFormal(boris, exam);
            expect(command(null, grantPath, grantKey, grant), 401);
            expect(command(outsider, grantPath, grantKey, grant), 404);
            expect(command(teacher, grantPath, grantKey, grant.deepCopy().put("confirmed", false)), 400);
            expect(command(teacher, grantPath, grantKey, grant.deepCopy().put("amount", 1.5)), 400);
            expect(command(teacher, grantPath, grantKey, grant.deepCopy().put("amount", Long.MAX_VALUE)), 400);
            var reached = new java.util.concurrent.atomic.AtomicBoolean();
            doAnswer(invocation -> {
                assertThat(allowanceAdjustmentCount(exam)).isOne();
                reached.set(true);
                throw new ExecutionAuditException(ExecutionAuditException.Reason.UNAVAILABLE);
            }).when(executionAudit).record(argThat(fact -> fact != null && grantKey.equals(fact.correlationId())));
            expect(command(teacher, grantPath, grantKey, grant), 503);
            assertThat(reached).isTrue();
            assertThat(fresh(() -> allowanceAdjustmentCount(exam))).isZero();
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM assignment_attempt_policy_freezes WHERE assignment_id=UUID_TO_BIN(?)
                    """, Long.class, exam.assignment().toString()))).isZero();
            doCallRealMethod().when(executionAudit).record(argThat(fact -> fact != null && grantKey.equals(fact.correlationId())));

            var granted = body(command(teacher, grantPath, grantKey, grant), 200);
            assertThat(granted.path("remainingAttempts").asLong()).isOne();
            assertThat(body(command(teacher, grantPath, grantKey, grant), 200)).isEqualTo(granted);
            expect(command(teacher, grantPath, grantKey, grant.deepCopy().put("amount", 2)), 409);
            assertThat(body(command(anna, exam.startPath(), UUID.randomUUID(), exam.launch()), 409)
                    .path("code").asText()).isEqualTo("START_ACTIVE_ATTEMPT");

            var restore = grant.deepCopy().put("attemptId", lost.toString())
                    .put("incidentReference", "INC-347").put("reason", "Verified interruption during execution");
            restore.remove("amount");
            var restoreKey = UUID.randomUUID();
            expect(command(teacher, restorePath, restoreKey, restore.deepCopy().put("attemptId", peer.toString())), 404);
            expect(command(teacher, restorePath, restoreKey, restore.deepCopy().put("incidentReference", "")), 400);
            var restored = body(command(teacher, restorePath, restoreKey, restore), 200);
            assertThat(restored.path("remainingAttempts").asLong()).isEqualTo(2);
            assertThat(body(command(teacher, restorePath, restoreKey, restore), 200)).isEqualTo(restored);
            expect(command(teacher, restorePath, UUID.randomUUID(), restore), 409);

            CLOCK.at(exam.close().minusSeconds(5400));
            var expiry = beans.getBean(AttemptExpiryService.class);
            assertThat(expiry.expire(lost).outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
            assertThat(expiry.expire(peer).outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
            assertThat(startFormal(anna, exam)).isNotEqualTo(lost);
            assertThat(body(command(boris, exam.startPath(), UUID.randomUUID(), exam.launch()), 409)
                    .path("code").asText()).isEqualTo("START_LIMIT_EXHAUSTED");
            assertThat(fresh(() -> allowanceAdjustmentCount(exam))).isEqualTo(2);
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM execution_audit_fact f JOIN formal_attempt_adjustments a ON a.id=f.fact_id
                    WHERE a.assignment_id=UUID_TO_BIN(?) AND f.operation IN ('GRANT_EXAM_ATTEMPTS','RESTORE_EXAM_ATTEMPT')
                    """, Long.class, exam.assignment().toString()))).isEqualTo(2);

            CLOCK.at(exam.close());
            expect(command(teacher, grantPath, UUID.randomUUID(), grant), 422);
            assertThat(body(command(teacher, grantPath, grantKey, grant), 200)).isEqualTo(granted);
            assertThat(sql.update("""
                    DELETE rp FROM role_permissions rp JOIN permissions p ON p.permission_id=rp.permission_id
                    JOIN user_roles ur ON ur.role_id=rp.role_id
                    WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name='ASSIGNMENT_MANAGE_ATTEMPTS'
                    """, teacher.id().toString())).isOne();
            expect(command(teacher, grantPath, grantKey, grant), 403);
        } finally {
            CLOCK.at(null);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void formalAttemptAdjustmentsSerializeExhaustedStartsAndAllowIndependentPeer(boolean rollback) throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH", "ASSIGNMENT_MANAGE_ATTEMPTS");
        var anna = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var boris = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(teacher, List.of(anna, boris), 0);
        var path = "/api/v1/assignments/" + exam.assignment() + "/attempt-restorations";
        var key = UUID.randomUUID();
        var written = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(4);
        doAnswer(invocation -> {
            assertThat(allowanceAdjustmentCount(exam)).isOne();
            assertThat(allowanceKeyCount(exam)).isOne();
            written.countDown();
            assertThat(release.await(50, TimeUnit.SECONDS)).isTrue();
            if (rollback) throw new ExecutionAuditException(ExecutionAuditException.Reason.UNAVAILABLE);
            return invocation.callRealMethod();
        }).when(executionAudit).record(argThat(fact -> fact != null && key.equals(fact.correlationId())));
        try {
            CLOCK.at(exam.close().minusSeconds(7200));
            var lost = startFormal(anna, exam);
            CLOCK.at(exam.close().minusSeconds(5400));
            assertThat(beans.getBean(AttemptExpiryService.class).expire(lost).outcome())
                    .isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
            assertThat(body(command(anna, exam.startPath(), UUID.randomUUID(), exam.launch()), 409)
                    .path("code").asText()).isEqualTo("START_LIMIT_EXHAUSTED");
            var restoration = formalRestoration(exam, anna, lost);
            var adjustment = workers.submit(() -> command(teacher, path, key, restoration));
            assertThat(written.await(15, TimeUnit.SECONDS)).isTrue();
            var first = workers.submit(() -> command(anna, exam.startPath(), UUID.randomUUID(), exam.launch()));
            var second = workers.submit(() -> command(anna, exam.startPath(), UUID.randomUUID(), exam.launch()));
            var peerStart = workers.submit(() -> startFormal(boris, exam));
            var peer = peerStart.get(15, TimeUnit.SECONDS);
            // Boris has committed. Both remaining contenders must reach Anna's allowance guard.
            org.awaitility.Awaitility.await().atMost(10, TimeUnit.SECONDS).until(() -> !first.isDone() && !second.isDone()
                    && sql.queryForObject("""
                            SELECT COUNT(DISTINCT w.REQUESTING_THREAD_ID) FROM performance_schema.data_lock_waits w
                            JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                            WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='attempt_formal_assignment_allowance_guard'
                              AND l.INDEX_NAME='PRIMARY'
                            """, Integer.class) == 2);
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM attempt_assignment_start_binding WHERE attempt_id=UUID_TO_BIN(?)
                    """, Long.class, peer.toString()))).isOne();
            assertThat(fresh(() -> allowanceAdjustmentCount(exam))).isZero();
            assertThat(fresh(() -> allowanceKeyCount(exam))).isZero();

            release.countDown();
            var response = adjustment.get(15, TimeUnit.SECONDS);
            var starts = List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
            assertThat(starts.stream().map(r -> r.getResponse().getStatus()).toList())
                    .containsExactlyInAnyOrder(rollback ? 409 : 200, 409);
            for (var start : starts) {
                if (start.getResponse().getStatus() == 409) {
                    assertThat(body(start, 409).path("code").asText())
                            .isEqualTo(rollback ? "START_LIMIT_EXHAUSTED" : "START_ACTIVE_ATTEMPT");
                } else {
                    assertThat(uuid(body(start, 200), "attemptId")).isNotIn(peer, lost);
                }
            }
            assertThat(fresh(() -> formalLearnerBindings(exam, anna))).isEqualTo(rollback ? 1 : 2);
            assertThat(fresh(() -> allowanceAdjustmentCount(exam))).isEqualTo(rollback ? 0 : 1);
            assertThat(fresh(() -> allowanceKeyCount(exam))).isEqualTo(rollback ? 0 : 1);
            assertThat(fresh(() -> adjustmentAuditCount(key))).isEqualTo(rollback ? 0 : 1);
            if (rollback) {
                expect(response, 503);
                doCallRealMethod().when(executionAudit).record(argThat(fact -> fact != null && key.equals(fact.correlationId())));
                assertThat(body(command(teacher, path, key, restoration), 200).path("remainingAttempts").asLong()).isOne();
                assertThat(fresh(() -> adjustmentAuditCount(key))).isOne();
            } else {
                var granted = body(response, 200);
                assertThat(granted.path("remainingAttempts").asLong()).isOne();
                assertThat(body(command(teacher, path, key, restoration), 200)).isEqualTo(granted);
            }
        } finally {
            release.countDown();
            workers.shutdownNow();
            try { assertThat(workers.awaitTermination(20, TimeUnit.SECONDS)).isTrue(); }
            finally { CLOCK.at(null); }
        }
    }

    @Test
    void formalAttemptAdjustmentsRejectAStartInTheCallerTransactionUntilItCommits() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH", "ASSIGNMENT_MANAGE_ATTEMPTS");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(teacher, List.of(learner), 0);
        var path = "/api/v1/assignments/" + exam.assignment() + "/attempt-restorations";
        var caller = new TransactionTemplate(transactions);
        caller.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var observer = new TransactionTemplate(transactions);
        observer.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        var key = UUID.randomUUID();
        try {
            CLOCK.at(exam.close().minusSeconds(7200));
            assertThatThrownBy(() -> caller.executeWithoutResult(status -> {
                try {
                    var provisional = startFormal(learner, exam);
                    assertThat(formalLearnerBindings(exam, learner)).isOne();
                    assertThat(observer.<Long>execute(outside -> formalLearnerBindings(exam, learner))).isZero();
                    expect(command(teacher, path, key, formalRestoration(exam, learner, provisional)), 404);
                    assertThat(allowanceAdjustmentCount(exam)).isZero();
                    assertThat(allowanceKeyCount(exam)).isZero();
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
            })).isInstanceOf(org.springframework.transaction.UnexpectedRollbackException.class);
            assertThat(observer.<Long>execute(outside -> formalLearnerBindings(exam, learner))).isZero();
            assertThat(fresh(() -> adjustmentAuditCount(key))).isZero();

            var committed = startFormal(learner, exam);
            var restoration = formalRestoration(exam, learner, committed);
            long before = adjustmentObservations("restore", "rolled_back");
            caller.executeWithoutResult(status -> {
                try {
                    assertThat(body(command(teacher, path, key, restoration), 200).path("remainingAttempts").asLong()).isOne();
                    assertThat(allowanceKeyCount(exam)).isOne();
                    assertThat(observer.<Long>execute(outside -> allowanceAdjustmentCount(exam))).isZero();
                    status.setRollbackOnly();
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
            });
            assertThat(adjustmentObservations("restore", "rolled_back")).isEqualTo(before + 1);
            assertThat(fresh(() -> allowanceKeyCount(exam))).isZero();
            assertThat(fresh(() -> adjustmentAuditCount(key))).isZero();
            assertThat(body(command(teacher, path, key, restoration), 200).path("remainingAttempts").asLong()).isOne();
            assertThat(fresh(() -> adjustmentAuditCount(key))).isOne();
        } finally {
            CLOCK.at(null);
        }
    }

    @Test
    void formalAttemptAdjustmentsFailClosedWhenAnAdjustmentReceiptIsLost() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH", "ASSIGNMENT_MANAGE_ATTEMPTS");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var peer = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(teacher, List.of(learner, peer), 0);
        var path = "/api/v1/assignments/" + exam.assignment() + "/extra-attempt-grants";
        var key = UUID.randomUUID();
        var input = formalAdjustment(exam, learner).put("amount", 1);
        var receipt = body(command(teacher, path, key, input), 200);
        var id = uuid(receipt, "adjustmentId").toString();
        var sqlDelete = "DELETE FROM formal_attempt_adjustments WHERE id=UUID_TO_BIN(?)";
        assertThatThrownBy(() -> sql.update(sqlDelete, id))
                .hasRootCauseInstanceOf(java.sql.SQLException.class)
                .hasStackTraceContaining("Attempt adjustment evidence is immutable");
        assertThat(fresh(() -> allowanceAdjustmentCount(exam))).isOne();

        // Simulate loss beyond the normal DML guard, in this disposable Flyway catalog only.
        sql.execute("DROP TRIGGER formal_attempt_adjustment_no_delete");
        try {
            assertThat(sql.update(sqlDelete, id)).isOne();
        } finally {
            sql.execute("""
                    CREATE TRIGGER formal_attempt_adjustment_no_delete BEFORE DELETE ON formal_attempt_adjustments
                    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Attempt adjustment evidence is immutable'
                    """);
        }
        assertThat(fresh(() -> allowanceKeyCount(exam))).isOne();
        expect(command(teacher, path, key, input), 503);
        expect(command(teacher, path, key, input.deepCopy().put("learnerId", peer.id().toString())), 503);
        expect(command(teacher, path, UUID.randomUUID(), input), 503);
        assertThat(body(command(learner, exam.startPath(), UUID.randomUUID(), exam.launch()), 503)
                .path("code").asText()).isEqualTo("START_ELIGIBILITY_UNAVAILABLE");
        assertThat(fresh(() -> formalStartCounts(exam, learner))).containsEntry("bindings", 0L);
        assertThat(fresh(() -> allowanceAdjustmentCount(exam))).isZero();
        assertThat(fresh(() -> allowanceKeyCount(exam))).isOne();
        assertThat(fresh(() -> adjustmentAuditCount(key))).isOne();
        assertThat(startFormal(peer, exam)).isNotNull();
    }

    @Test
    void formalAttemptAdjustmentsRestoreWithoutGrantUnderScopedPlatformAuthority() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var operator = persona("ATTEMPT_RESTORE_PLATFORM_FAULT");
        var foreign = persona("ATTEMPT_RESTORE_PLATFORM_FAULT");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(teacher, List.of(learner), 0);
        sql.update("INSERT INTO fixture_formal_restore_operator VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?))",
                exam.assignment().toString(), operator.id().toString());
        var root = "/api/v1/assignments/" + exam.assignment();
        var key = UUID.randomUUID();
        try {
            CLOCK.at(exam.close().minusSeconds(7200));
            var lost = startFormal(learner, exam);
            CLOCK.at(exam.close().minusSeconds(5400));
            assertThat(beans.getBean(AttemptExpiryService.class).expire(lost).outcome())
                    .isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
            assertThat(body(command(learner, exam.startPath(), UUID.randomUUID(), exam.launch()), 409)
                    .path("code").asText()).isEqualTo("START_LIMIT_EXHAUSTED");
            var input = formalRestoration(exam, learner, lost);
            long applied = adjustmentObservations("restore", "applied");
            long replayed = adjustmentObservations("restore", "replayed");
            long rejected = adjustmentObservations("grant", "rejected");
            expect(command(foreign, root + "/attempt-restorations", key, input), 404);
            expect(command(operator, root + "/extra-attempt-grants", key, formalAdjustment(exam, learner).put("amount", 1)), 404);
            var receipt = body(command(operator, root + "/attempt-restorations", key, input), 200);
            assertThat(receipt.path("remainingAttempts").asLong()).isOne();
            assertThat(body(command(operator, root + "/attempt-restorations", key, input), 200)).isEqualTo(receipt);
            assertThat(startFormal(learner, exam)).isNotEqualTo(lost);
            assertThat(fresh(() -> allowanceAdjustmentCount(exam))).isOne();
            assertThat(fresh(() -> adjustmentAuditCount(key))).isOne();
            assertThat(adjustmentObservations("restore", "applied")).isEqualTo(applied + 1);
            assertThat(adjustmentObservations("restore", "replayed")).isEqualTo(replayed + 1);
            assertThat(adjustmentObservations("grant", "rejected")).isEqualTo(rejected + 1);
        } finally {
            CLOCK.at(null);
        }
    }

    private ObjectNode formalAdjustment(FormalExam exam, Persona learner) {
        return json.createObjectNode().put("expectedVersion", exam.version()).put("learnerId", learner.id().toString())
                .put("confirmed", true).put("reason", "Documented exam interruption");
    }

    private ObjectNode formalRestoration(FormalExam exam, Persona learner, UUID attempt) {
        return formalAdjustment(exam, learner).put("attemptId", attempt.toString()).put("incidentReference", "INC-1071");
    }

    private long formalLearnerBindings(FormalExam exam, Persona learner) {
        return sql.queryForObject("""
                SELECT COUNT(*) FROM attempt_assignment_start_binding
                WHERE assignment_id=UUID_TO_BIN(?) AND formal_participant_id=UUID_TO_BIN(?)
                """, Long.class, exam.assignment().toString(), learner.id().toString());
    }

    private long allowanceKeyCount(FormalExam exam) {
        return sql.queryForObject("SELECT COUNT(*) FROM formal_attempt_adjustment_keys WHERE assignment_id=UUID_TO_BIN(?)",
                Long.class, exam.assignment().toString());
    }

    private long adjustmentAuditCount(UUID key) {
        return sql.queryForObject("SELECT COUNT(*) FROM execution_audit_fact WHERE correlation_id=UUID_TO_BIN(?)",
                Long.class, key.toString());
    }

    private long adjustmentObservations(String kind, String outcome) {
        var timer = metrics.find("quizmaker.assignment.attempt.adjustment.duration").tags("kind", kind, "outcome", outcome).timer();
        return timer == null ? 0 : timer.count();
    }

    @Test
    void formalAttemptAdjustmentsFreezeTermsBeforeFirstStartAndSurviveRepublication() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH", "ASSIGNMENT_MANAGE_ATTEMPTS");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(teacher, List.of(learner), 0);
        var root = "/api/v1/assignments/" + exam.assignment();
        var grant = json.createObjectNode().put("expectedVersion", exam.version())
                .put("learnerId", learner.id().toString()).put("amount", 1)
                .put("reason", "One additional assessment opportunity").put("confirmed", true);
        var key = UUID.randomUUID();
        try {
            CLOCK.at(exam.close().minusSeconds(5000));
            var receipt = body(command(teacher, root + "/extra-attempt-grants", key, grant), 200);
            assertThat(receipt.path("remainingAttempts").asLong()).isEqualTo(2);
            assertThat(formalStartCounts(exam, learner)).containsEntry("bindings", 0L);
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT BIN_TO_UUID(assignment_version_id) FROM assignment_attempt_policy_freezes WHERE assignment_id=UUID_TO_BIN(?)
                    """, String.class, exam.assignment().toString()))).isEqualTo(exam.launch().path("publicationId").asText());

            var draftPath = root + "/draft";
            var draft = body(request(teacher, get(draftPath), null), 200);
            var configuration = (ObjectNode) draft.path("configuration");
            var changed = configuration.deepCopy();
            ((ObjectNode) changed.at("/policy/formalExam")).put("attemptLimit", 2);
            var replace = json.createObjectNode().put("expectedVersion", draft.path("version").asLong())
                    .put("commandId", UUID.randomUUID().toString()).set("configuration", changed);
            var saved = body(request(teacher, put(draftPath), replace), 200);
            var publish = json.createObjectNode().put("expectedVersion", saved.path("version").asLong());
            expect(command(teacher, root + "/publish", UUID.randomUUID(), publish), 422);

            var close = exam.close().minusSeconds(30);
            ((ObjectNode) configuration.path("availability")).put("closesAt", close.toString());
            var compatible = json.createObjectNode().put("expectedVersion", saved.path("version").asLong())
                    .put("commandId", UUID.randomUUID().toString()).set("configuration", configuration);
            var corrected = body(request(teacher, put(draftPath), compatible), 200);
            var publication = body(command(teacher, root + "/publish", UUID.randomUUID(),
                    publish.put("expectedVersion", corrected.path("version").asLong())), 200);
            assertThat(publication.path("publicationId")).isNotEqualTo(exam.launch().path("publicationId"));
            assertThat(body(command(teacher, root + "/extra-attempt-grants", key, grant), 200)).isEqualTo(receipt);

            CLOCK.at(close.minusSeconds(4000));
            var launch = exam.launch().deepCopy().put("publicationId", publication.path("publicationId").asText())
                    .put("publicationNumber", publication.path("publicationNumber").asInt());
            UUID first = uuid(body(command(learner, exam.startPath(), UUID.randomUUID(), launch), 200), "attemptId");
            CLOCK.at(close.minusSeconds(2200));
            assertThat(beans.getBean(AttemptExpiryService.class).expire(first).outcome())
                    .isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
            UUID second = uuid(body(command(learner, exam.startPath(), UUID.randomUUID(), launch), 200), "attemptId");
            assertThat(second).isNotEqualTo(first);
        } finally {
            CLOCK.at(null);
        }
    }

    private long allowanceAdjustmentCount(FormalExam exam) {
        return sql.queryForObject("SELECT COUNT(*) FROM formal_attempt_adjustments WHERE assignment_id=UUID_TO_BIN(?)",
                Long.class, exam.assignment().toString());
    }

    @Test
    void formalAttemptAdjustmentContractIsDiscoverableWithTypedExamples() throws Exception {
        var spec = body(request(null, get("/v3/api-docs/assignments"), null), 200);
        var all = body(request(null, get("/v3/api-docs"), null), 200);
        for (var path : List.of("/api/v1/assignments/{assignmentId}/extra-attempt-grants",
                "/api/v1/assignments/{assignmentId}/attempt-restorations")) {
            var operation = spec.path("paths").path(path).path("post");
            var example = operation.at("/requestBody/content/application~1json");
            assertThat(matchesFormSchema(spec, example.path("schema"),
                    example.path("examples").elements().next().path("value"), 0)).isTrue();
            assertThat(operation.at("/responses/200/content/application~1json/schema/$ref").asText())
                    .endsWith("/AdjustmentAcknowledgement");
            assertThat(operation.at("/responses/409/content/application~1problem+json/schema/$ref").asText())
                    .endsWith("/ProblemDetail");
            assertThat(all.path("paths").path(path).path("post").path("operationId")).isEqualTo(operation.path("operationId"));
        }
        assertThat(body(request(null, get("/api/v1/api-summary"), null), 200).toString()).contains("/v3/api-docs/assignments");
    }

    @Test
    void accommodationRetentionUsesExactExtendedCloseAndSkipsOnlyProtectedOrUnclassifiedChains() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH",
                "ASSIGNMENT_MANAGE_ACCOMMODATIONS", "ASSIGNMENT_EXTEND_DEADLINE");
        var roster = List.of(persona("ATTEMPT_CREATE"), persona("ATTEMPT_CREATE"), persona("ATTEMPT_CREATE"));
        var exam = publishFormalExam(teacher, roster, 0);
        var later = publishFormalExam(teacher, roster, 0);
        var scope = installation.scope(exam.assignment());
        var publication = uuid(exam.launch(), "publicationId");
        var after = installation.scope(later.assignment());
        var extended = uuid(later.launch(), "publicationId");
        CLOCK.at(exam.close().minusSeconds(300));
        var first = grantTime(teacher, exam, roster.get(0), "EXTRA_TIME_25", exam.close());
        grantTime(teacher, later, roster.get(0), "EXTRA_TIME_50", later.close());
        expect(command(teacher, "/api/v1/assignments/" + later.assignment() + "/deadline-extensions",
                UUID.randomUUID(), examExtension(later)), 200);
        var at = exam.close().plus(90, ChronoUnit.DAYS);
        CLOCK.at(at.minus(1, ChronoUnit.MICROS));
        assertThat(retention.preview(scope, publication, null, 5).eligible()).isEmpty();
        CLOCK.at(at);
        assertThat(retention.preview(after, extended, null, 5).eligible()).isEmpty();
        var counts = new ArrayList<Long>();
        var observer = admin();
        var before = new AtomicLong();
        var connection = new AtomicLong();
        installation.observe = id -> {
            connection.set(id);
            before.set(statementCount(observer, id));
        };
        var initial = retention.preview(scope, publication, null, 5).eligible();
        counts.add(statementCount(observer, connection.get()) - before.get());
        assertThat(initial).hasSize(1);
        CLOCK.at(exam.close().minusSeconds(240));
        var second = grantTime(teacher, exam, roster.get(1), "EXTRA_TIME_50", exam.close());
        var third = grantTime(teacher, exam, roster.get(2), "EXTRA_TIME_50", exam.close());
        expect(command(teacher, accommodationPath(exam) + "/" + third + "/supersede",
                UUID.randomUUID(), accommodationReplacement(exam)), 200);
        CLOCK.at(at);
        var page = retention.preview(scope, publication, null, 5);
        counts.add(statementCount(observer, connection.get()) - before.get());
        installation.observe = null;
        assertThat(counts).hasSize(2).containsOnly(counts.get(0));
        assertThat(counts.get(0)).isPositive();
        assertThat(page.eligible()).hasSize(3);
        var firstPage = retention.preview(scope, publication, null, 2);
        assertThat(firstPage.eligible()).isEqualTo(page.eligible().subList(0, 2));
        assertThat(retention.preview(scope, publication, firstPage.nextGrant(), 2).eligible())
                .isEqualTo(page.eligible().subList(2, 3));
        assertThat(fresh(() -> accommodationVersions(exam))).isEqualTo(4);
        installation.authorized = false;
        assertThatThrownBy(() -> retention.preview(scope, publication, null, 5)).isInstanceOf(AssignmentPublicationException.class);
        installation.authorized = true;
        var wrong = new AccommodationRetentionService.Scope(SCENARIO_INSTALLATION, UUID.randomUUID(), exam.assignment());
        assertThatThrownBy(() -> retention.preview(wrong, publication, null, 5)).isInstanceOf(AssignmentPublicationException.class);
        installation.policy = 2;
        assertThat(retention.preview(scope, publication, null, 5).pending()).isEqualTo(3);
        installation.policy = 1;
        var one = new Control(2, Protection.SCHEDULING_HOLD);
        var two = new Control(3, Protection.SCHEDULING_HOLD);
        installation.holds.put(first, List.of(one, two));
        installation.holds.put(second, List.of(new Control(2, Protection.PRESERVATION_CONFLICT)));
        var stale = new AccommodationRetentionService.Command(UUID.randomUUID(), scope, initial.get(0));
        assertThat(retention.remove(stale).outcome()).isEqualTo(AccommodationRetentionService.Outcome.PENDING);
        installation.holds.put(first, List.of(two));
        var partial = retention.preview(scope, publication, null, 5);
        assertThat(partial.pending()).isEqualTo(2);
        assertThat(partial.eligible()).singleElement().satisfies(item -> {
            assertThat(item.grantId()).isEqualTo(third);
            assertThat(item.version()).isEqualTo(2);
        });
        assertThat(retention.remove(new AccommodationRetentionService.Command(UUID.randomUUID(), scope,
                partial.eligible().get(0))).removedAt()).isEqualTo(at);
        assertThat(fresh(() -> accommodationVersions(exam))).isEqualTo(2);
        installation.holds.put(first, List.of(new Control(4, Protection.CLEAR)));
        assertThat(retention.remove(stale).outcome()).isEqualTo(AccommodationRetentionService.Outcome.PENDING);
        assertThat(retention.preview(scope, publication, null, 5).eligible()).hasSize(1);
        var laterCutoff = later.close().plusSeconds(1800).plus(90, ChronoUnit.DAYS);
        CLOCK.at(laterCutoff.minus(1, ChronoUnit.MICROS));
        assertThat(retention.preview(after, extended, null, 5).eligible()).isEmpty();
        CLOCK.at(laterCutoff.plus(1, ChronoUnit.MICROS));
        assertThat(retention.preview(after, extended, null, 5).eligible()).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void accommodationRetentionRejectsChangedLearnerOrEarlierReceiptWithoutAttemptLinks(boolean changeLearner) throws Exception {
        var teacher = accommodationManager();
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var peer = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(teacher, List.of(learner, peer), 0);
        var scope = installation.scope(exam.assignment());
        var publication = uuid(exam.launch(), "publicationId");
        CLOCK.at(exam.close().minusSeconds(300));
        var grant = grantTime(teacher, exam, learner, "EXTRA_TIME_50", exam.close());
        var path = accommodationPath(exam) + "/" + grant;
        if (!changeLearner) expect(command(teacher, path + "/supersede", UUID.randomUUID(), accommodationReplacement(exam)), 200);
        captureGrantSnapshot(exam);
        int versions = changeLearner ? 1 : 2;
        expect(command(teacher, path + "/revoke", UUID.randomUUID(), accommodationRevoke(versions)), 200);
        CLOCK.at(exam.close().plus(90, ChronoUnit.DAYS));
        var target = retention.preview(scope, publication, null, 1).eligible().get(0);
        var removal = new AccommodationRetentionService.Command(UUID.randomUUID(), scope, target);
        assertThat(retention.remove(removal).outcome()).isEqualTo(AccommodationRetentionService.Outcome.APPLIED);
        var archive = archiveCommittedGrants(exam);
        restoreGrantSnapshot(exam, archive, 1);
        installation.complete = true;
        var restore = installation.window.restoreId();
        var store = beans.getBean(AccommodationRetentionRepository.class);
        var original = installation.entry(installation.window, 1).snapshot().orElseThrow();
        assertThat(original.links()).isZero();
        // Alter only the restored copy. The independently captured snapshot stays intact.
        tx.executeWithoutResult(status -> {
            sql.update("DELETE FROM assignment_accommodation_grant_versions WHERE grant_id=UUID_TO_BIN(?) AND grant_version=1",
                    grant.toString());
            sql.update("""
                    INSERT INTO assignment_accommodation_grant_versions
                    SELECT grant_id,grant_version,assignment_id,publication_id,quiz_revision_id,organization_id,
                           IF(?,UUID_TO_BIN(?),learner_id),actor_id,command_id,IF(?,command_fingerprint,REPEAT('0',64)),
                           operation,overlay_version,overlay_code,effective_from,expires_at,reason_code,recorded_at
                    FROM %s_a31.assignment_accommodation_grant_versions WHERE grant_id=UUID_TO_BIN(?) AND grant_version=1
                    """.formatted(CATALOG), changeLearner, peer.id().toString(), changeLearner, grant.toString());
        });
        var changed = store.chains(exam.assignment(), publication, null, grant, 1).get(0);
        assertThat(changed.supported()).isTrue();
        assertThat(changed.learnerId()).isEqualTo(changeLearner ? peer.id() : learner.id());
        assertThat(changed.links()).isZero();
        var recovered = beans.createBean(AccommodationRetentionServiceImpl.class);
        var replay = recovered.replay(scope, restore, 0);
        assertThat(replay.complete()).isFalse();
        assertThat(replay.outcome()).isEqualTo(AccommodationRetentionService.Outcome.PENDING);
        assertThat(changed.linkDigest()).isNotEqualTo(original.linkDigest());
        assertThat(fresh(() -> store.checkpoint(restore, exam.assignment()))).isEmpty();
        assertThat(fresh(() -> retirementCount(exam))).isZero();
        assertThat(fresh(() -> accommodationVersions(exam))).isEqualTo(versions);
        CLOCK.at(exam.close().minusSeconds(300));
        expect(request(teacher, get(path), null), 503);
        expect(command(peer, exam.startPath() + "/accommodation/preview", UUID.randomUUID(), exam.launch()), 503);
    }

    @Test
    void accommodationRetentionReopensOnlyWithExactRetainedGrantRevocationAndAttemptLink() throws Exception {
        var teacher = accommodationManager();
        var retired = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var held = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var revoked = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(teacher, List.of(retired, held, revoked), 0);
        var scope = installation.scope(exam.assignment());
        var publication = uuid(exam.launch(), "publicationId");
        var path = accommodationPath(exam);
        var now = exam.close().minusSeconds(3600);
        CLOCK.at(now);
        var removedId = grantTime(teacher, exam, retired, "EXTRA_TIME_50", exam.close());
        var heldId = grantTime(teacher, exam, held, "EXTRA_TIME_50", exam.close());
        var revokedId = grantTime(teacher, exam, revoked, "EXTRA_TIME_50", exam.close());
        var key = UUID.randomUUID();
        var accepted = acceptTime(exam, previewTime(held, exam, key, 2700));
        var started = startWithTime(held, exam, key, accepted);
        captureGrantSnapshot(exam);
        revokeTime(teacher, exam, revokedId);
        var hold = List.of(new Control(2, Protection.SCHEDULING_HOLD));
        installation.holds.put(heldId, hold);
        installation.holds.put(revokedId, hold);
        CLOCK.at(exam.close().plus(90, ChronoUnit.DAYS));
        var preview = retention.preview(scope, publication, null, 3);
        assertThat(preview.pending()).isEqualTo(2);
        assertThat(preview.eligible()).singleElement().satisfies(target -> assertThat(target.grantId()).isEqualTo(removedId));
        var command = new AccommodationRetentionService.Command(UUID.randomUUID(), scope, preview.eligible().get(0));
        assertThat(retention.remove(command).outcome()).isEqualTo(AccommodationRetentionService.Outcome.APPLIED);
        restoreGrantSnapshot(exam, archiveCommittedGrants(exam), 1);
        installation.holds.put(heldId, hold);
        installation.holds.put(revokedId, hold);
        installation.complete = true;
        var recovered = beans.createBean(AccommodationRetentionServiceImpl.class);
        var restore = installation.window.restoreId();
        var replay = recovered.replay(scope, restore, 0);
        assertThat(replay.position()).isOne();
        assertThat(replay.complete()).isFalse();
        assertThat(fresh(() -> accommodationVersions(exam))).isEqualTo(2);
        CLOCK.at(now);
        expect(request(teacher, get(path), null), 503);
        expect(command(revoked, exam.startPath() + "/accommodation/preview", UUID.randomUUID(), exam.launch()), 503);
        expect(command(held, exam.startPath() + "/accommodation/start", key, accepted), 503);

        // Reconcile the missing committed revocation from independent evidence. A changed link still blocks access.
        assertThat(sql.update("INSERT INTO assignment_accommodation_grant_versions SELECT * FROM " + CATALOG
                + "_a31.retained_assignment_accommodation_grant_versions WHERE grant_id=UUID_TO_BIN(?) AND grant_version=2",
                revokedId.toString())).isOne();
        assertThat(sql.update("UPDATE attempt_accommodation_grant SET overlay_hash=REPEAT('0',64) WHERE grant_id=UUID_TO_BIN(?)",
                heldId.toString())).isOne();
        assertThat(recovered.replay(scope, restore, 1).complete()).isFalse();
        expect(request(teacher, get(path), null), 503);
        assertThat(sql.update("UPDATE attempt_accommodation_grant a JOIN " + CATALOG
                + "_a31.retained_attempt_accommodation_grant b USING (assignment_id,grant_id,attempt_id) "
                + "SET a.overlay_hash=b.overlay_hash WHERE a.grant_id=UUID_TO_BIN(?)", heldId.toString())).isOne();
        assertThat(recovered.replay(scope, restore, 1).complete()).isTrue();
        assertThat(retention.replay(scope, restore, 0).complete()).isTrue();
        assertThat(fresh(() -> accommodationVersions(exam))).isEqualTo(3);
        assertThat(body(request(teacher, get(path), null), 200).path("items")).hasSize(2);
        expect(request(teacher, get(path + "/" + removedId), null), 404);
        assertThat(body(request(teacher, get(path + "/" + heldId), null), 200).path("state").asText()).isEqualTo("GRANTED");
        var view = body(request(teacher, get(path + "/" + revokedId), null), 200);
        assertThat(view.path("state").asText()).isEqualTo("REVOKED");
        assertThat(view.path("version").asLong()).isEqualTo(2);
        var retry = startWithTime(held, exam, key, accepted);
        assertThat(retry.at("/start/attemptId")).isEqualTo(started.at("/start/attemptId"));
        assertThat(retry.path("timing")).isEqualTo(started.path("timing"));
        previewTime(retired, exam, UUID.randomUUID(), 1800);
        var launch = UUID.randomUUID();
        var ordinary = previewTime(revoked, exam, launch, 1800);
        assertThat(startWithTime(revoked, exam, launch, acceptTime(exam, ordinary)).at("/timing/nominalSeconds").asInt())
                .isEqualTo(1800);
    }

    @Test
    void accommodationRetentionBarsUnverifiedStartsEvenWithAnEmptyRestoreJournal() throws Exception {
        var teacher = accommodationManager();
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(teacher, List.of(learner), 0);
        CLOCK.at(exam.close().minusSeconds(3600));
        var path = accommodationPath(exam);
        var key = UUID.randomUUID();
        var request = accommodationGrant(exam, learner);
        var grant = body(command(teacher, path, key, request), 200);
        var launch = UUID.randomUUID();
        var offer = previewTime(learner, exam, launch, 2700);
        var before = formalStartCounts(exam, learner);
        var scope = installation.scope(exam.assignment());
        var window = new Window(scope, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 0);
        installation.window = window;
        assertThat(retention.replay(scope, window.restoreId(), 0).complete()).isFalse();
        expect(command(teacher, path, key, request), 503);
        expect(command(learner, exam.startPath() + "/accommodation/preview", launch, exam.launch()), 503);
        expect(command(learner, exam.startPath() + "/accommodation/start", launch, acceptTime(exam, offer)), 503);
        assertNoExamAdmission(exam, learner, before);
        assertThat(fresh(() -> accommodationVersions(exam))).isOne();
        installation.window = null;
        assertThat(body(command(teacher, path, key, request), 200)).isEqualTo(grant);
        assertThat(previewTime(learner, exam, launch, 2700)).isEqualTo(offer);
    }

    @Test
    void accommodationRetentionRollsBackAuditFailureAndRecoversAfterLostCommitAcknowledgement() throws Exception {
        var teacher = accommodationManager();
        var learner = persona("ATTEMPT_CREATE");
        var exam = publishFormalExam(teacher, List.of(learner), 0);
        var scope = installation.scope(exam.assignment());
        var publication = uuid(exam.launch(), "publicationId");
        grantTime(teacher, exam, learner, "EXTRA_TIME_50", exam.close());
        var at = exam.close().plus(90, ChronoUnit.DAYS);
        CLOCK.at(at);
        var target = retention.preview(scope, publication, null, 1).eligible().get(0);
        var command = new AccommodationRetentionService.Command(UUID.randomUUID(), scope, target);
        var calls = new AtomicLong();
        doAnswer(invocation -> {
            invocation.callRealMethod();
            assertThat(accommodationVersions(exam)).isZero();
            assertThat(adjustmentAuditCount(command.id())).isOne();
            assertThat(retirementCount(exam)).isOne();
            if (calls.incrementAndGet() == 1) throw new IllegalStateException("sensitive driver detail");
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { throw new IllegalStateException("lost reply"); }
            });
            return null;
        }).when(executionAudit).record(argThat(fact -> fact != null && command.id().equals(fact.correlationId())));
        assertThatThrownBy(() -> retention.remove(command)).isInstanceOf(AssignmentPublicationException.class)
                .hasNoCause().hasMessageNotContaining("sensitive");
        assertThat(calls.get()).isOne();
        assertThat(fresh(() -> accommodationVersions(exam))).isOne();
        assertThat(fresh(() -> retirementCount(exam))).isZero();
        assertThat(fresh(() -> adjustmentAuditCount(command.id()))).isZero();
        assertThatThrownBy(() -> retention.remove(command)).isInstanceOf(AssignmentPublicationException.class).hasNoCause();
        assertThat(calls.get()).isEqualTo(2);
        CLOCK.at(at.plusSeconds(50));
        assertThat(retention.remove(command).removedAt()).isEqualTo(at);
        assertThat(fresh(() -> retirementCount(exam))).isOne();
        assertThat(fresh(() -> accommodationVersions(exam))).isZero();
        assertThat(fresh(() -> adjustmentAuditCount(command.id()))).isOne();
        var changed = new AccommodationRetentionService.Target(publication, UUID.randomUUID(), 1, exam.version(),
                1, exam.close(), 0, target.linkDigest());
        assertThat(retention.remove(new AccommodationRetentionService.Command(command.id(), scope, changed)).outcome())
                .isEqualTo(AccommodationRetentionService.Outcome.CONFLICT);
        installation.operator = UUID.randomUUID();
        assertThat(retention.remove(command).outcome()).isEqualTo(AccommodationRetentionService.Outcome.CONFLICT);
    }

    private long retirementCount(FormalExam exam) {
        return sql.queryForObject("SELECT COUNT(*) FROM accommodation_retirement WHERE assignment_id=UUID_TO_BIN(?)",
                Long.class, exam.assignment().toString());
    }

    @Test
    void accommodationRetentionPreviewDefersOnlyTheGrantRevokedBetweenReads() throws Exception {
        var teacher = accommodationManager();
        var learner = persona("ATTEMPT_CREATE");
        var peer = persona("ATTEMPT_CREATE");
        var exam = publishFormalExam(teacher, List.of(learner, peer), 0);
        var scope = installation.scope(exam.assignment());
        var publication = uuid(exam.launch(), "publicationId");
        CLOCK.at(exam.close().minusSeconds(300));
        var grant = grantTime(teacher, exam, learner, "EXTRA_TIME_50", exam.close());
        var stable = grantTime(teacher, exam, peer, "EXTRA_TIME_25", exam.close());
        var key = UUID.randomUUID();
        var written = new CountDownLatch(1);
        var historyRead = new CountDownLatch(1);
        var worker = Executors.newSingleThreadExecutor();
        try {
            doAnswer(invocation -> {
                var evidence = invocation.callRealMethod();
                written.countDown();
                assertThat(historyRead.await(30, TimeUnit.SECONDS)).isTrue();
                return evidence;
            }).when(executionAudit).record(argThat(fact -> fact != null && key.equals(fact.correlationId())));
            var writer = worker.submit(() -> command(teacher, accommodationPath(exam) + "/" + grant + "/revoke",
                    key, accommodationRevoke(1)));
            assertThat(written.await(15, TimeUnit.SECONDS)).isTrue();
            CLOCK.at(exam.close().plus(90, ChronoUnit.DAYS));
            var before = retention.preview(scope, publication, null, 2);
            assertThat(before.eligible()).hasSize(2).allSatisfy(target -> assertThat(target.version()).isOne());

            // Finish the real revocation after reading history and before querying the latest versions and links.
            var observed = new JdbcTemplate(sql.getDataSource()) {
                int reads;
                @Override public <T> T query(String query, PreparedStatementSetter params, ResultSetExtractor<T> extractor) {
                    T result = super.query(query, params, extractor);
                    if (++reads == 1) {
                        historyRead.countDown();
                        try { expect(writer.get(10, TimeUnit.SECONDS), 200); }
                        catch (Exception failure) { throw new AssertionError("Revocation did not commit between reads", failure); }
                    }
                    return result;
                }
            };
            var service = new AccommodationRetentionServiceImpl(beans.getBean(AssignmentPublicationRepository.class),
                    new JdbcAccommodationRetentionRepository(observed), List.of(installation), List.of(installation),
                    beans.getBean(AccommodationRecoveryGuard.class), executionAudit, applicationClock, metrics, transactions);
            var concurrent = service.preview(scope, publication, null, 2);
            assertThat(observed.reads).isEqualTo(2);
            assertThat(concurrent.pending()).isOne();
            assertThat(concurrent.eligible()).singleElement().satisfies(target -> {
                assertThat(target.grantId()).isEqualTo(stable);
                assertThat(before.eligible()).contains(target);
            });
            var unaffected = new AccommodationRetentionService.Command(UUID.randomUUID(), scope, concurrent.eligible().get(0));
            assertThat(retention.remove(unaffected).outcome()).isEqualTo(AccommodationRetentionService.Outcome.APPLIED);
            var retry = retention.preview(scope, publication, null, 2);
            assertThat(retry.pending()).isZero();
            assertThat(retry.eligible()).singleElement().satisfies(target -> {
                assertThat(target.grantId()).isEqualTo(grant);
                assertThat(target.version()).isEqualTo(2);
            });
            var updated = new AccommodationRetentionService.Command(UUID.randomUUID(), scope, retry.eligible().get(0));
            assertThat(retention.remove(updated).outcome()).isEqualTo(AccommodationRetentionService.Outcome.APPLIED);
            assertThat(fresh(() -> accommodationVersions(exam))).isZero();
        } finally {
            historyRead.countDown();
            worker.shutdownNow();
            assertThat(worker.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void accommodationRetentionSerializesWithReplacementAndAllowsIndependentProgress() throws Exception {
        var teacher = accommodationManager();
        var learner = persona("ATTEMPT_CREATE");
        var exam = publishFormalExam(teacher, List.of(learner), 0);
        var other = publishFormalExam(teacher, List.of(learner), 0);
        var scope = installation.scope(exam.assignment());
        var publication = uuid(exam.launch(), "publicationId");
        var grant = grantTime(teacher, exam, learner, "EXTRA_TIME_50", exam.close());
        grantTime(teacher, other, learner, "EXTRA_TIME_50", other.close());
        var cutoff = other.close().plus(91, ChronoUnit.DAYS);
        CLOCK.at(cutoff);
        var stale = new AccommodationRetentionService.Command(UUID.randomUUID(), scope,
                retention.preview(scope, publication, null, 1).eligible().get(0));
        var otherScope = installation.scope(other.assignment());
        var separate = new AccommodationRetentionService.Command(UUID.randomUUID(), otherScope,
                retention.preview(otherScope, uuid(other.launch(), "publicationId"), null, 1).eligible().get(0));
        var key = UUID.randomUUID();
        var reached = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var holder = new AtomicLong();
        var workers = Executors.newFixedThreadPool(3);
        try {
            doAnswer(invocation -> {
                var evidence = invocation.callRealMethod();
                assertThat(adjustmentAuditCount(key)).isOne();
                holder.set(sql.queryForObject("SELECT CONNECTION_ID()", Long.class));
                reached.countDown();
                assertThat(proceed.await(35, TimeUnit.SECONDS)).isTrue();
                return evidence;
            }).when(executionAudit).record(argThat(fact -> fact != null && key.equals(fact.correlationId())));
            // Hold a real pre-close writer open while the maintenance clock crosses the cutoff.
            CLOCK.at(exam.close().minusSeconds(60));
            var writer = workers.submit(() -> command(teacher, accommodationPath(exam) + "/" + grant + "/supersede",
                    key, accommodationReplacement(exam)));
            assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
            CLOCK.at(cutoff);
            var waiting = workers.submit(() -> retention.remove(stale));
            awaitDeadlineWaiters(holder.get(), "assignment_publication_heads", 1);
            assertThat(workers.submit(() -> retention.remove(separate)).get(10, TimeUnit.SECONDS).removedAt()).isEqualTo(cutoff);
            assertThat(fresh(() -> accommodationVersions(other))).isZero();
            proceed.countDown();
            expect(writer.get(10, TimeUnit.SECONDS), 200);
            assertThat(waiting.get(10, TimeUnit.SECONDS).outcome()).isEqualTo(AccommodationRetentionService.Outcome.PENDING);
            assertThat(fresh(() -> accommodationVersions(exam))).isEqualTo(2);
        } finally {
            proceed.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void accommodationCommandsBindTheExactPublicationAndRecheckAuthorityOnReplay() throws Exception {
        var teacher = accommodationManager();
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var outsider = persona("ASSIGNMENT_MANAGE_ACCOMMODATIONS");
        var exam = publishFormalExam(teacher, List.of(learner), 0);
        var path = accommodationPath(exam);
        var input = accommodationGrant(exam, learner);
        var key = UUID.randomUUID();
        try {
            CLOCK.at(exam.close().minusSeconds(7200));
            expect(command(null, path, key, input), 401);
            expect(command(outsider, path, key, input), 404);
            expect(command(teacher, path, key, input.deepCopy().put("learnerId", outsider.id().toString())), 404);
            expect(command(teacher, path, key, input.deepCopy().put("expectedVersion", exam.version() + 1)), 409);
            expect(command(teacher, path, key, input.deepCopy().put("expiresAt", input.path("effectiveFrom").asText())), 400);
            expect(command(teacher, path, key, input.deepCopy().put("effectiveFrom", exam.close().toString())
                    .put("expiresAt", exam.close().plusSeconds(60).toString())), 422);
            var rejected = body(command(teacher, path, key, input.deepCopy().put("notes", "private-do-not-store")), 400);
            assertThat(rejected.toString()).doesNotContain("private-do-not-store");
            assertThat(accommodationVersions(exam)).isZero();

            var first = body(command(teacher, path, key, input), 200);
            var grant = uuid(first, "grantId");
            assertThat(first.path("version").asLong()).isOne();
            assertThat(first.path("state").asText()).isEqualTo("GRANTED");
            assertThat(first.size()).isEqualTo(3);
            assertThat(body(command(teacher, path, key, input), 200)).isEqualTo(first);
            expect(command(teacher, path, key, input.deepCopy().put("code", "EXTRA_TIME_100")), 409);
            expect(command(teacher, path, UUID.randomUUID(), input), 409);
            expect(command(outsider, path + "/" + grant + "/revoke", UUID.randomUUID(), accommodationRevoke(1)), 404);

            var supersede = path + "/" + grant + "/supersede";
            var replacement = accommodationReplacement(exam);
            var replaced = body(command(teacher, supersede, UUID.randomUUID(), replacement), 200);
            assertThat(uuid(replaced, "grantId")).isEqualTo(grant);
            assertThat(replaced.path("version").asLong()).isEqualTo(2);
            var revokePath = path + "/" + grant + "/revoke";
            expect(command(teacher, revokePath, UUID.randomUUID(), accommodationRevoke(1)), 409);
            var revokeKey = UUID.randomUUID();
            var revoked = body(command(teacher, revokePath, revokeKey, accommodationRevoke(2)), 200);
            assertThat(revoked.path("version").asLong()).isEqualTo(3);
            assertThat(revoked.path("state").asText()).isEqualTo("REVOKED");
            assertThat(body(command(teacher, revokePath, revokeKey, accommodationRevoke(2)), 200)).isEqualTo(revoked);
            expect(command(teacher, revokePath, UUID.randomUUID(), accommodationRevoke(3)), 409);
            assertThat(body(command(teacher, path, key, input), 200)).isEqualTo(first);

            assertThat(sql.queryForList("""
                    SELECT CONCAT(grant_version, ':', operation, ':', overlay_code) FROM assignment_accommodation_grant_versions
                    WHERE assignment_id=UUID_TO_BIN(?) AND publication_id=UUID_TO_BIN(?) AND quiz_revision_id=UUID_TO_BIN(?)
                      AND learner_id=UUID_TO_BIN(?) AND actor_id=UUID_TO_BIN(?) AND organization_id IS NULL
                    ORDER BY grant_version
                    """, String.class, exam.assignment().toString(), exam.launch().path("publicationId").asText(),
                    exam.revision().toString(), learner.id().toString(), teacher.id().toString()))
                    .containsExactly("1:GRANT:EXTRA_TIME_50", "2:SUPERSEDE:EXTRA_TIME_25", "3:REVOKE:EXTRA_TIME_25");
            assertThat(sql.queryForObject("""
                    SELECT COUNT(*) FROM execution_audit_fact WHERE resource_id=UUID_TO_BIN(?)
                      AND operation='CHANGE_ACCOMMODATION' AND resource_type='ACCOMMODATION'
                    """, Long.class, grant.toString())).isEqualTo(3);
            assertThat(formalLearnerBindings(exam, learner)).isZero();
            assertThat(allowanceAdjustmentCount(exam)).isZero();
            assertThat(sql.update("""
                    UPDATE fixture_scenario_assignment SET current_access=FALSE
                    WHERE assignment_id=UUID_TO_BIN(?) AND member_id=UUID_TO_BIN(?)
                    """, exam.assignment().toString(), learner.id().toString())).isOne();
            expect(command(teacher, path, key, input), 404);
            assertThat(sql.update("""
                    DELETE rp FROM role_permissions rp JOIN permissions p ON p.permission_id=rp.permission_id
                    JOIN user_roles ur ON ur.role_id=rp.role_id
                    WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name='ASSIGNMENT_MANAGE_ACCOMMODATIONS'
                    """, teacher.id().toString())).isOne();
            assertThat(sql.update("""
                    UPDATE fixture_scenario_assignment SET teacher=UUID_TO_BIN(?)
                    WHERE assignment_id=UUID_TO_BIN(?) AND teacher=UUID_TO_BIN(?)
                    """, outsider.id().toString(), exam.assignment().toString(), teacher.id().toString())).isOne();
            expect(command(teacher, path, key, input), 404);
            assertThat(sql.update("""
                    UPDATE fixture_scenario_assignment SET teacher=UUID_TO_BIN(?), current_access=TRUE
                    WHERE assignment_id=UUID_TO_BIN(?) AND teacher=UUID_TO_BIN(?)
                    """, teacher.id().toString(), exam.assignment().toString(), outsider.id().toString())).isOne();
            expect(command(teacher, path, key, input), 403);
            assertThat(accommodationVersions(exam)).isEqualTo(3);
        } finally {
            CLOCK.at(null);
        }
    }

    @Test
    void accommodationCommandsRequireGrantWindowsToOverlapExamOpening() throws Exception {
        var teacher = accommodationManager();
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var opens = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(120);
        var exam = publishFormalExam(teacher, List.of(learner), 0, opens);
        var path = accommodationPath(exam);
        var starts = opens.minusSeconds(120).toString();
        var input = accommodationGrant(exam, learner).put("effectiveFrom", starts)
                .put("expiresAt", opens.plusSeconds(60).toString());
        var grantKey = UUID.randomUUID();
        try {
            CLOCK.at(opens.minusSeconds(180));
            for (var expiry : List.of(opens.minusSeconds(60), opens)) {
                var key = UUID.randomUUID();
                expect(command(teacher, path, key, input.deepCopy().put("expiresAt", expiry.toString())), 422);
                assertThat(fresh(() -> adjustmentAuditCount(key))).isZero();
            }
            assertThat(fresh(() -> accommodationVersions(exam))).isZero();

            var granted = body(command(teacher, path, grantKey, input), 200);
            var grant = uuid(granted, "grantId");
            var grantPath = path + "/" + grant;
            var replacement = accommodationReplacement(exam).put("effectiveFrom", starts)
                    .put("expiresAt", opens.plusSeconds(60).toString());
            for (var expiry : List.of(opens.minusSeconds(60), opens)) {
                var key = UUID.randomUUID();
                expect(command(teacher, grantPath + "/supersede", key,
                        replacement.deepCopy().put("expiresAt", expiry.toString())), 422);
                assertThat(fresh(() -> adjustmentAuditCount(key))).isZero();
            }
            assertThat(fresh(() -> sql.queryForList("""
                    SELECT CONCAT(grant_version, ':', overlay_code) FROM assignment_accommodation_grant_versions
                    WHERE assignment_id=UUID_TO_BIN(?) AND grant_id=UUID_TO_BIN(?)
                    """, String.class, exam.assignment().toString(), grant.toString()))).containsExactly("1:EXTRA_TIME_50");

            var replacementKey = UUID.randomUUID();
            var replaced = body(command(teacher, grantPath + "/supersede", replacementKey, replacement), 200);
            assertThat(replaced.path("version").asLong()).isEqualTo(2);
            CLOCK.at(opens.plusSeconds(90));
            assertThat(body(command(teacher, path, grantKey, input), 200)).isEqualTo(granted);
            assertThat(body(command(teacher, grantPath + "/supersede", replacementKey, replacement), 200)).isEqualTo(replaced);
            assertThat(body(command(teacher, grantPath + "/revoke", UUID.randomUUID(), accommodationRevoke(2)), 200)
                    .path("state").asText()).isEqualTo("REVOKED");
            assertThat(fresh(() -> accommodationVersions(exam))).isEqualTo(3);
        } finally {
            CLOCK.at(null);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"DEBUG", "TRACE"})
    void accommodationCommandsProtectRealGrantIdsInMvcAndAuthenticationDiagnostics(String level) throws Exception {
        var teacher = accommodationManager();
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(teacher, List.of(learner), 0);
        var path = accommodationPath(exam);
        var mvcLevel = Level.toLevel(level);
        try (var dispatcher = new DiagnosticCapture("org.springframework.test.web.servlet.TestDispatcherServlet", mvcLevel);
             var handler = new DiagnosticCapture("org.springframework.web.method.HandlerMethod", mvcLevel);
             var responses = new DiagnosticCapture("org.springframework.web.servlet.mvc.method.annotation.HttpEntityMethodProcessor", mvcLevel);
             var jwt = new DiagnosticCapture("uk.gegc.quizmaker.features.auth.infra.security.JwtAuthenticationFilter", Level.WARN)) {
            CLOCK.at(exam.close().minusSeconds(7200));
            var granted = body(command(teacher, path, UUID.randomUUID(), accommodationGrant(exam, learner)), 200);
            var grant = uuid(granted, "grantId").toString();
            var grantPath = path + "/" + grant;
            var replaced = body(command(teacher, path + "/" + grant.toUpperCase(Locale.ROOT) + "/supersede",
                    UUID.randomUUID(), accommodationReplacement(exam)), 200);
            assertThat(replaced.path("grantId").asText()).isEqualTo(grant);
            expect(request(teacher, get(grantPath), null), 200);
            expect(request(teacher, get(path).queryParam("learnerId", learner.id().toString()), null), 200);
            String invalidCursor = "a".repeat(64);
            expect(request(teacher, get(path).queryParam("cursor", invalidCursor), null), 400);
            var conflict = body(command(teacher, grantPath + "/revoke", UUID.randomUUID(), accommodationRevoke(1)), 409);
            assertThat(conflict.path("instance").asText()).isEqualTo(grantPath + "/revoke");
            var invalidBearer = "Bearer invalid-accommodation-probe";
            var unauthorized = body(request(null, post(grantPath + "/revoke").header("Authorization", invalidBearer)
                    .header("Idempotency-Key", UUID.randomUUID().toString()), accommodationRevoke(2)), 401);
            assertThat(unauthorized.path("instance").asText()).isEqualTo(grantPath + "/revoke");
            var revoked = body(command(teacher, grantPath + "/revoke", UUID.randomUUID(), accommodationRevoke(2)), 200);
            assertThat(revoked.path("state").asText()).isEqualTo("REVOKED");

            expect(request(null, get("/api/v1/auth/me").header("Authorization", invalidBearer), null), 401);
            expect(request(null, get("/api/v1/health"), null), 200);
            assertThat(dispatcher.text()).contains("Completed 200 OK");
            if (mvcLevel == Level.TRACE) assertThat(handler.text()).contains("Arguments: []");
            assertThat(responses.text()).contains("AccommodationGrantAcknowledgement[redacted]",
                    "AccommodationGrantView[redacted]", "AccommodationGrantPage[redacted]");
            for (var captured : List.of(dispatcher, handler, responses, jwt)) {
                assertThat(captured.text()).doesNotContain(learner.id().toString(), invalidCursor);
            }
            assertThat(jwt.text()).contains("Invalid access token", "/api/v1/auth/me");
            assertThat(List.of(dispatcher, handler, responses, jwt).stream()
                    .noneMatch(capture -> capture.text().toLowerCase(Locale.ROOT).contains(grant)))
                    .as("The persisted grant ID stays out of DEBUG, TRACE and WARN events").isTrue();
        } finally {
            CLOCK.at(null);
        }
    }

    @Test
    void accommodationCommandsRollbackTheWrittenVersionAndAuditTogether() throws Exception {
        var teacher = accommodationManager();
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(teacher, List.of(learner), 0);
        var path = accommodationPath(exam);
        var key = UUID.randomUUID();
        var reached = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            CLOCK.at(exam.close().minusSeconds(7200));
            var input = accommodationGrant(exam, learner);
            doAnswer(invocation -> {
                assertThat(accommodationVersions(exam)).isOne();
                invocation.callRealMethod();
                assertThat(adjustmentAuditCount(key)).isOne();
                reached.set(true);
                throw new ExecutionAuditException(ExecutionAuditException.Reason.UNAVAILABLE);
            }).when(executionAudit).record(argThat(fact -> fact != null && key.equals(fact.correlationId())));
            expect(command(teacher, path, key, input), 503);
            assertThat(reached).isTrue();
            assertThat(fresh(() -> accommodationVersions(exam))).isZero();
            assertThat(fresh(() -> adjustmentAuditCount(key))).isZero();
            doCallRealMethod().when(executionAudit).record(argThat(fact -> fact != null && key.equals(fact.correlationId())));

            var committed = body(command(teacher, path, key, input), 200);
            assertThat(body(command(teacher, path, key, input), 200)).isEqualTo(committed);
            assertThat(fresh(() -> accommodationVersions(exam))).isOne();
            assertThat(fresh(() -> adjustmentAuditCount(key))).isOne();
        } finally {
            CLOCK.at(null);
        }
    }

    @Test
    void accommodationCommandsSerializeReplacementAgainstRevocationAndAllowPeerProgress() throws Exception {
        var teacher = accommodationManager();
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var peer = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(teacher, List.of(learner, peer), 0);
        var path = accommodationPath(exam);
        var key = UUID.randomUUID();
        var reached = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var holder = new AtomicLong();
        var workers = Executors.newFixedThreadPool(4);
        try {
            CLOCK.at(exam.close().minusSeconds(7200));
            var first = body(command(teacher, path, UUID.randomUUID(), accommodationGrant(exam, learner)), 200);
            var grantPath = path + "/" + uuid(first, "grantId");
            doAnswer(invocation -> {
                holder.set(sql.queryForObject("SELECT CONNECTION_ID()", Long.class));
                reached.countDown();
                assertThat(proceed.await(35, TimeUnit.SECONDS)).isTrue();
                return invocation.callRealMethod();
            }).when(executionAudit).record(argThat(fact -> fact != null && key.equals(fact.correlationId())));
            var revoke = accommodationRevoke(1);
            var winner = workers.submit(() -> command(teacher, grantPath + "/revoke", key, revoke));
            assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
            var stale = workers.submit(() -> command(teacher, grantPath + "/supersede", UUID.randomUUID(),
                    accommodationReplacement(exam)));
            var replay = workers.submit(() -> command(teacher, grantPath + "/revoke", key, revoke));
            awaitDeadlineWaiters(holder.get(), "attempt_formal_assignment_allowance_guard", 2);
            var independent = workers.submit(() -> command(teacher, path, UUID.randomUUID(), accommodationGrant(exam, peer)));
            assertThat(body(independent.get(12, TimeUnit.SECONDS), 200).path("version").asLong()).isOne();
            assertThat(fresh(() -> accommodationVersions(exam))).isEqualTo(2);

            proceed.countDown();
            var revoked = body(winner.get(12, TimeUnit.SECONDS), 200);
            assertThat(body(replay.get(12, TimeUnit.SECONDS), 200)).isEqualTo(revoked);
            expect(stale.get(12, TimeUnit.SECONDS), 409);
            assertThat(revoked.path("state").asText()).isEqualTo("REVOKED");
            assertThat(revoked.path("version").asLong()).isEqualTo(2);
            assertThat(fresh(() -> accommodationVersions(exam))).isEqualTo(3);
            assertThat(fresh(() -> adjustmentAuditCount(key))).isOne();
        } finally {
            proceed.countDown();
            workers.shutdownNow();
            try { assertThat(workers.awaitTermination(20, TimeUnit.SECONDS)).isTrue(); }
            finally { CLOCK.at(null); }
        }
    }

    @Test
    void accommodationReadsReturnOnlyCurrentMetadataWithScopedDurableAudit() throws Exception {
        var teacher = accommodationManager();
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var outsider = persona("ASSIGNMENT_MANAGE_ACCOMMODATIONS");
        var exam = publishFormalExam(teacher, List.of(learner), 0);
        var path = accommodationPath(exam);
        try {
            CLOCK.at(exam.close().minusSeconds(7200));
            expect(request(null, get(path), null), 401);
            var empty = body(request(teacher, get(path), null), 200);
            assertThat(empty).isEqualTo(json.readTree("{\"items\":[]}"));
            var grant = uuid(body(command(teacher, path, UUID.randomUUID(), accommodationGrant(exam, learner)), 200), "grantId");
            var detail = path + "/" + grant;
            var first = request(teacher, get(detail), null);
            var view = body(first, 200);
            assertThat(first.getResponse().getHeader("Cache-Control")).contains("no-store");
            var expected = accommodationGrant(exam, learner);
            expected.remove(List.of("expectedVersion", "reason"));
            expected.put("grantId", grant.toString()).put("version", 1).put("state", "GRANTED");
            assertThat(view).isEqualTo(expected);
            var list = request(teacher, get(path).queryParam("learnerId", learner.id().toString()), null);
            assertThat(body(list, 200).at("/items/0")).isEqualTo(view);
            assertThat(list.getResponse().getHeader("Cache-Control")).contains("no-store");
            expect(command(teacher, detail + "/supersede", UUID.randomUUID(), accommodationReplacement(exam)), 200);
            expected.put("version", 2).put("code", "EXTRA_TIME_25");
            assertThat(body(request(teacher, get(detail), null), 200)).isEqualTo(expected);
            expect(command(teacher, detail + "/revoke", UUID.randomUUID(), accommodationRevoke(2)), 200);
            expected.put("version", 3).put("state", "REVOKED");
            assertThat(body(request(teacher, get(detail), null), 200)).isEqualTo(expected);
            assertThat(readAudit(teacher, grant, "READ_ACCOMMODATION", "ACCESSED")).isEqualTo(3);
            assertThat(readAudit(teacher, exam.assignment(), "LIST_ACCOMMODATIONS", "ACCESSED")).isEqualTo(2);

            var denied = grantProblem(request(outsider, get(detail), null), 404);
            assertThat(grantProblem(request(outsider, get(path + "/" + UUID.randomUUID()), null), 404)).isEqualTo(denied);
            assertThat(grantProblem(request(teacher, get(path + "/" + UUID.randomUUID()), null), 404)).isEqualTo(denied);
            assertThat(grantProblem(request(learner, get(detail), null), 404)).isEqualTo(denied);
            assertThat(grantProblem(request(learner, get(path), null), 404)).isEqualTo(denied);
            assertThat(grantProblem(request(teacher, get(path).queryParam("learnerId", outsider.id().toString()), null), 404))
                    .isEqualTo(denied);
            assertThat(readAudit(outsider, exam.assignment(), "READ_ACCOMMODATION", "DENIED")).isEqualTo(2);
            assertThat(readAudit(learner, exam.assignment(), "LIST_ACCOMMODATIONS", "DENIED")).isOne();
            assertThat(readAudit(outsider, grant, "READ_ACCOMMODATION", "DENIED")).isZero();
            assertThat(sql.update("""
                    UPDATE fixture_scenario_assignment SET organization_id=UUID_TO_BIN(?)
                    WHERE assignment_id=UUID_TO_BIN(?)
                    """, UUID.randomUUID().toString(), exam.assignment().toString())).isOne();
            assertThat(grantProblem(request(teacher, get(detail), null), 404)).isEqualTo(denied);
            assertThat(sql.update("""
                    UPDATE fixture_scenario_assignment SET organization_id=NULL WHERE assignment_id=UUID_TO_BIN(?)
                    """, exam.assignment().toString())).isOne();
            expect(request(teacher, get(path), null), 200);
            assertThat(sql.update("""
                    UPDATE fixture_scenario_assignment SET current_access=FALSE
                    WHERE assignment_id=UUID_TO_BIN(?) AND member_id=UUID_TO_BIN(?)
                    """, exam.assignment().toString(), learner.id().toString())).isOne();
            assertThat(grantProblem(request(teacher, get(detail), null), 404)).isEqualTo(denied);
            assertThat(grantProblem(request(teacher, get(path), null), 404)).isEqualTo(denied);
            assertThat(readAudit(teacher, grant, "READ_ACCOMMODATION", "ACCESSED")).isEqualTo(3);
            assertThat(accommodationVersions(exam)).isEqualTo(3);
            assertThat(formalLearnerBindings(exam, learner)).isZero();
        } finally {
            CLOCK.at(null);
        }
    }

    @Test
    void accommodationReadsPageByStableGrantIdAcrossReplacementAndRevocationWithBoundedSql() throws Exception {
        var teacher = accommodationManager();
        var roster = List.of(persona("ATTEMPT_CREATE"), persona("ATTEMPT_CREATE"), persona("ATTEMPT_CREATE"));
        var exam = publishFormalExam(teacher, roster, 0);
        var path = accommodationPath(exam);
        try {
            CLOCK.at(exam.close().minusSeconds(7200));
            var ids = new ArrayList<String>();
            var counts = new ArrayList<Long>();
            for (var learner : roster) {
                var created = body(command(teacher, path, UUID.randomUUID(), accommodationGrant(exam, learner)), 200);
                ids.add(created.path("grantId").asText());
                if (ids.size() == 1 || ids.size() == roster.size()) {
                    var caller = new TransactionTemplate(transactions);
                    caller.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
                    caller.executeWithoutResult(status -> {
                        var observer = admin();
                        long connection = sql.queryForObject("SELECT CONNECTION_ID()", Long.class);
                        long before = statementCount(observer, connection);
                        try {
                            var result = body(request(teacher, get(path), null), 200);
                            counts.add(statementCount(observer, connection) - before);
                            assertThat(result.path("items")).hasSize(ids.size());
                        } catch (Exception failure) {
                            throw new AssertionError("Grant page failed", failure);
                        }
                        status.setRollbackOnly();
                    });
                }
            }
            assertThat(counts).hasSize(2).containsOnly(counts.get(0));
            assertThat(counts.get(0)).isPositive();
            assertThat(readAudit(teacher, exam.assignment(), "LIST_ACCOMMODATIONS", "ACCESSED")).isZero();

            ids.sort(String::compareTo);
            var first = body(request(teacher, get(path).queryParam("limit", "1"), null), 200);
            assertThat(first.at("/items/0/grantId").asText()).isEqualTo(ids.get(0));
            var cursor = first.path("nextCursor").asText();
            assertThat(cursor).hasSize(64);
            expect(command(teacher, path + "/" + ids.get(0) + "/revoke", UUID.randomUUID(), accommodationRevoke(1)), 200);
            expect(command(teacher, path + "/" + ids.get(1) + "/supersede", UUID.randomUUID(), accommodationReplacement(exam)), 200);
            var rest = body(request(teacher, get(path).queryParam("cursor", cursor), null), 200);
            assertThat(rest.path("items")).extracting(item -> item.path("grantId").asText())
                    .containsExactly(ids.get(1), ids.get(2));
            assertThat(rest.at("/items/0/version").asLong()).isEqualTo(2);
            assertThat(rest.at("/items/0/code").asText()).isEqualTo("EXTRA_TIME_25");
            assertThat(rest.has("nextCursor")).isFalse();
            var refreshed = body(request(teacher, get(path), null), 200);
            assertThat(refreshed.path("items")).hasSize(3);
            assertThat(refreshed.at("/items/0/state").asText()).isEqualTo("REVOKED");
            var filtered = body(request(teacher, get(path).queryParam("learnerId", roster.get(0).id().toString()), null), 200);
            assertThat(filtered.path("items")).hasSize(1);
            assertThat(filtered.at("/items/0/learnerId").asText()).isEqualTo(roster.get(0).id().toString());

            String tampered = (cursor.startsWith("A") ? "B" : "A") + cursor.substring(1);
            for (var invalid : List.of(get(path).queryParam("cursor", tampered),
                    get(path).queryParam("cursor", cursor).queryParam("learnerId", roster.get(0).id().toString()),
                    get(path).queryParam("limit", "51"), get(path).queryParam("limit", "0"),
                    get(path).queryParam("limit", "1", "2"), get(path).queryParam("learnerId", "invalid"),
                    get(path).queryParam("owner", "unknown"), get(path + "/" + ids.get(0)).queryParam("limit", "2"))) {
                grantProblem(request(teacher, invalid, null), 400);
            }
            assertThat(sql.update("""
                    DELETE rp FROM role_permissions rp JOIN permissions p ON p.permission_id=rp.permission_id
                    JOIN user_roles ur ON ur.role_id=rp.role_id
                    WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name='ASSIGNMENT_MANAGE_ACCOMMODATIONS'
                    """, teacher.id().toString())).isOne();
            grantProblem(request(teacher, get(path).queryParam("cursor", cursor), null), 404);
            grantProblem(request(teacher, get(path + "/" + ids.get(0)), null), 404);
            assertThat(accommodationVersions(exam)).isEqualTo(5);
        } finally {
            CLOCK.at(null);
        }
    }

    @Test
    void accommodationPagesExamineOnlyTheRequestedRangeAcrossAssignments(TestReporter reporter) throws Exception {
        var teacher = accommodationManager();
        var learner = persona("ATTEMPT_CREATE");
        var peer = persona("ATTEMPT_CREATE");
        var roster = List.of(learner, peer);
        var exams = new ArrayList<>(List.of(publishFormalExam(teacher, roster, 0), publishFormalExam(teacher, roster, 0)));
        exams.sort(java.util.Comparator.comparing(exam -> exam.assignment().toString()));
        var last = exams.get(1);
        var publication = uuid(last.launch(), "publicationId");
        var current = republishForAccommodationRead(teacher, last);
        var grants = beans.getBean(AssignmentAccommodationRepository.class);
        var observer = admin();
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            // Two assignments in PK order, each with 2,048 grants and two versions per grant.
            // Only the final grant belongs to the filtered learner.
            assertThat(sql.update("""
                    INSERT INTO assignment_accommodation_grant_versions (
                        assignment_id, publication_id, quiz_revision_id, learner_id, grant_id, grant_version,
                        actor_id, command_id, command_fingerprint, operation, overlay_version, overlay_code,
                        effective_from, expires_at, reason_code, recorded_at)
                    WITH RECURSIVE seq(i) AS (SELECT 0 UNION ALL SELECT i+1 FROM seq WHERE i<63),
                        slots(n) AS (SELECT 1+a.i+64*b.i FROM seq a CROSS JOIN seq b WHERE b.i<32),
                        versions(k) AS (SELECT 1 UNION ALL SELECT 2)
                    SELECT v.assignment_id, v.id, v.quiz_revision_id, UUID_TO_BIN(IF(n=2048,?,?)),
                        UNHEX(LPAD(HEX(n),32,'0')), k, v.owner_id, UNHEX(LPAD(HEX(2*n+k),32,'0')),
                        REPEAT('a',64), IF(k=1,'GRANT','SUPERSEDE'), 1, IF(k=1,'EXTRA_TIME_50','EXTRA_TIME_25'),
                        v.closes_at - INTERVAL (2049-n) SECOND, v.closes_at - INTERVAL (2048-n) SECOND,
                        'APPROVED_ADJUSTMENT', v.recorded_at
                    FROM assignment_versions v CROSS JOIN slots CROSS JOIN versions
                    WHERE v.id IN (UUID_TO_BIN(?),UUID_TO_BIN(?))
                    """, learner.id().toString(), peer.id().toString(), exams.get(0).launch().path("publicationId").asText(),
                    publication.toString())).isEqualTo(8192);

            long connection = sql.queryForObject("SELECT CONNECTION_ID()", Long.class);
            for (int offset : List.of(0, 20)) {
                UUID cursor = offset == 0 ? null : new UUID(0, offset);
                long before = examinedRows(observer, connection);
                long advances = indexAdvances(observer, connection);
                var page = grants.forManagement(last.assignment(), publication, null, null, cursor, 21);
                long examined = examinedRows(observer, connection) - before;
                assertThat(indexAdvances(observer, connection) - advances).isBetween(1L, 512L);
                assertThat(page).hasSize(21);
                for (int i = 0; i < page.size(); i++) {
                    assertThat(page.get(i).grantId()).isEqualTo(new UUID(0, offset + i + 1));
                    assertThat(page.get(i).version()).isEqualTo(2);
                }
                reporter.publishEntry("pageRowsExaminedAfter" + offset, Long.toString(examined));
                // Includes history validation and derived tables. Allow plan variation but reject
                // a scan of either assignment or a walk from the start of the index.
                assertThat(examined).isBetween(21L, 512L);
            }
            long before = examinedRows(observer, connection);
            long advances = indexAdvances(observer, connection);
            var filtered = grants.forManagement(last.assignment(), publication, learner.id(), null, null, 21);
            long examined = examinedRows(observer, connection) - before;
            assertThat(indexAdvances(observer, connection) - advances).isBetween(1L, 64L);
            assertThat(filtered).singleElement().satisfies(grant -> assertThat(grant.grantId()).isEqualTo(new UUID(0, 2048)));
            reporter.publishEntry("filteredRowsExamined", Long.toString(examined));
            assertThat(examined).isBetween(1L, 64L);

            // SUM_ROWS_EXAMINED can miss index entries discarded by the publication filter.
            // Count index advances to catch a walk over the 4,096 historical versions.
            before = indexAdvances(observer, connection);
            assertThat(grants.forManagement(last.assignment(), current, null, null, null, 21)).isEmpty();
            long emptyAdvances = indexAdvances(observer, connection) - before;
            reporter.publishEntry("emptyPublicationIndexAdvances", Long.toString(emptyAdvances));
            assertThat(emptyAdvances).isBetween(0L, 16L);

            var scope = new AccommodationOverlay.Scope(null, current, last.revision(), learner.id());
            var terms = new AssignmentAccommodation.Terms(AccommodationOverlay.Code.EXTRA_TIME_50,
                    last.close().minusSeconds(600), last.close().minusSeconds(30));
            var grant = new AssignmentAccommodation.Version(UUID.randomUUID(), 1, last.assignment(), scope,
                    AccommodationOverlay.VERSION, AssignmentAccommodation.Operation.GRANT, terms);
            grants.append(grant, teacher.id(), UUID.randomUUID(), "b".repeat(64),
                    AssignmentAccommodation.ReasonCode.APPROVED_ADJUSTMENT, Instant.now());
            before = indexAdvances(observer, connection);
            assertThat(grants.forManagement(last.assignment(), current, null, null, null, 21)).containsExactly(grant);
            long singleAdvances = indexAdvances(observer, connection) - before;
            reporter.publishEntry("singleGrantPublicationIndexAdvances", Long.toString(singleAdvances));
            assertThat(singleAdvances).isBetween(1L, 64L);
        });
    }

    private UUID republishForAccommodationRead(Persona teacher, FormalExam exam) throws Exception {
        var path = "/api/v1/assignments/" + exam.assignment();
        var draft = body(request(teacher, get(path + "/draft"), null), 200);
        var configuration = draft.path("configuration");
        ((ObjectNode) configuration.path("availability")).put("closesAt", exam.close().minusSeconds(30).toString());
        var update = json.createObjectNode().put("expectedVersion", draft.path("version").asLong())
                .put("commandId", UUID.randomUUID().toString()).set("configuration", configuration);
        var saved = body(request(teacher, put(path + "/draft"), update), 200);
        var published = body(command(teacher, path + "/publish", UUID.randomUUID(),
                json.createObjectNode().put("expectedVersion", saved.path("version").asLong())), 200);
        UUID current = uuid(published, "publicationId");
        assertThat(current).isNotEqualTo(uuid(exam.launch(), "publicationId"));
        return current;
    }

    private static long indexAdvances(JdbcTemplate observer, long connection) {
        return observer.queryForObject("""
                SELECT CAST(s.VARIABLE_VALUE AS UNSIGNED)
                FROM performance_schema.threads t JOIN performance_schema.status_by_thread s USING (THREAD_ID)
                WHERE t.PROCESSLIST_ID=? AND s.VARIABLE_NAME='Handler_read_next'
                """, Long.class, connection);
    }

    private static long examinedRows(JdbcTemplate observer, long connection) {
        return observer.queryForObject("""
                SELECT e.SUM_ROWS_EXAMINED
                FROM performance_schema.threads t
                JOIN performance_schema.events_statements_summary_by_thread_by_event_name e USING (THREAD_ID)
                WHERE t.PROCESSLIST_ID=? AND e.EVENT_NAME='statement/sql/select'
                """, Long.class, connection);
    }

    @Test
    void accommodationReadsFailClosedAfterOutboxWriteAndOnBrokenVersionChain() throws Exception {
        var teacher = accommodationManager();
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(teacher, List.of(learner), 0);
        var path = accommodationPath(exam);
        try {
            CLOCK.at(exam.close().minusSeconds(7200));
            var grant = uuid(body(command(teacher, path, UUID.randomUUID(), accommodationGrant(exam, learner)), 200), "grantId");
            var detail = path + "/" + grant;
            var incompatible = new TransactionTemplate(transactions);
            incompatible.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
            assertThatThrownBy(() -> incompatible.executeWithoutResult(status -> {
                try {
                    grantProblem(request(teacher, get(detail), null), 503);
                } catch (Exception failure) {
                    throw new AssertionError("Expected an incompatible grant read to fail closed", failure);
                }
                assertThat(status.isRollbackOnly()).isTrue();
            })).isInstanceOf(org.springframework.transaction.UnexpectedRollbackException.class);
            var reached = new AtomicLong();
            faults.scenarioAuditCheckpoint = () -> {
                assertThat(sql.queryForObject("""
                        SELECT COUNT(*) FROM execution_audit_fact f JOIN execution_audit_delivery d USING (fact_id)
                        WHERE f.resource_id IN (UUID_TO_BIN(?),UUID_TO_BIN(?)) AND f.operation='READ_ACCOMMODATION'
                        """, Integer.class, grant.toString(), exam.assignment().toString())).isOne();
                reached.incrementAndGet();
                throw new ExecutionAuditException(ExecutionAuditException.Reason.UNAVAILABLE);
            };
            grantProblem(request(teacher, get(detail), null), 503);
            grantProblem(request(learner, get(detail), null), 503);
            assertThat(reached.get()).isEqualTo(2);
            assertThat(readAudit(teacher, grant, "READ_ACCOMMODATION", "ACCESSED")).isZero();
            assertThat(readAudit(learner, exam.assignment(), "READ_ACCOMMODATION", "DENIED")).isZero();
            faults.scenarioAuditCheckpoint = null;
            expect(request(teacher, get(detail), null), 200);
            expect(request(learner, get(detail), null), 404);
            assertThat(readAudit(teacher, grant, "READ_ACCOMMODATION", "ACCESSED")).isOne();
            assertThat(readAudit(learner, exam.assignment(), "READ_ACCOMMODATION", "DENIED")).isOne();

            expect(command(teacher, detail + "/supersede", UUID.randomUUID(), accommodationReplacement(exam)), 200);
            assertThat(sql.update("""
                    DELETE FROM assignment_accommodation_grant_versions
                    WHERE assignment_id=UUID_TO_BIN(?) AND grant_id=UUID_TO_BIN(?) AND grant_version=1
                    """, exam.assignment().toString(), grant.toString())).isOne();
            grantProblem(request(teacher, get(detail), null), 503);
            grantProblem(request(teacher, get(path), null), 503);
            assertThat(readAudit(teacher, grant, "READ_ACCOMMODATION", "ACCESSED")).isOne();
            assertThat(readAudit(teacher, exam.assignment(), "LIST_ACCOMMODATIONS", "ACCESSED")).isZero();
        } finally {
            faults.scenarioAuditCheckpoint = null;
            CLOCK.at(null);
        }
    }

    @Test
    void accommodationReadsHoldCurrentRosterAuthorityThroughAuditCommit() throws Exception {
        var teacher = accommodationManager();
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var peer = persona("ATTEMPT_CREATE");
        var exam = publishFormalExam(teacher, List.of(learner, peer), 0);
        var path = accommodationPath(exam);
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var holder = new AtomicLong();
        var workers = Executors.newFixedThreadPool(3);
        try {
            CLOCK.at(exam.close().minusSeconds(7200));
            var grant = uuid(body(command(teacher, path, UUID.randomUUID(), accommodationGrant(exam, learner)), 200), "grantId");
            var detail = path + "/" + grant;
            faults.scenarioAuditCheckpoint = () -> {
                holder.set(sql.queryForObject("SELECT CONNECTION_ID()", Long.class));
                reached.countDown();
                assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
            };
            var inspection = workers.submit(() -> request(teacher, get(detail), null));
            assertThat(reached.await(15, TimeUnit.SECONDS)).isTrue();
            var revoke = workers.submit(() -> fresh(() -> sql.update("""
                    UPDATE fixture_scenario_assignment SET current_access=FALSE
                    WHERE assignment_id=UUID_TO_BIN(?) AND member_id=UUID_TO_BIN(?)
                    """, exam.assignment().toString(), learner.id().toString())));
            awaitDeadlineWaiters(holder.get(), "fixture_scenario_assignment", 1);
            var independent = workers.submit(() -> fresh(() -> sql.update("""
                    UPDATE fixture_scenario_assignment SET current_access=FALSE
                    WHERE assignment_id=UUID_TO_BIN(?) AND member_id=UUID_TO_BIN(?)
                    """, exam.assignment().toString(), peer.id().toString())));
            assertThat(independent.get(8, TimeUnit.SECONDS)).isOne();
            assertThat(revoke.isDone()).isFalse();
            assertThat(readAudit(teacher, grant, "READ_ACCOMMODATION", "ACCESSED")).isZero();
            release.countDown();
            expect(inspection.get(15, TimeUnit.SECONDS), 200);
            assertThat(revoke.get(15, TimeUnit.SECONDS)).isOne();
            faults.scenarioAuditCheckpoint = null;
            grantProblem(request(teacher, get(detail), null), 404);
            assertThat(readAudit(teacher, grant, "READ_ACCOMMODATION", "ACCESSED")).isOne();
            assertThat(readAudit(teacher, exam.assignment(), "READ_ACCOMMODATION", "DENIED")).isOne();
        } finally {
            release.countDown();
            workers.shutdownNow();
            faults.scenarioAuditCheckpoint = null;
            CLOCK.at(null);
            assertThat(workers.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    private JsonNode grantProblem(MvcResult result, int status) throws Exception {
        var problem = (ObjectNode) body(result, status);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store");
        problem.remove(List.of("timestamp", "instance"));
        assertThat(problem.toString()).doesNotContain("learnerId", "grantId", "EXTRA_TIME", "SQL", "Exception");
        return problem;
    }

    private long readAudit(Persona actor, UUID target, String operation, String outcome) {
        return fresh(() -> sql.queryForObject("""
                SELECT COUNT(*) FROM execution_audit_fact f JOIN execution_audit_delivery d USING (fact_id)
                WHERE f.actor_id=UUID_TO_BIN(?) AND f.resource_id=UUID_TO_BIN(?) AND f.operation=? AND f.outcome=?
                  AND f.installation_id=UUID_TO_BIN(?) AND f.purpose='GOVERNANCE'
                """, Long.class, actor.id().toString(), target.toString(), operation, outcome, SCENARIO_INSTALLATION.toString()));
    }

    @Test
    void accommodationCommandsHaveOneDiscoverableOpenApiGroup() throws Exception {
        var spec = body(request(null, get("/v3/api-docs/accommodations"), null), 200);
        var assignments = body(request(null, get("/v3/api-docs/assignments"), null), 200);
        var full = body(request(null, get("/v3/api-docs"), null), 200);
        var base = "/api/v1/assignments/{assignmentId}/accommodation-grants";
        for (var path : List.of(base, base + "/{grantId}/supersede", base + "/{grantId}/revoke")) {
            var operation = spec.path("paths").path(path).path("post");
            var input = operation.at("/requestBody/content/application~1json");
            assertThat(input.path("examples").size()).as("named request example for %s", path).isOne();
            assertThat(matchesFormSchema(spec, input.path("schema"), input.path("examples").elements().next().path("value"), 0))
                    .isTrue();
            assertThat(operation.at("/responses/200/content/application~1json/schema/$ref").asText())
                    .endsWith("/AccommodationGrantAcknowledgement");
            assertThat(operation.at("/responses/409/content/application~1problem+json/schema/$ref").asText())
                    .endsWith("/ProblemDetail");
            assertThat(full.path("paths").path(path).path("post").path("operationId")).isEqualTo(operation.path("operationId"));
            assertThat(assignments.path("paths").has(path)).isFalse();
        }
        for (var path : List.of(base, base + "/{grantId}")) {
            var operation = spec.path("paths").path(path).path("get");
            var output = operation.at("/responses/200/content/application~1json");
            assertThat(output.path("schema").path("$ref").asText())
                    .endsWith(path.equals(base) ? "/AccommodationGrantPage" : "/AccommodationGrantView");
            assertThat(matchesFormSchema(spec, output.path("schema"), output.path("examples").elements().next().path("value"), 0))
                    .isTrue();
            for (int status : List.of(400, 401, 404, 503)) {
                assertThat(operation.at("/responses/" + status + "/content/application~1problem+json/schema/$ref").asText())
                        .endsWith("/ProblemDetail");
            }
            assertThat(full.path("paths").path(path).path("get").path("operationId")).isEqualTo(operation.path("operationId"));
            assertThat(assignments.path("paths").has(path)).isFalse();
        }
        assertThat(spec.path("paths").size()).isEqualTo(4);
        assertThat(body(request(null, get("/api/v1/api-summary"), null), 200).toString()).contains("/v3/api-docs/accommodations");
    }

    private Persona accommodationManager() {
        return author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH", "ASSIGNMENT_MANAGE_ACCOMMODATIONS");
    }

    private static String accommodationPath(FormalExam exam) {
        return "/api/v1/assignments/" + exam.assignment() + "/accommodation-grants";
    }

    private ObjectNode accommodationGrant(FormalExam exam, Persona learner) {
        return json.createObjectNode().put("expectedVersion", exam.version()).put("learnerId", learner.id().toString())
                .put("code", "EXTRA_TIME_50").put("effectiveFrom", exam.close().minusSeconds(5400).toString())
                .put("expiresAt", exam.close().toString()).put("reason", "APPROVED_ADJUSTMENT");
    }

    private ObjectNode accommodationReplacement(FormalExam exam) {
        return json.createObjectNode().put("expectedVersion", 1).put("code", "EXTRA_TIME_25")
                .put("effectiveFrom", exam.close().minusSeconds(5400).toString())
                .put("expiresAt", exam.close().toString()).put("reason", "ADMINISTRATIVE_CORRECTION");
    }

    private ObjectNode accommodationRevoke(long expectedVersion) {
        return json.createObjectNode().put("expectedVersion", expectedVersion).put("reason", "NO_LONGER_APPLICABLE");
    }

    private long accommodationVersions(FormalExam exam) {
        return sql.queryForObject("SELECT COUNT(*) FROM assignment_accommodation_grant_versions WHERE assignment_id=UUID_TO_BIN(?)",
                Long.class, exam.assignment().toString());
    }

    private UUID startFormal(Persona learner, FormalExam exam) throws Exception {
        return uuid(body(command(learner, exam.startPath(), UUID.randomUUID(), exam.launch()), 200), "attemptId");
    }

    @Test
    void formalDeadlineExtensionRejectsIncompleteTimingAndReconcilesElapsedAttemptsOnRetry() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH", "ASSIGNMENT_EXTEND_DEADLINE");
        var anna = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var boris = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var dina = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(teacher, List.of(anna, boris, dina), 0);
        var close = exam.close();
        var input = examExtension(exam);
        var route = "/api/v1/assignments/" + exam.assignment() + "/deadline-extensions";
        var key = UUID.randomUUID();
        var timing = beans.getBean(AttemptTimingRepository.class);
        var expiry = beans.getBean(AttemptExpiryService.class);
        try {
            CLOCK.at(close.minusSeconds(2100));
            var expired = startFormal(boris, exam);
            CLOCK.at(close.minusSeconds(1950));
            var unchanged = startFormal(dina, exam);
            CLOCK.at(close.minusSeconds(900));
            var open = startFormal(anna, exam);
            var original = fresh(() -> timing.read(expired).orElseThrow());

            CLOCK.at(close.minusSeconds(300));
            assertThat(sql.update("DELETE FROM attempt_timing WHERE attempt_id=UUID_TO_BIN(?)", expired.toString())).isOne();
            expect(command(teacher, route, key, input), 503);
            assertNoDeadlineWrites(exam, open);
            fresh(() -> { timing.insert(original); return null; });
            assertThat(sql.update("""
                    UPDATE attempt_timing SET duration_seconds=duration_seconds+1 WHERE attempt_id=UUID_TO_BIN(?)
                    """, expired.toString())).isOne();
            expect(command(teacher, route, key, input), 503);
            assertNoDeadlineWrites(exam, open);
            assertThat(sql.update("""
                    UPDATE attempt_timing SET duration_seconds=duration_seconds-1 WHERE attempt_id=UUID_TO_BIN(?)
                    """, expired.toString())).isOne();
            assertThat(sql.update("DELETE FROM attempt_expiry_work WHERE attempt_id=UUID_TO_BIN(?)", expired.toString())).isOne();

            var reached = new java.util.concurrent.atomic.AtomicBoolean();
            doAnswer(invocation -> {
                assertThat(adjustmentCount(exam)).isEqualTo(2);
                assertThat(expiryIndexDeadline(expired)).isEqualTo(original.effectiveDeadline());
                assertThat(expiryIndexDeadline(open)).isEqualTo(close.plusSeconds(900));
                reached.set(true);
                throw new ExecutionAuditException(ExecutionAuditException.Reason.UNAVAILABLE);
            }).when(executionAudit).record(argThat(fact -> fact != null && key.equals(fact.correlationId())));
            expect(command(teacher, route, key, input), 503);
            assertThat(reached).isTrue();
            assertNoDeadlineWrites(exam, open);
            assertThat(fresh(() -> expiryIndexDeadline(expired))).isNull();
            doCallRealMethod().when(executionAudit).record(argThat(fact -> fact != null && key.equals(fact.correlationId())));

            var committed = body(command(teacher, route, key, input), 200);
            assertThat(committed.path("activeAttemptOutcomes")).isEqualTo(json.readTree("""
                    {"extended":1,"unchanged":1,"pendingExpiry":1}
                    """));
            assertThat(attemptDeadline(anna, open)).isEqualTo(close.plusSeconds(900));
            assertThat(attemptDeadline(dina, unchanged)).isEqualTo(close.minusSeconds(150));
            assertThat(fresh(() -> expiryIndexDeadline(expired))).isEqualTo(original.effectiveDeadline());
            assertThat(fresh(() -> sql.queryForObject("SELECT COUNT(*) FROM attempt_submission WHERE attempt_id=UUID_TO_BIN(?)",
                    Long.class, expired.toString()))).isZero();

            var queue = beans.getBean(AttemptExpiryRepository.class);
            var after = new AttemptExpiryService.Cursor(original.effectiveDeadline().minus(1, ChronoUnit.MICROS),
                    new UUID(0, 0));
            assertThat(fresh(() -> queue.due(original.effectiveDeadline(), 100, after)))
                    .contains(new AttemptExpiryService.Cursor(original.effectiveDeadline(), expired));
            var done = expiry.expire(expired);
            assertThat(done.outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT submitted_at FROM attempt_submission WHERE id=UUID_TO_BIN(?) AND completion_cause='EXPIRY'
                    """, LocalDateTime.class, done.acknowledgement().resultId().toString())).toInstant(ZoneOffset.UTC))
                    .isEqualTo(original.effectiveDeadline());
            assertThat(body(command(teacher, route, key, input), 200)).isEqualTo(committed);
            registerFormalResult(done.acknowledgement().resultId());
        } finally {
            CLOCK.at(null);
        }
    }

    @Test
    void formalDeadlineExtensionPersistsTheNewWakeUpTimeOnFirstRegistration() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH", "ASSIGNMENT_EXTEND_DEADLINE");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(teacher, List.of(learner), 600);
        var close = exam.close();
        var due = close.plusSeconds(600);
        var newClose = close.plusSeconds(1800);
        var expiry = beans.getBean(AttemptExpiryService.class);
        var worker = beans.getBean(ScheduledResultReleaseService.class);
        var work = beans.getBean(ScheduledReleaseRepository.class);
        try {
            CLOCK.at(close.minusSeconds(3000));
            var attempt = startFormal(learner, exam);
            CLOCK.at(close.minusSeconds(900));
            var expired = expiry.expire(attempt);
            assertThat(expired.outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
            var submission = expired.acknowledgement().resultId();
            expect(command(teacher, "/api/v1/assignments/" + exam.assignment() + "/deadline-extensions",
                    UUID.randomUUID(), examExtension(exam)), 200);
            var first = registerFormalResult(submission);
            assertThat(first.dueAt()).isEqualTo(due);
            assertThat(first.nextAt()).isEqualTo(newClose);
            assertThat(fresh(() -> work.find(submission, false)).orElseThrow()).isEqualTo(first);
            assertThat(worker.registerFormalExam(submission, first.resultId())).isEqualTo(first);
            CLOCK.at(due);
            assertThat(fresh(() -> work.dueFormalExams(due, 100, null)))
                    .noneMatch(item -> item.submissionId().equals(submission));
            assertThat(worker.execute(submission).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.NOT_DUE);
            assertThat(fresh(() -> work.find(submission, false)).orElseThrow()).isEqualTo(first);
            var lag = metrics.summary("quizmaker.result.scheduled.release_lag_ms", "version", "1");
            var previousCount = lag.count();
            var previousTotal = lag.totalAmount();
            CLOCK.at(newClose);
            var published = worker.execute(submission);
            assertThat(published.outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
            assertThat(published.release().releasedAt()).isEqualTo(newClose);
            assertThat(lag.count()).isEqualTo(previousCount + 1);
            assertThat(lag.totalAmount()).isEqualTo(previousTotal);
            assertThat(fresh(() -> work.find(submission, false)).orElseThrow().dueAt()).isEqualTo(due);
            var replayed = worker.execute(submission);
            assertThat(replayed.outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.REPLAYED);
            assertThat(replayed.release()).isEqualTo(published.release());
            assertThat(lag.count()).isEqualTo(previousCount + 1);
        } finally {
            CLOCK.at(null);
        }
    }

    private ObjectNode examExtension(FormalExam exam) {
        return json.createObjectNode().put("expectedVersion", exam.version()).put("reason", "Network interruption")
                .put("includeActiveAttempts", true).put("newClosesAt", exam.close().plusSeconds(1800).toString());
    }

    private long adjustmentCount(FormalExam exam) {
        return sql.queryForObject("""
                SELECT COUNT(*) FROM formal_exam_attempt_deadlines d JOIN formal_exam_deadline_commands c ON c.id=d.decision_id
                WHERE c.assignment_id=UUID_TO_BIN(?)
                """, Long.class, exam.assignment().toString());
    }

    private Instant expiryIndexDeadline(UUID attempt) {
        return sql.query("""
                SELECT effective_deadline FROM attempt_expiry_work WHERE attempt_id=UUID_TO_BIN(?)
                """, (row, n) -> row.getObject(1, LocalDateTime.class).toInstant(ZoneOffset.UTC), attempt.toString())
                .stream().findFirst().orElse(null);
    }

    private void assertNoDeadlineWrites(FormalExam exam, UUID open) {
        fresh(() -> {
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM formal_exam_deadline_commands WHERE assignment_id=UUID_TO_BIN(?)",
                    Long.class, exam.assignment().toString())).isZero();
            assertThat(adjustmentCount(exam)).isZero();
            assertThat(expiryIndexDeadline(open)).isEqualTo(exam.close());
            assertThat(sql.queryForObject("SELECT row_version FROM assignment_publication_heads WHERE assignment_id=UUID_TO_BIN(?)",
                    Long.class, exam.assignment().toString())).isEqualTo(exam.version());
            return null;
        });
    }

    @Test
    void formalDeadlineExtensionOrdersSameExamStartSubmitReleaseAndCompetingCommands() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH", "ASSIGNMENT_EXTEND_DEADLINE");
        var anna = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var early = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var entrant = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(teacher, List.of(anna, early, entrant), 0);
        var close = exam.close();
        var expiry = beans.getBean(AttemptExpiryService.class);
        var worker = beans.getBean(ScheduledResultReleaseService.class);
        var works = beans.getBean(ScheduledReleaseRepository.class);
        var route = "/api/v1/assignments/" + exam.assignment() + "/deadline-extensions";
        var input = examExtension(exam);
        var key = UUID.randomUUID();
        var reached = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var blocker = new AtomicLong();
        var threads = Executors.newFixedThreadPool(6);
        doAnswer(invocation -> {
            blocker.set(sql.queryForObject("SELECT CONNECTION_ID()", Long.class));
            reached.countDown();
            assertThat(proceed.await(20, TimeUnit.SECONDS)).isTrue();
            return invocation.callRealMethod();
        }).when(executionAudit).record(argThat(fact -> fact != null && key.equals(fact.correlationId())));
        try {
            CLOCK.at(close.minusSeconds(3000));
            var earlyAttempt = startFormal(early, exam);
            CLOCK.at(close.minusSeconds(900));
            var expired = expiry.expire(earlyAttempt);
            assertThat(expired.outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
            var earlySubmission = expired.acknowledgement().resultId();
            var earlyResult = beans.getBean(AutomaticResultService.class).finalizeSubmission(earlySubmission);
            assertThat(worker.registerFormalExam(earlySubmission, earlyResult.id()).nextAt()).isEqualTo(close);
            var annaAttempt = startFormal(anna, exam);
            var path = "/api/v2/attempts/" + annaAttempt;
            var form = body(request(anna, get(path + "/form"), null), 200);
            var answer = scenarioResponse(form.at("/items/0/id").asText(), form.path("stateVersion").asLong());
            var acknowledged = body(command(anna, path + "/responses", UUID.randomUUID(), answer), 200);
            var submit = json.createObjectNode().put("expectedStateVersion", acknowledged.path("stateVersion").asLong())
                    .put("completionConfirmed", true);

            var extending = threads.submit(() -> command(teacher, route, key, input));
            assertThat(reached.await(10, TimeUnit.SECONDS)).isTrue();
            CLOCK.at(close.plusSeconds(1));
            var replay = threads.submit(() -> command(teacher, route, key, input));
            var conflict = threads.submit(() -> command(teacher, route, UUID.randomUUID(), input));
            var starting = threads.submit(() -> startFormal(entrant, exam));
            var submitting = threads.submit(() -> command(anna, path + "/submit", UUID.randomUUID(), submit));
            var releasing = threads.submit(() -> worker.execute(earlySubmission));
            awaitDeadlineWaiters(blocker.get(), "assignment_publication_heads", 3);
            awaitDeadlineWaiters(blocker.get(), "assignments", 2);

            proceed.countDown();
            var committed = body(extending.get(12, TimeUnit.SECONDS), 200);
            assertThat(body(replay.get(12, TimeUnit.SECONDS), 200)).isEqualTo(committed);
            expect(conflict.get(12, TimeUnit.SECONDS), 409);
            var entrantAttempt = starting.get(12, TimeUnit.SECONDS);
            var submitted = uuid(body(submitting.get(12, TimeUnit.SECONDS), 200), "submissionId");
            assertThat(releasing.get(12, TimeUnit.SECONDS).outcome())
                    .isEqualTo(ScheduledResultReleaseService.Outcome.NOT_DUE);

            assertThat(attemptDeadline(entrant, entrantAttempt)).isEqualTo(close.plusSeconds(1800));
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM attempt_submission WHERE id=UUID_TO_BIN(?) AND attempt_id=UUID_TO_BIN(?)
                    """, Long.class, submitted.toString(), annaAttempt.toString()))).isOne();
            assertThat(releasedAttemptIds(earlyAttempt, annaAttempt)).isEmpty();
            assertThat(fresh(() -> works.find(earlySubmission, false)).orElseThrow().nextAt()).isEqualTo(close.plusSeconds(1800));
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM formal_exam_deadline_commands WHERE assignment_id=UUID_TO_BIN(?)
                    """, Long.class, exam.assignment().toString()))).isOne();
            registerFormalResult(submitted);
        } finally {
            proceed.countDown();
            threads.shutdownNow();
            CLOCK.at(null);
        }
    }

    @ParameterizedTest(name = "formal exam answer waits for extension, rollback = {0}")
    @ValueSource(booleans = {false, true})
    void formalExamAnswerWaitsForTheExtensionDecision(boolean rollback) throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH", "ASSIGNMENT_EXTEND_DEADLINE");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(teacher, List.of(learner), 0);
        var close = exam.close();
        var extensionPath = "/api/v1/assignments/" + exam.assignment() + "/deadline-extensions";
        var extensionKey = UUID.randomUUID();
        var extensionInput = examExtension(exam);
        var answerKey = UUID.randomUUID();
        var reached = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var blocker = new AtomicLong();
        var threads = Executors.newFixedThreadPool(2);
        try {
            CLOCK.at(close.minusSeconds(900));
            var attempt = startFormal(learner, exam);
            assertThat(fresh(() -> expiryIndexDeadline(attempt))).isEqualTo(close);
            var attemptPath = "/api/v2/attempts/" + attempt;
            var answerPath = attemptPath + "/responses";
            var form = body(request(learner, get(attemptPath + "/form"), null), 200);
            var item = form.at("/items/0/id").asText();
            var answer = scenarioResponse(item, form.path("stateVersion").asLong());
            var extendedAttemptDeadline = close.plusSeconds(900);
            doAnswer(invocation -> {
                assertThat(adjustmentCount(exam)).isOne();
                assertThat(expiryIndexDeadline(attempt)).isEqualTo(extendedAttemptDeadline);
                blocker.set(sql.queryForObject("SELECT CONNECTION_ID()", Long.class));
                reached.countDown();
                assertThat(proceed.await(20, TimeUnit.SECONDS)).isTrue();
                if (rollback) throw new ExecutionAuditException(ExecutionAuditException.Reason.UNAVAILABLE);
                return invocation.callRealMethod();
            }).when(executionAudit).record(argThat(fact -> fact != null && extensionKey.equals(fact.correlationId())));

            var extending = threads.submit(() -> command(teacher, extensionPath, extensionKey, extensionInput));
            assertThat(reached.await(10, TimeUnit.SECONDS)).isTrue();
            CLOCK.at(close.plusSeconds(1));
            var answering = threads.submit(() -> command(learner, answerPath, answerKey, answer));
            awaitDeadlineWaiters(blocker.get(), "assignments", 1);
            proceed.countDown();

            expect(extending.get(12, TimeUnit.SECONDS), rollback ? 503 : 200);
            var first = body(answering.get(12, TimeUnit.SECONDS), rollback ? 409 : 200);
            var replay = body(command(learner, answerPath, answerKey, answer), rollback ? 409 : 200);
            var acceptedIds = fresh(() -> sql.query("""
                    SELECT BIN_TO_UUID(id) FROM attempt_accepted_response
                    WHERE attempt_id=UUID_TO_BIN(?)
                    """, (row, n) -> UUID.fromString(row.getString(1)), attempt.toString()));
            if (rollback) {
                assertThat(first.path("code").asText()).isEqualTo("RESPONSE_INACTIVE");
                assertThat(replay.path("code")).isEqualTo(first.path("code"));
                assertThat(acceptedIds).isEmpty();
                assertNoDeadlineWrites(exam, attempt);
            } else {
                assertThat(first.path("replayed").booleanValue()).isFalse();
                assertThat(replay).isEqualTo(((ObjectNode) first).deepCopy().put("replayed", true));
                assertThat(acceptedIds).containsExactly(uuid(first, "acceptedResponseId"));
                assertThat(fresh(() -> expiryIndexDeadline(attempt))).isEqualTo(extendedAttemptDeadline);
            }
        } finally {
            proceed.countDown();
            threads.shutdownNow();
            CLOCK.at(null);
        }
    }

    private void awaitDeadlineWaiters(long blocker, String table, int waiters) {
        org.awaitility.Awaitility.await().atMost(8, TimeUnit.SECONDS).until(() -> sql.queryForObject("""
                SELECT COUNT(DISTINCT w.REQUESTING_THREAD_ID) FROM performance_schema.data_lock_waits w
                JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                JOIN performance_schema.threads t ON t.THREAD_ID=w.BLOCKING_THREAD_ID
                WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME=? AND t.PROCESSLIST_ID=?
                """, Integer.class, table, blocker) >= waiters);
    }

    private ScheduledRelease registerFormalResult(UUID submission) {
        var result = beans.getBean(AutomaticResultService.class).finalizeSubmission(submission);
        return beans.getBean(ScheduledResultReleaseService.class).registerFormalExam(submission, result.id());
    }

    @Test
    void formalDeadlineExtensionSerializesStaleExpiryAndAllowsAnIndependentStart() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH", "ASSIGNMENT_EXTEND_DEADLINE");
        var anna = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var boris = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(teacher, List.of(anna), 0);
        var independent = publishFormalExam(teacher, List.of(boris), exam.revision(), exam.close(), exam.release());
        var close = exam.close();
        var expiry = beans.getBean(AttemptExpiryService.class);
        var key = UUID.randomUUID();
        var route = "/api/v1/assignments/" + exam.assignment() + "/deadline-extensions";
        var input = json.createObjectNode().put("expectedVersion", exam.version()).put("reason", "Network interruption")
                .put("includeActiveAttempts", true).put("newClosesAt", close.plusSeconds(1800).toString());
        var reached = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var holder = new AtomicLong();
        var threads = Executors.newFixedThreadPool(3);
        doAnswer(invocation -> {
            holder.set(sql.queryForObject("SELECT CONNECTION_ID()", Long.class));
            reached.countDown();
            assertThat(proceed.await(16, TimeUnit.SECONDS)).isTrue();
            return invocation.callRealMethod();
        }).when(executionAudit).record(argThat(fact -> fact != null && key.equals(fact.correlationId())));
        try {
            CLOCK.at(close.minusSeconds(900));
            var annaAttempt = startFormal(anna, exam);
            var extending = threads.submit(() -> command(teacher, route, key, input));
            assertThat(reached.await(10, TimeUnit.SECONDS)).isTrue();
            var borisAttempt = threads.submit(() -> startFormal(boris, independent)).get(10, TimeUnit.SECONDS);
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM attempt_assignment_start_binding
                    WHERE attempt_id=UUID_TO_BIN(?) AND assignment_id=UUID_TO_BIN(?)
                    """, Long.class, borisAttempt.toString(), independent.assignment().toString()))).isOne();

            CLOCK.at(close);
            var expiring = threads.submit(() -> expiry.expire(annaAttempt));
            org.awaitility.Awaitility.await().atMost(10, TimeUnit.SECONDS).until(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    JOIN performance_schema.threads t ON t.THREAD_ID=w.BLOCKING_THREAD_ID
                    WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='assignments' AND t.PROCESSLIST_ID=?
                    """, Integer.class, holder.get()) > 0);
            proceed.countDown();
            expect(extending.get(12, TimeUnit.SECONDS), 200);
            assertThat(expiring.get(12, TimeUnit.SECONDS).outcome()).isEqualTo(AttemptExpiryService.Outcome.NOT_DUE);
            assertThat(attemptDeadline(anna, annaAttempt)).isEqualTo(close.plusSeconds(900));
            assertThat(fresh(() -> sql.queryForObject("""
                    SELECT COUNT(*) FROM attempt_submission WHERE attempt_id=UUID_TO_BIN(?)
                    """, Long.class, annaAttempt.toString()))).isZero();
        } finally {
            proceed.countDown();
            threads.shutdownNow();
            CLOCK.at(null);
        }
    }

    private Instant attemptDeadline(Persona learner, UUID attempt) throws Exception {
        return Instant.parse(body(request(learner, get("/api/v2/attempts/" + attempt), null), 200)
                .at("/timingDetails/effectiveDeadline").asText());
    }

    @Test
    void formalDeadlineExtensionRequiresAnAuthorizedManualReleaseAfterTheNewClose() throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH", "ASSIGNMENT_EXTEND_DEADLINE");
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var organization = UUID.randomUUID();
        enrollScenarioOrganization(teacher.id(), organization);
        enrollScenarioOrganization(learner.id(), organization);
        when(memberships.isMemberOfOrganization(teacher.id(), organization))
                .thenAnswer(call -> scenarioOrganizationMember(sql, teacher.id(), organization));
        var draft = draft(teacher, 40);
        var revision = uuid(publishBody(teacher, draft.id(), UUID.randomUUID(), 0, draft.questions()), "quizRevisionId");
        var manualRule = json.readTree("""
                {"expectedVersion":0,"rule":{"version":1,"triggers":["MANUAL"]}}
                """).deepCopy();
        ((ObjectNode) manualRule).put("commandId", UUID.randomUUID().toString());
        var configuration = uuid(body(request(teacher, post(API + "/" + draft.id() + "/revisions/" + revision
                + "/release-configurations"), manualRule), 200), "id");
        var close = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(900);
        var exam = publishFormalExam(teacher, List.of(learner), revision, close, configuration, organization);
        var publication = uuid(exam.launch(), "publicationId");
        var scoped = new ManualRelease.Assignment(exam.assignment(), publication, organization, revision);
        when(manualReleaseAuthority.lockGrant(teacher.id(), scoped)).thenReturn(java.util.Optional.of(SCENARIO_INSTALLATION));
        when(manualReleaseAuthority.capturedRule(scoped)).thenReturn(java.util.Optional.of(
                new ManualResultReleaseContext.CapturedRule(configuration, close.plusSeconds(7200))));
        // The automatic question-binding integration is limited to public D38. Prepare the
        // exact bank through the real binding writer for the internal manual-release scenario.
        fresh(() -> {
            var captured = beans.getBean(QuizRevisionRepository.class).findById(teacher.id(), revision).orElseThrow();
            var bindings = captured.items().stream().map(item ->
                    uk.gegc.quizmaker.features.question.application.contract.v1.SupportedQuestionContracts.binding(item.question()))
                    .distinct().toList();
            beans.getBean(uk.gegc.quizmaker.features.question.application.QuestionRevisionContractService.class)
                    .bindPublication(teacher.id(), revision, bindings);
            return null;
        });

        try {
            CLOCK.at(close.minusSeconds(3000));
            setActor(learner);
            // Public D38 admits scheduled exams. Exercise the manual rule through the internal start.
            var start = beans.getBean(AttemptStartService.class).startAssignment(new AttemptStartService.AssignmentCommand(
                    1, new Reference(exam.assignment(), publication, exam.launch().path("publicationNumber").asInt()),
                    CommandReceipt.Key.from(UUID.randomUUID().toString())));
            SecurityContextHolder.clearContext();
            CLOCK.at(close.minusSeconds(900));
            var expired = beans.getBean(AttemptExpiryService.class).expire(start.attemptId());
            assertThat(expired.outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
            var submission = expired.acknowledgement().resultId();
            var result = beans.getBean(AutomaticResultService.class).finalizeSubmission(submission);
            var newClose = close.plusSeconds(1800);
            expect(command(teacher, "/api/v1/assignments/" + exam.assignment() + "/deadline-extensions", UUID.randomUUID(),
                    json.createObjectNode().put("expectedVersion", exam.version()).put("newClosesAt", newClose.toString())
                    .put("reason", "Network interruption")), 200);

            var manual = beans.getBean(ManualResultReleaseService.class);
            var publish = new ManualResultReleaseService.Command(submission, result.id(), UUID.randomUUID());
            CLOCK.at(newClose.minus(1, ChronoUnit.MICROS));
            setActor(teacher);
            assertThatThrownBy(() -> manual.release(publish)).isInstanceOfSatisfying(ResultReleaseException.class,
                    failure -> assertThat(failure.reason()).isEqualTo(ResultReleaseException.Reason.NOT_READY));
            SecurityContextHolder.clearContext();
            CLOCK.at(newClose);
            var path = "/api/v2/attempts/" + start.attemptId();
            assertThat(body(request(learner, get(path), null), 200).has("result")).isFalse();
            setActor(teacher);
            var released = manual.release(publish);
            assertThat(released.release().releasedAt()).isEqualTo(newClose);
            assertThat(manual.release(publish).replayed()).isTrue();
            SecurityContextHolder.clearContext();
            assertThat(body(request(learner, get(path), null), 200).path("result").has("totalScore")).isTrue();
        } finally {
            SecurityContextHolder.clearContext();
            CLOCK.at(null);
        }
    }

    private void setActor(Persona actor) {
        var username = sql.queryForObject("SELECT username FROM users WHERE user_id=UUID_TO_BIN(?)",
                String.class, actor.id().toString());
        var principal = beans.getBean(org.springframework.security.core.userdetails.UserDetailsService.class)
                .loadUserByUsername(username);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }

    @Test
    void formalD38RequiresReadAccessBeforeConsumingTheOnlyStartAndPreservesAuthorizedReplay() throws Exception {
        var learner = persona("ATTEMPT_CREATE");
        var exam = publishFormalExam(List.of(learner));
        var before = formalStartCounts(exam, learner);
        assertThat(before).containsEntry("bindings", 0L).containsEntry("receipts", 0L)
                .containsEntry("allowance_guards", 0L).containsEntry("forms", 0L);
        var key = UUID.randomUUID();
        expect(command(learner, exam.startPath(), key, exam.launch()), 404);
        assertThat(formalStartCounts(exam, learner)).isEqualTo(before);

        assertThat(sql.update("""
                INSERT INTO role_permissions(role_id,permission_id)
                SELECT ur.role_id,p.permission_id FROM user_roles ur CROSS JOIN permissions p
                WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name='ATTEMPT_READ'
                """, learner.id().toString())).isOne();
        var started = body(command(learner, exam.startPath(), key, exam.launch()), 200);
        assertThat(started.path("replayed").isBoolean()).isTrue();
        assertThat(started.path("replayed").asBoolean()).isFalse();
        var path = "/api/v2/attempts/" + uuid(started, "attemptId");
        assertThat(body(request(learner, get(path + "/form"), null), 200).path("items")).hasSize(1);
        assertThat(sql.update("""
                DELETE rp FROM role_permissions rp JOIN permissions p ON p.permission_id=rp.permission_id
                JOIN user_roles ur ON ur.role_id=rp.role_id
                WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name='ATTEMPT_READ'
                """, learner.id().toString())).isOne();

        var committed = formalStartCounts(exam, learner);
        assertThat(committed).containsEntry("bindings", 1L).containsEntry("receipts", 1L)
                .containsEntry("allowance_guards", 1L).containsEntry("forms", 1L)
                .containsEntry("timings", before.get("timings") + 1L).containsEntry("expiry", before.get("expiry") + 1L);
        assertThat(body(command(learner, exam.startPath(), key, exam.launch()), 200))
                .isEqualTo(((ObjectNode) started).deepCopy().put("replayed", true));
        expect(request(learner, get(path + "/form"), null), 404);
        assertThat(formalStartCounts(exam, learner)).isEqualTo(committed);
    }

    @Test
    void formalD38PersistsIndividualSelectionsFromEachRealStartContext() throws Exception {
        var first = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var second = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(List.of(first, second));
        var firstKey = UUID.randomUUID();
        var a = body(command(first, exam.startPath(), firstKey, exam.launch()), 200);
        var b = body(command(second, exam.startPath(), UUID.randomUUID(), exam.launch()), 200);
        var firstForm = uuid(a, "formId");
        var secondForm = uuid(b, "formId");
        assertThat(firstForm).isNotEqualTo(secondForm);
        var aItems = formalSelection(firstForm);
        var bItems = formalSelection(secondForm);
        assertThat(aItems).hasSize(20).doesNotHaveDuplicates().isNotEqualTo(bItems);
        assertThat(bItems).hasSize(20).doesNotHaveDuplicates();
        for (var entry : Map.of(first, a, second, b).entrySet()) {
            assertThat(uuid(entry.getValue(), "quizRevisionId")).isEqualTo(exam.revision());
            var evidence = fresh(() -> sql.queryForMap("""
                    SELECT BIN_TO_UUID(c.id) command_id,
                           JSON_UNQUOTE(JSON_EXTRACT(s.evidence_json,'$.random.context.operationId')) selection_context,
                           BIN_TO_UUID(c.user_id) participant
                    FROM attempt_form_selection s
                    JOIN attempt_trace_stream t ON t.form_id=s.form_id
                    JOIN attempt_command_receipt c ON c.attempt_id=t.attempt_id AND c.operation='START'
                    WHERE s.form_id=UUID_TO_BIN(?)
                    """, uuid(entry.getValue(), "formId").toString()));
            assertThat(evidence.get("command_id")).isEqualTo(evidence.get("selection_context"));
            assertThat(evidence.get("participant")).isEqualTo(entry.getKey().id().toString());
        }
        assertThat(body(command(first, exam.startPath(), firstKey, exam.launch()), 200))
                .isEqualTo(((ObjectNode) a).deepCopy().put("replayed", true));
        assertThat(formalSelection(firstForm)).containsExactlyElementsOf(aItems);
    }

    @ParameterizedTest(name = "formal D38 terminal race, submit locks first = {0}")
    @ValueSource(booleans = {true, false})
    void formalD38SubmitAndExpiryCommitOneTerminalOutcome(boolean submitFirst) throws Exception {
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(List.of(learner));
        var attempt = uuid(body(command(learner, exam.startPath(), UUID.randomUUID(), exam.launch()), 200), "attemptId");
        var path = "/api/v2/attempts/" + attempt;
        var form = body(request(learner, get(path + "/form"), null), 200);
        var item = form.at("/items/0/id").asText();
        var answer = json.createObjectNode().put("formItemId", item).put("expectedStateVersion", form.path("stateVersion").asLong());
        answer.set("response", formalAnswer(QuestionType.TRUE_FALSE, form.at("/items/0/content"), true));
        var accepted = body(command(learner, path + "/responses", UUID.randomUUID(), answer), 200);
        var submission = raceSubmitAndExpiry(learner, attempt, accepted, exam.close(), submitFirst);
        assertTerminal(attempt, submission, accepted, item, 19, submitFirst, exam.close());
        try {
            CLOCK.at(exam.close());
            beans.getBean(FormalExamResultWork.class).prepareBatch(100, null);
        } finally {
            CLOCK.at(null);
        }
    }

    private UUID raceSubmitAndExpiry(Persona learner, UUID attempt, JsonNode accepted, Instant deadline,
            boolean submitFirst) throws Exception {
        var path = "/api/v2/attempts/" + attempt;
        var version = accepted.path("stateVersion").asLong();
        var submitBody = json.createObjectNode().put("expectedStateVersion", version).put("completionConfirmed", true);
        var submitKey = UUID.randomUUID();
        var expiry = beans.getBean(AttemptExpiryService.class);
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var blocker = new AtomicLong();
        CountCheckpoint holdLifecycle = () -> {
            blocker.set(sql.queryForObject("SELECT CONNECTION_ID()", Long.class));
            reached.countDown();
            assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
        };
        var threads = Executors.newFixedThreadPool(2);
        try {
            UUID submission;
            if (submitFirst) {
                CLOCK.at(deadline.minus(1, ChronoUnit.MICROS));
                var submitting = threads.submit(() -> withLifecycleCheckpoint(holdLifecycle,
                        () -> command(learner, path + "/submit", submitKey, submitBody)));
                assertThat(reached.await(12, TimeUnit.SECONDS)).isTrue();
                CLOCK.at(deadline);
                assertThat(threads.submit(() -> expiry.expire(attempt)).get(10, TimeUnit.SECONDS).outcome())
                        .isEqualTo(AttemptExpiryService.Outcome.BUSY);
                release.countDown();
                var submitted = body(submitting.get(12, TimeUnit.SECONDS), 200);
                submission = uuid(submitted, "submissionId");
                assertThat(expiry.expire(attempt).outcome()).isEqualTo(AttemptExpiryService.Outcome.ALREADY_TERMINAL);
                assertThat(body(command(learner, path + "/submit", submitKey, submitBody), 200))
                        .isEqualTo(((ObjectNode) submitted).deepCopy().put("replayed", true));
            } else {
                CLOCK.at(deadline);
                var expiring = threads.submit(() -> withLifecycleCheckpoint(holdLifecycle, () -> expiry.expire(attempt)));
                assertThat(reached.await(12, TimeUnit.SECONDS)).isTrue();
                var submitting = threads.submit(() -> command(learner, path + "/submit", submitKey, submitBody));
                org.awaitility.Awaitility.await().atMost(10, TimeUnit.SECONDS).until(() -> sql.queryForObject("""
                        SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                        JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                        JOIN performance_schema.threads t ON t.THREAD_ID=w.BLOCKING_THREAD_ID
                        WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='attempt_lifecycle_state' AND t.PROCESSLIST_ID=?
                        """, Integer.class, blocker.get()) > 0);
                release.countDown();
                var expired = expiring.get(12, TimeUnit.SECONDS);
                assertThat(expired.outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
                submission = expired.acknowledgement().resultId();
                assertThat(body(submitting.get(12, TimeUnit.SECONDS), 409).path("code").asText()).isEqualTo("SUBMISSION_INACTIVE");
                assertThat(body(command(learner, path + "/submit", submitKey, submitBody), 409).path("code").asText())
                        .isEqualTo("SUBMISSION_INACTIVE");
                assertThat(expiry.expire(attempt)).isEqualTo(new AttemptExpiryService.Result(
                        AttemptExpiryService.Outcome.REPLAYED, expired.acknowledgement()));
            }
            return submission;
        } finally {
            release.countDown();
            threads.shutdownNow();
            try { assertThat(threads.awaitTermination(15, TimeUnit.SECONDS)).isTrue(); }
            finally { CLOCK.at(null); }
        }
    }

    @Test
    void formalD38PendingPreparationAgeIncludesFailedRegistrationOutsideTheCurrentPage() throws Exception {
        var learner = persona("ATTEMPT_CREATE", "ATTEMPT_READ");
        var exam = publishFormalExam(List.of(learner));
        var attempt = uuid(body(command(learner, exam.startPath(), UUID.randomUUID(), exam.launch()), 200), "attemptId");
        var expiry = beans.getBean(AttemptExpiryService.class);
        var work = beans.getBean(FormalExamResultWork.class);
        var age = metrics.get("quizmaker.result.formal.prepare.oldest_pending_ms").gauge();
        try {
            CLOCK.at(exam.close());
            var expired = expiry.expire(attempt);
            assertThat(expired.outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
            var submission = expired.acknowledgement().resultId();
            var cutoff = exam.close().plusSeconds(120);
            CLOCK.at(cutoff);
            faults.rejectScheduledRegistration.set(submission);
            work.prepareBatch(100, null);
            assertThat(age.value()).isEqualTo(120_000);
            assertThat(formalPreparationRows(submission)).containsExactly(1L, 0L);
            CLOCK.at(cutoff.plusSeconds(30));
            work.prepareBatch(100, new FormalExamResultWork.Cursor(cutoff, submission));
            assertThat(age.value()).isEqualTo(150_000);
            assertThat(formalPreparationRows(submission)).containsExactly(1L, 0L);

            faults.rejectScheduledRegistration.remove();
            work.prepareBatch(100, null);
            assertThat(formalPreparationRows(submission)).containsExactly(1L, 1L);
            assertThat(age.value()).isZero();
        } finally {
            faults.rejectScheduledRegistration.remove();
            CLOCK.at(null);
        }
    }

    private <T> T withLifecycleCheckpoint(CountCheckpoint checkpoint, java.util.concurrent.Callable<T> command) throws Exception {
        faults.assignedActivityLifecycleCheckpoint.set(checkpoint);
        try { return command.call(); }
        finally { faults.assignedActivityLifecycleCheckpoint.remove(); }
    }

    private void assertTerminal(UUID attempt, UUID submission, JsonNode accepted, String item, int unanswered,
            boolean voluntary, Instant terminalAt) {
        fresh(() -> {
            var id = attempt.toString();
            var version = accepted.path("stateVersion").asLong() + 1;
            assertThat(sql.query("""
                    SELECT BIN_TO_UUID(s.id),s.completion_cause,s.accepted_count,s.unanswered_count,l.execution_state,
                           l.answer_collection_state,l.row_version,s.state_version,l.submitted_at,s.submitted_at,
                           BIN_TO_UUID(i.submission_id)
                    FROM attempt_lifecycle_state l JOIN attempt_submission s ON s.attempt_id=l.attempt_id
                    JOIN attempt_finalization_intent i ON i.attempt_id=l.attempt_id
                    WHERE l.attempt_id=UUID_TO_BIN(?)
                    """, (row, index) -> List.of(row.getString(1), row.getString(2), row.getInt(3), row.getInt(4),
                    row.getString(5), row.getString(6), row.getLong(7), row.getLong(8),
                    row.getObject(9, LocalDateTime.class).toInstant(ZoneOffset.UTC),
                    row.getObject(10, LocalDateTime.class).toInstant(ZoneOffset.UTC), row.getString(11)), id))
                    .containsExactly(List.of(submission.toString(), voluntary ? "VOLUNTARY" : "EXPIRY", 1, unanswered,
                            "SUBMITTED", "COMPLETE", version, version, terminalAt, terminalAt, submission.toString()));
            assertThat(sql.query("""
                    SELECT BIN_TO_UUID(id), BIN_TO_UUID(form_item_id) FROM attempt_accepted_response WHERE attempt_id=UUID_TO_BIN(?)
                    """, (row, index) -> List.of(row.getString(1), row.getString(2)), id))
                    .containsExactly(List.of(accepted.path("acceptedResponseId").asText(), item));
            var submitReceipts = sql.queryForList("""
                    SELECT BIN_TO_UUID(result_id) FROM attempt_command_receipt
                    WHERE context_id=UUID_TO_BIN(?) AND operation='SUBMIT_ATTEMPT'
                    """, String.class, id);
            var expiryReceipts = sql.queryForList("""
                    SELECT BIN_TO_UUID(submission_id) FROM attempt_expiry_receipt WHERE attempt_id=UUID_TO_BIN(?)
                    """, String.class, id);
            assertThat(submitReceipts).containsExactlyElementsOf(voluntary ? List.of(submission.toString()) : List.of());
            assertThat(expiryReceipts).containsExactlyElementsOf(voluntary ? List.of() : List.of(submission.toString()));
            assertThat(sql.queryForObject("""
                    SELECT COUNT(*) FROM attempt_expiry_work WHERE attempt_id=UUID_TO_BIN(?)
                    """, Integer.class, id)).isZero();
            return null;
        });
    }

    private List<Long> formalPreparationRows(UUID submission) {
        return fresh(() -> sql.queryForObject("""
                SELECT (SELECT COUNT(*) FROM attempt_automatic_result WHERE submission_id=UUID_TO_BIN(?)),
                       (SELECT COUNT(*) FROM attempt_scheduled_release WHERE submission_id=UUID_TO_BIN(?))
                """, (row, index) -> List.of(row.getLong(1), row.getLong(2)), submission.toString(), submission.toString()));
    }

    private Map<String, Long> formalStartCounts(FormalExam exam, Persona learner) {
        return fresh(() -> sql.queryForObject("""
                SELECT (SELECT COUNT(*) FROM attempt_assignment_start_binding WHERE assignment_id=UUID_TO_BIN(?)) bindings,
                       (SELECT COUNT(*) FROM attempt_command_receipt WHERE context_id=UUID_TO_BIN(?)
                           AND user_id=UUID_TO_BIN(?) AND operation='START') receipts,
                       (SELECT COUNT(*) FROM attempt_formal_assignment_allowance_guard WHERE assignment_id=UUID_TO_BIN(?)
                           AND participant_id=UUID_TO_BIN(?)) allowance_guards,
                       (SELECT COUNT(*) FROM attempt_form WHERE quiz_revision_id=UUID_TO_BIN(?)) forms,
                       (SELECT COUNT(*) FROM attempt_timing) timings,
                       (SELECT COUNT(*) FROM attempt_expiry_work) expiry
                """, (row, index) -> Map.of("bindings", row.getLong("bindings"), "receipts", row.getLong("receipts"),
                "allowance_guards", row.getLong("allowance_guards"), "forms", row.getLong("forms"),
                "timings", row.getLong("timings"), "expiry", row.getLong("expiry")), exam.assignment().toString(),
                exam.assignment().toString(), learner.id().toString(), exam.assignment().toString(),
                learner.id().toString(), exam.revision().toString()));
    }

    private List<String> formalSelection(UUID form) {
        return fresh(() -> sql.queryForList("""
                SELECT BIN_TO_UUID(source_item_id) FROM attempt_form_item WHERE form_id=UUID_TO_BIN(?) ORDER BY position
                """, String.class, form.toString()));
    }

    private FormalExam publishFormalExam(List<Persona> roster) throws Exception {
        var teacher = author("QUIZ_UPDATE", "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        return publishFormalExam(teacher, roster, 0);
    }

    private FormalExam publishFormalExam(Persona teacher, List<Persona> roster, long releaseDelay) throws Exception {
        return publishFormalExam(teacher, roster, releaseDelay, null);
    }

    private FormalExam publishFormalExam(Persona teacher, List<Persona> roster, long releaseDelay, Instant opens) throws Exception {
        var draft = formalExamDraft(teacher);
        var revision = uuid(publishBody(teacher, draft.id(), UUID.randomUUID(), 0, draft.questions()), "quizRevisionId");
        var close = Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(900);
        var release = body(request(teacher, post(API + "/" + draft.id() + "/revisions/" + revision
                + "/release-configurations"), formalSchedule(close.plusSeconds(releaseDelay))), 200);
        return publishFormalExam(teacher, roster, revision, close, uuid(release, "id"), null, opens);
    }

    private FormalExam publishFormalExam(Persona teacher, List<Persona> roster, UUID revision, Instant close,
            UUID release) throws Exception {
        return publishFormalExam(teacher, roster, revision, close, release, null);
    }

    private FormalExam publishFormalExam(Persona teacher, List<Persona> roster, UUID revision, Instant close,
            UUID release, UUID organization) throws Exception {
        return publishFormalExam(teacher, roster, revision, close, release, organization, null);
    }

    private FormalExam publishFormalExam(Persona teacher, List<Persona> roster, UUID revision, Instant close,
            UUID release, UUID organization, Instant opens) throws Exception {
        return publishFormalExam(teacher, roster, revision, close, release, organization, opens, null);
    }

    private FormalExam publishFormalExam(Persona teacher, List<Persona> roster, UUID revision, Instant close,
            UUID release, UUID organization, Instant opens, Integer seats) throws Exception {
        var assignment = UUID.randomUUID();
        var audience = UUID.randomUUID();
        for (var member : roster) allowScenarioAssignment(assignment, teacher.id(), member.id(), audience, revision, organization);
        var configuration = assignedScenarioDraft(assignment, revision, audience, roster.get(0).id(), close);
        var definition = (ObjectNode) configuration.path("configuration");
        if (seats != null) definition.putObject("capacity").put("limit", seats).put("enforcement", "HARD");
        if (opens != null) ((ObjectNode) definition.path("availability")).put("opensAt", opens.toString());
        if (organization != null) {
            definition.putObject("scope").put("kind", "ORGANIZATION").put("organizationId", organization.toString());
        }
        definition.put("contentSchemaVersion", 1);
        definition.putObject("policy").put("schemaVersion", 1).put("presetId", "FORMAL_EXAM").put("presetVersion", 1)
                .putObject("formalExam").put("attemptLimit", 1).put("cooldownSeconds", 0).put("examTimeZone", "UTC")
                .put("policyReleaseConfigurationId", release.toString());
        var members = ((ObjectNode) definition.path("audience")).putArray("memberIds");
        roster.forEach(member -> members.add(member.id().toString()));
        var saved = body(request(teacher, post("/api/v1/assignments/drafts"), configuration), 201);
        var publication = body(command(teacher, "/api/v1/assignments/" + assignment + "/publish", UUID.randomUUID(),
                json.createObjectNode().put("expectedVersion", saved.path("version").asLong())), 200);
        var launch = json.createObjectNode().put("publicationId", publication.path("publicationId").asText())
                .put("publicationNumber", publication.path("publicationNumber").asInt());
        return new FormalExam(assignment, revision, close, launch, publication.path("version").asLong(), release);
    }

    private record FormalExam(UUID assignment, UUID revision, Instant close, ObjectNode launch, long version, UUID release) {
        String startPath() { return "/api/v2/attempts/assignments/" + assignment + "/formal"; }
    }

    // Only the uniform 40-question bank used as a precondition for assignment tests is reusable.
    // The catalog belongs to this serial suite. Never retain an entity, ID, token or mutable JSON node.
    private static List<FormalQuestion> formalBank;

    private record FormalQuestion(String text, String content, DifficultyLevel level) { }

    private Draft formalExamDraft(Persona teacher) throws Exception {
        if (formalBank == null) {
            var original = draft(teacher, 40);
            formalBank = formalQuestions(teacher, original);
            return original;
        }

        // Exercise both creation endpoints with this teacher, then persist the other 39 independent
        // questions together. Publication, release configuration and assignment still go through HTTP.
        var first = draft(teacher, 1);
        var ids = new ArrayList<>(first.questions());
        fresh(() -> {
            var quiz = fixtureQuizzes.findById(first.id()).orElseThrow();
            assertThat(quiz.getCreator().getId()).isEqualTo(teacher.id());
            var copies = new ArrayList<Question>();
            for (var seed : formalBank.subList(1, formalBank.size())) {
                var question = new Question();
                question.setType(QuestionType.TRUE_FALSE);
                question.setQuestionText(seed.text());
                question.setContent(seed.content());
                question.setDifficulty(Difficulty.EASY);
                if (seed.level() != null) question.recordDifficulty(seed.level());
                question.establishSourceOwner(teacher.id());
                question.setQuizId(new ArrayList<>(List.of(quiz)));
                copies.add(question);
            }
            fixtureQuestions.saveAllAndFlush(copies).forEach(question -> ids.add(question.getId()));
            return null;
        });
        var copy = new Draft(first.id(), List.copyOf(ids));
        assertThat(formalQuestions(teacher, copy)).isEqualTo(formalBank);
        return copy;
    }

    private List<FormalQuestion> formalQuestions(Persona teacher, Draft draft) {
        assertThat(draft.questions()).hasSize(40).doesNotHaveDuplicates();
        var byId = fixtureQuestions.findBatchQuestions(draft.id(), draft.questions()).stream()
                .collect(java.util.stream.Collectors.toMap(Question::getId, question -> question));
        assertThat(byId).hasSize(40);
        assertThat(sql.queryForObject("""
                SELECT COUNT(*) FROM quiz_questions q
                JOIN question_source_authorities a ON a.question_id=q.question_id
                WHERE q.quiz_id=UUID_TO_BIN(?) AND a.owner_id=UUID_TO_BIN(?)
                """, Integer.class, draft.id().toString(), teacher.id().toString())).isEqualTo(40);
        return draft.questions().stream().map(id -> {
            var question = byId.get(id);
            assertThat(question.getType()).isEqualTo(QuestionType.TRUE_FALSE);
            assertThat(question.getDifficulty()).isEqualTo(Difficulty.EASY);
            assertThat(question.getSourceOwnerId()).isEqualTo(teacher.id());
            return new FormalQuestion(question.getQuestionText(), question.getContent(), question.recordedDifficulty());
        }).toList();
    }

    @Test
    void formalExamDraftsKeepSeparateQuestionsAndOwnersForIdenticalContent() throws Exception {
        var first = formalExamDraft(author("QUIZ_UPDATE"));
        var second = formalExamDraft(author("QUIZ_UPDATE"));
        assertThat(first.id()).isNotEqualTo(second.id());
        assertThat(first.questions()).doesNotContainAnyElementsOf(second.questions());
    }

    private Draft d38Draft(Persona teacher) throws Exception {
        var bank = java.util.stream.IntStream.range(0, 40).mapToObj(i ->
                i < 16 ? QuestionType.MCQ_SINGLE : i < 24 ? QuestionType.MCQ_MULTI
                        : i < 32 ? QuestionType.TRUE_FALSE : i < 36 ? QuestionType.FILL_GAP : QuestionType.ORDERING).toList();
        return draft(teacher, bank);
    }

    private UUID installGoldenExamBank(Persona teacher, Draft draft, UUID revision, int firstItem) throws Exception {
        var quiz = draft.id();
        var previous = uuid(publishBody(teacher, quiz, UUID.randomUUID(), 0, draft.questions()), "quizRevisionId");
        // Use stable occurrence identities from the reviewed D38 selection vector. The ordinary
        // author APIs supplied the immutable questions. #1066 still publishes the actual assignment.
        var revisions = beans.getBean(QuizRevisionRepository.class);
        return fresh(() -> {
            var base = revisions.findById(teacher.id(), previous).orElseThrow();
            var items = base.items().stream().map(item ->
                    new QuizRevision.Item(new UUID(0, firstItem + item.authoredPosition()), item.authoredPosition(), item.question())).toList();
            revisions.insert(new QuizRevision(revision, quiz, teacher.id(), 1, "D38 fixed exam bank", base.description(),
                    base.createdAt(), items));
            var fixture = new QuizPublication.Revision(revision, quiz, teacher.id(), 1, "9".repeat(64), base.createdAt());
            publications.insert(fixture, List.of());
            publications.pointTo(quiz, new QuizPublication.Current(2, fixture));
            return revision;
        });
    }

    private ObjectNode formalAnswer(QuestionType type, JsonNode content, boolean correct) {
        var answer = json.createObjectNode().put("type", type.name());
        switch (type) {
            case TRUE_FALSE -> answer.put("answer", correct);
            case MCQ_SINGLE -> {
                String label = correct ? "Paris" : "London";
                answer.put("selectedOptionId", optionWithText(content.path("options"), label));
            }
            case MCQ_MULTI -> {
                var options = answer.putArray("selectedOptionIds");
                if (correct) options.add(optionWithText(content.path("options"), "Java"))
                        .add(optionWithText(content.path("options"), "Python"));
                else options.add(optionWithText(content.path("options"), "HTML"));
            }
            case FILL_GAP -> answer.putArray("answers").addObject().put("gapId", 1)
                    .put("answer", correct ? "Paris" : "London");
            case ORDERING -> {
                var options = answer.putArray("orderedItemIds");
                var first = optionWithText(content.path("items"), "First step");
                var second = optionWithText(content.path("items"), "Second step");
                if (correct) options.add(first).add(second);
                else options.add(second).add(first);
            }
            default -> throw new AssertionError("Unexpected item in the formal exam fixture");
        }
        return answer;
    }

    private static String optionWithText(JsonNode options, String label) {
        for (var option : options) if (label.equals(option.path("text").asText())) return option.path("id").asText();
        throw new AssertionError("The saved fixture option was not delivered");
    }

    static SelectionSeedSource d38FixtureSeed() {
        var fixtureKey = java.util.Base64.getEncoder().encodeToString(java.util.HexFormat.of().parseHex(
                "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"));
        var source = new HmacSelectionSeedSource("7", fixtureKey);
        // Independent fixed banks in one catalog. Each context yields the D38 8/4/4/2/2 mix.
        var contexts = Map.of(D38_REVISION, new UUID(0, 6), ACCOMMODATED_REVISION, new UUID(0, 125));
        return request -> {
            var fixed = contexts.get(request.quizRevisionId());
            return source.derive(fixed == null ? request : new SeedRequest(request.version(), request.quizRevisionId(),
                    request.revisionSchemaVersion(), request.configuration(), new SelectionContext(1, fixed)));
        };
    }

    private ObjectNode formalSchedule(Instant due) {
        var command = json.createObjectNode().put("commandId", UUID.randomUUID().toString()).put("expectedVersion", 0);
        var rule = command.putObject("rule").put("version", 1);
        rule.putArray("triggers").add("SCHEDULED");
        rule.putObject("schedule").put("zoneId", "UTC")
                .put("localTime", LocalDateTime.ofInstant(due, ZoneOffset.UTC).toString());
        return command;
    }

    private Draft draft(Persona author, int size) throws Exception {
        return draft(author, size, QuestionType.TRUE_FALSE);
    }

    private Draft draft(Persona author, int size, QuestionType type) throws Exception {
        return draft(author, java.util.Collections.nCopies(size, type));
    }

    private Draft draft(Persona author, List<QuestionType> types) throws Exception {
        var quiz = json.createObjectNode().put("title", "Biology " + UUID.randomUUID())
                .put("visibility", "PRIVATE").put("estimatedTime", 5).put("timerDuration", 5);
        UUID id = uuid(body(request(author, post(API), quiz), 201), "quizId");
        List<UUID> questions = new ArrayList<>();
        for (int i = 0; i < types.size(); i++) {
            var type = types.get(i);
            var question = json.createObjectNode().put("type", type.name()).put("difficulty", "EASY")
                    .put("questionText", ("Synthetic question " + i + " ").repeat(39));
            question.set("content", QuestionContracts.example(type, QuestionContracts.View.AUTHOR));
            question.putArray("quizIds").add(id.toString());
            questions.add(uuid(body(request(author, post("/api/v1/questions"), question), 201), "questionId"));
        }
        return new Draft(id, questions);
    }

    private JsonNode contract(QuestionContracts.View view) {
        return QuestionContracts.example(QuestionType.TRUE_FALSE, view);
    }

    private Persona author(String... extra) {
        var permissions = new ArrayList<>(List.of("QUIZ_CREATE", "QUESTION_CREATE"));
        permissions.addAll(List.of(extra));
        return persona(permissions.toArray(String[]::new));
    }

    private Persona persona(String... permissions) {
        String name = "publication-" + UUID.randomUUID().toString().substring(0, 12);
        UUID id = fresh(() -> {
            var user = new User();
            user.setUsername(name);
            user.setEmail(name + "@example.invalid");
            user.setHashedPassword("synthetic-hash");
            user.setActive(true);
            user.setEmailVerified(true);
            user.setRoles(new HashSet<>());
            UUID userId = users.saveAndFlush(user).getId();
            sql.update("INSERT INTO roles(role_name,is_default) VALUES (?,FALSE)", name);
            for (String permission : permissions) {
                assertThat(sql.update("""
                        INSERT INTO role_permissions(role_id,permission_id)
                        SELECT r.role_id,p.permission_id FROM roles r CROSS JOIN permissions p
                        WHERE r.role_name=? AND p.permission_name=?
                        """, name, permission)).isOne();
            }
            sql.update("INSERT INTO user_roles(user_id,role_id) SELECT UUID_TO_BIN(?),role_id FROM roles WHERE role_name=?",
                    userId.toString(), name);
            return userId;
        });
        // Match login by issuing from the stored password-change timestamp.
        return new Persona(id, auth.issueTokensForUser(fresh(() -> users.findById(id).orElseThrow())).accessToken());
    }

    private MvcResult publish(Persona persona, UUID quiz, UUID command, long expected, List<UUID> order) throws Exception {
        return publishJson(persona, quiz, publicationCommand(command, expected, order).toString());
    }

    private ObjectNode publicationCommand(UUID command, long expected, List<UUID> order) {
        var body = json.createObjectNode().put("commandId", command.toString()).put("expectedPublicationVersion", expected);
        var questions = body.putArray("questionOrder");
        order.forEach(id -> questions.add(id.toString()));
        return body;
    }

    private MvcResult publishJson(Persona persona, UUID quiz, String body) throws Exception {
        return request(persona, post(PUBLICATIONS, quiz).contentType("application/json").content(body), null);
    }

    private JsonNode publishBody(Persona persona, UUID quiz, UUID key, long version, List<UUID> order) throws Exception {
        MvcResult result = publish(persona, quiz, key, version, order);
        assertThat(result.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        return body(result, 200);
    }

    private ObjectNode sectionCommand(UUID revisionId, JsonNode flat, int sectionCount) {
        var result = json.createObjectNode().put("revisionId", revisionId.toString())
                .put("baseRevisionId", flat.path("quizRevisionId").asText());
        var sections = result.putArray("sections");
        var questions = flat.path("questionRevisionIds");
        int itemsPerSection = questions.size() / sectionCount;
        for (int index = 0; index < sectionCount; index++) {
            var section = sections.addObject().put("title", "Section " + (index + 1));
            var members = section.putArray("questionRevisionIds");
            for (int offset = 0; offset < itemsPerSection; offset++) {
                members.add(questions.get(index * itemsPerSection + offset));
            }
            var block = section.putArray("cases").addObject().put("atomic", true);
            block.set("questionRevisionIds", members.deepCopy());
            block.putObject("source").put("kind", "DIRECT").put("text", "Published passage " + (index + 1));
        }
        return result;
    }

    private UUID savedDocument(UUID quizId, String text) {
        UUID id = UUID.randomUUID();
        assertThat(sql.update("""
                INSERT INTO normalized_documents(id,owner_id,source,normalized_text,char_count,status,created_at,updated_at)
                SELECT UUID_TO_BIN(?),creator_id,'TEXT',?,?,'NORMALIZED',UTC_TIMESTAMP(),UTC_TIMESTAMP()
                FROM quizzes WHERE quiz_id=UUID_TO_BIN(?)
                """, id.toString(), text, text.length(), quizId.toString())).isOne();
        return id;
    }

    private int readCasePublicationCount(UUID revision) {
        return sql.queryForObject("SELECT COUNT(*) FROM quiz_case_content_publications WHERE quiz_revision_id=UUID_TO_BIN(?)",
                Integer.class, revision.toString());
    }

    private double authorReads(String format, String outcome) {
        var counter = metrics.find("quiz.case.content").tags("operation", "author_read", "revision_format", format,
                "outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    private JsonNode structureProblem(MvcResult result, int status, String code) throws Exception {
        var error = (ObjectNode) body(result, status);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(error.path("code").asText()).isEqualTo("QUIZ_STRUCTURE_" + code);
        assertThat(error.toString()).doesNotContain("Exception", "SELECT", "Published passage", "Reached", "SQL");
        error.remove(List.of("instance", "timestamp"));
        return error;
    }

    private MvcResult request(Persona persona, MockHttpServletRequestBuilder request, JsonNode body) throws Exception {
        SecurityContextHolder.clearContext();
        if (persona != null) {
            request.header("Authorization", "Bearer " + persona.token());
        }
        if (body != null) {
            request.contentType("application/json").content(body.toString());
        }
        return mvc.perform(request).andReturn();
    }

    private void assertAcknowledgement(JsonNode ack, UUID quiz, long version, List<UUID> order) {
        assertThat(ack.size()).isEqualTo(5);
        assertThat(uuid(ack, "quizId")).isEqualTo(quiz);
        assertThat(ack.path("publicationVersion").longValue()).isEqualTo(version);
        var saved = fresh(() -> sql.query("""
                SELECT r.schema_version, BIN_TO_UUID(q.question_id), BIN_TO_UUID(q.id)
                FROM quiz_revisions r JOIN quiz_revision_items i ON i.quiz_revision_id = r.id
                JOIN question_revisions q ON q.id = i.question_revision_id
                WHERE r.id = UUID_TO_BIN(?) AND r.quiz_id = UUID_TO_BIN(?) ORDER BY i.authored_position
                """, (row, index) -> new Item(row.getInt(1), UUID.fromString(row.getString(2)),
                UUID.fromString(row.getString(3))), uuid(ack, "quizRevisionId").toString(), quiz.toString()));
        assertThat(saved).extracting(Item::questionId).containsExactlyElementsOf(order);
        assertThat(saved).extracting(Item::schemaVersion).containsOnly(ack.path("revisionSchemaVersion").intValue());
        assertThat(ack.path("questionRevisionIds")).extracting(id -> UUID.fromString(id.asText()))
                .containsExactlyElementsOf(saved.stream().map(Item::revisionId).toList());
    }

    private State state(UUID quiz) {
        return fresh(() -> {
            var head = sql.query("""
                    SELECT publication_version, BIN_TO_UUID(revision_id)
                    FROM quiz_publication_heads WHERE quiz_id = UUID_TO_BIN(?)
                    """, (row, i) -> Map.entry(row.getLong(1), UUID.fromString(row.getString(2))), quiz.toString());
            return new State(head.isEmpty() ? 0 : head.get(0).getKey(), head.isEmpty() ? null : head.get(0).getValue(),
                    count("quiz_publications", quiz), count("quiz_publication_receipts", quiz));
        });
    }

    private int count(String table, UUID quiz) {
        return sql.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE quiz_id = UUID_TO_BIN(?)",
                Integer.class, quiz.toString());
    }

    private <T> T fresh(java.util.function.Supplier<T> work) {
        return tx.execute(status -> work.get());
    }

    private static void expect(MvcResult result, int status) {
        assertThat(result.getResponse().getStatus()).isEqualTo(status);
    }

    private JsonNode body(MvcResult result, int expectedStatus) throws Exception {
        expect(result, expectedStatus);
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private JsonNode problem(MvcResult result, int status, String code) throws Exception {
        var body = (ObjectNode) body(result, status);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(body.path("code").asText()).isEqualTo("QUIZ_PUBLICATION_" + code);
        assertThat(body.toString()).doesNotContain("Exception", "select ", "checkpoint", "SQL");
        body.remove(List.of("instance", "timestamp"));
        return body;
    }

    private static UUID uuid(JsonNode node, String field) {
        return UUID.fromString(node.path(field).asText());
    }

    private static String server() {
        if (!PORT.matches("[0-9]{1,5}")) {
            throw new IllegalArgumentException("Invalid test MySQL port");
        }
        return "jdbc:mysql://127.0.0.1:" + PORT + "/";
    }

    private static JdbcTemplate admin() {
        return new JdbcTemplate(new DriverManagerDataSource(server() + OPTIONS, ADMIN_USER, ADMIN_PASSWORD));
    }

    private record Persona(UUID id, String token) { }
    private record Draft(UUID id, List<UUID> questions) { }
    private record Item(int schemaVersion, UUID questionId, UUID revisionId) { }
    private record State(long version, UUID revisionId, int revisions, int receipts) { }
    private record Wire(long statements, long rows, long bytes) { }
    private record BindingQueries(long selects, long inserts) {
        BindingQueries since(BindingQueries before) {
            return new BindingQueries(selects - before.selects, inserts - before.inserts);
        }
    }
    private enum FaultMode { ROLLBACK, LOSE_ACKNOWLEDGEMENT }

    private static final class DiagnosticCapture implements AutoCloseable {
        private final Logger logger;
        private final Level previousLevel;
        private final boolean previousAdditivity;
        private final ListAppender<ILoggingEvent> events;

        private DiagnosticCapture(String name, Level level) {
            logger = (Logger) LoggerFactory.getLogger(name);
            previousLevel = logger.getLevel();
            previousAdditivity = logger.isAdditive();
            Thread requestThread = Thread.currentThread();
            events = new ListAppender<>() {
                @Override
                protected void append(ILoggingEvent event) {
                    if (Thread.currentThread() == requestThread) {
                        event.prepareForDeferredProcessing();
                        super.append(event);
                    }
                }
            };
            events.setContext(logger.getLoggerContext());
            events.start();
            logger.addAppender(events);
            logger.setAdditive(false);
            logger.setLevel(level);
        }

        String text() {
            return events.list.stream().map(event -> event.getFormattedMessage()
                    + (event.getThrowableProxy() == null ? "" : ThrowableProxyUtil.asString(event.getThrowableProxy())))
                    .collect(java.util.stream.Collectors.joining("\n"));
        }

        @Override
        public void close() {
            logger.detachAppender(events);
            logger.setLevel(previousLevel);
            logger.setAdditive(previousAdditivity);
            events.stop();
        }
    }

    static Clock publicationClock() { return CLOCK; }

    static final class PublicationClock extends Clock {
        private volatile Instant instant;

        void at(Instant value) { instant = value; }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) {
            var fixed = instant;
            return fixed == null ? Clock.system(zone) : Clock.fixed(fixed, zone);
        }
        @Override public Instant instant() {
            var fixed = instant;
            return fixed == null ? Instant.now() : fixed;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Config {
        @Bean TopicGrants topicGrants() { return new TopicGrants(); }

        @Bean AccommodationRetentionFixture retentionInstallation(JdbcTemplate sql) {
            return new AccommodationRetentionFixture(SCENARIO_INSTALLATION, CLOCK, sql);
        }

        @Bean AssignmentAdministrationAuthority deadlineAuthority(JdbcTemplate sql, QuizPracticeSourceRepository permissions) {
            return new AssignmentAdministrationAuthority() {
                @Override public boolean allows(Head head, UUID actor, PermissionName permission) {
                    return (head.ownerId().equals(actor)
                            || permission == PermissionName.ATTEMPT_RESTORE_PLATFORM_FAULT && platformRestorer(head, actor))
                            && permissions.lockPermissions(actor).contains(permission.name());
                }

                @Override public Set<UUID> lockEligibleUsers(Head head, Set<UUID> candidates) {
                    var eligible = new HashSet<UUID>();
                    var scope = """
                            FROM fixture_scenario_assignment
                            WHERE assignment_id=UUID_TO_BIN(?) AND teacher=UUID_TO_BIN(?)
                              AND organization_id <=> UUID_TO_BIN(?)
                            """;
                    var args = new ArrayList<String>();
                    args.add(head.assignmentId().toString());
                    args.add(head.ownerId().toString());
                    args.add(Objects.toString(head.scope().organizationId(), null));
                    // The locked head supplies the owner. Check the fixture scope without taking
                    // a shared lock on any arbitrary learner as a side effect of the owner check.
                    if (candidates.contains(head.ownerId()) && Boolean.TRUE.equals(sql.queryForObject(
                            "SELECT EXISTS (SELECT 1 " + scope + ")", Boolean.class, args.toArray()))) {
                        eligible.add(head.ownerId());
                    }
                    var members = candidates.stream().filter(id -> !id.equals(head.ownerId())).toList();
                    if (!members.isEmpty()) {
                        var ids = String.join(",", Collections.nCopies(members.size(), "UUID_TO_BIN(?)"));
                        members.forEach(id -> args.add(id.toString()));
                        eligible.addAll(sql.query("SELECT BIN_TO_UUID(member_id) " + scope
                                + " AND member_id IN (" + ids + ") AND current_access FOR SHARE",
                                (row, index) -> UUID.fromString(row.getString(1)), args.toArray()));
                    }
                    candidates.stream().filter(candidate -> !eligible.contains(candidate) && platformRestorer(head, candidate))
                            .toList().forEach(eligible::add);
                    return eligible;
                }

                private boolean platformRestorer(Head head, UUID actor) {
                    return !sql.query("""
                            SELECT 1 FROM fixture_formal_restore_operator
                            WHERE assignment_id=UUID_TO_BIN(?) AND operator_id=UUID_TO_BIN(?) FOR SHARE
                            """, (row, index) -> true, head.assignmentId().toString(), actor.toString()).isEmpty();
                }

                @Override public List<AccessEntry> independentGrants(Head head, UUID after, int limit) {
                    return List.of();
                }

                @Override public AuditPolicy auditPolicy(Head head) {
                    return new AuditPolicy(SCENARIO_INSTALLATION, 1, CLOCK.instant().plus(90, ChronoUnit.DAYS));
                }
            };
        }

        @Bean AssignmentManagementAuthority scenarioAssignmentManagement(JdbcTemplate sql, QuizPracticeSourceRepository permissions) {
            return context -> permissions.lockPermissions(context.actorId()).contains(context.action().permission().name())
                    && !sql.query("""
                    SELECT 1 FROM fixture_scenario_assignment
                    WHERE assignment_id=UUID_TO_BIN(?) AND teacher=UUID_TO_BIN(?)
                        AND organization_id <=> UUID_TO_BIN(?) FOR SHARE
                    """, (row, index) -> true, context.assignmentId().toString(), context.actorId().toString(),
                    Objects.toString(context.scope().organizationId(), null)).isEmpty();
        }

        @Bean AssignmentSourceVerifier scenarioAssignmentSource(JdbcTemplate sql) {
            return (actor, scope, definition) -> {
                var members = sql.query("""
                        SELECT BIN_TO_UUID(f.member_id) FROM fixture_scenario_assignment f
                        JOIN quiz_revisions r ON r.id=f.revision AND r.owner_id=f.source_owner
                        WHERE f.teacher=UUID_TO_BIN(?) AND f.roster=UUID_TO_BIN(?) AND f.revision=UUID_TO_BIN(?)
                            AND f.organization_id <=> UUID_TO_BIN(?)
                        FOR SHARE
                        """, (row, index) -> UUID.fromString(row.getString(1)), actor.toString(),
                        definition.audience().sourceVersionId().toString(), definition.quizRevisionId().toString(),
                        Objects.toString(scope.organizationId(), null));
                if (!Set.copyOf(members).equals(Set.copyOf(definition.audience().memberIds()))) {
                    throw new AssignmentPublicationException(AssignmentPublicationException.Reason.INVALID_REFERENCE);
                }
                return members.stream().collect(java.util.stream.Collectors.toMap(member -> member, member -> "Synthetic learner"));
            };
        }

        @Bean AssignmentParticipantAuthority scenarioAssignmentParticipant(JdbcTemplate sql, QuizPracticeSourceRepository permissions,
                PublicationFaults faults) {
            return new AssignmentParticipantAuthority() {
                @Override public Access lockAccess(Binding binding, UUID revision) {
                    var result = lockAttemptAccess(binding, revision, PermissionName.ATTEMPT_CREATE);
                    return result == null ? null : result.access();
                }

                @Override public AttemptAccess lockAttemptAccess(Binding binding, UUID revision, PermissionName required) {
                    var failure = faults.scenarioAccessFailure;
                    if (failure != null) throw failure;
                    var granted = permissions.lockPermissions(binding.subjectId());
                    var organization = binding.scope().organizationId();
                    if (!granted.contains(required.name()) || sql.query("""
                            SELECT 1 FROM fixture_scenario_assignment
                            WHERE assignment_id=UUID_TO_BIN(?) AND teacher=UUID_TO_BIN(?)
                                AND member_id=UUID_TO_BIN(?) AND current_access
                                AND organization_id <=> UUID_TO_BIN(?) FOR SHARE
                            """, (row, index) -> true, binding.assignmentId().toString(), binding.ownerId().toString(),
                            binding.subjectId().toString(), Objects.toString(organization, null)).isEmpty()) return null;
                    var membership = binding.scope().kind() == ScopeKind.PERSONAL ? Verification.NOT_APPLICABLE
                            : scenarioOrganizationMember(sql, binding.subjectId(), organization) ? Verification.VERIFIED : Verification.DENIED;
                    return new AttemptAccess(new Access(Verification.VERIFIED, Verification.VERIFIED, membership),
                            granted.contains(PermissionName.ATTEMPT_CREATE.name()));
                }
            };
        }

        @Bean AccommodationInspectionAuthority inspectionAuthority(JdbcTemplate sql, Clock clock) {
            return (actor, permission, target) -> {
                assertThat(permission).isEqualTo("ATTEMPT_ACCOMMODATION_READ");
                boolean permitted = !sql.query("""
                        SELECT 1 FROM fixture_accommodation_inspector i
                        JOIN fixture_scenario_assignment s USING (assignment_id)
                        WHERE i.actor_id=UUID_TO_BIN(?) AND i.assignment_id=UUID_TO_BIN(?)
                          AND i.attempt_id=UUID_TO_BIN(?) AND i.publication_id=UUID_TO_BIN(?)
                          AND i.learner_id=UUID_TO_BIN(?) AND i.organization_id <=> UUID_TO_BIN(?)
                          AND s.organization_id <=> i.organization_id AND s.member_id=i.learner_id
                          AND s.current_access AND s.revision=UUID_TO_BIN(?) FOR SHARE
                        """, (row, index) -> true, actor.toString(), target.assignment().toString(),
                        target.attempt().toString(), target.publication().toString(), target.learner().toString(),
                        Objects.toString(target.organization(), null), target.revision().toString()).isEmpty();
                return java.util.Optional.of(new AccommodationInspectionAuthority.Decision(SCENARIO_INSTALLATION,
                        target.organization(), permitted, 1, clock.instant().plusSeconds(86400)));
            };
        }

        @Bean ScenarioInspectionAuthority scenarioInspection(JdbcTemplate sql) {
            return new ScenarioInspectionAuthority() {
                private Grant grant(UUID installation, UUID organization, ExecutionAudit.Purpose purpose, boolean operator) {
                    return new Grant(installation, organization, purpose, CLOCK.instant().plus(90, ChronoUnit.DAYS), operator);
                }

                @Override public java.util.Optional<Grant> graph(UUID actor, UUID quiz, UUID revision) {
                    var scoped = sql.query("""
                            SELECT BIN_TO_UUID(installation_id),BIN_TO_UUID(organization_id),purpose
                            FROM fixture_scenario_operator_graph
                            WHERE actor_id=UUID_TO_BIN(?) AND quiz_id=UUID_TO_BIN(?) AND revision_id=UUID_TO_BIN(?) FOR SHARE
                            """, (row, index) -> grant(UUID.fromString(row.getString(1)), UUID.fromString(row.getString(2)),
                                    ExecutionAudit.Purpose.valueOf(row.getString(3)), true),
                            actor.toString(), quiz.toString(), revision.toString()).stream().findFirst();
                    return scoped.or(() -> java.util.Optional.of(grant(SCENARIO_INSTALLATION, null,
                            ExecutionAudit.Purpose.DISPUTE, false)));
                }

                @Override public java.util.Optional<Grant> history(UUID actor, UUID quiz, UUID revision, UUID assignment,
                        UUID publication, UUID organization, UUID learner, UUID attempt) {
                    return sql.query("""
                            SELECT purpose FROM fixture_scenario_inspection
                            WHERE assignment_id=UUID_TO_BIN(?) AND actor_id=UUID_TO_BIN(?)
                              AND learner_id=UUID_TO_BIN(?) AND organization_id <=> UUID_TO_BIN(?) AND allowed FOR SHARE
                            """, (row, index) -> grant(SCENARIO_INSTALLATION, organization, ExecutionAudit.Purpose.valueOf(row.getString(1)),
                                    false), assignment.toString(), actor.toString(),
                            learner.toString(), Objects.toString(organization, null)).stream().findFirst();
                }
            };
        }

        @Bean PublicationFaults publicationFaults(JdbcTemplate sql) { return new PublicationFaults(sql); }
    }

    @FunctionalInterface
    private interface CountCheckpoint {
        void reach() throws InterruptedException;
    }

    @FunctionalInterface
    private interface AssignedStartCheckpoint {
        void reach(UUID assignment, UUID attempt) throws InterruptedException;
    }

    @Aspect
    static class PublicationFaults {
        FaultMode adaptiveMode;
        boolean adaptiveReached;
        List<Wire> adaptiveReads;
        List<BindingQueries> adaptiveBindings;

        @Around("execution(* uk.gegc.quizmaker.features.question.application.PublishedQuestionContractService.bind(..))")
        Object measureAdaptiveBindings(ProceedingJoinPoint point) throws Throwable {
            return measureBindings(point, adaptiveBindings);
        }

        @Around("execution(* uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuizRevisionRepository.findById(..))")
        Object measureAdaptiveSource(ProceedingJoinPoint point) throws Throwable {
            return measureReads(point, adaptiveReads);
        }

        @Around("execution(* uk.gegc.quizmaker.features.quiz.infra.repository.JdbcAdaptiveConfigurationRepository.record(..))")
        Object afterAdaptiveReceipt(ProceedingJoinPoint point) throws Throwable {
            var result = point.proceed();
            if (adaptiveMode == null) return result;
            assertThat(sql.queryForObject("""
                    SELECT COUNT(*) FROM quiz_adaptive_receipts r JOIN quiz_adaptive_configurations c
                        ON c.id=r.configuration_id WHERE r.command_id=UUID_TO_BIN(?)
                    """, Integer.class, point.getArgs()[2].toString())).isOne();
            adaptiveReached = true;
            if (adaptiveMode == FaultMode.ROLLBACK) throw new IllegalStateException("Reached adaptive receipt");
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { throw new IllegalStateException("Lost publication acknowledgement"); }
            });
            return result;
        }

        FaultMode activityStartMode;
        UUID activityAttemptWritten;
        List<Wire> activityMetadataReads;
        final ThreadLocal<CountCheckpoint> activityBindingCheckpoint = new ThreadLocal<>();
        final ThreadLocal<CountCheckpoint> assignedActivityLifecycleCheckpoint = new ThreadLocal<>();
        final ThreadLocal<UUID> rejectScheduledRegistration = new ThreadLocal<>();
        volatile AssignedStartCheckpoint assignedStart;
        volatile AssignedStartCheckpoint assignedActivityWrites;
        List<Wire> assignedActivityPreviewReads;

        @Around("execution(* uk.gegc.quizmaker.features.attempt.application.impl.AttemptLifecycleServiceImpl.lock(..))")
        Object afterAssignedParticipantLifecycleLock(ProceedingJoinPoint point) throws Throwable {
            var result = point.proceed();
            var checkpoint = assignedActivityLifecycleCheckpoint.get();
            if (checkpoint != null) checkpoint.reach();
            return result;
        }

        @Around("execution(* uk.gegc.quizmaker.features.result.infra.repository.JdbcScheduledReleaseRepository.insert(..))")
        Object afterScheduledRegistration(ProceedingJoinPoint point) throws Throwable {
            var result = point.proceed();
            var work = (ScheduledRelease) point.getArgs()[0];
            if (work.submissionId().equals(rejectScheduledRegistration.get())) {
                throw new ResultReleaseException(ResultReleaseException.Reason.UNAVAILABLE);
            }
            return result;
        }

        @Around("execution(* uk.gegc.quizmaker.features.assignment.application.impl.AssignmentStartContextServiceImpl.lockPreviewPublication(..))")
        Object measureAssignedActivityPreview(ProceedingJoinPoint point) throws Throwable {
            return measureReads(point, assignedActivityPreviewReads);
        }

        @Around("execution(* uk.gegc.quizmaker.features.attempt.infra.repository.JdbcAssignedActivityNoticeRepository.bind(..))")
        Object afterAssignedActivityNotice(ProceedingJoinPoint point) throws Throwable {
            var result = point.proceed();
            var checkpoint = assignedActivityWrites;
            if (Boolean.TRUE.equals(result) && checkpoint != null) {
                var notice = (UUID) point.getArgs()[0];
                var start = (uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Acknowledgement) point.getArgs()[1];
                checkpoint.reach(notice, start.attemptId());
            }
            return result;
        }

        @Around("execution(* uk.gegc.quizmaker.features.quiz.infra.repository.JdbcCompletionActivityPublicationRepository.read(..))")
        Object measureActivityMetadata(ProceedingJoinPoint point) throws Throwable {
            return measureReads(point, activityMetadataReads);
        }

        @Around("execution(* uk.gegc.quizmaker.features.attempt.infra.repository.JdbcCompletionActivityNoticeRepository.bind(..))")
        Object afterActivityBinding(ProceedingJoinPoint point) throws Throwable {
            var result = point.proceed();
            var checkpoint = activityBindingCheckpoint.get();
            if (checkpoint != null) checkpoint.reach();
            var mode = activityStartMode;
            if (mode == null) return result;
            var attempt = (UUID) point.getArgs()[0];
            assertThat(sql.queryForObject("""
                    SELECT COUNT(*) FROM attempt_activity_publication_binding WHERE attempt_id=UUID_TO_BIN(?)
                    """, Integer.class, attempt.toString())).isOne();
            activityAttemptWritten = attempt;
            if (mode == FaultMode.ROLLBACK) {
                throw new org.springframework.dao.DataAccessResourceFailureException("Reached activity binding");
            }
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { throw new IllegalStateException("Lost activity start acknowledgement"); }
            });
            return result;
        }

        volatile UUID failedScenarioStart;
        boolean observeBranchDecisionLock;
        DatabaseConflictException.Kind branchDecisionConflict;
        RuntimeException scenarioAccessFailure;

        @Around("execution(* uk.gegc.quizmaker.features.assignment.infra.repository.JdbcAssignmentPublicationRepository.bindAttempt(..))")
        Object afterAssignedBinding(ProceedingJoinPoint point) throws Throwable {
            Object result = point.proceed();
            var checkpoint = assignedStart;
            if (Boolean.TRUE.equals(result) && checkpoint != null) {
                var reference = (uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference) point.getArgs()[0];
                checkpoint.reach(reference.assignmentId(), (UUID) point.getArgs()[1]);
            }
            return result;
        }

        @Around("execution(* uk.gegc.quizmaker.features.attempt.infra.repository.JdbcBranchingRepository.record(..))")
        Object observeBranchDecisionLock(ProceedingJoinPoint call) throws Throwable {
            if (!observeBranchDecisionLock) return call.proceed();
            int original = sql.queryForObject("SELECT @@SESSION.innodb_lock_wait_timeout", Integer.class);
            sql.execute("SET SESSION innodb_lock_wait_timeout=1");
            try {
                return call.proceed();
            } catch (RuntimeException failure) {
                DatabaseConflictException.from(failure).ifPresent(conflict -> branchDecisionConflict = conflict.kind());
                throw failure;
            } finally {
                sql.execute("SET SESSION innodb_lock_wait_timeout=" + original);
            }
        }

        private final JdbcTemplate sql;
        boolean rejectScenarioAudit;
        boolean scenarioAuditReached;
        volatile CountCheckpoint scenarioAuditCheckpoint;
        List<Wire> scenarioInspectionReads;

        @Around("execution(* uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditRepository.append(..))")
        Object afterAuditWrite(ProceedingJoinPoint call) throws Throwable {
            var result = call.proceed();
            var checkpoint = scenarioAuditCheckpoint;
            if (checkpoint != null) checkpoint.reach();
            if (rejectScenarioAudit) {
                var fact = (ExecutionAudit.Fact) call.getArgs()[0];
                assertThat(fact.operation()).isEqualTo(ExecutionAudit.Operation.PROTECTED_INVESTIGATION);
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM execution_audit_delivery WHERE fact_id=UUID_TO_BIN(?)",
                        Integer.class, fact.id().toString())).isOne();
                scenarioAuditReached = true;
                throw new ExecutionAuditException(ExecutionAuditException.Reason.UNAVAILABLE);
            }
            return result;
        }

        volatile FaultMode mode;
        volatile CyclicBarrier contenders;
        volatile boolean reached;
        volatile FaultMode translationMode;
        volatile CyclicBarrier translationContenders;
        volatile boolean translationReached;
        volatile FaultMode rubricMode;
        volatile boolean rubricReached;
        volatile UUID rubricWrittenRevision;
        List<Wire> rubricReads;
        boolean sectionRollback;
        boolean sectionReached;
        boolean sectionLostAcknowledgement;
        List<Wire> layoutReads;
        FaultMode scenarioMode;
        UUID scenarioWrite;
        List<Wire> scenarioReads;
        List<BindingQueries> scenarioBindingQueries;
        boolean observeScenarioContractLock;
        DatabaseConflictException.Kind scenarioContractConflict;
        final Set<Long> gatedThreads = ConcurrentHashMap.newKeySet();
        final ThreadLocal<CountCheckpoint> afterQuestionCount = new ThreadLocal<>();
        final ThreadLocal<CountCheckpoint> scenarioReceiptCheckpoint = new ThreadLocal<>();
        final ThreadLocal<Runnable> draftLockCheckpoint = new ThreadLocal<>();

        PublicationFaults(JdbcTemplate sql) { this.sql = sql; }

        @Around("execution(* uk.gegc.quizmaker.features.question.domain.repository.QuestionRepository.count*(..))")
        Object afterQuestionCount(ProceedingJoinPoint call) throws Throwable {
            Object result = call.proceed();
            var checkpoint = afterQuestionCount.get();
            if (checkpoint != null) checkpoint.reach();
            return result;
        }

        @Around("execution(* uk.gegc.quizmaker.features.quiz.domain.repository.QuizRubricRepository.insertPublication(..))")
        Object afterRubricWrite(ProceedingJoinPoint call) throws Throwable {
            Object result = call.proceed();
            var mode = rubricMode;
            if (mode == null) return result;
            var publication = (QuizRubricAuthoring.Published) call.getArgs()[4];
            assertThat(sql.queryForObject("""
                    SELECT COUNT(*) FROM author_rubric_publications p
                    JOIN question_revisions q ON p.question_revision_id=q.id WHERE p.id=UUID_TO_BIN(?)
                    """, Integer.class, publication.rubricVersionId().toString())).isOne();
            rubricWrittenRevision = publication.questionRevisionId();
            if (mode == FaultMode.ROLLBACK) {
                rubricReached = true;
                throw new org.springframework.dao.DataAccessResourceFailureException("Reached rubric write checkpoint");
            }
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() {
                    rubricReached = true;
                    throw new IllegalStateException("Lost rubric publication acknowledgement");
                }
            });
            return result;
        }

        @Around("execution(* uk.gegc.quizmaker.features.quiz.domain.repository.QuizCaseContentRepository.insert(..))")
        Object afterCaseWrite(ProceedingJoinPoint call) throws Throwable {
            Object result = call.proceed();
            if (sectionRollback) {
                assertThat(sql.queryForObject("""
                        SELECT COUNT(*) FROM quiz_revision_case_texts WHERE quiz_revision_id=UUID_TO_BIN(?)
                        """, Integer.class, call.getArgs()[0].toString())).isPositive();
                sectionReached = true;
                throw new org.springframework.dao.DataAccessResourceFailureException("Reached section publication checkpoint");
            }
            if (sectionLostAcknowledgement) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCommit() {
                        sectionReached = true;
                        throw new IllegalStateException("Lost section publication acknowledgement");
                    }
                });
            }
            return result;
        }

        @Around("execution(* uk.gegc.quizmaker.features.quiz.domain.repository.QuizScenarioAuthoringRepository.record(..))")
        Object afterScenarioWrite(ProceedingJoinPoint call) throws Throwable {
            Object result = call.proceed();
            var checkpoint = scenarioReceiptCheckpoint.get();
            if (checkpoint != null) checkpoint.reach();
            if (scenarioMode == null) return result;
            var receipt = (uk.gegc.quizmaker.features.quiz.domain.repository.QuizScenarioAuthoringRepository.Receipt) call.getArgs()[3];
            assertThat(sql.queryForObject("""
                    SELECT COUNT(*) FROM quiz_scenario_author_receipts r
                    JOIN quiz_scenario_graphs g ON g.quiz_revision_id=r.revision_id
                    WHERE r.revision_id=UUID_TO_BIN(?) AND g.entry_node_id IS NOT NULL
                    """, Integer.class, receipt.revisionId().toString())).isOne();
            assertThat(sql.queryForObject("""
                    SELECT COUNT(*) FROM quiz_revision_items i JOIN question_revision_contract_bindings b
                    ON b.question_revision_id=i.question_revision_id WHERE i.quiz_revision_id=UUID_TO_BIN(?)
                    """, Integer.class, receipt.revisionId().toString())).isEqualTo(3);
            scenarioWrite = receipt.revisionId();
            if (scenarioMode == FaultMode.ROLLBACK) {
                throw new org.springframework.dao.DataAccessResourceFailureException("Reached scenario write checkpoint");
            }
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { throw new IllegalStateException("Lost scenario acknowledgement"); }
            });
            return result;
        }

        @Around("execution(* uk.gegc.quizmaker.features.question.domain.repository.QuestionContractBindingRepository.lockQuestionRevisions(..))")
        Object observeContractLock(ProceedingJoinPoint call) throws Throwable {
            if (!observeScenarioContractLock) return call.proceed();
            int original = sql.queryForObject("SELECT @@SESSION.innodb_lock_wait_timeout", Integer.class);
            sql.execute("SET SESSION innodb_lock_wait_timeout=2");
            try {
                return call.proceed();
            } catch (RuntimeException failure) {
                DatabaseConflictException.from(failure).ifPresent(conflict -> scenarioContractConflict = conflict.kind());
                throw failure;
            } finally {
                sql.execute("SET SESSION innodb_lock_wait_timeout=" + original);
            }
        }

        @Around("execution(* uk.gegc.quizmaker.features.question.application.QuestionRevisionContractService.bindPublication(..))")
        Object measureScenarioPublicationBindings(ProceedingJoinPoint call) throws Throwable {
            return measureBindings(call, scenarioBindingQueries);
        }

        private Object measureBindings(ProceedingJoinPoint call, List<BindingQueries> measurements) throws Throwable {
            if (measurements == null) return call.proceed();
            long connection = sql.queryForObject("SELECT CONNECTION_ID()", Long.class);
            var observer = admin();
            var before = bindingQueries(observer, connection);
            var result = call.proceed();
            measurements.add(bindingQueries(observer, connection).since(before));
            return result;
        }

        private static BindingQueries bindingQueries(JdbcTemplate observer, long connection) {
            return observer.queryForObject("""
                    SELECT SUM(IF(e.EVENT_NAME='statement/sql/select',e.COUNT_STAR,0)) AS selects,
                           SUM(IF(e.EVENT_NAME='statement/sql/insert',e.COUNT_STAR,0)) AS inserts
                    FROM performance_schema.threads t
                    JOIN performance_schema.events_statements_summary_by_thread_by_event_name e USING (THREAD_ID)
                    WHERE t.PROCESSLIST_ID=?
                    """, (row, index) -> new BindingQueries(row.getLong("selects"), row.getLong("inserts")), connection);
        }

        @Around("execution(* uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository.findById(..))"
                + " || execution(* uk.gegc.quizmaker.features.quiz.domain.repository.QuestionSourceScopeRepository.lockSources(..))"
                + " || execution(* uk.gegc.quizmaker.features.question.application.QuestionRevisionContractService.resolve(..))")
        Object measureScenarioReads(ProceedingJoinPoint call) throws Throwable {
            return measureReads(call, scenarioReads);
        }

        @Around("execution(* uk.gegc.quizmaker.features.attempt.domain.repository.ScenarioInspectionRepository.decisions(..))")
        Object measureScenarioInspectionReads(ProceedingJoinPoint call) throws Throwable {
            return measureReads(call, scenarioInspectionReads);
        }

        List<Wire> branchEvidenceReads;

        @Around("execution(* uk.gegc.quizmaker.features.quiz.domain.repository.ScenarioExecutionSource.readQuestions(..))"
                + " || execution(* uk.gegc.quizmaker.features.attempt.domain.repository.BranchingRepository.answers(..))")
        Object measureBranchEvidenceReads(ProceedingJoinPoint call) throws Throwable {
            return measureReads(call, branchEvidenceReads);
        }

        @Around("execution(* uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository.findAuthorLayout(..))")
        Object measureLayoutReads(ProceedingJoinPoint call) throws Throwable {
            return measureReads(call, layoutReads);
        }

        @Around("execution(* uk.gegc.quizmaker.features.quiz.domain.repository.QuizRubricRepository.published(..))")
        Object measureRubricReads(ProceedingJoinPoint call) throws Throwable {
            return measureReads(call, rubricReads);
        }

        private Object measureReads(ProceedingJoinPoint call, List<Wire> measurements) throws Throwable {
            if (measurements == null) return call.proceed();
            long connection = sql.queryForObject("SELECT CONNECTION_ID()", Long.class);
            var observer = admin();
            var before = wire(observer, connection);
            var result = call.proceed();
            var after = wire(observer, connection);
            var difference = new Wire(after.statements() - before.statements(), after.rows() - before.rows(),
                    after.bytes() - before.bytes());
            measurements.add(difference);
            return result;
        }

        @Around("execution(* uk.gegc.quizmaker.features.question.domain.repository.QuestionTranslationRepository.lockStream(..))")
        Object beforeTranslationLock(ProceedingJoinPoint call) throws Throwable {
            var barrier = translationContenders;
            if (barrier != null) barrier.await(60, TimeUnit.SECONDS);
            return call.proceed();
        }

        @Around("execution(* uk.gegc.quizmaker.features.question.domain.repository.QuestionTranslationRepository.insert(..))")
        Object afterTranslationInsert(ProceedingJoinPoint call) throws Throwable {
            Object result = call.proceed();
            if (translationMode == FaultMode.ROLLBACK) {
                assertThat(sql.queryForObject("""
                        SELECT COUNT(*) FROM question_translation_versions
                        WHERE question_revision_id=UUID_TO_BIN(?) AND command_id=UUID_TO_BIN(?)
                        """, Integer.class, call.getArgs()[0].toString(), call.getArgs()[1].toString())).isOne();
                translationReached = true;
                throw new org.springframework.dao.DataAccessResourceFailureException("Reached translation write checkpoint");
            }
            if (translationMode == FaultMode.LOSE_ACKNOWLEDGEMENT) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCommit() {
                        translationReached = true;
                        throw new IllegalStateException("Lost translation commit acknowledgement");
                    }
                });
            }
            return result;
        }

        @Around("execution(* uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository.draft(..))")
        Object beforeDraftLock(ProceedingJoinPoint call) throws Throwable {
            var checkpoint = draftLockCheckpoint.get();
            if (checkpoint != null && Boolean.TRUE.equals(call.getArgs()[1])) checkpoint.run();
            CyclicBarrier barrier = contenders;
            if (barrier != null && Boolean.TRUE.equals(call.getArgs()[1])
                    && gatedThreads.add(Thread.currentThread().getId())) {
                barrier.await(60, TimeUnit.SECONDS);
            }
            return call.proceed();
        }

        @Around("execution(* uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository.record(..))")
        Object afterReceiptWrite(ProceedingJoinPoint call) throws Throwable {
            Object result = call.proceed();
            if (mode == FaultMode.ROLLBACK) {
                var command = (Command) call.getArgs()[0];
                assertThat(sql.queryForObject("""
                        SELECT COUNT(*) FROM quiz_publication_receipts r JOIN quiz_publication_heads h
                          ON h.quiz_id = r.quiz_id AND h.revision_id = r.revision_id
                        WHERE r.quiz_id = UUID_TO_BIN(?) AND r.command_id = UUID_TO_BIN(?)
                        """, Integer.class, command.quizId().toString(), command.commandId().toString())).isOne();
                reached = true;
                throw new IllegalStateException("Reached publication write checkpoint");
            }
            if (mode == FaultMode.LOSE_ACKNOWLEDGEMENT) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        reached = true;
                        throw new IllegalStateException("Lost commit acknowledgement after checkpoint");
                    }
                });
            }
            return result;
        }
    }
}
