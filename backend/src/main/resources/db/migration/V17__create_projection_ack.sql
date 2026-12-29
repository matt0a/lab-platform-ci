-- V17: confirmation that one saved result has reached the daily rollups (plan step S2.4b). Owned by the analytics
-- module.
--
-- The row is created with completed_at NULL (PENDING) in the transaction that saves the result, so an event id is
-- known exactly when its result committed. The rollup handler sets completed_at (DONE) in the same transaction as its
-- recompute, which runs under the key's lock after the result committed and therefore includes that result.
-- GET /api/v1/projections/{eventId} reads it, restricted to the caller's departments.
--
-- Holds no patient data: the id of a domain event, a department and a time.
--
-- Department scoping and the primary key exception: as daily_result_stats (V13): written and read only through the
-- allow-listed RollupJdbc with department_id = ANY(:allowed), no JPA entity; the event id is the natural identity.

CREATE TABLE projection_ack (
    event_id      uuid        NOT NULL,
    department_id uuid        NOT NULL,
    completed_at  timestamptz,
    CONSTRAINT projection_ack_pkey PRIMARY KEY (event_id),
    CONSTRAINT projection_ack_department_fk
        FOREIGN KEY (department_id) REFERENCES department (id) ON DELETE RESTRICT
);

COMMENT ON TABLE projection_ack IS
    'One row per saved result (ResultRecorded event, step S2.4b): pending until the rollup handler has recomputed the '
    'result''s key. Answers GET /api/v1/projections/{eventId}. Written only by the analytics module''s RollupJdbc.';
COMMENT ON COLUMN projection_ack.event_id IS 'The eventId of the ResultRecorded event, returned when the result is saved.';
COMMENT ON COLUMN projection_ack.department_id IS 'Department of the saved result; every query is scoped by it.';
COMMENT ON COLUMN projection_ack.completed_at IS
    'When the rollups first included the result (UTC); NULL while the update is pending.';
