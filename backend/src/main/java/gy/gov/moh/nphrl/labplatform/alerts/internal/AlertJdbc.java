package gy.gov.moh.nphrl.labplatform.alerts.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The alerts module's only SQL (plan S3.3, S3b.11): idempotent inserts of {@code alert_event} rows (QC run subjects,
 * and from S3b.11 result subjects for {@code CRE}) and {@code notification} rows with {@code ON CONFLICT DO NOTHING} on
 * their unique keys, so a replayed, retried or concurrently delivered event adds no duplicate. Allow-listed for native SQL in {@code DataAccessArchitectureTest}. Reads go through the JPA entities
 * (department filter); updates (acknowledgement) too (write guard).
 *
 * <p><b>Scoping.</b> Native SQL bypasses the department filter and the write guard, so every method first requires,
 * in this order: a transaction, a {@code DepartmentTaskScope} of exactly the row's department (only the alerts
 * listener's task writes alerts), and {@code ALERT_READ} there. Every statement also carries
 * {@code department_id = ANY(:allowed)} with the scope's single department. The composite foreign keys tie the alert to
 * a run or result of its own department and each notification to its alert's department.
 *
 * <p><b>The synthetic flag is copied, never decided here</b> (section 5d, step M4.33c): each insert selects the row it is
 * about (the run, the result, the alert) by id and department and takes its {@code is_synthetic}, so an alert always
 * matches its subject, a loaded result's included. A subject that does not exist inserts nothing, and the read that
 * follows finds no row and throws, so the listener's transaction fails, as it did when the foreign key refused it.
 */
@Component
class AlertJdbc {

    private static final String INSERT_QC_RUN_ALERT = """
            INSERT INTO alert_event (id, department_id, subject_type, qc_run_id, rule_code, raised_at, is_synthetic)
            SELECT :id, r.department_id, 'QC_RUN', r.id, :rule, :raisedAt, r.is_synthetic
              FROM qc_run r
             WHERE r.id = :run AND r.department_id = :department AND r.department_id = ANY(:allowed)
            ON CONFLICT (rule_code, qc_run_id) WHERE qc_run_id IS NOT NULL DO NOTHING
            """;

    private static final String QC_RUN_ALERT_ID = """
            SELECT id FROM alert_event
             WHERE rule_code = :rule AND qc_run_id = :run
               AND department_id = :department AND department_id = ANY(:allowed)
            """;

    private static final String INSERT_RESULT_ALERT = """
            INSERT INTO alert_event (id, department_id, subject_type, result_id, rule_code, raised_at, is_synthetic)
            SELECT :id, r.department_id, 'RESULT', r.id, :rule, :raisedAt, r.is_synthetic
              FROM result r
             WHERE r.id = :result AND r.department_id = :department AND r.department_id = ANY(:allowed)
            ON CONFLICT (rule_code, result_id) WHERE result_id IS NOT NULL DO NOTHING
            """;

    private static final String RESULT_ALERT_ID = """
            SELECT id FROM alert_event
             WHERE rule_code = :rule AND result_id = :result
               AND department_id = :department AND department_id = ANY(:allowed)
            """;

    private static final String INSERT_NOTIFICATION = """
            INSERT INTO notification (id, alert_event_id, recipient_user_id, department_id, created_at, is_synthetic)
            SELECT :id, a.id, :recipient, a.department_id, :createdAt, a.is_synthetic
              FROM alert_event a
             WHERE a.id = :alert AND a.department_id = :department AND a.department_id = ANY(:allowed)
            ON CONFLICT (alert_event_id, recipient_user_id) DO NOTHING
            """;

    private static final String NOTIFICATION_ID = """
            SELECT id FROM notification
             WHERE alert_event_id = :alert AND recipient_user_id = :recipient
               AND department_id = :department AND department_id = ANY(:allowed)
            """;

    private final JdbcClient jdbc;

