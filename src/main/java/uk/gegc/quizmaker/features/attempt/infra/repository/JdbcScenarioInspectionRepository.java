package uk.gegc.quizmaker.features.attempt.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionService.Decision;
import uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionService.EvidenceRef;
import uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionService.Transition;
import uk.gegc.quizmaker.features.attempt.domain.repository.ScenarioInspectionRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptSubmissionRepository.Cause;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraph;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

@Repository
@ConditionalOnProperty(name = "quizmaker.attempts.scenario-inspection-enabled", havingValue = "true")
class JdbcScenarioInspectionRepository implements ScenarioInspectionRepository {
    private static final String DECISION_RANGE = """
            d.form_id=UUID_TO_BIN(:form) AND d.expected_form_version>=:offset AND d.expected_form_version<:end
            """;
    private final NamedParameterJdbcTemplate jdbc;

    JdbcScenarioInspectionRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override public Optional<Graph> graph(UUID quiz, UUID revision) {
        return safe(() -> jdbc.query("""
                SELECT BIN_TO_UUID(g.entry_node_id) entry_id,g.schema_version,g.node_count,g.edge_count,
                       (SELECT COUNT(*) FROM quiz_scenario_nodes n WHERE n.quiz_revision_id=r.id) saved_nodes,
                       (SELECT COUNT(*) FROM quiz_scenario_edges e WHERE e.quiz_revision_id=r.id) saved_edges
                FROM quiz_revisions r JOIN quiz_scenario_graphs g ON g.quiz_revision_id=r.id
                JOIN quiz_scenario_publication_keys k ON k.quiz_revision_id=r.id AND k.published_revision_id=r.id
                WHERE r.id=UUID_TO_BIN(:revision) AND r.quiz_id=UUID_TO_BIN(:quiz) AND r.schema_version=4
                """, id("revision", revision).addValue("quiz", privateId(quiz)),
                (row, index) -> new Graph(uuid(row, "entry_id"), row.getInt("schema_version"), row.getInt("node_count"),
                        row.getInt("edge_count"), row.getInt("saved_nodes"), row.getInt("saved_edges"))).stream().findFirst());
    }

    @Override public List<ScenarioGraph.Node> nodes(UUID revision, int offset, int limit) {
        return safe(() -> jdbc.query("""
                SELECT BIN_TO_UUID(id) id,authored_position,node_type,BIN_TO_UUID(item_id) item_id
                FROM quiz_scenario_nodes WHERE quiz_revision_id=UUID_TO_BIN(:revision)
                ORDER BY authored_position LIMIT :limit OFFSET :offset
                """, page(revision, offset, limit), (row, index) -> new ScenarioGraph.Node(uuid(row, "id"),
                row.getInt("authored_position"), ScenarioGraph.NodeType.valueOf(row.getString("node_type")), uuid(row, "item_id"))));
    }

    @Override public List<ScenarioGraph.Edge> edges(UUID revision, int offset, int limit) {
        return safe(() -> jdbc.query("""
                SELECT BIN_TO_UUID(id) id,BIN_TO_UUID(from_node_id) source_id,BIN_TO_UUID(to_node_id) target_id,
                       authored_position,edge_type,condition_version,condition_payload
                FROM quiz_scenario_edges WHERE quiz_revision_id=UUID_TO_BIN(:revision)
                ORDER BY from_node_id,authored_position LIMIT :limit OFFSET :offset
                """, page(revision, offset, limit), (row, index) -> new ScenarioGraph.Edge(uuid(row, "id"),
                uuid(row, "source_id"), uuid(row, "target_id"), row.getInt("authored_position"),
                ScenarioGraph.EdgeType.valueOf(row.getString("edge_type")),
                row.getObject("condition_version", Integer.class), row.getString("condition_payload"))));
    }

    @Override public Optional<Binding> binding(UUID attempt) {
        // Bounded, nonlocking identity probe. Authorization precedes access to path and lifecycle locks.
        return safe(() -> jdbc.query("""
                SELECT BIN_TO_UUID(r.quiz_id) quiz_id,BIN_TO_UUID(r.id) revision_id,
                       BIN_TO_UUID(b.assignment_id) assignment_id,BIN_TO_UUID(v.id) publication_id,
                       BIN_TO_UUID(v.organization_id) organization_id,BIN_TO_UUID(b.scenario_participant_id) learner_id
                FROM attempt_assignment_start_binding b
                JOIN assignment_versions v ON v.id=b.assignment_version_id AND v.assignment_id=b.assignment_id
                JOIN quiz_revisions r ON r.id=v.quiz_revision_id
                WHERE b.attempt_id=UUID_TO_BIN(:attempt) AND b.scenario_participant_id IS NOT NULL
                  AND BINARY v.status='PUBLISHED' AND BINARY v.preset_id='ASSIGNED_SCENARIO' AND r.schema_version=4
                """, id("attempt", attempt), (row, index) -> new Binding(uuid(row, "quiz_id"), uuid(row, "revision_id"),
                uuid(row, "assignment_id"), uuid(row, "publication_id"), uuid(row, "organization_id"),
                uuid(row, "learner_id"))).stream().findFirst());
    }

