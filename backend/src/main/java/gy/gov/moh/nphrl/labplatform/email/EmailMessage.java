package gy.gov.moh.nphrl.labplatform.email;

import java.util.Objects;

/**
 * One email handed to the {@link EmailSender} port (plan M2.3).
 *
 * @param idempotencyKey stable across every retry of the same email, e.g. {@code alert-email/<notification id>}; an
 *     adapter passes it to its provider's duplicate suppression where there is one, and records it with every send.
 *     Required, not blank, and without control characters (it is written into a log line and a provider header).
 * @param subject the subject line
 * @param body the plain-text body
 * @param recipientRole the recipient's role as text, e.g. {@code Lab head}; never a login name
 */
public record EmailMessage(String idempotencyKey, String subject, String body, String recipientRole) {

    public EmailMessage {
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(body, "body");
        Objects.requireNonNull(recipientRole, "recipientRole");
        if (idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("idempotencyKey must not be blank");
        }
        if (idempotencyKey.chars().anyMatch(Character::isISOControl)) {
            // The key itself is never echoed: it is a record id, but a message never repeats caller data.
            throw new IllegalArgumentException("idempotencyKey must not contain control characters");
        }
    }
}
