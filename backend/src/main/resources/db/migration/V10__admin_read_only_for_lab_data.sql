-- V10: the Admin role is read-only for laboratory data (Decision D36, plan step S1.13b).
--
-- Separation of duties: whoever manages accounts cannot create records. Admin loses the four lab-data write
-- permissions it had from V4: registering samples, entering results, entering QC readings and recording corrective
-- actions. Every other Admin permission (reads, dashboards, the hub, exports, alerts, the audit log, AI) stays. The
-- plan section 2.4 matrix and identity.Permission are updated to match.

DELETE FROM role_permission rp
 USING role r, permission p
 WHERE rp.role_id = r.id
   AND rp.permission_id = p.id
   AND r.code = 'ADMIN'
   AND p.code IN ('SAMPLE_REGISTER', 'RESULT_ENTER', 'QC_ENTER', 'QC_CORRECTIVE_ACTION');
