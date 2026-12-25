package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Marker;
import gy.gov.moh.nphrl.labplatformtest.first.ConfigLoadProbe;
import gy.gov.moh.nphrl.labplatformtest.first.FailedConfigLoadProbe;
import gy.gov.moh.nphrl.labplatformtest.first.FirstLineProbe;
import gy.gov.moh.nphrl.labplatformtest.first.JulRouteProbe;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.config.Profiles;

/**
 * The first configuration shown in real processes, the class-folder route (main-application plan, Amendment 22, step
 * M2.6l). Every case runs in CHILD JVMs on the test class path. Each absence has its control in the same case, and the
 * control differs only in service discovery: its class path holds {@link MainOutputCopy}'s copy of the main output,
 * without the first configuration's service descriptor, in place of the main output itself
 * ({@link ChildJvm#classPathWithMainOutput}). Without the descriptor, logback's auto-configuration runs Spring Boot's
 * {@code RootLogLevelConfigurator} and then its own {@code BasicConfigurator}, whose {@code TTLLLayout} prints every
 * message of a chain (fact 2).
 *
 * <ul>
 *   <li><b>The first line</b> ({@link FirstLineProbe}): an ERROR with an exception holding a plain marker and a patient
 *       code, as the process's first SLF4J use, on a library logger and on an application logger.
 *   <li><b>A failed configuration load</b> ({@link FailedConfigLoadProbe}): a configuration name holding a marker and
 *       {@code *}, which no failure analyzer handles (fact 10). This case stays unchanged to the end of the unit.
 *   <li><b>The parent/child boundary</b> (change (g)): a demonstration of the unsupported arrangement, not a protection.
 *   <li><b>{@code java.util.logging}</b> (step M2.6p, change (h), {@link JulRouteProbe}): a record before the first SLF4J
 *       use is printed raw by JUL's own console handler, protected child and control alike (a boundary, asserted as a
 *       known fact); after it, a SEVERE record's thrown message is withheld and an INFO record's patient code replaced,
 *       while the control prints both raw. With a handler of JUL's own in place of its console handler, no bridge is
 *       installed and the record is printed raw (the boundary {@code ENVIRONMENT.md} forbids). Under
 *       {@code LoggingSystem=none} the first configuration stays: SLF4J and JUL lines protected, a library DEBUG line
 *       refused by the floor, and no logger-level pin or {@code logging.level} setting in effect.
 *   <li><b>The failure analyzers</b> (step M2.6q, change (d), {@link ConfigLoadProbe}): a configuration file that cannot
 *       be read as YAML is reported by its kind, line and column, never by its text, in the protected child and in the
 *       control alike (so the analyzer-independent case above carries the discovery proof); a refused secrets
 *       directory is reported with the names of the files found, an identifier-shaped name replaced.
 *   <li><b>The configuration-data analyzer</b> (step M2.6r): a configuration file holding the legacy
 *       {@code spring.profiles}, and one whose document for an inactive profile includes another profile, are each
 *       reported with the property, the location and the origin, through the protected console.
 * </ul>
 *
 * Failure messages never hold a child's whole output: an unexpected exit code shows the last lines of standard error
 * without the case's markers; everything else is a marker search through {@link MarkerAssertions} or a fixed wording.
 */
@MarkerBoundary
class FirstConfigurationIT {

