package uk.gegc.quizmaker.features.assignment.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.Operation;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.ReasonCode;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.Terms;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAccommodation.Version;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentAccommodationRepository;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Code;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.Scope;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.CORRUPT;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;

@Repository
public class JdbcAssignmentAccommodationRepository implements AssignmentAccommodationRepository {
    private static final String VERSION_COLUMNS = """
            SELECT BIN_TO_UUID(grant_id) grant_id, grant_version, BIN_TO_UUID(publication_id) publication_id,
                BIN_TO_UUID(quiz_revision_id) quiz_revision_id, BIN_TO_UUID(organization_id) organization_id,
                BIN_TO_UUID(learner_id) learner_id, overlay_version, overlay_code, operation, effective_from,
                expires_at, command_fingerprint
            FROM assignment_accommodation_grant_versions
            """;

    private final JdbcTemplate sql;

    public JdbcAssignmentAccommodationRepository(JdbcTemplate sql) { this.sql = sql; }

    @Override public Optional<Version> current(UUID assignmentId, UUID grantId) {
        return sql.query(VERSION_COLUMNS + """
                WHERE assignment_id=UUID_TO_BIN(?) AND grant_id=UUID_TO_BIN(?)
                ORDER BY grant_version DESC LIMIT 1
                """, statement -> {
            statement.setString(1, assignmentId.toString());
            statement.setString(2, grantId.toString());
        }, (row, index) -> version(assignmentId, row)).stream().findFirst();
    }

    @Override public Optional<Receipt> receipt(UUID assignmentId, UUID actorId, UUID commandId) {
        return sql.query(VERSION_COLUMNS + """
                WHERE assignment_id=UUID_TO_BIN(?) AND actor_id=UUID_TO_BIN(?) AND command_id=UUID_TO_BIN(?)
                """, statement -> {
            statement.setString(1, assignmentId.toString());
            statement.setString(2, actorId.toString());
            statement.setString(3, commandId.toString());
        }, (row, index) -> new Receipt(version(assignmentId, row), row.getString("command_fingerprint")))
                .stream().findFirst();
    }

    // A scoped match selects the grant, not a particular version. Validate every version against the
    // latest row, even when corrupt evidence changed the publication or learner partway through.
    private static final String VERIFIED_VERSION = """
                SELECT BIN_TO_UUID(g.grant_id) grant_id, g.grant_version, BIN_TO_UUID(g.publication_id) publication_id,
                    BIN_TO_UUID(g.quiz_revision_id) quiz_revision_id, BIN_TO_UUID(g.organization_id) organization_id,
                    BIN_TO_UUID(g.learner_id) learner_id, g.overlay_version, g.overlay_code, g.operation,
                    g.effective_from, g.expires_at,
                    NOT EXISTS (
                        SELECT 1 FROM assignment_accommodation_grant_versions step
                        LEFT JOIN assignment_accommodation_grant_versions predecessor
                            ON predecessor.assignment_id=step.assignment_id AND predecessor.grant_id=step.grant_id
                            AND predecessor.grant_version=step.grant_version-1
                        WHERE step.assignment_id=g.assignment_id AND step.grant_id=g.grant_id
                          AND (
                              step.publication_id=g.publication_id AND step.quiz_revision_id=g.quiz_revision_id
                              AND (step.organization_id <=> g.organization_id) AND step.learner_id=g.learner_id
                              AND step.overlay_version=g.overlay_version
                              AND CAST(step.overlay_code AS BINARY) IN ('EXTRA_TIME_25','EXTRA_TIME_50','EXTRA_TIME_100') AND (
                                  (step.grant_version=1 AND CAST(step.operation AS BINARY)='GRANT')
                                  OR (step.grant_version>1 AND predecessor.operation IN ('GRANT','SUPERSEDE')
                                      AND CAST(step.operation AS BINARY) IN ('SUPERSEDE','REVOKE')
                                      AND ((step.operation='REVOKE') = (
                                          CAST(step.overlay_code AS BINARY)=CAST(predecessor.overlay_code AS BINARY)
                                          AND step.effective_from=predecessor.effective_from
                                          AND step.expires_at=predecessor.expires_at)))
                              )
                          ) IS NOT TRUE
                    ) AS valid_history
                """;

