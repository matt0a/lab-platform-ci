package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import jakarta.persistence.EntityManager;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs configuration loads on a shared database and leaves nothing behind (main-application plan, stage 6, step M6.0;
 * Codex round 2, finding 2, and stand-in round 5, finding 2). Test support only; not a Spring component (a test
 * constructs it from the beans it already has, so the shared context stays the same).
 *
 * <ul>
 *   <li>{@link #rollbackAfter} opens the system scope {@value #SCOPE_REASON} first ({@code AccessContextHolder} refuses
 *       to open a scope inside an active transaction, and scopes do not nest), then a transaction marked rollback-only,
 *       which {@code ConfigLoader.write}'s {@code TransactionTemplate} joins. Everything the work wrote is rolled back
 *       when it returns or throws.
 *   <li>{@link #load} runs {@code ConfigLoader.write} inside that transaction and then flushes the persistence context,
 *       so the projection the loader made through JPA {@code save} and dirty checking is visible to the same
 *       transaction's {@code JdbcClient}, which the test's assertions use.
 *   <li>{@link #afterSqlEdit} is the other direction: after a direct SQL write inside {@link #rollbackAfter} and before
 *       the next {@link #load}, it flushes and then clears the persistence context, so the next load reads the edited
 *       rows instead of the entities the earlier load left managed with their old state.
 * </ul>
 *
 * Only tests need this. At a real start one load runs in one transaction and reads and writes reference rows through
 * JPA only. One instance per test class; not for use from several threads.
 */
final class ReferenceReleaseTx {

    /** The system scope's reason, as the existing loader tests name it. */
    static final String SCOPE_REASON = "config-test";

    private final ConfigLoader loader;
    private final TransactionTemplate transaction;
    private final EntityManager entityManager;

    /** Whether {@link #rollbackAfter}'s work is running on this instance (so {@link #load} is inside it). */
    private boolean inside;

    ReferenceReleaseTx(
            ConfigLoader loader, PlatformTransactionManager transactionManager, EntityManager entityManager) {
        this.loader = loader;
        this.transaction = new TransactionTemplate(transactionManager);
        this.entityManager = entityManager;
    }

    /**
     * Runs {@code work} in the system scope {@value #SCOPE_REASON} and, inside it, one transaction marked
     * rollback-only; nothing {@code work} writes is committed.
     *
     * @throws IllegalStateException (from {@code AccessContextHolder}) if a scope is already open on this thread or a
     *     transaction is already active: scopes do not nest
     */
    void rollbackAfter(Runnable work) {
        AccessContextHolder.runInSystemScope(
                SCOPE_REASON,
                () -> transaction.executeWithoutResult(status -> {
                    status.setRollbackOnly();
                    inside = true;
                    try {
                        work.run();
                    } finally {
                        inside = false;
                    }
                }));
    }

    /**
     * Loads {@code files} with {@code ConfigLoader.write} inside {@link #rollbackAfter} and flushes the persistence
     * context, so the same transaction's direct SQL sees what the load wrote.
     *
     * @throws IllegalStateException outside {@link #rollbackAfter}
     */
    ConfigLoader.LoadSummary load(ConfigFiles files) {
        requireInside("load");
        ConfigLoader.LoadSummary summary = loader.write(files);
        entityManager.flush();
        return summary;
    }

    /** Reads {@code tree} as the application reads its configuration location, then {@link #load(ConfigFiles)}. */
    ConfigLoader.LoadSummary load(ConfigTree tree) {
        requireInside("load");
        return load(new ConfigFileReader(new PathMatchingResourcePatternResolver(), tree.location()).read());
    }

    /**
     * Call after a direct SQL write inside {@link #rollbackAfter} and before the next {@link #load}: flushes, then
     * clears the persistence context, so the next load reads the rows as the SQL left them.
     *
     * @throws IllegalStateException outside {@link #rollbackAfter}
     */
    void afterSqlEdit() {
        requireInside("afterSqlEdit");
        entityManager.flush();
        entityManager.clear();
    }

    private void requireInside(String operation) {
        if (!inside) {
            throw new IllegalStateException(
                    operation + " runs only inside rollbackAfter, so that what it writes is rolled back.");
        }
    }
}