    AlertJdbc(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The alert for {@code rule} on the QC run: inserted now, or the one that already exists.
     *
     * @return the alert's id and whether this call inserted it
     */
    StoredAlert qcRunAlert(UUID departmentId, UUID runId, String rule, Instant raisedAt) {
        UUID[] allowed = requireTask(departmentId);
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(rule, "rule");
        UUID id = UuidV7.next();
        int inserted = jdbc.sql(INSERT_QC_RUN_ALERT)
                .param("id", id)
                .param("department", departmentId)
                .param("run", runId)
                .param("rule", rule)
                .param("raisedAt", utc(raisedAt))
                .param("allowed", allowed)
                .update();
        if (inserted == 1) {
            return new StoredAlert(id, true);
        }
        // Inserted by an earlier or concurrent delivery; READ COMMITTED: this statement sees it once it committed.
        UUID existing = jdbc.sql(QC_RUN_ALERT_ID)
                .param("rule", rule)
                .param("run", runId)
                .param("department", departmentId)
                .param("allowed", allowed)
                .query(UUID.class)
                .single();
        return new StoredAlert(existing, false);
    }

    /**
     * The alert for {@code rule} on the result (S3b.11, {@code CRE}): inserted now, or the one that already exists.
     *
     * @return the alert's id and whether this call inserted it
     */
    StoredAlert resultAlert(UUID departmentId, UUID resultId, String rule, Instant raisedAt) {
        UUID[] allowed = requireTask(departmentId);
        Objects.requireNonNull(resultId, "resultId");
        Objects.requireNonNull(rule, "rule");
        UUID id = UuidV7.next();
        int inserted = jdbc.sql(INSERT_RESULT_ALERT)
                .param("id", id)
                .param("department", departmentId)
                .param("result", resultId)
                .param("rule", rule)
                .param("raisedAt", utc(raisedAt))
                .param("allowed", allowed)
                .update();
        if (inserted == 1) {
            return new StoredAlert(id, true);
        }
        // Inserted by an earlier or concurrent delivery; READ COMMITTED: this statement sees it once it committed.
        UUID existing = jdbc.sql(RESULT_ALERT_ID)
                .param("rule", rule)
                .param("result", resultId)
                .param("department", departmentId)
                .param("allowed", allowed)
                .query(UUID.class)
                .single();
        return new StoredAlert(existing, false);
    }

    /**
     * Delivers the alert to one recipient.
     *
     * @return the new notification's id, or null if the recipient already had it
     * @throws org.springframework.dao.EmptyResultDataAccessException if the department has no such alert
     */
    UUID notification(UUID departmentId, UUID alertId, UUID recipientUserId, Instant createdAt) {
        UUID[] allowed = requireTask(departmentId);
        UUID id = UuidV7.next();
        int inserted = jdbc.sql(INSERT_NOTIFICATION)
                .param("id", id)
                .param("alert", Objects.requireNonNull(alertId, "alertId"))
                .param("recipient", Objects.requireNonNull(recipientUserId, "recipientUserId"))
                .param("department", departmentId)
                .param("createdAt", utc(createdAt))
                .param("allowed", allowed)
                .update();
        if (inserted == 1) {
            return id;
        }
        // The recipient has it already, or the alert is gone: then this read finds nothing and the delivery fails.
        jdbc.sql(NOTIFICATION_ID)
                .param("alert", alertId)
                .param("recipient", recipientUserId)
                .param("department", departmentId)
                .param("allowed", allowed)
                .query(UUID.class)
                .single();
        return null;
    }

    /** The scope's one department, after the checks of the class comment. */
    private static UUID[] requireTask(UUID departmentId) {
        Objects.requireNonNull(departmentId, "departmentId");
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Alert SQL runs only inside a transaction.");
        }
        AccessContext access = AccessContextHolder.require();
        if (!(access.scope() instanceof ExecutionScope.DepartmentTaskScope task)
                || !task.departmentId().equals(departmentId)
                || !access.hasPermission(departmentId, Permission.ALERT_READ)) {
            throw new AccessDeniedException("Not permitted in this department.");
        }
        return new UUID[] {departmentId};
    }

    private static OffsetDateTime utc(Instant instant) {
        return Objects.requireNonNull(instant, "instant").atOffset(ZoneOffset.UTC);
    }

    /** An alert row and whether this call created it. */
    record StoredAlert(UUID id, boolean created) {}
}
