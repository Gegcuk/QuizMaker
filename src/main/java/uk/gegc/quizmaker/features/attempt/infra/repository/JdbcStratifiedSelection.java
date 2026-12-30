package uk.gegc.quizmaker.features.attempt.infra.repository;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.SqlValue;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedFormException;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.SelectionPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection.Evidence;
import uk.gegc.quizmaker.features.attempt.infra.policy.SelectionPolicyJson;
import uk.gegc.quizmaker.features.attempt.infra.selection.SelectionEvidenceJson;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.form.FixedFormException.Reason.INVALID_STORED_FORM;

/** Bounded immutable evidence for verification when the operation has not loaded the revision. */
final class JdbcStratifiedSelection {
    static final String STRATIFIED_POLICY = "BINARY JSON_UNQUOTE(JSON_EXTRACT(p.canonical_json,'$.policy.questionSelection.mode'))='STRATIFIED'";
    private static final String GRADES = """
            (SELECT JSON_OBJECTAGG(BIN_TO_UUID(fi.source_item_id),
                CASE WHEN BINARY q.difficulty_scale_version='difficulty-scale/v1' THEN q.difficulty_grade END)
             FROM attempt_form_item fi
             JOIN quiz_revision_items i ON i.id=fi.source_item_id AND i.quiz_revision_id=f.quiz_revision_id
             JOIN question_revisions q ON q.id=i.question_revision_id
             WHERE fi.form_id=f.id)
            """;
    private static final String REVISION_ITEM_COUNT = """
            (SELECT COUNT(*) FROM quiz_revision_items bank WHERE bank.quiz_revision_id=f.quiz_revision_id)
            """;
    private static final JsonMapper JSON = JsonMapper.builder().addModule(SelectionPolicyJson.module()).build();
    private final NamedParameterJdbcTemplate jdbc;

    JdbcStratifiedSelection(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    void verifyAttempt(UUID ownerId, UUID attemptId, UUID formId, UUID revisionId) {
        var params = Map.of("owner", privateId(ownerId), "attempt", privateId(attemptId),
                "form", privateId(formId), "revision", privateId(revisionId));
        try {
            var verified = jdbc.query("""
                    SELECT r.schema_version, JSON_EXTRACT(p.canonical_json,'$.policy.questionSelection') AS captured,
                        e.evidence_json, %2$s AS grades, %3$s AS candidate_count
                    FROM attempt_trace_stream s
                    JOIN attempt_form f ON f.id=s.form_id AND f.id=UUID_TO_BIN(:form)
                    JOIN quiz_revisions r ON r.id=f.quiz_revision_id AND r.id=UUID_TO_BIN(:revision)
                    JOIN attempt_policy_snapshot p ON p.id=s.policy_snapshot_id AND p.quiz_revision_id=r.id
                    JOIN attempt_form_selection e ON e.form_id=f.id
                    WHERE s.attempt_id=UUID_TO_BIN(:attempt) AND r.owner_id=UUID_TO_BIN(:owner) AND %1$s
                    FOR SHARE OF e
                    """.formatted(STRATIFIED_POLICY, GRADES, REVISION_ITEM_COUNT), params, (row, index) -> {
                var evidence = SelectionEvidenceJson.decode(row.getString("evidence_json"));
                return evidence.quizRevisionId().equals(revisionId)
                        && evidence.revisionSchemaVersion() == row.getInt("schema_version")
                        && evidence.configuration().equals(capturedPolicy(row.getString("captured")).configuration())
                        && matches(evidence, row.getString("grades"), row.getLong("candidate_count"));
            });
            if (!verified.equals(java.util.List.of(true))) throw corrupt();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    void verifyForm(UUID formId, Evidence evidence) {
        var verified = jdbc.queryForObject("""
                SELECT %s AS grades, %s AS candidate_count FROM attempt_form f WHERE f.id=UUID_TO_BIN(:form)
                """.formatted(GRADES, REVISION_ITEM_COUNT), Map.of("form", privateId(formId)),
                (row, index) -> matches(evidence, row.getString("grades"), row.getLong("candidate_count")));
        if (!Boolean.TRUE.equals(verified)) throw corrupt();
    }

    private static SelectionPolicy capturedPolicy(String policy) {
        try { return JSON.readValue(policy, SelectionPolicy.class); }
        catch (Exception invalid) { throw corrupt(); }
    }

    private static boolean matches(Evidence evidence, String projection, long candidateCount) {
        if (!evidence.matchesCandidateCount(candidateCount)) return false;
        try {
            var node = JSON.readTree(projection);
            if (node == null || !node.isObject()) return false;
            var grades = new HashMap<UUID, Integer>();
            node.fields().forEachRemaining(field -> {
                var grade = field.getValue();
                grades.put(UUID.fromString(field.getKey()), grade.isIntegralNumber() ? grade.intValue() : null);
            });
            return evidence.matchesRecordedGrades(grades);
        } catch (Exception invalid) {
            throw corrupt();
        }
    }

    private static SqlValue privateId(UUID id) { return PrivateSqlText.of(id.toString()); }
    private static FixedFormException corrupt() { return new FixedFormException(INVALID_STORED_FORM); }
}
