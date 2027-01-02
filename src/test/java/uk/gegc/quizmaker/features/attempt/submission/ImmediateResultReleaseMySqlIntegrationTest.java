package uk.gegc.quizmaker.features.attempt.submission;

import org.junit.jupiter.api.extension.RegisterExtension;
import uk.gegc.quizmaker.shared.testing.DatabaseTestTiming;
import uk.gegc.quizmaker.shared.testing.MySqlFixtureCleanup;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRestoreControl;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetention;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetentionAuthority;
import uk.gegc.quizmaker.features.result.application.impl.ResultNoticeRetentionGuard;
import uk.gegc.quizmaker.features.result.application.impl.ResultNoticeRetentionServiceImpl;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcResultNoticeRetentionRepository;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditSink;
import uk.gegc.quizmaker.features.attempt.audit.application.impl.ExecutionAuditExportServiceImpl;
import uk.gegc.quizmaker.features.attempt.audit.application.impl.ExecutionAuditServiceImpl;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit;
import uk.gegc.quizmaker.features.attempt.audit.infra.JdbcExecutionAuditRepository;
import uk.gegc.quizmaker.features.result.application.ManualResultReleaseContext;
import uk.gegc.quizmaker.features.result.application.ManualResultReleaseService;
import uk.gegc.quizmaker.features.result.application.ReleaseConfigurationReader;
import uk.gegc.quizmaker.features.result.application.impl.ManualResultReleaseServiceImpl;
import uk.gegc.quizmaker.features.result.domain.model.release.ManualRelease.Assignment;
import uk.gegc.quizmaker.features.result.domain.repository.AutomaticResultRepository;
import uk.gegc.quizmaker.features.result.domain.repository.ManualResultReleaseRepository;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcManualResultReleaseRepository;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.ParticipantForm;
import uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException;
import uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.CompletionFacts;
import uk.gegc.quizmaker.features.attempt.domain.model.submission.AttemptSubmissionException;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException;
import uk.gegc.quizmaker.features.attempt.domain.model.trace.ExecutionTrace;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptSubmissionRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.CommandReceiptRepository;
import uk.gegc.quizmaker.features.media.application.RetainedImageAvailability;
import uk.gegc.quizmaker.features.media.infra.storage.S3SavedImageStorage;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.function.Function;
import com.sun.net.httpserver.HttpServer;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.retry.RetryPolicy;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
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
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.application.impl.*;
import uk.gegc.quizmaker.features.attempt.domain.model.activity.ActivityContract;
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
import uk.gegc.quizmaker.features.question.application.contract.v1.*;
import uk.gegc.quizmaker.features.question.application.contract.VersionedResponseContract;
import uk.gegc.quizmaker.features.question.application.contract.VersionedScoringContract;
import uk.gegc.quizmaker.features.question.domain.model.contract.*;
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

import uk.gegc.quizmaker.features.result.application.AutomaticResultService;
import uk.gegc.quizmaker.features.result.application.ResultSelectionService;
import uk.gegc.quizmaker.features.result.domain.model.ResultSelection;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcResultSelectionRepository;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.result.application.impl.AutomaticResultServiceImpl;
import uk.gegc.quizmaker.features.result.domain.model.*;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcAutomaticResultRepository;
import uk.gegc.quizmaker.features.result.application.ImmediateResultReleaseService;
import uk.gegc.quizmaker.features.result.application.impl.*;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcResultReleaseRepository;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcResultNotificationEventRepository;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNotificationEventRepository;
import uk.gegc.quizmaker.features.result.application.ResultNotificationEventReader;
import uk.gegc.quizmaker.features.result.application.ResultNoticeService;
import uk.gegc.quizmaker.features.result.application.ResultNoticeEventFacts;
import uk.gegc.quizmaker.features.result.application.ResultNoticeMailGateway;
import uk.gegc.quizmaker.features.result.application.impl.ResultNoticeMailServiceImpl;
import uk.gegc.quizmaker.features.result.application.ResultNoticeMailService;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNotificationEvents;
import uk.gegc.quizmaker.features.result.application.impl.ResultNoticeServiceImpl;
import uk.gegc.quizmaker.features.result.application.impl.ResultNoticeIntake;
import uk.gegc.quizmaker.features.result.application.impl.ResultNotificationMetrics;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcResultNoticeRepository;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcResultNoticeMailRepository;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultEventException;
import uk.gegc.quizmaker.features.result.domain.model.notification.*;
import uk.gegc.quizmaker.features.result.application.ScheduledResultReleaseService;
import uk.gegc.quizmaker.features.result.application.ResultDisclosureService;
import uk.gegc.quizmaker.features.result.application.ReleaseConfigurationService;
import uk.gegc.quizmaker.features.result.application.impl.ScheduledResultReleaseServiceImpl;
import uk.gegc.quizmaker.features.result.application.impl.ReleaseConfigurationReaderImpl;
import uk.gegc.quizmaker.features.result.application.impl.ReleaseConfigurationServiceImpl;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfiguration;
import uk.gegc.quizmaker.features.result.domain.model.release.ScheduledRelease;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcScheduledReleaseRepository;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcReleaseConfigurationRepository;
import uk.gegc.quizmaker.features.result.infra.release.QuizReleaseConfigurationSource;
import uk.gegc.quizmaker.features.result.domain.model.disclosure.ResultDisclosure;
import uk.gegc.quizmaker.features.result.domain.repository.ResultReleaseRepository;
import uk.gegc.quizmaker.features.result.domain.repository.ReleaseConfigurationRepository;
import uk.gegc.quizmaker.features.result.domain.repository.ScheduledReleaseRepository;
import uk.gegc.quizmaker.features.result.api.dto.ParticipantResultView;
import uk.gegc.quizmaker.features.attempt.api.dto.*;
import uk.gegc.quizmaker.features.attempt.api.*;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;
import uk.gegc.quizmaker.features.attempt.application.PracticeTranslationService;
import uk.gegc.quizmaker.features.attempt.application.impl.PracticeTranslationServiceImpl;
import uk.gegc.quizmaker.features.question.application.QuestionTranslationService;
import uk.gegc.quizmaker.features.question.application.impl.QuestionTranslationServiceImpl;
import uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation;
import uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException;
import static uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException.Reason.*;

/** Real publication and five-family bindings feed the real atomic start. Only external storage is fake. */
@Tag("db-serial")
@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test-mysql")
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=none", "spring.flyway.enabled=true", "quizmaker.attempts.participant-view-enabled=true",
        "quizmaker.attempts.ungraded-participant-enabled=true",
        "spring.datasource.hikari.transaction-isolation=${result.test.isolation:TRANSACTION_REPEATABLE_READ}"})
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
        uk.gegc.quizmaker.features.question.config.OpenQuestionContractConfig.class,
        uk.gegc.quizmaker.features.question.config.MatchingQuestionContractConfig.class,
        uk.gegc.quizmaker.features.question.config.ComplianceQuestionContractConfig.class,
        uk.gegc.quizmaker.features.question.config.HotspotQuestionContractConfig.class,
        FixedFormMaterializerImpl.class, FormOptionOrderServiceImpl.class,
        JdbcFixedFormRepository.class, JdbcFormOptionOrderRepository.class,
        ResponseAcceptanceServiceImpl.class, JdbcAcceptedResponseRepository.class,
        ResponseBatchAcceptanceServiceImpl.class, JdbcResponseBatchResultRepository.class,
        AttemptSubmissionServiceImpl.class, AttemptTerminalSubmissionImpl.class, AcceptedSubmissionResponseFinalizer.class,
        uk.gegc.quizmaker.features.attempt.infra.repository.JdbcAnswerDraftRepository.class, JdbcAttemptSubmissionRepository.class,
        AttemptReadFactsServiceImpl.class, AttemptDeliveryServiceImpl.class, AttemptAccessServiceImpl.class, JdbcAttemptAccessRepository.class, uk.gegc.quizmaker.features.attempt.infra.repository.JdbcUngradedActivityRepository.class, AttemptStartServiceImpl.class, uk.gegc.quizmaker.features.attempt.application.impl.AttemptTimingServiceImpl.class, uk.gegc.quizmaker.features.attempt.infra.repository.JdbcAttemptTimingRepository.class, AttemptAllowanceServiceImpl.class, JdbcAttemptAllowanceRepository.class, RetakeEligibilityServiceImpl.class, PublicationAttemptEntryReader.class, QuizPracticeSourceServiceImpl.class, JdbcQuizPracticeSourceRepository.class,
        AuthenticatedSubjectResolverImpl.class, AuthenticatedUserLookupImpl.class,
        AttemptPresetServiceImpl.class, AttemptPolicyResolverImpl.class, PolicySnapshotServiceImpl.class,
        JdbcPolicySnapshotRepository.class, QuestionSelectionServiceImpl.class,
        uk.gegc.quizmaker.features.attempt.infra.selection.HmacSelectionSeedSource.class,
        AttemptSubjectServiceImpl.class, JdbcAttemptSubjectRepository.class,
        AttemptLifecycleServiceImpl.class, JdbcLifecycleStateRepository.class,
        ExecutionTraceServiceImpl.class, JdbcExecutionTraceRepository.class,
        CommandReceiptServiceImpl.class, JdbcCommandReceiptRepository.class,
        SubmittedAttemptSourceImpl.class, JdbcSubmittedAttemptRepository.class, AutomaticResultServiceImpl.class,
        JdbcAutomaticResultRepository.class, JdbcResultReleaseRepository.class, JdbcResultNotificationEventRepository.class,
        uk.gegc.quizmaker.features.result.application.impl.ResultNotificationEventReaderImpl.class,
        ResultNoticeServiceImpl.class, ResultNoticeMailServiceImpl.class, ResultNoticeIntake.class, ResultNotificationMetrics.class,
        JdbcResultNoticeRepository.class, JdbcResultNoticeMailRepository.class,
        JdbcResultNoticeRetentionRepository.class, ResultNoticeRetentionGuard.class,
        ImmediateResultReleaseServiceImpl.class, ResultDisclosureServiceImpl.class, ParticipantResultServiceImpl.class,
        ResultSelectionServiceImpl.class, JdbcResultSelectionRepository.class,
        ParticipantAttemptViewServiceImpl.class, UngradedActivityServiceImpl.class, UngradedParticipantServiceImpl.class,
        JdbcAttemptViewRouteRepository.class,
        InitialParticipantViewDisclosureReader.class, InitialParticipantViewMediaReader.class,
        PracticeTranslationServiceImpl.class, QuestionTranslationServiceImpl.class,
        ImmediateResultReleaseMySqlIntegrationTest.Config.class})
class ImmediateResultReleaseMySqlIntegrationTest {
    @RegisterExtension static final DatabaseTestTiming phases = new DatabaseTestTiming();

    static final String SCHEMA = "immediate_release_" + UUID.randomUUID().toString().replace("-", "");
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
        p.add("spring.jpa.properties.hibernate.connection.isolation", () -> switch(System.getProperty(
                "result.test.isolation","TRANSACTION_REPEATABLE_READ")) {
            case "TRANSACTION_REPEATABLE_READ" -> Connection.TRANSACTION_REPEATABLE_READ;
            case "TRANSACTION_READ_COMMITTED" -> Connection.TRANSACTION_READ_COMMITTED;
            default -> throw new IllegalArgumentException("Unsupported result test isolation");
        });
    }
    @BeforeAll static void createReleaseFixtures(@Autowired JdbcTemplate sql) {
        sql.execute("""
                CREATE TABLE manual_release_test_grants (
                    actor_id BINARY(16), assignment_id BINARY(16), organization_id BINARY(16),
                    PRIMARY KEY (actor_id, assignment_id, organization_id)
                ) ENGINE=InnoDB
                """);
        sql.execute("""
                CREATE TABLE result_notice_test_fixture (
                    event_id BINARY(16) PRIMARY KEY, event_json JSON NOT NULL,
                    score INT, original BINARY(16), visible BOOLEAN NOT NULL,
                    version BIGINT NOT NULL, occurred_at DATETIME(6) NOT NULL,
                    KEY ix_notice_test_version (version,event_id)
                )
                """);
        sql.execute("""
                CREATE TABLE result_notice_test_score_head (
                    group_id BINARY(16) PRIMARY KEY, source_version BIGINT NOT NULL, event_id BINARY(16) NOT NULL
                )
                """);
        sql.execute("""
                CREATE TABLE result_notice_test_certificate_head (
                    original_id BINARY(16) PRIMARY KEY, clarification_id BINARY(16)
                )
                """);
    }

    @AfterAll static void dropDatabase() { if (schemaCreated) admin.execute("DROP DATABASE " + SCHEMA); }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAspectJAutoProxy
    static class Config {
        @Bean AttemptSubmissionMySqlIntegrationTest.AdjustableClock clock() {
            return new AttemptSubmissionMySqlIntegrationTest.AdjustableClock();
        }
        @Bean SimpleMeterRegistry metrics() { return new SimpleMeterRegistry(); }
        @Bean MediaStorageProperties mediaProperties() { return new MediaStorageProperties(); }
        @Bean TestImageStorage storage() { return new TestImageStorage(); }
        @Bean VersionedResponseContract fixtureHotspotResponseV2() { return hotspotResponseV2(); }
        @Bean VersionedScoringContract fixtureHotspotScoringV2() { return hotspotScoringV2(); }
        @Bean static BeanPostProcessor measuredSql() {
            return new BeanPostProcessor() {
                @Override public Object postProcessAfterInitialization(Object bean, String name) {
                    return bean instanceof DataSource ds && !(bean instanceof SubmissionDataSource) ? new SubmissionDataSource(ds) : bean;
                }
            };
        }
    }
    static class TestImageStorage implements SavedImageStorage {
        boolean preparing;
        int calls;
        private void called() { assertThat(preparing).as("Storage I/O only during explicit image preparation").isTrue(); calls++; }
        public Source inspect(String key) { called(); return new Source("fixture-etag", 1024, "image/png"); }
        public void retain(SavedImageVersion v) { called(); }
        public void verify(SavedImageVersion v) { called(); }
    }
    @org.springframework.test.context.bean.override.mockito.MockitoBean(extraInterfaces = ParticipantViewMediaReader.Checked.class)
    ParticipantViewMediaReader mediaReader;
    @Autowired AttemptSubmissionMySqlIntegrationTest.AdjustableClock fixtureClock;
    @Autowired TestImageStorage imageStorage;
    @Autowired uk.gegc.quizmaker.features.media.application.RetainedImageService retainedImages;
    @Autowired uk.gegc.quizmaker.features.media.domain.repository.MediaAssetRepository mediaAssets;
    @Autowired AutomaticResultService results;
    @Autowired ImmediateResultReleaseService releases;
    @Autowired ResultSelectionService selection;
    @Autowired ParticipantAttemptViewService views;
    @org.springframework.test.context.bean.override.mockito.MockitoBean AttemptService legacy;
    @Autowired AttemptSubmissionService submissions;
    @Autowired ResponseAcceptanceService responses;
    @Autowired ResponseBatchAcceptanceService batches;
    @Autowired AttemptDeliveryService delivery;
    @Autowired org.springframework.context.ApplicationContext context;
    final com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    @Autowired PublishedQuestionContractService binding;
    @Autowired QuestionRevisionContractService questionContracts;
    @Autowired QuizRevisionPublicationService publications;
    @Autowired QuizRepository quizzes;
    @Autowired QuestionRepository questions;
    @Autowired UserRepository users;
    @Autowired CategoryRepository categories;
    @Autowired JdbcTemplate sql;
    @Autowired DataSource source;
    @Autowired PlatformTransactionManager manager;
    @Autowired AttemptStartService starts;
    @Autowired PracticeTranslationService practiceTranslations;
    @Autowired QuestionTranslationService authorTranslations;
    @Autowired AttemptLifecycleService lifecycle;
    @Autowired SimpleMeterRegistry metrics;
    static final List<QuestionType> FAMILIES = List.of(QuestionType.MCQ_SINGLE, QuestionType.MCQ_MULTI,
            QuestionType.TRUE_FALSE, QuestionType.FILL_GAP, QuestionType.ORDERING);
    static final List<String> TARGET_TABLES = List.of("result_notice_restore_checkpoint", "result_notice_suppression",
            "result_notice_erasure", "result_notice_retention_scope", "result_selection_risk", "result_selection_correction_effects", "result_selection_version",
            "result_selection_entry", "result_selection_scope", "result_notice_mail_attempt", "result_notice_mail_handoff",
            "result_notice_manual_mail", "result_notice_mail",
            "result_notice_operator_quiz", "result_notice_receipt", "result_notice", "result_notice_preferences","attempt_practice_language_selection",
            "attempt_practice_language_question", "attempt_practice_language_option", "attempt_practice_language_capture", "attempt_navigation",
            "attempt_result_notification_event", "attempt_scheduled_release", "result_release_configuration_receipts", "result_release_configuration_heads", "result_release_configurations", "attempt_timing", "attempt_start_binding", "attempt_allowance_scope", "attempt_unclassified_publication", "attempt_result_release", "attempt_result_created", "attempt_automatic_grade", "attempt_automatic_result", "attempt_finalization_intent", "attempt_submission", "attempt_accepted_response", "attempt_ungraded_activity", "attempt_trace_event", "attempt_trace_identity", "attempt_trace_stream",
            "attempt_command_receipt", "attempt_participant_subject", "attempt_lifecycle_state", "attempt_form_option",
            "attempt_form_item_option_order", "attempt_form_option_order", "attempt_form_item", "attempt_form_selection", "attempt_form", "attempt_policy_snapshot");
    SubmissionDataSource observer() { return (SubmissionDataSource) source; }
    TransactionTemplate tx;
    String username;
    UUID ownerId, quizId;
    String authoredExplanation;
    boolean manualFixtures;
    boolean retentionAuditFixtures;


    @BeforeEach void setup() {
        tx = new TransactionTemplate(manager); observer().reset();
        fixtureClock.now = Instant.parse("2026-11-05T12:00:00Z");
        imageStorage.preparing = false; imageStorage.calls = 0;
        useDirectMediaProjection();
        doAnswer(call -> new InitialParticipantViewMediaReader()
                .read(call.getArgument(0), call.getArgument(1), call.getArgument(2))).when(mediaReader).read(any(), any(), any());
        authoredExplanation = "protected-explanation";
        username = "acceptance-" + UUID.randomUUID().toString().substring(0, 12);
        // Commit the owner, both roles and the initial quiz before the scenario starts.
        tx.executeWithoutResult(status -> {
            ownerId = user(username, true);
            grant(ownerId, "ATTEMPT_READ", "ATTEMPT_CREATE");
            quizId = saveQuiz().getId();
        });
        authenticate(username);
    }

    @AfterEach void cleanup() {
        observer().reset(); SecurityContextHolder.clearContext();
        if (manualFixtures || retentionAuditFixtures) {
            // Only this disposable catalog is cleaned. All scenarios run with the original constraints/triggers.
            var retainedTables = new ArrayList<>(List.of(
                    "execution_audit_delivery", "execution_audit_fact", "execution_audit_export_incident"));
            if (manualFixtures) {
                retainedTables.addAll(List.of("manual_release_test_grants", "attempt_manual_release_receipt",
                        "attempt_assignment_start_binding", "assignment_versions", "assignments"));
            }
            sql.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection -> {
                try (var statement = connection.createStatement()) {
                    statement.execute("SET SESSION FOREIGN_KEY_CHECKS=0");
                    try {
                        for (String table : retainedTables) {
                            statement.execute("TRUNCATE TABLE " + table);
                        }
                    } finally {
                        statement.execute("SET SESSION FOREIGN_KEY_CHECKS=1");
                    }
                    return null;
                }
            });
        }
        var statements = new ArrayList<String>();
        TARGET_TABLES.forEach(table -> statements.add("DELETE FROM " + table));
        for (String table : List.of("question_translation_versions", "question_translation_streams",
                "question_revision_contract_bindings", "quiz_publication_receipts", "quiz_publication_heads",
                "quiz_revision_images", "quiz_publications", "quiz_revision_items", "question_option_revisions", "question_revisions",
                "quiz_revisions", "saved_image_bindings", "saved_image_versions", "media_assets", "quiz_questions", "question_tags", "question_source_confirmations", "questions", "quizzes",
                "categories", "user_roles", "users")) statements.add("DELETE FROM " + table);
        statements.add("DELETE rp FROM role_permissions rp JOIN roles r ON r.role_id=rp.role_id WHERE r.role_name LIKE 'acceptance-%'");
        statements.add("DELETE FROM roles WHERE role_name LIKE 'acceptance-%'");
        cleanupBatch.execute(statements);
    }




    @ParameterizedTest
    @CsvSource({"1213,40001,RETRYABLE", "2006,08006,PERSISTENCE_UNAVAILABLE"})
    void translatedReviewUsesReleasedCapturedExplanationAndPreservesSwitchFailures(
            int mysqlCode, String sqlState, AttemptStartException.Reason expectedFailure) {
        grant(ownerId, "QUESTION_UPDATE");
        var question = draft(QuestionType.TRUE_FALSE);
        var revision = publish(0, List.of(question));
        binding.bind(quizId, revision);
        var questionRevision = sql.queryForObject("""
                SELECT BIN_TO_UUID(question_revision_id) FROM quiz_revision_items WHERE quiz_revision_id=UUID_TO_BIN(?)
                """, (row, index) -> UUID.fromString(row.getString(1)), revision.toString());
        var manifest = authorTranslations.manifest(question, questionRevision);
        for (var language : Map.of("es", "Spanish", "fr", "French").entrySet()) {
            var fields = manifest.stream().map(field -> new QuestionTranslation.Field(field.key(), language.getValue()
                    + (field.key().kind() == QuestionTranslation.Kind.EXPLANATION ? " explanation" : " question"))).toList();
            authorTranslations.save(question, questionRevision, language.getKey(),
                    new QuestionTranslation.Save(UUID.randomUUID(), 0, fields));
        }
        var settings = new PracticeTranslationService.Settings(Set.of("es", "fr"), false);
        var command = command(revision, AnswerOrder.AUTHORED, "translation-release");
        var started = starts.startTranslated(command, new PracticeTranslationService.Selection(settings, "es",
                practiceTranslations.preview(command, settings).fingerprint()));
        var active = view(started.attemptId());
        assertThat(active.items().get(0).questionText()).isEqualTo("Spanish question");
        assertThat(active.result()).isNull();

        var item = delivery.read(started.attemptId()).form().items().get(0);
        var accepted = responses.accept(new ResponseAcceptanceService.Command(started.attemptId(), item.id(), 1,
                CommandReceipt.Key.from("translation-release-answer"), item.type(), input(item, true)));
        var submitted = submissions.submit(new AttemptSubmissionService.Command(started.attemptId(), accepted.stateVersion(), true,
                CommandReceipt.Key.from("translation-release-submit")));
        assertThat(results.finalizeSubmission(submitted.submissionId()).score().earned()).isEqualTo(1);
        var beforeRelease = view(started.attemptId());
        assertThat(beforeRelease.items()).isNull();
        assertThat(beforeRelease.language()).isNull();

        releases.release(submitted.submissionId());
        var review = views.review(started.attemptId(), true, true, true);
        assertThat(review.result().totalScore().earned()).isEqualTo(1);
        assertThat(review.result().items().get(0).explanation()).isEqualTo("Spanish explanation");
        assertThat(views.review(started.attemptId(), true, false, true).result().items().get(0).explanation()).isNull();
        assertThat(review.language().selected()).isEqualTo("es");
        assertThat(review.language().languageVersion()).isEqualTo(1);

        var commandId = UUID.randomUUID();
        var change = new PracticeTranslationService.Switch(started.attemptId(), commandId, 1, "fr");
        var reached = new AtomicBoolean();
        observer().beforeSql = (statement, connection) -> {
            // This submission lookup is reached through the released-review check.
            if (statement.contains("FROM attempt_submission WHERE attempt_id=UUID_TO_BIN(?) FOR SHARE")
                    && reached.compareAndSet(false, true))
                throw new SQLException("private review failure details", sqlState, mysqlCode);
        };
        try {
            assertThatThrownBy(() -> practiceTranslations.switchLanguage(change))
                    .isInstanceOfSatisfying(AttemptStartException.class, failure -> {
                        assertThat(failure.reason()).isEqualTo(expectedFailure);
                        assertThat(failure).hasNoCause().hasMessageNotContaining("private review failure details");
                        assertThat(failure.getSuppressed()).isEmpty();
                    });
            assertThat(reached).isTrue();
        } finally { observer().reset(); }

        assertThat(views.review(started.attemptId(), true, true, true)).isEqualTo(review);
        assertThat(sql.queryForObject("""
                SELECT COUNT(*) FROM attempt_practice_language_selection WHERE attempt_id=UUID_TO_BIN(?)
                """, Integer.class, started.attemptId().toString())).isEqualTo(1);
        assertThat(practiceTranslations.switchLanguage(change))
                .isEqualTo(new PracticeTranslationService.Switched("fr", 2, false, false));
        assertThat(practiceTranslations.switchLanguage(change))
                .isEqualTo(new PracticeTranslationService.Switched("fr", 2, false, true));
        var french = views.review(started.attemptId(), true, true, true);
        assertThat(french.language().selected()).isEqualTo("fr");
        assertThat(french.language().languageVersion()).isEqualTo(2);
        assertThat(french.items().get(0).questionText()).isEqualTo("French question");
        assertThat(french.result().items().get(0).explanation()).isEqualTo("French explanation");
        assertThat(french.result().totalScore()).isEqualTo(review.result().totalScore());
        assertThat(sql.queryForObject("""
                SELECT COUNT(*) FROM attempt_practice_language_selection WHERE attempt_id=UUID_TO_BIN(?)
                """, Integer.class, started.attemptId().toString())).isEqualTo(2);
    }

    record Fixture(UUID attempt,UUID submission,List<ParticipantForm.Item> items) { }
    private Fixture fixture(List<QuestionType> families,int answered,int correct) {
        return phases.prepare(() -> submittedFixture(families, answered, correct));
    }

    private Fixture submittedFixture(List<QuestionType> families, int answered, int correct) {
        var revision = publishNewQuiz(families);
        binding.bind(quizId,revision);
        var start=starts.start(command(revision,AnswerOrder.AUTHORED,"start-"+UUID.randomUUID()));
        var items=delivery.read(start.attemptId()).form().items();
        for(int i=0;i<answered;i++) responses.accept(new ResponseAcceptanceService.Command(start.attemptId(),items.get(i).id(),i+1,
                CommandReceipt.Key.from("answer-"+UUID.randomUUID()),items.get(i).type(),input(items.get(i),i<correct)));
        var ack=submissions.submit(new AttemptSubmissionService.Command(start.attemptId(),answered+1,true,CommandReceipt.Key.from("submit-"+UUID.randomUUID())));
        return new Fixture(start.attemptId(),ack.submissionId(),items);
    }
    private Fixture fixture(int size,int answered,int correct) {
        return fixture(Collections.nCopies(size,QuestionType.TRUE_FALSE),answered,correct);
    }
    @Test void resultSelectionUsesReleasedScoresAndRebuildsTheHighestAuthoritativeVersion() {
        var first = fixture(5, 5, 4);
        var firstResult = results.finalizeSubmission(first.submission());
        assertThatThrownBy(() -> selection.projectReleased(firstResult.id()))
                .isInstanceOfSatisfying(ResultSelection.Failure.class,
                        failure -> assertThat(failure.reason()).isEqualTo(ResultSelection.Reason.NOT_READY));
        assertThat(count("result_selection_entry")).isZero();

        releases.release(first.submission());
        var lag = metrics.timer("quizmaker.result.selection.release.lag", "version", "1");
        var measuredImports = lag.count();
        var measuredSeconds = lag.totalTime(TimeUnit.SECONDS);
        fixtureClock.now = fixtureClock.now.plusSeconds(3);
        var location = selection.projectReleased(firstResult.id());
        assertThat(selection.projectReleased(firstResult.id())).isEqualTo(location);
        assertThat(lag.count()).isEqualTo(measuredImports + 1);
        assertThat(lag.totalTime(TimeUnit.SECONDS)).isEqualTo(measuredSeconds + 3);
        fixtureClock.now = fixtureClock.now.plusSeconds(7);
        var retry = submitSelectionAttempt(startSelectionAttempt(firstResult.quizRevisionId(), false), 3);
        var retryResult = results.finalizeSubmission(retry.submission());
        releases.release(retry.submission());
        assertThat(selection.projectReleased(retryResult.id()).scopeId()).isEqualTo(location.scopeId());
        assertThat(selection.projectReleased(firstResult.id())).isEqualTo(location);
        assertThat(reconstructedSelection().read(location)).contains(new ResultSelection.View(
                new ResultSelection.Reference(retryResult.id(), 1, 6000),
                new ResultSelection.Reference(firstResult.id(), 1, 8000),
                new ResultSelection.Reference(firstResult.id(), 1, 8000), ResultSelection.SelectionKind.BEST_VALID));

        var v3 = new ResultSelection.Version(UUID.randomUUID(), firstResult.id(), 3, ResultSelection.Disposition.RELEASED, 8200);
        var v2 = new ResultSelection.Version(UUID.randomUUID(), firstResult.id(), 2, ResultSelection.Disposition.RELEASED, 8100);
        var applied = selectionCount("version", "applied");
        var stale = selectionCount("version", "stale");
        var replayed = selectionCount("version", "replayed");
        assertThat(selection.projectVersion(v3)).isEqualTo(v3);
        assertThat(selection.projectVersion(v2)).isEqualTo(v2);
        assertThat(selection.projectVersion(v3)).isEqualTo(v3);
        assertThat(selectionCount("version", "applied")).isEqualTo(applied + 1);
        assertThat(selectionCount("version", "stale")).isEqualTo(stale + 1);
        assertThat(selectionCount("version", "replayed")).isEqualTo(replayed + 1);
        assertThatThrownBy(() -> selection.projectVersion(new ResultSelection.Version(v3.eventId(), firstResult.id(), 3,
                ResultSelection.Disposition.RELEASED, 8300))).isInstanceOfSatisfying(ResultSelection.Failure.class,
                        failure -> assertThat(failure.reason()).isEqualTo(ResultSelection.Reason.CONFLICT));
        var selected = new ResultSelection.Reference(firstResult.id(), 3, 8200);
        assertThat(selection.read(location).orElseThrow().selected()).isEqualTo(selected);
        assertThat(count("result_selection_version")).isEqualTo(4);

        sql.update("UPDATE result_selection_entry SET current_version=1,basis_points=8000 WHERE result_id=UUID_TO_BIN(?)",
                firstResult.id().toString());
        assertThat(reconstructedSelection().read(location).orElseThrow().selected().basisPoints()).isEqualTo(8000);
        var repaired = selectionCount("rebuild", "drift_repaired");
        var clean = selectionCount("rebuild", "rebuilt");
        assertThat(reconstructedSelection().rebuild(location).selected()).isEqualTo(selected);
        assertThat(reconstructedSelection().rebuild(location).selected()).isEqualTo(selected);
        assertThat(selectionCount("rebuild", "drift_repaired")).isEqualTo(repaired + 1);
        assertThat(selectionCount("rebuild", "rebuilt")).isEqualTo(clean + 1);
        assertThat(count("result_selection_version")).isEqualTo(4);
        assertThat(results.finalizeSubmission(first.submission()).score().basisPoints()).isEqualTo(8000);
    }

    @Test void resultSelectionKeepsRealZeroAndDifferentPublicationsSeparate() {
        var first = fixture(3, 3, 0);
        var firstResult = results.finalizeSubmission(first.submission());
        releases.release(first.submission());
        var firstLocation = selection.projectReleased(firstResult.id());
        assertThat(selection.read(firstLocation).orElseThrow().best().basisPoints()).isZero();

        fixtureClock.now = fixtureClock.now.plusSeconds(10);
        draft(QuestionType.TRUE_FALSE);
        var allAuthoredQuestions = tx.execute(status -> questions.findAll().stream().map(Question::getId).toList());
        var revision = publish(1, allAuthoredQuestions);
        binding.bind(quizId, revision);
        var base = command(revision, AnswerOrder.AUTHORED, UUID.randomUUID().toString());
        var start = starts.start(new AttemptStartService.Command(base.version(), base.quizId(), base.content(), 2,
                base.key(), base.preset(), base.context(), base.legacyMode(), base.answerOrder()));
        var next = submitSelectionAttempt(start, 3);
        var nextResult = results.finalizeSubmission(next.submission());
        releases.release(next.submission());
        var nextLocation = selection.projectReleased(nextResult.id());

        assertThat(nextLocation.scopeId()).isNotEqualTo(firstLocation.scopeId());
        assertThat(selection.read(firstLocation).orElseThrow().selected().resultId()).isEqualTo(firstResult.id());
        assertThat(selection.read(nextLocation).orElseThrow().selected().resultId()).isEqualTo(nextResult.id());
        var crossed = new ResultSelection.Location(firstLocation.scopeId(), firstLocation.scope(), nextResult.id());
        assertThat(selection.read(crossed)).isEmpty();
    }

    @Test void resultSelectionBreaksTiesByDurationThenCompletionAndStableId() {
        var first = fixture(2, 2, 1);
        var slow = results.finalizeSubmission(first.submission());
        releases.release(first.submission());
        var scope = selection.projectReleased(slow.id());
        fixtureClock.now = fixtureClock.now.plusSeconds(10);
        var earlier = selectionAttemptWithDuration(slow.quizRevisionId(), 5);
        var slower = selectionAttemptWithDuration(slow.quizRevisionId(), 8);
        var equallyFastButLater = selectionAttemptWithDuration(slow.quizRevisionId(), 5);
        var previous = new ResultSelection.Version(UUID.randomUUID(), slow.id(), 2, ResultSelection.Disposition.INVALID, null);
        selection.projectVersion(previous);
        var ties = selectionCount("read", "best_score_tie");
        var tied = selection.read(scope).orElseThrow();
        assertThat(tied.best().resultId()).isEqualTo(earlier.id());
        assertThat(tied.latest().resultId()).isEqualTo(equallyFastButLater.id());
        assertThat(selectionCount("read", "best_score_tie")).isEqualTo(ties + 1);
        assertThat(slower.id()).isNotEqualTo(earlier.id());

        fixtureClock.now = fixtureClock.now.plusSeconds(5);
        var identicalA = selectionAttemptWithDuration(slow.quizRevisionId(), 0);
        var identicalB = selectionAttemptWithDuration(slow.quizRevisionId(), 0);
        var expected = Stream.of(identicalA.id(), identicalB.id()).min(Comparator.comparing(UUID::toString)).orElseThrow();
        assertThat(selection.rebuild(scope).best().resultId()).isEqualTo(expected);
    }

    @Test void resultSelectionRollsBackReachedWritesAndAllowsAnIndependentLearnerToCommit() throws Exception {
        var first = fixture(2, 2, 1);
        var result = results.finalizeSubmission(first.submission());
        releases.release(first.submission());
        var peerName = "acceptance-" + UUID.randomUUID().toString().substring(0, 12);
        var peerId = user(peerName, false);
        grant(peerId, "ATTEMPT_READ", "ATTEMPT_CREATE", "QUESTION_UPDATE", "QUESTION_ADMIN");
        authenticate(peerName);
        var peerAttempt = submitSelectionAttempt(startSelectionAttempt(result.quizRevisionId(), false), 1);
        var peerResult = results.finalizeSubmission(peerAttempt.submission());
        releases.release(peerAttempt.submission());

        var inserted = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var holderThread = new AtomicReference<Thread>();
        observer().afterSql = (statement, connection) -> {
            if (Thread.currentThread() == holderThread.get() && statement.contains("INSERT INTO result_selection_version")) {
                inserted.countDown();
                await(finish);
                throw new SQLException("private selection test marker", "HY000", 0);
            }
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var holder = pool.submit(() -> {
                holderThread.set(Thread.currentThread());
                return selection.projectReleased(result.id());
            });
            assertThat(inserted.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(count("result_selection_entry")).isZero();
            var peer = pool.submit(() -> selection.projectReleased(peerResult.id())).get(10, TimeUnit.SECONDS);
            assertThat(reconstructedSelection().read(peer).orElseThrow().best().resultId()).isEqualTo(peerResult.id());
            assertThat(holder.isDone()).isFalse();
            finish.countDown();
            assertThatThrownBy(() -> holder.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(ResultSelection.Failure.class)
                    .satisfies(failure -> {
                        assertThat(failure.getCause().getCause()).isNull();
                        assertThat(failure.getCause().getSuppressed()).isEmpty();
                        assertThat(failure.getCause().getMessage()).doesNotContain("private selection test marker");
                    });
            assertThat(count("result_selection_entry")).isEqualTo(1);
        } finally {
            finish.countDown();
            pool.shutdownNow();
            observer().reset();
        }
        var transaction = AttemptTransactions.readCommitted(manager);
        transaction.executeWithoutResult(status -> {
            assertThat(selection.projectReleased(result.id()).scope().subjectId()).isEqualTo(ownerId);
            status.setRollbackOnly();
        });
        assertThat(count("result_selection_entry")).isEqualTo(1);
        var committed = selection.projectReleased(result.id());
        assertThat(reconstructedSelection().read(committed).orElseThrow().best().resultId()).isEqualTo(result.id());
        assertThat(count("result_selection_version")).isEqualTo(2);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void resultSelectionMetricsFollowSavepointRollback(boolean preserveEarlierImport) {
        var first = fixture(2, 2, 1);
        var earlier = results.finalizeSubmission(first.submission());
        releases.release(first.submission());
        var second = submitSelectionAttempt(startSelectionAttempt(earlier.quizRevisionId(), false), 2);
        var later = results.finalizeSubmission(second.submission());
        releases.release(second.submission());

        var jdbcManager = new DataSourceTransactionManager(source);
        var projection = reconstructedSelection(jdbcManager);
        var transaction = AttemptTransactions.readCommitted(jdbcManager);
        var applied = selectionCount("release", "applied");
        var replayed = selectionCount("release", "replayed");
        var lag = metrics.timer("quizmaker.result.selection.release.lag", "version", "1");
        var lagMeasurements = lag.count();
        long retained = preserveEarlierImport ? 1 : 0;

        transaction.executeWithoutResult(status -> {
            if (preserveEarlierImport) projection.projectReleased(earlier.id());
            var beforeImport = status.createSavepoint();
            var provisional = projection.projectReleased(later.id());
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM result_selection_version", Long.class)).isEqualTo(retained + 1);
            var afterImport = status.createSavepoint();
            assertThat(projection.projectReleased(later.id())).isEqualTo(provisional);
            status.rollbackToSavepoint(afterImport);
            status.releaseSavepoint(afterImport);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM result_selection_version", Long.class)).isEqualTo(retained + 1);
            status.rollbackToSavepoint(beforeImport);
            status.releaseSavepoint(beforeImport);
        });

        assertThat(count("result_selection_version")).isEqualTo(retained);
        org.assertj.core.api.SoftAssertions.assertSoftly(check -> {
            check.assertThat(selectionCount("release", "applied")).as("committed imports").isEqualTo(applied + retained);
            check.assertThat(selectionCount("release", "replayed")).as("committed replays").isEqualTo(replayed);
            check.assertThat(lag.count()).as("committed lag measurements").isEqualTo(lagMeasurements + retained);
        });

        var committed = projection.projectReleased(later.id());
        assertThat(projection.read(committed).orElseThrow().best().resultId()).isEqualTo(later.id());
        assertThat(count("result_selection_version")).isEqualTo(retained + 1);
        assertThat(selectionCount("release", "applied")).isEqualTo(applied + retained + 1);
        assertThat(lag.count()).isEqualTo(lagMeasurements + retained + 1);
    }

    @Test void resultSelectionSerializesAnExactConcurrentImportOnItsScope() throws Exception {
        var attempt = fixture(2, 2, 1);
        var result = results.finalizeSubmission(attempt.submission());
        releases.release(attempt.submission());
        var firstWrite = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO result_selection_version") && reached.compareAndSet(false, true)) {
                firstWrite.countDown();
                await(releaseFirst);
            }
        };
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> selection.projectReleased(result.id()));
            assertThat(firstWrite.await(10, TimeUnit.SECONDS)).isTrue();
            var duplicate = workers.submit(() -> reconstructedSelection().projectReleased(result.id()));
            awaitReleaseLockWait("result_selection_scope");
            assertThat(duplicate.isDone()).isFalse();
            assertThat(count("result_selection_version")).isZero();
            releaseFirst.countDown();
            var committed = first.get(10, TimeUnit.SECONDS);
            assertThat(duplicate.get(10, TimeUnit.SECONDS)).isEqualTo(committed);
            assertThat(reconstructedSelection().read(committed).orElseThrow().selected().resultId()).isEqualTo(result.id());
            assertThat(count("result_selection_version")).isEqualTo(1);
        } finally {
            releaseFirst.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
            observer().reset();
        }
    }

    @Test void resultSelectionReadsAreBoundedAcrossMultipleAttemptsAndDoNotReadAnswers() {
        var first = fixture(5, 5, 4);
        var result = results.finalizeSubmission(first.submission());
        releases.release(first.submission());
        var scope = selection.projectReleased(result.id());
        observer().selects.clear();
        assertThat(selection.read(scope).orElseThrow().best().basisPoints()).isEqualTo(8000);
        var single = List.copyOf(observer().selects);
        for (int index = 0; index < 6; index++) selectionAttemptWithDuration(result.quizRevisionId(), 1);
        assertThat(count("result_selection_entry")).isEqualTo(7);
        observer().selects.clear();
        assertThat(selection.read(scope).orElseThrow().best().basisPoints()).isEqualTo(8000);
        assertThat(observer().selects).containsExactlyElementsOf(single);
        assertThat(single).hasSize(5).noneMatch(query -> query.contains("attempt_form_item")
                || query.contains("attempt_automatic_grade") || query.contains("attempt_accepted_response"));
        observer().selects.clear();
        assertThat(selection.projectReleased(result.id())).isEqualTo(scope);
        assertThat(observer().selects).hasSize(1).noneMatch(query -> query.contains("attempt_form_item"));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void resultSelectionRecoversEitherOutcomeOfALostCommitAcknowledgement(boolean committed) {
        var attempt = fixture(2, 2, 1);
        var result = results.finalizeSubmission(attempt.submission());
        releases.release(attempt.submission());
        var switchForCommit = committed ? observer().failAfterCommit : observer().failBeforeCommit;
        switchForCommit.set(true);
        assertThatThrownBy(() -> selection.projectReleased(result.id())).isInstanceOfSatisfying(
                ResultSelection.Failure.class, failure -> {
                    assertThat(failure.reason()).isEqualTo(ResultSelection.Reason.UNAVAILABLE);
                    assertThat(failure.getCause()).isNull();
                });
        assertThat(switchForCommit).isFalse();
        assertThat(count("result_selection_version")).isEqualTo(committed ? 1 : 0);
        var scope = reconstructedSelection().projectReleased(result.id());
        assertThat(selection.projectReleased(result.id())).isEqualTo(scope);
        assertThat(selection.read(scope).orElseThrow().selected().basisPoints()).isEqualTo(5000);
        assertThat(count("result_selection_version")).isEqualTo(1);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void resultSelectionRestoresOnlyTheCapturedStillEligibleRiskPredecessor(boolean cancelled) {
        var revision = publish(0, drafts(Collections.nCopies(5, QuestionType.TRUE_FALSE)));
        binding.bind(quizId, revision);
        var initial = submitSelectionAttempt(startSelectionAttempt(revision, true), 4);
        var saved = bindManualFixture(initial, manualRule(), true);
        var operator = "acceptance-" + UUID.randomUUID().toString().substring(0, 12);
        var operatorId = user(operator, true);
        grantManual(operatorId, saved.assignment(), saved.organization());
        authenticate(operator);
        var release = manualCommand(saved);
        release.release(saved.command());
        var scope = selection.projectReleased(saved.result().id());
        assertThat(selection.read(scope).orElseThrow().selected().basisPoints()).isEqualTo(8000);

        fixtureClock.now = time.get().plusSeconds(1);
        authenticate(username);
        // Only future risk policy authorization and assignment context are fixture inputs.
        // The timed start, submission, grade, manual release and selection transactions are real.
        var transaction = AttemptTransactions.readCommitted(manager);
        assertThatThrownBy(() -> transaction.execute(status -> bindSelectionRisk(saved, 2)))
                .isInstanceOfSatisfying(ResultSelection.Failure.class,
                        failure -> assertThat(failure.reason()).isEqualTo(ResultSelection.Reason.CONFLICT));
        assertThat(count("result_selection_risk")).isZero();
        assertThat(count("attempt_assignment_start_binding")).isEqualTo(1);

        var consent = transaction.execute(status -> bindSelectionRisk(saved, 1));
        assertThat(selection.recordRiskConsent(consent)).isEqualTo(consent);
        assertThat(selection.read(scope).orElseThrow().selectionKind()).isEqualTo(ResultSelection.SelectionKind.BEST_VALID);
        if (cancelled) {
            var cancellationId = UUID.randomUUID();
            assertThatThrownBy(() -> selection.cancelRiskWithoutResult(consent.attemptId(), cancellationId))
                    .isInstanceOfSatisfying(ResultSelection.Failure.class,
                            failure -> assertThat(failure.reason()).isEqualTo(ResultSelection.Reason.CONFLICT));
            transaction.executeWithoutResult(status -> {
                var started = lifecycle.lock(consent.attemptId());
                // The future cancellation owner supplies the already-authorized terminal outcome.
                var cancel = (AttemptLifecycle.Advance) AttemptLifecycle.cancel(started.state());
                lifecycle.save(consent.attemptId(), started.rowVersion(), cancel.state());
                selection.cancelRiskWithoutResult(consent.attemptId(), cancellationId);
            });
            reconstructedSelection().cancelRiskWithoutResult(consent.attemptId(), cancellationId);
            assertThat(count("attempt_automatic_result")).isEqualTo(1);
            var result = reconstructedSelection().rebuild(scope);
            assertThat(result.selected()).isEqualTo(new ResultSelection.Reference(saved.result().id(), 1, 8000));
            assertThat(result.selectionKind()).isEqualTo(ResultSelection.SelectionKind.RESTORED);
            return;
        }
        var riskAttempt = submitSelectionAttempt(consent.attemptId(), 3);
        var riskResult = results.finalizeSubmission(riskAttempt.submission());
        time.set(fixtureClock.now.plusSeconds(1));
        authenticate(operator);
        release.release(new ManualResultReleaseService.Command(riskAttempt.submission(), riskResult.id(), UUID.randomUUID()));
        assertThat(selection.projectReleased(riskResult.id()).scopeId()).isEqualTo(scope.scopeId());
        var riskView = reconstructedSelection().read(scope).orElseThrow();
        assertThat(riskView.best().basisPoints()).isEqualTo(8000);
        assertThat(riskView.selected()).isEqualTo(new ResultSelection.Reference(riskResult.id(), 1, 6000));
        assertThat(riskView.selectionKind()).isEqualTo(ResultSelection.SelectionKind.RISK_RESULT);

        var correction = new ResultSelection.Version(UUID.randomUUID(), saved.result().id(), 2,
                ResultSelection.Disposition.RELEASED, 8200);
        var invalidation = new ResultSelection.Version(UUID.randomUUID(), riskResult.id(), 2,
                ResultSelection.Disposition.TECHNICALLY_INVALID, null);
        selection.projectVersion(invalidation);
        selection.projectVersion(correction);
        assertThat(selection.projectVersion(invalidation)).isEqualTo(invalidation);
        var restored = reconstructedSelection().rebuild(scope);
        assertThat(restored.selected()).isEqualTo(new ResultSelection.Reference(saved.result().id(), 2, 8200));
        assertThat(restored.selectionKind()).isEqualTo(ResultSelection.SelectionKind.RESTORED);

        selection.projectVersion(new ResultSelection.Version(UUID.randomUUID(), saved.result().id(), 3,
                ResultSelection.Disposition.INVALID, null));
        assertThat(selection.read(scope).orElseThrow().selected()).isNull();
        assertThat(selection.read(scope).orElseThrow().selectionKind()).isEqualTo(ResultSelection.SelectionKind.UNRESOLVED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"committed_start", "committed_answer", "answer_in_start_transaction"})
    void resultSelectionRefusesFreshRiskConsentAfterStartOrParticipation(String scenario) {
        var released = selectionRiskFixture();
        var transaction = AttemptTransactions.readCommitted(manager);
        var predecessor = selection.read(released.scope()).orElseThrow().selected();
        if (scenario.equals("answer_in_start_transaction")) {
            assertThatThrownBy(() -> transaction.execute(status -> {
                var consent = prepareSelectionRisk(released.saved(), predecessor);
                answerFirstSelectionItem(consent.attemptId());
                assertThat(count("attempt_accepted_response")).isEqualTo(6);
                return selection.recordRiskConsent(consent);
            })).isInstanceOfSatisfying(ResultSelection.Failure.class,
                    failure -> assertThat(failure.reason()).isEqualTo(ResultSelection.Reason.CONFLICT));
            assertThat(count("attempt_accepted_response")).isEqualTo(5);
        } else {
            var consent = transaction.execute(status -> prepareSelectionRisk(released.saved(), predecessor));
            if (scenario.equals("committed_answer")) {
                answerFirstSelectionItem(consent.attemptId());
                assertThat(count("attempt_accepted_response")).isEqualTo(6);
            }
            assertThatThrownBy(() -> transaction.execute(status -> selection.recordRiskConsent(consent)))
                    .isInstanceOfSatisfying(ResultSelection.Failure.class,
                            failure -> assertThat(failure.reason()).isEqualTo(ResultSelection.Reason.CONFLICT));
        }
        assertThat(count("result_selection_risk")).isZero();
        assertThat(selection.read(released.scope()).orElseThrow().selected()).isEqualTo(predecessor);
    }

    @Test void resultSelectionOrdersRiskCommitmentsMadeAtTheSameClockInstant() {
        var released = selectionRiskFixture();
        var startingAt = fixtureClock.now;
        time.set(startingAt);
        var sixty = releaseNextSelectionRisk(released, 3);
        assertThat(selection.read(released.scope()).orElseThrow().selected().basisPoints()).isEqualTo(6000);
        var forty = releaseNextSelectionRisk(released, 2);
        assertThat(fixtureClock.now).isEqualTo(startingAt);
        assertThat(sql.queryForObject("SELECT COUNT(DISTINCT started_at) FROM result_selection_risk", Integer.class)).isEqualTo(1);
        assertThat(sql.queryForList("""
                SELECT BIN_TO_UUID(attempt_id) FROM result_selection_risk ORDER BY consent_sequence
                """, String.class)).containsExactly(sixty.attemptId().toString(), forty.attemptId().toString());
        var winner = new ResultSelection.Reference(forty.id(), 1, 4000);
        assertThat(selection.read(released.scope()).orElseThrow().selected()).isEqualTo(winner);
        assertThat(reconstructedSelection().rebuild(released.scope()).selected()).isEqualTo(winner);
    }

    @Test void resultSelectionRequiresTheActualScheduledPublication() {
        var scheduled = scheduled(2);
        assertThatThrownBy(() -> selection.projectReleased(scheduled.result().id()))
                .isInstanceOfSatisfying(ResultSelection.Failure.class,
                        failure -> assertThat(failure.reason()).isEqualTo(ResultSelection.Reason.NOT_READY));
        assertThat(count("result_selection_scope")).isZero();
        time.set(due);
        assertThat(worker().execute(scheduled.attempt().submission()).outcome())
                .isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
        var location = selection.projectReleased(scheduled.result().id());
        assertThat(selection.read(location).orElseThrow().selected())
                .isEqualTo(new ResultSelection.Reference(scheduled.result().id(), 1, 10000));
    }

    private record SelectionRiskFixture(ManualFixture saved, ResultSelection.Location scope, String operator) { }

    private SelectionRiskFixture selectionRiskFixture() {
        var revision = publish(0, drafts(Collections.nCopies(5, QuestionType.TRUE_FALSE)));
        binding.bind(quizId, revision);
        var initial = submitSelectionAttempt(startSelectionAttempt(revision, true), 4);
        var saved = bindManualFixture(initial, manualRule(), true);
        var operator = "acceptance-" + UUID.randomUUID().toString().substring(0, 12);
        grantManual(user(operator, true), saved.assignment(), saved.organization());
        authenticate(operator);
        manualCommand(saved).release(saved.command());
        var scope = selection.projectReleased(saved.result().id());
        fixtureClock.now = time.get().plusSeconds(1);
        authenticate(username);
        return new SelectionRiskFixture(saved, scope, operator);
    }

    private AutomaticResult releaseNextSelectionRisk(SelectionRiskFixture released, int correct) {
        authenticate(username);
        var predecessor = selection.read(released.scope()).orElseThrow().selected();
        var consent = rc(() -> selection.recordRiskConsent(prepareSelectionRisk(released.saved(), predecessor)));
        var attempt = submitSelectionAttempt(consent.attemptId(), correct);
        var grade = results.finalizeSubmission(attempt.submission());
        authenticate(released.operator());
        manualCommand(released.saved()).release(
                new ManualResultReleaseService.Command(attempt.submission(), grade.id(), UUID.randomUUID()));
        assertThat(selection.projectReleased(grade.id()).scopeId()).isEqualTo(released.scope().scopeId());
        return grade;
    }

    private void answerFirstSelectionItem(UUID attemptId) {
        var item = delivery.read(attemptId).form().items().get(0);
        responses.accept(new ResponseAcceptanceService.Command(attemptId, item.id(), 1,
                CommandReceipt.Key.from(UUID.randomUUID().toString()), item.type(), input(item, true)));
    }

    private ResultSelection.RiskConsent bindSelectionRisk(ManualFixture saved, long predecessorVersion) {
        return selection.recordRiskConsent(prepareSelectionRisk(saved,
                new ResultSelection.Reference(saved.result().id(), predecessorVersion, saved.result().score().basisPoints())));
    }

    private ResultSelection.RiskConsent prepareSelectionRisk(ManualFixture saved, ResultSelection.Reference predecessor) {
        var risk = startSelectionAttempt(saved.result().quizRevisionId(), true);
        bindManualAttempt(risk.attemptId(), saved.assignment(), saved.version());
        var snapshot = sql.queryForObject("""
                SELECT BIN_TO_UUID(policy_snapshot_id) FROM attempt_timing WHERE attempt_id=UUID_TO_BIN(?)
                """, String.class, risk.attemptId().toString());
        return new ResultSelection.RiskConsent(UUID.randomUUID(), risk.attemptId(),
                UUID.fromString(snapshot), fixtureClock.now, fixtureClock.now.plusSeconds(600),
                predecessor.resultId(), predecessor.version());
    }

    private double selectionCount(String operation, String outcome) {
        return metrics.counter("quizmaker.result.selection", "version", "1", "operation", operation, "outcome", outcome).count();
    }

    @Test void resultSelectionDoesNotLogPrivateBoundValuesDuringWriteOrReplay() {
        var attempt = fixture(2, 2, 1);
        var result = results.finalizeSubmission(attempt.submission());
        releases.release(attempt.submission());
        var bind = (Logger) LoggerFactory.getLogger("org.springframework.jdbc.core.StatementCreatorUtils");
        var statements = (Logger) LoggerFactory.getLogger(JdbcTemplate.class);
        var bindLevel = bind.getLevel();
        var statementLevel = statements.getLevel();
        var captured = new ListAppender<ILoggingEvent>();
        captured.start();
        bind.addAppender(captured);
        statements.addAppender(captured);
        bind.setLevel(Level.TRACE);
        statements.setLevel(Level.DEBUG);
        try {
            assertThat(sql.queryForObject("SELECT ?", String.class, "selection-parameter-positive-control"))
                    .isEqualTo("selection-parameter-positive-control");
            assertThat(captured.list).anyMatch(event -> event.getFormattedMessage().contains("selection-parameter-positive-control"));
            captured.list.clear();

            var scope = selection.projectReleased(result.id());
            assertThat(selection.projectReleased(result.id())).isEqualTo(scope);
            assertThat(selection.read(scope).orElseThrow().best().basisPoints()).isEqualTo(5000);
            assertThat(captured.list).anyMatch(event -> event.getFormattedMessage().contains("INSERT INTO result_selection_version"));
            assertThat(captured.list).anyMatch(event -> event.getFormattedMessage().contains("result_selection_entry"));
            assertThat(captured.list).noneMatch(event -> event.getLoggerName().equals(bind.getName())
                    || event.getFormattedMessage().contains(result.id().toString())
                    || event.getFormattedMessage().contains(ownerId.toString())
                    || event.getFormattedMessage().contains("5000"));
        } finally {
            bind.detachAppender(captured);
            statements.detachAppender(captured);
            bind.setLevel(bindLevel);
            statements.setLevel(statementLevel);
            captured.stop();
        }
    }

    private ResultSelectionService reconstructedSelection() {
        return reconstructedSelection(new DataSourceTransactionManager(source));
    }

    private ResultSelectionService reconstructedSelection(PlatformTransactionManager independent) {
        return new ResultSelectionServiceImpl(new JdbcResultSelectionRepository(named()),
                transactional(ResultReleaseRepository.class, new JdbcResultReleaseRepository(named()), independent),
                lifecycle, fixtureClock, independent, metrics, context);
    }

    private AutomaticResult selectionAttemptWithDuration(UUID revision, long seconds) {
        var started = startSelectionAttempt(revision, false);
        fixtureClock.now = fixtureClock.now.plusSeconds(seconds);
        var completed = submitSelectionAttempt(started, 1);
        var result = results.finalizeSubmission(completed.submission());
        releases.release(completed.submission());
        selection.projectReleased(result.id());
        return result;
    }

    private AttemptStartService.Result startSelectionAttempt(UUID revision, boolean timed) {
        var base = command(revision, AnswerOrder.AUTHORED, UUID.randomUUID().toString());
        if (!timed) return starts.start(base);
        return starts.start(new AttemptStartService.Command(base.version(), base.quizId(), base.content(),
                base.publicationVersion(), base.key(), base.preset(), base.context(), base.legacyMode(), base.answerOrder(),
                base.draftsEnabled(), base.navigation(), base.delivery(), base.selection(), base.attemptLimit(),
                new TimingPolicy(TimingMode.TOTAL_ATTEMPT, Duration.ofMinutes(10), null)));
    }

    private Fixture submitSelectionAttempt(AttemptStartService.Result started, int correct) {
        return submitSelectionAttempt(started.attemptId(), correct);
    }

    private Fixture submitSelectionAttempt(UUID attempt, int correct) {
        var items = delivery.read(attempt).form().items();
        for (int index = 0; index < items.size(); index++) {
            var item = items.get(index);
            responses.accept(new ResponseAcceptanceService.Command(attempt, item.id(), index + 1,
                    CommandReceipt.Key.from(UUID.randomUUID().toString()), item.type(), input(item, index < correct)));
        }
        var submit = submissions.submit(new AttemptSubmissionService.Command(attempt, items.size() + 1, true,
                CommandReceipt.Key.from(UUID.randomUUID().toString())));
        return new Fixture(attempt, submit.submissionId(), items);
    }

    private ObjectNode authored(QuestionType type) {
        String content=switch(type) {
            case MCQ_SINGLE -> "{\"options\":[{\"id\":\"a\",\"text\":\"Paris\",\"correct\":true},{\"id\":\"b\",\"text\":\"Rome\",\"correct\":false}]}";
            case MCQ_MULTI -> "{\"options\":[{\"id\":\"a\",\"text\":\"A\",\"correct\":true},{\"id\":\"b\",\"text\":\"B\",\"correct\":false},{\"id\":\"c\",\"text\":\"C\",\"correct\":true}]}";
            case COMPLIANCE -> "{\"statements\":[{\"id\":1,\"text\":\"One\",\"compliant\":true},{\"id\":2,\"text\":\"Two\",\"compliant\":false},{\"id\":3,\"text\":\"Three\",\"compliant\":true}]}";
            case HOTSPOT -> "{\"imageUrl\":\"https://source.example.invalid/diagram\",\"imageDescription\":\"Three shapes\",\"regions\":[{\"id\":1,\"x\":0,\"y\":0,\"width\":20,\"height\":20,\"correct\":true,\"label\":\"Circle\",\"description\":\"Upper circle\"},{\"id\":2,\"x\":0,\"y\":0,\"width\":0,\"height\":0,\"correct\":false},{\"id\":3,\"x\":50,\"y\":10,\"width\":30,\"height\":40,\"correct\":true}]}";
            case TRUE_FALSE -> "{\"answer\":true}";
            case OPEN -> "{\"answer\":\"Paris\"}";
            case MATCHING -> "{\"left\":[{\"id\":1,\"text\":\"Apple\",\"matchId\":10},{\"id\":2,\"text\":\"Banana\",\"matchId\":11}],\"right\":[{\"id\":10,\"text\":\"Red\"},{\"id\":11,\"text\":\"Yellow\"}]}";
            case FILL_GAP -> "{\"text\":\"Capital: {1}\",\"gaps\":[{\"id\":1,\"answer\":\"Paris\"}]}";
            case ORDERING -> "{\"items\":[{\"id\":1,\"text\":\"One\"},{\"id\":2,\"text\":\"Two\"}],\"correctOrder\":[2,1]}";
            default -> throw new AssertionError(type);
        };
        try { return (ObjectNode)json.readTree(content); } catch(Exception failure) { throw new AssertionError(failure); }
    }
    private ObjectNode input(ParticipantForm.Item item,boolean correct) {
        var value=json.createObjectNode();
        switch(item.type()) {
            case TRUE_FALSE -> value.put("answer",correct);
            case OPEN -> value.put("answer", correct ? " pARIS " : "Rome");
            case MATCHING -> {
                var matching = (ParticipantContent.Matching) item.content();
                var pairs = value.putArray("matches");
                pairs.addObject().put("leftId", matching.left().get(0).id().toString())
                        .put("rightId", matching.right().get(correct ? 0 : 1).id().toString());
                pairs.addObject().put("leftId", matching.left().get(1).id().toString())
                        .put("rightId", matching.right().get(1).id().toString());
            }
            case COMPLIANCE -> {
                var statements = ((ParticipantContent.Compliance) item.content()).statements();
                var selected = value.putArray("selectedStatementIds").add(statements.get(0).id().toString());
                if (correct) selected.add(statements.get(2).id().toString());
            }
            case MCQ_SINGLE -> value.put("selectedOptionId",((ParticipantContent.Choices)item.content()).options().get(correct?0:1).id().toString());
            case MCQ_MULTI -> {
                var options=((ParticipantContent.Choices)item.content()).options();
                var selected=value.putArray("selectedOptionIds").add(options.get(0).id().toString());
                if(correct) selected.add(options.get(2).id().toString()); // Partial selections receive zero.
            }
            case ORDERING -> {
                var options=((ParticipantContent.Ordering)item.content()).items();
                value.putArray("orderedItemIds").add(options.get(correct?1:0).id().toString()).add(options.get(correct?0:1).id().toString());
            }
            case FILL_GAP -> value.putArray("answers").addObject().put("gapId",1).put("answer",correct?" Paris ":"Rome");
            default -> throw new AssertionError(item.type());
        }
        return value;
    }

    private long count(String table) { return tx.execute(s -> sql.queryForObject("SELECT COUNT(*) FROM " + table, Long.class)); }
    private long releaseEvents() { return tx.execute(s -> sql.queryForObject(
            "SELECT COUNT(*) FROM attempt_trace_event WHERE event_type='RESULT_RELEASED'", Long.class)); }
    private ParticipantAttemptView view(UUID id) { return (ParticipantAttemptView) views.read(id); }
    private ImmediateResultReleaseService restarted() {
        return new ImmediateResultReleaseServiceImpl(context.getBean(SubmittedAttemptSource.class),
                context.getBean(QuizPracticeSourceService.class),
                new JdbcAutomaticResultRepository(context.getBean(org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate.class)),
                new JdbcResultReleaseRepository(context.getBean(org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate.class)),
                context.getBean(ExecutionTraceService.class),
                transactional(ResultNotificationEventRepository.class, new JdbcResultNotificationEventRepository(named()), manager),
                context.getBean(Clock.class), metrics, manager);
    }
    private MockMvc mvc() {
        return org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                new ParticipantAttemptViewController(context.getBean(ParticipantAttemptViewService.class),
                        Optional.of(context.getBean(UngradedParticipantService.class))))
                .setControllerAdvice(new ParticipantAttemptViewErrorHandler())
                .setMessageConverters(new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter(json)).build();
    }
    private void reject(UUID id, ResultReleaseException.Reason reason) {
        assertThatThrownBy(() -> releases.release(id)).isInstanceOfSatisfying(ResultReleaseException.class,
                failure -> assertThat(failure.reason()).isEqualTo(reason)).hasNoCause();
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void realFiveFamilyFlowWithholdsUntilReleaseThenProjectsSavedAnswersAndExactScore(boolean correct) throws Exception {
        var fixture = fixture(FAMILIES, 5, correct ? 5 : 0);
        assertThat(view(fixture.attempt()).result()).isNull();
        var result = results.finalizeSubmission(fixture.submission());
        assertThat(view(fixture.attempt()).result()).isNull();
        mvc().perform(get("/api/v2/attempts/{id}/review", fixture.attempt()).principal(SecurityContextHolder.getContext().getAuthentication())
                .param("includeCorrectAnswers", "true")).andExpect(status().isConflict());
        var first = releases.release(fixture.submission());
        assertThat(first.replayed()).isFalse();
        var rendered = view(fixture.attempt());
        assertThat(rendered.contentVisibility()).isEqualTo(ParticipantViewDisclosureReader.ContentVisibility.VISIBLE);
        assertThat(rendered.result().totalScore()).isEqualTo(new ParticipantResultView.Score(correct ? 5 : 0, 5, correct ? 10000 : 0));
        assertThat(rendered.result().reviewAvailable()).isTrue();
        assertThat(rendered.result().items()).extracting(ParticipantResultView.Item::formItemId)
                .containsExactlyElementsOf(fixture.items().stream().map(ParticipantForm.Item::id).toList());
        assertThat(rendered.result().items()).allSatisfy(item -> {
            assertThat(item.correctness()).isEqualTo(correct);
            assertThat(item.score()).isEqualTo(correct ? 1 : 0);
            assertThat(item.responseState()).isEqualTo(ParticipantResultView.ResponseState.ACCEPTED);
            assertThat(item.submittedAnswer()).isNotNull(); assertThat(item.correctAnswer()).isNotNull();
            assertThat(item.explanation()).isEqualTo("protected-explanation");
        });
        var node = json.valueToTree(rendered);
        assertThat(node.path("result").has("passed")).isFalse();
        assertThat(node.path("result").has("passThreshold")).isFalse();
        assertThat(node.toString()).doesNotContain("selectedOptionId", "policyHash", "sourceKey", "responseId");
        var single = rendered.result().items().get(0);
        assertThat(((ParticipantResultView.Options) single.correctAnswer()).optionIds())
                .containsExactly(((ParticipantContent.Choices) fixture.items().get(0).content()).options().get(0).id());
        var multi = ((ParticipantResultView.Options) rendered.result().items().get(1).correctAnswer()).optionIds();
        assertThat(multi).containsExactly(((ParticipantContent.Choices) fixture.items().get(1).content()).options().get(0).id(),
                ((ParticipantContent.Choices) fixture.items().get(1).content()).options().get(2).id());
        assertThat(rendered.result().items().get(2).correctAnswer()).isEqualTo(new ParticipantResultView.BooleanAnswer(true));
        assertThat(rendered.result().items().get(3).correctAnswer())
                .isEqualTo(new ParticipantResultView.Gaps(List.of(new ParticipantResultView.Gap(1, "Paris"))));
        var order = ((ParticipantContent.Ordering) fixture.items().get(4).content()).items();
        assertThat(rendered.result().items().get(4).correctAnswer())
                .isEqualTo(new ParticipantResultView.OrderedItems(List.of(order.get(1).id(), order.get(0).id())));
        tx.executeWithoutResult(s -> sql.update("UPDATE questions SET question='Later author edit',explanation='Later explanation'"));
        assertThat(view(fixture.attempt())).isEqualTo(rendered);
        var replay = restarted().release(fixture.submission());
        assertThat(replay.replayed()).isTrue(); assertThat(replay.release()).isEqualTo(first.release());
        assertThat(count("attempt_result_release")).isEqualTo(1); assertThat(releaseEvents()).isEqualTo(1);
        assertThat(results.finalizeSubmission(fixture.submission())).isEqualTo(result);
        verifyNoInteractions(legacy);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void openResponseFlowsThroughRealAcceptanceGradeReleaseAndHistoricalReview(boolean correct) throws Exception {
        var fixture = fixture(List.of(QuestionType.OPEN), 1, correct ? 1 : 0);
        var before = view(fixture.attempt());
        assertThat(before.result()).isNull();
        assertThat(before.items()).isNull(); // Submitted content stays withheld until committed release.
        assertThat(fixture.items().get(0).content()).isInstanceOf(ParticipantContent.Open.class);
        assertThat(json.writeValueAsString(fixture.items())).doesNotContain("Paris", "pARIS", "Rome", "protected-explanation");
        assertThat(json.writeValueAsString(before)).doesNotContain("Paris", "pARIS", "Rome", "protected-explanation");
        var result = results.finalizeSubmission(fixture.submission());
        assertThat(result.score().earned()).isEqualTo(correct ? 1 : 0);
        assertThat(result.items().get(0).responseContract()).isEqualTo(
                uk.gegc.quizmaker.features.question.application.contract.v1.SupportedQuestionContracts.OPEN_RESPONSE);
        assertThat(view(fixture.attempt()).result()).isNull();
        releases.release(fixture.submission());
        var rendered = view(fixture.attempt()); var item = rendered.result().items().get(0);
        assertThat(item.submittedAnswer()).isEqualTo(new ParticipantResultView.TextAnswer(correct ? " pARIS " : "Rome"));
        assertThat(item.correctAnswer()).isEqualTo(new ParticipantResultView.TextAnswer("Paris"));
        assertThat(item.correctness()).isEqualTo(correct);
        assertThat(item.explanation()).isEqualTo("protected-explanation");
        mvc().perform(get("/api/v2/attempts/{id}/review", fixture.attempt())
                .principal(SecurityContextHolder.getContext().getAuthentication()).param("includeCorrectAnswers", "false"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.items[0].correctAnswer").doesNotExist());
        tx.executeWithoutResult(status -> sql.update("UPDATE questions SET content=JSON_OBJECT('answer','later key'), explanation='later explanation'"));
        // A new real publication still cannot rewrite the first attempt's captured key or score.
        var ids = tx.execute(status -> questions.findAll().stream().map(Question::getId).toList());
        var later = publish(1, ids); binding.bind(quizId, later);
        assertThat(view(fixture.attempt())).isEqualTo(rendered);
        assertThat(results.finalizeSubmission(fixture.submission())).isEqualTo(result);
        assertThat(restarted().release(fixture.submission()).replayed()).isTrue();
        assertThat(count("attempt_accepted_response")).isEqualTo(1);
        verifyNoInteractions(legacy);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void matchingResponseFlowsThroughRealWritesGradeReleaseAndHistoricalReview(boolean correct) throws Exception {
        var fixture = fixture(List.of(QuestionType.MATCHING), 1, correct ? 1 : 0);
        assertThat(fixture.items().get(0).content()).isInstanceOf(ParticipantContent.Matching.class);
        assertThat(json.writeValueAsString(fixture.items())).doesNotContain("matchId", "sourceKey", "protected-explanation");
        assertThat(view(fixture.attempt()).result()).isNull();
        var result = results.finalizeSubmission(fixture.submission());
        assertThat(result.score().earned()).isEqualTo(correct ? 1 : 0);
        assertThat(result.items().get(0).responseContract()).isEqualTo(
                uk.gegc.quizmaker.features.question.application.contract.v1.SupportedQuestionContracts.MATCHING_RESPONSE);
        releases.release(fixture.submission()); var original = view(fixture.attempt());
        var matching = (ParticipantContent.Matching) fixture.items().get(0).content();
        var expected = new ParticipantResultView.MatchingPairs(List.of(
                new ParticipantResultView.MatchingPair(matching.left().get(0).id(), matching.right().get(0).id()),
                new ParticipantResultView.MatchingPair(matching.left().get(1).id(), matching.right().get(1).id())));
        assertThat(original.result().items().get(0).correctAnswer()).isEqualTo(expected);
        assertThat(original.result().items().get(0).correctness()).isEqualTo(correct);
        mvc().perform(get("/api/v2/attempts/{id}/review", fixture.attempt())
                .principal(SecurityContextHolder.getContext().getAuthentication()).param("includeCorrectAnswers", "false"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.items[0].correctAnswer").doesNotExist());
        tx.executeWithoutResult(s -> {
            for (var q : questions.findAll()) {
                var content = authored(QuestionType.MATCHING);
                ((ObjectNode) content.path("left").get(0)).put("matchId", 11);
                q.setContent(content.toString()); questions.saveAndFlush(q);
            }
        });
        var later = publish(1, tx.execute(s -> questions.findAll().stream().map(Question::getId).toList())); binding.bind(quizId, later);
        assertThat(view(fixture.attempt())).isEqualTo(original);
        assertThat(results.finalizeSubmission(fixture.submission())).isEqualTo(result);
        assertThat(restarted().release(fixture.submission()).replayed()).isTrue();
        assertThat(count("attempt_accepted_response")).isEqualTo(1); verifyNoInteractions(legacy);
    }

    private record MatchingAttempt(UUID id, ParticipantForm.Item item) { }
    private MatchingAttempt matchingAttempt(AnswerOrder order) {
        var revision = publishNewQuiz(List.of(QuestionType.MATCHING));
        binding.bind(quizId, revision);
        var start = starts.start(command(revision, order, "matching-start-" + UUID.randomUUID()));
        return new MatchingAttempt(start.attemptId(), delivery.read(start.attemptId()).form().items().get(0));
    }
    private ResponseAcceptanceService.Command matchingCommand(MatchingAttempt attempt, String key, com.fasterxml.jackson.databind.JsonNode payload) {
        return new ResponseAcceptanceService.Command(attempt.id(), attempt.item().id(), 1, CommandReceipt.Key.from(key), QuestionType.MATCHING, payload);
    }

    @Test void repeatedMatchingLeftIdsKeepTheirOrderThroughDurableAcceptanceAndGrading() {
        var attempt = matchingAttempt(AnswerOrder.AUTHORED); var payload = input(attempt.item(), true);
        var last = payload.withArray("matches").get(0).deepCopy();
        ((ObjectNode) payload.path("matches").get(0)).put("rightId", ((ParticipantContent.Matching) attempt.item().content()).right().get(1).id().toString());
        payload.withArray("matches").add(last); var command = matchingCommand(attempt, "duplicate-pairs", payload);
        var accepted = responses.accept(command); assertThat(responses.accept(command).replayed()).isTrue();
        var stored = tx.execute(s -> sql.queryForObject("SELECT normalized_response FROM attempt_accepted_response", String.class));
        assertThat(stored).contains("\"leftId\":1", "\"rightId\":10", "\"rightId\":11");
        var changed = payload.deepCopy(); var array = changed.withArray("matches"); var first = array.remove(0); array.add(first);
        assertThatThrownBy(() -> responses.accept(matchingCommand(attempt, "duplicate-pairs", changed))).isInstanceOf(RuntimeException.class);
        var submitted = submissions.submit(new AttemptSubmissionService.Command(attempt.id(), accepted.stateVersion(), true, CommandReceipt.Key.from("matching-submit")));
        assertThat(results.finalizeSubmission(submitted.submissionId()).score().earned()).isEqualTo(1);
        releases.release(submitted.submissionId());
        assertThat(((ParticipantResultView.MatchingPairs) view(attempt.id()).result().items().get(0).submittedAnswer()).matches()).hasSize(3);
        assertThat(count("attempt_accepted_response")).isEqualTo(1);
    }

    @ParameterizedTest @ValueSource(strings = {"foreign", "wrong-side", "malformed"})
    void invalidMatchingReferencesLeaveNoAnswerReceiptStateOrTraceAndValidControlCommits(String defect) {
        var own = matchingAttempt(AnswerOrder.AUTHORED); var payload = input(own.item(), true);
        String id = defect.equals("foreign") ? UUID.randomUUID().toString() : ((ParticipantContent.Matching) own.item().content()).right().get(0).id().toString();
        ((ObjectNode) payload.path("matches").get(0)).put("leftId", defect.equals("malformed") ? "1" : id);
        var before = view(own.id()); var receipts = count("attempt_command_receipt"); var traces = count("attempt_trace_event");
        assertThatThrownBy(() -> responses.accept(matchingCommand(own, "invalid-match", payload))).isInstanceOf(ResponseAcceptanceException.class);
        assertThat(count("attempt_accepted_response")).isZero(); assertThat(count("attempt_command_receipt")).isEqualTo(receipts);
        assertThat(count("attempt_trace_event")).isEqualTo(traces); assertThat(view(own.id())).isEqualTo(before);
        assertThat(responses.accept(matchingCommand(own, "invalid-match", input(own.item(), true))).replayed()).isFalse();
    }

    @ParameterizedTest @ValueSource(strings = {"attempt_accepted_response", "attempt_lifecycle_state", "attempt_trace_event", "attempt_command_receipt"})
    void reachedMatchingWriteFailuresRollBackThenRetryAndReplayOnce(String table) {
        var attempt = matchingAttempt(AnswerOrder.AUTHORED); var command = matchingCommand(attempt, "durable-matching", input(attempt.item(), true));
        var before = view(attempt.id()); var receipts = count("attempt_command_receipt"); var traces = count("attempt_trace_event");
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            boolean checkpoint = statement.contains(table) && (table.equals("attempt_accepted_response") || table.equals("attempt_trace_event")
                    ? statement.stripLeading().startsWith("INSERT") : statement.stripLeading().startsWith("UPDATE"));
            if (checkpoint && reached.compareAndSet(false, true)) throw new SQLException("matching-write-fixture", "08006");
        };
        try { assertThatThrownBy(() -> responses.accept(command)).isInstanceOf(RuntimeException.class); }
        finally { observer().reset(); }
        assertThat(reached).isTrue(); assertThat(count("attempt_accepted_response")).isZero();
        assertThat(count("attempt_command_receipt")).isEqualTo(receipts); assertThat(count("attempt_trace_event")).isEqualTo(traces);
        assertThat(view(attempt.id())).isEqualTo(before);
        var accepted = responses.accept(command);
        var recreated = new ResponseAcceptanceServiceImpl(context.getBean(AuthenticatedSubjectResolver.class), context.getBean(AttemptAccessService.class),
                context.getBean(AttemptReadFactsService.class), context.getBean(AttemptLifecycleService.class), context.getBean(AcceptedResponseRepository.class),
                context.getBean(CommandReceiptService.class), context.getBean(ExecutionTraceService.class), context.getBean(Clock.class), metrics, manager);
        assertThat(recreated.accept(command).acceptedResponseId()).isEqualTo(accepted.acceptedResponseId());
        assertThat(recreated.accept(command).replayed()).isTrue(); assertThat(count("attempt_accepted_response")).isEqualTo(1);
    }

    @Test void matchingParticipatesInCallerRcRollbackAndReauthorizesReplay() {
        var own = matchingAttempt(AnswerOrder.AUTHORED); var command = matchingCommand(own, "outer-matching", input(own.item(), true));
        var outer = new TransactionTemplate(manager); outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        outer.executeWithoutResult(s -> { responses.accept(command); s.setRollbackOnly(); });
        assertThat(count("attempt_accepted_response")).isZero(); assertThat(view(own.id()).stateVersion()).isEqualTo(1);
        responses.accept(command); SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> responses.accept(command)).isInstanceOf(ResponseAcceptanceException.class);
        var foreign = user("matching-foreign-" + UUID.randomUUID().toString().substring(0, 8), true); grant(foreign, "ATTEMPT_READ", "ATTEMPT_CREATE");
        authenticate(sql.queryForObject("SELECT username FROM users WHERE user_id=UUID_TO_BIN(?)", String.class, foreign.toString()));
        assertThatThrownBy(() -> responses.accept(command)).isInstanceOf(ResponseAcceptanceException.class);
        authenticate(username); assertThat(responses.accept(command).replayed()).isTrue();
    }

    @Test void concurrentIdenticalMatchingCommandsCommitOneAcceptanceAndReplayTheWinner() throws Exception {
        var attempt = matchingAttempt(AnswerOrder.AUTHORED); var command = matchingCommand(attempt, "concurrent-matching", input(attempt.item(), true));
        var barrier = new CyclicBarrier(2); var pool = Executors.newFixedThreadPool(2);
        Callable<ResponseAcceptanceService.Result> work = () -> {
            authenticate(username);
            try { barrier.await(10, TimeUnit.SECONDS); return responses.accept(command); }
            finally { SecurityContextHolder.clearContext(); }
        };
        try {
            var first = pool.submit(work); var second = pool.submit(work);
            var a = first.get(20, TimeUnit.SECONDS); var b = second.get(20, TimeUnit.SECONDS);
            assertThat(List.of(a.replayed(), b.replayed())).containsExactlyInAnyOrder(true, false);
            assertThat(a.acceptedResponseId()).isEqualTo(b.acceptedResponseId());
        } finally { pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
        assertThat(count("attempt_accepted_response")).isEqualTo(1); assertThat(view(attempt.id()).stateVersion()).isEqualTo(2);
    }

    @Test void mixedMatchingBatchRejectsForeignReferencesAtomicallyThenReplaysAndGradesRealWrites() {
        var revision = publishNewQuiz(List.of(QuestionType.TRUE_FALSE, QuestionType.MATCHING));
        binding.bind(quizId, revision);
        var start = starts.start(command(revision, AnswerOrder.AUTHORED, "matching-batch-start"));
        var items = delivery.read(start.attemptId()).form().items(); var payload = input(items.get(1), true);
        var truth = new ResponseBatchAcceptanceService.BatchItem(items.get(0).id(), QuestionType.TRUE_FALSE, json.createObjectNode().put("answer", true));
        var invalid = payload.deepCopy(); ((ObjectNode) invalid.path("matches").get(0)).put("rightId", UUID.randomUUID().toString());
        var key = CommandReceipt.Key.from("matching-batch"); var receipts = count("attempt_command_receipt"); var traces = count("attempt_trace_event");
        assertThatThrownBy(() -> batches.acceptBatch(new ResponseBatchAcceptanceService.BatchCommand(start.attemptId(), 1, key,
                List.of(truth, new ResponseBatchAcceptanceService.BatchItem(items.get(1).id(), QuestionType.MATCHING, invalid)))))
                .isInstanceOf(uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatchException.class);
        assertThat(count("attempt_accepted_response")).isZero(); assertThat(count("attempt_command_receipt")).isEqualTo(receipts);
        assertThat(count("attempt_trace_event")).isEqualTo(traces);
        var command = new ResponseBatchAcceptanceService.BatchCommand(start.attemptId(), 1, key,
                List.of(truth, new ResponseBatchAcceptanceService.BatchItem(items.get(1).id(), QuestionType.MATCHING, payload)));
        var accepted = batches.acceptBatch(command); assertThat(accepted.responses()).hasSize(2);
        assertThat(batches.acceptBatch(command).responses()).isEqualTo(accepted.responses()); assertThat(batches.acceptBatch(command).replayed()).isTrue();
        var submitted = submissions.submit(new AttemptSubmissionService.Command(start.attemptId(), accepted.stateVersion(), true, CommandReceipt.Key.from("matching-batch-submit")));
        assertThat(results.finalizeSubmission(submitted.submissionId()).score().earned()).isEqualTo(2);
    }

    @Test void matchingReleasedViewsKeepSqlBoundedAcrossThreeParentsAndOneVersusTwentyItems() throws Exception {
        var totals = new ArrayList<Integer>();
        for (int size : List.of(1, 20)) {
            var fixtures = new ArrayList<Fixture>();
            for (int parent = 0; parent < 3; parent++) {
                var f = fixture(Collections.nCopies(size, QuestionType.MATCHING), size, size);
                results.finalizeSubmission(f.submission()); releases.release(f.submission()); fixtures.add(f);
            }
            observer().selects.clear();
            for (var f : fixtures) {
                var rendered = json.readTree(json.writeValueAsString(view(f.attempt())));
                assertThat(rendered.path("result").path("items")).hasSize(size);
                assertThat(rendered.at("/result/totalScore/earned").intValue()).isEqualTo(size);
                assertThat(rendered.toString()).doesNotContain("matchId", "sourceKey", "left/", "right/");
            }
            totals.add(observer().selects.size());
        }
        assertThat(totals.get(0)).isPositive().isLessThan(150); assertThat(totals.get(1)).isEqualTo(totals.get(0));
        System.out.println("MATCHING released result SQL for 3 parents with 1/20 items: " + totals);
    }

    @ParameterizedTest @ValueSource(strings = {"correct", "reversed", "partial", "empty", "extra", "duplicate"})
    void realComplianceSelectionsKeepBinaryPointsAndIndependentReviewDisclosure(String variant) throws Exception {
        var attempt = complianceAttempt(AnswerOrder.AUTHORED); var payload = input(attempt.item(), true);
        var statements = ((ParticipantContent.Compliance) attempt.item().content()).statements();
        var ids = payload.withArray("selectedStatementIds");
        switch (variant) {
            case "reversed" -> { var first = ids.remove(0); ids.add(first); }
            case "partial" -> ids.remove(1);
            case "empty" -> ids.removeAll();
            case "extra" -> ids.add(statements.get(1).id().toString());
            case "duplicate" -> ids.add(ids.get(0));
            case "correct" -> { }
            default -> throw new AssertionError(variant);
        }
        var accepted = responses.accept(complianceCommand(attempt, "selection-flow", payload));
        assertThat(responses.accept(complianceCommand(attempt, "selection-flow", payload)).replayed()).isTrue();
        assertThat(view(attempt.id()).result()).isNull();
        var submitted = submissions.submit(new AttemptSubmissionService.Command(attempt.id(), accepted.stateVersion(), true,
                CommandReceipt.Key.from("selection-flow-submit")));
        boolean correct = variant.equals("correct") || variant.equals("reversed");
        var result = results.finalizeSubmission(submitted.submissionId());
        assertThat(result.score().earned()).isEqualTo(correct ? 1 : 0);
        assertThat(result.items().get(0).responseContract()).isEqualTo(
                uk.gegc.quizmaker.features.question.application.contract.v1.SupportedQuestionContracts.COMPLIANCE_RESPONSE);
        releases.release(submitted.submissionId()); var item = view(attempt.id()).result().items().get(0);
        assertThat(item.correctness()).isEqualTo(correct);
        assertThat(((ParticipantResultView.Options) item.submittedAnswer()).optionIds()).hasSize(ids.size());
        assertThat(((ParticipantResultView.Options) item.correctAnswer()).optionIds())
                .containsExactly(statements.get(0).id(), statements.get(2).id());
        mvc().perform(get("/api/v2/attempts/{id}/review", attempt.id())
                .principal(SecurityContextHolder.getContext().getAuthentication()).param("includeCorrectAnswers", "false"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.items[0].correctAnswer").doesNotExist());
        assertThat(count("attempt_accepted_response")).isEqualTo(1); assertThat(count("answers")).isZero();
    }

    private record ComplianceAttempt(UUID id, ParticipantForm.Item item) { }
    private ComplianceAttempt complianceAttempt(AnswerOrder order) {
        var revision = publishNewQuiz(List.of(QuestionType.COMPLIANCE));
        binding.bind(quizId, revision);
        var start = starts.start(command(revision, order, "compliance-start-" + UUID.randomUUID()));
        return new ComplianceAttempt(start.attemptId(), delivery.read(start.attemptId()).form().items().get(0));
    }
    private ResponseAcceptanceService.Command complianceCommand(ComplianceAttempt attempt, String key, com.fasterxml.jackson.databind.JsonNode payload) {
        return new ResponseAcceptanceService.Command(attempt.id(), attempt.item().id(), 1, CommandReceipt.Key.from(key), QuestionType.COMPLIANCE, payload);
    }

    @Test void duplicateComplianceSelectionsStayAcceptedWrongAnswersThroughDurableGradingAndReview() throws Exception {
        var attempt = complianceAttempt(AnswerOrder.AUTHORED); var payload = input(attempt.item(), true);
        payload.withArray("selectedStatementIds").add(payload.path("selectedStatementIds").get(0));
        var command = complianceCommand(attempt, "duplicate-statements", payload);
        var accepted = responses.accept(command); assertThat(responses.accept(command).replayed()).isTrue();
        String storedJson = tx.execute(s -> sql.queryForObject("SELECT normalized_response FROM attempt_accepted_response", String.class));
        var stored = json.readTree(storedJson);
        assertThat(stored.path("selectedStatementIds")).hasSize(3);
        var changed = payload.deepCopy(); changed.withArray("selectedStatementIds").remove(2);
        assertThatThrownBy(() -> responses.accept(complianceCommand(attempt, "duplicate-statements", changed))).isInstanceOf(ResponseAcceptanceException.class);
        var submitted = submissions.submit(new AttemptSubmissionService.Command(attempt.id(), accepted.stateVersion(), true, CommandReceipt.Key.from("compliance-submit")));
        assertThat(results.finalizeSubmission(submitted.submissionId()).score().earned()).isZero(); releases.release(submitted.submissionId());
        var item = view(attempt.id()).result().items().get(0);
        assertThat(((ParticipantResultView.Options) item.submittedAnswer()).optionIds()).hasSize(3);
        assertThat(((ParticipantResultView.Options) item.correctAnswer()).optionIds()).hasSize(2);
        assertThat(item.correctness()).isFalse(); assertThat(count("attempt_accepted_response")).isEqualTo(1);
    }

    @ParameterizedTest @ValueSource(strings = {"foreign", "malformed"})
    void invalidComplianceReferencesLeaveNoAnswerReceiptStateOrTraceAndValidControlCommits(String defect) {
        var own = complianceAttempt(AnswerOrder.AUTHORED); var payload = input(own.item(), true);
        payload.withArray("selectedStatementIds").set(0, json.getNodeFactory().textNode(defect.equals("malformed") ? "1" : UUID.randomUUID().toString()));
        var before = view(own.id()); var receipts = count("attempt_command_receipt"); var traces = count("attempt_trace_event");
        assertThatThrownBy(() -> responses.accept(complianceCommand(own, "invalid-compliance", payload))).isInstanceOf(ResponseAcceptanceException.class);
        assertThat(count("attempt_accepted_response")).isZero(); assertThat(count("attempt_command_receipt")).isEqualTo(receipts);
        assertThat(count("attempt_trace_event")).isEqualTo(traces); assertThat(view(own.id())).isEqualTo(before);
        assertThat(responses.accept(complianceCommand(own, "invalid-compliance", input(own.item(), true))).replayed()).isFalse();
    }

    @ParameterizedTest @ValueSource(strings = {"attempt_accepted_response", "attempt_lifecycle_state", "attempt_trace_event", "attempt_command_receipt"})
    void reachedComplianceWriteFailuresRollBackThenRetryAndReplayOnce(String table) {
        var attempt = complianceAttempt(AnswerOrder.AUTHORED); var command = complianceCommand(attempt, "durable-compliance", input(attempt.item(), true));
        var before = view(attempt.id()); var receipts = count("attempt_command_receipt"); var traces = count("attempt_trace_event");
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            boolean checkpoint = statement.contains(table) && (table.equals("attempt_accepted_response") || table.equals("attempt_trace_event")
                    ? statement.stripLeading().startsWith("INSERT") : statement.stripLeading().startsWith("UPDATE"));
            if (checkpoint && reached.compareAndSet(false, true)) throw new SQLException("compliance-write-fixture", "08006");
        };
        try { assertThatThrownBy(() -> responses.accept(command)).isInstanceOf(RuntimeException.class); }
        finally { observer().reset(); }
        assertThat(reached).isTrue(); assertThat(count("attempt_accepted_response")).isZero();
        assertThat(count("attempt_command_receipt")).isEqualTo(receipts); assertThat(count("attempt_trace_event")).isEqualTo(traces);
        assertThat(view(attempt.id())).isEqualTo(before);
        var accepted = responses.accept(command);
        var recreated = new ResponseAcceptanceServiceImpl(context.getBean(AuthenticatedSubjectResolver.class), context.getBean(AttemptAccessService.class),
                context.getBean(AttemptReadFactsService.class), context.getBean(AttemptLifecycleService.class), context.getBean(AcceptedResponseRepository.class),
                context.getBean(CommandReceiptService.class), context.getBean(ExecutionTraceService.class), context.getBean(Clock.class), metrics, manager);
        assertThat(recreated.accept(command).acceptedResponseId()).isEqualTo(accepted.acceptedResponseId());
        assertThat(recreated.accept(command).replayed()).isTrue(); assertThat(count("attempt_accepted_response")).isEqualTo(1);
    }

    @Test void complianceParticipatesInCallerRcRollbackAndReauthorizesReplay() {
        var own = complianceAttempt(AnswerOrder.AUTHORED); var command = complianceCommand(own, "outer-compliance", input(own.item(), true));
        var outer = new TransactionTemplate(manager); outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        outer.executeWithoutResult(s -> { responses.accept(command); s.setRollbackOnly(); });
        assertThat(count("attempt_accepted_response")).isZero(); assertThat(view(own.id()).stateVersion()).isEqualTo(1);
        responses.accept(command); SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> responses.accept(command)).isInstanceOf(ResponseAcceptanceException.class);
        var foreign = user("compliance-foreign-" + UUID.randomUUID().toString().substring(0, 8), true); grant(foreign, "ATTEMPT_READ", "ATTEMPT_CREATE");
        authenticate(sql.queryForObject("SELECT username FROM users WHERE user_id=UUID_TO_BIN(?)", String.class, foreign.toString()));
        assertThatThrownBy(() -> responses.accept(command)).isInstanceOf(ResponseAcceptanceException.class);
        authenticate(username); assertThat(responses.accept(command).replayed()).isTrue();
    }

    @Test void concurrentIdenticalComplianceCommandsCommitOneAcceptanceAndReplayTheWinner() throws Exception {
        var attempt = complianceAttempt(AnswerOrder.AUTHORED); var command = complianceCommand(attempt, "concurrent-compliance", input(attempt.item(), true));
        var barrier = new CyclicBarrier(2); var pool = Executors.newFixedThreadPool(2);
        Callable<ResponseAcceptanceService.Result> work = () -> {
            authenticate(username);
            try { barrier.await(10, TimeUnit.SECONDS); return responses.accept(command); }
            finally { SecurityContextHolder.clearContext(); }
        };
        try {
            var first = pool.submit(work); var second = pool.submit(work);
            var a = first.get(20, TimeUnit.SECONDS); var b = second.get(20, TimeUnit.SECONDS);
            assertThat(List.of(a.replayed(), b.replayed())).containsExactlyInAnyOrder(true, false);
            assertThat(a.acceptedResponseId()).isEqualTo(b.acceptedResponseId());
        } finally { pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
        assertThat(count("attempt_accepted_response")).isEqualTo(1); assertThat(view(attempt.id()).stateVersion()).isEqualTo(2);
    }

    @Test void mixedComplianceBatchRejectsForeignReferencesAtomicallyThenReplaysAndGradesRealWrites() {
        var revision = publishNewQuiz(List.of(QuestionType.TRUE_FALSE, QuestionType.COMPLIANCE));
        binding.bind(quizId, revision);
        var start = starts.start(command(revision, AnswerOrder.AUTHORED, "compliance-batch-start"));
        var items = delivery.read(start.attemptId()).form().items(); var payload = input(items.get(1), true);
        var truth = new ResponseBatchAcceptanceService.BatchItem(items.get(0).id(), QuestionType.TRUE_FALSE, json.createObjectNode().put("answer", true));
        var invalid = payload.deepCopy(); invalid.withArray("selectedStatementIds").set(0, json.getNodeFactory().textNode(UUID.randomUUID().toString()));
        var key = CommandReceipt.Key.from("compliance-batch"); var receipts = count("attempt_command_receipt"); var traces = count("attempt_trace_event");
        assertThatThrownBy(() -> batches.acceptBatch(new ResponseBatchAcceptanceService.BatchCommand(start.attemptId(), 1, key,
                List.of(truth, new ResponseBatchAcceptanceService.BatchItem(items.get(1).id(), QuestionType.COMPLIANCE, invalid)))))
                .isInstanceOf(uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatchException.class);
        assertThat(count("attempt_accepted_response")).isZero(); assertThat(count("attempt_command_receipt")).isEqualTo(receipts);
        assertThat(count("attempt_trace_event")).isEqualTo(traces);
        var command = new ResponseBatchAcceptanceService.BatchCommand(start.attemptId(), 1, key,
                List.of(truth, new ResponseBatchAcceptanceService.BatchItem(items.get(1).id(), QuestionType.COMPLIANCE, payload)));
        var accepted = batches.acceptBatch(command); assertThat(accepted.responses()).hasSize(2);
        assertThat(batches.acceptBatch(command).responses()).isEqualTo(accepted.responses()); assertThat(batches.acceptBatch(command).replayed()).isTrue();
        var submitted = submissions.submit(new AttemptSubmissionService.Command(start.attemptId(), accepted.stateVersion(), true, CommandReceipt.Key.from("compliance-batch-submit")));
        assertThat(results.finalizeSubmission(submitted.submissionId()).score().earned()).isEqualTo(2);
    }

    @Test void complianceReleasedViewsKeepSqlBoundedAcrossThreeParentsAndOneVersusTwentyItems() throws Exception {
        var totals = new ArrayList<Integer>();
        for (int size : List.of(1, 20)) {
            var fixtures = new ArrayList<Fixture>();
            for (int parent = 0; parent < 3; parent++) {
                var f = fixture(Collections.nCopies(size, QuestionType.COMPLIANCE), size, size);
                results.finalizeSubmission(f.submission()); releases.release(f.submission()); fixtures.add(f);
            }
            observer().selects.clear();
            for (var f : fixtures) {
                var rendered = json.readTree(json.writeValueAsString(view(f.attempt())));
                assertThat(rendered.path("result").path("items")).hasSize(size);
                assertThat(rendered.at("/result/totalScore/earned").intValue()).isEqualTo(size);
                assertThat(rendered.toString()).doesNotContain("compliant", "sourceKey", "selectedStatementIds");
            }
            totals.add(observer().selects.size());
        }
        assertThat(totals.get(0)).isPositive().isLessThan(150); assertThat(totals.get(1)).isEqualTo(totals.get(0));
        System.out.println("COMPLIANCE released result SQL for 3 parents with 1/20 items: " + totals);
    }

    @Test void complianceSelectionFromAnotherRealFormIsRejectedWithoutMutation() {
        var own = complianceAttempt(AnswerOrder.AUTHORED); var other = complianceAttempt(AnswerOrder.AUTHORED);
        var payload = input(own.item(), true);
        payload.withArray("selectedStatementIds").set(0, json.getNodeFactory().textNode(
                ((ParticipantContent.Compliance) other.item().content()).statements().get(0).id().toString()));
        var before = view(own.id()); var receipts = count("attempt_command_receipt"); var traces = count("attempt_trace_event");
        assertThatThrownBy(() -> responses.accept(complianceCommand(own, "cross-item", payload))).isInstanceOf(ResponseAcceptanceException.class);
        assertThat(count("attempt_accepted_response")).isZero(); assertThat(count("attempt_command_receipt")).isEqualTo(receipts);
        assertThat(count("attempt_trace_event")).isEqualTo(traces); assertThat(view(own.id())).isEqualTo(before);
        assertThat(responses.accept(complianceCommand(own, "cross-item", input(own.item(), true))).replayed()).isFalse();
    }

    @ParameterizedTest @EnumSource(AnswerOrder.class)
    void complianceSavedStatementOrderResponseAndScoreSurviveAuthorEdits(AnswerOrder order) {
        var id = draft(QuestionType.COMPLIANCE); var revision = publish(0, List.of(id)); binding.bind(quizId, revision);
        var captured = publications.read(quizId, revision).content().items().get(0).question();
        var start = starts.start(command(revision, order, "compliance-order"));
        var item = delivery.read(start.attemptId()).form().items().get(0);
        var payload = json.createObjectNode(); var ids = payload.putArray("selectedStatementIds");
        captured.options().stream().filter(o -> o.sourceKey().equals("1") || o.sourceKey().equals("3"))
                .forEach(o -> ids.add(o.id().toString()));
        var accepted = responses.accept(new ResponseAcceptanceService.Command(start.attemptId(), item.id(), 1,
                CommandReceipt.Key.from("compliance-captured"), QuestionType.COMPLIANCE, payload));
        var submitted = submissions.submit(new AttemptSubmissionService.Command(start.attemptId(), accepted.stateVersion(), true,
                CommandReceipt.Key.from("compliance-captured-submit")));
        var result = results.finalizeSubmission(submitted.submissionId()); releases.release(submitted.submissionId());
        var original = view(start.attemptId());
        assertThat(result.score().earned()).isEqualTo(1);
        assertThat(original.items().get(0).content()).isEqualTo(AttemptFormResponse.items(
                new ParticipantForm(UUID.randomUUID(), 1, List.of(item))).get(0).content());
        tx.executeWithoutResult(s -> {
            var q = questions.findById(id).orElseThrow(); var content = authored(QuestionType.COMPLIANCE);
            content.path("statements").forEach(v -> ((ObjectNode) v).put("compliant", v.path("id").asInt() == 2));
            q.setContent(content.toString()); q.setQuestionText("Changed author text"); questions.saveAndFlush(q);
        });
        var later = publish(1, List.of(id)); binding.bind(quizId, later);
        assertThat(view(start.attemptId())).isEqualTo(original);
        assertThat(results.finalizeSubmission(submitted.submissionId())).isEqualTo(result);
        assertThat(restarted().release(submitted.submissionId()).replayed()).isTrue();
    }

    // The same genuine start and publication fixtures exercise scoring and participant presentation.
    record HotspotPublication(UUID revision, UUID asset, List<UUID> questions) { }
    record HotspotAttempt(HotspotPublication publication, AttemptStartService.Result start, ParticipantForm form) { }

    private HotspotPublication hotspotPublication(int size) {
        return hotspotPublication(size, 1);
    }

    private HotspotPublication hotspotPublication(int size, int imageCount) {
        quizId = newQuiz();
        var assets = tx.execute(s -> IntStream.range(0, imageCount).mapToObj(index -> {
            var a = new uk.gegc.quizmaker.features.media.domain.model.MediaAsset(); a.setId(UUID.randomUUID());
            a.setType(uk.gegc.quizmaker.features.media.domain.model.MediaAssetType.IMAGE);
            a.setStatus(uk.gegc.quizmaker.features.media.domain.model.MediaAssetStatus.READY);
            a.setKey("hotspot/" + a.getId()); a.setMimeType("image/png"); a.setSizeBytes(1024L); a.setWidth(640); a.setHeight(480);
            a.setCreatedBy(username); return mediaAssets.saveAndFlush(a).getId();
        }).toList());
        imageStorage.preparing = true;
        try { retainedImages.prepare(Set.copyOf(assets), username); } finally { imageStorage.preparing = false; }
        var ids = drafts(Collections.nCopies(size, QuestionType.HOTSPOT));
        tx.executeWithoutResult(status -> {
            var byId = questions.findBatchQuestions(quizId, ids).stream()
                    .collect(Collectors.toMap(Question::getId, Function.identity()));
            assertThat(byId.keySet()).containsExactlyInAnyOrderElementsOf(ids);
            // Query order is unspecified. Assign images in authored order, including shared assets.
            for (int i = 0; i < ids.size(); i++) {
                byId.get(ids.get(i)).setAttachmentAssetId(assets.get(i % imageCount));
            }
            questions.flush();
            for (var id : ids) {
                retainedImages.bind(id, Set.of(byId.get(id).getAttachmentAssetId()), Set.of(), username);
            }
        });
        var revision = publish(0, ids);
        assertThat(publications.read(quizId, revision).images()).hasSize(size);
        return new HotspotPublication(revision, assets.get(0), List.copyOf(ids));
    }
    private HotspotAttempt hotspotAttempt(int size, AnswerOrder order) {
        return hotspotAttempt(hotspotPublication(size), order);
    }
    private HotspotAttempt hotspotAttempt(HotspotPublication publication, AnswerOrder order) {
        binding.bind(quizId, publication.revision());
        var started = starts.start(command(publication.revision(), order, "hotspot-start-" + UUID.randomUUID()));
        return new HotspotAttempt(publication, started, hotspotForm(started.attemptId()));
    }
    private ParticipantForm hotspotForm(UUID attempt) {
        var read = new TransactionTemplate(manager); read.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED); read.setReadOnly(true);
        return read.execute(s -> {
            var facts = context.getBean(AttemptReadFactsService.class).read(attempt, AttemptReadFactsService.Purpose.PARTICIPANT_VIEW);
            return ParticipantFormProjector.project(facts.form(), facts.revision(), facts.order(), facts.contracts());
        });
    }
    private ObjectNode hotspotInput(HotspotAttempt attempt, int item, String sourceKey) {
        var captured = publications.read(quizId, attempt.publication().revision()).content().items().get(item).question();
        var id = captured.options().stream().filter(o -> o.sourceKey().equals(sourceKey)).findFirst().orElseThrow().id();
        return json.createObjectNode().put("selectedRegionId", id.toString());
    }
    private ResponseAcceptanceService.Command hotspotCommand(HotspotAttempt attempt, String key, ObjectNode payload) {
        return new ResponseAcceptanceService.Command(attempt.start().attemptId(), attempt.form().items().get(0).id(), 1,
                CommandReceipt.Key.from(key), QuestionType.HOTSPOT, payload);
    }
    private QuestionRevisionContractService restartedHotspotContracts() {
        var registry = new QuestionContractRegistryImpl(List.of(new HotspotResponseContractV1(), hotspotResponseV2()),
                List.of(new HotspotScoringContractV1(), hotspotScoringV2()), new SimpleMeterRegistry());
        return new QuestionRevisionContractServiceImpl(new JdbcQuestionContractBindingRepository(
                context.getBean(org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate.class)), registry, manager);
    }
    private static VersionedResponseContract hotspotResponseV2() {
        return new VersionedResponseContract() {
            public ContractVersion version() { return new ContractVersion("question.hotspot.response", 2); }
            public void validate(uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision q, com.fasterxml.jackson.databind.JsonNode value) {
                new HotspotResponseContractV1().validate(q, value);
            }
        };
    }
    private static VersionedScoringContract hotspotScoringV2() {
        // Deliberately distinguishable test-only version, never a production scoring-policy change.
        return new VersionedScoringContract() {
            public ContractVersion version() { return new ContractVersion("question.hotspot.binary", 2); }
            public ContractScore score(uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision q, com.fasterxml.jackson.databind.JsonNode value) {
                var v1 = new HotspotScoringContractV1().score(q, value);
                return new ContractScore(java.math.BigDecimal.ONE.subtract(v1.earned()), java.math.BigDecimal.ONE);
            }
        };
    }

    @ParameterizedTest @EnumSource(AnswerOrder.class)
    void hotspotRealStartAcceptedAnswerAndExactGradeSurviveEditsAndRestart(AnswerOrder order) {
        var attempt = hotspotAttempt(1, order); var command = hotspotCommand(attempt, "hotspot-answer", hotspotInput(attempt, 0, "3"));
        int storageCalls = imageStorage.calls;
        var accepted = responses.accept(command);
        assertThat(responses.accept(command).replayed()).isTrue();
        String savedResponse = tx.execute(s -> sql.queryForObject("SELECT normalized_response FROM attempt_accepted_response WHERE id=UUID_TO_BIN(?)",
                String.class, accepted.acceptedResponseId().toString()));
        assertThat(savedResponse).isEqualTo("{\"selectedRegionId\":3}");
        var submitted = submissions.submit(new AttemptSubmissionService.Command(attempt.start().attemptId(), accepted.stateVersion(), true,
                CommandReceipt.Key.from("hotspot-submit")));
        var result = results.finalizeSubmission(submitted.submissionId()); assertThat(result.score().earned()).isEqualTo(1);
        retainedImages.remove(attempt.publication().asset(), username);
        tx.executeWithoutResult(s -> {
            var q = questions.findById(attempt.publication().questions().get(0)).orElseThrow(); var edited = authored(QuestionType.HOTSPOT);
            edited.path("regions").forEach(r -> ((ObjectNode) r).put("correct", r.path("id").asInt() == 2));
            ((ObjectNode) edited.path("regions").get(0)).put("x", 600).put("label", "Changed label");
            edited.put("imageDescription", "Changed description"); q.setContent(edited.toString()); questions.saveAndFlush(q);
        });
        var later = publish(1, attempt.publication().questions()); binding.bind(quizId, later);
        assertThat(hotspotForm(attempt.start().attemptId())).isEqualTo(attempt.form());
        var recreated = new AutomaticResultServiceImpl(context.getBean(SubmittedAttemptSource.class), context.getBean(AutomaticResultRepository.class),
                context.getBean(ExecutionTraceService.class), context.getBean(Clock.class), metrics, manager);
        assertThat(recreated.finalizeSubmission(submitted.submissionId())).isEqualTo(result);
        assertThat(restartedHotspotContracts().resolve(ownerId, attempt.publication().revision()).values())
                .allSatisfy(pair -> assertThat(pair.binding().response()).isEqualTo(SupportedQuestionContracts.HOTSPOT_RESPONSE));
        assertThat(count("attempt_accepted_response")).isEqualTo(1); assertThat(imageStorage.calls).isEqualTo(storageCalls);
        assertThatThrownBy(() -> AttemptFormResponse.items(attempt.form())).isInstanceOfSatisfying(AttemptDeliveryException.class,
                failure -> assertThat(failure.reason()).isEqualTo(AttemptDeliveryException.Reason.UNSUPPORTED));
    }

    private void useDirectMediaProjection() {
        doAnswer(call -> call.<Function<ParticipantViewMediaReader, ?>>getArgument(0).apply(mediaReader))
                .when((ParticipantViewMediaReader.Checked) mediaReader).withVerifiedImages(any());
    }

    private void useRetainedHotspotReader(RetainedImageAvailability storage) {
        var reader = new uk.gegc.quizmaker.features.attempt.application.impl.RetainedHotspotMediaReader(
                context.getBean(QuizPublicationRepository.class), storage, context.getBean(MediaStorageProperties.class));
        doAnswer(call -> reader.withVerifiedImages(call.getArgument(0)))
                .when((ParticipantViewMediaReader.Checked) mediaReader).withVerifiedImages(any());
        doAnswer(call -> reader.read(call.getArgument(0), call.getArgument(1), call.getArgument(2)))
                .when(mediaReader).read(any(), any(), any());
    }

    private static final class HotspotObjectStorage implements AutoCloseable {
        final AtomicInteger status = new AtomicInteger(200);
        final AtomicInteger heads = new AtomicInteger();
        final AtomicReference<String> path = new AtomicReference<>();
        final HttpServer server;
        final S3Client client;

        HotspotObjectStorage() throws java.io.IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                try (exchange) {
                    if (!exchange.getRequestMethod().equals("HEAD")) {
                        exchange.sendResponseHeaders(405, -1);
                        return;
                    }
                    String key = exchange.getRequestURI().getPath();
                    path.set(key);
                    heads.incrementAndGet();
                    if (status.get() == 200) {
                        exchange.getResponseHeaders().set("x-amz-meta-retained-version", key.substring(key.lastIndexOf('/') + 1));
                        exchange.getResponseHeaders().set("Content-Length", "1024");
                        exchange.getResponseHeaders().set("Content-Type", "image/png");
                    }
                    exchange.sendResponseHeaders(status.get(), -1);
                }
            });
            server.start();
            client = S3Client.builder().endpointOverride(URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                    .region(Region.US_EAST_1).credentialsProvider(StaticCredentialsProvider.create(
                            AwsBasicCredentials.create("fixture-only", "fixture-only")))
                    .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                    .overrideConfiguration(configuration -> configuration.retryPolicy(RetryPolicy.none())).build();
        }

        RetainedImageAvailability reader(MediaStorageProperties properties) {
            return new S3SavedImageStorage(client, properties);
        }

        @Override public void close() {
            try { client.close(); } finally { server.stop(0); }
        }
    }

    @Test void hotspotPresentationRetainsTheOriginalRegionsAcrossEditsAndReview() throws Exception {
        try (var storage = new HotspotObjectStorage()) {
            hotspotPresentationAcrossEditsAndReview(storage);
        }
    }

    private void hotspotPresentationAcrossEditsAndReview(HotspotObjectStorage storage) throws Exception {
        var reader = storage.reader(context.getBean(MediaStorageProperties.class));
        useRetainedHotspotReader(object -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            reader.verify(object);
        });
        var attempt = hotspotAttempt(1, AnswerOrder.SHUFFLED_PER_ATTEMPT);
        var attemptId = attempt.start().attemptId();
        var original = (AttemptFormResponse.Hotspot) view(attemptId).items().get(0).content();
        var saved = (ParticipantContent.Hotspot) attempt.form().items().get(0).content();
        assertThat(original.imageDescription()).isEqualTo(saved.imageDescription()).isNotBlank();
        assertThat(original.regions()).extracting(AttemptFormResponse.HotspotRegion::id)
                .containsExactlyElementsOf(saved.regions().stream().map(ParticipantContent.HotspotRegion::id).toList());
        assertThat(original.regions()).extracting(AttemptFormResponse.HotspotRegion::description)
                .containsExactlyElementsOf(saved.regions().stream().map(ParticipantContent.HotspotRegion::description).toList());
        assertThat(AttemptFormResponse.from(delivery.read(attemptId)).items().get(0).content()).isEqualTo(original);

        tx.executeWithoutResult(status -> {
            var question = questions.findById(attempt.publication().questions().get(0)).orElseThrow();
            var edited = authored(QuestionType.HOTSPOT);
            edited.remove("imageDescription");
            edited.path("regions").forEach(region -> ((ObjectNode) region).remove("description"));
            question.setContent(edited.toString());
            questions.saveAndFlush(question);
        });
        var later = publish(1, attempt.publication().questions());
        binding.bind(quizId, later);
        var newStart = command(later, AnswerOrder.AUTHORED, "hotspot-new-revision");
        var newAttempt = starts.start(new AttemptStartService.Command(1, quizId, content(later), 2,
                newStart.key(), newStart.preset(), newStart.context(), newStart.legacyMode(), newStart.answerOrder(),
                newStart.draftsEnabled(), newStart.navigation(), newStart.delivery(), newStart.selection(), newStart.attemptLimit(),
                new TimingPolicy(TimingMode.TOTAL_ATTEMPT, Duration.ofMinutes(10), null)));
        var timed = view(newAttempt.attemptId());
        assertThat(timed.timingDetails().effectiveDeadline()).isEqualTo(timed.startedAt().plusSeconds(600));
        var edited = (AttemptFormResponse.Hotspot) timed.items().get(0).content();
        assertThat(edited.imageDescription()).isNull();
        assertThat(edited.regions()).allSatisfy(region -> assertThat(region.description()).isNull());
        assertThat(edited.regions()).extracting(AttemptFormResponse.HotspotRegion::id)
                .doesNotContainAnyElementsOf(original.regions().stream().map(AttemptFormResponse.HotspotRegion::id).toList());
        assertThat(view(attemptId).items().get(0).content()).isEqualTo(original);

        var answer = responses.accept(hotspotCommand(attempt, "hotspot-presentation-answer", hotspotInput(attempt, 0, "3")));
        var submitted = submissions.submit(new AttemptSubmissionService.Command(attemptId, answer.stateVersion(), true,
                CommandReceipt.Key.from("hotspot-presentation-submit")));
        assertThat(view(attemptId).items()).isNull();
        assertThat(results.finalizeSubmission(submitted.submissionId()).score().earned()).isEqualTo(1);
        releases.release(submitted.submissionId());
        var released = views.review(attemptId, true, true, true);
        assertThat(released.items().get(0).content()).isEqualTo(original);
        assertThat(released.result().items().get(0).submittedAnswer()).isEqualTo(
                new uk.gegc.quizmaker.features.result.api.dto.ParticipantResultView.Options(
                        List.of(UUID.fromString(hotspotInput(attempt, 0, "3").path("selectedRegionId").asText()))));

        storage.status.set(503);
        int headsBeforeOutage = storage.heads.get();
        var review = mvc().perform(get("/api/v2/attempts/{id}/review", attemptId)
                        .principal(SecurityContextHolder.getContext().getAuthentication()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items[0].content.image.availability").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.items[0].content.image.url").doesNotExist())
                .andExpect(jsonPath("$.items[0].content.imageDescription").value(original.imageDescription()))
                .andExpect(jsonPath("$.result.totalScore.earned").value(1)).andReturn().getResponse().getContentAsString();
        assertThat(review).doesNotContain("assetId", "sourceKey", "versionId", original.image().url());
        assertThat(storage.heads.get()).isEqualTo(headsBeforeOutage + 1);
        assertThat(storage.path.get()).endsWith(URI.create(original.image().url()).getPath());
        mvc().perform(get("/api/v2/attempts/{id}/review", attemptId)
                        .principal(SecurityContextHolder.getContext().getAuthentication())
                        .param("includeQuestionContext", "false"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").doesNotExist())
                .andExpect(jsonPath("$.result.totalScore.earned").value(1));
        assertThat(storage.heads.get()).isEqualTo(headsBeforeOutage + 1);
        fixtureClock.now = timed.timingDetails().serverTime().plusSeconds(30);
        mvc().perform(get("/api/v2/attempts/{id}", newAttempt.attemptId())
                        .principal(SecurityContextHolder.getContext().getAuthentication()))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.items").doesNotExist());
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(new AttemptFormController(delivery))
                .setControllerAdvice(new AttemptDeliveryErrorHandler()).build()
                .perform(get("/api/v2/attempts/{id}/form", newAttempt.attemptId()))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.items").doesNotExist());
        assertThat(storage.heads.get()).isEqualTo(headsBeforeOutage + 3);
        assertThat(sql.queryForObject("SELECT ready FROM saved_image_versions WHERE asset_id=UUID_TO_BIN(?)",
                Boolean.class, attempt.publication().asset().toString())).isTrue();
        assertThat(count("attempt_accepted_response")).isEqualTo(1);
        assertThat(count("attempt_result_release")).isEqualTo(1);

        useDirectMediaProjection();
        doAnswer(call -> {
            List<ParticipantViewMediaReader.Reference> refs = call.getArgument(2);
            assertThat(refs).singleElement().satisfies(ref -> assertThat(ref.hotspot()).isTrue());
            return Map.of(refs.get(0), new ParticipantViewMediaReader.Image(ParticipantViewMediaReader.Availability.RESTRICTED, null));
        }).when(mediaReader).read(eq(attemptId), any(), any());
        mvc().perform(get("/api/v2/attempts/{id}/review", attemptId).principal(SecurityContextHolder.getContext().getAuthentication()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].content.image.availability").value("RESTRICTED"))
                .andExpect(jsonPath("$.items[0].content.regions").doesNotExist())
                .andExpect(jsonPath("$.items[0].content.imageDescription").doesNotExist())
                .andExpect(jsonPath("$.result.totalScore.earned").value(1));

        useRetainedHotspotReader(reader);
        int headsBeforeDenial = storage.heads.get();
        var differentUser = "acceptance-" + UUID.randomUUID();
        grant(user(differentUser, true), "ATTEMPT_READ");
        authenticate(differentUser);
        mvc().perform(get("/api/v2/attempts/{id}/review", attemptId).principal(SecurityContextHolder.getContext().getAuthentication()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.items").doesNotExist());
        assertThat(storage.heads.get()).isEqualTo(headsBeforeDenial);
        authenticate(username);
        storage.status.set(200);
        assertThat(views.review(attemptId, true, true, true).items().get(0).content()).isEqualTo(original);
        var resumed = view(newAttempt.attemptId());
        assertThat(resumed.timingDetails().serverTime()).isEqualTo(timed.timingDetails().serverTime().plusSeconds(30));
        assertThat(resumed.timingDetails().effectiveDeadline()).isEqualTo(timed.timingDetails().effectiveDeadline());
        assertThat(resumed.stateVersion()).isEqualTo(timed.stateVersion());
        assertThat(resumed.allowedActions()).isEqualTo(timed.allowedActions());

        assertThat(sql.update("DELETE FROM quiz_revision_images WHERE quiz_revision_id=UUID_TO_BIN(?)",
                attempt.publication().revision().toString())).isEqualTo(1);
        int headsBeforeCorruptRead = storage.heads.get();
        for (boolean includeContext : List.of(true, false)) {
            mvc().perform(get("/api/v2/attempts/{id}/review", attemptId)
                            .principal(SecurityContextHolder.getContext().getAuthentication())
                            .param("includeQuestionContext", Boolean.toString(includeContext)))
                    .andExpect(status().isInternalServerError()).andExpect(jsonPath("$.items").doesNotExist())
                    .andExpect(jsonPath("$.result").doesNotExist());
            assertThat(storage.heads.get()).isEqualTo(headsBeforeCorruptRead);
        }
    }

    @Test void hotspotParticipantStatusMetricCountsOnlyTheFinalResponse() throws Exception {
        var attemptId = hotspotAttempt(1, AnswerOrder.AUTHORED).start().attemptId();
        var principal = SecurityContextHolder.getContext().getAuthentication();
        var mapped = metrics.counter("quizmaker.attempt.legacy.status", "version", "1", "outcome", "mapped");
        double before = mapped.count();
        try (var storage = new HotspotObjectStorage()) {
            useRetainedHotspotReader(storage.reader(context.getBean(MediaStorageProperties.class)));
            mvc().perform(get("/api/v2/attempts/{id}", attemptId).principal(principal))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.legacyStatus").value("IN_PROGRESS"))
                    .andExpect(jsonPath("$.items[0].content.image.availability").value("AVAILABLE"));
            assertThat(storage.heads.get()).isEqualTo(1);
            assertThat(mapped.count()).isEqualTo(before + 1);

            storage.status.set(503);
            mvc().perform(get("/api/v2/attempts/{id}", attemptId).principal(principal))
                    .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.legacyStatus").doesNotExist());
            assertThat(storage.heads.get()).isEqualTo(2);
            assertThat(mapped.count()).isEqualTo(before + 1);
        }
    }

    @Test void hotspotSequentialFormRecordsAgeOnlyForTheFinalSuccessfulDelivery() throws Exception {
        var publication = hotspotPublication(2);
        binding.bind(quizId, publication.revision());
        var base = command(publication.revision(), AnswerOrder.AUTHORED, "hotspot-sequential-age");
        var start = starts.start(new AttemptStartService.Command(base.version(), base.quizId(), base.content(),
                base.publicationVersion(), base.key(), base.preset(), base.context(), base.legacyMode(), base.answerOrder(),
                true, new NavigationPolicy(NavigationMode.SEQUENTIAL, new NavigationRules(1, true, true)),
                DeliveryMode.ONE_AT_A_TIME));
        fixtureClock.now = fixtureClock.now.plusSeconds(45);
        var principal = SecurityContextHolder.getContext().getAuthentication();
        var formApi = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(new AttemptFormController(delivery))
                .setControllerAdvice(new AttemptDeliveryErrorHandler()).build();
        var age = metrics.summary("quizmaker.attempt.delivery.active.age", "version", "1");
        long countBefore = age.count();
        double totalBefore = age.totalAmount();
        try (var storage = new HotspotObjectStorage()) {
            useRetainedHotspotReader(storage.reader(context.getBean(MediaStorageProperties.class)));
            formApi.perform(get("/api/v2/attempts/{id}/form", start.attemptId()).principal(principal))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                    .andExpect(jsonPath("$.items[0].content.image.availability").value("AVAILABLE"));
            assertThat(storage.heads.get()).isEqualTo(1);
            assertThat(age.count()).isEqualTo(countBefore + 1);
            assertThat(age.totalAmount()).isEqualTo(totalBefore + 45);

            storage.status.set(503);
            formApi.perform(get("/api/v2/attempts/{id}/form", start.attemptId()).principal(principal))
                    .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.items").doesNotExist());
            assertThat(storage.heads.get()).isEqualTo(2);
            assertThat(age.count()).isEqualTo(countBefore + 1);
            assertThat(age.totalAmount()).isEqualTo(totalBefore + 45);
        }
    }

    @Test void hotspotUngradedViewChecksTheSavedImageOutsideItsReadTransaction() throws Exception {
        var publication = hotspotPublication(1);
        binding.bind(quizId, publication.revision());
        var configuration = new AttemptStartService.UngradedConfiguration(
                ActivityContract.ResponseRetention.RETAIN_IMMUTABLE_RESPONSES, Set.of(), new ActivityContract.StartFacts(false));
        var start = starts.startUngraded(command(publication.revision(), AnswerOrder.AUTHORED, "hotspot-survey"), configuration);
        var principal = SecurityContextHolder.getContext().getAuthentication();
        try (var storage = new HotspotObjectStorage()) {
            useRetainedHotspotReader(storage.reader(context.getBean(MediaStorageProperties.class)));
            mvc().perform(get("/api/v2/attempts/{id}", start.attemptId()).principal(principal))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.activityKind").value("UNGRADED"))
                    .andExpect(jsonPath("$.items[0].question.content.image.availability").value("AVAILABLE"))
                    .andExpect(jsonPath("$.items[0].question.content.image.url").isString());
            assertThat(storage.heads.get()).isEqualTo(1);
            storage.status.set(503);
            mvc().perform(get("/api/v2/attempts/{id}", start.attemptId()).principal(principal))
                    .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.items").doesNotExist());
            assertThat(storage.heads.get()).isEqualTo(2);
        }
    }

    @Test void hotspotUnfinishedReviewAndAnswerKeyDoNotCheckStorage() throws Exception {
        var attemptId = hotspotAttempt(1, AnswerOrder.AUTHORED).start().attemptId();
        var principal = SecurityContextHolder.getContext().getAuthentication();
        try (var storage = new HotspotObjectStorage()) {
            useRetainedHotspotReader(storage.reader(context.getBean(MediaStorageProperties.class)));
            for (int storageStatus : List.of(200, 503)) {
                storage.status.set(storageStatus);
                for (String path : List.of("/review", "/answer-key")) {
                    mvc().perform(get("/api/v2/attempts/{id}" + path, attemptId).principal(principal))
                            .andExpect(status().isConflict()).andExpect(jsonPath("$.detail").value("Attempt is not active"))
                            .andExpect(jsonPath("$.items").doesNotExist());
                    assertThat(storage.heads.get()).isZero();
                }
            }
        }
    }

    @Test void hotspotRechecksCurrentAccessAfterStorageAndLeavesCallerOwnedTransactionsIntact() throws Exception {
        var attemptId = hotspotAttempt(1, AnswerOrder.AUTHORED).start().attemptId();
        var checks = new AtomicInteger();
        useRetainedHotspotReader(object -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            checks.incrementAndGet();
            assertThat(sql.update("""
                    DELETE rp FROM role_permissions rp JOIN user_roles ur ON ur.role_id=rp.role_id
                      JOIN permissions p ON p.permission_id=rp.permission_id
                    WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name='ATTEMPT_READ'
                    """, ownerId.toString())).isEqualTo(1);
        });
        var read = new TransactionTemplate(manager);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        assertThatThrownBy(() -> read.execute(status -> views.read(attemptId))).isInstanceOfSatisfying(
                AttemptDeliveryException.class, failure -> assertThat(failure.reason())
                        .isEqualTo(AttemptDeliveryException.Reason.UNAVAILABLE));
        assertThat(checks).hasValue(0);
        mvc().perform(get("/api/v2/attempts/{id}", attemptId).principal(SecurityContextHolder.getContext().getAuthentication()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.items").doesNotExist());
        assertThat(checks).hasValue(1);
    }

    @Test void hotspotExactSavedV1AndTestV2RemainDistinctAfterAuthorEdits() {
        var publication = hotspotPublication(1); binding.bind(quizId, publication.revision());
        tx.executeWithoutResult(s -> {
            var q = questions.findById(publication.questions().get(0)).orElseThrow(); var content = authored(QuestionType.HOTSPOT);
            content.path("regions").forEach(r -> ((ObjectNode) r).put("correct", r.path("id").asInt() == 2));
            q.setContent(content.toString()); questions.saveAndFlush(q);
        });
        var later = publish(1, publication.questions()); var q2 = publications.read(quizId, later).content().items().get(0).question();
        var bindingV2 = new QuestionContractBinding(q2.id(), hotspotResponseV2().version(), hotspotScoringV2().version());
        questionContracts.bind(ownerId, later, List.of(bindingV2));
        var q1 = publications.read(quizId, publication.revision()).content().items().get(0).question();
        var payload = json.createObjectNode().put("selectedRegionId", 1); var restarted = restartedHotspotContracts();
        assertThat(restarted.resolve(ownerId, publication.revision()).get(q1.id()).scoring().score(q1, payload).earned()).isEqualByComparingTo("1");
        assertThat(new HotspotScoringContractV1().score(q2, payload).earned()).isEqualByComparingTo("0");
        assertThat(restarted.resolve(ownerId, later).get(q2.id()).scoring().score(q2, payload).earned()).isEqualByComparingTo("1");
        assertThat(restarted.resolve(ownerId, later).get(q2.id()).binding()).isEqualTo(bindingV2);
    }

    @Test void hotspotUnknownContractAndReachedBindingFailurePreserveCommittedPublication() {
        var publication = hotspotPublication(2); var before = publications.current(quizId).orElseThrow();
        var expected = new ArrayList<>(publications.read(quizId, publication.revision()).content().items().stream()
                .map(item -> SupportedQuestionContracts.binding(item.question())).toList());
        var last = expected.get(1); expected.set(1, new QuestionContractBinding(last.questionRevisionId(), last.response(),
                new ContractVersion(last.scoring().id(), 99)));
        assertThatThrownBy(() -> questionContracts.bind(ownerId, publication.revision(), expected)).isInstanceOf(ContractResolutionException.class);
        assertThat(count("question_revision_contract_bindings")).isZero(); assertThat(publications.current(quizId).orElseThrow()).isEqualTo(before);
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.startsWith("INSERT INTO question_revision_contract_bindings") && reached.compareAndSet(false, true))
                throw new SQLException("hotspot-binding-write-failure", "08006");
        };
        assertThatThrownBy(() -> binding.bind(quizId, publication.revision())).isInstanceOf(ContractResolutionException.class);
        assertThat(reached).isTrue(); observer().reset();
        assertThat(count("question_revision_contract_bindings")).isZero(); assertThat(publications.current(quizId).orElseThrow()).isEqualTo(before);
        assertThat(count("quiz_publications")).isEqualTo(1); assertThat(count("quiz_publication_receipts")).isEqualTo(1);
        assertThat(binding.bind(quizId, publication.revision())).hasSize(2);
        assertThat(binding.bind(quizId, publication.revision())).hasSize(2);
    }

    @Test void hotspotCompetingBindingsHaveOneDurableWinnerAfterReconstruction() throws Exception {
        var publication = hotspotPublication(1); var q = publications.read(quizId, publication.revision()).content().items().get(0).question();
        var a = SupportedQuestionContracts.binding(q); var b = new QuestionContractBinding(q.id(), hotspotResponseV2().version(), hotspotScoringV2().version());
        var barrier = new CyclicBarrier(2); var pool = Executors.newFixedThreadPool(2);
        java.util.function.Function<QuestionContractBinding, Boolean> write = value -> {
            authenticate(username);
            try { barrier.await(120, TimeUnit.SECONDS); questionContracts.bind(ownerId, publication.revision(), List.of(value)); return true; }
            catch (ContractResolutionException failure) { assertThat(failure.reason()).isEqualTo(ContractResolutionException.Reason.BINDING_CONFLICT); return false; }
            catch (Exception failure) { throw new AssertionError(failure); }
            finally { SecurityContextHolder.clearContext(); }
        };
        try {
            var first = pool.submit(() -> write.apply(a)); var second = pool.submit(() -> write.apply(b));
            assertThat(List.of(first.get(180, TimeUnit.SECONDS), second.get(180, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        } finally { pool.shutdownNow(); assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue(); }
        var saved = restartedHotspotContracts().resolve(ownerId, publication.revision()).get(q.id()).binding();
        assertThat(saved).isIn(a, b); assertThat(count("question_revision_contract_bindings")).isEqualTo(1);
        assertThatThrownBy(() -> questionContracts.bind(ownerId, publication.revision(), List.of(saved.equals(a) ? b : a)))
                .isInstanceOf(ContractResolutionException.class);
        assertThat(restartedHotspotContracts().resolve(ownerId, publication.revision()).get(q.id()).binding()).isEqualTo(saved);
    }

    @ParameterizedTest @ValueSource(strings = {"attempt_accepted_response", "attempt_lifecycle_state", "attempt_trace_event", "attempt_command_receipt"})
    void hotspotAcceptanceRollbackReplayForeignReferencesAndAuthorityUseRealWriters(String table) {
        var attempt = hotspotAttempt(2, AnswerOrder.AUTHORED); var command = hotspotCommand(attempt, "hotspot-durable", hotspotInput(attempt, 0, "1"));
        long receipts = count("attempt_command_receipt"), traces = count("attempt_trace_event"); var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            boolean checkpoint = statement.contains(table) && (table.equals("attempt_accepted_response") || table.equals("attempt_trace_event")
                    ? statement.stripLeading().startsWith("INSERT") : statement.stripLeading().startsWith("UPDATE"));
            if (checkpoint && reached.compareAndSet(false, true))
                throw new SQLException("hotspot-accept-write-failure", "08006");
        };
        try { assertThatThrownBy(() -> responses.accept(command)).isInstanceOfAny(ResponseAcceptanceException.class,
                uk.gegc.quizmaker.features.attempt.domain.model.receipt.ReceiptException.class); }
        finally { observer().reset(); }
        assertThat(reached).isTrue();
        assertThat(count("attempt_accepted_response")).isZero(); assertThat(count("attempt_command_receipt")).isEqualTo(receipts);
        assertThat(count("attempt_trace_event")).isEqualTo(traces);
        assertThat(tx.execute(s -> sql.queryForObject("SELECT row_version FROM attempt_lifecycle_state WHERE attempt_id=UUID_TO_BIN(?)",
                Long.class, attempt.start().attemptId().toString())).longValue()).isEqualTo(1);
        var foreign = hotspotInput(attempt, 1, "1"); // A real region from another item in the same form.
        assertThatThrownBy(() -> responses.accept(hotspotCommand(attempt, "hotspot-foreign", foreign))).isInstanceOf(ResponseAcceptanceException.class);
        assertThat(count("attempt_accepted_response")).isZero();
        var accepted = responses.accept(command);
        var recreated = new ResponseAcceptanceServiceImpl(context.getBean(AuthenticatedSubjectResolver.class), context.getBean(AttemptAccessService.class),
                context.getBean(AttemptReadFactsService.class), context.getBean(AttemptLifecycleService.class), context.getBean(AcceptedResponseRepository.class),
                context.getBean(CommandReceiptService.class), context.getBean(ExecutionTraceService.class), context.getBean(Clock.class), metrics, manager);
        assertThat(recreated.accept(command).acceptedResponseId()).isEqualTo(accepted.acceptedResponseId());
        assertThat(recreated.accept(command).replayed()).isTrue();
        SecurityContextHolder.clearContext(); assertThatThrownBy(() -> recreated.accept(command)).isInstanceOf(ResponseAcceptanceException.class);
        var other = "hotspot-other-" + UUID.randomUUID().toString().substring(0, 8); var otherId = user(other, true);
        grant(otherId, "ATTEMPT_READ", "ATTEMPT_CREATE"); authenticate(other);
        assertThatThrownBy(() -> recreated.accept(command)).isInstanceOf(ResponseAcceptanceException.class);
        authenticate(username); assertThat(recreated.accept(command).replayed()).isTrue();
        tx.executeWithoutResult(s -> sql.update("DELETE rp FROM role_permissions rp JOIN roles r ON r.role_id=rp.role_id "
                + "JOIN user_roles ur ON ur.role_id=r.role_id JOIN permissions p ON p.permission_id=rp.permission_id "
                + "WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name='ATTEMPT_CREATE'", ownerId.toString()));
        assertThatThrownBy(() -> recreated.accept(command)).isInstanceOf(ResponseAcceptanceException.class);
        grant(ownerId, "ATTEMPT_CREATE"); assertThat(recreated.accept(command).replayed()).isTrue();
        assertThat(count("attempt_accepted_response")).isEqualTo(1);
    }

    @Test void hotspotBatchAndCallerRollbackRetainOneAtomicOutcome() {
        var attempt = hotspotAttempt(2, AnswerOrder.SHUFFLED_PER_ATTEMPT);
        var items = IntStream.range(0, 2).mapToObj(i -> new ResponseBatchAcceptanceService.BatchItem(attempt.form().items().get(i).id(),
                QuestionType.HOTSPOT, hotspotInput(attempt, i, i == 0 ? "1" : "2"))).toList();
        var command = new ResponseBatchAcceptanceService.BatchCommand(attempt.start().attemptId(), 1, CommandReceipt.Key.from("hotspot-batch"), items);
        var outer = new TransactionTemplate(manager); outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        outer.executeWithoutResult(s -> { batches.acceptBatch(command); assertThat(count("attempt_accepted_response")).isEqualTo(2); s.setRollbackOnly(); });
        assertThat(count("attempt_accepted_response")).isZero();
        var accepted = batches.acceptBatch(command); assertThat(batches.acceptBatch(command).replayed()).isTrue();
        assertThat(count("attempt_accepted_response")).isEqualTo(2);
        var submitted = submissions.submit(new AttemptSubmissionService.Command(attempt.start().attemptId(), accepted.stateVersion(), true,
                CommandReceipt.Key.from("hotspot-batch-submit")));
        assertThat(results.finalizeSubmission(submitted.submissionId()).score().earned()).isEqualTo(1);
    }

    @Test void hotspotInternalFormsHaveBoundedSqlAndVersionResolutionDoesNotReadContentOrStorage() throws Exception {
        var checks = new AtomicInteger();
        useRetainedHotspotReader(object -> checks.incrementAndGet());
        var totals = new ArrayList<Integer>();
        var participantTotals = new ArrayList<Integer>();
        var reviewTotals = new ArrayList<Integer>();
        var reviewWithoutContextTotals = new ArrayList<Integer>();
        for (int size : List.of(1, 20)) {
            int distinctImages = size == 1 ? 1 : size / 2;
            var attempts = new ArrayList<HotspotAttempt>();
            for (int parent = 0; parent < 3; parent++) attempts.add(hotspotAttempt(
                    hotspotPublication(size, distinctImages), AnswerOrder.SHUFFLED_PER_ATTEMPT));
            int storageCalls = imageStorage.calls; observer().selects.clear();
            for (var attempt : attempts) {
                var rendered = json.readTree(json.writeValueAsString(hotspotForm(attempt.start().attemptId())));
                assertThat(rendered.path("items")).hasSize(size);
                assertThat(rendered.toString()).doesNotContain("correct", "imageUrl", "sourceKey", "https:");
            }
            totals.add(observer().selects.size()); assertThat(imageStorage.calls).isEqualTo(storageCalls);
            observer().selects.clear(); checks.set(0);
            for (var attempt : attempts) {
                var rendered = json.readTree(json.writeValueAsString(view(attempt.start().attemptId())));
                assertThat(rendered.path("items")).hasSize(size);
                assertThat(rendered.at("/items/0/content/image/availability").asText()).isEqualTo("AVAILABLE");
            }
            participantTotals.add(observer().selects.size());
            assertThat(observer().selects.stream().filter(statement -> statement.contains("FROM quiz_revision_images")
                    && statement.contains("question_revision_id IN"))).hasSize(6);
            assertThat(checks).hasValue(3 * distinctImages);
            assertThat(imageStorage.calls).isEqualTo(storageCalls);
            observer().selects.clear();
            assertThat(restartedHotspotContracts().resolve(ownerId, attempts.get(0).publication().revision())).hasSize(size);
            assertThat(observer().selects).isNotEmpty().hasSizeLessThan(10)
                    .allSatisfy(statement -> assertThat(statement).doesNotContain("content", "question_text", "normalized_text", "documents"));
            assertThat(imageStorage.calls).isEqualTo(storageCalls);
            for (var attempt : attempts) {
                String key = "hotspot-measure-" + UUID.randomUUID();
                var answers = attempt.form().items().stream().map(item -> {
                    var hotspot = (ParticipantContent.Hotspot) item.content();
                    var answer = json.createObjectNode().put("selectedRegionId", hotspot.regions().get(0).id().toString());
                    return new ResponseBatchAcceptanceService.BatchItem(item.id(), QuestionType.HOTSPOT, answer);
                }).toList();
                var accepted = batches.acceptBatch(new ResponseBatchAcceptanceService.BatchCommand(attempt.start().attemptId(),
                        attempt.start().stateVersion(), CommandReceipt.Key.from(key + "-answers"), answers));
                var submitted = submissions.submit(new AttemptSubmissionService.Command(attempt.start().attemptId(),
                        accepted.stateVersion(), true, CommandReceipt.Key.from(key + "-submit")));
                results.finalizeSubmission(submitted.submissionId());
                releases.release(submitted.submissionId());
            }
            observer().selects.clear(); checks.set(0);
            for (var attempt : attempts) {
                var rendered = json.readTree(json.writeValueAsString(views.review(attempt.start().attemptId(),
                        true, true, true)));
                assertThat(rendered.path("items")).hasSize(size);
                assertThat(rendered.at("/items/0/content/image/availability").asText()).isEqualTo("AVAILABLE");
                assertThat(rendered.at("/result/items")).hasSize(size);
                assertThat(rendered.at("/result/items").findValuesAsText("responseState"))
                        .containsExactlyElementsOf(Collections.nCopies(size, "ACCEPTED"));
            }
            reviewTotals.add(observer().selects.size());
            assertThat(observer().selects.stream().filter(statement -> statement.contains("FROM quiz_revision_images")
                    && statement.contains("question_revision_id IN"))).hasSize(6);
            assertThat(checks).hasValue(3 * distinctImages);
            assertThat(imageStorage.calls).isEqualTo(storageCalls);
            observer().selects.clear(); checks.set(0);
            for (var attempt : attempts) {
                var rendered = json.readTree(json.writeValueAsString(views.review(attempt.start().attemptId(),
                        true, true, false)));
                assertThat(rendered.has("items")).isFalse();
                assertThat(rendered.at("/result/items")).hasSize(size);
            }
            reviewWithoutContextTotals.add(observer().selects.size());
            assertThat(observer().selects.stream().filter(statement -> statement.contains("FROM quiz_revision_images")
                    && statement.contains("question_revision_id IN"))).hasSize(attempts.size());
            assertThat(checks).hasValue(0);
            assertThat(imageStorage.calls).isEqualTo(storageCalls);
        }
        assertThat(totals.get(0)).isPositive().isLessThan(150); assertThat(totals.get(1)).isEqualTo(totals.get(0));
        assertThat(participantTotals.get(0)).isPositive().isLessThan(180);
        assertThat(participantTotals.get(1)).isEqualTo(participantTotals.get(0));
        assertThat(reviewTotals.get(0)).isPositive().isLessThan(250);
        assertThat(reviewTotals.get(1)).isEqualTo(reviewTotals.get(0));
        assertThat(reviewWithoutContextTotals.get(0)).isPositive().isLessThan(reviewTotals.get(0));
        assertThat(reviewWithoutContextTotals.get(1)).isEqualTo(reviewWithoutContextTotals.get(0));
        System.out.println("HOTSPOT internal form SQL for 3 parents with 1/20 items: " + totals);
        System.out.println("HOTSPOT participant view SQL for 3 parents with 1/20 items: " + participantTotals);
        System.out.println("HOTSPOT released review SQL for 3 parents with 1/20 items: " + reviewTotals);
        System.out.println("HOTSPOT released review without context SQL for 3 parents with 1/20 items: " + reviewWithoutContextTotals);
    }

    private MediaFixture complianceMediaFixture(boolean complete) {
        quizId = newQuiz();
        UUID asset = tx.execute(s -> {
            var a = new uk.gegc.quizmaker.features.media.domain.model.MediaAsset(); a.setId(UUID.randomUUID());
            a.setType(uk.gegc.quizmaker.features.media.domain.model.MediaAssetType.IMAGE);
            a.setStatus(uk.gegc.quizmaker.features.media.domain.model.MediaAssetStatus.READY);
            a.setKey("compliance/" + a.getId()); a.setMimeType("image/png"); a.setSizeBytes(1024L); a.setWidth(640); a.setHeight(480);
            a.setCreatedBy(username); return mediaAssets.saveAndFlush(a).getId();
        });
        imageStorage.preparing = true;
        try { retainedImages.prepare(Set.of(asset), username); } finally { imageStorage.preparing = false; }
        assertThat(imageStorage.calls).isPositive(); var storageCalls = imageStorage.calls;
        var id = draft(QuestionType.COMPLIANCE);
        tx.executeWithoutResult(s -> {
            var q = questions.findById(id).orElseThrow(); var content = authored(QuestionType.COMPLIANCE);
            for (int i : List.of(0, 2)) {
                var statement = (ObjectNode) content.path("statements").get(i); statement.remove("text");
                statement.putObject("media").put("assetId", asset.toString());
            }
            q.setContent(content.toString()); questions.saveAndFlush(q); retainedImages.bind(id, Set.of(asset), Set.of(), username);
        });
        var revision = publish(0, List.of(id)); binding.bind(quizId, revision);
        var publication = publications.read(quizId, revision); var question = publication.content().items().get(0).question();
        assertThat(publication.images()).hasSize(1); retainedImages.remove(asset, username);
        var start = starts.start(command(revision, AnswerOrder.SHUFFLED_PER_ATTEMPT, "compliance-media-start-" + UUID.randomUUID()));
        doAnswer(call -> {
            assertThat((UUID) call.getArgument(0)).isEqualTo(start.attemptId());
            assertThat((UUID) call.getArgument(1)).isEqualTo(revision);
            List<ParticipantViewMediaReader.Reference> refs = call.getArgument(2);
            assertThat(refs).hasSize(2); assertThat(refs.stream().map(ParticipantViewMediaReader.Reference::optionId).distinct()).hasSize(2);
            var images = new HashMap<ParticipantViewMediaReader.Reference, ParticipantViewMediaReader.Image>();
            for (var ref : refs) {
                assertThat(ref.assetId()).isEqualTo(asset); assertThat(ref.questionRevisionId()).isEqualTo(question.id());
                assertThat(ref.optionId()).isNotNull();
                images.put(ref, new ParticipantViewMediaReader.Image(ParticipantViewMediaReader.Availability.AVAILABLE, GRANTED_INLINE_URL));
            }
            return images;
        }).when(mediaReader).read(any(), any(), any());
        var delivered = delivery.read(start.attemptId()); var item = delivered.form().items().get(0);
        var form = (AttemptFormResponse.Compliance) AttemptFormResponse.from(delivered).items().get(0).content();
        assertThat(form.statements().stream().filter(s -> s.image() != null)).hasSize(2);
        form.statements().stream().filter(s -> s.image() != null).forEach(s -> {
            assertThat(s.text()).isNull(); assertThat(s.image().url()).isEqualTo(GRANTED_INLINE_URL);
            assertThat(s.image().width()).isEqualTo(640);
        });
        assertThat(((AttemptFormResponse.Compliance) view(start.attemptId()).items().get(0).content()).statements()).isEqualTo(form.statements());
        if (complete) {
            var raw = json.createObjectNode(); var selected = raw.putArray("selectedStatementIds");
            question.options().stream().filter(o -> o.sourceKey().equals("1") || o.sourceKey().equals("3"))
                    .forEach(o -> selected.add(o.id().toString()));
            var accepted = responses.accept(new ResponseAcceptanceService.Command(start.attemptId(), item.id(), 1,
                    CommandReceipt.Key.from("compliance-media-answer"), QuestionType.COMPLIANCE, raw));
            var submitted = submissions.submit(new AttemptSubmissionService.Command(start.attemptId(), accepted.stateVersion(), true,
                    CommandReceipt.Key.from("compliance-media-submit")));
            assertThat(results.finalizeSubmission(submitted.submissionId()).score().earned()).isEqualTo(1); releases.release(submitted.submissionId());
            assertThat(view(start.attemptId()).result().totalScore().earned()).isEqualTo(1);
        }
        assertThat(imageStorage.calls).isEqualTo(storageCalls);
        return new MediaFixture(start.attemptId(), item, asset);
    }

    @ParameterizedTest @EnumSource(ParticipantViewMediaReader.Availability.class)
    void complianceReleasedImagesUseCurrentAuthorityWithoutChangingPersistedResults(ParticipantViewMediaReader.Availability availability) throws Exception {
        var fixture = complianceMediaFixture(true); var original = view(fixture.attempt());
        var before = List.of(count("attempt_accepted_response"), count("attempt_submission"), count("attempt_automatic_result"),
                count("attempt_result_release"), count("attempt_trace_event"));
        inlineAvailability(availability); clearInvocations(mediaReader);
        var payload = json.readTree(json.writeValueAsString(view(fixture.attempt())));
        for (var statement : payload.at("/items/0/content/statements")) if (statement.has("image")) {
            assertThat(statement.at("/image/availability").asText()).isEqualTo(availability.name());
            assertThat(statement.path("image").has("url")).isEqualTo(availability == ParticipantViewMediaReader.Availability.AVAILABLE);
            if (availability == ParticipantViewMediaReader.Availability.AVAILABLE)
                assertThat(statement.at("/image/url").asText()).isEqualTo(GRANTED_INLINE_URL);
        }
        assertThat(payload.toString()).doesNotContain("retained-images/", "assetId", "cdnUrl", "compliant");
        verify(mediaReader, times(1)).read(eq(fixture.attempt()), any(), argThat(refs -> refs.size() == 2));
        assertThat(payload.at("/result/totalScore/earned").asLong()).isEqualTo(original.result().totalScore().earned());
        assertThat(List.of(count("attempt_accepted_response"), count("attempt_submission"), count("attempt_automatic_result"),
                count("attempt_result_release"), count("attempt_trace_event"))).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"UNAVAILABLE", "RESTRICTED", "missing-reader", "missing-occurrence", "foreign-occurrence"})
    void complianceMediaDenialsPreserveStateAndSuccessfulCurrentAuthorityRestoresTheSameForm(String defect) {
        var fixture = complianceMediaFixture(false); var before = view(fixture.attempt());
        switch (defect) {
            case "UNAVAILABLE", "RESTRICTED" -> inlineAvailability(ParticipantViewMediaReader.Availability.valueOf(defect));
            case "missing-reader" -> doAnswer(call -> new InitialParticipantViewMediaReader()
                    .read(call.getArgument(0), call.getArgument(1), call.getArgument(2))).when(mediaReader).read(any(), any(), any());
            default -> doAnswer(call -> {
                List<ParticipantViewMediaReader.Reference> refs = call.getArgument(2); var ref = refs.get(0);
                if (defect.equals("foreign-occurrence")) ref = new ParticipantViewMediaReader.Reference(
                        ref.formItemId(), ref.questionRevisionId(), ref.assetId(), UUID.randomUUID());
                return Map.of(ref, new ParticipantViewMediaReader.Image(ParticipantViewMediaReader.Availability.AVAILABLE, GRANTED_INLINE_URL));
            }).when(mediaReader).read(any(), any(), any());
        }
        assertThatThrownBy(() -> view(fixture.attempt())).isInstanceOf(uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.class);
        assertThatThrownBy(() -> delivery.read(fixture.attempt())).isInstanceOf(uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.class);
        assertThat(count("attempt_accepted_response")).isZero(); assertThat(count("attempt_submission")).isZero();
        inlineAvailability(ParticipantViewMediaReader.Availability.AVAILABLE);
        assertThat(view(fixture.attempt())).isEqualTo(before);
        assertThat(AttemptFormResponse.from(delivery.read(fixture.attempt())).items()).hasSize(1);
    }

    @Test void mediaOnlyMatchingUsesRealRetentionPublicationAcceptanceAndGradeWithoutStorageIoDuringExecution() {
        matchingMediaFixture(true);
    }

    private record MediaFixture(UUID attempt, ParticipantForm.Item item, UUID asset) { }
    private static final String GRANTED_INLINE_URL = "https://display.example.invalid/reader-authorized-original";
    private MediaFixture matchingMediaFixture(boolean complete) {
        quizId = newQuiz();
        var asset = tx.execute(s -> {
            var a = new uk.gegc.quizmaker.features.media.domain.model.MediaAsset(); a.setId(UUID.randomUUID());
            a.setType(uk.gegc.quizmaker.features.media.domain.model.MediaAssetType.IMAGE);
            a.setStatus(uk.gegc.quizmaker.features.media.domain.model.MediaAssetStatus.READY);
            a.setKey("matching/" + a.getId()); a.setMimeType("image/png"); a.setSizeBytes(1024L); a.setWidth(640); a.setHeight(480);
            a.setCreatedBy(username); return mediaAssets.saveAndFlush(a).getId();
        });
        imageStorage.preparing = true;
        try { retainedImages.prepare(Set.of(asset), username); } finally { imageStorage.preparing = false; }
        assertThat(imageStorage.calls).isPositive(); var storageCalls = imageStorage.calls;
        var id = draft(QuestionType.MATCHING);
        tx.executeWithoutResult(s -> {
            var q = questions.findById(id).orElseThrow(); var content = authored(QuestionType.MATCHING);
            var left = (ObjectNode) content.path("left").get(0); left.remove("text"); left.putObject("media").put("assetId", asset.toString());
            var right = (ObjectNode) content.path("right").get(1); right.remove("text"); right.putObject("media").put("assetId", asset.toString());
            q.setContent(content.toString()); questions.saveAndFlush(q); retainedImages.bind(id, Set.of(asset), Set.of(), username);
        });
        var revision = publish(0, List.of(id)); binding.bind(quizId, revision);
        var publication = publications.read(quizId, revision);
        assertThat(publication.images()).hasSize(1);
        retainedImages.remove(asset, username);
        var started = starts.start(command(revision, AnswerOrder.SHUFFLED_PER_ATTEMPT, "matching-media-start-" + UUID.randomUUID()));
        doAnswer(call -> {
            assertThat((UUID) call.getArgument(0)).isEqualTo(started.attemptId());
            assertThat((UUID) call.getArgument(1)).isEqualTo(revision);
            List<ParticipantViewMediaReader.Reference> refs = call.getArgument(2);
            assertThat(refs).hasSize(2); assertThat(refs.stream().map(ParticipantViewMediaReader.Reference::optionId).distinct()).hasSize(2);
            var result = new HashMap<ParticipantViewMediaReader.Reference, ParticipantViewMediaReader.Image>();
            for (var ref : refs) {
                assertThat(ref.assetId()).isEqualTo(asset); assertThat(ref.optionId()).isNotNull();
                assertThat(ref.questionRevisionId()).isEqualTo(publication.content().items().get(0).question().id());
                result.put(ref, new ParticipantViewMediaReader.Image(ParticipantViewMediaReader.Availability.AVAILABLE, GRANTED_INLINE_URL));
            }
            return result;
        }).when(mediaReader).read(any(), any(), any());
        var delivered = delivery.read(started.attemptId());
        var item = delivered.form().items().get(0);
        var matching = (ParticipantContent.Matching) item.content();
        assertThat(matching.left().get(0).text()).isNull(); assertThat(matching.left().get(0).image().width()).isEqualTo(640);
        assertThat(matching.left().get(0).image().assetId()).isEqualTo(asset);
        var publicForm = AttemptFormResponse.from(delivered);
        assertThat(((AttemptFormResponse.Matching) publicForm.items().get(0).content()).left().get(0).image().url()).isEqualTo(GRANTED_INLINE_URL);
        assertThat(((AttemptFormResponse.Matching) view(started.attemptId()).items().get(0).content()).left().get(0).image().url()).isEqualTo(GRANTED_INLINE_URL);
        if (!complete) return new MediaFixture(started.attemptId(), item, asset);
        var raw = input(item, true);
        // Input helper uses displayed order. Address the exact captured right identity after shuffling.
        var rightId = publication.content().items().get(0).question().options().stream()
                .filter(o -> o.sourceKey().equals("right/10")).findFirst().orElseThrow().id();
        var secondRight = publication.content().items().get(0).question().options().stream()
                .filter(o -> o.sourceKey().equals("right/11")).findFirst().orElseThrow().id();
        ((ObjectNode) raw.path("matches").get(0)).put("rightId", rightId.toString());
        ((ObjectNode) raw.path("matches").get(1)).put("rightId", secondRight.toString());
        var accepted = responses.accept(new ResponseAcceptanceService.Command(started.attemptId(), item.id(), 1,
                CommandReceipt.Key.from("matching-media-answer"), QuestionType.MATCHING, raw));
        var submitted = submissions.submit(new AttemptSubmissionService.Command(started.attemptId(), accepted.stateVersion(), true, CommandReceipt.Key.from("matching-media-submit")));
        assertThat(results.finalizeSubmission(submitted.submissionId()).score().earned()).isEqualTo(1); releases.release(submitted.submissionId());
        assertThat(view(started.attemptId()).result().totalScore().earned()).isEqualTo(1);
        assertThat(imageStorage.calls).isEqualTo(storageCalls);
        return new MediaFixture(started.attemptId(), item, asset);
    }

    private void inlineAvailability(ParticipantViewMediaReader.Availability availability) {
        doAnswer(call -> {
            List<ParticipantViewMediaReader.Reference> refs = call.getArgument(2);
            assertThat(refs).hasSize(2);
            var result = new HashMap<ParticipantViewMediaReader.Reference, ParticipantViewMediaReader.Image>();
            refs.forEach(ref -> result.put(ref, new ParticipantViewMediaReader.Image(availability,
                    availability == ParticipantViewMediaReader.Availability.AVAILABLE ? GRANTED_INLINE_URL : null)));
            return result;
        }).when(mediaReader).read(any(), any(), any());
    }

    @ParameterizedTest @EnumSource(ParticipantViewMediaReader.Availability.class)
    void releasedInlineImagesUseOneCurrentAuthorityBatchAndNeverCapturedUrls(ParticipantViewMediaReader.Availability availability) throws Exception {
        var fixture = matchingMediaFixture(true); var original = view(fixture.attempt());
        var evidence = List.of(count("attempt_accepted_response"), count("attempt_submission"), count("attempt_automatic_result"),
                count("attempt_result_release"), count("attempt_trace_event"));
        inlineAvailability(availability); clearInvocations(mediaReader);
        var payload = json.readTree(mvc().perform(get("/api/v2/attempts/{id}", fixture.attempt())
                .principal(SecurityContextHolder.getContext().getAuthentication())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(payload.at("/items/0/content/left/0/image/availability").asText()).isEqualTo(availability.name());
        var columns = payload.at("/items/0/content");
        for (String side : List.of("left", "right")) for (var option : columns.path(side)) if (option.has("image")) {
            assertThat(option.path("image").has("url")).isEqualTo(availability == ParticipantViewMediaReader.Availability.AVAILABLE);
            if (availability == ParticipantViewMediaReader.Availability.AVAILABLE)
                assertThat(option.at("/image/url").asText()).isEqualTo(GRANTED_INLINE_URL);
        }
        assertThat(payload.toString()).doesNotContain("retained-images/", "assetId", "cdnUrl");
        verify(mediaReader, times(1)).read(eq(fixture.attempt()), any(), argThat(refs -> refs.size() == 2));
        assertThat(payload.at("/result/totalScore/earned").asLong()).isEqualTo(original.result().totalScore().earned());
        assertThat(List.of(count("attempt_accepted_response"), count("attempt_submission"), count("attempt_automatic_result"),
                count("attempt_result_release"), count("attempt_trace_event"))).isEqualTo(evidence);
    }

    @ParameterizedTest @EnumSource(value = ParticipantViewMediaReader.Availability.class, names = {"UNAVAILABLE", "RESTRICTED"})
    void activeInlineImagesDenyBothViewAndFormWithoutMutatingAnswersOrState(ParticipantViewMediaReader.Availability availability) throws Exception {
        var fixture = matchingMediaFixture(false); var version = view(fixture.attempt()).stateVersion();
        inlineAvailability(availability);
        mvc().perform(get("/api/v2/attempts/{id}", fixture.attempt())
                .principal(SecurityContextHolder.getContext().getAuthentication())).andExpect(status().isServiceUnavailable());
        var formMvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(new AttemptFormController(delivery))
                .setControllerAdvice(new AttemptDeliveryErrorHandler()).build();
        var body = formMvc.perform(get("/api/v2/attempts/{id}/form", fixture.attempt()))
                .andExpect(status().isServiceUnavailable()).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain(GRANTED_INLINE_URL, "retained-images/", "assetId", "cdnUrl");
        assertThat(count("attempt_accepted_response")).isZero(); assertThat(count("attempt_submission")).isZero();
        inlineAvailability(ParticipantViewMediaReader.Availability.AVAILABLE);
        assertThat(view(fixture.attempt()).stateVersion()).isEqualTo(version);
        assertThat(AttemptFormResponse.from(delivery.read(fixture.attempt())).items()).hasSize(1);
    }

    @Test void missingInlineMediaIntegrationFailsClosedAfterRealSuccessfulControl() {
        var fixture = matchingMediaFixture(true);
        doAnswer(call -> new InitialParticipantViewMediaReader()
                .read(call.getArgument(0), call.getArgument(1), call.getArgument(2))).when(mediaReader).read(any(), any(), any());
        assertThatThrownBy(() -> view(fixture.attempt())).isInstanceOfSatisfying(
                uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.class,
                failure -> assertThat(failure.reason().name()).isEqualTo("UNSUPPORTED"));
        inlineAvailability(ParticipantViewMediaReader.Availability.AVAILABLE);
        assertThat(view(fixture.attempt()).result().totalScore().earned()).isEqualTo(1);
        var active = matchingMediaFixture(false);
        var absent = new AttemptDeliveryServiceImpl(context.getBean(AttemptReadFactsService.class), manager, metrics, context.getBean(Clock.class),
                context.getBean(PracticeLanguageProjection.class));
        assertThatThrownBy(() -> absent.read(active.attempt())).isInstanceOfSatisfying(
                uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.class,
                failure -> assertThat(failure.reason().name()).isEqualTo("UNSUPPORTED"));
    }

    @ParameterizedTest @ValueSource(strings = {"missing", "foreign-option"})
    void incompleteOrWrongOccurrenceInlinePermissionCannotReleaseAnyUrl(String defect) {
        var fixture = matchingMediaFixture(true);
        doAnswer(call -> {
            List<ParticipantViewMediaReader.Reference> refs = call.getArgument(2);
            var first = refs.get(0);
            var key = defect.equals("missing") ? first : new ParticipantViewMediaReader.Reference(
                    first.formItemId(), first.questionRevisionId(), first.assetId(), UUID.randomUUID());
            return Map.of(key, new ParticipantViewMediaReader.Image(ParticipantViewMediaReader.Availability.AVAILABLE, GRANTED_INLINE_URL));
        }).when(mediaReader).read(any(), any(), any());
        assertThatThrownBy(() -> view(fixture.attempt())).isInstanceOfSatisfying(
                uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.class,
                failure -> assertThat(failure.reason().name()).isEqualTo("CORRUPT"));
    }

    private record OpenAttempt(UUID id, ParticipantForm.Item item) { }
    private OpenAttempt openAttempt() {
        var revision = publishNewQuiz(List.of(QuestionType.OPEN));
        binding.bind(quizId, revision);
        var start = starts.start(command(revision, AnswerOrder.AUTHORED, "open-start-" + UUID.randomUUID()));
        return new OpenAttempt(start.attemptId(), delivery.read(start.attemptId()).form().items().get(0));
    }
    private ResponseAcceptanceService.Command openCommand(OpenAttempt attempt, String key, com.fasterxml.jackson.databind.JsonNode payload) {
        return new ResponseAcceptanceService.Command(attempt.id(), attempt.item().id(), 1, CommandReceipt.Key.from(key), QuestionType.OPEN, payload);
    }

    @ParameterizedTest @ValueSource(strings = {"{}", "{\"answer\":null}", "{\"answer\":42}", "{\"answer\":true}"})
    void invalidOpenPayloadNeverCreatesAnAcceptanceReceiptOrStateChange(String raw) throws Exception {
        var attempt = openAttempt(); var state = view(attempt.id());
        var beforeReceipts = count("attempt_command_receipt"); var beforeTrace = count("attempt_trace_event");
        assertThatThrownBy(() -> responses.accept(openCommand(attempt, "invalid-open", json.readTree(raw))))
                .isInstanceOf(ResponseAcceptanceException.class);
        assertThat(count("attempt_accepted_response")).isZero();
        assertThat(count("attempt_command_receipt")).isEqualTo(beforeReceipts);
        assertThat(count("attempt_trace_event")).isEqualTo(beforeTrace);
        assertThat(view(attempt.id())).isEqualTo(state);
        assertThat(responses.accept(openCommand(attempt, "invalid-open", json.createObjectNode().put("answer", "Paris"))).replayed()).isFalse();
    }

    @Test void openReachedAcceptanceWriteRollsBackThenExactReplaySurvivesServiceRecreation() {
        var attempt = openAttempt(); var command = openCommand(attempt, "durable-open", json.createObjectNode().put("answer", " Paris "));
        var receipts = count("attempt_command_receipt"); var trace = count("attempt_trace_event");
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.startsWith("INSERT INTO attempt_accepted_response") && reached.compareAndSet(false, true))
                throw new SQLException("private-open-write-failure", "08006");
        };
        assertThatThrownBy(() -> responses.accept(command)).isInstanceOf(ResponseAcceptanceException.class);
        assertThat(reached).isTrue(); observer().reset();
        assertThat(count("attempt_accepted_response")).isZero();
        assertThat(count("attempt_command_receipt")).isEqualTo(receipts);
        assertThat(count("attempt_trace_event")).isEqualTo(trace);
        assertThat(view(attempt.id()).stateVersion()).isEqualTo(1);
        var accepted = responses.accept(command);
        var recreated = new ResponseAcceptanceServiceImpl(context.getBean(AuthenticatedSubjectResolver.class), context.getBean(AttemptAccessService.class),
                context.getBean(AttemptReadFactsService.class), context.getBean(AttemptLifecycleService.class), context.getBean(AcceptedResponseRepository.class),
                context.getBean(CommandReceiptService.class), context.getBean(ExecutionTraceService.class), context.getBean(Clock.class), metrics, manager);
        var replay = recreated.accept(command);
        assertThat(replay.replayed()).isTrue(); assertThat(replay.acceptedResponseId()).isEqualTo(accepted.acceptedResponseId());
        assertThat(count("attempt_accepted_response")).isEqualTo(1);
        assertThatThrownBy(() -> recreated.accept(openCommand(attempt, "durable-open", json.createObjectNode().put("answer", "Rome"))))
                .isInstanceOf(ResponseAcceptanceException.class);
        var other = user("open-other-" + UUID.randomUUID().toString().substring(0, 8), true);
        grant(other, "ATTEMPT_READ", "ATTEMPT_CREATE");
        authenticate(sql.queryForObject("SELECT username FROM users WHERE user_id=UUID_TO_BIN(?)", String.class, other.toString()));
        assertThatThrownBy(() -> recreated.accept(command)).isInstanceOf(ResponseAcceptanceException.class);
        authenticate(username); assertThat(recreated.accept(command).replayed()).isTrue();
    }

    @Test void openAcceptanceJoinsOuterRcAndRollsBackWithItsCaller() {
        var attempt = openAttempt(); var receipts = count("attempt_command_receipt");
        var outer = new TransactionTemplate(manager); outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        outer.executeWithoutResult(status -> {
            assertThat(responses.accept(openCommand(attempt, "outer-open", json.createObjectNode().put("answer", "Paris"))).replayed()).isFalse();
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_accepted_response", Integer.class)).isEqualTo(1);
            assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("READ-COMMITTED");
            status.setRollbackOnly();
        });
        assertThat(count("attempt_accepted_response")).isZero();
        assertThat(count("attempt_command_receipt")).isEqualTo(receipts);
        assertThat(view(attempt.id()).stateVersion()).isEqualTo(1);
    }

    @Test void openAnswerCannotBorrowAnotherAttemptsFormItemAndValidOwnersStillSucceed() {
        var own = openAttempt(); var foreign = openAttempt();
        var payload = json.createObjectNode().put("answer", "Paris");
        var before = count("attempt_command_receipt");
        assertThatThrownBy(() -> responses.accept(new ResponseAcceptanceService.Command(own.id(), foreign.item().id(), 1,
                CommandReceipt.Key.from("foreign-open-item"), QuestionType.OPEN, payload))).isInstanceOf(ResponseAcceptanceException.class);
        assertThat(count("attempt_accepted_response")).isZero(); assertThat(count("attempt_command_receipt")).isEqualTo(before);
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> responses.accept(openCommand(own, "own-open", payload))).isInstanceOf(ResponseAcceptanceException.class);
        authenticate(username);
        assertThat(responses.accept(openCommand(own, "own-open", payload)).replayed()).isFalse();
        assertThat(responses.accept(openCommand(foreign, "other-own-open", payload)).replayed()).isFalse();
        assertThat(count("attempt_accepted_response")).isEqualTo(2);
    }

    @Test void mixedOpenBatchRejectsAllItemsThenAcceptsReplaysAndGradesTheRealWritesOnce() {
        var revision = publishNewQuiz(List.of(QuestionType.TRUE_FALSE, QuestionType.OPEN));
        binding.bind(quizId, revision);
        var start = starts.start(command(revision, AnswerOrder.AUTHORED, "open-batch-start"));
        var items = delivery.read(start.attemptId()).form().items();
        var key = CommandReceipt.Key.from("open-batch");
        var truth = new ResponseBatchAcceptanceService.BatchItem(items.get(0).id(), QuestionType.TRUE_FALSE, json.createObjectNode().put("answer", true));
        var invalid = new ResponseBatchAcceptanceService.BatchItem(items.get(1).id(), QuestionType.OPEN, json.createObjectNode().putNull("answer"));
        var receipts = count("attempt_command_receipt");
        assertThatThrownBy(() -> batches.acceptBatch(new ResponseBatchAcceptanceService.BatchCommand(start.attemptId(), 1, key, List.of(truth, invalid))))
                .isInstanceOf(uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseBatchException.class);
        assertThat(count("attempt_accepted_response")).isZero(); assertThat(count("attempt_command_receipt")).isEqualTo(receipts);
        var text = new ResponseBatchAcceptanceService.BatchItem(items.get(1).id(), QuestionType.OPEN, json.createObjectNode().put("answer", " Paris "));
        var command = new ResponseBatchAcceptanceService.BatchCommand(start.attemptId(), 1, key, List.of(truth, text));
        var accepted = batches.acceptBatch(command); assertThat(accepted.responses()).hasSize(2);
        assertThat(batches.acceptBatch(command).responses()).isEqualTo(accepted.responses());
        assertThat(batches.acceptBatch(command).replayed()).isTrue(); assertThat(count("attempt_accepted_response")).isEqualTo(2);
        var submitted = submissions.submit(new AttemptSubmissionService.Command(start.attemptId(), accepted.stateVersion(), true, CommandReceipt.Key.from("open-batch-submit")));
        assertThat(results.finalizeSubmission(submitted.submissionId()).score().earned()).isEqualTo(2);
        releases.release(submitted.submissionId());
        assertThat(view(start.attemptId()).result().items().get(1).submittedAnswer()).isEqualTo(new ParticipantResultView.TextAnswer(" Paris "));
    }

    @Test void openReleasedViewsHaveBoundedQueriesAcrossThreeParentsAndDifferentItemCounts() throws Exception {
        var totals = new ArrayList<Integer>();
        for (int size : List.of(1, 20)) {
            var fixtures = new ArrayList<Fixture>();
            for (int parent = 0; parent < 3; parent++) {
                var f = fixture(Collections.nCopies(size, QuestionType.OPEN), size, size);
                results.finalizeSubmission(f.submission()); releases.release(f.submission()); fixtures.add(f);
            }
            observer().selects.clear();
            for (var f : fixtures) {
                var rendered = json.readTree(json.writeValueAsString(view(f.attempt())));
                assertThat(rendered.path("result").path("items")).hasSize(size);
                assertThat(rendered.path("result").path("totalScore").path("earned").intValue()).isEqualTo(size);
            }
            totals.add(observer().selects.size());
        }
        assertThat(totals.get(0)).isPositive().isLessThan(150); assertThat(totals.get(1)).isEqualTo(totals.get(0));
        System.out.println("OPEN released result SQL for 3 parents with 1/20 items: " + totals);
    }

    @Test void unansweredAndAbsentExplanationAreNotFabricatedIncorrectResponses() {
        authoredExplanation = null;
        var fixture = fixture(3, 2, 1);
        results.finalizeSubmission(fixture.submission()); releases.release(fixture.submission());
        var result = view(fixture.attempt()).result();
        assertThat(result.totalScore()).isEqualTo(new ParticipantResultView.Score(1, 3, 3333));
        assertThat(result.items().get(0).correctness()).isTrue();
        assertThat(result.items().get(1).correctness()).isFalse();
        var unanswered = result.items().get(2);
        assertThat(unanswered.responseState()).isEqualTo(ParticipantResultView.ResponseState.UNANSWERED);
        assertThat(unanswered.submittedAnswer()).isNull(); assertThat(unanswered.correctness()).isNull();
        assertThat(unanswered.score()).isZero(); assertThat(unanswered.correctAnswer()).isNotNull();
        assertThat(result.items()).allSatisfy(item -> assertThat(item.explanation()).isNull());
    }

    @Test void actualHttpRoutesIgnoreEscalatingFlagsAndOnlyNarrowReviewFields() throws Exception {
        var fixture = fixture(FAMILIES, 5, 5);
        results.finalizeSubmission(fixture.submission());
        var mvc = mvc(); var principal = SecurityContextHolder.getContext().getAuthentication();
        mvc.perform(get("/api/v2/attempts/{id}", fixture.attempt()).principal(principal)
                        .param("includeCorrectAnswers", "true").param("includeCorrectness", "true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result").doesNotExist()).andExpect(jsonPath("$.items").doesNotExist());
        releases.release(fixture.submission());
        String plain = mvc.perform(get("/api/v2/attempts/{id}", fixture.attempt()).principal(principal))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsString();
        String flags = mvc.perform(get("/api/v2/attempts/{id}", fixture.attempt()).principal(principal)
                        .param("includeCorrectAnswer", "true").param("includeExplanation", "true").param("passed", "true")
                        .param("userId", UUID.randomUUID().toString()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(flags).isEqualTo(plain);
        mvc.perform(get("/api/v2/attempts/{id}/review", fixture.attempt()).principal(principal))
                .andExpect(status().isOk()).andExpect(jsonPath("$.representation").value("POLICY_DRIVEN"))
                .andExpect(jsonPath("$.result.items[0].correctAnswer.kind").value("OPTIONS"));
        mvc.perform(get("/api/v2/attempts/{id}/review", fixture.attempt()).principal(principal)
                        .param("includeUserAnswers", "false").param("includeCorrectAnswers", "false").param("includeQuestionContext", "false"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").doesNotExist())
                .andExpect(jsonPath("$.result.items[0].submittedAnswer").doesNotExist())
                .andExpect(jsonPath("$.result.items[0].correctAnswer").doesNotExist())
                .andExpect(jsonPath("$.result.items[0].explanation").doesNotExist())
                .andExpect(jsonPath("$.result.items[0].responseState").doesNotExist())
                .andExpect(jsonPath("$.result.totalScore.earned").value(5));
        mvc.perform(get("/api/v2/attempts/{id}/answer-key", fixture.attempt()).principal(principal))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.items[0].submittedAnswer").doesNotExist())
                .andExpect(jsonPath("$.result.items[0].correctAnswer").exists());
        verifyNoInteractions(legacy);
    }

    @Test void currentAuthorizationIsRequiredBeforeEveryReleasedRead() throws Exception {
        var fixture = fixture(2, 2, 2); results.finalizeSubmission(fixture.submission()); releases.release(fixture.submission());
        var mvc = mvc();
        mvc.perform(get("/api/v2/attempts/{id}", fixture.attempt()).principal(SecurityContextHolder.getContext().getAuthentication()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.totalScore.earned").value(2));
        var foreign = "acceptance-other-" + UUID.randomUUID().toString().substring(0, 8);
        var id = user(foreign, true); grant(id, "ATTEMPT_READ", "ATTEMPT_CREATE");
        authenticate(foreign);
        for (String suffix : List.of("", "/review", "/answer-key"))
            mvc.perform(get("/api/v2/attempts/" + fixture.attempt() + suffix).principal(SecurityContextHolder.getContext().getAuthentication()))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.status").value(404));
        SecurityContextHolder.clearContext();
        mvc.perform(get("/api/v2/attempts/{id}", fixture.attempt())).andExpect(status().isUnauthorized());
        authenticate(username);
        tx.executeWithoutResult(s -> sql.update("DELETE rp FROM role_permissions rp JOIN roles r ON r.role_id=rp.role_id "
                + "JOIN user_roles ur ON ur.role_id=r.role_id JOIN permissions p ON p.permission_id=rp.permission_id "
                + "WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name='ATTEMPT_READ'", ownerId.toString()));
        mvc.perform(get("/api/v2/attempts/{id}", fixture.attempt()).principal(SecurityContextHolder.getContext().getAuthentication()))
                .andExpect(status().isNotFound());
        assertThat(count("attempt_result_release")).isEqualTo(1); verifyNoInteractions(legacy);
    }

    @Test void concurrentReleaseCommandsBothSucceedAndConvergeOnOneDurableReceipt() throws Exception {
        var fixture = fixture(3, 3, 2); results.finalizeSubmission(fixture.submission());
        var ready = new CyclicBarrier(2); var seen = ConcurrentHashMap.<Integer>newKeySet();
        observer().beforeSql = (statement, connection) -> {
            if (statement.contains("FROM attempt_finalization_intent i JOIN") && seen.add(connection)) {
                try { ready.await(10, TimeUnit.SECONDS); }
                catch (Exception failure) { throw new AssertionError(failure); }
            }
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> releases.release(fixture.submission()));
            var second = pool.submit(() -> restarted().release(fixture.submission()));
            var a = first.get(20, TimeUnit.SECONDS); var b = second.get(20, TimeUnit.SECONDS);
            assertThat(a.release()).isEqualTo(b.release()); assertThat(a.replayed()).isNotEqualTo(b.replayed());
        } finally { observer().reset(); pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
        assertThat(count("attempt_result_release")).isEqualTo(1); assertThat(releaseEvents()).isEqualTo(1);
    }

    @Test void differentSubmissionsBothReleaseAfterConcurrentMissingPublicationReads() throws Exception {
        var first = fixture(2, 2, 2); var firstUser = username; var firstOwner = ownerId; var firstQuiz = quizId;
        var firstResult = results.finalizeSubmission(first.submission());
        username = "acceptance-" + UUID.randomUUID().toString().substring(0, 12);
        ownerId = user(username, true); grant(ownerId, "ATTEMPT_READ", "ATTEMPT_CREATE"); authenticate(username);
        var second = fixture(3, 3, 2); var secondUser = username;
        var secondResult = results.finalizeSubmission(second.submission());
        assertThat(ownerId).isNotEqualTo(firstOwner); assertThat(quizId).isNotEqualTo(firstQuiz);
        assertThat(first.submission()).isNotEqualTo(second.submission());
        assertThat(firstResult.quizRevisionId()).isNotEqualTo(secondResult.quizRevisionId());
        assertThat(count("attempt_result_release")).isZero();
        SecurityContextHolder.clearContext();

        var missingReads = new CyclicBarrier(2); var seen = ConcurrentHashMap.<Integer>newKeySet();
        var failures = new CopyOnWriteArrayList<ResultReleaseException>();
        observer().afterSql = (statement, connection) -> {
            // Both real locking reads finish on the empty unique-index range before either insert.
            if (statement.contains("FROM attempt_result_release r") && seen.add(connection)) {
                try { missingReads.await(10, TimeUnit.SECONDS); }
                catch (Exception failure) { throw new AssertionError(failure); }
            }
        };
        var pool = Executors.newFixedThreadPool(2);
        java.util.function.Function<UUID, ImmediateResultReleaseService.Acknowledgement> publish = id -> {
            try { return releases.release(id); }
            catch (ResultReleaseException failure) { failures.add(failure); return null; }
        };
        List<ImmediateResultReleaseService.Acknowledgement> acknowledgements;
        try {
            var a = pool.submit(() -> publish.apply(first.submission()));
            var b = pool.submit(() -> publish.apply(second.submission()));
            var firstAck = a.get(20, TimeUnit.SECONDS); var secondAck = b.get(20, TimeUnit.SECONDS);
            assertThat(seen).hasSize(2);
            assertThat(failures).as("Independent releases must both commit; SQL errors: %s", observer().sqlErrorCodes).isEmpty();
            acknowledgements = List.of(firstAck, secondAck);
            assertThat(acknowledgements).allSatisfy(ack -> assertThat(ack.replayed()).isFalse());
            assertThat(firstAck.release().id()).isNotEqualTo(secondAck.release().id());
            assertThat(observer().sqlErrorCodes).doesNotContain(1213);
        } finally { observer().reset(); pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }

        for (int i = 0; i < 2; i++) {
            var fixture = List.of(first, second).get(i); var result = List.of(firstResult, secondResult).get(i);
            var expected = acknowledgements.get(i).release();
            assertThat(restarted().release(fixture.submission()).release()).isEqualTo(expected);
            assertThat(releases.release(fixture.submission()).replayed()).isTrue();
            assertThat(results.finalizeSubmission(fixture.submission())).isEqualTo(result);
            long publications = tx.execute(s -> sql.queryForObject("SELECT COUNT(*) FROM attempt_result_release WHERE result_id=UUID_TO_BIN(?)",
                    Long.class, result.id().toString()));
            long events = tx.execute(s -> sql.queryForObject("SELECT COUNT(*) FROM attempt_trace_event WHERE event_type='RESULT_RELEASED' AND command_id=UUID_TO_BIN(?)",
                    Long.class, result.id().toString()));
            assertThat(publications).isEqualTo(1L); assertThat(events).isEqualTo(1L);
            authenticate(List.of(firstUser, secondUser).get(i));
            assertThat(view(fixture.attempt()).result().totalScore().earned()).isEqualTo(2);
        }
        assertThat(count("attempt_result_release")).isEqualTo(2); assertThat(releaseEvents()).isEqualTo(2);
    }

    @Test void releaseIsolationIsLocalAndCommitSurvivesSuspendedRepeatableReadCallerRollback() {
        var fixture = fixture(2, 2, 2); results.finalizeSubmission(fixture.submission());
        String serverIsolation = tx.execute(s -> sql.queryForObject("SELECT @@global.transaction_isolation", String.class));
        var observed = new ArrayList<String>();
        observer().afterSql = (statement, connection) -> {
            // Observe the release lookup, not the notification INSERT ... SELECT from that row.
            if (statement.stripLeading().startsWith("SELECT") && statement.contains("FROM attempt_result_release r"))
                observed.add(sql.queryForObject("SELECT @@transaction_isolation", String.class));
        };
        var caller = new TransactionTemplate(manager);
        caller.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        try {
            caller.executeWithoutResult(status -> {
                assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_result_release", Long.class)).isZero();
                assertThat(releases.release(fixture.submission()).replayed()).isFalse();
                assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
                // The nonlocking outer snapshot remains old; v2 reads reject that caller before work.
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_result_release", Long.class)).isZero();
                assertThatThrownBy(() -> view(fixture.attempt())).isInstanceOf(
                        uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException.class);
                assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
                status.setRollbackOnly();
            });
        } finally { observer().reset(); }
        assertThat(observed).containsExactly("READ-COMMITTED");
        assertThat(view(fixture.attempt()).result().totalScore().earned()).isEqualTo(2);
        String remainingServerIsolation = tx.execute(s -> sql.queryForObject("SELECT @@global.transaction_isolation", String.class));
        assertThat(remainingServerIsolation).isEqualTo(serverIsolation);
        assertThat(count("attempt_result_release")).isEqualTo(1); assertThat(releaseEvents()).isEqualTo(1);
    }

    @ParameterizedTest @ValueSource(strings = {"trace", "release", "commit"})
    void reachedWriteFailuresRollbackPublicationAndEvidenceThenRetrySucceeds(String checkpoint) {
        var fixture = fixture(3, 3, 2); var result = results.finalizeSubmission(fixture.submission());
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            boolean selected = checkpoint.equals("trace") ? statement.startsWith("INSERT INTO attempt_trace_event")
                    : statement.startsWith("INSERT INTO attempt_result_release");
            if (selected && reached.compareAndSet(false, true)) {
                if (checkpoint.equals("commit")) observer().failBeforeCommit.set(true);
                else throw new SQLException("private-release-marker", "08006");
            }
        };
        reject(fixture.submission(), ResultReleaseException.Reason.UNAVAILABLE);
        assertThat(reached).isTrue(); observer().reset();
        assertThat(count("attempt_result_release")).isZero(); assertThat(releaseEvents()).isZero();
        assertThat(view(fixture.attempt()).result()).isNull();
        assertThat(results.finalizeSubmission(fixture.submission())).isEqualTo(result);
        assertThat(restarted().release(fixture.submission()).replayed()).isFalse();
        assertThat(count("attempt_result_release")).isEqualTo(1); assertThat(releaseEvents()).isEqualTo(1);
    }

    @Test void lostCommitAcknowledgementReconcilesTheSameReleaseAfterServiceRecreation() {
        var fixture = fixture(3, 3, 2); results.finalizeSubmission(fixture.submission());
        observer().afterSql = (statement, connection) -> {
            if (statement.startsWith("INSERT INTO attempt_result_release")) observer().failAfterCommit.set(true);
        };
        reject(fixture.submission(), ResultReleaseException.Reason.UNAVAILABLE);
        observer().reset();
        assertThat(count("attempt_result_release")).isEqualTo(1); assertThat(releaseEvents()).isEqualTo(1);
        var read = view(fixture.attempt());
        assertThat(restarted().release(fixture.submission()).replayed()).isTrue();
        assertThat(view(fixture.attempt())).isEqualTo(read); assertThat(releaseEvents()).isEqualTo(1);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void concurrentReaderCannotSeeAnUncommittedReleaseAndObservesItsActualOutcome(boolean commit) throws Exception {
        var fixture = fixture(2, 2, 2); results.finalizeSubmission(fixture.submission());
        var written = new CountDownLatch(1); var finish = new CountDownLatch(1); var reading = new CountDownLatch(1);
        observer().afterSql = (statement, connection) -> {
            if (statement.startsWith("INSERT INTO attempt_result_release")) {
                written.countDown(); await(finish);
                if (!commit) throw new SQLException("private-release-marker", "08006");
            }
        };
        observer().beforeSql = (statement, connection) -> {
            if (written.getCount() == 0 && statement.contains("attempt_participant_subject")) reading.countDown();
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var writing = pool.submit(() -> {
                try { return releases.release(fixture.submission()); }
                catch (ResultReleaseException failure) {
                    assertThat(commit).isFalse(); assertThat(failure.reason()).isEqualTo(ResultReleaseException.Reason.UNAVAILABLE); return null;
                }
            });
            assertThat(written.await(10, TimeUnit.SECONDS)).isTrue();
            var reader = pool.submit(() -> {
                authenticate(username);
                try { return view(fixture.attempt()); }
                finally { SecurityContextHolder.clearContext(); }
            });
            assertThat(reading.await(10, TimeUnit.SECONDS)).isTrue(); assertThat(reader.isDone()).isFalse();
            finish.countDown();
            var acknowledged = writing.get(20, TimeUnit.SECONDS); var rendered = reader.get(20, TimeUnit.SECONDS);
            assertThat(acknowledged != null).isEqualTo(commit); assertThat(rendered.result() != null).isEqualTo(commit);
        } finally {
            finish.countDown(); observer().reset(); pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(count("attempt_result_release")).isEqualTo(commit ? 1 : 0); assertThat(releaseEvents()).isEqualTo(commit ? 1 : 0);
    }

    @ParameterizedTest @CsvSource({"release,0,UNAVAILABLE", "release,1213,RETRYABLE", "release,1205,BUSY",
            "read,0,UNAVAILABLE", "read,1213,UNAVAILABLE", "read,1205,BUSY",
            "access,0,UNAVAILABLE", "access,1213,UNAVAILABLE", "access,1205,BUSY"})
    void databaseFailuresAreSanitizedBeforeTransactionalDebugLogging(String operation, int sqlCode, String reason) {
        var fixture = fixture(2, 2, 2); results.finalizeSubmission(fixture.submission());
        if (operation.equals("read")) releases.release(fixture.submission());
        var logger = (Logger) LoggerFactory.getLogger(org.springframework.transaction.support.TransactionTemplate.class);
        var previous = logger.getLevel(); var captured = new ListAppender<ILoggingEvent>(); captured.start();
        logger.setLevel(Level.DEBUG); logger.addAppender(captured); var reached = new AtomicBoolean(); var accessReads = new AtomicInteger();
        observer().beforeSql = (statement, connection) -> {
            boolean selected = operation.equals("access") ? statement.contains("FROM attempt_lifecycle_state l") && accessReads.incrementAndGet() == 2
                    : statement.contains(operation.equals("release") ? "INSERT INTO attempt_result_release" : "FROM attempt_result_release");
            if (selected
                    && reached.compareAndSet(false, true)) throw new SQLException("private-release-marker", "40001", sqlCode);
        };
        try {
            if (operation.equals("release")) reject(fixture.submission(), ResultReleaseException.Reason.valueOf(reason));
            else assertThatThrownBy(() -> view(fixture.attempt())).isInstanceOfSatisfying(
                    uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.class,
                    e -> assertThat(e.reason().name()).isEqualTo(reason)).hasNoCause();
            assertThat(reached).isTrue();
            assertThat(captured.list.stream().map(e -> e.getFormattedMessage() + " " + ThrowableProxyUtil.asString(e.getThrowableProxy())))
                    .noneMatch(text -> text.contains("private-release-marker"));
        } finally { observer().reset(); logger.detachAppender(captured); logger.setLevel(previous); captured.stop(); }
        assertThat(releases.release(fixture.submission()).replayed()).isEqualTo(operation.equals("read"));
    }

    @Test void missingResultAndForeignSubmissionNeverCreateARelease() {
        var fixture = fixture(2, 2, 2);
        reject(fixture.submission(), ResultReleaseException.Reason.NOT_READY);
        reject(UUID.randomUUID(), ResultReleaseException.Reason.NOT_FOUND);
        reject(null, ResultReleaseException.Reason.INVALID_INPUT);
        assertThat(count("attempt_result_release")).isZero(); assertThat(releaseEvents()).isZero();
        results.finalizeSubmission(fixture.submission()); assertThat(releases.release(fixture.submission()).replayed()).isFalse();
    }

    @Test void mismatchedCommittedReleaseEventFailsClosedWithoutLegacyFallback() {
        var fixture = fixture(2, 2, 2); results.finalizeSubmission(fixture.submission()); releases.release(fixture.submission());
        tx.executeWithoutResult(s -> sql.update("UPDATE attempt_trace_event SET command_id=UUID_TO_BIN(?) WHERE event_type='RESULT_RELEASED'", UUID.randomUUID().toString()));
        assertThatThrownBy(() -> view(fixture.attempt())).isInstanceOfSatisfying(
                uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.class,
                e -> assertThat(e.reason()).isEqualTo(uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.Reason.CORRUPT));
        reject(fixture.submission(), ResultReleaseException.Reason.CORRUPT);
        assertThat(count("attempt_result_release")).isEqualTo(1); verifyNoInteractions(legacy);
    }

    @Test void multipleReleasedParentsSerializeWithBoundedQueries() throws Exception {
        var totals = new ArrayList<Integer>();
        for (int size : List.of(1, 20)) {
            var fixtures = new ArrayList<Fixture>();
            for (int parent = 0; parent < 3; parent++) {
                var fixture = fixture(size, 1, 1); results.finalizeSubmission(fixture.submission()); releases.release(fixture.submission());
                fixtures.add(fixture);
            }
            observer().selects.clear();
            for (var fixture : fixtures) {
                var rendered = json.readTree(json.writeValueAsString(view(fixture.attempt())));
                assertThat(rendered.path("result").path("items")).hasSize(size);
            }
            totals.add(observer().selects.size());
        }
        assertThat(totals.get(1)).isEqualTo(totals.get(0)); assertThat(totals.get(0)).isLessThan(150);
        System.out.println("Released result SQL for 3 parents with 1/20 items: " + totals);
    }
    ResultNotificationEventReader eventReader() { return context.getBean(ResultNotificationEventReader.class); }
    ResultNotificationEventReader reconstructedEventReader() {
        var independent = new DataSourceTransactionManager(source);
        return new ResultNotificationEventReaderImpl(transactional(ResultNotificationEventRepository.class,
                new JdbcResultNotificationEventRepository(named()), independent), independent);
    }
    @EnableTransactionManagement static class EventReaderTransactions { }
    Optional<ResultNotificationEvent> eventFromRecreatedContext(UUID id) {
        try (var application = new AnnotationConfigApplicationContext()) {
            application.getBeanFactory().registerSingleton("dataSource", source);
            application.registerBean(PlatformTransactionManager.class, () -> new DataSourceTransactionManager(source));
            application.registerBean(org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate.class,
                    () -> new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(source));
            application.register(EventReaderTransactions.class, JdbcResultNotificationEventRepository.class, ResultNotificationEventReaderImpl.class);
            application.refresh();
            assertThat(AopUtils.isAopProxy(application.getBean(ResultNotificationEventRepository.class))).isTrue();
            return application.getBean(ResultNotificationEventReader.class).find(id);
        }
    }
    long notificationEvents() { return count("attempt_result_notification_event"); }

    @ParameterizedTest @EnumSource(ReleaseConfiguration.Trigger.class)
    void noticesRealReleaseSurvivesConsumerRollbackAndRestart(ReleaseConfiguration.Trigger trigger) {
        var fixture = fixture(3, 3, 2);
        var manual = trigger == ReleaseConfiguration.Trigger.MANUAL ? bindManualFixture(fixture, manualRule(), true) : null;
        var result = manual == null ? results.finalizeSubmission(fixture.submission()) : manual.result();
        java.util.function.Supplier<ResultRelease> releaseCommand = switch (trigger) {
            case IMMEDIATE -> () -> releases.release(fixture.submission()).release();
            case MANUAL -> {
                grantManual(ownerId, manual.assignment(), manual.organization());
                var command = manual.command();
                yield () -> manualCommand(manual).release(command).release();
            }
            case SCHEDULED -> {
                var configuration = publishRule(result, 0, rule(due));
                worker().register(fixture.submission(), result.id(), configuration.id());
                time.set(due);
                yield () -> reconstructedWorker().execute(fixture.submission()).release();
            }
        };
        var release = releaseCommand.get();
        fixtureClock.now = release.releasedAt().plusSeconds(1);
        var service = context.getBean(ResultNoticeService.class);

        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO result_notice (")) {
                reached.set(true);
                throw new SQLException("test failure after notice insert", "08006");
            }
        };
        try {
            assertThatThrownBy(() -> service.consume(release.id())).isInstanceOf(ResultEventException.class);
        } finally { observer().reset(); }
        assertThat(reached).isTrue();
        assertThat(count("result_notice")).isZero();
        assertThat(count("result_notice_receipt")).isZero();
        assertThat(notificationEvents()).isOne();

        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO result_notice_receipt")) observer().failAfterCommit.set(true);
        };
        try {
            assertThatThrownBy(() -> service.consume(release.id())).isInstanceOf(ResultEventException.class);
        } finally { observer().reset(); }
        assertThat(count("result_notice")).isOne();
        assertThat(count("result_notice_receipt")).isOne();
        var read = service.markRead(release.id()).orElseThrow();
        assertThat(read.attemptId()).isEqualTo(fixture.attempt());
        assertThat(read.targetId()).isEqualTo(result.id());
        assertThat(read.readAt()).isNotNull();

        var restarted = new ResultNoticeServiceImpl(reconstructedEventReader(), new JdbcResultNoticeRepository(named()),
                context.getBean(uk.gegc.quizmaker.features.attempt.domain.repository.AttemptAccessRepository.class),
                context.getBean(uk.gegc.quizmaker.features.quiz.application.QuizPracticeSourceService.class),
                context.getBean(AppPermissionEvaluator.class), context.getBean(Clock.class), manager,
                Optional.empty(), context.getBean(ResultNoticeIntake.class), context.getBean(ResultNotificationMetrics.class),
                context.getBean(ResultNoticeRetentionGuard.class));
        assertThat(restarted.consume(release.id())).isEqualTo(ResultNoticeService.Receipt.ALREADY_PROCESSED);
        assertThat(restarted.read(release.id())).contains(read);
        var other = "acceptance-" + UUID.randomUUID().toString().substring(0, 12);
        user(other, true);
        authenticate(other);
        assertThat(restarted.markRead(release.id())).isEmpty();
        authenticate(username);
        assertThat(restarted.read(release.id())).contains(read);
        assertThat(count("result_notice")).isOne();
        assertThat(count("result_notice_mail")).isZero();
        assertThat(releaseCommand.get()).isEqualTo(release);
    }

    @ParameterizedTest @EnumSource(value = ReleaseConfiguration.Trigger.class, names = {"MANUAL", "SCHEDULED"})
    void noticesRequireTheSameReleaseTraceAsTheResultBeforeAndAfterDelivery(ReleaseConfiguration.Trigger trigger) {
        UUID attemptId;
        ResultRelease release;
        if (trigger == ReleaseConfiguration.Trigger.MANUAL) {
            var manual = manualFixture(manualRule(), true);
            grantManual(ownerId, manual.assignment(), manual.organization());
            attemptId = manual.attempt().attempt();
            release = manualCommand(manual).release(manual.command()).release();
        } else {
            var scheduled = scheduled(1);
            time.set(due);
            attemptId = scheduled.attempt().attempt();
            release = worker().execute(scheduled.attempt().submission()).release();
        }
        var notices = context.getBean(ResultNoticeService.class);
        var expectedReference = release.manual() ? release.id() : release.resultId();
        replaceReleaseTraceCommand(release.id(), UUID.randomUUID());
        assertThatThrownBy(() -> view(attemptId)).isInstanceOfSatisfying(
                uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.class,
                failure -> assertThat(failure.reason()).isEqualTo(
                        uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.Reason.CORRUPT));
        assertThatThrownBy(() -> notices.consume(release.id())).isInstanceOfSatisfying(ResultEventException.class,
                failure -> assertThat(failure.reason()).isEqualTo(ResultEventException.Reason.CORRUPT));
        assertThat(count("result_notice")).isZero();
        assertThat(count("result_notice_receipt")).isZero();

        replaceReleaseTraceCommand(release.id(), expectedReference);
        assertThat(view(attemptId).result()).isNotNull();
        assertThat(notices.consume(release.id())).isEqualTo(ResultNoticeService.Receipt.CREATED);
        var notice = notices.read(release.id()).orElseThrow();
        assertThat(notice.targetId()).isEqualTo(release.resultId());
        assertThat(notice.readAt()).isNull();

        replaceReleaseTraceCommand(release.id(), UUID.randomUUID());
        assertThatThrownBy(() -> notices.read(release.id())).isInstanceOfSatisfying(ResultEventException.class,
                failure -> assertThat(failure.reason()).isEqualTo(ResultEventException.Reason.CORRUPT));
        assertThatThrownBy(() -> notices.markRead(release.id())).isInstanceOfSatisfying(ResultEventException.class,
                failure -> assertThat(failure.reason()).isEqualTo(ResultEventException.Reason.CORRUPT));
        replaceReleaseTraceCommand(release.id(), expectedReference);
        assertThat(notices.read(release.id())).contains(notice);
        assertThat(count("result_notice_receipt")).isOne();
    }

    private void replaceReleaseTraceCommand(UUID release, UUID command) {
        assertThat(rc(() -> sql.update("UPDATE attempt_trace_event SET command_id=UUID_TO_BIN(?) WHERE event_id=UUID_TO_BIN(?)",
                command.toString(), release.toString()))).isOne();
    }

    @Test void noticesCorruptLookaheadAndPageItemDoNotBlockHealthyScheduledNotices() {
        var written = metrics.counter("quizmaker.result.notification.written", "mode", "scheduled");
        var invalid = metrics.counter("quizmaker.result.notification.consume", "mode", "scheduled", "outcome", "invalid_evidence");
        var created = metrics.counter("quizmaker.result.notification.consume", "mode", "scheduled", "outcome", "created");
        var lag = metrics.timer("quizmaker.result.notification.consumption.lag", "mode", "scheduled");
        var pending = metrics.get("quizmaker.result.notification.pending").tag("mode", "scheduled").gauge();
        double writtenBefore = written.count(), invalidBefore = invalid.count(), createdBefore = created.count();
        long lagBefore = lag.count();
        double lagSecondsBefore = lag.totalTime(TimeUnit.SECONDS);
        var work = List.of(scheduled(1), scheduled(1), scheduled(1));
        time.set(due);
        for (var item : work) {
            assertThat(worker().execute(item.attempt().submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
        }
        assertThat(written.count() - writtenBefore).isEqualTo(3);
        var ordered = eventReader().scan(null, 3).events();
        var first = ordered.get(0).id();
        var damaged = ordered.get(1).id();
        var last = ordered.get(2).id();
        assertThat(rc(() -> sql.update("UPDATE attempt_result_notification_event SET category_mask=0 WHERE id=UUID_TO_BIN(?)",
                damaged.toString()))).isOne();
        fixtureClock.now = due.plusSeconds(30);
        var notices = context.getBean(ResultNoticeService.class);
        rc(() -> {
            observer().selects.clear();
            assertThatThrownBy(() -> notices.consumePage(null, 1)).isInstanceOfSatisfying(ResultEventException.class,
                    failure -> assertThat(failure.reason()).isEqualTo(ResultEventException.Reason.INVALID_INPUT));
            assertThat(observer().selects).isEmpty();
            return null;
        });

        var retained = notices.consumePage(null, 1);
        assertThat(retained.receipts()).containsExactly(ResultNoticeService.Receipt.CREATED);
        assertThat(retained.nextCursor()).isEqualTo(first);
        assertThat(pending.value()).isEqualTo(2);
        var next = notices.consumePage(retained.nextCursor(), 2);
        assertThat(next.receipts()).containsExactly(ResultNoticeService.Receipt.INVALID_EVIDENCE, ResultNoticeService.Receipt.CREATED);
        assertThat(next.nextCursor()).isNull();
        assertThat(notices.read(first)).isPresent();
        assertThat(notices.read(last)).isPresent();
        assertThat(notices.read(damaged)).isEmpty();
        assertThatThrownBy(() -> eventReader().find(damaged)).isInstanceOfSatisfying(ResultEventException.class,
                failure -> assertThat(failure.reason()).isEqualTo(ResultEventException.Reason.CORRUPT));
        assertThat(count("result_notice_receipt")).isEqualTo(2);
        assertThat(invalid.count() - invalidBefore).isEqualTo(1);
        assertThat(created.count() - createdBefore).isEqualTo(2);
        assertThat(lag.count() - lagBefore).isEqualTo(2);
        assertThat(lag.totalTime(TimeUnit.SECONDS) - lagSecondsBefore).isEqualTo(60);

        assertThat(rc(() -> sql.update("UPDATE attempt_result_notification_event SET category_mask=3 WHERE id=UUID_TO_BIN(?)",
                damaged.toString()))).isOne();
        assertThat(notices.consumePage(null, 3).receipts()).containsExactly(ResultNoticeService.Receipt.ALREADY_PROCESSED,
                ResultNoticeService.Receipt.CREATED, ResultNoticeService.Receipt.ALREADY_PROCESSED);
        assertThat(count("result_notice_receipt")).isEqualTo(3);
        assertThat(pending.value()).isZero();
    }

    @Test void noticesPageContinuesAfterReachedNoticeWriteFailureAndRetriesOnTheNextPass() {
        var fixtures = List.of(scheduled(1), scheduled(1));
        time.set(due);
        for (var fixture : fixtures) {
            assertThat(worker().execute(fixture.attempt().submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
        }
        var events = eventReader().scan(null, 2).events();
        var first = events.get(0).id();
        var second = events.get(1).id();
        var notices = context.getBean(ResultNoticeService.class);
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO result_notice (") && reached.compareAndSet(false, true)) {
                throw new SQLException("private-notice-write", "08006");
            }
        };
        try {
            assertThat(notices.consumePage(null, 2).receipts())
                    .containsExactly(ResultNoticeService.Receipt.UNAVAILABLE, ResultNoticeService.Receipt.CREATED);
        } finally { observer().reset(); }
        assertThat(reached).isTrue();
        assertThat(notices.read(first)).isEmpty();
        assertThat(notices.read(second).orElseThrow().targetId()).isEqualTo(events.get(1).targetId());
        assertThat(count("result_notice_receipt")).isOne();
        assertThat(notificationEvents()).isEqualTo(2);
        assertThat(notices.consumePage(null, 2).receipts())
                .containsExactly(ResultNoticeService.Receipt.CREATED, ResultNoticeService.Receipt.ALREADY_PROCESSED);
        assertThat(notices.read(first).orElseThrow().targetId()).isEqualTo(events.get(0).targetId());
        assertThat(count("result_notice_receipt")).isEqualTo(2);
    }

    @Test void noticesOptOutCommittedAfterClaimPreventsProviderHandoff() throws Exception {
        var fixture = fixture(3, 3, 2);
        var work = new NoticeMailFixture(fixture.attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var event = work.score(1, 79, true);
        work.consumer.consume(event);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        var outcome = afterMailReservation(work, () -> {
            assertThat(work.store.find(event).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.CLAIMED);
            work.mail.setPreference(ResultNoticeMail.Channel.SCORE, false);
            assertThat(work.sent).isEmpty();
            assertThat(work.store.find(event).orElseThrow().suppressed()).isTrue();
        });
        assertThat(outcome).containsExactly(ResultNoticeMail.State.CANCELLED);
        assertThat(work.sent).isEmpty();
        assertThat(work.consumer.read(event)).isPresent();
        assertThat(sql.queryForList("SELECT outcome FROM result_notice_mail_attempt", String.class))
                .containsExactly("CANCELLED");
    }

    @Test void noticesReconciliationCannotStopAReservedFirstSend() throws Exception {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var event = work.score(1, 75, true);
        work.consumer.consume(event);
        work.outcome = ResultNoticeMail.Outcome.UNKNOWN;

        assertThat(afterMailReservation(work, () -> {
            assertThat(work.restartedMail().reconcile(event)).isEqualTo(ResultNoticeMail.State.CLAIMED);
            assertThat(work.reconciled).isEmpty();
            assertThat(work.sent).isEmpty();
        })).containsExactly(ResultNoticeMail.State.UNKNOWN);
        assertThat(work.sent).hasSize(1);
        assertThat(work.restartedMail().reconcile(event)).isEqualTo(ResultNoticeMail.State.UNKNOWN);
        assertThat(work.reconciled).hasSize(1);
        assertThat(work.mail.runDue(1)).isEmpty();
    }

    @Test void noticesRetryTheSameReservationAfterTransientPreHandoffReadFailure() {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var event = work.score(1, 75, true);
        work.consumer.consume(event);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        var reserved = new AtomicBoolean();
        var failed = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO result_notice_mail_attempt")) reserved.set(true);
        };
        observer().beforeSql = (statement, connection) -> {
            if (reserved.get() && statement.contains("SELECT score_enabled_at AS enabled")
                    && failed.compareAndSet(false, true)) throw new SQLException("fixture handoff read unavailable", "08006");
        };
        try {
            assertThat(work.mail.runDue(1)).isEmpty();
        } finally {
            observer().reset();
        }
        assertThat(failed).isTrue();
        assertThat(work.sent).isEmpty();
        var claim = work.store.find(event).orElseThrow();
        assertThat(claim.state()).isEqualTo(ResultNoticeMail.State.CLAIMED);
        assertThat(work.restartedMail().reconcile(event)).isEqualTo(ResultNoticeMail.State.CLAIMED);
        assertThat(work.reconciled).isEmpty();
        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.sent).hasSize(1);
        assertThat(sql.queryForList("SELECT BIN_TO_UUID(claim_id) FROM result_notice_mail_attempt", String.class))
                .containsExactly(claim.claimId().toString());
    }

    @Test void noticesUseTheCommittedScoreBeforeTheConsumerReceivesItsEvent() {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var first = work.score(1, 70, true);
        work.consumer.consume(first);
        work.forwardDays(1);
        var correction = work.score(2, 80, true);
        assertThat(work.consumer.read(correction)).isEmpty();
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;

        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.restartedMail().runDue(1)).isEmpty();
        assertThat(work.consumer.consume(correction)).isEqualTo(ResultNoticeService.Receipt.ALREADY_PROCESSED);
        assertThat(work.consumer.read(first)).isPresent();
        assertThat(work.consumer.read(correction)).isPresent();
        assertThat(work.sent).extracting(ResultNoticeMailGateway.Message::body)
                .satisfiesExactly(body -> assertThat(body).contains("80/100"));
        assertThat(work.store.find(first).orElseThrow().eventId()).isEqualTo(correction);
        assertThat(sql.queryForList("""
                SELECT BIN_TO_UUID(event_id) FROM result_notice_mail_attempt WHERE handoff_at IS NOT NULL
                """, String.class)).containsExactly(correction.toString());
    }

    @Test void noticesScoreSourceOutageLeavesTheReservationDueWithoutSendingTheOldVersion() {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var first = work.score(1, 70, true);
        work.consumer.consume(first);
        var correction = work.score(2, 80, true);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        var reached = new AtomicBoolean();
        observer().beforeSql = (statement, connection) -> {
            if (statement.contains("FROM result_notice_test_score_head")) {
                reached.set(true);
                throw new SQLException("fixture score source unavailable", "08006");
            }
        };
        try { assertThat(work.mail.runDue(1)).isEmpty(); }
        finally { observer().reset(); }
        assertThat(reached).isTrue();
        assertThat(work.store.find(first).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.CLAIMED);
        assertThat(work.sent).isEmpty();
        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.store.find(first).orElseThrow().eventId()).isEqualTo(correction);
        assertThat(work.sent).extracting(ResultNoticeMailGateway.Message::body)
                .satisfiesExactly(body -> assertThat(body).contains("80/100"));
    }

    @Test void noticesCorrectionConsolidatesAnUnsentRetryWithoutResettingItsDeadline() throws Exception {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var first = work.score(1, 70, true);
        work.consumer.consume(first);
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.PENDING);
        var scheduled = work.store.find(first).orElseThrow();
        work.forwardDays(1);
        var correction = new AtomicReference<UUID>();
        var deadline = work.clock.instant().plus(7, java.time.temporal.ChronoUnit.DAYS);

        assertThat(afterMailReservation(work, () -> {
            var reserved = work.store.find(first).orElseThrow();
            assertThat(reserved.state()).isEqualTo(ResultNoticeMail.State.CLAIMED);
            correction.set(work.score(2, 80, true));
            assertThat(work.consumer.consume(correction.get())).isEqualTo(ResultNoticeService.Receipt.CREATED);
            var consolidated = work.store.find(first).orElseThrow();
            assertThat(consolidated.eventId()).isEqualTo(correction.get());
            assertThat(consolidated.nextDue()).isEqualTo(scheduled.nextDue());
            assertThat(consolidated.retryUntil()).isEqualTo(deadline);
            work.forwardDays(3);
        })).containsExactly(ResultNoticeMail.State.PENDING);

        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.PENDING);
        assertThat(work.store.find(first).orElseThrow().retryUntil()).isEqualTo(deadline);
        assertThat(work.store.find(correction.get())).isEmpty();
        work.forwardDays(5);
        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.EXHAUSTED);
        assertThat(work.sent).extracting(ResultNoticeMailGateway.Message::body)
                .satisfiesExactly(oldScore -> assertThat(oldScore).contains("70/100"),
                        newScore -> assertThat(newScore).contains("80/100"));
        assertThat(work.consumer.read(first)).isPresent();
        assertThat(work.consumer.read(correction.get())).isPresent();
    }

    @ParameterizedTest
    @CsvSource({"immediate,8,true", "delayed,8,true", "reverse,8,true", "delayed,6,false"})
    void noticesReplayBothCorrectionsInOrderBeforeDecidingWhetherToSend(String intakeOrder, int delay, boolean expired) {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var first = work.score(1, 70, true);
        work.consumer.consume(first);
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.PENDING);

        work.forwardDays(6);
        var middle = work.score(2, 75, true);
        if (intakeOrder.equals("immediate")) work.consumer.consume(middle);
        work.forwardDays(6);
        var last = work.score(3, 80, true);
        if (!intakeOrder.equals("delayed")) work.consumer.consume(last);
        var deadline = work.clock.instant().plus(7, java.time.temporal.ChronoUnit.DAYS);

        work.forwardDays(delay);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        assertThat(work.restartedMail().runDue(8))
                .containsExactly(expired ? ResultNoticeMail.State.EXHAUSTED : ResultNoticeMail.State.ACCEPTED);
        assertThat(work.restartedMail().runDue(8)).isEmpty();
        var delivery = work.store.find(first).orElseThrow();
        assertThat(delivery.eventId()).isEqualTo(last);
        assertThat(delivery.retryUntil()).isEqualTo(deadline);
        assertThat(work.store.find(last)).isEmpty();
        assertThat(work.consumer.consume(middle)).isEqualTo(ResultNoticeService.Receipt.ALREADY_PROCESSED);
        assertThat(work.consumer.consume(last)).isEqualTo(ResultNoticeService.Receipt.ALREADY_PROCESSED);
        assertThat(work.consumer.read(middle)).isPresent();
        assertThat(work.consumer.read(last)).isPresent();
        assertThat(work.sent).hasSize(expired ? 1 : 2);
        assertThat(work.sent.get(0).body()).contains("70/100");
        if (!expired) assertThat(work.sent.get(1).body()).contains("80/100");
    }

    @Test void noticesDoNotSendFromAnIncompleteScorePrefix() {
        var work = new NoticeMailFixture(fixture(1, 1, 1).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var first = work.score(1, 20, true);
        work.consumer.consume(first);
        UUID latest = first;
        for (int version = 2; version <= 66; version++) latest = work.score(version, version, true);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;

        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.PENDING);
        assertThat(work.store.find(first).orElseThrow().sourceVersion()).isEqualTo(65);
        assertThat(work.sent).isEmpty();
        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.consumer.consume(latest)).isEqualTo(ResultNoticeService.Receipt.ALREADY_PROCESSED);
        assertThat(work.sent).extracting(ResultNoticeMailGateway.Message::body)
                .satisfiesExactly(body -> assertThat(body).contains("66/100"));
    }

    @Test void noticesCountDelayedScoreChangesAfterCommitAndDoNotCountAnAbortedPrefix() {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var created = metrics.counter("quizmaker.result.notice.consume", "outcome", "created");
        var before = created.count();
        var first = work.score(1, 70, true);
        assertThat(work.consumer.consume(first)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        var middle = work.score(2, 75, true);
        var latest = work.score(3, 80, true);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;

        var written = new AtomicInteger();
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO result_notice_receipt")
                    && written.incrementAndGet() == 2) {
                throw new SQLException("fixture rollback of score catch-up", "08006");
            }
        };
        try { assertThat(work.mail.runDue(1)).isEmpty(); }
        finally { observer().reset(); }
        assertThat(written).hasValue(2);
        assertThat(count("result_notice")).isOne();
        assertThat(count("result_notice_receipt")).isOne();
        assertThat(created.count()).isEqualTo(before + 1);
        assertThat(work.sent).isEmpty();

        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(count("result_notice")).isEqualTo(3);
        assertThat(count("result_notice_receipt")).isEqualTo(3);
        assertThat(created.count()).isEqualTo(before + 3);
        assertThat(work.consumer.consume(middle)).isEqualTo(ResultNoticeService.Receipt.ALREADY_PROCESSED);
        assertThat(work.consumer.consume(latest)).isEqualTo(ResultNoticeService.Receipt.ALREADY_PROCESSED);
        assertThat(created.count()).isEqualTo(before + 3);
        assertThat(work.sent).extracting(ResultNoticeMailGateway.Message::body)
                .satisfiesExactly(body -> assertThat(body).contains("80/100"));
    }

    @Test void noticesUnconsumedClarificationReplacesTheOriginalBeforeProviderHandoff() {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.CERTIFICATE, true);
        work.forwardDays(1);
        var created = metrics.counter("quizmaker.result.notice.consume", "outcome", "created");
        var before = created.count();
        var original = work.certificate(false, null);
        work.consumer.consume(original);
        var read = work.consumer.markRead(original).orElseThrow();
        work.forwardDays(1);
        var clarification = work.certificate(true, original);
        assertThat(work.consumer.read(clarification)).isEmpty();
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;

        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.CANCELLED);
        assertThat(work.sent).isEmpty();
        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.consumer.consume(clarification)).isEqualTo(ResultNoticeService.Receipt.ALREADY_PROCESSED);
        assertThat(created.count()).isEqualTo(before + 2);
        assertThat(work.restartedMail().runDue(1)).isEmpty();
        assertThat(work.consumer.read(original)).contains(read);
        assertThat(work.consumer.read(clarification).orElseThrow().content().participantReason()).isEqualTo("Eligibility changed");
        assertThat(work.sent).extracting(ResultNoticeMailGateway.Message::body)
                .satisfiesExactly(body -> assertThat(body).contains("Eligibility changed")
                        .doesNotContain("Причина отзыва сейчас недоступна"));
    }

    @Test void noticesUnavailableClarificationReadCannotSendTheOriginalFallback() {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.CERTIFICATE, true);
        work.forwardDays(1);
        var original = work.certificate(false, null);
        work.consumer.consume(original);
        work.forwardDays(1);
        var clarification = work.certificate(true, original);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        var reached = new AtomicBoolean();
        observer().beforeSql = (statement, connection) -> {
            if (statement.contains("FROM result_notice_test_certificate_head")) {
                reached.set(true);
                throw new SQLException("fixture reason source unavailable", "08006");
            }
        };
        try { assertThat(work.mail.runDue(1)).isEmpty(); }
        finally { observer().reset(); }
        assertThat(reached).isTrue();
        assertThat(work.store.find(original).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.CLAIMED);
        assertThat(work.sent).isEmpty();
        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.CANCELLED);
        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.consumer.consume(clarification)).isEqualTo(ResultNoticeService.Receipt.ALREADY_PROCESSED);
        assertThat(work.sent).extracting(ResultNoticeMailGateway.Message::body)
                .satisfiesExactly(body -> assertThat(body).contains("Eligibility changed"));
    }

    @Test void noticesCertificateSourceOutageDoesNotBlockTheDueScoreRetry() {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.CERTIFICATE, true);
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var score = work.score(1, 70, true);
        work.consumer.consume(score);
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.PENDING);
        var deadline = work.store.find(score).orElseThrow().retryUntil();
        var certificate = work.certificate(false, null);
        work.consumer.consume(certificate);
        work.forwardDays(1);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;

        var sourceFailures = new AtomicInteger();
        observer().beforeSql = (statement, connection) -> {
            if (statement.contains("FROM result_notice_test_certificate_head")) {
                sourceFailures.incrementAndGet();
                throw new SQLException("fixture certificate source unavailable", "08006");
            }
        };
        UUID claimId;
        try {
            assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
            assertThat(work.store.find(score).orElseThrow().retryUntil()).isEqualTo(deadline);
            var reserved = work.store.find(certificate).orElseThrow();
            assertThat(reserved.state()).isEqualTo(ResultNoticeMail.State.CLAIMED);
            claimId = reserved.claimId();
            work.forwardDays(8);
            assertThat(work.restartedMail().runDue(1)).isEmpty();
            assertThat(work.store.find(certificate)).contains(reserved);
        } finally {
            observer().reset();
        }
        assertThat(sourceFailures).hasValue(2);
        assertThat(work.sent).extracting(ResultNoticeMailGateway.Message::body)
                .allSatisfy(body -> assertThat(body).contains("70/100")).hasSize(2);
        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.restartedMail().runDue(1)).isEmpty();
        assertThat(work.sent).hasSize(3);
        assertThat(sql.queryForList("""
                SELECT BIN_TO_UUID(claim_id) FROM result_notice_mail_attempt
                WHERE mail_id=UUID_TO_BIN(?) AND outcome='ACCEPTED'
                """, String.class, certificate.toString())).containsExactly(claimId.toString());
    }

    @Test void noticesCertificateGateContentionDoesNotBlockTheDueScoreRetry() throws SQLException {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.CERTIFICATE, true);
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var score = work.score(1, 70, true);
        work.consumer.consume(score);
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.PENDING);
        var certificate = work.certificate(false, null);
        work.consumer.consume(certificate);
        work.forwardDays(1);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;

        try (var hold = source.getConnection()) {
            hold.setAutoCommit(false);
            try (var lock = hold.prepareStatement("""
                    SELECT channel FROM result_notice_mail_handoff
                    WHERE recipient_id=UUID_TO_BIN(?) AND channel='CERTIFICATE' FOR UPDATE
                    """)) {
                lock.setString(1, ownerId.toString());
                try (var rows = lock.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                }
                assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
                assertThat(work.store.find(score).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.ACCEPTED);
                assertThat(work.store.find(certificate).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.PENDING);
                assertThat(work.sent).extracting(ResultNoticeMailGateway.Message::body)
                        .allSatisfy(body -> assertThat(body).contains("70/100")).hasSize(2);
            } finally {
                hold.rollback();
            }
        }
        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.restartedMail().runDue(1)).isEmpty();
        assertThat(work.sent).hasSize(3);
    }

    enum OptOutTiming { BEFORE_SELECTION, BEFORE_RESERVATION, BEFORE_HANDOFF }

    @ParameterizedTest
    @EnumSource(OptOutTiming.class)
    void noticesUncommittedOptOutDoesNotHoldUpAnotherRecipient(OptOutTiming timing) throws Exception {
        var aliceName = username;
        var alice = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        username = "acceptance-" + UUID.randomUUID().toString().substring(0, 12);
        ownerId = user(username, true);
        grant(ownerId, "ATTEMPT_READ", "ATTEMPT_CREATE");
        authenticate(username);
        var bob = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        bob.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);

        authenticate(aliceName);
        alice.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        alice.forwardDays(1);
        var claimedId = alice.score(1, 30, true);
        alice.consumer.consume(claimedId);
        alice.unavailableScoreGroups.add(alice.resultGroup);
        assertThat(alice.mail.runDue(1)).isEmpty();
        alice.unavailableScoreGroups.clear();
        alice.time.updateAndGet(at -> at.plusSeconds(1));
        var pendingId = alice.score(UUID.randomUUID(), 1, 40, true);
        alice.consumer.consume(pendingId);
        var claimed = alice.store.find(claimedId).orElseThrow();
        var pending = alice.store.find(pendingId).orElseThrow();
        assertThat(claimed.state()).isEqualTo(ResultNoticeMail.State.CLAIMED);
        assertThat(pending.state()).isEqualTo(ResultNoticeMail.State.PENDING);

        authenticate(username);
        bob.forwardDays(2);
        var healthy = bob.score(1, 80, true);
        bob.consumer.consume(healthy);
        bob.outcome = ResultNoticeMail.Outcome.ACCEPTED;

        var beginOptOut = new CountDownLatch(1);
        var rowsLocked = new CountDownLatch(1);
        var finishOptOut = new CountDownLatch(1);
        var raced = new AtomicBoolean();
        if (timing != OptOutTiming.BEFORE_SELECTION) {
            var statementAtRace = timing == OptOutTiming.BEFORE_RESERVATION
                    ? "WHERE m.id=UUID_TO_BIN(?) FOR UPDATE OF m,p SKIP LOCKED"
                    : "AND channel=? FOR UPDATE NOWAIT";
            observer().beforeSql = (statement, connection) -> {
                if (statement.contains(statementAtRace) && raced.compareAndSet(false, true)) {
                    beginOptOut.countDown();
                    await(rowsLocked);
                }
            };
        }
        var executor = Executors.newFixedThreadPool(2);
        var optOut = executor.submit(() -> {
            await(beginOptOut);
            authenticate(aliceName);
            try {
                var transaction = new TransactionTemplate(manager);
                transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
                transaction.executeWithoutResult(status -> {
                    alice.mail.setPreference(ResultNoticeMail.Channel.SCORE, false);
                    rowsLocked.countDown();
                    await(finishOptOut);
                });
            } finally {
                SecurityContextHolder.clearContext();
            }
        });
        try {
            if (timing == OptOutTiming.BEFORE_SELECTION) {
                beginOptOut.countDown();
                await(rowsLocked);
            }
            var delivered = executor.submit(() -> bob.restartedMail().runDue(1));
            assertThat(delivered.get(8, TimeUnit.SECONDS)).containsExactly(ResultNoticeMail.State.ACCEPTED);
            assertThat(rowsLocked.getCount()).isZero();
            assertThat(optOut.isDone()).isFalse();
            assertThat(alice.store.find(claimedId)).contains(claimed);
            assertThat(alice.store.find(pendingId)).contains(pending);
            assertThat(bob.store.find(healthy).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.ACCEPTED);
            assertThat(bob.restartedMail().runDue(1)).isEmpty();
            assertThat(observer().sqlErrorCodes).doesNotContain(1205);
            if (timing != OptOutTiming.BEFORE_SELECTION) assertThat(raced).isTrue();
        } finally {
            observer().reset();
            beginOptOut.countDown();
            finishOptOut.countDown();
            try { optOut.get(10, TimeUnit.SECONDS); }
            finally { executor.shutdownNow(); }
        }
        assertThat(alice.store.find(pendingId).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.CANCELLED);
        assertThat(alice.store.find(claimedId).orElseThrow().claimId()).isEqualTo(claimed.claimId());
        assertThat(alice.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.CANCELLED);
        assertThat(alice.sent).isEmpty();
        assertThat(bob.sent).extracting(ResultNoticeMailGateway.Message::body)
                .satisfiesExactly(body -> assertThat(body).contains("80/100"));
    }

    @Test void noticesFailedOutcomeWriteDoesNotFreeAnAlreadyUsedProviderSlot() {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.CERTIFICATE, true);
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var certificate = work.certificate(false, null);
        work.consumer.consume(certificate);
        work.forwardDays(1);
        var score = work.score(1, 80, true);
        work.consumer.consume(score);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;

        var failed = new AtomicBoolean();
        observer().beforeSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("UPDATE result_notice_mail_attempt SET outcome=")) {
                failed.set(true);
                throw new SQLException("fixture provider outcome could not be recorded", "08006");
            }
        };
        try { assertThat(work.mail.runDue(1)).isEmpty(); }
        finally { observer().reset(); }
        assertThat(failed).isTrue();
        assertThat(work.sent).hasSize(1);
        assertThat(work.store.find(certificate).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.SENDING);
        assertThat(work.store.find(score).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.PENDING);
        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.restartedMail().reconcile(certificate)).isEqualTo(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.sent).hasSize(2);
    }

    @Test void noticesFailedScoresYieldToAHealthyRetryAcrossWorkerRestart() {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var firstGroup = work.resultGroup;
        var secondGroup = UUID.randomUUID();
        var goodGroup = UUID.randomUUID();
        var first = work.score(firstGroup, 1, 39, true);
        work.consumer.consume(first);
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.PENDING);
        work.time.updateAndGet(at -> at.plusSeconds(3600));
        var second = work.score(secondGroup, 1, 49, true);
        work.consumer.consume(second);
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.PENDING);
        work.time.updateAndGet(at -> at.plusSeconds(3600));
        var good = work.score(goodGroup, 1, 77, true);
        work.consumer.consume(good);
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.PENDING);
        var firstRetry = work.store.find(first).orElseThrow();
        var secondRetry = work.store.find(second).orElseThrow();
        var goodRetry = work.store.find(good).orElseThrow();

        work.forwardDays(1);
        work.unavailableScoreGroups.addAll(Set.of(firstGroup, secondGroup));
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        assertThat(work.mail.runDue(1)).isEmpty();
        assertThat(work.sent).hasSize(3);
        var firstReserved = work.store.find(first).orElseThrow();
        var secondReserved = work.store.find(second).orElseThrow();
        assertThat(firstReserved.state()).isEqualTo(ResultNoticeMail.State.CLAIMED);
        assertThat(secondReserved.state()).isEqualTo(ResultNoticeMail.State.CLAIMED);
        assertThat(firstReserved.nextDue()).isEqualTo(firstRetry.nextDue());
        assertThat(secondReserved.nextDue()).isEqualTo(secondRetry.nextDue());
        assertThat(firstReserved.retryUntil()).isEqualTo(firstRetry.retryUntil());
        assertThat(secondReserved.retryUntil()).isEqualTo(secondRetry.retryUntil());
        assertThat(work.store.oldestDue(ResultNoticeMail.Channel.SCORE, work.clock.instant()))
                .contains(firstRetry.nextDue());

        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.store.find(good).orElseThrow().retryUntil()).isEqualTo(goodRetry.retryUntil());
        assertThat(work.store.find(first)).contains(firstReserved);
        assertThat(work.store.find(second)).contains(secondReserved);
        assertThat(work.sent.get(3).body()).contains("77/100");

        work.unavailableScoreGroups.clear();
        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.restartedMail().runDue(1)).isEmpty();
        assertThat(work.sent.subList(4, work.sent.size())).extracting(ResultNoticeMailGateway.Message::body)
                .satisfiesExactly(body -> assertThat(body).contains("39/100"), body -> assertThat(body).contains("49/100"));
        assertThat(sql.queryForList("""
                SELECT BIN_TO_UUID(claim_id) FROM result_notice_mail_attempt
                WHERE mail_id IN (UUID_TO_BIN(?),UUID_TO_BIN(?)) AND outcome='ACCEPTED'
                """, String.class, first.toString(), second.toString()))
                .containsExactlyInAnyOrder(firstReserved.claimId().toString(), secondReserved.claimId().toString());
    }

    @Test void noticesMeasureOldestDueAgeForEachChannelBeforeDispatch() {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.mail.setPreference(ResultNoticeMail.Channel.CERTIFICATE, true);
        var scoreAge = metrics.timer("quizmaker.result.notice.mail.oldest.due", "channel", "score");
        var certificateAge = metrics.timer("quizmaker.result.notice.mail.oldest.due", "channel", "certificate");
        work.forwardDays(1);
        work.consumer.consume(work.score(1, 70, true));
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.PENDING);
        work.forwardDays(2);
        var certificate = work.certificate(false, null);
        work.consumer.consume(certificate);
        work.forwardDays(1);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;

        var scoreBefore = scoreAge.totalTime(TimeUnit.DAYS);
        var certificateBefore = certificateAge.totalTime(TimeUnit.DAYS);
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.store.find(certificate).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.PENDING);
        assertThat(scoreAge.totalTime(TimeUnit.DAYS)).isCloseTo(scoreBefore + 2, within(0.000001));
        assertThat(certificateAge.totalTime(TimeUnit.DAYS)).isCloseTo(certificateBefore + 1, within(0.000001));

        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        var scoreSamples = scoreAge.count();
        var certificateSamples = certificateAge.count();
        scoreBefore = scoreAge.totalTime(TimeUnit.DAYS);
        certificateBefore = certificateAge.totalTime(TimeUnit.DAYS);
        assertThat(work.mail.runDue(1)).isEmpty();
        assertThat(scoreAge.count()).isEqualTo(scoreSamples + 1);
        assertThat(certificateAge.count()).isEqualTo(certificateSamples + 1);
        assertThat(scoreAge.totalTime(TimeUnit.DAYS)).isEqualTo(scoreBefore);
        assertThat(certificateAge.totalTime(TimeUnit.DAYS)).isEqualTo(certificateBefore);
    }

    @Test void noticesRefillAndChannelAgeLookupsStayBoundedAsTheBacklogGrows() {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.CERTIFICATE, true);
        work.forwardDays(1);
        var original = work.certificate(false, null);
        work.consumer.consume(original);
        long single = mailLookupReads(work, original, 0);
        for (int step = 0; step < 12; step++) {
            sql.update("""
                    INSERT INTO result_notice (event_id,recipient_id,quiz_id,attempt_id,target_id,kind,occurred_at)
                    SELECT UUID_TO_BIN(UUID()),recipient_id,quiz_id,attempt_id,UUID_TO_BIN(UUID()),kind,occurred_at
                    FROM result_notice
                    """);
            sql.update("""
                    INSERT INTO result_notice_mail
                        (id,event_id,recipient_id,target_id,channel,event_at,source_version,suppressed,state,next_due)
                    SELECT n.event_id,n.event_id,n.recipient_id,n.target_id,'CERTIFICATE',n.occurred_at,1,false,'PENDING',n.occurred_at
                    FROM result_notice n LEFT JOIN result_notice_mail m ON m.event_id=n.event_id
                    WHERE m.id IS NULL
                    """);
        }
        assertThat(count("result_notice_mail")).isEqualTo(4096);
        assertThat(mailLookupReads(work, original, 1)).isLessThanOrEqualTo(single + 8);
    }

    private long mailLookupReads(NoticeMailFixture work, UUID visited, int count) {
        return rc(() -> {
            long before = mailLookupReads();
            assertThat(work.store.due(work.clock.instant(), 1, List.of(visited))).hasSize(count)
                    .allSatisfy(item -> assertThat(item.id()).isNotEqualTo(visited));
            assertThat(work.store.oldestDue(ResultNoticeMail.Channel.SCORE, work.clock.instant())).isEmpty();
            return mailLookupReads() - before;
        });
    }

    private long mailLookupReads() {
        return sql.query("SHOW SESSION STATUS LIKE 'Handler_read_%'", (row, index) -> row.getLong(2))
                .stream().mapToLong(Long::longValue).sum();
    }

    @Test void noticesLateWorkerKeepsADeadlineExtendedByAnUnconsumedCorrection() {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var first = work.score(1, 70, true);
        work.consumer.consume(first);
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.PENDING);
        var originalDeadline = work.store.find(first).orElseThrow().retryUntil();

        work.forwardDays(6);
        var correction = work.score(2, 80, true);
        var extendedDeadline = work.clock.instant().plus(7, java.time.temporal.ChronoUnit.DAYS);
        work.forwardDays(2);
        assertThat(work.clock.instant()).isAfter(originalDeadline);
        assertThat(work.consumer.read(correction)).isEmpty();
        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.PENDING);
        var delivery = work.store.find(first).orElseThrow();
        assertThat(delivery.eventId()).isEqualTo(correction);
        assertThat(delivery.retryUntil()).isEqualTo(extendedDeadline);
        assertThat(work.consumer.consume(correction)).isEqualTo(ResultNoticeService.Receipt.ALREADY_PROCESSED);
        assertThat(work.sent).extracting(ResultNoticeMailGateway.Message::body)
                .satisfiesExactly(firstBody -> assertThat(firstBody).contains("70/100"),
                        secondBody -> assertThat(secondBody).contains("80/100"));
    }

    @Test void noticesNewScoreCommittedBeforeHandoffPreventsTheReservedOldSend() throws Exception {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var original = work.score(1, 70, true);
        work.consumer.consume(original);
        var correction = work.score(2, 80, true);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;

        assertThat(afterMailReservation(work, () -> {
            assertThat(work.consumer.consume(correction)).isEqualTo(ResultNoticeService.Receipt.CREATED);
            assertThat(work.sent).isEmpty();
        })).containsExactly(ResultNoticeMail.State.PENDING);
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.sent).extracting(ResultNoticeMailGateway.Message::body)
                .satisfiesExactly(body -> assertThat(body).contains("80/100"));
        assertThat(work.consumer.read(original)).isPresent();
        assertThat(work.consumer.read(correction)).isPresent();
    }

    @Test void noticesScoreIntakeCannotCommitInsideAnotherHandoff() throws Exception {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var original = work.score(1, 70, true);
        work.consumer.consume(original);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        var atProvider = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var intakeApproachedGate = new CountDownLatch(1);
        work.beforeSend = () -> {
            atProvider.countDown();
            await(finish);
        };
        var executor = Executors.newFixedThreadPool(2);
        try {
            var older = executor.submit(() -> work.mail.runDue(1));
            await(atProvider);
            var correction = work.score(2, 80, true);
            observer().beforeSql = (statement, connection) -> {
                if (statement.contains("INSERT INTO result_notice_mail_handoff")) intakeApproachedGate.countDown();
            };
            var newer = executor.submit(() -> work.consumer.consume(correction));
            await(intakeApproachedGate);
            assertThat(work.consumer.read(correction)).isEmpty();
            assertThat(newer).isNotDone();
            assertThat(work.sent).isEmpty();
            finish.countDown();
            assertThat(older.get(10, TimeUnit.SECONDS)).containsExactly(ResultNoticeMail.State.ACCEPTED);
            assertThat(newer.get(10, TimeUnit.SECONDS)).isEqualTo(ResultNoticeService.Receipt.CREATED);
            assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
            assertThat(work.sent).extracting(ResultNoticeMailGateway.Message::body)
                    .satisfiesExactly(first -> assertThat(first).contains("70/100"),
                            second -> assertThat(second).contains("80/100"));
        } finally {
            observer().reset();
            finish.countDown();
            executor.shutdownNow();
        }
    }

    @ParameterizedTest
    @EnumSource(ResultNoticeMail.Channel.class)
    void noticesAccessRevokedAfterReservationStopsTheProviderCall(ResultNoticeMail.Channel channel) throws Exception {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(channel, true);
        work.forwardDays(1);
        var event = channel == ResultNoticeMail.Channel.SCORE ? work.score(1, 75, true) : work.certificate(false, null);
        work.consumer.consume(event);
        assertThat(work.consumer.read(event)).isPresent();

        assertThat(afterMailReservation(work, () -> {
            assertThat(work.store.find(event).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.CLAIMED);
            sql.update("UPDATE result_notice_test_fixture SET visible=false WHERE event_id=UUID_TO_BIN(?)", event.toString());
        })).containsExactly(ResultNoticeMail.State.CANCELLED);
        assertThat(work.sent).isEmpty();
        assertThat(work.consumer.read(event)).isEmpty();
        assertThat(work.mail.runDue(1)).isEmpty();
        assertThat(sql.queryForList("SELECT outcome FROM result_notice_mail_attempt WHERE handoff_at IS NULL", String.class))
                .containsExactly("CANCELLED");
    }

    @Test void noticesHistoryRetainsTheEventAndVersionForEachConsolidatedSend() {
        var work = new NoticeMailFixture(fixture(3, 3, 2).attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var first = work.score(1, 70, true);
        work.consumer.consume(first);
        work.outcome = ResultNoticeMail.Outcome.UNKNOWN;
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.UNKNOWN);
        work.outcome = ResultNoticeMail.Outcome.TEMPORARY_FAILURE;
        assertThat(work.restartedMail().reconcile(first)).isEqualTo(ResultNoticeMail.State.PENDING);
        var second = work.score(2, 80, true);
        work.consumer.consume(second);
        work.forwardDays(1);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);

        assertThat(sql.query("""
                SELECT BIN_TO_UUID(event_id),source_version,outcome FROM result_notice_mail_attempt
                WHERE mail_id=UUID_TO_BIN(?) AND handoff_at IS NOT NULL ORDER BY claimed_at,claim_id
                """, (row, index) -> List.of(row.getString(1),row.getString(2),row.getString(3)), first.toString()))
                .containsExactly(List.of(first.toString(),"1","TEMPORARY_FAILURE"),
                        List.of(second.toString(),"2","ACCEPTED"));
        assertThat(work.sent).extracting(ResultNoticeMailGateway.Message::body)
                .satisfiesExactly(outdated -> assertThat(outdated).contains("70/100"),
                        current -> assertThat(current).contains("80/100"));
    }

    private List<ResultNoticeMail.State> afterMailReservation(NoticeMailFixture work, Runnable whileReserved) throws Exception {
        var committed = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO result_notice_mail_attempt")) {
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                        new org.springframework.transaction.support.TransactionSynchronization() {
                            @Override public void afterCommit() { committed.countDown(); await(resume); }
                        });
            }
        };
        var executor = Executors.newSingleThreadExecutor();
        var result = executor.submit(() -> work.mail.runDue(1));
        try {
            await(committed);
            try { whileReserved.run(); } finally { resume.countDown(); }
            return result.get(10, TimeUnit.SECONDS);
        } finally {
            observer().reset();
            resume.countDown();
            executor.shutdownNow();
        }
    }

    @Test void noticesNewerScorePreventsRetryAfterOlderUnknownIsResolved() {
        var fixture = fixture(3, 3, 2);
        var work = new NoticeMailFixture(fixture.attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var older = work.score(1, 70, true);
        work.consumer.consume(older);
        work.outcome = ResultNoticeMail.Outcome.UNKNOWN;
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.UNKNOWN);
        var newer = work.score(2, 80, true);
        work.consumer.consume(newer);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.store.find(older).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.UNKNOWN);
        work.outcome = ResultNoticeMail.Outcome.TEMPORARY_FAILURE;
        assertThat(work.restartedMail().reconcile(older)).isEqualTo(ResultNoticeMail.State.CANCELLED);
        work.forwardDays(1);
        assertThat(work.restartedMail().runDue(1)).isEmpty();
        assertThat(work.sent).extracting(ResultNoticeMailGateway.Message::body)
                .satisfiesExactly(first -> assertThat(first).contains("70/100"),
                        second -> assertThat(second).contains("80/100"));
        assertThat(work.consumer.read(older)).isPresent();
        assertThat(work.consumer.read(newer)).isPresent();
        assertThat(sql.queryForObject("""
                SELECT outcome FROM result_notice_mail_attempt WHERE mail_id=UUID_TO_BIN(?)
                """, String.class, older.toString())).isEqualTo("TEMPORARY_FAILURE");
    }

    @Test void noticesRevokedReadPermissionDoesNotStopAnAuthorizedEventOnTheSamePage() {
        record Owner(UUID id, String name) { }
        var recipients = new HashMap<UUID, Owner>();
        for (int i = 0; i < 3; i++) {
            if (i != 0) {
                username = "acceptance-" + UUID.randomUUID().toString().substring(0, 12);
                ownerId = user(username, true);
                grant(ownerId, "ATTEMPT_READ", "ATTEMPT_CREATE");
                authenticate(username);
            }
            var fixture = fixture(1, 1, 1);
            results.finalizeSubmission(fixture.submission());
            var event = releases.release(fixture.submission()).release().id();
            recipients.put(event, new Owner(ownerId, username));
        }
        var source = eventReader().scan(null, 3).events();
        assertThat(source).hasSize(3);
        var inaccessible = recipients.get(source.get(0).id());
        var consumer = context.getBean(ResultNoticeService.class);
        authenticate(inaccessible.name());
        assertThat(consumer.consume(source.get(0).id())).isEqualTo(ResultNoticeService.Receipt.CREATED);
        assertThat(consumer.read(source.get(0).id())).isPresent();
        assertThat(sql.update("""
                DELETE rp FROM role_permissions rp
                JOIN user_roles ur ON ur.role_id=rp.role_id
                JOIN permissions p ON p.permission_id=rp.permission_id
                WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name='ATTEMPT_READ'
                """, inaccessible.id().toString())).isPositive();
        assertThat(consumer.read(source.get(0).id())).isEmpty();
        assertThat(consumer.markRead(source.get(0).id())).isEmpty();
        assertThat(consumer.consume(source.get(0).id())).isEqualTo(ResultNoticeService.Receipt.INELIGIBLE);
        var page = consumer.consumePage(null, 2);
        assertThat(page.receipts()).containsExactly(ResultNoticeService.Receipt.INELIGIBLE, ResultNoticeService.Receipt.CREATED);
        assertThat(page.nextCursor()).isEqualTo(source.get(1).id());
        var next = consumer.consumePage(page.nextCursor(), 2);
        assertThat(next.receipts()).containsExactly(ResultNoticeService.Receipt.CREATED);
        assertThat(next.nextCursor()).isNull();
        authenticate(recipients.get(source.get(1).id()).name());
        assertThat(consumer.read(source.get(1).id())).isPresent();
    }

    @Test void noticesInvalidContentDoesNotStarveTheNextMessage() {
        var fixture = fixture(3, 3, 2);
        var work = new NoticeMailFixture(fixture.attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.mail.setPreference(ResultNoticeMail.Channel.CERTIFICATE, true);
        work.forwardDays(1);
        var invalid = work.score(1, 80, true);
        work.consumer.consume(invalid);
        work.invalidContent = invalid;
        work.forwardDays(1);
        var valid = work.certificate(false, null);
        work.consumer.consume(valid);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.INVALID_CONTENT);
        assertThat(work.store.find(invalid).orElseThrow().nextDue()).isNull();
        assertThat(work.sent).isEmpty();
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.store.find(valid).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.sent).hasSize(1);
        assertThat(work.consumer.read(valid)).isPresent();
    }

    @Test void noticesScoreCoalescesRetriesAcrossRestartAndRemainsAfterOptOut() {
        var fixture = fixture(3, 3, 2);
        var work = new NoticeMailFixture(fixture.attempt());
        var scores = ResultNoticeMail.Channel.SCORE;
        var first = work.score(1, 70, true);
        assertThat(work.consumer.consume(first)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        assertThat(count("result_notice_mail")).isZero();
        work.mail.setPreference(scores, true);
        work.forwardDays(1);
        var pending = work.score(2, 75, true);
        work.consumer.consume(pending);
        assertThat(work.mail.runDue(8)).containsExactly(ResultNoticeMail.State.PENDING);
        assertThat(work.sent).hasSize(1);
        work.forwardDays(1);
        assertThat(work.mail.runDue(8)).containsExactly(ResultNoticeMail.State.PENDING);
        work.forwardDays(1);
        var newest = work.score(4, 80, true);
        assertThat(work.consumer.consume(newest)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        var older = work.score(3, 76, true);
        assertThat(work.consumer.consume(older)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        assertThat(work.consumer.consume(newest)).isEqualTo(ResultNoticeService.Receipt.ALREADY_PROCESSED);
        var pendingMail = work.store.find(pending).orElseThrow();
        assertThat(pendingMail.eventId()).isEqualTo(newest);
        assertThat(pendingMail.nextDue()).isEqualTo(work.clock.instant());
        assertThat(pendingMail.retryUntil()).isEqualTo(work.clock.instant().plus(7, java.time.temporal.ChronoUnit.DAYS));
        assertThat(work.restartedMail().runDue(8)).containsExactly(ResultNoticeMail.State.PENDING);
        assertThat(work.sent.get(2).body()).contains("80/100", "/results/").doesNotContain("75/100");
        work.mail.setPreference(scores, false);
        work.mail.setPreference(scores, true);
        work.forwardDays(1);
        assertThat(work.mail.runDue(8)).isEmpty();
        assertThat(work.store.find(pending).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.CANCELLED);
        assertThat(work.consumer.read(newest)).isPresent();
        assertThat(count("result_notice")).isEqualTo(4);
    }

    @Test void noticesScopedOperatorSharesOneManualAttemptAndUnknownBlocksResending() throws Exception {
        var fixture = fixture(3, 3, 2);
        var work = new NoticeMailFixture(fixture.attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var event = work.score(1, 80, true);
        work.consumer.consume(event);
        for (int day = 0; day <= 7; day++) {
            if (day > 0) work.forwardDays(1);
            work.mail.runDue(8);
        }
        assertThat(work.sent).hasSize(8);
        assertThat(work.store.find(event).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.EXHAUSTED);
        assertThatThrownBy(() -> work.mail.manualRetry(event)).isInstanceOf(ResultEventException.class);
        grant(ownerId, "RESULT_NOTICE_MAIL_RETRY");
        var otherQuiz = newQuiz();
        sql.update("INSERT INTO result_notice_operator_quiz VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?))",
                ownerId.toString(), otherQuiz.toString());
        assertThatThrownBy(() -> work.mail.manualRetry(event)).isInstanceOf(ResultEventException.class);
        sql.update("INSERT INTO result_notice_operator_quiz VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?))",
                ownerId.toString(), quizId.toString());
        var secondOperator = "acceptance-" + UUID.randomUUID().toString().substring(0, 12);
        var secondUser = user(secondOperator, true);
        grant(secondUser, "RESULT_NOTICE_MAIL_RETRY");
        sql.update("INSERT INTO result_notice_operator_quiz VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?))",
                secondUser.toString(), quizId.toString());
        work.outcome = ResultNoticeMail.Outcome.UNKNOWN;
        var reachedHandoff = new CountDownLatch(1);
        var returnOutcome = new CountDownLatch(1);
        work.beforeSend = () -> {
            reachedHandoff.countDown();
            await(returnOutcome);
        };
        var executor = Executors.newSingleThreadExecutor();
        var firstOperator = username;
        var first = executor.submit(() -> {
            authenticate(firstOperator);
            try { return work.mail.manualRetry(event); }
            finally { SecurityContextHolder.clearContext(); }
        });
        try {
            await(reachedHandoff);
            authenticate(secondOperator);
            assertThat(work.restartedMail().manualRetry(event)).isEqualTo(ResultNoticeMail.State.SENDING);
            assertThat(count("result_notice_manual_mail")).isOne();
        } finally {
            returnOutcome.countDown();
            executor.shutdown();
        }
        assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(ResultNoticeMail.State.UNKNOWN);
        assertThat(work.restartedMail().reconcile(event)).isEqualTo(ResultNoticeMail.State.UNKNOWN);
        assertThat(work.mail.runDue(8)).isEmpty();
        work.outcome = ResultNoticeMail.Outcome.TEMPORARY_FAILURE;
        assertThat(work.restartedMail().reconcile(event)).isEqualTo(ResultNoticeMail.State.MANUAL_FAILED);
        assertThat(work.mail.manualRetry(event)).isEqualTo(ResultNoticeMail.State.MANUAL_FAILED);
        assertThat(work.sent).hasSize(9);
        assertThat(count("result_notice_manual_mail")).isOne();
        assertThat(sql.queryForObject("SELECT COUNT(DISTINCT claim_id) FROM result_notice_mail_attempt", Integer.class))
                .isEqualTo(9);
        assertThat(sql.queryForList("""
                SELECT claimed_at FROM result_notice_mail_attempt ORDER BY claimed_at
                """, java.time.LocalDateTime.class)).isSorted().hasSize(9);
        assertThat(sql.queryForList("SELECT outcome FROM result_notice_mail_attempt", String.class))
                .hasSize(9).containsOnly("TEMPORARY_FAILURE");
        work.forwardDays(89);
        assertThat(work.restartedMail().clearExpiredDiagnostics(5)).isZero();
        assertThat(count("result_notice_mail_attempt")).isEqualTo(9);
        work.forwardDays(1);
        assertThat(work.restartedMail().clearExpiredDiagnostics(5)).isEqualTo(5);
        assertThat(count("result_notice_mail_attempt")).isEqualTo(4);
        assertThat(work.restartedMail().clearExpiredDiagnostics(5)).isEqualTo(5);
        assertThat(count("result_notice_mail_attempt")).isZero();
        assertThat(work.store.find(event).orElseThrow().lastAttemptAt()).isNull();
        assertThat(work.mail.manualRetry(event)).isEqualTo(ResultNoticeMail.State.MANUAL_FAILED);
        assertThat(count("result_notice_manual_mail")).isOne();
    }

    @ParameterizedTest
    @EnumSource(value = ResultNoticeMail.Outcome.class, names = {"ACCEPTED", "TEMPORARY_FAILURE", "UNKNOWN"})
    void noticesClarificationRespectsOriginalAcceptance(ResultNoticeMail.Outcome originalOutcome) {
        var fixture = fixture(3, 3, 2);
        var work = new NoticeMailFixture(fixture.attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.CERTIFICATE, true);
        work.forwardDays(1);
        var original = work.certificate(false, null);
        work.consumer.consume(original);
        work.outcome = originalOutcome;
        work.mail.runDue(8);
        assertThat(work.sent.get(0).body()).contains("Причина отзыва сейчас недоступна");
        var clarification = work.certificate(true, original);
        work.consumer.consume(clarification);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        assertThat(work.mail.runDue(8)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.sent.get(1).body()).contains("was revoked", "Eligibility changed", "/results/");
        var originalState = switch (originalOutcome) {
            case ACCEPTED -> ResultNoticeMail.State.ACCEPTED;
            case TEMPORARY_FAILURE -> ResultNoticeMail.State.CANCELLED;
            case UNKNOWN -> ResultNoticeMail.State.UNKNOWN;
            default -> throw new AssertionError(originalOutcome);
        };
        assertThat(work.store.find(original).orElseThrow().state()).isEqualTo(originalState);
        if (originalOutcome == ResultNoticeMail.Outcome.UNKNOWN) {
            work.outcome = ResultNoticeMail.Outcome.TEMPORARY_FAILURE;
            assertThat(work.restartedMail().reconcile(original)).isEqualTo(ResultNoticeMail.State.CANCELLED);
        }
        assertThat(work.consumer.read(original).orElseThrow().content().participantReason())
                .isEqualTo("Причина отзыва сейчас недоступна");
        assertThat(work.consumer.read(clarification).orElseThrow().content().participantReason())
                .isEqualTo("Eligibility changed");
        assertThat(count("result_notice")).isEqualTo(2);
    }

    @Test void noticesDelayedOriginalCannotReviveMailAfterClarification() {
        var fixture = fixture(3, 3, 2);
        var work = new NoticeMailFixture(fixture.attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.CERTIFICATE, true);
        work.forwardDays(1);
        var original = work.certificate(false, null);
        var clarification = work.certificate(true, original);
        work.consumer.consume(clarification);
        work.consumer.consume(original);
        assertThat(work.store.find(original)).isEmpty();
        work.outcome = ResultNoticeMail.Outcome.PERMANENT_FAILURE;
        assertThat(work.mail.runDue(8)).containsExactly(ResultNoticeMail.State.PERMANENT_FAILURE);
        work.forwardDays(8);
        assertThat(work.restartedMail().runDue(8)).isEmpty();
        assertThat(work.sent).hasSize(1);
        assertThat(count("result_notice")).isEqualTo(2);
    }

    @Test void noticesCurrentRecipientAccessCancelsPendingAndHiddenEventsStayHidden() {
        var fixture = fixture(3, 3, 2);
        var work = new NoticeMailFixture(fixture.attempt());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var visible = work.score(1, 70, true);
        work.consumer.consume(visible);
        var hidden = work.score(2, 80, false);
        assertThat(work.consumer.consume(hidden)).isEqualTo(ResultNoticeService.Receipt.SOURCE_UNAVAILABLE);
        assertThat(work.consumer.read(visible)).isPresent();
        sql.update("UPDATE result_notice_test_fixture SET visible=false WHERE event_id=UUID_TO_BIN(?)", visible.toString());
        assertThat(work.mail.runDue(8)).containsExactly(ResultNoticeMail.State.CANCELLED);
        assertThat(work.sent).isEmpty();
        assertThat(work.consumer.read(visible)).isEmpty();
        assertThat(count("result_notice")).isOne();
        sql.update("UPDATE result_notice_test_fixture SET visible=true WHERE event_id=UUID_TO_BIN(?)", visible.toString());
        assertThat(work.mail.runDue(8)).isEmpty();
        assertThat(work.consumer.read(visible)).isPresent();
    }

    /** Typed, durable input fixture for future producer kinds. The #556 integration above uses the real writer. */
    @Test void noticesRetentionTrimsOnlyTerminalDetailAndPreservesCurrentNotice() {
        var attempt = fixture(3, 3, 2);
        results.finalizeSubmission(attempt.submission());
        var released = releases.release(attempt.submission()).release();
        var policy = new NoticeRetentionFixture(ownerId);
        var work = new NoticeMailFixture(attempt.attempt(), policy.guard);
        assertThat(work.consumer.consume(released.id())).isEqualTo(ResultNoticeService.Receipt.CREATED);
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var terminal = work.score(1, 80, true);
        work.consumer.consume(terminal);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        var uncertain = work.score(UUID.randomUUID(), 1, 65, true);
        work.consumer.consume(uncertain);
        work.outcome = ResultNoticeMail.Outcome.UNKNOWN;
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.UNKNOWN);

        work.forwardDays(89);
        var retention = policy.service(work.clock);
        assertThat(retention.preview(policy.scope, null, 10).eligible()).isEmpty();
        work.forwardDays(1);
        observer().reset();
        var page = retention.preview(policy.scope, null, 10);
        assertThat(observer().selects.stream().filter(query -> query.contains("ORDER BY m.id"))).hasSize(1);
        var first = retention.preview(policy.scope, null, 1);
        assertThat(first.nextDelivery()).isNotNull();
        var second = retention.preview(policy.scope, first.nextDelivery(), 1);
        assertThat(second.nextDelivery()).isNull();
        assertThat(java.util.stream.Stream.concat(first.eligible().stream(), second.eligible().stream()).toList())
                .isEqualTo(page.eligible());
        assertThat(page.eligible()).singleElement().satisfies(target ->
                assertThat(target.kind()).isEqualTo(ResultNoticeRetention.Kind.CLAIM_DETAIL));
        var target = page.eligible().get(0);
        var command = policy.command(target);
        var foreign = new ResultNoticeRetention.Scope(policy.scope.installation(), UUID.randomUUID(), ownerId);
        assertThatThrownBy(() -> retention.remove(new ResultNoticeRetention.Command(command.id(), foreign, target)))
                .isInstanceOf(ResultEventException.class);
        policy.protection = ResultNoticeRetentionAuthority.Protection.SCHEDULED_HOLD;
        assertThat(retention.remove(command)).isEqualTo(ResultNoticeRetention.Outcome.PENDING);
        assertThat(count("result_notice_mail_attempt")).isEqualTo(2);
        assertThat(work.consumer.read(released.id())).isPresent();
        policy.protection = ResultNoticeRetentionAuthority.Protection.PRESERVATION_CONFLICT;
        assertThat(retention.remove(command)).isEqualTo(ResultNoticeRetention.Outcome.PENDING);
        assertThatThrownBy(() -> work.consumer.read(released.id())).isInstanceOf(ResultEventException.class);
        assertThat(count("result_notice_mail_attempt")).isEqualTo(2);
        policy.protection = ResultNoticeRetentionAuthority.Protection.CLEAR;
        policy.policyVersion = 99;
        assertThat(retention.remove(command)).isEqualTo(ResultNoticeRetention.Outcome.PENDING);
        policy.policyVersion = 1;

        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO result_notice_erasure")) {
                reached.set(true);
                throw new SQLException("retention fixture after removal and journal write", "08006");
            }
        };
        try {
            assertThatThrownBy(() -> retention.remove(command)).isInstanceOf(ResultEventException.class);
        } finally { observer().reset(); }
        assertThat(reached).isTrue();
        assertThat(count("result_notice_mail_attempt")).isEqualTo(2);
        assertThat(policy.store.change(command.id())).isEmpty();
        assertThat(new JdbcExecutionAuditRepository(sql).evidence(command.id())).isEmpty();

        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO result_notice_erasure")) observer().failAfterCommit.set(true);
        };
        try {
            assertThatThrownBy(() -> retention.remove(command)).isInstanceOf(ResultEventException.class);
        } finally { observer().reset(); }
        assertThat(count("result_notice_mail_attempt")).isOne();
        var committed = policy.store.change(command.id()).orElseThrow();
        assertThat(retention.remove(command)).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
        var next = retention.preview(policy.scope, null, 10).eligible();
        assertThat(next).extracting(ResultNoticeRetention.Target::kind)
                .containsExactly(ResultNoticeRetention.Kind.MAIL_DETAIL);
        assertThat(retention.remove(new ResultNoticeRetention.Command(command.id(), policy.scope, next.get(0))))
                .isEqualTo(ResultNoticeRetention.Outcome.CONFLICT);
        assertThat(retention.remove(policy.command(next.get(0)))).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
        assertThat(work.store.find(terminal).orElseThrow().lastAttemptAt()).isNull();
        assertThat(work.store.find(uncertain).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.UNKNOWN);
        assertThat(work.mail.runDue(1)).isEmpty();
        assertThat(work.sent).hasSize(2);
        assertThat(work.consumer.read(released.id())).isPresent();
        assertThat(retention.progress(command).erasedAt()).isEqualTo(committed.erasedAt());
        assertThat(new JdbcExecutionAuditRepository(sql).evidence(command.id()).orElseThrow().fact().resource())
                .isEqualTo(ExecutionAudit.Resource.NOTIFICATION);
        assertThat(retention.preview(policy.scope, null, 10).eligible()).isEmpty();
        assertThat(work.consumer.markRead(released.id())).isPresent();
        var opening = eventReader().find(released.id()).orElseThrow();
        var retired = policy.command(new ResultNoticeRetention.Target(ResultNoticeRetention.Kind.NOTICE,
                opening.id(), opening.targetId(), 1, opening.occurredAt()));
        assertThat(retention.eligible(policy.scope, retired.target())).isTrue();
        assertThat(retention.remove(retired)).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
        assertThat(work.consumer.read(opening.id())).isEmpty();
        assertThat(work.consumer.markRead(opening.id())).isEmpty();
        assertThat(work.consumer.consume(opening.id())).isEqualTo(ResultNoticeService.Receipt.INELIGIBLE);
        assertThat(work.consumer.read(uncertain)).isPresent();
        assertThat(eventReader().find(released.id())).contains(opening);
    }

    @Test void noticesRetentionSuppressesAfterReservationBeforeProviderHandoff() throws Exception {
        var attempt = fixture(3, 3, 2);
        results.finalizeSubmission(attempt.submission());
        releases.release(attempt.submission());
        var policy = new NoticeRetentionFixture(ownerId);
        var work = new NoticeMailFixture(attempt.attempt(), policy.guard);
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var event = work.score(1, 80, true);
        assertThat(work.consumer.consume(event)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        var command = policy.recipientRemoval();
        assertThat(afterMailReservation(work, () -> {
            assertThat(work.store.find(event).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.CLAIMED);
            assertThat(policy.service(work.clock).remove(command)).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
            assertThat(work.consumer.read(event)).isEmpty();
        })).containsExactly(ResultNoticeMail.State.CANCELLED);
        assertThat(work.sent).isEmpty();
        assertThat(work.mail.runDue(1)).isEmpty();
        assertThat(work.consumer.consume(event)).isEqualTo(ResultNoticeService.Receipt.INELIGIBLE);
    }

    @Test void noticesRetentionDoesNotBlockIndependentRecipientDuringRemoval() throws Exception {
        var annaName = username;
        var annaId = ownerId;
        var annaPolicy = new NoticeRetentionFixture(annaId);
        var annaFixture = fixture(3, 3, 2);
        var revision = results.finalizeSubmission(annaFixture.submission()).quizRevisionId();
        releases.release(annaFixture.submission());
        var anna = new NoticeMailFixture(annaFixture.attempt(), annaPolicy.guard);
        anna.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        anna.forwardDays(1);
        var annaEvent = anna.score(1, 80, true);
        assertThat(anna.consumer.consume(annaEvent)).isEqualTo(ResultNoticeService.Receipt.CREATED);

        username = "acceptance-" + UUID.randomUUID().toString().substring(0, 12);
        ownerId = user(username, true);
        grant(ownerId, "ATTEMPT_READ", "ATTEMPT_CREATE", "QUESTION_UPDATE", "QUIZ_MODERATE");
        authenticate(username);
        var peer = starts.start(command(revision, AnswerOrder.AUTHORED, "notice-peer-" + UUID.randomUUID()));
        var items = delivery.read(peer.attemptId()).form().items();
        for (int i = 0; i < items.size(); i++) {
            var item = items.get(i);
            responses.accept(new ResponseAcceptanceService.Command(peer.attemptId(), item.id(), i + 1,
                    CommandReceipt.Key.from("notice-peer-answer-" + UUID.randomUUID()), item.type(), input(item, true)));
        }
        var submitted = submissions.submit(new AttemptSubmissionService.Command(peer.attemptId(), items.size() + 1, true,
                CommandReceipt.Key.from("notice-peer-submit-" + UUID.randomUUID())));
        assertThat(results.finalizeSubmission(submitted.submissionId()).quizRevisionId()).isEqualTo(revision);
        releases.release(submitted.submissionId());
        var boris = new NoticeMailFixture(peer.attemptId(), context.getBean(ResultNoticeRetentionGuard.class), false);
        assertThat(boris.quiz).isEqualTo(anna.quiz);
        boris.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        boris.forwardDays(2);
        var borisEvent = boris.score(1, 85, true);
        assertThat(boris.consumer.consume(borisEvent)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        boris.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        username = annaName;
        ownerId = annaId;
        authenticate(username);

        var suppressing = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        try {
            assertThat(afterMailReservation(anna, () -> {
                observer().afterSql = (statement, connection) -> {
                    if (statement.stripLeading().startsWith("INSERT INTO result_notice_suppression")) {
                        suppressing.countDown();
                        await(finish);
                    }
                };
                var cleanup = executor.submit(() -> annaPolicy.service(anna.clock).remove(annaPolicy.recipientRemoval()));
                try {
                    await(suppressing);
                    assertThat(cleanup.isDone()).isFalse();
                    assertThat(boris.mail.runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
                    assertThat(boris.store.find(borisEvent).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.ACCEPTED);
                    assertThat(anna.store.find(annaEvent).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.CLAIMED);
                } finally { finish.countDown(); }
                try {
                    assertThat(cleanup.get(10, TimeUnit.SECONDS)).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(failure);
                } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failure) {
                    throw new AssertionError(failure);
                }
            })).containsExactly(ResultNoticeMail.State.CANCELLED);
        } finally {
            finish.countDown();
            executor.shutdownNow();
        }
        assertThat(anna.sent).isEmpty();
        assertThat(boris.sent).hasSize(1);
    }

    @Test void noticesRetentionReplaysCommittedHistoryAgainstOlderSnapshot(@org.junit.jupiter.api.io.TempDir java.nio.file.Path outside)
            throws Exception {
        var attempt = fixture(3, 3, 2);
        results.finalizeSubmission(attempt.submission());
        var released = releases.release(attempt.submission()).release();
        var live = new NoticeRetentionFixture(ownerId);
        var work = new NoticeMailFixture(attempt.attempt(), live.guard);
        work.consumer.consume(released.id());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var sent = work.score(1, 80, true);
        work.consumer.consume(sent);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        var pending = work.score(UUID.randomUUID(), 1, 85, true);
        assertThat(work.consumer.consume(pending)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        assertThat(work.store.find(pending).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.PENDING);
        assertThat(work.consumer.read(released.id())).isPresent();

        String snapshot = "notice_snapshot_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE " + snapshot);
        var archive = outside.resolve("committed-removals.json");
        var recipient = live.recipientRemoval();
        ResultNoticeRetention.Command diagnostic;
        try {
            // A committed pre-removal copy of the mutable notification facts, in a different catalog.
            sql.execute("CREATE TABLE " + snapshot + ".mail_attempt AS SELECT * FROM result_notice_mail_attempt");
            sql.execute("CREATE TABLE " + snapshot + ".mail AS SELECT id,state,claim_id,ended_at,suppressed,"
                    + "next_due,queue_deferred_at,queue_turn FROM result_notice_mail");
            work.forwardDays(90);
            var cleanup = live.service(work.clock);
            diagnostic = live.command(cleanup.preview(live.scope, null, 10).eligible().get(0));
            assertThat(cleanup.remove(diagnostic)).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
            assertThat(cleanup.remove(recipient)).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
            json.writeValue(archive.toFile(), List.of(live.store.change(diagnostic.id()).orElseThrow(),
                    live.store.change(recipient.id()).orElseThrow()));
            assertThat(count("result_notice_mail_attempt")).isZero();
            assertThat(work.consumer.read(released.id())).isEmpty();
            rc(() -> {
                sql.update("DELETE FROM result_notice_erasure");
                sql.update("DELETE FROM result_notice_suppression");
                sql.update("DELETE FROM result_notice_retention_scope");
                sql.update("INSERT INTO result_notice_mail_attempt SELECT * FROM " + snapshot + ".mail_attempt");
                sql.update("UPDATE result_notice_mail m JOIN " + snapshot + ".mail b ON m.id=b.id"
                        + " SET m.state=b.state,m.claim_id=b.claim_id,m.ended_at=b.ended_at,m.suppressed=b.suppressed,"
                        + "m.next_due=b.next_due,m.queue_deferred_at=b.queue_deferred_at,m.queue_turn=b.queue_turn");
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM result_notice_mail m JOIN " + snapshot
                        + ".mail b ON m.id=b.id AND m.state=b.state AND m.claim_id<=>b.claim_id AND m.ended_at<=>b.ended_at",
                        Integer.class)).isEqualTo(2);
                return null;
            });
        } finally { admin.execute("DROP DATABASE " + snapshot); }

        // New components and an independent manifest, with coverage initially missing.
        var restored = new NoticeRetentionFixture(live.scope);
        var history = json.readValue(archive.toFile(), new com.fasterxml.jackson.core.type.TypeReference<
                List<ResultNoticeRetention.Change>>() {});
        var window = new ResultNoticeRestoreControl.Window(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), restored.scope, 11, 13);
        restored.window = window;
        var restarted = new NoticeMailFixture(attempt.attempt(), restored.guard, false);
        restarted.time.set(work.clock.instant());
        restarted.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        var recovery = restored.service(restarted.clock);
        assertThatThrownBy(() -> restarted.consumer.read(released.id())).isInstanceOf(ResultEventException.class);
        assertThat(restarted.mail.runDue(1)).isEmpty();
        assertThat(restarted.store.find(pending).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.PENDING);
        assertThatThrownBy(() -> recovery.replay(restored.scope, window.restoreId(), 2))
                .isInstanceOf(ResultEventException.class);
        assertThat(count("result_notice_mail_attempt")).isOne();
        assertThat(count("result_notice_restore_checkpoint")).isZero();

        var unexpectedTarget = new ResultNoticeRetention.Target(ResultNoticeRetention.Kind.CLAIM_DETAIL,
                UUID.randomUUID(), diagnostic.target().reference(), diagnostic.target().version(), diagnostic.target().at());
        restored.history = List.of(new ResultNoticeRetention.Change(restored.command(unexpectedTarget),
                history.get(0).erasedAt()));
        assertThatThrownBy(() -> recovery.replay(restored.scope, window.restoreId(), 1))
                .isInstanceOf(ResultEventException.class);
        assertThat(count("result_notice_mail_attempt")).isOne();
        assertThat(count("result_notice_restore_checkpoint")).isZero();

        restored.history = history;
        assertThat(recovery.replay(restored.scope, window.restoreId(), 1)).isFalse();
        assertThatThrownBy(() -> restarted.consumer.read(released.id())).isInstanceOf(ResultEventException.class);
        assertThat(restored.service(restarted.clock).replay(restored.scope, window.restoreId(), 2)).isTrue();
        assertThat(recovery.replay(restored.scope, window.restoreId(), 2)).isTrue();
        assertThat(restarted.consumer.read(released.id())).isEmpty();
        assertThat(restarted.consumer.consume(released.id())).isEqualTo(ResultNoticeService.Receipt.INELIGIBLE);
        assertThat(restarted.mail.runDue(1)).isEmpty();
        assertThat(restarted.sent).isEmpty();
        assertThat(count("result_notice_mail_attempt")).isZero();
        assertThat(count("result_notice_suppression")).isOne();
        assertThat(restored.store.change(recipient.id())).contains(history.get(1));
        var progress = recovery.progress(recipient);
        assertThat(progress.replay()).isEqualTo(ResultNoticeRetention.Stage.COMPLETE);
        assertThat(progress.backup()).isEqualTo(ResultNoticeRetention.Stage.PENDING);
        assertThat(progress.backupDeadline()).isEqualTo(history.get(1).erasedAt().plus(30, java.time.temporal.ChronoUnit.DAYS));
        restored.window = new ResultNoticeRestoreControl.Window(window.restoreId(), window.snapshotId(), window.lineageId(),
                UUID.randomUUID(), window.scope(), window.after(), window.through());
        assertThatThrownBy(() -> restarted.consumer.read(released.id())).isInstanceOf(ResultEventException.class);
        assertThatThrownBy(() -> recovery.replay(restored.scope, window.restoreId(), 2)).isInstanceOf(ResultEventException.class);
    }

    @Test void noticesRetentionMigrationPreservesExistingPendingAndUnknownDeliveries() {
        var attempt = fixture(3, 3, 2);
        results.finalizeSubmission(attempt.submission());
        var released = releases.release(attempt.submission()).release();
        var work = new NoticeMailFixture(attempt.attempt());
        work.consumer.consume(released.id());
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var unknown = work.score(1, 78, true);
        assertThat(work.consumer.consume(unknown)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        work.outcome = ResultNoticeMail.Outcome.UNKNOWN;
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.UNKNOWN);
        var pending = work.score(UUID.randomUUID(), 1, 81, true);
        assertThat(work.consumer.consume(pending)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        var expectedUnknown = work.store.find(unknown).orElseThrow();
        var expectedPending = work.store.find(pending).orElseThrow();
        var expectedOpening = work.notices.find(released.id(), ownerId).orElseThrow();

        String previous = SCHEMA + "_notice_old";
        admin.execute("CREATE DATABASE " + previous + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        try {
            var flyway = org.flywaydb.core.Flyway.configure().dataSource(admin.getDataSource())
                    .defaultSchema(previous).locations("classpath:db/migration");
            flyway.target("214").load().migrate();
            for (var table : List.of("users", "result_notice", "result_notice_receipt", "result_notice_preferences",
                    "result_notice_mail_handoff")) {
                admin.update("INSERT INTO " + previous + "." + table + " SELECT * FROM " + SCHEMA + "." + table);
            }
            String columns = "id,event_id,recipient_id,target_id,channel,event_at,source_version,suppressed,state,"
                    + "next_due,retry_until,last_attempt_at,claim_id,ended_at,queue_deferred_at,queue_turn";
            admin.update("INSERT INTO " + previous + ".result_notice_mail (" + columns + ") SELECT "
                    + columns + " FROM " + SCHEMA + ".result_notice_mail");
            admin.update("INSERT INTO " + previous + ".result_notice_mail_attempt SELECT * FROM "
                    + SCHEMA + ".result_notice_mail_attempt");

            assertThat(flyway.target("215").load().migrate().migrationsExecuted).isOne();
            var restoreId = UUID.randomUUID();
            admin.update("INSERT INTO " + previous + ".result_notice_restore_checkpoint"
                    + " (restore_id,window_binding,applied_position) VALUES (UUID_TO_BIN(?),?,?)",
                    restoreId.toString(), "previous-restore-binding", 11);
            assertThat(flyway.target("216").load().migrate().migrationsExecuted).isOne();
            admin.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection -> {
                connection.setCatalog(previous);
                var jdbc = new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(
                        new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection, true));
                var reader = new JdbcResultNoticeRepository(jdbc);
                var queue = new JdbcResultNoticeMailRepository(jdbc);
                assertThat(reader.processed(released.id())).isTrue();
                assertThat(reader.find(released.id(), ownerId)).contains(expectedOpening);
                assertThat(queue.find(unknown)).contains(expectedUnknown);
                assertThat(queue.find(pending)).contains(expectedPending);
                var saved = new JdbcResultNoticeRetentionRepository(jdbc).checkpoint(restoreId).orElseThrow();
                assertThat(saved.position()).isEqualTo(11);
                assertThat(saved.binding()).isEqualTo("previous-restore-binding");
                assertThat(saved.cancellationCommand()).isNull();
                assertThat(saved.afterDelivery()).isNull();
                assertThat(jdbc.getJdbcTemplate().queryForList("SELECT outcome FROM result_notice_mail_attempt", String.class))
                        .containsExactly("UNKNOWN");
                assertThat(jdbc.getJdbcTemplate().queryForObject("SELECT COUNT(*) FROM result_notice_erasure", Integer.class))
                        .isZero();
                return null;
            });
        } finally { admin.execute("DROP DATABASE " + previous); }
    }

    @Test void noticesRetentionWaitsForDeliveryReconciliationWhenTheRestoredClaimNeverExisted() {
        var attempt = fixture(3, 3, 2);
        results.finalizeSubmission(attempt.submission());
        var release = releases.release(attempt.submission()).release();
        var live = new NoticeRetentionFixture(ownerId);
        var work = new NoticeMailFixture(attempt.attempt(), live.guard);
        assertThat(work.consumer.consume(release.id())).isEqualTo(ResultNoticeService.Receipt.CREATED);
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var event = work.score(1, 80, true);
        assertThat(work.consumer.consume(event)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        var pendingSnapshot = work.store.find(event).orElseThrow();
        assertThat(pendingSnapshot.state()).isEqualTo(ResultNoticeMail.State.PENDING);
        assertThat(count("result_notice_mail_attempt")).isZero();

        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        var reconciledDelivery = work.store.find(event).orElseThrow();
        assertThat(work.sent).hasSize(1);
        work.forwardDays(90);
        var cleanup = live.service(work.clock);
        var command = live.command(cleanup.preview(live.scope, null, 10).eligible().get(0));
        assertThat(command.target().kind()).isEqualTo(ResultNoticeRetention.Kind.CLAIM_DETAIL);
        assertThat(cleanup.remove(command)).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
        var detail = live.command(cleanup.preview(live.scope, null, 10).eligible().get(0));
        assertThat(detail.target().kind()).isEqualTo(ResultNoticeRetention.Kind.MAIL_DETAIL);
        assertThat(cleanup.remove(detail)).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
        var committed = live.store.change(command.id()).orElseThrow();
        var committedDetail = live.store.change(detail.id()).orElseThrow();

        // Only the mail row existed in the backup. Restore that captured row and discard the
        // later database receipt. The independently retained removal evidence remains available.
        rc(() -> {
            work.store.update(pendingSnapshot);
            sql.update("DELETE FROM result_notice_erasure WHERE command_id IN (UUID_TO_BIN(?),UUID_TO_BIN(?))",
                    command.id().toString(), detail.id().toString());
            return null;
        });
        var restored = new NoticeRetentionFixture(live.scope);
        restored.window = new ResultNoticeRestoreControl.Window(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), restored.scope, 10, 12);
        restored.history = List.of(committed, committedDetail);
        restored.absentCommands = Set.of(command.id(), detail.id());
        var restarted = new NoticeMailFixture(attempt.attempt(), restored.guard, false);
        restarted.time.set(work.clock.instant());
        restarted.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        var recovery = restored.service(restarted.clock);
        for (int attemptNumber = 0; attemptNumber < 2; attemptNumber++) {
            assertThat(recovery.replay(restored.scope, restored.window.restoreId(), 10)).isFalse();
            assertThat(restarted.restartedMail().runDue(1)).isEmpty();
        }
        assertThatThrownBy(() -> restarted.consumer.read(release.id())).isInstanceOf(ResultEventException.class);
        assertThat(recovery.progress(command).replay()).isEqualTo(ResultNoticeRetention.Stage.PENDING);
        assertThat(restarted.store.find(event)).contains(pendingSnapshot);
        assertThat(count("result_notice_restore_checkpoint")).isZero();
        assertThat(count("result_notice_mail_attempt")).isZero();
        assertThat(restored.store.change(command.id())).isEmpty();
        assertThat(restarted.sent).isEmpty();

        // Supply the original committed delivery result to simulate independent reconciliation.
        rc(() -> { restarted.store.update(reconciledDelivery); return null; });
        assertThat(recovery.replay(restored.scope, restored.window.restoreId(), 1)).isFalse();
        assertThat(restored.store.checkpoint(restored.window.restoreId()).orElseThrow().position()).isEqualTo(11);
        assertThat(restarted.store.find(event).orElseThrow().lastAttemptAt()).isEqualTo(reconciledDelivery.lastAttemptAt());
        rc(() -> {
            sql.update("UPDATE result_notice_mail SET ended_at=DATE_ADD(ended_at, INTERVAL 1 MICROSECOND)"
                    + " WHERE id=UUID_TO_BIN(?)", event.toString());
            return null;
        });
        assertThat(recovery.replay(restored.scope, restored.window.restoreId(), 10)).isFalse();
        assertThat(restored.store.change(detail.id())).isEmpty();
        assertThat(restarted.store.find(event).orElseThrow().lastAttemptAt()).isEqualTo(reconciledDelivery.lastAttemptAt());

        rc(() -> { restarted.store.update(reconciledDelivery); return null; });
        assertThat(recovery.replay(restored.scope, restored.window.restoreId(), 10)).isTrue();
        assertThat(recovery.replay(restored.scope, restored.window.restoreId(), 10)).isTrue();
        assertThat(restarted.store.find(event).orElseThrow().lastAttemptAt()).isNull();
        assertThat(restored.store.change(detail.id())).contains(committedDetail);
        assertThat(restarted.consumer.read(release.id())).isPresent();
        assertThat(restarted.mail.runDue(1)).isEmpty();
        assertThat(restarted.sent).isEmpty();
        assertThat(restored.store.change(command.id())).contains(committed);
        assertThat(count("result_notice_suppression")).isZero();
    }

    @ParameterizedTest
    @CsvSource({"CLAIM_DETAIL,false", "MAIL_DETAIL,false", "CLAIM_DETAIL,true", "MAIL_DETAIL,true"})
    void noticesRetentionRestoresDiagnosticsWithoutReopeningAutomaticOrUsedManualAttempts(
            ResultNoticeRetention.Kind kind, boolean manualUsed) {
        var attempt = fixture(3, 3, 2);
        results.finalizeSubmission(attempt.submission());
        var release = releases.release(attempt.submission()).release();
        var live = new NoticeRetentionFixture(ownerId);
        var work = new NoticeMailFixture(attempt.attempt(), live.guard);
        assertThat(work.consumer.consume(release.id())).isEqualTo(ResultNoticeService.Receipt.CREATED);
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var event = work.score(1, 80, true);
        assertThat(work.consumer.consume(event)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        for (int day = 0; day < 8; day++) {
            assertThat(work.mail.runDue(1)).containsExactly(day == 7
                    ? ResultNoticeMail.State.EXHAUSTED : ResultNoticeMail.State.PENDING);
            if (day < 7) work.forwardDays(1);
        }
        assertThat(work.sent).hasSize(8);
        assertThat(work.store.manualActor(event)).isEmpty();
        grant(ownerId, "RESULT_NOTICE_MAIL_RETRY");
        sql.update("INSERT INTO result_notice_operator_quiz VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?))",
                ownerId.toString(), quizId.toString());
        if (manualUsed) {
            assertThat(work.mail.manualRetry(event)).isEqualTo(ResultNoticeMail.State.MANUAL_FAILED);
            assertThat(work.sent).hasSize(9);
        }
        var manualReceipt = work.store.manualActor(event);
        assertThat(manualReceipt).isEqualTo(manualUsed ? Optional.of(ownerId) : Optional.empty());
        var snapshot = work.store.find(event).orElseThrow();
        var cleanup = live.service(work.clock);
        work.forwardDays(90);
        if (kind == ResultNoticeRetention.Kind.MAIL_DETAIL) {
            for (int claim = 0; claim < work.sent.size(); claim++) {
                var detail = cleanup.preview(live.scope, null, 1).eligible().get(0);
                assertThat(detail.kind()).isEqualTo(ResultNoticeRetention.Kind.CLAIM_DETAIL);
                assertThat(cleanup.remove(live.command(detail))).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
            }
        }
        var target = cleanup.preview(live.scope, null, 1).eligible().get(0);
        assertThat(target.kind()).isEqualTo(kind);
        var command = live.command(target);

        String backup = "notice_exhausted_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE " + backup);
        ResultNoticeRetention.Change committed;
        try {
            sql.execute("CREATE TABLE " + backup + ".mail_attempt AS SELECT * FROM result_notice_mail_attempt");
            assertThat(cleanup.remove(command)).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
            committed = live.store.change(command.id()).orElseThrow();
            assertThat(live.store.absent(command)).isTrue();
            rc(() -> {
                work.store.update(snapshot);
                sql.update("DELETE FROM result_notice_erasure WHERE command_id=UUID_TO_BIN(?)", command.id().toString());
                if (kind == ResultNoticeRetention.Kind.CLAIM_DETAIL) {
                    assertThat(sql.update("INSERT INTO result_notice_mail_attempt SELECT * FROM " + backup
                            + ".mail_attempt WHERE claim_id=UUID_TO_BIN(?)", target.id().toString())).isOne();
                }
                return null;
            });
        } finally { admin.execute("DROP DATABASE " + backup); }

        var restored = new NoticeRetentionFixture(live.scope);
        var window = new ResultNoticeRestoreControl.Window(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), restored.scope, 10, 11);
        restored.window = window;
        restored.history = List.of(committed);
        var restarted = new NoticeMailFixture(attempt.attempt(), restored.guard, false);
        restarted.time.set(work.clock.instant());
        var recovery = restored.service(restarted.clock);
        assertThat(restored.store.matches(command)).isTrue();
        if (!manualUsed) {
            assertThat(recovery.replay(restored.scope, window.restoreId(), 1)).isFalse();
            assertThat(recovery.progress(command).replay()).isEqualTo(ResultNoticeRetention.Stage.PENDING);
            assertThat(restored.store.checkpoint(window.restoreId())).isEmpty();
            assertThat(restored.store.change(command.id())).isEmpty();
            assertThat(restored.store.matches(command)).isTrue();
            assertThatThrownBy(() -> restarted.consumer.read(release.id()))
                    .isInstanceOfSatisfying(ResultEventException.class,
                            ex -> assertThat(ex.reason()).isEqualTo(ResultEventException.Reason.UNAVAILABLE));
            assertThatThrownBy(() -> restarted.mail.manualRetry(event))
                    .isInstanceOfSatisfying(ResultEventException.class,
                            ex -> assertThat(ex.reason()).isEqualTo(ResultEventException.Reason.UNAVAILABLE));
        }
        assertThat(restarted.mail.runDue(1)).isEmpty();
        assertThat(restarted.sent).isEmpty();

        // Reconciliation certifies the restored delivery and the original single-use receipt (or its absence).
        restored.reconciledWindows = Set.of(window);
        assertThat(recovery.replay(restored.scope, window.restoreId(), 1)).isTrue();
        assertThat(recovery.replay(restored.scope, window.restoreId(), 1)).isTrue();
        assertThat(restored.store.change(command.id())).contains(committed);
        assertThat(restored.store.absent(command)).isTrue();
        assertThat(restarted.consumer.read(release.id())).isPresent();
        assertThat(restarted.store.find(event).orElseThrow()).satisfies(delivery -> {
            assertThat(delivery.state()).isEqualTo(snapshot.state());
            assertThat(delivery.endedAt()).isEqualTo(snapshot.endedAt());
            assertThat(delivery.nextDue()).isNull();
        });
        assertThat(restarted.store.manualActor(event)).isEqualTo(manualReceipt);
        assertThat(restarted.mail.runDue(1)).isEmpty();
        assertThat(restarted.sent).isEmpty();
        assertThat(restarted.mail.manualRetry(event)).isEqualTo(ResultNoticeMail.State.MANUAL_FAILED);
        assertThat(restarted.restartedMail().manualRetry(event)).isEqualTo(ResultNoticeMail.State.MANUAL_FAILED);
        assertThat(restarted.sent).hasSize(manualUsed ? 0 : 1);
        assertThat(restarted.store.manualActor(event)).contains(ownerId);
        assertThat(count("result_notice_manual_mail")).isOne();
    }

    @ParameterizedTest
    @CsvSource({"CLAIM_DETAIL,true", "MAIL_DETAIL,true", "CLAIM_DETAIL,false", "MAIL_DETAIL,false"})
    void noticesRetentionReplaysHistoricalErasureAfterLaterDeliveryTransition(
            ResultNoticeRetention.Kind kind, boolean acceptedManually) {
        var attempt = fixture(3, 3, 2);
        results.finalizeSubmission(attempt.submission());
        var release = releases.release(attempt.submission()).release();
        var live = new NoticeRetentionFixture(ownerId);
        var work = new NoticeMailFixture(attempt.attempt(), live.guard);
        assertThat(work.consumer.consume(release.id())).isEqualTo(ResultNoticeService.Receipt.CREATED);
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var event = work.score(1, 80, true);
        assertThat(work.consumer.consume(event)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        for (int day = 0; day < 8; day++) {
            if (day > 0) work.forwardDays(1);
            work.mail.runDue(1);
        }
        assertThat(work.sent).hasSize(8);
        var exhausted = work.store.find(event).orElseThrow();
        assertThat(exhausted.state()).isEqualTo(ResultNoticeMail.State.EXHAUSTED);
        assertThat(work.store.manualActor(event)).isEmpty();
        grant(ownerId, "RESULT_NOTICE_MAIL_RETRY");
        sql.update("INSERT INTO result_notice_operator_quiz VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?))",
                ownerId.toString(), quizId.toString());

        work.forwardDays(90);
        var cleanup = live.service(work.clock);
        if (kind == ResultNoticeRetention.Kind.MAIL_DETAIL) {
            for (int claim = 0; claim < 8; claim++) {
                var detail = cleanup.preview(live.scope, null, 1).eligible().get(0);
                assertThat(detail.kind()).isEqualTo(ResultNoticeRetention.Kind.CLAIM_DETAIL);
                assertThat(cleanup.remove(live.command(detail))).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
            }
        }
        var target = cleanup.preview(live.scope, null, 1).eligible().get(0);
        assertThat(target.kind()).isEqualTo(kind);
        var command = live.command(target);
        String claimIds = "SELECT BIN_TO_UUID(claim_id) FROM result_notice_mail_attempt"
                + " WHERE mail_id=UUID_TO_BIN(?) ORDER BY claim_id";
        String backup = "notice_successor_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE " + backup);
        ResultNoticeRetention.Change committed;
        ResultNoticeMail successor;
        List<String> survivingClaims;
        try {
            sql.execute("CREATE TABLE " + backup + ".mail_attempt AS SELECT * FROM result_notice_mail_attempt");
            assertThat(cleanup.remove(command)).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
            committed = live.store.change(command.id()).orElseThrow();
            assertThat(live.store.absent(command)).isTrue();

            work.forwardDays(1);
            if (acceptedManually) {
                work.outcome = ResultNoticeMail.Outcome.ACCEPTED;
                assertThat(work.mail.manualRetry(event)).isEqualTo(ResultNoticeMail.State.ACCEPTED);
                assertThat(work.sent).hasSize(9);
            } else {
                work.mail.setPreference(ResultNoticeMail.Channel.SCORE, false);
                assertThat(work.sent).hasSize(8);
            }
            successor = work.store.find(event).orElseThrow();
            assertThat(successor.state()).isEqualTo(acceptedManually
                    ? ResultNoticeMail.State.ACCEPTED : ResultNoticeMail.State.CANCELLED);
            assertThat(successor.endedAt()).isAfter(committed.erasedAt());
            survivingClaims = sql.queryForList(claimIds, String.class, event.toString());
            assertThat(survivingClaims).doesNotContain(target.id().toString());

            // Reconcile the committed successor in a restore that predates the erasure.
            // Its manual receipt and new claims are already present. An old claim can still need replay.
            rc(() -> {
                sql.update("DELETE FROM result_notice_erasure WHERE command_id=UUID_TO_BIN(?)", command.id().toString());
                if (kind == ResultNoticeRetention.Kind.CLAIM_DETAIL) {
                    assertThat(sql.update("INSERT INTO result_notice_mail_attempt SELECT * FROM " + backup
                            + ".mail_attempt WHERE claim_id=UUID_TO_BIN(?)", target.id().toString())).isOne();
                }
                return null;
            });
        } finally { admin.execute("DROP DATABASE " + backup); }

        var restored = new NoticeRetentionFixture(live.scope);
        var window = new ResultNoticeRestoreControl.Window(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), restored.scope, 10, 11);
        restored.window = window;
        restored.history = List.of(committed);
        var restarted = new NoticeMailFixture(attempt.attempt(), restored.guard, false);
        restarted.time.set(work.clock.instant());
        var recovery = restored.service(restarted.clock);
        assertThat(recovery.replay(restored.scope, window.restoreId(), 1)).isFalse();
        assertThat(recovery.progress(command).replay()).isEqualTo(ResultNoticeRetention.Stage.PENDING);
        assertThat(restored.store.checkpoint(window.restoreId())).isEmpty();
        assertThat(restored.store.change(command.id())).isEmpty();
        assertThatThrownBy(() -> restarted.consumer.read(release.id()))
                .isInstanceOfSatisfying(ResultEventException.class,
                        ex -> assertThat(ex.reason()).isEqualTo(ResultEventException.Reason.UNAVAILABLE));

        restored.reconciledWindows = Set.of(window);
        assertThat(recovery.replay(restored.scope, window.restoreId(), 1)).isFalse();
        var proof = new ResultNoticeRestoreControl.DiagnosticSuccessor(successor.eventId(), successor.state(),
                successor.endedAt(), successor.lastAttemptAt(), successor.retryUntil(), successor.suppressed(), acceptedManually);
        restored.diagnosticSuccessors = Map.of(committed, proof);

        rc(() -> {
            if (kind == ResultNoticeRetention.Kind.CLAIM_DETAIL) {
                sql.update("UPDATE result_notice_mail SET ended_at=DATE_ADD(ended_at, INTERVAL 1 MICROSECOND)"
                        + " WHERE id=UUID_TO_BIN(?)", event.toString());
            } else {
                sql.update("UPDATE result_notice_mail SET last_attempt_at=? WHERE id=UUID_TO_BIN(?)",
                        java.time.LocalDateTime.ofInstant(exhausted.lastAttemptAt(), ZoneOffset.UTC), event.toString());
            }
            return null;
        });
        assertThat(recovery.replay(restored.scope, window.restoreId(), 1)).isFalse();
        assertThat(restored.store.checkpoint(window.restoreId())).isEmpty();
        assertThat(restored.store.change(command.id())).isEmpty();

        // The historical time is also a mismatch when the independent history proves a successor.
        rc(() -> {
            restarted.store.update(successor);
            sql.update("UPDATE result_notice_mail SET ended_at=? WHERE id=UUID_TO_BIN(?)",
                    java.time.LocalDateTime.ofInstant(target.at(), ZoneOffset.UTC), event.toString());
            return null;
        });
        restored.reconciledWindows = Set.of();
        assertThat(recovery.replay(restored.scope, window.restoreId(), 1)).isFalse();
        restored.reconciledWindows = Set.of(window);
        assertThat(recovery.replay(restored.scope, window.restoreId(), 1)).isFalse();
        assertThat(restored.service(restarted.clock).replay(restored.scope, window.restoreId(), 1)).isFalse();
        assertThat(restored.store.checkpoint(window.restoreId())).isEmpty();
        assertThat(restored.store.change(command.id())).isEmpty();
        assertThatThrownBy(() -> restarted.consumer.read(release.id()))
                .isInstanceOfSatisfying(ResultEventException.class,
                        ex -> assertThat(ex.reason()).isEqualTo(ResultEventException.Reason.UNAVAILABLE));
        rc(() -> { restarted.store.update(successor); return null; });

        if (kind == ResultNoticeRetention.Kind.CLAIM_DETAIL && acceptedManually) {
            var reached = new AtomicBoolean();
            observer().afterSql = (statement, connection) -> {
                if (statement.stripLeading().startsWith("INSERT INTO result_notice_restore_checkpoint")) {
                    reached.set(true);
                    throw new SQLException("fixture historical replay checkpoint write failed", "08006");
                }
            };
            try {
                assertThatThrownBy(() -> recovery.replay(restored.scope, window.restoreId(), 1))
                        .isInstanceOf(ResultEventException.class);
            } finally { observer().reset(); }
            assertThat(reached).isTrue();
            assertThat(restored.store.absent(command)).isFalse();
            assertThat(restored.store.checkpoint(window.restoreId())).isEmpty();
            assertThat(restored.store.change(command.id())).isEmpty();
        }
        assertThat(recovery.replay(restored.scope, window.restoreId(), 1)).isTrue();
        assertThat(restored.service(restarted.clock).replay(restored.scope, window.restoreId(), 1)).isTrue();
        assertThat(restored.store.change(command.id())).contains(committed);
        assertThat(restarted.store.find(event)).contains(successor);
        assertThat(sql.queryForList(claimIds, String.class, event.toString())).containsExactlyElementsOf(survivingClaims);
        assertThat(restarted.store.manualActor(event)).isEqualTo(acceptedManually ? Optional.of(ownerId) : Optional.empty());
        assertThat(recovery.preview(restored.scope, null, 1).eligible()).isEmpty();
        assertThat(restarted.consumer.read(release.id())).isPresent();
        assertThat(restarted.mail.runDue(1)).isEmpty();
        assertThat(restarted.mail.manualRetry(event)).isEqualTo(successor.state());
        assertThat(restarted.sent).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = ResultNoticeRetention.Kind.class, names = {"CLAIM_DETAIL", "MAIL_DETAIL"})
    void noticesCleanupPreservesDiagnosticsWhenAttemptFollowsRecordedCompletion(ResultNoticeRetention.Kind kind) {
        var attempt = fixture(3, 3, 2);
        results.finalizeSubmission(attempt.submission());
        releases.release(attempt.submission());
        var work = new NoticeMailFixture(attempt.attempt());
        var policy = new NoticeRetentionFixture(ownerId);
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var event = work.score(1, 80, true);
        assertThat(work.consumer.consume(event)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        var completed = work.store.find(event).orElseThrow();
        assertThat(completed.lastAttemptAt()).isEqualTo(completed.endedAt());

        var retention = policy.service(work.clock);
        work.forwardDays(90);
        if (kind == ResultNoticeRetention.Kind.MAIL_DETAIL) {
            var claim = retention.preview(policy.scope, null, 1).eligible().get(0);
            assertThat(retention.remove(policy.command(claim))).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
        }
        var target = retention.preview(policy.scope, null, 1).eligible().get(0);
        assertThat(target.kind()).isEqualTo(kind);
        var invalidEnd = completed.endedAt().minusSeconds(1);
        var mismatched = policy.command(new ResultNoticeRetention.Target(kind, target.id(), target.reference(),
                target.version(), invalidEnd));
        rc(() -> {
            sql.update("UPDATE result_notice_mail SET ended_at=? WHERE id=UUID_TO_BIN(?)",
                    java.time.LocalDateTime.ofInstant(invalidEnd, ZoneOffset.UTC), event.toString());
            return null;
        });

        assertThat(retention.preview(policy.scope, null, 1).eligible()).isEmpty();
        assertThat(retention.eligible(policy.scope, mismatched.target())).isFalse();
        assertThat(retention.remove(mismatched)).isEqualTo(ResultNoticeRetention.Outcome.PENDING);
        assertThat(policy.store.change(mismatched.id())).isEmpty();
        assertThat(work.mail.clearExpiredDiagnostics(5)).isZero();
        assertThat(policy.store.absent(mismatched)).isFalse();
        assertThat(work.store.find(event).orElseThrow().lastAttemptAt()).isEqualTo(completed.lastAttemptAt());

        rc(() -> { work.store.update(completed); return null; });
        assertThat(retention.eligible(policy.scope, target)).isTrue();
        assertThat(retention.remove(policy.command(target))).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
    }

    @Test void noticesRetentionTemporaryRestrictionsLetReadyMailProgressAcrossRestart() {
        var attempt = fixture(3, 3, 2);
        results.finalizeSubmission(attempt.submission());
        releases.release(attempt.submission());
        var policy = new NoticeRetentionFixture(ownerId);
        var work = new NoticeMailFixture(attempt.attempt(), policy.guard);
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var first = work.score(1, 30, true);
        assertThat(work.consumer.consume(first)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.PENDING);
        work.forwardDays(1);
        work.unavailableScoreGroups.add(work.resultGroup);
        assertThat(work.mail.runDue(1)).isEmpty();
        work.unavailableScoreGroups.clear();
        var reservation = work.store.find(first).orElseThrow();
        assertThat(reservation.state()).isEqualTo(ResultNoticeMail.State.CLAIMED);
        assertThat(reservation.retryUntil()).isNotNull();

        work.time.updateAndGet(at -> at.plusSeconds(1));
        var second = work.score(UUID.randomUUID(), 1, 40, true);
        assertThat(work.consumer.consume(second)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        var pending = work.store.find(second).orElseThrow();
        work.time.updateAndGet(at -> at.plusSeconds(1));
        var ready = work.score(UUID.randomUUID(), 1, 80, true);
        assertThat(work.consumer.consume(ready)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        policy.withheldEvents = Set.of(first, second);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        assertThat(work.mail.runDue(1)).isEmpty();
        assertThat(work.store.find(ready).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.PENDING);
        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.store.find(ready).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.ACCEPTED);
        assertThat(work.store.find(first)).contains(reservation);
        assertThat(work.store.find(second)).contains(pending);
        assertThat(work.sent).extracting(ResultNoticeMailGateway.Message::body)
                .satisfiesExactly(initial -> assertThat(initial).contains("30/100"),
                        unrelated -> assertThat(unrelated).contains("80/100"));
        assertThatThrownBy(() -> work.consumer.read(first)).isInstanceOf(ResultEventException.class);
        policy.withheldEvents = Set.of();
        assertThat(work.restartedMail().runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        assertThat(sql.queryForList("""
                SELECT BIN_TO_UUID(claim_id) FROM result_notice_mail_attempt
                WHERE mail_id=UUID_TO_BIN(?) AND outcome='ACCEPTED'
                """, String.class, first.toString())).containsExactly(reservation.claimId().toString());
    }

    @ParameterizedTest
    @EnumSource(value = ResultNoticeRetention.Kind.class, names = {"NOTICE", "RECIPIENT"})
    void noticesRetentionClosesKnownDeliveryAndKeepsUnresolvedHandoffs(ResultNoticeRetention.Kind kind) {
        var attempt = fixture(3, 3, 2);
        results.finalizeSubmission(attempt.submission());
        releases.release(attempt.submission());
        var policy = new NoticeRetentionFixture(ownerId);
        var work = new NoticeMailFixture(attempt.attempt(), policy.guard);
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var pending = work.score(1, 50, true);
        assertThat(work.consumer.consume(pending)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.PENDING);
        var ambiguous = work.score(UUID.randomUUID(), 1, 60, true);
        assertThat(work.consumer.consume(ambiguous)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        work.outcome = ResultNoticeMail.Outcome.UNKNOWN;
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.UNKNOWN);
        var unknown = work.store.find(ambiguous).orElseThrow();
        var sending = work.score(UUID.randomUUID(), 1, 75, true);
        assertThat(work.consumer.consume(sending)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        var reached = new AtomicBoolean();
        observer().beforeSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("UPDATE result_notice_mail_attempt SET outcome=")) {
                reached.set(true);
                throw new SQLException("fixture outcome persistence unavailable", "08006");
            }
        };
        try { assertThat(work.mail.runDue(1)).isEmpty(); }
        finally { observer().reset(); }
        assertThat(reached).isTrue();
        var handedOff = work.store.find(sending).orElseThrow();
        assertThat(handedOff.state()).isEqualTo(ResultNoticeMail.State.SENDING);

        var notice = work.consumer.read(pending).orElseThrow();
        var command = kind == ResultNoticeRetention.Kind.RECIPIENT ? policy.recipientRemoval()
                : policy.command(new ResultNoticeRetention.Target(kind, pending, notice.targetId(), 1, notice.occurredAt()));
        var retention = policy.service(work.clock);
        var suppressedAt = work.clock.instant();
        var cancelledThenFailed = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("SET m.state='CANCELLED',m.suppressed=TRUE")) {
                cancelledThenFailed.set(true);
                throw new SQLException("fixture persistence failure after delivery cancellation", "08006");
            }
        };
        try {
            assertThatThrownBy(() -> retention.remove(command)).isInstanceOf(ResultEventException.class);
        } finally { observer().reset(); }
        assertThat(cancelledThenFailed).isTrue();
        assertThat(work.store.find(pending).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.PENDING);
        assertThat(policy.store.change(command.id())).isEmpty();
        assertThat(count("result_notice_suppression")).isZero();
        assertThat(retention.remove(command)).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
        assertThat(work.store.find(pending).orElseThrow()).satisfies(delivery -> {
            assertThat(delivery.state()).isEqualTo(ResultNoticeMail.State.CANCELLED);
            assertThat(delivery.endedAt()).isEqualTo(suppressedAt);
            assertThat(delivery.nextDue()).isNull();
        });
        work.forwardDays(89);
        assertThat(retention.preview(policy.scope, null, 10).eligible()).isEmpty();
        work.forwardDays(1);
        var eligible = retention.preview(policy.scope, null, 10).eligible();
        assertThat(eligible).singleElement().satisfies(target -> {
            assertThat(target.kind()).isEqualTo(ResultNoticeRetention.Kind.CLAIM_DETAIL);
            assertThat(target.reference()).isEqualTo(pending);
        });
        assertThat(retention.remove(policy.command(eligible.get(0)))).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
        assertThat(work.mail.runDue(1)).isEmpty();
        assertThat(work.sent).hasSize(3);
        assertThat(work.store.find(ambiguous)).contains(unknown);
        assertThat(work.store.find(sending)).contains(handedOff);
        assertThat(sql.queryForList("SELECT outcome FROM result_notice_mail_attempt", String.class))
                .containsExactlyInAnyOrder("UNKNOWN", "SENDING");
        if (kind == ResultNoticeRetention.Kind.RECIPIENT) {
            work.outcome = ResultNoticeMail.Outcome.TEMPORARY_FAILURE;
            assertThat(work.restartedMail().reconcile(ambiguous)).isEqualTo(ResultNoticeMail.State.CANCELLED);
            assertThat(work.reconciled).containsExactly(unknown.claimId());
            assertThat(work.mail.runDue(1)).isEmpty();
            assertThat(work.sent).hasSize(3);
        }
    }

    @Test void noticesRetentionClosesLargeRecipientQueueInBoundedPages() {
        var attempt = fixture(3, 3, 2);
        results.finalizeSubmission(attempt.submission());
        releases.release(attempt.submission());
        var policy = new NoticeRetentionFixture(ownerId);
        var work = new NoticeMailFixture(attempt.attempt(), policy.guard);
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        for (int i = 0; i < 103; i++) {
            var event = work.score(UUID.randomUUID(), 1, 80, true);
            assertThat(work.consumer.consume(event)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        }

        var retention = policy.service(work.clock);
        var command = policy.recipientRemoval();
        assertThatThrownBy(() -> retention.closeSuppressed(command, null, 100)).isInstanceOf(ResultEventException.class);
        assertThat(retention.remove(command)).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
        assertThatThrownBy(() -> retention.closeSuppressed(policy.recipientRemoval(), null, 100))
                .isInstanceOf(ResultEventException.class);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM result_notice_mail WHERE state='CANCELLED'", Integer.class))
                .isEqualTo(100);
        assertThat(work.restartedMail().runDue(1)).isEmpty();
        work.forwardDays(1);
        var first = retention.closeSuppressed(command, null, 100);
        assertThat(first.cancelled()).isZero();
        assertThat(first.nextDelivery()).isNotNull();
        var last = policy.service(work.clock).closeSuppressed(command, first.nextDelivery(), 100);
        assertThat(last.cancelled()).isEqualTo(3);
        assertThat(last.nextDelivery()).isNull();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM result_notice_mail WHERE state='CANCELLED'", Integer.class))
                .isEqualTo(103);
        assertThat(sql.queryForObject("SELECT COUNT(DISTINCT ended_at) FROM result_notice_mail", Integer.class)).isOne();
        assertThat(retention.closeSuppressed(command, first.nextDelivery(), 100).cancelled()).isZero();
        assertThat(work.sent).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = ResultNoticeRetention.Kind.class, names = {"NOTICE", "CLAIM_DETAIL"})
    void noticesRetentionRejectsSubMicrosecondTargetsBeforeExecutingSql(ResultNoticeRetention.Kind kind) {
        var operation = UUID.randomUUID();
        var reference = UUID.randomUUID();
        var at = Instant.parse("2026-12-01T12:00:00.123456Z");
        observer().reset();
        assertThatThrownBy(() -> new ResultNoticeRetention.Target(kind, operation, reference, 1, at.plusNanos(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(observer().selects).isEmpty();
        assertThat(new ResultNoticeRetention.Target(kind, operation, reference, 1, at).at()).isEqualTo(at);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void noticesRetentionDeliveryNeedsIndependentEvidenceEvenWhenErasureReplayCompletes(boolean unrelatedErasure) {
        var attempt = fixture(3, 3, 2);
        results.finalizeSubmission(attempt.submission());
        var release = releases.release(attempt.submission()).release();
        var live = new NoticeRetentionFixture(ownerId);
        var work = new NoticeMailFixture(attempt.attempt(), live.guard);
        assertThat(work.consumer.consume(release.id())).isEqualTo(ResultNoticeService.Receipt.CREATED);
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var uncertainEvent = work.score(1, 70, true);
        assertThat(work.consumer.consume(uncertainEvent)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        work.outcome = ResultNoticeMail.Outcome.UNKNOWN;
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.UNKNOWN);
        var unresolved = work.store.find(uncertainEvent).orElseThrow();
        var event = work.score(UUID.randomUUID(), 1, 80, true);
        assertThat(work.consumer.consume(event)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        var pendingSnapshot = work.store.find(event).orElseThrow();
        assertThat(pendingSnapshot.state()).isEqualTo(ResultNoticeMail.State.PENDING);
        assertThat(count("result_notice_mail_attempt")).isOne();

        work.forwardDays(1);
        work.outcome = ResultNoticeMail.Outcome.ACCEPTED;
        assertThat(work.mail.runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
        var accepted = work.store.find(event).orElseThrow();
        assertThat(work.sent).hasSize(2);
        List<ResultNoticeRetention.Change> history = List.of();
        if (unrelatedErasure) {
            var opening = eventReader().find(release.id()).orElseThrow();
            var removal = live.command(new ResultNoticeRetention.Target(ResultNoticeRetention.Kind.NOTICE,
                    opening.id(), opening.targetId(), 1, opening.occurredAt()));
            assertThat(live.service(work.clock).remove(removal)).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
            history = List.of(live.store.change(removal.id()).orElseThrow());
        }
        assertThat(count("result_notice_erasure")).isEqualTo(unrelatedErasure ? 1 : 0);

        String deliveryEvidence = "notice_delivered_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE " + deliveryEvidence);
        try {
            sql.execute("CREATE TABLE " + deliveryEvidence + ".claim AS SELECT * FROM result_notice_mail_attempt");
            rc(() -> {
                work.store.update(pendingSnapshot);
                sql.update("DELETE FROM result_notice_mail_attempt WHERE mail_id=UUID_TO_BIN(?)", event.toString());
                sql.update("DELETE FROM result_notice_erasure");
                sql.update("DELETE FROM result_notice_suppression");
                return null;
            });
            var restored = new NoticeRetentionFixture(live.scope);
            var window = new ResultNoticeRestoreControl.Window(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                    UUID.randomUUID(), restored.scope, 5, 5 + history.size());
            restored.window = window;
            restored.history = history;
            var restarted = new NoticeMailFixture(attempt.attempt(), restored.guard, false);
            restarted.time.set(work.clock.instant());
            restarted.outcome = ResultNoticeMail.Outcome.ACCEPTED;
            var recovery = restored.service(restarted.clock);
            assertThat(recovery.replay(restored.scope, window.restoreId(), 10)).isTrue();
            assertThat(recovery.replay(restored.scope, window.restoreId(), 10)).isTrue();
            assertThat(restored.store.checkpoint(window.restoreId()).orElseThrow().position()).isEqualTo(window.through());
            assertThat(restarted.consumer.read(release.id()).isPresent()).isEqualTo(!unrelatedErasure);
            assertThat(restarted.mail.runDue(1)).isEmpty();
            assertThat(restarted.mail.reconcile(uncertainEvent)).isEqualTo(ResultNoticeMail.State.ACCEPTED);
            assertThat(restarted.reconciled).containsExactly(unresolved.claimId());
            assertThat(restarted.sent).isEmpty();

            // Coverage for a different evidence window cannot reopen this restored delivery.
            restored.reconciledWindows = Set.of(new ResultNoticeRestoreControl.Window(window.restoreId(), window.snapshotId(),
                    window.lineageId(), UUID.randomUUID(), window.scope(), window.after(), window.through()));
            assertThat(restarted.restartedMail().runDue(1)).isEmpty();
            assertThat(restarted.store.find(event)).contains(pendingSnapshot);
            assertThat(restarted.sent).isEmpty();
            assertThat(count("result_notice_mail_attempt")).isOne();

            // Bring over the original committed outcome before attesting to the restored queue.
            rc(() -> {
                restarted.store.update(accepted);
                sql.update("INSERT INTO result_notice_mail_attempt SELECT * FROM " + deliveryEvidence + ".claim"
                        + " WHERE mail_id=UUID_TO_BIN(?)", event.toString());
                return null;
            });
            restored.reconciledWindows = Set.of(window);
            var newEvent = restarted.score(UUID.randomUUID(), 1, 90, true);
            assertThat(restarted.consumer.consume(newEvent)).isEqualTo(ResultNoticeService.Receipt.CREATED);
            assertThat(restarted.mail.runDue(1)).containsExactly(ResultNoticeMail.State.ACCEPTED);
            assertThat(restarted.restartedMail().runDue(1)).isEmpty();
            assertThat(restarted.store.find(event)).contains(accepted);
            assertThat(count("result_notice_mail_attempt")).isEqualTo(3);
            assertThat(restarted.sent).singleElement().satisfies(message -> assertThat(message.body()).contains("90/100"));
        } finally { admin.execute("DROP DATABASE " + deliveryEvidence); }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void noticesRetentionRestoresAllCancellationPagesBeforeDependentDiagnostics(boolean previousCheckpoint) {
        var attempt = fixture(3, 3, 2);
        results.finalizeSubmission(attempt.submission());
        releases.release(attempt.submission());
        var live = new NoticeRetentionFixture(ownerId);
        var work = new NoticeMailFixture(attempt.attempt(), live.guard);
        work.mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        work.forwardDays(1);
        var deliveries = new ArrayList<UUID>();
        for (int i = 0; i < 101; i++) {
            var event = work.score(UUID.randomUUID(), 1, 80, true);
            assertThat(work.consumer.consume(event)).isEqualTo(ResultNoticeService.Receipt.CREATED);
            deliveries.add(event);
        }
        assertThat(work.mail.runDue(101)).hasSize(101).containsOnly(ResultNoticeMail.State.PENDING);
        deliveries.sort(Comparator.comparing(UUID::toString));
        var last = deliveries.get(100);
        var previous = deliveries.get(99);
        var removal = live.recipientRemoval();
        var retention = live.service(work.clock);
        String snapshot = "notice_pages_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE " + snapshot);
        ResultNoticeRetention.Command diagnostic;
        List<ResultNoticeRetention.Change> history;
        try {
            sql.execute("CREATE TABLE " + snapshot + ".mail AS SELECT id,state,claim_id,ended_at,suppressed,"
                    + "next_due,queue_deferred_at,queue_turn FROM result_notice_mail");
            sql.execute("CREATE TABLE " + snapshot + ".mail_attempt AS SELECT * FROM result_notice_mail_attempt");
            assertThat(retention.remove(removal)).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
            assertThat(work.store.find(last).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.PENDING);
            var first = retention.closeSuppressed(removal, null, 100);
            assertThat(first.nextDelivery()).isEqualTo(previous);
            assertThat(retention.closeSuppressed(removal, first.nextDelivery(), 100).cancelled()).isOne();
            work.forwardDays(90);
            diagnostic = live.command(retention.preview(live.scope, previous, 1).eligible().get(0));
            assertThat(diagnostic.target().reference()).isEqualTo(last);
            assertThat(retention.remove(diagnostic)).isEqualTo(ResultNoticeRetention.Outcome.APPLIED);
            history = List.of(live.store.change(removal.id()).orElseThrow(), live.store.change(diagnostic.id()).orElseThrow());

            rc(() -> {
                sql.update("DELETE FROM result_notice_erasure");
                sql.update("DELETE FROM result_notice_suppression");
                sql.update("UPDATE result_notice_mail m JOIN " + snapshot + ".mail b ON m.id=b.id"
                        + " SET m.state=b.state,m.claim_id=b.claim_id,m.ended_at=b.ended_at,m.suppressed=b.suppressed,"
                        + "m.next_due=b.next_due,m.queue_deferred_at=b.queue_deferred_at,m.queue_turn=b.queue_turn");
                sql.update("INSERT INTO result_notice_mail_attempt SELECT * FROM " + snapshot
                        + ".mail_attempt WHERE claim_id=UUID_TO_BIN(?)", diagnostic.target().id().toString());
                return null;
            });
        } finally { admin.execute("DROP DATABASE " + snapshot); }

        var restored = new NoticeRetentionFixture(live.scope);
        restored.window = new ResultNoticeRestoreControl.Window(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), restored.scope, 8, 10);
        restored.history = history;
        var recovery = restored.service(work.clock);
        assertThat(recovery.replay(restored.scope, restored.window.restoreId(), 1)).isFalse();
        var firstCheckpoint = restored.store.checkpoint(restored.window.restoreId()).orElseThrow();
        assertThat(firstCheckpoint.position()).isEqualTo(8);
        assertThat(firstCheckpoint.cancellationCommand()).isEqualTo(removal.id());
        assertThat(firstCheckpoint.afterDelivery()).isEqualTo(previous);
        assertThat(work.store.find(last).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.PENDING);
        assertThat(count("result_notice_mail_attempt")).isEqualTo(101);

        if (previousCheckpoint) {
            // The same committed suppression with the position produced by V215.
            sql.update("""
                    UPDATE result_notice_restore_checkpoint
                    SET applied_position=9,cancellation_command=NULL,after_delivery=NULL
                    WHERE restore_id=UUID_TO_BIN(?)
                    """, restored.window.restoreId().toString());
        } else {
            var reached = new AtomicBoolean();
            observer().afterSql = (statement, connection) -> {
                if (statement.stripLeading().startsWith("UPDATE result_notice_restore_checkpoint")) {
                    reached.set(true);
                    throw new SQLException("fixture restore checkpoint write failed", "08006");
                }
            };
            try {
                assertThatThrownBy(() -> recovery.replay(restored.scope, restored.window.restoreId(), 1))
                        .isInstanceOf(ResultEventException.class);
            } finally { observer().reset(); }
            assertThat(reached).isTrue();
            assertThat(restored.store.checkpoint(restored.window.restoreId())).contains(firstCheckpoint);
            assertThat(work.store.find(last).orElseThrow().state()).isEqualTo(ResultNoticeMail.State.PENDING);

            assertThat(restored.service(work.clock).replay(restored.scope, restored.window.restoreId(), 1)).isFalse();
            var closed = restored.store.checkpoint(restored.window.restoreId()).orElseThrow();
            assertThat(closed.position()).isEqualTo(9);
            assertThat(closed.afterDelivery()).isNull();
            assertThat(count("result_notice_mail_attempt")).isEqualTo(101);
        }
        assertThat(restored.service(work.clock).replay(restored.scope, restored.window.restoreId(), 1)).isTrue();
        assertThat(recovery.replay(restored.scope, restored.window.restoreId(), 1)).isTrue();
        assertThat(restored.store.checkpoint(restored.window.restoreId()).orElseThrow().position()).isEqualTo(10);
        assertThat(work.store.find(last).orElseThrow()).satisfies(delivery -> {
            assertThat(delivery.state()).isEqualTo(ResultNoticeMail.State.CANCELLED);
            assertThat(delivery.endedAt()).isEqualTo(history.get(0).erasedAt());
        });
        assertThat(count("result_notice_mail_attempt")).isEqualTo(100);
        assertThat(restored.store.change(diagnostic.id())).contains(history.get(1));
    }

    private final class NoticeRetentionFixture implements ResultNoticeRestoreControl, ResultNoticeRetentionAuthority {
        final JdbcResultNoticeRetentionRepository store = new JdbcResultNoticeRetentionRepository(named());
        final ResultNoticeRetention.Scope scope;
        final ResultNoticeRetentionGuard guard = new ResultNoticeRetentionGuard(store, Optional.of(this), Optional.of(this), true);
        volatile Window window;
        List<ResultNoticeRetention.Change> history = List.of();
        Set<UUID> absentCommands = Set.of();
        Set<Window> reconciledWindows = Set.of();
        Map<ResultNoticeRetention.Change, DiagnosticSuccessor> diagnosticSuccessors = Map.of();
        Set<UUID> withheldEvents = Set.of();
        Protection protection = Protection.CLEAR;
        int policyVersion = 1;

        NoticeRetentionFixture(UUID recipient) {
            this(new ResultNoticeRetention.Scope(UUID.randomUUID(), null, recipient));
        }

        NoticeRetentionFixture(ResultNoticeRetention.Scope scope) {
            this.scope = scope;
        }

        ResultNoticeRetentionServiceImpl service(Clock clock) {
            retentionAuditFixtures = true;
            var audit = new ExecutionAuditServiceImpl(new JdbcExecutionAuditRepository(sql), manager, clock);
            return new ResultNoticeRetentionServiceImpl(store, new JdbcResultNoticeRepository(named()),
                    new JdbcResultNoticeMailRepository(named()), Optional.of(this), Optional.of(this), guard,
                    audit, clock, metrics, manager);
        }

        ResultNoticeRetention.Command command(ResultNoticeRetention.Target target) {
            return new ResultNoticeRetention.Command(UUID.randomUUID(), scope, target);
        }

        ResultNoticeRetention.Command recipientRemoval() {
            return command(new ResultNoticeRetention.Target(ResultNoticeRetention.Kind.RECIPIENT,
                    scope.recipient(), scope.recipient(), 1, null));
        }

        @Override public Grant lock(ResultNoticeRetention.Scope requested, Action action, ResultNoticeRetention.Target target) {
            if (!scope.equals(requested)) throw new ResultEventException(ResultEventException.Reason.UNAVAILABLE);
            return new Grant(scope.recipient(), policyVersion, protection, Instant.parse("2028-01-01T00:00:00Z"));
        }

        @Override public boolean displayAllowed(UUID recipient, UUID eventId) {
            return recipient.equals(scope.recipient()) && protection != Protection.PRESERVATION_CONFLICT
                    && (eventId == null || !withheldEvents.contains(eventId));
        }

        @Override public List<Window> lockWindows(UUID recipient) {
            return recipient.equals(scope.recipient()) && window != null ? List.of(window) : List.of();
        }

        @Override public boolean deliveryReconciled(Window requested) {
            return reconciledWindows.contains(requested);
        }

        @Override public Optional<DiagnosticSuccessor> diagnosticSuccessor(Window requested, ResultNoticeRetention.Change change) {
            return requested.equals(window) ? Optional.ofNullable(diagnosticSuccessors.get(change)) : Optional.empty();
        }

        @Override public Entry entry(Window requested, long position) {
            int index = Math.toIntExact(position - requested.after() - 1);
            if (!requested.equals(window) || index < 0 || index >= history.size()) {
                throw new ResultEventException(ResultEventException.Reason.UNAVAILABLE);
            }
            var change = history.get(index);
            return new Entry(position, change, absentCommands.contains(change.command().id()));
        }
    }

    final class NoticeMailFixture implements ResultNoticeEventFacts, ResultNoticeMailGateway {
        final UUID resultGroup = UUID.randomUUID();
        final UUID certificateGroup = UUID.randomUUID();
        final UUID attempt;
        final UUID recipient = ownerId;
        final UUID quiz = quizId;
        final List<Message> sent = new CopyOnWriteArrayList<>();
        final List<UUID> reconciled = new CopyOnWriteArrayList<>();
        final Set<UUID> unavailableScoreGroups = new HashSet<>();
        final AtomicReference<Instant> time = new AtomicReference<>(Instant.parse("2026-11-05T12:00:00Z"));
        final Clock clock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
            @Override public Instant instant() { return time.get(); }
        };
        final JdbcResultNoticeRepository notices = new JdbcResultNoticeRepository(named());
        final JdbcResultNoticeMailRepository store = new JdbcResultNoticeMailRepository(named());
        final ResultNoticeRetentionGuard retention;
        final ResultNoticeIntake intake;
        final ResultNoticeService consumer;
        final ResultNoticeMailServiceImpl mail;
        ResultNoticeMail.Outcome outcome = ResultNoticeMail.Outcome.TEMPORARY_FAILURE;
        Runnable beforeSend = () -> { };
        UUID invalidContent;

        NoticeMailFixture(UUID attempt) {
            this(attempt, context.getBean(ResultNoticeRetentionGuard.class));
        }

        NoticeMailFixture(UUID attempt, ResultNoticeRetentionGuard retention) {
            this(attempt, retention, true);
        }

        NoticeMailFixture(UUID attempt, ResultNoticeRetentionGuard retention, boolean resetSource) {
            this.attempt = attempt;
            this.retention = retention;
            this.intake = new ResultNoticeIntake(notices, store, clock, metrics, retention);
            if (resetSource) {
                sql.update("DELETE FROM result_notice_test_certificate_head");
                sql.update("DELETE FROM result_notice_test_score_head");
                sql.update("DELETE FROM result_notice_test_fixture");
            }
            consumer = new ResultNoticeServiceImpl(reconstructedEventReader(), notices,
                    context.getBean(uk.gegc.quizmaker.features.attempt.domain.repository.AttemptAccessRepository.class),
                    context.getBean(uk.gegc.quizmaker.features.quiz.application.QuizPracticeSourceService.class),
                    context.getBean(AppPermissionEvaluator.class), clock, manager, Optional.of(this), intake,
                    context.getBean(ResultNotificationMetrics.class), retention);
            mail = restartedMail();
        }

        ResultNoticeMailServiceImpl restartedMail() {
            return new ResultNoticeMailServiceImpl(new JdbcResultNoticeRepository(named()),
                    new JdbcResultNoticeMailRepository(named()), Optional.of(this), Optional.of(this),
                    context.getBean(AppPermissionEvaluator.class), clock, manager, metrics, intake, retention);
        }

        UUID score(long version, int score, boolean visible) {
            return score(resultGroup, version, score, visible);
        }

        UUID score(UUID group, long version, int score, boolean visible) {
            var event = new ResultNotificationEvent(1, ResultNotificationEvent.Kind.TOTAL_SCORE_CHANGED,
                    new ResultNotificationEvent.Source(ResultNotificationEvent.SourceKind.SELECTED_RESULT, group, version),
                    UUID.randomUUID(), null, clock.instant(), Set.of(
                            uk.gegc.quizmaker.features.result.domain.model.disclosure.ResultDisclosure.Category.TOTAL_SCORE));
            return rc(() -> {
                save(event, score, null, visible);
                sql.update("""
                        INSERT INTO result_notice_test_score_head (group_id,source_version,event_id)
                        VALUES (UUID_TO_BIN(?),?,UUID_TO_BIN(?)) AS replacement
                        ON DUPLICATE KEY UPDATE
                            event_id=IF(replacement.source_version>result_notice_test_score_head.source_version,
                                replacement.event_id,result_notice_test_score_head.event_id),
                            source_version=GREATEST(result_notice_test_score_head.source_version,replacement.source_version)
                        """, group.toString(), version, event.id().toString());
                return event.id();
            });
        }

        UUID certificate(boolean clarified, UUID original) {
            var event = new ResultNotificationEvent(1, clarified ? ResultNotificationEvent.Kind.CERTIFICATE_REASON_CLARIFIED
                    : ResultNotificationEvent.Kind.CERTIFICATE_REVOKED,
                    new ResultNotificationEvent.Source(ResultNotificationEvent.SourceKind.CERTIFICATE, certificateGroup,
                            clarified ? 2 : 1), certificateGroup, null, clock.instant(), Set.of());
            return rc(() -> {
                save(event, null, original, true);
                if (clarified) {
                    assertThat(sql.update("""
                            UPDATE result_notice_test_certificate_head SET clarification_id=UUID_TO_BIN(?)
                            WHERE original_id=UUID_TO_BIN(?)
                            """, event.id().toString(), original.toString())).isOne();
                } else {
                    sql.update("INSERT INTO result_notice_test_certificate_head (original_id) VALUES (UUID_TO_BIN(?))",
                            event.id().toString());
                }
                return event.id();
            });
        }

        void save(ResultNotificationEvent event, Integer score, UUID original, boolean visible) {
            try {
                sql.update("INSERT INTO result_notice_test_fixture VALUES (UUID_TO_BIN(?),?, ?,UUID_TO_BIN(?),?,?,?)",
                        event.id().toString(), json.writeValueAsString(event), score,
                        original == null ? null : original.toString(), visible, event.source().version(),
                        java.time.LocalDateTime.ofInstant(event.occurredAt(), ZoneOffset.UTC));
            } catch (com.fasterxml.jackson.core.JsonProcessingException error) {
                throw new AssertionError(error);
            }
        }

        void forwardDays(int days) { time.updateAndGet(value -> value.plus(days, java.time.temporal.ChronoUnit.DAYS)); }

        @Override public Optional<Fact> findAuthorized(UUID eventId) {
            return sql.query("""
                    SELECT event_json, BIN_TO_UUID(original) original FROM result_notice_test_fixture
                    WHERE event_id=UUID_TO_BIN(?) AND visible
                    """, this::readFact, eventId.toString()).stream().findFirst();
        }

        private Fact readFact(java.sql.ResultSet row, int index) throws SQLException {
            try {
                var event = json.readValue(row.getString("event_json"), ResultNotificationEvent.class);
                var original = row.getString("original");
                return new Fact(event, new uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeRepository
                        .Recipient(recipient, attempt, quiz), event.source().id(), original == null ? null : UUID.fromString(original));
            } catch (com.fasterxml.jackson.core.JsonProcessingException error) {
                throw new AssertionError(error);
            }
        }

        @Override public Optional<Fact> findLatestAuthorizedScore(UUID recipientId, UUID mailGroupId) {
            if (!recipient.equals(recipientId)) return Optional.empty();
            if (unavailableScoreGroups.contains(mailGroupId)) {
                throw new ResultEventException(ResultEventException.Reason.UNAVAILABLE);
            }
            return sql.query("""
                    SELECT BIN_TO_UUID(h.event_id) event_id FROM result_notice_test_score_head h
                    JOIN result_notice_test_fixture e ON e.event_id=h.event_id
                    WHERE h.group_id=UUID_TO_BIN(?) AND e.visible FOR SHARE
                    """, (row, index) -> UUID.fromString(row.getString("event_id")),
                    mailGroupId.toString()).stream().findFirst()
                    .flatMap(this::findAuthorized);
        }

        @Override public List<Fact> findAuthorizedScoreChanges(UUID recipientId, UUID mailGroupId, long afterVersion,
                                                               long throughVersion, Instant enabledAfter, int limit) {
            if (!recipient.equals(recipientId)) return List.of();
            sql.queryForObject("""
                    SELECT source_version FROM result_notice_test_score_head WHERE group_id=UUID_TO_BIN(?) FOR SHARE
                    """, Long.class, mailGroupId.toString());
            return sql.query("""
                    SELECT event_json, BIN_TO_UUID(original) original FROM result_notice_test_fixture
                    WHERE score IS NOT NULL AND visible AND event_json->>'$.source.id'=?
                        AND version>? AND version<=? AND occurred_at>?
                    ORDER BY version,event_id LIMIT ? FOR SHARE
                    """, this::readFact, mailGroupId.toString(), afterVersion, throughVersion,
                    java.time.LocalDateTime.ofInstant(enabledAfter, ZoneOffset.UTC), limit);
        }

        @Override public Optional<Fact> findAuthorizedClarification(UUID recipientId, UUID certificateId, UUID originalEventId) {
            if (!recipient.equals(recipientId) || !certificateGroup.equals(certificateId)) return Optional.empty();
            Optional<String> clarification = sql.query("""
                    SELECT BIN_TO_UUID(clarification_id) clarification_id FROM result_notice_test_certificate_head
                    WHERE original_id=UUID_TO_BIN(?) FOR SHARE
                    """, row -> row.next() ? Optional.ofNullable(row.getString("clarification_id")) : Optional.empty(),
                    originalEventId.toString());
            return clarification.map(UUID::fromString).flatMap(this::findAuthorized);
        }

        @Override public Optional<ResultNoticeService.Content> content(Fact fact) {
            if (fact.event().id().equals(invalidContent)) throw new ResultEventException(ResultEventException.Reason.CORRUPT);
            var points = sql.queryForObject("SELECT score FROM result_notice_test_fixture WHERE event_id=UUID_TO_BIN(?)",
                    Integer.class, fact.event().id().toString());
            return Optional.of(new ResultNoticeService.Content(java.net.URI.create("https://example.invalid/results/" + attempt),
                    points == null ? null : new ResultNotificationEvents.Total(points, 100, 100 * points),
                    fact.event().kind() == ResultNotificationEvent.Kind.CERTIFICATE_REASON_CLARIFIED ? "Eligibility changed" : null));
        }

        @Override public Optional<String> deliveryAddress(Fact fact) { return Optional.of("fixture@example.invalid"); }

        @Override public ResultNoticeMail.Outcome send(UUID claimId, Message message) {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager
                    .isActualTransactionActive()).isFalse();
            beforeSend.run();
            sent.add(message);
            return outcome;
        }

        @Override public ResultNoticeMail.Outcome reconcile(UUID claimId) {
            reconciled.add(claimId);
            return outcome;
        }
    }

    @Test void eventsRealReleaseIsReadableAfterReconstructionWithoutConsumerAcknowledgement() throws Exception {
        var f = fixture(3, 3, 2); var result = results.finalizeSubmission(f.submission());
        assertThat(eventReader().scan(null, 10).events()).isEmpty();
        var eventIsolation = new AtomicReference<String>();
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO attempt_result_notification_event"))
                eventIsolation.set(sql.queryForObject("SELECT @@transaction_isolation", String.class));
        };
        ResultRelease release;
        try { release = releases.release(f.submission()).release(); }
        finally { observer().reset(); }
        assertThat(eventIsolation.get()).isEqualTo("READ-COMMITTED");
        var event = eventReader().find(release.id()).orElseThrow();
        assertThat(event.id()).isEqualTo(release.id()); assertThat(event.source().id()).isEqualTo(release.id());
        assertThat(event.source().version()).isEqualTo(1); assertThat(event.targetId()).isEqualTo(result.id());
        assertThat(event.kind()).isEqualTo(ResultNotificationEvent.Kind.RESULT_OPENED);
        assertThat(event.categories()).containsExactly(uk.gegc.quizmaker.features.result.domain.model.disclosure.ResultDisclosure.Category.TOTAL_SCORE);
        assertThat(event.occurredAt()).isEqualTo(release.releasedAt());
        assertThat(view(f.attempt()).result().totalScore()).isEqualTo(new ParticipantResultView.Score(2, 3, 6667));
        var reconstructed = reconstructedEventReader();
        // A local acknowledgement double loses its acknowledgement. Nothing deletes source evidence.
        var observations = new ArrayList<UUID>();
        for (int scan = 0; scan < 2; scan++) observations.add(reconstructed.scan(null, 1).events().get(0).id());
        assertThat(observations).containsExactly(release.id(), release.id());
        assertThat(restarted().release(f.submission()).release()).isEqualTo(release);
        assertThat(reconstructed.find(release.id())).contains(event); assertThat(notificationEvents()).isEqualTo(1);
        assertThat(eventFromRecreatedContext(release.id())).contains(event);
        var encoded = json.readTree(json.writeValueAsBytes(event));
        assertThat(encoded.has("total")).isFalse(); assertThat(encoded.has("passed")).isFalse();
        assertThat(encoded.toString()).doesNotContain(authoredExplanation, username, "answer", "email");
        assertThat(metrics.get("quizmaker.result.notification.event").tags("version", "1", "kind", "result_opened").counter().count()).isPositive();
    }

    @ParameterizedTest @ValueSource(strings = {"after-release", "before-event", "after-event", "commit"})
    void eventsReachedFailuresRollBackSourceTraceAndOutboxThenSamePathRetryCommits(String checkpoint) {
        var f = fixture(3, 3, 2); var result = results.finalizeSubmission(f.submission());
        var reached = new AtomicBoolean();
        SubmissionDataSource.SqlHook hook = (statement, connection) -> {
            boolean selected = statement.stripLeading().startsWith(checkpoint.equals("after-release")
                    ? "INSERT INTO attempt_result_release" : "INSERT INTO attempt_result_notification_event");
            if (selected && reached.compareAndSet(false, true)) {
                if (checkpoint.equals("commit")) observer().failBeforeCommit.set(true);
                else throw new SQLException("private-event-write", "08006");
            }
        };
        if (checkpoint.equals("before-event")) observer().beforeSql = hook; else observer().afterSql = hook;
        reject(f.submission(), ResultReleaseException.Reason.UNAVAILABLE);
        assertThat(reached).isTrue(); observer().reset();
        assertThat(notificationEvents()).isZero(); assertThat(count("attempt_result_release")).isZero(); assertThat(releaseEvents()).isZero();
        assertThat(eventReader().scan(null, 10).events()).isEmpty(); assertThat(view(f.attempt()).result()).isNull();
        assertThat(results.finalizeSubmission(f.submission())).isEqualTo(result);
        var success = restarted().release(f.submission());
        assertThat(success.replayed()).isFalse(); assertThat(restarted().release(f.submission()).release()).isEqualTo(success.release());
        assertThat(eventReader().find(success.release().id())).isPresent(); assertThat(notificationEvents()).isEqualTo(1);
    }

    @Test void eventsLostActualCommitAcknowledgementRetainsOneSourceAndSemanticIdentity() {
        var f = fixture(3, 3, 2); results.finalizeSubmission(f.submission()); var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO attempt_result_notification_event")) {
                reached.set(true); observer().failAfterCommit.set(true);
            }
        };
        reject(f.submission(), ResultReleaseException.Reason.UNAVAILABLE); assertThat(reached).isTrue(); observer().reset();
        var saved = reconstructedEventReader().scan(null, 10).events(); assertThat(saved).hasSize(1);
        var replay = restarted().release(f.submission()); assertThat(replay.replayed()).isTrue();
        assertThat(replay.release().id()).isEqualTo(saved.get(0).id());
        assertThat(reconstructedEventReader().scan(null, 10).events()).isEqualTo(saved);
        assertThat(eventFromRecreatedContext(saved.get(0).id())).contains(saved.get(0));
        assertThat(notificationEvents()).isEqualTo(1); assertThat(releaseEvents()).isEqualTo(1);
    }

    @Test void eventsCompetingReleasesConvergeWhileAnotherParticipantOnSameRevisionCommits() throws Exception {
        var first = fixture(2, 2, 1); var firstResult = results.finalizeSubmission(first.submission());
        var peerName = "acceptance-" + UUID.randomUUID().toString().substring(0, 12); var peerUser = user(peerName, false);
        grant(peerUser, "ATTEMPT_READ", "ATTEMPT_CREATE", "QUESTION_UPDATE", "QUESTION_ADMIN"); authenticate(peerName);
        var started = starts.start(command(firstResult.quizRevisionId(), AnswerOrder.AUTHORED, "event-peer"));
        var peerItems = delivery.read(started.attemptId()).form().items();
        responses.accept(new ResponseAcceptanceService.Command(started.attemptId(), peerItems.get(0).id(), 1,
                CommandReceipt.Key.from("event-peer-answer"), peerItems.get(0).type(), input(peerItems.get(0), true)));
        var peerSubmission = submissions.submit(new AttemptSubmissionService.Command(started.attemptId(), 2, true, CommandReceipt.Key.from("event-peer-submit")));
        var peerResult = results.finalizeSubmission(peerSubmission.submissionId());
        assertThat(peerResult.quizRevisionId()).isEqualTo(firstResult.quizRevisionId());
        assertThat(peerUser).isNotEqualTo(ownerId); authenticate(username);
        var inserted = new CountDownLatch(1); var finish = new CountDownLatch(1); var waiting = new CountDownLatch(1);
        var firstThread = new AtomicReference<Thread>(); var duplicateThread = new AtomicReference<Thread>();
        observer().afterSql = (statement, connection) -> {
            if (Thread.currentThread() == firstThread.get() && statement.stripLeading().startsWith("INSERT INTO attempt_result_notification_event")) {
                inserted.countDown(); await(finish);
            }
        };
        observer().beforeSql = (statement, connection) -> {
            if (Thread.currentThread() == duplicateThread.get() && statement.contains("FROM attempt_finalization_intent i JOIN")) waiting.countDown();
        };
        var pool = Executors.newFixedThreadPool(3);
        try {
            var holder = pool.submit(() -> { firstThread.set(Thread.currentThread()); return releases.release(first.submission()); });
            assertThat(inserted.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(eventReader().scan(null, 10).events()).isEmpty();
            var duplicate = pool.submit(() -> { duplicateThread.set(Thread.currentThread()); return restarted().release(first.submission()); });
            assertThat(waiting.await(10, TimeUnit.SECONDS)).isTrue(); assertThat(duplicate.isDone()).isFalse();
            var peer = pool.submit(() -> releases.release(peerSubmission.submissionId()));
            var independent = peer.get(20, TimeUnit.SECONDS); assertThat(independent.replayed()).isFalse();
            assertThat(eventReader().scan(null, 10).events()).extracting(ResultNotificationEvent::id).containsExactly(independent.release().id());
            assertThat(holder.isDone()).isFalse(); finish.countDown();
            var a = holder.get(20, TimeUnit.SECONDS); var b = duplicate.get(20, TimeUnit.SECONDS);
            assertThat(a.replayed()).isFalse(); assertThat(b.replayed()).isTrue(); assertThat(a.release()).isEqualTo(b.release());
            assertThat(reconstructedEventReader().find(a.release().id())).isPresent();
        } finally { finish.countDown(); observer().reset(); pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
        assertThat(notificationEvents()).isEqualTo(2); assertThat(count("attempt_result_release")).isEqualTo(2);
        assertThat(reconstructedEventReader().scan(null, 10).events()).hasSize(2);
    }

    @Test void eventsRealLaterPublicationAndResultDoNotRewriteEarlierReferenceOrCategories() {
        var first = fixture(2, 2, 1); var firstResult = results.finalizeSubmission(first.submission());
        var released = releases.release(first.submission()).release(); var original = eventReader().find(released.id()).orElseThrow();
        var bytes = json.valueToTree(original);
        draft(QuestionType.TRUE_FALSE);
        var authoredIds = tx.execute(status -> questions.findAllByQuizId_IdOrderById(quizId).stream().map(Question::getId).toList());
        var newer = publish(1, authoredIds); binding.bind(quizId, newer);
        var started = starts.start(new AttemptStartService.Command(1, quizId, content(newer), 2, CommandReceipt.Key.from("event-later"),
                BuiltInPracticePreset.REFERENCE, LegacyPracticeRequest.LaunchContext.ORDINARY, "ALL_AT_ONCE", AnswerOrder.AUTHORED));
        var items = delivery.read(started.attemptId()).form().items();
        for (int i = 0; i < items.size(); i++) {
            var item = items.get(i);
            responses.accept(new ResponseAcceptanceService.Command(started.attemptId(), item.id(), i + 1,
                    CommandReceipt.Key.from("event-later-answer-" + i), item.type(), input(item, true)));
        }
        var submitted = submissions.submit(new AttemptSubmissionService.Command(started.attemptId(), items.size() + 1, true, CommandReceipt.Key.from("event-later-submit")));
        var next = results.finalizeSubmission(submitted.submissionId()); releases.release(submitted.submissionId());
        assertThat(next.quizRevisionId()).isNotEqualTo(firstResult.quizRevisionId()); assertThat(next.score().basisPoints()).isEqualTo(10000);
        assertThat(reconstructedEventReader().find(released.id())).contains(original);
        com.fasterxml.jackson.databind.JsonNode reread = json.valueToTree(eventReader().find(released.id()).orElseThrow());
        assertThat(reread).isEqualTo(bytes);
        assertThat(restarted().release(first.submission()).release()).isEqualTo(released);
        assertThat(view(first.attempt()).result().totalScore().basisPoints()).isEqualTo(5000); assertThat(notificationEvents()).isEqualTo(2);
        // This proves immutable references across real versions, not #550 correction/selection integration.
    }

    @Test void eventsBoundedPagesReplayWithoutDuplicatesAndDoNotReadGradeOrQuestionCollections() {
        var statementCounts = new ArrayList<Integer>();
        for (int size : List.of(1, 20)) {
            for (int i = 0; i < 3; i++) { var f = fixture(size, size, size); results.finalizeSubmission(f.submission()); releases.release(f.submission()); }
            observer().selects.clear();
            var page = eventReader().scan(null, 2); assertThat(page.events()).hasSize(2); assertThat(page.nextCursor()).isNotNull();
            var all = new ArrayList<>(page.events());
            while (page.nextCursor() != null) { page = eventReader().scan(page.nextCursor(), 2); all.addAll(page.events()); }
            assertThat(all).extracting(ResultNotificationEvent::id).doesNotHaveDuplicates();
            assertThat(all).hasSize(size == 1 ? 3 : 6);
            observer().selects.clear();
            assertThat(eventReader().scan(null, 500).events()).hasSize(size == 1 ? 3 : 6);
            statementCounts.add(observer().selects.size());
            assertThat(observer().selects).allSatisfy(statement -> assertThat(statement).doesNotContain(
                    "attempt_automatic_grade", "question_revisions", "canonical_content", "attempt_accepted_response", "normalized_documents"));
        }
        assertThat(statementCounts).containsExactly(1, 1);
        var plan = rc(() -> sql.queryForMap("EXPLAIN SELECT id FROM attempt_result_notification_event WHERE id>UUID_TO_BIN(?) ORDER BY id LIMIT 2", new UUID(0, 0).toString()));
        assertThat(plan.get("key")).isEqualTo("PRIMARY"); assertThat(String.valueOf(plan.get("Extra"))).doesNotContainIgnoringCase("filesort");
        System.out.println("Notification event scans, 3 parents with 1/20 items: " + statementCounts);
    }

    @ParameterizedTest @ValueSource(ints = {-1, 0, 501})
    void eventsInvalidReadInputsFailBeforeAnyDomainSql(int limit) {
        observer().selects.clear();
        assertThatThrownBy(() -> eventReader().scan(null, limit)).isInstanceOf(ResultEventException.class);
        assertThatThrownBy(() -> eventReader().find(null)).isInstanceOf(ResultEventException.class);
        assertThat(observer().selects).isEmpty(); assertThat(eventReader().find(UUID.randomUUID())).isEmpty();
    }

    @Test void eventsReaderOwnsRcRejectsRrBeforeSqlAndPreservesCallerTransaction() {
        var f = fixture(1, 1, 1); results.finalizeSubmission(f.submission()); var release = releases.release(f.submission()).release();
        var observed = new ArrayList<String>();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("FROM attempt_result_notification_event")) observed.add(sql.queryForObject("SELECT @@transaction_isolation", String.class));
        };
        assertThat(eventReader().find(release.id())).isPresent(); assertThat(observed).containsExactly("READ-COMMITTED"); observer().reset();
        tx.executeWithoutResult(status -> {
            assertThatThrownBy(() -> eventReader().find(release.id())).isInstanceOf(uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException.class);
            assertThat(observer().selects).isEmpty();
        });
        var rc = new TransactionTemplate(manager); rc.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        rc.executeWithoutResult(status -> {
            sql.update("UPDATE quizzes SET description='event-reader-provisional' WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString());
            assertThat(eventReader().find(release.id())).isPresent(); status.setRollbackOnly();
        });
        String description = tx.execute(status -> sql.queryForObject("SELECT description FROM quizzes WHERE quiz_id=UUID_TO_BIN(?)", String.class, quizId.toString()));
        assertThat(description).isNotEqualTo("event-reader-provisional");
        assertThat(notificationEvents()).isEqualTo(1);
    }

    @ParameterizedTest @ValueSource(strings = {"insert", "find", "scan"})
    void eventsSanitizeReachedRepositoryFailuresBeforeNestedTransactionLogging(String operation) {
        var f = fixture(1, 1, 1); results.finalizeSubmission(f.submission());
        UUID id = operation.equals("insert") ? UUID.randomUUID() : releases.release(f.submission()).release().id();
        var logger = (Logger) LoggerFactory.getLogger(TransactionInterceptor.class);
        var level = logger.getLevel(); var logs = new ListAppender<ILoggingEvent>(); logs.start(); logger.addAppender(logs); logger.setLevel(Level.TRACE);
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("attempt_result_notification_event") && reached.compareAndSet(false, true)) {
                var failure = new SQLException("private-event-driver user@example.invalid", "08006");
                failure.initCause(new IllegalStateException("private-event-cause")); failure.addSuppressed(new IllegalStateException("private-event-suppressed"));
                failure.setNextException(new SQLException("private-event-chain")); throw failure;
            }
        };
        try {
            if (operation.equals("insert")) reject(f.submission(), ResultReleaseException.Reason.UNAVAILABLE);
            else assertThatThrownBy(() -> { if (operation.equals("find")) reconstructedEventReader().find(id); else reconstructedEventReader().scan(null, 10); })
                    .isInstanceOf(ResultEventException.class);
            assertThat(reached).isTrue();
            assertThat(logs.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains("JdbcResultNotificationEventRepository." + operation, "after exception"));
            for (var event : logs.list) {
                assertThat(event.getFormattedMessage()).doesNotContain("private-event-", "user@example.invalid", "SQL [");
                if (event.getThrowableProxy() != null) assertThat(ThrowableProxyUtil.asString(event.getThrowableProxy()))
                        .doesNotContain("private-event-", "user@example.invalid", "SQL [");
            }
        } finally { observer().reset(); logger.detachAppender(logs); logger.setLevel(level); logs.stop(); }
        var success = releases.release(f.submission()); assertThat(eventReader().find(success.release().id())).isPresent();
        assertThat(notificationEvents()).isEqualTo(1);
    }

    @Test void eventsSourceBindingAndSchemaConstraintsRejectUnsupportedOrInconsistentFacts() {
        var first = fixture(1, 1, 1); results.finalizeSubmission(first.submission()); var release = releases.release(first.submission()).release();
        var original = eventReader().find(release.id()).orElseThrow();
        assertThatThrownBy(() -> rc(() -> { context.getBean(ResultNotificationEventRepository.class).insert(original); return null; }))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThatThrownBy(() -> rc(() -> sql.update("UPDATE attempt_result_notification_event SET schema_version=2")))
                .isInstanceOfSatisfying(org.springframework.dao.DataAccessException.class,
                        e -> assertThat(((SQLException) e.getRootCause()).getErrorCode()).isEqualTo(3819));
        var second = fixture(1, 1, 1); var other = results.finalizeSubmission(second.submission());
        rc(() -> sql.update("UPDATE attempt_result_notification_event SET target_id=UUID_TO_BIN(?)", other.id().toString()));
        assertThatThrownBy(() -> eventReader().find(original.id())).isInstanceOfSatisfying(ResultEventException.class,
                e -> assertThat(e.reason()).isEqualTo(ResultEventException.Reason.CORRUPT));
        rc(() -> sql.update("UPDATE attempt_result_notification_event SET target_id=UUID_TO_BIN(?)", original.targetId().toString()));
        assertThat(eventReader().find(original.id())).contains(original);
    }

    @Test void eventsMigrationPreservesAnExistingPracticeReleaseAndAcceptsThePriorWriterShape() {
        var first = fixture(1, 1, 1);
        var second = fixture(1, 1, 1);
        results.finalizeSubmission(first.submission());
        results.finalizeSubmission(second.submission());
        var before = eventReader().find(releases.release(first.submission()).release().id()).orElseThrow();
        var after = eventReader().find(releases.release(second.submission()).release().id()).orElseThrow();

        String previous = SCHEMA + "_old";
        admin.execute("CREATE DATABASE " + previous + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        try {
            var flyway = org.flywaydb.core.Flyway.configure().dataSource(admin.getDataSource())
                    .defaultSchema(previous).locations("classpath:db/migration");
            flyway.target("190").load().migrate();
            admin.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection -> {
                // Borrow source rows from actual releases without cloning their entire attempt graphs.
                try (var statement = connection.createStatement()) {
                    statement.execute("SET SESSION FOREIGN_KEY_CHECKS=0");
                    try {
                        for (var table : List.of("attempt_automatic_result", "attempt_result_release", "attempt_trace_stream", "attempt_trace_event")) {
                            statement.executeUpdate("INSERT INTO " + previous + "." + table + " SELECT * FROM " + SCHEMA + "." + table);
                        }
                    } finally { statement.execute("SET SESSION FOREIGN_KEY_CHECKS=1"); }
                }
                return null;
            });
            String columns = "id,schema_version,event_kind,source_kind,source_id,source_version,target_id,occurred_at,category_mask";
            String oldInsert = "INSERT INTO " + previous + ".attempt_result_notification_event (" + columns + ") SELECT "
                    + columns + " FROM " + SCHEMA + ".attempt_result_notification_event WHERE id=UUID_TO_BIN(?)";
            assertThat(admin.update(oldInsert, before.id().toString())).isOne();
            assertThat(flyway.target("191").load().migrate().migrationsExecuted).isOne();
            admin.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection -> {
                connection.setCatalog(previous);
                var named = new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(
                        new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection, true));
                var reader = new JdbcResultNotificationEventRepository(named);
                assertThat(reader.scan(null, 10)).containsExactly(before);
                return null;
            });
            assertThat(admin.update(oldInsert, after.id().toString())).isOne();
            assertThat(admin.queryForList("SELECT release_mode FROM " + previous + ".attempt_result_notification_event", String.class))
                    .containsExactly("IMMEDIATE", "IMMEDIATE");
        } finally { admin.execute("DROP DATABASE " + previous); }
    }

    @ParameterizedTest @ValueSource(ints = {0, 1, 2, 3})
    void eventsScheduledReleaseUsesOnlyCapturedCategoriesAndCreatesOneNotice(int categoryMask) {
        var categories = EnumSet.noneOf(ResultDisclosure.Category.class);
        if ((categoryMask & 1) != 0) categories.add(ResultDisclosure.Category.TOTAL_SCORE);
        if ((categoryMask & 2) != 0) categories.add(ResultDisclosure.Category.PASS_FAIL);
        var f = fixture(1, 1, 1);
        var mail = context.getBean(ResultNoticeMailService.class);
        mail.setPreference(ResultNoticeMail.Channel.SCORE, true);
        mail.setPreference(ResultNoticeMail.Channel.CERTIFICATE, true);
        var result = results.finalizeSubmission(f.submission());
        var configuration = publishRule(result, 0, ReleaseConfiguration.formal(1,
                Set.of(ReleaseConfiguration.Trigger.SCHEDULED), categories,
                new ReleaseConfiguration.ScheduleInput(LocalDateTime.ofInstant(due, ZoneOffset.UTC), "Etc/UTC", ZoneOffset.UTC)));
        var work = worker().register(f.submission(), result.id(), configuration.id());
        var service = context.getBean(ResultNoticeService.class);
        time.set(due.minusNanos(1_000));
        assertThat(worker().execute(f.submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.NOT_DUE);
        assertThat(service.consume(work.eventId())).isEqualTo(ResultNoticeService.Receipt.SOURCE_UNAVAILABLE);
        assertThat(notificationEvents()).isZero();
        assertThat(count("result_notice")).isZero();

        time.set(due);
        var released = worker().execute(f.submission());
        assertThat(released.outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
        assertThat(released.release().id()).isEqualTo(work.eventId());
        var event = reconstructedEventReader().find(released.release().id()).orElseThrow();
        assertThat(event.kind()).isEqualTo(ResultNotificationEvent.Kind.RESULT_OPENED);
        assertThat(event.targetId()).isEqualTo(result.id());
        assertThat(event.occurredAt()).isEqualTo(due);
        assertThat(event.categories()).isEqualTo(categories);
        assertThat(reconstructedWorker().execute(f.submission()).release()).isEqualTo(released.release());
        fixtureClock.now = released.release().releasedAt().plusSeconds(1);
        assertThat(service.consume(event.id())).isEqualTo(ResultNoticeService.Receipt.CREATED);
        var notice = service.markRead(event.id()).orElseThrow();
        assertThat(notice.targetId()).isEqualTo(result.id());
        assertThat(notice.attemptId()).isEqualTo(f.attempt());
        assertThat(notice.content().score()).isNull();
        assertThat(notice.content().resultLink()).hasToString("/api/v2/attempts/" + f.attempt());
        assertThat(service.consume(event.id())).isEqualTo(ResultNoticeService.Receipt.ALREADY_PROCESSED);
        assertThat(service.read(event.id())).contains(notice);
        assertThat(count("result_notice")).isOne();
        assertThat(count("result_notice_mail")).isZero();
        assertThat(notificationEvents()).isOne();

        int differentMask = categoryMask ^ 1;
        rc(() -> sql.update("UPDATE attempt_result_notification_event SET category_mask=? WHERE id=UUID_TO_BIN(?)",
                differentMask, event.id().toString()));
        assertThatThrownBy(() -> eventReader().find(event.id())).isInstanceOfSatisfying(ResultEventException.class,
                failure -> assertThat(failure.reason()).isEqualTo(ResultEventException.Reason.CORRUPT));
    }

    @Test void scheduledReachedEventWriteFailureRollsBackReleaseAndRetriesTheSameWork() {
        var f = scheduled(1);
        time.set(due);
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO attempt_result_notification_event")) {
                reached.set(true);
                throw new SQLException("private-scheduled-event-failure", "08006");
            }
        };
        try {
            assertThat(worker().execute(f.attempt().submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.DEFERRED);
        } finally { observer().reset(); }
        assertThat(reached).isTrue();
        assertThat(count("attempt_result_release")).isZero();
        assertThat(releaseEvents()).isZero();
        assertThat(eventReader().find(f.work().eventId())).isEmpty();
        var pending = saved(f);
        assertThat(pending.state()).isEqualTo(ScheduledRelease.State.RETRY);
        assertThat(pending.eventId()).isEqualTo(f.work().eventId());
        time.set(pending.nextAt());
        var recovered = reconstructedWorker().execute(f.attempt().submission());
        assertThat(recovered.outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
        assertThat(recovered.release().id()).isEqualTo(f.work().eventId());
        assertThat(eventReader().find(f.work().eventId())).isPresent();
        assertThat(notificationEvents()).isOne();
    }

    /** These are real result/configuration/worker compositions, not a formal-start activation claim.
     * The existing real practice producer supplies committed binary result fixtures allowed by #634.
     * #668 separately proves that a formal start captures this configuration before participation. */
    final Instant due=Instant.parse("2026-11-05T13:00:00Z");
    final AtomicReference<Instant> time=new AtomicReference<>(due.minusSeconds(60));
    final Clock clock=new Clock() {
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return Clock.fixed(instant(),zone); }
        public Instant instant() { return time.get(); }
    };
    org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate named() {
        return context.getBean(org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate.class);
    }
    JdbcScheduledReleaseRepository repository() { return new JdbcScheduledReleaseRepository(named()); }
    ScheduledResultReleaseService worker() {
        return worker(manager,context.getBean(ExecutionTraceService.class),context.getBean(ResultReleaseRepository.class));
    }
    ScheduledResultReleaseService reconstructedWorker() {
        var independent=new DataSourceTransactionManager(source);
        var trace=new ExecutionTraceServiceImpl(transactional(uk.gegc.quizmaker.features.attempt.domain.repository.ExecutionTraceRepository.class,
                new JdbcExecutionTraceRepository(named()),independent),independent,clock,metrics);
        return worker(independent,trace,transactional(ResultReleaseRepository.class,new JdbcResultReleaseRepository(named()),independent));
    }
    ScheduledResultReleaseService worker(PlatformTransactionManager transactions,ExecutionTraceService trace,ResultReleaseRepository releases) {
        assertThat(AopUtils.isAopProxy(releases)).as("Exercise the nested release transaction interceptor").isTrue();
        var configurations=transactional(ReleaseConfigurationRepository.class,new JdbcReleaseConfigurationRepository(named()),transactions);
        var reader=transactional(uk.gegc.quizmaker.features.result.application.ReleaseConfigurationReader.class,
                new ReleaseConfigurationReaderImpl(configurations,transactions),transactions);
        return new ScheduledResultReleaseServiceImpl(transactional(ScheduledReleaseRepository.class,repository(),transactions),
                reader,releases,transactional(ResultNotificationEventRepository.class,
                        new JdbcResultNotificationEventRepository(named()),transactions),trace,clock,metrics,transactions,context);
    }
    <T> T transactional(Class<T> contract,Object target,PlatformTransactionManager transactions) {
        var proxy=new ProxyFactory(target);
        proxy.addAdvice(new TransactionInterceptor(transactions,new AnnotationTransactionAttributeSource()));
        return contract.cast(proxy.getProxy());
    }
    ReleaseConfigurationService author() {
        return new ReleaseConfigurationServiceImpl(new QuizReleaseConfigurationSource(context.getBean(QuizPublicationRepository.class)),
                new JdbcReleaseConfigurationRepository(named()),context.getBean(Clock.class),metrics,manager);
    }
    ReleaseConfiguration rule(Instant at) {
        return ReleaseConfiguration.formal(1,Set.of(ReleaseConfiguration.Trigger.SCHEDULED),null,
                new ReleaseConfiguration.ScheduleInput(LocalDateTime.ofInstant(at,ZoneOffset.UTC),"Europe/London",ZoneOffset.UTC));
    }
    ReleaseConfigurationService.Publication publishRule(AutomaticResult result,long version,ReleaseConfiguration rule) {
        return author().publish(new ReleaseConfigurationService.Command(quizId,result.quizRevisionId(),UUID.randomUUID(),version,rule));
    }
    record ScheduledFixture(Fixture attempt,AutomaticResult result,ReleaseConfigurationService.Publication configuration,ScheduledRelease work) { }
    ScheduledFixture scheduled(int size) {
        var f=fixture(size,size,size); var r=results.finalizeSubmission(f.submission()); var c=publishRule(r,0,rule(due));
        return new ScheduledFixture(f,r,c,worker().register(f.submission(),r.id(),c.id()));
    }
    ScheduledRelease saved(ScheduledFixture f) { return rc(()->repository().find(f.attempt().submission(),false).orElseThrow()); }
    <T> T rc(java.util.function.Supplier<T> action) {
        return uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions.readCommitted(manager).execute(s->action.get());
    }
    ResultDisclosure.Decisions decisions(ScheduledFixture f,UUID requester) {
        return rc(()->{
            var persisted=context.getBean(uk.gegc.quizmaker.features.result.domain.repository.AutomaticResultRepository.class)
                    .find(f.attempt().submission()).orElseThrow();
            var b=ResultDisclosure.Binding.of(persisted);
            var rule=new JdbcResultReleaseRepository(named()).scheduledRule(persisted.id()).orElseThrow();
            var release=new JdbcResultReleaseRepository(named()).find(persisted.id());
            return context.getBean(ResultDisclosureService.class).evaluate(new ResultDisclosure.Context(1,
                    new ResultDisclosure.Audience(ResultDisclosure.Access.VERIFIED,b.attemptId(),requester,ownerId),
                    new ResultDisclosure.Policy(1,b,rule.family(),rule.categories()),
                    new ResultDisclosure.AttemptFacts(b,lifecycle.lock(b.attemptId()).state()),
                    ResultDisclosure.ResultFacts.finalized(persisted),new ResultDisclosure.ReleaseFacts(1,b,persisted.id(),
                        release.isPresent()?ResultDisclosure.ReleaseState.RELEASED:ResultDisclosure.ReleaseState.PENDING),
                    ResultDisclosure.ReviewAccess.WITHHELD,EnumSet.allOf(ResultDisclosure.Category.class)));
        });
    }
    @Test void scheduledSavedInstantAndRuleControlRealReleaseAndDisclosureAcrossRestartAndTimezoneChange() {
        var f=scheduled(3); var later=publishRule(f.result(),1,rule(due.plusSeconds(3600)));
        assertThat(later.id()).isNotEqualTo(f.configuration().id());
        time.set(due.minusMillis(1));
        assertThat(worker().execute(f.attempt().submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.NOT_DUE);
        assertThat(saved(f)).isEqualTo(f.work());
        assertThat(view(f.attempt().attempt()).result()).isNull();
        assertThat(decisions(f,ownerId).category(ResultDisclosure.Category.TOTAL_SCORE).outcome()).isEqualTo(ResultDisclosure.Outcome.PENDING);
        var original=TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo")); time.set(due);
                var released=reconstructedWorker().execute(f.attempt().submission());
            assertThat(released.outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
            assertThat(released.release().releasedAt()).isEqualTo(due);
            assertThat(released.release().id()).isEqualTo(f.work().eventId());
            time.set(due.plusSeconds(7200));
            assertThat(worker().execute(f.attempt().submission()).release()).isEqualTo(released.release());
        } finally { TimeZone.setDefault(original); }
        assertThat(saved(f).configurationId()).isEqualTo(f.configuration().id());
        assertThat(saved(f).state()).isEqualTo(ScheduledRelease.State.RELEASED);
        assertThat(releaseEvents()).isEqualTo(1);
        var allowed=decisions(f,ownerId);
        assertThat(allowed.allows(ResultDisclosure.Category.TOTAL_SCORE)).isTrue();
        assertThat(allowed.allows(ResultDisclosure.Category.PASS_FAIL)).isTrue();
        for(var category:ResultDisclosure.Category.values()) if(category!=ResultDisclosure.Category.TOTAL_SCORE && category!=ResultDisclosure.Category.PASS_FAIL)
            assertThat(allowed.allows(category)).as(category.name()).isFalse();
        assertThat(decisions(f,UUID.randomUUID()).categories().values()).allMatch(d->d.outcome()==ResultDisclosure.Outcome.DENY);
        var rendered=view(f.attempt().attempt()).result();
        assertThat(rendered.totalScore().earned()).isEqualTo(3);
        assertThat(rendered.items()).isNull(); assertThat(rendered.reviewAvailable()).isNull();
        assertThat(rc(()->context.getBean(uk.gegc.quizmaker.features.result.domain.repository.AutomaticResultRepository.class)
                .find(f.attempt().submission()).orElseThrow())).isEqualTo(f.result());
    }
    @Test void scheduledOrdinaryImmediateWorkerCannotBypassScheduleAndBindingCannotReplaceAlreadyReleasedResult() {
        var f=scheduled(1);
        reject(f.attempt().submission(),ResultReleaseException.Reason.UNSUPPORTED);
        assertThat(count("attempt_result_release")).isZero();
        assertThat(worker().register(f.attempt().submission(),f.result().id(),f.configuration().id())).isEqualTo(f.work());
        var other=fixture(1,1,1); var result=results.finalizeSubmission(other.submission());
        releases.release(other.submission()); var config=publishRule(result,0,rule(due));
        assertThatThrownBy(()->worker().register(other.submission(),result.id(),config.id())).isInstanceOf(ResultReleaseException.class);
        time.set(due); assertThat(worker().execute(f.attempt().submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
    }
    @Test void scheduledWrongConfigurationResultAndDualTriggerAreRejectedWithoutRegisteringWork() {
        var f=fixture(1,1,1); var result=results.finalizeSubmission(f.submission());
        var manual=ReleaseConfiguration.formal(1,Set.of(ReleaseConfiguration.Trigger.MANUAL),null,null);
        var c=publishRule(result,0,manual);
        assertThatThrownBy(()->worker().register(f.submission(),result.id(),c.id())).isInstanceOf(ResultReleaseException.class);
        assertThatThrownBy(()->worker().register(f.submission(),result.id(),UUID.randomUUID())).isInstanceOf(ResultReleaseException.class);
        var good=publishRule(result,1,rule(due));
        assertThatThrownBy(()->worker().register(f.submission(),UUID.randomUUID(),good.id())).isInstanceOf(ResultReleaseException.class);
        assertThat(count("attempt_scheduled_release")).isZero();
        var dual=ReleaseConfiguration.formal(1,Set.of(ReleaseConfiguration.Trigger.MANUAL,ReleaseConfiguration.Trigger.SCHEDULED),null,
                new ReleaseConfiguration.ScheduleInput(LocalDateTime.ofInstant(due,ZoneOffset.UTC),"Europe/London",null));
        var both=publishRule(result,2,dual);
        assertThatThrownBy(()->worker().register(f.submission(),result.id(),both.id())).isInstanceOf(ResultReleaseException.class);
        assertThat(worker().register(f.submission(),result.id(),good.id()).state()).isEqualTo(ScheduledRelease.State.PENDING);
    }
    @Test void scheduledCorruptedCurrentResultIsQuarantinedWithoutGuessingAndCannotAutoResume() {
        var f=scheduled(2); time.set(due);
        sql.update("UPDATE attempt_automatic_result SET policy_hash=? WHERE id=UUID_TO_BIN(?)","b".repeat(64),f.result().id().toString());
        var refused=worker().execute(f.attempt().submission());
        assertThat(refused.outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.REVIEW);
        assertThat(saved(f).lastFailure()).isEqualTo(ResultReleaseException.Reason.CORRUPT);
        assertThat(count("attempt_result_release")).isZero();
        sql.update("UPDATE attempt_automatic_result SET policy_hash=? WHERE id=UUID_TO_BIN(?)",f.result().policyHash(),f.result().id().toString());
        assertThat(worker().execute(f.attempt().submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.REVIEW);
        var control=scheduled(1); assertThat(worker().execute(control.attempt().submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
    }
    @ParameterizedTest @ValueSource(strings={"trace","release","work"})
    void scheduledReachedWriteFailureRollsBackReleaseTraceAndCompletionBeforeOneSuccessfulRetry(String stage) {
        var f=scheduled(2); time.set(due); var reached=new AtomicBoolean();
        observer().afterSql=(statement,connection)->{
            String prefix=switch(stage) { case "trace"->"INSERT INTO attempt_trace_event"; case "release"->"INSERT INTO attempt_result_release"; default->"UPDATE attempt_scheduled_release"; };
            if(statement.stripLeading().startsWith(prefix) && reached.compareAndSet(false,true)) throw new SQLException("private-scheduled-fault","08006");
        };
        assertThat(worker().execute(f.attempt().submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.DEFERRED);
        assertThat(reached).isTrue(); observer().reset();
        assertThat(count("attempt_result_release")).isZero(); assertThat(releaseEvents()).isZero();
        var retry=saved(f); assertThat(retry.state()).isEqualTo(ScheduledRelease.State.RETRY); assertThat(retry.failures()).isEqualTo(1);
        assertThat(retry.nextAt()).isEqualTo(due.plusSeconds(60));
        assertThat(view(f.attempt().attempt()).result()).isNull();
        time.set(retry.nextAt()); var success=worker().execute(f.attempt().submission());
        assertThat(success.outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
        assertThat(success.release().id()).isEqualTo(f.work().eventId());
        assertThat(worker().execute(f.attempt().submission()).release()).isEqualTo(success.release());
        assertThat(releaseEvents()).isEqualTo(1);
    }
    @Test void scheduledLostCommitAcknowledgementReconcilesCommittedWorkWithoutSpendingRetryBudget() {
        var f=scheduled(1); time.set(due); var reached=new AtomicBoolean();
        observer().afterSql=(statement,connection)->{
            if(statement.stripLeading().startsWith("UPDATE attempt_scheduled_release") && reached.compareAndSet(false,true)) observer().failAfterCommit.set(true);
        };
        var result=worker().execute(f.attempt().submission()); observer().reset();
        assertThat(reached).isTrue(); assertThat(result.outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.REPLAYED);
        assertThat(saved(f).failures()).isZero(); assertThat(releaseEvents()).isEqualTo(1);
        assertThat(reconstructedWorker().execute(f.attempt().submission()).release()).isEqualTo(result.release());
        assertThat(notificationEvents()).isOne();
        assertThat(reconstructedEventReader().find(f.work().eventId())).isPresent();
    }
    @Test void scheduledThreeRetriesAndExhaustionSurviveReconstructionAndNeverOpenResultEarly() {
        var f=scheduled(1); time.set(due);
        for(int i=0;i<4;i++) {
            var at=time.get();
            observer().afterSql=(statement,connection)->{ if(statement.stripLeading().startsWith("INSERT INTO attempt_result_release")) throw new SQLException("private-retry","08006"); };
            var failed=worker().execute(f.attempt().submission()); observer().reset();
            var state=saved(f); assertThat(state.failures()).isEqualTo(i+1);
            if(i<3) {
                assertThat(failed.outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.DEFERRED);
                assertThat(state.nextAt()).isEqualTo(at.plusSeconds(List.of(60,300,900).get(i)));
                time.set(state.nextAt().minusMillis(1));
                assertThat(worker().execute(f.attempt().submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.NOT_DUE);
                assertThat(saved(f)).isEqualTo(state); time.set(state.nextAt());
            } else assertThat(failed.outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.REVIEW);
        }
        assertThat(worker().execute(f.attempt().submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.REVIEW);
        assertThat(count("attempt_result_release")).isZero(); assertThat(releaseEvents()).isZero();
    }
    @Test void scheduledDuplicateWorkersConvergeAfterReachedReleaseWrite() throws Exception {
        var f=scheduled(1); time.set(due);
        var inserted=new CountDownLatch(1); var finish=new CountDownLatch(1); var competing=new CountDownLatch(1);
        observer().afterSql=(statement,connection)->{ if(statement.stripLeading().startsWith("INSERT INTO attempt_result_release")) { inserted.countDown(); await(finish); } };
        observer().beforeSql=(statement,connection)->{ if(inserted.getCount()==0 && statement.contains("FOR UPDATE OF i,l")) competing.countDown(); };
        var pool=Executors.newFixedThreadPool(2);
        try {
            var holder=pool.submit(()->worker().execute(f.attempt().submission())); await(inserted);
            var peer=pool.submit(()->worker().execute(f.attempt().submission())); await(competing);
            assertThat(peer.isDone()).isFalse(); assertThat(count("attempt_result_release")).isZero(); finish.countDown();
            var a=holder.get(20,TimeUnit.SECONDS); var b=peer.get(20,TimeUnit.SECONDS);
            assertThat(a.outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
            assertThat(b.outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.REPLAYED);
            assertThat(a.release()).isEqualTo(b.release());
        } finally { finish.countDown(); observer().reset(); pool.shutdownNow(); assertThat(pool.awaitTermination(10,TimeUnit.SECONDS)).isTrue(); }
        assertThat(releaseEvents()).isEqualTo(1);
        assertThat(eventReader().scan(null, 10).events()).extracting(ResultNotificationEvent::id).containsExactly(f.work().eventId());
    }
    @ParameterizedTest @ValueSource(booleans={true,false})
    void scheduledIndependentParticipantsCommitWithSharedOrUnrelatedRevisions(boolean shared) throws Exception {
        var first=scheduled(2);
        var firstParticipant=ownerId;
        var firstUsername = username;
        username="acceptance-scheduled-peer-"+UUID.randomUUID().toString().substring(0,8);
        ownerId=user(username,true);
        // The current dark practice boundary admits the owner or an effective full-content editor.
        // This is a real second authorized participant, not a replacement subject fixture.
        grant(ownerId,"ATTEMPT_READ","ATTEMPT_CREATE","QUESTION_UPDATE","QUIZ_MODERATE"); authenticate(username);
        UUID peerSubmission;
        AutomaticResult result;
        if(shared) {
            var start=starts.start(command(first.result().quizRevisionId(),AnswerOrder.AUTHORED,"scheduled-peer-"+UUID.randomUUID()));
            var items=delivery.read(start.attemptId()).form().items();
            for(int i=0;i<items.size();i++) responses.accept(new ResponseAcceptanceService.Command(start.attemptId(),items.get(i).id(),i+1,
                    CommandReceipt.Key.from("scheduled-peer-answer-"+UUID.randomUUID()),items.get(i).type(),input(items.get(i),true)));
            var submit=submissions.submit(new AttemptSubmissionService.Command(start.attemptId(),3,true,CommandReceipt.Key.from("scheduled-peer-submit-"+UUID.randomUUID())));
            peerSubmission=submit.submissionId(); result=results.finalizeSubmission(peerSubmission);
            worker().register(peerSubmission,result.id(),first.configuration().id());
        } else {
            var second=scheduled(2); peerSubmission=second.attempt().submission(); result=second.result();
        }
        assertThat(ownerId).isNotEqualTo(firstParticipant);
        assertThat(sql.queryForObject("SELECT BIN_TO_UUID(user_id) FROM attempt_participant_subject WHERE attempt_id=UUID_TO_BIN(?)",String.class,result.attemptId().toString())).isEqualTo(ownerId.toString());
        assertThat(sql.queryForObject("SELECT BIN_TO_UUID(user_id) FROM attempt_participant_subject WHERE attempt_id=UUID_TO_BIN(?)",String.class,first.result().attemptId().toString())).isEqualTo(firstParticipant.toString());
        assertThat(result.quizRevisionId().equals(first.result().quizRevisionId())).isEqualTo(shared);
        time.set(due);
        var inserted=new CountDownLatch(1); var finish=new CountDownLatch(1); var firstWrite=new AtomicBoolean();
        observer().afterSql=(statement,connection)->{ if(statement.stripLeading().startsWith("INSERT INTO attempt_result_release") && firstWrite.compareAndSet(false,true)) { inserted.countDown(); await(finish); } };
        var pool=Executors.newFixedThreadPool(2);
        try {
            var holder=pool.submit(()->worker().execute(first.attempt().submission())); await(inserted);
            var peer=pool.submit(()->worker().execute(peerSubmission));
            assertThat(peer.get(20,TimeUnit.SECONDS).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
            assertThat(holder.isDone()).isFalse(); assertThat(releaseEvents()).isEqualTo(1);
            finish.countDown(); assertThat(holder.get(20,TimeUnit.SECONDS).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
        } finally { finish.countDown(); observer().reset(); pool.shutdownNow(); assertThat(pool.awaitTermination(10,TimeUnit.SECONDS)).isTrue(); }
        assertThat(releaseEvents()).isEqualTo(2);
        var events = eventReader().scan(null, 10).events();
        assertThat(events).extracting(ResultNotificationEvent::targetId).containsExactlyInAnyOrder(first.result().id(), result.id());
        var firstEvent = first.work().eventId();
        var peerEvent = events.stream().filter(event -> event.targetId().equals(result.id())).findFirst().orElseThrow().id();
        var notices = context.getBean(ResultNoticeService.class);
        assertThat(notices.consume(peerEvent)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        assertThat(notices.consume(firstEvent)).isEqualTo(ResultNoticeService.Receipt.CREATED);
        assertThat(notices.read(firstEvent)).isEmpty();
        assertThat(notices.read(peerEvent).orElseThrow().attemptId()).isEqualTo(result.attemptId());
        authenticate(firstUsername);
        assertThat(notices.read(peerEvent)).isEmpty();
        assertThat(notices.read(firstEvent).orElseThrow().attemptId()).isEqualTo(first.result().attemptId());
        rc(() -> sql.update("""
                DELETE rp FROM role_permissions rp JOIN user_roles ur ON ur.role_id=rp.role_id
                JOIN permissions p ON p.permission_id=rp.permission_id
                WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name='ATTEMPT_READ'
                """, firstParticipant.toString()));
        assertThat(notices.read(firstEvent)).isEmpty();
        assertThat(notices.markRead(firstEvent)).isEmpty();
        assertThat(count("result_notice")).isEqualTo(2);
    }
    @Test void scheduledBoundedBatchesDoNotStarveHealthyJobsBehindPoisonAndFutureRows() {
        var poison=scheduled(1); var good=scheduled(1); var future=scheduled(1);
        sql.update("UPDATE attempt_automatic_result SET policy_hash=? WHERE id=UUID_TO_BIN(?)","b".repeat(64),poison.result().id().toString());
        // The third row is not yet due; its original captured schedule stays immutable.
        sql.update("UPDATE attempt_scheduled_release SET work_state='RETRY',failures=1,row_version=1,last_failure='UNAVAILABLE',next_at=? WHERE submission_id=UUID_TO_BIN(?)",
                Timestamp.from(due.plusSeconds(60)),future.attempt().submission().toString());
        time.set(due); ScheduledResultReleaseService.Cursor cursor=null; int reviewed=0,released=0,examined=0;
        do {
            var page=worker().runBatch(1,cursor); reviewed+=page.review(); released+=page.released(); examined+=page.examined(); cursor=page.next();
        } while(cursor!=null);
        assertThat(reviewed).isEqualTo(1); assertThat(released).isEqualTo(1); assertThat(examined).isEqualTo(2);
        assertThat(saved(poison).state()).isEqualTo(ScheduledRelease.State.REVIEW);
        assertThat(saved(good).state()).isEqualTo(ScheduledRelease.State.RELEASED);
        assertThat(saved(future).state()).isEqualTo(ScheduledRelease.State.RETRY);
    }
    @Test void scheduledReleaseIsIndependentRcAndConnectionIsolationReturnsToOuterRrAfterRollback() {
        var f=scheduled(1); time.set(due); var reached=new AtomicBoolean();
        observer().beforeSql=(statement,connection)->{ if(statement.contains("FOR UPDATE OF i,l")) {
            assertThat(DataSourceUtils.getConnection(source).getTransactionIsolation()).isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
            reached.set(true);
        } };
        var rr=new TransactionTemplate(manager); rr.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        rr.executeWithoutResult(s->{
            assertThat(sql.queryForObject("SELECT @@transaction_isolation",String.class)).isEqualTo("REPEATABLE-READ");
            worker().execute(f.attempt().submission());
            assertThat(sql.queryForObject("SELECT @@transaction_isolation",String.class)).isEqualTo("REPEATABLE-READ"); s.setRollbackOnly();
        });
        observer().reset(); assertThat(reached).isTrue();
        assertThat(saved(f).state()).isEqualTo(ScheduledRelease.State.RELEASED); assertThat(releaseEvents()).isEqualTo(1);
    }
    @Test void scheduledWorkQueriesStayBoundedForThreeParentsWithOneOrTwentyItems() {
        var totals=new ArrayList<Integer>();
        var readTotals=new ArrayList<Integer>();
        var eventScanTotals=new ArrayList<Integer>();
        for(int size:List.of(1,20)) {
            var fixtures=new ArrayList<ScheduledFixture>();
            for(int i=0;i<3;i++) fixtures.add(scheduled(size));
            time.set(due); observer().reset();
            for(var f:fixtures) assertThat(worker().execute(f.attempt().submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
            totals.add(observer().selects.size());
            assertThat(observer().selects).noneMatch(s->s.contains("normalized_response") || s.contains("canonical_json")
                    || s.contains("question_text") || s.contains("attempt_automatic_grade") || s.contains("documents"));
            observer().reset();
            for(var f:fixtures) {
                var projected=view(f.attempt().attempt()).result();
                assertThat(projected.totalScore().possible()).isEqualTo(size); assertThat(projected.items()).isNull();
            }
            readTotals.add(observer().selects.size());
            observer().reset();
            assertThat(eventReader().scan(null, 10).events()).hasSize(size == 1 ? 3 : 6);
            eventScanTotals.add(observer().selects.size());
            assertThat(observer().selects).allSatisfy(statement -> assertThat(statement).doesNotContain(
                    "attempt_automatic_grade", "question_revisions", "canonical_content", "attempt_accepted_response"));
        }
        assertThat(totals.get(1)).isEqualTo(totals.get(0)); assertThat(totals.get(0)).isLessThan(70);
        assertThat(readTotals.get(1)).isEqualTo(readTotals.get(0)); assertThat(readTotals.get(0)).isLessThan(150);
        assertThat(eventScanTotals).containsExactly(1, 1);
        System.out.println("Scheduled release SQL for three parents at 1/20 items: "+totals);
        System.out.println("Scheduled participant-read SQL for three parents at 1/20 items: "+readTotals);
    }
    @Test void scheduledDatabaseRejectsBindingMutationAndMissingRetryTimeAndValidWorkStillRuns() {
        var f=scheduled(1);
        assertThatThrownBy(()->sql.update("UPDATE attempt_scheduled_release SET configuration_hash=? WHERE submission_id=UUID_TO_BIN(?)","b".repeat(64),f.attempt().submission().toString()))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->sql.update("UPDATE attempt_scheduled_release SET next_at=NULL WHERE submission_id=UUID_TO_BIN(?)",f.attempt().submission().toString()))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        time.set(due); assertThat(worker().execute(f.attempt().submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
    }
    @Test void scheduledCurrentHttpAuthorityAndWithheldFieldsRemainIndependentOfCommittedRelease() throws Exception {
        var f=scheduled(2); time.set(due); worker().execute(f.attempt().submission()); var mvc=mvc();
        mvc.perform(get("/api/v2/attempts/{id}",f.attempt().attempt()).principal(SecurityContextHolder.getContext().getAuthentication()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.totalScore.earned").value(2))
                .andExpect(jsonPath("$.result.items").doesNotExist()).andExpect(jsonPath("$.result.reviewAvailable").doesNotExist());
        var foreign="acceptance-scheduled-"+UUID.randomUUID().toString().substring(0,8);
        var other=user(foreign,true); grant(other,"ATTEMPT_READ","ATTEMPT_CREATE"); authenticate(foreign);
        mvc.perform(get("/api/v2/attempts/{id}",f.attempt().attempt()).principal(SecurityContextHolder.getContext().getAuthentication()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.status").value(404));
        SecurityContextHolder.clearContext();
        mvc.perform(get("/api/v2/attempts/{id}",f.attempt().attempt())).andExpect(status().isUnauthorized());
        authenticate(username);
        sql.update("DELETE rp FROM role_permissions rp JOIN user_roles ur ON ur.role_id=rp.role_id JOIN permissions p ON p.permission_id=rp.permission_id WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name='ATTEMPT_READ'",ownerId.toString());
        mvc.perform(get("/api/v2/attempts/{id}",f.attempt().attempt()).principal(SecurityContextHolder.getContext().getAuthentication()))
                .andExpect(status().isNotFound());
        grant(ownerId,"ATTEMPT_READ");
        mvc.perform(get("/api/v2/attempts/{id}",f.attempt().attempt()).principal(SecurityContextHolder.getContext().getAuthentication()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.totalScore.earned").value(2));
        assertThat(releaseEvents()).isEqualTo(1); verifyNoInteractions(legacy);
    }
    @Test void scheduledUnknownFutureConfigurationWithValidDigestNeverFallsBackToImmediate() {
        var f=fixture(1,1,1); var result=results.finalizeSubmission(f.submission()); var c=publishRule(result,0,rule(due));
        var format=new uk.gegc.quizmaker.features.result.infra.release.ReleaseConfigurationFormat();
        var future=format.encode(c.rule()).replace("\"version\":1","\"version\":2");
        var hash=uk.gegc.quizmaker.features.result.infra.release.ReleaseConfigurationFormat.hash(future);
        var id=UUID.randomUUID();
        sql.update("INSERT INTO result_release_configurations(id,quiz_id,revision_id,publication_version,configuration_hash,canonical_configuration,published_by,published_at) SELECT UUID_TO_BIN(?),quiz_id,revision_id,publication_version+1,?,?,published_by,published_at FROM result_release_configurations WHERE id=UUID_TO_BIN(?)",
                id.toString(),hash,future,c.id().toString());
        assertThatThrownBy(()->worker().register(f.submission(),result.id(),id)).isInstanceOf(ResultReleaseException.class);
        assertThat(count("attempt_scheduled_release")).isZero();
        // A persisted newer-writer fixture proves old-worker refusal, not a v2 configuration writer.
        rc(()->{ repository().insert(new ScheduledRelease(f.submission(),result.id(),id,hash,UUID.randomUUID(),due,time.get(),
                ScheduledRelease.State.PENDING,0,0,due,null)); return null; });
        time.set(due);
        assertThat(worker().execute(f.submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.REVIEW);
        assertThat(count("attempt_result_release")).isZero();
        assertThatThrownBy(()->view(f.attempt())).isInstanceOf(uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException.class);
        var control=scheduled(1); assertThat(worker().execute(control.attempt().submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
    }
    @Test void scheduledRegistrationAndImmediateWorkerSerializeBeforeAnyEarlyRelease() throws Exception {
        var f=fixture(1,1,1); var result=results.finalizeSubmission(f.submission()); var c=publishRule(result,0,rule(due));
        var inserted=new CountDownLatch(1); var finish=new CountDownLatch(1); var competing=new CountDownLatch(1);
        observer().afterSql=(statement,connection)->{ if(statement.stripLeading().startsWith("INSERT INTO attempt_scheduled_release")) { inserted.countDown(); await(finish); } };
        observer().beforeSql=(statement,connection)->{ if(inserted.getCount()==0 && statement.contains("FROM attempt_finalization_intent i") && !statement.contains("FOR UPDATE OF i,l")) competing.countDown(); };
        var pool=Executors.newFixedThreadPool(2);
        try {
            var registering=pool.submit(()->worker().register(f.submission(),result.id(),c.id())); await(inserted);
            var immediate=pool.submit(()->{ try { releases.release(f.submission()); return null; } catch(ResultReleaseException e) { return e.reason(); } });
            await(competing); assertThat(immediate.isDone()).isFalse(); finish.countDown();
            assertThat(registering.get(20,TimeUnit.SECONDS).resultId()).isEqualTo(result.id());
            assertThat(immediate.get(20,TimeUnit.SECONDS)).isEqualTo(ResultReleaseException.Reason.UNSUPPORTED);
        } finally { finish.countDown(); observer().reset(); pool.shutdownNow(); assertThat(pool.awaitTermination(10,TimeUnit.SECONDS)).isTrue(); }
        assertThat(count("attempt_result_release")).isZero();
    }
    @Test void scheduledLostRegistrationAcknowledgementRetainsOneImmutableIdentityOnRetry() {
        var f=fixture(1,1,1); var result=results.finalizeSubmission(f.submission()); var c=publishRule(result,0,rule(due)); var reached=new AtomicBoolean();
        observer().afterSql=(statement,connection)->{ if(statement.stripLeading().startsWith("INSERT INTO attempt_scheduled_release") && reached.compareAndSet(false,true)) observer().failAfterCommit.set(true); };
        assertThatThrownBy(()->worker().register(f.submission(),result.id(),c.id())).isInstanceOf(ResultReleaseException.class);
        observer().reset(); assertThat(reached).isTrue();
        var stored=rc(()->repository().find(f.submission(),false).orElseThrow());
        assertThat(worker().register(f.submission(),result.id(),c.id())).isEqualTo(stored);
        assertThat(count("attempt_scheduled_release")).isEqualTo(1);
        time.set(due); assertThat(worker().execute(f.submission()).release().id()).isEqualTo(stored.eventId());
    }
    @Test void scheduledRegistrationFailureAfterInsertRollsBackAndSamePathCanRegister() {
        var f=fixture(1,1,1); var result=results.finalizeSubmission(f.submission()); var c=publishRule(result,0,rule(due)); var reached=new AtomicBoolean();
        observer().afterSql=(statement,connection)->{ if(statement.stripLeading().startsWith("INSERT INTO attempt_scheduled_release") && reached.compareAndSet(false,true)) throw new SQLException("private-register-fault","08006"); };
        assertThatThrownBy(()->worker().register(f.submission(),result.id(),c.id())).isInstanceOf(ResultReleaseException.class);
        observer().reset(); assertThat(reached).isTrue(); assertThat(count("attempt_scheduled_release")).isZero();
        assertThat(count("attempt_result_release")).isZero();
        var registered=worker().register(f.submission(),result.id(),c.id());
        time.set(due); assertThat(reconstructedWorker().execute(f.submission()).release().id()).isEqualTo(registered.eventId());
    }
    @Test void scheduledDueCursorUsesCoveringOrderWithoutFilesort() {
        scheduled(1); scheduled(1); scheduled(1);
        for(String suffix:List.of("", " AND (next_at>? OR (next_at=? AND submission_id>UUID_TO_BIN(?)))")) {
            Object[] args=suffix.isEmpty()?new Object[]{Timestamp.from(due)}:
                    new Object[]{Timestamp.from(due),Timestamp.from(due.minusSeconds(1)),Timestamp.from(due.minusSeconds(1)),UUID.randomUUID().toString()};
            var plan=sql.queryForMap("EXPLAIN SELECT next_at,BIN_TO_UUID(submission_id) submission FROM attempt_scheduled_release FORCE INDEX (ix_scheduled_due) WHERE work_state IN ('PENDING','RETRY') AND next_at<=?"+suffix+" ORDER BY next_at,submission_id LIMIT 1",args);
            assertThat(plan.get("key")).isEqualTo("ix_scheduled_due");
            assertThat(String.valueOf(plan.get("Extra"))).doesNotContainIgnoringCase("filesort");
            System.out.println("Scheduled due query plan: key="+plan.get("key")+", type="+plan.get("type")+", extra="+plan.get("Extra"));
        }
    }
    @Test void scheduledDriverFailureIsRedactedBeforeTransactionLoggingAndRetryStillSucceeds() {
        var f=scheduled(1); time.set(due); var reached=new AtomicBoolean();
        var logger=(Logger)LoggerFactory.getLogger("org.springframework.transaction.support.TransactionTemplate");
        var old=logger.getLevel(); var logs=new ListAppender<ILoggingEvent>(); logs.start(); logger.addAppender(logs); logger.setLevel(Level.TRACE);
        try {
            observer().afterSql=(statement,connection)->{ if(statement.contains("FOR UPDATE OF i,l") && reached.compareAndSet(false,true)) throw new SQLException("private-scheduled-driver-marker","08006"); };
            assertThat(worker().execute(f.attempt().submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.DEFERRED);
            assertThat(reached).isTrue();
            assertThat(logs.list).anyMatch(e->e.getThrowableProxy()!=null);
            assertThat(logs.list).noneMatch(e->e.getFormattedMessage().contains("private-scheduled-driver-marker")
                    || e.getThrowableProxy()!=null && ThrowableProxyUtil.asString(e.getThrowableProxy()).contains("private-scheduled-driver-marker"));
        } finally { observer().reset(); logger.detachAppender(logs); logger.setLevel(old); logs.stop(); }
        time.set(saved(f).nextAt());
        assertThat(reconstructedWorker().execute(f.attempt().submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
    }
    @ParameterizedTest @CsvSource({"find,0,UNAVAILABLE","insert,0,UNAVAILABLE",
            "find,1205,BUSY","insert,1205,BUSY","find,1213,RETRYABLE","insert,1213,RETRYABLE"})
    void scheduledReleaseFailureIsSanitizedBeforeNestedProxyLogging(String operation,int code,ResultReleaseException.Reason reason) {
        var f=scheduled(1); time.set(due); var reached=new AtomicBoolean();
        var requestThread=Thread.currentThread();
        var captured=new ListAppender<ILoggingEvent>() {
            @Override protected void append(ILoggingEvent event) {
                if(Thread.currentThread()==requestThread) { event.prepareForDeferredProcessing(); super.append(event); }
            }
        };
        var root=(Logger)LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        var loggers=List.of((Logger)LoggerFactory.getLogger(TransactionInterceptor.class),
                (Logger)LoggerFactory.getLogger(TransactionTemplate.class));
        var levels=new HashMap<Logger,Level>();
        captured.setContext(root.getLoggerContext()); captured.start(); root.addAppender(captured);
        loggers.forEach(logger->{ levels.put(logger,logger.getLevel()); logger.setLevel(Level.TRACE); });
        try {
            observer().afterSql=(statement,connection)->{
                boolean target=operation.equals("find")?statement.contains("FROM attempt_result_release r JOIN")
                        :statement.stripLeading().startsWith("INSERT INTO attempt_result_release");
                if(target && reached.compareAndSet(false,true)) {
                    var failure=new SQLException("private-release-driver-message",code==1213?"40001":code==1205?"HY000":"08006",code);
                    failure.initCause(new IllegalStateException("private-release-driver-cause"));
                    failure.addSuppressed(new IllegalStateException("private-release-driver-suppressed"));
                    failure.setNextException(new SQLException("private-release-driver-next","08006")); throw failure;
                }
            };
            var failed=worker().execute(f.attempt().submission()); observer().reset();
            assertThat(reached).isTrue(); assertThat(failed.outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.DEFERRED);
            assertThat(failed.reason()).isEqualTo(reason);
            assertThat(count("attempt_result_release")).isZero(); assertThat(releaseEvents()).isZero();
            var retry=saved(f); assertThat(retry.state()).isEqualTo(ScheduledRelease.State.RETRY); assertThat(retry.failures()).isEqualTo(1);
            time.set(retry.nextAt()); var success=reconstructedWorker().execute(f.attempt().submission());
            assertThat(success.outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
            assertThat(worker().execute(f.attempt().submission()).release()).isEqualTo(success.release());
            assertThat(releaseEvents()).isEqualTo(1);
            // The participant submission lookup is another entry point on the same repository proxy.
            var lookupReached=new AtomicBoolean();
            observer().afterSql=(statement,connection)->{
                if(statement.contains("FROM attempt_submission WHERE attempt_id=") && lookupReached.compareAndSet(false,true))
                    throw new SQLException("private-release-driver-lookup","08006");
            };
            assertThatThrownBy(()->rc(()->context.getBean(ResultReleaseRepository.class).submission(f.attempt().attempt())))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            observer().reset(); assertThat(lookupReached).isTrue();
            assertThat(rc(()->context.getBean(ResultReleaseRepository.class).submission(f.attempt().attempt())))
                    .contains(f.attempt().submission());
            assertThat(captured.list).anySatisfy(event->{
                assertThat(event.getLoggerName()).isEqualTo(TransactionInterceptor.class.getName());
                assertThat(event.getLevel()).isEqualTo(Level.TRACE);
                assertThat(event.getFormattedMessage()).contains("JdbcResultReleaseRepository."+operation+"]","after exception");
            });
            assertThat(captured.list).anySatisfy(event->{
                assertThat(event.getLoggerName()).isEqualTo(TransactionInterceptor.class.getName());
                assertThat(event.getFormattedMessage()).contains("JdbcResultReleaseRepository.submission]","after exception");
            });
            assertThat(captured.list).allSatisfy(event->{
                assertThat(event.getFormattedMessage()).doesNotContain("private-release-driver-","SQL [");
                if(event.getThrowableProxy()!=null) assertThat(ThrowableProxyUtil.asString(event.getThrowableProxy()))
                        .doesNotContain("private-release-driver-","SQL [");
            });
        } finally {
            observer().reset(); loggers.forEach(logger->logger.setLevel(levels.get(logger)));
            root.detachAppender(captured); captured.stop();
        }
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void scheduledLateRegistrationWaitsForClockRecoveryAndKeepsReplayConsistent(boolean loseAcknowledgement) {
        var registered=due.plusSeconds(10); time.set(registered); var f=scheduled(1);
        assertThat(f.work().registeredAt()).isEqualTo(registered);
        time.set(due.plusSeconds(9));
        assertThat(reconstructedWorker().execute(f.attempt().submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.NOT_DUE);
        time.set(registered.minusNanos(1));
        assertThat(worker().execute(f.attempt().submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.NOT_DUE);
        assertThat(saved(f)).isEqualTo(f.work());
        assertThat(count("attempt_result_release")).isZero(); assertThat(releaseEvents()).isZero();
        assertThat(view(f.attempt().attempt()).result()).isNull();
        var reached=new AtomicBoolean();
        observer().afterSql=(statement,connection)->{
            if(statement.stripLeading().startsWith("UPDATE attempt_scheduled_release") && reached.compareAndSet(false,true)
                    && loseAcknowledgement) observer().failAfterCommit.set(true);
        };
        time.set(registered);
        var success=reconstructedWorker().execute(f.attempt().submission()); observer().reset();
        assertThat(reached).isTrue();
        assertThat(success.outcome()).isEqualTo(loseAcknowledgement?ScheduledResultReleaseService.Outcome.REPLAYED:ScheduledResultReleaseService.Outcome.RELEASED);
        assertThat(success.release().releasedAt()).isEqualTo(registered);
        assertThat(success.release().id()).isEqualTo(f.work().eventId());
        var completed=saved(f); assertThat(completed.state()).isEqualTo(ScheduledRelease.State.RELEASED); assertThat(completed.failures()).isZero();
        for(var at:List.of(registered.plusSeconds(20),registered.minusSeconds(1))) {
            time.set(at); var replay=worker().execute(f.attempt().submission());
            assertThat(replay.outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.REPLAYED);
            assertThat(replay.release()).isEqualTo(success.release()); assertThat(saved(f)).isEqualTo(completed);
        }
        assertThat(releaseEvents()).isEqualTo(1);
        assertThat(view(f.attempt().attempt()).result().totalScore().earned()).isEqualTo(1);
    }
    @Test void scheduledConcurrentFailuresOfSameWorkVersionSpendOnlyOneRetry() throws Exception {
        var f=scheduled(1); time.set(due);
        var firstThread=new AtomicReference<Thread>(); var reads=new AtomicInteger();
        var recovering=new CountDownLatch(1); var resume=new CountDownLatch(1);
        observer().afterSql=(statement,connection)->{ if(statement.stripLeading().startsWith("INSERT INTO attempt_result_release")) throw new SQLException("private-peer-fault","08006"); };
        observer().beforeSql=(statement,connection)->{
            if(Thread.currentThread()==firstThread.get() && statement.contains("FROM attempt_scheduled_release WHERE")
                    && statement.contains("FOR UPDATE") && reads.incrementAndGet()==2) { recovering.countDown(); await(resume); }
        };
        var pool=Executors.newFixedThreadPool(2);
        try {
            var first=pool.submit(()->{ firstThread.set(Thread.currentThread()); return worker().execute(f.attempt().submission()); });
            await(recovering);
            var peer=pool.submit(()->worker().execute(f.attempt().submission()));
            assertThat(peer.get(20,TimeUnit.SECONDS).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.DEFERRED);
            assertThat(first.isDone()).isFalse(); resume.countDown();
            assertThat(first.get(20,TimeUnit.SECONDS).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.DEFERRED);
        } finally { resume.countDown(); observer().reset(); pool.shutdownNow(); assertThat(pool.awaitTermination(10,TimeUnit.SECONDS)).isTrue(); }
        var retry=saved(f); assertThat(retry.failures()).isEqualTo(1); assertThat(retry.nextAt()).isEqualTo(due.plusSeconds(60));
        assertThat(releaseEvents()).isZero(); time.set(retry.nextAt());
        assertThat(reconstructedWorker().execute(f.attempt().submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
    }
    @Test void scheduledStaleDiscoveryDoesNotHideFailureOfANewlyDueRetry() throws Exception {
        var f=scheduled(1); time.set(due);
        var firstThread=new AtomicReference<Thread>(); var held=new AtomicBoolean();
        var discovered=new CountDownLatch(1); var resume=new CountDownLatch(1);
        observer().afterSql=(statement,connection)->{
            if(statement.stripLeading().startsWith("INSERT INTO attempt_result_release")) throw new SQLException("private-retry-version","08006");
            if(Thread.currentThread()==firstThread.get() && statement.contains("FROM attempt_scheduled_release WHERE")
                    && !statement.contains("FOR UPDATE") && held.compareAndSet(false,true)) { discovered.countDown(); await(resume); }
        };
        var pool=Executors.newFixedThreadPool(2);
        try {
            var delayed=pool.submit(()->{ firstThread.set(Thread.currentThread()); return worker().execute(f.attempt().submission()); }); await(discovered);
            var peer=pool.submit(()->worker().execute(f.attempt().submission()));
            assertThat(peer.get(20,TimeUnit.SECONDS).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.DEFERRED);
            var first=saved(f); assertThat(first.failures()).isEqualTo(1); time.set(first.nextAt());
            resume.countDown(); assertThat(delayed.get(20,TimeUnit.SECONDS).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.DEFERRED);
        } finally { resume.countDown(); observer().reset(); pool.shutdownNow(); assertThat(pool.awaitTermination(10,TimeUnit.SECONDS)).isTrue(); }
        var second=saved(f); assertThat(second.failures()).isEqualTo(2); assertThat(second.nextAt()).isEqualTo(due.plusSeconds(360));
        time.set(second.nextAt()); assertThat(reconstructedWorker().execute(f.attempt().submission()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
    }

    private record ManualFixture(Fixture attempt, AutomaticResult result, UUID assignment, UUID version,
                                 UUID organization, UUID installation, UUID configuration) {
        ManualResultReleaseService.Command command() {
            return new ManualResultReleaseService.Command(attempt.submission(), result.id(), UUID.randomUUID());
        }
    }

    private ManualFixture manualFixture(ReleaseConfiguration rule, boolean finalize) {
        return bindManualFixture(fixture(2, 2, 2), rule, finalize);
    }

    private ManualFixture bindManualFixture(Fixture attempt, ReleaseConfiguration rule, boolean finalize) {
        var revision = UUID.fromString(sql.queryForObject("""
                SELECT BIN_TO_UUID(quiz_revision_id) FROM attempt_submission WHERE id=UUID_TO_BIN(?)
                """, String.class, attempt.submission().toString()));
        var configuration = author().publish(new ReleaseConfigurationService.Command(
                quizId, revision, UUID.randomUUID(), 0, rule));
        // The formal start writer is a separate activation gate. Fixture only the captured assignment
        // version and authorization source. Start, acceptance, submission, grading and rules are real.
        var assignment = UUID.randomUUID();
        var version = UUID.randomUUID();
        var organization = UUID.randomUUID();
        var installation = UUID.randomUUID();
        manualFixtures = true;
        sql.update("INSERT INTO assignments VALUES (UUID_TO_BIN(?), UTC_TIMESTAMP(6))", assignment.toString());
        sql.update("""
                INSERT INTO assignment_versions
                    (id, assignment_id, version, schema_version, status, owner_id, scope_kind,
                     organization_id, quiz_revision_id, content_schema_version, policy_schema_version, preset_id,
                     preset_version, audience_schema_version, audience_kind, audience_source_version_id,
                     audience_members, guest_access, guest_display_name, guest_email, recorded_at)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), 1, 1, 'PUBLISHED', UUID_TO_BIN(?), 'ORGANIZATION',
                        UUID_TO_BIN(?), UUID_TO_BIN(?), 1, 1, 'FREE_PRACTICE', 1, 1, 'ROSTER',
                        UUID_TO_BIN(UUID()), JSON_ARRAY(?), FALSE, 'NONE', 'NONE', UTC_TIMESTAMP(6))
                """, version.toString(), assignment.toString(), ownerId.toString(), organization.toString(),
                revision.toString(), ownerId.toString());
        bindManualAttempt(attempt.attempt(), assignment, version);
        return new ManualFixture(attempt, finalize ? results.finalizeSubmission(attempt.submission()) : null,
                assignment, version, organization, installation, configuration.id());
    }

    private void bindManualAttempt(UUID attempt, UUID assignment, UUID version) {
        sql.update("""
                INSERT INTO attempt_assignment_start_binding (attempt_id, assignment_id, assignment_version_id)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?))
                """, attempt.toString(), assignment.toString(), version.toString());
    }

    private void grantManual(UUID actor, UUID assignment, UUID organization) {
        sql.update("""
                INSERT INTO manual_release_test_grants VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?))
                """, actor.toString(), assignment.toString(), organization.toString());
    }

    private ManualResultReleaseContext manualContext(ManualFixture fixture, UUID configuration) {
        return new ManualResultReleaseContext() {
            @Override public Optional<UUID> lockGrant(UUID actor, Assignment scope) {
                return sql.query("""
                        SELECT 1 FROM manual_release_test_grants
                        WHERE actor_id=UUID_TO_BIN(?) AND assignment_id=UUID_TO_BIN(?) AND organization_id=UUID_TO_BIN(?)
                        FOR SHARE
                        """, (row, n) -> fixture.installation(), actor.toString(), scope.id().toString(),
                        scope.organizationId().toString()).stream().findFirst();
            }

            @Override public Optional<CapturedRule> capturedRule(Assignment scope) {
                if (!fixture.version().equals(scope.versionId())) return Optional.empty();
                return Optional.ofNullable(configuration).map(id -> new CapturedRule(id, time.get().plusSeconds(3600)));
            }
        };
    }

    private ManualResultReleaseService manualCommand(ManualFixture fixture) {
        return manualCommand(manager, List.of(manualContext(fixture, fixture.configuration())));
    }

    private ManualResultReleaseService manualCommand(PlatformTransactionManager transactions,
                                                      List<ManualResultReleaseContext> authority) {
        var readConfigurations = transactional(ReleaseConfigurationReader.class,
                new ReleaseConfigurationReaderImpl(transactional(ReleaseConfigurationRepository.class,
                        new JdbcReleaseConfigurationRepository(named()), transactions), transactions), transactions);
        return new ManualResultReleaseServiceImpl(authority, context.getBean(AuthenticatedUserLookup.class),
                transactional(ManualResultReleaseRepository.class, new JdbcManualResultReleaseRepository(sql), transactions),
                transactional(ResultReleaseRepository.class, new JdbcResultReleaseRepository(named()), transactions),
                transactional(ResultNotificationEventRepository.class, new JdbcResultNotificationEventRepository(named()), transactions),
                readConfigurations, context.getBean(ExecutionTraceService.class), new ExecutionAuditServiceImpl(new JdbcExecutionAuditRepository(sql), transactions, clock),
                clock, metrics, transactions, context);
    }

    private static ReleaseConfiguration manualRule() {
        return ReleaseConfiguration.formal(1, Set.of(ReleaseConfiguration.Trigger.MANUAL), null, null);
    }

    private void rejectManual(ManualResultReleaseService service, ManualResultReleaseService.Command command,
                              ResultReleaseException.Reason reason) {
        assertThatThrownBy(() -> service.release(command)).isInstanceOfSatisfying(ResultReleaseException.class, failure -> {
            assertThat(failure.reason()).isEqualTo(reason);
            assertThat(failure.getCause()).isNull();
            assertThat(failure.getSuppressed()).isEmpty();
        });
    }

    private void assertManualEffects(int expected) {
        for (String table : List.of("attempt_result_release", "attempt_manual_release_receipt",
                "execution_audit_fact", "execution_audit_delivery")) {
            assertThat(count(table)).as(table).isEqualTo(expected);
        }
        assertThat(releaseEvents()).isEqualTo(expected);
        assertThat(notificationEvents()).isEqualTo(expected);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void manualReleaseChecksExactCurrentAuthorityAndReadsOnlyCapturedCategories(boolean enableMail) {
        var f = manualFixture(manualRule(), true);
        var mail = context.getBean(ResultNoticeMailService.class);
        mail.setPreference(ResultNoticeMail.Channel.SCORE, enableMail);
        mail.setPreference(ResultNoticeMail.Channel.CERTIFICATE, enableMail);
        var service = manualCommand(f);
        var command = f.command();
        assertThat(view(f.attempt().attempt()).result()).isNull();
        rejectManual(service, command, ResultReleaseException.Reason.NOT_FOUND); // Quiz owner only.
        SecurityContextHolder.clearContext();
        rejectManual(service, command, ResultReleaseException.Reason.NOT_FOUND);
        String operator = "release-operator-" + UUID.randomUUID().toString().substring(0, 8);
        var actor = user(operator, true);
        authenticate(operator);
        grantManual(actor, UUID.randomUUID(), f.organization());
        grantManual(actor, f.assignment(), UUID.randomUUID());
        rejectManual(service, command, ResultReleaseException.Reason.NOT_FOUND);
        grantManual(actor, f.assignment(), f.organization());
        rejectManual(manualCommand(manager, List.of()), command, ResultReleaseException.Reason.NOT_FOUND);
        rejectManual(service, new ManualResultReleaseService.Command(UUID.randomUUID(), f.result().id(), command.commandId()),
                ResultReleaseException.Reason.NOT_FOUND);
        rejectManual(service, new ManualResultReleaseService.Command(command.submissionId(), UUID.randomUUID(), command.commandId()),
                ResultReleaseException.Reason.CONFLICT);
        assertManualEffects(0);

        var ack = service.release(command);
        assertThat(ack.replayed()).isFalse();
        assertThat(ack.release().manual()).isTrue();
        var event = reconstructedEventReader().find(ack.release().id()).orElseThrow();
        assertThat(event.kind()).isEqualTo(ResultNotificationEvent.Kind.RESULT_OPENED);
        assertThat(event.targetId()).isEqualTo(f.result().id());
        assertThat(event.categories()).containsExactlyInAnyOrder(ResultDisclosure.Category.TOTAL_SCORE, ResultDisclosure.Category.PASS_FAIL);
        var notices = context.getBean(ResultNoticeService.class);
        assertThat(notices.read(event.id())).isEmpty();
        var fact = new JdbcExecutionAuditRepository(sql).evidence(ack.release().id()).orElseThrow().fact();
        assertThat(fact.actorId()).isEqualTo(actor);
        assertThat(fact.scope()).isEqualTo(new ExecutionAudit.Scope(f.installation(), f.organization()));
        assertThat(fact.resourceId()).isEqualTo(f.result().id());
        assertThat(fact.operation()).isEqualTo(ExecutionAudit.Operation.RELEASE_RESULT);
        assertThat(fact.correlationId()).isEqualTo(command.commandId());

        authenticate(username);
        fixtureClock.now = ack.release().releasedAt().plusSeconds(1);
        assertThat(notices.consume(event.id())).isEqualTo(ResultNoticeService.Receipt.CREATED);
        var notice = notices.markRead(event.id()).orElseThrow();
        assertThat(notice.targetId()).isEqualTo(f.result().id());
        assertThat(notice.content().score()).isNull();
        assertThat(notices.consume(event.id())).isEqualTo(ResultNoticeService.Receipt.ALREADY_PROCESSED);
        assertThat(notices.read(event.id())).contains(notice);
        assertThat(count("result_notice")).isOne();
        assertThat(count("result_notice_mail")).isZero();
        publishRule(f.result(), 1, rule(due)); // New authoring head cannot change the saved manual release.
        var projected = view(f.attempt().attempt()).result();
        assertThat(projected.totalScore().earned()).isEqualTo(2);
        assertThat(projected.items()).isNull();
        var decisions = rc(() -> {
            var persisted = context.getBean(AutomaticResultRepository.class).find(command.submissionId()).orElseThrow();
            var repository = context.getBean(ResultReleaseRepository.class);
            var saved = repository.find(persisted.id()).orElseThrow();
            var rule = repository.manualRule(persisted.id()).orElseThrow();
            var b = ResultDisclosure.Binding.of(persisted);
            return context.getBean(ResultDisclosureService.class).evaluate(new ResultDisclosure.Context(1,
                    new ResultDisclosure.Audience(ResultDisclosure.Access.VERIFIED, b.attemptId(), ownerId, ownerId),
                    new ResultDisclosure.Policy(1, b, rule.family(), rule.categories()),
                    new ResultDisclosure.AttemptFacts(b, lifecycle.lock(b.attemptId()).state()),
                    ResultDisclosure.ResultFacts.finalized(persisted),
                    new ResultDisclosure.ReleaseFacts(saved.version(), b, persisted.id(), ResultDisclosure.ReleaseState.RELEASED),
                    ResultDisclosure.ReviewAccess.WITHHELD, EnumSet.allOf(ResultDisclosure.Category.class)));
        });
        for (var category : ResultDisclosure.Category.values()) {
            assertThat(decisions.allows(category)).as(category.name()).isEqualTo(
                    category == ResultDisclosure.Category.TOTAL_SCORE || category == ResultDisclosure.Category.PASS_FAIL);
        }
        reject(command.submissionId(), ResultReleaseException.Reason.UNSUPPORTED); // No crossover into practice release.
        authenticate(operator);
        assertThat(notices.read(event.id())).isEmpty();
        var restarted = manualCommand(manager, List.of(manualContext(f, null)));
        assertThat(restarted.release(command)).isEqualTo(new ManualResultReleaseService.Acknowledgement(ack.release(), true));
        rejectManual(restarted, new ManualResultReleaseService.Command(command.submissionId(), UUID.randomUUID(), command.commandId()),
                ResultReleaseException.Reason.CONFLICT);
        sql.update("DELETE FROM manual_release_test_grants WHERE organization_id=UUID_TO_BIN(?)", f.organization().toString());
        rejectManual(restarted, command, ResultReleaseException.Reason.NOT_FOUND);
        assertManualEffects(1);
    }

    @Test void manualReleaseWithMissingMismatchedOrScheduledRuleDoesNotWriteAndUnfinalizedResultStaysHidden() {
        var f = manualFixture(rule(due), true);
        grantManual(ownerId, f.assignment(), f.organization());
        for (var configuration : Arrays.asList(null, UUID.randomUUID(), f.configuration())) {
            rejectManual(manualCommand(manager, List.of(manualContext(f, configuration))), f.command(),
                    ResultReleaseException.Reason.UNSUPPORTED);
        }
        var awaiting = manualFixture(manualRule(), false);
        grantManual(ownerId, awaiting.assignment(), awaiting.organization());
        var command = new ManualResultReleaseService.Command(awaiting.attempt().submission(), UUID.randomUUID(), UUID.randomUUID());
        rejectManual(manualCommand(awaiting), command, ResultReleaseException.Reason.NOT_READY);
        assertManualEffects(0);
    }

    @ParameterizedTest @ValueSource(strings = {"audit", "event", "rollback", "committed"})
    void manualReleaseReconcilesReachedAuditFaultAndBothCommitOutcomes(String failurePoint) {
        var f = manualFixture(manualRule(), true);
        grantManual(ownerId, f.assignment(), f.organization());
        var service = manualCommand(f);
        var command = f.command();
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            String write = failurePoint.equals("audit") ? "INSERT INTO execution_audit_delivery" : "INSERT INTO attempt_result_notification_event";
            if (statement.stripLeading().startsWith(write) && reached.compareAndSet(false, true)) {
                switch (failurePoint) {
                    case "rollback" -> observer().failBeforeCommit.set(true);
                    case "committed" -> observer().failAfterCommit.set(true);
                    default -> throw new SQLException("private-audit-fault", "08006");
                }
            }
        };
        rejectManual(service, command, ResultReleaseException.Reason.UNAVAILABLE);
        assertThat(reached).isTrue();
        observer().reset();
        boolean committed = failurePoint.equals("committed");
        assertManualEffects(committed ? 1 : 0);
        var restarted = manualCommand(manager, List.of(manualContext(f, f.configuration())));
        var release = restarted.release(command);
        assertThat(release.replayed()).isEqualTo(committed);
        assertManualEffects(1);
        assertThat(reconstructedEventReader().find(release.release().id())).isPresent();
    }

    @Test void manualReleaseJoinsCallerRollbackAndAuditExportFailureCannotUndoCommittedRelease() {
        var f = manualFixture(manualRule(), true);
        grantManual(ownerId, f.assignment(), f.organization());
        var service = manualCommand(f);
        var command = f.command();
        var caller = uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions.readCommitted(manager);
        caller.executeWithoutResult(status -> {
            assertThat(service.release(command).replayed()).isFalse();
            assertManualEffects(1);
            status.setRollbackOnly();
        });
        assertManualEffects(0);

        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO execution_audit_fact") && reached.compareAndSet(false, true)) {
                throw new SQLException("private-audit-fault", "08006");
            }
        };
        assertThatThrownBy(() -> caller.executeWithoutResult(status -> {
            rejectManual(service, command, ResultReleaseException.Reason.UNAVAILABLE);
            assertThat(status.isRollbackOnly()).isTrue();
        })).isInstanceOf(org.springframework.transaction.UnexpectedRollbackException.class);
        assertThat(reached).isTrue();
        observer().reset();
        assertManualEffects(0);

        var committed = service.release(command);
        var sinkCalled = new AtomicBoolean();
        var repository = new JdbcExecutionAuditRepository(sql);
        new ExecutionAuditExportServiceImpl(repository, manager, clock, List.of(new ExecutionAuditSink() {
            @Override public UUID installationId() { return f.installation(); }
            @Override public ExecutionAudit.ExportResult deliver(ExecutionAudit.Evidence evidence) {
                assertThat(evidence.fact().id()).isEqualTo(committed.release().id());
                assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                sinkCalled.set(true);
                return ExecutionAudit.ExportResult.TEMPORARY_FAILURE;
            }
        }), List.of(), metrics).poll();
        assertThat(sinkCalled).isTrue();
        assertThat(repository.evidence(committed.release().id())).isPresent();
        assertThat(sql.queryForObject("SELECT failures FROM execution_audit_delivery", Integer.class)).isEqualTo(1);
        assertThat(service.release(command).release()).isEqualTo(committed.release());
        assertManualEffects(1);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void manualReleaseSerializesCompetingCommandsWhileAnotherParticipantCommitsOnSameRevision(boolean exactRetry) throws Exception {
        var f = manualFixture(manualRule(), true);
        grantManual(ownerId, f.assignment(), f.organization());
        var operator = username;
        var peerName = "release-peer-" + UUID.randomUUID().toString().substring(0, 8);
        var peerActor = user(peerName, true);
        grant(peerActor, "ATTEMPT_READ", "ATTEMPT_CREATE", "QUESTION_UPDATE", "QUIZ_MODERATE");
        authenticate(peerName);
        var start = starts.start(command(f.result().quizRevisionId(), AnswerOrder.AUTHORED, "peer-" + UUID.randomUUID()));
        var items = delivery.read(start.attemptId()).form().items();
        for (int index = 0; index < items.size(); index++) {
            var item = items.get(index);
            responses.accept(new ResponseAcceptanceService.Command(start.attemptId(), item.id(), index + 1,
                    CommandReceipt.Key.from("answer-" + UUID.randomUUID()), item.type(), input(item, true)));
        }
        var submit = submissions.submit(new AttemptSubmissionService.Command(start.attemptId(), 3, true,
                CommandReceipt.Key.from("submit-" + UUID.randomUUID())));
        var peerResult = results.finalizeSubmission(submit.submissionId());
        bindManualAttempt(start.attemptId(), f.assignment(), f.version());
        assertThat(peerResult.quizRevisionId()).isEqualTo(f.result().quizRevisionId());
        assertThat(peerActor).isNotEqualTo(ownerId);
        authenticate(operator);
        var service = manualCommand(f);
        var primary = f.command();
        var competing = exactRetry ? primary : f.command();
        var peer = new ManualResultReleaseService.Command(submit.submissionId(), peerResult.id(), UUID.randomUUID());
        var holderReachedWrite = new CountDownLatch(1);
        var competitorReachedLock = new CountDownLatch(1);
        var allowCommit = new CountDownLatch(1);
        var firstWrite = new AtomicBoolean();
        var competitorThread = new AtomicReference<Thread>();
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO attempt_manual_release_receipt")
                    && firstWrite.compareAndSet(false, true)) {
                holderReachedWrite.countDown();
                await(allowCommit);
            }
        };
        observer().beforeSql = (statement, connection) -> {
            if (Thread.currentThread() == competitorThread.get() && statement.contains("FOR UPDATE OF i,l")) {
                competitorReachedLock.countDown();
            }
        };
        var pool = Executors.newFixedThreadPool(3);
        try {
            var held = pool.submit(() -> {
                authenticate(operator);
                try { return service.release(primary); }
                finally { SecurityContextHolder.clearContext(); }
            });
            await(holderReachedWrite);
            var blocked = pool.submit(() -> {
                authenticate(operator);
                competitorThread.set(Thread.currentThread());
                try {
                    if (exactRetry) return service.release(competing);
                    rejectManual(service, competing, ResultReleaseException.Reason.CONFLICT);
                    return null;
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            await(competitorReachedLock);
            var independent = pool.submit(() -> {
                authenticate(operator);
                try { return service.release(peer); }
                finally { SecurityContextHolder.clearContext(); }
            });
            assertThat(independent.get(10, TimeUnit.SECONDS).release().resultId()).isEqualTo(peerResult.id());
            assertThat(held.isDone()).isFalse();
            assertThat(blocked.isDone()).isFalse();
            assertManualEffects(1);
            assertThat(sql.queryForObject("SELECT BIN_TO_UUID(result_id) FROM attempt_manual_release_receipt", String.class))
                    .isEqualTo(peerResult.id().toString());
            allowCommit.countDown();
            var winner = held.get(10, TimeUnit.SECONDS);
            assertThat(winner.release().resultId()).isEqualTo(f.result().id());
            var competingOutcome = blocked.get(10, TimeUnit.SECONDS);
            if (exactRetry) {
                assertThat(competingOutcome).isEqualTo(new ManualResultReleaseService.Acknowledgement(winner.release(), true));
            } else {
                assertThat(competingOutcome).isNull();
            }
        } finally {
            allowCommit.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
            observer().reset();
        }
        assertThat(service.release(primary).replayed()).isTrue();
        assertManualEffects(2);
    }

    @Test void manualReleaseCannotBePreemptedByImmediatePracticeRelease() {
        var f = manualFixture(manualRule(), true);
        grantManual(ownerId, f.assignment(), f.organization());
        var command = f.command();

        reject(command.submissionId(), ResultReleaseException.Reason.UNSUPPORTED);
        assertThat(view(f.attempt().attempt()).result()).isNull();
        assertThat(count("attempt_result_notification_event")).isZero();
        assertManualEffects(0);

        var released = manualCommand(f).release(command);
        assertThat(released.release().manual()).isTrue();
        assertThat(view(f.attempt().attempt()).result().totalScore().earned()).isEqualTo(2);
        assertThat(eventReader().scan(null, 10).events()).extracting(ResultNotificationEvent::id)
                .containsExactly(released.release().id());
        assertManualEffects(1);
    }

    @Test void manualReleaseAssignmentReadWithholdsAnExistingPracticePublication() {
        var attempt = fixture(2, 2, 2);
        results.finalizeSubmission(attempt.submission());
        var practice = releases.release(attempt.submission());
        assertThat(view(attempt.attempt()).result().totalScore().earned()).isEqualTo(2);

        // Recreate the retained inconsistent state using the actual practice writer and the assignment fixture.
        bindManualFixture(attempt, manualRule(), false);
        assertThat(view(attempt.attempt()).result()).isNull();
        reject(attempt.submission(), ResultReleaseException.Reason.UNSUPPORTED);
        assertThat(rc(() -> context.getBean(ResultReleaseRepository.class).find(practice.release().resultId())))
                .contains(practice.release());
        assertThatThrownBy(() -> selection.projectReleased(practice.release().resultId()))
                .isInstanceOfSatisfying(ResultSelection.Failure.class,
                        failure -> assertThat(failure.reason()).isEqualTo(ResultSelection.Reason.NOT_READY));
        assertThat(count("result_selection_scope")).isZero();
        assertThat(count("result_selection_entry")).isZero();
        assertThat(count("result_selection_version")).isZero();
        assertThat(count("attempt_manual_release_receipt")).isZero();
        assertThat(count("execution_audit_fact")).isZero();
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void manualReleaseWinsOverCompetingImmediatePracticeReleaseInEitherLockOrder(boolean immediateFirst) throws Exception {
        var f = manualFixture(manualRule(), true);
        grantManual(ownerId, f.assignment(), f.organization());
        var service = manualCommand(f);
        var command = f.command();
        var operator = username;
        var firstLocked = new CountDownLatch(1);
        var finishFirst = new CountDownLatch(1);
        var held = new AtomicBoolean();
        var firstSql = immediateFirst ? "FOR UPDATE OF i FOR SHARE OF s" : "FOR UPDATE OF i,l";
        observer().afterSql = (statement, connection) -> {
            if (statement.contains(firstSql) && held.compareAndSet(false, true)) {
                firstLocked.countDown();
                await(finishFirst);
            }
        };
        Runnable automatic = () -> reject(command.submissionId(), ResultReleaseException.Reason.UNSUPPORTED);
        java.util.concurrent.Callable<ManualResultReleaseService.Acknowledgement> manual = () -> {
            authenticate(operator);
            try { return service.release(command); }
            finally { SecurityContextHolder.clearContext(); }
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = immediateFirst ? pool.submit(automatic) : pool.submit(manual);
            await(firstLocked);
            var second = immediateFirst ? pool.submit(manual) : pool.submit(automatic);
            awaitReleaseLockWait("attempt_finalization_intent");
            assertManualEffects(0);
            finishFirst.countDown();
            assertThat((immediateFirst ? first : second).get(10, TimeUnit.SECONDS)).isNull();
            assertThat((immediateFirst ? second : first).get(10, TimeUnit.SECONDS))
                    .isInstanceOfSatisfying(ManualResultReleaseService.Acknowledgement.class,
                            acknowledgement -> assertThat(acknowledgement.release().manual()).isTrue());
        } finally {
            finishFirst.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
            observer().reset();
        }
        assertThat(eventReader().scan(null, 10).events()).extracting(ResultNotificationEvent::targetId)
                .containsExactly(f.result().id());
        assertManualEffects(1);
    }

    @Test void manualReleaseReusedKeyConflictsBeforeDifferentAuthorizedSubmissionIsGraded() {
        var original = manualFixture(manualRule(), true);
        var awaiting = manualFixture(manualRule(), false);
        grantManual(ownerId, original.assignment(), original.organization());
        var command = original.command();
        var changed = new ManualResultReleaseService.Command(awaiting.attempt().submission(),
                command.expectedResultId(), command.commandId());
        var service = manualCommand(original);
        var originalRelease = service.release(command);

        rejectManual(service, changed, ResultReleaseException.Reason.NOT_FOUND);
        grantManual(ownerId, awaiting.assignment(), awaiting.organization());
        rejectManual(service, new ManualResultReleaseService.Command(awaiting.attempt().submission(),
                command.expectedResultId(), UUID.randomUUID()), ResultReleaseException.Reason.NOT_READY);
        rejectManual(service, changed, ResultReleaseException.Reason.CONFLICT);
        assertThat(service.release(command)).isEqualTo(
                new ManualResultReleaseService.Acknowledgement(originalRelease.release(), true));
        assertManualEffects(1);
    }

    private void awaitReleaseLockWait(String table) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            if (Boolean.TRUE.equals(sql.queryForObject("""
                    SELECT EXISTS (
                      SELECT 1 FROM performance_schema.data_lock_waits w
                      JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                      WHERE l.OBJECT_SCHEMA=? AND l.OBJECT_NAME=?
                    )
                    """, Boolean.class, SCHEMA, table))) return;
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("No MySQL lock wait reached for " + table);
    }

    @Test void manualReleaseProtectsCurrentGrantThroughDatabaseCommit() throws Exception {
        var f = manualFixture(manualRule(), true);
        var actor = ownerId;
        var operator = username;
        grantManual(actor, f.assignment(), f.organization());
        var service = manualCommand(f);
        var command = f.command();
        var receiptWritten = new CountDownLatch(1);
        var finishRelease = new CountDownLatch(1);
        var atReceipt = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO attempt_manual_release_receipt")
                    && atReceipt.compareAndSet(false, true)) {
                receiptWritten.countDown();
                await(finishRelease);
            }
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var release = pool.submit(() -> {
                authenticate(operator);
                try { return service.release(command); }
                finally { SecurityContextHolder.clearContext(); }
            });
            await(receiptWritten);
            var revoke = pool.submit(() -> rc(() -> sql.update("""
                    DELETE FROM manual_release_test_grants WHERE actor_id=UUID_TO_BIN(?)
                      AND assignment_id=UUID_TO_BIN(?) AND organization_id=UUID_TO_BIN(?)
                    """, actor.toString(), f.assignment().toString(), f.organization().toString())));
            awaitReleaseLockWait("manual_release_test_grants");
            assertThat(revoke.isDone()).isFalse();
            assertManualEffects(0);
            finishRelease.countDown();
            assertThat(release.get(10, TimeUnit.SECONDS).release().resultId()).isEqualTo(f.result().id());
            assertThat(revoke.get(10, TimeUnit.SECONDS)).isEqualTo(1);
        } finally {
            finishRelease.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
            observer().reset();
        }
        assertManualEffects(1);
        rejectManual(service, command, ResultReleaseException.Reason.NOT_FOUND);
    }

    private static void await(CountDownLatch latch) {
        try { if(!latch.await(10,TimeUnit.SECONDS)) throw new AssertionError("Test barrier timeout"); }
        catch(InterruptedException failure) { Thread.currentThread().interrupt(); throw new AssertionError(failure); }
    }
    private UUID publishNewQuiz(List<QuestionType> types) {
        var ids = tx.execute(status -> {
            var quiz = saveQuiz();
            quizId = quiz.getId();
            return saveDrafts(quiz, types);
        });
        return publish(0, ids);
    }

    private UUID draft(QuestionType type) {
        return drafts(List.of(type)).get(0);
    }

    private List<UUID> drafts(List<QuestionType> types) {
        return tx.execute(status -> saveDrafts(quizzes.findById(quizId).orElseThrow(), types));
    }

    private List<UUID> saveDrafts(Quiz quiz, List<QuestionType> types) {
        var pending = types.stream().map(type -> newDraft(quiz, type)).toList();
        questions.saveAllAndFlush(pending);
        return pending.stream().map(Question::getId).toList();
    }

    private Question newDraft(Quiz quiz, QuestionType type) {
        var question = new Question();
        question.setType(type);
        question.setDifficulty(Difficulty.EASY);
        question.setQuestionText("Frozen " + type);
        var content = authored(type);
        if (type == QuestionType.FILL_GAP) {
            content.putArray("options").add("Paris").add("Rome").add("London").add("Berlin").add("Madrid").add("Lisbon").add("Vienna");
        }
        question.setContent(content.toString());
        question.setExplanation(authoredExplanation);
        question.establishSourceOwner(ownerId);
        question.setQuizId(new ArrayList<>(List.of(quiz)));
        return question;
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
        return tx.execute(status -> saveQuiz().getId());
    }

    private Quiz saveQuiz() {
        var category = new Category();
        category.setName("acceptance-" + UUID.randomUUID());
        categories.save(category);
        var quiz = new Quiz();
        quiz.setCreator(users.findById(ownerId).orElseThrow());
        quiz.setCategory(category);
        quiz.setTitle("Start fixture " + UUID.randomUUID());
        quiz.setDescription("Synthetic source");
        quiz.setDifficulty(Difficulty.EASY);
        quiz.setStatus(QuizStatus.DRAFT);
        quiz.setVisibility(Visibility.PRIVATE);
        quiz.setEstimatedTime(5);
        quiz.setIsTimerEnabled(false);
        quiz.setIsRepetitionEnabled(false);
        return quizzes.save(quiz);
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
