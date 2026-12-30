package gy.gov.moh.nphrl.labplatform.alerts.internal;

import gy.gov.moh.nphrl.labplatform.email.EmailMessage;
import java.util.Objects;
import java.util.UUID;

/**
 * One alert email (plan S3.3, S3b.11, D14): for one newly created notification. From plan M2.10 the alert handlers
 * enqueue it as an {@code alert-email} job ({@link #payloadFor}) in the notification's own transaction, and
 * {@link AlertEmailJobHandler} hands it to the email port as {@link #toMessage()} (plan M2.3).
 *
 * @param notificationId the notification it announces; only in the idempotency key, never in the subject or body
 * @param recipientRole the recipient's role as text, e.g. {@code Lab head}; never a login name
 * @param subject e.g. {@code QC run rejected: Glucose (1-3s)} or {@code CRE detected in a culture: Microbiology}
 * @param body QC: department, test, rule and run time; CRE: department, "culture", CRE with the culture form's label
 *     and the entry time (never the facility or organism); no patient identifier and no free text
 */
record AlertEmail(UUID notificationId, String recipientRole, String subject, String body) {

    /** The idempotency key's prefix (plan section 5, "Delivery guarantee for alert emails"). */
    static final String IDEMPOTENCY_KEY_PREFIX = "alert-email/";

    AlertEmail {
        Objects.requireNonNull(notificationId, "notificationId");
        Objects.requireNonNull(recipientRole, "recipientRole");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(body, "body");
    }

    /**
     * {@code alert-email/<notification id>}: one notification, one key, the same on every retry of its email. It is
     * the email's idempotency key and the job's dedupe key (plan M2.10). The notification id is a record id, not a
     * patient identifier.
     */
    String idempotencyKey() {
        return IDEMPOTENCY_KEY_PREFIX + notificationId;
    }

    /** The message for the email port, with {@link #idempotencyKey()}. */
    EmailMessage toMessage() {
        return new EmailMessage(idempotencyKey(), subject, body, recipientRole);
    }

    /**
     * The payload of this email's job (plan M2.10): its notification, {@code recipientUserId}, and the role, subject
     * and body built when the alert was raised.
     *
     * @param recipientUserId the user the notification row was written for: the same recipient, never another
     */
    AlertEmailPayload payloadFor(UUID recipientUserId) {
        return new AlertEmailPayload(notificationId, recipientUserId, recipientRole, subject, body);
    }
}
