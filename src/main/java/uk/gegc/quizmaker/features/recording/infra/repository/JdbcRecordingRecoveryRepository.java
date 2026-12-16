package uk.gegc.quizmaker.features.recording.infra.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Rejected;
import uk.gegc.quizmaker.features.recording.application.RecordingInspectionService.State;
import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Fact;
import uk.gegc.quizmaker.features.recording.application.RecordingRemovalJournal.Intent;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingRecoveryRepository;

import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Failure.CONFLICT;
import static uk.gegc.quizmaker.features.recording.infra.repository.JdbcRecordingSourceRepository.*;

@Repository
@RequiredArgsConstructor
public class JdbcRecordingRecoveryRepository implements RecordingRecoveryRepository {
    private final JdbcTemplate sql;

    @Override public Optional<Receipt> receipt(UUID revision) {
        return sql.query("""
                SELECT stage_version, purpose_version, protection_version, started_at, erased_at, BIN_TO_UUID(audit_id)
                FROM recording_removals WHERE revision_id=UUID_TO_BIN(?) FOR SHARE
                """, ps -> ps.setString(1, revision.toString()), (rs, i) ->
                new Receipt(rs.getLong(1), rs.getInt(2), rs.getLong(3), instant(rs.getBigDecimal(4)),
                        rs.getObject(5) == null ? null : instant(rs.getBigDecimal(5)), uuid(rs, 6)))
                .stream().findFirst();
    }

    @Override public void start(UUID revision, Receipt receipt) {
        change("""
                INSERT INTO recording_removals
                  (revision_id,stage_version,purpose_version,protection_version,started_at,audit_id)
                VALUES (UUID_TO_BIN(?),?,?,?,?,UUID_TO_BIN(?))
                """, ps -> {
            ps.setString(1, revision.toString());
            ps.setLong(2, receipt.version());
            ps.setInt(3, receipt.policy());
            ps.setLong(4, receipt.protection());
            ps.setBigDecimal(5, seconds(receipt.startedAt()));
            ps.setString(6, receipt.auditId().toString());
        });
    }

    @Override public void finish(UUID revision, Instant erased) {
        change("""
                UPDATE recording_removals SET erased_at=? WHERE revision_id=UUID_TO_BIN(?) AND erased_at IS NULL
                """, ps -> {
            ps.setBigDecimal(1, seconds(erased));
            ps.setString(2, revision.toString());
        });
    }

    @Override public boolean present(UUID recording, UUID revision) {
        return !sql.query("""
                SELECT 1 FROM recording_sources WHERE recording_id=UUID_TO_BIN(?) OR revision_id=UUID_TO_BIN(?)
                LIMIT 1 FOR UPDATE
                """, ps -> {
            ps.setString(1, recording.toString());
            ps.setString(2, revision.toString());
        }, (rs, i) -> 1).isEmpty();
    }

    @Override public void restoreAdmission(Intent intent, State inspection) {
        Fact fact = intent.terminal();
        var source = fact.source();
        var submission = intent.submission();
        // The database snapshot predates admission. Restore only the terminal receipt.
        change("""
                INSERT INTO recording_sources (owner_id, installation_id, organization_id, recording_id,
                    revision_id, command_id, uploaded_at, byte_count, submission_digest,
                    stage_version, phase, transcript_id, disposal)
                VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),
                    UUID_TO_BIN(?),?,?,?,?,?,UUID_TO_BIN(?),'GONE')
                """, ps -> {
            ps.setString(1, source.ownerId().toString());
            ps.setString(2, source.scope().installationId().toString());
            ps.setString(3, string(source.scope().organizationId()));
            ps.setString(4, source.recordingId().toString());
            ps.setString(5, source.revisionId().toString());
            ps.setString(6, submission.command().toString());
            ps.setBigDecimal(7, seconds(source.uploadedAt()));
            ps.setLong(8, submission.bytes());
            ps.setBytes(9, HexFormat.of().parseHex(submission.digest()));
            ps.setLong(10, fact.version());
            ps.setString(11, fact.outcome().name());
            ps.setString(12, string(fact.transcriptId()));
        });
        if (submission.media() != null) {
            change("""
                    INSERT INTO recording_inspections (revision_id, media_format, mime, stage_version, state, tracks)
                    VALUES (UUID_TO_BIN(?),?,?,?,?,JSON_ARRAY())
                    """, ps -> {
                ps.setString(1, source.revisionId().toString());
                ps.setString(2, submission.media().format().name());
                ps.setString(3, submission.media().mime());
                ps.setLong(4, fact.version());
                ps.setString(5, inspection.name());
            });
        }
    }

    @Override public void restore(Fact fact) {
        change("""
                UPDATE recording_sources SET stage_version=?, phase=?, transcript_id=UUID_TO_BIN(?), disposal='GONE'
                WHERE revision_id=UUID_TO_BIN(?) AND disposal IN ('KEEP','DELETE') AND NOT recovery_required
                """, ps -> {
            ps.setLong(1, fact.version());
            ps.setString(2, fact.outcome().name());
            ps.setString(3, string(fact.transcriptId()));
            ps.setString(4, fact.source().revisionId().toString());
        });
    }

    @Override public Map<UUID, Checkpoint> checkpoints(List<UUID> restores) {
        Map<UUID, Checkpoint> result = new HashMap<>();
        for (int i = 0; i < restores.size(); i += 100) {
            var batch = restores.subList(i, Math.min(i + 100, restores.size()));
            String ids = String.join(",", Collections.nCopies(batch.size(), "UUID_TO_BIN(?)"));
            sql.query("""
                    SELECT BIN_TO_UUID(restore_id), binding, applied_through, next_digest
                    FROM recording_replay WHERE restore_id IN (
                    """ + ids + ") FOR SHARE", ps -> {
                for (int k = 0; k < batch.size(); k++) ps.setString(k + 1, batch.get(k).toString());
            }, rs -> {
                result.put(uuid(rs, 1), new Checkpoint(rs.getString(2), rs.getLong(3), rs.getString(4)));
            });
        }
        return result;
    }

    @Override public Optional<Checkpoint> lockCheckpoint(UUID restore) {
        return sql.query("""
                SELECT binding, applied_through, next_digest FROM recording_replay WHERE restore_id=UUID_TO_BIN(?) FOR UPDATE
                """, ps -> ps.setString(1, restore.toString()),
                (rs, i) -> new Checkpoint(rs.getString(1), rs.getLong(2), rs.getString(3))).stream().findFirst();
    }

    @Override public void advance(UUID restore, Checkpoint prior, Checkpoint next) {
        if (prior == null) {
            change("""
                    INSERT INTO recording_replay(restore_id,binding,applied_through,next_digest)
                    VALUES(UUID_TO_BIN(?),?,?,?)
                    """, ps -> {
                ps.setString(1, restore.toString());
                ps.setString(2, next.binding());
                ps.setLong(3, next.position());
                ps.setString(4, next.next());
            });
        } else {
            change("""
                    UPDATE recording_replay SET applied_through=?, next_digest=?
                    WHERE restore_id=UUID_TO_BIN(?) AND applied_through=? AND binding=? AND next_digest=?
                    """, ps -> {
                ps.setLong(1, next.position());
                ps.setString(2, next.next());
                ps.setString(3, restore.toString());
                ps.setLong(4, prior.position());
                ps.setString(5, prior.binding());
                ps.setString(6, prior.next());
            });
        }
    }

    private void change(String statement, PreparedStatementSetter bind) {
        if (sql.update(statement, bind) != 1) throw new Rejected(CONFLICT);
    }
}
