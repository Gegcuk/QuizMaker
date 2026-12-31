package uk.gegc.quizmaker.features.tag.infra.repository;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.tag.domain.model.TopicTag;
import uk.gegc.quizmaker.features.tag.domain.model.TopicTag.*;
import uk.gegc.quizmaker.features.tag.domain.repository.TopicRepository;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;

@Repository
public class JdbcTopicRepository implements TopicRepository {
    private static final String SELECT = """
            SELECT BIN_TO_UUID(t.id) id, t.scope_kind, BIN_TO_UUID(t.scope_id) scope_id,
                   t.display_name, t.row_version, t.retired FROM topic_tags t
            """;
    private final NamedParameterJdbcTemplate sql;
    public JdbcTopicRepository(NamedParameterJdbcTemplate sql) { this.sql = sql; }

    @Override public Optional<Creation> creation(UUID actor, UUID command) {
        return sql.query("""
                SELECT BIN_TO_UUID(id) id, scope_kind, BIN_TO_UUID(scope_id) scope_id, original_name
                FROM topic_tags WHERE created_by=:actor AND create_command=:command FOR SHARE
                """, Map.of("actor", bytes(actor), "command", bytes(command)),
                (r, i) -> new Creation(UUID.fromString(r.getString("id")), scope(r), r.getString("original_name")))
                .stream().findFirst();
    }

    @Override public boolean insert(UUID actor, UUID command, TopicTag tag) {
        try {
            sql.update("""
                INSERT INTO topic_tags (id,scope_kind,scope_id,display_name,name_key,created_by,create_command,original_name)
                VALUES (:id,:kind,:scope,:name,:key,:actor,:command,:name)
                """, parameters(tag).addValue("actor", bytes(actor)).addValue("command", bytes(command)));
            return true;
        } catch (DuplicateKeyException duplicate) {
            return false;
        }
    }

    @Override public Optional<TopicTag> find(UUID id, boolean edit) {
        return sql.query(SELECT + " WHERE t.id=:id" + (edit ? " FOR UPDATE" : " FOR SHARE"),
                Map.of("id", bytes(id)), JdbcTopicRepository::tag).stream().findFirst();
    }

    @Override public List<TopicTag> page(Scope scope, List<String> prefixes, int offset, int limit) {
        var params = new MapSqlParameterSource("scope", bytes(scope.id())).addValue("kind", scope.kind().name())
                .addValue("limit", limit).addValue("offset", offset);
        var filter = new StringJoiner(" OR ", " AND (", ")").setEmptyValue("");
        for (int i = 0; i < prefixes.size(); i++) {
            byte[] key = prefixes.get(i).getBytes(StandardCharsets.UTF_8);
            byte[] upper = key.clone();
            upper[upper.length - 1]++; // UTF-8 never ends in 0xff. Compare the binary prefix interval.
            params.addValue("lower" + i, key).addValue("upper" + i, upper);
            filter.add("(t.name_key >= :lower%d AND t.name_key < :upper%d)".formatted(i, i));
        }
        return sql.query(SELECT + " WHERE t.scope_kind=:kind AND t.scope_id=:scope AND t.retired=FALSE"
                + filter + " ORDER BY t.name_key,t.id LIMIT :limit OFFSET :offset", params, JdbcTopicRepository::tag);
    }

    @Override public void update(TopicTag tag) {
        if (sql.update("""
                UPDATE topic_tags SET display_name=:name,name_key=:key,retired=:retired,row_version=row_version+1
                WHERE id=:id AND row_version=:version AND retired=FALSE
                """, parameters(tag).addValue("retired", tag.retired()).addValue("version", tag.version() - 1)) != 1)
            throw new Failure(TopicTag.Error.CONFLICT);
    }

    @Override public List<TopicTag> bindings(UUID question) {
        return sql.query(SELECT + """
                JOIN question_topic_bindings b ON b.topic_id=t.id
                WHERE b.question_id=:question ORDER BY t.id
                """, Map.of("question", bytes(question)), JdbcTopicRepository::tag);
    }

    @Override public List<TopicTag> lockTags(Set<UUID> ids) {
        if (ids.isEmpty()) return List.of();
        return sql.query(SELECT + " WHERE t.id IN (:ids) ORDER BY t.id FOR SHARE",
                Map.of("ids", ids.stream().map(JdbcTopicRepository::bytes).toList()), JdbcTopicRepository::tag);
    }

    @Override public void change(UUID question, Set<UUID> removed, Set<UUID> added) {
        if (!removed.isEmpty()) sql.update("""
                DELETE FROM question_topic_bindings WHERE question_id=:question AND topic_id IN (:ids)
                """, Map.of("question", bytes(question), "ids", removed.stream().map(JdbcTopicRepository::bytes).toList()));
        if (!added.isEmpty()) sql.batchUpdate("""
                INSERT INTO question_topic_bindings (question_id,topic_id) VALUES (:question,:id)
                """, added.stream().map(id -> new MapSqlParameterSource("question", bytes(question))
                .addValue("id", bytes(id))).toArray(MapSqlParameterSource[]::new));
    }

    private static MapSqlParameterSource parameters(TopicTag tag) {
        return new MapSqlParameterSource("id", bytes(tag.id())).addValue("kind", tag.scope().kind().name())
                .addValue("scope", bytes(tag.scope().id())).addValue("name", PrivateSqlText.of(tag.name()))
                .addValue("key", TopicTag.key(tag.name()).getBytes(StandardCharsets.UTF_8));
    }

    private static TopicTag tag(ResultSet r, int row) throws SQLException {
        return new TopicTag(UUID.fromString(r.getString("id")), scope(r), r.getString("display_name"),
                r.getLong("row_version"), r.getBoolean("retired"));
    }

    private static Scope scope(ResultSet r) throws SQLException {
        return new Scope(Kind.valueOf(r.getString("scope_kind")), UUID.fromString(r.getString("scope_id")));
    }

    private static byte[] bytes(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }
}
