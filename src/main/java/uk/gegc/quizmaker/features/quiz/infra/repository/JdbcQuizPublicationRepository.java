package uk.gegc.quizmaker.features.quiz.infra.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.DifficultyLevel;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication.*;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;
import uk.gegc.quizmaker.features.tag.domain.model.TopicTag;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.*;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcQuizPublicationRepository implements QuizPublicationRepository {
    private final NamedParameterJdbcTemplate sql;
    private static final String REVISION = """
            BIN_TO_UUID(p.revision_id) revision_id, BIN_TO_UUID(p.quiz_id) quiz_id,
            BIN_TO_UUID(p.published_by) published_by, p.canonical_version, p.content_hash, p.published_at
            """;
    private static final String IMAGES = """
            SELECT BIN_TO_UUID(i.question_revision_id) question_id, BIN_TO_UUID(i.asset_id) asset_id,
                   BIN_TO_UUID(i.binding_id) binding_id, BIN_TO_UUID(i.image_version_id) version_id,
                   v.object_key, v.mime_type, v.size_bytes, v.width, v.height
            FROM quiz_revision_images i LEFT JOIN saved_image_versions v ON v.id=i.image_version_id AND v.ready=TRUE
            WHERE i.quiz_revision_id=UUID_TO_BIN(:quiz)
            """;
    public JdbcQuizPublicationRepository(NamedParameterJdbcTemplate sql) { this.sql = sql; }

    @Override public Optional<Actor> actor(String principal) {
        return safe(() -> {
            UUID id;
            try { id = UUID.fromString(principal); } catch (IllegalArgumentException failure) { id = null; }
            var parameters = new MapSqlParameterSource("principal", PrivateSqlText.of(principal))
                    .addValue("id", id == null ? null : PrivateSqlText.of(id.toString()));
            var users = sql.query("""
                    SELECT BIN_TO_UUID(user_id) id FROM users
                    WHERE (username=:principal OR email=:principal OR user_id=UUID_TO_BIN(:id))
                      AND is_active=TRUE AND is_deleted=FALSE FOR SHARE
                    """, parameters, (rs, row) -> uuid(rs, "id"));
            return users.size() == 1 ? Optional.of(actorWithLockedPermissions(users.get(0))) : Optional.empty();
        });
    }

    @Override public Optional<Actor> actorById(UUID userId) {
        return safe(() -> sql.query("""
                SELECT BIN_TO_UUID(user_id) id FROM users
                WHERE user_id=UUID_TO_BIN(:id) AND is_active=TRUE AND is_deleted=FALSE FOR SHARE
                """, Map.of("id", PrivateSqlText.of(userId.toString())), (rs, row) -> uuid(rs, "id"))
                .stream().findFirst().map(this::actorWithLockedPermissions));
    }

    @Override public boolean lockOwnedQuiz(UUID quizId, UUID ownerId) {
        return safe(() -> !sql.query("""
                SELECT 1 FROM quizzes WHERE quiz_id=UUID_TO_BIN(:quiz) AND creator_id=UUID_TO_BIN(:owner) AND is_deleted=FALSE
                FOR SHARE
                """, Map.of("quiz", PrivateSqlText.of(quizId.toString()), "owner", PrivateSqlText.of(ownerId.toString())),
                (row, index) -> true).isEmpty());
    }

    private Actor actorWithLockedPermissions(UUID userId) {
        // Lock membership and permission rows through commit; use current SQL, never cached User.roles.
        var names = sql.query("""
                SELECT p.permission_name FROM user_roles ur
                JOIN role_permissions rp ON rp.role_id=ur.role_id
                JOIN permissions p ON p.permission_id=rp.permission_id
                WHERE ur.user_id=UUID_TO_BIN(:id) FOR SHARE
                """, Map.of("id", PrivateSqlText.of(userId.toString())), (rs, row) -> rs.getString(1));
        return new Actor(userId, new HashSet<>(names));
    }

    @Override public Optional<Draft> draft(UUID quizId, boolean exclusive) {
        return safe(() -> sql.query("""
                SELECT BIN_TO_UUID(quiz_id) id, BIN_TO_UUID(creator_id) owner_id, title, description,
                       visibility, estimated_time_min FROM quizzes
                WHERE quiz_id=UUID_TO_BIN(:quiz) AND is_deleted=FALSE
                """ + (exclusive ? " FOR UPDATE" : " FOR SHARE"),
                Map.of("quiz", PrivateSqlText.of(quizId.toString())), (rs, row) ->
                new Draft(uuid(rs, "id"), uuid(rs, "owner_id"), rs.getString("title"),
                        rs.getString("description"), rs.getString("visibility"), rs.getInt("estimated_time_min")))
                .stream().findFirst());
    }

    @Override public List<Question> lockQuestions(UUID quizId) {
        var members = sql.query("""
                SELECT BIN_TO_UUID(question_id) id FROM quiz_questions
                WHERE quiz_id=UUID_TO_BIN(:quiz) ORDER BY question_id FOR UPDATE
                """, ids(quizId), (rs, row) -> uuid(rs, "id"));
        List<Question> result = new ArrayList<>();
        for (int start = 0; start < members.size(); start += 500) {
            var part = members.subList(start, Math.min(start + 500, members.size())).stream().map(id ->
                    java.nio.ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array()).toList();
            var locked = sql.query("""
                    SELECT BIN_TO_UUID(id) id, type, difficulty, difficulty_scale_version, difficulty_grade,
                           question, content, hint, explanation,
                           attachment_url, BIN_TO_UUID(attachment_asset_id) attachment_asset_id
                    FROM questions WHERE id IN (:ids) AND is_deleted=FALSE ORDER BY id FOR UPDATE
                    """, Map.of("ids", part), (rs, row) -> {
                var difficulty = Difficulty.valueOf(rs.getString("difficulty"));
                return new Question(uuid(rs, "id"), QuestionType.valueOf(rs.getString("type")), difficulty,
                        rs.getString("question"), rs.getString("content"), rs.getString("hint"),
                        rs.getString("explanation"), rs.getString("attachment_url"), uuid(rs, "attachment_asset_id"),
                        DifficultyLevel.stored(difficulty, rs.getString("difficulty_scale_version"),
                                rs.getObject("difficulty_grade", Integer.class)));
            });
            // All binding writers lock the question first. Read after acquiring those locks.
            Map<UUID, List<TopicTag.Reference>> topics = new HashMap<>();
            sql.query("""
                    SELECT BIN_TO_UUID(b.question_id) question_id, BIN_TO_UUID(b.topic_id) topic_id,
                           t.scope_kind, BIN_TO_UUID(t.scope_id) scope_id
                    FROM question_topic_bindings b LEFT JOIN topic_tags t ON t.id=b.topic_id
                    WHERE b.question_id IN (:ids) ORDER BY b.question_id,b.topic_id FOR SHARE
                    """, Map.of("ids", part), rs -> {
                var scope = new TopicTag.Scope(TopicTag.Kind.valueOf(rs.getString("scope_kind")), uuid(rs, "scope_id"));
                topics.computeIfAbsent(uuid(rs, "question_id"), ignored -> new ArrayList<>())
                        .add(new TopicTag.Reference(uuid(rs, "topic_id"), scope));
            });
            for (var q : locked) result.add(!topics.containsKey(q.id()) ? q : new Question(q.id(), q.type(),
                    q.difficulty(), q.text(), q.content(), q.hint(), q.explanation(), q.attachmentUrl(),
                    q.attachmentAssetId(), q.difficultyLevel(), topics.get(q.id())));
        }
        return result;
    }

    @Override public Optional<Current> current(UUID quizId) {
        return sql.query("SELECT h.publication_version, " + REVISION + """
                 FROM quiz_publication_heads h JOIN quiz_publications p ON p.revision_id=h.revision_id
                 WHERE h.quiz_id=UUID_TO_BIN(:quiz)
                """, ids(quizId), (rs, row) -> new Current(rs.getLong("publication_version"), revision(rs))).stream().findFirst();
    }

    @Override public Optional<Receipt> receipt(UUID quizId, UUID actorId, UUID commandId) {
        return sql.query("SELECT r.request_hash, r.publication_version, " + REVISION + """
                 FROM quiz_publication_receipts r JOIN quiz_publications p ON p.revision_id=r.revision_id
                 WHERE r.quiz_id=UUID_TO_BIN(:quiz) AND r.actor_id=UUID_TO_BIN(:actor) AND r.command_id=UUID_TO_BIN(:command)
                """, ids(quizId).addValue("actor", actorId.toString()).addValue("command", commandId.toString()),
                (rs, row) -> new Receipt(rs.getString("request_hash"), new Current(rs.getLong("publication_version"), revision(rs))))
                .stream().findFirst();
    }

    @Override public Optional<Revision> findContent(UUID quizId, String hash) {
        return sql.query("SELECT " + REVISION + " FROM quiz_publications p WHERE p.quiz_id=UUID_TO_BIN(:quiz) AND p.content_hash=:hash AND p.canonical_version=1",
                ids(quizId).addValue("hash", hash), (rs, row) -> revision(rs)).stream().findFirst();
    }

    @Override public Optional<Revision> revision(UUID quizId, UUID revisionId) {
        return safe(() -> sql.query("SELECT " + REVISION + " FROM quiz_publications p WHERE p.quiz_id=UUID_TO_BIN(:quiz) AND p.revision_id=UUID_TO_BIN(:revision)",
                ids(quizId).addValue("revision", revisionId.toString()), (rs, row) -> revision(rs)).stream().findFirst());
    }

    @Override
    public Optional<RevisionItems> revisionItems(UUID quizId, UUID revisionId) {
        return safe(() -> sql.query("""
                SELECT r.schema_version, BIN_TO_UUID(i.question_revision_id) AS question_revision_id
                FROM quiz_revisions r JOIN quiz_revision_items i ON i.quiz_revision_id = r.id
                WHERE r.quiz_id = UUID_TO_BIN(:quiz) AND r.id = UUID_TO_BIN(:revision)
                ORDER BY i.authored_position
                """, ids(quizId).addValue("revision", revisionId.toString()), rows -> {
            if (!rows.next()) {
                return Optional.empty();
            }
            int schemaVersion = rows.getInt("schema_version");
            List<UUID> questions = new ArrayList<>();
            do {
                questions.add(uuid(rows, "question_revision_id"));
            } while (rows.next());
            return Optional.of(new RevisionItems(schemaVersion, questions));
        }));
    }

    @Override public void insert(Revision revision, List<Image> images) {
        sql.update("""
                INSERT INTO quiz_publications (revision_id, quiz_id, published_by, canonical_version, content_hash, published_at)
                VALUES (UUID_TO_BIN(:revision), UUID_TO_BIN(:quiz), UUID_TO_BIN(:actor), :format, :hash, :time)
                """, ids(revision.quizId()).addValue("revision", revision.id().toString())
                .addValue("actor", revision.publishedBy().toString()).addValue("format", revision.canonicalVersion())
                .addValue("hash", revision.contentHash()).addValue("time", Timestamp.from(revision.publishedAt())));
        for (int start = 0; start < images.size(); start += 500) {
            var parameters = images.subList(start, Math.min(start + 500, images.size())).stream().map(image ->
                    new MapSqlParameterSource("quiz", revision.id().toString()).addValue("question", image.questionRevisionId().toString())
                            .addValue("asset", image.assetId().toString()).addValue("binding", image.bindingId().toString())
                            .addValue("version", image.versionId().toString())).toArray(MapSqlParameterSource[]::new);
            sql.batchUpdate("""
                    INSERT INTO quiz_revision_images (quiz_revision_id, question_revision_id, asset_id, binding_id, image_version_id)
                    VALUES (UUID_TO_BIN(:quiz), UUID_TO_BIN(:question), UUID_TO_BIN(:asset), UUID_TO_BIN(:binding), UUID_TO_BIN(:version))
                    """, parameters);
        }
    }

    @Override public void pointTo(UUID quizId, Current publication) {
        sql.update("""
                INSERT INTO quiz_publication_heads (quiz_id, revision_id, publication_version)
                VALUES (UUID_TO_BIN(:quiz), UUID_TO_BIN(:revision), :version)
                ON DUPLICATE KEY UPDATE revision_id=VALUES(revision_id), publication_version=VALUES(publication_version)
                """, ids(quizId).addValue("revision", publication.revision().id().toString()).addValue("version", publication.version()));
    }

    @Override public void record(Command command, UUID actorId, String hash, Current publication, Instant recordedAt) {
        sql.update("""
                INSERT INTO quiz_publication_receipts (quiz_id, actor_id, command_id, request_hash, revision_id, publication_version, recorded_at)
                VALUES (UUID_TO_BIN(:quiz), UUID_TO_BIN(:actor), UUID_TO_BIN(:command), :hash, UUID_TO_BIN(:revision), :version, :time)
                """, ids(command.quizId()).addValue("actor", actorId.toString()).addValue("command", command.commandId().toString())
                .addValue("hash", hash).addValue("revision", publication.revision().id().toString())
                .addValue("version", publication.version()).addValue("time", Timestamp.from(recordedAt)));
    }

    @Override public Page<Revision> history(UUID quizId, int page, int size) {
        var parameters = ids(quizId).addValue("size", size).addValue("offset", (long) page * size);
        var content = sql.query("SELECT " + REVISION + """
                 FROM quiz_publications p WHERE p.quiz_id=UUID_TO_BIN(:quiz)
                 ORDER BY p.published_at DESC, p.revision_id DESC LIMIT :size OFFSET :offset
                """, parameters, (rs, row) -> revision(rs));
        Long count = sql.queryForObject("SELECT COUNT(*) FROM quiz_publications WHERE quiz_id=UUID_TO_BIN(:quiz)", parameters, Long.class);
        return new PageImpl<>(content, PageRequest.of(page, size), Objects.requireNonNull(count));
    }

    @Override public List<Image> images(UUID revisionId) {
        return readImages("", ids(revisionId));
    }

    @Override public List<DisplayImage> displayImages(UUID revisionId, Set<UUID> questionRevisionIds) {
        if (questionRevisionIds.isEmpty()) return List.of();
        var questions = questionRevisionIds.stream().map(id -> ByteBuffer.allocate(16)
                .putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array()).toList();
        return safe(() -> sql.query("""
                SELECT BIN_TO_UUID(i.question_revision_id) question_id, BIN_TO_UUID(i.asset_id) asset_id,
                       BIN_TO_UUID(i.image_version_id) version_id,
                       CASE WHEN v.ready THEN v.object_key END ready_object_key, v.mime_type, v.size_bytes
                FROM quiz_revision_images i JOIN saved_image_versions v
                  ON v.id=i.image_version_id AND v.asset_id=i.asset_id
                WHERE i.quiz_revision_id=UUID_TO_BIN(:quiz) AND i.question_revision_id IN (:questions)
                """,
                ids(revisionId).addValue("questions", questions), (rs, row) -> new DisplayImage(
                        uuid(rs, "question_id"), uuid(rs, "asset_id"), uuid(rs, "version_id"),
                        rs.getString("ready_object_key"), rs.getString("mime_type"), rs.getLong("size_bytes"))));
    }

    private List<Image> readImages(String filter, MapSqlParameterSource parameters) {
        return safe(() -> sql.query(IMAGES + filter + " ORDER BY i.question_revision_id, i.asset_id",
                parameters, (rs, row) -> new Image(uuid(rs, "question_id"), uuid(rs, "asset_id"),
                uuid(rs, "binding_id"), uuid(rs, "version_id"), rs.getString("object_key"), rs.getString("mime_type"),
                rs.getLong("size_bytes"), rs.getInt("width"), rs.getInt("height"))));
    }

    /** Discard driver diagnostics before this repository's transaction proxy formats a failure. */
    private static <T> T safe(java.util.function.Supplier<T> action) {
        try { return action.get(); }
        catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    private static Revision revision(ResultSet rs) throws SQLException {
        return new Revision(uuid(rs, "revision_id"), uuid(rs, "quiz_id"), uuid(rs, "published_by"),
                rs.getInt("canonical_version"), rs.getString("content_hash"), rs.getTimestamp("published_at").toInstant());
    }
    private static MapSqlParameterSource ids(UUID quizId) { return new MapSqlParameterSource("quiz", quizId.toString()); }
    private static UUID uuid(ResultSet rs, String name) throws SQLException {
        String value = rs.getString(name); return value == null ? null : UUID.fromString(value);
    }
}
