package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrFigures.AntibiogramRow;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrFigures.CultureRow;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrFigures.IsolateRow;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrFigures.OrganismIsolateRow;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The SQL of the {@code amr.*} metrics (plan S3b.7): Microbiology cultures and their first isolates, aggregated from the
 * raw {@code result}, {@code sample} and {@code result_isolate} rows on every request (never cached, like the QC
 * metrics, D29). Allow-listed for native SQL in {@code DataAccessArchitectureTest}.
 *
 * <p><b>Scoping.</b> Native SQL is not covered by the department filter, so every department-owned table in every
 * statement carries {@code department_id = ANY(:allowed)}, where {@code allowed} is the current scope's explicit list
 * (every department only for a scope that covers restricted ones too, the Director; never for the Admin, S3b.1), in
 * addition to the requested department; a department the scope cannot see is refused before any SQL runs. Fails closed
 * without a scope, outside a transaction, or in a transaction weaker than REPEATABLE READ (the figures of one request
 * come from one snapshot, so they are current after a save and consistent with each other).
 *
 * <p><b>What is returned.</b> Counts per (month, facility code, specimen group, category) and per (month, facility
 * code, form version, organism, screen, phenotype set) only, and for {@code amr.organisms} (S3b.15) per (month,
 * facility code, form version, organism, specimen group) with four first-isolate counts. The patient key is used inside
 * the first-isolate statements to deduplicate and never leaves them; no patient code, accession number or row id is
 * selected. Months are Guyana calendar months of the sample's {@code received_at} (the result's copy of it), fixed SQL
 * text.
 *
 * <p>For {@code amr.antibiogram} (S3b.13): per (form version, organism, specimen group) the first isolates and per
 * (form version, organism, specimen group, antibiotic) the S, I and R counts of their susceptibility results
 * ({@code result_isolate_susceptibility}, scoped like every other department-owned table); the isolate id is used
 * inside that statement only and never selected.
 */
@Component
class AmrMetricsJdbc {

    private static final String ZONE_ID = RollupJdbc.ZONE_ID;

    /** The facility parameter when no facility is filtered (never a facility id: ids are UUIDv7). */
    private static final UUID NO_FILTER = new UUID(0, 0);

    /** The specimen group: blood, urine, or other (every other specimen, plan S3b.4). */
    private static final String SPECIMEN_GROUP = """
            CASE r.attributes ->> 'specimen' WHEN 'BLOOD' THEN 'BLOOD' WHEN 'URINE' THEN 'URINE' ELSE 'OTHER' END""";

    /** Cultures of the period, of one facility or all, per (month, facility, specimen group, category). */
    private static final String CULTURES = """
            SELECT to_char(r.received_at AT TIME ZONE '%1$s', 'YYYY-MM') AS month,
                   f.code AS facility,
                   %2$s AS specimen,
                   r.interpretation AS category,
                   count(*) AS n
              FROM result r
              JOIN sample s ON s.id = r.sample_id AND s.department_id = r.department_id
              LEFT JOIN facility f ON f.id = s.facility_id
             WHERE r.department_id = :department AND r.department_id = ANY(:allowed)
               AND s.department_id = ANY(:allowed)
               AND r.test_definition_id = ANY(:tests)
               AND r.received_at >= :from AND r.received_at < :to
               AND (:allFacilities OR s.facility_id = :facility)
             GROUP BY 1, 2, 3, 4
            """.formatted(ZONE_ID, SPECIMEN_GROUP);

    /**
     * The first isolates of the period (plan, "First isolate"): over every isolate of the period and every facility,
     * per (patient, organism), the one whose sample was received first, then the lowest result id, then the lowest
     * position; only then filtered by facility and counted per (month, facility, form version, organism, screen,
     * phenotypes), each first isolate in the month and facility of its own sample.
     */
    private static final String FIRST_ISOLATES = """
            WITH ranked AS (
                SELECT r.received_at, r.form_schema_id, s.facility_id, i.organism_code, i.screen_complete,
                       i.phenotypes,
                       row_number() OVER (
                           PARTITION BY s.patient_id, i.organism_code
                           ORDER BY r.received_at, r.id, i.position) AS nth
                  FROM result_isolate i
                  JOIN result r ON r.id = i.result_id AND r.department_id = i.department_id
                  JOIN sample s ON s.id = r.sample_id AND s.department_id = r.department_id
                 WHERE i.department_id = :department AND i.department_id = ANY(:allowed)
                   AND r.department_id = ANY(:allowed) AND s.department_id = ANY(:allowed)
                   AND r.test_definition_id = ANY(:tests)
                   AND r.interpretation = 'ORGANISM_ISOLATED'
                   AND r.received_at >= :from AND r.received_at < :to)
            SELECT to_char(x.received_at AT TIME ZONE '%1$s', 'YYYY-MM') AS month,
                   f.code AS facility,
                   x.form_schema_id,
                   x.organism_code,
                   x.screen_complete,
                   x.phenotypes,
                   count(*) AS n
              FROM ranked x
              LEFT JOIN facility f ON f.id = x.facility_id
             WHERE x.nth = 1
               AND (:allFacilities OR x.facility_id = :facility)
             GROUP BY 1, 2, 3, 4, 5, 6
            """.formatted(ZONE_ID);

