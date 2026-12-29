package uk.gegc.quizmaker.features.attempt.infra.repository;

import java.nio.ByteBuffer;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.retake.RetakeEligibility.*;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.AssignmentClassificationUnavailable;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptAllowanceRepository;
import uk.gegc.quizmaker.features.attempt.infra.policy.CanonicalPolicyFormat;
import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.require;

@Repository
public class JdbcAttemptAllowanceRepository implements AttemptAllowanceRepository {
    private final NamedParameterJdbcTemplate sql;
    private static final int READ_BATCH = 512; // SQL bind batch size, never a limit on attempts.
    private final com.fasterxml.jackson.databind.ObjectMapper metadata = new com.fasterxml.jackson.databind.ObjectMapper();
    private final CanonicalPolicyFormat format = new CanonicalPolicyFormat();
    public JdbcAttemptAllowanceRepository(NamedParameterJdbcTemplate sql) { this.sql = sql; }

    private enum PublicationLedger {
        FLAT("attempt_allowance_scope", "attempt_start_binding"),
        SECTIONED("attempt_section_allowance_scope", "attempt_section_start_binding");

        private final String scopeTable;
        private final String bindingTable;

        PublicationLedger(String scopeTable, String bindingTable) {
            this.scopeTable = scopeTable;
            this.bindingTable = bindingTable;
        }

        static PublicationLedger forScope(Scope scope) {
            return switch (scope.kind()) {
                case PUBLICATION -> FLAT;
                case SECTION_PUBLICATION -> SECTIONED;
                case ASSIGNMENT -> throw new AttemptStartException(INVALID_INPUT);
            };
        }
    }

    @Override public void lock(Scope scope, AttemptLimitPolicy policy) {
        transaction();
        var ledger = PublicationLedger.forScope(scope);
        var args = parameters(scope).addValue("maximum", policy.maximumAttempts())
                .addValue("seconds", policy.cooldown().getSeconds()).addValue("nanos", policy.cooldown().getNano());
        // Insert before lookup avoids absent-key shared gap locks. Only this subject/context contends.
        sql.update("""
                INSERT INTO %1$s
                  (user_id,revision_id,publication_version,schema_version,maximum_attempts,cooldown_seconds,cooldown_nanos,start_ids)
                VALUES (:user,:revision,:publication,1,:maximum,:seconds,:nanos,JSON_ARRAY())
                ON DUPLICATE KEY UPDATE user_id=%1$s.user_id
                """.formatted(ledger.scopeTable), args);
        var saved = sql.queryForObject("""
                SELECT * FROM %s
                WHERE user_id=:user AND revision_id=:revision AND publication_version=:publication FOR UPDATE
                """.formatted(ledger.scopeTable), args, (r, i) -> {
            require(r.getInt("schema_version") == 1, ELIGIBILITY_UNAVAILABLE);
            Long maximum = (Long) r.getObject("maximum_attempts");
            return new AttemptLimitPolicy(maximum == null ? AttemptLimitMode.UNLIMITED : AttemptLimitMode.FIXED_COUNT,
                    maximum, Duration.ofSeconds(r.getLong("cooldown_seconds"), r.getInt("cooldown_nanos")));
        });
        require(policy.equals(saved), ALLOWANCE_CONFLICT);
    }

