package uk.gegc.quizmaker.features.result.infra.repository;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRestoreControl.DiagnosticSuccessor;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetention.*;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeRetentionRepository;

import static uk.gegc.quizmaker.features.result.infra.repository.JdbcResultNoticeMailRepository.CONSISTENT_COMPLETION;
import static uk.gegc.quizmaker.features.result.infra.repository.JdbcResultNoticeRepository.*;

@Repository
public class JdbcResultNoticeRetentionRepository implements ResultNoticeRetentionRepository {
    private static final String TERMINAL = """
            m.ended_at IS NOT NULL AND m.claim_id IS NULL AND %s
            AND m.state IN ('ACCEPTED','PERMANENT_FAILURE','INVALID_CONTENT','EXHAUSTED','CANCELLED','MANUAL_FAILED')
            """.formatted(CONSISTENT_COMPLETION);
    private static final String RESOLVED_CLAIM = """
            a.outcome IN ('ACCEPTED','TEMPORARY_FAILURE','PERMANENT_FAILURE','INVALID_CONTENT',
                          'CANCELLED','EXHAUSTED','MANUAL_FAILED')
            """;
    private static final String SUPPRESSION_JOINS = """
            LEFT JOIN result_notice_suppression recipient_suppression
                ON recipient_suppression.target_kind='RECIPIENT' AND recipient_suppression.target_id=m.recipient_id
            LEFT JOIN result_notice_suppression notice_suppression
                ON notice_suppression.target_kind='NOTICE' AND notice_suppression.target_id=m.event_id
                AND notice_suppression.recipient_id=m.recipient_id
            """;
    private static final String SUPPRESSED = """
            (recipient_suppression.target_id IS NOT NULL OR notice_suppression.target_id IS NOT NULL)
            """;
    private static final String SUPPRESSED_AT = """
            COALESCE(LEAST(recipient_suppression.erased_at,notice_suppression.erased_at),
                recipient_suppression.erased_at,notice_suppression.erased_at)
            """;
    private static final String CURRENT_RESERVATION = """
            a.claim_id=m.claim_id AND a.mail_id=m.id AND a.event_id=m.event_id
            AND a.source_version=m.source_version AND a.handoff_at IS NULL
            """;
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcResultNoticeRetentionRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override public void lockScope(UUID recipient) {
        jdbc.update("""
                INSERT INTO result_notice_retention_scope VALUES (UUID_TO_BIN(:id))
                ON DUPLICATE KEY UPDATE recipient_id=recipient_id
                """, id(recipient));
    }

    @Override public boolean hasAccount(UUID recipient) {
        return exists("SELECT EXISTS(SELECT 1 FROM users WHERE user_id=UUID_TO_BIN(:id))",
                new MapSqlParameterSource("id", recipient.toString()));
    }

    @Override public List<Candidate> scan(UUID recipient, UUID after, int limit) {
        var parameters = new MapSqlParameterSource("recipient", recipient.toString()).addValue("limit", limit);
        if (after != null) parameters.addValue("after", after.toString());
        return jdbc.query("""
                SELECT BIN_TO_UUID(m.id) delivery, BIN_TO_UUID(m.event_id) event, m.source_version, m.ended_at,
                       (""" + TERMINAL + """
                       ) terminal, (m.last_attempt_at IS NOT NULL OR m.retry_until IS NOT NULL) has_detail,
                       BIN_TO_UUID(a.claim_id) claim, (""" + RESOLVED_CLAIM + """
                       ) resolved
                FROM (
                    SELECT id,event_id,source_version,ended_at,claim_id,state,last_attempt_at,retry_until
                    FROM result_notice_mail
                    WHERE recipient_id=UUID_TO_BIN(:recipient)
                """ + (after == null ? "" : " AND id>UUID_TO_BIN(:after)") + """
                    ORDER BY id LIMIT :limit
                ) m LEFT JOIN result_notice_mail_attempt a ON a.claim_id=(
                    SELECT claim_id FROM result_notice_mail_attempt
                    WHERE mail_id=m.id ORDER BY claimed_at,claim_id LIMIT 1
                )
                ORDER BY m.id
                """, parameters, (row, index) -> {
            UUID delivery = uuid(row, "delivery");
            UUID claim = uuid(row, "claim");
            Target target = null;
            if (row.getBoolean("terminal")) {
                if (claim != null && row.getBoolean("resolved")) {
                    target = new Target(Kind.CLAIM_DETAIL, claim, delivery, row.getLong("source_version"),
                            instant(row, "ended_at"));
                } else if (claim == null && row.getBoolean("has_detail")) {
                    target = new Target(Kind.MAIL_DETAIL, delivery, uuid(row, "event"),
                            row.getLong("source_version"), instant(row, "ended_at"));
                }
            }
            return new Candidate(delivery, target);
        });
    }

