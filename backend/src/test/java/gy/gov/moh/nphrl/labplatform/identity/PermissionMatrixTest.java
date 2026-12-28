package gy.gov.moh.nphrl.labplatform.identity;

import static gy.gov.moh.nphrl.labplatform.identity.Permission.AI_ASK;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.ALERT_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.AUDIT_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.DASHBOARD_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.EXPORT;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.HUB_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.IDENTIFIED_VIEW;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.IDENTITY_STORE_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.IMPORT_ACCEPT;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.IMPORT_LOAD;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.QC_CORRECTIVE_ACTION;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.QC_ENTER;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.QC_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.RESTRICTED_DEPARTMENT_ACCESS;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.RESULT_ENTER;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.RESULT_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.RESULT_VERIFY;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.SAMPLE_REGISTER;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.USER_ADMIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

/**
 * Service-layer permission checks for the plan §2.4 matrix (no Spring context). The matrix is written out here
 * independently of the V4 seed (which {@code PermissionMatrixIT} checks against the same table), and each role's
 * {@link AccessContext} is built from grants shaped like the seeded ones: Admin and Director on all departments,
 * Lab head and Data entry on one department, with the two MVP departments (neither restricted) as the catalog.
 * Restricted departments and mixed grants: {@code EffectivePermissionsTest}.
 */
class PermissionMatrixTest {

    private static final UUID HAEM_CHEM = UUID.fromString("01900000-0000-7000-8000-000000000101");
    private static final UUID SEROLOGY = UUID.fromString("01900000-0000-7000-8000-000000000102");

    /** The two MVP departments, neither restricted. */
    static final DepartmentCatalog CATALOG = DepartmentCatalog.unrestricted(List.of(HAEM_CHEM, SEROLOGY));

    /**
     * D36 (V10): no lab-data write; (S3b.1, V24) no RESTRICTED_DEPARTMENT_ACCESS; (main-application plan M3.4)
     * USER_ADMIN, and no RESULT_VERIFY, IDENTIFIED_VIEW or IDENTITY_STORE_READ. Written out, so a new permission is
     * never given to the Admin by default in this test.
     */
    static final Set<Permission> ADMIN = EnumSet.of(
            RESULT_READ, DASHBOARD_READ, HUB_READ, QC_READ, EXPORT, ALERT_READ, AUDIT_READ, AI_ASK, USER_ADMIN);

    /** S3b.1 (V24): the Director also holds RESTRICTED_DEPARTMENT_ACCESS and (D55) AUDIT_READ. */
    static final Set<Permission> DIRECTOR = EnumSet.of(
            RESULT_READ,
            DASHBOARD_READ,
            HUB_READ,
            QC_READ,
            EXPORT,
            ALERT_READ,
            AUDIT_READ,
            AI_ASK,
            RESTRICTED_DEPARTMENT_ACCESS);

    /**
     * The Lab head's effective permissions in its department: with RESULT_VERIFY (M3.4); without IDENTIFIED_VIEW,
     * which the role holds ({@link #LAB_HEAD_ROLE}) but which is off in every department without the identified-view
     * flag (M3.8), every shipped one and every department of this test's catalogs.
     */
    static final Set<Permission> LAB_HEAD = EnumSet.of(
            SAMPLE_REGISTER,
            RESULT_ENTER,
            RESULT_READ,
            RESULT_VERIFY,
            DASHBOARD_READ,
            QC_ENTER,
            QC_READ,
            QC_CORRECTIVE_ACTION,
            EXPORT,
            ALERT_READ,
            AI_ASK,
            // Stage 5, S5.3 (plan 5c (i), S5-Q5): a lab head loads files and accepts or reverses loads.
            IMPORT_LOAD,
            IMPORT_ACCEPT);

    /**
     * Data entry's effective permissions: unchanged by M3.4 (its IDENTIFIED_VIEW is off); with IMPORT_LOAD from
     * stage 5, S5.3 (loads files: upload, preview, discard its own; does not accept them).
     */
    static final Set<Permission> DATA_ENTRY =
            EnumSet.of(SAMPLE_REGISTER, RESULT_ENTER, RESULT_READ, DASHBOARD_READ, QC_ENTER, QC_READ, IMPORT_LOAD);

