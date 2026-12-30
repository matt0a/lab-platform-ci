package gy.gov.moh.nphrl.labplatform.alerts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * An alert carries its subject's synthetic flag and a notification its alert's (main-application plan, section 5d, step
 * M4.33c). Each subject is written by plain SQL with the flag false, the opposite of this shared installation's and of
 * the columns' default, so an insert that decided the flag itself, or left it out, is seen. Everything runs in a
 * transaction that is rolled back, so no such row stays in the shared database.
 */
class AlertProvenanceIT extends AlertsSupport {

    @Autowired
    private AlertJdbc alerts;

    @Test
    void aQcRunsAlertTakesTheRunsFlag() {
        inTask(() -> {
            UUID run = realRun();

            UUID alert = alerts.qcRunAlert(HAEM_CHEM, run, "1-3s", T).id();

            assertThat(synthetic("alert_event", alert)).isFalse();
            return null;
        });
    }

    @Test
    void aResultsAlertTakesTheResultsFlag() {
        inTask(() -> {
            UUID result = realResult();

            UUID alert =
                    alerts.resultAlert(HAEM_CHEM, result, AlertMessages.CRE, T).id();

            assertThat(synthetic("alert_event", alert)).isFalse();
            return null;
        });
    }

    @Test
    void aNotificationTakesItsAlertsFlag() {
        inTask(() -> {
            UUID alert = realAlert();

            UUID notification = alerts.notification(HAEM_CHEM, alert, userId(HAEM_CHEM_HEAD), T);

            assertThat(synthetic("notification", notification)).isFalse();
            assertThat(alerts.notification(HAEM_CHEM, alert, userId(HAEM_CHEM_HEAD), T))
                    .as("the recipient has it already")
                    .isNull();
            return null;
        });
    }

    /** What the foreign key refused before the inserts selected their subject: the delivery still fails. */
    @Test
    void aSubjectThatDoesNotExistFailsAndWritesNothing() {
        UUID unknown = UUID.randomUUID();
        inTask(() -> {
            assertThatThrownBy(() -> alerts.qcRunAlert(HAEM_CHEM, unknown, "1-3s", T))
                    .isInstanceOf(EmptyResultDataAccessException.class);
            assertThatThrownBy(() -> alerts.resultAlert(HAEM_CHEM, unknown, AlertMessages.CRE, T))
                    .isInstanceOf(EmptyResultDataAccessException.class);
            assertThat(jdbc.sql("SELECT count(*) FROM alert_event WHERE qc_run_id = :id OR result_id = :id")
                            .param("id", unknown)
                            .query(Long.class)
                            .single())
                    .isZero();
            return null;
        });
    }

    /** An alert that has gone is not a recipient who has it already: the delivery fails, and is not silently dropped. */
    @Test
    void aNotificationOfAnAlertThatHasGoneFailsAndWritesNothing() {
        UUID gone = UUID.randomUUID();
        inTask(() -> {
            assertThatThrownBy(() -> alerts.notification(HAEM_CHEM, gone, userId(HAEM_CHEM_HEAD), T))
                    .isInstanceOf(EmptyResultDataAccessException.class);
            assertThat(jdbc.sql("SELECT count(*) FROM notification WHERE alert_event_id = :id")
                            .param("id", gone)
                            .query(Long.class)
                            .single())
                    .isZero();
            return null;
        });
    }

    // ---- subjects written by plain SQL, flagged real ----

    private UUID realRun() {
        UUID run = sqlRun(numericTest(HAEM_CHEM), T);
        markReal("qc_run", run);
        return run;
    }

    private UUID realResult() {
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        Instant received = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        String code = "alertres" + Long.toString(System.nanoTime(), 36);
        UUID test = fixtures.qualitativeTest(HAEM_CHEM, code);
        UUID form = fixtures.formSchema(HAEM_CHEM, test, 1);
        UUID sample = fixtures.sample(HAEM_CHEM, fixtures.patient(randomPatientCode()), randomAccession(), received);
        UUID result = fixtures.qualitativeResult(HAEM_CHEM, sample, test, form, received, userId(HAEM_CHEM_ENTRY));
        markReal("result", result);
        return result;
    }

    private UUID realAlert() {
        UUID alert = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO alert_event (id, department_id, subject_type, qc_run_id, rule_code, raised_at,
                                                 is_synthetic)
                        VALUES (:id, :department, 'QC_RUN', :run, '1-3s', now(), false)
                        """)
                .param("id", alert)
                .param("department", HAEM_CHEM)
                .param("run", realRun())
                .update();
        return alert;
    }

    private void markReal(String table, UUID id) {
        assertThat(jdbc.sql("UPDATE " + table + " SET is_synthetic = false WHERE id = :id")
                        .param("id", id)
                        .update())
                .isEqualTo(1);
    }

    private boolean synthetic(String table, UUID id) {
        return jdbc.sql("SELECT is_synthetic FROM " + table + " WHERE id = :id")
                .param("id", id)
                .query(Boolean.class)
                .single();
    }

    /** As an alerts listener's task: the department's scope with {@code ALERT_READ}, one transaction, rolled back. */
    private void inTask(Supplier<Void> work) {
        AccessContextHolder.callInDepartmentTask(
                HAEM_CHEM,
                "alert-provenance-test",
                Set.of(Permission.ALERT_READ),
                () -> new TransactionTemplate(transactionManager).execute(status -> {
                    status.setRollbackOnly();
                    return work.get();
                }));
    }
}