    @Override public boolean matches(Command command) {
        Target target = command.target();
        String sql = switch (target.kind()) {
            case CLAIM_DETAIL -> """
                    SELECT 1 FROM result_notice_mail_attempt a JOIN result_notice_mail m ON m.id=a.mail_id
                    WHERE a.claim_id=UUID_TO_BIN(:id) AND m.id=UUID_TO_BIN(:reference)
                    AND m.recipient_id=UUID_TO_BIN(:recipient) AND m.source_version=:version AND m.ended_at=:at
                    AND """ + " " + TERMINAL + " AND " + RESOLVED_CLAIM;
            case MAIL_DETAIL -> """
                    SELECT 1 FROM result_notice_mail m
                    WHERE m.id=UUID_TO_BIN(:id) AND m.event_id=UUID_TO_BIN(:reference)
                    AND m.recipient_id=UUID_TO_BIN(:recipient) AND m.source_version=:version AND m.ended_at=:at
                    AND (m.last_attempt_at IS NOT NULL OR m.retry_until IS NOT NULL)
                    AND NOT EXISTS (SELECT 1 FROM result_notice_mail_attempt a WHERE a.mail_id=m.id)
                    AND """ + " " + TERMINAL;
            case NOTICE -> """
                    SELECT 1 FROM result_notice n
                    WHERE n.event_id=UUID_TO_BIN(:id) AND n.recipient_id=UUID_TO_BIN(:recipient)
                    AND n.target_id=UUID_TO_BIN(:reference) AND n.occurred_at=:at
                    AND n.kind IN ('RESULT_OPENED','TOTAL_SCORE_CHANGED','CERTIFICATE_REVOKED','CERTIFICATE_REASON_CLARIFIED')
                    """;
            case RECIPIENT -> "SELECT 1 WHERE UUID_TO_BIN(:id)=UUID_TO_BIN(:recipient)";
        };
        return (target.diagnostic() || !exactSuppression(command))
                && exists("SELECT EXISTS(" + sql + ")", parameters(command));
    }

    @Override public boolean absent(Command command) {
        String lookup = switch (command.target().kind()) {
            case CLAIM_DETAIL -> "SELECT 1 FROM result_notice_mail_attempt WHERE claim_id=UUID_TO_BIN(:id)";
            case MAIL_DETAIL -> """
                    SELECT 1 FROM result_notice_mail WHERE id=UUID_TO_BIN(:id)
                        AND (last_attempt_at IS NOT NULL OR retry_until IS NOT NULL)
                    """;
            case NOTICE -> "SELECT 1 FROM result_notice WHERE event_id=UUID_TO_BIN(:id)";
            case RECIPIENT -> "SELECT 1 FROM users WHERE user_id=UUID_TO_BIN(:id)";
        };
        return (command.target().diagnostic() || !exactSuppression(command))
                && !exists("SELECT EXISTS(" + lookup + ")", parameters(command));
    }

