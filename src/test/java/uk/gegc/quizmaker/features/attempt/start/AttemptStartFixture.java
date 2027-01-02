package uk.gegc.quizmaker.features.attempt.start;

import org.junit.jupiter.api.extension.RegisterExtension;
import uk.gegc.quizmaker.shared.testing.DatabaseTestTiming;
import uk.gegc.quizmaker.shared.testing.DatabaseTestTiming.ExamStep;
import uk.gegc.quizmaker.features.attempt.support.AttemptQuestionBank;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLException;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;
import uk.gegc.quizmaker.features.certificate.application.CertificateCorrectionAuthority;
import uk.gegc.quizmaker.features.certificate.application.CertificateLifecycleService;
import uk.gegc.quizmaker.features.certificate.application.impl.CertificateLifecycleServiceImpl;
import uk.gegc.quizmaker.features.certificate.domain.repository.CertificateLifecycleRepository;
import uk.gegc.quizmaker.features.certificate.infra.JdbcCertificateLifecycleRepository;
import uk.gegc.quizmaker.features.result.domain.repository.ResultSelectionRepository;
import uk.gegc.quizmaker.features.assignment.application.AssignmentAccommodationService;
import uk.gegc.quizmaker.features.assignment.application.impl.AssignmentAccommodationServiceImpl;
import uk.gegc.quizmaker.features.assignment.infra.repository.JdbcAssignmentAccommodationRepository;
import uk.gegc.quizmaker.features.attempt.application.impl.AccommodationOverlayResolverImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.FormalExamAccommodation;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;
import uk.gegc.quizmaker.features.assignment.application.*;
import uk.gegc.quizmaker.features.assignment.application.impl.AssignmentAdministrationServiceImpl;
import uk.gegc.quizmaker.features.assignment.application.impl.AssignmentEligibilityServiceImpl;
import uk.gegc.quizmaker.features.assignment.application.impl.AssignmentPublicationServiceImpl;
import uk.gegc.quizmaker.features.assignment.application.impl.AssignmentStartContextServiceImpl;
import uk.gegc.quizmaker.features.assignment.application.impl.AssignmentStopServiceImpl;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Scope;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Binding;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Verification;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAdministration;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentStop;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy;
import uk.gegc.quizmaker.features.assignment.infra.repository.JdbcAssignmentAdministrationRepository;
import uk.gegc.quizmaker.features.assignment.infra.repository.JdbcAssignmentCapacityRepository;
import uk.gegc.quizmaker.features.assignment.infra.repository.JdbcAssignmentPublicationRepository;
import uk.gegc.quizmaker.features.assignment.infra.repository.JdbcAssignmentStopRepository;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.application.impl.ExecutionAuditServiceImpl;
import uk.gegc.quizmaker.features.attempt.audit.infra.JdbcExecutionAuditRepository;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.application.FixedFormMaterializer;
import uk.gegc.quizmaker.features.attempt.application.impl.*;
import uk.gegc.quizmaker.features.attempt.application.impl.FixedFormMaterializerImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.FormOptionOrderServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.QuestionSelectionServiceImpl;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException;
import uk.gegc.quizmaker.features.attempt.domain.repository.FixedFormRepository;
import uk.gegc.quizmaker.features.attempt.infra.selection.HmacSelectionSeedSource;
import uk.gegc.quizmaker.features.attempt.infra.repository.*;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcFixedFormRepository;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcFormOptionOrderRepository;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageCrypto;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageKeys;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageStore;
import uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository;
import uk.gegc.quizmaker.features.attempt.infra.offline.AesGcmOfflinePackageCrypto;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;
import uk.gegc.quizmaker.features.category.domain.model.Category;
import uk.gegc.quizmaker.features.category.domain.repository.CategoryRepository;
import uk.gegc.quizmaker.features.documentProcess.infra.repository.JdbcDocumentTextSelection;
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
import uk.gegc.quizmaker.features.quiz.application.impl.QuizCaseContentServiceImpl;
import uk.gegc.quizmaker.features.quiz.application.impl.QuizRevisionPublicationServiceImpl;
import uk.gegc.quizmaker.features.quiz.domain.model.*;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication.Command;
import uk.gegc.quizmaker.features.quiz.domain.repository.*;
import uk.gegc.quizmaker.features.quiz.infra.publication.PublicationContent;
import uk.gegc.quizmaker.features.quiz.infra.repository.*;
import uk.gegc.quizmaker.features.result.application.impl.ReleaseConfigurationReaderImpl;
import uk.gegc.quizmaker.features.result.application.AutomaticResultService;
import uk.gegc.quizmaker.features.result.application.ParticipantResultService;
import uk.gegc.quizmaker.features.result.application.ScheduledResultReleaseService;
import uk.gegc.quizmaker.features.result.application.impl.AutomaticResultServiceImpl;
import uk.gegc.quizmaker.features.result.application.impl.ParticipantResultServiceImpl;
import uk.gegc.quizmaker.features.result.application.impl.ResultDisclosureServiceImpl;
import uk.gegc.quizmaker.features.result.application.impl.ScheduledResultReleaseServiceImpl;
import uk.gegc.quizmaker.features.result.application.ReleaseConfigurationService.Publication;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfiguration;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfiguration.ScheduleInput;
import uk.gegc.quizmaker.features.result.infra.release.ReleaseConfigurationFormat;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcReleaseConfigurationRepository;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcAutomaticResultRepository;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcResultReleaseRepository;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcScheduledReleaseRepository;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcResultNotificationEventRepository;
import uk.gegc.quizmaker.features.user.application.impl.AuthenticatedUserLookupImpl;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.shared.security.AppPermissionEvaluator;
import uk.gegc.quizmaker.shared.security.MembershipResolver;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import static org.assertj.core.api.Assertions.*;

