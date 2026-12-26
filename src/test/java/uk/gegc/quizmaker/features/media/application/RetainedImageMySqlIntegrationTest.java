package uk.gegc.quizmaker.features.media.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import uk.gegc.quizmaker.features.article.api.dto.*;
import uk.gegc.quizmaker.features.article.application.ArticleService;
import uk.gegc.quizmaker.features.article.application.impl.ArticleServiceImpl;
import uk.gegc.quizmaker.features.article.infra.mapping.ArticleMapper;
import uk.gegc.quizmaker.features.article.domain.model.ArticleStatus;
import uk.gegc.quizmaker.features.article.domain.model.ArticleBlockType;
import uk.gegc.quizmaker.features.article.domain.model.ArticleContentType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import uk.gegc.quizmaker.features.ai.infra.schema.QuestionSchemaRegistry;
import uk.gegc.quizmaker.features.category.domain.model.Category;
import uk.gegc.quizmaker.features.category.domain.repository.CategoryRepository;
import uk.gegc.quizmaker.features.media.application.impl.*;
import uk.gegc.quizmaker.features.media.config.MediaStorageProperties;
import uk.gegc.quizmaker.features.media.domain.model.*;
import uk.gegc.quizmaker.features.media.domain.repository.*;
import uk.gegc.quizmaker.features.media.infra.mapping.MediaAssetMapper;
import uk.gegc.quizmaker.features.question.api.dto.*;
import uk.gegc.quizmaker.features.question.application.QuestionContracts;
import uk.gegc.quizmaker.features.question.application.QuestionCopyException;
import uk.gegc.quizmaker.features.question.application.QuestionCopyService;
import uk.gegc.quizmaker.features.question.application.QuestionCopyService.Scope;
import uk.gegc.quizmaker.features.question.application.QuestionService;
import uk.gegc.quizmaker.features.question.application.impl.QuestionCopyServiceImpl;
import uk.gegc.quizmaker.features.question.application.impl.QuestionServiceImpl;
import uk.gegc.quizmaker.features.question.domain.model.*;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionRepository;
import uk.gegc.quizmaker.features.question.infra.factory.QuestionHandlerFactory;
import uk.gegc.quizmaker.features.question.infra.handler.*;
import uk.gegc.quizmaker.features.question.infra.mapping.QuestionMediaResolver;
import uk.gegc.quizmaker.features.question.infra.mapping.QuestionImportMapper;
import uk.gegc.quizmaker.features.question.infra.repository.JdbcQuestionCopyRepository;
import uk.gegc.quizmaker.features.quiz.application.validation.ImportQuestionContentValidator;
import uk.gegc.quizmaker.features.quiz.application.validation.QuizImportValidationServiceImpl;
import uk.gegc.quizmaker.features.quiz.domain.model.*;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRepository;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuestionSourceScopeRepository;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcImportQuestionContent;
import uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuizPublicationRepository;
import uk.gegc.quizmaker.features.user.domain.model.Permission;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.shared.exception.*;
import uk.gegc.quizmaker.shared.security.AppPermissionEvaluator;

import jakarta.persistence.EntityManagerFactory;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.verifyNoInteractions;

/** Real authoring, permissions, persistence and transactions; only external storage is replaced. */
@Tag("db-serial")
@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test-mysql")
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=none", "spring.flyway.enabled=true",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=OFF"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import({ArticleServiceImpl.class, ArticleMapper.class, RetainedImageServiceImpl.class, MediaAssetServiceImpl.class, MediaAssetMapper.class, QuestionServiceImpl.class,
        QuestionMediaResolver.class, QuestionHandlerFactory.class, TrueFalseHandler.class, AppPermissionEvaluator.class,
        McqSingleHandler.class, McqMultiHandler.class, OpenQuestionHandler.class, FillGapHandler.class,
        OrderingHandler.class, ComplianceHandler.class, HotspotHandler.class, MatchingHandler.class,
        QuestionCopyServiceImpl.class, JdbcQuestionCopyRepository.class, JdbcQuestionSourceScopeRepository.class,
        JdbcQuizPublicationRepository.class, RetainedImageMySqlIntegrationTest.Config.class})
class RetainedImageMySqlIntegrationTest {
    static final String schema = "retained_images_" + UUID.randomUUID().toString().replace("-", "");
    static JdbcTemplate admin;
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        String port = System.getenv().getOrDefault("TEST_MYSQL_PORT", "3306");
        if (!port.matches("[0-9]{1,5}")) throw new IllegalArgumentException("Invalid test MySQL port");
        String base = "jdbc:mysql://127.0.0.1:" + port + "/";
        String options = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
        String user = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root");
        String password = System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root");
        admin = new JdbcTemplate(new DriverManagerDataSource(base + options, user, password));
        admin.execute("CREATE DATABASE " + schema + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        properties.add("spring.datasource.url", () -> base + schema + options);
        properties.add("spring.datasource.username", () -> user);
        properties.add("spring.datasource.password", () -> password);
    }
    @AfterAll static void dropOwnedDatabase() {
        if (admin != null) admin.execute("DROP DATABASE " + schema);
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAspectJAutoProxy
    static class Config {
        @Bean Clock imageClock() { return Clock.fixed(Instant.parse("2026-10-23T12:00:00Z"), ZoneOffset.UTC); }
        @Bean SimpleMeterRegistry imageMetrics() { return new SimpleMeterRegistry(); }
        @Bean MediaStorageProperties imageProperties() { return new MediaStorageProperties(); }
        @Bean FakeStorage imageStorage() { return new FakeStorage(); }
        @Bean BindingFailure bindingFailure(JdbcTemplate sql, jakarta.persistence.EntityManager em) { return new BindingFailure(sql, em); }
    }
    @MockitoBean S3Client unusedLegacyStorage;
    @MockitoBean S3Presigner unusedPresigner;
    @Autowired RetainedImageService images;
    @Autowired MediaAssetService library;
    @Autowired QuestionService questionService;
    @Autowired QuestionCopyService questionCopies;
    @Autowired ArticleService articles;
    @Autowired SavedImageVersionRepository versions;
    @Autowired SavedImageBindingRepository bindings;
    @Autowired MediaAssetRepository assets;
    @Autowired QuestionRepository questions;
    @Autowired UserRepository users;
    @Autowired uk.gegc.quizmaker.features.user.domain.repository.RoleRepository roles;
    @Autowired QuizRepository quizzes;
    @Autowired CategoryRepository categories;
    @Autowired PlatformTransactionManager manager;
    @Autowired EntityManagerFactory emf;
    @Autowired JdbcTemplate sql;
    @Autowired FakeStorage storage;
    @Autowired MediaStorageProperties properties;
    @Autowired AppPermissionEvaluator permissions;
    @Autowired Clock clock;
    @Autowired SimpleMeterRegistry metrics;
    @Autowired BindingFailure failure;
    TransactionTemplate tx;
    String username;
    UUID quizId;
    UUID assetId;

    @BeforeEach void setup() {
        tx = new TransactionTemplate(manager);
        storage.reset();
        failure.armed = false; failure.reached.set(false); failure.expectedBindings = 1;
        failure.failCopy = false; failure.copyReached.set(false); failure.copyGate = null;
        username = "img-" + UUID.randomUUID().toString().substring(0, 12);
        tx.executeWithoutResult(s -> {
            User owner = new User(); owner.setUsername(username); owner.setEmail(username + "@example.invalid");
            owner.setHashedPassword("test-only"); owner.setActive(true); owner.setRoles(new HashSet<>());
            owner.setCreatedAt(LocalDateTime.of(2026, 10, 23, 12, 0)); owner.setPasswordChangedAt(owner.getCreatedAt());
            users.saveAndFlush(owner);
            Category category = new Category(); category.setName(username); category.setDescription("Image tests");
            categories.saveAndFlush(category);
            Quiz quiz = new Quiz(); quiz.setTitle(username); quiz.setDescription("Retained image quiz");
            quiz.setCreator(owner); quiz.setCategory(category); quiz.setDifficulty(Difficulty.EASY);
            quiz.setStatus(QuizStatus.DRAFT); quiz.setVisibility(Visibility.PRIVATE); quiz.setEstimatedTime(5);
            quiz.setIsTimerEnabled(false); quiz.setIsRepetitionEnabled(false); quizzes.saveAndFlush(quiz); quizId = quiz.getId();
            assetId = insertAsset(username);
        });
        properties.setDeleteRemote(true); // Ordinary image removal must still never delete bytes.
        authenticate(username);
    }

    @AfterEach void cleanup() {
        SecurityContextHolder.clearContext();
        storage.gate = null;
        // This class owns its isolated schema; every assertion precedes fixture cleanup.
        tx.executeWithoutResult(s -> {
            sql.update("DELETE FROM articles");
            sql.update("DELETE FROM question_copy_grants");
            sql.update("DELETE FROM question_revisions WHERE id IN (SELECT source_revision_id FROM question_copy_commands)");
            sql.update("DELETE FROM question_copy_commands");
            sql.update("DELETE FROM saved_image_bindings");
            sql.update("DELETE FROM saved_image_versions");
            sql.update("DELETE FROM quiz_questions");
            sql.update("DELETE FROM question_tags");
            sql.update("DELETE FROM questions");
            sql.update("DELETE FROM quizzes");
            sql.update("DELETE FROM categories");
            sql.update("DELETE FROM media_assets");
            sql.update("DELETE FROM user_roles");
            sql.update("DELETE FROM users");
        });
    }

    @Test void savedDraftKeepsExactGenerationAcrossRemovalAndMetadataReplacement() {
        UUID question = questionService.createQuestion(username, request(assetId));
        var before = acquire(question);
        assertThat(storage.content(before.objectKey())).isEqualTo("A");
        storage.sources.put("source/" + assetId, "B");
        tx.executeWithoutResult(s -> {
            var asset = assets.findById(assetId).orElseThrow();
            asset.setWidth(999); asset.setOriginalFilename("renamed.png");
        });
        library.delete(assetId, username);
        library.delete(assetId, username);
        assertThat(library.search(null, null, 0, 20, null, null, username).getContent()).isEmpty();
        assertThatThrownBy(() -> library.getById(assetId, username)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> library.finalizeUpload(assetId, null, username)).isInstanceOf(ResourceNotFoundException.class);
        assertThat(acquire(question)).isEqualTo(before);
        var dto = questionService.getQuestion(question, SecurityContextHolder.getContext().getAuthentication());
        assertThat(dto.getAttachment().cdnUrl()).endsWith(before.objectKey());
        assertThat(dto.getAttachment().width()).isEqualTo(640);
        assertThat(storage.content(before.objectKey())).isEqualTo("A");
        var update = update(assetId);
        update.setQuestionText("Updated draft with the same saved image");
        questionService.updateQuestion(username, question, update);
        assertThat(acquire(question)).isEqualTo(before);
        long count = questions.count();
        assertThatThrownBy(() -> questionService.createQuestion(username, request(assetId))).isInstanceOf(ValidationException.class);
        assertThat(questions.count()).isEqualTo(count);
        assertThat(storage.copies.get()).isEqualTo(1);
        verifyNoInteractions(unusedLegacyStorage);
    }

    @Test void removalOfADraftReferenceDoesNotAuthorizeReaddingTheRemovedAsset() {
        UUID question = questionService.createQuestion(username, request(assetId));
        library.delete(assetId, username);
        var clear = update(null); clear.setClearAttachment(true);
        questionService.updateQuestion(username, question, clear);
        assertThatThrownBy(() -> questionService.updateQuestion(username, question, update(assetId)))
                .isInstanceOf(ValidationException.class);
        assertThat(questions.findById(question).orElseThrow().getAttachmentAssetId()).isNull();
        assertThat(bindings.findAllByQuestionId(question)).hasSize(1); // Evidence survives; it is not a reuse grant.
    }

    @Test void restoreRechecksCurrentRightsAndOriginalObjectBeforeAllowingSelection() {
        UUID question = questionService.createQuestion(username, request(assetId));
        var original = acquire(question);
        library.delete(assetId, username);
        assertThatThrownBy(() -> library.restore(assetId, "other")).isInstanceOf(ForbiddenException.class);
        storage.unavailable = true;
        assertThatThrownBy(() -> library.restore(assetId, username)).isInstanceOf(SavedImageException.class);
        assertThat(assets.findById(assetId).orElseThrow().isLibraryRemoved()).isTrue();
        storage.unavailable = false;
        storage.sources.put("source/" + assetId, "B");
        tx.executeWithoutResult(s -> assets.findById(assetId).orElseThrow().setWidth(999));
        var restored = library.restore(assetId, username);
        assertThat(restored.status()).isEqualTo(MediaAssetStatus.READY);
        assertThat(restored.key()).isEqualTo(original.objectKey());
        assertThat(restored.width()).isEqualTo(640);
        assertThat(library.search(null, null, 0, 10, null, null, username).getContent()).containsExactly(restored);
        assertThat(library.search(null, restored.key(), 0, 10, null, null, username).getContent()).containsExactly(restored);
        library.restore(assetId, username);
        UUID second = questionService.createQuestion(username, request(assetId));
        assertThat(acquire(second).versionId()).isEqualTo(original.versionId());
        assertThat(storage.copies.get()).isEqualTo(1);
    }

    @Test void providerWaitHasNoTransactionAndRevokedOwnershipPreventsBinding() throws Exception {
        storage.gate = new Gate();
        var pool = Executors.newSingleThreadExecutor();
        try {
            var future = pool.submit(() -> withRequestPersistenceContext(() -> questionService.createQuestion(username, request(assetId))));
            assertThat(storage.gate.entered.await(10, TimeUnit.SECONDS)).isTrue();
            tx.executeWithoutResult(s -> assets.findById(assetId).orElseThrow().setCreatedBy("other"));
            storage.gate.release.countDown();
            assertThatThrownBy(() -> future.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(ValidationException.class);
            assertThat(questions.count()).isZero();
            assertThat(bindings.count()).isZero();
            assertThat(versions.findByAssetId(assetId).orElseThrow().isReady()).isFalse();
        } finally { storage.gate.release.countDown(); pool.shutdownNow(); }
    }

    @Test void copyResponseLossReconcilesTheSameDurableVersionAfterServiceRestart() {
        storage.loseResponse = true;
        assertThatThrownBy(() -> questionService.createQuestion(username, request(assetId))).isInstanceOf(SavedImageException.class);
        UUID preparedId = versions.findByAssetId(assetId).orElseThrow().getId();
        assertThat(questions.count()).isZero(); assertThat(bindings.count()).isZero();
        var restarted = new RetainedImageServiceImpl(assets, versions, bindings, storage, permissions, clock, manager, properties, metrics, emf);
        restarted.prepare(Set.of(assetId), username);
        UUID question = questionService.createQuestion(username, request(assetId));
        assertThat(acquire(question).versionId()).isEqualTo(preparedId);
        assertThat(storage.copies.get()).isEqualTo(1);
    }

    @Test void databaseRollbackReachesActualBindingWritesThenLeavesNoDraftOrBinding() {
        failure.armed = true;
        assertThatThrownBy(() -> questionService.createQuestion(username, request(assetId)))
                .isInstanceOf(IllegalStateException.class).hasMessage("injected after binding flush");
        assertThat(failure.reached).isTrue();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM saved_image_bindings", Integer.class)).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM questions", Integer.class)).isZero();
        // Internal prepared storage may survive, but is never a partially saved public draft.
        failure.armed = false;
        UUID success = questionService.createQuestion(username, request(assetId));
        assertThat(acquire(success).versionId()).isNotNull();
    }

