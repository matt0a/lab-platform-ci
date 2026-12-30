-- Four permissions and two roles for the identity stage (main-application plan M3.4; decisions D36, D40, D139).
-- Owned by the identity module. Reference data, plus the version of the users whose roles change (below): no user is
-- created, granted or removed here. This migration is named by its description,
-- add_permissions_and_roles_for_identity_stage; its version number is settled when it merges (plan Amendment 27 (b)).
--
-- Permissions (ids continue the V4 and V24 numbering 01900000-0000-7000-8000-0000000002NN):
--   USER_ADMIN           manage accounts and grants; held only through an all-departments grant (the Admin).
--   RESULT_VERIFY        verify a result someone else entered, in one department (Lab head, Senior scientist).
--   IDENTIFIED_VIEW      the identified view of D139; held only through a department grant, and switched off for
--                        everyone in the application until the department flag of plan step M3.8 exists.
--   IDENTITY_STORE_READ  read the separate patient identity store of D40; no role holds it yet.
--
-- Roles (ids continue 01900000-0000-7000-8000-0000000003NN, mirrored in Java by identity.internal.SeededRoles), both
-- granted per department:
--   SENIOR_SCIENTIST     a department's working scientist: registers, enters, reads, verifies, QC including
--                        corrective actions, dashboards; no exports, alerts or AI (those stay with the Lab head).
--   VIEWER               a department's dashboards only.
--
-- What happens to existing rows: the four existing roles and every existing grant stay. Users with an ADMIN grant gain
-- USER_ADMIN; users with a LAB_HEAD grant gain RESULT_VERIFY and IDENTIFIED_VIEW; users with a DATA_ENTRY grant gain
-- IDENTIFIED_VIEW; the Director is unchanged. IDENTIFIED_VIEW has no effect anywhere while it is switched off, and
-- nothing in the application uses RESULT_VERIFY or USER_ADMIN yet. On an empty database the same rows are written.
--
-- A role's permissions change here, so the version of every user who holds ADMIN, LAB_HEAD or DATA_ENTRY is raised by
-- one in the same migration (plan section 5a, errata, G7: a migration that changes role_permission raises the version
-- of every holder of the role, so a grants cache checked against the account's version reloads). The two new roles
-- have no holders yet. Nothing else about those users changes.

INSERT INTO permission (id, code, description) VALUES
    ('01900000-0000-7000-8000-000000000214', 'USER_ADMIN',
     'Manage user accounts and their role grants (all-departments grants only).'),
    ('01900000-0000-7000-8000-000000000215', 'RESULT_VERIFY',
     'Verify results in a department that someone else entered.'),
    ('01900000-0000-7000-8000-000000000216', 'IDENTIFIED_VIEW',
     'See identified patient details in a department where that view is switched on (department grants only).'),
    ('01900000-0000-7000-8000-000000000217', 'IDENTITY_STORE_READ',
     'Read the separate patient identity store.');

INSERT INTO role (id, code, name, all_departments) VALUES
    ('01900000-0000-7000-8000-000000000305', 'SENIOR_SCIENTIST', 'Senior scientist', false),
    ('01900000-0000-7000-8000-000000000306', 'VIEWER',           'Viewer',           false);

-- The new grants, as explicit lists (no wildcards), exactly as plan step M3.4.
INSERT INTO role_permission (role_id, permission_id)
SELECT r.id, p.id
  FROM (VALUES
        -- Senior scientist (per department).
        ('SENIOR_SCIENTIST', 'SAMPLE_REGISTER'), ('SENIOR_SCIENTIST', 'RESULT_ENTER'),
        ('SENIOR_SCIENTIST', 'RESULT_READ'), ('SENIOR_SCIENTIST', 'RESULT_VERIFY'),
        ('SENIOR_SCIENTIST', 'DASHBOARD_READ'), ('SENIOR_SCIENTIST', 'QC_ENTER'), ('SENIOR_SCIENTIST', 'QC_READ'),
        ('SENIOR_SCIENTIST', 'QC_CORRECTIVE_ACTION'), ('SENIOR_SCIENTIST', 'IDENTIFIED_VIEW'),
        -- Viewer (per department).
        ('VIEWER', 'DASHBOARD_READ'),
        -- Existing roles: the Admin administers users (D36 keeps it free of lab-data writes, V10); the Lab head
        -- verifies; Lab head and Data entry hold the identified view, which stays off (plan M3.4, (e)).
        ('ADMIN', 'USER_ADMIN'),
        ('LAB_HEAD', 'RESULT_VERIFY'), ('LAB_HEAD', 'IDENTIFIED_VIEW'),
        ('DATA_ENTRY', 'IDENTIFIED_VIEW')
       ) AS grant_row (role_code, permission_code)
  JOIN role r ON r.code = grant_row.role_code
  JOIN permission p ON p.code = grant_row.permission_code;

-- G7: every holder of a role whose permissions changed above, once each (several grants, one raise).
UPDATE app_user u
   SET version = u.version + 1
 WHERE EXISTS (
        SELECT 1
          FROM user_department_role g
          JOIN role r ON r.id = g.role_id
         WHERE g.user_id = u.id
           AND r.code IN ('ADMIN', 'LAB_HEAD', 'DATA_ENTRY'));

COMMENT ON TABLE permission IS
    'A single permission checked by services (e.g. RESULT_ENTER). Reference data seeded by V4, V24 and '
    'add_permissions_and_roles_for_identity_stage (plan section 2.4; main-application plan M3.4).';
COMMENT ON TABLE role IS
    'A named bundle of permissions (Admin, Director, Lab head, Senior scientist, Data entry, Viewer). Reference data '
    'seeded by V4 and add_permissions_and_roles_for_identity_stage.';
COMMENT ON COLUMN role.all_departments IS
    'true: the role applies to every department (Admin, Director) and is granted without a department; '
    'false: it is granted per department (Lab head, Senior scientist, Data entry, Viewer).';
COMMENT ON TABLE user_department_role IS
    'Grants a role to a user, in one department (Lab head, Senior scientist, Data entry, Viewer) or in all departments '
    '(Admin, Director: department_id NULL). Read only through IdentityLookup when building the AccessContext (plan '
    'section 2.2).';
