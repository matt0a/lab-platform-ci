package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.ProfileFilesWithoutDotEnv;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Marker;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The deny-list holds against Hibernate's own entity dump (plan M2.6f, Amendment 14): a LIFTED child JVM with the
 * persistence layer and a throwaway PostgreSQL 17 database, {@code org.hibernate} at DEBUG, saves and flushes one
 * test-only entity whose field holds a synthetic marker ({@code gy.gov.moh.nphrl.labplatformtest.dump}). Hibernate
 * 7.4.13's {@code EntityPrinter} writes the state of every entity at flush through {@code org.hibernate.orm.core}, which
 * is on the deny-list: the SQL line of {@code org.hibernate.SQL} is in the output (the lift works) and the marker is
 * not.
 *
 * <p><b>The control in the test itself</b> (Amendment 14, correction 1): the same probe, with the same arguments, once
 * under {@code logback-unprotected-control.xml} (M2.6e's configuration without any protection), where the marker MUST
 * appear. So the marker's absence under the lift is shown against a run in which Hibernate really prints it, not by a
 * planted fault alone. No failure message holds either child's whole output: booleans, or the lines asked about.
 *
 * <p><b>JBoss Logging's JDK provider</b> (Amendment 14, correction 1): the same probe, lifted, with
 * {@code -Dorg.jboss.logging.provider=jdk} and the bind logger at TRACE, prints no bound value; its unprotected control
 * prints it at DEBUG.
 *
 * <p><b>The marker is free text that no other measure touches.</b> The lifted output passes through the
 * {@link ScrubbingEncoder}, which rewrites anything of a patient code's or an accession number's shape. An earlier
 * marker held {@code p-marker}, which is of a patient code's shape, so the scrubber rewrote it and the lifted cases
 * stayed green even with the route rule taken out (M2.6f gate, fault "removed from both"): an absence the scrubber
 * produced by accident. The marker is now a {@link SyntheticMarkers} constant, checked against the scrubber at every
 * use by {@link MarkerAssertions} (Amendment 14, correction 2; the earlier test of its shape here is subsumed by that
 * check), and the lifted cases also look for the line itself (the entity's printed state, Hibernate's bind message)
 * whatever its marker became.
 *
 * <p><b>Case A of Amendment 14, correction 2: Hibernate's settings line.</b> Two OTHER markers go on the child's command
 * line on purpose, one as a system property and one as a program argument. Unprotected, Hibernate's
 * {@code org.hibernate.orm.factory} line {@code HHH90020001} prints both (every system property, {@code sun.java.command}
 * among them); lifted, with that logger on the deny-list, no line holds {@code HHH90020001} or either marker. For this
 * launch only (the probe's start, no application beans, no configuration files, no Docker call from the child), and for
 * the markers as plain text.
 */
@Testcontainers
class HibernateEntityDumpIT {

    @Container
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17")).withCommand("postgres", "-c", "fsync=off");

    /** The probe's own registry constant, never on the child's command line (see the probe). */
    static final Marker MARKER = SyntheticMarkers.DUMP_ENTITY_NOTE;

    /** What a failure may show of a child's standard error: its last lines without the marker. */
    static final List<Marker> HIDDEN = List.of(SyntheticMarkers.DUMP_ENTITY_NOTE);

    static final String PROBE = "gy.gov.moh.nphrl.labplatformtest.dump.HibernateEntityDumpProbe";

    /** How Hibernate 7.4.13's {@code EntityPrinter} opens an entity's printed state. */
    static final String PRINTED_STATE = "DumpProbeRecord{";

    /** The start of Hibernate 7.4.13's bind message ({@code JdbcBindingLogging}). */
    static final String BIND_MESSAGE = "binding parameter (";

    /** Hibernate 7.4.13's id of its settings line ({@code SessionFactoryLogging.instantiatingFactory}). */
    static final String SETTINGS_LINE_ID = "HHH90020001";

    /** The system property of case A, on the child's command line on purpose. */
    static final Marker SETTINGS_PROPERTY =
            SyntheticMarkers.systemPropertyOption("zz.settings.probe", SyntheticMarkers.CommandLine.SYSTEM_PROPERTY);

    /** The program argument of case A, on the child's command line on purpose. */
    static final Marker SETTINGS_ARGUMENT =
            SyntheticMarkers.commandLineArgument("zz.settings.argument", SyntheticMarkers.CommandLine.ARGUMENT);

    @Test
    void aLiftedFlushPrintsTheStatementAndNotTheEntitysState(@TempDir Path directory) throws Exception {
        ChildJvm.Run lifted = probe(directory.resolve("lifted"), "classpath:logback-dev-debug.xml");
        String all = lifted.all();

        assertThat(lifted.exitCode())
                .as("exit code; %s", ChildJvm.tail(lifted.stderr(), 25, HIDDEN))
                .isZero();
        MarkerAssertions.holds(lifted.stdout(), SyntheticMarkers.DUMP_PROBE_DONE);
        assertThat(ChildJvm.linesWith(all, "insert into dump_probe_record"))
                .as("Hibernate's SQL line at DEBUG (the lift works)")
                .isNotEmpty();
        MarkerAssertions.lacks(all, MARKER);
        assertThat(ChildJvm.linesWith(all, PRINTED_STATE))
                .as("lines with the entity's printed state, whatever its marker became")
                .isEmpty();
        assertThat(lifted.stderr().contains(DevDebugLift.LIFTED))
                .as("the lift's status WARN on standard error")
                .isTrue();
    }

    /** The control: without any protection, the same flush prints the entity's state, marker included. */
    @Test
    void theUnprotectedControlPrintsTheEntitysState(@TempDir Path directory) throws Exception {
        ChildJvm.Run control = probe(directory.resolve("control"), "classpath:logback-unprotected-control.xml");

        assertThat(control.exitCode())
                .as("exit code; %s", ChildJvm.tail(control.stderr(), 25, HIDDEN))
                .isZero();
        MarkerAssertions.holds(control.stdout(), SyntheticMarkers.DUMP_PROBE_DONE);
        MarkerAssertions.holds(control.all(), MARKER);
        assertThat(ChildJvm.linesWith(control.all(), PRINTED_STATE).isEmpty())
                .as("the entity's printed state is there to be refused")
                .isFalse();
    }

    // ---- JBoss Logging's java.util.logging provider (Amendment 14, correction 1, fact 6) ----

    /**
     * {@code -Dorg.jboss.logging.provider=jdk} makes JBoss Logging, and so Hibernate, log through
     * {@code java.util.logging} ({@code LoggerProviders.findProvider} reads the property before the class path; its
     * {@code JDKLevel.TRACE} is 400, FINER's number). With {@code org.hibernate.orm.jdbc.bind} raised to TRACE, which
     * overrides the INFO pin, Hibernate's bound values would come back as DEBUG lines on a logger that is not on the
     * deny-list. Under the lift they are refused by their route: the bound marker is ABSENT.
     */
    @Test
    void aLiftedStartWithTheJdkProviderPrintsNoBoundValue(@TempDir Path directory) throws Exception {
        ChildJvm.Run lifted = probe(
                directory.resolve("lifted-jdk-provider"),
                "classpath:logback-dev-debug.xml",
                List.of(JDK_PROVIDER),
                List.of(BIND_AT_TRACE));
        String all = lifted.all();

        assertThat(lifted.exitCode())
                .as("exit code; %s", ChildJvm.tail(lifted.stderr(), 25, HIDDEN))
                .isZero();
        MarkerAssertions.holds(lifted.stdout(), SyntheticMarkers.DUMP_PROBE_DONE);
        assertThat(lifted.stderr().contains(DevDebugLift.LIFTED))
                .as("the lift's status WARN on standard error")
                .isTrue();
        MarkerAssertions.lacks(all, MARKER);
        assertThat(ChildJvm.linesWith(all, BIND_MESSAGE))
                .as("Hibernate's bind lines, whatever their value became")
                .isEmpty();
    }

    /**
     * The control of the JDK-provider case: the same child under the unprotected configuration prints the bind line
     * with the marker, on a line at DEBUG from {@code org.hibernate.orm.jdbc.bind}. DEBUG, not TRACE, is what shows that
     * this start really sends Hibernate's bind line through {@code java.util.logging} (through SLF4J it would be TRACE).
     */
    @Test
    void theUnprotectedControlWithTheJdkProviderPrintsTheBoundValue(@TempDir Path directory) throws Exception {
        ChildJvm.Run control = probe(
                directory.resolve("control-jdk-provider"),
                "classpath:logback-unprotected-control.xml",
                List.of(JDK_PROVIDER),
                List.of(BIND_AT_TRACE));

        assertThat(control.exitCode())
                .as("exit code; %s", ChildJvm.tail(control.stderr(), 25, HIDDEN))
                .isZero();
        MarkerAssertions.holds(control.all(), MARKER);
        List<String> bindLines = MarkerAssertions.linesWith(control.all(), MARKER).stream()
                .filter(line -> line.contains(" org.hibernate.orm.jdbc.bind "))
                .toList();
        assertThat(bindLines.isEmpty())
                .as("the bind line with the marker is printed")
                .isFalse();
        assertThat(bindLines.stream().allMatch(line -> line.startsWith("DEBUG ")))
                .as("the bind line arrives at DEBUG: through java.util.logging")
                .isTrue();
        assertThat(bindLines.stream().allMatch(line -> line.contains(BIND_MESSAGE)))
                .as("the line is Hibernate's bind message")
                .isTrue();
    }

    // ---- Case A of Amendment 14, correction 2: Hibernate's settings line ----

    /**
     * Lifted, with {@code org.hibernate} and the root at DEBUG and the two command-line markers given: no line holds
     * Hibernate's settings line or either marker; the lift works ({@code org.hibernate.SQL}'s insert line) and says so.
     */
    @Test
    void aLiftedStartPrintsNoSettingsLineAndNeitherCommandLineMarker(@TempDir Path directory) throws Exception {
        ChildJvm.Run lifted = settingsProbe(directory.resolve("lifted-settings"), "classpath:logback-dev-debug.xml");
        String all = lifted.all();

        assertThat(lifted.exitCode())
                .as("exit code; %s", ChildJvm.tail(lifted.stderr(), 25, HIDDEN))
                .isZero();
        MarkerAssertions.holds(lifted.stdout(), SyntheticMarkers.DUMP_PROBE_DONE);
        assertThat(lifted.stderr().contains(DevDebugLift.LIFTED))
                .as("the lift's status WARN on standard error")
                .isTrue();
        assertThat(ChildJvm.linesWith(all, "insert into dump_probe_record"))
                .as("Hibernate's SQL line at DEBUG (the lift works)")
                .isNotEmpty();
        assertThat(ChildJvm.linesWith(all, SETTINGS_LINE_ID))
                .as("Hibernate's settings line (org.hibernate.orm.factory, on the deny-list)")
                .isEmpty();
        MarkerAssertions.lacks(all, SyntheticMarkers.CommandLine.SYSTEM_PROPERTY);
        MarkerAssertions.lacks(all, SyntheticMarkers.CommandLine.ARGUMENT);
    }

    /**
     * The control of case A: the same launch, unprotected. ONE log event, Hibernate's settings line at DEBUG on
     * {@code org.hibernate.orm.factory}, holds both markers: the system property as {@code zz.settings.probe=<marker>},
     * and the argument inside {@code sun.java.command}. So this launch really prints system properties and the command
     * line through that line. The event can span several physical lines, because a property's value can hold a line
     * break ({@code line.separator} is one, printed as it is); the event runs from the line that holds
     * {@code HHH90020001} to the next line that starts an event in the control's pattern.
     */
    @Test
    void theUnprotectedControlPrintsBothCommandLineMarkersOnTheSettingsLine(@TempDir Path directory) throws Exception {
        ChildJvm.Run control =
                settingsProbe(directory.resolve("control-settings"), "classpath:logback-unprotected-control.xml");
        String all = control.all();

        assertThat(control.exitCode())
                .as("exit code; %s", ChildJvm.tail(control.stderr(), 25, HIDDEN))
                .isZero();
        MarkerAssertions.holds(control.stdout(), SyntheticMarkers.DUMP_PROBE_DONE);
        MarkerAssertions.holds(all, SyntheticMarkers.CommandLine.SYSTEM_PROPERTY);
        MarkerAssertions.holds(all, SyntheticMarkers.CommandLine.ARGUMENT);
        List<String> settingsEvents = eventsStartingWith(all, SETTINGS_LINE_ID);
        assertThat(settingsEvents).as("Hibernate's settings line, once").hasSize(1);
        String settings = settingsEvents.getFirst();
        assertThat(settings)
                .as("the event is org.hibernate.orm.factory's, at DEBUG")
                .startsWith("DEBUG ")
                .contains(" org.hibernate.orm.factory ");
        assertThat(MarkerAssertions.linesWith(
                        settings,
                        SyntheticMarkers.compose("zz.settings.probe=", SyntheticMarkers.CommandLine.SYSTEM_PROPERTY)))
                .as("the settings line holds the system property")
                .isNotEmpty();
        assertThat(MarkerAssertions.linesWith(
                        settings,
                        SyntheticMarkers.compose("--zz.settings.argument=", SyntheticMarkers.CommandLine.ARGUMENT)))
                .as("the same settings line holds the program argument (sun.java.command)")
                .isNotEmpty();
    }

    /** A line that starts an event in the control's pattern ({@code %-5level [%thread] %logger - %msg}). */
    private static final Pattern EVENT_START = Pattern.compile("^(?:TRACE|DEBUG|INFO|WARN|ERROR)\\s+\\[");

    /**
     * The events of an unprotected child's output whose first line holds {@code id}: each from that line to the line
     * before the next one that starts an event, joined by line breaks.
     */
    private static List<String> eventsStartingWith(String output, String id) {
        List<String> events = new ArrayList<>();
        StringBuilder current = null;
        for (String line : output.lines().toList()) {
            boolean start = EVENT_START.matcher(line).find();
            if (start && current != null) {
                events.add(current.toString());
                current = null;
            }
            if (start && line.contains(id)) {
                current = new StringBuilder(line);
            } else if (current != null) {
                current.append('\n').append(line);
            }
        }
        if (current != null) {
            events.add(current.toString());
        }
        return events;
    }

    /** The probe with the two command-line markers of case A, {@code org.hibernate} and the root at DEBUG. */
    private static ChildJvm.Run settingsProbe(Path directory, String loggingConfig) throws Exception {
        return probe(
                directory,
                loggingConfig,
                List.of(),
                List.of("--logging.level.org.hibernate=DEBUG", "--logging.level.root=DEBUG"),
                List.of(SETTINGS_PROPERTY),
                List.of(SETTINGS_ARGUMENT));
    }

    static final String JDK_PROVIDER = "-Dorg.jboss.logging.provider=jdk";

    static final String BIND_AT_TRACE = "--logging.level.org.hibernate.orm.jdbc.bind=TRACE";

    private static ChildJvm.Run probe(Path directory, String loggingConfig) throws Exception {
        return probe(directory, loggingConfig, List.of(), List.of("--logging.level.org.hibernate=DEBUG"));
    }

    private static ChildJvm.Run probe(
            Path directory, String loggingConfig, List<String> extraJvmOptions, List<String> extraArguments)
            throws Exception {
        return probe(directory, loggingConfig, extraJvmOptions, extraArguments, List.of(), List.of());
    }

    private static ChildJvm.Run probe(
            Path directory,
            String loggingConfig,
            List<String> extraJvmOptions,
            List<String> extraArguments,
            List<Marker> markerOptions,
            List<Marker> markerArguments)
            throws Exception {
        Files.createDirectories(directory);
        // Every argument goes to Spring Boot; the entity's marker is the probe's constant. DotEnvStandInScanTest's
        // rule: the
        // configuration name is joined alone, in an add(...) of the argument list.
        List<String> arguments = new ArrayList<>();
        arguments.add("--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES);
        arguments.addAll(List.of(
                // No configuration file is loaded, so application.yaml's "compose: enabled: false" is not either.
                "--spring.docker.compose.enabled=false",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.jpa.hibernate.ddl-auto=create-drop"));
        arguments.addAll(extraArguments);
        List<String> jvmOptions = new ArrayList<>();
        jvmOptions.add("-Dlogging.config=" + loggingConfig);
        jvmOptions.addAll(extraJvmOptions);
        return ChildJvm.run(
                directory,
                ChildJvm.classPath(entry -> false),
                jvmOptions,
                markerOptions,
                Map.of(),
                PROBE,
                arguments,
                markerArguments);
    }
}
