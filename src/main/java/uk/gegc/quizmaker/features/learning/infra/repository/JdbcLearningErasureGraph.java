package uk.gegc.quizmaker.features.learning.infra.repository;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.learning.application.LearningRetention.Blocker;
import uk.gegc.quizmaker.features.learning.application.LearningRetention.Family;

import static uk.gegc.quizmaker.features.learning.application.LearningRetention.Family.*;
import static uk.gegc.quizmaker.features.learning.domain.model.LearningRetentionException.Reason.UNAVAILABLE;
import static uk.gegc.quizmaker.features.learning.domain.model.LearningRetentionException.require;
import static uk.gegc.quizmaker.features.learning.infra.repository.JdbcLearningRetention.bind;

/** The caller owns the learner's fence. Each step selects a bounded set of primary keys from that learner. */
@Repository
public class JdbcLearningErasureGraph {
    private static final int BATCH = 64;
    private static final String SESSION = "learning_session s JOIN %s t ON t.session_id=s.id";
    private static final String FORM = "learning_session s JOIN learning_form f ON f.session_id=s.id"
            + " JOIN %s t ON t.form_id=f.id";
    private static final String CYCLE = "learning_schedule_cycle c JOIN %s t ON t.cycle_id=c.id";
    private static final String PLAN = "learning_plan p JOIN %s t ON t.plan_id=p.id";
    private static final String SLOT_KEY = "learner_id,quiz_id,quiz_revision_id,question_revision_id";
    private static final Table UNLINK_CYCLES = new Table(SCHEDULES, "learning_schedule_slot", SLOT_KEY,
            "learning_schedule_slot t", "t", " AND t.active_cycle_id IS NOT NULL");

    // Children first. The shared publication preparation rows and operational command budget have separate owners.
    private static final List<Table> PHASES = List.of(
            owned(SCHEDULES, "learning_enrollment_item", "learner_id,command_id,position"),
            owned(SCHEDULES, "learning_enrollment", "learner_id,command_id"),
            child(SESSIONS, "learning_history_mistake", "form_id,position", FORM, "s"),
            child(SESSIONS, "learning_history_result", "form_id,result_id", FORM, "s"),
            owned(SESSIONS, "learning_session_response", "learner_id,command_id"),
            child(SESSIONS, "learning_session_start", "session_id", SESSION, "s"),
            child(SESSIONS, "learning_cycle_session", "cycle_id,session_id", SESSION, "s"),
            child(SCHEDULES, "learning_custom_change", "cycle_id,version", CYCLE, "c"),
            child(SCHEDULES, "learning_custom_stage", "cycle_id,stage", CYCLE, "c"),
            owned(SCHEDULES, "learning_custom_state", "cycle_id"),
            owned(SCHEDULES, "learning_review_event", "cycle_id,sequence"),
            child(SCHEDULES, "learning_fsrs_state", "cycle_id", CYCLE, "c"),
            owned(SCHEDULES, "learning_schedule_receipt", "learner_id,command_id"),
            UNLINK_CYCLES,
            owned(SCHEDULES, "learning_schedule_cycle", "id"),
            owned(SCHEDULES, "learning_schedule_slot", SLOT_KEY),
            child(SESSIONS, "learning_form_option", "form_id,item_position,position", FORM, "s"),
            child(SESSIONS, "learning_form_item", "form_id,position", FORM, "s"),
            child(SESSIONS, "learning_form", "id", SESSION, "s"),
            owned(SESSIONS, "learning_session_create_receipt", "learner_id,command_id"),
            owned(SESSIONS, "learning_session", "id"),
            owned(PLANS, "learning_plan_command", "learner_id,command_id"),
            owned(PLANS, "learning_plan_question_override", SLOT_KEY),
            owned(PLANS, "learning_plan_quiz_default", "learner_id,quiz_id"),
            child(PLANS, "learning_plan_version", "plan_id,version", PLAN, "p"),
            owned(PLANS, "learning_plan", "id"),
            owned(SETS, "learning_set_command", "learner_id,command_id"),
            owned(SETS, "learning_set_member", "learner_id,set_id,member_key"),
            owned(SETS, "learning_set", "id"),
            owned(SETS, "learning_set_graph", "learner_id"));

    private final JdbcTemplate jdbc;

