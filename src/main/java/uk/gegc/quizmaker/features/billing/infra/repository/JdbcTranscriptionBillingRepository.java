package uk.gegc.quizmaker.features.billing.infra.repository;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.billing.application.TranscriptionBillingService.Failure;
import uk.gegc.quizmaker.features.billing.application.TranscriptionBillingService.Rejected;
import uk.gegc.quizmaker.features.billing.application.TranscriptionOutcomeAuthority.Fact;
import uk.gegc.quizmaker.features.billing.application.TranscriptionOutcomeAuthority.Outcome;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote.Confirmation;
import uk.gegc.quizmaker.features.billing.domain.model.TokenTransactionType;
import uk.gegc.quizmaker.features.billing.domain.repository.TranscriptionBillingRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;

import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class JdbcTranscriptionBillingRepository implements TranscriptionBillingRepository {
    // Preserve the full instant precision of the original offer, independently of HTTP mapper settings.
    private static final ObjectMapper V1 = JsonMapper.builder().addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();
    private final JdbcTemplate sql;

    @Override
    public Optional<Funds> lockFunds(UUID owner) {
        try {
            return sql.query("""
                    SELECT available_tokens, reserved_tokens FROM balances WHERE user_id=UUID_TO_BIN(?) FOR UPDATE
                    """, ps -> ps.setString(1, owner.toString()),
                    (rs, row) -> new Funds(rs.getLong(1), rs.getLong(2))).stream().findFirst();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override
    public Optional<Hold> lockCommand(UUID owner, UUID command) {
        try {
            return sql.query("""
                    SELECT BIN_TO_UUID(reservation_id), BIN_TO_UUID(offer_id), amount_tokens, confirmation_v1,
                           outcome, outcome_version, BIN_TO_UUID(transcript_id)
                    FROM transcription_reservations
                    WHERE user_id=UUID_TO_BIN(?) AND command_id=UUID_TO_BIN(?) FOR UPDATE
                    """, ps -> {
                ps.setString(1, owner.toString());
                ps.setString(2, command.toString());
            }, (rs, row) -> restore(rs, owner, command)).stream().findFirst();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private Hold restore(ResultSet rs, UUID owner, UUID command) throws SQLException {
        try {
            Confirmation saved = V1.readValue(rs.getBytes(4), Confirmation.class);
            var quote = saved.quote();
            if (!owner.equals(quote.source().ownerId()) || !command.equals(saved.commandId())
                    || !quote.offerId().equals(UUID.fromString(rs.getString(2))) || quote.amount() != rs.getLong(3)) {
                throw new Rejected(Failure.INVALID_EVIDENCE);
            }
            String outcome = rs.getString(5);
            String transcript = rs.getString(7);
            Fact terminal = outcome == null ? null : new Fact(saved, Outcome.valueOf(outcome), rs.getLong(6),
                    transcript == null ? null : UUID.fromString(transcript));
            return new Hold(UUID.fromString(rs.getString(1)), saved, terminal);
        } catch (IOException | IllegalArgumentException | NullPointerException invalid) {
            throw new Rejected(Failure.INVALID_EVIDENCE);
        }
    }

    @Override
    public void create(Hold hold) {
        byte[] evidence;
        try {
            evidence = V1.writeValueAsBytes(hold.confirmation());
        } catch (IOException invalid) {
            throw new Rejected(Failure.INVALID_EVIDENCE);
        }
        update("""
                INSERT INTO transcription_reservations
                    (reservation_id, user_id, command_id, offer_id, amount_tokens, confirmation_v1)
                VALUES(UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?)
                """, ps -> {
            ps.setString(1, hold.id().toString());
            ps.setString(2, hold.owner().toString());
            ps.setString(3, hold.confirmation().commandId().toString());
            ps.setString(4, hold.confirmation().quote().offerId().toString());
            ps.setLong(5, hold.amount());
            ps.setBytes(6, evidence);
        });
    }

    @Override
    public void finish(UUID id, Fact terminal) {
        update("""
                UPDATE transcription_reservations SET outcome=?, outcome_version=?, transcript_id=UUID_TO_BIN(?)
                WHERE reservation_id=UUID_TO_BIN(?) AND outcome IS NULL
                """, ps -> {
            ps.setString(1, terminal.outcome().name());
            ps.setLong(2, terminal.version());
            ps.setString(3, terminal.transcriptId() == null ? null : terminal.transcriptId().toString());
            ps.setString(4, id.toString());
        });
    }

    @Override
    public void recordMovement(Hold hold, TokenTransactionType type, Funds after) {
        update("""
                UPDATE balances SET available_tokens=?, reserved_tokens=?, version=version+1
                WHERE user_id=UUID_TO_BIN(?)
                """, ps -> {
            ps.setLong(1, after.available());
            ps.setLong(2, after.reserved());
            ps.setString(3, hold.owner().toString());
        });
        // Only the independent, opaque billing reference is visible in the history API.
        update("""
                INSERT INTO token_transactions
                    (id, user_id, type, source, amount_tokens, ref_id, idempotency_key,
                     balance_after_available, balance_after_reserved)
                VALUES(UUID_TO_BIN(?), UUID_TO_BIN(?), ?, 'TRANSCRIPTION', ?, ?, ?, ?, ?)
                """, ps -> {
            ps.setString(1, UUID.randomUUID().toString());
            ps.setString(2, hold.owner().toString());
            ps.setString(3, type.name());
            ps.setLong(4, type == TokenTransactionType.RESERVE ? 0 : hold.amount());
            ps.setString(5, hold.id().toString());
            ps.setString(6, "transcription:" + hold.id() + ":" + type.name());
            ps.setLong(7, after.available());
            ps.setLong(8, after.reserved());
        });
    }

    private void update(String statement, PreparedStatementSetter bind) {
        try {
            if (sql.update(statement, bind) != 1) throw new Rejected(Failure.INVALID_EVIDENCE);
        } catch (DuplicateKeyException conflict) {
            throw new Rejected(Failure.CONFLICT);
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
}
