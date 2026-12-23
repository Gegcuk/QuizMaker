package uk.gegc.quizmaker.features.result.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.result.application.ResultNoticeService.Notice;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNotificationEvent.Kind;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeRepository;

@Repository
public class JdbcResultNoticeRepository implements ResultNoticeRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcResultNoticeRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override public Optional<Recipient> firstReleaseRecipient(UUID resultId) {
        return jdbc.query("""
                SELECT BIN_TO_UUID(s.user_id) recipient, BIN_TO_UUID(r.attempt_id) attempt,
                       BIN_TO_UUID(q.quiz_id) quiz
                FROM attempt_automatic_result r
                JOIN attempt_participant_subject s ON s.attempt_id=r.attempt_id
                JOIN quiz_revisions q ON q.id=r.quiz_revision_id
                WHERE r.id=UUID_TO_BIN(:id) AND s.schema_version=1 AND s.subject_type='AUTHENTICATED_USER'
                """, id(resultId), (row, index) -> new Recipient(uuid(row, "recipient"),
                uuid(row, "attempt"), uuid(row, "quiz"))).stream().findFirst();
    }

    @Override public boolean processed(UUID eventId) {
        return !jdbc.queryForList("SELECT 1 FROM result_notice_receipt WHERE event_id=UUID_TO_BIN(:id)",
                id(eventId), Integer.class).isEmpty();
    }

    @Override public void lockRecipient(UUID userId) {
        jdbc.update("""
                INSERT INTO result_notice_preferences (recipient_id) VALUES (UUID_TO_BIN(:id))
                ON DUPLICATE KEY UPDATE recipient_id=recipient_id
                """, id(userId));
    }

    @Override public void saveNotice(Recipient recipient, Notice notice, UUID clarifiedEventId) {
        jdbc.update("""
                INSERT INTO result_notice (event_id,recipient_id,quiz_id,attempt_id,target_id,kind,occurred_at,clarifies_event_id)
                VALUES (UUID_TO_BIN(:id),UUID_TO_BIN(:user),UUID_TO_BIN(:quiz),UUID_TO_BIN(:attempt),
                        UUID_TO_BIN(:target),:kind,:occurred,UUID_TO_BIN(:clarifies))
                """, new MapSqlParameterSource("id", notice.eventId().toString()).addValue("user", recipient.userId().toString())
                .addValue("quiz", recipient.quizId().toString()).addValue("attempt", recipient.attemptId().toString())
                .addValue("target", notice.targetId().toString()).addValue("kind", notice.kind().name())
                .addValue("occurred", time(notice.occurredAt()))
                .addValue("clarifies", clarifiedEventId == null ? null : clarifiedEventId.toString()));
    }

    @Override public boolean hasClarification(UUID originalId, UUID recipientId, UUID certificateId) {
        return !jdbc.queryForList("""
                SELECT 1 FROM result_notice WHERE recipient_id=UUID_TO_BIN(:user)
                    AND clarifies_event_id=UUID_TO_BIN(:original) AND target_id=UUID_TO_BIN(:certificate)
                LIMIT 1
                """, Map.of("user", recipientId.toString(), "original", originalId.toString(),
                "certificate", certificateId.toString()), Integer.class).isEmpty();
    }

    @Override public void acknowledge(UUID eventId) {
        jdbc.update("INSERT INTO result_notice_receipt (event_id) VALUES (UUID_TO_BIN(:id))", id(eventId));
    }

    @Override public Optional<Notice> find(UUID eventId, UUID userId) {
        return jdbc.query("""
                SELECT BIN_TO_UUID(attempt_id) attempt, BIN_TO_UUID(target_id) target, kind, occurred_at, read_at
                FROM result_notice WHERE event_id=UUID_TO_BIN(:id) AND recipient_id=UUID_TO_BIN(:user)
                    AND NOT EXISTS (SELECT 1 FROM result_notice_suppression s WHERE s.recipient_id=UUID_TO_BIN(:user)
                        AND ((s.target_kind='RECIPIENT' AND s.target_id=UUID_TO_BIN(:user))
                            OR (s.target_kind='NOTICE' AND s.target_id=UUID_TO_BIN(:id))))
                """, own(eventId, userId), (row, index) -> new Notice(eventId, uuid(row, "attempt"),
                uuid(row, "target"), Kind.valueOf(row.getString("kind")), instant(row, "occurred_at"),
                instant(row, "read_at"))).stream().findFirst();
    }

    @Override public void markRead(UUID eventId, UUID userId, Instant readAt) {
        jdbc.update("""
                UPDATE result_notice SET read_at=:at
                WHERE event_id=UUID_TO_BIN(:id) AND recipient_id=UUID_TO_BIN(:user) AND read_at IS NULL
                    AND NOT EXISTS (SELECT 1 FROM result_notice_suppression s WHERE s.recipient_id=UUID_TO_BIN(:user)
                        AND ((s.target_kind='RECIPIENT' AND s.target_id=UUID_TO_BIN(:user))
                            OR (s.target_kind='NOTICE' AND s.target_id=UUID_TO_BIN(:id))))
                """, Map.of("id", eventId.toString(), "user", userId.toString(), "at", time(readAt)));
    }

    static Map<String, String> id(UUID id) { return Map.of("id", id.toString()); }
    static UUID uuid(ResultSet row, String column) throws SQLException {
        String id = row.getString(column);
        return id == null ? null : UUID.fromString(id);
    }
    static Instant instant(ResultSet row, String column) throws SQLException {
        LocalDateTime value = row.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
    static LocalDateTime time(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
    private static Map<String, String> own(UUID eventId, UUID userId) {
        return Map.of("id", eventId.toString(), "user", userId.toString());
    }
}
