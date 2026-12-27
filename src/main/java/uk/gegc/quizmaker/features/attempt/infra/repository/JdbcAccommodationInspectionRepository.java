package uk.gegc.quizmaker.features.attempt.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.AccommodationOverlay.*;
import uk.gegc.quizmaker.features.attempt.domain.repository.AccommodationInspectionRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcAccommodationInspectionRepository implements AccommodationInspectionRepository {
    private final JdbcTemplate sql;

    public JdbcAccommodationInspectionRepository(JdbcTemplate sql) { this.sql = sql; }

    @Override public Optional<Target> target(UUID attempt) {
        return safe(() -> sql.query("""
                SELECT BIN_TO_UUID(b.assignment_id) assignment_id, BIN_TO_UUID(v.id) publication_id,
                       BIN_TO_UUID(v.organization_id) organization_id, BIN_TO_UUID(v.quiz_revision_id) revision_id,
                       BIN_TO_UUID(b.formal_participant_id) learner_id
                FROM attempt_assignment_start_binding b
                JOIN assignment_versions v ON v.id=b.assignment_version_id AND v.assignment_id=b.assignment_id
                WHERE b.attempt_id=UUID_TO_BIN(?) AND b.formal_participant_id IS NOT NULL
                  AND BINARY v.preset_id='FORMAL_EXAM' AND BINARY v.status='PUBLISHED'
                """, ps -> ps.setString(1, attempt.toString()), (row, index) ->
                new Target(attempt, id(row, "assignment_id"), id(row, "publication_id"), id(row, "organization_id"),
                        id(row, "revision_id"), id(row, "learner_id"))).stream().findFirst());
    }

    @Override public List<Capture> captured(UUID attempt) {
        // Only the original versions, including tied winners. A missing version must not disappear in the join.
        return safe(() -> sql.query("""
                SELECT BIN_TO_UUID(c.assignment_id) assignment_id, BIN_TO_UUID(c.grant_id) grant_id,
                       c.grant_version, c.overlay_version, c.overlay_hash, BIN_TO_UUID(g.publication_id) publication_id,
                       BIN_TO_UUID(g.quiz_revision_id) revision_id, BIN_TO_UUID(g.organization_id) organization_id,
                       BIN_TO_UUID(g.learner_id) learner_id, g.overlay_code, g.effective_from, g.expires_at
                FROM attempt_accommodation_grant c
                LEFT JOIN assignment_accommodation_grant_versions g ON g.assignment_id=c.assignment_id
                    AND g.grant_id=c.grant_id AND g.grant_version=c.grant_version AND g.overlay_version=c.overlay_version
                    AND BINARY g.operation IN ('GRANT','SUPERSEDE')
                WHERE c.attempt_id=UUID_TO_BIN(?) FOR SHARE
                """, ps -> ps.setString(1, attempt.toString()), (row, index) -> {
            if (row.getInt("overlay_version") != AccommodationOverlay.VERSION)
                throw new AttemptDeliveryException(AttemptDeliveryException.Reason.UNSUPPORTED);
            if (row.getString("publication_id") == null)
                throw new AttemptDeliveryException(AttemptDeliveryException.Reason.UNAVAILABLE);
            var scope = new Scope(id(row, "organization_id"), id(row, "publication_id"),
                    id(row, "revision_id"), id(row, "learner_id"));
            var grant = new Grant(row.getInt("overlay_version"), id(row, "grant_id"), row.getLong("grant_version"),
                    scope, Code.valueOf(row.getString("overlay_code")),
                    row.getObject("effective_from", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                    row.getObject("expires_at", LocalDateTime.class).toInstant(ZoneOffset.UTC));
            return new Capture(id(row, "assignment_id"), grant, row.getString("overlay_hash"));
        }));
    }

    // The MANDATORY interceptor can trace exceptions before the application service handles them.
    private static <T> T safe(Supplier<T> query) {
        try { return query.get(); }
        catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
        catch (AttemptDeliveryException known) { throw new AttemptDeliveryException(known.reason()); }
        // Row converters such as Enum.valueOf can include the stored value in their exception message.
        catch (RuntimeException malformed) { throw new AttemptDeliveryException(AttemptDeliveryException.Reason.UNAVAILABLE); }
    }

    private static UUID id(ResultSet row, String column) throws SQLException {
        var value = row.getString(column);
        return value == null ? null : UUID.fromString(value);
    }
}
