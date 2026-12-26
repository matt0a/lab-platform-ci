package gy.gov.moh.nphrl.labplatform;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.util.DriverDataSource;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerBoundary;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLWarning;
import java.sql.Statement;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;

/**
 * The harness of plan M2.6d (Amendment 13 with its correction 6, step M2.6d1; review unit M2-U2b): a {@link DataSource}
 * given to the application's HikariCP pool in place of the driver's, so that it sits BELOW HikariCP and Hibernate. Every
 * {@link Connection}, {@link Statement} (and its subtypes) and {@link ResultSet} it hands out is a proxy of the driver's
 * object that, on command, throws from a named method ({@link Seam}) an {@link SQLException} with a real SQLSTATE whose
 * message holds the three synthetic values, or hands out an {@link SQLWarning} with them from {@code getWarnings()}, and
 * that counts each injection and each call of a seam.
 *
 * <p><b>The values</b> are the registry's ({@link SyntheticMarkers#REPORTER_VALUES}: a patient-code-shaped value, an
 * accession-shaped value and the free-text marker {@link SyntheticMarkers#REPORTER_NOTE}). Every injected message is
 * {@code "injected <seam> failure "} followed by that sentence ({@link Control#message}); a test asserts absences and
 * presences through {@code MarkerAssertions} with the same constant, never with a text of its own. This class turns the
 * sentence into the message's text, so it is marked {@link MarkerBoundary}.
 *
 * <p><b>Only on the commanding thread.</b> {@link Control#reset()} binds the control to the thread that calls it;
 * injections and counts apply only to calls made on that thread, so the pool's own threads (the connection adder, the
 * housekeeper) and the application's background work (event recovery, roll-ups, the QC backfill) are never hit.
 *
 * <p><b>Faithful otherwise.</b> Every other call goes to the driver's object; {@code toString()} too (a statement's text
 * is what a library would print), {@code unwrap} and {@code isWrapperFor} answer for the proxy and then the driver.
 *
 * <p><b>How it is installed.</b> {@link Wiring} (import it into a test context, or add it to a child's application)
 * holds the {@link Control} bean and a bean post-processor that, once Spring Boot has bound the pool's properties, gives
 * the {@link HikariDataSource} this data source over HikariCP's own {@link DriverDataSource} with the pool's URL, driver,
 * credentials and data-source properties ({@code logServerErrorDetail=false} included), so the connections are the ones
 * the pool would have made. HikariCP 7.0.2 uses a configured data source before its JDBC URL
 * ({@code PoolBase.initializeDataSource}) and accepts both ({@code HikariConfig.validate}). The post-processor runs before
 * the pool starts (HikariCP starts it lazily, on the first connection). {@link Wiring} is a plain class, not a
 * configuration, so no component scan ever finds it.
 */
@MarkerBoundary
public final class FailingDataSource implements DataSource {

    /** What kind of JDBC object a proxy stands for. */
    enum Kind {
        CONNECTION,
        STATEMENT,
        RESULT_SET
    }

    /** A method of a JDBC object where an injection can be placed. */
    public enum Seam {
        CONNECTION_COMMIT(Kind.CONNECTION, "commit"),
        /** {@code rollback()} only, not {@code rollback(Savepoint)}. */
        CONNECTION_ROLLBACK(Kind.CONNECTION, "rollback"),
        /** The physical close: reached only when the pool closes a connection, never by closing a borrowed one. */
        CONNECTION_CLOSE(Kind.CONNECTION, "close"),
        CONNECTION_GET_WARNINGS(Kind.CONNECTION, "getWarnings"),
        /** HikariCP 7.0.2 calls it on every return of a borrowed connection ({@code ProxyConnection.close()}). */
        CONNECTION_CLEAR_WARNINGS(Kind.CONNECTION, "clearWarnings"),
        /** {@code setReadOnly(false)} only: Spring's reset after a read-only transaction; {@code true} passes. */
        CONNECTION_SET_READ_ONLY_FALSE(Kind.CONNECTION, "setReadOnly"),
        /** {@code setAutoCommit(false)} only: Hibernate's begin of a transaction; {@code true} passes. */
        CONNECTION_SET_AUTO_COMMIT_FALSE(Kind.CONNECTION, "setAutoCommit"),
        /** Any {@code execute…} method of a statement. */
        STATEMENT_EXECUTE(Kind.STATEMENT, "execute"),
        STATEMENT_CLOSE(Kind.STATEMENT, "close"),
        STATEMENT_GET_WARNINGS(Kind.STATEMENT, "getWarnings"),
        RESULT_SET_CLOSE(Kind.RESULT_SET, "close");

