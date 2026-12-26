package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.ScopingTestConfiguration.CheckedRead;
import gy.gov.moh.nphrl.labplatform.ScopingTestConfiguration.ScopedProbeService;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalog;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.results.internal.ResultRepository;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Department scoping at the service/repository level (plan §2.6 item 6, infrastructure layer), with the real
 * grants of the six seeded users: list queries return only allowed rows, load-by-id of a foreign row is empty,
 * {@code requireDepartment} refuses foreign departments and missing permissions, and with the Hibernate filter
 * deliberately disabled the service checks still refuse (defence in depth). Without a scope everything fails
 * closed. Each test inserts its own Haem/Chem and Serology rows and asserts on those ids.
 */
class AccessScopingIT extends DepartmentIsolationIT {

    @Autowired
    private ScopedProbeService service;

    @Autowired
    private ResultRepository results;

    @Autowired
    private TransactionTemplate transactions;

    private DepartmentRows haem;
    private DepartmentRows serology;

    @BeforeEach
    void rowsInBothDepartments() {
        haem = departmentRows(HAEM_CHEM);
        serology = departmentRows(SEROLOGY);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {SEROLOGY_HEAD, SEROLOGY_ENTRY})
    void serologyUsersListOnlySerologyRows(String username) {
        Map<String, Map<UUID, UUID>> listed = asUser(username, service::listAll);

        assertOnlyDepartment(listed, SEROLOGY);
        assertContainsRows(listed, serology);
        assertLacksRows(listed, haem);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {HAEM_CHEM_HEAD, HAEM_CHEM_ENTRY})
    void haemChemUsersListOnlyHaemChemRows(String username) {
        Map<String, Map<UUID, UUID>> listed = asUser(username, service::listAll);

        assertOnlyDepartment(listed, HAEM_CHEM);
        assertContainsRows(listed, haem);
        assertLacksRows(listed, serology);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {DIRECTOR, ADMIN})
    void directorAndAdminListBothDepartments(String username) {
        Map<String, Map<UUID, UUID>> listed = asUser(username, service::listAll);

        assertContainsRows(listed, haem);
        assertContainsRows(listed, serology);
    }

    @Test
    void loadByIdOfAForeignRowIsEmptyForEveryDepartmentOwnedEntity() {
        Map<String, Boolean> foreign = asUser(SEROLOGY_ENTRY, () -> service.findEachById(haem.departmentOwnedIds()));
        Map<String, Boolean> own = asUser(SEROLOGY_ENTRY, () -> service.findEachById(serology.departmentOwnedIds()));

        assertThat(foreign)
                .hasSize(9)
                .allSatisfy((entity, found) -> assertThat(found)
                        .as("%s of Haem/Chem loaded by id in a Serology scope", entity)
                        .isFalse());
        assertThat(own)
                .hasSize(9)
                .allSatisfy((entity, found) ->
                        assertThat(found).as("own %s loaded by id", entity).isTrue());
        assertThat(asUser(DIRECTOR, () -> service.findEachById(haem.departmentOwnedIds())))
                .allSatisfy((entity, found) -> assertThat(found).isTrue());
    }

    @Test
    void existsByIdDoesNotConfirmAForeignRow() {
        Map<String, Boolean> foreign = asUser(SEROLOGY_ENTRY, () -> service.existsEachById(haem.departmentOwnedIds()));
        Map<String, Boolean> own = asUser(SEROLOGY_ENTRY, () -> service.existsEachById(serology.departmentOwnedIds()));
        Map<String, Boolean> director = asUser(DIRECTOR, () -> service.existsEachById(haem.departmentOwnedIds()));

        assertThat(foreign)
                .hasSize(9)
                .allSatisfy((entity, exists) -> assertThat(exists)
                        .as("existsById of a Haem/Chem %s in a Serology scope", entity)
                        .isFalse());
        assertThat(own)
                .hasSize(9)
                .allSatisfy((entity, exists) ->
                        assertThat(exists).as("own %s", entity).isTrue());
        assertThat(director)
                .hasSize(9)
                .allSatisfy((entity, exists) ->
                        assertThat(exists).as("Director %s", entity).isTrue());
    }

    @Test
    void getReferenceByIdNeverYieldsAForeignRow() {
        assertThatThrownBy(() -> asUser(SEROLOGY_ENTRY, () -> service.departmentThroughReference(haem.resultId())))
                .as("touching a reference to a Haem/Chem result in a Serology scope")
                .isInstanceOfAny(
                        jakarta.persistence.EntityNotFoundException.class,
                        org.springframework.orm.jpa.JpaObjectRetrievalFailureException.class,
                        org.hibernate.ObjectNotFoundException.class);

        assertThat(asUser(SEROLOGY_ENTRY, () -> service.departmentThroughReference(serology.resultId())))
                .isEqualTo(SEROLOGY);
        assertThat(asUser(DIRECTOR, () -> service.departmentThroughReference(haem.resultId())))
                .isEqualTo(HAEM_CHEM);
        assertThat(asUser(DIRECTOR, () -> service.departmentThroughReference(serology.resultId())))
                .isEqualTo(SEROLOGY);
    }

