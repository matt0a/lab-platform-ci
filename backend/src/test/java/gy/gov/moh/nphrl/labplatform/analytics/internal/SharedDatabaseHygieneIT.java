package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The helpers that keep the database shared by every {@link MetricsApiSupport} class clean (S3.6 polish, review of the
 * S3.7 early case): {@link #runThenCleanUp} removes a test's rows in one transaction and reports the first failure, and
 * {@link SharedReferenceRows} fails a class that changes a reference row it found. The changes below are made inside a
 * transaction that is rolled back, so this class leaves the shared database as it found it.
 */
class SharedDatabaseHygieneIT extends MetricsApiSupport {

    private static final UUID MICRO = SeededDepartments.MICRO_ID;

    @Autowired
    private PlatformTransactionManager transactionManager;

    // ---- the reference-row guard ----

    @Test
    void theGuardPassesWhenNothingChangedAndWhenAFixtureOnlyAddsItsOwnRows() {
        SharedReferenceRows.Snapshot before = SharedReferenceRows.take(jdbc);

        SharedReferenceRows.assertUnchanged(
                "SharedDatabaseHygieneIT", before, SharedReferenceRows.fingerprints(jdbc, before));
        Map<String, String> afterAdditions = afterRolledBack(before, () -> {
            SqlFixtures fixtures = new SqlFixtures(jdbc);
            UUID test = fixtures.numericTest(SeededDepartments.HAEM_CHEM_ID, "guard" + System.nanoTime(), "mmol/L");
            fixtures.formSchema(SeededDepartments.HAEM_CHEM_ID, test, 1);
            fixtures.formSchema(SeededDepartments.HAEM_CHEM_ID, test, 2);
            jdbc.sql("""
                            INSERT INTO facility (id, code, name, region, active)
                            VALUES (:id, 'GUARDTEST', 'Guard fixture facility (test only)', 4, true)
                            """).param("id", UUID.randomUUID()).update();
        });

        SharedReferenceRows.assertUnchanged("SharedDatabaseHygieneIT", before, afterAdditions);
    }

    @Test
    void aLaterFormVersionOfAnExistingTestFailsTheClassNamingItAndTheTableOnly() {
        SharedReferenceRows.Snapshot before = SharedReferenceRows.take(jdbc);
        UUID culture = testId(MICRO, "culture");

        Map<String, String> after = afterRolledBack(
                before, () -> new SqlFixtures(jdbc).formSchema(MICRO, culture, newestVersion(culture) + 1));

        assertGuardFails(before, after, "form_schema", culture.toString());
    }

    @Test
    void aFacilityLeftInactiveFailsTheClass() {
        SharedReferenceRows.Snapshot before = SharedReferenceRows.take(jdbc);

        Map<String, String> after = afterRolledBack(
                before,
                () -> jdbc.sql("UPDATE facility SET active = false WHERE code = 'GPH'")
                        .update());

        assertGuardFails(before, after, "facility", "GPH");
    }

    @Test
    void anEditedTestOrAnEditedAntibioticOrARemovedDepartmentFailsTheClass() {
        SharedReferenceRows.Snapshot before = SharedReferenceRows.take(jdbc);
        UUID glucose = testId(SeededDepartments.HAEM_CHEM_ID, "glucose");

        assertGuardFails(
                before,
                afterRolledBack(
                        before,
                        () -> jdbc.sql("UPDATE test_definition SET current_form_schema_id = NULL WHERE id = :id")
                                .param("id", glucose)
                                .update()),
                "test_definition",
                glucose.toString());
        String antibiotic =
                jdbc.sql("SELECT min(code) FROM antibiotic").query(String.class).single();
        assertGuardFails(
                before,
                afterRolledBack(
                        before,
                        () -> jdbc.sql("UPDATE antibiotic SET active = NOT active WHERE code = :code")
                                .param("code", antibiotic)
                                .update()),
                "antibiotic",
                antibiotic);
        // A department that existed before the class and is gone after it (a spare one: the seeded ones have rows).
        afterRolledBack(before, () -> {
            UUID spare = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO department (id, code, name, sensitivity, restricted, sealed, identified_view)
                            VALUES (:id, 'guard-spare', 'Guard fixture department (test only)', 'STANDARD', false,
                                    false, false)
                            """).param("id", spare).update();
            SharedReferenceRows.Snapshot withSpare = SharedReferenceRows.take(jdbc);
            jdbc.sql("DELETE FROM department WHERE id = :id").param("id", spare).update();
            assertGuardFails(withSpare, SharedReferenceRows.fingerprints(jdbc, withSpare), "department", "guard-spare");
        });
    }

    /** The guard fails, its message names the class and the table and holds none of {@code rowContents}. */
    private static void assertGuardFails(
            SharedReferenceRows.Snapshot before, Map<String, String> after, String table, String rowContents) {
        Throwable failure =
                catchThrowable(() -> SharedReferenceRows.assertUnchanged("SharedDatabaseHygieneIT", before, after));
        assertThat(failure)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("SharedDatabaseHygieneIT")
                .hasMessageContaining("shared table " + table + " ")
                .hasMessageNotContaining(rowContents);
    }

    /** The fingerprints of {@code before}'s rows after {@code change}, taken inside a transaction rolled back after. */
    private Map<String, String> afterRolledBack(SharedReferenceRows.Snapshot before, Runnable change) {
        AtomicReference<Map<String, String>> after = new AtomicReference<>();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            status.setRollbackOnly();
            change.run();
            after.set(SharedReferenceRows.fingerprints(jdbc, before));
        });
        return after.get();
    }

    private int newestVersion(UUID test) {
        return jdbc.sql("SELECT max(version) FROM form_schema WHERE test_definition_id = :test")
                .param("test", test)
                .query(Integer.class)
                .single();
    }

    // ---- the clean-up helper ----

    @Test
    void aFailingCleanUpIsAttachedToTheBodysFailureAndNeverReplacesIt() {
        AssertionError body = new AssertionError("the body's own failure");
        IllegalStateException cleanUp = new IllegalStateException("the clean-up failed too");

        Throwable thrown = catchThrowable(() -> runThenCleanUp(
                () -> {
                    throw body;
                },
                () -> {
                    throw cleanUp;
                }));

        assertThat(thrown).isSameAs(body);
        assertThat(thrown.getSuppressed()).containsExactly(cleanUp);
    }

    @Test
    void aFailingCleanUpAfterAPassingBodyIsReported() {
        IllegalStateException cleanUp = new IllegalStateException("the clean-up failed");

        Throwable thrown = catchThrowable(() -> runThenCleanUp(() -> {}, () -> {
            throw cleanUp;
        }));

        assertThat(thrown).isSameAs(cleanUp);
    }

    @Test
    void aCheckedFailureOfTheBodyIsReportedAsItIs() {
        Exception body = new Exception("checked");

        Throwable thrown = catchThrowable(() -> runThenCleanUp(
                () -> {
                    throw body;
                },
                () -> {}));

        assertThat(thrown).isSameAs(body);
        assertThat(thrown.getSuppressed()).isEmpty();
    }

    @Test
    void theCleanUpIsOneTransactionSoAFailurePartWayDeletesNothing() throws Exception {
        UUID first = new SqlFixtures(jdbc).patient(patientCode());
        UUID second = new SqlFixtures(jdbc).patient(patientCode());
        RuntimeException partWay = new IllegalStateException("injected after the first delete");

        Throwable thrown = catchThrowable(() -> runThenCleanUp(() -> {}, () -> {
            deletePatient(first);
            throw partWay;
        }));

        assertThat(thrown).isSameAs(partWay);
        assertThat(patients(first, second))
                .as("the first delete was rolled back with the failed clean-up")
                .isEqualTo(2);

        runThenCleanUp(() -> {}, () -> {
            deletePatient(first);
            deletePatient(second);
        });
        assertThat(patients(first, second))
                .as("a clean-up that succeeds commits")
                .isZero();
    }

    private void deletePatient(UUID id) {
        jdbc.sql("DELETE FROM patient WHERE id = :id").param("id", id).update();
    }

    private long patients(UUID... ids) {
        return jdbc.sql("SELECT count(*) FROM patient WHERE id = ANY(:ids)")
                .param("ids", ids)
                .query(Long.class)
                .single();
    }
}
