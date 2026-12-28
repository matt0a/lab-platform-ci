package gy.gov.moh.nphrl.labplatform;

import gy.gov.moh.nphrl.labplatform.TransactionSeams.ControlledJpa;
import jakarta.persistence.EntityManager;
import java.sql.Connection;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.ConnectionHandle;
import org.springframework.jdbc.datasource.SimpleConnectionHandle;
import org.springframework.orm.jpa.DefaultJpaDialect;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The seams of the synchronization and entity-manager cases of plan M2.6d2 (Amendment 13, correction 6: cases 4, 5 in
 * its four retained variants, and 6), shared by the protected cases ({@code TransactionReportersLoggingIT}) and the
 * unprotected control ({@code UnprotectedControlMain}), as {@link TransactionSeams} is for M2.6d1. Each method drives
 * one reporter's path and returns what it threw (or null); arming {@link FailingDataSource} is the caller's.
 *
 * <p>Every failure a seam throws carries the three synthetic values as its message ({@link TransactionSeams#failure}).
 */
public final class TransactionCompletionSeams {

    /**
     * How many {@code Connection.clearWarnings()} calls fail when the session releases its connection on a real path:
     * Hibernate 7.4.13 calls it itself first and swallows its failure at DEBUG ({@code SqlExceptionHelper
     * .handleAndClearWarnings}, line 321, {@code HHH000249} on {@code org.hibernate.orm.jdbc.warn}), then hands the
     * connection back to HikariCP 7.0.2, whose {@code ProxyConnection.close()} calls it again and rethrows its failure;
     * Hibernate turns that into "Unable to release JDBC Connection" ({@code LogicalConnectionManagedImpl.release}, lines
     * 211-212, through {@code SqlExceptionHelper.convert} and {@code logExceptions}), so {@code em.close()} throws. Both must
     * fail for the release reporters to be reached. The cases assert the count as the number 2, not through this
     * constant, so a changed constant fails them (planted fault 2 of M2.6d2).
     */
    public static final int CLEAR_WARNINGS_FAILURES_ON_RELEASE = 2;

    private TransactionCompletionSeams() {}

    // ---- case 4: TransactionSynchronizationUtils ----

    /**
     * Case 4 (after completion) and control section 4: a committing transaction on {@code manager} whose
     * synchronization's {@code afterCompletion} throws {@code failure}; spring-tx 7.0.10's
     * {@code TransactionSynchronizationUtils.invokeAfterCompletion} writes ERROR line 205 with it attached.
     */
    public static Throwable afterCompletionThrows(
            PlatformTransactionManager manager,
            JdbcClient jdbc,
            UUID ref,
            RuntimeException failure,
            AtomicInteger calls) {
        return TransactionSeams.caught(() -> new TransactionTemplate(manager).executeWithoutResult(status -> {
            TransactionSeams.insertProbe(jdbc, ref);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int completionStatus) {
                    calls.incrementAndGet();
                    throw failure;
                }
            });
        }));
    }

    /**
     * Case 4 (before completion) and control section 4: as above with {@code beforeCompletion};
     * {@code TransactionSynchronizationUtils.triggerBeforeCompletion} writes ERROR line 141 with it attached.
     */
    public static Throwable beforeCompletionThrows(
            PlatformTransactionManager manager,
            JdbcClient jdbc,
            UUID ref,
            RuntimeException failure,
            AtomicInteger calls) {
        return TransactionSeams.caught(() -> new TransactionTemplate(manager).executeWithoutResult(status -> {
            TransactionSeams.insertProbe(jdbc, ref);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void beforeCompletion() {
                    calls.incrementAndGet();
                    throw failure;
                }
            });
        }));
    }

    // ---- case 5: the two close reporters of Spring ORM 7.0.10 ----

    /**
     * Case 5, test-controlled, and control section 5: {@code EntityManagerFactoryUtils.closeEntityManager} (line 539),
     * reached as Spring reaches it, from {@code JpaTransactionManager.closeEntityManagerAfterFailedBegin} (lines 491-505)
     * after the controlled transaction's {@code begin()} failed, with an entity manager whose {@code close()} throws.
     */
    public static Throwable controlledBeginAndCloseFail(ControlledJpa jpa) {
        jpa.beginFails = true;
        jpa.closeFails = true;
        JpaTransactionManager manager = new JpaTransactionManager(jpa.factory);
        return TransactionSeams.caught(
                () -> new TransactionTemplate(manager).executeWithoutResult(status -> jpa.work.incrementAndGet()));
    }

    /**
     * Case 5, real path, and control section 5-real: a transaction on {@code manager} (the application's) whose begin
     * fails below the pool ({@code setAutoCommit(false)}, armed by the caller), with the release's
     * {@code clearWarnings()} armed to fail {@value #CLEAR_WARNINGS_FAILURES_ON_RELEASE} times. Spring calls
     * {@code closeEntityManagerAfterFailedBegin}, then {@code closeEntityManager}, then {@code em.close()}, which throws
     * Hibernate's release failure: line 539.
     */
    public static Throwable beginFailsThenReleaseFails(PlatformTransactionManager manager, AtomicInteger work) {
        return TransactionSeams.caught(
                () -> new TransactionTemplate(manager).executeWithoutResult(status -> work.incrementAndGet()));
    }

    /**
     * Case 5 (entity handler), test-controlled, and control section 5e: a committing transaction on a
     * {@code JpaTransactionManager} over {@code jpa}, whose entity manager's {@code close()} throws. At the
     * transaction's end {@code doCleanupAfterCompletion} (line 641) calls {@code EntityManagerHolder.closeAll} (lines
     * 116-117), which calls {@code EntityManagerFactoryUtils.closeEntityHandler}: line 556. Driven through the
     * transaction's end, never through {@code closeEntityManager} (planted fault 1 of M2.6d2).
     */
    public static Throwable controlledCloseFailsAtTheEnd(ControlledJpa jpa) {
        jpa.closeFails = true;
        JpaTransactionManager manager = new JpaTransactionManager(jpa.factory);
        return TransactionSeams.caught(
                () -> new TransactionTemplate(manager).executeWithoutResult(status -> jpa.work.incrementAndGet()));
    }

    /**
     * Case 5 (entity handler), real path, and control section 5e-real: a committing transaction on {@code manager} (the
     * application's) that writes a probe row, with the release's {@code clearWarnings()} armed by the caller; at its end
     * {@code closeEntityHandler} closes the session, whose release fails as on case 5's real path: line 556.
     */
    public static Throwable committingTransaction(PlatformTransactionManager manager, JdbcClient jdbc, UUID ref) {
        return TransactionSeams.caught(() -> new TransactionTemplate(manager)
                .executeWithoutResult(status -> TransactionSeams.insertProbe(jdbc, ref)));
    }

    // ---- case 6: the swallowed release failure (DORMANT in production) ----

    /**
     * Case 6 and control section 6: a {@code JpaTransactionManager} over {@code jpa} with a data source and a dialect
     * whose {@code getJdbcConnection} hands out an inert connection and whose {@code releaseJdbcConnection} throws
     * {@code failure} (each call counted in {@code releases}). {@code doCleanupAfterCompletion} catches it and writes
     * ERROR line 631, {@code Failed to release JDBC connection after transaction}, with it attached. DORMANT in
     * production: {@code HibernateJpaDialect} inherits {@code DefaultJpaDialect}'s empty {@code releaseJdbcConnection}.
     */
    public static Throwable swallowedReleaseFailure(
            ControlledJpa jpa, RuntimeException failure, AtomicInteger releases) {
        JpaTransactionManager manager = new JpaTransactionManager(jpa.factory);
        manager.setDataSource(inert(DataSource.class, "inert-data-source"));
        manager.setJpaDialect(new DefaultJpaDialect() {
            @Override
            public ConnectionHandle getJdbcConnection(EntityManager entityManager, boolean readOnly) {
                return new SimpleConnectionHandle(inert(Connection.class, "inert-connection"));
            }

            @Override
            public void releaseJdbcConnection(ConnectionHandle handle, EntityManager entityManager) {
                releases.incrementAndGet();
                throw failure;
            }
        });
        return TransactionSeams.caught(
                () -> new TransactionTemplate(manager).executeWithoutResult(status -> jpa.work.incrementAndGet()));
    }

    /** An object of {@code type} that answers every call with its type's default and names itself {@code name}. */
    static <T> T inert(Class<T> type, String name) {
        return TransactionSeams.proxy(
                type,
                (proxy, method, args) ->
                        TransactionSeams.defaultFor(proxy, method.getName(), method.getReturnType(), args, name));
    }
}
