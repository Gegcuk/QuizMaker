package uk.gegc.quizmaker.features.attempt.form;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import uk.gegc.quizmaker.features.attempt.api.NavigationController;
import uk.gegc.quizmaker.features.attempt.api.AttemptViewQueryPrivacyFilter;
import uk.gegc.quizmaker.features.attempt.api.NavigationErrorHandler;
import uk.gegc.quizmaker.features.attempt.api.ParticipantAttemptViewController;
import uk.gegc.quizmaker.features.attempt.api.ParticipantAttemptViewErrorHandler;
import uk.gegc.quizmaker.features.attempt.api.SectionProgressController;
import uk.gegc.quizmaker.features.attempt.api.SectionProgressErrorHandler;
import uk.gegc.quizmaker.features.attempt.api.PublicPracticeStartController;
import uk.gegc.quizmaker.features.attempt.api.PublicPracticeStartErrorHandler;
import uk.gegc.quizmaker.features.attempt.api.ResponseAcceptanceJsonConfig;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService;
import uk.gegc.quizmaker.features.attempt.application.AttemptAllowanceService;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptAllowanceServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.AssignedScenarioParticipantFlow;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptStartServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.FixedFormMaterializerImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.PracticeLanguageCapture;
import uk.gegc.quizmaker.features.attempt.application.impl.PublicationAttemptEntryReader;
import uk.gegc.quizmaker.features.attempt.application.impl.QuestionSelectionServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.RetakeEligibilityServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.SectionedAttemptStart;
import uk.gegc.quizmaker.features.attempt.config.SectionedStartProperties;
import uk.gegc.quizmaker.features.attempt.application.AttemptExpiryService;
import uk.gegc.quizmaker.features.attempt.application.AttemptSubmissionService;
import uk.gegc.quizmaker.features.attempt.application.AttemptTerminalSubmission;
import uk.gegc.quizmaker.features.attempt.application.AttemptReadFactsService;
import uk.gegc.quizmaker.features.attempt.application.ParticipantAttemptViewService;
import uk.gegc.quizmaker.features.attempt.application.ParticipantViewDisclosureReader;
import uk.gegc.quizmaker.features.attempt.application.ParticipantViewMediaReader;
import uk.gegc.quizmaker.features.attempt.application.NavigationService;
import uk.gegc.quizmaker.features.attempt.application.SectionExecutionPolicyService;
import uk.gegc.quizmaker.features.attempt.application.SectionProgressService;
import uk.gegc.quizmaker.features.attempt.application.StructuredFormMaterializer;
import uk.gegc.quizmaker.features.attempt.application.StructuredFormMaterializer.Command;
import uk.gegc.quizmaker.features.attempt.application.SubmissionResponseFinalizer;
import uk.gegc.quizmaker.features.attempt.application.SubmittedAttemptSource;
import uk.gegc.quizmaker.features.attempt.application.impl.*;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedFormException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FormMaterializationException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout;
import uk.gegc.quizmaker.features.attempt.domain.model.navigation.FlatNavigation.Cursor;
import uk.gegc.quizmaker.features.attempt.domain.model.navigation.NavigationException;
import uk.gegc.quizmaker.features.attempt.domain.model.ordering.OptionOrderException;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.SelectionPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.SelectionMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AnswerChangeMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.DeliveryMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.NavigationMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.NavigationPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.NavigationRules;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.TimingMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.TimingPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraft;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.BuiltInPracticePreset;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.AllowedChoices;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.Choice;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.OverrideSource;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.SelectionChoice;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.EditableResponsesChoice;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.DraftsChoice;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.DeliveryChoice;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.NavigationChoice;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.TimingChoice;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.SourceOverrides;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.TimeoutScope;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicyException;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionCommandException;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress.Phase;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress.Transition;
import uk.gegc.quizmaker.features.attempt.domain.model.submission.AttemptSubmissionException;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Key;
import uk.gegc.quizmaker.features.attempt.domain.model.snapshot.PolicySnapshot;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubject;
import uk.gegc.quizmaker.features.attempt.domain.model.trace.ExecutionTrace;
import uk.gegc.quizmaker.features.attempt.infra.policy.CanonicalPolicyFormat;
import uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StratifiedQuestionSelection.Allocation;
import uk.gegc.quizmaker.features.attempt.infra.selection.SelectionEvidenceJson;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.StratifiedQuotas;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.StratifiedQuotas.Bucket;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.StratifiedQuotas.Share;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StructuredQuestionSelection.*;
import uk.gegc.quizmaker.features.attempt.domain.repository.FixedFormRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.FormOptionOrderRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.NavigationRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptAccessRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptTimingRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.StructuredFormRepository;
import uk.gegc.quizmaker.features.attempt.infra.repository.*;
import uk.gegc.quizmaker.features.documentProcess.infra.repository.JdbcDocumentTextSelection;
import uk.gegc.quizmaker.features.question.application.QuestionRevisionContractService;
import uk.gegc.quizmaker.features.question.application.QuestionContracts;
import uk.gegc.quizmaker.features.question.application.contract.v1.BaselineQuestionContracts;
import uk.gegc.quizmaker.features.question.application.contract.v1.FamilyResponseContractV1;
import uk.gegc.quizmaker.features.question.application.contract.v1.FamilyScoringContractV1;
import uk.gegc.quizmaker.features.question.application.contract.v1.MatchingResponseContractV1;
import uk.gegc.quizmaker.features.question.application.contract.v1.MatchingScoringContractV1;
import uk.gegc.quizmaker.features.question.application.contract.v1.SupportedQuestionContracts;
import uk.gegc.quizmaker.features.question.application.impl.QuestionContractRegistryImpl;
import uk.gegc.quizmaker.features.question.application.impl.QuestionRevisionContractServiceImpl;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.contract.QuestionContractBinding;
import uk.gegc.quizmaker.features.question.infra.repository.JdbcQuestionContractBindingRepository;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionCaseBlock;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionSection;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuizPublicationRepository;
import uk.gegc.quizmaker.features.quiz.application.impl.QuizPracticeSourceServiceImpl;
import uk.gegc.quizmaker.features.quiz.application.impl.QuizCaseContentServiceImpl;
import uk.gegc.quizmaker.features.quiz.application.QuizPracticeSourceService;
import uk.gegc.quizmaker.features.quiz.application.QuizSectionAuthoring;
import uk.gegc.quizmaker.features.quiz.application.impl.QuizRevisionPublicationServiceImpl;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication;
import uk.gegc.quizmaker.features.quiz.infra.publication.PublicationContent;
import uk.gegc.quizmaker.features.media.application.impl.RetainedImageServiceImpl;
import uk.gegc.quizmaker.features.media.config.MediaStorageProperties;
import uk.gegc.quizmaker.features.question.infra.factory.QuestionHandlerFactory;
import uk.gegc.quizmaker.features.question.infra.handler.FillGapHandler;
import uk.gegc.quizmaker.features.question.infra.handler.McqSingleHandler;
import uk.gegc.quizmaker.features.assignment.application.AssignmentStartContextService;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuizPracticeSourceRepository;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuizRevisionRepository;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuizCaseContentRepository;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuestionSourceScopeRepository;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;

import java.net.URI;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.IntUnaryOperator;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import jakarta.validation.Validation;
import uk.gegc.quizmaker.features.attempt.api.AttemptSubmissionController;
import uk.gegc.quizmaker.features.attempt.api.AttemptSubmissionErrorHandler;
import uk.gegc.quizmaker.features.attempt.api.ResponseAcceptanceController;
import uk.gegc.quizmaker.features.attempt.api.ResponseAcceptanceErrorHandler;
import uk.gegc.quizmaker.features.attempt.application.impl.ResponseAcceptanceServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.SectionResponseAcceptance;
import uk.gegc.quizmaker.features.result.application.impl.ImmediateResultReleaseServiceImpl;
import uk.gegc.quizmaker.features.result.application.impl.ParticipantResultServiceImpl;
import uk.gegc.quizmaker.features.result.application.impl.PublicPracticeResultWorkImpl;
import uk.gegc.quizmaker.features.result.application.impl.ResultDisclosureServiceImpl;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcAutomaticResultRepository;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcPublicPracticeResultWorkRepository;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcResultNotificationEventRepository;
import uk.gegc.quizmaker.features.result.infra.repository.JdbcResultReleaseRepository;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.form.FormMaterializationException.Reason.INPUT_MISMATCH;
import static uk.gegc.quizmaker.features.attempt.domain.model.form.FormMaterializationException.Reason.PERSISTENCE_UNAVAILABLE;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.TimeoutScope.CLOSE_SECTION;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.TimeoutScope.END_ATTEMPT;

@Tag("db-serial")
@Isolated
class StructuredFormMaterializerMySqlIntegrationTest {
    private static final String DB = "structured_form_" + UUID.randomUUID().toString().replace("-", "");
    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");
    private static final UUID OWNER = UUID.randomUUID();
    private static final UUID QUIZ = UUID.randomUUID();
    private static final List<String> FORM_TABLES = List.of("attempt_form", "attempt_form_item", "attempt_form_option_order",
            "attempt_form_structure", "attempt_form_section", "attempt_form_case", "attempt_form_section_item");
    private static JdbcTemplate admin;
    private static JdbcTemplate sql;
    private static NamedParameterJdbcTemplate named;
    private static FormDataSource source;
    private static DataSourceTransactionManager manager;
    private static QuizRevisionRepository revisions;
    private static FixedForm existingFlat;
    private static boolean created;
    private static final jakarta.validation.ValidatorFactory VALIDATION = Validation.buildDefaultValidatorFactory();
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final AttemptPolicyResolverImpl resolver = new AttemptPolicyResolverImpl(new AttemptPresetServiceImpl(), metrics);
    private QuestionRevisionContractService contracts;
    private StructuredFormMaterializer materializer;

