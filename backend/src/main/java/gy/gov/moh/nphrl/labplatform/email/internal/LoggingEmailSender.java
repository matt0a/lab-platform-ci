package gy.gov.moh.nphrl.labplatform.email.internal;

import gy.gov.moh.nphrl.labplatform.email.EmailMessage;
import gy.gov.moh.nphrl.labplatform.email.EmailSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The default {@link EmailSender} (D14: no email provider yet; moved from {@code alerts} in plan M2.3): one INFO log
 * line per email, {@code Alert email to <role>: <subject> | <body> | key <idempotency key>}. The part before the key is
 * unchanged from the MVP, so {@code AlertLogsIT} parses it as before; the key ends the line.
 *
 * <p>It logs what its callers put in the message. The alerts module's texts carry the department, test, rule and run
 * time, or for a CRE alert the department, "culture", CRE with the culture form's label and the entry time; the key
 * holds the notification id, a record id. Never a patient code, an accession number, a facility, an organism, a login
 * name or corrective-action text.
 *
 * <p>Delivery: this adapter has no duplicate suppression, so an email that is processed twice is logged twice (plan
 * section 5, "Delivery guarantee for alert emails"); the key on both lines shows that it is the same email.
 */
@Component
class LoggingEmailSender implements EmailSender {

    private static final Logger log = LoggerFactory.getLogger(LoggingEmailSender.class);

    @Override
    public void send(EmailMessage message) {
        log.info(
                "Alert email to {}: {} | {} | key {}",
                message.recipientRole(),
                message.subject(),
                message.body(),
                message.idempotencyKey());
    }
}
