package uk.gegc.quizmaker.features.attempt.infra.repository;

import java.util.OptionalLong;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineReplaySequenceStore;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcOfflineReplaySequenceStore implements OfflineReplaySequenceStore {
    private final JdbcTemplate sql;

    public JdbcOfflineReplaySequenceStore(JdbcTemplate sql) {
        this.sql = sql;
    }

    @Override public long next(UUID packageId) {
        return sql.query("""
                SELECT sequence_number FROM attempt_offline_replay_sequence
                WHERE package_id=UUID_TO_BIN(?) ORDER BY sequence_number DESC LIMIT 1
                """, (rows) -> rows.next() ? rows.getLong(1) + 1 : 1L, packageId.toString());
    }

    @Override public OptionalLong sequenceOf(UUID packageId, UUID commandId) {
        return sql.query("""
                SELECT sequence_number FROM attempt_offline_replay_sequence
                WHERE package_id=UUID_TO_BIN(?) AND command_id=UUID_TO_BIN(?)
                """, (rows) -> rows.next() ? OptionalLong.of(rows.getLong(1)) : OptionalLong.empty(),
                packageId.toString(), commandId.toString());
    }

    @Override public void append(UUID packageId, long sequence, UUID commandId) {
        sql.update("""
                INSERT INTO attempt_offline_replay_sequence (package_id, sequence_number, command_id)
                VALUES (UUID_TO_BIN(?), ?, UUID_TO_BIN(?))
                """, packageId.toString(), sequence, commandId.toString());
    }
}