    /** The Guyana calendar month of the result's {@code received_at}, {@code YYYY-MM}. */
    private static final String MONTH = """
            to_char(r.received_at AT TIME ZONE '%s', 'YYYY-MM')""".formatted(ZONE_ID);

    /**
     * The isolates of {@code amr.organisms} (plan S3b.15) under four deduplication keys: the same FROM, joins, scoping
     * and filters as {@link #FIRST_ISOLATES}, over every isolate of the period and every facility, with four first-isolate
     * ranks, each ordered by the sample's {@code received_at}, then the result id, then the position: per (patient,
     * organism) as {@code FIRST_ISOLATES}; per (patient, organism, specimen group); per (patient, organism, Guyana
     * month); and per (patient, organism, specimen group, month). An isolate first under a coarser key is first under
     * the finest one too, so the rows first under the finest key carry every count. Only then filtered by facility and
     * counted per (month, facility, form version, organism, specimen group), each isolate in the month and facility of
     * its own sample. The window expressions repeat the fragments (a window cannot use a SELECT alias).
     */
    private static final String ORGANISM_ISOLATES = """
            WITH ranked AS (
                SELECT r.form_schema_id, s.facility_id, i.organism_code,
                       %1$s AS specimen,
                       %2$s AS month,
                       row_number() OVER (
                           PARTITION BY s.patient_id, i.organism_code
                           ORDER BY r.received_at, r.id, i.position) AS nth,
                       row_number() OVER (
                           PARTITION BY s.patient_id, i.organism_code, %1$s
                           ORDER BY r.received_at, r.id, i.position) AS nth_specimen,
                       row_number() OVER (
                           PARTITION BY s.patient_id, i.organism_code, %2$s
                           ORDER BY r.received_at, r.id, i.position) AS nth_month,
                       row_number() OVER (
                           PARTITION BY s.patient_id, i.organism_code, %1$s, %2$s
                           ORDER BY r.received_at, r.id, i.position) AS nth_specimen_month
                  FROM result_isolate i
                  JOIN result r ON r.id = i.result_id AND r.department_id = i.department_id
                  JOIN sample s ON s.id = r.sample_id AND s.department_id = r.department_id
                 WHERE i.department_id = :department AND i.department_id = ANY(:allowed)
                   AND r.department_id = ANY(:allowed) AND s.department_id = ANY(:allowed)
                   AND r.test_definition_id = ANY(:tests)
                   AND r.interpretation = 'ORGANISM_ISOLATED'
                   AND r.received_at >= :from AND r.received_at < :to)
            SELECT x.month,
                   f.code AS facility,
                   x.form_schema_id,
                   x.organism_code,
                   x.specimen,
                   count(*) FILTER (WHERE x.nth = 1) AS first_overall,
                   count(*) FILTER (WHERE x.nth_specimen = 1) AS first_in_specimen,
                   count(*) FILTER (WHERE x.nth_month = 1) AS first_in_month,
                   count(*) AS first_in_specimen_month
              FROM ranked x
              LEFT JOIN facility f ON f.id = x.facility_id
             WHERE x.nth_specimen_month = 1
               AND (:allFacilities OR x.facility_id = :facility)
             GROUP BY 1, 2, 3, 4, 5
            """.formatted(SPECIMEN_GROUP, MONTH);

