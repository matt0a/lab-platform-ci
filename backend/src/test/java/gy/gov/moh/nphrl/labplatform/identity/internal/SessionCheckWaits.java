package gy.gov.moh.nphrl.labplatform.identity.internal;

import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Waits until a session check waits for one of {@link SessionCheckConnections}' connections, all held by the test: the
 * pool's own count of waiting threads. So a test moves its clock only once the check has begun, and none guesses with a
 * pause. The bound is below the pool's connection time-out (two seconds), after which the check answers "unavailable".
 */
final class SessionCheckWaits {

    private static final Duration BOUND = Duration.ofMillis(1_500);

    private SessionCheckWaits() {}

    static void awaitOneWaiting(SessionCheckConnections connections) {
        HikariDataSource pool = (HikariDataSource) ReflectionTestUtils.getField(connections, "pool");
        long deadline = System.nanoTime() + BOUND.toNanos();
        while (pool.getHikariPoolMXBean().getThreadsAwaitingConnection() < 1) {
            if (System.nanoTime() - deadline >= 0) {
                throw new AssertionError("no session check was waiting for a connection within " + BOUND);
            }
            Thread.onSpinWait();
        }
    }
}
