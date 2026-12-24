package gy.gov.moh.nphrl.labplatform.email.internal;

import gy.gov.moh.nphrl.labplatform.email.EmailMessage;
import gy.gov.moh.nphrl.labplatform.email.EmailSender;

/**
 * Test-only fixture for {@code PortabilityArchitectureTest} (plan M2.3): a type inside {@code email.internal}, public
 * only so that a planted violation in another package can depend on it, and an {@link EmailSender} implementation in
 * the right package (the compliant case of the adapter rule). Never a bean (no stereotype annotation), never called.
 */
public final class PlantedEmailInternal implements EmailSender {

    @Override
    public void send(EmailMessage message) {
        throw new UnsupportedOperationException("architecture fixture, never called");
    }
}
