package uk.gegc.quizmaker.features.assignment.infra.repository;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRetentionService.*;
import uk.gegc.quizmaker.features.assignment.domain.repository.AccommodationRetentionRepository;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.CORRUPT;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;

@Repository
public class JdbcAccommodationRetentionRepository implements AccommodationRetentionRepository {
    private final JdbcTemplate sql;

    public JdbcAccommodationRetentionRepository(JdbcTemplate sql) { this.sql = sql; }

    private static final class History {
        private final MessageDigest digest = sha256();
        private long latestVersion;
    }

    // Stream versions and links separately to avoid multiplying history by attempt count.
    // Preview shares the assignment lock with grant writers, so the two reads can see different versions.
    @Override public List<Chain> chains(UUID assignment, UUID publication, UUID after, UUID exact, int limit) {
        var histories = histories(assignment, publication, after, exact, limit);
        if (histories.isEmpty()) return List.of();
        String query = JdbcAssignmentAccommodationRepository.VERIFIED_VERSION + """
                , c.attempt_id link_id, c.grant_version link_version, c.overlay_version link_overlay_version, c.overlay_hash,
                  (c.overlay_version=g.overlay_version AND original.operation IN ('GRANT','SUPERSEDE')
                  AND b.assignment_id=g.assignment_id AND b.assignment_version_id=g.publication_id
                  AND b.formal_participant_id=g.learner_id) link_valid
                FROM assignment_accommodation_grant_versions g FORCE INDEX (PRIMARY)
                LEFT JOIN attempt_accommodation_grant c ON c.assignment_id=g.assignment_id AND c.grant_id=g.grant_id
                LEFT JOIN assignment_accommodation_grant_versions original
                    ON original.assignment_id=c.assignment_id AND original.grant_id=c.grant_id
                    AND original.grant_version=c.grant_version
                LEFT JOIN attempt_assignment_start_binding b ON b.attempt_id=c.attempt_id
                WHERE g.assignment_id=UUID_TO_BIN(?) AND g.grant_id IN (%s)
                AND NOT EXISTS (SELECT 1 FROM assignment_accommodation_grant_versions newer
                    WHERE newer.assignment_id=g.assignment_id AND newer.grant_id=g.grant_id
                    AND newer.grant_version>g.grant_version)
                ORDER BY g.grant_id,c.attempt_id
                """.formatted(String.join(",", Collections.nCopies(histories.size(), "UUID_TO_BIN(?)")));
        return sql.query(query, ps -> {
            bind(ps, 1, assignment);
            bind(ps, 2, histories.keySet().toArray(UUID[]::new));
            ps.setFetchSize(Integer.MIN_VALUE); // MySQL streaming, even for long link histories
        }, rows -> {
            var result = new ArrayList<Chain>();
            boolean more = rows.next();
            while (more) {
                UUID grant = id(rows, "grant_id");
                UUID revision = id(rows, "quiz_revision_id");
                UUID organization = id(rows, "organization_id");
                UUID learner = id(rows, "learner_id");
                long version = rows.getLong("grant_version");
                var history = histories.get(grant);
                boolean supported = version == history.latestVersion && rows.getBoolean("valid_history")
                        && publication.equals(id(rows, "publication_id"))
                        && rows.getInt("overlay_version") == AccommodationOverlay.VERSION;
                var digest = history.digest;
                digest.update((byte) 0); // End of versions. Links have fixed-width fields.
                long links = 0;
                do {
                    byte[] attempt = rows.getBytes("link_id");
                    if (attempt != null) {
                        supported &= rows.getBoolean("link_valid");
                        links++;
                        digest.update(attempt);
                        digest.update(ByteBuffer.allocate(Long.BYTES).putLong(rows.getLong("link_version")).array());
                        digest.update(ByteBuffer.allocate(Short.BYTES).putShort(rows.getShort("link_overlay_version")).array());
                        digest.update(rows.getBytes("overlay_hash"));
                    }
                    more = rows.next();
                } while (more && grant.equals(id(rows, "grant_id")));
                result.add(new Chain(grant, version, revision, organization, learner, supported, links,
                        HexFormat.of().formatHex(digest.digest())));
            }
            require(result.size() == histories.size(), CORRUPT);
            return result;
        });
    }

