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
import static gy.gov.moh.nphrl.labplatform.identity.PermissionMatrixTest.ADMIN;
import static gy.gov.moh.nphrl.labplatform.identity.PermissionMatrixTest.DATA_ENTRY;
import static gy.gov.moh.nphrl.labplatform.identity.PermissionMatrixTest.DATA_ENTRY_ROLE;
import static gy.gov.moh.nphrl.labplatform.identity.PermissionMatrixTest.LAB_HEAD_ROLE;
import static gy.gov.moh.nphrl.labplatform.identity.SeparationOfDuties.Rule.ADMINISTRATION_AND_LAB_DATA_WRITES;
import static gy.gov.moh.nphrl.labplatform.identity.SeparationOfDuties.Rule.IDENTITY_STORE_AND_ALL_DEPARTMENTS_RESULT_READ;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * The request-time separation-of-duties rules of main-application plan M3.5, plan (f), without a Spring context (tests
 * first): D36 (user administration and lab-data writes) and D40 (the identity store and an all-departments result
 * read). Every refusal has its positive control: the same permission is held when the other side is absent.
 */
@ExtendWith(OutputCaptureExtension.class)
public class SeparationOfDutiesTest {

    private static final UUID HAEM_CHEM = UUID.fromString("01900000-0000-7000-8000-000000000101");
    private static final UUID SEROLOGY = UUID.fromString("01900000-0000-7000-8000-000000000102");
    private static final UUID RESTRICTED = UUID.fromString("01900000-0000-7000-8000-0000000001f1");

    private static final DepartmentCatalog CATALOG =
            new DepartmentCatalog(Set.of(HAEM_CHEM, SEROLOGY, RESTRICTED), Set.of(RESTRICTED));

    /** The Admin's permissions without USER_ADMIN: an all-departments reader with no separation conflict. */
    private static final Set<Permission> ALL_DEPARTMENTS_READER = without(ADMIN, USER_ADMIN);

    /**
     * D36's lab-data writes, written out from plan (f) (section 5a): never taken from
     * {@link SeparationOfDuties#LAB_DATA_WRITES}, the code under test (code review of unit M3-U2, round 1, finding 1).
     * Public for the integration and effective-permission tests, which use the same plan list. Stage 5 adds the two
     * import permissions (plan section 5c (i), errata E50 and E51).
     */
    public static final List<Permission> PLANNED_LAB_DATA_WRITES = List.of(
            SAMPLE_REGISTER, RESULT_ENTER, QC_ENTER, QC_CORRECTIVE_ACTION, RESULT_VERIFY, IMPORT_LOAD, IMPORT_ACCEPT);

    /**
     * The lab-data writes that only a department grant gives (plan section 5c (i), errata E50 and E51), written out
     * here: never read from {@link Permission#DEPARTMENT_ONLY}, the code under test. An all-departments grant of one of
     * them gives nothing, so it makes no D36 conflict.
     */
    static final List<Permission> PLANNED_DEPARTMENT_ONLY_WRITES = List.of(IMPORT_LOAD, IMPORT_ACCEPT);

    /**
     * Every other permission, each decided NOT to be a lab-data write for D36 (reads, administration, the identity
     * store and the identified view, which have their own rules). With {@link #PLANNED_LAB_DATA_WRITES} it partitions
     * {@link Permission}: a new constant is in neither list until someone decides (privacy review of unit M3-U2,
     * note 4; plan Amendment 23 (q) adds QC_SIGN_OFF and QC_CORRECTIVE_ACTION_FINAL to the writes in M3.17a).
     */
    public static final List<Permission> NOT_LAB_DATA_WRITES = List.of(
            RESULT_READ,
            DASHBOARD_READ,
            HUB_READ,
            QC_READ,
            EXPORT,
            ALERT_READ,
            AUDIT_READ,
            AI_ASK,
            RESTRICTED_DEPARTMENT_ACCESS,
            USER_ADMIN,
            IDENTIFIED_VIEW,
            IDENTITY_STORE_READ);

    private static final String D36_WARNING = "A user's grants break separation-of-duties rule D36";
    private static final String D40_WARNING = "A user's grants break separation-of-duties rule D40";

    // ---- D36 ----

