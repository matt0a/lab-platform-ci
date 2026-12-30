package gy.gov.moh.nphrl.labplatform.shared;

import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The transaction boundary of sample registration and result entry (plan S2.13, D49): one transaction per request
 * whose lock waits are all bounded by {@code labplatform.entry.lock-timeout}, set before the operation row is locked
 * and kept for the whole transaction (the idempotency claim, the per-day accession lock, the patient and domain
 * writes, flush and commit). A wait that hits the limit rolls that transaction back completely and is answered 503
 * {@link RecordBusyException}; operation state committed earlier by another transaction is untouched.
 */
@Component
public class EntryTransactions {

    private static final Logger log = LoggerFactory.getLogger(EntryTransactions.class);

    private final BoundedLockWaits lockWaits;
    private final EntryProperties properties;

    EntryTransactions(BoundedLockWaits lockWaits, EntryProperties properties) {
        this.lockWaits = lockWaits;
        this.properties = properties;
    }

    /**
     * Runs one entry in its own transaction with bounded lock waits.
     *
     * @throws RecordBusyException (503) if a lock wait hit the limit; nothing of this transaction is kept
     */
    public <T> T run(Supplier<T> entry) {
        return lockWaits.inTransaction(properties.lockTimeout(), entry, () -> {
            // Fixed text only: the database message could name rows, and the request holds identifiers.
            log.warn("An entry waited too long for a database lock; answered 503 record-busy");
            return new RecordBusyException();
        });
    }
}