    @Override public Facts readCurrent(Scope scope, AttemptLimitPolicy policy) {
        transaction();
        var ledger = PublicationLedger.forScope(scope);
        var args = parameters(scope);
        // A pre-extension target without durable publication-version evidence is unknown, not empty.
        if (ledger == PublicationLedger.FLAT) {
            var unknown = sql.query("""
                    SELECT user_id FROM attempt_unclassified_publication
                    WHERE user_id=:user AND revision_id=:revision FOR SHARE
                    """, args, (r, i) -> r.getBytes(1));
            if (!unknown.isEmpty()) return new Facts(1, scope, Knowledge.LEGACY_UNCLASSIFIED, List.of(), List.of());
        }
        // The directory supplies current point-read keys, including in an older RR snapshot.
        // It is an index, not completeness evidence: verifyComplete must also compare the
        // authoritative binding census before a denial or before the new start can commit.
        String directory = sql.queryForObject("SELECT CAST(start_ids AS CHAR) FROM " + ledger.scopeTable + " "
                + "WHERE user_id=:user AND revision_id=:revision AND publication_version=:publication FOR UPDATE", args, String.class);
        List<byte[]> ids = new ArrayList<>();
        try {
            var tree = metadata.readTree(directory);
            require(tree != null && tree.isArray(), ELIGIBILITY_UNAVAILABLE);
            for (var id : tree) {
                require(id.isTextual(), ELIGIBILITY_UNAVAILABLE);
                ids.add(bytes(UUID.fromString(id.textValue())));
            }
        } catch (java.io.IOException | IllegalArgumentException invalid) { throw new AttemptStartException(ELIGIBILITY_UNAVAILABLE); }
        if (ids.isEmpty()) return new Facts(1, scope, Knowledge.COMPLETE, List.of(), List.of());
        var starts = new ArrayList<StartFact>();
        for (int offset = 0; offset < ids.size(); offset += READ_BATCH) {
            args.addValue("ids", ids.subList(offset, Math.min(offset + READ_BATCH, ids.size())));
            starts.addAll(sql.query("""
                SELECT b.attempt_id,b.schema_version binding_version,l.*,s.schema_version subject_version,
                       s.user_id,s.subject_type,t.schema_version trace_version,e.schema_version event_version,
                       e.to_execution,e.to_answers,p.canonical_json,p.policy_hash
                FROM %s b FORCE INDEX (PRIMARY)
                JOIN attempt_lifecycle_state l ON l.attempt_id=b.attempt_id
                LEFT JOIN attempt_participant_subject s ON s.attempt_id=b.attempt_id
                LEFT JOIN attempt_trace_stream t ON t.attempt_id=b.attempt_id
                LEFT JOIN attempt_trace_event e ON e.event_id=b.start_event_id AND e.attempt_id=b.attempt_id AND e.event_type='ATTEMPT_STARTED'
                LEFT JOIN attempt_policy_snapshot p ON p.id=t.policy_snapshot_id
                WHERE b.attempt_id IN (:ids) AND b.user_id=:user AND b.revision_id=:revision AND b.publication_version=:publication
                ORDER BY b.attempt_id FOR SHARE
                """.formatted(ledger.bindingTable), args, (r, i) -> {
            require(r.getInt("binding_version") == 1 && r.getInt("lifecycle_version") == 1
                    && r.getInt("subject_version") == 1 && r.getInt("trace_version") == 1
                    && r.getInt("event_version") == 1 && "AUTHENTICATED_USER".equals(r.getString("subject_type"))
                    && Arrays.equals(bytes(scope.subjectId()), r.getBytes("user_id"))
                    && "IN_PROGRESS".equals(r.getString("to_execution"))
                    && "NOT_STARTED".equals(r.getString("to_answers")), ELIGIBILITY_UNAVAILABLE);
            AttemptLimitPolicy captured;
            try {
                String json = r.getString("canonical_json");
                String hash = r.getString("policy_hash");
                var resolution = ledger == PublicationLedger.SECTIONED
                        ? format.decodeSection(json, hash) : format.decode(json, hash);
                require(scope.contextId().equals(resolution.policy().content().quizRevisionId()), ELIGIBILITY_UNAVAILABLE);
                captured = resolution.policy().attempts();
            }
            catch (RuntimeException invalid) { throw new AttemptStartException(ELIGIBILITY_UNAVAILABLE); }
            require(policy.equals(captured), ALLOWANCE_CONFLICT);
            return startFact(r, scope);
        }));
        }
        require(starts.size() == ids.size(), ELIGIBILITY_UNAVAILABLE);
        return new Facts(1, scope, Knowledge.COMPLETE, starts, List.of());
    }