    @Override public ReplayDelivery replayDelivery(Command command) {
        boolean claim = command.target().kind() == Kind.CLAIM_DETAIL;
        String delivery = claim ? ":reference" : ":id";
        String eventMatch = claim ? "" : " AND m.event_id=UUID_TO_BIN(:reference)";
        return jdbc.query("""
                SELECT CASE WHEN m.state='EXHAUSTED' AND NOT EXISTS (
                            SELECT 1 FROM result_notice_manual_mail manual WHERE manual.mail_id=m.id)
                        THEN 'NEEDS_MANUAL_RETRY_RECONCILIATION' ELSE 'CLOSED' END AS readiness
                FROM result_notice_mail m
                WHERE m.id=UUID_TO_BIN(%s) AND m.recipient_id=UUID_TO_BIN(:recipient)
                    AND m.source_version=:version AND m.ended_at=:at %s AND %s
                """.formatted(delivery, eventMatch, TERMINAL), parameters(command), rows ->
                rows.next() ? ReplayDelivery.valueOf(rows.getString("readiness")) : ReplayDelivery.UNRESOLVED);
    }

    @Override public boolean closeSuppressedReplayDelivery(Command command) {
        // A V215 checkpoint could already have passed a recipient suppression after just
        // its first page. Finish an exact dependent delivery using that committed marker.
        var target = command.target();
        boolean claim = target.kind() == Kind.CLAIM_DETAIL;
        UUID delivery = claim ? target.reference() : target.id();
        String eventMatch = claim ? "" : " AND m.event_id=UUID_TO_BIN(:reference)";
        boolean matches = exists("""
                SELECT EXISTS(SELECT 1 FROM result_notice_mail m
                    %s
                    WHERE m.id=UUID_TO_BIN(:delivery) AND m.recipient_id=UUID_TO_BIN(:recipient)
                        AND m.source_version=:version AND m.ended_at IS NULL %s
                        AND m.state IN ('PENDING','CLAIMED') AND %s = :at)
                """.formatted(SUPPRESSION_JOINS, eventMatch, SUPPRESSED_AT),
                parameters(command).addValue("delivery", delivery.toString()));
        return matches && cancelSuppressed(command.scope().recipient(), List.of(delivery)) == 1;
    }

    @Override public boolean eraseHistoricalDiagnostic(Change change, DiagnosticSuccessor successor) {
        var command = change.command();
        var target = command.target();
        boolean claim = target.kind() == Kind.CLAIM_DETAIL;
        if (!claim && (!successor.eventId().equals(target.reference())
                || (successor.lastAttemptAt() != null && !successor.lastAttemptAt().isAfter(change.erasedAt()))
                || (successor.retryUntil() != null && !successor.retryUntil().isAfter(change.erasedAt())))) {
            return false;
        }
        UUID delivery = claim ? target.reference() : target.id();
        var parameters = parameters(command).addValue("delivery", delivery.toString())
                .addValue("event", successor.eventId().toString()).addValue("state", successor.state().name())
                .addValue("ended", time(successor.endedAt())).addValue("attempted", time(successor.lastAttemptAt()))
                .addValue("deadline", time(successor.retryUntil())).addValue("suppressed", successor.suppressed())
                .addValue("manualUsed", successor.manualRetryUsed());
        String currentBinding = """
                m.id=UUID_TO_BIN(:delivery) AND m.event_id=UUID_TO_BIN(:event)
                AND m.recipient_id=UUID_TO_BIN(:recipient) AND m.source_version=:version
                AND m.ended_at=:ended AND m.state=:state AND m.suppressed=:suppressed AND m.next_due IS NULL
                AND m.last_attempt_at<=>:attempted AND m.retry_until<=>:deadline
                AND EXISTS (SELECT 1 FROM result_notice_manual_mail manual WHERE manual.mail_id=m.id)=:manualUsed
                """ + " AND " + TERMINAL;
        if (!exists("SELECT EXISTS(SELECT 1 FROM result_notice_mail m WHERE " + currentBinding + ")", parameters)) {
            return false;
        }
        // The matched successor already carries the post-erasure mail timestamps. Only the
        // immutable claim identity can still have a historical row alongside newer diagnostics.
        if (!claim) return true;
        return jdbc.update("""
                DELETE a FROM result_notice_mail_attempt a JOIN result_notice_mail m ON m.id=a.mail_id
                WHERE a.claim_id=UUID_TO_BIN(:id) AND a.claimed_at<=:at AND a.outcome_at<=:at
                AND
                """ + RESOLVED_CLAIM + " AND " + currentBinding, parameters) == 1 || absent(command);
    }

