package uk.gegc.quizmaker.features.attempt.submission;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.attempt.application.*;
import uk.gegc.quizmaker.features.attempt.application.AdaptiveDecisionService.*;
import uk.gegc.quizmaker.features.attempt.application.impl.AdaptiveDecisionServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.AdaptiveFormServiceImpl;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.BuiltInPracticePreset;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.*;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveStrategy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.snapshot.PolicySnapshot;
import uk.gegc.quizmaker.features.attempt.domain.model.trace.ExecutionTrace;
import uk.gegc.quizmaker.features.attempt.domain.repository.AcceptedResponseRepository;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcAdaptiveDecisionRepository;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcAdaptiveFormRepository;
import uk.gegc.quizmaker.features.category.domain.model.Category;
import uk.gegc.quizmaker.features.category.domain.repository.CategoryRepository;
import uk.gegc.quizmaker.features.question.application.QuestionRevisionContractService;
import uk.gegc.quizmaker.features.question.application.contract.v1.SupportedQuestionContracts;
import uk.gegc.quizmaker.features.question.domain.model.*;
import uk.gegc.quizmaker.features.quiz.application.QuizPracticeSourceService;
import uk.gegc.quizmaker.features.quiz.domain.model.*;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.*;
import uk.gegc.quizmaker.features.quiz.domain.repository.*;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcAdaptiveConfigurationRepository;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.shared.testing.FixturePermissions;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveDecisionException.Reason.*;

@Tag("db-serial")
@DataJpaTest(showSql = false)
@ImportAutoConfiguration(ValidationAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test-mysql")
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=none", "spring.flyway.enabled=true"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import({AttemptSubmissionMySqlIntegrationTest.Config.class, AdaptiveDecisionMySqlIntegrationTest.Config.class,
        JdbcAdaptiveConfigurationRepository.class, JdbcAdaptiveFormRepository.class, AdaptiveFormServiceImpl.class,
        JdbcAdaptiveDecisionRepository.class, AdaptiveDecisionServiceImpl.class})
