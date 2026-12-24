-- V23: restricted departments (plan step S3b.1, decision D54). Owned by the config module.
--
-- A restricted department (Microbiology, from S3b.2) is not covered by an all-departments role unless that role
-- holds RESTRICTED_DEPARTMENT_ACCESS (V24: the Director, not the Admin). The startup config loader keeps the flag in
-- step with the "restricted" field of config/departments/<code>.json, which is required there.
--
-- Existing rows (Haematology/Chemistry, Serology) are not restricted. The default only fills them: it is dropped at
-- once, so every later insert (a migration adding a department, a test fixture) has to state the flag explicitly.
--
-- No index: the department table is small reference data, read whole when an access context is built.

ALTER TABLE department ADD COLUMN restricted boolean NOT NULL DEFAULT false;
ALTER TABLE department ALTER COLUMN restricted DROP DEFAULT;

COMMENT ON COLUMN department.restricted IS
    'true: a restricted department (e.g. Microbiology, D54). All-departments roles cover it only with the '
    'RESTRICTED_DEPARTMENT_ACCESS permission (the Director, not the Admin); department grants in it still apply. '
    'Kept equal to the "restricted" field of the department config file by the startup config loader.';
