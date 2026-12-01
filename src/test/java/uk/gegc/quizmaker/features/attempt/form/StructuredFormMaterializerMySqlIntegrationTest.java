package uk.gegc.quizmaker.features.attempt.form;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import uk.gegc.quizmaker.features.attempt.application.SectionExecutionPolicyService;
import uk.gegc.quizmaker.features.attempt.application.StructuredFormMaterializer;
import uk.gegc.quizmaker.features.attempt.application.StructuredFormMaterializer.Command;
import uk.gegc.quizmaker.features.attempt.application.impl.*;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactionException;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedFormException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FormMaterializationException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout;
import uk.gegc.quizmaker.features.attempt.domain.model.ordering.OptionOrderException;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.SelectionPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.BuiltInPracticePreset;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.AllowedChoices;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.OverrideSource;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.SelectionChoice;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.SourceOverrides;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StructuredQuestionSelection.*;
import uk.gegc.quizmaker.features.attempt.domain.repository.FixedFormRepository;
import uk.gegc.quizmaker.features.attempt.infra.repository.*;
import uk.gegc.quizmaker.features.question.application.QuestionRevisionContractService;
import uk.gegc.quizmaker.features.question.application.contract.v1.BaselineQuestionContracts;
import uk.gegc.quizmaker.features.question.application.contract.v1.FamilyResponseContractV1;
import uk.gegc.quizmaker.features.question.application.contract.v1.FamilyScoringContractV1;
import uk.gegc.quizmaker.features.question.application.impl.QuestionContractRegistryImpl;
import uk.gegc.quizmaker.features.question.application.impl.QuestionRevisionContractServiceImpl;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.model.contract.QuestionContractBinding;
import uk.gegc.quizmaker.features.question.infra.repository.JdbcQuestionContractBindingRepository;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionCaseBlock;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionSection;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuizPublicationRepository;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuizRevisionRepository;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.form.FormMaterializationException.Reason.INPUT_MISMATCH;
import static uk.gegc.quizmaker.features.attempt.domain.model.form.FormMaterializationException.Reason.PERSISTENCE_UNAVAILABLE;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.TimeoutScope.CLOSE_SECTION;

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
        Flyway.configure().dataSource(source).load().migrate();
    }

    @AfterAll
    static void dropCatalog() {
        if (created) admin.execute("DROP DATABASE " + DB);
    }

    @BeforeEach
    void prepare() {
        source.reset();
        contracts = questionContracts();
        materializer = service(contracts);
    }

    @AfterEach
    void cleanup() {
        source.reset();
        SecurityContextHolder.clearContext();
        metrics.close();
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
        return revision.items().stream().map(item -> BaselineQuestionContracts.binding(item.question())).toList();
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
        var registry = new QuestionContractRegistryImpl(List.of(new FamilyResponseContractV1(QuestionType.MCQ_SINGLE)),
                List.of(new FamilyScoringContractV1(QuestionType.MCQ_SINGLE)), metrics);
        return new QuestionRevisionContractServiceImpl(proxy(new JdbcQuestionContractBindingRepository(named)), registry, manager);
    }

    private FormOptionOrderServiceImpl orderService(QuestionRevisionContractService contractService) {
        return new FormOptionOrderServiceImpl(revisions, contractService, proxy(new JdbcFixedFormRepository(named)),
                proxy(new JdbcFormOptionOrderRepository(named)), manager, metrics);
    }

    private StructuredFormMaterializer service(QuestionRevisionContractService contractService) {
        return new StructuredFormMaterializerImpl(revisions, contractService, proxy(new JdbcSectionExecutionPolicyRepository(named)),
                orderService(contractService), proxy(new JdbcStructuredFormRepository(named)), manager, metrics);
    }

    private static void seedAuthor() {
        sql.update("INSERT INTO users(user_id,username,email,password) VALUES(UUID_TO_BIN(?),?,?,?)",
                OWNER.toString(), OWNER.toString(), OWNER + "@example.invalid", "fixture");
        sql.update("INSERT INTO roles(role_name,is_default) VALUES('FORM_STRUCTURE_TEST',FALSE)");
        sql.update("""
                INSERT INTO role_permissions(role_id,permission_id)
                SELECT role_id,permission_id FROM roles JOIN permissions
                WHERE role_name='FORM_STRUCTURE_TEST' AND permission_name='QUIZ_UPDATE'
                """);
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
