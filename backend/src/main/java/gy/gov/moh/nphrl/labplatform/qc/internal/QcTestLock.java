package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.shared.BoundedLockWaits;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The per-test QC lock (plan S2.3a): a transaction-scoped PostgreSQL advisory lock on
 * {@code hashtextextended('qc:' || department_id || ':' || test_definition_id, 0)}. Every QC write transaction
 * (runs and readings, re-evaluation, backfill units, checkpoint invalidation, corrective actions) takes it before it
 * reads the history, so the readings of one test are always evaluated one transaction at a time. The synthetic seed
 * takes the same lock with the byte-identical expression ({@code SeedJdbc.lockQcTest}).
 *
 * <p><b>Bounded wait</b> (S2.3b review): the wait for the lock is limited to {@code labplatform.qc.lock-timeout}
 * through a transaction-local {@code lock_timeout} (the shared {@link BoundedLockWaits#boundOnly}, S2.13), and the
 * transaction's previous value is put back once the lock is held, so later statements are unaffected. On a timeout the
 * transaction is aborted (PostgreSQL discards the setting with it) and {@link QcLockTimeoutException} is thrown, which
 * rolls the caller back.
 *
 * <p>Native SQL (allow-listed in {@code DataAccessArchitectureTest}): it reads no table and no department data. The
 * caller has already checked the department and permission; the key is derived from those two ids only.
 *
 * <p>Lock order: when a QC write also uses operation keys and idempotency (S2.6a), this lock comes after them
 * ("operation row, idempotency claim, then the QC lock"), and nothing takes them after it. Such a write runs in
 * {@link QcEntryTransactions}, which bounds every one of its waits, not only this one.
 */
@Component
class QcTestLock {

    private static final String LOCK = """
            SELECT pg_advisory_xact_lock(
                hashtextextended('qc:' || CAST(:department AS text) || ':' || CAST(:test AS text), 0))
            """;

    private final JdbcClient jdbc;
    private final BoundedLockWaits lockWaits;
    private final Duration lockTimeout;

    QcTestLock(JdbcClient jdbc, BoundedLockWaits lockWaits, QcProperties properties) {
        this.jdbc = jdbc;
        this.lockWaits = lockWaits;
        this.lockTimeout = properties.lockTimeout();
    }

    /**
     * Waits (at most {@code labplatform.qc.lock-timeout}) for the lock of one department and test and holds it until
     * the current transaction ends.
     *
     * @throws IllegalStateException without an active transaction (the lock would be released at once)
     * @throws QcLockTimeoutException if the lock is not granted in time; the transaction is aborted
     */
    void lock(UUID departmentId, UUID testDefinitionId) {
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(testDefinitionId, "testDefinitionId");
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("The per-test QC lock is transaction-scoped: start a transaction first.");
        }
        try {
            lockWaits.boundOnly(
                    lockTimeout,
                    () -> jdbc.sql(LOCK)
                            .param("department", departmentId)
                            .param("test", testDefinitionId)
                            .query(rs -> {}));
        } catch (DataAccessException failure) {
            if (BoundedLockWaits.isLockTimeout(failure)) {
                throw new QcLockTimeoutException();
            }
            throw failure;
        }
    }
}
