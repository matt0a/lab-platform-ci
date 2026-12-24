-- V34: indexes for keyset paging of the results and QC runs lists (main-application plan M1.9, inventory C5).
--
-- GET /api/v1/results and GET /api/v1/qc/runs move from offset paging to keyset paging (M1.10, M1.11): a page is
-- read from a position, the boundary row's (time, id), with "(received_at, id) < (:t, :id)" (or the mirror for the
-- other direction) inside one department, and LIMIT size + 1. The id is the tie-break, so rows with the same time
-- page stably and none is skipped or shown twice.
--
-- Each index leads with the scoping column (every list query is department-scoped), then the sort time, then the
-- id, so a page is one index range read in either direction without sorting. PostgreSQL scans a B-tree backwards,
-- so the ascending index serves the newest-first order too.
--
-- The V5 indexes on (department_id, received_at) and (department_id, run_at) stay: the dashboards and the metrics
-- read by department and time, and removing an index is a separate decision.

CREATE INDEX result_department_received_at_id_idx ON result (department_id, received_at, id);

COMMENT ON INDEX result_department_received_at_id_idx IS
    'Results list keyset paging (M1.9): by department, received time, then id as the tie-break.';

CREATE INDEX qc_run_department_run_at_id_idx ON qc_run (department_id, run_at, id);

COMMENT ON INDEX qc_run_department_run_at_id_idx IS
    'QC runs list keyset paging (M1.9): by department, run time, then id as the tie-break.';
