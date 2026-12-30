package uk.gegc.quizmaker.features.result.infra.repository;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterUtils;
import org.springframework.jdbc.core.namedparam.ParsedSql;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.result.domain.model.ResultSelection.*;
import uk.gegc.quizmaker.features.result.domain.repository.ResultSelectionRepository;

import static uk.gegc.quizmaker.features.result.domain.model.ResultSelection.require;
import static uk.gegc.quizmaker.features.result.domain.model.ResultSelection.Reason.*;

@Repository
public class JdbcResultSelectionRepository implements ResultSelectionRepository {
    private static final String SCOPE = """
            BIN_TO_UUID(subject_id) subject_id,BIN_TO_UUID(revision_id) revision_id,context_kind,
            BIN_TO_UUID(context_id) context_id,context_version,policy_hash,LOWER(HEX(form_key)) form_key
            """;
    private static final String VERSION = "BIN_TO_UUID(event_id) event_id,BIN_TO_UUID(result_id) result_id,version,disposition,basis_points";
    private static final String REFERENCE = "BIN_TO_UUID(result_id) result_id,current_version,basis_points";
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcResultSelectionRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override public Start start(UUID attemptId) {
        var start = starts(List.of(attemptId)).get(attemptId);
        return Optional.ofNullable(start).orElseThrow(() -> new Failure(UNSUPPORTED));
    }

    @Override public Map<UUID, Start> starts(List<UUID> attemptIds) {
        var evidence = query("""
                SELECT BIN_TO_UUID(l.attempt_id) attempt_id,BIN_TO_UUID(u.user_id) subject_id,BIN_TO_UUID(f.quiz_revision_id) revision_id,
                    IF(a.attempt_id IS NULL,'PUBLICATION','ASSIGNMENT') context_kind,
                    BIN_TO_UUID(COALESCE(a.assignment_version_id,q.revision_id)) context_id,
                    IF(a.attempt_id IS NULL,b.publication_version,av.version) context_version,
                    BIN_TO_UUID(p.id) policy_id,COALESCE(comparison.policy_hash,p.policy_hash) policy_hash,
                    BIN_TO_UUID(f.id) form_id,f.item_count,
                    l.started_at,t.effective_deadline
                FROM attempt_lifecycle_state l
                JOIN attempt_participant_subject u ON u.attempt_id=l.attempt_id AND u.schema_version=1
                    AND BINARY u.subject_type='AUTHENTICATED_USER'
                JOIN attempt_trace_stream ts ON ts.attempt_id=l.attempt_id AND ts.schema_version=1
                JOIN attempt_form f ON f.id=ts.form_id AND f.schema_version=1
                JOIN attempt_policy_snapshot p ON p.id=ts.policy_snapshot_id AND p.quiz_revision_id=f.quiz_revision_id
                    AND p.schema_version=1 AND p.canonical_version IN (1,2) AND p.resolver_version=1
                LEFT JOIN attempt_start_binding b ON b.attempt_id=l.attempt_id
                LEFT JOIN quiz_publications q ON q.revision_id=b.revision_id AND q.canonical_version=1
                LEFT JOIN attempt_assignment_start_binding a ON a.attempt_id=l.attempt_id
                LEFT JOIN assignment_versions av ON av.id=a.assignment_version_id AND av.assignment_id=a.assignment_id
                LEFT JOIN formal_exam_opportunities o ON o.assignment_id=a.assignment_id
                    AND o.participant_id=u.user_id AND o.publication_id=a.assignment_version_id
                LEFT JOIN attempt_trace_stream first_stream ON first_stream.attempt_id=o.first_attempt_id
                LEFT JOIN attempt_policy_snapshot comparison ON comparison.id=first_stream.policy_snapshot_id
                    AND comparison.quiz_revision_id=f.quiz_revision_id
                LEFT JOIN attempt_timing t ON t.attempt_id=l.attempt_id AND t.policy_snapshot_id=p.id
                    AND t.started_at=l.started_at AND t.schema_version=1
                WHERE l.attempt_id IN (:ids) AND l.lifecycle_version=1 AND l.started_at IS NOT NULL
                    AND ((a.attempt_id IS NULL AND q.revision_id=f.quiz_revision_id
                         AND b.user_id=u.user_id AND b.schema_version=1)
                     OR (a.attempt_id IS NOT NULL AND av.quiz_revision_id=f.quiz_revision_id
                         AND av.schema_version=1 AND BINARY av.status='PUBLISHED'))
                """, ids(attemptIds), (row, n) ->
                new StartEvidence(uuid(row, "attempt_id"), uuid(row, "subject_id"),
                        uuid(row, "revision_id"), ContextKind.valueOf(row.getString("context_kind")),
                        uuid(row, "context_id"), row.getLong("context_version"), row.getString("policy_hash"),
                        uuid(row, "form_id"), row.getInt("item_count"), uuid(row, "policy_id"),
                        instant(row, "started_at"), instant(row, "effective_deadline")));
        var forms = evidence.stream().map(StartEvidence::form).distinct().toList();
        if (forms.isEmpty()) return Map.of();
        var occurrenceIds = new HashMap<UUID, List<byte[]>>();
        var args = ids(forms);
        var parsed = NamedParameterUtils.parseSqlStatement("""
                SELECT BIN_TO_UUID(form_id) form_id,source_item_id FROM attempt_form_item
                WHERE form_id IN (:ids) ORDER BY form_id,source_item_id
                """);
        jdbc.getJdbcTemplate().query(NamedParameterUtils.substituteNamedParameters(parsed, args), bind(parsed, args), row -> {
            occurrenceIds.computeIfAbsent(uuid(row, "form_id"), ignored -> new ArrayList<>()).add(row.getBytes(2));
        });
        return indexed(evidence, StartEvidence::attempt, value -> scopeFromStart(value, occurrenceIds.get(value.form())));
    }

