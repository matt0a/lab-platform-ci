package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The SQL of the {@code results.*} metrics (plan S2.5): sums of the daily rollups ({@code daily_result_stats}) and the
 * turnaround time percentiles over the raw results ({@code percentile_cont}, which needs the individual durations).
 * Allow-listed for native SQL in {@code DataAccessArchitectureTest}.
 *
 * <p><b>Scoping.</b> Native SQL is not covered by the department filter, so every statement carries
 * {@code department_id = ANY(:allowed)}, where {@code allowed} comes from the current access scope, in addition to the
 * requested department; a department the scope cannot see is refused before any SQL runs. Fails closed without a scope
 * or outside a transaction.
 *
 * <p><b>What is returned.</b> Counts, sums and percentiles per group only: no patient code, accession number or row id
 * leaves a statement. Groups are keyed by fixed SQL expressions chosen by {@link Grouping} (never by request text).
 */
@Component
class ResultMetricsJdbc {

    /** The time zone of days and weeks, as SQL text. */
    static final String ZONE_ID = RollupJdbc.ZONE_ID;

    /** Group key over {@code daily_result_stats d}, as text. */
    private static final Map<Grouping, String> ROLLUP_KEYS = keys(
            "CAST(d.day AS text)",
            "CAST(CAST(date_trunc('week', CAST(d.day AS timestamp)) AS date) AS text)",
            "CAST(d.region AS text)",
            "CAST(d.test_definition_id AS text)");

    /** Group key over {@code result r} and its patient {@code p}, as text. */
    private static final Map<Grouping, String> RAW_KEYS = keys(
            "CAST(CAST(r.received_at AT TIME ZONE '" + ZONE_ID + "' AS date) AS text)",
            "CAST(CAST(date_trunc('week', r.received_at AT TIME ZONE '" + ZONE_ID + "') AS date) AS text)",
            "CAST(p.region AS text)",
            "CAST(r.test_definition_id AS text)");

    /** The key of the single group without a grouping. */
    static final String ALL = "all";

    /** {@link #ALL} as an SQL group key. */
    static final String ALL_KEY = "CAST('all' AS text)";

    private static final String ROLLUP_SUMS = """
            SELECT %s AS bucket,
                   CAST(sum(d.total_count) AS bigint) AS total,
                   CAST(sum(d.eligible_count) AS bigint) AS eligible,
                   CAST(sum(d.positive_count) AS bigint) AS positive,
                   CAST(sum(d.abnormal_count) AS bigint) AS abnormal
              FROM daily_result_stats d
             WHERE d.department_id = :department AND d.department_id = ANY(:allowed)
               AND d.test_definition_id = ANY(:tests)
               AND d.day >= :firstDay AND d.day <= :lastDay
             GROUP BY 1
            """;

    /**
     * Durations in minutes as {@code double precision}, the type of PostgreSQL's {@code percentile_cont} (so Java's
     * {@code Percentiles.cont} gives the same value). A result counts in the period of its {@code received_at}, like
     * the rollups. Unreleased results and negative durations (impossible under {@code result_released_after_received_check},
     * counted anyway) are left out of the percentile and counted.
     */
    private static final String TURNAROUND = """
            SELECT %s AS bucket,
                   count(*) FILTER (WHERE r.released_at IS NULL) AS unreleased,
                   count(*) FILTER (WHERE r.released_at < r.received_at) AS negative,
                   count(*) FILTER (WHERE r.released_at >= r.received_at) AS n,
                   percentile_cont(CAST(:fraction AS double precision)) WITHIN GROUP (
                       ORDER BY CAST(extract(epoch FROM r.released_at - r.received_at) AS double precision) / 60)
                       FILTER (WHERE r.released_at >= r.received_at) AS minutes
              FROM result r
              JOIN sample s ON s.id = r.sample_id AND s.department_id = r.department_id
              JOIN patient p ON p.id = s.patient_id
             WHERE r.department_id = :department AND r.department_id = ANY(:allowed)
               AND s.department_id = ANY(:allowed)
               AND r.test_definition_id = ANY(:tests)
               AND r.received_at >= :from AND r.received_at < :to
             GROUP BY 1
            """;

    /**
     * The first Guyana day with a stored result (plan S2.16, {@code dataFrom}): the bucket of the volume series, so the
     * charts and the tiles agree on where the data starts. One lookup per test (S2.16 review): the first row of the
     * primary key {@code (department_id, test_definition_id, day, region)} for that department and test, in day order,
     * so it reads one index entry per test instead of every rollup row of the selected tests.
     */
    private static final String FIRST_DAY = """
            SELECT min(f.day) AS first_day
              FROM unnest(CAST(:tests AS uuid[])) AS t(test_definition_id)
             CROSS JOIN LATERAL (
                   SELECT d.day
                     FROM daily_result_stats d
                    WHERE d.department_id = :department AND d.department_id = ANY(:allowed)
                      AND d.test_definition_id = t.test_definition_id
                    ORDER BY d.day
                    LIMIT 1) f
            """;

    private final JdbcClient jdbc;

