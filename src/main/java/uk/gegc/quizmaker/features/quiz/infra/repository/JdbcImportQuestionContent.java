package uk.gegc.quizmaker.features.quiz.infra.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class JdbcImportQuestionContent {
    private final JdbcTemplate jdbc;

    /** Projects the same text representation as a read from a MySQL JSON column. */
    public List<String> projectStoredJson(List<String> serializedQuestions) {
        int size = serializedQuestions.size();
        if (size == 0) {
            return List.of();
        }
        // Each column has the same depth as the JSON document that will be stored.
        var columns = Collections.nCopies(size, "CAST(CAST(? AS JSON) AS CHAR CHARACTER SET utf8mb4)");
        var arguments = serializedQuestions.stream().map(PrivateSqlText::of).toArray();
        return jdbc.queryForObject("SELECT " + String.join(", ", columns), (row, rowNumber) -> {
            var projected = new ArrayList<String>(size);
            for (int column = 1; column <= size; column++) {
                projected.add(row.getString(column));
            }
            return projected;
        }, arguments);
    }
}
