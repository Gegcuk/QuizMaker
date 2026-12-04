package uk.gegc.quizmaker.features.quiz.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion;
import uk.gegc.quizmaker.features.question.domain.model.contract.RubricContract;
import uk.gegc.quizmaker.features.question.domain.model.contract.RubricValidationException;
import uk.gegc.quizmaker.features.question.infra.contract.RubricContractJson;
import uk.gegc.quizmaker.features.quiz.application.QuizRubricAuthoring.Draft;
import uk.gegc.quizmaker.features.quiz.application.QuizRubricAuthoring.Published;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRubricRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.Reason.INVALID_RETAINED_REVISION;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcQuizRubricRepository implements QuizRubricRepository {
    private static final String SCOPE = "d.quiz_id=UUID_TO_BIN(:quiz) AND d.question_id=UUID_TO_BIN(:question)";
    private static final String PUBLICATION = """
            SELECT d.*, p.id AS rubric_id, p.question_revision_id, p.published_at
            FROM author_rubric_drafts d JOIN author_rubric_publications p
                ON p.quiz_id=d.quiz_id AND p.question_id=d.question_id AND p.draft_version=d.draft_version
            WHERE
            """;
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcQuizRubricRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean containsSource(UUID quizId, UUID questionId, UUID quizRevisionId, UUID questionRevisionId) {
        var parameters = scope(quizId, questionId).addValue("quizRevision", quizRevisionId.toString())
                .addValue("questionRevision", questionRevisionId.toString());
        return safe(() -> !jdbc.query("""
                SELECT 1 FROM quiz_publications p JOIN question_revisions q ON q.id=UUID_TO_BIN(:questionRevision)
                WHERE p.quiz_id=UUID_TO_BIN(:quiz) AND p.revision_id=UUID_TO_BIN(:quizRevision)
                  AND q.question_id=UUID_TO_BIN(:question)
                  AND EXISTS (SELECT 1 FROM quiz_revision_items i WHERE i.quiz_revision_id=p.revision_id
                              AND i.question_revision_id=q.id)
                """, parameters, (rs, index) -> true).isEmpty());
    }

    @Override
    public Optional<ContractVersion> boundResponse(UUID sourceQuestionRevisionId) {
        return safe(() -> jdbc.query("""
                SELECT response_contract_id, response_contract_version FROM question_revision_contract_bindings
                WHERE question_revision_id=UUID_TO_BIN(:source)
                """, Map.of("source", sourceQuestionRevisionId.toString()),
                (rs, index) -> new ContractVersion(rs.getString(1), rs.getInt(2))).stream().findFirst());
    }

    @Override
    public Optional<Draft> current(UUID quizId, UUID questionId) {
        return safe(() -> jdbc.query("SELECT d.* FROM author_rubric_drafts d WHERE " + SCOPE
                + " ORDER BY d.draft_version DESC LIMIT 1", scope(quizId, questionId),
                (rs, index) -> draft(rs)).stream().findFirst());
    }

    @Override
    public Optional<Draft> saveReceipt(UUID quizId, UUID questionId, UUID commandId) {
        return safe(() -> jdbc.query("SELECT d.* FROM author_rubric_drafts d WHERE " + SCOPE
                + " AND d.command_id=UUID_TO_BIN(:command)", scope(quizId, questionId).addValue("command", commandId.toString()),
                (rs, index) -> draft(rs)).stream().findFirst());
    }

    @Override
    public Optional<Published> publicationReceipt(UUID quizId, UUID questionId, UUID commandId) {
        return safe(() -> jdbc.query(PUBLICATION + SCOPE + " AND p.command_id=UUID_TO_BIN(:command)",
                scope(quizId, questionId).addValue("command", commandId.toString()),
                (rs, index) -> publication(rs)).stream().findFirst());
    }

    @Override
    public Optional<Published> published(UUID quizId, UUID questionId, UUID rubricVersionId) {
        return safe(() -> jdbc.query(PUBLICATION + SCOPE + " AND p.id=UUID_TO_BIN(:rubricId)",
                scope(quizId, questionId).addValue("rubricId", rubricVersionId.toString()),
                (rs, index) -> publication(rs)).stream().findFirst());
    }

    @Override
    public boolean alreadyPublished(UUID quizId, UUID questionId, long draftVersion) {
        return safe(() -> !jdbc.query("""
                SELECT 1 FROM author_rubric_publications
                WHERE quiz_id=UUID_TO_BIN(:quiz) AND question_id=UUID_TO_BIN(:question) AND draft_version=:version
                """, scope(quizId, questionId).addValue("version", draftVersion), (rs, index) -> true).isEmpty());
    }

    @Override
    public void insertDraft(UUID quizId, UUID questionId, UUID commandId, UUID authorId, Draft draft) {
        safe(() -> jdbc.update("""
                INSERT INTO author_rubric_drafts (quiz_id, question_id, draft_version, command_id, author_id,
                  source_quiz_revision_id, source_question_revision_id, scoring_id, scoring_version,
                  canonical_rubric, rubric_hash, created_at)
                VALUES (UUID_TO_BIN(:quiz), UUID_TO_BIN(:question), :version, UUID_TO_BIN(:command), UUID_TO_BIN(:author),
                  UUID_TO_BIN(:quizRevision), UUID_TO_BIN(:questionRevision), :scoringId, :scoringVersion,
                  :rubric, UNHEX(:hash), :createdAt)
                """, scope(quizId, questionId).addValue("version", draft.version())
                .addValue("command", commandId.toString()).addValue("author", authorId.toString())
                .addValue("quizRevision", draft.sourceQuizRevisionId().toString())
                .addValue("questionRevision", draft.sourceQuestionRevisionId().toString())
                .addValue("scoringId", draft.scoringContract().id()).addValue("scoringVersion", draft.scoringContract().version())
                .addValue("rubric", PrivateSqlText.of(RubricContractJson.encode(draft.rubric())))
                .addValue("hash", draft.rubricHash()).addValue("createdAt", Timestamp.from(draft.createdAt()))));
    }

    @Override
    public void insertPublication(UUID quizId, UUID questionId, UUID commandId, UUID authorId, Published publication) {
        safe(() -> jdbc.update("""
                INSERT INTO author_rubric_publications (id, quiz_id, question_id, draft_version, command_id, author_id,
                  question_revision_id, published_at)
                VALUES (UUID_TO_BIN(:id), UUID_TO_BIN(:quiz), UUID_TO_BIN(:question), :version, UUID_TO_BIN(:command),
                  UUID_TO_BIN(:author), UUID_TO_BIN(:questionRevision), :publishedAt)
                """, scope(quizId, questionId).addValue("id", publication.rubricVersionId().toString())
                .addValue("version", publication.draft().version()).addValue("command", commandId.toString())
                .addValue("author", authorId.toString()).addValue("questionRevision", publication.questionRevisionId().toString())
                .addValue("publishedAt", Timestamp.from(publication.publishedAt()))));
    }

    private static <T> T safe(Supplier<T> action) {
        try {
            return action.get();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private static MapSqlParameterSource scope(UUID quizId, UUID questionId) {
        return new MapSqlParameterSource("quiz", quizId.toString()).addValue("question", questionId.toString());
    }

    private static Draft draft(ResultSet rs) throws SQLException {
        try {
            var rubric = RubricContractJson.decode(rs.getString("canonical_rubric"));
            String hash = HexFormat.of().formatHex(rs.getBytes("rubric_hash"));
            PublicationException.require(hash.equals(RubricContractJson.fingerprint(rubric)), INVALID_RETAINED_REVISION);
            return new Draft(rs.getLong("draft_version"), uuid(rs, "source_quiz_revision_id"),
                    uuid(rs, "source_question_revision_id"), new ContractVersion(rs.getString("scoring_id"),
                    rs.getInt("scoring_version")), rubric, hash, rs.getTimestamp("created_at").toInstant());
        } catch (RubricValidationException | ContractResolutionException failure) {
            throw new PublicationException(INVALID_RETAINED_REVISION);
        }
    }

    private static Published publication(ResultSet rs) throws SQLException {
        Draft retained = draft(rs);
        PublicationException.require(RubricContract.SCORING_CONTRACT.equals(retained.scoringContract()),
                INVALID_RETAINED_REVISION);
        return new Published(uuid(rs, "rubric_id"), uuid(rs, "question_revision_id"), retained,
                rs.getTimestamp("published_at").toInstant());
    }

    private static UUID uuid(ResultSet rs, String column) throws SQLException {
        var bytes = java.nio.ByteBuffer.wrap(rs.getBytes(column));
        return new UUID(bytes.getLong(), bytes.getLong());
    }
}
