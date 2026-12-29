package gy.gov.moh.nphrl.labplatform.alerts.internal;

import java.util.Objects;
import java.util.UUID;

/**
 * The payload of an {@code alert-email} job (main-application plan M2.9; written by the producers from M2.10): one
 * email for one notification, read by {@link AlertEmailJobHandler}.
 *
 * <p><b>What it may hold</b> (D194, Amendment 15): record ids, and texts the server builds from its own templates
 * ({@link AlertMessages}) out of fields that identify no patient. Never a patient code, an accession number, a
 * facility, an organism, a login name, corrective-action text or anything a user typed. Its {@code String} components
 * are named, each with its reason, in {@code DataAccessArchitectureTest}'s payload rule (Amendment 11, Change 4), so a
 * new text component fails a test until it is reviewed.
 *
 * <p>The subject and the body are built once, when the alert is raised, and sent as they are on every attempt of the
 * job: the email a retry sends is the email the first attempt sent, under the same idempotency key. The handler never
 * rebuilds them from QC or result records (its permission set could not read those; Amendment 15).
 *
 * @param notificationId the notification the email announces ({@code notification.id}); the job's idempotency key is
 *     {@code alert-email/<notificationId>} ({@link AlertEmail#toMessage()})
 * @param recipientUserId {@code app_user.id} of the notification's own recipient: the stable recipient reference,
 *     compared with the notification's recipient and rechecked against {@code AlertRecipients} when the job runs.
 *     Never a login name
 * @param recipientRole the recipient's role as text ({@link AlertMessages#roleName}, e.g. {@code Lab head})
 * @param subject the subject {@link AlertMessages} built when the alert was raised
 * @param body the body {@link AlertMessages} built when the alert was raised
 */
public record AlertEmailPayload(
        UUID notificationId, UUID recipientUserId, String recipientRole, String subject, String body) {

    public AlertEmailPayload {
        // The messages name the component only, never a value.
        Objects.requireNonNull(notificationId, "notificationId");
        Objects.requireNonNull(recipientUserId, "recipientUserId");
        Objects.requireNonNull(recipientRole, "recipientRole");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(body, "body");
    }

    /** No value of the payload in its text form, so no tool that prints it (a debugger, a test failure) shows one. */
    @Override
    public String toString() {
        return "AlertEmailPayload[notification and recipient ids, role, subject and body withheld]";
    }
}
