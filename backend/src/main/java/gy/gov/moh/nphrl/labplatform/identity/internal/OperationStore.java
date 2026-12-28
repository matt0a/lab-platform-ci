package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.OperationKind;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The native statements of operation keys (plan step S1.13b; allow-listed in {@code DataAccessArchitectureTest}).
 * None returns department data to anyone but the operation's own user:
 *
 * <ul>
 *   <li>{@link #lockOwn}: {@code SELECT ... FOR UPDATE} of the caller's own operation by (own user id, key), the
 *       first lock of every create, abandon and acknowledgement of a key. Deliberately not department-filtered, like
 *       {@code IdempotencyStore.find}: a use after the caller lost access to the department must be recognised and
 *       answered 404, never run as something else. The service checks the caller's create permission in the
 *       operation's department before anything of it is used or returned.
 *   <li>{@link #issuedToSomeoneElse}: yes/no whether a key the caller does not own exists, to answer 404 ("someone
 *       else's key") instead of 400 ("not an issued key"). Nothing of the row is read.
 *   <li>{@link #lockIssuing}: a transaction-scoped advisory lock on (user, department, kind), so two requests for a
 *       key of the same triple are serialised and the "one unresolved operation" check cannot race.
 * </ul>
 *
 * <p><b>The operation lease</b> (table {@code operation_lease}, V35; main-application plan M1.5a, D158) has no JPA
 * entity: these four statements are its only reads and writes. Each is scoped by the operation's user and department
 * ({@code user_id = :userId AND department_id = :departmentId}), and each runs only after the service has checked the
 * caller's create permission in that department. Every time is PostgreSQL's {@code clock_timestamp()} (the time of the
 * statement, never {@code now()}, the start of the transaction, and never an application clock).
 *
 * <ul>
 *   <li>{@link #startLease}: inserts the lease of a just-issued operation, active for the lease from now.
 *   <li>{@link #lockLease}: {@code SELECT ... FOR UPDATE} of the lease row alone. Lock order: the operation row
 *       ({@link #lockOwn}) first when it is taken at all, then the lease row. A heartbeat takes only the lease row, so it
 *       lands while a create holds the operation row.
 *   <li>{@link #renewLease}: the heartbeat, two statements in the caller's transaction: {@link #lockLease}, then, in a
 *       statement of its own (a fresh snapshot, taken after any wait for the lease row), an update that moves the end
 *       of the lease to at least the lease from now, only while the operation is ISSUED (an {@code EXISTS} read that
 *       locks nothing). A heartbeat that waited for an abandon therefore sees the abandon and changes nothing.
 *   <li>{@link #leaseActive}: whether the lease ends after now; false when the operation has no lease row (one issued
 *       before V35).
 * </ul>
 *
 * <p>The tests find a statement waiting for the operation row by its text ({@code "%FROM operation%FOR UPDATE%"}); only
 * {@link #lockOwn} may match it. The lease row is therefore locked through {@code FROM ONLY operation_lease} (the same
 * table: it has no inheritance children), whose text does not match.
 */
@Component
class OperationStore {

    /** {@link #lockLease}'s statement; its text must never match the operation-row pattern above. */
    static final String LOCK_LEASE_SQL = """
            SELECT operation_id FROM ONLY operation_lease
             WHERE operation_id = :operationId AND user_id = :userId AND department_id = :departmentId
               FOR UPDATE
            """;

    private final JdbcClient jdbc;

    OperationStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The caller's operation as locked (no payloads exist on it).
     *
     * @param departmentId its department; the caller's permission there is checked before any use
     */
    record Locked(UUID id, UUID departmentId, OperationKind kind, OperationRecord.Status status) {

        @Override
        public String toString() {
            return "Locked[id=******, kind=" + kind + ", status=" + status + "]";
        }
    }

    /** Locks {@code userId}'s operation {@code key} for the rest of the transaction; empty if the user has none. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Locked> lockOwn(UUID userId, UUID key) {
        return jdbc.sql("""
                        SELECT id, department_id, kind, status FROM operation
                         WHERE id = :key AND user_id = :userId
                           FOR UPDATE
                        """)
                .param("key", key)
                .param("userId", userId)
                .query((row, number) -> new Locked(
                        row.getObject("id", UUID.class),
                        row.getObject("department_id", UUID.class),
                        OperationKind.valueOf(row.getString("kind")),
                        OperationRecord.Status.valueOf(row.getString("status"))))
                .optional();
    }

    /** True if {@code key} is an operation of another user than {@code userId}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean issuedToSomeoneElse(UUID userId, UUID key) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM operation WHERE id = :key AND user_id <> :userId)")
                .param("key", key)
                .param("userId", userId)
                .query(Boolean.class)
                .single();
    }

    /** Serialises key issuing for one user, department and kind until the transaction ends. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockIssuing(UUID userId, UUID departmentId, OperationKind kind) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:lockName, 0))")
                .param("lockName", "operation-issue:" + userId + ":" + departmentId + ":" + kind.name())
                .query((row, number) -> 1)
                .single();
    }

    /**
     * Starts the lease of {@code userId}'s operation {@code operationId} in {@code departmentId}, issued in this
     * transaction: active until {@code clock_timestamp() + lease}.
     *
     * @throws IllegalStateException if no such operation of that user and department exists
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void startLease(UUID userId, UUID departmentId, UUID operationId, Duration lease) {
        int inserted = jdbc.sql("""
                        INSERT INTO operation_lease (operation_id, user_id, department_id, active_until)
                        SELECT id, user_id, department_id,
                               clock_timestamp() + make_interval(secs => CAST(:leaseMillis AS double precision) / 1000)
                          FROM operation
                         WHERE id = :operationId AND user_id = :userId AND department_id = :departmentId
                        """)
                .param("operationId", operationId)
                .param("userId", userId)
                .param("departmentId", departmentId)
                .param("leaseMillis", lease.toMillis())
                .update();
        if (inserted != 1) {
            throw new IllegalStateException("No operation to start a lease for.");
        }
    }

    /**
     * Locks the lease row of {@code userId}'s operation {@code operationId} in {@code departmentId} until the
     * transaction ends; false if it has none. Never locks the operation row.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean lockLease(UUID userId, UUID departmentId, UUID operationId) {
        return jdbc.sql(LOCK_LEASE_SQL)
                .param("operationId", operationId)
                .param("userId", userId)
                .param("departmentId", departmentId)
                .query(UUID.class)
                .optional()
                .isPresent();
    }

    /**
     * The heartbeat: locks the lease row ({@link #lockLease}), then, in a statement of its own, sets its end to
     * {@code GREATEST(active_until, clock_timestamp() + lease)} if the operation is ISSUED at that moment. Never
     * shortens a lease and never locks the operation row.
     *
     * @return true if the lease was renewed; false if there is no lease row or the operation is no longer ISSUED
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean renewLease(UUID userId, UUID departmentId, UUID operationId, Duration lease) {
        if (!lockLease(userId, departmentId, operationId)) {
            return false;
        }
        return jdbc.sql("""
                        UPDATE operation_lease AS lease
                           SET active_until = GREATEST(lease.active_until, clock_timestamp()
                                   + make_interval(secs => CAST(:leaseMillis AS double precision) / 1000))
                         WHERE lease.operation_id = :operationId AND lease.user_id = :userId
                           AND lease.department_id = :departmentId
                           AND EXISTS (SELECT 1 FROM operation AS issued
                                        WHERE issued.id = lease.operation_id AND issued.user_id = :userId
                                          AND issued.department_id = :departmentId AND issued.status = 'ISSUED')
                        """)
                        .param("operationId", operationId)
                        .param("userId", userId)
                        .param("departmentId", departmentId)
                        .param("leaseMillis", lease.toMillis())
                        .update()
                == 1;
    }

    /**
     * True while the lease of {@code userId}'s operation {@code operationId} in {@code departmentId} ends after
     * {@code clock_timestamp()}; false when it has lapsed or there is no lease row.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean leaseActive(UUID userId, UUID departmentId, UUID operationId) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM operation_lease
                                        WHERE operation_id = :operationId AND user_id = :userId
                                          AND department_id = :departmentId AND active_until > clock_timestamp())
                        """)
                .param("operationId", operationId)
                .param("userId", userId)
                .param("departmentId", departmentId)
                .query(Boolean.class)
                .single();
    }
}
