package uk.gegc.quizmaker.features.attempt.infra.repository;

import uk.gegc.quizmaker.features.question.infra.mapping.JdbcDifficultyLevel;
import uk.gegc.quizmaker.features.question.infra.mapping.JdbcTopicIds;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import org.springframework.jdbc.core.namedparam.*;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.*;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraft.Reference;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.DraftCleanup.Candidate;
import uk.gegc.quizmaker.features.attempt.domain.model.draft.DraftCleanup.Progress;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.LifecycleState;
import uk.gegc.quizmaker.features.attempt.domain.repository.AnswerDraftRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.DraftCleanupRepository;
import uk.gegc.quizmaker.features.question.domain.model.*;
import uk.gegc.quizmaker.features.question.domain.model.contract.*;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import static uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraftException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.draft.AnswerDraftException.require;

@Repository
public class JdbcAnswerDraftRepository implements AnswerDraftRepository, DraftCleanupRepository {
    private static final String SECTION_DRAFTS = """
            FROM attempt_form_section_item m
            JOIN attempt_form_item i ON i.form_id=m.form_id AND i.source_item_id=m.source_item_id
            JOIN attempt_answer_draft d ON d.form_id=i.form_id AND d.form_item_id=i.id
            """;
    private static final String SECTION_FILTER = """
            WHERE m.form_id=UUID_TO_BIN(:form) AND m.section_id=UUID_TO_BIN(:section)
              AND d.attempt_id=UUID_TO_BIN(:attempt)
            """;
    private static final String EDITABLE_SECTION = SECTION_FILTER + "AND CAST(d.response_intent AS BINARY) = 'EDITABLE'\n";
    private final NamedParameterJdbcTemplate jdbc;
    public JdbcAnswerDraftRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override public boolean lockSubject(UUID user, UUID attempt) {
        transaction();
        return !jdbc.query("""
                SELECT 1 FROM attempt_participant_subject s FORCE INDEX (ix_attempt_subject_user)
                JOIN users u ON u.user_id=s.user_id
                WHERE s.user_id=UUID_TO_BIN(:user) AND s.attempt_id=UUID_TO_BIN(:attempt)
                  AND s.schema_version=1 AND CAST(s.subject_type AS BINARY)='AUTHENTICATED_USER'
                  AND u.is_active=TRUE AND u.is_deleted=FALSE AND u.username <> 'anonymous' FOR SHARE
                """, Map.of("user", user.toString(), "attempt", attempt.toString()), (r, n) -> true).isEmpty();
    }

    @Override public Scope scope(Reference ref) {
        transaction();
        // One exact item, never the entire bank. Current reads also work inside an older RR snapshot.
        var scopes = jdbc.query("""
                SELECT q.*,b.response_contract_id,b.response_contract_version,b.scoring_contract_id,
                       b.scoring_contract_version,b.binding_hash
                FROM attempt_trace_stream t
                JOIN attempt_form f ON f.id=t.form_id
                JOIN attempt_form_item i ON i.form_id=f.id
                JOIN quiz_revision_items ri ON ri.quiz_revision_id=i.quiz_revision_id AND ri.id=i.source_item_id
                JOIN question_revisions q ON q.id=ri.question_revision_id
                JOIN question_revision_contract_bindings b ON b.question_revision_id=q.id
                WHERE t.attempt_id=UUID_TO_BIN(:attempt) AND t.form_id=UUID_TO_BIN(:form)
                  AND i.id=UUID_TO_BIN(:item) AND q.id=UUID_TO_BIN(:question)
                  AND t.schema_version=1 AND f.schema_version=1
                  AND b.response_contract_id=:contract AND b.response_contract_version=:contractVersion FOR SHARE
                """, parameters(ref), (row, index) -> scope(row));
        require(scopes.size() == 1, NOT_FOUND);
        var scope = scopes.get(0);
        var options = jdbc.query("""
                SELECT * FROM question_option_revisions WHERE question_revision_id=UUID_TO_BIN(:question)
                ORDER BY authored_position FOR SHARE
                """, parameters(ref), (row, index) -> option(row));
        return withOptions(scope, options);
    }

    @Override public Optional<AnswerDraft> read(Reference ref) {
        transaction();
        return jdbc.query("""
                SELECT * FROM attempt_answer_draft
                WHERE attempt_id=UUID_TO_BIN(:attempt) AND form_item_id=UUID_TO_BIN(:item) FOR SHARE
                """, parameters(ref), (r, n) -> {
            var draft = draft(r);
            require(ref.equals(draft.reference()), CORRUPT);
            return draft;
        }).stream().findFirst();
    }

