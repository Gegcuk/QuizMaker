package uk.gegc.quizmaker.features.attempt.response;

import uk.gegc.quizmaker.shared.testing.MySqlFixtureCleanup;
import uk.gegc.quizmaker.features.attempt.api.*;
import uk.gegc.quizmaker.features.attempt.application.ResponseBatchAcceptanceService;
import uk.gegc.quizmaker.features.result.application.PublicPracticeResultWork;
import uk.gegc.quizmaker.features.result.application.impl.AutomaticResultServiceImpl;
import uk.gegc.quizmaker.features.result.application.impl.ImmediateResultReleaseServiceImpl;
import uk.gegc.quizmaker.features.result.application.impl.PublicPracticeResultWorkImpl;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcPublicPracticeResultWorkRepository;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcResultNotificationEventRepository;
import uk.gegc.quizmaker.features.result.infra.scheduling.PublicPracticeResultScheduler;
import uk.gegc.quizmaker.features.attempt.application.ResponseBatchAcceptanceService.*;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatch.*;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ItemFeedback;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatchException;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.ParticipantForm;
import uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import jakarta.validation.Validator;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.application.impl.*;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.*;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.infra.repository.*;
import uk.gegc.quizmaker.features.category.domain.model.Category;
import uk.gegc.quizmaker.features.category.domain.repository.CategoryRepository;
import uk.gegc.quizmaker.features.media.application.SavedImageStorage;
import uk.gegc.quizmaker.features.media.application.impl.RetainedImageServiceImpl;
import uk.gegc.quizmaker.features.media.config.MediaStorageProperties;
import uk.gegc.quizmaker.features.media.domain.model.SavedImageVersion;
import uk.gegc.quizmaker.features.question.application.*;
import uk.gegc.quizmaker.features.question.application.impl.*;
import uk.gegc.quizmaker.features.question.config.BaselineQuestionContractConfig;
import uk.gegc.quizmaker.features.question.domain.model.*;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionRepository;
import uk.gegc.quizmaker.features.question.infra.factory.QuestionHandlerFactory;
import uk.gegc.quizmaker.features.question.infra.handler.*;
import uk.gegc.quizmaker.features.question.infra.repository.JdbcQuestionContractBindingRepository;
import uk.gegc.quizmaker.features.quiz.application.QuizPracticeSourceService;
import uk.gegc.quizmaker.features.quiz.application.QuizRevisionPublicationService;
import uk.gegc.quizmaker.features.quiz.application.impl.QuizPracticeSourceServiceImpl;
import uk.gegc.quizmaker.features.quiz.application.impl.QuizRevisionPublicationServiceImpl;
import uk.gegc.quizmaker.features.quiz.domain.model.*;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication.Command;
import uk.gegc.quizmaker.features.quiz.domain.repository.*;
import uk.gegc.quizmaker.features.quiz.infra.publication.PublicationContent;
import uk.gegc.quizmaker.features.quiz.infra.repository.*;
import uk.gegc.quizmaker.features.user.application.impl.AuthenticatedUserLookupImpl;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.shared.security.AppPermissionEvaluator;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException;
import static uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException.Reason.*;

/** Real publication and five-family bindings feed the real atomic start. Only external storage is fake. */
@Tag("db-serial")
@ImportAutoConfiguration(ValidationAutoConfiguration.class)
@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test-mysql")
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.flyway.enabled=true",
        "quizmaker.attempts.practice-feedback-enabled=true", "quizmaker.attempts.participant-view-enabled=true",
        "quizmaker.attempts.response-acceptance-enabled=true"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import({uk.gegc.quizmaker.features.attempt.support.PracticeLanguageTestConfig.class,
        uk.gegc.quizmaker.features.attempt.infra.repository.JdbcBranchingRepository.class, uk.gegc.quizmaker.features.attempt.infra.repository.JdbcNavigationRepository.class, QuizRevisionPublicationServiceImpl.class, JdbcQuizPublicationRepository.class, JdbcQuizRevisionRepository.class,
        JdbcQuestionSourceScopeRepository.class, PublicationContent.class, RetainedImageServiceImpl.class,
        AppPermissionEvaluator.class, QuestionHandlerFactory.class,
        McqSingleHandler.class, McqMultiHandler.class, TrueFalseHandler.class, FillGapHandler.class, OrderingHandler.class,
        HotspotHandler.class, OpenQuestionHandler.class, MatchingHandler.class, ComplianceHandler.class,
        QuestionContractRegistryImpl.class, QuestionRevisionContractServiceImpl.class, JdbcQuestionContractBindingRepository.class,
        PublishedQuestionContractServiceImpl.class, BaselineQuestionContractConfig.class,
        FixedFormMaterializerImpl.class, FormOptionOrderServiceImpl.class,
        JdbcFixedFormRepository.class, JdbcFormOptionOrderRepository.class,
        ResponseAcceptanceServiceImpl.class, JdbcAcceptedResponseRepository.class,
        PracticeFeedback.class, PracticeHintServiceImpl.class, JdbcPracticeFeedbackRepository.class,
        ParticipantAttemptViewServiceImpl.class, JdbcAttemptViewRouteRepository.class, InitialParticipantViewDisclosureReader.class,
        InitialParticipantViewMediaReader.class, JdbcAttemptSubmissionRepository.class,
        SubmittedAttemptSourceImpl.class, JdbcSubmittedAttemptRepository.class,
        AttemptSubmissionServiceImpl.class, AttemptTerminalSubmissionImpl.class, AcceptedSubmissionResponseFinalizer.class,
        JdbcAnswerDraftRepository.class, AutomaticResultServiceImpl.class, ImmediateResultReleaseServiceImpl.class,
        PublicPracticeResultWorkImpl.class, JdbcPublicPracticeResultWorkRepository.class, JdbcResultNotificationEventRepository.class,
        uk.gegc.quizmaker.features.result.application.impl.ParticipantResultServiceImpl.class,
        uk.gegc.quizmaker.features.result.application.impl.ResultDisclosureServiceImpl.class,
        uk.gegc.quizmaker.features.result.infra.repository.JdbcAutomaticResultRepository.class,
        uk.gegc.quizmaker.features.result.infra.repository.JdbcResultReleaseRepository.class,
        AttemptReadFactsServiceImpl.class, AttemptDeliveryServiceImpl.class, AttemptAccessServiceImpl.class, JdbcAttemptAccessRepository.class, uk.gegc.quizmaker.features.attempt.infra.repository.JdbcUngradedActivityRepository.class, AttemptStartServiceImpl.class, uk.gegc.quizmaker.features.attempt.application.impl.AttemptTimingServiceImpl.class, uk.gegc.quizmaker.features.attempt.infra.repository.JdbcAttemptTimingRepository.class, AttemptAllowanceServiceImpl.class, JdbcAttemptAllowanceRepository.class, RetakeEligibilityServiceImpl.class, PublicationAttemptEntryReader.class, QuizPracticeSourceServiceImpl.class, JdbcQuizPracticeSourceRepository.class,
        AuthenticatedSubjectResolverImpl.class, AuthenticatedUserLookupImpl.class,
        AttemptPresetServiceImpl.class, AttemptPolicyResolverImpl.class, PolicySnapshotServiceImpl.class,
        JdbcPolicySnapshotRepository.class, QuestionSelectionServiceImpl.class,
        uk.gegc.quizmaker.features.attempt.infra.selection.HmacSelectionSeedSource.class,
        AttemptSubjectServiceImpl.class, JdbcAttemptSubjectRepository.class,
        AttemptLifecycleServiceImpl.class, JdbcLifecycleStateRepository.class,
        ExecutionTraceServiceImpl.class, JdbcExecutionTraceRepository.class,
        CommandReceiptServiceImpl.class, JdbcCommandReceiptRepository.class,
        uk.gegc.quizmaker.features.attempt.application.impl.ResponseBatchAcceptanceServiceImpl.class,
        uk.gegc.quizmaker.features.attempt.infra.repository.JdbcResponseBatchResultRepository.class,
        ResponseAcceptanceMySqlIntegrationTest.Config.class})
class ResponseAcceptanceMySqlIntegrationTest {
    @Autowired ResponseBatchAcceptanceService batches;
    @Autowired ParticipantAttemptViewService views;
    @Autowired(required = false) PracticeHintService hints;
    @Autowired(required = false) PracticeFeedback practice;
    @ParameterizedTest @ValueSource(ints = {-1, 1, 4, 8, 2})
    void incompatibleCallersRejectAtEveryEntryBeforeIdentityOrDomainSql(int isolation) {
        var revision = prepared();
        var start = starts.start(command(revision, AnswerOrder.AUTHORED, "rc-context"));
        var answer = answer(start.attemptId(), delivery.read(start.attemptId()).form().items().get(2), 1, "rc-answer");
        var batchRequest = batch(start.attemptId(), delivery.read(start.attemptId()).form().items(), 1, "rc-batch");
        var before = targetSnapshot();
        List<Runnable> entries = List.of(
                () -> starts.start(command(revision, AnswerOrder.AUTHORED, "rejected-start")),
                () -> responses.accept(answer),
                () -> batches.acceptBatch(batchRequest),
                () -> hints.request(hint(start.attemptId(), answer.formItemId(), 1, "rc-hint")),
                () -> delivery.read(start.attemptId()),
                () -> context.getBean(AttemptReadFactsService.class).read(start.attemptId(), AttemptReadFactsService.Purpose.ACCEPT_RESPONSE));
        for (var entry : isolation == 2 ? entries.subList(0, 4) : entries) {
            var outer = new TransactionTemplate(manager); outer.setIsolationLevel(isolation); outer.setReadOnly(isolation == 2);
            outer.executeWithoutResult(status -> {
                if (isolation != 2) assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isNotEqualTo("READ-COMMITTED");
                sql.queryForObject("SELECT COUNT(*) FROM attempt_accepted_response", Integer.class); // Establish an RR snapshot.
                observer().reset();
                assertThatThrownBy(entry::run).isInstanceOfSatisfying(
                        uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException.class, failure -> {
                            assertThat(failure.reason().name()).isEqualTo(isolation == 2 ? "READ_ONLY" : "INCOMPATIBLE_ISOLATION");
                            assertThat(failure.getCause()).isNull(); assertThat(failure.getSuppressed()).isEmpty();
                        });
                assertThat(observer().selects).isEmpty();
                status.setRollbackOnly();
            });
        }
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(responses.accept(answer).replayed()).isFalse();
    }

    @Test void standaloneIdentityReceiptFactsAndDeliveryActuallyUseRcOnDefaultRrConnections() {
        var revision = prepared();
        assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
        var observed = new HashSet<String>();
        observer().beforeSql = (statement, connection) -> {
            if (statement.startsWith("SELECT @@transaction_isolation")) return;
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("READ-COMMITTED");
            if (statement.contains("users")) observed.add("identity");
            if (statement.contains("attempt_command_receipt")) observed.add("receipt");
            if (statement.contains("question_revisions")) observed.add("content");
            if (statement.contains("attempt_accepted_response")) observed.add("response");
        };
        try {
            var started = starts.start(command(revision, AnswerOrder.AUTHORED, "observed-rc"));
            var form = delivery.read(started.attemptId());
            var accepted = responses.accept(answer(started.attemptId(), form.form().items().get(2), 1, "observed-answer"));
            assertThat(accepted.replayed()).isFalse();
            assertThat(delivery.read(started.attemptId()).stateVersion()).isEqualTo(2);
        } finally { observer().reset(); }
        assertThat(observed).containsExactlyInAnyOrder("identity", "receipt", "content", "response");
        assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void jpaCallerFlushesInputsRefreshesJdbcOutputsAndKeepsUnrelatedPendingChanges(boolean rollback) {
        var start = starts.start(command(prepared(), AnswerOrder.AUTHORED, "jpa-start"));
        var answer = answer(start.attemptId(), delivery.read(start.attemptId()).form().items().get(2), 1, "jpa-answer");
        UUID categoryId = tx.execute(s -> quizzes.findById(quizId).orElseThrow().getCategory().getId());
        String oldEmail = sql.queryForObject("SELECT email FROM users WHERE user_id=UUID_TO_BIN(?)", String.class, ownerId.toString());
        String oldName = tx.execute(s -> categories.findById(categoryId).orElseThrow().getName());
        sql.update("UPDATE users SET is_active=false WHERE user_id=UUID_TO_BIN(?)", ownerId.toString());
        tx.executeWithoutResult(status -> {
            var em = org.springframework.orm.jpa.EntityManagerFactoryUtils.getTransactionalEntityManager(
                    ((org.springframework.orm.jpa.JpaTransactionManager) manager).getEntityManagerFactory());
            var owner = users.findById(ownerId).orElseThrow();
            owner.setActive(true); owner.setEmailVerified(true);
            em.flush(); // The caller explicitly publishes pending inputs to JDBC within the same transaction.
            assertThat(sql.queryForObject("SELECT email_verified FROM users WHERE user_id=UUID_TO_BIN(?)", Boolean.class, ownerId.toString())).isTrue();
            var unrelated = categories.findById(categoryId).orElseThrow(); unrelated.setName("pending-905-category");
            // The real identity/access checks must see the caller's flushed activation.
            assertThat(responses.accept(answer).replayed()).isFalse();
            sql.update("UPDATE users SET email='jdbc-905@example.invalid' WHERE user_id=UUID_TO_BIN(?)", ownerId.toString());
            assertThat(owner.getEmail()).isEqualTo(oldEmail); // JDBC does not update the persistence context.
            em.refresh(owner); // Refresh just this output; never clear unrelated managed changes.
            assertThat(owner.getEmail()).isEqualTo("jdbc-905@example.invalid");
            assertThat(em.contains(unrelated)).isTrue(); assertThat(unrelated.getName()).isEqualTo("pending-905-category");
            assertThat(sql.queryForObject("SELECT category_name FROM categories WHERE category_id=UUID_TO_BIN(?)", String.class, categoryId.toString())).isEqualTo(oldName);
            if (rollback) status.setRollbackOnly();
        });
        assertThat(count("attempt_accepted_response")).isEqualTo(rollback ? 0 : 1);
        assertThat(count("attempt_command_receipt")).isEqualTo(rollback ? 1 : 2);
        assertThat(count("attempt_trace_event")).isEqualTo(rollback ? 2 : 3);
        assertThat(sql.queryForObject("SELECT row_version FROM attempt_lifecycle_state", Long.class)).isEqualTo(rollback ? 1 : 2);
        assertThat(sql.queryForObject("SELECT email FROM users WHERE user_id=UUID_TO_BIN(?)", String.class, ownerId.toString()))
                .isEqualTo(rollback ? oldEmail : "jdbc-905@example.invalid");
        assertThat(tx.<String>execute(s -> categories.findById(categoryId).orElseThrow().getName()))
                .isEqualTo(rollback ? oldName : "pending-905-category");
        assertThat(sql.queryForObject("SELECT is_active FROM users WHERE user_id=UUID_TO_BIN(?)", Boolean.class, ownerId.toString())).isEqualTo(!rollback);
        if (rollback) sql.update("UPDATE users SET is_active=true WHERE user_id=UUID_TO_BIN(?)", ownerId.toString());
        assertThat(responses.accept(answer).replayed()).isEqualTo(!rollback);
    }

    static final String SCHEMA = "attempt_acceptance_" + UUID.randomUUID().toString().replace("-", "");
    static JdbcTemplate admin;
    private static MySqlFixtureCleanup cleanupBatch;
    static boolean schemaCreated;
    @DynamicPropertySource static void database(DynamicPropertyRegistry p) {
        String port = System.getenv().getOrDefault("TEST_MYSQL_PORT", "3306");
        if (!port.matches("[0-9]{1,5}")) throw new IllegalArgumentException("Invalid test MySQL port");
        String base = "jdbc:mysql://127.0.0.1:" + port + "/";
        String options = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&connectTimeout=5000&socketTimeout=30000";
        String user = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root");
        String password = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root");
        admin = new JdbcTemplate(new DriverManagerDataSource(base + options, user, password));
        admin.execute("CREATE DATABASE " + SCHEMA + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        schemaCreated = true;
        cleanupBatch = new MySqlFixtureCleanup(base + SCHEMA + options, user, password);
        p.add("spring.datasource.url", () -> base + SCHEMA + options);
        p.add("spring.datasource.username", () -> user); p.add("spring.datasource.password", () -> password);
    }
    @AfterAll static void dropDatabase() { if (schemaCreated) admin.execute("DROP DATABASE " + SCHEMA); }

    static class AdjustableClock extends Clock {
        volatile Instant now=Instant.parse("2026-11-05T12:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now,zone); }
        @Override public Instant instant() { return now; }
    }
    @TestConfiguration(proxyBeanMethods = false)
    @EnableAspectJAutoProxy
    static class Config {
        @Bean Clock clock() { return new AdjustableClock(); }
        @Bean SimpleMeterRegistry metrics() { return new SimpleMeterRegistry(); }
        @Bean MediaStorageProperties mediaProperties() { return new MediaStorageProperties(); }
        @Bean SavedImageStorage storage() {
            return new SavedImageStorage() {
                public Source inspect(String key) { throw new AssertionError("Text fixture must not call storage"); }
                public void retain(SavedImageVersion v) { throw new AssertionError("Text fixture must not call storage"); }
                public void verify(SavedImageVersion v) { throw new AssertionError("Text fixture must not call storage"); }
            };
        }
        @Bean static BeanPostProcessor measuredSql() {
            return new BeanPostProcessor() {
                @Override public Object postProcessAfterInitialization(Object bean, String name) {
                    return bean instanceof DataSource ds && !(bean instanceof AcceptanceDataSource) ? new AcceptanceDataSource(ds) : bean;
                }
            };
        }
    }
    @Autowired AttemptSubmissionService submissions;
    @Autowired PublicPracticeResultWork resultWork;
    @Autowired AttemptAccessService access;
    @Autowired Validator validator;
    @Autowired ResponseAcceptanceService responses;
    @Autowired AttemptDeliveryService delivery;
    @Autowired org.springframework.context.ApplicationContext context;
    final com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
    @Autowired PublishedQuestionContractService binding;
    @Autowired QuizRevisionPublicationService publications;
    @Autowired QuizRepository quizzes;
    @Autowired QuestionRepository questions;
    @Autowired UserRepository users;
    @Autowired CategoryRepository categories;
    @Autowired JdbcTemplate sql;
    @Autowired DataSource source;
    @Autowired PlatformTransactionManager manager;
    @Autowired AttemptStartService starts;
    @Autowired AttemptLifecycleService lifecycle;
    @Autowired SimpleMeterRegistry metrics;
    static final List<QuestionType> FAMILIES = List.of(QuestionType.MCQ_SINGLE, QuestionType.MCQ_MULTI,
            QuestionType.TRUE_FALSE, QuestionType.FILL_GAP, QuestionType.ORDERING);
    static final List<String> TARGET_TABLES = List.of("attempt_result_notification_event", "attempt_result_release",
            "attempt_result_created", "attempt_automatic_grade", "attempt_automatic_result",
            "attempt_finalization_intent", "attempt_submission", "attempt_practice_feedback", "attempt_response_batch_result", "attempt_timing", "attempt_start_binding", "attempt_allowance_scope", "attempt_unclassified_publication", "attempt_accepted_response", "attempt_trace_event", "attempt_trace_identity", "attempt_trace_stream",
            "attempt_navigation", "attempt_command_receipt", "attempt_participant_subject", "attempt_lifecycle_state", "attempt_form_option",
            "attempt_form_item_option_order", "attempt_form_option_order", "attempt_form_item", "attempt_form_selection", "attempt_form", "attempt_policy_snapshot");
    AcceptanceDataSource observer() { return (AcceptanceDataSource) source; }
    TransactionTemplate tx;
    String username;
    UUID ownerId, quizId;


    @BeforeEach void setup() {
        ((AdjustableClock)context.getBean(Clock.class)).now=Instant.parse("2026-11-05T12:00:00Z");
        tx = new TransactionTemplate(manager); tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED); observer().reset();
        createParticipantQuiz("acceptance-" + UUID.randomUUID().toString().substring(0, 12));
    }

    private void createParticipantQuiz(String name) {
        username = name;
        // The setup helpers join this transaction. Each participant starts with a committed, independent quiz.
        tx.executeWithoutResult(status -> {
            ownerId = user(username, true);
            grant(ownerId, "ATTEMPT_READ", "ATTEMPT_CREATE");
            quizId = newQuiz();
        });
        authenticate(username);
    }

    @AfterEach void cleanup() {
        observer().reset(); SecurityContextHolder.clearContext();
        var statements = new ArrayList<String>();
        TARGET_TABLES.forEach(table -> statements.add("DELETE FROM " + table));
        for (String table : List.of("question_revision_contract_bindings", "quiz_publication_receipts", "quiz_publication_heads",
                "quiz_revision_images", "quiz_publications", "quiz_revision_items", "question_option_revisions", "question_revisions",
                "quiz_revisions", "quiz_questions", "question_tags", "question_source_confirmations", "questions", "quizzes",
                "categories", "user_roles", "users")) statements.add("DELETE FROM " + table);
        statements.add("DELETE rp FROM role_permissions rp JOIN roles r ON r.role_id=rp.role_id WHERE r.role_name LIKE 'acceptance-%'");
        statements.add("DELETE FROM roles WHERE role_name LIKE 'acceptance-%'");
        cleanupBatch.execute(statements);
    }


    @ParameterizedTest @EnumSource(AnswerOrder.class)
    void fiveRealFamiliesAcceptOnceAndReplayFromNewServiceWithOriginalVersion(AnswerOrder order) {
        var started = starts.start(command(prepared(), order, "start"));
        var view = delivery.read(started.attemptId());
        var commands = new ArrayList<ResponseAcceptanceService.Command>();
        var results = new ArrayList<ResponseAcceptanceService.Result>();
        for (var item : view.form().items()) {
            var command = answer(started.attemptId(), item, 1 + commands.size(), "answer-" + commands.size());
            commands.add(command); var result = responses.accept(command); results.add(result);
            assertThat(result.replayed()).isFalse(); assertThat(result.stateVersion()).isEqualTo(commands.size() + 1);
        }
        var committed = targetSnapshot();
        for (int i = 0; i < commands.size(); i++) {
            var replay = recreated().accept(commands.get(i));
            assertThat(replay.replayed()).isTrue();
            assertThat(replay.acceptedResponseId()).isEqualTo(results.get(i).acceptedResponseId());
            assertThat(replay.stateVersion()).isEqualTo(results.get(i).stateVersion());
        }
        assertThat(targetSnapshot()).isEqualTo(committed);
        assertThat(count("attempt_accepted_response")).isEqualTo(5);
        assertThat(count("attempt_trace_event")).isEqualTo(7);
        assertThat(count("attempt_command_receipt")).isEqualTo(6);
        assertThat(sql.queryForObject("SELECT execution_state FROM attempt_lifecycle_state", String.class)).isEqualTo("IN_PROGRESS");
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM answers", Integer.class)).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_accepted_response a JOIN question_revision_contract_bindings b " +
                "ON a.question_revision_id=b.question_revision_id WHERE a.response_contract_id=b.response_contract_id " +
                "AND a.response_contract_version=b.response_contract_version", Integer.class)).isEqualTo(5);
        var choice = view.form().items().get(0);
        String chosen = stableInput(choice).path("selectedOptionId").asText();
        String expectedKey = sql.queryForObject("SELECT source_key FROM question_option_revisions WHERE id=UUID_TO_BIN(?)", String.class, chosen);
        assertThat(sql.queryForObject("SELECT JSON_UNQUOTE(JSON_EXTRACT(normalized_response,'$.selectedOptionId')) " +
                "FROM attempt_accepted_response WHERE form_item_id=UUID_TO_BIN(?)", String.class, choice.id().toString())).isEqualTo(expectedKey);
    }

