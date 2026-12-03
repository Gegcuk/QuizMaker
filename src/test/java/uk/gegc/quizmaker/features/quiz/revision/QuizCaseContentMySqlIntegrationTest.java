package uk.gegc.quizmaker.features.quiz.revision;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.StatementCreatorUtils;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.documentProcess.infra.repository.JdbcDocumentTextSelection;
import uk.gegc.quizmaker.features.quiz.application.QuizCaseContentPublication;
import uk.gegc.quizmaker.features.quiz.application.QuizCaseContentReader;
import uk.gegc.quizmaker.features.quiz.application.impl.QuizCaseContentServiceImpl;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.*;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContentException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionCaseBlock;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionSection;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuestionSourceScopeRepository;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuizCaseContentRepository;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuizPublicationRepository;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuizRevisionRepository;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.*;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContentException.Reason.*;
import static uk.gegc.quizmaker.features.quiz.revision.QuizCaseContentTest.error;
import static uk.gegc.quizmaker.features.quiz.revision.QuizRevisionCasesTest.cased;
import static uk.gegc.quizmaker.features.quiz.revision.RevisionFixtures.*;

@Tag("db-serial")
class QuizCaseContentMySqlIntegrationTest {
    private static final String CATALOG = "case_text_" + UUID.randomUUID().toString().replace("-", "");
    private static final UUID QUIZ = id("authoring-quiz");
    private static final UUID OTHER = id("case-text-other");
    private static final String ANNA = "case-author-anna";
    private static final String BOB = "case-author-bob";
    private static final String AUTHOR_ROLE = "case-test-publication";
    private static final QuizRevision PREVIOUS_CASE = cased("reference-only");
    private static final QuizRevision PREVIOUS_FLAT = quiz("case-text-legacy-flat", question("case-text-legacy-flat"));

    private static JdbcTemplate admin;
    private static JdbcTemplate sql;
    private static DataSourceTransactionManager manager;
    private static SectionTestDataSource source;
    private static QuizRevisionRepository revisions;
    private static boolean created;

    private SimpleMeterRegistry metrics;
    private QuizCaseContentPublication publisher;
    private QuizCaseContentReader reader;

