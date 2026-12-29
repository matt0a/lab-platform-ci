package gy.gov.moh.nphrl.labplatform.analytics.internal;

import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The rollup contract written out independently of the production SQL: what every {@code daily_result_stats} row must
 * hold, aggregated directly from the raw results, with the positivity rules of the department files spelled out here
 * (not read through {@code PositivityRules}). Rows are compared as text, so sums must match exactly.
 */
final class RollupRawAggregate {

    private static final String RAW = """
            WITH rules (code, positive, excluded) AS (
                VALUES ('dengue_igm', ARRAY['POSITIVE'], ARRAY[]::text[]),
                       ('hiv_elisa', ARRAY['POSITIVE'], ARRAY[]::text[]),
                       ('hiv_rapid', ARRAY['POSITIVE'], ARRAY[]::text[]),
                       ('dengue_ns1', ARRAY['POS'], ARRAY['EQV']),
                       ('hiv_screen', ARRAY['REACTIVE'], ARRAY['INDETERMINATE']),
                       ('syphilis_rpr', ARRAY['REACTIVE'], ARRAY[]::text[]),
                       ('culture', ARRAY['ORGANISM_ISOLATED'], ARRAY['REJECTED']))
            SELECT concat_ws('|', r.department_id, r.test_definition_id,
                       CAST(r.received_at AT TIME ZONE 'America/Guyana' AS date), p.region,
                       count(*),
                       count(*) FILTER (WHERE q.code IS NOT NULL AND r.interpretation IS NOT NULL
                                        AND NOT r.interpretation = ANY(q.excluded)),
                       count(*) FILTER (WHERE r.interpretation = ANY(q.positive)),
                       count(r.value_numeric),
                       coalesce(sum(r.value_numeric), 0),
                       coalesce(sum(r.value_numeric * r.value_numeric), 0),
                       count(*) FILTER (WHERE cardinality(r.flags) > 0)) AS row_text
              FROM result r
              JOIN test_definition t ON t.id = r.test_definition_id
              JOIN sample s ON s.id = r.sample_id
              JOIN patient p ON p.id = s.patient_id
              LEFT JOIN rules q ON q.code = t.code
             GROUP BY r.department_id, r.test_definition_id,
                      CAST(r.received_at AT TIME ZONE 'America/Guyana' AS date), p.region
             ORDER BY row_text
            """;

    private static final String STORED = """
            SELECT concat_ws('|', department_id, test_definition_id, day, region, total_count, eligible_count,
                       positive_count, numeric_count, numeric_sum, numeric_sum_sq, abnormal_count) AS row_text
              FROM daily_result_stats
             ORDER BY row_text
            """;

    private RollupRawAggregate() {}

    /** Every expected rollup row, from the raw results. */
    static List<String> raw(JdbcClient jdbc) {
        return jdbc.sql(RAW).query(String.class).list();
    }

    /** Every stored rollup row, in the same form as {@link #raw}. */
    static List<String> stored(JdbcClient jdbc) {
        return jdbc.sql(STORED).query(String.class).list();
    }
}