    @Test
    void queriesNamingAForeignDepartmentReturnNothing() {
        List<UUID> foreign = asUser(SEROLOGY_ENTRY, () -> service.resultIdsOfDepartmentUnchecked(HAEM_CHEM));
        List<UUID> own = asUser(SEROLOGY_ENTRY, () -> service.resultIdsOfDepartmentUnchecked(SEROLOGY));

        assertThat(foreign).isEmpty();
        assertThat(own).contains(serology.resultId());
    }

    @Test
    void countsAreScopedToo() {
        long serologyCount = asUser(SEROLOGY_ENTRY, service::countResults);
        long all = asUser(ADMIN, service::countResults);
        long expectedSerology = jdbc.sql("SELECT count(*) FROM result WHERE department_id = :d")
                .param("d", SEROLOGY)
                .query(Long.class)
                .single();

        assertThat(serologyCount).isEqualTo(expectedSerology);
        assertThat(all).isGreaterThan(serologyCount);
    }

    @Test
    void filterIsBoundFromTheScopeAtTransactionStart() {
        assertThat(asUser(SEROLOGY_ENTRY, service::boundDepartmentIds)).contains(Set.of(SEROLOGY));
        assertThat(asUser(HAEM_CHEM_HEAD, service::boundDepartmentIds)).contains(Set.of(HAEM_CHEM));
        // Main-application plan M3.6: no user scope disables the filter; the Director is bound to the explicit list,
        // every unsealed department in the table. (A system scope still disables it, below.)
        assertThat(asUser(DIRECTOR, service::boundDepartmentIds)).contains(unsealedDepartments());
        // S3b.1 review: the Admin (no RESTRICTED_DEPARTMENT_ACCESS) is bound to its explicit list, even while no
        // department is restricted, so a department the catalog does not know yet is never read.
        assertThat(asUser(ADMIN, service::boundDepartmentIds)).contains(Set.of(HAEM_CHEM, SEROLOGY));
        assertThat(AccessContextHolder.callInSystemScope("scope-test", service::boundDepartmentIds))
                .isEmpty();
        assertThat(AccessContextHolder.callInDepartmentTask(
                        SEROLOGY, "scope-test", Set.of(Permission.RESULT_READ), service::boundDepartmentIds))
                .contains(Set.of(SEROLOGY));
    }

    /** Every unsealed department in the table: the Director's explicit list (M3.6). */
    private Set<UUID> unsealedDepartments() {
        return Set.copyOf(jdbc.sql("SELECT id FROM department WHERE NOT sealed")
                .query(UUID.class)
                .list());
    }

    @Test
    void userWithoutGrantsSeesNoRows() {
        AccessContext nobody = AccessContext.forUser(UUID.randomUUID(), List.of(), DepartmentCatalog.EMPTY);

        Map<String, Map<UUID, UUID>> listed = within(nobody, service::listAll);

        assertThat(listed)
                .allSatisfy((entity, rows) -> assertThat(rows).as(entity).isEmpty());
        assertThat(within(nobody, service::boundDepartmentIds)).contains(Set.of(DepartmentFilter.NO_DEPARTMENT));
    }

    @Test
    void departmentTaskScopeSeesOnlyItsDepartmentAndSystemScopeSeesAll() {
        Map<String, Map<UUID, UUID>> task = AccessContextHolder.callInDepartmentTask(
                SEROLOGY, "scope-test", Set.of(Permission.RESULT_READ), service::listAll);
        Map<String, Map<UUID, UUID>> system = AccessContextHolder.callInSystemScope("scope-test", service::listAll);

        assertOnlyDepartment(task, SEROLOGY);
        assertContainsRows(task, serology);
        assertLacksRows(task, haem);
        assertContainsRows(system, haem);
        assertContainsRows(system, serology);
    }