    @Override public Position position(UUID attempt, UUID form, UUID revision, long formVersion) {
        return safe(() -> jdbc.queryForObject("""
                SELECT (SELECT s.completion_cause FROM attempt_submission s
                    JOIN attempt_branch_path p ON p.attempt_id=s.attempt_id AND p.policy_snapshot_id=s.policy_snapshot_id
                    JOIN attempt_lifecycle_state l ON l.attempt_id=s.attempt_id AND l.row_version=s.state_version
                    WHERE s.attempt_id=UUID_TO_BIN(:attempt) AND s.form_id=UUID_TO_BIN(:form)
                      AND s.quiz_revision_id=UUID_TO_BIN(:revision) AND s.schema_version=1
                      AND s.submitted_at=l.submitted_at) completion_cause,
                  EXISTS(SELECT 1 FROM attempt_expiry_receipt WHERE attempt_id=UUID_TO_BIN(:attempt)) expiry_receipt,
                  EXISTS(SELECT 1 FROM attempt_form_item i JOIN attempt_accepted_response a
                    ON a.form_id=i.form_id AND a.form_item_id=i.id
                    WHERE i.form_id=UUID_TO_BIN(:form) AND i.position=:position
                      AND a.attempt_id=UUID_TO_BIN(:attempt)) current_answered
                """, id("attempt", attempt).addValue("revision", privateId(revision))
                .addValue("form", privateId(form)).addValue("position", formVersion - 1),
                (row, index) -> {
                    String completion = row.getString("completion_cause");
                    return new Position(completion == null ? null : Cause.valueOf(completion),
                            row.getBoolean("expiry_receipt"), row.getBoolean("current_answered"));
                }));
    }

    @Override public List<Decision> decisions(UUID form, int offset, int limit) {
        return safe(() -> {
            var parameters = id("form", form).addValue("offset", offset).addValue("end", offset + limit);
            var transitions = new HashMap<Integer, List<Transition>>();
            jdbc.query("""
                    SELECT d.expected_form_version,BIN_TO_UUID(e.edge_id) edge_id,g.edge_type,g.condition_version
                    FROM attempt_branch_decision d JOIN attempt_branch_edge e USING(form_id,decision_id)
                    JOIN quiz_scenario_edges g ON g.quiz_revision_id=e.quiz_revision_id AND g.id=e.edge_id
                    WHERE %s ORDER BY d.expected_form_version,e.edge_position
                    """.formatted(DECISION_RANGE), parameters, (RowCallbackHandler) row ->
                    transitions.computeIfAbsent(row.getInt(1), key -> new ArrayList<>())
                            .add(new Transition(uuid(row, "edge_id"), ScenarioGraph.EdgeType.valueOf(row.getString("edge_type")),
                                    row.getObject("condition_version", Integer.class))));

            var evidence = new HashMap<Integer, List<EvidenceRef>>();
            jdbc.query("""
                    WITH selected AS (
                        SELECT d.form_id,d.decision_id,d.expected_form_version,d.accepted_response_id
                        FROM attempt_branch_decision d WHERE %s
                    ), refs AS (
                        SELECT d.expected_form_version,d.accepted_response_id FROM selected d
                        WHERE d.accepted_response_id IS NOT NULL
                        UNION ALL
                        SELECT d.expected_form_version,x.accepted_response_id FROM selected d
                        JOIN attempt_branch_decision_answer x USING(form_id,decision_id)
                    )
                    SELECT ref.expected_form_version,BIN_TO_UUID(a.id) answer_id,BIN_TO_UUID(a.form_item_id) item_id
                    FROM refs ref JOIN attempt_accepted_response a ON a.id=ref.accepted_response_id
                    JOIN attempt_form_item i ON i.form_id=a.form_id AND i.id=a.form_item_id
                    ORDER BY ref.expected_form_version,i.position
                    """.formatted(DECISION_RANGE), parameters, (RowCallbackHandler) row ->
                    evidence.computeIfAbsent(row.getInt(1), key -> new ArrayList<>())
                            .add(new EvidenceRef(uuid(row, "item_id"), uuid(row, "answer_id"))));

            return jdbc.query("""
                    SELECT d.expected_state_version,d.expected_form_version,BIN_TO_UUID(d.source_node_id) source_id,
                           BIN_TO_UUID(d.target_node_id) target_id,BIN_TO_UUID(d.appended_item_id) item_id
                    FROM attempt_branch_decision d WHERE %s ORDER BY d.expected_form_version
                    """.formatted(DECISION_RANGE), parameters, (row, index) -> {
                int step = row.getInt("expected_form_version");
                return new Decision(row.getLong("expected_state_version"), step, uuid(row, "source_id"),
                        uuid(row, "target_id"), uuid(row, "item_id"), List.copyOf(transitions.getOrDefault(step, List.of())),
                        List.copyOf(evidence.getOrDefault(step, List.of())));
            });
        });
    }

    private static MapSqlParameterSource page(UUID revision, int offset, int limit) {
        return id("revision", revision).addValue("offset", offset).addValue("limit", limit);
    }

    private static MapSqlParameterSource id(String name, UUID value) {
        return new MapSqlParameterSource(name, privateId(value));
    }

    private static Object privateId(UUID value) {
        return value == null ? null : PrivateSqlText.of(value.toString());
    }

    private static UUID uuid(ResultSet row, String name) throws SQLException {
        String value = row.getString(name);
        return value == null ? null : UUID.fromString(value);
    }

    private static <T> T safe(Supplier<T> work) {
        try { return work.get(); }
        catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }
}