    @ParameterizedTest @ValueSource(strings = {"answer", "feedback", "lifecycle", "trace", "receipt"})
    void failureAfterRealWriteRollsBackEveryEffectAndSameCommandCanSucceed(String checkpoint) {
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "start"));
        var request = answer(started.attemptId(), delivery.read(started.attemptId()).form().items().get(2), 1, "answer");
        var before = targetSnapshot(); var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            boolean selected = switch (checkpoint) {
                case "answer" -> statement.startsWith("INSERT INTO attempt_accepted_response");
                case "feedback" -> statement.stripLeading().startsWith("INSERT INTO attempt_practice_feedback");
                case "lifecycle" -> statement.stripLeading().startsWith("UPDATE attempt_lifecycle_state");
                case "trace" -> statement.stripLeading().startsWith("INSERT INTO attempt_trace_event");
                case "receipt" -> statement.stripLeading().startsWith("UPDATE attempt_command_receipt");
                default -> false;
            };
            if (selected && reached.compareAndSet(false, true)) throw new SQLException("private-response-marker", "HY000");
        };
        assertThatThrownBy(() -> responses.accept(request)).isInstanceOf(ResponseAcceptanceException.class)
                .hasMessageNotContaining("private-response-marker").hasNoCause();
        assertThat(reached).isTrue(); observer().reset();
        assertThat(targetSnapshot()).isEqualTo(before); // independent transactions, before fixture cleanup
        assertThat(recreated().accept(request).replayed()).isFalse();
        assertThat(count("attempt_accepted_response")).isEqualTo(1);
    }

    @ParameterizedTest @CsvSource({"1213,RETRYABLE", "1205,IN_PROGRESS", "0,UNAVAILABLE"})
    void nestedQuestionReadPreservesDatabaseFailureAndRollsBackTheReservation(int code, String reason) {
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "start"));
        var request = answer(started.attemptId(), delivery.read(started.attemptId()).form().items().get(2), 1, "answer");
        var before = targetSnapshot(); var reached = failNestedQuestionLock(code);
        try {
            assertThatThrownBy(() -> responses.accept(request)).isInstanceOfSatisfying(ResponseAcceptanceException.class, failure -> {
                assertThat(failure.reason().name()).isEqualTo(reason);
                assertThat(failure.getSuppressed()).isEmpty();
            }).hasNoCause().hasMessageNotContaining("private-nested-read-marker");
            assertThat(reached).hasValue(1); // No automatic retry, even for the retryable classification.
        } finally { observer().reset(); }
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(recreated().accept(request).replayed()).isFalse();
        assertThat(count("attempt_accepted_response")).isEqualTo(1);
        assertThat(count("attempt_trace_event")).isEqualTo(3);
        assertThat(count("attempt_command_receipt")).isEqualTo(2);
    }

    @ParameterizedTest @CsvSource({"1213,UNAVAILABLE", "1205,BUSY"})
    void deliveryKeepsItsExistingDatabaseConflictResponse(int code, String reason) {
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "start"));
        var before = targetSnapshot(); var reached = failNestedQuestionLock(code);
        try {
            assertThatThrownBy(() -> delivery.read(started.attemptId()))
                    .isInstanceOfSatisfying(uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.class,
                            failure -> assertThat(failure.reason().name()).isEqualTo(reason))
                    .hasNoCause().hasMessageNotContaining("private-nested-read-marker");
            assertThat(reached).hasValue(1);
        } finally { observer().reset(); }
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(delivery.read(started.attemptId()).form().items()).hasSize(5);
    }

    private AtomicInteger failNestedQuestionLock(int code) {
        var reached = new AtomicInteger();
        observer().beforeSql = (statement, connection) -> {
            if (statement.startsWith("SELECT locked.id FROM (")) {
                reached.incrementAndGet();
                throw new SQLException("private-nested-read-marker", code == 1213 ? "40001" : code == 1205 ? "HY000" : "08006", code);
            }
        };
        return reached;
    }

    @ParameterizedTest @CsvSource({"2,false", "4,false", "2,true", "4,true"})
    void realDeadlockInsideQuestionReadIsRetryableAndSameCommandRecovers(int isolation, boolean batched) throws Exception {
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "start"));
        var item = delivery.read(started.attemptId()).form().items().get(2);
        var request = answer(started.attemptId(), item, 1, "answer");
        var batchRequest = batch(started.attemptId(),delivery.read(started.attemptId()).form().items(),1,"deadlock-batch");
        String question = sql.queryForObject("SELECT BIN_TO_UUID(question_revision_id) FROM attempt_form_item_option_order " +
                "WHERE item_id=UUID_TO_BIN(?)", String.class, item.id().toString());
        sql.execute("CREATE TABLE acceptance_deadlock_weight(id INT PRIMARY KEY, n INT NOT NULL) ENGINE=InnoDB");
        sql.batchUpdate("INSERT INTO acceptance_deadlock_weight VALUES (?,0)",
                IntStream.range(0, 100).mapToObj(i -> new Object[]{i}).toList());
        var before = targetSnapshot(); var locked = new CountDownLatch(1); var reading = new CountDownLatch(1);
        var workers = Executors.newSingleThreadExecutor(); var reached = new AtomicInteger();
        try {
            var blocker = workers.submit(() -> {
                try (var connection = source.getConnection()) {
                    connection.setTransactionIsolation(isolation); connection.setAutoCommit(false);
                    try {
                        // More changed rows than acceptance: InnoDB selects the command as the cheaper victim.
                        try (var statement = connection.createStatement()) { statement.executeUpdate("UPDATE acceptance_deadlock_weight SET n=n+1"); }
                        lockRow(connection, "SELECT id FROM question_revisions WHERE id=UUID_TO_BIN(?) FOR UPDATE", question);
                        locked.countDown(); await(reading);
                        lockRow(connection, "SELECT attempt_id FROM attempt_lifecycle_state WHERE attempt_id=UUID_TO_BIN(?) FOR UPDATE",
                                started.attemptId().toString());
                    } finally { connection.rollback(); }
                }
                return true;
            });
            await(locked);
            observer().beforeSql = (statement, connection) -> {
                if (statement.startsWith("SELECT locked.id FROM (")) { reached.incrementAndGet(); reading.countDown(); }
            };
            var commandTransaction = new TransactionTemplate(manager); commandTransaction.setIsolationLevel(Connection.TRANSACTION_READ_COMMITTED);
            assertThatThrownBy(() -> commandTransaction.execute(s -> batched ? batches.acceptBatch(batchRequest) : responses.accept(request)))
                    .isInstanceOfSatisfying(ResponseAcceptanceException.class, failure -> {
                        assertThat(failure.reason()).isEqualTo(ResponseAcceptanceException.Reason.RETRYABLE);
                        assertThat(failure.getSuppressed()).isEmpty();
                    }).hasNoCause();
            assertThat(blocker.get(15, TimeUnit.SECONDS)).isTrue();
            assertThat(reached).hasValue(1);
            assertThat(observer().sqlErrorCodes).containsExactly(1213); // Actual driver error, not a fault hook.
            observer().reset();
            assertThat(targetSnapshot()).isEqualTo(before); // New transactions after the deadlock and before cleanup.
            assertThat(sql.queryForObject("SELECT SUM(n) FROM acceptance_deadlock_weight", Integer.class)).isZero();
            if (batched) {
                var accepted = freshBatch().acceptBatch(batchRequest); assertThat(accepted.replayed()).isFalse();
                assertThat(freshBatch().acceptBatch(batchRequest).responses()).isEqualTo(accepted.responses());
                assertThat(count("attempt_accepted_response")).isEqualTo(5); assertThat(count("attempt_trace_event")).isEqualTo(7);
            } else {
                var accepted = recreated().accept(request); assertThat(accepted.replayed()).isFalse();
                assertThat(recreated().accept(request).acceptedResponseId()).isEqualTo(accepted.acceptedResponseId());
                assertThat(count("attempt_accepted_response")).isEqualTo(1); assertThat(count("attempt_trace_event")).isEqualTo(3);
            }
            assertThat(count("attempt_command_receipt")).isEqualTo(2);
        } finally {
            reading.countDown(); workers.shutdownNow();
            assertThat(workers.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
            observer().reset(); sql.execute("DROP TABLE acceptance_deadlock_weight");
        }
    }

    private static void lockRow(Connection connection, String query, String id) throws SQLException {
        try (var statement = connection.prepareStatement(query)) {
            statement.setString(1, id);
            try (var rows = statement.executeQuery()) { assertThat(rows.next()).isTrue(); }
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void commitUncertaintyReconcilesThroughFreshReceiptWithoutRepeatingAnAnswer(boolean committed) {
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "start"));
        var request = answer(started.attemptId(), delivery.read(started.attemptId()).form().items().get(2), 1, "answer");
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("UPDATE attempt_command_receipt") && reached.compareAndSet(false, true)) {
                if (committed) observer().failAfterCommit.set(true); else observer().failBeforeCommit.set(true);
            }
        };
        rejected(request, "UNKNOWN_OUTCOME"); observer().reset();
        assertThat(reached).isTrue();
        assertThat(count("attempt_accepted_response")).isEqualTo(committed ? 1 : 0);
        var replay = recreated().accept(request);
        assertThat(replay.replayed()).isEqualTo(committed);
        assertThat(count("attempt_accepted_response")).isEqualTo(1);
        assertThat(count("attempt_trace_event")).isEqualTo(3);
        assertThat(count("attempt_command_receipt")).isEqualTo(2);
    }

    @ParameterizedTest @CsvSource({"2,equal", "2,changed", "2,different-key"})
    void independentConcurrentCommandsHaveARealWinnerAndOneDurableAnswer(int isolation, String variant) throws Exception {
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "start"));
        var request = answer(started.attemptId(), delivery.read(started.attemptId()).form().items().get(2), 1, "answer");
        var other = new ResponseAcceptanceService.Command(request.attemptId(), request.formItemId(), 1,
                CommandReceipt.Key.from(variant.equals("different-key") ? "other" : "answer"), request.type(),
                variant.equals("changed") ? json.createObjectNode().put("answer", false) : request.response());
        var ready = new CountDownLatch(2); var go = new CountDownLatch(1); var workers = Executors.newFixedThreadPool(2);
        try {
            var one = workers.submit(() -> race(request, isolation, ready, go));
            var two = workers.submit(() -> race(other, isolation, ready, go));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue(); go.countDown();
            var results = List.of(one.get(20, TimeUnit.SECONDS), two.get(20, TimeUnit.SECONDS));
            var successes = results.stream().filter(ResponseAcceptanceService.Result.class::isInstance)
                    .map(ResponseAcceptanceService.Result.class::cast).toList();
            assertThat(successes.stream().filter(r -> !r.replayed())).hasSize(1);
            if (variant.equals("equal")) {
                assertThat(successes).hasSize(2);
                assertThat(successes).extracting(ResponseAcceptanceService.Result::acceptedResponseId).containsOnly(successes.get(0).acceptedResponseId());
            } else {
                assertThat(successes).hasSize(1);
                assertThat(results.stream().filter(ResponseAcceptanceException.Reason.class::isInstance))
                        .allMatch(reason -> reason == ResponseAcceptanceException.Reason.CONFLICT || reason == ResponseAcceptanceException.Reason.STALE);
            }
            var winner = (ResponseAcceptanceService.Result) results.stream().filter(ResponseAcceptanceService.Result.class::isInstance).findFirst().orElseThrow();
            var winningRequest = results.get(0) instanceof ResponseAcceptanceService.Result ? request : other;
            assertThat(recreated().accept(winningRequest).acceptedResponseId()).isEqualTo(winner.acceptedResponseId());
            assertThat(count("attempt_accepted_response")).isEqualTo(1);
            assertThat(count("attempt_trace_event")).isEqualTo(3);
            assertThat(count("attempt_command_receipt")).isEqualTo(2);
        } finally { go.countDown(); workers.shutdownNow(); }
    }

    private Object race(ResponseAcceptanceService.Command request, int isolation, CountDownLatch ready, CountDownLatch go) {
        authenticate(username); var transaction = new TransactionTemplate(manager); transaction.setIsolationLevel(isolation);
        try { return transaction.execute(s -> { ready.countDown(); await(go); return responses.accept(request); }); }
        catch (ResponseAcceptanceException failure) { return failure.reason(); }
        finally { SecurityContextHolder.clearContext(); }
    }

    @Test void staleForeignItemsWrongFamilyInvalidValuesAndPermissionLossLeaveNoWrites() {
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "start"));
        var item = delivery.read(started.attemptId()).form().items().get(2);
        var request = answer(started.attemptId(), item, 1, "answer");
        var before = targetSnapshot();
        rejected(new ResponseAcceptanceService.Command(request.attemptId(), item.id(), 0, request.key(), item.type(), request.response()), "STALE");
        rejected(new ResponseAcceptanceService.Command(request.attemptId(), UUID.randomUUID(), 1, request.key(), item.type(), request.response()), "NOT_FOUND");
        rejected(new ResponseAcceptanceService.Command(request.attemptId(), item.id(), 1, request.key(), QuestionType.MCQ_MULTI,
                json.createObjectNode().set("selectedOptionIds", json.createArrayNode().add(UUID.randomUUID().toString()))), "INVALID_INPUT");
        rejected(new ResponseAcceptanceService.Command(request.attemptId(), item.id(), 1, request.key(), item.type(), json.createObjectNode()), "INVALID_INPUT");
        assertThat(targetSnapshot()).isEqualTo(before);
        SecurityContextHolder.clearContext(); rejected(request, "UNAUTHENTICATED"); authenticate(username);
        UUID stranger = user("stranger-" + UUID.randomUUID(), true); grant(stranger, "ATTEMPT_CREATE");
        authenticate(users.findById(stranger).orElseThrow().getUsername()); rejected(request, "NOT_FOUND"); authenticate(username);
        var accepted = responses.accept(request);
        var after = targetSnapshot();
        revoke(ownerId, "ATTEMPT_CREATE"); rejected(request, "NOT_FOUND"); assertThat(targetSnapshot()).isEqualTo(after);
        grant(ownerId, "ATTEMPT_CREATE"); assertThat(responses.accept(request).acceptedResponseId()).isEqualTo(accepted.acceptedResponseId());
        // ANSWER uses ATTEMPT_CREATE; lack of the separate read permission must not change this contract.
        revoke(ownerId, "ATTEMPT_READ"); assertThat(responses.accept(request).replayed()).isTrue();
    }

    @Test void aSecondKeyCannotReplaceAcceptedEvidenceAndTerminalFixturesRejectFreshCommands() {
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "start"));
        var items = delivery.read(started.attemptId()).form().items();
        var request = answer(started.attemptId(), items.get(2), 1, "answer");
        responses.accept(request); var before = targetSnapshot();
        rejected(answer(started.attemptId(), items.get(2), 2, "second-key"), "CONFLICT");
        assertThat(targetSnapshot()).isEqualTo(before);
        tx.executeWithoutResult(s -> lifecycle.save(started.attemptId(), 2,
                new AttemptLifecycle.State(1, AttemptLifecycle.Execution.SUBMITTED, AttemptLifecycle.AnswerCollection.COMPLETE)));
        // This is a terminal guard fixture, not proof of the future #529 terminal command.
        var terminal = targetSnapshot();
        rejected(answer(started.attemptId(), items.get(0), 3, "late"), "INACTIVE");
        assertThat(targetSnapshot()).isEqualTo(terminal);
        assertThat(recreated().accept(request).replayed()).isTrue();
    }

    @Test void unknownSavedContractHasNoAnswerAndRestoringItAllowsTheSameRequest() {
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "start"));
        var request = answer(started.attemptId(), delivery.read(started.attemptId()).form().items().get(2), 1, "answer");
        futureResponseContract(request.formItemId(), 2);
        var before = targetSnapshot();
        try {
            rejected(request, "UNSUPPORTED");
            assertThat(targetSnapshot()).isEqualTo(before);
        } finally { futureResponseContract(request.formItemId(), 1); }
        assertThat(responses.accept(request).replayed()).isFalse();
    }

    private void futureResponseContract(UUID itemId, int version) {
        // A coherent future-version fixture, with foreign keys enabled throughout. TRUE_FALSE has no option rows.
        tx.executeWithoutResult(s -> {
            var row = sql.queryForMap("SELECT * FROM attempt_form_item_option_order WHERE item_id=UUID_TO_BIN(?)", itemId.toString());
            assertThat(row.get("option_count")).isEqualTo(0);
            var formBytes=java.nio.ByteBuffer.wrap((byte[])row.get("form_id"));
            UUID formId=new UUID(formBytes.getLong(),formBytes.getLong());
            var form=context.getBean(uk.gegc.quizmaker.features.attempt.domain.repository.FixedFormRepository.class)
                    .findByIds(ownerId,List.of(formId)).get(0);
            var order=context.getBean(uk.gegc.quizmaker.features.attempt.domain.repository.FormOptionOrderRepository.class)
                    .findByIds(ownerId,List.of(formId)).get(0);
            sql.update("DELETE FROM attempt_form_item_option_order WHERE item_id=UUID_TO_BIN(?)", itemId.toString());
            var bytes = java.nio.ByteBuffer.wrap((byte[]) row.get("question_revision_id"));
            var savedBinding = new uk.gegc.quizmaker.features.question.domain.model.contract.QuestionContractBinding(
                    new UUID(bytes.getLong(), bytes.getLong()),
                    new uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion((String) row.get("response_contract_id"), version),
                    new uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion((String) row.get("scoring_contract_id"), (Integer) row.get("scoring_contract_version")));
            sql.update("UPDATE question_revision_contract_bindings SET response_contract_version=?,binding_hash=? WHERE question_revision_id=?",
                    version, savedBinding.fingerprint(), row.get("question_revision_id"));
            row.put("response_contract_version", version);
            sql.update("INSERT INTO attempt_form_item_option_order (" + String.join(",", row.keySet()) + ") VALUES (" +
                    String.join(",", Collections.nCopies(row.size(), "?")) + ")", row.values().toArray());
            // This synthetic future catalogue must be coherent, including its fingerprint.
            // Otherwise #613 correctly reports CORRUPT before the unsupported-version check.
            // No production writer is allowed to reseal an existing form this way.
            var changed=new uk.gegc.quizmaker.features.attempt.domain.model.ordering.FormOptionOrder(formId,order.schemaVersion(),order.policy(),
                    order.items().stream().map(item -> item.formItemId().equals(itemId)
                            ? new uk.gegc.quizmaker.features.attempt.domain.model.ordering.FormOptionOrder.Item(
                            item.formItemId(),item.sourceItemId(),savedBinding,item.optionIds()) : item).toList());
            var digest=uk.gegc.quizmaker.features.attempt.domain.model.form.FormFingerprint.compute(form,changed).digest();
            assertThat(sql.update("UPDATE attempt_form_option_order SET form_fingerprint=? WHERE form_id=?",digest,row.get("form_id"))).isEqualTo(1);
        });
    }

    @Test void duplicateDatabaseWritesCannotBypassTheNaturalKey() {
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "start"));
        responses.accept(answer(started.attemptId(), delivery.read(started.attemptId()).form().items().get(2), 1, "answer"));
        assertThatThrownBy(() -> sql.update("""
                INSERT INTO attempt_accepted_response SELECT UUID_TO_BIN(UUID()),schema_version,attempt_id,form_id,form_item_id,
                question_revision_id,response_contract_id,response_contract_version,normalized_response,UUID_TO_BIN(UUID()),accepted_at
                FROM attempt_accepted_response
                """)).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThat(count("attempt_accepted_response")).isEqualTo(1);
    }

    @Test void acceptanceQueryCountIsBoundedAcrossMultipleParentsAndLargerForms(TestReporter reporter) {
        var measured = new ArrayList<Integer>();
        for (int size : List.of(1, 20)) {
            var requests = new ArrayList<ResponseAcceptanceService.Command>();
            for (int parent = 0; parent < 3; parent++) {
                quizId = newQuiz();
                var revision = publish(0, drafts(QuestionType.TRUE_FALSE, size));
                binding.bind(quizId, revision);
                var started = starts.start(command(revision, AnswerOrder.AUTHORED, "parent-" + size + "-" + parent));
                requests.add(answer(started.attemptId(), delivery.read(started.attemptId()).form().items().get(0), 1, "accept-" + size + "-" + parent));
            }
            observer().selects.clear(); requests.forEach(responses::accept); measured.add(observer().selects.size());
        }
        assertThat(measured.get(0)).isGreaterThan(0); assertThat(measured.get(1)).isEqualTo(measured.get(0));
        reporter.publishEntry("acceptance-selects-three-parents-1-vs-20-items", measured.toString());
    }

    private ResponseAcceptanceService recreated() { return recreated(practice); }

    private ResponseAcceptanceService recreated(PracticeFeedback feedback) {
        return new ResponseAcceptanceServiceImpl(context.getBean(AuthenticatedSubjectResolver.class), access,
                context.getBean(AttemptReadFactsService.class), lifecycle,
                context.getBean(uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository.class),
                new CommandReceiptServiceImpl(context.getBean(uk.gegc.quizmaker.features.attempt.domain.repository.CommandReceiptRepository.class),
                        manager, context.getBean(Clock.class), metrics), context.getBean(ExecutionTraceService.class), context.getBean(Clock.class), metrics, manager, feedback);
    }

    @Test void httpUsesRealAcceptanceAndCannotChangeOrMoveAnAcceptedAnswer() throws Exception {
        var started = starts.start(command(prepared(), AnswerOrder.SHUFFLED_PER_ATTEMPT, "start"));
        var delivered = delivery.read(started.attemptId());
        var items = delivered.form().items();
        var field = uk.gegc.quizmaker.features.attempt.api.dto.AttemptFormResponse.from(delivered)
                .items().get(0).accessibility().responseField();
        var converter = new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter();
        var converters = new ArrayList<org.springframework.http.converter.HttpMessageConverter<?>>(List.of(converter));
        new uk.gegc.quizmaker.features.attempt.api.ResponseAcceptanceJsonConfig().extendMessageConverters(converters);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                new uk.gegc.quizmaker.features.attempt.api.ResponseAcceptanceController(responses, json, java.util.Optional.empty(), validator, java.util.Optional.empty()))
                .setControllerAdvice(new uk.gegc.quizmaker.features.attempt.api.ResponseAcceptanceErrorHandler())
                .setMessageConverters(converters.toArray(org.springframework.http.converter.HttpMessageConverter[]::new)).build();
        String path = "/api/v2/attempts/" + started.attemptId() + "/responses";
        var body = json.createObjectNode().put("formItemId", items.get(0).id().toString()).put("expectedStateVersion", 1);
        var invalidOptionId = UUID.randomUUID().toString();
        var value = body.putObject("response").put("type", "MCQ_SINGLE").put("selectedOptionId", invalidOptionId);
        var before = targetSnapshot();
        var invalid = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                .header("Idempotency-Key", "http-answer").contentType("application/json").content(body.toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnprocessableEntity())
                .andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(invalid).path("code").asText()).isEqualTo("RESPONSE_INVALID_INPUT");
        assertThat(json.readTree(invalid).path("invalidField")).isEqualTo(json.createObjectNode()
                .put("formItemId", items.get(0).id().toString()).put("field", field.name()));
        assertThat(invalid).doesNotContain(invalidOptionId, "http-answer");
        assertThat(targetSnapshot()).isEqualTo(before);

        var outsider = "outsider-" + UUID.randomUUID().toString().substring(0, 8);
        grant(user(outsider, false), "ATTEMPT_CREATE");
        authenticate(outsider);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                .header("Idempotency-Key", "http-answer").contentType("application/json").content(body.toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNotFound())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.invalidField").doesNotExist());
        authenticate(username);
        body.put("formItemId", UUID.randomUUID().toString());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                .header("Idempotency-Key", "http-answer").contentType("application/json").content(body.toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNotFound())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.invalidField").doesNotExist());
        assertThat(targetSnapshot()).isEqualTo(before);
        body.put("formItemId", items.get(0).id().toString());
        value.put("selectedOptionId", stableInput(items.get(0)).path("selectedOptionId").asText());
        String accepted = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                .header("Idempotency-Key", "http-answer").contentType("application/json").content(body.toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andReturn().getResponse().getContentAsString();
        var committed = targetSnapshot();
        String replay = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                .header("Idempotency-Key", "http-answer").contentType("application/json").content(body.toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(replay).path("acceptedResponseId")).isEqualTo(json.readTree(accepted).path("acceptedResponseId"));
        assertThat(json.readTree(replay).path("replayed").booleanValue()).isTrue();
        body.put("formItemId", items.get(1).id().toString());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path).header("Idempotency-Key", "http-answer")
                .contentType("application/json").content(body.toString())).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());
        assertThat(targetSnapshot()).isEqualTo(committed);
    }

    @Test void currentEditorAuthorityAndAccountActivityAreRequiredEvenForReplay() {
        UUID revision = prepared();
        String editor = "accept-editor-" + UUID.randomUUID().toString().substring(0, 8); UUID editorId = user(editor, false);
        grant(editorId, "ATTEMPT_READ", "ATTEMPT_CREATE", "QUESTION_UPDATE", "QUESTION_ADMIN");
        authenticate(editor); var started = starts.start(command(revision, AnswerOrder.AUTHORED, "editor"));
        var items = delivery.read(started.attemptId()).form().items();
        var request = answer(started.attemptId(), items.get(2), 1, "answer");
        var accepted = responses.accept(request); var committed = targetSnapshot();
        sql.update("UPDATE quizzes SET visibility='PUBLIC' WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString());
        revoke(editorId, "QUESTION_UPDATE"); rejected(request, "NOT_FOUND");
        rejected(answer(started.attemptId(), items.get(0), 2, "next"), "NOT_FOUND");
        grant(editorId, "QUESTION_UPDATE");
        sql.update("UPDATE users SET is_active=FALSE WHERE user_id=UUID_TO_BIN(?)", editorId.toString());
        rejected(request, "NOT_FOUND");
        sql.update("UPDATE users SET is_active=TRUE WHERE user_id=UUID_TO_BIN(?)", editorId.toString());
        assertThat(recreated().accept(request).acceptedResponseId()).isEqualTo(accepted.acceptedResponseId());
        assertThat(targetSnapshot()).isEqualTo(committed);
    }

    @Test void itemFromAnotherRealFormAndReusedStartKeyAreRejectedWithoutWrites() {
        UUID revision = prepared();
        var one = starts.start(command(revision, AnswerOrder.AUTHORED, "first-start"));
        // Another authorized subject may start the same publication. Keep identical question
        // revisions so the negative case proves form identity, not merely a different question.
        String editorName = "form-editor-" + UUID.randomUUID().toString().substring(0, 10);
        UUID editor = user(editorName, false);
        grant(editor, "QUESTION_UPDATE", "QUIZ_MODERATE", "ATTEMPT_READ");
        authenticate(editorName);
        var two = starts.start(command(revision, AnswerOrder.AUTHORED, "second-start"));
        var other = delivery.read(two.attemptId()).form().items().get(2);
        authenticate(username);
        var own = delivery.read(one.attemptId()).form().items().get(2);
        String sourceIdentity = "SELECT BIN_TO_UUID(source_item_id) FROM attempt_form_item WHERE form_id=UUID_TO_BIN(?) AND id=UUID_TO_BIN(?)";
        assertThat(sql.queryForObject(sourceIdentity, String.class, two.formId().toString(), other.id().toString()))
                .isEqualTo(sql.queryForObject(sourceIdentity, String.class, one.formId().toString(), own.id().toString()));
        assertThat(other.id()).isNotEqualTo(own.id());
        var before = targetSnapshot();
        rejected(answer(one.attemptId(), other, 1, "answer"), "NOT_FOUND");
        rejected(answer(one.attemptId(), own, 1, "first-start"), "CONFLICT");
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(responses.accept(answer(one.attemptId(), own, 1, "answer")).replayed()).isFalse();
    }

    @Test void receiptExpiryAndCleanupRetainAcceptedEvidence() {
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "start"));
        var request = answer(started.attemptId(), delivery.read(started.attemptId()).form().items().get(2), 1, "answer");
        var accepted = responses.accept(request);
        tx.executeWithoutResult(s -> lifecycle.save(started.attemptId(), 2,
                new AttemptLifecycle.State(1, AttemptLifecycle.Execution.SUBMITTED, AttemptLifecycle.AnswerCollection.COMPLETE)));
        var future = Clock.offset(context.getBean(Clock.class), Duration.ofDays(31));
        var receipts = new CommandReceiptServiceImpl(context.getBean(uk.gegc.quizmaker.features.attempt.domain.repository.CommandReceiptRepository.class),
                manager, future, metrics);
        var later = new ResponseAcceptanceServiceImpl(context.getBean(AuthenticatedSubjectResolver.class), access,
                context.getBean(AttemptReadFactsService.class), lifecycle,
                context.getBean(uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository.class),
                receipts, context.getBean(ExecutionTraceService.class), future, metrics, manager);
        assertThatThrownBy(() -> later.accept(request)).isInstanceOfSatisfying(ResponseAcceptanceException.class,
                ex -> assertThat(ex.reason()).isEqualTo(ResponseAcceptanceException.Reason.EXPIRED));
        Integer purged = tx.execute(s -> receipts.purgeExpired(started.attemptId(), 3, 100));
        assertThat(purged).isEqualTo(2);
        assertThat(count("attempt_accepted_response")).isEqualTo(1);
        assertThat(sql.queryForObject("SELECT BIN_TO_UUID(id) FROM attempt_accepted_response", String.class))
                .isEqualTo(accepted.acceptedResponseId().toString());
        rejected(request, "INACTIVE");
        assertThat(count("attempt_command_receipt")).isZero();
    }

    @ParameterizedTest @ValueSource(ints = {2})
    void callerWithOldSnapshotAcceptsUsingCurrentCommittedState(int isolation) throws Exception {
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "start"));
        var items = delivery.read(started.attemptId()).form().items();
        var snapshot = new CountDownLatch(1); var committed = new CountDownLatch(1); var worker = Executors.newSingleThreadExecutor();
        try {
            var later = worker.submit(() -> {
                authenticate(username); var transaction = new TransactionTemplate(manager); transaction.setIsolationLevel(isolation);
                try { return transaction.execute(s -> {
                    assertThat(sql.queryForObject("SELECT row_version FROM attempt_lifecycle_state", Long.class)).isEqualTo(1);
                    snapshot.countDown(); await(committed);
                    return responses.accept(answer(started.attemptId(), items.get(0), 2, "later"));
                }); } finally { SecurityContextHolder.clearContext(); }
            });
            await(snapshot); responses.accept(answer(started.attemptId(), items.get(2), 1, "first")); committed.countDown();
            assertThat(later.get(20, TimeUnit.SECONDS).stateVersion()).isEqualTo(3);
            assertThat(count("attempt_accepted_response")).isEqualTo(2);
        } finally { committed.countDown(); worker.shutdownNow(); }
    }
    private long count(String table) { return tx.execute(s -> sql.queryForObject("SELECT COUNT(*) FROM " + table, Long.class)); }
    private void rejected(ResponseAcceptanceService.Command c, String reason) {
        assertThatThrownBy(() -> responses.accept(c)).isInstanceOfSatisfying(ResponseAcceptanceException.class,
                ex -> assertThat(ex.reason().name()).isEqualTo(reason)).hasNoCause();
    }
    ResponseAcceptanceService.Command answer(UUID attempt, ParticipantForm.Item item, long version, String key) {
        return new ResponseAcceptanceService.Command(attempt, item.id(), version, CommandReceipt.Key.from(key), item.type(), stableInput(item));
    }
    private ObjectNode stableInput(ParticipantForm.Item item) {
        var value = json.createObjectNode();
        switch (item.type()) {
            case TRUE_FALSE -> value.put("answer", true);
            case MCQ_SINGLE -> value.put("selectedOptionId", ((ParticipantContent.Choices) item.content()).options().get(0).id().toString());
            case MCQ_MULTI -> value.putArray("selectedOptionIds").add(((ParticipantContent.Choices) item.content()).options().get(0).id().toString());
            case ORDERING -> { var ids = value.putArray("orderedItemIds"); ((ParticipantContent.Ordering) item.content()).items().forEach(o -> ids.add(o.id().toString())); }
            case FILL_GAP -> { var entries = value.putArray("answers"); ((ParticipantContent.FillGap) item.content()).gaps()
                    .forEach(g -> entries.addObject().put("gapId", g.id()).put("answer", "Paris")); }
            default -> throw new AssertionError(item.type());
        }
        return value;
    }

    private void revoke(UUID userId, String permission) {
        tx.executeWithoutResult(status -> sql.update("""
                DELETE rp FROM role_permissions rp JOIN user_roles ur ON ur.role_id=rp.role_id
                JOIN permissions p ON p.permission_id=rp.permission_id
                WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name=?
                """, userId.toString(), permission));
    }
    private Map<String, List<String>> targetSnapshot() {
        return tx.execute(status -> {
            Map<String, List<String>> result = new TreeMap<>();
            TARGET_TABLES.forEach(table -> result.put(table, sql.queryForList("SELECT * FROM " + table).stream().map(row -> {
                var ordered = new TreeMap<String, String>();
                row.forEach((key, value) -> ordered.put(key, value instanceof byte[] b ? HexFormat.of().formatHex(b) : String.valueOf(value)));
                return ordered.toString();
            }).sorted().toList()));
            return result;
        });
    }
    private static void await(CountDownLatch latch) {
        await(latch,10);
    }
    private static void await(CountDownLatch latch,int seconds) {
        try { if (!latch.await(seconds, TimeUnit.SECONDS)) throw new AssertionError("Test barrier timeout"); }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new AssertionError(failure); }
    }


    UUID draft(QuestionType type) {
        return drafts(List.of(type)).get(0);
    }

    private List<UUID> drafts(QuestionType type, int count) {
        return drafts(Collections.nCopies(count, type));
    }

    private List<UUID> drafts(List<QuestionType> types) {
        // Commit one quiz's drafts together and keep their authored order for publication.
        return tx.execute(status -> {
            Quiz quiz = quizzes.findById(quizId).orElseThrow();
            var pending = types.stream().map(type -> newDraft(quiz, type)).toList();
            questions.saveAllAndFlush(pending);
            return pending.stream().map(Question::getId).toList();
        });
    }

    private Question newDraft(Quiz quiz, QuestionType type) {
        var question = new Question();
        question.setType(type);
        question.setDifficulty(Difficulty.EASY);
        question.setQuestionText("Frozen " + type);
        var content = (ObjectNode) QuestionContracts.example(type, QuestionContracts.View.AUTHOR);
        if (type == QuestionType.FILL_GAP) {
            content.putArray("options").add("Paris").add("Rome").add("London").add("Berlin").add("Madrid").add("Lisbon").add("Vienna");
        }
        question.setContent(content.toString());
        question.setExplanation("protected-explanation");
        question.establishSourceOwner(ownerId);
        question.setQuizId(new ArrayList<>(List.of(quiz)));
        return question;
    }

    UUID publish(long version, List<UUID> order) { return publications.publish(new Command(1, quizId, UUID.randomUUID(), version, order)).publication().revision().id(); }
    private UUID user(String name, boolean permission) {
        UUID id = tx.execute(s -> {
            var u = new User(); u.setUsername(name); u.setEmail(name + "@example.invalid"); u.setHashedPassword("test-only");
            u.setActive(true); u.setRoles(new HashSet<>()); return users.saveAndFlush(u).getId();
        });
        if (permission) tx.executeWithoutResult(s -> {
            String role = "acceptance-" + UUID.randomUUID();
            sql.update("INSERT INTO roles(role_name,is_default) VALUES (?,FALSE)", role);
            sql.update("INSERT INTO role_permissions(role_id,permission_id) SELECT r.role_id,p.permission_id FROM roles r CROSS JOIN permissions p WHERE r.role_name=? AND p.permission_name='QUIZ_UPDATE'", role);
            sql.update("INSERT INTO user_roles(user_id,role_id) SELECT UUID_TO_BIN(?),role_id FROM roles WHERE role_name=?", id.toString(), role);
        });
        return id;
    }

    UUID newQuiz() {
        return tx.execute(s -> {
            var category = new Category(); category.setName("acceptance-" + UUID.randomUUID()); categories.saveAndFlush(category);
            var quiz = new Quiz(); quiz.setCreator(users.findById(ownerId).orElseThrow()); quiz.setCategory(category);
            quiz.setTitle("Start fixture " + UUID.randomUUID()); quiz.setDescription("Synthetic source"); quiz.setDifficulty(Difficulty.EASY);
            quiz.setStatus(QuizStatus.DRAFT); quiz.setVisibility(Visibility.PRIVATE); quiz.setEstimatedTime(5);
            quiz.setIsTimerEnabled(false); quiz.setIsRepetitionEnabled(false);
            return quizzes.saveAndFlush(quiz).getId();
        });
    }
    @Test void timedAcceptanceRejectsAtDeadlineWithoutWritesAndAcceptsBeforeIt() {
        UUID revision=prepared(); var started=starts.start(timed(command(revision,AnswerOrder.AUTHORED,"timed-response")));
        var item=delivery.read(started.attemptId()).form().items().get(0);
        Instant deadline=Instant.parse("2026-11-05T12:30:00Z"); var clock=(AdjustableClock)context.getBean(Clock.class);
        var request=answer(started.attemptId(),item,1,"timed-answer");
        clock.now=deadline; rejected(request,"INACTIVE"); assertThat(count("attempt_accepted_response")).isZero();
        clock.now=deadline.minusNanos(1000); var accepted=responses.accept(request);
        assertThat(accepted.replayed()).isFalse(); assertThat(count("attempt_accepted_response")).isEqualTo(1);
        clock.now=deadline.plusSeconds(60); assertThat(responses.accept(request).replayed()).isTrue();
        assertThat(count("attempt_accepted_response")).isEqualTo(1);
    }
    @Test void timelyReceiptStillSucceedsWhenRealLockProcessingCrossesTheDeadline() {
        UUID revision=prepared(); var started=starts.start(timed(command(revision,AnswerOrder.AUTHORED,"timed-lock")));
        var item=delivery.read(started.attemptId()).form().items().get(0);
        var clock=(AdjustableClock)context.getBean(Clock.class); Instant deadline=clock.now.plusSeconds(1800);
        clock.now=deadline.minusSeconds(1); var reached=new AtomicBoolean();
        observer().beforeSql=(statement,connection) -> {
            if (statement.contains("FROM attempt_lifecycle_state") && statement.contains("FOR UPDATE")) {
                reached.set(true); clock.now=deadline.plusSeconds(1);
            }
        };
        var result=responses.accept(answer(started.attemptId(),item,1,"receipt-before-deadline"));
        assertThat(reached).isTrue(); assertThat(result.replayed()).isFalse(); assertThat(count("attempt_accepted_response")).isEqualTo(1);
    }
    private static AttemptStartService.Command timed(AttemptStartService.Command c) {
        return new AttemptStartService.Command(c.version(),c.quizId(),c.content(),c.publicationVersion(),c.key(),c.preset(),c.context(),c.legacyMode(),
                c.answerOrder(),c.draftsEnabled(),c.navigation(),c.delivery(),c.selection(),c.attemptLimit(),new TimingPolicy(TimingMode.TOTAL_ATTEMPT,Duration.ofMinutes(30),null));
    }

    BatchCommand batch(
            UUID attempt, List<ParticipantForm.Item> items, long version, String key) {
        return new BatchCommand(attempt, version,
                CommandReceipt.Key.from(key), items.stream().map(i -> new BatchItem(
                i.id(), i.type(), stableInput(i))).toList());
    }

    private ResponseBatchAcceptanceService freshBatch() {
        return new uk.gegc.quizmaker.features.attempt.application.impl.ResponseBatchAcceptanceServiceImpl(
                context.getBean(AuthenticatedSubjectResolver.class), access, context.getBean(AttemptReadFactsService.class), lifecycle,
                context.getBean(uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository.class),
                context.getBean(CommandReceiptService.class), context.getBean(ExecutionTraceService.class),
                context.getBean(uk.gegc.quizmaker.features.attempt.domain.repository.ResponseBatchResultRepository.class),
                context.getBean(Clock.class), metrics, manager, practice);
    }

    @ParameterizedTest @CsvSource({"false,false,false","false,false,true","false,true,false","false,true,true",
            "true,false,false","true,false,true","true,true,false","true,true,true"})
    void independentParticipantsAndQuizzesBothCommitWithoutAnswerGapLocks(boolean populated, boolean leftBatch, boolean rightBatch) throws Exception {
        var left=starts.start(command(prepared(),AnswerOrder.AUTHORED,"independent-left-start"));
        var leftItems=delivery.read(left.attemptId()).form().items(); String leftUser=username;
        if(populated) responses.accept(answer(left.attemptId(),leftItems.get(0),1,"left-existing"));
        var a=batch(left.attemptId(),leftItems.subList(populated?1:0,5),populated?2:1,"independent-left");
        createParticipantQuiz("independent-" + UUID.randomUUID().toString().substring(0, 12));
        var right=starts.start(command(prepared(),AnswerOrder.AUTHORED,"independent-right-start"));
        var rightItems=delivery.read(right.attemptId()).form().items(); String rightUser=username;
        if(populated) responses.accept(answer(right.attemptId(),rightItems.get(0),1,"right-existing"));
        var b=batch(right.attemptId(),rightItems.subList(populated?1:0,5),populated?2:1,"independent-right");
        if (!populated) sql.update("DELETE FROM attempt_command_receipt");
        assertThat(count("attempt_accepted_response")).isEqualTo(populated ? 2 : 0);
        assertThat(count("attempt_command_receipt")).isEqualTo(populated ? 4 : 0);
        var ready=new CountDownLatch(2); var release=new CountDownLatch(1);
        var seen=ConcurrentHashMap.<Integer>newKeySet(); var workers=Executors.newFixedThreadPool(2);
        observer().beforeSql=(statement,connection)->{
            if(statement.startsWith("INSERT INTO attempt_accepted_response") && seen.add(connection)) {
                ready.countDown(); await(release);
            }
        };
        try {
            java.util.function.BiFunction<BatchCommand,String,Object> run=(request,user)->{
                authenticate(user);
                try {
                    boolean batch = request == a ? leftBatch : rightBatch;
                    if (batch) return batches.acceptBatch(request).responses().size();
                    var item=request.responses().get(0);
                    responses.accept(new ResponseAcceptanceService.Command(request.attemptId(), item.formItemId(),
                            request.expectedStateVersion(), request.key(), item.type(), item.response()));
                    return 1;
                }
                catch(ResponseAcceptanceException e) { return e.reason(); }
                finally { SecurityContextHolder.clearContext(); }
            };
            var first=workers.submit(()->run.apply(a,leftUser)); var second=workers.submit(()->run.apply(b,rightUser));
            if(!ready.await(10,TimeUnit.SECONDS)) {
                release.countDown();
                assertThat(first.get(20,TimeUnit.SECONDS)).as("left reached insert; driver codes %s",observer().sqlErrorCodes).isInstanceOf(Integer.class);
                assertThat(second.get(20,TimeUnit.SECONDS)).as("right reached insert; driver codes %s",observer().sqlErrorCodes).isInstanceOf(Integer.class);
                fail("Both independent commands must reach their real insert checkpoint");
            }
            var locks=sql.queryForList("SELECT LOCK_MODE,LOCK_DATA FROM performance_schema.data_locks "
                    +"WHERE OBJECT_SCHEMA=? AND OBJECT_NAME='attempt_accepted_response' AND LOCK_TYPE='RECORD'",SCHEMA);
            release.countDown();
            assertThat(first.get(30,TimeUnit.SECONDS)).isEqualTo(leftBatch ? (populated ? 4 : 5) : 1);
            assertThat(second.get(30,TimeUnit.SECONDS)).isEqualTo(rightBatch ? (populated ? 4 : 5) : 1);
            assertThat(locks).allSatisfy(lock->assertThat(lock.get("LOCK_MODE").toString()).contains("REC_NOT_GAP"));
            assertThat(observer().sqlErrorCodes).doesNotContain(1213);
            int accepted = (populated ? 2 : 0) + (leftBatch ? (populated ? 4 : 5) : 1) + (rightBatch ? (populated ? 4 : 5) : 1);
            assertThat(count("attempt_accepted_response")).isEqualTo(accepted);
            assertThat(count("attempt_trace_event")).isEqualTo(4 + accepted);
            assertThat(count("attempt_command_receipt")).isEqualTo(populated ? 6 : 2);
        } finally {
            release.countDown(); workers.shutdownNow();
            assertThat(workers.awaitTermination(15,TimeUnit.SECONDS)).isTrue(); observer().reset();
        }
    }

    @ParameterizedTest @CsvSource({"2,499,false","2,500,true","2,37,false","2,37,true"})
    void populatedReadAndReplayDoNotBlockAnotherParticipants500Responses(int isolation,int acceptedCount,boolean replay) throws Exception {
        var revision = publish(0, drafts(QuestionType.TRUE_FALSE, 500));
        binding.bind(quizId, revision);
        var started=starts.start(command(revision,AnswerOrder.AUTHORED,"held-read-start"));
        var items=delivery.read(started.attemptId()).form().items(); String readerUser=username;
        var initial=batch(started.attemptId(),items.subList(0,acceptedCount),1,"held-read-initial"); var original=batches.acceptBatch(initial);
        UUID receipt=UUID.fromString(sql.queryForObject("SELECT BIN_TO_UUID(command_id) FROM attempt_response_batch_result WHERE attempt_id=UUID_TO_BIN(?)",String.class,started.attemptId().toString()));
        var readCommand=replay?initial:batch(started.attemptId(),items.subList(acceptedCount,acceptedCount+1),acceptedCount+1,"held-read-next");
        createParticipantQuiz("independent-large-" + UUID.randomUUID().toString().substring(0, 10));
        String writerUser = username;
        var otherRevision = publish(0, drafts(QuestionType.TRUE_FALSE, 500));
        binding.bind(quizId, otherRevision);
        var other=starts.start(command(otherRevision,AnswerOrder.AUTHORED,"independent-large-start"));
        var request=batch(other.attemptId(),delivery.read(other.attemptId()).form().items(),1,"independent-large");
        var held=new CountDownLatch(1);var release=new CountDownLatch(1);var workers=Executors.newFixedThreadPool(2);
        try {
            var reader=workers.submit(()->{
                authenticate(readerUser);var outer=new TransactionTemplate(manager);outer.setIsolationLevel(isolation);
                try{return outer.execute(s->{
                    // The owning RC lifecycle lock stabilizes this attempt while authoritative readers run.
                    lifecycle.lock(started.attemptId());
                    if(replay) {
                        var result=context.getBean(uk.gegc.quizmaker.features.attempt.domain.repository.ResponseBatchResultRepository.class)
                                .read(receipt,started.attemptId(),original.stateVersion());
                        // The #907 projection retains identifiers only, even with immediate feedback enabled.
                        assertThat(result.responses()).containsExactlyElementsOf(original.responses().stream()
                                .map(row -> new AcceptedItem(row.formItemId(), row.acceptedResponseId())).toList());
                    } else {
                        var references=context.getBean(uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository.class)
                                .references(started.attemptId());
                        assertThat(references).extracting(uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository.Reference::formItemId)
                                .containsExactlyInAnyOrderElementsOf(items.subList(0,acceptedCount).stream().map(ParticipantForm.Item::id).toList());
                    }
                    held.countDown();await(release,30);return true;
                });}finally{SecurityContextHolder.clearContext();}
            });
            await(held,20);
            var writer=workers.submit(()->{
                authenticate(writerUser);var outer=new TransactionTemplate(manager);outer.setIsolationLevel(isolation);
                try{return outer.execute(s->{
                    Integer timeout=sql.queryForObject("SELECT @@session.innodb_lock_wait_timeout",Integer.class);
                    try{sql.execute("SET SESSION innodb_lock_wait_timeout=2");return (Object)batches.acceptBatch(request);}
                    finally{sql.execute("SET SESSION innodb_lock_wait_timeout="+timeout);}
                });}catch(ResponseAcceptanceException e){return e.reason();}finally{SecurityContextHolder.clearContext();}
            });
            var waits=new LinkedHashSet<Map<String,Object>>();long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
            while(!writer.isDone() && System.nanoTime()<until){
                waits.addAll(sql.queryForList("SELECT r.OBJECT_NAME,r.INDEX_NAME,r.LOCK_MODE requested,b.LOCK_MODE held,b.LOCK_DATA "
                        +"FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks r ON r.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID "
                        +"JOIN performance_schema.data_locks b ON b.ENGINE_LOCK_ID=w.BLOCKING_ENGINE_LOCK_ID "
                        +"WHERE r.OBJECT_SCHEMA=?",SCHEMA));
                Thread.sleep(10);
            }
            Object result=writer.get(5,TimeUnit.SECONDS);
            int beforeRelease=sql.queryForObject("SELECT COUNT(*) FROM attempt_accepted_response WHERE attempt_id=UUID_TO_BIN(?)",Integer.class,other.attemptId().toString());
            assertThat(reader.isDone()).as("reader must still hold its transaction when the independent writer finishes").isFalse();
            release.countDown();reader.get(20,TimeUnit.SECONDS);
            // Successful control for the old blocking implementation; it still fails the
            // unconditional first-attempt assertion below rather than treating retry as success.
            authenticate(writerUser);assertThat(freshBatch().acceptBatch(request).responses()).hasSize(500);
            authenticate(readerUser);
            if(!replay) assertThat(freshBatch().acceptBatch(readCommand).responses()).hasSize(1);
            assertThat(freshBatch().acceptBatch(initial).replayed()).isTrue();
            assertThat(result).as("first independent command; observed waits %s; driver codes %s",waits,observer().sqlErrorCodes)
                    .isInstanceOfSatisfying(BatchResult.class,r->assertThat(r.responses()).hasSize(500));
            assertThat(beforeRelease).isEqualTo(500);assertThat(waits).isEmpty();assertThat(observer().sqlErrorCodes).doesNotContain(1205,1213);
        }finally{release.countDown();workers.shutdownNow();assertThat(workers.awaitTermination(20,TimeUnit.SECONDS)).isTrue();observer().reset();}
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void acceptedInsertFailureIsSanitizedBeforeTransactionTraceAndRollsBackCaller(boolean batch) {
        var started=starts.start(command(prepared(),AnswerOrder.AUTHORED,"safe-insert-start"));
        var items=delivery.read(started.attemptId()).form().items(); var request=batch(started.attemptId(),items,1,"safe-insert");
        var before=targetSnapshot(); String original=sql.queryForObject("SELECT description FROM quizzes WHERE quiz_id=UUID_TO_BIN(?)",String.class,quizId.toString());
        String marker="private-accepted-insert-"+UUID.randomUUID(); var reached=new AtomicInteger();
        observer().afterSql=(statement,connection)->{
            if(statement.startsWith("INSERT INTO attempt_accepted_response") && reached.incrementAndGet()==(batch?2:1)) {
                var failure=new SQLException(marker,"08006"); failure.initCause(new IllegalArgumentException(marker+"-cause"));
                failure.addSuppressed(new IllegalStateException(marker+"-suppressed")); throw failure;
            }
        };
        try(var logs=new TransactionLogs()) {
            assertThatThrownBy(()->tx.executeWithoutResult(s->{
                sql.update("UPDATE quizzes SET description='caller-before' WHERE quiz_id=UUID_TO_BIN(?)",quizId.toString());
                assertThatThrownBy(()->{ if(batch) batches.acceptBatch(request); else responses.accept(answer(started.attemptId(),items.get(0),1,"safe-single")); })
                        .isInstanceOfSatisfying(ResponseAcceptanceException.class,e->assertThat(e.getSuppressed()).isEmpty()).hasNoCause()
                        .hasMessageNotContaining(marker);
                sql.update("UPDATE quizzes SET description='caller-after' WHERE quiz_id=UUID_TO_BIN(?)",quizId.toString());
            })).isInstanceOf(org.springframework.transaction.UnexpectedRollbackException.class);
            assertThat(reached).hasValue(batch?2:1);
            assertThat(logs.events.list).anyMatch(e->e.getLoggerName().contains("TransactionInterceptor")
                    && e.getLevel()==ch.qos.logback.classic.Level.TRACE);
            assertThat(logs.rendered()).doesNotContain(marker,"PreparedStatementCallback; SQL [INSERT INTO attempt_accepted_response");
        } finally { observer().reset(); }
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(sql.queryForObject("SELECT description FROM quizzes WHERE quiz_id=UUID_TO_BIN(?)",String.class,quizId.toString())).isEqualTo(original);
        if(batch) assertThat(freshBatch().acceptBatch(request).responses()).hasSize(5);
        else assertThat(recreated().accept(answer(started.attemptId(),items.get(0),1,"safe-single")).replayed()).isFalse();
    }

    @Test void authoritativeReadsSeeLaterCommitsOwnWritesAndCallerRollback() throws Exception {
        var started=starts.start(command(prepared(),AnswerOrder.AUTHORED,"index-rr-start"));
        var items=delivery.read(started.attemptId()).form().items();
        var request=batch(started.attemptId(),items.subList(1,5),2,"index-rr-batch");
        var reader=context.getBean(uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository.class);
        var workers=Executors.newSingleThreadExecutor(); var outer=new TransactionTemplate(manager); outer.setIsolationLevel(2);
        try {
            outer.executeWithoutResult(status->{
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_accepted_response",Integer.class)).isZero();
                try {
                    workers.submit(()->{ authenticate(username); try { return responses.accept(answer(started.attemptId(),items.get(0),1,"index-rr-peer")); }
                        finally { SecurityContextHolder.clearContext(); } }).get(20,TimeUnit.SECONDS);
                } catch(Exception failure) { throw new AssertionError(failure); }
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_accepted_response",Integer.class)).isEqualTo(1);
                assertThat(reader.references(started.attemptId())).extracting(uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository.Reference::formItemId)
                        .containsExactly(items.get(0).id());
                assertThat(batches.acceptBatch(request).responses()).hasSize(4);
                assertThat(reader.references(started.attemptId())).hasSize(5);
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_accepted_response",Integer.class)).isEqualTo(5);
                assertThat(sql.queryForObject("SELECT @@transaction_isolation",String.class)).isEqualTo("READ-COMMITTED");
                status.setRollbackOnly();
            });
        } finally { workers.shutdownNow(); assertThat(workers.awaitTermination(15,TimeUnit.SECONDS)).isTrue(); }
        assertThat(count("attempt_accepted_response")).isEqualTo(1); assertThat(count("attempt_command_receipt")).isEqualTo(2);
        assertThat(count("attempt_trace_event")).isEqualTo(3); assertThat(count("attempt_response_batch_result")).isZero();
        assertThat(freshBatch().acceptBatch(request).replayed()).isFalse();
    }

    @Test void flywayAndHibernateUseAuthoritativeResponsesWithoutGrowingProjections() {
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='112' AND success=1", Integer.class)).isEqualTo(1);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE description IN ('index accepted response identities','project current accepted response references')", Integer.class)).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=? "
                + "AND column_name IN ('response_index','response_reference_index')", Integer.class, SCHEMA)).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=? "
                + "AND event_object_table='attempt_accepted_response'", Integer.class, SCHEMA)).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM information_schema.table_constraints WHERE table_schema=? "
                + "AND table_name='attempt_accepted_response' AND constraint_type='FOREIGN KEY'", Integer.class, SCHEMA)).isEqualTo(3);
        var started=starts.start(command(prepared(), AnswerOrder.AUTHORED, "schema-batch-start"));
        var result=batches.acceptBatch(batch(started.attemptId(), delivery.read(started.attemptId()).form().items(), 1, "schema-batch"));
        tx.executeWithoutResult(status -> {
            sql.update("DELETE FROM attempt_command_receipt WHERE id=(SELECT command_id FROM attempt_response_batch_result WHERE attempt_id=UUID_TO_BIN(?))", started.attemptId().toString());
            assertThat(count("attempt_response_batch_result")).isZero();
            assertThat(count("attempt_accepted_response")).isEqualTo(result.responses().size());
            status.setRollbackOnly();
        });
        assertThat(count("attempt_response_batch_result")).isEqualTo(1);
    }

    @Test void batchReplayRejectsCorruptAuthoritativeProvenanceWithoutRewritingAnswers() {
        var started=starts.start(command(prepared(), AnswerOrder.AUTHORED, "provenance-start"));
        var request=batch(started.attemptId(), delivery.read(started.attemptId()).form().items(), 1, "provenance-batch");
        var original=batches.acceptBatch(request);
        String answer=original.responses().get(0).acceptedResponseId().toString();
        int version=sql.queryForObject("SELECT response_contract_version FROM attempt_accepted_response WHERE id=UUID_TO_BIN(?)", Integer.class, answer);
        sql.update("UPDATE attempt_accepted_response SET response_contract_version=? WHERE id=UUID_TO_BIN(?)", version+1, answer);
        var corrupt=targetSnapshot();
        assertThatThrownBy(() -> freshBatch().acceptBatch(request)).isInstanceOfSatisfying(ResponseAcceptanceException.class,
                failure -> assertThat(failure.reason()).isEqualTo(ResponseAcceptanceException.Reason.CORRUPT)).hasNoCause();
        assertThat(targetSnapshot()).isEqualTo(corrupt);
        sql.update("UPDATE attempt_accepted_response SET response_contract_version=? WHERE id=UUID_TO_BIN(?)", version, answer);
        assertThat(freshBatch().acceptBatch(request).responses()).isEqualTo(original.responses());
    }

    private static final class TransactionLogs implements AutoCloseable {
        final ch.qos.logback.classic.Logger root=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        final ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> events=new ch.qos.logback.core.read.ListAppender<>();
        final Map<ch.qos.logback.classic.Logger,ch.qos.logback.classic.Level> levels=new HashMap<>();
        TransactionLogs(String... additional) {
            events.start(); root.addAppender(events);
            var names = new ArrayList<>(List.of("org.springframework.transaction","org.springframework.orm.jpa.JpaTransactionManager",
                    "uk.gegc.quizmaker.shared.transaction.SafeJpaTransactionManager"));
            names.addAll(List.of(additional));
            for(String name : names) {
                var logger=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(name);
                levels.put(logger,logger.getLevel()); logger.setLevel(ch.qos.logback.classic.Level.TRACE);
            }
        }
        String rendered() {
            return events.list.stream().map(e->e.getFormattedMessage()+"\n"+(e.getThrowableProxy()==null?"":
                    ch.qos.logback.classic.spi.ThrowableProxyUtil.asString(e.getThrowableProxy())))
                    .collect(java.util.stream.Collectors.joining("\n"));
        }
        @Override public void close() { levels.forEach(ch.qos.logback.classic.Logger::setLevel); root.detachAppender(events); events.stop(); }
    }

    @Test void batchAcceptsFiveRealFamiliesAndReplaysAfterServiceRecreationWithoutMoreWrites() {
        var started = starts.start(command(prepared(), AnswerOrder.SHUFFLED_PER_ATTEMPT, "batch-start"));
        var items = delivery.read(started.attemptId()).form().items();
        var reversed = new ArrayList<>(items); java.util.Collections.reverse(reversed);
        var request = batch(started.attemptId(), reversed, 1, "batch");
        var result = batches.acceptBatch(request);
        assertThat(result.stateVersion()).isEqualTo(6); assertThat(result.replayed()).isFalse();
        assertThat(result.responses()).extracting(AcceptedItem::formItemId)
                .containsExactlyElementsOf(items.stream().map(ParticipantForm.Item::id).toList());
        assertThat(count("attempt_accepted_response")).isEqualTo(5);
        assertThat(count("attempt_response_batch_result")).isEqualTo(1);
        assertThat(count("attempt_command_receipt")).isEqualTo(2);
        assertThat(count("attempt_trace_event")).isEqualTo(7);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM answers", Integer.class)).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_submission", Integer.class)).isZero();
        var committed = targetSnapshot(); var replay = freshBatch().acceptBatch(request);
        assertThat(replay.replayed()).isTrue(); assertThat(replay.responses()).isEqualTo(result.responses());
        assertThat(replay.stateVersion()).isEqualTo(6); assertThat(targetSnapshot()).isEqualTo(committed);
        assertThatThrownBy(() -> freshBatch().acceptBatch(batch(started.attemptId(), items, 1, "batch")))
                .isInstanceOfSatisfying(ResponseAcceptanceException.class, e -> assertThat(e.reason()).isEqualTo(ResponseAcceptanceException.Reason.CONFLICT));
        assertThat(targetSnapshot()).isEqualTo(committed);
    }

    @ParameterizedTest @ValueSource(strings={"answer", "feedback", "lifecycle", "trace", "projection", "receipt"})
    void batchRollbackReachesRealWritesAndSameCommandCanSucceed(String checkpoint) {
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "batch-rollback-start"));
        var request = batch(started.attemptId(), delivery.read(started.attemptId()).form().items(), 1, "batch-rollback");
        var before = targetSnapshot(); var reached = new AtomicBoolean(); var inserts = new AtomicInteger();
        observer().afterSql = (statement, connection) -> {
            boolean selected = switch (checkpoint) {
                case "answer" -> statement.startsWith("INSERT INTO attempt_accepted_response") && inserts.incrementAndGet()==2;
                case "lifecycle" -> statement.stripLeading().startsWith("UPDATE attempt_lifecycle_state");
                case "trace" -> statement.stripLeading().startsWith("INSERT INTO attempt_trace_event");
                case "feedback" -> statement.stripLeading().startsWith("INSERT INTO attempt_practice_feedback") && inserts.incrementAndGet()==2;
                case "projection" -> statement.stripLeading().startsWith("INSERT INTO attempt_response_batch_result");
                default -> statement.stripLeading().startsWith("UPDATE attempt_command_receipt");
            };
            if (selected) { reached.set(true); throw new org.springframework.dao.DataAccessResourceFailureException("private-batch-marker"); }
        };
        assertThatThrownBy(() -> batches.acceptBatch(request)).isInstanceOf(ResponseAcceptanceException.class)
                .hasMessageNotContaining("private-batch-marker");
        observer().reset(); assertThat(reached).isTrue(); assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(freshBatch().acceptBatch(request).responses()).hasSize(5);
    }

    @Test void invalidBatchCollectsErrorsInFormOrderAndDoesNotCommitAnyEarlierValidAnswer() {
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "batch-validation-start"));
        var items = delivery.read(started.attemptId()).form().items();
        var inputs = new ArrayList<>(batch(started.attemptId(), items, 1, "batch-invalid").responses());
        inputs.set(4, new BatchItem(items.get(4).id(), items.get(4).type(),
                json.createObjectNode().putArray("orderedItemIds").add(UUID.randomUUID().toString()).deepCopy()));
        // Deliberately wrong primitive response shape, still accepted by the internal transport-independent boundary.
        inputs.set(2, new BatchItem(items.get(2).id(), items.get(2).type(),
                json.createObjectNode().put("answer", "private-invalid-answer")));
        java.util.Collections.reverse(inputs); var before = targetSnapshot();
        var request = new BatchCommand(started.attemptId(), 1,
                CommandReceipt.Key.from("batch-invalid"), inputs);
        assertThatThrownBy(() -> batches.acceptBatch(request)).isInstanceOfSatisfying(
                ResponseBatchException.class, e -> {
                    assertThat(e.reason()).isEqualTo(ResponseBatchException.Reason.INVALID_ITEMS);
                    assertThat(e.errors()).extracting(ResponseBatchException.ItemError::index)
                            .containsExactly(2, 0);
                });
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(batches.acceptBatch(batch(started.attemptId(), items, 1, "batch-invalid")).responses()).hasSize(5);
    }

    @Test void batchDuplicatesUnknownItemsAndDuplicateResponseElementsRejectWithoutMutation() {
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "batch-duplicates-start"));
        var items = delivery.read(started.attemptId()).form().items();
        var valid = batch(started.attemptId(), items, 1, "batch-duplicates"); var before = targetSnapshot();
        var inputs = new ArrayList<>(valid.responses()); inputs.add(inputs.get(0));
        var duplicateItems = new BatchCommand(
                started.attemptId(), 1, valid.key(), inputs);
        assertThatThrownBy(() -> batches.acceptBatch(duplicateItems)).isInstanceOf(ResponseBatchException.class);
        inputs = new ArrayList<>(valid.responses()); var multi = inputs.get(1); var duplicate = multi.response().deepCopy();
        var selected = (com.fasterxml.jackson.databind.node.ArrayNode) duplicate.path("selectedOptionIds"); selected.add(selected.get(0));
        inputs.set(1, new BatchItem(multi.formItemId(), multi.type(), duplicate));
        var duplicateElements = new BatchCommand(
                started.attemptId(), 1, valid.key(), inputs);
        assertThatThrownBy(() -> batches.acceptBatch(duplicateElements)).isInstanceOf(ResponseBatchException.class);
        for (int index : List.of(1,4)) {
            inputs=new ArrayList<>(valid.responses()); var item=inputs.get(index); var aliased=item.response().deepCopy();
            String field=index==1 ? "selectedOptionIds" : "orderedItemIds";
            var ids=(com.fasterxml.jackson.databind.node.ArrayNode)aliased.path(field);
            ids.add(ids.get(0).asText().toUpperCase(java.util.Locale.ROOT));
            inputs.set(index,new BatchItem(item.formItemId(),item.type(),aliased));
            var aliases=new BatchCommand(started.attemptId(),1,valid.key(),inputs);
            assertThatThrownBy(() -> batches.acceptBatch(aliases)).isInstanceOf(ResponseBatchException.class);
            assertThat(targetSnapshot()).isEqualTo(before);
        }
        inputs=new ArrayList<>(valid.responses()); var oversized=multi.response().deepCopy();
        var excessive=(com.fasterxml.jackson.databind.node.ArrayNode)oversized.path("selectedOptionIds"); excessive.removeAll();
        for (int i=0;i<101;i++) excessive.add(new UUID(0,i+1).toString());
        inputs.set(1,new BatchItem(multi.formItemId(),multi.type(),oversized));
        var excessiveElements=new BatchCommand(started.attemptId(),1,valid.key(),inputs);
        assertThatThrownBy(() -> batches.acceptBatch(excessiveElements)).isInstanceOf(ResponseBatchException.class);
        var unknown = new BatchItem(UUID.randomUUID(), QuestionType.TRUE_FALSE,
                json.createObjectNode().put("answer", true));
        assertThatThrownBy(() -> batches.acceptBatch(new BatchCommand(
                started.attemptId(), 1, valid.key(), List.of(unknown)))).isInstanceOf(ResponseBatchException.class);
        assertThat(targetSnapshot()).isEqualTo(before); assertThat(batches.acceptBatch(valid).responses()).hasSize(5);
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void unknownBatchCommitReconcilesThroughFreshReceipt(boolean committed) {
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "batch-unknown-start"));
        var request = batch(started.attemptId(), delivery.read(started.attemptId()).form().items(), 1, "batch-unknown");
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("UPDATE attempt_command_receipt") && reached.compareAndSet(false, true)) {
                if (committed) observer().failAfterCommit.set(true); else observer().failBeforeCommit.set(true);
            }
        };
        assertThatThrownBy(() -> batches.acceptBatch(request)).isInstanceOfSatisfying(ResponseAcceptanceException.class,
                e -> assertThat(e.reason()).isEqualTo(ResponseAcceptanceException.Reason.UNKNOWN_OUTCOME));
        observer().reset(); assertThat(reached).isTrue();
        assertThat(count("attempt_accepted_response")).isEqualTo(committed ? 5 : 0);
        var replay = freshBatch().acceptBatch(request);
        assertThat(replay.replayed()).isEqualTo(committed); assertThat(replay.responses()).hasSize(5);
        assertThat(count("attempt_accepted_response")).isEqualTo(5); assertThat(count("attempt_response_batch_result")).isEqualTo(1);
    }

    @ParameterizedTest @CsvSource({"2,true", "2,false"})
    void concurrentBatchesHaveOneDurableWinnerAndNoPartialLoser(int isolation, boolean identical) throws Exception {
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "batch-race-start"));
        var items = delivery.read(started.attemptId()).form().items();
        var request = batch(started.attemptId(), items, 1, "batch-race");
        var other = identical ? request : batch(started.attemptId(), items, 1, "batch-other");
        var ready = new CountDownLatch(2); var go = new CountDownLatch(1); var workers = Executors.newFixedThreadPool(2);
        try {
            java.util.function.Function<BatchCommand,Object> run = c -> {
                authenticate(username); var transaction = new TransactionTemplate(manager); transaction.setIsolationLevel(isolation);
                try { return transaction.execute(s -> { ready.countDown(); await(go); return batches.acceptBatch(c); }); }
                catch (ResponseAcceptanceException e) { return e.reason(); }
                finally { SecurityContextHolder.clearContext(); }
            };
            var one = workers.submit(() -> run.apply(request)); var two = workers.submit(() -> run.apply(other));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue(); go.countDown();
            var results = List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS));
            var successes = results.stream().filter(BatchResult.class::isInstance)
                    .map(BatchResult.class::cast).toList();
            assertThat(successes.stream().filter(r -> !r.replayed())).hasSize(1);
            assertThat(successes).hasSize(identical ? 2 : 1);
            assertThat(count("attempt_accepted_response")).isEqualTo(5); assertThat(count("attempt_response_batch_result")).isEqualTo(1);
            assertThat(count("attempt_command_receipt")).isEqualTo(2); assertThat(count("attempt_trace_event")).isEqualTo(7);
        } finally { go.countDown(); workers.shutdownNow(); }
    }

    @Test void batchRechecksCurrentPermissionOnReplayAndDoesNotAffectSingleResponseBehavior() {
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "batch-permission-start"));
        var items = delivery.read(started.attemptId()).form().items(); var request = batch(started.attemptId(), items, 1, "batch-permission");
        SecurityContextHolder.clearContext(); assertThatThrownBy(() -> batches.acceptBatch(request)).isInstanceOf(ResponseAcceptanceException.class);
        authenticate(username); revoke(ownerId,"ATTEMPT_CREATE"); var before=targetSnapshot();
        assertThatThrownBy(() -> batches.acceptBatch(request)).isInstanceOfSatisfying(ResponseAcceptanceException.class,
                e -> assertThat(e.reason()).isEqualTo(ResponseAcceptanceException.Reason.NOT_FOUND));
        assertThat(targetSnapshot()).isEqualTo(before); grant(ownerId,"ATTEMPT_CREATE");
        assertThat(batches.acceptBatch(request).responses()).hasSize(5); var committed=targetSnapshot();
        revoke(ownerId,"ATTEMPT_CREATE"); assertThatThrownBy(() -> freshBatch().acceptBatch(request)).isInstanceOf(ResponseAcceptanceException.class);
        assertThat(targetSnapshot()).isEqualTo(committed); grant(ownerId,"ATTEMPT_CREATE");
        assertThat(freshBatch().acceptBatch(request).replayed()).isTrue();
        rejected(answer(started.attemptId(), items.get(0), 6, "single-after-batch"),"CONFLICT");
        assertThat(targetSnapshot()).isEqualTo(committed);
    }

    @Test void batchSourceRelationshipReadsStayBoundedAcrossThreeAttemptsAndDifferentBatchSizes(org.junit.jupiter.api.TestReporter reporter) {
        var revision = publish(0, drafts(QuestionType.TRUE_FALSE, 20));
        binding.bind(quizId, revision);
        var measured = new ArrayList<Long>();
        var resume = new ArrayList<Integer>();
        var replay = new ArrayList<Integer>();
        for (int size : List.of(1,20)) {
            var startsForSize = new ArrayList<AttemptStartService.Result>();
            for (int p=0;p<3;p++) { if(p>0) quizId=newQuiz();
                var published = p == 0 ? revision : publish(0, drafts(QuestionType.TRUE_FALSE, 20));
                if(p>0) binding.bind(quizId,published);
                startsForSize.add(starts.start(command(published,AnswerOrder.AUTHORED,"batch-count-"+size+"-"+p)));
            }
            var requests=startsForSize.stream().map(start -> batch(start.attemptId(),delivery.read(start.attemptId()).form().items().subList(0,size),1,"batch-read-"+start.attemptId())).toList();
            observer().reset(); requests.forEach(batches::acceptBatch);
            measured.add(observer().selects.stream().filter(q -> q.contains("quiz_revision") || q.contains("question_revision") || q.contains("attempt_form")).count());
            observer().reset();
            for (var request : requests) {
                var items = views.read(request.attemptId()).items();
                assertThat(items.stream().filter(item -> item.practice().locked()).count()).isEqualTo(size);
                assertThat(json.valueToTree(items).findValues("feedback")).hasSize(size);
            }
            resume.add(observer().selects.size());
            observer().reset();
            for (var request : requests) assertThat(batches.acceptBatch(request).responses())
                    .hasSize(size).allSatisfy(item -> assertThat(item.feedback()).isNotNull());
            replay.add(observer().selects.size());
            // Use a fresh quiz for the next set; never rebuild an active form or fabricate another learner's authority.
            quizId = newQuiz();
            revision = publish(0, drafts(QuestionType.TRUE_FALSE, 20));
            binding.bind(quizId, revision);
        }
        assertThat(measured.get(0)).isPositive(); assertThat(measured.get(1)).isEqualTo(measured.get(0));
        assertThat(resume.get(0)).isPositive().isEqualTo(resume.get(1));
        assertThat(replay.get(0)).isPositive().isEqualTo(replay.get(1));
        System.out.println("Practice SELECTs for three parents, 1 vs 20 answers, resume=" + resume + ", replay=" + replay);
        reporter.publishEntry("batch-source-selects-three-parents-1-vs-20",measured.toString());
        System.out.println("batch-source-selects-three-parents-1-vs-20="+measured);
    }

    @Test void maximum500ItemBatchCommitsAndDoesNotCreateAssessmentResults() {
        var revision = publish(0, drafts(QuestionType.TRUE_FALSE, 500));
        binding.bind(quizId,revision); var started=starts.start(command(revision,AnswerOrder.AUTHORED,"maximum-batch-start"));
        var request=batch(started.attemptId(),delivery.read(started.attemptId()).form().items(),1,"maximum-batch");
        var result=batches.acceptBatch(request); assertThat(result.responses()).hasSize(500); assertThat(result.stateVersion()).isEqualTo(501);
        assertThat(count("attempt_accepted_response")).isEqualTo(500); assertThat(count("attempt_trace_event")).isEqualTo(502);
        assertThat(count("attempt_submission")).isZero();
        assertThat(freshBatch().acceptBatch(request).responses()).isEqualTo(result.responses());
    }

    @Test void foreignUserCannotWriteOrReplayPrivateBatchAndOwnUserStillSucceeds() {
        var started=starts.start(command(prepared(),AnswerOrder.AUTHORED,"foreign-batch-start"));
        var request=batch(started.attemptId(),delivery.read(started.attemptId()).form().items(),1,"foreign-batch");
        String stranger="batch-stranger-"+UUID.randomUUID().toString().substring(0,10); UUID other=user(stranger,false);
        grant(other,"ATTEMPT_CREATE","ATTEMPT_READ"); authenticate(stranger); var before=targetSnapshot();
        assertThatThrownBy(() -> batches.acceptBatch(request)).isInstanceOfSatisfying(ResponseAcceptanceException.class,
                e -> assertThat(e.reason()).isEqualTo(ResponseAcceptanceException.Reason.NOT_FOUND));
        assertThat(targetSnapshot()).isEqualTo(before); authenticate(username);
        assertThat(batches.acceptBatch(request).responses()).hasSize(5); authenticate(stranger); var committed=targetSnapshot();
        assertThatThrownBy(() -> freshBatch().acceptBatch(request)).isInstanceOf(ResponseAcceptanceException.class);
        assertThat(targetSnapshot()).isEqualTo(committed); authenticate(username); assertThat(freshBatch().acceptBatch(request).replayed()).isTrue();
    }

    @Test void corruptBatchProjectionFailsClosedAndRestoredAcknowledgementReplaysWithoutNewAcceptance() throws Exception {
        var started=starts.start(command(prepared(),AnswerOrder.AUTHORED,"corrupt-batch-start"));
        var request=batch(started.attemptId(),delivery.read(started.attemptId()).form().items(),1,"corrupt-batch");
        var result=batches.acceptBatch(request); String original=sql.queryForObject("SELECT items_json FROM attempt_response_batch_result",String.class);
        var tree=(com.fasterxml.jackson.databind.node.ArrayNode)json.readTree(original);
        ((ObjectNode)tree.get(0)).put("acceptedResponseId",UUID.randomUUID().toString());
        sql.update("UPDATE attempt_response_batch_result SET items_json=?",tree.toString()); var corrupt=targetSnapshot();
        assertThatThrownBy(() -> freshBatch().acceptBatch(request)).isInstanceOfSatisfying(ResponseAcceptanceException.class,
                e -> assertThat(e.reason()).isEqualTo(ResponseAcceptanceException.Reason.CORRUPT));
        assertThat(targetSnapshot()).isEqualTo(corrupt);
        sql.update("UPDATE attempt_response_batch_result SET items_json=?",original);
        assertThat(freshBatch().acceptBatch(request).responses()).isEqualTo(result.responses());
        assertThat(count("attempt_accepted_response")).isEqualTo(5);
    }

    @Test void batchReceiptCleanupRemovesProjectionAndRetainsAllAcceptedEvidence() {
        var started=starts.start(command(prepared(),AnswerOrder.AUTHORED,"expired-batch-start"));
        var request=batch(started.attemptId(),delivery.read(started.attemptId()).form().items(),1,"expired-batch");
        batches.acceptBatch(request);
        tx.executeWithoutResult(s -> lifecycle.save(started.attemptId(),6,
                new AttemptLifecycle.State(1,AttemptLifecycle.Execution.SUBMITTED,AttemptLifecycle.AnswerCollection.COMPLETE)));
        var before=targetSnapshot(); var clock=(AdjustableClock)context.getBean(Clock.class);
        clock.now=clock.now.plus(Duration.ofDays(31));
        assertThatThrownBy(() -> freshBatch().acceptBatch(request)).isInstanceOfSatisfying(ResponseAcceptanceException.class,
                e -> assertThat(e.reason()).isEqualTo(ResponseAcceptanceException.Reason.EXPIRED));
        assertThat(targetSnapshot()).isEqualTo(before);
        Integer purged=tx.execute(s -> context.getBean(CommandReceiptService.class).purgeExpired(started.attemptId(),7,100));
        assertThat(purged).isEqualTo(2);
        assertThat(count("attempt_response_batch_result")).isZero();
        assertThat(count("attempt_command_receipt")).isZero();
        var after=targetSnapshot();
        for (String table : List.of("attempt_accepted_response","attempt_trace_event","attempt_lifecycle_state"))
            assertThat(after.get(table)).isEqualTo(before.get(table));
        assertThat(count("attempt_accepted_response")).isEqualTo(5);
    }

    @Test void batchUsesExistingServerReceiptTimeBoundaryAndReplayAfterDeadline() {
        var started=starts.start(timed(command(prepared(),AnswerOrder.AUTHORED,"timed-batch-start")));
        var request=batch(started.attemptId(),delivery.read(started.attemptId()).form().items(),1,"timed-batch");
        var clock=(AdjustableClock)context.getBean(Clock.class); Instant deadline=clock.now.plusSeconds(1800); var before=targetSnapshot();
        clock.now=deadline; assertThatThrownBy(() -> batches.acceptBatch(request)).isInstanceOfSatisfying(ResponseAcceptanceException.class,
                e -> assertThat(e.reason()).isEqualTo(ResponseAcceptanceException.Reason.INACTIVE));
        assertThat(targetSnapshot()).isEqualTo(before); clock.now=deadline.minusSeconds(1); var reached=new AtomicBoolean();
        observer().beforeSql=(statement,connection) -> {
            if(statement.contains("FROM attempt_lifecycle_state") && statement.contains("FOR UPDATE")) { reached.set(true); clock.now=deadline.plusSeconds(1); }
        };
        assertThat(batches.acceptBatch(request).responses()).hasSize(5); observer().reset(); assertThat(reached).isTrue();
        assertThat(freshBatch().acceptBatch(request).replayed()).isTrue();
    }

    @Test void unknownSavedBatchContractRejectsBeforeWritesAndSameCommandWorksAfterRestoration() {
        var started=starts.start(command(prepared(),AnswerOrder.AUTHORED,"unknown-batch-start"));
        var items=delivery.read(started.attemptId()).form().items(); var request=batch(started.attemptId(),items,1,"unknown-batch");
        futureResponseContract(items.get(2).id(),2); var before=targetSnapshot();
        try {
            assertThatThrownBy(() -> batches.acceptBatch(request)).isInstanceOfSatisfying(ResponseAcceptanceException.class,
                    e -> assertThat(e.reason()).isEqualTo(ResponseAcceptanceException.Reason.UNSUPPORTED));
            assertThat(targetSnapshot()).isEqualTo(before);
        } finally { futureResponseContract(items.get(2).id(),1); }
        assertThat(batches.acceptBatch(request).responses()).hasSize(5);
    }

    @Test void batchTextLimitCountsUtf8BytesAndPreservesStricterFamilyValidation() {
        var started=starts.start(command(prepared(),AnswerOrder.AUTHORED,"text-batch-start"));
        var items=delivery.read(started.attemptId()).form().items(); var request=batch(started.attemptId(),items,1,"text-batch");
        var payload=stableInput(items.get(3)); var text=(ObjectNode)payload.path("answers").get(0);
        // Both boundary values contain 10,000 code points and stay below the frozen
        // contract's serialized-JSON limit, isolating the batch's UTF-8 text limit.
        String boundary="😀".repeat(2768)+"界".repeat(7232);
        String oversized="😀".repeat(2769)+"界".repeat(7231);
        assertThat(boundary.getBytes(java.nio.charset.StandardCharsets.UTF_8)).hasSize(32768);
        assertThat(oversized.getBytes(java.nio.charset.StandardCharsets.UTF_8)).hasSize(32769);
        text.put("answer",oversized); var invalid=new ArrayList<>(request.responses());
        invalid.set(3,new BatchItem(items.get(3).id(),QuestionType.FILL_GAP,payload)); var before=targetSnapshot();
        assertThatThrownBy(() -> batches.acceptBatch(new BatchCommand(started.attemptId(),1,request.key(),invalid)))
                .isInstanceOf(ResponseBatchException.class);
        assertThat(targetSnapshot()).isEqualTo(before);
        text.put("answer","a".repeat(10001));
        assertThatThrownBy(() -> batches.acceptBatch(new BatchCommand(started.attemptId(),1,request.key(),invalid)))
                .isInstanceOf(ResponseBatchException.class);
        assertThat(targetSnapshot()).isEqualTo(before);
        text.put("answer",boundary);
        assertThat(batches.acceptBatch(new BatchCommand(started.attemptId(),1,request.key(),invalid)).responses()).hasSize(5);
    }

    private UUID practiceWithSecondQuestion(QuestionType type, ObjectNode content) {
        var ids = drafts(List.of(QuestionType.TRUE_FALSE, type));
        tx.executeWithoutResult(status -> questions.findById(ids.get(1)).orElseThrow().setContent(content.toString()));
        var revision = publish(0, ids);
        binding.bind(quizId, revision);
        return starts.start(command(revision, AnswerOrder.AUTHORED, "start")).attemptId();
    }

    @ParameterizedTest
    @CsvSource({"MCQ_SINGLE,false", "MCQ_SINGLE,true", "MCQ_MULTI,false", "MCQ_MULTI,true"})
    void practiceOptionalCorrectFlagMatchesScoringOnAcceptanceReplayAndResume(QuestionType type, boolean batched) {
        var content = (ObjectNode) QuestionContracts.example(type, QuestionContracts.View.AUTHOR);
        int distractor = type == QuestionType.MCQ_SINGLE ? 1 : 2;
        assertThat(((ObjectNode) content.path("options").get(distractor)).remove("correct").booleanValue()).isFalse();
        var attempt = practiceWithSecondQuestion(type, content);
        var items = delivery.read(attempt).form().items();
        var item = items.get(1);
        var options = ((ParticipantContent.Choices) item.content()).options();
        var expected = new ItemFeedback.Options(options.stream().limit(distractor).map(o -> o.id()).toList());
        var input = stableInput(item);
        if (type == QuestionType.MCQ_MULTI) input.withArray("selectedOptionIds").add(options.get(1).id().toString());
        var key = CommandReceipt.Key.from("optional-correct");
        ItemFeedback feedback;
        if (batched) {
            var first = items.get(0);
            var request = new BatchCommand(attempt, 1, key, List.of(new BatchItem(item.id(), type, input),
                    new BatchItem(first.id(), first.type(), stableInput(first))));
            var result = batches.acceptBatch(request);
            feedback = result.responses().get(1).feedback();
            var replay = freshBatch().acceptBatch(request);
            assertThat(replay.replayed()).isTrue();
            assertThat(replay.responses()).isEqualTo(result.responses());
        } else {
            var request = new ResponseAcceptanceService.Command(attempt, item.id(), 1, key, type, input);
            var result = responses.accept(request);
            feedback = result.feedback();
            var replay = recreated().accept(request);
            assertThat(replay.replayed()).isTrue();
            assertThat(replay.acceptedResponseId()).isEqualTo(result.acceptedResponseId());
            assertThat(replay.feedback()).isEqualTo(feedback);
        }
        assertThat(feedback.correctAnswer()).isEqualTo(expected);
        assertThat(feedback.correctness()).isTrue();
        assertThat(feedback.score()).isOne();
        assertThat(views.read(attempt).items().get(1).practice().feedback()).isEqualTo(feedback);
        assertThat(count("attempt_practice_feedback")).isEqualTo(batched ? 2 : 1);
    }

    @Test void practiceOrderingPreservesTheExplicitPermutationOnReplayAndResume() {
        var content = (ObjectNode) QuestionContracts.example(QuestionType.ORDERING, QuestionContracts.View.AUTHOR);
        content.putArray("correctOrder").add(2).add(1);
        var attempt = practiceWithSecondQuestion(QuestionType.ORDERING, content);
        var item = delivery.read(attempt).form().items().get(1);
        var options = ((ParticipantContent.Ordering) item.content()).items();
        var request = answer(attempt, item, 1, "order");
        var feedback = responses.accept(request).feedback();
        assertThat(feedback.correctness()).isFalse();
        assertThat(feedback.correctAnswer()).isEqualTo(new ItemFeedback.Ordering(List.of(options.get(1).id(), options.get(0).id())));
        assertThat(recreated().accept(request).feedback()).isEqualTo(feedback);
        assertThat(views.read(attempt).items().get(1).practice().feedback()).isEqualTo(feedback);
    }

    @Test void practiceOrderingRejectsCorruptHistoryWithoutRewritingTheAcceptedGrade() throws Exception {
        var attempt = starts.start(command(prepared(), AnswerOrder.AUTHORED, "start")).attemptId();
        var item = delivery.read(attempt).form().items().get(4);
        var request = answer(attempt, item, 1, "accepted-order");
        var accepted = responses.accept(request);
        assertThat(accepted.feedback().score()).isOne();
        var before = targetSnapshot();
        // Simulate a pre-fix revision that already has a committed grade and receipt.
        assertThat(sql.update("""
                UPDATE question_revisions q JOIN attempt_accepted_response r ON r.question_revision_id=q.id
                SET q.content=JSON_SET(q.content, '$.correctOrder', JSON_ARRAY(1,1))
                WHERE r.id=UUID_TO_BIN(?)
                """, accepted.acceptedResponseId().toString())).isOne();
        rejected(request, "CORRUPT");
        concurrencyMvc().perform(get("/api/v2/attempts/" + attempt))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.detail").value("Saved form is unavailable"))
                .andExpect(jsonPath("$..feedback").doesNotExist())
                .andExpect(jsonPath("$..correctAnswer").doesNotExist());
        assertThat(targetSnapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"[1,1]", "[1]", "[1,99998]"})
    void practiceInvalidOrderRollsBackSingleAndMixedBatchWithoutFeedback(String order) throws Exception {
        var content = (ObjectNode) QuestionContracts.example(QuestionType.ORDERING, QuestionContracts.View.AUTHOR);
        content.set("correctOrder", json.readTree(order));
        var attempt = practiceWithSecondQuestion(QuestionType.ORDERING, content);
        var items = delivery.read(attempt).form().items();
        var mvc = concurrencyMvc();
        var before = targetSnapshot();
        for (boolean batched : List.of(false, true)) {
            var body = json.createObjectNode().put("expectedStateVersion", 1);
            var answers = batched ? body.putArray("responses") : null;
            for (var item : batched ? items : items.subList(1, 2)) {
                var entry = batched ? answers.addObject() : body;
                entry.put("formItemId", item.id().toString()).set("response", stableInput(item).put("type", item.type().name()));
            }
            var writes = new AtomicInteger();
            observer().afterSql = (statement, connection) -> {
                if (statement.startsWith("INSERT INTO attempt_accepted_response")) writes.incrementAndGet();
            };
            mvc.perform(post("/api/v2/attempts/" + attempt + "/responses" + (batched ? "/batch" : ""))
                            .header("Idempotency-Key", batched ? "bad-batch" : "bad-single")
                            .contentType("application/json").content(body.toString()))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.code").value("RESPONSE_CORRUPT"))
                    .andExpect(jsonPath("$..feedback").doesNotExist())
                    .andExpect(jsonPath("$..correctAnswer").doesNotExist());
            assertThat(writes.get()).isEqualTo(batched ? 2 : 1);
            assertThat(targetSnapshot()).isEqualTo(before);
        }
    }

    @ParameterizedTest
    @CsvSource({"false,false,ALL_AT_ONCE,false", "false,true,ALL_AT_ONCE,true",
            "false,true,ONE_AT_A_TIME,false", "true,false,ONE_AT_A_TIME,true"})
    void practiceAnswerRoutesRespectIndependentGatesAndSavedDelivery(boolean single, boolean batch,
                                                                    DeliveryMode mode, boolean canAnswer) {
        var start = command(prepared(), AnswerOrder.AUTHORED, "start");
        if (mode == DeliveryMode.ONE_AT_A_TIME)
            start = new AttemptStartService.Command(start.version(), quizId, start.content(), start.publicationVersion(),
                    start.key(), start.preset(), start.context(), start.legacyMode(), start.answerOrder(), true,
                    new NavigationPolicy(NavigationMode.SEQUENTIAL, new NavigationRules(1, true, true)), mode);
        var attempt = starts.start(start).attemptId();
        new ApplicationContextRunner().withParent(context)
                .withPropertyValues("quizmaker.attempts.response-acceptance-enabled=" + single,
                        "quizmaker.attempts.response-batch-enabled=" + batch,
                        "quizmaker.attempts.participant-view-enabled=true")
                .withUserConfiguration(ParticipantAttemptViewServiceImpl.class)
                .run(child -> {
                    var mvc = concurrencyMvc(child.getBean(ParticipantAttemptViewServiceImpl.class));
                    var path = "/api/v2/attempts/" + attempt;
                    mvc.perform(get(path)).andExpect(status().isOk())
                            .andExpect(jsonPath("$.items[0].practice.locked").value(false))
                            .andExpect(jsonPath("$.items[0].practice.canAnswer").value(canAnswer));
                    if (batch && mode == DeliveryMode.ALL_AT_ONCE) {
                        var items = delivery.read(attempt).form().items();
                        httpOperation(mvc, "batch", attempt, items.subList(0, 1), "batch-only");
                        mvc.perform(get(path)).andExpect(status().isOk())
                                .andExpect(jsonPath("$.items[0].practice.locked").value(true))
                                .andExpect(jsonPath("$.items[0].practice.canAnswer").value(false))
                                .andExpect(jsonPath("$.items[0].practice.feedback.score").value(1))
                                .andExpect(jsonPath("$.items[1].practice.canAnswer").value(true));
                    }
                });
    }

    private UUID withHints() {
        var ids = drafts(FAMILIES);
        tx.executeWithoutResult(status -> {
            var loaded = questions.findAllById(ids);
            assertThat(loaded).extracting(Question::getId).containsExactlyInAnyOrderElementsOf(ids);
            for (var q : loaded) {
                if (!q.getId().equals(ids.get(4))) q.setHint("On the Seine");
                if (q.getId().equals(ids.get(1))) q.setExplanation(null);
            }
        });
        var revision = publish(0, ids);
        binding.bind(quizId, revision);
        return revision;
    }

    private static PracticeHintService.Command hint(UUID attempt, UUID item, long version, String key) {
        return new PracticeHintService.Command(attempt, item, version, CommandReceipt.Key.from(key));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void practiceHintAndImmediateFeedbackSurviveReconnectForOwnerAndEditor(boolean editor) {
        var revision = withHints();
        UUID actor = ownerId;
        if (editor) {
            var name = "practice-editor-" + UUID.randomUUID().toString().substring(0, 8);
            actor = user(name, false);
            grant(actor, "ATTEMPT_READ", "ATTEMPT_CREATE", "QUESTION_UPDATE", "QUESTION_ADMIN");
            authenticate(name);
        }
        var attempt = starts.start(command(revision, AnswerOrder.AUTHORED, "start")).attemptId();
        var items = delivery.read(attempt).form().items();
        var city = items.get(0);
        var before = views.read(attempt);
        assertThat(before.items().get(0).practice().canRequestHint()).isTrue();
        assertThat(before.items().get(4).practice().canRequestHint()).isFalse();
        assertThat(before.items()).allSatisfy(item -> assertThat(item.practice().feedback()).isNull());
        var request = hint(attempt, city.id(), 1, "hint");
        var first = hints.request(request);
        assertThat(first.hint()).isEqualTo("On the Seine");
        assertThat(first.replayed()).isFalse();
        assertThat(hints.request(request).replayed()).isTrue();
        assertThat(views.read(attempt).items().get(0).practice().hintUsed()).isTrue();
        var options = ((ParticipantContent.Choices)city.content()).options();
        var wrong = new ResponseAcceptanceService.Command(attempt, city.id(), 1, CommandReceipt.Key.from("answer"),
                city.type(), json.createObjectNode().put("selectedOptionId", options.get(1).id().toString()));
        var result = responses.accept(wrong);
        var feedback = result.feedback();
        assertThat(feedback.correctness()).isFalse();
        assertThat(feedback.score()).isZero();
        assertThat(feedback.possible()).isOne();
        assertThat(feedback.explanation()).isEqualTo("protected-explanation");
        assertThat(feedback.correctAnswer()).isEqualTo(new ItemFeedback.Options(List.of(options.get(0).id())));
        var snapshot = targetSnapshot();
        var replay = recreated().accept(wrong);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.acceptedResponseId()).isEqualTo(result.acceptedResponseId());
        assertThat(replay.stateVersion()).isEqualTo(2);
        assertThat(replay.feedback()).isEqualTo(feedback);
        assertThat(hints.request(request).stateVersion()).isOne();
        rejected(answer(attempt, city, 1, "answer"), "CONFLICT");
        assertHintRejected(hint(attempt, city.id(), 2, "another-hint"), "CONFLICT");
        assertHintRejected(hint(attempt, items.get(1).id(), 2, "hint"), "CONFLICT");
        assertHintRejected(hint(attempt, items.get(4).id(), 2, "absent"), "NOT_FOUND");
        var resumed = views.read(attempt);
        assertThat(resumed.result()).isNull();
        var locked = resumed.items().get(0).practice();
        assertThat(locked.feedback()).isEqualTo(feedback);
        assertThat(locked.locked()).isTrue();
        assertThat(locked.hintUsed()).isTrue();
        assertThat(locked.canRequestHint()).isFalse();
        assertThat(locked.canAnswer()).isFalse();
        assertThat(resumed.items().get(1).practice().feedback()).isNull();
        assertThat(targetSnapshot()).isEqualTo(snapshot);
        assertThat(count("attempt_practice_feedback")).isOne();
        assertThat(count("attempt_trace_event")).isEqualTo(4);
        revoke(actor, editor ? "QUESTION_UPDATE" : "ATTEMPT_CREATE");
        assertHintRejected(request, "NOT_FOUND");
        rejected(wrong, "NOT_FOUND");
        if (editor) assertThatThrownBy(() -> views.read(attempt)).isInstanceOf(
                uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.class);
        assertThat(targetSnapshot()).isEqualTo(snapshot);
    }


    @Test void publicPracticeJourneySurvivesPauseAndReleaseWriteFailure() throws Exception {
        var revision = withHints();
        var active = publicPracticeMvc(true);
        var paused = publicPracticeMvc(false);
        var body = startBody(revision, 1);
        var started = json.readTree(active.perform(publicStart("public-start", body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(false))
                .andExpect(jsonPath("$.quizRevisionId").value(revision.toString())).andReturn().getResponse().getContentAsString());
        var attempt = UUID.fromString(started.path("attemptId").asText());
        assertThat(sql.queryForObject("SELECT public_practice FROM attempt_start_binding WHERE attempt_id=UUID_TO_BIN(?)",
                Boolean.class, attempt.toString())).isTrue();
        paused.perform(publicStart("public-start", body)).andExpect(status().isOk())
                .andExpect(jsonPath("$.attemptId").value(attempt.toString())).andExpect(jsonPath("$.replayed").value(true));
        paused.perform(publicStart("new-while-paused", body)).andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "900"))
                .andExpect(jsonPath("$.code").value("TARGET_EXECUTION_TEMPORARILY_PAUSED"));
        paused.perform(publicStart("public-start", startBody(revision, 2))).andExpect(status().isConflict());
        assertThat(count("attempt_start_binding")).isOne();
        assertThat(count("attempt_command_receipt")).isOne();

        String path = "/api/v2/attempts/" + attempt;
        var items = delivery.read(attempt).form().items();
        var first = items.get(0);
        paused.perform(get(path)).andExpect(status().isOk())
                .andExpect(jsonPath("$.result").doesNotExist())
                .andExpect(jsonPath("$.items[0].practice.feedback").doesNotExist());
        paused.perform(post(path + "/hints").contentType("application/json").header("Idempotency-Key", "public-hint")
                .content(json.createObjectNode().put("formItemId", first.id().toString()).put("expectedStateVersion", 1).toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.hint").value("On the Seine"))
                .andExpect(jsonPath("$.correctAnswer").doesNotExist());
        var options = ((ParticipantContent.Choices) first.content()).options();
        var wrong = json.createObjectNode().put("expectedStateVersion", 1).put("formItemId", first.id().toString());
        wrong.putObject("response").put("type", first.type().name()).put("selectedOptionId", options.get(1).id().toString());
        var answerPath = path + "/responses";
        paused.perform(post(answerPath).contentType("application/json").header("Idempotency-Key", "public-answer")
                .content(wrong.toString())).andExpect(status().isOk())
                .andExpect(jsonPath("$.feedback.correctness").value(false)).andExpect(jsonPath("$.feedback.score").value(0))
                .andExpect(jsonPath("$.feedback.explanation").value("protected-explanation"));
        paused.perform(get(path)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].practice.feedback.correctness").value(false))
                .andExpect(jsonPath("$.items[1].practice.feedback").doesNotExist());
        responses.accept(answer(attempt, items.get(2), 2, "public-correct"));

        var confirmation = "{\"expectedStateVersion\":3,\"completionConfirmed\":true}";
        var submitted = post(path + "/submit").contentType("application/json").header("Idempotency-Key", "public-submit")
                .content(confirmation);
        paused.perform(submitted).andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(false));
        paused.perform(submitted).andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(true));
        assertThat(views.read(attempt).result()).isNull();
        assertThat(count("attempt_submission")).isOne();
        assertThat(count("attempt_finalization_intent")).isOne();

        var failed = new AtomicBoolean();
        observer().beforeSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO attempt_result_notification_event")) {
                failed.set(true);
                throw new SQLException("synthetic release checkpoint", "08006", 2006);
            }
        };
        try { new PublicPracticeResultScheduler(resultWork, 2, "PT1S").poll(); }
        finally { observer().reset(); }
        assertThat(failed).isTrue();
        assertThat(count("attempt_automatic_result")).isOne();
        assertThat(count("attempt_result_release")).isZero();
        assertThat(count("attempt_result_notification_event")).isZero();
        assertThat(views.read(attempt).result()).isNull();

        // Restart loses the scan cursor. The already committed grade is used without rescoring.
        var graderCalls = new AtomicInteger();
        observer().beforeSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO attempt_automatic_result")) graderCalls.incrementAndGet();
        };
        try {
            var restarted = new PublicPracticeResultScheduler(resultWork, 2, "PT1S");
            restarted.poll();
            restarted.poll();
        } finally { observer().reset(); }
        assertThat(graderCalls).hasValue(0);
        paused.perform(get(path + "/review")).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.totalScore.earned").value(1))
                .andExpect(jsonPath("$.result.totalScore.possible").value(5));
        assertThat(count("attempt_result_release")).isOne();
        assertThat(count("attempt_result_notification_event")).isOne();
    }

    @Test void publicStartUsesCurrentContentAuthorityAndRollsBackReachedBinding() throws Exception {
        var order = new ArrayList<>(drafts(FAMILIES));
        var revision = publish(0, order);
        binding.bind(quizId, revision);
        var body = startBody(revision, 1);
        var mvc = publicPracticeMvc(true);
        var delegate = user("delegate", false);
        grant(delegate, "ATTEMPT_CREATE", "ATTEMPT_READ", "QUIZ_UPDATE");
        authenticate("delegate");
        mvc.perform(publicStart("delegated", body)).andExpect(status().isNotFound());
        assertThat(count("attempt_start_binding")).isZero();
        grant(delegate, "QUESTION_UPDATE", "QUESTION_ADMIN");

        var reached = new AtomicBoolean();
        observer().beforeSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("UPDATE attempt_allowance_scope SET start_ids")) {
                reached.set(true);
                throw new SQLException("synthetic start checkpoint", "08006", 2006);
            }
        };
        try { mvc.perform(publicStart("delegated", body)).andExpect(status().isServiceUnavailable()); }
        finally { observer().reset(); }
        assertThat(reached).isTrue();
        assertThat(count("attempt_start_binding")).isZero();
        assertThat(count("attempt_lifecycle_state")).isZero();
        assertThat(count("attempt_command_receipt")).isZero();
        mvc.perform(publicStart("delegated", body)).andExpect(status().isOk());
        revoke(delegate, "ATTEMPT_CREATE");
        mvc.perform(publicStart("delegated", body)).andExpect(status().isNotFound());
        assertThat(count("attempt_start_binding")).isOne();

        authenticate(username);
        order.add(draft(QuestionType.TRUE_FALSE));
        var next = publish(1, order);
        mvc.perform(publicStart("new-stale", body)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("START_STALE_PUBLICATION"));
        mvc.perform(publicStart("bad-shape", startBody(next, 2) + "{}"))
                .andExpect(status().isBadRequest());
        grant(delegate, "ATTEMPT_CREATE");
        authenticate("delegate");
        publicPracticeMvc(false).perform(publicStart("delegated", body)).andExpect(status().isOk())
                .andExpect(jsonPath("$.replayed").value(true)).andExpect(jsonPath("$.quizRevisionId").value(revision.toString()));
        assertThat(count("attempt_start_binding")).isOne();
    }

    @Test void publicPracticeWorkerSkipsLockedIntentAndNeverProcessesInternalStart() throws Exception {
        var revision = prepared();
        var internal = starts.start(command(revision, AnswerOrder.AUTHORED, "internal")).attemptId();
        var internalSubmission = submitPractice(internal, "internal-submit");
        var anna = startPractice(revision, "anna");
        var annaSubmission = submitPractice(anna, "anna-submit");
        var borisId = user("work-editor", false);
        grant(borisId, "ATTEMPT_CREATE", "ATTEMPT_READ", "QUESTION_UPDATE", "QUESTION_ADMIN");
        authenticate("work-editor");
        var boris = startPractice(revision, "boris");
        var borisSubmission = submitPractice(boris, "boris-submit");
        var locked = new CountDownLatch(1);
        var done = new CountDownLatch(1);
        var worker = Executors.newSingleThreadExecutor();
        try {
            var holder = worker.submit(() -> tx.executeWithoutResult(status -> {
                sql.queryForObject("SELECT 1 FROM attempt_finalization_intent WHERE submission_id=UUID_TO_BIN(?) FOR UPDATE",
                        Integer.class, annaSubmission.toString());
                locked.countDown();
                await(done);
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            var scheduler = new PublicPracticeResultScheduler(resultWork, 1, "PT1S");
            scheduler.poll();
            scheduler.poll();
            assertThat(graded(annaSubmission)).isZero();
            assertThat(graded(borisSubmission)).isOne();
            assertThat(graded(internalSubmission)).isZero();
            assertThat(count("attempt_result_release")).isOne();
            done.countDown();
            holder.get(10, TimeUnit.SECONDS);
        } finally {
            done.countDown();
            worker.shutdownNow();
            assertThat(worker.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
        new PublicPracticeResultScheduler(resultWork, 2, "PT1S").poll();
        assertThat(graded(annaSubmission)).isOne();
        assertThat(graded(internalSubmission)).isZero();
        assertThat(count("attempt_result_release")).isEqualTo(2);
    }

    @ParameterizedTest @ValueSource(strings = {"QUESTION_UPDATE", "ATTEMPT_READ"})
    void publicPracticeReleaseWaitsForTheSavedParticipantToRegainAccess(String permission) throws Exception {
        var revision = prepared();
        var editorName = "release-editor";
        var editor = user(editorName, false);
        grant(editor, "ATTEMPT_CREATE", "ATTEMPT_READ", "QUESTION_UPDATE", "QUESTION_ADMIN");
        authenticate(editorName);
        var attempt = startPractice(revision, "release-after-revocation");
        var submission = submitPractice(attempt, "submit-before-revocation");
        revoke(editor, permission);
        SecurityContextHolder.clearContext();

        var scheduler = new PublicPracticeResultScheduler(resultWork, 1, "PT1S");
        var denied = metrics.counter("quizmaker.practice.result.work", "version", "1", "outcome", "access_denied");
        double previousDenials = denied.count();
        scheduler.poll();
        assertThat(graded(submission)).isOne();
        assertThat(published(submission)).isZero();
        assertThat(count("attempt_result_notification_event")).isZero();
        assertThat(denied.count()).isEqualTo(previousDenials + 1);
        authenticate(editorName);
        publicPracticeMvc(true).perform(get("/api/v2/attempts/{id}/review", attempt)).andExpect(status().isNotFound());

        grant(editor, permission);
        SecurityContextHolder.clearContext();
        scheduler.poll();
        scheduler.poll();
        assertThat(graded(submission)).isOne();
        assertThat(published(submission)).isOne();
        assertThat(count("attempt_result_notification_event")).isOne();
        authenticate(editorName);
        publicPracticeMvc(true).perform(get("/api/v2/attempts/{id}/review", attempt)).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.totalScore.earned").value(0));
    }

    @Test void publicPracticeReleaseHoldsCurrentPermissionUntilCommit() throws Exception {
        var revision = prepared();
        var editorName = "release-race-editor";
        var editor = user(editorName, false);
        grant(editor, "ATTEMPT_CREATE", "ATTEMPT_READ", "QUESTION_UPDATE", "QUESTION_ADMIN");
        authenticate(editorName);
        var attempt = startPractice(revision, "release-race-start");
        var submission = submitPractice(attempt, "release-race-submit");

        var reachedRelease = new CountDownLatch(1);
        var allowCommit = new CountDownLatch(1);
        var releaseConnection = new AtomicLong();
        var threads = Executors.newFixedThreadPool(2);
        observer().beforeSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO attempt_result_release")) {
                releaseConnection.set(sql.queryForObject("SELECT CONNECTION_ID()", Long.class));
                reachedRelease.countDown();
                await(allowCommit, 30);
            }
        };
        try {
            var release = threads.submit(() -> new PublicPracticeResultScheduler(resultWork, 1, "PT1S").poll());
            await(reachedRelease, 20);
            var revocation = threads.submit(() -> revoke(editor, "QUESTION_UPDATE"));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            boolean waiting = false;
            while (!revocation.isDone() && System.nanoTime() < deadline) {
                waiting = Boolean.TRUE.equals(sql.queryForObject("""
                        SELECT EXISTS (SELECT 1 FROM performance_schema.data_lock_waits w
                        JOIN performance_schema.data_locks requesting ON requesting.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                        JOIN performance_schema.threads blocking ON blocking.THREAD_ID=w.BLOCKING_THREAD_ID
                        WHERE requesting.OBJECT_SCHEMA=? AND requesting.OBJECT_NAME='role_permissions'
                            AND blocking.PROCESSLIST_ID=?)
                        """, Boolean.class, SCHEMA, releaseConnection.get()));
                if (waiting) break;
                Thread.sleep(10);
            }
            assertThat(waiting).as("permission revocation waits for the real release transaction").isTrue();
            assertThat(published(submission)).isZero();
            allowCommit.countDown();
            release.get(10, TimeUnit.SECONDS);
            revocation.get(10, TimeUnit.SECONDS);
            assertThat(published(submission)).isOne();
            assertThat(count("attempt_result_notification_event")).isOne();
            publicPracticeMvc(true).perform(get("/api/v2/attempts/{id}/review", attempt)).andExpect(status().isNotFound());
        } finally {
            allowCommit.countDown();
            threads.shutdownNow();
            assertThat(threads.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
            observer().reset();
        }
    }

    @Test void publicPracticeWorkerRevisitsFailedReleaseWhileNewPagesKeepArriving() {
        var revision = prepared();
        var clock = (AdjustableClock) context.getBean(Clock.class);
        var first = submitPractice(startPractice(revision, "backlog-first"), "submit-first");
        clock.now = clock.now.plusSeconds(1);
        var second = submitPractice(startPractice(revision, "backlog-second"), "submit-second");

        var scheduler = new PublicPracticeResultScheduler(resultWork, 1, "PT1S");
        var failed = new AtomicBoolean();
        observer().beforeSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO attempt_result_notification_event")
                    && failed.compareAndSet(false, true)) {
                throw new SQLException("synthetic queued release checkpoint", "08006", 2006);
            }
        };
        try { scheduler.poll(); }
        finally { observer().reset(); }
        assertThat(failed).isTrue();
        assertThat(graded(first)).isOne();
        assertThat(published(first)).isZero();

        clock.now = clock.now.plusSeconds(1);
        var third = submitPractice(startPractice(revision, "backlog-third"), "submit-third");
        scheduler.poll();
        assertThat(published(second)).isOne();
        assertThat(published(third)).isZero();
        clock.now = clock.now.plusSeconds(1);
        var fourth = submitPractice(startPractice(revision, "backlog-fourth"), "submit-fourth");
        scheduler.poll();
        assertThat(published(first)).isOne();
        assertThat(graded(first)).isOne();
        assertThat(published(third)).isZero();
        assertThat(published(fourth)).isZero();
        scheduler.poll();
        scheduler.poll();
        assertThat(published(third)).isOne();
        assertThat(published(fourth)).isOne();
        assertThat(count("attempt_result_notification_event")).isEqualTo(4);
    }

    private int graded(UUID submission) {
        return sql.queryForObject("SELECT COUNT(*) FROM attempt_automatic_result WHERE submission_id=UUID_TO_BIN(?)",
                Integer.class, submission.toString());
    }

    private int published(UUID submission) {
        return sql.queryForObject("""
                SELECT COUNT(*) FROM attempt_result_release p
                JOIN attempt_automatic_result r ON r.id=p.result_id WHERE r.submission_id=UUID_TO_BIN(?)
                """, Integer.class, submission.toString());
    }

    private UUID startPractice(UUID revision, String key) {
        return starts.startPublicPractice(new AttemptStartService.PublicPracticeCommand(quizId, revision, 1,
                CommandReceipt.Key.from(key)), true).attemptId();
    }

    private UUID submitPractice(UUID attempt, String key) {
        return submissions.submit(new AttemptSubmissionService.Command(attempt, 1, true,
                CommandReceipt.Key.from(key))).submissionId();
    }

    private String startBody(UUID revision, long version) {
        return json.createObjectNode().put("quizRevisionId", revision.toString()).put("publicationVersion", version).toString();
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder publicStart(String key, String body) {
        return post("/api/v2/attempts/quizzes/{id}", quizId).contentType("application/json").header("Idempotency-Key", key).content(body);
    }

    private void assertHintRejected(PracticeHintService.Command command, String reason) {
        assertThatThrownBy(() -> hints.request(command)).isInstanceOfSatisfying(ResponseAcceptanceException.class,
                error -> assertThat(error.reason().name()).isEqualTo(reason)).hasNoCause();
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void practiceBatchScoresEveryFamilyAndReplaysOnlyCommittedFeedback(boolean correct) {
        var attempt = starts.start(command(withHints(), AnswerOrder.AUTHORED, "start")).attemptId();
        var items = delivery.read(attempt).form().items();
        hints.request(hint(attempt, items.get(0).id(), 1, "hint"));
        var input = new ArrayList<BatchItem>();
        for (var item : items) {
            var value = stableInput(item);
            switch (item.type()) {
                case MCQ_SINGLE -> {
                    var options = ((ParticipantContent.Choices)item.content()).options();
                    value.put("selectedOptionId", options.get(correct ? 0 : 1).id().toString());
                }
                case MCQ_MULTI -> {
                    var options = ((ParticipantContent.Choices)item.content()).options();
                    if (correct) value.withArray("selectedOptionIds").add(options.get(1).id().toString());
                }
                case TRUE_FALSE -> value.put("answer", correct);
                case FILL_GAP -> value.putArray("answers").addObject().put("gapId", 1).put("answer", correct ? "Paris" : "London");
                case ORDERING -> {
                    var order = ((ParticipantContent.Ordering)item.content()).items();
                    value.putArray("orderedItemIds").add(order.get(correct ? 0 : 1).id().toString())
                            .add(order.get(correct ? 1 : 0).id().toString());
                }
                default -> throw new AssertionError();
            }
            input.add(new BatchItem(item.id(), item.type(), value));
        }
        Collections.reverse(input);
        var command = new BatchCommand(attempt, 1, CommandReceipt.Key.from("batch"), input);
        var result = batches.acceptBatch(command);
        assertThat(result.responses()).hasSize(5).allSatisfy(row -> {
            assertThat(row.feedback().correctness()).isEqualTo(correct);
            assertThat(row.feedback().score()).isEqualTo(correct ? 1 : 0);
            assertThat(row.feedback().possible()).isOne();
        });
        assertThat(result.responses().get(1).feedback().explanation()).isNull();
        assertThat(result.responses().get(2).feedback().correctAnswer()).isEqualTo(new ItemFeedback.Truth(true));
        assertThat(result.responses().get(3).feedback().correctAnswer()).isEqualTo(new ItemFeedback.Gaps(List.of(new ItemFeedback.Gap(1, "Paris"))));
        assertThat(result.responses().get(4).feedback().correctAnswer()).isEqualTo(new ItemFeedback.Ordering(
                ((ParticipantContent.Ordering)items.get(4).content()).items().stream().map(o -> o.id()).toList()));
        var snapshot = targetSnapshot();
        assertThat(freshBatch().acceptBatch(command).responses()).isEqualTo(result.responses());
        var view = views.read(attempt);
        assertThat(view.result()).isNull();
        assertThat(view.items()).extracting(item -> item.practice().feedback()).containsExactlyElementsOf(
                result.responses().stream().map(AcceptedItem::feedback).toList());
        assertThat(targetSnapshot()).isEqualTo(snapshot);
        assertThat(count("attempt_practice_feedback")).isEqualTo(5);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void practiceHintCommitUncertaintyReconcilesOneUse(boolean committed) {
        var attempt = starts.start(command(withHints(), AnswerOrder.AUTHORED, "start")).attemptId();
        var request = hint(attempt, delivery.read(attempt).form().items().get(0).id(), 1, "hint");
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("UPDATE attempt_command_receipt") && reached.compareAndSet(false, true)) {
                if (committed) observer().failAfterCommit.set(true); else observer().failBeforeCommit.set(true);
            }
        };
        assertHintRejected(request, "UNKNOWN_OUTCOME");
        observer().reset();
        assertThat(reached).isTrue();
        assertThat(count("attempt_trace_event")).isEqualTo(committed ? 3 : 2);
        assertThat(hints.request(request).replayed()).isEqualTo(committed);
        assertThat(count("attempt_trace_event")).isEqualTo(3);
        assertThat(count("attempt_command_receipt")).isEqualTo(2);
        assertThat(views.read(attempt).items().get(0).practice().hintUsed()).isTrue();
    }

    @Test void practiceHintFollowsCallerRollbackAndCaughtFailureMarksRollbackOnly() {
        var attempt = starts.start(command(withHints(), AnswerOrder.AUTHORED, "start")).attemptId();
        var request = hint(attempt, delivery.read(attempt).form().items().get(0).id(), 1, "hint");
        var before = targetSnapshot();
        var counter = metrics.counter("quizmaker.attempt.hint", "outcome", "delivered");
        var initial = counter.count();
        tx.executeWithoutResult(status -> {
            assertThat(hints.request(request).replayed()).isFalse();
            assertThat(counter.count()).isEqualTo(initial);
            assertThat(views.read(attempt).items().get(0).practice().hintUsed()).isTrue();
            status.setRollbackOnly();
        });
        assertThat(targetSnapshot()).isEqualTo(before);
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO attempt_trace_event") && reached.compareAndSet(false, true))
                throw new SQLException("private-hint-marker", "HY000");
        };
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            assertThatThrownBy(() -> hints.request(request)).isInstanceOf(ResponseAcceptanceException.class)
                    .hasNoCause().hasMessageNotContaining("private-hint-marker");
        })).isInstanceOf(org.springframework.transaction.UnexpectedRollbackException.class);
        observer().reset();
        assertThat(reached).isTrue();
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(counter.count()).isEqualTo(initial);
        assertThat(hints.request(request).replayed()).isFalse();
        assertThat(counter.count()).isEqualTo(initial + 1);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void practiceHintAndAnswerSerializeInCommittedOrder(boolean hintFirst) throws Exception {
        var attempt = starts.start(command(withHints(), AnswerOrder.AUTHORED, "start")).attemptId();
        var item = delivery.read(attempt).form().items().get(0);
        var request = hint(attempt, item.id(), 1, "hint");
        var response = answer(attempt, item, 1, "answer");
        var worker = Executors.newSingleThreadExecutor();
        try {
            var second = tx.execute(status -> {
                if (hintFirst) hints.request(request); else responses.accept(response);
                var waiting = worker.submit(() -> {
                    authenticate(username);
                    try {
                        if (hintFirst) assertThat(responses.accept(response).feedback().score()).isOne();
                        else assertHintRejected(request, "STALE");
                    } finally { SecurityContextHolder.clearContext(); }
                });
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                        assertThat(admin.queryForObject("""
                                SELECT COUNT(*) FROM performance_schema.data_locks
                                WHERE OBJECT_SCHEMA=? AND OBJECT_NAME='attempt_lifecycle_state' AND LOCK_STATUS='WAITING'
                                """, Integer.class, SCHEMA)).isPositive());
                return waiting;
            });
            second.get(10, TimeUnit.SECONDS);
        } finally { worker.shutdownNow(); }
        var state = views.read(attempt).items().get(0).practice();
        assertThat(state.hintUsed()).isEqualTo(hintFirst);
        assertThat(state.feedback().score()).isOne();
        assertThat(count("attempt_trace_event")).isEqualTo(hintFirst ? 4 : 3);
        assertThat(count("attempt_command_receipt")).isEqualTo(hintFirst ? 3 : 2);
        assertThat(count("attempt_accepted_response")).isOne();
        assertThat(count("attempt_practice_feedback")).isOne();
    }

    @Test void practiceHttpHintAcceptanceAndResumeUseOnlyAuthorizedFieldsAndPrivateBindings() throws Exception {
        var attempt = starts.start(command(withHints(), AnswerOrder.AUTHORED, "start")).attemptId();
        var items = delivery.read(attempt).form().items();
        var item = items.get(2);
        var mvc = concurrencyMvc();
        String path = "/api/v2/attempts/" + attempt;
        var body = json.createObjectNode().put("expectedStateVersion", 1).put("formItemId", item.id().toString());
        var request = post(path + "/hints").contentType("application/json").content(body.toString())
                .header("Idempotency-Key", "private-hint-key");
        body.putObject("response").put("type", "TRUE_FALSE").put("answer", false);
        var submit = post(path + "/responses").contentType("application/json").content(body.toString())
                .header("Idempotency-Key", "private-answer-key");
        var before = targetSnapshot();
        var other = "practice-" + UUID.randomUUID().toString().substring(0, 8);
        grant(user(other, false), "ATTEMPT_READ", "ATTEMPT_CREATE", "QUESTION_UPDATE", "QUESTION_ADMIN");
        authenticate(other);
        var denied = mvc.perform(request).andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        assertThat(denied).doesNotContain("On the Seine", "hintUsed", "feedback", "protected-explanation");
        authenticate(username);
        assertThat(targetSnapshot()).isEqualTo(before);
        revoke(ownerId, "ATTEMPT_READ");
        try (var logs = new TransactionLogs("org.springframework.jdbc.core.StatementCreatorUtils",
                "org.springframework.web.servlet.mvc.method.annotation")) {
            for (boolean replay : List.of(false, true)) {
                var hintBody = mvc.perform(request).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                        .andExpect(jsonPath("$.replayed").value(replay)).andExpect(jsonPath("$.hint").value("On the Seine"))
                        .andReturn().getResponse().getContentAsString();
                assertThat(hintBody).doesNotContain("feedback", "correctAnswer", "score", "explanation");
                mvc.perform(submit).andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(replay))
                        .andExpect(jsonPath("$.feedback.correctness").value(false)).andExpect(jsonPath("$.feedback.score").value(0))
                        .andExpect(jsonPath("$.feedback.correctAnswer.kind").value("BOOLEAN"))
                        .andExpect(jsonPath("$.feedback.correctAnswer.answer").value(true))
                        .andExpect(jsonPath("$.feedback.explanation").value("protected-explanation"));
            }
            assertThat(logs.events.list).anyMatch(e -> e.getLoggerName().endsWith("StatementCreatorUtils")
                    && e.getFormattedMessage().contains("index 5") && e.getFormattedMessage().contains("[private SQL text]"));
            assertThat(logs.rendered()).contains("PracticeHintAcknowledgement", "AcceptedResponseAcknowledgement")
                    .doesNotContain("On the Seine", "private-hint-key", "private-answer-key", "protected-explanation");
        }
        assertThatThrownBy(() -> views.read(attempt)).isInstanceOf(
                uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.class);
        grant(ownerId, "ATTEMPT_READ");
        revoke(ownerId, "ATTEMPT_CREATE");
        mvc.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.items[2].practice.hintUsed").value(true))
                .andExpect(jsonPath("$.items[2].practice.feedback.score").value(0))
                .andExpect(jsonPath("$.items[0].practice.canRequestHint").value(false))
                .andExpect(jsonPath("$.items[0].practice.canAnswer").value(false))
                .andExpect(jsonPath("$.items[0].practice.feedback").doesNotExist())
                .andExpect(jsonPath("$.result").doesNotExist());
        mvc.perform(request).andExpect(status().isNotFound());
    }

    @Test void practiceMixedBatchDisclosesOnlyItsAcceptedItemsAndObservesTheOuterCommit() {
        var attempt = starts.start(command(withHints(), AnswerOrder.AUTHORED, "start")).attemptId();
        var items = delivery.read(attempt).form().items();
        var request = batch(attempt, items.subList(0, 2), 1, "mixed");
        var counter = metrics.counter("quizmaker.attempt.practice.feedback", "outcome", "captured");
        double before = counter.count();
        tx.executeWithoutResult(status -> {
            assertThat(batches.acceptBatch(request).responses()).extracting(row -> row.feedback().score()).containsExactly(1, 0);
            assertThat(counter.count()).isEqualTo(before);
            status.setRollbackOnly();
        });
        assertThat(counter.count()).isEqualTo(before);
        assertThat(count("attempt_practice_feedback")).isZero();
        assertThat(batches.acceptBatch(request).responses()).extracting(row -> row.feedback().score()).containsExactly(1, 0);
        assertThat(counter.count()).isEqualTo(before + 2);
        var resumed = views.read(attempt);
        assertThat(resumed.items().get(2).practice().feedback()).isNull();
        assertThat(resumed.items().get(2).practice().canAnswer()).isTrue();
        assertThat(count("attempt_practice_feedback")).isEqualTo(2);
    }

    @Test void practiceUpgradePreservesPriorReceiptsAndNeverBackfillsOldAnswers() {
        var attempt = starts.start(command(withHints(), AnswerOrder.AUTHORED, "start")).attemptId();
        var request = answer(attempt, delivery.read(attempt).form().items().get(0), 1, "old-answer");
        var original = recreated(null).accept(request);
        assertThat(original.feedback()).isNull();
        var before = targetSnapshot();
        var replay = responses.accept(request);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.acceptedResponseId()).isEqualTo(original.acceptedResponseId());
        assertThat(replay.feedback()).isNull();
        var item = views.read(attempt).items().get(0).practice();
        assertThat(item.locked()).isTrue();
        assertThat(item.feedback()).isNull();
        assertThat(targetSnapshot()).isEqualTo(before);

        // Exercise the vocabulary change on populated pre-upgrade rows in a separate catalog.
        String previous = SCHEMA + "_old";
        admin.execute("CREATE DATABASE " + previous + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        try {
            var flyway = org.flywaydb.core.Flyway.configure().dataSource(admin.getDataSource())
                    .defaultSchema(previous).locations("classpath:db/migration");
            flyway.target("189").load().migrate();
            for (var table : List.of("users", "attempt_lifecycle_state", "attempt_command_receipt"))
                admin.update("INSERT INTO " + previous + "." + table + " SELECT * FROM " + SCHEMA + "." + table);
            String select = "SELECT CONCAT(HEX(id),operation,HEX(result_id),state_version) FROM "
                    + previous + ".attempt_command_receipt ORDER BY id";
            var receipts = admin.queryForList(select, String.class);
            assertThat(receipts).hasSize(2);
            assertThat(flyway.target("190").load().migrate().migrationsExecuted).isOne();
            assertThat(admin.queryForList(select, String.class)).isEqualTo(receipts);
            assertThat(admin.queryForObject("SELECT COUNT(*) FROM " + previous + ".attempt_practice_feedback", Long.class)).isZero();
        } finally { admin.execute("DROP DATABASE " + previous); }
    }

    @Test void practiceHintDoesNotBlockAnEditorAnsweringOnTheSameRevision() throws Exception {
        var revision = withHints();
        var attempt = starts.start(command(revision, AnswerOrder.AUTHORED, "start")).attemptId();
        var item = delivery.read(attempt).form().items().get(0);
        var name = "practice-" + UUID.randomUUID().toString().substring(0, 8);
        grant(user(name, false), "ATTEMPT_CREATE", "ATTEMPT_READ", "QUESTION_UPDATE", "QUESTION_ADMIN");
        authenticate(name);
        var peer = starts.start(command(revision, AnswerOrder.AUTHORED, "peer")).attemptId();
        var response = answer(peer, delivery.read(peer).form().items().get(0), 1, "peer-answer");
        authenticate(username);
        var worker = Executors.newSingleThreadExecutor();
        try {
            var held = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var holder = worker.submit(() -> {
                authenticate(username);
                try {
                    tx.executeWithoutResult(status -> {
                        hints.request(hint(attempt, item.id(), 1, "held"));
                        held.countDown();
                        await(release);
                    });
                } finally { SecurityContextHolder.clearContext(); }
            });
            try {
                assertThat(held.await(5, TimeUnit.SECONDS)).isTrue();
                authenticate(name);
                assertThat(responses.accept(response).feedback().score()).isOne();
                assertThat(count("attempt_practice_feedback")).isOne();
                assertThat(count("attempt_trace_event")).isEqualTo(5);
                assertThat(holder.isDone()).isFalse();
            } finally { release.countDown(); }
            holder.get(10, TimeUnit.SECONDS);
            assertThat(count("attempt_trace_event")).isEqualTo(6);
        } finally { worker.shutdownNow(); }
    }

    private UUID prepared() {
        var revision = publish(0, drafts(FAMILIES));
        binding.bind(quizId, revision);
        return revision;
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"answer", "batch", "form", "start", "neighbour-form", "neighbour-revision"})
    void sameRevisionParticipantsCommitWhileAnotherAnswerTransactionRemainsOpen(String operation) throws Exception {
        var revision = prepared();
        var anna = starts.start(command(revision, AnswerOrder.AUTHORED, "anna-start"));
        var annaItem = delivery.read(anna.attemptId()).form().items().get(2);
        var formStore = context.getBean(uk.gegc.quizmaker.features.attempt.domain.repository.FixedFormRepository.class);
        var retainedForm = tx.execute(status -> formStore.findByIds(ownerId, List.of(anna.formId())).get(0));
        var revisionStore = context.getBean(QuizRevisionRepository.class);
        var retainedRevision = revisionStore.findById(ownerId, revision).orElseThrow();
        String borisName = "acceptance-boris-" + UUID.randomUUID().toString().substring(0, 8);
        var borisId = user(borisName, false);
        // The current target policy admits the owner or a full editor, not arbitrary students.
        grant(borisId, "ATTEMPT_READ", "ATTEMPT_CREATE", "QUESTION_UPDATE", "QUIZ_MODERATE");
        authenticate(borisName);
        // The start case must have no existing active attempt for Boris.
        var boris = (!operation.equals("answer") && !operation.equals("batch") && !operation.equals("form")) ? null : starts.start(command(revision, AnswerOrder.AUTHORED, "boris-start"));
        var borisItem = boris == null ? null : delivery.read(boris.attemptId()).form().items().get(2);
        var annaDone = new CountDownLatch(1);
        var releaseAnna = new CountDownLatch(1);
        var annaConnection = new AtomicLong();
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> {
                authenticate(username);
                try {
                    var outer = new TransactionTemplate(manager);
                    outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
                    outer.executeWithoutResult(status -> {
                        assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("READ-COMMITTED");
                        annaConnection.set(sql.queryForObject("SELECT CONNECTION_ID()", Long.class));
                        assertThat(responses.accept(answer(anna.attemptId(), annaItem, 1, "anna-answer")).replayed()).isFalse();
                        annaDone.countDown();
                        await(releaseAnna);
                    });
                } finally { SecurityContextHolder.clearContext(); }
            });
            assertThat(annaDone.await(10, TimeUnit.SECONDS)).isTrue();
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
                // ENGINE_TRANSACTION_ID identifies the lock owner; THREAD_ID can identify its creator instead.
                var locks = admin.queryForList("""
                        SELECT l.LOCK_MODE FROM performance_schema.data_locks l
                        JOIN information_schema.innodb_trx t ON t.trx_id=l.ENGINE_TRANSACTION_ID
                        WHERE t.trx_mysql_thread_id=? AND l.OBJECT_SCHEMA=?
                          AND l.OBJECT_NAME='question_revisions' AND l.LOCK_TYPE='RECORD'
                        """, String.class, annaConnection.get(), SCHEMA);
                assertThat(locks).isNotEmpty().allSatisfy(mode -> assertThat(mode).startsWith("S"));
            });
            var childLocks = admin.queryForList("""
                    SELECT l.OBJECT_NAME, l.INDEX_NAME, l.LOCK_MODE, COUNT(*) AS lock_count
                    FROM performance_schema.data_locks l
                    JOIN information_schema.innodb_trx t ON t.trx_id=l.ENGINE_TRANSACTION_ID
                    WHERE t.trx_mysql_thread_id=? AND l.OBJECT_SCHEMA=? AND l.LOCK_TYPE='RECORD'
                      AND l.OBJECT_NAME IN ('attempt_form_item','attempt_form_item_option_order',
                          'attempt_form_option','question_option_revisions')
                    GROUP BY l.OBJECT_NAME,l.INDEX_NAME,l.LOCK_MODE
                    """, annaConnection.get(), SCHEMA);
            System.out.println("906 child read lock footprint: " + childLocks);
            // Trace and accepted-response FKs protect exactly their referenced item.
            // No rows are locked merely to read the rest of the form/options.
            assertThat(childLocks).hasSize(2).allSatisfy(lock -> {
                assertThat(lock.get("OBJECT_NAME") + "/" + lock.get("INDEX_NAME")).isIn(
                        "attempt_form_item/PRIMARY", "attempt_form_item_option_order/uq_form_option_question");
                assertThat(lock.get("LOCK_MODE")).isEqualTo("S,REC_NOT_GAP");
                assertThat(((Number) lock.get("lock_count")).intValue()).isEqualTo(1);
            });
            var second = workers.submit(() -> {
                authenticate(borisName);
                try {
                    // Real standalone v2 owners choose RC even when this server defaults to RR.
                    return switch (operation) {
                            case "answer" -> {
                                var accepted = responses.accept(answer(boris.attemptId(), borisItem, 1, "boris-answer"));
                                assertThat(accepted.replayed()).isFalse();
                                yield boris.attemptId();
                            }
                            case "batch" -> {
                                var result=batches.acceptBatch(batch(boris.attemptId(), delivery.read(boris.attemptId()).form().items(), 1, "boris-batch"));
                                assertThat(result.responses()).hasSize(5); yield boris.attemptId();
                            }
                            case "form" -> {
                                var form = delivery.read(boris.attemptId()).form();
                                assertThat(form.items()).hasSize(FAMILIES.size());
                                yield boris.attemptId();
                            }
                            case "start" -> starts.start(command(revision, AnswerOrder.AUTHORED, "boris-new-start")).attemptId();
                            case "neighbour-form" -> {
                                var form = new uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm(
                                        nextUuid(anna.formId()), 1, revision, retainedForm.items());
                                context.getBean(FormOptionOrderService.class).createOrReplay(ownerId, form,
                                        new AnswerOrderingPolicy(AnswerOrder.AUTHORED, 1));
                                yield anna.attemptId();
                            }
                            case "neighbour-revision" -> {
                                var r = retainedRevision;
                                // A real aggregate insert with keys adjacent to Anna's retained revision/items.
                                revisionStore.insert(new uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision(
                                        nextUuid(r.id()), r.quizId(), r.ownerId(), r.schemaVersion(), r.title(), r.description(), r.createdAt(),
                                        r.items().stream().map(i -> new uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision.Item(
                                                nextUuid(i.id()), i.authoredPosition(), i.question())).toList()));
                                yield anna.attemptId();
                            }
                            default -> throw new AssertionError(operation);
                        };
                } finally { SecurityContextHolder.clearContext(); }
            });
            var committedAttempt = second.get(5, TimeUnit.SECONDS);
            assertThat(first.isDone()).as("Anna's transaction must still hold its locks").isFalse();
            if (operation.equals("neighbour-form")) {
                assertThat(tx.execute(status -> formStore.findByIds(ownerId, List.of(nextUuid(anna.formId())))).get(0).items())
                        .isEqualTo(retainedForm.items());
            }
            if (operation.equals("neighbour-revision")) {
                assertThat(revisionStore.findById(ownerId, nextUuid(revision)).orElseThrow().items())
                        .hasSize(retainedRevision.items().size());
            }
            assertThat(count("attempt_accepted_response")).isEqualTo(operation.equals("answer") ? 1 : operation.equals("batch") ? 5 : 0);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_lifecycle_state WHERE attempt_id=UUID_TO_BIN(?)",
                    Integer.class, committedAttempt.toString())).isEqualTo(1);
            assertThat(observer().sqlErrorCodes).doesNotContain(1205, 1213);
            releaseAnna.countDown();
            first.get(10, TimeUnit.SECONDS);
            assertThat(count("attempt_accepted_response")).isEqualTo(operation.equals("answer") ? 2 : operation.equals("batch") ? 6 : 1);
        } finally {
            releaseAnna.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
            authenticate(username);
        }
    }
    @ParameterizedTest @CsvSource({"false,answer", "true,answer", "false,batch", "true,batch",
            "false,form", "true,form", "false,start", "true,start"})
    void exactBindingReplayAndNewParticipantCompleteBeforeStandaloneHolder(boolean batchHolder, String operation) throws Exception {
        var revision = prepared();
        var expectedBindings = binding.bind(quizId, revision);
        var anna = starts.start(command(revision, AnswerOrder.AUTHORED, "replay-anna"));
        var annaItems = delivery.read(anna.attemptId()).form().items();
        String borisName = "acceptance-peer-" + UUID.randomUUID().toString().substring(0, 8);
        var borisId = user(borisName, false);
        grant(borisId, "ATTEMPT_READ", "ATTEMPT_CREATE", "QUESTION_UPDATE", "QUIZ_MODERATE");
        authenticate(borisName);
        var boris = operation.equals("start") ? null : starts.start(command(revision, AnswerOrder.AUTHORED, "replay-boris"));
        var borisItems = boris == null ? List.<ParticipantForm.Item>of() : delivery.read(boris.attemptId()).form().items();
        var mvc = concurrencyMvc();
        assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
        var replaySql = new CopyOnWriteArrayList<String>();
        var actualIsolation = ConcurrentHashMap.<String>newKeySet();
        var replayThreads = ConcurrentHashMap.<String>newKeySet();
        var replayReached = new CountDownLatch(2);
        var held = new CountDownLatch(1); var release = new CountDownLatch(1);
        var once = new AtomicBoolean(); var workers = Executors.newFixedThreadPool(4);
        observer().beforeSql = (statement, connection) -> {
            if (!statement.startsWith("SELECT @@transaction_isolation") && !Thread.currentThread().getName().startsWith("binding-replay")) {
                actualIsolation.add(sql.queryForObject("SELECT @@transaction_isolation", String.class));
            }
            if (Thread.currentThread().getName().startsWith("binding-replay")) {
                replaySql.add(statement);
                if (statement.contains("SELECT q.id FROM question_revisions q WHERE q.id=")
                        && replayThreads.add(Thread.currentThread().getName())) replayReached.countDown();
            }
            if (statement.startsWith("INSERT INTO attempt_accepted_response") && once.compareAndSet(false, true)) {
                held.countDown(); await(release, 30);
            }
        };
        try {
            var first = workers.submit(() -> {
                authenticate(username);
                try {
                    httpOperation(mvc, batchHolder ? "batch" : "answer", anna.attemptId(), annaItems, "holder");
                    return null;
                } finally { SecurityContextHolder.clearContext(); }
            });
            assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
            var ready = new CyclicBarrier(2);
            Callable<List<uk.gegc.quizmaker.features.question.domain.model.contract.QuestionContractBinding>> repeat = () -> {
                String original = Thread.currentThread().getName();
                Thread.currentThread().setName("binding-replay-" + original); authenticate(username);
                try { ready.await(10, TimeUnit.SECONDS); return binding.bind(quizId, revision); }
                finally { SecurityContextHolder.clearContext(); Thread.currentThread().setName(original); }
            };
            var replay = workers.submit(repeat); var replayAgain = workers.submit(repeat);
            assertThat(replayReached.await(10, TimeUnit.SECONDS)).as("Both binders reach question protection before Boris starts").isTrue();
            var second = workers.submit(() -> {
                authenticate(borisName);
                try {
                    if (operation.equals("start")) return starts.start(command(revision, AnswerOrder.AUTHORED, "peer-start")).attemptId();
                    httpOperation(mvc, operation, boris.attemptId(), borisItems, "peer"); return boris.attemptId();
                }
                finally { SecurityContextHolder.clearContext(); }
            });
            assertThat(replay.get(5, TimeUnit.SECONDS)).isEqualTo(expectedBindings);
            assertThat(replayAgain.get(5, TimeUnit.SECONDS)).isEqualTo(expectedBindings);
            UUID committed = second.get(5, TimeUnit.SECONDS);
            assertThat(replaySql).isNotEmpty().allSatisfy(q -> assertThat(q).doesNotContain("FOR UPDATE")
                    .doesNotStartWith("INSERT INTO question_revision_contract_bindings"));
            // Use an independent observer without triggering the application's SQL hook.
            assertThat(admin.queryForObject("SELECT COUNT(*) FROM " + SCHEMA + ".attempt_lifecycle_state WHERE attempt_id=UUID_TO_BIN(?)",
                    Integer.class, committed.toString())).isEqualTo(1);
            assertThat(actualIsolation).containsExactly("READ-COMMITTED");
            observer().beforeSql = null;
            assertThat(first.isDone()).as("No-op bind and peer commit before Anna is released").isFalse();
            int peerCount = operation.equals("answer") ? 1 : operation.equals("batch") ? 5 : 0;
            assertThat(count("attempt_accepted_response")).isEqualTo(peerCount);
            release.countDown(); first.get(10, TimeUnit.SECONDS);
            assertThat(count("attempt_accepted_response")).isEqualTo(peerCount + (batchHolder ? 5 : 1));
        } finally {
            release.countDown(); workers.shutdownNow();
            assertThat(workers.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
            observer().reset(); authenticate(username);
        }
    }

    private org.springframework.test.web.servlet.MockMvc concurrencyMvc() {
        return concurrencyMvc(views);
    }

    private org.springframework.test.web.servlet.MockMvc concurrencyMvc(ParticipantAttemptViewService reader) {
        return practiceMvc(reader, true);
    }

    private org.springframework.test.web.servlet.MockMvc publicPracticeMvc(boolean newStartsEnabled) {
        return practiceMvc(views, newStartsEnabled);
    }

    private org.springframework.test.web.servlet.MockMvc practiceMvc(ParticipantAttemptViewService reader, boolean newStartsEnabled) {
        var converter = new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter();
        var converters = new ArrayList<org.springframework.http.converter.HttpMessageConverter<?>>(List.of(converter));
        new uk.gegc.quizmaker.features.attempt.api.ResponseAcceptanceJsonConfig().extendMessageConverters(converters);
        new uk.gegc.quizmaker.features.attempt.api.ResponseBatchJsonConfig().extendMessageConverters(converters);
        new AttemptSubmissionJsonConfig().extendMessageConverters(converters);
        return org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                new PublicPracticeStartController(starts, newStartsEnabled),
                new AttemptSubmissionController(submissions, Optional.empty(), validator, Optional.empty(), false),
                new uk.gegc.quizmaker.features.attempt.api.ResponseAcceptanceController(responses, json, java.util.Optional.empty(), validator, java.util.Optional.empty()),
                new uk.gegc.quizmaker.features.attempt.api.ResponseBatchController(batches, json),
                new uk.gegc.quizmaker.features.attempt.api.PracticeHintController(hints),
                new uk.gegc.quizmaker.features.attempt.api.ParticipantAttemptViewController(reader, Optional.empty()),
                new uk.gegc.quizmaker.features.attempt.api.AttemptFormController(delivery))
                .setControllerAdvice(new PublicPracticeStartErrorHandler(), new AttemptSubmissionErrorHandler(),
                        new uk.gegc.quizmaker.features.attempt.api.ResponseAcceptanceErrorHandler(),
                        new uk.gegc.quizmaker.features.attempt.api.ResponseBatchErrorHandler(),
                        new uk.gegc.quizmaker.features.attempt.api.ParticipantAttemptViewErrorHandler(),
                        new uk.gegc.quizmaker.features.attempt.api.AttemptDeliveryErrorHandler())
                .setMessageConverters(converters.toArray(org.springframework.http.converter.HttpMessageConverter[]::new)).build();
    }

    private void httpOperation(org.springframework.test.web.servlet.MockMvc mvc, String operation, UUID attempt,
                               List<ParticipantForm.Item> items, String key) throws Exception {
        assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        String path = "/api/v2/attempts/" + attempt;
        if (operation.equals("form")) {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path + "/form"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
            return;
        }
        var body = json.createObjectNode().put("expectedStateVersion", 1);
        if (operation.equals("batch")) {
            var responses = body.putArray("responses");
            for (var item : items) responses.addObject().put("formItemId", item.id().toString())
                    .set("response", stableInput(item).put("type", item.type().name()));
        } else body.put("formItemId", items.get(2).id().toString())
                .set("response", stableInput(items.get(2)).put("type", items.get(2).type().name()));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path + "/responses" + (operation.equals("batch") ? "/batch" : ""))
                        .header("Idempotency-Key", key).contentType("application/json").content(body.toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
    }

    @Test void manualSessionIsolationMutationDoesNotChangeAnExistingRrSnapshot() throws Exception {
        // Characterization of UNSUPPORTED caller manipulation, not a supported RC entry.
        var revision = prepared(); var started = starts.start(command(revision, AnswerOrder.AUTHORED, "isolation-limit"));
        var executor = Executors.newSingleThreadExecutor();
        try {
            new TransactionTemplate(manager).executeWithoutResult(status -> {
                String old = sql.queryForObject("SELECT title FROM quizzes WHERE quiz_id=UUID_TO_BIN(?)", String.class, quizId.toString());
                try { executor.submit(() -> sql.update("UPDATE quizzes SET title='later-title' WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString())).get(10, TimeUnit.SECONDS); }
                catch (Exception failure) { throw new AssertionError(failure); }
                sql.execute("SET SESSION TRANSACTION ISOLATION LEVEL READ COMMITTED");
                try {
                    assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("READ-COMMITTED");
                    assertThat(sql.queryForObject("SELECT title FROM quizzes WHERE quiz_id=UUID_TO_BIN(?)", String.class, quizId.toString())).isEqualTo(old);
                    // The guard sees session metadata, not the already-created snapshot.
                    assertThatCode(() -> uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions.requireCompatible(manager, false))
                            .doesNotThrowAnyException();
                    assertThat(delivery.read(started.attemptId()).form().items()).hasSize(5);
                } finally { sql.execute("SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ"); status.setRollbackOnly(); }
            });
        } finally { executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
        assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
    }

    private static UUID nextUuid(UUID value) {
        long low = value.getLeastSignificantBits() + 1;
        return new UUID(value.getMostSignificantBits() + (low == 0 ? 1 : 0), low);
    }

    @ParameterizedTest @ValueSource(ints = {1, 20})
    void immutableReadCostRemainsBatchedAndRecordsRowsAndBytes(int items) {
        var revision = publish(0, drafts(QuestionType.MCQ_SINGLE, items));
        binding.bind(quizId, revision);
        var started = starts.start(command(revision, AnswerOrder.AUTHORED, "read-cost"));
        var item = delivery.read(started.attemptId()).form().items().get(0);
        tx.executeWithoutResult(status -> {
            long connection = sql.queryForObject("SELECT CONNECTION_ID()", Long.class);
            var before = wireCounters(connection);
            observer().selects.clear();
            responses.accept(answer(started.attemptId(), item, 1, "cost-answer"));
            int selects = observer().selects.size();
            var after = wireCounters(connection);
            long rows = after.get("Rows_sent") - before.get("Rows_sent");
            long bytes = after.get("Bytes_sent") - before.get("Bytes_sent");
            System.out.printf("906 response read cost: items=%d selects=%d rows=%d bytes=%d%n", items, selects, rows, bytes);
            assertThat(selects).isLessThanOrEqualTo(50);
            assertThat(rows).isBetween((long) items, 20L * items + 100);
            assertThat(bytes).isPositive();
        });
    }

    private Map<String, Long> wireCounters(long connection) {
        var result = new HashMap<String, Long>();
        admin.query("""
                SELECT s.VARIABLE_NAME,s.VARIABLE_VALUE FROM performance_schema.status_by_thread s
                JOIN performance_schema.threads t ON t.THREAD_ID=s.THREAD_ID
                WHERE t.PROCESSLIST_ID=? AND s.VARIABLE_NAME='Bytes_sent'
                """, (org.springframework.jdbc.core.RowCallbackHandler) row ->
                        result.put(row.getString(1), Long.parseLong(row.getString(2))), connection);
        result.put("Rows_sent", admin.queryForObject("""
                SELECT COALESCE(SUM(s.SUM_ROWS_SENT),0)
                FROM performance_schema.events_statements_summary_by_thread_by_event_name s
                JOIN performance_schema.threads t ON t.THREAD_ID=s.THREAD_ID
                WHERE t.PROCESSLIST_ID=?
                """, Long.class, connection));
        assertThat(result).containsKeys("Rows_sent", "Bytes_sent");
        return result;
    }

    private static ContentPolicy content(UUID revision) {
        return new ContentPolicy(revision, 1, FormMode.PRECOMPUTED, SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED);
    }
    AttemptStartService.Command command(UUID revision, AnswerOrder order, String key) {
        return new AttemptStartService.Command(1, quizId, content(revision), 1, CommandReceipt.Key.from(key),
                BuiltInPracticePreset.REFERENCE, LegacyPracticeRequest.LaunchContext.ORDINARY, "ALL_AT_ONCE", order);
    }
    private static void authenticate(String name) {
        var principal = org.springframework.security.core.userdetails.User.withUsername(name).password("test-only").authorities(List.of()).build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }
    private void grant(UUID userId, String... names) {
        tx.executeWithoutResult(s -> {
            String role = "acceptance-" + UUID.randomUUID();
            sql.update("INSERT INTO roles(role_name,is_default) VALUES (?,FALSE)", role);
            for (String name : names) assertThat(sql.update("INSERT INTO role_permissions(role_id,permission_id) SELECT r.role_id,p.permission_id FROM roles r CROSS JOIN permissions p WHERE r.role_name=? AND p.permission_name=?", role, name)).isEqualTo(1);
            sql.update("INSERT INTO user_roles(user_id,role_id) SELECT UUID_TO_BIN(?),role_id FROM roles WHERE role_name=?", userId.toString(), role);
        });
    }

}
