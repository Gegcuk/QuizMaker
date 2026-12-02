package uk.gegc.quizmaker.features.quiz.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.*;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizCaseContentRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import static uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.VERSION;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContentException.Reason.IDENTITY_CONFLICT;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContentException.require;
import static uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuizRevisionRepository.SQL_BATCH;
import static uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuizRevisionRepository.binaryIds;
import static uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuizRevisionRepository.bytes;
import static uk.gegc.quizmaker.features.quiz.infra.repository.JdbcQuizRevisionRepository.uuid;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcQuizCaseContentRepository implements QuizCaseContentRepository {
    private final NamedParameterJdbcTemplate sql;

    public JdbcQuizCaseContentRepository(NamedParameterJdbcTemplate sql) {
        this.sql = sql;
    }

    @Override
    public Optional<Publication> publication(UUID revisionId) {
        try {
            return sql.query("""
                    SELECT published_by, source_fingerprint FROM quiz_case_content_publications
                    WHERE quiz_revision_id = :revision
                    """, Map.of("revision", bytes(revisionId)), (rs, row) ->
                    new Publication(uuid(rs, "published_by"), rs.getBytes("source_fingerprint")))
                    .stream().findFirst();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override
    public void insert(UUID revisionId, Publication publication, List<NewText> texts) {
        try {
            sql.update("""
                    INSERT INTO quiz_case_content_publications (quiz_revision_id, published_by, source_fingerprint)
                    VALUES (:revision, :actor, :fingerprint)
                    """, Map.of("revision", bytes(revisionId), "actor", bytes(publication.actorId()),
                    "fingerprint", publication.sourceFingerprint()));
            insertStimuli(texts);
            for (int start = 0; start < texts.size(); start += SQL_BATCH) {
                var parameters = texts.subList(start, Math.min(texts.size(), start + SQL_BATCH)).stream()
                        .map(text -> new MapSqlParameterSource()
                                .addValue("revision", bytes(revisionId))
                                .addValue("case", bytes(text.binding().caseId()))
                                .addValue("stimulus", bytes(text.binding().stimulusRevisionId()))
                                .addValue("kind", text.kind().name())
                                .addValue("document", bytes(text.documentId()))
                                .addValue("sourceVersion", text.sourceVersion()))
                        .toArray(MapSqlParameterSource[]::new);
                sql.batchUpdate("""
                        INSERT INTO quiz_revision_case_texts (quiz_revision_id, case_id, stimulus_revision_id,
                            source_kind, source_document_id, source_version)
                        VALUES (:revision, :case, :stimulus, :kind, :document, :sourceVersion)
                        """, parameters);
            }
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private void insertStimuli(List<NewText> texts) {
        var pending = new TreeMap<UUID, String>();
        for (var text : texts) {
            String previous = pending.putIfAbsent(text.binding().stimulusRevisionId(), text.passage());
            require(previous == null || previous.equals(text.passage()), IDENTITY_CONFLICT);
        }
        var ordered = List.copyOf(pending.keySet());
        for (int start = 0; start < ordered.size(); start += SQL_BATCH) {
            var batch = ordered.subList(start, Math.min(ordered.size(), start + SQL_BATCH));
            readStimuli(batch, false).forEach((id, saved) -> requireSameText(saved, pending.remove(id)));
            var missing = batch.stream().filter(pending::containsKey).toList();
            if (missing.isEmpty()) continue;

            JdbcImmutableRevisionRows.insert(sql, """
                    INSERT INTO quiz_case_stimulus_texts (stimulus_revision_id, schema_version, passage)
                    VALUES (:id, :version, :passage)
                    """, missing, id -> new MapSqlParameterSource().addValue("id", bytes(id))
                    .addValue("version", VERSION).addValue("passage", PrivateSqlText.of(pending.get(id))),
                    duplicates -> {
                        var saved = readStimuli(duplicates, true);
                        duplicates.forEach(id -> requireSameText(saved.get(id), pending.get(id)));
                    });
        }
    }

    private Map<UUID, Snapshot> readStimuli(List<UUID> ids, boolean current) {
        var result = new HashMap<UUID, Snapshot>();
        sql.query("""
                SELECT stimulus_revision_id, schema_version, passage
                FROM quiz_case_stimulus_texts WHERE stimulus_revision_id IN (:ids)
                """ + (current ? " FOR SHARE" : ""), Map.of("ids", binaryIds(ids)), rs -> {
                    result.put(uuid(rs, "stimulus_revision_id"),
                            new Snapshot(rs.getInt("schema_version"), rs.getString("passage")));
                });
        return result;
    }

    private static void requireSameText(Snapshot saved, String expected) {
        require(saved != null && saved.version() == VERSION && saved.text().equals(expected), IDENTITY_CONFLICT);
    }

    @Override
    public Map<Binding, SavedText> read(ReadScope scope, Set<Binding> bindings) {
        var result = new HashMap<Binding, SavedText>();
        var requested = List.copyOf(bindings);
        try {
            for (int start = 0; start < requested.size(); start += SQL_BATCH) {
                var batch = requested.subList(start, Math.min(requested.size(), start + SQL_BATCH)).stream()
                        .map(key -> new Object[]{bytes(key.caseId()), bytes(key.stimulusRevisionId())})
                        .toList();
                sql.query("""
                        SELECT t.case_id, t.stimulus_revision_id, s.schema_version, s.passage, t.source_kind
                        FROM quiz_revision_case_texts t
                        JOIN quiz_revisions r ON r.id = t.quiz_revision_id
                        JOIN quiz_case_stimulus_texts s ON s.stimulus_revision_id = t.stimulus_revision_id
                        WHERE r.id = :revision AND r.quiz_id = :quiz AND r.owner_id = :owner
                          AND (t.case_id, t.stimulus_revision_id) IN (:bindings)
                        """, Map.of("revision", bytes(scope.revisionId()), "quiz", bytes(scope.quizId()),
                        "owner", bytes(scope.ownerId()), "bindings", batch), rs -> {
                            var binding = new Binding(uuid(rs, "case_id"), uuid(rs, "stimulus_revision_id"));
                            result.put(binding, new SavedText(new Snapshot(rs.getInt("schema_version"),
                                    rs.getString("passage")), Kind.valueOf(rs.getString("source_kind"))));
                        });
            }
            return result;
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override
    public Set<UUID> findAvailableCaseIds(ReadScope scope, Set<UUID> caseIds) {
        var available = new HashSet<UUID>();
        var requested = caseIds.stream().sorted().toList();
        try {
            for (int start = 0; start < requested.size(); start += SQL_BATCH) {
                var batch = requested.subList(start, Math.min(requested.size(), start + SQL_BATCH));
                sql.query("""
                        SELECT c.id
                        FROM quiz_revision_cases c
                        JOIN quiz_revisions r ON r.id = c.quiz_revision_id
                        JOIN quiz_revision_case_texts t ON t.quiz_revision_id = c.quiz_revision_id
                            AND t.case_id = c.id AND t.stimulus_revision_id = c.stimulus_revision_id
                        JOIN quiz_case_stimulus_texts s ON s.stimulus_revision_id = t.stimulus_revision_id
                        WHERE r.id = :revision AND r.quiz_id = :quiz AND r.owner_id = :owner
                          AND c.id IN (:caseIds) AND s.schema_version = :version
                        """, Map.of("revision", bytes(scope.revisionId()), "quiz", bytes(scope.quizId()),
                        "owner", bytes(scope.ownerId()), "caseIds", binaryIds(batch), "version", VERSION), rs -> {
                            available.add(uuid(rs, "id"));
                        });
            }
            return Set.copyOf(available);
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
}
