package uk.gegc.quizmaker.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import uk.gegc.quizmaker.features.billing.domain.model.Balance;
import uk.gegc.quizmaker.features.billing.infra.repository.BalanceRepository;
import uk.gegc.quizmaker.features.billing.infra.repository.ReservationRepository;
import uk.gegc.quizmaker.features.document.application.DocumentProcessingService;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.api.dto.GenerateQuizFromTextRequest;
import uk.gegc.quizmaker.features.quiz.application.generation.GenerationWorkDispatcher;
import uk.gegc.quizmaker.features.quiz.domain.events.QuizGenerationRequestedEvent;
import uk.gegc.quizmaker.features.quiz.domain.model.GenerationOperationType;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizGenerationOperationRepository;
import uk.gegc.quizmaker.features.quiz.infra.repository.MySqlQuizGenerationStartAllowance;
import uk.gegc.quizmaker.features.user.domain.model.Permission;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import uk.gegc.quizmaker.features.user.domain.model.Role;
import uk.gegc.quizmaker.features.user.domain.model.RoleName;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.repository.PermissionRepository;
import uk.gegc.quizmaker.features.user.domain.repository.RoleRepository;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.features.document.domain.repository.DocumentRepository;
import uk.gegc.quizmaker.features.document.domain.repository.DocumentChunkRepository;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Tag("db-serial")
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(QuizControllerGenerateFromTextTest.ConcurrencyConfiguration.class)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=create",
    "spring.jpa.open-in-view=true"
})
@Sql(scripts = {"/db/migration/V21__add_active_job_constraint.sql", "/db/migration/V204__create_quiz_generation_start_windows.sql"},
        executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS)
@Sql(statements = "DROP TABLE IF EXISTS quiz_generation_start_windows",
        executionPhase = Sql.ExecutionPhase.AFTER_TEST_CLASS)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@DisplayName("Quiz Controller Generate From Text Tests")
class QuizControllerGenerateFromTextTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class ConcurrencyConfiguration {
        @Bean AcceptanceCheckpoint acceptanceCheckpoint(JdbcTemplate jdbc) {
            return new AcceptanceCheckpoint(jdbc);
        }
    }

    static final class AcceptanceCheckpoint {
        private final JdbcTemplate jdbc;
        private volatile Gate gate;

        AcceptanceCheckpoint(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @EventListener
        public void afterEnrollment(QuizGenerationRequestedEvent event) {
            Gate current = gate;
            if (current == null) {
                return;
            }
            var linked = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM quiz_generation_operations o
                    JOIN quiz_generation_work w ON w.job_id = o.job_id
                    WHERE o.job_id = UUID_TO_BIN(?)
                    """, Integer.class, event.getJobId().toString());
            assertThat(linked).isOne();
            current.reachAndHold();
        }
    }

    static final class Gate {
        private final CountDownLatch reached = new CountDownLatch(1);
        private final CountDownLatch proceed = new CountDownLatch(1);

        void reachAndHold() {
            reached.countDown();
            try {
                assertThat(proceed.await(45, TimeUnit.SECONDS)).as("The test must release the reached checkpoint").isTrue();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while holding the reached checkpoint", interrupted);
            }
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private AcceptanceCheckpoint acceptanceCheckpoint;

    @MockitoSpyBean
    private MySqlQuizGenerationStartAllowance startAllowance;

    @Value("${TEST_MYSQL_PORT:3306}")
    private int mysqlPort;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private BalanceRepository balanceRepository;

    @Autowired
    private ReservationRepository reservations;

    @Autowired
    private QuizGenerationOperationRepository operations;

    @Autowired
    private PermissionRepository permissionRepository;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private DocumentChunkRepository documentChunkRepository;

    @Autowired
    private DocumentProcessingService documentProcessingService;

    // Observe the committed reservation before asynchronous generation can settle it.
    @MockitoBean
    private GenerationWorkDispatcher dispatcher;

    @Autowired
    private uk.gegc.quizmaker.features.quiz.domain.repository.QuizGenerationJobRepository jobRepository;

    private GenerateQuizFromTextRequest validRequest;

    @BeforeEach
    void setUp() {
        when(dispatcher.dispatch()).thenReturn(GenerationWorkDispatcher.Admission.DEFERRED);
        // Clean up existing data first - need to handle foreign key constraints
        // Use deleteAllInBatch() to bypass optimistic locking checks (avoids issues with stale entities)
        // Delete generation jobs first as they reference users (FK on username)
        jobRepository.deleteAllInBatch();
        // Then balances (may reference users)
        balanceRepository.deleteAllInBatch();
        // Delete document chunks before documents (FK constraint)
        documentChunkRepository.deleteAllInBatch();
        documentRepository.deleteAllInBatch();
        // Finally delete users and roles/permissions
        userRepository.deleteAllInBatch();
        roleRepository.deleteAllInBatch();
        permissionRepository.deleteAllInBatch();

        // Create billing permissions
        Permission billingReadPermission = new Permission();
        billingReadPermission.setPermissionName(PermissionName.BILLING_READ.name());
        billingReadPermission = permissionRepository.save(billingReadPermission);
        
        Permission billingWritePermission = new Permission();
        billingWritePermission.setPermissionName(PermissionName.BILLING_WRITE.name());
        billingWritePermission = permissionRepository.save(billingWritePermission);

        Permission quizCreatePermission = new Permission();
        quizCreatePermission.setPermissionName(PermissionName.QUIZ_CREATE.name());
        quizCreatePermission = permissionRepository.save(quizCreatePermission);

        // Create admin role with necessary permissions
        Role adminRole = new Role();
        adminRole.setRoleName(RoleName.ROLE_ADMIN.name());
        adminRole.setPermissions(Set.of(billingReadPermission, billingWritePermission, quizCreatePermission));
        adminRole = roleRepository.save(adminRole);

        // Create regular user role without QUIZ_CREATE permission
        Role userRole = new Role();
        userRole.setRoleName(RoleName.ROLE_USER.name());
        userRole.setPermissions(Set.of(billingReadPermission)); // Only billing read, no quiz create
        userRole = roleRepository.save(userRole);

        // Create the test user with admin role
        User testUser = new User();
        testUser.setUsername("testuser");
        testUser.setEmail("testuser@example.com");
        testUser.setHashedPassword("hashedPassword");
        testUser.setActive(true);
        testUser.setDeleted(false);
        testUser.setRoles(Set.of(adminRole));
        testUser = userRepository.save(testUser);

        // Create the regular user without admin privileges
        User regularUser = new User();
        regularUser.setUsername("regularuser");
        regularUser.setEmail("regularuser@example.com");
        regularUser.setHashedPassword("hashedPassword");
        regularUser.setActive(true);
        regularUser.setDeleted(false);
        regularUser.setRoles(Set.of(userRole));
        regularUser = userRepository.save(regularUser);

        // Create balance with sufficient tokens for the admin test user
        Balance adminBalance = new Balance();
        adminBalance.setUserId(testUser.getId());
        adminBalance.setAvailableTokens(100000L); // Enough tokens for quiz generation
        adminBalance.setReservedTokens(0L);
        adminBalance.setUpdatedAt(LocalDateTime.now());
        balanceRepository.save(adminBalance);

        // Create balance for regular user (they'll still get 403 due to missing permission)
        Balance regularBalance = new Balance();
        regularBalance.setUserId(regularUser.getId());
        regularBalance.setAvailableTokens(100000L);
        regularBalance.setReservedTokens(0L);
        regularBalance.setUpdatedAt(LocalDateTime.now());
        balanceRepository.save(regularBalance);

        // Set up security context with the real user and proper authorities
        List<SimpleGrantedAuthority> authorities = List.of(
                new SimpleGrantedAuthority("BILLING_READ"),
                new SimpleGrantedAuthority("BILLING_WRITE"),
                new SimpleGrantedAuthority("QUIZ_CREATE"),
                new SimpleGrantedAuthority("QUIZ_READ"),
                new SimpleGrantedAuthority("QUIZ_UPDATE"),
                new SimpleGrantedAuthority("QUIZ_DELETE"),
                new SimpleGrantedAuthority("QUIZ_PUBLISH"),
                new SimpleGrantedAuthority("QUIZ_MODERATE"),
                new SimpleGrantedAuthority("QUIZ_ADMIN")
        );
        
        UsernamePasswordAuthenticationToken authentication = 
                new UsernamePasswordAuthenticationToken(testUser.getUsername(), null, authorities);
        SecurityContextHolder.getContext().setAuthentication(authentication);

        validRequest = new GenerateQuizFromTextRequest(
                "Chapter 1: Introduction to Programming\n\nThis chapter covers the fundamentals of programming. Programming is the process of creating instructions that tell a computer how to perform a task. There are many programming languages available, each with its own strengths and weaknesses.\n\n1.1 What is Programming?\nProgramming involves writing code in a specific language that a computer can understand and execute. The code consists of instructions that tell the computer what to do.\n\n1.2 Programming Languages\nSome popular programming languages include Java, Python, C++, and JavaScript. Each language has its own syntax and rules for writing code.\n\nChapter 2: Variables and Data Types\n\nIn programming, variables are used to store data. Different types of data can be stored in variables, such as numbers, text, and boolean values.\n\n2.1 Understanding Variables\nA variable is a named storage location in memory that holds a value. The value can be changed during program execution.\n\n2.2 Common Data Types\nInteger variables store whole numbers, while string variables store text. Boolean variables store true or false values.",
                "en",
                null, // chunkingStrategy - will use default
                null, // maxChunkSize - will use default
                null, // quizScope - will use default
                null, // chunkIndices
                null, // chapterTitle
                null, // chapterNumber
                "Test Quiz from Text", // quizTitle
                "Test Description for text-based quiz", // quizDescription
                Map.of(QuestionType.MCQ_SINGLE, 3, QuestionType.TRUE_FALSE, 2), // questionsPerType
                Difficulty.MEDIUM, // difficulty
                2, // estimatedTimePerQuestion
                null, // categoryId
                null  // tagIds
        );
    }

    @Test
    void unavailableAllowanceDeniesFreshHttpStartAndPermitsExactReplay() throws Exception {
        var author = user("testuser").authorities(new SimpleGrantedAuthority("ROLE_ADMIN"),
                new SimpleGrantedAuthority("QUIZ_CREATE"));
        byte[] body = objectMapper.writeValueAsBytes(validRequest);
        String key = UUID.randomUUID().toString();
        var started = mockMvc.perform(post("/api/v1/quizzes/generate-from-text").with(author)
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted()).andReturn().getResponse();
        String jobId = objectMapper.readTree(started.getContentAsByteArray()).path("jobId").asText();
        long jobsBefore = jobRepository.count();
        long reservationsBefore = reservations.count();
        long documentsBefore = documentRepository.count();
        long chunksBefore = documentChunkRepository.count();
        jdbc.execute("RENAME TABLE quiz_generation_start_windows TO unavailable_http_start_windows");
        try {
            mockMvc.perform(post("/api/v1/quizzes/generate-from-text").with(author)
                            .header("Idempotency-Key", key + "-new").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().string("Retry-After", "3"))
                    .andExpect(jsonPath("$.type").value("https://quizzence.com/docs/errors/quiz-generation-unavailable"))
                    .andExpect(jsonPath("$.jobId").doesNotExist());
            mockMvc.perform(post("/api/v1/quizzes/generate-from-text").with(author)
                            .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.jobId").value(jobId));
            assertThat(jobRepository.count()).isEqualTo(jobsBefore);
            assertThat(reservations.count()).isEqualTo(reservationsBefore);
            assertThat(documentRepository.count()).isEqualTo(documentsBefore);
            assertThat(documentChunkRepository.count()).isEqualTo(chunksBefore);
        } finally {
            jdbc.execute("RENAME TABLE unavailable_http_start_windows TO quiz_generation_start_windows");
        }
    }

    @ParameterizedTest
    @CsvSource({"DOCUMENT,2", "TEXT,2", "UPLOAD,2", "DOCUMENT,0"})
    void exactConcurrentHttpRetrySeesTheCommittedJobWithOsiv(GenerationOperationType type, int priorStarts)
            throws Exception {
        User owner = userRepository.findByUsername("testuser").orElseThrow();
        String json = generationJson(type, owner);
        long initialReservations = reservations.count();
        long initialDocuments = documentRepository.count();
        setAcceptedStarts(owner, priorStarts);
        String key = UUID.randomUUID().toString();
        Gate gate = new Gate();
        acceptanceCheckpoint.gate = gate;
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> startAsAuthor(type, json, key));
            assertThat(gate.reached.await(25, TimeUnit.SECONDS)).as("The first job must reach durable work enrollment")
                    .isTrue();
            var retry = workers.submit(() -> startAsAuthor(type, json, key));
            awaitOperationWait(retry);
            gate.proceed.countDown();
            String firstJob = acceptedJob(first.get(20, TimeUnit.SECONDS));
            assertThat(acceptedJob(retry.get(20, TimeUnit.SECONDS))).isEqualTo(firstJob);
            assertThat(jobRepository.count()).isOne();
            assertThat(reservations.count()).isEqualTo(initialReservations + 1);
            assertThat(acceptedStarts(owner)).isEqualTo(priorStarts + 1);
            assertThat(documentRepository.count()).isEqualTo(initialDocuments + (type == GenerationOperationType.DOCUMENT ? 0 : 1));
        } finally {
            gate.proceed.countDown();
            workers.shutdownNow();
            assertThat(workers.awaitTermination(25, TimeUnit.SECONDS)).isTrue();
            acceptanceCheckpoint.gate = null;
        }
    }

    @ParameterizedTest
    @EnumSource(GenerationOperationType.class)
    void activeJobReturnsTheSameConflictOnEveryStartRoute(GenerationOperationType type) throws Exception {
        var owner = userRepository.findByUsername("testuser").orElseThrow();
        String firstJson = generationJson(GenerationOperationType.DOCUMENT, owner);
        String firstJob = acceptedJob(startAsAuthor(GenerationOperationType.DOCUMENT, firstJson, UUID.randomUUID().toString()));
        String nextJson = type == GenerationOperationType.DOCUMENT ? firstJson : generationJson(type, owner);
        long initialDocuments = documentRepository.count();
        long initialChunks = documentChunkRepository.count();
        long initialReservations = reservations.count();
        String nextKey = UUID.randomUUID().toString();
        for (String commandKey : new String[]{nextKey, nextKey, null, null, null, null, null, null}) {
            var conflict = startAsAuthor(type, nextJson, commandKey).getResponse();
            assertThat(conflict.getStatus()).isEqualTo(409);
            var problem = objectMapper.readTree(conflict.getContentAsByteArray());
            assertThat(problem.path("type").asText()).isEqualTo("https://quizzence.com/docs/errors/data-conflict");
            assertThat(problem.path("title").asText()).isEqualTo("Quiz Generation Already Active");
        }
        assertThat(documentRepository.count()).isEqualTo(initialDocuments);
        assertThat(documentChunkRepository.count()).isEqualTo(initialChunks);
        assertThat(jobRepository.count()).isOne();
        assertThat(reservations.count()).isEqualTo(initialReservations);
        assertThat(acceptedStarts(owner)).isOne();
        cancelAsAuthor(firstJob);
        assertThat(acceptedJob(startAsAuthor(type, nextJson, nextKey))).isNotEqualTo(firstJob);
        assertThat(acceptedStarts(owner)).isEqualTo(2);
        assertThat(documentRepository.count()).isEqualTo(initialDocuments + (type == GenerationOperationType.DOCUMENT ? 0 : 1));
    }

    @ParameterizedTest
    @EnumSource(value = GenerationOperationType.class, names = {"TEXT", "UPLOAD"})
    void exhaustedAllowanceLeavesNoSourceForNewRepeatOrKeylessRequests(GenerationOperationType type) throws Exception {
        var owner = userRepository.findByUsername("testuser").orElseThrow();
        setAcceptedStarts(owner, 3);
        long initialReservations = reservations.count();
        String json = generationJson(type, owner);
        String key = UUID.randomUUID().toString();
        for (String commandKey : new String[]{key, key, UUID.randomUUID().toString(), null}) {
            var denied = startAsAuthor(type, json, commandKey).getResponse();
            assertThat(denied.getStatus()).isEqualTo(429);
            assertThat(denied.getHeader("Retry-After")).matches("[1-9][0-9]*");
            assertThat(documentRepository.count()).isZero();
            assertThat(documentChunkRepository.count()).isZero();
            assertThat(jobRepository.count()).isZero();
            assertThat(reservations.count()).isEqualTo(initialReservations);
            assertThat(acceptedStarts(owner)).isEqualTo(3);
        }
        expireAllowance(owner);
        acceptedJob(startAsAuthor(type, json, key));
        assertThat(documentRepository.count()).isOne();
        assertThat(acceptedStarts(owner)).isOne();
    }

    @ParameterizedTest
    @CsvSource({"1,409", "2,429"})
    void sourcePreparedAfterAWinningPrecheckIsReusedWhenTheSameKeyCanStart(int priorStarts, int denialStatus)
            throws Exception {
        var owner = userRepository.findByUsername("testuser").orElseThrow();
        String documentJson = generationJson(GenerationOperationType.DOCUMENT, owner);
        String textJson = generationJson(GenerationOperationType.TEXT, owner);
        setAcceptedStarts(owner, priorStarts);
        Gate beforePreparation = new Gate();
        AtomicBoolean firstRead = new AtomicBoolean(true);
        doAnswer(call -> {
            call.callRealMethod();
            if (firstRead.getAndSet(false)) {
                beforePreparation.reachAndHold();
            }
            return null;
        }).when(AopTestUtils.<MySqlQuizGenerationStartAllowance>getUltimateTargetObject(startAllowance))
                .checkAvailable(owner.getId(), GenerationOperationType.TEXT);
        String key = UUID.randomUUID().toString();
        var worker = Executors.newSingleThreadExecutor();
        try {
            var loser = worker.submit(() -> startAsAuthor(GenerationOperationType.TEXT, textJson, key));
            assertThat(beforePreparation.reached.await(25, TimeUnit.SECONDS)).isTrue();
            assertThat(documentRepository.count()).isOne();
            String winner = acceptedJob(startAsAuthor(GenerationOperationType.DOCUMENT, documentJson,
                    UUID.randomUUID().toString()));
            long winnerReservations = reservations.count();
            beforePreparation.proceed.countDown();
            assertThat(loser.get(20, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(denialStatus);
            var denied = operations.findByUserIdAndOperationTypeAndIdempotencyKey(owner.getId(),
                    GenerationOperationType.TEXT, key).orElseThrow();
            UUID prepared = denied.getSourceDocumentId();
            assertThat(prepared).isNotNull();
            assertThat(denied.getJobId()).isNull();
            assertThat(documentRepository.existsById(prepared)).isTrue();
            assertThat(documentRepository.count()).isEqualTo(2);
            assertThat(jobRepository.count()).isOne();
            assertThat(acceptedStarts(owner)).isEqualTo(priorStarts + 1);
            assertThat(reservations.count()).isEqualTo(winnerReservations);
            cancelAsAuthor(winner);
            if (denialStatus == 429) {
                expireAllowance(owner);
            }
            String recovered = acceptedJob(startAsAuthor(GenerationOperationType.TEXT, textJson, key));
            assertThat(jobRepository.findById(UUID.fromString(recovered)).orElseThrow().getDocumentId()).isEqualTo(prepared);
            assertThat(documentRepository.count()).isEqualTo(2);
        } finally {
            beforePreparation.proceed.countDown();
            worker.shutdownNow();
            assertThat(worker.awaitTermination(25, TimeUnit.SECONDS)).isTrue();
        }
    }

    private MvcResult startAsAuthor(GenerationOperationType type, String json, String key) throws Exception {
        var request = generationRequest(type, json).with(user("testuser").authorities(
                new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority("QUIZ_CREATE")));
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return mockMvc.perform(request).andReturn();
    }

    private String acceptedJob(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus()).as("A successful start or exact replay must be accepted").isEqualTo(202);
        return objectMapper.readTree(result.getResponse().getContentAsByteArray()).required("jobId").asText();
    }

    private String generationJson(GenerationOperationType type, User owner) throws Exception {
        return objectMapper.writeValueAsString(switch (type) {
            case TEXT -> validRequest;
            case UPLOAD -> validRequest.questionsPerType();
            case DOCUMENT -> {
                var document = documentProcessingService.uploadAndProcessDocument(owner.getUsername(),
                        validRequest.text().getBytes(StandardCharsets.UTF_8), "notes.txt", validRequest.toProcessDocumentRequest());
                yield validRequest.toGenerateQuizFromDocumentRequest(document.getId());
            }
        });
    }

    private void cancelAsAuthor(String jobId) throws Exception {
        mockMvc.perform(delete("/api/v1/quizzes/generation-status/{jobId}", jobId)
                        .with(user("testuser").authorities(new SimpleGrantedAuthority("ROLE_ADMIN"),
                                new SimpleGrantedAuthority("QUIZ_CREATE"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
    }

    private void setAcceptedStarts(User owner, int priorStarts) {
        jdbc.update("""
                INSERT INTO quiz_generation_start_windows (user_id, window_started_at, accepted_count)
                VALUES (UUID_TO_BIN(?), UTC_TIMESTAMP(6), ?)
                """, owner.getId().toString(), priorStarts);
    }

    private Integer acceptedStarts(User owner) {
        return jdbc.queryForObject("SELECT accepted_count FROM quiz_generation_start_windows WHERE user_id=UUID_TO_BIN(?)",
                Integer.class, owner.getId().toString());
    }

    private void expireAllowance(User owner) {
        jdbc.update("""
                UPDATE quiz_generation_start_windows SET window_started_at = UTC_TIMESTAMP(6) - INTERVAL 60 SECOND
                WHERE user_id = UUID_TO_BIN(?)
                """, owner.getId().toString());
    }

    private void awaitOperationWait(Future<MvcResult> retry) throws Exception {
        var admin = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:mysql://127.0.0.1:" + mysqlPort + "/performance_schema",
                System.getenv().getOrDefault("TEST_MYSQL_ADMIN_USERNAME", "root"),
                System.getenv().getOrDefault("TEST_MYSQL_ADMIN_PASSWORD", "root")));
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (System.nanoTime() < deadline) {
            Integer waits = admin.queryForObject("""
                    SELECT COUNT(*) FROM data_lock_waits w JOIN data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    WHERE l.OBJECT_SCHEMA='quizmaker_test' AND l.OBJECT_NAME='quiz_generation_operations'
                    """, Integer.class);
            if (waits != null && waits > 0) return;
            if (retry.isDone()) fail("Exact retry exited before reaching the operation lock, HTTP "
                    + retry.get().getResponse().getStatus());
            Thread.sleep(25);
        }
        fail("Exact retry did not reach the operation lock");
    }

    @Test
    void invalidSettingsLeaveNoCommandDocumentJobOrReservation() throws Exception {
        var owner = userRepository.findByUsername("testuser").orElseThrow();
        var author = user(owner.getUsername()).authorities(new SimpleGrantedAuthority("ROLE_ADMIN"),
                new SimpleGrantedAuthority("QUIZ_CREATE"));
        long originalReservations = reservations.count();
        long originalOperations = operations.count();
        String key = UUID.randomUUID().toString();
        ObjectNode body = objectMapper.valueToTree(validRequest);
        body.putObject("questionsPerType").put("MCQ_SINGLE", 10.5);
        mockMvc.perform(post("/api/v1/quizzes/generate-from-text").with(author)
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.parseError").isString());
        mockMvc.perform(post("/api/v1/quizzes/generate-from-document").with(author)
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"documentId":"%s","difficulty":1,"questionsPerType":{"TRUE_FALSE":1}}
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.parseError").isString());
        mockMvc.perform(multipart("/api/v1/quizzes/generate-from-upload")
                        .file(new MockMultipartFile("file", "notes.txt", "text/plain",
                                validRequest.text().getBytes(StandardCharsets.UTF_8)))
                        .with(author).header("Idempotency-Key", key)
                        .param("difficulty", "MEDIUM").param("questionsPerType", "{\"MCQ_SINGLE\":10}")
                        .param("estimatedTimePerQuestion", "11"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.violations[0].field").value("estimatedTimePerQuestion"));

        assertThat(operations.count()).isEqualTo(originalOperations);
        assertThat(documentRepository.count()).isZero();
        assertThat(jobRepository.count()).isZero();
        assertThat(reservations.count()).isEqualTo(originalReservations);
        var balance = balanceRepository.findByUserId(owner.getId()).orElseThrow();
        assertThat(balance.getAvailableTokens()).isEqualTo(100000L);
        assertThat(balance.getReservedTokens()).isZero();
    }

    @ParameterizedTest
    @EnumSource(GenerationOperationType.class)
    void trailingJsonLeavesTheKeyAndBalanceAvailableForTheCorrectedRequest(GenerationOperationType type)
            throws Exception {
        // Each route has its own author so successful starts do not share a rate-limit window.
        var owner = userRepository.findByUsername("testuser").orElseThrow();
        owner.setUsername("json-" + type.name());
        userRepository.saveAndFlush(owner);
        var author = user(owner.getUsername()).authorities(new SimpleGrantedAuthority("ROLE_ADMIN"),
                new SimpleGrantedAuthority("QUIZ_CREATE"), new SimpleGrantedAuthority("BILLING_READ"),
                new SimpleGrantedAuthority("BILLING_WRITE"));
        String key = UUID.randomUUID().toString();
        String json = objectMapper.writeValueAsString(switch (type) {
            case TEXT -> validRequest;
            case UPLOAD -> validRequest.questionsPerType();
            case DOCUMENT -> {
                var document = documentProcessingService.uploadAndProcessDocument(owner.getUsername(),
                        validRequest.text().getBytes(StandardCharsets.UTF_8), "notes.txt",
                        validRequest.toProcessDocumentRequest());
                yield validRequest.toGenerateQuizFromDocumentRequest(document.getId());
            }
        });
        long originalDocuments = documentRepository.count();
        long originalOperations = operations.count();
        long originalReservations = reservations.count();

        for (String suffix : List.of(" {\"text\":\"second\"}", " {")) {
            mockMvc.perform(generationRequest(type, json + suffix).with(author).header("Idempotency-Key", key))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.status").value(400));

            assertThat(documentRepository.count()).isEqualTo(originalDocuments);
            assertThat(operations.count()).isEqualTo(originalOperations);
            assertThat(jobRepository.count()).isZero();
            assertThat(reservations.count()).isEqualTo(originalReservations);
            var balance = balanceRepository.findByUserId(owner.getId()).orElseThrow();
            assertThat(balance.getAvailableTokens()).isEqualTo(100000L);
            assertThat(balance.getReservedTokens()).isZero();
        }

        var response = mockMvc.perform(generationRequest(type, json + " \t\r\n").with(author)
                        .header("Idempotency-Key", key))
                .andExpect(status().isAccepted())
                .andReturn().getResponse();
        UUID jobId = UUID.fromString(objectMapper.readTree(response.getContentAsByteArray()).required("jobId").asText());
        assertThat(documentRepository.count()).isEqualTo(1);
        assertThat(operations.count()).isEqualTo(originalOperations + 1);
        assertThat(jobRepository.count()).isEqualTo(1);
        assertThat(reservations.count()).isEqualTo(originalReservations + 1);
        var operation = operations.findByUserIdAndOperationTypeAndIdempotencyKey(owner.getId(), type, key).orElseThrow();
        assertThat(operation.getJobId()).isEqualTo(jobId);
        var job = jobRepository.findById(jobId).orElseThrow();
        assertThat(documentRepository.existsById(job.getDocumentId())).isTrue();
        assertThat(job.getBillingReservationId()).isEqualTo(operation.getReservationId());
        var reservation = reservations.findById(job.getBillingReservationId()).orElseThrow();
        assertThat(reservation.getJobId()).isEqualTo(jobId);
        assertThat(reservation.getEstimatedTokens()).isPositive();
        assertThat(reservation.getCommittedTokens()).isZero();
        var balance = balanceRepository.findByUserId(owner.getId()).orElseThrow();
        assertThat(balance.getReservedTokens()).isEqualTo(reservation.getEstimatedTokens());
        assertThat(balance.getAvailableTokens()).isEqualTo(100000L - reservation.getEstimatedTokens());
    }

    private MockHttpServletRequestBuilder generationRequest(GenerationOperationType type, String json) {
        if (type == GenerationOperationType.UPLOAD) {
            return multipart("/api/v1/quizzes/generate-from-upload")
                    .file(new MockMultipartFile("file", "notes.txt", MediaType.TEXT_PLAIN_VALUE,
                            validRequest.text().getBytes(StandardCharsets.UTF_8)))
                    .param("difficulty", "MEDIUM").param("questionsPerType", json);
        }
        String source = type == GenerationOperationType.TEXT ? "text" : "document";
        return post("/api/v1/quizzes/generate-from-" + source).contentType(MediaType.APPLICATION_JSON).content(json);
    }

    @Test
    @DisplayName("POST /api/v1/quizzes/generate-from-text should return 202 Accepted for valid request")
    void generateFromText_ValidRequest_Returns202Accepted() throws Exception {
        // Get the test user from database
        User testUser = userRepository.findByUsername("testuser")
                .orElseThrow(() -> new RuntimeException("Test user not found"));
        
        // Create authorities that match the ROLE_ADMIN role
        // ROLE_ADMIN has 49 permissions including BILLING_READ, BILLING_WRITE, QUIZ_CREATE, etc.
        SimpleGrantedAuthority adminRole = new SimpleGrantedAuthority("ROLE_ADMIN");
        SimpleGrantedAuthority billingReadAuthority = new SimpleGrantedAuthority("BILLING_READ");
        SimpleGrantedAuthority billingWriteAuthority = new SimpleGrantedAuthority("BILLING_WRITE");
        SimpleGrantedAuthority quizCreateAuthority = new SimpleGrantedAuthority("QUIZ_CREATE");
        
        // When & Then
        mockMvc.perform(post("/api/v1/quizzes/generate-from-text")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validRequest))
                        .with(user(testUser.getUsername())
                                .authorities(adminRole, billingReadAuthority, billingWriteAuthority, quizCreateAuthority)))
                .andExpect(status().isAccepted())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.jobId").exists())
                .andExpect(jsonPath("$.status").value("PROCESSING"))
                .andExpect(jsonPath("$.message").value("Quiz generation started successfully"))
                .andExpect(jsonPath("$.estimatedTimeSeconds").isNumber());
    }

    @Test
    @DisplayName("POST /api/v1/quizzes/generate-from-text should return 400 for empty text")
    @WithMockUser(username = "testuser", roles = "ADMIN")
    void generateFromText_EmptyText_Returns400BadRequest() throws Exception {
        // Given
        GenerateQuizFromTextRequest invalidRequest = new GenerateQuizFromTextRequest(
                "", // empty text
                "en",
                null,
                null,
                null,
                null,
                null,
                null,
                "Test Quiz",
                "Test Description",
                Map.of(QuestionType.MCQ_SINGLE, 3),
                Difficulty.MEDIUM,
                2,
                null,
                null
        );

        // When & Then
        mockMvc.perform(post("/api/v1/quizzes/generate-from-text")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidRequest)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("POST /api/v1/quizzes/generate-from-text should return 400 for text exceeding 300k characters")
    @WithMockUser(username = "testuser", roles = "ADMIN")
    void generateFromText_TextTooLong_Returns400BadRequest() throws Exception {
        // Given
        String longText = "A".repeat(300001); // 300,001 characters
        GenerateQuizFromTextRequest invalidRequest = new GenerateQuizFromTextRequest(
                longText,
                "en",
                null,
                null,
                null,
                null,
                null,
                null,
                "Test Quiz",
                "Test Description",
                Map.of(QuestionType.MCQ_SINGLE, 3),
                Difficulty.MEDIUM,
                2,
                null,
                null
        );

        // When & Then
        mockMvc.perform(post("/api/v1/quizzes/generate-from-text")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidRequest)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("POST /api/v1/quizzes/generate-from-text should return 400 for missing questionsPerType")
    @WithMockUser(username = "testuser", roles = "ADMIN")
    void generateFromText_MissingQuestionsPerType_Returns400BadRequest() throws Exception {
        // Given
        GenerateQuizFromTextRequest invalidRequest = new GenerateQuizFromTextRequest(
                "Sample text",
                "en",
                null,
                null,
                null,
                null,
                null,
                null,
                "Test Quiz",
                "Test Description",
                null, // missing questionsPerType
                Difficulty.MEDIUM,
                2,
                null,
                null
        );

        // When & Then
        mockMvc.perform(post("/api/v1/quizzes/generate-from-text")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidRequest)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("POST /api/v1/quizzes/generate-from-text should default to MEDIUM difficulty when not provided")
    @WithMockUser(username = "testuser", roles = "ADMIN")
    void generateFromText_MissingDifficulty_DefaultsToMedium() throws Exception {
        // Given - Request without difficulty (will default to MEDIUM)
        GenerateQuizFromTextRequest requestWithoutDifficulty = new GenerateQuizFromTextRequest(
                "Sample text for quiz generation with at least 100 characters to ensure proper processing and chunking",
                "en",
                null,
                null,
                null,
                null,
                null,
                null,
                "Test Quiz",
                "Test Description",
                Map.of(QuestionType.MCQ_SINGLE, 3),
                null, // missing difficulty - should default to MEDIUM
                2,
                null,
                null
        );

        // When & Then - Should accept request (defaults to MEDIUM)
        mockMvc.perform(post("/api/v1/quizzes/generate-from-text")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(requestWithoutDifficulty)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobId").exists());
    }

    @Test
    @DisplayName("POST /api/v1/quizzes/generate-from-text should return 202 for user with QUIZ_CREATE permission")
    @WithMockUser(username = "regularuser", roles = "USER")
    void generateFromText_UserWithQuizCreatePermission_Returns202Accepted() throws Exception {
        // When & Then
        mockMvc.perform(post("/api/v1/quizzes/generate-from-text")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validRequest)))
                .andExpect(status().isAccepted());
    }

    @Test
    @DisplayName("POST /api/v1/quizzes/generate-from-text should return 401 for unauthenticated user")
    void generateFromText_UnauthenticatedUser_Returns403Forbidden() throws Exception {
        // When & Then
        mockMvc.perform(post("/api/v1/quizzes/generate-from-text")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validRequest))
                        .with(anonymous()))
                .andExpect(status().isUnauthorized()); // Fixed: 401 for unauthenticated, not 403
    }
}
