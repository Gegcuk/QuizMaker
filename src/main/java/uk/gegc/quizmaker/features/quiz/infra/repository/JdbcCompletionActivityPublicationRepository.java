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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.Reason.INVALID_RETAINED_REVISION;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcCompletionActivityPublicationRepository implements CompletionActivityPublicationRepository {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SELECT = """
            SELECT BIN_TO_UUID(id) id, BIN_TO_UUID(quiz_revision_id) revision, quiz_publication_version,
                   activity_version, policy_version, notice_version, question_count, required_items
            FROM quiz_activity_publications WHERE quiz_id=UUID_TO_BIN(:quiz)
            """;
    private final NamedParameterJdbcTemplate sql;

    public JdbcCompletionActivityPublicationRepository(NamedParameterJdbcTemplate sql) {
        this.sql = sql;
    }

    @Override public Optional<Publication> read(UUID quizId, UUID publicationId) {
        return find(quizId, "AND id=UUID_TO_BIN(:id)", Map.of("quiz", parameter(quizId), "id", parameter(publicationId)));
    }

    @Override public Optional<Publication> receipt(UUID quizId, UUID actorId, UUID commandId) {
        return find(quizId, "AND actor_id=UUID_TO_BIN(:actor) AND command_id=UUID_TO_BIN(:command)",
                Map.of("quiz", parameter(quizId), "actor", parameter(actorId), "command", parameter(commandId)));
    }

    private Optional<Publication> find(UUID quizId, String predicate, Map<String, ?> args) {
        try {
            return sql.query(SELECT + predicate, args, (row, index) -> new Publication(
                    UUID.fromString(row.getString("id")), quizId, UUID.fromString(row.getString("revision")),
                    row.getLong("quiz_publication_version"), row.getLong("activity_version"),
                    row.getInt("policy_version"), row.getInt("notice_version"), row.getInt("question_count"),
                    requirements(row.getString("required_items")))).stream().findFirst();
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

    private static List<Requirement> requirements(String json) {
        try {
            return JSON.readValue(json, new TypeReference<List<Requirement>>() { });
        } catch (JsonProcessingException failure) {
            throw new PublicationException(INVALID_RETAINED_REVISION);
        }
    }

    private static SqlValue parameter(UUID id) { return PrivateSqlText.of(id.toString()); }
}
