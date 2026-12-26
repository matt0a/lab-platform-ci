package gy.gov.moh.nphrl.labplatform.imports.internal;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Test-only: the connection acquisition of one upload's phase 3, delayed or failed on demand (main-application plan 5c
 * (c) phase 3, step S5.10c: "connection acquisition delayed to within 2 s of {@code D}", and the pool's own wait
 * failing). A {@code @TestConfiguration}, so Spring Boot's test filter leaves it out of every component scan; a context
 * imports it. It wraps the application's {@link DataSource} bean in a JDK proxy, as {@code StatementObserver.Install}
 * does: {@code unwrap} and {@code isWrapperFor} pass through, so Flyway's derived data source still works.
 *
 * <ul>
 *   <li>Each arming acts only on the thread that armed it (code review round 1, finding 3).
 *   <li>{@link Arm#delayNext(Duration)}: the next {@code getConnection} waits that long, then hands out its connection
 *       wrapped, so the case can see whether any statement was prepared or created on it.
 *   <li>{@link Arm#failNext()}: the next {@code getConnection} throws what Hikari throws when its own wait ends without
 *       a connection ({@link SQLTransientConnectionException}, state {@code 08001}).
 * </ul>
 *
 * Disarmed, it passes every call through unchanged. It records no SQL text and no value.
 */
@TestConfiguration(proxyBeanMethods = false)
class DelayedConnections {

    /** The calls that create a statement on a connection. */
    static final Set<String> STATEMENT_MAKERS = Set.of("prepareStatement", "createStatement", "prepareCall");

    @Bean
    Arm delayedConnectionsArm() {
        return new Arm();
    }

    @Bean
    static BeanPostProcessor delayedConnectionsDataSources(ObjectProvider<Arm> arm) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                return bean instanceof DataSource dataSource ? wrap(dataSource, arm) : bean;
            }
        };
    }

    private static DataSource wrap(DataSource target, ObjectProvider<Arm> arm) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getName().equals("getConnection")) {
                Arm armed = arm.getObject();
                // Code review round 1, finding 3: only the arming thread (the request's, through its beforeParse
                // hook) takes the arming; every other caller passes through.
                if (Thread.currentThread() != armed.armedBy.get()) {
                    return invoke(target, method, args);
                }
                if (armed.fail.getAndSet(false)) {
                    throw new SQLTransientConnectionException(
                            "Connection is not available, request timed out (armed by the test)", "08001");
                }
                Duration delay = armed.delay.getAndSet(null);
                if (delay != null) {
                    Thread.sleep(delay.toMillis());
                    Connection connection = (Connection) invoke(target, method, args);
                    armed.delayedHandedOut.set(true);
                    return counting(connection, armed.statementsOnDelayed);
                }
            }
            return invoke(target, method, args);
        };
        return (DataSource) Proxy.newProxyInstance(
                DelayedConnections.class.getClassLoader(), new Class<?>[] {DataSource.class}, handler);
    }

    private static Connection counting(Connection target, AtomicInteger statements) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (STATEMENT_MAKERS.contains(method.getName())) {
                statements.incrementAndGet();
            }
            return invoke(target, method, args);
        };
        return (Connection) Proxy.newProxyInstance(
                DelayedConnections.class.getClassLoader(), new Class<?>[] {Connection.class}, handler);
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException thrown) {
            throw thrown.getCause();
        }
    }

    /** What the next acquisition does, and what happened on the delayed connection. */
    static final class Arm {

        private final AtomicReference<Duration> delay = new AtomicReference<>();
        private final AtomicBoolean fail = new AtomicBoolean();
        private final AtomicBoolean delayedHandedOut = new AtomicBoolean();
        private final AtomicInteger statementsOnDelayed = new AtomicInteger();
        private final AtomicReference<Thread> armedBy = new AtomicReference<>();

        /** The next {@code getConnection} waits {@code duration} first. */
        void delayNext(Duration duration) {
            armedBy.set(Thread.currentThread());
            statementsOnDelayed.set(0);
            delayedHandedOut.set(false);
            delay.set(duration);
        }

        /** The next {@code getConnection} fails as the pool's own wait does. */
        void failNext() {
            armedBy.set(Thread.currentThread());
            fail.set(true);
        }

        void disarm() {
            armedBy.set(null);
            delay.set(null);
            fail.set(false);
        }

        /** Whether the delayed connection was handed out. */
        boolean delayedHandedOut() {
            return delayedHandedOut.get();
        }

        /** The statements prepared or created on the delayed connection. */
        int statementsOnDelayed() {
            return statementsOnDelayed.get();
        }
    }
}
