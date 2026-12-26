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
import uk.gegc.quizmaker.features.assignment.application.AssignmentDeadlineService.ActiveAttemptOutcomes;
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
            LEFT JOIN attempt_timing t ON t.attempt_id=b.attempt_id
            LEFT JOIN attempt_lifecycle_state l ON l.attempt_id=b.attempt_id
            LEFT JOIN formal_exam_attempt_deadlines d ON d.attempt_id=b.attempt_id AND d.revision=(
                SELECT MAX(prior.revision) FROM formal_exam_attempt_deadlines prior WHERE prior.attempt_id=b.attempt_id)
            """;
    private static final String PUBLICATION_SCOPE = """
            WHERE b.assignment_id=UUID_TO_BIN(:assignment) AND b.assignment_version_id=UUID_TO_BIN(:publication)
                AND b.formal_participant_id IS NOT NULL
            """;
    private static final String OPEN_ATTEMPT = "l.execution_state='IN_PROGRESS'";
    private static final String EFFECTIVE_DEADLINE = "COALESCE(d.effective_deadline,t.effective_deadline)";
    private static final String PERSONAL_DEADLINE = "COALESCE(d.personal_deadline,t.duration_deadline)";
    private static final String CERTIFICATE_WINDOW_SECONDS =
            "JSON_VALUE(v.formal_exam,'$.certificate.windowSeconds' RETURNING SIGNED)";
    private static final String ADJUSTED_ASSIGNMENT_DEADLINE = """
            LEAST(:close, COALESCE(risk.deadline,:close),
                CASE WHEN CAST(%1$s AS DECIMAL(20,0)) * 1000000
                            < TIMESTAMPDIFF(MICROSECOND, opportunity.first_started_at, :close)
                     THEN TIMESTAMPADD(SECOND, %1$s, opportunity.first_started_at)
                     ELSE :close END)
            """.formatted(CERTIFICATE_WINDOW_SECONDS);
    private static final String TIMING_BINDING = """
            JOIN assignment_versions v ON v.id=b.assignment_version_id AND v.assignment_id=b.assignment_id
            LEFT JOIN attempt_trace_stream s ON s.attempt_id=b.attempt_id
            LEFT JOIN attempt_policy_snapshot p ON p.id=s.policy_snapshot_id AND p.quiz_revision_id=v.quiz_revision_id
            """;
    private static final String OPPORTUNITY_LIMITS = """
            LEFT JOIN formal_exam_opportunities opportunity ON opportunity.assignment_id=b.assignment_id
                AND opportunity.participant_id=b.formal_participant_id AND opportunity.publication_id=b.assignment_version_id
            LEFT JOIN result_selection_risk risk ON risk.attempt_id=b.attempt_id
            """;
    private static final String VALID_TIMING = """
            t.attempt_id IS NOT NULL AND t.schema_version=1 AND t.grace_seconds=0
                AND t.started_at=l.started_at AND l.activity_kind='GRADED'
                AND s.policy_snapshot_id=t.policy_snapshot_id AND p.schema_version=1 AND p.canonical_version IN (1,2)
                AND JSON_VALUE(p.canonical_json,'$.policy.timing.mode')='TOTAL_ATTEMPT'
                AND JSON_VALUE(p.canonical_json,'$.policy.timing.durationSeconds' RETURNING SIGNED)=t.duration_seconds
                AND JSON_VALUE(p.canonical_json,'$.policy.timing.durationNanos' RETURNING SIGNED)=t.duration_nanos
                AND TIMESTAMPDIFF(MICROSECOND,'1970-01-01 00:00:00',t.overall_deadline)=
                    JSON_VALUE(p.canonical_json,'$.policy.timing.overallDeadlineSeconds' RETURNING DECIMAL(20,0))*1000000
                    + JSON_VALUE(p.canonical_json,'$.policy.timing.overallDeadlineNanos' RETURNING SIGNED) DIV 1000
                AND TIMESTAMPDIFF(MICROSECOND,t.started_at,t.duration_deadline)=
                    CAST(t.duration_seconds AS DECIMAL(20,0))*1000000 + t.duration_nanos DIV 1000
                AND t.duration_deadline>t.started_at AND t.overall_deadline>t.started_at
                AND t.effective_deadline=LEAST(t.duration_deadline,t.overall_deadline)
                AND (d.attempt_id IS NULL OR (d.personal_deadline>=t.duration_deadline
                    AND d.assignment_deadline>=t.overall_deadline
                    AND d.effective_deadline>=t.effective_deadline
                    AND d.effective_deadline=LEAST(d.personal_deadline,d.assignment_deadline)))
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
                    include_active,reason,exam_close,earliest_release,attempt_deadline,
                    extended_attempts,unchanged_attempts,pending_expiry_attempts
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
                    var extended = row.getObject("extended_attempts", Long.class);
                    var outcomes = extended == null ? null : new ActiveAttemptOutcomes(extended,
                            row.getLong("unchanged_attempts"), row.getLong("pending_expiry_attempts"));
                    var result = new Result(Math.addExact(expected, 1), instant(row, "exam_close"),
                            instant(row, "earliest_release"), instant(row, "attempt_deadline"), outcomes);
                    return new Saved(UUID.fromString(row.getString("id")), actor, command, result);
                }).stream().findFirst();
    }

    @Override public Optional<AttemptLimits> attemptLimits(UUID assignment, UUID publication, UUID attempt) {
        return jdbc.query("""
                SELECT COALESCE(d.personal_deadline,t.duration_deadline) personal,
                    COALESCE(d.assignment_deadline,t.overall_deadline) assignment_limit,
                    COALESCE(d.effective_deadline,t.effective_deadline) effective,
                    l.execution_state='IN_PROGRESS' active,
                    COALESCE((%s),FALSE) valid_timing
                """.formatted(VALID_TIMING) + ATTEMPT_LIMITS + TIMING_BINDING + PUBLICATION_SCOPE
                + " AND b.attempt_id=UUID_TO_BIN(:attempt)",
                scope(assignment, publication).addValue("attempt", id(attempt)), (row, index) -> {
                    boolean active = row.getBoolean("active");
                    require(!active || row.getBoolean("valid_timing"), CORRUPT);
                    return new AttemptLimits(instant(row, "personal"), instant(row, "assignment_limit"),
                            instant(row, "effective"), active);
                }).stream().findFirst();
    }

    @Override public ActiveAttemptOutcomes assessActiveAttempts(UUID assignment, UUID publication, Instant at, Instant newClose) {
        // A left join keeps missing checkpoints visible. Validate the whole decision scope before any writes.
        return jdbc.queryForObject("""
                SELECT COUNT(CASE WHEN l.attempt_id IS NULL OR l.execution_state='CREATED'
                        OR (%1$s AND NOT COALESCE((%2$s),FALSE)) THEN 1 END) invalid,
                    COUNT(CASE WHEN %1$s AND %3$s>:at AND LEAST(%4$s,%5$s)>%3$s THEN 1 END) extended,
                    COUNT(CASE WHEN %1$s AND %3$s>:at AND LEAST(%4$s,%5$s)<=%3$s THEN 1 END) unchanged,
                    COUNT(CASE WHEN %1$s AND %3$s<=:at THEN 1 END) expired
                """.formatted(OPEN_ATTEMPT, VALID_TIMING, EFFECTIVE_DEADLINE, PERSONAL_DEADLINE, ADJUSTED_ASSIGNMENT_DEADLINE)
                + ATTEMPT_LIMITS + TIMING_BINDING + OPPORTUNITY_LIMITS + PUBLICATION_SCOPE,
                scope(assignment, publication).addValue("at", local(at)).addValue("close", local(newClose)),
                (row, index) -> {
                    require(row.getLong("invalid") == 0, CORRUPT);
                    return new ActiveAttemptOutcomes(row.getLong("extended"), row.getLong("unchanged"), row.getLong("expired"));
                });
    }

    @Override public void record(Saved saved, UUID publication, Instant at, Instant previousLimit) {
        var command = saved.command();
        var result = saved.result();
        jdbc.update("""
                INSERT INTO formal_exam_deadline_commands (id,assignment_id,publication_id,actor_id,command_id,
                    attempt_id,expected_version,include_active,reason,recorded_at,previous_limit,requested_limit,
                    exam_close,earliest_release,attempt_deadline,extended_attempts,unchanged_attempts,pending_expiry_attempts)
                VALUES (UUID_TO_BIN(:decision),UUID_TO_BIN(:assignment),UUID_TO_BIN(:publication),UUID_TO_BIN(:actor),
                    UUID_TO_BIN(:key),UUID_TO_BIN(:attempt),:version,:include,:reason,:at,:previous,
                    :requested,:close,:release,:attemptDeadline,:extended,:unchanged,:pendingExpiry)
                """, scope(command.assignmentId(), publication).addValue("decision", id(saved.id()))
                .addValue("actor", id(saved.actor())).addValue("key", id(command.commandId()))
                .addValue("attempt", id(command.attemptId())).addValue("version", command.expectedVersion())
                .addValue("include", command.includeActiveAttempts()).addValue("reason", PrivateSqlText.of(command.reason()))
                .addValue("at", local(at)).addValue("previous", local(previousLimit)).addValue("requested", local(command.newLimit()))
                .addValue("close", local(result.examClosesAt())).addValue("release", local(result.earliestReleaseAt()))
                .addValue("attemptDeadline", local(result.attemptDeadline()))
                .addValue("extended", result.activeAttemptOutcomes() == null ? null : result.activeAttemptOutcomes().extended())
                .addValue("unchanged", result.activeAttemptOutcomes() == null ? null : result.activeAttemptOutcomes().unchanged())
                .addValue("pendingExpiry", result.activeAttemptOutcomes() == null ? null : result.activeAttemptOutcomes().pendingExpiry()));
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

    @Override public void applyActiveAttemptOutcomes(Saved saved, UUID publication, Instant at) {
        // The head excludes starts and the deadline guard excludes deadline-sensitive commits.
        var parameters = adjustment(saved).addValue("assignment", id(saved.command().assignmentId()))
                .addValue("publication", id(publication)).addValue("at", local(at))
                .addValue("close", local(saved.result().examClosesAt()));
        if (saved.result().activeAttemptOutcomes().pendingExpiry() > 0) {
            // Repair the canonical worker's due index. It still owns the terminal transition in its own transaction.
            jdbc.update("""
                    INSERT INTO attempt_expiry_work (attempt_id,effective_deadline)
                    SELECT b.attempt_id,%1$s
                    """.formatted(EFFECTIVE_DEADLINE) + ATTEMPT_LIMITS + PUBLICATION_SCOPE + """
                        AND l.execution_state='IN_PROGRESS' AND %1$s<=:at
                    ON DUPLICATE KEY UPDATE effective_deadline=VALUES(effective_deadline)
                    """.formatted(EFFECTIVE_DEADLINE), parameters);
        }
        // A set-based insert records only this publication's still-open attempts in the same commit.
        jdbc.update("""
                INSERT INTO formal_exam_attempt_deadlines (attempt_id,revision,decision_id,previous_deadline,
                    personal_deadline,assignment_deadline,effective_deadline)
                SELECT b.attempt_id,:version,UUID_TO_BIN(:decision),COALESCE(d.effective_deadline,t.effective_deadline),
                    COALESCE(d.personal_deadline,t.duration_deadline),%1$s,
                    LEAST(COALESCE(d.personal_deadline,t.duration_deadline),%1$s)
                """.formatted(ADJUSTED_ASSIGNMENT_DEADLINE) + ATTEMPT_LIMITS + TIMING_BINDING
                + OPPORTUNITY_LIMITS + PUBLICATION_SCOPE + """
                    AND l.execution_state='IN_PROGRESS' AND COALESCE(d.effective_deadline,t.effective_deadline)>:at
                    AND COALESCE(d.assignment_deadline,t.overall_deadline)<%1$s
                """.formatted(ADJUSTED_ASSIGNMENT_DEADLINE), parameters);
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