    /** What a failure may show of a child's standard error: its last lines without any of the step's values. */
    private static final List<Marker> HIDDEN = List.of(
            SyntheticMarkers.FIRST_LINE_VALUES,
            SyntheticMarkers.FIRST_LOAD_NAME_NOTE,
            SyntheticMarkers.IdentifierShaped.PATIENT,
            SyntheticMarkers.IdentifierShaped.PATIENT_LOOK_ALIKE,
            SyntheticMarkers.BOUNDARY_VALUES,
            SyntheticMarkers.JUL_BEFORE_NOTE,
            SyntheticMarkers.JUL_AFTER_NOTE,
            SyntheticMarkers.JUL_INFO_VALUES,
            SyntheticMarkers.JUL_CUSTOM_NOTE,
            SyntheticMarkers.NONE_NOTE,
            SyntheticMarkers.NONE_JUL_NOTE,
            SyntheticMarkers.NONE_DEBUG_NOTE,
            SyntheticMarkers.YAML_FAILURE_VALUES);

    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;]*m");

    /** The exception every case's chain starts with. */
    private static final String EXCEPTION = IllegalStateException.class.getName();

    // ==== The first line ====

    @Test
    void theFirstLineOfAProcessIsProtectedAndTheControlShowsItWouldNotBe(@TempDir Path directory) throws Exception {
        // Protected (first, so that a fault in the protection is caught here and not by the control's copy): the first
        // configuration withholds the message and keeps the class name, in the console pattern.
        ChildJvm.Run protectedRun =
                probe(directory.resolve("protected"), null, FirstLineProbe.class, FirstLineProbe.FIRST_LINE);
        String output = plain(protectedRun);
        MarkerAssertions.holds(output, SyntheticMarkers.FIRST_LINE_DONE);
        MarkerAssertions.lacks(output, SyntheticMarkers.FIRST_LINE_VALUES);
        assertLine(output, consolePattern(FirstLineProbe.LIBRARY_MESSAGE), "library, the console pattern");
        assertLine(output, consolePattern(FirstLineProbe.APPLICATION_MESSAGE), "application, the console pattern");
        assertWithheld(output);

        // Control: BasicConfigurator's TTLLLayout prints the chain, marker and patient code raw.
        ChildJvm.Run control = probe(
                directory.resolve("control"),
                copyWithoutDescriptor(directory),
                FirstLineProbe.class,
                FirstLineProbe.FIRST_LINE);
        String controlOutput = plain(control);
        MarkerAssertions.holds(controlOutput, SyntheticMarkers.FIRST_LINE_DONE);
        MarkerAssertions.holds(controlOutput, SyntheticMarkers.FIRST_LINE_VALUES);
        assertLine(controlOutput, ttll(FirstLineProbe.LIBRARY, FirstLineProbe.LIBRARY_MESSAGE), "library, TTLLLayout");
        assertLine(
                controlOutput,
                ttll(FirstLineProbe.APPLICATION, FirstLineProbe.APPLICATION_MESSAGE),
                "application, TTLLLayout");
    }

    // ==== A look-alike value in the first configuration (plan M2.6u, Amendment 25: T5) ====

    /**
     * A patient code with a non-breaking hyphen, logged before Spring Boot's configuration, is written as the
     * placeholder: the first configuration's encoder scrubs it with the scrubber of M2.6t. The child's console is
     * redirected; its encoder writes UTF-8 (plan M2.6v), which holds U+2011. The control, on
     * the copy without the configurator's descriptor, prints the message raw.
     *
     * <p>This case reads the child's output as UTF-8 (second reader of M2-U6, suggestion 4), not as ISO-8859-1 like the
     * others, so U+2011 is read back as itself:
     * <ul>
     *   <li>protected: {@code holdsReplaced} finds the placeholder, and its other half (no line holds the raw value)
     *       can see the value; {@code lacksFragments} adds that no run of six of its characters is left;
     *   <li>control: {@code holds} finds the raw value, which also shows that the child writes UTF-8 (in another
     *       charset U+2011 would not be read back) and that the case would be red without the protection.
     * </ul>
     */
    @Test
    void aLookAlikeValueIsReplacedInTheFirstConfigurationAndTheControlShowsItWouldNotBe(@TempDir Path directory)
            throws Exception {
        String output = plainInUtf8(directory.resolve("protected"), null, FirstLineProbe.LOOK_ALIKE);
        MarkerAssertions.holdsReplaced(output, SyntheticMarkers.IdentifierShaped.PATIENT_LOOK_ALIKE);
        MarkerAssertions.lacksFragments(output, SyntheticMarkers.IdentifierShaped.PATIENT_LOOK_ALIKE, 6);

        String controlOutput =
                plainInUtf8(directory.resolve("control"), copyWithoutDescriptor(directory), FirstLineProbe.LOOK_ALIKE);
        MarkerAssertions.holds(controlOutput, SyntheticMarkers.IdentifierShaped.PATIENT_LOOK_ALIKE);
        assertThatThrownBy(() -> MarkerAssertions.lacksFragments(
                        controlOutput, SyntheticMarkers.IdentifierShaped.PATIENT_LOOK_ALIKE, 6))
                .as("the control prints the value raw")
                .isInstanceOf(AssertionError.class);
    }

    /**
     * As {@link #probe} for {@link FirstLineProbe}, but both output files are read as UTF-8, a malformed byte as the
     * replacement character; returns both streams without colour sequences. A failure shows the tail of the standard
     * error, read the same way, so that {@link #HIDDEN}'s look-alike marker hides its lines.
     */
    private static String plainInUtf8(Path directory, Path mainOutput, String... arguments) throws Exception {
        Files.createDirectories(directory);
        String classPath =
                mainOutput == null ? ChildJvm.classPath(entry -> false) : ChildJvm.classPathWithMainOutput(mainOutput);
        ChildJvm.Output run = ChildJvm.runToFiles(
                directory,
                classPath,
                List.of(),
                Map.of(),
                FirstLineProbe.class.getName(),
                List.of(arguments),
                ChildJvm.TIMEOUT_SECONDS);
        String stdout = new String(Files.readAllBytes(run.stdout()), StandardCharsets.UTF_8);
        String stderr = new String(Files.readAllBytes(run.stderr()), StandardCharsets.UTF_8);
        assertThat(run.exitCode())
                .as("exit code of %s; %s", FirstLineProbe.class.getSimpleName(), ChildJvm.tail(stderr, 25, HIDDEN))
                .isZero();
        return ANSI.matcher(stdout + "\n" + stderr).replaceAll("");
    }

    // ==== A failed configuration load, analyzer-independent ====

    @ParameterizedTest
    @ValueSource(strings = {FailedConfigLoadProbe.PLAIN, FailedConfigLoadProbe.IDENTIFIER})
    void aFailedConfigurationLoadIsPrintedWithoutTheNameAndTheControlShowsItWouldBe(
            String kind, @TempDir Path directory) throws Exception {
        Marker name = FailedConfigLoadProbe.name(kind);
        // Protected (first, as above): the line in the console pattern, the class name and the withheld message, and
        // no name.
        ChildJvm.Run protectedRun = probe(directory.resolve("protected"), null, FailedConfigLoadProbe.class, kind);
        String output = plain(protectedRun);
        MarkerAssertions.holds(output, SyntheticMarkers.FIRST_LOAD_DONE);
        MarkerAssertions.lacks(output, name);
        assertLine(output, consolePattern("Application run failed"), "the console pattern");
        assertWithheld(output);

        // Control: the chain is printed under "Application run failed" (so no analyzer replaced it, fact 10), with
        // the name in it.
        ChildJvm.Run control = probe(
                directory.resolve("control"), copyWithoutDescriptor(directory), FailedConfigLoadProbe.class, kind);
        String controlOutput = plain(control);
        MarkerAssertions.holds(controlOutput, SyntheticMarkers.FIRST_LOAD_DONE);
        assertLine(controlOutput, ttll("org.springframework.boot.SpringApplication", "Application run failed"), "TTLL");
        MarkerAssertions.holds(controlOutput, name);
    }

    // ==== The parent/child boundary (a demonstration) ====

    /**
     * Change (g): a logback loaded by a parent class loader, with the application's classes (and the descriptor) in a
     * child loader, does not see the descriptor. The probe runs on the class path WITHOUT it, initialises logback, then
     * defines the configurator through a child-first loader over the real main output (which holds the descriptor), and
     * logs. {@code BasicConfigurator} prints the marker raw. This shows the boundary {@code ENVIRONMENT.md} names as
     * unsupported; it protects nothing.
     */
    @Test
    void acrossTheParentChildBoundaryTheDescriptorIsNotSeen(@TempDir Path directory) throws Exception {
        Path mainOutput = MainOutputCopy.mainOutput();
        ChildJvm.Run run = probe(
                directory.resolve("boundary"),
                copyWithoutDescriptor(directory),
                FirstLineProbe.class,
                FirstLineProbe.BOUNDARY,
                mainOutput.toAbsolutePath().toString());

        String output = plain(run);
        MarkerAssertions.holds(output, SyntheticMarkers.BOUNDARY_LOADED);
        MarkerAssertions.holds(output, SyntheticMarkers.BOUNDARY_VALUES);
        assertLine(output, ttll(FirstLineProbe.APPLICATION, FirstLineProbe.BOUNDARY_MESSAGE), "TTLLLayout");
    }

    // ==== java.util.logging (step M2.6p) ====

    @Test
    void aJulRecordBeforeTheFirstSlf4jUseIsRawAndAfterItProtected(@TempDir Path directory) throws Exception {
        // Protected first, as the other cases.
        ChildJvm.Run protectedRun =
                probe(directory.resolve("protected"), null, JulRouteProbe.class, JulRouteProbe.BEFORE_AND_AFTER);
        String output = plain(protectedRun);
        MarkerAssertions.holds(output, SyntheticMarkers.JUL_ROUTE_DONE);
        // The boundary, a known fact: before the first SLF4J use JUL's own console handler prints the record raw.
        MarkerAssertions.holds(protectedRun.stderr(), SyntheticMarkers.JUL_BEFORE_NOTE);
        // After it: withheld, in the console pattern; the patient code replaced.
        MarkerAssertions.lacks(output, SyntheticMarkers.JUL_AFTER_NOTE);
        assertLine(output, consolePattern(JulRouteProbe.SEVERE_MESSAGE), "the SEVERE record, the console pattern");
        assertWithheld(output);
        MarkerAssertions.holdsReplaced(output, SyntheticMarkers.JUL_INFO_VALUES);

        ChildJvm.Run control = probe(
                directory.resolve("control"),
                copyWithoutDescriptor(directory),
                JulRouteProbe.class,
                JulRouteProbe.BEFORE_AND_AFTER);
        MarkerAssertions.holds(plain(control), SyntheticMarkers.JUL_ROUTE_DONE);
        MarkerAssertions.holds(control.stderr(), SyntheticMarkers.JUL_BEFORE_NOTE);
        MarkerAssertions.holds(control.stderr(), SyntheticMarkers.JUL_AFTER_NOTE);
        MarkerAssertions.holds(control.stderr(), SyntheticMarkers.JUL_INFO_VALUES);
    }

    /**
     * The boundary {@code ENVIRONMENT.md} forbids: JUL's root given a handler of its own (not a console handler) before
     * the first SLF4J use. Neither the first configuration nor Spring Boot installs a bridge then, and the handler
     * prints the record raw. Asserted as a known fact.
     */
    @Test
    void aJulHandlerOfItsOwnGetsNoBridgeAndPrintsRaw(@TempDir Path directory) throws Exception {
        ChildJvm.Run run = probe(directory, null, JulRouteProbe.class, JulRouteProbe.CUSTOM_HANDLER);
        String output = plain(run);

        MarkerAssertions.holds(output, SyntheticMarkers.JUL_ROUTE_DONE);
        assertThat(run.stdout()).contains(JulRouteProbe.BRIDGE_AFTER_FIRST + "false");
        assertThat(run.stdout()).contains(JulRouteProbe.BRIDGE_AFTER_START + "false");
        MarkerAssertions.holds(run.stderr(), SyntheticMarkers.JUL_CUSTOM_NOTE);
    }

    @Test
    void underLoggingSystemNoneTheFirstConfigurationStaysForTheWholeRun(@TempDir Path directory) throws Exception {
        ChildJvm.Run protectedRun = probe(
                directory.resolve("protected"),
                null,
                List.of(LOGGING_SYSTEM_NONE),
                JulRouteProbe.class,
                JulRouteProbe.NONE);
        String output = plain(protectedRun);
        MarkerAssertions.holds(output, SyntheticMarkers.JUL_ROUTE_DONE);
        MarkerAssertions.lacks(output, SyntheticMarkers.NONE_NOTE);
        MarkerAssertions.lacks(output, SyntheticMarkers.NONE_JUL_NOTE);
        MarkerAssertions.lacks(output, SyntheticMarkers.NONE_DEBUG_NOTE);
        assertLine(output, consolePattern(JulRouteProbe.SEVERE_MESSAGE), "the SLF4J ERROR line, the console pattern");
        // The JUL record, by its own message (second reading, finding 2): it reached the first configuration.
        assertLine(output, consolePattern(JulRouteProbe.NONE_JUL_MESSAGE), "the JUL record, the console pattern");
        assertWithheld(output);
        // The floor stands in the turbo filter list. (RedactingAppender also drops a library line below INFO, by the
        // same test as the floor, so the DEBUG line's absence alone would not show the floor; M2.6h, deviation 1.)
        assertThat(protectedRun.stdout()).contains(JulRouteProbe.FLOOR_PRESENT + "true");
        assertThat(protectedRun.stdout())
                .as("no logger-level pin, and logging.level has no effect")
                .contains(JulRouteProbe.BIND_LEVEL + "null");

        ChildJvm.Run control = probe(
                directory.resolve("control"),
                copyWithoutDescriptor(directory),
                List.of(LOGGING_SYSTEM_NONE),
                JulRouteProbe.class,
                JulRouteProbe.NONE);
        String controlOutput = plain(control);
        MarkerAssertions.holds(controlOutput, SyntheticMarkers.JUL_ROUTE_DONE);
        MarkerAssertions.holds(controlOutput, SyntheticMarkers.NONE_NOTE);
        // The JUL record raw on standard error, through JUL's own console handler: no bridge in the control.
        MarkerAssertions.holds(control.stderr(), SyntheticMarkers.NONE_JUL_NOTE);
        MarkerAssertions.holds(controlOutput, SyntheticMarkers.NONE_DEBUG_NOTE);
        assertThat(control.stdout()).contains(JulRouteProbe.FLOOR_PRESENT + "false");
    }

    // ==== The failure analyzers (step M2.6q) ====

    /**
     * The report of {@link MalformedYaml.Kind#SCANNER}'s file, written out (the wording ENVIRONMENT.md describes).
     */
    static final String SCANNER_REPORT = "A configuration file could not be read as YAML (ScannerException) at line 3,"
            + " column 16. The text of that line is not shown.";

    @Test
    void aMalformedConfigurationFileIsReportedByItsLineAndColumnAndNotByItsText(@TempDir Path directory)
            throws Exception {
        Path protectedChild = withMalformedConfiguration(directory.resolve("protected"), MalformedYaml.Kind.SCANNER);
        ChildJvm.Run protectedRun = probe(protectedChild, null, ConfigLoadProbe.class);
        String output = plain(protectedRun);
        MarkerAssertions.holds(output, SyntheticMarkers.CONFIG_LOAD_DONE);
        assertThat(output).contains(SCANNER_REPORT).doesNotContain("Application run failed");
        MarkerAssertions.lacks(output, SyntheticMarkers.YAML_FAILURE_VALUES);

        // The control prints the same report and no marker either: the analyzer never reads the line's text. So this
        // case does not show the first configuration's discovery; the analyzer-independent case above does.
        Path controlChild = withMalformedConfiguration(directory.resolve("control"), MalformedYaml.Kind.SCANNER);
        ChildJvm.Run control = probe(controlChild, copyWithoutDescriptor(directory), ConfigLoadProbe.class);
        String controlOutput = plain(control);
        MarkerAssertions.holds(controlOutput, SyntheticMarkers.CONFIG_LOAD_DONE);
        assertThat(controlOutput).contains(SCANNER_REPORT);
        MarkerAssertions.lacks(controlOutput, SyntheticMarkers.YAML_FAILURE_VALUES);
    }

    /** {@code directory}, made, with the malformed {@code application.yaml} of {@code kind} written into it. */
    private static Path withMalformedConfiguration(Path directory, MalformedYaml.Kind kind) throws Exception {
        MalformedYaml.write(Files.createDirectories(directory).resolve("application.yaml"), kind);
        return directory;
    }

    /**
     * A refused secrets directory: the report names the file found (metadata, disclosed on purpose, change (d)), and no
     * "Application run failed" chain is printed. An identifier-shaped name is replaced by the console's encoder.
     */
    @Test
    void aRefusedSecretsDirectoryIsReportedWithTheNamesOfTheFilesFound(@TempDir Path directory) throws Exception {
        Path plainSecrets = Files.createDirectories(directory.resolve("plain-secrets"));
        Files.writeString(fileNamedBy(plainSecrets, SyntheticMarkers.SECRETS_FILE_NOTE), "ordinary");
        ChildJvm.Run plainRun =
                probe(directory.resolve("plain"), null, List.of(secretsDirectory(plainSecrets)), ConfigLoadProbe.class);
        String plainOutput = plain(plainRun);
        MarkerAssertions.holds(plainOutput, SyntheticMarkers.CONFIG_LOAD_DONE);
        assertThat(plainOutput)
                .contains("Files not allowed in the secrets directory: ")
                .doesNotContain("Application run failed")
                .doesNotContain("ordinary");
        MarkerAssertions.holds(plainOutput, SyntheticMarkers.SECRETS_FILE_NOTE);

        Path shapedSecrets = Files.createDirectories(directory.resolve("shaped-secrets"));
        Files.writeString(fileNamedBy(shapedSecrets, SyntheticMarkers.IdentifierShaped.PATIENT), "ordinary");
        ChildJvm.Run shapedRun = probe(
                directory.resolve("shaped"), null, List.of(secretsDirectory(shapedSecrets)), ConfigLoadProbe.class);
        String shapedOutput = plain(shapedRun);
        MarkerAssertions.holds(shapedOutput, SyntheticMarkers.CONFIG_LOAD_DONE);
        assertThat(shapedOutput)
                .contains("Files not allowed in the secrets directory: ")
                .doesNotContain("Application run failed");
        MarkerAssertions.holdsReplaced(shapedOutput, SyntheticMarkers.IdentifierShaped.PATIENT);
    }

    // ==== The configuration-data analyzer (step M2.6r) ====

    @Test
    void aRefusedLegacyPropertyIsReportedWithItsFileAndPlace(@TempDir Path directory) throws Exception {
        Path child = withConfigurationFile(directory.resolve("legacy"), "legacy-profiles.yaml");
        String output = plain(probe(child, null, ConfigLoadProbe.class));

        MarkerAssertions.holds(output, SyntheticMarkers.CONFIG_LOAD_DONE);
        assertThat(output)
                .contains("Property 'spring.profiles' imported from location '")
                .contains("application.yaml")
                .contains("should be replaced with 'spring.config.activate.on-profile'")
                .contains("[origin: ")
                .doesNotContain("zz-invented-profile")
                .doesNotContain("Application run failed");
    }

    @Test
    void aProfileIncludedByAnInactiveDocumentIsReportedWithItsSourceAndPlace(@TempDir Path directory) throws Exception {
        Path child = withConfigurationFile(directory.resolve("inactive"), "inactive-include.yaml");
        String output = plain(probe(child, null, ConfigLoadProbe.class));

        MarkerAssertions.holds(output, SyntheticMarkers.CONFIG_LOAD_DONE);
        assertThat(output)
                .contains("Inactive property source '")
                .contains("application.yaml")
                .contains("cannot contain property '" + Profiles.INCLUDE_PROFILES_PROPERTY_NAME + "'")
                .contains("[origin: ")
                // The report names the setting and its place, never its value (ENVIRONMENT.md).
                .doesNotContain("zz-included-profile")
                .doesNotContain("Application run failed");
    }

    /** {@code directory} with an {@code application.yaml} copied from {@code config-load-failures/<file>}. */
    private static Path withConfigurationFile(Path directory, String file) throws Exception {
        Files.createDirectories(directory);
        try (InputStream in =
                FirstConfigurationIT.class.getClassLoader().getResourceAsStream("config-load-failures/" + file)) {
            assertThat(in).as("config-load-failures/%s", file).isNotNull();
            Files.copy(in, directory.resolve("application.yaml"));
        }
        return directory;
    }

    /** A file in {@code directory} named by {@code marker}: the one place a marker's text names a file. */
    private static Path fileNamedBy(Path directory, Marker marker) {
        return Path.of(directory.toString(), marker.boundaryText());
    }

    /** The child's secrets directory, as the packaged {@code application.yaml} reads it (a plain path, no marker). */
    private static String secretsDirectory(Path directory) {
        // Absolute, forward slashes, ending with '/': a config tree location, as ConfigTreeSecretsTest writes one.
        return "-DLABPLATFORM_SECRETS_DIR="
                + directory.toAbsolutePath().toString().replace('\\', '/') + "/";
    }

    /** The JVM option that switches Spring Boot's logging system off. */
    private static final String LOGGING_SYSTEM_NONE = "-Dorg.springframework.boot.logging.LoggingSystem=none";

    // ==== Helpers ====

    /** The descriptor-less copy of the main output, made once per case under {@code directory}. */
    private static Path copyWithoutDescriptor(Path directory) throws Exception {
        Path copy = directory.resolve("main-output-without-descriptor");
        if (!Files.exists(copy)) {
            MainOutputCopy.withoutDescriptor(Files.createDirectories(copy));
        }
        return copy;
    }

    /**
     * Runs {@code probe} in a child JVM: on the test class path, or with {@code mainOutput} in place of the main output
     * when it is given. The probe must end normally.
     */
    private static ChildJvm.Run probe(Path directory, Path mainOutput, Class<?> probe, String... arguments)
            throws Exception {
        return probe(directory, mainOutput, List.of(), probe, arguments);
    }

    /** As above, with {@code jvmOptions} for the child (plain settings, no marker). */
    private static ChildJvm.Run probe(
            Path directory, Path mainOutput, List<String> jvmOptions, Class<?> probe, String... arguments)
            throws Exception {
        Files.createDirectories(directory);
        String classPath =
                mainOutput == null ? ChildJvm.classPath(entry -> false) : ChildJvm.classPathWithMainOutput(mainOutput);
        ChildJvm.Run run =
                ChildJvm.run(directory, classPath, jvmOptions, Map.of(), probe.getName(), List.of(arguments));
        assertThat(run.exitCode())
                .as("exit code of %s; %s", probe.getSimpleName(), ChildJvm.tail(run.stderr(), 25, HIDDEN))
                .isZero();
        return run;
    }

    /** Both streams, without colour sequences. */
    private static String plain(ChildJvm.Run run) {
        return ANSI.matcher(run.all()).replaceAll("");
    }

    /** {@code TTLLLayout}'s line (logback-classic 1.5.38, lines 64 to 89): time, thread, level, logger, message. */
    private static Pattern ttll(String logger, String message) {
        return Pattern.compile("\\d{2}:\\d{2}:\\d{2}\\.\\d{3} \\[[^\\]]+\\] ERROR " + Pattern.quote(logger) + " -- "
                + Pattern.quote(message));
    }

    /**
     * The console pattern's line ({@link ScrubbingEncoder}'s fixed pattern under Spring Boot's defaults): date, level,
     * process id, {@code ---}, the bracketed fields, the logger (abbreviated) and the message.
     */
    private static Pattern consolePattern(String message) {
        return Pattern.compile(
                "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}(Z|[+-]\\d{2}:\\d{2}) +ERROR \\d+ --- "
                        + "\\[.*\\] \\S+ +: " + Pattern.quote(message));
    }

    private static void assertLine(String output, Pattern shape, String what) {
        assertThat(output.lines().anyMatch(line -> shape.matcher(line).matches()))
                .as("a line in the expected shape: %s", what)
                .isTrue();
    }

    /** The wording {@code ENVIRONMENT.md} quotes, written out (second reading, finding 8), not read from the code. */
    private static final String WITHHELD = "[message withheld]";

    /** A line of the chain holds the exception's class name and the withheld message. */
    private static void assertWithheld(String output) {
        assertThat(output.lines().anyMatch(line -> line.contains(EXCEPTION) && line.contains(WITHHELD)))
                .as("a line with %s and %s", EXCEPTION, WITHHELD)
                .isTrue();
    }
}
