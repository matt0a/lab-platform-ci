package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.ProfileFilesWithoutDotEnv;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Marker;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Case B of Amendment 14, correction 2: a YAML document loaded by a second application. In a CHILD JVM,
 * {@code SecondApplicationYamlProbe} starts a first application (which initialises logging with the configuration
 * under test, the root at DEBUG) and, while it is alive, a second one that loads a synthetic YAML file. Spring Framework
 * 7.0.10's {@code YamlProcessor} writes the whole document at DEBUG on {@code OriginTrackedYamlLoader}'s logger, and
 * Spring Boot's start-up suppression does not cover that second start.
 *
 * <ul>
 *   <li><b>The unprotected control</b> ({@code logback-unprotected-control.xml}): a line on
 *       {@code org.springframework.boot.env.OriginTrackedYamlLoader}, at DEBUG, holds {@code Merging document (no
 *       matchers set)} and the marker. So the second start really loads YAML with logging live and prints it.
 *   <li><b>The lifted case</b> ({@code logback-dev-debug.xml}): the document WAS loaded (the probe says so, without the
 *       value), the lift works (a DEBUG line on an invented library logger) and says so; no line holds
 *       {@code Merging document} or {@code Loading from YAML}, and none holds the marker ({@code org.springframework.boot
 *       .env} is on the deny-list).
 * </ul>
 *
 * What it proves: a JVM holding two applications under a lift does not print a YAML document through Spring Boot's
 * loader. It does not show that this application's own lifted start reaches that path; it does not (fact 6 of the
 * correction). No failure message holds a child's whole output.
 */
class SecondApplicationYamlIT {

    static final String PROBE = "gy.gov.moh.nphrl.labplatformtest.yaml.SecondApplicationYamlProbe";

    /** What a failure may show of a child's standard error: its last lines without the document's value. */
    static final List<Marker> HIDDEN = List.of(SyntheticMarkers.YAML_DOCUMENT);

    @Test
    void aLiftedJvmWithTwoApplicationsPrintsNoYamlDocument(@TempDir Path directory) throws Exception {
        ChildJvm.Run lifted = probe(directory.resolve("lifted"), "classpath:logback-dev-debug.xml");
        String all = lifted.all();

        assertThat(lifted.exitCode())
                .as("exit code; %s", ChildJvm.tail(lifted.stderr(), 25, HIDDEN))
                .isZero();
        MarkerAssertions.holds(lifted.stdout(), SyntheticMarkers.YAML_PROBE_LOADED);
        MarkerAssertions.holds(lifted.stdout(), SyntheticMarkers.YAML_PROBE_DONE);
        assertThat(lifted.stderr().contains(DevDebugLift.LIFTED))
                .as("the lift's status WARN on standard error")
                .isTrue();
        MarkerAssertions.holds(all, SyntheticMarkers.YAML_PROBE_LIFT);
        assertThat(ChildJvm.linesWith(all, "Merging document"))
                .as("YamlProcessor's document line")
                .isEmpty();
        assertThat(ChildJvm.linesWith(all, "Loading from YAML"))
                .as("YamlProcessor's loading line")
                .isEmpty();
        MarkerAssertions.lacks(all, SyntheticMarkers.YAML_DOCUMENT);
    }

    /** The control of case B: without the protection, the second start prints the whole document at DEBUG. */
    @Test
    void theUnprotectedControlPrintsTheYamlDocument(@TempDir Path directory) throws Exception {
        ChildJvm.Run control = probe(directory.resolve("control"), "classpath:logback-unprotected-control.xml");
        String all = control.all();

        assertThat(control.exitCode())
                .as("exit code; %s", ChildJvm.tail(control.stderr(), 25, HIDDEN))
                .isZero();
        MarkerAssertions.holds(control.stdout(), SyntheticMarkers.YAML_PROBE_LOADED);
        MarkerAssertions.holds(control.stdout(), SyntheticMarkers.YAML_PROBE_DONE);
        MarkerAssertions.holds(all, SyntheticMarkers.YAML_DOCUMENT);
        List<String> documentLines = MarkerAssertions.linesWith(all, SyntheticMarkers.YAML_DOCUMENT).stream()
                .filter(line -> line.contains("Merging document (no matchers set)"))
                .filter(line -> line.contains(" org.springframework.boot.env.OriginTrackedYamlLoader "))
                .toList();
        assertThat(documentLines)
                .as("the loader's document line with the marker")
                .isNotEmpty()
                .allSatisfy(line -> assertThat(line).startsWith("DEBUG "));
    }

    /** Runs the probe with the first application's arguments: no configuration files, no Compose, the root at DEBUG. */
    private static ChildJvm.Run probe(Path directory, String loggingConfig) throws Exception {
        Files.createDirectories(directory);
        // DotEnvStandInScanTest's rule: the configuration name is joined alone, in an add(...) of the argument list.
        List<String> arguments = new ArrayList<>();
        arguments.add("--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES);
        arguments.addAll(List.of(
                // No configuration file is loaded, so application.yaml's "compose: enabled: false" is not either.
                "--spring.docker.compose.enabled=false", "--logging.level.root=DEBUG"));
        return ChildJvm.run(
                directory,
                ChildJvm.classPath(entry -> false),
                List.of("-Dlogging.config=" + loggingConfig),
                Map.of(),
                PROBE,
                arguments);
    }
}
