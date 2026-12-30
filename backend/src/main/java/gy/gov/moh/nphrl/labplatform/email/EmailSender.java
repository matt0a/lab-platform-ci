package gy.gov.moh.nphrl.labplatform.email;

/**
 * Sends one email (plan M2.3, the email port). The default adapter only logs it (D14); a real provider plugs in behind
 * this interface later (stage 9) without any caller changing.
 *
 * <p>An implementation passes {@link EmailMessage#idempotencyKey()} to its provider's duplicate suppression where the
 * provider has one, and records it with every send. It may throw a {@link RuntimeException} when the email was not
 * accepted; the caller decides whether to retry. Alert emails are sent from the job queue (plan M2.10): the alert
 * email job's handler calls it, and a failure makes the queue retry that one job; it never rolls back or repeats a
 * notification.
 */
public interface EmailSender {

    void send(EmailMessage message);
}
