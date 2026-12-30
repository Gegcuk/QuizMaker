package uk.gegc.quizmaker.features.attempt.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedFormException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout.CaseBlock;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout.Membership;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout.Section;
import uk.gegc.quizmaker.features.attempt.domain.repository.StructuredFormRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import java.nio.ByteBuffer;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.stream.IntStream;

import static uk.gegc.quizmaker.features.attempt.domain.model.form.FixedFormException.Reason.*;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcStructuredFormRepository implements StructuredFormRepository {
    private static final int SQL_BATCH = 500;
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcStructuredFormRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean createOrReplay(UUID ownerId, StructuredFormLayout layout) {
        try {
            var existing = load(ownerId, layout.formId());
            if (existing.isPresent()) {
                if (!existing.get().equals(layout)) throw new FixedFormException(FORM_CONFLICT);
                return true;
            }
            // The canonical form writer already holds the root lock. The structure root
            // records the outcome under the same form identity, including an empty selection.
            var params = form(layout.formId()).addValue("owner", bytes(ownerId))
                    .addValue("revision", bytes(layout.revisionId())).addValue("policy", bytes(layout.policyId()))
                    .addValue("version", StructuredFormLayout.VERSION).addValue("sections", layout.sections().size())
                    .addValue("cases", layout.cases().size()).addValue("items", layout.members().size());
            int inserted = jdbc.update("""
                    INSERT INTO attempt_form_structure
                        (form_id, revision_id, policy_id, structure_version, section_count, case_count)
                    SELECT f.id,r.id,:policy,:version,:sections,:cases FROM attempt_form f
                    JOIN quiz_revisions r ON r.id=f.quiz_revision_id
                    WHERE f.id=:form AND r.id=:revision AND r.owner_id=:owner AND r.schema_version IN (2,3)
                        AND f.item_count=:items
                    """, params);
            if (inserted != 1) throw new FixedFormException(FORM_UNAVAILABLE);

            insertBatches(layout.sections(), """
                    INSERT INTO attempt_form_section (form_id,revision_id,section_id,ordinal_slot)
                    VALUES (:form,:revision,:section,:slot)
                    """, (section, slot) -> row(layout, section.sourceId(), slot));
            insertBatches(layout.cases(), """
                    INSERT INTO attempt_form_case (form_id,revision_id,section_id,case_id,ordinal_slot)
                    VALUES (:form,:revision,:section,:case,:slot)
                    """, (block, slot) -> row(layout, block.sectionId(), slot).addValue("case", bytes(block.sourceId())));
            insertBatches(layout.members(), """
                    INSERT INTO attempt_form_section_item
                        (form_id,revision_id,source_item_id,section_id,ordinal_slot,case_id,case_slot)
                    VALUES (:form,:revision,:item,:section,:slot,:case,:caseSlot)
                    """, (member, slot) -> row(layout, member.sectionId(), slot)
                    .addValue("item", bytes(member.sourceItemId())).addValue("case", bytes(member.caseId()))
                    .addValue("caseSlot", member.casePosition()));
            return false;
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override
    public Optional<StructuredFormLayout> find(UUID ownerId, UUID formId) {
        try {
            return load(ownerId, formId);
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override
    public ReplayMode replayMode(UUID ownerId, UUID attemptId, UUID formId) {
        try {
            return jdbc.query("""
                    SELECT CASE WHEN %s THEN 'STRATIFIED' ELSE 'SECTIONED' END
                    FROM attempt_form_structure s
                    JOIN quiz_revisions r ON r.id=s.revision_id
                    JOIN attempt_trace_stream t ON t.attempt_id=:attempt AND t.form_id=s.form_id
                    JOIN attempt_policy_snapshot p ON p.id=t.policy_snapshot_id AND p.quiz_revision_id=r.id
                    WHERE s.form_id=:form AND r.owner_id=:owner
                    """.formatted(JdbcStratifiedSelection.STRATIFIED_POLICY),
                    form(formId).addValue("owner", bytes(ownerId)).addValue("attempt", bytes(attemptId)),
                    (row, index) -> ReplayMode.valueOf(row.getString(1))).stream().findFirst().orElse(ReplayMode.FLAT);
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private Optional<StructuredFormLayout> load(UUID ownerId, UUID formId) {
        var params = form(formId).addValue("owner", bytes(ownerId));
        var roots = jdbc.query("""
                SELECT s.revision_id,s.policy_id,s.structure_version,s.section_count,s.case_count,f.item_count
                FROM attempt_form_structure s
                JOIN attempt_form f ON f.id=s.form_id
                JOIN quiz_revisions r ON r.id=s.revision_id
                WHERE s.form_id=:form AND r.owner_id=:owner
                """, params, (rs, index) -> new Root(uuid(rs, "revision_id"), uuid(rs, "policy_id"),
                rs.getInt("structure_version"), rs.getInt("section_count"), rs.getInt("case_count"),
                rs.getInt("item_count")));
        if (roots.isEmpty()) return Optional.empty();
        var root = roots.get(0);
        if (root.version() != StructuredFormLayout.VERSION) throw new FixedFormException(UNSUPPORTED_VERSION);

        var sections = jdbc.query("""
                SELECT section_id FROM attempt_form_section WHERE form_id=:form ORDER BY ordinal_slot
                """, params, (rs, index) -> new Section(uuid(rs, "section_id")));
        var cases = jdbc.query("""
                SELECT case_id,section_id FROM attempt_form_case WHERE form_id=:form ORDER BY ordinal_slot
                """, params, (rs, index) -> new CaseBlock(uuid(rs, "case_id"), uuid(rs, "section_id")));
        var members = jdbc.query("""
                SELECT i.id,m.source_item_id,m.section_id,m.case_id,m.case_slot
                FROM attempt_form_section_item m JOIN attempt_form_item i
                    ON i.form_id=m.form_id AND i.source_item_id=m.source_item_id
                WHERE m.form_id=:form ORDER BY m.ordinal_slot
                """, params, (rs, index) -> new Membership(uuid(rs, "id"), uuid(rs, "source_item_id"),
                uuid(rs, "section_id"), uuid(rs, "case_id"), rs.getObject("case_slot", Integer.class)));
        if (sections.size() != root.sections() || cases.size() != root.cases() || members.size() != root.items()) {
            throw new FixedFormException(INVALID_STORED_FORM);
        }
        return Optional.of(new StructuredFormLayout(formId, root.revisionId(), root.policyId(), sections, cases, members));
    }

    private <T> void insertBatches(List<T> values, String sql, BiFunction<T, Integer, SqlParameterSource> parameters) {
        for (int start = 0; start < values.size(); start += SQL_BATCH) {
            var batch = IntStream.range(start, Math.min(start + SQL_BATCH, values.size()))
                    .mapToObj(slot -> parameters.apply(values.get(slot), slot)).toArray(SqlParameterSource[]::new);
            jdbc.batchUpdate(sql, batch);
        }
    }

    private static MapSqlParameterSource row(StructuredFormLayout layout, UUID sectionId, int slot) {
        return form(layout.formId()).addValue("revision", bytes(layout.revisionId()))
                .addValue("section", bytes(sectionId)).addValue("slot", slot);
    }

    private static MapSqlParameterSource form(UUID formId) {
        return new MapSqlParameterSource("form", bytes(formId));
    }

    private static byte[] bytes(UUID id) {
        return id == null ? null : ByteBuffer.allocate(16)
                .putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }

    private static UUID uuid(ResultSet rs, String column) throws SQLException {
        byte[] value = rs.getBytes(column);
        if (value == null) return null;
        var bytes = ByteBuffer.wrap(value);
        return new UUID(bytes.getLong(), bytes.getLong());
    }

    private record Root(UUID revisionId, UUID policyId, int version, int sections, int cases, int items) {}
}