    /**
     * Senior scientist's effective permissions (M3.4), without the IDENTIFIED_VIEW its role holds; with both import
     * permissions from stage 5, S5.3a (migration grant_import_to_senior_scientist).
     */
    static final Set<Permission> SENIOR_SCIENTIST = EnumSet.of(
            SAMPLE_REGISTER,
            RESULT_ENTER,
            RESULT_READ,
            RESULT_VERIFY,
            DASHBOARD_READ,
            QC_ENTER,
            QC_READ,
            QC_CORRECTIVE_ACTION,
            IMPORT_LOAD,
            IMPORT_ACCEPT);

    /** Viewer (M3.4): a department's dashboards only. */
    static final Set<Permission> VIEWER = EnumSet.of(DASHBOARD_READ);

    /**
     * Quality assurance (main-application plan M3.4b, D324): the audit log and account management only, granted for
     * all departments. Written out, as every column here is.
     */
    static final Set<Permission> QUALITY_ASSURANCE = EnumSet.of(AUDIT_READ, USER_ADMIN);

    /** The roles as M3.4's migration seeds them: the three department roles that hold the identified view (off). */
    static final Set<Permission> LAB_HEAD_ROLE = withIdentifiedView(LAB_HEAD);

    static final Set<Permission> DATA_ENTRY_ROLE = withIdentifiedView(DATA_ENTRY);

    static final Set<Permission> SENIOR_SCIENTIST_ROLE = withIdentifiedView(SENIOR_SCIENTIST);

    private final AccessContext admin = allDepartments(ADMIN);
    private final AccessContext director = allDepartments(DIRECTOR);
    private final AccessContext haemChemHead = inDepartment(HAEM_CHEM, LAB_HEAD);
    private final AccessContext serologyEntry = inDepartment(SEROLOGY, DATA_ENTRY);

    @Test
    void permissionEnumHasExactlyThePlanPermissionsWithPlainNameAuthorities() {
        assertThat(Arrays.stream(Permission.values()).map(Permission::name))
                .containsExactlyInAnyOrder(
                        "SAMPLE_REGISTER",
                        "RESULT_ENTER",
                        "RESULT_READ",
                        "DASHBOARD_READ",
                        "HUB_READ",
                        "QC_ENTER",
                        "QC_READ",
                        "QC_CORRECTIVE_ACTION",
                        "EXPORT",
                        "ALERT_READ",
                        "AUDIT_READ",
                        "AI_ASK",
                        "RESTRICTED_DEPARTMENT_ACCESS",
                        "USER_ADMIN",
                        "RESULT_VERIFY",
                        "IDENTIFIED_VIEW",
                        "IDENTITY_STORE_READ",
                        "IMPORT_LOAD",
                        "IMPORT_ACCEPT");
        for (Permission permission : Permission.values()) {
            assertThat(permission.authority()).isEqualTo(permission.name());
            assertThat(Permission.fromCode(permission.name())).contains(permission);
        }
        assertThat(Permission.fromCode("NOT_A_PERMISSION")).isEmpty();
        assertThat(Permission.fromCode(null)).isEmpty();
    }

    /**
     * The three scoping sets of {@link Permission}, written out from the plan (S3b.1, D55, M3.4; stage 5's two import
     * permissions are department-only and department-level, plan section 5c (i), errata E50 and E51): several tests build
     * their expectations from {@code Permission.GLOBAL_ONLY} (the {@code inDepartment} helpers here and in
     * {@code RestrictedDepartmentSupport}, {@code EffectivePermissionsTest}), which would follow a change to the code
     * unseen. This pins them, and makes a new permission's place in {@code DEPARTMENT_LEVEL} (the complement of a list,
     * so a new constant falls in it by default) a decision (code review of unit M3-U2, round 2).
     */
    @Test
    void theScopingSetsAreThePlanSets() {
        assertThat(Permission.GLOBAL_ONLY)
                .as("only an all-departments grant gives these")
                .containsExactlyInAnyOrder(AUDIT_READ, RESTRICTED_DEPARTMENT_ACCESS, USER_ADMIN);
        assertThat(Permission.DEPARTMENT_ONLY)
                .as("only a department grant gives these")
                .containsExactlyInAnyOrder(IDENTIFIED_VIEW, IMPORT_LOAD, IMPORT_ACCEPT);
        assertThat(Permission.DEPARTMENT_LEVEL)
                .as("the most a department task scope may hold")
                .containsExactlyInAnyOrder(
                        SAMPLE_REGISTER,
                        RESULT_ENTER,
                        RESULT_READ,
                        DASHBOARD_READ,
                        QC_ENTER,
                        QC_READ,
                        QC_CORRECTIVE_ACTION,
                        EXPORT,
                        ALERT_READ,
                        RESULT_VERIFY,
                        IMPORT_LOAD,
                        IMPORT_ACCEPT);
    }

