package uk.gegc.quizmaker.features.quiz.revision;

import uk.gegc.quizmaker.shared.testing.MySqlFixtureCleanup;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.StatementCreatorUtils;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import uk.gegc.quizmaker.features.attempt.application.FixedFormService;
import uk.gegc.quizmaker.features.attempt.application.impl.FixedFormServiceImpl;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcFixedFormRepository;
import uk.gegc.quizmaker.features.admin.aplication.PermissionService;
import uk.gegc.quizmaker.features.admin.aplication.impl.PermissionServiceImpl;
import uk.gegc.quizmaker.features.admin.application.impl.PolicyReconciliationServiceImpl;
import uk.gegc.quizmaker.features.user.domain.repository.PermissionRepository;
import uk.gegc.quizmaker.features.user.domain.repository.RoleRepository;
import uk.gegc.quizmaker.shared.util.XssSanitizer;
import uk.gegc.quizmaker.features.category.domain.model.Category;
import uk.gegc.quizmaker.features.category.domain.repository.CategoryRepository;
import uk.gegc.quizmaker.features.media.application.*;
import uk.gegc.quizmaker.features.media.application.impl.*;
import uk.gegc.quizmaker.features.media.config.MediaStorageProperties;
import uk.gegc.quizmaker.features.media.domain.model.*;
import uk.gegc.quizmaker.features.media.domain.repository.MediaAssetRepository;
import uk.gegc.quizmaker.features.media.infra.mapping.MediaAssetMapper;
import uk.gegc.quizmaker.features.question.api.dto.*;
import uk.gegc.quizmaker.features.question.application.*;
import uk.gegc.quizmaker.features.question.application.impl.QuestionServiceImpl;
import uk.gegc.quizmaker.features.question.application.impl.QuestionBulkUpdateServiceImpl;
import uk.gegc.quizmaker.features.question.application.QuestionBulkDeleteService;
import uk.gegc.quizmaker.features.question.application.impl.QuestionBulkDeleteServiceImpl;
import uk.gegc.quizmaker.features.question.application.impl.QuestionSourceConfirmationServiceImpl;
import uk.gegc.quizmaker.features.question.domain.model.*;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionRepository;
import uk.gegc.quizmaker.features.question.infra.factory.QuestionHandlerFactory;
import uk.gegc.quizmaker.features.question.infra.repository.JdbcQuestionBulkUpdateRepository;
import uk.gegc.quizmaker.features.question.infra.repository.JdbcQuestionBulkDeleteRepository;
import uk.gegc.quizmaker.features.question.infra.handler.*;
import uk.gegc.quizmaker.features.question.infra.mapping.QuestionMediaResolver;
import uk.gegc.quizmaker.features.quiz.application.QuizRevisionPublicationService;
import uk.gegc.quizmaker.features.learning.application.*;
import uk.gegc.quizmaker.features.learning.application.impl.*;
import uk.gegc.quizmaker.features.learning.config.LearningCommandRateConfig;
import uk.gegc.quizmaker.features.learning.config.LearningDueSelectionConfig;
import uk.gegc.quizmaker.features.learning.domain.model.*;
import uk.gegc.quizmaker.features.learning.infra.repository.*;
import uk.gegc.quizmaker.features.user.application.impl.AuthenticatedUserLookupImpl;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion;
import uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent;
import uk.gegc.quizmaker.features.quiz.application.command.QuizRelationService;
import uk.gegc.quizmaker.features.quiz.application.command.impl.QuizRelationServiceImpl;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuestionSourceScopeRepository;
import uk.gegc.quizmaker.features.quiz.application.impl.QuizRevisionPublicationServiceImpl;
import uk.gegc.quizmaker.features.quiz.domain.model.*;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication.*;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRepository;
import uk.gegc.quizmaker.features.quiz.infra.publication.PublicationContent;
import uk.gegc.quizmaker.features.quiz.infra.repository.*;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.repository.AuthenticatedUserIdentityQueriesImpl;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.shared.security.AppPermissionEvaluator;
import uk.gegc.quizmaker.shared.security.AccessPolicy;
import uk.gegc.quizmaker.shared.security.NoOpMembershipResolver;
import uk.gegc.quizmaker.shared.exception.ForbiddenException;
import uk.gegc.quizmaker.shared.exception.ResourceNotFoundException;
import uk.gegc.quizmaker.shared.exception.ValidationException;
import uk.gegc.quizmaker.shared.transaction.SafeJpaTransactionManager;

import javax.sql.DataSource;
import java.lang.reflect.*;
import java.sql.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import static org.assertj.core.api.Assertions.*;
import uk.gegc.quizmaker.features.auth.infra.security.UserDetailsServiceImpl;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;
import uk.gegc.quizmaker.features.auth.infra.ratelimit.MySqlAuthRateLimitStore;
import uk.gegc.quizmaker.features.live.application.LiveSessionService;
import uk.gegc.quizmaker.features.live.application.LiveTeamService;
import uk.gegc.quizmaker.features.live.application.LiveRosterService;
import uk.gegc.quizmaker.features.live.api.LiveRosterController;
import uk.gegc.quizmaker.features.live.application.impl.LiveRosterServiceImpl;
import uk.gegc.quizmaker.features.live.domain.model.LiveRosterException;
import uk.gegc.quizmaker.features.live.infra.repository.JdbcLiveRosterRepository;
import uk.gegc.quizmaker.features.live.application.impl.LiveTeamServiceImpl;
import uk.gegc.quizmaker.features.live.application.LiveEventDelivery;
import uk.gegc.quizmaker.features.live.api.LiveAdmissionController;
import uk.gegc.quizmaker.features.live.application.LiveResumeService;
import uk.gegc.quizmaker.features.live.application.LiveEventHoldService;
import uk.gegc.quizmaker.features.live.api.LiveResumeController;
import uk.gegc.quizmaker.features.live.application.impl.LiveEventHoldServiceImpl;
import uk.gegc.quizmaker.features.live.application.impl.LiveEventRetentionImpl;
import uk.gegc.quizmaker.features.live.domain.model.LiveEventHoldException;
import uk.gegc.quizmaker.features.live.domain.model.LiveEventHoldReason;
import uk.gegc.quizmaker.features.live.infra.repository.JdbcLiveEventRetentionRepository;
import uk.gegc.quizmaker.features.live.application.LiveEventTransport;
import uk.gegc.quizmaker.features.live.application.LiveAdmissionService;
import uk.gegc.quizmaker.features.live.application.LiveMembershipService;
import uk.gegc.quizmaker.features.live.application.LiveRoundExpiry;
import uk.gegc.quizmaker.features.live.application.LiveRoundRecovery;
import uk.gegc.quizmaker.features.live.application.LiveRoundService;
import uk.gegc.quizmaker.features.live.application.LiveCurrentQuestionService;
import uk.gegc.quizmaker.features.live.application.impl.LiveCurrentQuestionServiceImpl;
import uk.gegc.quizmaker.features.live.api.LiveCurrentQuestionController;
import uk.gegc.quizmaker.features.live.api.LiveResumeErrorHandler;
import uk.gegc.quizmaker.features.live.api.LiveResponseController;
import uk.gegc.quizmaker.features.live.api.LiveStandingsController;
import uk.gegc.quizmaker.features.live.application.impl.LiveScoringWorkImpl;
import uk.gegc.quizmaker.features.live.config.LiveScoringSchedulingConfig;
import uk.gegc.quizmaker.features.live.domain.repository.LiveScoringWorkRepository;
import uk.gegc.quizmaker.features.live.infra.repository.JdbcLiveScoringWorkRepository;
import uk.gegc.quizmaker.features.live.infra.scheduling.LiveScoringScheduler;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.annotation.EnableScheduling;
import uk.gegc.quizmaker.features.live.application.LiveRoundSnapshotSource;
import uk.gegc.quizmaker.features.live.application.impl.LiveAdmissionServiceImpl;
import uk.gegc.quizmaker.features.live.application.impl.LiveEventDeliveryImpl;
import uk.gegc.quizmaker.features.live.config.LiveOutboxSchedulingConfig;
import uk.gegc.quizmaker.features.live.application.impl.LiveJoinQuota;
import uk.gegc.quizmaker.features.live.application.impl.LiveRoundRecoveryServiceImpl;
import uk.gegc.quizmaker.features.live.application.impl.LiveRoundServiceImpl;
import uk.gegc.quizmaker.features.live.application.impl.LiveRoundSnapshotSourceImpl;
import uk.gegc.quizmaker.features.live.application.impl.LiveResumeCursor;
import uk.gegc.quizmaker.features.live.application.impl.LiveResumeServiceImpl;
import uk.gegc.quizmaker.features.live.application.impl.LiveSnapshotProjection;
import uk.gegc.quizmaker.features.live.application.impl.LiveSessionServiceImpl;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession;
import uk.gegc.quizmaker.features.live.domain.model.LiveSessionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;
import uk.gegc.quizmaker.features.live.domain.model.LiveMembershipEnd;
import uk.gegc.quizmaker.features.live.api.LiveMembershipController;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundProgress.Phase;
import uk.gegc.quizmaker.features.live.domain.repository.LiveAdmissionRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundOutboxRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundRepository.Transition;
import uk.gegc.quizmaker.features.live.infra.repository.JdbcLiveAdmissionRepository;
import uk.gegc.quizmaker.features.live.infra.repository.JdbcLiveRoundRepository;
import uk.gegc.quizmaker.features.live.infra.repository.JdbcLiveRoundOutboxRepository;
import uk.gegc.quizmaker.features.live.infra.repository.JdbcLiveSessionRepository;
import uk.gegc.quizmaker.features.live.infra.repository.JdbcLiveTeamRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveTeamRepository;
import uk.gegc.quizmaker.features.live.infra.scheduling.LiveEventDeliveryScheduler;
import uk.gegc.quizmaker.features.live.infra.scheduling.LiveRoundRecoveryScheduler;
import uk.gegc.quizmaker.features.quiz.application.QuizLiveSourceService;
import uk.gegc.quizmaker.features.quiz.application.impl.QuizLiveSourceServiceImpl;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuizPracticeSourceRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.junit.jupiter.params.provider.CsvSource;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import uk.gegc.quizmaker.features.auth.application.AuthSessionService;
import uk.gegc.quizmaker.features.documentProcess.config.DocumentStructurePersistenceConfig;
import uk.gegc.quizmaker.features.live.api.LiveEventStreamController;
import uk.gegc.quizmaker.features.live.api.LiveResumeErrorHandler;
import uk.gegc.quizmaker.features.live.application.LiveEventSubscription;
import uk.gegc.quizmaker.features.live.application.impl.LiveSseTransport;
import uk.gegc.quizmaker.features.learning.api.LearningSessionApi;
import uk.gegc.quizmaker.features.learning.api.LearningSessionController;
import uk.gegc.quizmaker.features.learning.LearningTransactionLogs;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;
import uk.gegc.quizmaker.features.learning.api.LearningSessionErrorHandler;
import uk.gegc.quizmaker.features.live.application.LiveResponseService;
import uk.gegc.quizmaker.features.live.application.LiveRoundScoringService;
import uk.gegc.quizmaker.features.live.application.LiveStandingsService;
import uk.gegc.quizmaker.features.live.application.LiveRetentionService;
import uk.gegc.quizmaker.features.live.application.LiveRetentionService.Kind;
import uk.gegc.quizmaker.features.live.application.LiveRetentionControl;
import uk.gegc.quizmaker.features.live.application.impl.LiveRecoveryGuard;
import uk.gegc.quizmaker.features.live.application.impl.LiveRetentionServiceImpl;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRetentionRepository;
import uk.gegc.quizmaker.features.live.infra.repository.JdbcLiveRetentionRepository;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.application.impl.ExecutionAuditServiceImpl;
import uk.gegc.quizmaker.features.attempt.audit.infra.JdbcExecutionAuditRepository;
import uk.gegc.quizmaker.features.live.application.LiveStandingsEvidence;
import uk.gegc.quizmaker.features.live.application.impl.LiveStandingsServiceImpl;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.StandingsPolicy;
import uk.gegc.quizmaker.features.live.domain.model.LiveStandingsException;
import uk.gegc.quizmaker.features.live.domain.model.LiveStanding;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundEligibility;
import uk.gegc.quizmaker.features.live.domain.repository.LiveStandingsRepository;
import uk.gegc.quizmaker.features.live.infra.repository.JdbcLiveStandingsRepository;
import uk.gegc.quizmaker.features.live.application.LiveMembershipAuthority;
import uk.gegc.quizmaker.features.live.domain.repository.LiveResponseRepository;
import uk.gegc.quizmaker.features.question.application.QuestionContractRegistry;
import uk.gegc.quizmaker.features.live.application.impl.LiveResponseServiceImpl;
import uk.gegc.quizmaker.features.live.application.impl.LiveRoundScoringServiceImpl;
import uk.gegc.quizmaker.features.live.domain.model.LiveResponseException;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundScore;
import uk.gegc.quizmaker.features.live.domain.model.LiveRoundScoringException;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRoundScoreRepository;
import uk.gegc.quizmaker.features.live.infra.repository.JdbcLiveRoundScoreRepository;
import uk.gegc.quizmaker.features.live.infra.repository.JdbcLiveResponseRepository;
import uk.gegc.quizmaker.features.question.application.contract.v1.SupportedQuestionContracts;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.Reason.*;

/** Real authoring, media retention, authorization, publication and MySQL; only object storage is fake. */
@Tag("db-serial")
@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test-mysql")
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=none", "spring.flyway.enabled=true",
        "quizmaker.learning.due.max-batch-size=20", "quizmaker.learning.sessions-enabled=true",
        "quizmaker.live.join.enabled=true", "quizmaker.live.join.requests-per-window=50", "quizmaker.live.join.window-seconds=60",
        "quizmaker.live.resume.enabled=true", LiveTeamService.INTERNAL_ENABLED + "=true",
        "spring.jpa.properties.hibernate.connection.isolation=4", "spring.datasource.hikari.transaction-isolation=TRANSACTION_REPEATABLE_READ"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import({QuizRevisionPublicationServiceImpl.class, JdbcQuizPublicationRepository.class, JdbcQuizRevisionRepository.class,
        JdbcQuestionSourceScopeRepository.class, QuizRelationServiceImpl.class, AccessPolicy.class, NoOpMembershipResolver.class,
        uk.gegc.quizmaker.features.quiz.application.generation.impl.QuizAssemblyServiceImpl.class,
        PublicationContent.class, RetainedImageServiceImpl.class, MediaAssetServiceImpl.class, MediaAssetMapper.class,
        QuestionServiceImpl.class, QuestionSourceConfirmationServiceImpl.class, QuestionMediaResolver.class, QuestionHandlerFactory.class, AppPermissionEvaluator.class,
        QuestionBulkUpdateServiceImpl.class, JdbcQuestionBulkUpdateRepository.class,
        QuestionBulkDeleteServiceImpl.class, JdbcQuestionBulkDeleteRepository.class,
        McqSingleHandler.class, McqMultiHandler.class, TrueFalseHandler.class, FillGapHandler.class, OrderingHandler.class,
        HotspotHandler.class, OpenQuestionHandler.class, MatchingHandler.class, ComplianceHandler.class,
        LearningActor.class, LearningSessionServiceImpl.class, AuthenticatedUserLookupImpl.class, JdbcLearningSessionRepository.class,
        JdbcPublishedLearningSourceVerifier.class, JdbcLearningCommandBudget.class, LearningCommandRateConfig.class,
        LearningDueSelectionServiceImpl.class, JdbcLearningDueSelectionRepository.class, LearningDueSelectionConfig.class,
        LearningHistorySelectionServiceImpl.class, JdbcLearningHistorySources.class,
        uk.gegc.quizmaker.features.result.application.impl.ResultDisclosureServiceImpl.class,
        LearningStudyServiceImpl.class, PublishedLearningItemMaterial.class, JdbcLearningStudyRepository.class,
        LearningSetServiceImpl.class, JdbcLearningSetRepository.class,
        LearningFormServiceImpl.class, JdbcLearningFormRepository.class, LearningScheduleServiceImpl.class,
        JdbcLearningScheduleRepository.class, FsrsSchedulingStrategyImpl.class,
        uk.gegc.quizmaker.features.question.application.impl.PublishedQuestionContractServiceImpl.class,
        uk.gegc.quizmaker.features.question.application.impl.QuestionRevisionContractServiceImpl.class,
        uk.gegc.quizmaker.features.question.application.impl.QuestionContractRegistryImpl.class,
        uk.gegc.quizmaker.features.question.config.BaselineQuestionContractConfig.class,
        uk.gegc.quizmaker.features.question.config.OpenQuestionContractConfig.class,
        uk.gegc.quizmaker.features.question.config.ComplianceQuestionContractConfig.class,
        uk.gegc.quizmaker.features.question.infra.repository.JdbcQuestionContractBindingRepository.class,
        FixedFormServiceImpl.class, JdbcFixedFormRepository.class, LiveSessionServiceImpl.class,
        JdbcLiveSessionRepository.class, LiveAdmissionServiceImpl.class, JdbcLiveAdmissionRepository.class,
        LiveTeamServiceImpl.class, JdbcLiveTeamRepository.class, LiveRosterServiceImpl.class, JdbcLiveRosterRepository.class,
        LiveJoinQuota.class, LiveRoundServiceImpl.class, JdbcLiveRoundRepository.class, JdbcLiveRoundOutboxRepository.class,
        LiveRoundRecoveryServiceImpl.class, LiveRoundSnapshotSourceImpl.class,
        LiveSnapshotProjection.class, LiveResumeServiceImpl.class, LiveResumeCursor.class,
        LiveResponseServiceImpl.class, JdbcLiveResponseRepository.class, LiveCurrentQuestionServiceImpl.class,
        LiveRoundScoringServiceImpl.class, JdbcLiveRoundScoreRepository.class, JdbcLiveScoringWorkRepository.class,
        LiveStandingsServiceImpl.class, JdbcLiveStandingsRepository.class,
        QuizLiveSourceServiceImpl.class, JdbcQuizPracticeSourceRepository.class,
        LiveEventHoldServiceImpl.class, JdbcLiveEventRetentionRepository.class,
        LiveRetentionServiceImpl.class, LiveRecoveryGuard.class, JdbcLiveRetentionRepository.class,
        ExecutionAuditServiceImpl.class, JdbcExecutionAuditRepository.class,
        PermissionServiceImpl.class,
        QuizPublicationMySqlIntegrationTest.Config.class})
class QuizPublicationMySqlIntegrationTest {
    static final String SCHEMA = "publication_" + UUID.randomUUID().toString().replace("-", "");
    static JdbcTemplate admin;
    private static MySqlFixtureCleanup cleanupBatch;
    static boolean schemaCreated;
    private static DriverManagerDataSource databaseSource(String catalog) {
        String port = System.getenv().getOrDefault("TEST_MYSQL_PORT", "3306");
        if (!port.matches("[0-9]{1,5}")) throw new IllegalArgumentException("Invalid test MySQL port");
        String base = "jdbc:mysql://127.0.0.1:" + port + "/";
        String options = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&connectTimeout=5000&socketTimeout=30000";
        String user = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root");
        String password = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root");
        return new DriverManagerDataSource(base + catalog + options, user, password);
    }

    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        admin = new JdbcTemplate(databaseSource(""));
        admin.execute("CREATE DATABASE " + SCHEMA + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        schemaCreated = true;
        var source = databaseSource(SCHEMA);
        cleanupBatch = new MySqlFixtureCleanup(source.getUrl(), source.getUsername(), source.getPassword());
        properties.add("spring.datasource.url", source::getUrl);
        properties.add("spring.datasource.username", source::getUsername);
        properties.add("spring.datasource.password", source::getPassword);
        // The Live migration fixtures explicitly rewind this schema version and replay its migrations.
        properties.add("spring.flyway.target", () -> "176");
        properties.add("quizmaker.live.retention-managed", () -> "true");
    }

    @BeforeAll
    static void installCurrentQuestionAndLearningStorage(@Autowired DataSource source) {
        org.flywaydb.core.Flyway.configure().dataSource(source).table("flyway_live_audit_fixture")
                .baselineOnMigrate(true).baselineVersion("176").target("177").load().migrate();
        installLiveRecoveryStorage(source);
        var legacy = new JdbcTemplate(source);
        legacy.update("INSERT INTO tags(tag_id,tag_name) VALUES(UUID_TO_BIN(UUID()),'Legacy global')");
        long count = legacy.queryForObject("SELECT COUNT(*) FROM tags", Long.class);
        org.flywaydb.core.Flyway.configure().dataSource(source).table("flyway_question_topics_fixture")
                .baselineOnMigrate(true).baselineVersion("235").target("236").load().migrate();
        assertThat(legacy.queryForObject("""
                SELECT tag_count FROM topic_legacy_inventory
                WHERE classification='LEGACY_GLOBAL_UNKNOWN_OWNER' AND backfilled_count=0
                """, Long.class)).isEqualTo(count);
        assertThat(legacy.queryForObject("SELECT COUNT(*) FROM tags", Long.class)).isEqualTo(count);
        assertThat(legacy.queryForObject("SELECT COUNT(*) FROM topic_tags", Long.class)).isZero();
        // Apply the current question and form migrations without altering the historical Live migration track.
        org.flywaydb.core.Flyway.configure().dataSource(source).table("flyway_question_difficulty_fixture")
                .baselineOnMigrate(true).baselineVersion("204").target("209").load().migrate();
    }

    private static void installLiveRecoveryStorage(DataSource source) {
        org.flywaydb.core.Flyway.configure().dataSource(source).table("flyway_live_recovery_fixture")
                .baselineOnMigrate(true).baselineVersion("234").target("235").load().migrate();
    }

    @AfterAll static void dropDatabase() { if (schemaCreated) admin.execute("DROP DATABASE " + SCHEMA); }

    private static Clock publicationClock() {
        return Clock.fixed(Instant.parse("2026-11-05T12:00:00Z"), ZoneOffset.UTC);
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAspectJAutoProxy
    @EnableConfigurationProperties(AuthRateLimitProperties.class)
    static class Config {
        @Bean @org.springframework.context.annotation.Primary
        Clock clock() { return publicationClock(); }
        @Bean Clock authAdmissionClock() {
            return Clock.fixed(Instant.parse("2026-11-05T12:00:00Z"), ZoneOffset.UTC);
        }
        @Bean uk.gegc.quizmaker.features.auth.application.AuthRateLimitStore liveRateLimitStore(
                JdbcTemplate jdbc, PlatformTransactionManager transactions, AuthRateLimitProperties properties,
                @org.springframework.beans.factory.annotation.Qualifier("authAdmissionClock") Clock clock) {
            return new MySqlAuthRateLimitStore(jdbc, new ObjectMapper(), transactions, properties, clock);
        }
        @Bean SimpleMeterRegistry metrics() { return new SimpleMeterRegistry(); }
        @Bean MediaStorageProperties properties() { return new MediaStorageProperties(); }
        @Bean LiveRetentionFixture retentionControl() { return new LiveRetentionFixture(); }
        @Bean Storage storage() { return new Storage(); }
        @Bean Faults faults(JdbcTemplate sql) { return new Faults(sql); }
        @Bean static BeanPostProcessor countSql() {
            return new BeanPostProcessor() {
                @Override public Object postProcessAfterInitialization(Object bean, String name) {
                    return bean instanceof DataSource ds && !(bean instanceof CountingSource) ? new CountingSource(ds) : bean;
                }
            };
        }
    }
    @MockitoBean S3Client unusedStorage;
    @MockitoBean S3Presigner unusedPresigner;
    @MockitoBean uk.gegc.quizmaker.features.quiz.application.QuizFreshnessService freshness;
    @Autowired uk.gegc.quizmaker.features.quiz.application.generation.QuizAssemblyService assembly;
    @Autowired QuizRevisionPublicationService service;
    @Autowired PublishedQuestionContractService publishedContracts;
    @Autowired LearningStudyService study;
    @Autowired org.springframework.beans.factory.config.AutowireCapableBeanFactory beans;
    @Autowired LearningSessionService sessions;
    @Autowired LearningDueSelectionService dueSelection;
    @Autowired LearningScheduleService learningSchedules;
    @Autowired QuizRelationService relations;
    @Autowired QuestionSourceScopeRepository questionSources;
    @Autowired QuestionService authoring;
    @Autowired QuestionBulkUpdateService bulkQuestions;
    @Autowired QuestionBulkDeleteService bulkDeletes;
    @Autowired QuestionSourceConfirmationService confirmations;
    @Autowired RetainedImageService images;
    @Autowired MediaAssetService library;
    @Autowired FixedFormService forms;
    @Autowired LiveSessionService live;
    @Autowired LiveTeamService liveTeams;
    @Autowired LiveRosterService liveRoster;
    @Autowired LiveTeamRepository teamFacts;
    @Autowired LiveAdmissionService admission;
    @Autowired LiveMembershipService membership;
    @Autowired LiveRoundService rounds;
    @Autowired LiveRoundExpiry expiry;
    @Autowired LiveRoundRecovery liveRecovery;
    @Autowired LiveRoundSnapshotSource roundSnapshots;
    @Autowired LiveResumeService liveResume;
    @Autowired LiveEventHoldService liveHolds;
    @Autowired LiveRetentionService retention;
    @Autowired LiveRetentionFixture control;
    @Autowired LiveRecoveryGuard recoveryGuard;
    @Autowired LiveRetentionRepository retirementFacts;
    @Autowired PermissionService permissions;
    @Autowired LiveRoundRepository roundFacts;
    @Autowired LiveRoundOutboxRepository liveOutbox;
    @Autowired LiveResponseService liveResponses;
    @Autowired LiveCurrentQuestionService liveQuestions;
    @Autowired LiveRoundScoringService liveScoring;
    @Autowired LiveScoringWorkRepository scoringQueue;
    @Autowired LiveStandingsService standings;
    @Autowired LiveStandingsEvidence standingEvidence;
    @Autowired QuizLiveSourceService liveContent;
    @Autowired QuizRepository quizzes;
    @Autowired QuestionRepository questions;
    @Autowired UserRepository users;
    @Autowired CategoryRepository categories;
    @Autowired MediaAssetRepository assets;
    @Autowired JdbcTemplate sql;
    @Autowired org.flywaydb.core.Flyway flyway;
    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager transactions;
    @Autowired PublicationContent content;
    @Autowired Clock clock;
    @Autowired SimpleMeterRegistry metrics;
    @Autowired Storage storage;
    @Autowired Faults faults;
    @Autowired jakarta.persistence.EntityManagerFactory entityManagers;
    TransactionTemplate tx;
    String username;
    UUID ownerId, quizId;
    final ObjectMapper json = new ObjectMapper();

    @BeforeEach void fixture() {
        tx = new TransactionTemplate(transactions); storage.reset(); faults.reset(); control.reset();
        username = "pub-" + UUID.randomUUID().toString().substring(0, 12);
        // Commit the backfill reset, owner, permissions and draft together before any service call.
        quizId = tx.execute(status -> {
            sql.update("UPDATE live_scoring_backfill SET after_response_id=NULL, rescan_required=FALSE, complete=FALSE WHERE id=1");
            ownerId = user(username, true);
            var category = new Category(); category.setName(username); categories.save(category);
            var quiz = new Quiz(); quiz.setCreator(users.findById(ownerId).orElseThrow()); quiz.setCategory(category);
            quiz.setTitle("Original quiz"); quiz.setDescription("Synthetic publication"); quiz.setDifficulty(Difficulty.EASY);
            quiz.setStatus(QuizStatus.DRAFT); quiz.setVisibility(Visibility.PRIVATE); quiz.setEstimatedTime(5);
            quiz.setIsTimerEnabled(false); quiz.setIsRepetitionEnabled(false);
            return quizzes.save(quiz).getId();
        });
        authenticate(username);
    }
    @AfterEach void cleanup() {
        SecurityContextHolder.clearContext(); faults.reset(); CountingSource.enabled = false;
        var statements = new ArrayList<String>();
        statements.add("DELETE FROM auth_rate_limits WHERE dimension='live-join'");
        statements.add("UPDATE learning_schedule_slot SET active_cycle_id=NULL,cycle_version=0");
        statements.add("""
                UPDATE live_event_retention_cursor
                SET after_queued_at=NULL,after_event_id=NULL,through_queued_at=NULL WHERE id=1
                """);
        for (String table : List.of("live_retention_receipts", "live_restore_progress", "execution_audit_fact",
                "live_event_retention_hold_audit", "live_event_retention_holds",
                "live_round_outbox_streams", "live_round_outbox_events",
                "live_standings_score_revisions", "live_standings_publications",
                "live_team_receipts", "live_team_assignments", "live_team_rosters",
                "live_round_scores", "live_round_responses", "live_round_transitions",
                "live_memberships", "live_join_grants", "live_sessions",
                "learning_enrollment_item", "learning_enrollment", "learning_prepared_publication",
                "learning_session_response", "learning_session_start", "learning_cycle_session", "learning_review_event", "learning_fsrs_state",
                "learning_schedule_receipt", "learning_schedule_cycle", "learning_schedule_slot", "learning_form_option", "learning_form_item", "learning_form", "learning_session_create_receipt",
                "learning_session", "question_revision_contract_bindings", "attempt_form_item", "attempt_form", "quiz_publication_receipts", "quiz_publication_heads",
                "quiz_revision_images", "quiz_publications", "quiz_revision_items", "question_option_revisions",
                "question_revisions", "quiz_revisions", "saved_image_bindings", "saved_image_versions", "quiz_questions",
                "question_tags", "question_source_confirmations", "questions", "quizzes", "categories", "media_assets", "user_roles", "users"))
            statements.add("DELETE FROM " + table);
        statements.add("DELETE rp FROM role_permissions rp JOIN roles r ON r.role_id=rp.role_id WHERE r.role_name LIKE 'pub-%'");
        statements.add("DELETE FROM roles WHERE role_name LIKE 'pub-%'");
        statements.add("DELETE FROM tags WHERE tag_name LIKE 'bulk90-%'");
        cleanupBatch.execute(statements);
    }

    @Test void fixtureCleanupRollsBackEarlierStatementsWhenABatchFails() {
        // Exercise a multi-statement batch and observe the rollback from the application pool.
        assertThatThrownBy(() -> cleanupBatch.execute(List.of(
                "DELETE FROM live_scoring_backfill",
                "INSERT INTO live_scoring_backfill (id) VALUES (1)",
                "UPDATE live_scoring_backfill SET rescan_required=TRUE WHERE id=1",
                "UPDATE live_scoring_backfill SET complete=TRUE WHERE id=1",
                "INSERT INTO live_scoring_backfill (id) VALUES (1)")))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThat(sql.queryForObject("""
                SELECT COUNT(*) FROM live_scoring_backfill
                WHERE id=1 AND NOT complete AND NOT rescan_required AND after_response_id IS NULL
                """, Integer.class)).isOne();
    }

    @Test void bulkQuestionDeletesOwnedDraftsAndDetachedQuestionsWithBoundedStatements() {
        grant(ownerId, "QUESTION_DELETE");
        UUID single = question(QuestionType.TRUE_FALSE, null);
        var many = java.util.stream.IntStream.range(0, 12)
                .mapToObj(index -> question(QuestionType.TRUE_FALSE, null)).collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        UUID secondDraft = anotherQuiz(ownerId);
        relations.addQuestionToQuiz(username, secondDraft, many.get(0));
        UUID detached = many.get(11);
        relations.removeQuestionFromQuiz(username, quizId, detached);
        var originalMemberships = count("quiz_questions");
        int narrow = measure(() -> assertThat(bulkDeletes.delete(List.of(single))).isOne());
        int wide = measure(() -> assertThat(bulkDeletes.delete(many)).isEqualTo(12));
        assertThat(wide).isEqualTo(narrow).isBetween(1, 16);
        assertThat(count("quiz_questions")).isEqualTo(originalMemberships);
        assertThat(isMarkedDeleted(single)).isTrue();
        assertThat(many).allMatch(this::isMarkedDeleted);
        assertThat(questions.findById(detached)).isEmpty();
        assertThatThrownBy(() -> bulkDeletes.delete(many)).isInstanceOf(ResourceNotFoundException.class);
        System.out.printf("Bulk question deletion SQL: one target %d, twelve targets %d%n", narrow, wide);
    }

    @Test void bulkQuestionDeletesDenyMissingAuthorityWithoutTouchingAnyQuestion() {
        UUID owned = question(QuestionType.TRUE_FALSE, null);
        assertThatThrownBy(() -> bulkDeletes.delete(List.of(owned))).isInstanceOf(ForbiddenException.class);
        grant(ownerId, "QUESTION_DELETE");
        assertThatThrownBy(() -> bulkDeletes.delete(List.of(owned, owned))).isInstanceOf(ValidationException.class);
        String other = "pub-foreign-delete";
        UUID foreignOwner = user(other, true);
        UUID foreignQuiz = anotherQuiz(foreignOwner);
        UUID foreign = questionFor(other, foreignQuiz, QuestionType.TRUE_FALSE, null);
        UUID unknown = legacyQuestion(null);
        for (UUID denied : List.of(foreign, UUID.randomUUID(), unknown)) {
            assertThatThrownBy(() -> bulkDeletes.delete(List.of(owned, denied)))
                    .isInstanceOf(ResourceNotFoundException.class).hasMessage("One or more questions are unavailable");
        }
        UUID shared = question(QuestionType.TRUE_FALSE, null);
        sql.update("INSERT INTO quiz_questions (quiz_id, question_id) VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?))",
                foreignQuiz.toString(), shared.toString());
        assertThatThrownBy(() -> bulkDeletes.delete(List.of(owned, shared))).isInstanceOf(ResourceNotFoundException.class);
        assertThat(List.of(owned, foreign, unknown, shared)).noneMatch(this::isMarkedDeleted);
    }

    @Test void bulkQuestionDeletesProtectDraftLockedForReviewAndPreserveOtherOwnedQuestions() {
        grant(ownerId, "QUESTION_DELETE");
        UUID lockedQuestion = question(QuestionType.TRUE_FALSE, null);
        UUID otherQuestion = questionFor(username, anotherQuiz(ownerId), QuestionType.TRUE_FALSE, null);
        var ids = List.of(otherQuestion, lockedQuestion);
        assertThat(sql.update("""
                UPDATE quizzes SET locked_for_review=TRUE WHERE quiz_id=UUID_TO_BIN(?) AND status='DRAFT'
                """, quizId.toString())).isOne();

        assertBulkDeleteStatus(() -> bulkDeletes.delete(ids), 409);
        assertThat(ids).noneMatch(this::isMarkedDeleted);
        assertThat(sql.queryForObject("""
                SELECT locked_for_review FROM quizzes WHERE quiz_id=UUID_TO_BIN(?)
                """, Boolean.class, quizId.toString())).isTrue();

        sql.update("UPDATE quizzes SET locked_for_review=NULL WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString());
        assertThat(bulkDeletes.delete(ids)).isEqualTo(2);
        assertThat(ids).allMatch(this::isMarkedDeleted);
    }

    @Test void bulkQuestionDeletesRollbackReachedWritesAndRetryTheSameBatch() {
        grant(ownerId, "QUESTION_DELETE");
        var ids = List.of(question(QuestionType.TRUE_FALSE, null), question(QuestionType.TRUE_FALSE, null));
        faults.afterBulkDelete = () -> {
            assertThat(ids).allMatch(this::isMarkedDeleted);
            faults.reached.set(true);
            throw new org.springframework.dao.DataAccessResourceFailureException("Reached deletion");
        };
        try {
            assertBulkDeleteStatus(() -> bulkDeletes.delete(ids), 503);
        } finally {
            faults.afterBulkDelete = null;
        }
        assertThat(faults.reached).isTrue();
        assertThat(ids).noneMatch(this::isMarkedDeleted);
        assertThat(bulkDeletes.delete(ids)).isEqualTo(2);
        assertThat(ids).allMatch(this::isMarkedDeleted);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void bulkQuestionDeletesResolveBothUncertainCommitOutcomes(boolean committed) {
        grant(ownerId, "QUESTION_DELETE");
        var ids = List.of(question(QuestionType.TRUE_FALSE, null), question(QuestionType.TRUE_FALSE, null));
        var fault = new LiveCommitFault("""
                SELECT COUNT(*) FROM questions WHERE id=UUID_TO_BIN(?) AND is_deleted=TRUE
                """, ids.get(0), committed, new AtomicBoolean());
        faults.afterBulkDelete = () -> {
            assertThat(ids).allMatch(this::isMarkedDeleted);
            CountingSource.liveCommitFault.set(fault);
        };
        try {
            assertBulkDeleteStatus(() -> bulkDeletes.delete(ids), 503);
        } finally {
            faults.afterBulkDelete = null;
            CountingSource.liveCommitFault.remove();
        }
        assertThat(fault.reached()).isTrue();
        assertThat(ids).allSatisfy(id -> assertThat(isMarkedDeleted(id)).isEqualTo(committed));
        if (committed) {
            assertThatThrownBy(() -> bulkDeletes.delete(ids)).isInstanceOf(ResourceNotFoundException.class);
        } else {
            assertThat(bulkDeletes.delete(ids)).isEqualTo(2);
        }
        assertThat(ids).allMatch(this::isMarkedDeleted);
    }

    @Test void bulkQuestionDeletesHoldThePermissionUntilCommitAndRecheckItForTheNextBatch() throws Exception {
        grant(ownerId, "QUESTION_DELETE");
        var ids = List.of(question(QuestionType.TRUE_FALSE, null), question(QuestionType.TRUE_FALSE, null));
        UUID later = question(QuestionType.TRUE_FALSE, null);
        var gate = new Gate();
        faults.afterBulkDelete = () -> {
            assertThat(ids).allMatch(this::isMarkedDeleted);
            gate.entered.countDown();
            await(gate.release);
        };
        var drop = Executors.newFixedThreadPool(2);
        try {
            var delete = drop.submit(() -> asOwner(() -> bulkDeletes.delete(ids)));
            await(gate.entered);
            var revoke = drop.submit(() -> sql.update("""
                    DELETE ur FROM user_roles ur
                    JOIN role_permissions rp ON rp.role_id=ur.role_id
                    JOIN permissions p ON p.permission_id=rp.permission_id
                    WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name='QUESTION_DELETE'
                    """, ownerId.toString()));
            awaitLiveSessionRowWait("X", "S", "user_roles");
            assertThat(ids).noneMatch(this::isMarkedDeleted);
            gate.release.countDown();
            assertThat(delete.get(10, TimeUnit.SECONDS)).isEqualTo(2);
            assertThat(revoke.get(10, TimeUnit.SECONDS)).isOne();
            assertThatThrownBy(() -> bulkDeletes.delete(List.of(later))).isInstanceOf(ForbiddenException.class);
            assertThat(ids).allMatch(this::isMarkedDeleted);
            assertThat(isMarkedDeleted(later)).isFalse();
        } finally {
            gate.release.countDown();
            drop.shutdownNow();
            assertThat(drop.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void bulkQuestionDeletesWaitForPublicationAndProtectItsCommittedRevision() throws Exception {
        grant(ownerId, "QUESTION_DELETE");
        UUID selected = question(QuestionType.TRUE_FALSE, null);
        UUID other = questionFor(username, anotherQuiz(ownerId), QuestionType.TRUE_FALSE, null);
        UUID independent = questionFor(username, anotherQuiz(ownerId), QuestionType.TRUE_FALSE, null);
        var gate = new Gate();
        faults.holdPublication = gate;
        var pool = Executors.newFixedThreadPool(3);
        try {
            var publication = pool.submit(() -> asOwner(() -> service.publish(command(0, selected))));
            await(gate.entered);
            var delete = pool.submit(() -> asOwner(() -> {
                assertBulkDeleteStatus(() -> bulkDeletes.delete(List.of(other, selected)), 409);
                return true;
            }));
            awaitLiveSessionRowWait("X", "X", "quizzes");
            var unrelatedDelete = pool.submit(() -> asOwner(() -> bulkDeletes.delete(List.of(independent))));
            assertThat(unrelatedDelete.get(10, TimeUnit.SECONDS)).isOne();
            assertThat(isMarkedDeleted(independent)).isTrue();
            gate.release.countDown();
            var committed = publication.get(10, TimeUnit.SECONDS).publication();
            assertThat(delete.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(List.of(selected, other)).noneMatch(this::isMarkedDeleted);
            relations.removeQuestionFromQuiz(username, quizId, selected);
            assertBulkDeleteStatus(() -> bulkDeletes.delete(List.of(selected)), 409);
            assertThat(service.read(quizId, committed.revision().id()).content().items()).hasSize(1);
        } finally {
            gate.release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void bulkQuestionDeletesWaitForLegacyAttemptInsertAndPreserveAllDraftQuestions() throws Exception {
        grant(ownerId, "QUESTION_DELETE");
        UUID draft = question(QuestionType.TRUE_FALSE, null);
        UUID peer = questionFor(username, anotherQuiz(ownerId), QuestionType.TRUE_FALSE, null);
        UUID legacyAttempt = UUID.randomUUID();
        var inserted = new Gate();
        var pool = Executors.newFixedThreadPool(2);
        try {
            var start = pool.submit(() -> tx.execute(status -> {
                int created = sql.update("""
                        INSERT INTO attempts (id, user_id, quiz_id, status, mode)
                        VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), 'IN_PROGRESS', 'ALL_AT_ONCE')
                        """, legacyAttempt.toString(), ownerId.toString(), quizId.toString());
                inserted.entered.countDown();
                await(inserted.release);
                return created;
            }));
            await(inserted.entered);
            var delete = pool.submit(() -> asOwner(() -> {
                assertBulkDeleteStatus(() -> bulkDeletes.delete(List.of(peer, draft)), 409);
                return true;
            }));
            awaitLiveSessionRowWait("X", "S", "quizzes");
            inserted.release.countDown();
            assertThat(start.get(10, TimeUnit.SECONDS)).isOne();
            assertThat(delete.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(count("attempts")).isOne();
            assertThat(List.of(peer, draft)).noneMatch(this::isMarkedDeleted);
        } finally {
            inserted.release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
            sql.update("DELETE FROM attempts WHERE id=UUID_TO_BIN(?)", legacyAttempt.toString());
        }
    }

    private boolean isMarkedDeleted(UUID questionId) {
        return Boolean.TRUE.equals(sql.queryForObject("""
                SELECT is_deleted AND deleted_at IS NOT NULL FROM questions WHERE id=UUID_TO_BIN(?)
                """, Boolean.class, questionId.toString()));
    }

    private static void assertBulkDeleteStatus(Runnable action, int status) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                failure -> assertThat(failure.getStatusCode().value()).isEqualTo(status));
    }

    @Test void bulkQuestionUpdatesCommitIndependentlyAndPreservePublishedContentAndExistingTags() {
        grant(ownerId, "QUESTION_UPDATE");
        UUID first = question(QuestionType.TRUE_FALSE, null);
        UUID failed = question(QuestionType.TRUE_FALSE, null);
        UUID last = question(QuestionType.TRUE_FALSE, null);
        String other = "bulk-other-" + UUID.randomUUID().toString().substring(0, 8);
        UUID otherOwner = user(other, true);
        UUID foreign = questionFor(other, anotherQuiz(otherOwner), QuestionType.TRUE_FALSE, null);
        UUID deleted = question(QuestionType.TRUE_FALSE, null);
        authoring.deleteQuestion(username, deleted);
        UUID missing = UUID.randomUUID();
        UUID originalTag = bulkTag();
        UUID addedTag = bulkTag();
        sql.update("INSERT INTO question_tags (question_id, tag_id) VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?))",
                first.toString(), originalTag.toString());
        var publication = service.publish(command(0, first, failed, last)).publication();
        var original = service.read(quizId, publication.revision().id());

        faults.bulkWrites.set(id -> {
            if (!failed.equals(id)) return;
            assertThat(bulkDifficulty(failed)).isEqualTo("HARD");
            assertThat(bulkTags(failed)).containsExactly(addedTag);
            faults.reached.set(true);
            throw new org.springframework.dao.DataAccessResourceFailureException("Reached bulk update writes");
        });
        var targets = List.of(first, foreign, failed, missing, deleted, last);
        try {
            assertThat(bulkOutcomes(targets, Difficulty.HARD, List.of(addedTag)))
                    .containsExactly("UPDATED", "NOT_FOUND", "UNAVAILABLE", "NOT_FOUND", "NOT_FOUND", "UPDATED");
        } finally {
            faults.bulkWrites.remove();
        }
        assertThat(faults.reached).isTrue();
        assertThat(bulkDifficulty(first)).isEqualTo("HARD");
        assertThat(bulkDifficulty(last)).isEqualTo("HARD");
        assertThat(bulkDifficulty(failed)).isEqualTo("EASY");
        assertThat(bulkDifficulty(foreign)).isEqualTo("EASY");
        assertThat(bulkTags(failed)).isEmpty();
        assertThat(bulkTags(first)).containsExactlyInAnyOrder(originalTag, addedTag);
        assertThat(bulkTags(last)).containsExactly(addedTag);
        assertThat(bulkOutcomes(targets, Difficulty.HARD, List.of(addedTag)))
                .containsExactly("UNCHANGED", "NOT_FOUND", "UPDATED", "NOT_FOUND", "NOT_FOUND", "UNCHANGED");
        assertThat(service.read(quizId, publication.revision().id())).isEqualTo(original);
    }

    @Test void bulkQuestionUpdatesRecheckAuthorityAndRejectInvalidRequestsBeforeWrites() {
        UUID owned = question(QuestionType.TRUE_FALSE, null);
        assertThatThrownBy(() -> bulkQuestions.update(List.of(owned), Difficulty.HARD, null))
                .isInstanceOf(ForbiddenException.class);
        grant(ownerId, "QUESTION_UPDATE");
        assertThatThrownBy(() -> bulkQuestions.update(List.of(owned, owned), Difficulty.HARD, null))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> bulkQuestions.update(List.of(owned), Difficulty.HARD, List.of(UUID.randomUUID())))
                .isInstanceOf(ValidationException.class);
        var detached = new CreateQuestionRequest();
        detached.setType(QuestionType.TRUE_FALSE);
        detached.setDifficulty(Difficulty.EASY);
        detached.setQuestionText("Detached question");
        detached.setContent(QuestionContracts.example(QuestionType.TRUE_FALSE, QuestionContracts.View.AUTHOR));
        UUID confirmedSource = authoring.createQuestion(username, detached);
        UUID unconfirmedSource = legacyQuestion(null);
        sql.update("DELETE FROM quiz_questions WHERE question_id=UUID_TO_BIN(?)", unconfirmedSource.toString());
        String other = "bulk-owner-" + UUID.randomUUID().toString().substring(0, 8);
        UUID otherOwner = user(other, true);
        UUID otherQuiz = anotherQuiz(otherOwner);
        sql.update("INSERT INTO quiz_questions (quiz_id, question_id) VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?))",
                otherQuiz.toString(), owned.toString());

        assertThat(bulkOutcomes(List.of(owned, confirmedSource, unconfirmedSource), Difficulty.HARD, null))
                .containsExactly("NOT_FOUND", "UPDATED", "NOT_FOUND");
        assertThat(bulkDifficulty(owned)).isEqualTo("EASY");
        assertThat(bulkDifficulty(unconfirmedSource)).isEqualTo("EASY");
        grant(ownerId, "QUESTION_ADMIN");
        assertThat(bulkOutcomes(List.of(owned, unconfirmedSource), Difficulty.HARD, null))
                .containsExactly("UPDATED", "UPDATED");
    }

    @Test void bulkQuestionUpdatesUseTheExactAuthenticatedUsernameWhenItMatchesAnotherAccountId() {
        grant(ownerId, "QUESTION_UPDATE");
        UUID foreign = question(QuestionType.TRUE_FALSE, null);
        String authenticatedUsername = ownerId.toString();
        UUID authorId = user(authenticatedUsername, true);
        grant(authorId, "QUESTION_UPDATE");
        UUID owned = questionFor(authenticatedUsername, anotherQuiz(authorId), QuestionType.TRUE_FALSE, null);

        authenticate(authenticatedUsername);
        assertThat(bulkOutcomes(List.of(owned, foreign), Difficulty.HARD, null))
                .containsExactly("UPDATED", "NOT_FOUND");
        assertThat(bulkDifficulty(owned)).isEqualTo("HARD");
        assertThat(bulkDifficulty(foreign)).isEqualTo("EASY");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void bulkQuestionUpdatesKeepTheOriginalAccountAndRecheckItsPermissionForEveryItem(boolean revokeOriginal) {
        grant(ownerId, "QUESTION_UPDATE");
        UUID first = question(QuestionType.TRUE_FALSE, null);
        UUID later = question(QuestionType.TRUE_FALSE, null);
        String replacementName = "bulk-replacement-" + UUID.randomUUID().toString().substring(0, 8);
        UUID replacement = user(replacementName, true);
        grant(replacement, "QUESTION_UPDATE");
        UUID foreign = questionFor(replacementName, anotherQuiz(replacement), QuestionType.TRUE_FALSE, null);

        var changed = new AtomicBoolean();
        faults.bulkWrites.set(id -> {
            if (!id.equals(first)) return;
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() {
                    var betweenItems = new TransactionTemplate(transactions);
                    betweenItems.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                    betweenItems.executeWithoutResult(status -> {
                        assertThat(bulkDifficulty(first)).isEqualTo("HARD");
                        sql.update("UPDATE users SET username=? WHERE user_id=UUID_TO_BIN(?)",
                                username + "-renamed", ownerId.toString());
                        sql.update("UPDATE users SET username=? WHERE user_id=UUID_TO_BIN(?)",
                                username, replacement.toString());
                        if (revokeOriginal) {
                            assertThat(sql.update("""
                                    DELETE ur FROM user_roles ur
                                    JOIN role_permissions rp ON rp.role_id=ur.role_id
                                    JOIN permissions p ON p.permission_id=rp.permission_id
                                    WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name='QUESTION_UPDATE'
                                    """, ownerId.toString())).isOne();
                        }
                        changed.set(true);
                    });
                }
            });
        });
        try {
            assertThat(bulkOutcomes(List.of(first, foreign, later), Difficulty.HARD, null))
                    .containsExactly("UPDATED", "NOT_FOUND", revokeOriginal ? "NOT_FOUND" : "UPDATED");
        } finally {
            faults.bulkWrites.remove();
        }
        assertThat(changed).isTrue();
        assertThat(bulkDifficulty(foreign)).isEqualTo("EASY");
        assertThat(bulkDifficulty(later)).isEqualTo(revokeOriginal ? "EASY" : "HARD");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void bulkQuestionUpdatesRecoverBothUnknownCommitOutcomes(boolean committed) {
        grant(ownerId, "QUESTION_UPDATE");
        UUID uncertain = question(QuestionType.TRUE_FALSE, null);
        UUID peer = question(QuestionType.TRUE_FALSE, null);
        UUID tag = bulkTag();
        var fault = new LiveCommitFault("""
                SELECT COUNT(*) FROM questions q JOIN question_tags t ON q.id=t.question_id
                WHERE q.id=UUID_TO_BIN(?) AND q.difficulty='HARD'
                """, uncertain, committed, new AtomicBoolean());
        faults.bulkWrites.set(id -> {
            if (id.equals(uncertain)) CountingSource.liveCommitFault.set(fault);
        });
        var targets = List.of(uncertain, peer);
        try {
            assertThat(bulkOutcomes(targets, Difficulty.HARD, List.of(tag)))
                    .containsExactly("UNAVAILABLE", "UPDATED");
        } finally {
            CountingSource.liveCommitFault.remove();
            faults.bulkWrites.remove();
        }
        assertThat(fault.reached()).isTrue();
        assertThat(bulkDifficulty(uncertain)).isEqualTo(committed ? "HARD" : "EASY");
        assertThat(bulkTags(uncertain)).containsExactlyElementsOf(committed ? List.of(tag) : List.of());
        assertThat(bulkTags(peer)).containsExactly(tag);
        assertThat(bulkOutcomes(targets, Difficulty.HARD, List.of(tag)))
                .containsExactly(committed ? "UNCHANGED" : "UPDATED", "UNCHANGED");
        assertThat(bulkTags(uncertain)).containsExactly(tag);
    }

    @Test void bulkQuestionUpdatesSerializeMatchingQuestionsWhileASameQuizPeerCommits() throws Exception {
        grant(ownerId, "QUESTION_UPDATE");
        UUID subject = question(QuestionType.TRUE_FALSE, null);
        UUID peer = question(QuestionType.TRUE_FALSE, null);
        UUID firstTag = bulkTag();
        UUID secondTag = bulkTag();
        var holding = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(3);
        try {
            var first = pool.submit(() -> asOwner(() -> {
                faults.bulkWrites.set(id -> {
                    assertThat(id).isEqualTo(subject);
                    holding.countDown();
                    awaitLiveMembershipTestGate(release, 20);
                });
                try {
                    return bulkOutcomes(List.of(subject), Difficulty.HARD, List.of(firstTag));
                } finally {
                    faults.bulkWrites.remove();
                }
            }));
            awaitLiveMembershipTestGate(holding, 10);
            var competing = pool.submit(() -> asOwner(() ->
                    bulkOutcomes(List.of(subject), Difficulty.MEDIUM, List.of(secondTag))));
            awaitLiveSessionRowWait("X", "X", "questions");
            var independent = pool.submit(() -> asOwner(() ->
                    bulkOutcomes(List.of(peer), Difficulty.HARD, List.of(firstTag))));
            assertThat(independent.get(10, TimeUnit.SECONDS)).containsExactly("UPDATED");
            assertThat(bulkTags(peer)).containsExactly(firstTag);
            assertThat(bulkTags(subject)).isEmpty();
            release.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS)).containsExactly("UPDATED");
            assertThat(competing.get(10, TimeUnit.SECONDS)).containsExactly("UPDATED");
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(bulkDifficulty(subject)).isEqualTo("MEDIUM");
        assertThat(bulkTags(subject)).containsExactlyInAnyOrder(firstTag, secondTag);
    }

    @Test void bulkQuestionUpdatesBoundSqlPerItemAcrossQuizAndTagFanOut() {
        grant(ownerId, "QUESTION_UPDATE");
        UUID small = question(QuestionType.TRUE_FALSE, null);
        var larger = java.util.stream.IntStream.range(0, 3).mapToObj(i -> question(QuestionType.TRUE_FALSE, null)).toList();
        for (int i = 0; i < 5; i++) {
            UUID relatedQuiz = anotherQuiz(ownerId);
            larger.forEach(id -> relations.addQuestionToQuiz(username, relatedQuiz, id));
        }
        var manyTags = java.util.stream.IntStream.range(0, 9).mapToObj(i -> bulkTag()).toList();
        int single = measure(() -> assertThat(bulkOutcomes(List.of(small), Difficulty.HARD, List.of(manyTags.get(0))))
                .containsExactly("UPDATED"));
        int wide = measure(() -> assertThat(bulkOutcomes(List.of(larger.get(0)), Difficulty.HARD, manyTags))
                .containsExactly("UPDATED"));
        int batch = measure(() -> assertThat(bulkOutcomes(larger, Difficulty.MEDIUM, manyTags))
                .containsExactly("UPDATED", "UPDATED", "UPDATED"));
        assertThat(wide).isEqualTo(single).isBetween(1, 16);
        assertThat(batch).isLessThanOrEqualTo(3 * single);
        larger.forEach(id -> assertThat(bulkTags(id)).containsExactlyInAnyOrderElementsOf(manyTags));
        System.out.printf("Bulk question SQL: narrow %d, wide %d, three wide items %d%n", single, wide, batch);
    }

    private List<String> bulkOutcomes(List<UUID> ids, Difficulty difficulty, List<UUID> tagIds) {
        var results = bulkQuestions.update(ids, difficulty, tagIds);
        assertThat(results).extracting(QuestionBulkUpdateService.Item::questionId).containsExactlyElementsOf(ids);
        return results.stream().map(item -> item.outcome().name()).toList();
    }

    private UUID bulkTag() {
        UUID id = UUID.randomUUID();
        sql.update("INSERT INTO tags(tag_id, tag_name) VALUES (UUID_TO_BIN(?), ?)", id.toString(), "bulk90-" + id);
        return id;
    }

    private String bulkDifficulty(UUID id) {
        return sql.queryForObject("SELECT difficulty FROM questions WHERE id=UUID_TO_BIN(?)", String.class, id.toString());
    }

    private List<UUID> bulkTags(UUID id) {
        return sql.query("SELECT BIN_TO_UUID(tag_id) FROM question_tags WHERE question_id=UUID_TO_BIN(?)",
                (row, index) -> UUID.fromString(row.getString(1)), id.toString());
    }

    @Test void liveSessionKeepsTheExactPublicationAndAcknowledgementsAcrossRestart() {
        UUID first = question(QuestionType.TRUE_FALSE, null), second = question(QuestionType.TRUE_FALSE, null);
        UUID revisionA = service.publish(command(0, first, second)).publication().revision().id();
        var settings = new LiveSession.Settings(32, 45);
        var create = new LiveSessionService.Create(quizId, revisionA, UUID.randomUUID(), settings);
        int attempts = count("attempts"), attemptForms = count("attempt_form");
        int learningSessions = count("learning_session"), learningForms = count("learning_form");

        authenticateLive(username);
        Instant beforeCreate = databaseTime();
        var created = live.create(create);
        assertThat(created.hostId()).isEqualTo(ownerId);
        assertThat(created.state()).isEqualTo(LiveSession.State.CREATED);
        assertThat(created.version()).isZero();
        assertThat(created.settings()).isEqualTo(settings);
        assertThat(created.createdAt()).isBetween(beforeCreate, databaseTime());

        authenticate(username);
        edit(first, "Version B question");
        UUID revisionB = service.publish(command(1, second, first)).publication().revision().id();
        assertThat(revisionB).isNotEqualTo(revisionA);

        authenticateLive(username);
        var start = new LiveSessionService.Start(quizId, created.id(), UUID.randomUUID(), created.version());
        Instant beforeStart = databaseTime();
        var started = live.start(start);
        assertThat(started.state()).isEqualTo(LiveSession.State.STARTED);
        assertThat(started.version()).isEqualTo(1);
        assertThat(started.startedAt()).isBetween(beforeStart, databaseTime());

        var restarted = restartedLive();
        assertThat(restarted.read(quizId, created.id())).isEqualTo(started);
        assertThat(restarted.start(start)).isEqualTo(started);
        assertThat(restarted.create(create)).isEqualTo(created);
        assertThat(started.revisionId()).isEqualTo(revisionA);
        authenticate(username);
        var boundItems = service.read(quizId, started.revisionId()).content().items();
        assertThat(boundItems).extracting(item -> item.question().questionId()).containsExactly(first, second);
        assertThat(boundItems.get(0).question().questionText()).isEqualTo("Synthetic question");
        assertThat(count("live_sessions")).isEqualTo(1);
        assertThat(count("attempts")).isEqualTo(attempts);
        assertThat(count("attempt_form")).isEqualTo(attemptForms);
        assertThat(count("learning_session")).isEqualTo(learningSessions);
        assertThat(count("learning_form")).isEqualTo(learningForms);
    }

    @Test void liveSessionCommandsRecheckOwnerAndCurrentPermissionEvenOnReplay() {
        var create = prepareLiveCreate();
        var created = live.create(create);
        var start = new LiveSessionService.Start(quizId, created.id(), UUID.randomUUID(), created.version());
        assertThat(live.start(start).state()).isEqualTo(LiveSession.State.STARTED);

        sql.update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", ownerId.toString());
        rejectLive(() -> live.create(create), LiveSessionException.Reason.NOT_FOUND);
        rejectLive(() -> live.start(start), LiveSessionException.Reason.NOT_FOUND);
        rejectLive(() -> live.read(quizId, created.id()), LiveSessionException.Reason.NOT_FOUND);

        String other = "pub-guest-" + UUID.randomUUID().toString().substring(0, 8);
        UUID otherId = user(other, true);
        authenticateLive(other);
        rejectLive(() -> live.create(create), LiveSessionException.Reason.NOT_FOUND);
        rejectLive(() -> live.read(quizId, created.id()), LiveSessionException.Reason.NOT_FOUND);
        sql.update("UPDATE quizzes SET creator_id=UUID_TO_BIN(?) WHERE quiz_id=UUID_TO_BIN(?)",
                otherId.toString(), quizId.toString());
        rejectLive(() -> live.start(start), LiveSessionException.Reason.NOT_FOUND);
        rejectLive(() -> live.read(quizId, created.id()), LiveSessionException.Reason.NOT_FOUND);
        grant(ownerId, "QUIZ_UPDATE");
        authenticateLive(username);
        rejectLive(() -> live.start(start), LiveSessionException.Reason.NOT_FOUND);

        SecurityContextHolder.clearContext();
        rejectLive(() -> live.read(quizId, created.id()), LiveSessionException.Reason.NOT_FOUND);
        assertThat(count("live_sessions")).isEqualTo(1);
    }

    @Test void liveSessionRejectsUnpublishedRevisionAndChangedCommands() {
        var create = prepareLiveCreate();
        UUID unpublished = UUID.randomUUID();
        sql.update("""
                INSERT INTO quiz_revisions (id, quiz_id, owner_id, schema_version, title, description, created_at)
                SELECT UUID_TO_BIN(?), quiz_id, owner_id, schema_version, title, description, created_at
                FROM quiz_revisions WHERE id=UUID_TO_BIN(?)
                """, unpublished.toString(), create.revisionId().toString());
        sql.update("""
                INSERT INTO quiz_revision_items (id, quiz_revision_id, question_revision_id, authored_position)
                SELECT id, UUID_TO_BIN(?), question_revision_id, authored_position
                FROM quiz_revision_items WHERE quiz_revision_id=UUID_TO_BIN(?)
                """, unpublished.toString(), create.revisionId().toString());
        rejectLive(() -> live.create(new LiveSessionService.Create(quizId, unpublished, create.commandId(), create.settings())),
                LiveSessionException.Reason.UNSUPPORTED_CONTENT);
        assertThat(count("live_sessions")).isZero();

        var created = live.create(create);
        var changed = new LiveSessionService.Create(quizId, create.revisionId(), create.commandId(),
                new LiveSession.Settings(500, 300));
        rejectLive(() -> live.create(changed), LiveSessionException.Reason.CONFLICT);
        var stale = new LiveSessionService.Start(quizId, created.id(), UUID.randomUUID(), 1);
        rejectLive(() -> live.start(stale), LiveSessionException.Reason.CONFLICT);
        assertThat(live.read(quizId, created.id())).isEqualTo(created);
        rejectLive(() -> new LiveSession.Settings(501, 4), LiveSessionException.Reason.INVALID);
        assertThat(new LiveSession.Settings(2, 5).mode()).isEqualTo(LiveSession.Mode.INDIVIDUAL);
    }

    @Test void liveSessionConcurrentCreatesConvergeAndConcurrentStartsHaveOneWinner() throws Exception {
        var create = prepareLiveCreate();
        faults.liveOperation = "insertOrFindCreated";
        faults.liveContenders = new CyclicBarrier(2);
        var created = raceLive(() -> live.create(create), () -> live.create(create));
        assertThat(created.get(0)).isInstanceOf(LiveSession.class).isEqualTo(created.get(1));
        var session = (LiveSession) created.get(0);
        assertThat(count("live_sessions")).isEqualTo(1);

        var first = new LiveSessionService.Start(quizId, session.id(), UUID.randomUUID(), session.version());
        var second = new LiveSessionService.Start(quizId, session.id(), UUID.randomUUID(), session.version());
        faults.liveOperation = "lockForStart";
        faults.liveContenders = new CyclicBarrier(2);
        var completed = raceLive(() -> live.start(first), () -> live.start(second));
        assertThat(completed).filteredOn(LiveSession.class::isInstance).hasSize(1);
        assertThat(completed).filteredOn(LiveSessionException.class::isInstance).singleElement()
                .satisfies(failure -> assertThat(((LiveSessionException) failure).reason())
                        .isEqualTo(LiveSessionException.Reason.CONFLICT));
        var winner = completed.get(0) instanceof LiveSession ? first : second;
        assertThat(live.start(winner)).isEqualTo(live.read(quizId, session.id()));
        assertThat(live.read(quizId, session.id()).version()).isEqualTo(1);
    }

    @Test void liveSessionReachedWritesRollBackAndCanBeRetried() {
        var create = prepareLiveCreate();
        faults.liveFailure = "insertOrFindCreated";
        rejectLive(() -> live.create(create), LiveSessionException.Reason.UNAVAILABLE);
        assertThat(faults.reached).isTrue();
        assertThat(count("live_sessions")).isZero();
        faults.liveFailure = null;
        faults.reached.set(false);
        var created = restartedLive().create(create);
        var start = new LiveSessionService.Start(quizId, created.id(), UUID.randomUUID(), created.version());

        faults.liveFailure = "start";
        rejectLive(() -> live.start(start), LiveSessionException.Reason.UNAVAILABLE);
        assertThat(faults.reached).isTrue();
        assertThat(restartedLive().read(quizId, created.id())).isEqualTo(created);
        faults.liveFailure = null;
        var started = restartedLive().start(start);
        assertThat(started.state()).isEqualTo(LiveSession.State.STARTED);
        assertThat(restartedLive().start(start)).isEqualTo(started);
    }

    @Test void liveSessionReadHasBoundedSqlAcrossPublishedRevisionsAndIndependentSessions() {
        UUID original = question(QuestionType.TRUE_FALSE, null);
        UUID initial = service.publish(command(0, original)).publication().revision().id();
        var settings = LiveSession.Settings.DEFAULT;
        authenticateLive(username);
        var one = live.create(new LiveSessionService.Create(quizId, initial, UUID.randomUUID(), settings));
        int single = measure(() -> assertThat(live.read(quizId, one.id())).isEqualTo(one));

        authenticate(username);
        UUID a = question(QuestionType.TRUE_FALSE, null), b = question(QuestionType.TRUE_FALSE, null);
        UUID c = question(QuestionType.TRUE_FALSE, null);
        UUID larger = service.publish(command(1, original, a, b, c)).publication().revision().id();
        authenticateLive(username);
        var two = live.create(new LiveSessionService.Create(quizId, larger, UUID.randomUUID(), settings));
        var three = live.create(new LiveSessionService.Create(quizId, larger, UUID.randomUUID(), settings));
        assertThat(two.id()).isNotEqualTo(three.id());

        assertThat(single).isEqualTo(4);
        for (var expected : List.of(one, two, three)) {
            assertThat(measure(() -> assertThat(live.read(quizId, expected.id())).isEqualTo(expected)))
                    .isEqualTo(single);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {TransactionDefinition.ISOLATION_DEFAULT,
            TransactionDefinition.ISOLATION_REPEATABLE_READ, TransactionDefinition.ISOLATION_READ_COMMITTED})
    void liveSessionRejectsStaleCallerSnapshotsAndReadsThePeerCommitUnderReadCommitted(int isolation) {
        var create = prepareLiveCreate();
        var created = live.create(create);
        var start = new LiveSessionService.Start(quizId, created.id(), UUID.randomUUID(), created.version());
        var outer = new TransactionTemplate(transactions);
        outer.setIsolationLevel(isolation);
        var peer = new TransactionTemplate(transactions);
        peer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        peer.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        outer.executeWithoutResult(status -> {
            boolean readCommitted = isolation == TransactionDefinition.ISOLATION_READ_COMMITTED;
            assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class))
                    .isEqualTo(readCommitted ? "READ-COMMITTED" : "REPEATABLE-READ");
            if (isolation == TransactionDefinition.ISOLATION_DEFAULT) {
                assertThat(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()).isNull();
            }
            // Establish the caller's snapshot before the independently committed start.
            assertThat(liveVersion(created.id())).isZero();
            Long callerConnection = sql.queryForObject("SELECT CONNECTION_ID()", Long.class);
            var started = peer.execute(transaction -> {
                assertThat(sql.queryForObject("SELECT CONNECTION_ID()", Long.class)).isNotEqualTo(callerConnection);
                return live.start(start);
            });
            assertThat(started.version()).isEqualTo(1);

            if (readCommitted) {
                assertThat(live.start(start)).isEqualTo(started);
                assertThat(live.read(quizId, created.id())).isEqualTo(started);
            } else {
                assertThat(liveVersion(created.id())).isZero();
                int domainQueries = measure(() -> {
                    rejectLive(() -> live.start(start), LiveSessionException.Reason.UNSUPPORTED_TRANSACTION);
                    rejectLive(() -> live.read(quizId, created.id()), LiveSessionException.Reason.UNSUPPORTED_TRANSACTION);
                    rejectLive(() -> live.create(create), LiveSessionException.Reason.UNSUPPORTED_TRANSACTION);
                });
                assertThat(domainQueries).isZero();
            }
        });
        assertThat(live.start(start)).isEqualTo(live.read(quizId, created.id()));
    }

    @Test void liveSessionJoinsOuterReadCommittedAndPreservesItsRollback() {
        var create = prepareLiveCreate();
        var outer = new TransactionTemplate(transactions);
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        outer.executeWithoutResult(status -> {
            var provisional = live.create(create);
            assertThat(live.read(quizId, provisional.id())).isEqualTo(provisional);
            assertThat(count("live_sessions")).isOne();
            status.setRollbackOnly();
        });
        assertThat(count("live_sessions")).isZero();

        var created = live.create(create);
        var start = new LiveSessionService.Start(quizId, created.id(), UUID.randomUUID(), created.version());
        outer.executeWithoutResult(status -> {
            assertThat(live.start(start).state()).isEqualTo(LiveSession.State.STARTED);
            assertThat(liveVersion(created.id())).isOne();
            status.setRollbackOnly();
        });
        assertThat(live.read(quizId, created.id())).isEqualTo(created);
        assertThat(live.start(start).state()).isEqualTo(LiveSession.State.STARTED);
        assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
    }

    @Test void liveSessionJoinsDefaultWhenTheEnlistedMySqlConnectionUsesReadCommitted() throws SQLException {
        var create = prepareLiveCreate();
        var created = live.create(create);
        var start = new LiveSessionService.Start(quizId, created.id(), UUID.randomUUID(), created.version());
        try (Connection connection = dataSource.getConnection()) {
            connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            var jdbcSource = new SingleConnectionDataSource(connection, true);
            var jdbc = new JdbcTemplate(jdbcSource);
            var named = new NamedParameterJdbcTemplate(jdbc);
            var identity = new AuthenticatedUserIdentityQueriesImpl(jdbc);
            var lookup = new AuthenticatedUserLookup() {
                @Override public Optional<UUID> findActiveUserId(String trustedUsername) {
                    return identity.findActiveAuthenticatedUserId(trustedUsername);
                }

                @Override public Optional<UUID> lockActiveUserId(String trustedUsername) {
                    return identity.lockActiveAuthenticatedUserId(trustedUsername);
                }
            };
            var source = new QuizLiveSourceServiceImpl(lookup, new JdbcQuizPracticeSourceRepository(named),
                    new JdbcQuizRevisionRepository(named), publishedContracts, false);
            var manager = new DataSourceTransactionManager(jdbcSource);
            var sameConnection = new LiveSessionServiceImpl(source, new JdbcLiveSessionRepository(named, recoveryGuard),
                    manager, clock, metrics, new JdbcLiveTeamRepository(jdbc), false);
            new TransactionTemplate(manager).executeWithoutResult(status -> {
                assertThat(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()).isNull();
                assertThat(jdbc.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("READ-COMMITTED");
                assertThat(sameConnection.start(start)).isEqualTo(sameConnection.read(quizId, created.id()));
                assertThat(sameConnection.read(quizId, created.id()).state()).isEqualTo(LiveSession.State.STARTED);
                status.setRollbackOnly();
            });
        }
        assertThat(live.read(quizId, created.id())).isEqualTo(created);
    }

    @ParameterizedTest
    @ValueSource(longs = {-120, 120})
    void liveTimelineKeepsAdmissionBetweenCreationAndStartAcrossServerClocks(long offsetSeconds) {
        var create = prepareLiveCreate();
        Instant beforeCreate = databaseTime();
        var repository = new JdbcLiveSessionRepository(new NamedParameterJdbcTemplate(dataSource), recoveryGuard);
        var creator = new LiveSessionServiceImpl(liveContent, repository, transactions,
                Clock.fixed(beforeCreate.plusSeconds(offsetSeconds), ZoneOffset.UTC), metrics, teamFacts, false);
        var starter = new LiveSessionServiceImpl(liveContent, repository, transactions,
                Clock.fixed(beforeCreate.minusSeconds(offsetSeconds), ZoneOffset.UTC), metrics, teamFacts, false);
        var created = creator.create(create);
        assertThat(created.createdAt()).isBetween(beforeCreate, databaseTime());
        var grant = invite(created, "pub-skew");
        authenticateLive("pub-skew");
        UUID command = UUID.randomUUID();
        var receipt = admission.join(created.id(), command, grant.credential());
        assertThat(receipt.admittedAt()).isAfterOrEqualTo(created.createdAt()).isBefore(grant.expiresAt());

        authenticateLive(username);
        var start = new LiveSessionService.Start(quizId, created.id(), UUID.randomUUID(), created.version());
        var started = starter.start(start);
        assertThat(started.startedAt()).isBetween(receipt.admittedAt(), databaseTime());
        assertThat(live.read(quizId, created.id())).isEqualTo(started);
        assertThat(live.start(start)).isEqualTo(started);
        authenticateLive("pub-skew");
        assertThat(admission.join(created.id(), command, grant.credential())).isEqualTo(receipt);
    }

    @Test void liveStartHonorsTheLatestPersistedAdmissionWhenDatabaseTimeIsBehind() {
        var lobby = openTwoSeatLobby();
        var first = invite(lobby, "pub-first");
        var second = invite(lobby, "pub-second");
        authenticateLive("pub-first");
        admission.join(lobby.id(), UUID.randomUUID(), first.credential());
        authenticateLive("pub-second");
        var latest = admission.join(lobby.id(), UUID.randomUUID(), second.credential());
        Instant later = databaseTime().plusSeconds(30);
        // Model a persisted admission from before the database clock stepped back.
        assertThat(sql.update("UPDATE live_memberships SET admitted_at=? WHERE id=UUID_TO_BIN(?)",
                LocalDateTime.ofInstant(later, ZoneOffset.UTC), latest.id().toString())).isOne();
        authenticateLive(username);
        var started = live.start(new LiveSessionService.Start(quizId, lobby.id(), UUID.randomUUID(), lobby.version()));
        assertThat(started.startedAt()).isEqualTo(later);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveAdmissionLastSeatHasOneWinnerAndExactReplaySurvivesARecreatedService(boolean afterStart) throws Exception {
        var session = openTwoSeatLobby();
        String first = "pub-first", second = "pub-second", third = "pub-third";
        var firstGrant = invite(session, first);
        var secondGrant = invite(session, second);
        var thirdGrant = invite(session, third);
        UUID firstCommand = UUID.randomUUID(), secondCommand = UUID.randomUUID(), thirdCommand = UUID.randomUUID();
        authenticateLive(first);
        var firstAck = admission.join(session.id(), firstCommand, firstGrant.credential());
        if (afterStart) {
            authenticateLive(username);
            live.start(new LiveSessionService.Start(quizId, session.id(), UUID.randomUUID(), session.version()));
            rounds.openNext(roundCommand(session, 1));
        }

        faults.admissionContenders = new CyclicBarrier(2);
        try (var workers = new TestWorkers()) {
            var a = workers.executor.submit(() -> attemptJoin(second, session, secondCommand, secondGrant));
            var b = workers.executor.submit(() -> attemptJoin(third, session, thirdCommand, thirdGrant));
            var secondOutcome = a.get(15, TimeUnit.SECONDS);
            var thirdOutcome = b.get(15, TimeUnit.SECONDS);
            assertThat(List.of(secondOutcome, thirdOutcome))
                    .filteredOn(LiveAdmissionService.Membership.class::isInstance).hasSize(1);
            assertThat(List.of(secondOutcome, thirdOutcome)).contains(LiveAdmissionException.Reason.FULL);
            faults.admissionContenders = null;

            boolean secondWon = secondOutcome instanceof LiveAdmissionService.Membership;
            authenticateLive(secondWon ? second : third);
            var replay = beans.createBean(LiveAdmissionServiceImpl.class).join(session.id(),
                    secondWon ? secondCommand : thirdCommand, (secondWon ? secondGrant : thirdGrant).credential());
            assertThat(replay).isEqualTo(secondWon ? secondOutcome : thirdOutcome);
            assertThat(admittedRoundVersion(replay.id())).isEqualTo(afterStart ? 2L : 0L);
            authenticateLive(first);
            assertThat(admission.join(session.id(), firstCommand, firstGrant.credential())).isEqualTo(firstAck);
        }
        assertThat(count("live_memberships")).isEqualTo(2);
        assertThat(count("live_sessions")).isOne();
        assertThat(count("attempts")).isZero();
        assertThat(count("learning_session")).isZero();
    }

    @Test void liveAdmissionRevalidatesScopedGrantsBeforeAllMembershipOutcomes() {
        var session = openTwoSeatLobby();
        var grant = invite(session, "pub-invited");
        var otherGrant = invite(session, "pub-other");
        var expiredGrant = invite(session, "pub-expired");
        var otherSession = live.create(new LiveSessionService.Create(quizId, session.revisionId(),
                UUID.randomUUID(), session.settings()));
        UUID command = UUID.randomUUID();
        authenticateLive("pub-other");
        rejectAdmission(() -> admission.join(session.id(), command, grant.credential()), LiveAdmissionException.Reason.NOT_FOUND);
        rejectAdmission(() -> admission.issue(quizId, session.id(), "pub-other", clock.instant().plusSeconds(60)),
                LiveAdmissionException.Reason.NOT_FOUND);
        rejectAdmission(() -> admission.revoke(quizId, session.id(), grant.id()), LiveAdmissionException.Reason.NOT_FOUND);
        authenticateLive("pub-expired");
        // Exercise the exact persisted expiry boundary on a grant created through the issuer.
        int expiryReached = sql.update("UPDATE live_join_grants SET expires_at=UTC_TIMESTAMP(6) WHERE id=UUID_TO_BIN(?)",
                expiredGrant.id().toString());
        assertThat(expiryReached).isOne();
        rejectAdmission(() -> admission.join(session.id(), command, expiredGrant.credential()), LiveAdmissionException.Reason.NOT_FOUND);
        authenticateLive("pub-invited");
        rejectAdmission(() -> admission.join(otherSession.id(), command, grant.credential()), LiveAdmissionException.Reason.NOT_FOUND);
        rejectAdmission(() -> admission.join(session.id(), command, "invalid"), LiveAdmissionException.Reason.NOT_FOUND);
        SecurityContextHolder.clearContext();
        rejectAdmission(() -> admission.join(session.id(), command, grant.credential()), LiveAdmissionException.Reason.UNAUTHENTICATED);
        assertThat(count("live_memberships")).isZero();

        authenticateLive("pub-invited");
        var acknowledgement = admission.join(session.id(), command, grant.credential());
        rejectAdmission(() -> admission.join(session.id(), UUID.randomUUID(), grant.credential()),
                LiveAdmissionException.Reason.COMMAND_CONFLICT);
        authenticateLive(username);
        live.start(new LiveSessionService.Start(quizId, session.id(), UUID.randomUUID(), session.version()));
        var opened = rounds.openNext(roundCommand(session, 1));
        rounds.forceClose(roundCommand(session, opened.version()), "Finish the session");
        authenticateLive("pub-other");
        rejectAdmission(() -> admission.join(session.id(), command, otherGrant.credential()), LiveAdmissionException.Reason.CLOSED);
        authenticateLive("pub-invited");
        assertThat(admission.join(session.id(), command, grant.credential())).isEqualTo(acknowledgement);

        authenticateLive(username);
        admission.revoke(quizId, session.id(), grant.id());
        admission.revoke(quizId, session.id(), grant.id());
        authenticateLive("pub-invited");
        rejectAdmission(() -> admission.join(session.id(), command, grant.credential()), LiveAdmissionException.Reason.NOT_FOUND);
        assertThat(count("live_memberships")).isOne();
        assertThat(sql.queryForObject("SELECT LENGTH(credential_digest) FROM live_join_grants WHERE id=UUID_TO_BIN(?)",
                Integer.class, grant.id().toString())).isEqualTo(32);
    }

    @Test void liveAdmissionConcurrentIdenticalCommandsForOneParticipantUseOneSeat() throws Exception {
        var session = openTwoSeatLobby();
        var grant = invite(session, "pub-invited");
        UUID command = UUID.randomUUID();
        var contenders = new CyclicBarrier(2);
        try (var workers = new TestWorkers()) {
            Callable<Object> sameCommand = () -> {
                contenders.await(10, TimeUnit.SECONDS);
                return attemptJoin("pub-invited", session, command, grant);
            };
            var first = workers.executor.submit(sameCommand);
            var second = workers.executor.submit(sameCommand);
            var acknowledgement = first.get(15, TimeUnit.SECONDS);
            assertThat(acknowledgement).isInstanceOf(LiveAdmissionService.Membership.class)
                    .isEqualTo(second.get(15, TimeUnit.SECONDS));
        }
        assertThat(count("live_memberships")).isOne();
    }

    @Test void liveMembershipRequiresTheOriginalCurrentGrantAndStopsAtSessionEnd() {
        var session = openTwoSeatLobby();
        String participant = "pub-invited";
        var grant = invite(session, participant);
        var different = admission.issue(quizId, session.id(), participant, grant.expiresAt());
        rejectAdmission(() -> membership.reconnect(session.id(), grant.credential()), LiveAdmissionException.Reason.NOT_FOUND);
        authenticateLive(participant);
        rejectAdmission(() -> membership.reconnect(session.id(), grant.credential()), LiveAdmissionException.Reason.NOT_FOUND);
        var joined = admission.join(session.id(), UUID.randomUUID(), grant.credential());
        var active = new LiveMembershipService.ActiveMembership(joined.id(), joined.admittedAt(), 0);
        assertThat(membership.reconnect(session.id(), grant.credential())).isEqualTo(active);
        rejectAdmission(() -> membership.reconnect(session.id(), different.credential()), LiveAdmissionException.Reason.NOT_FOUND);
        rejectAdmission(() -> membership.reconnect(UUID.randomUUID(), grant.credential()), LiveAdmissionException.Reason.NOT_FOUND);
        rejectAdmission(() -> atLiveTime(grant.expiresAt(), () -> membership.reconnect(session.id(), grant.credential())),
                LiveAdmissionException.Reason.NOT_FOUND);
        assertThat(atLiveTime(grant.expiresAt().minusNanos(1_000),
                () -> membership.reconnect(session.id(), grant.credential()))).isEqualTo(active);
        rejectAdmission(() -> membership.remove(quizId, session.id(), joined.id(), membershipCommand()),
                LiveAdmissionException.Reason.NOT_FOUND);

        authenticateLive(username);
        live.start(new LiveSessionService.Start(quizId, session.id(), UUID.randomUUID(), 0));
        var opened = rounds.openNext(roundCommand(session, 1));
        authenticateLive(participant);
        assertThat(membership.reconnect(session.id(), grant.credential())).isEqualTo(active);
        authenticateLive(username);
        assertThat(atLiveTime(opened.round().deadline(), () -> rounds.closeDue(roundCommand(session, 2))).phase())
                .isEqualTo(Phase.FINISHED);
        authenticateLive(participant);
        rejectAdmission(() -> membership.reconnect(session.id(), grant.credential()), LiveAdmissionException.Reason.NOT_FOUND);
        assertThat(count("live_memberships")).isOne();
        assertThat(endedMemberships()).isZero();
    }

    @Test void liveMembershipLeaveRollsBackTheReachedWriteAndReplaysAfterRecreation() {
        var session = openTwoSeatLobby();
        String participant = "pub-invited";
        var grant = invite(session, participant);
        authenticateLive(participant);
        UUID join = UUID.randomUUID();
        var joined = admission.join(session.id(), join, grant.credential());
        var leave = membershipCommand();
        rejectAdmission(() -> membership.leave(session.id(), new LiveMembershipService.Command(leave.commandId(), 1),
                grant.credential()), LiveAdmissionException.Reason.COMMAND_CONFLICT);
        faults.failMembershipEnd = true;
        rejectAdmission(() -> membership.leave(session.id(), leave, grant.credential()), LiveAdmissionException.Reason.UNAVAILABLE);
        assertThat(faults.reached).isTrue();
        assertThat(endedMemberships()).isZero();
        assertThat(membership.reconnect(session.id(), grant.credential()).membershipId()).isEqualTo(joined.id());
        faults.failMembershipEnd = false;

        var ended = membership.leave(session.id(), leave, grant.credential());
        assertThat(ended.membershipId()).isEqualTo(joined.id());
        assertThat(ended.state()).isEqualTo(LiveMembershipEnd.LEFT);
        assertThat(ended.version()).isEqualTo(1);
        var restarted = beans.createBean(LiveAdmissionServiceImpl.class);
        assertThat(restarted.leave(session.id(), leave, grant.credential())).isEqualTo(ended);
        rejectAdmission(() -> restarted.leave(session.id(), membershipCommand(), grant.credential()),
                LiveAdmissionException.Reason.COMMAND_CONFLICT);
        rejectAdmission(() -> restarted.join(session.id(), join, grant.credential()), LiveAdmissionException.Reason.NOT_FOUND);
        rejectAdmission(() -> restarted.reconnect(session.id(), grant.credential()), LiveAdmissionException.Reason.NOT_FOUND);
        assertThat(count("live_memberships")).isOne();
        assertThat(endedMemberships()).isOne();
        authenticateLive(username);
        admission.revoke(quizId, session.id(), grant.id());
        authenticateLive(participant);
        rejectAdmission(() -> restarted.leave(session.id(), leave, grant.credential()), LiveAdmissionException.Reason.NOT_FOUND);
    }

    @Test void liveMembershipReconnectsForTwoAccountsCompleteIndependentlyInTheSameSession() throws Exception {
        var session = openTwoSeatLobby();
        String firstAccount = "pub-first";
        String secondAccount = "pub-second";
        var firstGrant = invite(session, firstAccount);
        var secondGrant = invite(session, secondAccount);
        authenticateLive(firstAccount);
        var firstJoin = admission.join(session.id(), UUID.randomUUID(), firstGrant.credential());
        authenticateLive(secondAccount);
        var secondJoin = admission.join(session.id(), UUID.randomUUID(), secondGrant.credential());

        Gate firstReconnected = new Gate();
        try (var workers = new TestWorkers()) {
            var first = workers.executor.submit(() -> {
                authenticateLive(firstAccount);
                try {
                    return rc().execute(status -> {
                        var result = membership.reconnect(session.id(), firstGrant.credential());
                        firstReconnected.entered.countDown();
                        awaitLiveMembershipTestGate(firstReconnected.release, 40);
                        return result;
                    });
                } finally { SecurityContextHolder.clearContext(); }
            });
            try {
                awaitLiveMembershipTestGate(firstReconnected.entered, 15);
                var second = workers.executor.submit(() -> {
                    authenticateLive(secondAccount);
                    try { return membership.reconnect(session.id(), secondGrant.credential()); }
                    finally { SecurityContextHolder.clearContext(); }
                });
                assertThat(second.get(15, TimeUnit.SECONDS))
                        .isEqualTo(new LiveMembershipService.ActiveMembership(secondJoin.id(), secondJoin.admittedAt(), 0));
                assertThat(first.isDone()).isFalse();
            } finally {
                firstReconnected.release.countDown();
            }
            assertThat(first.get(15, TimeUnit.SECONDS))
                    .isEqualTo(new LiveMembershipService.ActiveMembership(firstJoin.id(), firstJoin.admittedAt(), 0));
        }
        assertThat(count("live_memberships")).isEqualTo(2);
        assertThat(endedMemberships()).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveMembershipRejectsUnsupportedPersistedVersionsForActiveAndTerminalReceipts(boolean ended) {
        var session = openTwoSeatLobby();
        String participant = "pub-invited";
        var grant = invite(session, participant);
        authenticateLive(participant);
        UUID join = UUID.randomUUID();
        var joined = admission.join(session.id(), join, grant.credential());
        var active = new LiveMembershipService.ActiveMembership(joined.id(), joined.admittedAt(), 0);
        assertThat(membership.reconnect(session.id(), grant.credential())).isEqualTo(active);
        var removal = membershipCommand();
        authenticateLive(username);
        var terminal = ended ? membership.remove(quizId, session.id(), joined.id(), removal) : null;
        int originalVersion = ended ? 1 : 0;
        String changeVersion = "UPDATE live_memberships SET membership_version=? WHERE id=UUID_TO_BIN(?)";

        // This isolated schema stands in for a newer migration admitting versions the old application cannot read.
        sql.execute("""
                ALTER TABLE live_memberships ALTER CHECK ck_live_membership_lifecycle NOT ENFORCED,
                ALTER CHECK ck_live_membership_terminal_round_version NOT ENFORCED
                """);
        try {
            for (int version : new int[]{2, 1 - originalVersion}) {
                assertThat(sql.update(changeVersion, version, joined.id().toString())).isOne();
                authenticateLive(participant);
                assertMembershipUnavailable(() -> membership.reconnect(session.id(), grant.credential()));
                assertMembershipUnavailable(() -> admission.join(session.id(), join, grant.credential()));
                assertMembershipUnavailable(() -> membership.leave(session.id(), membershipCommand(), grant.credential()));
                authenticateLive(username);
                assertMembershipUnavailable(() -> membership.remove(quizId, session.id(), joined.id(), removal));
                assertThat(sql.queryForObject("SELECT membership_version FROM live_memberships WHERE id=UUID_TO_BIN(?)",
                        Integer.class, joined.id().toString())).isEqualTo(version);
            }
        } finally {
            sql.update(changeVersion, originalVersion, joined.id().toString());
            sql.execute("""
                    ALTER TABLE live_memberships ALTER CHECK ck_live_membership_lifecycle ENFORCED,
                    ALTER CHECK ck_live_membership_terminal_round_version ENFORCED
                    """);
        }

        if (ended) {
            assertThat(membership.remove(quizId, session.id(), joined.id(), removal)).isEqualTo(terminal);
            authenticateLive(participant);
            rejectAdmission(() -> membership.reconnect(session.id(), grant.credential()), LiveAdmissionException.Reason.NOT_FOUND);
        } else {
            authenticateLive(participant);
            assertThat(membership.reconnect(session.id(), grant.credential())).isEqualTo(active);
            assertThat(admission.join(session.id(), join, grant.credential())).isEqualTo(joined);
        }
        assertThat(count("live_memberships")).isOne();
    }

    private static void assertMembershipUnavailable(Runnable operation) {
        rejectAdmission(operation, LiveAdmissionException.Reason.UNAVAILABLE);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveMembershipReconnectAndRemoveSerializeInBothOrders(boolean removeFirst) throws Exception {
        var session = openTwoSeatLobby();
        String account = "pub-invited";
        var grant = invite(session, account);
        authenticateLive(account);
        var joined = admission.join(session.id(), UUID.randomUUID(), grant.credential());
        var remove = membershipCommand();
        Supplier<?> reconnect = () -> membership.reconnect(session.id(), grant.credential());
        Supplier<?> removal = () -> membership.remove(quizId, session.id(), joined.id(), remove);
        Gate acquired = new Gate();
        try (var workers = new TestWorkers()) {
            var first = workers.executor.submit(() -> {
                authenticateLive(removeFirst ? username : account);
                try {
                    return rc().execute(status -> {
                        var result = (removeFirst ? removal : reconnect).get();
                        acquired.entered.countDown();
                        awaitLiveMembershipTestGate(acquired.release, 15);
                        return result;
                    });
                } finally { SecurityContextHolder.clearContext(); }
            });
            try {
                awaitLiveMembershipTestGate(acquired.entered, 12);
                var contender = new CountDownLatch(1);
                faults.membershipLockAttempt = contender;
                var second = workers.executor.submit(() -> {
                    authenticateLive(removeFirst ? account : username);
                    try { return (removeFirst ? reconnect : removal).get(); }
                    catch (LiveAdmissionException failure) { return failure.reason(); }
                    finally { SecurityContextHolder.clearContext(); }
                });
                awaitLiveMembershipTestGate(contender, 12);
                awaitLiveSessionRowWait(removeFirst ? "S" : "X", removeFirst ? "X" : "S");
                acquired.release.countDown();
                var firstResult = first.get(15, TimeUnit.SECONDS);
                var secondResult = second.get(15, TimeUnit.SECONDS);
                var restarted = beans.createBean(LiveAdmissionServiceImpl.class);
                authenticateLive(username);
                var ended = restarted.remove(quizId, session.id(), joined.id(), remove);
                assertThat(ended.state()).isEqualTo(LiveMembershipEnd.REMOVED);
                if (removeFirst) {
                    assertThat(firstResult).isEqualTo(ended);
                    assertThat(secondResult).isEqualTo(LiveAdmissionException.Reason.NOT_FOUND);
                } else {
                    assertThat(firstResult).isEqualTo(new LiveMembershipService.ActiveMembership(joined.id(), joined.admittedAt(), 0));
                    assertThat(secondResult).isEqualTo(ended);
                }
                authenticateLive(account);
                rejectAdmission(() -> restarted.remove(quizId, session.id(), joined.id(), remove),
                        LiveAdmissionException.Reason.NOT_FOUND);
                rejectAdmission(() -> restarted.reconnect(session.id(), grant.credential()), LiveAdmissionException.Reason.NOT_FOUND);
                rejectAdmission(() -> restarted.leave(session.id(), membershipCommand(), grant.credential()),
                        LiveAdmissionException.Reason.NOT_FOUND);
                assertThat(count("live_memberships")).isOne();
                assertThat(endedMemberships()).isOne();
            } finally {
                acquired.release.countDown();
                faults.membershipLockAttempt = null;
            }
        }
    }

    private static void awaitLiveMembershipTestGate(CountDownLatch gate, long timeoutSeconds) {
        try {
            assertThat(gate.await(timeoutSeconds, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private void awaitLiveSessionRowWait(String requestedMode, String heldMode) throws InterruptedException {
        awaitLiveSessionRowWait(requestedMode, heldMode, "live_sessions");
    }

    private void awaitLiveSessionRowWait(String requestedMode, String heldMode, String table) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        do {
            boolean waiting = Boolean.TRUE.equals(sql.queryForObject("""
                    SELECT EXISTS (
                        SELECT 1 FROM performance_schema.data_lock_waits waits
                        JOIN performance_schema.data_locks locks
                          ON waits.REQUESTING_ENGINE_LOCK_ID=locks.ENGINE_LOCK_ID
                        JOIN performance_schema.data_locks holder
                          ON waits.BLOCKING_ENGINE_LOCK_ID=holder.ENGINE_LOCK_ID
                        WHERE locks.OBJECT_SCHEMA=? AND locks.OBJECT_NAME=?
                          AND SUBSTRING_INDEX(locks.LOCK_MODE, ',', 1)=?
                          AND SUBSTRING_INDEX(holder.LOCK_MODE, ',', 1)=?
                    )
                    """, Boolean.class, SCHEMA, table, requestedMode, heldMode));
            if (waiting) return;
            Thread.sleep(25);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("The competing operation did not reach the InnoDB row lock on " + table);
    }

    private static LiveMembershipService.Command membershipCommand() {
        return new LiveMembershipService.Command(UUID.randomUUID(), 0);
    }

    private int endedMemberships() {
        return sql.queryForObject("SELECT COUNT(*) FROM live_memberships WHERE membership_version=1", Integer.class);
    }

    private static final LiveRosterService.Paging FIRST_ROSTER_PAGE = new LiveRosterService.Paging(0, 50, null);

    @Test void liveRosterIndividualPlayersSeeActivePseudonymsAndPagesRecheckAccess() {
        var lobby = openTwoSeatLobby();
        String anna = "pub-roster-anna";
        String boris = "pub-roster-boris";
        var annaGrant = invite(lobby, anna);
        var borisGrant = invite(lobby, boris);
        assertThat(attemptJoin(anna, lobby, UUID.randomUUID(), annaGrant)).isInstanceOf(LiveAdmissionService.Membership.class);
        var borisMembership = (LiveAdmissionService.Membership) attemptJoin(boris, lobby, UUID.randomUUID(), borisGrant);

        authenticateLive(username);
        var host = liveRoster.host(quizId, lobby.id(), FIRST_ROSTER_PAGE);
        assertThat(host.mode()).isEqualTo(LiveSession.Mode.INDIVIDUAL);
        assertThat(host.locked()).isNull();
        assertThat(host.page().entries()).hasSize(2).allMatch(row -> row.teamNumber() == null);
        assertThat(count("live_team_rosters")).isZero();

        authenticateLive(anna);
        var first = liveRoster.participant(lobby.id(), annaGrant.credential(), new LiveRosterService.Paging(0, 1, null));
        assertThat(first.visibility()).isEqualTo(LiveRosterService.Visibility.INDIVIDUAL);
        assertThat(first.teamNumber()).isNull();
        assertThat(first.page().nextOffset()).isEqualTo(1);
        var next = new LiveRosterService.Paging(first.page().nextOffset(), 1, first.page().version());
        var last = liveRoster.participant(lobby.id(), annaGrant.credential(), next);
        assertThat(last.page().nextOffset()).isNull();
        var both = List.of(first.page().entries().get(0), last.page().entries().get(0));
        assertThat(both).extracting(LiveRosterService.ParticipantEntry::pseudonym)
                .containsExactlyElementsOf(host.page().entries().stream().map(LiveRosterService.HostEntry::pseudonym).toList());
        assertThat(both.stream().filter(LiveRosterService.ParticipantEntry::self)).hasSize(1);
        rejectRoster(() -> liveRoster.participant(lobby.id(), borisGrant.credential(), next), LiveRosterException.Reason.NOT_FOUND);
        rejectRoster(() -> liveRoster.participant(UUID.randomUUID(), annaGrant.credential(), next), LiveRosterException.Reason.NOT_FOUND);
        rejectRoster(() -> liveRoster.participant(lobby.id(), annaGrant.credential(), new LiveRosterService.Paging(1, 1, null)),
                LiveRosterException.Reason.INVALID);
        rejectRoster(() -> liveRoster.participant(lobby.id(), annaGrant.credential(), new LiveRosterService.Paging(0, 101, null)),
                LiveRosterException.Reason.INVALID);

        authenticateLive(username);
        membership.remove(quizId, lobby.id(), borisMembership.id(), membershipCommand());
        authenticateLive(boris);
        rejectRoster(() -> liveRoster.participant(lobby.id(), borisGrant.credential(), FIRST_ROSTER_PAGE),
                LiveRosterException.Reason.NOT_FOUND);
        authenticateLive(anna);
        rejectRoster(() -> liveRoster.participant(lobby.id(), annaGrant.credential(), next), LiveRosterException.Reason.CONFLICT);
        assertThat(liveRoster.participant(lobby.id(), annaGrant.credential(), FIRST_ROSTER_PAGE).page().entries())
                .hasSize(1).allMatch(LiveRosterService.ParticipantEntry::self);

        String otherHost = "pub-roster-other-host";
        user(otherHost, true);
        authenticateLive(otherHost);
        rejectRoster(() -> liveRoster.host(quizId, lobby.id(), FIRST_ROSTER_PAGE), LiveRosterException.Reason.NOT_FOUND);
        authenticateLive(username);
        admission.revoke(quizId, lobby.id(), annaGrant.id());
        authenticateLive(anna);
        rejectRoster(() -> liveRoster.participant(lobby.id(), annaGrant.credential(), FIRST_ROSTER_PAGE),
                LiveRosterException.Reason.NOT_FOUND);
        assertThat(endedMemberships()).isOne();
    }

    @Test void liveRosterTeamsHideDraftAndOpponentsIncludingAcrossPagesAndRemoval() {
        var lobby = teamLobby(12);
        var anna = teamMember(lobby, "pub-roster-team-anna");
        var teammate = teamMember(lobby, "pub-roster-team-boris");
        var opponent = teamMember(lobby, "pub-roster-team-opponent");
        liveTeams.assign(teamCommand(lobby, 0), anna.id(), 1);
        liveTeams.assign(teamCommand(lobby, 1), teammate.id(), 1);
        liveTeams.assign(teamCommand(lobby, 2), opponent.id(), 2);
        var draftHost = liveRoster.host(quizId, lobby.id(), FIRST_ROSTER_PAGE);
        assertThat(draftHost.locked()).isFalse();
        assertThat(draftHost.page().entries()).extracting(LiveRosterService.HostEntry::teamNumber)
                .containsExactlyInAnyOrder(1, 1, 2);

        authenticateLive(anna.account());
        var before = liveRoster.participant(lobby.id(), anna.grant().credential(), FIRST_ROSTER_PAGE);
        assertThat(before.visibility()).isEqualTo(LiveRosterService.Visibility.SELF);
        assertThat(before.teamNumber()).isNull();
        assertThat(before.page().entries()).hasSize(1).allMatch(LiveRosterService.ParticipantEntry::self);
        assertThat(before.page().nextOffset()).isNull();
        authenticateLive(username);
        liveTeams.assign(teamCommand(lobby, 3), anna.id(), 2);
        authenticateLive(anna.account());
        assertThat(liveRoster.participant(lobby.id(), anna.grant().credential(), FIRST_ROSTER_PAGE)).isEqualTo(before);
        authenticateLive(username);
        liveTeams.assign(teamCommand(lobby, 4), anna.id(), 1);
        liveTeams.lock(teamCommand(lobby, 5));
        live.start(new LiveSessionService.Start(quizId, lobby.id(), UUID.randomUUID(), 0));
        assertThat(liveRoster.host(quizId, lobby.id(), FIRST_ROSTER_PAGE).locked()).isTrue();
        String opponentLabel = draftHost.page().entries().stream().filter(row -> row.teamNumber() == 2)
                .findFirst().orElseThrow().pseudonym();

        authenticateLive(anna.account());
        assertThat(membership.reconnectTeam(lobby.id(), anna.grant().credential()).membershipId()).isEqualTo(anna.id());
        rejectRoster(() -> liveRoster.participant(lobby.id(), anna.grant().credential(),
                new LiveRosterService.Paging(0, 1, before.page().version())), LiveRosterException.Reason.CONFLICT);
        var locked = liveRoster.participant(lobby.id(), anna.grant().credential(), FIRST_ROSTER_PAGE);
        assertThat(locked.visibility()).isEqualTo(LiveRosterService.Visibility.TEAMMATES);
        assertThat(locked.teamNumber()).isEqualTo(1);
        assertThat(locked.page().entries()).hasSize(2).noneMatch(row -> row.pseudonym().equals(opponentLabel));
        assertThat(locked.page().entries().stream().filter(LiveRosterService.ParticipantEntry::self))
                .containsExactly(before.page().entries().get(0));

        authenticateLive(username);
        membership.removeFromTeam(quizId, lobby.id(), opponent.id(), membershipCommand());
        authenticateLive(anna.account());
        assertThat(liveRoster.participant(lobby.id(), anna.grant().credential(), FIRST_ROSTER_PAGE)).isEqualTo(locked);
        authenticateLive(username);
        membership.removeFromTeam(quizId, lobby.id(), teammate.id(), membershipCommand());
        authenticateLive(anna.account());
        var current = liveRoster.participant(lobby.id(), anna.grant().credential(), FIRST_ROSTER_PAGE);
        assertThat(current.page().entries()).isEqualTo(before.page().entries());
        assertThat(current.page().version()).isNotEqualTo(locked.page().version());
    }

    @Test void liveRosterFailsClosedForAnInvalidLockedAssignment() {
        var lobby = teamLobby(4);
        var anna = teamMember(lobby, "pub-roster-corruption-anna");
        teamMember(lobby, "pub-roster-corruption-boris");
        liveTeams.allocateRandomly(teamCommand(lobby, 0));
        liveTeams.lock(teamCommand(lobby, 1));
        assertThat(sql.update("DELETE FROM live_team_assignments WHERE membership_id=UUID_TO_BIN(?)", anna.id().toString()))
                .isOne();
        rejectRoster(() -> liveRoster.host(quizId, lobby.id(), FIRST_ROSTER_PAGE), LiveRosterException.Reason.UNAVAILABLE);
        authenticateLive(anna.account());
        rejectRoster(() -> liveRoster.participant(lobby.id(), anna.grant().credential(), FIRST_ROSTER_PAGE),
                LiveRosterException.Reason.UNAVAILABLE);
        assertThat(count("live_team_assignments")).isOne();
        assertThat(count("live_team_receipts")).isEqualTo(2);
    }

    @Test void liveRosterFailsClosedForUnreadableStoredSessionSettings() {
        var lobby = openTwoSeatLobby();
        String account = "pub-roster-settings-reader";
        var grant = invite(lobby, account);
        assertThat(attemptJoin(account, lobby, UUID.randomUUID(), grant)).isInstanceOf(LiveAdmissionService.Membership.class);
        authenticateLive(account);
        assertThat(liveRoster.participant(lobby.id(), grant.credential(), FIRST_ROSTER_PAGE).page().entries())
                .hasSize(1);
        authenticateLive(username);
        assertThat(liveRoster.host(quizId, lobby.id(), FIRST_ROSTER_PAGE).page().entries()).hasSize(1);

        String session = lobby.id().toString();
        try {
            assertThat(sql.update("UPDATE live_sessions SET standings_policy='CONTINUOUS ' WHERE id=UUID_TO_BIN(?)", session))
                    .isOne();
            assertThat(sql.queryForObject("SELECT standings_policy FROM live_sessions WHERE id=UUID_TO_BIN(?)",
                    String.class, session)).isEqualTo("CONTINUOUS ");
            assertUnreadableRoster(() -> liveRoster.host(quizId, lobby.id(), FIRST_ROSTER_PAGE));

            assertThat(sql.update("""
                    UPDATE live_sessions SET standings_policy='CONTINUOUS', mode='INDIVIDUAL ' WHERE id=UUID_TO_BIN(?)
                    """, session)).isOne();
            assertThat(sql.queryForObject("SELECT mode FROM live_sessions WHERE id=UUID_TO_BIN(?)",
                    String.class, session)).isEqualTo("INDIVIDUAL ");
            assertUnreadableRoster(() -> liveRoster.host(quizId, lobby.id(), FIRST_ROSTER_PAGE));
            authenticateLive(account);
            rejectRoster(() -> liveRoster.participant(lobby.id(), "Q".repeat(43), FIRST_ROSTER_PAGE),
                    LiveRosterException.Reason.NOT_FOUND);
            assertUnreadableRoster(() -> liveRoster.participant(lobby.id(), grant.credential(), FIRST_ROSTER_PAGE));
        } finally {
            sql.update("UPDATE live_sessions SET standings_policy='CONTINUOUS', mode='INDIVIDUAL' WHERE id=UUID_TO_BIN(?)",
                    session);
        }
    }

    private static void assertUnreadableRoster(Runnable read) {
        assertThatThrownBy(read::run).isInstanceOfSatisfying(LiveRosterException.class, failure -> {
            assertThat(failure.reason()).isEqualTo(LiveRosterException.Reason.UNAVAILABLE);
            assertThat(failure).hasMessage("UNAVAILABLE").hasNoCause();
        });
    }

    @Test void liveRosterReadsBoundedJdbcRowsWithoutLoggingPrivateValues() {
        var lobby = teamLobby(16);
        var anna = teamMember(lobby, "pub-roster-jdbc-anna");
        var small = captureJdbcTrace(() -> {
            assertThat(liveRoster.host(quizId, lobby.id(), FIRST_ROSTER_PAGE).page().entries()).hasSize(1);
            authenticateLive(anna.account());
            assertThat(liveRoster.participant(lobby.id(), anna.grant().credential(), FIRST_ROSTER_PAGE).page().entries()).hasSize(1);
        });
        authenticateLive(username);
        IntStream.range(0, 10).forEach(number -> teamMember(lobby, "pub-roster-jdbc-" + number));
        liveTeams.allocateRandomly(teamCommand(lobby, 0));
        var large = captureJdbcTrace(() -> {
            assertThat(liveRoster.host(quizId, lobby.id(), FIRST_ROSTER_PAGE).page().entries()).hasSize(11);
            authenticateLive(anna.account());
            assertThat(liveRoster.participant(lobby.id(), anna.grant().credential(), FIRST_ROSTER_PAGE).page().entries()).hasSize(1);
        });
        assertJdbcStatementReached(large, "LEFT JOIN live_team_assignments");
        assertJdbcStatementReached(large, "LIMIT 501");
        assertJdbcStatementReached(large, "FROM live_join_grants");
        assertThat(large.stream().filter(event -> event.contains("Executing prepared SQL statement")).count())
                .isEqualTo(small.stream().filter(event -> event.contains("Executing prepared SQL statement")).count())
                .isPositive();
        assertPrivateJdbcValuesAbsent(large, anna.account(), anna.id().toString(), anna.grant().credential(),
                anna.grant().id().toString(), ownerId.toString());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveRosterWaitsForRemovalOrLockWhileAnotherLobbyCommits(boolean locking) throws Exception {
        var lobby = teamLobby(4);
        var anna = teamMember(lobby, "pub-roster-race-anna");
        teamMember(lobby, "pub-roster-race-boris");
        liveTeams.allocateRandomly(teamCommand(lobby, 0));
        var peer = live.create(new LiveSessionService.Create(quizId, lobby.revisionId(), UUID.randomUUID(), lobby.settings()));
        var peerMember = teamMember(peer, "pub-roster-race-peer");
        var gate = new Gate();
        try (var workers = new TestWorkers()) {
            var writer = workers.executor.submit(() -> {
                authenticateLive(username);
                try {
                    rc().executeWithoutResult(status -> {
                        if (locking) liveTeams.lock(teamCommand(lobby, 1));
                        else membership.removeFromTeam(quizId, lobby.id(), anna.id(), membershipCommand());
                        gate.entered.countDown();
                        awaitLiveMembershipTestGate(gate.release, 20);
                    });
                } finally { SecurityContextHolder.clearContext(); }
            });
            try {
                awaitLiveMembershipTestGate(gate.entered, 12);
                var reader = workers.executor.submit(() -> {
                    authenticateLive(anna.account());
                    try { return liveRoster.participant(lobby.id(), anna.grant().credential(), FIRST_ROSTER_PAGE); }
                    finally { SecurityContextHolder.clearContext(); }
                });
                awaitLiveSessionRowWait("S", "X");
                assertThat(teamFacts.locked(lobby.id())).isFalse();
                assertThat(endedMemberships()).isZero();
                liveTeams.assign(teamCommand(peer, 0), peerMember.id(), 1);
                assertThat(liveRoster.host(quizId, peer.id(), FIRST_ROSTER_PAGE).page().entries())
                        .hasSize(1).allMatch(row -> row.teamNumber() == 1);
                assertThat(reader.isDone()).isFalse();
                gate.release.countDown();
                writer.get(12, TimeUnit.SECONDS);
                if (locking) {
                    assertThat(reader.get(12, TimeUnit.SECONDS).visibility()).isEqualTo(LiveRosterService.Visibility.TEAMMATES);
                    assertThat(teamFacts.locked(lobby.id())).isTrue();
                } else {
                    assertThatThrownBy(() -> reader.get(12, TimeUnit.SECONDS)).hasCauseInstanceOf(LiveRosterException.class)
                            .cause().isInstanceOfSatisfying(LiveRosterException.class,
                                    error -> assertThat(error.reason()).isEqualTo(LiveRosterException.Reason.NOT_FOUND));
                    assertThat(endedMemberships()).isOne();
                }
            } finally { gate.release.countDown(); }
        }
    }

    private static void rejectRoster(Runnable read, LiveRosterException.Reason expected) {
        assertThatThrownBy(read::run).isInstanceOfSatisfying(LiveRosterException.class,
                failure -> assertThat(failure.reason()).isEqualTo(expected));
    }

    @ParameterizedTest
    @ValueSource(ints = {10, 11})
    void liveTeamsAllocateEveryMemberAndReplayTheOriginalAllocationAfterEditing(int participants) {
        var lobby = teamLobby(16);
        var members = IntStream.range(0, participants).mapToObj(number -> teamMember(lobby, "pub-team-" + number)).toList();
        assertThat(liveTeams.read(quizId, lobby.id()).teamCount()).isEqualTo(2);
        liveTeams.assign(teamCommand(lobby, 0), members.get(0).id(), 1);
        var random = teamCommand(lobby, 1);
        var original = liveTeams.allocateRandomly(random);
        assertThat(original.allocation().keySet()).containsExactlyInAnyOrderElementsOf(members.stream().map(TeamMember::id).toList());
        assertThat(original.allocation().values().stream().filter(team -> team == 1).count()).isEqualTo((participants + 1) / 2);
        assertThat(original.allocation().values().stream().filter(team -> team == 2).count()).isEqualTo(participants / 2);

        var first = members.get(0);
        int originalTeam = original.allocation().get(first.id());
        var move = teamCommand(lobby, 2);
        var moved = liveTeams.assign(move, first.id(), 3 - originalTeam);
        rejectLive(() -> liveTeams.assign(move, first.id(), originalTeam), LiveSessionException.Reason.CONFLICT);
        rejectLive(() -> liveTeams.allocateRandomly(teamCommand(lobby, 2)), LiveSessionException.Reason.CONFLICT);
        var lock = teamCommand(lobby, moved.version());
        var locked = liveTeams.lock(lock);
        assertThat(locked.locked()).isTrue();
        assertThat(live.start(new LiveSessionService.Start(quizId, lobby.id(), UUID.randomUUID(), 0)).state())
                .isEqualTo(LiveSession.State.STARTED);

        var recreated = beans.createBean(LiveTeamServiceImpl.class);
        assertThat(recreated.allocateRandomly(random)).isEqualTo(original);
        assertThat(recreated.lock(lock)).isEqualTo(locked);
        assertThat(recreated.read(quizId, lobby.id()).roster().assignments()).containsEntry(first.id(), 3 - originalTeam);
        rejectLive(() -> recreated.assign(teamCommand(lobby, locked.version()), first.id(), originalTeam),
                LiveSessionException.Reason.CONFLICT);
        authenticateLive(first.account());
        assertThat(membership.reconnectTeam(lobby.id(), first.grant().credential()).membershipId()).isEqualTo(first.id());
        assertThat(admission.joinTeam(lobby.id(), first.command(), first.grant().credential()).id()).isEqualTo(first.id());
        rejectAdmission(() -> membership.reconnect(lobby.id(), first.grant().credential()), LiveAdmissionException.Reason.NOT_FOUND);
        rejectAdmission(() -> admission.join(lobby.id(), first.command(), first.grant().credential()), LiveAdmissionException.Reason.NOT_FOUND);
        rejectLive(() -> recreated.read(quizId, lobby.id()), LiveSessionException.Reason.NOT_FOUND);
        assertThat(count("live_memberships")).isEqualTo(participants);
        assertThat(count("live_team_assignments")).isEqualTo(participants);
        assertThat(count("live_team_receipts")).isEqualTo(4);
    }

    @Test void liveTeamsRequireACompleteLockedRosterAndKeepTheEmptyTeamAfterDeparture() {
        var lobby = teamLobby(4);
        var first = teamMember(lobby, "pub-team-first");
        var start = new LiveSessionService.Start(quizId, lobby.id(), UUID.randomUUID(), 0);
        rejectLive(() -> liveTeams.allocateRandomly(teamCommand(lobby, 0)), LiveSessionException.Reason.TEAM_ROSTER_NOT_READY);
        rejectLive(() -> live.start(start), LiveSessionException.Reason.TEAM_ROSTER_NOT_READY);
        var second = teamMember(lobby, "pub-team-second");
        liveTeams.assign(teamCommand(lobby, 0), first.id(), 1);
        rejectLive(() -> liveTeams.lock(teamCommand(lobby, 1)), LiveSessionException.Reason.TEAM_ROSTER_NOT_READY);
        liveTeams.assign(teamCommand(lobby, 1), second.id(), 1);
        rejectLive(() -> liveTeams.lock(teamCommand(lobby, 2)), LiveSessionException.Reason.TEAM_ROSTER_NOT_READY);
        var allocation = liveTeams.allocateRandomly(teamCommand(lobby, 2));
        var lock = liveTeams.lock(teamCommand(lobby, allocation.version()));
        var incoming = invite(lobby, "pub-team-late");
        authenticateLive(second.account());
        assertThat(membership.leaveTeam(lobby.id(), membershipCommand(), second.grant().credential()).state())
                .isEqualTo(LiveMembershipEnd.LEFT);
        authenticateLive(username);
        rejectLive(() -> live.start(start), LiveSessionException.Reason.TEAM_ROSTER_NOT_READY);
        assertThat(restartedLive().read(quizId, lobby.id()).state()).isEqualTo(LiveSession.State.CREATED);
        assertThat(liveTeams.read(quizId, lobby.id()).roster().assignments()).isEqualTo(allocation.allocation());
        rejectLive(() -> liveTeams.allocateRandomly(teamCommand(lobby, lock.version())), LiveSessionException.Reason.CONFLICT);
        authenticateLive("pub-team-late");
        rejectAdmission(() -> admission.joinTeam(lobby.id(), UUID.randomUUID(), incoming.credential()), LiveAdmissionException.Reason.CLOSED);
        authenticateLive(second.account());
        rejectAdmission(() -> membership.reconnectTeam(lobby.id(), second.grant().credential()), LiveAdmissionException.Reason.NOT_FOUND);
        assertThat(endedMemberships()).isOne();
        assertThat(count("live_memberships")).isEqualTo(2);
        assertThat(count("live_team_receipts")).isEqualTo(4);
    }

    @Test void liveTeamsDenyOtherHostsAndKeepExistingIndividualLobbiesIndependent() {
        var lobby = teamLobby(4);
        var teammate = teamMember(lobby, "pub-team-authorized");
        var individual = live.create(new LiveSessionService.Create(quizId, lobby.revisionId(), UUID.randomUUID(), LiveSession.Settings.DEFAULT));
        var grant = invite(individual, "pub-team-foreign");
        authenticateLive("pub-team-foreign");
        var foreign = admission.join(individual.id(), UUID.randomUUID(), grant.credential());
        authenticateLive(username);
        rejectLive(() -> liveTeams.assign(teamCommand(lobby, 0), foreign.id(), 1), LiveSessionException.Reason.NOT_FOUND);
        rejectLive(() -> liveTeams.read(quizId, individual.id()), LiveSessionException.Reason.NOT_FOUND);
        var command = teamCommand(lobby, 0);
        var acknowledgement = liveTeams.assign(command, teammate.id(), 1);
        String otherHost = "pub-team-host";
        user(otherHost, true);
        authenticateLive(otherHost);
        rejectLive(() -> liveTeams.read(quizId, lobby.id()), LiveSessionException.Reason.NOT_FOUND);
        rejectLive(() -> liveTeams.assign(command, teammate.id(), 1), LiveSessionException.Reason.NOT_FOUND);
        SecurityContextHolder.clearContext();
        rejectLive(() -> liveTeams.read(quizId, lobby.id()), LiveSessionException.Reason.NOT_FOUND);
        authenticateLive(username);
        assertThat(liveTeams.assign(command, teammate.id(), 1)).isEqualTo(acknowledgement);
        rejectLive(() -> restartedLive().create(new LiveSessionService.Create(quizId, lobby.revisionId(), UUID.randomUUID(),
                LiveSession.Settings.teams(4, 30))), LiveSessionException.Reason.NOT_FOUND);
        assertThat(live.start(new LiveSessionService.Start(quizId, individual.id(), UUID.randomUUID(), 0)).state())
                .isEqualTo(LiveSession.State.STARTED);
        assertThat(count("live_team_rosters")).isOne();
        assertThat(count("live_team_assignments")).isOne();
    }

    @Test void liveTeamsStayOutsideIndividualGameplayAndReadOperations() {
        var lobby = teamLobby(4);
        assertThatThrownBy(() -> rounds.read(quizId, lobby.id()))
                .isInstanceOfSatisfying(LiveRoundException.class, error -> assertThat(error.reason())
                        .isEqualTo(LiveRoundException.Reason.NOT_FOUND));
        var first = teamMember(lobby, "pub-team-private-first");
        teamMember(lobby, "pub-team-private-second");
        liveTeams.allocateRandomly(teamCommand(lobby, 0));
        liveTeams.lock(teamCommand(lobby, 1));
        live.start(new LiveSessionService.Start(quizId, lobby.id(), UUID.randomUUID(), 0));
        assertThatThrownBy(() -> rounds.read(quizId, lobby.id()))
                .isInstanceOfSatisfying(LiveRoundException.class, error -> assertThat(error.reason())
                        .isEqualTo(LiveRoundException.Reason.NOT_FOUND));
        rejectAdmission(() -> liveResume.host(quizId, lobby.id(), null), LiveAdmissionException.Reason.NOT_FOUND);
        rejectAdmission(() -> membership.remove(quizId, lobby.id(), first.id(), membershipCommand()),
                LiveAdmissionException.Reason.NOT_FOUND);
        assertThatThrownBy(() -> rounds.openNext(roundCommand(lobby, 1)))
                .isInstanceOfSatisfying(LiveRoundException.class, error -> assertThat(error.reason())
                        .isEqualTo(LiveRoundException.Reason.NOT_FOUND));
        assertThatThrownBy(() -> standings.host(quizId, lobby.id(), FIRST_STANDINGS_PAGE))
                .isInstanceOfSatisfying(LiveStandingsException.class, error -> assertThat(error.reason())
                        .isEqualTo(LiveStandingsException.Reason.NOT_FOUND));
        assertThatThrownBy(() -> standings.publish(quizId, lobby.id(), UUID.randomUUID(), "0".repeat(64)))
                .isInstanceOfSatisfying(LiveStandingsException.class, error -> assertThat(error.reason())
                        .isEqualTo(LiveStandingsException.Reason.NOT_FOUND));

        authenticateLive(first.account());
        String credential = first.grant().credential();
        rejectAdmission(() -> liveResume.participant(lobby.id(), credential, null), LiveAdmissionException.Reason.NOT_FOUND);
        rejectAdmission(() -> membership.leave(lobby.id(), membershipCommand(), credential), LiveAdmissionException.Reason.NOT_FOUND);
        rejectAdmission(() -> standings.participant(lobby.id(), credential, FIRST_STANDINGS_PAGE),
                LiveAdmissionException.Reason.NOT_FOUND);
        var item = rc().execute(status -> liveContent.nextItem(quizId, lobby.revisionId(), -1).orElseThrow());
        var response = new LiveResponseService.Command(UUID.randomUUID(), 1, 1, item.id(),
                json.createObjectNode().put("type", "TRUE_FALSE").put("answer", true));
        rejectLiveResponse(() -> liveResponses.submit(lobby.id(), response, credential), LiveResponseException.Reason.NOT_FOUND);
        assertThat(membership.reconnectTeam(lobby.id(), credential).membershipId()).isEqualTo(first.id());
        assertThat(endedMemberships()).isZero();
        assertThat(count("live_round_transitions")).isZero();
        assertThat(count("live_round_responses")).isZero();
        assertThat(count("live_standings_publications")).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveTeamsRetryTheSameCommandAfterEitherUnknownCommitOutcome(boolean committed) {
        var lobby = teamLobby(4);
        var first = teamMember(lobby, "pub-team-fault-first");
        var second = teamMember(lobby, "pub-team-fault-second");
        var command = teamCommand(lobby, 0);
        var fault = new LiveCommitFault("""
                SELECT COUNT(*) FROM live_team_receipts r JOIN live_team_rosters t ON t.session_id=r.session_id
                WHERE r.command_id=UUID_TO_BIN(?) AND t.version=1 AND JSON_LENGTH(r.allocation)=2
                """, command.commandId(), committed, new AtomicBoolean());
        CountingSource.liveCommitFault.set(fault);
        try {
            rejectLive(() -> liveTeams.allocateRandomly(command), LiveSessionException.Reason.UNAVAILABLE);
        } finally { CountingSource.liveCommitFault.remove(); }
        assertThat(fault.reached()).isTrue();
        var restarted = beans.createBean(LiveTeamServiceImpl.class);
        var observed = restarted.read(quizId, lobby.id()).roster();
        assertThat(observed.version()).isEqualTo(committed ? 1 : 0);
        assertThat(count("live_team_assignments")).isEqualTo(committed ? 2 : 0);
        assertThat(count("live_team_receipts")).isEqualTo(committed ? 1 : 0);
        var retry = restarted.allocateRandomly(command);
        assertThat(retry.allocation().keySet()).containsExactlyInAnyOrder(first.id(), second.id());
        if (committed) assertThat(retry.allocation()).isEqualTo(observed.assignments());
        assertThat(restarted.allocateRandomly(command)).isEqualTo(retry);
        assertThat(count("live_team_rosters")).isOne();
        assertThat(count("live_team_assignments")).isEqualTo(2);
        assertThat(count("live_team_receipts")).isOne();
    }

    @Test void liveTeamsRespectCallerRollbackAndMarkACaughtConflictRollbackOnly() {
        var lobby = teamLobby(4);
        var first = teamMember(lobby, "pub-team-rollback-first");
        var second = teamMember(lobby, "pub-team-rollback-second");
        var command = teamCommand(lobby, 0);

        rc().executeWithoutResult(status -> {
            var pending = liveTeams.allocateRandomly(command);
            assertThat(count("live_team_receipts")).isOne();
            assertThat(liveTeams.read(quizId, lobby.id()).roster().assignments()).isEqualTo(pending.allocation());
            status.setRollbackOnly();
        });
        assertThat(count("live_team_receipts")).isZero();
        assertThat(count("live_team_assignments")).isZero();

        assertThatThrownBy(() -> rc().executeWithoutResult(status -> {
            liveTeams.allocateRandomly(command);
            assertThat(count("live_team_rosters")).isOne();
            rejectLive(() -> liveTeams.assign(command, first.id(), 1), LiveSessionException.Reason.CONFLICT);
        })).isInstanceOf(UnexpectedRollbackException.class);
        assertThat(count("live_team_rosters")).isZero();
        assertThat(count("live_team_assignments")).isZero();
        assertThat(count("live_team_receipts")).isZero();
        assertThat(liveTeams.allocateRandomly(command).allocation().keySet()).containsExactlyInAnyOrder(first.id(), second.id());
        assertThat(count("live_team_receipts")).isOne();
    }

    @Test void liveTeamsMigrationPreservesAnIndividualLobbyAndAcceptsThePreviousInsertShape() {
        var before = openTwoSeatLobby();
        var grant = invite(before, "pub-team-v169");
        authenticateLive("pub-team-v169");
        UUID join = UUID.randomUUID();
        var acknowledgement = admission.join(before.id(), join, grant.credential());
        authenticateLive(username);

        removeLiveTeamMigration();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(7);

        assertThat(restartedLive().read(quizId, before.id())).isEqualTo(before);
        authenticateLive("pub-team-v169");
        assertThat(admission.join(before.id(), join, grant.credential())).isEqualTo(acknowledgement);
        var olderWriterLobby = UUID.randomUUID();
        assertThat(sql.update("""
                INSERT INTO live_sessions (id, host_id, quiz_id, revision_id, create_command_id,
                    mode, config_version, capacity, round_seconds, standings_policy, created_at)
                SELECT UUID_TO_BIN(?), host_id, quiz_id, revision_id, UUID_TO_BIN(?),
                    mode, config_version, capacity, round_seconds, standings_policy, created_at
                FROM live_sessions WHERE id=UUID_TO_BIN(?)
                """, olderWriterLobby.toString(), UUID.randomUUID().toString(), before.id().toString())).isOne();
        authenticateLive(username);
        assertThat(restartedLive().read(quizId, olderWriterLobby).settings()).isEqualTo(before.settings());
        assertThat(count("live_team_rosters")).isZero();
        assertThat(count("live_team_assignments")).isZero();
    }

    @Test void liveTeamsKeepDraftMembershipAndAllocationReceiptsOutOfJdbcTrace() {
        var lobby = teamLobby(4);
        var first = teamMember(lobby, "pub-team-trace-first");
        var second = teamMember(lobby, "pub-team-trace-second");
        var command = teamCommand(lobby, 0);
        var messages = captureJdbcTrace(() -> {
            var allocated = liveTeams.allocateRandomly(command);
            assertThat(liveTeams.read(quizId, lobby.id()).roster().assignments()).isEqualTo(allocated.allocation());
            assertThat(liveTeams.allocateRandomly(command)).isEqualTo(allocated);
        });
        assertJdbcStatementReached(messages, "INSERT INTO live_team_receipts");
        assertJdbcStatementReached(messages, "FROM live_team_receipts");
        assertPrivateJdbcValuesAbsent(messages, first.id().toString(), second.id().toString(), command.commandId().toString());
    }

    @Test void liveTeamsKeepJoinAndRemovalIdentifiersOutOfJdbcTrace() {
        var lobby = teamLobby(4);
        String account = "pub-team-join-remove-trace";
        var grant = invite(lobby, account);
        var accountId = sql.queryForObject("SELECT BIN_TO_UUID(user_id) FROM users WHERE username=?", String.class, account);
        var credentialDigest = sql.queryForObject("SELECT HEX(credential_digest) FROM live_join_grants WHERE id=UUID_TO_BIN(?)",
                String.class, grant.id().toString());
        var expiredDigest = sql.queryForObject("SELECT SHA2('expired-live-trace-fixture', 256)", String.class);
        var quotaClock = beans.getBean("authAdmissionClock", Clock.class);
        var expiredAt = LocalDateTime.ofInstant(quotaClock.instant().minusSeconds(1), ZoneOffset.UTC);
        assertThat(sql.update("""
                INSERT INTO auth_rate_limits (key_digest, dimension, admissions, expires_at)
                VALUES (?, 'live-join', '[]', ?)
                """, expiredDigest, expiredAt)).isOne();
        var join = UUID.randomUUID();
        var joined = new AtomicReference<LiveAdmissionService.Membership>();
        authenticateLive(account);
        var joinTrace = captureJdbcTrace(() -> {
            joined.set(admission.joinTeam(lobby.id(), join, grant.credential()));
            assertThat(admission.joinTeam(lobby.id(), join, grant.credential())).isEqualTo(joined.get());
        });
        assertJdbcStatementReached(joinTrace, "SELECT key_digest FROM auth_rate_limits WHERE key_digest = ? FOR UPDATE");
        assertJdbcStatementReached(joinTrace, "DELETE FROM auth_rate_limits WHERE key_digest = ? AND expires_at < ?");
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM auth_rate_limits WHERE key_digest = ?", Integer.class,
                expiredDigest)).isZero();
        assertPrivateJdbcValuesAbsent(joinTrace, expiredDigest);
        var quotaDigest = sql.queryForObject("SELECT key_digest FROM auth_rate_limits WHERE dimension='live-join'", String.class);
        var remove = membershipCommand();
        authenticateLive(username);
        var removeTrace = captureJdbcTrace(() -> {
            var removed = membership.removeFromTeam(quizId, lobby.id(), joined.get().id(), remove);
            assertThat(removed.state()).isEqualTo(LiveMembershipEnd.REMOVED);
            assertThat(membership.removeFromTeam(quizId, lobby.id(), joined.get().id(), remove)).isEqualTo(removed);
        });
        assertJdbcStatementReached(joinTrace, "INSERT INTO live_memberships");
        assertJdbcStatementReached(joinTrace, "FROM live_join_grants");
        assertJdbcStatementReached(removeTrace, "UPDATE live_memberships");
        assertJdbcStatementReached(removeTrace, "FROM live_memberships");
        assertThat(endedMemberships()).isOne();
        var trace = new ArrayList<>(joinTrace);
        trace.addAll(removeTrace);
        assertPrivateJdbcValuesAbsent(trace, account, accountId, joined.get().id().toString(), join.toString(),
                remove.commandId().toString(), ownerId.toString(), grant.id().toString(), grant.credential(),
                credentialDigest, credentialDigest.toLowerCase(Locale.ROOT), quotaDigest);
    }

    private static void assertJdbcStatementReached(List<String> messages, String statement) {
        assertThat(messages.stream().anyMatch(message -> message.contains(statement)))
                .as("JDBC logged the statement matching %s", statement)
                .isTrue();
    }

    private static void assertPrivateJdbcValuesAbsent(List<String> messages, String... values) {
        assertThat(messages.stream().anyMatch(message -> Arrays.stream(values).anyMatch(message::contains)))
                .as("Neither a private identifier nor a credential is included in JDBC TRACE")
                .isFalse();
    }

    private List<String> captureJdbcTrace(Runnable work) {
        var loggers = List.of((Logger) LoggerFactory.getLogger(JdbcTemplate.class),
                (Logger) LoggerFactory.getLogger(StatementCreatorUtils.class));
        var levels = loggers.stream().map(Logger::getLevel).toList();
        var additive = loggers.stream().map(Logger::isAdditive).toList();
        var captured = new ListAppender<ILoggingEvent>();
        captured.start();
        loggers.forEach(logger -> {
            logger.addAppender(captured);
            logger.setAdditive(false);
            logger.setLevel(Level.TRACE);
        });
        try {
            String probe = "live-teams-trace-control";
            assertThat(sql.queryForObject("SELECT LENGTH(?)", Integer.class, probe)).isEqualTo(probe.length());
            assertThat(captured.list).anyMatch(event -> event.getFormattedMessage().contains(probe));
            captured.list.clear();
            work.run();
        } finally {
            for (int index = 0; index < loggers.size(); index++) {
                var logger = loggers.get(index);
                logger.detachAppender(captured);
                logger.setLevel(levels.get(index));
                logger.setAdditive(additive.get(index));
            }
            captured.stop();
        }
        return captured.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveTeamsSerializeLockAndAdmissionWhileAnotherLobbyCommits(boolean lockFirst) throws Exception {
        var lobby = teamLobby(4);
        teamMember(lobby, "pub-team-race-first");
        teamMember(lobby, "pub-team-race-second");
        var allocation = liveTeams.allocateRandomly(teamCommand(lobby, 0));
        var lock = teamCommand(lobby, allocation.version());
        String incoming = "pub-team-race-incoming";
        var grant = invite(lobby, incoming);
        UUID join = UUID.randomUUID();
        Supplier<?> locking = () -> liveTeams.lock(lock);
        Supplier<?> admissionAttempt = () -> admission.joinTeam(lobby.id(), join, grant.credential());

        var peer = live.create(new LiveSessionService.Create(quizId, lobby.revisionId(), UUID.randomUUID(), lobby.settings()));
        var peerMember = teamMember(peer, "pub-team-race-peer");
        var result = raceTeamOperations(lockFirst ? username : incoming, lockFirst ? locking : admissionAttempt,
                lockFirst ? incoming : username, lockFirst ? admissionAttempt : locking, () -> {
                    assertThat(teamFacts.locked(lobby.id())).isFalse();
                    assertThat(count("live_memberships")).isEqualTo(3);
                    liveTeams.assign(teamCommand(peer, 0), peerMember.id(), 1);
                    assertThat(liveTeams.read(quizId, peer.id()).roster().assignments()).containsEntry(peerMember.id(), 1);
                });
        assertThat(teamFacts.locked(lobby.id())).isEqualTo(lockFirst);
        assertThat(count("live_memberships")).isEqualTo(lockFirst ? 3 : 4);
        if (lockFirst) {
            assertThat(result.get(0)).isEqualTo(liveTeams.lock(lock));
            assertThat(result.get(1)).isEqualTo(LiveAdmissionException.Reason.CLOSED);
        } else {
            assertThat(result.get(0)).isInstanceOf(LiveAdmissionService.Membership.class);
            assertThat(result.get(1)).isEqualTo(LiveSessionException.Reason.TEAM_ROSTER_NOT_READY);
            assertThat(liveTeams.read(quizId, lobby.id()).roster().version()).isEqualTo(allocation.version());
        }
    }

    @Test void liveTeamsLockWinsAgainstAMoveEvenWithTheNewVersion() throws Exception {
        var lobby = teamLobby(4);
        var first = teamMember(lobby, "pub-team-move-first");
        teamMember(lobby, "pub-team-move-second");
        var allocation = liveTeams.allocateRandomly(teamCommand(lobby, 0));
        var lock = teamCommand(lobby, allocation.version());
        var move = teamCommand(lobby, allocation.version() + 1);
        var result = raceTeamOperations(username, () -> liveTeams.lock(lock), username,
                () -> liveTeams.assign(move, first.id(), 3 - allocation.allocation().get(first.id())),
                () -> assertThat(teamFacts.locked(lobby.id())).isFalse());
        assertThat(result).containsExactly(liveTeams.lock(lock), LiveSessionException.Reason.CONFLICT);
        assertThat(liveTeams.read(quizId, lobby.id()).roster().assignments()).isEqualTo(allocation.allocation());
        assertThat(count("live_team_receipts")).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveTeamsSerializeLockAgainstRemovalOfTheLastMemberOfATeam(boolean lockFirst) throws Exception {
        var lobby = teamLobby(4);
        var first = teamMember(lobby, "pub-team-lock-first");
        teamMember(lobby, "pub-team-lock-second");
        var allocation = liveTeams.allocateRandomly(teamCommand(lobby, 0));
        var lock = teamCommand(lobby, allocation.version());
        var removal = membershipCommand();
        Supplier<?> locking = () -> liveTeams.lock(lock);
        Supplier<?> removing = () -> membership.removeFromTeam(quizId, lobby.id(), first.id(), removal);
        var result = raceTeamOperations(username, lockFirst ? locking : removing, username, lockFirst ? removing : locking,
                () -> assertThat(endedMemberships()).isZero());
        var fresh = liveTeams.read(quizId, lobby.id()).roster();
        assertThat(fresh.locked()).isEqualTo(lockFirst);
        assertThat(endedMemberships()).isOne();
        if (lockFirst) {
            assertThat(result.get(0)).isEqualTo(liveTeams.lock(lock));
            assertThat(fresh.assignments()).isEqualTo(allocation.allocation());
        } else {
            assertThat(result.get(1)).isEqualTo(LiveSessionException.Reason.TEAM_ROSTER_NOT_READY);
            assertThat(fresh.assignments()).doesNotContainKey(first.id());
            assertThat(fresh.version()).isEqualTo(allocation.version());
        }
        assertThat(count("live_team_receipts")).isEqualTo(lockFirst ? 2 : 1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveTeamsSerializeStartAgainstRemovalOfTheLastMemberOfATeam(boolean startFirst) throws Exception {
        var lobby = teamLobby(4);
        var first = teamMember(lobby, "pub-team-start-first");
        teamMember(lobby, "pub-team-start-second");
        var allocation = liveTeams.allocateRandomly(teamCommand(lobby, 0));
        liveTeams.lock(teamCommand(lobby, allocation.version()));
        var start = new LiveSessionService.Start(quizId, lobby.id(), UUID.randomUUID(), 0);
        var removal = membershipCommand();
        Supplier<?> starting = () -> live.start(start);
        Supplier<?> removing = () -> membership.removeFromTeam(quizId, lobby.id(), first.id(), removal);
        var result = raceTeamOperations(username, startFirst ? starting : removing, username, startFirst ? removing : starting,
                () -> assertThat(endedMemberships()).isZero());
        assertThat(endedMemberships()).isOne();
        assertThat(liveTeams.read(quizId, lobby.id()).roster().assignments()).isEqualTo(allocation.allocation());
        var fresh = restartedLive().read(quizId, lobby.id());
        if (startFirst) {
            assertThat(fresh.state()).isEqualTo(LiveSession.State.STARTED);
            assertThat(result.get(0)).isEqualTo(live.start(start));
        } else {
            assertThat(fresh.state()).isEqualTo(LiveSession.State.CREATED);
            assertThat(result.get(1)).isEqualTo(LiveSessionException.Reason.TEAM_ROSTER_NOT_READY);
        }
    }

    private List<Object> raceTeamOperations(String holder, Supplier<?> first, String waiter, Supplier<?> second,
                                            Runnable whileWaiting) throws Exception {
        var gate = new Gate();
        try (var workers = new TestWorkers()) {
            var active = workers.executor.submit(() -> {
                authenticateLive(holder);
                try {
                    return rc().execute(status -> {
                        Object outcome = first.get();
                        gate.entered.countDown();
                        awaitLiveMembershipTestGate(gate.release, 20);
                        return outcome;
                    });
                } finally { SecurityContextHolder.clearContext(); }
            });
            try {
                awaitLiveMembershipTestGate(gate.entered, 12);
                var waiting = workers.executor.submit(() -> {
                    authenticateLive(waiter);
                    try { return second.get(); }
                    catch (LiveSessionException failure) { return failure.reason(); }
                    catch (LiveAdmissionException failure) { return failure.reason(); }
                    finally { SecurityContextHolder.clearContext(); }
                });
                awaitLiveSessionRowWait("X", "X");
                whileWaiting.run();
                gate.release.countDown();
                return List.of(active.get(15, TimeUnit.SECONDS), waiting.get(15, TimeUnit.SECONDS));
            } finally { gate.release.countDown(); }
        }
    }

    private LiveSession teamLobby(int capacity) {
        var create = prepareLiveCreate();
        return live.create(new LiveSessionService.Create(quizId, create.revisionId(), create.commandId(),
                LiveSession.Settings.teams(capacity, 30)));
    }

    private TeamMember teamMember(LiveSession lobby, String account) {
        var grant = invite(lobby, account);
        authenticateLive(account);
        var command = UUID.randomUUID();
        var joined = admission.joinTeam(lobby.id(), command, grant.credential());
        authenticateLive(username);
        return new TeamMember(account, joined.id(), command, grant);
    }

    private LiveTeamService.Command teamCommand(LiveSession lobby, long version) {
        return new LiveTeamService.Command(quizId, lobby.id(), UUID.randomUUID(), version);
    }

    private record TeamMember(String account, UUID id, UUID command, LiveAdmissionService.IssuedGrant grant) { }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveAdmissionRollsBackReachedWriteAndPreservesOuterTransactionOwnership(boolean afterStart) {
        var session = openTwoSeatLobby();
        var grant = invite(session, "pub-invited");
        UUID command = UUID.randomUUID();
        if (afterStart) {
            live.start(new LiveSessionService.Start(quizId, session.id(), UUID.randomUUID(), session.version()));
            rounds.openNext(roundCommand(session, 1));
        }
        authenticateLive("pub-invited");
        long observations = occupancySamples();

        faults.failAdmission = true;
        rejectAdmission(() -> admission.join(session.id(), command, grant.credential()), LiveAdmissionException.Reason.UNAVAILABLE);
        assertThat(faults.reached).isTrue();
        assertThat(count("live_memberships")).isZero();
        assertThat(quotaCharges()).isOne();
        assertThat(occupancySamples()).isEqualTo(observations);
        faults.failAdmission = false;

        var outer = new TransactionTemplate(transactions);
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        outer.executeWithoutResult(status -> {
            assertThat(measure(() -> rejectAdmission(() -> admission.join(session.id(), command, grant.credential()),
                    LiveAdmissionException.Reason.UNSUPPORTED_TRANSACTION))).isZero();
        });
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        outer.executeWithoutResult(status -> {
            admission.join(session.id(), command, grant.credential());
            assertThat(count("live_memberships")).isOne();
            status.setRollbackOnly();
        });
        assertThat(count("live_memberships")).isZero();
        assertThat(quotaCharges()).isEqualTo(2);
        assertThat(occupancySamples()).isEqualTo(observations);
        assertThat(admittedRoundVersion(admission.join(session.id(), command, grant.credential()).id()))
                .isEqualTo(afterStart ? 2L : 0L);
        assertThat(count("live_memberships")).isOne();
        assertThat(occupancySamples()).isEqualTo(observations + 1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveAdmissionDenialRollsBackEarlierWorkInAJoinedTransaction(boolean revoked) {
        var lobby = openTwoSeatLobby();
        var grant = invite(lobby, "pub-invited");
        var withdrawn = admission.issue(quizId, lobby.id(), "pub-invited", databaseTime().plusSeconds(60));
        admission.revoke(quizId, lobby.id(), withdrawn.id());
        authenticateLive("pub-invited");
        long observations = occupancySamples();
        var outer = new TransactionTemplate(transactions);
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        assertThatThrownBy(() -> outer.executeWithoutResult(status -> {
            admission.join(lobby.id(), UUID.randomUUID(), grant.credential());
            assertThat(count("live_memberships")).isOne();
            rejectAdmission(() -> admission.join(lobby.id(), UUID.randomUUID(), revoked ? withdrawn.credential() : null),
                    LiveAdmissionException.Reason.NOT_FOUND);
            assertThat(status.isRollbackOnly()).isTrue();
        })).isInstanceOf(UnexpectedRollbackException.class);
        assertThat(count("live_memberships")).isZero();
        assertThat(quotaCharges()).isEqualTo(2);
        assertThat(occupancySamples()).isEqualTo(observations);
    }

    @Test void liveAdmissionStandaloneRequestsNeverHoldTwoConnectionsAndObserveCommittedCapacity() throws Exception {
        var session = openTwoSeatLobby();
        var first = invite(session, "pub-first");
        var last = invite(session, "pub-last");
        var contenders = new CyclicBarrier(2);
        UUID firstCommand = UUID.randomUUID(), lastCommand = UUID.randomUUID();
        var firstUsage = new ConnectionUsage();
        var lastUsage = new ConnectionUsage();
        var earlier = metrics.find("quizmaker.live.lobby.occupancy.ratio").summary();
        long samples = occupancySamples();
        double total = earlier == null ? 0 : earlier.totalAmount();
        try (var workers = new TestWorkers()) {
            var a = workers.executor.submit(() -> measuredJoin("pub-first", session, firstCommand, first, contenders, firstUsage));
            var b = workers.executor.submit(() -> measuredJoin("pub-last", session, lastCommand, last, contenders, lastUsage));
            assertThat(a.get(15, TimeUnit.SECONDS)).isInstanceOf(LiveAdmissionService.Membership.class);
            assertThat(b.get(15, TimeUnit.SECONDS)).isInstanceOf(LiveAdmissionService.Membership.class);
        }
        for (var usage : List.of(firstUsage, lastUsage)) {
            assertThat(usage.opened).isGreaterThanOrEqualTo(3);
            assertThat(usage.peak).isOne();
            assertThat(usage.active).isZero();
        }
        assertThat(count("live_memberships")).isEqualTo(2);
        assertThat(quotaCharges()).isEqualTo(2);
        var ratio = metrics.get("quizmaker.live.lobby.occupancy.ratio").summary();
        assertThat(ratio.getId().getTags()).isEmpty();
        assertThat(ratio.count()).isEqualTo(samples + 2);
        assertThat(ratio.totalAmount() - total).isCloseTo(1.5, within(1e-12));
        authenticateLive("pub-first");
        admission.join(session.id(), firstCommand, first.credential());
        assertThat(ratio.count()).isEqualTo(samples + 2);
    }

    @Test void liveAdmissionUsesDatabaseExpiryAndHandlesLegacyFutureDatedLobbies() {
        var session = live.create(prepareLiveCreate());
        Instant databaseNow = databaseTime();
        Instant legacyCreatedAt = databaseNow.plusSeconds(120);
        assertThat(sql.update("UPDATE live_sessions SET created_at=? WHERE id=UUID_TO_BIN(?)",
                LocalDateTime.ofInstant(legacyCreatedAt, ZoneOffset.UTC), session.id().toString())).isOne();
        user("pub-clock", false);
        rejectAdmission(() -> admission.issue(quizId, session.id(), "pub-clock", databaseNow.minusSeconds(1)),
                LiveAdmissionException.Reason.INVALID);
        assertThat(count("live_join_grants")).isZero();
        var tooShort = admission.issue(quizId, session.id(), "pub-clock", legacyCreatedAt);
        var grant = admission.issue(quizId, session.id(), "pub-clock", databaseNow.plusSeconds(180));
        authenticateLive("pub-clock");
        rejectAdmission(() -> admission.join(session.id(), UUID.randomUUID(), tooShort.credential()),
                LiveAdmissionException.Reason.NOT_FOUND);
        assertThat(count("live_memberships")).isZero();
        UUID command = UUID.randomUUID();
        var receipt = admission.join(session.id(), command, grant.credential());
        assertThat(receipt.admittedAt()).isEqualTo(legacyCreatedAt).isBefore(grant.expiresAt());
        var secondReplica = beans.createBean(LiveAdmissionServiceImpl.class);
        assertThat(secondReplica.join(session.id(), command, grant.credential())).isEqualTo(receipt);
        assertThat(count("live_memberships")).isOne();
        assertThat(sql.update("UPDATE live_join_grants SET expires_at=UTC_TIMESTAMP(6) WHERE id=UUID_TO_BIN(?)",
                grant.id().toString())).isOne();
        rejectAdmission(() -> admission.join(session.id(), command, grant.credential()), LiveAdmissionException.Reason.NOT_FOUND);
        rejectAdmission(() -> secondReplica.join(session.id(), command, grant.credential()), LiveAdmissionException.Reason.NOT_FOUND);
        assertThat(count("live_memberships")).isOne();
    }

    @Test void liveRoundsFollowTheBoundPublicationAndReplayExactFactsAfterRestart() {
        UUID first = question(QuestionType.TRUE_FALSE, null);
        UUID second = question(QuestionType.TRUE_FALSE, null);
        var publication = service.publish(command(0, first, second)).publication();
        var revision = publication.revision().id();
        var originalOrder = revisionItemIds(revision);
        authenticateLive(username);
        var session = live.create(new LiveSessionService.Create(quizId, revision, UUID.randomUUID(),
                new LiveSession.Settings(4, 30)));
        var openFirst = roundCommand(session, 1);
        assertThat(rounds.read(quizId, session.id()).phase()).isEqualTo(Phase.LOBBY);
        rejectRound(() -> rounds.openNext(openFirst), LiveRoundException.Reason.CONFLICT);
        var start = new LiveSessionService.Start(quizId, session.id(), UUID.randomUUID(), 0);
        var started = live.start(start);
        assertThat(rounds.read(quizId, session.id()))
                .isEqualTo(new LiveRoundProgress(session.id(), 1, Phase.READY, null));

        authenticate(username);
        var replacement = service.publish(command(1, second, first)).publication();
        assertThat(replacement.revision().id()).isNotEqualTo(revision);
        authenticateLive(username);

        var firstOpen = rounds.openNext(openFirst);
        assertThat(firstOpen.version()).isEqualTo(2);
        assertThat(firstOpen.round().itemId()).isEqualTo(originalOrder.get(0));
        assertThat(firstOpen.round().openedAt()).isAfterOrEqualTo(started.startedAt());
        assertThat(firstOpen.round().deadline()).isEqualTo(firstOpen.round().openedAt().plusSeconds(30));
        assertThat(firstOpen.round().closedAt()).isNull();
        assertThat(restartedRounds().read(quizId, session.id())).isEqualTo(firstOpen);
        assertThat(json.findAndRegisterModules().valueToTree(firstOpen).toString())
                .doesNotContain(originalOrder.get(1).toString(), "explanation", "correct", "content");
        rejectRound(() -> rounds.openNext(roundCommand(session, 2)), LiveRoundException.Reason.CONFLICT);
        rejectRound(() -> atLiveTime(firstOpen.round().openedAt().plusSeconds(1),
                () -> rounds.closeDue(roundCommand(session, 2))), LiveRoundException.Reason.NOT_DUE);
        rejectRound(() -> rounds.forceClose(roundCommand(session, 2), " "), LiveRoundException.Reason.INVALID);
        rejectRound(() -> rounds.forceClose(roundCommand(session, 2), "a".repeat(501)), LiveRoundException.Reason.INVALID);

        var force = roundCommand(session, 2);
        String reason = "The room needs to switch to a new projector";
        var forceTime = firstOpen.round().openedAt().plusSeconds(8);
        var closed = atLiveTime(forceTime, () -> rounds.forceClose(force, reason));
        assertThat(closed.phase()).isEqualTo(Phase.CLOSED);
        assertThat(closed.round().closedAt()).isEqualTo(forceTime);
        assertThat(sql.queryForMap("""
                SELECT BIN_TO_UUID(actor_id) AS actor, audit_reason, operation FROM live_round_transitions
                WHERE session_id=UUID_TO_BIN(?) AND state_version=3
                """, session.id().toString())).containsEntry("actor", ownerId.toString())
                .containsEntry("audit_reason", reason).containsEntry("operation", "FORCE_CLOSE");

        var openSecond = rounds.openNext(roundCommand(session, 3));
        assertThat(openSecond.round().number()).isEqualTo(2);
        assertThat(openSecond.round().itemId()).isEqualTo(originalOrder.get(1));
        assertThat(openSecond.round().openedAt()).isAfterOrEqualTo(closed.round().closedAt());
        assertThat(restartedRounds().openNext(openFirst)).isEqualTo(firstOpen);
        assertThat(restartedRounds().forceClose(force, reason)).isEqualTo(closed);
        rejectRound(() -> rounds.forceClose(force, "Different reason"), LiveRoundException.Reason.CONFLICT);
        rejectRound(() -> rounds.forceClose(new LiveRoundService.Command(quizId, session.id(), force.commandId(), 3),
                reason), LiveRoundException.Reason.CONFLICT);
        var finalRound = atLiveTime(openSecond.round().deadline(),
                () -> expiry.closeDue(session.id(), UUID.randomUUID(), 4));
        assertThat(finalRound.phase()).isEqualTo(Phase.FINISHED);
        assertThat(finalRound.round().closedAt()).isEqualTo(openSecond.round().deadline());
        assertThat(restartedRounds().read(quizId, session.id())).isEqualTo(finalRound);
        rejectRound(() -> rounds.openNext(roundCommand(session, finalRound.version())), LiveRoundException.Reason.CONFLICT);
        assertThat(live.start(start)).isEqualTo(started);
        assertThat(count("live_round_transitions")).isEqualTo(4);
        assertThat(count("attempt_form")).isZero();
    }

    @Test void liveResponseUsesSavedWindowAndReplaysOnlyWithCurrentAuthorityAfterFinish() {
        var fixture = liveAnswerFixture(1);
        var current = fixture.open();
        var command = liveAnswer(current, true);
        var credential = fixture.firstGrant().credential();
        var deadline = current.round().deadline();

        authenticateLive("pub-response-second");
        rejectLiveResponse(() -> liveResponses.submit(current.sessionId(), command, credential), LiveResponseException.Reason.NOT_FOUND);
        authenticateLive("pub-response-first");
        var wrongItem = new LiveResponseService.Command(UUID.randomUUID(), 1, current.version(), UUID.randomUUID(), command.response());
        rejectLiveResponse(() -> liveResponses.submit(current.sessionId(), wrongItem, credential), LiveResponseException.Reason.ROUND_CONFLICT);
        rejectLiveResponse(() -> atLiveTime(current.round().openedAt().minusSeconds(1),
                () -> liveResponses.submit(current.sessionId(), command, credential)), LiveResponseException.Reason.WINDOW_CLOSED);
        rejectLiveResponse(() -> atLiveTime(deadline, () -> liveResponses.submit(current.sessionId(), command, credential)),
                LiveResponseException.Reason.WINDOW_CLOSED);
        assertThat(count("live_round_responses")).isZero();

        var acceptedAt = deadline.minusSeconds(1);
        var receipt = atLiveTime(acceptedAt, () -> liveResponses.submit(current.sessionId(), command, credential));
        assertThat(receipt.receivedAt()).isEqualTo(acceptedAt);
        assertThat(receipt.itemId()).isEqualTo(current.round().itemId());
        assertThat(receipt.roundVersion()).isEqualTo(current.version());
        assertThat(sql.queryForObject("SELECT JSON_EXTRACT(normalized_response, '$.answer') FROM live_round_responses",
                String.class)).isEqualTo("true");
        rejectLiveResponse(() -> liveResponses.submit(current.sessionId(), liveAnswer(current, false), credential),
                LiveResponseException.Reason.COMMAND_CONFLICT);

        authenticateLive(username);
        assertThat(atLiveTime(deadline, () -> rounds.closeDue(roundCommand(fixture.session(), current.version()))).phase())
                .isEqualTo(Phase.FINISHED);
        authenticateLive("pub-response-first");
        var restarted = beans.createBean(LiveResponseServiceImpl.class);
        assertThat(atLiveTime(deadline.plusSeconds(1), () -> restarted.submit(current.sessionId(), command, credential)))
                .isEqualTo(receipt);
        authenticateLive("pub-response-second");
        rejectLiveResponse(() -> liveResponses.submit(current.sessionId(), liveAnswer(current, true),
                fixture.secondGrant().credential()), LiveResponseException.Reason.WINDOW_CLOSED);
        authenticateLive(username);
        admission.revoke(quizId, current.sessionId(), fixture.firstGrant().id());
        authenticateLive("pub-response-first");
        rejectLiveResponse(() -> restarted.submit(current.sessionId(), command, credential), LiveResponseException.Reason.NOT_FOUND);
        assertThat(count("live_round_responses")).isOne();
        assertThat(count("attempts")).isZero();
    }

    @Test void liveResponseJoinedRollbackRemovesReachedWriteAndPermitsSameCommand() {
        var fixture = liveAnswerFixture(1);
        var current = fixture.open();
        var command = liveAnswer(current, false);
        var credential = fixture.firstGrant().credential();
        authenticateLive("pub-response-first");
        var rolledBack = rc().execute(status -> {
            var response = liveResponses.submit(current.sessionId(), command, credential);
            assertThat(count("live_round_responses")).isOne();
            assertThat(scoringRowCount("live_scoring_work", "response_id", response.responseId())).isOne();
            status.setRollbackOnly();
            return response;
        });
        assertThat(count("live_round_responses")).isZero();
        assertThat(count("live_scoring_work")).isZero();
        assertThat(liveResponses.submit(current.sessionId(), command, credential).responseId())
                .isNotEqualTo(rolledBack.responseId());
        assertThat(count("live_round_responses")).isOne();
        assertThat(count("live_scoring_work")).isOne();
    }

    @Test void liveResponseUsesTheServerTimeSampleTakenBeforeAuthorityWait() {
        var fixture = liveAnswerFixture(1);
        var current = fixture.open();
        Instant beforeDeadline = current.round().deadline().minusSeconds(1);
        Instant afterDeadline = current.round().deadline().plusSeconds(1);
        var authority = beans.getBean(LiveMembershipAuthority.class);
        // Move the clock on the enlisted connection when authority work starts, then use the real locks and grant.
        LiveMembershipAuthority delayedAuthority = new LiveMembershipAuthority() {
            @Override
            public ActiveMember lockForResponse(UUID sessionId, String grant) {
                setLiveTime(afterDeadline);
                assertThat(databaseTime()).isEqualTo(afterDeadline);
                return authority.lockForResponse(sessionId, grant);
            }

            @Override
            public SnapshotMember lockForSnapshot(UUID sessionId, String grant) {
                return authority.lockForSnapshot(sessionId, grant);
            }

            @Override
            public RosterMember lockForRoster(UUID sessionId, String grant) {
                return authority.lockForRoster(sessionId, grant);
            }
        };
        var responses = new LiveResponseServiceImpl(delayedAuthority,
                new JdbcLiveSessionRepository(new NamedParameterJdbcTemplate(dataSource), recoveryGuard),
                new JdbcLiveRoundRepository(sql), beans.getBean(LiveResponseRepository.class), scoringQueue, liveContent,
                beans.getBean(QuestionContractRegistry.class), metrics, transactions);
        authenticateLive("pub-response-first");
        var saved = atLiveTime(beforeDeadline, () -> responses.submit(current.sessionId(), liveAnswer(current, true),
                fixture.firstGrant().credential()));
        assertThat(saved.receivedAt()).isEqualTo(beforeDeadline);
        assertThat(count("live_round_responses")).isOne();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveResponseRechecksGrantExpiryAfterARealMembershipLockWait(boolean replay) throws Exception {
        var fixture = liveAnswerFixture(1);
        var open = fixture.open();
        var command = liveAnswer(open, true);
        var grant = fixture.firstGrant();
        Instant received = open.round().openedAt().plusSeconds(1);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var expiredAfterLock = new CountDownLatch(1);
        var authority = beans.getBean(LiveMembershipAuthority.class);
        authenticateLive("pub-response-first");
        var saved = replay ? atLiveTime(received, () -> liveResponses.submit(open.sessionId(), command, grant.credential())) : null;

        try (var workers = new TestWorkers()) {
            var holder = workers.executor.submit(() -> {
                authenticateLive("pub-response-first");
                return atLiveTime(received, () -> {
                    var member = authority.lockForResponse(open.sessionId(), grant.credential());
                    locked.countDown();
                    awaitLiveMembershipTestGate(release, 15);
                    return member;
                });
            });
            try {
                assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
                var waiter = workers.executor.submit(() -> {
                    authenticateLive("pub-response-first");
                    faults.afterResponseMemberLock.set(() -> {
                        setLiveTime(grant.expiresAt());
                        assertThat(databaseTime()).isEqualTo(grant.expiresAt());
                        expiredAfterLock.countDown();
                    });
                    try {
                        rejectLiveResponse(() -> atLiveTime(received,
                                () -> liveResponses.submit(open.sessionId(), command, grant.credential())),
                                LiveResponseException.Reason.NOT_FOUND);
                    } finally {
                        faults.afterResponseMemberLock.remove();
                    }
                });
                awaitLiveSessionRowWait("X", "X", "live_memberships");
                release.countDown();
                assertThat(holder.get(10, TimeUnit.SECONDS).id()).isNotNull();
                waiter.get(10, TimeUnit.SECONDS);
                assertThat(expiredAfterLock.getCount()).isZero();
            } finally {
                release.countDown();
            }
        }
        assertThat(count("live_round_responses")).isEqualTo(replay ? 1 : 0);
        var valid = atLiveTime(received, () -> liveResponses.submit(open.sessionId(), command, grant.credential()));
        if (replay) assertThat(valid).isEqualTo(saved);
        assertThat(count("live_round_responses")).isOne();
    }

    @Test void liveResponseRejectsFractionalGapIdsBeforeAndAfterValidAcceptance() {
        var fixture = liveAnswerFixture(1, null, QuestionType.FILL_GAP);
        var open = fixture.open();
        var body = json.createObjectNode().put("type", "FILL_GAP");
        int gap = QuestionContracts.example(QuestionType.FILL_GAP, QuestionContracts.View.AUTHOR)
                .path("gaps").get(0).path("id").intValue();
        body.putArray("answers").addObject().put("gapId", gap).put("answer", "synthetic");
        var fractional = body.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) fractional.path("answers").get(0)).put("gapId", (double) gap);
        var commandId = UUID.randomUUID();
        var correct = new LiveResponseService.Command(commandId, 1, open.version(), open.round().itemId(), body);
        var invalid = new LiveResponseService.Command(commandId, 1, open.version(), open.round().itemId(), fractional);
        var credential = fixture.firstGrant().credential();
        authenticateLive("pub-response-first");

        rejectLiveResponse(() -> liveResponses.submit(open.sessionId(), invalid, credential), LiveResponseException.Reason.INVALID);
        assertThat(count("live_round_responses")).isZero();
        var saved = liveResponses.submit(open.sessionId(), correct, credential);
        rejectLiveResponse(() -> liveResponses.submit(open.sessionId(), invalid, credential), LiveResponseException.Reason.INVALID);
        assertThat(liveResponses.submit(open.sessionId(), correct, credential)).isEqualTo(saved);
        assertThat(count("live_round_responses")).isOne();
    }

    @Test void liveResponseDistinguishesDamagedPublishedContentFromAnInvalidAnswer() {
        var fixture = liveAnswerFixture(1);
        var open = fixture.open();
        var answer = liveAnswer(open, true);
        var credential = fixture.firstGrant().credential();
        var retained = sql.queryForMap("""
                SELECT BIN_TO_UUID(r.id) id, r.content FROM question_revisions r
                JOIN quiz_revision_items i ON i.question_revision_id=r.id WHERE i.id=UUID_TO_BIN(?)
                """, open.round().itemId().toString());
        authenticateLive("pub-response-first");
        assertThat(sql.update("UPDATE question_revisions SET content=JSON_OBJECT() WHERE id=UUID_TO_BIN(?)", retained.get("id")))
                .isOne();
        try {
            rejectLiveResponse(() -> liveResponses.submit(open.sessionId(), answer, credential), LiveResponseException.Reason.UNAVAILABLE);
            assertThat(count("live_round_responses")).isZero();
        } finally {
            assertThat(sql.update("UPDATE question_revisions SET content=? WHERE id=UUID_TO_BIN(?)",
                    retained.get("content"), retained.get("id"))).isOne();
        }
        var invalidBody = json.createObjectNode().put("type", "TRUE_FALSE").put("answer", "true");
        var invalid = new LiveResponseService.Command(answer.commandId(), 1, open.version(), open.round().itemId(), invalidBody);
        rejectLiveResponse(() -> liveResponses.submit(open.sessionId(), invalid, credential), LiveResponseException.Reason.INVALID);
        assertThat(liveResponses.submit(open.sessionId(), answer, credential).itemId()).isEqualTo(open.round().itemId());
        assertThat(count("live_round_responses")).isOne();
    }

    @Test void liveResponseSessionPreparationMapsPublicationOutageAndCanRetry() {
        var create = prepareLiveCreate();
        var responseEnabled = responseEnabledLiveService();
        faults.failPublicationImageRead = true;
        try {
            rejectLive(() -> responseEnabled.create(create), LiveSessionException.Reason.UNAVAILABLE);
            assertThat(faults.reached).isTrue();
            assertThat(count("live_sessions")).isZero();
            assertThat(count("question_revision_contract_bindings")).isZero();
        } finally {
            faults.failPublicationImageRead = false;
        }
        var created = responseEnabled.create(create);
        assertThat(created.revisionId()).isEqualTo(create.revisionId());
        assertThat(responseEnabled.create(create)).isEqualTo(created);
        assertThat(count("live_sessions")).isOne();
        assertThat(count("question_revision_contract_bindings")).isOne();
    }

    @Test void liveResponseChecksTheStoredContractBeforeRejectingAnAnswerType() {
        var fixture = liveAnswerFixture(1);
        var open = fixture.open();
        var answer = liveAnswer(open, true);
        var credential = fixture.firstGrant().credential();
        var differentType = new LiveResponseService.Command(answer.commandId(), 1, open.version(),
                open.round().itemId(), json.createObjectNode().put("type", "OPEN").put("answer", "synthetic"));
        var retainedId = sql.queryForObject("""
                SELECT BIN_TO_UUID(r.id) FROM question_revisions r
                JOIN quiz_revision_items i ON i.question_revision_id=r.id WHERE i.id=UUID_TO_BIN(?)
                """, String.class, open.round().itemId().toString());
        authenticateLive("pub-response-first");
        assertThat(sql.update("UPDATE question_revisions SET question_type='OPEN' WHERE id=UUID_TO_BIN(?)", retainedId))
                .isOne();
        try {
            rejectLiveResponse(() -> liveResponses.submit(open.sessionId(), answer, credential), LiveResponseException.Reason.UNAVAILABLE);
            rejectLiveResponse(() -> liveResponses.submit(open.sessionId(), differentType, credential), LiveResponseException.Reason.UNAVAILABLE);
            assertThat(count("live_round_responses")).isZero();
        } finally {
            assertThat(sql.update("UPDATE question_revisions SET question_type='TRUE_FALSE' WHERE id=UUID_TO_BIN(?)", retainedId))
                    .isOne();
        }
        rejectLiveResponse(() -> liveResponses.submit(open.sessionId(), differentType, credential), LiveResponseException.Reason.INVALID);
        assertThat(liveResponses.submit(open.sessionId(), answer, credential).itemId()).isEqualTo(open.round().itemId());
        assertThat(count("live_round_responses")).isOne();
    }

    @Test void liveCreateRejectsDamagedPublishedQuestionContentAndCanRetry() {
        var create = prepareLiveCreate();
        var responseEnabled = responseEnabledLiveService();
        var retained = sql.queryForMap("""
                SELECT BIN_TO_UUID(r.id) id, r.content FROM question_revisions r
                JOIN quiz_revision_items i ON i.question_revision_id=r.id WHERE i.quiz_revision_id=UUID_TO_BIN(?)
                """, create.revisionId().toString());
        assertThat(sql.update("UPDATE question_revisions SET content=JSON_OBJECT() WHERE id=UUID_TO_BIN(?)", retained.get("id")))
                .isOne();
        try {
            rejectLive(() -> responseEnabled.create(create), LiveSessionException.Reason.UNAVAILABLE);
            assertThat(count("live_sessions")).isZero();
            assertThat(count("question_revision_contract_bindings")).isZero();
        } finally {
            assertThat(sql.update("UPDATE question_revisions SET content=? WHERE id=UUID_TO_BIN(?)",
                    retained.get("content"), retained.get("id"))).isOne();
        }
        var created = responseEnabled.create(create);
        assertThat(created.revisionId()).isEqualTo(create.revisionId());
        assertThat(responseEnabled.create(create)).isEqualTo(created);
        assertThat(count("live_sessions")).isOne();
        assertThat(count("question_revision_contract_bindings")).isOne();
    }

    @Test void liveResponseSerializesTheSameMemberButAllowsAnotherMemberToCommit() throws Exception {
        var fixture = liveAnswerFixture(1);
        var current = fixture.open();
        var command = liveAnswer(current, true);
        var alternate = liveAnswer(current, false);
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var workers = new TestWorkers()) {
            var holder = workers.executor.submit(() -> {
                authenticateLive("pub-response-first");
                return rc().execute(status -> {
                    var receipt = liveResponses.submit(current.sessionId(), command, fixture.firstGrant().credential());
                    reached.countDown();
                    awaitLiveMembershipTestGate(release, 15);
                    return receipt;
                });
            });
            try {
                assertThat(reached.await(10, TimeUnit.SECONDS)).isTrue();
                var independent = workers.executor.submit(() -> {
                    authenticateLive("pub-response-second");
                    return liveResponses.submit(current.sessionId(), command, fixture.secondGrant().credential());
                });
                assertThat(independent.get(10, TimeUnit.SECONDS).roundNumber()).isOne();
                assertThat(count("live_round_responses")).isOne();
                var competing = workers.executor.submit(() -> {
                    authenticateLive("pub-response-first");
                    return org.assertj.core.api.Assertions.catchThrowableOfType(
                            () -> liveResponses.submit(current.sessionId(), alternate, fixture.firstGrant().credential()),
                            LiveResponseException.class);
                });
                awaitLiveSessionRowWait("X", "X", "live_memberships");
                release.countDown();
                assertThat(competing.get(10, TimeUnit.SECONDS).reason()).isEqualTo(LiveResponseException.Reason.COMMAND_CONFLICT);
                authenticateLive("pub-response-first");
                assertThat(liveResponses.submit(current.sessionId(), command, fixture.firstGrant().credential()))
                        .isEqualTo(holder.get(10, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
        }
        assertThat(count("live_round_responses")).isEqualTo(2);
    }

    @Test void liveResponseReadCostDoesNotGrowWithPublicationSize() {
        var first = liveAnswerFixture(1);
        var second = liveAnswerFixture(22, first.firstQuestion());
        authenticateLive("pub-response-first");
        int small = measure(() -> liveResponses.submit(first.open().sessionId(), liveAnswer(first.open(), true),
                first.firstGrant().credential()));
        assertThat(CountingSource.selectedQuestions.get()).isOne();
        int large = measure(() -> liveResponses.submit(second.open().sessionId(), liveAnswer(second.open(), true),
                second.firstGrant().credential()));
        assertThat(small).isPositive().isEqualTo(large);
        assertThat(CountingSource.selectedQuestions.get()).isOne();
    }

    private static final LiveStandingsService.Paging FIRST_STANDINGS_PAGE = new LiveStandingsService.Paging(0, 50, null);

    @Test void liveStandingsReleaseClosedReadyRoundsAndRebuildCorrectionsUnderCurrentAuthority() {
        var first = standingsFixture(StandingsPolicy.END_OF_ROUND, 2);
        var session = first.session();
        var opened = first.open().round().openedAt();
        var anna = acceptLiveAnswer(first, true, true, opened.plusSeconds(10));
        var boris = acceptLiveAnswer(first, false, true, opened.plusSeconds(12));
        liveScoring.score(anna).orElseThrow();
        assertThat(participantStandings(first).entries()).isEmpty();
        var closed = closeStandingsRound(first);
        assertThat(participantStandings(first).visibility()).isEqualTo(LiveStandingsService.Visibility.PENDING);
        liveScoring.score(boris).orElseThrow();
        var firstRelease = participantStandings(first);
        assertThat(firstRelease.entries()).extracting(LiveStanding::tieTimeMicros)
                .containsExactly(10_000_000L, 12_000_000L);

        authenticateLive(username);
        var next = rounds.openNext(roundCommand(session, closed.version()));
        var second = new LiveAnswerFixture(session, next, first.firstGrant(), first.secondGrant(), first.firstQuestion());
        var wrong = acceptLiveAnswer(second, false, false, next.round().openedAt().plusSeconds(1));
        liveScoring.score(wrong).orElseThrow();
        assertThat(participantStandings(first)).isEqualTo(firstRelease);
        assertThat(closeStandingsRound(second).phase()).isEqualTo(LiveRoundProgress.Phase.FINISHED);

        var finalRelease = participantStandings(first);
        assertThat(finalRelease.entries()).extracting(LiveStanding::points).containsExactly(1, 1);
        assertThat(finalRelease.entries()).extracting(LiveStanding::tieTimeMicros)
                .containsExactly(40_000_000L, 42_000_000L);
        assertThat(finalRelease.entries()).extracting(LiveStanding::pseudonym)
                .containsExactlyElementsOf(firstRelease.entries().stream().map(LiveStanding::pseudonym).toList());
        var firstPage = standings.participant(session.id(), first.firstGrant().credential(),
                new LiveStandingsService.Paging(0, 1, null));
        assertThat(firstPage.entries()).containsExactly(finalRelease.entries().get(0));
        assertThat(firstPage.nextOffset()).isOne();
        assertThat(standings.participant(session.id(), first.firstGrant().credential(),
                new LiveStandingsService.Paging(firstPage.nextOffset(), 1, firstPage.version())).entries())
                .containsExactly(finalRelease.entries().get(1));

        standingEvidence.recordRevision(session.id(), wrong, 2, 1);
        standingEvidence.recordRevision(session.id(), wrong, 1, null);
        standingEvidence.recordRevision(session.id(), wrong, 2, 1);
        assertThatThrownBy(() -> standingEvidence.recordRevision(session.id(), wrong, 2, 0))
                .isInstanceOfSatisfying(LiveStandingsException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(LiveStandingsException.Reason.CONFLICT));
        assertThatThrownBy(() -> standings.participant(session.id(), first.firstGrant().credential(),
                new LiveStandingsService.Paging(firstPage.nextOffset(), 1, firstPage.version())))
                .isInstanceOfSatisfying(LiveStandingsException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(LiveStandingsException.Reason.CONFLICT));
        var rebuilt = beans.createBean(LiveStandingsServiceImpl.class)
                .participant(session.id(), first.firstGrant().credential(), FIRST_STANDINGS_PAGE);
        assertThat(rebuilt).isEqualTo(participantStandings(first));
        assertThat(rebuilt.entries().get(0)).satisfies(row -> {
            assertThat(row.pseudonym()).isEqualTo(finalRelease.entries().get(1).pseudonym());
            assertThat(row.points()).isEqualTo(2);
            assertThat(row.tieTimeMicros()).isEqualTo(13_000_000);
        });
        standingEvidence.recordRevision(session.id(), wrong, 3, null);
        assertThat(participantStandings(first).entries()).isEqualTo(finalRelease.entries());
        assertThat(liveScoring.score(wrong).orElseThrow().earnedPoints()).isZero();
        assertThat(count("live_standings_score_revisions")).isEqualTo(3);
        assertThat(count("live_round_scores")).isEqualTo(3);

        authenticateLive(username);
        admission.revoke(quizId, session.id(), first.firstGrant().id());
        assertThatThrownBy(() -> participantStandings(first)).isInstanceOfSatisfying(LiveAdmissionException.class,
                failure -> assertThat(failure.reason()).isEqualTo(LiveAdmissionException.Reason.NOT_FOUND));
        authenticateLive("pub-response-second");
        assertThat(standings.participant(session.id(), first.secondGrant().credential(), FIRST_STANDINGS_PAGE).entries())
                .isEqualTo(finalRelease.entries());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveStandingsFailClosedForUnsupportedOpeningOrClosingFormats(boolean opening) {
        var fixture = standingsFixture(StandingsPolicy.END_OF_SESSION, 1);
        var response = acceptLiveAnswer(fixture, true, true, fixture.open().round().openedAt().plusSeconds(10));
        liveScoring.score(response).orElseThrow();
        var finished = closeStandingsRound(fixture);
        var published = participantStandings(fixture);
        assertThat(published.visibility()).isEqualTo(LiveStandingsService.Visibility.RELEASED);
        assertThat(published.entries().get(0).points()).isOne();

        long affected = opening ? fixture.open().version() : finished.version();
        String versionUpdate = "UPDATE live_round_transitions SET event_version=? WHERE session_id=UUID_TO_BIN(?) AND state_version=?";
        sql.execute("ALTER TABLE live_round_transitions ALTER CHECK ck_live_round_version NOT ENFORCED");
        try {
            assertThat(sql.update(versionUpdate, 2, fixture.session().id().toString(), affected)).isOne();
            assertThatThrownBy(() -> participantStandings(fixture))
                    .isInstanceOfSatisfying(LiveStandingsException.class,
                            failure -> assertThat(failure.reason()).isEqualTo(LiveStandingsException.Reason.UNAVAILABLE));
            authenticateLive(username);
            assertThatThrownBy(() -> standings.host(quizId, fixture.session().id(), FIRST_STANDINGS_PAGE))
                    .isInstanceOfSatisfying(LiveStandingsException.class,
                            failure -> assertThat(failure.reason()).isEqualTo(LiveStandingsException.Reason.UNAVAILABLE));
        } finally {
            assertThat(sql.update(versionUpdate, 1, fixture.session().id().toString(), affected)).isOne();
            sql.execute("ALTER TABLE live_round_transitions ALTER CHECK ck_live_round_version ENFORCED");
        }
        assertThat(participantStandings(fixture)).isEqualTo(published);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveStandingsFailClosedForAnotherMembersUnsupportedFormat(boolean manual) {
        var fixture = standingsFixture(manual ? StandingsPolicy.HOST_RELEASE : StandingsPolicy.END_OF_ROUND, 2);
        UUID session = fixture.session().id();
        var response = acceptLiveAnswer(fixture, true, true, fixture.open().round().openedAt().plusSeconds(10));
        liveScoring.score(response).orElseThrow();
        UUID member = membership.reconnect(session, fixture.firstGrant().credential()).membershipId();
        var closed = closeStandingsRound(fixture);
        if (manual) {
            atLiveTime(closed.round().closedAt().plusSeconds(1),
                    () -> membership.remove(quizId, session, member, membershipCommand()));
        }
        var preview = previewStandings(fixture).page();
        assertThat(preview.entries().get(0).points()).isOne();
        UUID command = UUID.randomUUID();

        sql.execute("""
                ALTER TABLE live_memberships ALTER CHECK ck_live_membership_lifecycle NOT ENFORCED,
                ALTER CHECK ck_live_membership_terminal_round_version NOT ENFORCED
                """);
        String versionUpdate = "UPDATE live_memberships SET membership_version=? WHERE id=UUID_TO_BIN(?)";
        try {
            assertThat(sql.update(versionUpdate, 2, member.toString())).isOne();
            authenticateLive("pub-response-first");
            assertMembershipUnavailable(() -> membership.reconnect(session, fixture.firstGrant().credential()));
            if (manual) {
                authenticateLive(username);
                assertMembershipUnavailable(() -> standings.host(quizId, session, FIRST_STANDINGS_PAGE));
                assertMembershipUnavailable(() -> standings.publish(quizId, session, command, preview.version()));
                assertThat(count("live_standings_publications")).isZero();
            } else {
                authenticateLive("pub-response-second");
                assertMembershipUnavailable(() -> standings.participant(session,
                        fixture.secondGrant().credential(), FIRST_STANDINGS_PAGE));
            }
        } finally {
            assertThat(sql.update(versionUpdate, manual ? 1 : 0, member.toString())).isOne();
            sql.execute("""
                    ALTER TABLE live_memberships ALTER CHECK ck_live_membership_lifecycle ENFORCED,
                    ALTER CHECK ck_live_membership_terminal_round_version ENFORCED
                    """);
        }
        assertThat(previewStandings(fixture).page()).isEqualTo(preview);
        if (manual) {
            assertThat(standings.publish(quizId, session, command, preview.version())).isNotBlank();
            assertThat(count("live_standings_publications")).isOne();
        } else {
            authenticateLive("pub-response-second");
            assertThat(standings.participant(session, fixture.secondGrant().credential(), FIRST_STANDINGS_PAGE)
                    .entries()).isEqualTo(preview.entries());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveStandingsPreserveAcceptedScoreWhenClockStepsBackBeforeClose(boolean removeMember) {
        var fixture = standingsFixture(StandingsPolicy.END_OF_SESSION, 1);
        var sessionId = fixture.session().id();
        var opened = fixture.open().round().openedAt();
        var received = opened.plusSeconds(10);
        var response = acceptLiveAnswer(fixture, true, true, received);
        var stored = liveScoring.score(response).orElseThrow();
        var preview = previewStandings(fixture);
        var original = preview.page().entries().get(0);

        if (removeMember) {
            authenticateLive("pub-response-first");
            UUID memberId = membership.reconnect(sessionId, fixture.firstGrant().credential()).membershipId();
            authenticateLive(username);
            var removal = atLiveTime(opened.plusSeconds(8),
                    () -> membership.remove(quizId, sessionId, memberId, membershipCommand()));
            assertThat(removal.endedAt()).isBefore(received);
        }
        authenticateLive(username);
        var closed = atLiveTime(opened.plusSeconds(9),
                () -> rounds.forceClose(roundCommand(fixture.session(), fixture.open().version()), "Close after clock step"));
        assertThat(closed.phase()).isEqualTo(Phase.FINISHED);
        assertThat(closed.round().closedAt()).isBefore(received);

        authenticateLive("pub-response-second");
        var peerView = standings.participant(sessionId, fixture.secondGrant().credential(), FIRST_STANDINGS_PAGE);
        assertThat(peerView.visibility()).isEqualTo(LiveStandingsService.Visibility.RELEASED);
        assertThat(peerView.entries().get(0)).isEqualTo(original);
        assertThat(peerView.entries().get(0).tieTimeMicros()).isEqualTo(10_000_000);
        assertThat(liveScoring.score(response)).contains(stored);
        if (removeMember) {
            assertThatThrownBy(() -> participantStandings(fixture)).isInstanceOfSatisfying(LiveAdmissionException.class,
                    failure -> assertThat(failure.reason()).isEqualTo(LiveAdmissionException.Reason.NOT_FOUND));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveStandingsKeepOmissionOnTheCorrectSideOfRemovalEvenWhenTimestampsDisagree(boolean removeAfterClose) {
        var first = standingsFixture(StandingsPolicy.END_OF_ROUND, 3);
        var opened = first.open().round().openedAt();
        liveScoring.score(acceptLiveAnswer(first, true, true, opened.plusSeconds(10))).orElseThrow();
        liveScoring.score(acceptLiveAnswer(first, false, true, opened.plusSeconds(8))).orElseThrow();
        closeStandingsRound(first);
        String anna = participantStandings(first).entries().get(1).pseudonym();
        UUID session = first.session().id();
        UUID member = membership.reconnect(session, first.firstGrant().credential()).membershipId();
        var second = openStandingsRound(first);

        LiveRoundProgress closed = null;
        if (removeAfterClose) {
            closed = closeStandingsRound(second);
            authenticateLive("pub-response-second");
            assertThat(standings.participant(session, first.secondGrant().credential(), FIRST_STANDINGS_PAGE).entries())
                    .extracting(LiveStanding::tieTimeMicros).containsExactly(38_000_000L, 40_000_000L);
        }

        authenticateLive(username);
        var command = membershipCommand();
        var recordedTime = second.open().round().openedAt().plusSeconds(removeAfterClose ? 14 : 16);
        var removed = atLiveTime(recordedTime, () -> membership.remove(quizId, session, member, command));
        if (!removeAfterClose) closed = closeStandingsRound(second);
        assertThat(removed.endedAt().isBefore(closed.round().closedAt())).isEqualTo(removeAfterClose);
        long versionAtRemoval = removeAfterClose ? closed.version() : second.open().version();
        assertThat(sql.queryForObject("SELECT terminal_round_version FROM live_memberships WHERE id=UUID_TO_BIN(?)",
                Long.class, member.toString())).isEqualTo(versionAtRemoval);

        authenticateLive("pub-response-second");
        var rows = standings.participant(session, first.secondGrant().credential(), FIRST_STANDINGS_PAGE).entries();
        assertThat(rows).extracting(LiveStanding::points).containsExactly(1, 1);
        assertThat(rows).extracting(LiveStanding::tieTimeMicros).containsExactlyElementsOf(
                removeAfterClose ? List.of(38_000_000L, 40_000_000L) : List.of(10_000_000L, 38_000_000L));
        assertThat(rows.get(removeAfterClose ? 1 : 0).pseudonym()).isEqualTo(anna);
        authenticateLive(username);
        assertThat(membership.remove(quizId, session, member, command)).isEqualTo(removed);
        assertThat(sql.queryForObject("SELECT terminal_round_version FROM live_memberships WHERE id=UUID_TO_BIN(?)",
                Long.class, member.toString())).isEqualTo(versionAtRemoval);
    }

    @Test void liveStandingsReadsATerminalReceiptWrittenBeforeVersionCapture() {
        var first = standingsFixture(StandingsPolicy.END_OF_ROUND, 3);
        var opened = first.open().round().openedAt();
        liveScoring.score(acceptLiveAnswer(first, true, true, opened.plusSeconds(10))).orElseThrow();
        closeStandingsRound(first);
        participantStandings(first);
        UUID session = first.session().id();
        UUID member = membership.reconnect(session, first.firstGrant().credential()).membershipId();
        var second = openStandingsRound(first);
        var closed = closeStandingsRound(second);
        authenticateLive("pub-response-second");
        var before = standings.participant(session, first.secondGrant().credential(), FIRST_STANDINGS_PAGE);
        assertThat(before.entries().get(0).tieTimeMicros()).isEqualTo(40_000_000);
        var command = membershipCommand();
        var endedAt = closed.round().closedAt().plusSeconds(1);

        removeTerminalRoundVersionMigration();
        try {
            // Write the terminal receipt in the old schema before the real additive migration.
            assertThat(sql.update("""
                    UPDATE live_memberships
                    SET membership_version=1, terminal_kind='REMOVED', terminal_command_id=UUID_TO_BIN(?),
                        terminal_actor_id=UUID_TO_BIN(?), terminal_at=?
                    WHERE id=UUID_TO_BIN(?) AND session_id=UUID_TO_BIN(?)
                    """, command.commandId().toString(), ownerId.toString(), LocalDateTime.ofInstant(endedAt, ZoneOffset.UTC),
                    member.toString(), session.toString())).isOne();
        } finally {
            assertThat(flyway.migrate().migrationsExecuted).isEqualTo(9);
        }

        assertThat(sql.queryForObject("SELECT terminal_round_version FROM live_memberships WHERE id=UUID_TO_BIN(?)",
                Long.class, member.toString())).isNull();
        assertThat(standings.participant(session, first.secondGrant().credential(), FIRST_STANDINGS_PAGE)).isEqualTo(before);
        authenticateLive(username);
        assertThat(membership.remove(quizId, session, member, command).endedAt()).isEqualTo(endedAt);
        assertThat(sql.queryForObject("SELECT terminal_round_version FROM live_memberships WHERE id=UUID_TO_BIN(?)",
                Long.class, member.toString())).isNull();
    }

    @Test void liveStandingsMetricsDistinguishPendingReadsFromReleasedPages() {
        var fixture = standingsFixture(StandingsPolicy.END_OF_ROUND, 1);
        var session = fixture.session().id();
        var response = acceptLiveAnswer(fixture, true, true, fixture.open().round().openedAt().plusSeconds(10));
        closeStandingsRound(fixture);
        var registry = new SimpleMeterRegistry();
        try {
            var observed = standingsWithMetrics(registry, transactions);
            authenticateLive("pub-response-first");
            assertThat(observed.participant(session, fixture.firstGrant().credential(), FIRST_STANDINGS_PAGE).visibility())
                    .isEqualTo(LiveStandingsService.Visibility.PENDING);
            liveScoring.score(response).orElseThrow();
            assertThat(observed.participant(session, fixture.firstGrant().credential(), FIRST_STANDINGS_PAGE).visibility())
                    .isEqualTo(LiveStandingsService.Visibility.RELEASED);
            assertThat(registry.get("quizmaker.live.standings").tags("operation", "participant", "outcome", "pending")
                    .counter().count()).isOne();
            assertThat(registry.get("quizmaker.live.standings").tags("operation", "participant", "outcome", "released")
                    .counter().count()).isOne();
        } finally {
            registry.close();
        }
    }

    @Test void liveStandingsMeasuresOldestUnscoredResponseAgainstTheDatabaseClock() {
        var fixture = standingsFixture(StandingsPolicy.END_OF_ROUND, 1, databaseTime().minusSeconds(610));
        var opened = fixture.open().round().openedAt();
        var olderTime = opened.plusSeconds(1);
        var newerTime = opened.plusSeconds(5);
        var older = acceptLiveAnswer(fixture, true, true, olderTime);
        var newer = acceptLiveAnswer(fixture, false, true, newerTime);
        closeStandingsRound(fixture);
        var registry = new SimpleMeterRegistry();
        String metric = "quizmaker.live.standings.scoring.lag.seconds";
        try {
            authenticateLive("pub-response-first");
            var manager = new SafeJpaTransactionManager();
            manager.setEntityManagerFactory(entityManagers);
            manager.afterPropertiesSet();
            var disconnected = standingsWithMetrics(registry, manager);
            var fault = new LiveCommitFault("SELECT COUNT(*) FROM live_round_responses WHERE id=UUID_TO_BIN(?)",
                    older, false, new AtomicBoolean());
            CountingSource.liveCommitFault.set(fault);
            try {
                assertThatThrownBy(() -> disconnected.participant(fixture.session().id(),
                        fixture.firstGrant().credential(), FIRST_STANDINGS_PAGE)).isInstanceOf(LiveStandingsException.class);
            } finally {
                CountingSource.liveCommitFault.remove();
            }
            assertThat(fault.reached()).isTrue();
            assertThat(registry.find(metric).summary()).isNull();

            var service = standingsWithMetrics(registry, transactions);
            var before = databaseTime();
            assertThat(service.participant(fixture.session().id(), fixture.firstGrant().credential(), FIRST_STANDINGS_PAGE)
                    .visibility()).isEqualTo(LiveStandingsService.Visibility.PENDING);
            var after = databaseTime();
            var participantLag = registry.get(metric).tags("operation", "participant", "policy", "end_of_round").summary();
            assertThat(participantLag.count()).isOne();
            assertThat(participantLag.totalAmount()).isBetween(
                    Duration.between(olderTime, before).toNanos() / 1_000_000_000.0,
                    Duration.between(olderTime, after).toNanos() / 1_000_000_000.0);

            liveScoring.score(older).orElseThrow();
            authenticateLive(username);
            before = databaseTime();
            assertThat(service.host(quizId, fixture.session().id(), FIRST_STANDINGS_PAGE).scoringPending()).isTrue();
            after = databaseTime();
            var hostLag = registry.get(metric).tags("operation", "host", "policy", "end_of_round").summary();
            assertThat(hostLag.count()).isOne();
            assertThat(hostLag.totalAmount()).isBetween(
                    Duration.between(newerTime, before).toNanos() / 1_000_000_000.0,
                    Duration.between(newerTime, after).toNanos() / 1_000_000_000.0);

            liveScoring.score(newer).orElseThrow();
            authenticateLive("pub-response-first");
            assertThat(service.participant(fixture.session().id(), fixture.firstGrant().credential(), FIRST_STANDINGS_PAGE)
                    .visibility()).isEqualTo(LiveStandingsService.Visibility.RELEASED);
            assertThat(participantLag.count()).isOne();
        } finally {
            registry.close();
        }
    }

    @Test void liveStandingsDoesNotReportNegativeLagOrSampleWaitingForReleaseAlone() {
        var fixture = standingsFixture(StandingsPolicy.END_OF_SESSION, 1, databaseTime().plusSeconds(120));
        var registry = new SimpleMeterRegistry();
        String metric = "quizmaker.live.standings.scoring.lag.seconds";
        try {
            var service = standingsWithMetrics(registry, transactions);
            authenticateLive("pub-response-first");
            assertThat(service.participant(fixture.session().id(), fixture.firstGrant().credential(), FIRST_STANDINGS_PAGE)
                    .visibility()).isEqualTo(LiveStandingsService.Visibility.PENDING);
            assertThat(registry.find(metric).summary()).isNull();

            var observedReceipt = fixture.open().round().openedAt().plusSeconds(10);
            acceptLiveAnswer(fixture, true, true, observedReceipt);
            assertThat(databaseTime()).isBefore(observedReceipt);
            authenticateLive(username);
            assertThat(service.host(quizId, fixture.session().id(), FIRST_STANDINGS_PAGE).scoringPending()).isTrue();
            var lag = registry.get(metric).tags("operation", "host", "policy", "end_of_session", "format", "1").summary();
            assertThat(lag.count()).isOne();
            assertThat(lag.totalAmount()).isZero();
        } finally {
            registry.close();
        }
    }

    @Test void liveStandingsUseCompletionAndPseudonymForEqualPointsAndTime() {
        var first = standingsFixture(StandingsPolicy.END_OF_ROUND, 3);
        var firstReceipt = first.open().round().openedAt().plusSeconds(10);
        liveScoring.score(acceptLiveAnswer(first, true, true, firstReceipt)).orElseThrow();
        String firstName = previewStandings(first).page().entries().get(0).pseudonym();
        liveScoring.score(acceptLiveAnswer(first, false, true, firstReceipt)).orElseThrow();
        closeStandingsRound(first);

        var tied = participantStandings(first).entries();
        assertThat(tied).extracting(LiveStanding::points).containsExactly(1, 1);
        assertThat(tied).extracting(LiveStanding::tieTimeMicros).containsExactly(10_000_000L, 10_000_000L);
        assertThat(tied).extracting(LiveStanding::pseudonym).isSorted();
        String lower = tied.get(0).pseudonym();
        String higher = tied.get(1).pseudonym();
        assertThat(higher).isNotEqualTo(lower);
        boolean higherIsFirst = higher.equals(firstName);

        var second = openStandingsRound(first);
        var secondOpen = second.open().round().openedAt();
        liveScoring.score(acceptLiveAnswer(second, higherIsFirst, true, secondOpen.plusSeconds(10))).orElseThrow();
        liveScoring.score(acceptLiveAnswer(second, !higherIsFirst, false, secondOpen.plusSeconds(1))).orElseThrow();
        closeStandingsRound(second);

        var third = openStandingsRound(second);
        var thirdOpen = third.open().round().openedAt();
        liveScoring.score(acceptLiveAnswer(third, higherIsFirst, false, thirdOpen.plusSeconds(1))).orElseThrow();
        liveScoring.score(acceptLiveAnswer(third, !higherIsFirst, true, thirdOpen.plusSeconds(10))).orElseThrow();
        closeStandingsRound(third);

        var completed = participantStandings(first).entries();
        assertThat(completed).extracting(LiveStanding::points).containsExactly(2, 2);
        assertThat(completed).extracting(LiveStanding::tieTimeMicros).containsExactly(50_000_000L, 50_000_000L);
        assertThat(completed).extracting(LiveStanding::pseudonym).containsExactly(higher, lower);
    }

    private LiveStandingsService.HostPage previewStandings(LiveAnswerFixture fixture) {
        authenticateLive(username);
        return standings.host(quizId, fixture.session().id(), FIRST_STANDINGS_PAGE);
    }

    private LiveAnswerFixture openStandingsRound(LiveAnswerFixture previous) {
        authenticateLive(username);
        var current = rounds.read(quizId, previous.session().id());
        var opened = rounds.openNext(roundCommand(previous.session(), current.version()));
        return new LiveAnswerFixture(previous.session(), opened, previous.firstGrant(), previous.secondGrant(),
                previous.firstQuestion());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = StandingsPolicy.class, names = {"CONTINUOUS", "END_OF_SESSION", "NEVER"})
    void liveStandingsRespectSavedVisibilityPolicy(StandingsPolicy policy) {
        var fixture = standingsFixture(policy, 1);
        var accepted = acceptLiveAnswer(fixture, true, true, fixture.open().round().openedAt().plusSeconds(10));
        liveScoring.score(accepted).orElseThrow();
        var open = participantStandings(fixture);
        authenticateLive(username);
        var preview = standings.host(quizId, fixture.session().id(), FIRST_STANDINGS_PAGE);
        assertThat(preview.policy()).isEqualTo(policy);
        assertThat(preview.page().entries()).hasSize(policy == StandingsPolicy.NEVER ? 0 : 2);
        assertThat(open.entries()).hasSize(policy == StandingsPolicy.CONTINUOUS ? 2 : 0);
        closeStandingsRound(fixture);
        var finished = participantStandings(fixture);
        assertThat(finished.entries()).hasSize(policy == StandingsPolicy.NEVER ? 0 : 2);
        authenticateLive("pub-response-second");
        var otherwiseAuthorized = user("pub-other-author", true);
        assertThat(otherwiseAuthorized).isNotEqualTo(ownerId);
        authenticateLive("pub-other-author");
        assertThatThrownBy(() -> standings.host(quizId, fixture.session().id(), FIRST_STANDINGS_PAGE))
                .isInstanceOfSatisfying(LiveStandingsException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(LiveStandingsException.Reason.NOT_FOUND));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveStandingsManualReleaseRecoversUnknownCommitAndPinsTheApprovedView(boolean committed) {
        var fixture = standingsFixture(StandingsPolicy.HOST_RELEASE, 1);
        var session = fixture.session().id();
        var response = acceptLiveAnswer(fixture, true, true, fixture.open().round().openedAt().plusSeconds(10));
        liveScoring.score(response).orElseThrow();
        assertThat(participantStandings(fixture).version()).isNull();
        authenticateLive(username);
        String preview = standings.host(quizId, session, FIRST_STANDINGS_PAGE).page().version();
        UUID command = UUID.randomUUID();
        var manager = new SafeJpaTransactionManager();
        manager.setEntityManagerFactory(entityManagers);
        manager.afterPropertiesSet();
        var registry = new SimpleMeterRegistry();
        try {
            var service = standingsWithMetrics(registry, manager);
            var fault = new LiveCommitFault("SELECT COUNT(*) FROM live_standings_publications WHERE command_id=UUID_TO_BIN(?)",
                    command, committed, new AtomicBoolean());
            CountingSource.liveCommitFault.set(fault);
            try {
                assertThatThrownBy(() -> service.publish(quizId, session, command, preview))
                        .isInstanceOfSatisfying(LiveStandingsException.class,
                                failure -> assertThat(failure.reason()).isEqualTo(LiveStandingsException.Reason.UNAVAILABLE));
            } finally {
                CountingSource.liveCommitFault.remove();
            }
            assertThat(fault.reached()).isTrue();
            assertThat(count("live_standings_publications")).isEqualTo(committed ? 1 : 0);
            assertThat(registry.get("quizmaker.live.standings").tags("operation", "publish", "outcome", "unavailable")
                    .counter().count()).isOne();
            assertThat(registry.find("quizmaker.live.standings").tags("operation", "publish", "outcome", "published")
                    .counter()).isNull();
            var restarted = standingsWithMetrics(registry, transactions);
            String publication = restarted.publish(quizId, session, command, preview);
            var released = participantStandings(fixture);
            assertThat(released.version()).isEqualTo(publication);
            assertThat(released.entries().get(0).points()).isOne();
            standingEvidence.recordRevision(session, response, 1, 0);
            assertThat(participantStandings(fixture)).isEqualTo(released);
            authenticateLive(username);
            assertThat(restarted.publish(quizId, session, command, preview)).isEqualTo(publication);
            assertThatThrownBy(() -> restarted.publish(quizId, session, UUID.randomUUID(), preview))
                    .isInstanceOf(LiveStandingsException.class);
            assertThat(count("live_standings_publications")).isOne();
            assertThat(registry.get("quizmaker.live.standings").tags("operation", "publish", "outcome", "replayed")
                    .counter().count()).isEqualTo(committed ? 2 : 1);
            var published = registry.find("quizmaker.live.standings").tags("operation", "publish", "outcome", "published")
                    .counter();
            if (committed) assertThat(published).isNull();
            else assertThat(published.count()).isOne();
        } finally {
            registry.close();
        }
    }

    private LiveStandingsService standingsWithMetrics(MeterRegistry registry, PlatformTransactionManager manager) {
        return new LiveStandingsServiceImpl(beans.getBean(uk.gegc.quizmaker.features.live.application.LiveMembershipAuthority.class),
                liveContent, beans.getBean(uk.gegc.quizmaker.features.live.domain.repository.LiveSessionRepository.class),
                beans.getBean(LiveStandingsRepository.class), manager, registry);
    }

    @Test void liveStandingsSerializesOnePublicationWhileAnotherSessionOnTheSameQuizCommits() throws Exception {
        var first = standingsFixture(StandingsPolicy.HOST_RELEASE, 1);
        var peer = liveAnswerSession(first.session().revisionId(), first.firstQuestion(), databaseTime().plusSeconds(300),
                StandingsPolicy.HOST_RELEASE);
        UUID firstId = first.session().id();
        UUID peerId = peer.session().id();
        UUID firstCommand = UUID.randomUUID();
        authenticateLive(username);
        String firstPreview = standings.host(quizId, firstId, FIRST_STANDINGS_PAGE).page().version();
        String peerPreview = standings.host(quizId, peerId, FIRST_STANDINGS_PAGE).page().version();
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var backing = beans.getBean(LiveStandingsRepository.class);
        var paused = (LiveStandingsRepository) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{LiveStandingsRepository.class}, (proxy, method, args) -> {
                    final Object result;
                    try {
                        result = method.invoke(backing, args);
                    } catch (java.lang.reflect.InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                    if (method.getName().equals("publish")) {
                        reached.countDown();
                        awaitLiveMembershipTestGate(release, 20);
                    }
                    return result;
                });
        var holdingService = new LiveStandingsServiceImpl(
                beans.getBean(uk.gegc.quizmaker.features.live.application.LiveMembershipAuthority.class), liveContent,
                beans.getBean(uk.gegc.quizmaker.features.live.domain.repository.LiveSessionRepository.class),
                paused, transactions, metrics);
        try (var workers = new TestWorkers()) {
            var holding = workers.executor.submit(() -> {
                authenticateLive(username);
                return holdingService.publish(quizId, firstId, firstCommand, firstPreview);
            });
            try {
                assertThat(reached.await(10, TimeUnit.SECONDS)).isTrue();
                var replay = workers.executor.submit(() -> {
                    authenticateLive(username);
                    return standings.publish(quizId, firstId, firstCommand, firstPreview);
                });
                awaitLiveSessionRowWait("X", "X");
                assertThat(standings.publish(quizId, peerId, UUID.randomUUID(), peerPreview)).isNotBlank();
                assertThat(count("live_standings_publications")).isOne();
                assertThat(backing.latestPublication(peerId)).isPresent();
                assertThat(backing.latestPublication(firstId)).isEmpty();
                release.countDown();
                assertThat(replay.get(10, TimeUnit.SECONDS)).isEqualTo(holding.get(10, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
        }
        assertThat(count("live_standings_publications")).isEqualTo(2);
    }

    @Test void liveStandingsReadsCommittedSessionFactsWithoutLoadingTheQuestionBank() {
        var small = liveAnswerFixture(1);
        var large = liveAnswerFixture(22, small.firstQuestion());
        for (var fixture : List.of(small, large)) {
            liveScoring.score(acceptLiveAnswer(fixture, true, true, fixture.open().round().openedAt())).orElseThrow();
            liveScoring.score(acceptLiveAnswer(fixture, false, false, fixture.open().round().openedAt())).orElseThrow();
        }
        int smallCalls = measure(() -> assertThat(participantStandings(small).entries()).hasSize(2));
        var reads = new ArrayList<String>();
        CountingSource.scoringReads.set(reads);
        try {
            assertThat(measure(() -> assertThat(participantStandings(large).entries()).hasSize(2)))
                    .isPositive().isEqualTo(smallCalls);
        } finally {
            CountingSource.scoringReads.remove();
        }
        assertThat(CountingSource.selectedQuestions.get()).isZero();
        assertThat(reads).hasSize(1);
        var responseSql = reads.get(0);
        assertThat(sql.queryForList(responseSql, small.session().id().toString())).hasSize(2);
        assertThat(sql.queryForList(responseSql, large.session().id().toString())).hasSize(2);
        assertThat(sql.queryForObject("EXPLAIN FORMAT=JSON " + responseSql, String.class, large.session().id().toString()))
                .contains("uq_live_response_round", "eq_ref");
    }

    private LiveAnswerFixture standingsFixture(StandingsPolicy policy, int items) {
        return standingsFixture(policy, items, null);
    }

    private LiveAnswerFixture standingsFixture(StandingsPolicy policy, int items, Instant openingTime) {
        authenticate(username);
        UUID[] questions = new UUID[items];
        for (int index = 0; index < items; index++) questions[index] = question(QuestionType.TRUE_FALSE, null);
        UUID revision = service.publish(command(0, questions)).publication().revision().id();
        user("pub-response-first", false);
        user("pub-response-second", false);
        var expiry = databaseTime().plusSeconds(300);
        return openingTime == null ? liveAnswerSession(revision, questions[0], expiry, policy)
                : atLiveTime(openingTime, () -> liveAnswerSession(revision, questions[0], expiry, policy));
    }

    private LiveStandingsService.Page participantStandings(LiveAnswerFixture fixture) {
        authenticateLive("pub-response-first");
        return standings.participant(fixture.session().id(), fixture.firstGrant().credential(), FIRST_STANDINGS_PAGE);
    }

    private LiveRoundProgress closeStandingsRound(LiveAnswerFixture fixture) {
        authenticateLive(username);
        return atLiveTime(fixture.open().round().openedAt().plusSeconds(15),
                () -> rounds.forceClose(roundCommand(fixture.session(), fixture.open().version()), "Close standings fixture"));
    }

    @Test void liveIndividualConformanceRecoversAnswersAndStandingsAcrossTransportRestart() throws Exception {
        var session = individualConformanceSession(3, 2, databaseTime().minusSeconds(40));
        var boris = invite(session, "pub-conformance-boris");
        var vera = invite(session, "pub-conformance-vera");
        var late = invite(session, "pub-conformance-late");
        var originalTransport = newLiveSse();
        var original = liveConformanceMvc(originalTransport);
        String path = LiveAdmissionController.PREFIX + "/" + session.id();
        String borisJoin = json.writeValueAsString(new LiveAdmissionController.LiveJoinRequest(UUID.randomUUID()));
        Instant firstAt = databaseTime().minusSeconds(14);
        var joined = atLiveTime(firstAt.minusSeconds(1), () -> liveConformanceRequest(original, "pub-conformance-boris",
                liveConformancePost(path + "/join", boris, borisJoin), 200));
        var veraJoin = liveConformanceJoin(path, vera);
        atLiveTime(firstAt.minusSeconds(1), () -> liveConformanceRequest(original, "pub-conformance-vera", veraJoin, 200));
        var connection = openSse(original, get(LiveEventStreamController.PARTICIPANT, session.id())
                .header("Authorization", "Bearer pub-conformance-boris")
                .header("X-Live-Join-Grant", boris.credential()));
        var stream = connection.getResponse();

        var first = openFirstConformanceRound(session, firstAt);
        assertThat(outboxDelivery(originalTransport).deliverBatch(1)).isOne();
        var firstEvents = outboxEventIds(session.id());
        assertThat(liveStreamEvents(stream)).singleElement().satisfies(event -> {
            assertThat(event.path("eventId").asText()).isEqualTo(firstEvents.get(0));
            assertThat(event.path("sequence").asLong()).isEqualTo(first.version());
        });
        String firstQuestion = path + "/rounds/" + first.version() + "/items/" + first.round().itemId();
        var presentation = atLiveConnectionTime(firstAt.plusSeconds(1), () -> liveConformanceRequest(original,
                "pub-conformance-boris", get(firstQuestion).header("X-Live-Join-Grant", boris.credential()), 200));
        assertThat(presentation.path("content")).isEqualTo(json.createObjectNode().put("kind", "TRUE_FALSE"));
        UUID futureItem = revisionItemIds(session.revisionId()).get(1);
        liveConformanceRequest(original, "pub-conformance-boris",
                get(path + "/rounds/4/items/" + futureItem).header("X-Live-Join-Grant", boris.credential()), 404);
        var before = liveConformanceSnapshot(original, path, boris, "pub-conformance-boris");
        assertThat(before.at("/snapshot/round/openItemId").asText()).isEqualTo(first.round().itemId().toString());
        assertThat(before.at("/snapshot/round/answered").asBoolean()).isFalse();
        String cursor = before.at("/cursor/token").asText();
        assertThat(cursor).isNotBlank();
        connection.getRequest().getAsyncContext().complete();

        var lateJoin = liveConformanceJoin(path, late);
        atLiveTime(firstAt.plusSeconds(1), () -> liveConformanceRequest(original, "pub-conformance-late", lateJoin, 200));
        String borisPseudonym = liveConformancePseudonym(original, path, boris, "pub-conformance-boris");
        String veraPseudonym = liveConformancePseudonym(original, path, vera, "pub-conformance-vera");
        String latePseudonym = liveConformancePseudonym(original, path, late, "pub-conformance-late");
        assertThat(List.of(borisPseudonym, veraPseudonym, latePseudonym)).doesNotHaveDuplicates();
        var missed = liveConformanceSnapshot(original, path, late, "pub-conformance-late");
        assertThat(missed.path("snapshot").has("round")).isFalse();
        liveConformanceRequest(original, "pub-conformance-late",
                get(firstQuestion).header("X-Live-Join-Grant", late.credential()), 404);

        liveConformanceAnswer(original, path, vera, "pub-conformance-vera", firstAt.plusSeconds(1),
                json.writeValueAsString(liveAnswer(first, false)), 200);
        authenticateLive(username);
        var closeCommand = roundCommand(session, first.version());
        rejectRound(() -> atLiveTime(firstAt.plusSeconds(2), () -> rounds.closeEarly(closeCommand)),
                LiveRoundException.Reason.ANSWERS_PENDING);
        assertThat(roundFacts.receipt(session.id(), closeCommand.commandId())).isEmpty();

        String firstAnswer = json.writeValueAsString(liveAnswer(first, true));
        JsonNode receipt = liveConformanceAnswer(original, path, boris, "pub-conformance-boris",
                firstAt.plusSeconds(10), firstAnswer, 200);
        UUID responseId = UUID.fromString(receipt.path("responseId").asText());
        assertThat(scoringRowCount("live_scoring_work", "response_id", responseId)).isOne();
        assertThat(count("live_round_scores")).isZero();
        // The adapter is gone while the real writers commit the next transitions. No dispatcher runs here.
        authenticateLive(username);
        var closed = atLiveTime(firstAt.plusSeconds(12), () -> rounds.closeEarly(closeCommand));
        var second = atLiveTime(firstAt.plusSeconds(13), () -> rounds.openNext(roundCommand(session, closed.version())));
        var pendingEventIds = outboxEventIds(session.id()).subList(1, 3);
        assertThat(deliveredOutboxVersion(session.id())).isEqualTo(first.version());
        assertThat(liveOutbox.backlog().pendingStreams()).isOne();
        assertThat(liveOutbox.backlog().quarantinePresent()).isFalse();
        assertThat(liveStreamEvents(stream)).hasSize(1);

        var restartedTransport = newLiveSse();
        var restarted = liveConformanceMvc(restartedTransport);
        var reconnect = liveConformanceRequest(restarted, "pub-conformance-boris",
                liveConformancePost(path + "/reconnect", boris, null), 200);
        assertThat(reconnect.path("membershipId")).isEqualTo(joined.path("membershipId"));
        assertThat(liveConformanceRequest(restarted, "pub-conformance-boris",
                liveConformancePost(path + "/join", boris, borisJoin), 200)).isEqualTo(joined);
        var replay = liveConformanceResume(restarted, path, boris, cursor);
        assertThat(replay.path("mode").asText()).isEqualTo("REPLAY");
        assertThat(replay.path("events")).extracting(event -> event.path("eventId").asText())
                .containsExactlyElementsOf(pendingEventIds);
        assertThat(replay.at("/snapshot/round/openItemId").asText()).isEqualTo(second.round().itemId().toString());
        assertThat(replay.at("/snapshot/round/answered").asBoolean()).isFalse();
        String secondQuestion = path + "/rounds/" + second.version() + "/items/" + second.round().itemId();
        atLiveConnectionTime(second.round().openedAt().plusSeconds(1), () -> liveConformanceRequest(restarted,
                "pub-conformance-late", get(secondQuestion).header("X-Live-Join-Grant", late.credential()), 200));
        var restoredConnection = openSse(restarted, get(LiveEventStreamController.PARTICIPANT, session.id())
                .header("Authorization", "Bearer pub-conformance-boris")
                .header("X-Live-Join-Grant", boris.credential()));
        var restoredStream = restoredConnection.getResponse();
        assertThat(liveStreamEvents(restoredStream)).isEmpty();
        try {
            var restoredDispatcher = outboxDelivery(restartedTransport);
            assertThat(restoredDispatcher.deliverBatch(2)).isEqualTo(2);
            assertThat(restoredDispatcher.deliverBatch(2)).isZero();
            assertThat(liveStreamEvents(restoredStream)).extracting(frame ->
                            tuple(frame.path("eventId").asText(), frame.path("sequence").asLong()))
                    .containsExactly(tuple(pendingEventIds.get(0), closed.version()),
                            tuple(pendingEventIds.get(1), second.version()));
        } finally {
            restoredConnection.getRequest().getAsyncContext().complete();
        }
        assertThat(deliveredOutboxVersion(session.id())).isEqualTo(second.version());
        assertThat(liveOutbox.backlog().pendingStreams()).isZero();

        assertThat(liveConformanceRequest(restarted, "pub-conformance-boris",
                liveConformancePost(path + "/responses", boris, firstAnswer), 200)).isEqualTo(receipt);
        var conflictingAnswer = json.readTree(firstAnswer);
        ((com.fasterxml.jackson.databind.node.ObjectNode) conflictingAnswer.path("response")).put("answer", false);
        assertThat(liveConformanceRequest(restarted, "pub-conformance-boris",
                liveConformancePost(path + "/responses", boris, json.writeValueAsString(conflictingAnswer)), 409)
                .path("code").asText()).isEqualTo("COMMAND_CONFLICT");

        Instant secondAt = second.round().openedAt();
        pollRestartedConformanceScorer(secondAt);
        assertThat(count("live_round_scores")).isEqualTo(2);
        var recordedScore = beans.getBean(LiveRoundScoreRepository.class).find(responseId).orElseThrow();
        Instant now = databaseTime();
        setRetainedEventTime(outboxEventIds(session.id()).get(1), now.minus(90, ChronoUnit.DAYS));
        var recorded = new SimpleMeterRegistry();
        try {
            assertThat(atLiveConnectionTime(now, () -> retentionWorker(recorded).poll(4))).isOne();
            assertThat(retentionSamples(recorded, "expired")).isOne();
        } finally {
            recorded.close();
        }
        var recovered = liveConformanceResume(restarted, path, boris, cursor);
        assertThat(recovered.path("mode").asText()).isEqualTo("SNAPSHOT");
        assertThat(recovered.path("events")).isEmpty();
        assertThat(recovered.path("snapshot")).isEqualTo(replay.path("snapshot"));
        assertThat(scoringRowCount("live_round_responses", "id", responseId)).isOne();
        assertThat(beans.getBean(LiveRoundScoreRepository.class).find(responseId)).contains(recordedScore);

        liveConformanceAnswer(restarted, path, boris, "pub-conformance-boris", secondAt.plusSeconds(1),
                json.writeValueAsString(liveAnswer(second, false)), 200);
        liveConformanceAnswer(restarted, path, vera, "pub-conformance-vera", secondAt.plusSeconds(20),
                json.writeValueAsString(liveAnswer(second, true)), 200);
        var lag = metrics.find("quizmaker.live.standings.scoring.lag.seconds")
                .tags("operation", "participant", "policy", "end_of_session", "format", "1");
        var oldSamples = lag.summary() == null ? 0L : lag.summary().count();
        var pending = liveConformanceStandings(restarted, path, boris);
        assertThat(pending.path("visibility").asText()).isEqualTo("PENDING");
        assertThat(pending.has("entries")).isFalse();
        assertThat(pending.has("version")).isFalse();
        assertThat(lag.summary()).isNotNull();
        assertThat(lag.summary().count()).isEqualTo(oldSamples + 1);
        authenticateLive(username);
        var finished = atLiveTime(secondAt.plusSeconds(21), () -> restartedRounds().forceClose(
                roundCommand(session, second.version()), "Finish the conformance game"));
        assertThat(finished.phase()).isEqualTo(Phase.FINISHED);
        assertThat(liveConformanceStandings(restarted, path, boris).path("visibility").asText()).isEqualTo("PENDING");

        pollRestartedConformanceScorer(secondAt.plusSeconds(22));
        assertThat(count("live_round_scores")).isEqualTo(4);
        assertThat(count("live_scoring_work")).isZero();
        var released = liveConformanceStandings(restarted, path, boris);
        assertThat(released.path("visibility").asText()).isEqualTo("RELEASED");
        assertThat(released.path("entries")).extracting(entry -> tuple(entry.path("rank").asInt(),
                        entry.path("pseudonym").asText(), entry.path("points").asInt(), entry.path("tieTimeMicros").asLong()))
                .containsExactly(tuple(1, borisPseudonym, 1, 40_000_000L), tuple(2, veraPseudonym, 1, 50_000_000L),
                        tuple(3, latePseudonym, 0, 30_000_000L));

        assertThat(atLiveConnectionTime(databaseTime().plusSeconds(60),
                () -> outboxDelivery(restartedTransport).deliverBatch(1))).isOne();
        assertThat(deliveredOutboxVersion(session.id())).isEqualTo(finished.version());
        assertThat(liveConformanceStandings(restarted, path, boris)).isEqualTo(released);
        assertThat(scoringRowCount("live_round_responses", "id", responseId)).isOne();
        assertThat(scoringRowCount("live_round_scores", "response_id", responseId)).isOne();
        assertThat(count("live_round_transitions")).isEqualTo(4);
        assertThat(count("live_memberships")).isEqualTo(3);
        assertNoNonIndividualConformanceWrites();
    }

    @Test void liveIndividualConformancePreservesCapacityResponsesAndDeadlineUnderRaces() throws Exception {
        var session = individualConformanceSession(3, 1, databaseTime().minusSeconds(10));
        var boris = invite(session, "pub-conformance-boris");
        var vera = invite(session, "pub-conformance-vera");
        String firstLate = "pub-conformance-first-late";
        String secondLate = "pub-conformance-second-late";
        var firstLateGrant = invite(session, firstLate);
        var secondLateGrant = invite(session, secondLate);
        var mvc = liveConformanceMvc(newLiveSse());
        String path = LiveAdmissionController.PREFIX + "/" + session.id();
        liveConformanceRequest(mvc, "pub-conformance-boris", liveConformanceJoin(path, boris), 200);
        var veraJoin = liveConformanceRequest(mvc, "pub-conformance-vera", liveConformanceJoin(path, vera), 200);
        var opened = openFirstConformanceRound(session, databaseTime());

        UUID firstJoin = UUID.randomUUID(), secondJoin = UUID.randomUUID();
        try (var workers = new TestWorkers()) {
            faults.admissionContenders = new CyclicBarrier(2);
            var first = workers.executor.submit(() -> attemptJoin(firstLate, session, firstJoin, firstLateGrant));
            var second = workers.executor.submit(() -> attemptJoin(secondLate, session, secondJoin, secondLateGrant));
            Object firstOutcome = first.get(15, TimeUnit.SECONDS);
            Object secondOutcome = second.get(15, TimeUnit.SECONDS);
            faults.admissionContenders = null;
            assertThat(List.of(firstOutcome, secondOutcome)).contains(LiveAdmissionException.Reason.FULL)
                    .filteredOn(LiveAdmissionService.Membership.class::isInstance).hasSize(1);
            boolean firstWon = firstOutcome instanceof LiveAdmissionService.Membership;
            var winner = (LiveAdmissionService.Membership) (firstWon ? firstOutcome : secondOutcome);
            var winnerGrant = firstWon ? firstLateGrant : secondLateGrant;
            var reconnect = liveConformanceRequest(mvc, firstWon ? firstLate : secondLate,
                    liveConformancePost(path + "/reconnect", winnerGrant, null), 200);
            assertThat(reconnect.path("membershipId").asText()).isEqualTo(winner.id().toString());
            assertThat(admittedRoundVersion(winner.id())).isEqualTo(opened.version());
            var loserGrant = firstWon ? secondLateGrant : firstLateGrant;
            var loserCommand = new LiveAdmissionController.LiveJoinRequest(firstWon ? secondJoin : firstJoin);
            var denied = liveConformanceRequest(mvc, firstWon ? secondLate : firstLate,
                    liveConformancePost(path + "/join", loserGrant, json.writeValueAsString(loserCommand)), 409);
            assertThat(denied.path("code").asText()).isEqualTo("FULL");
        } finally {
            faults.admissionContenders = null;
        }
        assertThat(count("live_memberships")).isEqualTo(3);

        Instant at = opened.round().openedAt().plusSeconds(10);
        String body = json.writeValueAsString(liveAnswer(opened, true));
        JsonNode accepted = concurrentConformanceAnswer(mvc, path, boris, at, body);
        UUID responseId = UUID.fromString(accepted.path("responseId").asText());
        assertThat(liveResponseIds(session.id())).containsExactly(responseId);
        assertThat(scoringRowCount("live_scoring_work", "response_id", responseId)).isOne();
        Instant due = opened.round().deadline();
        authenticateLive("pub-conformance-vera");
        rejectLiveResponse(() -> atLiveTime(due,
                () -> liveResponses.submit(session.id(), liveAnswer(opened, true), vera.credential())),
                LiveResponseException.Reason.WINDOW_CLOSED);
        assertThat(liveResponseIds(session.id())).containsExactly(responseId);

        UUID veraMembership = UUID.fromString(veraJoin.path("membershipId").asText());
        var removal = new LiveMembershipController.LiveRemoveRequest(quizId, UUID.randomUUID(), 0);
        String removalPath = path + "/memberships/" + veraMembership + "/remove";
        String removalBody = json.writeValueAsString(removal);
        var heldRemoval = new Gate();
        try (var workers = new TestWorkers()) {
            var removing = workers.executor.submit(() -> rc().execute(status -> holdLiveCommit(
                    liveConformanceRequest(mvc, username, post(removalPath).contentType(MediaType.APPLICATION_JSON)
                            .content(removalBody), 200), true, heldRemoval)));
            try {
                awaitLiveMembershipTestGate(heldRemoval.entered, 12);
                var reconnecting = workers.executor.submit(() -> liveConformanceRequest(mvc, "pub-conformance-vera",
                        liveConformancePost(path + "/reconnect", vera, null), 404));
                awaitLiveSessionRowWait("S", "X");
                assertThat(endedMemberships()).isZero();
                heldRemoval.release.countDown();
                assertThat(removing.get(15, TimeUnit.SECONDS).path("state").asText()).isEqualTo("REMOVED");
                assertThat(reconnecting.get(15, TimeUnit.SECONDS).has("membershipId")).isFalse();
            } finally {
                heldRemoval.release.countDown();
            }
        }
        assertThat(endedMemberships()).isOne();
        liveConformanceRequest(mvc, "pub-conformance-vera", liveConformancePost(path + "/responses", vera, body), 404);

        var hostClose = roundCommand(session, opened.version());
        UUID recoveryCommand = UUID.randomUUID();
        try (var workers = new TestWorkers()) {
            faults.roundLockContenders = new CyclicBarrier(2);
            var host = workers.executor.submit(() -> {
                authenticateLive(username);
                try { return roundOutcome(() -> atLiveTime(due, () -> rounds.closeDue(hostClose))); }
                finally { SecurityContextHolder.clearContext(); }
            });
            var worker = workers.executor.submit(() -> roundOutcome(() -> atLiveTime(due,
                    () -> expiry.closeDue(session.id(), recoveryCommand, opened.version()))));
            var outcomes = List.of(host.get(15, TimeUnit.SECONDS), worker.get(15, TimeUnit.SECONDS));
            faults.roundLockContenders = null;
            authenticateLive(username);
            var closed = restartedRounds().read(quizId, session.id());
            assertThat(outcomes).containsExactlyInAnyOrder(closed, LiveRoundException.Reason.CONFLICT);
            assertThat(closed.phase()).isEqualTo(Phase.FINISHED);
            assertThat(closed.round().closedAt()).isEqualTo(due);
        } finally {
            faults.roundLockContenders = null;
        }
        assertThat(count("live_round_transitions")).isEqualTo(2);
        assertThat(outboxEventIds(session.id())).hasSize(2);
        assertThat(liveConformanceStandings(mvc, path, boris).path("visibility").asText()).isEqualTo("PENDING");
        pollRestartedConformanceScorer(due.plusSeconds(1));
        assertThat(scoringRowCount("live_round_scores", "response_id", responseId)).isOne();
        assertThat(liveConformanceStandings(mvc, path, boris).path("entries").get(0).path("points").asInt()).isOne();
        assertThat(liveConformanceRequest(mvc, "pub-conformance-boris",
                liveConformancePost(path + "/responses", boris, body), 200)).isEqualTo(accepted);
        assertThat(liveResponseIds(session.id())).containsExactly(responseId);
        assertThat(count("live_round_scores")).isOne();
        assertThat(count("live_scoring_work")).isZero();
        assertNoNonIndividualConformanceWrites();
    }

    private JsonNode concurrentConformanceAnswer(MockMvc mvc, String path, LiveAdmissionService.IssuedGrant grant,
                                                 Instant at, String body) throws Exception {
        var heldAnswer = new Gate();
        try (var workers = new TestWorkers()) {
            var first = workers.executor.submit(() -> atLiveTime(at, () -> holdLiveCommit(
                    liveConformanceRequest(mvc, "pub-conformance-boris",
                            liveConformancePost(path + "/responses", grant, body), 200), true, heldAnswer)));
            try {
                awaitLiveMembershipTestGate(heldAnswer.entered, 12);
                var retry = workers.executor.submit(() -> liveConformanceAnswer(mvc, path, grant,
                        "pub-conformance-boris", at, body, 200));
                awaitLiveSessionRowWait("X", "X", "live_memberships");
                assertThat(count("live_round_responses")).isZero();
                heldAnswer.release.countDown();
                var accepted = first.get(15, TimeUnit.SECONDS);
                assertThat(retry.get(15, TimeUnit.SECONDS)).isEqualTo(accepted);
                return accepted;
            } finally {
                heldAnswer.release.countDown();
            }
        }
    }

    private void pollRestartedConformanceScorer(Instant at) {
        var scorer = beans.createBean(LiveRoundScoringServiceImpl.class);
        var scheduler = new LiveScoringScheduler(new LiveScoringWorkImpl(scoringQueue, scorer, transactions));
        atLiveConnectionTime(at, () -> {
            scheduler.poll();
            return null;
        });
    }

    private LiveSession individualConformanceSession(int capacity, int items, Instant createdAt) {
        UUID[] questions = IntStream.range(0, items).mapToObj(index -> question(QuestionType.TRUE_FALSE, null))
                .toArray(UUID[]::new);
        UUID revision = service.publish(command(0, questions)).publication().revision().id();
        authenticateLive(username);
        return atLiveTime(createdAt, () -> responseEnabledLiveService().create(new LiveSessionService.Create(
                quizId, revision, UUID.randomUUID(), new LiveSession.Settings(capacity, 30, StandingsPolicy.END_OF_SESSION))));
    }

    private LiveRoundProgress openFirstConformanceRound(LiveSession session, Instant firstAt) {
        authenticateLive(username);
        return atLiveTime(firstAt, () -> {
            live.start(new LiveSessionService.Start(quizId, session.id(), UUID.randomUUID(), session.version()));
            return rounds.openNext(roundCommand(session, 1));
        });
    }

    private MockMvc liveConformanceMvc(LiveSseTransport transport) throws ClassNotFoundException {
        String api = LiveAdmissionController.class.getPackageName();
        return MockMvcBuilders.standaloneSetup(new LiveAdmissionController(beans.createBean(LiveAdmissionServiceImpl.class)),
                        new LiveMembershipController(membership), new LiveResponseController(liveResponses),
                        new LiveResumeController(beans.createBean(LiveResumeServiceImpl.class)),
                        new LiveCurrentQuestionController(liveQuestions), new LiveStandingsController(standings),
                        new LiveRosterController(liveRoster),
                        new LiveEventStreamController(transport))
                .setControllerAdvice(new LiveResumeErrorHandler(),
                        beans.createBean(Class.forName(api + ".LiveAdmissionErrorHandler")),
                        beans.createBean(Class.forName(api + ".LiveMembershipErrorHandler")),
                        beans.createBean(Class.forName(api + ".LiveResponseErrorHandler")))
                .build();
    }

    private JsonNode liveConformanceRequest(MockMvc mvc, String account, MockHttpServletRequestBuilder request,
                                            int expectedStatus) {
        authenticateLive(account);
        try {
            return json.readTree(mvc.perform(request).andExpect(status().is(expectedStatus))
                    .andReturn().getResponse().getContentAsByteArray());
        } catch (Exception failure) {
            throw new AssertionError("Live conformance HTTP request failed", failure);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private MockHttpServletRequestBuilder liveConformanceJoin(String path, LiveAdmissionService.IssuedGrant grant)
            throws Exception {
        return liveConformancePost(path + "/join", grant,
                json.writeValueAsString(new LiveAdmissionController.LiveJoinRequest(UUID.randomUUID())));
    }

    private MockHttpServletRequestBuilder liveConformancePost(String path, LiveAdmissionService.IssuedGrant grant,
                                                              String body) {
        var request = post(path).header("X-Live-Join-Grant", grant.credential());
        return body == null ? request : request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private JsonNode liveConformanceAnswer(MockMvc mvc, String path, LiveAdmissionService.IssuedGrant grant,
                                           String account, Instant at, String body, int status) {
        return atLiveTime(at, () -> liveConformanceRequest(mvc, account,
                liveConformancePost(path + "/responses", grant, body), status));
    }

    private JsonNode liveConformanceSnapshot(MockMvc mvc, String path, LiveAdmissionService.IssuedGrant grant,
                                             String account) {
        return liveConformanceRequest(mvc, account, get(path + "/snapshot")
                .header("X-Live-Join-Grant", grant.credential()), 200);
    }

    private JsonNode liveConformanceResume(MockMvc mvc, String path, LiveAdmissionService.IssuedGrant grant,
                                           String cursor) {
        return liveConformanceRequest(mvc, "pub-conformance-boris", liveConformancePost(path + "/resume", grant, null)
                .header("X-Live-Resume-Cursor", cursor), 200);
    }

    private JsonNode liveConformanceStandings(MockMvc mvc, String path, LiveAdmissionService.IssuedGrant grant) {
        return liveConformanceRequest(mvc, "pub-conformance-boris", get(path + "/standings")
                .header("X-Live-Join-Grant", grant.credential()), 200);
    }

    private String liveConformancePseudonym(MockMvc mvc, String path, LiveAdmissionService.IssuedGrant grant,
                                            String account) {
        var roster = liveConformanceRequest(mvc, account, get(path + "/roster")
                .header("X-Live-Join-Grant", grant.credential()), 200);
        var self = java.util.stream.StreamSupport.stream(roster.path("entries").spliterator(), false)
                .filter(entry -> entry.path("self").asBoolean()).map(entry -> entry.path("pseudonym").asText()).toList();
        assertThat(self).singleElement().asString().isNotBlank();
        return self.get(0);
    }

    private void assertNoNonIndividualConformanceWrites() {
        for (String table : List.of("live_team_rosters", "live_team_assignments", "live_team_receipts", "attempts",
                "attempt_automatic_result", "learning_session", "learning_review_event", "learning_schedule_slot")) {
            assertThat(count(table)).as(table).isZero();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveScoringWorkerRecoversBeforeHttpReplayEvenAfterLeave(boolean leaves) throws Exception {
        var fixture = standingsFixture(StandingsPolicy.END_OF_SESSION, 1);
        var command = liveAnswer(fixture.open(), true);
        String body = json.writeValueAsString(command);
        var mvc = MockMvcBuilders.standaloneSetup(new LiveResponseController(liveResponses),
                        new LiveMembershipController(membership), new LiveStandingsController(standings))
                .setControllerAdvice(beans.createBean(Class.forName(LiveResponseController.class.getPackageName()
                        + ".LiveResponseErrorHandler"))).build();
        String path = "/api/v2/live/sessions/{sessionId}";
        UUID sessionId = fixture.session().id();
        String grant = fixture.firstGrant().credential();
        authenticateLive("pub-response-first");
        var original = mvc.perform(post(path + "/responses", sessionId).header("X-Live-Join-Grant", grant)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk()).andReturn();
        var acknowledgement = json.readTree(original.getResponse().getContentAsByteArray());
        var responseId = UUID.fromString(acknowledgement.path("responseId").asText());
        assertThat(acknowledgement.hasNonNull("receivedAt")).isTrue();
        assertThat(scoringRowCount("live_round_responses", "id", responseId)).isOne();
        assertThat(scoringRowCount("live_round_scores", "response_id", responseId)).isZero();
        assertThat(scoringRowCount("live_scoring_work", "response_id", responseId)).isOne();

        if (leaves) {
            var active = membership.reconnect(sessionId, grant);
            var leave = new LiveMembershipController.LiveLeaveRequest(UUID.randomUUID(), active.version());
            mvc.perform(post(path + "/leave", sessionId).header("X-Live-Join-Grant", grant)
                            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(leave)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("LEFT"));
            assertThat(sql.queryForObject("SELECT terminal_kind FROM live_memberships WHERE id=UUID_TO_BIN(?)",
                    String.class, active.membershipId().toString())).isEqualTo("LEFT");
        } else {
            assertThat(closeStandingsRound(fixture).phase()).isEqualTo(Phase.FINISHED);
            authenticateLive("pub-response-first");
            mvc.perform(get(path + "/standings", sessionId).header("X-Live-Join-Grant", grant))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.visibility").value("PENDING"))
                    .andExpect(jsonPath("$.entries").doesNotExist());
        }

        var checkpoint = new CountDownLatch(1);
        var scoreFacts = beans.getBean(LiveRoundScoreRepository.class);
        var interrupted = new LiveRoundScoreRepository() {
            @Override public boolean lockAcceptedResponse(UUID id) { return scoreFacts.lockAcceptedResponse(id); }
            @Override public Optional<LiveRoundScore> find(UUID id) { return scoreFacts.find(id); }
            @Override public Optional<AcceptedEvidence> acceptedEvidence(UUID id) { return scoreFacts.acceptedEvidence(id); }
            @Override public void append(LiveRoundScore score) {
                assertThat(score.responseId()).isEqualTo(responseId);
                checkpoint.countDown();
                throw new org.springframework.dao.DataAccessResourceFailureException("Interrupted before score append");
            }
        };
        var contracts = beans.getBean(QuestionContractRegistry.class);
        var interruptedScorer = new LiveRoundScoringServiceImpl(interrupted, liveContent, contracts, metrics, transactions);
        try (var running = scoringContext(interruptedScorer, true)) {
            assertThat(checkpoint.await(10, TimeUnit.SECONDS)).isTrue();
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                    assertThat(scoringRetrySeconds(responseId)).isBetween(10L, 30L));
        }
        assertThat(scoringRowCount("live_round_responses", "id", responseId)).isOne();
        assertThat(scoringRowCount("live_round_scores", "response_id", responseId)).isZero();
        makeScoringReady(responseId);
        try (var restarted = scoringContext(beans.createBean(LiveRoundScoringServiceImpl.class), true)) {
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                    assertThat(scoringRowCount("live_round_scores", "response_id", responseId)).isOne());
        }
        assertThat(scoreFacts.find(responseId).orElseThrow().earnedPoints()).isOne();
        assertThat(scoringRowCount("live_scoring_work", "response_id", responseId)).isZero();
        authenticateLive("pub-response-first");
        if (!leaves) {
            mvc.perform(get(path + "/standings", sessionId).header("X-Live-Join-Grant", grant))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.visibility").value("RELEASED"))
                    .andExpect(jsonPath("$.entries[0].points").value(1));
        }
        var replay = mvc.perform(post(path + "/responses", sessionId).header("X-Live-Join-Grant", grant)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(leaves ? status().isNotFound() : status().isOk())
                .andReturn().getResponse();
        var result = json.readTree(replay.getContentAsByteArray());
        if (leaves) {
            assertThat(result.has("responseId")).isFalse();
        } else {
            assertThat(result).isEqualTo(acknowledgement);
        }
        assertThat(scoringRowCount("live_round_responses", "id", responseId)).isOne();
        assertThat(scoringRowCount("live_round_scores", "response_id", responseId)).isOne();
        assertThat(scoringRowCount("live_scoring_work", "response_id", responseId)).isZero();
    }

    @Test void liveScoringWorkerSkipsLockedResponseInTheSameRound() throws Exception {
        var fixture = liveAnswerFixture(1);
        var openedAt = fixture.open().round().openedAt();
        var first = acceptLiveAnswer(fixture, true, true, openedAt);
        var second = acceptLiveAnswer(fixture, false, false, openedAt.plusSeconds(1));
        makeScoringReady(second);
        assertThat(sql.update("""
                UPDATE live_scoring_work SET ready_at=UTC_TIMESTAMP(6)-INTERVAL 10 SECOND
                WHERE response_id=UUID_TO_BIN(?)
                """, first.toString())).isOne();
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var workers = new TestWorkers()) {
            var held = workers.executor.submit(() -> rc().executeWithoutResult(status -> {
                assertThat(beans.getBean(LiveRoundScoreRepository.class).lockAcceptedResponse(first)).isTrue();
                reached.countDown();
                awaitLiveMembershipTestGate(release, 15);
            }));
            try {
                assertThat(reached.await(10, TimeUnit.SECONDS)).isTrue();
                workers.executor.submit(new LiveScoringWorkImpl(scoringQueue, liveScoring, transactions)::poll)
                        .get(10, TimeUnit.SECONDS);
                assertThat(scoringRowCount("live_round_scores", "response_id", second)).isOne();
                assertThat(scoringRowCount("live_round_scores", "response_id", first)).isZero();
            } finally {
                release.countDown();
            }
            held.get(10, TimeUnit.SECONDS);
        }
        new LiveScoringWorkImpl(scoringQueue, liveScoring, transactions).poll();
        assertThat(count("live_round_scores")).isEqualTo(2);
        assertThat(count("live_scoring_work")).isZero();
    }

    @Test void liveScoringWorkerDefersUnsupportedEvidenceAndScoresTheNextResponse() {
        var original = liveAnswerFixture(1);
        var first = acceptLiveAnswer(original, true, true, original.open().round().openedAt());
        authenticate(username);
        var newerQuestion = question(QuestionType.TRUE_FALSE, null);
        var revision = service.publish(command(1, newerQuestion, original.firstQuestion())).publication().revision().id();
        var next = liveAnswerSession(revision, newerQuestion, null);
        var second = acceptLiveAnswer(next, true, true, next.open().round().openedAt());
        var facts = beans.getBean(LiveRoundScoreRepository.class);
        var unsupported = facts.acceptedEvidence(first).orElseThrow().questionRevisionId();
        var registry = beans.getBean(QuestionContractRegistry.class);
        var scorer = new LiveRoundScoringServiceImpl(facts, liveContent, binding -> {
            if (binding.questionRevisionId().equals(unsupported)) {
                throw new ContractResolutionException(ContractResolutionException.Reason.UNSUPPORTED_CONTRACT);
            }
            return registry.resolve(binding);
        }, metrics, transactions);
        var unsupportedTimer = metrics.timer("quizmaker.live.round.scoring",
                "outcome", "unsupported_version", "algorithm", "1");
        long before = unsupportedTimer.count();
        var worker = new LiveScoringWorkImpl(scoringQueue, scorer, transactions);
        worker.poll();
        assertThat(unsupportedTimer.count()).isEqualTo(before + 1);
        assertThat(facts.find(first)).isEmpty();
        assertThat(facts.find(second)).isPresent();
        assertThat(scoringRetrySeconds(first)).isBetween(27L, 30L);
        worker.poll();
        assertThat(unsupportedTimer.count()).isEqualTo(before + 1);
        makeScoringReady(first);
        new LiveScoringWorkImpl(scoringQueue, liveScoring, transactions).poll();
        assertThat(count("live_round_scores")).isEqualTo(2);
        assertThat(count("live_scoring_work")).isZero();
    }

    @ParameterizedTest
    @EnumSource(ScoringFailurePoint.class)
    void liveScoringWorkerIsolatesItemFailuresAndReportsSafeStages(ScoringFailurePoint point) {
        var original = liveAnswerFixture(1);
        var first = acceptLiveAnswer(original, true, true, original.open().round().openedAt());
        var peer = liveAnswerSession(original.session().revisionId(), original.firstQuestion(), null);
        var second = acceptLiveAnswer(peer, true, true, peer.open().round().openedAt());
        assertThat(sql.update("""
                UPDATE live_scoring_work SET ready_at=UTC_TIMESTAMP(6)-INTERVAL 10 SECOND
                WHERE response_id=UUID_TO_BIN(?)
                """, first.toString())).isOne();
        makeScoringReady(second);

        String privateDetail = "Private failure detail " + first;
        var privateCause = new SQLException(privateDetail);
        privateCause.setNextException(new SQLException(privateDetail));
        privateCause.addSuppressed(new IllegalArgumentException(privateDetail));
        LiveRoundScoringService calculator = liveScoring;
        if (point == ScoringFailurePoint.NESTED_SCORER) {
            var scoreRepository = org.mockito.Mockito.spy(new JdbcLiveRoundScoreRepository(sql, recoveryGuard));
            org.mockito.Mockito.doAnswer(call -> {
                LiveRoundScore candidate = call.getArgument(0);
                call.callRealMethod();
                if (candidate.responseId().equals(first)) {
                    assertThat(scoringRowCount("live_round_scores", "response_id", first)).isOne();
                    throw new IllegalStateException(privateDetail, privateCause);
                }
                return null;
            }).when(scoreRepository).append(org.mockito.ArgumentMatchers.any(LiveRoundScore.class));
            calculator = new LiveRoundScoringServiceImpl(scoreRepository, liveContent,
                    beans.getBean(QuestionContractRegistry.class), metrics, transactions);
        }
        var scoring = calculator;
        var firstAttempts = new AtomicInteger();
        LiveRoundScoringService scorer = responseId -> {
            if (responseId.equals(first)) {
                firstAttempts.incrementAndGet();
            }
            var score = scoring.score(responseId);
            if (responseId.equals(first)) {
                assertThat(score).isPresent();
                assertThat(scoringRowCount("live_round_scores", "response_id", first)).isOne();
                if (point == ScoringFailurePoint.WORKER) {
                    throw new IllegalStateException(privateDetail, privateCause);
                }
            }
            return score;
        };
        var work = org.mockito.Mockito.spy(new JdbcLiveScoringWorkRepository(sql));
        var retryReached = new AtomicBoolean();
        if (point == ScoringFailurePoint.REMOVE_AND_RETRY) {
            org.mockito.Mockito.doAnswer(call -> {
                call.callRealMethod();
                assertThat(scoringRowCount("live_scoring_work", "response_id", first)).isZero();
                throw new org.springframework.dao.DataAccessResourceFailureException(privateDetail, privateCause);
            }).when(work).complete(first);
            org.mockito.Mockito.doAnswer(call -> {
                call.callRealMethod();
                assertThat(scoringRetrySeconds(first)).isBetween(27L, 30L);
                retryReached.set(true);
                throw new org.springframework.dao.DataAccessResourceFailureException(privateDetail, privateCause);
            }).when(work).retryIfCurrent(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(30));
        }
        var logger = (Logger) LoggerFactory.getLogger(LiveScoringWorkImpl.class);
        var captured = new ListAppender<ILoggingEvent>();
        captured.start();
        logger.addAppender(captured);
        var transactionLogger = (Logger) LoggerFactory.getLogger(TransactionTemplate.class);
        var capturedTransactions = new ListAppender<ILoggingEvent>();
        capturedTransactions.start();
        var previousLevel = transactionLogger.getLevel();
        boolean previousAdditive = transactionLogger.isAdditive();
        transactionLogger.setLevel(Level.DEBUG);
        transactionLogger.setAdditive(false);
        transactionLogger.addAppender(capturedTransactions);
        try {
            new LiveScoringWorkImpl(work, scorer, transactions).poll();
        } finally {
            transactionLogger.detachAppender(capturedTransactions);
            transactionLogger.setAdditive(previousAdditive);
            transactionLogger.setLevel(previousLevel);
            capturedTransactions.stop();
            logger.detachAppender(captured);
            captured.stop();
        }
        assertThat(firstAttempts.get()).isOne();
        assertThat(scoringRowCount("live_round_responses", "id", first)).isOne();
        assertThat(scoringRowCount("live_round_scores", "response_id", first)).isZero();
        assertThat(scoringRowCount("live_round_scores", "response_id", second)).isOne();
        assertThat(scoringRowCount("live_scoring_work", "response_id", second)).isZero();
        if (point == ScoringFailurePoint.REMOVE_AND_RETRY) {
            assertThat(retryReached.get()).isTrue();
            assertThat(scoringRetrySeconds(first)).isNegative();
            assertThat(captured.list).extracting(ILoggingEvent::getFormattedMessage)
                    .containsExactly("Live scoring work failed at stage=REMOVE", "Live scoring work failed at stage=RETRY");
        } else {
            assertThat(scoringRetrySeconds(first)).isBetween(27L, 30L);
            assertThat(captured.list).extracting(ILoggingEvent::getFormattedMessage)
                    .containsExactly("Live scoring work failed at stage=SCORE");
            makeScoringReady(first);
        }
        assertThat(captured.list).allSatisfy(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getThrowableProxy()).isNull();
            assertThat(event.getFormattedMessage()).doesNotContain(privateDetail, first.toString());
        });
        var rollbackLogs = capturedTransactions.list.stream()
                .filter(event -> event.getFormattedMessage().contains("Initiating transaction rollback on application exception"))
                .toList();
        assertThat(rollbackLogs).hasSize(point == ScoringFailurePoint.WORKER ? 1 : 2);
        assertThat(rollbackLogs).allSatisfy(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
            var failure = event.getThrowableProxy();
            assertThat(failure).isNotNull();
            assertThat(Set.of("Live scoring work failed", "UNAVAILABLE").contains(failure.getMessage()))
                    .as("Rollback logging uses an approved diagnostic without private details").isTrue();
            assertThat(failure.getCause()).isNull();
            assertThat(failure.getSuppressed()).isNullOrEmpty();
        });
        new LiveScoringWorkImpl(scoringQueue, liveScoring, transactions).poll();
        assertThat(count("live_round_scores")).isEqualTo(2);
        assertThat(count("live_scoring_work")).isZero();
    }

    private enum ScoringFailurePoint { WORKER, NESTED_SCORER, REMOVE_AND_RETRY }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveScoringWorkerRestartsTheBoundedBackfillFromItsStoredPosition(boolean firstBusy) throws Exception {
        var fixture = standingsFixture(StandingsPolicy.END_OF_SESSION, 9);
        var round = fixture.open();
        for (int number = 1; number <= 9; number++) {
            var opening = round;
            var at = opening.round().openedAt();
            authenticateLive("pub-response-first");
            atLiveTime(at, () -> liveResponses.submit(fixture.session().id(), liveAnswer(opening, true),
                    fixture.firstGrant().credential()));
            authenticateLive("pub-response-second");
            atLiveTime(at, () -> liveResponses.submit(fixture.session().id(), liveAnswer(opening, false),
                    fixture.secondGrant().credential()));
            if (number < 9) {
                authenticateLive(username);
                var closed = atLiveTime(at.plusSeconds(1), () -> rounds.forceClose(
                        roundCommand(fixture.session(), opening.version()), "Close backfill fixture"));
                round = atLiveTime(at.plusSeconds(2), () -> rounds.openNext(
                        roundCommand(fixture.session(), closed.version())));
            }
        }
        assertThat(count("live_scoring_work")).isEqualTo(18);
        // Reconstruct V173 while retaining the exact accepted response facts.
        removeLiveScoringWorkMigration();
        List<String> accepted;
        try {
            accepted = sql.queryForList("SELECT BIN_TO_UUID(id) FROM live_round_responses ORDER BY id", String.class);
            assertThat(accepted).hasSize(18);
        } finally {
            assertThat(flyway.migrate().migrationsExecuted).isEqualTo(3);
        }
        assertThat(sql.queryForList("SELECT BIN_TO_UUID(id) FROM live_round_responses ORDER BY id", String.class))
                .containsExactlyElementsOf(accepted);
        assertThat(count("live_scoring_work")).isZero();
        try (var disabled = scoringContext(liveScoring, false)) {
            assertThat(disabled.getBeansOfType(LiveScoringScheduler.class)).isEmpty();
            assertThat(disabled.getBeansOfType(uk.gegc.quizmaker.features.live.application.LiveScoringWork.class)).isEmpty();
        }
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var first = UUID.fromString(accepted.get(0));
        var restarted = new LiveScoringWorkImpl(scoringQueue, liveScoring, transactions);
        try (var workers = new TestWorkers()) {
            Future<?> held = firstBusy ? workers.executor.submit(() -> rc().executeWithoutResult(status -> {
                assertThat(beans.getBean(LiveRoundScoreRepository.class).lockAcceptedResponse(first)).isTrue();
                reached.countDown();
                awaitLiveMembershipTestGate(release, 15);
            })) : CompletableFuture.completedFuture(null);
            try {
                if (firstBusy) {
                    assertThat(reached.await(10, TimeUnit.SECONDS)).isTrue();
                }
                new LiveScoringWorkImpl(scoringQueue, liveScoring, transactions).poll();
                assertThat(count("live_round_scores")).isZero();
                assertThat(count("live_scoring_work")).isEqualTo(firstBusy ? 15 : 16);
                assertThat(scoringBackfillPosition()).isEqualTo(accepted.get(15));
                assertThat(sql.queryForObject("SELECT rescan_required FROM live_scoring_backfill WHERE id=1",
                        Boolean.class)).isEqualTo(firstBusy);
                assertScoringUsesReadyIndex();

                restarted.poll();
                assertThat(count("live_round_scores")).isEqualTo(firstBusy ? 15 : 16);
                assertThat(count("live_scoring_work")).isEqualTo(2);
                assertThat(scoringBackfillPosition()).isEqualTo(firstBusy ? null : accepted.get(17));
                assertThat(sql.queryForObject("SELECT complete FROM live_scoring_backfill WHERE id=1",
                        Boolean.class)).isEqualTo(!firstBusy);
            } finally {
                release.countDown();
            }
            held.get(10, TimeUnit.SECONDS);
        }
        restarted.poll();
        if (firstBusy) {
            assertThat(scoringRowCount("live_scoring_work", "response_id", first)).isOne();
            restarted.poll();
        }
        assertThat(count("live_round_scores")).isEqualTo(18);
        assertThat(count("live_scoring_work")).isZero();
    }

    private void assertScoringUsesReadyIndex() {
        var reads = new ArrayList<String>();
        CountingSource.scoringWorkReads.set(reads);
        try {
            boolean available = Boolean.TRUE.equals(rc().execute(status -> scoringQueue.lockReady(List.of()).isPresent()));
            assertThat(available).isTrue();
        } finally {
            CountingSource.scoringWorkReads.remove();
        }
        assertThat(reads).hasSize(1);
        assertThat(sql.queryForObject("EXPLAIN FORMAT=JSON " + reads.get(0), String.class))
                .contains("ix_live_scoring_ready", "eq_ref");
    }

    private String scoringBackfillPosition() {
        return sql.queryForObject("SELECT BIN_TO_UUID(after_response_id) FROM live_scoring_backfill WHERE id=1", String.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveScoringWorkerReconcilesAnUnknownCommit(boolean committed) {
        var fixture = liveAnswerFixture(1);
        var id = acceptLiveAnswer(fixture, true, true, fixture.open().round().openedAt());
        var fault = new LiveCommitFault("SELECT COUNT(*) FROM live_round_scores WHERE response_id=UUID_TO_BIN(?)",
                id, committed, new AtomicBoolean());
        var manager = new SafeJpaTransactionManager();
        manager.setEntityManagerFactory(entityManagers);
        manager.afterPropertiesSet();
        var scorer = new LiveRoundScoringServiceImpl(beans.getBean(LiveRoundScoreRepository.class), liveContent,
                beans.getBean(QuestionContractRegistry.class), metrics, manager);
        CountingSource.liveCommitFault.set(fault);
        try {
            new LiveScoringWorkImpl(scoringQueue, scorer, manager).poll();
        } finally {
            CountingSource.liveCommitFault.remove();
        }
        assertThat(fault.reached()).isTrue();
        assertThat(scoringRowCount("live_round_scores", "response_id", id)).isEqualTo(committed ? 1 : 0);
        assertThat(scoringRowCount("live_scoring_work", "response_id", id)).isEqualTo(committed ? 0 : 1);
        if (!committed) {
            assertThat(scoringRetrySeconds(id)).isBetween(27L, 30L);
            makeScoringReady(id);
        }
        new LiveScoringWorkImpl(scoringQueue, liveScoring, transactions).poll();
        assertThat(count("live_round_scores")).isOne();
        assertThat(count("live_scoring_work")).isZero();
    }

    private AnnotationConfigApplicationContext scoringContext(LiveRoundScoringService scorer, boolean enabled) {
        var context = new AnnotationConfigApplicationContext();
        if (enabled) {
            TestPropertyValues.of("quizmaker.live.scoring.enabled=true").applyTo(context);
        }
        context.registerBean(LiveRoundScoringService.class, () -> scorer);
        context.registerBean(LiveScoringWorkRepository.class, () -> scoringQueue);
        context.registerBean(PlatformTransactionManager.class, () -> transactions);
        context.register(LiveSchedulingTestConfig.class, LiveScoringSchedulingConfig.class, LiveScoringWorkImpl.class,
                LiveScoringScheduler.class);
        context.refresh();
        return context;
    }

    private int scoringRowCount(String table, String key, UUID id) {
        return sql.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + key + "=UUID_TO_BIN(?)",
                Integer.class, id.toString());
    }

    private long scoringRetrySeconds(UUID id) {
        return sql.queryForObject("""
                SELECT TIMESTAMPDIFF(SECOND, UTC_TIMESTAMP(6), ready_at)
                FROM live_scoring_work WHERE response_id=UUID_TO_BIN(?)
                """, Long.class, id.toString());
    }

    private void makeScoringReady(UUID id) {
        assertThat(sql.update("UPDATE live_scoring_work SET ready_at=UTC_TIMESTAMP(6) WHERE response_id=UUID_TO_BIN(?)",
                id.toString())).isOne();
    }

    @Test void liveScoringUsesTheOriginalWindowAfterEarlyCloseAndReplaysWithoutRescoring() {
        var fixture = liveAnswerFixture(1);
        var open = fixture.open();
        var start = open.round().openedAt();
        var correct = acceptLiveAnswer(fixture, true, true, start.plusSeconds(8).plusNanos(123_000));
        var wrong = acceptLiveAnswer(fixture, false, false, start.plusSeconds(3));
        assertThat(count("live_round_scores")).isZero();

        var correctScore = liveScoring.score(correct).orElseThrow();
        assertThat(correctScore).isEqualTo(new LiveRoundScore(correct, 1, 1,
                SupportedQuestionContracts.scoring(QuestionType.TRUE_FALSE), 1, 1, 30_000_000, 8_000_123));
        authenticateLive(username);
        var closed = atLiveTime(start.plusSeconds(12),
                () -> rounds.forceClose(roundCommand(fixture.session(), open.version()), "Test early close"));
        assertThat(closed.round().closedAt()).isEqualTo(start.plusSeconds(12));
        authenticate(username);
        var newQuestion = question(QuestionType.TRUE_FALSE, null);
        var replacement = service.publish(command(1, newQuestion, fixture.firstQuestion())).publication().revision().id();
        assertThat(replacement).isNotEqualTo(fixture.session().revisionId());

        var wrongScore = liveScoring.score(wrong).orElseThrow();
        assertThat(wrongScore.earnedPoints()).isZero();
        assertThat(wrongScore.tieMicros()).isEqualTo(30_000_000);
        assertThat(wrongScore.fullWindowMicros()).isEqualTo(30_000_000);
        // A recreated service can read the saved version when that adapter is no longer available.
        assertThat(scoringWithoutAdapter().score(correct)).contains(correctScore);
        assertThat(scoringWithoutAdapter().score(wrong)).contains(wrongScore);
        assertThat(count("live_round_scores")).isEqualTo(2);
        assertThat(count("attempts")).isZero();
    }

    @Test void liveScoringKeepsSuccessfulWriteParametersOutOfJdbcTrace() {
        var fixture = liveAnswerFixture(1);
        var start = fixture.open().round().openedAt();
        var response = acceptLiveAnswer(fixture, true, true, start.plusSeconds(8).plusNanos(123_000));
        var jdbcLogger = (Logger) LoggerFactory.getLogger(JdbcTemplate.class);
        var parameterLogger = (Logger) LoggerFactory.getLogger(StatementCreatorUtils.class);
        var loggers = List.of(jdbcLogger, parameterLogger);
        var levels = loggers.stream().map(Logger::getLevel).toList();
        var additive = loggers.stream().map(Logger::isAdditive).toList();
        var captured = new ListAppender<ILoggingEvent>();
        captured.start();
        loggers.forEach(logger -> {
            logger.addAppender(captured);
            logger.setAdditive(false);
            logger.setLevel(Level.TRACE);
        });
        LiveRoundScore saved;
        try {
            String probe = "live-scoring-trace-control";
            assertThat(sql.queryForObject("SELECT LENGTH(?)", Integer.class, probe)).isEqualTo(probe.length());
            assertThat(captured.list.stream().anyMatch(event -> event.getLevel() == Level.TRACE
                    && event.getFormattedMessage().contains(probe))).isTrue();
            captured.list.clear();
            saved = liveScoring.score(response).orElseThrow();
        } finally {
            for (int i = 0; i < loggers.size(); i++) {
                var logger = loggers.get(i);
                logger.detachAppender(captured);
                logger.setLevel(levels.get(i));
                logger.setAdditive(additive.get(i));
            }
            captured.stop();
        }
        var insert = captured.list.stream().dropWhile(event -> !event.getFormattedMessage().contains("INSERT INTO live_round_scores"))
                .toList();
        assertThat(insert.isEmpty()).as("JDBC logged the successful score statement").isFalse();
        assertThat(insert.stream().noneMatch(event -> event.getLoggerName().equals(parameterLogger.getName())))
                .as("JDBC did not log the insert parameters").isTrue();
        assertThat(captured.list.stream().noneMatch(event -> event.getFormattedMessage().contains(response.toString())))
                .as("JDBC did not log the accepted response ID during scoring").isTrue();
        assertThat(saved.earnedPoints()).isOne();
        assertThat(saved.tieMicros()).isEqualTo(8_000_123);
        assertThat(liveScoring.score(response)).contains(saved);
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 4_000_000, 30_000_001, 301_000_000})
    void liveScoringRejectsCorruptedV1WindowOnReplay(long invalidWindowMicros) {
        var fixture = liveAnswerFixture(1);
        var start = fixture.open().round().openedAt();
        var response = acceptLiveAnswer(fixture, true, false, start.plusSeconds(3));
        var saved = liveScoring.score(response).orElseThrow();
        assertThat(saved.tieMicros()).isEqualTo(30_000_000);
        assertThat(sql.update("UPDATE live_round_scores SET full_window_us=?, tie_time_us=? WHERE response_id=UUID_TO_BIN(?)",
                invalidWindowMicros, invalidWindowMicros, response.toString())).isOne();

        rejectLiveScore(() -> scoringWithoutAdapter().score(response), LiveRoundScoringException.Reason.INVALID_EVIDENCE);
        assertThat(sql.queryForObject("SELECT full_window_us FROM live_round_scores WHERE response_id=UUID_TO_BIN(?)",
                Long.class, response.toString())).isEqualTo(invalidWindowMicros);
        assertThat(count("live_round_scores")).isOne();
    }

    @Test void liveScoringReadsFrozenHistoricalV1Configuration() {
        var fixture = liveAnswerFixture(1);
        var start = fixture.open().round().openedAt();
        var response = acceptLiveAnswer(fixture, true, true, start.plusSeconds(8).plusNanos(123_000));
        var contract = new ContractVersion("question.true-false.binary", 1);
        assertThat(sql.update("""
                INSERT INTO live_round_scores (response_id, algorithm_version, configuration_version, scoring_contract_id,
                    scoring_contract_version, earned_points, possible_points, full_window_us, tie_time_us)
                VALUES (UUID_TO_BIN(?), 1, 1, ?, ?, 1, 1, 30000000, 8000123)
                """, response.toString(), contract.id(), contract.version())).isOne();

        var historical = scoringWithoutAdapter().score(response).orElseThrow();
        assertThat(historical).isEqualTo(new LiveRoundScore(response, 1, 1, contract, 1, 1, 30_000_000, 8_000_123));
        assertThat(count("live_round_scores")).isOne();
    }

    @Test void liveScoringSkipsUnacceptedResponsesAndRefusesUnsupportedOrInvalidEvidence() {
        var fixture = liveAnswerFixture(1);
        var open = fixture.open();
        var start = open.round().openedAt();
        var command = liveAnswer(open, true);
        var grant = fixture.firstGrant().credential();
        authenticateLive("pub-response-first");
        rejectLiveResponse(() -> atLiveTime(open.round().deadline(),
                () -> liveResponses.submit(open.sessionId(), command, grant)), LiveResponseException.Reason.WINDOW_CLOSED);
        var invalid = new LiveResponseService.Command(UUID.randomUUID(), open.round().number(), open.version(),
                open.round().itemId(), json.createObjectNode().put("type", "TRUE_FALSE").put("answer", "yes"));
        rejectLiveResponse(() -> atLiveTime(start, () -> liveResponses.submit(open.sessionId(), invalid, grant)),
                LiveResponseException.Reason.INVALID);
        assertThat(liveScoring.score(invalid.commandId())).isEmpty();
        assertThat(liveScoring.score(command.commandId())).isEmpty();
        assertThat(count("live_round_responses")).isZero();
        assertThat(count("live_round_scores")).isZero();

        var response = atLiveTime(start, () -> liveResponses.submit(open.sessionId(), command, grant)).responseId();
        rejectLiveScore(() -> scoringWithoutAdapter().score(response), LiveRoundScoringException.Reason.UNSUPPORTED_VERSION);
        assertThat(count("live_round_scores")).isZero();
        var savedAnswer = sql.queryForObject("SELECT normalized_response FROM live_round_responses WHERE id=UUID_TO_BIN(?)",
                String.class, response.toString());
        assertThat(sql.update("UPDATE live_round_responses SET normalized_response=JSON_OBJECT('answer', 'bad') WHERE id=UUID_TO_BIN(?)",
                response.toString())).isOne();
        rejectLiveScore(() -> liveScoring.score(response), LiveRoundScoringException.Reason.INVALID_EVIDENCE);
        assertThat(count("live_round_scores")).isZero();
        assertThat(sql.update("UPDATE live_round_responses SET normalized_response=? WHERE id=UUID_TO_BIN(?)",
                savedAnswer, response.toString())).isOne();
        var score = liveScoring.score(response).orElseThrow();
        assertThat(score.earnedPoints()).isOne();

        assertThat(atLiveTime(start, () -> liveResponses.submit(open.sessionId(), command, grant)).responseId()).isEqualTo(response);
        rejectLiveResponse(() -> atLiveTime(start, () -> liveResponses.submit(open.sessionId(), liveAnswer(open, false), grant)),
                LiveResponseException.Reason.COMMAND_CONFLICT);
        assertThat(liveScoring.score(response)).contains(score);
        assertThat(count("live_round_responses")).isOne();
        assertThat(count("live_round_scores")).isOne();
    }

    @Test void liveScoringReplaysOneCommittedFactWhileAnotherResponseFromTheSameRoundCanCommit() throws Exception {
        var fixture = liveAnswerFixture(1);
        var start = fixture.open().round().openedAt();
        var response = acceptLiveAnswer(fixture, true, true, start);
        var peerResponse = acceptLiveAnswer(fixture, false, true, start.plusSeconds(1));
        authenticate(username);
        var separateQuestion = question(QuestionType.TRUE_FALSE, null);
        var separateRevision = service.publish(command(1, separateQuestion, fixture.firstQuestion())).publication().revision().id();
        var separate = liveAnswerSession(separateRevision, separateQuestion, null);
        var separateResponse = acceptLiveAnswer(separate, true, true, separate.open().round().openedAt().plusSeconds(2));
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var workers = new TestWorkers()) {
            var holder = workers.executor.submit(() -> rc().execute(status -> {
                var score = liveScoring.score(response).orElseThrow();
                assertThat(count("live_round_scores")).isOne();
                reached.countDown();
                awaitLiveMembershipTestGate(release, 45);
                return score;
            }));
            try {
                assertThat(reached.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(count("live_round_scores")).isZero();
                var peer = workers.executor.submit(() -> liveScoring.score(peerResponse).orElseThrow());
                assertThat(peer.get(10, TimeUnit.SECONDS).tieMicros()).isEqualTo(1_000_000);
                var separateSession = workers.executor.submit(() -> liveScoring.score(separateResponse).orElseThrow());
                assertThat(separateSession.get(10, TimeUnit.SECONDS).tieMicros()).isEqualTo(2_000_000);
                assertThat(count("live_round_scores")).isEqualTo(2);
                var contender = workers.executor.submit(() -> liveScoring.score(response).orElseThrow());
                awaitLiveSessionRowWait("X", "X", "live_round_responses");
                release.countDown();
                assertThat(contender.get(10, TimeUnit.SECONDS)).isEqualTo(holder.get(10, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
        }
        assertThat(liveScoring.score(response).orElseThrow().tieMicros()).isZero();
        assertThat(count("live_round_scores")).isEqualTo(3);
    }

    @Test void liveScoringRollsBackReachedWriteAndRejectsIncompatibleTransactions() {
        var fixture = liveAnswerFixture(1);
        var response = acceptLiveAnswer(fixture, true, true, fixture.open().round().openedAt());
        tx.executeWithoutResult(status -> {
            assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
            rejectLiveScore(() -> liveScoring.score(response), LiveRoundScoringException.Reason.UNSUPPORTED_TRANSACTION);
        });
        var readOnly = rc();
        readOnly.setReadOnly(true);
        readOnly.executeWithoutResult(status -> rejectLiveScore(() -> liveScoring.score(response),
                LiveRoundScoringException.Reason.UNSUPPORTED_TRANSACTION));
        assertThat(count("live_round_scores")).isZero();

        var attempted = rc().execute(status -> {
            assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("READ-COMMITTED");
            var score = liveScoring.score(response).orElseThrow();
            assertThat(count("live_round_scores")).isOne();
            status.setRollbackOnly();
            return score;
        });
        assertThat(count("live_round_responses")).isOne();
        assertThat(count("live_round_scores")).isZero();
        assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
        assertThat(liveScoring.score(response)).contains(attempted);
        assertThat(count("live_round_scores")).isOne();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveScoringReconcilesAnUnknownCommitWithoutDuplicatingEvidence(boolean committedBeforeDisconnect) {
        var fixture = liveAnswerFixture(1);
        var response = acceptLiveAnswer(fixture, true, true, fixture.open().round().openedAt());
        var repository = beans.getBean(LiveRoundScoreRepository.class);
        var manager = new SafeJpaTransactionManager();
        manager.setEntityManagerFactory(entityManagers);
        manager.afterPropertiesSet();
        var scoring = new LiveRoundScoringServiceImpl(repository, liveContent,
                beans.getBean(uk.gegc.quizmaker.features.question.application.QuestionContractRegistry.class), metrics, manager);
        var fault = new LiveCommitFault("SELECT COUNT(*) FROM live_round_scores WHERE response_id=UUID_TO_BIN(?)",
                response, committedBeforeDisconnect, new AtomicBoolean());
        CountingSource.liveCommitFault.set(fault);
        try {
            rejectLiveScore(() -> scoring.score(response), LiveRoundScoringException.Reason.UNAVAILABLE);
        } finally {
            CountingSource.liveCommitFault.remove();
        }
        assertThat(fault.reached()).isTrue();
        var persisted = repository.find(response);
        assertThat(persisted.isPresent()).isEqualTo(committedBeforeDisconnect);

        var restarted = beans.createBean(LiveRoundScoringServiceImpl.class);
        var retried = restarted.score(response).orElseThrow();
        assertThat(retried.earnedPoints()).isOne();
        assertThat(retried.tieMicros()).isZero();
        if (committedBeforeDisconnect) assertThat(persisted).contains(retried);
        assertThat(restarted.score(response)).contains(retried);
        assertThat(count("live_round_scores")).isOne();
    }

    @Test void liveScoringReadCostIsBoundedByOneAcceptedResponseAndQuestion() {
        var small = liveAnswerFixture(1);
        var large = liveAnswerFixture(22, small.firstQuestion());
        var first = acceptLiveAnswer(small, true, true, small.open().round().openedAt());
        var second = acceptLiveAnswer(large, true, true, large.open().round().openedAt());
        int smallCalls = measure(() -> assertThat(liveScoring.score(first)).isPresent());
        assertThat(CountingSource.selectedQuestions.get()).isOne();
        var reads = new java.util.ArrayList<String>();
        CountingSource.scoringReads.set(reads);
        int largeCalls;
        try {
            largeCalls = measure(() -> assertThat(liveScoring.score(second)).isPresent());
        } finally {
            CountingSource.scoringReads.remove();
        }
        assertThat(largeCalls).isPositive().isEqualTo(smallCalls);
        assertThat(CountingSource.selectedQuestions.get()).isOne();
        assertThat(reads).hasSize(3).allSatisfy(query ->
                assertThat(sql.queryForList("EXPLAIN " + query, second.toString())).isNotEmpty().allSatisfy(step -> {
                    assertThat(step.get("type")).isIn("const", "eq_ref");
                    assertThat(step.get("key")).isNotNull();
                    assertThat(((Number) step.get("rows")).longValue()).isEqualTo(1);
                }));
        assertThat(measure(() -> assertThat(liveScoring.score(second)).isPresent())).isLessThan(largeCalls);
        assertThat(CountingSource.selectedQuestions.get()).isZero();
    }

    private UUID acceptLiveAnswer(LiveAnswerFixture fixture, boolean first, boolean answer, Instant receivedAt) {
        var grant = first ? fixture.firstGrant() : fixture.secondGrant();
        authenticateLive(first ? "pub-response-first" : "pub-response-second");
        var command = liveAnswer(fixture.open(), answer);
        return atLiveTime(receivedAt, () -> liveResponses.submit(fixture.session().id(), command, grant.credential())).responseId();
    }

    private LiveRoundScoringService scoringWithoutAdapter() {
        return new LiveRoundScoringServiceImpl(beans.getBean(LiveRoundScoreRepository.class), liveContent,
                binding -> { throw new ContractResolutionException(ContractResolutionException.Reason.UNSUPPORTED_CONTRACT); },
                metrics, transactions);
    }

    private static void rejectLiveScore(Runnable action, LiveRoundScoringException.Reason reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(LiveRoundScoringException.class,
                failure -> assertThat(failure.reason()).isEqualTo(reason));
    }

    private LiveAnswerFixture liveAnswerFixture(int items) {
        return liveAnswerFixture(items, null);
    }

    private LiveAnswerFixture liveAnswerFixture(int items, UUID retainedQuestion) {
        return liveAnswerFixture(items, retainedQuestion, QuestionType.TRUE_FALSE);
    }

    private LiveAnswerFixture liveAnswerFixture(int items, UUID retainedQuestion, QuestionType type) {
        return liveAnswerFixture(items, retainedQuestion, type, null);
    }

    private LiveAnswerFixture liveAnswerFixture(int items, UUID retainedQuestion, QuestionType type, Instant liveAt) {
        authenticate(username);
        UUID[] questionIds = new UUID[items];
        questionIds[0] = retainedQuestion == null ? question(type, null) : retainedQuestion;
        for (int index = 1; index < items; index++) questionIds[index] = question(type, null);
        long version = retainedQuestion == null ? 0 : 1;
        UUID revision = service.publish(command(version, questionIds)).publication().revision().id();
        if (version == 0) {
            user("pub-response-first", false);
            user("pub-response-second", false);
        }
        if (liveAt == null) return liveAnswerSession(revision, questionIds[0], null);
        var activeUntil = databaseTime().plusSeconds(300);
        return atLiveTime(liveAt, () -> liveAnswerSession(revision, questionIds[0], activeUntil));
    }

    private LiveAnswerFixture liveAnswerSession(UUID revision, UUID firstQuestion, Instant expiryAt) {
        return liveAnswerSession(revision, firstQuestion, expiryAt, StandingsPolicy.CONTINUOUS);
    }

    private LiveAnswerFixture liveAnswerSession(UUID revision, UUID firstQuestion, Instant expiryAt, StandingsPolicy policy) {
        authenticateLive(username);
        var session = responseEnabledLiveService().create(
                new LiveSessionService.Create(quizId, revision, UUID.randomUUID(), new LiveSession.Settings(100, 30, policy)));
        Instant activeUntil = expiryAt == null ? databaseTime().plusSeconds(90) : expiryAt;
        var firstGrant = admission.issue(quizId, session.id(), "pub-response-first", activeUntil);
        var secondGrant = admission.issue(quizId, session.id(), "pub-response-second", activeUntil);
        authenticateLive("pub-response-first");
        admission.join(session.id(), UUID.randomUUID(), firstGrant.credential());
        authenticateLive("pub-response-second");
        admission.join(session.id(), UUID.randomUUID(), secondGrant.credential());
        authenticateLive(username);
        live.start(new LiveSessionService.Start(quizId, session.id(), UUID.randomUUID(), 0));
        return new LiveAnswerFixture(session, rounds.openNext(roundCommand(session, 1)), firstGrant, secondGrant, firstQuestion);
    }

    private LiveSessionService responseEnabledLiveService() {
        var source = new QuizLiveSourceServiceImpl(beans.getBean(AuthenticatedUserLookup.class),
                beans.getBean(JdbcQuizPracticeSourceRepository.class), beans.getBean(JdbcQuizRevisionRepository.class),
                publishedContracts, true);
        return new LiveSessionServiceImpl(source, new JdbcLiveSessionRepository(new NamedParameterJdbcTemplate(dataSource), recoveryGuard),
                transactions, clock, metrics, teamFacts, false);
    }

    private LiveResponseService.Command liveAnswer(LiveRoundProgress progress, boolean answer) {
        return new LiveResponseService.Command(UUID.randomUUID(), progress.round().number(), progress.version(),
                progress.round().itemId(), json.createObjectNode().put("type", "TRUE_FALSE").put("answer", answer));
    }

    @ParameterizedTest
    @CsvSource({"TRUE_FALSE,TRUE_FALSE", "MCQ_SINGLE,CHOICES", "MCQ_MULTI,CHOICES",
            "FILL_GAP,FILL_GAP", "OPEN,OPEN", "COMPLIANCE,COMPLIANCE"})
    void liveCurrentQuestionExposesOnlyTheSupportedPresentation(QuestionType type, String kind) throws Exception {
        var fixture = liveAnswerFixture(1, null, type);
        var grant = fixture.firstGrant().credential();
        var round = fixture.open();
        authenticateLive("pub-response-first");
        var response = currentQuestion(fixture.session(), round, grant);
        assertThat(response.getStatus()).isEqualTo(200);
        var question = json.readTree(response.getContentAsByteArray());
        assertThat(question.properties()).extracting(java.util.Map.Entry::getKey)
                .containsExactlyInAnyOrder("roundNumber", "roundVersion", "itemId", "type", "questionText", "content");
        assertThat(question.path("itemId").asText()).isEqualTo(round.round().itemId().toString());
        assertThat(question.path("roundVersion").asLong()).isEqualTo(round.version());
        assertThat(question.path("type").asText()).isEqualTo(type.name());
        assertThat(question.path("questionText").asText()).isEqualTo("Synthetic question");
        var presentation = question.path("content");
        assertThat(presentation.path("kind").asText()).isEqualTo(kind);
        var fields = switch (type) {
            case MCQ_SINGLE, MCQ_MULTI -> List.of("kind", "options");
            case FILL_GAP -> List.of("kind", "text", "gaps", "options");
            case COMPLIANCE -> List.of("kind", "statements");
            default -> List.of("kind");
        };
        assertThat(presentation.properties()).extracting(java.util.Map.Entry::getKey)
                .containsExactlyInAnyOrderElementsOf(fields);
        var options = presentation.path(type == QuestionType.COMPLIANCE ? "statements" : "options");
        if (options.isArray()) {
            var bound = rc().execute(status -> liveContent.responseQuestion(fixture.session().revisionId(),
                    round.round().itemId()).orElseThrow());
            assertThat(options).extracting(option -> option.path("id").asText())
                    .containsExactlyElementsOf(bound.question().options().stream().map(o -> o.id().toString()).toList());
            for (var option : options) {
                assertThat(option.properties()).extracting(java.util.Map.Entry::getKey).containsExactlyInAnyOrder("id", "text");
                assertThat(option.path("text").asText()).isNotBlank();
            }
        }
        if (type == QuestionType.FILL_GAP) {
            assertThat(presentation.path("gaps")).isNotEmpty();
            for (var gap : presentation.path("gaps")) {
                assertThat(gap.properties()).extracting(java.util.Map.Entry::getKey).containsExactly("id");
            }
        }
        assertThat(count("live_round_responses")).isZero();
    }

    @Test void liveCurrentQuestionPinsThePublicationAndBoundsReadsAcrossQuizSizes() throws Exception {
        var small = liveAnswerFixture(1);
        authenticateLive("pub-response-first");
        var smallResult = new AtomicReference<MockHttpServletResponse>();
        int smallQueries = measure(() -> smallResult.set(currentQuestion(small.session(), small.open(), small.firstGrant().credential())));
        assertThat(smallResult.get().getStatus()).isEqualTo(200);
        assertThat(CountingSource.selectedQuestions.get()).isOne();
        authenticate(username);
        edit(small.firstQuestion(), "New revision text!");
        var large = liveAnswerFixture(22, small.firstQuestion());
        authenticateLive("pub-response-first");
        var largeResult = new AtomicReference<MockHttpServletResponse>();
        assertThat(measure(() -> largeResult.set(currentQuestion(large.session(), large.open(), large.firstGrant().credential()))))
                .isPositive().isEqualTo(smallQueries);
        assertThat(CountingSource.selectedQuestions.get()).isOne();
        assertThat(largeResult.get().getStatus()).isEqualTo(200);
        assertThat(largeResult.get().getContentAsByteArray()).hasSameSizeAs(smallResult.get().getContentAsByteArray());
        assertThat(json.readTree(largeResult.get().getContentAsByteArray()).path("questionText").asText())
                .isEqualTo("New revision text!");

        var unchanged = currentQuestion(small.session(), small.open(), small.firstGrant().credential());
        assertThat(unchanged.getContentAsByteArray()).isEqualTo(smallResult.get().getContentAsByteArray());
        assertThat(currentQuestion(small.session(), small.open(), large.firstGrant().credential()).getStatus()).isEqualTo(404);
        assertThat(currentQuestion(small.session(), small.open(), small.secondGrant().credential()).getStatus()).isEqualTo(404);
        authenticateLive(username);
        admission.revoke(quizId, small.session().id(), small.firstGrant().id());
        authenticateLive("pub-response-first");
        assertThat(currentQuestion(small.session(), small.open(), small.firstGrant().credential()).getStatus()).isEqualTo(404);
        membership.leave(large.session().id(), membershipCommand(), large.firstGrant().credential());
        assertThat(currentQuestion(large.session(), large.open(), large.firstGrant().credential()).getStatus()).isEqualTo(404);
    }

    @Test void liveCurrentQuestionStopsAtTheDeadlineEvenWhileTheJournalIsOpen() {
        var fixture = liveAnswerFixture(1);
        var session = fixture.session();
        var round = fixture.open();
        var grant = fixture.firstGrant().credential();
        authenticateLive("pub-response-first");
        var incompatible = new TransactionTemplate(transactions);
        incompatible.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        int incompatibleStatus = incompatible.execute(status -> currentQuestion(session, round, grant).getStatus());
        assertThat(incompatibleStatus).isEqualTo(503);
        assertThat(atLiveQuestionTime(round.round().openedAt().minusNanos(1000),
                () -> currentQuestion(session, round, grant).getStatus())).isEqualTo(404);
        assertThat(atLiveQuestionTime(round.round().openedAt(),
                () -> currentQuestion(session, round, grant).getStatus())).isEqualTo(200);
        var deadline = round.round().deadline();
        assertThat(atLiveQuestionTime(deadline.minusNanos(1000), () -> currentQuestion(session, round, grant).getStatus())).isEqualTo(200);
        assertThat(atLiveQuestionTime(deadline, () -> currentQuestion(session, round, grant).getStatus())).isEqualTo(404);
        assertThat(atLiveQuestionTime(deadline.plusNanos(1000), () -> currentQuestion(session, round, grant).getStatus())).isEqualTo(404);
        authenticateLive(username);
        assertThat(rounds.read(quizId, session.id()).phase()).isEqualTo(Phase.OPEN);
    }

    @Test void liveCurrentQuestionRejectsAnUncommittedOpeningInTheCallersReadCommittedTransaction() {
        var revision = service.publish(command(0, question(QuestionType.TRUE_FALSE, null))).publication().revision().id();
        authenticateLive(username);
        var lobby = responseEnabledLiveService().create(
                new LiveSessionService.Create(quizId, revision, UUID.randomUUID(), LiveSession.Settings.DEFAULT));
        var grant = invite(lobby, "pub-committed-question");
        authenticateLive("pub-committed-question");
        admission.join(lobby.id(), UUID.randomUUID(), grant.credential());
        authenticateLive(username);
        var session = live.start(new LiveSessionService.Start(quizId, lobby.id(), UUID.randomUUID(), 0));

        var provisional = rc().execute(transaction -> {
            var opened = rounds.openNext(roundCommand(session, 1));
            assertThat(opened.phase()).isEqualTo(Phase.OPEN);
            authenticateLive("pub-committed-question");
            try {
                var declined = currentQuestion(session, opened, grant.credential());
                assertThat(declined.getStatus()).isEqualTo(503);
                assertThat(new String(declined.getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8))
                        .doesNotContain("Synthetic question");
                return opened;
            } finally {
                transaction.setRollbackOnly();
            }
        });
        authenticateLive(username);
        assertThat(rounds.read(quizId, session.id()).phase()).isEqualTo(Phase.READY);
        assertThat(count("live_round_transitions")).isZero();
        authenticateLive("pub-committed-question");
        assertThat(currentQuestion(session, provisional, grant.credential()).getStatus()).isEqualTo(404);

        authenticateLive(username);
        var committed = rounds.openNext(roundCommand(session, 1));
        assertThat(committed.round().itemId()).isEqualTo(provisional.round().itemId());
        authenticateLive("pub-committed-question");
        assertThat(currentQuestion(session, committed, grant.credential()).getStatus()).isEqualTo(200);
    }

    @Test void liveCurrentQuestionFailsClosedForUnsupportedPresentation() {
        var fixture = liveAnswerFixture(1, null, QuestionType.ORDERING);
        authenticateLive("pub-response-first");
        var unsupported = currentQuestion(fixture.session(), fixture.open(), fixture.firstGrant().credential());
        assertThat(unsupported.getStatus()).isEqualTo(503);
    }

    @Test void liveCurrentQuestionReturnsAProblemWhenARenderableQuestionCannotBeRead() throws Exception {
        var fixture = liveAnswerFixture(1);
        authenticateLive("pub-response-first");
        var baseline = currentQuestion(fixture.session(), fixture.open(), fixture.firstGrant().credential());
        assertThat(baseline.getStatus()).isEqualTo(200);
        assertThat(json.readTree(baseline.getContentAsByteArray()).path("questionText").asText()).isEqualTo("Synthetic question");
        int previousFailures = CountingSource.failedQuestionReads.get();
        CountingSource.failQuestionRead = true;
        try {
            var unavailable = currentQuestion(fixture.session(), fixture.open(), fixture.firstGrant().credential());
            assertThat(unavailable.getStatus()).isEqualTo(503);
            assertThat(CountingSource.failedQuestionReads.get()).isEqualTo(previousFailures + 1);
            assertThat(unavailable.getContentAsString()).doesNotContain("Synthetic question");
        } finally {
            CountingSource.failQuestionRead = false;
        }
        var recovered = currentQuestion(fixture.session(), fixture.open(), fixture.firstGrant().credential());
        assertThat(recovered.getStatus()).isEqualTo(200);
        assertThat(recovered.getContentAsByteArray()).isEqualTo(baseline.getContentAsByteArray());
    }

    @Test void liveCurrentQuestionFillGapPresentationSuppliesTheIdAndTextAcceptedByTheResponseRoute() throws Exception {
        var request = new CreateQuestionRequest();
        request.setType(QuestionType.FILL_GAP);
        request.setDifficulty(Difficulty.EASY);
        request.setQuestionText("Complete the sentence");
        request.setQuizIds(List.of(quizId));
        request.setContent(json.readTree("""
                {"text":"The capital of France is {1}.","gaps":[{"id":1,"answer":"Paris"}],
                 "options":["Paris","Rome","Ottawa","Oslo","Lima","Tokyo","Cairo"]}
                """));
        UUID gapQuestion = authoring.createQuestion(username, request);
        var revision = service.publish(command(0, gapQuestion)).publication().revision().id();
        user("pub-response-first", false);
        user("pub-response-second", false);
        var fixture = liveAnswerSession(revision, gapQuestion, null);
        var session = fixture.session();
        var round = fixture.open();
        var grant = fixture.firstGrant().credential();
        authenticateLive("pub-response-first");
        var current = currentQuestion(session, round, grant);
        assertThat(current.getStatus()).isEqualTo(200);
        var question = json.readTree(current.getContentAsByteArray());
        int gapId = question.at("/content/gaps/0/id").intValue();
        String selectedText = question.at("/content/options/0/text").asText();
        assertThat(selectedText).isEqualTo("Paris").isNotEqualTo(question.at("/content/options/0/id").asText());
        var command = json.createObjectNode().put("commandId", UUID.randomUUID().toString())
                .put("roundNumber", question.path("roundNumber").intValue())
                .put("expectedRoundVersion", question.path("roundVersion").longValue())
                .put("itemId", question.path("itemId").asText());
        command.putObject("response").put("type", "FILL_GAP")
                .putArray("answers").addObject().put("gapId", gapId).put("answer", selectedText);
        var result = MockMvcBuilders.standaloneSetup(new LiveResponseController(liveResponses)).build()
                .perform(post("/api/v2/live/sessions/{sessionId}/responses", session.id())
                        .header("X-Live-Join-Grant", grant).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(command)))
                .andExpect(status().isOk()).andReturn().getResponse();
        String responseId = json.readTree(result.getContentAsByteArray()).path("responseId").asText();
        var accepted = json.readTree(sql.queryForObject("""
                SELECT normalized_response FROM live_round_responses WHERE id=UUID_TO_BIN(?)
                """, String.class, responseId));
        assertThat(accepted.at("/answers/0/gapId").intValue()).isEqualTo(gapId);
        assertThat(accepted.at("/answers/0/answer").asText()).isEqualTo(selectedText);
        var score = liveScoring.score(UUID.fromString(responseId)).orElseThrow();
        assertThat(score.earnedPoints()).isOne();
        assertThat(score.possiblePoints()).isOne();
        assertThat(sql.queryForObject("""
                SELECT earned_points FROM live_round_scores WHERE response_id=UUID_TO_BIN(?)
                """, Integer.class, responseId)).isOne();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void liveCurrentQuestionAndClosureSerializeOnTheSessionInBothOrders(boolean readFirst) throws Exception {
        var fixture = liveAnswerFixture(1);
        var session = fixture.session();
        var round = fixture.open();
        var peer = liveAnswerSession(session.revisionId(), fixture.firstQuestion(), null);
        var gate = new Gate();
        try (var workers = new TestWorkers()) {
            Callable<Integer> read = () -> {
                authenticateLive("pub-response-first");
                if (readFirst) CountingSource.questionBeforeCommit.set(gate);
                try {
                    return currentQuestion(session, round, fixture.firstGrant().credential()).getStatus();
                } finally {
                    CountingSource.questionBeforeCommit.remove();
                }
            };
            Callable<Phase> close = () -> {
                authenticateLive(username);
                return atLiveTime(round.round().openedAt(), () -> holdLiveCommit(
                        rounds.forceClose(roundCommand(session, round.version()), "Close during question read").phase(), !readFirst, gate));
            };
            try {
                if (readFirst) {
                    var reader = workers.executor.submit(read);
                    awaitLiveMembershipTestGate(gate.entered, 12);
                    assertThat(reader.isDone()).isFalse();
                    var closer = workers.executor.submit(close);
                    awaitLiveSessionRowWait("X", "S");
                    assertThat(closer.isDone()).isFalse();
                    authenticateLive(username);
                    assertThat(rounds.forceClose(roundCommand(peer.session(), peer.open().version()),
                            "Close independent session").phase()).isEqualTo(Phase.FINISHED);
                    assertThat(rounds.read(quizId, peer.session().id()).phase()).isEqualTo(Phase.FINISHED);
                    gate.release.countDown();
                    assertThat(reader.get(15, TimeUnit.SECONDS)).isEqualTo(200);
                    assertThat(closer.get(15, TimeUnit.SECONDS)).isEqualTo(Phase.FINISHED);
                } else {
                    var closer = workers.executor.submit(close);
                    awaitLiveMembershipTestGate(gate.entered, 12);
                    var reader = workers.executor.submit(read);
                    awaitLiveSessionRowWait("S", "X");
                    assertThat(reader.isDone()).isFalse();
                    gate.release.countDown();
                    assertThat(closer.get(15, TimeUnit.SECONDS)).isEqualTo(Phase.FINISHED);
                    assertThat(reader.get(15, TimeUnit.SECONDS)).isEqualTo(404);
                }
            } finally {
                gate.release.countDown();
            }
        }
        authenticateLive(username);
        assertThat(rounds.read(quizId, session.id()).phase()).isEqualTo(Phase.FINISHED);
    }

    private MockHttpServletResponse currentQuestion(LiveSession session, LiveRoundProgress round, String grant) {
        return currentQuestion(session, round.version(), round.round().itemId(), grant);
    }

    private MockHttpServletResponse currentQuestion(LiveSession session, long version, UUID item, String grant) {
        var mvc = MockMvcBuilders.standaloneSetup(new LiveCurrentQuestionController(liveQuestions))
                .setControllerAdvice(new LiveResumeErrorHandler()).build();
        try {
            return mvc.perform(get("/api/v2/live/sessions/{sessionId}/rounds/{roundVersion}/items/{itemId}",
                            session.id(), version, item).header("X-Live-Join-Grant", grant))
                    .andReturn().getResponse();
        } catch (Exception failure) {
            throw new AssertionError("Current Live question request failed", failure);
        }
    }

    private int atLiveQuestionTime(Instant time, java.util.function.IntSupplier request) {
        CountingSource.questionTime.set(time);
        try {
            return request.getAsInt();
        } finally {
            CountingSource.questionTime.remove();
        }
    }

    private static void rejectLiveResponse(Runnable action, LiveResponseException.Reason reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(LiveResponseException.class,
                failure -> assertThat(failure.reason()).isEqualTo(reason));
    }

    private record LiveAnswerFixture(LiveSession session, LiveRoundProgress open,
                                     LiveAdmissionService.IssuedGrant firstGrant, LiveAdmissionService.IssuedGrant secondGrant,
                                     UUID firstQuestion) { }

    @ParameterizedTest
    @ValueSource(strings = {"ACTIVE", "LEFT", "REMOVED"})
    void liveRoundEarlyCloseUsesCommittedMembershipAndKeepsTheOriginalResponse(String borisState) throws Exception {
        var fixture = liveEarlyCloseFixture();
        var open = fixture.open();
        UUID sessionId = open.sessionId();
        Instant at = open.round().openedAt().plusSeconds(5);
        var answer = liveAnswer(open, true);
        authenticateLive("pub-response-first");
        var receipt = atLiveTime(at, () -> liveResponses.submit(sessionId, answer, fixture.firstGrant().credential()));
        authenticateLive("pub-response-second");
        var boris = membership.reconnect(sessionId, fixture.secondGrant().credential());
        var firstEvent = outboxEventIds(sessionId);
        var early = roundCommand(fixture.session(), open.version());

        if (borisState.equals("LEFT")) {
            var request = new LiveMembershipController.LiveLeaveRequest(UUID.randomUUID(), boris.version());
            MockMvcBuilders.standaloneSetup(new LiveMembershipController(membership)).build()
                    .perform(post("/api/v2/live/sessions/{sessionId}/leave", sessionId)
                            .header("X-Live-Join-Grant", fixture.secondGrant().credential())
                            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(request)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("LEFT"))
                    .andExpect(jsonPath("$.membershipId").value(boris.membershipId().toString()));
        } else if (borisState.equals("REMOVED")) {
            authenticateLive(username);
            assertThat(membership.remove(quizId, sessionId, boris.membershipId(), membershipCommand()).state())
                    .isEqualTo(LiveMembershipEnd.REMOVED);
        }

        assertThat(sql.queryForObject("SELECT terminal_kind FROM live_memberships WHERE id=UUID_TO_BIN(?)",
                String.class, boris.membershipId().toString())).isEqualTo(borisState.equals("ACTIVE") ? null : borisState);
        authenticateLive(username);
        assertThat(restartedRounds().read(quizId, sessionId)).isEqualTo(open);
        assertThat(outboxEventIds(sessionId)).isEqualTo(firstEvent);
        if (borisState.equals("ACTIVE")) {
            // Connection loss writes nothing. A later committed answer makes the same close command eligible.
            rejectRound(() -> atLiveTime(at, () -> rounds.closeEarly(early)), LiveRoundException.Reason.ANSWERS_PENDING);
            assertThat(restartedRounds().read(quizId, sessionId)).isEqualTo(open);
            assertThat(roundFacts.receipt(sessionId, early.commandId())).isEmpty();
            assertThat(outboxEventIds(sessionId)).isEqualTo(firstEvent);
            acceptLiveAnswer(fixture, false, true, at.plusSeconds(1));
            authenticateLive(username);
        }

        Instant closeAt = at.plusSeconds(2);
        var closed = atLiveTime(closeAt, () -> rounds.closeEarly(early));
        assertThat(closed.phase()).isEqualTo(Phase.CLOSED);
        assertThat(closed.round().closedAt()).isEqualTo(closeAt);
        assertThat(restartedRounds().read(quizId, sessionId)).isEqualTo(closed);
        var events = outboxEventIds(sessionId);
        assertThat(events).hasSize(2).startsWith(firstEvent.get(0));
        assertThat(roundFacts.receipt(sessionId, early.commandId()).orElseThrow().operation())
                .isEqualTo(LiveRoundRepository.Operation.HOST_CLOSE_EARLY);
        assertThat(restartedRounds().closeEarly(early)).isEqualTo(closed);
        rejectRound(() -> rounds.forceClose(early, "Different command"), LiveRoundException.Reason.CONFLICT);
        assertThat(outboxEventIds(sessionId)).isEqualTo(events);
        authenticateLive("pub-response-first");
        assertThat(liveResponses.submit(sessionId, answer, fixture.firstGrant().credential())).isEqualTo(receipt);
        assertThat(count("live_round_responses")).isEqualTo(borisState.equals("ACTIVE") ? 2 : 1);
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, 0, 1})
    void liveRoundEarlyCloseAllowsAnEmptyWaitingSetBeforeButNotAtOrAfterDeadline(long microseconds) {
        var fixture = liveAnswerFixture(1, null, QuestionType.TRUE_FALSE, databaseTime().minusSeconds(120));
        var open = fixture.open();
        var early = roundCommand(fixture.session(), open.version());
        var at = open.round().deadline().plusNanos(microseconds * 1_000);
        authenticateLive("pub-response-first");
        membership.leave(open.sessionId(), membershipCommand(), fixture.firstGrant().credential());
        authenticateLive("pub-response-second");
        membership.leave(open.sessionId(), membershipCommand(), fixture.secondGrant().credential());
        authenticateLive(username);
        assertThat(endedMemberships()).isEqualTo(2);
        assertThat(count("live_round_responses")).isZero();
        assertThat(restartedRounds().read(quizId, open.sessionId())).isEqualTo(open);
        if (microseconds < 0) {
            var closed = atLiveTime(at, () -> rounds.closeEarly(early));
            assertThat(closed.phase()).isEqualTo(Phase.FINISHED);
            assertThat(closed.round().closedAt()).isEqualTo(at);
        } else {
            rejectRound(() -> atLiveTime(at, () -> rounds.closeEarly(early)), LiveRoundException.Reason.ROUND_DUE);
            assertThat(roundFacts.receipt(open.sessionId(), early.commandId())).isEmpty();
            var due = atLiveTime(at, () -> rounds.closeDue(roundCommand(fixture.session(), open.version())));
            assertThat(due.round().closedAt()).isEqualTo(open.round().deadline());
        }
        assertThat(outboxEventIds(open.sessionId())).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveRoundEarlyClosePreservesAnswersWhenResponseAndRemovalRace(boolean removalFirst) throws Exception {
        var fixture = liveEarlyCloseFixture();
        var open = fixture.open();
        Instant at = open.round().openedAt().plusSeconds(5);
        UUID vera = acceptLiveAnswer(fixture, true, true, at);
        authenticateLive("pub-response-second");
        UUID boris = membership.reconnect(open.sessionId(), fixture.secondGrant().credential()).membershipId();
        var command = membershipCommand();
        var answer = liveAnswer(open, false);
        Supplier<?> respond = () -> {
            authenticateLive("pub-response-second");
            return liveResponses.submit(open.sessionId(), answer, fixture.secondGrant().credential());
        };
        Supplier<?> remove = () -> {
            authenticateLive(username);
            return membership.remove(quizId, open.sessionId(), boris, command);
        };
        var outcomes = raceLiveRoundWrites(at, removalFirst ? remove : respond, at, removalFirst ? respond : remove,
                removalFirst ? "S" : "X", removalFirst ? "X" : "S");
        authenticateLive(username);
        var removal = membership.remove(quizId, open.sessionId(), boris, command);
        assertThat(removal.state()).isEqualTo(LiveMembershipEnd.REMOVED);
        if (removalFirst) {
            assertThat(outcomes).containsExactly(removal, LiveResponseException.Reason.NOT_FOUND);
        } else {
            assertThat(outcomes.get(1)).isEqualTo(removal);
            var accepted = (LiveResponseService.Acknowledgement) outcomes.get(0);
            assertThat(liveResponseIds(open.sessionId())).contains(accepted.responseId());
        }
        assertThat(restartedRounds().read(quizId, open.sessionId())).isEqualTo(open);
        var closed = atLiveTime(at.plusSeconds(1), () -> rounds.closeEarly(roundCommand(fixture.session(), open.version())));
        assertThat(restartedRounds().read(quizId, open.sessionId())).isEqualTo(closed);
        assertThat(liveResponseIds(open.sessionId())).hasSize(removalFirst ? 1 : 2).contains(vera);
        assertThat(outboxEventIds(open.sessionId())).hasSize(2);
    }

    @ParameterizedTest
    @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void liveRoundEarlyCloseAndOtherCloseCommandsSerialize(boolean earlyFirst, boolean due) throws Exception {
        var fixture = liveEarlyCloseFixture();
        var open = fixture.open();
        Instant earlyAt = open.round().deadline().minusNanos(1_000);
        UUID vera = acceptLiveAnswer(fixture, true, true, open.round().openedAt());
        UUID boris = acceptLiveAnswer(fixture, false, false, open.round().openedAt());
        var early = roundCommand(fixture.session(), open.version());
        var other = roundCommand(fixture.session(), open.version());
        Supplier<LiveRoundProgress> earlyClose = () -> {
            authenticateLive(username);
            return rounds.closeEarly(early);
        };
        Supplier<LiveRoundProgress> competingClose = () -> {
            authenticateLive(username);
            return due ? expiry.closeDue(open.sessionId(), other.commandId(), other.expectedVersion())
                    : rounds.forceClose(other, "End the round");
        };
        Instant competingAt = due ? open.round().deadline() : earlyAt;
        var outcomes = raceLiveRoundWrites(earlyFirst ? earlyAt : competingAt, earlyFirst ? earlyClose : competingClose,
                earlyFirst ? competingAt : earlyAt, earlyFirst ? competingClose : earlyClose, "X", "X");
        authenticateLive(username);
        var committed = restartedRounds().read(quizId, open.sessionId());
        assertThat(outcomes).containsExactly(committed, LiveRoundException.Reason.CONFLICT);
        assertThat(committed.phase()).isEqualTo(Phase.CLOSED);
        assertThat(committed.round().closedAt()).isEqualTo(earlyFirst ? earlyAt : competingAt);
        assertThat((earlyFirst ? earlyClose : competingClose).get()).isEqualTo(committed);
        assertThat(outboxEventIds(open.sessionId())).hasSize(2);
        assertThat(liveResponseIds(open.sessionId())).containsExactlyInAnyOrder(vera, boris);
    }

    @Test void liveRoundEarlyCloseWaitsForTheLastResponseToCommit() throws Exception {
        var fixture = liveEarlyCloseFixture();
        var open = fixture.open();
        var command = roundCommand(fixture.session(), open.version());
        Instant at = open.round().openedAt().plusSeconds(5);
        UUID vera = acceptLiveAnswer(fixture, true, true, at);
        var answer = liveAnswer(open, true);
        var outcomes = raceLiveRoundWrites(at, () -> {
            authenticateLive("pub-response-second");
            return liveResponses.submit(open.sessionId(), answer, fixture.secondGrant().credential());
        }, at, () -> {
            authenticateLive(username);
            return rounds.closeEarly(command);
        }, "X", "S");
        var borisReceipt = (LiveResponseService.Acknowledgement) outcomes.get(0);
        authenticateLive(username);
        var closed = restartedRounds().read(quizId, open.sessionId());
        assertThat(closed).isEqualTo(outcomes.get(1));
        assertThat(closed.phase()).isEqualTo(Phase.CLOSED);
        assertThat(liveResponseIds(open.sessionId())).containsExactlyInAnyOrder(vera, borisReceipt.responseId());
        assertThat(outboxEventIds(open.sessionId())).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveRoundEarlyCloseReconcilesCommittedAndRolledBackAcknowledgementLoss(boolean committed) {
        var fixture = liveEarlyCloseFixture();
        var open = fixture.open();
        var sessionId = open.sessionId();
        var at = open.round().openedAt().plusSeconds(5);
        var vera = acceptLiveAnswer(fixture, true, true, at);
        var boris = acceptLiveAnswer(fixture, false, true, at);
        var command = roundCommand(fixture.session(), open.version());
        var manager = new SafeJpaTransactionManager();
        manager.setEntityManagerFactory(entityManagers);
        manager.afterPropertiesSet();
        var fresh = restartedRounds(manager, clock, new SimpleMeterRegistry());
        var fault = new LiveCommitFault("""
                SELECT COUNT(*) FROM live_round_transitions t
                JOIN live_round_outbox_events e ON e.session_id=t.session_id AND e.round_version=t.state_version
                WHERE t.command_id=UUID_TO_BIN(?) AND t.operation='HOST_CLOSE_EARLY'
                """, command.commandId(), committed, new AtomicBoolean());
        authenticateLive(username);
        CountingSource.liveCommitFault.set(fault);
        CountingSource.questionTime.set(at);
        try {
            rejectRound(() -> fresh.closeEarly(command), LiveRoundException.Reason.UNAVAILABLE);
        } finally {
            CountingSource.questionTime.remove();
            CountingSource.liveCommitFault.remove();
        }
        assertThat(fault.reached()).isTrue();
        var events = outboxEventIds(sessionId);
        assertThat(events).hasSize(committed ? 2 : 1);
        var saved = restartedRounds().read(quizId, sessionId);
        assertThat(saved.phase()).isEqualTo(committed ? Phase.CLOSED : Phase.OPEN);
        assertThat(roundFacts.receipt(sessionId, command.commandId()).isPresent()).isEqualTo(committed);
        var retried = atLiveTime(at.plusSeconds(1), () -> rounds.closeEarly(command));
        assertThat(retried.round().closedAt()).isEqualTo(committed ? at : at.plusSeconds(1));
        assertThat(restartedRounds().closeEarly(command)).isEqualTo(retried);
        if (committed) assertThat(outboxEventIds(sessionId)).isEqualTo(events);
        assertThat(outboxEventIds(sessionId)).hasSize(2);
        assertThat(liveResponseIds(sessionId)).containsExactlyInAnyOrder(vera, boris);
    }

    @Test void liveRoundEarlyCloseJoinsCallerRollbackAndLetsASameRevisionPeerCommit() throws Exception {
        var fixture = liveEarlyCloseFixture();
        var open = fixture.open();
        var at = open.round().openedAt().plusSeconds(5);
        var vera = acceptLiveAnswer(fixture, true, true, at);
        var boris = acceptLiveAnswer(fixture, false, true, at);
        var peer = atLiveTime(open.round().openedAt(), () -> liveAnswerSession(fixture.session().revisionId(),
                fixture.firstQuestion(), databaseTime().plusSeconds(300)));
        var command = roundCommand(fixture.session(), open.version());
        authenticateLive(username);
        var openingEvents = outboxEventIds(open.sessionId());
        try (var workers = new TestWorkers()) {
            rc().executeWithoutResult(status -> {
                setLiveTime(at);
                try {
                    var closed = rounds.closeEarly(command);
                    assertThat(roundFacts.receipt(open.sessionId(), command.commandId()).orElseThrow().progress()).isEqualTo(closed);
                    assertThat(outboxEventIds(open.sessionId())).hasSize(2);
                    var committed = workers.executor.submit(() -> acceptLiveAnswer(peer, true, false, at));
                    assertThatCode(() -> {
                        UUID peerResponse = committed.get(10, TimeUnit.SECONDS);
                        assertThat(liveResponseIds(peer.open().sessionId())).containsExactly(peerResponse);
                        assertThat(workers.executor.submit(() -> outboxEventIds(open.sessionId())).get(10, TimeUnit.SECONDS))
                                .isEqualTo(openingEvents);
                    }).doesNotThrowAnyException();
                    status.setRollbackOnly();
                } finally {
                    sql.execute("SET timestamp = DEFAULT");
                }
            });
        }
        assertThat(restartedRounds().read(quizId, open.sessionId())).isEqualTo(open);
        assertThat(roundFacts.receipt(open.sessionId(), command.commandId())).isEmpty();
        assertThat(outboxEventIds(open.sessionId())).isEqualTo(openingEvents);
        assertThat(liveResponseIds(open.sessionId())).containsExactlyInAnyOrder(vera, boris);
        assertThat(atLiveTime(at, () -> rounds.closeEarly(command)).phase()).isEqualTo(Phase.CLOSED);
        String other = "pub-early-close-foreign";
        user(other, true);
        authenticateLive(other);
        rejectRound(() -> rounds.closeEarly(command), LiveRoundException.Reason.NOT_FOUND);
        sql.update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", ownerId.toString());
        authenticateLive(username);
        rejectRound(() -> rounds.closeEarly(command), LiveRoundException.Reason.NOT_FOUND);
        assertThat(outboxEventIds(open.sessionId())).hasSize(2);
        assertThat(liveResponseIds(open.sessionId())).containsExactlyInAnyOrder(vera, boris);
    }

    @Test void liveRoundEarlyCloseReadsOnlyItsOwnMembershipsAndCurrentRoundResponses() {
        var fixture = liveAnswerFixture(14, null, QuestionType.TRUE_FALSE, databaseTime().minusSeconds(120));
        var current = fixture.open();
        long small = 0;
        long large = 0;
        for (int number = 1; number <= 14; number++) {
            var opening = current;
            Instant at = opening.round().openedAt();
            if (number == 14) {
                authenticateLive(username);
                rejectRound(() -> atLiveTime(at, () -> rounds.closeEarly(roundCommand(fixture.session(), opening.version()))),
                        LiveRoundException.Reason.ANSWERS_PENDING);
            }
            var roundFixture = new LiveAnswerFixture(fixture.session(), opening, fixture.firstGrant(), fixture.secondGrant(),
                    fixture.firstQuestion());
            acceptLiveAnswer(roundFixture, true, true, at);
            acceptLiveAnswer(roundFixture, false, false, at);
            authenticateLive(username);
            var command = roundCommand(fixture.session(), opening.version());
            if (number == 1 || number == 14) {
                long rows = atLiveTime(at, () -> measureEarlyCloseReads(opening, command));
                if (number == 1) small = rows;
                else large = rows;
            } else {
                atLiveTime(at, () -> rounds.closeEarly(command));
            }
            if (number < 14) current = atLiveTime(at, () -> rounds.openNext(roundCommand(fixture.session(), opening.version() + 1)));
        }
        assertThat(liveResponseIds(fixture.session().id())).hasSize(28);
        assertThat(restartedRounds().read(quizId, fixture.session().id()).phase()).isEqualTo(Phase.FINISHED);
        System.out.printf("Live early close handler reads: 2 response rows %d, 28 response rows %d%n", small, large);
        assertThat(small).isPositive();
        assertThat(large).isLessThanOrEqualTo(small + 2);
    }

    private long measureEarlyCloseReads(LiveRoundProgress opening, LiveRoundService.Command command) {
        var queries = new ArrayList<String>();
        long before = liveHandlerReads();
        CountingSource.scoringReads.set(queries);
        try {
            assertThat(rounds.closeEarly(command).version()).isEqualTo(opening.version() + 1);
        } finally {
            CountingSource.scoringReads.remove();
        }
        long reads = liveHandlerReads() - before;
        assertThat(queries).hasSize(1);
        String plan = sql.queryForObject("EXPLAIN FORMAT=JSON " + queries.get(0), String.class,
                opening.sessionId().toString(), opening.version(), LocalDateTime.ofInstant(opening.round().openedAt(), ZoneOffset.UTC),
                opening.round().number(), opening.version(), opening.round().itemId().toString());
        assertThat(plan).containsAnyOf("\"key\": \"uq_live_membership_participant\"", "\"key\": \"uq_live_membership_session_id\"");
        assertThat(plan).containsAnyOf("\"key\": \"uq_live_response_round\"", "\"key\": \"fk_live_response_round\"");
        return reads;
    }

    private long liveHandlerReads() {
        return sql.queryForObject("""
                SELECT SUM(CAST(VARIABLE_VALUE AS UNSIGNED)) FROM performance_schema.session_status
                WHERE VARIABLE_NAME IN ('Handler_read_first','Handler_read_key','Handler_read_next',
                    'Handler_read_last','Handler_read_prev','Handler_read_rnd','Handler_read_rnd_next')
                """, Long.class);
    }

    @Test void liveRoundEarlyCloseMigrationPreservesEarlierWriterAndReceiptShapes() {
        var fixture = liveEarlyCloseFixture();
        var open = fixture.open();
        var due = roundCommand(fixture.session(), open.version());
        removeEarlyRoundClosureMigration();
        LiveRoundProgress closed;
        try {
            closed = atLiveTime(open.round().deadline(), () -> rounds.closeDue(due));
        } finally {
            assertThat(flyway.migrate().migrationsExecuted).isEqualTo(4);
        }
        assertThat(restartedRounds().closeDue(due)).isEqualTo(closed);
        var next = atLiveTime(closed.round().closedAt(), () -> rounds.openNext(roundCommand(fixture.session(), closed.version())));
        assertThat(atLiveTime(next.round().openedAt(),
                () -> rounds.forceClose(roundCommand(fixture.session(), next.version()), "Legacy close shape")).phase())
                .isEqualTo(Phase.FINISHED);
        assertThat(outboxEventIds(open.sessionId())).hasSize(4);
    }

    private List<Object> raceLiveRoundWrites(Instant firstAt, Supplier<?> first, Instant secondAt, Supplier<?> second,
                                             String requestedMode, String heldMode) throws Exception {
        var gate = new Gate();
        try (var workers = new TestWorkers()) {
            var winner = workers.executor.submit(() -> atLiveTime(firstAt, () -> holdLiveCommit(first.get(), true, gate)));
            try {
                awaitLiveMembershipTestGate(gate.entered, 12);
                var contender = workers.executor.submit(() -> {
                    try { return atLiveTime(secondAt, second::get); }
                    catch (LiveRoundException failure) { return failure.reason(); }
                    catch (LiveResponseException failure) { return failure.reason(); }
                });
                awaitLiveSessionRowWait(requestedMode, heldMode);
                assertThat(count("live_round_transitions")).isOne();
                assertThat(count("live_round_outbox_events")).isOne();
                gate.release.countDown();
                return List.of(winner.get(15, TimeUnit.SECONDS), contender.get(15, TimeUnit.SECONDS));
            } finally {
                gate.release.countDown();
            }
        }
    }

    private LiveAnswerFixture liveEarlyCloseFixture() {
        return liveAnswerFixture(2, null, QuestionType.TRUE_FALSE, databaseTime().minusSeconds(120));
    }

    private List<UUID> liveResponseIds(UUID sessionId) {
        return sql.queryForList("SELECT BIN_TO_UUID(id) FROM live_round_responses WHERE session_id=UUID_TO_BIN(?)",
                String.class, sessionId.toString()).stream().map(UUID::fromString).toList();
    }

    @Test void liveRoundsHostAndSystemRaceOnTheSameDueRoundAndPreserveItsDeadline() throws Exception {
        var session = startedLiveRoundSession();
        var opened = rounds.openNext(roundCommand(session, 1));
        var due = opened.round().deadline();
        var systemId = UUID.randomUUID();
        var host = roundCommand(session, opened.version());
        rejectRound(() -> atLiveTime(due.minusNanos(1_000),
                () -> expiry.closeDue(session.id(), systemId, opened.version())), LiveRoundException.Reason.NOT_DUE);
        assertThat(count("live_round_transitions")).isOne();

        faults.roundLockContenders = new CyclicBarrier(2);
        try (var workers = new TestWorkers()) {
            var hostResult = workers.executor.submit(() -> {
                authenticateLive(username);
                try { return roundOutcome(() -> atLiveTime(due.plusSeconds(7), () -> rounds.closeDue(host))); }
                finally { SecurityContextHolder.clearContext(); }
            });
            var systemResult = workers.executor.submit(() -> roundOutcome(() -> atLiveTime(due.plusSeconds(7),
                    () -> expiry.closeDue(session.id(), systemId, opened.version()))));
            Object fromHost = hostResult.get(25, TimeUnit.SECONDS);
            Object fromSystem = systemResult.get(25, TimeUnit.SECONDS);
            faults.roundLockContenders = null;
            var actual = restartedRounds().read(quizId, session.id());
            assertThat(List.of(fromHost, fromSystem)).containsExactlyInAnyOrder(actual, LiveRoundException.Reason.CONFLICT);
            assertThat(actual.version()).isEqualTo(3);
            assertThat(actual.phase()).isEqualTo(Phase.FINISHED);
            assertThat(actual.round().closedAt()).isEqualTo(due);
            if (fromHost instanceof LiveRoundProgress) {
                assertThat(restartedRounds().closeDue(host)).isEqualTo(actual);
            } else {
                assertThat(restartedRounds().closeDue(session.id(), systemId, opened.version())).isEqualTo(actual);
            }
            assertThat(count("live_round_transitions")).isEqualTo(2);
            assertThat(faults.roundLockAttempts.get()).isEqualTo(2);
        } finally {
            faults.roundLockContenders = null;
        }
    }

    @Test void liveRecoveryRebuildsAnOlderOpenRoundAndProjectsOnlyCommittedOwnEvidence() {
        var fixture = liveAnswerFixture(2, null, QuestionType.TRUE_FALSE, databaseTime().minusSeconds(120));
        var open = fixture.open();
        UUID sessionId = open.sessionId();
        Instant deadline = open.round().deadline();
        UUID nextItem = revisionItemIds(fixture.session().revisionId()).get(1);
        String firstGrant = fixture.firstGrant().credential();
        String secondGrant = fixture.secondGrant().credential();
        var answer = liveAnswer(open, true);
        authenticateLive("pub-response-first");
        var before = roundSnapshots.read(sessionId, firstGrant);
        assertThat(before).isEqualTo(new LiveRoundSnapshotSource.Snapshot(1, open.version(), Phase.OPEN,
                new LiveRoundSnapshotSource.VisibleRound(1, open.round().itemId(), open.round().openedAt(),
                        deadline, null, false)));
        rc().executeWithoutResult(status -> {
            atLiveTime(open.round().openedAt(), () -> liveResponses.submit(sessionId, answer, firstGrant));
            assertThat(count("live_round_responses")).isOne();
            status.setRollbackOnly();
        });
        assertThat(roundSnapshots.read(sessionId, firstGrant)).isEqualTo(before);
        assertThat(atLiveTime(open.round().openedAt(), () -> liveResponses.submit(sessionId, answer, firstGrant)))
                .isNotNull();

        // An existing V162 session has authoritative transition rows and initially empty V163 work columns.
        sql.update("""
                UPDATE live_sessions SET recovery_round_version=NULL, recovery_deadline=NULL, recovery_command_id=NULL
                WHERE id=UUID_TO_BIN(?)
                """, sessionId.toString());
        var batch = liveRecovery.runBatch(5, null);
        assertThat(batch.indexed()).isOne();
        assertThat(batch.closed()).isOne();
        assertThat(batch.failed()).isZero();
        assertThat(count("live_round_responses")).isOne();

        var restarted = beans.createBean(LiveRoundSnapshotSourceImpl.class);
        var after = restarted.read(sessionId, firstGrant);
        assertThat(after).isEqualTo(new LiveRoundSnapshotSource.Snapshot(1, open.version() + 1, Phase.CLOSED,
                new LiveRoundSnapshotSource.VisibleRound(1, null, open.round().openedAt(), deadline, deadline, true)));
        assertThat(json.copy().findAndRegisterModules().valueToTree(after).toString())
                .doesNotContain(nextItem.toString(), "correctAnswer", "normalizedResponse", "credential", "auditReason");

        authenticateLive("pub-response-second");
        assertThat(restarted.read(sessionId, secondGrant).round().answered()).isFalse();
        assertThatThrownBy(() -> restarted.read(sessionId, firstGrant))
                .isInstanceOfSatisfying(LiveAdmissionException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(LiveAdmissionException.Reason.NOT_FOUND));
        assertThatThrownBy(() -> restarted.read(UUID.randomUUID(), secondGrant))
                .isInstanceOfSatisfying(LiveAdmissionException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(LiveAdmissionException.Reason.NOT_FOUND));

        authenticateLive(username);
        var nextOpening = databaseTime().plusSeconds(120);
        assertThat(atLiveTime(nextOpening, () ->
                rounds.openNext(roundCommand(fixture.session(), after.roundVersion()))).round().itemId()).isEqualTo(nextItem);
        // Reintroducing an older index entry or retrying after a restart cannot move the source backwards.
        sql.update("""
                UPDATE live_sessions SET recovery_round_version=?, recovery_deadline=?, recovery_command_id=UUID_TO_BIN(?)
                WHERE id=UUID_TO_BIN(?)
                """, open.version(), java.time.LocalDateTime.ofInstant(deadline, ZoneOffset.UTC),
                UUID.randomUUID().toString(), sessionId.toString());
        var reconciled = beans.createBean(LiveRoundRecoveryServiceImpl.class).runBatch(5, null);
        assertThat(reconciled.indexed()).isOne();
        assertThat(reconciled.closed()).isZero();
        authenticateLive("pub-response-first");
        var next = restarted.read(sessionId, firstGrant);
        assertThat(next.roundVersion()).isEqualTo(after.roundVersion() + 1);
        assertThat(next.round().openItemId()).isEqualTo(nextItem);
        assertThat(next.round().answered()).isFalse();
        assertThat(next.round().openedAt()).isEqualTo(nextOpening);
        assertThat(count("live_round_transitions")).isEqualTo(3);
        assertThat(dueRounds(5)).isEmpty();
    }

    @Test void liveRecoveryCompetingWorkersPersistExactlyOneClose() throws Exception {
        var revision = prepareLiveCreate().revisionId();
        var opened = atLiveTime(databaseTime().minusSeconds(120), () -> {
            var session = startLiveRoundSession(revision);
            return rounds.openNext(roundCommand(session, 1));
        });
        var work = dueRounds(1).get(0);
        faults.liveOperation = "tryLockForRoundRecovery";
        faults.liveContenders = new CyclicBarrier(2);
        try (var workers = new TestWorkers()) {
            var first = workers.executor.submit(() -> liveRecovery.runBatch(5, null));
            var second = workers.executor.submit(() -> liveRecovery.runBatch(5, null));
            var firstResult = first.get(25, TimeUnit.SECONDS);
            var secondResult = second.get(25, TimeUnit.SECONDS);
            assertThat(firstResult.failed() + secondResult.failed()).isZero();
            assertThat(firstResult.closed() + secondResult.closed()).isOne();
        } finally {
            faults.liveContenders = null;
        }
        var closed = restartedRounds().read(quizId, opened.sessionId());
        assertThat(closed.phase()).isEqualTo(Phase.FINISHED);
        assertThat(closed.version()).isEqualTo(opened.version() + 1);
        assertThat(closed.round().closedAt()).isEqualTo(opened.round().deadline());
        assertThat(roundFacts.receipt(opened.sessionId(), work.commandId())).get()
                .extracting(Transition::progress).isEqualTo(closed);
        assertThat(dueRounds(5)).isEmpty();
        assertThat(count("live_round_transitions")).isEqualTo(2);
    }

    @Test void liveRecoveryAndSnapshotRejectUnknownTransitionFormatUntilTheFactIsReadable() {
        var fixture = liveAnswerFixture(2, null, QuestionType.TRUE_FALSE, databaseTime().minusSeconds(120));
        var open = fixture.open();
        String sessionId = open.sessionId().toString();
        String credential = fixture.firstGrant().credential();
        authenticateLive("pub-response-first");
        assertThat(roundSnapshots.read(open.sessionId(), credential).phase()).isEqualTo(Phase.OPEN);
        String cursor = liveResume.participant(open.sessionId(), credential, null).cursor().token();
        var incompatible = metrics.counter("quizmaker.live.resume.read", "outcome", "unsupported_transition_version", "format", "1");
        var unavailable = metrics.counter("quizmaker.live.resume.read", "outcome", "unavailable", "format", "1");
        double incompatibleBefore = incompatible.count();
        double unavailableBefore = unavailable.count();
        sql.execute("ALTER TABLE live_round_transitions ALTER CHECK ck_live_round_version NOT ENFORCED");
        try {
            assertThat(sql.update("UPDATE live_round_transitions SET event_version=2 WHERE session_id=UUID_TO_BIN(?)",
                    sessionId)).isOne();
            assertThatThrownBy(() -> roundSnapshots.read(open.sessionId(), credential))
                    .isInstanceOfSatisfying(LiveAdmissionException.class,
                            failure -> assertThat(failure.reason()).isEqualTo(LiveAdmissionException.Reason.UNAVAILABLE));
            rejectAdmission(() -> liveResume.participant(open.sessionId(), credential, cursor),
                    LiveAdmissionException.Reason.UNAVAILABLE);
            assertThat(incompatible.count()).isEqualTo(incompatibleBefore + 1);
            assertThat(unavailable.count()).isEqualTo(unavailableBefore);
            assertThat(liveRecovery.runBatch(5, null).failed()).isOne();
            assertThat(count("live_round_transitions")).isOne();
            assertThat(dueRounds(5)).hasSize(1);
        } finally {
            sql.update("UPDATE live_round_transitions SET event_version=1 WHERE session_id=UUID_TO_BIN(?)", sessionId);
            sql.execute("ALTER TABLE live_round_transitions ALTER CHECK ck_live_round_version ENFORCED");
        }
        assertThat(liveRecovery.runBatch(5, null).closed()).isOne();
        assertThat(roundSnapshots.read(open.sessionId(), credential).phase()).isEqualTo(Phase.CLOSED);
        assertThat(liveResume.participant(open.sessionId(), credential, cursor).snapshot().phase()).isEqualTo(Phase.CLOSED);
    }

    @Test void liveRecoverySkipsAHostCloseInFlightAndCompletesAnIndependentSession() throws Exception {
        var revision = prepareLiveCreate().revisionId();
        var sessions = atLiveTime(databaseTime().minusSeconds(120), () -> {
            var first = startLiveRoundSession(revision);
            var second = startLiveRoundSession(first.revisionId());
            rounds.openNext(roundCommand(first, 1));
            rounds.openNext(roundCommand(second, 1));
            return List.of(first, second);
        });
        var held = sessions.get(0);
        var independent = sessions.get(1);
        try (var workers = new TestWorkers()) {
            rc().executeWithoutResult(status -> {
                assertThat(rounds.closeDue(roundCommand(held, 2)).phase()).isEqualTo(Phase.FINISHED);
                var peer = workers.executor.submit(() -> liveRecovery.runBatch(5, null));
                assertThatCode(() -> {
                    var result = peer.get(15, TimeUnit.SECONDS);
                    assertThat(result.deferred()).isOne();
                    assertThat(result.closed()).isOne();
                    assertThat(result.failed()).isZero();
                    assertThat(rounds.read(quizId, independent.id()).phase()).isEqualTo(Phase.FINISHED);
                }).doesNotThrowAnyException();
            });
        }
        assertThat(rounds.read(quizId, held.id()).phase()).isEqualTo(Phase.FINISHED);
        assertThat(count("live_round_transitions")).isEqualTo(4);
        assertThat(liveRecovery.runBatch(5, null).closed()).isZero();
    }

    @Test void liveRecoveryRollbackKeepsTheSameCommandAndAFailedCandidateDoesNotStarveItsPeer() {
        var revision = prepareLiveCreate().revisionId();
        var opened = atLiveTime(databaseTime().minusSeconds(120), () -> {
            var first = startLiveRoundSession(revision);
            var second = startLiveRoundSession(first.revisionId());
            return List.of(rounds.openNext(roundCommand(first, 1)), rounds.openNext(roundCommand(second, 1)));
        });
        var before = dueRounds(5);
        faults.failRoundAppend = true;
        var failed = liveRecovery.runBatch(1, null);
        assertThat(faults.reached.get()).isTrue();
        assertThat(failed.failed()).isOne();
        assertThat(failed.closed()).isZero();
        assertThat(dueRounds(5)).isEqualTo(before);
        assertThat(count("live_round_transitions")).isEqualTo(2);

        faults.failRoundAppend = false;
        assertThat(liveRecovery.runBatch(1, failed.next()).closed()).isOne();
        var restarted = beans.createBean(LiveRoundRecoveryServiceImpl.class);
        assertThat(restarted.runBatch(1, null).closed()).isOne();
        assertThat(dueRounds(5)).isEmpty();
        assertThat(count("live_round_transitions")).isEqualTo(4);
        for (var round : opened) {
            var original = before.stream().filter(work -> work.position().sessionId().equals(round.sessionId()))
                    .findFirst().orElseThrow();
            assertThat(roundFacts.receipt(round.sessionId(), original.commandId())).get()
                    .extracting(receipt -> receipt.progress().round().closedAt()).isEqualTo(round.round().deadline());
        }
    }

    @Test void liveRecoveryRevisitsABusyRoundEvenWhileLaterDueWorkKeepsArriving() throws Exception {
        var revision = prepareLiveCreate().revisionId();
        Instant start = databaseTime().minusSeconds(300);
        var first = openHistoricalLiveRound(revision, start);
        var sweepEnd = openHistoricalLiveRound(revision, start.plusSeconds(1));
        LiveRoundRecovery.Batch skipped;
        try (var workers = new TestWorkers(); var holder = dataSource.getConnection();
             var query = holder.prepareStatement("SELECT id FROM live_sessions WHERE id=UUID_TO_BIN(?) FOR UPDATE")) {
            holder.setAutoCommit(false);
            query.setString(1, first.sessionId().toString());
            try (var row = query.executeQuery()) {
                assertThat(row.next()).isTrue();
                skipped = workers.executor.submit(() -> liveRecovery.runBatch(1, null)).get(15, TimeUnit.SECONDS);
                assertThat(skipped.deferred()).isOne();
                assertThat(skipped.closed()).isZero();
            } finally {
                holder.rollback();
            }
        }

        var later = openHistoricalLiveRound(revision, start.plusSeconds(2));
        var finishedSweep = liveRecovery.runBatch(1, skipped.next());
        assertThat(finishedSweep.closed()).isOne();
        assertThat(roundFacts.latest(sweepEnd.sessionId()).orElseThrow().progress().phase()).isEqualTo(Phase.FINISHED);
        assertThat(roundFacts.latest(later.sessionId()).orElseThrow().progress().phase()).isEqualTo(Phase.OPEN);

        openHistoricalLiveRound(revision, start.plusSeconds(3));
        assertThat(liveRecovery.runBatch(1, finishedSweep.next()).closed()).isOne();
        var recovered = roundFacts.latest(first.sessionId()).orElseThrow().progress();
        assertThat(recovered.phase()).isEqualTo(Phase.FINISHED);
        assertThat(recovered.round().closedAt()).isEqualTo(first.round().deadline());
    }

    @Test void liveRecoveryRepairsTheClosedIndexWhenAnOlderWriterOpensTheNextRound() {
        Instant start = databaseTime().minusSeconds(220);
        var fixture = liveAnswerFixture(2, null, QuestionType.TRUE_FALSE, start);
        var session = fixture.session();
        var closed = atLiveTime(start.plusSeconds(35),
                () -> rounds.closeDue(roundCommand(session, fixture.open().version())));
        var olderWriterRepository = new JdbcLiveRoundRepository(sql) {
            @Override
            public void indexRecovery(UUID sessionId, long version, Instant deadline) {
                // The V160 transition writer appends the fact without the V163 index write.
            }
        };
        var olderWriter = new LiveRoundServiceImpl(liveContent,
                new JdbcLiveSessionRepository(new NamedParameterJdbcTemplate(dataSource), recoveryGuard),
                olderWriterRepository, liveOutbox, transactions, clock, metrics);
        var next = atLiveTime(start.plusSeconds(40), () -> olderWriter.openNext(roundCommand(session, closed.version())));
        assertThat(next.phase()).isEqualTo(Phase.OPEN);
        assertThat(next.round().deadline()).isBefore(databaseTime());
        assertThat(dueRounds(5)).isEmpty();

        var batch = liveRecovery.runBatch(5, null);
        assertThat(batch.indexed()).isOne();
        assertThat(batch.closed()).isOne();
        assertThat(batch.failed()).isZero();
        var recovered = roundFacts.latest(session.id()).orElseThrow().progress();
        assertThat(recovered.phase()).isEqualTo(Phase.FINISHED);
        assertThat(recovered.round().closedAt()).isEqualTo(next.round().deadline());
        assertThat(count("live_round_transitions")).isEqualTo(4);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveRecoveryRepairsADeadlineEvenWhenTheIndexedVersionAlreadyMatches(boolean futureDeadline) {
        var revision = prepareLiveCreate().revisionId();
        var opened = openHistoricalLiveRound(revision, databaseTime().minusSeconds(120));
        var originalWork = dueRounds(1).get(0);
        String sessionId = opened.sessionId().toString();
        java.time.LocalDateTime damaged = futureDeadline
                ? java.time.LocalDateTime.ofInstant(databaseTime().plusSeconds(86_400), ZoneOffset.UTC) : null;
        assertThat(sql.update("""
                UPDATE live_sessions SET recovery_deadline=?,
                    recovery_command_id=IF(CAST(? AS DATETIME(6)) IS NULL, NULL, recovery_command_id)
                WHERE id=UUID_TO_BIN(?) AND recovery_round_version=?
                """, damaged, damaged, sessionId, opened.version())).isOne();
        assertThat(dueRounds(5)).isEmpty();
        assertThat(roundFacts.latest(opened.sessionId()).orElseThrow().progress()).isEqualTo(opened);

        var result = liveRecovery.runBatch(5, null);
        assertThat(result.indexed()).isOne();
        assertThat(result.closed()).isOne();
        assertThat(result.failed()).isZero();
        var recovered = roundFacts.latest(opened.sessionId()).orElseThrow();
        assertThat(recovered.progress().phase()).isEqualTo(Phase.FINISHED);
        assertThat(recovered.progress().version()).isEqualTo(opened.version() + 1);
        assertThat(recovered.progress().round().closedAt()).isEqualTo(opened.round().deadline());
        if (futureDeadline) assertThat(recovered.commandId()).isEqualTo(originalWork.commandId());
        assertThat(liveRecovery.runBatch(5, result.next()).indexed()).isZero();
        assertThat(count("live_round_transitions")).isEqualTo(2);
    }

    @Test void liveRecoveryClearsASpuriousDeadlineWhenTheIndexedRoundIsAlreadyFinished() {
        var revision = prepareLiveCreate().revisionId();
        var opened = openHistoricalLiveRound(revision, databaseTime().minusSeconds(120));
        var command = new LiveRoundService.Command(quizId, opened.sessionId(), UUID.randomUUID(), opened.version());
        var closed = rounds.closeDue(command);
        assertThat(closed.phase()).isEqualTo(Phase.FINISHED);
        String sessionId = opened.sessionId().toString();
        assertThat(sql.update("""
                UPDATE live_sessions SET recovery_deadline=UTC_TIMESTAMP(6)+INTERVAL 1 DAY,
                    recovery_command_id=UUID_TO_BIN(?)
                WHERE id=UUID_TO_BIN(?) AND recovery_round_version=?
                """, UUID.randomUUID().toString(), sessionId, closed.version())).isOne();

        var result = liveRecovery.runBatch(5, null);
        assertThat(result.indexed()).isOne();
        assertThat(result.closed()).isZero();
        assertThat(result.failed()).isZero();
        assertThat(sql.queryForObject("""
                SELECT recovery_deadline IS NULL AND recovery_command_id IS NULL
                FROM live_sessions WHERE id=UUID_TO_BIN(?)
                """, Boolean.class, sessionId)).isTrue();
        assertThat(roundFacts.latest(opened.sessionId()).orElseThrow().progress()).isEqualTo(closed);
        assertThat(count("live_round_transitions")).isEqualTo(2);
    }

    @Test void liveSnapshotHidesTheMissedRoundAndShowsTheRoundThatOpensAtAdmission() {
        var revision = service.publish(command(0, question(QuestionType.TRUE_FALSE, null),
                question(QuestionType.TRUE_FALSE, null))).publication().revision().id();
        String participant = "pub-late-snapshot";
        UUID participantId = user(participant, false);
        Instant start = databaseTime().minusSeconds(120);
        authenticateLive(username);
        var session = atLiveTime(start, () -> responseEnabledLiveService().create(
                new LiveSessionService.Create(quizId, revision, UUID.randomUUID(), LiveSession.Settings.DEFAULT)));
        var expiryAt = databaseTime().plusSeconds(300);
        var grant = atLiveTime(start, () -> admission.issue(quizId, session.id(), participant, expiryAt));
        var first = atLiveTime(start, () -> {
            live.start(new LiveSessionService.Start(quizId, session.id(), UUID.randomUUID(), 0));
            return rounds.openNext(roundCommand(session, 1));
        });
        var admittedAt = first.round().openedAt().plusSeconds(10);
        var admissionFacts = beans.getBean(LiveAdmissionRepository.class);
        atLiveTime(admittedAt, () -> {
            // Exercise a retained timestamp-only membership independently of the versioned writer.
            admissionFacts.lockLobby(session.id(), LiveAdmissionRepository.LobbyLock.EXCLUSIVE).orElseThrow();
            admissionFacts.insertMembership(session.id(), participantId,
                    new LiveAdmissionRepository.Receipt(UUID.randomUUID(), grant.id(), UUID.randomUUID(),
                            new LiveRoundEligibility(admittedAt, null), LiveAdmissionRepository.Receipt.ADMITTED_VERSION, null));
            return null;
        });
        authenticateLive(participant);
        assertThat(roundSnapshots.read(session.id(), grant.credential()))
                .isEqualTo(new LiveRoundSnapshotSource.Snapshot(1, first.version(), Phase.OPEN, null));
        var missed = liveResume.participant(session.id(), grant.credential(), null);
        assertThat(missed.snapshot().round()).isNull();
        rejectLiveResponse(() -> atLiveTime(admittedAt,
                () -> liveResponses.submit(session.id(), liveAnswer(first, true), grant.credential())),
                LiveResponseException.Reason.WINDOW_CLOSED);

        authenticateLive(username);
        var closed = atLiveTime(admittedAt, () -> rounds.forceClose(roundCommand(session, first.version()), "End round"));
        authenticateLive(participant);
        assertThat(roundSnapshots.read(session.id(), grant.credential()))
                .isEqualTo(new LiveRoundSnapshotSource.Snapshot(1, closed.version(), Phase.CLOSED, null));

        authenticateLive(username);
        var next = atLiveTime(admittedAt, () -> rounds.openNext(roundCommand(session, closed.version())));
        assertThat(next.round().openedAt()).isEqualTo(admittedAt);
        authenticateLive(participant);
        var beforeAnswer = roundSnapshots.read(session.id(), grant.credential());
        assertThat(beforeAnswer.round()).isNotNull();
        assertThat(beforeAnswer.round().openItemId()).isEqualTo(next.round().itemId());
        assertThat(beforeAnswer.round().answered()).isFalse();
        var resumed = liveResume.participant(session.id(), grant.credential(), missed.cursor().token());
        assertThat(resumed.events()).extracting(LiveEventTransport.Event::sequence).containsExactly(closed.version(), next.version());
        assertThat(resumed.snapshot().round().openItemId()).isEqualTo(next.round().itemId());
        atLiveTime(admittedAt, () -> liveResponses.submit(session.id(), liveAnswer(next, true), grant.credential()));
        assertThat(roundSnapshots.read(session.id(), grant.credential()).round().answered()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void liveLateAdmissionFollowsTheCommittedOpeningOrderAtTheSameMicrosecond(boolean joinFirst) throws Exception {
        var publication = service.publish(command(0, question(QuestionType.TRUE_FALSE, null),
                question(QuestionType.TRUE_FALSE, null))).publication();
        var revision = publication.revision().id();
        var futureItem = service.read(quizId, revision).content().items().get(1).id();
        authenticateLive(username);
        var settings = new LiveSession.Settings(3, 30, StandingsPolicy.END_OF_ROUND);
        var session = responseEnabledLiveService().create(
                new LiveSessionService.Create(quizId, revision, UUID.randomUUID(), settings));
        var otherSession = live.create(new LiveSessionService.Create(quizId, revision, UUID.randomUUID(), settings));
        var grant = invite(session, "pub-late");
        var retainedGrant = invite(session, "pub-retained");
        var peerGrant = invite(otherSession, "pub-peer");
        UUID retainedCommand = UUID.randomUUID();
        authenticateLive("pub-retained");
        var retained = admission.join(session.id(), retainedCommand, retainedGrant.credential());
        removeAdmissionRoundVersionMigration();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(5);
        assertThat(admittedRoundVersion(retained.id())).isNull();
        authenticateLive(username);
        live.start(new LiveSessionService.Start(quizId, session.id(), UUID.randomUUID(), 0));
        live.start(new LiveSessionService.Start(quizId, otherSession.id(), UUID.randomUUID(), 0));
        assertThat(rounds.read(quizId, session.id()).phase()).isEqualTo(Phase.READY);
        var standingsFacts = beans.getBean(LiveStandingsRepository.class);
        int membershipReadCount = measure(() -> assertThat(standingsFacts.members(session.id())).hasSize(1));

        Instant sameMicrosecond = databaseTime().plusNanos(123_000);
        UUID joinCommand = UUID.randomUUID();
        var gate = new Gate();
        LiveAdmissionService.Membership joined;
        LiveRoundProgress first;
        try (var workers = new TestWorkers()) {
            Callable<LiveAdmissionService.Membership> join = () -> {
                authenticateLive("pub-late");
                return atLiveTime(sameMicrosecond, () -> holdLiveCommit(
                        admission.join(session.id(), joinCommand, grant.credential()), joinFirst, gate));
            };
            Callable<LiveRoundProgress> open = () -> {
                authenticateLive(username);
                return atLiveTime(sameMicrosecond, () -> holdLiveCommit(
                        rounds.openNext(roundCommand(session, 1)), !joinFirst, gate));
            };
            try {
                java.util.concurrent.Future<LiveAdmissionService.Membership> joinWriter;
                java.util.concurrent.Future<LiveRoundProgress> openWriter;
                if (joinFirst) {
                    joinWriter = workers.executor.submit(join);
                    awaitLiveMembershipTestGate(gate.entered, 12);
                    openWriter = workers.executor.submit(open);
                } else {
                    openWriter = workers.executor.submit(open);
                    awaitLiveMembershipTestGate(gate.entered, 12);
                    joinWriter = workers.executor.submit(join);
                }
                awaitLiveSessionRowWait("X", "X");
                assertThat((joinFirst ? openWriter : joinWriter).isDone()).isFalse();
                assertThat(count("live_round_transitions")).isZero();
                assertThat(count("live_memberships")).isOne();
                authenticateLive("pub-peer");
                var independent = admission.join(otherSession.id(), UUID.randomUUID(), peerGrant.credential());
                assertThat(admittedRoundVersion(independent.id())).isEqualTo(1);
                gate.release.countDown();
                joined = joinWriter.get(15, TimeUnit.SECONDS);
                first = openWriter.get(15, TimeUnit.SECONDS);
            } finally {
                gate.release.countDown();
            }
        }
        assertThat(joined.admittedAt()).isEqualTo(sameMicrosecond);
        assertThat(first.round().openedAt()).isEqualTo(sameMicrosecond);
        assertThat(first.version()).isEqualTo(2);
        assertThat(admittedRoundVersion(joined.id())).isEqualTo(joinFirst ? 1L : 2L);
        assertThat(count("live_memberships")).isEqualTo(3);
        assertThat(measure(() -> assertThat(standingsFacts.members(session.id())).hasSize(2)))
                .isPositive().isEqualTo(membershipReadCount);

        var earlyClose = roundCommand(session, first.version());
        if (!joinFirst) {
            // The versioned late join missed this round. Only the retained pre-V172 membership can block closure.
            authenticateLive(username);
            var openingEvents = outboxEventIds(session.id());
            assertThat(liveResponseIds(session.id())).isEmpty();
            rejectRound(() -> atLiveTime(sameMicrosecond.plusSeconds(1), () -> rounds.closeEarly(earlyClose)),
                    LiveRoundException.Reason.ANSWERS_PENDING);
            assertThat(restartedRounds().read(quizId, session.id())).isEqualTo(first);
            assertThat(roundFacts.receipt(session.id(), earlyClose.commandId())).isEmpty();
            assertThat(outboxEventIds(session.id())).isEqualTo(openingEvents);
        }

        authenticateLive("pub-retained");
        assertThat(admission.join(session.id(), retainedCommand, retainedGrant.credential())).isEqualTo(retained);
        var retainedResponse = atLiveTime(sameMicrosecond.plusSeconds(2),
                () -> liveResponses.submit(session.id(), liveAnswer(first, true), retainedGrant.credential()));
        liveScoring.score(retainedResponse.responseId()).orElseThrow();
        if (joinFirst) {
            authenticateLive(username);
            rejectRound(() -> atLiveTime(sameMicrosecond.plusSeconds(3),
                    () -> rounds.closeEarly(earlyClose)), LiveRoundException.Reason.ANSWERS_PENDING);
        }

        authenticateLive("pub-late");
        var snapshot = roundSnapshots.read(session.id(), grant.credential());
        var resume = liveResume.participant(session.id(), grant.credential(), null);
        assertThat(resume.snapshot().roundVersion()).isEqualTo(snapshot.roundVersion()).isEqualTo(first.version());
        assertThat(resume.snapshot().phase()).isEqualTo(snapshot.phase());
        assertThat(snapshot.phase()).isEqualTo(Phase.OPEN);
        assertThat(atLiveQuestionTime(sameMicrosecond, () -> currentQuestion(session, first, grant.credential()).getStatus()))
                .isEqualTo(joinFirst ? 200 : 404);
        authenticateLive("pub-retained");
        assertThat(atLiveQuestionTime(sameMicrosecond, () ->
                currentQuestion(session, first.version(), futureItem, retainedGrant.credential()).getStatus())).isEqualTo(404);
        assertThat(atLiveQuestionTime(sameMicrosecond, () ->
                currentQuestion(session, first.version() + 2, first.round().itemId(), retainedGrant.credential()).getStatus())).isEqualTo(404);
        authenticateLive("pub-late");
        if (joinFirst) {
            assertThat(snapshot.round().openItemId()).isEqualTo(first.round().itemId());
            assertThat(resume.snapshot().round().openItemId()).isEqualTo(first.round().itemId());
            var answer = atLiveTime(sameMicrosecond, () -> liveResponses.submit(session.id(), liveAnswer(first, true), grant.credential()));
            liveScoring.score(answer.responseId()).orElseThrow();
        } else {
            assertThat(snapshot.round()).isNull();
            assertThat(resume.snapshot().round()).isNull();
            var command = liveAnswer(first, true);
            var otherItem = new LiveResponseService.Command(command.commandId(), command.roundNumber(),
                    command.expectedRoundVersion(), UUID.randomUUID(), command.response());
            for (var denied : List.of(command, otherItem)) {
                rejectLiveResponse(() -> atLiveTime(sameMicrosecond,
                        () -> liveResponses.submit(session.id(), denied, grant.credential())),
                        LiveResponseException.Reason.WINDOW_CLOSED);
            }
        }
        assertThat(count("live_round_responses")).isEqualTo(joinFirst ? 2 : 1);
        var authority = beans.getBean(LiveMembershipAuthority.class);
        var eligibility = rc().execute(status -> authority.lockForResponse(session.id(), grant.credential()).eligibility());
        assertThat(first.includes(eligibility)).isEqualTo(joinFirst);

        authenticateLive(username);
        var closeTime = sameMicrosecond.plusSeconds(3);
        var closed = atLiveTime(closeTime, () -> rounds.closeEarly(earlyClose));
        assertThat(closed.phase()).isEqualTo(Phase.CLOSED);
        authenticateLive("pub-late");
        assertThat(atLiveQuestionTime(closeTime, () -> currentQuestion(session, first, grant.credential()).getStatus())).isEqualTo(404);
        var closedSnapshot = roundSnapshots.read(session.id(), grant.credential());
        assertThat(closedSnapshot.round() != null).isEqualTo(joinFirst);
        var firstPage = standings.participant(session.id(), grant.credential(), FIRST_STANDINGS_PAGE);
        assertThat(firstPage.entries()).extracting(LiveStanding::tieTimeMicros)
                .containsExactlyElementsOf(joinFirst ? List.of(0L, 2_000_000L) : List.of(2_000_000L));

        authenticateLive(username);
        var next = atLiveTime(closeTime, () -> rounds.openNext(roundCommand(session, closed.version())));
        assertThat(next.version()).isEqualTo(4);
        authenticateLive("pub-late");
        assertThat(next.includes(eligibility)).isTrue();
        assertThat(atLiveQuestionTime(closeTime, () -> currentQuestion(session, next, grant.credential()).getStatus())).isEqualTo(200);
        assertThat(atLiveQuestionTime(closeTime, () -> currentQuestion(session, first, grant.credential()).getStatus())).isEqualTo(404);
        var resumed = liveResume.participant(session.id(), grant.credential(), resume.cursor().token());
        assertThat(resumed.snapshot().round().openItemId()).isEqualTo(next.round().itemId());
        var restarted = beans.createBean(LiveAdmissionServiceImpl.class);
        assertThat(restarted.join(session.id(), joinCommand, grant.credential())).isEqualTo(joined);
        assertThat(restarted.reconnect(session.id(), grant.credential()).membershipId()).isEqualTo(joined.id());
        assertThat(admittedRoundVersion(joined.id())).isEqualTo(joinFirst ? 1L : 2L);
        assertThat(count("live_memberships")).isEqualTo(3);
        var answer = atLiveTime(closeTime.plusSeconds(1),
                () -> liveResponses.submit(session.id(), liveAnswer(next, true), grant.credential()));
        liveScoring.score(answer.responseId()).orElseThrow();
        authenticateLive(username);
        atLiveTime(closeTime.plusSeconds(2), () -> rounds.forceClose(roundCommand(session, 4), "Finish second round"));
        authenticateLive("pub-late");
        assertThat(standings.participant(session.id(), grant.credential(), FIRST_STANDINGS_PAGE).entries())
                .extracting(LiveStanding::points, LiveStanding::tieTimeMicros)
                .containsExactly(tuple(joinFirst ? 2 : 1, 1_000_000L), tuple(1, 32_000_000L));
    }

    private static <T> T holdLiveCommit(T result, boolean hold, Gate gate) {
        if (hold) {
            gate.entered.countDown();
            awaitLiveMembershipTestGate(gate.release, 25);
        }
        return result;
    }

    private Long admittedRoundVersion(UUID membershipId) {
        return sql.queryForObject("SELECT admitted_round_version FROM live_memberships WHERE id=UUID_TO_BIN(?)",
                Long.class, membershipId.toString());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void liveLateAdmissionRecoversUnknownCommitWithoutRewritingTheBoundary(boolean committed) {
        var revision = service.publish(command(0, question(QuestionType.TRUE_FALSE, null),
                question(QuestionType.TRUE_FALSE, null))).publication().revision().id();
        authenticateLive(username);
        var session = live.create(new LiveSessionService.Create(quizId, revision, UUID.randomUUID(), LiveSession.Settings.DEFAULT));
        var grant = invite(session, "pub-uncertain-join");
        live.start(new LiveSessionService.Start(quizId, session.id(), UUID.randomUUID(), 0));
        var first = rounds.openNext(roundCommand(session, 1));
        UUID command = UUID.randomUUID();
        var fault = new LiveCommitFault("""
                SELECT COUNT(*) FROM live_memberships WHERE command_id=UUID_TO_BIN(?) AND admitted_round_version=2
                """, command, committed, new AtomicBoolean());
        var commitManager = new SafeJpaTransactionManager();
        commitManager.setEntityManagerFactory(entityManagers);
        commitManager.afterPropertiesSet();
        // Keep the actual admission, quota and repository beans. Inject only at the membership transaction's commit.
        var serviceWithCommitFault = new LiveAdmissionServiceImpl(beans.getBean(LiveAdmissionRepository.class),
                beans.getBean(uk.gegc.quizmaker.features.live.domain.repository.LiveSessionRepository.class), roundFacts,
                liveContent, beans.getBean(AuthenticatedUserLookup.class), beans.getBeanProvider(LiveJoinQuota.class),
                metrics, commitManager, teamFacts);
        authenticateLive("pub-uncertain-join");
        long samples = occupancySamples();
        faults.admissionCommitFault.set(fault);
        try {
            rejectAdmission(() -> serviceWithCommitFault.join(session.id(), command, grant.credential()),
                    LiveAdmissionException.Reason.UNAVAILABLE);
        } finally {
            faults.admissionCommitFault.remove();
            CountingSource.liveCommitFault.remove();
        }
        assertThat(fault.reached()).isTrue();
        assertThat(occupancySamples()).isEqualTo(samples);
        var observed = sql.query("""
                SELECT BIN_TO_UUID(id) AS membership_id, admitted_at
                FROM live_memberships WHERE command_id=UUID_TO_BIN(?)
                """, (row, index) -> new LiveAdmissionService.Membership(UUID.fromString(row.getString("membership_id")),
                row.getObject("admitted_at", LocalDateTime.class).toInstant(ZoneOffset.UTC)), command.toString());
        assertThat(observed).hasSize(committed ? 1 : 0);

        authenticateLive(username);
        var closed = rounds.forceClose(roundCommand(session, first.version()), "Advance after uncertain admission");
        var second = rounds.openNext(roundCommand(session, closed.version()));
        authenticateLive("pub-uncertain-join");
        var restarted = beans.createBean(LiveAdmissionServiceImpl.class);
        var retried = restarted.join(session.id(), command, grant.credential());
        if (committed) assertThat(observed).containsExactly(retried);
        assertThat(admittedRoundVersion(retried.id())).isEqualTo(committed ? first.version() : second.version());
        assertThat(restarted.join(session.id(), command, grant.credential())).isEqualTo(retried);
        assertThat(count("live_memberships")).isOne();
        assertThat(occupancySamples()).isEqualTo(committed ? samples : samples + 1);
    }

    @Test void liveSnapshotCannotPublishAnAnswerFromTheCallersUncommittedTransaction() throws Exception {
        var fixture = liveAnswerFixture(2, null, QuestionType.TRUE_FALSE, databaseTime().minusSeconds(120));
        var opened = fixture.open();
        var answer = liveAnswer(opened, true);
        String credential = fixture.firstGrant().credential();
        authenticateLive("pub-response-first");
        assertThat(roundSnapshots.read(opened.sessionId(), credential).round().answered()).isFalse();
        try (var workers = new TestWorkers()) {
            rc().executeWithoutResult(status -> {
                atLiveTime(opened.round().openedAt(), () -> liveResponses.submit(opened.sessionId(), answer, credential));
                assertThat(count("live_round_responses")).isOne();
                rejectAdmission(() -> roundSnapshots.read(opened.sessionId(), credential),
                        LiveAdmissionException.Reason.UNSUPPORTED_TRANSACTION);

                var independent = workers.executor.submit(() -> {
                    authenticateLive("pub-response-first");
                    try { return roundSnapshots.read(opened.sessionId(), credential); }
                    finally { SecurityContextHolder.clearContext(); }
                });
                assertThatCode(() -> assertThat(independent.get(15, TimeUnit.SECONDS).round().answered()).isFalse())
                        .doesNotThrowAnyException();
                status.setRollbackOnly();
            });
        }
        assertThat(count("live_round_responses")).isZero();
        assertThat(roundSnapshots.read(opened.sessionId(), credential).round().answered()).isFalse();
        atLiveTime(opened.round().openedAt(), () -> liveResponses.submit(opened.sessionId(), answer, credential));
        assertThat(roundSnapshots.read(opened.sessionId(), credential).round().answered()).isTrue();
    }

    private List<LiveRoundRepository.Due> dueRounds(int limit) {
        return roundFacts.lastDue().map(through -> roundFacts.due(null, through, limit)).orElseGet(List::of);
    }

    private LiveRoundProgress openHistoricalLiveRound(UUID revision, Instant at) {
        return atLiveTime(at, () -> {
            var session = startLiveRoundSession(revision);
            return rounds.openNext(roundCommand(session, 1));
        });
    }

    @Test void liveRoundsRejectNonHostsAndRevalidateBeforeReturningAReceipt() {
        var session = startedLiveRoundSession();
        var open = roundCommand(session, 1);
        var opened = rounds.openNext(open);
        var close = roundCommand(session, 2);
        assertThat(rounds.openNext(open)).isEqualTo(opened);
        String other = "pub-round-foreign";
        user(other, true);
        authenticateLive(other);
        rejectRound(() -> rounds.read(quizId, session.id()), LiveRoundException.Reason.NOT_FOUND);
        rejectRound(() -> rounds.openNext(open), LiveRoundException.Reason.NOT_FOUND);
        rejectRound(() -> rounds.forceClose(close, "Foreign host"), LiveRoundException.Reason.NOT_FOUND);
        SecurityContextHolder.clearContext();
        rejectRound(() -> rounds.closeDue(close), LiveRoundException.Reason.NOT_FOUND);
        sql.update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", ownerId.toString());
        authenticateLive(username);
        rejectRound(() -> rounds.openNext(open), LiveRoundException.Reason.NOT_FOUND);
        assertThat(count("live_round_transitions")).isOne();
        grant(ownerId, "QUIZ_UPDATE");
        authenticateLive(username);
        assertThat(rounds.openNext(open)).isEqualTo(opened);
    }

    @Test void liveRoundsReachedAppendAndOuterRcWritesRollBackStateReceiptAndEvent() throws Exception {
        var session = startedLiveRoundSession();
        var open = roundCommand(session, 1);
        faults.failRoundAppend = true;
        rejectRound(() -> rounds.openNext(open), LiveRoundException.Reason.UNAVAILABLE);
        assertThat(faults.reached).isTrue();
        faults.failRoundAppend = false;
        assertThat(count("live_round_transitions")).isZero();
        assertThat(count("live_round_outbox_events")).isZero();
        assertThat(restartedRounds().read(quizId, session.id()).phase()).isEqualTo(Phase.READY);

        try (var workers = new TestWorkers()) {
            rc().executeWithoutResult(status -> {
                var uncommitted = rounds.openNext(open);
                assertThat(rounds.read(quizId, session.id())).isEqualTo(uncommitted);
                var consumer = workers.executor.submit(() -> List.of(count("live_round_transitions"),
                        count("live_round_outbox_events")));
                assertThatCode(() -> assertThat(consumer.get(10, TimeUnit.SECONDS)).containsExactly(0, 0))
                        .doesNotThrowAnyException();
                status.setRollbackOnly();
            });
        }
        assertThat(count("live_round_transitions")).isZero();
        assertThat(count("live_round_outbox_events")).isZero();
        assertThat(count("live_round_outbox_streams")).isZero();
        assertThat(restartedRounds().openNext(open).phase()).isEqualTo(Phase.OPEN);
        assertThat(count("live_round_transitions")).isOne();
        assertThat(count("live_round_outbox_events")).isOne();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveRoundsCommitFailureHasABoundedResultAndExactRetry(boolean committedBeforeDisconnect) {
        var session = startedLiveRoundSession();
        var open = roundCommand(session, 1);
        var manager = new SafeJpaTransactionManager();
        manager.setEntityManagerFactory(entityManagers);
        manager.afterPropertiesSet();
        var service = restartedRounds(manager, clock, new SimpleMeterRegistry());
        var fault = new LiveCommitFault("""
                SELECT COUNT(*) FROM live_round_transitions t
                JOIN live_round_outbox_events e ON e.session_id=t.session_id AND e.round_version=t.state_version
                WHERE t.command_id=UUID_TO_BIN(?)
                """,
                open.commandId(), committedBeforeDisconnect, new AtomicBoolean());
        CountingSource.liveCommitFault.set(fault);
        try {
            rejectRound(() -> service.openNext(open), LiveRoundException.Reason.UNAVAILABLE);
        } finally {
            CountingSource.liveCommitFault.remove();
        }
        assertThat(fault.reached()).isTrue();
        assertThat(count("live_round_transitions")).isEqualTo(committedBeforeDisconnect ? 1 : 0);
        assertThat(count("live_round_outbox_events")).isEqualTo(committedBeforeDisconnect ? 1 : 0);
        var eventBeforeRetry = outboxEventIds(session.id());
        var fresh = restartedRounds();
        var observed = fresh.read(quizId, session.id());
        assertThat(observed.phase()).isEqualTo(committedBeforeDisconnect ? Phase.OPEN : Phase.READY);
        var retried = fresh.openNext(open);
        assertThat(retried.phase()).isEqualTo(Phase.OPEN);
        assertThat(retried.version()).isEqualTo(2);
        if (committedBeforeDisconnect) assertThat(retried).isEqualTo(observed);
        assertThat(fresh.openNext(open)).isEqualTo(retried);
        assertThat(count("live_round_transitions")).isOne();
        var eventAfterRetry = outboxEventIds(session.id());
        assertThat(eventAfterRetry).hasSize(1);
        if (committedBeforeDisconnect) assertThat(eventAfterRetry).isEqualTo(eventBeforeRetry);
    }

    @Test void liveRoundsUnknownEventVersionBlocksReadReplayAndNewTransitions() {
        var session = openTwoSeatLobby();
        var lateGrant = invite(session, "pub-unsupported-late-join");
        live.start(new LiveSessionService.Start(quizId, session.id(), UUID.randomUUID(), 0));
        var open = roundCommand(session, 1);
        var opened = rounds.openNext(open);
        var close = roundCommand(session, 2);
        assertThat(rounds.read(quizId, session.id())).isEqualTo(opened);
        assertThat(rounds.openNext(open)).isEqualTo(opened);
        // This suite owns its schema. Allow a future writer to persist v2 without disabling other checks.
        sql.execute("""
                ALTER TABLE live_round_transitions DROP CHECK ck_live_round_version,
                ADD CONSTRAINT ck_test_round_version CHECK (
                    event_version IN (1,2) AND state_version>=2 AND round_number>=1 AND item_position>=0
                )
                """);
        try {
            setRoundEventVersion(open, 2);
            var restarted = restartedRounds();
            rejectRound(() -> restarted.read(quizId, session.id()), LiveRoundException.Reason.UNSUPPORTED_EVENT_VERSION);
            rejectRound(() -> restarted.openNext(open), LiveRoundException.Reason.UNSUPPORTED_EVENT_VERSION);
            rejectRound(() -> restarted.forceClose(close, "Projector replacement"),
                    LiveRoundException.Reason.UNSUPPORTED_EVENT_VERSION);
            rejectRound(() -> restarted.closeDue(session.id(), UUID.randomUUID(), 2),
                    LiveRoundException.Reason.UNSUPPORTED_EVENT_VERSION);
            assertThat(count("live_round_transitions")).isOne();
            assertThat(sql.queryForObject("""
                    SELECT event_version FROM live_round_transitions
                    WHERE session_id=UUID_TO_BIN(?) AND command_id=UUID_TO_BIN(?)
                    """, Integer.class, session.id().toString(), open.commandId().toString())).isEqualTo(2);
            authenticateLive("pub-unsupported-late-join");
            rejectAdmission(() -> admission.join(session.id(), UUID.randomUUID(), lateGrant.credential()),
                    LiveAdmissionException.Reason.UNAVAILABLE);
            assertThat(count("live_memberships")).isZero();
            authenticateLive(username);
        } finally {
            sql.update("UPDATE live_round_transitions SET event_version=1 WHERE event_version=2");
            sql.execute("""
                    ALTER TABLE live_round_transitions DROP CHECK ck_test_round_version,
                    ADD CONSTRAINT ck_live_round_version CHECK (
                        event_version=1 AND state_version>=2 AND round_number>=1 AND item_position>=0
                    )
                    """);
        }
        assertThat(restartedRounds().openNext(open)).isEqualTo(opened);
        assertThat(restartedRounds().forceClose(close, "Projector replacement").phase()).isEqualTo(Phase.FINISHED);
        assertThat(count("live_round_transitions")).isEqualTo(2);
    }

    @Test void liveResumeUsesOnlyCommittedEventsAndRechecksCurrentAuthorityOnEveryRead() {
        var fixture = liveAnswerFixture(2, null, QuestionType.TRUE_FALSE, databaseTime().minusSeconds(120));
        var session = fixture.session();
        UUID sessionId = session.id();
        var open = fixture.open();
        String first = fixture.firstGrant().credential();
        String second = fixture.secondGrant().credential();
        authenticateLive("pub-response-first");
        var original = liveResume.participant(sessionId, first, null);
        assertThat(original.mode()).isEqualTo(LiveResumeService.Mode.SNAPSHOT);
        assertThat(original.snapshot().round().openItemId()).isEqualTo(open.round().itemId());
        String cursor = original.cursor().token();
        authenticateLive("pub-response-second");
        var otherMember = liveResume.participant(sessionId, second, cursor);
        assertThat(otherMember.mode()).isEqualTo(LiveResumeService.Mode.SNAPSHOT);
        assertThat(otherMember.events()).isEmpty();

        String otherHost = "pub-resume-other-quiz-owner";
        UUID otherHostId = user(otherHost, true);
        authenticateLive(otherHost);
        rejectAdmission(() -> liveResume.host(quizId, sessionId, cursor), LiveAdmissionException.Reason.NOT_FOUND);

        authenticateLive(username);
        var closed = expiry.closeDue(sessionId, UUID.randomUUID(), open.version());
        var opened = rounds.openNext(roundCommand(session, closed.version()));
        assertThat(liveResume.host(quizId, sessionId, cursor).mode()).isEqualTo(LiveResumeService.Mode.SNAPSHOT);
        var hostSnapshot = liveResume.host(quizId, sessionId, null).snapshot();
        assertThat(hostSnapshot.round().answered()).isNull();
        assertThat(hostSnapshot.round().openItemId()).isEqualTo(opened.round().itemId());

        authenticateLive("pub-response-first");
        var restarted = beans.createBean(LiveResumeServiceImpl.class);
        var replay = restarted.participant(sessionId, first, cursor);
        assertThat(replay.mode()).isEqualTo(LiveResumeService.Mode.REPLAY);
        assertThat(replay.events()).extracting(LiveEventTransport.Event::sequence)
                .containsExactly(closed.version(), opened.version());
        assertThat(replay.events()).extracting(event -> event.eventId().toString())
                .containsExactlyElementsOf(outboxEventIds(sessionId).subList(1, 3));
        assertThat(replay.snapshot().roundVersion()).isEqualTo(opened.version());
        assertThat(replay.snapshot().round().openItemId()).isEqualTo(opened.round().itemId());
        assertThat(replay.snapshot().round().answered()).isFalse();
        assertThat(restarted.participant(sessionId, first, cursor).events()).isEqualTo(replay.events());
        assertThat(restarted.participant(sessionId, first, replay.cursor().token()).events()).isEmpty();
        rejectAdmission(() -> restarted.participant(UUID.randomUUID(), first, cursor), LiveAdmissionException.Reason.NOT_FOUND);
        rejectAdmission(() -> rc().execute(status -> restarted.participant(sessionId, first, cursor)),
                LiveAdmissionException.Reason.UNSUPPORTED_TRANSACTION);

        authenticateLive("pub-response-first");
        var active = membership.reconnect(sessionId, first);
        authenticateLive(username);
        membership.remove(quizId, sessionId, active.membershipId(), new LiveMembershipService.Command(UUID.randomUUID(), 0));
        authenticateLive("pub-response-first");
        rejectAdmission(() -> restarted.participant(sessionId, first, cursor), LiveAdmissionException.Reason.NOT_FOUND);
        authenticateLive(username);
        admission.revoke(quizId, sessionId, fixture.secondGrant().id());
        authenticateLive("pub-response-second");
        rejectAdmission(() -> restarted.participant(sessionId, second, otherMember.cursor().token()),
                LiveAdmissionException.Reason.NOT_FOUND);

        authenticateLive(username);
        String hostCursor = restarted.host(quizId, sessionId, null).cursor().token();
        assertThat(sql.update("UPDATE quizzes SET creator_id=UUID_TO_BIN(?) WHERE quiz_id=UUID_TO_BIN(?)",
                otherHostId.toString(), quizId.toString())).isOne();
        rejectAdmission(() -> restarted.host(quizId, sessionId, hostCursor), LiveAdmissionException.Reason.NOT_FOUND);
        authenticateLive(otherHost);
        rejectAdmission(() -> restarted.host(quizId, sessionId, hostCursor), LiveAdmissionException.Reason.NOT_FOUND);
        assertThat(count("live_memberships")).isEqualTo(2);
        assertThat(count("live_round_outbox_events")).isEqualTo(3);
    }

    @Test void liveResumeDeniesAnExpiredGrantEvenWhileItsCursorIsUsable() {
        var fixture = liveAnswerFixture(2);
        UUID sessionId = fixture.session().id();
        var grant = fixture.firstGrant();
        authenticateLive("pub-response-first");
        String cursor = liveResume.participant(sessionId, grant.credential(), null).cursor().token();
        assertThat(liveResume.participant(sessionId, grant.credential(), cursor).mode()).isEqualTo(LiveResumeService.Mode.REPLAY);
        assertThat(sql.update("UPDATE live_join_grants SET expires_at=UTC_TIMESTAMP(6) WHERE id=UUID_TO_BIN(?)",
                grant.id().toString())).isOne();
        rejectAdmission(() -> liveResume.participant(sessionId, grant.credential(), cursor), LiveAdmissionException.Reason.NOT_FOUND);
        assertThat(count("live_memberships")).isEqualTo(2);
    }

    @Test void liveResumeReturnsOnlyTheSnapshotForMissingOrUnreadableHistory() {
        var fixture = liveAnswerFixture(2, null, QuestionType.TRUE_FALSE, databaseTime().minusSeconds(120));
        var session = fixture.session();
        var cursor = liveResume.host(quizId, session.id(), null).cursor().token();
        var closed = expiry.closeDue(session.id(), UUID.randomUUID(), fixture.open().version());
        var opened = rounds.openNext(roundCommand(session, closed.version()));
        assertThat(liveResume.host(quizId, session.id(), cursor).events()).hasSize(2);

        assertThat(sql.update("""
                UPDATE live_round_outbox_events SET format_version=2
                WHERE session_id=UUID_TO_BIN(?) AND round_version=?
                """, session.id().toString(), opened.version())).isOne();
        var unsupported = liveResume.host(quizId, session.id(), cursor);
        assertThat(unsupported.mode()).isEqualTo(LiveResumeService.Mode.SNAPSHOT);
        assertThat(unsupported.events()).isEmpty();
        assertThat(unsupported.snapshot().roundVersion()).isEqualTo(opened.version());
        assertThat(sql.update("""
                DELETE FROM live_round_outbox_events WHERE session_id=UUID_TO_BIN(?) AND round_version=?
                """, session.id().toString(), closed.version())).isOne();
        var gap = liveResume.host(quizId, session.id(), cursor);
        assertThat(gap.mode()).isEqualTo(LiveResumeService.Mode.SNAPSHOT);
        assertThat(gap.events()).isEmpty();
        assertThat(gap.snapshot()).isEqualTo(unsupported.snapshot());
        assertThat(liveResume.host(quizId, session.id(), gap.cursor().token()).mode())
                .isEqualTo(LiveResumeService.Mode.REPLAY);
        assertThat(count("live_round_transitions")).isEqualTo(3);
    }

    @Test void liveResumeAcceptsExactlySixtyFourEventsAndResyncsForSixtyFive() {
        UUID[] items = new UUID[33];
        Arrays.setAll(items, index -> question(QuestionType.TRUE_FALSE, null));
        var revision = service.publish(command(0, items)).publication().revision().id();
        authenticateLive(username);
        var session = startLiveRoundSession(revision);
        var cursor = liveResume.host(quizId, session.id(), null).cursor().token();
        long version = LiveSession.STARTED_VERSION;
        for (int round = 0; round < 32; round++) {
            var open = rounds.openNext(roundCommand(session, version));
            version = rounds.forceClose(roundCommand(session, open.version()), "Test window").version();
        }

        var probe = new ResumeQueryProbe(false);
        CountingSource.resumeReads.set(probe);
        LiveResumeService.Result fullWindow;
        try {
            fullWindow = liveResume.host(quizId, session.id(), cursor);
        } finally {
            CountingSource.resumeReads.remove();
        }
        assertThat(fullWindow.mode()).isEqualTo(LiveResumeService.Mode.REPLAY);
        assertThat(fullWindow.events()).hasSize(64);
        assertThat(fullWindow.events().get(63).sequence()).isEqualTo(version);
        assertThat(probe.statements).hasSize(1);
        assertThat(sql.queryForList("SHOW INDEX FROM live_round_outbox_events WHERE Key_name='ix_live_event_scope'"))
                .extracting(row -> row.get("Column_name")).containsExactly("session_id", "event_id");
        var plan = sql.queryForMap("EXPLAIN " + probe.statements.get(0), session.id().toString(), 1, version, 64);
        assertThat(plan).containsEntry("key", "PRIMARY");
        assertThat(plan.get("Extra").toString()).doesNotContain("filesort");
        var open = rounds.openNext(roundCommand(session, version));
        probe.statements.clear();
        CountingSource.resumeReads.set(probe);
        LiveResumeService.Result overflow;
        try {
            overflow = liveResume.host(quizId, session.id(), cursor);
        } finally {
            CountingSource.resumeReads.remove();
        }
        assertThat(overflow.mode()).isEqualTo(LiveResumeService.Mode.SNAPSHOT);
        assertThat(overflow.snapshot().roundVersion()).isEqualTo(open.version());
        assertThat(overflow.events()).isEmpty();
        assertThat(probe.statements).isEmpty();
        assertThat(count("live_round_outbox_events")).isEqualTo(65);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveRestoreResolvesAnUncertainCommitWithTheExactReceiptAndAudit(boolean committed) {
        var session = startedLiveRoundSession();
        var scope = control.scope(session.id());
        rounds.openNext(roundCommand(session, 1));
        assertThat(outboxDelivery(newLiveSse()).deliverBatch(1)).isOne();
        var event = outboxEventIds(session.id()).get(0);
        setRetainedEventTime(event, databaseTime().minus(91, ChronoUnit.DAYS));
        var target = retention.preview(scope, Kind.EVENT, null, 1).eligible().get(0);
        var command = new LiveRetentionService.Command(UUID.randomUUID(), scope, target);
        var fault = new LiveCommitFault("""
                SELECT COUNT(*) FROM live_retention_receipts r
                JOIN execution_audit_fact a ON a.correlation_id=r.command_id AND a.resource_id=r.session_id
                JOIN execution_audit_delivery d ON d.fact_id=a.fact_id
                WHERE r.command_id=UUID_TO_BIN(?) AND a.resource_type='LIVE_SESSION'
                  AND NOT EXISTS (SELECT 1 FROM live_round_outbox_events WHERE event_id=r.target_id)
                """, command.id(), committed, new AtomicBoolean());
        var worker = new LiveRetentionServiceImpl(retirementFacts, new JdbcLiveEventRetentionRepository(sql),
                recoveryGuard, beans.getBean(ExecutionAuditService.class), clock, metrics, retentionTransactions());
        CountingSource.liveCommitFault.set(fault);
        try {
            assertThatThrownBy(() -> worker.remove(command)).hasMessage("UNAVAILABLE").hasNoCause();
        } finally {
            CountingSource.liveCommitFault.remove();
        }
        assertThat(fault.reached()).isTrue();
        var prior = tx.execute(status -> {
            assertThat(count("live_round_outbox_events")).isEqualTo(committed ? 0 : 1);
            assertThat(count("execution_audit_fact")).isEqualTo(committed ? 1 : 0);
            return retirementFacts.receipt(command.id());
        });
        assertThat(prior.isPresent()).isEqualTo(committed);
        var retried = beans.createBean(LiveRetentionServiceImpl.class).remove(command);
        assertThat(retried.outcome()).isEqualTo(LiveRetentionService.Outcome.APPLIED);
        prior.ifPresent(change -> assertThat(retried.removedAt()).isEqualTo(change.removedAt()));
        assertThat(count("live_retention_receipts")).isOne();
        assertThat(count("execution_audit_fact")).isOne();
        assertThat(outboxEventIds(session.id())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void liveRestoreSerializesFinishedRoundReadAndHistoryRemovalInBothOrders(boolean readFirst) throws Exception {
        var session = startedLiveRoundSession();
        var scope = control.scope(session.id());
        var open = rounds.openNext(roundCommand(session, 1));
        var finished = rounds.forceClose(roundCommand(session, open.version()), "Close before history retirement");
        assertThat(finished.phase()).isEqualTo(Phase.FINISHED);
        assertThat(outboxDelivery(newLiveSse()).deliverBatch(2)).isEqualTo(2);
        for (var id : outboxEventIds(session.id())) setRetainedEventTime(id, databaseTime().minus(91, ChronoUnit.DAYS));
        assertThat(retentionWorker(metrics).poll(2)).isEqualTo(2);
        control.decisions.put(session.id(), new LiveRetentionControl.Decision(1, LiveRetentionService.Purpose.FORMAL,
                LiveRetentionControl.Protection.CLEAR, databaseTime().minusSeconds(1)));
        var target = retention.preview(scope, Kind.ROUNDS, null, 1).eligible().get(0);
        var command = new LiveRetentionService.Command(UUID.randomUUID(), scope, target);
        var peer = startLiveRoundSession(session.revisionId());
        var gate = new Gate();
        var history = org.mockito.Mockito.spy(new JdbcLiveRoundRepository(sql));
        org.mockito.Mockito.doAnswer(call -> {
            // Pause precisely between reading the session and fetching its latest transition.
            holdLiveCommit(null, readFirst, gate);
            return call.callRealMethod();
        }).when(history).latest(session.id());
        var reader = new LiveRoundServiceImpl(liveContent,
                new JdbcLiveSessionRepository(new NamedParameterJdbcTemplate(dataSource), recoveryGuard),
                history, liveOutbox, transactions, clock, metrics);
        Runnable read = () -> {
            authenticateLive(username);
            try {
                if (readFirst) assertThat(reader.read(quizId, session.id())).isEqualTo(finished);
                else rejectRound(() -> reader.read(quizId, session.id()), LiveRoundException.Reason.NOT_FOUND);
            } finally {
                SecurityContextHolder.clearContext();
            }
        };
        Runnable remove = () -> {
            if (!readFirst) CountingSource.questionBeforeCommit.set(gate);
            try {
                assertThat(retention.remove(command).outcome()).isEqualTo(LiveRetentionService.Outcome.APPLIED);
            } finally {
                CountingSource.questionBeforeCommit.remove();
            }
        };
        try (var workers = new TestWorkers()) {
            try {
                var first = workers.executor.submit(readFirst ? read : remove);
                awaitLiveMembershipTestGate(gate.entered, 12);
                var second = workers.executor.submit(readFirst ? remove : read);
                awaitLiveSessionRowWait(readFirst ? "X" : "S", readFirst ? "S" : "X");
                assertThat(rounds.openNext(roundCommand(peer, 1)).phase()).isEqualTo(Phase.OPEN);
                gate.release.countDown();
                first.get(15, TimeUnit.SECONDS);
                second.get(15, TimeUnit.SECONDS);
            } finally {
                gate.release.countDown();
            }
        }
        rejectRound(() -> rounds.read(quizId, session.id()), LiveRoundException.Reason.NOT_FOUND);
    }

    @Test void liveRestoreRequiresSeparateAuthorityForFinishedHistoryAndKeepsTheSessionClosed() {
        var session = startedLiveRoundSession();
        var scope = control.scope(session.id());
        var opened = rounds.openNext(roundCommand(session, 1));
        rounds.forceClose(roundCommand(session, opened.version()), "Close recovery fixture");
        control.decisions.put(session.id(), new LiveRetentionControl.Decision(1, LiveRetentionService.Purpose.FORMAL,
                LiveRetentionControl.Protection.CLEAR, databaseTime().minusSeconds(1)));
        assertThat(retention.preview(scope, Kind.ROUNDS, null, 1).pending()).isOne();
        assertThat(outboxDelivery(newLiveSse()).deliverBatch(2)).isEqualTo(2);
        for (var id : outboxEventIds(session.id())) setRetainedEventTime(id, databaseTime().minus(91, ChronoUnit.DAYS));
        var old = snapshotLive("live_round_transitions", "live_round_outbox_streams", "live_round_outbox_events");
        assertThat(retentionWorker(metrics).poll(2)).isEqualTo(2);
        control.decisions.clear();
        assertThat(retention.preview(scope, Kind.ROUNDS, null, 1).pending()).isOne();
        control.decisions.put(session.id(), new LiveRetentionControl.Decision(2, LiveRetentionService.Purpose.FORMAL,
                LiveRetentionControl.Protection.CLEAR, databaseTime().minusSeconds(1)));
        var target = retention.preview(scope, Kind.ROUNDS, null, 1).eligible().get(0);
        var command = new LiveRetentionService.Command(UUID.randomUUID(), scope, target);
        var original = retention.remove(command);
        assertThat(original.outcome()).isEqualTo(LiveRetentionService.Outcome.APPLIED);
        assertThat(retention.remove(command)).isEqualTo(original);
        assertThat(count("live_round_transitions")).isZero();
        assertThat(count("live_sessions")).isOne();
        assertThatThrownBy(() -> liveResume.host(quizId, session.id(), null)).isInstanceOf(LiveAdmissionException.class);
        assertThatThrownBy(() -> rounds.openNext(roundCommand(session, 1))).isInstanceOf(LiveRoundException.class);

        var journal = sql.queryForList("""
                SELECT BIN_TO_UUID(command_id) FROM live_retention_receipts
                ORDER BY kind,source_version
                """, String.class).stream().map(id -> retirementFacts.receipt(UUID.fromString(id)).orElseThrow()).toList();
        assertThat(journal).hasSize(3);
        restoreLive(old);
        control.restore(session.id(), journal);
        var restore = control.window.restoreId();
        control.covered = true;
        // Even independently verified coverage cannot authorize a different stored event.
        var first = journal.get(0).command().target().source();
        setRetainedEventTime(first.id().toString(), first.at().plusSeconds(1));
        assertThat(retention.replay(scope, restore, 0).outcome()).isEqualTo(LiveRetentionService.Outcome.PENDING);
        assertThat(count("live_restore_progress")).isZero();
        setRetainedEventTime(first.id().toString(), first.at());
        for (int position = 0; position < journal.size(); position++) {
            var restarted = beans.createBean(LiveRetentionServiceImpl.class);
            var replay = restarted.replay(scope, restore, position);
            assertThat(replay.position()).isEqualTo(position + 1);
            assertThat(replay.complete()).isEqualTo(position == 2);
            assertThat(restarted.replay(scope, restore, position)).isEqualTo(replay);
            assertThatThrownBy(() -> liveResume.host(quizId, session.id(), null)).isInstanceOf(LiveAdmissionException.class);
        }
        assertThat(count("live_round_transitions")).isZero();
        assertThat(count("live_round_outbox_events")).isZero();
        assertThat(count("execution_audit_fact")).isEqualTo(3);
    }

    @Test void liveRestoreReplaysTheWorkersOwnCommittedReceiptBeforeReadingOrDispatching() {
        var fixture = standingsFixture(StandingsPolicy.HOST_RELEASE, 1);
        var session = fixture.session().id();
        var scope = control.scope(session);
        var response = acceptLiveAnswer(fixture, true, true, fixture.open().round().openedAt().plusSeconds(3));
        atLiveConnectionTime(databaseTime().plusSeconds(60), () -> {
            new LiveScoringWorkImpl(scoringQueue, liveScoring, transactions).poll();
            return null;
        });
        var score = liveScoring.score(response).orElseThrow();
        authenticateLive(username);
        var cursor = liveResume.host(quizId, session, null).cursor().token();
        closeStandingsRound(fixture);
        var member = UUID.fromString(sql.queryForObject(
                "SELECT BIN_TO_UUID(membership_id) FROM live_round_responses WHERE id=UUID_TO_BIN(?)", String.class, response.toString()));
        control.decisions.put(member, new LiveRetentionControl.Decision(1, LiveRetentionService.Purpose.PERSONAL,
                LiveRetentionControl.Protection.CLEAR, fixture.open().round().openedAt()));
        var stale = retention.preview(scope, Kind.MEMBER, null, 10).eligible().get(0);
        var preview = standings.host(quizId, session, FIRST_STANDINGS_PAGE);
        standings.publish(quizId, session, UUID.randomUUID(), preview.page().version());
        assertThat(retention.remove(new LiveRetentionService.Command(UUID.randomUUID(), scope, stale)).outcome())
                .isEqualTo(LiveRetentionService.Outcome.PENDING);
        var released = participantStandings(fixture);
        assertThat(released.entries()).hasSize(2);
        assertThat(atLiveConnectionTime(databaseTime().plusSeconds(60), () -> outboxDelivery(newLiveSse()).deliverBatch(2)))
                .isEqualTo(2);
        var event = outboxEventIds(session).get(1);
        setRetainedEventTime(event, databaseTime().minus(91, ChronoUnit.DAYS));
        var eligible = retention.preview(scope, Kind.EVENT, null, 10);
        assertThat(eligible.eligible()).hasSize(1);
        assertThat(eligible.pending()).isZero();
        var old = snapshotLive("live_round_outbox_events");
        assertThat(retentionWorker(metrics).poll(10)).isOne();
        UUID id = UUID.fromString(sql.queryForObject(
                "SELECT BIN_TO_UUID(command_id) FROM live_retention_receipts WHERE target_id=UUID_TO_BIN(?)", String.class, event));
        var evidence = retirementFacts.receipt(id).orElseThrow();
        assertThat(evidence.command().target()).isEqualTo(eligible.eligible().get(0));
        assertThat(count("execution_audit_fact")).isOne();
        var original = retention.remove(evidence.command());
        assertThat(original.backupDeadline()).isEqualTo(evidence.removedAt().plus(30, ChronoUnit.DAYS));
        assertThat(original.backup()).isEqualTo(LiveRetentionService.Backup.PENDING);

        var window = new LiveRetentionControl.Window(scope, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), 1);
        UUID restore = window.restoreId();
        control.reset();
        control.offline = true;
        SecurityContextHolder.clearContext();
        restoreLive(old);
        assertThat(outboxEventIds(session)).contains(event);
        try (var first = restoredLive(window, evidence)) {
            var resume = first.getBean(LiveResumeService.class);
            var ranking = first.getBean(LiveStandingsService.class);
            var replay = first.getBean(LiveRetentionService.class);
            var directory = first.getBean(UserRepository.class);
            authenticateLive(directory, "pub-response-first");
            assertThatThrownBy(() -> ranking.participant(session, fixture.firstGrant().credential(), FIRST_STANDINGS_PAGE))
                    .isInstanceOf(LiveAdmissionException.class);
            assertThatThrownBy(() -> resume.participant(session, fixture.firstGrant().credential(), null))
                    .isInstanceOf(LiveAdmissionException.class);
            assertThatThrownBy(() -> first.getBean(LiveRoundScoringService.class).score(response))
                    .isInstanceOf(LiveRoundScoringException.class);
            authenticateLive(directory, username);
            assertThatThrownBy(() -> resume.host(quizId, session, cursor)).isInstanceOf(LiveAdmissionException.class);
            assertThatThrownBy(() -> ranking.host(quizId, session, FIRST_STANDINGS_PAGE))
                    .isInstanceOf(LiveStandingsException.class);
            assertThat(replay.replay(scope, restore, 1).outcome()).isEqualTo(LiveRetentionService.Outcome.CONFLICT);
            var applied = replay.replay(scope, restore, 0);
            assertThat(applied.original()).isEqualTo(original);
            assertThat(applied.complete()).isFalse();
            assertThat(outboxEventIds(session)).doesNotContain(event);
            assertThatThrownBy(() -> resume.host(quizId, session, cursor)).isInstanceOf(LiveAdmissionException.class);
        }
        try (var second = restoredLive(window, evidence)) {
            var replay = second.getBean(LiveRetentionService.class);
            var resume = second.getBean(LiveResumeService.class);
            var directory = second.getBean(UserRepository.class);
            authenticateLive(directory, username);
            assertThatThrownBy(() -> resume.host(quizId, session, cursor)).isInstanceOf(LiveAdmissionException.class);
            assertThat(replay.replay(scope, restore, 1).outcome()).isEqualTo(LiveRetentionService.Outcome.PENDING);
            var journal = second.getBean(LiveRetentionFixture.class);
            journal.covered = true;
            assertThat(replay.replay(scope, restore, 1).complete()).isTrue();
            assertThat(replay.replay(scope, restore, 0).original()).isEqualTo(original);
            assertThat(count("live_restore_progress")).isOne();
            assertThat(count("live_retention_receipts")).isOne();
            var resumed = resume.host(quizId, session, cursor);
            assertThat(resumed.mode()).isEqualTo(LiveResumeService.Mode.SNAPSHOT);
            assertThat(resumed.events()).isEmpty();
            assertThat(second.getBean(SimpleMeterRegistry.class).get("quizmaker.live.resume.read")
                    .tag("outcome", "gap").counter().count()).isOne();
            assertThat(second.getBean(LiveEventDelivery.class).deliverBatch(2)).isZero();
            assertThat(second.getBean(LiveRoundScoringService.class).score(response)).contains(score);
            assertThat(count("live_round_scores")).isOne();
            authenticateLive(directory, "pub-response-first");
            var ranking = second.getBean(LiveStandingsService.class);
            assertThat(ranking.participant(session, fixture.firstGrant().credential(), FIRST_STANDINGS_PAGE))
                    .isEqualTo(released);
            // An equally long but different history cannot reuse this completion.
            journal.window = new LiveRetentionControl.Window(scope, restore, window.snapshotId(), window.lineageId(),
                    UUID.randomUUID(), 1);
            assertThatThrownBy(() -> ranking.participant(session, fixture.firstGrant().credential(), FIRST_STANDINGS_PAGE))
                    .isInstanceOf(LiveAdmissionException.class);
            assertThatThrownBy(() -> replay.replay(scope, restore, 0)).isInstanceOf(LiveRetentionService.Failure.class);
        }
    }

    // No parent context. Only the test database, installation configuration and independent
    // recovery journal survive. Rebuild authentication, readers, audit and transactions here.
    @EnableTransactionManagement
    @EnableConfigurationProperties(AuthRateLimitProperties.class)
    @EnableJpaRepositories(basePackageClasses = UserRepository.class)
    @EntityScan(basePackageClasses = User.class)
    @ImportAutoConfiguration({JdbcTemplateAutoConfiguration.class, HibernateJpaAutoConfiguration.class})
    @Import({LiveRecoveryGuard.class, LiveRetentionServiceImpl.class, JdbcLiveRetentionRepository.class,
            JdbcLiveEventRetentionRepository.class, JdbcExecutionAuditRepository.class, ExecutionAuditServiceImpl.class,
            AuthenticatedUserLookupImpl.class, QuizLiveSourceServiceImpl.class, JdbcQuizPracticeSourceRepository.class,
            JdbcQuizRevisionRepository.class, JdbcLiveSessionRepository.class, JdbcLiveRoundRepository.class,
            LiveAdmissionServiceImpl.class, JdbcLiveAdmissionRepository.class, JdbcLiveTeamRepository.class,
            LiveSnapshotProjection.class, LiveResumeCursor.class, LiveResumeServiceImpl.class,
            JdbcLiveResponseRepository.class, JdbcLiveRoundOutboxRepository.class,
            LiveStandingsServiceImpl.class, JdbcLiveStandingsRepository.class,
            LiveRoundScoringServiceImpl.class, JdbcLiveRoundScoreRepository.class, LiveEventDeliveryImpl.class})
    static class RestoredLive {
        @Bean DataSource source() { return databaseSource(SCHEMA); }
        @Bean Clock clock() { return publicationClock(); }
        @Bean SimpleMeterRegistry metrics() { return new SimpleMeterRegistry(); }
        @Bean PublishedQuestionContractService publications() { return mock(PublishedQuestionContractService.class); }
        @Bean QuestionContractRegistry contracts() {
            return binding -> { throw new AssertionError("A committed score must not be recomputed"); };
        }
        @Bean LiveEventTransport transport() {
            return (session, event) -> { throw new AssertionError("Unexpected delivery after restore"); };
        }
    }

    private static AnnotationConfigApplicationContext restoredLive(LiveRetentionControl.Window window,
                                                                  LiveRetentionService.Change receipt) {
        SecurityContextHolder.clearContext();
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().setActiveProfiles("test-mysql");
        new ConfigDataApplicationContextInitializer().initialize(context);
        TestPropertyValues.of("spring.jpa.hibernate.ddl-auto=none", "quizmaker.live.retention-managed=true",
                "quizmaker.live.resume.enabled=true", "quizmaker.live.outbox.enabled=true").applyTo(context);
        context.registerBean(LiveRetentionFixture.class,
                () -> new LiveRetentionFixture(window, receipt, context.getBean(JdbcTemplate.class)));
        context.register(RestoredLive.class);
        context.refresh();
        return context;
    }

    @Test void liveRestorePersonalScopeKeepsTheOtherMemberAndRechecksPurposeAndReferences() {
        var fixture = standingsFixture(StandingsPolicy.CONTINUOUS, 1);
        var session = fixture.session().id();
        var scope = control.scope(session);
        var at = fixture.open().round().openedAt();
        var first = acceptLiveAnswer(fixture, true, true, at.plusSeconds(2));
        var second = acceptLiveAnswer(fixture, false, false, at.plusSeconds(4));
        closeStandingsRound(fixture);
        var member = UUID.fromString(sql.queryForObject(
                "SELECT BIN_TO_UUID(membership_id) FROM live_round_responses WHERE id=UUID_TO_BIN(?)", String.class, first.toString()));
        var before = retention.preview(scope, Kind.MEMBER, null, 10);
        assertThat(before.eligible()).isEmpty();
        assertThat(before.pending()).isEqualTo(2);
        var approved = new LiveRetentionControl.Decision(1, LiveRetentionService.Purpose.PERSONAL,
                LiveRetentionControl.Protection.CLEAR, at.minusSeconds(1));
        control.decisions.put(member, approved);
        assertThat(retention.preview(scope, Kind.MEMBER, null, 10).eligible()).isEmpty();
        atLiveConnectionTime(databaseTime().plusSeconds(60), () -> {
            new LiveScoringWorkImpl(scoringQueue, liveScoring, transactions).poll();
            return null;
        });
        var peer = liveScoring.score(second).orElseThrow();
        int one = measure(() -> assertThat(retention.preview(scope, Kind.MEMBER, null, 1).next()).isNotNull());
        int two = measure(() -> assertThat(retention.preview(scope, Kind.MEMBER, null, 10).pending()).isOne());
        assertThat(two).isEqualTo(one).isLessThan(12);
        var target = retention.preview(scope, Kind.MEMBER, null, 10).eligible().get(0);
        var command = new LiveRetentionService.Command(UUID.randomUUID(), scope, target);
        control.version = 2;
        assertThat(retention.remove(command).outcome()).isEqualTo(LiveRetentionService.Outcome.PENDING);
        control.version = 1;
        control.decisions.put(member, new LiveRetentionControl.Decision(2, approved.purpose(),
                LiveRetentionControl.Protection.CLEAR, at.minusSeconds(1)));
        assertThat(retention.remove(command).outcome()).isEqualTo(LiveRetentionService.Outcome.PENDING);
        control.decisions.put(member, approved);
        control.authorized = false;
        assertThatThrownBy(() -> retention.remove(command)).hasMessage("DENIED");
        control.authorized = true;
        var foreign = new LiveRetentionService.Scope(UUID.randomUUID(), null, session);
        assertThatThrownBy(() -> retention.preview(foreign, Kind.MEMBER, null, 1)).hasMessage("DENIED");
        assertThat(count("live_retention_receipts")).isZero();
        var old = snapshotLive("live_join_grants", "live_memberships", "live_round_responses", "live_round_scores");
        var original = retention.remove(command);
        assertThat(original.outcome()).isEqualTo(LiveRetentionService.Outcome.APPLIED);
        assertThat(retention.remove(command)).isEqualTo(original);
        assertThat(retention.remove(new LiveRetentionService.Command(command.id(), scope,
                new LiveRetentionService.Target(target.source(), target.purpose(), 2))).outcome())
                .isEqualTo(LiveRetentionService.Outcome.CONFLICT);
        assertThat(count("live_round_responses")).isOne();
        assertThat(count("live_memberships")).isOne();
        assertThat(count("live_join_grants")).isOne();
        assertThat(count("live_round_transitions")).isEqualTo(2);
        assertThat(liveScoring.score(first)).isEmpty();
        assertThat(liveScoring.score(second)).contains(peer);
        var evidence = retirementFacts.receipt(command.id()).orElseThrow();
        restoreLive(old);
        control.restore(session, List.of(evidence));
        control.covered = true;
        control.decisions.put(member, new LiveRetentionControl.Decision(2, approved.purpose(),
                LiveRetentionControl.Protection.PRESERVATION_CONFLICT, at.minusSeconds(1)));
        assertThat(retention.replay(scope, control.window.restoreId(), 0).position()).isZero();
        assertThat(count("live_round_scores")).isEqualTo(2);
        control.decisions.put(member, approved);
        var restarted = beans.createBean(LiveRetentionServiceImpl.class);
        assertThat(restarted.replay(scope, control.window.restoreId(), 0).complete()).isTrue();
        assertThat(restarted.replay(scope, control.window.restoreId(), 0).original()).isEqualTo(original);
        assertThatThrownBy(() -> participantStandings(fixture)).isInstanceOf(LiveAdmissionException.class);
        authenticateLive("pub-response-second");
        assertThat(standings.participant(session, fixture.secondGrant().credential(), FIRST_STANDINGS_PAGE).entries())
                .singleElement().satisfies(entry -> assertThat(entry.points()).isEqualTo(peer.earnedPoints()));
        assertThat(count("live_round_scores")).isOne();
        assertThat(liveScoring.score(second)).contains(peer);
    }

    @Test void liveRestoreMissingCoverageCannotSendAnEventOrStarveANeighbouringSession() {
        var session = startedLiveRoundSession();
        rounds.openNext(roundCommand(session, 1));
        var peer = startLiveRoundSession(session.revisionId());
        rounds.openNext(roundCommand(peer, 1));
        var scope = control.scope(session.id());
        control.restore(session.id(), List.of());
        UUID restore = control.window.restoreId();
        assertThat(retention.replay(scope, restore, 0).complete()).isFalse();
        var delivered = new ArrayList<UUID>();
        var worker = outboxDelivery((route,event) -> {
            delivered.add(route);
            return LiveEventTransport.Result.ACCEPTED;
        });
        assertThat(worker.deliverBatch(2)).isOne();
        assertThat(delivered).containsExactly(peer.id());
        assertThat(deliveredOutboxVersion(session.id())).isNull();
        assertThatThrownBy(() -> liveResume.host(quizId, session.id(), null)).isInstanceOf(LiveAdmissionException.class);
        control.covered = true;
        assertThat(retention.replay(scope, restore, 0).complete()).isTrue();
        assertThat(worker.deliverBatch(2)).isOne();
        assertThat(delivered).containsExactly(peer.id(), session.id());
        control.offline = true;
        assertThatThrownBy(() -> liveResume.host(quizId, session.id(), null))
                .isInstanceOf(LiveAdmissionException.class).hasMessageNotContaining("private adapter failure");
    }

    private List<String> snapshotLive(String... tables) {
        var names = List.of(tables);
        for (String table : names) {
            sql.execute("DROP TABLE IF EXISTS saved_" + table);
            sql.execute("CREATE TABLE saved_" + table + " LIKE " + table);
        }
        tx.executeWithoutResult(status -> names.forEach(table ->
                sql.update("INSERT INTO saved_" + table + " SELECT * FROM " + table)));
        return names;
    }

    private void restoreLive(List<String> names) {
        tx.executeWithoutResult(status -> {
            sql.update("DELETE FROM execution_audit_fact");
            sql.update("DELETE FROM live_retention_receipts");
            sql.update("DELETE FROM live_restore_progress");
            for (int i = names.size() - 1; i >= 0; i--) sql.update("DELETE FROM " + names.get(i));
            names.forEach(table -> sql.update("INSERT INTO " + table + " SELECT * FROM saved_" + table));
        });
        names.forEach(table -> sql.execute("DROP TABLE saved_" + table));
    }

    @Test void liveRetentionUsesTheDatabaseCutoffAndHttpRecoversFromTheDeletedEvent() throws Exception {
        var fixture = standingsFixture(StandingsPolicy.HOST_RELEASE, 2);
        var session = fixture.session();
        var response = acceptLiveAnswer(fixture, true, true, fixture.open().round().openedAt().plusSeconds(10));
        var score = liveScoring.score(response).orElseThrow();
        authenticateLive(username);
        var mvc = MockMvcBuilders.standaloneSetup(new LiveResumeController(liveResume))
                .setControllerAdvice(new LiveResumeErrorHandler()).build();
        String path = "/api/v2/live/sessions/{sessionId}/host/{quizId}";
        String cursorHeader = "X-Live-Resume-Cursor";
        var first = mvc.perform(get(path + "/snapshot", session.id(), quizId)).andExpect(status().isOk()).andReturn();
        String cursor = json.readTree(first.getResponse().getContentAsByteArray()).path("cursor").path("token").asText();
        assertThat(cursor).isNotBlank();
        var closed = closeStandingsRound(fixture);
        var next = rounds.openNext(roundCommand(session, closed.version()));
        var finished = rounds.forceClose(roundCommand(session, next.version()), "Finish retention fixture");
        var before = mvc.perform(post(path + "/resume", session.id(), quizId).header(cursorHeader, cursor))
                .andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("REPLAY"))
                .andExpect(jsonPath("$.events.length()").value(3)).andReturn();
        var expectedSnapshot = json.readTree(before.getResponse().getContentAsByteArray()).path("snapshot");
        assertThat(atLiveConnectionTime(databaseTime().plusSeconds(60), () -> outboxDelivery(newLiveSse()).deliverBatch(4)))
                .isEqualTo(4);
        assertThat(deliveredOutboxVersion(session.id())).isEqualTo(finished.version());
        var preview = standings.host(quizId, session.id(), FIRST_STANDINGS_PAGE);
        var publication = standings.publish(quizId, session.id(), UUID.randomUUID(), preview.page().version());
        var published = participantStandings(fixture);
        assertThat(publication).isNotBlank();
        assertThat(published.entries()).isNotEmpty();

        var events = outboxEventIds(session.id());
        var now = databaseTime();
        var cutoff = now.minus(90, ChronoUnit.DAYS);
        setRetainedEventTime(events.get(0), cutoff.minusNanos(1_000));
        setRetainedEventTime(events.get(1), cutoff);
        setRetainedEventTime(events.get(2), cutoff.plusNanos(1_000));
        var registry = new SimpleMeterRegistry();
        var worker = retentionWorker(registry);
        assertThat(atLiveConnectionTime(now, () -> worker.poll(10))).isEqualTo(2);
        assertThat(outboxEventIds(session.id())).containsExactly(events.get(2), events.get(3));
        assertThat(retentionSamples(registry, "examined")).isEqualTo(2);
        assertThat(retentionSamples(registry, "expired")).isEqualTo(2);
        assertThat(registry.get("quizmaker.live.event.retention.oldest.seconds").gauge().value()).isZero();

        authenticateLive(username);
        var after = mvc.perform(post(path + "/resume", session.id(), quizId).header(cursorHeader, cursor))
                .andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("SNAPSHOT"))
                .andExpect(jsonPath("$.events").isEmpty()).andReturn();
        assertThat(json.readTree(after.getResponse().getContentAsByteArray()).path("snapshot")).isEqualTo(expectedSnapshot);
        assertThat(count("live_round_transitions")).isEqualTo(4);
        assertThat(scoringRowCount("live_round_responses", "id", response)).isOne();
        assertThat(beans.getBean(LiveRoundScoreRepository.class).find(response)).contains(score);
        assertThat(count("live_standings_publications")).isOne();
        assertThat(participantStandings(fixture)).isEqualTo(published);
        user("pub-retention-other-host", true);
        authenticateLive("pub-retention-other-host");
        mvc.perform(post(path + "/resume", session.id(), quizId).header(cursorHeader, cursor))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.snapshot").doesNotExist());
    }

    @Test void liveRetentionProtectsAnUnacknowledgedSseAcceptanceAndAQuarantinedHead() {
        var first = startedLiveRoundSession();
        rounds.openNext(roundCommand(first, 1));
        UUID original = UUID.fromString(outboxEventIds(first.id()).get(0));
        var adapter = newLiveSse();
        assertThat(outboxDelivery((route, event) -> {
            assertThat(event.eventId()).isEqualTo(original);
            assertThat(adapter.publish(route, event)).isEqualTo(LiveEventTransport.Result.ACCEPTED);
            throw new IllegalStateException("Simulated lost acknowledgement");
        }).deliverBatch(1)).isOne();
        var peer = startLiveRoundSession(first.revisionId());
        rounds.openNext(roundCommand(peer, 1));
        var peerEvent = outboxEventIds(peer.id()).get(0);
        sql.update("""
                UPDATE live_round_outbox_streams SET ready_at=UTC_TIMESTAMP(6)+INTERVAL 1 MINUTE
                WHERE session_id=UUID_TO_BIN(?)
                """, first.id().toString());
        assertThat(outboxDelivery((route, event) -> {
            assertThat(route).isEqualTo(peer.id());
            return LiveEventTransport.Result.PERMANENT_FAILURE;
        }).deliverBatch(1)).isOne();
        var quarantine = outboxDeadLetter(peer.id());
        assertThat(quarantine).isNotNull();
        assertThat(sseAcceptances(original)).isOne();
        assertThat(deliveredOutboxVersion(first.id())).isNull();

        var now = databaseTime();
        var old = now.minus(91, ChronoUnit.DAYS);
        setRetainedEventTime(original.toString(), old);
        setRetainedEventTime(peerEvent, old);
        var registry = new SimpleMeterRegistry();
        assertThat(atLiveConnectionTime(now, () -> retentionWorker(registry).poll(3))).isZero();
        assertThat(retentionSamples(registry, "blocked")).isEqualTo(2);
        assertThat(registry.get("quizmaker.live.event.retention.oldest.seconds").gauge().value())
                .isEqualTo(Duration.ofDays(91).toSeconds());
        assertThat(outboxEventIds(first.id())).containsExactly(original.toString());
        assertThat(outboxEventIds(peer.id())).containsExactly(peerEvent);
        assertThat(outboxDeadLetter(peer.id())).isEqualTo(quarantine);

        makeOutboxReady(first.id());
        var restarted = newLiveSse();
        assertThat(outboxDelivery((route, event) -> {
            assertThat(event.eventId()).isEqualTo(original);
            return restarted.publish(route, event);
        }).deliverBatch(1)).isOne();
        assertThat(deliveredOutboxVersion(first.id())).isEqualTo(2L);
        assertThat(atLiveConnectionTime(now, () -> retentionWorker(new SimpleMeterRegistry()).poll(3))).isOne();
        assertThat(outboxEventIds(first.id())).isEmpty();
        assertThat(outboxEventIds(peer.id())).containsExactly(peerEvent);
    }

    @Test void liveRetentionHoldsRequireCurrentAuthorityAndAuditExactScopedChanges() {
        var session = startedLiveRoundSession();
        var peer = startLiveRoundSession(session.revisionId());
        rounds.openNext(roundCommand(session, 1));
        assertThat(outboxDelivery(newLiveSse()).deliverBatch(1)).isOne();
        var event = outboxEventIds(session.id()).get(0);
        var now = databaseTime();
        setRetainedEventTime(event, now.minus(91, ChronoUnit.DAYS));
        UUID hold = UUID.randomUUID();
        UUID overlap = UUID.randomUUID();
        UUID renewal = UUID.randomUUID();
        UUID release = UUID.randomUUID();
        var end = now.plusSeconds(60);
        var extended = now.plusSeconds(120);
        SecurityContextHolder.clearContext();
        rejectRetentionHold(() -> liveHolds.place(session.id(), hold, LiveEventHoldReason.LEGAL, end),
                LiveEventHoldException.Reason.UNAUTHENTICATED);
        authenticateLive(username);
        rejectRetentionHold(() -> liveHolds.place(session.id(), hold, LiveEventHoldReason.LEGAL, end),
                LiveEventHoldException.Reason.FORBIDDEN);
        assertThat(count("live_event_retention_hold_audit")).isZero();
        UUID operator = user("pub-live-retention-operator", false);
        grant(operator, "LIVE_EVENT_HOLD_MANAGE");
        authenticateLive("pub-live-retention-operator");
        atLiveConnectionTime(now, () -> {
            liveHolds.place(session.id(), hold, LiveEventHoldReason.LEGAL, end);
            liveHolds.place(session.id(), hold, LiveEventHoldReason.LEGAL, end);
            liveHolds.place(session.id(), overlap, LiveEventHoldReason.SECURITY, end);
            liveHolds.renew(session.id(), renewal, hold, extended);
            rejectRetentionHold(() -> liveHolds.renew(session.id(), renewal, hold, extended.plusSeconds(1)),
                    LiveEventHoldException.Reason.CONFLICT);
            rejectRetentionHold(() -> liveHolds.release(peer.id(), release, overlap),
                    LiveEventHoldException.Reason.NOT_FOUND);
            liveHolds.release(session.id(), release, overlap);
            liveHolds.release(session.id(), release, overlap);
            return null;
        });
        assertThat(sql.queryForList("""
                SELECT operation FROM live_event_retention_hold_audit
                WHERE session_id=UUID_TO_BIN(?) AND actor_id=UUID_TO_BIN(?)
                """, String.class, session.id().toString(), operator.toString()))
                .containsExactlyInAnyOrder("PLACE", "PLACE", "RENEW", "RELEASE");
        assertThat(count("live_event_retention_holds")).isEqualTo(2);
        sql.update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", operator.toString());
        rejectRetentionHold(() -> liveHolds.release(session.id(), release, overlap),
                LiveEventHoldException.Reason.FORBIDDEN);
        var registry = new SimpleMeterRegistry();
        assertThat(atLiveConnectionTime(extended.minusNanos(1_000), () -> retentionWorker(registry).poll(2))).isZero();
        assertThat(retentionSamples(registry, "held")).isOne();
        assertThat(outboxEventIds(session.id())).containsExactly(event);
        assertThat(atLiveConnectionTime(extended, () -> retentionWorker(registry).poll(2))).isOne();
        assertThat(outboxEventIds(session.id())).isEmpty();
        assertThat(count("live_event_retention_hold_audit")).isEqualTo(4);
    }

    @Test void liveRetentionOperatorGrantSurvivesStartupRoleReconciliation() {
        var session = startedLiveRoundSession();
        UUID operator = user("pub-live-hold-operator", false);
        String operatorRole = "PUB-LIVE-EVENT-HOLD-OPERATOR";
        sql.update("INSERT INTO roles (role_name,is_default) VALUES (?,FALSE)", operatorRole);
        Long custom = sql.queryForObject("SELECT role_id FROM roles WHERE role_name=?", Long.class, operatorRole);
        Long managed = sql.queryForObject("SELECT role_id FROM roles WHERE role_name='ROLE_ADMIN'", Long.class);
        Long holdPermission = permissions.getPermissionByName("LIVE_EVENT_HOLD_MANAGE").getPermissionId();
        permissions.assignPermissionToRole(custom, holdPermission);
        permissions.assignPermissionToRole(managed, holdPermission);
        sql.update("INSERT INTO user_roles (user_id,role_id) VALUES (UUID_TO_BIN(?),?)", operator.toString(), custom);
        try {
            var rolePolicy = new PolicyReconciliationServiceImpl(beans.getBean(RoleRepository.class),
                    beans.getBean(PermissionRepository.class), permissions, json, new XssSanitizer());
            var result = tx.execute(status -> rolePolicy.reconcileAll());
            assertThat(result.success()).isTrue();
            assertThat(permissions.getRolePermissions(managed)).noneMatch(
                    item -> item.getPermissionName().equals("LIVE_EVENT_HOLD_MANAGE"));
            assertThat(permissions.getRolePermissions(custom)).extracting("permissionName")
                    .containsExactly("LIVE_EVENT_HOLD_MANAGE");

            authenticateLive("pub-live-hold-operator");
            liveHolds.place(session.id(), UUID.randomUUID(), LiveEventHoldReason.LEGAL, databaseTime().plusSeconds(60));
            assertThat(sql.queryForObject("""
                    SELECT COUNT(*) FROM live_event_retention_hold_audit
                    WHERE session_id=UUID_TO_BIN(?) AND actor_id=UUID_TO_BIN(?) AND operation='PLACE'
                    """, Integer.class, session.id().toString(), operator.toString())).isOne();
        } finally {
            sql.update("DELETE FROM role_permissions WHERE role_id=? AND permission_id=?", managed, holdPermission);
        }
    }

    @Test void liveRetentionReturnsTheCommittedDeletionWhenOneMeterCannotBeRegistered() {
        var session = startedLiveRoundSession();
        rounds.openNext(roundCommand(session, 1));
        assertThat(outboxDelivery(newLiveSse()).deliverBatch(1)).isOne();
        var event = outboxEventIds(session.id()).get(0);
        var now = databaseTime();
        setRetainedEventTime(event, now.minus(91, ChronoUnit.DAYS));
        var registry = new SimpleMeterRegistry();
        var rejected = new AtomicInteger();
        registry.config().meterFilter(new MeterFilter() {
            @Override public Meter.Id map(Meter.Id id) {
                if (id.getName().equals("quizmaker.live.event.retention.events") && "examined".equals(id.getTag("outcome"))) {
                    rejected.incrementAndGet();
                    throw new IllegalStateException("Synthetic counter registration failure");
                }
                return id;
            }
        });

        assertThat(atLiveConnectionTime(now, () -> retentionWorker(registry).poll(1))).isOne();
        assertThat(rejected.get()).isOne();
        assertThat(outboxEventIds(session.id())).isEmpty();
        assertThat(sql.queryForObject("SELECT BIN_TO_UUID(after_event_id) FROM live_event_retention_cursor WHERE id=1",
                String.class)).isEqualTo(event);
        assertThat(retentionSamples(registry, "expired")).isOne();
        assertThat(atLiveConnectionTime(now, () -> retentionWorker(registry).poll(1))).isZero();
        assertThat(retentionSamples(registry, "expired")).isOne();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveRetentionRecoversTheDurableDeletionAndPositionAfterAnUnknownCommit(boolean committed) {
        var session = startedLiveRoundSession();
        rounds.openNext(roundCommand(session, 1));
        assertThat(outboxDelivery(newLiveSse()).deliverBatch(1)).isOne();
        var event = outboxEventIds(session.id()).get(0);
        var now = databaseTime();
        setRetainedEventTime(event, now.minus(91, ChronoUnit.DAYS));
        var fault = new LiveCommitFault("""
                SELECT COUNT(*) FROM live_event_retention_cursor c
                WHERE c.id=1 AND c.after_event_id=UUID_TO_BIN(?)
                    AND NOT EXISTS (SELECT 1 FROM live_round_outbox_events e WHERE e.event_id=c.after_event_id)
                """, UUID.fromString(event), committed, new AtomicBoolean());
        var registry = new SimpleMeterRegistry();
        var worker = new LiveEventRetentionImpl(new JdbcLiveEventRetentionRepository(sql), retentionTransactions(), registry, retention);
        CountingSource.liveCommitFault.set(fault);
        try {
            assertThatThrownBy(() -> atLiveConnectionTime(now, () -> worker.poll(1)))
                    .isInstanceOf(org.springframework.dao.TransientDataAccessResourceException.class)
                    .hasMessageNotContaining("Test lost Live commit acknowledgement");
        } finally {
            CountingSource.liveCommitFault.remove();
        }
        assertThat(fault.reached()).isTrue();
        assertThat(outboxEventIds(session.id())).hasSize(committed ? 0 : 1);
        assertThat(sql.queryForObject("SELECT BIN_TO_UUID(after_event_id) FROM live_event_retention_cursor WHERE id=1",
                String.class)).isEqualTo(committed ? event : null);
        assertThat(registry.find("quizmaker.live.event.retention.events").counter()).isNull();
        assertThat(atLiveConnectionTime(now, () -> retentionWorker(registry).poll(1))).isEqualTo(committed ? 0 : 1);
        assertThat(outboxEventIds(session.id())).isEmpty();
        assertThat(count("live_round_transitions")).isOne();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveRetentionHoldAndItsAuditRecoverTogetherOnExactRetry(boolean committed) {
        var session = startedLiveRoundSession();
        grant(ownerId, "LIVE_EVENT_HOLD_MANAGE");
        authenticateLive(username);
        UUID hold = UUID.randomUUID();
        var end = databaseTime().plusSeconds(120);
        var fault = new LiveCommitFault("""
                SELECT COUNT(*) FROM live_event_retention_hold_audit a
                JOIN live_event_retention_holds h ON h.session_id=a.session_id AND h.hold_id=a.hold_id
                WHERE a.command_id=UUID_TO_BIN(?) AND a.operation='PLACE' AND h.ends_at=a.ends_at
                """, hold, committed, new AtomicBoolean());
        var service = new LiveEventHoldServiceImpl(new JdbcLiveEventRetentionRepository(sql),
                beans.getBean(AuthenticatedUserLookup.class), retentionTransactions());
        CountingSource.liveCommitFault.set(fault);
        try {
            assertThatThrownBy(() -> service.place(session.id(), hold, LiveEventHoldReason.SECURITY, end))
                    .isInstanceOf(org.springframework.dao.TransientDataAccessResourceException.class)
                    .hasMessageNotContaining("Test lost Live commit acknowledgement");
        } finally {
            CountingSource.liveCommitFault.remove();
        }
        assertThat(fault.reached()).isTrue();
        assertThat(count("live_event_retention_holds")).isEqualTo(committed ? 1 : 0);
        assertThat(count("live_event_retention_hold_audit")).isEqualTo(committed ? 1 : 0);
        liveHolds.place(session.id(), hold, LiveEventHoldReason.SECURITY, end);
        assertThat(count("live_event_retention_holds")).isOne();
        assertThat(count("live_event_retention_hold_audit")).isOne();
    }

    @Test void liveRetentionPersistsBoundedProgressPastAnUncommittedHoldInAnotherSession() throws Exception {
        UUID[] items = new UUID[12];
        Arrays.setAll(items, index -> question(QuestionType.TRUE_FALSE, null));
        var revision = service.publish(command(0, items)).publication().revision().id();
        authenticateLive(username);
        grant(ownerId, "LIVE_EVENT_HOLD_MANAGE");
        var first = startLiveRoundSession(revision);
        var peer = startLiveRoundSession(revision);
        rounds.openNext(roundCommand(first, 1));
        var peerOpen = rounds.openNext(roundCommand(peer, 1));
        var closed = rounds.forceClose(roundCommand(peer, peerOpen.version()), "Close peer fixture");
        assertThat(outboxDelivery(newLiveSse()).deliverBatch(3)).isEqualTo(3);
        String firstEvent = outboxEventIds(first.id()).get(0);
        var peerEvents = outboxEventIds(peer.id());
        var now = databaseTime();
        var sameTime = now.minus(91, ChronoUnit.DAYS);
        setRetainedEventTime(firstEvent, sameTime.minusSeconds(1));
        for (var event : peerEvents) setRetainedEventTime(event, sameTime);

        var scope = control.scope(first.id());
        var stale = retention.preview(scope, Kind.EVENT, null, 1).eligible().get(0);
        var holdGate = new Gate();
        var registry = new SimpleMeterRegistry();
        var pages = new ArrayList<String>();
        CountingSource.retentionReads.set(pages);
        try (var workers = new TestWorkers()) {
            var placement = workers.executor.submit(() -> {
                authenticateLive(username);
                CountingSource.questionBeforeCommit.set(holdGate);
                try {
                    liveHolds.place(first.id(), UUID.randomUUID(), LiveEventHoldReason.LEGAL, now.plusSeconds(60));
                } finally {
                    CountingSource.questionBeforeCommit.remove();
                    SecurityContextHolder.clearContext();
                }
            });
            try {
                await(holdGate.entered);
                assertThat(count("live_event_retention_hold_audit")).isZero();
                assertThat(atLiveConnectionTime(now, () -> retentionWorker(registry).poll(1))).isZero();
                assertThat(retentionSamples(registry, "blocked")).isOne();
                assertThat(atLiveConnectionTime(now, () -> retentionWorker(registry).poll(1))).isOne();
                assertThat(outboxEventIds(peer.id())).hasSize(1);
                assertThat(outboxEventIds(first.id())).containsExactly(firstEvent);
            } finally {
                holdGate.release.countDown();
            }
            placement.get(10, TimeUnit.SECONDS);
        } finally {
            CountingSource.retentionReads.remove();
        }
        assertThat(retention.remove(new LiveRetentionService.Command(UUID.randomUUID(), scope, stale)).outcome())
                .isEqualTo(LiveRetentionService.Outcome.PENDING);
        assertThat(outboxEventIds(first.id())).containsExactly(firstEvent);
        assertThat(count("live_retention_receipts")).isOne();
        assertThat(pages).hasSize(3);
        var old = LocalDateTime.ofInstant(sameTime.minusSeconds(1), ZoneOffset.UTC);
        assertThat(retentionPlan(pages.get(0), 1).get("type")).isEqualTo("index");
        assertThat(retentionPlan(pages.get(1), old, firstEvent, 1).get("type")).isEqualTo("range");
        assertThat(retentionPlan(pages.get(2), old, 1).get("type")).isEqualTo("range");
        assertThat(count("live_event_retention_hold_audit")).isOne();
        assertThat(atLiveConnectionTime(now, () -> retentionWorker(registry).poll(1))).isOne();
        assertThat(outboxEventIds(peer.id())).isEmpty();

        for (int round = 1; round < items.length; round++) {
            var opened = rounds.openNext(roundCommand(peer, closed.version()));
            closed = rounds.forceClose(roundCommand(peer, opened.version()), "Close next peer round");
        }
        assertThat(outboxDelivery(newLiveSse()).deliverBatch(22)).isEqualTo(22);
        for (var event : outboxEventIds(peer.id())) setRetainedEventTime(event, sameTime.plusNanos(1_000));
        // The cursor survives service recreation. Work on a larger backlog is still limited to one row per poll.
        double examinedBefore = retentionSamples(registry, "examined");
        assertThat(atLiveConnectionTime(now, () -> retentionWorker(registry).poll(1))).isOne();
        assertThat(retentionSamples(registry, "examined") - examinedBefore).isOne();
        assertThat(outboxEventIds(peer.id())).hasSize(21);
        assertThat(outboxEventIds(first.id())).containsExactly(firstEvent);
    }

    @Test void liveRetentionMigrationPreservesARealV175WriterAndSseEvidence() {
        var session = startedLiveRoundSession();
        removeLiveRetentionMigration();
        List<String> events;
        try {
            var opened = rounds.openNext(roundCommand(session, 1));
            assertThat(outboxDelivery(newLiveSse()).deliverBatch(1)).isOne();
            rounds.forceClose(roundCommand(session, opened.version()), "Close V175 fixture");
            events = outboxEventIds(session.id());
            assertThat(events).hasSize(2);
        } finally {
            assertThat(flyway.migrate().migrationsExecuted).isOne();
        }
        assertThat(outboxEventIds(session.id())).containsExactlyElementsOf(events);
        assertThat(sseAcceptances(UUID.fromString(events.get(0)))).isOne();
        assertThat(deliveredOutboxVersion(session.id())).isEqualTo(2L);
        assertThat(sql.queryForObject("""
                SELECT COUNT(*) FROM role_permissions rp JOIN permissions p ON p.permission_id=rp.permission_id
                WHERE p.permission_name='LIVE_EVENT_HOLD_MANAGE'
                """, Integer.class)).isZero();
        var now = databaseTime();
        for (var event : events) setRetainedEventTime(event, now.minus(91, ChronoUnit.DAYS));
        assertThat(atLiveConnectionTime(now, () -> retentionWorker(new SimpleMeterRegistry()).poll(5))).isOne();
        assertThat(outboxEventIds(session.id())).containsExactly(events.get(1));
        assertThat(outboxDelivery(newLiveSse()).deliverBatch(1)).isOne();
        assertThat(atLiveConnectionTime(now, () -> retentionWorker(new SimpleMeterRegistry()).poll(5))).isOne();
    }

    @Test void liveRetentionRevisitsTheOldestHoldBeforeStartingOnNewlyExpiredEvents() {
        var first = startedLiveRoundSession();
        rounds.openNext(roundCommand(first, 1));
        var peer = startLiveRoundSession(first.revisionId());
        var opened = rounds.openNext(roundCommand(peer, 1));
        rounds.forceClose(roundCommand(peer, opened.version()), "Close peer fixture");
        assertThat(outboxDelivery(newLiveSse()).deliverBatch(3)).isEqualTo(3);
        var now = databaseTime();
        var cutoff = now.minus(90, ChronoUnit.DAYS);
        var firstEvent = outboxEventIds(first.id()).get(0);
        var peerEvents = outboxEventIds(peer.id());
        setRetainedEventTime(firstEvent, cutoff.minusSeconds(2));
        setRetainedEventTime(peerEvents.get(0), cutoff.minusSeconds(1));
        setRetainedEventTime(peerEvents.get(1), cutoff.plusSeconds(1));
        grant(ownerId, "LIVE_EVENT_HOLD_MANAGE");
        authenticateLive(username);
        atLiveConnectionTime(now, () -> {
            liveHolds.place(first.id(), UUID.randomUUID(), LiveEventHoldReason.LEGAL, now.plusSeconds(5));
            return null;
        });
        assertThat(atLiveConnectionTime(now, () -> retentionWorker(new SimpleMeterRegistry()).poll(1))).isZero();
        var later = now.plusSeconds(6);
        assertThat(atLiveConnectionTime(later, () -> retentionWorker(new SimpleMeterRegistry()).poll(1))).isOne();
        assertThat(atLiveConnectionTime(later, () -> retentionWorker(new SimpleMeterRegistry()).poll(1))).isZero();
        assertThat(outboxEventIds(peer.id())).containsExactly(peerEvents.get(1));
        assertThat(atLiveConnectionTime(later, () -> retentionWorker(new SimpleMeterRegistry()).poll(1))).isOne();
        assertThat(outboxEventIds(first.id())).isEmpty();
        assertThat(outboxEventIds(peer.id())).containsExactly(peerEvents.get(1));
        assertThat(atLiveConnectionTime(later, () -> retentionWorker(new SimpleMeterRegistry()).poll(1))).isOne();
    }

    private Map<String, Object> retentionPlan(String page, Object... arguments) {
        var plan = sql.queryForMap("EXPLAIN " + page, arguments);
        assertThat(plan).containsEntry("key", "ix_live_outbox_retention");
        assertThat(plan.get("Extra").toString()).doesNotContain("filesort");
        return plan;
    }

    private LiveEventRetentionImpl retentionWorker(SimpleMeterRegistry registry) {
        return new LiveEventRetentionImpl(new JdbcLiveEventRetentionRepository(sql), transactions, registry, retention);
    }

    private SafeJpaTransactionManager retentionTransactions() {
        var manager = new SafeJpaTransactionManager();
        manager.setEntityManagerFactory(entityManagers);
        manager.afterPropertiesSet();
        return manager;
    }

    private void setRetainedEventTime(String event, Instant queuedAt) {
        assertThat(sql.update("UPDATE live_round_outbox_events SET queued_at=? WHERE event_id=UUID_TO_BIN(?)",
                LocalDateTime.ofInstant(queuedAt, ZoneOffset.UTC), event)).isOne();
    }

    private static <T> T atLiveConnectionTime(Instant time, Supplier<T> operation) {
        CountingSource.questionTime.set(time);
        try {
            return operation.get();
        } finally {
            CountingSource.questionTime.remove();
        }
    }

    private static double retentionSamples(SimpleMeterRegistry registry, String outcome) {
        return registry.get("quizmaker.live.event.retention.events").tag("outcome", outcome).counter().count();
    }

    private static void rejectRetentionHold(Runnable command, LiveEventHoldException.Reason expected) {
        assertThatThrownBy(command::run).isInstanceOfSatisfying(LiveEventHoldException.class,
                failure -> assertThat(failure.reason()).isEqualTo(expected));
    }

    @Test void liveResumeMeasuresEventAgeOnTheDatabaseClockDespiteApplicationClockSkew() {
        var session = startedLiveRoundSession();
        var slowClock = Clock.fixed(databaseTime().minusSeconds(60), ZoneOffset.UTC);
        var registry = new SimpleMeterRegistry();
        new ApplicationContextRunner().withUserConfiguration(LiveResumeServiceImpl.class)
                .withPropertyValues(LiveResumeService.HTTP_ENABLED + "=true")
                .withBean(LiveSnapshotProjection.class, () -> beans.getBean(LiveSnapshotProjection.class))
                .withBean(LiveResumeCursor.class, () -> beans.getBean(LiveResumeCursor.class))
                .withBean(LiveRoundOutboxRepository.class, () -> liveOutbox)
                .withBean(PlatformTransactionManager.class, () -> transactions)
                .withBean(Clock.class, () -> slowClock)
                .withBean(SimpleMeterRegistry.class, () -> registry)
                .run(context -> {
                    var resume = context.getBean(LiveResumeService.class);
                    String cursor = resume.host(quizId, session.id(), null).cursor().token();
                    var open = rounds.openNext(roundCommand(session, 1));
                    assertThat(sql.update("""
                            UPDATE live_round_outbox_events SET queued_at=UTC_TIMESTAMP(6)-INTERVAL 20 SECOND
                            WHERE session_id=UUID_TO_BIN(?) AND round_version=?
                            """, session.id().toString(), open.version())).isOne();
                    Instant queuedAt = sql.queryForObject("""
                            SELECT queued_at FROM live_round_outbox_events WHERE session_id=UUID_TO_BIN(?) AND round_version=?
                            """, LocalDateTime.class, session.id().toString(), open.version()).toInstant(ZoneOffset.UTC);
                    var before = databaseTime();
                    assertThat(resume.host(quizId, session.id(), cursor).events())
                            .extracting(LiveEventTransport.Event::sequence).containsExactly(open.version());
                    var after = databaseTime();

                    var lag = registry.get("quizmaker.live.resume.oldest.event.lag.seconds").tag("format", "1").summary();
                    assertThat(lag.count()).isOne();
                    assertThat(lag.totalAmount()).isBetween(Duration.between(queuedAt, before).toNanos() / 1_000_000_000.0,
                            Duration.between(queuedAt, after).toNanos() / 1_000_000_000.0);
                });
    }

    @Test void liveResumeUsesABoundedFailureWhenTheReplayQueryCannotReadCommittedEvents() {
        var session = startedLiveRoundSession();
        var cursor = liveResume.host(quizId, session.id(), null).cursor().token();
        var open = rounds.openNext(roundCommand(session, 1));
        var unavailable = metrics.counter("quizmaker.live.resume.read", "outcome", "unavailable", "format", "1");
        double unavailableBefore = unavailable.count();
        var probe = new ResumeQueryProbe(true);
        CountingSource.resumeReads.set(probe);
        try {
            assertThatThrownBy(() -> liveResume.host(quizId, session.id(), cursor))
                    .isInstanceOfSatisfying(LiveAdmissionException.class, failure -> {
                        assertThat(failure.reason()).isEqualTo(LiveAdmissionException.Reason.UNAVAILABLE);
                        assertThat(failure.getCause()).isNull();
                    });
        } finally {
            CountingSource.resumeReads.remove();
        }
        assertThat(probe.statements).hasSize(1);
        assertThat(unavailable.count()).isEqualTo(unavailableBefore + 1);
        var replay = liveResume.host(quizId, session.id(), cursor);
        assertThat(replay.snapshot().roundVersion()).isEqualTo(open.version());
        assertThat(replay.events()).singleElement().satisfies(event ->
                assertThat(outboxEventIds(session.id())).containsExactly(event.eventId().toString()));
    }

    @Test void liveResumeRecordsTheSameUnavailableOutcomeWhenEitherRoleCannotReadTheSession() {
        var fixture = liveAnswerFixture(2, null, QuestionType.TRUE_FALSE, databaseTime().minusSeconds(120));
        UUID sessionId = fixture.session().id();
        String grant = fixture.firstGrant().credential();
        authenticateLive("pub-response-first");
        String participantCursor = liveResume.participant(sessionId, grant, null).cursor().token();
        authenticateLive(username);
        String hostCursor = liveResume.host(quizId, sessionId, null).cursor().token();
        var closed = expiry.closeDue(sessionId, UUID.randomUUID(), fixture.open().version());
        var unavailable = metrics.counter("quizmaker.live.resume.read", "outcome", "unavailable", "format", "1");
        var failed = metrics.counter("quizmaker.live.resume.read", "outcome", "failed", "format", "1");
        double unavailableBefore = unavailable.count();
        double failedBefore = failed.count();
        double unavailableAfterParticipant;

        // Both authorized reads need this table even though their authority checks use different repositories.
        sql.execute("RENAME TABLE live_sessions TO live_sessions_unavailable");
        try {
            authenticateLive("pub-response-first");
            rejectAdmission(() -> liveResume.participant(sessionId, grant, participantCursor),
                    LiveAdmissionException.Reason.UNAVAILABLE);
            unavailableAfterParticipant = unavailable.count();
            authenticateLive(username);
            rejectAdmission(() -> liveResume.host(quizId, sessionId, hostCursor),
                    LiveAdmissionException.Reason.UNAVAILABLE);
        } finally {
            sql.execute("RENAME TABLE live_sessions_unavailable TO live_sessions");
        }

        assertThat(unavailableAfterParticipant).isEqualTo(unavailableBefore + 1);
        assertThat(unavailable.count()).isEqualTo(unavailableAfterParticipant + 1);
        assertThat(failed.count()).isEqualTo(failedBefore);
        authenticateLive("pub-response-first");
        var participant = liveResume.participant(sessionId, grant, participantCursor);
        authenticateLive(username);
        var host = liveResume.host(quizId, sessionId, hostCursor);
        assertThat(participant.mode()).isEqualTo(LiveResumeService.Mode.REPLAY);
        assertThat(host.mode()).isEqualTo(LiveResumeService.Mode.REPLAY);
        assertThat(participant.events()).extracting(LiveEventTransport.Event::sequence).containsExactly(closed.version());
        assertThat(host.events()).isEqualTo(participant.events());
    }

    @Test void liveResumeWaitsForItsOwnRoundCommitWhileTheSameQuizPeerCanRead() throws Exception {
        var session = startedLiveRoundSession();
        var peer = startLiveRoundSession(session.revisionId());
        var cursor = liveResume.host(quizId, session.id(), null).cursor().token();
        var gate = new Gate();
        try (var workers = new TestWorkers()) {
            var writer = workers.executor.submit(() -> {
                authenticateLive(username);
                return rc().execute(status -> {
                    var opened = rounds.openNext(roundCommand(session, 1));
                    gate.entered.countDown();
                    await(gate.release);
                    return opened;
                });
            });
            try {
                assertThat(gate.entered.await(10, TimeUnit.SECONDS)).isTrue();
                var independent = workers.executor.submit(() -> {
                    authenticateLive(username);
                    return liveResume.host(quizId, peer.id(), null);
                });
                assertThat(independent.get(10, TimeUnit.SECONDS).snapshot().phase()).isEqualTo(Phase.READY);
                var reader = workers.executor.submit(() -> {
                    authenticateLive(username);
                    return liveResume.host(quizId, session.id(), cursor);
                });
                awaitLiveSessionRowWait("S", "X");
                assertThat(reader.isDone()).isFalse();
                assertThat(outboxEventIds(session.id())).isEmpty();

                gate.release.countDown();
                var committed = writer.get(10, TimeUnit.SECONDS);
                var result = reader.get(10, TimeUnit.SECONDS);
                assertThat(result.snapshot().roundVersion()).isEqualTo(committed.version());
                assertThat(result.events()).singleElement().satisfies(event -> {
                    assertThat(event.sequence()).isEqualTo(committed.version());
                    assertThat(outboxEventIds(session.id())).containsExactly(event.eventId().toString());
                });
            } finally {
                gate.release.countDown();
            }
        }
    }

    @Test void liveOutboxFailureAfterEnqueueRollsBackTheRoundAndTheSameCommandCanSucceed() {
        var session = startedLiveRoundSession();
        var open = roundCommand(session, 1);
        faults.failOutboxAppend = true;
        rejectRound(() -> rounds.openNext(open), LiveRoundException.Reason.UNAVAILABLE);
        assertThat(faults.reached).isTrue();
        assertThat(count("live_round_transitions")).isZero();
        assertThat(count("live_round_outbox_events")).isZero();
        assertThat(count("live_round_outbox_streams")).isZero();

        faults.failOutboxAppend = false;
        var result = restartedRounds().openNext(open);
        assertThat(restartedRounds().openNext(open)).isEqualTo(result);
        rejectRound(() -> restartedRounds().openNext(new LiveRoundService.Command(
                quizId, session.id(), open.commandId(), 2)), LiveRoundException.Reason.CONFLICT);
        assertThat(count("live_round_transitions")).isOne();
        assertThat(outboxEventIds(session.id())).hasSize(1);
    }

    @Test void liveOutboxPublishesHostAndRecoveryTransitionsInOrderWithOnlySafeFields() {
        var fixture = liveAnswerFixture(2, null, QuestionType.TRUE_FALSE, databaseTime().minusSeconds(200));
        var session = fixture.session();
        var closed = expiry.closeDue(session.id(), UUID.randomUUID(), fixture.open().version());
        var next = rounds.openNext(roundCommand(session, closed.version()));
        var reason = "private moderation " + UUID.randomUUID();
        var finished = rounds.forceClose(roundCommand(session, next.version()), reason);
        assertThat(finished.phase()).isEqualTo(Phase.FINISHED);

        List<LiveEventTransport.Event> sent = new ArrayList<>();
        var delivery = outboxDelivery((route, event) -> {
            assertThat(route).isEqualTo(session.id());
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            var envelope = json.valueToTree(event);
            var fields = new ArrayList<String>();
            envelope.fieldNames().forEachRemaining(fields::add);
            assertThat(fields).containsExactlyInAnyOrder("eventId", "sequence", "formatVersion", "type");
            assertThat(envelope.toString()).doesNotContain(session.id().toString(), reason, next.round().itemId().toString());
            assertThat(event.type()).isEqualTo(LiveEventTransport.Type.ROUND_STATE_CHANGED);
            assertThat(event.formatVersion()).isOne();
            sent.add(event);
            return LiveEventTransport.Result.ACCEPTED;
        });
        assertThatThrownBy(() -> rc().executeWithoutResult(status -> delivery.deliverBatch(1)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(delivery.deliverBatch(5)).isEqualTo(4);
        assertThat(delivery.deliverBatch(5)).isZero();
        assertThat(sent).extracting(LiveEventTransport.Event::sequence).containsExactly(2L, 3L, 4L, 5L);
        assertThat(sent).extracting(event -> event.eventId().toString()).containsExactlyElementsOf(outboxEventIds(session.id()));
        assertThat(deliveredOutboxVersion(session.id())).isEqualTo(finished.version());
    }

    @Test void liveOutboxSlowTransportDoesNotBlockRealRecoveryOfAnotherSession() {
        var sending = startedLiveRoundSession();
        rounds.openNext(roundCommand(sending, 1));
        var transportGate = new Gate();
        LiveEventTransport transport = (route, event) -> {
            if (route.equals(sending.id())) {
                transportGate.entered.countDown();
                await(transportGate.release);
            }
            return LiveEventTransport.Result.ACCEPTED;
        };
        outboxContext(transport, new SimpleMeterRegistry(), clock)
                .withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class))
                .withUserConfiguration(LiveSchedulingTestConfig.class, LiveEventDeliveryScheduler.class,
                        LiveRoundRecoveryScheduler.class, LiveOutboxSchedulingConfig.class)
                .withBean(LiveRoundRecovery.class, () -> liveRecovery)
                .withPropertyValues("quizmaker.live.outbox.batch-size=1", "quizmaker.live.outbox.poll-delay=10000",
                        "quizmaker.live.recovery.enabled=true",
                        "quizmaker.live.recovery.batch-size=5", "quizmaker.live.recovery.poll-delay=100")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var scheduler = context.getBean("taskScheduler", ThreadPoolTaskScheduler.class);
                    assertThat(scheduler.getScheduledThreadPoolExecutor().getCorePoolSize()).isOne();
                    try {
                        await(transportGate.entered);
                        var peer = atLiveTime(databaseTime().minusSeconds(60), () -> {
                            var session = startLiveRoundSession(sending.revisionId());
                            return rounds.openNext(roundCommand(session, 1));
                        });
                        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
                            var closed = roundFacts.latest(peer.sessionId()).orElseThrow();
                            assertThat(closed.operation()).isEqualTo(LiveRoundRepository.Operation.EXPIRE);
                            assertThat(closed.progress().phase()).isEqualTo(Phase.FINISHED);
                            assertThat(closed.progress().round().closedAt()).isEqualTo(peer.round().deadline());
                        });
                        assertThat(deliveredOutboxVersion(sending.id())).isNull();
                    } finally {
                        transportGate.release.countDown();
                    }
                    org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5))
                            .untilAsserted(() -> assertThat(deliveredOutboxVersion(sending.id())).isEqualTo(2));
                });
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableScheduling
    static class LiveSchedulingTestConfig { }

    @Test void liveOutboxPersistsTheApprovedBackoffAndStopsOnlyTheExhaustedStream() {
        var session = startedLiveRoundSession();
        var opened = rounds.openNext(roundCommand(session, 1));
        rounds.forceClose(roundCommand(session, opened.version()), "test");
        List<UUID> attempts = new ArrayList<>();
        LiveEventTransport unavailable = (route, event) -> {
            assertThat(route).isEqualTo(session.id());
            attempts.add(event.eventId());
            return LiveEventTransport.Result.RETRYABLE_FAILURE;
        };
        for (int delay : List.of(1, 5, 15)) {
            var before = databaseTime();
            assertThat(outboxDelivery(unavailable).deliverBatch(1)).isOne();
            var readyAt = sql.queryForObject("SELECT ready_at FROM live_round_outbox_streams WHERE session_id=UUID_TO_BIN(?)",
                    LocalDateTime.class, session.id().toString()).toInstant(ZoneOffset.UTC);
            assertThat(readyAt).isBetween(before.plusSeconds(delay), databaseTime().plusSeconds(delay));
            makeOutboxReady(session.id());
        }
        assertThat(outboxDelivery(unavailable).deliverBatch(1)).isOne();
        assertThat(outboxDeadLetter(session.id())).isEqualTo("RETRIES_EXHAUSTED");
        assertThat(attempts).containsOnly(UUID.fromString(outboxEventIds(session.id()).get(0))).hasSize(4);
        assertThat(deliveredOutboxVersion(session.id())).isNull();
        assertThat(rounds.read(quizId, session.id()).phase()).isEqualTo(Phase.FINISHED);

        var peer = startLiveRoundSession(session.revisionId());
        rounds.openNext(roundCommand(peer, 1));
        var delivery = outboxDelivery((route, event) -> {
            assertThat(route).isEqualTo(peer.id());
            return LiveEventTransport.Result.ACCEPTED;
        });
        assertThat(delivery.deliverBatch(5)).isOne();
        assertThat(deliveredOutboxVersion(peer.id())).isEqualTo(2);
        assertThat(deliveredOutboxVersion(session.id())).isNull();
    }

    @Test void liveOutboxIgnoresAStaleClaimAndTheAdapterDeduplicatesAcceptanceAfterRestart() throws Exception {
        var session = startedLiveRoundSession();
        var opened = rounds.openNext(roundCommand(session, 1));
        var peer = startLiveRoundSession(session.revisionId());
        rounds.openNext(roundCommand(peer, 1));

        var entered = new Gate();
        Set<UUID> accepted = ConcurrentHashMap.newKeySet();
        List<LiveEventTransport.Event> sameStreamCalls = new CopyOnWriteArrayList<>();
        var oldWorker = outboxDelivery((route, event) -> {
            assertThat(route).isEqualTo(session.id());
            accepted.add(event.eventId());
            sameStreamCalls.add(event);
            entered.entered.countDown();
            await(entered.release);
            throw new IllegalStateException("transport lost acceptance acknowledgement");
        });
        var newWorker = outboxDelivery((route, event) -> {
            if (route.equals(session.id())) sameStreamCalls.add(event);
            accepted.add(event.eventId());
            return LiveEventTransport.Result.ACCEPTED;
        });
        // Fix due ordering across MySQL clocks with equal timestamp resolutions.
        sql.update("UPDATE live_round_outbox_streams SET ready_at=ready_at-INTERVAL 1 SECOND WHERE session_id=UUID_TO_BIN(?)",
                session.id().toString());
        try (var workers = new TestWorkers()) {
            var original = workers.executor.submit(() -> oldWorker.deliverBatch(1));
            try {
                await(entered.entered);
                rounds.forceClose(roundCommand(session, opened.version()), "test");
                assertThat(newWorker.deliverBatch(3)).isOne();
                assertThat(deliveredOutboxVersion(peer.id())).isEqualTo(2);
                assertThat(deliveredOutboxVersion(session.id())).isNull();
                makeOutboxReady(session.id());
                assertThat(newWorker.deliverBatch(3)).isEqualTo(2);
                assertThat(deliveredOutboxVersion(session.id())).isEqualTo(3);
            } finally {
                entered.release.countDown();
            }
            assertThat(original.get(10, TimeUnit.SECONDS)).isOne();
        }
        assertThat(sameStreamCalls).extracting(LiveEventTransport.Event::sequence).containsExactly(2L, 2L, 3L);
        assertThat(sameStreamCalls.get(0)).isEqualTo(sameStreamCalls.get(1));
        assertThat(accepted).hasSize(3);
        assertThat(deliveredOutboxVersion(session.id())).isEqualTo(3);
        assertThat(outboxDeadLetter(session.id())).isNull();
    }

    @Test void liveSseMigrationKeepsAnOutboxEventFromThePreviousWriter() {
        var session = startedLiveRoundSession();
        removeLiveSseMigration();
        List<String> originalEvents;
        try {
            rounds.openNext(roundCommand(session, 1));
            originalEvents = outboxEventIds(session.id());
            assertThat(originalEvents).hasSize(1);
        } finally {
            assertThat(flyway.migrate().migrationsExecuted).isEqualTo(2);
        }
        var eventId = UUID.fromString(originalEvents.get(0));
        assertThat(outboxEventIds(session.id())).containsExactlyElementsOf(originalEvents);
        assertThat(sseAcceptances(eventId)).isZero();
        assertThat(outboxDelivery(newLiveSse()).deliverBatch(1)).isOne();
        assertThat(sseAcceptances(eventId)).isOne();
        assertThat(deliveredOutboxVersion(session.id())).isEqualTo(2L);
    }

    @Test void liveSseRetriesTheAcceptedEventAfterRestartWithoutAnotherFrame() throws Exception {
        var fixture = liveAnswerFixture(2, null, QuestionType.TRUE_FALSE, databaseTime().minusSeconds(120));
        var session = fixture.session();
        var grant = fixture.firstGrant().credential();
        var transport = newLiveSse();
        var original = openLiveStream(liveSseMvc(transport), session.id(), grant, "pub-response-first");
        String eventId = outboxEventIds(session.id()).get(0);
        var deliveries = new ArrayList<LiveEventTransport.Event>();
        var worker = outboxDelivery((route, event) -> {
            deliveries.add(event);
            assertThat(transport.publish(route, event)).isEqualTo(LiveEventTransport.Result.ACCEPTED);
            assertThat(liveStreamEvents(original)).hasSize(1);
            throw new IllegalStateException("Lost acknowledgement after the SSE frame");
        });
        assertThat(worker.deliverBatch(1)).isOne();
        assertThat(liveStreamEvents(original).get(0).path("eventId").asText()).isEqualTo(eventId);
        assertThat(deliveredOutboxVersion(session.id())).isNull();
        assertThat(sseAcceptances(UUID.fromString(eventId))).isOne();

        makeOutboxReady(session.id());
        var restarted = newLiveSse();
        var connected = openLiveStream(liveSseMvc(restarted), session.id(), grant, "pub-response-first");
        assertThat(outboxDelivery((route, event) -> {
            assertThat(event).isEqualTo(deliveries.get(0));
            var result = restarted.publish(route, event);
            assertThat(result).isEqualTo(LiveEventTransport.Result.ACCEPTED);
            return result;
        }).deliverBatch(1)).isOne();
        assertThat(deliveredOutboxVersion(session.id())).isEqualTo(fixture.open().version());
        assertThat(liveStreamEvents(original)).hasSize(1);
        assertThat(liveStreamEvents(connected)).isEmpty();

        authenticateLive(username);
        var closed = expiry.closeDue(session.id(), UUID.randomUUID(), fixture.open().version());
        assertThat(outboxDelivery(restarted).deliverBatch(1)).isOne();
        assertThat(liveStreamEvents(connected)).singleElement()
                .satisfies(event -> assertThat(event.path("sequence").asLong()).isEqualTo(closed.version()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void liveSseReconcilesEitherAcceptanceCommitOutcome(boolean committed) throws Exception {
        var fixture = liveAnswerFixture(2);
        var session = fixture.session();
        var grant = fixture.firstGrant().credential();
        var sequence = fixture.open().version();
        var id = UUID.fromString(outboxEventIds(session.id()).get(0));
        var event = new LiveEventTransport.Event(id, sequence, 1, LiveEventTransport.Type.ROUND_STATE_CHANGED);
        String evidence = """
                SELECT COUNT(*) FROM live_round_outbox_events
                WHERE event_id=UUID_TO_BIN(?) AND transport_accepted_at IS NOT NULL
                """;
        var fault = new LiveCommitFault(evidence, id, committed, new AtomicBoolean());
        var manager = new SafeJpaTransactionManager();
        manager.setEntityManagerFactory(entityManagers);
        manager.afterPropertiesSet();
        var original = newLiveSse(manager);
        var firstConnection = openLiveStream(liveSseMvc(original), session.id(), grant, "pub-response-first");
        var interrupted = outboxDelivery((route, actual) -> {
            assertThat(actual).isEqualTo(event);
            CountingSource.liveCommitFault.set(fault);
            try {
                return original.publish(route, actual);
            } finally {
                CountingSource.liveCommitFault.remove();
            }
        });
        assertThat(interrupted.deliverBatch(1)).isOne();
        assertThat(fault.reached()).isTrue();
        assertThat(sseAcceptances(id)).isEqualTo(committed ? 1 : 0);
        assertThat(liveStreamEvents(firstConnection)).isEmpty();
        assertThat(deliveredOutboxVersion(session.id())).isNull();

        var restarted = newLiveSse();
        var secondConnection = openLiveStream(liveSseMvc(restarted), session.id(), grant, "pub-response-first");
        makeOutboxReady(session.id());
        assertThat(outboxDelivery((route, actual) -> {
            assertThat(actual).isEqualTo(event);
            return restarted.publish(route, actual);
        }).deliverBatch(1)).isOne();
        assertThat(sseAcceptances(id)).isOne();
        assertThat(deliveredOutboxVersion(session.id())).isEqualTo(sequence);
        assertThat(liveStreamEvents(secondConnection)).hasSize(committed ? 0 : 1);
        authenticateLive("pub-response-first");
        assertThat(liveResume.participant(session.id(), grant, null).snapshot().roundVersion()).isEqualTo(sequence);
    }

    private int sseAcceptances(UUID eventId) {
        return sql.queryForObject("""
                SELECT COUNT(*) FROM live_round_outbox_events
                WHERE event_id=UUID_TO_BIN(?) AND transport_accepted_at IS NOT NULL
                """, Integer.class, eventId.toString());
    }

    @ParameterizedTest
    @CsvSource({"false,false", "true,false", "false,true"})
    void liveSseDispatchDoesNotWaitForAnHttpResponseToClose(boolean unknownAcceptance, boolean closerInitiallyBusy)
            throws Exception {
        var fixture = liveAnswerFixture(2);
        var session = fixture.session();
        var peer = startLiveRoundSession(session.revisionId());
        var peerOpening = rounds.openNext(roundCommand(peer, 1));
        var originalId = UUID.fromString(outboxEventIds(session.id()).get(0));
        var peerId = UUID.fromString(outboxEventIds(peer.id()).get(0));
        assertThat(sql.update("""
                UPDATE live_round_outbox_streams SET ready_at=ready_at-INTERVAL 10 SECOND
                WHERE session_id=UUID_TO_BIN(?)
                """, session.id().toString())).isOne();

        var flush = new Gate();
        var delayFlush = new AtomicBoolean();
        var rejectNextWrite = new AtomicBoolean();
        var rejectNextClose = new AtomicBoolean(closerInitiallyBusy);
        var rejectedClose = new CountDownLatch(1);
        var closers = Executors.newSingleThreadExecutor();
        java.util.concurrent.Executor writers = command -> {
            if (rejectNextWrite.getAndSet(false)) throw new java.util.concurrent.RejectedExecutionException();
            command.run();
        };
        var transport = newLiveSse(transactions, writers, Runnable::run, command -> {
            if (rejectNextClose.getAndSet(false)) {
                rejectedClose.countDown();
                throw new java.util.concurrent.RejectedExecutionException();
            }
            closers.execute(command);
        });
        var fault = new LiveCommitFault("""
                SELECT COUNT(*) FROM live_round_outbox_events
                WHERE event_id=UUID_TO_BIN(?) AND transport_accepted_at IS NOT NULL
                """, originalId, true, new AtomicBoolean());
        jakarta.servlet.Filter slowResponse = (request, response, chain) -> {
            var http = (jakarta.servlet.http.HttpServletRequest) request;
            if (!http.getRequestURI().equals("/api/v2/live/sessions/" + session.id() + "/events")) {
                chain.doFilter(request, response);
                return;
            }
            chain.doFilter(request, new jakarta.servlet.http.HttpServletResponseWrapper(
                    (jakarta.servlet.http.HttpServletResponse) response) {
                @Override public void flushBuffer() throws java.io.IOException {
                    if (delayFlush.get()) {
                        flush.entered.countDown();
                        await(flush.release);
                    }
                    super.flushBuffer();
                }
            });
        };
        try (var workers = new TestWorkers()) {
            var api = MockMvcBuilders.standaloneSetup(new LiveEventStreamController(transport))
                    .addFilters(slowResponse).build();
            var original = openSse(api, get(LiveEventStreamController.PARTICIPANT, session.id())
                    .header("Authorization", "Bearer pub-response-first")
                    .header("X-Live-Join-Grant", fixture.firstGrant().credential()));
            var neighbor = openSse(api, get(LiveEventStreamController.HOST, peer.id(), quizId)
                    .header("Authorization", "Bearer " + username));
            delayFlush.set(true);
            rejectNextWrite.set(!unknownAcceptance);
            var delivery = outboxDelivery((route, event) -> {
                if (!unknownAcceptance || !route.equals(session.id())) return transport.publish(route, event);
                CountingSource.liveCommitFault.set(fault);
                try {
                    return transport.publish(route, event);
                } finally {
                    CountingSource.liveCommitFault.remove();
                }
            });
            var batch = workers.executor.submit(() -> delivery.deliverBatch(2));
            try {
                if (closerInitiallyBusy) {
                    await(rejectedClose);
                    assertThat(batch.get(5, TimeUnit.SECONDS)).isEqualTo(2);
                    assertThat(flush.entered.getCount()).isOne();
                    transport.keepAlive();
                }
                await(flush.entered);
                assertThat(batch.get(5, TimeUnit.SECONDS)).isEqualTo(2);
                assertThat(flush.release.getCount()).isOne();
                assertThat(fault.reached().get()).isEqualTo(unknownAcceptance);
                assertThat(sseAcceptances(originalId)).isOne();
                assertThat(deliveredOutboxVersion(session.id()))
                        .isEqualTo(unknownAcceptance ? null : Long.valueOf(fixture.open().version()));
                assertThat(liveStreamEvents(original.getResponse())).isEmpty();
                assertThat(deliveredOutboxVersion(peer.id())).isEqualTo(peerOpening.version());
                assertThat(liveStreamEvents(neighbor.getResponse())).singleElement()
                        .satisfies(event -> assertThat(event.path("eventId").asText()).isEqualTo(peerId.toString()));
            } finally {
                flush.release.countDown();
            }
            original.getAsyncResult(5_000);
            api.perform(asyncDispatch(original)).andExpect(status().isOk());
        } finally {
            flush.release.countDown();
            closers.shutdownNow();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void liveSseRetriesPreserveAnUnconfirmedAcceptanceUntilTheFirstTransactionSettles(boolean committed) throws Exception {
        var session = startedLiveRoundSession();
        var opened = rounds.openNext(roundCommand(session, 1));
        UUID id = UUID.fromString(outboxEventIds(session.id()).get(0));
        var exactEvent = new LiveEventTransport.Event(id, opened.version(), 1, LiveEventTransport.Type.ROUND_STATE_CHANGED);
        var publisher = new AtomicReference<Thread>();
        var commitEntered = new CountDownLatch(1);
        var finishTransaction = new CompletableFuture<Void>();
        var cancelledAtCommit = new CompletableFuture<Boolean>();
        var delayed = delayedSseAcceptance(id, committed, commitEntered, finishTransaction, cancelledAtCommit);
        var acceptances = Executors.newFixedThreadPool(2);
        try (var workers = new TestWorkers()) {
            var transport = newLiveSse(delayed, acceptances);
            var attempts = new ArrayList<LiveEventTransport.Event>();
            var registry = new SimpleMeterRegistry();
            var delivery = new LiveEventDeliveryImpl(liveOutbox, (route, event) -> {
                attempts.add(event);
                if (attempts.size() > 1) return transport.publish(route, event);
                publisher.set(Thread.currentThread());
                try {
                    return transport.publish(route, event);
                } finally {
                    // Verify and clear the restored interrupt before the outbox opens its next transaction.
                    assertThat(Thread.interrupted()).as("publisher interrupted during acceptance").isTrue();
                }
            }, transactions, registry);
            var first = workers.executor.submit(() -> delivery.deliverBatch(1));
            try {
                await(commitEntered);
                // The exhausted-pool case exercises the real deadline. Trigger the same cancellation
                // here only after MySQL has the uncommitted write, for both durable outcomes.
                publisher.get().interrupt();
                assertThat(first.get(LiveEventTransport.CLAIM_LEASE_SECONDS, TimeUnit.SECONDS)).isOne();
                // Keep the written acceptance uncommitted for every retry in the current budget.
                for (int retry = 0; retry < 3; retry++) {
                    makeOutboxReady(session.id());
                    assertThat(delivery.deliverBatch(1)).isOne();
                }
                assertThat(sseAcceptances(id)).isZero();
                assertThat(outboxDeadLetter(session.id())).isEqualTo("UNKNOWN_OUTCOME");
                assertThat(registry.get("quizmaker.live.outbox.delivery").tag("outcome", "unknown_retry")
                        .counter().count()).isEqualTo(3);
                assertThat(attempts).containsExactly(exactEvent, exactEvent, exactEvent, exactEvent);
                assertThat(deliveredOutboxVersion(session.id())).isNull();
            } finally {
                finishTransaction.complete(null);
            }
            assertThat(cancelledAtCommit.get(5, TimeUnit.SECONDS)).as("acceptance worker interrupted").isTrue();
            assertThat(sseAcceptances(id)).isEqualTo(committed ? 1 : 0);
            assertThat(outboxDeadLetter(session.id())).isEqualTo("UNKNOWN_OUTCOME");
            assertThat(delivery.deliverBatch(1)).isZero();
            if (committed) {
                assertThat(transport.publish(session.id(), exactEvent)).isEqualTo(LiveEventTransport.Result.ACCEPTED);
                assertThat(sseAcceptances(id)).isOne();
            }
        } finally {
            finishTransaction.complete(null);
            acceptances.shutdownNow();
            assertThat(acceptances.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private PlatformTransactionManager delayedSseAcceptance(UUID eventId, boolean committed, CountDownLatch entered,
            CompletableFuture<Void> release, CompletableFuture<Boolean> cancelledAtCommit) {
        var delegate = new DataSourceTransactionManager(dataSource);
        var first = new AtomicBoolean(true);
        return new PlatformTransactionManager() {
            @Override public org.springframework.transaction.TransactionStatus getTransaction(
                    org.springframework.transaction.TransactionDefinition definition) {
                return delegate.getTransaction(definition);
            }

            @Override public void commit(org.springframework.transaction.TransactionStatus status) {
                if (!first.getAndSet(false)) {
                    delegate.commit(status);
                    return;
                }
                assertThat(sseAcceptances(eventId)).isOne();
                entered.countDown();
                // Simulate a DB call that has reached COMMIT and outlives cancellation by its caller.
                release.orTimeout(45, TimeUnit.SECONDS).join();
                boolean interrupted = Thread.interrupted();
                try {
                    if (committed) delegate.commit(status);
                    else delegate.rollback(status);
                    cancelledAtCommit.complete(interrupted);
                } catch (RuntimeException failure) {
                    cancelledAtCommit.completeExceptionally(failure);
                    throw failure;
                } finally {
                    if (interrupted) Thread.currentThread().interrupt();
                }
            }

            @Override public void rollback(org.springframework.transaction.TransactionStatus status) {
                delegate.rollback(status);
            }
        };
    }

    @Test void liveSseSkipsALockedAcceptanceAndDeliversAnIndependentRoomBeforeUnlock() throws Exception {
        var fixture = liveAnswerFixture(2);
        var session = fixture.session();
        var peer = startLiveRoundSession(session.revisionId());
        var peerRound = rounds.openNext(roundCommand(peer, 1));
        UUID originalId = UUID.fromString(outboxEventIds(session.id()).get(0));
        UUID peerId = UUID.fromString(outboxEventIds(peer.id()).get(0));
        assertThat(sql.update("""
                UPDATE live_round_outbox_streams SET ready_at=ready_at-INTERVAL 10 SECOND
                WHERE session_id=UUID_TO_BIN(?)
                """, session.id().toString())).isOne();
        var gate = new Gate();
        var acceptances = Executors.newFixedThreadPool(2);
        try (var workers = new TestWorkers()) {
            var transport = newLiveSse(transactions, acceptances);
            var response = openLiveStream(liveSseMvc(transport), session.id(), fixture.firstGrant().credential(),
                    "pub-response-first");
            List<LiveEventTransport.Event> attempts = new ArrayList<>();
            var delivery = outboxDelivery((route, event) -> {
                attempts.add(event);
                return transport.publish(route, event);
            });
            var holder = workers.executor.submit(() -> rc().executeWithoutResult(status -> {
                assertThat(sql.queryForObject("""
                        SELECT BIN_TO_UUID(event_id) FROM live_round_outbox_events
                        WHERE session_id=UUID_TO_BIN(?) AND round_version=? FOR UPDATE
                        """, String.class, session.id().toString(), fixture.open().version()))
                        .isEqualTo(originalId.toString());
                gate.entered.countDown();
                await(gate.release);
            }));
            try {
                await(gate.entered);
                assertThat(workers.executor.submit(() -> delivery.deliverBatch(2)).get(5, TimeUnit.SECONDS)).isEqualTo(2);
                assertThat(sseAcceptances(originalId)).isZero();
                assertThat(deliveredOutboxVersion(session.id())).isNull();
                assertThat(liveStreamEvents(response)).isEmpty();
                assertThat(sseAcceptances(peerId)).isOne();
                assertThat(deliveredOutboxVersion(peer.id())).isEqualTo(peerRound.version());
            } finally {
                gate.release.countDown();
            }
            holder.get(5, TimeUnit.SECONDS);
            makeOutboxReady(session.id());
            assertThat(delivery.deliverBatch(2)).isOne();
            assertThat(attempts).extracting(LiveEventTransport.Event::eventId).containsExactly(originalId, peerId, originalId);
            assertThat(attempts.get(0)).isEqualTo(attempts.get(2));
            assertThat(sseAcceptances(originalId)).isOne();
            assertThat(deliveredOutboxVersion(session.id())).isEqualTo(fixture.open().version());
            assertThat(transport.publish(session.id(), attempts.get(0))).isEqualTo(LiveEventTransport.Result.ACCEPTED);
            assertThat(liveStreamEvents(response)).singleElement()
                    .satisfies(event -> assertThat(event.path("eventId").asText()).isEqualTo(originalId.toString()));
        } finally {
            acceptances.shutdownNow();
        }
    }

    @Test void liveSseIdleHostAndParticipantReleasePoolConnectionsAndOnlyTheParticipantSurvivesHostRevocation() throws Exception {
        var fixture = liveAnswerFixture(2, null, QuestionType.TRUE_FALSE, databaseTime().minusSeconds(120));
        var session = fixture.session();
        var originalGrant = fixture.firstGrant().credential();
        var pool = dataSource.unwrap(com.zaxxer.hikari.HikariDataSource.class).getHikariPoolMXBean();
        var transport = newLiveSse();
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class,
                        HttpMessageConvertersAutoConfiguration.class, WebMvcAutoConfiguration.class))
                .withUserConfiguration(DocumentStructurePersistenceConfig.class,
                        LiveEventStreamController.class, LiveResumeErrorHandler.class)
                .withPropertyValues("spring.jpa.open-in-view=true", "quizmaker.live.sse.enabled=true",
                        "quizmaker.live.join.enabled=true", "quizmaker.live.resume.enabled=true", "quizmaker.live.outbox.enabled=true")
                .withBean(jakarta.persistence.EntityManagerFactory.class, () -> entityManagers, definition -> definition.setDestroyMethodName(""))
                .withBean(LiveEventSubscription.class, () -> transport)
                .run(context -> {
                    var api = MockMvcBuilders.webAppContextSetup(context).build();
                    int baseline = pool.getActiveConnections();
                    var host = openSse(api, get(LiveEventStreamController.HOST, session.id(), quizId)
                            .header("Authorization", "Bearer " + username));
                    var participant = openSse(api, get(LiveEventStreamController.PARTICIPANT, session.id())
                            .header("Authorization", "Bearer pub-response-first").header("X-Live-Join-Grant", originalGrant));
                    assertThat(pool.getActiveConnections()).as("Both subscriptions are open and idle").isEqualTo(baseline);
                    try (var workers = new TestWorkers()) {
                        assertThat(workers.executor.submit(() -> sql.queryForObject("SELECT 1", Integer.class))
                                .get(3, TimeUnit.SECONDS)).isOne();
                    }

                    var delivery = outboxDelivery(transport);
                    assertThat(delivery.deliverBatch(1)).isOne();
                    var hostFrames = liveStreamEvents(host.getResponse());
                    assertThat(hostFrames).hasSize(1).isEqualTo(liveStreamEvents(participant.getResponse()));
                    assertThat(sql.update("""
                            DELETE rp FROM role_permissions rp JOIN user_roles ur ON ur.role_id=rp.role_id
                            JOIN permissions p ON p.permission_id=rp.permission_id
                            WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name='QUIZ_UPDATE'
                            """, ownerId.toString())).isOne();
                    var closed = expiry.closeDue(session.id(), UUID.randomUUID(), fixture.open().version());
                    assertThat(delivery.deliverBatch(1)).isOne();
                    assertThat(liveStreamEvents(participant.getResponse())).extracting(event -> event.path("sequence").asLong())
                            .containsExactly(fixture.open().version(), closed.version());
                    assertThat(liveStreamEvents(host.getResponse())).isEqualTo(hostFrames);
                    api.perform(asyncDispatch(host)).andExpect(status().isOk());
                    api.perform(get(LiveEventStreamController.HOST, session.id(), quizId)
                                    .header("Authorization", "Bearer " + username))
                            .andExpect(status().isNotFound());

                    authenticateLive("pub-response-first");
                    var member = membership.reconnect(session.id(), originalGrant);
                    membership.leave(session.id(), new LiveMembershipService.Command(UUID.randomUUID(), member.version()),
                            originalGrant);
                    transport.keepAlive();
                    api.perform(asyncDispatch(participant)).andExpect(status().isOk());
                    assertThat(pool.getActiveConnections()).isEqualTo(baseline);
                });
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void liveSseChecksBothExistingConnectionsAfterRemovalOrGrantRevocation(boolean remove) throws Exception {
        var fixture = liveAnswerFixture(2, null, QuestionType.TRUE_FALSE, databaseTime().minusSeconds(120));
        var session = fixture.session();
        var firstGrant = fixture.firstGrant().credential();
        var secondGrant = fixture.secondGrant().credential();
        var transport = newLiveSse();
        var api = liveSseMvc(transport);
        var first = openLiveStream(api, session.id(), firstGrant, "pub-response-first");
        var second = openLiveStream(api, session.id(), secondGrant, "pub-response-second");
        var worker = outboxDelivery(transport);
        assertThat(worker.deliverBatch(1)).isOne();
        assertThat(liveStreamEvents(first)).hasSize(1).isEqualTo(liveStreamEvents(second));
        authenticateLive("pub-response-second");
        String cursor = liveResume.participant(session.id(), secondGrant, null).cursor().token();

        if (remove) {
            authenticateLive("pub-response-first");
            var member = membership.reconnect(session.id(), firstGrant);
            authenticateLive(username);
            membership.remove(quizId, session.id(), member.membershipId(),
                    new LiveMembershipService.Command(UUID.randomUUID(), member.version()));
        } else {
            authenticateLive(username);
            admission.revoke(quizId, session.id(), fixture.firstGrant().id());
        }
        var closed = expiry.closeDue(session.id(), UUID.randomUUID(), fixture.open().version());
        var opened = rounds.openNext(roundCommand(session, closed.version()));
        assertThat(worker.deliverBatch(2)).isEqualTo(2);
        assertThat(liveStreamEvents(first)).hasSize(1);
        assertThat(liveStreamEvents(second)).extracting(event -> event.path("sequence").asLong())
                .containsExactly(fixture.open().version(), closed.version(), opened.version());
        var event = liveStreamEvents(second).get(2);
        assertThat(event.fieldNames()).toIterable().containsExactlyInAnyOrder("eventId", "sequence", "formatVersion", "type");
        assertThat(event.path("eventId").asText()).isEqualTo(outboxEventIds(session.id()).get(2));
        api.perform(get("/api/v2/live/sessions/{id}/events", session.id())
                        .header("Authorization", "Bearer pub-response-first").header("X-Live-Join-Grant", firstGrant))
                .andExpect(status().isNotFound());
        authenticateLive(username);
        var otherRoom = startLiveRoundSession(session.revisionId());
        api.perform(get("/api/v2/live/sessions/{id}/events", otherRoom.id())
                        .header("Authorization", "Bearer pub-response-second").header("X-Live-Join-Grant", secondGrant))
                .andExpect(status().isNotFound());

        authenticateLive("pub-response-second");
        var resumed = liveResume.participant(session.id(), secondGrant, cursor);
        assertThat(resumed.snapshot().roundVersion()).isEqualTo(opened.version());
        assertThat(resumed.events()).extracting(LiveEventTransport.Event::sequence)
                .containsExactly(closed.version(), opened.version());
    }

    @Test void liveSseAcceptanceStopsWaitingForAConnectionBeforeTheClaimLeaseEnds() throws Exception {
        var session = startedLiveRoundSession();
        var opened = rounds.openNext(roundCommand(session, 1));
        UUID id = UUID.fromString(outboxEventIds(session.id()).get(0));
        var event = new LiveEventTransport.Event(id, opened.version(), 1, LiveEventTransport.Type.ROUND_STATE_CHANGED);
        var hikari = dataSource.unwrap(com.zaxxer.hikari.HikariDataSource.class);
        var loans = new ArrayList<java.sql.Connection>();
        var acceptances = Executors.newSingleThreadExecutor();
        try (var workers = new TestWorkers()) {
            var transport = newLiveSse(transactions, acceptances);
            for (int i = 0; i < hikari.getMaximumPoolSize(); i++) loans.add(dataSource.getConnection());
            var attempt = workers.executor.submit(() -> {
                long started = System.nanoTime();
                assertThatThrownBy(() -> transport.publish(session.id(), event))
                        .isInstanceOf(IllegalStateException.class).hasMessage("Live transport acceptance is uncertain");
                return Duration.ofNanos(System.nanoTime() - started);
            });
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(3)).untilAsserted(() ->
                    assertThat(hikari.getHikariPoolMXBean().getThreadsAwaitingConnection()).isPositive());
            assertThat(attempt.get(LiveEventTransport.CLAIM_LEASE_SECONDS, TimeUnit.SECONDS))
                    .isGreaterThanOrEqualTo(Duration.ofSeconds(28))
                    .isLessThan(Duration.ofSeconds(LiveEventTransport.CLAIM_LEASE_SECONDS));
            // Cancellation signals the worker, but it can still compete for a just-returned connection.
            // Keep the pool exhausted until that worker has actually stopped.
            acceptances.shutdown();
            assertThat(acceptances.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            assertThat(hikari.getHikariPoolMXBean().getActiveConnections()).isEqualTo(loans.size());
        } finally {
            acceptances.shutdownNow();
            for (var connection : loans) connection.close();
        }
        assertThat(sseAcceptances(id)).isZero();
        assertThat(outboxDelivery(newLiveSse()).deliverBatch(1)).isOne();
        assertThat(sseAcceptances(id)).isOne();
        assertThat(deliveredOutboxVersion(session.id())).isEqualTo(opened.version());
    }

    private LiveSseTransport newLiveSse() {
        return newLiveSse(transactions);
    }

    private LiveSseTransport newLiveSse(PlatformTransactionManager manager) {
        return newLiveSse(manager, Runnable::run);
    }

    private LiveSseTransport newLiveSse(PlatformTransactionManager manager, java.util.concurrent.Executor acceptanceWorkers) {
        return newLiveSse(manager, Runnable::run, acceptanceWorkers, Runnable::run);
    }

    private LiveSseTransport newLiveSse(PlatformTransactionManager manager, java.util.concurrent.Executor writers,
            java.util.concurrent.Executor acceptanceWorkers, java.util.concurrent.Executor closers) {
        var credentials = mock(AuthSessionService.class);
        when(credentials.authenticateAccessToken(anyString())).thenAnswer(invocation -> {
            var principal = new UserDetailsServiceImpl(users).loadUserByUsername(invocation.getArgument(0));
            return UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities());
        });
        return new LiveSseTransport(liveOutbox, beans.getBean(LiveSnapshotProjection.class), credentials,
                manager, writers, acceptanceWorkers, closers, metrics);
    }

    private MockMvc liveSseMvc(LiveSseTransport transport) {
        return MockMvcBuilders.standaloneSetup(new LiveEventStreamController(transport))
                .setControllerAdvice(new LiveResumeErrorHandler()).build();
    }

    private MockHttpServletResponse openLiveStream(
            MockMvc api, UUID session, String grant, String account) throws Exception {
        return openSse(api, get(LiveEventStreamController.PARTICIPANT, session)
                .header("Authorization", "Bearer " + account).header("X-Live-Join-Grant", grant)).getResponse();
    }

    private MvcResult openSse(MockMvc api, MockHttpServletRequestBuilder request) throws Exception {
        return api.perform(request)
                .andExpect(status().isOk()).andExpect(result -> {
                    assertThat(result.getRequest().isAsyncStarted()).isTrue();
                    assertThat(result.getResponse().getContentType()).startsWith("text/event-stream");
                    assertThat(result.getResponse().getContentAsString()).contains(":ready\n\n");
                }).andReturn();
    }

    private List<com.fasterxml.jackson.databind.JsonNode> liveStreamEvents(
            MockHttpServletResponse response) {
        var json = new ObjectMapper();
        return new String(response.getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8).lines()
                .filter(line -> line.startsWith("data:")).map(line -> {
                    try {
                        return json.readTree(line.substring("data:".length()));
                    } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
                        throw new AssertionError("Invalid SSE JSON frame", invalid);
                    }
                }).toList();
    }

    @Test void liveOutboxKeepsAnUncertainHandoffRetryableAndStopsImmediatelyOnConfirmedPermanentFailure() {
        var session = startedLiveRoundSession();
        var opened = rounds.openNext(roundCommand(session, 1));
        rounds.forceClose(roundCommand(session, opened.version()), "test");
        List<LiveEventTransport.Event> handoffs = new ArrayList<>();
        assertThat(outboxDelivery((route, event) -> {
            handoffs.add(event);
            throw new IllegalStateException("transport lost acceptance acknowledgement");
        }).deliverBatch(1)).isOne();
        assertThat(deliveredOutboxVersion(session.id())).isNull();
        assertThat(outboxDeadLetter(session.id())).isNull();

        makeOutboxReady(session.id());
        assertThat(outboxDelivery((route, event) -> {
            handoffs.add(event);
            return event.sequence() == 2 ? LiveEventTransport.Result.ACCEPTED : LiveEventTransport.Result.PERMANENT_FAILURE;
        }).deliverBatch(5)).isEqualTo(2);
        assertThat(handoffs).extracting(LiveEventTransport.Event::sequence).containsExactly(2L, 2L, 3L);
        assertThat(handoffs.get(0)).isEqualTo(handoffs.get(1));
        assertThat(deliveredOutboxVersion(session.id())).isEqualTo(2);
        assertThat(outboxDeadLetter(session.id())).isEqualTo("PERMANENT_FAILURE");
        assertThat(sql.queryForObject("SELECT attempts FROM live_round_outbox_streams WHERE session_id=UUID_TO_BIN(?)",
                Integer.class, session.id().toString())).isOne();
    }

    @Test void liveOutboxAbandonedClaimsExhaustTheirDurableBudgetWithoutSendingAnotherEvent() {
        var session = startedLiveRoundSession();
        var opened = rounds.openNext(roundCommand(session, 1));
        rounds.forceClose(roundCommand(session, opened.version()), "test");
        var manager = new SafeJpaTransactionManager();
        manager.setEntityManagerFactory(entityManagers);
        manager.afterPropertiesSet();
        LiveEventTransport transport = (route, event) -> { throw new AssertionError("No claim was acknowledged to the worker"); };
        int attempt = 0;
        for (int delay : List.of(31, 35, 45, 30)) {
            var worker = new LiveEventDeliveryImpl(liveOutbox, transport, manager, new SimpleMeterRegistry());
            var before = databaseTime();
            var fault = new LiveCommitFault("""
                    SELECT COUNT(*) FROM live_round_outbox_streams
                    WHERE session_id=UUID_TO_BIN(?) AND claim_token IS NOT NULL
                    """, session.id(), true, new AtomicBoolean());
            CountingSource.liveCommitFault.set(fault);
            try {
                assertThatThrownBy(() -> worker.deliverBatch(1)).isInstanceOfAny(
                        org.springframework.transaction.TransactionException.class, org.springframework.dao.DataAccessException.class);
            } finally {
                CountingSource.liveCommitFault.remove();
            }
            assertThat(fault.reached()).isTrue();
            assertThat(sql.queryForObject("SELECT attempts FROM live_round_outbox_streams WHERE session_id=UUID_TO_BIN(?)",
                    Integer.class, session.id().toString())).isEqualTo(++attempt);
            var due = sql.queryForObject("SELECT ready_at FROM live_round_outbox_streams WHERE session_id=UUID_TO_BIN(?)",
                    LocalDateTime.class, session.id().toString()).toInstant(ZoneOffset.UTC);
            assertThat(due).isBetween(before.plusSeconds(delay), databaseTime().plusSeconds(delay));
            makeOutboxReady(session.id());
        }
        assertThat(outboxDelivery(transport).deliverBatch(5)).isOne();
        assertThat(outboxDeadLetter(session.id())).isEqualTo("UNKNOWN_OUTCOME");
        assertThat(deliveredOutboxVersion(session.id())).isNull();
        assertThat(outboxEventIds(session.id())).hasSize(2);
    }

    @Test void liveOutboxQuarantinesUnknownFormatWithoutDispatchingItOrItsSuccessor() {
        var session = startedLiveRoundSession();
        var opened = rounds.openNext(roundCommand(session, 1));
        rounds.forceClose(roundCommand(session, opened.version()), "test");
        var peer = startLiveRoundSession(session.revisionId());
        rounds.openNext(roundCommand(peer, 1));
        sql.update("UPDATE live_round_outbox_events SET format_version=2 WHERE session_id=UUID_TO_BIN(?) AND round_version=2",
                session.id().toString());

        var workerMetrics = new SimpleMeterRegistry();
        List<UUID> routes = new ArrayList<>();
        var delivery = new LiveEventDeliveryImpl(liveOutbox, (route, event) -> {
            routes.add(route);
            return LiveEventTransport.Result.ACCEPTED;
        }, transactions, workerMetrics);
        assertThat(delivery.deliverBatch(5)).isEqualTo(2);
        assertThat(routes).containsExactly(peer.id());
        assertThat(outboxDeadLetter(session.id())).isEqualTo("UNSUPPORTED_FORMAT");
        assertThat(deliveredOutboxVersion(session.id())).isNull();
        assertThat(workerMetrics.get("quizmaker.live.outbox.delivery")
                .tags("outcome", "dead_letter", "reason", "unsupported_format", "format", "unsupported")
                .counter().count()).isEqualTo(1);
        assertThat(workerMetrics.find("quizmaker.live.outbox.delivery")
                .tags("reason", "unsupported_format", "format", "1").counter()).isNull();
        assertThat(workerMetrics.get("quizmaker.live.outbox.delivery")
                .tags("outcome", "published", "format", "1").counter().count()).isEqualTo(1);
        assertThat(workerMetrics.get("quizmaker.live.outbox.pending.streams").gauge().value()).isEqualTo(1);
    }

    @Test void liveOutboxPublishesQuarantinePresenceAfterLosingCommitAcknowledgementAndRestarting() {
        var session = startedLiveRoundSession();
        rounds.openNext(roundCommand(session, 1));
        sql.update("UPDATE live_round_outbox_events SET format_version=2 WHERE session_id=UUID_TO_BIN(?)",
                session.id().toString());
        var manager = new SafeJpaTransactionManager();
        manager.setEntityManagerFactory(entityManagers);
        manager.afterPropertiesSet();
        LiveEventTransport transport = (route, event) -> { throw new AssertionError("A quarantined event was dispatched"); };
        var beforeRestart = new SimpleMeterRegistry();
        var initial = new LiveEventDeliveryImpl(liveOutbox, transport, manager, beforeRestart);
        var fault = new LiveCommitFault("""
                SELECT COUNT(*) FROM live_round_outbox_streams
                WHERE session_id=UUID_TO_BIN(?) AND dead_letter_reason='UNSUPPORTED_FORMAT'
                """, session.id(), true, new AtomicBoolean());
        CountingSource.liveCommitFault.set(fault);
        try {
            assertThatThrownBy(() -> initial.deliverBatch(1)).isInstanceOfAny(
                    org.springframework.transaction.TransactionException.class, org.springframework.dao.DataAccessException.class);
        } finally {
            CountingSource.liveCommitFault.remove();
        }
        assertThat(fault.reached()).isTrue();
        assertThat(outboxDeadLetter(session.id())).isEqualTo("UNSUPPORTED_FORMAT");
        assertThat(beforeRestart.find("quizmaker.live.outbox.delivery").tag("outcome", "dead_letter").counter()).isNull();

        // Recreate V165 on the disposable catalog with the committed quarantine still present.
        removeLiveStandingsMigration();
        sql.execute("ALTER TABLE live_round_outbox_streams DROP INDEX ix_live_round_outbox_quarantine");
        assertThat(sql.update("DELETE FROM flyway_schema_history WHERE version='166'")).isOne();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(11);
        assertThat(outboxDeadLetter(session.id())).isEqualTo("UNSUPPORTED_FORMAT");

        var restartedMetrics = new SimpleMeterRegistry();
        var restarted = new LiveEventDeliveryImpl(liveOutbox, transport, transactions, restartedMetrics);
        assertThat(restarted.deliverBatch(1)).isZero();
        assertThat(restartedMetrics.get("quizmaker.live.outbox.pending.streams").gauge().value()).isEqualTo(1);
        var quarantine = restartedMetrics.find("quizmaker.live.outbox.quarantine.present").gauge();
        assertThat(quarantine).isNotNull();
        assertThat(quarantine.value()).isEqualTo(1);
    }

    @Test void liveOutboxMeasuresPublishLagWithTheDatabaseClockDespiteApplicationClockSkew() {
        var session = startedLiveRoundSession();
        rounds.openNext(roundCommand(session, 1));
        sql.update("""
                UPDATE live_round_outbox_streams s JOIN live_round_outbox_events e
                    ON e.session_id=s.session_id AND e.round_version=s.head_version
                SET s.head_queued_at=UTC_TIMESTAMP(6)-INTERVAL 20 SECOND, e.queued_at=UTC_TIMESTAMP(6)-INTERVAL 20 SECOND
                WHERE s.session_id=UUID_TO_BIN(?)
                """, session.id().toString());
        var slowClock = Clock.fixed(databaseTime().minusSeconds(60), ZoneOffset.UTC);
        var registry = new SimpleMeterRegistry();
        LiveEventTransport transport = (route, event) -> LiveEventTransport.Result.ACCEPTED;
        outboxContext(transport, registry, slowClock).run(context -> {
            var queuedAt = sql.queryForObject("SELECT head_queued_at FROM live_round_outbox_streams WHERE session_id=UUID_TO_BIN(?)",
                    LocalDateTime.class, session.id().toString()).toInstant(ZoneOffset.UTC);
            var before = databaseTime();
            assertThat(context.getBean(LiveEventDelivery.class).deliverBatch(1)).isOne();
            var after = databaseTime();
            assertThat(deliveredOutboxVersion(session.id())).isEqualTo(2);
            var lag = registry.get("quizmaker.live.outbox.publish.lag.seconds").summary();
            assertThat(lag.count()).isOne();
            assertThat(lag.totalAmount()).isBetween(Duration.between(queuedAt, before).toNanos() / 1_000_000_000.0,
                    Duration.between(queuedAt, after).toNanos() / 1_000_000_000.0);
            assertThat(registry.get("quizmaker.live.outbox.quarantine.present").gauge().value()).isZero();
        });
    }

    @Test void liveOutboxPublishLagIncludesWaitingForTheAcknowledgementLock() throws Exception {
        var session = startedLiveRoundSession();
        rounds.openNext(roundCommand(session, 1));
        var queuedAt = sql.queryForObject("""
                SELECT queued_at FROM live_round_outbox_events WHERE session_id=UUID_TO_BIN(?) AND round_version=2
                """, LocalDateTime.class, session.id().toString()).toInstant(ZoneOffset.UTC);
        var transportGate = new Gate();
        var registry = new SimpleMeterRegistry();
        var delivery = new LiveEventDeliveryImpl(liveOutbox, (route, event) -> {
            assertThat(route).isEqualTo(session.id());
            transportGate.entered.countDown();
            await(transportGate.release);
            return LiveEventTransport.Result.ACCEPTED;
        }, transactions, registry);

        try (var workers = new TestWorkers()) {
            var worker = workers.executor.submit(() -> delivery.deliverBatch(1));
            try {
                await(transportGate.entered);
                var beforeUnlock = rc().execute(status -> {
                    assertThat(sql.queryForObject("""
                            SELECT head_version FROM live_round_outbox_streams WHERE session_id=UUID_TO_BIN(?) FOR UPDATE
                            """, Long.class, session.id().toString())).isEqualTo(2);
                    transportGate.release.countDown();
                    assertThatCode(() -> awaitLiveSessionRowWait("X", "X", "live_round_outbox_streams"))
                            .doesNotThrowAnyException();
                    assertThat(deliveredOutboxVersion(session.id())).isNull();
                    return databaseTime();
                });
                assertThat(worker.get(10, TimeUnit.SECONDS)).isOne();
                var afterAcknowledgement = databaseTime();
                assertThat(deliveredOutboxVersion(session.id())).isEqualTo(2);

                var lag = registry.get("quizmaker.live.outbox.publish.lag.seconds").tag("format", "1").summary();
                assertThat(lag.count()).isOne();
                assertThat(lag.totalAmount()).isBetween(Duration.between(queuedAt, beforeUnlock).toNanos() / 1_000_000_000.0,
                        Duration.between(queuedAt, afterAcknowledgement).toNanos() / 1_000_000_000.0);
            } finally {
                transportGate.release.countDown();
            }
        }
    }

    @Test void liveOutboxUpgradePreservesCommittedRoundsAndStartsWithAnEmptyQueue() {
        var session = startedLiveRoundSession();
        var open = roundCommand(session, 1);
        var opened = rounds.openNext(open);
        // Reconstruct V164 in this disposable catalog while retaining the real round and its receipt.
        removeLiveStandingsMigration();
        sql.execute("DROP TABLE live_round_outbox_streams");
        sql.execute("DROP TABLE live_round_outbox_events");
        assertThat(sql.update("DELETE FROM flyway_schema_history WHERE version IN ('165','166')")).isEqualTo(2);
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(12);
        // Rebuilding the outbox also removed the competing event index owned by the V235 fixture.
        sql.execute("DROP TABLE live_restore_progress, live_retention_receipts, flyway_live_recovery_fixture");
        installLiveRecoveryStorage(dataSource);
        assertThat(restartedLive().read(quizId, session.id()).settings().standingsPolicy())
                .isEqualTo(StandingsPolicy.CONTINUOUS);
        assertThat(count("live_standings_publications")).isZero();
        assertThat(restartedRounds().openNext(open)).isEqualTo(opened);
        assertThat(count("live_round_transitions")).isOne();
        assertThat(outboxEventIds(session.id())).isEmpty();
        var close = rounds.forceClose(roundCommand(session, opened.version()), "test");
        var sent = new ArrayList<Long>();
        assertThat(outboxDelivery((route, event) -> {
            sent.add(event.sequence());
            return LiveEventTransport.Result.ACCEPTED;
        }).deliverBatch(5)).isOne();
        assertThat(sent).containsExactly(close.version());
    }

    private void removeLiveTeamMigration() {
        removeAdmissionRoundVersionMigration();
        // Rewind the entire disposable catalog, including the later Flashcards migration.
        assertThat(count("flashcard_deck")).isZero();
        assertThat(count("flashcard")).isZero();
        assertThat(count("flashcard_command")).isZero();
        sql.execute("DROP TABLE flashcard_command, flashcard_attachment, flashcard_revision, flashcard, flashcard_deck");
        assertThat(sql.update("DELETE FROM flyway_schema_history WHERE version='171'")).isOne();
        assertThat(count("live_team_rosters")).isZero();
        sql.execute("DROP TABLE live_team_receipts");
        sql.execute("DROP TABLE live_team_assignments");
        sql.execute("DROP TABLE live_team_rosters");
        sql.execute("""
                ALTER TABLE live_sessions DROP CHECK ck_live_session_mode_config, DROP COLUMN team_count,
                    ADD CONSTRAINT ck_live_session_config CHECK (mode='INDIVIDUAL' AND config_version=1
                        AND capacity BETWEEN 2 AND 500 AND round_seconds BETWEEN 5 AND 300)
                """);
        assertThat(sql.update("DELETE FROM flyway_schema_history WHERE version='170'")).isOne();
    }

    private void removeAdmissionRoundVersionMigration() {
        removeEarlyRoundClosureMigration();
        sql.execute("""
                ALTER TABLE live_memberships DROP CHECK ck_live_membership_admitted_round_version,
                DROP COLUMN admitted_round_version
                """);
        assertThat(sql.update("DELETE FROM flyway_schema_history WHERE version='172'")).isOne();
    }

    private void removeEarlyRoundClosureMigration() {
        removeLiveScoringWorkMigration();
        sql.execute("""
                ALTER TABLE live_round_transitions DROP CHECK ck_live_round_window,
                ADD CONSTRAINT ck_live_round_window CHECK (
                    deadline > opened_at
                    AND ((operation='OPEN_NEXT' AND phase='OPEN' AND closed_at IS NULL)
                      OR (operation IN ('HOST_CLOSE_DUE','EXPIRE','FORCE_CLOSE') AND phase IN ('CLOSED','FINISHED')
                          AND closed_at IS NOT NULL AND closed_at BETWEEN opened_at AND deadline))
                    AND (operation NOT IN ('HOST_CLOSE_DUE','EXPIRE') OR closed_at=deadline)
                )
                """);
        assertThat(sql.update("DELETE FROM flyway_schema_history WHERE version='173'")).isOne();
    }

    private void removeLiveScoringWorkMigration() {
        removeLiveSseMigration();
        sql.execute("DROP TABLE live_scoring_work, live_scoring_backfill");
        assertThat(sql.update("DELETE FROM flyway_schema_history WHERE version='174'")).isOne();
    }

    private void removeLiveSseMigration() {
        removeLiveRetentionMigration();
        sql.execute("ALTER TABLE live_round_outbox_events DROP COLUMN transport_accepted_at");
        assertThat(sql.update("DELETE FROM flyway_schema_history WHERE version='175'")).isOne();
    }

    private void removeLiveRetentionMigration() {
        sql.execute("DROP TABLE live_event_retention_hold_audit, live_event_retention_holds, live_event_retention_cursor");
        sql.execute("ALTER TABLE live_round_outbox_events DROP INDEX ix_live_outbox_retention");
        assertThat(sql.update("DELETE FROM permissions WHERE permission_name='LIVE_EVENT_HOLD_MANAGE'")).isOne();
        assertThat(sql.update("DELETE FROM flyway_schema_history WHERE version='176'")).isOne();
    }

    private void removeTerminalRoundVersionMigration() {
        // Rewind the whole disposable catalog, including additive migrations outside Live.
        removeLiveTeamMigration();
        assertThat(count("question_copy_commands")).isZero();
        assertThat(count("question_copy_grants")).isZero();
        sql.execute("DROP TABLE question_copy_commands, question_copy_grants");
        assertThat(sql.update("DELETE FROM flyway_schema_history WHERE version='169'")).isOne();
        sql.execute("""
                ALTER TABLE live_memberships DROP CHECK ck_live_membership_terminal_round_version,
                DROP COLUMN terminal_round_version
                """);
        assertThat(sql.update("DELETE FROM flyway_schema_history WHERE version='168'")).isOne();
    }

    private void removeLiveStandingsMigration() {
        removeTerminalRoundVersionMigration();
        sql.execute("DROP TABLE live_standings_publications");
        sql.execute("DROP TABLE live_standings_score_revisions");
        sql.execute("ALTER TABLE live_sessions DROP CHECK ck_live_standings_policy, DROP COLUMN standings_policy");
        assertThat(sql.update("DELETE FROM flyway_schema_history WHERE version='167'")).isOne();
    }

    @Test void liveOutboxUsesAnIndexedHeadAndSkipsALockedStreamWithManyWaitingEvents() throws Exception {
        UUID[] items = new UUID[12];
        Arrays.setAll(items, index -> question(QuestionType.TRUE_FALSE, null));
        var revision = service.publish(command(0, items)).publication().revision().id();
        authenticateLive(username);
        var first = startLiveRoundSession(revision);
        var peer = startLiveRoundSession(revision);
        var head = rounds.openNext(roundCommand(first, 1));
        var readyQuery = new ArrayList<String>();
        CountingSource.outboxReadyReads.set(readyQuery);
        try {
            assertThat(rc().execute(status -> liveOutbox.lockReadyHead()).orElseThrow().sequence()).isEqualTo(2);
        } finally {
            CountingSource.outboxReadyReads.remove();
        }
        assertThat(readyQuery).hasSize(1);
        assertOutboxHeadPlan(readyQuery.get(0));
        var closed = rounds.forceClose(roundCommand(first, head.version()), "test");
        for (int round = 1; round < items.length; round++) {
            var next = rounds.openNext(roundCommand(first, closed.version()));
            closed = rounds.forceClose(roundCommand(first, next.version()), "test");
        }
        rounds.openNext(roundCommand(peer, 1));
        assertThat(outboxEventIds(first.id())).hasSize(24);
        assertThat(count("live_round_outbox_streams")).isEqualTo(2);
        assertOutboxHeadPlan(readyQuery.get(0));

        try (var workers = new TestWorkers()) {
            rc().executeWithoutResult(status -> {
                assertThat(liveOutbox.lockReadyHead().orElseThrow().sessionId()).isEqualTo(first.id());
                var dispatched = workers.executor.submit(() -> outboxDelivery((route, event) -> {
                    assertThat(route).isEqualTo(peer.id());
                    return LiveEventTransport.Result.ACCEPTED;
                }).deliverBatch(2));
                assertThatCode(() -> assertThat(dispatched.get(10, TimeUnit.SECONDS)).isOne()).doesNotThrowAnyException();
                assertThat(deliveredOutboxVersion(peer.id())).isEqualTo(2);
                assertThat(deliveredOutboxVersion(first.id())).isNull();
            });
        }
    }

    private void assertOutboxHeadPlan(String readyQuery) {
        var plan = sql.queryForMap("EXPLAIN " + readyQuery);
        assertThat(plan).containsEntry("key", "ix_live_round_outbox_ready").containsEntry("type", "range");
        assertThat(plan.get("Extra").toString()).doesNotContain("filesort");
    }

    private LiveEventDelivery outboxDelivery(LiveEventTransport transport) {
        return new LiveEventDeliveryImpl(new JdbcLiveRoundOutboxRepository(sql, recoveryGuard), transport,
                transactions, new SimpleMeterRegistry());
    }

    private ApplicationContextRunner outboxContext(LiveEventTransport transport, MeterRegistry registry, Clock applicationClock) {
        return new ApplicationContextRunner().withUserConfiguration(LiveEventDeliveryImpl.class)
                .withPropertyValues("quizmaker.live.outbox.enabled=true")
                .withBean(LiveRoundOutboxRepository.class, () -> liveOutbox)
                .withBean(LiveEventTransport.class, () -> transport)
                .withBean(PlatformTransactionManager.class, () -> transactions)
                .withBean(MeterRegistry.class, () -> registry)
                .withBean(Clock.class, () -> applicationClock);
    }

    private List<String> outboxEventIds(UUID sessionId) {
        return sql.queryForList("""
                SELECT BIN_TO_UUID(event_id) FROM live_round_outbox_events
                WHERE session_id=UUID_TO_BIN(?) ORDER BY round_version
                """, String.class, sessionId.toString());
    }

    private Long deliveredOutboxVersion(UUID sessionId) {
        return sql.queryForObject("SELECT last_delivered_version FROM live_round_outbox_streams WHERE session_id=UUID_TO_BIN(?)",
                Long.class, sessionId.toString());
    }

    private String outboxDeadLetter(UUID sessionId) {
        return sql.queryForObject("SELECT dead_letter_reason FROM live_round_outbox_streams WHERE session_id=UUID_TO_BIN(?)",
                String.class, sessionId.toString());
    }

    private void makeOutboxReady(UUID sessionId) {
        assertThat(sql.update("UPDATE live_round_outbox_streams SET ready_at=UTC_TIMESTAMP(6) WHERE session_id=UUID_TO_BIN(?)",
                sessionId.toString())).isOne();
    }

    @Test void liveRoundsForceCloseRejectsBrokenUtf16AndReplaysTheExactValidReason() {
        var session = startedLiveRoundSession();
        var opened = rounds.openNext(roundCommand(session, 1));
        var close = roundCommand(session, 2);
        int television = 0x1F4FA;
        rejectRound(() -> rounds.forceClose(close, "Projector " + Character.highSurrogate(television)),
                LiveRoundException.Reason.INVALID);
        rejectRound(() -> rounds.forceClose(close, "Projector " + Character.lowSurrogate(television)),
                LiveRoundException.Reason.INVALID);
        assertThat(restartedRounds().read(quizId, session.id())).isEqualTo(opened);
        assertThat(count("live_round_transitions")).isOne();

        String reason = "Projector " + Character.toString(television);
        var closed = rounds.forceClose(close, reason);
        assertThat(closed.phase()).isEqualTo(Phase.FINISHED);
        assertThat(sql.queryForObject("""
                SELECT audit_reason FROM live_round_transitions
                WHERE session_id=UUID_TO_BIN(?) AND command_id=UUID_TO_BIN(?)
                """, String.class, session.id().toString(), close.commandId().toString())).isEqualTo(reason);
        assertThat(restartedRounds().forceClose(close, reason)).isEqualTo(closed);
        assertThat(count("live_round_transitions")).isEqualTo(2);
    }

    @Test void liveRoundsPhaseAgeUsesPersistedPhaseTimeAndObservesOnlyCommittedState() {
        var session = startedLiveRoundSession();
        var open = roundCommand(session, 1);
        var opened = rounds.openNext(open);
        var openedAt = opened.round().openedAt();
        var roundMetrics = new SimpleMeterRegistry();
        try {
            var reader = restartedRounds(transactions, Clock.fixed(openedAt.plusMillis(7500), ZoneOffset.UTC),
                    roundMetrics);
            rc().executeWithoutResult(status -> {
                assertThat(reader.read(quizId, session.id())).isEqualTo(opened);
                assertThat(roundMetrics.find("quizmaker.live.round.phase.age.seconds").meters()).isEmpty();
                status.setRollbackOnly();
            });
            assertThat(roundMetrics.find("quizmaker.live.round.phase.age.seconds").meters()).isEmpty();
            assertThat(reader.read(quizId, session.id())).isEqualTo(opened);
            var openAge = roundMetrics.get("quizmaker.live.round.phase.age.seconds")
                    .tags("phase", "open", "format", "1").summary();
            assertThat(openAge.count()).isOne();
            assertThat(openAge.totalAmount()).isEqualTo(7.5);

            var close = roundCommand(session, 2);
            var closeTime = openedAt.plusSeconds(4);
            var finishedAge = roundMetrics.find("quizmaker.live.round.phase.age.seconds").tag("phase", "finished");
            rc().executeWithoutResult(status -> {
                var closed = reader.forceClose(close, "Projector replacement");
                assertThat(closed.phase()).isEqualTo(Phase.FINISHED);
                assertThat(finishedAge.meters()).isEmpty();
                status.setRollbackOnly();
            });
            assertThat(finishedAge.meters()).isEmpty();
            var closed = atLiveTime(closeTime, () -> reader.forceClose(close, "Projector replacement"));
            assertThat(closed.round().closedAt()).isEqualTo(closeTime);
            assertThat(finishedAge.summary().totalAmount()).isEqualTo(3.5);
            assertThat(finishedAge.summary().count()).isOne();
            assertThat(reader.openNext(open)).isEqualTo(opened);
            assertThat(openAge.count()).isOne();
            assertThat(reader.forceClose(close, "Projector replacement")).isEqualTo(closed);
            assertThat(finishedAge.summary().count()).isOne();
        } finally {
            roundMetrics.close();
        }
    }

    @Test void liveRoundsRejectIncompatibleTransactionsAndUseIndependentSessionLocks() throws Exception {
        var first = startedLiveRoundSession();
        var second = startLiveRoundSession(first.revisionId());
        var open = roundCommand(first, 1);
        var rr = new TransactionTemplate(transactions);
        rr.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        rr.executeWithoutResult(status -> rejectRound(() -> rounds.openNext(open),
                LiveRoundException.Reason.UNSUPPORTED_TRANSACTION));
        var readOnlyRc = rc();
        readOnlyRc.setReadOnly(true);
        readOnlyRc.executeWithoutResult(status -> {
            assertThat(rounds.read(quizId, first.id()).phase()).isEqualTo(Phase.READY);
            rejectRound(() -> rounds.openNext(open), LiveRoundException.Reason.UNSUPPORTED_TRANSACTION);
        });
        assertThat(count("live_round_transitions")).isZero();
        try (var workers = new TestWorkers()) {
            rc().executeWithoutResult(status -> {
                assertThat(rounds.openNext(open).phase()).isEqualTo(Phase.OPEN);
                var peer = workers.executor.submit(() -> {
                    authenticateLive(username);
                    try { return rounds.openNext(roundCommand(second, 1)); }
                    finally { SecurityContextHolder.clearContext(); }
                });
                assertThatCode(() -> assertThat(peer.get(15, TimeUnit.SECONDS).sessionId()).isEqualTo(second.id()))
                        .doesNotThrowAnyException();
                status.setRollbackOnly();
            });
        }
        assertThat(rounds.read(quizId, first.id()).phase()).isEqualTo(Phase.READY);
        assertThat(rounds.read(quizId, second.id()).phase()).isEqualTo(Phase.OPEN);
        assertThat(count("live_round_transitions")).isOne();
    }

    @Test void liveRoundsReadAndAdvanceHaveBoundedSqlAcrossPublicationSizes() {
        UUID first = question(QuestionType.TRUE_FALSE, null);
        var smallRevision = service.publish(command(0, first)).publication().revision().id();
        authenticateLive(username);
        var small = startLiveRoundSession(smallRevision);
        var smallOpen = roundCommand(small, 1);
        int openSmall = measure(() -> assertThat(rounds.openNext(smallOpen).phase()).isEqualTo(Phase.OPEN));
        assertLiveReadRows(0, 1);
        int readSmall = measure(() -> assertThat(rounds.read(quizId, small.id()).phase()).isEqualTo(Phase.OPEN));
        assertLiveReadRows(1, 0);

        authenticate(username);
        UUID[] items = new UUID[12];
        items[0] = first;
        for (int i = 1; i < items.length; i++) {
            items[i] = question(QuestionType.TRUE_FALSE, null);
        }
        var largeRevision = service.publish(command(1, items)).publication().revision().id();
        authenticateLive(username);
        var largeA = startLiveRoundSession(largeRevision);
        var largeB = startLiveRoundSession(largeRevision);
        assertThat(readSmall).isEqualTo(5);
        assertThat(openSmall).isPositive();
        for (var large : List.of(largeA, largeB)) {
            int openLarge = measure(() -> assertThat(rounds.openNext(roundCommand(large, 1)).phase()).isEqualTo(Phase.OPEN));
            assertThat(openLarge).isEqualTo(openSmall);
            assertLiveReadRows(0, 1);
            assertThat(measure(() -> assertThat(rounds.read(quizId, large.id()).phase()).isEqualTo(Phase.OPEN)))
                    .isEqualTo(readSmall);
            assertLiveReadRows(1, 0);
        }
    }

    private static void assertLiveReadRows(int transitions, int items) {
        assertThat(CountingSource.roundRows.get()).isEqualTo(transitions);
        assertThat(CountingSource.roundItemRows.get()).isEqualTo(items);
    }

    private LiveSession startedLiveRoundSession() {
        var create = prepareLiveCreate();
        return startLiveRoundSession(create.revisionId());
    }

    private LiveSession startLiveRoundSession(UUID revisionId) {
        var session = live.create(new LiveSessionService.Create(quizId, revisionId, UUID.randomUUID(), LiveSession.Settings.DEFAULT));
        return live.start(new LiveSessionService.Start(quizId, session.id(), UUID.randomUUID(), 0));
    }

    private List<UUID> revisionItemIds(UUID revisionId) {
        return sql.queryForList("""
                SELECT BIN_TO_UUID(id) FROM quiz_revision_items
                WHERE quiz_revision_id=UUID_TO_BIN(?) ORDER BY authored_position
                """, String.class, revisionId.toString()).stream().map(UUID::fromString).toList();
    }

    private LiveRoundService.Command roundCommand(LiveSession session, long version) {
        return new LiveRoundService.Command(quizId, session.id(), UUID.randomUUID(), version);
    }

    private LiveRoundServiceImpl restartedRounds() {
        return restartedRounds(transactions, clock, metrics);
    }

    private LiveRoundServiceImpl restartedRounds(PlatformTransactionManager manager, Clock phaseClock,
                                                 SimpleMeterRegistry roundMetrics) {
        return new LiveRoundServiceImpl(liveContent, new JdbcLiveSessionRepository(new NamedParameterJdbcTemplate(dataSource), recoveryGuard),
                new JdbcLiveRoundRepository(new JdbcTemplate(dataSource)),
                new JdbcLiveRoundOutboxRepository(new JdbcTemplate(dataSource), recoveryGuard), manager, phaseClock, roundMetrics);
    }

    private void setRoundEventVersion(LiveRoundService.Command command, int version) {
        assertThat(sql.update("""
                UPDATE live_round_transitions SET event_version=?
                WHERE session_id=UUID_TO_BIN(?) AND command_id=UUID_TO_BIN(?)
                """, version, command.sessionId().toString(), command.commandId().toString())).isOne();
    }

    private TransactionTemplate rc() {
        var transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return transaction;
    }

    private <T> T atLiveTime(Instant time, Supplier<T> action) {
        return rc().execute(status -> {
            setLiveTime(time);
            try { return action.get(); }
            finally { sql.execute("SET timestamp = DEFAULT"); }
        });
    }

    private void setLiveTime(Instant time) {
        var seconds = java.math.BigDecimal.valueOf(time.getEpochSecond())
                .add(java.math.BigDecimal.valueOf(time.getNano(), 9));
        sql.update("SET timestamp = ?", seconds);
    }

    private static Object roundOutcome(Supplier<LiveRoundProgress> action) {
        try { return action.get(); }
        catch (LiveRoundException failure) { return failure.reason(); }
    }

    private static void rejectRound(Runnable command, LiveRoundException.Reason expected) {
        assertThatThrownBy(command::run).isInstanceOfSatisfying(LiveRoundException.class,
                failure -> assertThat(failure.reason()).isEqualTo(expected));
    }

    private Instant databaseTime() {
        return sql.queryForObject("SELECT UTC_TIMESTAMP(6)", LocalDateTime.class).toInstant(ZoneOffset.UTC);
    }

    private int quotaCharges() {
        return sql.queryForObject("""
                SELECT COALESCE(SUM(JSON_LENGTH(admissions)),0) FROM auth_rate_limits WHERE dimension='live-join'
                """, Integer.class);
    }

    private long occupancySamples() {
        var ratio = metrics.find("quizmaker.live.lobby.occupancy.ratio").summary();
        return ratio == null ? 0 : ratio.count();
    }

    private Object measuredJoin(String account, LiveSession session, UUID command, LiveAdmissionService.IssuedGrant grant,
                                CyclicBarrier contenders, ConnectionUsage usage) throws Exception {
        authenticateLive(account);
        try {
            contenders.await(10, TimeUnit.SECONDS);
            CountingSource.connectionUsage.set(usage);
            return admission.join(session.id(), command, grant.credential());
        } finally {
            CountingSource.connectionUsage.remove();
            SecurityContextHolder.clearContext();
        }
    }

    private LiveSession openTwoSeatLobby() {
        var create = prepareLiveCreate();
        return live.create(new LiveSessionService.Create(quizId, create.revisionId(), create.commandId(),
                new LiveSession.Settings(2, 30)));
    }

    private LiveAdmissionService.IssuedGrant invite(LiveSession session, String account) {
        user(account, false);
        authenticateLive(username);
        return admission.issue(quizId, session.id(), account, databaseTime().plusSeconds(60));
    }

    private Object attemptJoin(String account, LiveSession session, UUID command, LiveAdmissionService.IssuedGrant grant) {
        authenticateLive(account);
        try { return admission.join(session.id(), command, grant.credential()); }
        catch (LiveAdmissionException failure) { return failure.reason(); }
        finally { SecurityContextHolder.clearContext(); }
    }

    private static void rejectAdmission(Runnable attempt, LiveAdmissionException.Reason expected) {
        assertThatThrownBy(attempt::run).isInstanceOfSatisfying(LiveAdmissionException.class,
                failure -> assertThat(failure.reason()).isEqualTo(expected));
    }

    private static final class TestWorkers implements AutoCloseable {
        private final ExecutorService executor = Executors.newFixedThreadPool(2);

        @Override
        public void close() throws InterruptedException {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private long liveVersion(UUID sessionId) {
        return sql.queryForObject("SELECT state_version FROM live_sessions WHERE id=UUID_TO_BIN(?)",
                Long.class, sessionId.toString());
    }

    private LiveSessionService.Create prepareLiveCreate() {
        UUID revision = service.publish(command(0, question(QuestionType.TRUE_FALSE, null)))
                .publication().revision().id();
        authenticateLive(username);
        return new LiveSessionService.Create(quizId, revision, UUID.randomUUID(), LiveSession.Settings.DEFAULT);
    }

    private void authenticateLive(String account) {
        authenticateLive(users, account);
    }

    private static void authenticateLive(UserRepository users, String account) {
        var principal = new UserDetailsServiceImpl(users).loadUserByUsername(account);
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken
                .authenticated(principal, null, principal.getAuthorities()));
    }

    private LiveSessionService restartedLive() {
        return new LiveSessionServiceImpl(liveContent, new JdbcLiveSessionRepository(new NamedParameterJdbcTemplate(dataSource), recoveryGuard),
                transactions, clock, metrics, teamFacts, false);
    }

    private List<Object> raceLive(Supplier<LiveSession> first, Supplier<LiveSession> second) throws Exception {
        var workers = Executors.newFixedThreadPool(2);
        try {
            var a = workers.submit(() -> liveOutcome(first));
            var b = workers.submit(() -> liveOutcome(second));
            return List.of(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS));
        } finally {
            faults.liveContenders = null;
            workers.shutdownNow();
            assertThat(workers.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private Object liveOutcome(Supplier<LiveSession> action) {
        authenticateLive(username);
        try { return action.get(); }
        catch (LiveSessionException failure) { return failure; }
        finally { SecurityContextHolder.clearContext(); }
    }

    private static void rejectLive(Runnable action, LiveSessionException.Reason expected) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(LiveSessionException.class,
                failure -> assertThat(failure.reason()).isEqualTo(expected));
    }

    @Test void firstPublicationReplayChangedDraftAndHistoryKeepOneAuthoritativeBoundary() {
        UUID question = question(QuestionType.MCQ_SINGLE, null);
        assertThat(service.current(quizId)).isEmpty(); assertThat(service.history(quizId, 0, 10)).isEmpty();
        var command = command(0, question);
        var first = service.publish(command);
        assertThat(first.publication().version()).isEqualTo(1);
        var original = service.read(quizId, first.publication().revision().id());
        var form = form(original);
        assertThat(forms.createOrReplay(ownerId, form)).isEqualTo(form);
        // The real mutable writer changes the next draft without modifying the stored content/form.
        edit(question, "Corrected draft");
        var replay = restarted().publish(command);
        assertThat(replay.replayed()).isTrue(); assertThat(replay.publication()).isEqualTo(first.publication());
        assertThat(service.current(quizId)).contains(first.publication());
        var next = service.publish(command(1, question));
        assertThat(next.publication().version()).isEqualTo(2);
        assertThat(next.publication().revision().id()).isNotEqualTo(first.publication().revision().id());
        assertThat(service.read(quizId, original.revision().id())).isEqualTo(original);
        assertThat(forms.findByIds(ownerId, List.of(form.id()))).containsExactly(form);
        assertThat(service.read(quizId, next.publication().revision().id()).content().items().get(0).question().questionText())
                .isEqualTo("Corrected draft");
        assertThat(service.publish(command).publication()).isEqualTo(first.publication());
        assertThat(service.current(quizId)).contains(next.publication());
        assertThat(service.history(quizId, 0, 1).getTotalElements()).isEqualTo(2);
        assertThat(service.history(quizId, 1, 1).getContent()).hasSize(1);
        assertThat(quizzes.findById(quizId).orElseThrow().getStatus()).isEqualTo(QuizStatus.DRAFT);
    }

    @Test void identicalContentReusesIdentityAndRepublishingAnOldRevisionAdvancesTheCounter() {
        UUID question = question(QuestionType.TRUE_FALSE, null);
        var first = service.publish(command(0, question));
        assertThat(service.publish(command(0, question)).publication()).isEqualTo(first.publication());
        assertThat(count("quiz_revisions")).isEqualTo(1);
        edit(question, "Second draft"); var second = service.publish(command(1, question));
        edit(question, "Synthetic question"); var back = service.publish(command(2, question));
        assertThat(back.publication().revision()).isEqualTo(first.publication().revision());
        assertThat(back.publication().version()).isEqualTo(3);
        assertThat(count("quiz_revisions")).isEqualTo(2);
        edit(question, "Third draft");
        assertReason(() -> service.publish(command(1, question)), STALE_PUBLICATION);
        assertThat(service.current(quizId)).contains(back.publication());
        assertThat(second.publication().revision().id()).isNotEqualTo(back.publication().revision().id());
    }

    @Test void publicLearningStartsFromEmptyStorageAndKeepsTheOriginalFormAfterEdits() {
        UUID first = question(QuestionType.TRUE_FALSE, null);
        UUID second = question(QuestionType.MCQ_SINGLE, null);
        UUID third = question(QuestionType.TRUE_FALSE, null);
        var publication = service.publish(command(0, first, second, third)).publication().revision();
        var content = service.read(quizId, publication.id()).content();
        var source = new LearningSession.Source(1, quizId, content.id(), content.schemaVersion());
        var ids = content.items().stream().map(i -> i.question().id()).toList();
        loginLearner(username);
        for (String table : List.of("spaced_repetition_entry", "learning_session", "learning_schedule_cycle",
                "learning_review_event", "question_revision_contract_bindings")) assertThat(count(table)).isZero();
        var emptyKey = new LearningStudyService.Start(UUID.randomUUID(), source, 3);
        var empty = study.start(emptyKey);
        assertThat(empty.form().outcome()).isEqualTo(LearningForm.Outcome.EMPTY_COMPLETE);
        assertThat(count("learning_schedule_slot")).isZero();

        var enrollment = new LearningStudyService.Enroll(UUID.randomUUID(), source, ids);
        var receipt = study.enroll(enrollment);
        assertThat(receipt.items()).extracting(LearningStudyService.EnrolledItem::questionRevisionId)
                .containsExactlyElementsOf(ids);
        assertThat(count("question_revision_contract_bindings")).isEqualTo(3);
        assertThat(count("learning_schedule_cycle")).isEqualTo(3);
        assertThat(study.enroll(enrollment)).isEqualTo(receipt);
        assertThat(study.start(emptyKey)).isEqualTo(empty);
        deniedLearning(() -> study.enroll(new LearningStudyService.Enroll(enrollment.commandId(), source, ids.subList(0,2))),
                LearningSessionException.Reason.CONFLICT);
        var begin = new LearningStudyService.Start(UUID.randomUUID(), source, 3);
        var due = dueSelection.select(new LearningDueSelectionService.Select(1, source, 3, null)).items();
        var original = study.start(begin);
        assertThat(original.form().items()).extracting(LearningForm.Item::questionRevisionId)
                .containsExactlyElementsOf(due.stream().map(LearningDueSelection.Item::questionRevisionId).toList());
        assertThat(count("learning_cycle_session")).isEqualTo(3);
        var single = study.start(new LearningStudyService.Start(UUID.randomUUID(), source, 1));
        int smallReads = measure(() -> study.resume(single.form().sessionId()));
        assertThat(CountingSource.selectedQuestions.get()).isOne();
        assertThat(measure(() -> study.resume(original.form().sessionId()))).isEqualTo(smallReads);
        assertThat(CountingSource.selectedQuestions.get()).isEqualTo(3);

        sql.update("UPDATE quizzes SET shuffle_learning_questions=TRUE WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString());
        var shuffledKey = new LearningStudyService.Start(UUID.randomUUID(), source, 3);
        var shuffled = study.start(shuffledKey);
        assertThat(shuffled.form().items()).containsExactlyInAnyOrderElementsOf(original.form().items());
        assertThat(sql.queryForObject("SELECT shuffled FROM learning_session_start WHERE session_id=UUID_TO_BIN(?)",
                Boolean.class, shuffled.form().sessionId().toString())).isTrue();
        sql.update("UPDATE quizzes SET shuffle_learning_questions=FALSE WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString());
        edit(first, "Changed in publication B");
        service.publish(command(1, first, second, third));
        assertThat(study.start(shuffledKey)).isEqualTo(shuffled);
        LearningStudyService restarted = beans.createBean(LearningStudyServiceImpl.class);
        assertThat(restarted).isNotSameAs(study);
        assertThat(restarted.resume(shuffled.form().sessionId())).isEqualTo(shuffled);
        assertThat(restarted.start(shuffledKey)).isEqualTo(shuffled);
        assertThat(study.resume(original.form().sessionId())).isEqualTo(original);
        assertThat(study.start(begin)).isEqualTo(original);
        deniedLearning(() -> study.start(new LearningStudyService.Start(begin.commandId(), source, 2)),
                LearningSessionException.Reason.CONFLICT);
        String foreignName = "other-" + UUID.randomUUID().toString().substring(0,8);
        user(foreignName, true);
        loginLearner(foreignName);
        deniedLearning(() -> study.resume(original.form().sessionId()), LearningSessionException.Reason.UNAVAILABLE);
        deniedLearning(() -> study.enroll(enrollment), LearningSessionException.Reason.SOURCE_UNAVAILABLE);
        loginLearner(username);
        sql.update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", ownerId.toString());
        deniedLearning(() -> study.start(begin), LearningSessionException.Reason.SOURCE_UNAVAILABLE);
        deniedLearning(() -> study.enroll(enrollment), LearningSessionException.Reason.SOURCE_UNAVAILABLE);
        deniedLearning(() -> study.resume(shuffled.form().sessionId()), LearningSessionException.Reason.SOURCE_UNAVAILABLE);
        for (String table : List.of("attempts","answers","attempt_accepted_response","attempt_automatic_result",
                "learning_review_event","spaced_repetition_entry")) assertThat(count(table)).isZero();
    }

    @Test void publicLearningRollsBackPreparationEnrollmentAndReachedFormWrites() {
        UUID question = question(QuestionType.TRUE_FALSE, null);
        var pub = service.publish(command(0,question)).publication().revision();
        var content = service.read(quizId, pub.id()).content();
        var source = new LearningSession.Source(1,quizId,pub.id(),content.schemaVersion());
        loginLearner(username);
        var questions = List.of(content.items().get(0).question().id());
        var cmd = new LearningStudyService.Enroll(UUID.randomUUID(),source,questions);
        var outer = new TransactionTemplate(transactions);
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var incompatible = new TransactionTemplate(transactions);
        incompatible.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        deniedLearning(() -> incompatible.executeWithoutResult(status -> study.enroll(cmd)),
                LearningSessionException.Reason.UNSUPPORTED_TRANSACTION);
        assertThat(count("learning_command_budget")).isZero();
        outer.executeWithoutResult(status -> {
            study.enroll(cmd);
            for (String table : List.of("learning_prepared_publication","question_revision_contract_bindings",
                    "learning_enrollment_item","learning_schedule_cycle","learning_command_budget")) assertThat(count(table)).isOne();
            status.setRollbackOnly();
        });
        for (String table : List.of("learning_prepared_publication","question_revision_contract_bindings",
                "learning_enrollment_item","learning_schedule_cycle","learning_command_budget")) assertThat(count(table)).isZero();
        study.enroll(cmd);
        var begin = new LearningStudyService.Start(UUID.randomUUID(),source,1);
        outer.executeWithoutResult(status -> {
            study.start(begin);
            for (String table : List.of("learning_cycle_session","learning_form_item","learning_session_start"))
                assertThat(count(table)).isOne();
            status.setRollbackOnly();
        });
        for (String table : List.of("learning_session","learning_form","learning_cycle_session","learning_session_start"))
            assertThat(count(table)).isZero();
        long balance = sql.queryForObject("SELECT credit_units FROM learning_command_budget", Long.class);
        sql.execute("""
                CREATE TRIGGER learning_start_write_failure AFTER INSERT ON learning_session_start FOR EACH ROW
                BEGIN
                    IF EXISTS (SELECT 1 FROM learning_form_item WHERE form_id=NEW.form_id)
                       AND EXISTS (SELECT 1 FROM learning_cycle_session WHERE session_id=NEW.session_id) THEN
                        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='LEARNING_PRIVATE_START_DIAGNOSTIC';
                    END IF;
                END
                """);
        try (var logs = new LearningTransactionLogs()) {
            deniedLearning(() -> study.start(begin), LearningSessionException.Reason.PERSISTENCE_UNAVAILABLE);
            logs.assertCleanFailure(JdbcLearningStudyRepository.class, "recordStart", "INSERT INTO learning_session_start",
                    ownerId.toString(), begin.commandId().toString());
        } finally { sql.execute("DROP TRIGGER learning_start_write_failure"); }
        for (String table : List.of("learning_session", "learning_form", "learning_cycle_session", "learning_session_start")) {
            assertThat(count(table)).isZero();
        }
        assertThat(sql.queryForObject("SELECT credit_units FROM learning_command_budget", Long.class)).isEqualTo(balance);
        assertThat(study.start(begin).items()).hasSize(1);
    }

    @Test void learningAnswersFollowSavedOrderAndReplayTheOriginalAcknowledgementAfterCompletion() throws Exception {
        var fixture = enrolledLearning(2);
        sql.update("UPDATE quizzes SET shuffle_learning_questions=TRUE WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString());
        var form = study.start(fixture.start());
        UUID session = form.form().sessionId();
        var first = answer(form, 0);
        var second = answer(form, 1);
        var mvc = learningHttp(study);
        var outOfOrder = new LearningReview.Command(session, second.commandId(), 1, second.sourceItemId(),
                second.rating(), second.response());
        var staleVersion = new LearningReview.Command(session, first.commandId(), 2, first.sourceItemId(),
                first.rating(), first.response());
        for (var rejected : List.of(outOfOrder, staleVersion)) {
            mvc.perform(learningAnswer(rejected)).andExpect(status().isConflict()).andExpect(jsonPath("$.type").value(
                    uk.gegc.quizmaker.shared.api.problem.ErrorTypes.OPTIMISTIC_LOCK_CONFLICT.toString()));
        }
        var foreign = "peer-" + UUID.randomUUID().toString().substring(0, 8);
        user(foreign, true);
        loginLearner(foreign);
        mvc.perform(learningAnswer(first)).andExpect(status().isNotFound());
        loginLearner(username);
        var wrongType = answerWith(first, json.createObjectNode().put("type", "OPEN").put("answer", "unmatched"));
        mvc.perform(learningAnswer(wrongType)).andExpect(status().isBadRequest());
        var firstQuestion = form.form().items().get(0).questionRevisionId().toString();
        // Deliberately damage retained strategy metadata for this scenario, then restore the valid control.
        sql.update("UPDATE learning_schedule_cycle SET strategy_id='fsrs/v99' WHERE question_revision_id=UUID_TO_BIN(?)", firstQuestion);
        mvc.perform(learningAnswer(first)).andExpect(status().isUnprocessableEntity());
        sql.update("UPDATE learning_schedule_cycle SET strategy_id='fsrs/v1' WHERE question_revision_id=UUID_TO_BIN(?)", firstQuestion);
        assertThat(count("learning_session_response")).isZero();
        assertThat(count("learning_review_event")).isZero();

        var firstAck = mvc.perform(learningAnswer(first)).andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionVersion").value(2))
                .andExpect(jsonPath("$.completed").value(false))
                .andExpect(jsonPath("$.nextItemId").value(second.sourceItemId().toString()))
                .andReturn().getResponse().getContentAsString();
        mvc.perform(learningAnswer(answerWith(first, json.createObjectNode().put("type", "TRUE_FALSE").put("answer", false))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.type").value(
                        uk.gegc.quizmaker.shared.api.problem.ErrorTypes.IDEMPOTENCY_CONFLICT.toString()));
        mvc.perform(get("/api/v1/learning/sessions/" + session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewedItems").value(1))
                .andExpect(jsonPath("$.nextItemId").value(second.sourceItemId().toString()));
        mvc.perform(learningAnswer(second)).andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionVersion").value(3)).andExpect(jsonPath("$.completed").value(true));
        var restarted = beans.createBean(LearningStudyServiceImpl.class);
        var restartedHttp = learningHttp(restarted);
        assertThat(restartedHttp.perform(learningAnswer(first)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).isEqualTo(firstAck);
        assertThat(restarted.start(fixture.start())).isEqualTo(form);
        assertThat(restarted.resume(session).progress().completed()).isTrue();
        mvc.perform(learningAnswer(new LearningReview.Command(session, UUID.randomUUID(), 3, first.sourceItemId(),
                first.rating(), first.response()))).andExpect(status().isConflict());
        assertThat(count("learning_session_response")).isEqualTo(2);
        assertThat(count("learning_review_event")).isEqualTo(2);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM learning_cycle_session WHERE released=1", Integer.class)).isEqualTo(2);
        assertThat(learningCredit()).isEqualTo(16 * 60_000_000L);
        for (var table : List.of("attempts", "answers", "attempt_accepted_response", "attempt_automatic_result",
                "spaced_repetition_entry", "repetition_review_log")) assertThat(count(table)).as(table).isZero();
        sql.update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", ownerId.toString());
        restartedHttp.perform(learningAnswer(first)).andExpect(status().isNotFound());
        assertThat(count("learning_review_event")).isEqualTo(2);
    }

    @Test void learningGetAndRespondClassifyCorruptRetainedContentAsAStorageError() throws Exception {
        var fixture = enrolledLearning(1);
        var form = study.start(fixture.start());
        var command = answer(form, 0);
        var mvc = learningHttp(study);
        var question = fixture.questions().get(0);
        var snapshot = learningSchedules.read(fixture.start().source(), question);
        long credit = learningCredit();
        String original = sql.queryForObject("SELECT content FROM question_revisions WHERE id=UUID_TO_BIN(?)",
                String.class, question.toString());
        sql.update("UPDATE question_revisions SET content=JSON_OBJECT('privateProbe','LEARNING_PRIVATE_CONTENT') WHERE id=UUID_TO_BIN(?)",
                question.toString());
        try {
            for (var request : List.of(get("/api/v1/learning/sessions/" + command.sessionId()), learningAnswer(command))) {
                String error = mvc.perform(request).andExpect(status().isInternalServerError())
                        .andExpect(jsonPath("$.status").value(500)).andReturn().getResponse().getContentAsString();
                assertThat(error).doesNotContain("privateProbe", "LEARNING_PRIVATE_CONTENT");
            }
            assertThat(count("learning_session_response")).isZero();
            assertThat(count("learning_review_event")).isZero();
            assertThat(learningCredit()).isEqualTo(credit);
            assertThat(learningSchedules.read(fixture.start().source(), question)).isEqualTo(snapshot);
        } finally {
            sql.update("UPDATE question_revisions SET content=? WHERE id=UUID_TO_BIN(?)", original, question.toString());
        }
        assertThat(study.resume(form.form().sessionId())).isEqualTo(form);
        mvc.perform(learningAnswer(command)).andExpect(status().isOk()).andExpect(jsonPath("$.completed").value(true));
        assertThat(count("learning_review_event")).isOne();
    }

    @Test void learningRejectsAnUnchangedChoiceWhenAnotherSavedOptionIsMissing() throws Exception {
        var fixture = enrollLearning(question(QuestionType.MCQ_SINGLE, null));
        var source = fixture.start().source();
        var first = study.start(fixture.start());
        var second = study.start(new LearningStudyService.Start(UUID.randomUUID(), source, 1));
        var item = first.form().items().get(0);
        assertThat(second.form().items()).containsExactly(item);
        UUID replaced = item.optionIds().get(0);
        UUID unchanged = item.optionIds().get(1);
        UUID replacement = UUID.randomUUID();
        var command = answerWith(answer(first, 0), json.createObjectNode().put("type", "MCQ_SINGLE")
                .put("selectedOptionId", unchanged.toString()));
        var mvc = learningHttp(study);
        var getFirst = get("/api/v1/learning/sessions/" + command.sessionId());
        var getSecond = get("/api/v1/learning/sessions/" + second.form().sessionId());
        mvc.perform(getFirst).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
        long credit = learningCredit();
        var snapshot = learningSchedules.read(source, item.questionRevisionId());

        String changeOptionId = """
                UPDATE question_option_revisions SET id=UUID_TO_BIN(?)
                WHERE question_revision_id=UUID_TO_BIN(?) AND id=UUID_TO_BIN(?)
                """;
        assertThat(sql.update(changeOptionId, replacement.toString(), item.questionRevisionId().toString(),
                replaced.toString())).isOne();
        try {
            mvc.perform(getFirst).andExpect(status().isInternalServerError());
            mvc.perform(learningAnswer(command)).andExpect(status().isInternalServerError());
            assertThat(count("learning_session_response")).isZero();
            assertThat(count("learning_review_event")).isZero();
            assertThat(learningSchedules.read(source, item.questionRevisionId())).isEqualTo(snapshot);
            assertThat(learningCredit()).isEqualTo(credit);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM learning_cycle_session WHERE released=0", Integer.class))
                    .isEqualTo(2);
        } finally {
            assertThat(sql.update(changeOptionId, replaced.toString(), item.questionRevisionId().toString(),
                    replacement.toString())).isOne();
        }
        mvc.perform(getFirst).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
        mvc.perform(getSecond).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
        mvc.perform(learningAnswer(command)).andExpect(status().isOk()).andExpect(jsonPath("$.completed").value(true));
        mvc.perform(getSecond).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUPERSEDED"));
        assertThat(count("learning_session_response")).isOne();
        assertThat(count("learning_review_event")).isOne();
    }

    @Test void explicitPracticeKeepsTheScheduleAndEarlyReviewAdvancesTheSameCycleOnce() throws Exception {
        var fixture = enrolledLearning(1);
        var question = fixture.questions().get(0);
        var source = fixture.start().source();
        var mvc = learningHttp(study);
        var due = study.start(fixture.start());
        var badEarly = explicitStart(fixture, UUID.randomUUID(), LearningSessionApi.SelectionMode.EARLY, question);
        mvc.perform(badEarly).andExpect(status().isConflict());
        assertThat(count("learning_session")).isOne();
        mvc.perform(learningAnswer(answer(due, 0))).andExpect(status().isOk());
        var initial = learningSchedules.read(source, question);
        assertThat(initial.state().dueAt()).isAfter(clock.instant());
        assertThat(initial.state().sequence()).isOne();

        var practice = sessionOf(mvc, explicitStart(fixture, UUID.randomUUID(), LearningSessionApi.SelectionMode.PRACTICE, question));
        mvc.perform(learningAnswer(answer(practice, 0))).andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(true)).andExpect(jsonPath("$.nextDueAt").doesNotExist());
        assertThat(learningSchedules.read(source, question)).isEqualTo(initial);
        assertThat(count("learning_review_event")).isOne();

        UUID key = UUID.randomUUID();
        var early = sessionOf(mvc, explicitStart(fixture, key, LearningSessionApi.SelectionMode.EARLY, question));
        assertThat(early.mode()).isEqualTo(LearningReview.Mode.EARLY);
        var earlyPeer = sessionOf(mvc, explicitStart(fixture, UUID.randomUUID(), LearningSessionApi.SelectionMode.EARLY, question));
        mvc.perform(explicitStart(fixture, key, LearningSessionApi.SelectionMode.PRACTICE, question)).andExpect(status().isConflict());
        mvc.perform(explicitStart(fixture, UUID.randomUUID(), LearningSessionApi.SelectionMode.PRACTICE, UUID.randomUUID()))
                .andExpect(status().isNotFound());
        var earlyCommand = answer(early, 0);
        var confirmed = study.respond(earlyCommand);
        assertThat(study.respond(earlyCommand)).isEqualTo(confirmed);
        assertThat(study.resume(earlyPeer.form().sessionId()).progress().status()).isEqualTo(LearningReview.Status.SUPERSEDED);
        var advanced = learningSchedules.read(source, question);
        assertThat(advanced.expected().cycleId()).isEqualTo(initial.expected().cycleId());
        assertThat(advanced.state().sequence()).isEqualTo(2);
        assertThat(advanced.state().dueAt()).isEqualTo(confirmed.nextDueAt());
        assertThat(count("learning_session_response")).isEqualTo(3);
        assertThat(count("learning_review_event")).isEqualTo(2);
        assertThat(count("learning_schedule_cycle")).isOne();

        var replacement = learningSchedules.execute(new LearningScheduleService.Restart(1, UUID.randomUUID(), source,
                question, advanced.expected(), FsrsManifest.approved())).snapshot();
        assertThat(replacement.expected().cycleId()).isNotEqualTo(advanced.expected().cycleId());
        assertThat(study.respond(earlyCommand)).isEqualTo(confirmed);
        var oldSessionNewCommand = answer(early, 0);
        deniedLearning(() -> study.respond(oldSessionNewCommand), LearningSessionException.Reason.REVIEW_COMPLETE);
        assertThat(learningSchedules.read(source, question)).isEqualTo(replacement);
        assertThat(count("learning_review_event")).isEqualTo(2);
    }

    @Test void concurrentLearningResponsesGiveOneReviewAndKeepTheExactReplay() throws Exception {
        var fixture = enrolledLearning(2);
        var source = fixture.start().source();
        var overlapping = study.start(fixture.start());
        var form = study.start(new LearningStudyService.Start(UUID.randomUUID(), source, 1));
        var sharedQuestion = form.form().items().get(0).questionRevisionId();
        assertThat(overlapping.form().items().get(0).questionRevisionId()).isEqualTo(sharedQuestion);
        var practice = study.start(new LearningStudyService.Start(UUID.randomUUID(), source, 1,
                LearningReview.Mode.PRACTICE, sharedQuestion));
        var winner = answer(form, 0);
        var peer = answer(overlapping, 0);
        var outer = new TransactionTemplate(transactions);
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(4);
        assertThat(study.resume(overlapping.form().sessionId()).progress().status()).isEqualTo(LearningReview.Status.ACTIVE);
        try {
            var first = workers.submit(() -> {
                loginLearner(username);
                return outer.execute(value -> {
                    var result = study.respond(winner);
                    assertThat(count("learning_review_event")).isOne();
                    reached.countDown();
                    await(release);
                    return result;
                });
            });
            assertThat(reached.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(count("learning_review_event")).isZero();
            var second = workers.submit(() -> {
                loginLearner(username);
                deniedLearning(() -> study.respond(peer), LearningSessionException.Reason.REVIEW_SUPERSEDED);
            });
            var sameCommand = workers.submit(() -> {
                loginLearner(username);
                return study.respond(winner);
            });
            var reader = workers.submit(() -> {
                loginLearner(username);
                return study.resume(overlapping.form().sessionId());
            });
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> admin.queryForObject("""
                    SELECT COUNT(*)>=3 FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l
                    ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    WHERE l.OBJECT_SCHEMA=? AND l.OBJECT_NAME='learning_command_budget'
                    """, Boolean.class, SCHEMA));
            release.countDown();
            var accepted = first.get(15, TimeUnit.SECONDS);
            second.get(15, TimeUnit.SECONDS);
            assertThat(accepted.progress().completed()).isTrue();
            assertThat(sameCommand.get(15, TimeUnit.SECONDS)).isEqualTo(accepted);
            assertThat(reader.get(15, TimeUnit.SECONDS).progress().status()).isEqualTo(LearningReview.Status.SUPERSEDED);
            assertThat(study.start(fixture.start())).isEqualTo(overlapping);
            var restarted = beans.createBean(LearningStudyServiceImpl.class);
            var mvc = learningHttp(restarted);
            mvc.perform(get("/api/v1/learning/sessions/" + peer.sessionId())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("SUPERSEDED"))
                    .andExpect(jsonPath("$.sessionVersion").value(2))
                    .andExpect(jsonPath("$.completed").value(false))
                    .andExpect(jsonPath("$.reviewedItems").value(0))
                    .andExpect(jsonPath("$.nextItemId").doesNotExist())
                    .andExpect(jsonPath("$.allowedActions.length()").value(1))
                    .andExpect(jsonPath("$.allowedActions[0]").value("READ_SESSION"));
            var latestVersion = new LearningReview.Command(peer.sessionId(), peer.commandId(), 2, peer.sourceItemId(),
                    peer.rating(), peer.response());
            long credit = learningCredit();
            mvc.perform(learningAnswer(latestVersion)).andExpect(status().isConflict()).andExpect(jsonPath("$.type")
                    .value(uk.gegc.quizmaker.shared.api.problem.ErrorTypes.DATA_CONFLICT.toString()));
            assertThat(learningCredit()).isEqualTo(credit);
            assertThat(count("learning_review_event")).isOne();
            assertThat(count("learning_session_response")).isOne();

            // The practice capture survives supersession and still gives the ordinary restart barrier.
            assertThat(restarted.resume(practice.form().sessionId())).isEqualTo(practice);
            assertThatThrownBy(() -> restartLearningCycle(source, sharedQuestion))
                    .isInstanceOfSatisfying(LearningScheduleException.class, failure ->
                            assertThat(failure.reason()).isEqualTo(LearningScheduleException.Reason.ACTIVE_SESSION));
            assertThat(restarted.respond(answer(practice, 0)).nextDueAt()).isNull();
            for (var item : overlapping.form().items()) {
                var restart = restartLearningCycle(source, item.questionRevisionId());
                assertThat(restart.cycleVersion()).isEqualTo(2);
            }
            assertThat(restarted.respond(winner)).isEqualTo(accepted);
            assertThat(count("learning_review_event")).isOne();
            assertThat(count("learning_session_response")).isEqualTo(2);
        } finally {
            release.countDown();
            workers.shutdownNow();
        }
    }

    @Test void resumeOverlappingTheCompletingResponseShowsTheCommittedTerminalStateInsteadOfAnError() throws Exception {
        var fixture = enrolledLearning(1);
        var own = study.start(fixture.start());
        var peer = study.start(new LearningStudyService.Start(UUID.randomUUID(), fixture.start().source(), 1));
        var winning = answer(own, 0);
        var mvc = learningHttp(study);
        var outer = new TransactionTemplate(transactions);
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var responseWritten = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(3);
        try {
            // Keep the real completion/supersession transaction uncommitted while both GETs arrive.
            var writer = pool.submit(() -> {
                loginLearner(username);
                try {
                    return outer.execute(status -> {
                        var result = study.respond(winning);
                        responseWritten.countDown();
                        await(release);
                        return result;
                    });
                } finally { SecurityContextHolder.clearContext(); }
            });
            await(responseWritten);
            assertThat(count("learning_review_event")).isZero();
            var reads = new ArrayList<Future<String>>();
            for (var session : List.of(own.form().sessionId(), peer.form().sessionId())) {
                reads.add(pool.submit(() -> {
                    loginLearner(username);
                    try {
                        var response = mvc.perform(get("/api/v1/learning/sessions/" + session)).andReturn().getResponse();
                        return response.getStatus() + " " + json.readTree(response.getContentAsString()).path("status").asText();
                    } finally { SecurityContextHolder.clearContext(); }
                }));
            }
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> admin.queryForObject("""
                    SELECT COUNT(*)>=2 FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l
                    ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    WHERE l.OBJECT_SCHEMA=? AND l.OBJECT_NAME='learning_command_budget'
                    """, Boolean.class, SCHEMA));
            release.countDown();
            assertThat(writer.get(30, TimeUnit.SECONDS).progress().completed()).isTrue();
            assertThat(reads.get(0).get(30, TimeUnit.SECONDS)).isEqualTo("200 COMPLETED");
            assertThat(reads.get(1).get(30, TimeUnit.SECONDS)).isEqualTo("200 SUPERSEDED");
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(count("learning_review_event")).isOne();
        mvc.perform(get("/api/v1/learning/sessions/" + own.form().sessionId())).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));
        mvc.perform(get("/api/v1/learning/sessions/" + peer.form().sessionId())).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUPERSEDED"));
    }

    @Test void supersessionPreservesAnEarlierAcceptedResponseAndItsReplay() throws Exception {
        var fixture = enrolledLearning(2);
        var remaining = study.start(fixture.start());
        var first = answer(remaining, 0);
        var firstAck = study.respond(first);
        var winner = study.start(new LearningStudyService.Start(UUID.randomUUID(), fixture.start().source(), 1));
        assertThat(winner.form().items().get(0).sourceItemId()).isEqualTo(firstAck.progress().nextItemId());
        study.respond(answer(winner, 0));

        var superseded = study.resume(remaining.form().sessionId()).progress();
        assertThat(superseded.status()).isEqualTo(LearningReview.Status.SUPERSEDED);
        assertThat(superseded.reviewedItems()).isOne();
        assertThat(superseded.version()).isEqualTo(3);
        assertThat(study.respond(first)).isEqualTo(firstAck);
        assertThat(count("learning_session_response")).isEqualTo(2);
        assertThat(count("learning_review_event")).isEqualTo(2);
    }

    @Test void supersessionMigrationReconcilesAnOverlappingV123Session() throws Exception {
        var fixture = enrolledLearning(2);
        var source = fixture.start().source();
        var overlapping = study.start(fixture.start());
        var winning = study.start(new LearningStudyService.Start(UUID.randomUUID(), source, 1));
        var winner = answer(winning, 0);
        var acknowledgement = study.respond(winner);
        // Recreate the exact V123 state after the winning acknowledgement and event committed.
        // The old writer had left the peer's captures unreleased and stored no terminal marker.
        sql.update("UPDATE learning_cycle_session SET released=0 WHERE session_id=UUID_TO_BIN(?)",
                overlapping.form().sessionId().toString());
        sql.execute("ALTER TABLE learning_session_start DROP CHECK chk_learning_start_superseded, DROP COLUMN superseded");
        var migration = new org.springframework.core.io.ClassPathResource("db/migration/V124__release_superseded_learning_sessions.sql");
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(migration).execute(dataSource);
        assertThat(study.resume(overlapping.form().sessionId()).progress().status()).isEqualTo(LearningReview.Status.SUPERSEDED);
        for (var item : overlapping.form().items()) {
            assertThat(restartLearningCycle(source, item.questionRevisionId()).cycleVersion()).isEqualTo(2);
        }
        assertThat(study.respond(winner)).isEqualTo(acknowledgement);
        assertThat(count("learning_review_event")).isOne();
        assertThat(count("learning_session_response")).isOne();
    }

    private LearningSchedule.Snapshot restartLearningCycle(LearningSession.Source source, UUID question) {
        var before = learningSchedules.read(source, question);
        return learningSchedules.execute(new LearningScheduleService.Restart(1, UUID.randomUUID(), source, question,
                before.expected(), FsrsManifest.approved())).snapshot();
    }

    @Test void learningResponseRollsBackScheduleProgressAndCreditAfterReachingTheReceiptWrite() throws Exception {
        var fixture = enrolledLearning(1);
        var form = study.start(fixture.start());
        var overlapping = study.start(new LearningStudyService.Start(UUID.randomUUID(), fixture.start().source(), 1));
        UUID peerSession = overlapping.form().sessionId();
        var response = answer(form, 0);
        long credit = learningCredit();
        var mvc = learningHttp(study);
        sql.execute("""
                CREATE TRIGGER fail_learning_response AFTER INSERT ON learning_session_response FOR EACH ROW
                BEGIN
                  IF EXISTS(SELECT 1 FROM learning_review_event WHERE command_id=NEW.command_id)
                     AND EXISTS(SELECT 1 FROM learning_session_start WHERE session_id=NEW.session_id AND reviewed_items=1)
                     AND EXISTS(SELECT 1 FROM learning_session_start WHERE session_id=UUID_TO_BIN('%s') AND superseded=1)
                     AND EXISTS(SELECT 1 FROM learning_cycle_session WHERE session_id=UUID_TO_BIN('%s') AND released=1)
                  THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='PRIVATE_RESPONSE_WRITE_REACHED'; END IF;
                END
                """.formatted(peerSession, peerSession));
        try (var logs = new LearningTransactionLogs()) {
            mvc.perform(learningAnswer(response)).andExpect(status().isServiceUnavailable());
            logs.assertCleanFailure(JdbcLearningStudyRepository.class, "recordResponse",
                    "PRIVATE_RESPONSE_WRITE_REACHED", response.commandId().toString());
        } finally {
            sql.execute("DROP TRIGGER fail_learning_response");
        }
        assertThat(count("learning_review_event")).isZero();
        assertThat(count("learning_session_response")).isZero();
        assertThat(learningCredit()).isEqualTo(credit);
        assertThat(study.resume(form.form().sessionId())).isEqualTo(form);
        assertThat(study.resume(peerSession)).isEqualTo(overlapping);

        var incompatible = new TransactionTemplate(transactions);
        incompatible.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        deniedLearning(() -> incompatible.executeWithoutResult(value -> study.respond(response)),
                LearningSessionException.Reason.UNSUPPORTED_TRANSACTION);
        assertThat(learningCredit()).isEqualTo(credit);
        var outer = new TransactionTemplate(transactions);
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        outer.executeWithoutResult(transaction -> {
            assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("READ-COMMITTED");
            assertThat(study.respond(response).progress().completed()).isTrue();
            assertThat(count("learning_review_event")).isOne();
            assertThat(count("learning_session_response")).isOne();
            assertThat(study.resume(peerSession).progress().status()).isEqualTo(LearningReview.Status.SUPERSEDED);
            transaction.setRollbackOnly();
        });
        assertThat(learningCredit()).isEqualTo(credit);
        assertThat(count("learning_review_event")).isZero();
        assertThat(count("learning_session_response")).isZero();
        assertThat(study.resume(form.form().sessionId())).isEqualTo(form);
        assertThat(study.resume(peerSession)).isEqualTo(overlapping);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM learning_cycle_session WHERE released=1", Integer.class)).isZero();
        mvc.perform(learningAnswer(response)).andExpect(status().isOk());
        assertThat(study.resume(peerSession).progress().status()).isEqualTo(LearningReview.Status.SUPERSEDED);
        assertThat(count("learning_review_event")).isOne();
    }

    @Test void learningRateDenialAndStoreFailureCannotChangeTheScheduleOrProgress() throws Exception {
        var fixture = enrolledLearning(1);
        var form = study.start(fixture.start());
        var request = learningAnswer(answer(form, 0));
        var mvc = learningHttp(study);
        sql.update("UPDATE learning_command_budget SET credit_units=0");
        mvc.perform(request).andExpect(status().isTooManyRequests())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Retry-After", "1"));
        sql.update("UPDATE learning_command_budget SET credit_units=60000000");
        sql.execute("""
                CREATE TRIGGER fail_learning_credit BEFORE UPDATE ON learning_command_budget FOR EACH ROW
                SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='synthetic outage'
                """);
        try {
            mvc.perform(request).andExpect(status().isServiceUnavailable());
        } finally {
            sql.execute("DROP TRIGGER fail_learning_credit");
        }
        assertThat(count("learning_review_event")).isZero();
        assertThat(count("learning_session_response")).isZero();
        assertThat(study.resume(form.form().sessionId())).isEqualTo(form);
        assertThat(learningCredit()).isEqualTo(60_000_000L);
        mvc.perform(request).andExpect(status().isOk());
        assertThat(learningCredit()).isZero();
        mvc.perform(request).andExpect(status().isOk());
        assertThat(count("learning_review_event")).isOne();
    }

    @Test void learningResponseReadsOneImmutableQuestionAcrossDifferentFormSizes() {
        var fixture = enrolledLearning(6);
        var small = study.start(new LearningStudyService.Start(UUID.randomUUID(), fixture.start().source(), 2));
        int smallStatements = measure(() -> assertThat(study.respond(answer(small, 0)).progress().reviewedItems()).isOne());
        assertThat(CountingSource.selectedQuestions.get()).isOne();
        var large = study.start(new LearningStudyService.Start(UUID.randomUUID(), fixture.start().source(), 5));
        assertThat(large.form().items()).hasSize(5);
        int largeStatements = measure(() -> assertThat(study.respond(answer(large, 0)).progress().reviewedItems()).isOne());
        assertThat(largeStatements).isEqualTo(smallStatements);
        assertThat(CountingSource.selectedQuestions.get()).isOne();
    }

    @Test void finalItemResumeChecksEachCapturedScheduleOnceLikeTheFinalRelease() {
        var fixture = enrolledLearning(6);
        var source = fixture.start().source();
        // Due order is stable, so each later session starts on the still-due questions and is answered up to its last item.
        var one = study.start(new LearningStudyService.Start(UUID.randomUUID(), source, 1));
        int oneCapture = measure(() -> assertThat(study.resume(one.form().sessionId()).progress().nextItemId()).isNotNull());
        var two = study.start(new LearningStudyService.Start(UUID.randomUUID(), source, 2));
        study.respond(answer(two, 0));
        int twoCaptures = measure(() -> assertThat(study.resume(two.form().sessionId()).progress().nextItemId()).isNotNull());
        var three = study.start(new LearningStudyService.Start(UUID.randomUUID(), source, 3));
        study.respond(answer(three, 0));
        study.respond(answer(three, 1));
        int threeCaptures = measure(() -> assertThat(study.resume(three.form().sessionId()).progress().nextItemId()).isNotNull());
        // One capture list plus one bounded schedule read per capture, as the final release visits them.
        assertThat(twoCaptures - oneCapture).isPositive().isEqualTo(threeCaptures - twoCaptures);
    }

    private record EnrolledLearning(LearningStudyService.Start start, List<UUID> questions) { }

    private EnrolledLearning enrolledLearning(int count) {
        var drafts = java.util.stream.IntStream.range(0, count).mapToObj(i -> question(QuestionType.TRUE_FALSE, null)).toArray(UUID[]::new);
        return enrollLearning(drafts);
    }

    private EnrolledLearning enrollLearning(UUID... drafts) {
        var publication = service.publish(command(0, drafts)).publication().revision();
        var revision = service.read(quizId, publication.id()).content();
        var source = new LearningSession.Source(1, quizId, revision.id(), revision.schemaVersion());
        var questions = revision.items().stream().map(i -> i.question().id()).toList();
        loginLearner(username);
        study.enroll(new LearningStudyService.Enroll(UUID.randomUUID(), source, questions));
        return new EnrolledLearning(new LearningStudyService.Start(UUID.randomUUID(), source, drafts.length), questions);
    }

    private MockMvc learningHttp(LearningStudyService application) {
        return org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                new LearningSessionController(application, json)).setControllerAdvice(new LearningSessionErrorHandler(),
                new uk.gegc.quizmaker.shared.api.advice.GlobalExceptionHandler()).build();
    }

    private MockHttpServletRequestBuilder explicitStart(EnrolledLearning fixture, UUID command,
            LearningSessionApi.SelectionMode mode, UUID question) throws Exception {
        var source = fixture.start().source();
        var selection = new LearningSessionApi.Selection(mode, question);
        var request = new LearningSessionApi.StartRequest(command,
                new LearningSessionApi.SourceRef(LearningSessionApi.SourceKind.QUIZ_REVISION, source.quizId(), source.quizRevisionId(),
                        source.revisionSchemaVersion()), new LearningSessionApi.Configuration("fsrs/v1", 1), 1, selection);
        return post("/api/v1/learning/sessions").contentType("application/json").content(json.writeValueAsBytes(request));
    }

    private LearningFormService.View sessionOf(MockMvc mvc, MockHttpServletRequestBuilder request) throws Exception {
        var body = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return study.resume(UUID.fromString(json.readTree(body).path("sessionId").asText()));
    }

    private LearningReview.Command answer(LearningFormService.View form, int position) {
        return new LearningReview.Command(form.form().sessionId(), UUID.randomUUID(), position + 1,
                form.form().items().get(position).sourceItemId(), LearningSchedule.Rating.GOOD,
                json.createObjectNode().put("type", "TRUE_FALSE").put("answer", true));
    }

    private static LearningReview.Command answerWith(LearningReview.Command command, com.fasterxml.jackson.databind.JsonNode response) {
        return new LearningReview.Command(command.sessionId(), command.commandId(), command.expectedVersion(),
                command.sourceItemId(), command.rating(), response);
    }

    private MockHttpServletRequestBuilder learningAnswer(LearningReview.Command command) {
        var request = json.createObjectNode().put("commandId", command.commandId().toString())
                .put("expectedSessionVersion", command.expectedVersion()).put("sourceItemId", command.sourceItemId().toString())
                .put("rating", command.rating().name()).set("response", command.response());
        return post("/api/v1/learning/sessions/" + command.sessionId() + "/responses").contentType("application/json").content(request.toString());
    }

    private long learningCredit() {
        return sql.queryForObject("SELECT credit_units FROM learning_command_budget WHERE learner_id=UUID_TO_BIN(?)",
                Long.class, ownerId.toString());
    }

    @Test void concurrentFirstEnrollmentReplaysOneRealCycleAndReceipt() throws Exception {
        UUID question = question(QuestionType.TRUE_FALSE,null);
        var pub = service.publish(command(0,question)).publication().revision();
        var content = service.read(quizId,pub.id()).content();
        var source = new LearningSession.Source(1,quizId,pub.id(),content.schemaVersion());
        var cmd = new LearningStudyService.Enroll(UUID.randomUUID(),source,List.of(content.items().get(0).question().id()));
        concurrentLearningReplay(() -> study.enroll(cmd));
        for (String table : List.of("learning_enrollment", "learning_enrollment_item", "learning_schedule_cycle",
                "learning_prepared_publication", "learning_schedule_receipt")) assertThat(count(table)).isOne();

        var start = new LearningStudyService.Start(UUID.randomUUID(), source, 1);
        concurrentLearningReplay(() -> study.start(start));
        for (String table : List.of("learning_session", "learning_form", "learning_cycle_session",
                "learning_session_start", "learning_session_create_receipt")) assertThat(count(table)).isOne();
    }

    private <T> void concurrentLearningReplay(Supplier<T> command) throws Exception {
        var outer = new TransactionTemplate(transactions);
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var pool = Executors.newFixedThreadPool(2);
        var gate = new Gate();
        try {
            var holder = pool.submit(() -> {
                loginLearner(username);
                try {
                    return outer.execute(status -> {
                        var result = command.get();
                        gate.entered.countDown();
                        await(gate.release);
                        return result;
                    });
                } finally { SecurityContextHolder.clearContext(); }
            });
            await(gate.entered);
            var peer = pool.submit(() -> {
                loginLearner(username);
                try { return command.get(); } finally { SecurityContextHolder.clearContext(); }
            });
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> admin.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM performance_schema.data_lock_waits w JOIN performance_schema.data_locks l
                    ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID WHERE l.OBJECT_SCHEMA=?)
                    """, Boolean.class, SCHEMA));
            gate.release.countDown();
            assertThat(holder.get(15, TimeUnit.SECONDS)).isEqualTo(peer.get(15, TimeUnit.SECONDS));
        } finally { gate.release.countDown(); pool.shutdownNow(); }
    }

    @Test void firstEnrollmentPublicationReadLockTimeoutCanReplayAfterTheLockIsReleased() throws Exception {
        var publication = service.publish(command(0, question(QuestionType.TRUE_FALSE, null))).publication().revision();
        var revision = service.read(quizId, publication.id()).content();
        grant(ownerId, "QUIZ_READ");
        loginLearner(username);
        var input = new LearningSessionApi.EnrollRequest(UUID.randomUUID(),
                new LearningSessionApi.SourceRef(LearningSessionApi.SourceKind.QUIZ_REVISION, quizId, revision.id(), 1),
                new LearningSessionApi.Configuration("fsrs/v1", 1), List.of(revision.items().get(0).question().id()));
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(new LearningSessionController(study, json))
                .setControllerAdvice(new LearningSessionErrorHandler()).build();
        var request = post("/api/v1/learning/enrollments").contentType("application/json").content(json.writeValueAsBytes(input));
        try (var blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (var lock = blocker.prepareStatement("""
                    SELECT rp.role_id FROM role_permissions rp JOIN permissions p ON p.permission_id=rp.permission_id
                    JOIN user_roles ur ON ur.role_id=rp.role_id
                    WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name='QUIZ_READ' FOR UPDATE OF rp
                    """)) {
                lock.setString(1, ownerId.toString());
                try (var rows = lock.executeQuery()) { assertThat(rows.next()).isTrue(); }
                // The Learning verifier locks QUIZ_UPDATE. The nested publication read also locks QUIZ_READ.
                faults.shortPublicationLockWait = true;
                try (var logs = new LearningTransactionLogs()) {
                    mvc.perform(request).andExpect(status().isConflict())
                            .andExpect(jsonPath("$.type").value(uk.gegc.quizmaker.shared.api.problem.ErrorTypes.DATA_CONFLICT.toString()));
                    logs.assertCleanFailure(JdbcQuizPublicationRepository.class, "actor", ownerId.toString(), input.commandId().toString());
                }
            } finally {
                faults.shortPublicationLockWait = false;
                blocker.rollback();
            }
        }
        for (String table : List.of("learning_command_budget", "learning_prepared_publication", "question_revision_contract_bindings",
                "learning_schedule_cycle", "learning_schedule_receipt", "learning_enrollment", "learning_enrollment_item"))
            assertThat(count(table)).as(table).isZero();
        String enrolled = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).isEqualTo(enrolled);
        assertThat(count("learning_schedule_cycle")).isOne();
        assertThat(count("learning_enrollment")).isOne();
        assertThat(sql.queryForObject("SELECT credit_units FROM learning_command_budget", Long.class)).isEqualTo(19 * 60_000_000L);
    }

    @Test void firstLearningHttpEnrollmentPreparesAllQuestionsAndRestoresTheSavedSession() throws Exception {
        UUID selected = question(QuestionType.MCQ_SINGLE, null);
        UUID other = question(QuestionType.TRUE_FALSE, null);
        var pub = service.publish(command(0, selected, other)).publication().revision();
        var source = service.read(quizId, pub.id()).content();
        var question = source.items().get(0).question();
        loginLearner(username);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                new LearningSessionController(study, json))
                .setControllerAdvice(new LearningSessionErrorHandler()).build();
        var input = json.createObjectNode();
        input.put("commandId", UUID.randomUUID().toString());
        input.putObject("source").put("kind", "QUIZ_REVISION").put("quizId", quizId.toString())
                .put("quizRevisionId", pub.id().toString()).put("revisionSchemaVersion", source.schemaVersion());
        input.putObject("configuration").put("strategy", "fsrs/v1").put("version", 1);
        input.putArray("questionRevisionIds").add(question.id().toString());
        String root = "/api/v1/learning";
        var enrollment = post(root + "/enrollments")
                .contentType("application/json").content(input.toString());
        var enrolled = mvc.perform(enrollment).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(enrolled).at("/items/0/questionRevisionId").asText()).isEqualTo(question.id().toString());
        assertThat(count("question_revision_contract_bindings")).isEqualTo(2);
        assertThat(count("learning_schedule_cycle")).isOne();
        long afterEnrollment = sql.queryForObject("SELECT credit_units FROM learning_command_budget", Long.class);
        input.remove("questionRevisionIds");
        input.put("commandId", UUID.randomUUID().toString()).put("limit", 3);
        var start = post(root + "/sessions")
                .contentType("application/json").content(input.toString());
        var shown = mvc.perform(start).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        var body = json.readTree(shown);
        assertThat(body.at("/items/0/content/kind").asText()).isEqualTo("CHOICES");
        assertThat(body.at("/items/0/content/options").size()).isEqualTo(question.options().size());
        assertThat(shown).doesNotContain("\"correct\"", "\"hint\"", "\"explanation\"", "\"learnerId\"");
        assertThat(body.path("outcome").asText()).isEqualTo("READY");
        var read = get(root + "/sessions/" + body.path("sessionId").asText());
        assertThat(mvc.perform(read).andReturn().getResponse().getContentAsString()).isEqualTo(shown);
        assertThat(mvc.perform(start).andReturn().getResponse().getContentAsString()).isEqualTo(shown);
        input.put("commandId", UUID.randomUUID().toString()).put("limit", 21);
        mvc.perform(post(root + "/sessions").contentType("application/json").content(input.toString()))
                .andExpect(status().isBadRequest());
        assertThat(count("learning_session")).isOne();
        long afterReadAndReplay = sql.queryForObject("SELECT credit_units FROM learning_command_budget", Long.class);
        // Frozen admission clock. One token per accepted command, and none for capture, reads or replay.
        assertThat(afterEnrollment).isEqualTo(19 * 60_000_000L);
        assertThat(afterReadAndReplay).isEqualTo(18 * 60_000_000L);
    }

    private record SavedSession(UUID revisionId, UUID questionId, MockMvc mvc,
                                List<MockHttpServletRequestBuilder> routes, String healthy) { }

    private SavedSession savedLearningSession() throws Exception {
        var publication = service.publish(command(0, question(QuestionType.TRUE_FALSE, null))).publication().revision();
        var revision = service.read(quizId, publication.id()).content();
        var source = new LearningSession.Source(1, quizId, revision.id(), 1);
        var question = revision.items().get(0).question().id();
        loginLearner(username);
        study.enroll(new LearningStudyService.Enroll(UUID.randomUUID(), source, List.of(question)));
        var start = new LearningStudyService.Start(UUID.randomUUID(), source, 1);
        var session = study.start(start).form().sessionId();
        var request = new LearningSessionApi.StartRequest(start.commandId(),
                new LearningSessionApi.SourceRef(LearningSessionApi.SourceKind.QUIZ_REVISION, quizId, revision.id(), 1),
                new LearningSessionApi.Configuration("fsrs/v1", 1), 1, null);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(new LearningSessionController(study, json))
                .setControllerAdvice(new LearningSessionErrorHandler()).build();
        var routes = List.of(get("/api/v1/learning/sessions/" + session),
                post("/api/v1/learning/sessions").contentType("application/json").content(json.writeValueAsBytes(request)));
        String healthy = mvc.perform(routes.get(0)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return new SavedSession(revision.id(), question, mvc, routes, healthy);
    }

    @ParameterizedTest(name = "saved binding corruption, row deleted = {0}")
    @ValueSource(booleans = {false, true})
    void missingOrChangedBindingInSavedFormIsAnIntegrityFailure(boolean deleteBinding) throws Exception {
        var saved = savedLearningSession();
        String question = saved.questionId().toString();
        if (deleteBinding) {
            assertThat(sql.update("DELETE FROM question_revision_contract_bindings WHERE question_revision_id=UUID_TO_BIN(?)",
                    question)).isOne();
        } else {
            assertThat(sql.update("UPDATE question_revision_contract_bindings SET response_contract_version=2 WHERE question_revision_id=UUID_TO_BIN(?)",
                    question)).isOne();
        }
        for (var route : saved.routes()) saved.mvc().perform(route).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500));

        var other = "peer-" + UUID.randomUUID().toString().substring(0, 8);
        user(other, true);
        loginLearner(other);
        for (var route : saved.routes()) saved.mvc().perform(route).andExpect(status().isNotFound());
        loginLearner(username);
        if (deleteBinding) publishedContracts.bind(quizId, saved.revisionId());
        else sql.update("UPDATE question_revision_contract_bindings SET response_contract_version=1 WHERE question_revision_id=UUID_TO_BIN(?)",
                question);
        for (var route : saved.routes()) assertThat(saved.mvc().perform(route).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).isEqualTo(saved.healthy());
        assertThat(count("learning_form")).isOne();
        assertThat(count("learning_cycle_session")).isOne();
    }

    @Test void resumeAndStartReplaySeparateIntegrityStorageAndAccessFailures() throws Exception {
        var saved = savedLearningSession();
        var question = saved.questionId();
        var mvc = saved.mvc();
        var routes = saved.routes();
        var healthy = saved.healthy();
        String hash = sql.queryForObject("SELECT binding_hash FROM question_revision_contract_bindings WHERE question_revision_id=UUID_TO_BIN(?)",
                String.class, question.toString());
        sql.update("UPDATE question_revision_contract_bindings SET binding_hash=REPEAT('0',64) WHERE question_revision_id=UUID_TO_BIN(?)",
                question.toString());
        for (var route : routes) mvc.perform(route).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500));
        sql.update("UPDATE question_revision_contract_bindings SET binding_hash=? WHERE question_revision_id=UUID_TO_BIN(?)",
                hash, question.toString());
        String content = sql.queryForObject("SELECT content FROM question_revisions WHERE id=UUID_TO_BIN(?)",
                String.class, question.toString());
        sql.update("UPDATE question_revisions SET content=JSON_OBJECT() WHERE id=UUID_TO_BIN(?)", question.toString());
        for (var route : routes) mvc.perform(route).andExpect(status().isInternalServerError());
        sql.update("UPDATE question_revisions SET content=? WHERE id=UUID_TO_BIN(?)", content, question.toString());
        CountingSource.failedQuestionReads.set(0);
        CountingSource.failQuestionRead = true;
        try {
            for (var route : routes) mvc.perform(route).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.status").value(503));
        } finally { CountingSource.failQuestionRead = false; }
        assertThat(CountingSource.failedQuestionReads.get()).isEqualTo(routes.size());
        for (var route : routes) assertThat(mvc.perform(route).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).isEqualTo(healthy);
        assertThat(count("learning_session_start")).isOne();
        assertThat(count("learning_cycle_session")).isOne();
        sql.update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", ownerId.toString());
        for (var route : routes) mvc.perform(route).andExpect(status().isNotFound());
    }

    @Test void repeatedQuestionEnrollsOnceAndTheFormReadsItsExactOccurrence() {
        UUID draftQuestion = question(QuestionType.TRUE_FALSE, null);
        // The revision store permits repeated occurrences; the ordinary publisher takes distinct draft IDs.
        var repeated = tx.execute(status -> {
            var publications = beans.getBean(QuizPublicationRepository.class);
            var draft = publications.draft(quizId, true).orElseThrow();
            var question = publications.lockQuestions(quizId).get(0);
            assertThat(question.id()).isEqualTo(draftQuestion);
            var material = content.materialize(draft, List.of(question, question), Map.of(), clock.instant());
            var revision = material.revision();
            // Opposite UUID order makes accidental primary-key ordering observable.
            var first = new QuizRevision.Item(new UUID(0, 2), 0, revision.items().get(0).question());
            var second = new QuizRevision.Item(new UUID(0, 1), 1, first.question());
            var saved = new QuizRevision(revision.id(), quizId, ownerId, 1, revision.title(), revision.description(),
                    revision.createdAt(), List.of(first, second));
            beans.getBean(QuizRevisionRepository.class).insert(saved);
            publications.insert(new Revision(saved.id(), quizId, ownerId, 1, material.hash(), saved.createdAt()), List.of());
            return saved;
        });
        loginLearner(username);
        var source = new LearningSession.Source(1, quizId, repeated.id(), 1);
        var first = repeated.items().get(0);
        var second = repeated.items().get(1);
        var enrollment = new LearningStudyService.Enroll(UUID.randomUUID(), source, List.of(first.question().id()));
        var receipt = study.enroll(enrollment);
        assertThat(receipt.items()).hasSize(1);
        assertThat(study.enroll(enrollment)).isEqualTo(receipt);
        var start = new LearningStudyService.Start(UUID.randomUUID(), source, 2);
        var view = study.start(start);
        assertThat(view.form().items()).extracting(LearningForm.Item::sourceItemId).containsExactly(first.id());
        assertThat(study.start(start)).isEqualTo(view);
        assertThat(study.resume(view.form().sessionId())).isEqualTo(view);
        assertThat(count("learning_schedule_cycle")).isOne();
        assertThat(count("learning_cycle_session")).isOne();

        // A retained form can legitimately reference the other occurrence of the same question.
        var session = sessions.create(new LearningSessionService.Create(1, UUID.randomUUID(), source, FsrsManifest.approved())).session();
        var descriptor = view.form().items().get(0);
        var other = new LearningForm.Item(second.id(), second.question().id(), descriptor.questionSchemaVersion(),
                descriptor.response(), descriptor.optionIds());
        var formService = beans.getBean(LearningFormService.class);
        var saved = formService.materialize(new LearningFormService.Materialize(1, session.id(), List.of(other))).view();
        assertThat(formService.read(session.id())).isEqualTo(saved);
        assertThat(saved.items()).extracting(item -> item.item().sourceItemId()).containsExactly(second.id());
    }

    @Test void damagedUnselectedContractRejectsFirstEnrollmentWithoutPartialWrites() {
        UUID selected = question(QuestionType.TRUE_FALSE, null);
        UUID other = question(QuestionType.TRUE_FALSE, null);
        var pub = service.publish(command(0, selected, other)).publication().revision();
        var source = service.read(quizId, pub.id()).content();
        loginLearner(username);
        // Establish legitimate bindings through the real author operation; damage the unselected evidence explicitly.
        publishedContracts.bind(quizId, pub.id());
        var damaged = source.items().get(1).question().id().toString();
        sql.update("UPDATE question_revision_contract_bindings SET binding_hash=REPEAT('0',64) WHERE question_revision_id=UUID_TO_BIN(?)", damaged);
        var cmd = new LearningStudyService.Enroll(UUID.randomUUID(),
                new LearningSession.Source(1,quizId,pub.id(),source.schemaVersion()), List.of(source.items().get(0).question().id()));
        deniedLearning(() -> study.enroll(cmd), LearningSessionException.Reason.CORRUPT);
        for (String table : List.of("learning_prepared_publication","learning_enrollment","learning_schedule_slot",
                "learning_schedule_cycle","learning_command_budget")) assertThat(count(table)).isZero();
        assertThat(count("question_revision_contract_bindings")).isEqualTo(2);
    }

    @Test void learningFormKeepsRevisionAAfterRealAuthorEditAndPublicationB() {
        UUID question = question(QuestionType.TRUE_FALSE, null);
        var a = service.publish(command(0, question));
        var published = service.read(quizId, a.publication().revision().id()).content();
        var sourceItem = published.items().get(0);
        // Exact response binding is a fixture: #647 does not prove the separate registry writer.
        sql.update("INSERT INTO question_revision_contract_bindings VALUES(UUID_TO_BIN(?),'question.true-false.response',1,'question.true-false.binary',1,?)",
                sourceItem.question().id().toString(), new uk.gegc.quizmaker.features.question.domain.model.contract.QuestionContractBinding(
                    sourceItem.question().id(), new ContractVersion("question.true-false.response", 1), new ContractVersion("question.true-false.binary", 1)).fingerprint());
        var named = new NamedParameterJdbcTemplate(sql);
        loginLearner(username);
        var session = sessions.create(new LearningSessionService.Create(1, UUID.randomUUID(),
                new LearningSession.Source(1, quizId, published.id(), published.schemaVersion()), FsrsManifest.approved())).session();
        var selected = new LearningForm.Item(sourceItem.id(), sourceItem.question().id(), 1,
                new ContractVersion("question.true-false.response", 1), List.of());
        // Participant-safe source contract fixture, reading only the requested retained revision.
        LearningFormContent safeContent = (saved, items) -> {
            var exact = service.read(quizId, saved.source().quizRevisionId()).content().items().get(0);
            return List.of(new LearningFormContent.PresentedItem(selected, exact.question().questionText(), new ParticipantContent.TrueFalse()));
        };
        LearningFormService learning = new LearningFormServiceImpl(sessions, new JdbcLearningFormRepository(named),
                List.of(safeContent), clock, metrics, transactions);
        var command = new LearningFormService.Materialize(1, session.id(), List.of(selected));
        var first = learning.materialize(command);
        edit(question, "New published question");
        var b = service.publish(command(1, question));
        assertThat(b.publication().revision().id()).isNotEqualTo(published.id());
        assertThat(service.current(quizId)).contains(b.publication());
        assertThat(learning.read(session.id())).isEqualTo(first.view());
        assertThat(learning.materialize(command).replayed()).isTrue();
        assertThat(learning.read(session.id()).items().get(0).questionText()).isEqualTo(sourceItem.question().questionText());
        assertThat(sessions.read(session.id())).isEqualTo(session);
        assertThat(count("attempts")).isZero();
    }

    @Test void learningAuthorAccessRequiresExactPublicationAndCurrentOwnershipAndPermission() {
        var publication = service.publish(command(0, question(QuestionType.TRUE_FALSE, null))).publication().revision();
        var source = new LearningSession.Source(1, quizId, publication.id(), 1);
        var command = new LearningSessionService.Create(1, UUID.randomUUID(), source, FsrsManifest.approved());
        loginLearner(username);
        assertThat(dueSelection.select(new LearningDueSelectionService.Select(1, source, 5, null)).outcome())
                .isEqualTo(LearningDueSelection.Outcome.EMPTY);
        var first = sessions.create(command);
        assertThat(first.replayed()).isFalse();
        assertThat(sessions.create(command).session()).isEqualTo(first.session());
        assertThat(sessions.read(first.session().id())).isEqualTo(first.session());
        var unpublished = UUID.randomUUID();
        sql.update("""
                INSERT INTO quiz_revisions(id,quiz_id,owner_id,schema_version,title,created_at)
                SELECT UUID_TO_BIN(?),quiz_id,owner_id,schema_version,title,created_at FROM quiz_revisions WHERE id=UUID_TO_BIN(?)
                """, unpublished.toString(), publication.id().toString());
        for (var unavailable : List.of(new LearningSession.Source(1, quizId, unpublished, 1),
                new LearningSession.Source(1, quizId, publication.id(), 2),
                new LearningSession.Source(1, UUID.randomUUID(), publication.id(), 1))) {
            deniedLearning(() -> sessions.create(new LearningSessionService.Create(1, UUID.randomUUID(), unavailable,
                    FsrsManifest.approved())), LearningSessionException.Reason.SOURCE_UNAVAILABLE);
        }

        String other = "learner-" + UUID.randomUUID().toString().substring(0, 12);
        UUID foreign = user(other, true);
        grant(foreign, "QUIZ_MODERATE");
        sql.update("UPDATE quizzes SET visibility='PUBLIC',status='PUBLISHED' WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString());
        loginLearner(other);
        deniedLearning(() -> sessions.read(first.session().id()), LearningSessionException.Reason.UNAVAILABLE);
        deniedLearning(() -> sessions.read(UUID.randomUUID()), LearningSessionException.Reason.UNAVAILABLE);
        deniedLearning(() -> sessions.create(command), LearningSessionException.Reason.SOURCE_UNAVAILABLE);

        // Transferring current ownership does not transfer the old author's immutable publication to the new owner.
        sql.update("UPDATE quizzes SET creator_id=UUID_TO_BIN(?) WHERE quiz_id=UUID_TO_BIN(?)", foreign.toString(), quizId.toString());
        deniedLearning(() -> sessions.create(command), LearningSessionException.Reason.SOURCE_UNAVAILABLE);
        loginLearner(username);
        deniedLearning(() -> sessions.create(command), LearningSessionException.Reason.SOURCE_UNAVAILABLE);
        sql.update("UPDATE quizzes SET creator_id=UUID_TO_BIN(?) WHERE quiz_id=UUID_TO_BIN(?)", ownerId.toString(), quizId.toString());
        assertThat(sessions.create(command).replayed()).isTrue();
        sql.update("UPDATE quizzes SET is_deleted=TRUE WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString());
        deniedLearning(() -> sessions.create(command), LearningSessionException.Reason.SOURCE_UNAVAILABLE);
        sql.update("UPDATE quizzes SET is_deleted=FALSE WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString());
        sql.update("UPDATE users SET is_active=FALSE WHERE user_id=UUID_TO_BIN(?)", ownerId.toString());
        deniedLearning(() -> sessions.read(first.session().id()), LearningSessionException.Reason.UNAVAILABLE);
        sql.update("UPDATE users SET is_active=TRUE WHERE user_id=UUID_TO_BIN(?)", ownerId.toString());
        assertThat(sessions.read(first.session().id())).isEqualTo(first.session());
        SecurityContextHolder.clearContext();
        deniedLearning(() -> sessions.create(command), LearningSessionException.Reason.UNAUTHENTICATED);
        var guest = new org.springframework.security.authentication.AnonymousAuthenticationToken("test", "anonymousUser",
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ANONYMOUS")));
        SecurityContextHolder.getContext().setAuthentication(guest);
        deniedLearning(() -> sessions.create(command), LearningSessionException.Reason.UNAUTHENTICATED);
        loginLearner(username);
        sql.update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", ownerId.toString());
        deniedLearning(() -> sessions.read(first.session().id()), LearningSessionException.Reason.SOURCE_UNAVAILABLE);
        deniedLearning(() -> sessions.create(command), LearningSessionException.Reason.SOURCE_UNAVAILABLE);
        assertThat(count("learning_session")).isOne();
        assertThat(count("learning_session_create_receipt")).isOne();
        assertThat(count("learning_command_budget")).isOne();
    }

    private static void deniedLearning(Runnable action, LearningSessionException.Reason expected) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(LearningSessionException.class,
                failure -> assertThat(failure.reason()).isEqualTo(expected));
    }

    @Test void revocationWaitsForAdmittedSessionAndAnotherAuthorCanCommit() throws Exception {
        var first = publishForLearning(username, quizId, 1);
        String peer = "peer-" + UUID.randomUUID().toString().substring(0, 12);
        var second = publishForLearning(peer, anotherQuiz(user(peer, true)), 1);
        var gate = new Gate();
        var pool = Executors.newFixedThreadPool(3);
        try {
            var holder = pool.submit(() -> {
                loginLearner(username);
                var outer = new TransactionTemplate(transactions);
                outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
                try { return outer.execute(status -> {
                    var result = sessions.create(first);
                    gate.entered.countDown();
                    await(gate.release);
                    return result;
                }); } finally { SecurityContextHolder.clearContext(); }
            });
            await(gate.entered);
            var revoke = pool.submit(() -> sql.update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", ownerId.toString()));
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> admin.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    WHERE l.OBJECT_SCHEMA=? AND l.OBJECT_NAME='user_roles')
                    """, Boolean.class, SCHEMA));
            var peerResult = pool.submit(() -> {
                loginLearner(peer);
                try { return sessions.create(second); }
                finally { SecurityContextHolder.clearContext(); }
            }).get(10, TimeUnit.SECONDS);
            assertThat(peerResult.replayed()).isFalse();
            assertThat(gate.release.getCount()).isOne();
            gate.release.countDown();
            var winner = holder.get(10, TimeUnit.SECONDS);
            assertThat(winner.replayed()).isFalse();
            assertThat(revoke.get(10, TimeUnit.SECONDS)).isPositive();
            loginLearner(username);
            deniedLearning(() -> sessions.create(first), LearningSessionException.Reason.SOURCE_UNAVAILABLE);
            deniedLearning(() -> sessions.read(winner.session().id()), LearningSessionException.Reason.SOURCE_UNAVAILABLE);
            assertThat(count("learning_session_create_receipt")).isEqualTo(2);
        } finally { gate.release.countDown(); pool.shutdownNow(); }
    }

    @Test void learningSessionSqlIsBoundedAcrossAuthorsRevisionsAndPermissionFanout() {
        int[] small = measureLearningSource(username, quizId, 1);
        String second = "study-" + UUID.randomUUID().toString().substring(0, 12);
        UUID secondOwner = user(second, true);
        for (int i = 0; i < 5; i++) grant(secondOwner, "QUIZ_UPDATE");
        int[] large = measureLearningSource(second, anotherQuiz(secondOwner), 12);
        assertThat(sql.queryForList("SELECT credit_units FROM learning_command_budget", Long.class))
                .containsExactly(19 * 60_000_000L, 19 * 60_000_000L);
        assertThat(large).containsExactly(small);
        assertThat(small[0]).isBetween(1, 18);
        assertThat(small[1]).isBetween(1, 10);
        assertThat(small[2]).isBetween(1, 12);
        System.out.printf("Learning author SQL (create/read/replay): one item %s; twelve items %s%n",
                Arrays.toString(small), Arrays.toString(large));
    }

    private int[] measureLearningSource(String actor, UUID quiz, int size) {
        var command = publishForLearning(actor, quiz, size);
        loginLearner(actor);
        var created = new AtomicReference<LearningSession>();
        int create = measure(() -> created.set(sessions.create(command).session()));
        int read = measure(() -> assertThat(sessions.read(created.get().id())).isEqualTo(created.get()));
        int replay = measure(() -> assertThat(sessions.create(command)).isEqualTo(new LearningSessionService.Result(created.get(), true)));
        return new int[]{create, read, replay};
    }

    private LearningSessionService.Create publishForLearning(String actor, UUID quiz, int size) {
        authenticate(actor);
        List<UUID> questions = new ArrayList<>();
        for (int i = 0; i < size; i++) questions.add(questionFor(actor, quiz, QuestionType.TRUE_FALSE, null));
        var published = service.publish(new Command(1, quiz, UUID.randomUUID(), 0, questions)).publication().revision();
        return new LearningSessionService.Create(1, UUID.randomUUID(),
                new LearningSession.Source(1, quiz, published.id(), 1), FsrsManifest.approved());
    }

    private static void loginLearner(String name) {
        var principal = org.springframework.security.core.userdetails.User.withUsername(name)
                .password("unused").authorities("ROLE_USER").build();
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                principal, null, principal.getAuthorities()));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void concurrentIdenticalPublicationsCommitOneRevision(boolean sameCommand) throws Exception {
        UUID q = question(QuestionType.MCQ_SINGLE, null); var first = command(0, q);
        var outcomes = race(first, sameCommand ? first : command(0, q));
        assertThat(outcomes).allSatisfy(o -> assertThat(o).isInstanceOf(Result.class));
        assertThat(((Result) outcomes.get(0)).publication()).isEqualTo(((Result) outcomes.get(1)).publication());
        assertThat(count("quiz_revisions")).isEqualTo(1); assertThat(count("quiz_publication_heads")).isEqualTo(1);
        assertThat(count("quiz_publication_receipts")).isEqualTo(sameCommand ? 1 : 2);
    }

    @Test void competingDifferentAuthorOrdersHaveOneSuccessfulWinnerAndOneTypedConflict() throws Exception {
        UUID a = question(QuestionType.TRUE_FALSE, null), b = question(QuestionType.MCQ_SINGLE, null);
        var outcomes = race(command(0, a, b), command(0, b, a));
        assertThat(outcomes.stream().filter(Result.class::isInstance)).hasSize(1);
        assertThat(outcomes.stream().filter(PublicationException.class::isInstance)).singleElement()
                .satisfies(e -> assertThat(((PublicationException) e).reason()).isEqualTo(STALE_PUBLICATION));
        var winner = (Result) outcomes.stream().filter(Result.class::isInstance).findFirst().orElseThrow();
        assertThat(service.current(quizId)).contains(winner.publication());
        assertThat(service.read(quizId, winner.publication().revision().id()).content().items()).hasSize(2);
        assertThat(count("quiz_revisions")).isEqualTo(1); assertThat(count("quiz_publication_receipts")).isEqualTo(1);
    }

    @Test void changedCommandIdentityConflictsWithoutChangingTheOriginalReceipt() {
        UUID a = question(QuestionType.TRUE_FALSE, null), b = question(QuestionType.TRUE_FALSE, null);
        var command = command(0, a, b); var first = service.publish(command);
        assertReason(() -> service.publish(new Command(1, quizId, command.commandId(), 0, List.of(b, a))), COMMAND_CONFLICT);
        assertReason(() -> service.publish(new Command(1, quizId, command.commandId(), 1, List.of(a, b))), COMMAND_CONFLICT);
        assertThat(service.publish(command).publication()).isEqualTo(first.publication());
        assertThat(count("quiz_publication_receipts")).isEqualTo(1);
    }

    @ParameterizedTest @ValueSource(strings = {"insert", "pointTo", "record"})
    void reachedPublicationWritesRollbackTogetherAndRetryAfterRestartReusesRetainedObject(String checkpoint) {
        UUID image = image(username); UUID q = question(QuestionType.TRUE_FALSE, image);
        String retainedKey = sql.queryForObject("SELECT object_key FROM saved_image_versions", String.class);
        var command = command(0, q); faults.fail = checkpoint;
        assertReason(() -> service.publish(command), PERSISTENCE_UNAVAILABLE);
        assertThat(faults.reached).isTrue();
        for (String table : List.of("quiz_revisions", "question_revisions", "quiz_publications", "quiz_revision_images",
                "quiz_publication_heads", "quiz_publication_receipts")) assertThat(count(table)).as(table).isZero();
        assertThat(count("saved_image_bindings")).isEqualTo(1); assertThat(storage.objects.get(retainedKey)).isEqualTo("A");
        faults.fail = null;
        var result = restarted().publish(command);
        assertThat(service.current(quizId)).contains(result.publication());
        assertThat(service.read(quizId, result.publication().revision().id()).images()).hasSize(1);
        assertThat(storage.copies.get()).isEqualTo(1); assertThat(count("quiz_publication_receipts")).isEqualTo(1);
    }

    @Test void lostCommitAcknowledgementHasAnUnknownOutcomeAndDurableReplay() {
        UUID q = question(QuestionType.TRUE_FALSE, null); var command = command(0, q);
        faults.loseAcknowledgement = true;
        assertReason(() -> service.publish(command), UNKNOWN_OUTCOME);
        assertThat(faults.reached).isTrue(); assertThat(count("quiz_publication_receipts")).isEqualTo(1);
        faults.loseAcknowledgement = false;
        var replay = restarted().publish(command);
        assertThat(replay.replayed()).isTrue(); assertThat(service.current(quizId)).contains(replay.publication());
        assertThat(count("quiz_revisions")).isEqualTo(1);
    }

    @Test void failedReplacementRestoresThePreviousPointerAndItsCompleteContent() {
        UUID q = question(QuestionType.TRUE_FALSE, image(username));
        var original = service.publish(command(0, q));
        var originalContent = service.read(quizId, original.publication().revision().id());
        edit(q, "Edited draft awaiting publication");
        var replacement = command(1, q); faults.fail = "pointTo";
        assertReason(() -> service.publish(replacement), PERSISTENCE_UNAVAILABLE);
        assertThat(faults.reached).isTrue();
        assertThat(restarted().current(quizId)).contains(original.publication());
        assertThat(restarted().read(quizId, original.publication().revision().id())).isEqualTo(originalContent);
        assertThat(count("quiz_revisions")).isEqualTo(1);
        assertThat(count("quiz_publication_receipts")).isEqualTo(1);
        faults.fail = null;
        var committed = restarted().publish(replacement);
        assertThat(committed.publication().version()).isEqualTo(2);
        assertThat(service.current(quizId)).contains(committed.publication());
        assertThat(count("quiz_revisions")).isEqualTo(2);
    }

    @Test void removedImagePublishesItsExactBoundGenerationAndOldFormSurvivesLaterEditing() {
        UUID image = image(username); UUID q = question(QuestionType.TRUE_FALSE, image);
        var first = service.publish(command(0, q)); var original = service.read(quizId, first.publication().revision().id());
        var form = form(original); forms.createOrReplay(ownerId, form);
        library.delete(image, username);
        storage.sources.put("source/" + image, "B");
        edit(q, "Later question with retained A");
        int calls = storage.calls.get(); var second = service.publish(command(1, q));
        assertThat(storage.calls.get()).isEqualTo(calls); // The publication transaction performs no storage I/O.
        var oldImage = original.images().get(0);
        assertThat(service.read(quizId, second.publication().revision().id()).images().get(0).versionId()).isEqualTo(oldImage.versionId());
        assertThat(storage.objects.get(oldImage.objectKey())).isEqualTo("A");
        assertThat(service.read(quizId, original.revision().id())).isEqualTo(original);
        assertThat(forms.findByIds(ownerId, List.of(form.id()))).containsExactly(form);
        assertThat(library.search(null, null, 0, 10, null, null, username).getContent()).isEmpty();
        assertThatThrownBy(() -> question(QuestionType.TRUE_FALSE, image)).isInstanceOf(RuntimeException.class);
        assertThat(questions.count()).isEqualTo(1);
    }

    @Test void removalAndPublicationBothSucceedWithoutADanglingBinding() throws Exception {
        UUID image = image(username); UUID q = question(QuestionType.TRUE_FALSE, image);
        faults.holdPublication = new Gate(); var pool = Executors.newFixedThreadPool(2);
        try {
            var publication = pool.submit(() -> asOwner(() -> service.publish(command(0, q))));
            await(faults.holdPublication.entered);
            var removal = pool.submit(() -> asOwner(() -> { library.delete(image, username); return true; }));
            assertThat(removal.get(15, TimeUnit.SECONDS)).isTrue();
            faults.holdPublication.release.countDown();
            var published = publication.get(15, TimeUnit.SECONDS);
            var stored = service.read(quizId, published.publication().revision().id());
            assertThat(stored.images()).hasSize(1);
            assertThat(storage.objects.get(stored.images().get(0).objectKey())).isEqualTo("A");
            assertThat(assets.findById(image).orElseThrow().isLibraryRemoved()).isTrue();
        } finally {
            faults.holdPublication.release.countDown(); pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void missingOrForeignImageAuthorityAndExternalUrlsCannotCreatePublicationEvidence() {
        UUID q = question(QuestionType.TRUE_FALSE, null);
        var control = service.publish(command(0, q));
        UUID image = image("another-owner");
        // A legacy source may contain an unbound foreign asset. An asset ID is not a retained-use grant.
        tx.executeWithoutResult(s -> sql.update("UPDATE questions SET attachment_asset_id=UUID_TO_BIN(?) WHERE id=UUID_TO_BIN(?)", image.toString(), q.toString()));
        assertReason(() -> service.publish(command(1, q)), IMAGE_UNAVAILABLE);
        tx.executeWithoutResult(s -> sql.update("UPDATE questions SET attachment_asset_id=NULL,attachment_url='https://example.invalid/image.png' WHERE id=UUID_TO_BIN(?)", q.toString()));
        assertReason(() -> service.publish(command(1, q)), IMAGE_UNAVAILABLE);
        assertThat(storage.calls.get()).isZero(); assertThat(service.current(quizId)).contains(control.publication());
        assertThat(count("quiz_revisions")).isEqualTo(1); assertThat(count("quiz_revision_images")).isZero();
    }

    @Test void authenticationCurrentPermissionsOwnershipAndPublicModerationAreIndependent() {
        UUID q = question(QuestionType.TRUE_FALSE, null); var command = command(0, q);
        var control = service.publish(command);
        SecurityContextHolder.clearContext(); assertReason(() -> service.publish(command), UNAUTHENTICATED);
        user("pub-stranger", true); authenticate("pub-stranger");
        assertReason(() -> service.publish(command), UNAVAILABLE);
        assertReason(() -> service.history(quizId, 0, 10), UNAVAILABLE);
        assertReason(() -> service.read(quizId, control.publication().revision().id()), UNAVAILABLE);
        authenticate(username);
        tx.executeWithoutResult(s -> sql.update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", ownerId.toString()));
        assertReason(() -> service.publish(command), UNAVAILABLE);
        grant(ownerId, "QUIZ_UPDATE");
        assertThat(service.publish(command).replayed()).isTrue();
        tx.executeWithoutResult(s -> sql.update("UPDATE quizzes SET visibility='PUBLIC' WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString()));
        assertReason(() -> service.publish(command), UNAVAILABLE);
        grant(ownerId, "QUIZ_MODERATE"); assertThat(service.publish(command).replayed()).isTrue();
        tx.executeWithoutResult(s -> sql.update("UPDATE users SET is_active=FALSE WHERE user_id=UUID_TO_BIN(?)", ownerId.toString()));
        assertReason(() -> service.publish(command), UNAVAILABLE);
        assertThat(count("quiz_publication_receipts")).isEqualTo(1);
    }

    @Test void staleOsivAuthorityCannotPublishOrReadAfterPermissionRevocation() {
        UUID q = question(QuestionType.TRUE_FALSE, null); var command = command(0, q); service.publish(command);
        var em = entityManagers.createEntityManager();
        TransactionSynchronizationManager.bindResource(entityManagers, new org.springframework.orm.jpa.EntityManagerHolder(em));
        try {
            tx.executeWithoutResult(s -> users.findByIdWithRolesAndPermissions(ownerId).orElseThrow().getRoles().size());
            sql.update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", ownerId.toString());
            assertReason(() -> service.publish(command), UNAVAILABLE);
            assertReason(() -> service.current(quizId), UNAVAILABLE);
        } finally { TransactionSynchronizationManager.unbindResource(entityManagers); em.close(); }
    }

    @Test void exactMembershipValidationAndCallerTransactionsCannotLeavePartialWrites() {
        UUID a = question(QuestionType.TRUE_FALSE, null), b = question(QuestionType.TRUE_FALSE, null);
        assertReason(() -> service.publish(command(0, a)), INVALID_CONTENT);
        assertReason(() -> service.publish(command(0, a, UUID.randomUUID())), INVALID_CONTENT);
        assertReason(() -> tx.execute(s -> service.publish(command(0, a, b))), TRANSACTION_NOT_ALLOWED);
        assertThat(count("quiz_revisions")).isZero();
        var good = service.publish(command(0, a, b));
        assertReason(() -> service.publish(command(99, a, b)), STALE_PUBLICATION);
        assertThat(service.current(quizId)).contains(good.publication());
    }

    @ParameterizedTest @EnumSource(QuestionType.class)
    void allExistingAuthoringFamiliesAreSnapshottedWithoutActivatingTheirTargetScoring(QuestionType type) {
        UUID image = type == QuestionType.HOTSPOT ? image(username) : null;
        UUID q = question(type, image);
        var result = service.publish(command(0, q));
        var stored = service.read(quizId, result.publication().revision().id()).content().items().get(0).question();
        assertThat(stored.type()).isEqualTo(type);
        assertThat(stored.questionId()).isEqualTo(q);
        assertThat(stored.content()).contains(type == QuestionType.HOTSPOT ? "retained-images/" : "{");
        assertThat(count("question_revision_contract_bindings")).isZero();
        assertThat(stored.options().stream().map(o -> o.id()).distinct().count()).isEqualTo(stored.options().size());
    }

    @Test void migrationConstraintsRejectInvalidHeadVersionAndCrossQuizPointers() {
        UUID q = question(QuestionType.TRUE_FALSE, null); var result = service.publish(command(0, q));
        assertThatThrownBy(() -> sql.update("UPDATE quiz_publication_heads SET publication_version=0"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class)
                .hasRootCauseInstanceOf(SQLException.class)
                .hasStackTraceContaining("ck_publication_head_version");
        assertThatThrownBy(() -> sql.update("INSERT INTO quiz_publication_heads VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),1)",
                UUID.randomUUID().toString(), result.publication().revision().id().toString()))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(service.current(quizId)).contains(result.publication());
    }

    @Test void multiParentPublicationAndSerializedHistoryUseBoundedSql() throws Exception {
        List<UUID> order = new ArrayList<>();
        for (int i = 0; i < 5; i++) order.add(question(QuestionType.MCQ_SINGLE, image(username)));
        int fiveWrites = measure(() -> service.publish(command(0, order.toArray(UUID[]::new))));
        var first = service.current(quizId).orElseThrow();
        int fiveReads = measure(() -> serialize(service.read(quizId, first.revision().id())));
        for (int i = 0; i < 5; i++) order.add(question(QuestionType.MCQ_SINGLE, image(username)));
        int tenWrites = measure(() -> service.publish(command(1, order.toArray(UUID[]::new))));
        var next = service.current(quizId).orElseThrow();
        int tenReads = measure(() -> serialize(service.read(quizId, next.revision().id())));
        assertThat(tenWrites).as("Batched question, option and image writes/reads").isEqualTo(fiveWrites);
        assertThat(tenReads).as("Complete content and media serialization").isEqualTo(fiveReads);
        assertThat(tenReads).isLessThan(15);
        int oneHistory = measure(() -> serialize(service.history(quizId, 0, 1).getContent()));
        int fullHistory = measure(() -> serialize(service.history(quizId, 0, 100).getContent()));
        assertThat(fullHistory).isEqualTo(oneHistory).isLessThan(8);
        assertThat(service.read(quizId, next.revision().id()).images()).hasSize(10);
        System.out.printf("Publication SQL: writes 5=%d 10=%d; complete reads 5=%d 10=%d; history 1=%d all=%d%n",
                fiveWrites, tenWrites, fiveReads, tenReads, oneHistory, fullHistory);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void foreignSavedQuestionCannotBeLinkedOrPublishedEvenAfterLibraryRemoval(boolean removed) {
        UUID image = image(username), q = question(QuestionType.TRUE_FALSE, image);
        var original = service.publish(command(0, q));
        var originalContent = service.read(quizId, original.publication().revision().id());
        if (removed) library.delete(image, username);
        String borrower = "pub-borrower";
        UUID destination = anotherQuiz(user(borrower, true));
        authenticate(borrower);
        assertThatThrownBy(() -> authoring.getQuestion(q, SecurityContextHolder.getContext().getAuthentication()))
                .isInstanceOf(uk.gegc.quizmaker.shared.exception.ForbiddenException.class);
        assertThatThrownBy(() -> library.getByIdForValidation(image, borrower)).isInstanceOf(RuntimeException.class);
        int providerCalls = storage.calls.get();
        assertThatThrownBy(() -> relations.addQuestionToQuiz(borrower, destination, q))
                .isInstanceOf(uk.gegc.quizmaker.shared.exception.ForbiddenException.class)
                .hasMessage("Question is unavailable for reuse");
        assertThat(memberCount(destination)).isZero();

        // Exercise the same borrower's legitimate publication before the forbidden replacement.
        UUID own = questionFor(borrower, destination, QuestionType.TRUE_FALSE, null);
        var valid = service.publish(new Command(1, destination, UUID.randomUUID(), 0, List.of(own)));
        // A pre-fix database can already contain this unauthorized association. It must not grant publication.
        sql.update("INSERT INTO quiz_questions(quiz_id,question_id) VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?))", destination.toString(), q.toString());
        assertReason(() -> service.publish(new Command(1, destination, UUID.randomUUID(), 1, List.of(own, q))), UNAVAILABLE);
        assertThat(service.current(destination)).contains(valid.publication());
        assertThat(count("quiz_publications")).isEqualTo(2);
        assertThat(count("quiz_publication_receipts")).isEqualTo(2);
        assertThat(count("saved_image_bindings")).isEqualTo(1);
        assertThat(storage.calls.get()).isEqualTo(providerCalls);
        // Hiding the original quiz cannot turn ambiguous foreign source authority into ownership.
        sql.update("UPDATE quizzes SET is_deleted=TRUE WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString());
        assertReason(() -> service.publish(new Command(1, destination, UUID.randomUUID(), 1, List.of(own, q))), UNAVAILABLE);
        sql.update("UPDATE quizzes SET is_deleted=FALSE WHERE quiz_id=UUID_TO_BIN(?)", quizId.toString());
        authenticate(username);
        assertThat(service.read(quizId, original.publication().revision().id())).isEqualTo(originalContent);
    }

    @ParameterizedTest @ValueSource(strings = {"QUIZ_MODERATE", "QUESTION_ADMIN"})
    void ownRetainedQuestionCanBeReusedAfterRemovalAndAuthorizedAdministratorCanReuseItsSource(String permission) {
        UUID image = image(username), q = question(QuestionType.TRUE_FALSE, image);
        library.delete(image, username);
        UUID destination = anotherQuiz(ownerId);
        relations.addQuestionToQuiz(username, destination, q);
        var own = service.publish(new Command(1, destination, UUID.randomUUID(), 0, List.of(q)));
        var saved = service.read(destination, own.publication().revision().id());
        assertThat(saved.images()).singleElement().satisfies(i -> assertThat(storage.objects.get(i.objectKey())).isEqualTo("A"));
        UUID moderator = user("pub-moderator", true); grant(moderator, permission);
        UUID moderated = anotherQuiz(moderator); authenticate("pub-moderator");
        if (permission.equals("QUESTION_ADMIN")) {
            assertThatThrownBy(() -> relations.addQuestionToQuiz("pub-moderator", quizId, q))
                    .isInstanceOf(uk.gegc.quizmaker.shared.exception.ForbiddenException.class);
            assertReason(() -> service.publish(command(0, q)), UNAVAILABLE);
        }
        relations.addQuestionToQuiz("pub-moderator", moderated, q);
        var result = service.publish(new Command(1, moderated, UUID.randomUUID(), 0, List.of(q)));
        assertThat(service.read(moderated, result.publication().revision().id()).images()).singleElement()
                .satisfies(i -> assertThat(i.versionId()).isEqualTo(saved.images().get(0).versionId()));
        assertThat(count("saved_image_bindings")).isEqualTo(1);
        assertThat(storage.copies.get()).isEqualTo(1);
    }

    @Test void concurrentImageEditPublishesConsistentContentWithRepeatableReadConnectionDefault() throws Exception {
        try (var connection = dataSource.getConnection()) {
            assertThat(connection.getTransactionIsolation()).isEqualTo(Connection.TRANSACTION_REPEATABLE_READ);
        }
        UUID image = image(username); images.prepare(Set.of(image), username);
        UUID q = question(QuestionType.TRUE_FALSE, null);
        Gate gate = new Gate(); faults.beforeQuestions = gate;
        var pool = Executors.newSingleThreadExecutor();
        try {
            var pending = pool.submit(() -> asOwner(() -> service.publish(command(0, q))));
            await(gate.entered); // The publication has read its receipt, but has not locked questions yet.
            var update = new UpdateQuestionRequest(); update.setQuestionText("Question with a newly saved image");
            update.setType(QuestionType.TRUE_FALSE); update.setDifficulty(Difficulty.EASY);
            update.setContent(QuestionContracts.example(QuestionType.TRUE_FALSE, QuestionContracts.View.AUTHOR));
            update.setAttachmentAssetId(image);
            authoring.updateQuestion(username, q, update);
            assertThat(count("saved_image_bindings")).isEqualTo(1);
            gate.release.countDown();
            var result = pending.get(15, TimeUnit.SECONDS);
            var published = service.read(quizId, result.publication().revision().id());
            assertThat(published.images()).singleElement().satisfies(i -> assertThat(i.assetId()).isEqualTo(image));
            assertThat(published.content().items().get(0).question().questionText()).isEqualTo("Question with a newly saved image");
            assertThat(service.current(quizId)).contains(result.publication());
            try (var connection = dataSource.getConnection()) {
                assertThat(connection.getTransactionIsolation()).isEqualTo(Connection.TRANSACTION_REPEATABLE_READ);
            }
        } finally {
            gate.release.countDown(); faults.beforeQuestions = null;
            pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void sourcePermissionCheckIsCurrentAndDoesNotLoadOnePermissionCollectionPerRole() {
        UUID first = question(QuestionType.TRUE_FALSE, null), second = question(QuestionType.TRUE_FALSE, null);
        String administrator = "pub-question-admin"; UUID actor = user(administrator, true);
        grant(actor, "QUESTION_ADMIN");
        for (int i = 0; i < 3; i++) grant(actor, "QUIZ_READ");
        UUID destination = anotherQuiz(actor); authenticate(administrator);
        int fiveRoles = measure(() -> relations.addQuestionToQuiz(administrator, destination, first));
        for (int i = 0; i < 5; i++) grant(actor, "QUIZ_READ");
        int tenRoles = measure(() -> relations.addQuestionToQuiz(administrator, destination, second));
        assertThat(tenRoles).as("Permission loading with five versus ten roles").isEqualTo(fiveRoles);
        assertThat(memberCount(destination)).isEqualTo(2);
        System.out.printf("Question reuse SQL: roles 5=%d 10=%d%n", fiveRoles, tenRoles);

        UUID forbidden = anotherQuiz(actor);
        var em = entityManagers.createEntityManager();
        TransactionSynchronizationManager.bindResource(entityManagers, new org.springframework.orm.jpa.EntityManagerHolder(em));
        try {
            tx.executeWithoutResult(s -> users.findByIdWithRolesAndPermissions(actor).orElseThrow().getRoles().forEach(r -> r.getPermissions().size()));
            sql.update("""
                    DELETE rp FROM role_permissions rp JOIN user_roles ur ON ur.role_id=rp.role_id
                    JOIN permissions p ON p.permission_id=rp.permission_id
                    WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name='QUESTION_ADMIN'
                    """, actor.toString());
            assertThatThrownBy(() -> relations.addQuestionToQuiz(administrator, forbidden, first))
                    .isInstanceOf(uk.gegc.quizmaker.shared.exception.ForbiddenException.class)
                    .hasMessage("Question is unavailable for reuse");
            assertThat(memberCount(forbidden)).isZero();
        } finally { TransactionSynchronizationManager.unbindResource(entityManagers); em.close(); }
    }

    private UUID anotherQuiz(UUID creator) {
        return tx.execute(status -> {
            var quiz = new Quiz(); quiz.setCreator(users.findById(creator).orElseThrow());
            quiz.setCategory(categories.findAll().get(0)); quiz.setTitle("Another private quiz " + UUID.randomUUID());
            quiz.setDescription("Synthetic destination"); quiz.setDifficulty(Difficulty.EASY);
            quiz.setStatus(QuizStatus.DRAFT); quiz.setVisibility(Visibility.PRIVATE); quiz.setEstimatedTime(5);
            quiz.setIsTimerEnabled(false); quiz.setIsRepetitionEnabled(false);
            return quizzes.saveAndFlush(quiz).getId();
        });
    }
    private int memberCount(UUID quiz) {
        return sql.queryForObject("SELECT COUNT(*) FROM quiz_questions WHERE quiz_id=UUID_TO_BIN(?)", Integer.class, quiz.toString());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void detachingOriginalSourceCannotAuthorizeAnOldForeignMembership(boolean removed) {
        UUID image = image(username), q = question(QuestionType.TRUE_FALSE, image);
        if (removed) library.delete(image, username);
        String borrower = "pub-detached-borrower";
        UUID destination = anotherQuiz(user(borrower, true));
        // Reproduce an unauthorized association left by the old writer, not a new reuse grant.
        sql.update("INSERT INTO quiz_questions(quiz_id,question_id) VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?))",
                destination.toString(), q.toString());
        relations.removeQuestionFromQuiz(username, quizId, q);
        assertThat(memberCount(quizId)).isZero();
        assertThat(memberCount(destination)).isEqualTo(1);
        authenticate(borrower);
        assertThatThrownBy(() -> library.getByIdForValidation(image, borrower)).isInstanceOf(RuntimeException.class);
        var request = new Command(1, destination, UUID.randomUUID(), 0, List.of(q));
        assertReason(() -> service.publish(request), UNAVAILABLE);
        assertThat(service.current(destination)).isEmpty();
        for (String table : List.of("quiz_revisions", "quiz_publications", "quiz_publication_heads",
                "quiz_publication_receipts", "quiz_revision_images")) assertThat(count(table)).isZero();
        assertThat(count("saved_image_bindings")).isEqualTo(1);
        assertThat(storage.objects.values()).containsExactly("A");
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void legacyAuthorityNeedsExplicitConfirmationAndSurvivesDetachment(boolean removed) {
        UUID image = image(username), q = legacyQuestion(image);
        if (removed) library.delete(image, username);
        String borrower = "pub-legacy-borrower";
        UUID borrowerId = user(borrower, true), destination = anotherQuiz(borrowerId);
        sql.update("INSERT INTO quiz_questions(quiz_id,question_id) VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?))",
                destination.toString(), q.toString());
        // A plausible current membership is not proof, even for the real owner.
        assertReason(() -> service.publish(command(0, q)), UNAVAILABLE);
        assertThatThrownBy(() -> confirmations.confirm(Set.of(q), ownerId, "Verified original author's record"))
                .isInstanceOf(uk.gegc.quizmaker.shared.exception.ForbiddenException.class);
        relations.removeQuestionFromQuiz(username, quizId, q);
        authenticate(borrower);
        assertReason(() -> service.publish(new Command(1, destination, UUID.randomUUID(), 0, List.of(q))), UNAVAILABLE);
        assertThatThrownBy(() -> relations.addQuestionToQuiz(borrower, destination, q))
                .isInstanceOf(uk.gegc.quizmaker.shared.exception.ForbiddenException.class);

        UUID moderator = user("pub-legacy-moderator", true); grant(moderator, "QUIZ_MODERATE");
        authenticate("pub-legacy-moderator");
        assertReason(() -> service.publish(new Command(1, destination, UUID.randomUUID(), 0, List.of(q))), UNAVAILABLE);
        confirmations.confirm(Set.of(q), ownerId, "Verified original author's record");
        confirmations.confirm(Set.of(q), ownerId, "Repeated confirmation must not replace first evidence");
        assertThat(count("question_source_confirmations")).isEqualTo(1);
        assertThat(sql.queryForObject("SELECT BIN_TO_UUID(confirmed_by) FROM question_source_confirmations", String.class))
                .isEqualTo(moderator.toString());
        assertThat(sql.queryForObject("SELECT evidence FROM question_source_confirmations", String.class))
                .isEqualTo("Verified original author's record");
        assertThatThrownBy(() -> confirmations.confirm(Set.of(q), borrowerId, "Cannot transfer existing authority"))
                .isInstanceOf(uk.gegc.quizmaker.shared.exception.ForbiddenException.class);
        assertThatThrownBy(() -> sql.update("UPDATE questions SET source_owner_id=UUID_TO_BIN(?) WHERE id=UUID_TO_BIN(?)",
                borrowerId.toString(), q.toString())).isInstanceOf(org.springframework.dao.DataAccessException.class);
        authenticate(borrower);
        assertReason(() -> service.publish(new Command(1, destination, UUID.randomUUID(), 0, List.of(q))), UNAVAILABLE);
        authenticate(username);
        relations.addQuestionToQuiz(username, quizId, q);
        var result = restarted().publish(command(0, q));
        assertThat(service.read(quizId, result.publication().revision().id()).images()).singleElement()
                .satisfies(i -> assertThat(storage.objects.get(i.objectKey())).isEqualTo("A"));
        assertThat(count("saved_image_bindings")).isEqualTo(1);
    }

    @Test void generatedQuestionsKeepSourceAuthorityAcrossChunkAndConsolidatedQuizzes() {
        var question = new uk.gegc.quizmaker.features.question.domain.model.Question();
        // Durable generation checkpoints restore new entities without authoring IDs.
        question.setQuestionText("Generated shared question"); question.setType(QuestionType.TRUE_FALSE);
        question.setDifficulty(Difficulty.EASY); question.setContent("{\"answer\":true}");
        var request = new uk.gegc.quizmaker.features.quiz.api.dto.GenerateQuizFromDocumentRequest(
                UUID.randomUUID(), null, null, null, null, "Consolidated generated quiz", null,
                Map.of(QuestionType.TRUE_FALSE, 1), Difficulty.EASY, 2, null, null, "en");
        var quizzesAndQuestion = tx.execute(s -> {
            var actor = users.findById(ownerId).orElseThrow();
            var category = categories.findAll().get(0);
            var chunk = assembly.createChunkQuiz(actor, List.of(question), 0, request, category, Set.of(), request.documentId());
            var consolidated = assembly.createConsolidatedQuiz(actor, List.of(question), request, category, Set.of(), request.documentId(), 1);
            return List.of(chunk.getId(), consolidated.getId(), chunk.getQuestions().iterator().next().getId());
        });
        UUID generated = quizzesAndQuestion.get(2);
        assertThat(questions.findById(generated).orElseThrow().getSourceOwnerId()).isEqualTo(ownerId);
        for (UUID quiz : quizzesAndQuestion.subList(0, 2))
            assertThat(service.publish(new Command(1, quiz, UUID.randomUUID(), 0, List.of(generated))).publication().version()).isEqualTo(1);
        assertThat(count("question_source_confirmations")).isZero();
    }

    @Test void anOwnerValueWithoutItsAuthorityRowCannotGrantReuse() {
        UUID q = legacyQuestion(null);
        sql.update("UPDATE questions SET source_owner_id=UUID_TO_BIN(?) WHERE id=UUID_TO_BIN(?)", ownerId.toString(), q.toString());
        assertReason(() -> service.publish(command(0, q)), UNAVAILABLE);
        UUID destination = anotherQuiz(ownerId);
        assertThatThrownBy(() -> relations.addQuestionToQuiz(username, destination, q))
                .isInstanceOf(uk.gegc.quizmaker.shared.exception.ForbiddenException.class);
        assertThat(memberCount(destination)).isZero();
        assertThat(count("quiz_publications")).isZero();
        assertThat(count("question_source_authorities")).isZero();
    }

    @Test void confirmationFailureRollsBackBothAuthorityAndEvidence() {
        UUID q = legacyQuestion(null);
        grant(ownerId, "QUIZ_MODERATE");
        faults.failConfirmation = true;
        assertThatThrownBy(() -> confirmations.confirm(Set.of(q), ownerId, "Reviewed provenance"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(faults.reached).isTrue();
        assertThat(count("question_source_confirmations")).isZero();
        assertThat(tx.execute(s -> questionSources.lockSources(List.of(q))).get(0).ownerId()).isNull();
        assertThat(count("question_source_authorities")).isZero();
        faults.failConfirmation = false;
        confirmations.confirm(Set.of(q), ownerId, "Reviewed provenance");
        assertThat(service.publish(command(0, q)).publication().version()).isEqualTo(1);
    }

    private UUID legacyQuestion(UUID image) {
        if (image != null) images.prepare(Set.of(image), username);
        return tx.execute(s -> {
            // Exact pre-V94 state: authoring row and authorized retained media, but no source-owner metadata.
            var question = new uk.gegc.quizmaker.features.question.domain.model.Question();
            question.setQuestionText("Legacy question"); question.setType(QuestionType.TRUE_FALSE);
            question.setDifficulty(Difficulty.EASY); question.setContent("{\"answer\":true}");
            question.setAttachmentAssetId(image); question.setQuizId(new ArrayList<>(List.of(quizzes.findById(quizId).orElseThrow())));
            questions.saveAndFlush(question);
            if (image != null) images.bind(question.getId(), Set.of(image), Set.of(), username);
            return question.getId();
        });
    }

    @Test void concurrentPublicationsOfDifferentQuizzesSharingAQuestionBothCommit() throws Exception {
        UUID image = image(username), q = question(QuestionType.TRUE_FALSE, image);
        UUID destination = anotherQuiz(ownerId);
        relations.addQuestionToQuiz(username, destination, q);
        library.delete(image, username);
        Command firstCommand = command(0, q);
        Command secondCommand = new Command(1, destination, UUID.randomUUID(), 0, List.of(q));
        faults.afterOwnedQuiz = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        List<Object> outcomes;
        try {
            var first = pool.submit(() -> outcome(firstCommand));
            var second = pool.submit(() -> outcome(secondCommand));
            outcomes = List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
        } finally {
            faults.afterOwnedQuiz = null;
            pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(outcomes).allSatisfy(result -> assertThat(result).isInstanceOf(Result.class));
        for (String table : List.of("quiz_revisions", "quiz_publications", "quiz_publication_heads",
                "quiz_publication_receipts", "quiz_revision_images")) assertThat(count(table)).isEqualTo(2);
        assertThat(service.current(quizId)).contains(((Result) outcomes.get(0)).publication());
        assertThat(service.current(destination)).contains(((Result) outcomes.get(1)).publication());
        assertThat(service.publish(firstCommand).replayed()).isTrue();
        assertThat(service.publish(secondCommand).replayed()).isTrue();
        assertThat(count("saved_image_bindings")).isEqualTo(1);
        assertThat(storage.copies.get()).isEqualTo(1);
        assertThat(storage.objects.values()).containsExactly("A");
    }

    private void serialize(Object value) { try { new ObjectMapper().findAndRegisterModules().writeValueAsBytes(value); } catch (Exception e) { throw new AssertionError(e); } }
    private int measure(Runnable work) {
        CountingSource.calls.set(0); CountingSource.selectedQuestions.set(0); CountingSource.enabled = true;
        CountingSource.roundRows.set(0); CountingSource.roundItemRows.set(0);
        try { work.run(); return CountingSource.calls.get(); } finally { CountingSource.enabled = false; }
    }
    private Command command(long version, UUID... questions) { return new Command(1, quizId, UUID.randomUUID(), version, List.of(questions)); }
    private int count(String table) { return sql.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class); }
    private void edit(UUID question, String text) {
        var existing = questions.findById(question).orElseThrow();
        var request = new UpdateQuestionRequest(); request.setQuestionText(text);
        request.setType(existing.getType()); request.setDifficulty(existing.getDifficulty());
        request.setHint(existing.getHint()); request.setExplanation(existing.getExplanation());
        try { request.setContent(json.readTree(existing.getContent())); }
        catch (com.fasterxml.jackson.core.JsonProcessingException failure) { throw new AssertionError(failure); }
        authoring.updateQuestion(username, question, request);
    }
    private UUID question(QuestionType type, UUID image) {
        return questionFor(username, quizId, type, image);
    }
    private UUID questionFor(String actor, UUID quiz, QuestionType type, UUID image) {
        var request = new CreateQuestionRequest(); request.setType(type); request.setDifficulty(Difficulty.EASY);
        request.setQuestionText("Synthetic question"); request.setContent(QuestionContracts.example(type, QuestionContracts.View.AUTHOR));
        request.setAttachmentAssetId(image); request.setQuizIds(List.of(quiz));
        return authoring.createQuestion(actor, request);
    }
    private UUID image(String owner) {
        return tx.execute(s -> {
            var asset = new MediaAsset(); var id = UUID.randomUUID(); asset.setId(id); asset.setKey("source/" + id);
            asset.setType(MediaAssetType.IMAGE); asset.setStatus(MediaAssetStatus.READY); asset.setMimeType("image/png");
            asset.setSizeBytes(1L); asset.setWidth(640); asset.setHeight(480); asset.setCreatedBy(owner);
            assets.saveAndFlush(asset); storage.sources.put(asset.getKey(), "A"); return id;
        });
    }
    private UUID user(String name, boolean permission) {
        UUID id = tx.execute(s -> {
            User user = new User(); user.setUsername(name); user.setEmail(name + "@example.invalid"); user.setHashedPassword("test-only");
            user.setActive(true); user.setRoles(new HashSet<>()); return users.saveAndFlush(user).getId();
        });
        if (permission) grant(id, "QUIZ_UPDATE"); return id;
    }
    private void grant(UUID user, String permission) {
        tx.executeWithoutResult(s -> {
            String role = "pub-" + UUID.randomUUID();
            sql.update("INSERT INTO roles(role_name,is_default) VALUES (?,FALSE)", role);
            sql.update("INSERT INTO role_permissions(role_id,permission_id) SELECT r.role_id,p.permission_id FROM roles r CROSS JOIN permissions p WHERE r.role_name=? AND p.permission_name=?", role, permission);
            sql.update("INSERT INTO user_roles(user_id,role_id) SELECT UUID_TO_BIN(?),role_id FROM roles WHERE role_name=?", user.toString(), role);
        });
    }
    private FixedForm form(PublishedContent publication) {
        var items = publication.content().items().stream().map(i -> new FixedForm.Item(UUID.randomUUID(), i.id(), i.authoredPosition())).toList();
        return new FixedForm(UUID.randomUUID(), 1, publication.revision().id(), items);
    }
    private QuizRevisionPublicationService restarted() {
        var named = new NamedParameterJdbcTemplate(dataSource);
        return new QuizRevisionPublicationServiceImpl(new JdbcQuizPublicationRepository(named), new JdbcQuizRevisionRepository(named),
                images, content, clock, metrics, transactions, new JdbcQuestionSourceScopeRepository(named), List.of());
    }
    private List<Object> race(Command a, Command b) throws Exception {
        faults.contenders = new CyclicBarrier(2); var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> outcome(a)); var second = pool.submit(() -> outcome(b));
            return List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
        } finally { faults.contenders = null; pool.shutdownNow(); assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
    }
    private Object outcome(Command command) {
        return asOwner(() -> { try { return service.publish(command); } catch (PublicationException failure) { return failure; } });
    }
    private <T> T asOwner(Supplier<T> work) { authenticate(username); try { return work.get(); } finally { SecurityContextHolder.clearContext(); } }
    private static void authenticate(String name) { SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(name, null, List.of())); }
    private static void assertReason(Runnable work, PublicationException.Reason reason) {
        assertThatThrownBy(work::run).isInstanceOfSatisfying(PublicationException.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }
    private static void await(CountDownLatch latch) {
        try { assertThat(latch.await(15, TimeUnit.SECONDS)).isTrue(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
    }
    static class Gate { final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1); }
    @org.aspectj.lang.annotation.Aspect
    static class Faults {
        final JdbcTemplate sql;
        volatile String fail; volatile boolean loseAcknowledgement; final AtomicBoolean reached = new AtomicBoolean();
        volatile CyclicBarrier contenders; volatile CyclicBarrier afterOwnedQuiz; volatile Gate holdPublication;
        volatile Gate beforeQuestions;
        volatile boolean failConfirmation;
        volatile boolean shortPublicationLockWait;
        volatile String liveOperation, liveFailure;
        volatile CyclicBarrier liveContenders;
        volatile CyclicBarrier admissionContenders;
        volatile boolean failAdmission;
        final ThreadLocal<LiveCommitFault> admissionCommitFault = new ThreadLocal<>();
        volatile boolean failMembershipEnd;
        volatile CountDownLatch membershipLockAttempt;
        volatile boolean failRoundAppend;
        volatile boolean failOutboxAppend;
        volatile boolean failPublicationImageRead;
        final ThreadLocal<Runnable> afterResponseMemberLock = new ThreadLocal<>();
        final ThreadLocal<java.util.function.Consumer<UUID>> bulkWrites = new ThreadLocal<>();
        volatile Runnable afterBulkDelete;
        volatile CyclicBarrier roundLockContenders;
        final AtomicInteger roundLockAttempts = new AtomicInteger();
        final Set<Long> gated = ConcurrentHashMap.newKeySet();
        Faults(JdbcTemplate sql) { this.sql = sql; }
        void reset() {
            fail = null; loseAcknowledgement = false; failConfirmation = false; shortPublicationLockWait = false;
            reached.set(false); contenders = null; afterOwnedQuiz = null; holdPublication = null;
            beforeQuestions = null; gated.clear(); liveOperation = null; liveFailure = null; liveContenders = null;
            admissionContenders = null; failAdmission = false; failRoundAppend = false; failOutboxAppend = false;
            failMembershipEnd = false; membershipLockAttempt = null;
            failPublicationImageRead = false;
            roundLockContenders = null; roundLockAttempts.set(0);
            bulkWrites.remove();
            afterBulkDelete = null;
        }

        @org.aspectj.lang.annotation.AfterReturning("execution(* uk.gegc.quizmaker.features.question.domain.repository.QuestionBulkDeleteRepository.markDeleted(..))")
        void bulkDelete() {
            var hook = afterBulkDelete;
            if (hook != null) hook.run();
        }

        @org.aspectj.lang.annotation.Around("execution(* uk.gegc.quizmaker.features.question.domain.repository.QuestionBulkUpdateRepository.updateMetadata(..))")
        Object bulkWrite(org.aspectj.lang.ProceedingJoinPoint call) throws Throwable {
            Object result = call.proceed();
            var hook = bulkWrites.get();
            if (hook != null) hook.accept((UUID) call.getArgs()[0]);
            return result;
        }

        @org.aspectj.lang.annotation.Around("execution(* uk.gegc.quizmaker.features.live.domain.repository.LiveRoundRepository.append(..))")
        Object round(org.aspectj.lang.ProceedingJoinPoint call) throws Throwable {
            Object result = call.proceed();
            if (failRoundAppend) {
                var transition = (Transition) call.getArgs()[0];
                assertThat(sql.queryForObject("""
                        SELECT COUNT(*) FROM live_round_transitions
                        WHERE session_id=UUID_TO_BIN(?) AND command_id=UUID_TO_BIN(?) AND state_version=?
                        """, Integer.class, transition.progress().sessionId().toString(),
                        transition.commandId().toString(), transition.progress().version())).isOne();
                if (transition.operation() == LiveRoundRepository.Operation.EXPIRE) {
                    assertThat(sql.queryForObject("""
                            SELECT recovery_deadline IS NULL FROM live_sessions WHERE id=UUID_TO_BIN(?)
                            """, Boolean.class, transition.progress().sessionId().toString())).isTrue();
                }
                reached.set(true);
                throw new org.springframework.dao.DataAccessResourceFailureException("Reached Live round append");
            }
            return result;
        }
        @org.aspectj.lang.annotation.AfterReturning("execution(* uk.gegc.quizmaker.features.live.domain.repository.LiveRoundOutboxRepository.append(..))")
        void outbox() {
            if (failOutboxAppend) {
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM live_round_outbox_events", Integer.class)).isOne();
                reached.set(true);
                throw new org.springframework.dao.DataAccessResourceFailureException("Reached Live outbox append");
            }
        }

        @org.aspectj.lang.annotation.Around("execution(* uk.gegc.quizmaker.features.live.domain.repository.LiveAdmissionRepository.*(..))")
        Object admission(org.aspectj.lang.ProceedingJoinPoint call) throws Throwable {
            String method = call.getSignature().getName();
            var barrier = admissionContenders;
            if (method.equals("lockLobby") && barrier != null) barrier.await(10, TimeUnit.SECONDS);
            var membershipAttempt = membershipLockAttempt;
            if (method.equals("lockLobby") && membershipAttempt != null) membershipAttempt.countDown();
            Object result = call.proceed();
            if (method.equals("insertMembership") && failAdmission) {
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM live_memberships", Long.class)).isOne();
                reached.set(true);
                throw new org.springframework.dao.CannotAcquireLockException("Reached Live membership write");
            }
            if (method.equals("insertMembership") && admissionCommitFault.get() != null) {
                CountingSource.liveCommitFault.set(admissionCommitFault.get());
            }
            var afterLock = afterResponseMemberLock.get();
            if (method.equals("lockReceipt") && afterLock != null) afterLock.run();
            if (method.equals("endMembership") && failMembershipEnd) {
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM live_memberships WHERE membership_version=1", Integer.class))
                        .isOne();
                reached.set(true);
                throw new org.springframework.dao.DataAccessResourceFailureException("Reached Live terminal membership write");
            }
            return result;
        }
        @org.aspectj.lang.annotation.Around("execution(* uk.gegc.quizmaker.features.live.domain.repository.LiveSessionRepository.*(..))")
        Object live(org.aspectj.lang.ProceedingJoinPoint call) throws Throwable {
            String method = call.getSignature().getName();
            var barrier = liveContenders;
            if (method.equals(liveOperation) && barrier != null) barrier.await(10, TimeUnit.SECONDS);
            var membershipAttempt = membershipLockAttempt;
            if (method.equals("lockForStart") && membershipAttempt != null) membershipAttempt.countDown();
            var roundBarrier = roundLockContenders;
            if (roundBarrier != null && (method.equals("lockForStart") || method.equals("lockForRoundExpiry"))) {
                roundLockAttempts.incrementAndGet();
                roundBarrier.await(10, TimeUnit.SECONDS);
            }
            Object result = call.proceed();
            if (method.equals(liveFailure)) {
                long version = sql.queryForObject("SELECT state_version FROM live_sessions", Long.class);
                assertThat(version).isEqualTo(method.equals("start") ? 1 : 0);
                reached.set(true);
                throw new org.springframework.dao.DataAccessResourceFailureException("Reached Live session write");
            }
            return result;
        }
        @org.aspectj.lang.annotation.Around("execution(* uk.gegc.quizmaker.features.quiz.domain.repository.QuestionSourceScopeRepository.confirmLegacy(..))")
        Object confirmation(org.aspectj.lang.ProceedingJoinPoint call) throws Throwable {
            Object result = call.proceed();
            if (failConfirmation) {
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM question_source_confirmations", Integer.class)).isEqualTo(1);
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM questions WHERE source_owner_id IS NOT NULL", Integer.class)).isEqualTo(1);
                reached.set(true); throw new IllegalStateException("Reached source confirmation write checkpoint");
            }
            return result;
        }
        @org.aspectj.lang.annotation.Around("execution(* uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository.*(..))")
        Object around(org.aspectj.lang.ProceedingJoinPoint call) throws Throwable {
            String method = call.getSignature().getName();
            if (shortPublicationLockWait && method.equals("actor")) {
                int original = sql.queryForObject("SELECT @@SESSION.innodb_lock_wait_timeout", Integer.class);
                sql.execute("SET SESSION innodb_lock_wait_timeout=1");
                try { return call.proceed(); }
                finally { sql.execute("SET SESSION innodb_lock_wait_timeout=" + original); }
            }
            if (method.equals("draft") && Boolean.TRUE.equals(call.getArgs()[1]) && contenders != null && gated.add(Thread.currentThread().getId()))
                contenders.await(15, TimeUnit.SECONDS);
            if (method.equals("lockQuestions") && beforeQuestions != null) {
                beforeQuestions.entered.countDown(); await(beforeQuestions.release);
            }
            Object result = call.proceed();
            if (method.equals("draft") && Boolean.TRUE.equals(call.getArgs()[1]) && afterOwnedQuiz != null
                    && gated.add(Thread.currentThread().getId())) afterOwnedQuiz.await(15, TimeUnit.SECONDS);
            if (method.equals("lockQuestions") && holdPublication != null) { holdPublication.entered.countDown(); await(holdPublication.release); }
            if (method.equals("images") && failPublicationImageRead) {
                reached.set(true);
                throw new org.springframework.dao.DataAccessResourceFailureException("Reached publication image read");
            }
            if (method.equals(fail)) {
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM quiz_revisions", Integer.class)).isPositive();
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM quiz_revision_images", Integer.class)).isPositive();
                if (!method.equals("insert")) assertThat(sql.queryForObject("SELECT COUNT(*) FROM quiz_publication_heads", Integer.class)).isPositive();
                if (method.equals("record")) assertThat(sql.queryForObject("SELECT COUNT(*) FROM quiz_publication_receipts", Integer.class)).isPositive();
                reached.set(true); throw new IllegalStateException("Reached publication write checkpoint");
            }
            if (method.equals("record") && loseAcknowledgement) TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { reached.set(true); throw new IllegalStateException("Lost acknowledgement after commit"); }
            });
            return result;
        }
    }
    static class Storage implements SavedImageStorage {
        final Map<String, String> sources = new ConcurrentHashMap<>(), objects = new ConcurrentHashMap<>();
        final AtomicInteger calls = new AtomicInteger(), copies = new AtomicInteger();
        void reset() { sources.clear(); objects.clear(); calls.set(0); copies.set(0); }
        void boundary() { assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse(); calls.incrementAndGet(); }
        @Override public Source inspect(String key) {
            boundary(); String value = sources.get(key); assertThat(value).isNotNull(); return new Source(value, value.length(), "image/png");
        }
        @Override public void retain(SavedImageVersion version) {
            boundary(); String value = sources.get(version.getSourceKey());
            assertThat(value).isEqualTo(version.getSourceEtag());
            if (objects.putIfAbsent(version.getObjectKey(), value) == null) copies.incrementAndGet();
        }
        @Override public void verify(SavedImageVersion version) { boundary(); assertThat(objects.get(version.getObjectKey())).isEqualTo(version.getSourceEtag()); }
    }
    static class ConnectionUsage {
        int opened;
        int active;
        int peak;

        void open() {
            opened++;
            peak = Math.max(peak, ++active);
        }
    }
    record LiveCommitFault(String evidenceQuery, UUID evidenceId, boolean committedBeforeDisconnect, AtomicBoolean reached) {
        void disconnect(Connection connection) throws SQLException {
            try (var statement = connection.prepareStatement(evidenceQuery)) {
                statement.setString(1, evidenceId.toString());
                try (var rows = statement.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getInt(1)).isOne();
                }
            }
            if (committedBeforeDisconnect) connection.commit();
            else connection.rollback();
            reached.set(true);
            throw new SQLTransientConnectionException("Test lost Live commit acknowledgement", "08006");
        }
    }

    private static class ResumeQueryProbe {
        private final boolean fail;
        private final List<String> statements = new ArrayList<>();

        ResumeQueryProbe(boolean fail) { this.fail = fail; }
    }

    static class CountingSource extends DelegatingDataSource {
        static final ThreadLocal<ConnectionUsage> connectionUsage = new ThreadLocal<>();
        static final ThreadLocal<Instant> questionTime = new ThreadLocal<>();
        static final ThreadLocal<Gate> questionBeforeCommit = new ThreadLocal<>();
        static final ThreadLocal<LiveCommitFault> liveCommitFault = new ThreadLocal<>();
        static final ThreadLocal<List<String>> scoringReads = new ThreadLocal<>();
        static final ThreadLocal<List<String>> scoringWorkReads = new ThreadLocal<>();
        static final ThreadLocal<List<String>> outboxReadyReads = new ThreadLocal<>();
        static final ThreadLocal<List<String>> retentionReads = new ThreadLocal<>();
        static final ThreadLocal<ResumeQueryProbe> resumeReads = new ThreadLocal<>();
        static volatile boolean enabled; static final AtomicInteger calls = new AtomicInteger();
        static volatile boolean failQuestionRead;
        static final AtomicInteger failedQuestionReads = new AtomicInteger();
        static final AtomicInteger selectedQuestions = new AtomicInteger();
        static final AtomicInteger roundRows = new AtomicInteger();
        static final AtomicInteger roundItemRows = new AtomicInteger();
        CountingSource(DataSource target) { super(target); }
        @Override public Connection getConnection() throws SQLException { return connection(super.getConnection()); }
        @Override public Connection getConnection(String u, String p) throws SQLException { return connection(super.getConnection(u, p)); }
        static Connection connection(Connection target) throws SQLException {
            var time = questionTime.get();
            if (time != null) {
                try (var setClock = target.prepareStatement("SET timestamp = ?")) {
                    setClock.setBigDecimal(1, java.math.BigDecimal.valueOf(time.getEpochSecond())
                            .add(java.math.BigDecimal.valueOf(time.getNano(), 9)));
                    setClock.executeUpdate();
                } catch (SQLException failure) {
                    target.close();
                    throw failure;
                }
            }
            var usage = connectionUsage.get();
            if (usage != null) usage.open();
            var closed = usage == null && time == null ? null : new AtomicBoolean();
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class[]{Connection.class}, (proxy, method, args) -> {
                var reading = questionBeforeCommit.get();
                if (reading != null && method.getName().equals("commit")) holdLiveCommit(null, true, reading);
                var fault = liveCommitFault.get();
                if (fault != null && method.getName().equals("commit") && !fault.reached().get()) {
                    fault.disconnect(target);
                }
                if (closed != null && method.getName().equals("close") && closed.compareAndSet(false, true)) {
                    try {
                        if (time != null) {
                            try (var resetClock = target.createStatement()) {
                                resetClock.execute("SET timestamp = DEFAULT");
                            }
                        }
                    } finally {
                        try { invoke(target, method, args); }
                        finally { if (usage != null) usage.active--; }
                    }
                    return null;
                }
                Object result = invoke(target, method, args);
                if (result instanceof Statement statement) {
                    String prepared = args != null && args.length > 0 && args[0] instanceof String query ? query : "";
                    Class<?> type = statement instanceof PreparedStatement ? PreparedStatement.class : Statement.class;
                    return Proxy.newProxyInstance(type.getClassLoader(), new Class[]{type}, (p, m, a) -> {
                        if (enabled && m.getName().startsWith("execute")) calls.incrementAndGet();
                        var reads = scoringReads.get();
                        if (reads != null && m.getName().equals("executeQuery")
                                && (prepared.contains("FROM live_round_responses") || prepared.contains("FROM live_round_scores"))) {
                            reads.add(prepared);
                        }
                        var scoringWork = scoringWorkReads.get();
                        if (scoringWork != null && m.getName().equals("executeQuery")) {
                            String executedQuery = a != null && a.length > 0 && a[0] instanceof String query
                                    ? query : prepared;
                            if (executedQuery.contains("ix_live_scoring_ready")) {
                                scoringWork.add(executedQuery);
                            }
                        }
                        var readyReads = outboxReadyReads.get();
                        if (readyReads != null && m.getName().equals("executeQuery") && prepared.contains("ix_live_round_outbox_ready")) {
                            readyReads.add(prepared);
                        }
                        var retention = retentionReads.get();
                        if (retention != null && m.getName().equals("executeQuery") && prepared.contains("ix_live_outbox_retention")
                                && prepared.contains("BIN_TO_UUID(event_id)")) {
                            retention.add(prepared);
                        }
                        var resume = resumeReads.get();
                        if (resume != null && m.getName().equals("executeQuery") && prepared.contains("FROM live_round_outbox_events")
                                && prepared.contains("round_version<=?")) {
                            resume.statements.add(prepared);
                            if (resume.fail) throw new SQLTransientConnectionException("LIVE_RESUME_TEST_FAILURE", "08001");
                        }
                        if (failQuestionRead && m.getName().equals("executeQuery") && args != null && args.length > 0
                                && args[0] instanceof String query && query.contains("FROM question_revisions WHERE id IN")) {
                            failedQuestionReads.incrementAndGet();
                            throw new SQLTransientConnectionException("LEARNING_PRIVATE_CONTENT_READ", "08001");
                        }
                        Object executed = invoke(statement, m, a);
                        if (enabled && executed instanceof ResultSet rows && args != null && args.length > 0
                                && args[0] instanceof String query && query.contains("FROM question_revisions WHERE id IN")) {
                            return Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class[]{ResultSet.class},
                                    (ignored, op, values) -> {
                                        Object read = invoke(rows, op, values);
                                        if (op.getName().equals("next") && Boolean.TRUE.equals(read)) selectedQuestions.incrementAndGet();
                                        return read;
                                    });
                        }
                        if (enabled && executed instanceof ResultSet rows) {
                            if (prepared.contains("FROM live_round_transitions")) return countRows(rows, roundRows);
                            if (prepared.contains("JOIN quiz_revision_items i")) return countRows(rows, roundItemRows);
                        }
                        return executed;
                    });
                }
                return result;
            });
        }
        private static Object countRows(ResultSet rows, AtomicInteger selected) {
            return Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class[]{ResultSet.class},
                    (ignored, operation, arguments) -> {
                        Object result = invoke(rows, operation, arguments);
                        if (operation.getName().equals("next") && Boolean.TRUE.equals(result)) selected.incrementAndGet();
                        return result;
                    });
        }
        static Object invoke(Object target, Method method, Object[] args) throws Throwable {
            try { return method.invoke(target, args); } catch (InvocationTargetException failure) { throw failure.getCause(); }
        }
    }
}