    // V225 stores one digest for the linked evidence, including grants with zero attempts.
    // Frame every V222 field by byte length (-1 for SQL NULL). Binary casts keep numbers
    // and microsecond timestamps independent of JDBC protocol and JVM time zone.
    private Map<UUID, History> histories(UUID assignment, UUID publication, UUID after, UUID exact, int limit) {
        String filter = exact != null ? " AND grant_id=UUID_TO_BIN(?)" : after != null ? " AND grant_id>UUID_TO_BIN(?)" : "";
        return sql.query("""
                SELECT BIN_TO_UUID(v.grant_id) id, v.grant_version,
                       v.assignment_id, v.grant_id, CAST(v.grant_version AS BINARY),
                       v.publication_id, v.quiz_revision_id, v.organization_id, v.learner_id, v.actor_id, v.command_id,
                       v.command_fingerprint, v.operation, CAST(v.overlay_version AS BINARY), v.overlay_code,
                       CAST(v.effective_from AS BINARY), CAST(v.expires_at AS BINARY), v.reason_code,
                       CAST(v.recorded_at AS BINARY)
                FROM (
                    SELECT DISTINCT assignment_id, grant_id
                    FROM assignment_accommodation_grant_versions FORCE INDEX (ix_accommodation_publication_grant)
                    WHERE assignment_id=UUID_TO_BIN(?) AND publication_id=UUID_TO_BIN(?)%s
                    ORDER BY grant_id LIMIT ?
                ) page
                STRAIGHT_JOIN assignment_accommodation_grant_versions v FORCE INDEX (PRIMARY)
                    USING (assignment_id, grant_id)
                ORDER BY v.grant_id,v.grant_version
                """.formatted(filter), ps -> {
            bind(ps, 1, assignment, publication);
            if (!filter.isEmpty()) bind(ps, 3, exact == null ? after : exact);
            ps.setInt(filter.isEmpty() ? 3 : 4, limit);
            ps.setFetchSize(Integer.MIN_VALUE);
        }, rows -> {
            var histories = new LinkedHashMap<UUID, History>();
            int columns = rows.getMetaData().getColumnCount();
            var size = ByteBuffer.allocate(Integer.BYTES);
            while (rows.next()) {
                var history = histories.computeIfAbsent(id(rows, "id"), ignored -> new History());
                history.latestVersion = rows.getLong("grant_version"); // Ascending within each grant.
                var digest = history.digest;
                digest.update((byte) 1);
                // Skip both lookup columns. The canonical grant ID and version are already in the digest input.
                for (int column = 3; column <= columns; column++) {
                    byte[] value = rows.getBytes(column);
                    digest.update(size.clear().putInt(value == null ? -1 : value.length).array());
                    if (value != null) digest.update(value);
                }
            }
            return histories;
        });
    }

    @Override public boolean absent(UUID assignment, UUID grant) {
        return Boolean.TRUE.equals(sql.query("""
                SELECT NOT EXISTS (SELECT 1 FROM assignment_accommodation_grant_versions
                    WHERE assignment_id=UUID_TO_BIN(?) AND grant_id=UUID_TO_BIN(?))
                AND NOT EXISTS (SELECT 1 FROM attempt_accommodation_grant
                    WHERE assignment_id=UUID_TO_BIN(?) AND grant_id=UUID_TO_BIN(?))
                """, ps -> bind(ps, 1, assignment, grant, assignment, grant), rs -> rs.next() && rs.getBoolean(1)));
    }

    @Override public void retire(UUID assignment, Target target) {
        require(sql.update("""
                DELETE FROM attempt_accommodation_grant WHERE assignment_id=UUID_TO_BIN(?) AND grant_id=UUID_TO_BIN(?)
                """, ps -> bind(ps, 1, assignment, target.grantId())) == target.links(), CORRUPT);
        require(sql.update("""
                DELETE FROM assignment_accommodation_grant_versions
                WHERE assignment_id=UUID_TO_BIN(?) AND grant_id=UUID_TO_BIN(?) AND publication_id=UUID_TO_BIN(?)
                """, ps -> bind(ps, 1, assignment, target.grantId(), target.publicationId())) == target.version(), CORRUPT);
    }