    private record StartEvidence(UUID attempt, UUID subject, UUID revision, ContextKind kind, UUID context,
                                 long contextVersion, String policyHash, UUID form, int itemCount,
                                 UUID policy, Instant startedAt, Instant deadline) { }

    private static Start scopeFromStart(StartEvidence evidence, List<byte[]> occurrences) {
        require(occurrences != null && !occurrences.isEmpty() && occurrences.size() == evidence.itemCount(), CORRUPT);
        var digest = sha256();
        occurrences.forEach(digest::update);
        var scope = new ScopeKey(evidence.subject(), evidence.revision(), evidence.kind(), evidence.context(),
                evidence.contextVersion(), evidence.policyHash(), HexFormat.of().formatHex(digest.digest()));
        return new Start(scope, evidence.policy(), evidence.startedAt(), evidence.deadline());
    }

    @Override public GradedSource grade(UUID resultId) {
        var grade = grades(List.of(resultId)).get(resultId);
        return Optional.ofNullable(grade).orElseThrow(() -> new Failure(NOT_READY));
    }

    @Override public Map<UUID, GradedSource> grades(List<UUID> resultIds) {
        var rows = query("""
                SELECT BIN_TO_UUID(a.id) result_id,BIN_TO_UUID(a.attempt_id) attempt_id,a.basis_points,a.created_at,
                    s.submitted_at,TIMESTAMPDIFF(MICROSECOND,l.started_at,s.submitted_at) duration_micros
                FROM attempt_automatic_result a
                JOIN attempt_submission s ON s.id=a.submission_id AND s.attempt_id=a.attempt_id
                    AND s.schema_version=1 AND s.form_id=a.form_id AND s.quiz_revision_id=a.quiz_revision_id
                    AND s.policy_snapshot_id=a.policy_snapshot_id
                JOIN attempt_lifecycle_state l ON l.attempt_id=s.attempt_id AND l.lifecycle_version=1
                    AND l.started_at IS NOT NULL AND l.submitted_at=s.submitted_at
                    AND l.execution_state='SUBMITTED' AND l.answer_collection_state='COMPLETE'
                JOIN attempt_trace_stream t2 ON t2.attempt_id=a.attempt_id AND t2.schema_version=1
                    AND t2.form_id=a.form_id AND t2.policy_snapshot_id=a.policy_snapshot_id
                JOIN attempt_policy_snapshot p ON p.id=a.policy_snapshot_id AND p.policy_hash=a.policy_hash
                JOIN attempt_result_created c ON c.result_id=a.id AND c.schema_version=1 AND c.created_at=a.created_at
                WHERE a.id IN (:ids) AND a.schema_version=1 AND a.scoring_contract='binary-result/v1'
                    AND a.created_at>=s.submitted_at
                """, ids(resultIds), (row, n) -> Map.entry(uuid(row, "result_id"),
                new GradedSource(uuid(row, "attempt_id"), row.getInt("basis_points"), instant(row, "submitted_at"),
                        row.getLong("duration_micros"), instant(row, "created_at"))));
        return indexed(rows, Map.Entry::getKey, Map.Entry::getValue);
    }

