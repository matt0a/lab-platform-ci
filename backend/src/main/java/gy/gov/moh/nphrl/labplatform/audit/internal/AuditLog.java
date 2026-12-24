package gy.gov.moh.nphrl.labplatform.audit.internal;

import gy.gov.moh.nphrl.labplatform.accessioning.SampleRegistered;
import gy.gov.moh.nphrl.labplatform.alerts.NotificationAcknowledged;
import gy.gov.moh.nphrl.labplatform.exports.ExportGenerated;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.qc.QcCorrectiveActionRecorded;
import gy.gov.moh.nphrl.labplatform.qc.QcMeasurementRecorded;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectRulesAdded;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectionCleared;
import gy.gov.moh.nphrl.labplatform.qc.QcRunReopened;
import gy.gov.moh.nphrl.labplatform.results.ResultRecorded;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.sql.Types;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Writes the audit log for domain events (plan §2.2): <b>synchronously, in the publishing transaction</b>
 * ({@code @EventListener}, not async), so an audited change and its audit row commit or roll back together.
 *
 * <p>Insert-only native SQL (allow-listed in {@code DataAccessArchitectureTest}): {@code ON CONFLICT (event_id) DO
 * NOTHING}, so a redelivered event adds no second row. It never reads the log. The {@code diff} holds ids, codes
 * and times only: never a patient code, an accession number or a result value.
 *
 * <p>QC events (plan S2.3b) carry ids, rule codes and their origin only, so the actor and time come from the publishing
 * thread, which must have an access scope (fail closed): the signed-in user, or for a system or department task (the
 * backfill) no actor and the scope's reason as {@code source}.
 */
@Component
class AuditLog {

    /** Runs before any other synchronous listener, so later listeners see the audit row in the transaction. */
    static final int ORDER = 0;

    private final JdbcClient jdbc;
    private final JsonMapper json;