    @Override public Optional<Change> receipt(UUID id) {
        return sql.query("""
                SELECT BIN_TO_UUID(installation_id) installation, BIN_TO_UUID(organization_id) organization,
                       BIN_TO_UUID(assignment_id) assignment, BIN_TO_UUID(publication_id) publication,
                       BIN_TO_UUID(grant_id) grant_uuid, grant_version, head_version, protection_version,
                       close_at, link_count, link_digest, BIN_TO_UUID(actor_id) actor, policy_version, removed_at
                FROM accommodation_retirement WHERE operation_id=UUID_TO_BIN(?)
                """, ps -> bind(ps, 1, id), (row, index) -> {
            var scope = new Scope(id(row, "installation"), id(row, "organization"), id(row, "assignment"));
            var target = new Target(id(row, "publication"), id(row, "grant_uuid"), row.getLong("grant_version"),
                    row.getLong("head_version"), row.getLong("protection_version"), instant(row, "close_at"),
                    row.getLong("link_count"), HexFormat.of().formatHex(row.getBytes("link_digest")));
            return new Change(new Command(id, scope, target), id(row, "actor"), row.getInt("policy_version"),
                    instant(row, "removed_at"));
        }).stream().findFirst();
    }

    @Override public void record(Change change) {
        var command = change.command();
        var scope = command.scope();
        var target = command.target();
        require(sql.update("""
                INSERT INTO accommodation_retirement
                    (operation_id,installation_id,organization_id,assignment_id,publication_id,grant_id,grant_version,
                     head_version,protection_version,close_at,link_count,link_digest,actor_id,policy_version,removed_at)
                VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),
                        ?,?,?,?,?,UNHEX(?),UUID_TO_BIN(?),?,?)
                """, ps -> {
            bind(ps, 1, command.id(), scope.installationId(), scope.organizationId(), scope.assignmentId(),
                    target.publicationId(), target.grantId());
            ps.setLong(7, target.version());
            ps.setLong(8, target.headVersion());
            ps.setLong(9, target.protectionVersion());
            ps.setObject(10, LocalDateTime.ofInstant(target.close(), ZoneOffset.UTC));
            ps.setLong(11, target.links());
            ps.setString(12, target.linkDigest());
            bind(ps, 13, change.actorId());
            ps.setInt(14, change.policyVersion());
            ps.setObject(15, LocalDateTime.ofInstant(change.removedAt(), ZoneOffset.UTC));
        }) == 1, CORRUPT);
    }

    @Override public Optional<Checkpoint> checkpoint(UUID restore, UUID assignment) {
        return sql.query("""
                SELECT window_binding, applied_count, verified FROM accommodation_restore_checkpoint
                WHERE restore_id=UUID_TO_BIN(?) AND assignment_id=UUID_TO_BIN(?)
                """, ps -> bind(ps, 1, restore, assignment), (row, index) ->
                new Checkpoint(row.getString(1), row.getLong(2), row.getBoolean(3))).stream().findFirst();
    }

    @Override public void save(UUID restore, UUID assignment, Checkpoint checkpoint) {
        sql.update("""
                INSERT INTO accommodation_restore_checkpoint
                    (restore_id,assignment_id,window_binding,applied_count,verified)
                VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),?,?,?) AS updated
                ON DUPLICATE KEY UPDATE applied_count=updated.applied_count,verified=updated.verified
                """, ps -> {
            bind(ps, 1, restore, assignment);
            ps.setString(3, checkpoint.binding());
            ps.setLong(4, checkpoint.position());
            ps.setBoolean(5, checkpoint.verified());
        });
    }

    private static void bind(PreparedStatement ps, int index, UUID... ids) throws SQLException {
        for (UUID id : ids) ps.setString(index++, id == null ? null : id.toString());
    }
    private static UUID id(ResultSet row, String name) throws SQLException {
        var value = row.getString(name);
        return value == null ? null : UUID.fromString(value);
    }
    private static Instant instant(ResultSet row, String name) throws SQLException {
        return row.getObject(name, LocalDateTime.class).toInstant(ZoneOffset.UTC);
    }
    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(); }
    }
}
