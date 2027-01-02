package uk.gegc.quizmaker.features.attempt.start;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Committed pre-release or issued exam rows. The source is a real exam,
 * built once per variant in this suite's disposable catalog. Copy parents before children with
 * FK checks and triggers active. In particular, the revision triggers rebuild scenario evidence.
 */
final class ExamRows {
    private static final List<String> TABLES = List.of(
            "roles", "role_permissions", "users", "user_roles", "categories", "quizzes", "questions",
            "question_source_authorities", "quiz_questions", "quiz_revisions", "question_revisions",
            "question_option_revisions", "quiz_revision_items", "quiz_publications", "quiz_publication_heads",
            "quiz_publication_receipts", "question_revision_contract_bindings", "result_release_configurations",
            "result_release_configuration_heads", "result_release_configuration_receipts",
            "assignments", "assignment_drafts", "assignment_versions", "assignment_publication_heads",
            "assignment_publication_receipts", "assignment_start_test_access", "formal_manual_release_test_grant",
            "attempt_policy_snapshot", "attempt_form", "attempt_form_selection", "attempt_form_item",
            "attempt_form_option_order", "attempt_form_item_option_order", "attempt_form_option",
            "attempt_lifecycle_state", "attempt_participant_subject", "attempt_timing", "attempt_navigation",
            "attempt_command_receipt", "attempt_navigation_result", "attempt_trace_stream", "attempt_trace_identity",
            "attempt_trace_event", "attempt_allowance_scope", "attempt_start_binding", "attempt_assignment_start_binding",
            "attempt_formal_assignment_allowance_guard", "attempt_accepted_response", "attempt_submission",
            "attempt_finalization_intent", "attempt_automatic_result", "attempt_automatic_grade", "attempt_result_created",
            "attempt_result_release", "attempt_result_notification_event", "attempt_scheduled_release",
            "attempt_manual_release_receipt", "execution_audit_fact", "execution_audit_delivery",
            "result_selection_scope", "result_selection_entry", "result_selection_version", "result_selection_risk",
            "formal_exam_early_scores", "formal_exam_opportunities", "formal_exam_risk_offers",
            "formal_exam_certificate_work", "formal_exam_certificates");

    private record Copy(String table, String insert, int rows) {}
    private final List<Copy> copies = new ArrayList<>();

    static Map<String, String> insertableColumns(JdbcTemplate sql) {
        // Generated columns must be computed by the destination table.
        var columns = new HashMap<String, StringJoiner>();
        sql.query("""
                SELECT table_name, column_name FROM information_schema.columns
                WHERE table_schema=DATABASE() AND generation_expression=''
                ORDER BY table_name, ordinal_position
                """, (RowCallbackHandler) row -> columns.computeIfAbsent(row.getString(1), key -> new StringJoiner(","))
                .add("`" + row.getString(2).replace("`", "``") + "`"));
        var fields = new HashMap<String, String>();
        for (var table : TABLES) {
            assertThat(columns.get(table)).as("insertable columns in %s", table).isNotNull();
            fields.put(table, columns.get(table).toString());
        }
        return Map.copyOf(fields);
    }

    private static String filter(String table) {
        return switch (table) {
            case "roles" -> " WHERE role_name LIKE 'start-%'";
            case "role_permissions" -> " WHERE role_id IN (SELECT role_id FROM roles WHERE role_name LIKE 'start-%')";
            default -> "";
        };
    }

    ExamRows(JdbcTemplate sql, int slot, Map<String, String> columns) {
        var counts = new StringJoiner(", ", "SELECT ", "");
        for (var table : TABLES) {
            counts.add("(SELECT COUNT(*) FROM " + table + filter(table) + ") AS `" + table + "`");
        }
        var sizes = sql.queryForMap(counts.toString());
        for (var table : TABLES) {
            int rows = ((Number) sizes.get(table)).intValue();
            if (rows == 0) continue;
            var name = "seed_" + slot + "_" + table;
            var fields = columns.get(table);
            sql.execute("CREATE TABLE " + name + " AS SELECT " + fields + " FROM " + table + filter(table));
            String order = table.equals("question_option_revisions") ? " ORDER BY question_revision_id, authored_position" : "";
            copies.add(new Copy(table, "INSERT INTO " + table + " (" + fields + ") SELECT " + fields
                    + " FROM " + name + order, rows));
        }
    }

    void restore(JdbcTemplate sql, TransactionTemplate tx) {
        tx.executeWithoutResult(status -> {
            for (Copy copy : copies) {
                assertThat(sql.update(copy.insert())).as("restored rows in %s", copy.table()).isEqualTo(copy.rows());
            }
        });
    }
}
