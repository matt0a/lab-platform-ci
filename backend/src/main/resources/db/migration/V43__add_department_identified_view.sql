-- Migration add_department_identified_view (working name M3.8): the identified view of departments (main-application
-- plan, stage M3, step M3.8, section 5a (e); D139). Owned by the config module. The version number in this file's
-- name is provisional and is settled at the merge (Amendment 27 (b)); refer to this migration by its description.
--
-- The identified view is a gate, switched off: the permission IDENTIFIED_VIEW is effective only through a department
-- grant (Lab head, Data entry, Senior scientist) in a department whose identified_view is true; never through an
-- all-departments grant (the Director, the Admin), a department task or a system scope. No names exist yet; the gate
-- comes first. The startup config loader keeps the flag in step with the "identifiedView" field of
-- config/departments/<code>.json, which is required there. No shipped department switches it on until a plan
-- amendment records decision rows 3 and 4 (the Director, through the data protection impact assessment; the head of
-- TB).
--
-- Existing rows (Haematology/Chemistry, Serology, Microbiology) have it off. The default only fills them: it is
-- dropped at once, so every later insert (a migration adding a department, a test fixture) has to state the flag, as
-- the "restricted" and "sealed" flags must be stated.
--
-- No index: the department table is small reference data, read whole when an access context is built.

ALTER TABLE department ADD COLUMN identified_view boolean NOT NULL DEFAULT false;
ALTER TABLE department ALTER COLUMN identified_view DROP DEFAULT;

COMMENT ON COLUMN department.identified_view IS
    'true: the identified view is switched on in this department (main-application plan M3.8, D139). The permission '
    'IDENTIFIED_VIEW is then effective only through a department grant here, never through an all-departments grant, '
    'a department task or a system scope. Kept equal to the "identifiedView" field of the department config file by '
    'the startup config loader. Off in every shipped department.';
