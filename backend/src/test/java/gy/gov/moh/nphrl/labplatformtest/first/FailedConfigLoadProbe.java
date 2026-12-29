package gy.gov.moh.nphrl.labplatformtest.first;

import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerBoundary;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Marker;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;

/**
 * A child JVM's main class for {@code FirstConfigurationIT} (main-application plan, Amendment 22, step M2.6l): a
 * failure of the configuration-load interval that no failure analyzer handles (fact 10). A bare
 * {@code SpringApplication} is given a configuration name holding {@code *}, which Spring Boot refuses in
 * {@code StandardConfigDataLocationResolver}'s constructor with an {@code IllegalStateException} whose message quotes
 * the name. That happens before logging is initialised, so Spring Boot's "Application run failed" line and the chain
 * below it are printed through the first configuration of the process (or, in the control, through logback's
 * {@code BasicConfigurator}).
 *
 * <p>Its one argument chooses the name ({@link #name}): {@value #PLAIN} (the plain marker
 * {@link SyntheticMarkers#FIRST_LOAD_NAME_NOTE} and {@code *}) or {@value #IDENTIFIER} (a patient code and {@code *}).
 * The name is composed here, not passed on the command line: a
 * plain or identifier-shaped marker never goes on a child's command line (check 4). The name loads no file: the start
 * fails before any location is resolved ({@code DotEnvStandInScanTest} allows this file's configuration literal, with
 * that reason). The expected failure is caught and never printed by the probe; it prints only
 * {@link SyntheticMarkers#FIRST_LOAD_DONE}.
 */
@MarkerBoundary
public final class FailedConfigLoadProbe {

    public static final String PLAIN = "plain";

    public static final String IDENTIFIER = "identifier";

    /** The configuration-name argument's fixed key; the marker follows it. */
    static final String CONFIG_NAME = "--spring.config.name=";

    private FailedConfigLoadProbe() {}

    /**
     * The configuration name of {@code kind}: a marker and {@code *}, composed (the registry holds single literals and
     * sentences only, its check 2). {@code FirstConfigurationIT} searches for the same expression.
     */
    public static Marker name(String kind) {
        if (PLAIN.equals(kind)) {
            return SyntheticMarkers.compose(SyntheticMarkers.FIRST_LOAD_NAME_NOTE, "*");
        }
        if (IDENTIFIER.equals(kind)) {
            return SyntheticMarkers.compose(SyntheticMarkers.IdentifierShaped.PATIENT, "*");
        }
        throw new IllegalArgumentException("a kind is " + PLAIN + " or " + IDENTIFIER);
    }

    public static void main(String[] arguments) {
        if (arguments.length != 1) {
            throw new IllegalArgumentException("one argument: " + PLAIN + " | " + IDENTIFIER);
        }
        startAndFail(arguments[0]);
        System.out.println(SyntheticMarkers.FIRST_LOAD_DONE.boundaryText());
    }

    /**
     * A bare start given the configuration name of {@code kind}, which fails while its configuration loads; the failure
     * is caught and never printed here. Also the second live application of {@code FirstConfigurationLifecycleIT}
     * (step M2.6o), so that the one call that gives a marker to {@code run} stays in this file.
     */
    public static void startAndFail(String kind) {
        Marker argument = SyntheticMarkers.compose(CONFIG_NAME, name(kind));

        SpringApplication application = new SpringApplication(Bare.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);
        try {
            application.run(argument.boundaryText(), "--spring.docker.compose.enabled=false");
            throw new AssertionError("the start was expected to fail on the configuration name");
        } catch (RuntimeException expected) {
            // An IllegalStateException today (fact 10), whatever wraps it: reported by Spring Boot itself ("Application
            // run failed"); the probe never prints it, so the JVM never prints it raw either.
        }
    }

    /**
     * No beans and no auto-configuration. Deliberately not annotated as a configuration, so that the component scan of
     * the application's own test contexts never picks it up.
     */
    static class Bare {}
}
