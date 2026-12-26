package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.config.internal.TestDefinition;
import gy.gov.moh.nphrl.labplatform.config.internal.TestDefinitionRepository;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcRun;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcRunRepository;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcRunStatus;
import gy.gov.moh.nphrl.labplatform.results.internal.ResultComponent;
import gy.gov.moh.nphrl.labplatform.results.internal.ResultComponentRepository;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import java.util.function.Supplier;
import org.hibernate.Session;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Fail-closed writes (defence in depth behind the service checks): a Hibernate pre-insert/update/delete listener
 * refuses any write of a department-owned row when no scope is open or the scope cannot see the row's
 * department. Also proves that HQL bulk DML ({@code deleteAllInBatch}, {@code @Modifying}-style statements) is
 * restricted by the department filter in Hibernate 7.4, and fails closed without a scope.
 */
class DepartmentWriteGuardIT extends DepartmentIsolationIT {

    @Autowired
    private TestDefinitionRepository tests;

    @Autowired
    private ResultComponentRepository components;

    @Autowired
    private QcRunRepository runs;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private TransactionTemplate transactions;

    private DepartmentRows haem;
    private DepartmentRows serology;

    @BeforeEach
    void rowsInBothDepartments() {
        haem = departmentRows(HAEM_CHEM);
        serology = departmentRows(SEROLOGY);
    }

    @Test
    void insertWithoutAScopeIsRefused() {
        String code = uniqueCode();

        assertThatThrownBy(() -> transactions.executeWithoutResult(
                        status -> tests.saveAndFlush(TestDefinition.qualitative(SEROLOGY, code, "Probe test"))))
                .rootCause()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No access scope");
        assertThat(testsWithCode(code)).isZero();
    }

    @Test
    void insertingAForeignDepartmentsRowIsRefused() {
        String code = uniqueCode();

        assertThatThrownBy(() -> asUser(
                        SEROLOGY_ENTRY,
                        () -> transactions.execute(status ->
                                tests.saveAndFlush(TestDefinition.qualitative(HAEM_CHEM, code, "Probe test")))))
                .satisfies(DepartmentWriteGuardIT::refusedForTheDepartment);
        assertThatThrownBy(() -> AccessContextHolder.callInDepartmentTask(
                        SEROLOGY,
                        "write-test",
                        Permission.DEPARTMENT_LEVEL,
                        () -> transactions.execute(status ->
                                tests.saveAndFlush(TestDefinition.qualitative(HAEM_CHEM, code, "Probe test")))))
                .satisfies(DepartmentWriteGuardIT::refusedForTheDepartment);
        assertThat(testsWithCode(code)).isZero();
    }

    @Test
    void insertingAnOwnDepartmentsRowWorks() {
        String code = uniqueCode();

        asUser(
                SEROLOGY_ENTRY,
                () -> transactions.execute(
                        status -> tests.saveAndFlush(TestDefinition.qualitative(SEROLOGY, code, "Probe test"))));

        assertThat(testsWithCode(code)).isOne();
    }

    @Test
    void systemScopeWritesEveryDepartment() {
        String haemCode = uniqueCode();
        String serologyCode = uniqueCode();

        AccessContextHolder.runInSystemScope(
                "write-test",
                () -> transactions.executeWithoutResult(status -> {
                    tests.saveAndFlush(TestDefinition.qualitative(HAEM_CHEM, haemCode, "Probe test"));
                    tests.saveAndFlush(TestDefinition.qualitative(SEROLOGY, serologyCode, "Probe test"));
                }));

        assertThat(testsWithCode(haemCode)).isOne();
        assertThat(testsWithCode(serologyCode)).isOne();
    }

    @Test
    void updatingAForeignRowIsImpossibleEvenWithTheFilterDisabled() {
        // Filter on: the row cannot even be loaded.
        Boolean loaded = asUser(
                SEROLOGY_ENTRY,
                () -> transactions.execute(
                        status -> tests.findById(haem.testDefinitionId()).isPresent()));
        assertThat(loaded).isFalse();

        // Filter off: loaded, changed, but the flush is refused.
        assertThatThrownBy(() -> asUser(
                        SEROLOGY_ENTRY,
                        () -> transactions.execute(status -> {
                            entityManager.unwrap(Session.class).disableFilter(DepartmentFilter.NAME);
                            TestDefinition foreign =
                                    tests.findById(haem.testDefinitionId()).orElseThrow();
                            foreign.rename("Renamed by another department");
                            return tests.saveAndFlush(foreign);
                        })))
                .satisfies(DepartmentWriteGuardIT::refusedForTheDepartment);
        assertThat(jdbc.sql("SELECT name FROM test_definition WHERE id = :id")
                        .param("id", haem.testDefinitionId())
                        .query(String.class)
                        .single())
                .doesNotContain("Renamed");
    }

