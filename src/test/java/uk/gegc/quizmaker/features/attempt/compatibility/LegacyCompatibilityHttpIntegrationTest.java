package uk.gegc.quizmaker.features.attempt.compatibility;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.BaseIntegrationTest;
import uk.gegc.quizmaker.features.attempt.application.LegacyCompatibilityService;
import uk.gegc.quizmaker.features.attempt.application.AttemptService;
import uk.gegc.quizmaker.features.attempt.api.dto.AnswerSubmissionRequest;
import uk.gegc.quizmaker.features.attempt.api.dto.AnswerSubmissionDto;
import uk.gegc.quizmaker.features.attempt.domain.model.AttemptMode;
import uk.gegc.quizmaker.features.attempt.domain.model.compatibility.LegacyCompatibility.*;
import uk.gegc.quizmaker.features.category.domain.model.Category;
import uk.gegc.quizmaker.features.question.application.QuestionContracts;
import uk.gegc.quizmaker.features.question.domain.model.*;
import uk.gegc.quizmaker.features.quiz.api.dto.CreateShareLinkRequest;
import uk.gegc.quizmaker.features.quiz.application.ShareLinkService;
import uk.gegc.quizmaker.features.quiz.domain.model.*;
import uk.gegc.quizmaker.features.user.domain.model.User;

import java.util.UUID;
import java.util.List;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Existing HTTP writers/readers remain authoritative. No target adapter double participates. */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import(LegacyCompatibilityHttpIntegrationTest.Config.class)
class LegacyCompatibilityHttpIntegrationTest extends BaseIntegrationTest {
    @Autowired ObjectMapper json;
    @Autowired PlatformTransactionManager transactions;
    @Autowired LegacyCompatibilityService inventory;
    @Autowired AttemptService attempts;
    @Autowired ShareLinkService shareLinks;
    @Autowired LockGate lockGate;