    @Test
    void anAdminWithADataEntryGrantHoldsNeitherUserAdministrationNorAnyLabDataWrite() {
        AccessContext mixed = user(
                AccessContext.Grant.allDepartments(ADMIN), AccessContext.Grant.inDepartment(SEROLOGY, DATA_ENTRY_ROLE));

        assertThat(mixed.hasGlobalPermission(USER_ADMIN)).isFalse();
        assertThat(mixed.hasPermission(USER_ADMIN)).isFalse();
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY, RESTRICTED)) {
            assertThat(mixed.permissionsIn(department))
                    .as("no lab-data write in %s", department)
                    .doesNotContainAnyElementsOf(PLANNED_LAB_DATA_WRITES);
        }
        assertThat(mixed.permissions()).doesNotContainAnyElementsOf(PLANNED_LAB_DATA_WRITES);
        assertThat(mixed.hasPermission(SEROLOGY, RESULT_READ))
                .as("reads are kept")
                .isTrue();
        assertThat(mixed.hasPermission(SEROLOGY, QC_READ)).isTrue();
        assertThat(mixed.hasGlobalPermission(AUDIT_READ))
                .as("the audit log is kept")
                .isTrue();

        // Positive controls: each side alone, and the Data entry grant next to an all-departments reader.
        AccessContext admin = user(AccessContext.Grant.allDepartments(ADMIN));
        AccessContext entry = user(AccessContext.Grant.inDepartment(SEROLOGY, DATA_ENTRY_ROLE));
        AccessContext reader = user(
                AccessContext.Grant.allDepartments(ALL_DEPARTMENTS_READER),
                AccessContext.Grant.inDepartment(SEROLOGY, DATA_ENTRY_ROLE));
        assertThat(admin.hasGlobalPermission(USER_ADMIN)).isTrue();
        assertThat(entry.permissionsIn(SEROLOGY)).isEqualTo(DATA_ENTRY);
        assertThat(reader.hasPermission(SEROLOGY, RESULT_ENTER)).isTrue();
        assertThat(reader.permissionsIn(SEROLOGY)).containsAll(DATA_ENTRY);
    }

    /**
     * Each of the seven lab-data writes (plan (f)'s five, RESULT_VERIFY included, and stage 5's two import permissions)
     * makes the conflict with USER_ADMIN through a department grant: both sides withheld, the reads kept. Through an
     * all-departments grant, plan (f)'s five make it too; the two department-only import writes give nothing there, so
     * they make no conflict and USER_ADMIN is kept (errata E50 and E51). Positive controls per write: the write alone is
     * held, and USER_ADMIN alone is held. A read-only department grant makes no conflict. The writes come from the plan's
     * lists in this test, never from the code under test.
     */
    @Test
    void eachLabDataWriteAloneMakesTheConflictAndAReadOnlyGrantDoesNot() {
        assertThat(PLANNED_LAB_DATA_WRITES).hasSize(7);
        for (Permission write : PLANNED_LAB_DATA_WRITES) {
            AccessContext writeAlone = AccessContext.forUser(
                    UUID.randomUUID(),
                    List.of(AccessContext.Grant.inDepartment(HAEM_CHEM, EnumSet.of(write, RESULT_READ))),
                    CATALOG);
            assertThat(writeAlone.hasPermission(HAEM_CHEM, write))
                    .as("positive control: %s alone is held", write)
                    .isTrue();
            AccessContext bothInAllDepartments = AccessContext.forUser(
                    UUID.randomUUID(),
                    List.of(
                            AccessContext.Grant.allDepartments(EnumSet.of(USER_ADMIN, RESULT_READ)),
                            AccessContext.Grant.allDepartments(EnumSet.of(write))),
                    CATALOG);
            assertThat(bothInAllDepartments.hasPermission(HAEM_CHEM, write))
                    .as("%s through an all-departments grant", write)
                    .isFalse();
            if (PLANNED_DEPARTMENT_ONLY_WRITES.contains(write)) {
                List<AccessContext.Grant> allDepartmentsGrants = List.of(
                        AccessContext.Grant.allDepartments(EnumSet.of(USER_ADMIN, RESULT_READ)),
                        AccessContext.Grant.allDepartments(EnumSet.of(write)));
                assertThat(SeparationOfDuties.broken(allDepartmentsGrants))
                        .as("%s through an all-departments grant gives nothing, so no D36 conflict", write)
                        .isEmpty();
                assertThat(bothInAllDepartments.permissions())
                        .as("%s is held in no department", write)
                        .doesNotContain(write);
                assertThat(bothInAllDepartments.hasGlobalPermission(USER_ADMIN))
                        .as("%s through an all-departments grant: USER_ADMIN kept", write)
                        .isTrue();
            } else {
                assertThat(bothInAllDepartments.hasGlobalPermission(USER_ADMIN))
                        .as("%s through an all-departments grant", write)
                        .isFalse();
            }
            List<AccessContext.Grant> grants = List.of(
                    AccessContext.Grant.allDepartments(EnumSet.of(USER_ADMIN, RESULT_READ)),
                    AccessContext.Grant.inDepartment(HAEM_CHEM, EnumSet.of(write, RESULT_READ)));

            assertThat(SeparationOfDuties.broken(grants))
                    .as("%s", write)
                    .containsExactly(ADMINISTRATION_AND_LAB_DATA_WRITES);
            AccessContext context = AccessContext.forUser(UUID.randomUUID(), grants, CATALOG);
            assertThat(context.hasPermission(HAEM_CHEM, write)).as("%s", write).isFalse();
            assertThat(context.hasGlobalPermission(USER_ADMIN)).as("%s", write).isFalse();
            assertThat(context.hasPermission(HAEM_CHEM, RESULT_READ)).isTrue();
        }
        List<AccessContext.Grant> readOnly = List.of(
                AccessContext.Grant.allDepartments(EnumSet.of(USER_ADMIN, RESULT_READ)),
                AccessContext.Grant.inDepartment(HAEM_CHEM, EnumSet.of(RESULT_READ, DASHBOARD_READ)));
        assertThat(SeparationOfDuties.broken(readOnly)).as("positive control").isEmpty();
        assertThat(AccessContext.forUser(UUID.randomUUID(), readOnly, CATALOG).hasGlobalPermission(USER_ADMIN))
                .isTrue();
    }

    /**
     * Main-application plan M3.4b (D324): D36 is written over the permission {@code USER_ADMIN}, not over the Admin
     * role, so the quality assurance role (the audit log and account management only, for all departments) breaks it
     * with a Data entry grant: both sides withheld ({@code USER_ADMIN} and every lab-data write), the audit log kept.
     * Control: with a Viewer grant (no write) nothing is broken and the holder keeps both its permissions.
     */
    @Test
    void theQualityAssuranceRoleWithADataEntryGrantBreaksD36AndWithAViewerGrantDoesNot() {
        Set<Permission> qualityAssurance = EnumSet.of(AUDIT_READ, USER_ADMIN);
        List<AccessContext.Grant> withEntry = List.of(
                AccessContext.Grant.allDepartments(qualityAssurance),
                AccessContext.Grant.inDepartment(HAEM_CHEM, DATA_ENTRY_ROLE));

        assertThat(SeparationOfDuties.broken(withEntry)).containsExactly(ADMINISTRATION_AND_LAB_DATA_WRITES);
        List<AccessContext.Grant> enforced = SeparationOfDuties.enforce(withEntry);
        assertThat(enforced.get(0).permissions()).containsExactly(AUDIT_READ);
        assertThat(enforced.get(1).permissions())
                .doesNotContainAnyElementsOf(PLANNED_LAB_DATA_WRITES)
                .contains(RESULT_READ, QC_READ, DASHBOARD_READ);
        AccessContext mixed = AccessContext.forUser(UUID.randomUUID(), withEntry, CATALOG);
        assertThat(mixed.hasGlobalPermission(AUDIT_READ)).isTrue();
        assertThat(mixed.hasGlobalPermission(USER_ADMIN)).isFalse();
        assertThat(mixed.permissions()).doesNotContainAnyElementsOf(PLANNED_LAB_DATA_WRITES);

        List<AccessContext.Grant> withViewer = List.of(
                AccessContext.Grant.allDepartments(qualityAssurance),
                AccessContext.Grant.inDepartment(HAEM_CHEM, EnumSet.of(DASHBOARD_READ)));
        assertThat(SeparationOfDuties.broken(withViewer)).as("positive control").isEmpty();
        AccessContext viewer = AccessContext.forUser(UUID.randomUUID(), withViewer, CATALOG);
        assertThat(viewer.hasGlobalPermission(USER_ADMIN)).isTrue();
        assertThat(viewer.hasGlobalPermission(AUDIT_READ)).isTrue();
        assertThat(viewer.permissionsIn(HAEM_CHEM)).containsExactly(DASHBOARD_READ);
    }

    /**
     * Every permission is decided for D36: it is in exactly one of the two hand-written lists, so a new constant fails
     * here until someone decides whether it is a lab-data write (privacy review of unit M3-U2, note 4); and the code's
     * {@link SeparationOfDuties#LAB_DATA_WRITES} holds exactly the plan's writes.
     */
    @Test
    void everyPermissionIsDecidedAsALabDataWriteOrNot() {
        assertThat(PLANNED_LAB_DATA_WRITES).doesNotContainAnyElementsOf(NOT_LAB_DATA_WRITES);
        for (Permission permission : Permission.values()) {
            assertThat(PLANNED_LAB_DATA_WRITES.contains(permission) || NOT_LAB_DATA_WRITES.contains(permission))
                    .as(
                            "%s: decide whether D36 counts it as a lab-data write, and add it to one of the two lists",
                            permission)
                    .isTrue();
        }
        assertThat(PLANNED_LAB_DATA_WRITES.size() + NOT_LAB_DATA_WRITES.size()).isEqualTo(Permission.values().length);
        assertThat(SeparationOfDuties.LAB_DATA_WRITES).containsExactlyInAnyOrderElementsOf(PLANNED_LAB_DATA_WRITES);
    }

    /**
     * The department-only set is exactly the identified view (M3.4) and the hand-written department-only writes of
     * stage 5 (errata E50 and E51).
     */
    @Test
    void theDepartmentOnlyPermissionsAreTheIdentifiedViewAndTheImportWrites() {
        List<Permission> expected = new ArrayList<>(PLANNED_DEPARTMENT_ONLY_WRITES);
        expected.add(IDENTIFIED_VIEW);
        assertThat(Permission.DEPARTMENT_ONLY).containsExactlyInAnyOrderElementsOf(expected);
    }

    /** One all-departments role holding both sides (a misconfigured role) is a conflict too. */
    @Test
    void oneAllDepartmentsRoleHoldingBothSidesGivesNeither() {
        AccessContext context =
                user(AccessContext.Grant.allDepartments(EnumSet.of(USER_ADMIN, RESULT_ENTER, RESULT_READ)));

        assertThat(context.hasGlobalPermission(USER_ADMIN)).isFalse();
        assertThat(context.hasPermission(HAEM_CHEM, RESULT_ENTER)).isFalse();
        assertThat(context.hasPermission(HAEM_CHEM, RESULT_READ)).isTrue();
    }

    /**
     * USER_ADMIN from a department grant gives nothing (M3.4, GLOBAL_ONLY), so it makes no conflict: the department's
     * writes stay. This is the rule's precondition, not an exception to it.
     */
    @Test
    void userAdministrationThatADepartmentGrantCannotGiveMakesNoConflict() {
        List<AccessContext.Grant> grants =
                List.of(AccessContext.Grant.inDepartment(HAEM_CHEM, EnumSet.of(USER_ADMIN, RESULT_ENTER, RESULT_READ)));

        assertThat(SeparationOfDuties.broken(grants)).isEmpty();
        AccessContext context = AccessContext.forUser(UUID.randomUUID(), grants, CATALOG);
        assertThat(context.hasPermission(HAEM_CHEM, RESULT_ENTER)).isTrue();
        assertThat(context.hasGlobalPermission(USER_ADMIN)).isFalse();
    }

    // ---- D40 ----

    @Test
    void theIdentityStoreWithAnAllDepartmentsResultReadGivesNeither() {
        AccessContext context = user(
                AccessContext.Grant.allDepartments(EnumSet.of(RESULT_READ, DASHBOARD_READ)),
                AccessContext.Grant.allDepartments(EnumSet.of(IDENTITY_STORE_READ)),
                AccessContext.Grant.inDepartment(SEROLOGY, EnumSet.of(RESULT_READ)));

        assertThat(context.hasPermission(IDENTITY_STORE_READ)).isFalse();
        assertThat(context.hasGlobalPermission(IDENTITY_STORE_READ)).isFalse();
        assertThat(context.hasPermission(HAEM_CHEM, RESULT_READ))
                .as("the all-departments grant's result read is withheld")
                .isFalse();
        assertThat(context.hasGlobalPermission(RESULT_READ)).isFalse();
        assertThat(context.hasPermission(HAEM_CHEM, DASHBOARD_READ))
                .as("other reads stay")
                .isTrue();
        assertThat(context.hasPermission(SEROLOGY, RESULT_READ))
                .as("a department grant's result read is not part of the rule")
                .isTrue();
    }

    /** Positive controls for D40: the identity store with a department result read, and either side alone. */
    @Test
    void theIdentityStoreWithADepartmentResultReadOrAloneIsKept() {
        AccessContext department =
                user(AccessContext.Grant.inDepartment(HAEM_CHEM, EnumSet.of(IDENTITY_STORE_READ, RESULT_READ)));
        AccessContext storeAlone =
                user(AccessContext.Grant.allDepartments(EnumSet.of(IDENTITY_STORE_READ, DASHBOARD_READ)));
        AccessContext readerAlone = user(AccessContext.Grant.allDepartments(EnumSet.of(RESULT_READ)));

        assertThat(department.hasPermission(HAEM_CHEM, IDENTITY_STORE_READ)).isTrue();
        assertThat(department.hasPermission(HAEM_CHEM, RESULT_READ)).isTrue();
        assertThat(storeAlone.hasGlobalPermission(IDENTITY_STORE_READ)).isTrue();
        assertThat(readerAlone.hasPermission(HAEM_CHEM, RESULT_READ)).isTrue();
    }

    // ---- both, order, warning ----

    @Test
    void bothRulesAreJudgedOnTheSameGrantsInAnyOrder() {
        List<AccessContext.Grant> grants = List.of(
                AccessContext.Grant.allDepartments(ADMIN),
                AccessContext.Grant.allDepartments(EnumSet.of(IDENTITY_STORE_READ)),
                AccessContext.Grant.inDepartment(HAEM_CHEM, LAB_HEAD_ROLE));
        List<AccessContext.Grant> reversed = new ArrayList<>(grants);
        Collections.reverse(reversed);

        assertThat(SeparationOfDuties.broken(grants))
                .containsExactlyInAnyOrder(
                        ADMINISTRATION_AND_LAB_DATA_WRITES, IDENTITY_STORE_AND_ALL_DEPARTMENTS_RESULT_READ);
        AccessContext forward = AccessContext.forUser(UUID.randomUUID(), grants, CATALOG);
        AccessContext backward = AccessContext.forUser(UUID.randomUUID(), reversed, CATALOG);
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY, RESTRICTED)) {
            assertThat(forward.permissionsIn(department)).isEqualTo(backward.permissionsIn(department));
        }
        assertThat(forward.permissions()).isEqualTo(backward.permissions());
        assertThat(forward.permissions())
                .doesNotContain(USER_ADMIN, IDENTITY_STORE_READ)
                .doesNotContainAnyElementsOf(PLANNED_LAB_DATA_WRITES);
        assertThat(forward.hasPermission(HAEM_CHEM, RESULT_READ))
                .as("the Lab head grant's own result read stays; only the all-departments one is withheld")
                .isTrue();
        assertThat(forward.hasPermission(SEROLOGY, RESULT_READ)).isFalse();
    }

    /**
     * One fixed warning per broken rule, naming the decision only (never the user, a username or a department); a clean
     * grant set and {@code broken} itself log nothing.
     */
    @Test
    void eachBrokenRuleLogsOneFixedWarningWithoutIdentifiers(CapturedOutput output) {
        UUID userId = UUID.randomUUID();
        int before = output.getAll().length();

        AccessContext.forUser(userId, List.of(AccessContext.Grant.allDepartments(ADMIN)), CATALOG);
        SeparationOfDuties.broken(List.of(
                AccessContext.Grant.allDepartments(ADMIN),
                AccessContext.Grant.inDepartment(SEROLOGY, DATA_ENTRY_ROLE)));
        assertThat(output.getAll().substring(before))
                .as("positive control: a clean set, and broken() alone, log nothing")
                .doesNotContain("separation-of-duties");

        AccessContext.forUser(
                userId,
                List.of(
                        AccessContext.Grant.allDepartments(ADMIN),
                        AccessContext.Grant.allDepartments(EnumSet.of(IDENTITY_STORE_READ)),
                        AccessContext.Grant.inDepartment(SEROLOGY, DATA_ENTRY_ROLE)),
                CATALOG);
        String logged = output.getAll().substring(before);

        assertThat(logged.split(D36_WARNING, -1)).hasSize(2);
        assertThat(logged.split(D40_WARNING, -1)).hasSize(2);
        assertThat(logged).contains("WARN").contains("both sides are withheld.");
        assertThat(logged)
                .doesNotContain(userId.toString())
                .doesNotContain(SEROLOGY.toString())
                .doesNotContain("USER_ADMIN");
    }

    private static AccessContext user(AccessContext.Grant... grants) {
        return AccessContext.forUser(UUID.randomUUID(), List.of(grants), CATALOG);
    }

    private static Set<Permission> without(Set<Permission> permissions, Permission removed) {
        EnumSet<Permission> copy = EnumSet.copyOf(permissions);
        copy.remove(removed);
        return copy;
    }
}