    @Override public boolean hasGrade(UUID attemptId) {
        return one("""
                SELECT EXISTS(SELECT 1 FROM attempt_automatic_result WHERE attempt_id=UUID_TO_BIN(:attempt))
                """, id("attempt", attemptId), (row, n) -> row.getBoolean(1)).orElseThrow(() -> new Failure(CORRUPT));
    }

    @Override public String lockAttemptState(UUID attemptId) {
        return one("""
                SELECT execution_state FROM attempt_lifecycle_state
                WHERE attempt_id=UUID_TO_BIN(:attempt) AND lifecycle_version=1 FOR UPDATE
                """, id("attempt", attemptId), (row, n) -> row.getString(1)).orElseThrow(() -> new Failure(NOT_READY));
    }

    @Override public UUID lockScope(ScopeKey key) {
        var args = id("id", UUID.randomUUID()).addValue("subject", key.subjectId().toString())
                .addValue("revision", key.revisionId().toString()).addValue("kind", key.contextKind().name())
                .addValue("context", key.contextId().toString()).addValue("contextVersion", key.contextVersion())
                .addValue("policy", key.policyHash())
                .addValue("form", key.formKey());
        update("""
                INSERT INTO result_selection_scope(id,subject_id,revision_id,context_kind,context_id,context_version,policy_hash,form_key)
                VALUES(UUID_TO_BIN(:id),UUID_TO_BIN(:subject),UUID_TO_BIN(:revision),:kind,UUID_TO_BIN(:context),:contextVersion,:policy,UNHEX(:form))
                ON DUPLICATE KEY UPDATE id=id
                """, args);
        return one("""
                SELECT BIN_TO_UUID(id) FROM result_selection_scope
                WHERE subject_id=UUID_TO_BIN(:subject) AND revision_id=UUID_TO_BIN(:revision) AND context_kind=:kind
                    AND context_id=UUID_TO_BIN(:context) AND context_version=:contextVersion AND policy_hash=:policy AND form_key=UNHEX(:form) FOR UPDATE
                """, args, (row, n) -> UUID.fromString(row.getString(1))).orElseThrow(() -> new Failure(CORRUPT));
    }

    @Override public Optional<ScopeKey> scope(UUID scopeId, boolean write) {
        return one("SELECT " + SCOPE + " FROM result_selection_scope WHERE id=UUID_TO_BIN(:scope)"
                + (write ? " FOR UPDATE" : " FOR SHARE"), id("scope", scopeId), (row, n) -> scopeKey(row));
    }

