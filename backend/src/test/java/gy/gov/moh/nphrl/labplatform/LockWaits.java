package gy.gov.moh.nphrl.labplatform;

import static org.awaitility.Awaitility.await;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Waits for sessions queued on a lock, keyed to the test's own lock: either to the holder's backend process
 * ({@code pg_blocking_pids}) or to the advisory lock's key. Never to a global count of ungranted locks.
 *
 * <p>Why: a test context is shared, and other sessions take row and advisory locks at any time. The asynchronous alert
 * and rollup listeners of earlier tests take row locks and the rollup key locks, and the operation store
 * ({@code OperationStore.lockIssuing}), the seed ({@code SeedJdbc}) and the per-test QC lock take advisory locks. A
 * global count can then be met by a stray waiter, so a wait passes early and the test stops testing what it claims
 * (an exact count can also never be met); CI run 44943527930 committed a stale-version interferer too early this way.
 * The remaining global advisory counts ({@code RollupLockTimeoutIT}, {@code RollupSeedInterleavingIT}) start an
 * application of their own on a database of their own, with no other test sharing it.
 */
public final class LockWaits {

    private LockWaits() {}

    /** The connection's PostgreSQL backend process id; call it while no other thread uses the connection. */
    public static int backendPid(Connection connection) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement("SELECT pg_backend_pid()");
                ResultSet rows = query.executeQuery()) {
            rows.next();
            return rows.getInt(1);
        }
    }

    /** Waits until at least one session is queued behind {@code holder} (see {@link #blockedBy}). */
    public static void awaitBlockedBy(JdbcClient jdbc, Connection holder, Duration wait) throws SQLException {
        awaitBlockedBy(jdbc, holder, "%", 1, wait);
    }

    /**
     * Waits until at least {@code sessions} sessions whose current statement matches {@code queryPattern} (SQL
     * {@code ILIKE}) are queued behind {@code holder} (see {@link #blockedBy}).
     */
    public static void awaitBlockedBy(
            JdbcClient jdbc, Connection holder, String queryPattern, long sessions, Duration wait) throws SQLException {
        int holderPid = backendPid(holder);
        await().atMost(wait).until(() -> blockedBy(jdbc, holderPid, queryPattern) >= sessions);
    }

    /**
     * Sessions whose current statement matches {@code queryPattern} and that are queued behind {@code holderPid}:
     * blocked by it, or by a session that is (recursively). A second waiter for the same row is reported as blocked by
     * the first waiter, which holds the row's tuple lock, not by the holder; it is still in the holder's queue.
     */
    public static long blockedBy(JdbcClient jdbc, int holderPid, String queryPattern) {
        return jdbc.sql("""
                        WITH RECURSIVE queued(pid) AS (
                            SELECT pid FROM pg_stat_activity WHERE :holder = ANY(pg_blocking_pids(pid))
                            UNION
                            SELECT a.pid FROM pg_stat_activity a JOIN queued q ON q.pid = ANY(pg_blocking_pids(a.pid))
                        )
                        SELECT count(*) FROM pg_stat_activity a JOIN queued q ON q.pid = a.pid
                         WHERE a.query ILIKE :pattern
                        """)
                .param("holder", holderPid)
                .param("pattern", queryPattern)
                .query(Long.class)
                .single();
    }

    /** Waits until the session {@code pid} waits on a lock. */
    public static void awaitBlocked(JdbcClient jdbc, int pid, Duration wait) {
        await().atMost(wait)
                .until(() -> jdbc.sql("SELECT cardinality(pg_blocking_pids(:pid)) > 0")
                        .param("pid", pid)
                        .query(Boolean.class)
                        .single());
    }

    /**
     * Sessions waiting on the transaction- or session-level advisory lock with the key
     * {@code hashtextextended(keyText, 0)}, the form of the QC, rollup and operation locks.
     */
    public static long advisoryWaiters(JdbcClient jdbc, String keyText) {
        return jdbc.sql("""
                        SELECT count(*) FROM pg_locks
                         WHERE locktype = 'advisory' AND NOT granted AND objsubid = 1
                           AND ((classid::bigint << 32) | objid::bigint) = hashtextextended(:key, 0)
                        """).param("key", keyText).query(Long.class).single();
    }

    /** Waits until at least {@code waiters} sessions wait on the advisory lock of {@code keyText}. */
    public static void awaitAdvisoryWaiters(JdbcClient jdbc, String keyText, long waiters, Duration wait) {
        await().atMost(wait).until(() -> advisoryWaiters(jdbc, keyText) >= waiters);
    }
}
