package uk.gegc.quizmaker.features.assignment.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.assignment.application.AssignmentDeadlineService.Command;
import uk.gegc.quizmaker.features.assignment.application.AssignmentDeadlineService.Result;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentDeadlineRepository;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.CORRUPT;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;

@Repository
public class JdbcAssignmentDeadlineRepository implements AssignmentDeadlineRepository {
    private static final String ATTEMPT_LIMITS = """
            FROM attempt_assignment_start_binding b
            JOIN attempt_timing t ON t.attempt_id=b.attempt_id
            JOIN attempt_lifecycle_state l ON l.attempt_id=b.attempt_id
            LEFT JOIN formal_exam_attempt_deadlines d ON d.attempt_id=b.attempt_id AND d.revision=(
                SELECT MAX(prior.revision) FROM formal_exam_attempt_deadlines prior WHERE prior.attempt_id=b.attempt_id)
            WHERE b.assignment_id=UUID_TO_BIN(:assignment) AND b.assignment_version_id=UUID_TO_BIN(:publication)
                AND b.formal_participant_id IS NOT NULL
            """;
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcAssignmentDeadlineRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override public void lockForUpdate(UUID assignment) {
        // Keep the deadline guard separate from the publication head. Attempt commands already own
        // a lifecycle lock, while emergency cancellation locks the publication head before lifecycle.
        require(!jdbc.query("SELECT 1 FROM assignments WHERE id=UUID_TO_BIN(:assignment) FOR UPDATE",
                scope(assignment, null), (row, index) -> true).isEmpty(), CORRUPT);
    }

    @Override public Instant releaseFloor(UUID assignment, Instant original) {
        return jdbc.query("""
                SELECT exam_close FROM formal_exam_deadline_commands
                WHERE assignment_id=UUID_TO_BIN(:assignment) AND attempt_id IS NULL
                ORDER BY exam_close DESC LIMIT 1
                """, scope(assignment, null), (row, index) -> instant(row, "exam_close"))
                .stream().findFirst().filter(value -> value.isAfter(original)).orElse(original);
    }

    @Override public Optional<Saved> receipt(UUID assignment, UUID actor, UUID key) {
        return jdbc.query("""
                SELECT BIN_TO_UUID(id) id,BIN_TO_UUID(attempt_id) attempt_id,expected_version,requested_limit,
                    include_active,reason,exam_close,earliest_release,attempt_deadline
                FROM formal_exam_deadline_commands
                WHERE assignment_id=UUID_TO_BIN(:assignment) AND actor_id=UUID_TO_BIN(:actor)
                    AND command_id=UUID_TO_BIN(:key)
                """, scope(assignment, null).addValue("actor", id(actor)).addValue("key", id(key)),
                (row, index) -> {
                    var attempt = row.getString("attempt_id");
                    long expected = row.getLong("expected_version");
                    var command = new Command(assignment, attempt == null ? null : UUID.fromString(attempt), key,
                            expected, instant(row, "requested_limit"), row.getBoolean("include_active"),
                            row.getString("reason"));
                    var result = new Result(Math.addExact(expected, 1), instant(row, "exam_close"),
                            instant(row, "earliest_release"), instant(row, "attempt_deadline"));
                    return new Saved(UUID.fromString(row.getString("id")), actor, command, result);
                }).stream().findFirst();
    }

    @Override public Optional<AttemptLimits> attemptLimits(UUID assignment, UUID publication, UUID attempt) {
        return jdbc.query("""
                SELECT COALESCE(d.personal_deadline,t.duration_deadline) personal,
                    COALESCE(d.assignment_deadline,t.overall_deadline) assignment_limit,
                    COALESCE(d.effective_deadline,t.effective_deadline) effective,
                    l.execution_state='IN_PROGRESS' active
                """ + ATTEMPT_LIMITS + " AND b.attempt_id=UUID_TO_BIN(:attempt)",
                scope(assignment, publication).addValue("attempt", id(attempt)), (row, index) ->
                        new AttemptLimits(instant(row, "personal"), instant(row, "assignment_limit"),
                                instant(row, "effective"), row.getBoolean("active"))).stream().findFirst();
    }

