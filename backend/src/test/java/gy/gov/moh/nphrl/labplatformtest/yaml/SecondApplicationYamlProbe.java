package gy.gov.moh.nphrl.labplatformtest.yaml;

import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerBoundary;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The child JVM's main class for {@code SecondApplicationYamlIT} (case B of Amendment 14, correction 2). It starts a
 * first, minimal {@code SpringApplication} with the arguments it is given (no web server, no auto-configuration, no
 * configuration files, the levels), which initialises logging with the configuration under test. While the first is
 * alive, it starts a second one whose configuration name is the synthetic YAML file
 * {@code zz-yaml-probe.yaml} at the root of the test resources: Spring Boot's start-up suppression of logging
 * applies only to a logging system that is not yet initialised ({@code LogbackLoggingSystem.beforeInitialize}), so the
 * second start loads that YAML file with the first one's logging live. It compares the file's one property, read back
 * from the second application's environment, with {@link SyntheticMarkers#YAML_DOCUMENT} and prints only
 * {@link SyntheticMarkers#YAML_PROBE_LOADED} when they are equal (never the value), then closes both and prints
 * {@link SyntheticMarkers#YAML_PROBE_DONE}. It also writes one DEBUG line on an invented library logger
 * ({@link SyntheticMarkers#YAML_PROBE_LIFT}), which shows a lift at work.
 */
@MarkerBoundary
public final class SecondApplicationYamlProbe {

    /**
     * The second application's configuration name, found under Spring Boot's default location {@code classpath:/}. The
     * file is at the resources' root because Spring Boot 4.1.2 refuses a configuration name holding {@code /}: it joins
     * the name to its default location {@code optional:file:./config/*}{@code /}, and a location with a wildcard must end
     * with {@code *}{@code /} (seen at M2.6g's gate).
     * {@code DotEnvStandInScanTest} allows this one configuration literal in this file: the name is a test resource
     * that holds one synthetic property, and the second application starts no profile.
     */
    static final String SECOND_CONFIGURATION = "--spring.config.name=zz-yaml-probe";

    /** The YAML file's one property. */
    static final String PROPERTY = "zz.yaml.note";

    /** An invented library logger: a DEBUG line on it is printed under a lift and refused without one. */
    static final String INVENTED = "com.example.invented.library.YamlProbe";

    private SecondApplicationYamlProbe() {}

    public static void main(String[] firstArguments) {
        SpringApplication first = new SpringApplication(Bare.class);
        first.setWebApplicationType(WebApplicationType.NONE);
        first.setRegisterShutdownHook(false);
        try (ConfigurableApplicationContext firstContext = first.run(firstArguments)) {
            LoggerFactory.getLogger(INVENTED).debug(SyntheticMarkers.YAML_PROBE_LIFT.boundaryText());
            SpringApplication second = new SpringApplication(Bare.class);
            second.setWebApplicationType(WebApplicationType.NONE);
            second.setRegisterShutdownHook(false);
            try (ConfigurableApplicationContext secondContext =
                    second.run(SECOND_CONFIGURATION, "--spring.docker.compose.enabled=false")) {
                String value = secondContext.getEnvironment().getProperty(PROPERTY);
                if (SyntheticMarkers.matches(SyntheticMarkers.YAML_DOCUMENT, value)) {
                    System.out.println(SyntheticMarkers.YAML_PROBE_LOADED.boundaryText());
                }
            }
        }
        System.out.println(SyntheticMarkers.YAML_PROBE_DONE.boundaryText());
    }

    /**
     * No beans: only Spring Boot's start (environment, logging) runs. Deliberately not annotated as a configuration, so
     * that the component scan of the application's own test contexts never picks it up.
     */
    static class Bare {}
}
