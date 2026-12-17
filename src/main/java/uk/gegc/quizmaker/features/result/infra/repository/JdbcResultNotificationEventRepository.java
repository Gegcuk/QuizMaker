package uk.gegc.quizmaker.features.result.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;
import uk.gegc.quizmaker.features.result.domain.model.ResultRelease;
import uk.gegc.quizmaker.features.result.domain.model.disclosure.ResultDisclosure.Category;
import uk.gegc.quizmaker.features.result.domain.model.notification.*;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfiguration;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfiguration.Trigger;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfigurationException;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNotificationEventRepository;
import uk.gegc.quizmaker.features.result.infra.release.ReleaseConfigurationFormat;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import static uk.gegc.quizmaker.features.result.domain.model.notification.ResultNotificationEvent.*;
import static uk.gegc.quizmaker.features.result.domain.model.notification.ResultEventException.*;
import static uk.gegc.quizmaker.features.result.domain.model.notification.ResultEventException.Reason.*;
import static uk.gegc.quizmaker.features.result.infra.repository.JdbcResultReleaseRepository.RELEASE_TRACE_MATCHES;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcResultNotificationEventRepository implements ResultNotificationEventRepository {
    private final NamedParameterJdbcTemplate jdbc;
    private final ReleaseConfigurationFormat configurationFormat = new ReleaseConfigurationFormat();
    private static final String MODE_TAG = """
            CASE BINARY n.release_mode WHEN 'IMMEDIATE' THEN 'immediate' WHEN 'MANUAL' THEN 'manual'
                WHEN 'SCHEDULED' THEN 'scheduled' ELSE 'unknown' END
            """;
    private static final String EVIDENCE_COLUMNS = """
            , m.release_id IS NULL AND receipt.result_id IS NULL AND s.event_id IS NULL AS immediate_source
            , m.result_id=a.id AND s.event_id IS NULL
                AND p.schema_version=1 AND p.scope_kind='ORGANIZATION' AND p.organization_id IS NOT NULL
                AND p.quiz_revision_id=a.quiz_revision_id AS manual_source
            , s.event_id=r.id AND m.release_id IS NULL AND receipt.result_id IS NULL
                AND s.submission_id=a.submission_id AND s.schema_version=1
                AND s.work_state='RELEASED' AND r.released_at>=s.due_at AS scheduled_source
            , c.canonical_configuration, c.configuration_hash, s.due_at,
            """ + RELEASE_TRACE_MATCHES + " AS trace_matches\n";
    private static final String EVIDENCE_JOINS = """
            LEFT JOIN attempt_automatic_result a ON a.id=r.result_id
            LEFT JOIN attempt_trace_event t ON t.event_id=r.id
            LEFT JOIN attempt_trace_stream t2 ON t2.attempt_id=a.attempt_id
            LEFT JOIN attempt_manual_release_receipt m ON m.release_id=r.id
            LEFT JOIN attempt_manual_release_receipt receipt ON receipt.result_id=a.id
            LEFT JOIN attempt_scheduled_release s ON s.result_id=a.id
            LEFT JOIN attempt_assignment_start_binding b ON b.attempt_id=a.attempt_id AND b.assignment_version_id=m.assignment_version_id
            LEFT JOIN assignment_versions p ON p.assignment_id=b.assignment_id AND p.id=b.assignment_version_id
            LEFT JOIN quiz_revisions q ON q.id=a.quiz_revision_id
            LEFT JOIN result_release_configurations c ON c.id=COALESCE(m.configuration_id,s.configuration_id)
                AND c.configuration_hash=COALESCE(m.configuration_hash,s.configuration_hash)
                AND c.revision_id=a.quiz_revision_id AND c.quiz_id=q.quiz_id
            """;
    private static final String SELECT = """
            SELECT n.schema_version,n.event_kind,n.source_kind,n.source_version,n.occurred_at,n.category_mask,n.release_mode,
                BIN_TO_UUID(n.id) event_id,BIN_TO_UUID(n.source_id) source_id,BIN_TO_UUID(n.target_id) target_id,
                r.id=n.source_id AND r.id=n.id AND r.result_id=n.target_id AND r.schema_version=n.source_version
                    AND r.released_at=n.occurred_at AS consistent
            """ + EVIDENCE_COLUMNS + """
            FROM attempt_result_notification_event n LEFT JOIN attempt_result_release r ON r.id=n.source_id
            """ + EVIDENCE_JOINS;
    public JdbcResultNotificationEventRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }
    @Override public void insert(ResultNotificationEvent event) {
        try {
            require(event != null, INVALID_INPUT);
            require(event.kind() == Kind.RESULT_OPENED && event.source().kind() == SourceKind.RESULT_RELEASE
                    && event.source().version() == 1 && event.categories().contains(Category.TOTAL_SCORE), UNSUPPORTED);
            int changed = jdbc.update("""
                    INSERT INTO attempt_result_notification_event
                        (id,schema_version,event_kind,source_kind,source_id,source_version,target_id,occurred_at,category_mask)
                    SELECT r.id,1,'RESULT_OPENED','RESULT_RELEASE',r.id,r.schema_version,r.result_id,r.released_at,:mask
                    FROM attempt_result_release r WHERE r.id=UUID_TO_BIN(:id) AND r.result_id=UUID_TO_BIN(:target)
                        AND r.schema_version=:version AND r.released_at=:at
                        AND NOT EXISTS (SELECT 1 FROM attempt_scheduled_release s WHERE s.result_id=r.result_id)
                        AND NOT EXISTS (SELECT 1 FROM attempt_manual_release_receipt m WHERE m.result_id=r.result_id)
                    """, new MapSqlParameterSource("id", event.id().toString()).addValue("target", event.targetId().toString())
                    .addValue("version", event.source().version()).addValue("at", LocalDateTime.ofInstant(event.occurredAt(), ZoneOffset.UTC))
                    .addValue("mask", mask(event.categories())));
            require(changed == 1, CORRUPT);
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }
    @Override public void insertFormal(ResultRelease release, Trigger trigger) {
        require(release != null && (trigger == Trigger.MANUAL || trigger == Trigger.SCHEDULED), INVALID_INPUT);
        var parameters = new MapSqlParameterSource("id", release.id().toString())
                .addValue("target", release.resultId().toString()).addValue("version", release.version())
                .addValue("at", LocalDateTime.ofInstant(release.releasedAt(), ZoneOffset.UTC));
        try {
            var rule = jdbc.query("SELECT r.id" + EVIDENCE_COLUMNS + "FROM attempt_result_release r\n" + EVIDENCE_JOINS + """
                    WHERE r.id=UUID_TO_BIN(:id) AND r.result_id=UUID_TO_BIN(:target)
                        AND r.schema_version=:version AND r.released_at=:at
                    """, parameters, (row, index) -> formalRule(row, trigger)).stream().findFirst()
                    .orElseThrow(() -> new ResultEventException(CORRUPT));
            var event = ResultNotificationEvents.formalFirstRelease(release, trigger, rule);
            int changed = jdbc.update("""
                    INSERT INTO attempt_result_notification_event
                        (id,schema_version,event_kind,source_kind,source_id,source_version,target_id,occurred_at,category_mask,release_mode)
                    VALUES (UUID_TO_BIN(:id),1,'RESULT_OPENED','RESULT_RELEASE',UUID_TO_BIN(:id),:version,UUID_TO_BIN(:target),:at,:mask,:mode)
                    """, parameters.addValue("mask", mask(event.categories())).addValue("mode", trigger.name()));
            require(changed == 1, CORRUPT);
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }
    @Override public Optional<Opening> find(UUID id) {
        try {
            require(id != null, INVALID_INPUT);
            return jdbc.query(SELECT + " WHERE n.id=UUID_TO_BIN(:id)", Map.of("id", id.toString()), this::row).stream().findFirst();
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }
    @Override public List<ResultNotificationEvent> scan(UUID after, int limit) {
        try {
            return jdbc.query(SELECT + pageClause(after), pageParameters(after, limit), (r, i) -> row(r, i).event());
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }
    @Override public List<Candidate> scanCandidates(UUID after, int limit) {
        try {
            return jdbc.query("SELECT BIN_TO_UUID(n.id) id," + MODE_TAG + " AS mode_tag\n"
                            + "FROM attempt_result_notification_event n" + pageClause(after), pageParameters(after, limit),
                    (row, index) -> new Candidate(UUID.fromString(row.getString("id")), row.getString("mode_tag")));
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }
    @Override public List<Pending> pending() {
        try {
            return jdbc.query("SELECT " + MODE_TAG + " AS mode_tag,COUNT(*) pending_count\n" + """
                    FROM attempt_result_notification_event n
                    LEFT JOIN result_notice_receipt receipt ON receipt.event_id=n.id
                    WHERE receipt.event_id IS NULL GROUP BY mode_tag
                    """, (row, index) -> new Pending(row.getString("mode_tag"), row.getLong("pending_count")));
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    private static String pageClause(UUID after) {
        return (after == null ? "" : " WHERE n.id>UUID_TO_BIN(:after)") + " ORDER BY n.id LIMIT :limit";
    }
    private static MapSqlParameterSource pageParameters(UUID after, int limit) {
        require(limit >= 1 && limit <= 501, INVALID_INPUT);
        var parameters = new MapSqlParameterSource("limit", limit);
        if (after != null) parameters.addValue("after", after.toString());
        return parameters;
    }
    private Opening row(ResultSet row, int index) throws SQLException {
        try {
            require(row.getBoolean("consistent") && row.getBoolean("trace_matches"), CORRUPT);
            int bits = row.getInt("category_mask");
            var categories = switch (bits) {
                case 0 -> Set.<Category>of();
                case 1 -> Set.of(Category.TOTAL_SCORE);
                case 2 -> Set.of(Category.PASS_FAIL);
                case 3 -> Set.of(Category.TOTAL_SCORE, Category.PASS_FAIL);
                default -> throw new ResultEventException(CORRUPT);
            };
            var event = new ResultNotificationEvent(row.getInt("schema_version"), Kind.valueOf(row.getString("event_kind")),
                    new Source(SourceKind.valueOf(row.getString("source_kind")), UUID.fromString(row.getString("source_id")), row.getLong("source_version")),
                    UUID.fromString(row.getString("target_id")), null, row.getObject("occurred_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                    categories);
            require(event.kind() == Kind.RESULT_OPENED && event.id().toString().equals(row.getString("event_id")), CORRUPT);
            var trigger = Trigger.valueOf(row.getString("release_mode"));
            if (trigger == Trigger.IMMEDIATE) {
                require(row.getBoolean("immediate_source") && categories.contains(Category.TOTAL_SCORE), CORRUPT);
            } else {
                var release = new ResultRelease(event.id(), Math.toIntExact(event.source().version()), event.targetId(),
                        event.occurredAt(), trigger == Trigger.MANUAL);
                require(event.equals(ResultNotificationEvents.formalFirstRelease(release, trigger, formalRule(row, trigger))), CORRUPT);
            }
            return new Opening(event, trigger.name().toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException | NullPointerException failure) { throw new ResultEventException(CORRUPT); }
    }
    private ReleaseConfiguration formalRule(ResultSet row, Trigger trigger) throws SQLException {
        require(row.getBoolean(trigger == Trigger.MANUAL ? "manual_source" : "scheduled_source")
                && row.getBoolean("trace_matches"), CORRUPT);
        try {
            var rule = configurationFormat.decode(row.getString("canonical_configuration"), row.getString("configuration_hash"));
            if (trigger == Trigger.SCHEDULED) {
                require(rule.schedule() != null && rule.schedule().instant().equals(
                        row.getObject("due_at", LocalDateTime.class).toInstant(ZoneOffset.UTC)), CORRUPT);
            }
            return rule;
        } catch (ReleaseConfigurationException failure) {
            throw new ResultEventException(CORRUPT);
        }
    }
    private static int mask(Set<Category> categories) {
        return (categories.contains(Category.TOTAL_SCORE) ? 1 : 0) | (categories.contains(Category.PASS_FAIL) ? 2 : 0);
    }
}
