package uk.gegc.quizmaker.features.attempt.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException;
import uk.gegc.quizmaker.features.attempt.domain.repository.PracticeLanguageRepository;

@Repository
public class JdbcPracticeLanguageRepository implements PracticeLanguageRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcPracticeLanguageRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void capture(UUID attemptId, boolean switchingEnabled, List<Option> options, String initialLanguage) {
        jdbc.update("""
                INSERT INTO attempt_practice_language_capture (attempt_id,switching_enabled)
                VALUES (UUID_TO_BIN(:attempt),:switching)
                """, attempt(attemptId).addValue("switching", switchingEnabled));
        jdbc.batchUpdate("""
                INSERT INTO attempt_practice_language_option (attempt_id,language,mixed)
                VALUES (UUID_TO_BIN(:attempt),:language,:mixed)
                """, options.stream().map(option -> attempt(attemptId).addValue("language", option.language())
                .addValue("mixed", option.mixed())).toArray(MapSqlParameterSource[]::new));
        jdbc.batchUpdate("""
                INSERT INTO attempt_practice_language_question
                  (attempt_id,language,question_revision_id,translation_version_id)
                VALUES (UUID_TO_BIN(:attempt),:language,UUID_TO_BIN(:revision),UUID_TO_BIN(:translation))
                """, options.stream().flatMap(option -> option.questions().stream().map(question -> attempt(attemptId)
                .addValue("language", option.language()).addValue("revision", question.revisionId().toString())
                .addValue("translation", string(question.translationVersionId())))).toArray(MapSqlParameterSource[]::new));
        select(attemptId, initialLanguage, 1, null);
    }

    @Override
    public Optional<State> state(UUID attemptId) {
        return jdbc.query("""
                SELECT c.switching_enabled,o.language,o.mixed,s.language AS current_language,s.language_version
                FROM attempt_practice_language_capture c
                LEFT JOIN attempt_practice_language_option o ON o.attempt_id=c.attempt_id
                LEFT JOIN attempt_practice_language_selection s ON s.attempt_id=c.attempt_id
                    AND s.language_version=(SELECT MAX(v.language_version) FROM attempt_practice_language_selection v
                                            WHERE v.attempt_id=c.attempt_id)
                WHERE c.attempt_id=UUID_TO_BIN(:attempt)
                """, attempt(attemptId), rows -> {
            if (!rows.next()) return Optional.empty();
            var current = new Selection(rows.getString("current_language"), rows.getLong("language_version"));
            boolean switching = rows.getBoolean("switching_enabled");
            var options = new HashMap<String, Boolean>();
            do {
                var language = rows.getString("language");
                if (language == null || options.putIfAbsent(language, rows.getBoolean("mixed")) != null)
                    throw corrupt();
            } while (rows.next());
            if (current.language() == null || current.version() < 1 || !options.containsKey(current.language()))
                throw corrupt();
            return Optional.of(new State(switching, current, options));
        });
    }

    @Override
    public List<Question> questions(UUID attemptId, String language, Set<UUID> visibleRevisions) {
        if (visibleRevisions.isEmpty()) return List.of();
        return jdbc.query("""
                SELECT BIN_TO_UUID(question_revision_id) AS revision, BIN_TO_UUID(translation_version_id) AS translation
                FROM attempt_practice_language_question
                WHERE attempt_id=UUID_TO_BIN(:attempt) AND language=:language AND question_revision_id IN (:revisions)
                """, attempt(attemptId).addValue("language", language).addValue("revisions", binary(visibleRevisions)),
                (row, index) -> new Question(uuid(row, "revision"), uuid(row, "translation")));
    }

    @Override
    public Optional<Selection> replay(UUID attemptId, UUID commandId) {
        return jdbc.query("""
                SELECT language,language_version FROM attempt_practice_language_selection
                WHERE attempt_id=UUID_TO_BIN(:attempt) AND command_id=UUID_TO_BIN(:command)
                """, attempt(attemptId).addValue("command", commandId.toString()),
                (row, index) -> new Selection(row.getString("language"), row.getLong("language_version")))
                .stream().findFirst();
    }

    @Override
    public void select(UUID attemptId, String language, long version, UUID commandId) {
        jdbc.update("""
                INSERT INTO attempt_practice_language_selection (attempt_id,language,language_version,command_id)
                VALUES (UUID_TO_BIN(:attempt),:language,:version,UUID_TO_BIN(:command))
                """, attempt(attemptId).addValue("language", language).addValue("version", version)
                .addValue("command", string(commandId)));
    }

    private static MapSqlParameterSource attempt(UUID id) {
        return new MapSqlParameterSource("attempt", id.toString());
    }

    private static String string(UUID id) {
        return id == null ? null : id.toString();
    }

    private static UUID uuid(ResultSet row, String key) throws SQLException {
        var value = row.getString(key);
        return value == null ? null : UUID.fromString(value);
    }

    private static List<byte[]> binary(Set<UUID> ids) {
        return ids.stream().map(id -> java.nio.ByteBuffer.allocate(16).putLong(id.getMostSignificantBits())
                .putLong(id.getLeastSignificantBits()).array()).toList();
    }

    private static AttemptDeliveryException corrupt() {
        return new AttemptDeliveryException(AttemptDeliveryException.Reason.CORRUPT);
    }
}