class AdaptiveDecisionMySqlIntegrationTest {
    static final String SCHEMA = "attempt_adaptive_" + UUID.randomUUID().toString().replace("-", "");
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
    }
    @AfterAll static void dropDatabase() { if (schemaCreated) admin.execute("DROP DATABASE " + SCHEMA); }

    @TestConfiguration(proxyBeanMethods = false)
    static class Config {
        @Bean Decisions strategy() { return new Decisions(); }
        @Bean Admission admission(QuizPracticeSourceService access) { return new Admission(access); }
    }

    /** Fixture for the future #1149 start binding. Actual account, subject and permission locks. */
    static class Admission implements Authority {
        final Map<UUID,Grant> grants = new ConcurrentHashMap<>();
        final QuizPracticeSourceService access;
        Admission(QuizPracticeSourceService access) { this.access = access; }
        @Override public Grant lock(UUID attempt, UUID user) {
            var g = grants.get(attempt);
            return g != null && access.findParticipantAccess(user, g.quizId(), PermissionName.ATTEMPT_CREATE)
                    .filter(a -> a.ownerId().equals(g.ownerId())).isPresent() ? g : null;
        }
    }

    static class Decisions implements AdaptiveStrategy {
        final AtomicInteger calls = new AtomicInteger();
        AdaptiveStrategy delegate = new AdaptiveRulesV1();
        @Override public Decision decide(Input input) {
            calls.incrementAndGet();
            return delegate.decide(input);
        }
    }

    @Autowired ApplicationContext context;
    @Autowired JdbcTemplate sql;
    @Autowired PlatformTransactionManager manager;
    @Autowired DataSource source;
    @Autowired Clock clock;
    @Autowired UserRepository users;
    @Autowired QuizRepository quizzes;
    @Autowired CategoryRepository categories;
    @Autowired QuizRevisionRepository revisions;
    @Autowired QuizPublicationRepository publications;
    @Autowired AdaptiveConfigurationRepository configurations;
    @Autowired QuestionRevisionContractService contracts;
    @Autowired AdaptiveFormService forms;
    @Autowired AttemptLifecycleService lifecycle;
    @Autowired AcceptedResponseRepository answers;
    @Autowired ExecutionTraceService trace;
    @Autowired AdaptiveDecisionService writer;
    @Autowired Admission admission;
    @Autowired Decisions strategy;
    TransactionTemplate tx;
    UUID ownerId, quizId;
    String username;
    final UUID topic = UUID.randomUUID();
    SubmissionDataSource observer() { return (SubmissionDataSource) source; }

    @BeforeEach void setup() {
        tx = AttemptTransactions.readCommitted(manager);
        username = "adaptive-" + UUID.randomUUID().toString().substring(0,12);
        tx.executeWithoutResult(status -> {
            var user = new User();
            user.setUsername(username);
            user.setEmail(username + "@example.invalid");
            user.setHashedPassword(UUID.randomUUID().toString());
            user.setActive(true);
            user.setRoles(new HashSet<>());
            ownerId = users.saveAndFlush(user).getId();
            sql.update("INSERT INTO roles(role_name,is_default) VALUES (?,FALSE)", username);
            FixturePermissions.insert(sql, username, "ATTEMPT_CREATE", "ATTEMPT_READ", "QUIZ_UPDATE");
            sql.update("INSERT INTO user_roles(user_id,role_id) SELECT UUID_TO_BIN(?),role_id FROM roles WHERE role_name=?",
                    ownerId.toString(), username);
            quizId = newQuiz();
        });
        authenticate(username);
        strategy.calls.set(0);
        strategy.delegate = new AdaptiveRulesV1();
    }

    @AfterEach void cleanup() {
        admission.grants.clear();
        observer().reset();
        SecurityContextHolder.clearContext();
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
    private static void authenticate(String name) {
        var principal = org.springframework.security.core.userdetails.User.withUsername(name).password("test-only").authorities(List.of()).build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    private record BankData(QuizRevision revision, AdaptiveConfigurationRepository.Saved configuration) {
        UUID question(int number) { return revision.items().get(number - 1).question().id(); }
        UUID item(int number) { return revision.items().get(number - 1).id(); }
    }

    private BankData publish(boolean staged) {
        return publish(staged, new AdaptiveStrategyConfig.Requirement(topic, 2, List.of()), Difficulty.EASY);
    }

    private BankData publish(boolean staged, AdaptiveStrategyConfig.Requirement rule, Difficulty first) {
        var items = IntStream.range(0,21).mapToObj(i -> new QuizRevision.Item(UUID.randomUUID(), i,
                new QuestionRevision(UUID.randomUUID(), UUID.randomUUID(), 1, QuestionType.TRUE_FALSE,
                        i == 0 ? first : Difficulty.EASY, "Question " + i, "{\"answer\":true}", null, "private explanation",
                        null, null, clock.instant(), List.of(), DifficultyLevel.fromLegacy(i == 0 ? first : Difficulty.EASY), Set.of(topic)))).toList();
        var revision = new QuizRevision(UUID.randomUUID(), quizId, ownerId, 1, "Adaptive", "Synthetic", clock.instant(), items);
        var config = staged ? new AdaptiveStrategyConfig(2, null, null, null, List.of(),
                new AdaptiveStrategyConfig.Staircase(List.of(new AdaptiveStrategyConfig.Stage(rule, null, null, 3)), null, 3L))
                : new AdaptiveStrategyConfig(1, rule, rule, rule, List.of(), null);
        var saved = new AdaptiveConfigurationRepository.Saved(UUID.randomUUID(), quizId, revision.id(),
                config.fingerprint(revision.id()), config);
        tx.executeWithoutResult(status -> {
            revisions.insert(revision);
            var publication = new QuizPublication.Revision(revision.id(), quizId, ownerId, 1, "a".repeat(64), clock.instant());
            publications.insert(publication, List.of());
            publications.pointTo(quizId, new QuizPublication.Current(1, publication));
            configurations.insert(saved, ownerId, clock.instant());
        });
        contracts.bind(ownerId, revision.id(), items.stream().map(i -> SupportedQuestionContracts.binding(i.question())).toList());
        return new BankData(revision, saved);
    }

    /** #1149 fixture supplies only the admission context. The flat snapshot carries ordering
     * metadata for this writer test and does not activate an Adaptive policy or participant route. */
    private Command admit(BankData bank, Set<UUID> exclusions) {
        return tx.execute(status -> {
            UUID attempt = UUID.randomUUID(), form = UUID.randomUUID(), revision = bank.revision.id();
            var content = new ContentPolicy(revision, 1, FormMode.PRECOMPUTED, SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED);
            var resolution = context.getBean(AttemptPolicyResolver.class).resolve(new PolicyResolutionRequest(1, 1,
                    PolicyResolutionRequest.HASH_ALGORITHM, BuiltInPracticePreset.REFERENCE, content, List.of()));
            var policy = context.getBean(PolicySnapshotService.class).createOrReplay(ownerId,
                    new PolicySnapshot(UUID.randomUUID(), resolution)).id();
            var subject = context.getBean(AuthenticatedSubjectResolver.class).resolve(attempt);
            context.getBean(AttemptSubjectService.class).bindOrReplay(ownerId, subject);
            lifecycle.initialize(attempt);
            lifecycle.save(attempt, 0, new AttemptLifecycle.State(1, AttemptLifecycle.Execution.IN_PROGRESS,
                    AttemptLifecycle.AnswerCollection.NOT_STARTED));
            forms.create(quizId, revision, 1, bank.configuration.id(), form, ignored -> exclusions);
            trace.append(new ExecutionTrace.Scope(attempt, policy, form), new ExecutionTrace.Event(1, UUID.randomUUID(),
                    ExecutionTrace.Type.FORM_CREATED, ExecutionTrace.Actor.SYSTEM,
                    new ExecutionTrace.Data(UUID.randomUUID(), null, null, null, ExecutionTrace.ReasonCode.MATERIALIZED)));
            admission.grants.put(attempt, new Grant(ownerId, quizId, revision, bank.configuration.id(), form, policy));
            return new Command(attempt, form, UUID.randomUUID(), 1, 0, null);
        });
    }

    private Result decide(Command c) { return tx.execute(s -> writer.decide(c)); }

    private Command answer(Command prior, Result selected, boolean correct) {
        return tx.execute(status -> {
            var attempt = prior.attemptId();
            var state = lifecycle.lock(attempt);
            var question = sql.queryForObject("""
                    SELECT BIN_TO_UUID(question_revision_id) FROM attempt_form_item_option_order
                    WHERE form_id=UUID_TO_BIN(?) AND item_id=UUID_TO_BIN(?)
                    """, String.class, prior.formId().toString(), selected.formItemId().toString());
            var binding = admission.grants.get(attempt);
            contracts.declareScope(ownerId, Set.of(binding.revisionId()));
            var pair = contracts.resolve(ownerId, binding.revisionId()).get(UUID.fromString(question));
            var response = UUID.randomUUID();
            answers.insert(new AcceptedResponseRepository.Value(response, attempt, prior.formId(), selected.formItemId(),
                    UUID.fromString(question), pair.response().version(), "{\"answer\":" + correct + "}", UUID.randomUUID(), clock.instant()));
            var next = lifecycle.save(attempt, state.rowVersion(), new AttemptLifecycle.State(1,
                    AttemptLifecycle.Execution.IN_PROGRESS, AttemptLifecycle.AnswerCollection.IN_PROGRESS));
            return new Command(attempt, prior.formId(), UUID.randomUUID(), next.rowVersion(), selected.formVersion(), response);
        });
    }

    private List<UUID> path(Command c) {
        return sql.query("SELECT BIN_TO_UUID(source_item_id) FROM attempt_form_item WHERE form_id=UUID_TO_BIN(?) ORDER BY position",
                (row,n) -> UUID.fromString(row.getString(1)), c.formId().toString());
    }

    private void effects(Command c, int decisions, int items) {
        var form = c.formId().toString();
        assertThat(path(c)).hasSize(items);
        for (var table : List.of("attempt_adaptive_decision", "attempt_trace_event")) {
            String filter = table.equals("attempt_trace_event") ? " AND event_type='ADAPTIVE_DECIDED'" : "";
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE form_id=UUID_TO_BIN(?)" + filter,
                    Integer.class, form)).isEqualTo(decisions);
        }
        assertThat(sql.queryForObject("SELECT decision_count FROM attempt_adaptive_admission WHERE form_id=UUID_TO_BIN(?)",
                Integer.class, form)).isEqualTo(decisions);
        assertThat(sql.queryForObject("SELECT item_count FROM attempt_form WHERE id=UUID_TO_BIN(?)",
                Integer.class, form)).isEqualTo(items);
    }

    @Test void initialExclusionsSurviveChangedEligibilityAndRestart() {
        var bank = publish(false);
        var exclusions = new HashSet<>(Set.of(bank.question(1)));
        var first = admit(bank, exclusions);
        var q2 = decide(first);
        exclusions.clear();
        assertThat(path(first)).containsExactly(bank.item(2));
        var next = answer(first, q2, false);
        var q3 = decide(next);
        assertThat(path(first)).containsExactly(bank.item(2), bank.item(3));
        assertThat(q3.formVersion()).isEqualTo(2);
        writer = context.getAutowireCapableBeanFactory().createBean(AdaptiveDecisionServiceImpl.class);
        strategy.delegate = ignored -> { throw new AssertionError("Replay called selection"); };
        assertThat(decide(first)).usingRecursiveComparison().ignoringFields("replayed").isEqualTo(q2);
        var replay = decide(next);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay).usingRecursiveComparison().ignoringFields("replayed").isEqualTo(q3);
        effects(next, 2, 2);
    }

    private void rejects(Command c, AdaptiveDecisionException.Reason reason) {
        assertThatThrownBy(() -> decide(c)).isInstanceOfSatisfying(AdaptiveDecisionException.class, failure -> {
            assertThat(failure.reason()).isEqualTo(reason);
            assertThat(failure).hasNoCause();
            assertThat(failure.getSuppressed()).isEmpty();
        });
    }

    private Command otherId(Command c) {
        return new Command(c.attemptId(), c.formId(), UUID.randomUUID(), c.expectedStateVersion(),
                c.expectedFormVersion(), c.acceptedResponseId());
    }

    @ParameterizedTest @ValueSource(ints = {5, 20})
    void v1StopsOnceAndKeepsSqlBounded(int limit, TestReporter reporter) {
        var bank = publish(false);
        var command = admit(bank, Set.of());
        Result result = decide(command);
        int baseline = 0;
        for (int n = 1; n <= limit; n++) {
            assertThat(result.stop()).isNull();
            command = answer(command, result, limit == 5 && n < 5);
            observer().reset();
            result = decide(command);
            int reads = observer().selects.size();
            if (n == 1) {
                assertThat(reads).isPositive();
                baseline = reads;
            }
            if (n == limit - 1) {
                assertThat(reads).isEqualTo(baseline);
                reporter.publishEntry("selectsAt1And" + n, Integer.toString(reads));
            }
        }
        assertThat(result.stop()).isEqualTo(limit == 5 ? StopReason.MASTERY : StopReason.ITEM_LIMIT);
        assertThat(result.formVersion()).isEqualTo(limit);
        assertThat(result.formItemId()).isNull();
        assertThat(path(command)).containsExactlyElementsOf(IntStream.rangeClosed(1, limit).mapToObj(bank::item).toList());
        strategy.delegate = ignored -> { throw new AssertionError("Stop must replay from storage"); };
        var replay = decide(command);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay).usingRecursiveComparison().ignoringFields("replayed").isEqualTo(result);
        rejects(otherId(command), INACTIVE);
        effects(command, limit + 1, limit);
    }

    @Test void v2RequiresExplicitSupportAndRecoversTheExactOneAnswerStop() {
        var bank = publish(true);
        var first = admit(bank, Set.of());
        rejects(first, UNSUPPORTED);
        effects(first, 0, 0);
        strategy.delegate = input -> {
            assertThat(input.configuration().version()).isEqualTo(2);
            var evidence = evidence(input);
            if (input.accepted().isEmpty()) return new Selected(evidence, bank.item(1), SelectionReason.FIRST, 2, 2);
            assertThat(input.accepted()).singleElement().satisfies(a -> assertThat(a.correct()).isTrue());
            return new Stopped(evidence, StopReason.SCORE_THRESHOLD);
        };
        var next = answer(first, decide(first), true);
        var stopped = decide(next);
        assertThat(stopped.stop()).isEqualTo(StopReason.SCORE_THRESHOLD);
        assertThat(stopped.formVersion()).isOne();
        assertThat(stopped.configurationFingerprint()).isEqualTo(bank.configuration.fingerprint());
        assertThat(stopped.strategyVersion()).isEqualTo(2);
        strategy.delegate = new AdaptiveRulesV1();
        writer = context.getAutowireCapableBeanFactory().createBean(AdaptiveDecisionServiceImpl.class);
        var replay = decide(next);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay).usingRecursiveComparison().ignoringFields("replayed").isEqualTo(stopped);
        effects(first, 2, 1);
    }

    private Evidence evidence(Input input) {
        return new Evidence(1, input.configuration().version(), input.reference(),
                input.configuration().fingerprint(input.reference().quizRevisionId()),
                input.accepted().stream().map(Accepted::responseId).toList());
    }

    @Test void changedEarlierAnswerCannotTurnThreeOfFiveIntoMastery() {
        var first = admit(publish(false), Set.of());
        var second = answer(first, decide(first), false);
        var current = second;
        for (boolean correct : List.of(true, true, true, false)) {
            current = answer(current, decide(current), correct);
        }
        var original = second.acceptedResponseId().toString();
        String replace = "UPDATE attempt_accepted_response SET normalized_response=? WHERE id=UUID_TO_BIN(?)";
        assertThat(sql.update(replace, "{\"answer\":true}", original)).isOne();
        rejects(current, CORRUPT);
        rejects(second, CORRUPT);
        effects(first, 5, 5);
        assertThat(strategy.calls).hasValue(5);
        assertThat(sql.update(replace, "{\"answer\":false}", original)).isOne();
        assertThat(decide(second).replayed()).isTrue();
        var next = decide(current);
        assertThat(next.stop()).isNull();
        assertThat(next.formVersion()).isEqualTo(6);
        effects(first, 6, 6);
    }

    @ParameterizedTest @ValueSource(strings = {"payload", "contract"})
    void replayDetectsChangedAnswerBytesOrContractEvenWithTheSameCorrectness(String field) {
        var first = admit(publish(false), Set.of());
        var next = answer(first, decide(first), true);
        decide(next);
        String mutation = field.equals("payload") ? "normalized_response=CONCAT(normalized_response, ' ')"
                : "response_contract_version=response_contract_version+1";
        assertThat(sql.update("UPDATE attempt_accepted_response SET " + mutation + " WHERE id=UUID_TO_BIN(?)",
                next.acceptedResponseId().toString())).isOne();
        rejects(next, CORRUPT);
        assertThat(strategy.calls).hasValue(2);
        effects(first, 2, 2);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void v1RejectsSkippingTheFirstEligibleItemOrPreferredReserve(boolean reserve) {
        var bank = reserve ? publish(false, new AdaptiveStrategyConfig.Requirement(topic, 3, List.of(2, 4)), Difficulty.HARD)
                : publish(false);
        var command = admit(bank, Set.of());
        strategy.delegate = input -> new Selected(evidence(input), bank.item(reserve ? 1 : 2),
                SelectionReason.FIRST, reserve ? 3 : 2, reserve ? 4 : 2);
        rejects(command, CORRUPT);
        effects(command, 0, 0);
        strategy.delegate = new AdaptiveRulesV1();
        assertThat(decide(command).replayed()).isFalse();
        assertThat(path(command)).containsExactly(bank.item(reserve ? 2 : 1));
    }

    @Test void v2RejectsAnotherItemAtTheScoreThresholdAndRetriesAsOneStop() {
        var bank = publish(true);
        var first = admit(bank, Set.of());
        strategy.delegate = input -> new Selected(evidence(input), bank.item(1), SelectionReason.FIRST, 2, 2);
        var next = answer(first, decide(first), true);
        strategy.delegate = input -> new Selected(evidence(input), bank.item(2), SelectionReason.AFTER_CORRECT, 2, 2);
        rejects(next, CORRUPT);
        effects(first, 1, 1);
        assertThat(path(first)).containsExactly(bank.item(1));

        strategy.delegate = input -> new Stopped(evidence(input), StopReason.SCORE_THRESHOLD);
        var stopped = decide(next);
        assertThat(stopped.replayed()).isFalse();
        assertThat(stopped.stop()).isEqualTo(StopReason.SCORE_THRESHOLD);
        assertThat(stopped.formVersion()).isOne();
        assertThat(stopped.formItemId()).isNull();
        writer = context.getAutowireCapableBeanFactory().createBean(AdaptiveDecisionServiceImpl.class);
        strategy.delegate = ignored -> { throw new AssertionError("Replay called selection"); };
        var replay = decide(next);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay).usingRecursiveComparison().ignoringFields("replayed").isEqualTo(stopped);
        effects(first, 2, 1);
    }

    @Test void v2CannotStopAtThreePointsAfterAMiss() {
        var bank = publish(true);
        var first = admit(bank, Set.of());
        strategy.delegate = input -> new Selected(evidence(input), bank.item(1), SelectionReason.FIRST, 2, 2);
        var next = answer(first, decide(first), false);
        strategy.delegate = input -> new Stopped(evidence(input), StopReason.SCORE_THRESHOLD);
        rejects(next, CORRUPT);
        effects(first, 1, 1);
        strategy.delegate = input -> new Selected(evidence(input), bank.item(2), SelectionReason.AFTER_INCORRECT, 2, 2);
        var third = answer(next, decide(next), true);
        strategy.delegate = input -> new Stopped(evidence(input), StopReason.SCORE_THRESHOLD);
        assertThat(decide(third).stop()).isEqualTo(StopReason.SCORE_THRESHOLD);
        effects(first, 3, 2);
    }

    @Test void noEligibleItemOrInvalidSelectionCannotAppendStopOrCancel() {
        var bank = publish(false);
        var first = admit(bank, Set.of(bank.question(1)));
        strategy.delegate = input -> new NoEligibleItem(evidence(input));
        rejects(first, NO_ELIGIBLE_ITEM);
        for (var bad : List.of(bank.item(1), UUID.randomUUID())) {
            strategy.delegate = input -> new Selected(evidence(input), bad, SelectionReason.FIRST, 2, 2);
            rejects(first, CORRUPT);
        }
        strategy.delegate = input -> new Stopped(evidence(input), StopReason.MASTERY);
        rejects(first, CORRUPT);
        strategy.delegate = input -> { throw new IllegalStateException("private-selection-fault"); };
        rejects(first, UNAVAILABLE);
        effects(first, 0, 0);
        strategy.delegate = new AdaptiveRulesV1();
        assertThat(decide(first).formVersion()).isOne();
    }

    @Test void missingAdmissionIsNeverAnEmptySetAndChangedExclusionsCannotRewriteHistory() {
        var bank = publish(false);
        var missing = admit(bank, Set.of());
        sql.update("DELETE FROM attempt_adaptive_admission WHERE form_id=UUID_TO_BIN(?)", missing.formId().toString());
        rejects(missing, CORRUPT);
        assertThat(path(missing)).isEmpty();
        var first = admit(bank, Set.of(bank.question(1)));
        var next = answer(first, decide(first), false);
        sql.update("UPDATE attempt_adaptive_admission SET excluded_at_start=JSON_ARRAY() WHERE form_id=UUID_TO_BIN(?)",
                first.formId().toString());
        rejects(next, CORRUPT);
        rejects(first, CORRUPT);
        assertThat(strategy.calls).hasValue(1);
        effects(first, 1, 1);
    }

    @Test void aMissingOrSubstitutedDecisionCannotBeRecoveredByCallingTheStrategyAgain() {
        var bank = publish(false);
        var first = admit(bank, Set.of());
        var next = answer(first, decide(first), true);
        decide(next);
        assertThat(sql.update("""
                UPDATE attempt_adaptive_decision SET reason='AFTER_INCORRECT'
                WHERE form_id=UUID_TO_BIN(?) AND expected_form_version=1
                """, first.formId().toString())).isOne();
        rejects(next, CORRUPT);
        assertThat(sql.update("DELETE FROM attempt_adaptive_decision WHERE form_id=UUID_TO_BIN(?) AND expected_form_version=1",
                first.formId().toString())).isOne();
        rejects(first, CORRUPT);
        rejects(next, CORRUPT);
        assertThat(strategy.calls).hasValue(2);
        assertThat(path(first)).containsExactly(bank.item(1), bank.item(2));
    }

    @Test void incompatibleTransactionAndWrongScopeAreRejectedBeforeSelection() {
        var bank = publish(false);
        var first = admit(bank, Set.of());
        assertThatThrownBy(() -> writer.decide(first)).isInstanceOf(IllegalTransactionStateException.class);
        for (boolean readOnly : List.of(true, false)) {
            var incompatible = new TransactionTemplate(manager);
            incompatible.setIsolationLevel(readOnly ? TransactionDefinition.ISOLATION_READ_COMMITTED
                    : TransactionDefinition.ISOLATION_REPEATABLE_READ);
            incompatible.setReadOnly(readOnly);
            assertThatThrownBy(() -> incompatible.execute(s -> writer.decide(first)))
                    .isInstanceOf(uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException.class);
        }
        var peer = admit(bank, Set.of());
        rejects(new Command(first.attemptId(), peer.formId(), first.decisionId(), 1, 0, null), DENIED);
        rejects(new Command(first.attemptId(), first.formId(), first.decisionId(), 2, 0, null), STALE);
        var correct = admission.grants.get(first.attemptId());
        admission.grants.put(first.attemptId(), new Grant(ownerId, quizId, bank.revision.id(), UUID.randomUUID(),
                first.formId(), correct.policySnapshotId()));
        rejects(first, DENIED);
        assertThat(strategy.calls).hasValue(0);
        effects(first, 0, 0);
        admission.grants.put(first.attemptId(), correct);
        assertThat(decide(first).formVersion()).isOne();
    }

    @Test void replayRechecksAuthorityBeforeReturningTheOriginalReceipt() {
        var first = admit(publish(false), Set.of());
        var saved = decide(first);
        rejects(otherId(first), STALE);
        rejects(new Command(first.attemptId(), first.formId(), first.decisionId(), 2, 0, null), CONFLICT);
        var next = answer(first, saved, true);
        rejects(new Command(next.attemptId(), next.formId(), next.decisionId(), 2, 1, UUID.randomUUID()), CONFLICT);
        var actual = decide(next);
        rejects(new Command(next.attemptId(), next.formId(), next.decisionId(), 2, 1, UUID.randomUUID()), CONFLICT);
        var grant = admission.grants.remove(next.attemptId());
        rejects(next, DENIED);
        admission.grants.put(next.attemptId(), grant);
        SecurityContextHolder.clearContext();
        rejects(next, DENIED);
        authenticate(username);
        assertThat(decide(next).formItemId()).isEqualTo(actual.formItemId());
        assertThat(sql.update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", ownerId.toString())).isOne();
        rejects(next, DENIED);
        assertThat(strategy.calls).hasValue(2);
        effects(first, 2, 2);
    }

    @Test void firstOrderInsertFailureIsSanitizedBeforeTheRepositoryTransactionInterceptor() {
        var first = admit(publish(false), Set.of());
        var reached = new AtomicBoolean();
        String marker = "private-order-" + UUID.randomUUID();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains("INSERT INTO attempt_form_option_order") && reached.compareAndSet(false, true)) {
                var failure = new SQLException(marker, "HY000", 1000, new IllegalStateException(marker + "-cause"));
                failure.setNextException(new SQLException(marker + "-next"));
                failure.addSuppressed(new IllegalArgumentException(marker + "-suppressed"));
                throw failure;
            }
        };
        try (var logs = new AttemptSubmissionMySqlIntegrationTest.TransactionLogs()) {
            rejects(first, UNAVAILABLE);
            assertThat(reached).isTrue();
            assertThat(logs.events.list).anyMatch(e -> e.getLoggerName().contains("TransactionInterceptor")
                    && e.getLevel() == ch.qos.logback.classic.Level.TRACE
                    && e.getFormattedMessage().contains("JdbcFormOptionOrderRepository.createOrReplay"));
            assertThat(logs.rendered()).doesNotContain(marker);
        } finally { observer().reset(); }
        effects(first, 0, 0);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM attempt_form_option_order WHERE form_id=UUID_TO_BIN(?)",
                Integer.class, first.formId().toString())).isZero();
        var saved = decide(first);
        assertThat(decide(first).formItemId()).isEqualTo(saved.formItemId());
        effects(first, 1, 1);
    }

    @ParameterizedTest @ValueSource(strings = {"INSERT INTO attempt_form_item(", "UPDATE attempt_form_option_order",
            "INSERT INTO attempt_trace_event", "INSERT INTO attempt_adaptive_decision", "UPDATE attempt_adaptive_admission"})
    void reachedWriteFailuresRollBackTheUnitEvenWhenCallerCatches(String checkpoint) {
        var first = admit(publish(false), Set.of());
        var next = answer(first, decide(first), true);
        var reached = new AtomicBoolean();
        observer().afterSql = (statement, connection) -> {
            if (statement.contains(checkpoint) && reached.compareAndSet(false, true))
                throw new SQLException("private-adaptive-fault");
        };
        try (var logs = new AttemptSubmissionMySqlIntegrationTest.TransactionLogs()) {
            assertThatThrownBy(() -> tx.executeWithoutResult(status ->
                    assertThatThrownBy(() -> writer.decide(next)).isInstanceOf(AdaptiveDecisionException.class).hasNoCause()))
                    .isInstanceOf(UnexpectedRollbackException.class);
            assertThat(reached).isTrue();
            assertThat(logs.rendered()).doesNotContain("private-adaptive-fault", next.decisionId().toString(), "private explanation");
        } finally { observer().reset(); }
        effects(first, 1, 1);
        assertThat(decide(next).formVersion()).isEqualTo(2);
        effects(first, 2, 2);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void lostAcknowledgementRequiresFreshLookupOfTheSameCommand(boolean committed) {
        var command = admit(publish(false), Set.of());
        (committed ? observer().failAfterCommit : observer().failBeforeCommit).set(true);
        try (var logs = new AttemptSubmissionMySqlIntegrationTest.TransactionLogs()) {
            assertThatThrownBy(() -> decide(command)).isInstanceOf(DataAccessResourceFailureException.class).hasNoCause();
            assertThat(logs.rendered()).doesNotContain("private-commit-marker", "private-commit-cause", "private-commit-suppressed");
        }
        assertThat(observer().failAfterCommit).isFalse();
        assertThat(observer().failBeforeCommit).isFalse();
        effects(command, committed ? 1 : 0, committed ? 1 : 0);
        writer = context.getAutowireCapableBeanFactory().createBean(AdaptiveDecisionServiceImpl.class);
        var confirmed = decide(command);
        assertThat(confirmed.replayed()).isEqualTo(committed);
        assertThat(strategy.calls).hasValue(committed ? 1 : 2);
        assertThat(decide(command).formItemId()).isEqualTo(confirmed.formItemId());
        effects(command, 1, 1);
    }

    private Object contender(Command command) {
        authenticate(username);
        try { return decide(command); }
        catch (AdaptiveDecisionException denied) { return denied.reason(); }
        finally { SecurityContextHolder.clearContext(); }
    }

    private void awaitLifecycleWait(long blocker) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        do {
            int waiting = admin.queryForObject("""
                    SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON w.BLOCKING_ENGINE_LOCK_ID=l.ENGINE_LOCK_ID
                    JOIN performance_schema.threads t ON t.THREAD_ID=w.BLOCKING_THREAD_ID
                    WHERE l.OBJECT_SCHEMA=? AND l.OBJECT_NAME='attempt_lifecycle_state' AND t.PROCESSLIST_ID=?
                    """, Integer.class, SCHEMA, blocker);
            if (waiting > 0) return;
            Thread.sleep(20);
        } while (System.nanoTime() < until);
        fail("The competing command did not wait on the held lifecycle row");
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void onlyCommittedItemsAreVisibleAndAnotherFormDoesNotWait(boolean sameKey) throws Exception {
        var bank = publish(false);
        var command = admit(bank, Set.of());
        var peer = admit(bank, Set.of());
        var pool = Executors.newFixedThreadPool(2);
        var written = new CompletableFuture<Long>();
        var release = new CountDownLatch(1);
        try {
            var winner = pool.submit(() -> {
                authenticate(username);
                try {
                    return tx.execute(status -> {
                        var result = writer.decide(command);
                        written.complete(sql.queryForObject("SELECT CONNECTION_ID()", Long.class));
                        try { assertThat(release.await(30, TimeUnit.SECONDS)).isTrue(); }
                        catch (InterruptedException e) { throw new AssertionError(e); }
                        return result;
                    });
                } catch (Throwable e) {
                    written.completeExceptionally(e);
                    throw e;
                } finally { SecurityContextHolder.clearContext(); }
            });
            long blocker = written.get(15, TimeUnit.SECONDS);
            effects(command, 0, 0);
            var contender = pool.submit(() -> contender(sameKey ? command : otherId(command)));
            awaitLifecycleWait(blocker);
            assertThat(decide(peer).formVersion()).isOne();
            effects(peer, 1, 1);
            assertThat(winner.isDone()).isFalse();
            release.countDown();
            var committed = winner.get(10, TimeUnit.SECONDS);
            var other = contender.get(10, TimeUnit.SECONDS);
            if (sameKey) {
                assertThat(other).isInstanceOfSatisfying(Result.class, retry -> {
                    assertThat(retry.replayed()).isTrue();
                    assertThat(retry.formItemId()).isEqualTo(committed.formItemId());
                });
            } else assertThat(other).isEqualTo(STALE);
            assertThat(strategy.calls).hasValue(2);
            effects(command, 1, 1);
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void rollbackByAdmissionOwnerRemovesFormFirstDecisionAndEvidenceTogether() {
        var bank = publish(false);
        var command = tx.execute(status -> {
            var first = admit(bank, Set.of(bank.question(1)));
            writer.decide(first);
            effects(first, 1, 1);
            status.setRollbackOnly();
            return first;
        });
        for (var table : List.of("attempt_adaptive_admission", "attempt_adaptive_configurations", "attempt_form_item",
                "attempt_adaptive_decision", "attempt_trace_event", "attempt_form_option_order")) {
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE form_id=UUID_TO_BIN(?)",
                    Integer.class, command.formId().toString())).as(table).isZero();
        }
    }

    @Test void failedDecisionRollsBackNewAnswerButPreservesCommittedPath() {
        var first = admit(publish(false), Set.of());
        var q1 = decide(first);
        var reached = new AtomicBoolean();
        observer().afterSql = (q, connection) -> {
            if (q.contains("INSERT INTO attempt_adaptive_decision") && reached.compareAndSet(false, true))
                throw new SQLException("synthetic failure");
        };
        try {
            assertThatThrownBy(() -> tx.execute(s -> writer.decide(answer(first, q1, true))))
                    .isInstanceOf(AdaptiveDecisionException.class);
        } finally { observer().reset(); }
        assertThat(reached).isTrue();
        effects(first, 1, 1);
        assertThat(tx.execute(s -> answers.references(first.attemptId()).size()).intValue()).isZero();
        var result = tx.execute(s -> writer.decide(answer(first, q1, true)));
        assertThat(result.formVersion()).isEqualTo(2);
    }
}