    @Override public Optional<UUID> deliveryForNotice(UUID recipient, UUID eventId) {
        return jdbc.query("""
                SELECT BIN_TO_UUID(id) delivery FROM result_notice_mail
                WHERE event_id=UUID_TO_BIN(:event) AND recipient_id=UUID_TO_BIN(:recipient)
                """, Map.of("event", eventId.toString(), "recipient", recipient.toString()),
                (row, index) -> uuid(row, "delivery")).stream().findFirst();
    }

    @Override public List<UUID> deliveryPage(UUID recipient, UUID after, int limit) {
        var parameters = new MapSqlParameterSource("recipient", recipient.toString()).addValue("limit", limit);
        if (after != null) parameters.addValue("after", after.toString());
        return jdbc.query("""
                SELECT BIN_TO_UUID(id) delivery FROM result_notice_mail
                WHERE recipient_id=UUID_TO_BIN(:recipient)
                """ + (after == null ? "" : " AND id>UUID_TO_BIN(:after)") + """
                ORDER BY id LIMIT :limit
                """, parameters, (row, index) -> uuid(row, "delivery"));
    }

    @Override public int cancelSuppressed(UUID recipient, List<UUID> deliveries) {
        if (deliveries.isEmpty()) return 0;
        var parameters = new MapSqlParameterSource("recipient", recipient.toString());
        String ids = binaryKeys("delivery", deliveries, parameters);
        String withinPage = "m.recipient_id=UUID_TO_BIN(:recipient) AND m.id IN (" + ids + ") AND " + SUPPRESSED;
        // Resolve only reservations known to be before handoff. Legacy or uncertain claims
        // remain available for reconciliation and never become eligible for a fresh send.
        jdbc.update("""
                UPDATE result_notice_mail m
                JOIN result_notice_mail_attempt a ON %s
                %s
                SET a.outcome='CANCELLED',a.outcome_at=%s
                WHERE %s AND m.state='CLAIMED' AND a.outcome='CLAIMED'
                """.formatted(CURRENT_RESERVATION, SUPPRESSION_JOINS, SUPPRESSED_AT, withinPage), parameters);
        return jdbc.update("""
                UPDATE result_notice_mail m
                LEFT JOIN result_notice_mail_attempt a ON %s
                %s
                SET m.state='CANCELLED',m.suppressed=TRUE,m.next_due=NULL,m.claim_id=NULL,
                    m.ended_at=COALESCE(m.ended_at,%s),m.queue_deferred_at=NULL,m.queue_turn=0
                WHERE %s AND ((m.state IN ('PENDING','EXHAUSTED') AND m.claim_id IS NULL)
                    OR (m.state='CLAIMED' AND a.outcome='CANCELLED'))
                """.formatted(CURRENT_RESERVATION, SUPPRESSION_JOINS, SUPPRESSED_AT, withinPage), parameters);
    }

