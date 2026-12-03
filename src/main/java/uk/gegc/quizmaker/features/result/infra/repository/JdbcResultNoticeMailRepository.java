package uk.gegc.quizmaker.features.result.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.Channel;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultEventException;

import static uk.gegc.quizmaker.features.result.domain.model.notification.ResultEventException.Reason.UNAVAILABLE;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.State;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeMailRepository;

import static uk.gegc.quizmaker.features.result.infra.repository.JdbcResultNoticeRepository.*;

@Repository
public class JdbcResultNoticeMailRepository implements ResultNoticeMailRepository {
    private static final String SELECT = """
            SELECT BIN_TO_UUID(id) mail_id,BIN_TO_UUID(event_id) event,BIN_TO_UUID(recipient_id) recipient,
                BIN_TO_UUID(target_id) target,BIN_TO_UUID(claim_id) claim,
                channel,event_at,source_version,state,next_due,retry_until,last_attempt_at,ended_at,suppressed
            FROM result_notice_mail
            """;
    private static final String HANDOFF_LOCK = """
            INSERT INTO result_notice_mail_handoff (recipient_id,channel)
            VALUES (UUID_TO_BIN(?),?) ON DUPLICATE KEY UPDATE channel=result_notice_mail_handoff.channel
            """;
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcResultNoticeMailRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override public Optional<ResultNoticeMail> find(UUID id) {
        return jdbc.query(SELECT + " WHERE id=UUID_TO_BIN(:id)", id(id), this::row).stream().findFirst();
    }

    @Override public Optional<ResultNoticeMail> latest(UUID user, Channel channel, UUID groupId) {
        return jdbc.query(SELECT + """
                WHERE recipient_id=UUID_TO_BIN(:user) AND channel=:channel AND target_id=UUID_TO_BIN(:group)
                ORDER BY source_version DESC,id DESC LIMIT 1
                """, Map.of("user", user.toString(), "channel", channel.name(), "group", groupId.toString()),
                this::row).stream().findFirst();
    }

    @Override public List<Due> due(Instant now, int limit) {
        return selectDue(new MapSqlParameterSource("now", time(now)).addValue("limit", limit), "");
    }

    @Override public List<Due> dueOutside(Instant now, int limit, Channel unavailable, List<UUID> visited) {
        var parameters = new MapSqlParameterSource("now", time(now)).addValue("limit", limit)
                .addValue("unavailable", unavailable.name());
        var filters = " AND channel<>:unavailable";
        if (!visited.isEmpty()) {
            parameters.addValue("visited", visited.stream().map(UUID::toString).toList());
            filters += " AND BIN_TO_UUID(id) NOT IN (:visited)";
        }
        return selectDue(parameters, filters);
    }

    private List<Due> selectDue(MapSqlParameterSource parameters, String filters) {
        return jdbc.query("""
                SELECT BIN_TO_UUID(id) mail_id,channel FROM (
                    (SELECT id,next_due,channel FROM result_notice_mail
                     WHERE state='PENDING' AND next_due<=:now%s ORDER BY next_due,id LIMIT :limit)
                    UNION ALL
                    (SELECT id,next_due,channel FROM result_notice_mail
                     WHERE state='CLAIMED' AND next_due<=:now%s ORDER BY next_due,id LIMIT :limit)
                ) candidates ORDER BY next_due,id LIMIT :limit
                """.formatted(filters, filters), parameters,
                (row, index) -> new Due(uuid(row, "mail_id"), Channel.valueOf(row.getString("channel"))));
    }

    @Override public void cancelChannel(UUID user, Channel channel, Instant at) {
        jdbc.update("""
                UPDATE result_notice_mail
                SET suppressed=true, next_due=CASE WHEN state='CLAIMED' THEN next_due ELSE NULL END,
                    ended_at=CASE WHEN state IN ('CLAIMED','SENDING','UNKNOWN') THEN NULL ELSE :at END,
                    state=CASE WHEN state IN ('CLAIMED','SENDING','UNKNOWN') THEN state ELSE 'CANCELLED' END
                WHERE recipient_id=UUID_TO_BIN(:user) AND channel=:channel
                    AND state IN ('PENDING','EXHAUSTED','CLAIMED','SENDING','UNKNOWN')
                """, Map.of("user", user.toString(), "channel", channel.name(), "at", time(at)));
    }

