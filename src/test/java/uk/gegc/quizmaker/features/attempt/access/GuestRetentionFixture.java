package uk.gegc.quizmaker.features.attempt.access;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import uk.gegc.quizmaker.features.attempt.application.GuestRestoreControl;
import uk.gegc.quizmaker.features.attempt.application.GuestRetentionAuthority;
import uk.gegc.quizmaker.features.attempt.application.GuestRetentionService.*;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Resource;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcGuestRetentionRepository;

/** Synthetic installation. The journal catalog survives replacement of the working snapshot. */
final class GuestRetentionFixture implements GuestRetentionAuthority, GuestRestoreControl {
    private static final Map<String, String> TABLES = Map.of(
            "guest_security_event", "id", "guest_entry_capabilities", "id", "guest_access_capabilities", "id",
            "attempt_participant_subject", "attempt_id", "guest_retention_receipt", "command_id",
            "guest_retired_key", "deny_key", "attempt_submission", "id", "attempt_automatic_result", "id");
    private final JdbcTemplate sql;
    private final Clock clock;
    private final UUID installation;
    final Map<UUID, Control> controls = new HashMap<>();
    int policy = 1;
    boolean authorized = true;
    UUID actor = UUID.randomUUID();
    Window window;
    JdbcTemplate archive;
    boolean missing;
    boolean incomplete;
    boolean withholdTransitions;
    private int eventsBeforeRemovals;
    int controlCalls;
    long before;
    long selects;

    private long selectCount() {
        return sql.queryForObject("SHOW SESSION STATUS LIKE 'Com_select'", (rs, i) -> rs.getLong(2));
    }

    GuestRetentionFixture(JdbcTemplate sql, Clock clock, UUID installation) {
        this.sql = sql;
        this.clock = clock;
        this.installation = installation;
    }

    Scope scope(Resource resource) { return new Scope(installation, null, resource); }

    @Override public Grant authorize(Scope scope, Operation operation) {
        if (!authorized || !scope.equals(scope(scope.resource()))) return null;
        if (operation == Operation.PREVIEW) before = selectCount();
        return new Grant(actor, policy, clock.instant().plus(Duration.ofDays(90)));
    }

    @Override public Map<UUID, Control> controls(Scope scope, List<Source> sources) {
        controlCalls++;
        selects = selectCount() - before;
        return sources.stream().collect(Collectors.toMap(Source::id,
                s -> controls.getOrDefault(s.id(), new Control(1, Protection.CLEAR))));
    }

    @Override public State lock(Resource resource, boolean exclusive) {
        sql.queryForObject("SELECT 1 FROM test_guest_scope WHERE publication_id=UUID_TO_BIN(?)"
                        + (exclusive ? " FOR UPDATE" : " FOR SHARE"), Integer.class, resource.publication().toString());
        if (missing) throw new IllegalStateException("Missing independent archive");
        return new State(scope(resource), Optional.ofNullable(window).filter(w -> w.scope().resource().equals(resource)));
    }

    @Override public Step step(Window w, long position) {
        var r = w.scope().resource();
        var removals = archive.query("SELECT BIN_TO_UUID(command_id) FROM guest_retention_receipt "
                        + "WHERE publication_id=UUID_TO_BIN(?) ORDER BY removed_at,command_id",
                (row, index) -> UUID.fromString(row.getString(1)), r.publication().toString());
        long removalIndex = position - 1 - eventsBeforeRemovals;
        if (removalIndex >= 0 && removalIndex < removals.size()) {
            var repository = new JdbcGuestRetentionRepository(archive);
            var change = repository.receipt(removals.get((int) removalIndex)).orElseThrow();
            var source = change.command().target().source();
            // Original rows in the archive are the exact pre-change snapshot.
            var before = repository.lock(r, source.kind(), source.id(), clock.instant()).map(row -> row.source());
            return new Removal(w.evidenceId(), position, w.scope(), change, before);
        }
        return archive.queryForObject("""
                SELECT BIN_TO_UUID(id),BIN_TO_UUID(source_id),kind,recorded_at
                FROM new_security_events WHERE publication_id=UUID_TO_BIN(?)
                ORDER BY recorded_at,id LIMIT 1 OFFSET ?
                """, (rs, i) -> new Security(w.evidenceId(), position, w.scope(), UUID.fromString(rs.getString(1)),
                UUID.fromString(rs.getString(2)), Event.valueOf(rs.getString(3)),
                rs.getObject(4, LocalDateTime.class).toInstant(ZoneOffset.UTC)),
                r.publication().toString(), position - 1 - (position <= eventsBeforeRemovals ? 0 : removals.size()));
    }