/** Real publication and five-family bindings feed the real atomic start. Only external storage is fake. */
@Tag("db-serial")
@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test-mysql")
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=none", "spring.flyway.enabled=true",
        "quizmaker.attempts.practice-feedback-enabled=true", "quizmaker.attempts.participant-view-enabled=true",
        "quizmaker.attempts.accommodation-api-enabled=true"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import({uk.gegc.quizmaker.features.attempt.support.PracticeLanguageTestConfig.class,
        AttemptExpiryServiceImpl.class, AttemptExpiryFactsServiceImpl.class, JdbcAttemptExpiryRepository.class,
        SectionProgressServiceImpl.class, JdbcSectionProgressRepository.class, JdbcSectionTimingRepository.class,
        JdbcStructuredFormRepository.class, JdbcSectionExecutionPolicyRepository.class,
        OfflinePackageServiceImpl.class, JdbcOfflinePackageStore.class, AesGcmOfflinePackageCrypto.class,
        OfflineRetentionGuard.class, JdbcOfflineRetentionRepository.class,
        AttemptReadFactsServiceImpl.class, AttemptAccessServiceImpl.class, JdbcAttemptAccessRepository.class,
        AccommodationInspectionServiceImpl.class, JdbcAccommodationInspectionRepository.class,
        ParticipantAttemptViewServiceImpl.class, JdbcAttemptViewRouteRepository.class,
        InitialParticipantViewDisclosureReader.class, InitialParticipantViewMediaReader.class,
        ResponseAcceptanceServiceImpl.class, PracticeFeedback.class, PracticeHintServiceImpl.class,
        uk.gegc.quizmaker.features.attempt.infra.repository.JdbcPracticeFeedbackRepository.class,
        JdbcAcceptedResponseRepository.class, JdbcBranchingRepository.class,
        uk.gegc.quizmaker.features.attempt.infra.repository.JdbcNavigationRepository.class, QuizRevisionPublicationServiceImpl.class, JdbcQuizPublicationRepository.class, JdbcQuizRevisionRepository.class,
        JdbcQuestionSourceScopeRepository.class, PublicationContent.class, RetainedImageServiceImpl.class,
        AppPermissionEvaluator.class, QuestionHandlerFactory.class,
        McqSingleHandler.class, McqMultiHandler.class, TrueFalseHandler.class, FillGapHandler.class, OrderingHandler.class,
        HotspotHandler.class, OpenQuestionHandler.class, MatchingHandler.class, ComplianceHandler.class,
        QuestionContractRegistryImpl.class, QuestionRevisionContractServiceImpl.class, JdbcQuestionContractBindingRepository.class,
        PublishedQuestionContractServiceImpl.class, BaselineQuestionContractConfig.class,
        FixedFormMaterializerImpl.class, FormOptionOrderServiceImpl.class,
        JdbcFixedFormRepository.class, JdbcFormOptionOrderRepository.class,
        uk.gegc.quizmaker.features.attempt.infra.repository.JdbcUngradedActivityRepository.class, AttemptStartServiceImpl.class, uk.gegc.quizmaker.features.attempt.application.impl.AttemptTimingServiceImpl.class, uk.gegc.quizmaker.features.attempt.infra.repository.JdbcAttemptTimingRepository.class, AttemptAllowanceServiceImpl.class, JdbcAttemptAllowanceRepository.class, RetakeEligibilityServiceImpl.class, PublicationAttemptEntryReader.class, QuizPracticeSourceServiceImpl.class, JdbcQuizPracticeSourceRepository.class,
        AuthenticatedSubjectResolverImpl.class, AuthenticatedUserLookupImpl.class,
        AttemptPresetServiceImpl.class, AttemptPolicyResolverImpl.class, PolicySnapshotServiceImpl.class,
        JdbcPolicySnapshotRepository.class, QuestionSelectionServiceImpl.class,
        uk.gegc.quizmaker.features.attempt.infra.selection.HmacSelectionSeedSource.class,
        AttemptSubjectServiceImpl.class, JdbcAttemptSubjectRepository.class,
        AttemptLifecycleServiceImpl.class, JdbcLifecycleStateRepository.class,
        ExecutionTraceServiceImpl.class, JdbcExecutionTraceRepository.class,
        CommandReceiptServiceImpl.class, JdbcCommandReceiptRepository.class,
        AssignmentEligibilityServiceImpl.class, AssignmentStartContextServiceImpl.class,
        AssignmentAccommodationServiceImpl.class, JdbcAssignmentAccommodationRepository.class,
        uk.gegc.quizmaker.features.assignment.application.impl.AccommodationRecoveryGuardImpl.class,
        uk.gegc.quizmaker.features.assignment.infra.repository.JdbcAccommodationRetentionRepository.class,
        AccommodationOverlayResolverImpl.class, FormalExamAccommodation.class, AuthRateLimitProperties.class,
        AssignmentPublicationServiceImpl.class, JdbcAssignmentPublicationRepository.class, JdbcAssignmentCapacityRepository.class,
        ReleaseConfigurationReaderImpl.class, JdbcReleaseConfigurationRepository.class,
        AssignmentAdministrationServiceImpl.class, JdbcAssignmentAdministrationRepository.class,
        AssignmentStopServiceImpl.class, JdbcAssignmentStopRepository.class, AttemptSubmissionServiceImpl.class,
        AttemptTerminalSubmissionImpl.class, AcceptedSubmissionResponseFinalizer.class, JdbcAttemptSubmissionRepository.class,
        AttemptDeliveryServiceImpl.class, NavigationServiceImpl.class, QuizCaseContentServiceImpl.class,
        JdbcQuizCaseContentRepository.class, JdbcDocumentTextSelection.class, SubmittedAttemptSourceImpl.class, JdbcSubmittedAttemptRepository.class,
        AutomaticResultServiceImpl.class, JdbcAutomaticResultRepository.class, ParticipantResultServiceImpl.class,
        ResultDisclosureServiceImpl.class, JdbcResultReleaseRepository.class, ScheduledResultReleaseServiceImpl.class,
        JdbcScheduledReleaseRepository.class, JdbcResultNotificationEventRepository.class,
        uk.gegc.quizmaker.features.result.application.impl.ManualResultReleaseServiceImpl.class,
        uk.gegc.quizmaker.features.result.infra.repository.JdbcManualResultReleaseRepository.class,
        uk.gegc.quizmaker.features.certificate.application.impl.CertificateIssuanceServiceImpl.class,
        uk.gegc.quizmaker.features.certificate.infra.JdbcCertificateIssuanceRepository.class,
        CertificateLifecycleServiceImpl.class, JdbcCertificateLifecycleRepository.class,
        AttemptStartFixture.CorrectionAuthorityFixture.class,
        uk.gegc.quizmaker.features.attempt.application.impl.FormalExamOpportunityServiceImpl.class,
        uk.gegc.quizmaker.features.attempt.infra.repository.JdbcFormalExamOpportunityRepository.class,
        uk.gegc.quizmaker.features.result.application.impl.ResultSelectionServiceImpl.class,
        uk.gegc.quizmaker.features.result.infra.repository.JdbcResultSelectionRepository.class,
        JdbcAnswerDraftRepository.class,
        ExecutionAuditServiceImpl.class, JdbcExecutionAuditRepository.class,
        AttemptStartFixture.Config.class})
abstract class AttemptStartFixture {
    @RegisterExtension static final DatabaseTestTiming phases = new DatabaseTestTiming();