    @Override public Map<ScopeKey, UUID> lockScopes(List<ScopeKey> orderedKeys) {
        var keys = orderedKeys.stream().map(key -> new Object[]{bytes(key.subjectId()), bytes(key.revisionId()),
                key.contextKind().name(), bytes(key.contextId()), key.contextVersion(), key.policyHash(),
                HexFormat.of().parseHex(key.formKey())}).toList();
        var rows = keys.stream().map(key -> {
            var values = new Object[key.length + 1];
            values[0] = bytes(UUID.randomUUID());
            System.arraycopy(key, 0, values, 1, key.length);
            return values;
        }).toList();
        update("""
                INSERT INTO result_selection_scope(id,subject_id,revision_id,context_kind,context_id,context_version,policy_hash,form_key)
                VALUES :rows ON DUPLICATE KEY UPDATE id=id
                """, new MapSqlParameterSource("rows", rows));
        var scopes = query("SELECT BIN_TO_UUID(id) scope_id," + SCOPE + """
                FROM result_selection_scope
                WHERE (subject_id,revision_id,context_kind,context_id,context_version,policy_hash,form_key) IN (:keys)
                FOR UPDATE
                """, new MapSqlParameterSource("keys", keys),
                (row, n) -> Map.entry(scopeKey(row), uuid(row, "scope_id")));
        return indexed(scopes, Map.Entry::getKey, Map.Entry::getValue);
    }

    @Override public Optional<Location> location(UUID resultId) {
        return location(resultId, "");
    }

    @Override public Optional<Location> officialProjection(UUID resultId) {
        return location(resultId, """
                AND NOT EXISTS (SELECT 1 FROM formal_exam_early_scores early WHERE early.result_id=e.result_id)
                """);
    }

    private Optional<Location> location(UUID resultId, String predicate) {
        return one("SELECT BIN_TO_UUID(s.id) scope_id," + SCOPE + """
                 FROM result_selection_entry e JOIN result_selection_scope s ON s.id=e.scope_id
                 WHERE e.result_id=UUID_TO_BIN(:result)
                """ + predicate, id("result", resultId), (row, n) -> new Location(uuid(row, "scope_id"), scopeKey(row), resultId));
    }

    @Override public Map<UUID, Location> locations(List<UUID> resultIds) {
        var locations = query("SELECT BIN_TO_UUID(s.id) scope_id,BIN_TO_UUID(e.result_id) result_id," + SCOPE + """
                FROM result_selection_entry e JOIN result_selection_scope s ON s.id=e.scope_id
                WHERE e.result_id IN (:ids)
                """, ids(resultIds), (row, n) -> new Location(uuid(row, "scope_id"), scopeKey(row), uuid(row, "result_id")));
        return indexed(locations, Location::resultId, Function.identity());
    }

    @Override public Optional<Version> version(UUID resultId, long number) {
        return one("SELECT " + VERSION + " FROM result_selection_version WHERE result_id=UUID_TO_BIN(:result) AND version=:version",
                id("result", resultId).addValue("version", number), JdbcResultSelectionRepository::storedVersion);
    }

    @Override public Optional<Version> latestVersion(UUID resultId) {
        return one("SELECT " + VERSION + """
                 FROM result_selection_version WHERE result_id=UUID_TO_BIN(:result)
                 ORDER BY version DESC LIMIT 1
                """, id("result", resultId), JdbcResultSelectionRepository::storedVersion);
    }

    @Override public Optional<Version> event(UUID eventId) {
        return one("SELECT " + VERSION + " FROM result_selection_version WHERE event_id=UUID_TO_BIN(:event)",
                id("event", eventId), JdbcResultSelectionRepository::storedVersion);
    }

    @Override public void recordCorrectionEffect(UUID eventId, CorrectionEffect effect) {
        var before = effect.before();
        var after = effect.after();
        update("""
                INSERT INTO result_selection_correction_effects
                    (event_id, scope_id, before_result_id, before_version, after_result_id, after_version)
                VALUES (UUID_TO_BIN(:event), UUID_TO_BIN(:scope), UUID_TO_BIN(:before), :beforeVersion,
                        UUID_TO_BIN(:after), :afterVersion)
                """, id("event", eventId).addValue("scope", effect.scopeId().toString())
                .addValue("before", before == null ? null : before.resultId().toString())
                .addValue("beforeVersion", before == null ? null : before.version())
                .addValue("after", after == null ? null : after.resultId().toString())
                .addValue("afterVersion", after == null ? null : after.version()));
    }

