package uk.gegc.quizmaker.features.result.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;
import uk.gegc.quizmaker.features.result.domain.model.ResultRelease;
import uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfiguration;
import uk.gegc.quizmaker.features.result.domain.model.disclosure.ResultDisclosure;
import uk.gegc.quizmaker.features.result.domain.model.disclosure.ResultDisclosure.Binding;
import uk.gegc.quizmaker.features.result.infra.release.ReleaseConfigurationFormat;
import uk.gegc.quizmaker.features.result.domain.repository.ResultReleaseRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import static uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException.*;
import static uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException.Reason.*;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcResultReleaseRepository implements ResultReleaseRepository {
    static final String RELEASE_TRACE_MATCHES = """
            BINARY t.event_type='RESULT_RELEASED' AND BINARY t.actor_type='SYSTEM' AND BINARY t.reason_code='RELEASED'
                AND t.command_id=IF(m.release_id IS NULL,r.result_id,r.id)
                AND t.item_id IS NULL AND t.from_execution IS NULL AND t.to_execution IS NULL
                AND t2.policy_snapshot_id=a.policy_snapshot_id AND t.form_id=a.form_id AND t.attempt_id=a.attempt_id
                AND (m.release_id IS NULL OR m.result_id=r.result_id)
            """;
    private static final String FORMAL_BINDING_PRESENT = """
            (b.formal_participant_id IS NOT NULL OR BINARY v.preset_id='FORMAL_EXAM')
            """;
    private static final String FORMAL_CONFIGURATION_MATCHES = """
            v.schema_version=1 AND BINARY v.status='PUBLISHED' AND v.policy_schema_version=1
            AND BINARY v.preset_id='FORMAL_EXAM' AND v.preset_version=1
            AND c.id=UUID_TO_BIN(v.formal_exam->>'$.release.configurationId')
            AND c.publication_version=CAST(v.formal_exam->>'$.release.publicationVersion' AS UNSIGNED)
            AND v.formal_exam->'$.release.rule'=CAST(c.canonical_configuration AS JSON)
            """;
    private final NamedParameterJdbcTemplate jdbc;
    private final ReleaseConfigurationFormat configurationFormat = new ReleaseConfigurationFormat();
    public JdbcResultReleaseRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override public Source lockSource(UUID submissionId) {
        try {
            return jdbc.getJdbcTemplate().query("""
                SELECT BIN_TO_UUID(r.id) result_id,BIN_TO_UUID(r.attempt_id) attempt_id,
                    BIN_TO_UUID(r.form_id) form_id,BIN_TO_UUID(r.policy_snapshot_id) policy_id,
                    BIN_TO_UUID(r.quiz_revision_id) revision_id,r.policy_hash,r.created_at,
                    BIN_TO_UUID(q.quiz_id) quiz_id,BIN_TO_UUID(q.owner_id) owner_id,
                    BIN_TO_UUID(u.user_id) user_id,
                    r.schema_version=1 AND r.scoring_contract='binary-result/v1' AND s.schema_version=1
                    AND i.schema_version=1 AND p.schema_version=1 AND p.resolver_version=1 AND p.canonical_version IN (1,2)
                    AND p.hash_algorithm='SHA-256' AND q.schema_version=1 AND f.schema_version=1
                    AND t.schema_version=1 AND u.schema_version=1 AND u.subject_type='AUTHENTICATED_USER'
                    AND l.lifecycle_version=1 AND l.execution_state='SUBMITTED' AND l.answer_collection_state='COMPLETE'
                    AND l.row_version=s.state_version AND l.submitted_at=s.submitted_at
                    AND r.created_at>=s.submitted_at AND r.attempt_id=s.attempt_id
                    AND r.form_id=s.form_id AND r.policy_snapshot_id=s.policy_snapshot_id
                    AND r.quiz_revision_id=s.quiz_revision_id AND r.policy_hash=p.policy_hash
                    AND t.form_id=r.form_id AND t.policy_snapshot_id=r.policy_snapshot_id
                    AND f.quiz_revision_id=r.quiz_revision_id AND p.quiz_revision_id=r.quiz_revision_id
                    AND e.schema_version=1 AND e.created_at=r.created_at AND g.schema_version=1
                    AND g.event_type='AUTOMATIC_GRADE_PRODUCED' AND g.actor_type='SYSTEM' AND g.reason_code='GRADED'
                    AND g.attempt_id=r.attempt_id AND g.form_id=r.form_id AND g.command_id=s.command_id AS consistent
                FROM attempt_finalization_intent i
                JOIN attempt_submission s ON s.id=i.submission_id AND s.attempt_id=i.attempt_id
                JOIN attempt_lifecycle_state l ON l.attempt_id=s.attempt_id
                JOIN attempt_automatic_result r ON r.submission_id=s.id
                JOIN attempt_policy_snapshot p ON p.id=r.policy_snapshot_id
                JOIN quiz_revisions q ON q.id=r.quiz_revision_id
                JOIN attempt_form f ON f.id=r.form_id
                JOIN attempt_trace_stream t ON t.attempt_id=r.attempt_id
                JOIN attempt_participant_subject u ON u.attempt_id=r.attempt_id
                JOIN attempt_result_created e ON e.result_id=r.id
                JOIN attempt_trace_event g ON g.event_id=r.id
                WHERE i.submission_id=UUID_TO_BIN(?) FOR UPDATE OF i,l
                """, ps -> ps.setString(1, submissionId.toString()), (r, n) -> {
                require(r.getBoolean("consistent"), CORRUPT);
                var binding = new Binding(uuid(r, "attempt_id"), uuid(r, "form_id"), uuid(r, "policy_id"),
                        uuid(r, "revision_id"), r.getString("policy_hash"));
                return new Source(submissionId, uuid(r, "result_id"), binding, uuid(r, "quiz_id"),
                        uuid(r, "owner_id"), uuid(r, "user_id"),
                        r.getObject("created_at", LocalDateTime.class).toInstant(ZoneOffset.UTC));
            }).stream().findFirst().orElseThrow(() -> new ResultReleaseException(NOT_READY));
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
    private static UUID uuid(ResultSet row, String column) throws SQLException {
        return UUID.fromString(row.getString(column));
    }

    @Override public Optional<FormalConfiguration> formalConfiguration(Source source) {
        try {
            return jdbc.getJdbcTemplate().query("""
                    SELECT BIN_TO_UUID(c.id) configuration_id,c.publication_version,v.closes_at,
                        BIN_TO_UUID(b.assignment_id) assignment_id,
                    """ + FORMAL_CONFIGURATION_MATCHES + """
                        AND b.formal_participant_id=UUID_TO_BIN(?) AND v.quiz_revision_id=UUID_TO_BIN(?)
                        AND c.quiz_id=UUID_TO_BIN(?) AND c.revision_id=v.quiz_revision_id AS consistent
                    FROM attempt_assignment_start_binding b
                    JOIN assignment_versions v ON v.assignment_id=b.assignment_id AND v.id=b.assignment_version_id
                    JOIN assignments a ON a.id=b.assignment_id
                    LEFT JOIN result_release_configurations c
                        ON c.id=UUID_TO_BIN(v.formal_exam->>'$.release.configurationId')
                    WHERE b.attempt_id=UUID_TO_BIN(?)
                        AND
                    """ + FORMAL_BINDING_PRESENT + """
                    FOR SHARE OF a
                    """, ps -> {
                ps.setString(1, source.subjectId().toString());
                ps.setString(2, source.binding().quizRevisionId().toString());
                ps.setString(3, source.quizId().toString());
                ps.setString(4, source.binding().attemptId().toString());
            }, (row, index) -> {
                require(row.getBoolean("consistent"), CORRUPT);
                var close = row.getObject("closes_at", LocalDateTime.class);
                require(close != null, CORRUPT);
                return new FormalReleaseBinding(uuid(row, "configuration_id"), row.getLong("publication_version"),
                        uuid(row, "assignment_id"), close);
            }).stream().findFirst().map(binding -> {
                var close = binding.close().toInstant(ZoneOffset.UTC);
                return new FormalConfiguration(binding.configuration(), binding.version(), close,
                        releaseFloor(binding.assignment(), close));
            });
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private record FormalReleaseBinding(UUID configuration, long version, UUID assignment, LocalDateTime close) { }

    private Instant releaseFloor(UUID assignment, Instant original) {
        return jdbc.getJdbcTemplate().query("""
                SELECT exam_close FROM formal_exam_deadline_commands
                WHERE assignment_id=UUID_TO_BIN(?) AND attempt_id IS NULL
                ORDER BY exam_close DESC LIMIT 1
                """, ps -> ps.setString(1, assignment.toString()),
                (row, index) -> row.getObject("exam_close", LocalDateTime.class).toInstant(ZoneOffset.UTC))
                .stream().findFirst().filter(close -> close.isAfter(original)).orElse(original);
    }

    @Override public Optional<UUID> submission(UUID attemptId) {
        try {
            return jdbc.query("SELECT BIN_TO_UUID(id) id FROM attempt_submission WHERE attempt_id=UUID_TO_BIN(:id) FOR SHARE",
                    Map.of("id", attemptId.toString()), (r, n) -> UUID.fromString(r.getString("id"))).stream().findFirst();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
    @Override public boolean assignmentBound(UUID attemptId) {
        try {
            return !jdbc.getJdbcTemplate().query(
                    "SELECT 1 FROM attempt_assignment_start_binding WHERE attempt_id=UUID_TO_BIN(?)",
                    ps -> ps.setString(1, attemptId.toString()), (row, n) -> true).isEmpty();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override public Optional<ResultRelease> find(UUID resultId) {
        return Optional.ofNullable(findAll(List.of(resultId)).get(resultId));
    }

    @Override public Map<UUID, ResultRelease> findAll(List<UUID> resultIds) {
        return queryByResultIds("""
                SELECT BIN_TO_UUID(r.result_id) result_id,BIN_TO_UUID(r.id) id,r.schema_version,r.released_at,m.release_id IS NOT NULL AS is_manual,
                """ + RELEASE_TRACE_MATCHES + """
                AS trace_matches
                FROM attempt_result_release r JOIN attempt_automatic_result a ON a.id=r.result_id
                JOIN attempt_trace_event t ON t.event_id=r.id
                JOIN attempt_trace_stream t2 ON t2.attempt_id=a.attempt_id
                LEFT JOIN attempt_manual_release_receipt m ON m.release_id=r.id
                WHERE r.result_id IN (%s) ORDER BY r.result_id FOR SHARE OF r,a,t,t2
                """, resultIds, (r, n) -> {
            require(r.getBoolean("trace_matches"), CORRUPT);
            return new ResultRelease(uuid(r, "id"), r.getInt("schema_version"), uuid(r, "result_id"),
                    r.getObject("released_at", LocalDateTime.class).toInstant(ZoneOffset.UTC), r.getBoolean("is_manual"));
        });
    }

    @Override public boolean scheduled(UUID resultId) {
        try {
            return !jdbc.getJdbcTemplate().query("SELECT 1 FROM attempt_scheduled_release WHERE result_id=UUID_TO_BIN(?)",
                    ps -> ps.setString(1, resultId.toString()), (row, n) -> true).isEmpty();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
    @Override public Optional<ReleaseConfiguration> scheduledRule(UUID resultId) {
        return Optional.ofNullable(scheduledRules(List.of(resultId)).get(resultId));
    }

    @Override public Map<UUID, ReleaseConfiguration> scheduledRules(List<UUID> resultIds) {
        return queryByResultIds("""
                    SELECT BIN_TO_UUID(j.result_id) result_id,c.canonical_configuration,c.configuration_hash,j.configuration_hash captured_hash,j.due_at,
                        j.schema_version=1 AND c.revision_id=r.quiz_revision_id AND c.quiz_id=q.quiz_id
                        AND j.submission_id=r.submission_id AND j.registered_at>=r.created_at
                        AND ((j.work_state='RELEASED' AND released.id=j.event_id
                            AND released.released_at>=j.due_at AND released.released_at>=j.registered_at)
                            OR (j.work_state<>'RELEASED' AND released.id IS NULL))
                        AND CASE WHEN
                    """ + FORMAL_BINDING_PRESENT + """
                        THEN
                    """ + FORMAL_CONFIGURATION_MATCHES + """
                            AND v.quiz_revision_id=r.quiz_revision_id AND b.formal_participant_id=u.user_id
                            AND j.due_at>=v.closes_at
                        ELSE TRUE END AS consistent
                    FROM attempt_scheduled_release j
                    LEFT JOIN result_release_configurations c ON c.id=j.configuration_id
                    JOIN attempt_automatic_result r ON r.id=j.result_id
                    LEFT JOIN attempt_result_release released ON released.result_id=r.id
                    LEFT JOIN attempt_assignment_start_binding b ON b.attempt_id=r.attempt_id
                    LEFT JOIN assignment_versions v ON v.assignment_id=b.assignment_id AND v.id=b.assignment_version_id
                    LEFT JOIN attempt_participant_subject u ON u.attempt_id=r.attempt_id
                    JOIN quiz_revisions q ON q.id=r.quiz_revision_id WHERE j.result_id IN (%s)
                    """, resultIds, (r, n) -> {
            require(r.getBoolean("consistent") && Objects.equals(r.getString("configuration_hash"),r.getString("captured_hash")), CORRUPT);
            var rule = configurationFormat.decode(r.getString("canonical_configuration"),r.getString("captured_hash"));
            require(rule.family() == ResultDisclosure.Family.FORMAL_ASSESSMENT
                    && rule.triggers().equals(Set.of(ReleaseConfiguration.Trigger.SCHEDULED))
                    && rule.schedule().instant().equals(r.getObject("due_at", LocalDateTime.class).toInstant(ZoneOffset.UTC)), UNSUPPORTED);
            return rule;
        });
    }

    @Override public Optional<ReleaseConfiguration> manualRule(UUID resultId) {
        return Optional.ofNullable(manualRules(List.of(resultId)).get(resultId));
    }

    @Override public Map<UUID, ReleaseConfiguration> manualRules(List<UUID> resultIds) {
        return queryByResultIds("""
                    SELECT BIN_TO_UUID(m.result_id) result_id,c.canonical_configuration, m.configuration_hash,
                           c.configuration_hash=m.configuration_hash AND c.revision_id=r.quiz_revision_id
                           AND c.quiz_id=q.quiz_id AND p.result_id=r.id AND p.released_at>=r.created_at
                           AND v.schema_version=1 AND v.scope_kind='ORGANIZATION' AND v.organization_id IS NOT NULL
                           AND v.quiz_revision_id=r.quiz_revision_id
                           AND CASE WHEN
                    """ + FORMAL_BINDING_PRESENT + """
                           THEN
                    """ + FORMAL_CONFIGURATION_MATCHES + """
                               AND b.formal_participant_id=u.user_id AND p.released_at>=v.closes_at
                           ELSE TRUE END AS consistent
                    FROM attempt_manual_release_receipt m
                    JOIN result_release_configurations c ON c.id=m.configuration_id
                    JOIN attempt_automatic_result r ON r.id=m.result_id
                    JOIN quiz_revisions q ON q.id=r.quiz_revision_id
                    JOIN attempt_result_release p ON p.id=m.release_id
                    LEFT JOIN attempt_assignment_start_binding b
                        ON b.attempt_id=r.attempt_id AND b.assignment_version_id=m.assignment_version_id
                    LEFT JOIN assignment_versions v ON v.assignment_id=b.assignment_id AND v.id=b.assignment_version_id
                    LEFT JOIN attempt_participant_subject u ON u.attempt_id=r.attempt_id
                    WHERE m.result_id IN (%s)
                    """, resultIds, (r, n) -> {
            require(r.getBoolean("consistent"), CORRUPT);
            var rule = configurationFormat.decode(r.getString("canonical_configuration"), r.getString("configuration_hash"));
            require(rule.family() == ResultDisclosure.Family.FORMAL_ASSESSMENT
                    && rule.triggers().equals(Set.of(ReleaseConfiguration.Trigger.MANUAL)), UNSUPPORTED);
            return rule;
        });
    }

    private <T> Map<UUID, T> queryByResultIds(String query, List<UUID> resultIds, RowMapper<T> mapper) {
        if (resultIds.isEmpty()) return Map.of();
        var parameters = String.join(",", Collections.nCopies(resultIds.size(), "UUID_TO_BIN(?)"));
        try {
            var collected = new HashMap<UUID,T>();
            jdbc.getJdbcTemplate().query(query.formatted(parameters), statement -> {
                for (int i = 0; i < resultIds.size(); i++) statement.setString(i + 1, resultIds.get(i).toString());
            }, (ResultSet row) -> {
                var id = uuid(row, "result_id");
                require(collected.putIfAbsent(id, mapper.mapRow(row, 0)) == null, CORRUPT);
            });
            return collected;
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override public void insert(ResultRelease release) {
        try {
            jdbc.getJdbcTemplate().update("""
                INSERT INTO attempt_result_release(id,schema_version,result_id,released_at)
                VALUES(UUID_TO_BIN(?),?,UUID_TO_BIN(?),?)
                """, ps -> {
                ps.setString(1, release.id().toString());
                ps.setInt(2, release.version());
                ps.setString(3, release.resultId().toString());
                ps.setObject(4, LocalDateTime.ofInstant(release.releasedAt(), ZoneOffset.UTC));
            });
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
}
