-- V16: per-department version of the daily rollups (plan step S2.4b). Owned by the analytics module.
--
-- Every recompute of a rollup key adds 1 to its department's row in the same transaction, so a new version becomes
-- visible exactly when the new figures do. The metric cache puts the versions in its keys, reads them before a query
-- and does not store a load during which they changed. It is used only for cache correctness, never to confirm that
-- a particular save has reached the figures (that is projection_ack, V17).
--
-- A department without a row has had no recompute yet and counts as version 0.
--
-- Department scoping and the primary key exception: as daily_result_stats (V13): written and read only through the
-- allow-listed RollupJdbc with department_id = ANY(:allowed), no JPA entity; the department is the natural identity.

CREATE TABLE rollup_version (
    department_id uuid        NOT NULL,
    version       bigint      NOT NULL,
    updated_at    timestamptz NOT NULL,
    CONSTRAINT rollup_version_pkey PRIMARY KEY (department_id),
    CONSTRAINT rollup_version_department_fk
        FOREIGN KEY (department_id) REFERENCES department (id) ON DELETE RESTRICT,
    CONSTRAINT rollup_version_version_check CHECK (version >= 1)
);

COMMENT ON TABLE rollup_version IS
    'Version of each department''s daily rollups (step S2.4b): raised by every recompute in the recompute''s own '
    'transaction. Part of the metric cache keys. Written only by the analytics module''s RollupJdbc.';
COMMENT ON COLUMN rollup_version.department_id IS 'The department whose rollups were recomputed.';
COMMENT ON COLUMN rollup_version.version IS 'Number of committed recomputes of this department''s rollup keys.';
COMMENT ON COLUMN rollup_version.updated_at IS 'When the version last changed (UTC; the start of that transaction).';
