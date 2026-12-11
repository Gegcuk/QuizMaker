package uk.gegc.quizmaker.features.result.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException;
import uk.gegc.quizmaker.features.result.domain.model.release.ManualRelease.Assignment;
import uk.gegc.quizmaker.features.result.domain.model.release.ManualRelease.Receipt;
import uk.gegc.quizmaker.features.result.domain.repository.ManualResultReleaseRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import static uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException.Reason.CONFLICT;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcManualResultReleaseRepository implements ManualResultReleaseRepository {
    private final JdbcTemplate jdbc;

    public JdbcManualResultReleaseRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Assignment> assignment(UUID submissionId) {
        try {
            return jdbc.query("""
                    SELECT BIN_TO_UUID(v.assignment_id) assignment, BIN_TO_UUID(v.id) version,
                           BIN_TO_UUID(v.organization_id) organization, BIN_TO_UUID(v.quiz_revision_id) revision
                    FROM attempt_submission s
                    JOIN attempt_assignment_start_binding b ON b.attempt_id=s.attempt_id
                    JOIN assignment_versions v ON v.assignment_id=b.assignment_id AND v.id=b.assignment_version_id
                    WHERE s.id=UUID_TO_BIN(?) AND s.quiz_revision_id=v.quiz_revision_id
                      AND v.schema_version=1 AND v.status='PUBLISHED' AND v.scope_kind='ORGANIZATION'
                      AND v.organization_id IS NOT NULL
                    """, ps -> ps.setString(1, submissionId.toString()), (row, n) ->
                    new Assignment(uuid(row, "assignment"), uuid(row, "version"),
                            uuid(row, "organization"), uuid(row, "revision"))).stream().findFirst();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override
    public Optional<Receipt> receipt(UUID actorId, UUID commandId) {
        try {
            return jdbc.query("""
                    SELECT BIN_TO_UUID(r.submission_id) submission, BIN_TO_UUID(m.result_id) result,
                           BIN_TO_UUID(m.release_id) publication, BIN_TO_UUID(m.assignment_version_id) assignment_version,
                           BIN_TO_UUID(m.configuration_id) configuration, m.configuration_hash
                    FROM attempt_manual_release_receipt m JOIN attempt_automatic_result r ON r.id=m.result_id
                    WHERE m.actor_id=UUID_TO_BIN(?) AND m.command_id=UUID_TO_BIN(?)
                    """, ps -> {
                ps.setString(1, actorId.toString());
                ps.setString(2, commandId.toString());
            }, (row, n) ->
                    new Receipt(actorId, commandId, uuid(row, "submission"), uuid(row, "result"), uuid(row, "publication"),
                            uuid(row, "assignment_version"), uuid(row, "configuration"), row.getString("configuration_hash")))
                    .stream().findFirst();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override
    public void insert(Receipt receipt) {
        try {
            jdbc.update("""
                    INSERT INTO attempt_manual_release_receipt
                        (actor_id, command_id, result_id, release_id, assignment_version_id, configuration_id, configuration_hash)
                    VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?),
                            UUID_TO_BIN(?), UUID_TO_BIN(?), ?)
                    """, ps -> {
                // Direct binding keeps protected command/actor evidence out of JDBC parameter logs.
                ps.setString(1, receipt.actorId().toString());
                ps.setString(2, receipt.commandId().toString());
                ps.setString(3, receipt.resultId().toString());
                ps.setString(4, receipt.releaseId().toString());
                ps.setString(5, receipt.assignmentVersionId().toString());
                ps.setString(6, receipt.configurationId().toString());
                ps.setString(7, receipt.configurationHash());
            });
        } catch (DuplicateKeyException conflict) {
            throw new ResultReleaseException(CONFLICT);
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private static UUID uuid(ResultSet row, String column) throws SQLException {
        return UUID.fromString(row.getString(column));
    }
}
