package gy.gov.moh.nphrl.labplatform.jobs;

/**
 * Test-only fixture for {@code PortabilityArchitectureTest} (plan M2.4): a public type in the jobs module's base package
 * that is not part of the port, so the rule "other modules use only {@link JobQueue} and {@link JobHandler}" is proved
 * to catch more than {@code internal} types. Never called.
 */
public final class PlantedJobsType {

    private PlantedJobsType() {}

    public static String planted() {
        return "architecture fixture";
    }
}