    ResultMetricsJdbc(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The first Guyana day of receipt with a stored result of the department's {@code tests}, from the rollups; null
     * when there is none (plan S2.16).
     */
    LocalDate firstDay(UUID department, Collection<UUID> tests) {
        UUID[] allowed = requireVisible(department);
        return jdbc.sql(FIRST_DAY)
                .param("department", department)
                .param("allowed", allowed)
                .param("tests", tests.toArray(UUID[]::new))
                .query((rs, row) -> rs.getObject("first_day", LocalDate.class))
                .list()
                .getFirst(); // min() over no rows is one row holding null
    }

    /**
     * Rollup sums of the department's {@code tests} over the Guyana days {@code firstDay}–{@code lastDay}, per group
     * ({@link #ALL} without a grouping). Groups without rows are absent.
     */
    Map<String, RollupSums> rollupSums(
            UUID department, Collection<UUID> tests, LocalDate firstDay, LocalDate lastDay, Grouping grouping) {
        UUID[] allowed = requireVisible(department);
        Map<String, RollupSums> sums = new LinkedHashMap<>();
        jdbc.sql(ROLLUP_SUMS.formatted(key(ROLLUP_KEYS, grouping)))
                .param("department", department)
                .param("allowed", allowed)
                .param("tests", tests.toArray(UUID[]::new))
                .param("firstDay", firstDay)
                .param("lastDay", lastDay)
                .query(rs -> {
                    sums.put(
                            rs.getString("bucket"),
                            new RollupSums(
                                    rs.getLong("total"),
                                    rs.getLong("eligible"),
                                    rs.getLong("positive"),
                                    rs.getLong("abnormal")));
                });
        return sums;
    }

    /**
     * The {@code fraction} percentile of the turnaround times of the department's {@code tests} received in
     * {@code [from, to)}, per group ({@link #ALL} without a grouping). Groups without results are absent.
     */
    Map<String, Turnaround> turnaround(
            UUID department, Collection<UUID> tests, Instant from, Instant to, Grouping grouping, double fraction) {
        UUID[] allowed = requireVisible(department);
        Map<String, Turnaround> rows = new LinkedHashMap<>();
        jdbc.sql(TURNAROUND.formatted(key(RAW_KEYS, grouping)))
                .param("department", department)
                .param("allowed", allowed)
                .param("tests", tests.toArray(UUID[]::new))
                .param("from", utc(from))
                .param("to", utc(to))
                .param("fraction", fraction)
                .query(rs -> {
                    double value = rs.getDouble("minutes");
                    Double minutes = rs.wasNull() ? null : value;
                    rows.put(
                            rs.getString("bucket"),
                            new Turnaround(rs.getLong("n"), minutes, rs.getLong("unreleased"), rs.getLong("negative")));
                });
        return rows;
    }

    /**
     * Rollup sums of one group.
     *
     * @param total results (volume)
     * @param eligible results whose interpretation counts for positivity
     * @param positive positive results
     * @param abnormal results with at least one flag
     */
    record RollupSums(long total, long eligible, long positive, long abnormal) {

        static final RollupSums NONE = new RollupSums(0, 0, 0, 0);

        RollupSums plus(RollupSums other) {
            return new RollupSums(
                    total + other.total,
                    eligible + other.eligible,
                    positive + other.positive,
                    abnormal + other.abnormal);
        }
    }

    /**
     * Turnaround times of one group.
     *
     * @param n released results with a non-negative duration
     * @param minutes the percentile, null when n = 0
     */
    record Turnaround(long n, Double minutes, long unreleased, long negative) {

        static final Turnaround NONE = new Turnaround(0, null, 0, 0);
    }

    private static String key(Map<Grouping, String> keys, Grouping grouping) {
        return grouping == null ? ALL_KEY : keys.get(grouping);
    }

    private static Map<Grouping, String> keys(String day, String week, String region, String test) {
        Map<Grouping, String> keys = new EnumMap<>(Grouping.class);
        keys.put(Grouping.DAY, day);
        keys.put(Grouping.WEEK, week);
        keys.put(Grouping.REGION, region);
        keys.put(Grouping.TEST, test);
        return Map.copyOf(keys);
    }

    /** The departments the current scope may see, refusing any other department; inside a transaction only. */
    private UUID[] requireVisible(UUID department) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Metric SQL runs only inside a transaction.");
        }
        AccessContext context = AccessContextHolder.require();
        if (!context.canSeeDepartment(department)) {
            throw new AccessDeniedException("Not permitted in this department.");
        }
        return allowed(jdbc, context);
    }

    /**
     * The scope's departments: every department (reference data) only for scopes that cover restricted and unknown
     * departments too ({@link AccessContext#allDepartments()}: a system scope only, main-application plan M3.6); the
     * explicit allowed list for every other scope, the Director and the Admin included.
     */
    static UUID[] allowed(JdbcClient jdbc, AccessContext context) {
        if (context.allDepartments()) {
            return jdbc.sql("SELECT id FROM department")
                    .query(UUID.class)
                    .list()
                    .toArray(UUID[]::new);
        }
        return context.departmentIds().toArray(UUID[]::new);
    }

    static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
