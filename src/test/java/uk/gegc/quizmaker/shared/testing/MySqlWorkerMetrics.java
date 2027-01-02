package uk.gegc.quizmaker.shared.testing;

import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.TestInstanceFactoryContext;
import org.junit.jupiter.api.extension.TestInstancePreConstructCallback;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.StringJoiner;

/** One sequential class on a dedicated server. Never read statement text or use the application pool. */
public final class MySqlWorkerMetrics implements BeforeAllCallback, AfterAllCallback, TestInstancePreConstructCallback {
    private static final ExtensionContext.Namespace KEY = ExtensionContext.Namespace.create(MySqlWorkerMetrics.class);

    // PER_CLASS Spring tests can run all migrations before the first BeforeAll callback.
    @Override
    public void preConstructTestInstance(TestInstanceFactoryContext factory, ExtensionContext context) {
        if (context.getTestInstanceLifecycle().orElse(TestInstance.Lifecycle.PER_METHOD) == TestInstance.Lifecycle.PER_CLASS) begin(context);
    }

    @Override
    public void beforeAll(ExtensionContext context) {
        begin(context);
    }

    private static void begin(ExtensionContext context) {
        String fork = System.getProperty("quizmaker.tests.context-fork");
        var suite = context.getRequiredTestClass();
        if (fork == null || !fork.matches("[1-4]") || suite.getEnclosingClass() != null
                || !suite.getSimpleName().contains("MySql")) return;
        String port = System.getenv("TEST_MYSQL_PORT");
        int base = Integer.getInteger("quizmaker.tests.context-port-base", 33900);
        if (!Integer.toString(base + Integer.parseInt(fork)).equals(port)) return;
        var store = context.getStore(KEY);
        if (store.get(suite) != null) return;
        long pid = ProcessHandle.current().pid();
        System.out.println("[mysql-begin] " + pid + " " + suite.getName());
        var window = new Window();
        store.put(suite, window);
        try {
            window.connection = DriverManager.getConnection("jdbc:mysql://127.0.0.1:" + port
                            + "/performance_schema?useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=3000&socketTimeout=5000",
                    System.getenv("TEST_MYSQL_ADMIN_USERNAME"), System.getenv("TEST_MYSQL_ADMIN_PASSWORD"));
            window.start = read(window.connection);
        } catch (SQLException | RuntimeException ignored) {
            // An unavailable probe never turns a test green or reports a zero measurement.
        }
    }

    @Override
    public void afterAll(ExtensionContext context) {
        var suite = context.getRequiredTestClass();
        var window = context.getStore(KEY).remove(suite, Window.class);
        if (window == null) return;
        String values = "unavailable";
        try (window) {
            if (window.start != null) values = delta(window.start, read(window.connection));
        } catch (SQLException | RuntimeException ignored) {
            // Do not expose server messages, SQL or connection details.
        }
        System.out.println("[mysql-end] " + ProcessHandle.current().pid() + " " + suite.getName() + " " + values);
    }

    private static final class Window implements ExtensionContext.Store.CloseableResource, AutoCloseable {
        Connection connection;
        long[] start;

        @Override public void close() throws SQLException {
            if (connection != null) connection.close();
        }
    }

    private static long[] read(Connection connection) throws SQLException {
        try (var statement = connection.createStatement();
             var result = statement.executeQuery("""
                     SELECT (SELECT VARIABLE_VALUE FROM global_status WHERE VARIABLE_NAME='Questions'),
                            (SELECT COUNT_STAR FROM events_transactions_summary_global_by_event_name WHERE EVENT_NAME='transaction'),
                            (SELECT COUNT_STAR FROM events_statements_summary_global_by_event_name
                             WHERE EVENT_NAME='statement/sql/rollback'),
                            (SELECT VARIABLE_VALUE FROM global_status WHERE VARIABLE_NAME='Connections'),
                            (SELECT SUM(COUNT_STAR) FROM events_statements_summary_global_by_event_name
                             WHERE EVENT_NAME REGEXP '^statement/sql/(create|alter|drop|rename|truncate)(_|$)'),
                            SUM(SUM_NUMBER_OF_BYTES_WRITE), SUM(SUM_TIMER_WAIT) DIV 1000000000
                     FROM file_summary_by_event_name
                     WHERE EVENT_NAME LIKE 'wait/io/file/innodb/%' OR EVENT_NAME LIKE 'wait/io/file/sql/binlog%'
                     """)) {
            if (!result.next()) return null;
            var counters = new long[7];
            for (int i = 0; i < counters.length; i++) {
                counters[i] = result.getLong(i + 1);
                if (result.wasNull()) return null;
            }
            return counters;
        }
    }

    static String delta(long[] before, long[] after) {
        if (after == null) return "unavailable";
        var fields = new StringJoiner(" ");
        for (int i = 0; i < before.length; i++) {
            // Questions includes the second observation itself. One connection spans both samples.
            long change = after[i] - before[i] - (i == 0 ? 1 : 0);
            if (change < 0) return "unavailable";
            fields.add(Long.toString(change));
        }
        return fields.toString();
    }
}
