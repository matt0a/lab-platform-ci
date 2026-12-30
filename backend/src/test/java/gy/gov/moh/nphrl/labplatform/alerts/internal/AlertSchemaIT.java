package gy.gov.moh.nphrl.labplatform.alerts.internal;

import static gy.gov.moh.nphrl.labplatform.ConstraintAssertions.assertViolates;
import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The alert tables' constraints with direct SQL (plan S3.3, amended for Stage 3b): typed subjects (exactly the matching
 * reference set), composite ownership keys (a subject or alert of another department is refused), one alert per rule
 * and subject, one notification per alert and recipient, and rule codes that cannot hold free text. Rows that are
 * accepted are written in a transaction that is rolled back.
 */
class AlertSchemaIT extends DepartmentIsolationIT {

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void aSubjectOfTheWrongTypeOrWithBothOrNeitherReferenceIsRefused() {
        DepartmentRows haem = departmentRows(HAEM_CHEM);

        assertViolates("alert_event_subject_check", () -> alert(HAEM_CHEM, "QC_RUN", null, haem.resultId(), "1-3s"));
        assertViolates("alert_event_subject_check", () -> alert(HAEM_CHEM, "RESULT", haem.qcRunId(), null, "CRE"));
        assertViolates(
                "alert_event_subject_check", () -> alert(HAEM_CHEM, "QC_RUN", haem.qcRunId(), haem.resultId(), "1-3s"));
        assertViolates(
                "alert_event_subject_check", () -> alert(HAEM_CHEM, "RESULT", haem.qcRunId(), haem.resultId(), "CRE"));
        assertViolates("alert_event_subject_check", () -> alert(HAEM_CHEM, "QC_RUN", null, null, "1-3s"));
        assertViolates("alert_event_subject_check", () -> alert(HAEM_CHEM, "RESULT", null, null, "CRE"));
        // An unknown type breaks both checks; PostgreSQL reports the first by name. The type check is asserted below.
        assertViolates("alert_event_subject_check", () -> alert(HAEM_CHEM, "SAMPLE", haem.qcRunId(), null, "1-3s"));
        assertThat(jdbc.sql("""
                        SELECT pg_get_constraintdef(oid) FROM pg_constraint
                         WHERE conname = 'alert_event_subject_type_check' AND conrelid = 'alert_event'::regclass
                        """).query(String.class).single()).contains("'QC_RUN'::text", "'RESULT'::text");
    }

    @Test
    void aMissingOrForeignDepartmentSubjectIsRefused() {
        DepartmentRows haem = departmentRows(HAEM_CHEM);
        DepartmentRows serology = departmentRows(SEROLOGY);

        assertViolates("alert_event_qc_run_fk", () -> alert(HAEM_CHEM, "QC_RUN", UUID.randomUUID(), null, "1-3s"));
        assertViolates("alert_event_result_fk", () -> alert(HAEM_CHEM, "RESULT", null, UUID.randomUUID(), "CRE"));
        assertViolates("alert_event_qc_run_fk", () -> alert(HAEM_CHEM, "QC_RUN", serology.qcRunId(), null, "1-3s"));
        assertViolates("alert_event_result_fk", () -> alert(HAEM_CHEM, "RESULT", null, serology.resultId(), "CRE"));

        inRolledBackTransaction(() -> {
            alert(HAEM_CHEM, "QC_RUN", haem.qcRunId(), null, "1-3s");
            alert(SEROLOGY, "RESULT", null, serology.resultId(), "CRE");
        });
    }

    /**
     * Plan S3b.11 (acceptance row 13): a Microbiology culture (the real {@code culture} test) is a RESULT subject in
     * Microbiology, and the same result under the Haem/Chem department is refused by the composite key.
     */
    @Test
    void aMicrobiologyCultureIsAResultSubjectOfMicrobiologyOnly() {
        UUID micro = SeededDepartments.MICRO_ID;
        DepartmentRows rows = departmentRows(micro);
        UUID culture = jdbc.sql("SELECT id FROM test_definition WHERE department_id = :micro AND code = 'culture'")
                .param("micro", micro)
                .query(UUID.class)
                .single();
        UUID form = jdbc.sql("SELECT id FROM form_schema WHERE test_definition_id = :test ORDER BY version LIMIT 1")
                .param("test", culture)
                .query(UUID.class)
                .single();
        // The result carries its sample's received_at (result_sample_fk).
        Instant receivedAt = jdbc.sql("SELECT received_at FROM sample WHERE id = :id")
                .param("id", rows.sampleId())
                .query(java.sql.Timestamp.class)
                .single()
                .toInstant();
        UUID result = new SqlFixtures(jdbc)
                .qualitativeResult(
                        micro, rows.sampleId(), culture, form, receivedAt, userId(DepartmentIsolationIT.ADMIN));

        inRolledBackTransaction(() -> alert(micro, "RESULT", null, result, "CRE"));
        assertViolates("alert_event_result_fk", () -> alert(HAEM_CHEM, "RESULT", null, result, "CRE"));
    }