    @BeforeAll
    static void prepareDatabase() {
        var port = System.getenv().getOrDefault("TEST_MYSQL_PORT", "3306");
        if (!port.matches("[0-9]{1,5}")) throw new IllegalArgumentException("Invalid test MySQL port");
        var base = "jdbc:mysql://127.0.0.1:" + port + "/";
        var options = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&connectTimeout=5000&socketTimeout=30000";
        var user = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root");
        var password = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root");
        admin = new JdbcTemplate(new DriverManagerDataSource(base + options, user, password));
        admin.execute("CREATE DATABASE " + CATALOG + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        created = true;
        source = new SectionTestDataSource(new DriverManagerDataSource(base + CATALOG + options, user, password));
        sql = new JdbcTemplate(source);
        manager = new DataSourceTransactionManager(source);
        migrate("149");
        seedAuthority();
        revisions = proxy(new JdbcQuizRevisionRepository(new NamedParameterJdbcTemplate(source)));
        revisions.insert(PREVIOUS_CASE);
        revisions.insert(PREVIOUS_FLAT);
        migrate("150");
    }

    @AfterAll
    static void dropDatabase() {
        if (created) admin.execute("DROP DATABASE " + CATALOG);
    }

    @BeforeEach
    void start() {
        source.reset();
        metrics = new SimpleMeterRegistry();
        restart();
    }

    @AfterEach
    void stop() {
        source.reset();
        metrics.close();
        SecurityContextHolder.clearContext();
    }

    @Test
    void publishesBothSourcesAndKeepsPreviousRevisionAfterEditAndSourceRemoval() {
        String firstParagraph = "Premier 😀 paragraphe";
        String lastParagraph = "Dernier paragraphe";
        String text = firstParagraph + "\n\n" + "excluded ".repeat(18000) + "\n\n" + lastParagraph;
        var doc = saveDocument(OWNER, text, "NORMALIZED");
        saveParagraphs(doc, List.of(new Range(0, firstParagraph.length()),
                new Range(firstParagraph.length() + 2, text.lastIndexOf(lastParagraph) - 2),
                new Range(text.lastIndexOf(lastParagraph), text.length())));
        var paragraphs = sql.query("""
                SELECT start_offset,end_offset FROM document_nodes
                WHERE document_id=UUID_TO_BIN(?) AND type='PARAGRAPH' ORDER BY idx
                """, (rs, row) -> new Range(rs.getInt(1), rs.getInt(2)), doc.toString());
        assertThat(paragraphs).hasSize(3);
        var plain = saveDocument(OWNER, "Une deuxième source sans structure", "NORMALIZED");
        var first = fixture("first");
        var firstCommand = twoSources(first, new Direct("Written directly"),
                new Document(doc, 1, List.of(paragraphs.get(2), paragraphs.get(0))));

        var selectedDocumentStatements = new AtomicInteger();
        source.before = (statement, connection) -> {
            if (statement.contains("SELECT SUBSTRING(source.code_units")) selectedDocumentStatements.incrementAndGet();
        };
        assertThat(as(ANNA, () -> publisher.publish(firstCommand))).isEqualTo(new Receipt(first.id(), false));
        assertThat(selectedDocumentStatements).hasValue(1);
        source.reset();

        editDocument(doc, "New text");
        var later = fixture("later");
        var laterCommand = twoSources(later, new Document(doc, 2, List.of(new Range(0, 8))),
                new Document(plain, 0, List.of(new Range(0, 3))));
        assertThat(as(ANNA, () -> publisher.publish(laterCommand))).isEqualTo(new Receipt(later.id(), false));
        sql.update("DELETE FROM normalized_documents WHERE id=UUID_TO_BIN(?)", doc.toString());

        restart();
        assertThat(read(first)).containsExactlyInAnyOrderEntriesOf(Map.of(binding(first, 0), new Snapshot(1, "Written directly"),
                binding(first, 1), new Snapshot(1, lastParagraph + "\n\n" + firstParagraph)));
        assertThat(read(later)).containsExactlyInAnyOrderEntriesOf(Map.of(binding(later, 0), new Snapshot(1, "New text"),
                binding(later, 1), new Snapshot(1, "Une")));
        assertThat(as(ANNA, () -> publisher.publish(firstCommand))).isEqualTo(new Receipt(first.id(), true));
        assertThat(count("quiz_revision_case_texts", "quiz_revision_id", first.id())).isEqualTo(2);
        assertThat(metrics.find("quiz.case.content").tags("source", "mixed", "outcome", "replayed").counter()).isNotNull();

        var reordered = twoSources(first, new Direct("Written directly"),
                new Document(doc, 1, List.of(paragraphs.get(0), paragraphs.get(2))));
        error(IDENTITY_CONFLICT, () -> as(ANNA, () -> publisher.publish(reordered)));
        var changedRevision = new QuizRevision(first.id(), first.quizId(), first.ownerId(), 3, "Changed title",
                first.description(), first.createdAt(), first.items(), first.sections(), first.caseBlocks());
        var changedCommand = new Command(changedRevision, firstCommand.sourcesByCaseId());
        error(IDENTITY_CONFLICT, () -> as(ANNA, () -> publisher.publish(changedCommand)));
    }

    @Test
    void failsClosedForWrongOwnerMissingOrStaleSourceAndInvalidUnicodeRange() {
        var own = saveDocument(OWNER, "a😀b", "NORMALIZED");
        var foreign = saveDocument(OTHER, "Private to Bob", "NORMALIZED");
        var revision = fixture("denial");
        error(UNAUTHENTICATED, () -> publisher.publish(direct(revision, "Direct")));
        error(UNAVAILABLE, () -> as(BOB, () -> publisher.publish(direct(revision, "Direct"))));
        for (var unavailable : List.of(foreign, UUID.randomUUID())) {
            error(SOURCE_UNAVAILABLE, () -> as(ANNA, () -> publisher.publish(twoSources(revision, new Direct("Direct"),
                    new Document(unavailable, 0, List.of(new Range(0, 1)))))));
            assertAbsent(revision);
        }
        error(STALE_SOURCE, () -> as(ANNA, () -> publisher.publish(twoSources(revision, new Direct("Direct"),
                new Document(own, 1, List.of(new Range(1, 3)))))));
        for (var range : List.of(new Range(1, 2), new Range(2, 3), new Range(3, 5))) {
            error(INVALID_SELECTION, () -> as(ANNA, () -> publisher.publish(twoSources(revision, new Direct("Direct"),
                    new Document(own, 0, List.of(range))))));
            assertAbsent(revision);
        }
        var control = twoSources(revision, new Direct("Direct"), new Document(own, 0, List.of(new Range(1, 3))));
        assertThat(as(ANNA, () -> publisher.publish(control)).replayed()).isFalse();
        assertThat(reader.read(scope(revision), Set.of(binding(revision, 1)))).containsValue(new Snapshot(1, "😀"));
        error(CONTENT_UNAVAILABLE, () -> reader.read(new ReadScope(QUIZ, revision.id(), OTHER), bindings(revision)));
        error(CONTENT_UNAVAILABLE, () -> reader.read(new ReadScope(UUID.randomUUID(), revision.id(), OWNER), bindings(revision)));
        error(CONTENT_UNAVAILABLE, () -> reader.read(scope(revision), Set.of(
                binding(revision, 1), new Binding(binding(revision, 0).caseId(), UUID.randomUUID()))));
        assertThatThrownBy(() -> sql.update("UPDATE quiz_case_stimulus_texts SET passage='changed' WHERE stimulus_revision_id=UUID_TO_BIN(?)",
                binding(revision, 1).stimulusRevisionId().toString())).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(read(revision)).containsEntry(binding(revision, 1), new Snapshot(1, "😀"));
    }

    @Test
    void measuresSharedSourceProjectionAndRejectsActualUtf8Overflow() {
        var doc = saveDocument(OWNER, "界".repeat(12000), "NORMALIZED");
        var revision = fixture("multibyte-source-size");
        var oversized = twoSources(revision, new Direct("Direct"), new Document(doc, 0, List.of(new Range(0, 12000))));
        error(LIMIT_EXCEEDED, () -> as(ANNA, () -> publisher.publish(oversized)));
        assertAbsent(revision);

        var aggregate = fixture("multibyte-revision-size", 5);
        Map<UUID, Source> ranges = aggregate.caseBlocks().stream().collect(Collectors.toMap(RevisionCaseBlock::id,
                block -> new Document(doc, 0, List.of(new Range(0, 10000)))));
        error(LIMIT_EXCEEDED, () -> as(ANNA, () -> publisher.publish(new Command(aggregate, ranges))));
        assertAbsent(aggregate);

        var projections = new AtomicInteger();
        source.before = (statement, connection) -> {
            if (statement.contains("SELECT SUBSTRING(source.code_units")) projections.incrementAndGet();
        };
        var bounded = twoSources(revision, new Document(doc, 0, List.of(new Range(0, 1))),
                new Document(doc, 0, List.of(new Range(3, 5))));
        assertThat(as(ANNA, () -> publisher.publish(bounded)).replayed()).isFalse();
        assertThat(projections).hasValue(1);
        assertThat(read(revision)).containsEntry(binding(revision, 0), new Snapshot(1, "界"))
                .containsEntry(binding(revision, 1), new Snapshot(1, "界界"));
    }

    @Test
    void reusedStimulusIdentityKeepsItsTextAndRevisionBindingIsStillRequired() {
        var first = fixture("stimulus-original");
        as(ANNA, () -> publisher.publish(direct(first, "Frozen")));
        var firstBinding = binding(first, 0);
        var next = fixture("stimulus-reuse");
        var firstCase = next.caseBlocks().get(0);
        var reused = new RevisionCaseBlock(firstCase.id(), firstCase.schemaVersion(), firstCase.sectionId(),
                firstCase.authoredPosition(), firstBinding.stimulusRevisionId(), firstCase.atomic(), firstCase.itemIds());
        var revision = QuizRevisionCasesTest.withCases(next, next.sections(), List.of(reused, next.caseBlocks().get(1)));
        error(IDENTITY_CONFLICT, () -> as(ANNA, () -> publisher.publish(direct(revision, "Changed"))));
        assertAbsent(revision);
        as(ANNA, () -> publisher.publish(twoSources(revision, new Direct("Frozen"), new Direct("New"))));
        assertThat(read(revision)).containsEntry(binding(revision, 0), new Snapshot(1, "Frozen"));
        error(CONTENT_UNAVAILABLE, () -> reader.read(scope(revision), Set.of(firstBinding)));
        assertThat(read(first)).containsEntry(firstBinding, new Snapshot(1, "Frozen"));
    }

    @Test
    void checksCurrentPublicationPermissionOnRepeatAndDoesNotReadSourceAfterVersionDenial() {
        var doc = saveDocument(OWNER, "Source", "NORMALIZED");
        var revision = fixture("retry-permissions");
        var stale = twoSources(revision, new Direct("Direct"), new Document(doc, 1, List.of(new Range(0, 6))));
        var extractions = new AtomicInteger();
        source.before = (statement, connection) -> {
            if (statement.contains("SELECT SUBSTRING(source.code_units")) extractions.incrementAndGet();
        };
        error(STALE_SOURCE, () -> as(ANNA, () -> publisher.publish(stale)));
        assertThat(extractions).hasValue(0);
        assertAbsent(revision);

        var valid = twoSources(revision, new Direct("Direct"), new Document(doc, 0, List.of(new Range(0, 6))));
        assertThat(as(ANNA, () -> publisher.publish(valid)).replayed()).isFalse();
        sql.update("DELETE FROM user_roles WHERE user_id=UUID_TO_BIN(?)", OWNER.toString());
        try {
            error(UNAVAILABLE, () -> as(ANNA, () -> publisher.publish(valid)));
        } finally {
            grant(OWNER, AUTHOR_ROLE);
        }
        assertThat(as(ANNA, () -> publisher.publish(valid)).replayed()).isTrue();
        assertThat(extractions).hasValue(1);
    }

    @Test
    void rollsBackAfterRealWriteThenSamePublicationSucceeds() {
        var revision = fixture("rollback");
        var command = direct(revision, "Retriable");
        var reached = new AtomicBoolean();
        source.after = (statement, connection) -> {
            if (statement.startsWith("INSERT INTO quiz_revision_case_texts")) {
                reached.set(true);
                throw new SQLException("synthetic private write diagnostic", "08006");
            }
        };
        error(PERSISTENCE_UNAVAILABLE, () -> as(ANNA, () -> publisher.publish(command)));
        assertThat(reached).isTrue();
        source.reset();
        assertAbsent(revision);
        error(CONTENT_UNAVAILABLE, () -> read(revision));
        for (var binding : bindings(revision)) {
            assertThat(count("quiz_case_stimulus_texts", "stimulus_revision_id", binding.stimulusRevisionId())).isZero();
        }

        assertThat(as(ANNA, () -> publisher.publish(command)).replayed()).isFalse();
        assertThat(read(revision)).hasSize(2).containsValue(new Snapshot(1, "Retriable"));
    }

    @Test
    void concurrentVersionChangeWaitsForAuthorizedExtractionAndFirstPublicationKeepsTheReadVersion() throws Exception {
        var doc = saveDocument(OWNER, "Original", "NORMALIZED");
        var revision = fixture("locked-source");
        var command = twoSources(revision, new Direct("Direct"), new Document(doc, 0, List.of(new Range(0, 8))));
        var selectionLocked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        source.after = (statement, connection) -> {
            if (statement.startsWith("SELECT d.source_version")) {
                selectionLocked.countDown();
                try {
                    if (!release.await(20, TimeUnit.SECONDS)) throw new AssertionError("Selection barrier timed out");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
            }
        };
        var workers = Executors.newFixedThreadPool(2);
        try {
            var published = workers.submit(() -> as(ANNA, () -> publisher.publish(command)));
            assertThat(selectionLocked.await(15, TimeUnit.SECONDS)).isTrue();
            var updated = workers.submit(() -> editDocument(doc, "Edited"));
            try {
                awaitDocumentWriteBlocked();
            } finally {
                release.countDown();
            }
            assertThat(published.get(15, TimeUnit.SECONDS)).isEqualTo(new Receipt(revision.id(), false));
            assertThat(updated.get(15, TimeUnit.SECONDS)).isEqualTo(1);
        } finally {
            release.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(read(revision)).containsEntry(binding(revision, 1), new Snapshot(1, "Original"));
        var next = fixture("stale-after-source-write");
        error(STALE_SOURCE, () -> as(ANNA, () -> publisher.publish(twoSources(next, new Direct("Direct"),
                new Document(doc, 0, List.of(new Range(0, 6)))))));
        assertAbsent(next);
    }

    @Test
    void concurrentExactRepeatsCommitOnceAndResolveTheSameReceipt() throws Exception {
        var revision = fixture("concurrent-repeat");
        var command = direct(revision, "Both callers share this text");
        var start = new CyclicBarrier(2);
        var workers = Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<Receipt> publish = () -> {
                start.await(15, TimeUnit.SECONDS);
                return as(ANNA, () -> publisher.publish(command));
            };
            var a = workers.submit(publish);
            var b = workers.submit(publish);
            assertThat(List.of(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(new Receipt(revision.id(), false), new Receipt(revision.id(), true));
        } finally {
            workers.shutdownNow();
            assertThat(workers.awaitTermination(20, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(count("quiz_case_content_publications", "quiz_revision_id", revision.id())).isEqualTo(1);
        assertThat(read(revision)).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void independentQuizzesReconcileConcurrentSharedStimulusByExactText(boolean different) throws Exception {
        var first = fixture("shared-stimulus-a-" + different);
        var separate = cased("shared-stimulus-b-" + different);
        seedQuestions(separate);
        var previous = separate.caseBlocks().get(0);
        var sharedId = binding(first, 0).stimulusRevisionId();
        var shared = new RevisionCaseBlock(previous.id(), previous.schemaVersion(), previous.sectionId(),
                previous.authoredPosition(), sharedId, previous.atomic(), previous.itemIds());
        var second = independentQuiz(separate, separate.items(), List.of(shared, separate.caseBlocks().get(1)));
        var a = direct(first, "Shared passage");
        var b = direct(second, different ? "Different passage" : "Shared passage");

        var outcomes = raceAtFirstInsert(a, b, "quiz_case_stimulus_texts");
        assertRaceOutcome(a, b, outcomes, different);
        assertThat(count("quiz_case_stimulus_texts", "stimulus_revision_id", sharedId)).isEqualTo(1);
        for (int i = 0; i < outcomes.size(); i++) {
            if (outcomes.get(i) instanceof Receipt) {
                var command = List.of(a, b).get(i);
                var revision = command.revision();
                var expected = (Direct) command.sourcesByCaseId().get(binding(revision, 0).caseId());
                assertThat(read(revision)).containsEntry(binding(revision, 0), new Snapshot(1, expected.text()));
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void independentQuizzesReconcileConcurrentSharedQuestionIncludingItsOptions(boolean different) throws Exception {
        var first = fixture("shared-question-a-" + different);
        var separate = cased("shared-question-b-" + different);
        seedQuestions(separate);
        var question = first.items().get(0).question();
        var shared = different ? withDifferentOption(question) : question;
        var items = new ArrayList<>(separate.items());
        var previous = items.get(0);
        items.set(0, new QuizRevision.Item(previous.id(), previous.authoredPosition(), shared));
        var second = independentQuiz(separate, items, separate.caseBlocks());
        var a = direct(first, "First quiz");
        var b = direct(second, "Second quiz");

        var outcomes = raceAtFirstInsert(a, b, "question_revisions");
        assertRaceOutcome(a, b, outcomes, different);
        assertThat(count("question_revisions", "id", question.id())).isEqualTo(1);
        assertThat(count("question_option_revisions", "question_revision_id", question.id()))
                .isEqualTo(question.options().size());
        for (int i = 0; i < outcomes.size(); i++) {
            if (outcomes.get(i) instanceof Receipt) {
                var revision = List.of(a, b).get(i).revision();
                assertThat(revisions.findById(OWNER, revision.id())).contains(revision);
                assertThat(read(revision)).hasSize(revision.caseBlocks().size());
            }
        }
    }

    @Test
    void successfulPublicationDoesNotLogAuthorSectionTitleOrInstructionsAtJdbcTrace() {
        var fixture = fixture("section-trace");
        String title = "synthetic private section title";
        String instructions = "synthetic private section instructions";
        var sections = new ArrayList<>(fixture.sections());
        var old = sections.get(0);
        sections.set(0, new RevisionSection(old.id(), old.schemaVersion(), old.authoredPosition(),
                title, instructions, old.itemIds()));
        var revision = QuizRevisionCasesTest.withCases(fixture, sections, fixture.caseBlocks());

        try (var trace = new TraceCapture(StatementCreatorUtils.class)) {
            assertThat(as(ANNA, () -> publisher.publish(direct(revision, "Case content"))).replayed()).isFalse();
            assertThat(trace.messages()).anyMatch(message -> message.contains("Setting SQL statement parameter"));
            assertThat(trace.messages()).noneMatch(message -> message.contains(title) || message.contains(instructions));
        }
        assertThat(revisions.findById(OWNER, revision.id())).contains(revision);
    }

    @Test
    void sourceAuthorityFailureIsSanitizedBeforeTransactionTraceAndTheSameRequestCanSucceed() {
        var revision = fixture("source-authority-trace");
        var command = direct(revision, "Case content");
        String privateDiagnostic = "synthetic private source-authority diagnostic";
        var reached = new AtomicBoolean();
        source.before = (statement, connection) -> {
            if (statement.contains("LEFT JOIN question_source_authorities a")) {
                reached.set(true);
                throw new SQLException(privateDiagnostic, "08006");
            }
        };

        try (var trace = new TraceCapture(TransactionInterceptor.class)) {
            error(PERSISTENCE_UNAVAILABLE, () -> as(ANNA, () -> publisher.publish(command)));
            assertThat(reached).isTrue();
            assertThat(trace.messages()).anyMatch(message -> message.contains("JdbcQuestionSourceScopeRepository.lockSources")
                    && message.contains("after exception"));
            assertThat(trace.messages()).noneMatch(message -> message.contains(privateDiagnostic));
        } finally {
            source.reset();
        }
        assertAbsent(revision);
        assertThat(as(ANNA, () -> publisher.publish(command)).replayed()).isFalse();
        assertThat(read(revision)).hasSize(revision.caseBlocks().size());
    }

    private List<Object> raceAtFirstInsert(Command a, Command b, String table) throws Exception {
        assertThat(a.revision().quizId()).isNotEqualTo(b.revision().quizId());
        var barrier = new CyclicBarrier(2);
        Set<Thread> reached = ConcurrentHashMap.newKeySet();
        source.before = (statement, connection) -> {
            if (statement.startsWith("INSERT INTO " + table) && reached.add(Thread.currentThread())) {
                try {
                    barrier.await(45, TimeUnit.SECONDS);
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(failure);
                } catch (java.util.concurrent.BrokenBarrierException | java.util.concurrent.TimeoutException failure) {
                    throw new AssertionError("Both quiz publications must reach the shared-row insert", failure);
                }
            }
        };
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> publicationOutcome(a));
            var second = workers.submit(() -> publicationOutcome(b));
            var outcomes = List.of(first.get(60, TimeUnit.SECONDS), second.get(60, TimeUnit.SECONDS));
            assertThat(reached).hasSize(2);
            return outcomes;
        } finally {
            workers.shutdownNow();
            assertThat(workers.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
            source.reset();
        }
    }

    private Object publicationOutcome(Command command) {
        try {
            return as(ANNA, () -> publisher.publish(command));
        } catch (CaseContentException conflict) {
            return conflict.reason();
        }
    }

    private void assertRaceOutcome(Command a, Command b, List<Object> outcomes, boolean different) {
        if (different) {
            assertThat(outcomes).containsOnlyOnce(IDENTITY_CONFLICT);
        }
        for (int i = 0; i < outcomes.size(); i++) {
            var command = List.of(a, b).get(i);
            UUID revisionId = command.revision().id();
            if (different && outcomes.get(i) == IDENTITY_CONFLICT) {
                assertAbsent(command.revision());
                continue;
            }
            assertThat(outcomes.get(i)).isEqualTo(new Receipt(revisionId, false));
            assertThat(as(ANNA, () -> publisher.publish(command))).isEqualTo(new Receipt(revisionId, true));
        }
    }

    private static QuestionRevision withDifferentOption(QuestionRevision question) {
        var options = new ArrayList<>(question.options());
        var first = options.get(0);
        options.set(0, new QuestionRevision.Option(first.id(), first.sourceKey(), first.authoredPosition() + 2));
        return new QuestionRevision(question.id(), question.questionId(), question.schemaVersion(), question.type(),
                question.difficulty(), question.questionText(), question.content(), question.hint(), question.explanation(),
                question.attachmentUrl(), question.attachmentAssetId(), question.createdAt(), options);
    }

    private static QuizRevision independentQuiz(QuizRevision revision, List<QuizRevision.Item> items,
                                               List<RevisionCaseBlock> blocks) {
        UUID secondId = UUID.randomUUID();
        assertThat(sql.update("""
                INSERT INTO quizzes(quiz_id,creator_id,category_id,title,visibility,difficulty,status,
                    estimated_time_min,is_repetition_enabled,is_timer_enabled)
                SELECT UUID_TO_BIN(?),creator_id,category_id,?,visibility,difficulty,status,
                    estimated_time_min,is_repetition_enabled,is_timer_enabled
                FROM quizzes WHERE quiz_id=UUID_TO_BIN(?)
                """, secondId.toString(), "Case fixture " + secondId, QUIZ.toString())).isEqualTo(1);
        for (var item : items) {
            sql.update("INSERT INTO quiz_questions (quiz_id,question_id) VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?))",
                    secondId.toString(), item.question().questionId().toString());
        }
        return new QuizRevision(revision.id(), secondId, revision.ownerId(), revision.schemaVersion(), revision.title(),
                revision.description(), revision.createdAt(), items, revision.sections(), blocks);
    }

    private static final class TraceCapture implements AutoCloseable {
        private final Logger logger;
        private final Level previousLevel;
        private final boolean previousAdditivity;
        private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

        TraceCapture(Class<?> loggerClass) {
            logger = (Logger) LoggerFactory.getLogger(loggerClass);
            previousLevel = logger.getLevel();
            previousAdditivity = logger.isAdditive();
            logger.setLevel(Level.TRACE);
            logger.setAdditive(false);
            appender.setContext(logger.getLoggerContext());
            appender.start();
            logger.addAppender(appender);
        }

        List<String> messages() {
            return appender.list.stream().map(event -> event.getFormattedMessage() + (event.getThrowableProxy() == null
                    ? "" : ThrowableProxyUtil.asString(event.getThrowableProxy()))).toList();
        }

        @Override
        public void close() {
            logger.detachAppender(appender);
            appender.stop();
            logger.setLevel(previousLevel);
            logger.setAdditive(previousAdditivity);
        }
    }

    @Test
    void migrationPreservesLegacyCasesAndReaderLoadsOnlyRequestedContentInOneQueryPerRevision() {
        assertThat(revisions.findById(OWNER, PREVIOUS_FLAT.id())).contains(PREVIOUS_FLAT);
        assertThat(revisions.findById(OWNER, PREVIOUS_CASE.id())).contains(PREVIOUS_CASE);
        error(CONTENT_UNAVAILABLE, () -> read(PREVIOUS_CASE));
        error(IDENTITY_CONFLICT, () -> as(ANNA, () -> publisher.publish(direct(PREVIOUS_CASE, "Leave legacy intact"))));
        assertThat(count("quiz_case_content_publications", "quiz_revision_id", PREVIOUS_CASE.id())).isZero();
        assertThat(count("quiz_revision_case_texts", "quiz_revision_id", PREVIOUS_CASE.id())).isZero();

        for (int perSection : List.of(2, 12)) {
            var revisions = List.of(fixture("measured-a-" + perSection, perSection),
                    fixture("measured-b-" + perSection, perSection));
            String small = "Visible é";
            for (var revision : revisions) {
                Map<UUID, Source> passages = new HashMap<>();
                for (var block : revision.caseBlocks()) passages.put(block.id(), new Direct("hidden ".repeat(1000)));
                passages.put(binding(revision, 0).caseId(), new Direct(small));
                passages.put(binding(revision, 1).caseId(), new Direct(small));
                as(ANNA, () -> publisher.publish(new Command(revision, passages)));
            }
            source.selects.set(0);
            var read = new ArrayList<Snapshot>();
            for (var revision : revisions) read.addAll(reader.read(scope(revision),
                    Set.of(binding(revision, 0), binding(revision, 1))).values());
            assertThat(source.selects).hasValue(2);
            assertThat(read).hasSize(4).allMatch(snapshot -> snapshot.equals(new Snapshot(1, small)));
            assertThat(read.stream().mapToInt(snapshot -> snapshot.text().getBytes(StandardCharsets.UTF_8).length).sum())
                    .isEqualTo(4 * small.getBytes(StandardCharsets.UTF_8).length);
        }
    }

    private static void awaitDocumentWriteBlocked() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            if (admin.queryForObject("""
                    SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    WHERE l.OBJECT_SCHEMA=? AND l.OBJECT_NAME='normalized_documents'
                    """, Integer.class, CATALOG) > 0) return;
            Thread.sleep(25);
        }
        fail("The concurrent write never waited on the selected document");
    }

    private void restart() {
        var named = new NamedParameterJdbcTemplate(source);
        var service = new QuizCaseContentServiceImpl(proxy(new JdbcQuizPublicationRepository(named)),
                proxy(new JdbcQuestionSourceScopeRepository(named)), proxy(new JdbcQuizRevisionRepository(named)),
                proxy(new JdbcQuizCaseContentRepository(named)), proxy(new JdbcDocumentTextSelection(named)), metrics,
                manager, java.time.Clock.systemUTC());
        publisher = service;
        reader = service;
    }

    private static void migrate(String version) {
        Flyway.configure().dataSource(source).locations("classpath:db/migration").target(version).load().migrate();
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(T target) {
        var proxy = new ProxyFactory(target);
        proxy.addAdvice(new TransactionInterceptor(manager, new AnnotationTransactionAttributeSource()));
        return (T) proxy.getProxy();
    }

    private static QuizRevision fixture(String key) {
        return fixture(key, 1);
    }

    private static QuizRevision fixture(String key, int blocks) {
        var revision = cased(key, blocks);
        seedQuestions(revision);
        return revision;
    }

    private static void seedAuthority() {
        for (var user : Map.of(OWNER, ANNA, OTHER, BOB).entrySet()) {
            sql.update("INSERT INTO users(user_id,username,email,password) VALUES(UUID_TO_BIN(?),?,?,'fixture-only')",
                    user.getKey().toString(), user.getValue(), user.getValue() + "@example.invalid");
        }
        sql.update("INSERT INTO roles(role_name,is_default) VALUES(?,FALSE)", AUTHOR_ROLE);
        sql.update("""
                INSERT INTO role_permissions(role_id,permission_id)
                SELECT role_id,permission_id FROM roles CROSS JOIN permissions WHERE role_name=? AND permission_name='QUIZ_UPDATE'
                """, AUTHOR_ROLE);
        grant(OWNER, AUTHOR_ROLE);
        grant(OTHER, AUTHOR_ROLE);
        sql.update("""
                INSERT INTO quizzes(quiz_id,creator_id,category_id,title,visibility,difficulty,status,
                    estimated_time_min,is_repetition_enabled,is_timer_enabled)
                SELECT UUID_TO_BIN(?),UUID_TO_BIN(?),category_id,'Case fixture','PRIVATE','EASY','DRAFT',1,FALSE,FALSE
                FROM categories LIMIT 1
                """, QUIZ.toString(), OWNER.toString());
        seedQuestions(PREVIOUS_CASE);
    }

    private static void grant(UUID user, String role) {
        sql.update("INSERT INTO user_roles(user_id,role_id) SELECT UUID_TO_BIN(?),role_id FROM roles WHERE role_name=?",
                user.toString(), role);
    }

    private static void seedQuestions(QuizRevision revision) {
        for (var item : revision.items()) {
            var question = item.question();
            sql.update("""
                    INSERT INTO questions(id,type,difficulty,question,content,source_owner_id)
                    VALUES(UUID_TO_BIN(?),?,?,?,?,UUID_TO_BIN(?))
                    """, question.questionId().toString(), question.type().name(), question.difficulty().name(),
                    question.questionText(), question.content(), OWNER.toString());
            sql.update("INSERT INTO question_source_authorities (question_id,owner_id) VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?))",
                    question.questionId().toString(), OWNER.toString());
            sql.update("INSERT INTO quiz_questions (quiz_id,question_id) VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?))",
                    QUIZ.toString(), question.questionId().toString());
        }
    }

    private static UUID saveDocument(UUID owner, String text, String status) {
        var id = UUID.randomUUID();
        sql.update("""
                INSERT INTO normalized_documents(id,owner_id,source,normalized_text,char_count,status,created_at,updated_at)
                VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?),'TEXT',?,?,?,UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, id.toString(), owner.toString(), text, text.length(), status);
        return id;
    }

    private static void saveParagraphs(UUID documentId, List<Range> paragraphs) {
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            for (int i = 0; i < paragraphs.size(); i++) {
                var range = paragraphs.get(i);
                sql.update("""
                        INSERT INTO document_nodes(id,document_id,idx,type,start_offset,end_offset,depth)
                        VALUES(UUID_TO_BIN(UUID()),UUID_TO_BIN(?),?,'PARAGRAPH',?,?,0)
                        """, documentId.toString(), i, range.start(), range.end());
            }
            sql.update("""
                    UPDATE normalized_documents SET status='STRUCTURED',source_version=source_version+1
                    WHERE id=UUID_TO_BIN(?)
                    """, documentId.toString());
        });
    }

    private static int editDocument(UUID id, String text) {
        return new TransactionTemplate(manager).execute(status -> {
            int updated = sql.update("""
                    UPDATE normalized_documents SET normalized_text=?,char_count=?,source_version=source_version+1,
                        status='NORMALIZED'
                    WHERE id=UUID_TO_BIN(?)
                    """, text, text.length(), id.toString());
            sql.update("DELETE FROM document_nodes WHERE document_id=UUID_TO_BIN(?)", id.toString());
            return updated;
        });
    }

    private static <T> T as(String username, Supplier<T> operation) {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(username, "", List.of()));
        try {
            return operation.get();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static Command direct(QuizRevision revision, String text) {
        return new Command(revision, revision.caseBlocks().stream().collect(Collectors.toMap(
                RevisionCaseBlock::id, block -> new Direct(text))));
    }

    private static Command twoSources(QuizRevision revision, Source first, Source second) {
        return new Command(revision, Map.of(binding(revision, 0).caseId(), first, binding(revision, 1).caseId(), second));
    }

    private static Binding binding(QuizRevision revision, int index) {
        var block = revision.caseBlocks().get(index);
        return new Binding(block.id(), block.stimulusRevisionId());
    }

    private static Set<Binding> bindings(QuizRevision revision) {
        return revision.caseBlocks().stream().map(block -> new Binding(block.id(), block.stimulusRevisionId()))
                .collect(Collectors.toSet());
    }

    private static ReadScope scope(QuizRevision revision) {
        return new ReadScope(revision.quizId(), revision.id(), revision.ownerId());
    }

    private Map<Binding, Snapshot> read(QuizRevision revision) {
        return reader.read(scope(revision), bindings(revision));
    }

    private static int count(String table, String idColumn, UUID id) {
        return sql.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + idColumn + "=UUID_TO_BIN(?)",
                Integer.class, id.toString());
    }

    private static void assertAbsent(QuizRevision revision) {
        assertThat(count("quiz_revisions", "id", revision.id())).isZero();
        assertThat(count("quiz_case_content_publications", "quiz_revision_id", revision.id())).isZero();
        assertThat(count("quiz_revision_case_texts", "quiz_revision_id", revision.id())).isZero();
    }
}
