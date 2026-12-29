-- V15: checkpoint of the QC backfill (plan step S2.3b). Owned by the qc module.
--
-- A row means: the complete QC history of this test (all lots, all levels) was evaluated and written in one
-- transaction under the per-test QC lock, at completed_at. The row is written in that same transaction, so it never
-- claims work that did not commit. Tests with readings but no row are evaluated at the next start, which makes the
-- backfill resumable after an interruption; deleting a row forces that test to be walked again (safe: an unchanged
-- history writes nothing). A test without readings never gets a row.
--
-- The synthetic seed deletes every row in its own transaction when it writes or resets data, so a row can never
-- survive for readings that were replaced.
--
-- Primary key exception (as rollup_build_progress, V14): the test is the natural identity of the checkpoint, so there
-- is no generated id.

CREATE TABLE qc_backfill_progress (
    test_definition_id uuid        NOT NULL,
    department_id      uuid        NOT NULL,
    completed_at       timestamptz NOT NULL,
    CONSTRAINT qc_backfill_progress_pkey PRIMARY KEY (test_definition_id),
    CONSTRAINT qc_backfill_progress_department_fk
        FOREIGN KEY (department_id) REFERENCES department (id) ON DELETE RESTRICT,
    -- The test belongs to the same department (ownership consistency, plan section 2.3).
    CONSTRAINT qc_backfill_progress_test_definition_fk
        FOREIGN KEY (test_definition_id, department_id)
        REFERENCES test_definition (id, department_id) ON DELETE RESTRICT
);

COMMENT ON TABLE qc_backfill_progress IS
    'One row per test whose complete QC history has been evaluated by the backfill (step S2.3b). Tests with readings '
    'and no row are evaluated at startup, so the backfill resumes after an interruption. Deleted by a synthetic seed '
    'that writes or resets data.';
COMMENT ON COLUMN qc_backfill_progress.test_definition_id IS 'The test whose complete QC history was evaluated.';
COMMENT ON COLUMN qc_backfill_progress.department_id IS 'Owning department; the department filter scopes reads by it.';
COMMENT ON COLUMN qc_backfill_progress.completed_at IS 'When the evaluation of the history finished (UTC).';

-- Department-scoped access path, and the referencing side of the department foreign key.
CREATE INDEX qc_backfill_progress_department_idx ON qc_backfill_progress (department_id);
