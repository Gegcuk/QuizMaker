package uk.gegc.quizmaker.features.quiz.infra.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.SqlValue;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.quiz.application.CompletionActivityPublicationService.Publication;
import uk.gegc.quizmaker.features.quiz.application.CompletionActivityPublicationService.Requirement;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.features.quiz.domain.repository.CompletionActivityPublicationRepository;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.Reason.INVALID_RETAINED_REVISION;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.require;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcCompletionActivityPublicationRepository implements CompletionActivityPublicationRepository {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    // Check only item identities from the exact revision. Each requested pair uses the
    // revision/item primary key. The indexed count avoids loading question content.
    private static final String SELECT = """
            SELECT BIN_TO_UUID(id) id, BIN_TO_UUID(quiz_id) quiz, BIN_TO_UUID(quiz_revision_id) revision, quiz_publication_version,
                   activity_version, policy_version, notice_version, question_count, required_items,
                   (SELECT COUNT(*) FROM quiz_revision_items i
                    WHERE i.quiz_revision_id=p.quiz_revision_id) revision_count,
                   (SELECT COUNT(*)
                    FROM JSON_TABLE(p.required_items, '$[*]' COLUMNS (
                        item_id VARCHAR(64) PATH '$.sourceItemId',
                        question_id VARCHAR(64) PATH '$.questionRevisionId'
                    )) requested
                    JOIN quiz_revision_items i ON i.quiz_revision_id=p.quiz_revision_id
                      AND i.id=CASE WHEN IS_UUID(requested.item_id) THEN UUID_TO_BIN(requested.item_id) END
                      AND i.question_revision_id=CASE WHEN IS_UUID(requested.question_id)
                                                     THEN UUID_TO_BIN(requested.question_id) END) matched_count
            FROM quiz_activity_publications p
            """;
    private final NamedParameterJdbcTemplate sql;

    public JdbcCompletionActivityPublicationRepository(NamedParameterJdbcTemplate sql) {
        this.sql = sql;
    }

    @Override public Optional<Publication> read(UUID quizId, UUID publicationId) {
        return find("WHERE quiz_id=UUID_TO_BIN(:quiz) AND id=UUID_TO_BIN(:id)",
                Map.of("quiz", parameter(quizId), "id", parameter(publicationId)));
    }

    @Override public Optional<Publication> lockForAssignment(UUID publicationId, UUID revisionId) {
        return find("WHERE id=UUID_TO_BIN(:id) AND quiz_revision_id=UUID_TO_BIN(:revision) FOR SHARE",
                Map.of("id", parameter(publicationId), "revision", parameter(revisionId)));
    }

    @Override public Optional<Publication> receipt(UUID quizId, UUID actorId, UUID commandId) {
        return find("WHERE quiz_id=UUID_TO_BIN(:quiz) AND actor_id=UUID_TO_BIN(:actor) AND command_id=UUID_TO_BIN(:command)",
                Map.of("quiz", parameter(quizId), "actor", parameter(actorId), "command", parameter(commandId)));
    }

    private Optional<Publication> find(String predicate, Map<String, ?> args) {
        try {
            return sql.query(SELECT + predicate, args, (row, index) -> new Publication(
                    UUID.fromString(row.getString("id")), UUID.fromString(row.getString("quiz")), UUID.fromString(row.getString("revision")),
                    row.getLong("quiz_publication_version"), row.getLong("activity_version"),
                    row.getInt("policy_version"), row.getInt("notice_version"), row.getInt("question_count"),
                    requirements(row.getString("required_items"), row.getInt("question_count"),
                            row.getLong("revision_count"), row.getLong("matched_count")))).stream().findFirst();
        } catch (DataAccessException failure) {
            throw PublicationException.persistenceUnavailable(failure);
        }
    }

    @Override public long currentVersion(UUID quizId) {
        try {
            return sql.query("""
                    SELECT activity_version FROM quiz_activity_publications
                    WHERE quiz_id=UUID_TO_BIN(:quiz) ORDER BY activity_version DESC LIMIT 1
                    """, Map.of("quiz", parameter(quizId)), (row, index) -> row.getLong(1)).stream().findFirst().orElse(0L);
        } catch (DataAccessException failure) {
            throw PublicationException.persistenceUnavailable(failure);
        }
    }

    @Override public void insert(Publication p, UUID actorId, UUID commandId, Instant publishedAt) {
        try {
            sql.update("""
                    INSERT INTO quiz_activity_publications (id, quiz_id, quiz_revision_id, quiz_publication_version,
                        activity_version, policy_version, notice_version, question_count, required_items,
                        actor_id, command_id, published_at)
                    VALUES (UUID_TO_BIN(:id), UUID_TO_BIN(:quiz), UUID_TO_BIN(:revision), :quizVersion,
                        :version, :policy, :notice, :count, :items, UUID_TO_BIN(:actor), UUID_TO_BIN(:command), :at)
                    """, Map.ofEntries(Map.entry("id", parameter(p.id())), Map.entry("quiz", parameter(p.quizId())),
                    Map.entry("revision", parameter(p.quizRevisionId())), Map.entry("quizVersion", p.quizPublicationVersion()),
                    Map.entry("version", p.activityVersion()), Map.entry("policy", p.policyVersion()),
                    Map.entry("notice", p.noticeVersion()), Map.entry("count", p.questionCount()),
                    Map.entry("items", PrivateSqlText.of(JSON.writeValueAsString(p.requirements()))),
                    Map.entry("actor", parameter(actorId)), Map.entry("command", parameter(commandId)),
                    Map.entry("at", Timestamp.from(publishedAt))));
        } catch (JsonProcessingException failure) {
            throw new PublicationException(INVALID_RETAINED_REVISION);
        } catch (DataAccessException failure) {
            throw PublicationException.persistenceUnavailable(failure);
        }
    }

    private static List<Requirement> requirements(String json, int questionCount, long revisionCount, long matchedCount) {
        try {
            var required = JSON.readValue(json, new TypeReference<List<Requirement>>() { });
            require(questionCount > 0 && questionCount == revisionCount && required != null
                    && required.size() == matchedCount && required.size() <= questionCount, INVALID_RETAINED_REVISION);
            var questions = new HashSet<UUID>();
            var items = new HashSet<UUID>();
            for (var pair : required) {
                require(pair != null && pair.questionRevisionId() != null && pair.sourceItemId() != null
                        && questions.add(pair.questionRevisionId()) && items.add(pair.sourceItemId()), INVALID_RETAINED_REVISION);
            }
            return required;
        } catch (JsonProcessingException failure) {
            throw new PublicationException(INVALID_RETAINED_REVISION);
        }
    }

    private static SqlValue parameter(UUID id) { return PrivateSqlText.of(id.toString()); }
}
