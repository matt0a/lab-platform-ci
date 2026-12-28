package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.identity.OperationKind;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Filter;

/**
 * One server-issued operation key (table {@code operation}, V9; plan step S1.13b). Department-owned: the department
 * filter scopes it and the write guard checks its department on every write. Its row lock (taken with SQL by
 * {@link OperationStore}) serialises the creates, abandons and acknowledgements of one key.
 *
 * <p>Status changes: ISSUED → COMPLETED (a create committed) or ISSUED → ABANDONED (final); acknowledging only after
 * either. Holds no payload and no identifier.
 */
@Entity
@Table(name = "operation")
@Filter(name = DepartmentFilter.NAME)
public class OperationRecord {

    /** Status of an operation. */
    public enum Status {
        ISSUED,
        COMPLETED,
        ABANDONED
    }

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "department_id", nullable = false, updatable = false)
    private UUID departmentId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private OperationKind kind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    @Column(name = "issued_at", nullable = false, updatable = false)
    private Instant issuedAt;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "acknowledged_at")
    private Instant acknowledgedAt;

    @Column(name = "idempotency_record_id")
    private UUID idempotencyRecordId;

    @Column(name = "resource_id")
    private UUID resourceId;

    @Version
    private long version;

    protected OperationRecord() {
        // for JPA
    }

    /** A newly issued key. */
    OperationRecord(UUID id, UUID userId, UUID departmentId, OperationKind kind, Instant issuedAt) {
        this.id = Objects.requireNonNull(id, "id");
        this.userId = Objects.requireNonNull(userId, "userId");
        this.departmentId = Objects.requireNonNull(departmentId, "departmentId");
        this.kind = Objects.requireNonNull(kind, "kind");
        this.status = Status.ISSUED;
        this.issuedAt = Objects.requireNonNull(issuedAt, "issuedAt");
    }

    /** A create committed under this key (in the same transaction). */
    void complete(UUID idempotencyRecordId, UUID resourceId, Instant at) {
        if (status != Status.ISSUED) {
            throw new IllegalStateException("Only an issued operation can be completed.");
        }
        this.status = Status.COMPLETED;
        this.idempotencyRecordId = Objects.requireNonNull(idempotencyRecordId, "idempotencyRecordId");
        this.resourceId = Objects.requireNonNull(resourceId, "resourceId");
        this.resolvedAt = notBefore(at, issuedAt);
    }

    /** Cancels an issued operation (final); a resolved one is left as it is. */
    void abandon(Instant at) {
        if (status == Status.ISSUED) {
            this.status = Status.ABANDONED;
            this.resolvedAt = notBefore(at, issuedAt);
        }
    }

    /** Records that the outcome was shown; only for a resolved operation, and only the first time. */
    void acknowledge(Instant at) {
        if (status == Status.ISSUED) {
            throw new IllegalStateException("An issued operation cannot be acknowledged.");
        }
        if (acknowledgedAt == null) {
            this.acknowledgedAt = notBefore(at, resolvedAt);
        }
    }

    private static Instant notBefore(Instant at, Instant earliest) {
        return at.isBefore(earliest) ? earliest : at;
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public UUID getDepartmentId() {
        return departmentId;
    }

    public OperationKind getKind() {
        return kind;
    }

    public Status getStatus() {
        return status;
    }

    public Instant getIssuedAt() {
        return issuedAt;
    }

    public Instant getResolvedAt() {
        return resolvedAt;
    }

    public Instant getAcknowledgedAt() {
        return acknowledgedAt;
    }

    public UUID getIdempotencyRecordId() {
        return idempotencyRecordId;
    }

    public UUID getResourceId() {
        return resourceId;
    }

    public long getVersion() {
        return version;
    }

    @Override
    public String toString() {
        return "OperationRecord[id=******, kind=" + kind + ", status=" + status + "]";
    }
}
