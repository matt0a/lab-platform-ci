package gy.gov.moh.nphrl.labplatform.email;

/**
 * Test-only fixture for {@code PortabilityArchitectureTest} (plan M2.3): a public type in the email module's base
 * package that is not part of the port, so the rule "other modules use only {@link EmailSender} and
 * {@link EmailMessage}" is proved to catch more than {@code internal} types. Never called.
 */
public final class PlantedEmailType {

    private PlantedEmailType() {}

    public static String planted() {
        return "architecture fixture";
    }
}
