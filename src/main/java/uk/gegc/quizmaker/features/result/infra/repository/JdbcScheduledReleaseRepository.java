package uk.gegc.quizmaker.features.result.infra.repository;

import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;
import uk.gegc.quizmaker.features.result.application.ScheduledResultReleaseService.Cursor;
import uk.gegc.quizmaker.features.result.application.FormalExamResultWork;
import uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException;
import uk.gegc.quizmaker.features.result.domain.model.release.ScheduledRelease;
import uk.gegc.quizmaker.features.result.domain.repository.ScheduledReleaseRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import static uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException.*;
import static uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException.Reason.*;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcScheduledReleaseRepository implements ScheduledReleaseRepository {
    private static final String FORMAL = """
            JOIN attempt_assignment_start_binding b ON b.attempt_id=i.attempt_id AND b.formal_participant_id IS NOT NULL
            JOIN assignment_versions v ON v.assignment_id=b.assignment_id AND v.id=b.assignment_version_id
                AND BINARY v.preset_id='FORMAL_EXAM' AND v.preset_version=1 AND v.policy_schema_version=1
                AND (
                    (v.formal_exam->'$.attemptLimit'=1 AND v.formal_exam->'$.cooldownSeconds'=0
                        AND v.formal_exam->'$.release.rule.triggers'=JSON_ARRAY('SCHEDULED')
                        AND JSON_LENGTH(v.formal_exam->'$.release.rule.categories')=2
                        AND JSON_CONTAINS(v.formal_exam->'$.release.rule.categories',JSON_ARRAY('TOTAL_SCORE','PASS_FAIL')))
                    OR ((v.formal_exam->'$.certificate' IS NOT NULL OR v.formal_exam->'$.earlyScore'=CAST('true' AS JSON))
                        AND v.formal_exam->'$.release.rule.triggers' IN (JSON_ARRAY('SCHEDULED'),JSON_ARRAY('MANUAL')))
                )
            """;
    private final NamedParameterJdbcTemplate sql;
    public JdbcScheduledReleaseRepository(NamedParameterJdbcTemplate sql) { this.sql = sql; }

    @Override public Optional<ScheduledRelease> find(UUID submissionId, boolean lock) {
        return safe(() -> sql.query("""
                SELECT BIN_TO_UUID(submission_id) submission,BIN_TO_UUID(result_id) result,
                    BIN_TO_UUID(configuration_id) configuration,BIN_TO_UUID(event_id) event,configuration_hash,
                    schema_version,due_at,registered_at,work_state,failures,row_version,next_at,last_failure
                FROM attempt_scheduled_release WHERE submission_id=UUID_TO_BIN(:id)
                """ + (lock ? " FOR UPDATE" : ""), id(submissionId), (r,n) -> {
            require(r.getInt("schema_version")==1,UNSUPPORTED);
            return new ScheduledRelease(uuid(r,"submission"),
                uuid(r,"result"),uuid(r,"configuration"),r.getString("configuration_hash"),uuid(r,"event"),
                time(r,"due_at"),time(r,"registered_at"), ScheduledRelease.State.valueOf(r.getString("work_state")),
                r.getInt("failures"),r.getLong("row_version"),time(r,"next_at"), r.getString("last_failure") == null
                    ? null : ResultReleaseException.Reason.valueOf(r.getString("last_failure")));
        }).stream().findFirst());
    }
    @Override public void insert(ScheduledRelease w) {
        safe(() -> sql.update("""
                INSERT INTO attempt_scheduled_release(submission_id,schema_version,result_id,configuration_id,configuration_hash,
                    event_id,due_at,registered_at,work_state,failures,row_version,next_at,last_failure)
                VALUES(UUID_TO_BIN(:id),1,UUID_TO_BIN(:result),UUID_TO_BIN(:configuration),:hash,UUID_TO_BIN(:event),
                    :due,:registered,'PENDING',0,0,:nextAt,NULL)
                """, id(w.submissionId()).addValue("result",w.resultId().toString()).addValue("configuration",w.configurationId().toString())
                .addValue("hash",w.configurationHash()).addValue("event",w.eventId().toString())
                .addValue("due",utc(w.dueAt())).addValue("registered",utc(w.registeredAt()))
                .addValue("nextAt",utc(w.nextAt()))));
    }
    @Override public void update(ScheduledRelease previous, ScheduledRelease next) {
        safe(() -> {
            require(sql.update("""
                    UPDATE attempt_scheduled_release SET work_state=:state,failures=:failures,row_version=:next,
                        next_at=:at,last_failure=:reason WHERE submission_id=UUID_TO_BIN(:id) AND row_version=:previous
                    """, id(previous.submissionId()).addValue("state",next.state().name()).addValue("failures",next.failures())
                    .addValue("next",next.rowVersion()).addValue("at",utc(next.nextAt()))
                    .addValue("reason",next.lastFailure()==null?null:next.lastFailure().name())
                    .addValue("previous",previous.rowVersion())) == 1, CORRUPT);
            return null;
        });
    }
    @Override public List<Cursor> due(Instant now, int limit, Cursor after) {
        return due(now, limit, after, false);
    }
    @Override public List<Cursor> dueFormalExams(Instant now, int limit, Cursor after) {
        return due(now, limit, after, true);
    }
    private List<Cursor> due(Instant now, int limit, Cursor after, boolean formalOnly) {
        String scope = formalOnly ? " JOIN attempt_finalization_intent i ON i.submission_id=j.submission_id " + FORMAL : "";
        return safe(() -> sql.query("""
                SELECT j.next_at,BIN_TO_UUID(j.submission_id) submission FROM attempt_scheduled_release j FORCE INDEX (ix_scheduled_due)
                """ + scope + " WHERE j.work_state IN ('PENDING','RETRY') AND j.next_at<=:now"
                + (after == null ? "" : " AND (j.next_at>:after OR (j.next_at=:after AND j.submission_id>UUID_TO_BIN(:id)))")
                + " ORDER BY j.next_at,j.submission_id LIMIT :limit", new MapSqlParameterSource("now",utc(now)).addValue("limit",limit)
                .addValue("after",after==null?null:utc(after.nextAt())).addValue("id",after==null?null:after.submissionId().toString()),
                (r,n) -> new Cursor(time(r,"next_at"),uuid(r,"submission"))));
    }
    @Override public List<FormalExamResultWork.Cursor> pendingFormalExams(int limit, FormalExamResultWork.Cursor after) {
        String seek = after == null ? "" : " AND (i.created_at>:after OR (i.created_at=:after AND i.submission_id>UUID_TO_BIN(:id)))";
        return safe(() -> sql.query("""
                SELECT i.created_at,BIN_TO_UUID(i.submission_id) submission,
                    v.formal_exam->'$.release.rule.triggers'=JSON_ARRAY('SCHEDULED') scheduled
                FROM attempt_finalization_intent i
                """ + FORMAL + """
                LEFT JOIN attempt_scheduled_release j ON j.submission_id=i.submission_id
                LEFT JOIN attempt_automatic_result r ON r.submission_id=i.submission_id
                LEFT JOIN attempt_result_release published ON published.result_id=r.id
                WHERE j.submission_id IS NULL AND published.id IS NULL
                    AND (r.id IS NULL OR v.formal_exam->'$.release.rule.triggers'=JSON_ARRAY('SCHEDULED'))
                """ + seek + " ORDER BY i.created_at,i.submission_id LIMIT :limit", new MapSqlParameterSource("limit", limit)
                .addValue("after", after == null ? null : utc(after.createdAt()))
                .addValue("id", after == null ? null : after.submissionId().toString()),
                (row, index) -> new FormalExamResultWork.Cursor(time(row, "created_at"), uuid(row, "submission"), row.getBoolean("scheduled"))));
    }
    @Override public Backlog backlog(Instant now) {
        return safe(() -> sql.queryForObject("""
                SELECT COUNT(*) total,MIN(next_at) oldest FROM attempt_scheduled_release
                WHERE work_state IN ('PENDING','RETRY') AND next_at<=:now
                """, Map.of("now",utc(now)), (r,n) -> new Backlog(r.getLong("total"),time(r,"oldest"))));
    }
    private static MapSqlParameterSource id(UUID id) { return new MapSqlParameterSource("id",id.toString()); }
    private static UUID uuid(ResultSet r,String name)throws SQLException { return UUID.fromString(r.getString(name)); }
    private static Instant time(ResultSet r,String name)throws SQLException {
        var value=r.getObject(name,LocalDateTime.class); return value==null?null:value.toInstant(ZoneOffset.UTC);
    }
    private static LocalDateTime utc(Instant at) { return at==null?null:LocalDateTime.ofInstant(at,ZoneOffset.UTC); }
    private static <T> T safe(Supplier<T> action) {
        try { return action.get(); }
        catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
        catch (ResultReleaseException failure) { throw new ResultReleaseException(failure.reason()); }
        catch (RuntimeException failure) { throw new ResultReleaseException(CORRUPT); }
    }
}
