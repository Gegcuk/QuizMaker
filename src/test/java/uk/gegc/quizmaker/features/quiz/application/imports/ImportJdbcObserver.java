package uk.gegc.quizmaker.features.quiz.application.imports;

import org.springframework.jdbc.datasource.DelegatingDataSource;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

final class ImportJdbcObserver {
    private static final Pattern SQL_SHAPE = Pattern.compile(
            "^\\s*(?:(insert\\s+into|delete\\s+from|update)\\s+(\\w+)|select\\b.*?\\bfrom\\s+(\\w+))",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private final ThreadLocal<Measurement> active = new ThreadLocal<>();

    Measurement measure() {
        return measure(null);
    }

    Measurement measure(String failSecondItemAfter) {
        if (active.get() != null) {
            throw new IllegalStateException("An import measurement is already active");
        }
        var measurement = new Measurement(failSecondItemAfter);
        active.set(measurement);
        return measurement;
    }

    DataSource observe(DataSource real) {
        return new DelegatingDataSource(real) {
            @Override
            public Connection getConnection() throws SQLException {
                return observeConnection(super.getConnection());
            }

            @Override
            public Connection getConnection(String username, String password) throws SQLException {
                return observeConnection(super.getConnection(username, password));
            }
        };
    }

    private Connection observeConnection(Connection real) {
        Measurement measurement = active.get();
        if (measurement == null) {
            return real;
        }
        var transaction = new ObservedTransaction(measurement);
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                (ignored, method, arguments) -> {
                    Object result = invoke(real, method, arguments);
                    return switch (method.getName()) {
                        case "prepareStatement" -> observeStatement((PreparedStatement) result, (String) arguments[0], transaction);
                        case "commit" -> {
                            if (transaction.wrote) measurement.committedWrites++;
                            transaction.wrote = false;
                            yield result;
                        }
                        case "rollback" -> {
                            if (transaction.wrote && (arguments == null || arguments.length == 0)) {
                                measurement.rolledBackWrites++;
                                transaction.wrote = false;
                            }
                            yield result;
                        }
                        default -> result;
                    };
                });
    }

    private PreparedStatement observeStatement(PreparedStatement real, String sql, ObservedTransaction transaction) {
        var match = SQL_SHAPE.matcher(sql);
        boolean contentProjection = sql.startsWith("SELECT CAST(CAST(? AS JSON)");
        if (!contentProjection && !match.find()) {
            return real;
        }
        boolean read = contentProjection || match.group(3) != null;
        String table = contentProjection ? "question_content_projection"
                : (read ? match.group(3) : match.group(2)).toLowerCase(Locale.ROOT);
        String operation = read ? "select" : match.group(1).split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        return (PreparedStatement) Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class}, new java.lang.reflect.InvocationHandler() {
                    private int pending;

                    @Override
                    public Object invoke(Object ignored, Method method, Object[] arguments) throws Throwable {
                        Object result = ImportJdbcObserver.invoke(real, method, arguments);
                        switch (method.getName()) {
                            case "addBatch" -> pending++;
                            case "clearBatch" -> pending = 0;
                            case "executeBatch", "executeLargeBatch" -> {
                                transaction.record(table, operation, read, pending);
                                pending = 0;
                            }
                            case "execute", "executeQuery", "executeUpdate", "executeLargeUpdate" ->
                                    transaction.record(table, operation, read, null);
                            default -> { }
                        }
                        return result;
                    }
                });
    }

    private static Object invoke(Object real, Method method, Object[] arguments) throws Throwable {
        try {
            return method.invoke(real, arguments);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private static final class ObservedTransaction {
        private final Measurement measurement;
        private boolean wrote;

        private ObservedTransaction(Measurement measurement) {
            this.measurement = measurement;
        }

        private void record(String table, String operation, boolean read, Integer batchLength) throws SQLException {
            if (read) {
                measurement.reads.merge(table, 1, Integer::sum);
                return;
            }
            wrote = true;
            String key = operation + " " + table;
            if (batchLength == null) {
                measurement.singles.merge(key, 1, Integer::sum);
            } else {
                measurement.batches.computeIfAbsent(key, ignored -> new ArrayList<>()).add(batchLength);
            }
            if (key.equals(measurement.failSecondItemAfter) && measurement.faultReachedAfterRows == 0
                    && measurement.committedWrites == 1) {
                int rows = batchLength == null ? 1 : batchLength;
                if (operation.equals("insert") || rows > 1) {
                    measurement.faultReachedAfterRows = rows;
                    throw new SQLIntegrityConstraintViolationException("Injected after an import write", "23000");
                }
            }
        }
    }

    final class Measurement implements AutoCloseable {
        final Map<String, Integer> reads = new TreeMap<>();
        final Map<String, Integer> singles = new TreeMap<>();
        final Map<String, List<Integer>> batches = new TreeMap<>();
        final long started = System.nanoTime();
        final String failSecondItemAfter;
        int committedWrites;
        int rolledBackWrites;
        int faultReachedAfterRows;

        private Measurement(String failSecondItemAfter) {
            this.failSecondItemAfter = failSecondItemAfter;
        }

        int writes(String key) {
            return singles.getOrDefault(key, 0) + batches.getOrDefault(key, List.of()).stream().mapToInt(Integer::intValue).sum();
        }

        int writeExecutions() {
            int singleExecutions = singles.values().stream().mapToInt(Integer::intValue).sum();
            int batchExecutions = batches.values().stream().mapToInt(List::size).sum();
            return singleExecutions + batchExecutions;
        }

        void report(String scenario) {
            long elapsedMillis = (System.nanoTime() - started) / 1_000_000;
            System.out.printf("Import JDBC %s: %d ms; singles=%s; batches=%s; reads=%s%n",
                    scenario, elapsedMillis, singles, batches, reads);
        }

        @Override
        public void close() {
            active.remove();
        }
    }
}
