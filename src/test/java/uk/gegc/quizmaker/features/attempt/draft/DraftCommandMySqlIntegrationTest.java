package uk.gegc.quizmaker.features.attempt.draft;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import uk.gegc.quizmaker.features.attempt.domain.model.form.ParticipantForm;
import uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent;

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
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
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
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.api.OfflineDraftReplayController;
import uk.gegc.quizmaker.features.attempt.api.OfflineDraftReplayErrorHandler;
import uk.gegc.quizmaker.features.attempt.api.OfflineFinalReplayController;
import uk.gegc.quizmaker.features.attempt.api.OfflineFinalReplayErrorHandler;
import uk.gegc.quizmaker.features.attempt.api.OfflinePackageDownloadController;
import uk.gegc.quizmaker.features.attempt.api.OfflinePackageDownloadErrorHandler;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageCrypto;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageStore;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.application.impl.ExecutionAuditServiceImpl;
import uk.gegc.quizmaker.features.attempt.audit.infra.JdbcExecutionAuditRepository;
import uk.gegc.quizmaker.features.attempt.support.OfflineRetentionTestInstallation;
import uk.gegc.quizmaker.features.attempt.application.impl.*;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Limits;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageKeys;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineReplaySequenceStore;
import uk.gegc.quizmaker.features.attempt.config.OfflineDraftReplayProperties;
import uk.gegc.quizmaker.features.attempt.config.OfflineFinalReplayProperties;
import uk.gegc.quizmaker.features.attempt.config.OfflinePackageDownloadProperties;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands.Type;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.Execution;
import uk.gegc.quizmaker.features.attempt.infra.offline.AesGcmOfflinePackageCrypto;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;
import uk.gegc.quizmaker.features.auth.infra.ratelimit.MySqlAuthRateLimitStore;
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

import uk.gegc.quizmaker.features.attempt.domain.model.draft.*;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraft.Reference;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion;
import static uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraftException.Reason.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Real authorized publication/start, commands, receipts, storage, acceptance and submission; only external storage is fake. */
@Tag("db-serial")
@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test-mysql")
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=none", "spring.flyway.enabled=true"})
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
        uk.gegc.quizmaker.features.question.config.ComplianceQuestionContractConfig.class,
        FixedFormMaterializerImpl.class, FormOptionOrderServiceImpl.class,
        JdbcFixedFormRepository.class, JdbcFormOptionOrderRepository.class,
        ResponseAcceptanceServiceImpl.class, JdbcAcceptedResponseRepository.class,
        AnswerDraftStoreImpl.class, JdbcAnswerDraftRepository.class, DraftCommandServiceImpl.class, JdbcDraftCommandResultRepository.class,
        AttemptSubmissionServiceImpl.class, AttemptTerminalSubmissionImpl.class, AcceptedSubmissionResponseFinalizer.class, JdbcAttemptSubmissionRepository.class,
        AttemptReadFactsServiceImpl.class, AttemptDeliveryServiceImpl.class, AttemptAccessServiceImpl.class, JdbcAttemptAccessRepository.class, uk.gegc.quizmaker.features.attempt.infra.repository.JdbcUngradedActivityRepository.class, AttemptStartServiceImpl.class, uk.gegc.quizmaker.features.attempt.application.impl.AttemptTimingServiceImpl.class, uk.gegc.quizmaker.features.attempt.infra.repository.JdbcAttemptTimingRepository.class, AttemptAllowanceServiceImpl.class, JdbcAttemptAllowanceRepository.class, RetakeEligibilityServiceImpl.class, PublicationAttemptEntryReader.class, QuizPracticeSourceServiceImpl.class, JdbcQuizPracticeSourceRepository.class,
        AuthenticatedSubjectResolverImpl.class, AuthenticatedUserLookupImpl.class,
        AttemptPresetServiceImpl.class, AttemptPolicyResolverImpl.class, PolicySnapshotServiceImpl.class,
        JdbcPolicySnapshotRepository.class, QuestionSelectionServiceImpl.class,
        uk.gegc.quizmaker.features.attempt.infra.selection.HmacSelectionSeedSource.class,
        AttemptSubjectServiceImpl.class, JdbcAttemptSubjectRepository.class,
        AttemptLifecycleServiceImpl.class, JdbcLifecycleStateRepository.class,
        ExecutionTraceServiceImpl.class, JdbcExecutionTraceRepository.class,
        CommandReceiptServiceImpl.class, JdbcCommandReceiptRepository.class, OfflinePackageServiceImpl.class,
        JdbcOfflinePackageStore.class, JdbcOfflineReplaySequenceStore.class, AesGcmOfflinePackageCrypto.class,
        OfflineRetentionGuard.class, JdbcOfflineRetentionRepository.class,
        ExecutionAuditServiceImpl.class, JdbcExecutionAuditRepository.class,
        DraftCommandMySqlIntegrationTest.Config.class})
