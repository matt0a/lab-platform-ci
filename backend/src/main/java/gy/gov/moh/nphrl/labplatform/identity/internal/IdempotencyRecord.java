package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.shared.ExactJson;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tools.jackson.databind.JsonNode;

/**
 * One idempotency key and its stored response (table {@code idempotency_record}, V7). Department-owned: the
 * department filter scopes it, and the write guard checks the department when it is completed. The claim itself is
 * inserted with SQL by {@link IdempotencyStore} (so a concurrent claim waits instead of failing); this entity only
 * completes it. No {@code toString}: the response may contain identifiers.
 */
@Entity
@Table(name = "idempotency_record")
@Filter(name = DepartmentFilter.NAME)
public class IdempotencyRecord {

    static final String IN_PROGRESS = "IN_PROGRESS";
    static final String COMPLETED = "COMPLETED";

    @Id
    private UUID id;

    @Column(name = "department_id", nullable = false, updatable = false)
    private UUID departmentId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "idem_key", nullable = false, updatable = false)
    private UUID idemKey;

    @Column(name = "request_fingerprint", nullable = false, updatable = false)
    private String requestFingerprint;

    @Column(nullable = false)
    private String state;

    @Column(name = "status_code")
    private Short statusCode;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "response_body")
    private JsonNode responseBody;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Version
    private long version;

    protected IdempotencyRecord() {
        // for JPA
    }

    /** Stores the response of the create that claimed this key. */
    void complete(int status, JsonNode body, Instant at) {
        if (!IN_PROGRESS.equals(state)) {
            throw new IllegalStateException("Only a claimed key can be completed.");
        }
        if (status < 200 || status > 299) {
            throw new IllegalArgumentException("Only a successful response is stored.");
        }
        this.state = COMPLETED;
        this.statusCode = (short) status;
        this.responseBody = ExactJson.copyOf(Objects.requireNonNull(body, "body"));
        this.completedAt = at.isBefore(createdAt) ? createdAt : at;
    }

    public UUID getId() {
        return id;
    }

    public UUID getDepartmentId() {
        return departmentId;
    }

    public UUID getUserId() {
        return userId;
    }

    public String getState() {
        return state;
    }

    /** The stored HTTP status; null while in progress. */
    public Integer getStatusCode() {
        return statusCode == null ? null : statusCode.intValue();
    }

    public long getVersion() {
        return version;
    }
}
