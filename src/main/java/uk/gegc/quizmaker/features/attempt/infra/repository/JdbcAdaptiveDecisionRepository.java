package uk.gegc.quizmaker.features.attempt.infra.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.domain.model.ordering.FormOptionOrder;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveDecisionException;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveHistory;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveHistory.*;
import uk.gegc.quizmaker.features.attempt.domain.repository.AdaptiveDecisionRepository;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.nio.ByteBuffer;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;

import static uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveDecisionException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveDecisionException.require;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcAdaptiveDecisionRepository implements AdaptiveDecisionRepository {
    private static final ObjectMapper JSON = new ObjectMapper();
    // Same projection for fresh scoring and history checks. On replay only the digest of
    // the normalized bytes leaves MySQL. The binding hash includes both contract versions.
    private static final String RESPONSE_FINGERPRINT = """
            SHA2(CONCAT('adaptive-response/v1|', HEX(r.question_revision_id), '|', HEX(r.response_contract_id),
                        '|', r.response_contract_version, '|', b.binding_hash, '|', CAST(r.normalized_response AS BINARY)), 256)
            """;
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcAdaptiveDecisionRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override public AdaptiveHistory lock(Scope scope) {
        var p = parameters(scope);
        try {
            // Lock only this admission. Joined publication and trace roots can be shared by readers.
            record Head(String exclusions, int count, String digest) { }
            var head = jdbc.query("""
                    SELECT a.excluded_at_start,a.decision_count,a.head_digest
                    FROM attempt_adaptive_admission a
                    JOIN attempt_trace_stream s ON s.form_id=a.form_id AND s.attempt_id=:attempt
                    WHERE a.form_id=:form AND s.policy_snapshot_id=:policy AND s.schema_version=1
                    FOR UPDATE OF a
                    """, p, (r,n) -> new Head(r.getString(1), r.getInt(2), hex(r.getBytes(3))))
                    .stream().findFirst().orElseThrow(() -> new AdaptiveDecisionException(CORRUPT));
            var exclusions = Arrays.asList(JSON.readValue(head.exclusions(), UUID[].class));
            require(exclusions.stream().noneMatch(Objects::isNull), CORRUPT);
            // At most twenty selected occurrences and one stop. Missing joins must not hide a
            // damaged decision. Validate both the original trace and the preceding accepted ID.
            var steps = jdbc.query("""
                    SELECT d.*,i.source_item_id,t.event_id AS verified_trace,r.id AS verified_answer,
                           %s AS response_fingerprint
                    FROM attempt_adaptive_decision d
                    LEFT JOIN attempt_form_item i ON i.form_id=d.form_id AND i.id=d.appended_item_id
                    LEFT JOIN attempt_trace_event t ON t.event_id=d.trace_event_id AND t.attempt_id=d.attempt_id
                        AND t.form_id=d.form_id AND t.event_type='ADAPTIVE_DECIDED' AND t.command_id=d.decision_id
                        AND t.item_id <=> d.appended_item_id AND t.actor_type='SYSTEM' AND t.reason_code='ACCEPTED'
                    LEFT JOIN attempt_form_item prev ON prev.form_id=d.form_id AND prev.position=d.expected_form_version-1
                    LEFT JOIN attempt_accepted_response r ON r.id=d.accepted_response_id AND r.attempt_id=d.attempt_id
                        AND r.form_id=d.form_id AND r.form_item_id=prev.id AND r.schema_version=1
                    LEFT JOIN question_revision_contract_bindings b ON b.question_revision_id=r.question_revision_id
                    WHERE d.form_id=:form ORDER BY d.expected_form_version
                    """.formatted(RESPONSE_FINGERPRINT), p, (r,n) -> {
                var answer = uuid(r,"verified_answer");
                require(scope.attempt().equals(uuid(r,"attempt_id")) && r.getInt("evidence_version")==1
                        && scope.strategy()==r.getInt("strategy_version")
                        && scope.fingerprint().equals(hex(r.getBytes("configuration_fingerprint")))
                        && uuid(r,"verified_trace") != null
                        && Objects.equals(uuid(r,"accepted_response_id"),answer), CORRUPT);
                return new Step(uuid(r,"decision_id"), r.getLong("expected_state_version"), r.getInt("expected_form_version"),
                        answer == null ? null : new ResponseRef(answer, r.getString("response_fingerprint")),
                        hex(r.getBytes("input_fingerprint")), uuid(r,"appended_item_id"),
                        uuid(r,"source_item_id"), r.getString("reason"), r.getObject("requested_grade", Integer.class),
                        r.getObject("selected_grade", Integer.class), uuid(r,"trace_event_id"));
            });
            return new AdaptiveHistory(exclusions, head.count(), head.digest(), steps);
        } catch (JsonProcessingException invalid) { throw new AdaptiveDecisionException(CORRUPT); }
        catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    @Override public List<Answer> answers(Scope scope) {
        try {
            return jdbc.query("""
                    SELECT r.id,r.schema_version,r.form_id,r.form_item_id,r.question_revision_id,r.response_contract_id,
                           r.response_contract_version,r.normalized_response,i.position,%s AS response_fingerprint
                    FROM attempt_accepted_response r
                    LEFT JOIN attempt_form_item i ON i.form_id=:form AND i.id=r.form_item_id
                    LEFT JOIN question_revision_contract_bindings b ON b.question_revision_id=r.question_revision_id
                    WHERE r.attempt_id=:attempt ORDER BY i.position LIMIT 21
                    """.formatted(RESPONSE_FINGERPRINT), parameters(scope), (r,n) -> {
                require(scope.form().equals(uuid(r,"form_id")) && r.getInt("schema_version")==1
                        && r.getInt("position")==n && !r.wasNull(), CORRUPT);
                return new Answer(new ResponseRef(uuid(r,"id"), r.getString("response_fingerprint")),
                        uuid(r,"form_item_id"), uuid(r,"question_revision_id"),
                        new ContractVersion(r.getString("response_contract_id"),r.getInt("response_contract_version")),
                        r.getString("normalized_response"));
            });
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    @Override public void append(FixedForm prefix, FormOptionOrder order, FixedForm.Item item, FormOptionOrder.Item options) {
        try { require(JdbcFormOptionOrderRepository.append(jdbc, prefix, order, item, options), CORRUPT); }
        catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    @Override public void record(Scope scope, AdaptiveHistory before, Step step) {
        var p = parameters(scope).addValue("decision", bytes(step.decision())).addValue("state", step.state())
                .addValue("position", step.position()).addValue("answer", bytes(step.responseId()))
                .addValue("strategy", scope.strategy()).addValue("fingerprint", HexFormat.of().parseHex(scope.fingerprint()))
                .addValue("input", HexFormat.of().parseHex(step.input())).addValue("item", bytes(step.item()))
                .addValue("reason", PrivateSqlText.of(step.reason())).addValue("requested", step.requestedGrade())
                .addValue("selected", step.selectedGrade()).addValue("trace", bytes(step.trace()))
                .addValue("previous", HexFormat.of().parseHex(before.head())).addValue("head", HexFormat.of().parseHex(step.digest()));
        try {
            require(jdbc.update("""
                    INSERT INTO attempt_adaptive_decision(form_id,decision_id,attempt_id,evidence_version,strategy_version,
                        configuration_fingerprint,expected_state_version,expected_form_version,accepted_response_id,
                        input_fingerprint,appended_item_id,reason,requested_grade,selected_grade,trace_event_id)
                    VALUES(:form,:decision,:attempt,1,:strategy,:fingerprint,:state,:position,:answer,
                           :input,:item,:reason,:requested,:selected,:trace)
                    """, p) == 1, CORRUPT);
            require(jdbc.update("""
                    UPDATE attempt_adaptive_admission SET decision_count=decision_count+1,head_digest=:head
                    WHERE form_id=:form AND decision_count=:position AND head_digest=:previous
                    """, p) == 1, STALE);
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    private static MapSqlParameterSource parameters(Scope s) {
        return new MapSqlParameterSource("form", bytes(s.form())).addValue("attempt", bytes(s.attempt()))
                .addValue("policy", bytes(s.policy()));
    }

    private static String hex(byte[] digest) { return HexFormat.of().formatHex(digest); }
    private static byte[] bytes(UUID id) {
        return id == null ? null : ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }
    private static UUID uuid(ResultSet r, String column) throws SQLException {
        byte[] raw = r.getBytes(column);
        if (raw == null) return null;
        var buffer = ByteBuffer.wrap(raw);
        return new UUID(buffer.getLong(), buffer.getLong());
    }
}
