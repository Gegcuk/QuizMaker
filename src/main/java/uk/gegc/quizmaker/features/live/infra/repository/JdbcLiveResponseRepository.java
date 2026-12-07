package uk.gegc.quizmaker.features.live.infra.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.live.application.LiveResponseService.Acknowledgement;
import uk.gegc.quizmaker.features.live.domain.repository.LiveResponseRepository;
import uk.gegc.quizmaker.features.question.domain.model.contract.QuestionContractBinding;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

@Repository
public class JdbcLiveResponseRepository implements LiveResponseRepository {
    private final JdbcTemplate jdbc;

    public JdbcLiveResponseRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Receipt> receipt(UUID sessionId, UUID membershipId, UUID commandId) {
        return safe(() -> jdbc.query("""
                SELECT BIN_TO_UUID(id) id, command_hash, round_number, round_version,
                       BIN_TO_UUID(item_id) item_id, received_at
                FROM live_round_responses
                WHERE session_id=UUID_TO_BIN(?) AND membership_id=UUID_TO_BIN(?) AND command_id=UUID_TO_BIN(?)
                """, (row, index) -> receipt(row), sessionId.toString(), membershipId.toString(),
                commandId.toString())).stream().findFirst();
    }

    @Override
    public boolean hasResponse(UUID sessionId, UUID membershipId, int roundNumber) {
        return Boolean.TRUE.equals(safe(() -> jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM live_round_responses
                    WHERE session_id=UUID_TO_BIN(?) AND membership_id=UUID_TO_BIN(?) AND round_number=?)
                """, Boolean.class, sessionId.toString(), membershipId.toString(), roundNumber)));
    }

    @Override
    public void append(UUID sessionId, UUID membershipId, UUID commandId, Receipt receipt,
                       QuestionContractBinding binding, String normalizedResponse) {
        var ack = receipt.acknowledgement();
        safe(() -> jdbc.update("""
                INSERT INTO live_round_responses (id, session_id, membership_id, round_number, round_version, item_id,
                    command_id, command_hash, question_revision_id, binding_hash, received_at, normalized_response)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?, UUID_TO_BIN(?), UUID_TO_BIN(?), ?,
                        UUID_TO_BIN(?), ?, ?, ?)
                """, ack.responseId().toString(), sessionId.toString(), membershipId.toString(), ack.roundNumber(),
                ack.roundVersion(), ack.itemId().toString(), commandId.toString(), receipt.commandHash(),
                binding.questionRevisionId().toString(), binding.fingerprint(),
                LocalDateTime.ofInstant(ack.receivedAt(), ZoneOffset.UTC), PrivateSqlText.of(normalizedResponse)));
    }

    private static Receipt receipt(ResultSet row) throws SQLException {
        return new Receipt(row.getString("command_hash"), new Acknowledgement(UUID.fromString(row.getString("id")),
                row.getInt("round_number"), row.getLong("round_version"), UUID.fromString(row.getString("item_id")),
                row.getObject("received_at", LocalDateTime.class).toInstant(ZoneOffset.UTC)));
    }

    private static <T> T safe(Supplier<T> work) {
        try {
            return work.get();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
}
