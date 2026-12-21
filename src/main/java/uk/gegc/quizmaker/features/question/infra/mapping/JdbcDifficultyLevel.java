package uk.gegc.quizmaker.features.question.infra.mapping;

import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.DifficultyLevel;

import java.sql.ResultSet;
import java.sql.SQLException;

/** Reads the optional extension from a question row, including baseline snapshots without these columns. */
public final class JdbcDifficultyLevel {
    private JdbcDifficultyLevel() { }

    public static DifficultyLevel read(ResultSet row, Difficulty projection) throws SQLException {
        String version;
        try {
            version = row.getString("difficulty_scale_version");
        } catch (SQLException missing) {
            if ("S0022".equals(missing.getSQLState()) || "42S22".equals(missing.getSQLState())) return null;
            throw missing;
        }
        return DifficultyLevel.stored(projection, version, row.getObject("difficulty_grade", Integer.class));
    }
}
