package gy.gov.moh.nphrl.labplatform.identity;

import static gy.gov.moh.nphrl.labplatform.identity.Permission.AUDIT_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.EXPORT;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.HUB_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.IDENTIFIED_VIEW;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.IDENTITY_STORE_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.IMPORT_ACCEPT;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.IMPORT_LOAD;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.QC_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.RESTRICTED_DEPARTMENT_ACCESS;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.RESULT_ENTER;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.RESULT_READ;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.RESULT_VERIFY;
import static gy.gov.moh.nphrl.labplatform.identity.Permission.USER_ADMIN;
import static gy.gov.moh.nphrl.labplatform.identity.PermissionMatrixTest.ADMIN;
import static gy.gov.moh.nphrl.labplatform.identity.PermissionMatrixTest.DATA_ENTRY;
import static gy.gov.moh.nphrl.labplatform.identity.PermissionMatrixTest.DATA_ENTRY_ROLE;
import static gy.gov.moh.nphrl.labplatform.identity.PermissionMatrixTest.DIRECTOR;
import static gy.gov.moh.nphrl.labplatform.identity.PermissionMatrixTest.LAB_HEAD;
import static gy.gov.moh.nphrl.labplatform.identity.PermissionMatrixTest.LAB_HEAD_ROLE;
import static gy.gov.moh.nphrl.labplatform.identity.PermissionMatrixTest.SENIOR_SCIENTIST_ROLE;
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
        // Main-application plan M3.6: no user context has allDepartments(); the Director reads through the explicit
        // list, which is every unsealed catalog department.
        assertThat(director.allDepartments()).isFalse();
        assertThat(director.departmentIds())
                .as("the explicit list: every unsealed catalog department")
                .containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY, RESTRICTED);
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY, RESTRICTED)) {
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

    /**
     * Main-application plan M3.5 (D36): an Admin with a Data entry grant is a separation-of-duties conflict, so both
     * sides are stripped and the reads kept: in the restricted department exactly Data entry's reads, no USER_ADMIN, no
     * lab-data write anywhere. Before M3.5 this case pinned Data entry's full permissions there; that point (a mixed
     * all-departments grant without RESTRICTED_DEPARTMENT_ACCESS) moved to the next test, with an all-departments role
     * that holds no USER_ADMIN.
     */
    @Test
    void anAdminWithADataEntryGrantInTheRestrictedDepartmentKeepsOnlyTheReads() {
        AccessContext mixed = user(
                AccessContext.Grant.allDepartments(ADMIN), AccessContext.Grant.inDepartment(RESTRICTED, DATA_ENTRY));

        EnumSet<Permission> dataEntryReads = EnumSet.copyOf(DATA_ENTRY);
        dataEntryReads.removeAll(SeparationOfDutiesTest.PLANNED_LAB_DATA_WRITES);
        assertThat(mixed.permissionsIn(RESTRICTED)).isEqualTo(dataEntryReads);
        assertThat(mixed.permissions()).doesNotContainAnyElementsOf(SeparationOfDutiesTest.PLANNED_LAB_DATA_WRITES);
        assertThat(mixed.hasGlobalPermission(USER_ADMIN)).isFalse();
        assertThat(mixed.permissionsIn(HAEM_CHEM)).isEqualTo(ADMIN_IN_DEPARTMENT);
        assertThat(mixed.departmentIds()).containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY, RESTRICTED);
        assertThat(mixed.hasGlobalPermission(AUDIT_READ))
                .as("D55: the audit log is a read and stays")
                .isTrue();
        assertThat(mixed.allDepartments()).isFalse();
    }

    @Test
    void anAllDepartmentsReaderWithADataEntryGrantInTheRestrictedDepartmentHasExactlyDataEntrysPermissionsThere() {
        EnumSet<Permission> reader = EnumSet.copyOf(ADMIN);
        reader.remove(USER_ADMIN);
        AccessContext mixed = user(
                AccessContext.Grant.allDepartments(reader), AccessContext.Grant.inDepartment(RESTRICTED, DATA_ENTRY));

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
        assertThat(mixed.allDepartments()).isFalse();
        assertThat(mixed.departmentIds()).containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY, RESTRICTED);
    }

    @Test
    void anAdminAndDirectorGrantTogetherCoverEveryDepartmentButOnlyDirectorsPermissionsInTheRestrictedOne() {
        AccessContext both =
                user(AccessContext.Grant.allDepartments(ADMIN), AccessContext.Grant.allDepartments(DIRECTOR));

        assertThat(both.allDepartments()).isFalse();
        assertThat(both.departmentIds()).containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY, RESTRICTED);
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
    void aDepartmentMissingFromTheCatalogCountsAsSealed() {
        UUID unknown = UUID.randomUUID();

        assertThat(admin.permissionsIn(unknown)).isEmpty();
        assertThat(admin.canSeeDepartment(unknown)).isFalse();
        // Main-application plan M3.6: missing = sealed, so not even the Director covers it.
        assertThat(director.permissionsIn(unknown)).isEmpty();
        assertThat(director.canSeeDepartment(unknown)).isFalse();
        assertThat(director.knowsDepartment(unknown))
                .as("unknown to the Director: 404")
                .isFalse();
        // Where the rule shows beyond an empty set: a Director who also holds a department grant in a department the
        // catalog does not know (yet) gets only that grant there, as in a sealed department.
        AccessContext directorAndEntry = user(
                AccessContext.Grant.allDepartments(DIRECTOR), AccessContext.Grant.inDepartment(unknown, DATA_ENTRY));
        assertThat(directorAndEntry.permissionsIn(unknown)).isEqualTo(DATA_ENTRY);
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
    void noUserBypassesScopingAndOnlyAGrantWithRestrictedDepartmentAccessCoversEveryUnsealedDepartment() {
        // Main-application plan M3.6: the Director no longer bypasses scoping; /me's "all departments" stays.
        assertThat(director.allDepartments()).isFalse();
        assertThat(director.coversEveryKnownDepartment()).isTrue();
        assertThat(admin.allDepartments()).isFalse();
        assertThat(admin.coversEveryKnownDepartment())
                .as("the restricted department is not covered")
                .isFalse();
        assertThat(serologyEntry.coversEveryKnownDepartment()).isFalse();
        AccessContext directorEmptyCatalog = AccessContext.forUser(
                UUID.randomUUID(), List.of(AccessContext.Grant.allDepartments(DIRECTOR)), DepartmentCatalog.EMPTY);
        assertThat(directorEmptyCatalog.allDepartments()).isFalse();
        assertThat(directorEmptyCatalog.departmentIds()).isEmpty();
        assertThat(directorEmptyCatalog.canSeeDepartment(RESTRICTED))
                .as("a department the catalog does not know is sealed to the Director")
                .isFalse();
    }

    // ---- the sealed tier (main-application plan M3.6, section 5a (e)) ----

    /** A catalog in which the restricted department is also sealed. */
    private static final DepartmentCatalog SEALED_CATALOG =
            new DepartmentCatalog(Set.of(HAEM_CHEM, SEROLOGY, RESTRICTED), Set.of(RESTRICTED), Set.of(RESTRICTED));

    private static AccessContext sealedUser(AccessContext.Grant... grants) {
        return AccessContext.forUser(UUID.randomUUID(), List.of(grants), SEALED_CATALOG);
    }

    @Test
    void noAllDepartmentsGrantCoversASealedDepartmentAndItIsUnknownToThem() {
        for (AccessContext context : List.of(
                sealedUser(AccessContext.Grant.allDepartments(DIRECTOR)),
                sealedUser(AccessContext.Grant.allDepartments(ADMIN)),
                sealedUser(AccessContext.Grant.allDepartments(ADMIN), AccessContext.Grant.allDepartments(DIRECTOR)))) {
            assertThat(context.allDepartments()).isFalse();
            assertThat(context.departmentIds()).containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY);
            assertThat(context.permissionsIn(RESTRICTED)).isEmpty();
            assertThat(context.canSeeDepartment(RESTRICTED)).isFalse();
            assertThat(context.isWithheldByRestriction(RESTRICTED))
                    .as("sealed: 404, never the 403 of a restricted department")
                    .isFalse();
            assertThat(context.knowsDepartment(RESTRICTED)).isFalse();
        }
        assertThat(sealedUser(AccessContext.Grant.allDepartments(DIRECTOR)).coversEveryKnownDepartment())
                .as("\"all departments\" means every unsealed one")
                .isTrue();
    }

    @Test
    void aDepartmentGrantInASealedDepartmentReadsItAndTheDirectorsGrantAddsNothingThere() {
        AccessContext head = sealedUser(AccessContext.Grant.inDepartment(RESTRICTED, LAB_HEAD));
        AccessContext directorAndEntry = sealedUser(
                AccessContext.Grant.allDepartments(DIRECTOR), AccessContext.Grant.inDepartment(RESTRICTED, DATA_ENTRY));

        assertThat(head.permissionsIn(RESTRICTED)).isEqualTo(LAB_HEAD);
        assertThat(head.departmentIds()).containsExactly(RESTRICTED);
        assertThat(directorAndEntry.permissionsIn(RESTRICTED))
                .as("only the department grant counts in a sealed department")
                .isEqualTo(DATA_ENTRY);
        assertThat(directorAndEntry.permissionsIn(SEROLOGY)).isEqualTo(DIRECTOR_IN_DEPARTMENT);
        assertThat(directorAndEntry.departmentIds()).containsExactlyInAnyOrder(HAEM_CHEM, SEROLOGY, RESTRICTED);
    }

    @Test
    void theCatalogRefusesASealedDepartmentThatIsNotRestrictedAndCountsAnUnknownOneAsSealed() {
        assertThatThrownBy(() -> new DepartmentCatalog(Set.of(HAEM_CHEM, SEROLOGY), Set.of(), Set.of(SEROLOGY)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(SEALED_CATALOG.isSealed(RESTRICTED)).isTrue();
        assertThat(SEALED_CATALOG.isSealed(SEROLOGY)).isFalse();
        assertThat(SEALED_CATALOG.isSealed(UUID.randomUUID()))
                .as("missing = sealed")
                .isTrue();
        assertThat(DepartmentCatalog.of(List.of(
                                new DepartmentDirectory.Department(HAEM_CHEM, "haem-chem", "Haem/Chem", false, false),
                                new DepartmentDirectory.Department(RESTRICTED, "sealedtest", "Sealed", true, true)))
                        .sealed())
                .containsExactly(RESTRICTED);
    }

    @Test
    void aSystemScopeStillCoversAnUnknownDepartment() {
        AccessContext system = AccessContextHolder.callInSystemScope("scope-test", AccessContextHolder::require);

        assertThat(system.allDepartments()).isTrue();
        assertThat(system.canSeeDepartment(UUID.randomUUID())).isTrue();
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

    // ---- main-application plan M3.4: the identified view off, DEPARTMENT_ONLY and USER_ADMIN ----

    /**
     * No Lab head, Data entry or Senior scientist grant yields IDENTIFIED_VIEW in any department without the
     * identified-view flag (M3.4's constant "off" of plan (e), the department's flag since M3.8; no department of
     * {@code CATALOG} has it), restricted or not, in the department's set, the union or the global set. Positive
     * control: each grant really holds IDENTIFIED_VIEW, and the same grant's RESULT_VERIFY (Lab head, Senior scientist)
     * or RESULT_ENTER (Data entry) does reach the department, so the absence is the flag, not a grant that passes
     * nothing.
     */
    @Test
    void noDepartmentRoleYieldsTheIdentifiedViewInAnyDepartment() {
        for (Set<Permission> role : List.of(LAB_HEAD_ROLE, DATA_ENTRY_ROLE, SENIOR_SCIENTIST_ROLE)) {
            assertThat(role).as("positive control: the role holds it").contains(IDENTIFIED_VIEW);
            Permission passedThrough = role.contains(RESULT_VERIFY) ? RESULT_VERIFY : RESULT_ENTER;
            for (UUID department : List.of(HAEM_CHEM, SEROLOGY, RESTRICTED)) {
                AccessContext context = user(AccessContext.Grant.inDepartment(department, role));

                assertThat(context.hasPermission(department, passedThrough))
                        .as("positive control: %s reaches the department", passedThrough)
                        .isTrue();
                assertThat(context.permissionsIn(department)).doesNotContain(IDENTIFIED_VIEW);
                assertThat(context.hasPermission(department, IDENTIFIED_VIEW)).isFalse();
                assertThat(context.permissions()).doesNotContain(IDENTIFIED_VIEW);
                assertThat(context.hasGlobalPermission(IDENTIFIED_VIEW)).isFalse();
            }
        }
        AccessContext everyRoleEverywhere = user(
                AccessContext.Grant.inDepartment(HAEM_CHEM, LAB_HEAD_ROLE),
                AccessContext.Grant.inDepartment(SEROLOGY, SENIOR_SCIENTIST_ROLE),
                AccessContext.Grant.inDepartment(RESTRICTED, DATA_ENTRY_ROLE));
        assertThat(everyRoleEverywhere.permissions()).doesNotContain(IDENTIFIED_VIEW);
        assertThat(everyRoleEverywhere.permissionsIn(HAEM_CHEM)).isEqualTo(LAB_HEAD);
        assertThat(everyRoleEverywhere.permissionsIn(RESTRICTED)).isEqualTo(DATA_ENTRY);
    }

    /**
     * An all-departments role holding IDENTIFIED_VIEW does not give it (DEPARTMENT_ONLY), nor does a grant holding it
     * alone make any department visible. Positive control: the same grant's RESULT_READ is held in every unrestricted
     * department.
     */
    @Test
    void anAllDepartmentsRoleHoldingTheIdentifiedViewDoesNotGiveIt() {
        AccessContext global = user(AccessContext.Grant.allDepartments(EnumSet.of(RESULT_READ, IDENTIFIED_VIEW)));

        for (UUID department : List.of(HAEM_CHEM, SEROLOGY)) {
            assertThat(global.hasPermission(department, RESULT_READ))
                    .as("positive control")
                    .isTrue();
            assertThat(global.permissionsIn(department)).containsExactly(RESULT_READ);
        }
        assertThat(global.permissions()).containsExactly(RESULT_READ);
        assertThat(global.hasGlobalPermission(IDENTIFIED_VIEW)).isFalse();

        AccessContext onlyTheView = user(AccessContext.Grant.allDepartments(EnumSet.of(IDENTIFIED_VIEW)));
        assertThat(onlyTheView.departmentIds()).isEmpty();
        assertThat(onlyTheView.permissions()).isEmpty();
        assertThat(onlyTheView.isWithheldByRestriction(RESTRICTED))
                .as("a grant that gives nothing withholds nothing")
                .isFalse();
        AccessContext directorWithTheView =
                user(AccessContext.Grant.allDepartments(withAlso(DIRECTOR, IDENTIFIED_VIEW)));
        // M3.6: an unknown department is no longer covered by the Director (missing = sealed), so not in this loop.
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY, RESTRICTED)) {
            assertThat(directorWithTheView.permissionsIn(department)).isEqualTo(DIRECTOR_IN_DEPARTMENT);
        }
    }

    /**
     * The DEPARTMENT_ONLY rule on its own, apart from the department's identified-view flag (M3.8): with the view on
     * ({@code usable(grant, true)}, as {@code SeparationOfDuties} reduces grants), an all-departments grant still never
     * gives IDENTIFIED_VIEW, while a department grant does (the positive control); without it, neither does.
     */
    @Test
    void theDepartmentOnlyRuleHoldsOnItsOwnBehindTheSwitch() {
        Set<Permission> withTheView = EnumSet.of(RESULT_READ, IDENTIFIED_VIEW);

        assertThat(AccessContext.usable(AccessContext.Grant.allDepartments(withTheView), true))
                .containsExactly(RESULT_READ);
        assertThat(AccessContext.usable(AccessContext.Grant.inDepartment(SEROLOGY, withTheView), true))
                .as("positive control")
                .containsExactlyInAnyOrder(RESULT_READ, IDENTIFIED_VIEW);
        assertThat(AccessContext.usable(AccessContext.Grant.inDepartment(SEROLOGY, withTheView)))
                .as("a department without the flag (every shipped one)")
                .containsExactly(RESULT_READ);
    }

    /**
     * Stage 5 (plan section 5c (i), errata E50 and E51): the two import permissions are department-only, so one
     * all-departments grant holding them and RESULT_READ gives RESULT_READ in an unrestricted department and neither
     * import permission in any department, nor as an authority. Positive control: a department grant gives both there.
     */
    @Test
    void anAllDepartmentsGrantNeverGivesTheImportPermissions() {
        AccessContext wide =
                user(AccessContext.Grant.allDepartments(EnumSet.of(IMPORT_LOAD, IMPORT_ACCEPT, RESULT_READ)));

        assertThat(wide.hasPermission(SEROLOGY, RESULT_READ)).isTrue();
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY, RESTRICTED)) {
            assertThat(wide.permissionsIn(department))
                    .as("no import permission in %s", department)
                    .doesNotContain(IMPORT_LOAD, IMPORT_ACCEPT);
        }
        assertThat(wide.hasPermission(IMPORT_LOAD)).isFalse();
        assertThat(wide.hasPermission(IMPORT_ACCEPT)).isFalse();

        AccessContext department =
                user(AccessContext.Grant.inDepartment(SEROLOGY, EnumSet.of(IMPORT_LOAD, IMPORT_ACCEPT, RESULT_READ)));
        assertThat(department.permissionsIn(SEROLOGY))
                .as("positive control")
                .containsExactlyInAnyOrder(IMPORT_LOAD, IMPORT_ACCEPT, RESULT_READ);
    }

    /**
     * USER_ADMIN from a department grant is dropped (GLOBAL_ONLY): no global permission, no authority, nothing in the
     * department, and a grant holding only it sees nothing. Positive control: the Admin's all-departments grant gives
     * it, globally and as an authority, and still in no department's set.
     */
    @Test
    void userAdminFromADepartmentGrantIsDropped() {
        AccessContext departmentAdmin =
                user(AccessContext.Grant.inDepartment(SEROLOGY, EnumSet.of(RESULT_READ, USER_ADMIN)));

        assertThat(departmentAdmin.hasGlobalPermission(USER_ADMIN)).isFalse();
        assertThat(departmentAdmin.hasPermission(USER_ADMIN)).isFalse();
        assertThat(departmentAdmin.hasPermission(SEROLOGY, USER_ADMIN)).isFalse();
        assertThat(departmentAdmin.permissionsIn(SEROLOGY)).containsExactly(RESULT_READ);
        assertThatThrownBy(() -> departmentAdmin.requireGlobalPermission(USER_ADMIN))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(user(AccessContext.Grant.inDepartment(SEROLOGY, EnumSet.of(USER_ADMIN)))
                        .departmentIds())
                .as("a department grant holding only USER_ADMIN gives nothing")
                .isEmpty();

        assertThat(admin.hasGlobalPermission(USER_ADMIN)).as("positive control").isTrue();
        assertThatCode(() -> admin.requireGlobalPermission(USER_ADMIN)).doesNotThrowAnyException();
        assertThat(admin.hasPermission(USER_ADMIN)).isTrue();
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY)) {
            assertThat(admin.permissionsIn(department)).doesNotContain(USER_ADMIN);
        }
        assertThat(director.hasGlobalPermission(USER_ADMIN)).isFalse();
    }

    /**
     * M3.4: a department task never holds USER_ADMIN, IDENTITY_STORE_READ or IDENTIFIED_VIEW (DEPARTMENT_LEVEL).
     * Positive control: RESULT_VERIFY, a new department permission, may be held by a task.
     */
    @Test
    void aDepartmentTaskHoldsNeitherAdministrationNorTheIdentityStoreNorTheIdentifiedView() {
        for (Permission refused : List.of(USER_ADMIN, IDENTITY_STORE_READ, IDENTIFIED_VIEW)) {
            assertThat(Permission.DEPARTMENT_LEVEL).doesNotContain(refused);
            assertThatThrownBy(() -> AccessContextHolder.runInDepartmentTask(
                            SEROLOGY, "scope-test", Set.of(RESULT_READ, refused), () -> {}))
                    .as("asking for %s", refused)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(AccessContextHolder.callInDepartmentTask(
                        SEROLOGY,
                        "scope-test",
                        Set.of(RESULT_VERIFY),
                        () -> AccessContextHolder.require().hasPermission(SEROLOGY, RESULT_VERIFY)))
                .as("positive control")
                .isTrue();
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
                        new DepartmentDirectory.Department(HAEM_CHEM, "haem-chem", "Haem/Chem", false, false),
                        new DepartmentDirectory.Department(RESTRICTED, "restricted-lab", "Restricted", true, false))))
                .isEqualTo(new DepartmentCatalog(Set.of(HAEM_CHEM, RESTRICTED), Set.of(RESTRICTED)));
        assertThat(CATALOG.toString()).doesNotContain(RESTRICTED.toString());
    }

    // ---- main-application plan M3.8: the identified view gate ----

    /** A catalog in which Serology has the identified view switched on, and Haem/Chem and the restricted one do not. */
    private static final DepartmentCatalog IDENTIFIED_CATALOG = new DepartmentCatalog(
            Set.of(HAEM_CHEM, SEROLOGY, RESTRICTED), Set.of(RESTRICTED), Set.of(), Set.of(SEROLOGY));

    private static AccessContext identifiedUser(AccessContext.Grant... grants) {
        return AccessContext.forUser(UUID.randomUUID(), List.of(grants), IDENTIFIED_CATALOG);
    }

    /**
     * {@code AccessContext.toString()} never names the identified view (unit M3-U3, review 1, finding 6): not for a Lab
     * head who holds it in Serology (the flag on; the positive control: {@code permissions()} holds it), and not for a
     * system scope, which holds it everywhere; the other permissions are still printed (the set is not simply empty).
     */
    @Test
    void theContextsTextNeverNamesTheIdentifiedView() {
        AccessContext labHead = identifiedUser(AccessContext.Grant.inDepartment(SEROLOGY, LAB_HEAD_ROLE));
        assertThat(labHead.permissions())
                .as("positive control: it holds the view")
                .contains(IDENTIFIED_VIEW);
        assertThat(labHead.toString())
                .doesNotContain(IDENTIFIED_VIEW.name())
                .contains(RESULT_READ.name())
                .contains("departments=1");

        AccessContextHolder.runInSystemScope("scope-test", () -> {
            AccessContext system = AccessContextHolder.require();
            assertThat(system.permissions())
                    .as("positive control: the system scope holds it")
                    .contains(IDENTIFIED_VIEW);
            assertThat(system.toString()).doesNotContain(IDENTIFIED_VIEW.name()).contains(RESULT_READ.name());
        });
    }

    /**
     * {@code canSeeIdentified} is true only for a department grant holding IDENTIFIED_VIEW (Lab head, Data entry,
     * Senior scientist) in a department with the flag, and there only: the same grant in Haem/Chem (no flag), the
     * restricted department and an unknown department give nothing, and a department grant whose role does not hold
     * the permission gives nothing in Serology either.
     */
    @Test
    void theIdentifiedViewIsOpenOnlyToADepartmentGrantInADepartmentWithTheFlag() {
        for (Set<Permission> role : List.of(LAB_HEAD_ROLE, DATA_ENTRY_ROLE, SENIOR_SCIENTIST_ROLE)) {
            AccessContext context = identifiedUser(
                    AccessContext.Grant.inDepartment(SEROLOGY, role),
                    AccessContext.Grant.inDepartment(HAEM_CHEM, role),
                    AccessContext.Grant.inDepartment(RESTRICTED, role));

            assertThat(context.canSeeIdentified(SEROLOGY)).as("the flag is on").isTrue();
            assertThat(context.hasPermission(SEROLOGY, IDENTIFIED_VIEW)).isTrue();
            assertThat(context.permissionsIn(SEROLOGY)).contains(IDENTIFIED_VIEW);
            for (UUID without : List.of(HAEM_CHEM, RESTRICTED, UUID.randomUUID())) {
                assertThat(context.canSeeIdentified(without)).as("no flag").isFalse();
                assertThat(context.permissionsIn(without)).doesNotContain(IDENTIFIED_VIEW);
            }
            assertThat(context.hasGlobalPermission(IDENTIFIED_VIEW)).isFalse();
        }
        AccessContext viewer =
                identifiedUser(AccessContext.Grant.inDepartment(SEROLOGY, EnumSet.of(Permission.DASHBOARD_READ)));
        assertThat(viewer.hasPermission(SEROLOGY, Permission.DASHBOARD_READ))
                .as("positive control")
                .isTrue();
        assertThat(viewer.canSeeIdentified(SEROLOGY))
                .as("a role without the permission")
                .isFalse();
    }

    /**
     * The Director and the Admin never have it, also where the flag is on, also with a role that holds it.
     * Positive control: they do read Serology.
     */
    @Test
    void theDirectorAndTheAdminNeverHaveTheIdentifiedViewEvenWhereTheFlagIsOn() {
        for (AccessContext context : List.of(
                identifiedUser(AccessContext.Grant.allDepartments(DIRECTOR)),
                identifiedUser(AccessContext.Grant.allDepartments(ADMIN)),
                identifiedUser(AccessContext.Grant.allDepartments(withAlso(DIRECTOR, IDENTIFIED_VIEW))))) {
            assertThat(context.hasPermission(SEROLOGY, RESULT_READ))
                    .as("positive control")
                    .isTrue();
            assertThat(context.canSeeIdentified(SEROLOGY)).isFalse();
            assertThat(context.permissionsIn(SEROLOGY)).doesNotContain(IDENTIFIED_VIEW);
            assertThat(context.permissions()).doesNotContain(IDENTIFIED_VIEW);
        }
    }

    /**
     * A department task never holds it (DEPARTMENT_LEVEL), and a system scope, which holds every department-level
     * permission including IDENTIFIED_VIEW (the positive control: {@code hasPermission} is true), is still refused:
     * it is no person (Amendment 23, decision 7). Neither has a catalog with the flag; the scope decides first.
     *
     * <p>Why the positive control is not a way to the view (unit M3-U3, review 1, finding 3): the gate,
     * {@code IdentifiedViewGate} through {@code canSeeIdentified}, is the only door. {@code DataAccessArchitectureTest}
     * forbids every production class outside the identity module to read the constant {@code Permission.IDENTIFIED_VIEW}
     * (so no {@code hasPermission(dept, IDENTIFIED_VIEW)} or {@code permissionsIn(...).contains(IDENTIFIED_VIEW)} can be
     * written there) and forbids any {@code @PreAuthorize} or {@code @PostAuthorize} expression in production code to
     * name it, while only allow-listed classes (none yet) may ask the gate. So the system scope's holding is reachable
     * from no screen; this test may read the constant because tests are outside that rule.
     */
    @Test
    void aTaskScopeAndASystemScopeNeverHaveTheIdentifiedView() {
        assertThat(AccessContextHolder.callInDepartmentTask(
                        SEROLOGY,
                        "scope-test",
                        Permission.DEPARTMENT_LEVEL,
                        () -> AccessContextHolder.require().canSeeIdentified(SEROLOGY)))
                .isFalse();
        AccessContextHolder.runInSystemScope("scope-test", () -> {
            AccessContext system = AccessContextHolder.require();
            assertThat(system.hasPermission(SEROLOGY, IDENTIFIED_VIEW))
                    .as("positive control: the system scope holds it")
                    .isTrue();
            assertThat(system.canSeeIdentified(SEROLOGY)).isFalse();
        });
    }

    /**
     * As shipped (no department with the flag), M3.4's "off" holds through the flag: a Lab head grant in Serology
     * gives nothing. The catalog reads the flag from the directory, refuses it for a department it does not list, and
     * counts an unknown department as off.
     */
    @Test
    void withoutTheFlagNoGrantHasItAndTheCatalogReadsTheFlag() {
        AccessContext shipped = user(AccessContext.Grant.inDepartment(SEROLOGY, LAB_HEAD_ROLE));
        assertThat(shipped.canSeeIdentified(SEROLOGY)).isFalse();
        assertThat(shipped.permissionsIn(SEROLOGY)).isEqualTo(LAB_HEAD);

        assertThat(IDENTIFIED_CATALOG.hasIdentifiedView(SEROLOGY)).isTrue();
        assertThat(IDENTIFIED_CATALOG.hasIdentifiedView(HAEM_CHEM)).isFalse();
        assertThat(IDENTIFIED_CATALOG.hasIdentifiedView(UUID.randomUUID())).isFalse();
        assertThat(CATALOG.hasIdentifiedView(SEROLOGY)).isFalse();
        assertThat(DepartmentCatalog.of(List.of(
                                new DepartmentDirectory.Department(HAEM_CHEM, "haem-chem", "Haem/Chem", false, false),
                                new DepartmentDirectory.Department(
                                        SEROLOGY, "identtest", "Identified", false, false, true)))
                        .identifiedView())
                .containsExactly(SEROLOGY);
        assertThatThrownBy(() -> new DepartmentCatalog(Set.of(HAEM_CHEM), Set.of(), Set.of(), Set.of(SEROLOGY)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * The identified-view flag touches IDENTIFIED_VIEW alone (Errata 2 to section 5a, H5 Old (2); stage 5's import
     * permissions share DEPARTMENT_ONLY with it): a Senior scientist holds both import permissions in a department with
     * the view off (Haem/Chem in this catalog) exactly as in one with it on (Serology), and Data entry its IMPORT_LOAD;
     * only IDENTIFIED_VIEW differs between the two departments.
     */
    @Test
    void theIdentifiedViewFlagLeavesTheImportPermissionsAlone() {
        AccessContext seniorOff = identifiedUser(AccessContext.Grant.inDepartment(HAEM_CHEM, SENIOR_SCIENTIST_ROLE));
        AccessContext seniorOn = identifiedUser(AccessContext.Grant.inDepartment(SEROLOGY, SENIOR_SCIENTIST_ROLE));

        assertThat(seniorOff.permissionsIn(HAEM_CHEM))
                .as("the view off: the Senior scientist's set, both import permissions included")
                .isEqualTo(PermissionMatrixTest.SENIOR_SCIENTIST)
                .contains(IMPORT_LOAD, IMPORT_ACCEPT)
                .doesNotContain(IDENTIFIED_VIEW);
        Set<Permission> withTheView = EnumSet.copyOf(PermissionMatrixTest.SENIOR_SCIENTIST);
        withTheView.add(IDENTIFIED_VIEW);
        assertThat(seniorOn.permissionsIn(SEROLOGY))
                .as("the view on: the same set and the view")
                .isEqualTo(withTheView);
        assertThat(identifiedUser(AccessContext.Grant.inDepartment(HAEM_CHEM, DATA_ENTRY_ROLE))
                        .permissionsIn(HAEM_CHEM))
                .as("Data entry, the view off")
                .isEqualTo(DATA_ENTRY)
                .contains(IMPORT_LOAD);
    }

    private static AccessContext user(AccessContext.Grant... grants) {
        return AccessContext.forUser(UUID.randomUUID(), List.of(grants), CATALOG);
    }

    private static Set<Permission> withAlso(Set<Permission> permissions, Permission extra) {
        EnumSet<Permission> copy = EnumSet.copyOf(permissions);
        copy.add(extra);
        return copy;
    }
}
