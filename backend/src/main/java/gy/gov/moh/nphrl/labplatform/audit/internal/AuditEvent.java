package gy.gov.moh.nphrl.labplatform.audit.internal;

import gy.gov.moh.nphrl.labplatform.shared.ExactJson;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;
import tools.jackson.databind.JsonNode;

/**
 * One append-only audit record (table {@code audit_event}, V5). Insert-only: {@link Immutable}, every column
 * {@code updatable = false}, no mutators, and {@link AuditEventRepository} exposes no update or delete method.
 * {@code eventId} is the id of the domain event that produced it and is unique, so a redelivered event is recorded
 * once (plan §2.2).
 *
 * <p>{@code departmentId} is nullable (actions outside a department, e.g. user administration). It deliberately
 * has no department filter (decided in S1.6). Reading the audit log therefore requires {@code AUDIT_READ} held
 * through an all-departments grant, {@code AccessContext.hasGlobalPermission(AUDIT_READ)} (D55, S3b.1: the Admin and
 * the Director, for every department, restricted ones included; a department grant never gives it and a department
 * task scope never holds it). {@link AuditEventService} (S3.5) enforces this before any read.
 */
@Entity
@Table(name = "audit_event")
@Immutable
public class AuditEvent {

    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9]*(_[A-Z0-9]+)*");

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "event_id", nullable = false, updatable = false)
    private UUID eventId;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "actor_id", updatable = false)
    private UUID actorId;

    @Column(nullable = false, updatable = false)
    private String action;

    @Column(name = "entity_type", nullable = false, updatable = false)
    private String entityType;

    @Column(name = "entity_id", updatable = false)
    private UUID entityId;

    @Column(name = "department_id", updatable = false)
    private UUID departmentId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false)
    private JsonNode diff;

    protected AuditEvent() {
        // for JPA
    }

    /**
     * @param eventId id of the domain event being recorded
     * @param actorId the acting user; null for system actions
     * @param action upper snake case, e.g. {@code RESULT_RECORDED}
     * @param entityType upper snake case, e.g. {@code RESULT}
     * @param entityId the affected record; null if the action has no single record
     * @param departmentId the department concerned; null if none
     * @param diff changed fields as a JSON object, without patient identifiers
     */
    public AuditEvent(
            UUID eventId,
            Instant occurredAt,
            UUID actorId,
            String action,
            String entityType,
            UUID entityId,
            UUID departmentId,
            JsonNode diff) {
        this.eventId = Objects.requireNonNull(eventId, "eventId");
        this.occurredAt = Objects.requireNonNull(occurredAt, "occurredAt");
        this.actorId = actorId;
        this.action = requireCode(action, "action");
        this.entityType = requireCode(entityType, "entityType");
        this.entityId = entityId;
        this.departmentId = departmentId;
        Objects.requireNonNull(diff, "diff");
        if (!diff.isObject()) {
            throw new IllegalArgumentException("diff must be a JSON object");
        }
        this.diff = ExactJson.copyOf(diff);
    }

    private static String requireCode(String value, String name) {
        if (value == null || !CODE.matcher(value).matches()) {
            throw new IllegalArgumentException(name + " must be UPPER_SNAKE_CASE");
        }
        return value;
    }

    public UUID getId() {
        return id;
    }

    public UUID getEventId() {
        return eventId;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public UUID getActorId() {
        return actorId;
    }

    public String getAction() {
        return action;
    }

    public String getEntityType() {
        return entityType;
    }

    public UUID getEntityId() {
        return entityId;
    }

    public UUID getDepartmentId() {
        return departmentId;
    }

    /** The recorded change (a copy). */
    public JsonNode getDiff() {
        return diff.deepCopy();
    }
}
