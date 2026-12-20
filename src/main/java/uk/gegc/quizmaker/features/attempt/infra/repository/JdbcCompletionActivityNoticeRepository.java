package uk.gegc.quizmaker.features.attempt.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.SqlValue;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.attempt.domain.repository.CompletionActivityNoticeRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcCompletionActivityNoticeRepository implements CompletionActivityNoticeRepository {
    private final NamedParameterJdbcTemplate sql;

    public JdbcCompletionActivityNoticeRepository(NamedParameterJdbcTemplate sql) { this.sql = sql; }

    @Override public UUID issue(UUID publication, UUID participant, Instant at) {
        return safe(() -> {
            var existing = find(publication, participant);
            if (existing.isPresent()) return existing.orElseThrow();
            sql.update("""
                    INSERT INTO attempt_activity_notice (id, publication_id, participant_id, presented_at)
                    VALUES (UUID_TO_BIN(:id), UUID_TO_BIN(:publication), UUID_TO_BIN(:participant), :at)
                    ON DUPLICATE KEY UPDATE id=id
                    """, Map.of("id", parameter(UUID.randomUUID()), "publication", parameter(publication),
                    "participant", parameter(participant), "at", Timestamp.from(at)));
            return find(publication, participant).orElseThrow();
        });
    }

    @Override public Optional<UUID> lockIssuedNotice(UUID publication, UUID participant) {
        return safe(() -> sql.query("""
                SELECT BIN_TO_UUID(id) FROM attempt_activity_notice FORCE INDEX (uq_activity_notice_participant)
                WHERE publication_id=UUID_TO_BIN(:publication) AND participant_id=UUID_TO_BIN(:participant)
                FOR UPDATE
                """, Map.of("publication", parameter(publication), "participant", parameter(participant)),
                (row, index) -> UUID.fromString(row.getString(1))).stream().findFirst());
    }

    @Override public void bind(UUID attempt, UUID notice) {
        safe(() -> sql.update("""
                INSERT INTO attempt_activity_publication_binding (attempt_id, notice_id)
                VALUES (UUID_TO_BIN(:attempt), UUID_TO_BIN(:notice))
                """, Map.of("attempt", parameter(attempt), "notice", parameter(notice))));
    }

    @Override public boolean bound(UUID attempt, UUID notice) {
        return safe(() -> Boolean.TRUE.equals(sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM attempt_activity_publication_binding
                    WHERE attempt_id=UUID_TO_BIN(:attempt) AND notice_id=UUID_TO_BIN(:notice))
                """, Map.of("attempt", parameter(attempt), "notice", parameter(notice)), Boolean.class)));
    }

    private Optional<UUID> find(UUID publication, UUID participant) {
        return sql.query("""
                SELECT BIN_TO_UUID(id) FROM attempt_activity_notice
                WHERE publication_id=UUID_TO_BIN(:publication) AND participant_id=UUID_TO_BIN(:participant)
                """, Map.of("publication", parameter(publication), "participant", parameter(participant)),
                (row, index) -> UUID.fromString(row.getString(1))).stream().findFirst();
    }

    private static SqlValue parameter(UUID id) { return PrivateSqlText.of(id.toString()); }
    private static <T> T safe(Supplier<T> action) {
        try { return action.get(); }
        catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }
}