    @Override public Optional<CorrectionEffect> correctionEffect(UUID eventId) {
        return one("""
                SELECT BIN_TO_UUID(scope_id) scope_id, BIN_TO_UUID(before_result_id) before_id, before_version,
                       BIN_TO_UUID(after_result_id) after_id, after_version
                FROM result_selection_correction_effects WHERE event_id=UUID_TO_BIN(:event)
                """, id("event", eventId), (row, n) -> new CorrectionEffect(uuid(row, "scope_id"),
                selectedVersion(row, "before_id", "before_version"), selectedVersion(row, "after_id", "after_version")));
    }

    @Override public Optional<UUID> latestSelectionChange(UUID scopeId) {
        // Sequence allocation and the selected result snapshots are serialized by the scope lock.
        return one("""
                SELECT BIN_TO_UUID(event_id) event_id FROM result_selection_correction_effects
                WHERE scope_id=UUID_TO_BIN(:scope) AND selection_changed=TRUE
                ORDER BY sequence_id DESC LIMIT 1
                """, id("scope", scopeId), (row, n) -> uuid(row, "event_id"));
    }

    private static SelectedVersion selectedVersion(ResultSet row, String idColumn, String versionColumn) throws SQLException {
        var result = uuid(row, idColumn);
        return result == null ? null : new SelectedVersion(result, row.getLong(versionColumn));
    }

    @Override public boolean earlyScoreEnabled(UUID attemptId) {
        return !earlyScoreAttempts(List.of(attemptId)).isEmpty();
    }

    @Override public List<UUID> earlyScoreAttempts(List<UUID> attemptIds) {
        return query("""
                SELECT BIN_TO_UUID(b.attempt_id) attempt_id
                FROM attempt_assignment_start_binding b
                JOIN assignment_versions av ON av.id=b.assignment_version_id AND av.assignment_id=b.assignment_id
                WHERE b.attempt_id IN (:ids) AND b.formal_participant_id IS NOT NULL
                    AND av.preset_id='FORMAL_EXAM' AND av.preset_version=1 AND av.status='PUBLISHED'
                    AND av.formal_exam->'$.earlyScore'=CAST('true' AS JSON)
                """, ids(attemptIds), (r, n) -> uuid(r, "attempt_id"));
    }

    @Override public void recordEarlyScore(UUID resultId, UUID disclosureId) {
        update("""
                INSERT INTO formal_exam_early_scores(result_id,disclosure_id)
                VALUES (UUID_TO_BIN(:result),UUID_TO_BIN(:disclosure))
                """, id("result", resultId).addValue("disclosure", disclosureId.toString()));
    }

    @Override public void insertFirst(UUID scopeId, Version version, GradedSource source) {
        update("""
                INSERT INTO result_selection_entry(result_id,scope_id,attempt_id,completed_at,duration_micros,
                    current_version,disposition,basis_points)
                VALUES(UUID_TO_BIN(:result),UUID_TO_BIN(:scope),UUID_TO_BIN(:attempt),:completed,:duration,
                    :version,:disposition,:score)
                """, parameters(version).addValue("scope", scopeId.toString()).addValue("attempt", source.attemptId().toString())
                .addValue("completed", utc(source.completedAt())).addValue("duration", source.durationMicros()));
        writeVersion(version);
    }

    @Override public boolean insertVersion(Version version) {
        writeVersion(version);
        return update("""
                UPDATE result_selection_entry SET current_version=:version,disposition=:disposition,basis_points=:score
                WHERE result_id=UUID_TO_BIN(:result) AND current_version<:version
                """, parameters(version)) == 1;
    }

    private void writeVersion(Version version) {
        update("""
                INSERT INTO result_selection_version(result_id,version,event_id,disposition,basis_points)
                VALUES(UUID_TO_BIN(:result),:version,UUID_TO_BIN(:event),:disposition,:score)
                """, parameters(version));
    }

    @Override public Optional<Risk> risk(UUID attemptId) {
        return Optional.ofNullable(risks(List.of(attemptId)).get(attemptId));
    }

