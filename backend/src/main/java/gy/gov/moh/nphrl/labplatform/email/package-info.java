/**
 * Email module (plan M2.3, stage M2 "portability seams"): the port through which the platform sends email, so that the
 * provider can change with the hosting target without any other module changing.
 *
 * <ul>
 *   <li><b>Public API.</b> {@link gy.gov.moh.nphrl.labplatform.email.EmailSender} (the port) and
 *       {@link gy.gov.moh.nphrl.labplatform.email.EmailMessage} (one email: idempotency key, subject, body and the
 *       recipient's role). Nothing else in this module may be used from outside it ({@code PortabilityArchitectureTest}).
 *   <li><b>Default adapter.</b> {@code internal.LoggingEmailSender} (moved from {@code alerts}, D14): one log line per
 *       email, ending with the idempotency key. No email leaves the application; a real provider is chosen in stage 9
 *       and lives in {@code internal} too.
 *   <li><b>Idempotency key.</b> Stable across every retry of the same email (for an alert email
 *       {@code alert-email/<notification id>}). An adapter passes it to its provider's duplicate suppression where the
 *       provider has one, and records it with every send. Processing is at least once: an adapter without duplicate
 *       suppression, such as the logging one, may send the same email twice (plan section 5, "Delivery guarantee for
 *       alert emails").
 *   <li><b>Privacy.</b> Callers put no patient identifier (patient code, accession number), login name or free text
 *       in any part of a message; the key holds a record id that is not a patient identifier.
 * </ul>
 *
 * <p>The module depends on no other module.
 */
@ApplicationModule(
        displayName = "Email",
        allowedDependencies = {})
package gy.gov.moh.nphrl.labplatform.email;

import org.springframework.modulith.ApplicationModule;