        private final Kind kind;
        private final String method;

        Seam(Kind kind, String method) {
            this.kind = kind;
            this.method = method;
        }

        boolean matches(Kind calledOn, Method called, Object[] args) {
            if (calledOn != kind) {
                return false;
            }
            String name = called.getName();
            return switch (this) {
                case STATEMENT_EXECUTE -> name.startsWith(method);
                case CONNECTION_ROLLBACK -> name.equals(method) && called.getParameterCount() == 0;
                case CONNECTION_SET_READ_ONLY_FALSE, CONNECTION_SET_AUTO_COMMIT_FALSE ->
                    name.equals(method) && args != null && args.length == 1 && Boolean.FALSE.equals(args[0]);
                default -> name.equals(method) && called.getParameterCount() == 0;
            };
        }
    }

    /** The commands and the counts of the tests; one per context, shared by every connection of the pool. */
    public static final class Control {

        private final Map<Seam, Armed> armed = new EnumMap<>(Seam.class);
        private final Map<Seam, AtomicInteger> injections = new EnumMap<>(Seam.class);
        private final Map<Seam, AtomicInteger> calls = new EnumMap<>(Seam.class);
        private volatile Thread commanding;

        public Control() {
            for (Seam seam : Seam.values()) {
                injections.put(seam, new AtomicInteger());
                calls.put(seam, new AtomicInteger());
            }
        }

        /** Clears every command and count, and binds the control to the calling thread. */
        public synchronized void reset() {
            armed.clear();
            injections.values().forEach(count -> count.set(0));
            calls.values().forEach(count -> count.set(0));
            commanding = Thread.currentThread();
        }

        /** Unbinds the control: nothing is injected or counted until the next {@link #reset()}. */
        public synchronized void release() {
            armed.clear();
            commanding = null;
        }

        /**
         * The next {@code times} calls of {@code seam} on the commanding thread throw an {@link SQLException} with
         * {@code sqlState} and the values in its message.
         */
        public synchronized void fail(Seam seam, String sqlState, int times) {
            requireCommanding();
            armed.put(seam, new Armed(sqlState, new AtomicInteger(times), false));
        }

        /** The next call of a {@code getWarnings} seam on the commanding thread hands out a warning with the values. */
        public synchronized void warn(Seam seam, String sqlState) {
            requireCommanding();
            if (seam != Seam.CONNECTION_GET_WARNINGS && seam != Seam.STATEMENT_GET_WARNINGS) {
                throw new IllegalArgumentException("a warning is handed out by getWarnings only");
            }
            armed.put(seam, new Armed(sqlState, new AtomicInteger(1), true));
        }

        /** How many times {@code seam} threw, or handed out a warning, since the last reset. */
        public int injections(Seam seam) {
            return injections.get(seam).get();
        }

        /** How many times {@code seam} was called on the commanding thread since the last reset. */
        public int calls(Seam seam) {
            return calls.get(seam).get();
        }

        /**
         * The message every injected exception and warning carries: {@code "injected <seam> failure "} followed by
         * {@link SyntheticMarkers#REPORTER_VALUES}, checked against its group contract at this moment.
         */
        static String message(Seam seam) {
            return SyntheticMarkers.compose(
                            "injected ",
                            seam.name().toLowerCase(Locale.ROOT),
                            " failure ",
                            SyntheticMarkers.REPORTER_VALUES)
                    .boundaryText();
        }

        private void requireCommanding() {
            if (commanding != Thread.currentThread()) {
                throw new IllegalStateException("call reset() on this thread first");
            }
        }

        /**
         * Called before every method of a proxy: counts the call, and throws or returns a warning if armed. Returns
         * null when the call is to go to the driver.
         */
        SQLWarning before(Kind kind, Method method, Object[] args) throws SQLException {
            if (commanding != Thread.currentThread()) {
                return null;
            }
            for (Seam seam : Seam.values()) {
                if (!seam.matches(kind, method, args)) {
                    continue;
                }
                calls.get(seam).incrementAndGet();
                Armed command;
                synchronized (this) {
                    command = armed.get(seam);
                    if (command == null || command.remaining().getAndDecrement() <= 0) {
                        continue;
                    }
                }
                injections.get(seam).incrementAndGet();
                if (command.warning()) {
                    return new SQLWarning(message(seam), command.sqlState());
                }
                throw new SQLException(message(seam), command.sqlState());
            }
            return null;
        }
    }

