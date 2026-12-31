package uk.gegc.quizmaker.features.question.infra.mapping;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import uk.gegc.quizmaker.features.tag.domain.model.TopicTag;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

public final class JdbcTopicIds {
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private JdbcTopicIds() { }

    public static String encode(Set<UUID> ids) {
        return ids.isEmpty() ? null : ids.stream().map(UUID::toString).sorted()
                .map(id -> "\"" + id + "\"").collect(Collectors.joining(",", "[", "]"));
    }

    public static Set<UUID> read(ResultSet row) throws SQLException {
        String value;
        try {
            value = row.getString("topic_ids_v1");
        } catch (SQLException missing) {
            // Historical migration fixtures can read revisions from before V236.
            if ("S0022".equals(missing.getSQLState()) || "42S22".equals(missing.getSQLState())) return Set.of();
            throw missing;
        }
        if (value == null) return Set.of();
        try {
            return decode(JSON.readTree(value));
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalArgumentException("Invalid topic evidence");
        }
    }

    public static Set<UUID> decode(JsonNode node) {
        if (node.isNull()) return Set.of();
        if (!node.isArray() || node.isEmpty() || node.size() > TopicTag.MAX_TOPICS)
            throw new IllegalArgumentException("Invalid topic evidence");
        var ids = new HashSet<UUID>();
        String previous = "";
        for (var entry : node) {
            String value = entry.asText("");
            if (value.length() != 36 || previous.compareTo(value) >= 0)
                throw new IllegalArgumentException("Invalid topic order");
            var id = UUID.fromString(value);
            if (!id.toString().equals(value)) throw new IllegalArgumentException("Invalid topic identity");
            ids.add(id);
            previous = value;
        }
        return Set.copyOf(ids);
    }
}