    @Override public List<AnswerDraft> explicitResponses(UUID attemptId) {
        transaction();
        try {
            return jdbc.query("""
                    SELECT * FROM attempt_answer_draft
                    WHERE attempt_id=UUID_TO_BIN(:attempt) AND CAST(response_intent AS BINARY) <> 'DRAFT'
                    """, Map.of("attempt", attemptId.toString()), (r, n) -> draft(r));
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override public List<AnswerDraft> explicitSectionResponses(UUID attemptId, UUID formId, UUID sectionId) {
        transaction();
        try {
            return jdbc.query("SELECT d.* " + SECTION_DRAFTS + SECTION_FILTER + "AND CAST(d.response_intent AS BINARY) <> 'DRAFT'",
                    sectionParameters(attemptId, formId, sectionId), (row, index) -> draft(row));
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override public Map<UUID, Scope> editableSectionScopes(UUID attemptId, UUID formId, UUID sectionId) {
        transaction();
        var params = sectionParameters(attemptId, formId, sectionId);
        var scopes = new HashMap<UUID, Scope>();
        var options = new HashMap<UUID, List<QuestionRevision.Option>>();
        try {
            // The v2 caller holds the attempt lock. Foreign keys tie each draft to the captured
            // form item and question contract. Read immutable evidence in bulk without per-item locks.
            jdbc.query("""
                    SELECT d.form_item_id,q.*,b.response_contract_id,b.response_contract_version,
                           b.scoring_contract_id,b.scoring_contract_version,b.binding_hash
                    """ + SECTION_DRAFTS + """
                    JOIN question_revisions q ON q.id=d.question_revision_id
                    JOIN question_revision_contract_bindings b ON b.question_revision_id=q.id
                    """ + EDITABLE_SECTION, params, row -> {
                require(scopes.put(uuid(row, "form_item_id"), scope(row)) == null, CORRUPT);
            });
            jdbc.query("""
                    SELECT o.* FROM question_option_revisions o
                    JOIN (
                        SELECT DISTINCT d.question_revision_id
                    """ + SECTION_DRAFTS + EDITABLE_SECTION + """
                    ) used ON used.question_revision_id=o.question_revision_id
                    """, params, row -> {
                options.computeIfAbsent(uuid(row, "question_revision_id"), key -> new ArrayList<>()).add(option(row));
            });
            scopes.replaceAll((id, scope) -> withOptions(scope, options.getOrDefault(scope.question().id(), List.of())));
            return scopes;
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        } catch (ContractResolutionException | IllegalArgumentException invalidEvidence) {
            // The queries succeeded, but the stored revision, options or binding cannot be restored.
            throw new AnswerDraftException(CORRUPT);
        }
    }

    private static Map<String, String> sectionParameters(UUID attemptId, UUID formId, UUID sectionId) {
        return Map.of("attempt", attemptId.toString(), "form", formId.toString(), "section", sectionId.toString());
    }

    private static Scope scope(ResultSet row) throws SQLException {
        var binding = new QuestionContractBinding(uuid(row, "id"),
                new ContractVersion(row.getString("response_contract_id"), row.getInt("response_contract_version")),
                new ContractVersion(row.getString("scoring_contract_id"), row.getInt("scoring_contract_version")));
        require(binding.fingerprint().equals(row.getString("binding_hash")), CORRUPT);
        return new Scope(question(row, List.of()), binding);
    }

    private static QuestionRevision.Option option(ResultSet row) throws SQLException {
        return new QuestionRevision.Option(uuid(row, "id"), row.getString("source_key"), row.getInt("authored_position"));
    }

    private static Scope withOptions(Scope scope, List<QuestionRevision.Option> options) {
        var q = scope.question();
        return new Scope(new QuestionRevision(q.id(), q.questionId(), q.schemaVersion(), q.type(), q.difficulty(),
                q.questionText(), q.content(), q.hint(), q.explanation(), q.attachmentUrl(), q.attachmentAssetId(),
                q.createdAt(), options, q.difficultyLevel(), q.topicIds()), scope.binding());
    }

    @Override public Map<UUID, Long> draftVersions(UUID attemptId) {
        transaction();
        return jdbc.query("""
                SELECT form_item_id, row_version FROM attempt_answer_draft WHERE attempt_id=UUID_TO_BIN(:attempt)
                """, Map.of("attempt", attemptId.toString()), rows -> {
            var versions = new HashMap<UUID, Long>();
            while (rows.next()) versions.put(uuid(rows, "form_item_id"), rows.getLong("row_version"));
            return versions;
        });
    }

    private static AnswerDraft draft(ResultSet r) throws SQLException {
        require(r.getInt("schema_version") == 1 && (r.getInt("deleted") == 0 || r.getInt("deleted") == 1), CORRUPT);
        var saved = new Reference(uuid(r, "attempt_id"), uuid(r, "form_id"), uuid(r, "form_item_id"),
                uuid(r, "question_revision_id"), new ContractVersion(r.getString("response_contract_id"),
                r.getInt("response_contract_version")));
        try {
            return new AnswerDraft(saved, r.getLong("row_version"), r.getBoolean("deleted")
                    ? AnswerDraft.Status.DELETED : AnswerDraft.Status.PRESENT, r.getString("normalized_response"),
                    r.getTimestamp("created_at").toInstant(), r.getTimestamp("updated_at").toInstant(),
                    AnswerDraft.Intent.valueOf(r.getString("response_intent")));
        } catch (IllegalArgumentException | AnswerDraftException invalid) {
            throw new AnswerDraftException(CORRUPT);
        }
    }

    @Override public boolean accepted(Reference ref) {
        transaction();
        return !jdbc.query("""
                SELECT 1 FROM attempt_accepted_response
                WHERE attempt_id=UUID_TO_BIN(:attempt) AND form_item_id=UUID_TO_BIN(:item) FOR SHARE
                """, parameters(ref), (r, n) -> true).isEmpty();
    }

    @Override public void insert(AnswerDraft draft) {
        transaction();
        jdbc.update("""
                INSERT INTO attempt_answer_draft (attempt_id,form_item_id,schema_version,form_id,question_revision_id,
                    response_contract_id,response_contract_version,row_version,deleted,normalized_response,created_at,updated_at,response_intent)
                VALUES (UUID_TO_BIN(:attempt),UUID_TO_BIN(:item),1,UUID_TO_BIN(:form),UUID_TO_BIN(:question),
                    :contract,:contractVersion,:version,:deleted,:value,:created,:updated,:intent)
                """, parameters(draft));
    }

    @Override public boolean compareAndSet(long expected, AnswerDraft draft) {
        transaction();
        return jdbc.update("""
                UPDATE attempt_answer_draft SET row_version=:version,deleted=:deleted,normalized_response=:value,updated_at=:updated,
                    response_intent=:intent
                WHERE attempt_id=UUID_TO_BIN(:attempt) AND form_item_id=UUID_TO_BIN(:item) AND row_version=:expected
                """, parameters(draft).addValue("expected", expected)) == 1;
    }

    @Override
    public void beginSweep(UUID sweepId, UUID attemptId) {
        transaction();
        jdbc.update("""
                INSERT INTO attempt_answer_draft_cleanup
                    (sweep_id, attempt_id, after_item_id, examined_count, removed_count, complete)
                VALUES (UUID_TO_BIN(:sweep), UUID_TO_BIN(:attempt), NULL, 0, 0, FALSE)
                ON DUPLICATE KEY UPDATE sweep_id = sweep_id
                """, Map.of("sweep", sweepId.toString(), "attempt", attemptId.toString()));
    }

    @Override
    public Optional<Progress> lockProgress(UUID sweepId, UUID attemptId) {
        transaction();
        return jdbc.query("""
                SELECT after_item_id, examined_count, removed_count, complete
                FROM attempt_answer_draft_cleanup
                WHERE sweep_id=UUID_TO_BIN(:sweep) AND attempt_id=UUID_TO_BIN(:attempt) FOR UPDATE
                """, Map.of("sweep", sweepId.toString(), "attempt", attemptId.toString()), (row, index) ->
                new Progress(uuid(row, "after_item_id"), row.getLong("examined_count"),
                        row.getLong("removed_count"), row.getBoolean("complete"))).stream().findFirst();
    }

    @Override
    public void saveProgress(UUID sweepId, Progress progress) {
        transaction();
        var params = new MapSqlParameterSource("sweep", sweepId.toString())
                .addValue("afterItem", progress.afterItem() == null ? null : progress.afterItem().toString())
                .addValue("examined", progress.examined()).addValue("removed", progress.removed())
                .addValue("complete", progress.complete());
        require(jdbc.update("""
                UPDATE attempt_answer_draft_cleanup
                SET after_item_id=UUID_TO_BIN(:afterItem), examined_count=:examined, removed_count=:removed, complete=:complete
                WHERE sweep_id=UUID_TO_BIN(:sweep)
                """, params) == 1, CORRUPT);
    }

    @Override
    public List<Candidate> scan(UUID attemptId, UUID afterItem, int limit) {
        transaction();
        var params = new MapSqlParameterSource("attempt", attemptId.toString()).addValue("limit", limit);
        String keyset = "";
        if (afterItem != null) {
            keyset = " AND form_item_id > UUID_TO_BIN(:afterItem)";
            params.addValue("afterItem", afterItem.toString());
        }
        return jdbc.query("""
                SELECT form_item_id, form_id, question_revision_id, schema_version, response_contract_id,
                       response_contract_version, row_version, response_intent, updated_at
                FROM attempt_answer_draft WHERE attempt_id=UUID_TO_BIN(:attempt)
                """ + keyset + " ORDER BY form_item_id LIMIT :limit", params, (row, index) -> {
            require(row.getInt("schema_version") == 1, CORRUPT);
            var reference = new Reference(attemptId, uuid(row, "form_id"), uuid(row, "form_item_id"),
                    uuid(row, "question_revision_id"),
                    new ContractVersion(row.getString("response_contract_id"), row.getInt("response_contract_version")));
            return new Candidate(reference, row.getLong("row_version"), AnswerDraft.Intent.valueOf(row.getString("response_intent")),
                    row.getObject("updated_at", LocalDateTime.class).toInstant(ZoneOffset.UTC));
        });
    }

    @Override
    public boolean hasExactAcceptedResponse(Candidate draft) {
        transaction();
        return !jdbc.query("""
                SELECT 1 FROM attempt_accepted_response
                WHERE attempt_id=UUID_TO_BIN(:attempt) AND form_item_id=UUID_TO_BIN(:item)
                  AND schema_version=1 AND form_id=UUID_TO_BIN(:form) AND question_revision_id=UUID_TO_BIN(:question)
                  AND response_contract_id=:contract AND response_contract_version=:contractVersion
                """, parameters(draft.reference()), (row, index) -> true).isEmpty();
    }

    @Override
    public boolean hasResolvedSubmission(Candidate draft, LifecycleState attempt) {
        transaction();
        var params = parameters(draft.reference()).addValue("version", attempt.rowVersion())
                .addValue("submitted", LocalDateTime.ofInstant(attempt.submittedAt(), ZoneOffset.UTC));
        return !jdbc.query("""
                SELECT 1 FROM attempt_submission s
                JOIN attempt_finalization_intent i ON i.submission_id=s.id AND i.attempt_id=s.attempt_id
                WHERE s.attempt_id=UUID_TO_BIN(:attempt) AND s.form_id=UUID_TO_BIN(:form)
                  AND s.schema_version=1 AND i.schema_version=1 AND s.state_version=:version AND s.submitted_at=:submitted
                """, params, (row, index) -> true).isEmpty();
    }

    @Override
    public boolean deleteExact(Candidate draft) {
        transaction();
        var params = parameters(draft.reference()).addValue("version", draft.version())
                .addValue("intent", draft.intent().name())
                .addValue("updated", LocalDateTime.ofInstant(draft.updatedAt(), ZoneOffset.UTC));
        return jdbc.update("""
                DELETE FROM attempt_answer_draft
                WHERE attempt_id=UUID_TO_BIN(:attempt) AND form_item_id=UUID_TO_BIN(:item)
                  AND schema_version=1 AND form_id=UUID_TO_BIN(:form) AND question_revision_id=UUID_TO_BIN(:question)
                  AND response_contract_id=:contract AND response_contract_version=:contractVersion
                  AND row_version=:version AND response_intent=:intent AND updated_at=:updated
                """, params) == 1;
    }

    private static MapSqlParameterSource parameters(Reference r) {
        return new MapSqlParameterSource("attempt", r.attemptId().toString()).addValue("form", r.formId().toString())
                .addValue("item", r.formItemId().toString()).addValue("question", r.questionRevisionId().toString())
                .addValue("contract", r.responseContract().id()).addValue("contractVersion", r.responseContract().version());
    }
    private static MapSqlParameterSource parameters(AnswerDraft d) {
        return parameters(d.reference()).addValue("version", d.version()).addValue("deleted", d.status() == AnswerDraft.Status.DELETED)
                .addValue("value", PrivateSqlText.of(d.normalizedResponse())).addValue("created", Timestamp.from(d.createdAt()))
                .addValue("updated", Timestamp.from(d.updatedAt())).addValue("intent", d.intent().name());
    }
    private static QuestionRevision question(ResultSet r, List<QuestionRevision.Option> options) throws SQLException {
        var difficulty = Difficulty.valueOf(r.getString("difficulty"));
        return new QuestionRevision(uuid(r, "id"), uuid(r, "question_id"), r.getInt("schema_version"),
                QuestionType.valueOf(r.getString("question_type")), difficulty,
                r.getString("question_text"), r.getString("content"), r.getString("hint"), r.getString("explanation"),
                r.getString("attachment_url"), uuid(r, "attachment_asset_id"), r.getTimestamp("created_at").toInstant(), options,
                JdbcDifficultyLevel.read(r, difficulty), JdbcTopicIds.read(r));
    }
    private static UUID uuid(ResultSet r, String name) throws SQLException {
        byte[] b = r.getBytes(name);
        if (b == null) return null;
        require(b.length == 16, CORRUPT);
        var buffer = java.nio.ByteBuffer.wrap(b);
        return new UUID(buffer.getLong(), buffer.getLong());
    }
    private static void transaction() {
        // No repository transaction interceptor: the owning template sanitizes before rollback logging.
        require(TransactionSynchronizationManager.isActualTransactionActive(), UNAVAILABLE);
    }
}
