package uk.gegc.quizmaker.shared.transaction;

import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.sql.DataSource;
import java.util.Optional;

/** Finds the caller's JDBC resource without opening a connection or changing the transaction. */
public final class EnlistedJdbcConnection {
    private EnlistedJdbcConnection() { }

    public static Optional<ConnectionHolder> find(PlatformTransactionManager manager) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return Optional.empty();
        DataSource source = manager instanceof JpaTransactionManager jpa ? jpa.getDataSource()
                : manager instanceof DataSourceTransactionManager jdbc ? jdbc.getDataSource() : null;
        return source != null && TransactionSynchronizationManager.getResource(source) instanceof ConnectionHolder holder
                ? Optional.of(holder) : Optional.empty();
    }
}
