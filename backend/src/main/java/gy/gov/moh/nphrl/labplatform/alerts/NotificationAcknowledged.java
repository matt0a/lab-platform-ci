package gy.gov.moh.nphrl.labplatform.alerts;

import gy.gov.moh.nphrl.labplatform.shared.AuditedEvent;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A recipient acknowledged one of their notifications (plan S3.3, privacy review round 1). Published once, inside the
 * acknowledging transaction, only when the notification moved from open to acknowledged (a repeated acknowledgement
 * publishes nothing), so the audit log records it with the change. Metadata only: ids and the time, never the rule,
 * the message or any identifier.
 *
 * @param eventId UUIDv7 of this event (audit deduplication)
 * @param departmentId the notification's department
 * @param notificationId the acknowledged notification
 * @param actorId the recipient who acknowledged it
 * @param occurredAt the stored acknowledgement time
 */
public record NotificationAcknowledged(
        UUID eventId, UUID departmentId, UUID notificationId, UUID actorId, Instant occurredAt)
        implements AuditedEvent {

    public NotificationAcknowledged {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(departmentId, "departmentId");
        Objects.requireNonNull(notificationId, "notificationId");
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
