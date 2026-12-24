package gy.gov.moh.nphrl.labplatform.identity;

import static gy.gov.moh.nphrl.labplatform.identity.Permission.AI_ASK;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.ALERT_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.AUDIT_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.DASHBOARD_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.EXPORT;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.HUB_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.IMPORT_ACCEPT;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.IMPORT_LOAD;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.QC_CORRECTIVE_ACTION;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.QC_ENTER;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.QC_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.RESTRICTED_DEPARTMENT_ACCESS;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.RESULT_ENTER;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.RESULT_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.SAMPLE_REGISTER;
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
     * D36 (V10): every permission except the four lab-data writes, and (S3b.1, V24) without
     * RESTRICTED_DEPARTMENT_ACCESS, and (stage 5, S5.3) without the two import permissions, which load lab data.
     */
    static final Set<Permission> ADMIN = EnumSet.complementOf(EnumSet.of(
            SAMPLE_REGISTER,
            RESULT_ENTER,
            QC_ENTER,
            QC_CORRECTIVE_ACTION,
            RESTRICTED_DEPARTMENT_ACCESS,
            IMPORT_LOAD,
            IMPORT_ACCEPT));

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

    static final Set<Permission> LAB_HEAD = EnumSet.of(
            SAMPLE_REGISTER,
            RESULT_ENTER,
            RESULT_READ,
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
    /** Stage 5, S5.3: data entry loads files (upload, preview, discard its own) but does not accept them. */
    static final Set<Permission> DATA_ENTRY =
            EnumSet.of(SAMPLE_REGISTER, RESULT_ENTER, RESULT_READ, DASHBOARD_READ, QC_ENTER, QC_READ, IMPORT_LOAD);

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
                        "IMPORT_LOAD",
                        "IMPORT_ACCEPT");
        for (Permission permission : Permission.values()) {
            assertThat(permission.authority()).isEqualTo(permission.name());
            assertThat(Permission.fromCode(permission.name())).contains(permission);
        }
        assertThat(Permission.fromCode("NOT_A_PERMISSION")).isEmpty();
        assertThat(Permission.fromCode(null)).isEmpty();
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
     * them and a department grant gives them; neither belongs to the Admin or the Director (D36), and a data entry
     * grant gives loading but not accepting, in its own department only.
     */
    @Test
    void theImportPermissionsArePerDepartmentAndHeldByLabHeadsAndDataEntryOnly() {
        assertThat(Permission.DEPARTMENT_LEVEL).contains(IMPORT_LOAD, IMPORT_ACCEPT);
        assertThat(Permission.GLOBAL_ONLY).doesNotContain(IMPORT_LOAD, IMPORT_ACCEPT);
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
        assertThatThrownBy(() -> haemChemHead.requireDepartment(SEROLOGY, IMPORT_LOAD))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> serologyEntry.requireDepartment(HAEM_CHEM, IMPORT_LOAD))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void directorReadsHubResultsAndExportsInEveryDepartment() {
        assertThatCode(() -> director.requirePermission(HUB_READ)).doesNotThrowAnyException();
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY, UUID.randomUUID())) {
            assertThatCode(() -> {
                        director.requireDepartment(department, RESULT_READ);
                        director.requireDepartment(department, EXPORT);
                        director.requireDepartment(department, QC_READ);
                    })
                    .doesNotThrowAnyException();
        }
        assertThat(director.allDepartments()).isTrue();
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

    @Test
    void adminIsReadOnlyForLabDataInEveryDepartment() {
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY)) {
            for (Permission write : List.of(
                    SAMPLE_REGISTER, RESULT_ENTER, QC_ENTER, QC_CORRECTIVE_ACTION, IMPORT_LOAD, IMPORT_ACCEPT)) {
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
     * S3b.1: a department missing from the catalog counts as restricted (fail closed), so the Admin's grant does not
     * cover it, while the Director's does (RESTRICTED_DEPARTMENT_ACCESS covers every department, also ones added
     * later).
     */
    @Test
    void anUnknownDepartmentIsCoveredOnlyByAGrantWithRestrictedDepartmentAccess() {
        UUID unknown = UUID.randomUUID();

        assertThat(admin.permissionsIn(unknown)).isEmpty();
        assertThat(admin.canSeeDepartment(unknown)).isFalse();
        assertThatThrownBy(() -> admin.requireDepartment(unknown, RESULT_READ))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(director.permissionsIn(unknown)).isEqualTo(inDepartment(DIRECTOR));
        assertThat(director.canSeeDepartment(unknown)).isTrue();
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

    private static AccessContext allDepartments(Set<Permission> permissions) {
        return AccessContext.forUser(
                UUID.randomUUID(), List.of(AccessContext.Grant.allDepartments(permissions)), CATALOG);
    }

    private static AccessContext inDepartment(UUID department, Set<Permission> permissions) {
        return AccessContext.forUser(
                UUID.randomUUID(), List.of(AccessContext.Grant.inDepartment(department, permissions)), CATALOG);
    }
}
