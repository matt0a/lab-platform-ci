package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.shared.logging.SeamedFirstConfigurator.CountingConsoleAppender;
import gy.gov.moh.nphrl.labplatform.shared.logging.SeamedFirstConfigurator.CountingRedactingAppender;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Marker;
import gy.gov.moh.nphrl.labplatformtest.first.FailedConfigLoadProbe;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Hand-over, and a first configuration that cannot be built, in processes (main-application plan, Amendment 22, step
 * M2.6n). Each case runs {@link FirstConfigurationLifecycleProbe} in a CHILD JVM whose first configuration is built at
 * its first SLF4J use by {@link SeamedFirstConfigurator}: the product's construction with a seam of the test's. Its
 * service file is written into a temporary folder that only that child's class path holds, so the test class path and
 * the jar are unchanged ({@code ConfiguratorProvidersTest}, {@code FirstConfigurationPackagedIT}). What this route does
 * not show: that the product's own provider is picked up from its service file (steps M2.6l and M2.6m show that).
 *
 * <ul>
 *   <li><b>Successful replacement</b>, change (c): after a bare start, every component of the first configuration is
 *       (i) stopped, (ii) off every active route (no logger holds the old appenders; the turbo filter list does not hold
 *       the old floor; the life-cycle manager holds none of them; the conversion registry is not the old one), and (iii)
 *       nothing is delivered to the old appenders afterwards (their counts of {@code doAppend} calls are unchanged, and
 *       no "Attempted to append to non started appender" warning names them). The chain is Spring Boot's. As a known
 *       fact, not a requirement: the old CONSOLE is still the origin of three statuses (fact 14).
 *   <li><b>Failed replacement</b>: {@code logging.config} names a file that gives the encoder a pattern. (i) to (iii)
 *       hold from the moment the refused start returned; as a known fact, Spring Boot's {@code cleanUp} ran, so no
 *       status names the old CONSOLE any more; standard error holds Spring Boot's fixed texts; no marker anywhere.
 *   <li><b>A first configuration that cannot be built</b>, at once and after 1,000 ms (change (b)): the status
 *       printer's one ERROR of fixed words on standard output; Spring Boot's two fixed texts with it on standard error;
 *       the start refused; no marker in any stream, the {@code java.util.logging} record's included. Delayed: no
 *       reprint by {@code SystemStatusListener} (the 300 ms limit, fact 3), asserted as a known fact.
 *   <li><b>A second live application</b> (step M2.6o, fact 6), on the product's own first configuration (no test
 *       configurator): while a first application runs, a second whose configuration load fails with fact 10's name. Its
 *       failure line goes through the first application's configuration (the console pattern, the class name,
 *       {@code [message withheld]}, no marker), and the first application's components are the same objects, still
 *       started. As a known fact of Spring Boot: the failed start's {@code cleanUp} marked the shared context
 *       uninitialised.
 *   <li><b>The logging shutdown</b> (step M2.6o, fact 12): after Spring Boot's shutdown handler, a line holding a marker
 *       (through SLF4J on two loggers and through {@code java.util.logging}) is written to no stream. The probe's own
 *       line before the shutdown proves that the stream is captured, not "some output".
 * </ul>
 *
 * <p>The devtools restart (fact 7) is shown by reading only, in the design note (section 7.7): it needs the full
 * application and a restart trigger.
 */
class FirstConfigurationLifecycleIT {

    /** Everything the probe logs or records with a marker: none may be printed. */
    private static final List<Marker> MARKERS = List.of(
            SyntheticMarkers.LIFECYCLE_VALUES,
            SyntheticMarkers.LIFECYCLE_JUL_NOTE,
            SyntheticMarkers.FIRST_CONFIG_STATUS,
            SyntheticMarkers.FIRST_CONFIG_STATUS_CAUSE,
            SyntheticMarkers.FIRST_CONFIG_THROWABLE,
            SyntheticMarkers.LIFECYCLE_SHUTDOWN_NOTE);

    private static final List<String> COMPONENTS =
            List.of("floor", "redacting", "console", "encoder", "layout", "threshold");

