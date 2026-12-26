package uk.gegc.quizmaker.features.quiz.application.imports;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.Session;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.BaseIntegrationTest;
import uk.gegc.quizmaker.features.category.domain.model.Category;
import uk.gegc.quizmaker.features.category.domain.repository.CategoryRepository;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.Question;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.api.dto.imports.ImportSummaryDto;
import uk.gegc.quizmaker.features.quiz.api.dto.imports.QuestionImportDto;
import uk.gegc.quizmaker.features.quiz.api.dto.imports.QuizImportDto;
import uk.gegc.quizmaker.features.quiz.domain.model.ExportFormat;
import uk.gegc.quizmaker.features.quiz.domain.model.Quiz;
import uk.gegc.quizmaker.features.quiz.domain.model.QuizImportOptions;
import uk.gegc.quizmaker.features.quiz.domain.model.UpsertStrategy;
import uk.gegc.quizmaker.features.quiz.domain.model.Visibility;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRepository;
import uk.gegc.quizmaker.features.quiz.infra.mapping.QuizImportAssembler;
import uk.gegc.quizmaker.features.tag.domain.model.Tag;
import uk.gegc.quizmaker.features.tag.domain.repository.TagRepository;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import uk.gegc.quizmaker.features.user.domain.model.Role;
import uk.gegc.quizmaker.features.user.domain.repository.PermissionRepository;
import uk.gegc.quizmaker.features.user.domain.repository.RoleRepository;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;

import javax.sql.DataSource;
import java.io.ByteArrayInputStream;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import(QuizImportReferenceCacheIntegrationTest.Configuration.class)
@TestPropertySource(properties = {
        "spring.jpa.properties.hibernate.jdbc.batch_size=1",
        "spring.jpa.properties.hibernate.order_inserts=false",
        "spring.jpa.properties.hibernate.order_updates=false"
})
class QuizImportReferenceCacheIntegrationTest extends BaseIntegrationTest {
    @Autowired private QuizImportService importService;
    @Autowired private ReferenceResolutionService references;
    @Autowired private CategoryRepository categories;
    @Autowired private TagRepository tags;
    @Autowired private QuizRepository quizzes;
    @Autowired private UserRepository users;
    @Autowired private PermissionRepository permissions;
    @Autowired private RoleRepository roles;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ReferenceSql sql;
    @Autowired private ImportJdbcObserver jdbcObserver;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private EntityManagerFactory entityManagers;
    @MockitoSpyBean private QuizImportAssembler assembler;

    @TestConfiguration(proxyBeanMethods = false)
    static class Configuration {
        @Bean
        static ImportJdbcObserver importJdbcObserver() {
            return new ImportJdbcObserver();
        }

