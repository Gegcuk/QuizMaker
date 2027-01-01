package uk.gegc.quizmaker.features.attempt.response;

import org.springframework.jdbc.datasource.DelegatingDataSource;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** Measures and faults actual SQL without replacing persistence, authentication or transactions. */
final class AcceptanceDataSource extends DelegatingDataSource {
    interface SqlHook { void run(String sql, int connection) throws SQLException; }
    volatile SqlHook beforeSql;
    volatile SqlHook afterSql;
    final java.util.concurrent.atomic.AtomicBoolean failBeforeCommit = new java.util.concurrent.atomic.AtomicBoolean();
    final java.util.concurrent.atomic.AtomicBoolean failAfterCommit = new java.util.concurrent.atomic.AtomicBoolean();
    final java.util.concurrent.atomic.AtomicLong executedStatements = new java.util.concurrent.atomic.AtomicLong();
    final ConcurrentLinkedQueue<String> selects = new ConcurrentLinkedQueue<>();
    final List<Integer> sqlErrorCodes = new CopyOnWriteArrayList<>();
    private final AtomicInteger connections = new AtomicInteger();

    AcceptanceDataSource(DataSource target) { super(target); }

    @Override
    public Connection getConnection() throws SQLException {
        Connection target = super.getConnection();
        int connectionId = connections.incrementAndGet();
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, arguments) -> {
                    try {
                        if (method.getName().equals("commit") && failBeforeCommit.compareAndSet(true, false))
                            throw new SQLException("private-commit-marker", "08006");
                        Object result = method.invoke(target, arguments);
                        if (method.getName().equals("commit") && failAfterCommit.compareAndSet(true, false))
                            throw new SQLException("private-commit-marker", "08006");
                        if (method.getName().equals("prepareStatement") && arguments[0] instanceof String statement) {
                            return observe((PreparedStatement) result, statement, connectionId);
                        }
                        if (method.getName().equals("createStatement")) return observe((Statement) result, connectionId);
                        return result;
                    } catch (InvocationTargetException failure) { throw failure.getCause(); }
                });
    }

    private PreparedStatement observe(PreparedStatement target, String sql, int connectionId) {
        return (PreparedStatement) Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class}, (proxy, method, arguments) -> {
                    if (method.getName().startsWith("execute")) {
                        executedStatements.incrementAndGet();
                        if (sql.stripLeading().regionMatches(true, 0, "SELECT", 0, 6)) selects.add(sql);
                        var hook = beforeSql;
                        if (hook != null) hook.run(sql, connectionId);
                    }
                    try {
                        Object result = method.invoke(target, arguments);
                        var after = afterSql;
                        if (method.getName().startsWith("execute") && after != null) after.run(sql, connectionId);
                        return result;
                    }
                    catch (InvocationTargetException failure) {
                        if (failure.getCause() instanceof SQLException sqlFailure) sqlErrorCodes.add(sqlFailure.getErrorCode());
                        throw failure.getCause();
                    }
                });
    }

    private Statement observe(Statement target, int connectionId) {
        return (Statement) Proxy.newProxyInstance(Statement.class.getClassLoader(),new Class<?>[]{Statement.class},
                (proxy,method,arguments)->{
                    String sql=method.getName().startsWith("execute") && arguments!=null && arguments.length>0
                            && arguments[0] instanceof String text ? text : null;
                    if(sql!=null) {
                        executedStatements.incrementAndGet();
                        if(sql.stripLeading().regionMatches(true, 0, "SELECT", 0, 6)) selects.add(sql);
                        var before=beforeSql; if(before!=null) before.run(sql,connectionId);
                    }
                    try {
                        Object result=method.invoke(target,arguments);
                        var after=afterSql; if(sql!=null && after!=null) after.run(sql,connectionId);
                        return result;
                    } catch(InvocationTargetException failure) {
                        if(failure.getCause() instanceof SQLException sqlFailure) sqlErrorCodes.add(sqlFailure.getErrorCode());
                        throw failure.getCause();
                    }
                });
    }

    void reset() {
        beforeSql = null; afterSql = null; failBeforeCommit.set(false); failAfterCommit.set(false);
        selects.clear(); sqlErrorCodes.clear(); executedStatements.set(0);
    }
}