    /** D55 (S3b.1): the Director reads the audit log, but still enters nothing. */
    @Test
    void directorReadsTheAuditLogButLacksResultEntryAnywhere() {
        assertThatCode(() -> director.requirePermission(AUDIT_READ)).doesNotThrowAnyException();
        assertThatCode(() -> director.requireGlobalPermission(AUDIT_READ)).doesNotThrowAnyException();
        assertThatThrownBy(() -> director.requireDepartment(HAEM_CHEM, RESULT_ENTER))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> director.requireDepartment(SEROLOGY, RESULT_ENTER))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> director.requireDepartment(SEROLOGY, SAMPLE_REGISTER))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> director.requireDepartment(SEROLOGY, QC_CORRECTIVE_ACTION))
                .isInstanceOf(AccessDeniedException.class);
    }

    /**
     * Stage 5, S5.3 (plan 5c (i)): both import permissions are department-level, so a department task scope may hold
     * them and a department grant gives them, and department-only (errata E50 and E51), so an all-departments grant
     * never gives them. The Lab head and (S5.3a) the Senior scientist hold both in their department; a data entry grant
     * gives loading but not accepting, in its own department only; the Admin, the Director and the Viewer hold neither,
     * anywhere (D36; E51, "Tests added").
     */
    @Test
    void theImportPermissionsArePerDepartmentAndHeldByTheirThreeRolesOnly() {
        assertThat(Permission.DEPARTMENT_LEVEL).contains(IMPORT_LOAD, IMPORT_ACCEPT);
        assertThat(Permission.GLOBAL_ONLY).doesNotContain(IMPORT_LOAD, IMPORT_ACCEPT);
        assertThat(Permission.DEPARTMENT_ONLY).contains(IMPORT_LOAD, IMPORT_ACCEPT);
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY)) {
            for (AccessContext role : List.of(admin, director)) {
                for (Permission permission : List.of(IMPORT_LOAD, IMPORT_ACCEPT)) {
                    assertThatThrownBy(() -> role.requireDepartment(department, permission))
                            .isInstanceOf(AccessDeniedException.class);
                }
            }
        }
        assertThatCode(() -> {
                    haemChemHead.requireDepartment(HAEM_CHEM, IMPORT_LOAD);
                    haemChemHead.requireDepartment(HAEM_CHEM, IMPORT_ACCEPT);
                    serologyEntry.requireDepartment(SEROLOGY, IMPORT_LOAD);
                })
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> serologyEntry.requireDepartment(SEROLOGY, IMPORT_ACCEPT))
                .isInstanceOf(AccessDeniedException.class);
        AccessContext senior = inDepartment(HAEM_CHEM, SENIOR_SCIENTIST_ROLE);
        assertThat(senior.permissionsIn(HAEM_CHEM)).contains(IMPORT_LOAD, IMPORT_ACCEPT);
        assertThat(senior.permissionsIn(SEROLOGY)).doesNotContain(IMPORT_LOAD, IMPORT_ACCEPT);
        AccessContext viewer = inDepartment(HAEM_CHEM, VIEWER);
        for (AccessContext neither : List.of(admin, director, viewer)) {
            for (UUID department : List.of(HAEM_CHEM, SEROLOGY)) {
                assertThat(neither.permissionsIn(department)).doesNotContain(IMPORT_LOAD, IMPORT_ACCEPT);
            }
            assertThat(neither.hasPermission(IMPORT_LOAD)).isFalse();
            assertThat(neither.hasPermission(IMPORT_ACCEPT)).isFalse();
        }
        assertThatThrownBy(() -> haemChemHead.requireDepartment(SEROLOGY, IMPORT_LOAD))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> serologyEntry.requireDepartment(HAEM_CHEM, IMPORT_LOAD))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void directorReadsHubResultsAndExportsInEveryDepartment() {
        assertThatCode(() -> director.requirePermission(HUB_READ)).doesNotThrowAnyException();
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY)) {
            assertThatCode(() -> {
                        director.requireDepartment(department, RESULT_READ);
                        director.requireDepartment(department, EXPORT);
                        director.requireDepartment(department, QC_READ);
                    })
                    .doesNotThrowAnyException();
        }
        // Main-application plan M3.6: every unsealed catalog department, through the explicit list; no bypass.
        assertThat(director.allDepartments()).isFalse();
        assertThat(director.departmentIds()).containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY);
    }

    @Test
    void dataEntryLacksCorrectiveActionsExportsAndAlerts() {
        assertThatThrownBy(() -> serologyEntry.requireDepartment(SEROLOGY, QC_CORRECTIVE_ACTION))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> serologyEntry.requireDepartment(SEROLOGY, EXPORT))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> serologyEntry.requirePermission(EXPORT)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> serologyEntry.requirePermission(ALERT_READ)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> serologyEntry.requirePermission(HUB_READ)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> serologyEntry.requirePermission(AUDIT_READ)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void departmentRolesWorkOnlyInTheirOwnDepartment() {
        assertThatCode(() -> {
                    serologyEntry.requireDepartment(SEROLOGY, RESULT_ENTER);
                    serologyEntry.requireDepartment(SEROLOGY, SAMPLE_REGISTER);
                    serologyEntry.requireDepartment(SEROLOGY, QC_ENTER);
                })
                .doesNotThrowAnyException();
        for (Permission permission : DATA_ENTRY) {
            assertThatThrownBy(() -> serologyEntry.requireDepartment(HAEM_CHEM, permission))
                    .as("serology data entry in Haem/Chem: %s", permission)
                    .isInstanceOf(AccessDeniedException.class);
        }
        assertThatCode(() -> haemChemHead.requireDepartment(HAEM_CHEM, QC_CORRECTIVE_ACTION))
                .doesNotThrowAnyException();
        for (Permission permission : LAB_HEAD) {
            assertThatThrownBy(() -> haemChemHead.requireDepartment(SEROLOGY, permission))
                    .as("Haem/Chem head in Serology: %s", permission)
                    .isInstanceOf(AccessDeniedException.class);
        }
        assertThat(serologyEntry.allDepartments()).isFalse();
        assertThat(serologyEntry.departmentIds()).containsExactly(SEROLOGY);
        assertThat(serologyEntry.canSeeDepartment(SEROLOGY)).isTrue();
        assertThat(serologyEntry.canSeeDepartment(HAEM_CHEM)).isFalse();
    }

    @Test
    void everyRoleHasExactlyItsMatrixColumn() {
        assertThat(admin.permissions()).isEqualTo(ADMIN);
        assertThat(director.permissions()).isEqualTo(DIRECTOR);
        assertThat(haemChemHead.permissions()).isEqualTo(LAB_HEAD);
        assertThat(serologyEntry.permissions()).isEqualTo(DATA_ENTRY);
        for (Permission permission : Permission.values()) {
            assertThat(director.hasPermission(permission)).isEqualTo(DIRECTOR.contains(permission));
            assertThat(serologyEntry.hasPermission(permission)).isEqualTo(DATA_ENTRY.contains(permission));
            assertThat(haemChemHead.hasPermission(HAEM_CHEM, permission)).isEqualTo(LAB_HEAD.contains(permission));
            assertThat(haemChemHead.hasPermission(SEROLOGY, permission)).isFalse();
        }
        assertThat(admin.permissions().stream().filter(p -> p == AUDIT_READ).collect(Collectors.toSet()))
                .containsExactly(AUDIT_READ);
        for (AccessContext role : List.of(admin, director)) {
            assertThat(role.hasGlobalPermission(AUDIT_READ)).isTrue();
        }
        for (AccessContext role : List.of(haemChemHead, serologyEntry)) {
            assertThat(role.hasGlobalPermission(AUDIT_READ)).isFalse();
            assertThatThrownBy(() -> role.requireGlobalPermission(AUDIT_READ))
                    .isInstanceOf(AccessDeniedException.class);
        }
    }

    /**
     * M3.4: the roles as seeded (the three department roles hold IDENTIFIED_VIEW) give exactly their effective
     * columns, so the identified view is off for every role; the two new roles work in their department only; only the
     * Admin administers users, and only globally.
     */
    @Test
    void theRolesAsSeededGiveTheirEffectiveColumnsWithTheIdentifiedViewOff() {
        AccessContext head = inDepartment(HAEM_CHEM, LAB_HEAD_ROLE);
        AccessContext entry = inDepartment(HAEM_CHEM, DATA_ENTRY_ROLE);
        AccessContext senior = inDepartment(HAEM_CHEM, SENIOR_SCIENTIST_ROLE);
        AccessContext viewer = inDepartment(HAEM_CHEM, VIEWER);

        assertThat(head.permissions()).isEqualTo(LAB_HEAD);
        assertThat(entry.permissions()).isEqualTo(DATA_ENTRY);
        assertThat(senior.permissions()).isEqualTo(SENIOR_SCIENTIST);
        assertThat(viewer.permissions()).isEqualTo(VIEWER);
        assertThat(senior.permissionsIn(HAEM_CHEM)).isEqualTo(SENIOR_SCIENTIST);
        assertThat(viewer.permissionsIn(HAEM_CHEM)).containsExactly(DASHBOARD_READ);
        for (AccessContext role : List.of(head, entry, senior, viewer)) {
            assertThat(role.permissionsIn(SEROLOGY)).as("another department").isEmpty();
            assertThat(role.hasPermission(IDENTIFIED_VIEW)).isFalse();
            assertThat(role.hasGlobalPermission(USER_ADMIN)).isFalse();
        }
        assertThat(viewer.hasPermission(HAEM_CHEM, RESULT_READ))
                .as("the Viewer reads dashboards only")
                .isFalse();
        assertThat(senior.hasPermission(HAEM_CHEM, EXPORT)).isFalse();
        assertThat(senior.hasPermission(HAEM_CHEM, ALERT_READ)).isFalse();
        assertThat(admin.hasGlobalPermission(USER_ADMIN)).isTrue();
        assertThat(admin.permissionsIn(HAEM_CHEM))
                .as("USER_ADMIN belongs to no department")
                .doesNotContain(USER_ADMIN);
        assertThat(director.hasPermission(USER_ADMIN)).isFalse();
        for (AccessContext role : List.of(admin, director, head, entry, senior, viewer)) {
            assertThat(role.hasPermission(IDENTITY_STORE_READ))
                    .as("no role holds the identity store")
                    .isFalse();
        }
    }

    /**
     * M3.4b (D324): through its all-departments grant the quality assurance role holds the audit log and account
     * management globally and nothing in any department: no catalog department (unrestricted, restricted or sealed)
     * is visible, so no dashboard, result, sample, QC record, hub or export can be reached through a department check,
     * and {@code /me} shows no department and not "all departments". Through a department grant the same permissions
     * give nothing at all (both are GLOBAL_ONLY), and the grant covers nothing.
     */
    @Test
    void theQualityAssuranceRoleHoldsTheAuditLogAndAccountManagementGloballyAndNoDepartment() {
        UUID restricted = UUID.randomUUID();
        UUID sealed = UUID.randomUUID();
        DepartmentCatalog catalog = new DepartmentCatalog(
                Set.of(HAEM_CHEM, SEROLOGY, restricted, sealed), Set.of(restricted, sealed), Set.of(sealed));
        AccessContext holder = AccessContext.forUser(
                UUID.randomUUID(), List.of(AccessContext.Grant.allDepartments(QUALITY_ASSURANCE)), catalog);

        assertThat(holder.hasGlobalPermission(AUDIT_READ)).isTrue();
        assertThat(holder.hasGlobalPermission(USER_ADMIN)).isTrue();
        assertThatCode(() -> holder.requireGlobalPermission(AUDIT_READ)).doesNotThrowAnyException();
        assertThat(holder.permissions()).isEqualTo(QUALITY_ASSURANCE);
        assertThat(holder.departmentIds()).isEmpty();
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY, restricted, sealed, UUID.randomUUID())) {
            assertThat(holder.canSeeDepartment(department))
                    .as("department %s", department)
                    .isFalse();
            assertThat(holder.permissionsIn(department))
                    .as("department %s", department)
                    .isEmpty();
            for (Permission read : List.of(RESULT_READ, QC_READ, DASHBOARD_READ, EXPORT, HUB_READ, ALERT_READ)) {
                assertThatThrownBy(() -> holder.requireDepartment(department, read))
                        .isInstanceOf(AccessDeniedException.class);
            }
        }
        assertThat(holder.allDepartments()).isFalse();
        assertThat(holder.coversEveryKnownDepartment()).isFalse();
        // What a route with no coarse gate that checks the department first (the upload, D326) answers the holder
        // depends on this pair (privacy review of unit M3-U3a, confirm round, finding 2): a restricted department is
        // withheld (403), an unrestricted one and a sealed one are unknown (404).
        assertThat(holder.knowsDepartment(restricted))
                .as("restricted: withheld, so known")
                .isTrue();
        assertThat(holder.isWithheldByRestriction(restricted)).isTrue();
        assertThat(holder.knowsDepartment(HAEM_CHEM))
                .as("unrestricted: unknown")
                .isFalse();
        assertThat(holder.knowsDepartment(sealed)).as("sealed: unknown").isFalse();
        assertThat(holder.isWithheldByRestriction(sealed)).isFalse();
        for (Permission notHeld : List.of(RESULT_READ, QC_READ, DASHBOARD_READ, EXPORT, HUB_READ, ALERT_READ, AI_ASK)) {
            assertThat(holder.hasPermission(notHeld)).as("%s", notHeld).isFalse();
        }

        AccessContext departmentGrant = AccessContext.forUser(
                UUID.randomUUID(), List.of(AccessContext.Grant.inDepartment(HAEM_CHEM, QUALITY_ASSURANCE)), catalog);

        assertThat(departmentGrant.permissions()).isEmpty();
        assertThat(departmentGrant.hasGlobalPermission(AUDIT_READ)).isFalse();
        assertThat(departmentGrant.hasGlobalPermission(USER_ADMIN)).isFalse();
        assertThat(departmentGrant.departmentIds()).isEmpty();
        assertThat(departmentGrant.canSeeDepartment(HAEM_CHEM)).isFalse();
    }

    @Test
    void adminIsReadOnlyForLabDataInEveryDepartment() {
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY)) {
            // The plan's list, which the partition test forces every new permission into or out of (round 3).
            for (Permission write : SeparationOfDutiesTest.PLANNED_LAB_DATA_WRITES) {
                assertThatThrownBy(() -> admin.requireDepartment(department, write))
                        .as("admin %s", write)
                        .isInstanceOf(AccessDeniedException.class);
            }
            assertThatCode(() -> admin.requireDepartment(department, RESULT_READ))
                    .doesNotThrowAnyException();
            assertThat(admin.permissionsIn(department)).isEqualTo(inDepartment(ADMIN));
        }
        assertThatCode(() -> admin.requirePermission(AUDIT_READ)).doesNotThrowAnyException();
        assertThat(admin.coversEveryKnownDepartment())
                .as("no department is restricted")
                .isTrue();
        assertThat(admin.allDepartments())
                .as("S3b.1: scoping uses the Admin's explicit list, never a bypass")
                .isFalse();
        assertThat(admin.departmentIds()).containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY);
    }

    /**
     * A department missing from the catalog counts as sealed (main-application plan M3.6; before it, S3b.1 counted it
     * as restricted, which the Director's RESTRICTED_DEPARTMENT_ACCESS covered), so no user grant covers it: neither
     * the Admin's nor the Director's.
     */
    @Test
    void anUnknownDepartmentIsCoveredByNoUserGrant() {
        UUID unknown = UUID.randomUUID();

        assertThat(admin.permissionsIn(unknown)).isEmpty();
        assertThat(admin.canSeeDepartment(unknown)).isFalse();
        assertThatThrownBy(() -> admin.requireDepartment(unknown, RESULT_READ))
                .isInstanceOf(AccessDeniedException.class);
        // Main-application plan M3.6: a department missing from the catalog counts as sealed, so not even the
        // Director covers it.
        assertThat(director.permissionsIn(unknown)).isEmpty();
        assertThat(director.canSeeDepartment(unknown)).isFalse();
        assertThatThrownBy(() -> director.requireDepartment(unknown, RESULT_READ))
                .isInstanceOf(AccessDeniedException.class);
    }

    /** What {@code /me} shows per department (S1.13b): grants of that department plus all-department grants. */
    @Test
    void permissionsInADepartmentAreThatDepartmentsGrantsOnly() {
        AccessContext mixed = AccessContext.forUser(
                UUID.randomUUID(),
                List.of(
                        AccessContext.Grant.inDepartment(HAEM_CHEM, EnumSet.of(QC_READ)),
                        AccessContext.Grant.inDepartment(SEROLOGY, DATA_ENTRY)),
                CATALOG);

        assertThat(mixed.permissionsIn(SEROLOGY)).isEqualTo(DATA_ENTRY);
        assertThat(mixed.permissionsIn(HAEM_CHEM)).containsExactly(QC_READ);
        assertThat(mixed.permissionsIn(UUID.randomUUID())).isEmpty();
        assertThat(mixed.permissions()).as("the union").isEqualTo(DATA_ENTRY);
        assertThat(director.permissionsIn(SEROLOGY))
                .as("the GLOBAL_ONLY permissions are not listed per department")
                .isEqualTo(inDepartment(DIRECTOR));
        assertThat(serologyEntry.permissionsIn(HAEM_CHEM)).isEmpty();
    }

    @Test
    void permissionsOfOneDepartmentGrantDoNotLeakIntoAnotherGrant() {
        // A user who is Lab head in Haem/Chem and Data entry in Serology may not record a corrective action
        // in Serology, although the union of their permissions contains it.
        AccessContext mixed = AccessContext.forUser(
                UUID.randomUUID(),
                List.of(
                        AccessContext.Grant.inDepartment(HAEM_CHEM, LAB_HEAD),
                        AccessContext.Grant.inDepartment(SEROLOGY, DATA_ENTRY)),
                CATALOG);

        assertThat(mixed.permissions()).contains(QC_CORRECTIVE_ACTION);
        assertThatCode(() -> mixed.requireDepartment(HAEM_CHEM, QC_CORRECTIVE_ACTION))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> mixed.requireDepartment(SEROLOGY, QC_CORRECTIVE_ACTION))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(mixed.departmentIds()).containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY);
    }

    @Test
    void userWithoutGrantsMayDoNothingAndSeesNoDepartment() {
        AccessContext nobody = AccessContext.forUser(UUID.randomUUID(), List.of(), CATALOG);

        assertThat(nobody.permissions()).isEmpty();
        assertThat(nobody.allDepartments()).isFalse();
        assertThat(nobody.departmentIds()).isEmpty();
        assertThatThrownBy(() -> nobody.requireDepartment(SEROLOGY, RESULT_READ))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> nobody.requirePermission(RESULT_READ)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void refusalsNeverNameTheDepartmentOrUser() {
        UUID user = UUID.randomUUID();
        AccessContext context =
                AccessContext.forUser(user, List.of(AccessContext.Grant.inDepartment(SEROLOGY, DATA_ENTRY)), CATALOG);

        assertThatThrownBy(() -> context.requireDepartment(HAEM_CHEM, RESULT_READ))
                .message()
                .doesNotContain(HAEM_CHEM.toString())
                .doesNotContain(user.toString());
    }

    @Test
    void userContextCarriesItsUserScope() {
        UUID user = UUID.randomUUID();
        AccessContext context = AccessContext.forUser(user, List.of(), CATALOG);

        assertThat(context.scope()).isEqualTo(new ExecutionScope.UserScope(user));
        assertThat(context.userId()).contains(user);
    }

    /** A role's permissions as held in a department: without the GLOBAL_ONLY ones (privacy review S3b.1, item 6). */
    static Set<Permission> inDepartment(Set<Permission> rolePermissions) {
        EnumSet<Permission> held = EnumSet.copyOf(rolePermissions);
        held.removeAll(Permission.GLOBAL_ONLY);
        return held;
    }

    /**
     * A department role's column as seeded by M3.4's migration: its effective permissions plus the identified view
     * (off).
     */
    static Set<Permission> withIdentifiedView(Set<Permission> effective) {
        EnumSet<Permission> role = EnumSet.copyOf(effective);
        role.add(IDENTIFIED_VIEW);
        return role;
    }

    private static AccessContext allDepartments(Set<Permission> permissions) {
        return AccessContext.forUser(
                UUID.randomUUID(), List.of(AccessContext.Grant.allDepartments(permissions)), CATALOG);
    }

    private static AccessContext inDepartment(UUID department, Set<Permission> permissions) {
        return AccessContext.forUser(
                UUID.randomUUID(), List.of(AccessContext.Grant.inDepartment(department, permissions)), CATALOG);
    }
}
