package uk.gegc.quizmaker.features.live.infra.repository;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveScoringWorkRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

@Repository
public class JdbcLiveScoringWorkRepository implements LiveScoringWorkRepository {
    private final JdbcTemplate jdbc;

    public JdbcLiveScoringWorkRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void enqueue(UUID responseId) {
        safe(() -> jdbc.update("""
                INSERT INTO live_scoring_work (response_id, ready_at)
                VALUES (UUID_TO_BIN(?), UTC_TIMESTAMP(6))
                ON DUPLICATE KEY UPDATE ready_at=live_scoring_work.ready_at
                """, responseKey(responseId)));
    }

    @Override
    public Optional<Work> lockReady(List<UUID> excludedResponses) {
        String excluded = excludedResponses.isEmpty() ? "" : "AND w.response_id NOT IN ("
                + String.join(", ", Collections.nCopies(excludedResponses.size(), "UUID_TO_BIN(?)")) + ")";
        // Take both locks without waiting. The scorer joins this transaction and reuses the response lock.
        return safe(() -> jdbc.query("""
                SELECT BIN_TO_UUID(w.response_id), w.ready_at
                FROM live_scoring_work w FORCE INDEX (ix_live_scoring_ready)
                STRAIGHT_JOIN live_round_responses r ON r.id=w.response_id
                WHERE w.ready_at<=UTC_TIMESTAMP(6) %s
                ORDER BY w.ready_at, w.response_id LIMIT 1 FOR UPDATE SKIP LOCKED
                """.formatted(excluded), statement -> {
            for (int index = 0; index < excludedResponses.size(); index++) {
                statement.setString(index + 1, excludedResponses.get(index).toString());
            }
        }, (row, index) -> new Work(UUID.fromString(row.getString(1)),
                        row.getObject(2, LocalDateTime.class)))).stream().findFirst();
    }

    @Override
    public void complete(UUID responseId) {
        safe(() -> jdbc.update("DELETE FROM live_scoring_work WHERE response_id=UUID_TO_BIN(?)",
                responseKey(responseId)));
    }

    @Override
    public void retryIfCurrent(Work work, int seconds) {
        PreparedStatementSetter matching = statement -> {
            statement.setString(1, work.responseId().toString());
            statement.setObject(2, work.readyAt());
        };
        var current = safe(() -> jdbc.query("""
                SELECT 1 FROM live_scoring_work
                WHERE response_id=UUID_TO_BIN(?) AND ready_at=? FOR UPDATE SKIP LOCKED
                """, matching, (row, index) -> 1));
        if (current.isEmpty()) {
            return;
        }
        safe(() -> jdbc.update("""
                UPDATE live_scoring_work SET ready_at=TIMESTAMPADD(SECOND, ?, UTC_TIMESTAMP(6))
                WHERE response_id=UUID_TO_BIN(?)
                """, statement -> {
            statement.setInt(1, seconds);
            statement.setString(2, work.responseId().toString());
        }));
    }

    @Override
    public Optional<BackfillCursor> lockBackfill() {
        return safe(() -> jdbc.query("""
                SELECT BIN_TO_UUID(after_response_id), rescan_required
                FROM live_scoring_backfill WHERE id=1 AND complete=FALSE FOR UPDATE SKIP LOCKED
                """, (row, index) -> {
            String after = row.getString(1);
            return new BackfillCursor(after == null ? null : UUID.fromString(after), row.getBoolean(2));
        })).stream().findFirst();
    }

    @Override
    public List<BackfillCandidate> backfillPage(BackfillCursor cursor, int limit) {
        var after = cursor.afterResponseId();
        // Limit the source page before joining so a long scored history also has a bounded scan.
        return safe(() -> jdbc.query("""
                SELECT BIN_TO_UUID(page.id), s.response_id IS NULL AND w.response_id IS NULL
                FROM (
                    SELECT id FROM live_round_responses
                    WHERE (? IS NULL OR id>UUID_TO_BIN(?))
                    ORDER BY id LIMIT ?
                ) page
                LEFT JOIN live_round_scores s ON s.response_id=page.id
                LEFT JOIN live_scoring_work w ON w.response_id=page.id
                ORDER BY page.id
                """, statement -> {
            statement.setString(1, after == null ? null : after.toString());
            statement.setString(2, after == null ? null : after.toString());
            statement.setInt(3, limit);
        }, (row, index) -> new BackfillCandidate(UUID.fromString(row.getString(1)), row.getBoolean(2))));
    }

    @Override
    public boolean enqueueHistorical(UUID responseId) {
        var key = responseKey(responseId);
        var locked = safe(() -> jdbc.query("""
                SELECT 1 FROM live_round_responses WHERE id=UUID_TO_BIN(?) FOR UPDATE SKIP LOCKED
                """, key, (row, index) -> 1));
        if (locked.isEmpty()) {
            return safe(() -> jdbc.query("SELECT 1 FROM live_round_responses WHERE id=UUID_TO_BIN(?)",
                    key, (row, index) -> 1)).isEmpty();
        }
        if (safe(() -> jdbc.query("SELECT 1 FROM live_round_scores WHERE response_id=UUID_TO_BIN(?)",
                key, (row, index) -> 1)).isEmpty()) {
            enqueue(responseId);
        }
        return true;
    }

    @Override
    public void advanceBackfill(UUID afterResponseId, boolean rescanRequired, boolean complete) {
        safe(() -> jdbc.update("""
                UPDATE live_scoring_backfill SET after_response_id=UUID_TO_BIN(?), rescan_required=?, complete=?
                WHERE id=1
                """, statement -> {
            statement.setString(1, afterResponseId == null ? null : afterResponseId.toString());
            statement.setBoolean(2, rescanRequired);
            statement.setBoolean(3, complete);
        }));
    }

    private static PreparedStatementSetter responseKey(UUID responseId) {
        return statement -> statement.setString(1, responseId.toString());
    }

    private static <T> T safe(Supplier<T> work) {
        try {
            return work.get();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
}
