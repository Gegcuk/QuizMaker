package uk.gegc.quizmaker.features.attempt.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.SqlTypeValue;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.attempt.application.GuestRetentionService.Event;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.*;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestCredential.Fingerprint;
import uk.gegc.quizmaker.features.attempt.domain.repository.GuestCapabilityRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException.Reason.UNAVAILABLE;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcGuestCapabilityRepository implements GuestCapabilityRepository {
    private static final String ENTRY = """
            SELECT BIN_TO_UUID(id) AS id, schema_version, HEX(fingerprint) AS digest, family,
                BIN_TO_UUID(resource_id) AS resource, BIN_TO_UUID(publication_id) AS publication,
                mode, expires_at, revoked_at, exchanged_at, BIN_TO_UUID(legacy_link_id) AS legacy_link
            FROM guest_entry_capabilities
            """;
    private static final String ACCESS = """
            SELECT BIN_TO_UUID(id) AS id, schema_version, HEX(fingerprint) AS digest, family,
                BIN_TO_UUID(resource_id) AS resource, BIN_TO_UUID(publication_id) AS publication,
                BIN_TO_UUID(entry_id) AS entry, BIN_TO_UUID(subject_id) AS subject, scope,
                BIN_TO_UUID(target_id) AS target, expires_at, revoked_at, first_used_at,
                BIN_TO_UUID(root_id) AS root, withdrawn_at
            FROM guest_access_capabilities
            """;
    private final JdbcTemplate jdbc;

    public JdbcGuestCapabilityRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override public void insertEntry(Entry entry, Fingerprint fingerprint, Instant now) {
        update("""
                INSERT INTO guest_entry_capabilities
                    (id, fingerprint, schema_version, family, resource_id, publication_id, mode, issued_at, expires_at, legacy_link_id)
                VALUES (UUID_TO_BIN(?), UNHEX(?), ?, ?, UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?, ?, UUID_TO_BIN(?))
                """, entry.id(), bind(fingerprint), GuestAccess.VERSION, entry.resource().family().name(),
                entry.resource().id(), entry.resource().publication(), entry.mode().name(), dbTime(now), dbTime(entry.expiresAt()),
                entry.legacyLinkId());
        journal(entry.id(), Event.INVITED, now);
    }

    @Override public void insertLegacyEntryIfMissing(Entry entry, Instant now) {
        safe(() -> jdbc.update("""
                INSERT INTO guest_entry_capabilities
                    (id, schema_version, family, resource_id, publication_id, mode, issued_at, expires_at, legacy_link_id)
                VALUES (UUID_TO_BIN(?), ?, ?, UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?, ?, UUID_TO_BIN(?))
                ON DUPLICATE KEY UPDATE id=guest_entry_capabilities.id
                """, sqlParams(new Object[]{entry.id(), GuestAccess.VERSION, entry.resource().family().name(),
                entry.resource().id(), entry.resource().publication(), entry.mode().name(), dbTime(now),
                dbTime(entry.expiresAt()), entry.legacyLinkId()})));
        // A competing insert may already have established the mapping. Only the winner has this ID.
        if (shareEntry(entry.id()).isPresent()) journal(entry.id(), Event.INVITED, now);
    }

    @Override public Optional<EntryRow> shareEntry(UUID id) {
        return one(ENTRY + "WHERE id=UUID_TO_BIN(?) FOR SHARE", JdbcGuestCapabilityRepository::entry, id);
    }

    @Override public Optional<EntryRow> lockLegacyEntry(UUID linkId) {
        return one(ENTRY + "WHERE legacy_link_id=UUID_TO_BIN(?) FOR UPDATE", JdbcGuestCapabilityRepository::entry, linkId);
    }

    @Override public Optional<EntryRow> lockEntry(UUID id) {
        return one(ENTRY + "WHERE id=UUID_TO_BIN(?) FOR UPDATE", JdbcGuestCapabilityRepository::entry, id);
    }

    @Override public Optional<EntryRow> lockEntry(Fingerprint fingerprint) {
        return one(ENTRY + "WHERE fingerprint=UNHEX(?) FOR UPDATE", JdbcGuestCapabilityRepository::entry, bind(fingerprint));
    }

    @Override public void closeEntry(UUID id, Instant now) {
        update("UPDATE guest_entry_capabilities SET revoked_at=? WHERE id=UUID_TO_BIN(?)", dbTime(now), id);
        journal(id, Event.CLOSED, now);
    }

    @Override public void markExchanged(UUID id, Instant now) {
        update("UPDATE guest_entry_capabilities SET exchanged_at=? WHERE id=UUID_TO_BIN(?)", dbTime(now), id);
        journal(id, Event.CONSUMED, now);
    }

    @Override public Optional<AccessRow> findAccess(Fingerprint fingerprint) {
        return one(ACCESS + "WHERE fingerprint=UNHEX(?)", JdbcGuestCapabilityRepository::access, bind(fingerprint));
    }

    @Override public Optional<AccessRow> findAccess(UUID id) {
        return one(ACCESS + "WHERE id=UUID_TO_BIN(?)", JdbcGuestCapabilityRepository::access, id);
    }

    @Override public Optional<AccessRow> lockAccess(UUID id) {
        return one(ACCESS + "WHERE id=UUID_TO_BIN(?) FOR UPDATE", JdbcGuestCapabilityRepository::access, id);
    }

    @Override public Optional<AccessRow> findExchange(UUID entry, UUID exchangeId) {
        return one(ACCESS + "WHERE entry_id=UUID_TO_BIN(?) AND exchange_id=UUID_TO_BIN(?)",
                JdbcGuestCapabilityRepository::access, entry, exchangeId);
    }

    @Override public Optional<AccessRow> findSuccessor(UUID predecessor) {
        return one(ACCESS + "WHERE predecessor_id=UUID_TO_BIN(?)", JdbcGuestCapabilityRepository::access, predecessor);
    }

    @Override public void insertAccess(Grant grant, Fingerprint fingerprint, Instant now, UUID exchangeId,
                                       UUID predecessor, UUID root) {
        var target = grant.target();
        update("""
                INSERT INTO guest_access_capabilities
                    (id, fingerprint, schema_version, entry_id, root_id, subject_id, family, resource_id, publication_id,
                     scope, target_id, issued_at, expires_at, exchange_id, predecessor_id)
                VALUES (UUID_TO_BIN(?), UNHEX(?), ?, UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), ?, UUID_TO_BIN(?), UUID_TO_BIN(?),
                        ?, UUID_TO_BIN(?), ?, ?, UUID_TO_BIN(?), UUID_TO_BIN(?))
                """, grant.id(), bind(fingerprint), GuestAccess.VERSION, grant.entryId(), root, grant.subject().id(),
                target.resource().family().name(), target.resource().id(), target.resource().publication(),
                target.scope().name(), target.id(), dbTime(now), dbTime(grant.expiresAt()), exchangeId, predecessor);
        journal(grant.id(), exchangeId == null ? Event.ISSUED : Event.EXCHANGED, now);
    }

    @Override public void closeAccess(UUID id, Instant now) {
        update("UPDATE guest_access_capabilities SET revoked_at=? WHERE id=UUID_TO_BIN(?)", dbTime(now), id);
        journal(id, Event.ROTATED, now);
    }

    @Override public void withdrawAccess(UUID root, Instant now) {
        update("UPDATE guest_access_capabilities SET withdrawn_at=? WHERE id=UUID_TO_BIN(?)", dbTime(now), root);
        journal(root, Event.WITHDRAWN, now);
    }

    @Override public void markRootUsed(UUID root, Instant now) {
        update("""
                UPDATE guest_access_capabilities SET first_used_at=?
                WHERE id=UUID_TO_BIN(?) AND id=root_id AND first_used_at IS NULL
                """, dbTime(now), root);
        journal(root, Event.FIRST_USE, now);
    }

    private void journal(UUID id, Event kind, Instant at) {
        boolean entry = kind == Event.INVITED || kind == Event.CONSUMED || kind == Event.CLOSED;
        String table = entry ? "guest_entry_capabilities" : "guest_access_capabilities";
        String key = entry ? "COALESCE(fingerprint,UNHEX(SHA2(CONCAT('legacy:',HEX(legacy_link_id)),256)))" : "fingerprint";
        // Check after acquiring the unique slot so a concurrent retirement cannot reopen a spent key.
        update("""
                INSERT INTO guest_security_event
                    (id, schema_version, family, resource_id, publication_id, source_id, kind, recorded_at)
                SELECT UUID_TO_BIN(?), schema_version, family, resource_id, publication_id, id, ?, ?
                FROM %s WHERE id=UUID_TO_BIN(?) AND NOT EXISTS (
                    SELECT 1 FROM guest_retired_key WHERE deny_key=%s)
                """.formatted(table, key), UUID.randomUUID(), kind.name(), dbTime(at), id);
    }

    private static EntryRow entry(ResultSet row, int index) throws SQLException {
        version(row);
        String legacyLink = row.getString("legacy_link");
        var entry = new Entry(id(row, "id"), resource(row), EntryMode.valueOf(row.getString("mode")),
                instant(row, "expires_at"), legacyLink == null ? null : UUID.fromString(legacyLink));
        return new EntryRow(entry, legacyLink == null ? digest(row) : null,
                instant(row, "revoked_at"), instant(row, "exchanged_at"));
    }

    private static AccessRow access(ResultSet row, int index) throws SQLException {
        version(row);
        var target = new Target(resource(row), Scope.valueOf(row.getString("scope")), id(row, "target"));
        var grant = new Grant(id(row, "id"), id(row, "entry"), new Subject(id(row, "subject")), target,
                instant(row, "expires_at"));
        return new AccessRow(grant, digest(row), instant(row, "revoked_at"), instant(row, "first_used_at"), id(row, "root"),
                instant(row, "withdrawn_at"));
    }

    private static Resource resource(ResultSet row) throws SQLException {
        return new Resource(Family.valueOf(row.getString("family")), id(row, "resource"), id(row, "publication"));
    }

    private static Fingerprint digest(ResultSet row) throws SQLException {
        return new Fingerprint(row.getString("digest").toLowerCase(Locale.ROOT));
    }

    private static void version(ResultSet row) throws SQLException {
        if (row.getInt("schema_version") != GuestAccess.VERSION) throw new GuestAccessException(UNAVAILABLE);
    }

    private static UUID id(ResultSet row, String column) throws SQLException {
        return UUID.fromString(row.getString(column));
    }

    private static LocalDateTime dbTime(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var result = row.getObject(column, LocalDateTime.class);
        return result == null ? null : result.toInstant(ZoneOffset.UTC);
    }

    private <T> Optional<T> one(String sql, RowMapper<T> mapper, Object... params) {
        return safe(() -> jdbc.query(sql, mapper, sqlParams(params)).stream().findFirst());
    }

    private void update(String sql, Object... params) {
        if (safe(() -> jdbc.update(sql, sqlParams(params))) != 1) throw new GuestAccessException(UNAVAILABLE);
    }

    private static SqlTypeValue bind(Fingerprint fingerprint) {
        // Give JDBC the value directly so Spring's parameter trace can only see a binder object.
        return (statement, position, type, typeName) -> statement.setString(position, fingerprint.hex());
    }

    private static Object[] sqlParams(Object[] params) {
        return Arrays.stream(params).map(value -> value instanceof UUID id ? PrivateSqlText.of(id.toString()) : value).toArray();
    }

    private static <T> T safe(Supplier<T> action) {
        try {
            return action.get();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        } catch (IllegalArgumentException | GuestAccessException failure) {
            throw new GuestAccessException(UNAVAILABLE);
        }
    }
}