    @Override public Optional<Instant> enabledSince(UUID user, Channel channel) {
        return jdbc.query("SELECT " + column(channel) + " AS enabled FROM result_notice_preferences"
                        + " WHERE recipient_id=UUID_TO_BIN(:id)", id(user),
                row -> row.next() ? Optional.ofNullable(instant(row, "enabled")) : Optional.empty());
    }

    @Override public void setPreference(UUID user, Channel channel, Instant enabledAt) {
        jdbc.update("UPDATE result_notice_preferences SET " + column(channel) + "=:at WHERE recipient_id=UUID_TO_BIN(:id)",
                new MapSqlParameterSource("id", user.toString()).addValue("at", time(enabledAt)));
    }

    @Override public void lockHandoff(UUID user, Channel channel) {
        jdbc.getJdbcTemplate().update(HANDOFF_LOCK, user.toString(), channel.name());
    }

    @Override public <T> T withHandoffLock(UUID recipientId, Channel channel, Supplier<T> operation) {
        // Keep the coordination lease on its own connection across the committed handoff
        // decision and synchronous provider call. Domain transactions run independently.
        var dataSource = jdbc.getJdbcTemplate().getDataSource();
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (var gate = connection.prepareStatement(HANDOFF_LOCK)) {
                    gate.setString(1, recipientId.toString());
                    gate.setString(2, channel.name());
                    gate.executeUpdate();
                }
                T result = operation.get();
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException failure) {
                connection.rollback();
                throw failure;
            }
        } catch (SQLException failure) {
            throw new ResultEventException(UNAVAILABLE);
        }
    }

    @Override public void insert(ResultNoticeMail mail) {
        jdbc.update("""
                INSERT INTO result_notice_mail (id,event_id,recipient_id,target_id,channel,event_at,source_version,
                    state,next_due,retry_until,last_attempt_at,claim_id,ended_at,suppressed)
                VALUES (UUID_TO_BIN(:id),UUID_TO_BIN(:event),UUID_TO_BIN(:recipient),UUID_TO_BIN(:target),:channel,
                    :eventAt,:version,:state,:due,:deadline,:attempted,UUID_TO_BIN(:claim),:ended,:suppressed)
                """, parameters(mail));
    }

    @Override public void update(ResultNoticeMail mail) {
        jdbc.update("""
                UPDATE result_notice_mail SET event_id=UUID_TO_BIN(:event),event_at=:eventAt,source_version=:version,
                    state=:state,next_due=:due,retry_until=:deadline,last_attempt_at=:attempted,
                    claim_id=UUID_TO_BIN(:claim),ended_at=:ended,suppressed=:suppressed WHERE id=UUID_TO_BIN(:id)
                """, parameters(mail));
    }

    @Override public Optional<UUID> quizForNotice(UUID eventId, UUID recipientId) {
        return jdbc.query("""
                SELECT BIN_TO_UUID(quiz_id) quiz FROM result_notice
                WHERE event_id=UUID_TO_BIN(:id) AND recipient_id=UUID_TO_BIN(:user)
                """, Map.of("id", eventId.toString(), "user", recipientId.toString()),
                (row, index) -> uuid(row, "quiz")).stream().findFirst();
    }

    @Override public boolean operatorGranted(UUID operatorId, UUID quizId) {
        return !jdbc.queryForList("""
                SELECT 1 FROM result_notice_operator_quiz g
                JOIN users u ON u.user_id=g.operator_id
                JOIN user_roles ur ON ur.user_id=u.user_id
                JOIN role_permissions rp ON rp.role_id=ur.role_id
                JOIN permissions p ON p.permission_id=rp.permission_id
                WHERE g.operator_id=UUID_TO_BIN(:operator) AND g.quiz_id=UUID_TO_BIN(:quiz)
                    AND u.is_active AND NOT u.is_deleted AND p.permission_name='RESULT_NOTICE_MAIL_RETRY'
                LIMIT 1 FOR SHARE
                """, Map.of("operator", operatorId.toString(), "quiz", quizId.toString()), Integer.class).isEmpty();
    }

    @Override public Optional<UUID> manualActor(UUID mailId) {
        return jdbc.query("""
                SELECT BIN_TO_UUID(actor_id) actor FROM result_notice_manual_mail WHERE mail_id=UUID_TO_BIN(:id)
                """, id(mailId), (row, index) -> uuid(row, "actor")).stream().findFirst();
    }

    @Override public void recordManualAttempt(UUID mailId, UUID actorId, Instant now) {
        jdbc.update("""
                INSERT INTO result_notice_manual_mail (mail_id,actor_id,claimed_at)
                VALUES (UUID_TO_BIN(:id),UUID_TO_BIN(:actor),:claimed)
                """, Map.of("id", mailId.toString(), "actor", actorId.toString(), "claimed", time(now)));
    }

    @Override public void recordClaim(ResultNoticeMail claim, Instant at) {
        jdbc.update("""
                INSERT INTO result_notice_mail_attempt (claim_id,mail_id,claimed_at,outcome,event_id,source_version)
                VALUES (UUID_TO_BIN(:claim),UUID_TO_BIN(:mail),:at,'CLAIMED',UUID_TO_BIN(:event),:version)
                """, Map.of("claim", claim.claimId().toString(), "mail", claim.id().toString(), "at", time(at),
                "event", claim.eventId().toString(), "version", claim.sourceVersion()));
    }

    @Override public void recordHandoff(UUID claimId, Instant at) {
        int updated = jdbc.update("""
                UPDATE result_notice_mail_attempt SET handoff_at=:at,outcome='SENDING',outcome_at=:at
                WHERE claim_id=UUID_TO_BIN(:claim) AND outcome='CLAIMED'
                """, Map.of("claim", claimId.toString(), "at", time(at)));
        if (updated != 1) throw new ResultEventException(UNAVAILABLE);
    }

    @Override public void recordOutcome(UUID claimId, String outcome, Instant at) {
        int updated = jdbc.update("""
                UPDATE result_notice_mail_attempt SET outcome=:outcome,outcome_at=:at WHERE claim_id=UUID_TO_BIN(:claim)
                """, Map.of("claim", claimId.toString(), "outcome", outcome, "at", time(at)));
        if (updated != 1) throw new ResultEventException(UNAVAILABLE);
    }

    @Override public int clearAttemptsBefore(Instant cutoff, int limit) {
        return jdbc.update("""
                DELETE FROM result_notice_mail_attempt WHERE claim_id IN (
                    SELECT claim_id FROM (
                        SELECT a.claim_id FROM result_notice_mail m
                        JOIN result_notice_mail_attempt a ON a.mail_id=m.id
                        WHERE m.ended_at<=:cutoff
                        ORDER BY m.ended_at,m.id,a.claim_id LIMIT :limit
                    ) expired
                )
                """, Map.of("cutoff", time(cutoff), "limit", limit));
    }

    @Override public int clearDiagnosticsBefore(Instant cutoff, int limit) {
        return jdbc.update("""
                UPDATE result_notice_mail SET last_attempt_at=NULL,retry_until=NULL
                WHERE ended_at<=:cutoff AND (last_attempt_at IS NOT NULL OR retry_until IS NOT NULL)
                ORDER BY ended_at,id LIMIT :limit
                """, Map.of("cutoff", time(cutoff), "limit", limit));
    }

    private static String column(Channel channel) {
        return switch (channel) {
            case SCORE -> "score_enabled_at";
            case CERTIFICATE -> "certificate_enabled_at";
        };
    }

    private ResultNoticeMail row(ResultSet row, int ignored) throws SQLException {
        return new ResultNoticeMail(uuid(row, "mail_id"), uuid(row, "event"), uuid(row, "recipient"),
                uuid(row, "target"), Channel.valueOf(row.getString("channel")), instant(row, "event_at"),
                row.getLong("source_version"), State.valueOf(row.getString("state")), instant(row, "next_due"),
                instant(row, "retry_until"), instant(row, "last_attempt_at"), uuid(row, "claim"),
                instant(row, "ended_at"), row.getBoolean("suppressed"));
    }

    private static MapSqlParameterSource parameters(ResultNoticeMail mail) {
        return new MapSqlParameterSource("id", mail.id().toString())
                .addValue("event", mail.eventId().toString()).addValue("recipient", mail.recipientId().toString())
                .addValue("target", mail.groupId().toString()).addValue("channel", mail.channel().name())
                .addValue("eventAt", time(mail.eventAt())).addValue("version", mail.sourceVersion())
                .addValue("state", mail.state().name()).addValue("due", time(mail.nextDue()))
                .addValue("deadline", time(mail.retryUntil())).addValue("attempted", time(mail.lastAttemptAt()))
                .addValue("claim", mail.claimId() == null ? null : mail.claimId().toString())
                .addValue("ended", time(mail.endedAt())).addValue("suppressed", mail.suppressed());
    }
}