    @Test
    void requireDepartmentRefusesForeignDepartmentsAndMissingPermissions() {
        AccessContext serologyEntry = accessContextOf(SEROLOGY_ENTRY);
        AccessContext haemHead = accessContextOf(HAEM_CHEM_HEAD);
        AccessContext director = accessContextOf(DIRECTOR);
        AccessContext admin = accessContextOf(ADMIN);

        assertThatThrownBy(() -> serologyEntry.requireDepartment(HAEM_CHEM, Permission.RESULT_READ))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> serologyEntry.requireDepartment(SEROLOGY, Permission.QC_CORRECTIVE_ACTION))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> serologyEntry.requireDepartment(SEROLOGY, Permission.EXPORT))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> haemHead.requireDepartment(SEROLOGY, Permission.RESULT_ENTER))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> director.requireDepartment(HAEM_CHEM, Permission.RESULT_ENTER))
                .isInstanceOf(AccessDeniedException.class);

        assertThatCode(() -> {
                    serologyEntry.requireDepartment(SEROLOGY, Permission.RESULT_ENTER);
                    haemHead.requireDepartment(HAEM_CHEM, Permission.QC_CORRECTIVE_ACTION);
                    director.requireDepartment(SEROLOGY, Permission.EXPORT);
                    admin.requirePermission(Permission.AUDIT_READ);
                    // D55 (S3b.1): the Director reads the audit log too, through the all-departments grant.
                    director.requireGlobalPermission(Permission.AUDIT_READ);
                    admin.requireGlobalPermission(Permission.AUDIT_READ);
                })
                .doesNotThrowAnyException();
        // The same checks through the holder, inside the user's scope.
        assertThatThrownBy(() -> within(serologyEntry, () -> {
                    AccessContextHolder.requireDepartment(HAEM_CHEM, Permission.RESULT_READ);
                    return null;
                }))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void withTheFilterDisabledTheServiceChecksStillRefuse() {
        // Sanity: with the filter on, the foreign row is not even loaded.
        CheckedRead filtered = asUser(SEROLOGY_ENTRY, () -> service.readResultChecked(haem.resultId(), false));
        assertThat(filtered.loaded()).isFalse();

        // Filter off: the row is loaded, but the permission check refuses to return it ...
        CheckedRead unfiltered = asUser(SEROLOGY_ENTRY, () -> service.readResultChecked(haem.resultId(), true));
        assertThat(unfiltered.loaded()).isTrue();
        assertThat(unfiltered.returned()).isEmpty();

        // ... and a list for the foreign department is refused before any query.
        assertThatThrownBy(() -> asUser(SEROLOGY_ENTRY, () -> service.resultIdsOfDepartmentChecked(HAEM_CHEM, true)))
                .isInstanceOf(AccessDeniedException.class);

        // Own rows still work with the filter off.
        CheckedRead own = asUser(SEROLOGY_ENTRY, () -> service.readResultChecked(serology.resultId(), true));
        assertThat(own.returned()).isPresent();
        assertThat(asUser(SEROLOGY_ENTRY, () -> service.resultIdsOfDepartmentChecked(SEROLOGY, true)))
                .contains(serology.resultId());
    }

    @Test
    void aScopedServiceCalledWithoutAScopeFailsClosed() {
        assertThat(AccessContextHolder.current()).isEmpty();

        assertThatThrownBy(service::listAll)
                .rootCause()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fail closed");
        assertThatThrownBy(() -> service.findEachById(haem.departmentOwnedIds()))
                .rootCause()
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(service::countResults).rootCause().isInstanceOf(IllegalStateException.class);
        // A repository used directly, without a service, fails closed as well.
        assertThatThrownBy(() -> results.findById(serology.resultId()))
                .rootCause()
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.readResultChecked(serology.resultId(), true))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aTransactionStartedBeforeTheScopeStaysClosed() {
        // The wrong order (transaction, then scope) is refused when the scope is opened ...
        assertThatThrownBy(() -> transactions.execute(status -> AccessContextHolder.callInDepartmentTask(
                        SEROLOGY, "scope-test", Set.of(Permission.RESULT_READ), service::listAll)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("before the transaction");
        // ... and a transaction that began without a scope cannot read department-owned rows at all.
        assertThatThrownBy(() -> transactions.execute(status -> results.findAll()))
                .rootCause()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fail closed");
    }

    private <T> T asUser(String username, Supplier<T> work) {
        return within(accessContextOf(username), work);
    }

    private static <T> T within(AccessContext context, Supplier<T> work) {
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(context)) {
            return work.get();
        } finally {
            assertThat(AccessContextHolder.current()).isEmpty();
        }
    }

    private static void assertOnlyDepartment(Map<String, Map<UUID, UUID>> listed, UUID department) {
        assertThat(listed).hasSize(9);
        listed.forEach((entity, rows) -> assertThat(Set.copyOf(rows.values()))
                .as("departments of listed %s rows", entity)
                .containsOnly(department));
    }

    private static void assertContainsRows(Map<String, Map<UUID, UUID>> listed, DepartmentRows rows) {
        rows.departmentOwnedIds()
                .forEach((entity, id) ->
                        assertThat(listed.get(entity)).as("%s rows", entity).containsEntry(id, rows.departmentId()));
    }

    private static void assertLacksRows(Map<String, Map<UUID, UUID>> listed, DepartmentRows rows) {
        rows.departmentOwnedIds()
                .forEach((entity, id) ->
                        assertThat(listed.get(entity)).as("%s rows", entity).doesNotContainKey(id));
    }
}