    @BeforeAll
    static void migrate() {
        String port = System.getenv().getOrDefault("TEST_MYSQL_PORT", "3306");
        if (!port.matches("[0-9]{1,5}")) throw new IllegalArgumentException("Invalid test MySQL port");
        String base = "jdbc:mysql://127.0.0.1:" + port + "/";
        String options = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&connectTimeout=5000&socketTimeout=30000";
        String user = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root");
        String password = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root");
        admin = new JdbcTemplate(new DriverManagerDataSource(base + options, user, password));
        admin.execute("CREATE DATABASE " + DB + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        created = true;
        source = new FormDataSource(new DriverManagerDataSource(base + DB + options, user, password));
        sql = new JdbcTemplate(source);
        named = new NamedParameterJdbcTemplate(source);
        manager = new DataSourceTransactionManager(source);
        revisions = proxy(new JdbcQuizRevisionRepository(named));
        Flyway.configure().dataSource(source).target("146").load().migrate();
        seedAuthor();
        var flat = revision(0, false);
        revisions.insert(flat);
        existingFlat = form(flat, flat.items().stream().map(QuizRevision.Item::id).toList());
        FixedFormRepository fixedForms = proxy(new JdbcFixedFormRepository(named));
        AttemptTransactions.readCommitted(manager).executeWithoutResult(
                status -> fixedForms.createOrReplay(OWNER, existingFlat));
        Flyway.configure().dataSource(source).target("193").load().migrate();
        var setup = new StructuredFormMaterializerMySqlIntegrationTest();
        try {
            setup.prepare();
            var pending = setup.sectionAttempt(2, true, Duration.ofMinutes(10), null, false, END_ATTEMPT);
            var deadline = NOW.plusSeconds(600);
            var terminal = setup.progression(at(deadline)).applyExpiry(due(pending, 0, 0));
            assertThat(terminal.phase()).isEqualTo(Phase.TERMINAL_REQUIRED);
            assertThat(attemptRows("attempt_expiry_work", pending)).isZero();
            Flyway.configure().dataSource(source).load().migrate();
            assertThat(attemptRows("attempt_section_terminal_work", pending)).isOne();
            assertThat(setup.expiryWorker(at(deadline)).expire(pending.attempt()).outcome())
                    .isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
            assertThat(attemptRows("attempt_section_terminal_work", pending)).isZero();
            assertThat(attemptRows("attempt_finalization_intent", pending)).isOne();
        } finally {
            setup.cleanup();
        }
    }

    @AfterAll
    static void dropCatalog() {
        try {
            if (created) admin.execute("DROP DATABASE " + DB);
        } finally {
            VALIDATION.close();
        }
    }

    @BeforeEach
    void prepare() {
        source.reset();
        contracts = questionContracts();
        materializer = service(contracts);
    }

    @Test
    void preparedSectionJourneyPublishesOneResultAfterFinishOrExpiry() throws Exception {
        var launch = publishLaunch(2, true);
        var body = startBody(launch.revision().id(), launch.flat().version());
        var json = new ObjectMapper();
        var initial = startMvc(launch.settings(true), at(NOW), true);
        var fixture = startJourney(initial, launch, "finish-journey", body);
        String path = "/api/v2/attempts/" + fixture.attempt();
        var paused = startMvc(launch.settings(false), at(NOW), false);
        paused.perform(startRequest(launch, "finish-journey", body)).andExpect(status().isOk())
                .andExpect(jsonPath("$.replayed").value(true))
                .andExpect(jsonPath("$.attemptId").value(fixture.attempt().toString()));
        paused.perform(get(path + "/sections/progress")).andExpect(status().isOk())
                .andExpect(jsonPath("$.sectionTiming.effectiveDeadline").value(NOW.plusSeconds(600).toString()));

        var question = launch.revision().items().get(0).question();
        var answer = json.createObjectNode().put("formItemId", fixture.item(0).toString()).put("expectedStateVersion", 1);
        answer.putObject("response").put("type", "MCQ_SINGLE").put("selectedOptionId", question.options().get(0).id().toString());
        paused.perform(journeyCommand(path + "/responses", "answer-before-delivery", answer.toString()))
                .andExpect(status().isNotFound());
        paused.perform(firstSectionRequest(path, "grammar")).andExpect(status().isOk());
        var shown = paused.perform(get(path)).andExpect(status().isOk())
                .andExpect(jsonPath("$.allowedActions").value(org.hamcrest.Matchers.hasItem("SUBMIT_ANSWER")))
                .andReturn().getResponse().getContentAsString();
        assertThat(shown).contains("Grammar shared case").doesNotContain("Vocabulary hidden case", "correctAnswer");
        var accepted = json.readTree(paused.perform(journeyCommand(path + "/responses", "answer", answer.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.feedback").doesNotExist())
                .andReturn().getResponse().getContentAsString());
        assertThat(acceptedRows(fixture)).isOne();

        openVocabulary(paused, fixture);
        paused.perform(journeyCommand(path + "/responses", "answer", answer.toString())).andExpect(status().isOk())
                .andExpect(jsonPath("$.replayed").value(true))
                .andExpect(jsonPath("$.acceptedResponseId").value(accepted.path("acceptedResponseId").asText()));
        answer.put("expectedStateVersion", stateVersion(fixture));
        paused.perform(journeyCommand(path + "/responses", "closed-grammar", answer.toString())).andExpect(status().isNotFound());
        assertThat(acceptedRows(fixture)).isOne();

        var later = startMvc(launch.settings(false), at(NOW.plusSeconds(180)), false);
        later.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.items").doesNotExist());
        later.perform(get(path + "/sections/progress")).andExpect(status().isOk())
                .andExpect(jsonPath("$.sectionTiming.effectiveDeadline").value(NOW.plusSeconds(600).toString()))
                .andExpect(jsonPath("$.sectionTiming.serverTime").value(NOW.plusSeconds(180).toString()));
        later.perform(journeyCommand(path + "/navigation/next", "vocabulary",
                nextBody(fixture, 1, 2))).andExpect(status().isOk())
                .andExpect(jsonPath("$.formItemId").value(fixture.item(1).toString()));
        var finish = json.createObjectNode().put("expectedStateVersion", stateVersion(fixture))
                .put("sectionId", fixture.section(1).toString()).put("expectedSectionVersion", 2)
                .put("completionConfirmed", false);
        later.perform(journeyCommand(path + "/submit", "cancel", finish.toString())).andExpect(status().isUnprocessableEntity());
        assertThat(attemptRows("attempt_submission", fixture)).isZero();
        finish.put("completionConfirmed", true);
        var submitted = json.readTree(later.perform(journeyCommand(path + "/submit", "finish", finish.toString()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        later.perform(journeyCommand(path + "/submit", "finish", finish.toString())).andExpect(status().isOk())
                .andExpect(jsonPath("$.replayed").value(true))
                .andExpect(jsonPath("$.submissionId").value(submitted.path("submissionId").asText()));
        later.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.result").doesNotExist());

        var reached = new AtomicInteger();
        source.beforeSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_result_notification_event")) {
                reached.incrementAndGet();
                throw new SQLException("Synthetic release event failure", "08006");
            }
        };
        try {
            resultWorker(at(NOW.plusSeconds(181))).processBatch(20, null);
        } finally {
            source.beforeSql = null;
        }
        assertThat(reached.get()).isOne();
        assertThat(attemptRows("attempt_automatic_result", fixture)).isOne();
        assertThat(releaseRows(fixture, "attempt_result_release")).isZero();
        later.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.result").doesNotExist());
        resultWorker(at(NOW.plusSeconds(182))).processBatch(20, null);
        resultWorker(at(NOW.plusSeconds(183))).processBatch(20, null);
        assertReleased(later, fixture, 1);

        authenticate(launchUser(true));
        later.perform(get(path)).andExpect(status().isNotFound());
        authenticateOwner();

        var secondStart = NOW.plusSeconds(300);
        var secondMvc = startMvc(launch.settings(true), at(secondStart), true);
        var expired = startJourney(secondMvc, launch, "expiry-journey", body);
        openVocabulary(secondMvc, expired);
        var deadline = secondStart.plusSeconds(600);
        var atDeadline = startMvc(launch.settings(false), at(deadline), false);
        var expiryPath = "/api/v2/attempts/" + expired.attempt();
        atDeadline.perform(journeyCommand(expiryPath + "/navigation/next", "late-vocabulary",
                nextBody(expired, 0, 2))).andExpect(status().isConflict());
        assertThat(delivered(expired, expired.item(1))).isFalse();
        var expiration = expiryWorker(at(deadline)).expire(expired.attempt());
        assertThat(expiration.outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
        var repeatedExpiry = expiryWorker(at(deadline)).expire(expired.attempt());
        assertThat(repeatedExpiry.outcome()).isEqualTo(AttemptExpiryService.Outcome.REPLAYED);
        assertThat(repeatedExpiry.acknowledgement()).isEqualTo(expiration.acknowledgement());
        resultWorker(at(deadline)).processBatch(20, null);
        assertReleased(atDeadline, expired, 0);
    }

    @ParameterizedTest
    @CsvSource({"true,true", "true,false", "false,true"})
    void invalidSectionGapAnswerRollsBackCallerAndAssociatesOnlyDeliveredItem(boolean duplicate, boolean deliver) throws Exception {
        var launch = publishLaunch(2, true, null, QuestionType.FILL_GAP);
        var mvc = startMvc(launch.settings(true), at(NOW), true);
        var fixture = startJourney(mvc, launch, "gap-journey", startBody(launch.revision().id(), launch.flat().version()));
        var path = "/api/v2/attempts/" + fixture.attempt();
        if (deliver) mvc.perform(firstSectionRequest(path, "gap")).andExpect(status().isOk());

        var body = new ObjectMapper().createObjectNode().put("formItemId", fixture.item(0).toString()).put("expectedStateVersion", 1);
        var gaps = body.putObject("response").put("type", "FILL_GAP").putArray("answers");
        gaps.addObject().put("gapId", duplicate ? 1 : 999).put("answer", "invalid-gap-fixture-value");
        if (duplicate) gaps.addObject().put("gapId", 1).put("answer", "invalid-gap-fixture-value");
        if (duplicate && deliver) {
            mvc.perform(journeyCommand(path + "/responses", "gap-answer", body.toString()))
                    .andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.invalidField.formItemId").value(fixture.item(0).toString()))
                    .andExpect(jsonPath("$.invalidField.field").value("ANSWERS"));
        }

        sql.execute("CREATE TABLE IF NOT EXISTS section_response_rollback_probe (id BINARY(16) PRIMARY KEY) ENGINE=InnoDB");
        var marker = UUID.randomUUID().toString();
        var before = responseEvidence(fixture);
        var caught = new AtomicReference<org.springframework.mock.web.MockHttpServletResponse>();
        var rollbackOnly = new java.util.concurrent.atomic.AtomicBoolean();
        var failure = catchThrowable(() -> rc().executeWithoutResult(transaction -> {
            sql.update("INSERT INTO section_response_rollback_probe VALUES (UUID_TO_BIN(?))", marker);
            try {
                // The HTTP advice handles the rejection while the outer transaction is still open.
                caught.set(mvc.perform(journeyCommand(path + "/responses", "gap-answer", body.toString()))
                        .andReturn().getResponse());
            } catch (Exception unexpected) {
                throw new IllegalStateException(unexpected);
            }
            rollbackOnly.set(transaction.isRollbackOnly());
        }));

        var reply = caught.get();
        assertThat(reply.getStatus()).isEqualTo(422);
        var envelope = new ObjectMapper().readTree(reply.getContentAsString());
        assertThat(envelope.path("code").asText()).isEqualTo("RESPONSE_INVALID_INPUT");
        assertThat(reply.getContentAsString()).doesNotContain("invalid-gap-fixture-value");
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM section_response_rollback_probe WHERE id=UUID_TO_BIN(?)",
                Integer.class, marker)).isZero();
        assertThat(rollbackOnly).isTrue();
        assertThat(failure).isInstanceOf(org.springframework.transaction.UnexpectedRollbackException.class);
        assertThat(responseEvidence(fixture)).isEqualTo(before);
        if (deliver) {
            assertThat(envelope.path("invalidField").path("formItemId").asText()).isEqualTo(fixture.item(0).toString());
            assertThat(envelope.path("invalidField").path("field").asText()).isEqualTo("ANSWERS");
        } else {
            assertThat(envelope.has("invalidField")).isFalse();
            mvc.perform(firstSectionRequest(path, "deliver-after-rejection")).andExpect(status().isOk());
        }

        gaps.removeAll();
        gaps.addObject().put("gapId", 1).put("answer", "Paris");
        mvc.perform(journeyCommand(path + "/responses", "gap-answer", body.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(false));
        assertThat(acceptedRows(fixture)).isOne();
    }

    @ParameterizedTest
    @CsvSource({
            "FROM quiz_revisions r LEFT JOIN quiz_revision_items,2006,503,UNAVAILABLE",
            "FROM question_revision_contract_bindings b,2006,503,UNAVAILABLE",
            "FROM attempt_section_step,1213,503,RETRYABLE",
            "FROM attempt_section_step,1205,409,IN_PROGRESS",
            "FROM attempt_section_step,2006,503,UNAVAILABLE",
            "FROM attempt_timing WHERE,1213,503,RETRYABLE",
            "FROM attempt_timing WHERE,1205,409,IN_PROGRESS",
            "FROM attempt_timing WHERE,2006,503,UNAVAILABLE"
    })
    void sectionResponsePreservesReachedDatabaseFailureAndExactRetry(String checkpoint, int vendorCode,
                                                                    int httpStatus, String reason) throws Exception {
        var launch = publishLaunch(2, true, Duration.ofMinutes(25));
        var mvc = startMvc(launch.settings(true), at(NOW), true);
        var fixture = startJourney(mvc, launch, "response-fault", startBody(launch.revision().id(), launch.flat().version()));
        var path = "/api/v2/attempts/" + fixture.attempt();
        mvc.perform(firstSectionRequest(path, "grammar")).andExpect(status().isOk());
        var json = new ObjectMapper();
        var body = json.createObjectNode().put("formItemId", fixture.item(0).toString()).put("expectedStateVersion", 1);
        body.putObject("response").put("type", "MCQ_SINGLE")
                .put("selectedOptionId", launch.revision().items().get(0).question().options().get(0).id().toString());
        var request = body.toString();

        var before = responseEvidence(fixture);
        var reached = new AtomicInteger();
        var sqlState = switch (vendorCode) {
            case 1213 -> "40001";
            case 1205 -> "HY000";
            default -> "08006";
        };
        source.beforeSql = (statement, connection) -> {
            if (statement.contains(checkpoint)) {
                reached.incrementAndGet();
                throw new SQLException("synthetic-section-response-sql-fault", sqlState, vendorCode);
            }
        };
        org.springframework.mock.web.MockHttpServletResponse rejected;
        try {
            rejected = mvc.perform(journeyCommand(path + "/responses", "answer-fault", request))
                    .andReturn().getResponse();
        } finally {
            source.beforeSql = null;
        }
        assertThat(reached).hasValue(1);
        assertThat(responseEvidence(fixture)).isEqualTo(before);
        assertThat(rejected.getStatus()).isEqualTo(httpStatus);
        assertThat(rejected.getContentAsString()).doesNotContain("synthetic-section-response-sql-fault", checkpoint);
        var error = json.readTree(rejected.getContentAsString());
        assertThat(error.path("code").asText()).isEqualTo("RESPONSE_" + reason);
        assertThat(error.has("invalidField")).isFalse();

        var restarted = startMvc(launch.settings(true), at(NOW), true);
        var accepted = json.readTree(restarted.perform(journeyCommand(path + "/responses", "answer-fault", request))
                .andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(false))
                .andReturn().getResponse().getContentAsString());
        restarted.perform(journeyCommand(path + "/responses", "answer-fault", request))
                .andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(true))
                .andExpect(jsonPath("$.acceptedResponseId").value(accepted.path("acceptedResponseId").asText()));
        assertThat(acceptedRows(fixture)).isOne();
    }

    private static List<Long> responseEvidence(SectionFixture fixture) {
        return List.of(stateVersion(fixture), (long) acceptedRows(fixture),
                (long) attemptRows("attempt_trace_event", fixture),
                sql.queryForObject("SELECT COUNT(*) FROM attempt_command_receipt", Long.class));
    }

    private SectionFixture startJourney(org.springframework.test.web.servlet.MockMvc mvc, LaunchFixture launch,
                                        String key, String body) throws Exception {
        var ack = new ObjectMapper().readTree(mvc.perform(startRequest(launch, key, body)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        var layout = materializer.find(OWNER, UUID.fromString(ack.path("formId").asText())).orElseThrow();
        return new SectionFixture(UUID.fromString(ack.path("attemptId").asText()), layout, launch.revision());
    }

    private static void openVocabulary(org.springframework.test.web.servlet.MockMvc mvc, SectionFixture fixture) throws Exception {
        String path = "/api/v2/attempts/" + fixture.attempt();
        mvc.perform(journeyCommand(path + "/sections/" + fixture.section(0) + "/submit", "close-grammar",
                "{\"expectedSectionVersion\":0,\"completionConfirmed\":true}")).andExpect(status().isOk());
        mvc.perform(journeyCommand(path + "/sections/continue", "open-vocabulary",
                "{\"expectedSectionVersion\":1}")).andExpect(status().isOk());
    }

    private static String nextBody(SectionFixture fixture, long navigation, long section) {
        return new ObjectMapper().createObjectNode().put("expectedStateVersion", stateVersion(fixture))
                .put("expectedNavigationVersion", navigation).put("expectedSectionVersion", section).toString();
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder journeyCommand(
            String path, String key, String body) {
        return post(path).header("Idempotency-Key", key + "-" + path.split("/")[4])
                .contentType("application/json").content(body);
    }

    private static void assertReleased(org.springframework.test.web.servlet.MockMvc mvc,
                                       SectionFixture fixture, int earned) throws Exception {
        mvc.perform(get("/api/v2/attempts/" + fixture.attempt())).andExpect(status().isOk())
                .andExpect(jsonPath("$.execution").value("SUBMITTED"))
                .andExpect(jsonPath("$.result.totalScore.earned").value(earned))
                .andExpect(jsonPath("$.result.totalScore.possible").value(4))
                .andExpect(jsonPath("$.result.items").doesNotExist()).andExpect(jsonPath("$.result.reviewAvailable").doesNotExist())
                .andExpect(jsonPath("$.items").doesNotExist());
        for (var table : List.of("attempt_submission", "attempt_finalization_intent", "attempt_automatic_result"))
            assertThat(attemptRows(table, fixture)).isOne();
        assertThat(releaseRows(fixture, "attempt_result_release")).isOne();
        assertThat(releaseRows(fixture, "attempt_result_notification_event")).isOne();
    }

    private static int releaseRows(SectionFixture fixture, String table) {
        String reference = table.equals("attempt_result_notification_event") ? "target_id" : "result_id";
        return sql.queryForObject("SELECT COUNT(*) FROM " + table
                + " evidence JOIN attempt_automatic_result grade ON grade.id=evidence." + reference + " WHERE grade.attempt_id=UUID_TO_BIN(?)",
                Integer.class, fixture.attempt().toString());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void startsPublishedGrammarAndRecoversTheSavedFormAfterRepublishing(boolean timed) throws Exception {
        var launch = publishLaunch(timed ? 2 : 5, timed);
        var body = startBody(launch.revision().id(), launch.flat().version());
        var mvc = startMvc(launch.settings(true), at(NOW), true);
        var flat = revisions.findById(OWNER, launch.flat().revision().id()).orElseThrow();
        contracts.bind(OWNER, flat.id(), bindings(flat));
        var flatAck = new ObjectMapper().readTree(mvc.perform(startRequest(launch, "flat",
                        startBody(flat.id(), launch.flat().version())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sectionProgressUrl").doesNotExist())
                .andReturn().getResponse().getContentAsString());
        var ack = new ObjectMapper().readTree(mvc.perform(startRequest(launch, "grammar", body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(false))
                .andExpect(jsonPath("$.stateVersion").value(1)).andReturn().getResponse().getContentAsString());
        var attempt = UUID.fromString(ack.path("attemptId").asText());
        var form = UUID.fromString(ack.path("formId").asText());
        String path = "/api/v2/attempts/" + attempt;
        assertThat(ack.path("sectionProgressUrl").asText()).isEqualTo(path + "/sections/progress");
        assertThat(ack.path("quizRevisionId").asText()).isEqualTo(launch.revision().id().toString());
        var layout = materializer.find(OWNER, form).orElseThrow();
        var fixture = new SectionFixture(attempt, layout, launch.revision());
        assertThat(layout.policyId()).isEqualTo(launch.policy());
        assertThat(layout.sections()).extracting(StructuredFormLayout.Section::sourceId)
                .containsExactlyElementsOf(launch.revision().sections().stream().map(RevisionSection::id).toList());
        var grammarCase = launch.revision().caseBlocks().get(0);
        assertThat(layout.members()).filteredOn(member -> grammarCase.id().equals(member.caseId()))
                .extracting(StructuredFormLayout.Membership::sourceItemId).containsExactlyElementsOf(grammarCase.itemIds());
        assertThat(launchRows(launch, "attempt_form_structure")).isOne();
        assertThat(launchRows(launch, "attempt_section_start_binding")).isOne();
        assertThat(sectionRows(fixture)).isZero();
        assertThat(delivered(fixture, fixture.item(0))).isFalse();
        assertThat(sql.queryForObject("SELECT public_practice FROM attempt_start_binding WHERE attempt_id=UUID_TO_BIN(?)",
                Boolean.class, flatAck.path("attemptId").asText())).isTrue();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_start_binding WHERE attempt_id=UUID_TO_BIN(?)",
                Integer.class, attempt.toString())).isZero();

        var later = at(NOW.plusSeconds(180));
        var restarted = startMvc(launch.settings(false), later, false);
        var replay = restarted.perform(startRequest(launch, "grammar", body)).andExpect(status().isOk())
                .andExpect(jsonPath("$.attemptId").value(attempt.toString())).andExpect(jsonPath("$.formId").value(form.toString()))
                .andExpect(jsonPath("$.sectionProgressUrl").value(path + "/sections/progress"))
                .andExpect(jsonPath("$.replayed").value(true)).andReturn();
        assertThat(replay.getResponse().getContentAsString()).doesNotContain("Grammar shared case", "Vocabulary", "correctAnswer");
        startMvc(launch.settings(false), later, true).perform(startRequest(launch, "paused", body))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("TARGET_EXECUTION_TEMPORARILY_PAUSED"));
        mvc.perform(startRequest(launch, "grammar-duplicate-active", body)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("START_ACTIVE_ATTEMPT"));
        var progress = restarted.perform(get(path + "/sections/progress")).andExpect(status().isOk())
                .andExpect(jsonPath("$.activeSectionId").value(fixture.section(0).toString()))
                .andExpect(jsonPath("$.sectionVersion").value(0));
        if (timed) {
            progress.andExpect(jsonPath("$.sectionTiming.serverTime").value("2026-11-20T12:03:00Z"))
                    .andExpect(jsonPath("$.sectionTiming.effectiveDeadline").value("2026-11-20T12:10:00Z"));
            startMvc(launch.settings(true), at(NOW.plusSeconds(600)), true).perform(firstSectionRequest(path, "at-deadline"))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NAVIGATION_INACTIVE"));
            assertThat(delivered(fixture, fixture.item(0))).isFalse();
        } else {
            progress.andExpect(jsonPath("$.sectionTiming").doesNotExist());
            assertThat(attemptRows("attempt_section_timing", fixture)).isZero();
        }
        restarted.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.items").doesNotExist());
        restarted.perform(firstSectionRequest(path, "first")).andExpect(status().isOk())
                .andExpect(jsonPath("$.formItemId").value(fixture.item(0).toString()));
        var delivered = restarted.perform(get(path)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(delivered).contains("Grammar shared case")
                .doesNotContain(launch.revision().items().get(2).question().questionText(), "Vocabulary hidden case", "correctAnswer");

        sql.update("UPDATE quizzes SET title=? WHERE quiz_id=UUID_TO_BIN(?)",
                "Languages revised " + launch.quiz(), launch.quiz().toString());
        var next = flatPublisher().publish(new QuizPublication.Command(1, launch.quiz(), UUID.randomUUID(),
                launch.flat().version(), launch.questionIds())).publication();
        assertThat(next.version()).isEqualTo(launch.flat().version() + 1);
        mvc.perform(startRequest(launch, "new-stale", body)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("START_STALE_PUBLICATION"));
        mvc.perform(startRequest(launch, "grammar", startBody(launch.revision().id(), next.version())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("START_CONFLICT"));
        restarted.perform(startRequest(launch, "grammar", body)).andExpect(status().isOk())
                .andExpect(jsonPath("$.formId").value(form.toString()));
        var mismatched = new SectionedStartProperties(true, launch.quiz(), next.revision().id(), next.version(),
                launch.revision().id(), launch.policy());
        startMvc(mismatched, later, true).perform(startRequest(launch, "mismatched-structure",
                startBody(launch.revision().id(), next.version()))).andExpect(status().isNotFound());

        var reader = launchUser(false);
        authenticate(reader);
        mvc.perform(startRequest(launch, "unauthorized", body)).andExpect(status().isNotFound());
        restarted.perform(get(path + "/sections/progress")).andExpect(status().isNotFound());
        authenticateOwner();
        sql.update("""
                DELETE rp FROM role_permissions rp JOIN roles r ON r.role_id=rp.role_id
                JOIN permissions p ON p.permission_id=rp.permission_id
                WHERE r.role_name='FORM_STRUCTURE_TEST' AND p.permission_name='ATTEMPT_CREATE'
                """);
        try {
            restarted.perform(startRequest(launch, "grammar", body)).andExpect(status().isNotFound());
        } finally {
            grantSectionWrite();
        }
        assertThat(launchRows(launch, "attempt_section_start_binding")).isOne();
        assertThat(launchRows(launch, "attempt_form_structure")).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"INSERT INTO attempt_trace_stream", "UPDATE attempt_command_receipt SET status='COMMITTED'"})
    void sectionStartRollsBackReachedWritesAndRecoversWithTheOriginalRequest(String checkpoint) throws Exception {
        var launch = publishLaunch(2, true);
        var mvc = startMvc(launch.settings(true), at(NOW), true);
        var request = startRequest(launch, "rollback", startBody(launch.revision().id(), launch.flat().version()));
        var reached = new AtomicBoolean();
        source.beforeSql = (statement, connection) -> {
            if (!statement.stripLeading().startsWith(checkpoint)) return;
            assertThat(launchRows(launch, "attempt_form_structure")).isOne();
            if (checkpoint.startsWith("UPDATE")) {
                assertThat(sql.queryForObject("""
                        SELECT COUNT(*) FROM attempt_section_timing t
                        JOIN attempt_section_start_binding b ON b.attempt_id=t.attempt_id WHERE b.revision_id=UUID_TO_BIN(?)
                        """, Integer.class, launch.revision().id().toString())).isOne();
            }
            reached.set(true);
            throw new SQLException("Synthetic section launch failure", "08006", 2006);
        };
        try {
            mvc.perform(request).andExpect(status().isServiceUnavailable());
        } finally {
            source.reset();
        }
        assertThat(reached).isTrue();
        for (var table : List.of("attempt_form_structure", "attempt_section_start_binding", "attempt_policy_snapshot",
                "attempt_section_allowance_scope", "attempt_section_start_guard")) {
            assertThat(launchRows(launch, table)).as(table).isZero();
        }
        mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(false));
        mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(true));
        assertThat(launchRows(launch, "attempt_section_start_binding")).isOne();
        assertThat(launchRows(launch, "attempt_form_structure")).isOne();
    }

    @Test
    void sectionStartSerializesIdenticalCommandsWithoutStallingAnIndependentEditor() throws Exception {
        var launch = publishLaunch(2, true);
        var editor = launchUser(true);
        var mvc = startMvc(launch.settings(true), at(NOW), true);
        var body = startBody(launch.revision().id(), launch.flat().version());
        var release = new CountDownLatch(1);
        var written = new CountDownLatch(1);
        var duplicateReached = new CountDownLatch(1);
        var duplicateReserved = new AtomicBoolean();
        var duplicateThread = new java.util.concurrent.atomic.AtomicReference<Thread>();
        source.beforeSql = (sqlText, connection) -> {
            if (Thread.currentThread() != duplicateThread.get()) return;
            if (sqlText.stripLeading().startsWith("INSERT INTO attempt_section_start_guard")) duplicateReached.countDown();
            if (sqlText.stripLeading().startsWith("INSERT INTO attempt_command_receipt")) duplicateReserved.set(true);
        };
        var pool = Executors.newFixedThreadPool(3);
        try {
            var first = pool.submit(() -> {
                authenticateOwner();
                try {
                    return rc().execute(transaction -> {
                        var ack = startAcknowledgement(mvc, launch, "same", body, false);
                        written.countDown();
                        awaitLaunch(release);
                        return ack;
                    });
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            awaitLaunch(written);
            var duplicate = pool.submit(() -> {
                duplicateThread.set(Thread.currentThread());
                authenticateOwner();
                try { return startAcknowledgement(mvc, launch, "same", body, true); }
                finally { SecurityContextHolder.clearContext(); }
            });
            awaitLaunch(duplicateReached);
            var independent = pool.submit(() -> {
                authenticate(editor);
                try { return startAcknowledgement(mvc, launch, "same", body, false); }
                finally { SecurityContextHolder.clearContext(); }
            });
            var editorAck = independent.get(10, TimeUnit.SECONDS);
            assertThat(first.isDone()).isFalse();
            assertThat(duplicate.isDone()).isFalse();
            assertThat(duplicateReserved).isFalse();
            assertThat(sql.queryForObject("""
                    SELECT COUNT(*) FROM attempt_section_start_binding WHERE attempt_id=UUID_TO_BIN(?) AND user_id=UUID_TO_BIN(?)
                    """, Integer.class, editorAck.path("attemptId").asText(), editor.toString())).isOne();
            release.countDown();
            var ownerAck = first.get(10, TimeUnit.SECONDS);
            assertThat(duplicate.get(10, TimeUnit.SECONDS).path("attemptId")).isEqualTo(ownerAck.path("attemptId"));
            assertThat(duplicateReserved).isTrue();
            assertThat(editorAck.path("attemptId")).isNotEqualTo(ownerAck.path("attemptId"));
            assertThat(launchRows(launch, "attempt_form_structure")).isEqualTo(2);
            assertThat(launchRows(launch, "attempt_section_start_binding")).isEqualTo(2);
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
            source.reset();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void sectionStartReconcilesBothUnknownCommitOutcomes(boolean committed) throws Exception {
        var launch = publishLaunch(2, true);
        var mvc = startMvc(launch.settings(true), at(NOW), true);
        var body = startBody(launch.revision().id(), launch.flat().version());
        var ready = new AtomicBoolean();
        var reached = new AtomicBoolean();
        source.beforeSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("UPDATE attempt_command_receipt SET status='COMMITTED'")) ready.set(true);
        };
        FormDataSource.CommitHook fault = connection -> {
            if (!ready.get() || !reached.compareAndSet(false, true)) return;
            if (!committed) connection.rollback();
            throw new SQLException("Synthetic lost commit acknowledgement", "08006", 2006);
        };
        if (committed) source.afterCommit = fault;
        else source.beforeCommit = fault;
        try {
            mvc.perform(startRequest(launch, "uncertain", body)).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("START_UNKNOWN_OUTCOME"));
        } finally {
            source.reset();
        }
        assertThat(reached).isTrue();
        assertThat(launchRows(launch, "attempt_section_start_binding")).isEqualTo(committed ? 1 : 0);
        var restarted = startMvc(launch.settings(true), at(NOW.plusSeconds(180)), true);
        startAcknowledgement(restarted, launch, "uncertain", body, committed);
        assertThat(launchRows(launch, "attempt_form_structure")).isOne();
        assertThat(launchRows(launch, "attempt_section_start_binding")).isOne();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void sectionStartRejectsMissingCaseTextBeforeStartingTheClock(int caseIndex) throws Exception {
        var launch = publishLaunch(2, true);
        var revisionId = launch.revision().id().toString();
        var missing = launch.revision().caseBlocks().get(caseIndex);
        var body = startBody(launch.revision().id(), launch.flat().version());
        var tables = List.of("attempt_section_start_guard", "attempt_section_allowance_scope",
                "attempt_section_start_binding", "attempt_command_receipt", "attempt_policy_snapshot", "attempt_form",
                "attempt_form_structure", "attempt_lifecycle_state", "attempt_trace_stream", "attempt_timing",
                "attempt_section_timing");
        var before = tables.stream().map(table -> sql.queryForObject("SELECT COUNT(*) FROM " + table, Long.class)).toList();
        // Published bindings are immutable. Simulate a partial loss in this disposable schema only.
        sql.execute("DROP TRIGGER revision_case_text_no_delete");
        try {
            assertThat(sql.update("""
                    DELETE FROM quiz_revision_case_texts WHERE quiz_revision_id=UUID_TO_BIN(?) AND case_id=UUID_TO_BIN(?)
                    """, revisionId, missing.id().toString())).isOne();
        } finally {
            sql.execute("""
                    CREATE TRIGGER revision_case_text_no_delete BEFORE DELETE ON quiz_revision_case_texts
                    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Published case text is immutable'
                    """);
        }
        assertThat(sql.queryForObject("""
                SELECT COUNT(*) FROM quiz_revision_case_texts WHERE quiz_revision_id=UUID_TO_BIN(?)
                """, Integer.class, revisionId)).isOne();

        var mvc = startMvc(launch.settings(true), at(NOW), true);
        var denial = mvc.perform(startRequest(launch, "missing-case", body))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("START_MATERIAL_UNAVAILABLE"))
                .andExpect(jsonPath("$.attemptId").doesNotExist()).andReturn().getResponse().getContentAsString();
        assertThat(denial).doesNotContain(missing.id().toString(), "Grammar shared case", "Vocabulary hidden case");
        for (int index = 0; index < tables.size(); index++) {
            String table = tables.get(index);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM " + table, Long.class)).as(table).isEqualTo(before.get(index));
        }

        assertThat(sql.update("""
                INSERT INTO quiz_revision_case_texts(quiz_revision_id,case_id,stimulus_revision_id,source_kind)
                VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),'DIRECT')
                """, revisionId, missing.id().toString(), missing.stimulusRevisionId().toString())).isOne();
        var repaired = startMvc(launch.settings(true), at(NOW.plusSeconds(180)), true);
        var started = startAcknowledgement(repaired, launch, "missing-case", body, false);
        String path = "/api/v2/attempts/" + started.path("attemptId").asText();
        repaired.perform(get(path + "/sections/progress")).andExpect(status().isOk())
                .andExpect(jsonPath("$.sectionTiming.serverTime").value("2026-11-20T12:03:00Z"))
                .andExpect(jsonPath("$.sectionTiming.startsAt").value("2026-11-20T12:03:00Z"))
                .andExpect(jsonPath("$.sectionTiming.effectiveDeadline").value("2026-11-20T12:13:00Z"));
        repaired.perform(firstSectionRequest(path, "first-after-repair")).andExpect(status().isOk());
    }

    @Test
    void sectionStartReadsTheBankInBatchesAndReplayReadsOnlyBoundedEvidence() throws Exception {
        var small = measureSectionLaunch(2);
        var large = measureSectionLaunch(12);
        assertThat(large.freshSelects()).isEqualTo(small.freshSelects());
        assertThat(large.freshRows()).isGreaterThan(small.freshRows());
        assertThat(large.replaySelects()).isEqualTo(small.replaySelects());
        assertThat(large.replayRows()).isEqualTo(small.replayRows());
        assertThat(large.replayBytes()).isEqualTo(small.replayBytes());
    }

    @Test
    void untimedSectionStillHonorsTheSavedOuterDeadline() throws Exception {
        var outerDuration = Duration.ofMinutes(5);
        var launch = publishLaunch(2, false, outerDuration);
        var settings = launch.settings(true);
        var mvc = startMvc(settings, at(NOW), true);
        var ack = startAcknowledgement(mvc, launch, "outer-limit",
                startBody(launch.revision().id(), launch.flat().version()), false);
        var attempt = UUID.fromString(ack.path("attemptId").asText());
        AttemptTimingRepository timing = proxy(new JdbcAttemptTimingRepository(named));
        var saved = rc().execute(transaction -> timing.read(attempt).orElseThrow());
        assertThat(saved.effectiveDeadline()).isEqualTo(NOW.plus(outerDuration));
        String path = "/api/v2/attempts/" + attempt;
        var atDeadline = startMvc(settings, at(NOW.plus(outerDuration)), true);
        atDeadline.perform(get(path + "/sections/progress")).andExpect(status().isOk())
                .andExpect(jsonPath("$.sectionTiming").doesNotExist());
        atDeadline.perform(firstSectionRequest(path, "outer-deadline")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NAVIGATION_INACTIVE"));
        assertThat(sql.queryForObject("""
                SELECT COUNT(*) FROM attempt_trace_event WHERE attempt_id=UUID_TO_BIN(?) AND event_type='QUESTION_DELIVERED'
                """, Integer.class, attempt.toString())).isZero();
    }

    private record LaunchReadCost(int freshSelects, long freshRows, int replaySelects, long replayRows, long replayBytes) {}

    private LaunchReadCost measureSectionLaunch(int sectionCount) throws Exception {
        var launch = publishLaunch(sectionCount, true);
        var body = startBody(launch.revision().id(), launch.flat().version());
        var invalid = new SectionedStartProperties(true, launch.quiz(), launch.flat().revision().id(),
                launch.flat().version(), launch.revision().id(), UUID.randomUUID());
        startMvc(invalid, at(NOW), true).perform(startRequest(launch, "bad-policy", body))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("START_UNSUPPORTED_CAPABILITY"));
        assertThat(launchRows(launch, "attempt_form_structure")).isZero();
        var mvc = startMvc(launch.settings(true), at(NOW), true);
        source.reset();
        source.measureRows = true;
        startAcknowledgement(mvc, launch, "measured", body, false);
        assertThat(source.selects.stream().filter(query -> query.contains("quiz_revision_case_texts")).toList())
                .singleElement().satisfies(query -> assertThat(query).startsWith("SELECT c.id\n").doesNotContain("s.passage"));
        int freshSelects = source.selects.size();
        long freshRows = source.returnedRows.get();
        source.reset();
        source.measureRows = true;
        startAcknowledgement(mvc, launch, "measured", body, true);
        var cost = new LaunchReadCost(freshSelects, freshRows, source.selects.size(), source.returnedRows.get(),
                source.returnedBytes.get());
        assertThat(source.selects).noneMatch(query -> query.contains("quiz_revision_items")
                || query.contains("section_execution_policies") || query.contains("attempt_form_section_item")
                || query.contains("quiz_revision_case_texts"));
        source.reset();
        return cost;
    }

    @Test void stratifiedSectionStartKeepsTheWholeCaseAndReplaysTheSavedLayout() {
        var quotas = new StratifiedQuotas(1, UUID.randomUUID(), List.of(new Share(new Bucket(null, 2), 10_000)));
        var selection = SelectionPolicy.from(QuestionSelection.Configuration.stratified(2, quotas));
        var launch = publishLaunch(2, false, null, QuestionType.MCQ_SINGLE, selection);
        var body = startBody(launch.revision().id(), launch.flat().version());
        var ack = startAcknowledgement(startMvc(launch.settings(true), at(NOW), true), launch, "stratified-case", body, false);
        var form = UUID.fromString(ack.path("formId").asText());
        var layout = materializer.find(OWNER, form).orElseThrow();
        var eligibleCase = launch.revision().caseBlocks().get(0);
        assertThat(layout.cases()).extracting(StructuredFormLayout.CaseBlock::sourceId).containsExactly(eligibleCase.id());
        assertThat(layout.members()).extracting(StructuredFormLayout.Membership::sourceItemId)
                .containsExactlyElementsOf(eligibleCase.itemIds());
        var saved = rc().execute(status -> new JdbcFixedFormRepository(named).findSelection(OWNER, form).orElseThrow());
        assertThat(saved.configuration()).isEqualTo(selection.configuration());
        assertThat(saved.matchesItems(eligibleCase.itemIds())).isTrue();
        assertThat(ack.toString()).doesNotContain("quotas", "allocation", "Grammar shared case", "Vocabulary hidden case");
        var replay = startAcknowledgement(startMvc(launch.settings(false), at(NOW.plusSeconds(1)), false),
                launch, "stratified-case", body, true);
        assertThat(replay.path("formId")).isEqualTo(ack.path("formId"));
        assertThat(launchRows(launch, "attempt_form_structure")).isOne();
    }

    @Test void publicationRejectsAnOddCountForARevisionWithOnlyAtomicPairs() {
        var quotas = new StratifiedQuotas(1, UUID.randomUUID(),
                List.of(new Share(new Bucket(null, 2), 1_000), new Share(new Bucket(null, 4), 9_000)));
        var selection = SelectionPolicy.from(QuestionSelection.Configuration.stratified(21, quotas));
        int before = sql.queryForObject("SELECT COUNT(*) FROM section_execution_policies", Integer.class);
        assertThatThrownBy(() -> publishLaunch(22, false, null, QuestionType.MCQ_SINGLE, selection))
                .isInstanceOfSatisfying(SectionExecutionPolicyException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(SectionExecutionPolicyException.Reason.INVALID_POLICY));
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM section_execution_policies", Integer.class)).isEqualTo(before);
    }

    @Test void publishedSixtyCaseBankStartsAndReplaysAnExactSixtyQuestionForm() throws Exception {
        assertPublishedSixtyCaseBank(index -> 1 + index / 24);
    }

    @Test void publishedMixedDifficultyPairCycleStartsAndReplaysAnExactSixtyQuestionForm() throws Exception {
        assertPublishedSixtyCaseBank(index -> 1 + (index / 2 + index % 2) % 5);
    }

    private void assertPublishedSixtyCaseBank(IntUnaryOperator gradeAtPosition) {
        var shares = IntStream.rangeClosed(1, 5).mapToObj(grade -> new Share(new Bucket(null, grade), 2_000)).toList();
        var quotas = new StratifiedQuotas(1, UUID.randomUUID(), shares);
        var selection = SelectionPolicy.from(QuestionSelection.Configuration.stratified(60, quotas));
        var launch = publishLaunch(60, false, null, QuestionType.MCQ_SINGLE, selection, gradeAtPosition);
        assertThat(launch.revision().items()).hasSize(120);
        assertThat(launch.revision().caseBlocks()).hasSize(60);
        var body = startBody(launch.revision().id(), launch.flat().version());
        var start = startAcknowledgement(startMvc(launch.settings(true), at(NOW), true), launch, "five-grades", body, false);
        var formId = UUID.fromString(start.path("formId").asText());
        var saved = rc().execute(status -> new JdbcFixedFormRepository(named).findSelection(OWNER, formId).orElseThrow());
        assertThat(saved.random().candidateCount()).isEqualTo(120);
        assertThat(saved.allocation()).hasSize(60);
        for (var share : shares) {
            assertThat(saved.allocation().stream().filter(place -> place.bucket().equals(share.bucket()))).hasSize(12);
        }
        var selected = saved.allocation().stream().map(Allocation::itemId).collect(java.util.stream.Collectors.toSet());
        assertThat(launch.revision().caseBlocks()).allSatisfy(group -> assertThat(selected.contains(group.itemIds().get(0)))
                .isEqualTo(selected.contains(group.itemIds().get(1))));

        var replay = startAcknowledgement(startMvc(launch.settings(false), at(NOW.plusSeconds(1)), false),
                launch, "five-grades", body, true);
        assertThat(replay.path("formId")).isEqualTo(start.path("formId"));
        assertThat(launchRows(launch, "attempt_form_structure")).isOne();
    }

    @Test void sectionMaterializationRejectsAWholeCaseFromTheWrongDifficulty() {
        var selection = onlyEasy(2);
        var launch = publishLaunch(2, false, null, QuestionType.MCQ_SINGLE, selection);
        var revision = launch.revision();
        var wrongCase = revision.caseBlocks().get(1).itemIds();
        var draft = command(revision, launch.policy(), wrongCase);
        var evidence = new QuestionSelection.Evidence(1, 1, revision.id(), revision.schemaVersion(), selection.configuration(),
                new QuestionSelection.RandomEvidence(1, new QuestionSelection.SelectionContext(1, UUID.randomUUID()),
                        1, "0".repeat(64), revision.items().size(), 2),
                wrongCase.stream().map(id -> new Allocation(id, selection.quotas().shares().get(0).bucket())).toList());
        assertSelectionRejectedBeforeWrite(new Command(draft.form(), draft.policyId(), draft.candidates(),
                draft.selection(), draft.constraints(), evidence));
    }

    @Test void sectionMaterializationRejectsABankSizeThatDisagreesWithItsRevisionOrWithItsEligiblePool() {
        var selection = onlyEasy(2);
        var launch = publishLaunch(2, false, null, QuestionType.MCQ_SINGLE, selection);
        var revision = launch.revision();
        var chosen = revision.caseBlocks().get(0).itemIds();
        var draft = command(revision, launch.policy(), chosen);
        var allocation = chosen.stream().map(id -> new Allocation(id, selection.quotas().shares().get(0).bucket())).toList();
        var context = new QuestionSelection.SelectionContext(1, UUID.randomUUID());
        var smallerBank = new QuestionSelection.Evidence(1, 1, revision.id(), revision.schemaVersion(),
                selection.configuration(), new QuestionSelection.RandomEvidence(1, context, 1, "0".repeat(64), 3, 2), allocation);
        assertSelectionRejectedBeforeWrite(new Command(draft.form(), draft.policyId(), draft.candidates(),
                draft.selection(), draft.constraints(), smallerBank));

        var fullBank = new QuestionSelection.Evidence(1, 1, revision.id(), revision.schemaVersion(),
                selection.configuration(), new QuestionSelection.RandomEvidence(1, context, 1, "0".repeat(64), 4, 2), allocation);
        var excluded = new Constraints(draft.constraints().source(), List.of(), List.of(revision.caseBlocks().get(1).itemIds().get(0)));
        assertSelectionRejectedBeforeWrite(new Command(draft.form(), draft.policyId(), draft.candidates(),
                draft.selection(), excluded, fullBank));
    }

    @Test void sectionedReplayRejectsMissingQuotaEvidence() throws Exception {
        var launch = publishLaunch(2, false, null, QuestionType.MCQ_SINGLE, onlyEasy(2));
        var body = startBody(launch.revision().id(), launch.flat().version());
        var mvc = startMvc(launch.settings(true), at(NOW), true);
        var ack = startAcknowledgement(mvc, launch, "missing-quota-proof", body, false);
        assertThat(sql.update("DELETE FROM attempt_form_selection WHERE form_id=UUID_TO_BIN(?)",
                ack.path("formId").asText())).isOne();
        mvc.perform(startRequest(launch, "missing-quota-proof", body))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("START_MATERIAL_UNAVAILABLE"));
        assertThat(launchRows(launch, "attempt_form_structure")).isOne();
    }

    @Test void sectionExpiryDoesNotFinalizeAnAttemptWithAnIncorrectCandidateCount() throws Exception {
        var launch = publishLaunch(2, true, null, QuestionType.MCQ_SINGLE, onlyEasy(2));
        var body = startBody(launch.revision().id(), launch.flat().version());
        var ack = startAcknowledgement(startMvc(launch.settings(true), at(NOW), true), launch, "expiry-bank", body, false);
        var form = UUID.fromString(ack.path("formId").asText());
        var attempt = UUID.fromString(ack.path("attemptId").asText());
        var fixture = new SectionFixture(attempt, materializer.find(OWNER, form).orElseThrow(), launch.revision());
        var due = due(fixture, 0, 0);
        var later = at(due.deadline().plusSeconds(1));
        var clean = rc().execute(status -> new JdbcFixedFormRepository(named).findSelection(OWNER, form).orElseThrow());
        assertThat(clean.random().candidateCount()).isEqualTo(4);
        var corrupted = new QuestionSelection.Evidence(clean.version(), clean.inputVersion(), clean.quizRevisionId(),
                clean.revisionSchemaVersion(), clean.configuration(), new QuestionSelection.RandomEvidence(1,
                clean.random().context(), clean.random().keyVersion(), clean.random().seedFingerprint(), 3, 2), clean.allocation());
        String update = "UPDATE attempt_form_selection SET evidence_json=? WHERE form_id=UUID_TO_BIN(?)";
        assertThat(sql.update(update, SelectionEvidenceJson.encode(corrupted), form.toString())).isOne();

        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> progression(later).applyExpiry(due))
                .isInstanceOfSatisfying(SectionCommandException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(SectionCommandException.Reason.CORRUPT));
        var worker = expiryWorker(later);
        assertThatThrownBy(() -> worker.expire(attempt)).isInstanceOfSatisfying(AttemptExpiryService.Failure.class,
                failure -> assertThat(failure.reason()).isEqualTo(AttemptExpiryService.Failure.Reason.CORRUPT));
        assertThat(sectionRows(fixture)).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_submission WHERE attempt_id=UUID_TO_BIN(?)",
                Integer.class, attempt.toString())).isZero();

        assertThat(sql.update(update, SelectionEvidenceJson.encode(clean), form.toString())).isOne();
        var expired = worker.expire(attempt);
        assertThat(expired.outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
        var submission = expired.acknowledgement().resultId();
        grading(later).finalizePublicPractice(submission);
        publicResultRelease(later).releasePublicPractice(submission);
        assertThat(releaseRows(fixture, "attempt_result_release")).isOne();
    }

    private static SelectionPolicy onlyEasy(int count) {
        var quotas = new StratifiedQuotas(1, UUID.randomUUID(), List.of(new Share(new Bucket(null, 2), 10_000)));
        return SelectionPolicy.from(QuestionSelection.Configuration.stratified(count, quotas));
    }

    private static com.fasterxml.jackson.databind.JsonNode startAcknowledgement(
            org.springframework.test.web.servlet.MockMvc mvc, LaunchFixture launch, String key, String body, boolean replayed) {
        try {
            return new ObjectMapper().readTree(mvc.perform(startRequest(launch, key, body))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(replayed))
                    .andReturn().getResponse().getContentAsString());
        } catch (Exception failure) {
            throw new AssertionError("Section start request failed", failure);
        }
    }

    private static void awaitLaunch(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Section start rendezvous was interrupted", interrupted);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void sectionNavigationReadsOnlyDeliveredAcceptedAnswersFromClosedSections(boolean allowRevisit) throws Exception {
        var clock = at(NOW);
        var policy = new NavigationPolicy(NavigationMode.FREE, new NavigationRules(1, false, allowRevisit));
        var fixture = sectionAttempt(3, false, null, null, true, CLOSE_SECTION, null, policy, null);
        var sections = progression(clock);
        var accepted = fixture.item(0);
        var pending = fixture.item(0, 1);
        var active = fixture.item(1);
        var future = fixture.item(2);
        authenticateOwner();
        recordSectionDelivery(fixture, accepted, null);
        recordSectionDelivery(fixture, pending, null);

        var mvc = navigationMvc(clock);
        var originalRequest = navigationRequest(fixture, pending, "before-close-pending");
        for (var request : List.of(navigationRequest(fixture, accepted, "before-close-accepted"), originalRequest)) {
            mvc.perform(request).andExpect(status().isOk())
                    .andExpect(jsonPath("$.allowedActions[1]").value("NAVIGATE_TO_ITEM"))
                    .andExpect(jsonPath("$.navigation").doesNotExist())
                    .andExpect(jsonPath("$.replayed").value(false));
        }
        saveSectionResponses(fixture, sections, clock, true);
        sections.submit(fixture.submit(0, 0, true, "close"));
        sections.continueSection(new SectionProgressService.Continuation(fixture.attempt(), 1, navigationKey(fixture, "open")));
        recordSectionDelivery(fixture, active, null);
        mvc.perform(navigationRequest(fixture, active, "active")).andExpect(status().isOk())
                .andExpect(jsonPath("$.formItemId").value(active.toString()))
                .andExpect(jsonPath("$.allowedActions[1]").value("NAVIGATE_TO_ITEM"));

        var deniedCount = navigationRows(fixture);
        navigationMvc(clock).perform(originalRequest).andExpect(status().isOk())
                .andExpect(jsonPath("$.formItemId").value(pending.toString()))
                .andExpect(jsonPath("$.allowedActions[1]").value("NAVIGATE_TO_ITEM"))
                .andExpect(jsonPath("$.replayed").value(true));
        var unknown = UUID.randomUUID();
        for (var target : List.of(pending, fixture.item(1, 1), future, unknown)) {
            var body = mvc.perform(navigationRequest(fixture, target, "hidden-" + target))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NAVIGATION_NOT_FOUND"))
                    .andExpect(header().string("Cache-Control", "no-store")).andReturn().getResponse().getContentAsString();
            assertThat(body).doesNotContain(target.toString(), "Author-only", "correctAnswer");
        }
        assertThat(navigationRows(fixture)).isEqualTo(deniedCount);
        var readback = navigate(fixture, accepted, null, "readback");
        if (allowRevisit) {
            mvc.perform(navigationRequest(fixture, accepted, "readback")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.formItemId").value(accepted.toString()))
                    .andExpect(jsonPath("$.allowedActions[0]").value("VIEW_ATTEMPT"))
                    .andExpect(jsonPath("$.allowedActions.length()").value(1))
                    .andExpect(jsonPath("$.navigation").doesNotExist()).andExpect(jsonPath("$.items").doesNotExist());
            assertThat(navigator(clock).navigate(readback).replayed()).isTrue();
            assertThat(navigationRows(fixture)).isEqualTo(deniedCount + 1);
        } else {
            mvc.perform(navigationRequest(fixture, accepted, "readback")).andExpect(status().isNotFound());
            assertThat(navigationRows(fixture)).isEqualTo(deniedCount);
        }
        rc().executeWithoutResult(tx -> {
            assertSectionFailure(SectionCommandException.Reason.NOT_FOUND,
                    () -> sections.requireWritableItem(fixture.attempt(), accepted, NOW));
            tx.setRollbackOnly();
        });
        assertThat(sections.read(fixture.attempt()).activeSectionId()).isEqualTo(fixture.section(1));
        assertThat(acceptedRows(fixture)).isOne();
        var outsider = UUID.randomUUID();
        sql.update("INSERT INTO users(user_id,username,email,password) VALUES(UUID_TO_BIN(?),?,?,?)",
                outsider.toString(), outsider.toString(), outsider + "@example.invalid", "fixture");
        sql.update("""
                INSERT INTO user_roles(user_id,role_id)
                SELECT UUID_TO_BIN(?),role_id FROM roles WHERE role_name='FORM_STRUCTURE_TEST'
                """, outsider.toString());
        authenticate(outsider);
        assertNavigationFailure(NavigationException.Reason.NOT_FOUND, () -> navigator(clock).navigate(readback));
        SecurityContextHolder.clearContext();
        assertNavigationFailure(NavigationException.Reason.UNAUTHENTICATED, () -> navigator(clock).navigate(readback));
    }

    @ParameterizedTest
    @CsvSource({
            "END_ATTEMPT, 3, false, EXPIRED",
            "CLOSE_SECTION, 2, false, EXPIRED",
            "CLOSE_SECTION, 3, false, SECTION_CLOSED",
            "CLOSE_SECTION, 3, true, EXPIRED"
    })
    void sectionNavigationUsesEffectiveDeadlineBeforeAndAfterWorker(TimeoutScope scope, int count,
            boolean overallDeadline, AttemptExpiryService.Outcome workerOutcome) throws Exception {
        var start = at(NOW);
        var duration = Duration.ofMinutes(10);
        var policy = new NavigationPolicy(NavigationMode.FREE, new NavigationRules(1, false, true));
        var fixture = sectionAttempt(count, false, duration, null, false, scope,
                overallDeadline ? duration : null, policy, null);
        var sections = progression(start);
        var target = fixture.item(0);
        authenticateOwner();
        recordSectionDelivery(fixture, target, null);
        recordAcceptedResponse(fixture, target, sections, start);
        sections.submit(fixture.submit(0, 0, true, "deadline-close-first"));
        sections.continueSection(new SectionProgressService.Continuation(fixture.attempt(), 1,
                navigationKey(fixture, "deadline-open-second")));
        var deadline = NOW.plus(duration);
        var original = navigationRequest(fixture, target, "on-time");
        navigationMvc(at(deadline.minusNanos(1_000))).perform(original).andExpect(status().isOk())
                .andExpect(jsonPath("$.allowedActions.length()").value(1))
                .andExpect(jsonPath("$.replayed").value(false));
        int before = navigationRows(fixture);

        boolean terminal = workerOutcome == AttemptExpiryService.Outcome.EXPIRED;
        var boundary = navigationMvc(at(deadline));
        var late = at(deadline.plusSeconds(1));
        var lateMvc = navigationMvc(late);
        if (terminal) {
            boundary.perform(navigationRequest(fixture, target, "at-deadline"))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NAVIGATION_INACTIVE"));
            lateMvc.perform(navigationRequest(fixture, target, "before-worker"))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NAVIGATION_INACTIVE"));
        } else {
            boundary.perform(navigationRequest(fixture, target, "at-deadline"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.allowedActions.length()").value(1));
            lateMvc.perform(navigationRequest(fixture, target, "before-worker"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.allowedActions.length()").value(1));
        }
        assertThat(navigationRows(fixture)).isEqualTo(before + (terminal ? 0 : 2));
        assertThat(sectionRows(fixture)).isEqualTo(2);
        assertThat(expiryWorker(late).expire(fixture.attempt()).outcome()).isEqualTo(workerOutcome);

        var afterWorker = navigationMvc(late).perform(navigationRequest(fixture, target, "after-worker"));
        if (terminal) {
            afterWorker.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NAVIGATION_INACTIVE"));
        } else {
            afterWorker.andExpect(status().isOk()).andExpect(jsonPath("$.allowedActions.length()").value(1));
        }
        navigationMvc(late).perform(original).andExpect(status().isOk())
                .andExpect(jsonPath("$.allowedActions[0]").value("VIEW_ATTEMPT"))
                .andExpect(jsonPath("$.allowedActions.length()").value(1))
                .andExpect(jsonPath("$.replayed").value(true));
        assertThat(navigationRows(fixture)).isEqualTo(before + (terminal ? 0 : 3));
        assertThat(sectionRows(fixture)).isEqualTo(3);
        assertThat(acceptedRows(fixture)).isOne();
    }

    @ParameterizedTest
    @CsvSource({
            "3, 0, 10, 0, 20",
            "3, 5, 10, 5, 25",
            "4, 5, 7, 2, 34",
            "3, 5, 7, 0, 17"
    })
    void sectionNavigationRejectsFreshReadbackAfterConsecutiveDeadlines(
            int count, int globalBreakMinutes, int finalDurationMinutes, int finalBreakMinutes, int terminalMinute)
            throws Exception {
        var clock = at(NOW);
        var maximumBreak = globalBreakMinutes == 0 ? null : Duration.ofMinutes(globalBreakMinutes);
        var policy = new NavigationPolicy(NavigationMode.FREE, new NavigationRules(1, false, true));
        var fixture = sectionAttempt(count, false, Duration.ofMinutes(10), maximumBreak, false,
                CLOSE_SECTION, null, policy, null, revision -> {
                    SectionPolicyResolution.BreakOverride finalBreak = finalBreakMinutes == globalBreakMinutes ? null
                            : finalBreakMinutes == 0 ? new SectionPolicyResolution.DisableBreak()
                            : new SectionPolicyResolution.LimitBreak(Duration.ofMinutes(finalBreakMinutes));
                    var last = revision.sections().get(count - 1);
                    return List.of(new SectionPolicyResolution.SectionOverride(last.id(),
                            Duration.ofMinutes(finalDurationMinutes), finalBreak, null));
                });
        var sections = progression(clock);
        var target = fixture.item(0);
        authenticateOwner();
        recordSectionDelivery(fixture, target, null);
        recordAcceptedResponse(fixture, target, sections, clock);
        sections.submit(fixture.submit(0, 0, true, "close-first"));
        // An explicit continuation starts the second section now, even when a break was allowed.
        sections.continueSection(new SectionProgressService.Continuation(fixture.attempt(), 1,
                navigationKey(fixture, "open-second")));

        var cutoff = NOW.plus(Duration.ofMinutes(terminalMinute));
        var onTime = navigationRequest(fixture, target, "original-readback");
        navigationMvc(at(cutoff.minusNanos(1_000))).perform(onTime).andExpect(status().isOk())
                .andExpect(jsonPath("$.allowedActions.length()").value(1))
                .andExpect(jsonPath("$.replayed").value(false));
        int receipts = sectionReceipts(fixture);
        var late = at(cutoff.plusSeconds(1));
        navigationMvc(at(cutoff)).perform(navigationRequest(fixture, target, "at-terminal-cutoff"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NAVIGATION_INACTIVE"));
        navigationMvc(late).perform(navigationRequest(fixture, target, "late-before-worker"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NAVIGATION_INACTIVE"));
        assertThat(sectionRows(fixture)).isEqualTo(2);
        assertThat(sectionReceipts(fixture)).isEqualTo(receipts);
        assertThat(navigationRows(fixture)).isOne();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_section_timing WHERE attempt_id=UUID_TO_BIN(?)",
                Integer.class, fixture.attempt().toString())).isEqualTo(2);

        var worker = expiryWorker(late);
        for (int index = 1; index < count; index++) {
            var expected = index == count - 1 ? AttemptExpiryService.Outcome.EXPIRED
                    : AttemptExpiryService.Outcome.SECTION_CLOSED;
            assertThat(worker.expire(fixture.attempt()).outcome()).isEqualTo(expected);
            navigationMvc(late).perform(navigationRequest(fixture, target, "after-worker-" + index))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NAVIGATION_INACTIVE"));
        }
        var last = rc().execute(tx -> new JdbcSectionProgressRepository(named).latest(fixture.attempt()).orElseThrow());
        assertThat(last.effectiveAt()).isEqualTo(cutoff);
        navigationMvc(late).perform(onTime).andExpect(status().isOk())
                .andExpect(jsonPath("$.allowedActions[0]").value("VIEW_ATTEMPT"))
                .andExpect(jsonPath("$.allowedActions.length()").value(1))
                .andExpect(jsonPath("$.replayed").value(true));
        assertThat(sectionReceipts(fixture)).isEqualTo(receipts);
        assertThat(navigationRows(fixture)).isOne();
    }

    @Test
    void sectionNavigationStopsDeadlineProjectionAtAnUntimedSection() throws Exception {
        var clock = at(NOW);
        var policy = new NavigationPolicy(NavigationMode.FREE, new NavigationRules(1, false, true));
        var fixture = sectionAttempt(4, false, null, null, false, CLOSE_SECTION, null, policy, null,
                revision -> List.of(1, 3).stream().map(index -> new SectionPolicyResolution.SectionOverride(
                        revision.sections().get(index).id(), Duration.ofMinutes(10), null, null)).toList());
        var sections = progression(clock);
        var target = fixture.item(0);
        authenticateOwner();
        recordSectionDelivery(fixture, target, null);
        recordAcceptedResponse(fixture, target, sections, clock);
        sections.submit(fixture.submit(0, 0, true, "close-first"));
        sections.continueSection(new SectionProgressService.Continuation(fixture.attempt(), 1,
                navigationKey(fixture, "open-second")));

        var late = at(NOW.plus(Duration.ofHours(1)));
        var mvc = navigationMvc(late);
        mvc.perform(navigationRequest(fixture, target, "before-untimed-handoff")).andExpect(status().isOk());
        var worker = expiryWorker(late);
        assertThat(worker.expire(fixture.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.SECTION_CLOSED);
        assertThat(worker.expire(fixture.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.NOT_DUE);
        mvc.perform(navigationRequest(fixture, target, "after-untimed-handoff")).andExpect(status().isOk());
        assertThat(sectionRows(fixture)).isEqualTo(3);
        assertThat(navigationRows(fixture)).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sectionNavigationRejectsReplayWhenTraceEvidenceDisagrees(boolean changeEventId) throws Exception {
        var clock = at(NOW);
        var policy = new NavigationPolicy(NavigationMode.FREE, new NavigationRules(1, false, true));
        var fixture = sectionAttempt(2, false, null, null, false, CLOSE_SECTION, null, policy, null);
        var target = fixture.item(0);
        authenticateOwner();
        recordSectionDelivery(fixture, target, null);
        var request = navigationRequest(fixture, target, "corrupt-trace-target");
        navigationMvc(clock).perform(request).andExpect(status().isOk())
                .andExpect(jsonPath("$.allowedActions[1]").value("NAVIGATE_TO_ITEM"))
                .andExpect(jsonPath("$.replayed").value(false));
        navigationMvc(clock).perform(request).andExpect(status().isOk())
                .andExpect(jsonPath("$.allowedActions[1]").value("NAVIGATE_TO_ITEM"))
                .andExpect(jsonPath("$.replayed").value(true));

        if (changeEventId) {
            var event = sql.queryForObject("""
                    SELECT BIN_TO_UUID(event_id) FROM attempt_trace_event
                    WHERE attempt_id=UUID_TO_BIN(?) AND event_id=command_id AND event_type='ITEM_NAVIGATED'
                    """, String.class, fixture.attempt().toString());
            var replacement = UUID.randomUUID().toString();
            assertThat(sql.update("UPDATE attempt_trace_event SET event_id=UUID_TO_BIN(?) WHERE event_id=UUID_TO_BIN(?)",
                    replacement, event)).isOne();
            assertThat(sql.queryForObject("""
                    SELECT COUNT(*) FROM attempt_trace_identity i
                    JOIN attempt_trace_event e ON e.attempt_id=i.attempt_id AND e.sequence_number=i.sequence_number
                    WHERE i.event_id=UUID_TO_BIN(?) AND e.event_id=UUID_TO_BIN(?)
                    """, Integer.class, event, replacement)).isOne();
        } else {
            assertThat(sql.update("""
                    UPDATE attempt_trace_event SET item_id=UUID_TO_BIN(?)
                    WHERE attempt_id=UUID_TO_BIN(?) AND event_id=command_id AND event_type='ITEM_NAVIGATED'
                    """, fixture.item(0, 1).toString(), fixture.attempt().toString())).isOne();
        }
        navigationMvc(clock).perform(request).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("NAVIGATION_CORRUPT"))
                .andExpect(jsonPath("$.allowedActions").doesNotExist());
        assertThat(sectionReceipts(fixture)).isOne();
        assertThat(navigationRows(fixture)).isOne();
    }

    @Test
    void sectionNavigationReplaysUnmarkedFreeReceiptWithItsOriginalActions() throws Exception {
        var clock = at(NOW);
        var policy = new NavigationPolicy(NavigationMode.FREE, new NavigationRules(1, false, true));
        var fixture = sectionAttempt(2, false, null, null, false, CLOSE_SECTION, null, policy, null);
        var target = fixture.item(0);
        authenticateOwner();
        recordSectionDelivery(fixture, target, null);
        var request = navigationRequest(fixture, target, "unmarked-free");
        var command = navigate(fixture, target, null, "unmarked-free");
        var receipts = new CommandReceiptServiceImpl(new JdbcCommandReceiptRepository(named), manager, clock, metrics);
        var input = CanonicalCommandInput.fingerprint(1, new ObjectMapper().createObjectNode());
        // Persist the pre-marker receipt shape with a separately allocated trace event ID.
        rc().executeWithoutResult(tx -> {
            var granted = participantAccess(identity(metrics), proxy(new JdbcAttemptAccessRepository(named)))
                    .requireSectionAccess(fixture.attempt(), uk.gegc.quizmaker.features.attempt.application.AttemptAccessService.Operation.VIEW);
            receipts.execute(new CommandReceipt.Request(1, OWNER, fixture.attempt(), AttemptCommands.Type.NAVIGATE_TO_ITEM,
                    target, command.expectedStateVersion(), command.key(), input), () -> { }, id -> {
                new JdbcNavigationRepository(named).record(new NavigationRepository.Result(id, fixture.attempt(), target, null));
                new ExecutionTraceServiceImpl(new JdbcExecutionTraceRepository(named), manager, clock, metrics).append(
                        new ExecutionTrace.Scope(fixture.attempt(), granted.policySnapshotId(), fixture.layout().formId()),
                        new ExecutionTrace.Event(1, UUID.randomUUID(), ExecutionTrace.Type.ITEM_NAVIGATED,
                                ExecutionTrace.Actor.PARTICIPANT,
                                new ExecutionTrace.Data(id, target, null, null, ExecutionTrace.ReasonCode.NAVIGATED)));
                return new CommandReceipt.Acknowledgement(1, fixture.attempt(), id, command.expectedStateVersion());
            });
        });
        progression(clock).submit(fixture.submit(0, 0, true, "unmarked-close"));
        navigationMvc(clock).perform(request).andExpect(status().isOk())
                .andExpect(jsonPath("$.formItemId").value(target.toString()))
                .andExpect(jsonPath("$.allowedActions[0]").value("VIEW_ATTEMPT"))
                .andExpect(jsonPath("$.allowedActions.length()").value(1))
                .andExpect(jsonPath("$.replayed").value(true));
        assertThat(navigationRows(fixture)).isOne();
    }

    @ParameterizedTest
    @CsvSource({
            "move, UPDATE attempt_navigation SET",
            "record, INSERT INTO attempt_navigation_result",
            "result, FROM attempt_navigation_result n"
    })
    void sectionNavigationSanitizesReachedRepositoryFailures(String operation, String sqlFragment) {
        var clock = at(NOW);
        var rules = new NavigationPolicy(NavigationMode.SEQUENTIAL, new NavigationRules(1, true, true));
        var fixture = sectionAttempt(2, false, null, null, false, CLOSE_SECTION, null, rules, DeliveryMode.ONE_AT_A_TIME);
        var first = fixture.item(0);
        var second = fixture.item(0, 1);
        authenticateOwner();
        recordSectionDelivery(fixture, first, new Cursor(fixture.layout().formId(), first, 1));
        var request = new NavigationService.NextCommand(fixture.attempt(), stateVersion(fixture), 1,
                navigationKey(fixture, "sanitized-" + operation));
        var reached = new AtomicInteger();
        source.beforeSql = (statement, connection) -> {
            if (statement.contains(sqlFragment) && reached.getAndIncrement() == 0) {
                var failure = new SQLException("private-navigation-driver", "08006");
                failure.initCause(new IllegalStateException("private-navigation-cause"));
                failure.setNextException(new SQLException("private-navigation-chain"));
                throw failure;
            }
        };
        var logger = (Logger) LoggerFactory.getLogger(TransactionInterceptor.class);
        var previous = logger.getLevel();
        var logs = new ListAppender<ILoggingEvent>();
        logs.start();
        logger.addAppender(logs);
        logger.setLevel(Level.TRACE);
        try {
            assertNavigationFailure(NavigationException.Reason.UNAVAILABLE, () -> navigator(clock).next(request));
            assertThat(reached.get()).isOne();
            assertThat(logs.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains("JdbcNavigationRepository." + operation, "after exception", "Database operation failed"));
            for (var event : logs.list) {
                assertThat(event.getFormattedMessage()).doesNotContain(sqlFragment, "private-navigation-", "SQL [");
                if (event.getThrowableProxy() != null) {
                    assertThat(ThrowableProxyUtil.asString(event.getThrowableProxy()))
                            .doesNotContain(sqlFragment, "private-navigation-", "SQL [");
                }
            }
        } finally {
            source.beforeSql = null;
            logger.detachAppender(logs);
            logger.setLevel(previous);
            logs.stop();
        }

        boolean committed = operation.equals("result");
        assertThat(navigationRows(fixture)).isEqualTo(committed ? 1 : 0);
        assertThat(sectionReceipts(fixture)).isEqualTo(committed ? 1 : 0);
        assertThat(cursor(fixture).currentFormItemId()).isEqualTo(committed ? second : first);
        assertThat(delivered(fixture, second)).isEqualTo(committed);
        var retried = navigator(clock).next(request);
        assertThat(retried.formItemId()).isEqualTo(second);
        assertThat(retried.replayed()).isEqualTo(committed);
        assertThat(navigator(clock).next(request).replayed()).isTrue();
        assertThat(navigationRows(fixture)).isOne();
        assertThat(sectionReceipts(fixture)).isOne();
        assertThat(cursor(fixture).version()).isEqualTo(2);
    }

    @Test
    void sectionNavigationSharesCursorVersionAndRollsBackReachedWrites() throws Exception {
        var clock = at(NOW);
        var policy = new NavigationPolicy(NavigationMode.SEQUENTIAL, new NavigationRules(1, false, true));
        var fixture = sectionAttempt(2, false, null, null, false, CLOSE_SECTION, null, policy, DeliveryMode.ONE_AT_A_TIME);
        authenticateOwner();
        var first = fixture.item(0);
        var second = fixture.item(0, 1);
        recordSectionDelivery(fixture, first, new Cursor(fixture.layout().formId(), first, 1));
        var sections = progression(clock);
        var navigation = navigator(clock);
        assertNavigationFailure(NavigationException.Reason.ANSWER_REQUIRED,
                () -> navigation.next(new NavigationService.NextCommand(fixture.attempt(), stateVersion(fixture), 1,
                        navigationKey(fixture, "answer-required"))));
        recordAcceptedResponse(fixture, first, sections, clock);
        var command = new NavigationService.NextCommand(fixture.attempt(), stateVersion(fixture), 1, navigationKey(fixture, "first"));
        var competitor = new NavigationService.NextCommand(fixture.attempt(), command.expectedStateVersion(), 1,
                navigationKey(fixture, "other"));
        assertNavigationFailure(NavigationException.Reason.NOT_FOUND,
                () -> navigation.navigate(navigate(fixture, second, 1L, "undelivered")));

        rc().executeWithoutResult(tx -> {
            assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("READ-COMMITTED");
            assertThat(navigation.next(command).formItemId()).isEqualTo(second);
            assertThat(delivered(fixture, second)).isTrue();
            tx.setRollbackOnly();
        });
        assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("REPEATABLE-READ");
        assertThat(cursor(fixture).currentFormItemId()).isEqualTo(first);
        assertThat(delivered(fixture, second)).isFalse();
        assertThat(sectionReceipts(fixture)).isZero();

        var reached = new AtomicInteger();
        source.beforeSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_navigation_result")) {
                reached.incrementAndGet();
                throw new SQLException("Synthetic navigation result failure", "08006");
            }
        };
        try {
            assertNavigationFailure(NavigationException.Reason.UNAVAILABLE, () -> navigation.next(command));
        } finally {
            source.beforeSql = null;
        }
        assertThat(reached.get()).isOne();
        assertThat(navigationRows(fixture)).isZero();
        assertThat(sectionReceipts(fixture)).isZero();
        assertThat(cursor(fixture)).isEqualTo(new Cursor(fixture.layout().formId(), first, 1));
        assertThat(delivered(fixture, second)).isFalse();

        var atResultInsert = new CountDownLatch(1);
        var competingAtLock = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var competingThread = new AtomicReference<Thread>();
        source.beforeSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_navigation_result")) {
                atResultInsert.countDown();
                awaitNavigationGate(release);
            }
            if (Thread.currentThread() == competingThread.get() && statement.contains("FROM attempt_lifecycle_state")
                    && statement.contains("FOR UPDATE")) {
                competingAtLock.countDown();
            }
        };
        var workers = Executors.newFixedThreadPool(2);
        try {
            var winner = workers.submit(() -> {
                authenticateOwner();
                return navigator(clock).next(command);
            });
            assertThat(atResultInsert.await(30, TimeUnit.SECONDS)).isTrue();
            var loser = workers.submit(() -> {
                competingThread.set(Thread.currentThread());
                authenticateOwner();
                assertNavigationFailure(NavigationException.Reason.STALE, () -> navigator(clock).next(competitor));
            });
            assertThat(competingAtLock.await(30, TimeUnit.SECONDS)).isTrue();
            release.countDown();
            assertThat(winner.get(30, TimeUnit.SECONDS).formItemId()).isEqualTo(second);
            loser.get(30, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
            source.beforeSql = null;
        }

        assertThat(navigator(clock).next(command).replayed()).isTrue();
        assertThat(navigationRows(fixture)).isOne();
        assertThat(sectionReceipts(fixture)).isOne();
        assertThat(cursor(fixture)).isEqualTo(new Cursor(fixture.layout().formId(), second, 2));
        assertThat(delivered(fixture, second)).isTrue();
        var nextSectionFirst = fixture.item(1);
        assertNavigationFailure(NavigationException.Reason.TRANSITION_DENIED,
                () -> navigation.next(new NavigationService.NextCommand(fixture.attempt(), command.expectedStateVersion(), 2,
                        navigationKey(fixture, "past-end"))));
        sections.submit(fixture.submit(0, 0, true, "close"));
        sections.continueSection(new SectionProgressService.Continuation(fixture.attempt(), 1, navigationKey(fixture, "open")));
        assertNavigationFailure(NavigationException.Reason.TRANSITION_DENIED,
                () -> navigation.next(new NavigationService.NextCommand(fixture.attempt(), command.expectedStateVersion(), 2,
                        navigationKey(fixture, "without-first-delivery"))));
        assertThat(delivered(fixture, nextSectionFirst)).isFalse();
        assertThat(navigationRows(fixture)).isOne();
        var position = new Cursor(fixture.layout().formId(), nextSectionFirst, 3);
        recordSectionDelivery(fixture, nextSectionFirst, position);
        var readback = navigate(fixture, first, 3L, "closed-readback");
        var result = navigation.navigate(readback);
        assertThat(result.formItemId()).isEqualTo(first);
        assertThat(result.cursor()).isNull();
        assertThat(cursor(fixture)).isEqualTo(position);
        assertThat(navigator(clock).navigate(readback).replayed()).isTrue();
        assertThat(acceptedRows(fixture)).isOne();
    }

    @Test
    void participantReadsExactCaseAndKeepsClosedReadbackSeparateFromTheWorkingPosition() throws Exception {
        var clock = at(NOW);
        var policy = new NavigationPolicy(NavigationMode.SEQUENTIAL, new NavigationRules(1, true, true));
        var fixture = sectionAttempt(publishCaseText(revision(4, true), "original passage "), false, null, null, false,
                CLOSE_SECTION, null, policy, DeliveryMode.ONE_AT_A_TIME, ignored -> List.of());
        authenticateOwner();
        var sections = progression(clock);
        var url = "/api/v2/attempts/{attemptId}";
        var mvc = sectionDeliveryMvc(clock);
        mvc.perform(get(url, fixture.attempt()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").doesNotExist())
                .andExpect(jsonPath("$.section.accessibility").doesNotExist())
                .andExpect(jsonPath("$.section.firstDeliveryNavigationVersion").value(0));
        mvc.perform(get(url, fixture.attempt()).param("readbackItemId", ""))
                .andExpect(status().isBadRequest()).andExpect(header().string("Cache-Control", "no-store"));

        var first = firstDelivery(fixture, 0, 0, "grammar-first");
        rc().executeWithoutResult(tx -> {
            assertThat(navigator(clock).next(first).formItemId()).isEqualTo(fixture.item(0));
            assertThat(delivered(fixture, fixture.item(0))).isTrue();
            assertThat(navigationRows(fixture)).isOne();
            tx.setRollbackOnly();
        });
        assertThat(delivered(fixture, fixture.item(0))).isFalse();
        assertThat(navigationRows(fixture)).isZero();
        assertThat(sectionReceipts(fixture)).isZero();
        var contender = firstDelivery(fixture, 0, 0, "concurrent-grammar-first");
        var workers = Executors.newFixedThreadPool(2);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try {
            var futures = List.of(first, contender).stream().map(command -> workers.submit(() -> {
                authenticateOwner();
                ready.countDown();
                awaitNavigationGate(start);
                try {
                    return navigator(clock).next(command).formItemId();
                } catch (NavigationException rejected) {
                    assertThat(rejected.reason()).isEqualTo(NavigationException.Reason.STALE);
                    return null;
                }
            })).toList();
            assertThat(ready.await(30, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            var winner = futures.get(0).get(30, TimeUnit.SECONDS);
            var other = futures.get(1).get(30, TimeUnit.SECONDS);
            assertThat(Arrays.asList(winner, other)).containsExactlyInAnyOrder(fixture.item(0), null);
            assertThat(navigator(clock).next(winner == null ? contender : first).replayed()).isTrue();
        } finally {
            start.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(navigationRows(fixture)).isOne();
        assertThat(sectionReceipts(fixture)).isOne();
        sections.submit(fixture.submit(0, 0, true, "grammar-close"));
        mvc.perform(get(url, fixture.attempt()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.section.phase").value("WAITING"))
                .andExpect(jsonPath("$.items").doesNotExist()).andExpect(jsonPath("$.navigation").doesNotExist());
        sections.continueSection(new SectionProgressService.Continuation(fixture.attempt(), 1, navigationKey(fixture, "reading-open")));
        mvc.perform(get(url, fixture.attempt()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").doesNotExist())
                .andExpect(jsonPath("$.section.firstDeliveryNavigationVersion").value(1));
        assertNavigationFailure(NavigationException.Reason.STALE,
                () -> navigator(clock).next(firstDelivery(fixture, 0, 1, "delayed-grammar")));

        assertThat(navigator(clock).next(firstDelivery(fixture, 2, 1, "reading-first")).formItemId()).isEqualTo(fixture.item(1));
        publishCaseText(revision(4, true), "replacement passage ");
        authenticateOwner();
        var response = sectionDeliveryMvc(clock).perform(get(url, fixture.attempt()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(fixture.item(1).toString()))
                .andExpect(jsonPath("$.items[0].accessibility.responseField").value("SELECTED_OPTION_ID"))
                .andExpect(jsonPath("$.section.accessibility.instruction").value("SECTION_CONTENT"))
                .andExpect(jsonPath("$.section.accessibility.labelAvailability").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.section.cases[0].text").value("original passage 0"))
                .andExpect(jsonPath("$.section.cases[0].formItemIds.length()").value(1))
                .andReturn().getResponse().getContentAsString();
        assertThat(response).doesNotContain("replacement passage", "original passage 1", "Author-only", "correctAnswer",
                fixture.item(1, 1).toString(), fixture.item(2).toString(), fixture.section(2).toString());

        recordAcceptedResponse(fixture, fixture.item(1), sections, clock);
        assertThat(navigator(clock).next(new NavigationService.NextCommand(fixture.attempt(), stateVersion(fixture), 2,
                navigationKey(fixture, "reading-next"))).formItemId()).isEqualTo(fixture.item(1, 1));
        sections.submit(fixture.submit(1, 2, true, "reading-close"));
        sections.continueSection(new SectionProgressService.Continuation(fixture.attempt(), 3, navigationKey(fixture, "next-open")));
        var savedPosition = cursor(fixture);
        var savedReceipts = sectionReceipts(fixture);
        var readback = sectionDeliveryMvc(clock).perform(get(url, fixture.attempt()).param("readbackItemId", fixture.item(1).toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.section.readOnly").value(true))
                .andExpect(jsonPath("$.section.accessibility.instruction").value("CLOSED_SECTION_READBACK"))
                .andExpect(jsonPath("$.items[0].accessibility.responseField").value("SELECTED_OPTION_ID"))
                .andExpect(jsonPath("$.section.cases[0].text").value("original passage 0"))
                .andExpect(jsonPath("$.navigation").doesNotExist()).andExpect(jsonPath("$.result").doesNotExist())
                .andExpect(jsonPath("$.allowedActions.length()").value(1))
                .andExpect(jsonPath("$.items.length()").value(1)).andReturn().getResponse().getContentAsString();
        assertThat(readback).doesNotContain("Author-only", "correctAnswer", fixture.item(1, 1).toString(), fixture.section(2).toString());
        for (var denied : List.of(fixture.item(1, 1), fixture.item(2), fixture.item(3), UUID.randomUUID())) {
            mvc.perform(get(url, fixture.attempt()).param("readbackItemId", denied.toString()))
                    .andExpect(status().isNotFound()).andExpect(header().string("Cache-Control", "no-store"));
        }
        assertThat(cursor(fixture)).isEqualTo(savedPosition);
        assertThat(sectionReceipts(fixture)).isEqualTo(savedReceipts);
        assertThat(acceptedRows(fixture)).isOne();
        var outsider = UUID.randomUUID();
        sql.update("INSERT INTO users(user_id,username,email,password) VALUES(UUID_TO_BIN(?),?,?,?)",
                outsider.toString(), outsider.toString(), outsider + "@example.invalid", "fixture");
        sql.update("""
                INSERT INTO user_roles(user_id,role_id)
                SELECT UUID_TO_BIN(?),role_id FROM roles WHERE role_name='FORM_STRUCTURE_TEST'
                """, outsider.toString());
        authenticate(outsider);
        mvc.perform(get(url, fixture.attempt())).andExpect(status().isNotFound());
        mvc.perform(get(url, fixture.attempt()).param("readbackItemId", fixture.item(1).toString()))
                .andExpect(status().isNotFound());
        SecurityContextHolder.clearContext();
        mvc.perform(get(url, fixture.attempt())).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @CsvSource({"FIRST,false", "FIRST,true", "NEXT,false", "NEXT,true", "WHOLE,false", "WHOLE,true"})
    void commitsSectionDeliveryOnlyForRenderableMatchingQuestions(String operation, boolean media) throws Exception {
        var clock = at(NOW);
        var revision = revision(2, false);
        var items = new ArrayList<>(revision.items());
        int targetIndex = operation.equals("FIRST") ? 0 : 1;
        boolean whole = operation.equals("WHOLE");
        boolean next = operation.equals("NEXT");
        var target = items.get(targetIndex);
        items.set(targetIndex, new QuizRevision.Item(target.id(), target.authoredPosition(), matchingQuestion(media)));
        var matching = new QuizRevision(revision.id(), revision.quizId(), revision.ownerId(), revision.schemaVersion(),
                revision.title(), revision.description(), revision.createdAt(), items, revision.sections());
        var policy = new NavigationPolicy(NavigationMode.SEQUENTIAL, new NavigationRules(1, true, true));
        var fixture = sectionAttempt(save(matching), false, null, null, false, CLOSE_SECTION, null, policy,
                whole ? DeliveryMode.ALL_AT_ONCE : DeliveryMode.ONE_AT_A_TIME, ignored -> List.of());
        authenticateOwner();
        if (next) assertThat(navigator(clock).next(firstDelivery(fixture, 0, 0, "text-first")).formItemId()).isEqualTo(fixture.item(0));
        var before = deliveryWrites(fixture);
        var item = fixture.item(0, targetIndex);
        var view = sectionDeliveryMvc(clock);
        var url = "/api/v2/attempts/{attemptId}";
        var savedView = sectionReader(clock).read(fixture.attempt());
        var request = post(url + "/navigation/next", fixture.attempt())
                .header("Idempotency-Key", "matching-delivery-" + fixture.attempt())
                .contentType("application/json").content(next
                        ? "{\"expectedStateVersion\":%d,\"expectedNavigationVersion\":1}".formatted(stateVersion(fixture))
                        : "{\"expectedStateVersion\":%d,\"expectedNavigationVersion\":0,\"expectedSectionVersion\":0}"
                                .formatted(stateVersion(fixture)));
        var mvc = navigationMvc(clock);
        source.reset();
        if (media) {
            for (int retry = 0; retry < 2; retry++) {
                mvc.perform(request).andExpect(status().isUnprocessableEntity())
                        .andExpect(jsonPath("$.code").value("NAVIGATION_UNSUPPORTED"));
                assertThat(deliveryWrites(fixture)).isEqualTo(before);
                assertThat(delivered(fixture, item)).isFalse();
            }
            view.perform(get(url, fixture.attempt())).andExpect(status().isOk());
            assertThat(sectionReader(clock).read(fixture.attempt())).isEqualTo(savedView);
        } else {
            var anchor = whole ? fixture.item(0) : item;
            mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.formItemId").value(anchor.toString()))
                    .andExpect(jsonPath("$.replayed").value(false));
            mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(true));
            assertThat(source.selects.stream().filter(statement -> statement.contains("AND i.id IN") && statement.contains("b.binding_hash")))
                    .singleElement().satisfies(statement -> {
                        var selection = statement.substring(statement.indexOf("AND i.id IN"));
                        assertThat(selection.chars().filter(value -> value == '?').count()).isEqualTo(whole ? 2 : 1);
                    });
            var after = deliveryWrites(fixture);
            assertThat(after.position().currentFormItemId()).isEqualTo(anchor);
            assertThat(after.traceEvents()).isEqualTo(before.traceEvents() + 2);
            assertThat(after.navigationResults()).isEqualTo(before.navigationResults() + 1);
            assertThat(after.receipts()).isEqualTo(before.receipts() + 1);
            assertThat(delivered(fixture, anchor)).isTrue();
            int position = whole ? targetIndex : 0;
            view.perform(get(url, fixture.attempt())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[" + position + "].id").value(item.toString()))
                    .andExpect(jsonPath("$.items[" + position + "].content.kind").value("MATCHING"));
        }
    }

    @ParameterizedTest
    @CsvSource({"FIRST,false", "FIRST,true", "NEXT,false", "NEXT,true", "WHOLE,false", "WHOLE,true"})
    void rejectsSectionDeliveryWithCorruptSavedOptionOrderAndAllowsRetryAfterRepair(String operation,
                                                                                     boolean fingerprint) throws Exception {
        var clock = at(NOW);
        boolean next = operation.equals("NEXT");
        boolean whole = operation.equals("WHOLE");
        int targetIndex = next || whole ? 1 : 0;
        var policy = new NavigationPolicy(NavigationMode.SEQUENTIAL, new NavigationRules(1, true, true));
        var fixture = sectionAttempt(2, false, null, null, false, CLOSE_SECTION, null, policy,
                whole ? DeliveryMode.ALL_AT_ONCE : DeliveryMode.ONE_AT_A_TIME, ignored -> List.of());
        authenticateOwner();
        if (next) navigator(clock).next(firstDelivery(fixture, 0, 0, "initial-delivery"));
        var before = deliveryWrites(fixture);
        var item = fixture.item(0, targetIndex);
        var form = fixture.layout().formId().toString();
        var url = "/api/v2/attempts/{attemptId}";
        var request = post(url + "/navigation/next", fixture.attempt())
                .header("Idempotency-Key", "option-order-delivery-" + fixture.attempt())
                .contentType("application/json").content(next
                        ? "{\"expectedStateVersion\":%d,\"expectedNavigationVersion\":1}".formatted(stateVersion(fixture))
                        : "{\"expectedStateVersion\":%d,\"expectedNavigationVersion\":0,\"expectedSectionVersion\":0}"
                                .formatted(stateVersion(fixture)));
        var mvc = navigationMvc(clock);
        var view = sectionDeliveryMvc(clock);

        var countWhere = " WHERE form_id=UUID_TO_BIN(?) AND item_id=UUID_TO_BIN(?)";
        var setCount = "UPDATE attempt_form_item_option_order SET option_count=?" + countWhere;
        var count = sql.queryForObject("SELECT option_count FROM attempt_form_item_option_order" + countWhere,
                Integer.class, form, item.toString());
        var rootWhere = " WHERE form_id=UUID_TO_BIN(?)";
        var setFingerprint = "UPDATE attempt_form_option_order SET form_fingerprint=?" + rootWhere;
        var digest = sql.queryForObject("SELECT form_fingerprint FROM attempt_form_option_order" + rootWhere,
                byte[].class, form);
        assertThat(fingerprint ? sql.update(setFingerprint, new byte[32], form)
                : sql.update(setCount, count + 1, form, item.toString())).isOne();
        var anchor = whole ? fixture.item(0) : item;
        try {
            for (int retry = 0; retry < 2; retry++) {
                mvc.perform(request).andExpect(status().isInternalServerError())
                        .andExpect(jsonPath("$.code").value("NAVIGATION_CORRUPT"));
                assertThat(deliveryWrites(fixture)).isEqualTo(before);
                assertThat(delivered(fixture, anchor)).isFalse();
            }
        } finally {
            assertThat(fingerprint ? sql.update(setFingerprint, digest, form)
                    : sql.update(setCount, count, form, item.toString())).isOne();
        }

        source.reset();
        mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.formItemId").value(anchor.toString()))
                .andExpect(jsonPath("$.replayed").value(false));
        assertThat(source.selects.stream().filter(statement -> statement.contains("FROM attempt_form_option_order o"))).hasSize(1);
        assertThat(source.selects.stream().filter(statement -> statement.contains("FROM attempt_form_item_option_order i"))).hasSize(1);
        assertThat(source.selects.stream().filter(statement -> statement.contains("position FROM attempt_form_option WHERE"))).hasSize(1);
        var after = deliveryWrites(fixture);
        assertThat(after.position()).isEqualTo(new Cursor(fixture.layout().formId(), anchor, next ? 2 : 1));
        assertThat(after.traceEvents()).isEqualTo(before.traceEvents() + 2);
        assertThat(after.navigationResults()).isEqualTo(before.navigationResults() + 1);
        assertThat(after.receipts()).isEqualTo(before.receipts() + 1);
        assertThat(delivered(fixture, anchor)).isTrue();
        view.perform(get(url, fixture.attempt())).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[" + (whole ? targetIndex : 0) + "].id").value(item.toString()))
                .andExpect(jsonPath("$.items[" + (whole ? targetIndex : 0) + "].content.kind").value("CHOICES"));
        mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(true));
        assertThat(deliveryWrites(fixture)).isEqualTo(after);
    }

    private static QuestionRevision matchingQuestion(boolean media) {
        var content = (ObjectNode) QuestionContracts.example(QuestionType.MATCHING, QuestionContracts.View.AUTHOR).deepCopy();
        if (media) {
            var option = (ObjectNode) content.path("left").get(0);
            option.remove("text");
            option.putObject("media").put("assetId", UUID.randomUUID().toString())
                    .put("cdnUrl", "https://cdn.example.invalid/published.png").put("width", 640).put("height", 480)
                    .put("mimeType", "image/png");
        }
        var options = new ArrayList<QuestionRevision.Option>();
        for (var side : List.of("left", "right")) {
            for (var option : content.path(side)) {
                options.add(new QuestionRevision.Option(UUID.randomUUID(), side + "/" + option.path("id").asText(), options.size()));
            }
        }
        return new QuestionRevision(UUID.randomUUID(), UUID.randomUUID(), 1, QuestionType.MATCHING, Difficulty.EASY,
                "Frozen matching", content.toString(), null, null, null, null, NOW, options);
    }

    @Test
    void timedFirstDeliveryChecksTheSavedDeadlineAndDoesNotWriteOnDenial() throws Exception {
        var policy = new NavigationPolicy(NavigationMode.SEQUENTIAL, new NavigationRules(1, false, true));
        var fixture = sectionAttempt(2, false, Duration.ofMinutes(10), null, false, CLOSE_SECTION, null,
                policy, DeliveryMode.ONE_AT_A_TIME);
        var due = at(NOW.plus(Duration.ofMinutes(10)));
        authenticateOwner();
        var command = firstDelivery(fixture, 0, 0, "timed-first");
        assertNavigationFailure(NavigationException.Reason.INACTIVE, () -> navigator(due).next(command));
        assertThat(delivered(fixture, fixture.item(0))).isFalse();
        assertThat(navigationRows(fixture)).isZero();
        assertThat(sectionReceipts(fixture)).isZero();
        sectionDeliveryMvc(due).perform(get("/api/v2/attempts/{attemptId}", fixture.attempt()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.section.sectionTiming.status").value("EXPIRED"))
                .andExpect(jsonPath("$.items").doesNotExist())
                .andExpect(jsonPath("$.section.firstDeliveryNavigationVersion").doesNotExist());

        var control = sectionAttempt(2, false, Duration.ofMinutes(10), null, false, CLOSE_SECTION, null,
                policy, DeliveryMode.ONE_AT_A_TIME);
        authenticateOwner();
        var before = at(NOW.plus(Duration.ofMinutes(9)));
        assertThat(navigator(before).next(firstDelivery(control, 0, 0, "timed-control")).formItemId()).isEqualTo(control.item(0));
        assertThat(delivered(control, control.item(0))).isTrue();
        sectionDeliveryMvc(before).perform(get("/api/v2/attempts/{attemptId}", control.attempt()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(control.item(0).toString()));
    }

    @Test
    void sectionReadbackRespectsOptOutAndReferenceOnlyCaseFailsWithoutPartialContent() throws Exception {
        var clock = at(NOW);
        var policy = new NavigationPolicy(NavigationMode.SEQUENTIAL, new NavigationRules(1, false, false));
        var fixture = sectionAttempt(save(revision(3, true)), false, null, null, false, CLOSE_SECTION, null,
                policy, DeliveryMode.ONE_AT_A_TIME, ignored -> List.of());
        authenticateOwner();
        var sections = progression(clock);
        var mvc = sectionDeliveryMvc(clock);
        var url = "/api/v2/attempts/{attemptId}";
        navigator(clock).next(firstDelivery(fixture, 0, 0, "first"));
        mvc.perform(get(url, fixture.attempt())).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(fixture.item(0).toString()));
        recordAcceptedResponse(fixture, fixture.item(0), sections, clock);
        sections.submit(fixture.submit(0, 0, true, "close"));
        sections.continueSection(new SectionProgressService.Continuation(fixture.attempt(), 1, navigationKey(fixture, "open")));
        mvc.perform(get(url, fixture.attempt()).param("readbackItemId", fixture.item(0).toString())).andExpect(status().isNotFound());
        var before = deliveryWrites(fixture);
        var navigation = navigationMvc(clock);
        for (int request = 0; request < 2; request++) {
            var response = navigation.perform(post("/api/v2/attempts/{attemptId}/navigation/next", fixture.attempt())
                            .header("Idempotency-Key", "case-first")
                            .contentType("application/json")
                            .content("""
                                    {"expectedStateVersion":%d,"expectedNavigationVersion":1,"expectedSectionVersion":2}
                                    """.formatted(stateVersion(fixture))))
                    .andExpect(status().isInternalServerError()).andExpect(jsonPath("$.code").value("NAVIGATION_CORRUPT"))
                    .andReturn().getResponse().getContentAsString();
            assertThat(response).doesNotContain(fixture.item(1).toString(), "Author-only", "correctAnswer");
            assertThat(deliveryWrites(fixture)).isEqualTo(before);
            assertThat(delivered(fixture, fixture.item(1))).isFalse();
        }
        mvc.perform(get(url, fixture.attempt())).andExpect(status().isOk())
                .andExpect(jsonPath("$.items").doesNotExist())
                .andExpect(jsonPath("$.section.firstDeliveryNavigationVersion").value(1));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void missingTextOnTheSecondItemBlocksAdvanceOrWholeSectionDelivery(boolean wholeSection) {
        var clock = at(NOW);
        var source = revision(3, true);
        var blocks = source.caseBlocks().stream().map(block -> block.sectionId().equals(source.sections().get(1).id())
                ? new RevisionCaseBlock(block.id(), block.schemaVersion(), block.sectionId(), block.authoredPosition(),
                        block.stimulusRevisionId(), block.atomic(), List.of(source.sections().get(1).itemIds().get(1)))
                : block).toList();
        var referenceOnly = new QuizRevision(source.id(), source.quizId(), source.ownerId(), source.schemaVersion(),
                source.title(), source.description(), source.createdAt(), source.items(), source.sections(), blocks);
        var mode = wholeSection ? DeliveryMode.ALL_AT_ONCE : DeliveryMode.ONE_AT_A_TIME;
        var policy = new NavigationPolicy(NavigationMode.SEQUENTIAL, new NavigationRules(1, true, false));
        var fixture = sectionAttempt(save(referenceOnly), false, null, null, false, CLOSE_SECTION, null,
                policy, mode, ignored -> List.of());
        authenticateOwner();
        var navigation = navigator(clock);
        assertThat(navigation.next(firstDelivery(fixture, 0, 0, "first")).formItemId()).isEqualTo(fixture.item(0));
        var sections = progression(clock);
        sections.submit(fixture.submit(0, 0, true, "close"));
        sections.continueSection(new SectionProgressService.Continuation(fixture.attempt(), 1, navigationKey(fixture, "open")));
        NavigationService.NextCommand command;
        if (wholeSection) {
            command = firstDelivery(fixture, 2, 1, "whole-section");
        } else {
            assertThat(navigation.next(firstDelivery(fixture, 2, 1, "case-free-first")).formItemId()).isEqualTo(fixture.item(1));
            command = new NavigationService.NextCommand(fixture.attempt(), stateVersion(fixture), 2, navigationKey(fixture, "advance"));
        }
        var previous = sectionReader(clock).read(fixture.attempt());
        var before = deliveryWrites(fixture);
        assertNavigationFailure(NavigationException.Reason.CORRUPT, () -> navigation.next(command));
        assertThat(deliveryWrites(fixture)).isEqualTo(before);
        assertThat(delivered(fixture, fixture.item(1, 1))).isFalse();
        assertThat(delivered(fixture, fixture.item(1))).isEqualTo(!wholeSection);
        assertThat(sectionReader(clock).read(fixture.attempt())).isEqualTo(previous);
    }

    @Test
    void mvcDiagnosticsHideTheFormItemReturnedByAuthorizedReadback() throws Exception {
        var clock = at(NOW);
        var policy = new NavigationPolicy(NavigationMode.SEQUENTIAL, new NavigationRules(1, false, true));
        var fixture = sectionAttempt(2, false, null, null, false, CLOSE_SECTION, null, policy, DeliveryMode.ONE_AT_A_TIME);
        authenticateOwner();
        var sections = progression(clock);
        var deliveredItem = navigator(clock).next(firstDelivery(fixture, 0, 0, "first")).formItemId();
        recordAcceptedResponse(fixture, deliveredItem, sections, clock);
        sections.submit(fixture.submit(0, 0, true, "close"));
        var mvc = sectionDeliveryMvc(clock);
        mvc.getDispatcherServlet().setEnableLoggingRequestDetails(true);
        var dispatcher = (Logger) LoggerFactory.getLogger(mvc.getDispatcherServlet().getClass());
        var handler = (Logger) LoggerFactory.getLogger("org.springframework.web.method.HandlerMethod");
        var loggers = List.of(dispatcher, handler);
        var levels = loggers.stream().map(Logger::getLevel).toList();
        var additivity = loggers.stream().map(Logger::isAdditive).toList();
        var logs = new ListAppender<ILoggingEvent>();
        logs.start();
        loggers.forEach(logger -> { logger.addAppender(logs); logger.setAdditive(false); });
        dispatcher.setLevel(Level.DEBUG);
        handler.setLevel(Level.TRACE);
        try {
            var uri = URI.create("/%61pi/v2/attempts/" + fixture.attempt());
            var response = mvc.perform(get(uri).queryParam("readbackItemId", deliveredItem.toString())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.section.readOnly").value(true))
                    .andReturn().getResponse().getContentAsString();
            var returned = new ObjectMapper().readTree(response).at("/items/0/id").asText();
            assertThat(returned).isEqualTo(deliveredItem.toString());
            assertThat(logs.list).anySatisfy(event -> {
                assertThat(event.getLoggerName()).isEqualTo(dispatcher.getName());
                assertThat(event.getFormattedMessage()).startsWith("GET ").contains("?[redacted]");
            }).anySatisfy(event -> {
                assertThat(event.getLoggerName()).isEqualTo(handler.getName());
                assertThat(event.getFormattedMessage()).startsWith("Arguments:");
            }).allSatisfy(event -> assertThat(event.getFormattedMessage()).doesNotContain(returned));
        } finally {
            for (int index = 0; index < loggers.size(); index++) {
                var logger = loggers.get(index);
                logger.detachAppender(logs);
                logger.setLevel(levels.get(index));
                logger.setAdditive(additivity.get(index));
            }
            logs.stop();
        }
    }

    @Test
    void routeClassificationSanitizesFailuresBeforeTheRepositoryTransactionLogsThem() throws Exception {
        var clock = at(NOW);
        var fixture = sectionAttempt(2, false, null, null);
        authenticateOwner();
        var mvc = sectionDeliveryMvc(clock);
        var request = get("/api/v2/attempts/{attemptId}", fixture.attempt());
        mvc.perform(request).andExpect(status().isOk());
        var reached = new AtomicInteger();
        source.beforeSql = (statement, connection) -> {
            if (statement.contains("THEN 'SECTIONED'") && reached.getAndIncrement() == 0) {
                var failure = new SQLException("private-route-driver", "08006");
                failure.initCause(new IllegalStateException("private-route-cause"));
                failure.setNextException(new SQLException("private-route-chain"));
                throw failure;
            }
        };
        var logger = (Logger) LoggerFactory.getLogger(TransactionInterceptor.class);
        var level = logger.getLevel();
        var additive = logger.isAdditive();
        var logs = new ListAppender<ILoggingEvent>();
        logs.start();
        logger.addAppender(logs);
        logger.setLevel(Level.TRACE);
        logger.setAdditive(false);
        try {
            var response = mvc.perform(request).andExpect(status().isServiceUnavailable())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andReturn().getResponse().getContentAsString();
            assertThat(reached.get()).isOne();
            assertThat(response).doesNotContain("private-route-", "SELECT CASE");
            assertThat(logs.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains("JdbcAttemptViewRouteRepository.classify", "after exception", "Database operation failed"));
            assertThat(logs.list).allSatisfy(event -> {
                assertThat(event.getFormattedMessage()).doesNotContain("private-route-", "SELECT CASE", "SQL [");
                if (event.getThrowableProxy() != null) assertThat(ThrowableProxyUtil.asString(event.getThrowableProxy()))
                        .doesNotContain("private-route-", "SELECT CASE", "SQL [");
            });
        } finally {
            source.beforeSql = null;
            logger.detachAppender(logs);
            logger.setLevel(level);
            logger.setAdditive(additive);
            logs.stop();
        }
        mvc.perform(request).andExpect(status().isOk());
    }

    private static DeliveryWrites deliveryWrites(SectionFixture fixture) {
        var trace = sql.queryForObject("SELECT COUNT(*) FROM attempt_trace_event WHERE attempt_id=UUID_TO_BIN(?)",
                Integer.class, fixture.attempt().toString());
        var position = rc().execute(tx -> new JdbcNavigationRepository(named).read(fixture.attempt()).orElse(null));
        return new DeliveryWrites(position, trace, navigationRows(fixture), sectionReceipts(fixture));
    }

    private record DeliveryWrites(Cursor position, int traceEvents, int navigationResults, int receipts) {}

    @Test
    void sectionViewBatchesQueriesAndReadsOnlyAuthorizedCaseText() {
        var clock = at(NOW);
        var policy = new NavigationPolicy(NavigationMode.FREE, new NavigationRules(1, false, true));
        var queries = new ArrayList<Integer>();
        var rows = new ArrayList<Long>();
        var bytes = new ArrayList<Long>();
        for (int count : List.of(3, 8)) {
            var fixture = sectionAttempt(publishCaseText(revision(count, true), "case passage "), false, null, null, false,
                    CLOSE_SECTION, null, policy, DeliveryMode.ALL_AT_ONCE, ignored -> List.of());
            authenticateOwner();
            var sections = progression(clock);
            sections.submit(fixture.submit(0, 0, true, "close"));
            sections.continueSection(new SectionProgressService.Continuation(fixture.attempt(), 1, navigationKey(fixture, "open")));
            assertThat(sectionReader(clock).read(fixture.attempt()).items()).isNull();
            var first = firstDelivery(fixture, 2, 0, "all-first");
            source.reset();
            if (count == 3) {
                var before = deliveryWrites(fixture);
                var reached = new AtomicInteger();
                source.beforeSql = (statement, connection) -> {
                    if (statement.contains("SELECT c.id") && statement.contains("quiz_revision_case_texts")) {
                        reached.incrementAndGet();
                        throw new SQLException("Synthetic case availability read failure", "08006");
                    }
                };
                try {
                    assertNavigationFailure(NavigationException.Reason.UNAVAILABLE, () -> navigator(clock).next(first));
                } finally {
                    source.beforeSql = null;
                }
                assertThat(reached.get()).isOne();
                assertThat(deliveryWrites(fixture)).isEqualTo(before);
                source.reset();
            }
            var acknowledgement = navigator(clock).next(first);
            assertThat(acknowledgement.formItemId()).isEqualTo(fixture.item(1));
            assertThat(acknowledgement.cursor()).isNull();
            assertThat(acknowledgement.replayed()).isFalse();
            assertThat(source.selects.stream().filter(query -> query.contains("quiz_revision_case_texts")))
                    .singleElement().satisfies(query -> assertThat(query).contains("SELECT c.id").doesNotContain("s.passage"));
            assertThat(navigator(clock).next(first).replayed()).isTrue();
            assertNavigationFailure(NavigationException.Reason.STALE,
                    () -> navigator(clock).next(firstDelivery(fixture, 2, 0, "all-repeat-with-changed-key")));
            source.reset();
            source.measureRows = true;
            try {
                var read = sectionReader(clock).read(fixture.attempt());
                assertThat(read.items()).extracting(item -> item.id()).containsExactly(fixture.item(1), fixture.item(1, 1));
                assertThat(read.section().cases()).hasSize(1);
                assertThat(read.section().cases().get(0).formItemIds()).containsExactly(fixture.item(1, 1), fixture.item(1));
            } finally {
                source.measureRows = false;
            }
            queries.add(source.selects.size());
            rows.add(source.returnedRows.get());
            bytes.add(source.returnedBytes.get());
            assertThat(source.selects.stream().filter(query -> query.contains("quiz_revision_case_texts"))).hasSize(1);
            var second = fixture.item(1, 1);
            assertThat(delivered(fixture, second)).isFalse(); // The saved marker covers the section, without per-item writes.
            recordAcceptedResponse(fixture, second, sections, clock);
            sections.submit(fixture.submit(1, 2, true, "case-close"));
            var readback = sectionReader(clock).read(fixture.attempt(), second);
            assertThat(readback.section().readOnly()).isTrue();
            assertThat(readback.items()).extracting(item -> item.id()).containsExactly(second);
            assertThat(readback.navigation()).isNull();
        }
        assertThat(queries.get(1)).isEqualTo(queries.get(0));
        System.out.printf("SECTION_DELIVERY sections=3,8 selects=%s returned_rows=%s returned_column_bytes=%s%n", queries, rows, bytes);
    }

    @Test
    void sectionNavigationReadsBatchedMetadataAcrossFormSizes() {
        var clock = at(NOW);
        var policy = new NavigationPolicy(NavigationMode.SEQUENTIAL, new NavigationRules(1, true, true));
        var selects = new ArrayList<Integer>();
        var rows = new ArrayList<Long>();
        for (int count : List.of(2, 6)) {
            var fixture = sectionAttempt(count, false, null, null, false, CLOSE_SECTION, null, policy, DeliveryMode.ONE_AT_A_TIME);
            authenticateOwner();
            var target = fixture.item(0);
            recordSectionDelivery(fixture, target, new Cursor(fixture.layout().formId(), target, 1));
            var command = navigate(fixture, target, 1L, "metadata");
            source.reset();
            source.measureRows = true;
            try {
                assertThat(navigator(clock).navigate(command).formItemId()).isEqualTo(target);
            } finally {
                source.measureRows = false;
            }
            selects.add(source.selects.size());
            rows.add(source.returnedRows.get());
            assertThat(source.selects).noneMatch(statement -> statement.contains("normalized_response")
                    || statement.contains("question_content") || statement.contains("question_revision_payload"));
            assertThat(source.selects.stream().filter(statement -> statement.contains("JOIN attempt_accepted_response r")))
                    .hasSize(1);
            assertThat(source.selects.stream().filter(statement -> statement.contains("FROM attempt_form_section_item m")
                    && statement.contains("ORDER BY m.ordinal_slot"))).hasSize(1);
        }
        assertThat(selects.get(1)).isEqualTo(selects.get(0));
        // Four additional sections contribute their four identity rows and eight item-membership rows.
        assertThat(rows.get(1) - rows.get(0)).isEqualTo(12);
        System.out.printf("SECTION_NAVIGATION_METADATA sections=2,6 selects=%s returned_rows=%s%n", selects, rows);
    }

    private void recordAcceptedResponse(SectionFixture fixture, UUID target, SectionProgressService sections, Clock clock) {
        // A valid response-state fixture for navigation. This does not stand in for a structured answer API.
        var member = fixture.layout().members().stream().filter(item -> item.formItemId().equals(target)).findFirst().orElseThrow();
        var question = fixture.revision().items().stream().filter(item -> item.id().equals(member.sourceItemId()))
                .findFirst().orElseThrow().question();
        var lifecycle = lifecycle(clock);
        rc().executeWithoutResult(tx -> {
            var state = lifecycle.lock(fixture.attempt());
            sections.requireWritableItem(fixture.attempt(), target, clock.instant());
            new JdbcAcceptedResponseRepository(named).insert(new AcceptedResponseRepository.Value(
                    UUID.randomUUID(), fixture.attempt(), fixture.layout().formId(), target, question.id(),
                    BaselineQuestionContracts.binding(question).response(), firstOption(question), UUID.randomUUID(), clock.instant()));
            var response = (AttemptLifecycle.Advance) AttemptLifecycle.evaluate(state.state(),
                    AttemptLifecycle.Event.RESPONSE_RECORDED, AttemptLifecycle.Context.fresh());
            lifecycle.save(fixture.attempt(), state.rowVersion(), response.state());
        });
    }

    private static void awaitNavigationGate(CountDownLatch gate) throws SQLException {
        try {
            if (!gate.await(30, TimeUnit.SECONDS)) throw new SQLException("Navigation gate timeout");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new SQLException("Navigation gate interrupted", interrupted);
        }
    }

    private NavigationService navigator(Clock clock) {
        var resolver = identity(metrics);
        return new NavigationServiceImpl(resolver, participantAccess(resolver, proxy(new JdbcAttemptAccessRepository(named))),
                mock(AttemptReadFactsService.class), progression(clock), lifecycle(clock), new JdbcAcceptedResponseRepository(named),
                proxy(new JdbcNavigationRepository(named)),
                new CommandReceiptServiceImpl(new JdbcCommandReceiptRepository(named), manager, clock, metrics),
                new ExecutionTraceServiceImpl(new JdbcExecutionTraceRepository(named), manager, clock, metrics), caseContent(),
                revisions, proxy(new JdbcFormOptionOrderRepository(named)), questionRegistry(), manager, metrics, clock);
    }

    private org.springframework.test.web.servlet.MockMvc navigationMvc(Clock clock) {
        return MockMvcBuilders.standaloneSetup(new NavigationController(navigator(clock)))
                .setControllerAdvice(new NavigationErrorHandler()).build();
    }

    private org.springframework.test.web.servlet.MockMvc startMvc(SectionedStartProperties settings, Clock clock,
            boolean newStartsEnabled) {
        var beans = new StaticListableBeanFactory();
        var sections = progression(clock);
        StructuredFormRepository forms = proxy(new JdbcStructuredFormRepository(named));
        var environment = new MockEnvironment().withProperty("quizmaker.attempts.section-commands-enabled", "true")
                .withProperty("quizmaker.attempts.navigation-commands-enabled", "true")
                .withProperty("quizmaker.attempts.participant-view-enabled", "true")
                .withProperty("quizmaker.attempts.response-acceptance-enabled", "true")
                .withProperty("quizmaker.attempts.submission-enabled", "true")
                .withProperty("quizmaker.attempts.practice-flow-enabled", "true")
                .withProperty("quizmaker.attempt-expiry.enabled", "true");
        beans.addBean("sectionedStart", new SectionedAttemptStart(settings, environment,
                proxy(new JdbcSectionExecutionPolicyRepository(named)), materializer, forms, sections, caseContent()));
        QuizPracticeSourceService sources = proxy(new QuizPracticeSourceServiceImpl(new JdbcQuizPracticeSourceRepository(named), revisions));
        AttemptAllowanceService allowance = proxy(new AttemptAllowanceServiceImpl(new JdbcAttemptAllowanceRepository(named),
                new RetakeEligibilityServiceImpl(clock, metrics), new PublicationAttemptEntryReader()));
        var fixedForms = new FixedFormMaterializerImpl(revisions, contracts, orderService(contracts), manager,
                metrics, proxy(new JdbcFixedFormRepository(named)));
        var starts = new AttemptStartServiceImpl(identity(metrics), sources, new AttemptPresetServiceImpl(), resolver,
                snapshots(), contracts, new QuestionSelectionServiceImpl(request -> {
                    if (request.configuration().strategy() == QuestionSelection.Strategy.STRATIFIED)
                        return new QuestionSelection.SeedMaterial(1, new byte[32]);
                    throw new AssertionError("Authored section order does not use a seed");
                }), fixedForms, new AttemptSubjectServiceImpl(new JdbcAttemptSubjectRepository(named), manager, metrics),
                lifecycle(clock), new ExecutionTraceServiceImpl(new JdbcExecutionTraceRepository(named), manager, clock, metrics),
                new CommandReceiptServiceImpl(new JdbcCommandReceiptRepository(named), manager, clock, metrics), metrics,
                proxy(new JdbcNavigationRepository(named)), allowance, new AttemptTimingServiceImpl(new JdbcAttemptTimingRepository(named), metrics),
                new JdbcUngradedActivityRepository(named), manager, mock(PracticeLanguageCapture.class),
                beans.getBeanProvider(AssignmentStartContextService.class), beans.getBeanProvider(SectionedAttemptStart.class),
                beans.getBeanProvider(uk.gegc.quizmaker.features.attempt.application.BranchingAttemptService.class),
                beans.getBeanProvider(AssignedScenarioParticipantFlow.class),
                beans.getBeanProvider(uk.gegc.quizmaker.features.attempt.application.AssignedCompletionActivityService.class),
                beans.getBeanProvider(uk.gegc.quizmaker.features.attempt.domain.repository.AssignedActivityNoticeRepository.class),
                beans.getBeanProvider(uk.gegc.quizmaker.features.attempt.application.FormalExamOpportunityService.class),
                beans.getBeanProvider(uk.gegc.quizmaker.features.attempt.application.impl.FormalExamAccommodation.class));
        var converters = new ArrayList<org.springframework.http.converter.HttpMessageConverter<?>>();
        converters.add(new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter(
                org.springframework.http.converter.json.Jackson2ObjectMapperBuilder.json()
                        .featuresToDisable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build()));
        new ResponseAcceptanceJsonConfig().extendMessageConverters(converters);
        var subject = identity(metrics);
        var access = participantAccess(subject, proxy(new JdbcAttemptAccessRepository(named)));
        var responses = new ResponseAcceptanceServiceImpl(subject, access, mock(AttemptReadFactsService.class),
                lifecycle(clock), new JdbcAcceptedResponseRepository(named),
                new CommandReceiptServiceImpl(new JdbcCommandReceiptRepository(named), manager, clock, metrics),
                new ExecutionTraceServiceImpl(new JdbcExecutionTraceRepository(named), manager, clock, metrics), clock, metrics,
                manager, null, new SectionResponseAcceptance(proxy(new JdbcAttemptViewRouteRepository(named)), sections,
                        proxy(new JdbcNavigationRepository(named)), snapshots(), revisions, contracts));
        return MockMvcBuilders.standaloneSetup(new PublicPracticeStartController(starts, newStartsEnabled),
                        new SectionProgressController(sections, true), new NavigationController(navigator(clock)),
                        new ParticipantAttemptViewController(sectionReader(clock), Optional.empty()),
                        new ResponseAcceptanceController(responses, new ObjectMapper(), Optional.empty(), VALIDATION.getValidator(), Optional.empty()),
                        new AttemptSubmissionController(submission(clock, sections), Optional.empty(), VALIDATION.getValidator(), Optional.empty(), true))
                .setMessageConverters(converters.toArray(org.springframework.http.converter.HttpMessageConverter[]::new))
                .setControllerAdvice(new PublicPracticeStartErrorHandler(), new SectionProgressErrorHandler(),
                        new NavigationErrorHandler(), new ParticipantAttemptViewErrorHandler(),
                        new AttemptSubmissionErrorHandler(), new ResponseAcceptanceErrorHandler()).build();
    }

    private record LaunchFixture(UUID quiz, QuizPublication.Current flat, QuizRevision revision,
                                 List<UUID> questionIds, UUID policy) {
        SectionedStartProperties settings(boolean enabled) {
            return new SectionedStartProperties(enabled, quiz, flat.revision().id(), flat.version(), revision.id(), policy);
        }
    }

    private LaunchFixture publishLaunch(int sectionCount, boolean timed) {
        return publishLaunch(sectionCount, timed, null);
    }

    private LaunchFixture publishLaunch(int sectionCount, boolean timed, Duration outerDuration) {
        return publishLaunch(sectionCount, timed, outerDuration, QuestionType.MCQ_SINGLE);
    }

    private LaunchFixture publishLaunch(int sectionCount, boolean timed, Duration outerDuration, QuestionType firstType) {
        return publishLaunch(sectionCount, timed, outerDuration, firstType, new SelectionPolicy(SelectionMode.ALL, 1));
    }

    private LaunchFixture publishLaunch(int sectionCount, boolean timed, Duration outerDuration, QuestionType firstType,
                                        SelectionPolicy selection) {
        return publishLaunch(sectionCount, timed, outerDuration, firstType, selection, index -> index < 2 ? 2 : 4);
    }

    private LaunchFixture publishLaunch(int sectionCount, boolean timed, Duration outerDuration, QuestionType firstType,
                                        SelectionPolicy selection, IntUnaryOperator gradeAtPosition) {
        var quiz = UUID.randomUUID();
        sql.update("""
                INSERT INTO quizzes(quiz_id,creator_id,category_id,title,visibility,difficulty,status,estimated_time_min,
                    is_repetition_enabled,is_timer_enabled)
                SELECT UUID_TO_BIN(?),creator_id,category_id,?,'PRIVATE','MEDIUM','DRAFT',10,false,false
                FROM quizzes WHERE quiz_id=UUID_TO_BIN(?)
                """, quiz.toString(), "Sectioned languages " + quiz, QUIZ.toString());
        var items = new ArrayList<>(revision(sectionCount, false).items());
        if (firstType != QuestionType.MCQ_SINGLE) {
            var original = items.get(0);
            items.set(0, new QuizRevision.Item(original.id(), original.authoredPosition(),
                    MaterializationFixtures.question("prepared-first-" + quiz, firstType)));
        }
        seedQuestionSources(quiz, items);
        var questionIds = items.stream().map(item -> item.question().questionId()).toList();
        boolean stratified = selection.mode() == SelectionMode.STRATIFIED;
        if (stratified) {
            for (int index = 0; index < questionIds.size(); index++) {
                int grade = gradeAtPosition.applyAsInt(index);
                sql.update("""
                        UPDATE questions SET difficulty=?, difficulty_scale_version='difficulty-scale/v1', difficulty_grade=?
                        WHERE id=UUID_TO_BIN(?)
                        """, grade <= 2 ? "EASY" : grade == 3 ? "MEDIUM" : "HARD", grade, questionIds.get(index).toString());
            }
        }
        authenticateOwner();
        var flat = flatPublisher().publish(new QuizPublication.Command(1, quiz, UUID.randomUUID(), 0, questionIds));
        var questionRevisions = flat.revisionItems().questionRevisionIds();
        var sections = IntStream.range(0, sectionCount).mapToObj(index -> {
            var members = questionRevisions.subList(2 * index, 2 * index + 2);
            String name = index == 0 ? "Grammar" : "Vocabulary " + index;
            var block = new QuizSectionAuthoring.Case(members, true,
                    new CaseContent.Direct(index == 0 ? "Grammar shared case" : "Vocabulary hidden case " + index));
            return new QuizSectionAuthoring.Section(name, null, members, List.of(block));
        }).toList();
        var structured = caseContent().publish(new QuizSectionAuthoring.Publication(quiz, UUID.randomUUID(),
                flat.publication().revision().id(), sections));
        var revision = revisions.findById(OWNER, structured.revisionId()).orElseThrow();
        contracts.bind(OWNER, revision.id(), bindings(revision));
        var navigation = new NavigationPolicy(NavigationMode.SEQUENTIAL, new NavigationRules(1, false, false));
        var delivery = DeliveryMode.ONE_AT_A_TIME;
        var timing = outerDuration == null ? Set.<TimingPolicy>of()
                : Set.of(new TimingPolicy(TimingMode.TOTAL_ATTEMPT, outerDuration, null));
        var grant = new AllowedChoices(Set.of(), Set.of(), Set.of(), Set.of(navigation), Set.of(delivery),
                stratified ? Set.of(selection) : Set.of(), Set.of(), timing, Set.of());
        var choices = new ArrayList<Choice>(List.of(new NavigationChoice(navigation), new DeliveryChoice(delivery)));
        if (stratified) choices.add(new SelectionChoice(selection));
        timing.forEach(policy -> choices.add(new TimingChoice(policy)));
        var author = new SourceOverrides(OverrideSource.AUTHOR, 1, grant, choices);
        var base = resolver.resolveSectionBase(revision, BuiltInPracticePreset.REFERENCE, List.of(author));
        var duration = timed ? Duration.ofMinutes(10) : null;
        var settings = new SectionExecutionPolicyService.Settings(SectionExecutionPolicy.VERSION,
                new SectionPolicyResolution.GlobalPolicy(base, timed, duration, null, CLOSE_SECTION),
                SectionExecutionPolicy.CompletionMode.SUBMIT_SECTION, List.of());
        var policy = new SectionExecutionPolicyServiceImpl(proxy(new JdbcQuizPublicationRepository(named)), revisions,
                proxy(new JdbcSectionExecutionPolicyRepository(named)), resolver, at(NOW), metrics, manager)
                .publish(new SectionExecutionPolicyService.Command(quiz, revision.id(), UUID.randomUUID(), settings));
        return new LaunchFixture(quiz, flat.publication(), revision, questionIds, policy.id());
    }

    private QuizRevisionPublicationServiceImpl flatPublisher() {
        var media = new MediaStorageProperties();
        var retained = new RetainedImageServiceImpl(null, null, null, null, null, at(NOW), manager, media, metrics, null);
        var content = new PublicationContent(new QuestionHandlerFactory(List.of(new McqSingleHandler(), new FillGapHandler())), media);
        return new QuizRevisionPublicationServiceImpl(proxy(new JdbcQuizPublicationRepository(named)), revisions, retained,
                content, at(NOW), metrics, manager, proxy(new JdbcQuestionSourceScopeRepository(named)), List.of());
    }

    private static UUID launchUser(boolean fullEditor) {
        var user = UUID.randomUUID();
        String role = "Q1079_" + user;
        sql.update("INSERT INTO users(user_id,username,email,password) VALUES(UUID_TO_BIN(?),?,?,?)",
                user.toString(), user.toString(), user + "@example.invalid", "fixture");
        sql.update("INSERT INTO roles(role_name,is_default) VALUES(?,FALSE)", role);
        var permissions = new ArrayList<>(List.of("ATTEMPT_CREATE", "ATTEMPT_READ"));
        if (fullEditor) permissions.addAll(List.of("QUESTION_UPDATE", "QUESTION_ADMIN"));
        for (var permission : permissions) {
            sql.update("""
                    INSERT INTO role_permissions(role_id,permission_id)
                    SELECT role_id,permission_id FROM roles JOIN permissions WHERE role_name=? AND permission_name=?
                    """, role, permission);
        }
        sql.update("INSERT INTO user_roles(user_id,role_id) SELECT UUID_TO_BIN(?),role_id FROM roles WHERE role_name=?",
                user.toString(), role);
        return user;
    }

    private static String startBody(UUID revision, long publicationVersion) {
        return new ObjectMapper().createObjectNode().put("quizRevisionId", revision.toString())
                .put("publicationVersion", publicationVersion).toString();
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder startRequest(
            LaunchFixture launch, String key, String body) {
        return post("/api/v2/attempts/quizzes/{quizId}", launch.quiz()).header("Idempotency-Key", key + "-" + launch.quiz())
                .contentType("application/json").content(body);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder firstSectionRequest(
            String path, String key) {
        return post(path + "/navigation/next").header("Idempotency-Key", key + "-" + path.substring(path.lastIndexOf('/') + 1))
                .contentType("application/json")
                .content("{\"expectedStateVersion\":1,\"expectedNavigationVersion\":0,\"expectedSectionVersion\":0}");
    }

    private static int launchRows(LaunchFixture launch, String table) {
        String column = table.equals("attempt_policy_snapshot") ? "quiz_revision_id" : "revision_id";
        return sql.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + column + "=UUID_TO_BIN(?)",
                Integer.class, launch.revision().id().toString());
    }

    private org.springframework.test.web.servlet.MockMvc sectionDeliveryMvc(Clock clock) {
        return MockMvcBuilders.standaloneSetup(new ParticipantAttemptViewController(sectionReader(clock), Optional.empty()))
                .addFilters(new AttemptViewQueryPrivacyFilter()).setControllerAdvice(new ParticipantAttemptViewErrorHandler()).build();
    }

    private ParticipantAttemptViewService sectionReader(Clock clock) {
        var subject = identity(metrics);
        var access = participantAccess(subject, proxy(new JdbcAttemptAccessRepository(named)));
        NavigationRepository navigation = proxy(new JdbcNavigationRepository(named));
        var answers = new JdbcAcceptedResponseRepository(named);
        FixedFormRepository forms = proxy(new JdbcFixedFormRepository(named));
        FormOptionOrderRepository orders = proxy(new JdbcFormOptionOrderRepository(named));
        uk.gegc.quizmaker.features.attempt.domain.repository.AttemptViewRouteRepository routes =
                proxy(new JdbcAttemptViewRouteRepository(named));
        var results = new ParticipantResultServiceImpl(access, subject, submittedSource(clock),
                proxy(new JdbcAutomaticResultRepository(named)), proxy(new JdbcResultReleaseRepository(named)),
                new ResultDisclosureServiceImpl(metrics), manager);
        var view = new SectionParticipantView(access, progression(clock), navigation, answers, forms, orders,
                revisions, contracts, caseContent(), snapshots(), results, routes, subject);
        var facts = new AttemptReadFactsServiceImpl(access, snapshots(), forms, orders, revisions, contracts, navigation,
                answers, proxy(new AttemptTimingServiceImpl(new JdbcAttemptTimingRepository(named), metrics)),
                null, manager, subject, false);
        return new ParticipantAttemptViewServiceImpl(subject, proxy(new JdbcAttemptViewRouteRepository(named)), facts,
                mock(ParticipantViewDisclosureReader.class),
                mock(ParticipantViewMediaReader.class), manager, metrics, clock, false, false, null, view,
                proxy(new uk.gegc.quizmaker.features.attempt.infra.repository.JdbcAttemptSubmissionRepository(named)));
    }

    private static NavigationService.NextCommand firstDelivery(SectionFixture fixture, long sectionVersion, long cursorVersion, String key) {
        return new NavigationService.NextCommand(fixture.attempt(), stateVersion(fixture), cursorVersion,
                navigationKey(fixture, key), sectionVersion);
    }

    private QuizRevision publishCaseText(QuizRevision revision, String prefix) {
        seedQuestionSources(QUIZ, revision.items());
        var passages = new HashMap<UUID, CaseContent.Source>();
        for (int index = 0; index < revision.caseBlocks().size(); index++) {
            passages.put(revision.caseBlocks().get(index).id(), new CaseContent.Direct(prefix + index));
        }
        authenticateOwner();
        caseContent().publish(new CaseContent.Command(revision, passages));
        contracts.bind(OWNER, revision.id(), bindings(revision));
        return revision;
    }

    private static void seedQuestionSources(UUID quiz, List<QuizRevision.Item> items) {
        // Bind only values. Keep publication and materialization on their original observed command paths.
        rc().executeWithoutResult(status -> {
            for (int first = 0; first < items.size(); first += 100) {
                var batch = items.subList(first, Math.min(first + 100, items.size()));
                var questions = new ArrayList<Object>();
                var owners = new ArrayList<Object>();
                var links = new ArrayList<Object>();
                for (var item : batch) {
                    var q = item.question();
                    String id = q.questionId().toString();
                    Collections.addAll(questions, id, q.type().name(), q.difficulty().name(),
                            q.questionText(), q.content(), OWNER.toString());
                    Collections.addAll(owners, id, OWNER.toString());
                    Collections.addAll(links, quiz.toString(), id);
                }
                var rows = String.join(",", Collections.nCopies(batch.size(), "(UUID_TO_BIN(?),?,?,?,?,UUID_TO_BIN(?))"));
                var pairs = String.join(",", Collections.nCopies(batch.size(), "(UUID_TO_BIN(?),UUID_TO_BIN(?))"));
                assertThat(sql.update("INSERT INTO questions(id,type,difficulty,question,content,source_owner_id) VALUES "
                        + rows, questions.toArray())).isEqualTo(batch.size());
                assertThat(sql.update("INSERT INTO question_source_authorities(question_id,owner_id) VALUES "
                        + pairs, owners.toArray())).isEqualTo(batch.size());
                assertThat(sql.update("INSERT INTO quiz_questions(quiz_id,question_id) VALUES "
                        + pairs, links.toArray())).isEqualTo(batch.size());
            }
        });
    }

    @Test void questionSourceBatchesRollBackTogetherAndRetryWithExactMembership() {
        var items = revision(51, false).items();
        var ids = items.stream().map(item -> item.question().questionId().toString()).toList();
        var writes = new ArrayList<Integer>();
        source.beforeSql = (query, connection) -> {
            if (!query.startsWith("INSERT INTO ")) return;
            writes.add(connection);
            if (writes.size() == 6) {
                throw new SQLException("Rejected final question links", "45000");
            }
        };
        try {
            assertThatThrownBy(() -> seedQuestionSources(QUIZ, items)).isInstanceOf(DataAccessException.class)
                    .hasStackTraceContaining("Rejected final question links");
        } finally {
            source.reset();
        }
        assertThat(writes).hasSize(6).containsOnly(writes.get(0));
        assertThat(named.queryForObject("SELECT COUNT(*) FROM questions WHERE BIN_TO_UUID(id) IN (:ids)",
                Map.of("ids", ids), Integer.class)).isZero();
        seedQuestionSources(QUIZ, items);
        var stored = named.queryForList("""
                SELECT BIN_TO_UUID(q.id) FROM questions q
                JOIN question_source_authorities a ON a.question_id=q.id AND a.owner_id=q.source_owner_id
                JOIN quiz_questions l ON l.question_id=q.id
                WHERE l.quiz_id=UUID_TO_BIN(:quiz) AND a.owner_id=UUID_TO_BIN(:owner) AND BIN_TO_UUID(q.id) IN (:ids)
                """, Map.of("ids", ids, "owner", OWNER.toString(), "quiz", QUIZ.toString()), String.class);
        assertThat(stored).containsExactlyInAnyOrderElementsOf(ids);
    }

    private QuizCaseContentServiceImpl caseContent() {
        return new QuizCaseContentServiceImpl(proxy(new JdbcQuizPublicationRepository(named)),
                proxy(new JdbcQuestionSourceScopeRepository(named)), revisions, proxy(new JdbcQuizCaseContentRepository(named)),
                proxy(new JdbcDocumentTextSelection(named)), metrics, manager, Clock.systemUTC());
    }

    private void recordSectionDelivery(SectionFixture fixture, UUID item, Cursor initial) {
        // A delivery prerequisite fixture, not proof of the #615 HTTP writer.
        rc().executeWithoutResult(tx -> {
            var binding = sql.queryForObject("""
                    SELECT BIN_TO_UUID(policy_snapshot_id) FROM attempt_trace_stream WHERE attempt_id=UUID_TO_BIN(?)
                    """, String.class, fixture.attempt().toString());
            var scope = new ExecutionTrace.Scope(fixture.attempt(), UUID.fromString(binding), fixture.layout().formId());
            new ExecutionTraceServiceImpl(new JdbcExecutionTraceRepository(named), manager, at(NOW), metrics)
                    .append(scope, new ExecutionTrace.Event(1, UUID.randomUUID(), ExecutionTrace.Type.QUESTION_DELIVERED,
                            ExecutionTrace.Actor.PARTICIPANT,
                            new ExecutionTrace.Data(UUID.randomUUID(), item, null, null, ExecutionTrace.ReasonCode.DELIVERED)));
            if (initial != null) {
                var repository = new JdbcNavigationRepository(named);
                var previous = repository.read(fixture.attempt());
                if (previous.isEmpty()) {
                    repository.initialize(fixture.attempt(), initial);
                } else {
                    assertThat(previous.get().version() + 1).isEqualTo(initial.version());
                    assertThat(repository.move(fixture.attempt(), previous.get().version(), item)).isTrue();
                }
            }
        });
    }

    private static NavigationService.Command navigate(SectionFixture fixture, UUID target, Long version, String key) {
        return new NavigationService.Command(fixture.attempt(), target, stateVersion(fixture), version, navigationKey(fixture, key));
    }

    private static Key navigationKey(SectionFixture fixture, String key) {
        return Key.from(key + "-" + fixture.attempt());
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder navigationRequest(
            SectionFixture fixture, UUID target, String key) {
        var json = new ObjectMapper().createObjectNode().put("formItemId", target.toString())
                .put("expectedStateVersion", stateVersion(fixture));
        return post("/api/v2/attempts/{attemptId}/navigation", fixture.attempt())
                .contentType("application/json").header("Idempotency-Key", key + "-" + fixture.attempt()).content(json.toString());
    }

    private static long stateVersion(SectionFixture fixture) {
        return sql.queryForObject("SELECT row_version FROM attempt_lifecycle_state WHERE attempt_id=UUID_TO_BIN(?)",
                Long.class, fixture.attempt().toString());
    }

    private static int navigationRows(SectionFixture fixture) {
        return sql.queryForObject("SELECT COUNT(*) FROM attempt_navigation_result WHERE attempt_id=UUID_TO_BIN(?)",
                Integer.class, fixture.attempt().toString());
    }

    private static Cursor cursor(SectionFixture fixture) {
        return rc().execute(tx -> new JdbcNavigationRepository(named).read(fixture.attempt()).orElseThrow());
    }

    private static boolean delivered(SectionFixture fixture, UUID item) {
        return rc().execute(tx -> new JdbcNavigationRepository(named).wasDelivered(fixture.attempt(), fixture.layout().formId(), item));
    }

    private static void assertNavigationFailure(NavigationException.Reason reason, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(NavigationException.class,
                failure -> assertThat(failure.reason()).isEqualTo(reason)).hasNoCause();
    }

    @AfterEach
    void cleanup() {
        source.reset();
        SecurityContextHolder.clearContext();
        metrics.close();
    }

    @Test
    void closesOnceResumesAndContinuesWithoutDeliveringContent() {
        var fixture = sectionAttempt(3, false, null, null);
        var service = progression(Clock.fixed(NOW, ZoneOffset.UTC));
        authenticateOwner();
        var first = fixture.section(0);
        var second = fixture.section(1);
        assertThat(service.read(fixture.attempt())).satisfies(view -> {
            assertThat(view.activeSectionId()).isEqualTo(first);
            assertThat(view.allowedActions()).containsExactly(SectionProgressService.Action.SUBMIT_SECTION);
        });
        assertSectionFailure(SectionCommandException.Reason.NOT_FOUND, () -> service.submit(fixture.submit(1, 0, true, "hidden")));
        assertSectionFailure(SectionCommandException.Reason.CONFIRMATION_REQUIRED, () -> service.submit(fixture.submit(0, 0, false, "confirm")));
        assertThat(sectionRows(fixture)).isZero();
        var cmd = fixture.submit(0, 0, true, "close");
        var closed = service.submit(cmd);
        assertThat(closed.phase()).isEqualTo(Phase.WAITING);
        assertThat(closed.clockHandoff().activation()).isEqualTo(SectionExecutionPolicy.ClockActivation.PARTICIPANT_DRIVEN_UNTIMED);

        var restarted = progression(Clock.fixed(NOW.plusSeconds(600), ZoneOffset.UTC));
        assertThat(restarted.read(fixture.attempt())).satisfies(view -> {
            assertThat(view.activeSectionId()).isNull();
            assertThat(view.allowedActions()).containsExactly(SectionProgressService.Action.CONTINUE_SECTION);
        });
        assertSectionFailure(SectionCommandException.Reason.NOT_FOUND, () -> rc().executeWithoutResult(
                ignored -> restarted.requireWritableItem(fixture.attempt(), fixture.item(0), NOW.plusSeconds(600))));
        var advance = new SectionProgressService.Continuation(fixture.attempt(), 1, Key.from("continue-" + fixture.attempt()));
        assertThat(restarted.continueSection(advance).sectionId()).isEqualTo(second);
        assertThat(restarted.submit(cmd)).satisfies(replay -> {
            assertThat(replay.replayed()).isTrue();
            assertThat(replay.commandId()).isEqualTo(closed.commandId());
            assertThat(replay.phase()).isEqualTo(closed.phase());
            assertThat(replay.sectionVersion()).isEqualTo(1);
        });
        assertSectionFailure(SectionCommandException.Reason.CONFLICT, () -> restarted.submit(fixture.submit(0, 0, false, "close")));
        assertSectionFailure(SectionCommandException.Reason.NOT_FOUND, () -> rc().executeWithoutResult(
                ignored -> restarted.requireWritableItem(fixture.attempt(), fixture.item(0), NOW.plusSeconds(600))));
        rc().executeWithoutResult(ignored -> restarted.requireWritableItem(fixture.attempt(), fixture.item(1), NOW.plusSeconds(600)));
        assertThat(sectionRows(fixture)).isEqualTo(2);
        assertThat(sql.queryForObject("""
                SELECT COUNT(*) FROM attempt_trace_event
                WHERE attempt_id=UUID_TO_BIN(?) AND event_type='QUESTION_DELIVERED'
                """, Integer.class, fixture.attempt().toString())).isZero();

        sql.update("""
                DELETE rp FROM role_permissions rp JOIN roles r ON r.role_id=rp.role_id
                JOIN permissions p ON p.permission_id=rp.permission_id
                WHERE r.role_name='FORM_STRUCTURE_TEST' AND p.permission_name='ATTEMPT_CREATE'
                """);
        try {
            assertThat(restarted.read(fixture.attempt()).allowedActions()).isEmpty();
            assertSectionFailure(SectionCommandException.Reason.NOT_FOUND, () -> restarted.submit(cmd));
            assertSectionFailure(SectionCommandException.Reason.NOT_FOUND, () -> restarted.continueSection(advance));
        } finally {
            grantSectionWrite();
        }
        var other = UUID.randomUUID();
        sql.update("INSERT INTO users(user_id,username,email,password) VALUES(UUID_TO_BIN(?),?,?,?)",
                other.toString(), other.toString(), other + "@example.invalid", "fixture");
        sql.update("""
                INSERT INTO user_roles(user_id,role_id)
                SELECT UUID_TO_BIN(?),role_id FROM roles WHERE role_name='FORM_STRUCTURE_TEST'
                """, other.toString());
        authenticate(other);
        assertSectionFailure(SectionCommandException.Reason.NOT_FOUND, () -> restarted.read(fixture.attempt()));
        assertSectionFailure(SectionCommandException.Reason.NOT_FOUND, () -> restarted.submit(cmd));
    }

    @Test
    void requiredAnswersAndRollbackLeaveNeitherStepNorReceipt() {
        var required = sectionAttempt(2, true, null, null);
        var service = progression(Clock.fixed(NOW, ZoneOffset.UTC));
        authenticateOwner();
        assertSectionFailure(SectionCommandException.Reason.INCOMPLETE, () -> service.submit(required.submit(0, 0, true, "required")));
        assertThat(sectionRows(required)).isZero();
        var fixture = sectionAttempt(2, false, null, null);
        authenticateOwner();
        var cmd = fixture.submit(0, 0, true, "rollback");
        rc().executeWithoutResult(transaction -> {
            service.submit(cmd);
            assertThat(sectionRows(fixture)).isEqualTo(1);
            transaction.setRollbackOnly();
        });
        assertThat(sectionRows(fixture)).isZero();
        assertThat(service.submit(cmd).replayed()).isFalse();
        assertThat(sectionRows(fixture)).isEqualTo(1);
        var incompatible = rc();
        incompatible.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
        assertThatThrownBy(() -> incompatible.executeWithoutResult(transaction -> service.read(fixture.attempt())))
                .isInstanceOf(AttemptTransactionException.class);
    }

    @Test
    void twoParticipantCommandsRaceOnTheAttemptAndOnlyOneCanClose() throws Exception {
        var fixture = sectionAttempt(2, false, null, null);
        var service = progression(Clock.fixed(NOW, ZoneOffset.UTC));
        var winnerReachedInsert = new CountDownLatch(1);
        var releaseWinner = new CountDownLatch(1);
        var competitorReachedLock = new CountDownLatch(1);
        source.beforeSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_section_step")) {
                winnerReachedInsert.countDown();
                await(releaseWinner);
            } else if (winnerReachedInsert.getCount() == 0 && statement.contains("FROM attempt_lifecycle_state")
                    && statement.contains("FOR UPDATE")) {
                competitorReachedLock.countDown();
            }
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> {
                authenticateOwner();
                try { return service.submit(fixture.submit(0, 0, true, "first")); }
                finally { SecurityContextHolder.clearContext(); }
            });
            assertThat(winnerReachedInsert.await(10, TimeUnit.SECONDS)).isTrue();
            var second = pool.submit(() -> {
                authenticateOwner();
                try {
                    assertSectionFailure(SectionCommandException.Reason.STALE,
                            () -> service.submit(fixture.submit(0, 0, true, "second")));
                } finally { SecurityContextHolder.clearContext(); }
            });
            assertThat(competitorReachedLock.await(10, TimeUnit.SECONDS)).isTrue();
            releaseWinner.countDown();
            assertThat(first.get(20, TimeUnit.SECONDS).phase()).isEqualTo(Phase.WAITING);
            second.get(20, TimeUnit.SECONDS);
        } finally {
            releaseWinner.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
            source.beforeSql = null;
        }
        assertThat(sectionRows(fixture)).isEqualTo(1);
    }

    @Test
    void suppliedExpiryRetainsTheDeadlineAndHasOneTerminalHandoff() throws Exception {
        var fixture = sectionAttempt(2, true, Duration.ofMinutes(10), null);
        var late = NOW.plusSeconds(1_800);
        var service = progression(Clock.fixed(late, ZoneOffset.UTC));
        var first = due(fixture, 0, 0);
        var result = service.applyExpiry(first);
        assertThat(result.phase()).isEqualTo(Phase.WAITING);
        assertThat(result.clockHandoff()).satisfies(next -> {
            assertThat(next.sectionId()).isEqualTo(fixture.section(1));
            assertThat(next.previousEffectiveClosure()).isEqualTo(first.deadline());
            assertThat(next.activation()).isEqualTo(SectionExecutionPolicy.ClockActivation.AT_PREVIOUS_CLOSURE);
        });
        authenticateOwner();
        assertThat(service.read(fixture.attempt()).activeSectionId()).isNull();
        var last = due(fixture, 1, 1);
        var gate = new CountDownLatch(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<SectionProgressService.Result> duplicate = () -> {
                gate.countDown();
                assertThat(gate.await(10, TimeUnit.SECONDS)).isTrue();
                return service.applyExpiry(last);
            };
            var firstCall = pool.submit(duplicate);
            var secondCall = pool.submit(duplicate);
            var outcomes = List.of(firstCall.get(20, TimeUnit.SECONDS), secondCall.get(20, TimeUnit.SECONDS));
            assertThat(outcomes).extracting(SectionProgressService.Result::replayed).containsExactlyInAnyOrder(false, true);
            assertThat(outcomes).extracting(SectionProgressService.Result::terminalRequestId).containsOnly(last.eventId());
            assertThat(outcomes).extracting(SectionProgressService.Result::phase).containsOnly(Phase.TERMINAL_REQUIRED);
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(sectionRows(fixture)).isEqualTo(2);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_accepted_response WHERE attempt_id=UUID_TO_BIN(?)",
                Integer.class, fixture.attempt().toString())).isZero();

        var entire = sectionAttempt(2, false, Duration.ofMinutes(10), null, false, END_ATTEMPT);
        var whole = due(entire, 0, 0);
        var terminal = service.applyExpiry(whole);
        assertThat(terminal.phase()).isEqualTo(Phase.TERMINAL_REQUIRED);
        assertThat(terminal.terminalRequestId()).isEqualTo(whole.eventId());
        assertThat(terminal.clockHandoff()).isNull();
        assertThat(sectionRows(entire)).isEqualTo(1);
    }

    @Test
    void onlyAnUncommittedExpiryDependsOnTheReceivingNodesClock() {
        var fixture = sectionAttempt(2, false, Duration.ofMinutes(10), null);
        var deadline = NOW.plusSeconds(600);
        var event = due(fixture, 0, 0);
        var slower = progression(Clock.fixed(deadline.minusMillis(50), ZoneOffset.UTC));
        assertSectionFailure(SectionCommandException.Reason.INACTIVE, () -> slower.applyExpiry(event));
        assertThat(sectionRows(fixture)).isZero();

        var onTime = progression(Clock.fixed(deadline, ZoneOffset.UTC));
        var first = onTime.applyExpiry(event);
        var replay = slower.applyExpiry(event);
        assertThat(first.replayed()).isFalse();
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.commandId()).isEqualTo(first.commandId());
        assertThat(replay.sectionVersion()).isEqualTo(first.sectionVersion());
        assertThat(replay.clockHandoff()).isEqualTo(first.clockHandoff());
        var changed = new SectionProgressService.Due(fixture.attempt(), fixture.section(0), 0, event.eventId(), deadline.plusSeconds(1));
        assertSectionFailure(SectionCommandException.Reason.CONFLICT, () -> slower.applyExpiry(changed));
        assertThat(sectionRows(fixture)).isEqualTo(1);
    }

    @Test
    void boundedBreakAndExplicitEarlyStartUsePersistedDeadlinesAfterRestart() {
        var automatic = sectionAttempt(2, false, Duration.ofMinutes(15), Duration.ofMinutes(5));
        var early = sectionAttempt(2, false, Duration.ofMinutes(15), Duration.ofMinutes(5));
        authenticateOwner();
        progression(at(NOW)).submit(automatic.submit(0, 0, true, "automatic"));
        progression(at(NOW)).submit(early.submit(0, 0, true, "early"));
        var beforeBreakEnd = progression(at(NOW.plusSeconds(120)));
        var waiting = beforeBreakEnd.read(automatic.attempt());
        assertThat(waiting.activeSectionId()).isNull();
        assertThat(waiting.sectionTiming()).isEqualTo(new SectionProgressService.TimingView(
                SectionProgressService.ClockStatus.BREAK, NOW.plusSeconds(120), NOW.plusSeconds(300),
                NOW.plusSeconds(1200), NOW.plusSeconds(300)));
        assertThat(beforeBreakEnd.checkDeliveryTiming(automatic.attempt()).permitted()).isFalse();
        var command = new SectionProgressService.Continuation(early.attempt(), 1, Key.from("early-start"));
        var initialEvent = due(early, 1, 1).eventId();
        assertThat(beforeBreakEnd.continueSection(command).phase()).isEqualTo(Phase.ACTIVE);

        var restarted = progression(at(NOW.plusSeconds(600)));
        var automaticallyRunning = restarted.read(automatic.attempt());
        assertThat(automaticallyRunning.phase()).isEqualTo(Phase.WAITING);
        assertThat(automaticallyRunning.activeSectionId()).isNull();
        assertThat(automaticallyRunning.sectionTiming()).isEqualTo(new SectionProgressService.TimingView(
                SectionProgressService.ClockStatus.RUNNING, NOW.plusSeconds(600), NOW.plusSeconds(300),
                NOW.plusSeconds(1200), null));
        assertThat(sectionRows(automatic)).isOne();
        assertThat(restarted.continueSection(command).replayed()).isTrue();
        assertThat(restarted.read(early.attempt()).sectionTiming().startsAt()).isEqualTo(NOW.plusSeconds(120));
        assertThat(due(early, 1, 2)).satisfies(saved -> {
            assertThat(saved.eventId()).isEqualTo(initialEvent);
            assertThat(saved.deadline()).isEqualTo(NOW.plusSeconds(1020));
        });
    }

    @Test
    void noBreakDoesNotRestartTheClockAndExpiryRunsBeforeFirstDeliveryEligibility() {
        var late = sectionAttempt(2, false, Duration.ofMinutes(10), null);
        var onTime = sectionAttempt(2, false, Duration.ofMinutes(10), null);
        authenticateOwner();
        progression(at(NOW)).submit(late.submit(0, 0, true, "close-late"));
        progression(at(NOW)).submit(onTime.submit(0, 0, true, "close-on-time"));
        var clockRunning = progression(at(NOW.plusSeconds(180)));
        assertThat(clockRunning.read(onTime.attempt()).sectionTiming().effectiveDeadline()).isEqualTo(NOW.plusSeconds(600));
        assertThat(clockRunning.checkDeliveryTiming(onTime.attempt()).permitted()).isTrue();
        assertThat(sectionRows(onTime)).isOne();
        assertThat(sql.queryForObject("SELECT last_sequence FROM attempt_trace_stream WHERE attempt_id=UUID_TO_BIN(?)",
                Long.class, onTime.attempt().toString())).isEqualTo(2);

        var afterRestart = progression(at(NOW.plusSeconds(600)));
        var stored = due(late, 1, 1);
        assertThat(afterRestart.read(late.attempt()).sectionTiming()).isEqualTo(new SectionProgressService.TimingView(
                SectionProgressService.ClockStatus.EXPIRED, NOW.plusSeconds(600), NOW, NOW.plusSeconds(600), null));
        assertThat(sectionRows(late)).isOne();
        assertThat(afterRestart.checkDeliveryTiming(late.attempt())).isEqualTo(
                new SectionProgressService.DeliveryEligibility(false, stored.eventId()));
        assertThat(sectionRows(late)).isEqualTo(2);
        var worker = expiryWorker(at(NOW.plusSeconds(601)));
        var finished = worker.expire(late.attempt());
        assertThat(finished.outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
        assertThat(worker.expire(late.attempt()).acknowledgement()).isEqualTo(finished.acknowledgement());
        assertThat(afterRestart.applyExpiry(stored).terminalRequestId()).isEqualTo(stored.eventId());
        assertThat(afterRestart.read(late.attempt()).sectionTiming()).isNull();
        assertThat(acceptedRows(late)).isZero();
    }

    @ParameterizedTest
    @ValueSource(ints = {479, 480, 481})
    void workerSelectsEarlierScopeAndAnOverallTieUsesTheTerminalHandoff(int overallSeconds) {
        var fixture = sectionAttempt(2, true, Duration.ofSeconds(480), null, false, CLOSE_SECTION,
                Duration.ofSeconds(overallSeconds));
        var now = NOW.plusSeconds(481);
        var worker = expiryWorker(at(now));
        var clockEvent = due(fixture, 0, 0);
        var candidates = rc().execute(status -> new JdbcAttemptExpiryRepository(named).due(now, 100,
                new AttemptExpiryService.Cursor(NOW.plusSeconds(478), fixture.attempt())));
        assertThat(candidates.stream().filter(cursor -> cursor.attemptId().equals(fixture.attempt()))
                .map(AttemptExpiryService.Cursor::deadline).toList()).containsExactlyElementsOf(
                overallSeconds == 480 ? List.of(clockEvent.deadline())
                        : Stream.of(clockEvent.deadline(), NOW.plusSeconds(overallSeconds)).sorted().toList());
        var first = worker.expire(fixture.attempt());
        var expected = overallSeconds > 480 ? AttemptExpiryService.Outcome.SECTION_CLOSED
                : AttemptExpiryService.Outcome.EXPIRED;
        assertThat(first.outcome()).isEqualTo(expected);
        if (overallSeconds > 480) assertThat(first.acknowledgement()).isNull();
        else assertThat(first.acknowledgement()).isNotNull();
        var step = rc().execute(status -> new JdbcSectionProgressRepository(named).latest(fixture.attempt()).orElseThrow());
        assertThat(step.effectiveAt()).isEqualTo(NOW.plusSeconds(Math.min(overallSeconds, 480)));
        assertThat(step.transition()).isEqualTo(overallSeconds > 480 ? Transition.EXPIRED : Transition.TERMINAL_DUE);
        assertThat(acceptedRows(fixture)).isZero();
        if (overallSeconds > 480) {
            assertThat(step.commandId()).isEqualTo(clockEvent.eventId());
            assertThat(worker.expire(fixture.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
        } else {
            assertThat(step.commandId()).isNotEqualTo(clockEvent.eventId());
        }
        assertThat(expiryWorker(at(now.plusSeconds(5))).expire(fixture.attempt()).outcome())
                .isEqualTo(AttemptExpiryService.Outcome.REPLAYED);
        assertThat(sectionRows(fixture)).isEqualTo(overallSeconds > 480 ? 2 : 1);
    }

    @Test
    void schedulerPageClosesDueSectionAndLeavesUntimedControlUntouched() {
        var duration = Duration.ofSeconds(583);
        var fixture = sectionAttempt(2, true, duration, null);
        var untimed = sectionAttempt(2, false, null, null);
        var deadline = NOW.plus(duration);
        var cursor = new AttemptExpiryService.Cursor(deadline.minusNanos(1_000), fixture.attempt());
        var batch = expiryWorker(at(deadline)).runBatch(1, cursor);
        assertThat(batch).isEqualTo(new AttemptExpiryService.Batch(1, 1, 0,
                new AttemptExpiryService.Cursor(deadline, fixture.attempt())));
        assertThat(sectionRows(fixture)).isOne();
        assertThat(sectionRows(untimed)).isZero();
        authenticateOwner();
        assertThat(progression(at(deadline)).read(fixture.attempt()).sectionTiming().startsAt()).isEqualTo(deadline);
        assertThat(progression(at(deadline)).read(untimed.attempt()).sectionTiming()).isNull();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_section_timing WHERE attempt_id=UUID_TO_BIN(?)",
                Integer.class, untimed.attempt().toString())).isZero();
    }

    @Test
    void confirmedLastSectionFinishesOnceAndSurvivesTheOverallDeadline() {
        var fixture = sectionAttempt(2, false, Duration.ofMinutes(10), null, false, CLOSE_SECTION, Duration.ofMinutes(20));
        authenticateOwner();
        var participant = progression(at(NOW));
        participant.submit(fixture.submit(0, 0, true, "first-section"));
        participant.continueSection(new SectionProgressService.Continuation(fixture.attempt(), 1, Key.from("continue")));
        assertThat(participant.read(fixture.attempt()).allowedActions()).containsExactly(SectionProgressService.Action.FINISH_QUIZ);
        assertSectionFailure(SectionCommandException.Reason.INACTIVE,
                () -> participant.submit(fixture.submit(1, 2, true, "last-section")));
        var command = finish(fixture, true, "finish");
        var cancelled = new AttemptSubmissionService.Command(command.attemptId(), command.expectedStateVersion(),
                false, command.key(), command.sectionId(), command.expectedSectionVersion());
        assertThatThrownBy(() -> submission(at(NOW), participant).submit(cancelled))
                .isInstanceOfSatisfying(AttemptSubmissionException.class, failure ->
                        assertThat(failure.reason()).isEqualTo(AttemptSubmissionException.Reason.CONFIRMATION_REQUIRED));
        assertThat(sectionRows(fixture)).isEqualTo(2);
        assertThat(attemptRows("attempt_submission", fixture)).isZero();
        var finished = submission(at(NOW), participant).submit(command);
        assertThat(finished.replayed()).isFalse();
        assertThat(participant.read(fixture.attempt()).phase()).isEqualTo(Phase.COMPLETE);
        assertThat(participant.read(fixture.attempt()).sectionTiming()).isNull();
        var deadline = NOW.plusSeconds(1200);
        assertThat(expiryWorker(at(deadline)).expire(fixture.attempt()).outcome())
                .isEqualTo(AttemptExpiryService.Outcome.ALREADY_TERMINAL);
        var restarted = submission(at(deadline), progression(at(deadline)));
        assertThat(restarted.submit(command)).isEqualTo(new AttemptSubmissionService.Result(
                finished.attemptId(), finished.submissionId(), finished.stateVersion(), true));
        assertThatThrownBy(() -> restarted.submit(cancelled))
                .isInstanceOfSatisfying(AttemptSubmissionException.class, failure ->
                        assertThat(failure.reason()).isEqualTo(AttemptSubmissionException.Reason.CONFLICT));
        sql.update("""
                DELETE rp FROM role_permissions rp JOIN roles r ON r.role_id=rp.role_id
                JOIN permissions p ON p.permission_id=rp.permission_id
                WHERE r.role_name='FORM_STRUCTURE_TEST' AND p.permission_name='ATTEMPT_CREATE'
                """);
        try {
            assertThat(progression(at(deadline)).read(fixture.attempt()).phase()).isEqualTo(Phase.COMPLETE);
            assertThatThrownBy(() -> restarted.submit(command))
                    .isInstanceOfSatisfying(AttemptSubmissionException.class, failure ->
                            assertThat(failure.reason()).isEqualTo(AttemptSubmissionException.Reason.NOT_FOUND));
        } finally {
            grantSectionWrite();
        }
        assertThat(sectionRows(fixture)).isEqualTo(3);
        assertThat(attemptRows("attempt_submission", fixture)).isOne();
        assertThat(attemptRows("attempt_finalization_intent", fixture)).isOne();
    }

    @Test
    void priorExpiredOmissionsDoNotBlockFinalSubmissionOrGradingOfSavedEdits() {
        var fixture = sectionAttempt(2, true, Duration.ofMinutes(10), null, true);
        var now = NOW.plusSeconds(600);
        var clock = at(now);
        assertThat(expiryWorker(clock).expire(fixture.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.SECTION_CLOSED);
        authenticateOwner();
        var sections = progression(clock);
        sections.continueSection(new SectionProgressService.Continuation(fixture.attempt(), 1, navigationKey(fixture, "final-open")));
        var commands = submission(clock, sections);
        assertThatThrownBy(() -> commands.submit(finish(fixture, true, "incomplete")))
                .isInstanceOfSatisfying(AttemptSubmissionException.class, failure -> {
                    assertThat(failure.reason()).isEqualTo(AttemptSubmissionException.Reason.INCOMPLETE);
                    assertThat(failure.missing()).containsExactly(fixture.item(1), fixture.item(1, 1));
                });
        assertThat(sectionRows(fixture)).isEqualTo(2);
        assertThat(attemptRows("attempt_submission", fixture)).isZero();

        var edited = saveSectionResponses(fixture, sections, clock, false, 1);
        var command = finish(fixture, true, "complete");
        var finished = commands.submit(command);
        assertThat(acceptedRows(fixture)).isEqualTo(edited.size());
        assertThat(sql.queryForObject("SELECT unanswered_count FROM attempt_submission WHERE attempt_id=UUID_TO_BIN(?)",
                Integer.class, fixture.attempt().toString())).isEqualTo(2);
        assertThat(commands.submit(command).submissionId()).isEqualTo(finished.submissionId());
        var grading = grading(clock);
        var result = grading.finalizeSubmission(finished.submissionId());
        assertThat(result.items().stream().filter(item -> item.responseId() != null).map(item -> item.formItemId()))
                .containsExactlyElementsOf(edited.stream().map(StructuredFormLayout.Membership::formItemId).toList());
        assertThat(result.items().stream().limit(2)).allSatisfy(item -> assertThat(item.responseId()).isNull());
        assertThat(grading.finalizeSubmission(finished.submissionId()).id()).isEqualTo(result.id());
    }

    @Test
    void pendingTerminalRequestSurvivesReachedResultTriggerFailureAndWorkerRestart() {
        var fixture = sectionAttempt(2, true, Duration.ofMinutes(10), Duration.ofMinutes(5));
        var closing = NOW.plusSeconds(600);
        assertThat(expiryWorker(at(closing)).expire(fixture.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.SECTION_CLOSED);
        var deadline = closing.plusSeconds(900);
        var due = due(fixture, 1, 1);
        assertThat(due.deadline()).isEqualTo(deadline);
        progression(at(deadline)).applyExpiry(due);
        assertThat(attemptRows("attempt_expiry_work", fixture)).isZero();
        assertThat(attemptRows("attempt_section_terminal_work", fixture)).isOne();
        var observed = deadline.plusSeconds(300);
        var candidates = rc().execute(tx -> new JdbcAttemptExpiryRepository(named).due(observed, 100,
                new AttemptExpiryService.Cursor(deadline.minusNanos(1_000), fixture.attempt())));
        assertThat(candidates).contains(new AttemptExpiryService.Cursor(deadline, fixture.attempt()));
        assertThat(sql.queryForList("""
                EXPLAIN SELECT attempt_id, effective_deadline
                FROM attempt_section_terminal_work FORCE INDEX (ix_section_terminal_due)
                WHERE effective_deadline <= ? AND (effective_deadline > ?
                    OR (effective_deadline = ? AND attempt_id > UUID_TO_BIN(?)))
                ORDER BY effective_deadline, attempt_id LIMIT 2
                """, java.sql.Timestamp.from(observed), java.sql.Timestamp.from(deadline.minusNanos(1_000)),
                java.sql.Timestamp.from(deadline.minusNanos(1_000)), fixture.attempt().toString()))
                .anySatisfy(row -> assertThat(row.get("key")).isEqualTo("ix_section_terminal_due"));

        var reached = new AtomicInteger();
        source.beforeSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_finalization_intent")) {
                reached.incrementAndGet();
                throw new SQLException("Synthetic result trigger write failure", "08006");
            }
        };
        try {
            assertThatThrownBy(() -> expiryWorker(at(observed)).expire(fixture.attempt()))
                    .isInstanceOf(AttemptExpiryService.Failure.class);
        } finally {
            source.beforeSql = null;
        }
        assertThat(reached.get()).isOne();
        assertThat(attemptRows("attempt_submission", fixture)).isZero();
        assertThat(attemptRows("attempt_finalization_intent", fixture)).isZero();
        assertThat(attemptRows("attempt_section_terminal_work", fixture)).isOne();
        var restarted = expiryWorker(at(observed));
        var outcome = restarted.expire(fixture.attempt());
        assertThat(outcome.outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
        assertThat(attemptRows("attempt_section_terminal_work", fixture)).isZero();
        assertThat(attemptRows("attempt_finalization_intent", fixture)).isOne();
        assertThat(acceptedRows(fixture)).isZero();
        assertThat(sql.queryForObject("SELECT submitted_at FROM attempt_submission WHERE attempt_id=UUID_TO_BIN(?)",
                java.time.LocalDateTime.class, fixture.attempt().toString()).toInstant(ZoneOffset.UTC)).isEqualTo(deadline);
        assertThat(sql.queryForObject("SELECT BIN_TO_UUID(command_id) FROM attempt_submission WHERE attempt_id=UUID_TO_BIN(?)",
                String.class, fixture.attempt().toString())).isEqualTo(due.eventId().toString());
        assertThat(restarted.expire(fixture.attempt()).acknowledgement()).isEqualTo(outcome.acknowledgement());
        assertThat(grading(at(observed)).finalizeSubmission(outcome.acknowledgement().resultId()).score().earned()).isZero();
    }

    @Test
    void finalSectionWriteRollsBackWithItsCallerAndAnIndependentAttemptFinishesWhileItIsLocked() throws Exception {
        var revision = save(revision(2, false));
        var first = sectionAttempt(revision, false, Duration.ofMinutes(10), null, false,
                CLOSE_SECTION, null, null, null, ignored -> List.of());
        var peer = sectionAttempt(revision, false, Duration.ofMinutes(10), null, false,
                CLOSE_SECTION, null, null, null, ignored -> List.of());
        authenticateOwner();
        var clock = at(NOW);
        var sections = progression(clock);
        for (var fixture : List.of(first, peer)) {
            sections.submit(fixture.submit(0, 0, true, "close-first"));
            sections.continueSection(new SectionProgressService.Continuation(fixture.attempt(), 1, navigationKey(fixture, "open-last")));
        }
        var deadline = NOW.plusSeconds(600);
        var command = finish(first, true, "finish-race");
        var peerCommand = finish(peer, true, "finish-race");
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var candidate = executor.submit(() -> {
                authenticateOwner();
                try {
                    return rc().execute(tx -> {
                        var finished = submission(clock, sections).submit(command);
                        assertThat(sectionRows(first)).isEqualTo(3);
                        assertThat(attemptRows("attempt_finalization_intent", first)).isOne();
                        reached.countDown();
                        try {
                            awaitNavigationGate(release);
                        } catch (SQLException failure) {
                            throw new AssertionError("The finish transaction was not released", failure);
                        }
                        tx.setRollbackOnly();
                        return finished;
                    });
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            assertThat(reached.await(25, TimeUnit.SECONDS)).isTrue();
            assertThat(expiryWorker(at(deadline)).expire(first.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.BUSY);
            assertThat(attemptRows("attempt_submission", first)).isZero();
            assertThat(submission(clock, sections).submit(peerCommand).replayed()).isFalse();
            assertThat(attemptRows("attempt_finalization_intent", peer)).isOne();
            release.countDown();
            var rolledBack = candidate.get(25, TimeUnit.SECONDS);
            assertThat(sectionRows(first)).isEqualTo(2);
            assertThat(attemptRows("attempt_submission", first)).isZero();
            assertThat(attemptRows("attempt_finalization_intent", first)).isZero();
            var retry = submission(clock, sections).submit(command);
            assertThat(retry.submissionId()).isNotEqualTo(rolledBack.submissionId());
            assertThat(attemptRows("attempt_finalization_intent", first)).isOne();
            assertThat(expiryWorker(at(deadline)).expire(first.attempt()).outcome())
                    .isEqualTo(AttemptExpiryService.Outcome.ALREADY_TERMINAL);
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(25, TimeUnit.SECONDS)).isTrue();
        }
    }

    private uk.gegc.quizmaker.features.result.application.AutomaticResultService grading(Clock clock) {
        return new uk.gegc.quizmaker.features.result.application.impl.AutomaticResultServiceImpl(submittedSource(clock),
                proxy(new uk.gegc.quizmaker.features.result.infra.repository.JdbcAutomaticResultRepository(named)),
                new ExecutionTraceServiceImpl(new JdbcExecutionTraceRepository(named), manager, clock, metrics), clock, metrics, manager);
    }

    private SubmittedAttemptSource submittedSource(Clock clock) {
        return proxy(new SubmittedAttemptSourceImpl(proxy(new JdbcSubmittedAttemptRepository(named)), lifecycle(clock),
                snapshots(), proxy(new JdbcFixedFormRepository(named)), proxy(new JdbcFormOptionOrderRepository(named)),
                revisions, contracts, proxy(new JdbcBranchingRepository(named)), manager));
    }

    private PublicPracticeResultWorkImpl resultWorker(Clock clock) {
        return new PublicPracticeResultWorkImpl(new JdbcPublicPracticeResultWorkRepository(named), grading(clock),
                publicResultRelease(clock), clock, metrics, manager);
    }

    private ImmediateResultReleaseServiceImpl publicResultRelease(Clock clock) {
        QuizPracticeSourceService sources = proxy(new QuizPracticeSourceServiceImpl(new JdbcQuizPracticeSourceRepository(named), revisions));
        return new ImmediateResultReleaseServiceImpl(submittedSource(clock), sources,
                proxy(new JdbcAutomaticResultRepository(named)), proxy(new JdbcResultReleaseRepository(named)),
                new ExecutionTraceServiceImpl(new JdbcExecutionTraceRepository(named), manager, clock, metrics),
                proxy(new JdbcResultNotificationEventRepository(named)), clock, metrics, manager);
    }

    @Test
    void clockRegressionDuringFinishKeepsTheReceiptAndGradeConsistent() {
        var fixture = sectionAttempt(2, false, Duration.ofMinutes(10), null, true);
        authenticateOwner();
        var sections = progression(at(NOW));
        openThroughLastSection(fixture, sections);
        var editAt = at(NOW.plusSeconds(50));
        var edited = saveSectionResponses(fixture, progression(editAt), editAt, false, 1);
        var command = finish(fixture, true, "clock-regression");
        var receivedAt = NOW.plusSeconds(100);
        var samples = new AtomicInteger();
        Clock rewind = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return Clock.fixed(instant(), zone); }
            @Override public Instant instant() {
                return samples.getAndIncrement() == 0 ? receivedAt : receivedAt.minusMillis(1);
            }
        };
        var finished = submission(rewind, progression(rewind)).submit(command);
        assertThat(samples.get()).isGreaterThan(1);
        var times = sql.queryForMap("""
                SELECT s.submitted_at, j.effective_at, MAX(a.accepted_at) AS last_acceptance
                FROM attempt_submission s JOIN attempt_section_step j ON j.command_id=s.command_id
                JOIN attempt_accepted_response a ON a.attempt_id=s.attempt_id
                WHERE s.attempt_id=UUID_TO_BIN(?) GROUP BY s.submitted_at, j.effective_at
                """, fixture.attempt().toString());
        assertThat(times.get("submitted_at")).isEqualTo(times.get("effective_at"));
        assertThat(times.get("last_acceptance")).isEqualTo(times.get("submitted_at"));
        var after = at(receivedAt.plusSeconds(1));
        var replay = submission(after, progression(after)).submit(command);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.submissionId()).isEqualTo(finished.submissionId());
        var result = grading(after).finalizeSubmission(finished.submissionId());
        assertThat(result.items().stream().filter(item -> item.responseId() != null).map(item -> item.formItemId()))
                .containsExactlyElementsOf(edited.stream().map(StructuredFormLayout.Membership::formItemId).toList());
        assertThat(attemptRows("attempt_finalization_intent", fixture)).isOne();
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 5})
    void finishRequiresEveryPriorClosureThroughOneBoundedJournalRead(int count) {
        var fixture = sectionAttempt(count, false, null, null);
        authenticateOwner();
        var clock = at(NOW);
        var sections = progression(clock);
        openThroughLastSection(fixture, sections);
        var repository = new JdbcSectionProgressRepository(named);
        var first = rc().execute(tx -> repository.byVersion(fixture.attempt(), 1).orElseThrow());
        var command = new AttemptSubmissionService.Command(fixture.attempt(), stateVersion(fixture), true,
                navigationKey(fixture, "checked-finish"), fixture.section(count - 1), 2L * (count - 1));
        var receiptsBefore = sectionReceipts(fixture);
        assertThat(sql.update("DELETE FROM attempt_section_step WHERE attempt_id=UUID_TO_BIN(?) AND section_version=1",
                fixture.attempt().toString())).isOne();
        var commands = submission(clock, sections);
        source.selects.clear();
        assertThatThrownBy(() -> commands.submit(command)).isInstanceOfSatisfying(AttemptSubmissionException.class,
                failure -> assertThat(failure.reason()).isEqualTo(AttemptSubmissionException.Reason.CORRUPT));
        assertThat(source.selects).filteredOn(statement -> statement.contains("FROM attempt_section_step"))
                .singleElement().satisfies(statement -> assertThat(statement).contains("ORDER BY section_version LIMIT ?"));
        assertThat(stateVersion(fixture)).isEqualTo(command.expectedStateVersion());
        assertThat(sectionReceipts(fixture)).isEqualTo(receiptsBefore);
        assertThat(attemptRows("attempt_submission", fixture)).isZero();
        assertThat(attemptRows("attempt_finalization_intent", fixture)).isZero();
        rc().executeWithoutResult(tx -> repository.append(first));
        assertThat(commands.submit(command).replayed()).isFalse();
        assertThat(attemptRows("attempt_finalization_intent", fixture)).isOne();
    }

    @Test
    void pendingTerminalExpirySurvivesAClockRegressionBetweenBatchSelectionAndClaim() {
        var fixture = sectionAttempt(2, false, Duration.ofSeconds(733), null);
        authenticateOwner();
        openThroughLastSection(fixture, progression(at(NOW)));
        var due = due(fixture, 1, 2);
        var deadline = due.deadline();
        assertThat(progression(at(deadline)).applyExpiry(due).terminalRequestId()).isEqualTo(due.eventId());
        assertThat(attemptRows("attempt_section_terminal_work", fixture)).isOne();
        assertThat(attemptRows("attempt_expiry_work", fixture)).isZero();
        var samples = new AtomicInteger();
        Clock rewind = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return Clock.fixed(instant(), zone); }
            @Override public Instant instant() {
                return samples.getAndIncrement() == 0 ? deadline : deadline.minusMillis(1);
            }
        };
        var before = new AttemptExpiryService.Cursor(deadline.minusNanos(1_000), fixture.attempt());
        var selected = new AttemptExpiryService.Cursor(deadline, fixture.attempt());
        assertThat(expiryWorker(rewind).runBatch(1, before)).isEqualTo(new AttemptExpiryService.Batch(1, 0, 0, selected));
        assertThat(samples.get()).isGreaterThan(1);
        assertThat(attemptRows("attempt_section_terminal_work", fixture)).isOne();
        assertThat(attemptRows("attempt_submission", fixture)).isZero();
        assertThat(attemptRows("attempt_finalization_intent", fixture)).isZero();

        var worker = expiryWorker(at(deadline));
        assertThat(worker.runBatch(1, before)).isEqualTo(new AttemptExpiryService.Batch(1, 1, 0, selected));
        assertThat(attemptRows("attempt_section_terminal_work", fixture)).isZero();
        assertThat(attemptRows("attempt_submission", fixture)).isOne();
        assertThat(attemptRows("attempt_finalization_intent", fixture)).isOne();
        assertThat(worker.expire(fixture.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.REPLAYED);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void savedTerminalExpiryWaitsForConsistentRetiredTimerEvidence(boolean reopened) {
        var fixture = sectionAttempt(2, false, Duration.ofMinutes(10), null);
        authenticateOwner();
        openThroughLastSection(fixture, progression(at(NOW)));
        var clock = at(NOW.plusSeconds(620));
        var due = due(fixture, 1, 2);
        var transition = progression(clock).applyExpiry(due);
        assertThat(transition.terminalRequestId()).isEqualTo(due.eventId());
        assertThat(attemptRows("attempt_section_terminal_work", fixture)).isOne();
        String damage = reopened ? "is_open=TRUE" : "deadline=TIMESTAMPADD(SECOND,1,deadline)";
        String restore = reopened ? "is_open=FALSE" : "deadline=TIMESTAMPADD(SECOND,-1,deadline)";
        String target = " WHERE attempt_id=UUID_TO_BIN(?) AND event_id=UUID_TO_BIN(?)";
        assertThat(sql.update("UPDATE attempt_section_timing SET " + damage + target,
                fixture.attempt().toString(), due.eventId().toString())).isOne();

        var worker = expiryWorker(clock);
        assertThatThrownBy(() -> expiryWorker(at(due.deadline().minusMillis(1))).expire(fixture.attempt()))
                .isInstanceOfSatisfying(AttemptExpiryService.Failure.class,
                        failure -> assertThat(failure.reason()).isEqualTo(AttemptExpiryService.Failure.Reason.CORRUPT));
        assertThatThrownBy(() -> worker.expire(fixture.attempt())).isInstanceOfSatisfying(AttemptExpiryService.Failure.class,
                failure -> assertThat(failure.reason()).isEqualTo(AttemptExpiryService.Failure.Reason.CORRUPT));
        assertThat(attemptRows("attempt_section_terminal_work", fixture)).isOne();
        assertThat(attemptRows("attempt_submission", fixture)).isZero();
        assertThat(attemptRows("attempt_finalization_intent", fixture)).isZero();
        var recorded = rc().execute(tx -> new JdbcSectionProgressRepository(named).latest(fixture.attempt()).orElseThrow());
        assertThat(recorded.commandId()).isEqualTo(due.eventId());

        assertThat(sql.update("UPDATE attempt_section_timing SET " + restore + target,
                fixture.attempt().toString(), due.eventId().toString())).isOne();
        var applied = worker.expire(fixture.attempt());
        assertThat(applied.outcome()).isEqualTo(AttemptExpiryService.Outcome.EXPIRED);
        assertThat(worker.expire(fixture.attempt()).acknowledgement()).isEqualTo(applied.acknowledgement());
        assertThat(attemptRows("attempt_section_terminal_work", fixture)).isZero();
        assertThat(attemptRows("attempt_finalization_intent", fixture)).isOne();
    }

    @Test
    void exactFinishReplayRejectsAMissingTerminalStep() {
        var fixture = sectionAttempt(2, false, null, null);
        authenticateOwner();
        var clock = at(NOW);
        var sections = progression(clock);
        openThroughLastSection(fixture, sections);
        var command = finish(fixture, true, "checked-replay");
        var commands = submission(clock, sections);
        var finished = commands.submit(command);
        assertThat(commands.submit(command).replayed()).isTrue();
        var repository = new JdbcSectionProgressRepository(named);
        var terminal = rc().execute(tx -> repository.latest(fixture.attempt()).orElseThrow());
        assertThat(sql.update("DELETE FROM attempt_section_step WHERE attempt_id=UUID_TO_BIN(?) AND section_version=?",
                fixture.attempt().toString(), terminal.progress().version())).isOne();
        assertThatThrownBy(() -> commands.submit(command)).isInstanceOfSatisfying(AttemptSubmissionException.class,
                failure -> assertThat(failure.reason()).isEqualTo(AttemptSubmissionException.Reason.CORRUPT));
        assertSectionFailure(SectionCommandException.Reason.CORRUPT, () -> sections.read(fixture.attempt()));
        assertThat(attemptRows("attempt_submission", fixture)).isOne();
        assertThat(attemptRows("attempt_finalization_intent", fixture)).isOne();
        rc().executeWithoutResult(tx -> repository.append(terminal));
        var replay = commands.submit(command);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.submissionId()).isEqualTo(finished.submissionId());
    }

    private static void openThroughLastSection(SectionFixture fixture, SectionProgressService sections) {
        for (int index = 0; index < fixture.layout().sections().size() - 1; index++) {
            sections.submit(fixture.submit(index, 2L * index, true, "prior-close-" + index));
            sections.continueSection(new SectionProgressService.Continuation(fixture.attempt(), 2L * index + 1,
                    navigationKey(fixture, "next-open-" + index)));
        }
    }

    private static AttemptSubmissionService.Command finish(SectionFixture fixture, boolean confirmed, String key) {
        return new AttemptSubmissionService.Command(fixture.attempt(), stateVersion(fixture), confirmed,
                Key.from(key + "-" + fixture.attempt()), fixture.section(1), 2L);
    }

    private static int attemptRows(String table, SectionFixture fixture) {
        return sql.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE attempt_id=UUID_TO_BIN(?)",
                Integer.class, fixture.attempt().toString());
    }

    @Test
    void corruptClockCannotReleaseDeliveryAndUnknownParticipantDoesNotProcessExpiry() {
        var fixture = sectionAttempt(2, false, Duration.ofMinutes(10), null);
        var service = progression(at(NOW.plusSeconds(600)));
        assertSectionFailure(SectionCommandException.Reason.UNAUTHENTICATED,
                () -> service.checkDeliveryTiming(fixture.attempt()));
        assertThat(sectionRows(fixture)).isZero();
        authenticateOwner();
        var command = fixture.submit(0, 0, true, "version-recheck");
        var editor = progression(at(NOW));
        assertThat(sql.update("UPDATE attempt_section_timing SET timing_version=2 WHERE attempt_id=UUID_TO_BIN(?)",
                fixture.attempt().toString())).isOne();
        assertSectionFailure(SectionCommandException.Reason.UNSUPPORTED, () -> editor.submit(command));
        assertSectionFailure(SectionCommandException.Reason.UNSUPPORTED, () -> service.checkDeliveryTiming(fixture.attempt()));
        assertThat(sectionRows(fixture)).isZero();
        assertThat(sectionReceipts(fixture)).isZero();
        assertThat(sql.update("UPDATE attempt_section_timing SET timing_version=1 WHERE attempt_id=UUID_TO_BIN(?)",
                fixture.attempt().toString())).isOne();
        assertThat(editor.submit(command).phase()).isEqualTo(Phase.WAITING);
    }

    @Test
    void failureWritingNextTimerRollsBackTheRealTransitionAndRetainsOriginalDeadline() {
        var fixture = sectionAttempt(2, false, Duration.ofMinutes(10), null);
        authenticateOwner();
        var service = progression(at(NOW.plusSeconds(15)));
        var command = fixture.submit(0, 0, true, "timer-failure");
        var original = due(fixture, 0, 0);
        var reached = new AtomicInteger();
        source.beforeSql = (query, connection) -> {
            if (query.contains("INSERT INTO attempt_section_timing")) {
                assertThat(sectionRows(fixture)).isOne();
                assertThat(new JdbcSectionTimingRepository(named).findOpen(fixture.attempt())).isEmpty();
                reached.incrementAndGet();
                throw new SQLException("Synthetic timeout after retiring the old timer", "08006");
            }
        };
        try {
            assertSectionFailure(SectionCommandException.Reason.UNAVAILABLE, () -> service.submit(command));
        } finally {
            source.beforeSql = null;
        }
        assertThat(reached).hasValue(1);
        assertThat(sectionRows(fixture)).isZero();
        assertThat(sectionReceipts(fixture)).isZero();
        assertThat(service.read(fixture.attempt()).activeSectionId()).isEqualTo(fixture.section(0));
        assertThat(due(fixture, 0, 0)).isEqualTo(original);
        assertThat(service.submit(command).phase()).isEqualTo(Phase.WAITING);
        assertThat(due(fixture, 1, 1).deadline()).isEqualTo(NOW.plusSeconds(615));
    }

    @Test
    void dueWorkerCannotCloseASubmittedSectionWhileItsTimelyCommandHoldsTheAttempt() throws Exception {
        var fixture = sectionAttempt(2, false, Duration.ofMinutes(10), null);
        var deadline = NOW.plusSeconds(600);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var command = fixture.submit(0, 0, true, "race-timer");
        var worker = expiryWorker(at(deadline));
        source.beforeSql = (query, ignored) -> {
            if (query.contains("INSERT INTO attempt_section_step")) {
                entered.countDown();
                await(release);
            }
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var participant = pool.submit(() -> {
                authenticateOwner();
                try { return progression(at(deadline.minusNanos(1_000))).submit(command); }
                finally { SecurityContextHolder.clearContext(); }
            });
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            var due = pool.submit(() -> worker.expire(fixture.attempt()));
            assertThat(due.get(10, TimeUnit.SECONDS).outcome()).isEqualTo(AttemptExpiryService.Outcome.BUSY);
            release.countDown();
            assertThat(participant.get(20, TimeUnit.SECONDS).phase()).isEqualTo(Phase.WAITING);
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
            source.beforeSql = null;
        }
        assertThat(worker.expire(fixture.attempt()).outcome()).isEqualTo(AttemptExpiryService.Outcome.NOT_DUE);
        assertThat(sectionRows(fixture)).isOne();
        assertThat(due(fixture, 1, 1).deadline()).isEqualTo(deadline.plusSeconds(600).minusNanos(1_000));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void timelyItemGateUsesReceiptTimeAfterMysqlWaitAndRechecksClosure(boolean closeWhileWaiting) throws Exception {
        var fixture = sectionAttempt(2, false, Duration.ofMinutes(10), null);
        var deadline = NOW.plusSeconds(600);
        var serverTime = new AtomicReference<>(deadline.minusSeconds(1));
        var clock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
            @Override public Instant instant() { return serverTime.get(); }
        };
        var gate = progression(clock);
        var pool = Executors.newSingleThreadExecutor();
        authenticateOwner();
        try {
            var itemCheck = rc().execute(status -> {
                lifecycle(clock).lock(fixture.attempt());
                var waiting = pool.submit(() -> {
                    authenticateOwner();
                    try {
                        var receivedAt = clock.instant();
                        return catchThrowable(() -> rc().executeWithoutResult(ignored ->
                                gate.requireWritableItem(fixture.attempt(), fixture.item(0), receivedAt)));
                    } finally {
                        SecurityContextHolder.clearContext();
                    }
                });
                awaitAttemptRowWait();
                assertThat(serverTime.get()).isEqualTo(deadline.minusSeconds(1));
                serverTime.set(deadline.plusSeconds(1));
                if (closeWhileWaiting) {
                    var close = progression(at(deadline.minusSeconds(1))).submit(fixture.submit(0, 0, true, "holder-close"));
                    assertThat(close.phase()).isEqualTo(Phase.WAITING);
                }
                return waiting;
            });
            var failure = itemCheck.get(20, TimeUnit.SECONDS);
            if (closeWhileWaiting) {
                assertThat(failure).isInstanceOfSatisfying(SectionCommandException.class,
                        error -> assertThat(error.reason()).isEqualTo(SectionCommandException.Reason.NOT_FOUND));
                assertThat(sectionRows(fixture)).isOne();
            } else {
                assertThat(failure).isNull();
                assertSectionFailure(SectionCommandException.Reason.INACTIVE, () -> rc().executeWithoutResult(
                        ignored -> gate.requireWritableItem(fixture.attempt(), fixture.item(0), deadline)));
                assertThat(sectionRows(fixture)).isZero();
            }
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void queuedItemCommandRequiresSectionToBeOpenAtReceipt(boolean timed) throws Exception {
        var fixture = sectionAttempt(2, false, timed ? Duration.ofMinutes(10) : null, null);
        authenticateOwner();
        var closed = progression(at(NOW)).submit(fixture.submit(0, 0, true, "close-before-item"));
        assertThat(closed.phase()).isEqualTo(Phase.WAITING);

        var openedAt = NOW.plusSeconds(360);
        var gate = progression(at(openedAt));
        var pool = Executors.newSingleThreadExecutor();
        try {
            var itemCheck = rc().execute(status -> {
                lifecycle(at(openedAt)).lock(fixture.attempt());
                var waiting = pool.submit(() -> {
                    authenticateOwner();
                    try {
                        var receivedAt = openedAt.minusNanos(1_000);
                        return catchThrowable(() -> rc().executeWithoutResult(ignored ->
                                gate.requireWritableItem(fixture.attempt(), fixture.item(1), receivedAt)));
                    } finally {
                        SecurityContextHolder.clearContext();
                    }
                });
                awaitAttemptRowWait();
                var opened = gate.continueSection(new SectionProgressService.Continuation(fixture.attempt(), 1,
                        Key.from("open-for-item-" + fixture.attempt())));
                assertThat(opened.phase()).isEqualTo(Phase.ACTIVE);
                return waiting;
            });

            assertThat(itemCheck.get(20, TimeUnit.SECONDS)).isInstanceOfSatisfying(SectionCommandException.class,
                    error -> assertThat(error.reason()).isEqualTo(SectionCommandException.Reason.STALE));
            rc().executeWithoutResult(ignored -> gate.requireWritableItem(fixture.attempt(), fixture.item(1), openedAt));
            assertThat(sectionRows(fixture)).isEqualTo(2);
            assertThat(sectionReceipts(fixture)).isEqualTo(2);
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void awaitAttemptRowWait() {
        var watchdog = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            var waiting = admin.queryForObject("""
                    SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID AND l.ENGINE=w.ENGINE
                    WHERE l.OBJECT_SCHEMA=? AND l.OBJECT_NAME='attempt_lifecycle_state'
                    """, Integer.class, DB);
            if (waiting != null && waiting > 0) return;
            try {
                Thread.sleep(20);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for the item check to reach the attempt lock", failure);
            }
        } while (System.nanoTime() < watchdog);
        throw new AssertionError("MySQL did not report the item check waiting on the attempt row");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void openedSectionRetainsItsClosureAnchorAfterRestart(boolean expireFirstSection) {
        var fixture = sectionAttempt(2, false, Duration.ofMinutes(10), null);
        var closedAt = expireFirstSection ? NOW.plusSeconds(600) : NOW;
        authenticateOwner();
        if (expireFirstSection) {
            assertThat(expiryWorker(at(closedAt)).expire(fixture.attempt()).outcome())
                    .isEqualTo(AttemptExpiryService.Outcome.SECTION_CLOSED);
        } else {
            progression(at(closedAt)).submit(fixture.submit(0, 0, true, "anchor-close"));
        }
        var openedAt = closedAt.plusSeconds(360);
        var opened = progression(at(openedAt)).continueSection(
                new SectionProgressService.Continuation(fixture.attempt(), 1, Key.from("anchor-open-" + fixture.attempt())));
        assertThat(opened.phase()).isEqualTo(Phase.ACTIVE);
        var deadline = closedAt.plusSeconds(600);
        var original = progression(at(openedAt));
        assertThat(original.read(fixture.attempt()).sectionTiming().effectiveDeadline()).isEqualTo(deadline);
        assertThat(original.checkDeliveryTiming(fixture.attempt()).permitted()).isTrue();

        shiftClock(fixture, 4);
        var restarted = progression(at(deadline.plusSeconds(60)));
        var close = fixture.submit(1, 2, true, "anchor-check");
        var receipts = sectionReceipts(fixture);
        assertSectionFailure(SectionCommandException.Reason.CORRUPT, () -> restarted.read(fixture.attempt()));
        assertSectionFailure(SectionCommandException.Reason.CORRUPT, () -> restarted.checkDeliveryTiming(fixture.attempt()));
        assertSectionFailure(SectionCommandException.Reason.CORRUPT, () -> restarted.submit(close));
        assertThat(sectionRows(fixture)).isEqualTo(2);
        assertThat(sectionReceipts(fixture)).isEqualTo(receipts);
        assertThat(acceptedRows(fixture)).isZero();

        shiftClock(fixture, -4);
        assertThat(restarted.read(fixture.attempt()).sectionTiming()).satisfies(view -> {
            assertThat(view.status()).isEqualTo(SectionProgressService.ClockStatus.EXPIRED);
            assertThat(view.effectiveDeadline()).isEqualTo(deadline);
        });
        assertThat(restarted.checkDeliveryTiming(fixture.attempt()).permitted()).isFalse();
        var expired = rc().execute(status -> new JdbcSectionProgressRepository(named).latest(fixture.attempt()).orElseThrow());
        assertThat(expired.transition()).isEqualTo(Transition.EXPIRED);
        assertThat(expired.effectiveAt()).isEqualTo(deadline);
        assertThat(sectionRows(fixture)).isEqualTo(3);
        assertThat(sectionReceipts(fixture)).isEqualTo(receipts);
    }

    private static void shiftClock(SectionFixture fixture, int minutes) {
        assertThat(sql.update("""
                UPDATE attempt_section_timing
                SET eligible_at=TIMESTAMPADD(MINUTE,?,eligible_at), starts_at=TIMESTAMPADD(MINUTE,?,starts_at),
                    deadline=TIMESTAMPADD(MINUTE,?,deadline)
                WHERE attempt_id=UUID_TO_BIN(?) AND section_id=UUID_TO_BIN(?) AND is_open=TRUE
                """, minutes, minutes, minutes, fixture.attempt().toString(), fixture.section(1).toString())).isOne();
    }

    @Test
    void temporarySnapshotReadFailureReturns503AndRetrySucceeds() throws Exception {
        var fixture = sectionAttempt(2, false, null, null);
        var service = progression(Clock.fixed(NOW, ZoneOffset.UTC));
        var mvc = MockMvcBuilders.standaloneSetup(new SectionProgressController(service, true))
                .setControllerAdvice(new SectionProgressErrorHandler()).build();
        var request = post("/api/v2/attempts/{attemptId}/sections/{sectionId}/submit", fixture.attempt(), fixture.section(0))
                .contentType("application/json").header("Idempotency-Key", "snapshot-failure-" + fixture.attempt())
                .content("{\"expectedSectionVersion\":0,\"completionConfirmed\":true}");
        authenticateOwner();
        var reachedSnapshot = new AtomicInteger();
        source.beforeSql = (statement, connection) -> {
            if (statement.contains("SELECT s.* FROM attempt_policy_snapshot s")) {
                reachedSnapshot.incrementAndGet();
                throw new SQLException("Synthetic connection loss during read", "08006");
            }
        };
        try {
            var body = mvc.perform(request).andExpect(status().isServiceUnavailable())
                    .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                    .andExpect(jsonPath("$.code").value("SECTION_UNAVAILABLE"))
                    .andReturn().getResponse().getContentAsString();
            assertThat(body).doesNotContain("08006", "Synthetic connection loss", "attempt_policy_snapshot");
        } finally {
            source.beforeSql = null;
        }
        assertThat(reachedSnapshot.get()).isOne();
        assertThat(sectionRows(fixture)).isZero();
        assertThat(sectionReceipts(fixture)).isZero();
        mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(false));
        assertThat(sectionRows(fixture)).isOne();
        assertThat(sectionReceipts(fixture)).isOne();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void corruptSavedResponseBlocksClosureAndLeavesAllAnswersUnaccepted(boolean expiry) {
        var fixture = sectionAttempt(2, false, expiry ? Duration.ofMinutes(10) : null, null, true);
        var started = Clock.fixed(NOW, ZoneOffset.UTC);
        var editor = progression(started);
        authenticateOwner();
        var items = saveSectionResponses(fixture, editor, started, false);
        var item = items.get(1);
        assertThat(sql.update("""
                UPDATE attempt_answer_draft SET normalized_response='{}'
                WHERE attempt_id=UUID_TO_BIN(?) AND form_item_id=UUID_TO_BIN(?) AND response_intent='EDITABLE'
                """, fixture.attempt().toString(), item.formItemId().toString())).isOne();
        var deadline = NOW.plusSeconds(600);
        var system = progression(Clock.fixed(deadline, ZoneOffset.UTC));
        var submission = fixture.submit(0, 0, true, "corrupt-response");
        java.util.function.Supplier<SectionProgressService.Result> close = expiry
                ? () -> system.applyExpiry(due(fixture, 0, 0)) : () -> editor.submit(submission);
        assertSectionFailure(SectionCommandException.Reason.CORRUPT, close::get);
        var accepted = rc().execute(status -> new JdbcAcceptedResponseRepository(named).references(fixture.attempt()));
        assertThat(accepted).isEmpty();
        assertThat(sectionRows(fixture)).isZero();
        assertThat(sectionReceipts(fixture)).isZero();
        assertThat(editor.read(fixture.attempt()).activeSectionId()).isEqualTo(fixture.section(0));
        var question = fixture.revision().items().stream().filter(source -> source.id().equals(item.sourceItemId()))
                .findFirst().orElseThrow().question();
        var ref = new AnswerDraft.Reference(fixture.attempt(), fixture.layout().formId(), item.formItemId(),
                question.id(), BaselineQuestionContracts.binding(question).response());
        var store = new AnswerDraftStoreImpl(new JdbcAnswerDraftRepository(named), lifecycle(started), questionRegistry(), manager, started, metrics);
        rc().executeWithoutResult(status -> store.saveExplicit(OWNER, ref, 1, firstOption(question), AnswerDraft.Intent.EDITABLE));

        source.selects.clear();
        var result = close.get();
        assertThat(result.replayed()).isFalse();
        assertThat(result.phase()).isEqualTo(Phase.WAITING);
        assertThat(source.selects.stream().filter(query -> query.contains("JOIN question_revision_contract_bindings b ON b.question_revision_id=q.id")))
                .hasSize(1);
        assertThat(source.selects.stream().filter(query -> query.contains("SELECT DISTINCT d.question_revision_id"))).hasSize(1);
        var finalized = rc().execute(status -> new JdbcAcceptedResponseRepository(named).references(fixture.attempt()));
        assertThat(finalized).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void contractMeterFailureDoesNotBlockFinalization(boolean expiry) {
        var fixture = sectionAttempt(2, false, expiry ? Duration.ofMinutes(10) : null, null, true);
        var started = Clock.fixed(NOW, ZoneOffset.UTC);
        var editor = progression(started);
        authenticateOwner();
        saveSectionResponses(fixture, editor, started, false);
        var name = "question.contract.resolutions";
        metrics.remove(metrics.get(name).tag("outcome", "supported").counter());
        var incompatible = Gauge.builder(name, () -> 1).tag("outcome", "supported").register(metrics);
        try {
            assertThatThrownBy(() -> metrics.counter(name, "outcome", "supported")).isInstanceOf(IllegalArgumentException.class);
            var deadline = NOW.plusSeconds(600);
            var worker = progression(Clock.fixed(deadline, ZoneOffset.UTC));
            var submission = fixture.submit(0, 0, true, "metric-failure");
            java.util.function.Supplier<SectionProgressService.Result> close = expiry
                    ? () -> worker.applyExpiry(due(fixture, 0, 0)) : () -> editor.submit(submission);

            var result = close.get();
            var replay = close.get();
            assertThat(result.phase()).isEqualTo(Phase.WAITING);
            assertThat(result.replayed()).isFalse();
            assertThat(replay.replayed()).isTrue();
            assertThat(replay.commandId()).isEqualTo(result.commandId());
            assertThat(acceptedRows(fixture)).isEqualTo(2);
            assertThat(sectionRows(fixture)).isOne();
            assertThat(sectionReceipts(fixture)).isEqualTo(expiry ? 0 : 1);
        } finally {
            metrics.remove(incompatible);
        }
    }

    @Test
    void damagedQuestionRevisionReturns500AndLeavesTheSectionOpen() throws Exception {
        var fixture = sectionAttempt(2, false, null, null, true);
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var editor = progression(clock);
        authenticateOwner();
        var items = saveSectionResponses(fixture, editor, clock, false);
        var question = fixture.revision().items().stream().filter(source -> source.id().equals(items.get(1).sourceItemId()))
                .findFirst().orElseThrow().question();
        assertThat(sql.update("UPDATE question_revisions SET question_text='' WHERE id=UUID_TO_BIN(?)",
                question.id().toString())).isOne();

        var mvc = MockMvcBuilders.standaloneSetup(new SectionProgressController(editor, true))
                .setControllerAdvice(new SectionProgressErrorHandler()).build();
        var request = post("/api/v2/attempts/{attemptId}/sections/{sectionId}/submit", fixture.attempt(), fixture.section(0))
                .contentType("application/json").header("Idempotency-Key", "damaged-question-" + fixture.attempt())
                .content("{\"expectedSectionVersion\":0,\"completionConfirmed\":true}");
        var body = mvc.perform(request).andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.code").value("SECTION_CORRUPT"))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain(question.id().toString(), "INVALID_CONTENT", "question_text");
        assertThat(acceptedRows(fixture)).isZero();
        assertThat(sectionRows(fixture)).isZero();
        assertThat(sectionReceipts(fixture)).isZero();
        assertThat(editor.read(fixture.attempt()).activeSectionId()).isEqualTo(fixture.section(0));

        assertThat(sql.update("UPDATE question_revisions SET question_text=? WHERE id=UUID_TO_BIN(?)",
                question.questionText(), question.id().toString())).isOne();
        mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.replayed").value(false));
        assertThat(acceptedRows(fixture)).isEqualTo(2);
        assertThat(sectionRows(fixture)).isOne();
        assertThat(sectionReceipts(fixture)).isOne();
    }

    @Test
    void lostCommitAcknowledgementReplaysTheOriginalSectionReceipt() {
        var fixture = sectionAttempt(2, false, null, null, true);
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var editor = progression(clock);
        authenticateOwner();
        saveSectionResponses(fixture, editor, clock, false);
        var command = fixture.submit(0, 0, true, "lost-commit");
        var committed = new AtomicInteger();
        source.afterCommit = connection -> {
            committed.incrementAndGet();
            throw new SQLException("Synthetic response loss after commit", "08006");
        };
        try {
            assertSectionFailure(SectionCommandException.Reason.UNKNOWN_OUTCOME, () -> editor.submit(command));
        } finally {
            source.afterCommit = null;
        }
        assertThat(committed.get()).isOne();
        var saved = sql.queryForObject("SELECT BIN_TO_UUID(command_id) FROM attempt_section_step WHERE attempt_id=UUID_TO_BIN(?)",
                String.class, fixture.attempt().toString());
        var replay = progression(clock).submit(command);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.commandId().toString()).isEqualTo(saved);
        assertThat(replay.sectionVersion()).isOne();
        assertThat(acceptedRows(fixture)).isEqualTo(2);
        assertThat(sectionRows(fixture)).isOne();
        assertThat(sectionReceipts(fixture)).isOne();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void readsMultipleSectionsWithFixedSqlRoundTrips(boolean timed) {
        var duration = timed ? Duration.ofMinutes(10) : null;
        var small = sectionAttempt(2, false, duration, null);
        var large = sectionAttempt(5, false, duration, null);
        var service = progression(Clock.fixed(NOW, ZoneOffset.UTC));
        authenticateOwner();
        source.reset();
        assertThat(service.read(small.attempt()).activeSectionId()).isEqualTo(small.section(0));
        int selects = source.selects.size();
        source.reset();
        assertThat(service.read(large.attempt()).activeSectionId()).isEqualTo(large.section(0));
        assertThat(selects).isPositive();
        assertThat(source.selects).hasSize(selects);
        for (var fixture : List.of(small, large)) {
            service.submit(fixture.submit(0, 0, true, "bounded-clock-close"));
            service.continueSection(new SectionProgressService.Continuation(fixture.attempt(), 1,
                    Key.from("bounded-clock-open-" + fixture.attempt())));
            source.reset();
            assertThat(service.read(fixture.attempt()).activeSectionId()).isEqualTo(fixture.section(1));
            assertThat(source.selects).hasSize(selects + (timed ? 1 : 0));
            assertThat(source.selects.stream().filter(query -> query.contains("AND section_version=")).count())
                    .isEqualTo(timed ? 1 : 0);
        }
        System.out.printf("SECTION_PROGRESS_READ timed=%b sections=2,5 selects=%d initial, %d after opening%n",
                timed, selects, selects + (timed ? 1 : 0));
    }

    @Test
    void finalizesOnlyOrdinaryResponsesAndKeepsTheOriginalClockHandoff() {
        var fixture = sectionAttempt(2, false, Duration.ofMinutes(10), Duration.ofMinutes(5), true);
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var service = progression(clock);
        authenticateOwner();

        var inSection = saveSectionResponses(fixture, service, clock, true);
        var submission = fixture.submit(0, 0, true, "clock");
        rc().executeWithoutResult(transaction -> {
            service.submit(submission);
            assertThat(new JdbcAcceptedResponseRepository(named).references(fixture.attempt())).hasSize(1);
            assertThat(sectionRows(fixture)).isEqualTo(1);
            transaction.setRollbackOnly();
        });
        var afterRollback = rc().execute(status -> new JdbcAcceptedResponseRepository(named).references(fixture.attempt()));
        assertThat(afterRollback).isEmpty();
        assertThat(sectionRows(fixture)).isZero();
        var outcome = service.submit(submission);
        assertThat(outcome.replayed()).isFalse();
        assertThat(outcome.clockHandoff()).satisfies(handoff -> {
            assertThat(handoff.activation()).isEqualTo(SectionExecutionPolicy.ClockActivation.BOUNDED_BREAK);
            assertThat(handoff.previousEffectiveClosure()).isEqualTo(NOW);
            assertThat(handoff.maximumBreak()).isEqualTo(Duration.ofMinutes(5));
        });
        var persisted = rc().execute(status -> new JdbcAcceptedResponseRepository(named).references(fixture.attempt()));
        assertThat(persisted).extracting(uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository.Reference::formItemId)
                .containsExactly(inSection.get(0).formItemId());
        assertThat(progression(Clock.fixed(NOW.plusSeconds(900), ZoneOffset.UTC)).submit(submission).clockHandoff())
                .isEqualTo(outcome.clockHandoff());
    }

    private List<StructuredFormLayout.Membership> saveSectionResponses(SectionFixture fixture, SectionProgressService service,
                                                                      Clock clock, boolean pendingSecond) {
        return saveSectionResponses(fixture, service, clock, pendingSecond, 0);
    }

    private List<StructuredFormLayout.Membership> saveSectionResponses(SectionFixture fixture, SectionProgressService service,
                                                                      Clock clock, boolean pendingSecond, int sectionIndex) {
        var receivedAt = clock.instant();
        var lifecycle = lifecycle(clock);
        var store = new AnswerDraftStoreImpl(new JdbcAnswerDraftRepository(named), lifecycle, questionRegistry(), manager, clock, metrics);
        var items = fixture.layout().members().stream().filter(item -> item.sectionId().equals(fixture.section(sectionIndex))).toList();
        rc().executeWithoutResult(status -> {
            var state = lifecycle.lock(fixture.attempt());
            var response = (AttemptLifecycle.Advance) AttemptLifecycle.evaluate(state.state(),
                    AttemptLifecycle.Event.RESPONSE_RECORDED, AttemptLifecycle.Context.fresh());
            lifecycle.save(fixture.attempt(), state.rowVersion(), response.state());
            for (int index = 0; index < items.size(); index++) {
                var item = items.get(index);
                service.requireWritableItem(fixture.attempt(), item.formItemId(), receivedAt);
                var question = fixture.revision().items().stream().filter(source -> source.id().equals(item.sourceItemId()))
                        .findFirst().orElseThrow().question();
                var ref = new AnswerDraft.Reference(fixture.attempt(), fixture.layout().formId(), item.formItemId(),
                        question.id(), BaselineQuestionContracts.binding(question).response());
                store.saveExplicit(OWNER, ref, 0, firstOption(question),
                        index == 1 && pendingSecond ? AnswerDraft.Intent.PENDING_CONFIRMATION : AnswerDraft.Intent.EDITABLE);
            }
        });
        return items;
    }

    private static String firstOption(uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision question) {
        return new ObjectMapper().createObjectNode().put("selectedOptionId", question.options().get(0).sourceKey()).toString();
    }

    private SectionFixture sectionAttempt(int count, boolean requireAll, Duration duration, Duration maxBreak) {
        return sectionAttempt(count, requireAll, duration, maxBreak, false);
    }

    private SectionFixture sectionAttempt(int count, boolean requireAll, Duration duration, Duration maxBreak, boolean editable) {
        return sectionAttempt(count, requireAll, duration, maxBreak, editable, CLOSE_SECTION);
    }

    private SectionFixture sectionAttempt(int count, boolean requireAll, Duration duration, Duration maxBreak, boolean editable,
                                          SectionPolicyResolution.TimeoutScope timeoutScope) {
        return sectionAttempt(count, requireAll, duration, maxBreak, editable, timeoutScope, null);
    }

    private SectionFixture sectionAttempt(int count, boolean requireAll, Duration duration, Duration maxBreak, boolean editable,
                                          SectionPolicyResolution.TimeoutScope timeoutScope, Duration overallDuration) {
        return sectionAttempt(count, requireAll, duration, maxBreak, editable, timeoutScope, overallDuration, null, null);
    }

    private SectionFixture sectionAttempt(int count, boolean requireAll, Duration duration, Duration maxBreak, boolean editable,
            SectionPolicyResolution.TimeoutScope timeoutScope, Duration overallDuration, NavigationPolicy navigation,
            DeliveryMode delivery) {
        return sectionAttempt(count, requireAll, duration, maxBreak, editable, timeoutScope, overallDuration,
                navigation, delivery, revision -> List.of());
    }

    private SectionFixture sectionAttempt(int count, boolean requireAll, Duration duration, Duration maxBreak, boolean editable,
            SectionPolicyResolution.TimeoutScope timeoutScope, Duration overallDuration, NavigationPolicy navigation,
            DeliveryMode delivery, Function<QuizRevision, List<SectionPolicyResolution.SectionOverride>> sectionOverrides) {
        return sectionAttempt(save(revision(count, false)), requireAll, duration, maxBreak, editable, timeoutScope,
                overallDuration, navigation, delivery, sectionOverrides);
    }

    private SectionFixture sectionAttempt(QuizRevision revision, boolean requireAll, Duration duration, Duration maxBreak, boolean editable,
            SectionPolicyResolution.TimeoutScope timeoutScope, Duration overallDuration, NavigationPolicy navigation,
            DeliveryMode delivery, Function<QuizRevision, List<SectionPolicyResolution.SectionOverride>> sectionOverrides) {
        var editing = new EditableResponsesChoice(false, AnswerChangeMode.EDIT_UNTIL_SECTION_SUBMISSION);
        var overall = overallDuration == null ? null : new TimingPolicy(TimingMode.TOTAL_ATTEMPT, overallDuration, null);
        var grants = new AllowedChoices(Set.of(), Set.of(), Set.of(true),
                navigation == null ? Set.of() : Set.of(navigation), delivery == null ? Set.of() : Set.of(delivery), Set.of(), Set.of(),
                overall == null ? Set.of() : Set.of(overall), Set.of(editing));
        var choices = new ArrayList<Choice>();
        if (editable) choices.addAll(List.of(new DraftsChoice(true), editing));
        if (overall != null) choices.add(new TimingChoice(overall));
        if (navigation != null) choices.add(new NavigationChoice(navigation));
        if (delivery != null) choices.add(new DeliveryChoice(delivery));
        var override = new SourceOverrides(OverrideSource.AUTHOR, 1, grants, choices);
        var base = resolver.resolveSectionBase(revision, BuiltInPracticePreset.REFERENCE, choices.isEmpty() ? List.of() : List.of(override));
        var overrides = new ArrayList<>(sectionOverrides.apply(revision));
        if (requireAll) {
            revision.sections().forEach(section ->
                    overrides.add(new SectionPolicyResolution.SectionOverride(section.id(), null, null, true)));
        }
        boolean timersAllowed = duration != null || overrides.stream().anyMatch(section -> section.duration() != null);
        var global = new SectionPolicyResolution.GlobalPolicy(base, timersAllowed, duration, maxBreak, timeoutScope);
        var publisher = new SectionExecutionPolicyServiceImpl(proxy(new JdbcQuizPublicationRepository(named)), revisions,
                proxy(new JdbcSectionExecutionPolicyRepository(named)), resolver, Clock.fixed(NOW, ZoneOffset.UTC), metrics, manager);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(OWNER.toString(), null, List.of()));
        var policy = publisher.publish(new SectionExecutionPolicyService.Command(QUIZ, revision.id(), UUID.randomUUID(),
                new SectionExecutionPolicyService.Settings(SectionExecutionPolicy.VERSION, global,
                        SectionExecutionPolicy.CompletionMode.SUBMIT_SECTION, overrides)));
        SecurityContextHolder.clearContext();

        var cmd = command(revision, policy.id(), revision.sections().stream().flatMap(section -> section.itemIds().stream()).toList());
        var layout = materializer.materialize(OWNER, cmd).layout();
        UUID attempt = UUID.randomUUID();
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        authenticateOwner();
        try {
            rc().executeWithoutResult(ignored -> {
                new AttemptSubjectServiceImpl(new JdbcAttemptSubjectRepository(named), manager, metrics)
                        .bindOrReplay(OWNER, AttemptSubject.authenticated(attempt, OWNER));
                var lifecycle = lifecycle(clock);
                var initial = lifecycle.initialize(attempt);
                var transition = (AttemptLifecycle.Advance) AttemptLifecycle.evaluate(
                        initial.state(), AttemptLifecycle.Event.START, AttemptLifecycle.Context.fresh());
                var started = lifecycle.save(attempt, initial.rowVersion(), transition.state());
                var author = new PolicyResolution.ValueSource(PolicyResolution.Source.AUTHOR, 1);
                var provenance = new HashMap<String, PolicyResolution.ValueSource>();
                if (editable) provenance.putAll(Map.of("answerChange.mode", author, "submission.requireAllAnswers", author,
                        "submission.draftsEnabled", author));
                if (overall != null) provenance.putAll(Map.of("timing.mode", author, "timing.durationSeconds", author,
                        "timing.durationNanos", author));
                if (navigation != null) provenance.putAll(Map.of("navigation.mode", author,
                        "navigation.rules.version", author, "navigation.rules.allowSkipAndReturn", author,
                        "navigation.rules.allowAcceptedRevisit", author));
                if (delivery != null) provenance.put("delivery.mode", author);
                var snapshot = snapshots().createOrReplaySection(OWNER, new PolicySnapshot(UUID.randomUUID(),
                        new CanonicalPolicyFormat().encodeSection(BuiltInPracticePreset.REFERENCE, base, provenance)));
                new AttemptTimingServiceImpl(new JdbcAttemptTimingRepository(named), metrics).capture(snapshot, started);
                var scope = new ExecutionTrace.Scope(attempt, snapshot.id(), layout.formId());
                var trace = new ExecutionTraceServiceImpl(new JdbcExecutionTraceRepository(named), manager, clock, metrics);
                var command = UUID.randomUUID();
                trace.append(scope, new ExecutionTrace.Event(1, UUID.randomUUID(), ExecutionTrace.Type.FORM_CREATED,
                        ExecutionTrace.Actor.SYSTEM, new ExecutionTrace.Data(command, null, null, null, ExecutionTrace.ReasonCode.MATERIALIZED)));
                trace.append(scope, new ExecutionTrace.Event(1, UUID.randomUUID(), ExecutionTrace.Type.ATTEMPT_STARTED,
                        ExecutionTrace.Actor.PARTICIPANT, new ExecutionTrace.Data(command, null, initial.state(), started.state(), ExecutionTrace.ReasonCode.ACCEPTED)));
                progression(clock).initializeTiming(attempt);
            });
        } finally {
            SecurityContextHolder.clearContext();
        }
        return new SectionFixture(attempt, layout, revision);
    }

    private AttemptExpiryService expiryWorker(Clock clock) {
        return new AttemptExpiryServiceImpl(new JdbcAttemptExpiryRepository(named), proxy(new JdbcAttemptAccessRepository(named)),
                lifecycle(clock), captured -> { throw new AssertionError("Expected a structured attempt"); },
                mock(SubmissionResponseFinalizer.class), mock(AttemptTerminalSubmission.class), progression(clock), clock,
                metrics, manager);
    }

    private static Clock at(Instant time) { return Clock.fixed(time, ZoneOffset.UTC); }

    private static SectionProgressService.Due due(SectionFixture fixture, int index, long version) {
        return sql.queryForObject("""
                SELECT BIN_TO_UUID(event_id) AS event_id, deadline FROM attempt_section_timing
                WHERE attempt_id=UUID_TO_BIN(?) AND section_id=UUID_TO_BIN(?)
                """, (row, number) -> new SectionProgressService.Due(fixture.attempt(), fixture.section(index), version,
                UUID.fromString(row.getString("event_id")), row.getObject("deadline", java.time.LocalDateTime.class)
                .toInstant(ZoneOffset.UTC)), fixture.attempt().toString(), fixture.section(index).toString());
    }

    private static AuthenticatedSubjectResolverImpl identity(SimpleMeterRegistry metrics) {
        var users = new AuthenticatedUserLookup() {
            @Override public Optional<UUID> findActiveUserId(String username) { return lockActiveUserId(username); }
            @Override public Optional<UUID> lockActiveUserId(String username) {
                return named.query("""
                        SELECT BIN_TO_UUID(user_id) FROM users WHERE username=:username
                        AND is_active=TRUE AND is_deleted=FALSE FOR SHARE
                        """, Map.of("username", username), (row, index) -> UUID.fromString(row.getString(1))).stream().findFirst();
            }
        };
        return new AuthenticatedSubjectResolverImpl(users, metrics);
    }

    private AttemptAccessServiceImpl participantAccess(AuthenticatedSubjectResolverImpl identity, AttemptAccessRepository accessRepo) {
        QuizPracticeSourceService quizzes = proxy(new QuizPracticeSourceServiceImpl(new JdbcQuizPracticeSourceRepository(named), revisions));
        return new AttemptAccessServiceImpl(identity, accessRepo, quizzes, manager, metrics, List.of());
    }

    private SectionProgressService progression(Clock clock) {
        return progression(clock, terminal(clock));
    }

    private AttemptTerminalSubmission terminal(Clock clock) {
        SubmissionResponseFinalizer finalizer = proxy(new AcceptedSubmissionResponseFinalizer(
                new JdbcAcceptedResponseRepository(named), new JdbcAnswerDraftRepository(named), clock));
        return proxy(new AttemptTerminalSubmissionImpl(lifecycle(clock), finalizer,
                new ExecutionTraceServiceImpl(new JdbcExecutionTraceRepository(named), manager, clock, metrics),
                proxy(new JdbcAttemptSubmissionRepository(named))));
    }

    private AttemptSubmissionService submission(Clock clock, SectionProgressService sections) {
        var identity = identity(metrics);
        var access = participantAccess(identity, proxy(new JdbcAttemptAccessRepository(named)));
        var answers = new JdbcAcceptedResponseRepository(named);
        return new AttemptSubmissionServiceImpl(identity, access, answers, lifecycle(clock),
                mock(AttemptReadFactsService.class), mock(SubmissionResponseFinalizer.class), terminal(clock), Optional.of(sections),
                new CommandReceiptServiceImpl(new JdbcCommandReceiptRepository(named), manager, clock, metrics),
                proxy(new JdbcAttemptSubmissionRepository(named)), metrics, clock, manager);
    }

    private SectionProgressService progression(Clock clock, AttemptTerminalSubmission terminal) {
        var identity = identity(metrics);
        AttemptAccessRepository accessRepo = proxy(new JdbcAttemptAccessRepository(named));
        var access = participantAccess(identity, accessRepo);
        var answers = new JdbcAcceptedResponseRepository(named);
        var drafts = new JdbcAnswerDraftRepository(named);
        return new SectionProgressServiceImpl(identity, access, accessRepo, new JdbcAttemptExpiryRepository(named), lifecycle(clock),
                proxy(new JdbcStructuredFormRepository(named)), proxy(new JdbcSectionExecutionPolicyRepository(named)), snapshots(),
                proxy(new AttemptTimingServiceImpl(new JdbcAttemptTimingRepository(named), metrics)),
                proxy(new JdbcSectionTimingRepository(named)), answers, drafts, questionRegistry(),
                proxy(new AcceptedSubmissionResponseFinalizer(answers, drafts, clock)), terminal,
                proxy(new JdbcSectionProgressRepository(named)),
                new CommandReceiptServiceImpl(new JdbcCommandReceiptRepository(named), manager, clock, metrics), manager, clock, metrics);
    }

    private PolicySnapshotServiceImpl snapshots() {
        return new PolicySnapshotServiceImpl(new JdbcPolicySnapshotRepository(named), manager, metrics);
    }

    private AttemptLifecycleServiceImpl lifecycle(Clock clock) {
        return new AttemptLifecycleServiceImpl(new JdbcLifecycleStateRepository(named), manager, clock, metrics);
    }

    private static org.springframework.transaction.support.TransactionTemplate rc() {
        return AttemptTransactions.readCommitted(manager);
    }

    private static void authenticateOwner() {
        authenticate(OWNER);
    }

    private static void authenticate(UUID actor) {
        var principal = org.springframework.security.core.userdetails.User.withUsername(actor.toString())
                .password("unused").authorities("ROLE_USER").build();
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }

    private static int sectionRows(SectionFixture fixture) {
        return sql.queryForObject("SELECT COUNT(*) FROM attempt_section_step WHERE attempt_id=UUID_TO_BIN(?)",
                Integer.class, fixture.attempt().toString());
    }

    private static int sectionReceipts(SectionFixture fixture) {
        return sql.queryForObject("SELECT COUNT(*) FROM attempt_command_receipt WHERE context_id=UUID_TO_BIN(?)",
                Integer.class, fixture.attempt().toString());
    }

    private static int acceptedRows(SectionFixture fixture) {
        return sql.queryForObject("SELECT COUNT(*) FROM attempt_accepted_response WHERE attempt_id=UUID_TO_BIN(?)",
                Integer.class, fixture.attempt().toString());
    }

    private static void assertSectionFailure(SectionCommandException.Reason reason, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(SectionCommandException.class,
                failure -> assertThat(failure.reason()).isEqualTo(reason)).hasNoCause();
    }

    private record SectionFixture(UUID attempt, StructuredFormLayout layout, QuizRevision revision) {
        UUID section(int index) { return layout.sections().get(index).sourceId(); }
        UUID item(int index) { return item(index, 0); }
        UUID item(int index, int position) { return layout.members().stream()
                .filter(item -> item.sectionId().equals(section(index))).skip(position).findFirst().orElseThrow().formItemId(); }
        SectionProgressService.Submission submit(int section, long version, boolean confirmed, String key) {
            return new SectionProgressService.Submission(attempt, section(section), version, confirmed, Key.from(key + "-" + attempt));
        }
    }

    @Test
    void capturesExactOrderAndPolicyAndRetainsFlatCompatibility() throws Exception {
        var revision = save(revision(4, true));
        UUID policy = publish(revision, SectionExecutionPolicy.CompletionMode.SUBMIT_SECTION);
        var firstSection = revision.sections().get(0);
        var atomic = revision.caseBlocks().get(0);
        var nonAtomic = revision.caseBlocks().get(1);
        var sectionOrder = List.of(firstSection.itemIds().get(1), atomic.itemIds().get(1), atomic.itemIds().get(0),
                nonAtomic.itemIds().get(0));
        var excluded = revision.items().stream().map(QuizRevision.Item::id)
                .filter(itemId -> !sectionOrder.contains(itemId)).toList();
        var selection = command(revision, policy, sectionOrder);
        var command = new Command(selection.form(), policy, selection.candidates(), selection.selection(),
                new Constraints(selection.selection().source(), List.of(), excluded));
        var expected = materializer.materialize(OWNER, command);
        assertThat(expected.layout().sections()).extracting(StructuredFormLayout.Section::sourceId)
                .containsExactly(firstSection.id(), atomic.sectionId(), nonAtomic.sectionId());
        assertThat(expected.layout().cases()).extracting(StructuredFormLayout.CaseBlock::sourceId)
                .containsExactly(atomic.id(), nonAtomic.id());
        assertThat(expected.layout().members()).extracting(StructuredFormLayout.Membership::sourceItemId)
                .containsExactlyElementsOf(sectionOrder);
        assertThat(expected.layout().members()).extracting(StructuredFormLayout.Membership::casePosition)
                .containsExactly(null, 1, 0, 0);
        assertThat(expected.content().items()).extracting(item -> item.id())
                .containsExactlyElementsOf(command.form().items().stream().map(FixedForm.Item::id).toList());
        var json = new ObjectMapper().writeValueAsString(expected);
        assertThat(json).doesNotContain("Author-only instructions", "Author-only section", "protected-hint",
                "protected-explanation", "privateProvenance", "correct", atomic.stimulusRevisionId().toString(),
                firstSection.itemIds().get(0).toString(), revision.sections().get(3).id().toString());

        UUID differentPolicy = publish(revision, SectionExecutionPolicy.CompletionMode.GROUPING_ONLY);
        assertThat(differentPolicy).isNotEqualTo(policy);
        var restarted = service(questionContracts());
        assertThat(restarted.find(OWNER, command.form().id())).contains(expected.layout());
        assertThat(restarted.materialize(OWNER, command)).isEqualTo(expected);
        assertThatThrownBy(() -> restarted.materialize(OWNER,
                new Command(command.form(), differentPolicy, command.candidates(), command.selection(), command.constraints())))
                .isInstanceOfSatisfying(FixedFormException.class,
                        error -> assertThat(error.reason()).isEqualTo(FixedFormException.Reason.FORM_CONFLICT));
        assertThat(restarted.find(UUID.randomUUID(), command.form().id())).isEmpty();
        assertThat(restarted.find(OWNER, existingFlat.id())).isEmpty();
        var fixedForms = new FixedFormServiceImpl(proxy(new JdbcFixedFormRepository(named)), manager, metrics);
        assertThat(fixedForms.findByIds(OWNER, List.of(existingFlat.id()))).containsExactly(existingFlat);
        var flatRevision = revisions.findById(OWNER, existingFlat.quizRevisionId()).orElseThrow();
        contracts.bind(OWNER, flatRevision.id(), bindings(flatRevision));
        var flatCommand = MaterializationFixtures.command("flat-after-v147", flatRevision, MaterializationFixtures.AUTHORED);
        var flatService = new FixedFormMaterializerImpl(revisions, contracts, orderService(contracts), manager, metrics,
                proxy(new JdbcFixedFormRepository(named)));
        assertThat(flatService.materialize(OWNER, flatCommand).items()).hasSize(2);
        assertThat(restarted.find(OWNER, flatCommand.form().id())).isEmpty();
        assertThatThrownBy(() -> sql.update("DELETE FROM attempt_form_structure WHERE form_id=UUID_TO_BIN(?)",
                command.form().id().toString())).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> sql.update("""
                INSERT INTO attempt_form_section (form_id,revision_id,section_id,ordinal_slot)
                VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),3)
                """, command.form().id().toString(), revision.id().toString(), revision.sections().get(3).id().toString()))
                .isInstanceOf(DataAccessException.class);
        assertThat(restarted.find(OWNER, command.form().id())).contains(expected.layout());
    }

    @Test
    void selectedCaseConstraintsAndRevisionBindingRejectBeforeAnyFormInsert() {
        var revision = save(revision(2, true));
        UUID policy = publish(revision, QuestionSelection.Configuration.randomCount(3));
        var atomic = revision.caseBlocks().get(0);
        var ordinary = revision.sections().get(0).itemIds();
        var first = ordinary.get(0);
        var selected = List.of(first, atomic.itemIds().get(1), atomic.itemIds().get(0));
        var valid = command(revision, policy, selected);
        var binding = valid.selection().source();
        var split = command(revision, policy, List.of(first, ordinary.get(1), atomic.itemIds().get(1)));
        var wrongOrder = command(revision, policy, List.of(selected.get(2), selected.get(1), selected.get(0)));
        var duplicate = new Command(valid.form(), policy, valid.candidates(),
                new SelectedItems(binding, List.of(first, first)), valid.constraints());
        var belowQuota = new Command(valid.form(), policy, valid.candidates(), valid.selection(),
                new Constraints(binding, List.of(new SectionQuota(revision.sections().get(0).id(), 2, 2)), List.of()));
        var excluded = new Command(valid.form(), policy, valid.candidates(), valid.selection(),
                new Constraints(binding, List.of(), List.of(first)));
        var other = save(revision(2, true));
        var wrongPolicy = new Command(valid.form(), publish(other, SectionExecutionPolicy.CompletionMode.SUBMIT_SECTION),
                valid.candidates(), valid.selection(), valid.constraints());
        var wrongSource = new Command(valid.form(), policy,
                new CandidatePool(RevisionBinding.from(other), valid.candidates().items()), valid.selection(),
                valid.constraints());
        source.beforeSql = (statement, connection) ->
                assertThat(statement.stripLeading()).doesNotStartWith("INSERT INTO attempt_form");
        for (var rejected : List.of(split, wrongOrder, duplicate, belowQuota, excluded, wrongPolicy, wrongSource)) {
            assertThatThrownBy(() -> materializer.materialize(OWNER, rejected))
                    .isInstanceOfSatisfying(FormMaterializationException.class,
                            error -> assertThat(error.reason()).isEqualTo(INPUT_MISMATCH));
            assertCounts(rejected.form().id(), 0, 0, 0, 0, 0, 0, 0);
        }
        assertThatThrownBy(() -> materializer.materialize(UUID.randomUUID(), valid))
                .isInstanceOfSatisfying(FormMaterializationException.class,
                        error -> assertThat(error.reason()).isEqualTo(FormMaterializationException.Reason.REVISION_UNAVAILABLE));
        assertCounts(valid.form().id(), 0, 0, 0, 0, 0, 0, 0);
        source.reset();
        assertThat(materializer.materialize(OWNER, valid).content().items()).hasSize(3);
    }

    @Test
    void manualSelectionMustMatchThePublishedAuthorsExactSet() {
        var revision = save(revision(2, false));
        UUID authored = revision.items().get(0).id();
        UUID other = revision.items().get(1).id();
        UUID policy = publish(revision, QuestionSelection.Configuration.manualSet(List.of(authored)));

        for (var items : List.of(List.of(other), List.of(authored, other), List.<UUID>of())) {
            assertSelectionRejectedBeforeWrite(command(revision, policy, items));
        }

        var exact = command(revision, policy, List.of(authored));
        var saved = materializer.materialize(OWNER, exact);
        assertThat(saved.layout().policyId()).isEqualTo(policy);
        assertThat(saved.layout().members()).extracting(StructuredFormLayout.Membership::sourceItemId)
                .containsExactly(authored);
        var restarted = service(questionContracts());
        assertThat(restarted.find(OWNER, exact.form().id())).contains(saved.layout());
        assertThat(restarted.materialize(OWNER, exact)).isEqualTo(saved);
    }

    @ParameterizedTest
    @MethodSource("publishedSelectionSizes")
    void publishedStrategyRequiresItsSelectionSize(QuestionSelection.Configuration configuration,
                                                    int expectedCount, List<Integer> invalidCounts) {
        var revision = save(revision(2, false));
        UUID policy = publish(revision, configuration);
        var candidates = revision.items().stream().map(QuizRevision.Item::id).toList();
        for (int invalidCount : invalidCounts) {
            assertSelectionRejectedBeforeWrite(command(revision, policy, candidates.subList(0, invalidCount)));
        }

        var expected = candidates.subList(0, expectedCount);
        var command = command(revision, policy, expected);
        var saved = materializer.materialize(OWNER, command);
        var restarted = service(questionContracts());
        assertThat(restarted.find(OWNER, command.form().id())).contains(saved.layout());
        assertThat(saved.layout().policyId()).isEqualTo(policy);
        assertThat(saved.layout().members()).extracting(StructuredFormLayout.Membership::sourceItemId)
                .containsExactlyElementsOf(expected);
        assertThat(restarted.materialize(OWNER, command)).isEqualTo(saved);
    }

    private static Stream<Arguments> publishedSelectionSizes() {
        return Stream.of(
                Arguments.of(QuestionSelection.Configuration.all(), 4, List.of(1)),
                Arguments.of(QuestionSelection.Configuration.randomCount(2), 2, List.of(1, 3)),
                Arguments.of(QuestionSelection.Configuration.randomPercentage(5_000), 2, List.of(1, 3)));
    }

    @Test
    void countsEligibleCandidatesAfterExclusionsAndRoundsPercentageUp() {
        var revision = save(revision(3, false));
        var items = revision.items().stream().map(QuizRevision.Item::id).toList();
        var binding = RevisionBinding.from(revision);
        var candidates = new CandidatePool(binding, revision.items().subList(0, 5).stream()
                .map(item -> new QuestionSelection.Item(item.id(), item.authoredPosition())).toList());
        // The last excluded item is outside the candidate pool. The effective pool has three items.
        var constraints = new Constraints(binding, List.of(), List.of(items.get(0), items.get(1), items.get(5)));
        var eligible = items.subList(2, 5);
        UUID percentage = publish(revision, QuestionSelection.Configuration.randomPercentage(5_000));
        for (int invalidCount : List.of(1, 3)) {
            assertSelectionRejectedBeforeWrite(command(revision, percentage, eligible.subList(0, invalidCount),
                    candidates, constraints));
        }
        var two = command(revision, percentage, eligible.subList(0, 2), candidates, constraints);
        assertThat(materializer.materialize(OWNER, two).layout().members()).hasSize(2);

        UUID count = publish(revision, QuestionSelection.Configuration.randomCount(4));
        assertSelectionRejectedBeforeWrite(command(revision, count, eligible, candidates, constraints));

        UUID all = publish(revision, QuestionSelection.Configuration.all());
        assertSelectionRejectedBeforeWrite(command(revision, all, eligible.subList(0, 2), candidates, constraints));
        var three = command(revision, all, eligible, candidates, constraints);
        assertThat(materializer.materialize(OWNER, three).layout().members())
                .extracting(StructuredFormLayout.Membership::sourceItemId).containsExactlyElementsOf(eligible);
    }

    @Test
    void canonicalWriterConnectionFailureIsCountedAsPersistenceUnavailable() {
        var revision = save(revision(2, true));
        var command = fullCommand(revision);
        var reached = new AtomicInteger();
        source.beforeSql = (statement, connection) -> {
            if (statement.stripLeading().startsWith("INSERT INTO attempt_form (")) {
                reached.incrementAndGet();
                throw new SQLException("Synthetic connection failure before form insert", "08006");
            }
        };
        try {
            assertThatThrownBy(() -> materializer.materialize(OWNER, command))
                    .isInstanceOfSatisfying(OptionOrderException.class,
                            error -> assertThat(error.reason()).isEqualTo(OptionOrderException.Reason.PERSISTENCE_UNAVAILABLE));
        } finally {
            source.reset();
        }
        assertThat(reached).hasValue(1);
        assertCounts(command.form().id(), 0, 0, 0, 0, 0, 0, 0);
        assertThat(materializer.find(OWNER, command.form().id())).isEmpty();
        assertThat(metrics.find("quizmaker.attempt.form.structure").tag("outcome", "rejected").counter()).isNull();
        assertThat(metrics.get("quizmaker.attempt.form.structure")
                .tag("outcome", "persistence_unavailable").counter().count()).isEqualTo(1);
        assertThat(materializer.materialize(OWNER, command).layout().formId()).isEqualTo(command.form().id());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rollsBackAfterReachedWritesAndRetries(boolean afterAllInserts) {
        var revision = save(revision(3, true));
        var command = fullCommand(revision);
        var id = command.form().id();
        var reached = new AtomicInteger();
        if (afterAllInserts) {
            source.beforeCommit = connection -> {
                assertCounts(id, 1, 6, 1, 1, 3, 2, 6);
                reached.incrementAndGet();
                connection.rollback();
                throw new SQLException("Synthetic failure before commit", "08006");
            };
        } else {
            source.beforeSql = (statement, connection) -> {
                if (!statement.stripLeading().startsWith("INSERT INTO attempt_form_case ")) return;
                assertCounts(id, 1, 6, 1, 1, 3, 0, 0);
                reached.incrementAndGet();
                throw new SQLException("Synthetic failure before case insert", "08006");
            };
        }
        assertThatThrownBy(() -> materializer.materialize(OWNER, command))
                .isInstanceOfSatisfying(FormMaterializationException.class,
                        error -> assertThat(error.reason()).isEqualTo(PERSISTENCE_UNAVAILABLE));
        assertThat(reached).hasValue(1);
        source.reset();
        assertCounts(id, 0, 0, 0, 0, 0, 0, 0);
        assertThat(materializer.find(OWNER, id)).isEmpty();
        assertThat(materializer.materialize(OWNER, command).layout().members()).hasSize(6);
        assertCounts(id, 1, 6, 1, 1, 3, 2, 6);
    }

    @Test
    void concurrentExactCommandsConvergeAfterFirstWriterReachesTheRoot() throws Exception {
        var revision = save(revision(3, true));
        var command = fullCommand(revision);
        var sameRevision = command(revision, command.policyId(), command.selection().itemIds());
        var differentRevision = fullCommand(save(revision(3, true)));
        var firstWriting = new CountDownLatch(1);
        var challengerArrived = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var firstConnection = new AtomicInteger();
        var challengerThread = new AtomicReference<Thread>();
        source.beforeSql = (statement, connection) -> {
            String normalized = statement.stripLeading();
            if (normalized.startsWith("INSERT INTO attempt_form_structure") && firstConnection.compareAndSet(0, connection)) {
                firstWriting.countDown();
                await(release);
            }
            if (normalized.startsWith("INSERT INTO attempt_form (") && Thread.currentThread() == challengerThread.get()) {
                challengerArrived.countDown();
            }
        };
        var executor = Executors.newFixedThreadPool(4);
        try {
            var first = executor.submit(() -> materializer.materialize(OWNER, command));
            await(firstWriting);
            var challenger = executor.submit(() -> {
                challengerThread.set(Thread.currentThread());
                return materializer.materialize(OWNER, command);
            });
            await(challengerArrived);
            var samePeer = executor.submit(() -> materializer.materialize(OWNER, sameRevision));
            var unrelatedPeer = executor.submit(() -> materializer.materialize(OWNER, differentRevision));
            assertThat(samePeer.get(25, TimeUnit.SECONDS).layout().formId()).isEqualTo(sameRevision.form().id());
            assertThat(unrelatedPeer.get(25, TimeUnit.SECONDS).layout().formId()).isEqualTo(differentRevision.form().id());
            release.countDown();
            var expected = first.get(25, TimeUnit.SECONDS);
            assertThat(challenger.get(25, TimeUnit.SECONDS)).isEqualTo(expected);
            assertThat(materializer.find(OWNER, command.form().id())).contains(expected.layout());
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(25, TimeUnit.SECONDS)).isTrue();
        }
        assertCounts(command.form().id(), 1, 6, 1, 1, 3, 2, 6);
        assertThat(metrics.get("quizmaker.attempt.form.structure").tag("outcome", "materialized").counter().count()).isEqualTo(3);
        assertThat(metrics.get("quizmaker.attempt.form.structure").tag("outcome", "replay").counter().count()).isEqualTo(1);
    }

    @Test
    void readCommittedCallerControlsCommitAndIncompatibleCallerDoesNoWork() {
        var revision = save(revision(2, true));
        var command = fullCommand(revision);
        var rc = AttemptTransactions.readCommitted(manager);
        rc.executeWithoutResult(status -> {
            assertThat(sql.queryForObject("SELECT @@transaction_isolation", String.class)).isEqualTo("READ-COMMITTED");
            contracts.declareScope(OWNER, Set.of(revision.id()));
            var staged = materializer.materialize(OWNER, command);
            assertThat(materializer.find(OWNER, command.form().id())).contains(staged.layout());
            status.setRollbackOnly();
        });
        assertCounts(command.form().id(), 0, 0, 0, 0, 0, 0, 0);
        rc.setIsolationLevelName("ISOLATION_REPEATABLE_READ");
        rc.executeWithoutResult(status -> {
            source.reset();
            assertThatThrownBy(() -> materializer.materialize(OWNER, command)).isInstanceOf(AttemptTransactionException.class);
            assertThat(source.selects).isEmpty();
        });
        assertThat(materializer.materialize(OWNER, command).content().items()).hasSize(4);
    }

    @Test
    void readsMultipleLayoutsWithFourSelectsPerFormAndOnlyTheirReferenceRows() {
        for (int sectionCount : List.of(3, 50)) {
            var revision = save(revision(sectionCount, true));
            var command = fullCommand(revision);
            var expected = materializer.materialize(OWNER, command).layout();
            source.reset();
            source.measureRows = true;
            assertThat(materializer.find(OWNER, command.form().id())).contains(expected);
            assertThat(source.selects).hasSize(4);
            assertThat(source.returnedRows).hasValue(1L + sectionCount + 2 + sectionCount * 2L);
            source.reset();
        }
    }

    private Command fullCommand(QuizRevision revision) {
        return command(revision, publish(revision, SectionExecutionPolicy.CompletionMode.SUBMIT_SECTION),
                revision.sections().stream().flatMap(section -> section.itemIds().stream()).toList());
    }

    private static Command command(QuizRevision revision, UUID policy, List<UUID> items) {
        var binding = RevisionBinding.from(revision);
        var candidates = new CandidatePool(binding, revision.items().stream()
                .map(item -> new QuestionSelection.Item(item.id(), item.authoredPosition())).toList());
        return command(revision, policy, items, candidates, new Constraints(binding, List.of(), List.of()));
    }

    private static Command command(QuizRevision revision, UUID policy, List<UUID> items, CandidatePool candidates,
                                   Constraints constraints) {
        return new Command(form(revision, items), policy, candidates,
                new SelectedItems(RevisionBinding.from(revision), items), constraints);
    }

    private void assertSelectionRejectedBeforeWrite(Command command) {
        source.beforeSql = (statement, connection) ->
                assertThat(statement.stripLeading()).doesNotStartWith("INSERT INTO attempt_form");
        try {
            assertThatThrownBy(() -> materializer.materialize(OWNER, command))
                    .isInstanceOfSatisfying(FormMaterializationException.class,
                            error -> assertThat(error.reason()).isEqualTo(INPUT_MISMATCH));
        } finally {
            source.beforeSql = null;
        }
        assertCounts(command.form().id(), 0, 0, 0, 0, 0, 0, 0);
        assertThat(materializer.find(OWNER, command.form().id())).isEmpty();
    }

    private static FixedForm form(QuizRevision revision, List<UUID> items) {
        return new FixedForm(UUID.randomUUID(), 1, revision.id(), IntStream.range(0, items.size())
                .mapToObj(index -> new FixedForm.Item(UUID.randomUUID(), items.get(index), index * 2)).toList());
    }

    private static QuizRevision revision(int sectionCount, boolean withCases) {
        UUID id = UUID.randomUUID();
        var items = IntStream.range(0, Math.max(2, sectionCount * 2)).mapToObj(index -> new QuizRevision.Item(
                UUID.randomUUID(), index, MaterializationFixtures.question("selected-question-" + id + "-" + index,
                QuestionType.MCQ_SINGLE))).toList();
        if (sectionCount == 0) return new QuizRevision(id, QUIZ, OWNER, 1, "Languages", null, NOW, items);
        var sections = IntStream.range(0, sectionCount).mapToObj(index -> new RevisionSection(UUID.randomUUID(), 1, index * 3,
                "Author-only section", "Author-only instructions", List.of(items.get(index * 2).id(),
                items.get(index * 2 + 1).id()))).toList();
        var cases = new ArrayList<RevisionCaseBlock>();
        if (withCases) {
            var atomic = sections.get(1);
            cases.add(new RevisionCaseBlock(UUID.randomUUID(), 1, atomic.id(), 5, UUID.randomUUID(), true,
                    List.of(atomic.itemIds().get(1), atomic.itemIds().get(0))));
            if (sectionCount >= 3) {
                var nonAtomic = sections.get(2);
                cases.add(new RevisionCaseBlock(UUID.randomUUID(), 1, nonAtomic.id(), 2, UUID.randomUUID(), false,
                        nonAtomic.itemIds()));
            }
        }
        return new QuizRevision(id, QUIZ, OWNER, withCases ? 3 : 2, "Languages", null, NOW, items, sections, cases);
    }

    private QuizRevision save(QuizRevision revision) {
        revisions.insert(revision);
        contracts.bind(OWNER, revision.id(), bindings(revision));
        return revision;
    }

    private static List<QuestionContractBinding> bindings(QuizRevision revision) {
        return revision.items().stream().map(item -> SupportedQuestionContracts.binding(item.question())).toList();
    }

    private UUID publish(QuizRevision revision, SectionExecutionPolicy.CompletionMode completion) {
        return publish(revision, completion, List.of());
    }

    private UUID publish(QuizRevision revision, QuestionSelection.Configuration configuration) {
        var selection = SelectionPolicy.from(configuration);
        var grant = new AllowedChoices(Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(selection));
        var override = new SourceOverrides(OverrideSource.AUTHOR, 1, grant, List.of(new SelectionChoice(selection)));
        return publish(revision, SectionExecutionPolicy.CompletionMode.SUBMIT_SECTION, List.of(override));
    }

    private UUID publish(QuizRevision revision, SectionExecutionPolicy.CompletionMode completion,
                         List<SourceOverrides> overrides) {
        var base = resolver.resolveSectionBase(revision, BuiltInPracticePreset.REFERENCE, overrides);
        var settings = new SectionExecutionPolicyService.Settings(SectionExecutionPolicy.VERSION,
                new SectionPolicyResolution.GlobalPolicy(base, false, null, null, CLOSE_SECTION), completion, List.of());
        var publisher = new SectionExecutionPolicyServiceImpl(proxy(new JdbcQuizPublicationRepository(named)), revisions,
                proxy(new JdbcSectionExecutionPolicyRepository(named)), resolver, Clock.fixed(NOW, ZoneOffset.UTC), metrics, manager);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(OWNER.toString(), null, List.of()));
        try {
            return publisher.publish(new SectionExecutionPolicyService.Command(QUIZ, revision.id(), UUID.randomUUID(), settings)).id();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private QuestionRevisionContractService questionContracts() {
        return new QuestionRevisionContractServiceImpl(proxy(new JdbcQuestionContractBindingRepository(named)), questionRegistry(), manager);
    }

    private QuestionContractRegistryImpl questionRegistry() {
        return new QuestionContractRegistryImpl(List.of(new FamilyResponseContractV1(QuestionType.MCQ_SINGLE),
                        new FamilyResponseContractV1(QuestionType.FILL_GAP), new MatchingResponseContractV1()),
                List.of(new FamilyScoringContractV1(QuestionType.MCQ_SINGLE),
                        new FamilyScoringContractV1(QuestionType.FILL_GAP), new MatchingScoringContractV1()), metrics);
    }

    private FormOptionOrderServiceImpl orderService(QuestionRevisionContractService contractService) {
        return new FormOptionOrderServiceImpl(revisions, contractService, proxy(new JdbcFixedFormRepository(named)),
                proxy(new JdbcFormOptionOrderRepository(named)), manager, metrics);
    }

    private StructuredFormMaterializer service(QuestionRevisionContractService contractService) {
        return new StructuredFormMaterializerImpl(revisions, contractService, proxy(new JdbcSectionExecutionPolicyRepository(named)),
                orderService(contractService), proxy(new JdbcStructuredFormRepository(named)),
                proxy(new JdbcFixedFormRepository(named)), manager, metrics);
    }

    private static void seedAuthor() {
        sql.update("INSERT INTO users(user_id,username,email,password) VALUES(UUID_TO_BIN(?),?,?,?)",
                OWNER.toString(), OWNER.toString(), OWNER + "@example.invalid", "fixture");
        sql.update("INSERT INTO roles(role_name,is_default) VALUES('FORM_STRUCTURE_TEST',FALSE)");
        sql.update("""
                INSERT INTO role_permissions(role_id,permission_id)
                SELECT role_id,permission_id FROM roles JOIN permissions
                WHERE role_name='FORM_STRUCTURE_TEST' AND permission_name IN ('QUIZ_UPDATE','ATTEMPT_READ')
                """);
        grantSectionWrite();
        sql.update("INSERT INTO user_roles(user_id,role_id) SELECT UUID_TO_BIN(?),role_id FROM roles WHERE role_name='FORM_STRUCTURE_TEST'",
                OWNER.toString());
        UUID category = UUID.randomUUID();
        sql.update("INSERT INTO categories(category_id,category_name) VALUES(UUID_TO_BIN(?),?)", category.toString(), category.toString());
        sql.update("""
                INSERT INTO quizzes(quiz_id,creator_id,category_id,title,visibility,difficulty,status,estimated_time_min,
                    is_repetition_enabled,is_timer_enabled)
                VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),'Languages','PRIVATE','MEDIUM','DRAFT',10,false,false)
                """, QUIZ.toString(), OWNER.toString(), category.toString());
    }

    private static void grantSectionWrite() {
        sql.update("""
                INSERT INTO role_permissions(role_id,permission_id)
                SELECT role_id,permission_id FROM roles JOIN permissions
                WHERE role_name='FORM_STRUCTURE_TEST' AND permission_name='ATTEMPT_CREATE'
                """);
    }

    private static void assertCounts(UUID id, int... expected) {
        for (int index = 0; index < FORM_TABLES.size(); index++) {
            String table = FORM_TABLES.get(index);
            String column = table.equals("attempt_form") ? "id" : "form_id";
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + column + "=UUID_TO_BIN(?)",
                    Integer.class, id.toString())).as(table).isEqualTo(expected[index]);
        }
    }

    private static void await(CountDownLatch latch) throws SQLException {
        try {
            if (!latch.await(25, TimeUnit.SECONDS)) throw new SQLException("Fixture barrier was not reached");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new SQLException("Fixture interrupted");
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(T target) {
        var factory = new ProxyFactory(target);
        factory.addAdvice(new TransactionInterceptor(manager, new AnnotationTransactionAttributeSource()));
        return (T) factory.getProxy();
    }
}
