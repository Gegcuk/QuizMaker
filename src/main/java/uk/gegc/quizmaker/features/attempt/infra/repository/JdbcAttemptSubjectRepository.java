package uk.gegc.quizmaker.features.attempt.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Family;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Resource;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Subject;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubject;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubjectException;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubjectLookup;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.GuestAttemptSubject;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptSubjectRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.nio.ByteBuffer;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.subject.AttemptSubjectException.Reason.*;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcAttemptSubjectRepository implements AttemptSubjectRepository {
    private static final String SELECT_AUTHENTICATED = """
            SELECT attempt_id,schema_version,subject_type,user_id
            FROM attempt_participant_subject WHERE attempt_id=:attempt
            """;
    private static final String SELECT_SUBJECT = """
            SELECT attempt_id,schema_version,subject_type,user_id,guest_subject_id,guest_entry_id,
                   guest_resource_family,guest_resource_id,guest_publication_id,guest_admission_expires_at
            FROM attempt_participant_subject WHERE attempt_id=UUID_TO_BIN(:attempt)
            """;
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcAttemptSubjectRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public AttemptSubject bindOrReplay(UUID trustedUserId, AttemptSubject subject) {
        if (trustedUserId == null || subject == null || !trustedUserId.equals(subject.userId())) {
            throw new AttemptSubjectException(SUBJECT_UNAVAILABLE);
        }
        var parameters = new MapSqlParameterSource("attempt", bytes(subject.attemptId()))
                .addValue("user", bytes(trustedUserId)).addValue("version", subject.schemaVersion())
                .addValue("type", subject.type().name());
        // Lock eligibility through commit so deactivation/deletion cannot race a fresh binding.
        // The reserved legacy sentinel must never be promoted into an authenticated identity.
        var eligible = jdbc.query("""
                SELECT user_id FROM users WHERE user_id=:user AND is_active=TRUE AND is_deleted=FALSE
                AND username <> 'anonymous' FOR SHARE
                """, parameters, (row, index) -> row.getBytes("user_id"));
        if (eligible.isEmpty()) throw new AttemptSubjectException(SUBJECT_UNAVAILABLE);
        // A no-op duplicate update serializes first writers without catching a failed flush,
        // mutating the winner, or taking gap locks on a preliminary missing-row read.
        jdbc.update("""
                INSERT INTO attempt_participant_subject (attempt_id,schema_version,subject_type,user_id)
                VALUES (:attempt,:version,:type,:user)
                ON DUPLICATE KEY UPDATE attempt_id=attempt_participant_subject.attempt_id
                """, parameters);
        var saved = jdbc.query(SELECT_AUTHENTICATED + " FOR UPDATE", parameters, (row, index) -> {
            int version = version(row);
            if ("CAPABILITY_GUEST".equals(row.getString("subject_type"))) {
                throw new AttemptSubjectException(SUBJECT_CONFLICT);
            }
            return authenticated(row, version);
        }).get(0);
        if (!saved.equals(subject)) throw new AttemptSubjectException(SUBJECT_CONFLICT);
        return saved;
    }

    @Override
    public GuestBindResult bindOrReplay(GuestAttemptSubject guest) {
        if (guest == null) throw new AttemptSubjectException(INVALID_SUBJECT);
        var parameters = attemptParameter(guest.attemptId());
        try {
            // The START root lock serializes exact repeats, even after a credential rotates.
            // A missing primary key at READ COMMITTED leaves the upsert to arbitrate other writers.
            var existing = jdbc.query(SELECT_SUBJECT + " FOR UPDATE", parameters, (row, index) -> lookup(row));
            if (!existing.isEmpty()) return new GuestBindResult(requireSameGuest(existing.get(0), guest), true);

            parameters.addValue("version", guest.schemaVersion())
                    .addValue("guest", privateId(guest.guest().id()))
                    .addValue("entry", privateId(guest.entryId()))
                    .addValue("family", guest.resource().family().name())
                    .addValue("resource", privateId(guest.resource().id()))
                    .addValue("publication", privateId(guest.resource().publication()))
                    .addValue("expiry", LocalDateTime.ofInstant(guest.admissionExpiresAt(), ZoneOffset.UTC));
            jdbc.update("""
                    INSERT INTO attempt_participant_subject
                        (attempt_id,schema_version,subject_type,guest_subject_id,guest_entry_id,
                         guest_resource_family,guest_resource_id,guest_publication_id,guest_admission_expires_at)
                    VALUES (UUID_TO_BIN(:attempt),:version,'CAPABILITY_GUEST',UUID_TO_BIN(:guest),UUID_TO_BIN(:entry),
                            :family,UUID_TO_BIN(:resource),UUID_TO_BIN(:publication),:expiry)
                    ON DUPLICATE KEY UPDATE attempt_id=attempt_participant_subject.attempt_id
                    """, parameters);
            var saved = jdbc.query(SELECT_SUBJECT + " FOR UPDATE", parameters,
                    (row, index) -> lookup(row)).get(0);
            return new GuestBindResult(requireSameGuest(saved, guest), false);
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private static GuestAttemptSubject requireSameGuest(AttemptSubjectLookup saved, GuestAttemptSubject guest) {
        if (!(saved instanceof AttemptSubjectLookup.GuestBound bound) || !bound.subject().equals(guest)) {
            throw new AttemptSubjectException(SUBJECT_CONFLICT);
        }
        return bound.subject();
    }

    @Override
    public AttemptSubjectLookup read(UUID attemptId) {
        if (attemptId == null) throw new AttemptSubjectException(INVALID_SUBJECT);
        try {
            var rows = jdbc.query(SELECT_SUBJECT, attemptParameter(attemptId), (row, index) -> lookup(row));
            return rows.isEmpty() ? new AttemptSubjectLookup.LegacyOrUnbound() : rows.get(0);
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private static int version(ResultSet row) throws SQLException {
        int version = row.getInt("schema_version");
        if (version != 1) throw new AttemptSubjectException(UNSUPPORTED_VERSION);
        return version;
    }

    private static AttemptSubjectLookup lookup(ResultSet row) throws SQLException {
        int version = version(row);
        if ("RETIRED_GUEST".equals(row.getString("subject_type"))) {
            throw new AttemptSubjectException(SUBJECT_UNAVAILABLE);
        }
        if ("CAPABILITY_GUEST".equals(row.getString("subject_type"))) {
            return new AttemptSubjectLookup.GuestBound(guest(row, version));
        }
        return new AttemptSubjectLookup.Bound(authenticated(row, version));
    }

    private static AttemptSubject authenticated(ResultSet row, int version) throws SQLException {
        if (!"AUTHENTICATED_USER".equals(row.getString("subject_type"))) throw new AttemptSubjectException(UNSUPPORTED_TYPE);
        return new AttemptSubject(uuid(row, "attempt_id"), version, AttemptSubject.Type.AUTHENTICATED_USER, uuid(row, "user_id"));
    }

    private static GuestAttemptSubject guest(ResultSet row, int version) throws SQLException {
        String family = row.getString("guest_resource_family");
        var expiry = row.getObject("guest_admission_expires_at", LocalDateTime.class);
        if (row.getBytes("user_id") != null || expiry == null
                || !("PRACTICE".equals(family) || "EXAM".equals(family))) {
            throw new AttemptSubjectException(INVALID_STORED_SUBJECT);
        }
        var resource = new Resource(Family.valueOf(family), uuid(row, "guest_resource_id"), uuid(row, "guest_publication_id"));
        return new GuestAttemptSubject(uuid(row, "attempt_id"), version, new Subject(uuid(row, "guest_subject_id")),
                uuid(row, "guest_entry_id"), resource, expiry.toInstant(ZoneOffset.UTC));
    }

    private static MapSqlParameterSource attemptParameter(UUID attemptId) {
        return new MapSqlParameterSource("attempt", privateId(attemptId));
    }

    private static PrivateSqlText privateId(UUID id) {
        return new PrivateSqlText(id.toString());
    }

    private static byte[] bytes(UUID value) {
        return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array();
    }

    private static UUID uuid(ResultSet row, String column) throws SQLException {
        byte[] value = row.getBytes(column);
        if (value == null || value.length != 16) throw new AttemptSubjectException(INVALID_STORED_SUBJECT);
        var buffer = ByteBuffer.wrap(value);
        return new UUID(buffer.getLong(), buffer.getLong());
    }
}
