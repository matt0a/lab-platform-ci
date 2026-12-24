package gy.gov.moh.nphrl.labplatform.identity;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * Permissions of plan §2.4 (seeded in V4; {@code permission.code} equals the enum name). Roles are bundles of
 * permissions in the database; code always checks permissions, never role names.
 *
 * <p>Spring Security authorities are the plain permission names ({@link #authority()}), so method security reads
 * {@code @PreAuthorize("hasAuthority('RESULT_READ')")}. An authority means "in at least one department"; the
 * department itself is checked in the service with {@link AccessContext#requireDepartment}.
 *
 * <p>Admin is read-only for laboratory data (D36, V10): it holds none of the four lab-data write permissions.
 *
 * <table>
 *   <caption>Plan §2.4</caption>
 *   <tr><th>Permission</th><th>Admin</th><th>Director</th><th>Lab head</th><th>Data entry</th></tr>
 *   <tr><td>SAMPLE_REGISTER</td><td></td><td></td><td>yes</td><td>yes</td></tr>
 *   <tr><td>RESULT_ENTER</td><td></td><td></td><td>yes</td><td>yes</td></tr>
 *   <tr><td>RESULT_READ</td><td>yes</td><td>yes</td><td>yes</td><td>yes</td></tr>
 *   <tr><td>DASHBOARD_READ</td><td>yes</td><td>yes</td><td>yes</td><td>yes</td></tr>
 *   <tr><td>HUB_READ</td><td>yes</td><td>yes</td><td></td><td></td></tr>
 *   <tr><td>QC_ENTER</td><td></td><td></td><td>yes</td><td>yes</td></tr>
 *   <tr><td>QC_READ</td><td>yes</td><td>yes</td><td>yes</td><td>yes</td></tr>
 *   <tr><td>QC_CORRECTIVE_ACTION</td><td></td><td></td><td>yes</td><td></td></tr>
 *   <tr><td>EXPORT</td><td>yes</td><td>yes</td><td>yes</td><td></td></tr>
 *   <tr><td>ALERT_READ</td><td>yes</td><td>yes</td><td>yes</td><td></td></tr>
 *   <tr><td>AUDIT_READ</td><td>yes</td><td>yes</td><td></td><td></td></tr>
 *   <tr><td>AI_ASK</td><td>yes</td><td>yes</td><td>yes</td><td></td></tr>
 *   <tr><td>RESTRICTED_DEPARTMENT_ACCESS</td><td></td><td>yes</td><td></td><td></td></tr>
 *   <tr><td>IMPORT_LOAD</td><td></td><td></td><td>yes</td><td>yes</td></tr>
 *   <tr><td>IMPORT_ACCEPT</td><td></td><td></td><td>yes</td><td></td></tr>
 * </table>
 *
 * <p>{@link #RESTRICTED_DEPARTMENT_ACCESS} (S3b.1, V24) is not a permission to do anything: it lets an
 * all-departments grant cover restricted departments ({@link AccessContext}). Only the Director holds it.
 *
 * <p>{@link #AUDIT_READ} is department-independent (D55, V24): the Admin and the Director read the audit log of every
 * department, restricted ones included. Audit reads check it with {@link AccessContext#hasGlobalPermission}, so only
 * an all-departments grant gives it, and the restricted-department rule does not narrow it.
 */
public enum Permission {
    SAMPLE_REGISTER,
    RESULT_ENTER,
    RESULT_READ,
    DASHBOARD_READ,
    HUB_READ,
    QC_ENTER,
    QC_READ,
    QC_CORRECTIVE_ACTION,
    EXPORT,
    ALERT_READ,
    AUDIT_READ,
    AI_ASK,
    /**
     * Lets an all-departments grant (Director) cover restricted departments such as Microbiology (S3b.1, D54). An
     * all-departments grant without it (Admin) covers only the departments that are not restricted.
     */
    RESTRICTED_DEPARTMENT_ACCESS,
    /**
     * Load results from a file in a department: upload, read the preview, discard one's own load (main-application
     * plan stage 5, S5.3, migration {@code create_import_batch_and_row}). Data entry and Lab head; never the Admin or
     * the Director (D36). Department-level only.
     */
    IMPORT_LOAD,
    /**
     * Accept or reverse a load of results in a department, and discard any load there (stage 5, S5.3). Lab head only;
     * never the Admin or the Director (D36). Department-level only.
     */
    IMPORT_ACCEPT;

    /**
     * Permissions that make sense inside one department, i.e. everything except the cross-department ones
     * ({@link #AUDIT_READ}, {@link #HUB_READ}, {@link #AI_ASK}, {@link #RESTRICTED_DEPARTMENT_ACCESS}). The most a
     * department task scope may hold.
     */
    public static final Set<Permission> DEPARTMENT_LEVEL = Collections.unmodifiableSet(
            EnumSet.complementOf(EnumSet.of(AUDIT_READ, HUB_READ, AI_ASK, RESTRICTED_DEPARTMENT_ACCESS)));

    /**
     * Permissions only an all-departments grant gives (D55, S3b.1): {@link #AUDIT_READ} (the audit log of every
     * department) and {@link #RESTRICTED_DEPARTMENT_ACCESS} (coverage of restricted departments). A department grant
     * whose role holds one of them does not give it ({@link AccessContext#forUser}).
     */
    public static final Set<Permission> GLOBAL_ONLY =
            Collections.unmodifiableSet(EnumSet.of(AUDIT_READ, RESTRICTED_DEPARTMENT_ACCESS));

    /** The Spring Security authority for this permission: its plain name, e.g. {@code RESULT_READ}. */
    public String authority() {
        return name();
    }

    /**
     * The permission with this database code; empty for an unknown code (which then grants nothing).
     */
    public static Optional<Permission> fromCode(String code) {
        if (code == null) {
            return Optional.empty();
        }
        for (Permission permission : values()) {
            if (permission.name().equals(code)) {
                return Optional.of(permission);
            }
        }
        return Optional.empty();
    }
}
