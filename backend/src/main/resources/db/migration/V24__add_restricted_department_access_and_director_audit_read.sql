-- V24: the RESTRICTED_DEPARTMENT_ACCESS permission, and the Director's grants of it and of AUDIT_READ (plan step
-- S3b.1, decisions D50, D54 and D55). Owned by the identity module.
--
-- An all-departments role (Admin, Director) covers a restricted department (department.restricted, V23) only if it
-- holds RESTRICTED_DEPARTMENT_ACCESS. Only the Director does: the AMR views are for Microbiology staff and the Director
-- (D50), so the Admin's all-departments grant no longer reaches Microbiology. Department grants (Lab head, Data entry)
-- are unaffected: a grant in a department always covers that department. The id continues the V4 numbering
-- (permissions 01900000-0000-7000-8000-0000000002NN).
--
-- D55: the Director also reads the audit log. AUDIT_READ is department-independent: it is held through an
-- all-departments grant (Admin, Director) and covers the audit log of every department, Microbiology included; the
-- restricted-department rule does not narrow it, and a department grant never gives it.

INSERT INTO permission (id, code, description) VALUES
    ('01900000-0000-7000-8000-000000000213', 'RESTRICTED_DEPARTMENT_ACCESS',
     'See restricted departments (such as Microbiology) through an all-departments role.');

INSERT INTO role_permission (role_id, permission_id)
SELECT r.id, p.id
  FROM role r
  JOIN permission p ON p.code IN ('RESTRICTED_DEPARTMENT_ACCESS', 'AUDIT_READ')
 WHERE r.code = 'DIRECTOR';
