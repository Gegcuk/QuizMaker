package uk.gegc.quizmaker.features.attempt.submission;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import uk.gegc.quizmaker.features.attempt.api.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.domain.model.form.ParticipantForm;
import uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.CompletionFacts;
import uk.gegc.quizmaker.features.attempt.domain.model.submission.AttemptSubmissionException;
import uk.gegc.quizmaker.features.attempt.domain.model.trace.ExecutionTrace;
import uk.gegc.quizmaker.features.attempt.domain.model.activity.ActivityContract.ResponseRetention;
import uk.gegc.quizmaker.features.attempt.domain.model.activity.ActivityContract.StartFacts;
import uk.gegc.quizmaker.features.attempt.domain.model.activity.ActivityContractException;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptSubmissionRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptExpiryRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptAccessRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.CommandReceiptRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.UngradedActivityRepository;
import uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Function;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import jakarta.validation.Validator;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.StatementCreatorUtils;
import org.springframework.jdbc.datasource.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.application.impl.*;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraft;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.DraftCleanup.*;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.DraftCommandException;
import uk.gegc.quizmaker.features.attempt.domain.repository.DraftCleanupRepository;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.*;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection;
import uk.gegc.quizmaker.features.attempt.infra.repository.*;
import uk.gegc.quizmaker.features.attempt.infra.selection.SelectionEvidenceJson;
import uk.gegc.quizmaker.features.category.domain.model.Category;
import uk.gegc.quizmaker.features.category.domain.repository.CategoryRepository;
import uk.gegc.quizmaker.features.media.application.SavedImageStorage;
import uk.gegc.quizmaker.features.media.application.impl.RetainedImageServiceImpl;
import uk.gegc.quizmaker.features.media.config.MediaStorageProperties;
import uk.gegc.quizmaker.features.media.domain.model.SavedImageVersion;
import uk.gegc.quizmaker.features.question.application.*;
import uk.gegc.quizmaker.features.question.application.contract.VersionedScoringContract;
import uk.gegc.quizmaker.features.question.application.impl.*;
import uk.gegc.quizmaker.features.question.config.BaselineQuestionContractConfig;
import uk.gegc.quizmaker.features.question.config.OpenQuestionContractConfig;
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
import uk.gegc.quizmaker.features.result.application.AutomaticResultService;
import uk.gegc.quizmaker.features.result.domain.model.AutomaticResult;
import uk.gegc.quizmaker.features.result.domain.model.AutomaticResultException;
import uk.gegc.quizmaker.features.user.application.impl.AuthenticatedUserLookupImpl;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.shared.security.AppPermissionEvaluator;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException;
import static uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException.Reason.*;

/** Real publication and five-family bindings feed the real atomic start. Only external storage is fake. */
@Tag("db-serial")
@ImportAutoConfiguration(ValidationAutoConfiguration.class)
@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test-mysql")
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=none", "spring.flyway.enabled=true",
        "quizmaker.attempts.ungraded-participant-enabled=true", "quizmaker.attempts.submission-enabled=true",
        "quizmaker.attempts.response-acceptance-enabled=true", "quizmaker.attempts.participant-view-enabled=true",
        "quizmaker.attempts.editable-responses-enabled=true", "quizmaker.attempts.draft-commands-enabled=true"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import(AttemptSubmissionMySqlIntegrationTest.Config.class)
class AttemptSubmissionMySqlIntegrationTest {
    @ParameterizedTest @ValueSource(ints = {-1, 1, 4, 8, 2})
    void rejectsIncompatibleCallerBeforeIdentityOrReservation(int isolation) {
        var f = fixture(false, 3, 1);
        var before = targetSnapshot();
        for (Runnable action : java.util.List.<Runnable>of(() -> submissions.submit(submit(f, "context")))) {
            var caller = new TransactionTemplate(manager); caller.setIsolationLevel(isolation);
            caller.setReadOnly(isolation == 2);
            caller.executeWithoutResult(status -> {
                sql.queryForObject("SELECT COUNT(*) FROM attempt_command_receipt", Integer.class);
                observer().reset();
                assertThatThrownBy(action::run).isInstanceOfSatisfying(
                        uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException.class, failure -> {
                            assertThat(failure.reason().name()).isEqualTo(isolation == 2 ? "READ_ONLY" : "INCOMPATIBLE_ISOLATION");
                            assertThat(failure.getCause()).isNull(); assertThat(failure.getSuppressed()).isEmpty();
                        });
                assertThat(observer().selects).isEmpty(); status.setRollbackOnly();
            });
        }
        assertThat(targetSnapshot()).isEqualTo(before);
    }

    @Test void allOwnedTransactionsIncludingIdentityAndFollowUpUseActualRc() {
        var f = fixture(false, 3, 1);
        assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
        var observed = new java.util.concurrent.atomic.AtomicInteger();
        observer().beforeSql = (statement, connection) -> {
            if (statement.startsWith("SELECT @@transaction_isolation")) return;
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("READ-COMMITTED");
            observed.incrementAndGet();
        };
        try { submissions.submit(submit(f, "actual-rc")); } finally { observer().reset(); }
        assertThat(observed.get()).isPositive();
        assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
    }

    @Test void expiryReadAndWriteOwnRcAndSurviveRollbackOfSuspendedRrCaller() {
        var f = timedFixture(false, 2, 1); var deadline = effective(f.attempt()); expiryClock().now = deadline;
        var outer = new TransactionTemplate(manager); outer.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        var observed = new java.util.concurrent.atomic.AtomicInteger();
        outer.executeWithoutResult(status -> {
            sql.update("UPDATE categories SET category_name='uncommitted-expiry-caller'");
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_expiry_receipt", Integer.class)).isZero();
            observer().beforeSql = (statement, connection) -> {
                if (statement.startsWith("SELECT @@transaction_isolation")) return;
                assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("READ-COMMITTED");
                observed.incrementAndGet();
            };
            try { assertThat(expiry().runBatch(100, null).expired()).isEqualTo(1); }
            finally { observer().reset(); }
            assertThat(observed.get()).isPositive();
            assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_expiry_receipt", Integer.class)).isZero();
            status.setRollbackOnly();
        });
        assertExpiry(f.attempt(), deadline, 1, 1);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM categories WHERE category_name='uncommitted-expiry-caller'", Integer.class)).isZero();
    }

