package uk.gegc.quizmaker.features.quiz.infra.repository;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizScenarioAuthoringRepository;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcQuizScenarioAuthoringRepository implements QuizScenarioAuthoringRepository {
    private final NamedParameterJdbcTemplate sql;

    public JdbcQuizScenarioAuthoringRepository(NamedParameterJdbcTemplate sql) {
        this.sql = sql;
    }

    @Override
    public Optional<Receipt> receipt(UUID quizId, UUID actorId, UUID commandId) {
        return sql.query("""
                SELECT BIN_TO_UUID(revision_id) revision_id, request_hash FROM quiz_scenario_author_receipts
                WHERE quiz_id=UUID_TO_BIN(:quiz) AND actor_id=UUID_TO_BIN(:actor) AND command_id=UUID_TO_BIN(:command)
                """, Map.of("quiz", PrivateSqlText.of(quizId.toString()), "actor", PrivateSqlText.of(actorId.toString()), "command", PrivateSqlText.of(commandId.toString())),
                (row, index) -> new Receipt(UUID.fromString(row.getString("revision_id")), row.getBytes("request_hash")))
                .stream().findFirst();
    }

    @Override
    public boolean published(UUID quizId, UUID revisionId) {
        return !sql.query("""
                SELECT 1 FROM quiz_scenario_author_receipts
                WHERE revision_id=UUID_TO_BIN(:revision) AND quiz_id=UUID_TO_BIN(:quiz)
                """, Map.of("quiz", PrivateSqlText.of(quizId.toString()), "revision", PrivateSqlText.of(revisionId.toString())), (row, index) -> true).isEmpty();
    }

    @Override
    public void record(UUID quizId, UUID actorId, UUID commandId, Receipt receipt) {
        sql.update("""
                INSERT INTO quiz_scenario_author_receipts (quiz_id, actor_id, command_id, request_hash, revision_id)
                VALUES (UUID_TO_BIN(:quiz), UUID_TO_BIN(:actor), UUID_TO_BIN(:command), :hash, UUID_TO_BIN(:revision))
                """, Map.of("quiz", PrivateSqlText.of(quizId.toString()), "actor", PrivateSqlText.of(actorId.toString()), "command", PrivateSqlText.of(commandId.toString()),
                "hash", receipt.requestHash(), "revision", PrivateSqlText.of(receipt.revisionId().toString())));
    }
}
