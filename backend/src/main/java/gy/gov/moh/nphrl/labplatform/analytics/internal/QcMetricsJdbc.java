package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparingException;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The SQL of the {@code qc.*} metrics (plan S2.5): QC runs by status and review state, rule violations, and the values
 * of each numeric QC lot for its precision; plus the latest flagged reading of a period for the Director hub (S2.10a).
 * Read-only, outside the QC module's write path, so it follows the QC readiness contract: every method first calls
 * {@link QcReadiness#requireReady()} (503 "QC results are being prepared" while stored readings may be unevaluated), and
 * the status, violation and latest-violation statements also count, in the same statement
 * (one snapshot), the readings they cover that have no evaluation yet; a non-zero count is answered the same way, so an
 * unevaluated run is never reported as accepted. The precision statement, which leaves out rejected runs (S2.5b), counts
 * the unevaluated readings of its tests' whole history instead, since any of them can change which runs are rejected.
 * Never cached (D29). Allow-listed for native SQL in
 * {@code DataAccessArchitectureTest}.
 *
 * <p><b>Scoping.</b> Every table in every statement carries {@code department_id = ANY(:allowed)} from the current
 * access scope, in addition to the requested department; a department the scope cannot see is refused before any SQL
 * runs. Fails closed without a scope or outside a transaction.
 *
 * <p><b>What is returned.</b> Counts per group, lot numbers, targets and control values: QC material, never patient
 * data. A period is the runs' {@code run_at} in {@code [from, to)}; a run counts only with at least one reading.
 */
@Component
class QcMetricsJdbc {

    /**
     * The Westgard rules, the kit-control mismatch and the kit limit, in display order (the {@code qc_measurement}
     * CHECK, V5, V31).
     */
    static final List<String> RULES =
            List.of("1-2s", "1-3s", "2-2s", "R-4s", "4-1s", "10x", "KIT_CONTROL_MISMATCH", "KIT_LIMIT");

    /** The warning rule; every other code rejects the run. */
    static final String WARNING_RULE = "1-2s";

    private static final String ZONE_ID = RollupJdbc.ZONE_ID;

    /** Group key over {@code qc_run q}, as text. */
    private static final Map<Grouping, String> KEYS;

    static {
        Map<Grouping, String> keys = new EnumMap<>(Grouping.class);
        keys.put(Grouping.DAY, "CAST(CAST(q.run_at AT TIME ZONE '" + ZONE_ID + "' AS date) AS text)");
        keys.put(
                Grouping.WEEK,
                "CAST(CAST(date_trunc('week', q.run_at AT TIME ZONE '" + ZONE_ID + "') AS date) AS text)");
        keys.put(Grouping.TEST, "CAST(q.test_definition_id AS text)");
        KEYS = Map.copyOf(keys);
    }

    /** The runs of the period with their readings, one row per run (grouped by the run's primary key). */
    private static final String RUN_STATUS = """
            WITH runs AS (
                SELECT %s AS bucket, q.status, q.review_state,
                       count(*) FILTER (WHERE m.evaluated_at IS NULL) AS unevaluated
                  FROM qc_run q
                  JOIN qc_measurement m ON m.qc_run_id = q.id AND m.department_id = q.department_id
                 WHERE q.department_id = :department AND q.department_id = ANY(:allowed)
                   AND m.department_id = ANY(:allowed)
                   AND q.test_definition_id = ANY(:tests)
                   AND q.run_at >= :from AND q.run_at < :to
                 GROUP BY q.id)
            SELECT bucket,
                   count(*) AS runs,
                   count(*) FILTER (WHERE status = 'ACCEPTED') AS accepted,
                   count(*) FILTER (WHERE status = 'WARNING') AS warning,
                   count(*) FILTER (WHERE status = 'REJECTED') AS rejected,
                   count(*) FILTER (WHERE review_state = 'OPEN') AS review_open,
                   count(*) FILTER (WHERE review_state = 'CLOSED') AS review_closed,
                   CAST(sum(unevaluated) AS bigint) AS unevaluated
              FROM runs
             GROUP BY bucket
            """;

    /**
     * One row per (group, kind): {@code readings}, {@code flagged}, {@code rule:<code>}, plus one {@code unevaluated}
     * row for the whole period. One statement, so the counts and the evaluation check share one snapshot.
     */
    private static final String VIOLATIONS = """
            WITH readings AS (
                SELECT %s AS bucket, m.violations, m.evaluated_at
                  FROM qc_measurement m
                  JOIN qc_run q ON q.id = m.qc_run_id AND q.department_id = m.department_id
                 WHERE q.department_id = :department AND q.department_id = ANY(:allowed)
                   AND m.department_id = ANY(:allowed)
                   AND q.test_definition_id = ANY(:tests)
                   AND q.run_at >= :from AND q.run_at < :to)
            SELECT bucket, 'readings' AS kind, count(*) AS n FROM readings GROUP BY bucket
            UNION ALL
            SELECT bucket, 'flagged', count(*) FROM readings WHERE cardinality(violations) > 0 GROUP BY bucket
            UNION ALL
            SELECT bucket, 'rule:' || rule, count(*) FROM readings, unnest(violations) AS rule GROUP BY bucket, rule
            UNION ALL
            SELECT NULL, 'unevaluated', count(*) FROM readings WHERE evaluated_at IS NULL
            """;

    /**
     * The latest flagged reading of the period ({@code measured_at}, then {@code id}, as QC sequences are ordered) as a
     * {@code last} row, plus one {@code unevaluated} row for the whole period. One statement, so the reading and the
     * evaluation check share one snapshot.
     */
    private static final String LAST_VIOLATION = """
            WITH readings AS (
                SELECT m.id, m.test_definition_id, m.measured_at, m.violations, m.evaluated_at, l.level, l.control_name
                  FROM qc_measurement m
                  JOIN qc_run q ON q.id = m.qc_run_id AND q.department_id = m.department_id
                  JOIN qc_lot l ON l.id = m.qc_lot_id AND l.department_id = m.department_id
                 WHERE q.department_id = :department AND q.department_id = ANY(:allowed)
                   AND m.department_id = ANY(:allowed) AND l.department_id = ANY(:allowed)
                   AND q.test_definition_id = ANY(:tests)
                   AND q.run_at >= :from AND q.run_at < :to),
            last AS (
                SELECT test_definition_id, measured_at, violations, level, control_name
                  FROM readings
                 WHERE cardinality(violations) > 0
                 ORDER BY measured_at DESC, id DESC
                 LIMIT 1)
            SELECT 'last' AS kind, test_definition_id, measured_at, violations, level, control_name, 0 AS n FROM last
            UNION ALL
            SELECT 'unevaluated', NULL, NULL, NULL, NULL, NULL, count(*) FROM readings WHERE evaluated_at IS NULL
            """;

    /**
     * Every numeric lot of the tests (or the requested ones) with each of its values in the period (if any) and whether
     * the value's run is REJECTED (its derived status, plan S2.5b), plus, on every row, the number of unevaluated
     * readings of the selected lots' tests: all of their readings, every lot, level and time, because an unevaluated
     * reading anywhere in a test's history can change the status of a run in the period. One statement, so the
     * statuses and that check share one snapshot.
     */
    private static final String PRECISION = """
            WITH lots AS (
                SELECT l.id, l.test_definition_id, l.level, l.lot_no, l.target_mean, l.target_sd, l.valid_from,
                       l.valid_to, l.department_id
                  FROM qc_lot l
                 WHERE l.department_id = :department AND l.department_id = ANY(:allowed)
                   AND l.test_definition_id = ANY(:tests)
                   AND l.control_type = 'NUMERIC'
                   AND (:allLots OR l.id = ANY(:lots))),
            unevaluated AS (
                SELECT count(*) AS n
                  FROM qc_measurement m
                 WHERE m.department_id = :department AND m.department_id = ANY(:allowed)
                   AND m.test_definition_id IN (SELECT test_definition_id FROM lots)
                   AND m.evaluated_at IS NULL)
            SELECT l.id, l.test_definition_id, l.level, l.lot_no, l.target_mean, l.target_sd, l.valid_from,
                   l.valid_to, v.value_numeric, v.rejected, u.n AS unevaluated
              FROM lots l
              CROSS JOIN unevaluated u
              LEFT JOIN LATERAL (
                   SELECT m.value_numeric, q.status = 'REJECTED' AS rejected
                     FROM qc_measurement m
                     JOIN qc_run q ON q.id = m.qc_run_id AND q.department_id = m.department_id
                    WHERE m.qc_lot_id = l.id AND m.department_id = l.department_id
                      AND m.department_id = ANY(:allowed) AND q.department_id = ANY(:allowed)
                      AND q.run_at >= :from AND q.run_at < :to) v ON true
             ORDER BY l.test_definition_id, l.level, l.valid_from, l.id
            """;

    private static final String NUMERIC_LOT = """
            SELECT l.id FROM qc_lot l
             WHERE l.id = :lot AND l.department_id = :department AND l.department_id = ANY(:allowed)
               AND l.test_definition_id = ANY(:tests) AND l.control_type = 'NUMERIC'
            """;

    private final JdbcClient jdbc;
    private final QcReadiness readiness;

    QcMetricsJdbc(JdbcClient jdbc, QcReadiness readiness) {
        this.jdbc = jdbc;
        this.readiness = readiness;
    }

    /**
     * Runs of the department's {@code tests} in {@code [from, to)} by status and review state, per group
     * ({@link ResultMetricsJdbc#ALL} without a grouping). Groups without runs are absent.
     *
     * @throws QcPreparingException while QC is not ready, or if any covered reading is unevaluated
     */
    Map<String, RunCounts> runStatus(
            UUID department, Collection<UUID> tests, Instant from, Instant to, Grouping grouping) {
        UUID[] allowed = requireReadable(department);
        Map<String, RunCounts> counts = new LinkedHashMap<>();
        long[] unevaluated = {0};
        jdbc.sql(RUN_STATUS.formatted(key(grouping)))
                .param("department", department)
                .param("allowed", allowed)
                .param("tests", tests.toArray(UUID[]::new))
                .param("from", utc(from))
                .param("to", utc(to))
                .query(rs -> {
                    unevaluated[0] += rs.getLong("unevaluated");
                    counts.put(
                            rs.getString("bucket"),
                            new RunCounts(
                                    rs.getLong("runs"),
                                    rs.getLong("accepted"),
                                    rs.getLong("warning"),
                                    rs.getLong("rejected"),
                                    rs.getLong("review_open"),
                                    rs.getLong("review_closed")));
                });
        requireEvaluated(unevaluated[0]);
        return counts;
    }

    /**
     * Readings of the department's {@code tests} in {@code [from, to)} and their violations, per group. Groups without
     * readings are absent.
     *
     * @throws QcPreparingException while QC is not ready, or if any covered reading is unevaluated
     */
    Map<String, ViolationCounts> violations(
            UUID department, Collection<UUID> tests, Instant from, Instant to, Grouping grouping) {
        UUID[] allowed = requireReadable(department);
        Map<String, ViolationCounts> counts = new LinkedHashMap<>();
        long[] unevaluated = {0};
        jdbc.sql(VIOLATIONS.formatted(key(grouping)))
                .param("department", department)
                .param("allowed", allowed)
                .param("tests", tests.toArray(UUID[]::new))
                .param("from", utc(from))
                .param("to", utc(to))
                .query(rs -> {
                    String kind = rs.getString("kind");
                    long n = rs.getLong("n");
                    if (kind.equals("unevaluated")) {
                        unevaluated[0] += n;
                        return;
                    }
                    counts.computeIfAbsent(rs.getString("bucket"), bucket -> new ViolationCounts())
                            .add(kind, n);
                });
        requireEvaluated(unevaluated[0]);
        return counts;
    }

    /**
     * The latest reading of the department's {@code tests} in {@code [from, to)} (by its run's time) that violates a
     * rule, by {@code (measured_at, id)}; empty when none does.
     *
     * @throws QcPreparingException while QC is not ready, or if any covered reading is unevaluated
     */
    Optional<FlaggedReading> lastViolation(UUID department, Collection<UUID> tests, Instant from, Instant to) {
        UUID[] allowed = requireReadable(department);
        List<FlaggedReading> last = new ArrayList<>(1);
        long[] unevaluated = {0};
        jdbc.sql(LAST_VIOLATION)
                .param("department", department)
                .param("allowed", allowed)
                .param("tests", tests.toArray(UUID[]::new))
                .param("from", utc(from))
                .param("to", utc(to))
                .query(rs -> {
                    if (rs.getString("kind").equals("unevaluated")) {
                        unevaluated[0] += rs.getLong("n");
                        return;
                    }
                    int level = rs.getInt("level");
                    Integer controlLevel = rs.wasNull() ? null : level;
                    String[] codes = (String[]) rs.getArray("violations").getArray();
                    last.add(new FlaggedReading(
                            rs.getObject("test_definition_id", UUID.class),
                            controlLevel,
                            rs.getString("control_name"),
                            RULES.stream().filter(List.of(codes)::contains).toList(),
                            rs.getObject("measured_at", OffsetDateTime.class).toInstant()));
                });
        requireEvaluated(unevaluated[0]);
        return last.stream().findFirst();
    }

    /**
     * A QC reading with at least one rule violation.
     *
     * @param level control level of a numeric control, or null for a kit control
     * @param controlName name of a kit control, or null for a numeric control
     * @param rules the violated rules, in the order of {@link #RULES}
     */
    record FlaggedReading(
            UUID testDefinitionId, Integer level, String controlName, List<String> rules, Instant measuredAt) {}

    /**
     * Every numeric lot of the department's {@code tests} (only {@code lots} unless {@code allLots}), each with its
     * values in {@code [from, to)} split by its run's derived status (plan S2.5b, D47: the values of REJECTED runs
     * apart, whole runs), ordered by test, level and when the lot came into use.
     *
     * <p>The split is only returned when the same statement found every reading of the selected lots' tests evaluated
     * (the whole test, any lot, level or time, not only the period's readings of these lots): otherwise a run's stored
     * status could still change when the pending evaluation commits, so the answer is 503. The post-evaluation version
     * of {@code QcSnapshotGuard} (S2.6b) is not needed here: post-evaluation hooks change review states only, and the
     * split does not depend on them (a closed review does not bring a rejected run back).
     *
     * @throws QcPreparingException while QC is not ready, or if any reading of the selected lots' tests is unevaluated
     */
    List<LotValues> lotValues(
            UUID department, Collection<UUID> tests, boolean allLots, Collection<UUID> lots, Instant from, Instant to) {
        UUID[] allowed = requireReadable(department);
        Map<UUID, LotValues> byLot = new LinkedHashMap<>();
        long[] unevaluated = {0};
        jdbc.sql(PRECISION)
                .param("department", department)
                .param("allowed", allowed)
                .param("tests", tests.toArray(UUID[]::new))
                .param("allLots", allLots)
                .param("lots", lots.toArray(UUID[]::new))
                .param("from", utc(from))
                .param("to", utc(to))
                .query(rs -> {
                    // The same count on every row: one value for the statement's snapshot.
                    unevaluated[0] = rs.getLong("unevaluated");
                    LotValues lot = byLot.computeIfAbsent(rs.getObject("id", UUID.class), id -> lot(rs));
                    BigDecimal value = rs.getBigDecimal("value_numeric");
                    if (value == null) {
                        return;
                    }
                    if (rs.getBoolean("rejected")) {
                        lot.rejectedValues().add(value);
                    } else {
                        lot.values().add(value);
                    }
                });
        requireEvaluated(unevaluated[0]);
        return List.copyOf(byLot.values());
    }

    /**
     * Whether {@code lot} is a numeric QC lot of the department's {@code tests} that the scope can see.
     *
     * @throws QcPreparingException while QC is not ready
     */
    boolean isNumericLot(UUID department, Collection<UUID> tests, UUID lot) {
        UUID[] allowed = requireReadable(department);
        return jdbc.sql(NUMERIC_LOT)
                .param("lot", lot)
                .param("department", department)
                .param("allowed", allowed)
                .param("tests", tests.toArray(UUID[]::new))
                .query(UUID.class)
                .optional()
                .isPresent();
    }

    /**
     * Run counts of one group.
     *
     * @param runs runs with at least one reading
     */
    record RunCounts(long runs, long accepted, long warning, long rejected, long reviewOpen, long reviewClosed) {}

    /** Reading and violation counts of one group, by kind ({@code readings}, {@code flagged}, {@code rule:<code>}). */
    static final class ViolationCounts {

        private final Map<String, Long> counts = new LinkedHashMap<>();

        void add(String kind, long n) {
            counts.merge(kind, n, Long::sum);
        }

        long readings() {
            return counts.getOrDefault("readings", 0L);
        }

        long flagged() {
            return counts.getOrDefault("flagged", 0L);
        }

        long rule(String code) {
            return counts.getOrDefault("rule:" + code, 0L);
        }
    }

    /**
     * One numeric lot and its values in the period.
     *
     * @param values the values of readings whose run is not REJECTED, in no particular order (mutable while the rows
     *     are read)
     * @param rejectedValues the values of readings whose run is REJECTED, left out of the statistics (D47; mutable
     *     while the rows are read)
     */
    record LotValues(
            UUID lotId,
            UUID testDefinitionId,
            int level,
            String lotNo,
            BigDecimal targetMean,
            BigDecimal targetSd,
            Instant validFrom,
            Instant validTo,
            List<BigDecimal> values,
            List<BigDecimal> rejectedValues) {

        /** Whether the lot has any reading in the period, kept or left out. */
        boolean hasReadings() {
            return !values.isEmpty() || !rejectedValues.isEmpty();
        }
    }

    private static LotValues lot(ResultSet rs) {
        try {
            OffsetDateTime validTo = rs.getObject("valid_to", OffsetDateTime.class);
            return new LotValues(
                    rs.getObject("id", UUID.class),
                    rs.getObject("test_definition_id", UUID.class),
                    rs.getInt("level"),
                    rs.getString("lot_no"),
                    rs.getBigDecimal("target_mean"),
                    rs.getBigDecimal("target_sd"),
                    rs.getObject("valid_from", OffsetDateTime.class).toInstant(),
                    validTo == null ? null : validTo.toInstant(),
                    new ArrayList<>(),
                    new ArrayList<>());
        } catch (SQLException e) {
            throw new IllegalStateException("Could not read a QC lot row.", e);
        }
    }

    private static String key(Grouping grouping) {
        if (grouping == null) {
            return ResultMetricsJdbc.ALL_KEY;
        }
        return Optional.ofNullable(KEYS.get(grouping))
                .orElseThrow(() -> new IllegalArgumentException("QC metrics are not grouped by region."));
    }

    /** Any covered reading without an evaluation: the figures could show an unevaluated run as a pass. */
    private static void requireEvaluated(long unevaluated) {
        if (unevaluated > 0) {
            throw new QcPreparingException(QcReadiness.RETRY_AFTER);
        }
    }

    /** QC ready, inside a transaction, and a department the current scope may see; returns the scope's departments. */
    private UUID[] requireReadable(UUID department) {
        readiness.requireReady();
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Metric SQL runs only inside a transaction.");
        }
        AccessContext context = AccessContextHolder.require();
        if (!context.canSeeDepartment(department)) {
            throw new AccessDeniedException("Not permitted in this department.");
        }
        return ResultMetricsJdbc.allowed(jdbc, context);
    }

    private static OffsetDateTime utc(Instant instant) {
        return ResultMetricsJdbc.utc(instant);
    }
}