    @Override public void bind(Scope scope, UUID attemptId, UUID startEventId, boolean publicPractice) {
        transaction();
        var ledger = PublicationLedger.forScope(scope);
        require(!publicPractice || ledger == PublicationLedger.FLAT, INVALID_INPUT);
        // The internal writer keeps the original insert shape. V195 is needed only by the public writer.
        String originColumn = publicPractice ? ",public_practice" : "";
        String originValue = publicPractice ? ",TRUE" : "";
        String structure = ledger == PublicationLedger.SECTIONED
                ? "JOIN attempt_form_structure fs ON fs.form_id=f.id AND fs.revision_id=f.quiz_revision_id" : "";
        require(sql.update("""
                INSERT INTO %s
                  (attempt_id,start_event_id,user_id,revision_id,publication_version,schema_version%s)
                SELECT :attempt,:event,:user,:revision,:publication,1%s FROM attempt_trace_stream t
                JOIN attempt_participant_subject s ON s.attempt_id=t.attempt_id AND s.user_id=:user
                JOIN attempt_form f ON f.id=t.form_id AND f.quiz_revision_id=:revision
                %s
                JOIN attempt_lifecycle_state l ON l.attempt_id=t.attempt_id AND l.execution_state='IN_PROGRESS'
                JOIN attempt_trace_event e ON e.event_id=:event AND e.attempt_id=t.attempt_id AND e.event_type='ATTEMPT_STARTED'
                WHERE t.attempt_id=:attempt
                """.formatted(ledger.bindingTable, originColumn, originValue, structure),
                parameters(scope).addValue("attempt", bytes(attemptId)).addValue("event", bytes(startEventId))) == 1, ELIGIBILITY_UNAVAILABLE);
        require(sql.update("""
                UPDATE %s SET start_ids=JSON_ARRAY_APPEND(start_ids,'$',:id)
                WHERE user_id=:user AND revision_id=:revision AND publication_version=:publication
                """.formatted(ledger.scopeTable), parameters(scope).addValue("id", attemptId.toString())) == 1, ELIGIBILITY_UNAVAILABLE);
        verifyComplete(scope);
    }

    @Override public void verifyComplete(Scope scope) {
        transaction();
        var ledger = PublicationLedger.forScope(scope);
        var args = parameters(scope);
        Long indexed = sql.queryForObject("""
                SELECT JSON_LENGTH(start_ids) FROM %s
                WHERE user_id=:user AND revision_id=:revision AND publication_version=:publication FOR UPDATE
                """.formatted(ledger.scopeTable), args, Long.class);
        // A locking census sees committed/own writes even inside a stale RR snapshot. On the
        // allowed path it runs AFTER inserting our binding: no empty-range shared gap lock can
        // deadlock independent first inserts. After this check the command only completes its
        // receipt/commit; a rejecting check always rolls back. The scoped covering index avoids
        // scanning/locking other subjects' histories. No counter or guessed history is used.
        Long actual = sql.queryForObject("""
                SELECT COUNT(*) FROM %s FORCE INDEX (ix_start_binding_scope)
                WHERE user_id=:user AND revision_id=:revision AND publication_version=:publication FOR SHARE
                """.formatted(ledger.bindingTable), args, Long.class);
        require(indexed != null && indexed.equals(actual), ELIGIBILITY_UNAVAILABLE);
    }

    @Override public void lockSectionStart(UUID participantId, UUID structuredRevisionId) {
        transaction();
        sql.update("""
                INSERT INTO attempt_section_start_guard (user_id,revision_id)
                VALUES (:user,:revision) ON DUPLICATE KEY UPDATE user_id=attempt_section_start_guard.user_id
                """, new MapSqlParameterSource("user", bytes(participantId)).addValue("revision", bytes(structuredRevisionId)));
    }

