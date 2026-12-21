package uk.gegc.quizmaker.features.quiz.infra.repository;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gegc.quizmaker.features.quiz.application.generation.QuizGenerationStartAllowance;
import uk.gegc.quizmaker.features.quiz.domain.exception.GenerationJobAlreadyActiveException;
import uk.gegc.quizmaker.features.quiz.domain.exception.GenerationStartAllowanceUnavailableException;
import uk.gegc.quizmaker.features.quiz.domain.model.GenerationOperationType;
import uk.gegc.quizmaker.shared.exception.RateLimitExceededException;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.UUID;

@Repository
public class MySqlQuizGenerationStartAllowance implements QuizGenerationStartAllowance {
    private static final int MAX_STARTS = 3;
    private static final int WINDOW_SECONDS = 60;
    private static final String LIMIT_DETAIL = "Three quiz-generation jobs have already been accepted in this minute.";
    private static final String READ_WINDOW = """
            SELECT window_started_at, accepted_count, UTC_TIMESTAMP(6) AS database_now
            FROM quiz_generation_start_windows WHERE user_id = UUID_TO_BIN(?)
            """;

    private final JdbcTemplate jdbc;
    private final MeterRegistry metrics;

    public MySqlQuizGenerationStartAllowance(JdbcTemplate jdbc, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.metrics = metrics;
    }

    @Override
    public void checkAvailable(UUID userId, GenerationOperationType operation) {
        var account = PrivateSqlText.of(userId.toString());
        try {
            // Source preparation happens outside the job transaction. These reads leave admission to that transaction.
            jdbc.query(READ_WINDOW, this::readWindow, account)
                    .stream().findFirst().ifPresent(window -> checkWindow(window, operation));
            Boolean active = jdbc.queryForObject("""
                    SELECT EXISTS (
                        SELECT 1 FROM quiz_generation_jobs
                        WHERE active_username = (SELECT username FROM users WHERE user_id = UUID_TO_BIN(?))
                    )
                    """, Boolean.class, account);
            if (Boolean.TRUE.equals(active)) {
                throw new GenerationJobAlreadyActiveException();
            }
        } catch (DataAccessException failure) {
            throw unavailable(operation);
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void debit(UUID userId, GenerationOperationType operation) {
        var account = PrivateSqlText.of(userId.toString());
        try {
            // The insert or duplicate-key update holds the per-account lock until job acceptance commits.
            jdbc.update("""
                    INSERT INTO quiz_generation_start_windows (user_id, window_started_at, accepted_count)
                    VALUES (UUID_TO_BIN(?), UTC_TIMESTAMP(6), 0)
                    ON DUPLICATE KEY UPDATE accepted_count = accepted_count
                    """, account);
            // Read the database clock in a separate statement, after any wait for the account lock.
            Window window = jdbc.queryForObject(READ_WINDOW + "FOR UPDATE", this::readWindow, account);
            boolean freshWindow = checkWindow(window, operation);

            int updated = jdbc.update("""
                    UPDATE quiz_generation_start_windows SET window_started_at = ?, accepted_count = ?
                    WHERE user_id = UUID_TO_BIN(?)
                    """, freshWindow ? window.now() : window.startedAt(), freshWindow ? 1 : window.count() + 1, account);
            if (updated != 1) {
                throw unavailable(operation);
            }
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() {
                    record(operation, "accepted", 0);
                }
            });
        } catch (DataAccessException failure) {
            // A driver exception can include SQL arguments or connection details.
            throw unavailable(operation);
        }
    }

    private Window readWindow(java.sql.ResultSet row, int index) throws java.sql.SQLException {
        return new Window(row.getObject("window_started_at", LocalDateTime.class),
                row.getInt("accepted_count"), row.getObject("database_now", LocalDateTime.class));
    }

    private boolean checkWindow(Window window, GenerationOperationType operation) {
        if (window == null || window.startedAt() == null || window.now() == null
                || window.count() < 0 || window.count() > MAX_STARTS) {
            throw unavailable(operation);
        }
        LocalDateTime expiresAt = window.startedAt().plusSeconds(WINDOW_SECONDS);
        boolean freshWindow = window.count() == 0 || !window.now().isBefore(expiresAt);
        if (!freshWindow && window.count() == MAX_STARTS) {
            Duration remaining = Duration.between(window.now(), expiresAt);
            long retryAfter = Math.min(WINDOW_SECONDS, remaining.getSeconds() + (remaining.getNano() == 0 ? 0 : 1));
            record(operation, "limited", retryAfter);
            throw new RateLimitExceededException(LIMIT_DETAIL, retryAfter);
        }
        return freshWindow;
    }

    @Override
    public void recordReplay(GenerationOperationType operation) {
        record(operation, "replayed", 0);
    }

    private GenerationStartAllowanceUnavailableException unavailable(GenerationOperationType operation) {
        record(operation, "unavailable", 0);
        return new GenerationStartAllowanceUnavailableException();
    }

    private void record(GenerationOperationType operation, String outcome, long retryAfter) {
        try {
            String source = operation.name().toLowerCase(Locale.ROOT);
            metrics.counter("quizmaker.quiz.generation.start", "source", source, "outcome", outcome).increment();
            if (retryAfter > 0) {
                metrics.summary("quizmaker.quiz.generation.start.retry.seconds", "source", source).record(retryAfter);
            }
        } catch (RuntimeException ignored) {
            // Metrics must not change admission, rollback, or replay.
        }
    }

    private record Window(LocalDateTime startedAt, int count, LocalDateTime now) { }
}
