package uk.gegc.quizmaker.features.live.infra.repository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.live.application.LiveRetentionService.*;
import uk.gegc.quizmaker.features.live.domain.repository.LiveEventRetentionRepository;
import uk.gegc.quizmaker.features.live.domain.repository.LiveEventRetentionRepository.Candidate;
import uk.gegc.quizmaker.features.live.domain.repository.LiveEventRetentionRepository.Position;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRetentionRepository;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

/** All destructive reads run under the existing exclusive session lock. */
@Repository
public class JdbcLiveRetentionRepository implements LiveRetentionRepository {
    private final JdbcTemplate sql;
    private final LiveEventRetentionRepository events;

    public JdbcLiveRetentionRepository(JdbcTemplate sql, LiveEventRetentionRepository events) {
        this.sql = sql;
        this.events = events;
    }

    @Override public List<Row> page(UUID session, Kind kind, UUID after, int limit) {
        return rows(session, kind, after, limit, false);
    }

    @Override public Optional<Row> lock(UUID session, Kind kind, UUID id) {
        return rows(session, kind, id, 1, true).stream().findFirst();
    }

    private List<Row> rows(UUID session, Kind kind, UUID key, int limit, boolean exact) {
        if (kind == Kind.ROUNDS) {
            if (exact ? !session.equals(key) : key != null) return List.of();
            return rounds(session);
        }
        String range = key == null ? "" : (exact ? " = UUID_TO_BIN(?)" : " > UUID_TO_BIN(?)");
        Object[] args = key == null ? new Object[]{session, limit} : new Object[]{session, key, limit};
        if (kind == Kind.MEMBER) return members(range, args);
        var result = query("""
                SELECT BIN_TO_UUID(e.event_id), e.round_version, e.queued_at,
                       SHA2(JSON_ARRAY(HEX(e.session_id), e.round_version, HEX(e.event_id),
                           e.format_version, e.queued_at, e.transport_accepted_at),256),
                       e.format_version=1 AND s.last_delivered_version >= e.round_version
                         AND (s.head_version IS NULL OR s.head_version>e.round_version)
                FROM live_round_outbox_events e
                LEFT JOIN live_round_outbox_streams s ON s.session_id=e.session_id
                WHERE e.session_id=UUID_TO_BIN(?) %s ORDER BY e.event_id LIMIT ?
                """.formatted(key == null ? "" : "AND e.event_id" + range),
                (r, i) -> new Row(new Source(kind, uuid(r,1), r.getLong(2), instant(r,3), r.getString(4)),
                        !r.getBoolean(5)), args);
        if (exact && !result.isEmpty()) {
            var candidate = event(session, result.get(0).source());
            if (!events.lockAcknowledgedStream(candidate) || !events.lockEvent(candidate))
                return List.of(new Row(result.get(0).source(), true));
        }
        return result;
    }

    // Page parents before reading children. A single oversized graph remains pending without
    // truncating a removal or preventing inspection of the following membership.
    private static final int MAX_DEPENDENCIES = 1024;
    private record Part(UUID id, long version, Instant at, String digest, boolean blocked) { }

