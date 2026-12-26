-- V28: indexes for the audit log page (plan S3.5; Codex and privacy review round 1).
--
-- GET /api/v1/audit-events lists audit_event newest first, ordered by (occurred_at DESC, id DESC) so rows with the
-- same time page stably, 50 rows per page (at most page 2,000, so at most 100,000 rows skipped), with an exact count.
-- Without a department filter it reads every department's rows and the rows of none (D55).
--
-- audit_event_occurred_at_id_idx covers the whole sort, so a page reads its rows from the index without sorting.
-- audit_event_action_occurred_at_id_idx serves the action filter: without it a rare or absent action made the page
-- and the count scan the whole table. A department filter uses the V5 index on (department_id, occurred_at). The V5
-- index on (occurred_at) stays.
--
-- Measured (EXPLAIN ANALYZE, BUFFERS) on the 180-day synthetic seed with one audit row per sample, result, QC reading
-- and corrective action (66,214 rows), and on four times that (264,772 rows, about two years):
--   * page 0, any filter: under 0.1 ms; a rare or absent action: 0.02 ms with this index (3.5 ms sequential scan
--     before);
--   * last page (offset 100,000): 17-40 ms; exact counts without a narrow filter: 7-24 ms (index-only or sequential
--     scan of the matching rows);
--   * worst case, a generic plan of a prepared statement for a rare action or department: 35-45 ms at 264,772 rows,
--     growing with the log (PostgreSQL then walks the time index). Acceptable for an MVP page used by two roles;
--     keyset paging is the next step if the log grows by orders of magnitude.

CREATE INDEX audit_event_occurred_at_id_idx ON audit_event (occurred_at DESC, id DESC);

COMMENT ON INDEX audit_event_occurred_at_id_idx IS
    'Audit log page, newest first with the id as tie-break (S3.5): every department and the rows of none.';

CREATE INDEX audit_event_action_occurred_at_id_idx ON audit_event (action, occurred_at DESC, id DESC);

COMMENT ON INDEX audit_event_action_occurred_at_id_idx IS
    'Audit log page filtered by action, newest first with the id as tie-break (S3.5).';
