package gy.gov.moh.nphrl.labplatform.identity;

import static gy.gov.moh.nphrl.labplatform.identity.Permission.AUDIT_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.EXPORT;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.HUB_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.QC_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.RESTRICTED_DEPARTMENT_ACCESS;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.RESULT_ENTER;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.RESULT_READ;
import static gy.gov.moh.nphrl.labplatform.identity.PermissionMatrixTest.ADMIN;
import static gy.gov.moh.nphrl.labplatform.identity.PermissionMatrixTest.DATA_ENTRY;
import static gy.gov.moh.nphrl.labplatform.identity.PermissionMatrixTest.DIRECTOR;
import static gy.gov.moh.nphrl.labplatform.identity.PermissionMatrixTest.LAB_HEAD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

/**
 * Effective permissions with a restricted department (plan §2.6 item 0, step S3b.1; tests first), without a Spring
 * context. The catalog holds the two MVP departments and one restricted department standing in for Microbiology
 * (which arrives in S3b.2). Every role is checked directly through {@code hasPermission} and {@code permissionsIn},
 * the allowed departments and {@code allDepartments()}, plus the mixed grants of the plan: an Admin who also holds a
 * Data entry grant in the restricted department has exactly Data entry's permissions there.
 */
class EffectivePermissionsTest {

    private static final UUID HAEM_CHEM = UUID.fromString("01900000-0000-7000-8000-000000000101");
    private static final UUID SEROLOGY = UUID.fromString("01900000-0000-7000-8000-000000000102");
    private static final UUID RESTRICTED = UUID.fromString("01900000-0000-7000-8000-0000000001f1");

    private static final DepartmentCatalog CATALOG =
            new DepartmentCatalog(Set.of(HAEM_CHEM, SEROLOGY, RESTRICTED), Set.of(RESTRICTED));

    /**
     * What the Admin and the Director hold in a department: their role permissions without the GLOBAL_ONLY ones
     * (AUDIT_READ, RESTRICTED_DEPARTMENT_ACCESS), which belong to no department (privacy review S3b.1, finding 6).
     */
    private static final Set<Permission> ADMIN_IN_DEPARTMENT = PermissionMatrixTest.inDepartment(ADMIN);

    private static final Set<Permission> DIRECTOR_IN_DEPARTMENT = PermissionMatrixTest.inDepartment(DIRECTOR);

    private final AccessContext admin = user(AccessContext.Grant.allDepartments(ADMIN));
    private final AccessContext director = user(AccessContext.Grant.allDepartments(DIRECTOR));
    private final AccessContext restrictedHead = user(AccessContext.Grant.inDepartment(RESTRICTED, LAB_HEAD));
    private final AccessContext restrictedEntry = user(AccessContext.Grant.inDepartment(RESTRICTED, DATA_ENTRY));
    private final AccessContext serologyEntry = user(AccessContext.Grant.inDepartment(SEROLOGY, DATA_ENTRY));

    // ---- per role ----

