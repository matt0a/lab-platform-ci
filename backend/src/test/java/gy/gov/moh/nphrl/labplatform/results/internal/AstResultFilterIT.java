package gy.gov.moh.nphrl.labplatform.results.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.shared.Provenances;
import gy.gov.moh.nphrl.labplatform.testsupport.LetterRows;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.hibernate.Session;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The department filter and the write guard on {@link AstResult} (main-application plan, stage 7, step M7.7c, Erratum 1
 * to section 5f, Y20 and Y21): the case that stood on the old letters entity. Another department never loads or writes a
 * Microbiology result, not even with the filter disabled; the department's own staff and the Director do. Every read and
 * write goes through the {@link EntityManager}, in a transaction opened in the user's access scope, so the filter is
 * bound at the transaction's start as it is for a request; no repository has a read method for it. All data is synthetic.
 */
class AstResultFilterIT extends SamplesAndResultsApiSupport {

    private static final UUID MICRO = SeededDepartments.MICRO_ID;

    private static final String MICRO_ENTRY = "micro.entry";

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private TransactionTemplate transactions;

    @Test
    void aForeignResultIsNotLoadedAndCannotBeWrittenEvenWithTheFilterDisabled() {
        UUID isolate = departmentRows(MICRO).resultIsolateId();
        UUID microLetter = LetterRows.insert(jdbc, isolate, MICRO, "CIP", "S", true);
        UUID serologyLetter =
                LetterRows.insert(jdbc, departmentRows(SEROLOGY).resultIsolateId(), SEROLOGY, "CIP", "S", true);
        UUID microTest = jdbc.sql("SELECT ast_test_id FROM ast_result WHERE id = :id")
                .param("id", microLetter)
                .query(UUID.class)
                .single();

        for (String user : List.of(SEROLOGY_ENTRY, ADMIN)) {
            assertThat(inTransactionAs(user, () -> entityManager.find(AstResult.class, microLetter) != null))
                    .as("%s loads a Microbiology result by id", user)
                    .isFalse();
            assertThatThrownBy(() -> inTransactionAs(user, () -> {
                        disableFilter();
                        AstResult foreign = entityManager.find(AstResult.class, microLetter);
                        assertThat(foreign)
                                .as("with the filter disabled the row is found")
                                .isNotNull();
                        entityManager.remove(foreign);
                        entityManager.flush();
                        return null;
                    }))
                    .as("%s deletes a Microbiology result", user)
                    .satisfies(AstResultFilterIT::refusedForTheDepartment);
            assertThatThrownBy(() -> inTransactionAs(user, () -> {
                        disableFilter();
                        addResult(microTest, "IPM", "R");
                        return null;
                    }))
                    .as("%s adds a result to a Microbiology test", user)
                    .satisfies(AstResultFilterIT::refusedForTheDepartment);
        }
        assertThat(letters(microTest)).containsExactly("CIP|S");
        assertThat(inTransactionAs(MICRO_ENTRY, () -> entityManager.find(AstResult.class, serologyLetter) != null))
                .as("Microbiology does not load another department's result either")
                .isFalse();

        inTransactionAs(MICRO_ENTRY, () -> {
            addResult(microTest, "IPM", "R");
            return null;
        });
        assertThat(letters(microTest))
                .as("the department's own staff may write it")
                .containsExactly("CIP|S", "IPM|R");
        List<String> seenByTheDirector = inTransactionAs(
                DIRECTOR,
                () -> entityManager
                        .createQuery("SELECT r FROM AstResult r WHERE r.astTestId = :test", AstResult.class)
                        .setParameter("test", microTest)
                        .getResultList()
                        .stream()
                        .map(AstResult::getAntibioticCode)
                        .sorted()
                        .toList());
        assertThat(seenByTheDirector).containsExactly("CIP", "IPM");
    }

    // ---- helpers ----

    /** Writes one letter under the test {@code testId}, loaded in the current transaction, and flushes. */
    private void addResult(UUID testId, String antibiotic, String letter) {
        AstTest test = entityManager.find(AstTest.class, testId);
        assertThat(test).as("the letters test to write under").isNotNull();
        entityManager.persist(AstResult.letter(UUID.randomUUID(), antibiotic, letter, Provenances.SYNTHETIC, test));
        entityManager.flush();
    }

    /** {@code code|letter} of a test's results, by code, read past every scope. */
    private List<String> letters(UUID testId) {
        return jdbc.sql("""
                        SELECT antibiotic_code || '|' || category FROM ast_result
                         WHERE ast_test_id = :test ORDER BY antibiotic_code
                        """).param("test", testId).query(String.class).list();
    }

    private void disableFilter() {
        entityManager.unwrap(Session.class).disableFilter(DepartmentFilter.NAME);
    }

    private <T> T inTransactionAs(String username, Supplier<T> work) {
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(accessContextOf(username))) {
            return transactions.execute(status -> work.get());
        }
    }

    private static void refusedForTheDepartment(Throwable thrown) {
        assertThat(NestedExceptionUtils.getMostSpecificCause(thrown)).isInstanceOf(AccessDeniedException.class);
    }
}