    @Override public Map<UUID, Risk> risks(List<UUID> attemptIds) {
        var risks = query("""
                SELECT BIN_TO_UUID(attempt_id) attempt_id,BIN_TO_UUID(scope_id) scope_id,BIN_TO_UUID(consent_id) consent_id,
                    BIN_TO_UUID(policy_snapshot_id) policy_id,accepted_at,deadline,
                    BIN_TO_UUID(predecessor_id) predecessor_id,predecessor_version,
                    BIN_TO_UUID(cancellation_id) cancellation_id
                FROM result_selection_risk WHERE attempt_id IN (:ids)
                """, ids(attemptIds), (row, n) -> new Risk(new RiskConsent(uuid(row, "consent_id"), uuid(row, "attempt_id"),
                uuid(row, "policy_id"), instant(row, "accepted_at"), instant(row, "deadline"),
                uuid(row, "predecessor_id"), row.getLong("predecessor_version")), uuid(row, "scope_id"),
                uuid(row, "cancellation_id")));
        return indexed(risks, risk -> risk.consent().attemptId(), Function.identity());
    }

    @Override public void insertRisk(UUID scopeId, RiskConsent consent, Instant startedAt) {
        // The caller holds the scope lock across predecessor validation and sequence allocation.
        var sequence = one("""
                SELECT COALESCE(MAX(consent_sequence),0)+1 FROM result_selection_risk
                WHERE scope_id=UUID_TO_BIN(:scope)
                """, id("scope", scopeId), (row, n) -> row.getLong(1)).orElseThrow(() -> new Failure(CORRUPT));
        update("""
                INSERT INTO result_selection_risk(attempt_id,scope_id,consent_id,policy_snapshot_id,
                    started_at,accepted_at,deadline,predecessor_id,predecessor_version,consent_sequence)
                VALUES(UUID_TO_BIN(:attempt),UUID_TO_BIN(:scope),UUID_TO_BIN(:consent),UUID_TO_BIN(:policy),
                    :started,:accepted,:deadline,UUID_TO_BIN(:predecessor),:predecessorVersion,:sequence)
                """, id("attempt", consent.attemptId()).addValue("scope", scopeId.toString())
                .addValue("consent", consent.id().toString()).addValue("policy", consent.policySnapshotId().toString())
                .addValue("started", utc(startedAt)).addValue("accepted", utc(consent.acceptedAt()))
                .addValue("deadline", utc(consent.deadline())).addValue("predecessor", consent.predecessorId().toString())
                .addValue("predecessorVersion", consent.predecessorVersion()).addValue("sequence", sequence));
    }

    @Override public void settleRisk(UUID attemptId) {
        int changed = update("""
                UPDATE result_selection_risk SET settled=TRUE WHERE attempt_id=UUID_TO_BIN(:attempt)
                    AND cancellation_id IS NULL AND settled=FALSE
                """, id("attempt", attemptId));
        require(changed == 1, CORRUPT);
    }

    @Override public void cancelRisk(UUID attemptId, UUID eventId) {
        int changed = update("""
                UPDATE result_selection_risk SET cancellation_id=UUID_TO_BIN(:event),settled=TRUE
                WHERE attempt_id=UUID_TO_BIN(:attempt) AND cancellation_id IS NULL
                """, id("attempt", attemptId).addValue("event", eventId.toString()));
        require(changed == 1, CONFLICT);
    }