    public JdbcLearningErasureGraph(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<Family, Long> counts(UUID learner) {
        var counts = new EnumMap<Family, Long>(Family.class);
        for (var phase : PHASES) {
            if (phase == UNLINK_CYCLES) continue;
            long count = jdbc.query("SELECT STRAIGHT_JOIN COUNT(*)" + phase.from(), bind(learner.toString()),
                    (row, index) -> row.getLong(1)).get(0);
            counts.merge(phase.family(), count, Math::addExact);
        }
        return counts;
    }

    public Blocker blocker(UUID learner, boolean restored) {
        String owner = learner.toString();
        if (exists("""
                SELECT 1 FROM learning_schedule_cycle WHERE learner_id=UUID_TO_BIN(?)
                    AND strategy_id NOT IN ('fsrs/v1','custom/v1')
                """, owner) || inconsistentOwners(owner)) {
            return Blocker.UNCLASSIFIED;
        }
        if (!restored && (exists("""
                SELECT 1 FROM learning_session s
                LEFT JOIN learning_session_start st ON st.session_id=s.id
                LEFT JOIN learning_form f ON f.id=st.form_id AND f.session_id=s.id
                WHERE s.learner_id=UUID_TO_BIN(?)
                  AND (f.id IS NULL OR (st.superseded=FALSE AND st.reviewed_items<f.item_count))
                """, owner) || exists("""
                SELECT 1 FROM learning_session s JOIN learning_cycle_session cs ON cs.session_id=s.id
                WHERE s.learner_id=UUID_TO_BIN(?) AND cs.released=FALSE
                """, owner))) {
            return Blocker.ACTIVE_SESSION;
        }
        return null;
    }

    private boolean inconsistentOwners(String learner) {
        return mismatch("learning_cycle_session t JOIN learning_session s ON s.id=t.session_id"
                + " JOIN learning_schedule_cycle c ON c.id=t.cycle_id", "s", "c", learner)
                || mismatch("learning_session_response t JOIN learning_session s ON s.id=t.session_id", "t", "s", learner)
                || mismatch("learning_review_event t JOIN learning_schedule_cycle c ON c.id=t.cycle_id", "t", "c", learner)
                || mismatch("learning_custom_state t JOIN learning_schedule_cycle c ON c.id=t.cycle_id", "t", "c", learner)
                || mismatch("learning_custom_change t JOIN learning_schedule_cycle c ON c.id=t.cycle_id", "t", "c", learner)
                || mismatch("learning_enrollment_item t JOIN learning_schedule_cycle c ON c.id=t.cycle_id", "t", "c", learner);
    }

    private boolean mismatch(String from, String left, String right, String learner) {
        // Check either direction so that erasing a parent does not pull in another learner's row.
        return exists("SELECT 1 FROM " + from + " WHERE " + left + ".learner_id=UUID_TO_BIN(?)"
                + " AND " + left + ".learner_id<>" + right + ".learner_id", learner)
                || exists("SELECT 1 FROM " + from + " WHERE " + right + ".learner_id=UUID_TO_BIN(?)"
                + " AND " + left + ".learner_id<>" + right + ".learner_id", learner);
    }

    private boolean exists(String query, String learner) {
        return !jdbc.query(query + " LIMIT 1", bind(learner), (row, index) -> true).isEmpty();
    }

    public Batch eraseBatch(UUID learner, int start) {
        require(start >= 0 && start <= PHASES.size(), UNAVAILABLE);
        for (int index = start; index < PHASES.size(); index++) {
            var phase = PHASES.get(index);
            var keys = phase.keys().split(",");
            String columns = Arrays.stream(keys).map(key -> "t." + key).collect(Collectors.joining(","));
            // Drive joins from the indexed learner root. No sort or growing OFFSET is needed:
            // success removes those exact keys and a lost acknowledgement replays the receipt.
            var rows = jdbc.query("SELECT STRAIGHT_JOIN " + columns + phase.from() + " LIMIT " + BATCH,
                    bind(learner.toString()), (row, number) -> {
                        var key = new Object[keys.length];
                        for (int n = 0; n < keys.length; n++) key[n] = row.getObject(n + 1);
                        return key;
                    });
            if (rows.isEmpty()) continue;
            boolean unlink = phase == UNLINK_CYCLES;
            String mutate = unlink ? "UPDATE " + phase.name() + " SET active_cycle_id=NULL,cycle_version=0"
                    : "DELETE FROM " + phase.name();
            String tuple = "(" + String.join(",", Collections.nCopies(keys.length, "?")) + ")";
            String match = keys.length == 1 ? keys[0] : "(" + phase.keys() + ")";
            String params = keys.length == 1 ? "?" : tuple;
            int changed = jdbc.update(mutate + " WHERE " + match + " IN ("
                            + String.join(",", Collections.nCopies(rows.size(), params)) + ")",
                    bind(rows.stream().flatMap(Arrays::stream).toArray()));
            require(changed == rows.size(), UNAVAILABLE);
            int next = rows.size() == BATCH ? index : index + 1;
            return new Batch(next, unlink ? 0 : changed, next == PHASES.size());
        }
        return new Batch(PHASES.size(), 0, true);
    }

    public record Batch(int phase, int removed, boolean complete) { }

    private static Table owned(Family family, String name, String keys) {
        return new Table(family, name, keys, name + " t", "t", "");
    }

    private static Table child(Family family, String name, String keys, String join, String owner) {
        return new Table(family, name, keys, join.formatted(name), owner, "");
    }

    private record Table(Family family, String name, String keys, String source, String owner, String filter) {
        String from() {
            return " FROM " + source + " WHERE " + owner + ".learner_id=UUID_TO_BIN(?)" + filter;
        }
    }
}