    private List<Row> members(String range, Object[] args) {
        var parts = query("""
                SELECT BIN_TO_UUID(m.id), m.membership_version+1, m.admitted_at,
                       SHA2(JSON_ARRAY(HEX(m.session_id),HEX(m.participant_id),HEX(m.id),HEX(m.grant_id),
                         HEX(m.command_id),m.admitted_at,m.admitted_round_version,m.membership_version,
                         m.terminal_kind,HEX(m.terminal_command_id),HEX(m.terminal_actor_id),m.terminal_at,
                         m.terminal_round_version,g.expires_at,g.revoked_at,HEX(s.revision_id),s.standings_policy,
                         t.state_version,t.closed_at,HEX(r.id),r.command_hash,r.binding_hash,r.round_version,
                         r.round_number,r.received_at,r.response_digest,r.score_digest),256),
                       COALESCE(s.mode='INDIVIDUAL' AND s.config_version=1 AND t.phase='FINISHED'
                         AND t.event_version=1 AND m.membership_version IN (0,1) AND g.id IS NOT NULL
                         AND (r.id IS NULL OR r.settled)
                         AND NOT EXISTS(SELECT 1 FROM live_team_rosters WHERE session_id=m.session_id)
                         AND NOT EXISTS(SELECT 1 FROM live_standings_publications WHERE session_id=m.session_id),0)
                FROM (SELECT * FROM live_memberships WHERE session_id=UUID_TO_BIN(?) %s ORDER BY id LIMIT ?) m
                JOIN live_sessions s ON s.id=m.session_id
                LEFT JOIN live_join_grants g ON g.id=m.grant_id AND g.session_id=m.session_id
                     AND g.participant_id=m.participant_id
                LEFT JOIN live_round_transitions t ON t.session_id=m.session_id
                     AND t.state_version=(SELECT MAX(state_version) FROM live_round_transitions WHERE session_id=m.session_id)
                LEFT JOIN LATERAL (
                    SELECT a.id,a.command_hash,a.binding_hash,a.round_version,a.round_number,a.received_at,
                           SHA2(JSON_ARRAY(HEX(a.item_id),HEX(a.command_id),HEX(a.question_revision_id),
                             a.normalized_response),256) response_digest,
                           SHA2(JSON_ARRAY(b.algorithm_version,b.configuration_version,b.scoring_contract_id,
                             b.scoring_contract_version,b.earned_points,b.possible_points,b.full_window_us,b.tie_time_us),256) score_digest,
                           b.algorithm_version=1 AND b.configuration_version=1 AND w.response_id IS NULL
                             AND NOT EXISTS(SELECT 1 FROM live_standings_score_revisions WHERE response_id=a.id) settled
                    FROM live_round_responses a
                    LEFT JOIN live_round_scores b ON b.response_id=a.id
                    LEFT JOIN live_scoring_work w ON w.response_id=a.id
                    WHERE a.session_id=m.session_id AND a.membership_id=m.id
                    ORDER BY a.round_number LIMIT %d
                ) r ON TRUE
                ORDER BY m.id,r.round_number
                """.formatted(range.isEmpty() ? "" : "AND id" + range, MAX_DEPENDENCIES + 1),
                (r,i) -> new Part(uuid(r,1), r.getLong(2), instant(r,3), r.getString(4), !r.getBoolean(5)), args);
        var result = new ArrayList<Row>();
        for (int start = 0; start < parts.size();) {
            var first = parts.get(start);
            int end = start + 1;
            while (end < parts.size() && first.id().equals(parts.get(end).id())) end++;
            result.add(combine(Kind.MEMBER, first, parts.subList(start, end)));
            start = end;
        }
        return result;
    }

    private List<Row> rounds(UUID session) {
        // The session command receipt stays in place. Never remove rounds under another
        // participant, publication, team, live dispatcher or unresolved event.
        var parts = query("""
                SELECT t.state_version,t.closed_at,t.phase,
                       SHA2(JSON_ARRAY(HEX(t.session_id),HEX(t.revision_id),t.state_version,t.event_version,
                         HEX(t.command_id),t.operation,HEX(t.actor_id),t.audit_reason,t.phase,t.round_number,
                         HEX(t.item_id),t.item_position,t.opened_at,t.deadline,t.closed_at),256),
                       s.mode='INDIVIDUAL' AND s.config_version=1 AND t.event_version=1 AND s.recovery_deadline IS NULL
                         AND o.head_version IS NULL AND o.last_delivered_version>=t.state_version
                         AND NOT EXISTS(SELECT 1 FROM live_memberships WHERE session_id=s.id)
                         AND NOT EXISTS(SELECT 1 FROM live_join_grants WHERE session_id=s.id)
                         AND NOT EXISTS(SELECT 1 FROM live_team_rosters WHERE session_id=s.id)
                         AND NOT EXISTS(SELECT 1 FROM live_standings_publications WHERE session_id=s.id)
                         AND NOT EXISTS(SELECT 1 FROM live_round_outbox_events WHERE session_id=s.id)
                FROM live_sessions s JOIN live_round_transitions t ON t.session_id=s.id
                LEFT JOIN live_round_outbox_streams o ON o.session_id=s.id
                WHERE s.id=UUID_TO_BIN(?) ORDER BY t.state_version DESC LIMIT ?
                """, (r,i) -> new Part(session, r.getLong(1), r.getTimestamp(2) == null ? null : instant(r,2),
                        r.getString(4), !r.getBoolean(5) || i == 0 && !"FINISHED".equals(r.getString(3))),
                session, MAX_DEPENDENCIES + 1);
        return parts.isEmpty() ? List.of() : List.of(combine(Kind.ROUNDS, parts.get(0), parts));
    }

