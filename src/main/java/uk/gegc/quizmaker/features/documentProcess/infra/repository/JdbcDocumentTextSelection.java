package uk.gegc.quizmaker.features.documentProcess.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.documentProcess.application.DocumentTextSelection;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static uk.gegc.quizmaker.features.documentProcess.application.DocumentTextSelection.Failure.Reason.*;

@Repository
public class JdbcDocumentTextSelection implements DocumentTextSelection {
    private final NamedParameterJdbcTemplate sql;

    public JdbcDocumentTextSelection(NamedParameterJdbcTemplate sql) {
        this.sql = sql;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<String> select(UUID actorId, UUID documentId, long expectedVersion, List<Range> ranges) {
        if (actorId == null || documentId == null) throw new Failure(SOURCE_UNAVAILABLE);
        if (expectedVersion < 0 || ranges == null || ranges.isEmpty()
                || ranges.stream().anyMatch(range -> range == null || range.start() < 0 || range.end() <= range.start())) {
            throw new Failure(INVALID_SELECTION);
        }
        try {
            var ids = Map.of("actor", PrivateSqlText.of(actorId.toString()),
                    "document", PrivateSqlText.of(documentId.toString()));
            var versions = sql.query("""
                    SELECT d.source_version
                    FROM normalized_documents d JOIN users u ON u.user_id = d.owner_id
                    WHERE d.id = UUID_TO_BIN(:document) AND d.owner_id = UUID_TO_BIN(:actor)
                      AND u.is_active = TRUE AND u.is_deleted = FALSE
                      AND d.status IN ('NORMALIZED', 'STRUCTURED')
                    FOR SHARE
                    """, ids, (rs, row) -> rs.getLong(1));
            if (versions.isEmpty()) throw new Failure(SOURCE_UNAVAILABLE);
            if (versions.get(0) != expectedVersion) throw new Failure(STALE_SOURCE);

            // MySQL character offsets count code points. Slice binary UTF-16LE instead so the
            // offsets agree with existing document nodes and Java text ranges. LIMIT keeps the
            // conversion common to all ranges for this source. Only the slices reach JDBC.
            String offsets = ranges.stream().map(range -> "[" + range.start() + "," + (range.end() - range.start()) + "]")
                    .collect(Collectors.joining(",", "[", "]"));
            var slices = sql.query("""
                    SELECT SUBSTRING(source.code_units, 2 * selection.start_unit + 1, 2 * selection.unit_count)
                    FROM (
                        SELECT CAST(CONVERT(normalized_text USING utf16le) AS BINARY) AS code_units
                        FROM normalized_documents WHERE id = UUID_TO_BIN(:document)
                        LIMIT 1
                    ) source
                    CROSS JOIN JSON_TABLE(:ranges, '$[*]' COLUMNS (
                        position FOR ORDINALITY,
                        start_unit INT PATH '$[0]',
                        unit_count INT PATH '$[1]'
                    )) selection
                    ORDER BY selection.position
                    """, Map.of("document", ids.get("document"), "ranges", PrivateSqlText.of(offsets)),
                    (rs, row) -> decode(rs.getBytes(1), ranges.get(row)));
            if (slices.size() != ranges.size()) throw new Failure(SOURCE_UNAVAILABLE);
            return slices;
        } catch (DataAccessException failure) {
            throw new Failure(PERSISTENCE_UNAVAILABLE);
        }
    }

    private static String decode(byte[] bytes, Range range) {
        if (bytes == null || bytes.length != 2L * (range.end() - range.start())) {
            throw new Failure(INVALID_SELECTION);
        }
        try {
            return StandardCharsets.UTF_16LE.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException failure) {
            throw new Failure(INVALID_SELECTION);
        }
    }
}
