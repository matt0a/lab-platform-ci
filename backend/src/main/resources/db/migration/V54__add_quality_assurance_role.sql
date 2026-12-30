-- Migration add_quality_assurance_role (working name M3.4b): the quality assurance role (main-application plan, stage
-- M3, step M3.4b, section 5a, Errata 3 to section 5a, X1 to X3; decision D324). Owned by the identity module. The
-- version number in this file's name is provisional and is settled at the merge (Amendment 27 (b)); refer to this
-- migration by its description.
--
-- D324: quality assurance staff get a narrower role, not the Admin role: the audit log and account management only,
-- with no reading of results and no export. The code, the display name, the two permissions and the grant form are
-- the main session's proposal in the plan (a technical choice), not the owner's words.
--
-- Role (id continues V4's and add_permissions_and_roles_for_identity_stage's 01900000-0000-7000-8000-0000000003NN,
-- mirrored in Java by identity.internal.SeededRoles.QUALITY_ASSURANCE_ID), granted for all departments only:
--   QUALITY_ASSURANCE    "Quality assurance": AUDIT_READ (the audit log) and USER_ADMIN (account management). Both
--                        permissions are all-departments only, so a holder sees no department, no dashboard, no
--                        result, no QC record and no hub, receives no alert and exports nothing. The scope CHECK and
--                        the composite foreign key of user_department_role refuse a grant of it that names a
--                        department.
--
-- Reference data only: no permission is added, no other role changes, no user is created and the role is granted to
-- no one. No user's version is raised: plan section 5a, errata G7, raises the holders of a role whose permissions
-- change, and this role is new and has no holder (as add_permissions_and_roles_for_identity_stage raised none for its
-- two new roles). No table and no column is added, so no index.
--
-- The comments of role, role.all_departments and user_department_role are rewritten to name the new role; each keeps
-- the description it named before (add_permissions_and_roles_for_identity_stage and the six other roles).

INSERT INTO role (id, code, name, all_departments) VALUES
    ('01900000-0000-7000-8000-000000000307', 'QUALITY_ASSURANCE', 'Quality assurance', true);

-- Its grants, as an explicit list (no wildcards), exactly as plan step M3.4b.
INSERT INTO role_permission (role_id, permission_id)
SELECT r.id, p.id
  FROM (VALUES
        ('QUALITY_ASSURANCE', 'AUDIT_READ'),
        ('QUALITY_ASSURANCE', 'USER_ADMIN')
       ) AS grant_row (role_code, permission_code)
  JOIN role r ON r.code = grant_row.role_code
  JOIN permission p ON p.code = grant_row.permission_code;

COMMENT ON TABLE role IS
    'A named bundle of permissions (Admin, Director, Quality assurance, Lab head, Senior scientist, Data entry, '
    'Viewer). Reference data seeded by V4, add_permissions_and_roles_for_identity_stage and '
    'add_quality_assurance_role.';
COMMENT ON COLUMN role.all_departments IS
    'true: the role applies to every department (Admin, Director, Quality assurance) and is granted without a '
    'department; false: it is granted per department (Lab head, Senior scientist, Data entry, Viewer).';
COMMENT ON TABLE user_department_role IS
    'Grants a role to a user, in one department (Lab head, Senior scientist, Data entry, Viewer) or in all departments '
    '(Admin, Director, Quality assurance: department_id NULL). Read only through IdentityLookup when building the '
    'AccessContext (plan section 2.2).';