    static final String SCHEMA = "attempt_submission_" + UUID.randomUUID().toString().replace("-", "");
    static JdbcTemplate admin;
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
        p.add("spring.datasource.url", () -> base + SCHEMA + options);
        p.add("spring.datasource.username", () -> user); p.add("spring.datasource.password", () -> password);
        p.add("quizmaker.attempt.selection.seed-key-version", () -> "7");
        p.add("quizmaker.attempt.selection.seed-key-base64", () -> {
            byte[] fixtureKey = new byte[32];
            Arrays.fill(fixtureKey, (byte) 19);
            return Base64.getEncoder().encodeToString(fixtureKey);
        });
    }
    @AfterAll static void dropDatabase() { if (schemaCreated) admin.execute("DROP DATABASE " + SCHEMA); }

    static class AdjustableClock extends Clock {
        volatile Instant now=Instant.parse("2026-11-05T12:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now,zone); }
        @Override public Instant instant() { return now; }
    }
    @Import({uk.gegc.quizmaker.features.attempt.support.PracticeLanguageTestConfig.class,
        uk.gegc.quizmaker.features.attempt.infra.repository.JdbcBranchingRepository.class, uk.gegc.quizmaker.shared.config.TransactionConfig.class, AttemptExpiryServiceImpl.class, AttemptExpiryFactsServiceImpl.class, JdbcAttemptExpiryRepository.class,
            SectionProgressServiceImpl.class, JdbcSectionProgressRepository.class, JdbcSectionTimingRepository.class,
            JdbcStructuredFormRepository.class, JdbcSectionExecutionPolicyRepository.class,
            SubmittedAttemptSourceImpl.class, JdbcSubmittedAttemptRepository.class,
            uk.gegc.quizmaker.features.result.application.impl.AutomaticResultServiceImpl.class,
            uk.gegc.quizmaker.features.result.infra.repository.JdbcAutomaticResultRepository.class,
            uk.gegc.quizmaker.features.attempt.infra.repository.JdbcNavigationRepository.class, QuizRevisionPublicationServiceImpl.class, JdbcQuizPublicationRepository.class, JdbcQuizRevisionRepository.class,
            JdbcQuestionSourceScopeRepository.class, PublicationContent.class, RetainedImageServiceImpl.class,
            AppPermissionEvaluator.class, QuestionHandlerFactory.class,
            McqSingleHandler.class, McqMultiHandler.class, TrueFalseHandler.class, FillGapHandler.class, OrderingHandler.class,
            HotspotHandler.class, OpenQuestionHandler.class, MatchingHandler.class, ComplianceHandler.class,
            QuestionContractRegistryImpl.class, QuestionRevisionContractServiceImpl.class, JdbcQuestionContractBindingRepository.class,
            PublishedQuestionContractServiceImpl.class, BaselineQuestionContractConfig.class,
            FixedFormMaterializerImpl.class, FormOptionOrderServiceImpl.class,
            JdbcFixedFormRepository.class, JdbcFormOptionOrderRepository.class,
            ResponseAcceptanceServiceImpl.class, JdbcAcceptedResponseRepository.class,
            ResponseBatchAcceptanceServiceImpl.class, JdbcResponseBatchResultRepository.class,
            AttemptSubmissionServiceImpl.class, AttemptTerminalSubmissionImpl.class, AcceptedSubmissionResponseFinalizer.class,
            JdbcAnswerDraftRepository.class, JdbcDraftCommandResultRepository.class, AnswerDraftStoreImpl.class,
            DraftCommandServiceImpl.class, JdbcAttemptSubmissionRepository.class,
            AttemptReadFactsServiceImpl.class, AttemptDeliveryServiceImpl.class, AttemptAccessServiceImpl.class, JdbcAttemptAccessRepository.class, JdbcUngradedActivityRepository.class,
            UngradedActivityServiceImpl.class, UngradedParticipantServiceImpl.class, ParticipantAttemptViewServiceImpl.class,
            InitialParticipantViewMediaReader.class, JdbcAttemptViewRouteRepository.class, OpenQuestionContractConfig.class,
            AttemptStartServiceImpl.class, uk.gegc.quizmaker.features.attempt.application.impl.AttemptTimingServiceImpl.class, uk.gegc.quizmaker.features.attempt.infra.repository.JdbcAttemptTimingRepository.class, AttemptAllowanceServiceImpl.class, JdbcAttemptAllowanceRepository.class, RetakeEligibilityServiceImpl.class, PublicationAttemptEntryReader.class, QuizPracticeSourceServiceImpl.class, JdbcQuizPracticeSourceRepository.class,
            AuthenticatedSubjectResolverImpl.class, AuthenticatedUserLookupImpl.class,
            AttemptPresetServiceImpl.class, AttemptPolicyResolverImpl.class, PolicySnapshotServiceImpl.class,
            JdbcPolicySnapshotRepository.class, QuestionSelectionServiceImpl.class,
            uk.gegc.quizmaker.features.attempt.infra.selection.HmacSelectionSeedSource.class,
            AttemptSubjectServiceImpl.class, JdbcAttemptSubjectRepository.class,
            AttemptLifecycleServiceImpl.class, JdbcLifecycleStateRepository.class,
            ExecutionTraceServiceImpl.class, JdbcExecutionTraceRepository.class,
            CommandReceiptServiceImpl.class, JdbcCommandReceiptRepository.class})
    @TestConfiguration(proxyBeanMethods = false)
    @EnableAspectJAutoProxy
    static class Config {
        @Bean Clock clock() { return new AdjustableClock(); }
        @Bean ParticipantViewDisclosureReader disclosure() {
            return facts -> {
                if (facts.access().lifecycle().state().terminal()) throw new AssertionError("Unexpected graded result read");
                return ParticipantViewDisclosureReader.ContentVisibility.VISIBLE;
            };
        }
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
                    return bean instanceof DataSource ds && !(bean instanceof SubmissionDataSource) ? new SubmissionDataSource(ds) : bean;
                }
            };
        }
    }
    @Autowired AttemptSubmissionService submissions;
    @Autowired UngradedActivityService ungraded;
    @Autowired UngradedParticipantService participant;
    @Autowired ParticipantAttemptViewService views;
    @MockitoSpyBean(name = "openScoringV1") VersionedScoringContract openScoring;
    @Autowired AttemptTerminalSubmission terminal;
    @Autowired SubmissionResponseFinalizer finalizer;
    @Autowired AttemptReadFactsService facts;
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
    static final List<String> TARGET_TABLES = List.of("attempt_answer_draft_cleanup", "attempt_answer_draft", "attempt_draft_command_result", "attempt_ungraded_participation", "attempt_ungraded_activity",
            "attempt_result_created", "attempt_automatic_grade", "attempt_automatic_result",
            "attempt_response_batch_result", "attempt_navigation_result", "attempt_navigation", "attempt_expiry_receipt", "attempt_expiry_work", "attempt_timing", "attempt_start_binding", "attempt_allowance_scope", "attempt_unclassified_publication", "attempt_finalization_intent", "attempt_submission", "attempt_accepted_response", "attempt_trace_event", "attempt_trace_identity", "attempt_trace_stream",
            "attempt_command_receipt", "attempt_participant_subject", "attempt_lifecycle_state", "attempt_form_option",
            "attempt_form_item_option_order", "attempt_form_option_order", "attempt_form_item", "attempt_form_selection", "attempt_form", "attempt_policy_snapshot");
    SubmissionDataSource observer() { return (SubmissionDataSource) source; }
    TransactionTemplate tx;
    String username;
    UUID ownerId, quizId;


    @BeforeEach void setup() {
        ((AdjustableClock)context.getBean(Clock.class)).now=Instant.parse("2026-11-05T12:00:00Z");
        tx = new TransactionTemplate(manager); tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED); observer().reset();
        username = "acceptance-" + UUID.randomUUID().toString().substring(0, 12);
        ownerId = user(username, true);
        grant(ownerId, "ATTEMPT_READ", "ATTEMPT_CREATE");
        quizId = newQuiz();
        authenticate(username);
    }

    @AfterEach void cleanup() {
        observer().reset(); SecurityContextHolder.clearContext();
        tx.executeWithoutResult(s -> {
            TARGET_TABLES.forEach(table -> sql.update("DELETE FROM " + table));
            for (String table : List.of("question_revision_contract_bindings", "quiz_publication_receipts", "quiz_publication_heads",
                    "quiz_revision_images", "quiz_publications", "quiz_revision_items", "question_option_revisions", "question_revisions",
                    "quiz_revisions", "quiz_questions", "question_tags", "question_source_confirmations", "questions", "quizzes",
                    "categories", "user_roles", "users")) sql.update("DELETE FROM " + table);
            sql.update("DELETE rp FROM role_permissions rp JOIN roles r ON r.role_id=rp.role_id WHERE r.role_name LIKE 'acceptance-%'");
            sql.update("DELETE FROM roles WHERE role_name LIKE 'acceptance-%'");
        });
    }



    record Fixture(UUID attempt, List<ParticipantForm.Item> items, long version) { }

    record UngradedFixture(AttemptStartService.Command start, AttemptStartService.UngradedConfiguration policy,
                           AttemptStartService.Result started, List<UUID> items) {
        UUID attempt() { return started.attemptId(); }
    }

    private record UngradedStart(AttemptStartService.Command command, AttemptStartService.UngradedConfiguration policy) { }
    private record AttemptActor(UUID userId, String username, UUID quizId) { }

    @Test void retainedUngradedResponseKeepsExactTextOutOfJdbcTrace() {
        var f = ungradedFixture(ResponseRetention.RETAIN_IMMUTABLE_RESPONSES, 1);
        var marker = "synthetic-private-response-" + UUID.randomUUID();
        var answer = marker + "\n\"Quoted\" café 😀";
        var logger = (Logger) LoggerFactory.getLogger(StatementCreatorUtils.class);
        var originalLevel = logger.getLevel();
        var originalAdditive = logger.isAdditive();
        var captured = new ListAppender<ILoggingEvent>();
        captured.start();
        logger.addAppender(captured);
        logger.setAdditive(false);
        logger.setLevel(Level.TRACE);
        try {
            assertThat(ungraded.accept(ungradedResponse(f, f.items().get(0), 1, "private-answer", answer)).replayed()).isFalse();
        } finally {
            logger.detachAppender(captured);
            logger.setLevel(originalLevel);
            logger.setAdditive(originalAdditive);
            captured.stop();
        }
        assertThat(sql.queryForObject("SELECT normalized_response FROM attempt_ungraded_participation", String.class))
                .isEqualTo(json.createObjectNode().put("answer", answer).toString());
        var messages = captured.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(messages.stream().anyMatch(message -> message.contains("SQL statement parameter value"))).isTrue();
        assertThat(messages.stream().anyMatch(message -> message.contains(marker)))
                .as("JDBC TRACE contains the synthetic participant text").isFalse();
        assertThat(messages).anyMatch(message -> message.contains("[private SQL text]"));
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void repeatableReadGradedAccessDoesNotBlockAnIndependentUngradedStart(boolean ungradedUserSortsFirst) throws Exception {
        var first = new AttemptActor(ownerId, username, quizId);
        String newUser = "ungraded-" + UUID.randomUUID().toString().substring(0, 10);
        ownerId = user(newUser, true);
        grant(ownerId, "ATTEMPT_CREATE", "ATTEMPT_READ");
        var other = new AttemptActor(ownerId, newUser, newQuiz());
        // Canonical UUID strings order their binary MySQL keys by the same bytes.
        boolean firstSortsFirst = first.userId().toString().compareTo(other.userId().toString()) < 0;
        var lower = firstSortsFirst ? first : other;
        var higher = firstSortsFirst ? other : first;
        var gradedActor = ungradedUserSortsFirst ? higher : lower;
        var ungradedActor = ungradedUserSortsFirst ? lower : higher;
        ownerId = gradedActor.userId();
        quizId = gradedActor.quizId();
        authenticate(gradedActor.username());
        var graded = fixture(false, 1, 0);
        ownerId = ungradedActor.userId();
        quizId = ungradedActor.quizId();
        authenticate(ungradedActor.username());
        var next = prepareUngradedStart(ResponseRetention.COMPLETION_ONLY_NO_RESPONSE_RETENTION, 1);
        assertThat(count("attempt_ungraded_activity")).isZero();
        var outer = new TransactionTemplate(manager);
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        var accessHeld = new CountDownLatch(1);
        var releaseAccess = new CountDownLatch(1);
        var writerThread = new AtomicReference<Thread>();
        var writerStatement = new AtomicReference<String>();
        var workers = Executors.newFixedThreadPool(2);
        observer().beforeSql = (statement, connection) -> {
            if (Thread.currentThread() == writerThread.get()) writerStatement.set(statement.strip());
        };
        try {
            var reader = workers.submit(() -> {
                authenticate(gradedActor.username());
                try {
                    outer.executeWithoutResult(status -> {
                        assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
                        assertThat(access.requireAccess(graded.attempt(), AttemptAccessService.Operation.VIEW).attemptId())
                                .isEqualTo(graded.attempt());
                        accessHeld.countDown();
                        try {
                            assertThat(releaseAccess.await(45, TimeUnit.SECONDS)).isTrue();
                        } catch (InterruptedException failure) {
                            Thread.currentThread().interrupt();
                            throw new AssertionError(failure);
                        }
                    });
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            await(accessHeld);
            var writer = workers.submit(() -> {
                writerThread.set(Thread.currentThread());
                authenticate(ungradedActor.username());
                try {
                    return starts.startUngraded(next.command(), next.policy());
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            AttemptStartService.Result started;
            try {
                started = writer.get(20, TimeUnit.SECONDS);
            } catch (TimeoutException blocked) {
                var waits = admin.queryForList("""
                        SELECT held.OBJECT_NAME AS table_name, held.INDEX_NAME AS index_name,
                               held.LOCK_MODE AS held_mode, wanted.LOCK_MODE AS wanted_mode
                        FROM performance_schema.data_lock_waits waits
                        JOIN performance_schema.data_locks held ON held.ENGINE_LOCK_ID=waits.BLOCKING_ENGINE_LOCK_ID
                        JOIN performance_schema.data_locks wanted ON wanted.ENGINE_LOCK_ID=waits.REQUESTING_ENGINE_LOCK_ID
                        WHERE held.OBJECT_SCHEMA=?
                        """, SCHEMA);
                throw new AssertionError("Independent ungraded start did not commit while graded RR access was open"
                        + "; last writer statement=" + writerStatement.get() + "; waits=" + waits, blocked);
            }
            assertThat(reader.isDone()).isFalse();
            assertThat(started.replayed()).isFalse();
            assertThat(count("attempt_ungraded_activity")).isEqualTo(1);
            releaseAccess.countDown();
            reader.get(15, TimeUnit.SECONDS);
        } finally {
            releaseAccess.countDown();
            workers.shutdown();
            assertThat(workers.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
            observer().reset();
        }
    }

    @Test void repeatableReadAccessDistinguishesBothActivityKindsCommittedAfterItsSnapshot() throws Exception {
        var next = prepareUngradedStart(ResponseRetention.COMPLETION_ONLY_NO_RESPONSE_RETENTION, 1);
        var graded = command(next.command().content().quizRevisionId(), AnswerOrder.AUTHORED, "graded-after-snapshot");
        var executor = Executors.newSingleThreadExecutor();
        var outer = new TransactionTemplate(manager);
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        try {
            outer.executeWithoutResult(status -> {
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_lifecycle_state", Integer.class)).isZero();
                var writer = executor.submit(() -> {
                    authenticate(username);
                    try {
                        return List.of(starts.start(graded), starts.startUngraded(next.command(), next.policy()));
                    } finally {
                        SecurityContextHolder.clearContext();
                    }
                });
                List<AttemptStartService.Result> started;
                try {
                    started = writer.get(20, TimeUnit.SECONDS);
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(failure);
                } catch (ExecutionException | TimeoutException failure) {
                    throw new AssertionError("Both starts must commit after the snapshot is established", failure);
                }
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_lifecycle_state", Integer.class)).isZero();
                var gradedId = started.get(0).attemptId();
                var ungradedId = started.get(1).attemptId();
                assertThat(access.requireAccess(gradedId, AttemptAccessService.Operation.VIEW).attemptId()).isEqualTo(gradedId);
                assertThat(access.requireUngradedAnswerAccess(ungradedId).attemptId()).isEqualTo(ungradedId);
                assertThatThrownBy(() -> access.requireAccess(ungradedId, AttemptAccessService.Operation.VIEW))
                        .isInstanceOfSatisfying(AttemptAccessException.class, failure -> assertThat(failure.reason()).isEqualTo(DENIED));
                assertThatThrownBy(() -> access.requireUngradedAnswerAccess(gradedId))
                        .isInstanceOfSatisfying(AttemptAccessException.class, failure -> assertThat(failure.reason()).isEqualTo(DENIED));
                status.setRollbackOnly();
            });
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest @EnumSource(ResponseRetention.class)
    void ungradedOptionalParticipationCompletesAndReplaysWithoutAssessment(ResponseRetention retention) {
        var f = ungradedFixture(retention, 2);
        assertThat(starts.startUngraded(f.start(), f.policy()).attemptId()).isEqualTo(f.attempt());
        assertThat(starts.startUngraded(f.start(), f.policy()).replayed()).isTrue();
        assertThat(count("attempt_start_binding")).isZero();
        assertThatThrownBy(() -> ungraded.complete(ungradedSubmit(f, 1, "early-finish")))
                .isInstanceOfSatisfying(ActivityContractException.class, failure ->
                        assertThat(failure.reason()).isEqualTo(ActivityContractException.Reason.PARTICIPATION_REQUIRED));
        rejectUngraded(() -> ungraded.accept(ungradedResponse(f, UUID.randomUUID(), 1, "wrong-item", "reflection")), "NOT_FOUND");
        rejectUngraded(() -> ungraded.accept(new UngradedActivityService.Response(f.attempt(), f.items().get(0), 1,
                CommandReceipt.Key.from("invalid"), QuestionType.OPEN, json.createObjectNode().put("answer", 9))), "INVALID_INPUT");
        assertThat(count("attempt_command_receipt")).isEqualTo(1);

        var first = ungradedResponse(f, f.items().get(0), 1, "answer", "first private reflection");
        var accepted = ungraded.accept(first);
        var changed = ungradedResponse(f, f.items().get(0), 1, "answer", "revised private reflection");
        boolean retain = retention == ResponseRetention.RETAIN_IMMUTABLE_RESPONSES;
        if (retain) {
            rejectUngraded(() -> restartedUngraded().accept(changed), "CONFLICT");
            assertThat(sql.queryForObject("SELECT normalized_response FROM attempt_ungraded_participation", String.class))
                    .isEqualTo("{\"answer\":\"first private reflection\"}");
        } else {
            assertThat(restartedUngraded().accept(changed).participationId()).isEqualTo(accepted.participationId());
            assertThat(sql.queryForObject("SELECT normalized_response FROM attempt_ungraded_participation", String.class)).isNull();
            var metadataOnly = json.createObjectNode().put("activity", "UNGRADED");
            assertThat(sql.queryForObject("SELECT input_hash FROM attempt_command_receipt WHERE operation='SUBMIT_ANSWER'", String.class))
                    .isEqualTo(CanonicalCommandInput.fingerprint(1, metadataOnly).digest());
            assertThat(targetSnapshot().toString()).doesNotContain("private reflection");
        }
        rejectUngraded(() -> ungraded.accept(ungradedResponse(f, f.items().get(1), 1, "answer", "another item")), "CONFLICT");
        rejectUngraded(() -> ungraded.accept(ungradedResponse(f, f.items().get(0), 2, "new-key", "same item")), "CONFLICT");
        rejectUngraded(() -> ungraded.accept(ungradedResponse(f, f.items().get(1), 1, "stale", "another item")), "STALE");
        assertThat(count("attempt_ungraded_participation")).isEqualTo(1);

        var command = ungradedSubmit(f, accepted.stateVersion(), "finish");
        var completed = ungraded.complete(command);
        assertThat(completed.replayed()).isFalse();
        assertThat(completed.outcome().completedAt()).isEqualTo(context.getBean(Clock.class).instant());
        assertThat(restartedUngraded().complete(command)).isEqualTo(
                new UngradedActivityService.Completion(f.attempt(), completed.outcome(), completed.stateVersion(), true));
        assertThat(restartedUngraded().accept(first).participationId()).isEqualTo(accepted.participationId());
        rejectUngraded(() -> ungraded.accept(ungradedResponse(f, f.items().get(1), completed.stateVersion(),
                "post-terminal-response", "too late")), "INACTIVE");
        assertNoUngradedAssessment();
        verify(openScoring, never()).score(any(), any());
        assertThat(count("attempt_accepted_response")).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_trace_event WHERE event_type='ATTEMPT_SUBMITTED'", Long.class))
                .isEqualTo(1);

        String stranger = "stranger-" + UUID.randomUUID().toString().substring(0, 8);
        grant(user(stranger, false), "ATTEMPT_CREATE", "ATTEMPT_READ");
        authenticate(stranger);
        rejectUngraded(() -> ungraded.accept(first), "NOT_FOUND");
        rejectUngraded(() -> ungraded.complete(command), "NOT_FOUND");
        authenticate(username);
        revoke(ownerId, "ATTEMPT_CREATE");
        rejectUngraded(() -> ungraded.complete(command), "NOT_FOUND");
        SecurityContextHolder.clearContext();
        rejectUngraded(() -> ungraded.complete(command), "UNAUTHENTICATED");
    }

    @Test void ungradedAndGradedCommandsCannotConsumeEachOthersAttemptsOrStartReceipts() {
        var f = ungradedFixture(ResponseRetention.COMPLETION_ONLY_NO_RESPONSE_RETENTION, 1);
        rejectUngraded(() -> responses.accept(new ResponseAcceptanceService.Command(f.attempt(), f.items().get(0), 1,
                CommandReceipt.Key.from("graded-answer"), QuestionType.OPEN, json.createObjectNode().put("answer", "reflection"))), "NOT_FOUND");
        reject(submissions, new AttemptSubmissionService.Command(f.attempt(), 1, true, CommandReceipt.Key.from("graded-submit")), "NOT_FOUND");
        assertThatThrownBy(() -> starts.start(f.start())).isInstanceOfSatisfying(
                uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.class,
                failure -> assertThat(failure.reason().name()).isEqualTo("CONFLICT"));
        assertThatThrownBy(() -> starts.startUngraded(f.start(),
                new AttemptStartService.UngradedConfiguration(f.policy().retention(), f.policy().requiredSourceItems(), new StartFacts(false))))
                .isInstanceOfSatisfying(uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.class,
                        failure -> assertThat(failure.reason().name()).isEqualTo("UNSUPPORTED_CAPABILITY"));
        assertNoUngradedAssessment();
        var graded = starts.start(command(f.started().quizRevisionId(), AnswerOrder.AUTHORED, "graded-start"));
        rejectUngraded(() -> ungraded.complete(new UngradedActivityService.Submit(graded.attemptId(), 1,
                CommandReceipt.Key.from("wrong-kind"))), "NOT_FOUND");
        var item = delivery.read(graded.attemptId()).form().items().get(0);
        var response = responses.accept(new ResponseAcceptanceService.Command(graded.attemptId(), item.id(), 1,
                CommandReceipt.Key.from("real-graded-answer"), QuestionType.OPEN, json.createObjectNode().put("answer", "reflection")));
        var result = submissions.submit(new AttemptSubmissionService.Command(graded.attemptId(), response.stateVersion(),
                true, CommandReceipt.Key.from("real-graded-submit")));
        assertThat(count("attempt_submission")).isEqualTo(1);
        assertThat(count("attempt_finalization_intent")).isEqualTo(1);
        context.getBean(uk.gegc.quizmaker.features.result.application.AutomaticResultService.class)
                .finalizeSubmission(result.submissionId());
        assertThat(count("attempt_automatic_result")).isEqualTo(1);
        verify(openScoring).score(any(), any());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void ungradedCompletionReconcilesUnknownCommitOutcome(boolean committed) {
        var f = ungradedFixture(ResponseRetention.COMPLETION_ONLY_NO_RESPONSE_RETENTION, 1);
        ungraded.accept(ungradedResponse(f, f.items().get(0), 1, "answer", "reflection"));
        var request = ungradedSubmit(f, 2, "finish");
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.startsWith("UPDATE attempt_command_receipt") && reached.compareAndSet(false, true)) {
                if (committed) observer().failAfterCommit.set(true);
                else observer().failBeforeCommit.set(true);
            }
        };
        try { rejectUngraded(() -> ungraded.complete(request), "UNKNOWN_OUTCOME"); }
        finally { observer().reset(); }
        assertThat(reached).isTrue();
        assertThat(count("attempt_command_receipt")).isEqualTo(committed ? 3 : 2);
        assertThat(restartedUngraded().complete(request).replayed()).isEqualTo(committed);
        assertThat(count("attempt_command_receipt")).isEqualTo(3);
        assertNoUngradedAssessment();
    }

    @Test void reachedUngradedWritesRollBackWithTheirReceiptsAndAllowRetry() {
        var f = ungradedFixture(ResponseRetention.RETAIN_IMMUTABLE_RESPONSES, 1);
        var response = ungradedResponse(f, f.items().get(0), 1, "answer", "rollback response");
        var before = targetSnapshot();
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.startsWith("INSERT INTO attempt_ungraded_participation") && reached.compareAndSet(false, true))
                throw new SQLException("private-participation-buffer", "HY000");
        };
        try (var logs = new TransactionLogs()) {
            rejectUngraded(() -> ungraded.accept(response), "UNAVAILABLE");
            assertThat(logs.rendered()).doesNotContain("private-participation-buffer", "rollback response");
        } finally { observer().reset(); }
        assertThat(reached).isTrue();
        assertThat(targetSnapshot()).isEqualTo(before);
        tx.executeWithoutResult(status -> {
            assertThat(ungraded.accept(response).stateVersion()).isEqualTo(2);
            status.setRollbackOnly();
        });
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(restartedUngraded().accept(response).replayed()).isFalse();
        var command = ungradedSubmit(f, 2, "submit-with-fault");
        before = targetSnapshot();
        reached.set(false);
        observer().afterSql = (statement, connection) -> {
            if (statement.startsWith("UPDATE attempt_command_receipt") && reached.compareAndSet(false, true))
                throw new SQLException("private-completion-buffer", "HY000");
        };
        try { rejectUngraded(() -> ungraded.complete(command), "UNAVAILABLE"); }
        finally { observer().reset(); }
        assertThat(reached).isTrue();
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(restartedUngraded().complete(command).replayed()).isFalse();
        assertNoUngradedAssessment();
    }

    @ParameterizedTest @CsvSource({"true,false", "false,false", "true,true", "false,true"})
    void simultaneousUngradedCompletionSharesOneTerminalTransition(boolean identical, boolean participantBoundary) throws Exception {
        var f = ungradedFixture(ResponseRetention.COMPLETION_ONLY_NO_RESPONSE_RETENTION, 1);
        ungraded.accept(ungradedResponse(f, f.items().get(0), 1, "answer", "reflection"));
        var one = ungradedSubmit(f, 2, "finish");
        var two = ungradedSubmit(f, 2, identical ? "finish" : "another-finish");
        var held = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var waiting = new CountDownLatch(1);
        var holder = new AtomicInteger(-1);
        var workers = Executors.newFixedThreadPool(2);
        observer().beforeSql = (statement, connection) -> {
            if (statement.startsWith("SELECT * FROM attempt_lifecycle_state") && statement.contains("FOR UPDATE")
                    && holder.get() != -1 && holder.get() != connection) waiting.countDown();
        };
        observer().afterSql = (statement, connection) -> {
            if (statement.startsWith("SELECT * FROM attempt_lifecycle_state") && statement.contains("FOR UPDATE")
                    && holder.compareAndSet(-1, connection)) {
                held.countDown();
                await(release);
            }
        };
        try {
            var first = workers.submit(() -> raceUngraded(one, participantBoundary));
            await(held);
            var second = workers.submit(() -> raceUngraded(two, participantBoundary));
            await(waiting);
            release.countDown();
            assertThat(first.get(20, TimeUnit.SECONDS)).isEqualTo(false);
            if (identical) {
                assertThat(second.get(20, TimeUnit.SECONDS)).isEqualTo(true);
            } else {
                assertThat(second.get(20, TimeUnit.SECONDS)).isEqualTo(ResponseAcceptanceException.Reason.STALE.name());
            }
            assertThat(count("attempt_command_receipt")).isEqualTo(3);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_trace_event WHERE event_type='ATTEMPT_SUBMITTED'", Long.class))
                    .isEqualTo(1);
            assertNoUngradedAssessment();
        } finally {
            release.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
            observer().reset();
        }
    }

    private MockMvc participantHttp(boolean enabled) {
        return participantHttp(enabled, views);
    }

    private MockMvc participantHttp(boolean enabled, ParticipantAttemptViewService viewReader) {
        var branch = enabled ? Optional.of(participant) : Optional.<UngradedParticipantService>empty();
        var converter = new MappingJackson2HttpMessageConverter();
        converter.getObjectMapper().disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        var converters = new ArrayList<HttpMessageConverter<?>>(List.of(converter));
        new ResponseAcceptanceJsonConfig().extendMessageConverters(converters);
        new AttemptSubmissionJsonConfig().extendMessageConverters(converters);
        return MockMvcBuilders.standaloneSetup(new ParticipantAttemptViewController(viewReader, branch),
                        new ResponseAcceptanceController(responses, json, branch, validator, java.util.Optional.empty()),
                        new AttemptSubmissionController(submissions, branch, validator, java.util.Optional.empty(), false))
                .setControllerAdvice(new ParticipantAttemptViewErrorHandler(), new ResponseAcceptanceErrorHandler(),
                        new AttemptSubmissionErrorHandler())
                .setMessageConverters(converters.toArray(HttpMessageConverter[]::new)).build();
    }

    private MockMvc assessedParticipantHttp() {
        var unreleased = new InitialParticipantViewDisclosureReader(org.mockito.Mockito.mock(
                uk.gegc.quizmaker.features.result.application.ParticipantResultService.class));
        var reader = new ParticipantAttemptViewServiceImpl(context.getBean(AuthenticatedSubjectResolver.class),
                context.getBean(uk.gegc.quizmaker.features.attempt.domain.repository.AttemptViewRouteRepository.class),
                facts, unreleased, context.getBean(ParticipantViewMediaReader.class), manager, metrics, expiryClock(),
                false, false, context.getBean(PracticeLanguageProjection.class), null,
                context.getBean(AttemptSubmissionRepository.class));
        return participantHttp(true, reader);
    }

    private JsonNode http(MockMvc mvc, RequestBuilder request, int expectedStatus) throws Exception {
        var result = mvc.perform(request).andExpect(status().is(expectedStatus)).andReturn().getResponse();
        assertThat(result.getHeader("Cache-Control")).isEqualTo("no-store");
        return json.readTree(result.getContentAsString());
    }

    private RequestBuilder postCommand(String path, String key, JsonNode body) {
        return post(path).header("Idempotency-Key", key).contentType("application/json").content(body.toString());
    }

    @ParameterizedTest @EnumSource(ResponseRetention.class)
    void participantHttpReadsRespondsAndCompletesAnUngradedForm(ResponseRetention retention) throws Exception {
        var f = ungradedFixture(retention, 2);
        var mvc = participantHttp(true);
        String path = "/api/v2/attempts/" + f.attempt();
        var start = http(mvc, get(path), 200);
        assertThat(start.path("activityKind").asText()).isEqualTo("UNGRADED");
        assertThat(start.path("allowedActions")).isEqualTo(json.valueToTree(List.of("VIEW_ATTEMPT", "SUBMIT_ANSWER")));
        assertThat(start.at("/items/0/question/id").asText()).isEqualTo(f.items().get(0).toString());
        assertThat(start.at("/items/0/required").asBoolean()).isTrue();
        assertThat(start.at("/items/1/required").asBoolean(true)).isFalse();
        var answer = json.createObjectNode().put("expectedStateVersion", 1).put("formItemId", f.items().get(0).toString());
        answer.putObject("response").put("type", "OPEN").put("answer", "private reflection");
        var finish = json.createObjectNode().put("expectedStateVersion", 1).put("completionConfirmed", true);
        var before = targetSnapshot();
        var disabled = participantHttp(false);
        http(disabled, get(path), 404);
        http(disabled, postCommand(path + "/responses", "answer", answer), 404);
        http(disabled, postCommand(path + "/submit", "finish", finish), 404);
        http(mvc, get(path).param("includeCorrectAnswers", "true"), 404);
        http(mvc, get(path + "/answer-key"), 404);
        http(mvc, get(path + "/review").param("includeCorrectAnswers", "true"), 404);
        var incomplete = http(mvc, postCommand(path + "/submit", "finish", finish), 422);
        assertThat(incomplete.path("code").asText()).isEqualTo("SUBMISSION_INCOMPLETE");
        assertThat(incomplete.path("missingFormItemIds")).isEqualTo(json.valueToTree(List.of(f.items().get(0))));
        assertThat(targetSnapshot()).isEqualTo(before);

        var accepted = http(mvc, postCommand(path + "/responses", "answer", answer), 200);
        assertThat(accepted.path("participationId").asText()).isNotBlank();
        assertThat(accepted.path("replayed").asBoolean(true)).isFalse();
        var exact = http(mvc, postCommand(path + "/responses", "answer", answer), 200);
        assertThat(exact.path("participationId")).isEqualTo(accepted.path("participationId"));
        assertThat(exact.path("replayed").asBoolean()).isTrue();
        var revised = answer.deepCopy();
        revised.withObject("/response").put("answer", "different private reflection");
        boolean retains = retention == ResponseRetention.RETAIN_IMMUTABLE_RESPONSES;
        var changed = http(mvc, postCommand(path + "/responses", "answer", revised), retains ? 409 : 200);
        if (!retains) assertThat(changed.path("participationId")).isEqualTo(accepted.path("participationId"));
        var progress = http(mvc, get(path), 200);
        assertThat(progress.at("/items/0/participated").asBoolean()).isTrue();
        assertThat(progress.at("/items/1/participated").asBoolean(true)).isFalse();
        assertThat(progress.path("allowedActions").toString()).contains("SUBMIT_ATTEMPT");
        finish.put("expectedStateVersion", 2).put("completionConfirmed", false);
        var unconfirmed = http(mvc, postCommand(path + "/submit", "finish", finish), 422);
        assertThat(unconfirmed.path("code").asText()).isEqualTo("SUBMISSION_CONFIRMATION_REQUIRED");
        assertThat(unconfirmed.path("missingFormItemIds")).isEmpty();
        finish.put("completionConfirmed", true);
        var done = http(mvc, postCommand(path + "/submit", "finish", finish), 200);
        var replay = http(mvc, postCommand(path + "/submit", "finish", finish), 200);
        assertThat(done.path("activityKind").asText()).isEqualTo("UNGRADED");
        assertThat(done.size()).isEqualTo(5);
        assertThat(replay.path("completedAt")).isEqualTo(done.path("completedAt"));
        assertThat(replay.path("replayed").asBoolean()).isTrue();
        var terminal = http(mvc, get(path), 200);
        assertThat(terminal.path("completedAt").asText()).isNotBlank().isEqualTo(done.path("completedAt").asText());
        assertThat(terminal.path("state").asText()).isEqualTo("COMPLETED");
        assertThat(terminal.has("items")).isFalse();
        assertThat(terminal.path("allowedActions")).isEqualTo(json.valueToTree(List.of("VIEW_ATTEMPT")));
        for (var data : List.of(start, progress, accepted, done, terminal))
            assertThat(data.toString()).doesNotContain("score", "correct", "pass", "result", "grading", "private reflection");
        assertNoUngradedAssessment();
        verify(openScoring, never()).score(any(), any());
        revoke(ownerId, "ATTEMPT_CREATE");
        http(mvc, postCommand(path + "/submit", "finish", finish), 404);
        http(mvc, postCommand(path + "/responses", "answer", answer), 404);
        http(mvc, get(path), 200);
        revoke(ownerId, "ATTEMPT_READ");
        http(mvc, get(path), 404);
    }

    @ParameterizedTest @ValueSource(strings = {" {}", " {\"unfinished\":"})
    void participantHttpRejectsTrailingJsonBeforeReservingTheKey(String tail) throws Exception {
        var f = ungradedFixture(ResponseRetention.COMPLETION_ONLY_NO_RESPONSE_RETENTION, 1);
        var mvc = participantHttp(true);
        String path = "/api/v2/attempts/" + f.attempt() + "/responses";
        String key = UUID.randomUUID().toString();
        var body = json.createObjectNode().put("expectedStateVersion", 1).put("formItemId", f.items().get(0).toString());
        body.putObject("response").put("type", "OPEN").put("answer", "test reflection");
        var before = targetSnapshot();
        var problem = http(mvc, post(path).header("Idempotency-Key", key).contentType("application/json")
                .content(body.toString() + tail), 400);
        assertThat(problem.path("code").asText()).isEqualTo("INVALID_RESPONSE_REQUEST");
        assertThat(targetSnapshot()).isEqualTo(before);
        var accepted = http(mvc, postCommand(path, key, body), 200);
        assertThat(accepted.required("stateVersion").asLong()).isEqualTo(2);
        assertThat(accepted.required("replayed").asBoolean(true)).isFalse();
    }

    @ParameterizedTest @EnumSource(ResponseRetention.class)
    void ungradedHttpAssociatesAnInvalidOptionWithoutStoringItOrLoggingTheFormItem(ResponseRetention retention) throws Exception {
        var f = ungradedFixture(retention, 1, QuestionType.MCQ_SINGLE);
        var mvc = participantHttp(true);
        var path = "/api/v2/attempts/" + f.attempt();
        var item = http(mvc, get(path), 200).at("/items/0/question");
        var itemId = item.required("id").asText();
        var field = item.at("/accessibility/responseField").asText();
        assertThat(field).isEqualTo("SELECTED_OPTION_ID");
        var answer = json.createObjectNode().put("expectedStateVersion", 1).put("formItemId", itemId);
        var invalidOption = UUID.randomUUID().toString();
        var response = answer.putObject("response").put("type", "MCQ_SINGLE").put("selectedOptionId", invalidOption);
        var before = targetSnapshot();
        var attached = metrics.counter("quizmaker.attempt.ungraded", "version", "1", "operation", "response",
                "outcome", "invalid_input_with_field");
        double initial = attached.count();
        try (var logs = new TransactionLogs("org.springframework.web")) {
            var problem = http(mvc, postCommand(path + "/responses", "answer", answer), 422);
            assertThat(problem.path("code").asText()).isEqualTo("RESPONSE_INVALID_INPUT");
            var association = problem.required("invalidField");
            assertThat(association).isEqualTo(json.createObjectNode().put("formItemId", itemId).put("field", field));
            assertThat(problem.toString()).doesNotContain(invalidOption);
            assertThat(logs.rendered()).contains("Writing", "InvalidParticipantResponseField")
                    .doesNotContain(association.required("formItemId").asText(), invalidOption);
        }
        assertThat(attached.count()).isEqualTo(initial + 1);
        assertThat(targetSnapshot()).isEqualTo(before);
        response.put("selectedOptionId", item.at("/content/options/0/id").asText());
        assertThat(http(mvc, postCommand(path + "/responses", "answer", answer), 200).path("replayed").asBoolean()).isFalse();
    }

    @Test void gradedHttpAssociatesDuplicateGapsOnlyForTheCurrentAnswerableQuestion() throws Exception {
        var f = fixture(false, 2, 0, new TimingPolicy(TimingMode.NONE), true, QuestionType.FILL_GAP);
        var mvc = participantHttp(true);
        var path = "/api/v2/attempts/" + f.attempt();
        var visible = http(mvc, get(path), 200).path("items");
        assertThat(visible).hasSize(1);
        var item = visible.get(0);
        var itemId = item.required("id").asText();
        assertThat(item.at("/accessibility/responseField").asText()).isEqualTo("ANSWERS");
        int gap = item.at("/content/gaps/0/id").intValue();
        var other = "gap-other-" + UUID.randomUUID().toString().substring(0, 8);
        grant(user(other, false), "ATTEMPT_CREATE");
        var answer = json.createObjectNode().put("expectedStateVersion", f.version()).put("formItemId", itemId);
        var payload = duplicateGapAnswer(gap);
        answer.set("response", payload);
        var attached = metrics.timer("quizmaker.attempt.response", "version", "1", "outcome", "invalid_input_with_field");
        var unbound = metrics.timer("quizmaker.attempt.response", "version", "1", "outcome", "invalid_input");
        long attachedBefore = attached.count(), unboundBefore = unbound.count();
        var before = targetSnapshot();
        observer().selects.clear();
        var problem = http(mvc, postCommand(path + "/responses", "answer", answer), 422);
        assertThat(problem.path("code").asText()).isEqualTo("RESPONSE_INVALID_INPUT");
        assertThat(problem.path("invalidField")).isEqualTo(json.createObjectNode()
                .put("formItemId", itemId).put("field", "ANSWERS"));
        assertThat(observer().selects.stream().filter(query -> query.contains("FROM question_option_revisions o")))
                .singleElement().satisfies(query -> assertThat(query).contains(" IN "));
        assertThat(targetSnapshot()).isEqualTo(before);

        authenticate(other);
        var foreign = http(mvc, postCommand(path + "/responses", "answer", answer), 422);
        authenticate(username);
        answer.put("formItemId", f.items().get(1).id().toString());
        var hidden = http(mvc, postCommand(path + "/responses", "answer", answer), 422);
        for (var denied : List.of(foreign, hidden)) {
            assertThat(denied.path("code").asText()).isEqualTo("RESPONSE_INVALID_INPUT");
            assertThat(denied.has("invalidField")).isFalse();
        }
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(attached.count()).isEqualTo(attachedBefore + 1);
        assertThat(unbound.count()).isEqualTo(unboundBefore + 2);

        answer.put("formItemId", itemId);
        var failedLookup = metrics.timer("quizmaker.attempt.response", "version", "1",
                "outcome", "invalid_input_field_lookup_failed");
        assertThat(failedLookup.count()).isZero(); // The foreign and hidden cases were not lookup failures.
        var faultReached = new AtomicBoolean();
        observer().beforeSql = (statement, connection) -> {
            if (statement.contains("SELECT 1 FROM attempt_accepted_response") && faultReached.compareAndSet(false, true))
                throw new SQLException("private-field-lookup", "08006");
        };
        try {
            var unavailable = http(mvc, postCommand(path + "/responses", "answer", answer), 422);
            assertThat(unavailable.path("code").asText()).isEqualTo("RESPONSE_INVALID_INPUT");
            assertThat(unavailable.has("invalidField")).isFalse();
            assertThat(unavailable.toString()).doesNotContain("private-field-lookup", itemId);
        } finally {
            observer().reset();
        }
        assertThat(faultReached).isTrue();
        assertThat(failedLookup.count()).isOne();
        assertThat(unbound.count()).isEqualTo(unboundBefore + 2);
        assertThat(targetSnapshot()).isEqualTo(before);

        ((com.fasterxml.jackson.databind.node.ArrayNode) payload.path("answers")).remove(1);
        assertThat(http(mvc, postCommand(path + "/responses", "answer", answer), 200).path("replayed").asBoolean()).isFalse();
    }

    @Test void caughtDuplicateGapFailureRollsBackEarlierWritesOfOuterReadCommittedCaller() {
        var f = fixture(false, 1, 0, new TimingPolicy(TimingMode.NONE), false, QuestionType.FILL_GAP);
        var item = f.items().get(0);
        var gap = ((uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent.FillGap) item.content()).gaps().get(0).id();
        var command = new ResponseAcceptanceService.Command(f.attempt(), item.id(), f.version(),
                CommandReceipt.Key.from("duplicate-gap"), QuestionType.FILL_GAP, duplicateGapAnswer(gap));
        var before = targetSnapshot();
        var markerId = new AtomicReference<UUID>();
        var caller = new TransactionTemplate(manager);
        caller.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        var commitFailure = catchThrowable(() -> caller.executeWithoutResult(status -> {
            var marker = new Category();
            marker.setName("rollback-probe-" + UUID.randomUUID());
            markerId.set(categories.saveAndFlush(marker).getId());
            assertThat(categories.findById(markerId.get())).isPresent();
            assertThatThrownBy(() -> responses.accept(command)).isInstanceOfSatisfying(
                    uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException.class, invalid -> {
                        assertThat(invalid.reason().name()).isEqualTo("INVALID_INPUT");
                        assertThat(invalid.invalidField().formItemId()).isEqualTo(item.id());
                        assertThat(invalid.invalidField().field().name()).isEqualTo("ANSWERS");
                    });
        }));
        assertThat(markerId.get()).isNotNull();
        assertThat(categories.findById(markerId.get())).isEmpty();
        assertThat(commitFailure).isInstanceOf(org.springframework.transaction.UnexpectedRollbackException.class);
        assertThat(targetSnapshot()).isEqualTo(before);
    }

    private ObjectNode duplicateGapAnswer(int gap) {
        var answer = json.createObjectNode().put("type", "FILL_GAP");
        var entries = answer.putArray("answers");
        entries.addObject().put("gapId", gap).put("answer", "Paris");
        entries.addObject().put("gapId", gap).put("answer", "Rome");
        return answer;
    }

    @Test void participantHttpTraceOmitsChoicesCommandKeysAndParticipationMetadata() throws Exception {
        var f = ungradedFixture(ResponseRetention.COMPLETION_ONLY_NO_RESPONSE_RETENTION, 2);
        var mvc = participantHttp(true);
        String path = "/api/v2/attempts/" + f.attempt();
        String answerKey = UUID.randomUUID().toString(), submitKey = UUID.randomUUID().toString();
        String optionId = UUID.randomUUID().toString(), text = "reflection-" + UUID.randomUUID();
        var answer = json.createObjectNode().put("expectedStateVersion", 1).put("formItemId", f.items().get(0).toString());
        var choices = answer.putObject("response").put("type", "MCQ_MULTI").putArray("selectedOptionIds");
        for (int i = 0; i < 101; i++) choices.add(optionId);
        try (var logs = new TransactionLogs("org.springframework.web")) {
            http(mvc, postCommand(path + "/responses", answerKey, answer), 400);
            answer.putObject("response").put("type", "OPEN").put("answer", text);
            var ack = http(mvc, postCommand(path + "/responses", answerKey, answer), 200);
            var view = http(mvc, get(path), 200);
            var submit = json.createObjectNode().put("expectedStateVersion", 2).put("completionConfirmed", true);
            var done = http(mvc, postCommand(path + "/submit", submitKey, submit), 200);
            String rendered = logs.rendered();
            assertThat(rendered).contains("Arguments:", "Writing");
            assertThat(view.at("/items/0/participated").asBoolean()).isTrue();
            assertThat(view.at("/items/1/participated").asBoolean(true)).isFalse();
            for (String value : List.of(answerKey, submitKey, optionId, text, ack.required("participationId").asText(),
                    view.required("formId").asText(), f.items().get(0).toString(), done.required("completedAt").asText(),
                    "participated=true", "participated=false", "\"participated\"")) {
                assertThat(rendered.contains(value)).as("participant data in MVC TRACE").isFalse();
            }
        }
    }

    @Test void participantHttpPermissionReadScrubsDriverDiagnosticsInsideTheRepository() throws Exception {
        var f = ungradedFixture(ResponseRetention.COMPLETION_ONLY_NO_RESPONSE_RETENTION, 1);
        var mvc = participantHttp(true);
        String marker = "permission-fault-" + UUID.randomUUID();
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("SELECT p.permission_name FROM user_roles") && reached.compareAndSet(false, true)) {
                var failure = new SQLException(marker, "HY000", new IllegalStateException(marker + "-cause"));
                failure.addSuppressed(new IllegalArgumentException(marker + "-suppressed"));
                throw failure;
            }
        };
        String path = "/api/v2/attempts/" + f.attempt();
        try (var logs = new TransactionLogs()) {
            var problem = http(mvc, get(path), 503);
            assertThat(reached).isTrue();
            assertThat(problem.path("detail").asText()).isEqualTo("Attempt delivery is temporarily unavailable");
            assertThat(logs.rendered()).contains("JdbcQuizPracticeSourceRepository.lockPermissions").doesNotContain(marker);
        } finally { observer().reset(); }
        assertThat(http(mvc, get(path), 200).required("stateVersion").asLong()).isOne();
    }

    @Test void participantViewTranslatesCollaboratorFailureBeforeTransactionRollbackLogging() {
        var f = ungradedFixture(ResponseRetention.COMPLETION_ONLY_NO_RESPONSE_RETENTION, 1);
        String marker = "view-read-" + UUID.randomUUID();
        ParticipantViewMediaReader unavailable = (attempt, revision, refs) -> {
            var failure = new org.springframework.dao.DataAccessResourceFailureException(marker,
                    new IllegalStateException(marker + "-cause"));
            failure.addSuppressed(new IllegalStateException(marker + "-suppressed"));
            throw failure;
        };
        var service = new UngradedParticipantServiceImpl(manager, context.getBean(AuthenticatedSubjectResolver.class),
                context.getBean(UngradedActivityRepository.class), facts, ungraded, unavailable, metrics, true, true);
        try (var logs = new TransactionLogs()) {
            assertThatThrownBy(() -> service.read(f.attempt(), false))
                    .isInstanceOfSatisfying(uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.class, e -> {
                        assertThat(e.reason().name()).isEqualTo("UNAVAILABLE");
                        assertThat(e.getCause()).isNull();
                        assertThat(e.getSuppressed()).isEmpty();
                    });
            assertThat(logs.rendered()).contains("Initiating transaction rollback").doesNotContain(marker);
        }
    }

    @Test void participantHttpAcknowledgesGradedSubmissionAndReplaysItsOriginalState() throws Exception {
        var f = fixture(false, 1, 0);
        var mvc = assessedParticipantHttp();
        String path = "/api/v2/attempts/" + f.attempt();
        var view = http(mvc, get(path), 200);
        assertThat(view.path("representation").asText()).isEqualTo("POLICY_DRIVEN");
        assertThat(view.has("activityKind")).isFalse();
        var answer = json.createObjectNode().put("expectedStateVersion", f.version())
                .put("formItemId", f.items().get(0).id().toString());
        answer.putObject("response").put("type", "TRUE_FALSE").put("answer", false);
        var accepted = http(mvc, postCommand(path + "/responses", "graded-answer", answer), 200);
        assertThat(accepted.path("acceptedResponseId").asText()).isNotBlank();
        assertThat(accepted.has("participationId")).isFalse();
        var finish = json.createObjectNode().put("expectedStateVersion", accepted.path("stateVersion").longValue()).put("completionConfirmed", true);
        observer().reset();
        var done = http(mvc, postCommand(path + "/submit", "graded-submit", finish), 200);
        assertThat(observer().selects).noneMatch(AttemptSubmissionMySqlIntegrationTest::submissionReceiptLookup);
        assertThat(done.path("submissionId").asText()).isNotBlank();
        assertThat(done.path("replayed").asBoolean(true)).isFalse();
        assertThat(done.path("execution").asText()).isEqualTo("SUBMITTED");
        assertThat(done.path("answerCollection").asText()).isEqualTo("COMPLETE");
        assertThat(done.path("allowedActions")).isEqualTo(json.createArrayNode().add("VIEW_ATTEMPT"));
        var terminal = http(mvc, get(path), 200);
        assertThat(terminal.has("result")).isFalse();
        for (String field : List.of("attemptId", "stateVersion", "execution", "answerCollection", "allowedActions")) {
            assertThat(done.path(field)).as(field).isEqualTo(terminal.path(field));
        }
        assertThat(done.size()).isEqualTo(7);
        assertThat(count("attempt_finalization_intent")).isOne();
        assertThat(count("attempt_ungraded_participation")).isZero();
        var committed = targetSnapshot();
        var replay = ((ObjectNode) done).deepCopy().put("replayed", true);
        observer().reset();
        assertThat(http(mvc, postCommand(path + "/submit", "graded-submit", finish), 200)).isEqualTo(replay);
        assertThat(observer().selects.stream().filter(AttemptSubmissionMySqlIntegrationTest::submissionReceiptLookup))
                .singleElement().satisfies(statement -> assertThat(statement).doesNotContain("FOR SHARE", "FOR UPDATE"));
        var changed = finish.deepCopy().put("completionConfirmed", false);
        var conflict = http(mvc, postCommand(path + "/submit", "graded-submit", changed), 409);
        assertThat(conflict.path("code").asText()).isEqualTo("SUBMISSION_CONFLICT");
        assertThat(conflict.has("execution")).isFalse();

        revoke(ownerId, "ATTEMPT_READ");
        http(mvc, get(path), 404);
        assertThat(http(mvc, postCommand(path + "/submit", "graded-submit", finish), 200)).isEqualTo(replay);
        revoke(ownerId, "ATTEMPT_CREATE");
        var denied = http(mvc, postCommand(path + "/submit", "graded-submit", finish), 404);
        assertThat(denied.path("code").asText()).isEqualTo("SUBMISSION_NOT_FOUND");
        assertThat(denied.has("allowedActions")).isFalse();
        assertThat(targetSnapshot()).isEqualTo(committed);
    }

    private enum SubmissionReceiptMismatch { EARLIER_VERSION, MISSING_SUBMISSION }

    @ParameterizedTest @EnumSource(SubmissionReceiptMismatch.class)
    void participantHttpRejectsSubmissionReplayWithInconsistentSavedEvidence(SubmissionReceiptMismatch mismatch) throws Exception {
        var fixture = fixture(false, 2, 1);
        var mvc = assessedParticipantHttp();
        String path = "/api/v2/attempts/" + fixture.attempt();
        var active = http(mvc, get(path), 200);
        assertThat(active.path("execution").asText()).isEqualTo("IN_PROGRESS");
        long activeVersion = active.path("stateVersion").longValue();
        var body = json.createObjectNode().put("expectedStateVersion", activeVersion).put("completionConfirmed", true);
        String key = "inconsistent-graded-receipt";
        var submitted = http(mvc, postCommand(path + "/submit", key, body), 200);
        assertThat(submitted.path("execution").asText()).isEqualTo("SUBMITTED");
        assertThat(submitted.path("stateVersion").longValue()).isEqualTo(activeVersion + 1);
        var replay = ((ObjectNode) submitted).deepCopy().put("replayed", true);
        assertThat(http(mvc, postCommand(path + "/submit", key, body), 200)).isEqualTo(replay);

        var missingSubmission = UUID.randomUUID();
        int updated = switch (mismatch) {
            case EARLIER_VERSION -> sql.update("""
                    UPDATE attempt_command_receipt SET state_version=?
                    WHERE attempt_id=UUID_TO_BIN(?) AND operation='SUBMIT_ATTEMPT'
                    """, activeVersion, fixture.attempt().toString());
            case MISSING_SUBMISSION -> sql.update("""
                    UPDATE attempt_command_receipt SET result_id=UUID_TO_BIN(?)
                    WHERE attempt_id=UUID_TO_BIN(?) AND operation='SUBMIT_ATTEMPT'
                    """, missingSubmission.toString(), fixture.attempt().toString());
        };
        assertThat(updated).isOne();
        var inconsistent = targetSnapshot();
        observer().reset();
        var problem = http(mvc, postCommand(path + "/submit", key, body), 500);
        assertThat(problem.path("code").asText()).isEqualTo("SUBMISSION_CORRUPT");
        assertThat(problem.path("missingFormItemIds").isEmpty()).isTrue();
        for (String field : List.of("submissionId", "stateVersion", "execution", "answerCollection", "allowedActions")) {
            assertThat(problem.has(field)).as(field).isFalse();
        }
        int expectedLookups = mismatch == SubmissionReceiptMismatch.MISSING_SUBMISSION ? 1 : 0;
        assertThat(observer().selects.stream().filter(AttemptSubmissionMySqlIntegrationTest::submissionReceiptLookup))
                .hasSize(expectedLookups);
        var detail = http(mvc, get(path), 200);
        assertThat(detail.path("stateVersion")).isEqualTo(submitted.path("stateVersion"));
        assertThat(detail.path("execution")).isEqualTo(submitted.path("execution"));

        revoke(ownerId, "ATTEMPT_CREATE");
        observer().reset();
        assertThat(http(mvc, postCommand(path + "/submit", key, body), 404).path("code").asText())
                .isEqualTo("SUBMISSION_NOT_FOUND");
        assertThat(observer().selects).noneMatch(AttemptSubmissionMySqlIntegrationTest::submissionReceiptLookup);
        assertThat(targetSnapshot()).isEqualTo(inconsistent);
    }

    @ParameterizedTest
    @CsvSource({"IN_PROGRESS,IN_PROGRESS,0", "SUBMITTED,COMPLETE,1"})
    void participantHttpRejectsReplayWhenLockedLifecycleDisagrees(String execution, String answers, int versionDelta) throws Exception {
        var fixture = fixture(false, 2, 1);
        var mvc = assessedParticipantHttp();
        var attempt = fixture.attempt().toString();
        String path = "/api/v2/attempts/" + attempt;
        String key = "inconsistent-lifecycle";
        var body = json.createObjectNode().put("expectedStateVersion", fixture.version()).put("completionConfirmed", true);
        var submitted = http(mvc, postCommand(path + "/submit", key, body), 200);
        long submittedVersion = submitted.path("stateVersion").longValue();
        var replay = ((ObjectNode) submitted).deepCopy().put("replayed", true);
        assertThat(http(mvc, postCommand(path + "/submit", key, body), 200)).isEqualTo(replay);
        var committed = targetSnapshot();

        var submittedAt = sql.queryForObject("SELECT submitted_at FROM attempt_lifecycle_state WHERE attempt_id=UUID_TO_BIN(?)",
                LocalDateTime.class, attempt);
        long inconsistentVersion = submittedVersion + versionDelta;
        assertThat(sql.update("""
                UPDATE attempt_lifecycle_state SET execution_state=?, answer_collection_state=?, row_version=?, submitted_at=?
                WHERE attempt_id=UUID_TO_BIN(?)
                """, execution, answers, inconsistentVersion, "SUBMITTED".equals(execution) ? submittedAt : null, attempt)).isOne();
        var inconsistent = targetSnapshot();
        assertThat(inconsistent.get("attempt_command_receipt")).isEqualTo(committed.get("attempt_command_receipt"));
        assertThat(inconsistent.get("attempt_submission")).isEqualTo(committed.get("attempt_submission"));
        var detail = http(mvc, get(path), 200);
        assertThat(detail.path("execution").asText()).isEqualTo(execution);
        assertThat(detail.path("stateVersion").longValue()).isEqualTo(inconsistentVersion);

        observer().reset();
        var problem = http(mvc, postCommand(path + "/submit", key, body), 500);
        assertThat(problem.path("code").asText()).isEqualTo("SUBMISSION_CORRUPT");
        assertThat(problem.has("execution")).isFalse();
        assertThat(observer().selects).noneMatch(AttemptSubmissionMySqlIntegrationTest::submissionReceiptLookup);
        assertThat(targetSnapshot()).isEqualTo(inconsistent);

        var marker = new Category();
        marker.setName("submission-replay-rollback-" + UUID.randomUUID());
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            categories.saveAndFlush(marker);
            assertThat(categories.findById(marker.getId())).isPresent();
            reject(submissions, submit(fixture, key), "CORRUPT");
        })).isInstanceOf(org.springframework.transaction.UnexpectedRollbackException.class);
        assertThat(marker.getId()).isNotNull();
        assertThat(categories.findById(marker.getId())).isEmpty();
        assertThat(targetSnapshot()).isEqualTo(inconsistent);

        assertThat(sql.update("""
                UPDATE attempt_lifecycle_state SET execution_state='SUBMITTED', answer_collection_state='COMPLETE',
                  row_version=?, submitted_at=? WHERE attempt_id=UUID_TO_BIN(?)
                """, submittedVersion, submittedAt, attempt)).isOne();
        assertThat(http(mvc, postCommand(path + "/submit", key, body), 200)).isEqualTo(replay);
        assertThat(targetSnapshot()).isEqualTo(committed);
    }

    private static boolean submissionReceiptLookup(String statement) {
        return statement.stripLeading().startsWith("SELECT 1 FROM attempt_submission") && statement.contains("command_id=UUID_TO_BIN");
    }

    @Test void participantHttpChecksCurrentReadAndWriteAuthorityIndependently() throws Exception {
        var f = ungradedFixture(ResponseRetention.RETAIN_IMMUTABLE_RESPONSES, 2);
        var mvc = participantHttp(true);
        String path = "/api/v2/attempts/" + f.attempt();
        var before = targetSnapshot();
        revoke(ownerId, "ATTEMPT_CREATE");
        assertThat(http(mvc, get(path), 200).path("allowedActions")).isEqualTo(json.valueToTree(List.of("VIEW_ATTEMPT")));
        String stranger = "outsider-" + UUID.randomUUID().toString().substring(0, 8);
        grant(user(stranger, false), "ATTEMPT_READ", "ATTEMPT_CREATE");
        authenticate(stranger);
        var foreign = http(mvc, get(path), 404);
        var missing = http(mvc, get("/api/v2/attempts/" + UUID.randomUUID()), 404);
        assertThat(foreign.path("detail")).isEqualTo(missing.path("detail"));
        SecurityContextHolder.clearContext();
        http(mvc, get(path), 401);
        assertThat(targetSnapshot()).isEqualTo(before);
    }

    @Test void participantBoundaryJoinsWritableRcAndRejectsIncompatibleCallersBeforeRouting() {
        var f = ungradedFixture(ResponseRetention.RETAIN_IMMUTABLE_RESPONSES, 1);
        var answer = new ResponseAcceptanceService.Command(f.attempt(), f.items().get(0), 1,
                CommandReceipt.Key.from("outer-answer"), QuestionType.OPEN,
                json.createObjectNode().put("type", "OPEN").put("answer", "temporary"));
        var submit = new AttemptSubmissionService.Command(f.attempt(), 2, true, CommandReceipt.Key.from("outer-submit"));
        var before = targetSnapshot();
        var outer = new TransactionTemplate(manager);
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        outer.executeWithoutResult(status -> {
            observer().reset();
            for (Runnable action : List.<Runnable>of(() -> participant.read(f.attempt(), false),
                    () -> participant.accept(answer), () -> participant.submit(submit))) {
                assertThatThrownBy(action::run).isInstanceOfSatisfying(
                        uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException.class,
                        failure -> assertThat(failure.reason().name()).isEqualTo("INCOMPATIBLE_ISOLATION"));
            }
            assertThat(observer().selects).isEmpty();
        });
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        outer.executeWithoutResult(status -> {
            assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("READ-COMMITTED");
            assertThat(participant.accept(answer).orElseThrow().replayed()).isFalse();
            assertThat(participant.submit(submit).orElseThrow().replayed()).isFalse();
            assertThat(participant.read(f.attempt(), false).orElseThrow().completedAt()).isNotNull();
            status.setRollbackOnly();
        });
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(participant.read(f.attempt(), false).orElseThrow().completedAt()).isNull();
        assertThat(participant.accept(answer).orElseThrow().replayed()).isFalse();
        assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
    }

    @Test void participantViewReadsOnlyBoundedParticipationMetadata(TestReporter reporter) {
        var counts = new ArrayList<Integer>();
        for (int size : List.of(2, 12)) {
            var attempts = new ArrayList<UUID>();
            for (int n = 0; n < 3; n++) {
                quizId = newQuiz();
                attempts.add(ungradedFixture(ResponseRetention.RETAIN_IMMUTABLE_RESPONSES, size).attempt());
            }
            observer().selects.clear();
            for (UUID attempt : attempts) assertThat(participant.read(attempt, false).orElseThrow().items()).hasSize(size);
            counts.add(observer().selects.size());
            assertThat(observer().selects.stream().filter(q -> q.contains("SELECT p.permission_name FROM user_roles"))).hasSize(3);
            assertThat(observer().selects.stream().filter(q -> q.contains("FROM attempt_ungraded_participation")))
                    .hasSize(3).noneMatch(q -> q.contains("normalized_response"));
        }
        assertThat(counts.get(0)).isPositive().isEqualTo(counts.get(1));
        reporter.publishEntry("ungraded-http-view-selects-three-forms-2-vs-12-items", counts.toString());
    }

    @Test void ungradedCompletionReadCountIsBoundedAcrossSeveralForms(TestReporter reporter) {
        var measured = new ArrayList<Integer>();
        for (int size : List.of(2, 12)) {
            var commands = new ArrayList<UngradedActivityService.Submit>();
            for (int parent = 0; parent < 3; parent++) {
                quizId = newQuiz();
                var f = ungradedFixture(ResponseRetention.COMPLETION_ONLY_NO_RESPONSE_RETENTION, size);
                for (int i = 0; i < size; i++)
                    ungraded.accept(ungradedResponse(f, f.items().get(i), i + 1, UUID.randomUUID().toString(), "reflection"));
                commands.add(ungradedSubmit(f, size + 1, UUID.randomUUID().toString()));
            }
            observer().selects.clear();
            commands.forEach(ungraded::complete);
            measured.add(observer().selects.size());
            assertThat(observer().selects.stream().filter(q -> q.contains("FROM attempt_ungraded_participation")))
                    .hasSize(3).noneMatch(q -> q.contains("normalized_response"));
        }
        assertThat(measured.get(0)).isPositive().isEqualTo(measured.get(1));
        reporter.publishEntry("ungraded-completion-selects-three-forms-2-vs-12-items", measured.toString());
    }

    private UngradedFixture ungradedFixture(ResponseRetention retention, int size) {
        return ungradedFixture(retention, size, QuestionType.OPEN);
    }

    private UngradedFixture ungradedFixture(ResponseRetention retention, int size, QuestionType type) {
        var next = prepareUngradedStart(retention, size, type);
        var started = starts.startUngraded(next.command(), next.policy());
        var items = tx.execute(status -> facts.read(started.attemptId(), AttemptReadFactsService.Purpose.UNGRADED_COMMAND)
                .form().items().stream().map(FixedForm.Item::id).toList());
        return new UngradedFixture(next.command(), next.policy(), started, items);
    }

    private UngradedStart prepareUngradedStart(ResponseRetention retention, int size) {
        return prepareUngradedStart(retention, size, QuestionType.OPEN);
    }

    private UngradedStart prepareUngradedStart(ResponseRetention retention, int size, QuestionType type) {
        var draftIds = IntStream.range(0, size).mapToObj(i -> draft(type)).toList();
        var revision = publish(0, draftIds);
        binding.bind(quizId, revision);
        var required = sql.queryForObject("""
                SELECT BIN_TO_UUID(id) FROM quiz_revision_items WHERE quiz_revision_id=UUID_TO_BIN(?) AND authored_position=0
                """, String.class, revision.toString());
        var configuration = new AttemptStartService.UngradedConfiguration(retention, Set.of(UUID.fromString(required)),
                new StartFacts(retention == ResponseRetention.COMPLETION_ONLY_NO_RESPONSE_RETENTION));
        var start = command(revision, AnswerOrder.AUTHORED, UUID.randomUUID().toString());
        return new UngradedStart(start, configuration);
    }

    private UngradedActivityService.Response ungradedResponse(UngradedFixture f, UUID item, long version, String key, String answer) {
        return new UngradedActivityService.Response(f.attempt(), item, version, CommandReceipt.Key.from(key),
                QuestionType.OPEN, json.createObjectNode().put("answer", answer));
    }

    private static UngradedActivityService.Submit ungradedSubmit(UngradedFixture f, long version, String key) {
        return new UngradedActivityService.Submit(f.attempt(), version, CommandReceipt.Key.from(key));
    }

    private UngradedActivityService restartedUngraded() {
        var receipt = new CommandReceiptServiceImpl(context.getBean(CommandReceiptRepository.class), manager,
                context.getBean(Clock.class), metrics);
        return new UngradedActivityServiceImpl(manager, context.getBean(AuthenticatedSubjectResolver.class),
                context.getBean(AcceptedResponseRepository.class), lifecycle, facts,
                context.getBean(UngradedActivityRepository.class), receipt, context.getBean(ExecutionTraceService.class),
                context.getBean(Clock.class), metrics);
    }

    private Object raceUngraded(UngradedActivityService.Submit request, boolean participantBoundary) {
        authenticate(username);
        try {
            if (participantBoundary) {
                var command = new AttemptSubmissionService.Command(request.attemptId(), request.expectedStateVersion(), true, request.key());
                return participant.submit(command).orElseThrow().replayed();
            }
            return ungraded.complete(request).replayed();
        }
        catch (AttemptSubmissionException failure) { return failure.reason().name(); }
        catch (ResponseAcceptanceException failure) { return failure.reason().name(); }
        finally { SecurityContextHolder.clearContext(); }
    }

    private void assertNoUngradedAssessment() {
        for (String table : List.of("attempt_submission", "attempt_finalization_intent", "attempt_automatic_result",
                "attempt_automatic_grade", "attempt_result_created", "attempt_result_release",
                "formal_exam_certificates", "formal_exam_certificate_work")) assertThat(count(table)).as(table).isZero();
    }

    private static void rejectUngraded(Runnable action, String reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ResponseAcceptanceException.class,
                failure -> assertThat(failure.reason().name()).isEqualTo(reason)).hasNoCause();
    }

    private Fixture fixture(boolean requireAll, int size, int answered) {
        return fixture(requireAll,size,answered,new TimingPolicy(TimingMode.NONE));
    }
    private Fixture fixture(boolean requireAll, int size, int answered, TimingPolicy timing) {
        return fixture(requireAll,size,answered,timing,false);
    }
    private Fixture fixture(boolean requireAll, int size, int answered, TimingPolicy timing, boolean sequential) {
        return fixture(requireAll, size, answered, timing, sequential, QuestionType.TRUE_FALSE);
    }

    private Fixture fixture(boolean requireAll, int size, int answered, TimingPolicy timing, boolean sequential, QuestionType questionType) {
        var revision = publish(0, IntStream.range(0, size).mapToObj(i -> draft(questionType)).toList());
        binding.bind(quizId, revision);
        var base=command(revision,AnswerOrder.AUTHORED,"start-"+UUID.randomUUID());
        var started=starts.start(new AttemptStartService.Command(base.version(),base.quizId(),base.content(),base.publicationVersion(),base.key(),base.preset(),base.context(),base.legacyMode(),
                base.answerOrder(),base.draftsEnabled(),
                sequential ? new NavigationPolicy(NavigationMode.SEQUENTIAL,new NavigationRules(1,false,true)) : base.navigation(),
                sequential ? DeliveryMode.ONE_AT_A_TIME : base.delivery(),base.selection(),base.attemptLimit(),timing));
        UUID attempt = started.attemptId();
        if (requireAll) {
            // The public minimal starter owns its fixed OFF preset. Build a separate captured ON
            // fixture through real foundation services, without mutating any captured policy.
            // This proves submission of a supported saved policy, not a new ON start capability.
            UUID other = UUID.randomUUID();
            tx.executeWithoutResult(s -> {
                var original = facts.read(started.attemptId(), AttemptReadFactsService.Purpose.SUBMIT_ATTEMPT);
                var policy = withRequireAll(original.policy(), true);
                var resolution = new uk.gegc.quizmaker.features.attempt.infra.policy.CanonicalPolicyFormat()
                        .encode(BuiltInPracticePreset.REFERENCE, policy, context.getBean(PolicySnapshotService.class)
                                .readCurrent(ownerId,original.access().policySnapshotId()).resolution().provenance());
                var snapshot = context.getBean(PolicySnapshotService.class).createOrReplay(ownerId,
                        new uk.gegc.quizmaker.features.attempt.domain.model.snapshot.PolicySnapshot(UUID.randomUUID(), resolution));
                var subject = context.getBean(AuthenticatedSubjectResolver.class).resolve(other);
                context.getBean(AttemptSubjectService.class).bindOrReplay(ownerId, subject);
                var initial = lifecycle.initialize(other);
                var next = lifecycle.save(other, 0, new AttemptLifecycle.State(1, AttemptLifecycle.Execution.IN_PROGRESS,
                        AttemptLifecycle.AnswerCollection.NOT_STARTED));
                context.getBean(AttemptTimingService.class).capture(snapshot,next);
                var scope = new ExecutionTrace.Scope(other, snapshot.id(), original.form().id());
                for (var type : List.of(ExecutionTrace.Type.FORM_CREATED,
                        ExecutionTrace.Type.ATTEMPT_STARTED))
                    context.getBean(ExecutionTraceService.class).append(scope, new ExecutionTrace.Event(
                            1, UUID.randomUUID(), type, ExecutionTrace.Actor.SYSTEM,
                            new ExecutionTrace.Data(null, null, initial.state(), next.state(),
                                    ExecutionTrace.ReasonCode.ACCEPTED)));
            });
            attempt = other;
        }
        UUID capturedAttempt=attempt;
        var items = sequential ? tx.execute(status -> {
            var saved=facts.read(capturedAttempt,AttemptReadFactsService.Purpose.PARTICIPANT_VIEW);
            return ParticipantFormProjector.project(saved.form(),saved.revision(),saved.order(),saved.contracts()).items();
        }) : delivery.read(attempt).form().items();
        for (int n = 0; n < answered; n++) responses.accept(answer(attempt, items.get(n), n + 1, "accepted-" + n + "-" + attempt));
        return new Fixture(attempt, items, answered + 1);
    }

    private static ResolvedAttemptPolicy withRequireAll(
            ResolvedAttemptPolicy p, boolean all) {
        var s = p.submission();
        return new ResolvedAttemptPolicy(p.schemaVersion(), p.content(),
                p.questionSelection(), p.questionOrdering(), p.answerOrdering(), p.delivery(), p.navigation(),
                new SubmissionPolicy(s.draftsEnabled(), s.autosaveEnabled(), all, s.completionConfirmationRequired(), s.mode(), s.retries(), s.finalSubmitPayload(), s.unanswered()),
                p.answerChange(), p.disclosure(), p.hints(), p.timing(), p.pause(), p.attempts(), p.access(), p.grading(), p.review(), p.results(), p.accessibility(), p.integrity());
    }

    private AttemptSubmissionService.Command submit(Fixture f, String key) {
        return new AttemptSubmissionService.Command(f.attempt(), f.version(), true, CommandReceipt.Key.from(key));
    }
    private AttemptSubmissionService recreated() { return recreated(metrics); }
    private AttemptSubmissionService recreated(io.micrometer.core.instrument.MeterRegistry meter) {
        return new AttemptSubmissionServiceImpl(context.getBean(AuthenticatedSubjectResolver.class), access,
                context.getBean(AcceptedResponseRepository.class), lifecycle,
                facts, finalizer, terminal,
                java.util.Optional.of(context.getBean(uk.gegc.quizmaker.features.attempt.application.SectionProgressService.class)),
                new CommandReceiptServiceImpl(
                        context.getBean(CommandReceiptRepository.class),
                        manager, context.getBean(Clock.class), metrics), context.getBean(AttemptSubmissionRepository.class),
                meter, context.getBean(Clock.class), manager);
    }
    private void reject(AttemptSubmissionService service, AttemptSubmissionService.Command c, String reason) {
        assertThatThrownBy(() -> service.submit(c)).isInstanceOfSatisfying(
                AttemptSubmissionException.class,
                failure -> { assertThat(failure.reason().name()).isEqualTo(reason); assertThat(failure.getSuppressed()).isEmpty(); }).hasNoCause();
    }

    @ParameterizedTest @ValueSource(longs = {1, 2, -1})
    void realCanonicalSubmissionReleasesActiveGateButNeverRefundsConsumedStart(long maximum) {
        var original = command(prepared(), AnswerOrder.AUTHORED, "allowance-A");
        var limits = new AttemptLimitPolicy(maximum < 0 ? AttemptLimitMode.UNLIMITED : AttemptLimitMode.FIXED_COUNT,
                maximum < 0 ? null : maximum, java.time.Duration.ZERO);
        var firstCommand = new AttemptStartService.Command(original.version(), original.quizId(), original.content(), original.publicationVersion(),
                original.key(), original.preset(), original.context(), original.legacyMode(), original.answerOrder(), original.draftsEnabled(),
                original.navigation(), original.delivery(), original.selection(), limits);
        var nextCommand = new AttemptStartService.Command(firstCommand.version(), firstCommand.quizId(), firstCommand.content(), firstCommand.publicationVersion(),
                CommandReceipt.Key.from("allowance-B"), firstCommand.preset(), firstCommand.context(), firstCommand.legacyMode(), firstCommand.answerOrder(),
                firstCommand.draftsEnabled(), firstCommand.navigation(), firstCommand.delivery(), firstCommand.selection(), limits);
        var first = starts.start(firstCommand);
        assertThatThrownBy(() -> starts.start(nextCommand)).isInstanceOfSatisfying(
                uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.class,
                e -> assertThat(e.reason().name()).isEqualTo("ACTIVE_ATTEMPT"));
        var submit = new AttemptSubmissionService.Command(first.attemptId(), first.stateVersion(), true, CommandReceipt.Key.from("allowance-submit"));
        var terminalResult = submissions.submit(submit);
        assertThat(recreated().submit(submit).submissionId()).isEqualTo(terminalResult.submissionId());
        assertThat(count("attempt_start_binding")).isEqualTo(1);
        if (maximum == 1) {
            assertThatThrownBy(() -> starts.start(nextCommand)).isInstanceOfSatisfying(
                    uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.class,
                    e -> assertThat(e.reason().name()).isEqualTo("LIMIT_EXHAUSTED"));
            assertThat(count("attempt_start_binding")).isEqualTo(1);
        } else {
            assertThat(starts.start(nextCommand).attemptId()).isNotEqualTo(first.attemptId());
            assertThat(count("attempt_start_binding")).isEqualTo(2);
        }
    }

    @ParameterizedTest @CsvSource({"false,0", "false,8", "false,10", "true,10"})
    void realSubmissionLocksAcceptedSetCommitsIntentAndReplaysAfterServiceRestart(boolean all, int answered) {
        var f = fixture(all, 10, answered); var c = submit(f, "submit");
        var result = submissions.submit(c);
        assertThat(result.replayed()).isFalse(); assertThat(result.stateVersion()).isEqualTo(f.version() + 1);
        assertThat(sql.queryForObject("SELECT execution_state FROM attempt_lifecycle_state WHERE attempt_id=UUID_TO_BIN(?)", String.class, f.attempt().toString())).isEqualTo("SUBMITTED");
        assertThat(sql.queryForObject("SELECT answer_collection_state FROM attempt_lifecycle_state WHERE attempt_id=UUID_TO_BIN(?)", String.class, f.attempt().toString())).isEqualTo("COMPLETE");
        assertThat(sql.queryForMap("SELECT accepted_count,unanswered_count,state_version FROM attempt_submission"))
                .containsEntry("accepted_count", answered).containsEntry("unanswered_count", 10 - answered).containsEntry("state_version", result.stateVersion());
        assertThat(count("attempt_finalization_intent")).isEqualTo(1);
        var before = targetSnapshot();
        var replay = recreated().submit(c);
        assertThat(replay.replayed()).isTrue(); assertThat(replay.submissionId()).isEqualTo(result.submissionId());
        assertThat(replay.stateVersion()).isEqualTo(result.stateVersion());
        assertThat(targetSnapshot()).isEqualTo(before);
        reject(submissions, submit(f, "new-key"), "INACTIVE");
        reject(submissions, new AttemptSubmissionService.Command(f.attempt(), f.version(), false, c.key()), "CONFLICT");
        if (answered < 10) rejected(answer(f.attempt(), f.items().get(answered), result.stateVersion(), "late"), "INACTIVE");
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(sql.queryForList("SELECT event_type FROM attempt_trace_event WHERE attempt_id=UUID_TO_BIN(?) ORDER BY sequence_number", String.class, f.attempt().toString()))
                .endsWith("ANSWER_LOCKED", "ATTEMPT_SUBMITTED");
        assertThat(count("answers")).isZero(); // No legacy grade/result/event is produced here.
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void batchEvidenceIsIdenticalForVoluntarySubmissionExpiryAndGrading(boolean expired) {
        var f = fixture(false, 10, 0, new TimingPolicy(TimingMode.TOTAL_ATTEMPT, Duration.ofMinutes(30), null));
        var input = f.items().subList(0, 8).stream().map(i ->
                new ResponseBatchAcceptanceService.BatchItem(i.id(), i.type(), stableInput(i))).toList();
        var batch = context.getBean(ResponseBatchAcceptanceService.class).acceptBatch(
                new ResponseBatchAcceptanceService.BatchCommand(f.attempt(), 1, CommandReceipt.Key.from("terminal-batch"), input));
        UUID submission;
        if (expired) {
            var deadline = effective(f.attempt()); expiryClock().now = deadline;
            SecurityContextHolder.clearContext();
            var result = expiry().expire(f.attempt());
            assertExpiry(f.attempt(), deadline, 8, 2);
            submission = result.acknowledgement().resultId();
        } else {
            submission = submissions.submit(submit(new Fixture(f.attempt(), f.items(), batch.stateVersion()), "terminal-submit")).submissionId();
        }
        tx.executeWithoutResult(status -> {
            var saved = context.getBean(SubmittedAttemptSource.class).lock(submission);
            assertThat(saved.responses()).extracting(r -> r.id())
                    .containsExactlyInAnyOrderElementsOf(batch.responses().stream().map(r -> r.acceptedResponseId()).toList());
            assertThat(saved.responses()).extracting(r -> r.formItemId()).containsExactlyElementsOf(
                    input.stream().map(i -> i.formItemId()).sorted(java.util.Comparator.comparing(UUID::toString)).toList());
            assertThat(saved.responses()).allSatisfy(r -> {
                assertThat(r.contract()).isEqualTo(saved.contracts().get(r.questionRevisionId()).response().version());
                assertThat(r.formId()).isEqualTo(saved.form().id());
            });
        });
        var grading = context.getBean(uk.gegc.quizmaker.features.result.application.AutomaticResultService.class);
        var graded = grading.finalizeSubmission(submission);
        assertThat(graded.items().stream().filter(i -> i.responseId() != null).map(i -> i.responseId()).toList())
                .containsExactlyElementsOf(batch.responses().stream().map(r -> r.acceptedResponseId()).toList());
        assertThat(graded.score().earned()).isEqualTo(8); assertThat(graded.score().possible()).isEqualTo(10);
        assertThat(grading.finalizeSubmission(submission).id()).isEqualTo(graded.id());
        assertThat(count("answers")).isZero();
    }

    @Test void requiredOmissionsAndUnconfirmedSubmissionHaveNoSideEffectsAndSafeMissingIds() {
        var f = fixture(true, 10, 8); var before = targetSnapshot();
        assertThatThrownBy(() -> submissions.submit(submit(f, "submit"))).isInstanceOfSatisfying(
                AttemptSubmissionException.class, ex -> {
                    assertThat(ex.reason().name()).isEqualTo("INCOMPLETE");
                    assertThat(ex.missing()).containsExactly(f.items().get(8).id(), f.items().get(9).id());
                });
        assertThat(targetSnapshot()).isEqualTo(before);
        responses.accept(answer(f.attempt(), f.items().get(8), 9, "ninth"));
        responses.accept(answer(f.attempt(), f.items().get(9), 10, "tenth"));
        var full = new Fixture(f.attempt(), f.items(), 11); before = targetSnapshot();
        reject(submissions, new AttemptSubmissionService.Command(f.attempt(), 11, false, CommandReceipt.Key.from("unconfirmed")), "CONFIRMATION_REQUIRED");
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(submissions.submit(submit(full, "submit")).stateVersion()).isEqualTo(12);
    }

    @ParameterizedTest @ValueSource(strings = {"lifecycle", "trace", "submission", "intent", "receipt"})
    void reachedWriteFailureRollsBackEverythingAndOriginalEightResponsesSurvive(String checkpoint) {
        var f = fixture(false, 10, 8); var c = submit(f, "submit"); var before = targetSnapshot();
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            String prefix = switch (checkpoint) {
                case "lifecycle" -> "UPDATE attempt_lifecycle_state"; case "trace" -> "INSERT INTO attempt_trace_event";
                case "submission" -> "INSERT INTO attempt_submission"; case "intent" -> "INSERT INTO attempt_finalization_intent";
                default -> "UPDATE attempt_command_receipt";
            };
            if (statement.stripLeading().startsWith(prefix) && reached.compareAndSet(false, true)) {
                if (checkpoint.equals("intent")) {
                    try (var other = source.getConnection(); var query = other.createStatement();
                         var rows = query.executeQuery("SELECT COUNT(*) FROM attempt_finalization_intent")) {
                        assertThat(rows.next()).isTrue(); assertThat(rows.getLong(1)).isZero();
                    }
                }
                throw new SQLException("private-submission-marker", "HY000");
            }
        };
        reject(submissions, c, "UNAVAILABLE"); assertThat(reached).isTrue(); observer().reset();
        assertThat(targetSnapshot()).isEqualTo(before); // fresh transactions, before cleanup
        assertThat(count("attempt_accepted_response")).isEqualTo(8);
        assertThat(recreated().submit(c).replayed()).isFalse();
        assertThat(count("attempt_submission")).isEqualTo(1); assertThat(count("attempt_finalization_intent")).isEqualTo(1);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void lostCommitAcknowledgementIsReconciledWithoutRepeatingTerminalEffects(boolean committed) {
        var f = fixture(false, 10, 8); var request = submit(f, "submit"); var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("UPDATE attempt_command_receipt") && reached.compareAndSet(false, true)) {
                if (committed) observer().failAfterCommit.set(true); else observer().failBeforeCommit.set(true);
            }
        };
        reject(submissions, request, "UNKNOWN_OUTCOME"); observer().reset(); assertThat(reached).isTrue();
        assertThat(count("attempt_submission")).isEqualTo(committed ? 1 : 0);
        assertThat(recreated().submit(request).replayed()).isEqualTo(committed);
        assertThat(count("attempt_submission")).isEqualTo(1); assertThat(count("attempt_finalization_intent")).isEqualTo(1);
    }

    @ParameterizedTest @CsvSource({"2,true", "2,false"})
    void concurrentSubmitCommandsHaveOneRealWinner(int isolation, boolean identical) throws Exception {
        var f = fixture(false, 10, 8); var one = submit(f, "submit"); var two = submit(f, identical ? "submit" : "other");
        var ready = new CountDownLatch(2); var go = new CountDownLatch(1); var workers = Executors.newFixedThreadPool(2);
        try {
            var a = workers.submit(() -> race(one, isolation, ready, go)); var b = workers.submit(() -> race(two, isolation, ready, go));
            await(ready); go.countDown(); var results = List.of(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS));
            var successes = results.stream().filter(AttemptSubmissionService.Result.class::isInstance).map(AttemptSubmissionService.Result.class::cast).toList();
            assertThat(successes.stream().filter(r -> !r.replayed())).hasSize(1);
            assertThat(successes).hasSize(identical ? 2 : 1);
            if (identical) assertThat(successes).extracting(AttemptSubmissionService.Result::submissionId).containsOnly(successes.get(0).submissionId());
            else assertThat(results).anyMatch(r -> r == AttemptSubmissionException.Reason.INACTIVE);
            assertThat(count("attempt_submission")).isEqualTo(1); assertThat(count("attempt_finalization_intent")).isEqualTo(1);
        } finally { go.countDown(); workers.shutdownNow(); assertThat(workers.awaitTermination(15, TimeUnit.SECONDS)).isTrue(); }
    }
    private Object race(AttemptSubmissionService.Command request, int isolation, CountDownLatch ready, CountDownLatch go) {
        authenticate(username); var transaction = new TransactionTemplate(manager); transaction.setIsolationLevel(isolation);
        try { return transaction.execute(s -> { ready.countDown(); await(go); return submissions.submit(request); }); }
        catch (AttemptSubmissionException failure) { return failure.reason(); }
        finally { SecurityContextHolder.clearContext(); }
    }

    @ParameterizedTest @CsvSource({"2,true", "2,false"})
    void answerVersusSubmitBothOrderingsPreserveTheAcceptedSet(int isolation, boolean answerFirst) throws Exception {
        var f = fixture(false, 10, 8); var held = new CountDownLatch(1); var release = new CountDownLatch(1);
        var waiting = new CountDownLatch(1); var workers = Executors.newFixedThreadPool(2); var firstConnection = new AtomicInteger(-1);
        observer().beforeSql = (statement, connection) -> {
            if (statement.startsWith("SELECT * FROM attempt_lifecycle_state") && statement.contains("FOR UPDATE")
                    && firstConnection.get() != -1 && firstConnection.get() != connection) waiting.countDown();
        };
        observer().afterSql = (statement, connection) -> {
            if (statement.startsWith("SELECT * FROM attempt_lifecycle_state") && statement.contains("FOR UPDATE")
                    && firstConnection.compareAndSet(-1, connection)) {
                held.countDown(); await(release); // Actual SQL has acquired the lock, not merely reached it.
            }
        };
        java.util.concurrent.Callable<Object> accepting = () -> {
            authenticate(username); var transaction = new TransactionTemplate(manager); transaction.setIsolationLevel(isolation);
            try { return transaction.execute(s -> responses.accept(answer(f.attempt(), f.items().get(8), 9, "ninth"))); }
            catch (ResponseAcceptanceException failure) { return failure.reason(); }
            finally { SecurityContextHolder.clearContext(); }
        };
        java.util.concurrent.Callable<Object> submitting = () -> race(submit(f, "submit"), isolation, new CountDownLatch(0), new CountDownLatch(0));
        try {
            var first = workers.submit(answerFirst ? accepting : submitting); await(held);
            var second = workers.submit(answerFirst ? submitting : accepting); await(waiting); release.countDown();
            Object a = first.get(20, TimeUnit.SECONDS), b = second.get(20, TimeUnit.SECONDS);
            observer().reset();
            if (answerFirst) {
                assertThat(a).isInstanceOf(ResponseAcceptanceService.Result.class);
                assertThat(b).isEqualTo(AttemptSubmissionException.Reason.STALE);
                assertThat(count("attempt_submission")).isZero();
                submissions.submit(submit(new Fixture(f.attempt(), f.items(), 10), "submit"));
            } else {
                assertThat(a).isInstanceOf(AttemptSubmissionService.Result.class);
                assertThat(b).isEqualTo(ResponseAcceptanceException.Reason.INACTIVE);
            }
            assertThat(sql.queryForObject("SELECT accepted_count FROM attempt_submission", Integer.class)).isEqualTo(answerFirst ? 9 : 8);
            assertThat(count("attempt_accepted_response")).isEqualTo(answerFirst ? 9 : 8);
        } finally { release.countDown(); workers.shutdownNow(); assertThat(workers.awaitTermination(15, TimeUnit.SECONDS)).isTrue(); observer().reset(); }
    }

    @Test void currentPermissionOwnershipAndAccountChecksApplyBeforeReplayAndWrite() {
        var f = fixture(false, 10, 8); var c = submit(f, "submit"); var before = targetSnapshot();
        SecurityContextHolder.clearContext(); reject(submissions, c, "UNAUTHENTICATED"); authenticate(username);
        String foreignName = "foreign-" + UUID.randomUUID(); UUID foreign = user(foreignName, true); grant(foreign, "ATTEMPT_CREATE");
        authenticate(foreignName); reject(submissions, c, "NOT_FOUND"); authenticate(username);
        assertThat(targetSnapshot()).isEqualTo(before);
        revoke(ownerId, "ATTEMPT_CREATE"); reject(submissions, c, "NOT_FOUND"); grant(ownerId, "ATTEMPT_CREATE");
        var result = submissions.submit(c); before = targetSnapshot();
        revoke(ownerId, "ATTEMPT_CREATE"); reject(submissions, c, "NOT_FOUND"); grant(ownerId, "ATTEMPT_CREATE");
        sql.update("UPDATE users SET is_active=FALSE WHERE user_id=UUID_TO_BIN(?)", ownerId.toString()); reject(submissions, c, "NOT_FOUND");
        sql.update("UPDATE users SET is_active=TRUE WHERE user_id=UUID_TO_BIN(?)", ownerId.toString());
        revoke(ownerId, "ATTEMPT_READ"); assertThat(recreated().submit(c).submissionId()).isEqualTo(result.submissionId());
        assertThat(targetSnapshot()).isEqualTo(before);
    }

    @Test void fiveRealFamilyResponsesAndHistoricalSubmissionSurviveDraftEditsAndReceiptCleanup() {
        var started = starts.start(command(prepared(), AnswerOrder.SHUFFLED_PER_ATTEMPT, "start"));
        var items = delivery.read(started.attemptId()).form().items();
        for (int n = 0; n < items.size(); n++) responses.accept(answer(started.attemptId(), items.get(n), n + 1, "family-" + n));
        var request = submit(new Fixture(started.attemptId(), items, 6), "submit");
        // Mutable author drafts are not historical response or completion authority.
        tx.executeWithoutResult(s -> {
            for (var question : questions.findAll()) {
                question.setQuestionText("Changed author draft"); question.setExplanation("Changed explanation");
            }
            questions.flush();
        });
        var result = submissions.submit(request);
        assertThat(sql.queryForObject("SELECT accepted_count FROM attempt_submission", Integer.class)).isEqualTo(5);
        var future = Clock.offset(context.getBean(Clock.class), Duration.ofDays(31));
        var receipts = new CommandReceiptServiceImpl(context.getBean(CommandReceiptRepository.class), manager, future, metrics);
        var later = new AttemptSubmissionServiceImpl(context.getBean(AuthenticatedSubjectResolver.class), access,
                context.getBean(AcceptedResponseRepository.class), lifecycle, facts, finalizer, terminal,
                java.util.Optional.of(context.getBean(uk.gegc.quizmaker.features.attempt.application.SectionProgressService.class)), receipts,
                context.getBean(AttemptSubmissionRepository.class), metrics, context.getBean(Clock.class), manager);
        reject(later, request, "EXPIRED");
        Integer purged = tx.execute(s -> receipts.purgeExpired(started.attemptId(), result.stateVersion(), 100));
        assertThat(purged).isEqualTo(7);
        assertThat(count("attempt_command_receipt")).isZero();
        assertThat(count("attempt_accepted_response")).isEqualTo(5);
        assertThat(count("attempt_submission")).isEqualTo(1); assertThat(count("attempt_finalization_intent")).isEqualTo(1);
        reject(submissions, request, "INACTIVE");
    }

    @Test void databaseNaturalKeysRejectAnotherSubmissionAndFinalizationIntent() {
        submissions.submit(submit(fixture(false, 10, 8), "submit"));
        assertThatThrownBy(() -> sql.update("""
                INSERT INTO attempt_submission SELECT UUID_TO_BIN(UUID()),schema_version,attempt_id,form_id,
                policy_snapshot_id,quiz_revision_id,UUID_TO_BIN(UUID()),state_version,accepted_count,unanswered_count,submitted_at,completion_cause
                FROM attempt_submission
                """)).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThatThrownBy(() -> sql.update("INSERT INTO attempt_finalization_intent SELECT * FROM attempt_finalization_intent"))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThat(count("attempt_submission")).isEqualTo(1); assertThat(count("attempt_finalization_intent")).isEqualTo(1);
    }

    @Test void staleCommandsCrossOperationKeysAndMissingTargetsLeaveNoSubmission() {
        var f = fixture(false, 10, 8); var before = targetSnapshot();
        reject(submissions, new AttemptSubmissionService.Command(f.attempt(), 0, true, CommandReceipt.Key.from("stale")), "STALE");
        reject(submissions, submit(f, "accepted-0-" + f.attempt()), "CONFLICT");
        reject(submissions, new AttemptSubmissionService.Command(UUID.randomUUID(), 9, true, CommandReceipt.Key.from("missing")), "NOT_FOUND");
        reject(submissions, null, "INVALID_INPUT");
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(submissions.submit(submit(f, "submit")).replayed()).isFalse();
    }

    @Test void corruptAcceptedContractCannotBeCountedAsTrustedCompletionEvidence() {
        var f = fixture(false, 10, 8);
        String contract = sql.queryForObject("SELECT response_contract_id FROM attempt_accepted_response WHERE form_item_id=UUID_TO_BIN(?)",
                String.class, f.items().get(0).id().toString());
        sql.update("UPDATE attempt_accepted_response SET response_contract_id='unrecognized-contract' WHERE form_item_id=UUID_TO_BIN(?)", f.items().get(0).id().toString());
        var before = targetSnapshot(); reject(submissions, submit(f, "submit"), "CORRUPT"); assertThat(targetSnapshot()).isEqualTo(before);
        sql.update("UPDATE attempt_accepted_response SET response_contract_id=? WHERE form_item_id=UUID_TO_BIN(?)", contract, f.items().get(0).id().toString());
        assertThat(submissions.submit(submit(f, "submit")).replayed()).isFalse();
    }

    @Test void editableHttpRequiresExplicitConfirmationAndRejectsStaleSubmission() throws Exception {
        var f = editableFixture(true, new TimingPolicy(TimingMode.NONE), 2);
        var commands = context.getBean(DraftCommandService.class);
        var converters = new ArrayList<org.springframework.http.converter.HttpMessageConverter<?>>();
        converters.add(new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter());
        new uk.gegc.quizmaker.features.attempt.api.ResponseAcceptanceJsonConfig().extendMessageConverters(converters);
        new uk.gegc.quizmaker.features.attempt.api.AttemptSubmissionJsonConfig().extendMessageConverters(converters);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                new uk.gegc.quizmaker.features.attempt.api.DraftCommandController(commands, json),
                new uk.gegc.quizmaker.features.attempt.api.EditableResponseController(commands, json),
                new uk.gegc.quizmaker.features.attempt.api.AttemptSubmissionController(submissions,
                        java.util.Optional.empty(), validator, java.util.Optional.empty(), false))
                .setControllerAdvice(new uk.gegc.quizmaker.features.attempt.api.DraftCommandErrorHandler(),
                        new uk.gegc.quizmaker.features.attempt.api.AttemptSubmissionErrorHandler())
                .setMessageConverters(converters.toArray(org.springframework.http.converter.HttpMessageConverter[]::new)).build();
        String base = "/api/v2/attempts/" + f.attempt();
        String read = base + "/editable-responses";
        String first = base + "/drafts/" + f.items().get(0).id();
        String second = base + "/drafts/" + f.items().get(1).id();
        var valid = editableBody(f.version(), 0, "SAVE_EDITABLE", true);
        var beforeMalformed = targetSnapshot();
        for (String malformed : List.of(valid.deepCopy().put("intent", 0).toString(),
                valid.deepCopy().put("intent", "0").toString(), valid + " {}", valid + " {\"unfinished\":")) {
            var problem = http(mvc, putDraft(first, "mark", malformed), 400);
            assertThat(problem.path("code").asText()).isEqualTo("INVALID_DRAFT_REQUEST");
        }
        assertThat(targetSnapshot()).isEqualTo(beforeMalformed);
        var proposal = editableBody(f.version(), 0, "MARK_PENDING_CONFIRMATION", true);
        var marked = http(mvc, putDraft(first, "mark", proposal), 200);
        assertThat(marked.path("stateVersion").asLong()).isEqualTo(2);
        assertThat(http(mvc, putDraft(first, "mark", proposal), 200).path("replayed").asBoolean()).isTrue();

        var restored = http(mvc, get(read), 200);
        assertThat(restored.path("canEdit").asBoolean()).isTrue();
        assertThat(restored.path("canSubmit").asBoolean(true)).isFalse();
        assertThat(restored.at("/items/0/status").asText()).isEqualTo("PENDING_CONFIRMATION");
        assertThat(restored.at("/items/0/response/answer").asBoolean()).isTrue();
        assertThat(restored.at("/items/1/status").asText()).isEqualTo("EMPTY");
        assertThat(restored.toString()).doesNotContain("correct", "explanation", "score");
        assertThat(count("attempt_accepted_response")).isZero();
        assertThat(count("attempt_finalization_intent")).isZero();
        rejected(answer(f.attempt(), f.items().get(0), 2, "cannot-accept-before-close"), "CONFLICT");
        assertThat(count("attempt_accepted_response")).isZero();

        String other = "acceptance-" + UUID.randomUUID();
        grant(user(other, true), "ATTEMPT_CREATE", "ATTEMPT_READ");
        authenticate(other);
        http(mvc, get(read), 404);
        http(mvc, putDraft(first, "foreign", proposal), 404);
        SecurityContextHolder.clearContext();
        http(mvc, get(read), 401);
        authenticate(username);

        http(mvc, putDraft(first, "implicit", editableBody(2, 1, "SAVE_EDITABLE", false)), 409);
        var finish = json.createObjectNode().put("expectedStateVersion", 2).put("completionConfirmed", true);
        var incomplete = http(mvc, postCommand(base + "/submit", "finish", finish), 422);
        assertThat(incomplete.path("missingFormItemIds")).hasSize(2);
        assertThat(count("attempt_accepted_response")).isZero();

        http(mvc, putDraft(first, "confirm", editableBody(2, 1, "CONFIRM_PROPOSAL", null)), 200);
        http(mvc, putDraft(second, "ordinary", editableBody(3, 0, "SAVE_EDITABLE", false)), 200);
        http(mvc, postCommand(base + "/submit", "stale", finish), 409);
        assertThat(http(mvc, get(read), 200).path("canSubmit").asBoolean()).isTrue();
        finish.put("expectedStateVersion", 4);
        var submitted = http(mvc, postCommand(base + "/submit", "finish", finish), 200);
        assertThat(http(mvc, postCommand(base + "/submit", "finish", finish), 200).path("submissionId"))
                .isEqualTo(submitted.path("submissionId"));
        assertThat(count("attempt_accepted_response")).isEqualTo(2);
        assertThat(count("attempt_finalization_intent")).isEqualTo(1);
        http(mvc, get(read), 409);
        assertEditableGrade(UUID.fromString(submitted.path("submissionId").asText()), 1, 2, 2);
    }

    @Test void editableExpiryFinalizesOnlyExplicitResponsesAtTheSavedDeadline() {
        var f = editableFixture(true, new TimingPolicy(TimingMode.TOTAL_ATTEMPT, Duration.ofMinutes(30), null), 10);
        long version = seedEditable(f, 8);
        assertThat(version).isEqualTo(10);
        var commands = context.getBean(DraftCommandService.class);
        var last = f.items().get(9);
        var ref = tx.execute(s -> {
            var saved = facts.read(f.attempt(), AttemptReadFactsService.Purpose.EDITABLE_READ);
            var occurrence = saved.form().items().get(9);
            var question = saved.revision().items().stream().filter(i -> i.id().equals(occurrence.sourceItemId()))
                    .findFirst().orElseThrow().question();
            return new uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraft.Reference(f.attempt(),
                    saved.form().id(), last.id(), question.id(), saved.contracts().get(question.id()).response().version());
        });
        // An old writer can leave a valid ordinary draft with no explicit finalization intent.
        context.getBean(AnswerDraftStore.class).save(ownerId, ref, 0, "{\"answer\":true}");
        assertThat(commands.readEditable(f.attempt()).items().get(9).intent()).isNull();
        assertThat(count("attempt_accepted_response")).isZero();
        var before = targetSnapshot();
        var voluntary = new AttemptSubmissionService.Command(f.attempt(), version, true,
                CommandReceipt.Key.from("incomplete-before-expiry"));
        assertThatThrownBy(() -> submissions.submit(voluntary)).isInstanceOfSatisfying(AttemptSubmissionException.class, failure -> {
            assertThat(failure.reason()).isEqualTo(AttemptSubmissionException.Reason.INCOMPLETE);
            assertThat(failure.missing()).containsExactly(f.items().get(8).id(), f.items().get(9).id());
        });
        assertThat(targetSnapshot()).isEqualTo(before);
        var deadline = effective(f.attempt());
        expiryClock().now = deadline.plusSeconds(300);
        var expired = expiry().expire(f.attempt());
        assertThat(expired.outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
        assertThat(restartedExpiry().expire(f.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.REPLAYED);
        assertExpiry(f.attempt(), deadline, 8, 2);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_answer_draft WHERE response_intent='PENDING_CONFIRMATION'", Integer.class)).isOne();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_answer_draft WHERE response_intent='DRAFT'", Integer.class)).isOne();
        assertEditableGrade(expired.acknowledgement().resultId(), 8, 10, 8);
    }

    @Test void draftCleanupRequiresResolvedExpiryAndPreservesRetainedEvidence() {
        var f = editableFixture(false, new TimingPolicy(TimingMode.TOTAL_ATTEMPT, Duration.ofMinutes(30), null), 5);
        var firstEdit = new DraftCommandService.Command(AttemptCommands.Type.SAVE_DRAFT, f.attempt(),
                f.items().get(0).id(), f.version(), 0, CommandReceipt.Key.from("draft-cleanup-replay"),
                QuestionType.TRUE_FALSE, json.createObjectNode().put("answer", true), DraftCommandService.Intent.SAVE_EDITABLE);
        var commandService = context.getBean(DraftCommandService.class);
        var first = commandService.execute(firstEdit);
        var second = editableCommand(f, 1, first.stateVersion(), 0, "draft-cleanup-held-ordinary",
                DraftCommandService.Intent.SAVE_EDITABLE, true);
        editableCommand(f, 2, second.stateVersion(), 0, "draft-cleanup-proposal",
                DraftCommandService.Intent.MARK_PENDING_CONFIRMATION, true);
        context.getBean(AnswerDraftStore.class).save(ownerId, draftReference(f, 3), 0, "{\"answer\":true}");
        context.getBean(AnswerDraftStore.class).save(ownerId, draftReference(f, 4), 0, "{\"answer\":false}");
        var eligibility = draftCleanup((draft, state) -> {
            UUID item = draft.reference().formItemId();
            if (item.equals(f.items().get(1).id()) || item.equals(f.items().get(2).id())
                    || item.equals(f.items().get(3).id())) return Optional.empty();
            var eligibleAt = item.equals(f.items().get(4).id()) ? effective(f.attempt()).plusSeconds(1) : Instant.EPOCH;
            return Optional.of(new Eligibility(1, draft, state.rowVersion(), Trigger.RESOLVED_SUBMISSION, eligibleAt));
        });

        var deadline = effective(f.attempt());
        expiryClock().now = deadline;
        var beforeFinalizer = eligibility.runBatch(UUID.randomUUID(), f.attempt(), 10);
        assertThat(beforeFinalizer.removed()).isZero();
        assertThat(count("attempt_answer_draft")).isEqualTo(5);

        var expired = expiry().expire(f.attempt());
        var grade = assertEditableGrade(expired.acknowledgement().resultId(), 2, 5, 2);
        var beforeCleanup = new LinkedHashMap<>(targetSnapshot());
        var sweep = UUID.randomUUID();
        var cleaned = eligibility.runBatch(sweep, f.attempt(), 10);
        assertThat(cleaned.complete()).isTrue();
        assertThat(cleaned.examined()).isEqualTo(5);
        assertThat(cleaned.removed()).isOne();
        assertThat(cleaned.skipped()).isEqualTo(4);
        assertThat(presentDrafts()).containsExactlyInAnyOrderElementsOf(
                f.items().subList(1, 5).stream().map(ParticipantForm.Item::id).toList());
        assertRetainedEvidence(beforeCleanup);
        assertThat(commandService.execute(firstEdit).replayed()).isTrue();
        assertThat(commandService.execute(firstEdit).draftVersion()).isEqualTo(first.draftVersion());
        assertThat(expiry().expire(f.attempt()).acknowledgement()).isEqualTo(expired.acknowledgement());
        assertThat(context.getBean(AutomaticResultService.class).finalizeSubmission(grade.submissionId())).isEqualTo(grade);

        expiryClock().now = deadline.plusSeconds(1);
        assertThat(eligibility.runBatch(sweep, f.attempt(), 10)).isEqualTo(cleaned);
        assertThat(eligibility.runBatch(UUID.randomUUID(), f.attempt(), 10).removed()).isOne();
        assertThat(presentDrafts()).containsExactlyInAnyOrderElementsOf(
                f.items().subList(1, 4).stream().map(ParticipantForm.Item::id).toList());
        assertRetainedEvidence(beforeCleanup);
    }

    @Test void draftCleanupChecksVersionAndFinalizationIndependentlyAfterSubmission() {
        var f = answerEditableSelection(editableFixture(false, new TimingPolicy(TimingMode.NONE), 1));
        var submitted = submissions.submit(submit(f, "draft-cleanup-terminal-evidence"));
        String submissionId = submitted.submissionId().toString();
        var itemId = f.items().get(0).id();
        var beforeCleanup = targetSnapshot();

        var unsupported = draftCleanup((draft, state) ->
                Optional.of(new Eligibility(2, draft, state.rowVersion(), Trigger.RESOLVED_SUBMISSION, Instant.EPOCH)));
        assertThat(unsupported.runBatch(UUID.randomUUID(), f.attempt(), 1).removed()).isZero();
        assertThat(presentDrafts()).containsExactly(itemId);
        assertRetainedEvidence(new LinkedHashMap<>(beforeCleanup));

        var createdAt = sql.queryForObject("""
                SELECT created_at FROM attempt_finalization_intent WHERE submission_id=UUID_TO_BIN(?)
                """, (row, index) -> row.getObject(1, LocalDateTime.class), submissionId);
        assertThat(sql.update("DELETE FROM attempt_finalization_intent WHERE submission_id=UUID_TO_BIN(?)",
                submissionId)).isOne();
        var supported = draftCleanupFor(Trigger.RESOLVED_SUBMISSION);
        assertThat(supported.runBatch(UUID.randomUUID(), f.attempt(), 1).removed()).isZero();
        assertThat(presentDrafts()).containsExactly(itemId);
        assertThat(count("attempt_accepted_response")).isOne();

        assertThat(sql.update("""
                INSERT INTO attempt_finalization_intent (submission_id, attempt_id, schema_version, created_at)
                SELECT id, attempt_id, 1, ? FROM attempt_submission WHERE id=UUID_TO_BIN(?)
                """, createdAt, submissionId)).isOne();
        assertThat(supported.runBatch(UUID.randomUUID(), f.attempt(), 1).removed()).isOne();
        assertThat(presentDrafts()).isEmpty();
        assertRetainedEvidence(beforeCleanup);
    }

    @Test void draftCleanupResumesAfterRollbackOfReachedDeleteAndCheckpoint() {
        var f = answerEditableSelection(editableFixture(false, new TimingPolicy(TimingMode.NONE), 3));
        var command = submit(f, "draft-cleanup-crash");
        var closed = submissions.submit(command);
        var beforeCleanup = new LinkedHashMap<>(targetSnapshot());
        var sweep = UUID.randomUUID();
        var checkpoints = new AtomicInteger();
        var deletes = new AtomicInteger();
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("DELETE FROM attempt_answer_draft\n"))
                deletes.incrementAndGet();
            if (statement.stripLeading().startsWith("UPDATE attempt_answer_draft_cleanup")
                    && checkpoints.incrementAndGet() == 2) {
                throw new SQLException("private-cleanup-fault", "08006");
            }
        };
        try {
            assertThatThrownBy(() -> draftCleanupFor(Trigger.RESOLVED_SUBMISSION).runBatch(sweep, f.attempt(), 3))
                    .isInstanceOfSatisfying(DraftCleanupService.Failure.class, failure -> {
                        assertThat(failure.reason()).isEqualTo(DraftCleanupService.Failure.Reason.UNAVAILABLE);
                        assertThat(failure.getCause()).isNull();
                    });
        } finally {
            observer().reset();
        }
        assertThat(checkpoints).hasValue(2);
        assertThat(deletes).hasValue(2);
        assertThat(count("attempt_answer_draft")).isEqualTo(2);
        assertThat(sql.queryForObject("SELECT removed_count FROM attempt_answer_draft_cleanup", Long.class)).isOne();
        assertThat(sql.queryForObject("SELECT examined_count FROM attempt_answer_draft_cleanup", Long.class)).isOne();
        var restarted = draftCleanupFor(Trigger.RESOLVED_SUBMISSION);
        var second = restarted.runBatch(sweep, f.attempt(), 1);
        assertThat(second.complete()).isFalse();
        assertThat(second.removed()).isEqualTo(2);
        var finished = restarted.runBatch(sweep, f.attempt(), 1);
        assertThat(finished.removed()).isEqualTo(3);
        assertThat(finished.examined()).isEqualTo(3);
        assertThat(finished.complete()).isTrue();
        assertThat(restarted.runBatch(sweep, f.attempt(), 1)).isEqualTo(finished);
        assertThat(count("attempt_answer_draft")).isZero();
        assertThat(submissions.submit(command).submissionId()).isEqualTo(closed.submissionId());
        assertRetainedEvidence(beforeCleanup);
    }

    @Test void draftCleanupCannotDeleteNewerDraftFromStaleScan() throws Exception {
        var f = fixture(false, 2, 0);
        var drafts = context.getBean(AnswerDraftStore.class);
        var ref = draftReference(f, 0);
        var first = drafts.save(ownerId, ref, 0, "{\"answer\":true}");
        drafts.save(ownerId, draftReference(f, 1), 0, "{\"answer\":true}");
        var older = draftCleanupFor(Trigger.ACCEPTED_RESPONSE);
        var sweep = UUID.randomUUID();
        var scanFinished = new CountDownLatch(1);
        var editCommitted = new CountDownLatch(1);
        var worker = Executors.newSingleThreadExecutor();
        try {
            var workerThread = new AtomicReference<Thread>();
            var locks = new AtomicInteger();
            observer().beforeSql = (statement, connection) -> {
                if (Thread.currentThread() == workerThread.get() && statement.contains("FROM attempt_lifecycle_state")
                        && statement.contains("FOR UPDATE") && locks.incrementAndGet() == 2) {
                    scanFinished.countDown();
                    await(editCommitted);
                }
            };
            var inProgress = worker.submit(() -> {
                workerThread.set(Thread.currentThread());
                return older.runBatch(sweep, f.attempt(), 2);
            });
            await(scanFinished);
            var updated = drafts.save(ownerId, ref, first.version(), "{\"answer\":false}");
            assertThat(updated.version()).isEqualTo(2);
            responses.accept(answer(f.attempt(), f.items().get(0), f.version(), "draft-cleanup-accepted"));
            editCommitted.countDown();

            var skipped = inProgress.get(20, TimeUnit.SECONDS);
            assertThat(skipped.examined()).isEqualTo(2);
            assertThat(skipped.removed()).isZero();
            assertThat(presentDrafts()).containsExactlyInAnyOrder(ref.formItemId(), f.items().get(1).id());
            assertThat(drafts.read(ownerId, ref)).get().extracting(AnswerDraft::version).isEqualTo(2L);
        } finally {
            editCommitted.countDown();
            worker.shutdownNow();
            assertThat(worker.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
            observer().reset();
        }
        var later = older.runBatch(UUID.randomUUID(), f.attempt(), 2);
        assertThat(later.removed()).isOne();
        assertThat(later.skipped()).isOne();
        assertThat(presentDrafts()).containsExactly(f.items().get(1).id());
        assertThat(count("attempt_accepted_response")).isOne();
    }

    @Test void draftCleanupCountsPeerRemovalAsSkipped() throws Exception {
        var f = answerEditableSelection(editableFixture(false, new TimingPolicy(TimingMode.NONE), 1));
        submissions.submit(submit(f, "draft-cleanup-concurrent-sweeps"));
        var before = targetSnapshot();
        var skippedCounter = metrics.counter("attempt.draft.cleanup", "outcome", "skipped");
        double skippedBefore = skippedCounter.count();
        var cleanup = draftCleanupFor(Trigger.RESOLVED_SUBMISSION);
        var scanned = new CountDownLatch(1);
        var peerCommitted = new CountDownLatch(1);
        var workerThread = new AtomicReference<Thread>();
        var locks = new AtomicInteger();
        var worker = Executors.newSingleThreadExecutor();
        try {
            observer().beforeSql = (statement, connection) -> {
                if (Thread.currentThread() == workerThread.get() && statement.contains("FROM attempt_lifecycle_state")
                        && statement.contains("FOR UPDATE") && locks.incrementAndGet() == 2) {
                    scanned.countDown();
                    await(peerCommitted);
                }
            };
            var sweepId = UUID.randomUUID();
            var stale = worker.submit(() -> {
                workerThread.set(Thread.currentThread());
                return cleanup.runBatch(sweepId, f.attempt(), 1);
            });
            await(scanned);
            var removed = cleanup.runBatch(UUID.randomUUID(), f.attempt(), 1);
            assertThat(removed.complete()).isTrue();
            assertThat(removed.removed()).isOne();
            assertThat(removed.skipped()).isZero();
            peerCommitted.countDown();

            var skipped = stale.get(20, TimeUnit.SECONDS);
            assertThat(skipped.complete()).isTrue();
            assertThat(skipped.examined()).isOne();
            assertThat(skipped.removed()).isZero();
            assertThat(skipped.skipped()).isOne();
            assertThat(cleanup.runBatch(sweepId, f.attempt(), 1)).isEqualTo(skipped);
            assertThat(skippedCounter.count()).isEqualTo(skippedBefore + 1);
            assertThat(presentDrafts()).isEmpty();
            assertRetainedEvidence(before);
        } finally {
            peerCommitted.countDown();
            worker.shutdownNow();
            assertThat(worker.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
            observer().reset();
        }
    }

    @Test void draftCleanupChecksAuthorityAndTransactionBeforeWork() {
        var f = editableFixture(false, new TimingPolicy(TimingMode.NONE), 1);
        var sweep = UUID.randomUUID();
        var authority = (DraftCleanupAuthority) (draft, state) -> Optional.empty();
        for (List<DraftCleanupAuthority> sources : List.of(List.<DraftCleanupAuthority>of(), List.of(authority, authority))) {
            assertThatThrownBy(() -> draftCleanup(sources).runBatch(sweep, f.attempt(), 1))
                    .isInstanceOfSatisfying(DraftCleanupService.Failure.class, failure ->
                            assertThat(failure.reason()).isEqualTo(DraftCleanupService.Failure.Reason.AUTHORITY_UNAVAILABLE));
        }
        tx.executeWithoutResult(status -> {
            observer().selects.clear();
            assertThatThrownBy(() -> draftCleanup(authority).runBatch(sweep, f.attempt(), 1))
                    .isInstanceOfSatisfying(DraftCleanupService.Failure.class, failure ->
                            assertThat(failure.reason()).isEqualTo(DraftCleanupService.Failure.Reason.CALLER_TRANSACTION));
            assertThat(observer().selects).isEmpty();
        });
        assertThat(count("attempt_answer_draft_cleanup")).isZero();
        assertThat(draftCleanup(authority).runBatch(sweep, f.attempt(), 1).complete()).isTrue();
        quizId = newQuiz();
        var another = editableFixture(false, new TimingPolicy(TimingMode.NONE), 1);
        assertThatThrownBy(() -> draftCleanup(authority).runBatch(sweep, another.attempt(), 1))
                .isInstanceOfSatisfying(DraftCleanupService.Failure.class, failure ->
                        assertThat(failure.reason()).isEqualTo(DraftCleanupService.Failure.Reason.CONFLICT));
    }

    @Test void draftCleanupReconcilesLostAcknowledgementAfterCommit() {
        var f = answerEditableSelection(editableFixture(false, new TimingPolicy(TimingMode.NONE), 1));
        submissions.submit(submit(f, "lost-cleanup-acknowledgement"));
        var sweep = UUID.randomUUID();
        var reachedCheckpoint = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("UPDATE attempt_answer_draft_cleanup")) {
                reachedCheckpoint.set(true);
                observer().failAfterCommit.set(true);
            }
        };
        try {
            assertThatThrownBy(() -> draftCleanupFor(Trigger.RESOLVED_SUBMISSION).runBatch(sweep, f.attempt(), 1))
                    .isInstanceOfSatisfying(DraftCleanupService.Failure.class, failure ->
                            assertThat(failure.reason()).isEqualTo(DraftCleanupService.Failure.Reason.UNAVAILABLE));
        } finally {
            observer().reset();
        }
        assertThat(reachedCheckpoint).isTrue();
        assertThat(count("attempt_answer_draft")).isZero();
        var replay = draftCleanup((draft, state) -> { throw new AssertionError("Completed sweep must not re-evaluate"); })
                .runBatch(sweep, f.attempt(), 1);
        assertThat(replay.complete()).isTrue();
        assertThat(replay.examined()).isOne();
        assertThat(replay.removed()).isOne();
        assertThat(count("attempt_accepted_response")).isOne();
    }

    @Test void draftCleanupReadsBoundedMetadataAcrossAttempts(TestReporter reporter) {
        var reads = new ArrayList<Integer>();
        var drafts = context.getBean(AnswerDraftStore.class);
        for (int size : List.of(2, 7)) {
            var attempts = new ArrayList<Fixture>();
            for (int parent = 0; parent < 3; parent++) {
                quizId = newQuiz();
                var f = fixture(false, size, 0);
                for (int item = 0; item < size; item++)
                    drafts.save(ownerId, draftReference(f, item), 0, "{\"answer\":true}");
                attempts.add(f);
            }
            observer().selects.clear();
            var cleanup = draftCleanupFor(Trigger.ACCEPTED_RESPONSE);
            for (var attempt : attempts) {
                var progress = cleanup.runBatch(UUID.randomUUID(), attempt.attempt(), 1);
                assertThat(progress.examined()).isOne();
                assertThat(progress.skipped()).isOne();
                assertThat(progress.complete()).isFalse();
            }
            var selects = List.copyOf(observer().selects);
            assertThat(selects.stream().filter(query -> query.contains("FROM attempt_answer_draft WHERE")))
                    .hasSize(3).allSatisfy(query ->
                            assertThat(query).contains("ORDER BY form_item_id LIMIT ?").doesNotContain("normalized_response"));
            assertThat(selects.stream().filter(query -> query.contains("FROM attempt_accepted_response")))
                    .hasSize(3).allSatisfy(query -> assertThat(query).doesNotContain("normalized_response"));
            reads.add(selects.size());
        }
        assertThat(reads.get(1)).isEqualTo(reads.get(0));
        reporter.publishEntry("draft-cleanup-three-attempts-2-vs-7-drafts-one-candidate", reads.toString());
    }

    private AnswerDraft.Reference draftReference(Fixture fixture, int itemIndex) {
        var item = fixture.items().get(itemIndex);
        return sql.queryForObject("""
                SELECT BIN_TO_UUID(i.form_id), BIN_TO_UUID(i.question_revision_id),
                       i.response_contract_id, i.response_contract_version
                FROM attempt_form_item_option_order i JOIN attempt_trace_stream t ON t.form_id=i.form_id
                WHERE t.attempt_id=UUID_TO_BIN(?) AND i.item_id=UUID_TO_BIN(?)
                """, (row, index) -> new AnswerDraft.Reference(fixture.attempt(), UUID.fromString(row.getString(1)),
                item.id(), UUID.fromString(row.getString(2)),
                new uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion(row.getString(3), row.getInt(4))),
                fixture.attempt().toString(), item.id().toString());
    }

    private List<UUID> presentDrafts() {
        return sql.query("SELECT BIN_TO_UUID(form_item_id) FROM attempt_answer_draft",
                (row, index) -> UUID.fromString(row.getString(1)));
    }

    private void assertRetainedEvidence(Map<String, List<String>> before) {
        var after = new LinkedHashMap<>(targetSnapshot());
        for (String table : List.of("attempt_answer_draft", "attempt_answer_draft_cleanup")) {
            before.remove(table);
            after.remove(table);
        }
        assertThat(after).isEqualTo(before);
    }

    private DraftCleanupService draftCleanupFor(Trigger trigger) {
        return draftCleanup((draft, attempt) -> Optional.of(new Eligibility(1, draft, attempt.rowVersion(), trigger, Instant.EPOCH)));
    }

    private DraftCleanupService draftCleanup(DraftCleanupAuthority authority) {
        return draftCleanup(List.of(authority));
    }

    private DraftCleanupService draftCleanup(List<DraftCleanupAuthority> authorities) {
        return new DraftCleanupServiceImpl(context.getBean(DraftCleanupRepository.class), lifecycle, authorities,
                context.getBean(Clock.class), metrics, manager);
    }

    private AutomaticResult assertEditableGrade(UUID submission, int earned, int possible, int accepted) {
        var grading = context.getBean(AutomaticResultService.class);
        assertThat(grading.pending(10)).containsExactly(submission);
        var grade = grading.finalizeSubmission(submission);
        assertThat(grade.score().earned()).isEqualTo(earned);
        assertThat(grade.score().possible()).isEqualTo(possible);
        assertThat(grade.items()).filteredOn(item -> item.responseId() != null).hasSize(accepted);
        assertThat(grade.items()).filteredOn(item -> item.responseId() == null)
                .hasSize(possible - accepted).allSatisfy(item -> assertThat(item.earned()).isZero());
        assertThat(grading.pending(10)).isEmpty();
        assertThat(grading.finalizeSubmission(submission)).isEqualTo(grade);
        assertThat(count("attempt_automatic_result")).isOne();
        assertThat(count("attempt_result_created")).isOne();
        return grade;
    }

    @ParameterizedTest @EnumSource(value = QuestionSelection.Strategy.class, names = {"MANUAL_SET", "RANDOM_COUNT", "RANDOM_PERCENTAGE"})
    void editableSelectedFormGradesOnlyDeliveredItems(QuestionSelection.Strategy strategy) {
        boolean timed = strategy == QuestionSelection.Strategy.RANDOM_PERCENTAGE;
        var timing = timed ? new TimingPolicy(TimingMode.TOTAL_ATTEMPT, Duration.ofMinutes(30), null)
                : new TimingPolicy(TimingMode.NONE);
        var f = editableFixture(true, timing, 3, bank -> switch (strategy) {
            case MANUAL_SET -> QuestionSelection.Configuration.manualSet(List.of(bank.get(2), bank.get(0)));
            case RANDOM_COUNT -> QuestionSelection.Configuration.randomCount(2);
            case RANDOM_PERCENTAGE -> QuestionSelection.Configuration.randomPercentage(5_000);
            case ALL, STRATIFIED -> throw new AssertionError("Expected one of the original selected strategies");
        });
        assertThat(f.items()).hasSize(2);
        var ready = answerEditableSelection(f);
        UUID submissionId;
        if (timed) {
            var deadline = effective(f.attempt());
            expiryClock().now = deadline;
            var expired = expiry().expire(f.attempt());
            assertExpiry(f.attempt(), deadline, 2, 0);
            assertThat(restartedExpiry().expire(f.attempt()).acknowledgement()).isEqualTo(expired.acknowledgement());
            submissionId = expired.acknowledgement().resultId();
        } else {
            var command = submit(ready, "selected-close");
            submissionId = submissions.submit(command).submissionId();
            assertThat(recreated().submit(command).submissionId()).isEqualTo(submissionId);
        }
        var result = assertEditableGrade(submissionId, 2, 2, 2);
        assertThat(result.items()).extracting(AutomaticResult.Item::formItemId)
                .containsExactlyElementsOf(f.items().stream().map(ParticipantForm.Item::id).toList());
    }

    @ParameterizedTest @ValueSource(strings = {"missing-selection", "different-selection", "wrong-candidate-count", "invalid-fingerprint"})
    void editableSelectedGradingRejectsDamagedEvidenceAndCanRetry(String fault) {
        var f = editableFixture(true, new TimingPolicy(TimingMode.NONE), 3,
                bank -> QuestionSelection.Configuration.randomCount(2));
        var submissionId = submissions.submit(submit(answerEditableSelection(f), "selected-close")).submissionId();
        var form = sql.queryForObject("SELECT BIN_TO_UUID(form_id) FROM attempt_submission", String.class);
        var original = sql.queryForObject("SELECT evidence_json FROM attempt_form_selection WHERE form_id=UUID_TO_BIN(?)",
                String.class, form);
        var originalFingerprint = sql.queryForObject(
                "SELECT HEX(form_fingerprint) FROM attempt_form_option_order WHERE form_id=UUID_TO_BIN(?)", String.class, form);
        switch (fault) {
            case "missing-selection" ->
                    assertThat(sql.update("DELETE FROM attempt_form_selection WHERE form_id=UUID_TO_BIN(?)", form)).isOne();
            case "different-selection", "wrong-candidate-count" -> {
                var saved = SelectionEvidenceJson.decode(original);
                var random = saved.random();
                boolean wrongCount = fault.equals("wrong-candidate-count");
                var changed = new QuestionSelection.Evidence(saved.version(), saved.inputVersion(), saved.quizRevisionId(),
                        saved.revisionSchemaVersion(),
                        wrongCount ? saved.configuration() : QuestionSelection.Configuration.randomPercentage(5_000),
                        new QuestionSelection.RandomEvidence(random.version(), random.context(), random.keyVersion(),
                                random.seedFingerprint(), wrongCount ? 4 : random.candidateCount(), random.selectedCount()));
                assertThat(sql.update("UPDATE attempt_form_selection SET evidence_json=? WHERE form_id=UUID_TO_BIN(?)",
                        SelectionEvidenceJson.encode(changed), form)).isOne();
            }
            case "invalid-fingerprint" -> assertThat(sql.update("""
                    UPDATE attempt_form_option_order SET form_fingerprint=UNHEX(REPEAT('00', 32)) WHERE form_id=UUID_TO_BIN(?)
                    """, form)).isOne();
            default -> throw new AssertionError(fault);
        }
        var grading = context.getBean(AutomaticResultService.class);
        for (int retry = 0; retry < 2; retry++)
            assertThatThrownBy(() -> grading.finalizeSubmission(submissionId)).isInstanceOfSatisfying(
                    AutomaticResultException.class, failure -> assertThat(failure.reason()).isEqualTo(AutomaticResultException.Reason.CORRUPT));
        assertThat(grading.pending(10)).containsExactly(submissionId);
        assertThat(count("attempt_automatic_result")).isZero();
        assertThat(count("attempt_result_created")).isZero();
        sql.update("""
                INSERT INTO attempt_form_selection (form_id, evidence_json) VALUES (UUID_TO_BIN(?), ?)
                ON DUPLICATE KEY UPDATE evidence_json=?
                """, form, original, original);
        sql.update("UPDATE attempt_form_option_order SET form_fingerprint=UNHEX(?) WHERE form_id=UUID_TO_BIN(?)",
                originalFingerprint, form);
        assertEditableGrade(submissionId, 2, 2, 2);
    }

    @Test void editableSelectedGradingHasBoundedReadsAcrossMultipleForms(TestReporter reporter) {
        var counts = new ArrayList<Integer>();
        var grading = context.getBean(AutomaticResultService.class);
        for (int size : List.of(2, 7)) {
            var submissionsToGrade = new ArrayList<UUID>();
            for (int parent = 0; parent < 3; parent++) {
                quizId = newQuiz();
                var f = editableFixture(true, new TimingPolicy(TimingMode.NONE), size + 1,
                        bank -> QuestionSelection.Configuration.randomCount(size));
                submissionsToGrade.add(submissions.submit(submit(answerEditableSelection(f), "count-" + size + "-" + parent)).submissionId());
            }
            observer().selects.clear();
            for (UUID submission : submissionsToGrade)
                assertThat(grading.finalizeSubmission(submission).score().possible()).isEqualTo(size);
            var queries = List.copyOf(observer().selects);
            assertThat(queries.stream().filter(q -> q.contains("FROM attempt_form_selection")))
                    .hasSize(3).allSatisfy(q -> assertThat(q).doesNotContain("FOR SHARE", "FOR UPDATE"));
            counts.add(queries.size());
        }
        assertThat(counts.get(1)).isEqualTo(counts.get(0));
        reporter.publishEntry("editable-selected-grading-three-forms-2-vs-7", counts.toString());
    }

    private Fixture answerEditableSelection(Fixture f) {
        long version = f.version();
        for (int index = 0; index < f.items().size(); index++) {
            version = editableCommand(f, index, version, 0, f.attempt() + "-selected-answer-" + index,
                    DraftCommandService.Intent.SAVE_EDITABLE, true).stateVersion();
        }
        return new Fixture(f.attempt(), f.items(), version);
    }

    @Test void editableEmptyMarkAndDeletionRetainTheVersionNeededForResume() {
        var f = editableFixture(false, new TimingPolicy(TimingMode.NONE), 1);
        var commands = context.getBean(DraftCommandService.class);
        var item = f.items().get(0).id();
        var mark = commands.execute(new DraftCommandService.Command(AttemptCommands.Type.SAVE_DRAFT, f.attempt(), item, 1, 0,
                CommandReceipt.Key.from("empty-mark"), null, null, DraftCommandService.Intent.MARK_PENDING_CONFIRMATION));
        var restored = commands.readEditable(f.attempt()).items().get(0);
        assertThat(restored.intent().name()).isEqualTo("PENDING_CONFIRMATION");
        assertThat(restored.response()).isNull();
        assertThat(restored.draftVersion()).isOne();
        assertThatThrownBy(() -> commands.execute(new DraftCommandService.Command(
                AttemptCommands.Type.SAVE_DRAFT, f.attempt(), item, mark.stateVersion(), mark.draftVersion(),
                CommandReceipt.Key.from("empty-confirm"), null, null, DraftCommandService.Intent.CONFIRM_PROPOSAL)))
                .isInstanceOfSatisfying(uk.gegc.quizmaker.features.attempt.domain.model.draft.DraftCommandException.class,
                        failure -> assertThat(failure.reason().name()).isEqualTo("CONFLICT"));

        var deleted = commands.execute(new DraftCommandService.Command(AttemptCommands.Type.DELETE_DRAFT, f.attempt(), item,
                mark.stateVersion(), mark.draftVersion(), CommandReceipt.Key.from("clear"), null, null));
        var empty = commands.readEditable(f.attempt()).items().get(0);
        assertThat(empty.intent()).isNull();
        assertThat(empty.draftVersion()).isEqualTo(2);
        assertThat(editableCommand(f, 0, deleted.stateVersion(), empty.draftVersion(), "new-answer",
                DraftCommandService.Intent.SAVE_EDITABLE, true).draftVersion()).isEqualTo(3);
        assertThat(count("attempt_accepted_response")).isZero();
    }

    @ParameterizedTest @ValueSource(ints = {3, 8})
    void editableFinalizationRollsBackAfterRealInserts(int checkpoint) {
        var f = editableFixture(false, new TimingPolicy(TimingMode.NONE), 10);
        long version = seedEditable(f, 8);
        var c = new AttemptSubmissionService.Command(f.attempt(), version, true, CommandReceipt.Key.from("close-with-fault"));
        var before = targetSnapshot();
        var inserted = new AtomicInteger();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_accepted_response") && inserted.incrementAndGet() == checkpoint)
                throw new SQLException("synthetic editable finalization failure", "08006");
        };
        try { reject(submissions, c, "UNAVAILABLE"); }
        finally { observer().reset(); }
        assertThat(inserted).hasValue(checkpoint);
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(context.getBean(DraftCommandService.class).readEditable(f.attempt()).items()).hasSize(10);
        var done = recreated().submit(c);
        assertThat(recreated().submit(c).submissionId()).isEqualTo(done.submissionId());
        assertThat(count("attempt_accepted_response")).isEqualTo(8);
        assertThat(count("attempt_finalization_intent")).isEqualTo(1);
        assertThat(sql.queryForObject("SELECT unanswered_count FROM attempt_submission", Integer.class)).isEqualTo(2);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void editableCloseAndEditSerializeAcrossIndependentTransactions(boolean editFirst) throws Exception {
        var f = editableFixture(false, new TimingPolicy(TimingMode.NONE), 1);
        long version = editableCommand(f, 0, 1, 0, "seed", DraftCommandService.Intent.SAVE_EDITABLE, true).stateVersion();
        var close = new AttemptSubmissionService.Command(f.attempt(), version, true, CommandReceipt.Key.from("close"));
        var draftCommands = context.getBean(DraftCommandService.class);
        var edit = new DraftCommandService.Command(AttemptCommands.Type.SAVE_DRAFT, f.attempt(), f.items().get(0).id(), version,
                1, CommandReceipt.Key.from("edit"), QuestionType.TRUE_FALSE, json.createObjectNode().put("answer", false),
                DraftCommandService.Intent.SAVE_EDITABLE);
        Runnable rejectLoser = editFirst ? () -> reject(submissions, close, "STALE")
                : () -> assertThatThrownBy(() -> draftCommands.execute(edit)).isInstanceOfSatisfying(
                        DraftCommandException.class, failure -> assertThat(failure.reason()).isEqualTo(DraftCommandException.Reason.INACTIVE));
        long receiptsBeforeRace = count("attempt_command_receipt");
        var holderWrote = new CountDownLatch(1);
        var peerReached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> {
                authenticate(username);
                try {
                    return tx.execute(s -> {
                        var result = editFirst ? draftCommands.execute(edit) : submissions.submit(close);
                        holderWrote.countDown();
                        await(release);
                        return result;
                    });
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            await(holderWrote);
            observer().beforeSql = (statement, connection) -> {
                if (statement.contains("FROM attempt_lifecycle_state") && statement.contains("FOR UPDATE")) peerReached.countDown();
            };
            var second = pool.submit(() -> {
                authenticate(username);
                try {
                    rejectLoser.run();
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            await(peerReached);
            assertThat(second.isDone()).isFalse();
            release.countDown();
            var winner = first.get(20, TimeUnit.SECONDS);
            second.get(20, TimeUnit.SECONDS);
            assertThat(count("attempt_command_receipt")).isEqualTo(receiptsBeforeRace + 1);
            var committedWinner = targetSnapshot();
            rejectLoser.run();
            assertThat(targetSnapshot()).isEqualTo(committedWinner);
            var committedClose = close;
            if (editFirst) {
                var edited = (DraftCommandService.Result) winner;
                assertThat(draftCommands.execute(edit).replayed()).isTrue();
                committedClose = new AttemptSubmissionService.Command(f.attempt(), edited.stateVersion(), true, CommandReceipt.Key.from("fresh-close"));
            }
            var accepted = submissions.submit(committedClose);
            assertThat(submissions.submit(committedClose).submissionId()).isEqualTo(accepted.submissionId());
            assertThat(count("attempt_accepted_response")).isOne();
            assertThat(count("attempt_finalization_intent")).isOne();
            assertThat(sql.queryForObject("SELECT JSON_UNQUOTE(JSON_EXTRACT(normalized_response,'$.answer')) FROM attempt_accepted_response",
                    String.class)).isEqualTo(Boolean.toString(!editFirst));
        } finally {
            release.countDown();
            pool.shutdownNow();
            observer().reset();
        }
    }

    @Test void editableReadAndCloseHaveBoundedSelectsAcrossMultipleForms(TestReporter reporter) {
        var readCounts = new ArrayList<Integer>();
        var closeCounts = new ArrayList<Integer>();
        var commands = context.getBean(DraftCommandService.class);
        for (int size : List.of(2, 12)) {
            var fixtures = new ArrayList<Fixture>();
            var versions = new ArrayList<Long>();
            for (int parent = 0; parent < 3; parent++) {
                quizId = newQuiz();
                var f = editableFixture(false, new TimingPolicy(TimingMode.NONE), size);
                fixtures.add(f);
                versions.add(seedEditable(f, size - 1));
            }
            observer().selects.clear();
            fixtures.forEach(f -> assertThat(commands.readEditable(f.attempt()).items()).hasSize(size));
            readCounts.add(observer().selects.size());
            assertThat(observer().selects.stream().filter(q -> q.contains("FROM attempt_answer_draft"))).hasSize(6);
            observer().selects.clear();
            for (int parent = 0; parent < fixtures.size(); parent++) {
                var f = fixtures.get(parent);
                submissions.submit(new AttemptSubmissionService.Command(f.attempt(), versions.get(parent),
                        true, CommandReceipt.Key.from("bounded-" + size + "-" + parent)));
            }
            closeCounts.add(observer().selects.size());
            assertThat(observer().selects.stream().filter(q -> q.contains("FROM attempt_answer_draft"))).hasSize(3);
        }
        assertThat(readCounts.get(1)).isEqualTo(readCounts.get(0));
        assertThat(closeCounts.get(1)).isEqualTo(closeCounts.get(0));
        reporter.publishEntry("editable-read-and-close-three-forms-2-vs-12", readCounts + "/" + closeCounts);
    }

    private Fixture editableFixture(boolean requireAll, TimingPolicy timing, int size) {
        return editableFixture(requireAll, timing, size, bank -> QuestionSelection.Configuration.all());
    }

    private Fixture editableFixture(boolean requireAll, TimingPolicy timing, int size,
                                    Function<List<UUID>, QuestionSelection.Configuration> selection) {
        var revision = publish(0, IntStream.range(0, size).mapToObj(i -> draft(QuestionType.TRUE_FALSE)).toList());
        binding.bind(quizId, revision);
        var bank = context.getBean(QuizRevisionRepository.class).findById(ownerId, revision).orElseThrow().items().stream()
                .map(item -> item.id()).toList();
        var start = starts.start(new AttemptStartService.Command(1, quizId,
                new ContentPolicy(revision, 1, FormMode.PRECOMPUTED, SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED),
                1, CommandReceipt.Key.from("start-" + UUID.randomUUID()), BuiltInPracticePreset.REFERENCE,
                LegacyPracticeRequest.LaunchContext.ORDINARY, "ALL_AT_ONCE", AnswerOrder.AUTHORED, true,
                new NavigationPolicy(NavigationMode.FREE), DeliveryMode.ALL_AT_ONCE,
                selection.apply(bank),
                new AttemptLimitPolicy(AttemptLimitMode.UNLIMITED), timing, new AttemptStartService.EditableConfiguration(requireAll)));
        return new Fixture(start.attemptId(), delivery.read(start.attemptId()).form().items(), start.stateVersion());
    }

    private long seedEditable(Fixture f, int ordinary) {
        long version = f.version();
        for (int index = 0; index < ordinary; index++)
            version = editableCommand(f, index, version, 0, "ordinary-" + UUID.randomUUID(),
                    DraftCommandService.Intent.SAVE_EDITABLE, true).stateVersion();
        return editableCommand(f, ordinary, version, 0, "pending-" + UUID.randomUUID(),
                DraftCommandService.Intent.MARK_PENDING_CONFIRMATION, true).stateVersion();
    }

    private DraftCommandService.Result editableCommand(Fixture f, int item, long version, long draftVersion, String key,
                                                       DraftCommandService.Intent intent, boolean answer) {
        return context.getBean(DraftCommandService.class).execute(new DraftCommandService.Command(
                AttemptCommands.Type.SAVE_DRAFT, f.attempt(), f.items().get(item).id(), version, draftVersion,
                CommandReceipt.Key.from(key), QuestionType.TRUE_FALSE, json.createObjectNode().put("answer", answer), intent));
    }

    private ObjectNode editableBody(long version, long draftVersion, String intent, Boolean answer) {
        var body = json.createObjectNode().put("expectedStateVersion", version).put("expectedDraftVersion", draftVersion).put("intent", intent);
        if (answer != null) body.putObject("response").put("type", "TRUE_FALSE").put("answer", answer);
        return body;
    }

    private RequestBuilder putDraft(String path, String key, JsonNode body) {
        return putDraft(path, key, body.toString());
    }

    private RequestBuilder putDraft(String path, String key, String body) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(path)
                .header("Idempotency-Key", key).contentType("application/json").content(body);
    }

    @Test void optionalMetricFailureDoesNotChangeCommittedSubmission() {
        var f = fixture(false, 10, 8);
        // Isolate the fault from timers recorded by earlier successful tests.
        var isolated = new SimpleMeterRegistry();
        try {
            isolated.counter("quizmaker.attempt.submission", "version", "1", "outcome", "submitted");
            var service = recreated(isolated);
            var result = service.submit(submit(f, "submit"));
            assertThat(result.replayed()).isFalse(); assertThat(count("attempt_finalization_intent")).isEqualTo(1);
            assertThat(service.submit(submit(f, "submit")).submissionId()).isEqualTo(result.submissionId());
        } finally { isolated.close(); }
    }

    @Test void realHttpSubmissionReportsMissingItemsThenSucceedsThroughTheSameService() throws Exception {
        var f = fixture(true, 10, 8);
        var converters = new ArrayList<org.springframework.http.converter.HttpMessageConverter<?>>(List.of(
                new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter()));
        new uk.gegc.quizmaker.features.attempt.api.AttemptSubmissionJsonConfig().extendMessageConverters(converters);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                new uk.gegc.quizmaker.features.attempt.api.AttemptSubmissionController(submissions,
                        java.util.Optional.empty(), validator, java.util.Optional.empty(), false))
                .setControllerAdvice(new uk.gegc.quizmaker.features.attempt.api.AttemptSubmissionErrorHandler())
                .setMessageConverters(converters.toArray(org.springframework.http.converter.HttpMessageConverter[]::new)).build();
        var path = "/api/v2/attempts/" + f.attempt() + "/submit";
        var body = json.createObjectNode().put("expectedStateVersion", 9).put("completionConfirmed", true);
        var before = targetSnapshot();
        String result = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                .header("Idempotency-Key", "http-submit").contentType("application/json").content(body.toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnprocessableEntity())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("SUBMISSION_INCOMPLETE"))
                .andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(result).path("missingFormItemIds")).hasSize(2);
        assertThat(targetSnapshot()).isEqualTo(before);
        responses.accept(answer(f.attempt(), f.items().get(8), 9, "ninth"));
        responses.accept(answer(f.attempt(), f.items().get(9), 10, "tenth")); body.put("expectedStateVersion", 11);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                .header("Idempotency-Key", "http-submit").contentType("application/json").content(body.toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.stateVersion").value(12));
        assertThat(count("attempt_finalization_intent")).isEqualTo(1);
    }

    @ParameterizedTest @CsvSource({"1213,RETRYABLE", "1205,IN_PROGRESS", "0,UNAVAILABLE"})
    void nestedReadsPreserveDatabaseFailureClassificationAndAllowExactRetry(int code, String reason) {
        var f = fixture(false, 10, 8); var c = submit(f, "submit"); var before = targetSnapshot(); var reached = new AtomicInteger();
        observer().beforeSql = (statement, connection) -> {
            if (statement.startsWith("SELECT locked.id FROM (")) {
                reached.incrementAndGet(); throw new SQLException("private-read-marker", code == 1213 ? "40001" : "HY000", code);
            }
        };
        reject(submissions, c, reason); assertThat(reached).hasValue(1); observer().reset();
        assertThat(targetSnapshot()).isEqualTo(before); assertThat(recreated().submit(c).replayed()).isFalse();
    }

    @Test void submissionReadsHaveBoundedQueryCountAcrossMultipleParentsAndLargerForms(TestReporter reporter) {
        var measured = new ArrayList<Integer>();
        for (int size : List.of(1, 20)) {
            var commands = new ArrayList<AttemptSubmissionService.Command>();
            for (int parent = 0; parent < 3; parent++) { quizId = newQuiz(); commands.add(submit(fixture(false, size, size), "submit-" + UUID.randomUUID())); }
            observer().selects.clear(); commands.forEach(submissions::submit); measured.add(observer().selects.size());
            assertThat(observer().selects.stream().filter(q -> q.contains("FROM attempt_accepted_response")))
                    .hasSize(3).noneMatch(q -> q.contains("normalized_response"));
        }
        assertThat(measured.get(0)).isPositive(); assertThat(measured.get(1)).isEqualTo(measured.get(0));
        reporter.publishEntry("submission-selects-three-parents-1-vs-20-items", measured.toString());
    }

    @ParameterizedTest @ValueSource(ints = {2})
    void rcCallerUsesCurrentAcceptedSetAndVersion(int isolation) throws Exception {
        var f = fixture(false, 10, 8); var snapshot = new CountDownLatch(1); var changed = new CountDownLatch(1);
        var workers = Executors.newSingleThreadExecutor();
        try {
            var result = workers.submit(() -> {
                authenticate(username); var transaction = new TransactionTemplate(manager); transaction.setIsolationLevel(isolation);
                try { return transaction.execute(s -> {
                    assertThat(sql.queryForObject("SELECT row_version FROM attempt_lifecycle_state", Long.class)).isEqualTo(9);
                    snapshot.countDown(); await(changed);
                    return submissions.submit(submit(new Fixture(f.attempt(), f.items(), 10), "submit"));
                }); } finally { SecurityContextHolder.clearContext(); }
            });
            await(snapshot); responses.accept(answer(f.attempt(), f.items().get(8), 9, "ninth")); changed.countDown();
            assertThat(result.get(20, TimeUnit.SECONDS).stateVersion()).isEqualTo(11);
            assertThat(sql.queryForObject("SELECT accepted_count FROM attempt_submission", Integer.class)).isEqualTo(9);
        } finally { changed.countDown(); workers.shutdownNow(); assertThat(workers.awaitTermination(15, TimeUnit.SECONDS)).isTrue(); }
    }

    @ParameterizedTest @CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void closedScopeContractPreservesRealEightAnswersAndOnlyOpenScopeCanBlock(boolean all, boolean closed) {
        var f = fixture(all, 10, 8); var before = targetSnapshot();
        // Captured authoritative scope contract, not evidence of a section/timer runtime writer.
        var result = internalFinish(f, closed, false, false);
        if (all && !closed) {
            assertThat(result).isEqualTo(AttemptSubmissionException.Reason.INCOMPLETE);
            assertThat(targetSnapshot()).isEqualTo(before);
        } else {
            assertThat(result).isInstanceOf(CommandReceipt.Result.class);
            assertThat(sql.queryForMap("SELECT accepted_count,unanswered_count FROM attempt_submission"))
                    .containsEntry("accepted_count", 8).containsEntry("unanswered_count", 2);
            assertThat(count("attempt_accepted_response")).isEqualTo(8);
        }
    }

    @ParameterizedTest @CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void finalizerContractDoubleProvesOrchestrationAndFailureRollbackOnly(boolean all, boolean fail) {
        var f = fixture(all, 10, 0);
        UUID attempt = f.attempt();
        // #834's contract represents provisional activity. No fake accepted inserts are claimed.
        tx.executeWithoutResult(s -> lifecycle.save(attempt, 1, new AttemptLifecycle.State(1,
                AttemptLifecycle.Execution.IN_PROGRESS, AttemptLifecycle.AnswerCollection.IN_PROGRESS)));
        f = new Fixture(f.attempt(), f.items(), 2); var before = targetSnapshot();
        Object result = internalFinish(f, false, true, fail);
        if (all || fail) {
            assertThat(result).isEqualTo(all
                    ? AttemptSubmissionException.Reason.INCOMPLETE
                    : AttemptSubmissionException.Reason.UNAVAILABLE);
            assertThat(targetSnapshot()).isEqualTo(before);
        } else {
            assertThat(result).isInstanceOf(CommandReceipt.Result.class);
            assertThat(count("attempt_finalization_intent")).isEqualTo(1);
            assertThat(count("attempt_accepted_response")).isZero(); // Contract double is NOT conversion evidence.
        }
    }

    private Object internalFinish(Fixture f, boolean closed, boolean editable, boolean fail) {
        var called = new AtomicBoolean(); var receipts = context.getBean(CommandReceiptService.class);
        var failure = new AtomicReference<AttemptSubmissionException.Reason>();
        var fake = new SubmissionResponseFinalizer() {
            public Prepared prepare(AttemptReadFactsService.Facts saved, boolean confirmed) {
                throw new AssertionError("The version-bound prepared contract is supplied below");
            }
            public void finalizeResponses(Prepared prepared, CompletionFacts.Plan plan, Instant deadline) {
                called.set(true);
                assertThat(plan.finalizeItems()).hasSize(editable ? 8 : 0);
                assertThat(plan.unansweredItems()).containsExactly(f.items().get(8).id(), f.items().get(9).id());
                if (fail) throw new AttemptSubmissionException(
                        AttemptSubmissionException.Reason.UNAVAILABLE);
            }
        };
        var writer = new AttemptTerminalSubmissionImpl(lifecycle, fake, context.getBean(ExecutionTraceService.class),
                context.getBean(AttemptSubmissionRepository.class));
        var request = new CommandReceipt.Request(1, ownerId, f.attempt(),
                AttemptCommands.Type.SUBMIT_ATTEMPT, f.attempt(), f.version(),
                CommandReceipt.Key.from("internal"), CanonicalCommandInput.fingerprint(1, json.createObjectNode()));
        try {
            var result = receipts.execute(request, () -> { lifecycle.lock(f.attempt()); access.requireAccess(f.attempt(), AttemptAccessService.Operation.ANSWER); }, id -> {
                var saved = facts.read(f.attempt(), AttemptReadFactsService.Purpose.SUBMIT_ATTEMPT);
                var items = IntStream.range(0, 10).mapToObj(n -> new CompletionFacts.Item(
                        f.items().get(n).id(), n < 8 ? editable
                        ? CompletionFacts.ResponseState.EDITABLE
                        : CompletionFacts.ResponseState.ACCEPTED
                        : n == 8 ? CompletionFacts.ResponseState.PENDING_CONFIRMATION
                        : CompletionFacts.ResponseState.EMPTY,
                        closed && n >= 8 ? CompletionFacts.Scope.PERMANENTLY_CLOSED
                        : CompletionFacts.Scope.APPLICABLE)).toList();
                try { return writer.finish(saved, f.version(), id, new SubmissionResponseFinalizer.Prepared(new CompletionFacts(1,
                        editable ? CompletionFacts.FinalizationMode.EDIT_UNTIL_ATTEMPT_SUBMISSION
                        : CompletionFacts.FinalizationMode.LOCK_ON_ACCEPTANCE,
                        saved.policy().submission().requireAllAnswers(), true, items), Map.of())); }
                catch (AttemptSubmissionException ex) { failure.set(ex.reason()); throw ex; }
            });
            assertThat(called).isTrue(); return result;
        } catch (uk.gegc.quizmaker.features.attempt.domain.model.receipt.ReceiptException rejected) {
            assertThat(rejected.reason()).isEqualTo(uk.gegc.quizmaker.features.attempt.domain.model.receipt.ReceiptException.Reason.COMMAND_DENIED);
            // The public service restores the original bounded domain reason; this direct
            // receipt/kernel fixture observes the same write/rollback with local classification.
            var all = tx.execute(s -> facts.read(f.attempt(), AttemptReadFactsService.Purpose.SUBMIT_ATTEMPT).policy().submission().requireAllAnswers());
            assertThat(called.get()).isEqualTo(!all || closed);
            assertThat(failure.get()).isNotNull();
            return failure.get();
        }
    }

    private long count(String table) { return tx.execute(s -> sql.queryForObject("SELECT COUNT(*) FROM " + table, Long.class)); }
    private void rejected(ResponseAcceptanceService.Command c, String reason) {
        assertThatThrownBy(() -> responses.accept(c)).isInstanceOfSatisfying(ResponseAcceptanceException.class,
                ex -> assertThat(ex.reason().name()).isEqualTo(reason)).hasNoCause();
    }
    private ResponseAcceptanceService.Command answer(UUID attempt, ParticipantForm.Item item, long version, String key) {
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
        try { if (!latch.await(10, TimeUnit.SECONDS)) throw new AssertionError("Test barrier timeout"); }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new AssertionError(failure); }
    }


    private UUID draft(QuestionType type) {
        return tx.execute(s -> {
            var q = new Question(); q.setType(type); q.setDifficulty(Difficulty.EASY); q.setQuestionText("Frozen " + type);
            var content = (ObjectNode) QuestionContracts.example(type, QuestionContracts.View.AUTHOR);
            if (type == QuestionType.FILL_GAP)
                content.putArray("options").add("Paris").add("Rome").add("London").add("Berlin").add("Madrid").add("Lisbon").add("Vienna");
            q.setContent(content.toString()); q.setExplanation("protected-explanation");
            q.establishSourceOwner(ownerId); q.setQuizId(new ArrayList<>(List.of(quizzes.findById(quizId).orElseThrow())));
            return questions.saveAndFlush(q).getId();
        });
    }
    private UUID publish(long version, List<UUID> order) { return publications.publish(new Command(1, quizId, UUID.randomUUID(), version, order)).publication().revision().id(); }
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

    private UUID newQuiz() {
        return tx.execute(s -> {
            var category = new Category(); category.setName("acceptance-" + UUID.randomUUID()); categories.saveAndFlush(category);
            var quiz = new Quiz(); quiz.setCreator(users.findById(ownerId).orElseThrow()); quiz.setCategory(category);
            quiz.setTitle("Start fixture " + UUID.randomUUID()); quiz.setDescription("Synthetic source"); quiz.setDifficulty(Difficulty.EASY);
            quiz.setStatus(QuizStatus.DRAFT); quiz.setVisibility(Visibility.PRIVATE); quiz.setEstimatedTime(5);
            quiz.setIsTimerEnabled(false); quiz.setIsRepetitionEnabled(false);
            return quizzes.saveAndFlush(quiz).getId();
        });
    }
    @Test void timedSubmissionAtDeadlineCannotCreateTerminalFactsButEarlierSubmissionAndReplaySucceed() {
        var fixture=fixture(false,2,1,new TimingPolicy(TimingMode.TOTAL_ATTEMPT,Duration.ofMinutes(30),null));
        var clock=(AdjustableClock)context.getBean(Clock.class); Instant deadline=clock.now.plusSeconds(1800);
        var command=new AttemptSubmissionService.Command(fixture.attempt(),fixture.version(),true,CommandReceipt.Key.from("timed-submit"));
        clock.now=deadline;
        assertThatThrownBy(() -> submissions.submit(command)).isInstanceOfSatisfying(AttemptSubmissionException.class,e -> assertThat(e.reason().name()).isEqualTo("INACTIVE"));
        assertThat(count("attempt_submission")).isZero(); assertThat(count("attempt_accepted_response")).isEqualTo(1);
        clock.now=deadline.minusNanos(1000); var success=submissions.submit(command);
        assertThat(success.replayed()).isFalse(); assertThat(count("attempt_submission")).isEqualTo(1);
        clock.now=deadline.plusSeconds(10); assertThat(submissions.submit(command).replayed()).isTrue();
        assertThat(count("attempt_submission")).isEqualTo(1); assertThat(count("attempt_finalization_intent")).isEqualTo(1);
    }

    private AdjustableClock expiryClock() { return (AdjustableClock)context.getBean(Clock.class); }
    private AttemptExpiryService expiry() { return context.getBean(AttemptExpiryService.class); }
    private AttemptExpiryService expiry(AttemptExpiryFactsService reader, SubmissionResponseFinalizer responseFinalizer, AttemptTerminalSubmission writer) {
        return new AttemptExpiryServiceImpl(context.getBean(AttemptExpiryRepository.class), context.getBean(AttemptAccessRepository.class),
                lifecycle,reader,responseFinalizer,writer,context.getBean(
                        uk.gegc.quizmaker.features.attempt.application.SectionProgressService.class),expiryClock(),metrics,manager);
    }
    private AttemptExpiryService restartedExpiry() {
        return expiry(context.getBean(AttemptExpiryFactsService.class),finalizer,terminal);
    }
    private Fixture timedFixture(boolean all, int size, int answered) {
        return fixture(all,size,answered,new TimingPolicy(TimingMode.TOTAL_ATTEMPT,Duration.ofMinutes(30),null));
    }

    @Test void participantDetailsProjectVoluntarySubmissionWithOneIndexedReadPerAttempt() throws Exception {
        var mvc = assessedParticipantHttp();
        var small = fixture(false, 2, 1);
        var active = http(mvc, get("/api/v2/attempts/{id}", small.attempt()), 200);
        assertThat(active.path("execution").asText()).isEqualTo("IN_PROGRESS");
        assertThat(active.path("legacyStatus").asText()).isEqualTo("IN_PROGRESS");
        submissions.submit(submit(small, "voluntary-small"));
        quizId = newQuiz();
        var large = fixture(false, 12, 1);
        var completed = submissions.submit(submit(large, "voluntary-large"));
        var before = targetSnapshot();
        var statements = new ArrayList<Integer>();
        for (var fixture : List.of(small, large)) {
            observer().reset();
            var details = http(mvc, get("/api/v2/attempts/{id}", fixture.attempt()), 200);
            assertThat(details.path("execution").asText()).isEqualTo("SUBMITTED");
            assertThat(details.path("legacyStatus").asText()).isEqualTo("COMPLETED");
            assertThat(details.has("result")).isFalse();
            assertThat(observer().selects.stream().filter(AttemptSubmissionMySqlIntegrationTest::compatibilityLookup))
                    .singleElement().satisfies(statement -> assertThat(statement).doesNotContain("FOR SHARE", "FOR UPDATE"));
            statements.add(observer().selects.size());
        }
        assertThat(statements.get(1)).isEqualTo(statements.get(0));
        assertThat(targetSnapshot()).isEqualTo(before);

        observer().reset();
        var reached = new AtomicInteger();
        observer().beforeSql = (statement, connection) -> {
            if (compatibilityLookup(statement)) {
                reached.incrementAndGet();
                throw new SQLException("private-status-diagnostic", "HY000");
            }
        };
        try {
            var unavailable = http(mvc, get("/api/v2/attempts/{id}", small.attempt()), 503);
            assertThat(unavailable.toString()).doesNotContain("legacyStatus", "private-status-diagnostic");
            assertThat(reached).hasValue(1);
        } finally {
            observer().reset();
        }
        assertThat(targetSnapshot()).isEqualTo(before);

        // A terminal state with mismatched durable evidence must not receive a legacy label.
        tx.executeWithoutResult(s -> sql.update("UPDATE attempt_submission SET state_version=? WHERE id=UUID_TO_BIN(?)",
                completed.stateVersion() + 1, completed.submissionId().toString()));
        var ambiguous = http(mvc, get("/api/v2/attempts/{id}", large.attempt()), 200);
        assertThat(ambiguous.path("execution").asText()).isEqualTo("SUBMITTED");
        assertThat(ambiguous.has("legacyStatus")).isFalse();

        String foreignUser = username + "-foreign";
        grant(user(foreignUser, false), "ATTEMPT_READ");
        authenticate(foreignUser);
        observer().reset();
        var denied = http(mvc, get("/api/v2/attempts/{id}", small.attempt()), 404);
        assertThat(denied.has("legacyStatus")).isFalse();
        assertThat(observer().selects).noneMatch(AttemptSubmissionMySqlIntegrationTest::compatibilityLookup);
    }

    @Test void participantDetailsOmitLegacyStatusWhenSubmissionReferencesAnotherAttemptsPolicy() throws Exception {
        var submitted = fixture(false, 2, 1);
        var completion = submissions.submit(submit(submitted, "submit-with-own-policy"));
        quizId = newQuiz();
        var other = fixture(false, 2, 0);
        var mvc = assessedParticipantHttp();

        var mapped = metrics.counter("quizmaker.attempt.legacy.status", "version", "1", "outcome", "mapped");
        double mappedBefore = mapped.count();
        var control = http(mvc, get("/api/v2/attempts/{id}", submitted.attempt()), 200);
        assertThat(control.path("legacyStatus").asText()).isEqualTo("COMPLETED");
        assertThat(mapped.count()).isEqualTo(mappedBefore + 1);

        int changed = tx.execute(s -> sql.update("""
                UPDATE attempt_submission submission
                JOIN attempt_trace_stream other ON other.attempt_id=UUID_TO_BIN(?)
                SET submission.policy_snapshot_id=other.policy_snapshot_id
                WHERE submission.id=UUID_TO_BIN(?) AND submission.policy_snapshot_id<>other.policy_snapshot_id
                """, other.attempt().toString(), completion.submissionId().toString()));
        assertThat(changed).isEqualTo(1);
        var beforeRead = targetSnapshot();
        var unmappable = metrics.counter("quizmaker.attempt.legacy.status", "version", "1", "outcome", "unmappable");
        double unmappableBefore = unmappable.count();
        var details = http(mvc, get("/api/v2/attempts/{id}", submitted.attempt()), 200);
        ((ObjectNode) control).remove("legacyStatus");
        assertThat(details).isEqualTo(control);
        assertThat(unmappable.count()).isEqualTo(unmappableBefore + 1);
        assertThat(mapped.count()).isEqualTo(mappedBefore + 1);
        assertThat(targetSnapshot()).isEqualTo(beforeRead);
    }

    @Test void participantDetailsOmitLegacyStatusAfterCommittedSystemExpiry() throws Exception {
        var fixture = timedFixture(false, 2, 1);
        var deadline = effective(fixture.attempt());
        expiryClock().now = deadline;
        var mvc = assessedParticipantHttp();
        var before = http(mvc, get("/api/v2/attempts/{id}", fixture.attempt()), 200);
        assertThat(before.path("legacyStatus").asText()).isEqualTo("IN_PROGRESS");
        assertThat(before.at("/timingDetails/expired").asBoolean()).isTrue();

        assertThat(expiry().expire(fixture.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
        assertExpiry(fixture.attempt(), deadline, 1, 1);
        var saved = targetSnapshot();
        var after = http(mvc, get("/api/v2/attempts/{id}", fixture.attempt()), 200);
        assertThat(after.path("execution").asText()).isEqualTo("SUBMITTED");
        assertThat(after.path("submittedAt").asText()).isEqualTo(deadline.toString());
        assertThat(after.has("legacyStatus")).isFalse();
        assertThat(targetSnapshot()).isEqualTo(saved);

        int changed = tx.execute(s -> sql.update("""
                UPDATE attempt_submission SET completion_cause='VOLUNTARY'
                WHERE attempt_id=UUID_TO_BIN(?) AND completion_cause='EXPIRY'
                """, fixture.attempt().toString()));
        assertThat(changed).isEqualTo(1);
        assertThat(count("attempt_expiry_receipt")).isEqualTo(1);
        var contradictory = targetSnapshot();
        assertThat(http(mvc, get("/api/v2/attempts/{id}", fixture.attempt()), 200)).isEqualTo(after);
        assertThat(targetSnapshot()).isEqualTo(contradictory);
    }

    private static boolean compatibilityLookup(String statement) {
        return statement.stripLeading().startsWith("SELECT 1 FROM attempt_submission")
                && statement.contains("form_id=UUID_TO_BIN");
    }

    private Instant effective(UUID attempt) {
        return tx.execute(s->sql.queryForObject("SELECT effective_deadline FROM attempt_timing WHERE attempt_id=UUID_TO_BIN(?)",
                java.sql.Timestamp.class,attempt.toString()).toInstant());
    }
    private void assertExpiry(UUID attempt, Instant deadline, int accepted, int unanswered) {
        tx.executeWithoutResult(s->{
            assertThat(sql.queryForMap("SELECT execution_state,answer_collection_state,submitted_at FROM attempt_lifecycle_state WHERE attempt_id=UUID_TO_BIN(?)",attempt.toString()))
                    .containsEntry("execution_state","SUBMITTED").containsEntry("answer_collection_state","COMPLETE")
                    .containsEntry("submitted_at",LocalDateTime.ofInstant(deadline,ZoneOffset.UTC));
            assertThat(sql.queryForMap("SELECT accepted_count,unanswered_count,completion_cause,submitted_at FROM attempt_submission WHERE attempt_id=UUID_TO_BIN(?)",attempt.toString()))
                    .containsEntry("accepted_count",accepted).containsEntry("unanswered_count",unanswered).containsEntry("completion_cause","EXPIRY")
                    .containsEntry("submitted_at",LocalDateTime.ofInstant(deadline,ZoneOffset.UTC));
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_expiry_receipt WHERE attempt_id=UUID_TO_BIN(?)",Integer.class,attempt.toString())).isEqualTo(1);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_finalization_intent WHERE attempt_id=UUID_TO_BIN(?)",Integer.class,attempt.toString())).isEqualTo(1);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_expiry_work WHERE attempt_id=UUID_TO_BIN(?)",Integer.class,attempt.toString())).isZero();
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_trace_event WHERE attempt_id=UUID_TO_BIN(?) AND event_type='ATTEMPT_EXPIRED' AND actor_type='SYSTEM' AND reason_code='EXPIRED'",Integer.class,attempt.toString())).isEqualTo(1);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_accepted_response WHERE attempt_id=UUID_TO_BIN(?)",Integer.class,attempt.toString())).isEqualTo(accepted);
        });
    }
    @ParameterizedTest @CsvSource({"false,0","true,0","false,300","true,300"})
    void expiryFinalizesRealAcceptedSetAtSavedDeadlineAndGradesMissingRequiredItems(boolean all,int delay) {
        var f=timedFixture(all,10,8); var deadline=effective(f.attempt());
        expiryClock().now=deadline.plusSeconds(delay); SecurityContextHolder.clearContext();
        var result=expiry().expire(f.attempt());
        assertThat(result.outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
        assertExpiry(f.attempt(),deadline,8,2);
        assertThat(restartedExpiry().expire(f.attempt()).acknowledgement()).isEqualTo(result.acknowledgement());
        assertThat(restartedExpiry().expire(f.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.REPLAYED);
        var graded=context.getBean(uk.gegc.quizmaker.features.result.application.AutomaticResultService.class)
                .finalizeSubmission(result.acknowledgement().resultId());
        assertThat(graded.score().earned()).isEqualTo(8); assertThat(graded.score().possible()).isEqualTo(10);
        assertThat(graded.items().stream().filter(i->i.responseId()==null)).hasSize(2);
        assertThat(context.getBean(uk.gegc.quizmaker.features.result.application.AutomaticResultService.class)
                .finalizeSubmission(result.acknowledgement().resultId()).id()).isEqualTo(graded.id());
        assertThat(metrics.find("attempt.expiry.command").tag("outcome","expired").timer().count()).isPositive();
    }
    @Test void expiryLeavesNotDueAndUntimedAttemptsUnchangedAndRespectsVoluntaryTerminalWinner() {
        var f=timedFixture(false,2,1); var deadline=effective(f.attempt()); var before=targetSnapshot();
        expiryClock().now=deadline.minusNanos(1000);
        assertThat(expiry().expire(f.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.NOT_DUE);
        assertThat(targetSnapshot()).isEqualTo(before);
        var submitted=submissions.submit(submit(f,"before-expiry")); expiryClock().now=deadline;
        assertThat(expiry().expire(f.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.ALREADY_TERMINAL);
        assertThat(count("attempt_expiry_receipt")).isZero();
        assertThat(sql.queryForObject("SELECT completion_cause FROM attempt_submission",String.class)).isEqualTo("VOLUNTARY");
        assertThat(count("attempt_expiry_work")).isZero();
        assertThat(submissions.submit(submit(f,"before-expiry")).submissionId()).isEqualTo(submitted.submissionId());
        quizId=newQuiz(); var untimed=fixture(false,1,0); var unchanged=targetSnapshot();
        assertThatThrownBy(()->expiry().expire(untimed.attempt())).isInstanceOf(AttemptExpiryService.Failure.class).hasNoCause();
        assertThat(targetSnapshot()).isEqualTo(unchanged);
    }
    @Test void expiryDoesNotImpersonateParticipantOrRequireLostInteractivePermission() {
        var f=timedFixture(false,2,1); revoke(ownerId,"ATTEMPT_CREATE");
        reject(submissions,submit(f,"denied"),"NOT_FOUND");
        expiryClock().now=effective(f.attempt());
        SecurityContextHolder.clearContext();
        assertThat(expiry().expire(f.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
        assertExpiry(f.attempt(),effective(f.attempt()),1,1);
        assertThatThrownBy(()->expiry().expire(UUID.randomUUID())).isInstanceOf(AttemptExpiryService.Failure.class)
                .hasMessage("CORRUPT").hasNoCause();
    }
    @Test void expiryConcurrentWorkersHaveOneSuccessfulTransitionAndRestartReplaysDurableReceipt() throws Exception {
        var f=timedFixture(false,10,8); expiryClock().now=effective(f.attempt());
        var held=new CountDownLatch(1); var release=new CountDownLatch(1); var first=new AtomicBoolean(true);
        observer().afterSql=(statement,connection)->{
            if(statement.contains("FOR UPDATE SKIP LOCKED") && first.compareAndSet(true,false)) { held.countDown(); await(release); }
        };
        var workers=Executors.newFixedThreadPool(2);
        try {
            var winner=workers.submit(()->expiry().expire(f.attempt())); await(held);
            var loser=workers.submit(()->expiry().expire(f.attempt()));
            assertThat(loser.get(10,TimeUnit.SECONDS).outcome()).isEqualTo(AttemptExpiryService.Outcome.BUSY);
            release.countDown(); var committed=winner.get(10,TimeUnit.SECONDS);
            assertThat(committed.outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
            observer().reset(); assertExpiry(f.attempt(),effective(f.attempt()),8,2);
            assertThat(restartedExpiry().expire(f.attempt()).acknowledgement()).isEqualTo(committed.acknowledgement());
        } finally { release.countDown(); workers.shutdownNow(); observer().reset(); }
    }
    @ParameterizedTest @ValueSource(strings={"INSERT INTO attempt_submission","INSERT INTO attempt_finalization_intent","INSERT INTO attempt_expiry_receipt"})
    void expiryReachedWriteFailureRollsBackTerminalReceiptAndTriggerThenRestartSucceeds(String checkpoint) {
        var f=timedFixture(false,10,8); expiryClock().now=effective(f.attempt()).plusSeconds(300);
        var before=targetSnapshot(); var reached=new AtomicBoolean();
        observer().afterSql=(statement,connection)->{
            if(statement.stripLeading().startsWith(checkpoint) && reached.compareAndSet(false,true))
                throw new SQLException("private-expiry-write-marker","HY000");
        };
        assertThatThrownBy(()->expiry().expire(f.attempt())).isInstanceOf(AttemptExpiryService.Failure.class).hasMessage("UNAVAILABLE").hasNoCause();
        observer().reset(); assertThat(reached).isTrue(); assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(restartedExpiry().expire(f.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
        assertExpiry(f.attempt(),effective(f.attempt()),8,2);
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void expiryCommitResponseLossReconcilesRealDurableOutcome(boolean committed) {
        assertThat(manager).isInstanceOf(uk.gegc.quizmaker.shared.transaction.SafeJpaTransactionManager.class);
        var f=timedFixture(false,2,1); expiryClock().now=effective(f.attempt()); var armed=new AtomicBoolean();
        observer().afterSql=(statement,connection)->{
            if(statement.stripLeading().startsWith("INSERT INTO attempt_expiry_receipt") && armed.compareAndSet(false,true)) {
                if(committed) observer().failAfterCommit.set(true); else observer().failBeforeCommit.set(true);
            }
        };
        try(var logs=new TransactionLogs()) {
            assertThatThrownBy(()->expiry().expire(f.attempt())).isInstanceOf(AttemptExpiryService.Failure.class)
                    .hasMessage("UNAVAILABLE").hasNoCause();
            assertThat(logs.rendered()).contains("Initiating transaction rollback after commit exception")
                    .doesNotContain("private-commit-marker","private-commit-cause","private-commit-suppressed");
        } finally { observer().reset(); }
        assertThat(armed).isTrue();
        assertThat(count("attempt_expiry_receipt")).isEqualTo(committed?1:0);
        var stored=sql.queryForList("SELECT BIN_TO_UUID(command_id) command_id,BIN_TO_UUID(submission_id) submission_id FROM attempt_expiry_receipt");
        var replay=restartedExpiry().expire(f.attempt());
        assertThat(replay.outcome()).isEqualTo(committed?AttemptExpiryService.Outcome.REPLAYED:AttemptExpiryService.Outcome.EXPIRED);
        if(committed) assertThat(sql.queryForList("SELECT BIN_TO_UUID(command_id) command_id,BIN_TO_UUID(submission_id) submission_id FROM attempt_expiry_receipt")).isEqualTo(stored);
        assertExpiry(f.attempt(),effective(f.attempt()),1,1);
    }
    @Test void expiryPartialBatchFailureDoesNotLoseSuccessfulRowsOrStarveFollowingPages() {
        var attempts=new ArrayList<Fixture>();
        for(int n=0;n<3;n++) { quizId=newQuiz(); attempts.add(timedFixture(false,2,1)); }
        expiryClock().now=effective(attempts.get(0).attempt()); var injected=new AtomicBoolean();
        observer().afterSql=(statement,connection)->{
            if(statement.stripLeading().startsWith("INSERT INTO attempt_expiry_receipt") && injected.compareAndSet(false,true))
                throw new SQLException("private-batch-marker","HY000");
        };
        var first=expiry().runBatch(2,null); observer().reset();
        assertThat(injected).isTrue(); assertThat(first.examined()).isEqualTo(2); assertThat(first.failed()).isEqualTo(1); assertThat(first.expired()).isEqualTo(1);
        assertThat(first.next()).isNotNull();
        var second=restartedExpiry().runBatch(2,first.next());
        assertThat(second.examined()).isEqualTo(1); assertThat(second.expired()).isEqualTo(1); assertThat(second.next()).isNull();
        assertThat(count("attempt_expiry_work")).isEqualTo(1); assertThat(count("attempt_expiry_receipt")).isEqualTo(2);
        var recovery=restartedExpiry().runBatch(2,null);
        assertThat(recovery.expired()).isEqualTo(1); assertThat(recovery.failed()).isZero();
        attempts.forEach(f->assertExpiry(f.attempt(),effective(f.attempt()),1,1));
    }
    @Test void expiryPreparationFailureLeavesRealStatePendingAndCannotPretendConversionCompleted() {
        var f=timedFixture(false,2,1); expiryClock().now=effective(f.attempt()); var before=targetSnapshot(); var reached=new AtomicBoolean();
        var unavailable=new SubmissionResponseFinalizer() {
            public Prepared prepare(AttemptReadFactsService.Facts saved,boolean confirmed) {
                reached.set(true); throw new AttemptExpiryService.Failure(AttemptExpiryService.Failure.Reason.UNSUPPORTED);
            }
            public void finalizeResponses(Prepared prepared, CompletionFacts.Plan plan, Instant deadline) { throw new AssertionError("No conversion was resolved"); }
        };
        var worker=expiry(context.getBean(AttemptExpiryFactsService.class),unavailable,terminal);
        assertThatThrownBy(()->worker.expire(f.attempt())).isInstanceOf(AttemptExpiryService.Failure.class).hasMessage("UNSUPPORTED");
        assertThat(reached).isTrue(); assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(expiry().expire(f.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
    }
    @Test void expiryQueryPlanAndMultipleParentReadsStayBoundedAsFormsGrow(TestReporter reporter) {
        List<Integer> counts=new ArrayList<>();
        for(int size:List.of(1,20)) {
            var commands=new ArrayList<Fixture>();
            for(int n=0;n<3;n++) { quizId=newQuiz(); commands.add(timedFixture(false,size,size)); }
            expiryClock().now=effective(commands.get(0).attempt()); observer().selects.clear();
            for(var f:commands) assertThat(expiry().expire(f.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
            counts.add(observer().selects.size());
            assertThat(observer().selects.stream().filter(q->q.contains("FROM attempt_accepted_response"))).hasSize(3)
                    .noneMatch(q->q.contains("normalized_response"));
        }
        assertThat(counts.get(0)).isPositive(); assertThat(counts.get(1)).isEqualTo(counts.get(0));
        reporter.publishEntry("expiry-selects-three-parents-1-vs-20",counts.toString());
        System.out.println("Expiry SQL: three parents, 1 vs 20 items: "+counts);
        var plan=sql.queryForMap("EXPLAIN SELECT attempt_id FROM attempt_expiry_work FORCE INDEX(ix_expiry_due) WHERE effective_deadline<=? ORDER BY effective_deadline,attempt_id LIMIT 10",Timestamp.from(expiryClock().now));
        assertThat(plan.get("key")).isEqualTo("ix_expiry_due");
        assertThatThrownBy(()->expiry().runBatch(0,null)).isInstanceOf(AttemptExpiryService.Failure.class);
        assertThatThrownBy(()->expiry().runBatch(101,null)).isInstanceOf(AttemptExpiryService.Failure.class);
    }

    @Test void expiryMigrationSeedsOnlyActualActiveTimingAndPreservesVoluntaryHistory() {
        var running=timedFixture(false,2,1);
        quizId=newQuiz(); var submitted=timedFixture(false,2,1); var voluntary=submissions.submit(submit(submitted,"migrated-voluntary"));
        quizId=newQuiz(); var untimed=fixture(false,1,0);
        // Isolated generated catalog only: return additive V105 objects to the real V104 shape.
        // Existing rows were written through real application services, not invented SQL history.
        sql.execute("DROP TABLE attempt_expiry_receipt"); sql.execute("DROP TABLE attempt_expiry_work");
        sql.execute("ALTER TABLE attempt_submission DROP CHECK ck_submission_cause, DROP COLUMN completion_cause");
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new org.springframework.core.io.ClassPathResource("db/migration/V105__persist_system_attempt_expiry.sql")).execute(source);
        assertThat(sql.queryForList("SELECT BIN_TO_UUID(attempt_id) FROM attempt_expiry_work",String.class))
                .containsExactly(running.attempt().toString());
        assertThat(sql.queryForObject("SELECT completion_cause FROM attempt_submission WHERE id=UUID_TO_BIN(?)",String.class,voluntary.submissionId().toString()))
                .isEqualTo("VOLUNTARY");
        assertThat(count("attempt_accepted_response")).isEqualTo(2);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_timing WHERE attempt_id=UUID_TO_BIN(?)",Integer.class,untimed.attempt().toString())).isZero();
        expiryClock().now=effective(running.attempt());
        assertThat(restartedExpiry().expire(running.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
        assertExpiry(running.attempt(),effective(running.attempt()),1,1);
    }

    @Test void expiryKeepsAnOnTimeResponseWhoseRealAcceptancePersistsAfterDeadline() {
        var f=timedFixture(false,2,0); var deadline=effective(f.attempt()); expiryClock().now=deadline.minusNanos(1000);
        var reached=new AtomicBoolean();
        observer().afterSql=(statement,connection)->{
            if(statement.contains("FROM attempt_lifecycle_state WHERE attempt_id=") && statement.contains("FOR UPDATE")
                    && reached.compareAndSet(false,true)) expiryClock().now=deadline.plusSeconds(1);
        };
        responses.accept(answer(f.attempt(),f.items().get(0),1,"on-time-before-lock")); observer().reset();
        assertThat(reached).isTrue();
        assertThat(sql.queryForObject("SELECT accepted_at FROM attempt_accepted_response",Timestamp.class).toInstant()).isAfter(deadline);
        expiryClock().now=deadline.plusSeconds(300);
        var outcome=expiry().expire(f.attempt()); assertExpiry(f.attempt(),deadline,1,1);
        var graded=context.getBean(uk.gegc.quizmaker.features.result.application.AutomaticResultService.class)
                .finalizeSubmission(outcome.acknowledgement().resultId());
        assertThat(graded.score().earned()).isEqualTo(1); assertThat(graded.score().possible()).isEqualTo(2);
    }
    @Test void expiryCorruptCapturedPolicyCannotCreateTerminalFactsOrErasePendingWork() {
        var f=timedFixture(false,2,1); expiryClock().now=effective(f.attempt());
        sql.update("UPDATE attempt_policy_snapshot p JOIN attempt_trace_stream s ON s.policy_snapshot_id=p.id SET p.canonical_json='{}' WHERE s.attempt_id=UUID_TO_BIN(?)",f.attempt().toString());
        var before=targetSnapshot();
        assertThatThrownBy(()->expiry().expire(f.attempt())).isInstanceOf(AttemptExpiryService.Failure.class).hasMessage("CORRUPT").hasNoCause();
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(count("attempt_submission")).isZero(); assertThat(count("attempt_expiry_work")).isEqualTo(1);
    }

    @Test void expiryMissingTerminalEvidenceCannotRemovePendingWork() {
        var f=timedFixture(false,2,1); expiryClock().now=effective(f.attempt());
        // Simulated partial/corrupt storage, not a reachable successful application transition.
        tx.executeWithoutResult(s->lifecycle.save(f.attempt(),f.version(),new AttemptLifecycle.State(1,
                AttemptLifecycle.Execution.SUBMITTED,AttemptLifecycle.AnswerCollection.COMPLETE)));
        var before=targetSnapshot();
        assertThatThrownBy(()->expiry().expire(f.attempt())).isInstanceOf(AttemptExpiryService.Failure.class).hasMessage("CORRUPT");
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(count("attempt_expiry_work")).isEqualTo(1);
    }

    @Test void expiryIndependentWorkersCommitTwoRealOutcomesWithoutMissingReceiptGapLocks(TestReporter reporter) throws Exception {
        var a=timedFixture(false,2,1); quizId=newQuiz(); var b=timedFixture(false,2,1);
        expiryClock().now=effective(a.attempt()); var ready=new CountDownLatch(2); var release=new CountDownLatch(1);
        var isolation=new AtomicReference<String>();
        observer().afterSql=(statement,connection)->{
            if(statement.contains("FROM attempt_expiry_receipt e")) {
                isolation.set(sql.queryForObject("SELECT @@transaction_isolation",String.class));
                ready.countDown(); await(release);
            }
        };
        var workers=Executors.newFixedThreadPool(2);
        try {
            var left=workers.submit(()->expiry().expire(a.attempt())); var right=workers.submit(()->expiry().expire(b.attempt()));
            await(ready); release.countDown();
            assertThat(left.get(20,TimeUnit.SECONDS).outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
            assertThat(right.get(20,TimeUnit.SECONDS).outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
            assertThat(observer().sqlErrorCodes).doesNotContain(1213);
            assertThat(isolation.get()).isIn("READ-COMMITTED","REPEATABLE-READ");
            reporter.publishEntry("expiry-independent-worker-isolation",isolation.get());
            System.out.println("Expiry independent worker isolation: "+isolation.get());
            observer().reset(); assertExpiry(a.attempt(),effective(a.attempt()),1,1); assertExpiry(b.attempt(),effective(b.attempt()),1,1);
        } finally { release.countDown(); workers.shutdownNow(); observer().reset(); }
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> expiryTraceSqlFaults() {
        var points=List.of("SELECT 1 FROM attempt_lifecycle_state", "SELECT * FROM attempt_lifecycle_state",
                "JOIN attempt_trace_stream s ON", "SELECT s.* FROM attempt_policy_snapshot",
                "FROM quiz_revisions r LEFT JOIN quiz_revision_items", "SELECT locked.id FROM (",
                "FROM attempt_timing WHERE", "SELECT f.id,f.schema_version", "SELECT form_id,id,source_item_id,position",
                "SELECT o.*,f.schema_version AS form_schema_version", "SELECT i.*,b.binding_hash", "SELECT form_id,item_id,option_id,position",
                "SELECT * FROM quiz_revisions WHERE", "SELECT i.id AS item_id", "SELECT o.* FROM question_option_revisions",
                "FROM question_revision_contract_bindings b", "FROM attempt_accepted_response",
                "UPDATE attempt_lifecycle_state", "INSERT INTO attempt_trace_stream", "SELECT * FROM attempt_trace_stream",
                "SELECT e.*, s.policy_snapshot_id", "INSERT INTO attempt_trace_identity", "SELECT attempt_id,sequence_number FROM attempt_trace_identity",
                "INSERT INTO attempt_trace_event", "UPDATE attempt_trace_identity", "UPDATE attempt_trace_stream",
                "INSERT INTO attempt_submission", "DELETE FROM attempt_expiry_work", "INSERT INTO attempt_finalization_intent",
                "INSERT INTO attempt_expiry_receipt", "FROM attempt_expiry_receipt e", "FROM attempt_navigation WHERE");
        return points.stream().flatMap(point->java.util.stream.IntStream.of(0,1205,1213)
                .mapToObj(code->org.junit.jupiter.params.provider.Arguments.of(point,code)));
    }
    static final class TransactionLogs implements AutoCloseable {
        final ch.qos.logback.classic.Logger root=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        final ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> events=new ch.qos.logback.core.read.ListAppender<>();
        final Map<ch.qos.logback.classic.Logger,ch.qos.logback.classic.Level> levels=new HashMap<>();
        TransactionLogs() {
            this("org.springframework.transaction", "org.springframework.orm.jpa.JpaTransactionManager",
                    "uk.gegc.quizmaker.shared.transaction.SafeJpaTransactionManager");
        }
        TransactionLogs(String... categories) {
            events.start(); root.addAppender(events);
            for (String name : categories) {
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
    @ParameterizedTest(name="TRACE expiry: {0}, SQL {1}") @MethodSource("expiryTraceSqlFaults")
    void expiryTraceNeverLogsPrivateDatabaseDiagnosticsAndRealRollbackRetrySurvive(String point,int code) {
        boolean sequential=point.contains("attempt_navigation");
        var f=fixture(false,2,1,new TimingPolicy(TimingMode.TOTAL_ATTEMPT,Duration.ofMinutes(30),null),sequential);
        expiryClock().now=effective(f.attempt()); var before=targetSnapshot(); var reached=new AtomicBoolean();
        String marker="private-expiry-trace-"+UUID.randomUUID();
        observer().afterSql=(statement,connection)->{
            if(statement.replaceAll("\\s+"," ").contains(point) && reached.compareAndSet(false,true)) {
                var failure=new SQLException(marker,code==1213?"40001":"HY000",code);
                failure.setNextException(new SQLException(marker+"-next","HY000"));
                failure.addSuppressed(new IllegalStateException(marker+"-suppressed")); throw failure;
            }
        };
        try(var logs=new TransactionLogs()) {
            assertThatThrownBy(()->expiry().expire(f.attempt())).isInstanceOf(AttemptExpiryService.Failure.class)
                    .hasNoCause().hasMessage("UNAVAILABLE");
            assertThat(reached).as("actual SQL checkpoint: %s",point).isTrue();
            if(!point.equals("SELECT 1 FROM attempt_lifecycle_state"))
                assertThat(logs.events.list).anyMatch(e->e.getLoggerName().contains("TransactionInterceptor")
                        && e.getLevel()==ch.qos.logback.classic.Level.TRACE);
            else assertThat(logs.rendered()).contains("Initiating transaction rollback");
            assertThat(logs.rendered()).doesNotContain(marker);
        } finally { observer().reset(); }
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(restartedExpiry().expire(f.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
        assertExpiry(f.attempt(),effective(f.attempt()),1,1);
    }
    @Test void expiryRepositoryFailureStillMarksCallerRollbackOnlyWhenCaughtInsideOwnerTransaction() {
        var f=timedFixture(false,2,1); var before=targetSnapshot(); var reached=new AtomicBoolean();
        observer().afterSql=(statement,connection)->{
            if(statement.contains("FROM attempt_accepted_response") && reached.compareAndSet(false,true))
                throw new SQLException("private-rollback-only-marker","HY000");
        };
        try(var logs=new TransactionLogs()) {
            assertThatThrownBy(()->tx.executeWithoutResult(status->{
                lifecycle.save(f.attempt(),f.version(),new AttemptLifecycle.State(1,AttemptLifecycle.Execution.IN_PROGRESS,AttemptLifecycle.AnswerCollection.IN_PROGRESS));
                assertThatThrownBy(()->context.getBean(AcceptedResponseRepository.class).references(f.attempt()))
                        .isInstanceOf(org.springframework.dao.DataAccessException.class).hasNoCause();
            })).isInstanceOf(org.springframework.transaction.UnexpectedRollbackException.class);
            assertThat(reached).isTrue(); assertThat(logs.rendered()).doesNotContain("private-rollback-only-marker");
        } finally { observer().reset(); }
        assertThat(targetSnapshot()).isEqualTo(before);
        expiryClock().now=effective(f.attempt());
        assertThat(expiry().expire(f.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
    }

    private UUID prepared() {
        var revision = publish(0, FAMILIES.stream().map(this::draft).toList());
        binding.bind(quizId, revision);
        return revision;
    }
    private static ContentPolicy content(UUID revision) {
        return new ContentPolicy(revision, 1, FormMode.PRECOMPUTED, SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED);
    }
    private AttemptStartService.Command command(UUID revision, AnswerOrder order, String key) {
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
