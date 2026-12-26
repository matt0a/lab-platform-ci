package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.ProfileFilesWithoutDotEnv;
import gy.gov.moh.nphrl.labplatform.shared.logging.LibraryDebugLiftProbe.Denied;
import gy.gov.moh.nphrl.labplatform.shared.logging.LibraryDebugLiftProbe.JulProbe;
import gy.gov.moh.nphrl.labplatform.shared.logging.LibraryDebugLiftProbe.Liftable;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Marker;
import java.net.URL;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The developer's lift (plan M2.6f, Amendment 14, D191) in CHILD JVMs, so that each start has a logging system of its
 * own: the test class path, a small heap, a bare Spring Boot start ({@link LibraryDebugLiftProbe}) whose output this
 * test reads. Every logger is at TRACE (the root), and the pinned and named loggers are raised by name.
 *
 * <ul>
 *   <li><b>Lifted</b> ({@code -Dlogging.config=classpath:logback-dev-debug.xml}, the marker on the class path): a DEBUG
 *       line of {@code org.hibernate.SQL}, of {@code FilterChainProxy} and of an invented library logger is printed; a
 *       TRACE line of each is not; a DEBUG line on each deny-list category is not; (Amendment 14, correction 1) no record
 *       logged through {@code java.util.logging}, at FINE or FINER, on Tomcat's loggers, an invented library's,
 *       {@code angus.activation}, {@code org.aspectj.weaver}, {@code org.jcp.xml.dsig.internal.dom} or
 *       {@code sun.net.www.protocol.http.HttpURLConnection}; a DEBUG line with
 *       a patient code and an accession number prints the replacement texts; a DEBUG line with an identifier-bearing
 *       throwable prints {@code [message withheld}; a DEBUG line shaped like {@code JdbcTemplate}'s SQL-warning line
 *       prints the replacements and DOES print its free-text marker (the accepted exposure, asserted so that it is a
 *       known fact); the status WARN is on standard error.
 *   <li><b>Ordinary</b> (no {@code logging.config}): no library DEBUG line with every logger at TRACE; the
 *       application's own DEBUG line is printed (Amendment 13 unchanged).
 *   <li><b>Unprotected control</b> (M2.6e's {@code logback-unprotected-control.xml}): every {@code java.util.logging}
 *       record is printed, and a FINER one on a line at DEBUG (the bridge's mapping, as a test).
 *   <li><b>Elsewhere</b> (added at the writing of the step, from Amendment 14's "What this does not prove"): the lifting
 *       file named by {@code logging.config=file:...}, on a class path WITHOUT the test classes, so no marker: the start
 *       stops, and the status ERROR is printed. An external configuration file alone cannot lift. (Correction 5, B2:
 *       Spring Boot reports the configuration error and the application's {@code Starting} line is never written.)
 * </ul>
 *
 * <p><b>Failure messages</b> (Amendment 14, correction 1): no assertion puts a child's whole output into a report. Each
 * asserts a boolean with a description, or a short list of the offending lines; an unexpected exit code shows only the
 * last lines of standard error that hold none of the probe's identifiers.
 *
 * <p><b>Markers</b> (Amendment 14, correction 2): every marker is a {@link SyntheticMarkers} constant, searched for
 * through {@link MarkerAssertions} (which checks it against the scrubber at that moment, and, in the unprotected
 * control, that the scrubber would leave it on the line it was found on); fixed wordings are searched for as text.
 */
class LibraryDebugLiftIT {

    static final String WARN = DevDebugLift.LIFTED;

    /** What a failure may show of a child's standard error: its last lines without an identifier. */
    private static final List<Marker> HIDDEN_IN_REPORTS = List.of(SyntheticMarkers.LIFT_HIDDEN_VALUES);

    @Test
    void aLiftedStartPrintsLibraryDebugLinesAndNothingElseOfWhatIsRefused(@TempDir Path directory) throws Exception {
        ChildJvm.Run run = probe(directory, List.of("-Dlogging.config=classpath:logback-dev-debug.xml"));
        String all = run.all();

        assertThat(run.exitCode())
                .as("exit code; %s", ChildJvm.tail(run.stderr(), 25, HIDDEN_IN_REPORTS))
                .isZero();
        MarkerAssertions.holds(run.stdout(), SyntheticMarkers.LIFT_PROBE_DONE);
        for (Liftable liftable : LibraryDebugLiftProbe.LIFTABLE) {
            MarkerAssertions.holds(all, liftable.debug());
            MarkerAssertions.lacks(all, liftable.trace());
        }
        for (Denied denied : LibraryDebugLiftProbe.DENIED) {
            MarkerAssertions.lacks(all, denied.debug());
        }
        // Amendment 14, correction 1: nothing below INFO passes from the java.util.logging route under a lift, whatever
        // the logger's name (Tomcat's, an invented library's, Angus's, AspectJ's, the JDK's), at FINE or at FINER. That
        // the same records are really written when the protection is taken away is shown by
        // theUnprotectedControlPrintsEveryJavaUtilLoggingRecord; that the child IS lifted, by the SLF4J DEBUG lines
        // above.
        for (JulProbe probe : LibraryDebugLiftProbe.JUL_PROBES) {
            MarkerAssertions.lacks(all, probe.marker());
        }
        assertThat(MarkerAssertions.linesWith(all, SyntheticMarkers.LIFT_IDENTIFIERS))
                .singleElement()
                .asString()
                .contains("record " + IdentifierScrubber.PATIENT_CODE + " in sample "
                        + IdentifierScrubber.ACCESSION_NUMBER);
        MarkerAssertions.holdsReplaced(all, SyntheticMarkers.IdentifierShaped.PATIENT);
        MarkerAssertions.holdsReplaced(all, SyntheticMarkers.IdentifierShaped.ACCESSION);
        MarkerAssertions.holds(all, SyntheticMarkers.LIFT_THROWABLE);
        holds(all, "[message withheld", "the throwable's message withheld");
        MarkerAssertions.lacks(all, SyntheticMarkers.LIFT_HIDDEN_VALUES);
        // The SQL-warning line is the one line with the free text, and it holds the scrubbed identifiers.
        assertThat(ChildJvm.linesWith(all, "SQLWarning ignored"))
                .as("the accepted exposure: a library's own DEBUG text keeps its free text")
                .hasSize(1)
                .isEqualTo(MarkerAssertions.linesWith(all, SyntheticMarkers.LIFT_EXPOSED));
        MarkerAssertions.holdsReplaced(all, SyntheticMarkers.LIFT_EXPOSED_VALUES);
        holds(run.stderr(), WARN, "the status WARN on standard error");
    }

    @Test
    void anOrdinaryStartPrintsNoLibraryDebugLine(@TempDir Path directory) throws Exception {
        ChildJvm.Run run = probe(directory, List.of());
        String all = run.all();

        assertThat(run.exitCode())
                .as("exit code; %s", ChildJvm.tail(run.stderr(), 25, HIDDEN_IN_REPORTS))
                .isZero();
        MarkerAssertions.holds(all, SyntheticMarkers.LIFT_APPLICATION_DEBUG);
        for (Liftable liftable : LibraryDebugLiftProbe.LIFTABLE) {
            MarkerAssertions.lacks(all, liftable.debug());
            MarkerAssertions.lacks(all, liftable.trace());
        }
        MarkerAssertions.lacks(all, SyntheticMarkers.LIFT_IDENTIFIERS);
        lacks(all, "SQLWarning ignored", "the SQL-warning line");
        for (JulProbe probe : LibraryDebugLiftProbe.JUL_PROBES) {
            MarkerAssertions.lacks(all, probe.marker());
        }
        for (Denied denied : LibraryDebugLiftProbe.DENIED) {
            MarkerAssertions.lacks(all, denied.debug());
        }
        lacks(all, WARN, "the lift's status WARN");
    }

    /**
     * The positive control of the route rule and of the bridge's mapping (Amendment 14, correction 1), under M2.6e's
     * unprotected configuration ({@code logback-unprotected-control.xml}: no floor, no redacting appender): every record
     * the probe logs through {@code java.util.logging} IS printed, and the FINER record on the invented logger is on a
     * line at DEBUG. If that last check ever fails, {@code jul-to-slf4j} maps FINER differently: read
     * {@code SLF4JBridgeHandler}'s thresholds again, and correction 1's reasons with them.
     */
    @Test
    void theUnprotectedControlPrintsEveryJavaUtilLoggingRecord(@TempDir Path directory) throws Exception {
        ChildJvm.Run run = probe(directory, List.of("-Dlogging.config=classpath:logback-unprotected-control.xml"));
        String all = run.all();

        assertThat(run.exitCode())
                .as("exit code; %s", ChildJvm.tail(run.stderr(), 25, HIDDEN_IN_REPORTS))
                .isZero();
        MarkerAssertions.holds(run.stdout(), SyntheticMarkers.LIFT_PROBE_DONE);
        for (JulProbe probe : LibraryDebugLiftProbe.JUL_PROBES) {
            MarkerAssertions.holds(all, probe.marker());
        }
        // The control configuration's pattern starts each line with the level ("%-5level [%thread] %logger - %msg").
        assertThat(MarkerAssertions.linesWith(all, LibraryDebugLiftProbe.MAPPING_MARKER))
                .as("the FINER record of %s, printed on a line at DEBUG", LibraryDebugLiftProbe.JUL_TRACER)
                .singleElement()
                .asString()
                .startsWith("DEBUG ");
    }

    @Test
    void theLiftingFileWithoutTheMarkerStopsTheStart(@TempDir Path directory) throws Exception {
        URL file = LibraryDebugLiftIT.class.getClassLoader().getResource("logback-dev-debug.xml");
        assertThat(file).as("logback-dev-debug.xml in the test resources").isNotNull();
        String withoutTestClasses = ChildJvm.classPath(ChildJvm::isTestClasses);
        assertThat(withoutTestClasses.contains("test-classes"))
                .as("the class path without the test classes")
                .isFalse();

        // DotEnvStandInScanTest's rule: the configuration name is joined alone, in an add(...) of the argument list.
        List<String> arguments = new ArrayList<>();
        arguments.add("--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES);
        arguments.add("--spring.docker.compose.enabled=false");
        ChildJvm.Run run = ChildJvm.run(
                directory,
                withoutTestClasses,
                List.of("-Dlogging.config=" + file),
                Map.of(),
                "gy.gov.moh.nphrl.labplatform.LabPlatformApplication",
                arguments);
        String all = run.all();

        assertThat(run.exitCode())
                .as("the start stopped; %s", ChildJvm.tail(run.stderr(), 25, HIDDEN_IN_REPORTS))
                .isNotZero();
        holds(all, DevDebugLift.NO_LIFT_IN_THIS_BUILD, "the status ERROR's text");
        lacks(all, WARN, "the lift's status WARN");
        // Amendment 13, correction 5, B2: it stopped BECAUSE of the logging configuration. This child has no
        // configuration files and no database, so it would stop later anyway, and with a status WARN Spring Boot's
        // status listener would still print the text: only these two tell the cases apart. Spring Boot 4.1.2 reports an
        // ERROR in logback's status as "Logback configuration error detected" (LogbackLoggingSystem) and stops before
        // the application's "Starting LabPlatformApplication" line, which it writes once logging is initialised.
        holds(all, "Logback configuration error detected", "the logging system refused the configuration");
        lacks(all, "Starting LabPlatformApplication", "the application's Starting line");
    }

    /** The output holds the fixed wording {@code part}; a failure names what was looked for, never the output. */
    private static void holds(String output, String part, String what) {
        assertThat(output.contains(part))
                .as("%s: the output holds \"%s\"", what, part)
                .isTrue();
    }

    /** No line of the output holds the fixed wording {@code part}; a failure shows only the offending lines. */
    private static void lacks(String output, String part, String what) {
        assertThat(ChildJvm.linesWith(output, part))
                .as("%s: lines that hold \"%s\"", what, part)
                .isEmpty();
    }

    /** Runs the probe with every logger at TRACE and the named loggers raised, plus {@code jvmOptions}. */
    private static ChildJvm.Run probe(Path directory, List<String> jvmOptions) throws Exception {
        // DotEnvStandInScanTest's rule: the configuration name is joined alone, in an add(...) of the argument list.
        List<String> arguments = new ArrayList<>();
        arguments.add("--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES);
        arguments.addAll(List.of(
                // No configuration file is loaded, so application.yaml's "compose: enabled: false" is not either.
                "--spring.docker.compose.enabled=false",
                "--logging.level.root=TRACE",
                // Pinned at INFO by the configuration: an explicit level overrides the pin.
                "--logging.level.org.springframework.security.web.FilterChainProxy=TRACE",
                "--logging.level.org.springframework.web.servlet.mvc.method.annotation"
                        + ".HttpEntityMethodProcessor=TRACE"));
        return ChildJvm.run(
                directory,
                ChildJvm.classPath(entry -> false),
                jvmOptions,
                Map.of(),
                LibraryDebugLiftProbe.class.getName(),
                arguments);
    }
}
