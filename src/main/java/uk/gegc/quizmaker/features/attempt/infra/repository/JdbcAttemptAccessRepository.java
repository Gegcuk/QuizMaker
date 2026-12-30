package uk.gegc.quizmaker.features.attempt.infra.repository;

import org.springframework.dao.DataAccessException;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.SqlValue;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Scope;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.ScopeKind;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Binding;
import uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.activity.ActivityContract.Kind;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Family;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Grant;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Resource;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Target;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.LifecycleState;
import uk.gegc.quizmaker.features.attempt.domain.repository.AttemptAccessRepository;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.access.AttemptAccessException.Reason.DENIED;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcAttemptAccessRepository implements AttemptAccessRepository {
    private static final String SECTION_FORM = """
            r.schema_version IN (2,3) AND EXISTS (SELECT 1 FROM attempt_form_structure fs
              WHERE fs.form_id=f.id AND fs.revision_id=r.id)
            """;
    private static final String SCENARIO_BINDING = """
            (b.scenario_participant_id IS NOT NULL OR BINARY v.preset_id='ASSIGNED_SCENARIO') assigned_scenario,
            (b.scenario_participant_id=UUID_TO_BIN(:user) AND r.schema_version=4 AND l.activity_kind='GRADED'
              AND v.schema_version=1 AND BINARY v.status='PUBLISHED' AND v.content_schema_version=4
              AND v.quiz_revision_id=r.id AND v.policy_schema_version=1 AND BINARY v.preset_id='ASSIGNED_SCENARIO'
              AND v.preset_version=1 AND v.audience_schema_version=1 AND BINARY v.audience_kind='ROSTER'
              AND JSON_CONTAINS(v.audience_members, JSON_QUOTE(:user))) valid_scenario_binding
            """;
    private enum FormKind { FLAT, BRANCH, SECTION, NAVIGATION }
    private record AccessRow(Evidence evidence, String expectedPreset, boolean verifyPreset) { }
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcAttemptAccessRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override public Optional<Evidence> lockEvidence(UUID attemptId, UUID trustedUserId) {
        return lockEvidence(attemptId, trustedUserId, Kind.GRADED, FormKind.FLAT);
    }

    @Override public Optional<Evidence> lockUngradedEvidence(UUID attemptId, UUID trustedUserId) {
        return lockEvidence(attemptId, trustedUserId, Kind.UNGRADED, FormKind.FLAT);
    }

    @Override public Optional<Evidence> lockBranchEvidence(UUID attemptId, UUID trustedUserId) {
        return lockEvidence(attemptId, trustedUserId, Kind.GRADED, FormKind.BRANCH);
    }

    @Override public Optional<Evidence> lockSectionEvidence(UUID attemptId, UUID trustedUserId) {
        return lockEvidence(attemptId, trustedUserId, Kind.GRADED, FormKind.SECTION);
    }

    @Override public Optional<Evidence> lockNavigationEvidence(UUID attemptId, UUID trustedUserId) {
        return lockEvidence(attemptId, trustedUserId, Kind.GRADED, FormKind.NAVIGATION);
    }

    @Override
    public Optional<Target> guestTarget(UUID attemptId, GuestAccess.Scope scope) {
        // A foreign or missing attempt must not contend on the underlying attempt or result row.
        try {
            return jdbc.query("""
                    SELECT g.guest_resource_family, BIN_TO_UUID(g.guest_resource_id) resource_id,
                        BIN_TO_UUID(g.guest_publication_id) publication_id,
                        BIN_TO_UUID(CASE WHEN :scope='EXECUTE' THEN g.attempt_id ELSE ar.id END) target_id
                    FROM attempt_participant_subject g
                    LEFT JOIN attempt_automatic_result ar ON :scope IN ('RESULT','REVIEW') AND ar.attempt_id=g.attempt_id
                    WHERE g.attempt_id=UUID_TO_BIN(:attempt) AND g.schema_version=1
                      AND BINARY g.subject_type='CAPABILITY_GUEST'
                      AND (:scope='EXECUTE' OR ar.id IS NOT NULL)
                    """, Map.of("scope", scope.name(), "attempt", privateId(attemptId)), (row, index) ->
                    new Target(new Resource(Family.valueOf(row.getString("guest_resource_family")),
                            id(row, "resource_id"), id(row, "publication_id")), scope, id(row, "target_id")))
                    .stream().findFirst();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override
    public Optional<Evidence> lockGuestEvidence(UUID attemptId, Grant grant, boolean command) {
        var target = grant.target();
        var resource = target.resource();
        var parameters = Map.of("attempt", privateId(attemptId), "guest", privateId(grant.subject().id()),
                "entry", privateId(grant.entryId()),
                "family", resource.family().name(), "resource", privateId(resource.id()),
                "publication", privateId(resource.publication()), "scope", target.scope().name(),
                "target", privateId(target.id()));
        try {
            return jdbc.query("""
                    SELECT BIN_TO_UUID(r.quiz_id) quiz_id, BIN_TO_UUID(r.owner_id) owner_id,
                        BIN_TO_UUID(r.id) revision_id, BIN_TO_UUID(f.id) form_id, BIN_TO_UUID(p.id) policy_id,
                        l.lifecycle_version, l.row_version, l.execution_state, l.answer_collection_state,
                        l.created_at, l.updated_at, l.started_at, l.submitted_at
                    FROM attempt_participant_subject g
                    JOIN attempt_lifecycle_state l ON l.attempt_id=g.attempt_id
                    JOIN attempt_trace_stream s ON s.attempt_id=l.attempt_id
                    JOIN attempt_form f ON f.id=s.form_id
                    JOIN quiz_revisions r ON r.id=f.quiz_revision_id
                    JOIN attempt_policy_snapshot p ON p.id=s.policy_snapshot_id AND p.quiz_revision_id=r.id
                    LEFT JOIN assignment_versions v ON :family='EXAM' AND v.id=g.guest_publication_id
                    WHERE g.attempt_id=UUID_TO_BIN(:attempt) AND g.schema_version=1
                      AND BINARY g.subject_type='CAPABILITY_GUEST' AND g.guest_subject_id=UUID_TO_BIN(:guest)
                      AND g.guest_entry_id=UUID_TO_BIN(:entry)
                      AND BINARY g.guest_resource_family=:family AND g.guest_resource_id=UUID_TO_BIN(:resource)
                      AND g.guest_publication_id=UUID_TO_BIN(:publication)
                      AND BINARY l.activity_kind='GRADED' AND l.lifecycle_version=1 AND l.row_version>=1
                      AND l.started_at IS NOT NULL AND s.schema_version=1 AND s.last_sequence>=2
                      AND f.schema_version=1 AND r.schema_version=1 AND p.schema_version=1
                      AND p.resolver_version=1 AND p.canonical_version IN (1,2) AND BINARY p.hash_algorithm='SHA-256'
                      AND JSON_EXTRACT(p.canonical_json,'$.preset.version')=1
                      AND ((:family='PRACTICE' AND r.quiz_id=g.guest_resource_id AND r.id=g.guest_publication_id
                             AND BINARY JSON_UNQUOTE(JSON_EXTRACT(p.canonical_json,'$.preset.id'))='FREE_PRACTICE')
                        OR (:family='EXAM' AND v.assignment_id=g.guest_resource_id AND v.quiz_revision_id=r.id
                             AND v.schema_version=1 AND BINARY v.status='PUBLISHED'
                             AND v.content_schema_version=1 AND v.policy_schema_version=1 AND v.preset_version=1
                             AND BINARY v.preset_id='FORMAL_EXAM'
                             AND BINARY JSON_UNQUOTE(JSON_EXTRACT(p.canonical_json,'$.preset.id'))='FORMAL_EXAM'))
                      AND ((:scope='EXECUTE' AND g.attempt_id=UUID_TO_BIN(:target))
                        OR (:scope IN ('RESULT','REVIEW') AND BINARY l.execution_state='SUBMITTED' AND EXISTS (
                             SELECT 1 FROM attempt_automatic_result ar
                             WHERE ar.id=UUID_TO_BIN(:target) AND ar.attempt_id=l.attempt_id AND ar.form_id=f.id
                               AND ar.schema_version=1 AND BINARY ar.scoring_contract='binary-result/v1'
                               AND ar.policy_snapshot_id=p.id AND ar.quiz_revision_id=r.id AND ar.policy_hash=p.policy_hash)))
                    """ + (command ? " FOR UPDATE OF g, l" : " FOR SHARE OF g, l"), parameters,
                    (row, index) -> new Evidence(id(row, "quiz_id"), id(row, "owner_id"),
                            id(row, "revision_id"), id(row, "form_id"), id(row, "policy_id"),
                            lifecycle(row, attemptId))).stream().findFirst();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        } catch (IllegalArgumentException failure) {
            throw new AttemptAccessException(DENIED);
        }
    }

    private Optional<Evidence> lockEvidence(UUID attemptId, UUID trustedUserId, Kind activityKind, FormKind formKind) {
        try {
            var parameters = Map.of("attempt", PrivateSqlText.of(attemptId.toString()),
                    "user", PrivateSqlText.of(trustedUserId.toString()),
                    "kind", activityKind.name());
            // Check the own binding before touching other roots. A joined locking read, or a primary-key
            // lookup followed by a user filter, can wait on a foreign row and disclose it via lock timeout.
            // Use the unique (user, attempt) key to lock an existing own binding without a gap.
            // FOR SHARE keeps this a current read even in an older caller REPEATABLE_READ snapshot.
            var bound = jdbc.query("""
                    SELECT 1 FROM attempt_participant_subject FORCE INDEX (ix_attempt_subject_user)
                    WHERE user_id=UUID_TO_BIN(:user) AND attempt_id=UUID_TO_BIN(:attempt)
                      AND schema_version=1 AND CAST(subject_type AS BINARY)='AUTHENTICATED_USER'
                    FOR SHARE
                    """, parameters, (row, index) -> true);
            if (bound.isEmpty()) return Optional.empty();

            // The participant binding is now locked through transaction completion. Return only bounded metadata.
            // SQL reduces the captured selection mode to a boolean before returning the row. The kind
            // is on the lifecycle row. Use its primary key even if the kind filter denies,
            // so the locking read does not visit a missing (attempt, kind) index entry.
            return jdbc.query("""
                    SELECT BIN_TO_UUID(r.quiz_id) quiz_id, BIN_TO_UUID(r.owner_id) owner_id,
                      BIN_TO_UUID(r.id) revision_id, BIN_TO_UUID(f.id) form_id,
                      BIN_TO_UUID(p.id) policy_id, r.schema_version AS revision_version, l.*,
                      BIN_TO_UUID(b.assignment_id) assignment_id, BIN_TO_UUID(v.id) assignment_version_id,
                      v.version assignment_version, BIN_TO_UUID(v.owner_id) assignment_owner_id,
                      v.scope_kind, BIN_TO_UUID(v.organization_id) organization_id,
                      (b.formal_participant_id IS NOT NULL OR BINARY v.preset_id='FORMAL_EXAM') formal,
                      (practice.user_id=UUID_TO_BIN(:user) AND practice.revision_id=r.id
                        AND practice.schema_version=1) practice_start,
                      (b.formal_participant_id=UUID_TO_BIN(:user) AND r.schema_version=1 AND l.activity_kind='GRADED'
                        AND v.schema_version=1 AND BINARY v.status='PUBLISHED' AND v.content_schema_version=1
                        AND v.quiz_revision_id=r.id AND v.policy_schema_version=1
                        AND BINARY v.preset_id='FORMAL_EXAM' AND v.preset_version=1
                        AND v.audience_schema_version=1 AND BINARY v.audience_kind='ROSTER'
                        AND JSON_CONTAINS(v.audience_members, JSON_QUOTE(:user))) valid_formal_binding,
                      %s, %s, (%s) stratified
                    FROM attempt_lifecycle_state l FORCE INDEX (PRIMARY)
                    JOIN attempt_trace_stream s ON s.attempt_id=l.attempt_id
                    JOIN attempt_form f ON f.id=s.form_id
                    JOIN attempt_policy_snapshot p ON p.id=s.policy_snapshot_id AND p.quiz_revision_id=f.quiz_revision_id
                    JOIN quiz_revisions r ON r.id=f.quiz_revision_id
                    LEFT JOIN attempt_assignment_start_binding b ON b.attempt_id=l.attempt_id
                    LEFT JOIN assignment_versions v ON v.assignment_id=b.assignment_id AND v.id=b.assignment_version_id
                    LEFT JOIN attempt_start_binding practice ON practice.attempt_id=l.attempt_id
                    WHERE l.attempt_id=UUID_TO_BIN(:attempt)
                      AND l.activity_kind=:kind
                      AND s.schema_version=1 AND s.last_sequence>=2 AND f.schema_version=1
                      AND p.schema_version=1 AND p.resolver_version=1 AND p.canonical_version IN (1,2)
                      AND CAST(p.hash_algorithm AS BINARY)='SHA-256' AND %s
                      AND l.lifecycle_version=1 AND l.row_version>=1 AND l.started_at IS NOT NULL
                    FOR SHARE
                    """.formatted(formKind == FormKind.BRANCH ? SCENARIO_BINDING
                    : "(BINARY v.preset_id='ASSIGNED_SCENARIO') assigned_scenario, FALSE valid_scenario_binding",
                    // The immutable bound notice is read through a subquery without a locking clause.
                    // A participant writer holding the lifecycle row must never wait for a first-start notice lock.
                    activityKind == Kind.UNGRADED ? """
                        (BINARY v.preset_id='ASSIGNED_COMPLETION_ACTIVITY'
                          OR EXISTS (SELECT 1 FROM attempt_assigned_activity_notice n WHERE n.attempt_id=l.attempt_id)) assigned_activity,
                        (BINARY v.preset_id='ASSIGNED_COMPLETION_ACTIVITY' AND BINARY v.status='PUBLISHED'
                          AND v.quiz_revision_id=r.id AND v.content_schema_version=1 AND v.schema_version=1
                          AND v.policy_schema_version=1 AND v.preset_version=1 AND v.audience_schema_version=1
                          AND BINARY v.audience_kind='ROSTER' AND JSON_CONTAINS(v.audience_members, JSON_QUOTE(:user))
                          AND EXISTS (SELECT 1 FROM attempt_assigned_activity_notice n
                            JOIN attempt_assigned_activity_entrant e ON e.attempt_id=n.attempt_id
                              AND e.assignment_version_id=n.assignment_version_id AND e.participant_id=n.participant_id
                            JOIN quiz_activity_publications q ON q.id=v.completion_activity_id
                            WHERE n.attempt_id=l.attempt_id AND n.participant_id=UUID_TO_BIN(:user)
                              AND n.assignment_version_id=v.id AND q.quiz_revision_id=r.id AND q.quiz_id=r.quiz_id
                              AND q.policy_version=1 AND q.notice_version=1)) valid_activity
                        """ : "(BINARY v.preset_id='ASSIGNED_COMPLETION_ACTIVITY') assigned_activity, FALSE valid_activity",
                    JdbcStratifiedSelection.STRATIFIED_POLICY, switch (formKind) {
                case FLAT -> "r.schema_version=1";
                case BRANCH -> """
                        r.schema_version=4 AND EXISTS (SELECT 1 FROM attempt_branch_path bp
                          WHERE bp.attempt_id=l.attempt_id AND bp.form_id=f.id AND bp.quiz_revision_id=r.id AND bp.policy_snapshot_id=p.id)
                        """;
                case SECTION -> SECTION_FORM;
                case NAVIGATION -> "(r.schema_version=1 OR (" + SECTION_FORM + "))";
            }), parameters, (row, index) -> {
                try {
                    var lifecycle = lifecycle(row, attemptId);
                    String assignmentPreset = assignmentPreset(row);
                    var assignment = assignmentPreset == null ? null : binding(row, trustedUserId);
                    int revisionVersion = row.getInt("revision_version");
                    boolean practiceStart = row.getBoolean("practice_start");
                    if (assignment != null && practiceStart) throw new AttemptAccessException(DENIED);
                    boolean verifyPreset = revisionVersion == 4 || assignment != null
                            || (activityKind == Kind.GRADED && revisionVersion == 1 && !practiceStart);
                    var evidence = new Evidence(id(row, "quiz_id"), id(row, "owner_id"), id(row, "revision_id"),
                            id(row, "form_id"), id(row, "policy_id"), lifecycle,
                            revisionVersion == 2 || revisionVersion == 3, assignment, row.getBoolean("stratified"));
                    return new AccessRow(evidence, assignmentPreset, verifyPreset);
                } catch (RuntimeException invalidEvidence) { throw new AttemptAccessException(DENIED); }
            }).stream().findFirst().map(this::verifyPreset);
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override
    public void verifyStratifiedForm(UUID attemptId, Evidence evidence) {
        new JdbcStratifiedSelection(jdbc).verifyAttempt(evidence.contentOwnerId(), attemptId, evidence.formId(),
                evidence.revisionId());
    }

    private Evidence verifyPreset(AccessRow row) {
        var evidence = row.evidence();
        if (!row.verifyPreset()) return evidence;
        // An assigned snapshot without its exact binding must not fall back to practice.
        var matches = jdbc.queryForObject("""
                SELECT CASE WHEN :preset<>'' OR BINARY JSON_UNQUOTE(JSON_EXTRACT(canonical_json,'$.preset.id'))
                    IN ('FORMAL_EXAM','ASSIGNED_SCENARIO')
                    THEN BINARY JSON_UNQUOTE(JSON_EXTRACT(canonical_json,'$.preset.id'))=:preset
                        AND JSON_EXTRACT(canonical_json,'$.preset.version')=1
                    ELSE :preset='' END
                FROM attempt_policy_snapshot WHERE id=UUID_TO_BIN(:policy)
                """, Map.of("preset", row.expectedPreset() == null ? "" : row.expectedPreset(),
                "policy", PrivateSqlText.of(evidence.policySnapshotId().toString())), Boolean.class);
        if (!Boolean.TRUE.equals(matches)) throw new AttemptAccessException(DENIED);
        return evidence;
    }

    private static String assignmentPreset(ResultSet row) throws SQLException {
        if (row.getBoolean("assigned_activity")) {
            if (!row.getBoolean("valid_activity") || row.getBoolean("formal") || row.getBoolean("assigned_scenario")) {
                throw new AttemptAccessException(DENIED);
            }
            // The assignment selects participation authority; the fixed form uses the existing untimed policy.
            return "FREE_PRACTICE";
        }
        if (row.getBoolean("formal")) {
            if (row.getBoolean("assigned_scenario") || !row.getBoolean("valid_formal_binding")) {
                throw new AttemptAccessException(DENIED);
            }
            return "FORMAL_EXAM";
        }
        if (row.getBoolean("assigned_scenario")) {
            if (!row.getBoolean("valid_scenario_binding")) throw new AttemptAccessException(DENIED);
            return "ASSIGNED_SCENARIO";
        }
        return null;
    }

    private static Binding binding(ResultSet row, UUID userId) throws SQLException {
        var organization = row.getString("organization_id");
        var scope = new Scope(ScopeKind.valueOf(row.getString("scope_kind")),
                organization == null ? null : UUID.fromString(organization));
        return new Binding(id(row, "assignment_id"), id(row, "assignment_version_id"),
                row.getInt("assignment_version"), userId, id(row, "assignment_owner_id"), scope);
    }

    private static UUID id(ResultSet row, String column) throws SQLException {
        return UUID.fromString(row.getString(column));
    }

    private static SqlValue privateId(UUID id) {
        return PrivateSqlText.of(id.toString());
    }

    private static LifecycleState lifecycle(ResultSet row, UUID attemptId) throws SQLException {
        var state = new AttemptLifecycle.State(row.getInt("lifecycle_version"),
                AttemptLifecycle.Execution.valueOf(row.getString("execution_state")),
                AttemptLifecycle.AnswerCollection.valueOf(row.getString("answer_collection_state")));
        return new LifecycleState(attemptId, row.getLong("row_version"), state,
                time(row, "created_at"), time(row, "updated_at"), time(row, "started_at"), time(row, "submitted_at"));
    }

    private static Instant time(ResultSet row, String column) throws SQLException {
        var value = row.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
}
