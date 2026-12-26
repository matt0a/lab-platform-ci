package gy.gov.moh.nphrl.labplatform;

import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerAssertions;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.EntityTransaction;
import jakarta.persistence.PersistenceException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The seams of the transaction cases of plan M2.6d1 (Amendment 13, correction 6), shared by the protected cases
 * ({@code TransactionReportersLoggingIT}) and the unprotected control ({@code UnprotectedControlMain}), so that rule
 * (i)'s control runs THE SAME SEAM with the protection taken away. Each method drives one reporter's path and returns
 * what it threw (or null); arming {@link FailingDataSource} is the caller's, so a control section and a protected case
 * each arm their own injection.
 *
 * <p>Every failure a seam throws carries the three synthetic values as its message, made through
 * {@link MarkerAssertions#exception} from {@link SyntheticMarkers#REPORTER_VALUES}: the same registry constant the
 * absences and the presences search for.
 *
 * <p>Injected SQLSTATEs are real ones that HikariCP 7.0.2 does not treat as a broken connection (it evicts on
 * {@code 08...} and a short list, {@code ProxyConnection.checkException}), so no pool line joins a window:
 * {@value #COMMIT_STATE} (serialization failure) for a commit, {@value #ROLLBACK_STATE} (internal error) for a rollback.
 */
public final class TransactionSeams {

    public static final String COMMIT_STATE = "40001";
    public static final String ROLLBACK_STATE = "XX000";

    private TransactionSeams() {}

    // ---- the probe table: a row written inside a transaction, to see whether it committed ----

    public static void createProbeTable(JdbcClient jdbc) {
        jdbc.sql("CREATE TABLE IF NOT EXISTS reporter_probe (ref uuid PRIMARY KEY)")
                .update();
    }

    public static void insertProbe(JdbcClient jdbc, UUID ref) {
        jdbc.sql("INSERT INTO reporter_probe (ref) VALUES (:ref)")
                .param("ref", ref)
                .update();
    }

    public static boolean probeExists(JdbcClient jdbc, UUID ref) {
        return jdbc.sql("SELECT count(*) FROM reporter_probe WHERE ref = :ref")
                        .param("ref", ref)
                        .query(Long.class)
                        .single()
                > 0;
    }

    /** A failure of {@code type} whose message is the three values. */
    public static <T extends RuntimeException> T failure(Class<T> type) {
        return MarkerAssertions.exception(type, SyntheticMarkers.REPORTER_VALUES);
    }

    // ---- case 1: TransactionTemplate ----

    /**
     * Case 1 and control section 1: a {@link TransactionTemplate} on {@code manager} whose callback writes a probe row
     * and throws {@code failure}. With {@code Connection.rollback()} armed to fail, spring-tx 7.0.10's
     * {@code TransactionTemplate.rollbackOnException} writes its DEBUG line 163 with {@code failure} attached, then its
     * ERROR line 168 or 173, {@code failure} attached again.
     */
    public static Throwable templateCallbackThrows(
            PlatformTransactionManager manager, JdbcClient jdbc, UUID ref, RuntimeException failure) {
        return caught(() -> new TransactionTemplate(manager).execute(status -> {
            insertProbe(jdbc, ref);
            throw failure;
        }));
    }

    // ---- case 2: TransactionInterceptor ----

    /**
     * Case 2 and control section 2: the proxied {@code @Transactional} method of {@link ProbeService} writes a probe row
     * and throws {@code failure}. With the rollback armed to fail, spring-tx 7.0.10's
     * {@code TransactionAspectSupport.completeTransactionAfterThrowing} writes its TRACE line 702 (the exception
     * concatenated) and its ERROR line 711 or 716 ({@code failure} attached), on {@code TransactionInterceptor}.
     */
    public static Throwable serviceThrows(
            ProbeService service, UUID ref, RuntimeException failure, AtomicInteger calls) {
        return caught(() -> service.insertThenFail(ref, failure, calls));
    }

    // ---- case 3: the commit-overridden reporter, test-controlled and real path ----

    /**
     * Case 3, test-controlled, and control section 3: a real {@link JpaTransactionManager} over {@code jpa}, whose
     * transaction throws from {@code commit()}, stays active, and throws from {@code rollback()}.
     */
    public static Throwable controlledCommitAndRollbackFail(ControlledJpa jpa) {
        jpa.commitFails = true;
        jpa.rollbackFails = true;
        JpaTransactionManager manager = new JpaTransactionManager(jpa.factory);
        return caught(
                () -> new TransactionTemplate(manager).executeWithoutResult(status -> jpa.work.incrementAndGet()));
    }

    /**
     * Case 3, real path, and control section 3-real: on {@code manager} (the application's), a synchronization's
     * {@code beforeCommit} throws {@code failure} after a probe row is written. spring-tx 7.0.10's {@code processCommit}
     * runs {@code triggerBeforeCommit} first, so the failure goes to the catch at line 824 and to
     * {@code doRollbackOnCommitException}: DEBUG line 957, then, with the rollback armed to fail, ERROR line 969, both
     * with {@code failure} attached.
     */
    public static Throwable beforeCommitThrows(
            PlatformTransactionManager manager,
            JdbcClient jdbc,
            UUID ref,
            RuntimeException failure,
            AtomicInteger calls) {
        return caught(() -> new TransactionTemplate(manager).executeWithoutResult(status -> {
            insertProbe(jdbc, ref);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void beforeCommit(boolean readOnly) {
                    calls.incrementAndGet();
                    throw failure;
                }
            });
        }));
    }

    // ---- case 3a: the production path of a failed commit ----

    /**
     * Case 3a and control section 3a: a transaction on {@code manager} (the application's) that writes a probe row, with
     * {@code Connection.commit()} and {@code Connection.rollback()} armed to fail by the caller.
     */
    public static Throwable commitThenRollbackFail(PlatformTransactionManager manager, JdbcClient jdbc, UUID ref) {
        return caught(() -> new TransactionTemplate(manager).executeWithoutResult(status -> insertProbe(jdbc, ref)));
    }

    // ---- helpers ----

    /** What {@code work} threw, or null. */
    static Throwable caught(Runnable work) {
        try {
            work.run();
            return null;
        } catch (Throwable thrown) {
            return thrown;
        }
    }

    /** The throwable, its causes and its suppressed throwables, to any depth, each once. */
    public static List<Throwable> chain(Throwable root) {
        List<Throwable> all = new ArrayList<>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        collect(root, all, seen);
        return all;
    }

    private static void collect(Throwable throwable, List<Throwable> all, Set<Throwable> seen) {
        if (throwable == null || !seen.add(throwable)) {
            return;
        }
        all.add(throwable);
        collect(throwable.getCause(), all, seen);
        for (Throwable suppressed : throwable.getSuppressed()) {
            collect(suppressed, all, seen);
        }
        if (throwable instanceof SQLException sql) {
            collect(sql.getNextException(), all, seen);
        }
    }

    /** The first {@link SQLException} with {@code sqlState} in the chain of {@code root}, or null. */
    public static SQLException sqlException(Throwable root, String sqlState) {
        return chain(root).stream()
                .filter(SQLException.class::isInstance)
                .map(SQLException.class::cast)
                .filter(each -> sqlState.equals(each.getSQLState()))
                .findFirst()
                .orElse(null);
    }

    @SuppressWarnings("unchecked")
    static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(TransactionSeams.class.getClassLoader(), new Class<?>[] {type}, handler);
    }

    static Object defaultFor(Object proxy, String method, Class<?> returnType, Object[] args, String name) {
        return switch (method) {
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            case "toString" -> name;
            default -> {
                if (returnType == boolean.class) {
                    yield false;
                }
                if (returnType == int.class) {
                    yield 0;
                }
                if (returnType == long.class) {
                    yield 0L;
                }
                yield null;
            }
        };
    }

    /**
     * An entity manager factory, entity manager and transaction under the test's control: each call of
     * {@code begin()}, {@code commit()}, {@code rollback()} and {@code close()} is counted, and each can be made to
     * throw an exception whose message holds the values. A failed {@code commit()} leaves the transaction active; the
     * transaction reports {@code isActive} false until a begin succeeds.
     */
    public static final class ControlledJpa {

        public final AtomicInteger begins = new AtomicInteger();
        public final AtomicInteger commits = new AtomicInteger();
        public final AtomicInteger rollbacks = new AtomicInteger();
        public final AtomicInteger closes = new AtomicInteger();
        public final AtomicInteger work = new AtomicInteger();
        public boolean beginFails;
        public boolean commitFails;
        public boolean rollbackFails;
        public boolean closeFails;
        volatile boolean active;
        volatile boolean open = true;
        public PersistenceException beginFailure;
        public PersistenceException commitFailure;
        public PersistenceException rollbackFailure;
        public IllegalStateException closeFailure;

        public final EntityTransaction transaction =
                proxy(EntityTransaction.class, (proxy, method, args) -> switch (method.getName()) {
                    case "begin" -> {
                        begins.incrementAndGet();
                        if (beginFails) {
                            beginFailure = failure(PersistenceException.class);
                            throw beginFailure;
                        }
                        active = true;
                        yield null;
                    }
                    case "commit" -> {
                        commits.incrementAndGet();
                        if (commitFails) {
                            // stays active, as the test-controlled path requires
                            commitFailure = failure(PersistenceException.class);
                            throw commitFailure;
                        }
                        active = false;
                        yield null;
                    }
                    case "rollback" -> {
                        rollbacks.incrementAndGet();
                        if (rollbackFails) {
                            rollbackFailure = failure(PersistenceException.class);
                            throw rollbackFailure;
                        }
                        active = false;
                        yield null;
                    }
                    case "isActive" -> active;
                    default ->
                        defaultFor(proxy, method.getName(), method.getReturnType(), args, "controlled-transaction");
                });

        public final EntityManager entityManager =
                proxy(EntityManager.class, (proxy, method, args) -> switch (method.getName()) {
                    case "getTransaction" -> transaction;
                    case "isOpen" -> open;
                    case "close" -> {
                        closes.incrementAndGet();
                        if (closeFails) {
                            closeFailure = failure(IllegalStateException.class);
                            throw closeFailure;
                        }
                        open = false;
                        yield null;
                    }
                    default ->
                        defaultFor(proxy, method.getName(), method.getReturnType(), args, "controlled-entity-manager");
                });

        public final EntityManagerFactory factory =
                proxy(EntityManagerFactory.class, (proxy, method, args) -> switch (method.getName()) {
                    case "createEntityManager" -> entityManager;
                    case "isOpen" -> true;
                    default ->
                        defaultFor(
                                proxy,
                                method.getName(),
                                method.getReturnType(),
                                args,
                                "controlled-entity-manager-factory");
                });
    }

    /**
     * The proxied {@code @Transactional} service of case 2 (test-only): import this configuration into a test context,
     * or add it to the control child's application.
     */
    @TestConfiguration(proxyBeanMethods = false)
    public static class Probes {

        @Bean
        ProbeService reporterProbeService(JdbcClient jdbc) {
            return new ProbeService(jdbc);
        }
    }

    /** Not final, its method public: Spring proxies it for {@code @Transactional}. */
    public static class ProbeService {

        private final JdbcClient jdbc;

        ProbeService(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        /** Writes a probe row, then throws {@code failure}: the transaction must roll back. */
        @Transactional
        public void insertThenFail(UUID ref, RuntimeException failure, AtomicInteger calls) {
            calls.incrementAndGet();
            insertProbe(jdbc, ref);
            throw failure;
        }
    }
}
