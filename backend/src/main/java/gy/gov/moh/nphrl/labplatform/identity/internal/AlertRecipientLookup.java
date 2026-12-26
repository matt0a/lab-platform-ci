package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.AlertRecipients;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalog;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * {@link AlertRecipients} from the grants (plan S3.3, D52). A read-only {@link JdbcClient} query of {@code app_user},
 * {@code user_department_role} and {@code role}, allow-listed for native SQL and for the grant table in the architecture
 * tests: it reads identity data only (no department-owned rows), and only for the department of the department task
 * that calls it, which it checks before any SQL runs. Returns user ids and role codes, never login names.
 *
 * <p><b>Restricted departments</b> (S3b.1, D54; privacy review of S3.3, round 1). An all-departments grant (the
 * Director) makes its holder a recipient of a restricted department's alerts only if its role holds
 * {@code RESTRICTED_DEPARTMENT_ACCESS}, the same rule as {@link AccessContext}'s effective permissions. The department's
 * restricted flag comes from the {@code DepartmentCatalog} the access contexts are built with; a department the
 * catalog does not know counts as restricted (fail closed). Lab heads are recipients through their department grant.
 *
 * <p><b>Sealed departments</b> (main-application plan M3.7, section 5a (e)). No all-departments grant covers a sealed
 * department, so a Director account is never a recipient of its alerts, whatever its role holds; its lab heads still
 * are, through their department grant. A department the catalog does not know counts as sealed (fail closed), the
 * rule of {@link AccessContext#forUser}. M2.9's dispatch recheck ({@code AlertEmailJobHandler}) calls this same lookup,
 * so a Director's email queued before a department was sealed is not sent.
 */
@Component
class AlertRecipientLookup implements AlertRecipients {

    private static final String RECIPIENTS_SQL = """
            SELECT DISTINCT ON (u.id) u.id AS user_id, r.code AS role_code
              FROM app_user u
              JOIN user_department_role g ON g.user_id = u.id
              JOIN role r ON r.id = g.role_id
             WHERE u.enabled
               AND ((r.code = 'LAB_HEAD' AND g.department_id = :department)
                    OR (r.code = 'DIRECTOR' AND g.department_id IS NULL
                        AND NOT :sealed
                        AND (NOT :restricted
                             OR EXISTS (SELECT 1 FROM role_permission rp
                                          JOIN permission p ON p.id = rp.permission_id
                                         WHERE rp.role_id = r.id AND p.code = 'RESTRICTED_DEPARTMENT_ACCESS'))))
             ORDER BY u.id, r.code
            """;

    private final JdbcClient jdbc;
    private final AccessContextBuilder accessContexts;

    AlertRecipientLookup(JdbcClient jdbc, AccessContextBuilder accessContexts) {
        this.jdbc = jdbc;
        this.accessContexts = accessContexts;
    }

    @Override
    public List<Recipient> qcAlertRecipients(UUID departmentId) {
        Objects.requireNonNull(departmentId, "departmentId");
        AccessContext access = AccessContextHolder.require();
        if (!(access.scope() instanceof ExecutionScope.DepartmentTaskScope task)
                || !task.departmentId().equals(departmentId)
                || !access.hasPermission(departmentId, Permission.ALERT_READ)) {
            throw new AccessDeniedException("Not permitted in this department.");
        }
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Alert recipients are read inside the alert's transaction.");
        }
        DepartmentCatalog catalog = accessContexts.catalog();
        // Missing from the catalog: sealed (and restricted), so only the department's own lab heads (M3.7).
        boolean sealed = catalog.isSealed(departmentId);
        boolean restricted = !catalog.isUnrestricted(departmentId);
        return jdbc.sql(RECIPIENTS_SQL)
                .param("department", departmentId)
                .param("sealed", sealed)
                .param("restricted", restricted)
                .query((rs, row) -> new Recipient(rs.getObject("user_id", UUID.class), rs.getString("role_code")))
                .list();
    }
}
