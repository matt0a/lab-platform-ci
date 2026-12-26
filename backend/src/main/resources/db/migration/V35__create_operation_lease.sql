-- V35: a lease per operation (main-application plan M1.5a, Amendment 4, D158).
--
-- An operation (V9) stays ISSUED until a create commits under it or its user abandons it; it never expires. Its lease
-- says whether the window that holds the save's payload is still trying it: it starts when the key is issued and the
-- window renews it with a heartbeat while an attempt is in flight or a retry is scheduled. A second window abandons an
-- ISSUED operation only once its lease has lapsed (M1.5b). The lease never changes the operation's status by itself.
--
-- One clock: every lease time is written and compared by PostgreSQL (clock_timestamp()), never by the application,
-- the browser or an HTTP header.
--
-- Why a table of its own, not a column on operation: a create holds the operation row (SELECT ... FOR UPDATE) for its
-- whole transaction. A heartbeat must still land meanwhile, so it locks and updates only the lease row; an UPDATE of a
-- lease row whose key columns are unchanged takes no lock on the operation row.
--
-- Lock order: the operation row first (when it is taken at all), then the lease row.
--
-- Department-owned: written and read only through the allow-listed native statements of OperationStore (no JPA
-- entity), each scoped by the operation's user and department, after the service has checked the caller's create
-- permission in that department. Holds ids and a time only: no identifier and no payload. An operation issued before
-- V35 has no lease row and reads as not active.

-- Target of operation_lease_operation_fk: the operation's id, user and department together.
ALTER TABLE operation
    ADD CONSTRAINT operation_id_user_department_key UNIQUE (id, user_id, department_id);

CREATE TABLE operation_lease (
    operation_id  uuid        PRIMARY KEY,
    user_id       uuid        NOT NULL,
    department_id uuid        NOT NULL,
    active_until  timestamptz NOT NULL,
    CONSTRAINT operation_lease_department_fk
        FOREIGN KEY (department_id) REFERENCES department (id) ON DELETE RESTRICT,
    -- The lease belongs to its operation: the same user and the same department.
    CONSTRAINT operation_lease_operation_fk
        FOREIGN KEY (operation_id, user_id, department_id)
        REFERENCES operation (id, user_id, department_id) ON DELETE RESTRICT
);

COMMENT ON TABLE operation_lease IS
    'The lease of one operation (main-application plan M1.5a, D158): while active_until is later than the database '
    'clock, the window that holds the save is still trying it, so another window does not cancel it. Started when the '
    'key is issued, renewed by the window''s heartbeat while the operation is ISSUED. Holds no payloads or '
    'identifiers. Written and read only through OperationStore, scoped by user and department.';
COMMENT ON COLUMN operation_lease.operation_id IS 'The operation (key) this lease belongs to; one lease per operation.';
COMMENT ON COLUMN operation_lease.user_id IS
    'The operation''s user (pinned to it by operation_lease_operation_fk); every statement is scoped by it.';
COMMENT ON COLUMN operation_lease.department_id IS
    'The operation''s department (pinned to it by operation_lease_operation_fk); every statement is scoped by it.';
COMMENT ON COLUMN operation_lease.active_until IS
    'Until when the save counts as still being tried (UTC), always computed by PostgreSQL from clock_timestamp(): '
    'the issue or the latest heartbeat plus the lease (20 s). Never moved earlier by a heartbeat.';

-- The department foreign key's check when a department row is deleted (the lease itself is read by operation_id).
CREATE INDEX operation_lease_department_idx ON operation_lease (department_id);

COMMENT ON INDEX operation_lease_department_idx IS
    'Supports operation_lease_department_fk (ON DELETE RESTRICT on department).';
