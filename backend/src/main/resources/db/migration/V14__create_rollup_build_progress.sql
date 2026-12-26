-- V14: progress markers of the daily rollup builds (plan step S2.4a). Owned by the analytics module.
--
-- A row means: the daily_result_stats rows of this (department, test, Guyana day) key were last recomputed from the
-- raw results at completed_at. The marker is written in the same transaction as the recompute, so it never claims
-- work that did not commit.
--
-- The initial build at startup recomputes every key that has raw results (or rollup rows) but no marker, key by key,
-- so a database that was seeded before rollups existed is covered without reseeding, and a build interrupted by a
-- shutdown resumes where it stopped. A full rebuild (after seeding, or with --labplatform.rollups.rebuild=full)
-- deletes every marker first and then runs the same resumable build.
--
-- Department scoping and the primary key exception: as daily_result_stats (V13): written and read only through the
-- allow-listed RollupJdbc with department_id = ANY(:allowed), no JPA entity; the key is the natural identity.

CREATE TABLE rollup_build_progress (
    department_id      uuid        NOT NULL,
    test_definition_id uuid        NOT NULL,
    day                date        NOT NULL,
    completed_at       timestamptz NOT NULL,
    CONSTRAINT rollup_build_progress_pkey PRIMARY KEY (department_id, test_definition_id, day),
    CONSTRAINT rollup_build_progress_department_fk
        FOREIGN KEY (department_id) REFERENCES department (id) ON DELETE RESTRICT,
    -- The test belongs to the same department (ownership consistency, plan §2.3).
    CONSTRAINT rollup_build_progress_test_definition_fk
        FOREIGN KEY (test_definition_id, department_id)
        REFERENCES test_definition (id, department_id) ON DELETE RESTRICT
);

COMMENT ON TABLE rollup_build_progress IS
    'One marker per (department, test, Guyana day) whose daily_result_stats rows have been recomputed from the raw '
    'results (step S2.4a). Keys without a marker are rebuilt at startup, which makes the initial and full builds '
    'resumable. Written only by the analytics module''s RollupJdbc.';
COMMENT ON COLUMN rollup_build_progress.department_id IS 'Owning department; every query is scoped by it.';
COMMENT ON COLUMN rollup_build_progress.test_definition_id IS 'The test of the key (same department).';
COMMENT ON COLUMN rollup_build_progress.day IS 'America/Guyana calendar date of the key (as daily_result_stats.day).';
COMMENT ON COLUMN rollup_build_progress.completed_at IS
    'When the key was last recomputed (UTC; the start of the recomputing transaction).';
