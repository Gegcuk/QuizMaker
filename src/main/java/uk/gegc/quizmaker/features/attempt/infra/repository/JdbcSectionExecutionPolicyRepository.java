package uk.gegc.quizmaker.features.attempt.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.attempt.domain.repository.SectionExecutionPolicyRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcSectionExecutionPolicyRepository implements SectionExecutionPolicyRepository {
    private static final String SELECT_POLICY = """
            SELECT BIN_TO_UUID(id) id, policy_version, canonical_policy, policy_hash, published_at
            FROM section_execution_policies WHERE revision_id = UUID_TO_BIN(:revision)
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcSectionExecutionPolicyRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<RevisionLayout> revision(UUID quizId, UUID revisionId, UUID revisionOwnerId) {
        var params = revision(revisionId).addValue("quiz", PrivateSqlText.of(quizId.toString()))
                .addValue("owner", PrivateSqlText.of(revisionOwnerId.toString()));
        return safe(() -> jdbc.query("""
                SELECT schema_version, section_count FROM quiz_revisions
                WHERE id = UUID_TO_BIN(:revision) AND quiz_id = UUID_TO_BIN(:quiz) AND owner_id = UUID_TO_BIN(:owner)
                """, params, (row, index) -> new RevisionLayout(row.getInt("schema_version"), row.getInt("section_count")))
                .stream().findFirst());
    }

    @Override
    public List<UUID> orderedSectionIds(UUID revisionId) {
        return safe(() -> jdbc.query("""
                SELECT BIN_TO_UUID(id) section_id FROM quiz_revision_sections
                WHERE quiz_revision_id = UUID_TO_BIN(:revision) ORDER BY ordinal_slot
                """, revision(revisionId), (row, index) -> UUID.fromString(row.getString("section_id"))));
    }

    @Override
    public Optional<Receipt> receipt(UUID revisionId, UUID actorId, UUID commandId) {
        return safe(() -> jdbc.query("""
                SELECT request_hash, BIN_TO_UUID(policy_id) policy_id FROM section_execution_policy_receipts
                WHERE revision_id = UUID_TO_BIN(:revision) AND actor_id = UUID_TO_BIN(:actor)
                    AND command_id = UUID_TO_BIN(:command)
                """, receiptParams(revisionId, actorId, commandId),
                (row, index) -> new Receipt(row.getString("request_hash"), UUID.fromString(row.getString("policy_id"))))
                .stream().findFirst());
    }

    @Override
    public Optional<Stored> find(UUID revisionId, UUID policyId) {
        return stored(" AND id = UUID_TO_BIN(:id)",
                revision(revisionId).addValue("id", PrivateSqlText.of(policyId.toString())));
    }

    @Override
    public Optional<Stored> findByHash(UUID revisionId, String hash) {
        return stored(" AND policy_hash = :hash", revision(revisionId).addValue("hash", PrivateSqlText.of(hash)));
    }

    private Optional<Stored> stored(String condition, MapSqlParameterSource params) {
        return safe(() -> jdbc.query(SELECT_POLICY + condition, params, (row, index) -> new Stored(
                UUID.fromString(row.getString("id")), row.getInt("policy_version"), row.getString("canonical_policy"),
                row.getString("policy_hash"), row.getObject("published_at", LocalDateTime.class).toInstant(ZoneOffset.UTC)))
                .stream().findFirst());
    }

    @Override
    public void insert(UUID revisionId, Stored policy) {
        var params = revision(revisionId).addValue("id", PrivateSqlText.of(policy.id().toString()))
                .addValue("version", policy.version()).addValue("canonical", PrivateSqlText.of(policy.canonical()))
                .addValue("hash", PrivateSqlText.of(policy.hash()))
                .addValue("publishedAt", LocalDateTime.ofInstant(policy.publishedAt(), ZoneOffset.UTC));
        safe(() -> jdbc.update("""
                INSERT INTO section_execution_policies (revision_id, id, policy_version, canonical_policy, policy_hash, published_at)
                VALUES (UUID_TO_BIN(:revision), UUID_TO_BIN(:id), :version, :canonical, :hash, :publishedAt)
                """, params));
    }

    @Override
    public void record(UUID revisionId, UUID actorId, UUID commandId, Receipt receipt, Instant recordedAt) {
        var params = receiptParams(revisionId, actorId, commandId)
                .addValue("policy", PrivateSqlText.of(receipt.policyId().toString()))
                .addValue("requestHash", PrivateSqlText.of(receipt.requestHash()))
                .addValue("recordedAt", LocalDateTime.ofInstant(recordedAt, ZoneOffset.UTC));
        safe(() -> jdbc.update("""
                INSERT INTO section_execution_policy_receipts (revision_id, actor_id, command_id, policy_id, request_hash, recorded_at)
                VALUES (UUID_TO_BIN(:revision), UUID_TO_BIN(:actor), UUID_TO_BIN(:command), UUID_TO_BIN(:policy),
                    :requestHash, :recordedAt)
                """, params));
    }

    private static MapSqlParameterSource receiptParams(UUID revisionId, UUID actorId, UUID commandId) {
        return revision(revisionId).addValue("actor", PrivateSqlText.of(actorId.toString()))
                .addValue("command", PrivateSqlText.of(commandId.toString()));
    }

    private static MapSqlParameterSource revision(UUID revisionId) {
        return new MapSqlParameterSource("revision", PrivateSqlText.of(revisionId.toString()));
    }

    private static <T> T safe(Supplier<T> action) {
        try {
            return action.get();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
}