    /**
     * The antibiogram of {@code amr.antibiogram} (plan S3b.13, "SQL"). The {@code ranked} CTE is {@link #FIRST_ISOLATES}'
     * (the same FROM, joins, scoping, filters and rank) with each isolate's id and specimen group added; the first
     * isolates are kept, then filtered by facility (deduplicated nationally first), then left-joined to their
     * susceptibility results, scoped like every other table. One statement, two grouping sets:
     *
     * <ul>
     *   <li>per (form version, organism, specimen group), {@code isolate_total} 1: the number of first isolates, with or
     *       without letters ({@code count(DISTINCT x.isolate_id)}: after the join a first isolate appears once per
     *       letter);
     *   <li>per (form version, organism, specimen group, antibiotic), {@code isolate_total} 0: the S, I and R counts (one
     *       letter per isolate and antibiotic); the HAVING drops this set's group of isolates without letters.
     * </ul>
     *
     * Each set's other counts are not read ({@link #antibiogram} passes 0). Counts only: no isolate, result or patient
     * id is selected; the isolate id is used inside the statement only.
     */
    private static final String ANTIBIOGRAM = """
            WITH ranked AS (
                SELECT i.id AS isolate_id, r.form_schema_id, s.facility_id, i.organism_code,
                       %1$s AS specimen,
                       row_number() OVER (
                           PARTITION BY s.patient_id, i.organism_code
                           ORDER BY r.received_at, r.id, i.position) AS nth
                  FROM result_isolate i
                  JOIN result r ON r.id = i.result_id AND r.department_id = i.department_id
                  JOIN sample s ON s.id = r.sample_id AND s.department_id = r.department_id
                 WHERE i.department_id = :department AND i.department_id = ANY(:allowed)
                   AND r.department_id = ANY(:allowed) AND s.department_id = ANY(:allowed)
                   AND r.test_definition_id = ANY(:tests)
                   AND r.interpretation = 'ORGANISM_ISOLATED'
                   AND r.received_at >= :from AND r.received_at < :to)
            SELECT x.form_schema_id,
                   x.organism_code,
                   x.specimen,
                   t.antibiotic_code,
                   GROUPING(t.antibiotic_code) AS isolate_total,
                   count(DISTINCT x.isolate_id) AS first_isolates,
                   count(*) FILTER (WHERE t.interpretation = 'S') AS susceptible,
                   count(*) FILTER (WHERE t.interpretation = 'I') AS intermediate,
                   count(*) FILTER (WHERE t.interpretation = 'R') AS resistant
              FROM ranked x
              LEFT JOIN result_isolate_susceptibility t
                     ON t.isolate_id = x.isolate_id
                    AND t.department_id = :department AND t.department_id = ANY(:allowed)
             WHERE x.nth = 1
               AND (:allFacilities OR x.facility_id = :facility)
             GROUP BY GROUPING SETS ((x.form_schema_id, x.organism_code, x.specimen),
                                     (x.form_schema_id, x.organism_code, x.specimen, t.antibiotic_code))
            HAVING GROUPING(t.antibiotic_code) = 1 OR t.antibiotic_code IS NOT NULL
            """.formatted(SPECIMEN_GROUP);

    private final JdbcClient jdbc;