    /** The counting subclasses override {@code doAppend} and nothing else: what they count is the product's route. */
    @Test
    void theCountingAppendersOverrideDoAppendOnly() {
        for (Class<?> counting : List.of(CountingRedactingAppender.class, CountingConsoleAppender.class)) {
            assertThat(Arrays.stream(counting.getDeclaredMethods())
                            .filter(method -> !method.isSynthetic())
                            .map(Method::getName))
                    .as(counting.getSimpleName())
                    .containsExactly("doAppend");
            assertThat(Arrays.stream(counting.getDeclaredFields())
                            .filter(field -> !Modifier.isStatic(field.getModifiers()))
                            .map(field -> field.getName()))
                    .containsExactly("calls");
        }
    }

    // ==== Hand-over ====

    @Test
    void aSuccessfulReplacementStopsTheFirstConfigurationAndTakesItOffEveryRoute(@TempDir Path directory)
            throws Exception {
        ChildJvm.Run run =
                probe(directory, SeamedFirstConfigurator.COUNTING, FirstConfigurationLifecycleProbe.REPLACEMENT);
        Properties facts = facts(directory);

        assertThat(facts.getProperty("start.refused")).isEqualTo("false");
        assertHandedOver(facts);
        assertThat(facts.getProperty("chain.rootAppenders"))
                .as("the chain is Spring Boot's")
                .isEqualTo("[" + RedactingAppender.class.getName() + ":REDACTING]");
        assertThat(facts.getProperty("chain.oldOnRoot")).isEqualTo("false");
        // The capture of the output after the hand-over (second reading, finding 5): the probe's own line, printed by
        // Spring Boot's chain in the console pattern, with its exception's message withheld.
        String output = ANSI.matcher(run.all()).replaceAll("");
        assertThat(output.lines().anyMatch(line -> AFTER_HAND_OVER.matcher(line).matches()))
                .as("the probe's own line after the hand-over, in the console pattern")
                .isTrue();
        assertThat(output.lines()
                        .anyMatch(line -> line.contains(IllegalStateException.class.getName())
                                && line.contains("[message withheld]")))
                .as("its exception's message withheld")
                .isTrue();
        // A known fact of logback (fact 14), not a requirement: the three INFO statuses of ConsoleAppender.start.
        assertThat(facts.getProperty("statusesOfTheOldConsole")).isEqualTo("3");
        lacksEveryMarker(run);
    }

    @Test
    void aRefusedReplacementLeavesTheFirstConfigurationStoppedAndOffEveryRoute(@TempDir Path directory)
            throws Exception {
        ChildJvm.Run run =
                probe(directory, SeamedFirstConfigurator.COUNTING, FirstConfigurationLifecycleProbe.FAILED_REPLACEMENT);
        Properties facts = facts(directory);

        assertThat(facts.getProperty("start.refused")).isEqualTo("true");
        assertHandedOver(facts);
        // A known fact: Spring Boot's cleanUp ran on the failed start (LoggingApplicationListener, lines 271 to 273;
        // LogbackLoggingSystem, line 333), so no status names the old CONSOLE any more.
        assertThat(facts.getProperty("statusesOfTheOldConsole")).isEqualTo("0");
        assertThat(run.stderr())
                .contains("Logging system failed to initialize using configuration from")
                .contains(ScrubbingEncoder.PATTERN_REFUSED);
        lacksEveryMarker(run);
    }