    @Override public Projection read(UUID scopeId) {
        var parameters = id("scope", scopeId);
        var candidates = "SELECT " + REFERENCE + """
                 FROM result_selection_entry WHERE scope_id=UUID_TO_BIN(:scope) AND disposition='RELEASED'
                """;
        var latest = one(candidates + " ORDER BY completed_at DESC,result_selection_entry.result_id LIMIT 1",
                parameters, JdbcResultSelectionRepository::reference).orElse(null);
        var leaders = query(candidates + " ORDER BY basis_points DESC,duration_micros,completed_at,result_selection_entry.result_id LIMIT 2",
                parameters, JdbcResultSelectionRepository::reference);
        var best = leaders.isEmpty() ? null : leaders.get(0);
        boolean bestScoreTie = leaders.size() == 2 && best.basisPoints() == leaders.get(1).basisPoints();
        var risk = one("""
                SELECT BIN_TO_UUID(e.result_id) result_id,e.current_version,e.basis_points,e.disposition,
                    BIN_TO_UUID(r.predecessor_id) predecessor_id,r.cancellation_id IS NOT NULL cancelled
                FROM result_selection_risk r
                LEFT JOIN result_selection_entry e ON e.attempt_id=r.attempt_id AND e.scope_id=r.scope_id
                WHERE r.scope_id=UUID_TO_BIN(:scope) AND r.settled=TRUE
                ORDER BY r.consent_sequence DESC LIMIT 1
                """, parameters, (row, n) -> new RiskOutcome(reference(row), row.getString("disposition"),
                uuid(row, "predecessor_id"), row.getBoolean("cancelled")));
        var view = risk.map(outcome -> selectedRisk(latest, best, outcome, candidates, parameters))
                .orElseGet(() -> new View(latest, best, best, best == null ? SelectionKind.NONE : SelectionKind.BEST_VALID));
        return new Projection(view, bestScoreTie);
    }

    private View selectedRisk(Reference latest, Reference best, RiskOutcome outcome, String candidates,
                              MapSqlParameterSource parameters) {
        if (!outcome.cancelled() && "RELEASED".equals(outcome.disposition()))
            return new View(latest, best, outcome.result(), SelectionKind.RISK_RESULT);
        if (outcome.cancelled() || "TECHNICALLY_INVALID".equals(outcome.disposition())) {
            var previous = one(candidates + " AND result_id=UUID_TO_BIN(:result)", parameters
                    .addValue("result", outcome.predecessor().toString()), JdbcResultSelectionRepository::reference);
            if (previous.isPresent()) return new View(latest, best, previous.get(), SelectionKind.RESTORED);
        }
        return new View(latest, best, null, SelectionKind.UNRESOLVED);
    }

    private record RiskOutcome(Reference result, String disposition, UUID predecessor, boolean cancelled) { }

    private static final String LATEST_VERSION = """
            result_selection_version v ON v.result_id=e.result_id
                AND v.version=(SELECT MAX(h.version) FROM result_selection_version h WHERE h.result_id=e.result_id)
            """;
    private static final String VERSION_DRIFT = """
            e.current_version<>v.version OR e.disposition<>v.disposition OR NOT (e.basis_points <=> v.basis_points)
            """;
    private static final String RISK_WITH_RESULT = """
            result_selection_risk r
            LEFT JOIN result_selection_entry e ON e.attempt_id=r.attempt_id AND e.scope_id=r.scope_id
            """;
    private static final String EXPECTED_SETTLEMENT = "(r.cancellation_id IS NOT NULL OR e.result_id IS NOT NULL)";
    private static final String SETTLEMENT_DRIFT = "r.settled<>" + EXPECTED_SETTLEMENT;

    @Override public boolean matchesCurrentVersions(UUID scopeId) {
        return one("SELECT 1 FROM result_selection_entry e LEFT JOIN " + LATEST_VERSION + """
                WHERE e.scope_id=UUID_TO_BIN(:scope) AND (v.result_id IS NULL OR
                """ + VERSION_DRIFT + """
                )
                UNION ALL
                SELECT 1 FROM
                """ + RISK_WITH_RESULT + """
                WHERE r.scope_id=UUID_TO_BIN(:scope) AND
                """ + SETTLEMENT_DRIFT + " LIMIT 1", id("scope", scopeId), (row, n) -> true).isEmpty();
    }

    @Override public boolean rebuild(UUID scopeId) {
        int entries = update("UPDATE result_selection_entry e JOIN " + LATEST_VERSION + """
                SET e.current_version=v.version,e.disposition=v.disposition,e.basis_points=v.basis_points
                WHERE e.scope_id=UUID_TO_BIN(:scope) AND (
                """ + VERSION_DRIFT + ")", id("scope", scopeId));
        int risks = update("UPDATE " + RISK_WITH_RESULT + "SET r.settled=" + EXPECTED_SETTLEMENT
                + " WHERE r.scope_id=UUID_TO_BIN(:scope) AND " + SETTLEMENT_DRIFT, id("scope", scopeId));
        return entries > 0 || risks > 0;
    }