    @Override public void erase(Change change) {
        var command = change.command();
        var parameters = parameters(command).addValue("erased", time(change.erasedAt()));
        switch (command.target().kind()) {
            case CLAIM_DETAIL -> jdbc.update("""
                    DELETE a FROM result_notice_mail_attempt a JOIN result_notice_mail m ON m.id=a.mail_id
                    WHERE a.claim_id=UUID_TO_BIN(:id) AND m.id=UUID_TO_BIN(:reference)
                        AND m.recipient_id=UUID_TO_BIN(:recipient) AND m.source_version=:version AND m.ended_at=:at
                        AND %s
                    """.formatted(CONSISTENT_COMPLETION), parameters);
            case MAIL_DETAIL -> jdbc.update("""
                    UPDATE result_notice_mail m SET last_attempt_at=NULL,retry_until=NULL
                    WHERE m.id=UUID_TO_BIN(:id) AND m.event_id=UUID_TO_BIN(:reference)
                        AND m.recipient_id=UUID_TO_BIN(:recipient) AND m.source_version=:version AND m.ended_at=:at
                        AND %s
                    """.formatted(CONSISTENT_COMPLETION), parameters);
            case NOTICE, RECIPIENT -> {
                jdbc.update("""
                        INSERT INTO result_notice_suppression (target_kind,target_id,recipient_id,erased_at)
                        VALUES (:kind,UUID_TO_BIN(:id),UUID_TO_BIN(:recipient),:erased)
                        """, parameters);
                if (command.target().kind() == Kind.NOTICE) {
                    jdbc.update("""
                            UPDATE result_notice SET read_at=NULL
                            WHERE event_id=UUID_TO_BIN(:id) AND recipient_id=UUID_TO_BIN(:recipient)
                                AND target_id=UUID_TO_BIN(:reference) AND occurred_at=:at
                            """, parameters);
                }
            }
        }
    }

    @Override public boolean suppressed(UUID recipient, UUID eventId) {
        return exists("""
                SELECT EXISTS(SELECT 1 FROM result_notice_suppression
                    WHERE (target_kind='RECIPIENT' AND target_id=UUID_TO_BIN(:recipient))
                       OR (target_kind='NOTICE' AND target_id=UUID_TO_BIN(:event) AND recipient_id=UUID_TO_BIN(:recipient)))
                """, new MapSqlParameterSource("recipient", recipient.toString())
                .addValue("event", eventId == null ? null : eventId.toString()));
    }

    private boolean exactSuppression(Command command) {
        return exists("""
                SELECT EXISTS(SELECT 1 FROM result_notice_suppression
                    WHERE target_kind=:kind AND target_id=UUID_TO_BIN(:id))
                """, parameters(command));
    }

    @Override public Optional<Change> change(UUID commandId) {
        return jdbc.query("""
                SELECT BIN_TO_UUID(installation_id) installation, BIN_TO_UUID(organization_id) organization,
                       BIN_TO_UUID(recipient_id) recipient, target_kind, BIN_TO_UUID(target_id) target_id,
                       BIN_TO_UUID(target_reference) target_ref, target_version, target_at, erased_at
                FROM result_notice_erasure WHERE command_id=UUID_TO_BIN(:id)
                """, id(commandId), (row, index) -> new Change(new Command(commandId,
                    new Scope(uuid(row, "installation"), uuid(row, "organization"), uuid(row, "recipient")),
                    new Target(Kind.valueOf(row.getString("target_kind")), uuid(row, "target_id"),
                        uuid(row, "target_ref"), row.getLong("target_version"), instant(row, "target_at"))),
                    instant(row, "erased_at"))).stream().findFirst();
    }

    @Override public void record(Change change) {
        var command = change.command();
        var scope = command.scope();
        jdbc.update("""
                INSERT INTO result_notice_erasure (command_id,installation_id,organization_id,recipient_id,
                    target_kind,target_id,target_reference,target_version,target_at,erased_at)
                VALUES (UUID_TO_BIN(:command),UUID_TO_BIN(:installation),UUID_TO_BIN(:organization),UUID_TO_BIN(:recipient),
                        :kind,UUID_TO_BIN(:id),UUID_TO_BIN(:reference),:version,:at,:erased)
                """, parameters(command).addValue("command", command.id().toString())
                .addValue("installation", scope.installation().toString())
                .addValue("organization", scope.organization() == null ? null : scope.organization().toString())
                .addValue("erased", time(change.erasedAt())));
    }

