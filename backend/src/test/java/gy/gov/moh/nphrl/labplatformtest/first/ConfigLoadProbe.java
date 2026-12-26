package gy.gov.moh.nphrl.labplatformtest.first;

import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerBoundary;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;

/**
 * A child JVM's main class for {@code FirstConfigurationIT}'s cases of the failure analyzers (main-application plan,
 * Amendment 22, steps M2.6q and M2.6r). A bare {@code SpringApplication} started with NO arguments, so Spring Boot reads
 * its configuration as a deployment would: the packaged {@code application.yaml} (no profile, so no {@code .env}
 * import: only {@code application-dev.yaml} and {@code application-demo.yaml} import it), which imports the secrets
 * directory, and an {@code application.yaml} in the working directory ({@code optional:file:./}), which the test may
 * have written there. The test makes that load fail (a malformed file, a refused secrets directory, a property Spring
 * Boot refuses); the failure is caught and never printed by the probe, which prints only
 * {@link SyntheticMarkers#CONFIG_LOAD_DONE}.
 */
@MarkerBoundary
public final class ConfigLoadProbe {

    private ConfigLoadProbe() {}

    public static void main(String[] arguments) {
        SpringApplication application = new SpringApplication(Bare.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);
        try {
            application.run();
            throw new AssertionError("the start was expected to fail while its configuration loads");
        } catch (RuntimeException expected) {
            // Reported by Spring Boot itself (an analyzer's report, or "Application run failed"); never printed here.
        }
        System.out.println(SyntheticMarkers.CONFIG_LOAD_DONE.boundaryText());
    }

    /** No beans and no auto-configuration; deliberately not annotated as a configuration. */
    static class Bare {}
}
