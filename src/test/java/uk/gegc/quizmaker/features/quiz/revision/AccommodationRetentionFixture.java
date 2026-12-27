package uk.gegc.quizmaker.features.quiz.revision;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.LongConsumer;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRestoreControl;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRetentionAuthority;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRetentionService.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.infra.repository.JdbcAccommodationRetentionRepository;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.UNAVAILABLE;

/** Synthetic installation. The archive is a different MySQL catalog from the database being restored. */
final class AccommodationRetentionFixture implements AccommodationRetentionAuthority, AccommodationRestoreControl {
    final UUID installation;
    final Clock clock;
    final JdbcTemplate sql;
    UUID operator = UUID.randomUUID();
    int policy = 1;
    boolean authorized = true;
    boolean unavailable;
    boolean complete;
    Window window;
    JdbcTemplate archive;
    LongConsumer observe;
    final Map<UUID, List<Control>> holds = new HashMap<>();

    AccommodationRetentionFixture(UUID installation, Clock clock, JdbcTemplate sql) {
        this.installation = installation;
        this.clock = clock;
        this.sql = sql;
    }

    void reset() {
        holds.clear();
        observe = null;
        authorized = true;
        policy = 1;
        window = null;
        archive = null;
        unavailable = false;
        complete = false;
    }

    Scope scope(UUID assignment) { return new Scope(installation, null, assignment); }

    @Override public void requireScope(Scope scope, Operation operation) {
        if (!authorized || !scope.installationId().equals(installation)) throw new AssignmentPublicationException(UNAVAILABLE);
        if (observe != null) observe.accept(sql.queryForObject("SELECT CONNECTION_ID()", Long.class));
    }

    @Override public Grant lock(Scope scope, Head head, Operation operation) {
        if (!scope.equals(requireAccess(head))) throw new AssignmentPublicationException(UNAVAILABLE);
        return new Grant(operator, policy, clock.instant().plus(90, ChronoUnit.DAYS));
    }

    @Override public Scope requireAccess(Head head) {
        return new Scope(installation, head.scope().organizationId(), head.assignmentId());
    }

    @Override public Map<UUID, Control> controls(Scope scope, UUID publication, Set<UUID> ids) {
        return ids.stream().collect(Collectors.toMap(id -> id, id -> holds.getOrDefault(id, List.of()).stream()
                .findFirst().orElse(new Control(1, Protection.CLEAR))));
    }

    @Override public Optional<Window> lockWindow(Head head) {
        if (unavailable) throw new IllegalStateException("Missing independent coverage");
        return Optional.ofNullable(window).filter(w -> w.scope().assignmentId().equals(head.assignmentId()));
    }

    @Override public Entry entry(Window w, long position) {
        var id = archive.queryForObject("""
                SELECT BIN_TO_UUID(operation_id) FROM accommodation_retirement
                WHERE assignment_id=UUID_TO_BIN(?) ORDER BY removed_at,operation_id LIMIT 1 OFFSET ?
                """, String.class, w.scope().assignmentId().toString(), position - 1);
        var repository = new JdbcAccommodationRetentionRepository(archive);
        var change = repository.receipt(UUID.fromString(id)).orElseThrow();
        var target = change.command().target();
        var rows = repository.chains(w.scope().assignmentId(), target.publicationId(), null, target.grantId(), 1);
        var snapshot = rows.stream().findFirst().map(row -> new Target(target.publicationId(), row.grantId(), row.version(),
                target.headVersion(), target.protectionVersion(), target.close(), row.links(), row.linkDigest()));
        return new Entry(w.evidenceId(), position, change, snapshot);
    }

    @Override public boolean verifyRemaining(Window w) {
        var assignment = w.scope().assignmentId().toString();
        return complete && archive.queryForObject("SELECT COUNT(*) FROM accommodation_retirement WHERE assignment_id=UUID_TO_BIN(?)",
                Long.class, assignment) == w.changes()
                && sameRows(assignment, "accommodation_retirement", "operation_id")
                && sameRows(assignment, "assignment_accommodation_grant_versions", "grant_id,grant_version")
                && sameRows(assignment, "attempt_accommodation_grant", "attempt_id,grant_id");
    }

    // Compare every column in these small synthetic inventories independently of the production digest.
    private boolean sameRows(String assignment, String table, String order) {
        String expected = table.equals("accommodation_retirement") ? table : "retained_" + table;
        return Arrays.deepEquals(rows(archive, expected, assignment, order), rows(sql, table, assignment, order));
    }

    private static Object[] rows(JdbcTemplate source, String table, String assignment, String order) {
        return source.query("SELECT * FROM " + table + " WHERE assignment_id=UUID_TO_BIN(?) ORDER BY " + order,
                (row, index) -> {
                    byte[][] values = new byte[row.getMetaData().getColumnCount()][];
                    for (int i = 0; i < values.length; i++) values[i] = row.getBytes(i + 1);
                    return values;
                }, assignment).toArray();
    }
}