    static String schema;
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
        schema = "attempt_start_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE " + schema + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        schemaCreated = true;
        p.add("spring.datasource.url", () -> base + schema + options);
        p.add("spring.datasource.username", () -> user); p.add("spring.datasource.password", () -> password);
    }
    @BeforeAll static void createAssignmentAuthorityFixture(@Autowired JdbcTemplate sql) {
        sql.execute("""
                CREATE TABLE inspection_test_permission (
                    attempt_id BINARY(16) PRIMARY KEY, actor_id BINARY(16) NOT NULL, participant_id BINARY(16) NOT NULL,
                    publication_id BINARY(16) NOT NULL, organization_id BINARY(16)
                ) ENGINE=InnoDB
                """);
        sql.execute("""
                CREATE TABLE assignment_start_test_access (
                    assignment_id BINARY(16) NOT NULL, publication_id BINARY(16) NOT NULL,
                    revision_id BINARY(16) NOT NULL, owner_id BINARY(16) NOT NULL,
                    participant_id BINARY(16) NOT NULL, organization_id BINARY(16),
                    can_start BOOLEAN NOT NULL, visible BOOLEAN NOT NULL, member BOOLEAN NOT NULL,
                    PRIMARY KEY (publication_id, participant_id)
                ) ENGINE=InnoDB
                """);
        sql.execute("""
                CREATE TABLE assignment_stop_test_membership (
                    organization_id BINARY(16) NOT NULL,
                    user_id BINARY(16) NOT NULL,
                    PRIMARY KEY (organization_id,user_id)
                ) ENGINE=InnoDB
                """);
        sql.execute("""
                CREATE TABLE formal_manual_release_test_grant (
                    publication_id BINARY(16) PRIMARY KEY, actor_id BINARY(16) NOT NULL,
                    organization_id BINARY(16) NOT NULL
                ) ENGINE=InnoDB
                """);
    }
    @AfterAll static void dropDatabase() {
        if (schemaCreated) admin.execute("DROP DATABASE " + schema);
        schemaCreated = false;
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAspectJAutoProxy
    @EnableMethodSecurity
    static class Config {
        @Bean StartClock clock() { return new StartClock(); }
        @Bean AccommodationInspectionAuthority inspectionAuthority(JdbcTemplate sql, Clock clock) {
            var installation = UUID.randomUUID();
            return (actor, permission, target) -> {
                assertThat(permission).isEqualTo("ATTEMPT_ACCOMMODATION_READ");
                boolean allowed = !sql.query("""
                        SELECT 1 FROM inspection_test_permission WHERE attempt_id=UUID_TO_BIN(?) AND actor_id=UUID_TO_BIN(?)
                        AND participant_id=UUID_TO_BIN(?) AND publication_id=UUID_TO_BIN(?)
                        AND (organization_id <=> UUID_TO_BIN(?)) FOR SHARE
                        """, (row, index) -> true, target.attempt().toString(), actor.toString(), target.learner().toString(),
                        target.publication().toString(), target.organization() == null ? null : target.organization().toString()).isEmpty();
                return Optional.of(new AccommodationInspectionAuthority.Decision(installation, target.organization(),
                        allowed, 1, clock.instant().plusSeconds(86400)));
            };
        }
        @Bean OfflinePackageKeys offlineKeys() throws Exception {
            var generator = KeyGenerator.getInstance("AES");
            generator.init(256);
            SecretKey key = generator.generateKey();
            return new OfflinePackageKeys() {
                public Optional<Active> active() { return Optional.of(new Active(1, key)); }
                public Optional<SecretKey> readable(int version) { return version == 1 ? Optional.of(key) : Optional.empty(); }
            };
        }
        @Bean SimpleMeterRegistry metrics() { return new SimpleMeterRegistry(); }
        @Bean uk.gegc.quizmaker.features.result.application.ManualResultReleaseContext manualReleaseContext(JdbcTemplate sql) {
            var installation = UUID.randomUUID();
            return new uk.gegc.quizmaker.features.result.application.ManualResultReleaseContext() {
                @Override public Optional<UUID> lockGrant(UUID actor,
                        uk.gegc.quizmaker.features.result.domain.model.release.ManualRelease.Assignment assignment) {
                    return sql.query("""
                            SELECT 1 FROM formal_manual_release_test_grant
                            WHERE publication_id=UUID_TO_BIN(?) AND actor_id=UUID_TO_BIN(?)
                                AND organization_id=UUID_TO_BIN(?) FOR SHARE
                            """, (row, index) -> installation, assignment.versionId().toString(), actor.toString(),
                            assignment.organizationId().toString()).stream().findFirst();
                }

                @Override public Optional<CapturedRule> capturedRule(
                        uk.gegc.quizmaker.features.result.domain.model.release.ManualRelease.Assignment assignment) {
                    return sql.query("""
                            SELECT formal_exam->>'$.release.configurationId' configuration_id
                            FROM assignment_versions WHERE id=UUID_TO_BIN(?) AND assignment_id=UUID_TO_BIN(?)
                                AND organization_id=UUID_TO_BIN(?)
                            """, (row, index) -> new CapturedRule(UUID.fromString(row.getString("configuration_id")),
                            StartClock.INITIAL.plus(Duration.ofDays(7))), assignment.versionId().toString(),
                            assignment.id().toString(), assignment.organizationId().toString()).stream().findFirst();
                }
            };
        }
        @Bean MediaStorageProperties mediaProperties() { return new MediaStorageProperties(); }
        @Bean ObjectMapper assignmentMapper() { return new ObjectMapper().findAndRegisterModules(); }
        @Bean MembershipResolver authorMembership() {
            return new MembershipResolver() {
                @Override public boolean isMemberOfOrganization(UUID userId, UUID organizationId) { return true; }
            };
        }
        @Bean AssignmentManagementAuthority assignmentManagement(QuizPracticeSourceRepository authority) {
            return context -> authority.lockPermissions(context.actorId()).contains(context.action().permission().name());
        }
        @Bean AssignmentAdministrationAuthority assignmentAdministration(QuizPracticeSourceRepository authorities, JdbcTemplate sql, Clock clock) {
            return new AssignmentAdministrationAuthority() {
                @Override public boolean allows(AssignmentPublication.Head head, UUID actor, PermissionName permission) {
                    return Set.of(PermissionName.ASSIGNMENT_TRANSFER, PermissionName.ASSIGNMENT_REVOKE,
                            PermissionName.ATTEMPT_EMERGENCY_CANCEL, PermissionName.ASSIGNMENT_MANAGE_ACCOMMODATIONS)
                            .contains(permission)
                            && head.ownerId().equals(actor) && authorities.lockPermissions(actor).contains(permission.name());
                }
                @Override public Set<UUID> lockEligibleUsers(AssignmentPublication.Head head, Set<UUID> candidates) {
                    var named = new NamedParameterJdbcTemplate(sql);
                    if (head.scope().kind() == ScopeKind.ORGANIZATION) {
                        return Set.copyOf(named.query("""
                                SELECT BIN_TO_UUID(u.user_id) FROM assignment_stop_test_membership m
                                JOIN users u ON u.user_id=m.user_id
                                WHERE m.organization_id=UUID_TO_BIN(:organization) AND BIN_TO_UUID(u.user_id) IN (:ids)
                                  AND u.is_active=TRUE AND u.is_deleted=FALSE FOR SHARE
                                """, Map.of("organization", head.scope().organizationId().toString(),
                                "ids", candidates.stream().map(UUID::toString).toList()),
                                (row, index) -> UUID.fromString(row.getString(1))));
                    }
                    return Set.copyOf(named.query("""
                            SELECT BIN_TO_UUID(user_id) FROM users WHERE BIN_TO_UUID(user_id) IN (:ids)
                              AND is_active=TRUE AND is_deleted=FALSE FOR SHARE
                            """, Map.of("ids", candidates.stream().map(UUID::toString).toList()),
                            (row, index) -> UUID.fromString(row.getString(1))));
                }
                @Override public List<AssignmentAdministration.AccessEntry> independentGrants(AssignmentPublication.Head head,
                                                                                             UUID after, int limit) {
                    return List.of();
                }
                @Override public AuditPolicy auditPolicy(AssignmentPublication.Head head) {
                    return new AuditPolicy(head.assignmentId(), 1, clock.instant().plusSeconds(86_400));
                }
            };
        }
        @Bean AssignmentSourceVerifier assignmentSource(JdbcTemplate sql) {
            return (actor, scope, definition) -> {
                assertThat(sql.queryForObject("SELECT BIN_TO_UUID(owner_id) FROM quiz_revisions WHERE id=UUID_TO_BIN(?)",
                        String.class, definition.quizRevisionId().toString())).isEqualTo(actor.toString());
                var designations = new HashMap<UUID, String>();
                for (UUID participant : definition.audience().memberIds()) designations.put(participant, "Test participant");
                return designations;
            };
        }
        @Bean AssignmentParticipantAuthority participantAuthority(JdbcTemplate sql, QuizPracticeSourceRepository permissions) {
            return new TransactionalParticipantAuthority(sql, permissions);
        }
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
                    return bean instanceof DataSource ds && !(bean instanceof StartDataSource) ? new StartDataSource(ds) : bean;
                }
            };
        }
    }

    static final class StartClock extends Clock {
        static final Instant INITIAL = Instant.parse("2026-11-05T12:00:00Z");
        private final AtomicReference<Instant> now = new AtomicReference<>(INITIAL);
        void at(Instant instant) { now.set(instant); }
        @Override public Instant instant() { return now.get(); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
    }

    static class TransactionalParticipantAuthority implements AssignmentParticipantAuthority {
        private final JdbcTemplate sql;
        private final QuizPracticeSourceRepository permissions;

        TransactionalParticipantAuthority(JdbcTemplate sql, QuizPracticeSourceRepository permissions) {
            this.sql = sql;
            this.permissions = permissions;
        }

        @Override
        @Transactional(propagation = Propagation.MANDATORY)
        public Access lockAccess(Binding binding, UUID revision) {
            return lockAccess(binding, revision, true);
        }

        @Override
        @Transactional(propagation = Propagation.MANDATORY)
        public AttemptAccess lockAttemptAccess(Binding binding, UUID revision, PermissionName required) {
            var allowed = permissions.lockPermissions(binding.subjectId());
            if (!allowed.contains(required.name())) return null;
            return new AttemptAccess(lockAccess(binding, revision, false), allowed.contains(PermissionName.ATTEMPT_CREATE.name()));
        }

        private Access lockAccess(Binding binding, UUID revision, boolean start) {
            try {
                return sql.query("""
                    SELECT can_start, visible, member FROM assignment_start_test_access
                    WHERE assignment_id=UUID_TO_BIN(?) AND publication_id=UUID_TO_BIN(?)
                      AND revision_id=UUID_TO_BIN(?) AND owner_id=UUID_TO_BIN(?)
                      AND participant_id=UUID_TO_BIN(?) AND organization_id <=> UUID_TO_BIN(?)
                    FOR SHARE
                    """, (rs, row) -> new Access(verified(!start || rs.getBoolean(1)),
                            verified(rs.getBoolean(2)), binding.scope().kind() == ScopeKind.PERSONAL
                            ? Verification.NOT_APPLICABLE : verified(rs.getBoolean(3))),
                    PrivateSqlText.of(binding.assignmentId().toString()), PrivateSqlText.of(binding.snapshotId().toString()),
                    PrivateSqlText.of(revision.toString()), PrivateSqlText.of(binding.ownerId().toString()),
                    PrivateSqlText.of(binding.subjectId().toString()), binding.scope().organizationId() == null
                            ? null : PrivateSqlText.of(binding.scope().organizationId().toString()))
                    .stream().findFirst().orElse(null);
            } catch (DataAccessException failure) {
                throw SafeDataAccess.sanitize(failure);
            }
        }
        private static Verification verified(boolean allowed) {
            return allowed ? Verification.VERIFIED : Verification.DENIED;
        }
    }
    @Autowired PublishedQuestionContractService binding;
    @Autowired FixedFormMaterializer materializer;
    @Autowired FixedFormRepository formRepository;
    @Autowired QuizRevisionPublicationService publications;
    @Autowired QuestionRevisionContractService contracts;
    @Autowired QuestionContractRegistry registry;
    @Autowired QuizRevisionRepository revisions;
    @Autowired QuizRepository quizzes;
    @Autowired QuestionRepository questions;
    @Autowired UserRepository users;
    @Autowired CategoryRepository categories;
    @Autowired JdbcTemplate sql;
    @Autowired DataSource source;
    @Autowired PlatformTransactionManager manager;
    @Autowired AttemptStartService starts;
    @Autowired AssignmentPublicationService assignments;
    @Autowired AssignmentAdministrationService administration;
    @Autowired AssignmentAccommodationService accommodationCommands;
    @Autowired AccommodationInspectionService inspections;
    @Autowired ParticipantAttemptViewService participantViews;
    @Autowired AssignmentStopService assignmentStops;
    @Autowired AttemptSubmissionService submissions;
    @Autowired AttemptDeliveryService delivery;
    @Autowired NavigationService navigation;
    @Autowired AutomaticResultService grades;
    @Autowired ScheduledResultReleaseService scheduledRelease;
    @Autowired ParticipantResultService participantResults;
    @Autowired AttemptExpiryService expiry;
    @Autowired org.springframework.context.ApplicationContext applicationContext;
    @Autowired ObjectProvider<AssignmentStartContextService> assignmentStartContexts;
    @Autowired AttemptAllowanceService allowance;
    @Autowired AttemptTimingService timing;
    @Autowired AuthenticatedSubjectResolver identity;
    @Autowired QuizPracticeSourceService sources;
    @Autowired AttemptPresetService presets;
    @Autowired AttemptPolicyResolver policies;
    @Autowired PolicySnapshotService snapshots;
    @Autowired QuestionSelectionService selector;
    @Autowired AttemptSubjectService subjects;
    @Autowired AttemptLifecycleService lifecycle;
    @Autowired OfflinePackageService offline;
    @Autowired OfflinePackageStore offlineStore;
    @Autowired JdbcOfflineRetentionRepository offlineRetentionStore;
    @Autowired OfflineRetentionGuard offlineRetentionGuard;
    @Autowired ExecutionAuditService executionAudit;
    @Autowired OfflinePackageCrypto offlineCrypto;
    @Autowired OfflinePackageKeys offlineKeys;
    @Autowired AttemptReadFactsService readFacts;
    @Autowired AcceptedResponseRepository acceptedResponses;
    @Autowired ResponseAcceptanceService responseAcceptance;
    @Autowired PracticeHintService hints;
    @Autowired AttemptAccessService attemptAccess;
    @Autowired PracticeLanguageProjection languageProjection;
    @Autowired ExecutionTraceService trace;
    @Autowired StartClock clock;
    @Autowired SimpleMeterRegistry metrics;
    static final ObjectMapper JSON = new ObjectMapper();
    static final List<QuestionType> FAMILIES = List.of(QuestionType.MCQ_SINGLE, QuestionType.MCQ_MULTI,
            QuestionType.TRUE_FALSE, QuestionType.FILL_GAP, QuestionType.ORDERING);
    static final List<String> TARGET_TABLES = List.of("attempt_practice_feedback", "attempt_accepted_response", "attempt_assignment_start_binding", "attempt_formal_assignment_allowance_guard", "attempt_navigation", "attempt_timing", "attempt_start_binding", "attempt_allowance_scope", "attempt_unclassified_publication", "attempt_trace_event", "attempt_trace_identity", "attempt_trace_stream",
            "attempt_command_receipt", "attempt_participant_subject", "attempt_lifecycle_state", "attempt_form_option",
            "attempt_form_item_option_order", "attempt_form_option_order", "attempt_form_item", "attempt_form_selection", "attempt_form", "attempt_policy_snapshot");
    StartDataSource observer() { return (StartDataSource) source; }
    TransactionTemplate tx;
    String username;
    UUID ownerId, quizId;


    @BeforeEach void setup() {
        clock.at(StartClock.INITIAL);
        tx = new TransactionTemplate(manager); tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED); observer().reset();
    }

    void createOwnerAndQuiz() {
        username = "start-" + UUID.randomUUID().toString().substring(0, 12);
        tx.executeWithoutResult(status -> {
            ownerId = user(username, true);
            quizId = newQuiz();
        });
        authenticate(username);
    }

    @AfterEach void cleanup() {
        observer().reset(); SecurityContextHolder.clearContext();
        correctionAuthority.corrections.clear();
        correctionAuthority.clarifications.clear();
        sql.update("DELETE FROM formal_exam_certificate_work");
        sql.update("DELETE FROM formal_certificate_unchanged_receipts");
        if (count("formal_certificate_transitions") > 0) {
            truncateFixtureTables("formal_certificate_reason_clarifications", "formal_certificate_transitions",
                    "formal_exam_certificates");
        } else {
            sql.update("DELETE FROM formal_exam_certificates");
        }
        sql.update("DELETE FROM formal_manual_release_test_grant");
        sql.update("DELETE FROM attempt_manual_release_receipt");
        if (count("formal_exam_opportunities") > 0 || count("result_selection_entry") > 0) {
            truncateFixtureTables("formal_exam_risk_offers", "formal_exam_opportunities", "formal_exam_early_scores",
                    "result_selection_risk", "result_selection_correction_effects", "result_selection_version",
                    "result_selection_entry", "result_selection_scope");
        }
        if (count("assignment_versions") > 0) {
            truncateFixtureTables("assignment_accommodation_grant_versions", "assignment_capacity_seat", "assignment_capacity_state",
                    "assignment_stop_attempts", "assignment_stop_commands",
                    "attempt_formal_assignment_allowance_guard", "assignment_attempt_policy_freezes",
                    "attempt_assignment_start_binding", "assignment_publication_receipts",
                    "assignment_publication_heads", "assignment_versions", "assignment_drafts", "assignments");
        }
        tx.executeWithoutResult(s -> {
            for (String table : List.of("attempt_result_notification_event", "attempt_scheduled_release",
                    "attempt_result_release", "attempt_result_created", "attempt_automatic_grade", "attempt_automatic_result"))
                sql.update("DELETE FROM " + table);
            sql.update("DELETE FROM attempt_expiry_receipt");
            sql.update("DELETE FROM attempt_offline_security_event");
            sql.update("DELETE FROM attempt_offline_removal");
            sql.update("DELETE FROM attempt_offline_restore_checkpoint");
            sql.update("DELETE FROM attempt_finalization_intent");
            sql.update("DELETE FROM attempt_submission");
            TARGET_TABLES.forEach(table -> sql.update("DELETE FROM " + table));
            for (String table : List.of("assignment_start_test_access", "assignment_stop_test_membership", "inspection_test_permission",
                    "result_release_configurations",
                    "question_revision_contract_bindings",
                    "quiz_publication_receipts", "quiz_publication_heads",
                    "quiz_revision_images", "quiz_publications", "quiz_revision_items", "question_option_revisions", "question_revisions",
                    "quiz_revisions", "quiz_questions", "question_tags", "question_source_confirmations", "questions", "quizzes",
                    "categories", "user_roles", "users")) sql.update("DELETE FROM " + table);
            sql.update("DELETE rp FROM role_permissions rp JOIN roles r ON r.role_id=rp.role_id WHERE r.role_name LIKE 'start-%'");
            sql.update("DELETE FROM roles WHERE role_name LIKE 'start-%'");
        });
    }

    void truncateFixtureTables(String... tables) {
        // The class owns this catalog. TRUNCATE leaves the immutable-row triggers installed.
        sql.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection -> {
            try (var statement = connection.createStatement()) {
                statement.execute("SET SESSION FOREIGN_KEY_CHECKS=0");
                try {
                    for (String table : tables) statement.execute("TRUNCATE TABLE " + table);
                } finally {
                    statement.execute("SET SESSION FOREIGN_KEY_CHECKS=1");
                }
                return null;
            }
        });
    }

    record AssignmentParticipant(UUID id, String name) { }

    AssignmentStop.Command stopCommand(AssignmentPublication.Result publication, AssignmentStop.Operation operation, UUID target) {
        boolean cancel = operation != AssignmentStop.Operation.REVOKE;
        return new AssignmentStop.Command(publication.captured().snapshot().assignmentId(), UUID.randomUUID(), publication.version(),
                operation, target, cancel ? AssignmentStop.Reason.INCORRECT_ASSIGNMENT : null, cancel);
    }

    AssignmentStop.Outcome asAssignmentOperator(AssignmentStop.Command command) {
        return asAssignmentOperator(assignmentStops, command);
    }

    AssignmentStop.Outcome asAssignmentOperator(AssignmentStopService service, AssignmentStop.Command command) {
        return asOperator(service, username, command);
    }

    AssignmentStop.Outcome asOperator(AssignmentStopService service, String operator, AssignmentStop.Command command) {
        authenticate(operator);
        try { return service.execute(command); }
        finally { SecurityContextHolder.clearContext(); }
    }

    @Autowired uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService examOpportunities;
    @Autowired uk.gegc.quizmaker.features.result.application.ResultSelectionService examSelection;
    @Autowired uk.gegc.quizmaker.features.certificate.application.CertificateIssuanceService certificates;
    @Autowired uk.gegc.quizmaker.features.result.application.ManualResultReleaseService manualRelease;

    AssignmentPublication.Result certificateExam(AssignmentParticipant participant, FormalExamPolicy.CertificateTerms terms,
            boolean early, long attempts) {
        return certificateExam(formalBooleanBank(), participant, terms, early, attempts);
    }

    AssignmentPublication.Result certificateExam(UUID revision, AssignmentParticipant participant,
            FormalExamPolicy.CertificateTerms terms, boolean early, long attempts) {
        return publishFormalDraft(formalDraft(revision, List.of(participant.id()), attempts, 0, null, personal(),
                new Capacity(null, null), early, terms), List.of(participant.id()));
    }

    uk.gegc.quizmaker.features.result.domain.model.AutomaticResult gradeFormal(AttemptStartService.Result start, int correct) {
        return gradeSubmission(submitFormal(start, correct));
    }

    uk.gegc.quizmaker.features.result.domain.model.AutomaticResult gradeSubmission(UUID submission) {
        return phases.measure(ExamStep.GRADING, () -> grades.finalizeSubmission(submission));
    }

    UUID submitFormal(AttemptStartService.Result start, int correct) {
        return phases.prepare(() -> submitAnswers(start, correct, false));
    }

    UUID submitAnswers(AttemptStartService.Result start, int correct, boolean checkEveryDelivery) {
        var first = delivery.read(start.attemptId());
        var cursor = first.navigation();
        long version = first.stateVersion();
        for (int item = 0; item < 20; item++) {
            if (checkEveryDelivery) {
                var view = item == 0 ? first : delivery.read(start.attemptId());
                assertThat(view.stateVersion()).isEqualTo(version);
                assertThat(view.navigation()).isEqualTo(cursor);
                assertThat(view.form().items()).hasSize(1);
                assertThat(view.form().items().get(0).id()).isEqualTo(cursor.currentFormItemId());
            }
            var answer = new ResponseAcceptanceService.Command(start.attemptId(), cursor.currentFormItemId(),
                    version, CommandReceipt.Key.from(UUID.randomUUID().toString()), QuestionType.TRUE_FALSE,
                    JSON.createObjectNode().put("answer", item < correct));
            var accepted = phases.measure(ExamStep.ANSWER, () -> responseAcceptance.accept(answer));
            version = accepted.stateVersion();
            if (item < 19) {
                // The real navigation command already returns the next item and both versions.
                var move = new NavigationService.NextCommand(start.attemptId(), version,
                        cursor.version(), CommandReceipt.Key.from(UUID.randomUUID().toString()), null);
                var next = phases.measure(ExamStep.NAVIGATION, () -> navigation.next(move));
                version = next.stateVersion();
                cursor = next.cursor();
            }
        }
        var submit = new AttemptSubmissionService.Command(start.attemptId(), version, true,
                CommandReceipt.Key.from(UUID.randomUUID().toString()));
        return phases.measure(ExamStep.SUBMISSION, () -> submissions.submit(submit)).submissionId();
    }

    void releaseFormalGrade(AssignmentPublication.Result publication,
            uk.gegc.quizmaker.features.result.domain.model.AutomaticResult grade) {
        scheduledRelease.register(grade.submissionId(), grade.id(),
                publication.captured().snapshot().definition().policy().formalExam().release().configurationId());
        clock.at(formalClose());
        assertThat(scheduledRelease.execute(grade.submissionId()).outcome()).isEqualTo(ScheduledResultReleaseService.Outcome.RELEASED);
    }

    @Autowired CertificateLifecycleService certificateLifecycle;
    @Autowired CertificateLifecycleRepository certificateHistory;
    @Autowired CorrectionAuthorityFixture correctionAuthority;
    @Autowired ResultSelectionRepository selectionRepository;

    static class CorrectionAuthorityFixture implements CertificateCorrectionAuthority {
        final Set<CertificateLifecycleService.Correction> corrections = ConcurrentHashMap.newKeySet();
        final Map<CertificateLifecycleService.Clarification, CertificateLifecycleService.ReasonCode> clarifications =
                new ConcurrentHashMap<>();

        @Override public Optional<AuthorizedCorrection> authorize(CertificateLifecycleService.Correction command) {
            return corrections.contains(command) ? Optional.of(new AuthorizedCorrection(null)) : Optional.empty();
        }

        @Override public Optional<CertificateLifecycleService.ReasonCode> authorize(
                CertificateLifecycleService.Clarification command) {
            return Optional.ofNullable(clarifications.get(command));
        }
    }

    AssignmentParticipant assignmentParticipant() {
        String name = "roster-" + UUID.randomUUID().toString().substring(0, 12);
        return new AssignmentParticipant(user(name, false), name);
    }

    AssignmentParticipant formalParticipant() {
        var participant = assignmentParticipant();
        grant(participant.id(), "ATTEMPT_READ", "ATTEMPT_CREATE");
        return participant;
    }

    void retainExamFromBeforeApprovalStartGate(Reference reference) {
        // Represent a publication with an admitted participant from before the new start gate.
        // The fixture owns its catalog and restores the production immutability trigger immediately.
        sql.execute("DROP TRIGGER assignment_version_no_update");
        try {
            assertThat(sql.update("""
                    UPDATE assignment_versions SET formal_exam=JSON_SET(formal_exam, '$.certificate.approvalRequired', CAST('true' AS JSON))
                    WHERE id=UUID_TO_BIN(?) AND assignment_id=UUID_TO_BIN(?)
                    """, reference.snapshotId().toString(), reference.assignmentId().toString())).isOne();
        } finally {
            sql.execute("""
                    CREATE TRIGGER assignment_version_no_update BEFORE UPDATE ON assignment_versions
                    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Published assignment is immutable'
                    """);
        }
    }

    Optional<uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService.Proof> proof(
            Reference reference, uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService.Approval approval) {
        return tx.execute(status -> examOpportunities.proof(assignmentStartContexts.getObject()
                .lockPreviewPublication(reference, identity.resolveCurrent(UUID.randomUUID())), approval));
    }

    UUID formalBooleanBank() {
        return phases.measure(ExamStep.BANK, () -> {
            var revision = publish(0, drafts(Collections.nCopies(40, QuestionType.TRUE_FALSE)));
            binding.bind(quizId, revision);
            return revision;
        });
    }

    static Instant formalClose() { return StartClock.INITIAL.plusSeconds(7 * 3_600L); }

    AssignmentPublication.Result formalDraft(UUID revision, List<UUID> roster, long limit, long cooldown,
            AssignmentPublication.Result previous) {
        return formalDraft(revision, roster, limit, cooldown, previous, personal());
    }

    AssignmentPublication.Result formalDraft(UUID revision, List<UUID> roster, long limit, long cooldown,
            AssignmentPublication.Result previous, Scope scope) {
        return formalDraft(revision, roster, limit, cooldown, previous, scope, new Capacity(null, null));
    }

    AssignmentPublication.Result formalDraft(UUID revision, List<UUID> roster, long limit, long cooldown,
            AssignmentPublication.Result previous, Scope scope, Capacity capacity) {
        return formalDraft(revision, roster, limit, cooldown, previous, scope, capacity, null, null);
    }

    AssignmentPublication.Result formalDraft(UUID revision, List<UUID> roster, long limit, long cooldown,
            AssignmentPublication.Result previous, Scope scope, Capacity capacity,
            Boolean earlyScore, FormalExamPolicy.CertificateTerms certificate) {
        return formalDraft(revision, roster, limit, cooldown, previous, scope, capacity, earlyScore, certificate,
                ReleaseConfiguration.Trigger.SCHEDULED);
    }

    AssignmentPublication.Result formalDraft(UUID revision, List<UUID> roster, long limit, long cooldown,
            AssignmentPublication.Result previous, Scope scope, Capacity capacity, Boolean earlyScore,
            FormalExamPolicy.CertificateTerms certificate, ReleaseConfiguration.Trigger trigger) {
        UUID release = sql.query("""
                SELECT BIN_TO_UUID(id) FROM result_release_configurations
                WHERE quiz_id=UUID_TO_BIN(?) AND revision_id=UUID_TO_BIN(?) AND publication_version=1
                """, (r, n) -> UUID.fromString(r.getString(1)), quizId.toString(), revision.toString()).stream().findFirst().orElse(null);
        if (release == null) {
            var schedule = trigger == ReleaseConfiguration.Trigger.SCHEDULED
                    ? new ScheduleInput(LocalDateTime.ofInstant(formalClose(), ZoneOffset.UTC), "UTC", null) : null;
            var rule = ReleaseConfiguration.formal(1, Set.of(trigger), null, schedule);
            var publication = new Publication(UUID.randomUUID(), quizId, revision, 1,
                    ReleaseConfigurationFormat.hash(new ReleaseConfigurationFormat().encode(rule)), rule, clock.instant(), false);
            tx.executeWithoutResult(s -> new JdbcReleaseConfigurationRepository(new NamedParameterJdbcTemplate(source))
                    .insert(publication, ownerId));
            release = publication.id();
        }
        if (previous == null) grant(ownerId, "ASSIGNMENT_CREATE", "ASSIGNMENT_PUBLISH");
        var definition = new Definition(revision, 1, new PolicyReference(1, FormalExamPolicy.REFERENCE,
                FormalExamPolicy.draft(limit, cooldown, "UTC", release, null, earlyScore, certificate)),
                new Audience(1, AudienceKind.ROSTER, UUID.randomUUID(), roster),
                new Availability(StartClock.INITIAL, formalClose()), capacity,
                new GuestAccess(false, DisplayNameRequirement.NONE, EmailRequirement.NONE));
        var id = previous == null ? UUID.randomUUID() : previous.captured().snapshot().assignmentId();
        var save = new AssignmentPublication.Save(id, previous == null ? 0 : previous.version(),
                UUID.randomUUID(), scope, definition);
        return previous == null ? assignments.create(save) : assignments.save(save);
    }

    AssignmentPublication.Result publishFormalDraft(AssignmentPublication.Result draft, List<UUID> roster) {
        var published = assignments.publish(new AssignmentPublication.Publish(
                draft.captured().snapshot().assignmentId(), draft.version(), UUID.randomUUID()));
        roster.forEach(entrant -> grantAssignment(published, entrant));
        return published;
    }

    AttemptStartService.Result asEntrant(AttemptStartService service, AssignmentParticipant participant,
            AttemptStartService.AssignmentCommand command) {
        var previous = SecurityContextHolder.getContext();
        SecurityContextHolder.setContext(SecurityContextHolder.createEmptyContext());
        authenticate(participant.name());
        try { return service.startAssignment(command); }
        finally { SecurityContextHolder.setContext(previous); }
    }

    void finishFormal(AssignmentParticipant participant, AttemptStartService.Result started, String key) {
        var previous = SecurityContextHolder.getContext();
        SecurityContextHolder.setContext(SecurityContextHolder.createEmptyContext());
        authenticate(participant.name());
        try { submissions.submit(new AttemptSubmissionService.Command(started.attemptId(), started.stateVersion(),
                true, CommandReceipt.Key.from(key))); }
        finally { SecurityContextHolder.setContext(previous); }
    }

    static Scope personal() { return new Scope(ScopeKind.PERSONAL, null); }

    void grantAssignment(AssignmentPublication.Result result, UUID participant) {
        var snapshot = result.captured().snapshot();
        UUID organization = snapshot.scope().organizationId();
        sql.update("""
                INSERT INTO assignment_start_test_access VALUES
                    (UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),
                     UUID_TO_BIN(?),UUID_TO_BIN(?),TRUE,TRUE,TRUE)
                """, snapshot.assignmentId().toString(), snapshot.id().toString(),
                snapshot.definition().quizRevisionId().toString(), snapshot.ownerId().toString(), participant.toString(),
                organization == null ? null : organization.toString());
    }

    static AttemptStartService.AssignmentCommand assignmentCommand(AssignmentPublication.Result result, String key) {
        var snapshot = result.captured().snapshot();
        return new AttemptStartService.AssignmentCommand(1,
                new Reference(snapshot.assignmentId(), snapshot.id(), snapshot.version()), CommandReceipt.Key.from(key));
    }

    static void awaitAssignmentGate(CountDownLatch gate) throws SQLException {
        try {
            if (!gate.await(30, TimeUnit.SECONDS)) throw new SQLException("Assignment test gate timed out");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new SQLException("Assignment test gate interrupted");
        }
    }

    static void awaitAssignmentLock(String table, Future<?> waiter) throws Exception {
        awaitAssignmentLocks(table, List.of(waiter));
    }

    static void awaitAssignmentLocks(String table, List<Future<?>> waiters) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        do {
            for (var waiter : waiters) {
                if (waiter.isDone()) {
                    waiter.get();
                    fail("The contender finished before reaching the expected database lock");
                }
            }
            Integer waiting = admin.queryForObject("""
                    SELECT COUNT(DISTINCT w.REQUESTING_ENGINE_TRANSACTION_ID) FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    WHERE l.OBJECT_SCHEMA=? AND l.OBJECT_NAME=?
                    """, Integer.class, schema, table);
            if (waiting != null && waiting >= waiters.size()) return;
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        fail("Expected " + waiters.size() + " distinct database lock waiters for " + table);
    }

    UUID draft(QuestionType type) {
        return drafts(List.of(type)).get(0);
    }

    List<UUID> drafts(List<QuestionType> types) {
        return drafts(types, index -> null);
    }

    List<UUID> drafts(List<QuestionType> types, java.util.function.IntFunction<Integer> grades) {
        return phases.prepare(() -> tx.execute(status ->
                new AttemptQuestionBank(questions, quizzes.findById(quizId).orElseThrow(), ownerId)
                        .save(types, null, grades)));
    }

    UUID publish(long version, List<UUID> order) { return publications.publish(new Command(1, quizId, UUID.randomUUID(), version, order)).publication().revision().id(); }
    UUID user(String name, boolean permission) {
        UUID id = tx.execute(s -> {
            var u = new User(); u.setUsername(name); u.setEmail(name + "@example.invalid"); u.setHashedPassword("test-only");
            u.setActive(true); u.setRoles(new HashSet<>()); return users.saveAndFlush(u).getId();
        });
        if (permission) tx.executeWithoutResult(s -> {
            String role = "start-" + UUID.randomUUID();
            sql.update("INSERT INTO roles(role_name,is_default) VALUES (?,FALSE)", role);
            sql.update("INSERT INTO role_permissions(role_id,permission_id) SELECT r.role_id,p.permission_id FROM roles r CROSS JOIN permissions p WHERE r.role_name=? AND p.permission_name='QUIZ_UPDATE'", role);
            sql.update("INSERT INTO user_roles(user_id,role_id) SELECT UUID_TO_BIN(?),role_id FROM roles WHERE role_name=?", id.toString(), role);
        });
        return id;
    }

    UUID newQuiz() {
        return tx.execute(s -> {
            var category = new Category(); category.setName("start-" + UUID.randomUUID()); categories.saveAndFlush(category);
            var quiz = new Quiz(); quiz.setCreator(users.findById(ownerId).orElseThrow()); quiz.setCategory(category);
            quiz.setTitle("Start fixture " + UUID.randomUUID()); quiz.setDescription("Synthetic source"); quiz.setDifficulty(Difficulty.EASY);
            quiz.setStatus(QuizStatus.DRAFT); quiz.setVisibility(Visibility.PRIVATE); quiz.setEstimatedTime(5);
            quiz.setIsTimerEnabled(false); quiz.setIsRepetitionEnabled(false);
            return quizzes.saveAndFlush(quiz).getId();
        });
    }
    static void authenticate(String name) {
        var principal = org.springframework.security.core.userdetails.User.withUsername(name).password("test-only").authorities(List.of()).build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }
    void grant(UUID userId, String... names) {
        tx.executeWithoutResult(s -> {
            String role = "start-" + UUID.randomUUID();
            sql.update("INSERT INTO roles(role_name,is_default) VALUES (?,FALSE)", role);
            for (String name : names) assertThat(sql.update("INSERT INTO role_permissions(role_id,permission_id) SELECT r.role_id,p.permission_id FROM roles r CROSS JOIN permissions p WHERE r.role_name=? AND p.permission_name=?", role, name)).isEqualTo(1);
            sql.update("INSERT INTO user_roles(user_id,role_id) SELECT UUID_TO_BIN(?),role_id FROM roles WHERE role_name=?", userId.toString(), role);
        });
    }

    uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTiming timingRow(UUID id) {
        return tx.execute(status -> new JdbcAttemptTimingRepository(new NamedParameterJdbcTemplate(source)).read(id).orElseThrow());
    }
    @Autowired PracticeLanguageCapture practiceLanguages;
    @Autowired org.springframework.beans.factory.ObjectProvider<uk.gegc.quizmaker.features.attempt.application.impl.SectionedAttemptStart> sectionedStarts;

    @Autowired org.springframework.beans.factory.ObjectProvider<BranchingAttemptService> branchStarts;
    @Autowired org.springframework.beans.factory.ObjectProvider<AssignedScenarioParticipantFlow> scenarioFlow;

    @Autowired org.springframework.beans.factory.ObjectProvider<uk.gegc.quizmaker.features.attempt.application.AssignedCompletionActivityService> assignedActivities;
    @Autowired org.springframework.beans.factory.ObjectProvider<uk.gegc.quizmaker.features.attempt.domain.repository.AssignedActivityNoticeRepository> assignedNotices;
    @Autowired org.springframework.beans.factory.ObjectProvider<uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService> formalOpportunities;
    @Autowired ObjectProvider<FormalExamAccommodation> accommodations;

    AttemptStartService randomStarts() {
        byte[] testKey = new byte[32]; Arrays.fill(testKey, (byte) 19);
        return withSelector(new QuestionSelectionServiceImpl(new HmacSelectionSeedSource("7", Base64.getEncoder().encodeToString(testKey))));
    }
    AttemptStartService withSelector(QuestionSelectionService configured) {
        var receipt = new CommandReceiptServiceImpl(new JdbcCommandReceiptRepository(new NamedParameterJdbcTemplate(source)), manager, clock, metrics);
        return new AttemptStartServiceImpl(identity, sources, presets, policies, snapshots, contracts, configured, materializer,
                subjects, lifecycle, trace, receipt, metrics, new JdbcNavigationRepository(new NamedParameterJdbcTemplate(source)), allowance, timing, new JdbcUngradedActivityRepository(new NamedParameterJdbcTemplate(source)), manager, practiceLanguages, assignmentStartContexts, sectionedStarts, branchStarts, scenarioFlow, assignedActivities, assignedNotices, formalOpportunities, accommodations);
    }
    static void denied(Runnable action, AttemptStartException.Reason reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(AttemptStartException.class, e -> {
            assertThat(e.reason()).isEqualTo(reason); assertThat(e.getCause()).isNull(); assertThat(e.getSuppressed()).isEmpty();
        });
    }
    int count(String table) { return tx.execute(s -> sql.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)); }
    Map<String, List<String>> targetSnapshot() {
        return tx.execute(s -> {
            var result = new TreeMap<String, List<String>>();
            for (String table : TARGET_TABLES) {
                result.put(table, sql.queryForList("SELECT * FROM " + table).stream().map(row -> {
                    var normalized = new TreeMap<String, String>();
                    row.forEach((key, value) -> normalized.put(key, value instanceof byte[] bytes
                            ? HexFormat.of().formatHex(bytes) : String.valueOf(value)));
                    return normalized.toString();
                }).sorted().toList());
            }
            return result;
        });
    }
}
