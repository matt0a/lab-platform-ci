package gy.gov.moh.nphrl.labplatform.audit.internal;

import gy.gov.moh.nphrl.labplatform.accessioning.SampleRegistered;
import gy.gov.moh.nphrl.labplatform.alerts.NotificationAcknowledged;
import gy.gov.moh.nphrl.labplatform.config.ReferenceReleaseLoaded;
import gy.gov.moh.nphrl.labplatform.exports.ExportGenerated;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.identity.ReadAudited;
import gy.gov.moh.nphrl.labplatform.identity.SessionEnded;
import gy.gov.moh.nphrl.labplatform.identity.SessionReaped;
import gy.gov.moh.nphrl.labplatform.identity.SessionStarted;
import gy.gov.moh.nphrl.labplatform.identity.SignInRefused;
import gy.gov.moh.nphrl.labplatform.imports.ImportBatchStaged;
import gy.gov.moh.nphrl.labplatform.qc.QcCorrectiveActionRecorded;
import gy.gov.moh.nphrl.labplatform.qc.QcMeasurementRecorded;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectRulesAdded;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectionCleared;
import gy.gov.moh.nphrl.labplatform.qc.QcRunReopened;
import gy.gov.moh.nphrl.labplatform.results.ResultRecorded;
import gy.gov.moh.nphrl.labplatform.shared.AuditedEvent;
import gy.gov.moh.nphrl.labplatform.shared.EventCodes;
import gy.gov.moh.nphrl.labplatform.shared.RetentionPurged;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.sql.Types;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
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
 * <p>Every event that implements {@link AuditedEvent} (today {@code SampleRegistered}, {@code ResultRecorded},
 * {@code NotificationAcknowledged}, {@code ExportGenerated}, {@code ReadAudited}, the session store's
 * {@code SessionStarted}, {@code SessionEnded} and {@code SessionReaped}, from M3.11b the refused sign-in
 * {@code SignInRefused}, from S5.10h {@code ImportBatchStaged} and, from M4.16a, the system event
 * {@code RetentionPurged}) is written through
 * {@link #insertAudited}, which applies the actor rule of the main-application plan (section 5d, part (a); M4.5): the
 * event's own actor, or for a system event none and its {@code source()} in the {@code diff}.
 *
 * <p>QC events (plan S2.3b) carry ids, rule codes and their origin only, so the actor and time come from the publishing
 * thread, which must have an access scope (fail closed): the signed-in user, or for a system or department task (the
 * backfill) no actor and the scope's reason as {@code source}. They do not implement {@link AuditedEvent}; their scope
 * rule is unchanged.
 */
@Component
class AuditLog {

    /** Runs before any other synchronous listener, so later listeners see the audit row in the transaction. */
    static final int ORDER = 0;

    /** The entity type of the session rows (main-application plan M3.10, section 5a (g)). */
    static final String USER_SESSION = "USER_SESSION";

    /**
     * The refusal of a {@code RetentionPurged} published inside a user's scope or a department task scope (M4.16a): a
     * fixed text that names no department and no user.
     */
    static final String RETENTION_SCOPE_REFUSED =
            "A retention purge is recorded only with no access scope open or in a system scope.";

    /**
     * A cutoff in a {@code diff}: UTC, six fractional digits, for example {@code 2026-03-01T02:00:00.000000Z}; the form
     * of the purge function's {@code AUDIT_PURGED} rows (M4.2), so a reader of both reads one form.
     */
    static final DateTimeFormatter UTC_MICROS =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC);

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
        insertAudited(
                event,
                event.eventId(),
                event.occurredAt(),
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
        insertAudited(
                event,
                event.eventId(),
                event.occurredAt(),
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
        insertAudited(
                event,
                event.eventId(),
                event.occurredAt(),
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
        insertAudited(
                event,
                event.eventId(),
                event.occurredAt().truncatedTo(ChronoUnit.MICROS),
                AuditAction.EXPORT_CREATED,
                "EXPORT",
                null,
                event.departmentId(),
                diff);
    }

    /**
     * Main-application plan 5c (j), S5.10h and S5.10a (E68's form): one row per upload recorded as a load, written in
     * the upload's phase-3 transaction. Entity type {@code LOAD}, the load's id; the load's department; the uploading
     * person (the actor rule); not {@code IMPORT_BATCH}, which {@code DataAccessArchitectureTest} reads, in any letter
     * case, as the name of the imports table that only the imports module may name (plan 5c (l), K5);
     * {@code diff} exactly {@code {"testCode", "outcome", "refusalCode", "newRows", "sameRows", "differentRows",
     * "invalidRows"}}, the refusal's code null unless the file was refused. Never a cell, a header, an accession
     * number, the file's name or its hash.
     */
    @EventListener
    @Order(ORDER)
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(ImportBatchStaged event) {
        ObjectNode diff = json.createObjectNode();
        diff.put("testCode", event.testCode());
        diff.put("outcome", event.outcome().name());
        putTextOrNull(diff, "refusalCode", event.refusalCode());
        diff.put("newRows", event.newRows());
        diff.put("sameRows", event.sameRows());
        diff.put("differentRows", event.differentRows());
        diff.put("invalidRows", event.invalidRows());
        insertAudited(
                event,
                event.eventId(),
                event.occurredAt().truncatedTo(ChronoUnit.MICROS),
                AuditAction.IMPORT_BATCH_STAGED,
                "LOAD",
                event.batchId(),
                event.departmentId(),
                diff);
    }

    /**
     * Main-application plan M4.5, part (a): one row per patient-level read, written in {@code ReadAudit}'s own
     * transaction. Entity and {@code diff} by kind; never an identifier, a value or the ids of a list's rows.
     *
     * <ul>
     *   <li>{@code SAMPLE_VIEWED}, {@code RESULT_VIEWED}: the record read; {@code {"count": 1}}.
     *   <li>{@code SAMPLE_LOOKED_UP}: entity type {@code SAMPLE}, the sample and its department if found and answered,
     *       else neither; {@code {"found": true|false}}.
     *   <li>{@code RESULTS_LISTED}: entity type {@code RESULT}, no entity, the requested department; {@code {"count",
     *       "test", "status", "firstDay", "lastDay", "page"}}, each filter null when absent, the page in lower case.
     * </ul>
     */
    @EventListener
    @Order(ORDER)
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(ReadAudited event) {
        ObjectNode diff = json.createObjectNode();
        // Exhaustive switches without a default: a new ReadKind does not compile until its row is defined here.
        AuditAction action = switch (event.kind()) {
            case SAMPLE_VIEWED -> {
                diff.put("count", event.count().intValue());
                yield AuditAction.SAMPLE_VIEWED;
            }
            case SAMPLE_LOOKED_UP -> {
                diff.put("found", event.found().booleanValue());
                yield AuditAction.SAMPLE_LOOKED_UP;
            }
            case RESULTS_LISTED -> {
                diff.put("count", event.count().intValue());
                putTextOrNull(diff, "test", event.testCode());
                putTextOrNull(diff, "status", event.resultStatus());
                putTextOrNull(
                        diff,
                        "firstDay",
                        event.firstDay() == null ? null : event.firstDay().toString());
                putTextOrNull(
                        diff,
                        "lastDay",
                        event.lastDay() == null ? null : event.lastDay().toString());
                diff.put("page", event.page().name().toLowerCase(Locale.ROOT));
                yield AuditAction.RESULTS_LISTED;
            }
            case RESULT_VIEWED -> {
                diff.put("count", event.count().intValue());
                yield AuditAction.RESULT_VIEWED;
            }
        };
        String entityType = switch (event.kind()) {
            case SAMPLE_VIEWED, SAMPLE_LOOKED_UP -> "SAMPLE";
            case RESULTS_LISTED, RESULT_VIEWED -> "RESULT";
        };
        insertAudited(
                event,
                event.eventId(),
                event.occurredAt(),
                action,
                entityType,
                event.entityId(),
                event.departmentId(),
                diff);
    }

    /**
     * Main-application plan M3.10, section 5a (g): a session lifetime started. Entity {@code USER_SESSION} (the
     * lifetime's id), no department, {@code {"method": …}}. The actor is the user who signed in, from the event (the
     * actor rule): a sign-in runs before any access scope exists, and none is read.
     */
    @EventListener
    @Order(ORDER)
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(SessionStarted event) {
        ObjectNode diff = json.createObjectNode();
        diff.put("method", event.method().name());
        insertAudited(
                event,
                event.eventId(),
                event.occurredAt().truncatedTo(ChronoUnit.MICROS),
                AuditAction.SIGNED_IN,
                USER_SESSION,
                event.sessionId(),
                null,
                diff);
    }

    /**
     * Main-application plan M3.10, section 5a (g): a session lifetime ended by anything but the reaper (a sign-out, a
     * newer sign-in in the same browser, an expiry found by the user's own request, a disable, a sign-in refused after
     * its session started). {@code {"reason": …}}; the actor is the session's user. Exactly once per lifetime: the
     * session service publishes it only when its row was ended under the lock, with an event id derived from the
     * session.
     */
    @EventListener
    @Order(ORDER)
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(SessionEnded event) {
        ObjectNode diff = json.createObjectNode();
        diff.put("reason", event.reason().name());
        insertAudited(
                event,
                event.eventId(),
                event.occurredAt().truncatedTo(ChronoUnit.MICROS),
                AuditAction.SIGNED_OUT,
                USER_SESSION,
                event.sessionId(),
                null,
                diff);
    }

    /**
     * Main-application plan M3.10, with Amendment 27 (h): a session lifetime ended by the reaper (on its schedule or at
     * startup after downtime), a system event. The same action, entity and {@code {"reason": …}} as
     * {@link #on(SessionEnded)}; no actor, and the event's fixed source {@code "session-reaper"} beside the reason
     * (the actor rule).
     */
    @EventListener
    @Order(ORDER)
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(SessionReaped event) {
        ObjectNode diff = json.createObjectNode();
        diff.put("reason", event.reason().name());
        insertAudited(
                event,
                event.eventId(),
                event.occurredAt().truncatedTo(ChronoUnit.MICROS),
                AuditAction.SIGNED_OUT,
                USER_SESSION,
                event.sessionId(),
                null,
                diff);
    }

    /**
     * Main-application plan M3.11b, section 5a (g): a refused sign-in of a known person. Entity {@code USER_SESSION}
     * with no entity id (no session exists), the account as actor (the actor rule: a person's event, never a system
     * one), no department, {@code {"reason": …}}. Written inside {@code SignInAudit}'s own transaction, so it survives
     * the sign-in's rollback. The audit page hides it from a reader for whom the account is withheld (D325: the actor's
     * condition), because the row names its actor.
     */
    @EventListener
    @Order(ORDER)
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(SignInRefused event) {
        ObjectNode diff = json.createObjectNode();
        diff.put("reason", event.reason().name());
        insertAudited(
                event,
                event.eventId(),
                event.occurredAt().truncatedTo(ChronoUnit.MICROS),
                AuditAction.SIGN_IN_REFUSED,
                USER_SESSION,
                null,
                null,
                diff);
    }

    /**
     * Main-application plan M4.16a, part (g): old rows of one retention target were purged, written in the purge's own
     * transaction, so the purge and its row commit together. A system event under the actor rule: no actor (the
     * {@code source} is the event's, {@code retention} or {@code jobs}), no department, no entity; entity type
     * {@code RETENTION}; {@code diff} exactly {@code {"target", "cutoff", "rows", "source"}}, the cutoff as UTC text with
     * six fractional digits, as the purge function writes its own ({@code AUDIT_PURGED}).
     *
     * <p>Recorded only with no access scope open (the finished-jobs purge) or in a system scope (the retention job);
     * refused in a user's scope or a department task scope ({@link #RETENTION_SCOPE_REFUSED}; the privacy review of unit
     * M4-C1c, round 1 note 7 and round 2 note 3): a purge is never a person's nor one department's work, and a row
     * written from either would show as "System", with no department, on the audit page. Its publishers already refuse
     * to run inside any access scope; this is the listener's own line.
     */
    @EventListener
    @Order(ORDER)
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(RetentionPurged event) {
        if (AccessContextHolder.current()
                .map(context -> !(context.scope() instanceof ExecutionScope.SystemScope))
                .orElse(false)) {
            throw new IllegalStateException(RETENTION_SCOPE_REFUSED);
        }
        ObjectNode diff = json.createObjectNode();
        diff.put("target", event.target());
        diff.put("cutoff", UTC_MICROS.format(event.cutoff().truncatedTo(ChronoUnit.MICROS)));
        diff.put("rows", event.rows());
        insertAudited(
                event,
                event.eventId(),
                event.occurredAt().truncatedTo(ChronoUnit.MICROS),
                AuditAction.RETENTION_PURGED,
                "RETENTION",
                null,
                null,
                diff);
    }

    private static void putTextOrNull(ObjectNode diff, String key, String value) {
        if (value == null) {
            diff.putNull(key);
        } else {
            diff.put(key, value);
        }
    }

    /**
     * <b>The actor rule</b> (main-application plan, section 5d, part (a); step M4.5), applied to every event that
     * implements {@link AuditedEvent}, and the one place where a system event's {@link AuditedEvent#source()} reaches
     * the row. The event's own actor is used; the scope of the thread this runs on is never read, so a person's act
     * finished by a job still names the person.
     *
     * <ul>
     *   <li>An actor: the event must not be a system event ({@code systemAllowed()} false); the row carries the actor.
     *   <li>No actor: only a system event may have none; its {@code source()} must be a code ({@code EventCodes}), and
     *       is written into the {@code diff} under {@code "source"}, beside the row's own keys. The row has no actor.
     * </ul>
     *
     * Any other event is refused with an {@link IllegalStateException} before anything is written, which rolls the
     * publishing transaction back (this runs inside it, {@code Propagation.MANDATORY}). The texts name the event's type,
     * never a value.
     */
    void insertAudited(
            AuditedEvent event,
            UUID eventId,
            Instant occurredAt,
            AuditAction action,
            String entityType,
            UUID entityId,
            UUID departmentId,
            ObjectNode diff) {
        UUID actor = actorOf(event, diff);
        insert(eventId, occurredAt, actor, action, entityType, entityId, departmentId, diff);
    }

    /** The row's actor under the actor rule; for a system event, its source put into {@code diff}. */
    private static UUID actorOf(AuditedEvent event, ObjectNode diff) {
        String type = event.getClass().getSimpleName();
        UUID actor = event.actorId();
        boolean system = event.systemAllowed();
        if (actor != null) {
            if (system) {
                throw new IllegalStateException(type + " is a system event and must not carry an actor");
            }
            return actor;
        }
        if (!system) {
            throw new IllegalStateException(type + " records a person's act and has no actor (fail closed)");
        }
        String source = event.source();
        if (source == null || !isCode(source)) {
            throw new IllegalStateException(type + " is a system event whose source is not a code");
        }
        diff.put("source", source);
        return null;
    }

    private static boolean isCode(String value) {
        try {
            EventCodes.requireCode(value, "source");
            return true;
        } catch (IllegalArgumentException notACode) {
            return false;
        }
    }

    /**
     * Main-application plan, stage 6, 5e (f), step M6.1: one row per reference release stored for the first time, by the
     * configuration load at start-up, in its transaction. A system event: no actor, no department; entity
     * {@code REFERENCE_RELEASE}, the stored release's id; {@code diff} exactly {@code kind}, {@code release},
     * {@code checksum}, {@code added}, {@code changed}, {@code retired}, {@code approvedByRole}, {@code approvedOn},
     * {@code confirmed} and {@code source}. The listener builds the first nine; {@code source} (the event's
     * {@code source()}, {@code config-load}) is added by {@link #insertAudited}, the actor rule's one place (M4.5;
     * Erratum 1 to 5e, E13), which also refuses the row if the event type were not system-allowed. Codes, counts and a
     * date only: no list content.
     */
    @EventListener
    @Order(ORDER)
    @Transactional(propagation = Propagation.MANDATORY)
    public void on(ReferenceReleaseLoaded event) {
        ObjectNode diff = json.createObjectNode();
        diff.put("kind", event.kind().name());
        diff.put("release", event.release());
        diff.put("checksum", event.checksum());
        diff.put("added", event.added());
        diff.put("changed", event.changed());
        diff.put("retired", event.retired());
        diff.put("approvedByRole", event.approvedByRole().name());
        diff.put("approvedOn", event.approvedOn().toString());
        diff.put("confirmed", event.confirmed());
        insertAudited(
                event,
                event.eventId(),
                event.occurredAt().truncatedTo(ChronoUnit.MICROS),
                AuditAction.REFERENCE_RELEASE_LOADED,
                "REFERENCE_RELEASE",
                event.releaseId(),
                null,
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