        @Bean
        static BeanPostProcessor importJdbcObservation(ImportJdbcObserver observer) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    return name.equals("dataSource") && bean instanceof DataSource source ? observer.observe(source) : bean;
                }
            };
        }

        @Bean
        ReferenceSql referenceSql() {
            return new ReferenceSql();
        }

        @Bean
        HibernatePropertiesCustomizer referenceInspector(ReferenceSql sql) {
            return properties -> properties.put("hibernate.session_factory.statement_inspector", sql);
        }
    }

    @ParameterizedTest(name = "{0} quizzes with {1} questions each")
    @CsvSource({"1,3", "1,50", "3,50"})
    void importJdbcExecutionsAndCommittedRows(int quizCount, int questionCount) throws Exception {
        User importer = actor();
        String category = uniqueName();
        String reusedTag = uniqueName();
        saveReferences(category, reusedTag);
        List<QuizImportDto> input = IntStream.range(0, quizCount)
                .mapToObj(index -> measuredQuiz(category, reusedTag, "quiz-" + index, questionCount))
                .toList();

        try (var measurement = jdbcObserver.measure()) {
            var result = run(importer, input, false, true, UpsertStrategy.CREATE_ONLY);
            measurement.report("create " + quizCount + "x" + questionCount);
            assertThat(result.errors()).isEmpty();
            assertThat(result.created()).isEqualTo(quizCount);
            assertThat(measurement.committedWrites).isEqualTo(quizCount);
            assertThat(measurement.writes("insert quizzes")).isEqualTo(quizCount);
            assertThat(measurement.writes("insert questions")).isEqualTo(quizCount * questionCount);
            assertThat(measurement.writes("insert question_source_authorities")).isEqualTo(quizCount * questionCount);
            assertThat(measurement.writes("insert quiz_questions")).isEqualTo(quizCount * questionCount);
            assertThat(measurement.writes("insert tags")).isEqualTo(quizCount * 2);
            assertThat(measurement.writes("insert quiz_tags")).isEqualTo(quizCount * 3);
            assertThat(measurement.batches).isEmpty();
            assertThat(measurement.reads.get("categories")).isEqualTo(1);
            assertThat(measurement.reads.get("tags")).isEqualTo(quizCount + 1);
            assertThat(measurement.reads.get("question_content_projection")).isEqualTo(quizCount);
        }

        List<QuizImportDto> update = assertCommittedAndBuildUpdate(importer, input);
        try (var measurement = jdbcObserver.measure()) {
            var result = run(importer, update, false, true, UpsertStrategy.UPSERT_BY_ID);
            measurement.report("update " + quizCount + "x" + questionCount);
            assertThat(result.errors()).isEmpty();
            assertThat(result.updated()).isEqualTo(quizCount);
            assertThat(measurement.committedWrites).isEqualTo(quizCount);
            assertThat(measurement.writes("update quizzes")).isEqualTo(quizCount);
            assertThat(measurement.writes("update questions")).isEqualTo(quizCount * questionCount);
            assertThat(measurement.writes("insert questions")).isZero();
            assertThat(measurement.writes("insert tags")).isEqualTo(quizCount * 2);
            if (questionCount == 50) {
                assertThat(measurement.writeExecutions())
                        .as("JDBC write executions for the %s x 50-question fixture", quizCount)
                        .isLessThanOrEqualTo(12 * quizCount);
            }
            assertThat(measurement.reads.get("categories")).isEqualTo(1);
            assertThat(measurement.reads.get("tags")).isEqualTo(quizCount + 1);
            assertThat(measurement.reads.get("questions")).isLessThanOrEqualTo(quizCount);
            assertThat(measurement.reads.get("quiz_questions")).isEqualTo(2 * quizCount);
            assertThat(measurement.reads.get("quizzes")).isEqualTo(2 * quizCount);
        }
        assertCommittedAndBuildUpdate(importer, update);

        try (var measurement = jdbcObserver.measure()) {
            var result = run(importer, update, true, true, UpsertStrategy.UPSERT_BY_ID);
            assertThat(result.errors()).isEmpty();
            assertThat(measurement.reads.get("question_content_projection")).isEqualTo(quizCount);
            assertThat(measurement.singles).isEmpty();
            assertThat(measurement.batches).isEmpty();
            assertThat(measurement.committedWrites).isZero();
        }
        assertCommittedAndBuildUpdate(importer, update);
    }

    @Test
    void overlappingQuizImportsCommitWhileAnUnrelatedImportCanProceed() throws Exception {
        var importer = mvcAuthor();
        var originals = importFixtures(importer, 3);
        var pair = originals.subList(0, 2).stream().sorted(Comparator.comparing(quiz -> quiz.id().toString())).toList();
        var shared = pair.get(0).questions().get(0).id();
        jdbcTemplate.update("UPDATE questions SET difficulty='HARD', difficulty_scale_version='difficulty-scale/v1', "
                + "difficulty_grade=5 WHERE id=?", uuidBytes(shared));
        jdbcTemplate.update("DELETE FROM quiz_questions WHERE quiz_id=?", uuidBytes(pair.get(1).id()));
        jdbcTemplate.update("INSERT INTO quiz_questions(quiz_id,question_id) VALUES (?,?)",
                uuidBytes(pair.get(1).id()), uuidBytes(shared));
        var first = editQuiz(pair.get(1), shared, Difficulty.HARD, "First");
        var second = editQuiz(pair.get(0), shared, Difficulty.HARD, "Second");
        var independent = editQuiz(originals.get(2), originals.get(2).questions().get(0).id(), Difficulty.EASY, "Independent");
        var firstThread = new AtomicReference<Thread>();
        var firstConnection = new AtomicReference<Long>();
        var lockedQuestion = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        sql.observer = statement -> {
            if (Thread.currentThread() == firstThread.get() && statement.contains(" from quiz_questions ")
                    && statement.endsWith("for share")) {
                firstConnection.set(jdbcTemplate.queryForObject("SELECT CONNECTION_ID()", Long.class));
                lockedQuestion.countDown();
                awaitImport(release);
            }
        };
        var executor = Executors.newFixedThreadPool(3);
        try {
            var held = executor.submit(() -> {
                firstThread.set(Thread.currentThread());
                return importThroughMvc(importer, first);
            });
            awaitImport(lockedQuestion);
            var waiting = executor.submit(() -> importThroughMvc(importer, second));
            awaitQuizLockWait(firstConnection.get());
            assertSuccessful(executor.submit(() -> importThroughMvc(importer, independent)).get(15, TimeUnit.SECONDS));
            assertThat(quizzes.findById(independent.id()).orElseThrow().getTitle()).isEqualTo(independent.title());
            assertThat(quizzes.findById(first.id()).orElseThrow().getTitle()).isEqualTo(pair.get(1).title());
            release.countDown();
            assertSuccessful(held.get(15, TimeUnit.SECONDS));
            assertSuccessful(waiting.get(15, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            sql.observer = ignored -> {};
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
        for (var edit : List.of(first, second)) {
            var saved = quizzes.findByIdWithTagsAndQuestions(edit.id()).orElseThrow();
            assertThat(saved.getTitle()).isEqualTo(edit.title());
            assertThat(saved.getQuestions()).singleElement().satisfies(question -> {
                assertThat(question.getId()).isEqualTo(shared);
                assertThat(question.recordedDifficulty().grade()).isEqualTo(5);
                assertThat(question.getQuestionText()).isEqualTo(second.questions().get(0).questionText());
            });
        }
    }

    @Test
    void independentImportsCanAttachTheirFirstQuestionConcurrently() throws Exception {
        var firstAuthor = mvcAuthor();
        var secondAuthor = mvcAuthor();
        var firstQuiz = importFixtures(firstAuthor, 1).get(0);
        var secondQuiz = importFixtures(secondAuthor, 1).get(0);
        // Consecutive missing keys fall in the same quiz_questions index gap regardless of other fixtures.
        var firstQuestion = UUID.fromString("00000000-0000-4000-8000-000000001067");
        var secondQuestion = UUID.fromString("00000000-0000-4000-8000-000000001068");
        saveDetachedQuestion(firstAuthor, firstQuiz.questions().get(0), firstQuestion);
        saveDetachedQuestion(secondAuthor, secondQuiz.questions().get(0), secondQuestion);
        var first = editQuiz(firstQuiz, firstQuestion, Difficulty.HARD, "First attachment");
        var second = editQuiz(secondQuiz, secondQuestion, Difficulty.HARD, "Second attachment");

        var attaching = new CountDownLatch(2);
        sql.observer = statement -> {
            // Both imports must finish the locking read of existing links before either inserts.
            if (statement.startsWith("insert into quiz_questions ")) {
                attaching.countDown();
                awaitImport(attaching);
            }
        };
        var executor = Executors.newFixedThreadPool(2);
        try {
            var firstImport = executor.submit(() -> importThroughMvc(firstAuthor, first));
            var secondImport = executor.submit(() -> importThroughMvc(secondAuthor, second));
            var firstResult = firstImport.get(30, TimeUnit.SECONDS);
            var secondResult = secondImport.get(30, TimeUnit.SECONDS);
            assertThat(attaching.getCount()).isZero();
            assertSuccessful(firstResult);
            assertSuccessful(secondResult);
        } finally {
            sql.observer = ignored -> {};
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }

        for (var edit : List.of(first, second)) {
            var saved = quizzes.findByIdWithTagsAndQuestions(edit.id()).orElseThrow();
            assertThat(saved.getTitle()).isEqualTo(edit.title());
            assertThat(saved.getQuestions()).singleElement().satisfies(question -> {
                assertThat(question.getId()).isEqualTo(edit.questions().get(0).id());
                assertThat(question.getQuestionText()).isEqualTo(edit.questions().get(0).questionText());
                assertThat(question.getSourceOwnerId()).isEqualTo(saved.getCreator().getId());
                assertThat(question.recordedDifficulty().grade()).isEqualTo(5);
            });
        }
    }

    private void saveDetachedQuestion(User owner, QuestionImportDto source, UUID id) {
        assertThat(jdbcTemplate.update("""
                INSERT INTO questions (id,type,difficulty,difficulty_scale_version,difficulty_grade,
                                      question,content,source_owner_id,created_at,updated_at,is_deleted)
                SELECT ?,type,'HARD','difficulty-scale/v1',5,question,content,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,FALSE
                FROM questions WHERE id=?
                """, uuidBytes(id), uuidBytes(owner.getId()), uuidBytes(source.id()))).isEqualTo(1);
        jdbcTemplate.update("INSERT INTO question_source_authorities (question_id,owner_id) VALUES (?,?)",
                uuidBytes(id), uuidBytes(owner.getId()));
    }

    @Test
    void importRechecksLinksAfterLockingTheQuestion() throws Exception {
        var importer = mvcAuthor();
        var source = importFixtures(importer, 1).get(0);
        var foreign = importFixtures(actor(), 1).get(0);
        var id = source.questions().get(0).id();
        var beforeQuestionLock = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        sql.observer = statement -> {
            if (statement.contains(" from questions q left join question_source_authorities ")
                    && statement.endsWith("for update")) {
                beforeQuestionLock.countDown();
                awaitImport(release);
            }
        };
        var executor = Executors.newSingleThreadExecutor();
        try {
            var edit = executor.submit(() -> importThroughMvc(importer, editQuiz(source, id, Difficulty.HARD, "Denied")));
            awaitImport(beforeQuestionLock);
            jdbcTemplate.update("INSERT INTO quiz_questions(quiz_id,question_id) VALUES (?,?)",
                    uuidBytes(foreign.id()), uuidBytes(id));
            release.countDown();
            var result = edit.get(15, TimeUnit.SECONDS);
            assertThat(result.updated()).isZero();
            assertThat(result.errors()).singleElement().extracting(error -> error.code()).isEqualTo("ImportConflict");
            var saved = quizzes.findByIdWithTagsAndQuestions(source.id()).orElseThrow();
            assertThat(saved.getTitle()).isEqualTo(source.title());
            assertThat(saved.getQuestions()).singleElement().satisfies(question -> {
                assertThat(question.getId()).isEqualTo(id);
                assertThat(question.getDifficulty()).isEqualTo(Difficulty.EASY);
            });
        } finally {
            release.countDown();
            sql.observer = ignored -> {};
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void importConflictResponseHidesDatabaseDiagnostics() throws Exception {
        var importer = mvcAuthor();
        var original = importFixtures(importer, 1).get(0);
        var attempted = new CountDownLatch(1);
        sql.observer = statement -> {
            if (statement.contains(" from questions q left join question_source_authorities ")
                    && statement.endsWith("for update")) {
                attempted.countDown();
                throw new CannotAcquireLockException("private diagnostic: SELECT from internal_import_table",
                        new SQLException("private JDBC details", "40001", 1213));
            }
        };
        try {
            var result = importThroughMvc(importer, editQuiz(original, original.questions().get(0).id(), Difficulty.EASY, "Retry"));
            assertThat(attempted.getCount()).isZero();
            assertThat(result.updated()).isZero();
            assertThat(result.errors()).singleElement().satisfies(error -> {
                assertThat(error.code()).isEqualTo("ImportConflict");
                assertThat(error.message()).isEqualTo("Quiz data changed or is busy. Reload the quiz before retrying the import.");
            });
        } finally {
            sql.observer = ignored -> {};
        }
        var persisted = quizzes.findByIdWithTagsAndQuestions(original.id()).orElseThrow();
        assertThat(persisted.getTitle()).isEqualTo(original.title());
    }

    private List<QuizImportDto> importFixtures(User importer, int count) throws Exception {
        String category = uniqueName();
        String tag = uniqueName();
        saveReferences(category, tag);
        var originals = IntStream.range(0, count)
                .mapToObj(i -> measuredQuiz(category, "Concurrency quiz " + i, 1, List.of(tag))).toList();
        assertThat(run(importer, originals, false, false, UpsertStrategy.CREATE_ONLY).created()).isEqualTo(count);
        return assertCommittedAndBuildUpdate(importer, originals);
    }

    private User mvcAuthor() {
        var actor = actor();
        var permission = permissions.findByPermissionName(PermissionName.QUIZ_CREATE.name()).orElseThrow();
        var role = roles.save(Role.builder().roleName("ROLE_" + uniqueName()).permissions(Set.of(permission)).build());
        actor.setRoles(Set.of(role));
        actor.setActive(true);
        return users.saveAndFlush(actor);
    }

    private QuizImportDto editQuiz(QuizImportDto quiz, UUID questionId, Difficulty difficulty, String suffix) {
        var current = quiz.questions().get(0);
        var edit = new QuestionImportDto(questionId, current.type(), difficulty,
                "Updated question " + suffix, current.content(), null, null, null);
        return new QuizImportDto(1, quiz.id(), quiz.title() + " " + suffix, quiz.description(),
                Visibility.PRIVATE, quiz.difficulty(), 10, List.of(quiz.tags().get(0)), quiz.category(), null,
                List.of(edit), null, null);
    }

    private ImportSummaryDto importThroughMvc(User actor, QuizImportDto quiz) throws Exception {
        var file = new MockMultipartFile("file", "quiz.json", "application/json", objectMapper.writeValueAsBytes(List.of(quiz)));
        var response = mockMvc.perform(multipart("/api/v1/quizzes/import").file(file).param("format", "JSON_EDITABLE")
                        .param("strategy", "UPSERT_BY_ID").with(user(actor.getUsername())))
                .andExpect(status().isOk()).andReturn().getResponse();
        return objectMapper.readValue(response.getContentAsByteArray(), ImportSummaryDto.class);
    }

    private static void assertSuccessful(ImportSummaryDto summary) {
        assertThat(summary.errors()).isEmpty();
        assertThat(summary.updated()).isEqualTo(1);
    }

    private static void awaitImport(CountDownLatch latch) {
        try {
            assertThat(latch.await(20, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private void awaitQuizLockWait(long holder) throws InterruptedException {
        String port = System.getenv().getOrDefault("TEST_MYSQL_PORT", "3306");
        var admin = new JdbcTemplate(new DriverManagerDataSource("jdbc:mysql://127.0.0.1:" + port
                + "/?useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=5000",
                System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root"),
                System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root")));
        for (int attempt = 0; attempt < 200; attempt++) {
            if (Boolean.TRUE.equals(admin.queryForObject("""
                    SELECT EXISTS (
                        SELECT 1 FROM performance_schema.data_lock_waits w
                        JOIN performance_schema.threads t ON t.THREAD_ID=w.BLOCKING_THREAD_ID
                        JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                        WHERE t.PROCESSLIST_ID=? AND l.OBJECT_NAME='quizzes')
                    """, Boolean.class, holder))) return;
            Thread.sleep(25);
        }
        throw new AssertionError("The overlapping import did not reach the held quiz locks");
    }

    @Test
    void middleItemRollsBackAfterWritingLinksAndLaterItemReusesReferences() throws Exception {
        User importer = actor();
        String category = uniqueName();
        String reusedTag = uniqueName();
        String retryTag = uniqueName();
        String failedTag = uniqueName();
        saveReferences(category, reusedTag);
        var first = measuredQuiz(category, reusedTag, "first-" + category, 50);
        var middle = measuredQuiz(category, "middle-" + category, 50,
                List.of(reusedTag, retryTag, failedTag));
        var last = measuredQuiz(category, "last-" + category, 50,
                List.of(reusedTag, retryTag));

        try (var measurement = jdbcObserver.measure("insert quiz_questions")) {
            var result = run(importer, List.of(first, middle, last), false, true, UpsertStrategy.CREATE_ONLY);
            assertThat(measurement.faultReachedAfterRows).isEqualTo(1);
            assertThat(measurement.committedWrites).isEqualTo(2);
            assertThat(measurement.rolledBackWrites).isEqualTo(1);
            assertThat(result.created()).isEqualTo(2);
            assertThat(result.failed()).isEqualTo(1);
            assertThat(result.errors()).singleElement().satisfies(error -> {
                assertThat(error.index()).isEqualTo(1);
                assertThat(error.code()).isEqualTo("DataIntegrityViolationException");
                assertThat(error.message()).isEqualTo("The imported quiz conflicts with stored data.");
            });
        }

        assertCommittedAndBuildUpdate(importer, List.of(first, last));
        assertThat(tags.findByNameInIgnoreCase(List.of(retryTag, failedTag))).extracting(Tag::getName).containsExactly(retryTag);
        assertThat(jdbcTemplate.queryForObject("select count(*) from questions where source_owner_id = ?",
                Long.class, uuidBytes(importer.getId()))).isEqualTo(100L);
        assertThat(jdbcTemplate.queryForObject("select count(*) from question_source_authorities where owner_id = ?",
                Long.class, uuidBytes(importer.getId()))).isEqualTo(100L);
    }

    @Test
    void partialBatchFailureRollsBackMiddleUpdateAndRestoresRequestSession() throws Exception {
        User importer = actor();
        String category = uniqueName();
        String reusedTag = uniqueName();
        saveReferences(category, reusedTag);
        List<QuizImportDto> originals = IntStream.range(0, 3)
                .mapToObj(index -> measuredQuiz(category, reusedTag, "update-batch-" + index, 50))
                .toList();
        assertThat(run(importer, originals, false, true, UpsertStrategy.CREATE_ONLY).created()).isEqualTo(3);
        var updates = assertCommittedAndBuildUpdate(importer, originals);

        // Model Open EntityManager in View while each item still owns its transaction.
        var requestEntityManager = entityManagers.createEntityManager();
        TransactionSynchronizationManager.bindResource(entityManagers, new EntityManagerHolder(requestEntityManager));
        try (var measurement = jdbcObserver.measure("update questions")) {
            var result = run(importer, updates, false, true, UpsertStrategy.UPSERT_BY_ID);
            assertThat(measurement.faultReachedAfterRows).isEqualTo(20);
            assertThat(measurement.batches.get("update questions")).anySatisfy(length -> assertThat(length).isEqualTo(20));
            assertThat(measurement.committedWrites).isEqualTo(2);
            assertThat(measurement.rolledBackWrites).isEqualTo(1);
            assertThat(result.updated()).isEqualTo(2);
            assertThat(result.failed()).isEqualTo(1);
            assertThat(result.errors()).singleElement().satisfies(error -> {
                assertThat(error.index()).isEqualTo(1);
                assertThat(error.code()).isEqualTo("DataIntegrityViolationException");
            });
            assertThat(requestEntityManager.unwrap(Session.class).getJdbcBatchSize()).isNull();
        } finally {
            TransactionSynchronizationManager.unbindResource(entityManagers);
            requestEntityManager.close();
        }
        assertCommittedAndBuildUpdate(importer, List.of(updates.get(0), originals.get(1), updates.get(2)));
        assertThat(tags.findByNameInIgnoreCase(updates.get(1).tags().subList(1, 3))).isEmpty();
    }

    @Test
    void replacingAQuestionWhileUpdatingOtherQuestionsUsesTheOriginalWritePath() throws Exception {
        User importer = actor();
        String category = uniqueName();
        String reusedTag = uniqueName();
        saveReferences(category, reusedTag);
        var original = measuredQuiz(category, reusedTag, "Mixed question update", 3);
        assertThat(run(importer, List.of(original), false, true, UpsertStrategy.CREATE_ONLY).created()).isEqualTo(1);
        var existing = assertCommittedAndBuildUpdate(importer, List.of(original)).get(0);
        var questions = new ArrayList<>(existing.questions());
        var replaced = questions.remove(2);
        questions.add(new QuestionImportDto(null, QuestionType.MCQ_SINGLE, Difficulty.EASY, "Replacement question",
                replaced.content(), null, null, null));
        var update = new QuizImportDto(1, existing.id(), existing.title(), existing.description(), existing.visibility(),
                existing.difficulty(), existing.estimatedTime(), existing.tags(), existing.category(), null, questions, null, null);

        try (var measurement = jdbcObserver.measure()) {
            var result = run(importer, List.of(update), false, true, UpsertStrategy.UPSERT_BY_ID);
            assertThat(result.errors()).isEmpty();
            assertThat(result.updated()).isEqualTo(1);
            assertThat(measurement.writes("update questions")).isEqualTo(2);
            assertThat(measurement.writes("insert questions")).isEqualTo(1);
            assertThat(measurement.batches).isEmpty();
        }
        assertCommittedAndBuildUpdate(importer, List.of(update));
    }

    private void saveReferences(String categoryName, String tagName) {
        Category category = new Category();
        category.setName(categoryName);
        categories.saveAndFlush(category);
        Tag tag = new Tag();
        tag.setName(tagName);
        tags.saveAndFlush(tag);
    }

    private QuizImportDto measuredQuiz(String category, String reusedTag, String title, int questionCount) {
        return measuredQuiz(category, title, questionCount, List.of(reusedTag, uniqueName(), uniqueName()));
    }

    private QuizImportDto measuredQuiz(String category, String title, int questionCount, List<String> tagNames) {
        var content = objectMapper.createObjectNode();
        var options = content.putArray("options");
        options.addObject().put("id", "1").put("text", "Correct option").put("correct", true);
        options.addObject().put("id", "2").put("text", "Other option").put("correct", false);
        var questions = IntStream.range(0, questionCount).mapToObj(index -> new QuestionImportDto(null,
                QuestionType.MCQ_SINGLE, Difficulty.EASY, title + " question " + index, content, null, null, null))
                .toList();
        return new QuizImportDto(1, null, title, "Imported quiz", Visibility.PRIVATE, Difficulty.EASY,
                10, tagNames, category, null, questions, null, null);
    }

    private List<QuizImportDto> assertCommittedAndBuildUpdate(User importer, List<QuizImportDto> expected) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            var saved = quizzes.findByCreatorId(importer.getId());
            assertThat(saved).extracting(Quiz::getTitle)
                    .containsExactlyInAnyOrderElementsOf(expected.stream().map(QuizImportDto::title).toList());
            return expected.stream().map(dto -> {
                var summary = saved.stream().filter(quiz -> quiz.getTitle().equals(dto.title())).findFirst().orElseThrow();
                var quiz = quizzes.findByIdWithTagsAndQuestions(summary.getId()).orElseThrow();
                if (dto.id() != null) assertThat(quiz.getId()).isEqualTo(dto.id());
                assertThat(quiz.getDescription()).isEqualTo(dto.description());
                assertThat(quiz.getCategory().getName()).isEqualTo(dto.category());
                assertThat(quiz.getVisibility()).isEqualTo(dto.visibility());
                assertThat(quiz.getTags()).extracting(Tag::getName).containsExactlyInAnyOrderElementsOf(dto.tags());
                var order = Comparator.comparing(Question::getQuestionText);
                var questions = quiz.getQuestions().stream().sorted(order).toList();
                var expectedQuestions = dto.questions().stream().sorted(Comparator.comparing(QuestionImportDto::questionText)).toList();
                assertThat(questions).extracting(Question::getQuestionText)
                        .containsExactlyElementsOf(expectedQuestions.stream().map(QuestionImportDto::questionText).toList());
                var updated = IntStream.range(0, questions.size()).mapToObj(index -> {
                    Question question = questions.get(index);
                    QuestionImportDto expectedQuestion = expectedQuestions.get(index);
                    if (expectedQuestion.id() != null) assertThat(question.getId()).isEqualTo(expectedQuestion.id());
                    assertThat(question.getSourceOwnerId()).isEqualTo(importer.getId());
                    assertThat(question.getType()).isEqualTo(expectedQuestion.type());
                    assertThat(question.getDifficulty()).isEqualTo(expectedQuestion.difficulty());
                    assertThat(readJson(question.getContent())).isEqualTo(expectedQuestion.content());
                    return new QuestionImportDto(question.getId(), question.getType(), Difficulty.MEDIUM,
                            question.getQuestionText() + " updated", expectedQuestion.content(), null, null, null);
                }).toList();
                return new QuizImportDto(1, quiz.getId(), quiz.getTitle(), "Updated quiz", quiz.getVisibility(),
                        quiz.getDifficulty(), quiz.getEstimatedTime(), List.of(dto.tags().get(0), uniqueName(), uniqueName()),
                        dto.category(), null, updated, null, null);
            }).toList();
        });
    }

    private JsonNode readJson(String content) {
        try {
            return objectMapper.readTree(content);
        } catch (JsonProcessingException failure) {
            throw new AssertionError("Stored question content is not JSON", failure);
        }
    }

    static class ReferenceSql implements StatementInspector {
        private final List<String> statements = new CopyOnWriteArrayList<>();
        private volatile Consumer<String> observer = ignored -> {};

        @Override
        public String inspect(String statement) {
            String normalized = statement.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
            observer.accept(normalized);
            if (normalized.startsWith("select ")
                    && (normalized.contains(" from categories ") || normalized.contains(" from tags "))) {
                statements.add(normalized);
            }
            return statement;
        }

        void clear() {
            statements.clear();
        }

        void assertBatches(int perType) {
            assertThat(statements).filteredOn(s -> s.contains(" from categories ")).hasSize(perType);
            assertThat(statements).filteredOn(s -> s.contains(" from tags ")).hasSize(perType);
            assertThat(statements).allSatisfy(s -> {
                assertThat(s).contains(" in (");
                assertThat(s.chars().filter(c -> c == '?').count()).isBetween(1L, 250L);
            });
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {10, 100, 251})
    void existingReferencesUseBoundedSqlAcrossIndependentQuizTransactions(int size) throws Exception {
        User actor = actor();
        List<QuizImportDto> input = existingReferences(size);
        sql.clear();

        ImportSummaryDto result = run(actor, input, false, false, UpsertStrategy.CREATE_ONLY);

        assertThat(result.errors()).isEmpty();
        assertThat(result.created()).isEqualTo(size);
        sql.assertBatches((size + 249) / 250);
        assertThat(quizzes.findByCreatorId(actor.getId())).hasSize(size);
        // Count through SQL so relationship validation itself cannot hide lazy loads in the measured window.
        assertThat(jdbcTemplate.queryForObject("select count(*) from quiz_tags qt join quizzes q on q.quiz_id = qt.quiz_id "
                + "where q.creator_id = ?", Long.class, uuidBytes(actor.getId()))).isEqualTo((long) size);
    }

    @Test
    void upsertsReusePreloadWithoutAdditionalReferenceSelects() throws Exception {
        User actor = actor();
        assertThat(run(actor, existingReferences(10), false, false, UpsertStrategy.CREATE_ONLY).created()).isEqualTo(10);
        List<QuizImportDto> updates = quizzes.findByCreatorId(actor.getId()).stream().map(quiz -> {
            String name = categories.findById(quiz.getCategory().getId()).orElseThrow().getName();
            return quiz(quiz.getId(), name, name);
        }).toList();
        sql.clear();

        ImportSummaryDto result = run(actor, updates, false, false, UpsertStrategy.UPSERT_BY_ID);

        assertThat(result.errors()).isEmpty();
        assertThat(result.updated()).isEqualTo(10);
        assertThat(result.created()).isZero();
        sql.assertBatches(1);
    }

    @Test
    void dryRunReusesPreloadAndWritesNothing() throws Exception {
        User actor = actor();
        List<QuizImportDto> input = existingReferences(100);
        long categoryCount = categories.count();
        long tagCount = tags.count();
        long quizCount = quizzes.count();
        sql.clear();

        ImportSummaryDto result = run(actor, input, true, false, UpsertStrategy.CREATE_ONLY);

        assertThat(result.errors()).isEmpty();
        assertThat(result.total()).isEqualTo(100);
        assertThat(result.created()).isZero();
        assertThat(result.updated()).isZero();
        sql.assertBatches(1);
        assertThat(categories.count()).isEqualTo(categoryCount);
        assertThat(tags.count()).isEqualTo(tagCount);
        assertThat(quizzes.count()).isEqualTo(quizCount);
    }

    @Test
    void missingReferencesKeepAutoCreateAndDryRunRules() throws Exception {
        User actor = actor();
        String name = uniqueName();
        List<QuizImportDto> input = List.of(quiz(null, name, name));

        ImportSummaryDto missing = run(actor, input, false, false, UpsertStrategy.CREATE_ONLY);
        assertThat(missing.failed()).isEqualTo(1);
        assertThat(missing.errors().get(0).code()).isEqualTo("ResourceNotFoundException");
        ImportSummaryDto preview = run(actor, input, true, true, UpsertStrategy.CREATE_ONLY);
        assertThat(preview.errors()).isEmpty();
        assertThat(preview.created()).isZero();
        assertThat(categories.findByNameIgnoreCase(name)).isEmpty();
        assertThat(tags.findByNameInIgnoreCase(List.of(name))).isEmpty();

        ImportSummaryDto created = run(actor, input, false, true, UpsertStrategy.CREATE_ONLY);
        assertThat(created.errors()).isEmpty();
        assertThat(created.created()).isEqualTo(1);
        assertThat(categories.findByNameIgnoreCase(name)).isPresent();
        assertThat(tags.findByNameInIgnoreCase(List.of(name))).hasSize(1);
    }

    @Test
    void rolledBackItemCannotPoisonLaterItemWithUncommittedReferences() throws Exception {
        User importer = actor();
        String newReference = uniqueName();
        // The assembler rejects missing estimatedTime after resolving references inside the item transaction.
        QuizImportDto invalid = new QuizImportDto(1, null, "Missing duration", null, Visibility.PRIVATE,
                Difficulty.EASY, null, List.of(newReference), newReference, null, List.of(), null, null);
        List<QuizImportDto> input = List.of(invalid, quiz(null, newReference, newReference));

        ImportSummaryDto result = run(importer, input, false, true, UpsertStrategy.CREATE_ONLY);

        assertThat(result.created()).withFailMessage("Import result: %s", result).isEqualTo(1);
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.errors().get(0).index()).isZero();
        assertThat(result.errors().get(0).code()).isEqualTo("ValidationException");
        assertThat(quizzes.findByCreatorId(importer.getId())).hasSize(1);
        assertThat(categories.findByNameIgnoreCase(newReference)).isPresent();
        assertThat(tags.findByNameInIgnoreCase(List.of(newReference))).hasSize(1);
        assertThat(quizzes.findByCreatorId(importer.getId()).get(0).getCategory().getId())
                .isEqualTo(categories.findByNameIgnoreCase(newReference).orElseThrow().getId());
    }

    @Test
    void nextImportSeesRenamedReferencesInsteadOfPreviousCache() throws Exception {
        User actor = actor();
        List<QuizImportDto> input = existingReferences(1);
        assertThat(run(actor, input, false, false, UpsertStrategy.CREATE_ONLY).created()).isEqualTo(1);
        String original = input.get(0).category().trim();
        Category renamed = categories.findByNameIgnoreCase(original).orElseThrow();
        renamed.setName(uniqueName());
        categories.saveAndFlush(renamed);

        ImportSummaryDto result = run(actor, input, false, false, UpsertStrategy.CREATE_ONLY);

        assertThat(result.created()).isZero();
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.errors().get(0).code()).isEqualTo("ResourceNotFoundException");
    }

    @Test
    void concurrentImportsKeepSeparateReferenceInstances() throws Exception {
        String name = existingReferences(1).get(0).category().trim();
        CyclicBarrier barrier = new CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<Category> lookup = () -> {
                try {
                    var snapshot = references.preloadReferences(List.of(name), List.of());
                    barrier.await(10, TimeUnit.SECONDS);
                    Category resolved = references.resolveCategory(name, false, "user");
                    assertThat(resolved).isSameAs(snapshot.categories().get(name.toLowerCase(Locale.ROOT)));
                    return resolved;
                } finally {
                    references.clearCaches();
                }
            };
            var first = executor.submit(lookup);
            var second = executor.submit(lookup);
            assertThat(first.get(15, TimeUnit.SECONDS)).isNotSameAs(second.get(15, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void commitFailureEvictsNewReferencesAndNextItemRecovers() throws Exception {
        User actor = actor();
        String name = uniqueName();
        QuizImportDto commitFailure = quizFailingAtCommit(name);

        ImportSummaryDto result = run(actor, List.of(commitFailure, quiz(null, name, name)),
                false, true, UpsertStrategy.CREATE_ONLY);

        assertThat(result.created()).withFailMessage("%s", result).isEqualTo(1);
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.errors().get(0).index()).isZero();
        assertThat(result.errors().get(0).code()).isEqualTo("DataIntegrityViolationException");
        assertThat(quizzes.findByCreatorId(actor.getId())).hasSize(1);
        assertThat(categories.findByNameIgnoreCase(name)).isPresent();
        assertThat(tags.findByNameInIgnoreCase(List.of(name))).hasSize(1);
        assertThat(jdbcTemplate.queryForObject("select count(*) from quiz_tags qt join quizzes q on q.quiz_id = qt.quiz_id "
                + "where q.creator_id = ?", Long.class, uuidBytes(actor.getId()))).isEqualTo(1L);
    }

    @Test
    void laterRollbackDoesNotPoisonReferencesFromCommittedItem() throws Exception {
        User actor = actor();
        String name = uniqueName();
        QuizImportDto commitFailure = quizFailingAtCommit(name);

        ImportSummaryDto result = run(actor, List.of(quiz(null, name, name), commitFailure, quiz(null, name, name)),
                false, true, UpsertStrategy.CREATE_ONLY);

        assertThat(result.created()).withFailMessage("%s", result).isEqualTo(2);
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.errors().get(0).index()).isEqualTo(1);
        assertThat(quizzes.findByCreatorId(actor.getId())).hasSize(2);
        assertThat(jdbcTemplate.queryForObject("select count(*) from quiz_tags qt join quizzes q on q.quiz_id = qt.quiz_id "
                + "where q.creator_id = ?", Long.class, uuidBytes(actor.getId()))).isEqualTo(2L);
    }

    @Test
    void outerRollbackDoesNotRollBackImportItemCommits() throws Exception {
        User actor = actor();
        String name = uniqueName();
        String outerOnlyName = uniqueName();
        var outer = new TransactionTemplate(transactionManager);
        ImportSummaryDto result = outer.execute(status -> {
            Category outerOnly = new Category();
            outerOnly.setName(outerOnlyName);
            categories.saveAndFlush(outerOnly);
            try {
                ImportSummaryDto imported = run(actor, List.of(quiz(null, name, name)), false, true, UpsertStrategy.CREATE_ONLY);
                status.setRollbackOnly();
                return imported;
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });

        assertThat(result.errors()).isEmpty();
        assertThat(result.created()).isEqualTo(1);
        assertThat(categories.findByNameIgnoreCase(outerOnlyName)).isEmpty();
        assertThat(quizzes.findByCreatorId(actor.getId())).hasSize(1);
        assertThat(categories.findByNameIgnoreCase(name)).isPresent();
        assertThat(tags.findByNameInIgnoreCase(List.of(name))).hasSize(1);
    }

    @Test
    void parallelImportRollbackDoesNotPoisonOtherImportWithSameNewReferences() throws Exception {
        User rollbackActor = actor();
        User commitActor = actor();
        String name = uniqueName();
        CountDownLatch rollbackAtAssembler = new CountDownLatch(1);
        CountDownLatch commitAttemptingCategory = new CountDownLatch(1);
        AtomicReference<Thread> committingThread = new AtomicReference<>();
        doAnswer(call -> {
            QuizImportDto dto = call.getArgument(0);
            if (dto.title().equals("Import awaiting rollback")) {
                rollbackAtAssembler.countDown();
                assertThat(commitAttemptingCategory.await(20, TimeUnit.SECONDS)).isTrue();
            }
            // The real assembler rejects the first import's missing estimatedTime after reference writes.
            return call.callRealMethod();
        }).when(assembler).toEntity(any(), any(), any(), any(), any());
        sql.observer = statement -> {
            if (Thread.currentThread() == committingThread.get()
                    && statement.startsWith("insert into categories ")) {
                commitAttemptingCategory.countDown();
            }
        };
        var executor = Executors.newFixedThreadPool(2);
        try {
            var rolledBack = executor.submit(() -> {
                QuizImportDto invalid = new QuizImportDto(1, null, "Import awaiting rollback", null,
                        Visibility.PRIVATE, Difficulty.EASY, null, List.of(name), name, null, List.of(), null, null);
                return run(rollbackActor, List.of(invalid), false, true, UpsertStrategy.CREATE_ONLY);
            });
            var committed = executor.submit(() -> {
                committingThread.set(Thread.currentThread());
                assertThat(rollbackAtAssembler.await(20, TimeUnit.SECONDS)).isTrue();
                return run(commitActor, List.of(quiz(null, name, name), quiz(null, name, name)),
                        false, true, UpsertStrategy.CREATE_ONLY);
            });
            ImportSummaryDto failed = rolledBack.get(30, TimeUnit.SECONDS);
            ImportSummaryDto successful = committed.get(30, TimeUnit.SECONDS);
            assertThat(failed.created()).isZero();
            assertThat(failed.failed()).withFailMessage("%s", failed).isEqualTo(1);
            assertThat(failed.errors().get(0).code()).isEqualTo("ValidationException");
            assertThat(successful.errors()).withFailMessage("%s", successful).isEmpty();
            assertThat(successful.created()).isEqualTo(2);
            assertThat(quizzes.findByCreatorId(rollbackActor.getId())).isEmpty();
            assertThat(quizzes.findByCreatorId(commitActor.getId())).hasSize(2);
            assertThat(jdbcTemplate.queryForObject("select count(*) from quiz_tags qt join quizzes q on q.quiz_id = qt.quiz_id "
                    + "where q.creator_id = ?", Long.class, uuidBytes(commitActor.getId()))).isEqualTo(2L);
            assertThat(tags.findByNameInIgnoreCase(List.of(name))).hasSize(1);
            assertThat(categories.findByNameIgnoreCase(name)).isPresent();
        } finally {
            sql.observer = ignored -> {};
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void parallelTagCreationConflictDoesNotPoisonNextItem() throws Exception {
        User winnerActor = actor();
        User competingActor = actor();
        String category = existingReferences(1).get(0).category().trim();
        String tag = uniqueName();
        CountDownLatch loserAtAssembler = new CountDownLatch(1);
        CountDownLatch winnerFinished = new CountDownLatch(1);
        // Both imports resolve the missing tag before the winner commits. The other transaction
        // then fails on the unique constraint, and its next item must resolve the committed tag.
        doAnswer(call -> {
            QuizImportDto dto = call.getArgument(0);
            if (dto.title().equals("Winning import")) {
                assertThat(loserAtAssembler.await(20, TimeUnit.SECONDS)).isTrue();
            } else if (dto.title().equals("Conflicting item")) {
                loserAtAssembler.countDown();
                assertThat(winnerFinished.await(20, TimeUnit.SECONDS)).isTrue();
            }
            return call.callRealMethod();
        }).when(assembler).toEntity(any(), any(), any(), any(), any());
        var executor = Executors.newFixedThreadPool(2);
        try {
            var winner = executor.submit(() -> {
                try {
                    QuizImportDto dto = new QuizImportDto(1, null, "Winning import", null, Visibility.PRIVATE,
                            Difficulty.EASY, 10, List.of(tag), category, null, List.of(), null, null);
                    return run(winnerActor, List.of(dto), false, true, UpsertStrategy.CREATE_ONLY);
                } finally {
                    winnerFinished.countDown();
                }
            });
            var competing = executor.submit(() -> {
                QuizImportDto dto = new QuizImportDto(1, null, "Conflicting item", null, Visibility.PRIVATE,
                        Difficulty.EASY, 10, List.of(tag), category, null, List.of(), null, null);
                return run(competingActor, List.of(dto, quiz(null, category, tag)), false, true, UpsertStrategy.CREATE_ONLY);
            });
            ImportSummaryDto winningResult = winner.get(30, TimeUnit.SECONDS);
            ImportSummaryDto competingResult = competing.get(30, TimeUnit.SECONDS);
            assertThat(winningResult.errors()).isEmpty();
            assertThat(winningResult.created()).isEqualTo(1);
            assertThat(competingResult.created()).withFailMessage("%s", competingResult).isEqualTo(1);
            assertThat(competingResult.failed()).isEqualTo(1);
            assertThat(competingResult.errors().get(0).index()).isZero();
            assertThat(competingResult.errors().get(0).code()).isEqualTo("DataIntegrityViolationException");
            assertThat(quizzes.findByCreatorId(winnerActor.getId())).hasSize(1);
            assertThat(quizzes.findByCreatorId(competingActor.getId())).hasSize(1);
            assertThat(tags.findByNameInIgnoreCase(List.of(tag))).hasSize(1);
            assertThat(jdbcTemplate.queryForObject("select count(*) from quiz_tags qt join quizzes q on q.quiz_id = qt.quiz_id "
                    + "where q.creator_id = ?", Long.class, uuidBytes(competingActor.getId()))).isEqualTo(1L);
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private QuizImportDto quizFailingAtCommit(String reference) {
        // Current validation checks the trimmed title, while the database stores the raw title.
        // This passes validation and triggers a real column-length failure during commit/flush.
        return new QuizImportDto(1, null, " ".repeat(101) + "Bad", null, Visibility.PRIVATE,
                Difficulty.EASY, 10, List.of(reference), reference, null, List.of(), null, null);
    }

    private List<QuizImportDto> existingReferences(int size) {
        String prefix = uniqueName();
        List<Category> categoryRows = new ArrayList<>();
        List<Tag> tagRows = new ArrayList<>();
        List<QuizImportDto> input = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            String name = prefix + "-" + i;
            Category category = new Category();
            category.setName(name);
            categoryRows.add(category);
            Tag tag = new Tag();
            tag.setName(name);
            tagRows.add(tag);
            input.add(quiz(null, " " + name.toUpperCase(Locale.ROOT) + " ", " " + name.toUpperCase(Locale.ROOT) + " "));
        }
        categories.saveAllAndFlush(categoryRows);
        tags.saveAllAndFlush(tagRows);
        return input;
    }

    private ImportSummaryDto run(User actor, List<QuizImportDto> input, boolean dryRun, boolean autoCreate,
                                 UpsertStrategy strategy) throws Exception {
        return importService.importQuizzes(new ByteArrayInputStream(objectMapper.writeValueAsBytes(input)),
                ExportFormat.JSON_EDITABLE, new QuizImportOptions(strategy, dryRun, autoCreate, autoCreate, 1000),
                new UsernamePasswordAuthenticationToken(actor.getUsername(), "unused"));
    }

    private QuizImportDto quiz(UUID id, String category, String tag) {
        return new QuizImportDto(1, id, "Reference cache quiz", "Import fixture", Visibility.PRIVATE,
                Difficulty.EASY, 10, List.of(tag), category, null, List.of(), null, null);
    }

    private User actor() {
        String name = uniqueName();
        User user = new User();
        user.setUsername(name);
        user.setEmail(name + "@example.invalid");
        user.setHashedPassword("unused-test-hash");
        return users.saveAndFlush(user);
    }

    private String uniqueName() {
        return "cache-" + UUID.randomUUID().toString().substring(0, 12);
    }

    private byte[] uuidBytes(UUID id) {
        return java.nio.ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }
}