    @Override public List<Version> forManagement(UUID assignmentId, UUID publicationId, UUID learnerId,
            UUID grantId, UUID after, int limit) {
        // Seek within one publication. PRIMARY omits publication_id, so even an empty page
        // could otherwise scan every grant version of a previous publication.
        // Drive the join from the bounded page even before InnoDB refreshes table statistics.
        String indexHint = learnerId == null && grantId == null
                ? " FORCE INDEX (ix_accommodation_publication_grant)" : "";
        String filters = (learnerId == null ? "" : " AND learner_id=UUID_TO_BIN(?)")
                + (grantId == null ? "" : " AND grant_id=UUID_TO_BIN(?)")
                + (after == null ? "" : " AND grant_id>UUID_TO_BIN(?)");
        return sql.query(VERIFIED_VERSION + """
                FROM (
                    SELECT DISTINCT assignment_id, grant_id FROM assignment_accommodation_grant_versions%s
                    WHERE assignment_id=UUID_TO_BIN(?) AND publication_id=UUID_TO_BIN(?)%s
                    ORDER BY grant_id LIMIT ?
                ) scoped
                STRAIGHT_JOIN assignment_accommodation_grant_versions g FORCE INDEX (PRIMARY)
                    USING (assignment_id, grant_id)
                WHERE NOT EXISTS (
                    SELECT 1 FROM assignment_accommodation_grant_versions newer
                    WHERE newer.assignment_id=g.assignment_id AND newer.grant_id=g.grant_id
                      AND newer.grant_version>g.grant_version
                )
                ORDER BY g.grant_id
                """.formatted(indexHint, filters), statement -> {
            int index = 1;
            statement.setString(index++, assignmentId.toString());
            statement.setString(index++, publicationId.toString());
            if (learnerId != null) statement.setString(index++, learnerId.toString());
            if (grantId != null) statement.setString(index++, grantId.toString());
            if (after != null) statement.setString(index++, after.toString());
            statement.setInt(index, limit);
        }, (row, index) -> {
            require(row.getBoolean("valid_history"), CORRUPT);
            return version(assignmentId, row);
        });
    }

    @Override public List<StartGrant> forStart(UUID assignmentId, Scope scope) {
        return sql.query(VERIFIED_VERSION + """
                    , (
                        SELECT MIN(LEAST(prior.expires_at, successor.recorded_at))
                        FROM assignment_accommodation_grant_versions prior
                        JOIN assignment_accommodation_grant_versions successor ON successor.assignment_id=prior.assignment_id
                            AND successor.grant_id=prior.grant_id AND successor.grant_version=prior.grant_version+1
                        WHERE prior.assignment_id=g.assignment_id AND prior.grant_id=g.grant_id
                          AND prior.operation<>'REVOKE'
                          AND GREATEST(prior.effective_from, prior.recorded_at)<=successor.recorded_at
                    ) AS previous_increase_ended_at
                FROM (
                    SELECT DISTINCT assignment_id, grant_id FROM assignment_accommodation_grant_versions
                    WHERE assignment_id=UUID_TO_BIN(?) AND publication_id=UUID_TO_BIN(?) AND learner_id=UUID_TO_BIN(?)
                ) scoped
                JOIN assignment_accommodation_grant_versions g USING (assignment_id, grant_id)
                WHERE NOT EXISTS (
                      SELECT 1 FROM assignment_accommodation_grant_versions newer
                      WHERE newer.assignment_id=g.assignment_id AND newer.grant_id=g.grant_id
                        AND newer.grant_version>g.grant_version
                  )
                ORDER BY g.grant_id
                """, statement -> {
            statement.setString(1, assignmentId.toString());
            statement.setString(2, scope.assignmentVersionId().toString());
            statement.setString(3, scope.participantId().toString());
        }, (row, index) -> {
            var current = version(assignmentId, row);
            require(row.getBoolean("valid_history") && scope.equals(current.scope()), CORRUPT);
            var ended = row.getObject("previous_increase_ended_at", LocalDateTime.class);
            return new StartGrant(current, ended == null ? null : ended.toInstant(ZoneOffset.UTC));
        });
    }

