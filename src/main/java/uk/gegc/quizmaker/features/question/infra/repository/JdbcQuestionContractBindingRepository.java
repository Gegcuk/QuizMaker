package uk.gegc.quizmaker.features.question.infra.repository;

import org.springframework.dao.DataAccessException;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractScopeIntent;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion;
import uk.gegc.quizmaker.features.question.domain.model.contract.QuestionContractBinding;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionContractBindingRepository;

import java.nio.ByteBuffer;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException.Reason.*;

@Repository
public class JdbcQuestionContractBindingRepository implements QuestionContractBindingRepository {
    private static final int SQL_BATCH = 500;
    private static final String COLUMNS = """
            b.question_revision_id, b.response_contract_id, b.response_contract_version,
            b.scoring_contract_id, b.scoring_contract_version, b.binding_hash
            """;
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcQuestionContractBindingRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    @Transactional(readOnly = true)
    public Optional<Set<UUID>> findQuestionRevisionIds(UUID ownerId, UUID quizRevisionId) {
        try {
            scope(ownerId, quizRevisionId);
            return Optional.ofNullable(findQuestionRevisionIds(ownerId, Set.of(quizRevisionId)).get(quizRevisionId));
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Set<UUID>> findQuestionRevisionIds(UUID ownerId, Set<UUID> quizRevisionIds) {
        try {
            if (ownerId == null || quizRevisionIds == null || quizRevisionIds.stream().anyMatch(Objects::isNull)) {
                throw new ContractResolutionException(REVISION_UNAVAILABLE);
            }
            var ordered = quizRevisionIds.stream().sorted(Comparator.comparing(UUID::toString)).toList();
            var result = new HashMap<UUID, Set<UUID>>();
            for (int start = 0; start < ordered.size(); start += SQL_BATCH) {
                var batch = ordered.subList(start, Math.min(start + SQL_BATCH, ordered.size()));
                var parameters = new MapSqlParameterSource("owner", bytes(ownerId))
                        .addValue("quizzes", batch.stream().map(JdbcQuestionContractBindingRepository::bytes).toList());
                // Current membership, even if publication committed after the caller's RR snapshot.
                // Only immutable roots/items are shared here; question locks still follow the
                // canonical order in lockQuestionRevisions, without a shared-to-exclusive upgrade.
                jdbc.query("""
                        SELECT r.id AS quiz_revision_id, i.question_revision_id AS item_question_id
                        FROM quiz_revisions r LEFT JOIN quiz_revision_items i ON i.quiz_revision_id=r.id
                        WHERE r.owner_id=:owner AND r.id IN (:quizzes) FOR SHARE
                        """, parameters, (org.springframework.jdbc.core.RowCallbackHandler) row -> {
                    var ids = result.computeIfAbsent(uuid(row.getBytes("quiz_revision_id")), ignored -> new HashSet<>());
                    byte[] questionId = row.getBytes("item_question_id");
                    if (questionId != null) ids.add(uuid(questionId));
                });
            }
            result.replaceAll((id, ids) -> Set.copyOf(ids));
            return Map.copyOf(result);
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockQuestionRevisions(Set<UUID> questionRevisionIds, ContractScopeIntent intent) {
        try {
            if (intent == null) throw new ContractResolutionException(INVALID_SCOPE);
            var ordered = questionRevisionIds.stream().sorted(Comparator.comparing(UUID::toString)).toList();
            String lock = intent == ContractScopeIntent.READ ? "FOR SHARE" : "FOR UPDATE";
            for (int start = 0; start < ordered.size(); start += SQL_BATCH) {
                var batch = ordered.subList(start, Math.min(start + SQL_BATCH, ordered.size()));
                // Every identity exists before declaration, including questions with no binding.
                // UNION ALL executes exact primary-key lookups in canonical arm order. An IN query
                // can choose a full scan and lock unrelated identities even with FORCE INDEX.
                String points = pointReads("SELECT q.id FROM question_revisions q", "q.id", batch.size(), lock);
                var locked = jdbc.query("SELECT locked.id FROM (" + points + ") locked", pointParameters(batch),
                        (row, index) -> uuid(row.getBytes("id")));
                if (locked.size() != batch.size()) throw new ContractResolutionException(REVISION_UNAVAILABLE);
            }
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Snapshot> findForRevision(UUID ownerId, UUID quizRevisionId) {
        try {
            return findQuestionRevisionIds(ownerId, quizRevisionId).map(ids -> {
                if (ids.isEmpty()) return new Snapshot(ids, Map.of());
                // Current read of binding rows only. A normal SELECT could retain a snapshot
                // from before an identical concurrent bind, even after insert accepted it.
                var ordered = ids.stream().sorted(Comparator.comparing(UUID::toString)).toList();
                var bindings = new HashMap<UUID, QuestionContractBinding>();
                for (int start = 0; start < ordered.size(); start += SQL_BATCH) {
                    var batch = ordered.subList(start, Math.min(start + SQL_BATCH, ordered.size()));
                    String points = pointReads("SELECT " + COLUMNS + " FROM question_revision_contract_bindings b",
                            "b.question_revision_id", batch.size(), "FOR SHARE");
                    jdbc.query("SELECT " + COLUMNS + " FROM (" + points + ") b", pointParameters(batch),
                            (org.springframework.jdbc.core.RowCallbackHandler) row -> {
                        var binding = binding(row);
                        bindings.put(binding.questionRevisionId(), binding);
                    });
                }
                return new Snapshot(ids, bindings);
            });
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<UUID, QuestionContractBinding> findSnapshotBindings(Set<UUID> questionRevisionIds) {
        try {
            var ordered = questionRevisionIds.stream().sorted(Comparator.comparing(UUID::toString)).toList();
            var result = new HashMap<UUID, QuestionContractBinding>();
            for (int start = 0; start < ordered.size(); start += SQL_BATCH) {
                var batch = ordered.subList(start, Math.min(start + SQL_BATCH, ordered.size()));
                jdbc.query("SELECT " + COLUMNS + " FROM question_revision_contract_bindings b "
                                + "WHERE b.question_revision_id IN (:questions)",
                        new MapSqlParameterSource("questions", batch.stream().map(JdbcQuestionContractBindingRepository::bytes).toList()),
                        (org.springframework.jdbc.core.RowCallbackHandler) row -> {
                            var value = binding(row); result.put(value.questionRevisionId(), value);
                        });
            }
            return Map.copyOf(result);
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private static String pointReads(String select, String primaryKey, int count, String lock) {
        return IntStream.range(0, count).mapToObj(index -> "(" + select + " WHERE " + primaryKey
                + "=:question" + index + " " + lock + ")").collect(Collectors.joining(" UNION ALL "));
    }

    private static MapSqlParameterSource pointParameters(List<UUID> ids) {
        var parameters = new MapSqlParameterSource();
        for (int index = 0; index < ids.size(); index++) parameters.addValue("question" + index, bytes(ids.get(index)));
        return parameters;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(UUID ownerId, UUID quizRevisionId, QuestionContractBinding binding) {
        var parameters = scope(ownerId, quizRevisionId)
                .addValue("question", bytes(binding.questionRevisionId()))
                .addValue("responseId", binding.response().id()).addValue("responseVersion", binding.response().version())
                .addValue("scoringId", binding.scoring().id()).addValue("scoringVersion", binding.scoring().version())
                .addValue("hash", binding.fingerprint());
        // Revision ownership/membership is immutable. Keep this check non-locking: locking
        // joined source rows after taking the binding lock creates a lock-upgrade deadlock.
        boolean accessible = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM quiz_revision_items i JOIN quiz_revisions r ON r.id=i.quiz_revision_id
                WHERE r.owner_id=:owner AND r.id=:quiz AND i.question_revision_id=:question)
                """, parameters, Boolean.class));
        if (!accessible) throw new ContractResolutionException(REVISION_UNAVAILABLE);
        jdbc.update("""
                INSERT INTO question_revision_contract_bindings
                (question_revision_id,response_contract_id,response_contract_version,
                 scoring_contract_id,scoring_contract_version,binding_hash)
                VALUES (:question,:responseId,:responseVersion,:scoringId,:scoringVersion,:hash)
                ON DUPLICATE KEY UPDATE question_revision_id=question_revision_contract_bindings.question_revision_id
                """, parameters);
        // A duplicate only acquires the unique-key lock; none of its metadata is updated.
        // Locking read sees the committed winner even under MySQL REPEATABLE READ.
        var saved = jdbc.query("SELECT " + COLUMNS + """
                FROM question_revision_contract_bindings b
                WHERE b.question_revision_id=:question FOR UPDATE
                """, parameters, (row, index) -> binding(row));
        if (saved.isEmpty()) throw new ContractResolutionException(REVISION_UNAVAILABLE);
        if (!saved.get(0).equals(binding)) throw new ContractResolutionException(BINDING_CONFLICT);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void insertAll(UUID ownerId, UUID quizRevisionId, List<QuestionContractBinding> bindings) {
        try {
            var expected = bindings.stream().collect(Collectors.toMap(QuestionContractBinding::questionRevisionId, value -> value));
            var members = findQuestionRevisionIds(ownerId, quizRevisionId)
                    .orElseThrow(() -> new ContractResolutionException(REVISION_UNAVAILABLE));
            if (!members.equals(expected.keySet())) throw new ContractResolutionException(REVISION_UNAVAILABLE);

            // The caller has reserved the question identities. Write before reading current
            // bindings so probes for missing rows do not take gap locks before competing inserts.
            for (int start = 0; start < bindings.size(); start += SQL_BATCH) {
                insertBatch(bindings.subList(start, Math.min(start + SQL_BATCH, bindings.size())));
            }
            var saved = findForRevision(ownerId, quizRevisionId)
                    .orElseThrow(() -> new ContractResolutionException(REVISION_UNAVAILABLE));
            if (!members.equals(saved.questionRevisionIds())) throw new ContractResolutionException(SCOPE_VIOLATION);
            if (!expected.equals(saved.bindings())) throw new ContractResolutionException(BINDING_CONFLICT);
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private void insertBatch(List<QuestionContractBinding> batch) {
        var parameters = new MapSqlParameterSource();
        var values = IntStream.range(0, batch.size()).mapToObj(index -> {
            var binding = batch.get(index);
            parameters.addValue("question" + index, bytes(binding.questionRevisionId()))
                    .addValue("responseId" + index, binding.response().id())
                    .addValue("responseVersion" + index, binding.response().version())
                    .addValue("scoringId" + index, binding.scoring().id())
                    .addValue("scoringVersion" + index, binding.scoring().version())
                    .addValue("hash" + index, binding.fingerprint());
            return "(:question%d,:responseId%d,:responseVersion%d,:scoringId%d,:scoringVersion%d,:hash%d)"
                    .formatted(index, index, index, index, index, index);
        }).collect(Collectors.joining(","));
        jdbc.update("""
                INSERT INTO question_revision_contract_bindings
                (question_revision_id,response_contract_id,response_contract_version,
                 scoring_contract_id,scoring_contract_version,binding_hash)
                VALUES
                """ + values + """

                ON DUPLICATE KEY UPDATE question_revision_id=question_revision_contract_bindings.question_revision_id
                """, parameters);
    }

    private static QuestionContractBinding binding(ResultSet row) throws SQLException {
        try {
            var binding = new QuestionContractBinding(uuid(row.getBytes("question_revision_id")),
                    new ContractVersion(row.getString("response_contract_id"), row.getInt("response_contract_version")),
                    new ContractVersion(row.getString("scoring_contract_id"), row.getInt("scoring_contract_version")));
            if (!binding.fingerprint().equals(row.getString("binding_hash"))) {
                throw new ContractResolutionException(INVALID_STORED_BINDING);
            }
            return binding;
        } catch (ContractResolutionException | IllegalArgumentException failure) {
            throw new ContractResolutionException(INVALID_STORED_BINDING);
        }
    }

    private static MapSqlParameterSource scope(UUID ownerId, UUID quizRevisionId) {
        if (ownerId == null || quizRevisionId == null) throw new ContractResolutionException(REVISION_UNAVAILABLE);
        return new MapSqlParameterSource().addValue("owner", bytes(ownerId)).addValue("quiz", bytes(quizRevisionId));
    }

    private static byte[] bytes(UUID value) {
        return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array();
    }

    private static UUID uuid(byte[] value) {
        var buffer = ByteBuffer.wrap(value);
        return new UUID(buffer.getLong(), buffer.getLong());
    }
}
