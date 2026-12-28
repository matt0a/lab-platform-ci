-- V13: daily result rollups (plan §2.3, §2.8, step S2.4a). Owned by the analytics module.
--
-- One row per (department, test, Guyana calendar day, patient region) that has at least one result. The dashboard
-- counts (volume, positivity with its Wilson interval, abnormal rate) and the numeric summaries (n, mean, SD from
-- count, sum and sum of squares) are read from here instead of scanning raw results.
--
-- Derived data, never edited by hand: RollupService recomputes every region row of one (department, test, day) key
-- from the raw result rows (delete, then insert) under a transaction-scoped advisory lock on that key, so replays
-- and overlapping recomputes cannot double count. `--labplatform.rollups.rebuild=full` restores the whole table from
-- raw rows at any time.
--
-- Bucketing: day is the America/Guyana calendar date of result.received_at (when the laboratory received the
-- sample, the same timestamp the dashboards filter on); region is the patient's administrative region.
--
-- Department scoping: written and read only through allow-listed native SQL (RollupJdbc, and the metric queries of
-- step S2.5), each statement restricted with department_id = ANY(:allowed). There is deliberately no JPA entity, so
-- the Hibernate department filter and the entity write guard do not apply; that is the documented exception for
-- tables written only through allow-listed JDBC (DataAccessArchitectureTest).
--
-- Deliberate exception to the "id uuid" primary key rule (as accession_counter in V6): the key is the natural and
-- only identity of a rollup row, never referenced by another table, and the recompute deletes by it.
--
-- No is_synthetic column: rows are derived from results (synthetic or not) and are rebuilt from them; they are not
-- demo data written by the seed.

CREATE TABLE daily_result_stats (
    department_id      uuid        NOT NULL,
    test_definition_id uuid        NOT NULL,
    day                date        NOT NULL,
    region             smallint    NOT NULL,
    total_count        integer     NOT NULL,
    eligible_count     integer     NOT NULL,
    positive_count     integer     NOT NULL,
    numeric_count      integer     NOT NULL,
    numeric_sum        numeric     NOT NULL,
    numeric_sum_sq     numeric     NOT NULL,
    abnormal_count     integer     NOT NULL,
    computed_at        timestamptz NOT NULL,
    CONSTRAINT daily_result_stats_pkey PRIMARY KEY (department_id, test_definition_id, day, region),
    CONSTRAINT daily_result_stats_department_fk
        FOREIGN KEY (department_id) REFERENCES department (id) ON DELETE RESTRICT,
    -- The test belongs to the same department (ownership consistency, plan §2.3).
    CONSTRAINT daily_result_stats_test_definition_fk
        FOREIGN KEY (test_definition_id, department_id)
        REFERENCES test_definition (id, department_id) ON DELETE RESTRICT,
    -- Guyana's 10 administrative regions (as patient.region).
    CONSTRAINT daily_result_stats_region_check CHECK (region BETWEEN 1 AND 10),
    -- A row exists only for a key and region with at least one result.
    CONSTRAINT daily_result_stats_total_count_check CHECK (total_count >= 1),
    CONSTRAINT daily_result_stats_eligible_count_check CHECK (eligible_count BETWEEN 0 AND total_count),
    CONSTRAINT daily_result_stats_positive_count_check CHECK (positive_count BETWEEN 0 AND eligible_count),
    CONSTRAINT daily_result_stats_numeric_count_check CHECK (numeric_count BETWEEN 0 AND total_count),
    CONSTRAINT daily_result_stats_abnormal_count_check CHECK (abnormal_count BETWEEN 0 AND total_count),
    -- No numeric values means both sums are 0 (the statistics library rejects anything else for n = 0).
    CONSTRAINT daily_result_stats_numeric_sums_check CHECK (
        numeric_sum_sq >= 0
        AND (numeric_count > 0 OR (numeric_sum = 0 AND numeric_sum_sq = 0)))
);

COMMENT ON TABLE daily_result_stats IS
    'Daily result rollups per department, test, Guyana calendar day and patient region (step S2.4a): counts for '
    'volume, positivity and abnormal rate, and count/sum/sum of squares of numeric values. Derived from result '
    'rows and rebuilt from them; written only by the analytics module''s RollupJdbc. Holds no patient identifiers.';
COMMENT ON COLUMN daily_result_stats.department_id IS 'Owning department (the results''); every query is scoped by it.';
COMMENT ON COLUMN daily_result_stats.test_definition_id IS 'The test the results are for (same department).';
COMMENT ON COLUMN daily_result_stats.day IS
    'America/Guyana calendar date of result.received_at (when the laboratory received the sample).';
COMMENT ON COLUMN daily_result_stats.region IS 'Guyana administrative region (1-10) of the tested patient.';
COMMENT ON COLUMN daily_result_stats.total_count IS 'Number of results (results.volume).';
COMMENT ON COLUMN daily_result_stats.eligible_count IS
    'Positivity denominator: results with an interpretation, excluding the codes the department configuration lists '
    'in excludeFromPositivityDenominator (e.g. EQV, INDETERMINATE). 0 for tests without positiveValues (numeric '
    'tests), so their positivity is suppressed.';
COMMENT ON COLUMN daily_result_stats.positive_count IS
    'Positivity numerator: results whose interpretation is one of the test''s configured positiveValues (e.g. POS, '
    'REACTIVE). Never more than eligible_count.';
COMMENT ON COLUMN daily_result_stats.numeric_count IS 'Number of results with a numeric value (result.value_numeric).';
COMMENT ON COLUMN daily_result_stats.numeric_sum IS 'Exact sum of value_numeric over those results; 0 when there are none.';
COMMENT ON COLUMN daily_result_stats.numeric_sum_sq IS
    'Exact sum of value_numeric squared over those results; 0 when there are none. With numeric_count and '
    'numeric_sum it gives the mean and sample SD (lab-qc-statistics rollup formula).';
COMMENT ON COLUMN daily_result_stats.abnormal_count IS
    'Results with at least one abnormal flag (LOW, HIGH, CRITICAL_LOW, CRITICAL_HIGH) (results.abnormal_rate).';
COMMENT ON COLUMN daily_result_stats.computed_at IS 'When this row was last recomputed from the raw results (UTC).';

-- Dashboards and the Director hub: one or more departments over a day range, across tests (the primary key already
-- serves one department and test over a day range).
CREATE INDEX daily_result_stats_department_day_idx ON daily_result_stats (department_id, day);
