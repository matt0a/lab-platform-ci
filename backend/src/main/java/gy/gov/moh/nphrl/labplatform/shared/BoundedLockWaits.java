package gy.gov.moh.nphrl.labplatform.shared;

import java.sql.SQLException;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;

/**
 * Bounded database lock waits through PostgreSQL's transaction-local {@code lock_timeout} (plan S2.13, D49; first built
 * for QC entry in S2.6a). The one place that sets the limit, used by QC entry and the QC per-test lock (limit
 * {@code labplatform.qc.lock-timeout}) and by sample registration and result entry ({@link EntryTransactions}, limit
 * {@code labplatform.entry.lock-timeout}); each caller passes its own limit.
 *
 * <ul>
 *   <li>{@link #inTransaction}: runs work in a transaction whose first statement sets the limit, so every lock wait
 *       of that transaction is bounded (the operation row, the idempotency claim, the domain locks and writes, flush
 *       and commit). A wait that hits the limit raises SQLSTATE {@code 55P03}; the transaction rolls back completely
 *       and the caller's own answer is thrown instead. Anything committed earlier by another transaction (for example
 *       a first attempt still running) is untouched.
 *   <li>{@link #bound}: sets the limit for the rest of the current transaction.
 *   <li>{@link #boundOnly}: the limit for one wait only; the transaction's previous value is put back afterwards.
 * </ul>
 *
 * <p>The setting is transaction-local ({@code set_config(..., true)}): PostgreSQL drops it at commit or rollback, so
 * no pooled connection keeps it. Native SQL (allow-listed in {@code DataAccessArchitectureTest}): it reads no table
 * and no department data, only reads and sets the {@code lock_timeout} setting.
 */
@Component
public class BoundedLockWaits {

    /** PostgreSQL's {@code lock_not_available}, raised when {@code lock_timeout} expires. */
    public static final String LOCK_NOT_AVAILABLE = "55P03";

    /**
     * The default of {@code labplatform.qc.lock-timeout} (main-application plan M3.11a, Errata G4 item 4), in one place:
     * {@code qc.internal.QcProperties} takes its default from here, and the identity module's request-budget check
     * reads the setting through a placeholder whose default is this same constant, because {@code QcProperties} is
     * internal to {@code qc}. Two copies could drift; this one cannot.
     */
    public static final String QC_LOCK_TIMEOUT_DEFAULT = "PT30S";

    /** Limits must be at least this. */
    public static final Duration SHORTEST = Duration.ofMillis(1);

    /** Limits must be at most this: every wait is bounded, but never so short a busy day trips it. */
    public static final Duration LONGEST = Duration.ofHours(24);

    static final String INVALID_LIMIT = "A lock timeout must be between 1 millisecond and 24 hours.";

    private static final String CURRENT_LOCK_TIMEOUT = "SELECT current_setting('lock_timeout')";

    /** Transaction-local ({@code true}): PostgreSQL drops it when the transaction ends, also on a rollback. */
    private static final String SET_LOCK_TIMEOUT = "SELECT set_config('lock_timeout', CAST(:value AS text), true)";

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;

    BoundedLockWaits(JdbcClient jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    /**
     * Runs {@code work} in a transaction (a new one, or the caller's if one is active) whose lock waits are all
     * bounded by {@code limit}, set before {@code work} runs.
     *
     * @param onTimeout the answer thrown instead of a lock wait that hit the limit (after the rollback); it must carry
     *     fixed texts only
     * @throws ErrorResponseException any answer {@code work} gave, unchanged
     */
    public <T> T inTransaction(Duration limit, Supplier<T> work, Supplier<? extends RuntimeException> onTimeout) {
        String setting = setting(limit);
        Objects.requireNonNull(work, "work");
        Objects.requireNonNull(onTimeout, "onTimeout");
        try {
            return transactions.execute(status -> {
                set(setting);
                return work.get();
            });
        } catch (ErrorResponseException answered) {
            throw answered;
        } catch (RuntimeException failure) {
            if (isLockTimeout(failure)) {
                throw onTimeout.get();
            }
            throw failure;
        }
    }

    /**
     * Bounds every lock wait of the rest of the current transaction by {@code limit}.
     *
     * @throws IllegalStateException without an active transaction
     */
    public void bound(Duration limit) {
        String setting = setting(limit);
        requireTransaction();
        set(setting);
    }

    /**
     * Bounds the lock waits of {@code wait} only, then puts back the transaction's previous limit. On a failure the
     * transaction is aborted anyway (PostgreSQL discards the setting with it), so nothing is put back.
     *
     * @throws IllegalStateException without an active transaction
     */
    public void boundOnly(Duration limit, Runnable wait) {
        String setting = setting(limit);
        Objects.requireNonNull(wait, "wait");
        requireTransaction();
        String previous = jdbc.sql(CURRENT_LOCK_TIMEOUT).query(String.class).single();
        set(setting);
        wait.run();
        set(previous);
    }

    /** True if {@code failure} (or a cause) is PostgreSQL's {@code lock_not_available}: a lock wait hit the limit. */
    public static boolean isLockTimeout(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && LOCK_NOT_AVAILABLE.equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code limit} as a {@code lock_timeout} value in milliseconds.
     *
     * @throws IllegalArgumentException outside {@link #SHORTEST} to {@link #LONGEST}
     */
    static String setting(Duration limit) {
        if (!isValid(limit)) {
            throw new IllegalArgumentException(INVALID_LIMIT);
        }
        return limit.toMillis() + "ms";
    }

    /** True for a limit from {@link #SHORTEST} to {@link #LONGEST} (whole milliseconds count). */
    public static boolean isValid(Duration limit) {
        return limit != null && limit.toMillis() >= SHORTEST.toMillis() && limit.compareTo(LONGEST) <= 0;
    }

    private void set(String value) {
        jdbc.sql(SET_LOCK_TIMEOUT).param("value", value).query(String.class).single();
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A transaction-local lock timeout needs a transaction.");
        }
    }
}
