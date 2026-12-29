package uk.gegc.quizmaker.features.assignment.infra.repository;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentAdministration.Participation;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.*;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContractException;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy;
import uk.gegc.quizmaker.features.assignment.domain.model.ScenarioAssignmentPolicy;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentPublicationRepository;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfigurationException;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.PresetReference;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.PresetResolutionException;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.sql.*;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.function.Supplier;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.*;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.*;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.COMPLETION_ACTIVITY;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcAssignmentPublicationRepository implements AssignmentPublicationRepository {
    private final NamedParameterJdbcTemplate sql;
    private final ObjectMapper mapper;
    public JdbcAssignmentPublicationRepository(NamedParameterJdbcTemplate sql, ObjectMapper mapper) { this.sql = sql; this.mapper = mapper; }

    @Override public void create(UUID id, UUID owner, Scope scope, Instant now) {
        safe(() -> {
            var p = ids(id).addValue("owner", PrivateSqlText.of(owner.toString())).addValue("scope", scope.kind().name())
                    .addValue("org", string(scope.organizationId())).addValue("time", Timestamp.from(now));
            int inserted = sql.update("INSERT IGNORE INTO assignments(id,created_at) VALUES(UUID_TO_BIN(:id),:time)", p);
            if (inserted == 1) sql.update("""
                    INSERT INTO assignment_publication_heads(assignment_id,owner_id,scope_kind,organization_id,row_version)
                    VALUES(UUID_TO_BIN(:id),UUID_TO_BIN(:owner),:scope,UUID_TO_BIN(:org),0)
                    """, p);
            return null;
        });
    }
    @Override public Optional<Head> head(UUID id, boolean lock) {
        return readHead(id, lock ? " FOR UPDATE" : "");
    }

    @Override public Optional<Head> headForStart(UUID id) {
        return readHead(id, " FOR SHARE");
    }

    @Override public Instant formalClose(UUID assignment, UUID publication, Instant original) {
        return safe(() -> sql.query("""
                SELECT exam_close FROM formal_exam_deadline_commands
                WHERE assignment_id=UUID_TO_BIN(:id) AND publication_id=UUID_TO_BIN(:publication)
                    AND attempt_id IS NULL ORDER BY expected_version DESC LIMIT 1
                """, ids(assignment).addValue("publication", publication.toString()),
                (row, index) -> row.getObject("exam_close", LocalDateTime.class).toInstant(ZoneOffset.UTC))
                .stream().findFirst().orElse(original));
    }

    private Optional<Head> readHead(UUID id, String lock) {
        return safe(() -> sql.query("SELECT * FROM assignment_publication_heads WHERE assignment_id=UUID_TO_BIN(:id)"
                + lock, ids(id), (rs, row) -> new Head(id, uuid(rs,"owner_id"),
                new Scope(ScopeKind.valueOf(rs.getString("scope_kind")), uuid(rs,"organization_id")),
                rs.getLong("row_version"), uuid(rs,"draft_id"), uuid(rs,"publication_id"), uuid(rs,"published_draft_id"),
                rs.getTimestamp("revoked_at") != null))
                .stream().findFirst());
    }

    @Override public boolean matchesCapturedOwner(Head head, UUID capturedOwner) {
        return head.ownerId().equals(capturedOwner) || safe(() -> !sql.query("""
                SELECT 1 FROM assignment_management_receipts
                WHERE assignment_id=UUID_TO_BIN(:id) AND previous_owner_id=UUID_TO_BIN(:owner)
                  AND result_version<=:version LIMIT 1
                """, new MapSqlParameterSource("id", PrivateSqlText.of(head.assignmentId().toString()))
                .addValue("owner", PrivateSqlText.of(capturedOwner.toString()))
                .addValue("version", head.version()), (rs, row) -> 1).isEmpty());
    }

    @Override public Participation publishedParticipation(Head head) {
        return safe(() -> {
            var captured = sql.query("""
                    SELECT owner_id,audience_kind,guest_access FROM assignment_versions
                    WHERE assignment_id=UUID_TO_BIN(:assignment) AND id=UUID_TO_BIN(:id)
                        AND scope_kind=:scope AND organization_id <=> UUID_TO_BIN(:organization) AND status='PUBLISHED'
                    """, new MapSqlParameterSource("id", PrivateSqlText.of(head.publicationId().toString()))
                    .addValue("assignment", PrivateSqlText.of(head.assignmentId().toString()))
                    .addValue("scope", head.scope().kind().name()).addValue("organization", string(head.scope().organizationId())),
                    (rs, row) -> new PublishedParticipation(uuid(rs, "owner_id"),
                            new Participation(AudienceKind.valueOf(rs.getString("audience_kind")), rs.getBoolean("guest_access"))))
                    .stream().findFirst().orElseThrow(() -> new AssignmentPublicationException(CORRUPT));
            require(matchesCapturedOwner(head, captured.ownerId()), CORRUPT);
            return captured.view();
        });
    }

    private record PublishedParticipation(UUID ownerId, Participation view) { }

    @Override public boolean bindAttempt(Reference reference, UUID attemptId, boolean scenario) {
        var params = ids(reference.snapshotId()).addValue("assignment", reference.assignmentId().toString())
                .addValue("version", reference.assignmentVersion()).addValue("attempt", attemptId.toString());
        String participantColumn = scenario ? "scenario_participant_id" : "formal_participant_id";
        String participant = scenario ? "s.user_id" : "CASE WHEN v.preset_id='FORMAL_EXAM' THEN s.user_id ELSE NULL END";
        String preset = scenario ? "AND BINARY v.preset_id='ASSIGNED_SCENARIO'" : "AND BINARY v.preset_id<>'ASSIGNED_SCENARIO'";
        return safe(() -> sql.update("""
                INSERT INTO attempt_assignment_start_binding
                    (attempt_id, assignment_id, assignment_version_id, %s)
                SELECT t.attempt_id, v.assignment_id, v.id, %s
                FROM attempt_trace_stream t
                JOIN attempt_participant_subject s ON s.attempt_id=t.attempt_id
                JOIN attempt_form f ON f.id=t.form_id
                JOIN assignment_versions v ON v.quiz_revision_id=f.quiz_revision_id
                WHERE t.attempt_id=UUID_TO_BIN(:attempt) AND v.assignment_id=UUID_TO_BIN(:assignment)
                  AND v.id=UUID_TO_BIN(:id) AND v.version=:version %s
                """.formatted(participantColumn, participant, preset), params)) == 1;
    }
    @Override public Optional<Receipt> receipt(UUID id, UUID actor, UUID command) {
        return safe(() -> sql.query("""
                SELECT * FROM assignment_publication_receipts WHERE assignment_id=UUID_TO_BIN(:id)
                    AND actor_id=UUID_TO_BIN(:actor) AND command_id=UUID_TO_BIN(:command)
                """, receiptIds(id, actor, command), (rs,row) -> {
            var operation = Operation.valueOf(rs.getString("operation"));
            return new Receipt(operation, rs.getString("request_hash"), rs.getLong("result_version"),
                    uuid(rs, operation == Operation.PUBLISH ? "publication_id" : "draft_id"));
        }).stream().findFirst());
    }
    @Override public Optional<Captured> snapshot(UUID assignmentId, UUID id, Status status) {
        return safe(() -> sql.query("SELECT * FROM " + table(status) + " WHERE assignment_id=UUID_TO_BIN(:assignment) AND id=UUID_TO_BIN(:id)",
                ids(id).addValue("assignment",assignmentId.toString()), (rs,row) -> readSnapshot(rs, assignmentId, id, status))
                .stream().findFirst());
    }

    @Override public Optional<RetainedFormalPublication> retainedFormalPublication(UUID assignmentId, UUID publicationId) {
        return safe(() -> sql.query("""
                SELECT version, scope_kind, organization_id, quiz_revision_id, formal_exam, closes_at
                FROM assignment_versions
                WHERE assignment_id=UUID_TO_BIN(:assignment) AND id=UUID_TO_BIN(:id)
                    AND status='PUBLISHED' AND formal_exam IS NOT NULL
                """, ids(publicationId).addValue("assignment", PrivateSqlText.of(assignmentId.toString())), (row, n) ->
                new RetainedFormalPublication(publicationId, row.getInt("version"),
                        new Scope(ScopeKind.valueOf(row.getString("scope_kind")), uuid(row, "organization_id")),
                        uuid(row, "quiz_revision_id"), json(row.getString("formal_exam"), new TypeReference<FormalExamPolicy>() {}),
                        instant(row, "closes_at"))).stream().findFirst());
    }

    private Captured readSnapshot(ResultSet rs, UUID assignmentId, UUID id, Status status) throws SQLException {
        try {
            var audience = new Audience(rs.getInt("audience_schema_version"), AudienceKind.valueOf(rs.getString("audience_kind")),
                    uuid(rs,"audience_source_version_id"), json(rs.getString("audience_members"),new TypeReference<List<UUID>>(){}));
            String formal = rs.getString("formal_exam");
            String preset = rs.getString("preset_id");
            String scenario = ScenarioAssignmentPolicy.REFERENCE.id().equals(preset) ? rs.getString("scenario_settings") : null;
            UUID completionActivity = COMPLETION_ACTIVITY.id().equals(preset) ? uuid(rs, "completion_activity_id") : null;
            var definition = new Definition(uuid(rs,"quiz_revision_id"),rs.getInt("content_schema_version"),
                    new PolicyReference(rs.getInt("policy_schema_version"),
                            new PresetReference(preset,rs.getInt("preset_version")),
                            formal == null ? null : json(formal, new TypeReference<FormalExamPolicy>() {}),
                            scenario == null ? null : json(scenario, new TypeReference<ScenarioAssignmentPolicy>() {}),
                            completionActivity),
                    audience,new Availability(instant(rs,"opens_at"),instant(rs,"closes_at")),
                    new Capacity(rs.getObject("capacity_limit",Integer.class), rs.getString("capacity_enforcement") == null ? null
                            : CapacityEnforcement.valueOf(rs.getString("capacity_enforcement"))),
                    new GuestAccess(rs.getBoolean("guest_access"),DisplayNameRequirement.valueOf(rs.getString("guest_display_name")),
                            EmailRequirement.valueOf(rs.getString("guest_email"))));
            require(status.name().equals(rs.getString("status")),CORRUPT);
            return new Captured(new Snapshot(id,assignmentId,rs.getInt("version"),rs.getInt("schema_version"),status,
                    uuid(rs,"owner_id"),new Scope(ScopeKind.valueOf(rs.getString("scope_kind")),uuid(rs,"organization_id")),
                    definition,instant(rs,"recorded_at")),readDesignations(rs.getString("participant_designations")));
        } catch (AssignmentPublicationException | AssignmentContractException | PresetResolutionException
                 | ReleaseConfigurationException invalidSnapshot) {
            // These invariants describe persisted evidence, so a caller cannot repair them by resubmitting.
            throw new AssignmentPublicationException(CORRUPT);
        }
    }

    private Map<UUID, String> readDesignations(String value) {
        var designations = json(value, new TypeReference<JsonNode>() {});
        require(designations != null && designations.isObject(), CORRUPT);
        // Validate the stored JSON types before Jackson can coerce a scalar to text.
        for (var designation : designations) {
            require(designation.isTextual(), CORRUPT);
        }
        var decoded = mapper.convertValue(designations, new TypeReference<Map<UUID, String>>() {});
        // Distinct JSON keys can resolve to the same UUID and overwrite a designation.
        require(decoded.size() == designations.size(), CORRUPT);
        return decoded;
    }

    @Override public boolean revisionExists(UUID id, int version) {
        String source = version == 4 ? """
                SELECT r.id FROM quiz_revisions r
                JOIN quiz_scenario_author_receipts a ON a.revision_id=r.id AND a.quiz_id=r.quiz_id
                WHERE r.id=UUID_TO_BIN(:id) AND r.schema_version=:version FOR SHARE
                """ : "SELECT id FROM quiz_revisions WHERE id=UUID_TO_BIN(:id) AND schema_version=:version FOR SHARE";
        return safe(() -> !sql.query(source, ids(id).addValue("version",version),(rs,row)->rs.getBytes(1)).isEmpty());
    }

    @Override public Optional<FormalSource> formalSource(UUID revisionId) {
        return safe(() -> sql.query("""
                SELECT r.owner_id, r.quiz_id, COUNT(i.id) AS question_count,
                       COUNT(CASE WHEN q.question_type IN ('MCQ_SINGLE','MCQ_MULTI','TRUE_FALSE','FILL_GAP','ORDERING')
                                  THEN 1 END) AS supported_count
                FROM quiz_revisions r
                LEFT JOIN quiz_revision_items i ON i.quiz_revision_id=r.id
                LEFT JOIN question_revisions q ON q.id=i.question_revision_id
                WHERE r.id=UUID_TO_BIN(:id) AND r.schema_version=1
                GROUP BY r.owner_id, r.quiz_id
                """, ids(revisionId), (rs, row) -> new FormalSource(uuid(rs, "owner_id"), uuid(rs, "quiz_id"),
                rs.getLong("question_count"), rs.getLong("supported_count"))).stream().findFirst());
    }

    @Override public boolean attemptPolicyFixed(UUID assignmentId) {
        return safe(() -> Boolean.TRUE.equals(sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM attempt_assignment_start_binding WHERE assignment_id=UUID_TO_BIN(:id))
                    OR EXISTS(SELECT 1 FROM assignment_attempt_policy_freezes WHERE assignment_id=UUID_TO_BIN(:id))
                """, ids(assignmentId), Boolean.class)));
    }
    @Override public void insert(Captured capture) {
        safe(() -> {
            var s=capture.snapshot(); var d=s.definition(); var a=d.audience(); var p=d.policy();
            var values=ids(s.id()).addValue("assignment",s.assignmentId().toString()).addValue("number",s.version())
                    .addValue("schema",s.schemaVersion()).addValue("status",s.status().name())
                    .addValue("owner", PrivateSqlText.of(s.ownerId().toString()))
                    .addValue("scope",s.scope().kind().name()).addValue("org",string(s.scope().organizationId()))
                    .addValue("revision",d.quizRevisionId().toString()).addValue("contentVersion",d.contentSchemaVersion())
                    .addValue("policyVersion",p.schemaVersion()).addValue("preset",p.preset().id()).addValue("presetVersion",p.preset().version())
                    .addValue("audienceVersion",a.schemaVersion()).addValue("audienceKind",a.kind().name()).addValue("source",a.sourceVersionId().toString())
                    .addValue("members", PrivateSqlText.of(json(a.memberIds())))
                    .addValue("labels", PrivateSqlText.of(json(capture.designations())))
                    .addValue("opens",timestamp(d.availability().opensAt())).addValue("closes",timestamp(d.availability().closesAt()))
                    .addValue("capacity",d.capacity().limit()).addValue("enforcement",d.capacity().enforcement()==null?null:d.capacity().enforcement().name())
                    .addValue("guest",d.guests().enabled()).addValue("name",d.guests().displayName().name()).addValue("email",d.guests().email().name())
                    .addValue("time",timestamp(s.recordedAt()))
                    .addValue("formal", p.formalExam() == null ? null : PrivateSqlText.of(json(p.formalExam())));
            String policyColumn = "";
            String policyValue = "";
            if (p.scenario() != null) {
                policyColumn = ",scenario_settings";
                policyValue = ",:scenario";
                values.addValue("scenario", PrivateSqlText.of(json(p.scenario())));
            } else if (p.completionActivityPublicationId() != null) {
                policyColumn = ",completion_activity_id";
                policyValue = ",UUID_TO_BIN(:activity)";
                values.addValue("activity", PrivateSqlText.of(p.completionActivityPublicationId().toString()));
            }
            sql.update("INSERT INTO " + table(s.status()) + """
                    (id,assignment_id,version,schema_version,status,owner_id,scope_kind,organization_id,quiz_revision_id,content_schema_version,
                    policy_schema_version,preset_id,preset_version,audience_schema_version,audience_kind,audience_source_version_id,audience_members,
                    participant_designations,opens_at,closes_at,capacity_limit,capacity_enforcement,guest_access,guest_display_name,guest_email,recorded_at,formal_exam%s)
                    VALUES(UUID_TO_BIN(:id),UUID_TO_BIN(:assignment),:number,:schema,:status,UUID_TO_BIN(:owner),:scope,UUID_TO_BIN(:org),
                    UUID_TO_BIN(:revision),:contentVersion,:policyVersion,:preset,:presetVersion,:audienceVersion,:audienceKind,UUID_TO_BIN(:source),
                    :members,:labels,:opens,:closes,:capacity,:enforcement,:guest,:name,:email,:time,:formal%s)
                    """.formatted(policyColumn, policyValue),values);
            return null;
        });
    }
    @Override public void point(Head before, Head after) {
        safe(() -> {
            require(sql.update("""
                    UPDATE assignment_publication_heads SET row_version=:version,draft_id=UUID_TO_BIN(:draft),
                        publication_id=UUID_TO_BIN(:publication),published_draft_id=UUID_TO_BIN(:publishedDraft)
                    WHERE assignment_id=UUID_TO_BIN(:id) AND row_version=:expected
                    """,ids(before.assignmentId()).addValue("version",after.version()).addValue("expected",before.version())
                    .addValue("draft",string(after.draftId())).addValue("publication",string(after.publicationId()))
                    .addValue("publishedDraft",string(after.publishedDraftId())))==1,STALE);
            return null;
        });
    }
    @Override public void record(UUID id, UUID actor, UUID command, Receipt receipt, Instant now) {
        safe(() -> {
            sql.update("""
                    INSERT INTO assignment_publication_receipts(assignment_id,actor_id,command_id,operation,request_hash,
                        result_version,draft_id,publication_id,recorded_at)
                    VALUES(UUID_TO_BIN(:id),UUID_TO_BIN(:actor),UUID_TO_BIN(:command),:operation,:hash,:version,
                        UUID_TO_BIN(:draft),UUID_TO_BIN(:publication),:time)
                    """,receiptIds(id, actor, command)
                    .addValue("operation",receipt.operation().name()).addValue("hash",receipt.fingerprint()).addValue("version",receipt.version())
                    .addValue("draft",receipt.operation()==Operation.PUBLISH?null:receipt.snapshotId().toString())
                    .addValue("publication",receipt.operation()==Operation.PUBLISH?receipt.snapshotId().toString():null).addValue("time",timestamp(now)));
            return null;
        });
    }
    private <T> T safe(Supplier<T> work) {
        try { return work.get(); }
        catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
        catch (IllegalArgumentException failure) { throw new uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException(CORRUPT); }
    }
    private <T> T json(String value, TypeReference<T> type) {
        try { require(value!=null,CORRUPT); return mapper.readValue(value,type); }
        catch (com.fasterxml.jackson.core.JsonProcessingException failure) { throw new uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException(CORRUPT); }
    }
    private String json(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (com.fasterxml.jackson.core.JsonProcessingException failure) { throw new uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException(CORRUPT); }
    }
    private static String table(Status s) { return s==Status.DRAFT?"assignment_drafts":"assignment_versions"; }
    private static MapSqlParameterSource ids(UUID id) { return new MapSqlParameterSource("id",id.toString()); }
    private static MapSqlParameterSource receiptIds(UUID id, UUID actor, UUID command) {
        return ids(id).addValue("actor", PrivateSqlText.of(actor.toString()))
                .addValue("command", PrivateSqlText.of(command.toString()));
    }
    private static String string(UUID id) { return id==null?null:id.toString(); }
    private static Timestamp timestamp(Instant t) { return t==null?null:Timestamp.from(t); }
    private static Instant instant(ResultSet rs,String column) throws SQLException { var t=rs.getTimestamp(column);return t==null?null:t.toInstant(); }
    private static UUID uuid(ResultSet rs,String column) throws SQLException {
        var bytes=rs.getBytes(column); if(bytes==null)return null;
        require(bytes.length==16,CORRUPT); var b=java.nio.ByteBuffer.wrap(bytes); return new UUID(b.getLong(),b.getLong());
    }
}