    @Test
    void deletingAForeignRowIsImpossibleEvenWithTheFilterDisabled() {
        // Filter on: delete by id finds nothing and deletes nothing.
        asUser(SEROLOGY_ENTRY, () -> {
            transactions.executeWithoutResult(status -> components.deleteById(haem.resultComponentId()));
            return null;
        });
        assertThat(componentExists(haem.resultComponentId())).isTrue();

        // Filter off: loaded, but the delete is refused at flush.
        assertThatThrownBy(() -> asUser(
                        SEROLOGY_ENTRY,
                        () -> transactions.execute(status -> {
                            entityManager.unwrap(Session.class).disableFilter(DepartmentFilter.NAME);
                            ResultComponent foreign = components
                                    .findById(haem.resultComponentId())
                                    .orElseThrow();
                            components.delete(foreign);
                            components.flush();
                            return null;
                        })))
                .satisfies(DepartmentWriteGuardIT::refusedForTheDepartment);
        assertThat(componentExists(haem.resultComponentId())).isTrue();
    }

    @Test
    void bulkDeleteInBatchTouchesOnlyTheScopesDepartment() {
        Boolean[] survivors = asUser(
                SEROLOGY_ENTRY,
                () -> transactions.execute(status -> {
                    components.deleteAllInBatch();
                    Boolean[] seen = {
                        componentExists(haem.resultComponentId()), componentExists(serology.resultComponentId())
                    };
                    status.setRollbackOnly(); // keep the shared fixtures
                    return seen;
                }));

        assertThat(survivors[0])
                .as("Haem/Chem component after a Serology bulk delete")
                .isTrue();
        assertThat(survivors[1])
                .as("Serology component after a Serology bulk delete")
                .isFalse();
        assertThat(componentExists(serology.resultComponentId())).isTrue(); // rolled back
    }

    @Test
    void hqlBulkUpdateAndDeleteTouchOnlyTheScopesDepartment() {
        int[] affected = asUser(
                SEROLOGY_ENTRY,
                () -> transactions.execute(status -> {
                    int updated = entityManager
                            .createQuery("update QcRun r set r.status = :status where r.id in (:ids)")
                            .setParameter("status", QcRunStatus.WARNING)
                            .setParameter("ids", java.util.List.of(haem.qcRunId(), serology.qcRunId()))
                            .executeUpdate();
                    int deleted = entityManager
                            .createQuery("delete from ResultComponent c where c.id in (:ids)")
                            .setParameter(
                                    "ids", java.util.List.of(haem.resultComponentId(), serology.resultComponentId()))
                            .executeUpdate();
                    status.setRollbackOnly();
                    return new int[] {updated, deleted};
                }));

        assertThat(affected).containsExactly(1, 1);
        assertThat(runStatus(haem.qcRunId())).isEqualTo("ACCEPTED");
    }

    @Test
    void bulkDmlWithoutAScopeFailsClosed() {
        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> components.deleteAllInBatch()))
                .rootCause()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fail closed");
        assertThat(componentExists(haem.resultComponentId())).isTrue();
        assertThat(componentExists(serology.resultComponentId())).isTrue();
    }

    @Test
    void ownRowsCanStillBeUpdatedThroughJpa() {
        assertThatCode(() -> asUser(
                        SEROLOGY_HEAD,
                        () -> transactions.execute(status -> {
                            QcRun run = runs.findById(serology.qcRunId()).orElseThrow();
                            run.applyEvaluation(QcRunStatus.REJECTED, true, java.time.Instant.now());
                            return runs.saveAndFlush(run);
                        })))
                .doesNotThrowAnyException();
        assertThat(runStatus(serology.qcRunId())).isEqualTo("REJECTED");
    }

    private <T> T asUser(String username, Supplier<T> work) {
        AccessContext context = accessContextOf(username);
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(context)) {
            return work.get();
        }
    }

    /** The refusal, possibly wrapped by Spring or Hibernate. */
    private static void refusedForTheDepartment(Throwable thrown) {
        assertThat(NestedExceptionUtils.getMostSpecificCause(thrown)).isInstanceOf(AccessDeniedException.class);
    }

    private static String uniqueCode() {
        return "guard" + Long.toString(System.nanoTime(), 36);
    }

    private long testsWithCode(String code) {
        return jdbc.sql("SELECT count(*) FROM test_definition WHERE code = :code")
                .param("code", code)
                .query(Long.class)
                .single();
    }

    private boolean componentExists(UUID id) {
        return jdbc.sql("SELECT count(*) FROM result_component WHERE id = :id")
                        .param("id", id)
                        .query(Long.class)
                        .single()
                == 1;
    }

    private String runStatus(UUID id) {
        return jdbc.sql("SELECT status FROM qc_run WHERE id = :id")
                .param("id", id)
                .query(String.class)
                .single();
    }
}
