-- grant_import_to_senior_scientist (main-application plan, stage 5, step S5.3a; working name S5.3a. The version in this
-- file's name is provisional under Amendment 27 (b): it is renamed before the merge, and nothing names it).
--
-- The Senior scientist (main-application plan M3.4) gets both import permissions, IMPORT_LOAD and IMPORT_ACCEPT (plan
-- section 5c (i), S5-Q5, as assumed; errata E50 and E51). Both are department-only, so the role gives them in its own
-- department only. No other role changes.
--
-- A role's permissions change here, so the version of every user who holds SENIOR_SCIENTIST is raised by one in the
-- same migration (plan section 5a, errata, G7: a migration that changes role_permission raises the version of every
-- holder of the role, so a grants cache checked against the account's version reloads). Each migration that changes a
-- role raises its holders once; a user raised by an earlier migration just before is raised again here. On an empty
-- database the role has no holder and nothing is raised; the statement is here all the same.

INSERT INTO role_permission (role_id, permission_id)
SELECT r.id, p.id
  FROM (VALUES
        ('SENIOR_SCIENTIST', 'IMPORT_LOAD'),
        ('SENIOR_SCIENTIST', 'IMPORT_ACCEPT')) AS g (role_code, permission_code)
  JOIN role r ON r.code = g.role_code
  JOIN permission p ON p.code = g.permission_code;

-- G7: every holder of a role whose permissions changed above, once each (several grants, one raise).
UPDATE app_user u
   SET version = u.version + 1
 WHERE EXISTS (
        SELECT 1
          FROM user_department_role g
          JOIN role r ON r.id = g.role_id
         WHERE g.user_id = u.id
           AND r.code IN ('SENIOR_SCIENTIST'));
