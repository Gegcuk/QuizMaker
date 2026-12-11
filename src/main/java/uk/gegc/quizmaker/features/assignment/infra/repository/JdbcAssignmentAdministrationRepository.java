package uk.gegc.quizmaker.features.assignment.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.SqlValue;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAdministration.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentAdministrationRepository;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.*;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcAssignmentAdministrationRepository implements AssignmentAdministrationRepository {
    private final NamedParameterJdbcTemplate sql;

    public JdbcAssignmentAdministrationRepository(NamedParameterJdbcTemplate sql) { this.sql = sql; }

    @Override public Optional<Receipt> receipt(UUID assignment, UUID actor, UUID command) {
        return safe(() -> sql.query("""
                SELECT operation,fingerprint,BIN_TO_UUID(owner_id) owner,result_version,BIN_TO_UUID(grant_id) grant_ref
                FROM assignment_management_receipts WHERE assignment_id=UUID_TO_BIN(:assignment)
                    AND actor_id=UUID_TO_BIN(:actor) AND command_id=UUID_TO_BIN(:command)
                """, command(assignment, actor, command), (rs, row) -> new Receipt(Operation.valueOf(rs.getString("operation")),
                rs.getString("fingerprint"), new Acknowledgement(uuid(rs, "owner"), rs.getLong("result_version"), uuid(rs, "grant_ref"))))
                .stream().findFirst());
    }

    @Override public Optional<Grant> grant(UUID assignment, UUID grant) {
        return safe(() -> sql.query("""
                SELECT BIN_TO_UUID(grant_id) grant_ref,BIN_TO_UUID(user_id) recipient,permission,source
                FROM assignment_management_grants WHERE assignment_id=UUID_TO_BIN(:assignment)
                    AND grant_id=UUID_TO_BIN(:grant) AND revoked_version IS NULL
                """, params(assignment).addValue("grant", id(grant)), JdbcAssignmentAdministrationRepository::grantRow)
                .stream().findFirst());
    }

    @Override public boolean hasGrant(UUID assignment, UUID user, PermissionName permission, Source source) {
        return safe(() -> !sql.query("""
                SELECT 1 FROM assignment_management_grants WHERE assignment_id=UUID_TO_BIN(:assignment)
                    AND active_user=UUID_TO_BIN(:recipient) AND permission=:permission AND source=:source LIMIT 1
                """, params(assignment).addValue("recipient", id(user)).addValue("permission", permission.name())
                .addValue("source", source.name()), (rs, row) -> 1).isEmpty());
    }

    @Override public List<Grant> grants(UUID assignment, UUID after, int limit) {
        return safe(() -> sql.query("""
                SELECT BIN_TO_UUID(grant_id) grant_ref,BIN_TO_UUID(user_id) recipient,permission,source
                FROM assignment_management_grants WHERE assignment_id=UUID_TO_BIN(:assignment) AND revoked_version IS NULL
                """ + (after == null ? "" : " AND grant_id>UUID_TO_BIN(:after)") + " ORDER BY grant_id LIMIT :limit",
                params(assignment).addValue("after", id(after)).addValue("limit", limit), JdbcAssignmentAdministrationRepository::grantRow));
    }

    @Override public void grant(UUID assignment, Grant grant, UUID actor, long version) {
        safe(() -> sql.update("""
                INSERT INTO assignment_management_grants(assignment_id,grant_id,user_id,permission,source,granted_by,granted_version)
                VALUES(UUID_TO_BIN(:assignment),UUID_TO_BIN(:grant),UUID_TO_BIN(:recipient),:permission,:source,UUID_TO_BIN(:actor),:version)
                """, params(assignment).addValue("grant", id(grant.id())).addValue("recipient", id(grant.userId()))
                .addValue("permission", grant.permission().name()).addValue("source", grant.source().name())
                .addValue("actor", id(actor)).addValue("version", version)));
    }

    @Override public void revoke(UUID assignment, UUID grant, long version) {
        require(safe(() -> sql.update("""
                UPDATE assignment_management_grants SET revoked_version=:version WHERE assignment_id=UUID_TO_BIN(:assignment)
                    AND grant_id=UUID_TO_BIN(:grant) AND revoked_version IS NULL
                """, params(assignment).addValue("grant", id(grant)).addValue("version", version))) == 1, STALE);
    }

    @Override public void updateOwnerAndVersion(Head before, UUID owner, long version) {
        require(safe(() -> sql.update("""
                UPDATE assignment_publication_heads SET owner_id=UUID_TO_BIN(:owner),row_version=:version
                WHERE assignment_id=UUID_TO_BIN(:assignment) AND row_version=:expected
                """, params(before.assignmentId()).addValue("owner", id(owner))
                .addValue("version", version).addValue("expected", before.version()))) == 1, STALE);
    }

    @Override public void record(UUID assignment, UUID actor, UUID command, Receipt receipt, FormerOwnerAccess former, UUID audit, Instant now) {
        var ack = receipt.acknowledgement();
        safe(() -> sql.update("""
                INSERT INTO assignment_management_receipts(assignment_id,actor_id,command_id,operation,fingerprint,
                    owner_id,result_version,previous_owner_id,retain_draft,retain_publish,grant_id,audit_id,recorded_at)
                VALUES(UUID_TO_BIN(:assignment),UUID_TO_BIN(:actor),UUID_TO_BIN(:command),:operation,:fingerprint,
                    UUID_TO_BIN(:owner),:version,UUID_TO_BIN(:previous),:retainDraft,:retainPublish,
                    UUID_TO_BIN(:grant),UUID_TO_BIN(:audit),:time)
                """, command(assignment, actor, command).addValue("operation", receipt.operation().name())
                .addValue("fingerprint", PrivateSqlText.of(receipt.fingerprint())).addValue("owner", id(ack.ownerId()))
                .addValue("version", ack.version()).addValue("previous", former == null ? null : id(former.ownerId()))
                .addValue("retainDraft", former != null && former.retainDraft())
                .addValue("retainPublish", former != null && former.retainPublish()).addValue("grant", id(ack.grantId()))
                .addValue("audit", id(audit)).addValue("time", Timestamp.from(now))));
    }

    private static Grant grantRow(ResultSet rs, int row) throws SQLException {
        return new Grant(uuid(rs, "grant_ref"), uuid(rs, "recipient"), PermissionName.valueOf(rs.getString("permission")),
                Source.valueOf(rs.getString("source")));
    }

    private static UUID uuid(ResultSet rs, String column) throws SQLException {
        String value = rs.getString(column);
        return value == null ? null : UUID.fromString(value);
    }

    private static MapSqlParameterSource command(UUID assignment, UUID actor, UUID command) {
        return params(assignment).addValue("actor", id(actor)).addValue("command", id(command));
    }

    private static MapSqlParameterSource params(UUID assignment) { return new MapSqlParameterSource("assignment", id(assignment)); }
    private static SqlValue id(UUID id) { return id == null ? null : PrivateSqlText.of(id.toString()); }

    private static <T> T safe(Supplier<T> work) {
        try { return work.get(); }
        catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
        catch (IllegalArgumentException failure) { throw new AssignmentPublicationException(CORRUPT); }
    }
}
