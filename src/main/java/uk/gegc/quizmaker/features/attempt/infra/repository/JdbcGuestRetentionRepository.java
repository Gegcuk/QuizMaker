package uk.gegc.quizmaker.features.attempt.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.attempt.application.GuestRestoreControl.Security;
import uk.gegc.quizmaker.features.attempt.application.GuestRetentionService.*;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Family;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Resource;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.GuestAttemptSubject;
import uk.gegc.quizmaker.features.attempt.domain.repository.GuestRetentionRepository;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException.Reason.UNAVAILABLE;
import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException.require;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcGuestRetentionRepository implements GuestRetentionRepository {
    private static final String RESOURCE = "family=? AND resource_id=UUID_TO_BIN(?) AND publication_id=UUID_TO_BIN(?)";
    private static final String BINDING = """
            subject_type='CAPABILITY_GUEST' AND guest_resource_family=?
            AND guest_resource_id=UUID_TO_BIN(?) AND guest_publication_id=UUID_TO_BIN(?)
            """;
    private final JdbcTemplate sql;

    public JdbcGuestRetentionRepository(JdbcTemplate sql) { this.sql = sql; }

    @Override public boolean current(GuestAttemptSubject guest) {
        var r = guest.resource();
        return !sql.query("""
                SELECT 1 FROM attempt_participant_subject WHERE attempt_id=UUID_TO_BIN(?) AND schema_version=?
                    AND guest_subject_id=UUID_TO_BIN(?) AND guest_entry_id=UUID_TO_BIN(?)
                    AND guest_admission_expires_at=? AND
                """ + BINDING + " FOR SHARE", (row, i) -> true, bind(guest.attemptId()), guest.schemaVersion(),
                bind(guest.guest().id()), bind(guest.entryId()), time(guest.admissionExpiresAt()),
                r.family().name(), bind(r.id()), bind(r.publication())).isEmpty();
    }

    @Override public List<Row> page(Resource resource, Kind kind, UUID after, int limit, Instant now) {
        return rows(resource, kind, after, limit, now, false);
    }

    @Override public Optional<Row> lock(Resource resource, Kind kind, UUID id, Instant now) {
        return rows(resource, kind, id, 1, now, true).stream().findFirst();
    }

    private static String table(Kind kind) {
        return switch (kind) {
            case ENTRY -> "guest_entry_capabilities";
            case ACCESS -> "guest_access_capabilities";
            case BINDING -> "attempt_participant_subject";
            case SECURITY -> "guest_security_event";
        };
    }

    private List<Row> rows(Resource resource, Kind kind, UUID key, int limit, Instant now, boolean lock) {
        // All SQL fragments come from this closed list. Bind a preview to the entire original
        // association, including changes which do not move its expiry or primary key.
        String columns = columns(kind);
        boolean binding = kind == Kind.BINDING;
        String id = binding ? "attempt_id" : "id";
        String filter = key == null ? "" : " AND " + id + (lock ? "=" : ">") + "UUID_TO_BIN(?)";
        String query = "SELECT BIN_TO_UUID(" + id + "), schema_version, " + columns + " FROM " + table(kind)
                + " WHERE " + (binding ? BINDING : RESOURCE) + filter + " ORDER BY " + id + " LIMIT ?"
                + (lock ? " FOR UPDATE" : "");
        var params = new ArrayList<>();
        if (binding) params.add(time(now));
        params.add(resource.family().name());
        params.add(bind(resource.id()));
        params.add(bind(resource.publication()));
        if (key != null) params.add(bind(key));
        params.add(limit);
        return sql.query(query, (rs, i) -> {
            var source = new Source(kind, uuid(rs, 1), rs.getInt(2), instant(rs, 3), rs.getString(4));
            return new Row(source, kind == Kind.SECURITY ? !knownEvent(rs.getString(5)) : rs.getBoolean(5));
        }, params.toArray());
    }

    private static String columns(Kind kind) {
        return switch (kind) {
            case ENTRY, ACCESS -> "expires_at, " + capabilityDigest(kind, JdbcGuestRetentionRepository::stateColumn) + ", FALSE";
            case BINDING -> """
                    guest_admission_expires_at, SHA2(CONCAT_WS('/', HEX(guest_entry_id), HEX(guest_subject_id)),256),
                    EXISTS(SELECT 1 FROM guest_access_capabilities a
                        WHERE a.entry_id=guest_entry_id AND a.subject_id=guest_subject_id AND a.expires_at>?)
                    """;
            case SECURITY -> "recorded_at, SHA2(CONCAT_WS('/', HEX(source_id),kind),256), kind";
        };
    }

    private static String capabilityDigest(Kind kind, Function<Event, String> state) {
        return switch (kind) {
            case ENTRY -> """
                    SHA2(CONCAT_WS('/', mode, issued_at, IFNULL(HEX(fingerprint),'-'),
                    IFNULL(HEX(legacy_link_id),'-'), IFNULL(%s,'-'), IFNULL(%s,'-')),256)
                    """.formatted(state.apply(Event.CLOSED), state.apply(Event.CONSUMED));
            case ACCESS -> """
                    SHA2(CONCAT_WS('/', HEX(fingerprint), HEX(entry_id), HEX(root_id), HEX(subject_id),
                    scope, HEX(target_id), issued_at, IFNULL(%s,'-'), IFNULL(%s,'-'),
                    IFNULL(%s,'-'), IFNULL(HEX(exchange_id),'-'), IFNULL(HEX(predecessor_id),'-')),256)
                    """.formatted(state.apply(Event.ROTATED), state.apply(Event.FIRST_USE), state.apply(Event.WITHDRAWN));
            default -> throw new IllegalArgumentException("Expected a guest capability");
        };
    }

    @Override public boolean lockTransition(Resource resource, Source before, Source expected, Map<Event, Instant> transitions) {
        // Only the independently attested fields can differ. Reconstruct the two fingerprints from
        // the same locked row without changing the live timestamps or trusting either version alone.
        var snapshot = capabilityDigest(expected.kind(), event -> transitions.containsKey(event) ? "NULL" : stateColumn(event));
        var params = new ArrayList<>();
        var receipt = capabilityDigest(expected.kind(), event -> {
            if (!transitions.containsKey(event)) return stateColumn(event);
            params.add(time(transitions.get(event)));
            return "CAST(? AS DATETIME(6))";
        });
        params.add(bind(expected.id()));
        params.add(resource.family().name());
        params.add(bind(resource.id()));
        params.add(bind(resource.publication()));
        params.add(expected.version());
        params.add(time(expected.at()));

        // An earlier step may already have set a field. Accept it only with its exact journal fact.
        var conditions = new StringBuilder();
        transitions.forEach((event, at) -> {
            String column = stateColumn(event);
            conditions.append("""
                    AND (g.%1$s IS NULL OR (g.%1$s=? AND EXISTS (
                        SELECT 1 FROM guest_security_event e
                        WHERE e.source_id=g.id AND e.kind=? AND e.recorded_at=g.%1$s
                          AND e.schema_version=g.schema_version AND e.family=g.family
                          AND e.resource_id=g.resource_id AND e.publication_id=g.publication_id)))
                    """.formatted(column));
            params.add(time(at));
            params.add(event.name());
        });
        return sql.query("SELECT " + snapshot + ", " + receipt + " FROM " + table(expected.kind())
                        + " g WHERE id=UUID_TO_BIN(?) AND " + RESOURCE + " AND schema_version=? AND expires_at=? "
                        + conditions + " FOR UPDATE",
                (rs, i) -> before.digest().equals(rs.getString(1)) && expected.digest().equals(rs.getString(2)),
                params.toArray()).contains(true);
    }

    private static boolean knownEvent(String kind) {
        try { Event.valueOf(kind); return true; }
        catch (IllegalArgumentException unknown) { return false; }
    }

    @Override public void retire(Resource resource, Source source) {
        var id = bind(source.id());
        var family = resource.family().name();
        var resourceId = bind(resource.id());
        var publication = bind(resource.publication());
        if (source.kind() == Kind.BINDING) {
            update("""
                    UPDATE attempt_participant_subject SET subject_type='RETIRED_GUEST',
                        guest_subject_id=NULL, guest_entry_id=NULL, guest_resource_family=NULL,
                        guest_resource_id=NULL, guest_publication_id=NULL, guest_admission_expires_at=NULL
                    WHERE attempt_id=UUID_TO_BIN(?) AND
                    """ + BINDING, id, family, resourceId, publication);
            return;
        }
        String table = table(source.kind());
        String where = " WHERE id=UUID_TO_BIN(?) AND " + RESOURCE;
        if (source.kind() != Kind.SECURITY) {
            String key = source.kind() == Kind.ACCESS ? "fingerprint"
                    : "COALESCE(fingerprint,UNHEX(SHA2(CONCAT('legacy:',HEX(legacy_link_id)),256)))";
            update("INSERT INTO guest_retired_key SELECT " + key + " FROM " + table + where,
                    id, family, resourceId, publication);
        }
        update("DELETE FROM " + table + where, id, family, resourceId, publication);
    }

    private static String stateColumn(Event event) {
        return switch (event) {
            case CLOSED, ROTATED -> "revoked_at";
            case CONSUMED -> "exchanged_at";
            case WITHDRAWN -> "withdrawn_at";
            case FIRST_USE -> "first_used_at";
            default -> null;
        };
    }

    @Override public void reconcile(Security step) {
        Resource r = step.scope().resource();
        // A security event can close access, consume a one-time entry or restore an earlier
        // first-use anchor. It can never mint a capability or recreate a removed binding.
        String column = stateColumn(step.kind());
        if (column != null) {
            String table = switch (step.kind()) {
                case CLOSED, CONSUMED -> table(Kind.ENTRY);
                default -> table(Kind.ACCESS);
            };
            sql.update("UPDATE " + table + " SET " + column + "=? WHERE id=UUID_TO_BIN(?) AND " + RESOURCE
                            + " AND schema_version=1 AND " + column + " IS NULL",
                    time(step.at()), bind(step.sourceId()), r.family().name(), bind(r.id()), bind(r.publication()));
        }
        sql.update("""
                INSERT INTO guest_security_event (id,schema_version,family,resource_id,publication_id,source_id,kind,recorded_at)
                VALUES (UUID_TO_BIN(?),1,?,UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),?,?)
                ON DUPLICATE KEY UPDATE id=guest_security_event.id
                """, bind(step.eventId()), r.family().name(), bind(r.id()), bind(r.publication()), bind(step.sourceId()),
                step.kind().name(), time(step.at()));
        require(Boolean.TRUE.equals(sql.queryForObject("SELECT EXISTS(SELECT 1 FROM guest_security_event WHERE "
                        + RESOURCE + " AND id=UUID_TO_BIN(?) AND source_id=UUID_TO_BIN(?) AND schema_version=1 AND kind=? AND recorded_at=?)",
                Boolean.class, r.family().name(), bind(r.id()), bind(r.publication()), bind(step.eventId()),
                bind(step.sourceId()), step.kind().name(), time(step.at()))), UNAVAILABLE);
    }

    @Override public Optional<Change> receipt(UUID commandId) {
        return sql.query("""
                SELECT BIN_TO_UUID(installation_id),BIN_TO_UUID(organization_id),family,
                    BIN_TO_UUID(resource_id),BIN_TO_UUID(publication_id),BIN_TO_UUID(actor_id),policy_version,
                    kind,BIN_TO_UUID(target_id),source_version,source_at,LOWER(HEX(source_digest)),protection_version,removed_at
                FROM guest_retention_receipt WHERE command_id=UUID_TO_BIN(?)
                """, (rs, i) -> {
            var resource = new Resource(Family.valueOf(rs.getString(3)), uuid(rs, 4), uuid(rs, 5));
            var scope = new Scope(uuid(rs, 1), uuid(rs, 2), resource);
            var source = new Source(Kind.valueOf(rs.getString(8)), uuid(rs, 9), rs.getInt(10), instant(rs, 11), rs.getString(12));
            var command = new Command(commandId, scope, new Target(source, rs.getLong(13)));
            return new Change(command, uuid(rs, 6), rs.getInt(7), instant(rs, 14));
        }, bind(commandId)).stream().findFirst();
    }

    @Override public void record(Change change) {
        var command = change.command();
        var scope = command.scope();
        var r = scope.resource();
        var source = command.target().source();
        update("""
                INSERT INTO guest_retention_receipt (command_id,installation_id,organization_id,family,resource_id,
                    publication_id,actor_id,policy_version,kind,target_id,source_version,source_at,source_digest,
                    protection_version,removed_at)
                VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),?,UUID_TO_BIN(?),UUID_TO_BIN(?),
                    UUID_TO_BIN(?),?,?,UUID_TO_BIN(?),?,?,UNHEX(?),?,?)
                """, bind(command.id()), bind(scope.installationId()), bind(scope.organizationId()), r.family().name(),
                bind(r.id()), bind(r.publication()), bind(change.actorId()), change.policyVersion(), source.kind().name(),
                bind(source.id()), source.version(), time(source.at()), PrivateSqlText.of(source.digest()),
                command.target().protectionVersion(), time(change.removedAt()));
    }

    @Override public Optional<Checkpoint> checkpoint(Resource r, UUID restoreId) {
        return sql.query("SELECT window_binding,position,verified FROM guest_restore_checkpoint WHERE restore_id=UUID_TO_BIN(?) AND "
                        + RESOURCE, (rs, i) -> new Checkpoint(rs.getString(1), rs.getLong(2), rs.getBoolean(3)),
                bind(restoreId), r.family().name(), bind(r.id()), bind(r.publication())).stream().findFirst();
    }

    @Override public void save(Resource r, UUID restoreId, Checkpoint checkpoint) {
        sql.update("""
                INSERT INTO guest_restore_checkpoint (restore_id,family,resource_id,publication_id,window_binding,position,verified)
                VALUES (UUID_TO_BIN(?),?,UUID_TO_BIN(?),UUID_TO_BIN(?),?,?,?)
                ON DUPLICATE KEY UPDATE position=?, verified=?
                """, bind(restoreId), r.family().name(), bind(r.id()), bind(r.publication()), PrivateSqlText.of(checkpoint.binding()),
                checkpoint.position(), checkpoint.verified(), checkpoint.position(), checkpoint.verified());
    }

    private void update(String query, Object... params) {
        require(sql.update(query, params) == 1, UNAVAILABLE);
    }
    private static Object bind(UUID id) { return id == null ? null : PrivateSqlText.of(id.toString()); }
    private static UUID uuid(ResultSet row, int index) throws SQLException {
        String value = row.getString(index);
        return value == null ? null : UUID.fromString(value);
    }
    private static LocalDateTime time(Instant value) { return LocalDateTime.ofInstant(value, ZoneOffset.UTC); }
    private static Instant instant(ResultSet row, int index) throws SQLException {
        return row.getObject(index, LocalDateTime.class).toInstant(ZoneOffset.UTC);
    }
}
