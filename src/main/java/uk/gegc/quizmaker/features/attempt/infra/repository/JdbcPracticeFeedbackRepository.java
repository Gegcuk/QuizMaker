package uk.gegc.quizmaker.features.attempt.infra.repository;

import java.util.*;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;
import uk.gegc.quizmaker.features.attempt.domain.repository.PracticeFeedbackRepository;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcPracticeFeedbackRepository implements PracticeFeedbackRepository {
    private final NamedParameterJdbcTemplate jdbc;
    public JdbcPracticeFeedbackRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override public boolean personal(UUID attemptId, UUID revisionId) {
        try {
            return !jdbc.query("""
                    SELECT 1 FROM attempt_start_binding b
                    JOIN attempt_participant_subject s ON s.attempt_id=b.attempt_id AND s.user_id=b.user_id
                    WHERE b.attempt_id=UUID_TO_BIN(:attempt) AND b.revision_id=UUID_TO_BIN(:revision)
                      AND b.schema_version=1 AND NOT EXISTS
                        (SELECT 1 FROM attempt_assignment_start_binding a WHERE a.attempt_id=b.attempt_id)
                    """, Map.of("attempt", attemptId.toString(), "revision", revisionId.toString()), (rs, n) -> true).isEmpty();
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    @Override public boolean recordedHint(UUID attemptId, UUID itemId, UUID commandId) {
        try {
            return !jdbc.query("""
                    SELECT 1 FROM attempt_trace_event WHERE event_id=UUID_TO_BIN(:command)
                    AND command_id=event_id AND attempt_id=UUID_TO_BIN(:attempt) AND item_id=UUID_TO_BIN(:item)
                    AND schema_version=1 AND event_type='HINT_REQUESTED' AND actor_type='PARTICIPANT' AND reason_code='DELIVERED'
                    """, Map.of("command", commandId.toString(), "attempt", attemptId.toString(), "item", itemId.toString()),
                    (rs, n) -> true).isEmpty();
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    @Override public Set<UUID> hintedItems(UUID attemptId) {
        try {
            return Set.copyOf(jdbc.query("""
                    SELECT DISTINCT BIN_TO_UUID(item_id) FROM attempt_trace_event
                    WHERE attempt_id=UUID_TO_BIN(:attempt) AND event_type='HINT_REQUESTED'
                      AND command_id=event_id AND schema_version=1 AND actor_type='PARTICIPANT' AND reason_code='DELIVERED'
                    """, Map.of("attempt", attemptId.toString()), (rs, n) -> UUID.fromString(rs.getString(1))));
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    @Override public void insert(Grade grade) {
        try {
            jdbc.update("""
                    INSERT INTO attempt_practice_feedback
                    (response_id,schema_version,policy_snapshot_id,scoring_contract_id,scoring_contract_version,earned)
                    VALUES (UUID_TO_BIN(:response),1,UUID_TO_BIN(:policy),:contract,:version,:earned)
                    """, Map.of("response", grade.responseId().toString(), "policy", grade.policyId().toString(),
                    "contract", grade.scoring().id(), "version", grade.scoring().version(),
                    "earned", PrivateSqlText.of(Integer.toString(grade.earned()))));
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    @Override public List<Accepted> accepted(UUID attemptId, Set<UUID> itemIds) {
        if (itemIds.isEmpty()) return List.of();
        var args = new MapSqlParameterSource("attempt", attemptId.toString());
        var ids = new StringJoiner(",");
        int index = 0;
        for (var id : itemIds) {
            String name = "item" + index++;
            ids.add("UUID_TO_BIN(:" + name + ")");
            args.addValue(name, id.toString());
        }
        try {
            return jdbc.query("""
                    SELECT BIN_TO_UUID(r.id) response_id, BIN_TO_UUID(r.command_id) command_id,
                      BIN_TO_UUID(r.form_id) form_id, BIN_TO_UUID(r.form_item_id) item_id,
                      BIN_TO_UUID(r.question_revision_id) question_id, r.response_contract_id, r.response_contract_version,
                      BIN_TO_UUID(g.policy_snapshot_id) policy_id, g.scoring_contract_id, g.scoring_contract_version,
                      g.earned, r.schema_version response_schema, g.schema_version feedback_schema
                    FROM attempt_accepted_response r LEFT JOIN attempt_practice_feedback g ON g.response_id=r.id
                    WHERE r.attempt_id=UUID_TO_BIN(:attempt) AND r.form_item_id IN (
                    """ + ids + ")", args, (rs, n) -> {
                var id = UUID.fromString(rs.getString("response_id"));
                String policy = rs.getString("policy_id");
                if (rs.getInt("response_schema") != 1 || policy != null && rs.getInt("feedback_schema") != 1)
                    throw new ResponseAcceptanceException(ResponseAcceptanceException.Reason.UNSUPPORTED);
                var grade = policy == null ? null : new Grade(id, UUID.fromString(policy), new ContractVersion(
                        rs.getString("scoring_contract_id"), rs.getInt("scoring_contract_version")), rs.getInt("earned"));
                return new Accepted(id, UUID.fromString(rs.getString("command_id")), UUID.fromString(rs.getString("form_id")),
                        UUID.fromString(rs.getString("item_id")), UUID.fromString(rs.getString("question_id")),
                        new ContractVersion(rs.getString("response_contract_id"), rs.getInt("response_contract_version")), grade);
            });
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }
}
