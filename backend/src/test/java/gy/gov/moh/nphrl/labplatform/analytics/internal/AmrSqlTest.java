package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * The AMR statements did not change when their texts moved from {@code AmrMetricsJdbc} to {@link AmrSql}
 * (main-application plan, step M7.0a): each composed statement equals, character for character, the text the constant
 * of the same name in {@code AmrMetricsJdbc} composed before the move. The four copies below were printed from the
 * source at {@code d55afa99} (the composed strings, with the time zone and the fragments filled in) before anything
 * was moved, and are pasted here as text; they are deliberately not composed from {@link AmrSql}'s fragments, so a
 * change to a fragment, to a composition or to the order of the arguments is caught here.
 *
 * <p>The copies are the historical texts: a later step that changes a statement on purpose (M7.5: the antibiogram's
 * letters from another table) keeps its copy as the parity text and pins the new statement beside it (plan 5f). Step
 * M7.5 did so: {@link #ANTIBIOGRAM_AT_M7_0A} stays as the text {@code AntibiogramMoveParityIT} runs over the old
 * table, and {@link #ANTIBIOGRAM_AT_M7_5} pins the statement over the counted view, with a case for the view's two
 * department predicates.
 */
class AmrSqlTest {

    /** {@code AmrMetricsJdbc.CULTURES} as composed at {@code d55afa99}. */
    static final String CULTURES_AT_M7_0A = """
            SELECT to_char(r.received_at AT TIME ZONE 'America/Guyana', 'YYYY-MM') AS month,
                   f.code AS facility,
                   CASE r.attributes ->> 'specimen' WHEN 'BLOOD' THEN 'BLOOD' WHEN 'URINE' THEN 'URINE' ELSE 'OTHER' END AS specimen,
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
            """;

    /** {@code AmrMetricsJdbc.FIRST_ISOLATES} as composed at {@code d55afa99}. */
    static final String FIRST_ISOLATES_AT_M7_0A = """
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
            SELECT to_char(x.received_at AT TIME ZONE 'America/Guyana', 'YYYY-MM') AS month,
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
            """;

    /** {@code AmrMetricsJdbc.ORGANISM_ISOLATES} as composed at {@code d55afa99}. */
    static final String ORGANISM_ISOLATES_AT_M7_0A = """
            WITH ranked AS (
                SELECT r.form_schema_id, s.facility_id, i.organism_code,
                       CASE r.attributes ->> 'specimen' WHEN 'BLOOD' THEN 'BLOOD' WHEN 'URINE' THEN 'URINE' ELSE 'OTHER' END AS specimen,
                       to_char(r.received_at AT TIME ZONE 'America/Guyana', 'YYYY-MM') AS month,
                       row_number() OVER (
                           PARTITION BY s.patient_id, i.organism_code
                           ORDER BY r.received_at, r.id, i.position) AS nth,
                       row_number() OVER (
                           PARTITION BY s.patient_id, i.organism_code, CASE r.attributes ->> 'specimen' WHEN 'BLOOD' THEN 'BLOOD' WHEN 'URINE' THEN 'URINE' ELSE 'OTHER' END
                           ORDER BY r.received_at, r.id, i.position) AS nth_specimen,
                       row_number() OVER (
                           PARTITION BY s.patient_id, i.organism_code, to_char(r.received_at AT TIME ZONE 'America/Guyana', 'YYYY-MM')
                           ORDER BY r.received_at, r.id, i.position) AS nth_month,
                       row_number() OVER (
                           PARTITION BY s.patient_id, i.organism_code, CASE r.attributes ->> 'specimen' WHEN 'BLOOD' THEN 'BLOOD' WHEN 'URINE' THEN 'URINE' ELSE 'OTHER' END, to_char(r.received_at AT TIME ZONE 'America/Guyana', 'YYYY-MM')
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
            """;

    /** {@code AmrMetricsJdbc.ANTIBIOGRAM} as composed at {@code d55afa99}. */
    static final String ANTIBIOGRAM_AT_M7_0A = """
            WITH ranked AS (
                SELECT i.id AS isolate_id, r.form_schema_id, s.facility_id, i.organism_code,
                       CASE r.attributes ->> 'specimen' WHEN 'BLOOD' THEN 'BLOOD' WHEN 'URINE' THEN 'URINE' ELSE 'OTHER' END AS specimen,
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
            """;

    @Test
    void theCulturesStatementIsTheTextOfBeforeTheMove() {
        assertThat(AmrSql.CULTURES).isEqualTo(CULTURES_AT_M7_0A);
    }

    @Test
    void theFirstIsolatesStatementIsTheTextOfBeforeTheMove() {
        assertThat(AmrSql.FIRST_ISOLATES).isEqualTo(FIRST_ISOLATES_AT_M7_0A);
    }

    @Test
    void theOrganismIsolatesStatementIsTheTextOfBeforeTheMove() {
        assertThat(AmrSql.ORGANISM_ISOLATES).isEqualTo(ORGANISM_ISOLATES_AT_M7_0A);
    }

    /**
     * The antibiogram as composed since stage 7's step M7.5 (design choice (e)): the text of {@link
     * #ANTIBIOGRAM_AT_M7_0A} with the letters' table replaced by the counted view {@code ast_counted_result} and
     * {@code t.interpretation} by {@code t.category}, nothing else. Pasted as text, not composed.
     */
    static final String ANTIBIOGRAM_AT_M7_5 = """
            WITH ranked AS (
                SELECT i.id AS isolate_id, r.form_schema_id, s.facility_id, i.organism_code,
                       CASE r.attributes ->> 'specimen' WHEN 'BLOOD' THEN 'BLOOD' WHEN 'URINE' THEN 'URINE' ELSE 'OTHER' END AS specimen,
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
                   count(*) FILTER (WHERE t.category = 'S') AS susceptible,
                   count(*) FILTER (WHERE t.category = 'I') AS intermediate,
                   count(*) FILTER (WHERE t.category = 'R') AS resistant
              FROM ranked x
              LEFT JOIN ast_counted_result t
                     ON t.isolate_id = x.isolate_id
                    AND t.department_id = :department AND t.department_id = ANY(:allowed)
             WHERE x.nth = 1
               AND (:allFacilities OR x.facility_id = :facility)
             GROUP BY GROUPING SETS ((x.form_schema_id, x.organism_code, x.specimen),
                                     (x.form_schema_id, x.organism_code, x.specimen, t.antibiotic_code))
            HAVING GROUPING(t.antibiotic_code) = 1 OR t.antibiotic_code IS NOT NULL
            """;

    /** Step M7.5: the antibiogram reads the counted view; its text before the step stays above as the parity copy. */
    @Test
    void theAntibiogramStatementIsTheTextOfStepM75() {
        assertThat(AmrSql.ANTIBIOGRAM).isEqualTo(ANTIBIOGRAM_AT_M7_5);
    }

    /**
     * The only change of step M7.5 is the source of the letters: the text before the step, with the letters' table
     * replaced by the view and the letter's column by the category, is the text after it. So the ranking, the scoping
     * of the isolates, the grouping and the counts are unchanged character for character.
     */
    @Test
    void theAntibiogramChangedOnlyInTheSourceOfTheLetters() {
        String moved = ANTIBIOGRAM_AT_M7_0A
                .replace("LEFT JOIN result_isolate_susceptibility t", "LEFT JOIN ast_counted_result t")
                .replace("t.interpretation = ", "t.category = ");

        assertThat(moved).isEqualTo(ANTIBIOGRAM_AT_M7_5);
        assertThat(ANTIBIOGRAM_AT_M7_5).isNotEqualTo(ANTIBIOGRAM_AT_M7_0A);
    }

    /**
     * The view {@code ast_counted_result} is unscoped (design choice (e): no department filter reaches native SQL, and
     * the rights the view checks, its reader's, are not per department), so its one reader must carry both department
     * predicates on the view's own alias. Behaviour cannot show a missing one (the view is joined by isolate to isolates
     * the statement has already scoped, and a caller outside Microbiology is refused before any SQL runs), so the check
     * is on the text: the view is read exactly once, as {@code t}, and its join condition holds the isolate link and
     * both predicates.
     */
    @Test
    void theCountedViewIsReadOnceWithBothDepartmentPredicatesOnItsAlias() {
        String statement = AmrSql.ANTIBIOGRAM;
        String join = "LEFT JOIN ast_counted_result t";

        assertThat(statement.split("ast_counted_result", -1))
                .as("the view is read once")
                .hasSize(2);
        int start = statement.indexOf(join);
        assertThat(start).as("the view is joined as t").isGreaterThanOrEqualTo(0);
        int end = statement.indexOf("WHERE x.nth = 1", start);
        assertThat(end).as("the join condition ends before the outer WHERE").isGreaterThan(start);
        String condition = statement.substring(start + join.length(), end);

        assertThat(condition)
                .contains("t.isolate_id = x.isolate_id")
                .contains("t.department_id = :department")
                .contains("t.department_id = ANY(:allowed)");
    }
}