    @Test void publicationConsumerAndRemovalBothSucceedWithoutChangingTheBinding() throws Exception {
        UUID question = questionService.createQuestion(username, request(assetId));
        var expected = acquire(question);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var read = pool.submit(() -> { await(start); return acquire(question); });
            var remove = pool.submit(() -> { await(start); library.delete(assetId, username); return true; });
            start.countDown();
            assertThat(read.get(10, TimeUnit.SECONDS)).isEqualTo(expected);
            assertThat(remove.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(acquire(question)).isEqualTo(expected);
        } finally { start.countDown(); pool.shutdownNow(); }
    }

    @Test void removedImageCannotWinANewBindingAfterPreparation() {
        images.prepare(Set.of(assetId), username);
        library.delete(assetId, username);
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> images.bind(UUID.randomUUID(), Set.of(assetId), Set.of(), username)))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThat(bindings.count()).isZero();
    }

    @Test void wrongQuizOwnerIsDeniedBeforeStorageAndPublicationRequiresCurrentAuthority() {
        assertThatThrownBy(() -> questionService.createQuestion("missing-user", request(assetId)))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThat(storage.calls.get()).isZero();
        UUID q = questionService.createQuestion(username, request(assetId));
        assertThatThrownBy(() -> images.acquireForPublication(q, Set.of(assetId), () -> { throw new ForbiddenException("denied"); }))
                .isInstanceOf(ForbiddenException.class);
        assertThat(acquire(q).bindingId()).isNotNull();
    }

    @Test void multiQuestionProjectionHasBoundedSqlThroughSerialization() throws Exception {
        grantImportPermission();
        for (int i = 0; i < 5; i++) {
            UUID id = i == 0 ? assetId : tx.execute(s -> insertAsset(username));
            createImageQuestionAndCopy(id);
            library.delete(id, username);
        }
        var statistics = emf.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        var page = questionService.listQuestions(quizId, org.springframework.data.domain.PageRequest.of(0, 20),
                SecurityContextHolder.getContext().getAuthentication());
        var response = new ObjectMapper().findAndRegisterModules().valueToTree(page.getContent());
        assertThat(response.size()).isEqualTo(10);
        assertThat(page.getContent().stream().filter(q -> Boolean.TRUE.equals(q.getCopied())).count()).isEqualTo(5);
        response.forEach(q -> assertThat(q.path("attachment").path("cdnUrl").asText()).contains("retained-images/"));
        long ten = statistics.getPrepareStatementCount();
        for (int i = 0; i < 5; i++) createImageQuestionAndCopy(tx.execute(s -> insertAsset(username)));
        statistics.clear();
        var twenty = questionService.listQuestions(quizId, org.springframework.data.domain.PageRequest.of(0, 30),
                SecurityContextHolder.getContext().getAuthentication());
        assertThat(new ObjectMapper().findAndRegisterModules().valueToTree(twenty.getContent()).size()).isEqualTo(20);
        assertThat(twenty.getContent().stream().filter(q -> Boolean.TRUE.equals(q.getCopied())).count()).isEqualTo(10);
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(ten);
        assertThat(ten).isLessThanOrEqualTo(12);
    }

    private void createImageQuestionAndCopy(UUID asset) {
        UUID question = questionService.createQuestion(username, request(asset));
        questionCopies.copy(new Scope(quizId, question), UUID.randomUUID());
    }

    @Test void existingArticleStillReadsWhileNewHeroAndInlineSelectionAreDenied() {
        var original = articles.createArticle(username, articleRequest("existing", assetId, assetId));
        library.delete(assetId, username);
        var read = articles.getArticle(original.id(), false);
        assertThat(read.heroImage().rendition().url()).contains("retained-images/");
        articles.updateArticle(username, original.id(), articleRequest("existing", assetId, assetId));
        assertThatThrownBy(() -> articles.createArticle(username, articleRequest("new-hero", assetId, null)))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> articles.createArticles(username, List.of(articleRequest("new-inline", null, assetId))))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM articles", Integer.class)).isEqualTo(1);
        articles.updateArticle(username, original.id(), articleRequest("existing", null, null));
        assertThatThrownBy(() -> articles.updateArticles(username, List.of(new ArticleBulkUpdateItem(original.id(),
                articleRequest("existing", assetId, null)))))
                .isInstanceOf(ResourceNotFoundException.class);
        library.restore(assetId, username);
        articles.createArticle(username, articleRequest("restored", assetId, assetId));
    }

    private ArticleUpsertRequest articleRequest(String slug, UUID hero, UUID inline) {
        return new ArticleUpsertRequest(slug, "Saved image article", "Description", "Excerpt", null,
                hero == null ? null : new ArticleImageDto(hero, "Hero", null), List.of(),
                new ArticleAuthorDto("Author", "Teacher"), "5 min", Instant.parse("2026-10-23T12:00:00Z"),
                ArticleStatus.PUBLISHED, null, null, false, ArticleContentType.BLOG, null, null,
                List.of(), List.of(), List.of(), inline == null ? List.of() : List.of(
                        new ArticleBlockDto(ArticleBlockType.IMAGE, null, inline, "Inline", null, "center")),
                List.of(), List.of(), List.of());
    }

    @Test void inlineImageIsBoundAndClientDeliveryFieldsDoNotChooseTheStoredObject() {
        var request = request(null);
        ((com.fasterxml.jackson.databind.node.ObjectNode) request.getContent()).putObject("media")
                .put("assetId", assetId.toString()).put("cdnUrl", "https://untrusted.example.invalid/substitute");
        UUID question = questionService.createQuestion(username, request);
        assertThat(bindings.findAllByQuestionId(question)).hasSize(1);
        assertThat(questions.findById(question).orElseThrow().getContent()).doesNotContain("untrusted", "cdnUrl");
        library.delete(assetId, username);
        var dto = questionService.getQuestion(question, SecurityContextHolder.getContext().getAuthentication());
        assertThat(dto.getContent().path("media").path("cdnUrl").asText()).contains("retained-images/");
        assertThatThrownBy(() -> questionService.createQuestion(username, request)).isInstanceOf(ValidationException.class);
    }

    @Test void authenticatedOtherAuthorCannotModifyOrReadPrivateQuestionOrUseOwnerImage() {
        String other = "other-" + username;
        tx.executeWithoutResult(s -> {
            User actor = new User(); actor.setUsername(other); actor.setEmail(other + "@example.invalid");
            actor.setHashedPassword("test-only"); actor.setActive(true); actor.setRoles(new HashSet<>());
            actor.setCreatedAt(LocalDateTime.of(2026, 10, 23, 12, 0)); actor.setPasswordChangedAt(actor.getCreatedAt());
            users.saveAndFlush(actor);
        });
        assertThatThrownBy(() -> questionService.createQuestion(other, request(assetId))).isInstanceOf(ForbiddenException.class);
        assertThat(storage.calls.get()).isZero();
        UUID question = questionService.createQuestion(username, request(assetId));
        authenticate(other);
        assertThatThrownBy(() -> questionService.getQuestion(question, SecurityContextHolder.getContext().getAuthentication()))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> questionService.updateQuestion(other, question, update(assetId))).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> library.restore(assetId, other)).isInstanceOf(ForbiddenException.class);
        assertThat(bindings.findAllByQuestionId(question)).hasSize(1);
        authenticate(username);
        assertThat(acquire(question).versionId()).isNotNull();
    }

    @Test void failedQuestionUpdateRollsBackNewBindingAndPreservesOriginalEvidence() {
        UUID question = questionService.createQuestion(username, request(assetId));
        var original = acquire(question);
        UUID replacement = tx.execute(s -> insertAsset(username));
        failure.expectedBindings = 2; failure.armed = true;
        assertThatThrownBy(() -> questionService.updateQuestion(username, question, update(replacement)))
                .isInstanceOf(IllegalStateException.class).hasMessage("injected after binding flush");
        assertThat(failure.reached).isTrue();
        assertThat(questions.findById(question).orElseThrow().getAttachmentAssetId()).isEqualTo(assetId);
        assertThat(bindings.findAllByQuestionId(question)).hasSize(1);
        assertThat(acquire(question)).isEqualTo(original);
        failure.armed = false;
        questionService.updateQuestion(username, question, update(replacement));
        assertThat(bindings.findAllByQuestionId(question)).hasSize(2);
    }

    @Test void libraryProjectionLoadsExactMetadataInBoundedBatches() {
        for (int i = 0; i < 5; i++) images.prepare(Set.of(i == 0 ? assetId : tx.execute(s -> insertAsset(username))), username);
        var statistics = emf.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        var five = library.search(null, null, 0, 20, null, null, username);
        assertThat(five.getContent()).hasSize(5).allSatisfy(image -> assertThat(image.key()).startsWith("retained-images/"));
        long count = statistics.getPrepareStatementCount();
        for (int i = 0; i < 5; i++) {
            UUID image = tx.execute(s -> insertAsset(username));
            images.prepare(Set.of(image), username);
        }
        statistics.clear();
        assertThat(library.search(null, null, 0, 20, null, null, username).getContent()).hasSize(10);
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(count);
        assertThat(count).isLessThanOrEqualTo(5);
    }

    @Test void changedSourceCannotSilentlyReplaceAPendingGeneration() throws Exception {
        storage.gate = new Gate();
        var pool = Executors.newSingleThreadExecutor();
        try {
            var future = pool.submit(() -> questionService.createQuestion(username, request(assetId)));
            assertThat(storage.gate.entered.await(10, TimeUnit.SECONDS)).isTrue();
            UUID prepared = versions.findByAssetId(assetId).orElseThrow().getId();
            storage.sources.put("source/" + assetId, "B");
            storage.gate.release.countDown();
            assertThatThrownBy(() -> future.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(SavedImageException.class);
            assertThat(versions.findById(prepared).orElseThrow().isReady()).isFalse();
            assertThat(bindings.count()).isZero(); assertThat(questions.count()).isZero();
            assertThat(storage.copies.get()).isZero();
            storage.sources.put("source/" + assetId, "A");
            storage.gate = null;
            UUID question = questionService.createQuestion(username, request(assetId));
            assertThat(acquire(question).versionId()).isEqualTo(prepared);
            assertThat(storage.content(acquire(question).objectKey())).isEqualTo("A");
        } finally {
            if (storage.gate != null) storage.gate.release.countDown();
            pool.shutdownNow();
        }
    }

    @Test void openEntityManagerInViewCannotKeepRevokedPermissionAcrossStorageWait() throws Exception {
        Long roleId = tx.execute(s -> {
            var role = roles.findAllWithPermissions().stream().filter(r -> r.getPermissions().stream()
                    .anyMatch(p -> p.getPermissionName().equals("QUIZ_MODERATE"))).findFirst().orElseThrow();
            users.findByUsername(username).orElseThrow().getRoles().add(role);
            User creator = new User(); creator.setUsername("other-" + username); creator.setEmail("other-" + username + "@example.invalid");
            creator.setHashedPassword("test-only"); creator.setActive(true); creator.setRoles(new HashSet<>());
            creator.setCreatedAt(LocalDateTime.of(2026, 10, 23, 12, 0)); creator.setPasswordChangedAt(creator.getCreatedAt());
            users.saveAndFlush(creator);
            var original = quizzes.findById(quizId).orElseThrow();
            Quiz foreign = new Quiz(); foreign.setTitle("Other author's quiz"); foreign.setDescription("Private draft");
            foreign.setCreator(creator); foreign.setCategory(original.getCategory()); foreign.setDifficulty(Difficulty.EASY);
            foreign.setStatus(QuizStatus.DRAFT); foreign.setVisibility(Visibility.PRIVATE); foreign.setEstimatedTime(5);
            foreign.setIsTimerEnabled(false); foreign.setIsRepetitionEnabled(false);
            quizId = quizzes.saveAndFlush(foreign).getId();
            return role.getRoleId();
        });
        storage.gate = new Gate();
        var pool = Executors.newSingleThreadExecutor();
        try {
            var future = pool.submit(() -> withRequestPersistenceContext(
                    () -> questionService.createQuestion(username, request(assetId))));
            assertThat(storage.gate.entered.await(10, TimeUnit.SECONDS)).isTrue();
            tx.executeWithoutResult(s -> users.findByUsername(username).orElseThrow().getRoles().clear());
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM user_roles", Integer.class)).isZero();
            storage.gate.release.countDown();
            assertThatThrownBy(() -> future.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(ForbiddenException.class);
            assertThat(questions.count()).isZero(); assertThat(bindings.count()).isZero();
            tx.executeWithoutResult(s -> users.findByUsername(username).orElseThrow().getRoles().add(roles.findById(roleId).orElseThrow()));
            storage.gate = null;
            UUID question = questionService.createQuestion(username, request(assetId));
            assertThat(bindings.findAllByQuestionId(question)).hasSize(1);
            assertThat(questionService.getQuestion(question, SecurityContextHolder.getContext().getAuthentication()).getId()).isEqualTo(question);
        } finally {
            if (storage.gate != null) storage.gate.release.countDown();
            pool.shutdownNow();
        }
    }


    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void deletionRechecksFinalizedImageUnderLock(boolean osiv) throws Exception {
        tx.executeWithoutResult(s -> assets.findById(assetId).orElseThrow().setStatus(MediaAssetStatus.UPLOADING));
        org.mockito.Mockito.when(unusedLegacyStorage.headObject(org.mockito.ArgumentMatchers.any(
                software.amazon.awssdk.services.s3.model.HeadObjectRequest.class))).thenReturn(
                software.amazon.awssdk.services.s3.model.HeadObjectResponse.builder()
                        .contentLength(1L).contentType("image/png").eTag("A").build());
        Gate gate = new Gate(); failure.deletionGate = gate;
        var worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "image-removal-race"));
        try {
            var removal = worker.submit(() -> {
                if (osiv) withRequestPersistenceContext(() -> { library.delete(assetId, username); return null; });
                else library.delete(assetId, username);
                return null;
            });
            assertThat(gate.entered.await(10, TimeUnit.SECONDS)).isTrue();
            library.finalizeUpload(assetId,
                    new uk.gegc.quizmaker.features.media.api.dto.MediaUploadCompleteRequest(640, 480, null), username);
            UUID question = questionService.createQuestion(username, request(assetId));
            var saved = acquire(question);
            gate.release.countDown(); removal.get(10, TimeUnit.SECONDS);
            var asset = assets.findById(assetId).orElseThrow();
            assertThat(asset.getStatus()).isEqualTo(MediaAssetStatus.READY);
            assertThat(asset.isLibraryRemoved()).isTrue();
            assertThat(library.getByIdForResolution(assetId)).isPresent();
            assertThat(acquire(question)).isEqualTo(saved);
            assertThat(questionService.getQuestion(question, SecurityContextHolder.getContext().getAuthentication())
                    .getAttachment().cdnUrl()).endsWith(saved.objectKey());
            assertThat(storage.content(saved.objectKey())).isEqualTo("A");
            org.mockito.Mockito.verify(unusedLegacyStorage, org.mockito.Mockito.never()).deleteObject(
                    org.mockito.ArgumentMatchers.any(software.amazon.awssdk.services.s3.model.DeleteObjectRequest.class));
        } finally {
            gate.release.countDown(); failure.deletionGate = null;
            worker.shutdownNow(); assertThat(worker.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void deletionBeforeFinalizationCannotBecomeASavedImage() {
        tx.executeWithoutResult(s -> assets.findById(assetId).orElseThrow().setStatus(MediaAssetStatus.UPLOADING));
        library.delete(assetId, username);
        assertThat(assets.findById(assetId).orElseThrow().getStatus()).isEqualTo(MediaAssetStatus.DELETED);
        assertThatThrownBy(() -> library.finalizeUpload(assetId,
                new uk.gegc.quizmaker.features.media.api.dto.MediaUploadCompleteRequest(640, 480, null), username))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> questionService.createQuestion(username, request(assetId))).isInstanceOf(ValidationException.class);
        assertThat(questions.count()).isZero(); assertThat(bindings.count()).isZero();
        verifyNoInteractions(unusedLegacyStorage);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void unchangedLegacyReferenceAdoptsRetainedVersionWithoutGrantingNewSelection(boolean inline) {
        UUID question = legacyQuestion(inline);
        assertThat(bindings.findAllByQuestionId(question)).isEmpty();
        assertThat(versions.findByAssetId(assetId)).isEmpty();
        library.delete(assetId, username);
        var version = versions.findByAssetId(assetId).orElseThrow();
        int providerCalls = storage.calls.get();
        storage.sources.put("source/" + assetId, "B"); storage.unavailable = true;
        var edit = update(inline ? null : assetId);
        if (inline) edit.setContent(legacyContent(true));
        edit.setQuestionText("Legacy draft edited after removal");
        var edited = questionService.updateQuestion(username, question, edit);
        assertThat(edited.getQuestionText()).isEqualTo(edit.getQuestionText());
        var binding = bindings.findAllByQuestionId(question);
        assertThat(binding).hasSize(1);
        assertThat(binding.get(0).getImageVersionId()).isEqualTo(version.getId());
        assertThat(storage.content(version.getObjectKey())).isEqualTo("A");
        assertThat(storage.calls.get()).isEqualTo(providerCalls);
        questionService.updateQuestion(username, question, edit);
        assertThat(bindings.findAllByQuestionId(question).get(0).getId()).isEqualTo(binding.get(0).getId());
        assertThatThrownBy(() -> questionService.createQuestion(username, request(assetId))).isInstanceOf(ValidationException.class);
        var clear = update(null); clear.setClearAttachment(true);
        questionService.updateQuestion(username, question, clear);
        assertThatThrownBy(() -> questionService.updateQuestion(username, question, edit)).isInstanceOf(ValidationException.class);
        assertThat(questions.findById(question).orElseThrow().getAttachmentAssetId()).isNull();
        assertThat(questions.findById(question).orElseThrow().getContent()).doesNotContain(assetId.toString());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void cachedQuestionCannotReattachAnImageDetachedByAnotherTransaction(boolean legacy) throws Exception {
        UUID question = legacy ? legacyQuestion(false) : questionService.createQuestion(username, request(assetId));
        library.delete(assetId, username);
        var worker = Executors.newSingleThreadExecutor();
        try {
            assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
                assertThat(questions.findById(question).orElseThrow().getAttachmentAssetId()).isEqualTo(assetId);
                try {
                    worker.submit(() -> {
                        var clear = update(null); clear.setClearAttachment(true);
                        questionService.updateQuestion(username, question, clear);
                        assertThat(questions.findById(question).orElseThrow().getAttachmentAssetId()).isNull();
                    }).get(10, TimeUnit.SECONDS);
                } catch (Exception e) { throw new AssertionError(e); }
                var edit = update(assetId); edit.setQuestionText("Stale tab tries to restore A");
                questionService.updateQuestion(username, question, edit);
            })).isInstanceOf(ValidationException.class);
            var stored = questions.findById(question).orElseThrow();
            assertThat(stored.getAttachmentAssetId()).isNull();
            assertThat(stored.getQuestionText()).isNotEqualTo("Stale tab tries to restore A");
            assertThat(bindings.findAllByQuestionId(question)).hasSize(legacy ? 0 : 1);
            library.restore(assetId, username);
            questionService.updateQuestion(username, question, update(assetId));
            assertThat(acquire(question).assetId()).isEqualTo(assetId);
        } finally { worker.shutdownNow(); assertThat(worker.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
    }

    @Test void refreshingQuestionPreservesUnrelatedWritesInCallerTransaction() {
        UUID question = questionService.createQuestion(username, request(assetId));
        library.delete(assetId, username);
        UUID categoryId = tx.execute(s -> {
            questions.findById(question).orElseThrow();
            var category = categories.findAll().get(0);
            category.setDescription("Unrelated caller update");
            var edit = update(assetId); edit.setQuestionText("Question updated in caller transaction");
            questionService.updateQuestion(username, question, edit);
            return category.getId();
        });
        assertThat(categories.findById(categoryId).orElseThrow().getDescription()).isEqualTo("Unrelated caller update");
        assertThat(questions.findById(question).orElseThrow().getQuestionText()).isEqualTo("Question updated in caller transaction");
        assertThat(acquire(question).assetId()).isEqualTo(assetId);
    }

    @Test void legacyBindingAdoptionRollsBackWithTheQuestionAndCanBeRetried() {
        UUID question = legacyQuestion(false);
        library.delete(assetId, username);
        UUID version = versions.findByAssetId(assetId).orElseThrow().getId();
        var edit = update(assetId); edit.setQuestionText("Legacy edit with new binding");
        failure.armed = true;
        assertThatThrownBy(() -> questionService.updateQuestion(username, question, edit))
                .isInstanceOf(IllegalStateException.class).hasMessage("injected after binding flush");
        assertThat(failure.reached).isTrue();
        assertThat(bindings.findAllByQuestionId(question)).isEmpty();
        assertThat(questions.findById(question).orElseThrow().getQuestionText()).isEqualTo("Legacy draft");
        assertThat(versions.findByAssetId(assetId).orElseThrow().getId()).isEqualTo(version);
        failure.armed = false;
        questionService.updateQuestion(username, question, edit);
        assertThat(acquire(question).versionId()).isEqualTo(version);
        assertThat(questions.findById(question).orElseThrow().getQuestionText()).isEqualTo(edit.getQuestionText());
    }

    @Test void cachedQuestionDeletedByAnotherTransactionCannotBeEdited() throws Exception {
        UUID question = questionService.createQuestion(username, request(assetId));
        library.delete(assetId, username);
        var worker = Executors.newSingleThreadExecutor();
        try {
            assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
                questions.findById(question).orElseThrow();
                try {
                    worker.submit(() -> questionService.deleteQuestion(username, question)).get(10, TimeUnit.SECONDS);
                } catch (Exception e) { throw new AssertionError(e); }
                questionService.updateQuestion(username, question, update(assetId));
            })).isInstanceOf(ResourceNotFoundException.class);
            assertThat(questions.findById(question)).isEmpty();
            assertThat(bindings.findAllByQuestionId(question)).hasSize(1);
        } finally { worker.shutdownNow(); assertThat(worker.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
    }


    @Autowired uk.gegc.quizmaker.features.tag.domain.repository.TagRepository importTags;
    @Autowired QuestionHandlerFactory importHandlers;
    @Autowired uk.gegc.quizmaker.features.user.domain.repository.PermissionRepository importPermissions;

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void importingRemovedImageCannotCreateALegacyGrant(boolean foreignOwner) throws Exception {
        library.delete(assetId, username);
        if (foreignOwner) {
            username = "import-" + UUID.randomUUID().toString().substring(0, 12);
            tx.executeWithoutResult(s -> {
                var importer = new User(); importer.setUsername(username); importer.setEmail(username + "@example.invalid");
                importer.setHashedPassword("test-only"); importer.setActive(true); importer.setRoles(new HashSet<>());
                importer.setCreatedAt(LocalDateTime.of(2026, 10, 23, 12, 0)); importer.setPasswordChangedAt(importer.getCreatedAt());
                users.saveAndFlush(importer);
            });
            authenticate(username);
        }
        grantImportPermission();
        var result = importImages(List.of(assetId), false, UpsertStrategy.CREATE_ONLY, null);
        assertThat(result.created()).isZero();
        assertThat(result.failed()).isEqualTo(1);
        assertThat(questions.count()).isZero();
        assertThat(quizzes.count()).isEqualTo(1);
        assertThat(bindings.count()).isZero();
        assertThat(result.errors().get(0).code()).isEqualTo(foreignOwner ? "ForbiddenException" : "ValidationException");
    }


    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(UpsertStrategy.class)
    void authorizedImportSurvivesLaterRemovalAndCanAcquireItsBinding(UpsertStrategy strategy) throws Exception {
        grantImportPermission();
        var result = importImages(List.of(assetId), false, strategy,
                strategy == UpsertStrategy.UPSERT_BY_ID ? quizId : null);
        assertThat(result.errors()).isEmpty();
        assertThat(result.created() + result.updated()).isEqualTo(1);
        UUID question = questions.findAll().get(0).getId();
        library.delete(assetId, username);
        questionService.updateQuestion(username, question, update(assetId));
        assertThat(storage.content(acquire(question).objectKey())).isEqualTo("A");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(UpsertStrategy.class)
    void everyImportStrategyRejectsRemovedImageSelections(UpsertStrategy strategy) throws Exception {
        grantImportPermission(); library.delete(assetId, username);
        var result = importImages(List.of(assetId), false, strategy,
                strategy == UpsertStrategy.UPSERT_BY_ID ? UUID.randomUUID() : null);
        assertThat(result.failed()).isEqualTo(1); assertThat(result.created()).isZero();
        assertThat(result.errors().get(0).code()).isEqualTo("ValidationException");
        assertThat(questions.count()).isZero(); assertThat(bindings.count()).isZero();
    }

    @Test void dryRunChecksImageRightsWithoutCreatingRowsOrCallingStorage() throws Exception {
        grantImportPermission();
        assertThat(importImages(List.of(assetId), true, UpsertStrategy.CREATE_ONLY, null).failed()).isZero();
        assertThat(questions.count()).isZero(); assertThat(versions.count()).isZero();
        assertThat(storage.calls.get()).isZero();
        library.delete(assetId, username);
        int calls = storage.calls.get();
        var denied = importImages(List.of(assetId), true, UpsertStrategy.CREATE_ONLY, null);
        assertThat(denied.failed()).isEqualTo(1); assertThat(denied.created()).isZero();
        assertThat(denied.errors().get(0).code()).isEqualTo("ValidationException");
        assertThat(questions.count()).isZero(); assertThat(bindings.count()).isZero();
        assertThat(storage.calls.get()).isEqualTo(calls);
    }

    @Test void unavailableImageInSkippedDuplicateDoesNotChangeSkipSemantics() throws Exception {
        grantImportPermission(); library.delete(assetId, username);
        var result = importImages(List.of(assetId), false, UpsertStrategy.SKIP_ON_DUPLICATE, quizId);
        assertThat(result.skipped()).isEqualTo(1); assertThat(result.errors()).isEmpty();
        assertThat(questions.count()).isZero(); assertThat(bindings.count()).isZero();
    }

    @Test void availableForeignImageRequiresTheExistingMediaAdministratorPermission() throws Exception {
        grantImportPermission();
        tx.executeWithoutResult(s -> assets.findById(assetId).orElseThrow().setCreatedBy("other-owner"));
        var denied = importImages(List.of(assetId), false, UpsertStrategy.CREATE_ONLY, null);
        assertThat(denied.failed()).isEqualTo(1);
        assertThat(denied.errors().get(0).code()).isEqualTo("ForbiddenException");
        assertThat(questions.count()).isZero();
        tx.executeWithoutResult(s -> {
            var permission = importPermissions.findByPermissionName("MEDIA_ADMIN").orElseGet(() -> {
                var added = new uk.gegc.quizmaker.features.user.domain.model.Permission();
                added.setPermissionName("MEDIA_ADMIN"); added.setResource("media"); added.setAction("admin");
                return importPermissions.saveAndFlush(added);
            });
            var role = new uk.gegc.quizmaker.features.user.domain.model.Role();
            role.setRoleName("import-admin-" + UUID.randomUUID().toString().substring(0, 12)); role.setPermissions(Set.of(permission));
            users.findByUsername(username).orElseThrow().getRoles().add(roles.saveAndFlush(role));
        });
        assertThat(importImages(List.of(assetId), false, UpsertStrategy.CREATE_ONLY, null).created()).isEqualTo(1);
        library.delete(assetId, username);
        assertThat(importImages(List.of(assetId), false, UpsertStrategy.CREATE_ONLY, null).failed()).isEqualTo(1);
    }

    @Test void inlineImageSelectionsAreCheckedAndPartialImportKeepsOnlyTheValidQuiz() throws Exception {
        grantImportPermission(); library.delete(assetId, username);
        UUID available = tx.execute(s -> insertAsset(username));
        var denied = importDto(List.of(assetId), null, "Invalid inline image", true);
        var allowed = importDto(List.of(available), null, "Valid inline image", true);
        var result = importBatch(List.of(denied, allowed), QuizImportOptions.defaults(10));
        assertThat(result.failed()).isEqualTo(1); assertThat(result.created()).isEqualTo(1);
        assertThat(result.errors().get(0).index()).isZero();
        assertThat(questions.findAll()).hasSize(1).allSatisfy(question -> {
            assertThat(question.getContent()).contains(available.toString()).doesNotContain(assetId.toString());
        });
        assertThat(quizzes.count()).isEqualTo(2); assertThat(bindings.count()).isZero();
    }

    @Test void importFailureAfterActualQuestionWritesRollsBackTheWholeQuiz() throws Exception {
        grantImportPermission(); failure.failImport = true;
        try {
            var result = importImages(List.of(assetId), false, UpsertStrategy.CREATE_ONLY, null);
            assertThat(result.failed()).isEqualTo(1); assertThat(result.created()).isZero();
            assertThat(failure.importFailureReached).isTrue();
            assertThat(questions.count()).isZero(); assertThat(quizzes.count()).isEqualTo(1);
            assertThat(bindings.count()).isZero();
        } finally { failure.failImport = false; }
        assertThat(importImages(List.of(assetId), false, UpsertStrategy.CREATE_ONLY, null).created()).isEqualTo(1);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void importReadsCurrentMediaStateEvenWithAnOsivCachedEntity(boolean changeOwner) throws Exception {
        grantImportPermission(); images.prepare(Set.of(assetId), username);
        var worker = Executors.newSingleThreadExecutor();
        try {
            var result = withRequestPersistenceContext(() -> {
                library.getByIdForValidation(assetId, username);
                worker.submit(() -> {
                    if (changeOwner) tx.executeWithoutResult(s -> assets.findById(assetId).orElseThrow().setCreatedBy("other-owner"));
                    else library.delete(assetId, username);
                }).get(10, TimeUnit.SECONDS);
                return importImages(List.of(assetId), false, UpsertStrategy.CREATE_ONLY, null);
            });
            assertThat(result.failed()).isEqualTo(1); assertThat(questions.count()).isZero();
            assertThat(result.errors().get(0).code()).isEqualTo(changeOwner ? "ForbiddenException" : "ValidationException");
            assertThat(bindings.count()).isZero();
        } finally { worker.shutdownNow(); assertThat(worker.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
    }

    @Test void importHoldsAssetLocksUntilItsQuestionWriteCommits() throws Exception {
        grantImportPermission(); images.prepare(Set.of(assetId), username);
        Gate gate = new Gate(); failure.importGate = gate;
        var workers = Executors.newFixedThreadPool(2);
        try {
            var imported = workers.submit(() -> {
                authenticate(username);
                try { return importImages(List.of(assetId), false, UpsertStrategy.CREATE_ONLY, null); }
                finally { SecurityContextHolder.clearContext(); }
            });
            assertThat(gate.entered.await(10, TimeUnit.SECONDS)).isTrue();
            var removed = workers.submit(() -> library.delete(assetId, username));
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            boolean blocked = false;
            while (System.nanoTime() < until) {
                blocked = admin.queryForObject("""
                        SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                        JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID = w.BLOCKING_ENGINE_LOCK_ID
                        WHERE l.OBJECT_SCHEMA = ? AND l.OBJECT_NAME = 'media_assets'
                        """, Integer.class, schema) > 0;
                if (blocked) break;
                Thread.sleep(10);
            }
            assertThat(blocked).as("Removal must actually wait on the importing transaction's image lock").isTrue();
            gate.release.countDown();
            assertThat(imported.get(10, TimeUnit.SECONDS).created()).isEqualTo(1);
            removed.get(10, TimeUnit.SECONDS);
            UUID question = questions.findAll().get(0).getId();
            assertThat(assets.findById(assetId).orElseThrow().isLibraryRemoved()).isTrue();
            questionService.updateQuestion(username, question, update(assetId));
            assertThat(storage.content(acquire(question).objectKey())).isEqualTo("A");
        } finally {
            gate.release.countDown(); failure.importGate = null;
            workers.shutdownNow(); assertThat(workers.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void importImageSelectionQueriesAreBatchedForFiveAndTenDistinctAssets() {
        grantImportPermission();
        var ids = tx.execute(s -> java.util.stream.IntStream.range(0, 10).mapToObj(i -> insertAsset(username)).toList());
        var stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        tx.executeWithoutResult(s -> images.validateNewSelections(ids.subList(0, 5), username));
        long five = stats.getPrepareStatementCount();
        stats.clear();
        tx.executeWithoutResult(s -> images.validateNewSelections(ids, username));
        assertThat(stats.getPrepareStatementCount()).isEqualTo(five).isLessThanOrEqualTo(3);
        assertThat(storage.calls.get()).isZero();
    }

    @Test void questionCopyGrantIsSpecificAndPreservesAnEditableImageBoundCopy() {
        var fixture = copyFixture();
        var scope = fixture.scope();
        authenticate(fixture.recipient());
        UUID command = UUID.randomUUID();
        assertCopyDenied(() -> questionCopies.copy(scope, command));

        authenticate(username);
        UUID grant = UUID.randomUUID();
        questionCopies.grant(scope, fixture.recipientId(), grant);
        authenticate(fixture.recipient());
        var copy = questionCopies.copy(scope, command);
        assertThat(copy.questionId()).isNotEqualTo(scope.questionId());
        assertThat(questionCopies.copy(scope, command)).isEqualTo(copy);
        var auth = SecurityContextHolder.getContext().getAuthentication();
        var originalDetail = questionService.getQuestion(scope.questionId(), auth);
        var copyDetail = questionService.getQuestion(copy.questionId(), auth);
        assertThat(originalDetail.getCopied()).isNull();
        assertThat(copyDetail.getCopied()).isTrue();
        assertThat(copyDetail.getQuestionText()).isEqualTo(originalDetail.getQuestionText());
        assertThat(copyDetail.getContent()).isEqualTo(originalDetail.getContent());
        var mapper = new ObjectMapper().findAndRegisterModules();
        assertThat(mapper.valueToTree(originalDetail).has("copied")).isFalse();
        assertThat(mapper.valueToTree(copyDetail).path("copied").isBoolean()).isTrue();
        assertThat(mapper.valueToTree(copyDetail).has("sourceQuestionId")).isFalse();
        assertThat(mapper.valueToTree(copyDetail).has("sourceQuestionRevisionId")).isFalse();
        var copiedImage = bindings.findAllByQuestionId(copy.questionId());
        assertThat(copiedImage).singleElement().satisfies(binding ->
                assertThat(binding.getImageVersionId()).isEqualTo(fixture.imageVersion()));
        assertThat(sql.queryForObject("SELECT question_text FROM question_revisions WHERE id=UUID_TO_BIN(?)",
                String.class, copy.sourceQuestionRevisionId().toString())).isEqualTo(request(assetId).getQuestionText());
        assertThat(sql.queryForList("SELECT BIN_TO_UUID(quiz_id) FROM quiz_questions WHERE question_id=UUID_TO_BIN(?)",
                String.class, copy.questionId().toString())).containsExactly(scope.quizId().toString());
        String editedText = "The independent copy has been edited";
        var update = update(assetId);
        update.setQuestionText(editedText);
        assertThat(questionService.updateQuestion(fixture.recipient(), copy.questionId(), update).getCopied()).isTrue();
        assertThat(questions.findById(copy.questionId()).orElseThrow().getQuestionText()).isEqualTo(editedText);
        assertThat(questions.findById(scope.questionId()).orElseThrow().getQuestionText()).isEqualTo(request(assetId).getQuestionText());

        authenticate(username);
        library.delete(assetId, username);
        UUID revoke = UUID.randomUUID();
        questionCopies.revoke(scope, fixture.recipientId(), revoke);
        questionCopies.grant(scope, fixture.recipientId(), grant); // Old acknowledgement cannot restore authority.
        authenticate(fixture.recipient());
        assertCopyDenied(() -> questionCopies.copy(scope, command));
        assertCopyDenied(() -> questionCopies.copy(scope, UUID.randomUUID()));
        assertThat(images.acquireForPublication(copy.questionId(), Set.of(assetId), () ->
                assertThat(questions.findById(copy.questionId()).orElseThrow().getSourceOwnerId())
                        .isEqualTo(fixture.recipientId())).get(assetId).versionId()).isEqualTo(fixture.imageVersion());
        assertThat(storage.copies.get()).isEqualTo(1);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(QuestionType.class)
    void questionCopyRetainsTheAuthoringPayloadForEverySupportedFamily(QuestionType type) throws Exception {
        grantImportPermission();
        var request = request(type == QuestionType.HOTSPOT ? assetId : null);
        request.setType(type);
        request.setContent(QuestionContracts.example(type, QuestionContracts.View.AUTHOR));
        UUID original = questionService.createQuestion(username, request);
        var copy = questionCopies.copy(new Scope(quizId, original), UUID.randomUUID());
        var originalQuestion = questions.findById(original).orElseThrow();
        var copyQuestion = questions.findById(copy.questionId()).orElseThrow();
        var mapper = new ObjectMapper();
        assertThat(copyQuestion.getType()).isEqualTo(type);
        assertThat(mapper.readTree(copyQuestion.getContent())).isEqualTo(mapper.readTree(originalQuestion.getContent()));
        if (type == QuestionType.HOTSPOT) {
            assertThat(bindings.findAllByQuestionId(copy.questionId())).singleElement().satisfies(binding ->
                    assertThat(binding.getImageVersionId()).isEqualTo(bindings.findAllByQuestionId(original).get(0).getImageVersionId()));
        }
    }

    @Test void questionCopyReadsRetainedImagesInBatchesInsteadOfPerBinding() {
        grantImportPermission();
        UUID oneImage = questionService.createQuestion(username, request(assetId));
        var manyImages = request(assetId);
        manyImages.setType(QuestionType.MCQ_SINGLE);
        var content = new ObjectMapper().createObjectNode();
        var options = content.putArray("options");
        for (int i = 0; i < 5; i++) {
            UUID optionImage = tx.execute(s -> insertAsset(username));
            options.addObject().put("id", "option-" + i).put("text", "Option " + i).put("correct", i == 0)
                    .putObject("media").put("assetId", optionImage.toString());
        }
        manyImages.setContent(content);
        UUID sixImages = questionService.createQuestion(username, manyImages);

        var statistics = emf.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        var oneCopy = questionCopies.copy(new Scope(quizId, oneImage), UUID.randomUUID());
        long oneBindingStatements = statistics.getPrepareStatementCount();
        assertThat(statistics.getEntityInsertCount()).isEqualTo(1);
        statistics.clear();
        var sixCopy = questionCopies.copy(new Scope(quizId, sixImages), UUID.randomUUID());
        assertThat(statistics.getEntityInsertCount()).isEqualTo(6);
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(oneBindingStatements).isLessThanOrEqualTo(5);
        assertThat(bindings.findAllByQuestionId(oneCopy.questionId())).hasSize(1);
        assertThat(bindings.findAllByQuestionId(sixCopy.questionId())).hasSize(6);
    }

    @Test void questionCopyDoesNotChangeTheQuestionListOfAPublishedLegacyQuiz() {
        grantImportPermission();
        UUID original = questionService.createQuestion(username, request(null));
        var scope = new Scope(quizId, original);
        UUID command = UUID.randomUUID();
        var existing = questionCopies.copy(scope, command);
        tx.executeWithoutResult(s -> quizzes.findById(quizId).orElseThrow().setStatus(QuizStatus.PUBLISHED));
        assertCopyDenied(() -> questionCopies.copy(scope, UUID.randomUUID()));
        assertThat(questionCopies.copy(scope, command)).isEqualTo(existing);
        assertThat(questions.findAllByQuizId_IdOrderById(quizId)).extracting(Question::getId)
                .containsExactlyInAnyOrder(original, existing.questionId());
    }

    @Test void questionCopyRequiresTheSourceGrantEvenWithExistingModeratorAuthoringAccess() {
        var fixture = copyFixture();
        tx.executeWithoutResult(s -> {
            var owner = users.findByUsername(username).orElseThrow();
            sql.update("UPDATE quizzes SET creator_id=UUID_TO_BIN(?) WHERE quiz_id=UUID_TO_BIN(?)",
                    owner.getId().toString(), quizId.toString());
            users.findById(fixture.recipientId()).orElseThrow().getRoles()
                    .add(roles.findByRoleNameWithPermissions("ROLE_MODERATOR").orElseThrow());
        });
        authenticate(fixture.recipient());
        UUID command = UUID.randomUUID();
        assertCopyDenied(() -> questionCopies.copy(fixture.scope(), command));
        authenticate(username);
        questionCopies.grant(fixture.scope(), fixture.recipientId(), UUID.randomUUID());
        authenticate(fixture.recipient());
        var copy = questionCopies.copy(fixture.scope(), command);
        assertThat(questions.findById(copy.questionId()).orElseThrow().getSourceOwnerId()).isEqualTo(fixture.recipientId());
    }

    @Test void questionCopyRequiresPrivateQuizReadAccessEvenWithQuestionAdminAndAnExistingGrant() {
        var fixture = copyFixture();
        var scope = fixture.scope();
        questionCopies.grant(scope, fixture.recipientId(), UUID.randomUUID());
        tx.executeWithoutResult(s -> {
            var owner = users.findByUsername(username).orElseThrow();
            sql.update("UPDATE quizzes SET creator_id=UUID_TO_BIN(?) WHERE quiz_id=UUID_TO_BIN(?)",
                    owner.getId().toString(), quizId.toString());
            addPermissionRole(fixture.recipientId(), "QUESTION_ADMIN");
        });
        assertCopyDenied(() -> questionCopies.grant(scope, fixture.recipientId(), UUID.randomUUID()));
        authenticate(fixture.recipient());
        var auth = SecurityContextHolder.getContext().getAuthentication();
        var page = org.springframework.data.domain.PageRequest.of(0, 10);
        assertThatThrownBy(() -> questionService.getQuestion(scope.questionId(), auth))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> questionService.listQuestions(scope.quizId(), page, auth))
                .isInstanceOf(ForbiddenException.class);
        UUID command = UUID.randomUUID();
        assertCopyDenied(() -> questionCopies.copy(scope, command));
        assertThat(questions.count()).isOne();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM question_copy_commands WHERE operation='COPY'",
                Integer.class)).isZero();

        tx.executeWithoutResult(s -> addPermissionRole(fixture.recipientId(), "QUIZ_ADMIN"));
        var copy = questionCopies.copy(scope, command);
        assertThat(questionService.getQuestion(copy.questionId(), auth).getCopied()).isTrue();
        assertThat(questionService.listQuestions(scope.quizId(), page, auth).getContent())
                .anySatisfy(item -> {
                    assertThat(item.getId()).isEqualTo(copy.questionId());
                    assertThat(item.getCopied()).isTrue();
                });
    }

    @Test void readOnlyViewersOfAPublishedQuizDoNotReceiveCopyMetadata() {
        var fixture = copyFixture();
        var scope = fixture.scope();
        questionCopies.grant(scope, fixture.recipientId(), UUID.randomUUID());
        authenticate(fixture.recipient());
        var copy = questionCopies.copy(scope, UUID.randomUUID());
        tx.executeWithoutResult(s -> {
            var quiz = quizzes.findById(scope.quizId()).orElseThrow();
            quiz.setStatus(QuizStatus.PUBLISHED);
            quiz.setVisibility(Visibility.PUBLIC);
        });
        authenticate(username); // Owns the source question, but can only read this quiz.
        var auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(questionService.getQuestion(copy.questionId(), auth).getCopied()).isNull();
        assertThat(questionService.listQuestions(scope.quizId(), org.springframework.data.domain.PageRequest.of(0, 10), auth)
                .getContent()).hasSize(2).allSatisfy(item -> assertThat(item.getCopied()).isNull());
    }

    @Test void publishedPublicQuizPreservesCopyReceiptsAndConflictsAfterLosingQuizAdmin() {
        var fixture = copyFixture();
        var scope = fixture.scope();
        Long moderationRole = tx.execute(s -> {
            var owner = users.findByUsername(username).orElseThrow();
            sql.update("UPDATE quizzes SET creator_id=UUID_TO_BIN(?) WHERE quiz_id=UUID_TO_BIN(?)",
                    owner.getId().toString(), quizId.toString());
            addPermissionRole(fixture.recipientId(), "QUESTION_ADMIN");
            return addPermissionRole(fixture.recipientId(), "QUIZ_ADMIN");
        });
        UUID secondSource = questionService.createQuestion(username, request(null));
        var secondScope = new Scope(quizId, secondSource);
        questionCopies.grant(scope, fixture.recipientId(), UUID.randomUUID());
        questionCopies.grant(secondScope, fixture.recipientId(), UUID.randomUUID());
        authenticate(fixture.recipient());
        UUID command = UUID.randomUUID();
        UUID secondCommand = UUID.randomUUID();
        var receipt = questionCopies.copy(scope, command);
        var secondReceipt = questionCopies.copy(secondScope, secondCommand);

        tx.executeWithoutResult(s -> {
            var quiz = quizzes.findById(quizId).orElseThrow();
            quiz.setStatus(QuizStatus.PUBLISHED);
            quiz.setVisibility(Visibility.PUBLIC);
        });
        assertCopyConflict(() -> questionCopies.copy(secondScope, command));
        tx.executeWithoutResult(s -> users.findById(fixture.recipientId()).orElseThrow().getRoles()
                .removeIf(role -> role.getRoleId().equals(moderationRole)));
        var auth = SecurityContextHolder.getContext().getAuthentication();
        var page = org.springframework.data.domain.PageRequest.of(0, 10);
        assertThat(questionService.getQuestion(scope.questionId(), auth).getId()).isEqualTo(scope.questionId());
        assertThat(questionService.getQuestion(receipt.questionId(), auth).getId()).isEqualTo(receipt.questionId());
        assertThat(questionService.listQuestions(quizId, page, auth).getTotalElements()).isEqualTo(4);
        assertThat(questionCopies.copy(scope, command)).isEqualTo(receipt);
        assertThat(questionCopies.copy(secondScope, secondCommand)).isEqualTo(secondReceipt);
        assertCopyConflict(() -> questionCopies.copy(secondScope, command));
        assertCopyDenied(() -> questionCopies.copy(scope, UUID.randomUUID()));
        assertThat(questions.findAllByQuizId_IdOrderById(quizId)).extracting(Question::getId)
                .containsExactlyInAnyOrder(scope.questionId(), receipt.questionId(), secondSource, secondReceipt.questionId());
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM question_copy_commands WHERE operation='COPY'",
                Integer.class)).isEqualTo(2);

        tx.executeWithoutResult(s -> quizzes.findById(quizId).orElseThrow().setVisibility(Visibility.PRIVATE));
        assertCopyDenied(() -> questionCopies.copy(scope, command));
        assertCopyDenied(() -> questionCopies.copy(secondScope, command));
        tx.executeWithoutResult(s -> quizzes.findById(quizId).orElseThrow().setVisibility(Visibility.PUBLIC));

        authenticate(username);
        questionCopies.revoke(secondScope, fixture.recipientId(), UUID.randomUUID());
        authenticate(fixture.recipient());
        assertThat(questionService.getQuestion(secondReceipt.questionId(), auth).getId()).isEqualTo(secondReceipt.questionId());
        assertCopyDenied(() -> questionCopies.copy(secondScope, secondCommand));
        assertCopyDenied(() -> questionCopies.copy(secondScope, command));
        assertThat(questionCopies.copy(scope, command)).isEqualTo(receipt);
    }

    @Test void copyCreatorWithoutQuestionUpdateSeesTheMarkerOnTheCardAndList() {
        grantImportPermission();
        UUID original = questionService.createQuestion(username, request(null));
        tx.executeWithoutResult(s -> {
            var creator = users.findByUsername(username).orElseThrow();
            creator.getRoles().clear();
            addPermissionRole(creator.getId(), "QUESTION_READ", "QUESTION_CREATE", "QUIZ_UPDATE");
        });
        assertThat(permissions.hasPermission(PermissionName.QUESTION_UPDATE)).isFalse();
        var copy = questionCopies.copy(new Scope(quizId, original), UUID.randomUUID());
        var auth = SecurityContextHolder.getContext().getAuthentication();
        var page = org.springframework.data.domain.PageRequest.of(0, 10);
        var source = questionService.getQuestion(original, auth);
        var copied = questionService.getQuestion(copy.questionId(), auth);
        assertThat(source.getCopied()).isNull();
        assertThat(copied.getQuestionText()).isEqualTo(source.getQuestionText());
        assertThat(copied.getCopied()).isTrue();
        assertThat(questionService.listQuestions(quizId, page, auth).getContent()).hasSize(2).allSatisfy(item -> {
            if (item.getId().equals(copy.questionId())) {
                assertThat(item.getCopied()).isTrue();
            } else {
                assertThat(item.getId()).isEqualTo(original);
                assertThat(item.getCopied()).isNull();
            }
        });
    }

    private Long addPermissionRole(UUID recipient, String... permissionNames) {
        var role = new uk.gegc.quizmaker.features.user.domain.model.Role();
        role.setRoleName("copy-review-" + UUID.randomUUID());
        var granted = new HashSet<Permission>();
        for (String name : permissionNames) granted.add(importPermissions.findByPermissionName(name).orElseThrow());
        role.setPermissions(granted);
        users.findById(recipient).orElseThrow().getRoles().add(roles.saveAndFlush(role));
        return role.getRoleId();
    }

    @Test void questionCopyRevokeReplayCannotDisableANewerGrantAndChangedCommandConflicts() {
        var fixture = copyFixture();
        var scope = fixture.scope();
        UUID initialGrant = UUID.randomUUID();
        questionCopies.grant(scope, fixture.recipientId(), initialGrant);
        assertThatThrownBy(() -> questionCopies.revoke(scope, fixture.recipientId(), initialGrant))
                .isInstanceOfSatisfying(QuestionCopyException.class,
                        error -> assertThat(error.reason()).isEqualTo(QuestionCopyException.Reason.CONFLICT));
        UUID revoke = UUID.randomUUID();
        questionCopies.revoke(scope, fixture.recipientId(), revoke);
        questionCopies.grant(scope, fixture.recipientId(), UUID.randomUUID());
        questionCopies.revoke(scope, fixture.recipientId(), revoke);
        authenticate(fixture.recipient());
        UUID otherQuiz = tx.execute(s -> {
            Quiz quiz = new Quiz();
            quiz.setTitle("Different copy scope"); quiz.setDescription("Same question, separate quiz");
            quiz.setCreator(users.findById(fixture.recipientId()).orElseThrow());
            quiz.setCategory(quizzes.findById(quizId).orElseThrow().getCategory());
            quiz.setDifficulty(Difficulty.EASY); quiz.setEstimatedTime(5);
            quiz.setStatus(QuizStatus.DRAFT); quiz.setVisibility(Visibility.PRIVATE);
            quiz.setIsTimerEnabled(false); quiz.setIsRepetitionEnabled(false);
            var id = quizzes.saveAndFlush(quiz).getId();
            sql.update("INSERT INTO quiz_questions VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?))",
                    id.toString(), scope.questionId().toString());
            return id;
        });
        UUID command = UUID.randomUUID();
        assertCopyDenied(() -> questionCopies.copy(new Scope(otherQuiz, scope.questionId()), command));
        assertThat(questionCopies.copy(scope, command).questionId()).isNotNull();
        assertThat(questions.count()).isEqualTo(2);
    }

    @Test void questionCopyFailureAfterBindingRollsBackAllWritesAndExactRetryCommits() {
        var fixture = copyFixture();
        questionCopies.grant(fixture.scope(), fixture.recipientId(), UUID.randomUUID());
        authenticate(fixture.recipient());
        UUID command = UUID.randomUUID();
        failure.failCopy = true;
        assertThatThrownBy(() -> questionCopies.copy(fixture.scope(), command))
                .isInstanceOf(IllegalStateException.class).hasMessage("injected after question copy binding");
        assertThat(failure.copyReached).isTrue();
        assertThat(questions.count()).isEqualTo(1);
        assertThat(bindings.count()).isEqualTo(1);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM question_revisions", Integer.class)).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM question_copy_commands WHERE operation='COPY'", Integer.class)).isZero();
        failure.failCopy = false;
        assertThat(questionCopies.copy(fixture.scope(), command).questionId()).isNotNull();
        assertThat(questions.count()).isEqualTo(2);
        assertThat(bindings.count()).isEqualTo(2);
    }

    @Test void questionCopyHoldingTheSourceLockCommitsBeforeConcurrentRevocation() throws Exception {
        var fixture = copyFixture();
        questionCopies.grant(fixture.scope(), fixture.recipientId(), UUID.randomUUID());
        authenticate(fixture.recipient());
        UUID sibling = questionService.createQuestion(fixture.recipient(), request(null));
        authenticate(username);
        var gate = new Gate();
        var revokeStarted = new CountDownLatch(1);
        failure.copyHeldQuestion = fixture.scope().questionId();
        failure.copyGate = gate;
        var pool = Executors.newFixedThreadPool(3);
        try {
            var copying = pool.submit(() -> {
                authenticate(fixture.recipient());
                try {
                    return questionCopies.copy(fixture.scope(), UUID.randomUUID());
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            await(gate.entered);
            var revoking = pool.submit(() -> {
                authenticate(username);
                try {
                    revokeStarted.countDown();
                    questionCopies.revoke(fixture.scope(), fixture.recipientId(), UUID.randomUUID());
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            await(revokeStarted);
            awaitQuestionLockWait();
            assertThat(revoking.isDone()).isFalse();
            var siblingCopy = pool.submit(() -> {
                authenticate(fixture.recipient());
                try {
                    return questionCopies.copy(new Scope(quizId, sibling), UUID.randomUUID());
                } finally {
                    SecurityContextHolder.clearContext();
                }
            }).get(10, TimeUnit.SECONDS);
            assertThat(questions.findById(siblingCopy.questionId())).isPresent();
            assertThat(copying.isDone()).isFalse();
            assertThat(questions.count()).isEqualTo(3);
            gate.release.countDown();
            var copy = copying.get(10, TimeUnit.SECONDS);
            revoking.get(10, TimeUnit.SECONDS);
            assertThat(questions.findById(copy.questionId())).isPresent();
            authenticate(fixture.recipient());
            assertCopyDenied(() -> questionCopies.copy(fixture.scope(), UUID.randomUUID()));
        } finally {
            gate.release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private void awaitQuestionLockWait() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        do {
            boolean blocked = Boolean.TRUE.equals(admin.queryForObject("""
                    SELECT EXISTS (
                        SELECT 1 FROM performance_schema.data_lock_waits w
                        JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                        WHERE l.OBJECT_SCHEMA=? AND l.OBJECT_NAME='questions'
                    )
                    """, Boolean.class, schema));
            if (blocked) return;
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Revocation did not reach the locked question row");
    }

    private CopyFixture copyFixture() {
        grantImportPermission();
        UUID question = questionService.createQuestion(username, request(assetId));
        String recipient = "recipient-" + username;
        UUID recipientId = tx.execute(s -> {
            var user = new User();
            user.setUsername(recipient); user.setEmail(recipient + "@example.invalid");
            user.setHashedPassword("test-only"); user.setActive(true);
            user.setCreatedAt(LocalDateTime.of(2026, 10, 23, 12, 0)); user.setPasswordChangedAt(user.getCreatedAt());
            user.setRoles(new HashSet<>(List.of(roles.findByRoleNameWithPermissions("ROLE_QUIZ_CREATOR").orElseThrow())));
            var saved = users.saveAndFlush(user);
            sql.update("UPDATE quizzes SET creator_id=UUID_TO_BIN(?) WHERE quiz_id=UUID_TO_BIN(?)",
                    saved.getId().toString(), quizId.toString());
            return saved.getId();
        });
        UUID version = bindings.findAllByQuestionId(question).get(0).getImageVersionId();
        return new CopyFixture(new Scope(quizId, question), recipient, recipientId, version);
    }

    private static void assertCopyDenied(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(QuestionCopyException.class,
                error -> assertThat(error.reason()).isEqualTo(QuestionCopyException.Reason.NOT_FOUND));
    }

    private static void assertCopyConflict(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(QuestionCopyException.class,
                error -> assertThat(error.reason()).isEqualTo(QuestionCopyException.Reason.CONFLICT));
    }

    private record CopyFixture(Scope scope, String recipient, UUID recipientId, UUID imageVersion) { }

    private void grantImportPermission() {
        tx.executeWithoutResult(s -> users.findByUsername(username).orElseThrow().getRoles()
                .add(roles.findByRoleNameWithPermissions("ROLE_QUIZ_CREATOR").orElseThrow()));
        assertThat(permissions.hasPermission(uk.gegc.quizmaker.features.user.domain.model.PermissionName.QUIZ_CREATE)).isTrue();
        assertThat(permissions.hasPermission(uk.gegc.quizmaker.features.user.domain.model.PermissionName.MEDIA_ADMIN)).isFalse();
    }

    private uk.gegc.quizmaker.features.quiz.application.imports.QuizImportService importer() {
        var mapper = new ObjectMapper().findAndRegisterModules();
        var importMapper = new QuestionImportMapper(mapper);
        var policy = new uk.gegc.quizmaker.shared.security.AccessPolicy(permissions, null);
        return new uk.gegc.quizmaker.features.quiz.application.imports.impl.QuizImportServiceImpl(
                new uk.gegc.quizmaker.features.quiz.application.imports.ImportParserFactory(
                        new uk.gegc.quizmaker.features.quiz.application.imports.impl.JsonImportParser(mapper), null),
                new QuizImportValidationServiceImpl(importHandlers,
                        new ImportQuestionContentValidator(new QuestionSchemaRegistry(mapper),
                                importMapper, new JdbcImportQuestionContent(sql)), users, policy),
                new uk.gegc.quizmaker.features.quiz.application.imports.impl.ReferenceResolutionServiceImpl(categories, importTags),
                new uk.gegc.quizmaker.features.quiz.infra.mapping.QuizImportAssembler(),
                importMapper,
                new uk.gegc.quizmaker.features.quiz.application.imports.ContentHashUtil(mapper),
                quizzes, questions, categories, importTags,
                new uk.gegc.quizmaker.features.quiz.config.QuizDefaultsProperties(), users, policy, manager,
                new uk.gegc.quizmaker.features.quiz.application.QuizHashCalculator(),
                new uk.gegc.quizmaker.features.quiz.infra.mapping.QuizMapper(), images,
                org.springframework.orm.jpa.SharedEntityManagerCreator.createSharedEntityManager(emf), mapper);
    }

    private uk.gegc.quizmaker.features.quiz.api.dto.imports.ImportSummaryDto importImages(
            List<UUID> ids, boolean dryRun, UpsertStrategy strategy, UUID id) throws Exception {
        return importBatch(List.of(importDto(ids, id, "Imported image quiz", false)),
                new QuizImportOptions(strategy, dryRun, false, false, 10));
    }

    private uk.gegc.quizmaker.features.quiz.api.dto.imports.QuizImportDto importDto(
            List<UUID> ids, UUID id, String title, boolean inline) {
        var imageQuestions = ids.stream().map(image -> {
            var content = legacyContent(false);
            if (inline) content.putArray("illustrations").addObject().putObject("media").put("assetId", image.toString());
            return new uk.gegc.quizmaker.features.quiz.api.dto.imports.QuestionImportDto(
                    null, QuestionType.TRUE_FALSE, Difficulty.EASY, "Imported question", content,
                    null, null, null, inline ? null : new uk.gegc.quizmaker.shared.dto.MediaRefDto(image, null, null, null, null, null, null));
        }).toList();
        return new uk.gegc.quizmaker.features.quiz.api.dto.imports.QuizImportDto(
                1, id, title, "New imported copy", Visibility.PRIVATE,
                Difficulty.EASY, 5, List.of(), categories.findAll().get(0).getName(), null, imageQuestions, null, null);
    }

    private uk.gegc.quizmaker.features.quiz.api.dto.imports.ImportSummaryDto importBatch(
            List<uk.gegc.quizmaker.features.quiz.api.dto.imports.QuizImportDto> input, QuizImportOptions options) throws Exception {
        return importer().importQuizzes(new java.io.ByteArrayInputStream(new ObjectMapper().findAndRegisterModules()
                        .writeValueAsBytes(input)), ExportFormat.JSON_EDITABLE, options,
                SecurityContextHolder.getContext().getAuthentication());
    }

    private UUID legacyQuestion(boolean inline) {
        return tx.execute(s -> {
            var question = new Question(); question.setType(QuestionType.TRUE_FALSE); question.setDifficulty(Difficulty.EASY);
            question.setQuestionText("Legacy draft"); question.setContent(legacyContent(inline).toString());
            if (!inline) question.setAttachmentAssetId(assetId);
            question.setQuizId(List.of(quizzes.findById(quizId).orElseThrow()));
            return questions.saveAndFlush(question).getId();
        });
    }

    private com.fasterxml.jackson.databind.node.ObjectNode legacyContent(boolean inline) {
        var content = new ObjectMapper().createObjectNode().put("answer", true);
        if (inline) content.putObject("media").put("assetId", assetId.toString());
        return content;
    }

    private <T> T withRequestPersistenceContext(Callable<T> action) throws Exception {
        // Spring's default OSIV holds this same persistence context across service transactions.
        var entityManager = emf.createEntityManager();
        TransactionSynchronizationManager.bindResource(emf, new org.springframework.orm.jpa.EntityManagerHolder(entityManager));
        authenticate(username);
        try { return action.call(); }
        finally {
            SecurityContextHolder.clearContext();
            TransactionSynchronizationManager.unbindResource(emf);
            entityManager.close();
        }
    }

    private RetainedImageService.ImageReference acquire(UUID question) {
        return images.acquireForPublication(question, Set.of(assetId), () -> {
            // Fake publication consumer uses a real current author/resource permission check.
            var q = questions.findById(question).orElseThrow();
            assertThat(q.getQuizId()).anySatisfy(quiz -> assertThat(quiz.getCreator().getUsername()).isEqualTo(username));
            assertThat(q.getAttachmentAssetId()).isEqualTo(assetId);
        }).get(assetId);
    }
    private UUID insertAsset(String owner) {
        var asset = new MediaAsset(); var id = UUID.randomUUID(); asset.setId(id);
        asset.setKey("source/" + id); asset.setType(MediaAssetType.IMAGE); asset.setStatus(MediaAssetStatus.READY);
        asset.setMimeType("image/png"); asset.setSizeBytes(1L); asset.setWidth(640); asset.setHeight(480); asset.setCreatedBy(owner);
        assets.saveAndFlush(asset); storage.sources.put(asset.getKey(), "A"); return id;
    }
    private CreateQuestionRequest request(UUID image) {
        var r = new CreateQuestionRequest(); r.setType(QuestionType.TRUE_FALSE); r.setDifficulty(Difficulty.EASY);
        r.setQuestionText("Is this the saved image?"); r.setContent(new ObjectMapper().createObjectNode().put("answer", true));
        r.setAttachmentAssetId(image); r.setQuizIds(List.of(quizId)); return r;
    }
    private UpdateQuestionRequest update(UUID image) {
        var r = new UpdateQuestionRequest(); r.setType(QuestionType.TRUE_FALSE);
        r.setContent(new ObjectMapper().createObjectNode().put("answer", true)); r.setAttachmentAssetId(image); return r;
    }
    private static void authenticate(String name) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(name, null, List.of()));
    }
    private static void await(CountDownLatch latch) {
        try { if (!latch.await(10, TimeUnit.SECONDS)) throw new AssertionError("Latch timed out"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
    }
    static class Gate { final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1); }
    @org.aspectj.lang.annotation.Aspect
    static class BindingFailure {
        final JdbcTemplate sql;
        volatile boolean armed;
        volatile Gate deletionGate;
        @org.aspectj.lang.annotation.Around("execution(* uk.gegc.quizmaker.features.media.domain.repository.MediaAssetRepository.findByIdAndStatusNot(..))")
        public Object afterDeleteRead(org.aspectj.lang.ProceedingJoinPoint call) throws Throwable {
            Object result = call.proceed();
            Gate gate = deletionGate;
            if (gate != null && Thread.currentThread().getName().equals("image-removal-race")) {
                assertThat(((java.util.Optional<MediaAsset>) result).orElseThrow().getStatus()).isEqualTo(MediaAssetStatus.UPLOADING);
                gate.entered.countDown(); await(gate.release);
            }
            return result;
        }
        int expectedBindings = 1;
        final AtomicBoolean reached = new AtomicBoolean();
        final jakarta.persistence.EntityManager em;
        volatile Gate importGate;
        volatile boolean failImport;
        final AtomicBoolean importFailureReached = new AtomicBoolean();
        BindingFailure(JdbcTemplate sql, jakarta.persistence.EntityManager em) { this.sql = sql; this.em = em; }
        @org.aspectj.lang.annotation.Around("execution(* uk.gegc.quizmaker.features.media.application.RetainedImageService.validateNewSelections(..))")
        public Object afterImportSelectionCheck(org.aspectj.lang.ProceedingJoinPoint call) throws Throwable {
            Object result = call.proceed();
            Gate gate = importGate;
            if (gate != null) { gate.entered.countDown(); await(gate.release); }
            return result;
        }
        @org.aspectj.lang.annotation.Around("execution(* org.springframework.data.repository.CrudRepository.save(..)) && target(uk.gegc.quizmaker.features.quiz.domain.repository.QuizRepository)")
        public Object afterImportWrite(org.aspectj.lang.ProceedingJoinPoint call) throws Throwable {
            Object result = call.proceed();
            if (failImport) {
                em.flush();
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM questions", Integer.class)).isEqualTo(1);
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM quizzes", Integer.class)).isEqualTo(2);
                importFailureReached.set(true);
                throw new IllegalStateException("injected after imported question flush");
            }
            return result;
        }
        volatile boolean failCopy;
        volatile Gate copyGate;
        volatile UUID copyHeldQuestion;
        final AtomicBoolean copyReached = new AtomicBoolean();

        @org.aspectj.lang.annotation.Around("execution(* uk.gegc.quizmaker.features.media.application.RetainedImageService.copyBindings(..))")
        public Object afterCopyBinding(org.aspectj.lang.ProceedingJoinPoint call) throws Throwable {
            Object result = call.proceed();
            if (failCopy) {
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM questions", Integer.class)).isEqualTo(2);
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM question_revisions", Integer.class)).isEqualTo(1);
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM saved_image_bindings", Integer.class)).isEqualTo(2);
                copyReached.set(true);
                throw new IllegalStateException("injected after question copy binding");
            }
            var gate = copyGate;
            if (gate != null && call.getArgs()[0].equals(copyHeldQuestion)) {
                gate.entered.countDown();
                await(gate.release);
            }
            return result;
        }

        @org.aspectj.lang.annotation.Around("execution(* uk.gegc.quizmaker.features.media.application.RetainedImageService.bind(..))")
        public Object afterRealWrites(org.aspectj.lang.ProceedingJoinPoint call) throws Throwable {
            Object result = call.proceed();
            if (armed) {
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM saved_image_bindings", Integer.class)).isEqualTo(expectedBindings);
                assertThat(sql.queryForObject("SELECT COUNT(*) FROM questions", Integer.class)).isEqualTo(1);
                reached.set(true);
                throw new IllegalStateException("injected after binding flush");
            }
            return result;
        }
    }
    static class FakeStorage implements SavedImageStorage {
        final Map<String, String> sources = new ConcurrentHashMap<>(), objects = new ConcurrentHashMap<>();
        final AtomicInteger calls = new AtomicInteger(), copies = new AtomicInteger();
        volatile Gate gate; volatile boolean unavailable, loseResponse;
        void reset() { sources.clear(); objects.clear(); calls.set(0); copies.set(0); gate = null; unavailable = false; loseResponse = false; }
        private void boundary() {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse(); calls.incrementAndGet();
            if (unavailable) throw new SavedImageException(SavedImageException.Reason.UNAVAILABLE);
        }
        public Source inspect(String key) {
            boundary(); String content = sources.get(key);
            if (content == null) throw new SavedImageException(SavedImageException.Reason.UNAVAILABLE);
            return new Source(content, content.length(), "image/png");
        }
        public void retain(SavedImageVersion v) {
            boundary(); Gate g = gate;
            if (g != null) { g.entered.countDown(); await(g.release); }
            if (!objects.containsKey(v.getObjectKey())) {
                String source = sources.get(v.getSourceKey());
                if (!Objects.equals(source, v.getSourceEtag())) throw new SavedImageException(SavedImageException.Reason.CONFLICT);
                if (objects.putIfAbsent(v.getObjectKey(), source) == null) copies.incrementAndGet();
            }
            if (loseResponse) { loseResponse = false; throw new SavedImageException(SavedImageException.Reason.UNAVAILABLE); }
            verify(v);
        }
        public void verify(SavedImageVersion v) {
            boundary();
            if (!Objects.equals(objects.get(v.getObjectKey()), v.getSourceEtag())) throw new SavedImageException(SavedImageException.Reason.UNAVAILABLE);
        }
        String content(String key) { return objects.get(key); }
    }
}
