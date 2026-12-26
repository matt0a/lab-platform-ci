package gy.gov.moh.nphrl.labplatform.imports.internal;

import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The imports module's statements on the transaction itself, not on a table (main-application plan 5c (j), S5.10):
 * the department's staging lock, a transaction-scoped advisory lock on {@link ImportLocks#stagingKey}. Allow-listed for
 * native SQL in {@code DataAccessArchitectureTest}: it reads and writes no table and no department data; the lock key
 * holds a department id only.
 *
 * <p>Later steps add the transaction's own bounds here (S5.10k: {@code transaction_timeout}), the job's idle timeout
 * and the server's version (S5.13c) and the apply lock (S5.13a).
 *
 * <p>Every method requires an active transaction: a transaction-scoped lock outside one would end with the statement
 * and serialise nothing.
 */
@Component
class ImportTransactionSql {

    static final String NO_TRANSACTION = "An import's transaction statement runs only in a transaction.";

    /** The department's staging lock until the transaction ends ((o): first in the lock order of an upload). */
    private static final String STAGING_LOCK = "SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))";

    private final JdbcClient jdbc;

    ImportTransactionSql(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Takes the department's staging lock, waiting for another upload's write of the same department to end. Until
     * S5.10k bounds the transaction, the wait is bounded only by the session's own {@code lock_timeout} (plan 5c, E104
     * New (2): from S5-U4a's merge to S5-U4f's, a blocked statement is not ended by the request's deadline).
     *
     * @throws IllegalStateException without an active transaction
     */
    void takeStagingLock(UUID departmentId) {
        String key = ImportLocks.stagingKey(Objects.requireNonNull(departmentId, "departmentId"));
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(NO_TRANSACTION);
        }
        jdbc.sql(STAGING_LOCK).param("key", key).query((row, number) -> 1).single();
    }
}
