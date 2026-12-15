package uk.gegc.quizmaker.features.recording.infra.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.conversion.application.AudioTrackDiscovery.Track;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps.AudioDuration;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Rejected;
import uk.gegc.quizmaker.features.recording.application.RecordingInspectionService.Media;
import uk.gegc.quizmaker.features.recording.application.RecordingInspectionService.State;
import uk.gegc.quizmaker.features.recording.application.RecordingInspectionWorker.Cursor;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Scope;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingInspectionRepository;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Key;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Failure.INVALID_EVIDENCE;
import static uk.gegc.quizmaker.features.recording.infra.repository.JdbcRecordingSourceRepository.*;

@Repository
@RequiredArgsConstructor
public class JdbcRecordingInspectionRepository implements RecordingInspectionRepository {
    private final JdbcTemplate sql;
    private final ObjectMapper json;

    @Override public void enqueue(UUID revision, Media media) {
        sql.update("""
                INSERT INTO recording_inspections(revision_id, media_format, mime, state, tracks)
                VALUES(UUID_TO_BIN(?), ?, ?, 'INSPECTING', JSON_ARRAY())
                """, ps -> {
            ps.setString(1, revision.toString());
            ps.setString(2, media.format().name());
            ps.setString(3, media.mime());
        });
    }

    @Override public Optional<Job> lock(UUID revision) {
        return sql.query("""
                SELECT media_format, mime, stage_version, state, tracks, selected_stream, ticks, ticks_per_second,
                    command_version, command_stream, BIN_TO_UUID(claim_id), claim_until
                FROM recording_inspections WHERE revision_id=UUID_TO_BIN(?) FOR UPDATE
                """, ps -> ps.setString(1, revision.toString()), (rs, index) -> {
            try {
                List<Track> choices = json.readValue(rs.getString(5), new TypeReference<>() {});
                return new Job(new Media(Format.valueOf(rs.getString(1)), rs.getString(2)), rs.getLong(3),
                        State.valueOf(rs.getString(4)), choices, rs.getObject(6, Integer.class),
                        rs.getObject(7) == null ? null : new AudioDuration(rs.getLong(7), rs.getInt(8)),
                        rs.getObject(9, Long.class), rs.getObject(10, Integer.class), uuid(rs, 11),
                        rs.getObject(12) == null ? null : instant(rs.getBigDecimal(12)));
            } catch (JsonProcessingException | IllegalArgumentException invalid) {
                throw new Rejected(INVALID_EVIDENCE);
            }
        }).stream().findFirst();
    }

    @Override public void save(UUID revision, Job job) {
        String choices;
        try {
            choices = json.writeValueAsString(job.tracks());
        } catch (JsonProcessingException invalid) {
            throw new Rejected(INVALID_EVIDENCE);
        }
        int updated = sql.update("""
                UPDATE recording_inspections SET stage_version=?, state=?, tracks=?, selected_stream=?,
                    ticks=?, ticks_per_second=?, command_version=?, command_stream=?, claim_id=UUID_TO_BIN(?),
                    claim_until=? WHERE revision_id=UUID_TO_BIN(?)
                """, ps -> {
            ps.setLong(1, job.version());
            ps.setString(2, job.state().name());
            ps.setString(3, choices);
            ps.setObject(4, job.stream());
            ps.setObject(5, job.duration() == null ? null : job.duration().ticks());
            ps.setObject(6, job.duration() == null ? null : job.duration().ticksPerSecond());
            ps.setObject(7, job.commandVersion());
            ps.setObject(8, job.commandStream());
            ps.setString(9, string(job.claim()));
            ps.setBigDecimal(10, job.until() == null ? null : seconds(job.until()));
            ps.setString(11, revision.toString());
        });
        if (updated != 1) throw new Rejected(INVALID_EVIDENCE);
    }

    @Override public List<Candidate> due(Cursor after, Instant now, int limit) {
        String resume = after == null ? "" : " AND (i.due_at>? OR (i.due_at=? AND i.seq>?))";
        return sql.query("""
                SELECT BIN_TO_UUID(s.owner_id), BIN_TO_UUID(s.installation_id), BIN_TO_UUID(s.organization_id),
                    BIN_TO_UUID(s.recording_id), BIN_TO_UUID(i.revision_id), i.due_at, i.seq
                FROM recording_inspections i FORCE INDEX (ix_inspection_due)
                STRAIGHT_JOIN recording_sources s ON s.revision_id=i.revision_id
                WHERE i.due_at<=?
                """ + resume + " ORDER BY i.due_at, i.seq LIMIT ?", ps -> {
            ps.setBigDecimal(1, seconds(now));
            if (after != null) {
                ps.setBigDecimal(2, seconds(after.dueAt()));
                ps.setBigDecimal(3, seconds(after.dueAt()));
                ps.setLong(4, after.sequence());
            }
            ps.setInt(after == null ? 2 : 5, limit);
        }, (rs, index) -> new Candidate(new Key(uuid(rs, 1), new Scope(uuid(rs, 2), uuid(rs, 3)),
                uuid(rs, 4), uuid(rs, 5)), new Cursor(instant(rs.getBigDecimal(6)), rs.getLong(7))));
    }
}