    @Override public boolean containsEquivalentGrant(UUID assignmentId, Scope scope, UUID exceptGrant, Terms terms) {
        return Boolean.TRUE.equals(sql.query("""
                SELECT EXISTS(
                    SELECT 1 FROM assignment_accommodation_grant_versions candidate
                    WHERE candidate.assignment_id=UUID_TO_BIN(?) AND candidate.publication_id=UUID_TO_BIN(?)
                      AND candidate.learner_id=UUID_TO_BIN(?) AND candidate.overlay_code=?
                      AND candidate.grant_id<>UUID_TO_BIN(?) AND candidate.operation<>'REVOKE'
                      AND candidate.effective_from=? AND candidate.expires_at=?
                      AND NOT EXISTS (
                          SELECT 1 FROM assignment_accommodation_grant_versions newer
                          WHERE newer.assignment_id=candidate.assignment_id AND newer.grant_id=candidate.grant_id
                            AND newer.grant_version>candidate.grant_version
                      )
                )
                """, statement -> {
            statement.setString(1, assignmentId.toString());
            statement.setString(2, scope.assignmentVersionId().toString());
            statement.setString(3, scope.participantId().toString());
            statement.setString(4, terms.code().name());
            statement.setString(5, exceptGrant.toString());
            statement.setObject(6, utc(terms.effectiveFrom()));
            statement.setObject(7, utc(terms.expiresAt()));
        }, row -> row.next() && row.getBoolean(1)));
    }

    @Override public void capture(UUID assignmentId, UUID attemptId, AccommodationOverlay.Applied applied) {
        int[] written = sql.batchUpdate("""
                INSERT INTO attempt_accommodation_grant
                    (attempt_id, assignment_id, grant_id, grant_version, overlay_version, overlay_hash)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?, ?)
                """, new BatchPreparedStatementSetter() {
            @Override public void setValues(PreparedStatement statement, int index) throws SQLException {
                var grant = applied.grants().get(index);
                statement.setString(1, attemptId.toString());
                statement.setString(2, assignmentId.toString());
                statement.setString(3, grant.grantId().toString());
                statement.setLong(4, grant.grantVersion());
                statement.setInt(5, applied.version());
                statement.setString(6, applied.hash());
            }

            @Override public int getBatchSize() { return applied.grants().size(); }
        });
        require(written.length == applied.grants().size()
                && Arrays.stream(written).allMatch(count -> count == 1 || count == Statement.SUCCESS_NO_INFO),
                CORRUPT);
    }

    @Override public void append(Version version, UUID actorId, UUID commandId, String fingerprint, ReasonCode reason,
            Instant recordedAt) {
        var scope = version.scope();
        require(sql.update("""
                INSERT INTO assignment_accommodation_grant_versions
                    (grant_id, grant_version, assignment_id, publication_id, quiz_revision_id, organization_id,
                     learner_id, actor_id, command_id, command_fingerprint, operation, overlay_version,
                     overlay_code, effective_from, expires_at, reason_code, recorded_at)
                VALUES (UUID_TO_BIN(?), ?, UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?),
                        UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?, ?, ?, ?, ?, ?, ?)
                """, statement -> {
            // Bind directly so JDBC framework parameter tracing does not print sensitive grant values.
            statement.setString(1, version.grantId().toString());
            statement.setLong(2, version.version());
            statement.setString(3, version.assignmentId().toString());
            statement.setString(4, scope.assignmentVersionId().toString());
            statement.setString(5, scope.quizRevisionId().toString());
            statement.setString(6, scope.organizationId() == null ? null : scope.organizationId().toString());
            statement.setString(7, scope.participantId().toString());
            statement.setString(8, actorId.toString());
            statement.setString(9, commandId.toString());
            statement.setString(10, fingerprint);
            statement.setString(11, version.operation().name());
            statement.setInt(12, version.overlayVersion());
            statement.setString(13, version.terms().code().name());
            statement.setObject(14, utc(version.terms().effectiveFrom()));
            statement.setObject(15, utc(version.terms().expiresAt()));
            statement.setString(16, reason.name());
            statement.setObject(17, utc(recordedAt));
        }) == 1, CORRUPT);
    }

    private static Version version(UUID assignment, ResultSet row) throws SQLException {
        int overlayVersion = row.getInt("overlay_version");
        require(overlayVersion == AccommodationOverlay.VERSION, CORRUPT);
        String organization = row.getString("organization_id");
        var scope = new Scope(organization == null ? null : UUID.fromString(organization),
                UUID.fromString(row.getString("publication_id")), UUID.fromString(row.getString("quiz_revision_id")),
                UUID.fromString(row.getString("learner_id")));
        var terms = new Terms(Code.valueOf(row.getString("overlay_code")),
                row.getObject("effective_from", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                row.getObject("expires_at", LocalDateTime.class).toInstant(ZoneOffset.UTC));
        return new Version(UUID.fromString(row.getString("grant_id")), row.getLong("grant_version"), assignment,
                scope, overlayVersion, Operation.valueOf(row.getString("operation")), terms);
    }

    private static LocalDateTime utc(Instant instant) { return LocalDateTime.ofInstant(instant, ZoneOffset.UTC); }
}
