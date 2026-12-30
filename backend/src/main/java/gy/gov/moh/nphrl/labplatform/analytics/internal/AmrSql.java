package gy.gov.moh.nphrl.labplatform.analytics.internal;

/**
 * The SQL texts of the {@code amr.*} metrics, moved verbatim out of {@link AmrMetricsJdbc} (main-application plan,
 * step M7.0a) so that the steps that change the statements (stage 4's M4.11, stage 7's M7.5) and the steps that change
 * how they are run do not edit the same lines. Text and its composition only: {@link AmrMetricsJdbc} binds the
 * parameters, runs the statements through {@code JdbcClient} and maps the rows, and its class description states the
 * scoping every statement here must keep. This class holds no JDBC type, so the native-SQL rule of
 * {@code DataAccessArchitectureTest} does not read it; {@code AmrSqlTest} pins each composed statement.
 */
final class AmrSql {

    private static final String ZONE_ID = RollupJdbc.ZONE_ID;

    /** The specimen group: blood, urine, or other (every other specimen, plan S3b.4). */
    private static final String SPECIMEN_GROUP = """
            CASE r.attributes ->> 'specimen' WHEN 'BLOOD' THEN 'BLOOD' WHEN 'URINE' THEN 'URINE' ELSE 'OTHER' END""";

    /** Cultures of the period, of one facility or all, per (month, facility, specimen group, category). */
    static final String CULTURES = """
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
    static final String FIRST_ISOLATES = """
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
    static final String ORGANISM_ISOLATES = """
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
     * The antibiogram's susceptibility join (main-application plan 5f (i), M7.0a; moved by stage 7's step M7.5, design
     * choice (e)): the S, I and R counts of the counted results, the {@code FROM} of the first isolates and the left
     * join of their counted results ({@code ast_counted_result}, migration A4) with the two department predicates on the
     * view's alias, as lines of {@link #ANTIBIOGRAM}. The view is unscoped (no department filter reaches native SQL, and
     * the rights it checks, its reader's, are not per department), so both predicates stay here:
     * {@code t.department_id = :department} and {@code t.department_id = ANY(:allowed)}; {@code AmrSqlTest} pins them.
     * The text is the one before the move with the letters' table replaced by the view and {@code t.interpretation} by
     * {@code t.category}, nothing else (the view has at most one row per isolate and antibiotic, as the letters' table
     * had). It ends with a line break; {@code ANTIBIOGRAM} continues on the same line after it.
     */
    private static final String ANTIBIOGRAM_LETTERS = """
                   count(*) FILTER (WHERE t.category = 'S') AS susceptible,
                   count(*) FILTER (WHERE t.category = 'I') AS intermediate,
                   count(*) FILTER (WHERE t.category = 'R') AS resistant
              FROM ranked x
              LEFT JOIN ast_counted_result t
                     ON t.isolate_id = x.isolate_id
                    AND t.department_id = :department AND t.department_id = ANY(:allowed)
            """;

    /**
     * The antibiogram of {@code amr.antibiogram} (plan S3b.13, "SQL"). The {@code ranked} CTE is {@link #FIRST_ISOLATES}'
     * (the same FROM, joins, scoping, filters and rank) with each isolate's id and specimen group added; the first
     * isolates are kept, then filtered by facility (deduplicated nationally first), then left-joined to their counted
     * susceptibility results (the view {@code ast_counted_result}, step M7.5), scoped like every department-owned table.
     * One statement, two grouping sets:
     *
     * <ul>
     *   <li>per (form version, organism, specimen group), {@code isolate_total} 1: the number of first isolates, with or
     *       without letters ({@code count(DISTINCT x.isolate_id)}: after the join a first isolate appears once per
     *       letter);
     *   <li>per (form version, organism, specimen group, antibiotic), {@code isolate_total} 0: the S, I and R counts (one
     *       letter per isolate and antibiotic); the HAVING drops this set's group of isolates without letters.
     * </ul>
     *
     * Each set's other counts are not read ({@link AmrMetricsJdbc#antibiogram} passes 0). Counts only: no isolate,
     * result or patient id is selected; the isolate id is used inside the statement only.
     */
    static final String ANTIBIOGRAM = """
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
            %2$s\
             WHERE x.nth = 1
               AND (:allFacilities OR x.facility_id = :facility)
             GROUP BY GROUPING SETS ((x.form_schema_id, x.organism_code, x.specimen),
                                     (x.form_schema_id, x.organism_code, x.specimen, t.antibiotic_code))
            HAVING GROUPING(t.antibiotic_code) = 1 OR t.antibiotic_code IS NOT NULL
            """.formatted(SPECIMEN_GROUP, ANTIBIOGRAM_LETTERS);

    private AmrSql() {}
}
