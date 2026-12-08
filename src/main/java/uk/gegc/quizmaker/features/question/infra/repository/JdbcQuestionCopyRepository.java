package uk.gegc.quizmaker.features.question.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.jdbc.support.SqlValue;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.question.application.QuestionCopyService.CopyReceipt;
import uk.gegc.quizmaker.features.question.application.QuestionCopyService.Scope;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionCopyRepository;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcQuestionCopyRepository implements QuestionCopyRepository {
    private final NamedParameterJdbcTemplate sql;

    public JdbcQuestionCopyRepository(NamedParameterJdbcTemplate sql) {
        this.sql = sql;
    }

    @Override
    public boolean lockMembership(Scope scope) {
        return safe(() -> !sql.query("""
                SELECT 1 FROM quiz_questions
                WHERE quiz_id=UUID_TO_BIN(:quiz) AND question_id=UUID_TO_BIN(:question) FOR SHARE
                """, scope(scope), (rs, row) -> true).isEmpty());
    }

    @Override
    public boolean isEditableDraft(UUID quizId) {
        return safe(() -> !sql.query("""
                SELECT 1 FROM quizzes WHERE quiz_id=UUID_TO_BIN(:quiz)
                  AND status='DRAFT' AND COALESCE(locked_for_review, FALSE)=FALSE AND is_deleted=FALSE FOR SHARE
                """, new MapSqlParameterSource("quiz", id(quizId)), (rs, row) -> true).isEmpty());
    }

    @Override
    public Optional<String> lockActiveUsername(UUID userId) {
        return safe(() -> sql.query("""
                SELECT username FROM users WHERE user_id=UUID_TO_BIN(:user)
                  AND is_active=TRUE AND is_deleted=FALSE FOR SHARE
                """, new MapSqlParameterSource("user", id(userId)), (rs, row) -> rs.getString(1))
                .stream().findFirst());
    }

    @Override
    public boolean activeGrant(Scope scope, UUID ownerId, UUID recipientId) {
        return safe(() -> !sql.query("""
                SELECT 1 FROM question_copy_grants
                WHERE quiz_id=UUID_TO_BIN(:quiz) AND question_id=UUID_TO_BIN(:question)
                  AND recipient_id=UUID_TO_BIN(:recipient) AND owner_id=UUID_TO_BIN(:owner) AND active=TRUE
                FOR SHARE
                """, grant(scope, ownerId, recipientId), (rs, row) -> true).isEmpty());
    }

    @Override
    public void setGrant(Scope scope, UUID ownerId, UUID recipientId, boolean active) {
        safe(() -> sql.update("""
                INSERT INTO question_copy_grants (quiz_id, question_id, recipient_id, owner_id, active)
                VALUES (UUID_TO_BIN(:quiz), UUID_TO_BIN(:question), UUID_TO_BIN(:recipient), UUID_TO_BIN(:owner), :active)
                ON DUPLICATE KEY UPDATE active=:active
                """, grant(scope, ownerId, recipientId).addValue("active", active)));
    }

    @Override
    public SourceContent sourceContent(UUID questionId) {
        return safe(() -> sql.queryForObject("""
                SELECT type, content, BIN_TO_UUID(attachment_asset_id) asset, attachment_url
                FROM questions WHERE id=UUID_TO_BIN(:question) AND is_deleted=FALSE
                """, new MapSqlParameterSource("question", id(questionId)), (rs, row) ->
                new SourceContent(rs.getString("type"), rs.getString("content"),
                        uuid(rs, "asset"), rs.getString("attachment_url"))));
    }

    @Override
    public CopyReceipt insertCopy(Command command, Instant now) {
        return safe(() -> {
            var copy = new CopyReceipt(UUID.randomUUID(), UUID.randomUUID());
            var parameters = scope(command.scope()).addValue("owner", id(command.actorId()))
                    .addValue("copy", id(copy.questionId())).addValue("revision", id(copy.sourceQuestionRevisionId()))
                    .addValue("at", Timestamp.from(now));
            // Record an authoring snapshot, never a published item or executable contract.
            requireOne(sql.update("""
                    INSERT INTO question_revisions (id, question_id, schema_version, question_type, difficulty,
                        question_text, content, hint, explanation, attachment_url, attachment_asset_id, created_at)
                    SELECT UUID_TO_BIN(:revision), id, 1, type, difficulty, question, content, hint, explanation,
                           attachment_url, attachment_asset_id, :at
                    FROM questions WHERE id=UUID_TO_BIN(:question) AND is_deleted=FALSE
                    """, parameters));
            requireOne(sql.update("""
                    INSERT INTO questions (id, type, difficulty, question, content, hint, explanation,
                        attachment_asset_id, source_owner_id, created_at, updated_at, is_deleted)
                    SELECT UUID_TO_BIN(:copy), type, difficulty, question, content, hint, explanation,
                           attachment_asset_id, UUID_TO_BIN(:owner), :at, :at, FALSE
                    FROM questions WHERE id=UUID_TO_BIN(:question) AND is_deleted=FALSE
                    """, parameters));
            requireOne(sql.update("""
                    INSERT INTO question_source_authorities (question_id, owner_id)
                    VALUES (UUID_TO_BIN(:copy), UUID_TO_BIN(:owner))
                    """, parameters));
            requireOne(sql.update("""
                    INSERT INTO quiz_questions (question_id, quiz_id) VALUES (UUID_TO_BIN(:copy), UUID_TO_BIN(:quiz))
                    """, parameters));
            sql.update("""
                    INSERT INTO question_tags (question_id, tag_id)
                    SELECT UUID_TO_BIN(:copy), tag_id FROM question_tags WHERE question_id=UUID_TO_BIN(:question)
                    """, parameters);
            return copy;
        });
    }

    private static void requireOne(int affected) {
        if (affected != 1) throw new IllegalStateException("Question copy write did not affect one row");
    }

    @Override
    public Optional<CopyReceipt> publishedCopyReceipt(Command command) {
        var parameters = scope(command.scope()).addValues(commandKey(command).getValues())
                .addValue("recipient", id(command.recipientId()));
        return safe(() -> sql.query("""
                SELECT BIN_TO_UUID(receipt.copy_id) copy, BIN_TO_UUID(receipt.source_revision_id) revision
                FROM question_copy_commands receipt
                JOIN quizzes quiz ON quiz.quiz_id=receipt.quiz_id
                WHERE receipt.actor_id=UUID_TO_BIN(:actor) AND receipt.command_id=UUID_TO_BIN(:command)
                  AND receipt.quiz_id=UUID_TO_BIN(:quiz) AND receipt.question_id=UUID_TO_BIN(:question)
                  AND receipt.recipient_id=UUID_TO_BIN(:recipient) AND receipt.operation='COPY' AND receipt.completed=TRUE
                  AND quiz.visibility='PUBLIC' AND quiz.status='PUBLISHED' AND quiz.is_deleted=FALSE
                """, parameters, (rs, row) -> new CopyReceipt(uuid(rs, "copy"), uuid(rs, "revision")))
                .stream().findFirst());
    }

    @Override
    public CommandReceipt reserve(Command command, Instant now) {
        return safe(() -> {
            var key = commandKey(command);
            var parameters = scope(command.scope()).addValues(key.getValues())
                    .addValue("recipient", id(command.recipientId())).addValue("operation", command.operation().name())
                    .addValue("at", Timestamp.from(now));
            sql.update("""
                    INSERT INTO question_copy_commands
                        (actor_id, command_id, quiz_id, question_id, recipient_id, operation, created_at)
                    VALUES (UUID_TO_BIN(:actor), UUID_TO_BIN(:command), UUID_TO_BIN(:quiz), UUID_TO_BIN(:question),
                            UUID_TO_BIN(:recipient), :operation, :at)
                    ON DUPLICATE KEY UPDATE command_id=question_copy_commands.command_id
                    """, parameters);
            return sql.queryForObject("""
                    SELECT BIN_TO_UUID(quiz_id) quiz, BIN_TO_UUID(question_id) question,
                           BIN_TO_UUID(recipient_id) recipient, operation, completed,
                           BIN_TO_UUID(copy_id) copy, BIN_TO_UUID(source_revision_id) revision
                    FROM question_copy_commands
                    WHERE actor_id=UUID_TO_BIN(:actor) AND command_id=UUID_TO_BIN(:command) FOR UPDATE
                    """, key, (rs, row) -> {
                var stored = new Command(command.actorId(), command.commandId(),
                        new Scope(uuid(rs, "quiz"), uuid(rs, "question")), uuid(rs, "recipient"),
                        Operation.valueOf(rs.getString("operation")));
                UUID copyId = uuid(rs, "copy");
                return new CommandReceipt(stored, rs.getBoolean("completed"),
                        copyId == null ? null : new CopyReceipt(copyId, uuid(rs, "revision")));
            });
        });
    }

    @Override
    public void complete(Command command, CopyReceipt copy) {
        var parameters = commandKey(command).addValue("copy", id(copy == null ? null : copy.questionId()))
                .addValue("revision", id(copy == null ? null : copy.sourceQuestionRevisionId()));
        if (safe(() -> sql.update("""
                UPDATE question_copy_commands SET completed=TRUE, copy_id=UUID_TO_BIN(:copy),
                    source_revision_id=UUID_TO_BIN(:revision)
                WHERE actor_id=UUID_TO_BIN(:actor) AND command_id=UUID_TO_BIN(:command) AND completed=FALSE
                """, parameters)) != 1) {
            throw new IllegalStateException("Question copy receipt could not be completed");
        }
    }

    private static MapSqlParameterSource scope(Scope scope) {
        return new MapSqlParameterSource("quiz", id(scope.quizId())).addValue("question", id(scope.questionId()));
    }

    private static MapSqlParameterSource grant(Scope scope, UUID ownerId, UUID recipientId) {
        return scope(scope).addValue("owner", id(ownerId)).addValue("recipient", id(recipientId));
    }

    private static MapSqlParameterSource commandKey(Command command) {
        return new MapSqlParameterSource("actor", id(command.actorId())).addValue("command", id(command.commandId()));
    }

    private static SqlValue id(UUID value) {
        return value == null ? null : PrivateSqlText.of(value.toString());
    }

    private static UUID uuid(ResultSet row, String column) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : UUID.fromString(value);
    }

    private static <T> T safe(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }
}