    @Test
    void adminKeepsItsPermissionsInEveryUnrestrictedDepartmentAndHasNoneInTheRestrictedOne() {
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY)) {
            assertThat(admin.permissionsIn(department))
                    .as("Admin in %s", department)
                    .isEqualTo(ADMIN_IN_DEPARTMENT);
            for (Permission permission : Permission.values()) {
                assertThat(admin.hasPermission(department, permission))
                        .as("Admin %s", permission)
                        .isEqualTo(ADMIN_IN_DEPARTMENT.contains(permission));
            }
        }
        assertThat(admin.permissionsIn(RESTRICTED)).isEmpty();
        for (Permission permission : Permission.values()) {
            assertThat(admin.hasPermission(RESTRICTED, permission))
                    .as("Admin %s in the restricted department", permission)
                    .isFalse();
        }
        assertThatThrownBy(() -> admin.requireDepartment(RESTRICTED, RESULT_READ))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(admin.canSeeDepartment(RESTRICTED)).isFalse();
    }

    @Test
    void adminSeesAnExplicitListOfTheUnrestrictedDepartmentsOnly() {
        assertThat(admin.allDepartments())
                .as("an all-departments grant without RESTRICTED_DEPARTMENT_ACCESS does not cover every department")
                .isFalse();
        assertThat(admin.departmentIds()).containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY);
        assertThat(admin.permissions())
                .as("department-independent permissions (audit, hub) stay")
                .isEqualTo(ADMIN)
                .contains(AUDIT_READ, HUB_READ);
    }

    @Test
    void directorSeesEveryDepartmentWithTheSamePermissionsIncludingTheRestrictedOne() {
        assertThat(director.allDepartments()).isTrue();
        assertThat(director.departmentIds())
                .as("all departments: no explicit list")
                .isEmpty();
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY, RESTRICTED, UUID.randomUUID())) {
            assertThat(director.permissionsIn(department))
                    .as("Director in %s", department)
                    .isEqualTo(DIRECTOR_IN_DEPARTMENT);
            assertThat(director.canSeeDepartment(department)).isTrue();
            assertThat(director.isWithheldByRestriction(department)).isFalse();
        }
        assertThatThrownBy(() -> director.requireDepartment(RESTRICTED, RESULT_ENTER))
                .as("still read-only")
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void restrictedDepartmentStaffWorkOnlyInTheirDepartment() {
        assertThat(restrictedHead.permissionsIn(RESTRICTED)).isEqualTo(LAB_HEAD);
        assertThat(restrictedEntry.permissionsIn(RESTRICTED)).isEqualTo(DATA_ENTRY);
        for (UUID other : List.of(HAEM_CHEM, SEROLOGY)) {
            assertThat(restrictedHead.permissionsIn(other)).isEmpty();
            assertThat(restrictedEntry.permissionsIn(other)).isEmpty();
        }
        assertThat(restrictedHead.allDepartments()).isFalse();
        assertThat(restrictedHead.departmentIds()).containsExactly(RESTRICTED);
        assertThat(restrictedEntry.departmentIds()).containsExactly(RESTRICTED);
        assertThatCode(() -> restrictedEntry.requireDepartment(RESTRICTED, RESULT_ENTER))
                .doesNotThrowAnyException();
    }

    @Test
    void otherDepartmentStaffDoNotSeeTheRestrictedDepartment() {
        assertThat(serologyEntry.permissionsIn(RESTRICTED)).isEmpty();
        assertThat(serologyEntry.departmentIds()).containsExactly(SEROLOGY);
        assertThat(serologyEntry.isWithheldByRestriction(RESTRICTED))
                .as("no all-departments grant: an unknown department to them (404)")
                .isFalse();
        assertThat(serologyEntry.knowsDepartment(RESTRICTED)).isFalse();
    }

    // ---- mixed grants ----

    @Test
    void anAdminWithADataEntryGrantInTheRestrictedDepartmentHasExactlyDataEntrysPermissionsThere() {
        AccessContext mixed = user(
                AccessContext.Grant.allDepartments(ADMIN), AccessContext.Grant.inDepartment(RESTRICTED, DATA_ENTRY));

        assertThat(mixed.permissionsIn(RESTRICTED)).isEqualTo(DATA_ENTRY);
        for (Permission permission : Permission.values()) {
            assertThat(mixed.hasPermission(RESTRICTED, permission))
                    .as("mixed %s in the restricted department", permission)
                    .isEqualTo(DATA_ENTRY.contains(permission));
        }
        assertThat(mixed.hasPermission(RESTRICTED, EXPORT))
                .as("Admin's export does not reach it")
                .isFalse();
        assertThat(mixed.hasPermission(RESTRICTED, AUDIT_READ)).isFalse();
        EnumSet<Permission> elsewhere = EnumSet.copyOf(ADMIN_IN_DEPARTMENT);
        assertThat(mixed.permissionsIn(HAEM_CHEM))
                .as("the Data entry grant is not spread to other departments")
                .isEqualTo(elsewhere);
        assertThat(mixed.permissionsIn(SEROLOGY)).isEqualTo(elsewhere);
        assertThat(mixed.allDepartments()).isFalse();
        assertThat(mixed.departmentIds()).containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY, RESTRICTED);
        assertThat(mixed.isWithheldByRestriction(RESTRICTED))
                .as("visible through the department grant")
                .isFalse();
        assertThat(mixed.hasGlobalPermission(AUDIT_READ))
                .as("D55: the audit log is department-independent, not narrowed by the restricted department")
                .isTrue();
        assertThat(mixed.hasGlobalPermission(RESULT_ENTER))
                .as("Data entry comes from the department grant only")
                .isFalse();
    }

    @Test
    void aDirectorWithAnExtraDepartmentGrantKeepsTheUnionOfBoth() {
        AccessContext mixed = user(
                AccessContext.Grant.allDepartments(DIRECTOR), AccessContext.Grant.inDepartment(RESTRICTED, DATA_ENTRY));

        EnumSet<Permission> union = EnumSet.copyOf(DIRECTOR_IN_DEPARTMENT);
        union.addAll(DATA_ENTRY);
        assertThat(mixed.permissionsIn(RESTRICTED)).isEqualTo(union);
        assertThat(mixed.permissionsIn(SEROLOGY)).isEqualTo(DIRECTOR_IN_DEPARTMENT);
        assertThat(mixed.allDepartments()).isTrue();
    }

    @Test
    void anAdminAndDirectorGrantTogetherCoverEveryDepartmentButOnlyDirectorsPermissionsInTheRestrictedOne() {
        AccessContext both =
                user(AccessContext.Grant.allDepartments(ADMIN), AccessContext.Grant.allDepartments(DIRECTOR));

        assertThat(both.allDepartments()).isTrue();
        assertThat(both.permissionsIn(RESTRICTED))
                .as("the Admin grant does not cover the restricted department: the Director's permissions only")
                .isEqualTo(DIRECTOR_IN_DEPARTMENT);
        EnumSet<Permission> union = EnumSet.copyOf(ADMIN_IN_DEPARTMENT);
        union.addAll(DIRECTOR_IN_DEPARTMENT);
        assertThat(both.permissionsIn(HAEM_CHEM)).isEqualTo(union);
    }

    @Test
    void aDepartmentGrantInTheRestrictedDepartmentDoesNotLeakIntoOthers() {
        AccessContext mixed = user(
                AccessContext.Grant.inDepartment(RESTRICTED, LAB_HEAD),
                AccessContext.Grant.inDepartment(SEROLOGY, EnumSet.of(QC_READ)));

        assertThat(mixed.permissionsIn(SEROLOGY)).containsExactly(QC_READ);
        assertThat(mixed.permissionsIn(RESTRICTED)).isEqualTo(LAB_HEAD);
        assertThat(mixed.permissionsIn(HAEM_CHEM)).isEmpty();
    }

    // ---- department-independent permissions (D55) ----

    @Test
    void auditReadIsHeldGloballyByTheAdminAndTheDirectorWhateverIsRestricted() {
        for (AccessContext role : List.of(admin, director)) {
            assertThat(role.hasGlobalPermission(AUDIT_READ)).isTrue();
            assertThatCode(() -> role.requireGlobalPermission(AUDIT_READ)).doesNotThrowAnyException();
        }
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY, RESTRICTED)) {
            for (AccessContext role : List.of(admin, director)) {
                assertThat(role.permissionsIn(department))
                        .as("GLOBAL_ONLY permissions belong to no department")
                        .doesNotContainAnyElementsOf(Permission.GLOBAL_ONLY);
            }
        }
    }

    @Test
    void aDepartmentGrantNeverGivesAGlobalPermission() {
        AccessContext departmentAuditor =
                user(AccessContext.Grant.inDepartment(SEROLOGY, EnumSet.of(AUDIT_READ, RESULT_READ)));

        assertThat(departmentAuditor.hasGlobalPermission(AUDIT_READ)).isFalse();
        assertThat(departmentAuditor.hasPermission(AUDIT_READ))
                .as("not even an authority: the coarse @PreAuthorize gate refuses too")
                .isFalse();
        assertThat(departmentAuditor.permissionsIn(SEROLOGY)).containsExactly(RESULT_READ);
        assertThat(user(AccessContext.Grant.inDepartment(SEROLOGY, EnumSet.of(AUDIT_READ)))
                        .departmentIds())
                .as("a department grant holding only AUDIT_READ gives nothing")
                .isEmpty();
        assertThatThrownBy(() -> departmentAuditor.requireGlobalPermission(AUDIT_READ))
                .isInstanceOf(AccessDeniedException.class);
        for (AccessContext role : List.of(restrictedHead, restrictedEntry, serologyEntry)) {
            assertThat(role.hasGlobalPermission(AUDIT_READ)).isFalse();
        }
    }

    @Test
    void aDepartmentTaskHoldsNoGlobalPermission() {
        AccessContextHolder.runInDepartmentTask(
                SEROLOGY,
                "scope-test",
                Permission.DEPARTMENT_LEVEL,
                () -> assertThat(AccessContextHolder.require().hasGlobalPermission(RESULT_READ))
                        .isFalse());
    }

    // ---- 404 or 403 for the restricted department ----

    @Test
    void theRestrictedDepartmentIsWithheldFromTheAdminSoDepartmentEndpointsAnswer403() {
        assertThat(admin.isWithheldByRestriction(RESTRICTED)).isTrue();
        assertThat(admin.knowsDepartment(RESTRICTED)).isTrue();
        assertThat(admin.isWithheldByRestriction(HAEM_CHEM))
                .as("visible, not withheld")
                .isFalse();
        assertThat(admin.knowsDepartment(HAEM_CHEM)).isTrue();
        UUID unknown = UUID.randomUUID();
        assertThat(admin.isWithheldByRestriction(unknown))
                .as("an unknown department stays unknown (404)")
                .isFalse();
        assertThat(admin.knowsDepartment(unknown)).isFalse();
    }

    // ---- fail closed ----

    @Test
    void aDepartmentMissingFromTheCatalogCountsAsRestricted() {
        UUID unknown = UUID.randomUUID();

        assertThat(admin.permissionsIn(unknown)).isEmpty();
        assertThat(admin.canSeeDepartment(unknown)).isFalse();
        assertThat(director.permissionsIn(unknown)).isEqualTo(DIRECTOR_IN_DEPARTMENT);
    }

    /**
     * S3b.1 review round 1: while no department is restricted the Admin covers every catalog department (what
     * {@code /me} shows), but database scoping still uses the explicit list, so a restricted department the catalog
     * does not know yet is never read.
     */
    @Test
    void withoutARestrictedDepartmentTheAdminCoversEveryKnownDepartmentThroughAnExplicitList() {
        AccessContext unrestrictedAdmin = AccessContext.forUser(
                UUID.randomUUID(),
                List.of(AccessContext.Grant.allDepartments(ADMIN)),
                DepartmentCatalog.unrestricted(List.of(HAEM_CHEM, SEROLOGY)));

        assertThat(unrestrictedAdmin.coversEveryKnownDepartment()).isTrue();
        assertThat(unrestrictedAdmin.allDepartments())
                .as("never a scoping bypass")
                .isFalse();
        assertThat(unrestrictedAdmin.departmentIds()).containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY);
        assertThat(unrestrictedAdmin.permissionsIn(HAEM_CHEM)).isEqualTo(ADMIN_IN_DEPARTMENT);
        assertThat(unrestrictedAdmin.permissionsIn(SEROLOGY)).isEqualTo(ADMIN_IN_DEPARTMENT);
        assertThat(unrestrictedAdmin.canSeeDepartment(RESTRICTED))
                .as("not in this catalog")
                .isFalse();
    }

    @Test
    void anEmptyCatalogGivesTheAdminNoDepartmentAndNoBypass() {
        AccessContext emptyCatalogAdmin = AccessContext.forUser(
                UUID.randomUUID(), List.of(AccessContext.Grant.allDepartments(ADMIN)), DepartmentCatalog.EMPTY);

        assertThat(emptyCatalogAdmin.allDepartments()).isFalse();
        assertThat(emptyCatalogAdmin.departmentIds()).isEmpty();
        assertThat(emptyCatalogAdmin.canSeeDepartment(HAEM_CHEM)).isFalse();
        assertThat(emptyCatalogAdmin.hasGlobalPermission(AUDIT_READ))
                .as("department-independent")
                .isTrue();
    }

    @Test
    void onlyAGrantWithRestrictedDepartmentAccessBypassesScopingAndCoversEveryDepartment() {
        assertThat(director.allDepartments()).isTrue();
        assertThat(director.coversEveryKnownDepartment()).isTrue();
        assertThat(admin.allDepartments()).isFalse();
        assertThat(admin.coversEveryKnownDepartment())
                .as("the restricted department is not covered")
                .isFalse();
        assertThat(serologyEntry.coversEveryKnownDepartment()).isFalse();
        AccessContext directorEmptyCatalog = AccessContext.forUser(
                UUID.randomUUID(), List.of(AccessContext.Grant.allDepartments(DIRECTOR)), DepartmentCatalog.EMPTY);
        assertThat(directorEmptyCatalog.allDepartments()).isTrue();
        assertThat(directorEmptyCatalog.canSeeDepartment(RESTRICTED)).isTrue();
    }

    /** Privacy review S3b.1, finding 6: visibility comes from department-level permissions only. */
    @Test
    void aGlobalGrantHoldingOnlyGlobalPermissionsSeesNoDepartment() {
        AccessContext auditorOnly =
                user(AccessContext.Grant.allDepartments(EnumSet.of(AUDIT_READ, RESTRICTED_DEPARTMENT_ACCESS)));

        assertThat(auditorOnly.hasGlobalPermission(AUDIT_READ)).isTrue();
        assertThat(auditorOnly.allDepartments())
                .as("no scoping bypass without a department permission")
                .isFalse();
        assertThat(auditorOnly.coversEveryKnownDepartment()).isFalse();
        assertThat(auditorOnly.departmentIds()).isEmpty();
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY, RESTRICTED, UUID.randomUUID())) {
            assertThat(auditorOnly.canSeeDepartment(department)).isFalse();
            assertThat(auditorOnly.permissionsIn(department)).isEmpty();
        }
    }

    @Test
    void aGrantWithoutPermissionsCoversNothing() {
        AccessContext empty = user(AccessContext.Grant.allDepartments(Set.of()));
        AccessContext emptyInDepartment = user(AccessContext.Grant.inDepartment(SEROLOGY, Set.of()));

        assertThat(empty.allDepartments()).isFalse();
        assertThat(empty.departmentIds()).isEmpty();
        assertThat(empty.isWithheldByRestriction(RESTRICTED)).isFalse();
        assertThat(emptyInDepartment.departmentIds()).isEmpty();
        assertThat(emptyInDepartment.canSeeDepartment(SEROLOGY)).isFalse();
    }

    @Test
    void restrictedDepartmentAccessHeldOnlyInADepartmentGrantCoversNothingElse() {
        // A department grant never widens coverage, whatever its permissions.
        AccessContext odd =
                user(AccessContext.Grant.inDepartment(SEROLOGY, EnumSet.of(RESULT_READ, RESTRICTED_DEPARTMENT_ACCESS)));

        assertThat(odd.allDepartments()).isFalse();
        assertThat(odd.permissions()).containsExactly(RESULT_READ);
        assertThat(odd.permissionsIn(RESTRICTED)).isEmpty();
        assertThat(odd.permissionsIn(HAEM_CHEM)).isEmpty();
        assertThat(odd.departmentIds()).containsExactly(SEROLOGY);
    }

    @Test
    void aSystemScopeHasNoExplicitDepartmentList() {
        AccessContext system = AccessContextHolder.callInSystemScope("scope-test", AccessContextHolder::require);

        assertThat(system.allDepartments()).isTrue();
        assertThat(system.permissionsIn(RESTRICTED))
                .isEqualTo(EnumSet.complementOf(EnumSet.copyOf(Permission.GLOBAL_ONLY)));
        assertThat(system.hasGlobalPermission(RESTRICTED_DEPARTMENT_ACCESS)).isTrue();
        assertThat(system.hasGlobalPermission(AUDIT_READ)).isTrue();
    }

    @Test
    void theCatalogRefusesARestrictedDepartmentThatIsNotADepartment() {
        assertThatThrownBy(() -> new DepartmentCatalog(Set.of(HAEM_CHEM), Set.of(RESTRICTED)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(CATALOG.isRestricted(RESTRICTED)).isTrue();
        assertThat(CATALOG.isUnrestricted(RESTRICTED)).isFalse();
        assertThat(CATALOG.isUnrestricted(SEROLOGY)).isTrue();
        assertThat(CATALOG.isUnrestricted(UUID.randomUUID())).isFalse();
        assertThat(DepartmentCatalog.of(List.of(
                        new DepartmentDirectory.Department(HAEM_CHEM, "haem-chem", "Haem/Chem", false),
                        new DepartmentDirectory.Department(RESTRICTED, "restricted-lab", "Restricted", true))))
                .isEqualTo(new DepartmentCatalog(Set.of(HAEM_CHEM, RESTRICTED), Set.of(RESTRICTED)));
        assertThat(CATALOG.toString()).doesNotContain(RESTRICTED.toString());
    }

    private static AccessContext user(AccessContext.Grant... grants) {
        return AccessContext.forUser(UUID.randomUUID(), List.of(grants), CATALOG);
    }
}
