package gy.gov.moh.nphrl.labplatform.alerts.internal;

import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.shared.InstallationProvenanceListener;
import gy.gov.moh.nphrl.labplatform.shared.InstallationStamped;
import gy.gov.moh.nphrl.labplatform.shared.Provenance;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Filter;

/**
 * An alert delivered in the app to one recipient (table {@code notification}, V25, plan S3.3). Department-owned
 * (department filter, write guard). Inserted idempotently by {@link AlertJdbc}; the only change is
 * {@link #acknowledge(Instant)}, by its recipient.
 */
@Entity
@Table(name = "notification")
@Filter(name = DepartmentFilter.NAME)
@EntityListeners(InstallationProvenanceListener.class)
public class Notification implements InstallationStamped {

    @Id
    private UUID id;

    @Column(name = "alert_event_id", nullable = false, updatable = false)
    private UUID alertEventId;

    @Column(name = "recipient_user_id", nullable = false, updatable = false)
    private UUID recipientUserId;

    @Column(name = "department_id", nullable = false, updatable = false)
    private UUID departmentId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "acknowledged_at")
    private Instant acknowledgedAt;

    /** Whether the row is real or synthetic. Notifications are inserted by {@code AlertJdbc} alone, with their alert's flag. */
    @Column(name = "is_synthetic", nullable = false, updatable = false)
    private Provenance provenance;

    @Version
    private long version;

    protected Notification() {
        // for JPA
    }

    /**
     * Marks it acknowledged at {@code at}, once: acknowledging an acknowledged notification changes nothing.
     *
     * @return true if this call acknowledged it
     */
    public boolean acknowledge(Instant at) {
        Objects.requireNonNull(at, "at");
        if (acknowledgedAt != null) {
            return false;
        }
        acknowledgedAt = at.truncatedTo(ChronoUnit.MICROS);
        return true;
    }

    public UUID getId() {
        return id;
    }

    public UUID getAlertEventId() {
        return alertEventId;
    }

    public UUID getRecipientUserId() {
        return recipientUserId;
    }

    public UUID getDepartmentId() {
        return departmentId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    /** Null while open. */
    public Instant getAcknowledgedAt() {
        return acknowledgedAt;
    }

    /**
     * For readers: whether the notification is synthetic.
     *
     * @throws IllegalStateException before the notification is saved, while nothing is stated yet
     */
    public boolean isSynthetic() {
        return provenance().synthetic();
    }

    /**
     * For copies: a record made from this notification takes the same value.
     *
     * @throws IllegalStateException before the notification is saved, while nothing is stated yet
     */
    public Provenance provenance() {
        if (provenance == null) {
            throw new IllegalStateException("The notification's synthetic flag is not stated yet.");
        }
        return provenance;
    }

    @Override
    public boolean provenanceStated() {
        return provenance != null;
    }

    @Override
    public void stampProvenance(Provenance stated) {
        Objects.requireNonNull(stated, "stated");
        if (provenance != null) {
            throw new IllegalStateException("The notification's synthetic flag is already stated.");
        }
        this.provenance = stated;
    }

    public long getVersion() {
        return version;
    }

    @Override
    public String toString() {
        return "Notification[id=" + id + ", alert=" + alertEventId + "]";
    }
}