class DraftCommandMySqlIntegrationTest {
    @ParameterizedTest @ValueSource(ints = {-1, 1, 4, 8, 2})
    void rejectsIncompatibleCallerBeforeIdentityOrReservation(int isolation) {
        var f = fixture();
        var before = targetSnapshot();
        for (Runnable action : java.util.List.<Runnable>of(() -> commands.execute(save(f, 2, 0, "context", true)))) {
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
        var f = fixture();
        assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
        var observed = new java.util.concurrent.atomic.AtomicInteger();
        observer().beforeSql = (statement, connection) -> {
            if (statement.startsWith("SELECT @@transaction_isolation")) return;
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("READ-COMMITTED");
            observed.incrementAndGet();
        };
        try { commands.execute(save(f, 2, 0, "actual-rc", true)); } finally { observer().reset(); }
        assertThat(observed.get()).isPositive();
        assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
    }

    static final String SCHEMA = "answer_drafts_" + UUID.randomUUID().toString().replace("-", "");
    static JdbcTemplate admin;
    static DriverManagerDataSource adminSource;
    static boolean schemaCreated;
    @DynamicPropertySource static void database(DynamicPropertyRegistry p) {
        String port = System.getenv().getOrDefault("TEST_MYSQL_PORT", "3306");
        if (!port.matches("[0-9]{1,5}")) throw new IllegalArgumentException("Invalid test MySQL port");
        String base = "jdbc:mysql://127.0.0.1:" + port + "/";
        String options = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&connectTimeout=5000&socketTimeout=30000";
        String user = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root");
        String password = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root");
        adminSource = new DriverManagerDataSource(base + options, user, password);
        admin = new JdbcTemplate(adminSource);
        admin.execute("CREATE DATABASE " + SCHEMA + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        schemaCreated = true;
        p.add("spring.datasource.url", () -> base + SCHEMA + options);
        p.add("spring.datasource.username", () -> user); p.add("spring.datasource.password", () -> password);
    }
    @AfterAll static void dropDatabase() { if (schemaCreated) admin.execute("DROP DATABASE " + SCHEMA); }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAspectJAutoProxy
    static class Config {
        @Bean AdjustableClock clock() { return new AdjustableClock(); }
        @Bean SimpleMeterRegistry metrics() { return new SimpleMeterRegistry(); }
        @Bean OfflinePackageKeys offlineKeys() throws java.security.GeneralSecurityException {
            var generator = javax.crypto.KeyGenerator.getInstance("AES");
            generator.init(256);
            var key = generator.generateKey();
            return new OfflinePackageKeys() {
                @Override public Optional<Active> active() { return Optional.of(new Active(1, key)); }
                @Override public Optional<javax.crypto.SecretKey> readable(int version) {
                    return version == 1 ? Optional.of(key) : Optional.empty();
                }
            };
        }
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
                    return bean instanceof DataSource ds && !(bean instanceof DraftDataSource) ? new DraftDataSource(ds) : bean;
                }
            };
        }
    }

    static final class AdjustableClock extends Clock {
        private volatile Instant now = Instant.parse("2026-11-05T12:00:00Z");

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }
    @Autowired AnswerDraftStore drafts;
    @Autowired DraftCommandService commands;
    @Autowired AttemptSubmissionService submissions;
    @Autowired AttemptAccessService access;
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
    @Autowired OfflinePackageService packages;
    @Autowired OfflineReplaySequenceStore sequences;
    @Autowired JdbcOfflineRetentionRepository offlineRetentionStore;
    @Autowired SimpleMeterRegistry metrics;
    @Autowired AdjustableClock clock;
    static final List<QuestionType> FAMILIES = List.of(QuestionType.MCQ_SINGLE, QuestionType.MCQ_MULTI,
            QuestionType.TRUE_FALSE, QuestionType.FILL_GAP, QuestionType.ORDERING);
    static final List<String> TARGET_TABLES = List.of("attempt_offline_security_event", "attempt_offline_removal",
            "attempt_offline_restore_checkpoint", "attempt_offline_replay_sequence", "attempt_offline_package", "attempt_offline_package_used",
            "attempt_timing", "attempt_start_binding", "attempt_allowance_scope", "attempt_unclassified_publication", "attempt_draft_command_result", "attempt_answer_draft", "attempt_result_release", "attempt_result_created", "attempt_automatic_grade", "attempt_automatic_result", "attempt_finalization_intent", "attempt_submission", "attempt_accepted_response", "attempt_trace_event", "attempt_trace_identity", "attempt_trace_stream",
            "attempt_command_receipt", "attempt_participant_subject", "attempt_lifecycle_state", "attempt_form_option",
            "attempt_form_item_option_order", "attempt_form_option_order", "attempt_form_item", "attempt_form_selection", "attempt_form", "attempt_policy_snapshot");
    DraftDataSource observer() { return (DraftDataSource) source; }
    TransactionTemplate tx;
    String username;
    UUID ownerId, quizId;


    @BeforeEach void setup() {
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


    /** Starts through the real server-authorized opt-in; no policy/subject/form row is fabricated. */
    record Fixture(AttemptStartService.Result start, Reference reference) { }

    private Fixture fixture() {
        var started = starts.start(command(prepared(), AnswerOrder.AUTHORED, "draft-start"));
        var items = delivery.read(started.attemptId()).form().items();
        // A real accepted control already exists, on a different item of this attempt.
        responses.accept(answer(started.attemptId(), items.get(0), 1, "control-answer"));
        return new Fixture(started, reference(started, items.get(2)));
    }

    private record OfflineFixture(Fixture attempt, UUID packageId, Instant expiresAt) { }

    private OfflineFixture offlineFixture() {
        return offlineFixture(prepared(), "offline-start");
    }

    private OfflineFixture offlineFixture(UUID revision, String key) {
        var started = starts.start(command(revision, AnswerOrder.AUTHORED, key));
        var item = delivery.read(started.attemptId()).form().items().get(2);
        var issued = packages.issue(new OfflinePackageService.Command(started.attemptId(), started.formId(),
                started.stateVersion(), UUID.randomUUID()), new Limits(50, 64_000));
        return new OfflineFixture(new Fixture(started, reference(started, item)), issued.header().packageId(),
                issued.header().expiresAt());
    }

    private OfflineDraftReplayService replayService(DraftCommandService canonical, OfflineReplaySequenceStore storage,
                                                     Clock clock, int requestsPerWindow) {
        var properties = new AuthRateLimitProperties();
        var randomKey = java.util.UUID.randomUUID().toString();
        properties.setKeySecret(randomKey + randomKey);
        return replayService(canonical, storage, clock, requestsPerWindow, properties);
    }

    private OfflineDraftReplayService replayService(DraftCommandService canonical, OfflineReplaySequenceStore storage,
                                                     Clock clock, int requestsPerWindow, AuthRateLimitProperties properties) {
        return replayService(packages, canonical, storage, clock, requestsPerWindow, properties);
    }

    private OfflineDraftReplayService replayService(OfflinePackageService source, DraftCommandService canonical,
            OfflineReplaySequenceStore storage, Clock clock, int requestsPerWindow, AuthRateLimitProperties properties) {
        return new OfflineDraftReplayServiceImpl(source, canonical, storage, context.getBean(AuthenticatedSubjectResolver.class),
                new MySqlAuthRateLimitStore(sql, json, manager, properties, clock),
                new OfflineDraftReplayProperties(50, 64_000, requestsPerWindow, 60), properties, manager, clock, metrics);
    }

    private OfflineDraftReplayService.Draft offlineDraft(OfflineFixture fixture, long sequence, long version, Type type,
                                                        UUID commandId, boolean answer) {
        boolean save = type == Type.SAVE_DRAFT;
        return new OfflineDraftReplayService.Draft(1, sequence, commandId, type, fixture.attempt().reference().formItemId(),
                fixture.attempt().start().stateVersion(), version, save ? QuestionType.TRUE_FALSE : null,
                save ? json.createObjectNode().put("answer", answer) : null);
    }

    private OfflineDraftReplayService.Request batch(OfflineFixture fixture, OfflineDraftReplayService.Draft... commands) {
        return new OfflineDraftReplayService.Request(fixture.attempt().start().attemptId(), fixture.packageId(),
                () -> new OfflineDraftReplayService.Batch(1, 1024, List.of(commands)));
    }

    @ParameterizedTest
    @ValueSource(ints = {10_000, 10_001})
    void checksTextLimitAcrossTheWholeQueueBeforeWritingAnyDraft(int length) throws Exception {
        var fixture = offlineFixture();
        var started = fixture.attempt().start();
        var gapItem = delivery.read(started.attemptId()).form().items().stream()
                .filter(item -> item.type() == QuestionType.FILL_GAP).findFirst().orElseThrow();
        var gapReference = reference(started, gapItem);
        int gap = ((ParticipantContent.FillGap) gapItem.content()).gaps().get(0).id();
        // One supplementary character occupies two UTF-16 code units and counts as one code point.
        String text = "\uD83D\uDE42" + "a".repeat(length - 1);
        var body = json.createObjectNode().put("version", 1);
        var gapCommand = saveDraftJson(fixture, 2).put("formItemId", gapItem.id().toString());
        gapCommand.putObject("response").put("type", "FILL_GAP")
                .putArray("answers").addObject().put("gapId", gap).put("answer", text);
        body.putArray("commands").add(saveDraftJson(fixture, 1)).add(gapCommand);

        var before = targetSnapshot();
        try (var validators = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var http = replayHttp(replayService(commands, sequences, clock, 20), validators.getValidator());
            var response = postReplay(http, fixture, body);
            if (length == 10_000) {
                assertThat(response.getStatus()).isEqualTo(200);
                assertThat(json.readTree(response.getContentAsByteArray()).at("/cursor/nextSequence").asInt()).isEqualTo(3);
                assertThat(count("attempt_offline_replay_sequence")).isEqualTo(2);
                assertThat(count("attempt_draft_command_result")).isEqualTo(2);
                assertThat(recreated().read(ownerId, gapReference).orElseThrow().version()).isEqualTo(1);
            } else {
                assertThat(response.getStatus()).isEqualTo(422);
                assertThat(json.readTree(response.getContentAsByteArray()).has("progress")).isFalse();
                assertThat(targetSnapshot()).isEqualTo(before);
                assertThat(recreated().read(ownerId, fixture.attempt().reference())).isEmpty();
                assertThat(recreated().read(ownerId, gapReference)).isEmpty();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void sanitizesJdbcFailureBeforeTheOwningTransactionCanLogIt(boolean quotaFailure) throws Exception {
        var fixture = offlineFixture();
        var replay = replayService(commands, sequences, clock, 20);
        var body = json.createObjectNode().put("version", 1);
        body.putArray("commands").add(saveDraftJson(fixture, 1));
        var before = targetSnapshot();
        String outcome = quotaFailure ? "batch_rejected" : "failed";
        double unavailable = replayCount(outcome, "unavailable");
        String statementMarker = quotaFailure ? "UPDATE auth_rate_limits SET admissions" : "INSERT INTO attempt_offline_replay_sequence";
        String driverMarker = "synthetic-offline-jdbc-diagnostic";
        var reached = new AtomicBoolean();
        var logger = (Logger) LoggerFactory.getLogger(quotaFailure ? TransactionTemplate.class : TransactionInterceptor.class);
        var oldLevel = logger.getLevel();
        var oldAdditivity = logger.isAdditive();
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        logger.setLevel(quotaFailure ? Level.DEBUG : Level.TRACE);
        logger.setAdditive(false);
        observer().afterSql = (statement, connection) -> {
            if (statement.contains(statementMarker)) {
                reached.set(true);
                throw new SQLException(driverMarker, "08006");
            }
        };
        try (var validators = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var http = replayHttp(replay, validators.getValidator());
            var response = postReplay(http, fixture, body);
            assertThat(reached).isTrue();
            assertThat(response.getStatus()).isEqualTo(503);
            assertThat(response.getContentAsString()).doesNotContain(driverMarker, statementMarker);
            assertThat(events.list.stream().map(DraftCommandMySqlIntegrationTest::diagnostic).toList())
                    .anyMatch(value -> value.contains("Database operation failed"))
                    .noneMatch(value -> value.contains(driverMarker) || value.contains(statementMarker));
            assertThat(replayCount(outcome, "unavailable")).isEqualTo(unavailable + 1);
            observer().reset();
            assertThat(targetSnapshot()).isEqualTo(before);
            assertThat(recreated().read(ownerId, fixture.attempt().reference())).isEmpty();
            assertThat(postReplay(http, fixture, body).getStatus()).isEqualTo(200);
            assertThat(count("attempt_offline_replay_sequence")).isEqualTo(1);
        } finally {
            observer().reset();
            logger.detachAppender(events);
            logger.setLevel(oldLevel);
            logger.setAdditive(oldAdditivity);
            events.stop();
        }
    }

    @Test void expirationAtTheRecordedBoundaryHasItsOwnMetricAndNoProgress() throws Exception {
        var fixture = offlineFixture();
        var replay = replayService(commands, sequences, clock, 20);
        var body = json.createObjectNode().put("version", 1);
        body.putArray("commands").add(saveDraftJson(fixture, 1));
        var originalTime = clock.instant();
        double expired = replayCount("failed", "expired");
        double unavailable = replayCount("failed", "unavailable");
        try (var validators = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var http = replayHttp(replay, validators.getValidator());
            clock.now = fixture.expiresAt().minusSeconds(1);
            assertThat(postReplay(http, fixture, body).getStatus()).isEqualTo(200);
            var before = targetSnapshot();
            clock.now = fixture.expiresAt();
            var response = postReplay(http, fixture, body);
            assertThat(response.getStatus()).isEqualTo(410);
            assertThat(json.readTree(response.getContentAsByteArray()).has("progress")).isFalse();
            assertThat(replayCount("failed", "expired")).isEqualTo(expired + 1);
            assertThat(replayCount("failed", "unavailable")).isEqualTo(unavailable);
            assertThat(targetSnapshot()).isEqualTo(before);
            assertThat(recreated().read(ownerId, fixture.attempt().reference()).orElseThrow().version()).isEqualTo(1);
        } finally {
            clock.now = originalTime;
        }
    }

    private ObjectNode saveDraftJson(OfflineFixture fixture, long sequence) {
        var command = json.createObjectNode().put("version", 1).put("sequence", sequence)
                .put("commandId", UUID.randomUUID().toString()).put("type", "SAVE_DRAFT")
                .put("formItemId", fixture.attempt().reference().formItemId().toString())
                .put("expectedStateVersion", fixture.attempt().start().stateVersion()).put("expectedDraftVersion", 0);
        command.putObject("response").put("type", "TRUE_FALSE").put("answer", true);
        return command;
    }

    private static MockMvc replayHttp(OfflineDraftReplayService replay, jakarta.validation.Validator validator) {
        return MockMvcBuilders.standaloneSetup(new OfflineDraftReplayController(replay, new com.fasterxml.jackson.databind.ObjectMapper(), validator))
                .setControllerAdvice(new OfflineDraftReplayErrorHandler()).build();
    }

    private static MockHttpServletResponse postReplay(MockMvc http, OfflineFixture fixture, ObjectNode body) throws Exception {
        return http.perform(post(OfflineDraftReplayController.PATH, fixture.attempt().start().attemptId(), fixture.packageId())
                .contentType("application/json").content(body.toString())).andReturn().getResponse();
    }

    private static String diagnostic(ILoggingEvent event) {
        var throwable = event.getThrowableProxy();
        return event.getFormattedMessage() + (throwable == null ? "" : ThrowableProxyUtil.asString(throwable));
    }

    private double replayCount(String outcome, String reason) {
        var counter = metrics.find("quizmaker.attempt.offline.replay").tags("outcome", outcome, "reason", reason).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test void offlineReplayKeepsCommittedPrefixAndReturnsCanonicalReceiptsAfterRestart() {
        var fixture = offlineFixture();
        var clock = context.getBean(Clock.class);
        var replay = replayService(commands, sequences, clock, 20);
        var first = offlineDraft(fixture, 1, 0, Type.SAVE_DRAFT, UUID.randomUUID(), true);
        var staleDelete = offlineDraft(fixture, 2, 0, Type.DELETE_DRAFT, UUID.randomUUID(), false);
        var later = offlineDraft(fixture, 3, 2, Type.SAVE_DRAFT, UUID.randomUUID(), false);
        var before = protectedSnapshot();
        var payloadReads = new AtomicInteger();
        observer().beforeSql = (statement, connection) -> {
            if (statement.contains("OCTET_LENGTH(protected_payload)")) payloadReads.incrementAndGet();
            if (statement.contains("attempt_offline_replay_sequence")) {
                assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("READ-COMMITTED");
            }
        };
        try {
            assertThatThrownBy(() -> replay.replay(batch(fixture, first, staleDelete, later)))
                    .isInstanceOfSatisfying(OfflineDraftReplayService.Failure.class, failure -> {
                        assertThat(failure.reason()).isIn(OfflineDraftReplayService.Reason.STALE, OfflineDraftReplayService.Reason.CONFLICT);
                        assertThat(failure.progress().cursor().nextSequence()).isEqualTo(2);
                        assertThat(failure.progress().receipts()).singleElement().satisfies(receipt -> {
                            assertThat(receipt.commandId()).isEqualTo(first.commandId());
                            assertThat(receipt.draftVersion()).isEqualTo(1);
                            assertThat(receipt.replayed()).isFalse();
                        });
                    });
        } finally { observer().reset(); }
        assertThat(payloadReads.get()).isEqualTo(1);
        assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
        assertThat(recreated().read(ownerId, fixture.attempt().reference()).orElseThrow().version()).isEqualTo(1);

        var restarted = replayService(restarted(), new JdbcOfflineReplaySequenceStore(sql, offlineRetentionStore, clock), clock, 20);
        var changed = offlineDraft(fixture, 1, 0, Type.SAVE_DRAFT, first.commandId(), false);
        assertThatThrownBy(() -> restarted.replay(batch(fixture, changed)))
                .isInstanceOfSatisfying(OfflineDraftReplayService.Failure.class,
                        failure -> assertThat(failure.reason()).isEqualTo(OfflineDraftReplayService.Reason.CONFLICT));
        var delete = offlineDraft(fixture, 2, 1, Type.DELETE_DRAFT, UUID.randomUUID(), false);
        var recovered = restarted.replay(batch(fixture, first, delete, later));
        assertThat(recovered.receipts()).extracting(OfflineDraftReplayService.Receipt::draftVersion).containsExactly(1L, 2L, 3L);
        assertThat(recovered.receipts()).extracting(OfflineDraftReplayService.Receipt::replayed).containsExactly(true, false, false);
        assertThat(recovered.receipts().get(1).status()).isEqualTo(AnswerDraft.Status.DELETED);
        assertThat(recovered.cursor().nextSequence()).isEqualTo(4);
        assertThat(recreated().read(ownerId, fixture.attempt().reference()).orElseThrow().version()).isEqualTo(3);
        var after = protectedSnapshot();
        for (var table : List.of("attempt_accepted_response", "attempt_lifecycle_state", "attempt_submission", "attempt_offline_package")) {
            assertThat(after.get(table)).isEqualTo(before.get(table));
        }
        assertThat(offlineEventKinds()).containsExactlyInAnyOrder("ISSUED", "COMMAND_APPLIED",
                "COMMAND_APPLIED", "COMMAND_APPLIED");
    }

    @Test void rollbackAfterRealSequenceInsertDiscardsDraftAndBothReceipts() {
        var fixture = offlineFixture();
        var clock = context.getBean(Clock.class);
        var wrote = new AtomicBoolean();
        var failing = new OfflineReplaySequenceStore() {
            @Override public long next(UUID packageId) { return sequences.next(packageId); }
            @Override public OptionalLong sequenceOf(UUID packageId, UUID id) { return sequences.sequenceOf(packageId, id); }
            @Override public void append(UUID packageId, long sequence, UUID id) {
                sequences.append(packageId, sequence, id);
                wrote.set(true);
                throw new IllegalStateException("Injected failure after sequence insert");
            }
        };
        var first = offlineDraft(fixture, 1, 0, Type.SAVE_DRAFT, UUID.randomUUID(), true);
        var request = batch(fixture, first);
        var before = targetSnapshot();
        assertThatThrownBy(() -> replayService(commands, failing, clock, 20).replay(request))
                .isInstanceOfSatisfying(OfflineDraftReplayService.Failure.class,
                        failure -> assertThat(failure.reason()).isEqualTo(OfflineDraftReplayService.Reason.FAILED));
        assertThat(wrote).isTrue();
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(recreated().read(ownerId, fixture.attempt().reference())).isEmpty();
        assertThat(replayService(commands, sequences, clock, 20).replay(request).receipts())
                .singleElement().satisfies(receipt -> assertThat(receipt.replayed()).isFalse());
    }

    @Test void simultaneousRetriesAtOneSequenceCommitExactlyOneDraft() throws Exception {
        var fixture = offlineFixture();
        var replay = replayService(commands, sequences, context.getBean(Clock.class), 20);
        var command = offlineDraft(fixture, 1, 0, Type.SAVE_DRAFT, UUID.randomUUID(), true);
        var request = batch(fixture, command);
        var workers = Executors.newFixedThreadPool(2);
        var ready = new CyclicBarrier(2);
        Callable<OfflineDraftReplayService.Receipt> submit = () -> {
            authenticate(username);
            try {
                ready.await(15, TimeUnit.SECONDS);
                return replay.replay(request).receipts().get(0);
            } finally { SecurityContextHolder.clearContext(); }
        };
        try {
            var left = workers.submit(submit);
            var right = workers.submit(submit);
            var results = List.of(left.get(30, TimeUnit.SECONDS), right.get(30, TimeUnit.SECONDS));
            assertThat(results).extracting(OfflineDraftReplayService.Receipt::replayed).containsExactlyInAnyOrder(false, true);
            assertThat(results).extracting(OfflineDraftReplayService.Receipt::draftVersion).containsExactly(1L, 1L);
        } finally {
            workers.shutdownNow();
            assertThat(workers.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(recreated().read(ownerId, fixture.attempt().reference()).orElseThrow().version()).isEqualTo(1);
        assertThat(count("attempt_offline_replay_sequence")).isEqualTo(1);
        assertThat(count("attempt_draft_command_result")).isEqualTo(1);
    }

    @Test void ordinaryOnlineReceiptDoesNotSpendAnOfflineSequence() {
        var fixture = offlineFixture();
        var replay = replayService(commands, sequences, context.getBean(Clock.class), 20);
        var onlineId = UUID.randomUUID();
        commands.execute(save(fixture.attempt(), fixture.attempt().start().stateVersion(), 0, onlineId.toString(), true));
        var sameId = offlineDraft(fixture, 1, 0, Type.SAVE_DRAFT, onlineId, true);
        assertThatThrownBy(() -> replay.replay(batch(fixture, sameId)))
                .isInstanceOfSatisfying(OfflineDraftReplayService.Failure.class, failure -> {
                    assertThat(failure.reason()).isEqualTo(OfflineDraftReplayService.Reason.CONFLICT);
                    assertThat(failure.progress().cursor().nextSequence()).isEqualTo(1);
                });
        assertThat(count("attempt_offline_replay_sequence")).isZero();
        var next = offlineDraft(fixture, 1, 1, Type.DELETE_DRAFT, UUID.randomUUID(), false);
        assertThat(replay.replay(batch(fixture, next)).receipts()).singleElement()
                .satisfies(receipt -> assertThat(receipt.status()).isEqualTo(AnswerDraft.Status.DELETED));
    }

    @Test void deniesForeignAndRevokedPackagesAndSharesTheReplayOnlyQuota() {
        var fixture = offlineFixture();
        var clock = context.getBean(Clock.class);
        var props = new AuthRateLimitProperties();
        String testKey = UUID.randomUUID().toString();
        props.setKeySecret(testKey + testKey);
        var firstInstance = replayService(commands, sequences, clock, 2, props);
        var secondInstance = replayService(commands, sequences, clock, 2, props);
        var command = offlineDraft(fixture, 1, 0, Type.SAVE_DRAFT, UUID.randomUUID(), true);
        var request = batch(fixture, command);
        String foreign = "acceptance-foreign-" + UUID.randomUUID().toString().substring(0, 8);
        grant(user(foreign, true), "ATTEMPT_READ", "ATTEMPT_CREATE");
        authenticate(foreign);
        assertThatThrownBy(() -> firstInstance.replay(request)).isInstanceOfSatisfying(OfflineDraftReplayService.Failure.class,
                failure -> { assertThat(failure.reason()).isEqualTo(OfflineDraftReplayService.Reason.UNAVAILABLE);
                    assertThat(failure.progress()).isNull(); });
        authenticate(username);
        assertThat(firstInstance.replay(request).receipts()).hasSize(1);
        packages.revoke(fixture.attempt().start().attemptId(), fixture.packageId());
        assertThatThrownBy(() -> secondInstance.replay(request)).isInstanceOfSatisfying(OfflineDraftReplayService.Failure.class,
                failure -> { assertThat(failure.reason()).isEqualTo(OfflineDraftReplayService.Reason.UNAVAILABLE);
                    assertThat(failure.progress()).isNull(); });
        var throttled = new OfflineDraftReplayService.Request(request.attemptId(), request.packageId(),
                () -> { throw new AssertionError("Throttled request opened its body"); });
        assertThatThrownBy(() -> firstInstance.replay(throttled)).isInstanceOf(uk.gegc.quizmaker.shared.exception.RateLimitExceededException.class);
        assertThat(recreated().read(ownerId, fixture.attempt().reference()).orElseThrow().version()).isEqualTo(1);
    }

    @Test void realHttpReplaySavesOneDraftAndStopsReturningReceiptsWhenAttemptEnds() throws Exception {
        var fixture = offlineFixture();
        var replay = replayService(commands, sequences, context.getBean(Clock.class), 20);
        var body = json.createObjectNode().put("version", 1);
        body.putArray("commands").add(saveDraftJson(fixture, 1));
        try (var validators = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var http = replayHttp(replay, validators.getValidator());
            var first = postReplay(http, fixture, body);
            assertThat(first.getStatus()).isEqualTo(200);
            var result = json.readTree(first.getContentAsByteArray());
            assertThat(result.at("/receipts/0/draftVersion").asInt()).isEqualTo(1);
            assertThat(result.at("/receipts/0/replayed").asBoolean()).isFalse();
            var retry = postReplay(http, fixture, body);
            assertThat(retry.getStatus()).isEqualTo(200);
            assertThat(json.readTree(retry.getContentAsByteArray()).at("/receipts/0/replayed").asBoolean()).isTrue();

            submissions.submit(new AttemptSubmissionService.Command(fixture.attempt().start().attemptId(),
                    fixture.attempt().start().stateVersion(), true, CommandReceipt.Key.from("terminal-after-offline")));
            var terminal = postReplay(http, fixture, body);
            assertThat(terminal.getStatus()).isEqualTo(404);
            assertThat(json.readTree(terminal.getContentAsByteArray()).has("progress")).isFalse();
        }
        assertThat(count("attempt_offline_replay_sequence")).isEqualTo(1);
        assertThat(count("attempt_draft_command_result")).isEqualTo(1);
        assertThat(count("attempt_accepted_response")).isZero();
    }

    @Test void finalReplayComposesWithDraftSequenceAndRecoversTheWholeHttpQueueAfterSubmit() throws Exception {
        var fixture = offlineFixture();
        var properties = replayQuotaProperties();
        var draft = offlineDraft(fixture, 1, 0, Type.SAVE_DRAFT, UUID.randomUUID(), true);
        assertThat(replayService(commands, sequences, clock, 20, properties).replay(batch(fixture, draft)).cursor().nextSequence())
                .isEqualTo(2);
        var start = fixture.attempt().start();
        var answer = queuedAnswer(fixture, 2, true);
        var submit = queuedSubmit(3, start.stateVersion() + 1, true);
        var body = finalQueueJson(answer, submit);
        var payloadReads = new AtomicInteger();
        observer().beforeSql = (statement, connection) -> {
            if (statement.contains("OCTET_LENGTH(protected_payload)")) payloadReads.incrementAndGet();
            if (statement.contains("attempt_offline_replay_sequence"))
                assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("READ-COMMITTED");
        };
        try (var validators = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var http = finalReplayHttp(finalReplay(sequences, 20, properties), validators.getValidator());
            var first = postFinalQueue(http, fixture, body);
            assertThat(first.getStatus()).isEqualTo(200);
            var original = json.readTree(first.getContentAsByteArray());
            assertThat(original.at("/receipts/0/acceptedResponseId").asText()).isNotBlank();
            assertThat(original.at("/receipts/1/submissionId").asText()).isNotBlank();
            assertThat(original.at("/cursor/execution").asText()).isEqualTo("SUBMITTED");
            assertThat(original.at("/cursor/nextSequence").asLong()).isEqualTo(4);
            assertThat(original.at("/cursor/stateVersion").asLong()).isEqualTo(start.stateVersion() + 2);
            assertThat(original.findValues("score")).isEmpty();
            assertThat(original.findValues("response")).isEmpty();

            var before = targetSnapshot();
            var restarted = finalReplayHttp(finalReplay(new JdbcOfflineReplaySequenceStore(sql, offlineRetentionStore, clock), 20, properties), validators.getValidator());
            var retry = postFinalQueue(restarted, fixture, body);
            assertThat(retry.getStatus()).isEqualTo(200);
            var expected = (ObjectNode) original.deepCopy();
            expected.path("receipts").forEach(receipt -> ((ObjectNode) receipt).put("replayed", true));
            assertThat(json.readTree(retry.getContentAsByteArray())).isEqualTo(expected);
            assertThat(payloadReads.get()).isEqualTo(2);

            var changed = finalQueueJson(answer, submit);
            ((ObjectNode) changed.at("/commands/1")).put("completionConfirmed", false);
            var conflict = postFinalQueue(restarted, fixture, changed);
            assertThat(conflict.getStatus()).isEqualTo(409);
            var problem = json.readTree(conflict.getContentAsByteArray());
            assertThat(problem.at("/code").asText()).isEqualTo("CONFLICT");
            assertThat(problem.at("/progress/cursor/execution").asText()).isEqualTo("SUBMITTED");
            assertThat(problem.at("/progress/receipts")).hasSize(1);

            var fresh = postFinalQueue(restarted, fixture, finalQueueJson(queuedSubmit(4, start.stateVersion() + 2, true)));
            assertThat(fresh.getStatus()).isEqualTo(409);
            assertThat(json.readTree(fresh.getContentAsByteArray()).at("/code").asText()).isEqualTo("STALE");
            assertThat(targetSnapshot()).isEqualTo(before);
        } finally { observer().reset(); }
        assertThat(count("attempt_accepted_response")).isEqualTo(1);
        assertThat(count("attempt_submission")).isEqualTo(1);
        assertThat(count("attempt_offline_replay_sequence")).isEqualTo(3);
        assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
    }

    @Test void validatesEntireQueueAndKeepsOnlyCommittedPrefixOnDeniedFinalSubmit() {
        var fixture = offlineFixture();
        var replay = finalReplay(sequences, 20, replayQuotaProperties());
        long startVersion = fixture.attempt().start().stateVersion();
        var answer = queuedAnswer(fixture, 1, true);
        var submit = queuedSubmit(2, startVersion + 1, false);
        var before = targetSnapshot();
        finalReplayRejected(replay, finalBatch(fixture, submit, answer), OfflineFinalReplayService.Reason.INVALID,
                failure -> assertThat(failure.progress()).isNull());
        finalReplayRejected(replay, finalBatch(fixture, answer, queuedSubmit(3, startVersion + 1, true)),
                OfflineFinalReplayService.Reason.SEQUENCE_GAP, failure -> assertThat(failure.progress()).isNull());
        assertThat(targetSnapshot()).isEqualTo(before);

        finalReplayRejected(replay, finalBatch(fixture, answer, submit), OfflineFinalReplayService.Reason.INVALID, failure -> {
            assertThat(failure.progress().receipts()).singleElement().satisfies(r -> assertThat(r.commandId()).isEqualTo(answer.commandId()));
            assertThat(failure.progress().cursor()).isEqualTo(new OfflineFinalReplayService.Progress(2, startVersion + 1, Execution.IN_PROGRESS));
        });
        assertThat(count("attempt_accepted_response")).isEqualTo(1);
        assertThat(count("attempt_submission")).isZero();
        assertThat(count("attempt_finalization_intent")).isZero();
        assertThat(count("attempt_offline_replay_sequence")).isEqualTo(1);
        var confirmed = queuedSubmit(2, startVersion + 1, true);
        assertThat(replay.replay(finalBatch(fixture, answer, confirmed)).receipts())
                .extracting(OfflineFinalReplayService.Receipt::replayed).containsExactly(true, false);
    }

    @Test void terminalWriteAndSequenceRollbackTogetherAfterReachedInsert() {
        var fixture = offlineFixture();
        var properties = replayQuotaProperties();
        var replay = finalReplay(sequences, 20, properties);
        var answer = queuedAnswer(fixture, 1, true);
        long version = replay.replay(finalBatch(fixture, answer)).cursor().stateVersion();
        var submit = queuedSubmit(2, version, true);
        var request = finalBatch(fixture, submit);
        var wrote = new AtomicBoolean();
        var failing = new OfflineReplaySequenceStore() {
            @Override public long next(UUID packageId) { return sequences.next(packageId); }
            @Override public OptionalLong sequenceOf(UUID packageId, UUID id) { return sequences.sequenceOf(packageId, id); }
            @Override public void append(UUID packageId, long sequence, UUID id) {
                sequences.append(packageId, sequence, id);
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_submission", Long.class)).isEqualTo(1);
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_offline_replay_sequence", Long.class)).isEqualTo(2);
                wrote.set(true);
                throw new IllegalStateException("Injected failure after terminal write and sequence insert");
            }
        };
        var before = targetSnapshot();
        finalReplayRejected(finalReplay(failing, 20, properties), request, OfflineFinalReplayService.Reason.FAILED,
                failure -> assertThat(failure.progress()).isNull());
        assertThat(wrote).isTrue();
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(replay.replay(request).receipts()).singleElement().satisfies(r -> assertThat(r.replayed()).isFalse());
        assertThat(count("attempt_submission")).isEqualTo(1);
    }

    @Test void boundSubmitReceiptRequiresRetainedVoluntarySubmissionEvidence() {
        var fixture = offlineFixture();
        var replay = finalReplay(sequences, 20, replayQuotaProperties());
        var start = fixture.attempt().start();
        var request = finalBatch(fixture, queuedSubmit(1, start.stateVersion(), true));
        var original = replay.replay(request);
        assertThat(replay.replay(request).receipts()).singleElement().satisfies(receipt -> {
            assertThat(receipt.replayed()).isTrue();
            assertThat(receipt.resultId()).isEqualTo(original.receipts().get(0).resultId());
        });
        // Simulate inconsistent retained evidence after a proven voluntary submission.
        tx.executeWithoutResult(s -> assertThat(sql.update("""
                UPDATE attempt_submission SET completion_cause='EXPIRY' WHERE attempt_id=UUID_TO_BIN(?)
                """, start.attemptId().toString())).isEqualTo(1));
        var before = targetSnapshot();
        finalReplayRejected(replay, request, OfflineFinalReplayService.Reason.STALE, failure -> {
            assertThat(failure.progress().receipts()).isEmpty();
            assertThat(failure.progress().cursor()).isEqualTo(original.cursor());
        });
        assertThat(targetSnapshot()).isEqualTo(before);
    }

    @Test void freshSubmitWithCorruptAcceptedEvidenceFailsAsServerErrorAndSameQueueCanRetryAfterRepair() throws Exception {
        var fixture = offlineFixture();
        var replay = finalReplay(sequences, 20, replayQuotaProperties());
        var start = fixture.attempt().start();
        var answer = queuedAnswer(fixture, 1, true);
        long version = replay.replay(finalBatch(fixture, answer)).cursor().stateVersion();
        var submit = queuedSubmit(2, version, true);
        var queue = finalQueueJson(submit);
        var savedContract = sql.queryForObject("""
                SELECT response_contract_id FROM attempt_accepted_response WHERE attempt_id=UUID_TO_BIN(?)
                """, String.class, start.attemptId().toString());
        var replaceContract = "UPDATE attempt_accepted_response SET response_contract_id=? WHERE attempt_id=UUID_TO_BIN(?)";
        assertThat(sql.update(replaceContract, "unrecognized-contract", start.attemptId().toString())).isEqualTo(1);

        var online = new AttemptSubmissionService.Command(start.attemptId(), version, true,
                CommandReceipt.Key.from(submit.commandId().toString()));
        assertThatThrownBy(() -> submissions.submit(online)).isInstanceOfSatisfying(
                uk.gegc.quizmaker.features.attempt.domain.model.submission.AttemptSubmissionException.class,
                denied -> assertThat(denied.reason().name()).isEqualTo("CORRUPT"));
        var before = targetSnapshot();
        try (var validators = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var http = finalReplayHttp(replay, validators.getValidator());
            var failed = postFinalQueue(http, fixture, queue);
            assertThat(failed.getStatus()).isEqualTo(503);
            var problem = json.readTree(failed.getContentAsByteArray());
            assertThat(problem.path("code").asText()).isEqualTo("FAILED");
            assertThat(problem.has("progress")).isFalse();
            assertThat(targetSnapshot()).isEqualTo(before);
            assertThat(count("attempt_submission")).isZero();
            assertThat(count("attempt_offline_replay_sequence")).isEqualTo(1);

            assertThat(sql.update(replaceContract, savedContract, start.attemptId().toString())).isEqualTo(1);
            var repaired = postFinalQueue(http, fixture, queue);
            assertThat(repaired.getStatus()).isEqualTo(200);
            var receipt = json.readTree(repaired.getContentAsByteArray()).at("/receipts/0");
            assertThat(receipt.path("commandId").asText()).isEqualTo(submit.commandId().toString());
            assertThat(receipt.path("replayed").asBoolean()).isFalse();
        }
        assertThat(count("attempt_submission")).isEqualTo(1);
        assertThat(count("attempt_offline_replay_sequence")).isEqualTo(2);
    }

    @Test void finalReplayMeasuresOnlyValidatedQueuesOnceEvenWhenFirstCommandStops() {
        var fixture = offlineFixture();
        var replay = finalReplay(sequences, 20, replayQuotaProperties());
        var existing = metrics.find("quizmaker.attempt.offline.final-replay.batch-size").summary();
        long samples = existing == null ? 0 : existing.count();
        double commands = existing == null ? 0 : existing.totalAmount();
        long version = fixture.attempt().start().stateVersion();
        var answer = queuedAnswer(fixture, 2, true);

        finalReplayRejected(replay, finalBatch(fixture, answer, queuedSubmit(3, version, true)),
                OfflineFinalReplayService.Reason.SEQUENCE_GAP, failure -> {
                    assertThat(failure.progress().receipts()).isEmpty();
                    assertThat(failure.progress().cursor().nextSequence()).isEqualTo(1);
                });
        assertThat(count("attempt_accepted_response")).isZero();
        var measured = metrics.get("quizmaker.attempt.offline.final-replay.batch-size").summary();
        assertThat(measured.count()).isEqualTo(samples + 1);
        assertThat(measured.totalAmount()).isEqualTo(commands + 2);

        finalReplayRejected(replay, finalBatch(fixture, answer, queuedSubmit(4, version, true)),
                OfflineFinalReplayService.Reason.SEQUENCE_GAP, failure -> assertThat(failure.progress()).isNull());
        assertThat(measured.count()).isEqualTo(samples + 1);

        assertThat(replay.replay(finalBatch(fixture, queuedAnswer(fixture, 1, true))).receipts()).hasSize(1);
        assertThat(measured.count()).isEqualTo(samples + 2);
        assertThat(measured.totalAmount()).isEqualTo(commands + 3);
    }

    @Test void concurrentOnlineAndOfflineSubmitCommitOnlyOneTerminalOutcome() throws Exception {
        var fixture = offlineFixture();
        var replay = finalReplay(sequences, 20, replayQuotaProperties());
        var start = fixture.attempt().start();
        var request = finalBatch(fixture, queuedSubmit(1, start.stateVersion(), true));
        var online = new AttemptSubmissionService.Command(start.attemptId(), start.stateVersion(), true,
                CommandReceipt.Key.from(UUID.randomUUID().toString()));
        var ready = new CyclicBarrier(2);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var fromBrowser = workers.submit(() -> {
                authenticate(username);
                try {
                    ready.await(15, TimeUnit.SECONDS);
                    submissions.submit(online);
                    return true;
                } catch (uk.gegc.quizmaker.features.attempt.domain.model.submission.AttemptSubmissionException denied) {
                    assertThat(denied.reason().name()).isIn("STALE", "INACTIVE");
                    return false;
                } finally { SecurityContextHolder.clearContext(); }
            });
            var fromQueue = workers.submit(() -> {
                authenticate(username);
                try {
                    ready.await(15, TimeUnit.SECONDS);
                    assertThat(replay.replay(request).cursor().execution()).isEqualTo(Execution.SUBMITTED);
                    return true;
                } catch (OfflineFinalReplayService.Failure failure) {
                    assertThat(failure.reason()).isEqualTo(OfflineFinalReplayService.Reason.STALE);
                    assertThat(failure.progress().cursor().execution()).isEqualTo(Execution.SUBMITTED);
                    return false;
                } finally { SecurityContextHolder.clearContext(); }
            });
            boolean offlineWon = fromQueue.get(30, TimeUnit.SECONDS);
            assertThat(fromBrowser.get(30, TimeUnit.SECONDS)).isNotEqualTo(offlineWon);
            assertThat(count("attempt_offline_replay_sequence")).isEqualTo(offlineWon ? 1 : 0);
            assertThat(count("attempt_submission")).isEqualTo(1);
        } finally {
            workers.shutdownNow();
            assertThat(workers.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void expiredBetweenCommandsStopsAtTheFirstDenialAndExposesNoProgress() {
        var fixture = offlineFixture();
        var previousTime = clock.now;
        var answer = queuedAnswer(fixture, 1, true);
        var submit = queuedSubmit(2, fixture.attempt().start().stateVersion() + 1, true);
        var crossingExpiry = new OfflineReplaySequenceStore() {
            @Override public long next(UUID packageId) { return sequences.next(packageId); }
            @Override public OptionalLong sequenceOf(UUID packageId, UUID id) { return sequences.sequenceOf(packageId, id); }
            @Override public void append(UUID packageId, long sequence, UUID id) {
                sequences.append(packageId, sequence, id);
                clock.now = fixture.expiresAt();
            }
        };
        try {
            finalReplayRejected(finalReplay(crossingExpiry, 20, replayQuotaProperties()), finalBatch(fixture, answer, submit),
                    OfflineFinalReplayService.Reason.EXPIRED, failure -> assertThat(failure.progress()).isNull());
        } finally { clock.now = previousTime; }
        assertThat(count("attempt_offline_replay_sequence")).isEqualTo(1);
        assertThat(count("attempt_accepted_response")).isEqualTo(1);
        assertThat(count("attempt_submission")).isZero();
    }

    @Test void finalReplayRequiresCurrentOwnerAndHasItsOwnDurableAccountQuota() {
        var fixture = offlineFixture();
        var properties = replayQuotaProperties();
        var replay = finalReplay(sequences, 1, properties);
        var secondInstance = finalReplay(sequences, 1, properties);
        var request = finalBatch(fixture, queuedAnswer(fixture, 2, true));
        var foreign = "acceptance-foreign-" + UUID.randomUUID().toString().substring(0, 8);
        grant(user(foreign, true), "ATTEMPT_READ", "ATTEMPT_CREATE");
        authenticate(foreign);
        finalReplayRejected(replay, request, OfflineFinalReplayService.Reason.UNAVAILABLE,
                failure -> assertThat(failure.progress()).isNull());
        assertThat(count("attempt_offline_replay_sequence")).isZero();
        authenticate(username);
        var drafts = replayService(commands, sequences, clock, 1, properties);
        var draft = offlineDraft(fixture, 1, 0, Type.SAVE_DRAFT, UUID.randomUUID(), true);
        assertThat(drafts.replay(batch(fixture, draft)).receipts()).hasSize(1);
        assertThatThrownBy(() -> drafts.replay(batch(fixture, draft)))
                .isInstanceOf(uk.gegc.quizmaker.shared.exception.RateLimitExceededException.class);
        assertThat(replay.replay(request).receipts()).hasSize(1);
        var throttled = new OfflineFinalReplayService.Request(request.attemptId(), request.packageId(),
                () -> { throw new AssertionError("A throttled request opened the body"); });
        assertThatThrownBy(() -> secondInstance.replay(throttled))
                .isInstanceOf(uk.gegc.quizmaker.shared.exception.RateLimitExceededException.class);
        packages.revoke(request.attemptId(), request.packageId());
        finalReplayRejected(finalReplay(sequences, 1, replayQuotaProperties()), request, OfflineFinalReplayService.Reason.UNAVAILABLE,
                failure -> assertThat(failure.progress()).isNull());
        assertThat(count("attempt_accepted_response")).isEqualTo(1);
        assertThat(count("attempt_offline_replay_sequence")).isEqualTo(2);
    }

    private static final List<String> OFFLINE_RESTORE_TABLES = List.of("attempt_offline_package_used",
            "attempt_offline_package", "attempt_offline_replay_sequence", "attempt_offline_security_event",
            "attempt_offline_removal", "attempt_offline_restore_checkpoint", "attempt_offline_restored_security_scope");

    @Test void snapshotBeforeIssuanceRestoresSingleUseFromIndependentHistoryEvenWithoutRemovals() {
        var start = starts.start(command(prepared(), AnswerOrder.AUTHORED, "before-offline-issuance"));
        var request = new OfflinePackageService.Command(start.attemptId(), start.formId(), start.stateVersion(), UUID.randomUUID());
        var limits = new Limits(50, 64_000);
        var snapshot = SCHEMA + "_before_issue";
        var archive = SCHEMA + "_issued";
        try {
            captureOfflineSnapshot(snapshot, OFFLINE_RESTORE_TABLES);
            var issued = packages.issue(request, limits);
            assertThat(packages.issue(request, limits).header()).isEqualTo(issued.header());
            captureOfflineSnapshot(archive, List.of("attempt_offline_package", "attempt_offline_package_used",
                    "attempt_offline_security_event"));
            var archiveSql = archivedOffline(archive);
            assertThat(archiveSql.queryForObject("SELECT COUNT(*) FROM attempt_offline_package_used", Integer.class))
                    .isEqualTo(1);
            var issuance = archivedIssuance(archiveSql, issued.header().packageId());
            var events = new JdbcOfflineRetentionRepository(archiveSql).events(issuance.packageId(), null, 10);
            assertThat(events).extracting(JdbcOfflineRetentionRepository.SecurityEvent::kind).containsExactly("ISSUED");
            restoreOfflineSnapshot(snapshot, OFFLINE_RESTORE_TABLES);
            assertThat(count("attempt_offline_package_used")).isZero();
            assertThat(count("attempt_offline_package")).isZero();
            assertThat(count("attempt_offline_removal")).isZero();

            var installation = new OfflineRetentionTestInstallation();
            var scope = installation.allow(start.attemptId(), ownerId);
            var retention = managedOfflineRetention(installation);
            var managed = managedOfflinePackages(installation);
            var incomplete = recoveryWindow(scope, 0, null);
            installation.windows.put(start.attemptId(), incomplete);
            double failures = restoreFailures();
            offlineFailure(() -> retention.replay(scope, 0), OfflineContractException.Reason.UNAVAILABLE);
            assertThat(restoreFailures()).isEqualTo(failures + 1);
            assertThat(metrics.get("quizmaker.offline.retention").tags("operation", "restore", "outcome", "FAILED")
                    .counter().getId().getTags()).hasSize(2);
            assertThat(count("attempt_offline_restore_checkpoint")).isZero();
            offlineFailure(() -> managed.issue(request, limits), OfflineContractException.Reason.UNAVAILABLE);

            var verified = new OfflineRestoreControl.Window(incomplete.restoreId(), incomplete.snapshotId(),
                    incomplete.lineageId(), incomplete.evidenceId(), scope, 0,
                    new OfflineRestoreControl.Operations(UUID.randomUUID(), Optional.of(issuance), 0, events.size()));
            installation.windows.put(start.attemptId(), verified);
            offlineFailure(() -> retention.replay(scope, 0), OfflineContractException.Reason.UNAVAILABLE);
            assertThat(count("attempt_offline_restore_checkpoint")).isZero();
            installSecurityProof(installation, verified.operations(), events);
            var eventStep = retention.replay(scope, 0);
            assertThat(eventStep.complete()).isFalse();
            assertThat(offlineRetentionStore.events(issuance.packageId(), null, 10)).isEqualTo(events);
            assertThat(retention.replay(scope, eventStep.position()).complete()).isTrue();
            assertThat(retention.replay(scope, 0)).isEqualTo(eventStep);
            assertThat(count("attempt_offline_package_used")).isEqualTo(1);
            assertThat(restoreAuditCount(verified.operations().evidenceId())).isEqualTo(2);
            offlineFailure(() -> managedOfflinePackages(installation).issue(request, limits), OfflineContractException.Reason.EXPIRED);
            assertThat(count("attempt_offline_package")).isZero();
        } finally {
            admin.execute("DROP DATABASE IF EXISTS " + archive);
            admin.execute("DROP DATABASE IF EXISTS " + snapshot);
        }
    }

    @Test void snapshotBeforeDraftRestoresOriginalSequenceWithoutApplyingEitherCommandAgain() {
        var fixture = offlineFixture();
        var start = fixture.attempt().start();
        var packageId = fixture.packageId();
        var snapshot = SCHEMA + "_before_draft";
        var archive = SCHEMA + "_draft_bound";
        var original = offlineDraft(fixture, 1, 0, Type.SAVE_DRAFT, UUID.randomUUID(), true);
        var competing = offlineDraft(fixture, 1, 1, Type.SAVE_DRAFT, UUID.randomUUID(), false);
        var originalRequest = batch(fixture, original);
        var competingRequest = batch(fixture, competing);
        try {
            captureOfflineSnapshot(snapshot, OFFLINE_RESTORE_TABLES);
            var online = replayService(commands, sequences, clock, 20);
            var acknowledged = online.replay(originalRequest).receipts().get(0);
            assertThat(acknowledged.replayed()).isFalse();
            draftReplayFailure(online, competingRequest, OfflineDraftReplayService.Reason.CONFLICT);
            var committed = targetSnapshot();
            var savedDraft = recreated().read(ownerId, fixture.attempt().reference()).orElseThrow();
            assertThat(savedDraft.version()).isEqualTo(1);
            captureOfflineSnapshot(archive, List.of("attempt_offline_package", "attempt_offline_replay_sequence",
                    "attempt_offline_security_event"));
            var archiveSql = archivedOffline(archive);
            var issuance = archivedIssuance(archiveSql, packageId);
            var journal = new JdbcOfflineRetentionRepository(archiveSql);
            var events = journal.events(packageId, null, 10);
            assertThat(events).extracting(JdbcOfflineRetentionRepository.SecurityEvent::kind)
                    .containsExactlyInAnyOrder("ISSUED", "COMMAND_APPLIED");
            UUID boundCommand = journal.sequenceCommand(packageId, 1).orElseThrow();
            assertThat(boundCommand).isEqualTo(original.commandId());
            restoreOfflineSnapshot(snapshot, OFFLINE_RESTORE_TABLES);
            assertThat(count("attempt_offline_removal")).isZero();
            assertThat(count("attempt_offline_replay_sequence")).isZero();
            assertThat(recreated().read(ownerId, fixture.attempt().reference())).contains(savedDraft);

            var installation = new OfflineRetentionTestInstallation();
            var scope = installation.allow(start.attemptId(), ownerId);
            var operations = new OfflineRestoreControl.Operations(UUID.randomUUID(), Optional.of(issuance), 1, events.size());
            var window = recoveryWindow(scope, 0, operations);
            installation.windows.put(start.attemptId(), window);
            var retention = managedOfflineRetention(installation);
            var offline = replayService(managedOfflinePackages(installation), commands, sequences, clock, 20, replayQuotaProperties());
            offlineFailure(() -> retention.replay(scope, 0), OfflineContractException.Reason.UNAVAILABLE);
            draftReplayFailure(offline, competingRequest, OfflineDraftReplayService.Reason.FAILED);
            assertThat(count("attempt_offline_restore_checkpoint")).isZero();
            assertThat(count("attempt_offline_replay_sequence")).isZero();

            installation.readSequence = number -> new OfflineRestoreControl.Sequence(UUID.randomUUID(), packageId, number,
                    boundCommand);
            offlineFailure(() -> retention.replay(scope, 0), OfflineContractException.Reason.UNAVAILABLE);
            assertThat(count("attempt_offline_restore_checkpoint")).isZero();
            installation.readSequence = number -> new OfflineRestoreControl.Sequence(operations.evidenceId(), packageId,
                    number, boundCommand);

            var reachedCheckpoint = new AtomicBoolean();
            observer().beforeSql = (statement, connection) -> {
                if (statement.contains("INSERT INTO attempt_offline_restore_checkpoint")) {
                    assertThat(offlineRetentionStore.sequenceCommand(packageId, 1)).contains(boundCommand);
                    assertThat(restoreAuditCount(operations.evidenceId())).isEqualTo(1);
                    reachedCheckpoint.set(true);
                    throw new SQLException("Injected sequence restore checkpoint failure");
                }
            };
            try { offlineFailure(() -> retention.replay(scope, 0), OfflineContractException.Reason.UNAVAILABLE); }
            finally { observer().reset(); }
            assertThat(reachedCheckpoint).isTrue();
            assertThat(count("attempt_offline_restore_checkpoint")).isZero();
            assertThat(count("attempt_offline_replay_sequence")).isZero();
            assertThat(restoreAuditCount(operations.evidenceId())).isZero();

            var sequenceStep = retention.replay(scope, 0);
            assertThat(sequenceStep.complete()).isFalse();
            assertThat(offlineRetentionStore.sequenceCommand(packageId, 1)).contains(boundCommand);
            draftReplayFailure(offline, originalRequest, OfflineDraftReplayService.Reason.FAILED);
            installSecurityProof(installation, operations, events);
            assertThat(finishOfflineRecovery(retention, scope, sequenceStep.position()).complete()).isTrue();
            assertThat(retention.replay(scope, 0)).isEqualTo(sequenceStep);
            assertThat(restoreAuditCount(operations.evidenceId())).isEqualTo(2);
            draftReplayFailure(offline, competingRequest, OfflineDraftReplayService.Reason.CONFLICT);
            var corrected = offline.replay(originalRequest).receipts().get(0);
            assertThat(corrected.replayed()).isTrue();
            assertThat(corrected).usingRecursiveComparison().ignoringFields("replayed").isEqualTo(acknowledged);
            assertThat(count("attempt_offline_replay_sequence")).isEqualTo(1);
            assertThat(recreated().read(ownerId, fixture.attempt().reference())).contains(savedDraft);
            assertThat(offlineRetentionStore.events(packageId, null, 10)).isEqualTo(events);
            var after = targetSnapshot();
            for (var table : List.of("attempt_command_receipt", "attempt_draft_command_result",
                    "attempt_lifecycle_state")) {
                assertThat(after.get(table)).isEqualTo(committed.get(table));
            }
        } finally {
            admin.execute("DROP DATABASE IF EXISTS " + archive);
            admin.execute("DROP DATABASE IF EXISTS " + snapshot);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void restoreVerifiesIssuanceBeforeEachRemoval(boolean includesMetadataRemoval) {
        Instant originalClock = clock.now;
        var start = starts.start(command(prepared(), AnswerOrder.AUTHORED, "before-corrupt-offline-restore"));
        var limits = new Limits(50, 64_000);
        var issued = packages.issue(new OfflinePackageService.Command(start.attemptId(), start.formId(),
                start.stateVersion(), UUID.randomUUID()), limits);
        UUID packageId = issued.header().packageId();
        UUID damagedForm = UUID.randomUUID();
        var installation = new OfflineRetentionTestInstallation();
        var scope = installation.allow(start.attemptId(), ownerId);
        var retention = managedOfflineRetention(installation);
        var snapshot = SCHEMA + "_before_gc";
        var archive = SCHEMA + "_offline_gc_log";
        try {
            captureOfflineSnapshot(snapshot, OFFLINE_RESTORE_TABLES);
            captureOfflineSnapshot(archive, List.of("attempt_offline_package", "attempt_offline_security_event"));
            clock.now = issued.header().expiresAt();
            var expiry = new OfflineRetentionService.Command(UUID.randomUUID(), scope, new OfflineRetentionService.Target(
                    packageId, 1, OfflineRetentionService.Action.EXPIRE_PAYLOAD, issued.header().expiresAt(), null));
            assertThat(retention.remove(expiry).outcome()).isEqualTo(OfflineRetentionService.Outcome.APPLIED);
            var history = new ArrayList<UUID>();
            history.add(expiry.id());
            if (includesMetadataRemoval) {
                clock.now = clock.now.plus(Duration.ofDays(30));
                var metadata = new OfflineRetentionService.Command(UUID.randomUUID(), scope, new OfflineRetentionService.Target(
                        packageId, 1, OfflineRetentionService.Action.REMOVE_METADATA, issued.header().expiresAt(), null));
                assertThat(retention.remove(metadata).outcome()).isEqualTo(OfflineRetentionService.Outcome.APPLIED);
                history.add(metadata.id());
            }
            sql.execute("CREATE TABLE " + archive + ".attempt_offline_removal LIKE attempt_offline_removal");
            copyOfflineFixtureRows("attempt_offline_removal", archive + ".", "");
            var archiveSql = archivedOffline(archive);
            var journal = new JdbcOfflineRetentionRepository(archiveSql);
            var changes = history.stream().map(id -> journal.change(start.attemptId(), id).orElseThrow()).toList();
            var events = journal.events(packageId, null, 10);
            var issuance = archivedIssuance(archiveSql, packageId);
            var operations = new OfflineRestoreControl.Operations(UUID.randomUUID(), Optional.of(issuance), 0, events.size());
            var window = recoveryWindow(scope, changes.size(), operations);
            installation.windows.put(start.attemptId(), window);
            installation.readEntry = position -> new OfflineRestoreControl.Entry(window.evidenceId(), position,
                    changes.get(Math.toIntExact(position - 1)), false, null);
            installSecurityProof(installation, operations, events);

            restoreOfflineSnapshot(snapshot, OFFLINE_RESTORE_TABLES);
            setOfflineFixtureForm(packageId, damagedForm);
            assertDamagedRestoreLeavesPackageUntouched(retention, window, issued, damagedForm, 0);
            offlineFailure(() -> managedOfflinePackages(installation).verify(start.attemptId(), packageId, limits),
                    OfflineContractException.Reason.UNAVAILABLE);
            assertThat(restoreAuditCount(expiry.id())).isEqualTo(1);

            setOfflineFixtureForm(packageId, issuance.formId());
            var first = retention.replay(scope, 0);
            assertThat(first.outcome()).isEqualTo(OfflineRetentionService.Outcome.APPLIED);
            assertThat(first.position()).isEqualTo(1);
            assertThat(payloadAvailable(start.attemptId())).isFalse();
            long next = first.position();
            if (includesMetadataRemoval) {
                UUID metadataId = history.get(1);
                // Each replay step commits separately. Recheck before the subsequent metadata delete.
                setOfflineFixtureForm(packageId, damagedForm);
                assertDamagedRestoreLeavesPackageUntouched(retention, window, issued, damagedForm, 1);
                assertThat(restoreAuditCount(metadataId)).isEqualTo(1);
                setOfflineFixtureForm(packageId, issuance.formId());
                next = retention.replay(scope, next).position();
            }
            assertThat(finishOfflineRecovery(retention, scope, next).complete()).isTrue();
            assertThat(retention.replay(scope, 0)).isEqualTo(first);
            assertThat(count("attempt_offline_package")).isEqualTo(includesMetadataRemoval ? 0 : 1);
        } finally {
            clock.now = originalClock;
            admin.execute("DROP DATABASE IF EXISTS " + archive);
            admin.execute("DROP DATABASE IF EXISTS " + snapshot);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void restoredSecurityEventsRemainEligibleWithoutPackageMetadata(boolean retiredBeforeRestore) {
        Instant originalClock = clock.now;
        var start = starts.start(command(prepared(), AnswerOrder.AUTHORED, "before-revoked-package"));
        var request = new OfflinePackageService.Command(start.attemptId(), start.formId(), start.stateVersion(), UUID.randomUUID());
        var limits = new Limits(50, 64_000);
        var snapshot = SCHEMA + "_before_revoke";
        var archive = SCHEMA + "_revoke_evidence";
        try {
            captureOfflineSnapshot(snapshot, OFFLINE_RESTORE_TABLES);
            var issued = packages.issue(request, limits);
            UUID packageId = issued.header().packageId();
            clock.now = originalClock.plusSeconds(1);
            packages.revoke(start.attemptId(), packageId);
            var revoked = offlineRetentionStore.events(packageId, null, 10).stream()
                    .filter(event -> event.kind().equals("REVOKED")).findFirst().orElseThrow();
            var issuedEvent = offlineRetentionStore.events(packageId, null, 10).stream()
                    .filter(event -> event.kind().equals("ISSUED")).findFirst().orElseThrow();
            var installation = new OfflineRetentionTestInstallation();
            var scope = installation.allow(start.attemptId(), ownerId);
            var retention = managedOfflineRetention(installation);
            var deadline = revoked.at().plus(Duration.ofDays(90));
            var removeRevoked = securityRemoval(scope, revoked);
            if (retiredBeforeRestore) {
                clock.now = deadline;
                assertThat(retention.remove(removeRevoked).outcome()).isEqualTo(OfflineRetentionService.Outcome.APPLIED);
            }
            captureOfflineSnapshot(archive, List.of("attempt_offline_removal", "attempt_offline_package",
                    "attempt_offline_security_event"));
            var archiveSql = archivedOffline(archive);
            var archiveRepository = new JdbcOfflineRetentionRepository(archiveSql);
            UUID revocationId = UUID.fromString(archiveSql.queryForObject("""
                    SELECT BIN_TO_UUID(operation_id) FROM attempt_offline_removal WHERE action='REVOKE'
                    """, String.class));
            var revocation = archiveRepository.change(start.attemptId(), revocationId).orElseThrow();
            var alreadyRetired = archiveRepository.change(start.attemptId(), removeRevoked.id());
            assertThat(alreadyRetired.isPresent()).isEqualTo(retiredBeforeRestore);
            var events = archiveRepository.events(packageId, null, 10);
            var operations = new OfflineRestoreControl.Operations(UUID.randomUUID(),
                    Optional.of(archivedIssuance(archiveSql, packageId)), 0, events.size());
            restoreOfflineSnapshot(snapshot, OFFLINE_RESTORE_TABLES);
            assertThat(count("attempt_offline_package")).isZero();
            assertThat(count("attempt_offline_package_used")).isZero();
            assertThat(offlineRetentionStore.events(packageId, null, 10)).isEmpty();

            var window = recoveryWindow(scope, retiredBeforeRestore ? 2 : 1, operations);
            installation.windows.put(start.attemptId(), window);
            installation.readEntry = position -> new OfflineRestoreControl.Entry(window.evidenceId(), position,
                    position == 1 ? revocation : alreadyRetired.orElseThrow(), true, null);
            installSecurityProof(installation, operations, events);
            long position = 0;
            long finalStep = window.changes() + operations.retainedEvents();
            while (position < finalStep) {
                var result = retention.replay(scope, position);
                assertThat(result.complete()).isFalse();
                assertThat(result.position()).isEqualTo(++position);
            }
            var reached = new AtomicBoolean();
            observer().beforeSql = (statement, connection) -> {
                if (statement.contains("INSERT INTO attempt_offline_restore_checkpoint")) {
                    assertThat(offlineRetentionStore.restoredSecurityScope(start.attemptId()))
                            .contains(new JdbcOfflineRetentionRepository.RestoredSecurityScope(scope, packageId));
                    reached.set(true);
                    throw new SQLException("Injected restored scope checkpoint failure");
                }
            };
            try { offlineFailure(() -> retention.replay(scope, finalStep), OfflineContractException.Reason.UNAVAILABLE); }
            finally { observer().reset(); }
            assertThat(reached).isTrue();
            assertThat(offlineRetentionStore.restoredSecurityScope(start.attemptId())).isEmpty();
            assertThat(offlineRetentionStore.checkpoint(window.restoreId(), start.attemptId()).orElseThrow().position())
                    .isEqualTo(finalStep);
            assertThat(retention.replay(scope, finalStep).complete()).isTrue();
            assertThat(offlineRetentionStore.events(packageId, null, 10)).isEqualTo(events);
            assertThat(offlineRetentionStore.removedMetadata(scope, packageId)).isFalse();
            offlineFailure(() -> managedOfflinePackages(installation).issue(request, limits), OfflineContractException.Reason.EXPIRED);

            if (!retiredBeforeRestore) {
                clock.now = deadline.minus(1, java.time.temporal.ChronoUnit.MICROS);
                assertThat(retention.remove(removeRevoked).outcome()).isEqualTo(OfflineRetentionService.Outcome.PENDING);
                assertThat(offlineRetentionStore.event(revoked.id())).contains(revoked);
                clock.now = deadline;
                var wrongScope = new OfflineRetentionService.Scope(UUID.randomUUID(), start.attemptId(), ownerId);
                installation.allowed.add(wrongScope);
                assertThat(retention.remove(securityRemoval(wrongScope, revoked)).outcome())
                        .isEqualTo(OfflineRetentionService.Outcome.PENDING);
                assertThat(retention.preview(scope, packageId, null, 10).eligible()).contains(removeRevoked.target());
                assertThat(retention.remove(removeRevoked).outcome()).isEqualTo(OfflineRetentionService.Outcome.APPLIED);
            }
            assertThat(offlineRetentionStore.event(revoked.id())).isEmpty();
            assertThat(offlineRetentionStore.restoredSecurityScope(start.attemptId())).isPresent();
            var removeIssued = securityRemoval(scope, issuedEvent);
            reached.set(false);
            observer().beforeSql = (statement, connection) -> {
                if (statement.contains("INSERT INTO execution_audit_fact")) {
                    assertThat(offlineRetentionStore.event(issuedEvent.id())).isEmpty();
                    assertThat(offlineRetentionStore.restoredSecurityScope(start.attemptId())).isEmpty();
                    reached.set(true);
                    throw new SQLException("Injected restored event cleanup audit failure");
                }
            };
            try { offlineFailure(() -> retention.remove(removeIssued), OfflineContractException.Reason.UNAVAILABLE); }
            finally { observer().reset(); }
            assertThat(reached).isTrue();
            assertThat(offlineRetentionStore.event(issuedEvent.id())).contains(issuedEvent);
            assertThat(offlineRetentionStore.restoredSecurityScope(start.attemptId())).isPresent();
            assertThat(retention.remove(removeIssued).outcome()).isEqualTo(OfflineRetentionService.Outcome.APPLIED);
            assertThat(retention.remove(removeIssued).outcome()).isEqualTo(OfflineRetentionService.Outcome.APPLIED);
            assertThat(retention.replay(scope, finalStep).complete()).isTrue();
            assertThat(offlineRetentionStore.events(packageId, null, 10)).isEmpty();
            assertThat(offlineRetentionStore.restoredSecurityScope(start.attemptId())).isEmpty();
            assertThat(count("attempt_offline_package")).isZero();
            assertThat(count("attempt_offline_package_used")).isEqualTo(1);
        } finally {
            clock.now = originalClock;
            admin.execute("DROP DATABASE IF EXISTS " + archive);
            admin.execute("DROP DATABASE IF EXISTS " + snapshot);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void restoredRevocationUsesCommittedIndependentEvidenceAndPreservesCanonicalAnswer(boolean legacyJournal) throws Exception {
        Instant originalClock = clock.now;
        var fixture = offlineFixture();
        var start = fixture.attempt().start();
        var packageId = fixture.packageId();
        var limits = new Limits(50, 64_000);
        var answer = finalBatch(fixture, queuedAnswer(fixture, 1, true));
        var initialReplay = finalReplay(sequences, 20, replayQuotaProperties());
        assertThat(initialReplay.replay(answer).receipts()).singleElement()
                .satisfies(receipt -> assertThat(receipt.replayed()).isFalse());
        assertThat(initialReplay.replay(answer).receipts()).singleElement()
                .satisfies(receipt -> assertThat(receipt.replayed()).isTrue());
        assertThat(offlineEventKinds()).containsExactlyInAnyOrder("ISSUED", "COMMAND_APPLIED");

        var reissue = new OfflinePackageService.Command(start.attemptId(), start.formId(), start.stateVersion(), UUID.randomUUID());
        var coreBefore = targetSnapshot();
        var snapshot = SCHEMA + "_offline_snapshot";
        var archive = SCHEMA + "_offline_archive";
        var restoredTables = new ArrayList<>(OFFLINE_RESTORE_TABLES);
        restoredTables.addAll(List.of("attempt_accepted_response", "attempt_command_receipt"));
        try {
            captureOfflineSnapshot(snapshot, restoredTables);

            // Capture committed production output via a fresh transaction, then replace the working rows.
            packages.revoke(start.attemptId(), packageId);
            packages.revoke(start.attemptId(), packageId);
            assertThat(offlineEventKinds()).containsExactlyInAnyOrder("ISSUED", "COMMAND_APPLIED", "REVOKED");
            captureOfflineSnapshot(archive, List.of("attempt_offline_removal", "attempt_offline_package",
                    "attempt_offline_security_event", "attempt_offline_replay_sequence"));
            var archiveSql = archivedOffline(archive);
            var journal = new JdbcOfflineRetentionRepository(archiveSql);
            var originalId = UUID.fromString(archiveSql.queryForObject(
                    "SELECT BIN_TO_UUID(operation_id) FROM attempt_offline_removal", String.class));
            var revokedId = UUID.fromString(archiveSql.queryForObject("""
                    SELECT BIN_TO_UUID(event_id) FROM attempt_offline_security_event WHERE kind='REVOKED'
                    """, String.class));
            assertThat(journal.change(start.attemptId(), originalId).orElseThrow().command().target().eventId())
                    .isEqualTo(revokedId);
            if (legacyJournal) {
                // The original V219 writer stored the event separately without its ID on the removal fact.
                archiveSql.update("UPDATE attempt_offline_removal SET event_id=NULL");
            }
            var original = journal.change(start.attemptId(), originalId).orElseThrow();
            var originalEvent = journal.event(revokedId).orElseThrow();
            clock.now = originalClock.plusSeconds(60);
            restoreOfflineSnapshot(snapshot, restoredTables);
            assertThat(count("attempt_offline_removal")).isZero();
            assertThat(payloadAvailable(start.attemptId())).isTrue();
            assertThat(initialReplay.replay(answer).receipts()).singleElement()
                    .satisfies(receipt -> assertThat(receipt.replayed()).isTrue());

            var installation = new OfflineRetentionTestInstallation();
            var scope = installation.allow(start.attemptId(), ownerId);
            var freshPackages = managedOfflinePackages(installation);
            var replayProperties = replayQuotaProperties();
            var freshReplay = new OfflineFinalReplayServiceImpl(freshPackages, responses, submissions, sequences,
                    context.getBean(AuthenticatedSubjectResolver.class),
                    new MySqlAuthRateLimitStore(sql, json, manager, replayProperties, clock),
                    new OfflineFinalReplayProperties(50, 64_000, 20, 60), replayProperties, manager, clock, metrics);
            var retention = managedOfflineRetention(installation);
            var download = new OfflinePackageDownloadServiceImpl(freshPackages, context.getBean(AuthenticatedSubjectResolver.class),
                    new MySqlAuthRateLimitStore(sql, json, manager, replayProperties, clock), metrics,
                    new OfflinePackageDownloadProperties(50, 64_000, 20, 60), replayProperties);
            var http = MockMvcBuilders.standaloneSetup(new OfflinePackageDownloadController(download))
                    .setControllerAdvice(new OfflinePackageDownloadErrorHandler()).build();
            var url = "/api/v2/attempts/{attemptId}/offline-packages/{packageId}";

            installation.unavailable.add(start.attemptId());
            assertThatThrownBy(() -> freshPackages.issue(reissue, limits)).isInstanceOfSatisfying(
                    OfflineContractException.class, failure -> assertThat(failure.reason()).isEqualTo(
                            OfflineContractException.Reason.UNAVAILABLE));
            finalReplayRejected(freshReplay, answer, OfflineFinalReplayService.Reason.FAILED,
                    failure -> assertThat(failure.progress()).isNull());
            var fenced = http.perform(get(url, start.attemptId(), packageId)).andReturn().getResponse();
            assertThat(fenced.getStatus()).isEqualTo(503);
            assertThat(fenced.getContentType()).startsWith("application/problem+json");
            assertThat(fenced.getHeader("QuizMaker-Offline-Manifest-Version")).isNull();
            installation.unavailable.clear();

            var retainedEvents = journal.events(packageId, null, 10);
            var operations = new OfflineRestoreControl.Operations(UUID.randomUUID(),
                    Optional.of(archivedIssuance(archiveSql, packageId)), 1, retainedEvents.size());
            installSecurityProof(installation, operations, retainedEvents);
            var window = recoveryWindow(scope, 1, operations);
            installation.windows.put(start.attemptId(), window);
            assertThatThrownBy(() -> retention.replay(scope, 0)).isInstanceOfSatisfying(
                    OfflineContractException.class, failure -> assertThat(failure.reason()).isEqualTo(
                            OfflineContractException.Reason.UNAVAILABLE));
            assertThat(count("attempt_offline_restore_checkpoint")).isZero();
            installation.readEntry = position -> new OfflineRestoreControl.Entry(UUID.randomUUID(), position,
                    original, false, null);
            assertThatThrownBy(() -> retention.replay(scope, 0)).isInstanceOfSatisfying(
                    OfflineContractException.class, failure -> assertThat(failure.reason()).isEqualTo(
                            OfflineContractException.Reason.UNAVAILABLE));
            assertThat(count("attempt_offline_restore_checkpoint")).isZero();
            assertThat(payloadAvailable(start.attemptId())).isTrue();
            installation.readEntry = position -> {
                assertThat(position).isEqualTo(1);
                return new OfflineRestoreControl.Entry(window.evidenceId(), position, original, false,
                        legacyJournal ? originalEvent.id() : null);
            };
            UUID originalCommand = journal.sequenceCommand(packageId, 1).orElseThrow();
            installation.readSequence = position -> new OfflineRestoreControl.Sequence(operations.evidenceId(),
                    packageId, position, originalCommand);

            // Fail after restoring the revocation and observing its journal, before the checkpoint can commit.
            var reached = new AtomicBoolean();
            observer().beforeSql = (statement, connection) -> {
                if (statement.contains("INSERT INTO attempt_offline_restore_checkpoint")) {
                    assertThat(sql.queryForObject("SELECT payload_available FROM attempt_offline_package", Boolean.class)).isFalse();
                    assertThat(count("attempt_offline_removal")).isEqualTo(1);
                    assertThat(offlineRetentionStore.event(revokedId)).contains(originalEvent);
                    reached.set(true);
                    throw new java.sql.SQLException("Injected recovery checkpoint failure");
                }
            };
            try { assertThatThrownBy(() -> retention.replay(scope, 0)).isInstanceOf(OfflineContractException.class); }
            finally { observer().reset(); }
            assertThat(reached).isTrue();
            assertThat(count("attempt_offline_restore_checkpoint")).isZero();
            assertThat(count("attempt_offline_removal")).isZero();
            assertThat(payloadAvailable(start.attemptId())).isTrue();
            assertThat(offlineRetentionStore.event(revokedId)).isEmpty();

            var applied = retention.replay(scope, 0);
            assertThat(applied.complete()).isFalse();
            assertThat(applied.original()).isEqualTo(OfflineRetentionService.Working.applied(original.removedAt()));
            var sequenceStep = retention.replay(scope, applied.position());
            assertThat(sequenceStep.complete()).isFalse();
            assertThat(finishOfflineRecovery(retention, scope, sequenceStep.position()).complete()).isTrue();
            assertThat(retention.replay(scope, 0)).isEqualTo(applied);
            assertThat(retention.replay(scope, 0)).isEqualTo(applied);
            assertThat(count("attempt_offline_removal")).isEqualTo(1);
            assertThat(count("attempt_offline_package_used")).isEqualTo(1);
            assertThat(offlineRetentionStore.packageState(start.attemptId()).orElseThrow().revokedAt())
                    .isEqualTo(original.removedAt());
            assertThatThrownBy(() -> freshPackages.issue(reissue, limits)).isInstanceOfSatisfying(
                    OfflineContractException.class, failure -> assertThat(failure.reason()).isEqualTo(
                            OfflineContractException.Reason.DENIED));
            finalReplayRejected(freshReplay, answer, OfflineFinalReplayService.Reason.UNAVAILABLE,
                    failure -> assertThat(failure.progress()).isNull());
            var revoked = http.perform(get(url, start.attemptId(), packageId)).andReturn().getResponse();
            assertThat(revoked.getStatus()).isEqualTo(404);
            assertThat(revoked.getContentType()).startsWith("application/problem+json");
            assertThat(revoked.getHeader("QuizMaker-Offline-Manifest-Version")).isNull();
            assertThat(count("attempt_offline_replay_sequence")).isEqualTo(1);
            assertThat(offlineEventKinds()).containsExactlyInAnyOrder("ISSUED", "COMMAND_APPLIED", "REVOKED");
            assertThat(offlineRetentionStore.event(revokedId)).contains(originalEvent);
            clock.now = fixture.expiresAt().plus(Duration.ofDays(30));
            var metadata = retention.preview(scope, packageId, null, 1).eligible().get(0);
            assertThat(metadata.action()).isEqualTo(OfflineRetentionService.Action.REMOVE_METADATA);
            assertThat(retention.remove(new OfflineRetentionService.Command(UUID.randomUUID(), scope, metadata)).outcome())
                    .isEqualTo(OfflineRetentionService.Outcome.APPLIED);
            assertThat(count("attempt_offline_replay_sequence")).isZero();
            assertThat(count("attempt_offline_package_used")).isEqualTo(1);
            assertThat(offlineEventKinds()).containsExactlyInAnyOrder("ISSUED", "COMMAND_APPLIED", "REVOKED");
            var eventDeadline = originalEvent.at().plus(Duration.ofDays(90));
            clock.now = eventDeadline.minus(1, java.time.temporal.ChronoUnit.MICROS);
            assertThat(retention.preview(scope, packageId, null, 10).eligible())
                    .noneMatch(target -> revokedId.equals(target.eventId()));
            clock.now = eventDeadline;
            var eligibleEvent = retention.preview(scope, packageId, null, 10).eligible().stream()
                    .filter(target -> revokedId.equals(target.eventId())).findFirst().orElseThrow();
            assertThat(retention.remove(new OfflineRetentionService.Command(UUID.randomUUID(), scope, eligibleEvent)).outcome())
                    .isEqualTo(OfflineRetentionService.Outcome.APPLIED);
            assertThat(offlineRetentionStore.event(revokedId)).isEmpty();
            assertThat(offlineEventKinds()).containsExactlyInAnyOrder("ISSUED", "COMMAND_APPLIED");
            var after = targetSnapshot();
            for (var table : List.of("attempt_accepted_response", "attempt_command_receipt", "attempt_lifecycle_state")) {
                assertThat(after.get(table)).isEqualTo(coreBefore.get(table));
            }
        } finally {
            clock.now = originalClock;
            admin.execute("DROP DATABASE IF EXISTS " + archive);
            admin.execute("DROP DATABASE IF EXISTS " + snapshot);
        }
    }

    @Test void cleanupSerializesWithReplayAndAnIndependentAttemptOnTheSameRevisionCommits() throws Exception {
        var first = offlineFixture();
        var firstAttempt = first.attempt().start();
        String peerName = "offline-peer-" + UUID.randomUUID();
        UUID peerId = user(peerName, true);
        grant(peerId, "ATTEMPT_READ", "ATTEMPT_CREATE", "QUESTION_UPDATE", "QUESTION_ADMIN");
        authenticate(peerName);
        OfflineFixture peer;
        try { peer = offlineFixture(firstAttempt.quizRevisionId(), "offline-peer"); }
        finally { authenticate(username); }
        var peerAttempt = peer.attempt().start();
        var installation = new OfflineRetentionTestInstallation();
        var scope = installation.allow(firstAttempt.attemptId(), ownerId);
        var guard = new OfflineRetentionGuard(offlineRetentionStore, Optional.of(installation),
                Optional.of(installation), true);
        var atExpiry = Clock.fixed(first.expiresAt(), ZoneOffset.UTC);
        var retention = new OfflineRetentionServiceImpl(offlineRetentionStore, context.getBean(OfflinePackageStore.class),
                lifecycle, Optional.of(installation), Optional.of(installation), guard,
                context.getBean(ExecutionAuditService.class), atExpiry, metrics, manager);
        var target = retention.preview(scope, first.packageId(), null, 1).eligible().get(0);
        var removal = new OfflineRetentionService.Command(UUID.randomUUID(), scope, target);
        var replay = finalReplay(sequences, 20, replayQuotaProperties());

        var cleared = new CountDownLatch(1);
        var replayEnteringLock = new CountDownLatch(1);
        var unlock = new CountDownLatch(1);
        var blockedThread = new AtomicReference<Thread>();
        var pool = Executors.newFixedThreadPool(3);
        observer().beforeSql = (statement, connection) -> {
            if (Thread.currentThread() == blockedThread.get() && statement.contains("FROM attempt_lifecycle_state")
                    && statement.contains("FOR UPDATE")) replayEnteringLock.countDown();
        };
        try {
            var cleanup = pool.submit(() -> tx.execute(status -> {
                var result = retention.remove(removal);
                assertThat(result.outcome()).isEqualTo(OfflineRetentionService.Outcome.APPLIED);
                assertThat(payloadAvailable(firstAttempt.attemptId())).isFalse();
                cleared.countDown();
                awaitOfflineRetentionGate(unlock);
                return result;
            }));
            assertThat(cleared.await(15, TimeUnit.SECONDS)).isTrue();
            assertThat(payloadAvailable(firstAttempt.attemptId())).isTrue();
            var competing = pool.submit(() -> {
                blockedThread.set(Thread.currentThread());
                authenticate(username);
                try {
                    finalReplayRejected(replay, finalBatch(first, queuedAnswer(first, 1, true)),
                            OfflineFinalReplayService.Reason.UNAVAILABLE, failure -> assertThat(failure.progress()).isNull());
                } finally { SecurityContextHolder.clearContext(); }
            });
            // Authentication and identity checks are complete. This replay has reached the shared lock.
            assertThat(replayEnteringLock.await(15, TimeUnit.SECONDS)).isTrue();

            var independent = pool.submit(() -> {
                authenticate(peerName);
                try { return replay.replay(finalBatch(peer, queuedAnswer(peer, 1, true))); }
                finally { SecurityContextHolder.clearContext(); }
            });
            assertThat(independent.get(15, TimeUnit.SECONDS).receipts()).hasSize(1);
            assertThat(sql.queryForObject("""
                    SELECT COUNT(*) FROM attempt_accepted_response WHERE attempt_id=UUID_TO_BIN(?)
                    """, Long.class, peerAttempt.attemptId().toString())).isEqualTo(1);
            assertThat(competing.isDone()).isFalse();
            assertThat(payloadAvailable(firstAttempt.attemptId())).isTrue();
            unlock.countDown();
            assertThat(cleanup.get(15, TimeUnit.SECONDS).removedAt()).isEqualTo(first.expiresAt());
            competing.get(15, TimeUnit.SECONDS);
            assertThat(payloadAvailable(firstAttempt.attemptId())).isFalse();
            assertThat(count("attempt_accepted_response")).isEqualTo(1);
            assertThat(count("attempt_offline_replay_sequence")).isEqualTo(1);
            assertThat(count("attempt_offline_removal")).isEqualTo(1);
        } finally {
            unlock.countDown();
            observer().reset();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
        }
    }

    private boolean payloadAvailable(UUID attempt) {
        return Boolean.TRUE.equals(sql.queryForObject("""
                SELECT payload_available FROM attempt_offline_package WHERE attempt_id=UUID_TO_BIN(?)
                """, Boolean.class, attempt.toString()));
    }

    private static void awaitOfflineRetentionGate(CountDownLatch gate) {
        try {
            assertThat(gate.await(30, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    private OfflinePackageService managedOfflinePackages(OfflineRetentionTestInstallation installation) {
        var guard = new OfflineRetentionGuard(offlineRetentionStore, Optional.of(installation),
                Optional.of(installation), true);
        return new OfflinePackageServiceImpl(context.getBean(AuthenticatedSubjectResolver.class),
                context.getBean(uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository.class),
                lifecycle, access, context.getBean(AttemptReadFactsService.class), context.getBean(PolicySnapshotService.class),
                context.getBean(PracticeLanguageProjection.class), context.getBean(OfflinePackageStore.class),
                guard, context.getBean(OfflinePackageCrypto.class), clock, metrics, manager);
    }

    private OfflineRetentionService managedOfflineRetention(OfflineRetentionTestInstallation installation) {
        var guard = new OfflineRetentionGuard(offlineRetentionStore, Optional.of(installation),
                Optional.of(installation), true);
        return new OfflineRetentionServiceImpl(offlineRetentionStore, context.getBean(OfflinePackageStore.class),
                lifecycle, Optional.of(installation), Optional.of(installation), guard,
                context.getBean(ExecutionAuditService.class), clock, metrics, manager);
    }

    private static OfflineRestoreControl.Window recoveryWindow(OfflineRetentionService.Scope scope, long changes,
            OfflineRestoreControl.Operations operations) {
        return new OfflineRestoreControl.Window(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), scope, changes, operations);
    }

    private static void installSecurityProof(OfflineRetentionTestInstallation installation, OfflineRestoreControl.Operations operations,
            List<JdbcOfflineRetentionRepository.SecurityEvent> events) {
        installation.readSecurity = position -> {
            var event = events.get(Math.toIntExact(position - 1));
            return new OfflineRestoreControl.SecurityEvidence(operations.evidenceId(), position, event.id(),
                    event.packageId(), event.version(), event.kind(), event.at());
        };
    }

    private static OfflineRetentionService.Replay finishOfflineRecovery(OfflineRetentionService retention,
            OfflineRetentionService.Scope scope, long position) {
        for (int steps = 0; steps < 10; steps++) {
            var result = retention.replay(scope, position);
            assertThat(result.outcome()).isEqualTo(OfflineRetentionService.Outcome.APPLIED);
            if (result.complete()) return result;
            assertThat(result.position()).isEqualTo(++position);
        }
        throw new AssertionError("Offline recovery did not complete within the fixture's verified window");
    }

    private static OfflineRetentionService.Command securityRemoval(OfflineRetentionService.Scope scope,
            JdbcOfflineRetentionRepository.SecurityEvent event) {
        return new OfflineRetentionService.Command(UUID.randomUUID(), scope,
                new OfflineRetentionService.Target(event.packageId(), event.version(),
                        OfflineRetentionService.Action.REMOVE_SECURITY, event.at(), event.id()));
    }

    private void setOfflineFixtureForm(UUID packageId, UUID formId) {
        assertThat(sql.update("""
                UPDATE attempt_offline_package SET form_id=UUID_TO_BIN(?) WHERE package_id=UUID_TO_BIN(?)
                """, formId.toString(), packageId.toString())).isEqualTo(1);
    }

    private void assertDamagedRestoreLeavesPackageUntouched(OfflineRetentionService retention, OfflineRestoreControl.Window window,
            OfflinePackageService.Package issued, UUID damagedForm, long position) {
        var touched = new AtomicBoolean();
        observer().beforeSql = (statement, connection) -> {
            if (statement.contains("UPDATE attempt_offline_package SET protected_payload=NULL")
                    || statement.contains("DELETE FROM attempt_offline_package")) touched.set(true);
        };
        try { offlineFailure(() -> retention.replay(window.scope(), position), OfflineContractException.Reason.UNAVAILABLE); }
        finally { observer().reset(); }
        assertThat(touched).isFalse();
        var header = issued.header();
        assertThat(sql.queryForObject("""
                SELECT BIN_TO_UUID(form_id) FROM attempt_offline_package WHERE package_id=UUID_TO_BIN(?)
                """, String.class, header.packageId().toString())).isEqualTo(damagedForm.toString());
        var bytes = sql.queryForObject("""
                SELECT protected_payload FROM attempt_offline_package WHERE package_id=UUID_TO_BIN(?)
                """, (row, index) -> row.getBytes(1), header.packageId().toString());
        assertThat(bytes).isEqualTo(position == 0 ? issued.protectedBytes() : null);
        assertThat(count("attempt_offline_removal")).isEqualTo(position);
        assertThat(offlineRetentionStore.checkpoint(window.restoreId(), header.attemptId())
                .map(JdbcOfflineRetentionRepository.Checkpoint::position).orElse(0L)).isEqualTo(position);
        if (position == 0) assertThat(count("attempt_offline_restore_checkpoint")).isZero();
    }

    private void captureOfflineSnapshot(String catalog, List<String> tables) {
        admin.execute("CREATE DATABASE " + catalog);
        for (var table : tables) sql.execute("CREATE TABLE " + catalog + "." + table + " LIKE " + table);
        tx.executeWithoutResult(status -> tables.forEach(table -> copyOfflineFixtureRows(table, catalog + ".", "")));
    }

    private void restoreOfflineSnapshot(String catalog, List<String> tables) {
        tx.executeWithoutResult(status -> {
            sql.execute("SET FOREIGN_KEY_CHECKS=0");
            try {
                for (var table : tables) {
                    sql.update("DELETE FROM " + table);
                    copyOfflineFixtureRows(table, "", catalog + ".");
                }
            } finally { sql.execute("SET FOREIGN_KEY_CHECKS=1"); }
        });
    }

    private static JdbcTemplate archivedOffline(String catalog) {
        var connection = new DriverManagerDataSource(adminSource.getUrl(), adminSource.getUsername(), adminSource.getPassword());
        connection.setCatalog(catalog);
        return new JdbcTemplate(connection);
    }

    private static OfflineRestoreControl.Issuance archivedIssuance(JdbcTemplate archive, UUID packageId) {
        return archive.queryForObject("""
                SELECT BIN_TO_UUID(package_id) package_id, BIN_TO_UUID(command_id) command_id, BIN_TO_UUID(form_id) form_id,
                       manifest_version, issued_at, expires_at
                FROM attempt_offline_package WHERE package_id=UUID_TO_BIN(?)
                """, (row, index) -> new OfflineRestoreControl.Issuance(UUID.fromString(row.getString("package_id")),
                UUID.fromString(row.getString("command_id")), UUID.fromString(row.getString("form_id")),
                row.getInt("manifest_version"), row.getObject("issued_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                row.getObject("expires_at", LocalDateTime.class).toInstant(ZoneOffset.UTC)), packageId.toString());
    }

    private double restoreFailures() {
        var counter = metrics.find("quizmaker.offline.retention").tags("operation", "restore", "outcome", "FAILED").counter();
        return counter == null ? 0 : counter.count();
    }

    private long restoreAuditCount(UUID correlation) {
        return sql.queryForObject("""
                SELECT COUNT(*) FROM execution_audit_fact
                WHERE correlation_id=UUID_TO_BIN(?) AND operation='ENFORCE_RETENTION'
                """, Long.class, correlation.toString());
    }

    private static void offlineFailure(Runnable operation, OfflineContractException.Reason reason) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(OfflineContractException.class,
                failure -> assertThat(failure.reason()).isEqualTo(reason)).hasNoCause();
    }

    private static void draftReplayFailure(OfflineDraftReplayService replay, OfflineDraftReplayService.Request request,
            OfflineDraftReplayService.Reason reason) {
        assertThatThrownBy(() -> replay.replay(request)).isInstanceOfSatisfying(OfflineDraftReplayService.Failure.class,
                failure -> assertThat(failure.reason()).isEqualTo(reason));
    }

    private void copyOfflineFixtureRows(String table, String destinationPrefix, String sourcePrefix) {
        var columns = sql.queryForList("""
                SELECT column_name FROM information_schema.columns
                WHERE table_schema=DATABASE() AND table_name=? AND generation_expression=''
                ORDER BY ordinal_position
                """, String.class, table);
        String projection = String.join(", ", columns);
        sql.update("INSERT INTO " + destinationPrefix + table + " (" + projection + ") SELECT " + projection
                + " FROM " + sourcePrefix + table);
    }

    private List<String> offlineEventKinds() {
        return sql.queryForList("SELECT kind FROM attempt_offline_security_event", String.class);
    }

    private AuthRateLimitProperties replayQuotaProperties() {
        var properties = new AuthRateLimitProperties();
        var installationKey = UUID.randomUUID().toString();
        properties.setKeySecret(installationKey.repeat(2));
        return properties;
    }

    private OfflineFinalReplayService finalReplay(OfflineReplaySequenceStore storage, int limit, AuthRateLimitProperties properties) {
        return new OfflineFinalReplayServiceImpl(packages, responses, submissions, storage,
                context.getBean(AuthenticatedSubjectResolver.class), new MySqlAuthRateLimitStore(sql, json, manager, properties, clock),
                new OfflineFinalReplayProperties(50, 64_000, limit, 60), properties, manager, clock, metrics);
    }

    private OfflineFinalReplayService.Command queuedAnswer(OfflineFixture fixture, long sequence, boolean value) {
        return new OfflineFinalReplayService.Command(1, sequence, UUID.randomUUID(), fixture.attempt().start().stateVersion(),
                Type.SUBMIT_ANSWER, fixture.attempt().reference().formItemId(), QuestionType.TRUE_FALSE,
                json.createObjectNode().put("answer", value), null);
    }

    private OfflineFinalReplayService.Command queuedSubmit(long sequence, long version, boolean confirmed) {
        return new OfflineFinalReplayService.Command(1, sequence, UUID.randomUUID(), version, Type.SUBMIT_ATTEMPT,
                null, null, null, confirmed);
    }

    private OfflineFinalReplayService.Request finalBatch(OfflineFixture fixture, OfflineFinalReplayService.Command... commands) {
        return new OfflineFinalReplayService.Request(fixture.attempt().start().attemptId(), fixture.packageId(),
                () -> new OfflineFinalReplayService.Batch(1, 1024, List.of(commands)));
    }

    private static void finalReplayRejected(OfflineFinalReplayService replay, OfflineFinalReplayService.Request request,
            OfflineFinalReplayService.Reason reason, java.util.function.Consumer<OfflineFinalReplayService.Failure> check) {
        assertThatThrownBy(() -> replay.replay(request)).isInstanceOfSatisfying(OfflineFinalReplayService.Failure.class, failure -> {
            assertThat(failure.reason()).isEqualTo(reason);
            check.accept(failure);
        });
    }

    private ObjectNode finalQueueJson(OfflineFinalReplayService.Command... commands) {
        var body = json.createObjectNode().put("version", 1);
        var queue = body.putArray("commands");
        for (var command : commands) {
            var value = queue.addObject().put("type", command.type().name()).put("version", command.version())
                    .put("sequence", command.sequence()).put("commandId", command.commandId().toString())
                    .put("expectedStateVersion", command.expectedStateVersion());
            if (command.type() == Type.SUBMIT_ANSWER) {
                value.put("formItemId", command.formItemId().toString());
                value.set("response", ((ObjectNode) command.response().deepCopy()).put("type", command.questionType().name()));
            } else {
                value.put("completionConfirmed", command.completionConfirmed());
            }
        }
        return body;
    }

    private MockMvc finalReplayHttp(OfflineFinalReplayService replay, jakarta.validation.Validator validator) {
        return MockMvcBuilders.standaloneSetup(new OfflineFinalReplayController(replay, json, validator))
                .setControllerAdvice(new OfflineFinalReplayErrorHandler()).build();
    }

    private static MockHttpServletResponse postFinalQueue(MockMvc http, OfflineFixture fixture, ObjectNode body) throws Exception {
        return http.perform(post(OfflineFinalReplayController.PATH, fixture.attempt().start().attemptId(), fixture.packageId())
                .contentType("application/json").content(body.toString())).andReturn().getResponse();
    }

    private Reference reference(AttemptStartService.Result start, ParticipantForm.Item item) {
        return tx.execute(s -> sql.queryForObject("""
                SELECT BIN_TO_UUID(o.question_revision_id) question_id,b.response_contract_id,b.response_contract_version
                FROM attempt_form_item_option_order o JOIN question_revision_contract_bindings b
                ON b.question_revision_id=o.question_revision_id
                WHERE o.form_id=UUID_TO_BIN(?) AND o.item_id=UUID_TO_BIN(?)
                """, (r, n) -> new Reference(start.attemptId(), start.formId(), item.id(),
                UUID.fromString(r.getString("question_id")), new ContractVersion(r.getString("response_contract_id"),
                r.getInt("response_contract_version"))), start.formId().toString(), item.id().toString()));
    }

    private AnswerDraftStore recreated() {
        return new AnswerDraftStoreImpl(new JdbcAnswerDraftRepository(new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(source)),
                lifecycle, context.getBean(QuestionContractRegistry.class), manager, context.getBean(Clock.class), metrics);
    }

    private DraftCommandService.Command save(Fixture f, long state, long version, String key, boolean value) {
        return new DraftCommandService.Command(uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands.Type.SAVE_DRAFT,
                f.start().attemptId(), f.reference().formItemId(), state, version, CommandReceipt.Key.from(key),
                QuestionType.TRUE_FALSE, json.createObjectNode().put("answer", value));
    }
    private DraftCommandService.Command delete(Fixture f, long state, long version, String key) {
        return new DraftCommandService.Command(uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands.Type.DELETE_DRAFT,
                f.start().attemptId(), f.reference().formItemId(), state, version, CommandReceipt.Key.from(key), null, null);
    }
    private DraftCommandService restarted() {
        var jdbc = new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(source);
        return new DraftCommandServiceImpl(context.getBean(AuthenticatedSubjectResolver.class), access,
                context.getBean(AttemptReadFactsService.class), lifecycle, new JdbcAnswerDraftRepository(jdbc), recreated(),
                new CommandReceiptServiceImpl(new JdbcCommandReceiptRepository(jdbc), manager, context.getBean(Clock.class), metrics),
                new JdbcDraftCommandResultRepository(jdbc), context.getBean(ExecutionTraceService.class), manager, metrics, context.getBean(Clock.class), false, false, false);
    }
    private static void commandRejected(java.util.concurrent.Callable<?> action, DraftCommandException.Reason reason) {
        assertThatThrownBy(action::call).isInstanceOfSatisfying(DraftCommandException.class, e -> {
            assertThat(e.reason()).isEqualTo(reason); assertThat(e.getSuppressed()).isEmpty();
        }).hasNoCause();
    }
    private Map<String, List<String>> protectedSnapshot() {
        var result = new TreeMap<>(targetSnapshot());
        for (var table : List.of("attempt_draft_command_result", "attempt_command_receipt", "attempt_trace_event", "attempt_trace_identity", "attempt_trace_stream"))
            result.remove(table);
        return result;
    }

    @Test void realHttpCommandsPersistAndReplayWithoutMockingApplicationCollaborators() throws Exception {
        var f = fixture(); var before = protectedSnapshot();
        var converters = new ArrayList<org.springframework.http.converter.HttpMessageConverter<?>>();
        converters.add(new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter());
        new uk.gegc.quizmaker.features.attempt.api.ResponseAcceptanceJsonConfig().extendMessageConverters(converters);
        var http = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
                new uk.gegc.quizmaker.features.attempt.api.DraftCommandController(commands, json))
                .setControllerAdvice(new uk.gegc.quizmaker.features.attempt.api.DraftCommandErrorHandler())
                .setMessageConverters(converters.toArray(org.springframework.http.converter.HttpMessageConverter[]::new)).build();
        String path = "/api/v2/attempts/" + f.start().attemptId() + "/drafts/" + f.reference().formItemId();
        String body = "{\"expectedStateVersion\":2,\"expectedDraftVersion\":0,\"response\":{\"type\":\"TRUE_FALSE\",\"answer\":true}}";
        var put = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(path)
                .header("Idempotency-Key", "http-save").contentType("application/json").content(body);
        http.perform(put).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.draftVersion").value(1));
        http.perform(put).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.replayed").value(true));
        http.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(path).header("Idempotency-Key", "http-save")
                        .contentType("application/json").content(body.replace("true", "false")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict());
        http.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(path).header("Idempotency-Key", "http-delete")
                        .param("expectedStateVersion", "2").param("expectedDraftVersion", "1"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("DELETED"));
        var committed = targetSnapshot(); SecurityContextHolder.clearContext();
        http.perform(put).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
        authenticate(username);
        assertThat(targetSnapshot()).isEqualTo(committed); assertThat(protectedSnapshot()).isEqualTo(before);
        assertThat(recreated().read(ownerId, f.reference()).orElseThrow().normalizedResponse()).isNull();
    }

    @Test void reachedTransactionalFailureDoesNotLogPrivateDriverOrResponseDiagnostics() {
        var f = fixture(); var reached = new AtomicBoolean();
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(TransactionTemplate.class);
        var oldLevel = logger.getLevel();
        var events = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        events.start(); logger.addAppender(events); logger.setLevel(ch.qos.logback.classic.Level.DEBUG);
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INTO attempt_draft_command_result")) {
                reached.set(true); throw new SQLException("draft-secret-driver-marker", "08006");
            }
        };
        try {
            commandRejected(() -> commands.execute(save(f, 2, 0, "private-receipt-marker", true)), DraftCommandException.Reason.UNAVAILABLE);
            assertThat(reached).isTrue();
            assertThat(events.list).anyMatch(e -> e.getThrowableProxy() != null);
            for (var event : events.list) {
                String diagnostic = event.getFormattedMessage() + (event.getThrowableProxy() == null ? ""
                        : ch.qos.logback.classic.spi.ThrowableProxyUtil.asString(event.getThrowableProxy()));
                assertThat(diagnostic).doesNotContain("draft-secret-driver-marker", "private-receipt-marker", "normalized_response");
            }
        } finally { observer().reset(); logger.detachAppender(events); logger.setLevel(oldLevel); events.stop(); }
        assertThat(count("attempt_answer_draft")).isZero(); assertThat(count("attempt_draft_command_result")).isZero();
    }

    @Test void complianceDraftPreservesDuplicatesAndDurableReplayWithoutConfirmingOrGrading() throws Exception {
        var revision = publish(0, List.of(draft(QuestionType.COMPLIANCE))); binding.bind(quizId, revision);
        var started = starts.start(command(revision, AnswerOrder.AUTHORED, "compliance-draft-start"));
        var item = delivery.read(started.attemptId()).form().items().get(0); var ref = reference(started, item);
        var statement = ((ParticipantContent.Compliance) item.content()).statements().get(0).id().toString();
        var payload = json.createObjectNode(); payload.putArray("selectedStatementIds").add(statement).add(statement);
        var command = new DraftCommandService.Command(uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands.Type.SAVE_DRAFT,
                started.attemptId(), item.id(), 1, 0, CommandReceipt.Key.from("compliance-draft"), QuestionType.COMPLIANCE, payload);
        var result = commands.execute(command); assertThat(result.draftVersion()).isEqualTo(1); assertThat(result.stateVersion()).isEqualTo(1);
        assertThat(restarted().execute(command).replayed()).isTrue();
        var saved = recreated().read(ownerId, ref).orElseThrow();
        assertThat(json.readTree(saved.normalizedResponse()).path("selectedStatementIds")).hasSize(2);
        assertThat(count("attempt_accepted_response")).isZero(); assertThat(count("attempt_submission")).isZero();
        var changed = payload.deepCopy(); changed.withArray("selectedStatementIds").remove(1);
        commandRejected(() -> commands.execute(new DraftCommandService.Command(command.operation(), started.attemptId(), item.id(),
                1, 0, command.key(), QuestionType.COMPLIANCE, changed)), DraftCommandException.Reason.CONFLICT);
        assertThat(recreated().read(ownerId, ref).orElseThrow()).isEqualTo(saved);
    }

    @Test void replayKeepsOriginalAcknowledgementAfterNewerSaveDeleteCompletionAndRestart() {
        var f = fixture(); var protectedBefore = protectedSnapshot();
        var first = save(f, 2, 0, "first", true);
        var ack = commands.execute(first);
        assertThat(ack.draftVersion()).isEqualTo(1); assertThat(ack.stateVersion()).isEqualTo(2);
        assertThat(ack.status()).isEqualTo(AnswerDraft.Status.PRESENT); assertThat(ack.replayed()).isFalse();
        assertThat(restarted().execute(save(f, 2, 1, "second", false)).draftVersion()).isEqualTo(2);
        var beforeReplay = targetSnapshot();
        var replay = restarted().execute(first);
        assertThat(replay).isEqualTo(new DraftCommandService.Result(ack.attemptId(), ack.formItemId(), 2, 1, AnswerDraft.Status.PRESENT, true));
        assertThat(recreated().read(ownerId, f.reference()).orElseThrow().normalizedResponse()).isEqualTo("{\"answer\":false}");
        assertThat(targetSnapshot()).isEqualTo(beforeReplay);
        commandRejected(() -> commands.execute(save(f, 2, 0, "first", false)), DraftCommandException.Reason.CONFLICT);
        commandRejected(() -> commands.execute(delete(f, 2, 0, "first")), DraftCommandException.Reason.CONFLICT);
        var removal = delete(f, 2, 2, "delete");
        assertThat(commands.execute(removal).draftVersion()).isEqualTo(3);
        assertThat(restarted().execute(removal).replayed()).isTrue();
        assertThat(protectedSnapshot()).isEqualTo(protectedBefore);
        submissions.submit(new AttemptSubmissionService.Command(f.start().attemptId(), 2, true, CommandReceipt.Key.from("terminal")));
        var terminal = targetSnapshot();
        assertThat(restarted().execute(first).draftVersion()).isEqualTo(1);
        assertThat(restarted().execute(removal).status()).isEqualTo(AnswerDraft.Status.DELETED);
        commandRejected(() -> commands.execute(save(f, 3, 3, "late-new", true)), DraftCommandException.Reason.INACTIVE);
        assertThat(targetSnapshot()).isEqualTo(terminal);
        assertThat(count("attempt_accepted_response")).isEqualTo(1);
        assertThat(sql.queryForObject("SELECT accepted_count FROM attempt_submission", Integer.class)).isEqualTo(1);
    }

    @Test void deleteNeverSavedItemCommitsTombstoneAndBlocksDelayedFirstSave() {
        var f = fixture(); var before = protectedSnapshot();
        var removal = delete(f, 2, 0, "absent-delete");
        var ack = commands.execute(removal);
        assertThat(ack.draftVersion()).isEqualTo(1); assertThat(ack.status()).isEqualTo(AnswerDraft.Status.DELETED);
        assertThat(restarted().execute(removal).replayed()).isTrue();
        commandRejected(() -> commands.execute(save(f, 2, 0, "delayed-first", true)), DraftCommandException.Reason.CONFLICT);
        assertThat(recreated().read(ownerId, f.reference()).orElseThrow().normalizedResponse()).isNull();
        assertThat(restarted().execute(save(f, 2, 1, "intentional-recreate", true)).draftVersion()).isEqualTo(2);
        commandRejected(() -> commands.execute(delete(f, 2, 1, "stale-delete")), DraftCommandException.Reason.CONFLICT);
        assertThat(protectedSnapshot()).isEqualTo(before);
    }

    @Test void outerRollbackCannotPublishADraftOrItsAcknowledgement() {
        var f = fixture(); var c = save(f, 2, 0, "outer-rollback", true); var before = targetSnapshot(); var reached = new AtomicBoolean();
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            assertThat(commands.execute(c).draftVersion()).isEqualTo(1); reached.set(true);
            throw new IllegalStateException("test outer rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(reached).isTrue(); assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(recreated().read(ownerId, f.reference())).isEmpty();
        assertThat(restarted().execute(c).replayed()).isFalse();
    }

    @Test void receiptExtensionConstraintsAndCorruptMetadataNeverProduceAFalseReplay() {
        var f = fixture(); var c = save(f, 2, 0, "extension", true); commands.execute(c);
        for (String assignment : List.of("draft_version=0", "draft_status='UNKNOWN'")) {
            assertThatThrownBy(() -> tx.executeWithoutResult(s -> sql.update("UPDATE attempt_draft_command_result SET " + assignment)))
                    .isInstanceOfSatisfying(org.springframework.dao.DataAccessException.class, e ->
                            assertThat(e.getMostSpecificCause()).isInstanceOfSatisfying(SQLException.class,
                                    failure -> assertThat(failure.getErrorCode()).isEqualTo(3819)));
        }
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> sql.update("INSERT INTO attempt_draft_command_result SELECT * FROM attempt_draft_command_result")))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        tx.executeWithoutResult(s -> sql.update("UPDATE attempt_draft_command_result SET draft_version=2"));
        var corrupt = targetSnapshot(); commandRejected(() -> restarted().execute(c), DraftCommandException.Reason.CORRUPT);
        assertThat(targetSnapshot()).isEqualTo(corrupt);
        tx.executeWithoutResult(s -> sql.update("UPDATE attempt_draft_command_result SET draft_version=1"));
        assertThat(restarted().execute(c).draftVersion()).isEqualTo(1);
        assertThat(recreated().read(ownerId, f.reference()).orElseThrow().version()).isEqualTo(1);
    }

    @Test void allFiveFamiliesUseRealContractsAndNeverAcceptOrGradeSavedValues() {
        var start = starts.start(command(prepared(), AnswerOrder.SHUFFLED_PER_ATTEMPT, "families"));
        var before = protectedSnapshot();
        for (var item : delivery.read(start.attemptId()).form().items()) {
            var c = new DraftCommandService.Command(uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands.Type.SAVE_DRAFT,
                    start.attemptId(), item.id(), 1, 0, CommandReceipt.Key.from("family-" + item.type()), item.type(), stableInput(item));
            var saved = commands.execute(c);
            assertThat(restarted().execute(c).draftVersion()).isEqualTo(1);
            assertThat(saved.status()).isEqualTo(AnswerDraft.Status.PRESENT);
            assertThat(recreated().read(ownerId, reference(start, item))).isPresent();
        }
        assertThat(count("attempt_answer_draft")).isEqualTo(5);
        assertThat(count("attempt_draft_command_result")).isEqualTo(5);
        assertThat(count("attempt_accepted_response")).isZero(); assertThat(protectedSnapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"unauthenticated", "foreign", "permission", "deleted", "private", "item", "accepted", "invalid", "oversized", "stale"})
    void rejectedRequestsLeaveAllEvidenceAndNewerDraftUnchanged(String variant) {
        var f = fixture(); var original = commands.execute(save(f, 2, 0, "original", true));
        var before = targetSnapshot(); var value = recreated().read(ownerId, f.reference());
        var c = save(f, 2, 1, "denied", false);
        var expected = DraftCommandException.Reason.NOT_FOUND;
        switch (variant) {
            case "unauthenticated" -> { SecurityContextHolder.clearContext(); expected = DraftCommandException.Reason.UNAUTHENTICATED; }
            case "foreign" -> { var name = "foreign-" + UUID.randomUUID(); user(name, true); authenticate(name); }
            case "permission" -> tx.executeWithoutResult(s -> sql.update("""
                    DELETE rp FROM role_permissions rp JOIN user_roles ur ON ur.role_id=rp.role_id
                    JOIN permissions p ON p.permission_id=rp.permission_id WHERE ur.user_id=UUID_TO_BIN(?) AND p.permission_name='ATTEMPT_CREATE'
                    """, ownerId.toString()));
            case "deleted" -> tx.executeWithoutResult(s -> sql.update("UPDATE users SET is_deleted=TRUE WHERE user_id=UUID_TO_BIN(?)", ownerId.toString()));
            case "private" -> tx.executeWithoutResult(s -> sql.update("UPDATE quizzes SET creator_id=UUID_TO_BIN(?) WHERE quiz_id=UUID_TO_BIN(?)", user("other-" + UUID.randomUUID(), true).toString(), quizId.toString()));
            case "item", "accepted" -> {
                var item = variant.equals("item") ? UUID.randomUUID() : delivery.read(f.start().attemptId()).form().items().get(0).id();
                c = new DraftCommandService.Command(c.operation(), c.attemptId(), item, 2, 0, c.key(), c.type(), c.response());
                if (variant.equals("accepted")) expected = DraftCommandException.Reason.INACTIVE;
            }
            case "invalid", "oversized" -> {
                ((ObjectNode)c.response()).put(variant.equals("invalid") ? "answer" : "extra", variant.equals("invalid") ? "true" : "x".repeat(65537));
                expected = DraftCommandException.Reason.INVALID_INPUT;
            }
            case "stale" -> { c = save(f, 1, 1, "stale-state", false); expected = DraftCommandException.Reason.STALE; }
        }
        var rejected = c; commandRejected(() -> commands.execute(rejected), expected);
        authenticate(username);
        if (variant.equals("deleted")) tx.executeWithoutResult(s -> sql.update("UPDATE users SET is_deleted=FALSE WHERE user_id=UUID_TO_BIN(?)", ownerId.toString()));
        if (variant.equals("private")) tx.executeWithoutResult(s -> sql.update("UPDATE quizzes SET creator_id=UUID_TO_BIN(?) WHERE quiz_id=UUID_TO_BIN(?)", ownerId.toString(), quizId.toString()));
        if (variant.equals("permission")) grant(ownerId, "ATTEMPT_CREATE");
        assertThat(recreated().read(ownerId, f.reference())).isEqualTo(value);
        assertThat(targetSnapshot()).isEqualTo(before);
        assertThat(commands.execute(save(f, 2, original.draftVersion(), "permitted-control", false)).draftVersion()).isEqualTo(2);
    }

    @Test void startOptInIsExplicitAuthorizedImmutableAndPartOfCommandIdentity() {
        var base = command(prepared(), AnswerOrder.AUTHORED, "opt-in");
        var disabled = new AttemptStartService.Command(base.version(), base.quizId(), base.content(), base.publicationVersion(), base.key(),
                base.preset(), base.context(), base.legacyMode(), base.answerOrder());
        var started = starts.start(disabled);
        var item = delivery.read(started.attemptId()).form().items().get(2);
        var denied = new Fixture(started, reference(started, item)); var before = targetSnapshot();
        commandRejected(() -> commands.execute(save(denied, 1, 0, "disabled", true)), DraftCommandException.Reason.INACTIVE);
        assertThatThrownBy(() -> starts.start(base)).isInstanceOf(uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.class);
        assertThat(targetSnapshot()).isEqualTo(before);
        quizId = newQuiz();
        var enabled = fixture();
        assertThat(commands.execute(save(enabled, 2, 0, "enabled", true)).draftVersion()).isEqualTo(1);
        var existing = context.getBean(PolicySnapshotService.class).readCurrent(ownerId, sql.queryForObject(
                "SELECT BIN_TO_UUID(policy_snapshot_id) FROM attempt_trace_stream WHERE attempt_id=UUID_TO_BIN(?)", UUID.class, started.attemptId().toString()));
        assertThat(existing.resolution().policy().submission().draftsEnabled()).isFalse();
    }

    @ParameterizedTest @CsvSource({"2,create", "2,delete-save", "2,absent-delete", "2,identical"})
    void independentWritersHaveAPermittedWinnerAndStableReplay(int isolation, String variant) throws Exception {
        var f = fixture();
        long version = variant.equals("delete-save") ? commands.execute(save(f, 2, 0, "seed", true)).draftVersion() : 0;
        var before = protectedSnapshot(); var gate = new CyclicBarrier(2); var workers = Executors.newFixedThreadPool(2);
        try {
            var jobs = new ArrayList<Future<Object>>();
            for (int n = 0; n < 2; n++) {
                int index = n;
                jobs.add(workers.submit(() -> {
                    authenticate(username);
                    var transaction = new TransactionTemplate(manager); transaction.setIsolationLevel(isolation);
                    try { return transaction.execute(s -> {
                        try { gate.await(10, TimeUnit.SECONDS); } catch (Exception failure) { throw new AssertionError(failure); }
                        String key = variant.equals("identical") ? "same" : "worker-" + index;
                        return commands.execute((variant.equals("delete-save") && index == 0) || variant.equals("absent-delete")
                                ? delete(f, 2, version, key) : save(f, 2, version, key, variant.equals("identical") || index == 0));
                    }); } catch (DraftCommandException e) { return e.reason(); }
                    finally { SecurityContextHolder.clearContext(); }
                }));
            }
            var outcomes = List.of(jobs.get(0).get(30, TimeUnit.SECONDS), jobs.get(1).get(30, TimeUnit.SECONDS));
            assertThat(outcomes.stream().filter(DraftCommandService.Result.class::isInstance)).hasSize(variant.equals("identical") ? 2 : 1);
            if (!variant.equals("identical")) assertThat(outcomes.stream().filter(DraftCommandException.Reason.CONFLICT::equals)).hasSize(1);
            else assertThat(outcomes.stream().map(DraftCommandService.Result.class::cast).filter(DraftCommandService.Result::replayed)).hasSize(1);
            assertThat(recreated().read(ownerId, f.reference()).orElseThrow().version()).isEqualTo(version + 1);
            assertThat(count("attempt_draft_command_result")).isEqualTo(variant.equals("delete-save") ? 2 : 1);
            assertThat(protectedSnapshot()).isEqualTo(before);
        } finally { workers.shutdownNow(); }
    }

    @ParameterizedTest @CsvSource({"save,draft", "save,result", "save,trace", "save,receipt", "delete,draft", "delete,result", "delete,trace", "delete,receipt"})
    void reachedFailureRollsBackDraftResultTraceAndReceiptThenRetryCommitsOnce(String operation, String checkpoint) {
        var f = fixture(); commands.execute(save(f, 2, 0, "seed", true));
        var before = targetSnapshot(); var value = recreated().read(ownerId, f.reference()); var reached = new AtomicBoolean();
        var c = operation.equals("delete") ? delete(f, 2, 1, "failed") : save(f, 2, 1, "failed", false);
        observer().afterSql = (statement, connection) -> {
            if (statement.contains(switch (checkpoint) {
                case "draft" -> "UPDATE attempt_answer_draft"; case "result" -> "INTO attempt_draft_command_result";
                case "trace" -> "INTO attempt_trace_event"; default -> "UPDATE attempt_command_receipt";
            })) { reached.set(true); throw new SQLException("private-draft-transaction-marker", "08006"); }
        };
        commandRejected(() -> commands.execute(c), DraftCommandException.Reason.UNAVAILABLE);
        observer().reset(); assertThat(reached).isTrue();
        assertThat(targetSnapshot()).isEqualTo(before); assertThat(recreated().read(ownerId, f.reference())).isEqualTo(value);
        assertThat(restarted().execute(c).draftVersion()).isEqualTo(2);
        assertThat(restarted().execute(c).replayed()).isTrue();
        assertThat(count("attempt_draft_command_result")).isEqualTo(2);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void unknownCommitIsReconciledFromDurableReceiptAfterServiceRestart(boolean committed) {
        var f = fixture(); var c = save(f, 2, 0, "unknown", true);
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INTO attempt_draft_command_result") && reached.compareAndSet(false, true)) {
                if (committed) observer().failAfterCommit.set(true); else observer().failBeforeCommit.set(true);
            }
        };
        commandRejected(() -> commands.execute(c), DraftCommandException.Reason.UNKNOWN_OUTCOME);
        observer().reset(); assertThat(reached).isTrue();
        assertThat(count("attempt_answer_draft")).isEqualTo(committed ? 1 : 0);
        var retry = restarted().execute(c);
        assertThat(retry.replayed()).isEqualTo(committed); assertThat(retry.draftVersion()).isEqualTo(1);
        assertThat(count("attempt_draft_command_result")).isEqualTo(1);
        assertThat(restarted().execute(c).replayed()).isTrue();
    }

    @Test void commandReadQueriesAreBoundedAcrossMultipleAttemptsAndGrowingForms() {
        var totals = new ArrayList<Integer>();
        var deleteTotals = new ArrayList<Integer>();
        for (int size : List.of(1, 20)) {
            var fixtures = new ArrayList<Fixture>();
            for (int parent = 0; parent < 3; parent++) {
                quizId = newQuiz();
                var revision = publish(0, IntStream.range(0, size).mapToObj(i -> draft(QuestionType.TRUE_FALSE)).toList());
                binding.bind(quizId, revision);
                var start = starts.start(command(revision, AnswerOrder.AUTHORED, "bounded-" + size + "-" + parent));
                fixtures.add(new Fixture(start, reference(start, delivery.read(start.attemptId()).form().items().get(0))));
            }
            observer().reset();
            for (int i = 0; i < fixtures.size(); i++) commands.execute(save(fixtures.get(i), 1, 0, "bounded-save-" + size + "-" + i, true));
            totals.add(observer().selects.size());
            observer().reset();
            for (int i = 0; i < fixtures.size(); i++) commands.execute(delete(fixtures.get(i), 1, 1, "bounded-delete-" + size + "-" + i));
            deleteTotals.add(observer().selects.size());
        }
        assertThat(totals.get(0)).isPositive(); assertThat(totals.get(1)).isEqualTo(totals.get(0));
        assertThat(deleteTotals.get(0)).isPositive(); assertThat(deleteTotals.get(1)).isEqualTo(deleteTotals.get(0));
        System.out.println("Draft command SQL for three attempts, 1/20 questions: save=" + totals + ", delete=" + deleteTotals);
    }
    private static void assertRejected(java.util.concurrent.Callable<?> call, AnswerDraftException.Reason reason) {
        assertThatThrownBy(call::call).isInstanceOfSatisfying(AnswerDraftException.class,
                e -> { assertThat(e.reason()).isEqualTo(reason); assertThat(e.getSuppressed()).isEmpty(); }).hasNoCause();
    }

    private long count(String table) { return tx.execute(s -> sql.queryForObject("SELECT COUNT(*) FROM " + table, Long.class)); }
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

    private Map<String, List<String>> targetSnapshot() {
        return tx.execute(status -> {
            Map<String, List<String>> result = new TreeMap<>();
            TARGET_TABLES.stream().filter(t -> !t.equals("attempt_answer_draft")).forEach(table -> result.put(table, sql.queryForList("SELECT * FROM " + table).stream().map(row -> {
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
                BuiltInPracticePreset.REFERENCE, LegacyPracticeRequest.LaunchContext.ORDINARY, "ALL_AT_ONCE", order, true);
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