    @Override public Map<UUID, Checkpoint> checkpoints(List<UUID> restoreIds) {
        if (restoreIds.isEmpty()) return Map.of();
        var parameters = new MapSqlParameterSource();
        var keys = binaryKeys("restore", restoreIds, parameters);
        return jdbc.query("""
                SELECT BIN_TO_UUID(restore_id) restore_id,window_binding,applied_position,
                       BIN_TO_UUID(cancellation_command) cancellation_command,BIN_TO_UUID(after_delivery) after_delivery
                FROM result_notice_restore_checkpoint WHERE restore_id IN (
                """ + keys + ")", parameters, rows -> {
            var checkpoints = new HashMap<UUID, Checkpoint>();
            while (rows.next()) {
                checkpoints.put(uuid(rows, "restore_id"), new Checkpoint(rows.getString("window_binding"),
                        rows.getLong("applied_position"), uuid(rows, "cancellation_command"), uuid(rows, "after_delivery")));
            }
            return checkpoints;
        });
    }

    @Override public void saveCheckpoint(UUID restoreId, Optional<Checkpoint> previous, Checkpoint checkpoint) {
        var parameters = new MapSqlParameterSource("id", restoreId.toString())
                .addValue("binding", checkpoint.binding()).addValue("position", checkpoint.position())
                .addValue("command", Objects.toString(checkpoint.cancellationCommand(), null))
                .addValue("delivery", Objects.toString(checkpoint.afterDelivery(), null));
        if (previous.isEmpty()) {
            jdbc.update("""
                    INSERT INTO result_notice_restore_checkpoint
                        (restore_id,window_binding,applied_position,cancellation_command,after_delivery)
                    VALUES (UUID_TO_BIN(:id),:binding,:position,UUID_TO_BIN(:command),UUID_TO_BIN(:delivery))
                    """, parameters);
            return;
        }

        var prior = previous.orElseThrow();
        int updated = jdbc.update("""
                UPDATE result_notice_restore_checkpoint
                SET applied_position=:position,cancellation_command=UUID_TO_BIN(:command),after_delivery=UUID_TO_BIN(:delivery)
                WHERE restore_id=UUID_TO_BIN(:id) AND window_binding=:binding AND applied_position=:priorPosition
                    AND cancellation_command<=>UUID_TO_BIN(:priorCommand) AND after_delivery<=>UUID_TO_BIN(:priorDelivery)
                """, parameters.addValue("priorPosition", prior.position())
                .addValue("priorCommand", Objects.toString(prior.cancellationCommand(), null))
                .addValue("priorDelivery", Objects.toString(prior.afterDelivery(), null)));
        if (updated != 1) throw new IllegalStateException("Notification recovery checkpoint changed");
    }

    private static String binaryKeys(String prefix, List<UUID> ids, MapSqlParameterSource parameters) {
        return IntStream.range(0, ids.size()).mapToObj(index -> {
            String key = prefix + index;
            parameters.addValue(key, ids.get(index).toString());
            return "UUID_TO_BIN(:" + key + ")";
        }).collect(Collectors.joining(","));
    }

    private boolean exists(String sql, MapSqlParameterSource parameters) {
        return Boolean.TRUE.equals(jdbc.queryForObject(sql, parameters, Boolean.class));
    }

    private static MapSqlParameterSource parameters(Command command) {
        var target = command.target();
        return new MapSqlParameterSource("id", target.id().toString()).addValue("kind", target.kind().name())
                .addValue("recipient", command.scope().recipient().toString()).addValue("reference", target.reference().toString())
                .addValue("version", target.version()).addValue("at", time(target.at()));
    }
}