    AmrMetricsJdbc(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Cultures (results of the department's culture {@code tests}) received in {@code [from, to)}, of {@code facility}
     * or every facility (null).
     */
    List<CultureRow> cultures(UUID department, Collection<UUID> tests, Instant from, Instant to, UUID facility) {
        UUID[] allowed = requireReadable(department);
        List<CultureRow> rows = new ArrayList<>();
        jdbc.sql(CULTURES)
                .param("department", department)
                .param("allowed", allowed)
                .param("tests", tests.toArray(UUID[]::new))
                .param("from", ResultMetricsJdbc.utc(from))
                .param("to", ResultMetricsJdbc.utc(to))
                .param("allFacilities", facility == null)
                .param("facility", facility == null ? NO_FILTER : facility)
                .query(rs -> {
                    rows.add(new CultureRow(
                            rs.getString("month"),
                            rs.getString("facility"),
                            rs.getString("specimen"),
                            rs.getString("category"),
                            rs.getLong("n")));
                });
        return rows;
    }

    /**
     * First isolates of the cultures received in {@code [from, to)}, deduplicated nationally, then kept for
     * {@code facility} or every facility (null).
     */
    List<IsolateRow> firstIsolates(UUID department, Collection<UUID> tests, Instant from, Instant to, UUID facility) {
        UUID[] allowed = requireReadable(department);
        List<IsolateRow> rows = new ArrayList<>();
        jdbc.sql(FIRST_ISOLATES)
                .param("department", department)
                .param("allowed", allowed)
                .param("tests", tests.toArray(UUID[]::new))
                .param("from", ResultMetricsJdbc.utc(from))
                .param("to", ResultMetricsJdbc.utc(to))
                .param("allFacilities", facility == null)
                .param("facility", facility == null ? NO_FILTER : facility)
                .query(rs -> {
                    String[] phenotypes = (String[]) rs.getArray("phenotypes").getArray();
                    rows.add(new IsolateRow(
                            rs.getString("month"),
                            rs.getString("facility"),
                            rs.getObject("form_schema_id", UUID.class),
                            rs.getString("organism_code"),
                            rs.getBoolean("screen_complete"),
                            Set.of(phenotypes),
                            rs.getLong("n")));
                });
        return rows;
    }

    /**
     * The isolates of {@code amr.organisms} received in {@code [from, to)} under its four deduplication keys
     * ({@link #ORGANISM_ISOLATES}), deduplicated nationally, then kept for {@code facility} or every facility (null).
     */
    List<OrganismIsolateRow> organismIsolates(
            UUID department, Collection<UUID> tests, Instant from, Instant to, UUID facility) {
        UUID[] allowed = requireReadable(department);
        List<OrganismIsolateRow> rows = new ArrayList<>();
        jdbc.sql(ORGANISM_ISOLATES)
                .param("department", department)
                .param("allowed", allowed)
                .param("tests", tests.toArray(UUID[]::new))
                .param("from", ResultMetricsJdbc.utc(from))
                .param("to", ResultMetricsJdbc.utc(to))
                .param("allFacilities", facility == null)
                .param("facility", facility == null ? NO_FILTER : facility)
                .query(rs -> {
                    rows.add(new OrganismIsolateRow(
                            rs.getString("month"),
                            rs.getString("facility"),
                            rs.getObject("form_schema_id", UUID.class),
                            rs.getString("organism_code"),
                            rs.getString("specimen"),
                            rs.getLong("first_overall"),
                            rs.getLong("first_in_specimen"),
                            rs.getLong("first_in_month"),
                            rs.getLong("first_in_specimen_month")));
                });
        return rows;
    }

    /**
     * The antibiogram's rows ({@link #ANTIBIOGRAM}) of the cultures received in {@code [from, to)}: first isolates
     * deduplicated nationally, then kept for {@code facility} or every facility (null), with their letters. A total
     * row carries the first isolates and no letters, an antibiotic row its S, I and R and no first isolates (each
     * set's other counts are not read).
     */
    List<AntibiogramRow> antibiogram(UUID department, Collection<UUID> tests, Instant from, Instant to, UUID facility) {
        UUID[] allowed = requireReadable(department);
        List<AntibiogramRow> rows = new ArrayList<>();
        jdbc.sql(ANTIBIOGRAM)
                .param("department", department)
                .param("allowed", allowed)
                .param("tests", tests.toArray(UUID[]::new))
                .param("from", ResultMetricsJdbc.utc(from))
                .param("to", ResultMetricsJdbc.utc(to))
                .param("allFacilities", facility == null)
                .param("facility", facility == null ? NO_FILTER : facility)
                .query(rs -> {
                    boolean total = rs.getInt("isolate_total") == 1;
                    rows.add(new AntibiogramRow(
                            rs.getObject("form_schema_id", UUID.class),
                            rs.getString("organism_code"),
                            rs.getString("specimen"),
                            total ? null : rs.getString("antibiotic_code"),
                            total,
                            total ? rs.getLong("first_isolates") : 0,
                            total ? 0 : rs.getLong("susceptible"),
                            total ? 0 : rs.getLong("intermediate"),
                            total ? 0 : rs.getLong("resistant")));
                });
        return rows;
    }

    /**
     * A REPEATABLE READ (or stricter) transaction and a department the current scope may see; returns the scope's
     * departments.
     */
    private UUID[] requireReadable(UUID department) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Metric SQL runs only inside a transaction.");
        }
        Integer isolation = TransactionSynchronizationManager.getCurrentTransactionIsolationLevel();
        if (isolation == null || isolation < TransactionDefinition.ISOLATION_REPEATABLE_READ) {
            throw new IllegalStateException("AMR metrics are read in one REPEATABLE READ snapshot.");
        }
        AccessContext context = AccessContextHolder.require();
        if (!context.canSeeDepartment(department)) {
            throw new AccessDeniedException("Not permitted in this department.");
        }
        return ResultMetricsJdbc.allowed(jdbc, context);
    }
}
