package uk.gegc.quizmaker.features.attempt.infra.repository;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.OptionalLong;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineReplaySequenceStore;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcOfflineReplaySequenceStore implements OfflineReplaySequenceStore {
    private final JdbcTemplate sql;
    private final JdbcOfflineRetentionRepository retention;
    private final Clock clock;

    public JdbcOfflineReplaySequenceStore(JdbcTemplate sql, JdbcOfflineRetentionRepository retention, Clock clock) {
        this.sql = sql;
        this.retention = retention;
        this.clock = clock;
    }

    @Override public long next(UUID packageId) {
        try {
            return sql.query("""
                    SELECT sequence_number FROM attempt_offline_replay_sequence
                    WHERE package_id=UUID_TO_BIN(?) ORDER BY sequence_number DESC LIMIT 1
                    """, (rows) -> rows.next() ? rows.getLong(1) + 1 : 1L, packageId.toString());
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override public OptionalLong sequenceOf(UUID packageId, UUID commandId) {
        try {
            return sql.query("""
                    SELECT sequence_number FROM attempt_offline_replay_sequence
                    WHERE package_id=UUID_TO_BIN(?) AND command_id=UUID_TO_BIN(?)
                    """, (rows) -> rows.next() ? OptionalLong.of(rows.getLong(1)) : OptionalLong.empty(),
                    packageId.toString(), commandId.toString());
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override public void append(UUID packageId, long sequence, UUID commandId) {
        try {
            sql.update("""
                    INSERT INTO attempt_offline_replay_sequence (package_id, sequence_number, command_id)
                    VALUES (UUID_TO_BIN(?), ?, UUID_TO_BIN(?))
                    """, packageId.toString(), sequence, commandId.toString());
            retention.recordAppliedCommand(packageId, clock.instant().truncatedTo(ChronoUnit.MICROS));
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
}
