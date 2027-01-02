package uk.gegc.quizmaker.shared.testing;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.HashSet;
import java.util.List;
import java.util.StringJoiner;

/** Ordered, transactional teardown for a suite's private MySQL catalog. Only pass fixed fixture SQL. */
public final class MySqlFixtureCleanup {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public MySqlFixtureCleanup(DriverManagerDataSource source) {
        this(source.getUrl(), source.getUsername(), source.getPassword());
    }

    public MySqlFixtureCleanup(String url, String username, String password) {
        // Only teardown may rewrite batches. Leave the application pool, SQL observers and Flyway alone.
        var source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?")
                + "rewriteBatchedStatements=true&continueBatchOnError=false", username, password);
        jdbc = new JdbcTemplate(source);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
    }

    public void execute(List<String> statements) {
        // The transaction owns one connection for this batch and closes it on both commit and rollback.
        transaction.executeWithoutResult(status -> jdbc.batchUpdate(statements.toArray(String[]::new)));
    }

    /** For trigger-protected fixture groups that already require TRUNCATE in a private, quiescent catalog. */
    public static void truncatePopulated(JdbcTemplate jdbc, List<String> tables) {
        if (tables.isEmpty()) return;
        var probes = new StringJoiner(" UNION ALL ");
        var names = new StringJoiner(",");
        for (String table : tables) {
            if (!table.matches("[a-z][a-z0-9_]{0,63}")) throw new IllegalArgumentException("Invalid fixture table");
            probes.add("SELECT '" + table + "' WHERE EXISTS (SELECT 1 FROM `" + table + "`)");
            names.add("'" + table + "'");
        }
        // An empty auto-increment table still needs its next ID reset. Never rely on estimated row counts.
        probes.add("SELECT table_name FROM information_schema.columns WHERE table_schema=DATABASE()"
                + " AND table_name IN (" + names + ") AND extra LIKE '%auto_increment%'");
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            try (var statement = connection.createStatement()) {
                var needed = new HashSet<String>();
                try (var rows = statement.executeQuery(probes.toString())) {
                    while (rows.next()) needed.add(rows.getString(1));
                }
                if (needed.isEmpty()) return null;
                // Keep DDL outside the transactional DELETE batch and restore checks on this same connection.
                statement.execute("SET SESSION FOREIGN_KEY_CHECKS=0");
                try {
                    for (String table : tables) {
                        if (needed.contains(table)) statement.execute("TRUNCATE TABLE `" + table + "`");
                    }
                } finally {
                    statement.execute("SET SESSION FOREIGN_KEY_CHECKS=1");
                }
                return null;
            }
        });
    }
}