    private static Row combine(Kind kind, Part first, List<Part> parts) {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            for (Part part : parts) hash.update(part.digest().getBytes(StandardCharsets.US_ASCII));
            return new Row(new Source(kind, first.id(), first.version(), first.at(), HexFormat.of().formatHex(hash.digest())),
                    parts.size() > MAX_DEPENDENCIES || parts.stream().anyMatch(Part::blocked));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @Override public void retire(UUID session, Source source) {
        switch (source.kind()) {
            case EVENT -> events.deleteEvent(event(session, source));
            case MEMBER -> {
                var grant = query("SELECT BIN_TO_UUID(grant_id) FROM live_memberships WHERE session_id=UUID_TO_BIN(?) AND id=UUID_TO_BIN(?)",
                        (r,i) -> uuid(r,1), session, source.id()).get(0);
                int scores = update("""
                        DELETE s FROM live_round_scores s JOIN live_round_responses r ON r.id=s.response_id
                        WHERE r.session_id=UUID_TO_BIN(?) AND r.membership_id=UUID_TO_BIN(?)
                        """, session, source.id());
                if (scores != update("DELETE FROM live_round_responses WHERE session_id=UUID_TO_BIN(?) AND membership_id=UUID_TO_BIN(?)",
                        session, source.id())) throw new IllegalStateException();
                one("DELETE FROM live_memberships WHERE session_id=UUID_TO_BIN(?) AND id=UUID_TO_BIN(?)", session, source.id());
                one("DELETE FROM live_join_grants WHERE session_id=UUID_TO_BIN(?) AND id=UUID_TO_BIN(?)", session, grant);
            }
            case ROUNDS -> {
                one("DELETE FROM live_round_outbox_streams WHERE session_id=UUID_TO_BIN(?)", session);
                if (update("DELETE FROM live_round_transitions WHERE session_id=UUID_TO_BIN(?)", session)
                        != source.version() - 1) throw new IllegalStateException();
            }
        }
    }

    private static Candidate event(UUID session, Source source) {
        return new Candidate(new Position(time(source.at()), source.id()), session, source.version());
    }

    @Override public Optional<Change> receipt(UUID command) {
        return query("""
                SELECT BIN_TO_UUID(installation_id),BIN_TO_UUID(organization_id),BIN_TO_UUID(session_id),
                    BIN_TO_UUID(actor_id),policy_version,kind,BIN_TO_UUID(target_id),source_version,source_at,
                    LOWER(HEX(source_digest)),purpose,control_version,removed_at
                FROM live_retention_receipts WHERE command_id=UUID_TO_BIN(?)
                """, (r,i) -> {
            var scope = new Scope(uuid(r,1), uuid(r,2), uuid(r,3));
            var source = new Source(Kind.valueOf(r.getString(6)), uuid(r,7), r.getLong(8), instant(r,9), r.getString(10));
            var target = new Target(source, Purpose.valueOf(r.getString(11)), r.getLong(12));
            return new Change(new Command(command, scope, target), uuid(r,4), r.getInt(5), instant(r,13));
        }, command).stream().findFirst();
    }

    @Override public void record(Change change) {
        var command = change.command();
        var scope = command.scope();
        var source = command.target().source();
        one("""
                INSERT INTO live_retention_receipts (command_id,installation_id,organization_id,session_id,actor_id,
                  policy_version,kind,target_id,source_version,source_at,source_digest,purpose,control_version,removed_at)
                VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),?,?,UUID_TO_BIN(?),
                  ?,?,UNHEX(?),?,?,?)
                """, command.id(), scope.installationId(), scope.organizationId(), scope.sessionId(), change.actorId(),
                change.policyVersion(), source.kind().name(), source.id(), source.version(), time(source.at()),
                source.digest(), command.target().purpose().name(), command.target().controlVersion(), time(change.removedAt()));
    }

    @Override public Optional<Progress> progress(UUID session, UUID restore) {
        return query("""
                SELECT window_binding,step_number,verified FROM live_restore_progress
                WHERE session_id=UUID_TO_BIN(?) AND restore_id=UUID_TO_BIN(?)
                """, (r,i) -> new Progress(r.getString(1), r.getLong(2), r.getBoolean(3)), session, restore).stream().findFirst();
    }

    @Override public void save(UUID session, UUID restore, Progress progress) {
        update("""
                INSERT INTO live_restore_progress(session_id,restore_id,window_binding,step_number,verified)
                VALUES(UUID_TO_BIN(?),UUID_TO_BIN(?),?,?,?)
                ON DUPLICATE KEY UPDATE step_number=?, verified=?
                """, session, restore, progress.binding(), progress.position(), progress.verified(),
                progress.position(), progress.verified());
    }

    private void one(String statement, Object... args) {
        if (update(statement, args) != 1) throw new IllegalStateException();
    }
    private int update(String statement, Object... args) {
        return sql.update(statement, bindings(args));
    }
    private <T> List<T> query(String statement, RowMapper<T> mapper, Object... args) {
        return sql.query(statement, mapper, bindings(args));
    }
    private static Object[] bindings(Object[] args) {
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof UUID || args[i] instanceof String) args[i] = PrivateSqlText.of(args[i].toString());
        }
        return args;
    }
    private static UUID uuid(ResultSet row, int index) throws SQLException {
        String raw = row.getString(index);
        return raw == null ? null : UUID.fromString(raw);
    }
    private static LocalDateTime time(Instant at) { return LocalDateTime.ofInstant(at, ZoneOffset.UTC); }
    private static Instant instant(ResultSet r, int i) throws SQLException { return r.getObject(i, LocalDateTime.class).toInstant(ZoneOffset.UTC); }
}
