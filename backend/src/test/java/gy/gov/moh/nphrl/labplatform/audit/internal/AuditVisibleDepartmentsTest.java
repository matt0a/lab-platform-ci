package gy.gov.moh.nphrl.labplatform.audit.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalog;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The audit page's {@code :visible} departments (main-application plan M3.7, erratum F2), without a Spring context:
 * the departments of the reader's catalog that are not sealed, plus {@link DepartmentFilter#NO_DEPARTMENT}, so the set
 * is never empty and no query binds an empty {@code IN ()}: also with every catalog department sealed and with an
 * empty catalog. Positive control: an unsealed department is in it, a restricted one included (D55).
 */
class AuditVisibleDepartmentsTest {

    private static final UUID HAEM_CHEM = UUID.fromString("01900000-0000-7000-8000-000000000101");
    private static final UUID RESTRICTED = UUID.fromString("01900000-0000-7000-8000-0000000001f1");
    private static final UUID SEALED = UUID.fromString("01900000-0000-7000-8000-0000000001f5");

    private static final Set<Permission> AUDITOR = EnumSet.of(Permission.AUDIT_READ, Permission.RESULT_READ);

    @Test
    void theVisibleDepartmentsAreTheUnsealedCatalogDepartmentsAndTheSentinel() {
        DepartmentCatalog catalog = new DepartmentCatalog(
                Set.of(HAEM_CHEM, RESTRICTED, SEALED), Set.of(RESTRICTED, SEALED), Set.of(SEALED));

        assertThat(AuditEventService.visibleDepartments(reader(catalog).catalogDepartmentsNotSealed()))
                .containsExactlyInAnyOrder(HAEM_CHEM, RESTRICTED, DepartmentFilter.NO_DEPARTMENT);
    }

    @Test
    void neverEmptyWithEveryDepartmentSealedOrNoDepartmentAtAll() {
        DepartmentCatalog allSealed = new DepartmentCatalog(
                Set.of(RESTRICTED, SEALED), Set.of(RESTRICTED, SEALED), Set.of(RESTRICTED, SEALED));

        assertThat(AuditEventService.visibleDepartments(reader(allSealed).catalogDepartmentsNotSealed()))
                .containsExactly(DepartmentFilter.NO_DEPARTMENT);
        assertThat(AuditEventService.visibleDepartments(
                        reader(DepartmentCatalog.EMPTY).catalogDepartmentsNotSealed()))
                .containsExactly(DepartmentFilter.NO_DEPARTMENT);
    }

    /**
     * What the catalog says, never what the reader covers: a reader who also holds a department grant in the sealed
     * department (so it can see that department) still does not get it, and a restricted department the reader cannot
     * see is still in it (D55: audit metadata of every unsealed department).
     */
    @Test
    void theCatalogsUnsealedDepartmentsAreNotTheReadersCoverage() {
        DepartmentCatalog catalog = new DepartmentCatalog(
                Set.of(HAEM_CHEM, RESTRICTED, SEALED), Set.of(RESTRICTED, SEALED), Set.of(SEALED));
        AccessContext readerAndSealedHead = AccessContext.forUser(
                UUID.randomUUID(),
                List.of(
                        AccessContext.Grant.allDepartments(AUDITOR),
                        AccessContext.Grant.inDepartment(SEALED, EnumSet.of(Permission.RESULT_READ))),
                catalog);

        assertThat(readerAndSealedHead.canSeeDepartment(SEALED))
                .as("positive control: the reader sees the sealed department through its grant there")
                .isTrue();
        assertThat(readerAndSealedHead.canSeeDepartment(RESTRICTED))
                .as("positive control: the reader does not cover the restricted department")
                .isFalse();
        assertThat(readerAndSealedHead.catalogDepartmentsNotSealed()).containsExactlyInAnyOrder(HAEM_CHEM, RESTRICTED);
    }

    /**
     * The withheld actors (unit M3-U3, review 1, finding 1): the users given, plus the sentinel {@code NO_USER}, so the
     * set is never empty and no query binds an empty {@code NOT IN ()}; the sentinel is an id no user has.
     */
    @Test
    void theWithheldActorsAreTheGivenUsersAndTheSentinelNeverEmpty() {
        UUID sealedOnly = UUID.fromString("01900000-0000-7000-8000-0000000002a1");

        assertThat(AuditEventService.withheldActors(Set.of(sealedOnly)))
                .containsExactlyInAnyOrder(sealedOnly, AuditEventService.NO_USER);
        assertThat(AuditEventService.withheldActors(Set.of())).containsExactly(AuditEventService.NO_USER);
        assertThat(AuditEventService.NO_USER).isEqualTo(new UUID(0L, 0L));
    }

    private static AccessContext reader(DepartmentCatalog catalog) {
        return AccessContext.forUser(UUID.randomUUID(), List.of(AccessContext.Grant.allDepartments(AUDITOR)), catalog);
    }
}
