package uk.gegc.quizmaker.features.question.infra.translation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.question.application.PublishedTranslationReader;
import uk.gegc.quizmaker.features.question.domain.model.translation.TranslationException;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionTranslationRepository;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import static uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.*;
import static uk.gegc.quizmaker.features.question.domain.model.translation.TranslationException.Reason.*;

@Repository
public class JdbcQuestionTranslationRepository implements QuestionTranslationRepository, PublishedTranslationReader {
    private static final TypeReference<List<Key>> MISSING_FIELDS = new TypeReference<>() { };
    private static final String READ = """
            SELECT BIN_TO_UUID(id) AS id, language, version, schema_version, complete, material, created_at
            FROM question_translation_versions WHERE question_revision_id=UUID_TO_BIN(:revision)
            """;
    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper json;

    public JdbcQuestionTranslationRepository(NamedParameterJdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void lockStream(UUID revision) {
        // Serialize this translation stream without upgrading any source question lock.
        jdbc.update("""
                INSERT INTO question_translation_streams (question_revision_id) VALUES (UUID_TO_BIN(:revision))
                ON DUPLICATE KEY UPDATE question_revision_id=question_revision_id
                """, Map.of("revision", revision.toString()));
    }

    @Override
    public Optional<Version> byCommand(UUID revision, UUID command) {
        return jdbc.query(READ + " AND command_id=UUID_TO_BIN(:command)",
                Map.of("revision", revision.toString(), "command", command.toString()), this::version).stream().findFirst();
    }

    @Override
    public Optional<Version> find(UUID revision, String language, UUID id) {
        var p = stream(revision, language);
        var predicate = id == null ? " ORDER BY version DESC LIMIT 1" : " AND id=UUID_TO_BIN(:id)";
        if (id != null) p.addValue("id", id.toString());
        return jdbc.query(READ + " AND language=:language" + predicate, p, this::version).stream().findFirst();
    }

    @Override
    public int currentVersion(UUID revision, String language) {
        return jdbc.queryForObject("""
                SELECT COALESCE(MAX(version), 0) FROM question_translation_versions
                WHERE question_revision_id=UUID_TO_BIN(:revision) AND language=:language
                """, stream(revision, language), Integer.class);
    }

    @Override
    public List<Language> languages(UUID revision) {
        return jdbc.query("""
                SELECT v.language, BIN_TO_UUID(v.id) AS id, v.version, v.complete
                FROM (SELECT language, MAX(version) AS version FROM question_translation_versions
                      WHERE question_revision_id=UUID_TO_BIN(:revision) GROUP BY language) h
                JOIN question_translation_versions v ON v.question_revision_id=UUID_TO_BIN(:revision)
                    AND v.language=h.language AND v.version=h.version
                ORDER BY v.language
                """, Map.of("revision", revision.toString()), (row, n) -> new Language(
                row.getString("language"), UUID.fromString(row.getString("id")), row.getInt("version"),
                row.getBoolean("complete") ? Status.COMPLETE : Status.INCOMPLETE));
    }

    @Override
    public List<Head> latest(Set<UUID> revisions, Set<String> languages) {
        if (revisions.isEmpty() || languages.isEmpty()) return List.of();
        return jdbc.query("""
                SELECT BIN_TO_UUID(v.question_revision_id) AS revision, BIN_TO_UUID(v.id) AS id,
                       v.language, v.complete, v.schema_version,
                       CASE WHEN NOT v.complete THEN JSON_EXTRACT(v.material, '$.missingFields') END AS missing_fields
                FROM (
                    SELECT question_revision_id, language, MAX(version) AS version
                    FROM question_translation_versions
                    WHERE question_revision_id IN (:revisions) AND language IN (:languages)
                    GROUP BY question_revision_id, language
                ) h
                JOIN question_translation_versions v USING (question_revision_id, language, version)
                """, Map.of("revisions", binary(revisions), "languages", languages), this::head);
    }

    private Head head(ResultSet row, int index) throws SQLException {
        if (row.getInt("schema_version") != SCHEMA_VERSION) throw new TranslationException(CORRUPT);
        var complete = row.getBoolean("complete");
        try {
            List<Key> missing = complete ? List.of() : json.readValue(row.getString("missing_fields"), MISSING_FIELDS);
            if (missing.isEmpty() != complete) throw new TranslationException(CORRUPT);
            return new Head(UUID.fromString(row.getString("revision")), row.getString("language"),
                    UUID.fromString(row.getString("id")), complete ? Status.COMPLETE : Status.INCOMPLETE, missing);
        } catch (JsonProcessingException | IllegalArgumentException | NullPointerException invalid) {
            throw new TranslationException(CORRUPT);
        }
    }

    @Override
    public List<Captured> captured(Set<UUID> versionIds) {
        if (versionIds.isEmpty()) return List.of();
        return jdbc.query("""
                SELECT BIN_TO_UUID(question_revision_id) AS revision, BIN_TO_UUID(id) AS id, language,
                       version, schema_version, complete, material, created_at
                FROM question_translation_versions WHERE id IN (:versions)
                """, Map.of("versions", binary(versionIds)), (row, n) ->
                new Captured(UUID.fromString(row.getString("revision")), version(row, n)));
    }

    private static List<byte[]> binary(Set<UUID> ids) {
        return ids.stream().map(id -> ByteBuffer.allocate(16).putLong(id.getMostSignificantBits())
                .putLong(id.getLeastSignificantBits()).array()).toList();
    }

    @Override
    public void insert(UUID revision, UUID command, Version version) {
        String material;
        try { material = json.writeValueAsString(version.material()); }
        catch (JsonProcessingException invalid) { throw new TranslationException(CORRUPT); }
        if (material.getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES)
            throw new TranslationException(INVALID_CONTENT);
        jdbc.update("""
                INSERT INTO question_translation_versions
                (id, question_revision_id, language, version, schema_version, command_id, complete, material, created_at)
                VALUES (UUID_TO_BIN(:id), UUID_TO_BIN(:revision), :language, :version, :schema,
                        UUID_TO_BIN(:command), :complete, :material, :created)
                """, stream(revision, version.language())
                .addValue("id", version.id().toString()).addValue("version", version.version())
                .addValue("schema", SCHEMA_VERSION).addValue("command", command.toString())
                .addValue("complete", version.material().status() == Status.COMPLETE)
                .addValue("material", PrivateSqlText.of(material)).addValue("created", Timestamp.from(version.createdAt())));
    }

    private Version version(ResultSet row, int index) throws SQLException {
        if (row.getInt("schema_version") != SCHEMA_VERSION) throw new TranslationException(CORRUPT);
        try {
            var material = json.readValue(row.getString("material"), Material.class);
            if ((material.status() == Status.COMPLETE) != row.getBoolean("complete"))
                throw new TranslationException(CORRUPT);
            return new Version(UUID.fromString(row.getString("id")), row.getString("language"),
                    row.getInt("version"), row.getTimestamp("created_at").toInstant(), material);
        } catch (JsonProcessingException | IllegalArgumentException | NullPointerException invalid) {
            throw new TranslationException(CORRUPT);
        }
    }

    private static MapSqlParameterSource stream(UUID revision, String language) {
        return new MapSqlParameterSource("revision", revision.toString()).addValue("language", language);
    }
}