    /**
     * (i) to (iii), each asserted softly, so that a failure reports every one that is red (a planted fault shows which
     * of them it turns red, and which it leaves green).
     */
    private static void assertHandedOver(Properties facts) {
        SoftAssertions softly = new SoftAssertions();
        softly.assertThat(Long.parseLong(facts.getProperty("before.calls.redacting")))
                .as("not vacuous: the old REDACTING counted the line before the start")
                .isPositive();
        softly.assertThat(Long.parseLong(facts.getProperty("before.calls.console")))
                .as("not vacuous: the old CONSOLE counted the line before the start")
                .isPositive();
        for (String component : COMPONENTS) {
            softly.assertThat(facts.getProperty("before.started." + component))
                    .as("not vacuous: %s was started before the start", component)
                    .isEqualTo("true");
            softly.assertThat(facts.getProperty("stopped." + component))
                    .as("(i) %s stopped", component)
                    .isEqualTo("true");
        }
        softly.assertThat(facts.getProperty("route.loggers"))
                .as("(ii) a logger holds an old appender")
                .isEqualTo("false");
        softly.assertThat(facts.getProperty("route.turboFilters"))
                .as("(ii) the old floor")
                .isEqualTo("false");
        softly.assertThat(facts.getProperty("route.lifeCycleManager"))
                .as("(ii) registrations")
                .isEqualTo("false");
        softly.assertThat(facts.getProperty("route.registry"))
                .as("(ii) the old registry")
                .isEqualTo("false");
        softly.assertThat(facts.getProperty("delivered.redacting"))
                .as("(iii) calls to the old REDACTING")
                .isEqualTo("0");
        softly.assertThat(facts.getProperty("delivered.console"))
                .as("(iii) calls to the old CONSOLE")
                .isEqualTo("0");
        softly.assertThat(facts.getProperty("nonStartedWarnings"))
                .as("(iii) \"%s\" naming an old appender", FirstConfigurationLifecycleProbe.NON_STARTED_WARNING)
                .isEqualTo("0");
        softly.assertAll();
    }

    // ==== A first configuration that cannot be built ====

    @ParameterizedTest
    @ValueSource(
            strings = {
                FirstConfigurationLifecycleProbe.CANNOT_BE_BUILT,
                FirstConfigurationLifecycleProbe.CANNOT_BE_BUILT_DELAYED
            })
    void aFirstConfigurationThatCannotBeBuiltRefusesTheStartAndPrintsNoMarker(String mode, @TempDir Path directory)
            throws Exception {
        ChildJvm.Run run = probe(directory, SeamedFirstConfigurator.FAILING, mode);

        assertThat(run.stdout())
                .as("the status printer's one ERROR, on standard output (the wording ENVIRONMENT.md quotes)")
                .contains("The first logging configuration could not be built (");
        assertThat(run.stderr())
                .contains("Logging system failed to initialize using configuration from")
                .contains("Logback configuration error detected")
                .contains(FirstLoggingConfigurator.FAILED);
        lacksEveryMarker(run);
        if (mode.equals(FirstConfigurationLifecycleProbe.CANNOT_BE_BUILT_DELAYED)) {
            // A known fact of the 300 ms limit (fact 3): no reprint by SystemStatusListener ("|-ERROR in …").
            assertThat(run.stderr()
                            .lines()
                            .anyMatch(
                                    line -> line.contains("|-ERROR") && line.contains(FirstLoggingConfigurator.FAILED)))
                    .as("SystemStatusListener's reprint of the ERROR on standard error")
                    .isFalse();
        }
    }

    // ==== A second live application (step M2.6o) ====

    @ParameterizedTest
    @ValueSource(strings = {FailedConfigLoadProbe.PLAIN, FailedConfigLoadProbe.IDENTIFIER})
    void aSecondApplicationsFailedLoadGoesThroughTheFirstsConfigurationAndLeavesItUnchanged(
            String kind, @TempDir Path directory) throws Exception {
        ChildJvm.Run run = probe(directory, null, FirstConfigurationLifecycleProbe.SECOND_APPLICATION, kind);
        Properties facts = facts(directory);
        String output = ANSI.matcher(run.all()).replaceAll("");

        MarkerAssertions.lacks(output, FailedConfigLoadProbe.name(kind));
        assertThat(output.lines().anyMatch(line -> FAILED_RUN.matcher(line).matches()))
                .as("the second application's \"Application run failed\" in the console pattern's shape")
                .isTrue();
        assertThat(output.lines()
                        .anyMatch(line -> line.contains(IllegalStateException.class.getName())
                                // The wording ENVIRONMENT.md quotes, written out, not read from the code.
                                && line.contains("[message withheld]")))
                .as("a line with the exception's class name and the withheld message")
                .isTrue();
        assertThat(facts.getProperty("first.started"))
                .as("not vacuous: the first application's chain")
                .isEqualTo("true");
        assertThat(facts.getProperty("first.marked"))
                .as("not vacuous: logging initialised")
                .isEqualTo("true");
        assertThat(facts.getProperty("first.sameObjects"))
                .as("the first application's components")
                .isEqualTo("true");
        assertThat(facts.getProperty("first.stillStarted")).isEqualTo("true");
        // A known fact of Spring Boot (fact 6), unchanged here: the failed start's cleanUp marked the shared context
        // uninitialised for the first application too.
        assertThat(facts.getProperty("first.markedAfter")).isEqualTo("false");
    }

