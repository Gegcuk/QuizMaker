package uk.gegc.quizmaker.features.result.infra.repository;

import java.sql.Connection;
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
    static final String CONSISTENT_COMPLETION = "(m.last_attempt_at IS NULL OR m.last_attempt_at<=m.ended_at)";
    private static final int MYSQL_LOCK_NOWAIT = 3572;
    private static final String SELECT = """
            SELECT BIN_TO_UUID(m.id) mail_id,BIN_TO_UUID(m.event_id) event,BIN_TO_UUID(m.recipient_id) recipient,
                BIN_TO_UUID(m.target_id) target,BIN_TO_UUID(m.claim_id) claim,
                m.channel,m.event_at,m.source_version,m.state,m.next_due,m.retry_until,m.last_attempt_at,m.ended_at,m.suppressed
            FROM result_notice_mail m
            """;
    private static final String UNSUPPRESSED = """
            NOT EXISTS (SELECT 1 FROM result_notice_suppression s
                WHERE s.target_kind='RECIPIENT' AND s.target_id=m.recipient_id)
            AND NOT EXISTS (SELECT 1 FROM result_notice_suppression s
                WHERE s.target_kind='NOTICE' AND s.target_id=m.event_id AND s.recipient_id=m.recipient_id)
            """;
    private static final String HANDOFF_LOCK = """
            INSERT INTO result_notice_mail_handoff (recipient_id,channel)
            VALUES (UUID_TO_BIN(?),?) ON DUPLICATE KEY UPDATE channel=result_notice_mail_handoff.channel
            """;
    private static final String TRY_HANDOFF_LOCK = """
            SELECT 1 FROM result_notice_mail_handoff
            WHERE recipient_id=UUID_TO_BIN(?) AND channel=? FOR UPDATE NOWAIT
            """;
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcResultNoticeMailRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override public Optional<ResultNoticeMail> find(UUID id) {
        return jdbc.query(SELECT + " WHERE id=UUID_TO_BIN(:id)", id(id), this::row).stream().findFirst();
    }

    @Override public Optional<ResultNoticeMail> tryLockDelivery(UUID id) {
        return jdbc.query(SELECT + """
                JOIN result_notice_preferences p ON p.recipient_id=m.recipient_id
                WHERE m.id=UUID_TO_BIN(:id) FOR UPDATE OF m,p SKIP LOCKED
                """, id(id), this::row).stream().findFirst();
    }

    @Override public Optional<ResultNoticeMail> latest(UUID user, Channel channel, UUID groupId) {
        return jdbc.query(SELECT + """
                WHERE recipient_id=UUID_TO_BIN(:user) AND channel=:channel AND target_id=UUID_TO_BIN(:group)
                ORDER BY source_version DESC,id DESC LIMIT 1
                """, Map.of("user", user.toString(), "channel", channel.name(), "group", groupId.toString()),
                this::row).stream().findFirst();
    }

    @Override public List<Due> due(Instant now, int limit, List<UUID> visited) {
        var parameters = new MapSqlParameterSource("now", time(now)).addValue("limit", limit);
        var filter = "";
        if (!visited.isEmpty()) {
            parameters.addValue("visited", visited.stream().map(UUID::toString).toList());
            filter = " AND BIN_TO_UUID(m.id) NOT IN (:visited)";
        }
        // Read in due-index order, skipping an opt-out or active handoff. This probe releases
        // its locks at page commit. Dispatch checks them again.
        // A skipped gate in a LEFT JOIN looks missing. Only a genuinely absent gate can
        // proceed without that lock, for compatibility with deliveries before V152.
        var availableGate = """
                (h.recipient_id IS NOT NULL OR NOT EXISTS (
                    SELECT 1 FROM result_notice_mail_handoff existing
                    WHERE existing.recipient_id=m.recipient_id AND existing.channel=m.channel
                ))
                """;
        return jdbc.query("""
                SELECT BIN_TO_UUID(id) mail_id,BIN_TO_UUID(event_id) event_id,next_due,queue_turn FROM (
                    (SELECT m.id,m.event_id,m.next_due,m.queue_turn,m.queue_order_at
                     FROM result_notice_mail m FORCE INDEX (ix_result_notice_mail_queue_due)
                     STRAIGHT_JOIN result_notice_preferences p ON p.recipient_id=m.recipient_id
                     LEFT JOIN result_notice_mail_handoff h ON h.recipient_id=m.recipient_id AND h.channel=m.channel
                     WHERE m.state='PENDING' AND m.queue_order_at<=:now AND %s AND %s%s
                     ORDER BY m.queue_order_at,m.queue_turn,m.id LIMIT :limit FOR UPDATE OF m,p,h SKIP LOCKED)
                    UNION ALL
                    (SELECT m.id,m.event_id,m.next_due,m.queue_turn,m.queue_order_at
                     FROM result_notice_mail m FORCE INDEX (ix_result_notice_mail_queue_due)
                     STRAIGHT_JOIN result_notice_preferences p ON p.recipient_id=m.recipient_id
                     LEFT JOIN result_notice_mail_handoff h ON h.recipient_id=m.recipient_id AND h.channel=m.channel
                     WHERE m.state='CLAIMED' AND m.queue_order_at<=:now AND %s AND %s%s
                     ORDER BY m.queue_order_at,m.queue_turn,m.id LIMIT :limit FOR UPDATE OF m,p,h SKIP LOCKED)
                ) candidates ORDER BY queue_order_at,queue_turn,id LIMIT :limit
                """.formatted(availableGate, UNSUPPRESSED, filter, availableGate, UNSUPPRESSED, filter), parameters, (row, index) ->
                new Due(uuid(row, "mail_id"), uuid(row, "event_id"), instant(row, "next_due"), row.getLong("queue_turn")));
    }

    @Override public void yieldPosition(Due candidate, Instant at) {
        // The sequence and position commit together. Concurrent failures at the same clock tick
        // still move to distinct positions, and a stale sweep cannot move a changed delivery.
        var parameters = new MapSqlParameterSource("id", candidate.id().toString())
                .addValue("event", candidate.eventId().toString()).addValue("due", time(candidate.nextDue()))
                .addValue("turn", candidate.turn()).addValue("at", time(at));
        var current = jdbc.queryForList("""
                SELECT 1 FROM result_notice_mail
                WHERE id=UUID_TO_BIN(:id) AND event_id=UUID_TO_BIN(:event) AND next_due=:due
                    AND queue_turn=:turn AND state IN ('PENDING','CLAIMED')
                FOR UPDATE NOWAIT
                """, parameters, Integer.class);
        if (current.isEmpty()) return;
        int updated = jdbc.getJdbcTemplate().update("""
                UPDATE result_notice_mail_queue_sequence SET last_turn=last_turn+1 WHERE id=1
                """);
        if (updated != 1) throw new ResultEventException(UNAVAILABLE);
        jdbc.update("""
                UPDATE result_notice_mail m JOIN result_notice_mail_queue_sequence s ON s.id=1
                SET m.queue_deferred_at=:at,m.queue_turn=s.last_turn
                WHERE m.id=UUID_TO_BIN(:id)
                """, parameters);
    }

    @Override public Optional<Instant> oldestDue(Channel channel, Instant now) {
        return jdbc.query("""
                SELECT MIN(next_due) AS oldest FROM (
                    (SELECT next_due FROM result_notice_mail m FORCE INDEX (ix_result_notice_mail_channel_due)
                     WHERE channel=:channel AND state='PENDING' AND next_due<=:now AND %s ORDER BY next_due LIMIT 1)
                    UNION ALL
                    (SELECT next_due FROM result_notice_mail m FORCE INDEX (ix_result_notice_mail_channel_due)
                     WHERE channel=:channel AND state='CLAIMED' AND next_due<=:now AND %s ORDER BY next_due LIMIT 1)
                ) candidates
                """.formatted(UNSUPPRESSED, UNSUPPRESSED), Map.of("channel", channel.name(), "now", time(now)),
                row -> row.next() ? Optional.ofNullable(instant(row, "oldest")) : Optional.empty());
    }

    @Override public void cancelChannel(UUID user, Channel channel, Instant at) {
        jdbc.update("""
                UPDATE result_notice_mail
                SET suppressed=true, queue_deferred_at=IF(state='CLAIMED',queue_deferred_at,NULL),
                    queue_turn=IF(state='CLAIMED',queue_turn,0),
                    next_due=CASE WHEN state='CLAIMED' THEN next_due ELSE NULL END,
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
        return handoff(recipientId, channel, operation, false).orElseThrow(() -> new ResultEventException(UNAVAILABLE));
    }

    @Override public <T> Optional<T> tryWithHandoffLock(UUID recipientId, Channel channel, Supplier<T> operation) {
        return handoff(recipientId, channel, operation, true);
    }

    private <T> Optional<T> handoff(UUID recipientId, Channel channel, Supplier<T> operation, boolean skipLocked) {
        // Keep the coordination lease on its own connection across the committed handoff
        // decision and synchronous provider call. Domain transactions run independently.
        var dataSource = jdbc.getJdbcTemplate().getDataSource();
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try {
                    lockHandoff(connection, recipientId, channel, skipLocked);
                } catch (SQLException failure) {
                    if (!skipLocked || failure.getErrorCode() != MYSQL_LOCK_NOWAIT) throw failure;
                    connection.rollback();
                    return Optional.empty();
                }
                T result = operation.get();
                connection.commit();
                return Optional.of(result);
            } catch (SQLException | RuntimeException failure) {
                connection.rollback();
                throw failure;
            }
        } catch (SQLException failure) {
            throw new ResultEventException(UNAVAILABLE);
        }
    }

    private static void lockHandoff(Connection connection, UUID recipient, Channel channel, boolean skipLocked)
            throws SQLException {
        if (skipLocked) {
            try (var gate = connection.prepareStatement(TRY_HANDOFF_LOCK)) {
                gate.setString(1, recipient.toString());
                gate.setString(2, channel.name());
                try (var rows = gate.executeQuery()) {
                    if (rows.next()) return;
                }
            }
        }
        // Older deliveries may predate the coordination table.
        try (var gate = connection.prepareStatement(HANDOFF_LOCK)) {
            gate.setString(1, recipient.toString());
            gate.setString(2, channel.name());
            gate.executeUpdate();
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
        // Preserve the position when taking a reservation. A new event, retry or terminal
        // transition drops it. Compare against the stored event and schedule before changing them.
        var sameSchedule = "event_id=UUID_TO_BIN(:event) AND next_due<=>:due AND :state IN ('PENDING','CLAIMED')";
        jdbc.update("""
                UPDATE result_notice_mail SET queue_deferred_at=IF(%s,queue_deferred_at,NULL),
                    queue_turn=IF(%s,queue_turn,0),event_id=UUID_TO_BIN(:event),event_at=:eventAt,source_version=:version,
                    state=:state,next_due=:due,retry_until=:deadline,last_attempt_at=:attempted,
                    claim_id=UUID_TO_BIN(:claim),ended_at=:ended,suppressed=:suppressed WHERE id=UUID_TO_BIN(:id)
                """.formatted(sameSchedule, sameSchedule), parameters(mail));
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
                        WHERE m.ended_at<=:cutoff AND %s
                        ORDER BY m.ended_at,m.id,a.claim_id LIMIT :limit
                    ) expired
                )
                """.formatted(CONSISTENT_COMPLETION), Map.of("cutoff", time(cutoff), "limit", limit));
    }

    @Override public int clearDiagnosticsBefore(Instant cutoff, int limit) {
        return jdbc.update("""
                UPDATE result_notice_mail m SET last_attempt_at=NULL,retry_until=NULL
                WHERE m.ended_at<=:cutoff AND %s AND (m.last_attempt_at IS NOT NULL OR m.retry_until IS NOT NULL)
                ORDER BY m.ended_at,m.id LIMIT :limit
                """.formatted(CONSISTENT_COMPLETION), Map.of("cutoff", time(cutoff), "limit", limit));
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