    @Override public void record(Saved saved, UUID publication, Instant at, Instant previousLimit) {
        var command = saved.command();
        var result = saved.result();
        jdbc.update("""
                INSERT INTO formal_exam_deadline_commands (id,assignment_id,publication_id,actor_id,command_id,
                    attempt_id,expected_version,include_active,reason,recorded_at,previous_limit,requested_limit,
                    exam_close,earliest_release,attempt_deadline)
                VALUES (UUID_TO_BIN(:decision),UUID_TO_BIN(:assignment),UUID_TO_BIN(:publication),UUID_TO_BIN(:actor),
                    UUID_TO_BIN(:key),UUID_TO_BIN(:attempt),:version,:include,:reason,:at,:previous,
                    :requested,:close,:release,:attemptDeadline)
                """, scope(command.assignmentId(), publication).addValue("decision", id(saved.id()))
                .addValue("actor", id(saved.actor())).addValue("key", id(command.commandId()))
                .addValue("attempt", id(command.attemptId())).addValue("version", command.expectedVersion())
                .addValue("include", command.includeActiveAttempts()).addValue("reason", PrivateSqlText.of(command.reason()))
                .addValue("at", local(at)).addValue("previous", local(previousLimit)).addValue("requested", local(command.newLimit()))
                .addValue("close", local(result.examClosesAt())).addValue("release", local(result.earliestReleaseAt()))
                .addValue("attemptDeadline", local(result.attemptDeadline())));
    }

    @Override public void adjustAttempt(Saved saved, AttemptLimits before, Instant personal, Instant assignment) {
        jdbc.update("""
                INSERT INTO formal_exam_attempt_deadlines (attempt_id,revision,decision_id,previous_deadline,
                    personal_deadline,assignment_deadline,effective_deadline)
                VALUES (UUID_TO_BIN(:attempt),:version,UUID_TO_BIN(:decision),:before,:personal,:assigned,:effective)
                """, adjustment(saved).addValue("attempt", id(saved.command().attemptId()))
                .addValue("before", local(before.effective())).addValue("personal", local(personal))
                .addValue("assigned", local(assignment)).addValue("effective", local(saved.result().attemptDeadline())));
        reschedule(saved);
    }

    @Override public void adjustActiveAttempts(Saved saved, UUID publication, Instant at) {
        // The head excludes starts and the deadline guard excludes deadline-sensitive commits.
        // A set-based insert records only this publication's still-open attempts in the same commit.
        jdbc.update("""
                INSERT INTO formal_exam_attempt_deadlines (attempt_id,revision,decision_id,previous_deadline,
                    personal_deadline,assignment_deadline,effective_deadline)
                SELECT b.attempt_id,:version,UUID_TO_BIN(:decision),COALESCE(d.effective_deadline,t.effective_deadline),
                    COALESCE(d.personal_deadline,t.duration_deadline),:close,
                    LEAST(COALESCE(d.personal_deadline,t.duration_deadline),:close)
                """ + ATTEMPT_LIMITS + """
                    AND l.execution_state='IN_PROGRESS' AND COALESCE(d.effective_deadline,t.effective_deadline)>:at
                    AND COALESCE(d.assignment_deadline,t.overall_deadline)<:close
                """, adjustment(saved).addValue("assignment", id(saved.command().assignmentId()))
                .addValue("publication", id(publication)).addValue("at", local(at))
                .addValue("close", local(saved.result().examClosesAt())));
        reschedule(saved);
    }

    private void reschedule(Saved saved) {
        jdbc.update("""
                INSERT INTO attempt_expiry_work (attempt_id,effective_deadline)
                SELECT attempt_id, effective_deadline FROM formal_exam_attempt_deadlines
                WHERE decision_id=UUID_TO_BIN(:decision)
                ON DUPLICATE KEY UPDATE effective_deadline=VALUES(effective_deadline)
                """, adjustment(saved));
    }

    private static MapSqlParameterSource adjustment(Saved saved) {
        return new MapSqlParameterSource("decision", id(saved.id())).addValue("version", saved.result().version());
    }

    private static MapSqlParameterSource scope(UUID assignment, UUID publication) {
        return new MapSqlParameterSource("assignment", id(assignment)).addValue("publication", id(publication));
    }

    private static Object id(UUID value) { return value == null ? null : PrivateSqlText.of(value.toString()); }
    private static LocalDateTime local(Instant value) { return value == null ? null : LocalDateTime.ofInstant(value, ZoneOffset.UTC); }
    private static Instant instant(ResultSet row, String name) throws SQLException {
        var value = row.getObject(name, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
}
