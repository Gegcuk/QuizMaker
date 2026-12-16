package uk.gegc.quizmaker.features.recording.infra.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Receipt;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Rejected;
import uk.gegc.quizmaker.features.recording.application.RecordingCleanupService.Cursor;
import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Fact;
import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Outcome;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Scope;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Failure.INVALID_EVIDENCE;

@Repository
@RequiredArgsConstructor
public class JdbcRecordingSourceRepository implements RecordingSourceRepository {
    private static final String KEY = """
            BIN_TO_UUID(owner_id), BIN_TO_UUID(installation_id), BIN_TO_UUID(organization_id),
            BIN_TO_UUID(recording_id), BIN_TO_UUID(revision_id)
            """;
    private static final String READ = "SELECT " + KEY + """
            , uploaded_at, expires_at, byte_count, submission_digest, phase, stage_version,
              recovery_required, BIN_TO_UUID(transcript_id), disposal, BIN_TO_UUID(command_id) FROM recording_sources
            WHERE owner_id=UUID_TO_BIN(?) AND
            """;
    private final JdbcTemplate sql;

    @Override public void lockOwner(UUID owner) {
        sql.update("""
                INSERT INTO recording_admission_owners(owner_id) VALUES(UUID_TO_BIN(?))
                ON DUPLICATE KEY UPDATE owner_id=owner_id
                """, ps -> ps.setString(1, owner.toString()));
    }

    @Override public int occupied(UUID owner, Instant now, int limit) {
        return sql.query("""
                SELECT 1 FROM recording_sources WHERE owner_id=UUID_TO_BIN(?)
                AND disposal <> 'GONE'
                AND (phase='WRITING' OR (phase IN ('PENDING','FAILED') AND expires_at>?))
                LIMIT ?
                """, ps -> {
            ps.setString(1, owner.toString());
            ps.setBigDecimal(2, seconds(now));
            ps.setInt(3, limit);
        }, (rs, n) -> 1).size();
    }

    @Override public Optional<Row> command(UUID owner, UUID command) {
        return read("command_id", owner, command);
    }

    @Override public Optional<Row> lock(UUID owner, UUID recording) {
        return read("recording_id", owner, recording);
    }

    private Optional<Row> read(String column, UUID owner, UUID id) {
        return sql.query(READ + column + "=UUID_TO_BIN(?) FOR UPDATE", ps -> {
            ps.setString(1, owner.toString());
            ps.setString(2, id.toString());
        }, (rs, n) -> {
            Key key = key(rs);
            BigDecimal uploaded = rs.getBigDecimal(6);
            String disposal = rs.getString(14);
            boolean deleting = "DELETE".equals(disposal);
            boolean gone = "GONE".equals(disposal);
            if (uploaded == null) return new Row(key, null, null, null, deleting, gone, uuid(rs, 15));
            Receipt receipt = new Receipt(key.source(instant(uploaded)), instant(rs.getBigDecimal(7)), rs.getLong(8));
            Fact fact = new Fact(1, receipt.source(), rs.getLong(11), Outcome.valueOf(rs.getString(10)),
                    rs.getBoolean(12), uuid(rs, 13));
            return new Row(key, receipt, rs.getBytes(9), fact, deleting, gone, uuid(rs, 15));
        }).stream().findFirst();
    }

    @Override public void claim(Key key, UUID command) {
        change("""
                INSERT INTO recording_sources(owner_id, installation_id, organization_id, recording_id,
                    revision_id, command_id, phase)
                VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),'WRITING')
                """, ps -> {
            ps.setString(1, key.owner().toString());
            ps.setString(2, key.scope().installationId().toString());
            ps.setString(3, string(key.scope().organizationId()));
            ps.setString(4, key.recording().toString());
            ps.setString(5, key.revision().toString());
            ps.setString(6, command.toString());
        });
    }

    @Override public void publish(Key key, Instant uploadedAt, long bytes, byte[] digest) {
        change("""
                UPDATE recording_sources SET phase='PENDING', uploaded_at=?, byte_count=?, submission_digest=?
                WHERE revision_id=UUID_TO_BIN(?) AND phase='WRITING'
                """, ps -> {
            ps.setBigDecimal(1, seconds(uploadedAt));
            ps.setLong(2, bytes);
            ps.setBytes(3, digest);
            ps.setString(4, key.revision().toString());
        });
    }

    @Override public void abort(Key key) {
        change("""
                UPDATE recording_sources SET phase='ABORTED', command_id=NULL, disposal='DELETE'
                WHERE revision_id=UUID_TO_BIN(?) AND phase='WRITING'
                """, ps -> ps.setString(1, key.revision().toString()));
    }

    @Override public void apply(Key key, Fact fact, boolean delete) {
        change("""
                UPDATE recording_sources SET phase=?, stage_version=?, recovery_required=?, transcript_id=UUID_TO_BIN(?),
                    disposal=? WHERE revision_id=UUID_TO_BIN(?) AND disposal='KEEP'
                """, ps -> {
            ps.setString(1, fact.outcome().name());
            ps.setLong(2, fact.version());
            ps.setBoolean(3, fact.recoveryRequired());
            ps.setString(4, string(fact.transcriptId()));
            ps.setString(5, delete ? "DELETE" : "KEEP");
            ps.setString(6, key.revision().toString());
        });
    }

    @Override public List<Candidate> due(Cursor after, Instant now, int limit) {
        String resume = after == null ? "" : " AND (due_at>? OR (due_at=? AND seq>?))";
        return sql.query("SELECT " + KEY + ", due_at, seq FROM recording_sources WHERE due_at<=?" +
                resume + " ORDER BY due_at, seq LIMIT ?", ps -> {
            ps.setBigDecimal(1, seconds(now));
            if (after != null) {
                ps.setBigDecimal(2, after.dueAt());
                ps.setBigDecimal(3, after.dueAt());
                ps.setLong(4, after.sequence());
            }
            ps.setInt(after == null ? 2 : 5, limit);
        }, (rs, n) -> new Candidate(key(rs), new Cursor(rs.getBigDecimal(6), rs.getLong(7))));
    }

    @Override public void deleted(Key key) {
        change("""
                UPDATE recording_sources SET disposal='GONE'
                WHERE revision_id=UUID_TO_BIN(?) AND disposal='DELETE'
                """, ps -> ps.setString(1, key.revision().toString()));
    }

    private void change(String statement, PreparedStatementSetter bind) {
        if (sql.update(statement, bind) != 1) throw new Rejected(INVALID_EVIDENCE);
    }

    private static Key key(ResultSet rs) throws SQLException {
        return new Key(uuid(rs, 1), new Scope(uuid(rs, 2), uuid(rs, 3)), uuid(rs, 4), uuid(rs, 5));
    }

    static UUID uuid(ResultSet rs, int column) throws SQLException {
        String value = rs.getString(column);
        return value == null ? null : UUID.fromString(value);
    }

    static String string(UUID id) { return id == null ? null : id.toString(); }

    static BigDecimal seconds(Instant value) {
        return BigDecimal.valueOf(value.getEpochSecond()).add(BigDecimal.valueOf(value.getNano(), 9));
    }

    static Instant instant(BigDecimal seconds) {
        long whole = seconds.longValue();
        return Instant.ofEpochSecond(whole, seconds.subtract(BigDecimal.valueOf(whole)).movePointRight(9).longValueExact());
    }
}