    AuditLog(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @EventListener
    @Order(ORDER)
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(SampleRegistered event) {
        ObjectNode diff = json.createObjectNode();
        diff.put("sampleId", event.sampleId().toString());
        diff.put("patientId", event.patientId().toString());
        diff.put("patientCreated", event.patientCreated());
        diff.put("priority", event.priority());
        diff.put("receivedAt", event.receivedAt().toString());
        insert(
                event.eventId(),
                event.occurredAt(),
                event.actorId(),
                AuditAction.SAMPLE_REGISTERED,
                "SAMPLE",
                event.sampleId(),
                event.departmentId(),
                diff);
    }

    @EventListener
    @Order(ORDER)
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(ResultRecorded event) {
        ObjectNode diff = json.createObjectNode();
        diff.put("sampleId", event.sampleId().toString());
        diff.put("testDefinitionId", event.testDefinitionId().toString());
        diff.put("formSchemaVersion", event.formSchemaVersion());
        diff.put("status", "ENTERED");
        diff.put("released", true);
        ArrayNode flags = diff.putArray("flags");
        event.flags().forEach(flags::add);
        insert(
                event.eventId(),
                event.occurredAt(),
                event.actorId(),
                AuditAction.RESULT_RECORDED,
                "RESULT",
                event.resultId(),
                event.departmentId(),
                diff);
    }

    @EventListener
    @Order(ORDER)
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(QcMeasurementRecorded event) {
        ObjectNode diff = json.createObjectNode();
        diff.put("testDefinitionId", event.testId().toString());
        diff.put("runId", event.runId().toString());
        insertQc(
                event.eventId(),
                AuditAction.QC_MEASUREMENT_RECORDED,
                "QC_MEASUREMENT",
                event.measurementId(),
                event.departmentId(),
                diff);
    }

    @EventListener
    @Order(ORDER)
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(QcRunRejectRulesAdded event) {
        ObjectNode diff = json.createObjectNode();
        ArrayNode rules = diff.putArray("newRuleCodes");
        event.newRuleCodes().forEach(rules::add);
        diff.put("origin", event.origin().name());
        insertQc(
                event.eventId(),
                AuditAction.QC_RUN_REJECT_RULES_ADDED,
                "QC_RUN",
                event.runId(),
                event.departmentId(),
                diff);
    }

    @EventListener
    @Order(ORDER)
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(QcRunReopened event) {
        ObjectNode diff = json.createObjectNode();
        diff.put("origin", event.origin().name());
        insertQc(event.eventId(), AuditAction.QC_RUN_REOPENED, "QC_RUN", event.runId(), event.departmentId(), diff);
    }

    /** Plan S2.6a: a run that stops being rejected is audited too, so a cleared rejection is never silent. */
    @EventListener
    @Order(ORDER)
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(QcRunRejectionCleared event) {
        ObjectNode diff = json.createObjectNode();
        diff.put("previousStatus", event.previousStatus());
        diff.put("newStatus", event.newStatus());
        diff.put("origin", event.origin().name());
        insertQc(
                event.eventId(),
                AuditAction.QC_RUN_REJECTION_CLEARED,
                "QC_RUN",
                event.runId(),
                event.departmentId(),
                diff);
    }

    @EventListener
    @Order(ORDER)
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(QcCorrectiveActionRecorded event) {
        // Plan S2.6b: the action's id, never its text.
        ObjectNode diff = json.createObjectNode();
        diff.put("correctiveActionId", event.correctiveActionId().toString());
        diff.put("reviewState", "CLOSED");
        insertQc(
                event.eventId(),
                AuditAction.QC_CORRECTIVE_ACTION_RECORDED,
                "QC_RUN",
                event.runId(),
                event.departmentId(),
                diff);
    }

    /**
     * Plan S3.3 (privacy review round 1): a recipient acknowledged a notification. Metadata only: the action, the
     * entity (the notification's id), the department and the recipient as actor; the diff is empty, so no rule code,
     * message or identifier is stored.
     */
    @EventListener
    @Order(ORDER)
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(NotificationAcknowledged event) {
        insert(
                event.eventId(),
                event.occurredAt(),
                event.actorId(),
                AuditAction.NOTIFICATION_ACKNOWLEDGED,
                "NOTIFICATION",
                event.notificationId(),
                event.departmentId(),
                json.createObjectNode());
    }

    /**
     * Plan S3.1: one row per generated export file (a refused or failed export publishes nothing). Describes the export
     * only: format, period and row count, never any content. No file is stored, so there is no entity id; the row's
     * {@code event_id} identifies the export. A Microbiology culture export (plan S3b.12) adds {@code facility}: the
     * facility code it was filtered to, or JSON null for all facilities; every other export keeps exactly the five S3.1
     * keys.
     */
    @EventListener
    @Order(ORDER)
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(ExportGenerated event) {
        ObjectNode diff = json.createObjectNode();
        diff.put("format", event.format());
        diff.put("preset", event.preset());
        diff.put("firstDay", event.firstDay().toString());
        diff.put("lastDay", event.lastDay().toString());
        diff.put("rowCount", event.rowCount());
        if (event.cultureExport()) {
            diff.put("facility", event.facilityCode());
        }
        insert(
                event.eventId(),
                event.occurredAt().truncatedTo(ChronoUnit.MICROS),
                event.actorId(),
                AuditAction.EXPORT_CREATED,
                "EXPORT",
                null,
                event.departmentId(),
                diff);
    }

    /**
     * Fails closed without an access scope. A user's action names the user; work in a department task or system scope
     * has no actor, and the scope's reason (a short kebab-case code such as {@code qc-backfill}) is recorded as
     * {@code source} instead.
     */
    private void insertQc(
            UUID eventId, AuditAction action, String entityType, UUID entityId, UUID departmentId, ObjectNode diff) {
        AccessContext context = AccessContextHolder.require();
        UUID actor = context.userId().orElse(null);
        switch (context.scope()) {
            case ExecutionScope.UserScope user -> {
                // the actor says who
            }
            case ExecutionScope.DepartmentTaskScope task -> diff.put("source", task.reason());
            case ExecutionScope.SystemScope system -> diff.put("source", system.reason());
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        insert(eventId, now, actor, action, entityType, entityId, departmentId, diff);
    }

    private void insert(
            UUID eventId,
            Instant occurredAt,
            UUID actorId,
            AuditAction action,
            String entityType,
            UUID entityId,
            UUID departmentId,
            ObjectNode diff) {
        jdbc.sql("""
                        INSERT INTO audit_event (id, event_id, occurred_at, actor_id, action, entity_type, entity_id,
                                                 department_id, diff)
                        VALUES (:id, :eventId, :occurredAt, :actorId, :action, :entityType, :entityId,
                                :departmentId, CAST(:diff AS jsonb))
                        ON CONFLICT (event_id) DO NOTHING
                        """)
                .param("id", UuidV7.next())
                .param("eventId", eventId)
                .param("occurredAt", occurredAt.atOffset(ZoneOffset.UTC))
                .param("actorId", actorId, Types.OTHER)
                .param("action", action.name())
                .param("entityType", entityType)
                .param("entityId", entityId, Types.OTHER)
                .param("departmentId", departmentId)
                .param("diff", json.writeValueAsString(diff))
                .update();
    }
}