    // ==== The logging shutdown (step M2.6o) ====

    @Test
    void afterTheLoggingShutdownALineIsWrittenToNoStream(@TempDir Path directory) throws Exception {
        ChildJvm.Run run = probe(directory, null, FirstConfigurationLifecycleProbe.SHUTDOWN);
        Properties facts = facts(directory);
        String output = ANSI.matcher(run.all()).replaceAll("");

        // The proof that the stream is captured: the probe's own line before the shutdown, in the console pattern.
        assertThat(output.lines().anyMatch(line -> BEFORE_SHUTDOWN.matcher(line).matches()))
                .as("the probe's own line before the shutdown")
                .isTrue();
        assertThat(facts.getProperty("handler"))
                .as("Spring Boot's shutdown handler")
                .isEqualTo("true");
        MarkerAssertions.lacks(output, SyntheticMarkers.LIFECYCLE_SHUTDOWN_NOTE);
        // Known facts of logback (fact 12): no appender is left, and its warning names the logger only.
        assertThat(facts.getProperty("rootAppendersAfter")).isEqualTo("0");
        assertThat(Long.parseLong(facts.getProperty("noAppenderWarnings"))).isPositive();
        assertThat(facts.getProperty("statusHoldsMarker")).isEqualTo("false");
    }

    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;]*m");

    /** A console-pattern line ending in {@code message} (the shape of {@code FirstConfigurationIT}'s). */
    private static Pattern consoleLine(String level, String message) {
        return Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}(Z|[+-]\\d{2}:\\d{2}) +" + level
                + " \\d+ --- \\[.*\\] \\S+ +: " + Pattern.quote(message));
    }

    private static final Pattern FAILED_RUN = consoleLine("ERROR", "Application run failed");

    private static final Pattern AFTER_HAND_OVER = consoleLine("ERROR", "a line after the hand-over");

    private static final Pattern BEFORE_SHUTDOWN =
            consoleLine("INFO", FirstConfigurationLifecycleProbe.BEFORE_SHUTDOWN);

    // ==== Helpers ====

    /**
     * Runs the probe with {@code mode} for the seamed configurator, on the test class path plus a folder holding only
     * the service file that names {@link SeamedFirstConfigurator}. The probe must end normally (it catches only the
     * refusal it expects) and print its confirmation.
     */
    private static ChildJvm.Run probe(Path directory, String seamMode, String... probeArguments) throws Exception {
        Path child = Files.createDirectories(directory.resolve("child"));
        String classPath = ChildJvm.classPath(entry -> false);
        List<String> options = List.of();
        if (seamMode != null) {
            Path services = Files.createDirectories(directory.resolve("seamed-provider/META-INF/services"));
            Files.writeString(
                    services.resolve("ch.qos.logback.classic.spi.Configurator"),
                    SeamedFirstConfigurator.class.getName() + "\n");
            classPath +=
                    File.pathSeparator + directory.resolve("seamed-provider").toAbsolutePath();
            options = List.of("-D" + SeamedFirstConfigurator.MODE + "=" + seamMode);
        }
        ChildJvm.Run run = ChildJvm.run(
                child,
                classPath,
                options,
                Map.of(),
                FirstConfigurationLifecycleProbe.class.getName(),
                List.of(probeArguments));
        assertThat(run.exitCode())
                .as("exit code of the probe; %s", ChildJvm.tail(run.stderr(), 25, MARKERS))
                .isZero();
        MarkerAssertions.holds(run.stdout(), SyntheticMarkers.LIFECYCLE_DONE);
        return run;
    }

    private static Properties facts(Path directory) throws Exception {
        Path file = directory.resolve("child").resolve(FirstConfigurationLifecycleProbe.FACTS);
        assertThat(file).as("the probe's facts").exists();
        Properties facts = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            facts.load(in);
        }
        return facts;
    }

    private static void lacksEveryMarker(ChildJvm.Run run) {
        for (Marker marker : MARKERS) {
            MarkerAssertions.lacks(run.all(), marker);
        }
    }
}
