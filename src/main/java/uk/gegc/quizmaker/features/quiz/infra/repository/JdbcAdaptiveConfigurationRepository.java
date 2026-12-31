package uk.gegc.quizmaker.features.quiz.infra.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.SqlValue;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveStrategyConfig;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.features.quiz.domain.repository.AdaptiveConfigurationRepository;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.Reason.INVALID_RETAINED_REVISION;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.require;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcAdaptiveConfigurationRepository implements AdaptiveConfigurationRepository {
    private static final JsonMapper JSON = JsonMapper.builder()
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES).build();
    private static final String SELECT = """
            SELECT BIN_TO_UUID(c.id), BIN_TO_UUID(c.quiz_id), BIN_TO_UUID(c.quiz_revision_id),
                   c.fingerprint, c.strategy_version, c.definition
            """;
    private final JdbcTemplate sql;

    public JdbcAdaptiveConfigurationRepository(JdbcTemplate sql) { this.sql = sql; }

    @Override public Optional<Saved> find(UUID quizId, UUID revisionId, String fingerprint) {
        return query("c.quiz_id=UUID_TO_BIN(?) AND c.quiz_revision_id=UUID_TO_BIN(?) AND c.fingerprint=?",
                id(quizId), id(revisionId), PrivateSqlText.of(fingerprint));
    }

    @Override public Optional<Saved> read(UUID quizId, UUID configurationId) {
        return query("c.quiz_id=UUID_TO_BIN(?) AND c.id=UUID_TO_BIN(?)", id(quizId), id(configurationId));
    }

    private Optional<Saved> query(String where, Object... args) {
        try {
            return sql.query(SELECT + " FROM quiz_adaptive_configurations c WHERE " + where,
                    (row, n) -> saved(row), args).stream().findFirst();
        } catch (DataAccessException failure) { throw PublicationException.persistenceUnavailable(failure); }
    }

    @Override public Optional<Receipt> receipt(UUID quizId, UUID actor, UUID command) {
        try {
            return sql.query(SELECT + """
                    , r.quiz_publication_version
                    FROM quiz_adaptive_receipts r JOIN quiz_adaptive_configurations c ON c.id=r.configuration_id
                    WHERE r.quiz_id=UUID_TO_BIN(?) AND r.actor_id=UUID_TO_BIN(?) AND r.command_id=UUID_TO_BIN(?)
                    """, (row, n) -> new Receipt(saved(row), row.getLong(7)), id(quizId), id(actor), id(command))
                    .stream().findFirst();
        } catch (DataAccessException failure) { throw PublicationException.persistenceUnavailable(failure); }
    }

    private static Saved saved(ResultSet row) throws SQLException {
        try {
            var config = JSON.readValue(row.getString(6), AdaptiveStrategyConfig.class);
            require(config != null && config.version() == row.getInt(5), INVALID_RETAINED_REVISION);
            return new Saved(UUID.fromString(row.getString(1)), UUID.fromString(row.getString(2)),
                    UUID.fromString(row.getString(3)), row.getString(4), config);
        } catch (JsonProcessingException | IllegalArgumentException failure) {
            throw new PublicationException(INVALID_RETAINED_REVISION);
        }
    }

    @Override public void insert(Saved saved, UUID actor, Instant at) {
        try {
            sql.update("""
                    INSERT INTO quiz_adaptive_configurations
                        (id,quiz_id,quiz_revision_id,strategy_version,fingerprint,definition,published_by,published_at)
                    VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),?,?,?,UUID_TO_BIN(?),?)
                    """, id(saved.id()), id(saved.quizId()), id(saved.revisionId()), saved.configuration().version(),
                    PrivateSqlText.of(saved.fingerprint()), PrivateSqlText.of(JSON.writeValueAsString(saved.configuration())),
                    id(actor), Timestamp.from(at));
        } catch (JsonProcessingException failure) { throw new PublicationException(INVALID_RETAINED_REVISION); }
        catch (DataAccessException failure) { throw PublicationException.persistenceUnavailable(failure); }
    }

    @Override public void record(Receipt receipt, UUID actor, UUID command) {
        try {
            sql.update("""
                    INSERT INTO quiz_adaptive_receipts
                        (quiz_id,actor_id,command_id,quiz_publication_version,configuration_id)
                    VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),?,UUID_TO_BIN(?))
                    """, id(receipt.saved().quizId()), id(actor), id(command), receipt.publicationVersion(), id(receipt.saved().id()));
        } catch (DataAccessException failure) { throw PublicationException.persistenceUnavailable(failure); }
    }

    private static SqlValue id(UUID value) { return PrivateSqlText.of(value.toString()); }
}