    @Override public Map<Event, Instant> transitions(Window w, Removal removal) {
        if (withholdTransitions) return Map.of();
        var resource = w.scope().resource();
        var source = removal.change().command().target().source();
        return archive.query("""
                SELECT e.kind,e.recorded_at FROM new_security_events e
                WHERE e.family=? AND e.resource_id=UUID_TO_BIN(?) AND e.publication_id=UUID_TO_BIN(?)
                    AND e.source_id=UUID_TO_BIN(?) AND e.schema_version=?
                    AND e.kind IN ('CLOSED','CONSUMED','ROTATED','FIRST_USE','WITHDRAWN')
                """, (rs, i) -> Map.entry(Event.valueOf(rs.getString(1)),
                rs.getObject(2, LocalDateTime.class).toInstant(ZoneOffset.UTC)), resource.family().name(),
                resource.id().toString(), resource.publication().toString(), source.id().toString(), source.version())
                .stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    @Override public boolean verifyRemaining(Window w) {
        return !incomplete && TABLES.entrySet().stream().allMatch(e ->
                Arrays.deepEquals(rows(sql, e.getKey(), e.getValue()), rows(archive, "retained_" + e.getKey(), e.getValue())));
    }

    private static Object[] rows(JdbcTemplate db, String table, String key) {
        return db.query("SELECT * FROM " + table + " ORDER BY " + key, (row, index) -> {
            byte[][] values = new byte[row.getMetaData().getColumnCount()][];
            for (int i = 0; i < values.length; i++) values[i] = row.getBytes(i + 1);
            return values;
        }).toArray();
    }

    static final class Snapshot implements AutoCloseable {
        private final String catalog = "guest_archive_" + UUID.randomUUID().toString().replace("-", "");
        private final JdbcTemplate sql;
        private final JdbcTemplate archive;
        private final SingleConnectionDataSource source;

        Snapshot(JdbcTemplate sql) {
            this.sql = sql;
            sql.execute("CREATE DATABASE " + catalog);
            try {
                var connection = Objects.requireNonNull(sql.getDataSource()).getConnection();
                source = new SingleConnectionDataSource(connection, true);
                connection.setCatalog(catalog);
                archive = new JdbcTemplate(source);
                if (!catalog.equals(archive.queryForObject("SELECT DATABASE()", String.class))) {
                    throw new IllegalStateException("Independent catalog required");
                }
            } catch (java.sql.SQLException failure) {
                throw new IllegalStateException(failure);
            }
            for (String table : TABLES.keySet()) sql.execute("CREATE TABLE " + catalog + "." + table + " AS SELECT * FROM " + table);
        }

        GuestRetentionFixture restore(Scope scope, Clock clock) {
            return restore(scope, clock, 0);
        }

        // Each restore pins an ordering of the independent changes since the snapshot.
        GuestRetentionFixture restore(Scope scope, Clock clock, int eventsBeforeRemovals) {
            for (String table : TABLES.keySet()) {
                sql.execute("CREATE TABLE " + catalog + ".retained_" + table + " AS SELECT * FROM " + table);
            }
            // Respect the result-to-submission FK in this isolated schema.
            sql.update("DELETE FROM attempt_automatic_result");
            sql.update("DELETE FROM attempt_submission");
            sql.update("INSERT INTO attempt_submission SELECT * FROM " + catalog + ".attempt_submission");
            sql.update("INSERT INTO attempt_automatic_result SELECT * FROM " + catalog + ".attempt_automatic_result");
            for (String table : TABLES.keySet()) {
                if (table.equals("attempt_submission") || table.equals("attempt_automatic_result")) continue;
                if (table.equals("attempt_participant_subject")) {
                    sql.update("""
                            UPDATE attempt_participant_subject s JOIN %s.attempt_participant_subject b USING (attempt_id)
                            SET s.subject_type=b.subject_type,s.guest_subject_id=b.guest_subject_id,
                                s.guest_entry_id=b.guest_entry_id,s.guest_resource_family=b.guest_resource_family,
                                s.guest_resource_id=b.guest_resource_id,s.guest_publication_id=b.guest_publication_id,
                                s.guest_admission_expires_at=b.guest_admission_expires_at
                            WHERE b.subject_type='CAPABILITY_GUEST'
                            """.formatted(catalog));
                    continue;
                }
                sql.update("DELETE FROM " + table);
                sql.update("INSERT INTO " + table + " SELECT * FROM " + catalog + "." + table);
            }
            archive.execute("RENAME TABLE guest_retention_receipt TO before_receipts");
            archive.execute("CREATE TABLE guest_retention_receipt AS SELECT * FROM retained_guest_retention_receipt");
            archive.execute("""
                    CREATE TABLE new_security_events AS SELECT e.* FROM retained_guest_security_event e
                    WHERE NOT EXISTS (SELECT 1 FROM guest_security_event b WHERE b.id=e.id)
                    """);
            var steps = archive.queryForObject("""
                    SELECT (SELECT COUNT(*) FROM guest_retention_receipt WHERE publication_id=UUID_TO_BIN(?))
                         + (SELECT COUNT(*) FROM new_security_events WHERE publication_id=UUID_TO_BIN(?))
                    """, Long.class, scope.resource().publication().toString(), scope.resource().publication().toString());
            var fresh = new GuestRetentionFixture(sql, clock, scope.installationId());
            fresh.archive = archive;
            fresh.eventsBeforeRemovals = eventsBeforeRemovals;
            fresh.window = new Window(scope, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), steps);
            return fresh;
        }

        @Override public void close() {
            source.destroy();
            sql.execute("DROP DATABASE " + catalog);
        }
    }
}
