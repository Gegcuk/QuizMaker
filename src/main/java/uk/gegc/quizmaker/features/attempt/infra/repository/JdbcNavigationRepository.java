package uk.gegc.quizmaker.features.attempt.infra.repository;

import org.springframework.dao.DataAccessException;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import java.sql.*;
import java.util.*;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;
import uk.gegc.quizmaker.features.attempt.domain.model.navigation.FlatNavigation.Cursor;
import uk.gegc.quizmaker.features.attempt.domain.repository.NavigationRepository;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcNavigationRepository implements NavigationRepository {
    private final NamedParameterJdbcTemplate jdbc;
    public JdbcNavigationRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }
    @Override public void initialize(UUID attemptId, Cursor c) {
        jdbc.update("""
                INSERT INTO attempt_navigation (attempt_id,form_id,current_item_id,row_version)
                VALUES (UUID_TO_BIN(:attempt),UUID_TO_BIN(:form),UUID_TO_BIN(:item),:version)
                """, new MapSqlParameterSource("attempt", attemptId.toString()).addValue("form", c.formId().toString())
                .addValue("item", c.currentFormItemId().toString()).addValue("version", c.version()));
    }
    @Override public Optional<Cursor> read(UUID attemptId) {
        try {
            return jdbc.query("""
                    SELECT BIN_TO_UUID(form_id) form_id,BIN_TO_UUID(current_item_id) item_id,row_version
                    FROM attempt_navigation WHERE attempt_id=UUID_TO_BIN(:attempt) FOR SHARE
                    """, Map.of("attempt", attemptId.toString()), (r, n) -> cursor(r)).stream().findFirst();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
    @Override public boolean move(UUID attemptId, long expectedVersion, UUID target) {
        return jdbc.update("""
                UPDATE attempt_navigation SET current_item_id=UUID_TO_BIN(:target),row_version=row_version+1
                WHERE attempt_id=UUID_TO_BIN(:attempt) AND row_version=:version
                """, Map.of("attempt", attemptId.toString(), "target", target.toString(), "version", expectedVersion)) == 1;
    }
    @Override public boolean wasDelivered(UUID attemptId, UUID formId, UUID itemId) {
        try {
            return !jdbc.query("""
                    SELECT 1 FROM attempt_trace_event
                    WHERE attempt_id=UUID_TO_BIN(:attempt) AND form_id=UUID_TO_BIN(:form)
                      AND item_id=UUID_TO_BIN(:item) AND event_type='QUESTION_DELIVERED'
                    LIMIT 1
                    """, Map.of("attempt", attemptId.toString(), "form", formId.toString(), "item", itemId.toString()),
                    (row, index) -> true).isEmpty();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
    @Override public Set<UUID> acceptedInSection(UUID attemptId, UUID formId, UUID revisionId, UUID sectionId) {
        try {
            return Set.copyOf(jdbc.query("""
                    SELECT BIN_TO_UUID(r.form_item_id) FROM attempt_form_section_item m
                    JOIN attempt_form_item i ON i.form_id=m.form_id AND i.source_item_id=m.source_item_id
                    JOIN attempt_accepted_response r ON r.attempt_id=UUID_TO_BIN(:attempt)
                      AND r.form_id=i.form_id AND r.form_item_id=i.id
                    WHERE m.form_id=UUID_TO_BIN(:form) AND m.revision_id=UUID_TO_BIN(:revision)
                      AND m.section_id=UUID_TO_BIN(:section)
                    """, Map.of("attempt", attemptId.toString(), "form", formId.toString(),
                    "revision", revisionId.toString(), "section", sectionId.toString()),
                    (row, index) -> UUID.fromString(row.getString(1))));
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
    @Override public void record(Result r) {
        var c = r.cursor();
        jdbc.update("""
                INSERT INTO attempt_navigation_result (command_id,attempt_id,target_item_id,form_id,current_item_id,row_version)
                VALUES (UUID_TO_BIN(:command),UUID_TO_BIN(:attempt),UUID_TO_BIN(:target),UUID_TO_BIN(:form),UUID_TO_BIN(:item),:version)
                """, new MapSqlParameterSource("command", r.commandId().toString()).addValue("attempt", r.attemptId().toString())
                .addValue("target", r.targetFormItemId().toString()).addValue("form", c == null ? null : c.formId().toString())
                .addValue("item", c == null ? null : c.currentFormItemId().toString()).addValue("version", c == null ? null : c.version()));
    }
    @Override public Optional<Result> result(UUID commandId) {
        return jdbc.query("""
                SELECT BIN_TO_UUID(command_id) command_id,BIN_TO_UUID(attempt_id) attempt_id,
                       BIN_TO_UUID(target_item_id) target_id,BIN_TO_UUID(form_id) form_id,
                       BIN_TO_UUID(current_item_id) item_id,row_version
                FROM attempt_navigation_result WHERE command_id=UUID_TO_BIN(:command) FOR SHARE
                """, Map.of("command", commandId.toString()), (r, n) -> new Result(UUID.fromString(r.getString("command_id")),
                UUID.fromString(r.getString("attempt_id")), UUID.fromString(r.getString("target_id")),
                r.getString("form_id") == null ? null : cursor(r))).stream().findFirst();
    }
    private static Cursor cursor(ResultSet r) throws SQLException {
        return new Cursor(UUID.fromString(r.getString("form_id")), UUID.fromString(r.getString("item_id")), r.getLong("row_version"));
    }
}
