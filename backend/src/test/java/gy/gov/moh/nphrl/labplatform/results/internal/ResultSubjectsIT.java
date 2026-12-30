package gy.gov.moh.nphrl.labplatform.results.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.results.ResultSubjects;
import gy.gov.moh.nphrl.labplatform.results.ResultSubjects.ResultSubject;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.hibernate.Session;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link ResultSubjects} isolation (plan S3b.11, acceptance row 22), with results of two departments written by plain
 * SQL: a department task of Haem/Chem asked for a Haem/Chem and a Microbiology result gets only its own; a user who can
 * see Microbiology without {@code RESULT_READ} there gets nothing for a Microbiology result; with the department filter
 * switched off, the permission check still leaves a foreign result out.
 */
class ResultSubjectsIT extends SamplesAndResultsApiSupport {

    private static final UUID MICRO = SeededDepartments.MICRO_ID;

    @Autowired
    private ResultSubjects subjects;

    @Autowired
    private ResultRepository results;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void aHaemChemTaskGetsOnlyTheHaemChemResultOfAMixedRequest() {
        DepartmentRows haem = departmentRows(HAEM_CHEM);
        DepartmentRows micro = departmentRows(MICRO);

        Map<UUID, ResultSubject> found = AccessContextHolder.callInDepartmentTask(
                HAEM_CHEM,
                "result-subjects-test",
                Set.of(Permission.RESULT_READ),
                () -> inTransaction(() -> subjects.describe(List.of(haem.resultId(), micro.resultId()))));

        assertThat(found).containsOnlyKeys(haem.resultId());
        ResultSubject subject = found.get(haem.resultId());
        assertThat(subject.departmentId()).isEqualTo(HAEM_CHEM);
        assertThat(subject.testDefinitionId()).isEqualTo(haem.testDefinitionId());
        assertThat(subject.enteredAt()).isNotNull();

        Map<UUID, ResultSubject> own = AccessContextHolder.callInDepartmentTask(
                MICRO,
                "result-subjects-test",
                Set.of(Permission.RESULT_READ),
                () -> inTransaction(() -> subjects.describe(List.of(haem.resultId(), micro.resultId()))));
        assertThat(own).containsOnlyKeys(micro.resultId());
    }

    @Test
    void aUserWhoSeesMicrobiologyWithoutResultReadGetsNothingForItsResult() {
        DepartmentRows micro = departmentRows(MICRO);
        String qcReader = testUser("micro.qc", Map.of(MICRO, List.of(QC_READER_ROLE)));
        try {
            assertThat(accessContextOf(qcReader).canSeeDepartment(MICRO))
                    .as("the department is visible, so only the permission check decides")
                    .isTrue();

            Map<UUID, ResultSubject> found = asUser(qcReader, () -> subjects.describe(List.of(micro.resultId())));

            assertThat(found).isEmpty();
            assertThat(asUser("micro.head", () -> subjects.describe(List.of(micro.resultId()))))
                    .as("the Microbiology head, with RESULT_READ, gets it")
                    .containsOnlyKeys(micro.resultId());
        } finally {
            jdbc.sql("UPDATE app_user SET enabled = false WHERE username = :username")
                    .param("username", qcReader)
                    .update();
        }
    }

    @Test
    void withTheFilterDisabledThePermissionCheckStillLeavesAForeignResultOut() {
        DepartmentRows micro = departmentRows(MICRO);

        Object[] seen = AccessContextHolder.callInDepartmentTask(
                HAEM_CHEM,
                "result-subjects-test",
                Set.of(Permission.RESULT_READ),
                () -> inTransaction(() -> {
                    entityManager.unwrap(Session.class).disableFilter(DepartmentFilter.NAME);
                    return new Object[] {
                        results.findById(micro.resultId()).isPresent(), subjects.describe(List.of(micro.resultId()))
                    };
                }));

        assertThat(seen[0]).as("the filter really was off").isEqualTo(true);
        assertThat((Map<?, ?>) seen[1]).isEmpty();
    }

    private <T> T inTransaction(Supplier<T> work) {
        return new TransactionTemplate(transactionManager).execute(status -> work.get());
    }

    private <T> T asUser(String username, Supplier<T> work) {
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(username))) {
            return inTransaction(work);
        }
    }
}
