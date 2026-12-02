package uk.gegc.quizmaker.features.quiz.infra.repository;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/** Writes a batch of shared immutable rows on the caller's transaction-bound connection. */
final class JdbcImmutableRevisionRows {
    private JdbcImmutableRevisionRows() { }

    /**
     * Returns only the rows inserted by this caller. The statement must have a single unique key
     * defining the row's identity. The verifier compares the current committed values of duplicates.
     */
    static <T> List<T> insert(NamedParameterJdbcTemplate jdbc, String sql, List<T> rows,
                              Function<T, SqlParameterSource> parameters, Consumer<List<T>> verifyDuplicates) {
        return jdbc.getJdbcTemplate().execute((ConnectionCallback<List<T>>) connection -> {
            var savepoint = connection.setSavepoint();
            try {
                jdbc.batchUpdate(sql, rows.stream().map(parameters).toArray(SqlParameterSource[]::new));
            } catch (DuplicateKeyException collision) {
                // JDBC batches can fail after writing a subset, with driver-dependent update counts.
                connection.rollback(savepoint);
                connection.releaseSavepoint(savepoint);
                var inserted = new ArrayList<T>(rows.size());
                var duplicates = new ArrayList<T>();
                for (var row : rows) {
                    try {
                        jdbc.update(sql, parameters.apply(row));
                        inserted.add(row);
                    } catch (DuplicateKeyException duplicate) {
                        duplicates.add(row);
                    }
                }
                if (!duplicates.isEmpty()) verifyDuplicates.accept(duplicates);
                return inserted;
            }
            connection.releaseSavepoint(savepoint);
            return rows;
        });
    }
}
