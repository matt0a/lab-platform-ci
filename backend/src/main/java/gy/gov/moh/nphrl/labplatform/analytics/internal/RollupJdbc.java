package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.config.PositivityRules.PositivityRule;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The daily rollups' only SQL (plan S2.4a, S2.4b): the per-key advisory lock, the recompute of one key's region rows
 * from the raw results, the progress markers, the key lists of the builds, the departments' rollup versions and the
 * per-save confirmations. Allow-listed for native SQL in {@code DataAccessArchitectureTest}; the rollup tables
 * ({@code daily_result_stats}, {@code rollup_build_progress}, {@code rollup_version}, {@code projection_ack}) have no
 * JPA entity and are written only here; the one other statement on any of them is the retention purge of old
 * {@code projection_ack} rows ({@code ProjectionAckRetention}, main-application plan M4.16a).
 *
 * <p><b>Scoping.</b> Native SQL is not covered by the department filter, so every statement that reads or writes
 * department data carries {@code department_id = ANY(:allowed)}, where {@code allowed} is computed from the current
 * access scope: the scope's departments, or every department for an all-departments scope. Every method fails closed
 * without a scope or outside a transaction. A key of a department the scope cannot see is refused before any SQL
 * runs. The database-wide methods ({@link #pendingKeys()}, {@link #keysFrom(LocalDate)}, {@link #clearMarkers()})
 * additionally require a {@code SystemScope} (the builds and the seed hook); they still carry the restriction, which
 * there covers every department.
 *
 * <p><b>What is read.</b> {@code result} (department-owned) with its {@code sample} (same department, enforced by
 * {@code result_sample_fk}) and the shared, coded {@code patient} row for the region only. Nothing returned or
 * logged here identifies a patient: rows are counts, sums and configuration ids.
 */
@Component
class RollupJdbc {

    /** The time zone of rollup days, as SQL text. */
    static final String ZONE_ID = "America/Guyana";

    private static final String LOCK = "SELECT pg_advisory_xact_lock(hashtextextended(:lockName, 0))";

    /** Name of the lock that serialises marker invalidation against recomputes; see {@link #clearMarkers()}. */
    static final String INVALIDATION_LOCK_NAME = "rollup-invalidation";

    private static final String LOCK_SHARED = "SELECT pg_advisory_xact_lock_shared(hashtextextended(:lockName, 0))";

    private static final String CURRENT_LOCK_TIMEOUT = "SELECT current_setting('lock_timeout')";

    /** Transaction-local ({@code true}): PostgreSQL drops it when the transaction ends, also on a rollback. */
    private static final String SET_LOCK_TIMEOUT = "SELECT set_config('lock_timeout', CAST(:value AS text), true)";

    /** PostgreSQL's {@code lock_not_available}, raised when {@code lock_timeout} expires. */
    private static final String LOCK_NOT_AVAILABLE = "55P03";

    private static final String DELETE_KEY = """
            DELETE FROM daily_result_stats
             WHERE department_id = :department AND department_id = ANY(:allowed)
               AND test_definition_id = :test AND day = :day
            """;

    /**
     * One row per region of the key. Positivity follows the department configuration: a result is eligible when it
     * has an interpretation that is not excluded from the denominator (e.g. EQV), positive when its interpretation is
     * one of the positive codes; a test without positive codes has neither (eligible 0, positivity suppressed).
     * Abnormal = at least one flag. Numeric sums are exact {@code numeric}, 0 when there are no values.
     */
    private static final String INSERT_KEY = """
            INSERT INTO daily_result_stats (department_id, test_definition_id, day, region, total_count,
                                            eligible_count, positive_count, numeric_count, numeric_sum,
                                            numeric_sum_sq, abnormal_count, computed_at)
            SELECT r.department_id, r.test_definition_id, CAST(:day AS date), p.region,
                   count(*),
                   count(*) FILTER (WHERE :hasPositivity AND r.interpretation IS NOT NULL
                                    AND r.interpretation <> ALL(:excluded)),
                   count(*) FILTER (WHERE :hasPositivity AND r.interpretation = ANY(:positive)),
                   count(r.value_numeric),
                   coalesce(sum(r.value_numeric), 0),
                   coalesce(sum(r.value_numeric * r.value_numeric), 0),
                   count(*) FILTER (WHERE cardinality(r.flags) > 0),
                   now()
              FROM result r
              JOIN sample s ON s.id = r.sample_id AND s.department_id = r.department_id
              JOIN patient p ON p.id = s.patient_id
             WHERE r.department_id = :department AND r.department_id = ANY(:allowed)
               AND r.test_definition_id = :test
               AND r.received_at >= :start AND r.received_at < :end
             GROUP BY r.department_id, r.test_definition_id, p.region
            """;

    private static final String MARK_BUILT = """
            INSERT INTO rollup_build_progress (department_id, test_definition_id, day, completed_at)
            SELECT :department, :test, CAST(:day AS date), now()
             WHERE CAST(:department AS uuid) = ANY(:allowed)
            ON CONFLICT (department_id, test_definition_id, day) DO UPDATE SET completed_at = EXCLUDED.completed_at
            """;

    /** Keys with raw results or rollup rows (from :from on), minus the marked ones when :unmarkedOnly. */
    private static final String KEYS = """
            SELECT k.department_id, k.test_definition_id, k.day
              FROM (SELECT DISTINCT r.department_id, r.test_definition_id,
                           CAST(r.received_at AT TIME ZONE '%1$s' AS date) AS day
                      FROM result r
                     WHERE r.department_id = ANY(:allowed) AND r.received_at >= :fromInstant
                    UNION
                    SELECT d.department_id, d.test_definition_id, d.day
                      FROM daily_result_stats d
                     WHERE d.department_id = ANY(:allowed) AND d.day >= :fromDay) k
             WHERE k.day >= :fromDay
               AND NOT (:unmarkedOnly AND EXISTS (
                        SELECT 1 FROM rollup_build_progress m
                         WHERE m.department_id = k.department_id AND m.test_definition_id = k.test_definition_id
                           AND m.day = k.day AND m.department_id = ANY(:allowed)))
             ORDER BY k.day DESC, k.department_id, k.test_definition_id
            """.formatted(ZONE_ID);

    private static final String CLEAR_MARKERS = "DELETE FROM rollup_build_progress WHERE department_id = ANY(:allowed)";

    private static final String RAISE_VERSION = """
            INSERT INTO rollup_version (department_id, version, updated_at)
            SELECT :department, 1, now()
             WHERE CAST(:department AS uuid) = ANY(:allowed)
            ON CONFLICT (department_id) DO UPDATE SET version = rollup_version.version + 1,
                                                      updated_at = EXCLUDED.updated_at
            """;

    private static final String VERSIONS = """
            SELECT department_id, version FROM rollup_version
             WHERE department_id = ANY(:departments) AND department_id = ANY(:allowed)
            """;

    private static final String REGISTER_PROJECTION = """
            INSERT INTO projection_ack (event_id, department_id, completed_at)
            SELECT :event, :department, CAST(NULL AS timestamptz)
             WHERE CAST(:department AS uuid) = ANY(:allowed)
            ON CONFLICT (event_id) DO NOTHING
            """;

    /** Keeps the first completion time, so a replayed event changes nothing here. */
    private static final String COMPLETE_PROJECTION = """
            INSERT INTO projection_ack (event_id, department_id, completed_at)
            SELECT :event, :department, now()
             WHERE CAST(:department AS uuid) = ANY(:allowed)
            ON CONFLICT (event_id) DO UPDATE SET completed_at = coalesce(projection_ack.completed_at,
                                                                         EXCLUDED.completed_at)
             WHERE projection_ack.department_id = EXCLUDED.department_id
            """;

    private static final String FIND_PROJECTION = """
            SELECT department_id, completed_at IS NOT NULL AS completed FROM projection_ack
             WHERE event_id = :event AND department_id = ANY(:allowed)
            """;

    /** Before any possible result: the earliest key day used for "all keys". */
    private static final LocalDate BEGINNING = LocalDate.of(1900, 1, 1);

    private final JdbcClient jdbc;
    private final String lockTimeout;

    RollupJdbc(JdbcClient jdbc, RollupProperties properties) {
        this.jdbc = jdbc;
        this.lockTimeout = properties.lockTimeout().toMillis() + "ms";
    }

    /**
     * Takes the locks of one recompute, both transaction-scoped and held until the transaction ends: first the
     * invalidation lock in shared mode (recomputes of different keys do not block each other; see
     * {@link #clearMarkers()}), then the key's advisory lock (plan §2.2). Always in this order. Reads no rows.
     *
     * @throws RollupLockTimeoutException if either lock is not granted within the configured limit
     */
    void lock(RollupKey key) {
        requireTransaction();
        requireVisible(key);
        withBoundedLockWait(() -> {
            jdbc.sql(LOCK_SHARED).param("lockName", INVALIDATION_LOCK_NAME).query(rs -> {});
            jdbc.sql(LOCK).param("lockName", key.lockName()).query(rs -> {});
        });
    }

    /**
     * Runs {@code acquire} with {@code lock_timeout} set to the configured limit, then puts back the value the
     * transaction had, so later statements of a longer transaction (the seed's, for example) and any other lock they
     * take are unaffected. On a timeout the transaction is aborted and PostgreSQL discards the setting with it, so it
     * can never reach another statement or a pooled connection.
     */
    private void withBoundedLockWait(Runnable acquire) {
        String previous = jdbc.sql(CURRENT_LOCK_TIMEOUT).query(String.class).single();
        setLockTimeout(lockTimeout);
        try {
            acquire.run();
        } catch (DataAccessException failure) {
            if (isLockTimeout(failure)) {
                throw new RollupLockTimeoutException();
            }
            throw failure;
        }
        setLockTimeout(previous);
    }

    private void setLockTimeout(String value) {
        jdbc.sql(SET_LOCK_TIMEOUT).param("value", value).query(String.class).single();
    }

    private static boolean isLockTimeout(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && LOCK_NOT_AVAILABLE.equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Replaces every region row of {@code key} with a fresh aggregate of the raw results (call {@link #lock} first, so
     * the aggregate sees every result committed before the lock was granted).
     *
     * @return the number of region rows written (0 when the key has no results)
     */
    int replace(RollupKey key, PositivityRule rule) {
        requireTransaction();
        UUID[] allowed = requireVisible(key);
        jdbc.sql(DELETE_KEY)
                .param("department", key.departmentId())
                .param("allowed", allowed)
                .param("test", key.testDefinitionId())
                .param("day", key.day())
                .update();
        return jdbc.sql(INSERT_KEY)
                .param("department", key.departmentId())
                .param("allowed", allowed)
                .param("test", key.testDefinitionId())
                .param("day", key.day())
                .param("start", utc(key.start()))
                .param("end", utc(key.end()))
                .param("hasPositivity", rule.hasPositivity())
                .param("positive", rule.positiveValues().toArray(String[]::new))
                .param("excluded", rule.excludedFromDenominator().toArray(String[]::new))
                .update();
    }

    /** Records that {@code key} was recomputed in this transaction (insert or refresh its marker). */
    void markBuilt(RollupKey key) {
        requireTransaction();
        UUID[] allowed = requireVisible(key);
        jdbc.sql(MARK_BUILT)
                .param("department", key.departmentId())
                .param("allowed", allowed)
                .param("test", key.testDefinitionId())
                .param("day", key.day())
                .update();
    }

    /**
     * Raises the department's rollup version in this transaction (plan S2.4b). The row stays locked until the
     * transaction ends, and the wait for it is bounded like the wait for the advisory locks.
     *
     * @throws RollupLockTimeoutException if the row is not available within the configured limit
     */
    void raiseVersion(UUID departmentId) {
        requireTransaction();
        UUID[] allowed = requireVisible(departmentId);
        withBoundedLockWait(() -> jdbc.sql(RAISE_VERSION)
                .param("department", departmentId)
                .param("allowed", allowed)
                .update());
    }

    /** The committed rollup version of each visible department of {@code departments}; 0 when it has none yet. */
    Map<UUID, Long> versions(Set<UUID> departments) {
        requireTransaction();
        AccessContext context = AccessContextHolder.require();
        Map<UUID, Long> versions = new HashMap<>();
        for (UUID department : departments) {
            requireVisible(department);
            versions.put(department, 0L);
        }
        jdbc.sql(VERSIONS)
                .param("departments", departments.toArray(UUID[]::new))
                .param("allowed", allowed(context))
                .query(rs -> {
                    versions.put(rs.getObject("department_id", UUID.class), rs.getLong("version"));
                });
        return Map.copyOf(versions);
    }

    /** Records a saved result's event as pending, in the transaction that saves the result. */
    void registerProjection(UUID eventId, UUID departmentId) {
        requireTransaction();
        UUID[] allowed = requireVisible(departmentId);
        jdbc.sql(REGISTER_PROJECTION)
                .param("event", eventId)
                .param("department", departmentId)
                .param("allowed", allowed)
                .update();
    }

    /** Marks a saved result's event done, in the transaction of the recompute that includes the result. */
    void completeProjection(UUID eventId, UUID departmentId) {
        requireTransaction();
        UUID[] allowed = requireVisible(departmentId);
        jdbc.sql(COMPLETE_PROJECTION)
                .param("event", eventId)
                .param("department", departmentId)
                .param("allowed", allowed)
                .update();
    }

    /** The event's confirmation row, if it belongs to a department the current scope can see. */
    Optional<Projection> findProjection(UUID eventId) {
        requireTransaction();
        return jdbc.sql(FIND_PROJECTION)
                .param("event", eventId)
                .param("allowed", allowed(AccessContextHolder.require()))
                .query((rs, row) ->
                        new Projection(rs.getObject("department_id", UUID.class), rs.getBoolean("completed")))
                .optional();
    }

    /**
     * One saved result's confirmation.
     *
     * @param completed true once the rollups include the result
     */
    record Projection(UUID departmentId, boolean completed) {}

    /**
     * Every key that has raw results or rollup rows but no progress marker, newest day first (system scope only).
     */
    List<RollupKey> pendingKeys() {
        return keys(BEGINNING, true);
    }

    /** Every key on or after {@code from} that has raw results or rollup rows, marked or not (system scope only). */
    List<RollupKey> keysFrom(LocalDate from) {
        return keys(from, false);
    }

    /**
     * Deletes every progress marker, so the next build recomputes every key (system scope only).
     *
     * <p>Takes the invalidation lock exclusively first and holds it until this transaction ends, so no marker can
     * outlive the invalidation. A recompute holds the lock in shared mode from before it reads the raw results until it
     * commits its marker, which leaves two cases. A recompute that started earlier has committed before the lock is
     * granted, so the delete (a new statement, with a new snapshot under READ COMMITTED) sees its marker and removes
     * it. A recompute that starts later waits until this transaction has ended, so it reads the data this transaction
     * wrote, and its marker is true.
     *
     * @throws RollupLockTimeoutException if the lock is not granted within the configured limit
     */
    int clearMarkers() {
        requireTransaction();
        UUID[] allowed = requireSystemScope();
        withBoundedLockWait(
                () -> jdbc.sql(LOCK).param("lockName", INVALIDATION_LOCK_NAME).query(rs -> {}));
        return jdbc.sql(CLEAR_MARKERS).param("allowed", allowed).update();
    }

    private List<RollupKey> keys(LocalDate from, boolean unmarkedOnly) {
        requireTransaction();
        UUID[] allowed = requireSystemScope();
        return jdbc.sql(KEYS)
                .param("allowed", allowed)
                .param("fromDay", from)
                .param("fromInstant", utc(from.atStartOfDay(RollupKey.ZONE).toInstant()))
                .param("unmarkedOnly", unmarkedOnly)
                .query(RollupJdbc::key)
                .list();
    }

    private static RollupKey key(ResultSet rs, int row) throws SQLException {
        return new RollupKey(
                rs.getObject("department_id", UUID.class),
                rs.getObject("test_definition_id", UUID.class),
                rs.getObject("day", LocalDate.class));
    }

    /** The departments the current scope may see, refusing a key of any other department. */
    private UUID[] requireVisible(RollupKey key) {
        return requireVisible(key.departmentId());
    }

    /** The departments the current scope may see, refusing any other department. */
    private UUID[] requireVisible(UUID departmentId) {
        AccessContext context = AccessContextHolder.require();
        if (!context.canSeeDepartment(departmentId)) {
            throw new AccessDeniedException("Not permitted in this department.");
        }
        return allowed(context);
    }

    private UUID[] requireSystemScope() {
        AccessContext context = AccessContextHolder.require();
        if (!(context.scope() instanceof ExecutionScope.SystemScope)) {
            throw new IllegalStateException("Rollup builds run only in a system scope.");
        }
        return allowed(context);
    }

    /**
     * The scope's departments: every department (reference data, not department-owned) only for scopes that cover
     * restricted, sealed and unknown departments too ({@link AccessContext#allDepartments()}: a system scope only,
     * main-application plan M3.6); the explicit allowed list otherwise, the Director's and the Admin's included.
     */
    private UUID[] allowed(AccessContext context) {
        if (context.allDepartments()) {
            return jdbc.sql("SELECT id FROM department")
                    .query(UUID.class)
                    .list()
                    .toArray(UUID[]::new);
        }
        return context.departmentIds().toArray(UUID[]::new);
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Rollup SQL runs only inside a transaction.");
        }
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