    private static MapSqlParameterSource parameters(Version version) {
        return id("result", version.resultId()).addValue("event", version.eventId().toString())
                .addValue("version", version.number()).addValue("disposition", version.disposition().name())
                .addValue("score", version.basisPoints());
    }

    private static Version storedVersion(ResultSet row, int index) throws SQLException {
        return new Version(uuid(row, "event_id"), uuid(row, "result_id"), row.getLong("version"),
                Disposition.valueOf(row.getString("disposition")), row.getObject("basis_points", Integer.class));
    }

    private static Reference reference(ResultSet row, int index) throws SQLException { return reference(row); }

    private static Reference reference(ResultSet row) throws SQLException {
        var score = row.getObject("basis_points", Integer.class);
        return score == null ? null : new Reference(uuid(row, "result_id"), row.getLong("current_version"), score);
    }

    private static ScopeKey scopeKey(ResultSet row) throws SQLException {
        return new ScopeKey(uuid(row, "subject_id"), uuid(row, "revision_id"),
                ContextKind.valueOf(row.getString("context_kind")), uuid(row, "context_id"),
                row.getLong("context_version"), row.getString("policy_hash"), row.getString("form_key"));
    }

    private <T> Optional<T> one(String query, MapSqlParameterSource args, RowMapper<T> mapper) {
        var rows = query(query, args, mapper);
        require(rows.size() <= 1, CORRUPT);
        return rows.stream().findFirst();
    }

    private <T> List<T> query(String query, MapSqlParameterSource args, RowMapper<T> mapper) {
        var parsed = NamedParameterUtils.parseSqlStatement(query);
        var sql = NamedParameterUtils.substituteNamedParameters(parsed, args);
        return jdbc.getJdbcTemplate().query(sql, bind(parsed, args), mapper);
    }

    private int update(String query, MapSqlParameterSource args) {
        var parsed = NamedParameterUtils.parseSqlStatement(query);
        var sql = NamedParameterUtils.substituteNamedParameters(parsed, args);
        return jdbc.getJdbcTemplate().update(sql, bind(parsed, args));
    }

    private static PreparedStatementSetter bind(ParsedSql parsed, MapSqlParameterSource args) {
        var values = NamedParameterUtils.buildValueArray(parsed, args, null);
        // Direct binding keeps scores and scope identifiers out of Spring's parameter trace.
        return statement -> {
            int index = 1;
            for (var value : values) {
                if (value instanceof Iterable<?> list) {
                    for (var item : list) {
                        if (item instanceof Object[] tuple) {
                            for (var element : tuple) statement.setObject(index++, element);
                        } else {
                            statement.setObject(index++, item);
                        }
                    }
                } else {
                    statement.setObject(index++, value);
                }
            }
        };
    }

    private static MapSqlParameterSource ids(List<UUID> ids) {
        return new MapSqlParameterSource("ids", ids.stream().map(JdbcResultSelectionRepository::bytes).toList());
    }

    private static byte[] bytes(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }

    private static <T, K, V> Map<K, V> indexed(List<T> values, Function<T, K> key, Function<T, V> value) {
        var result = new HashMap<K, V>();
        for (var row : values) require(result.putIfAbsent(key.apply(row), value.apply(row)) == null, CORRUPT);
        return result;
    }

    private static MapSqlParameterSource id(String name, UUID value) {
        return new MapSqlParameterSource(name, value.toString());
    }

    private static UUID uuid(ResultSet row, String column) throws SQLException {
        var value = row.getString(column);
        return value == null ? null : UUID.fromString(value);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var value = row.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime utc(Instant value) { return LocalDateTime.ofInstant(value, ZoneOffset.UTC); }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the Java platform", impossible);
        }
    }
}
