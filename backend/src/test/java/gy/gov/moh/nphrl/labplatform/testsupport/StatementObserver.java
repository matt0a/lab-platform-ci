package gy.gov.moh.nphrl.labplatform.testsupport;

import java.io.Closeable;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.postgresql.PGConnection;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Records the statements the application's code issues through a {@link DataSource}, without their values
 * (main-application plan, step M4.2c; the contract of section 5d, part (d), part 5, as changed by Erratum 1, E5).
 * Stage 7's M7.7a and step M4.2b build on it.
 *
 * <p><strong>How it records.</strong> A JDK proxy over the {@code DataSource}, each {@link Connection} it hands out,
 * and each {@link Statement}, {@link PreparedStatement} and {@link CallableStatement}. It records the SQL text given
 * to every {@code prepareStatement} and {@code prepareCall} overload (matched by method name, so {@code JdbcClient}'s
 * {@code prepareStatement(String, int)} and {@code prepareStatement(String, String[])} are recorded too), to
 * {@code execute}, {@code executeQuery}, {@code executeUpdate}, {@code executeLargeUpdate} and {@code addBatch(String)};
 * each execution of a prepared statement (with its SQL text); each {@code executeBatch}; and each {@code commit},
 * {@code rollback} and {@code setAutoCommit}. It never records an argument of a {@code set…} call or of
 * {@code addBatch()} on a prepared statement. {@code unwrap} and {@code isWrapperFor} pass through to the wrapped object
 * on the data source, the connections and the statements; {@code Statement.getConnection()} answers the observed
 * connection, so code that takes the connection from a statement stays observed.
 *
 * <p><strong>Each entry</strong>: {@code sequence}, from one counter shared by every connection of this observer, taken
 * when the call is made; {@code backendPid}, the PostgreSQL backend process of the physical connection, read once per
 * checkout through {@code unwrap(PGConnection.class).getBackendPID()} (cached by the driver, so no statement is added);
 * {@code sql}, the text, or null for a commit, rollback, change of auto-commit or the execution of a plain batch;
 * {@code kind}; {@code transaction}, a counter per backend process raised after each commit, rollback or change of
 * auto-commit, so entries of one transaction share it.
 *
 * <p><strong>What it guarantees.</strong> Every statement the application's code issues through the wrapped data
 * source's connections, on the observed connection and its statements themselves (not on the physical connection
 * behind them, below), is recorded, prepared, plain and batched, with its place in the JVM's order of calls; no bound
 * value is recorded; entries of one physical connection can be placed relative to that connection's role switches and
 * transaction ends.
 *
 * <p><strong>What it does not prove.</strong> Statements the driver or the pool issue on their own (PgJDBC's type
 * queries, {@code DatabaseMetaData} queries, Hikari's own rollback and reset when it takes back a connection with
 * uncommitted work); the order in which the database executed statements of two connections whose transactions
 * interleave (the sequence is the order of JDBC calls in the JVM); anything issued on a connection that did not come
 * from the wrapped data source (Flyway's own, a second pool, {@code TwoAccountDatabase}'s {@code ownerJdbc()});
 * anything run on the physical connection behind an observed one, which {@code unwrap} hands out as it must
 * (PgJDBC's {@code CopyManager}, so a {@code COPY}), or reached past the proxy ({@code DatabaseMetaData.getConnection()},
 * {@code ResultSet.getStatement()}); a change made through an updatable result set ({@code ResultSet.deleteRow()},
 * {@code updateRow()}, {@code insertRow()}), which issues no statement through the observed objects;
 * statements run inside the database (a function's own statements, triggers, referential actions); and values written
 * as literals into SQL text, which it records as text (hence {@link #assertNoText}). A test that needs one of these
 * proves it another way.
 *
 * <p>Not a Spring component ({@code TestSourceStereotypesTest}): a test installs it with {@link Install}, or wraps a
 * data source itself with {@link #wrap}, or takes {@code TwoAccountDatabase.observedRuntimeDataSource(observer)}.
 */
public final class StatementObserver {

    /** What an entry records. */
    public enum Kind {
        PREPARE,
        EXECUTE,
        BATCH_ADD,
        BATCH_EXECUTE,
        COMMIT,
        ROLLBACK,
        AUTO_COMMIT
    }

    /** One recorded call. {@code sql} is null for {@code COMMIT}, {@code ROLLBACK}, {@code AUTO_COMMIT}. */
    public record Entry(long sequence, int backendPid, String sql, Kind kind, long transaction) {}

    private final AtomicLong sequence = new AtomicLong();
    private final List<Entry> entries = new ArrayList<>();
    private final Map<Integer, AtomicLong> transactions = new ConcurrentHashMap<>();

    /** Every entry so far, in the order of {@code sequence}. */
    public List<Entry> entries() {
        synchronized (entries) {
            return List.copyOf(entries);
        }
    }

    /** The entries of one backend process, in order. */
    public List<Entry> forBackend(int backendPid) {
        return entries().stream()
                .filter(entry -> entry.backendPid() == backendPid)
                .toList();
    }

    /** Forgets every entry (the counters go on). */
    public void clear() {
        synchronized (entries) {
            entries.clear();
        }
    }

    /**
     * Fails if any entry's text matches any of the patterns (searched with {@code find}). The message names the entry's
     * sequence and kind only, never its text, which is what it guards against.
     */
    public void assertNoText(Pattern... patterns) {
        for (Entry entry : entries()) {
            if (entry.sql() == null) {
                continue;
            }
            for (Pattern pattern : patterns) {
                if (pattern.matcher(entry.sql()).find()) {
                    throw new AssertionError("Statement " + entry.sequence() + " (" + entry.kind()
                            + ") holds text matching a forbidden pattern; the text is not shown here.");
                }
            }
        }
    }

    /** The data source, observed. A data source this observer already wraps is returned as it is. */
    public DataSource wrap(DataSource target) {
        if (Proxy.isProxyClass(target.getClass()) && Proxy.getInvocationHandler(target) instanceof ObservedDataSource) {
            return target;
        }
        Class<?>[] interfaces = target instanceof Closeable
                ? new Class<?>[] {DataSource.class, Closeable.class}
                : new Class<?>[] {DataSource.class};
        return (DataSource) Proxy.newProxyInstance(
                StatementObserver.class.getClassLoader(), interfaces, new ObservedDataSource(target));
    }

    private void record(int backendPid, String sql, Kind kind) {
        synchronized (entries) {
            long transaction = transactions
                    .computeIfAbsent(backendPid, pid -> new AtomicLong())
                    .get();
            entries.add(new Entry(sequence.incrementAndGet(), backendPid, sql, kind, transaction));
        }
    }

    /** Records a transaction end or a change of auto-commit, then starts the backend's next transaction. */
    private void recordEnd(int backendPid, Kind kind) {
        synchronized (entries) {
            record(backendPid, null, kind);
            transactions.get(backendPid).incrementAndGet();
        }
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getTargetException();
        }
    }

    /** {@code unwrap} and {@code isWrapperFor} go to the wrapped object, on every level. */
    private static Object passThroughWrapper(Object target, Method method, Object[] args) throws Throwable {
        return invoke(target, method, args);
    }

    private static boolean isWrapperMethod(Method method) {
        return method.getName().equals("unwrap") || method.getName().equals("isWrapperFor");
    }

    private final class ObservedDataSource implements InvocationHandler {

        private final DataSource target;

        ObservedDataSource(DataSource target) {
            this.target = target;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (isWrapperMethod(method)) {
                return passThroughWrapper(target, method, args);
            }
            if (method.getName().equals("close") && target instanceof Closeable closeable) {
                closeable.close();
                return null;
            }
            Object result = StatementObserver.invoke(target, method, args);
            if (method.getName().equals("getConnection") && result instanceof Connection connection) {
                int backendPid = connection.unwrap(PGConnection.class).getBackendPID();
                return Proxy.newProxyInstance(
                        StatementObserver.class.getClassLoader(),
                        new Class<?>[] {Connection.class},
                        new ObservedConnection(connection, backendPid));
            }
            return result;
        }
    }

    private final class ObservedConnection implements InvocationHandler {

        private final Connection target;
        private final int backendPid;

        ObservedConnection(Connection target, int backendPid) {
            this.target = target;
            this.backendPid = backendPid;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if (isWrapperMethod(method)) {
                return passThroughWrapper(target, method, args);
            }
            switch (name) {
                case "prepareStatement", "prepareCall" -> {
                    String sql = (String) args[0];
                    record(backendPid, sql, Kind.PREPARE);
                    Object statement = StatementObserver.invoke(target, method, args);
                    Class<?> type = name.equals("prepareCall") ? CallableStatement.class : PreparedStatement.class;
                    return observedStatement(statement, type, (Connection) proxy, sql);
                }
                case "createStatement" -> {
                    Object statement = StatementObserver.invoke(target, method, args);
                    return observedStatement(statement, Statement.class, (Connection) proxy, null);
                }
                case "commit" -> {
                    Object result = StatementObserver.invoke(target, method, args);
                    recordEnd(backendPid, Kind.COMMIT);
                    return result;
                }
                case "rollback" -> {
                    Object result = StatementObserver.invoke(target, method, args);
                    if (args == null || args.length == 0) {
                        recordEnd(backendPid, Kind.ROLLBACK);
                    }
                    return result;
                }
                case "setAutoCommit" -> {
                    Object result = StatementObserver.invoke(target, method, args);
                    recordEnd(backendPid, Kind.AUTO_COMMIT);
                    return result;
                }
                default -> {
                    return StatementObserver.invoke(target, method, args);
                }
            }
        }

        private Object observedStatement(Object statement, Class<?> type, Connection observedConnection, String sql) {
            return Proxy.newProxyInstance(
                    StatementObserver.class.getClassLoader(),
                    new Class<?>[] {type},
                    new ObservedStatement(statement, observedConnection, backendPid, sql));
        }
    }

    private final class ObservedStatement implements InvocationHandler {

        private final Object target;
        private final Connection observedConnection;
        private final int backendPid;
        /** The prepared text; null for a plain statement. */
        private final String preparedSql;

        ObservedStatement(Object target, Connection observedConnection, int backendPid, String preparedSql) {
            this.target = target;
            this.observedConnection = observedConnection;
            this.backendPid = backendPid;
            this.preparedSql = preparedSql;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if (isWrapperMethod(method)) {
                return passThroughWrapper(target, method, args);
            }
            switch (name) {
                case "getConnection" -> {
                    return observedConnection;
                }
                case "execute", "executeQuery", "executeUpdate", "executeLargeUpdate" -> {
                    String sql = args != null && args.length > 0 && args[0] instanceof String text ? text : preparedSql;
                    record(backendPid, sql, Kind.EXECUTE);
                    return StatementObserver.invoke(target, method, args);
                }
                case "addBatch" -> {
                    // addBatch(String) on a plain statement: its text. addBatch() on a prepared statement: the
                    // prepared text, never the values bound before it.
                    String sql =
                            args != null && args.length == 1 && args[0] instanceof String text ? text : preparedSql;
                    record(backendPid, sql, Kind.BATCH_ADD);
                    return StatementObserver.invoke(target, method, args);
                }
                case "executeBatch", "executeLargeBatch" -> {
                    record(backendPid, preparedSql, Kind.BATCH_EXECUTE);
                    return StatementObserver.invoke(target, method, args);
                }
                default -> {
                    return StatementObserver.invoke(target, method, args);
                }
            }
        }
    }

    /**
     * Installs an observer in a Spring context: one {@link StatementObserver} bean, and a {@link BeanPostProcessor} that
     * wraps every {@link DataSource} bean after its initialisation (after Spring Boot's own post-processors, which work
     * before it). A {@code @TestConfiguration}, so Spring Boot's test filter leaves it out of every component scan.
     */
    @TestConfiguration(proxyBeanMethods = false)
    public static class Install {

        @Bean
        StatementObserver statementObserver() {
            return new StatementObserver();
        }

        @Bean
        static BeanPostProcessor statementObserverDataSources(ObjectProvider<StatementObserver> observer) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    return bean instanceof DataSource dataSource
                            ? observer.getObject().wrap(dataSource)
                            : bean;
                }
            };
        }
    }
}
