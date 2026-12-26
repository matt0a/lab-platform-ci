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
 * <p>Admin is read-only for laboratory data (D36, V10): it holds none of the lab-data write permissions.
 *
 * <table>
 *   <caption>Plan §2.4, with main-application plan M3.4 (migration
 *       add_permissions_and_roles_for_identity_stage), stage 5, S5.3 and S5.3a (migrations
 *       create_import_batch_and_row and grant_import_to_senior_scientist) and M3.4b (migration
 *       add_quality_assurance_role, D324): the roles as seeded</caption>
 *   <tr><th>Permission</th><th>Admin</th><th>Director</th><th>Quality assurance</th><th>Lab head</th>
 *       <th>Senior scientist</th><th>Data entry</th><th>Viewer</th></tr>
 *   <tr><td>SAMPLE_REGISTER</td><td></td><td></td><td></td><td>yes</td><td>yes</td><td>yes</td><td></td></tr>
 *   <tr><td>RESULT_ENTER</td><td></td><td></td><td></td><td>yes</td><td>yes</td><td>yes</td><td></td></tr>
 *   <tr><td>RESULT_READ</td><td>yes</td><td>yes</td><td></td><td>yes</td><td>yes</td><td>yes</td><td></td></tr>
 *   <tr><td>RESULT_VERIFY</td><td></td><td></td><td></td><td>yes</td><td>yes</td><td></td><td></td></tr>
 *   <tr><td>DASHBOARD_READ</td><td>yes</td><td>yes</td><td></td><td>yes</td><td>yes</td><td>yes</td><td>yes</td></tr>
 *   <tr><td>HUB_READ</td><td>yes</td><td>yes</td><td></td><td></td><td></td><td></td><td></td></tr>
 *   <tr><td>QC_ENTER</td><td></td><td></td><td></td><td>yes</td><td>yes</td><td>yes</td><td></td></tr>
 *   <tr><td>QC_READ</td><td>yes</td><td>yes</td><td></td><td>yes</td><td>yes</td><td>yes</td><td></td></tr>
 *   <tr><td>QC_CORRECTIVE_ACTION</td><td></td><td></td><td></td><td>yes</td><td>yes</td><td></td><td></td></tr>
 *   <tr><td>EXPORT</td><td>yes</td><td>yes</td><td></td><td>yes</td><td></td><td></td><td></td></tr>
 *   <tr><td>ALERT_READ</td><td>yes</td><td>yes</td><td></td><td>yes</td><td></td><td></td><td></td></tr>
 *   <tr><td>AUDIT_READ</td><td>yes</td><td>yes</td><td>yes</td><td></td><td></td><td></td><td></td></tr>
 *   <tr><td>AI_ASK</td><td>yes</td><td>yes</td><td></td><td>yes</td><td></td><td></td><td></td></tr>
 *   <tr><td>RESTRICTED_DEPARTMENT_ACCESS</td><td></td><td>yes</td><td></td><td></td><td></td><td></td><td></td></tr>
 *   <tr><td>USER_ADMIN</td><td>yes</td><td></td><td>yes</td><td></td><td></td><td></td><td></td></tr>
 *   <tr><td>IDENTIFIED_VIEW</td><td></td><td></td><td></td><td>yes (off)</td><td>yes (off)</td><td>yes (off)</td>
 *       <td></td></tr>
 *   <tr><td>IDENTITY_STORE_READ</td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
 *   <tr><td>IMPORT_LOAD</td><td></td><td></td><td></td><td>yes</td><td>yes</td><td>yes</td><td></td></tr>
 *   <tr><td>IMPORT_ACCEPT</td><td></td><td></td><td></td><td>yes</td><td>yes</td><td></td><td></td></tr>
 * </table>
 *
 * <p>Admin, Director and Quality assurance are all-departments roles; the others are granted per department. Quality
 * assurance (M3.4b, D324) holds only {@link #AUDIT_READ} and {@link #USER_ADMIN}, both {@link #GLOBAL_ONLY}, so it
 * sees no department: no dashboard, result, sample, QC record or hub, no alert and no export.
 *
 * <p>{@link #RESTRICTED_DEPARTMENT_ACCESS} (S3b.1, V24) is not a permission to do anything: it lets an
 * all-departments grant cover restricted departments ({@link AccessContext}). Only the Director holds it.
 *
 * <p>{@link #AUDIT_READ} is department-independent (D55, V24): the Admin, the Director and (M3.4b, D324) Quality
 * assurance read the audit log of every department, restricted ones included. Audit reads check it with
 * {@link AccessContext#hasGlobalPermission}, so only an all-departments grant gives it, and the restricted-department
 * rule does not narrow it.
 *
 * <p>{@link #IDENTIFIED_VIEW} is held by three department roles but is <em>off</em> in every shipped department: since
 * the identified-view gate (main-application plan M3.8) {@link AccessContext#forUser} yields it only through a
 * department grant in a department whose configuration sets {@code identifiedView: true}, which none does until a plan
 * amendment records decision rows 3 and 4. Checks go through {@link IdentifiedViewGate}.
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
     * Manage user accounts and their grants (main-application plan M3.4; used from M3.29). Held by the Admin and
     * (M3.4b, D324) Quality assurance, and only through an all-departments grant ({@link #GLOBAL_ONLY}).
     */
    USER_ADMIN,
    /**
     * Verify a result in a department (M3.4). A result is verified by a second person: never by whoever entered
     * it ({@code SecondPerson}, M3.5). The verification workflow itself belongs to each department's stage.
     */
    RESULT_VERIFY,
    /**
     * See identified patient details on a department's screens (D139; M3.4). Only through a department grant
     * ({@link #DEPARTMENT_ONLY}), and only in a department whose identified view is switched on (M3.8); off in every
     * shipped department.
     */
    IDENTIFIED_VIEW,
    /**
     * Read the separate patient identity store (D40; M3.4). No role holds it yet; whoever holds it may not also
     * hold {@link #RESULT_READ} through an all-departments grant (M3.5).
     */
    IDENTITY_STORE_READ,
    /**
     * Load results from a file in a department: upload, read the preview, discard one's own load (main-application
     * plan stage 5, S5.3, migration {@code create_import_batch_and_row}). Data entry, Lab head and (S5.3a, migration
     * {@code grant_import_to_senior_scientist}) Senior scientist; never the Admin, the Director or the Viewer (D36). A
     * laboratory-data write ({@link SeparationOfDuties#LAB_DATA_WRITES}) and department-only
     * ({@link #DEPARTMENT_ONLY}): plan section 5c (i), errata E50 and E51.
     */
    IMPORT_LOAD,
    /**
     * Accept or reverse a load of results in a department, and discard any load there (stage 5, S5.3). Lab head and
     * (S5.3a) Senior scientist; never Data entry, the Admin, the Director or the Viewer (D36). A laboratory-data write
     * and department-only, as {@link #IMPORT_LOAD}.
     */
    IMPORT_ACCEPT;

    /**
     * Permissions that make sense inside one department and that a department task scope may hold: everything except
     * the cross-department ones ({@link #AUDIT_READ}, {@link #HUB_READ}, {@link #AI_ASK},
     * {@link #RESTRICTED_DEPARTMENT_ACCESS}, {@link #USER_ADMIN}), the patient identity store
     * ({@link #IDENTITY_STORE_READ}) and the identified view ({@link #IDENTIFIED_VIEW}, never held by a task: M3.8). The
     * most a department task scope may hold.
     */
    public static final Set<Permission> DEPARTMENT_LEVEL = Collections.unmodifiableSet(EnumSet.complementOf(EnumSet.of(
            AUDIT_READ,
            HUB_READ,
            AI_ASK,
            RESTRICTED_DEPARTMENT_ACCESS,
            USER_ADMIN,
            IDENTITY_STORE_READ,
            IDENTIFIED_VIEW)));

    /**
     * Permissions only an all-departments grant gives (D55, S3b.1, M3.4): {@link #AUDIT_READ} (the audit log of every
     * department), {@link #RESTRICTED_DEPARTMENT_ACCESS} (coverage of restricted departments) and {@link #USER_ADMIN}
     * (user administration). A department grant whose role holds one of them does not give it
     * ({@link AccessContext#forUser}).
     */
    public static final Set<Permission> GLOBAL_ONLY =
            Collections.unmodifiableSet(EnumSet.of(AUDIT_READ, RESTRICTED_DEPARTMENT_ACCESS, USER_ADMIN));

    /**
     * Permissions only a department grant gives (M3.4): {@link #IDENTIFIED_VIEW}, and (stage 5, plan section 5c (i),
     * errata E50 and E51) {@link #IMPORT_LOAD} and {@link #IMPORT_ACCEPT}, so neither can be held through a
     * laboratory-wide grant. An all-departments grant whose role holds one of them does not give it
     * ({@link AccessContext#forUser}). The two import permissions stay in {@link #DEPARTMENT_LEVEL}: a department task
     * scope may hold them.
     */
    public static final Set<Permission> DEPARTMENT_ONLY =
            Collections.unmodifiableSet(EnumSet.of(IDENTIFIED_VIEW, IMPORT_LOAD, IMPORT_ACCEPT));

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
