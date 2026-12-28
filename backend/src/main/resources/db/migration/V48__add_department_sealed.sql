-- Migration add_department_sealed (working name M3.6): the sealed tier of departments (main-application plan,
-- stage M3, step M3.6, section 5a (e)). Owned by the config module.
--
-- A sealed department is also restricted (the CHECK below). No all-departments grant covers it, the Director's
-- included: only department grants in it do. Callers outside it are told nothing more than for a department that
-- does not exist, and lists never name it. The startup config loader keeps the flag in step with the "sealed" field of
-- config/departments/<code>.json, which is required there. No shipped department is sealed until a plan amendment
-- records decision row 15 (the HLA tier).
--
-- Existing rows (Haematology/Chemistry, Serology, Microbiology) are not sealed. The default only fills them: it is
-- dropped at once, so every later insert (a migration adding a department, a test fixture) has to state the flag, as
-- V23 does for "restricted".
--
-- No index: the department table is small reference data, read whole when an access context is built.

ALTER TABLE department ADD COLUMN sealed boolean NOT NULL DEFAULT false;
ALTER TABLE department ALTER COLUMN sealed DROP DEFAULT;
ALTER TABLE department ADD CONSTRAINT department_sealed_is_restricted CHECK (NOT sealed OR restricted);

COMMENT ON COLUMN department.sealed IS
    'true: a sealed department (main-application plan M3.6). Always also restricted (CHECK '
    'department_sealed_is_restricted). No all-departments grant covers it, not even one holding '
    'RESTRICTED_DEPARTMENT_ACCESS; only department grants in it do, and callers outside it are told it does not exist. '
    'Kept equal to the "sealed" field of the department config file by the startup config loader.';
