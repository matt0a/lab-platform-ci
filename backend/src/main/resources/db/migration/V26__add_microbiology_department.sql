-- V26: the Microbiology department (plan step S3b.2, decisions D50 and D54). Owned by the config module.
--
-- Departments are reference data: the startup config loader only accepts a department file whose code is already a
-- row here, then keeps name, sensitivity and the restricted flag in step with config/departments/micro.json.
--
-- Microbiology is restricted (D54): the Admin's all-departments grant does not cover it, the Director's does (through
-- RESTRICTED_DEPARTMENT_ACCESS, V24); Microbiology's own Lab head and Data entry grants apply as usual. The flag is
-- stated explicitly because V23 left department.restricted without a default.
--
-- The id continues the V4 numbering (departments 01900000-0000-7000-8000-0000000001NN) and is mirrored in Java by
-- config.SeededDepartments.MICRO_ID. No tests or dashboard yet: the culture test arrives with S3b.4, the dashboard
-- with S3b.9a.

INSERT INTO department (id, code, name, sensitivity, restricted) VALUES
    ('01900000-0000-7000-8000-000000000103', 'micro', 'Microbiology', 'STANDARD', true);