    @ParameterizedTest
    @CsvSource({"false,false", "true,false", "false,true", "true,true"})
    void legacyStartCountsCurrentQuestionsWhenADraftEditCommitsAfterItsFirstRead(boolean replaceQuestion, boolean shared)
            throws Exception {
        Fixture f = fixture(QuestionType.TRUE_FALSE);
        new TransactionTemplate(transactions).executeWithoutResult(status -> jdbcTemplate.update(
                "UPDATE quizzes SET status='DRAFT',visibility='PRIVATE' WHERE quiz_id=UUID_TO_BIN(?)", f.quiz().toString()));
        var request = shared
                ? post("/api/v1/quizzes/shared/{token}/attempts", shareLinks.createShareLink(f.quiz(), f.owner(),
                        new CreateShareLinkRequest(ShareLinkScope.QUIZ_ATTEMPT_START, null, false)).token())
                : post("/api/v1/attempts/quizzes/{quiz}", f.quiz()).with(user(f.username()));
        var insert = new CountDownLatch(1);
        var edited = new CountDownLatch(1);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var start = pool.submit(() -> {
                lockGate.beforeStartInsert.set(() -> {
                    insert.countDown();
                    awaitDraftEdit(edited);
                });
                try {
                    return mockMvc.perform(request)
                            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
                } finally {
                    lockGate.beforeStartInsert.remove();
                }
            });
            awaitDraftEdit(insert);
            UUID replacement = UUID.randomUUID();
            if (replaceQuestion) {
                new TransactionTemplate(transactions).executeWithoutResult(status -> {
                    assertThat(jdbcTemplate.update("""
                            INSERT INTO questions (id, type, difficulty, question, content, is_deleted, created_at, updated_at)
                            SELECT UUID_TO_BIN(?), type, difficulty, question, content, FALSE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
                            FROM questions WHERE id=UUID_TO_BIN(?)
                            """, replacement.toString(), f.question().toString())).isOne();
                    assertThat(jdbcTemplate.update("""
                            INSERT INTO quiz_questions (quiz_id, question_id) VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?))
                            """, f.quiz().toString(), replacement.toString())).isOne();
                });
            }
            // Same quiz-row and soft-delete write as the bulk command. This retained compatibility
            // schema predates that command's immutable publication tables.
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                jdbcTemplate.queryForObject("SELECT 1 FROM quizzes WHERE quiz_id=UUID_TO_BIN(?) FOR UPDATE",
                        Integer.class, f.quiz().toString());
                assertThat(jdbcTemplate.update("""
                        UPDATE questions SET is_deleted=TRUE, deleted_at=CURRENT_TIMESTAMP
                        WHERE id=UUID_TO_BIN(?)
                        """, f.question().toString())).isOne();
            });
            var current = jdbcTemplate.queryForList("""
                    SELECT BIN_TO_UUID(q.id) FROM quiz_questions m JOIN questions q ON q.id=m.question_id
                    WHERE m.quiz_id=UUID_TO_BIN(?) AND q.is_deleted=FALSE
                    """, String.class, f.quiz().toString());
            assertThat(current).containsExactlyElementsOf(replaceQuestion ? List.of(replacement.toString()) : List.of());
            edited.countDown();
            JsonNode response = json.readTree(start.get(10, TimeUnit.SECONDS));
            assertThat(response.path("totalQuestions").asInt(-1)).isEqualTo(current.size());
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM attempts WHERE quiz_id=UUID_TO_BIN(?)",
                    Integer.class, f.quiz().toString())).isOne();
        } finally {
            edited.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test void legacyStartParticipatesInCallerOwnedRepeatableReadTransaction() {
        Fixture f = fixture(QuestionType.TRUE_FALSE);
        var transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        UUID attemptId = transaction.execute(status -> {
            var attempt = attempts.startAttempt(f.username(), f.quiz(), AttemptMode.ALL_AT_ONCE);
            assertThat(attempt.totalQuestions()).isOne();
            assertThat(jdbcTemplate.queryForObject("SELECT @@transaction_isolation", String.class))
                    .isEqualTo("REPEATABLE-READ");
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM attempts WHERE id=UUID_TO_BIN(?)",
                    Integer.class, attempt.attemptId().toString())).isOne();
            status.setRollbackOnly();
            return attempt.attemptId();
        });
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM attempts WHERE id=UUID_TO_BIN(?)",
                Integer.class, attemptId.toString())).isZero();
    }

    private static void awaitDraftEdit(CountDownLatch gate) {
        try {
            assertThat(gate.await(10, TimeUnit.SECONDS)).as("The draft edit and legacy start reached the required order").isTrue();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Legacy start was interrupted", failure);
        }
    }

    @ParameterizedTest @EnumSource(QuestionType.class)
    void allNineFamiliesKeepAcceptedFeedbackCompletedReviewAndExplicitMutableHistory(QuestionType type) throws Exception {
        Fixture fixture = fixture(type);
        UUID attempt = start(fixture, "ALL_AT_ONCE");
        String path = "/api/v1/attempts/" + attempt;
        mockMvc.perform(get(path + "/review").with(user(fixture.username())))
                .andExpect(status().isConflict()).andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        var request = json.createObjectNode().put("questionId", fixture.question().toString())
                .put("includeCorrectness", true).put("includeCorrectAnswer", true).put("includeExplanation", true);
        request.set("response", QuestionContracts.example(type, QuestionContracts.View.RESPONSE));
        mockMvc.perform(post(path + "/answers").with(user(fixture.username())).contentType("application/json")
                        .content(json.writeValueAsBytes(request)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.questionId").value(fixture.question().toString()))
                .andExpect(jsonPath("$.isCorrect").value(true)).andExpect(jsonPath("$.score").value(1.0))
                .andExpect(jsonPath("$.correctAnswer").exists()).andExpect(jsonPath("$.explanation").value("Synthetic explanation"));
        mockMvc.perform(post(path + "/answers").with(user(fixture.username())).contentType("application/json")
                        .content(json.writeValueAsBytes(request)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        mockMvc.perform(post(path + "/complete").with(user(fixture.username())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalScore").value(1.0))
                .andExpect(jsonPath("$.correctCount").value(1));
        mockMvc.perform(get(path + "/review").with(user(fixture.username())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answers[0].questionText").value("Original synthetic question"));
        // Characterize the current lower guarantee; do not silently replace it with today's target snapshot.
        new TransactionTemplate(transactions).executeWithoutResult(status -> jdbcTemplate.update(
                "UPDATE questions SET question='Edited synthetic question' WHERE id=UUID_TO_BIN(?)", fixture.question().toString()));
        mockMvc.perform(get(path + "/review").with(user(fixture.username())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answers[0].questionText").value("Edited synthetic question"));
        var report = inventory.inventory(new Limits(20, 1000, 30));
        assertThat(report.complete()).isTrue();
        assertThat(report.families().stream().filter(f -> f.family() == Family.ATTEMPT).findFirst().orElseThrow()
                .findings().getOrDefault(Finding.LEGACY_HISTORY, 0L)).isPositive();
        assertThat(json.writeValueAsString(report)).doesNotContain("Edited synthetic question", "Synthetic explanation", attempt.toString());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM answers WHERE attempt_id=UUID_TO_BIN(?)", Integer.class, attempt.toString())).isEqualTo(1);
        // This retained legacy fixture intentionally has no target schema: all nine real
        // answer/review paths must remain usable without creating/reconstructing a v2 form.
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()"
                + " AND table_name IN ('attempt_form','attempt_form_option_order')",Integer.class)).isZero();
    }

    @ParameterizedTest @EnumSource(AttemptMode.class)
    void disabledTimerModeDefaultAndPauseResumeKeepExistingEnvelopes(AttemptMode mode) throws Exception {
        Fixture fixture = fixture(QuestionType.TRUE_FALSE);
        UUID attempt = start(fixture, mode.name());
        String path = "/api/v1/attempts/" + attempt;
        mockMvc.perform(get(path + "/current-question").with(user(fixture.username())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.questionNumber").value(1));
        mockMvc.perform(post(path + "/pause").with(user(fixture.username())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAUSED"));
        mockMvc.perform(post(path + "/resume").with(user(fixture.username())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_PROGRESS"));
        var raw = mockMvc.perform(post("/api/v1/attempts/quizzes/{quiz}", fixture.quiz()).with(user(fixture.username())))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(raw).path("mode").asText()).isEqualTo("ALL_AT_ONCE");
    }

    @Test void unauthenticatedWrongOwnerAndPrivateQuizDenialsDoNotGrantAuthorityOrWriteAnswers() throws Exception {
        Fixture fixture = fixture(QuestionType.TRUE_FALSE); Fixture other = fixture(QuestionType.TRUE_FALSE);
        UUID attempt = start(fixture, "ALL_AT_ONCE");
        String path = "/api/v1/attempts/" + attempt;
        var answer = new AnswerSubmissionRequest(fixture.question(), json.createObjectNode().put("answer", true), true, true, true);
        mockMvc.perform(get(path)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(path).with(user(other.username()))).andExpect(status().isForbidden());
        mockMvc.perform(post(path + "/complete").with(user(other.username()))).andExpect(status().isForbidden());
        mockMvc.perform(post(path + "/answers").contentType("application/json").content(json.writeValueAsBytes(answer)))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post(path + "/answers").with(user(other.username()))
                        .contentType("application/json").content(json.writeValueAsBytes(answer)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(path + "/answers/batch").with(user(other.username()))
                        .contentType("application/json").content(json.writeValueAsBytes(java.util.Map.of("answers", List.of(answer)))))
                .andExpect(status().isForbidden());
        new TransactionTemplate(transactions).executeWithoutResult(status -> jdbcTemplate.update(
                "UPDATE quizzes SET visibility='PRIVATE' WHERE quiz_id=UUID_TO_BIN(?)", fixture.quiz().toString()));
        mockMvc.perform(post("/api/v1/attempts/quizzes/{quiz}", fixture.quiz()).with(user(other.username())))
                .andExpect(status().isForbidden());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM attempts WHERE quiz_id=UUID_TO_BIN(?)", Integer.class, fixture.quiz().toString())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM answers WHERE attempt_id=UUID_TO_BIN(?)", Integer.class, attempt.toString())).isZero();
        mockMvc.perform(post(path + "/answers").with(user(fixture.username()))
                        .contentType("application/json").content(json.writeValueAsBytes(answer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.score").value(1.0));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM answers WHERE attempt_id=UUID_TO_BIN(?)", Integer.class, attempt.toString())).isEqualTo(1);
    }

    @ParameterizedTest @EnumSource(AttemptMode.class)
    void competingRetainedWritersKeepOneImmutableAnswerAndOneScoreContribution(AttemptMode mode) throws Exception {
        // Both contenders reach their real SELECT FOR UPDATE in independent Spring/MySQL transactions.
        for (boolean differentPayload : List.of(false, true)) {
            Fixture f = fixture(QuestionType.TRUE_FALSE);
            if (mode == AttemptMode.TIMED) new TransactionTemplate(transactions).executeWithoutResult(status ->
                    jdbcTemplate.update("UPDATE quizzes SET is_timer_enabled=1,timer_duration_min=60 WHERE quiz_id=UUID_TO_BIN(?)", f.quiz().toString()));
            UUID id = attempts.startAttempt(f.username(), f.quiz(), mode).attemptId();
            var first = new AnswerSubmissionRequest(f.question(), json.createObjectNode().put("answer", true), false, false, false);
            var second = new AnswerSubmissionRequest(f.question(), json.createObjectNode().put("answer", !differentPayload), false, false, false);
            var executor = Executors.newFixedThreadPool(2);
            lockGate.barrier = new CyclicBarrier(2);
            List<Object> outcomes;
            try {
                var a = executor.submit(() -> submit(f.username(), id, first));
                var b = executor.submit(() -> submit(f.username(), id, second));
                outcomes = List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS));
            } finally {
                lockGate.barrier = null; executor.shutdownNow();
                assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
            }
            assertThat(outcomes.stream().filter(AnswerSubmissionDto.class::isInstance)).hasSize(1);
            assertThat(outcomes.stream().filter(IllegalStateException.class::isInstance)).hasSize(1);
            var winner = (AnswerSubmissionDto) outcomes.stream().filter(AnswerSubmissionDto.class::isInstance).findFirst().orElseThrow();
            var stored = jdbcTemplate.queryForMap("SELECT BIN_TO_UUID(id) AS id,response,score FROM answers WHERE attempt_id=UUID_TO_BIN(?)", id.toString());
            assertThat(stored.get("id")).isEqualTo(winner.answerId().toString());
            for (var request : List.of(first, second))
                assertThatThrownBy(() -> attempts.submitAnswer(f.username(), id, request)).isInstanceOf(IllegalStateException.class);
            assertThat(attempts.completeAttempt(f.username(), id).totalScore()).isEqualTo(winner.score());
            assertThat(jdbcTemplate.queryForMap("SELECT BIN_TO_UUID(id) AS id,response,score FROM answers WHERE attempt_id=UUID_TO_BIN(?)", id.toString()))
                    .isEqualTo(stored);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void duplicateQuestionWithinBatchUsesExisting422AndRollsBackEarlierInsert(boolean conflicting) throws Exception {
        Fixture f = fixture(QuestionType.TRUE_FALSE);
        UUID id = start(f, "ALL_AT_ONCE");
        var first = new AnswerSubmissionRequest(f.question(), json.createObjectNode().put("answer", true), true, true, true);
        var second = new AnswerSubmissionRequest(f.question(), json.createObjectNode().put("answer", !conflicting), true, true, true);
        mockMvc.perform(post("/api/v1/attempts/{id}/answers/batch", id).with(user(f.username()))
                        .contentType("application/json").content(json.writeValueAsBytes(java.util.Map.of("answers", List.of(first, second)))))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$..answerId").isEmpty()).andExpect(jsonPath("$..isCorrect").isEmpty())
                .andExpect(jsonPath("$..correctAnswer").isEmpty()).andExpect(jsonPath("$..explanation").isEmpty());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM answers WHERE attempt_id=UUID_TO_BIN(?)",
                Integer.class, id.toString())).isZero();
        assertThat(attempts.submitAnswer(f.username(), id, first).isCorrect()).isTrue();
        assertThat(attempts.completeAttempt(f.username(), id).totalScore()).isEqualTo(1.0);
    }

    private Object submit(String username, UUID id, AnswerSubmissionRequest request) {
        try { return attempts.submitAnswer(username, id, request); }
        catch (IllegalStateException rejection) { return rejection; }
    }

    @ParameterizedTest @EnumSource(AttemptMode.class)
    void concurrentHttpSubmissionsReturnOne200AndOne422WithAnImmutableWinner(AttemptMode mode) throws Exception {
        for (boolean conflicting : List.of(false, true)) {
            Fixture f = fixture(QuestionType.TRUE_FALSE);
            if (mode == AttemptMode.TIMED) new TransactionTemplate(transactions).executeWithoutResult(status ->
                    jdbcTemplate.update("UPDATE quizzes SET is_timer_enabled=1,timer_duration_min=60 WHERE quiz_id=UUID_TO_BIN(?)", f.quiz().toString()));
            UUID id = attempts.startAttempt(f.username(), f.quiz(), mode).attemptId();
            var first = new AnswerSubmissionRequest(f.question(), json.createObjectNode().put("answer", true), true, true, true);
            var second = new AnswerSubmissionRequest(f.question(), json.createObjectNode().put("answer", !conflicting), true, true, true);
            String path = "/api/v1/attempts/" + id + "/answers";
            var executor = Executors.newFixedThreadPool(2);
            lockGate.barrier = new CyclicBarrier(2);
            List<org.springframework.test.web.servlet.MvcResult> outcomes;
            try {
                var a = executor.submit(() -> mockMvc.perform(post(path).with(user(f.username()))
                        .contentType("application/json").content(json.writeValueAsBytes(first))).andReturn());
                var b = executor.submit(() -> mockMvc.perform(post(path).with(user(f.username()))
                        .contentType("application/json").content(json.writeValueAsBytes(second))).andReturn());
                outcomes = List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS));
            } finally {
                lockGate.barrier = null; executor.shutdownNow();
                assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
            }
            assertThat(outcomes).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(200, 422);
            var winner = json.readTree(outcomes.stream().filter(result -> result.getResponse().getStatus() == 200)
                    .findFirst().orElseThrow().getResponse().getContentAsString());
            var loser = outcomes.stream().filter(result -> result.getResponse().getStatus() == 422)
                    .findFirst().orElseThrow().getResponse();
            assertThat(loser.getContentType()).startsWith("application/problem+json");
            var stored = jdbcTemplate.queryForMap("SELECT BIN_TO_UUID(id) AS id,response,score FROM answers WHERE attempt_id=UUID_TO_BIN(?)", id.toString());
            assertThat(stored.get("id")).isEqualTo(winner.path("answerId").asText());
            for (var request : List.of(first, second)) mockMvc.perform(post(path).with(user(f.username()))
                            .contentType("application/json").content(json.writeValueAsBytes(request)))
                    .andExpect(status().isUnprocessableEntity());
            assertThat(attempts.completeAttempt(f.username(), id).totalScore()).isEqualTo(winner.path("score").asDouble());
            assertThat(jdbcTemplate.queryForMap("SELECT BIN_TO_UUID(id) AS id,response,score FROM answers WHERE attempt_id=UUID_TO_BIN(?)", id.toString()))
                    .isEqualTo(stored);
        }
    }

    @Test
    void hibernateSchemaEnforcesTheSameDatabaseInvariantAsFlyway() {
        Fixture f = fixture(QuestionType.TRUE_FALSE);
        UUID id = attempts.startAttempt(f.username(), f.quiz(), AttemptMode.ALL_AT_ONCE).attemptId();
        var request = new AnswerSubmissionRequest(f.question(), json.createObjectNode().put("answer", true), false, false, false);
        var accepted = attempts.submitAnswer(f.username(), id, request);
        assertThat(jdbcTemplate.queryForList("""
                SELECT column_name FROM information_schema.statistics WHERE table_schema=DATABASE()
                AND table_name='answers' AND index_name='uq_answers_attempt_question' AND non_unique=0 ORDER BY seq_in_index
                """, String.class)).containsExactly("attempt_id", "question_id");
        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO answers(id,attempt_id,question_id,response,is_correct,score,answered_at)
                SELECT UUID_TO_BIN(?),attempt_id,question_id,response,is_correct,score,answered_at FROM answers WHERE id=UUID_TO_BIN(?)
                """, UUID.randomUUID().toString(), accepted.answerId().toString()))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class).hasMessageContaining("uq_answers_attempt_question");
        assertThat(attempts.completeAttempt(f.username(), id).totalScore()).isEqualTo(1.0);
    }

    static class LockGate implements org.hibernate.resource.jdbc.spi.StatementInspector {
        volatile CyclicBarrier barrier;
        final ThreadLocal<Runnable> beforeStartInsert = new ThreadLocal<>();
        @Override public String inspect(String sql) {
            var start = beforeStartInsert.get();
            if (start != null && sql.startsWith("insert into attempts ")) start.run();
            var gate = barrier;
            if (gate != null && sql.contains("from attempts") && sql.contains("for update")) {
                try { gate.await(10, TimeUnit.SECONDS); }
                catch (Exception failure) { throw new AssertionError("Concurrent legacy writers did not meet at the row lock", failure); }
            }
            return sql;
        }
    }

    @TestConfiguration static class Config {
        @Bean LockGate compatibilityLockGate() { return new LockGate(); }
        @Bean HibernatePropertiesCustomizer compatibilitySqlInspector(LockGate gate) {
            return properties -> properties.put("hibernate.session_factory.statement_inspector", gate);
        }
    }

    private enum Feedback { OMITTED, NONE, CORRECTNESS, FULL }

    @ParameterizedTest
    @EnumSource(QuestionType.class)
    void feedbackPreferencesPreserveCommittedGradingAndReviewForEveryFamily(QuestionType type) throws Exception {
        Fixture f = fixture(type);
        for (boolean correct : List.of(true, false)) {
            JsonNode response = correct ? QuestionContracts.example(type, QuestionContracts.View.RESPONSE) : wrongAnswer(type);
            for (Feedback choice : Feedback.values()) {
                UUID id = start(f, "ALL_AT_ONCE");
                String path = "/api/v1/attempts/" + id;
                var current = read(get(path + "/current-question").with(user(f.username())));
                assertSafeQuestion(current.path("question"), type);
                assertThat(current.path("questionNumber").asInt()).isOne();
                assertThat(current.at("/question/hint").asText()).isEqualTo("Synthetic hint");

                var payload = submission(f.question(), response, choice);
                var accepted = read(post(path + "/answers").with(user(f.username()))
                        .contentType("application/json").content(json.writeValueAsBytes(payload)));
                assertFeedback(accepted, f.question(), type, choice, correct);
                assertThat(accepted.has("nextQuestion")).isFalse();
                mockMvc.perform(get(path + "/answer-key").with(user(f.username())))
                        .andExpect(status().isConflict()).andExpect(jsonPath("$.answers").doesNotExist());
                mockMvc.perform(post(path + "/answers").with(user(f.username())).contentType("application/json")
                                .content(json.writeValueAsBytes(submission(f.question(), response, Feedback.FULL))))
                        .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.correctAnswer").doesNotExist());
                assertStored(id, accepted, correct, 1);

                var result = read(post(path + "/complete").with(user(f.username())));
                assertThat(result.path("totalScore").asDouble(-1)).isEqualTo(correct ? 1.0 : 0.0);
                assertThat(result.path("correctCount").asInt(-1)).isEqualTo(correct ? 1 : 0);
                var review = read(get(path + "/review").with(user(f.username()))).at("/answers/0");
                assertThat(review.path("userResponse")).isEqualTo(response);
                assertThat(review.path("isCorrect")).isEqualTo(json.valueToTree(correct));
                assertThat(review.path("correctAnswer")).isEqualTo(QuestionContracts.example(type, QuestionContracts.View.CORRECT));
                assertThat(review.path("explanation").asText()).isEqualTo("Synthetic explanation");
                assertThat(review.path("questionText").asText()).isEqualTo("Original synthetic question");
                var key = read(get(path + "/answer-key").with(user(f.username()))).at("/answers/0");
                assertThat(key.has("userResponse")).isFalse();
                assertThat(key.path("responseAvailability").asText()).isEqualTo("NOT_INCLUDED");
                assertThat(key.path("correctAnswer")).isEqualTo(review.path("correctAnswer"));
                assertThat(key.path("explanation")).isEqualTo(review.path("explanation"));
            }
        }
    }

    private UUID addBooleanQuestion(Fixture f) {
        return new TransactionTemplate(transactions).execute(status -> {
            var question = new Question();
            question.setType(QuestionType.TRUE_FALSE);
            question.setDifficulty(Difficulty.EASY);
            question.setQuestionText("Second synthetic question");
            question.setExplanation("Synthetic explanation");
            question.setContent(QuestionContracts.example(QuestionType.TRUE_FALSE, QuestionContracts.View.AUTHOR).toString());
            question.getQuizId().add(entityManager.find(Quiz.class, f.quiz()));
            entityManager.persist(question);
            return question.getId();
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void nullBatchItemRejectsTheWholeBatchAndAllowsCorrection(boolean shared) throws Exception {
        var f = fixture(QuestionType.TRUE_FALSE);
        var second = addBooleanQuestion(f);
        String token = shared ? shareLinks.createShareLink(f.quiz(), f.owner(),
                new CreateShareLinkRequest(ShareLinkScope.QUIZ_ATTEMPT_START, null, false)).token() : null;
        var actor = shared ? cookieActor(token) : user(f.username());
        UUID id = startTwoQuestions(f, token, AttemptMode.ALL_AT_ONCE);
        String path = (shared ? "/api/v1/quizzes/shared/attempts/" : "/api/v1/attempts/") + id + "/answers/batch";
        var batch = json.createObjectNode();
        var answers = batch.putArray("answers");
        var yes = QuestionContracts.example(QuestionType.TRUE_FALSE, QuestionContracts.View.RESPONSE);
        answers.add(submission(f.question(), yes, Feedback.FULL)).addNull();

        mockMvc.perform(post(path).with(actor).contentType("application/json").content(json.writeValueAsBytes(batch)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("answers[1]"))
                .andExpect(jsonPath("$..answerId").doesNotExist())
                .andExpect(jsonPath("$..correctAnswer").doesNotExist());
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM answers WHERE attempt_id=UUID_TO_BIN(?)",
                    Integer.class, id.toString())).isZero();
            assertThat(jdbcTemplate.queryForObject("SELECT status FROM attempts WHERE id=UUID_TO_BIN(?)",
                    String.class, id.toString())).isEqualTo("IN_PROGRESS");
        });

        answers.set(1, submission(second, wrongAnswer(QuestionType.TRUE_FALSE), Feedback.OMITTED));
        var receipts = read(post(path).with(actor).contentType("application/json").content(json.writeValueAsBytes(batch)));
        assertThat(receipts).hasSize(2);
        assertFeedback(receipts.get(0), f.question(), QuestionType.TRUE_FALSE, Feedback.FULL, true);
        assertFeedback(receipts.get(1), second, QuestionType.TRUE_FALSE, Feedback.OMITTED, false);
        assertStored(id, receipts.get(0), true, 2);
        assertStored(id, receipts.get(1), false, 2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sequentialProgressAndMixedBatchesUseOnlyTheCurrentItemsPreferences(boolean shared) throws Exception {
        var f = fixture(QuestionType.TRUE_FALSE);
        var second = addBooleanQuestion(f);
        String token = shared ? shareLinks.createShareLink(f.quiz(), f.owner(),
                new CreateShareLinkRequest(ShareLinkScope.QUIZ_ATTEMPT_START, null, false)).token() : null;
        var actor = shared ? cookieActor(token) : user(f.username());
        var prefix = shared ? "/api/v1/quizzes/shared/attempts/" : "/api/v1/attempts/";
        var yes = QuestionContracts.example(QuestionType.TRUE_FALSE, QuestionContracts.View.RESPONSE);
        var no = wrongAnswer(QuestionType.TRUE_FALSE);
        for (Feedback choice : Feedback.values()) {
            UUID id = startTwoQuestions(f, token, AttemptMode.ONE_BY_ONE);
            String path = prefix + id;
            var current = read(get(path + "/current-question").with(actor));
            var firstId = UUID.fromString(current.at("/question/id").asText());
            var nextId = firstId.equals(f.question()) ? second : f.question();
            var receipt = read(post(path + "/answers").with(actor).contentType("application/json")
                    .content(json.writeValueAsBytes(submission(firstId, no, choice))));
            assertFeedback(receipt, firstId, QuestionType.TRUE_FALSE, choice, false);
            assertStored(id, receipt, false, 1);
            assertSafeQuestion(receipt.path("nextQuestion"), QuestionType.TRUE_FALSE);
            assertThat(receipt.at("/nextQuestion/id").asText()).isEqualTo(nextId.toString());
            var resumed = read(get(path + "/current-question").with(actor));
            assertThat(resumed.path("questionNumber").asInt()).isEqualTo(2);
            assertThat(resumed.path("question")).isEqualTo(receipt.path("nextQuestion"));
        }

        UUID id = startTwoQuestions(f, token, AttemptMode.ALL_AT_ONCE);
        String path = prefix + id;
        var batch = json.createObjectNode();
        batch.putArray("answers").add(submission(f.question(), yes, Feedback.OMITTED))
                .add(submission(second, no, Feedback.FULL));
        var receipts = read(post(path + "/answers/batch").with(actor).contentType("application/json")
                .content(json.writeValueAsBytes(batch)));
        assertThat(receipts).hasSize(2);
        assertFeedback(receipts.get(0), f.question(), QuestionType.TRUE_FALSE, Feedback.OMITTED, true);
        assertFeedback(receipts.get(1), second, QuestionType.TRUE_FALSE, Feedback.FULL, false);
        assertStored(id, receipts.get(0), true, 2);
        assertStored(id, receipts.get(1), false, 2);
        var completed = read(post(path + "/complete").with(actor));
        assertThat(completed.path("totalScore").asDouble()).isEqualTo(1.0);
        assertThat(completed.path("correctCount").asInt()).isOne();
    }

    private RequestPostProcessor cookieActor(String token) throws Exception {
        var cookie = mockMvc.perform(get("/api/v1/quizzes/shared/{token}", token))
                .andExpect(status().isOk()).andExpect(cookie().exists("share_token"))
                .andReturn().getResponse().getCookie("share_token");
        return request -> {
            request.setCookies(cookie);
            return request;
        };
    }

    private UUID startTwoQuestions(Fixture f, String token, AttemptMode mode) throws Exception {
        var start = token == null ? post("/api/v1/attempts/quizzes/{quiz}", f.quiz()).with(user(f.username()))
                : post("/api/v1/quizzes/shared/{token}/attempts", token);
        var raw = mockMvc.perform(start.contentType("application/json")
                        .content(json.writeValueAsBytes(json.createObjectNode().put("mode", mode.name()))))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.totalQuestions").value(2))
                .andReturn().getResponse().getContentAsByteArray();
        return UUID.fromString(json.readTree(raw).path("attemptId").asText());
    }

    @Test void missingExplanationDoesNotSuppressOtherFeedbackAndReviewRequiresTheOwner() throws Exception {
        var f = fixture(QuestionType.TRUE_FALSE);
        var other = fixture(QuestionType.TRUE_FALSE);
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                entityManager.find(Question.class, f.question()).setExplanation(null));
        String path = "/api/v1/attempts/" + start(f, "ALL_AT_ONCE");
        var answer = submission(f.question(), wrongAnswer(QuestionType.TRUE_FALSE), Feedback.FULL);
        var receipt = read(post(path + "/answers").with(user(f.username())).contentType("application/json")
                .content(json.writeValueAsBytes(answer)));
        assertThat(receipt.has("explanation")).isFalse();
        assertThat(receipt.path("isCorrect")).isEqualTo(json.valueToTree(false));
        assertThat(receipt.at("/correctAnswer/answer").asBoolean()).isTrue();
        read(post(path + "/complete").with(user(f.username())));
        for (String suffix : List.of("/review", "/answer-key")) {
            mockMvc.perform(get(path + suffix).with(user(other.username())))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.answers").doesNotExist());
            var item = read(get(path + suffix).with(user(f.username()))).at("/answers/0");
            assertThat(item.has("explanation")).isFalse();
            assertThat(item.path("correctAnswer")).isEqualTo(receipt.path("correctAnswer"));
        }
    }

    private JsonNode wrongAnswer(QuestionType type) {
        var answer = json.createObjectNode();
        switch (type) {
            case MCQ_SINGLE -> answer.put("selectedOptionId", "b");
            case MCQ_MULTI -> answer.putArray("selectedOptionIds").add("c");
            case TRUE_FALSE -> answer.put("answer", false);
            case OPEN -> answer.put("answer", "London");
            case FILL_GAP -> answer.putArray("answers").addObject().put("gapId", 1).put("answer", "London");
            case ORDERING -> answer.putArray("orderedItemIds").add(2).add(1);
            case HOTSPOT -> answer.put("selectedRegionId", 1);
            case MATCHING -> answer.putArray("matches").addObject().put("leftId", 1).put("rightId", 11);
            case COMPLIANCE -> answer.putArray("selectedStatementIds").add(2);
        }
        return answer;
    }

    private JsonNode submission(UUID question, JsonNode response, Feedback choice) {
        var request = json.createObjectNode().put("questionId", question.toString());
        request.set("response", response);
        if (choice != Feedback.OMITTED) {
            request.put("includeCorrectness", choice != Feedback.NONE);
            request.put("includeCorrectAnswer", choice == Feedback.FULL);
            request.put("includeExplanation", choice == Feedback.FULL);
        }
        return request;
    }

    private void assertSafeQuestion(JsonNode question, QuestionType type) {
        assertThat(question.path("type").asText()).isEqualTo(type.name());
        assertThat(question.path("contentAvailability").asText()).isEqualTo("AVAILABLE");
        QuestionContracts.validate(type, QuestionContracts.View.SAFE, question.path("safeContent"));
        for (String field : List.of("isCorrect", "score", "correctAnswer", "explanation")) {
            assertThat(question.has(field)).as(field).isFalse();
        }
    }

    private void assertFeedback(JsonNode item, UUID question, QuestionType type, Feedback choice, boolean correct) {
        assertThat(item.path("questionId").asText()).isEqualTo(question.toString());
        assertThat(item.path("answeredAt").asText()).isNotBlank();
        assertThat(item.path("contractVersion").asInt()).isOne();
        assertThat(item.path("score").asDouble(-1)).isEqualTo(correct ? 1.0 : 0.0);
        if (choice == Feedback.CORRECTNESS || choice == Feedback.FULL) {
            assertThat(item.path("isCorrect")).isEqualTo(json.valueToTree(correct));
        } else {
            assertThat(item.has("isCorrect")).isFalse();
        }
        if (choice == Feedback.FULL) {
            assertThat(item.path("correctAnswer")).isEqualTo(QuestionContracts.example(type, QuestionContracts.View.CORRECT));
            assertThat(item.path("correctAnswerAvailability").asText()).isEqualTo("AVAILABLE");
            assertThat(item.path("explanation").asText()).isEqualTo("Synthetic explanation");
        } else {
            assertThat(item.has("correctAnswer")).isFalse();
            assertThat(item.has("explanation")).isFalse();
            assertThat(item.path("correctAnswerAvailability").asText()).isEqualTo("NOT_INCLUDED");
        }
    }

    private void assertStored(UUID attempt, JsonNode accepted, boolean correct, int count) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM answers WHERE attempt_id=UUID_TO_BIN(?)",
                    Integer.class, attempt.toString())).isEqualTo(count);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM answers a JOIN attempts t ON t.id=a.attempt_id
                    WHERE t.id=UUID_TO_BIN(?) AND t.status='IN_PROGRESS' AND a.id=UUID_TO_BIN(?)
                      AND a.question_id=UUID_TO_BIN(?) AND a.is_correct=? AND a.score=?
                    """, Integer.class, attempt.toString(), accepted.path("answerId").asText(),
                    accepted.path("questionId").asText(), correct, correct ? 1.0 : 0.0)).isOne();
        });
    }

    private JsonNode read(MockHttpServletRequestBuilder request) throws Exception {
        return json.readTree(mockMvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }

    private UUID start(Fixture fixture, String mode) throws Exception {
        String raw = mockMvc.perform(post("/api/v1/attempts/quizzes/{quiz}", fixture.quiz()).with(user(fixture.username()))
                        .contentType("application/json").content(json.writeValueAsBytes(json.createObjectNode().put("mode", mode))))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.mode").value(mode))
                .andExpect(jsonPath("$.quizId").value(fixture.quiz().toString()))
                .andExpect(jsonPath("$.totalQuestions").value(1)).andExpect(jsonPath("$.timeLimitMinutes").isEmpty())
                .andExpect(jsonPath("$.startedAt").exists()).andReturn().getResponse().getContentAsString();
        JsonNode response = json.readTree(raw);
        assertThat(response.size()).isEqualTo(6);
        return UUID.fromString(response.path("attemptId").asText());
    }

    private Fixture fixture(QuestionType type) {
        return new TransactionTemplate(transactions).execute(status -> {
            var owner = new User(); owner.setUsername("compatibility-" + UUID.randomUUID());
            owner.setEmail(owner.getUsername() + "@example.invalid"); owner.setHashedPassword("fixture-only");
            owner.setActive(true); entityManager.persist(owner);
            var category = new Category(); category.setName("compatibility-" + UUID.randomUUID()); entityManager.persist(category);
            var quiz = new Quiz(); quiz.setCreator(owner); quiz.setCategory(category); quiz.setTitle("Compatibility fixture");
            quiz.setStatus(QuizStatus.PUBLISHED); quiz.setVisibility(Visibility.PUBLIC); quiz.setDifficulty(Difficulty.EASY);
            quiz.setEstimatedTime(1); quiz.setIsRepetitionEnabled(false); quiz.setIsTimerEnabled(false);
            quiz.setTimerDuration(1); quiz.setIsDeleted(false); entityManager.persist(quiz);
            var question = new Question(); question.setType(type); question.setDifficulty(Difficulty.EASY);
            question.setQuestionText("Original synthetic question"); question.setExplanation("Synthetic explanation");
            question.setHint("Synthetic hint");
            question.setContent(QuestionContracts.example(type, QuestionContracts.View.AUTHOR).toString());
            question.getQuizId().add(quiz); entityManager.persist(question); entityManager.flush();
            return new Fixture(owner.getUsername(), owner.getId(), quiz.getId(), question.getId());
        });
    }
    private record Fixture(String username, UUID owner, UUID quiz, UUID question) { }
}
