package uk.gegc.quizmaker.shared.testing;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

/** Ordered, transactional teardown for a suite's private MySQL catalog. Only pass fixed fixture SQL. */
public final class MySqlFixtureCleanup {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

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
}
