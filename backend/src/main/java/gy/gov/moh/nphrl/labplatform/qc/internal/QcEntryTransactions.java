package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.shared.BoundedLockWaits;
import java.time.Duration;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;

/**
 * The transaction boundary of every QC create through the API (plan S2.6a: runs and readings; S2.6b: corrective
 * actions). Each attempt runs in its own transaction with every lock wait bounded, and a stale version rolls the whole
 * attempt back and runs it once more (S2.3a: the single retry belongs at the owner of the transaction); a second stale
 * version is 409.
 */
@Component
class QcEntryTransactions {

    private static final Logger log = LoggerFactory.getLogger(QcEntryTransactions.class);

    private final BoundedLockWaits lockWaits;
    private final Duration lockTimeout;

    QcEntryTransactions(BoundedLockWaits lockWaits, QcProperties properties) {
        this.lockWaits = lockWaits;
        this.lockTimeout = properties.lockTimeout();
    }

    /**
     * Runs one attempt in its own transaction and, on a stale version, rolls it back and runs it once more; a second
     * stale version is 409.
     */
    <T> T inOwnTransactionRetryingOnce(Supplier<T> attempt) {
        try {
            return inOwnTransaction(attempt);
        } catch (QcStaleVersionException | OptimisticLockingFailureException stale) {
            log.info("QC entry met a stale version; retrying its transaction once");
        }
        try {
            return inOwnTransaction(attempt);
        } catch (QcStaleVersionException | OptimisticLockingFailureException staleAgain) {
            log.warn("QC entry met a stale version again; answered 409");
            throw new QcStaleVersionException();
        }
    }

    /**
     * One attempt in its own transaction with every lock wait bounded (Codex review of S2.6a), through the shared
     * {@link BoundedLockWaits} (S2.13) with the QC limit {@code labplatform.qc.lock-timeout}: the transaction-local
     * {@code lock_timeout} is set first, before the operation row is locked, and stays for the whole transaction
     * (the per-test lock and the writes after it included). A wait that hits the limit aborts the transaction, which
     * rolls back completely, and is answered 503 "QC data is busy" with fixed texts ({@link QcLockTimeoutException}).
     */
    private <T> T inOwnTransaction(Supplier<T> attempt) {
        return lockWaits.inTransaction(lockTimeout, attempt, () -> {
            // Type only: the database message is not logged.
            log.warn("QC entry waited too long for a database lock; answered 503");
            return new QcLockTimeoutException();
        });
    }
}