    private record Armed(String sqlState, AtomicInteger remaining, boolean warning) {}

    private final DataSource target;
    private final Control control;

    public FailingDataSource(DataSource target, Control control) {
        this.target = Objects.requireNonNull(target, "target");
        this.control = Objects.requireNonNull(control, "control");
    }

    @Override
    public Connection getConnection() throws SQLException {
        return proxy(target.getConnection(), Kind.CONNECTION, Connection.class, null);
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return proxy(target.getConnection(username, password), Kind.CONNECTION, Connection.class, null);
    }

    @Override
    public PrintWriter getLogWriter() throws SQLException {
        return target.getLogWriter();
    }

    @Override
    public void setLogWriter(PrintWriter out) throws SQLException {
        target.setLogWriter(out);
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
        target.setLoginTimeout(seconds);
    }

    @Override
    public int getLoginTimeout() throws SQLException {
        return target.getLoginTimeout();
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return target.getParentLogger();
    }

    @Override
    public <T> T unwrap(Class<T> type) throws SQLException {
        if (type.isInstance(this)) {
            return type.cast(this);
        }
        return target.unwrap(type);
    }

    @Override
    public boolean isWrapperFor(Class<?> type) throws SQLException {
        return type.isInstance(this) || target.isWrapperFor(type);
    }

    @SuppressWarnings("unchecked")
    private <T> T proxy(T driverObject, Kind kind, Class<T> type, Object parent) {
        return (T) Proxy.newProxyInstance(
                FailingDataSource.class.getClassLoader(),
                new Class<?>[] {type},
                new Handler(driverObject, kind, parent));
    }

    /** One proxy's behaviour: count, inject, otherwise the driver; results of JDBC types are proxied in turn. */
    private final class Handler implements InvocationHandler {

        private final Object target;
        private final Kind kind;
        private final Object parent;

        Handler(Object target, Kind kind, Object parent) {
            this.target = target;
            this.kind = kind;
            this.parent = parent;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if (method.getDeclaringClass() == Object.class) {
                return switch (name) {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> String.valueOf(target); // toString: what the driver's object prints
                };
            }
            if (name.equals("unwrap") && args != null && args.length == 1 && args[0] instanceof Class<?> type) {
                return type.isInstance(proxy) ? proxy : ((java.sql.Wrapper) target).unwrap(type);
            }
            if (name.equals("isWrapperFor") && args != null && args.length == 1 && args[0] instanceof Class<?> type) {
                return type.isInstance(proxy) || ((java.sql.Wrapper) target).isWrapperFor(type);
            }
            if (kind == Kind.STATEMENT && name.equals("getConnection") && parent != null) {
                return parent;
            }
            if (kind == Kind.RESULT_SET && name.equals("getStatement") && parent != null) {
                return parent;
            }
            SQLWarning warning = control.before(kind, method, args);
            if (warning != null) {
                return warning;
            }
            Object result;
            try {
                result = method.invoke(target, args);
            } catch (InvocationTargetException failure) {
                throw failure.getCause();
            }
            return wrapped(proxy, method, result);
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private Object wrapped(Object proxy, Method method, Object result) {
            if (result instanceof Statement && Statement.class.isAssignableFrom(method.getReturnType())) {
                return proxy(result, Kind.STATEMENT, (Class) method.getReturnType(), proxy);
            }
            if (result instanceof ResultSet && method.getReturnType() == ResultSet.class) {
                return proxy((ResultSet) result, Kind.RESULT_SET, ResultSet.class, proxy);
            }
            return result;
        }
    }

    /**
     * Installs the harness in a test context: import this class. Holds the {@link Control} bean and the post-processor
     * that gives the application's pool a {@link FailingDataSource}. A plain class on purpose (see the class comment).
     */
    public static class Wiring {

        @Bean
        Control failingDataSourceControl() {
            return new Control();
        }

        @Bean
        static BeanPostProcessor failingDataSourceInstaller(ObjectProvider<Control> control) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    if (bean instanceof HikariDataSource pool && pool.getDataSource() == null) {
                        DataSource driver = new DriverDataSource(
                                pool.getJdbcUrl(),
                                pool.getDriverClassName(),
                                pool.getDataSourceProperties(),
                                pool.getUsername(),
                                pool.getPassword());
                        pool.setDataSource(new FailingDataSource(driver, control.getObject()));
                    }
                    return bean;
                }
            };
        }
    }
}