    @Override public void lockAssignment(Scope scope) {
        transaction();
        sql.update("""
                INSERT INTO attempt_formal_assignment_allowance_guard (assignment_id,participant_id)
                VALUES (:assignment,:user) ON DUPLICATE KEY UPDATE participant_id=:user
                """, assignmentParameters(scope));
    }

    @Override public Facts readAssignment(Scope scope, AttemptLimitPolicy policy) {
        transaction();
        var args = assignmentParameters(scope);
        var unclassified = sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM attempt_assignment_start_binding
                FORCE INDEX (ix_formal_assignment_participant)
                WHERE assignment_id=:assignment AND formal_participant_id IS NULL)
                """, args, Boolean.class);
        if (!Boolean.FALSE.equals(unclassified)) {
            return new Facts(1, scope, Knowledge.LEGACY_UNCLASSIFIED, List.of(), List.of());
        }
        // The indexed binding is the ledger. READ_COMMITTED sees committed facts after the
        // participant guard, without locking adjacent learners, snapshots or lifecycle rows.
        var starts = sql.query("""
                SELECT STRAIGHT_JOIN b.attempt_id, l.lifecycle_version, l.activity_kind, l.execution_state,
                       l.answer_collection_state, l.started_at, l.submitted_at, l.updated_at,
                       v.preset_id, v.preset_version,
                       v.formal_exam->>'$.attemptLimit' maximum_attempts,
                       v.formal_exam->>'$.cooldownSeconds' cooldown_seconds
                FROM attempt_assignment_start_binding b FORCE INDEX (ix_formal_assignment_participant)
                JOIN assignment_versions v ON v.assignment_id=b.assignment_id AND v.id=b.assignment_version_id
                LEFT JOIN attempt_lifecycle_state l ON l.attempt_id=b.attempt_id
                WHERE b.assignment_id=:assignment AND b.formal_participant_id=:user
                """, args, (r, i) -> {
            boolean knownLifecycle = r.getInt("lifecycle_version") == 1;
            String activity = r.getString("activity_kind");
            if (!knownLifecycle || !"GRADED".equals(activity)) {
                throw new AssignmentClassificationUnavailable(uuid(r.getBytes("attempt_id")),
                        knownLifecycle && "UNGRADED".equals(activity));
            }
            require("FORMAL_EXAM".equals(r.getString("preset_id")) && r.getInt("preset_version") == 1, ELIGIBILITY_UNAVAILABLE);
            require(policy.maximumAttempts().toString().equals(r.getString("maximum_attempts"))
                    && Long.toString(policy.cooldown().getSeconds()).equals(r.getString("cooldown_seconds")),
                    ALLOWANCE_CONFLICT);
            return startFact(r, scope);
        });
        var adjustments = sql.query("""
                SELECT a.id,a.schema_version,a.actor_id,a.amount,a.restored_attempt_id,a.recorded_at
                FROM formal_attempt_adjustment_keys k
                LEFT JOIN formal_attempt_adjustments a ON a.id=k.id AND a.assignment_id=k.assignment_id
                    AND a.learner_id=k.learner_id AND a.actor_id=k.actor_id AND a.command_id=k.command_id
                WHERE k.assignment_id=:assignment AND k.learner_id=:user
                UNION ALL
                SELECT NULL,NULL,NULL,NULL,NULL,NULL
                FROM formal_attempt_adjustments a
                LEFT JOIN formal_attempt_adjustment_keys k ON k.id=a.id AND k.assignment_id=a.assignment_id
                    AND k.learner_id=a.learner_id AND k.actor_id=a.actor_id AND k.command_id=a.command_id
                WHERE a.assignment_id=:assignment AND a.learner_id=:user AND k.id IS NULL
                """, args, (row, index) -> {
            var key = row.getBytes("id");
            require(key != null, ELIGIBILITY_UNAVAILABLE);
            var id = uuid(key);
            var restored = row.getBytes("restored_attempt_id");
            var amount = row.getLong("amount");
            return new Adjustment(row.getInt("schema_version"), id, scope, uuid(row.getBytes("actor_id")), id,
                    restored == null ? 0 : amount, time(row, "recorded_at"),
                    restored == null ? null : uuid(restored), restored == null ? amount : 0);
        });
        return new Facts(1, scope, Knowledge.COMPLETE, starts, adjustments);
    }

    @Override public Facts readScenarioAssignment(Scope scope, AttemptLimitPolicy policy) {
        transaction();
        var args = assignmentParameters(scope);
        var unclassified = sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM attempt_assignment_start_binding
                WHERE assignment_id=:assignment AND scenario_participant_id IS NULL)
                """, args, Boolean.class);
        if (!Boolean.FALSE.equals(unclassified)) {
            return new Facts(1, scope, Knowledge.LEGACY_UNCLASSIFIED, List.of(), List.of());
        }
        var starts = sql.query("""
                SELECT STRAIGHT_JOIN b.attempt_id, l.lifecycle_version, l.activity_kind, l.execution_state,
                       l.answer_collection_state, l.started_at, l.submitted_at, l.updated_at,
                       v.preset_id, v.preset_version, NULLIF(v.scenario_settings->>'$.attemptLimit','null') maximum_attempts
                FROM attempt_assignment_start_binding b FORCE INDEX (ix_scenario_assignment_participant)
                JOIN assignment_versions v ON v.assignment_id=b.assignment_id AND v.id=b.assignment_version_id
                LEFT JOIN attempt_lifecycle_state l ON l.attempt_id=b.attempt_id
                WHERE b.assignment_id=:assignment AND b.scenario_participant_id=:user
                """, args, (r, i) -> {
            require(r.getInt("lifecycle_version") == 1 && "GRADED".equals(r.getString("activity_kind"))
                    && "ASSIGNED_SCENARIO".equals(r.getString("preset_id")) && r.getInt("preset_version") == 1,
                    ELIGIBILITY_UNAVAILABLE);
            require(Objects.equals(policy.maximumAttempts(), r.getObject("maximum_attempts", Long.class)), ALLOWANCE_CONFLICT);
            return startFact(r, scope);
        });
        return new Facts(1, scope, Knowledge.COMPLETE, starts, List.of());
    }

    private static StartFact startFact(ResultSet r, Scope scope) throws SQLException {
        var state = new AttemptLifecycle.State(1,
                AttemptLifecycle.parseValue(1, AttemptLifecycle.Execution.class, r.getString("execution_state")),
                AttemptLifecycle.parseValue(1, AttemptLifecycle.AnswerCollection.class, r.getString("answer_collection_state")));
        var terminal = time(r, state.execution() == AttemptLifecycle.Execution.CANCELLED ? "updated_at" : "submitted_at");
        return StartFact.of(uuid(r.getBytes("attempt_id")), scope, time(r, "started_at"), terminal, state,
                new ResultFact(1, null, ResultState.NONE));
    }

    private static MapSqlParameterSource assignmentParameters(Scope scope) {
        return new MapSqlParameterSource("user", bytes(scope.subjectId())).addValue("assignment", bytes(scope.contextId()));
    }

    private static void transaction() {
        // No repository transaction interceptor: the owning service sanitizes SQL diagnostics
        // before the first transactional proxy can log them. Never allow autonomous JDBC writes.
        require(TransactionSynchronizationManager.isActualTransactionActive(), PERSISTENCE_UNAVAILABLE);
    }

    private static MapSqlParameterSource parameters(Scope scope) {
        return new MapSqlParameterSource("user", bytes(scope.subjectId())).addValue("revision", bytes(scope.contextId()))
                .addValue("publication", scope.contextVersion());
    }
    private static Instant time(ResultSet r, String column) throws SQLException {
        var value = r.getObject(column, LocalDateTime.class); return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
    private static byte[] bytes(UUID id) { return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
    private static UUID uuid(byte[] bytes) { var b = ByteBuffer.wrap(bytes); return new UUID(b.getLong(), b.getLong()); }
}
