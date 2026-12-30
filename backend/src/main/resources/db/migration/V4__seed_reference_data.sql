-- V4: reference data: the two MVP departments, the permissions and the four roles (plan §2.4, step S1.3).
--
-- No users: they are created by the dev-only seeder (S1.5) with passwords from .env. No test definitions or
-- form schemas: the startup config loader (S1.7) creates them from config/.
--
-- Fixed ids so code and tests can reference these rows. They are UUIDv7-shaped literals (version nibble 7,
-- variant 8) with a fixed timestamp prefix 01900000-0000 and a readable suffix:
--   departments  01900000-0000-7000-8000-0000000001NN
--   permissions  01900000-0000-7000-8000-0000000002NN
--   roles        01900000-0000-7000-8000-0000000003NN
-- The department and role ids are mirrored in Java by config.SeededDepartments and
-- identity.internal.SeededRoles.

INSERT INTO department (id, code, name, sensitivity) VALUES
    ('01900000-0000-7000-8000-000000000101', 'haem-chem', 'Haematology/Chemistry', 'STANDARD'),
    ('01900000-0000-7000-8000-000000000102', 'serology',  'Serology',              'STANDARD');

INSERT INTO permission (id, code, description) VALUES
    ('01900000-0000-7000-8000-000000000201', 'SAMPLE_REGISTER',      'Register samples in a department.'),
    ('01900000-0000-7000-8000-000000000202', 'RESULT_ENTER',         'Enter test results in a department.'),
    ('01900000-0000-7000-8000-000000000203', 'RESULT_READ',          'View results and test configuration of a department.'),
    ('01900000-0000-7000-8000-000000000204', 'DASHBOARD_READ',       'View department dashboards and metrics.'),
    ('01900000-0000-7000-8000-000000000205', 'HUB_READ',             'View the Director hub across departments.'),
    ('01900000-0000-7000-8000-000000000206', 'QC_ENTER',             'Enter quality control readings.'),
    ('01900000-0000-7000-8000-000000000207', 'QC_READ',              'View quality control lots, runs and charts.'),
    ('01900000-0000-7000-8000-000000000208', 'QC_CORRECTIVE_ACTION', 'Record corrective actions on rejected QC runs.'),
    ('01900000-0000-7000-8000-000000000209', 'EXPORT',               'Download CSV and Excel exports.'),
    ('01900000-0000-7000-8000-000000000210', 'ALERT_READ',           'View and acknowledge alert notifications.'),
    ('01900000-0000-7000-8000-000000000211', 'AUDIT_READ',           'View the audit log.'),
    ('01900000-0000-7000-8000-000000000212', 'AI_ASK',               'Ask questions about aggregate statistics (stretch goal).');

INSERT INTO role (id, code, name, all_departments) VALUES
    ('01900000-0000-7000-8000-000000000301', 'ADMIN',      'Administrator', true),
    ('01900000-0000-7000-8000-000000000302', 'DIRECTOR',   'Director',      true),
    ('01900000-0000-7000-8000-000000000303', 'LAB_HEAD',   'Lab head',      false),
    ('01900000-0000-7000-8000-000000000304', 'DATA_ENTRY', 'Data entry',    false);

-- Permission x role matrix, exactly as plan section 2.4 (explicit lists, no wildcards).
INSERT INTO role_permission (role_id, permission_id)
SELECT r.id, p.id
  FROM (VALUES
        -- Admin: every permission.
        ('ADMIN', 'SAMPLE_REGISTER'), ('ADMIN', 'RESULT_ENTER'), ('ADMIN', 'RESULT_READ'),
        ('ADMIN', 'DASHBOARD_READ'), ('ADMIN', 'HUB_READ'), ('ADMIN', 'QC_ENTER'), ('ADMIN', 'QC_READ'),
        ('ADMIN', 'QC_CORRECTIVE_ACTION'), ('ADMIN', 'EXPORT'), ('ADMIN', 'ALERT_READ'),
        ('ADMIN', 'AUDIT_READ'), ('ADMIN', 'AI_ASK'),
        -- Director: read-only across departments, plus exports; no entry, no audit log.
        ('DIRECTOR', 'RESULT_READ'), ('DIRECTOR', 'DASHBOARD_READ'), ('DIRECTOR', 'HUB_READ'),
        ('DIRECTOR', 'QC_READ'), ('DIRECTOR', 'EXPORT'), ('DIRECTOR', 'ALERT_READ'), ('DIRECTOR', 'AI_ASK'),
        -- Lab head: everything in their own department except the hub and the audit log.
        ('LAB_HEAD', 'SAMPLE_REGISTER'), ('LAB_HEAD', 'RESULT_ENTER'), ('LAB_HEAD', 'RESULT_READ'),
        ('LAB_HEAD', 'DASHBOARD_READ'), ('LAB_HEAD', 'QC_ENTER'), ('LAB_HEAD', 'QC_READ'),
        ('LAB_HEAD', 'QC_CORRECTIVE_ACTION'), ('LAB_HEAD', 'EXPORT'), ('LAB_HEAD', 'ALERT_READ'),
        ('LAB_HEAD', 'AI_ASK'),
        -- Data entry: register, enter, read; no corrective actions, exports, alerts or AI.
        ('DATA_ENTRY', 'SAMPLE_REGISTER'), ('DATA_ENTRY', 'RESULT_ENTER'), ('DATA_ENTRY', 'RESULT_READ'),
        ('DATA_ENTRY', 'DASHBOARD_READ'), ('DATA_ENTRY', 'QC_ENTER'), ('DATA_ENTRY', 'QC_READ')
       ) AS grant_row (role_code, permission_code)
  JOIN role r ON r.code = grant_row.role_code
  JOIN permission p ON p.code = grant_row.permission_code;