    @Test
    void oneAlertPerRuleAndSubject() {
        DepartmentRows haem = departmentRows(HAEM_CHEM);
        DepartmentRows other = departmentRows(HAEM_CHEM);

        inRolledBackTransaction(() -> {
            alert(HAEM_CHEM, "QC_RUN", haem.qcRunId(), null, "1-3s");
            alert(HAEM_CHEM, "QC_RUN", haem.qcRunId(), null, "R-4s");
            alert(HAEM_CHEM, "QC_RUN", other.qcRunId(), null, "1-3s");
            assertViolates(
                    "alert_event_rule_qc_run_key", () -> alert(HAEM_CHEM, "QC_RUN", haem.qcRunId(), null, "1-3s"));
        });
        inRolledBackTransaction(() -> {
            alert(HAEM_CHEM, "RESULT", null, haem.resultId(), "CRE");
            assertViolates(
                    "alert_event_rule_result_key", () -> alert(HAEM_CHEM, "RESULT", null, haem.resultId(), "CRE"));
        });
    }

    @Test
    void ruleCodesCannotHoldFreeText() {
        DepartmentRows haem = departmentRows(HAEM_CHEM);

        for (String text : new String[] {"P-7F3K9Q seen", "", "a rule with spaces", "x".repeat(33)}) {
            assertViolates("alert_event_rule_code_check", () -> alert(HAEM_CHEM, "QC_RUN", haem.qcRunId(), null, text));
        }
    }

    @Test
    void aNotificationBelongsToItsAlertsDepartmentAndIsUniquePerRecipient() {
        DepartmentRows haem = departmentRows(HAEM_CHEM);
        UUID head = userId(HAEM_CHEM_HEAD);

        inRolledBackTransaction(() -> {
            UUID alert = alert(HAEM_CHEM, "QC_RUN", haem.qcRunId(), null, "1-3s");
            notification(alert, head, HAEM_CHEM);
            notification(alert, userId(DIRECTOR), HAEM_CHEM);
            assertViolates("notification_alert_recipient_key", () -> notification(alert, head, HAEM_CHEM));
        });
        inRolledBackTransaction(() -> {
            UUID alert = alert(HAEM_CHEM, "QC_RUN", haem.qcRunId(), null, "1-3s");
            assertViolates("notification_alert_event_fk", () -> notification(alert, head, SEROLOGY));
        });
        assertViolates("notification_alert_event_fk", () -> notification(UUID.randomUUID(), head, HAEM_CHEM));
        inRolledBackTransaction(() -> {
            UUID alert = alert(HAEM_CHEM, "QC_RUN", haem.qcRunId(), null, "1-3s");
            assertViolates("notification_recipient_fk", () -> notification(alert, UUID.randomUUID(), HAEM_CHEM));
        });
    }

    @Test
    void qcRunHasTheDepartmentKeyTheAlertsReferTo() {
        assertThat(jdbc.sql("""
                        SELECT pg_get_constraintdef(oid) FROM pg_constraint
                         WHERE conname = 'qc_run_id_department_key' AND conrelid = 'qc_run'::regclass
                        """).query(String.class).single()).isEqualTo("UNIQUE (id, department_id)");
    }

    // ---- helpers ----

    private UUID alert(UUID department, String type, UUID run, UUID result, String rule) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO alert_event (id, department_id, subject_type, qc_run_id, result_id, rule_code,
                                                 raised_at)
                        VALUES (:id, :department, :type, :run, :result, :rule, now())
                        """)
                .param("id", id)
                .param("department", department)
                .param("type", type)
                .param("run", run, java.sql.Types.OTHER)
                .param("result", result, java.sql.Types.OTHER)
                .param("rule", rule)
                .update();
        return id;
    }

    private void notification(UUID alert, UUID recipient, UUID department) {
        jdbc.sql("""
                        INSERT INTO notification (id, alert_event_id, recipient_user_id, department_id, created_at)
                        VALUES (:id, :alert, :recipient, :department, now())
                        """)
                .param("id", UUID.randomUUID())
                .param("alert", alert)
                .param("recipient", recipient)
                .param("department", department)
                .update();
    }

    /** Runs {@code work} in one transaction and rolls it back; a refused statement inside is the last one. */
    private void inRolledBackTransaction(Runnable work) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            status.setRollbackOnly();
            work.run();
        });
    }
}
