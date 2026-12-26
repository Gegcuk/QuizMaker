package uk.gegc.quizmaker.features.quiz.infra.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
@RequiredArgsConstructor
public class JdbcImportQuestionContent {
    private final JdbcTemplate jdbc;

    /** Projects the same text representation as a read from a MySQL JSON column. */
    public List<String> projectStoredJson(List<String> serializedQuestions) {
        return jdbc.queryForList("""
                SELECT CAST(input.body AS CHAR CHARACTER SET utf8mb4)
                FROM JSON_TABLE(?, '$[*]' COLUMNS (
                    item_index FOR ORDINALITY,
                    body JSON PATH '$' ERROR ON EMPTY ERROR ON ERROR
                )) AS input
                ORDER BY input.item_index
                """, String.class, "[" + String.join(",", serializedQuestions) + "]");
    }
}
