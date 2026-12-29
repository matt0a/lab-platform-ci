package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Marker;
import gy.gov.moh.nphrl.labplatformtest.refused.RefusedSettingProbe;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A real start whose setting is refused while it is bound, in a child JVM, through the protected console (plan M2.6w,
 * Amendment 26; as M2.6l, M2.6q and M2.6r show their reports). {@link RefusedSettingProbe} starts an application that
 * only enables {@code EntryProperties}, with {@code --labplatform.entry.lock-timeout=} and a command-line marker of the
 * registry: a value that is no duration, so the binder refuses it with a property.
 *
 * <ul>
 *   <li><b>The case:</b> the output holds the application's report with the setting's name, and no part of the
 *       marker.
 *   <li><b>The control:</b> the same start on a copy of the main output whose {@code META-INF/spring.factories} lacks
 *       the two refused-setting analyzers, everything else identical, the logging descriptor included. Spring Boot's own
 *       report answers and holds the marker ({@code Value: "…"}), so the case's absence is the analyzer's work.
 * </ul>
 *
 * <p>Each run must exit 0 and print the probe's own line, so the capture is shown by the probe's line, not by "some
 * output".
 */
class RefusedSettingIT {

    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;]*m");

    private static final Marker ARGUMENT = SyntheticMarkers.commandLineArgument(
            "labplatform.entry.lock-timeout", SyntheticMarkers.CommandLine.REFUSED_SETTING);

    @Test
    void aRefusedSettingIsReportedByNameWithoutItsValue(@TempDir Path directory) throws Exception {
        String output = run(Files.createDirectories(directory.resolve("protected")), null);

        assertThat(output)
                .contains("The setting 'labplatform.entry.lock-timeout'")
                .contains(
                        "could not be bound to java.time.Duration: its value was refused; the value is not shown here.");
        MarkerAssertions.lacks(output, SyntheticMarkers.CommandLine.REFUSED_SETTING);
    }

    @Test
    void withoutTheAnalyzersSpringBootsReportPrintsTheValue(@TempDir Path directory) throws Exception {
        Path copy = MainOutputCopy.withoutFactoryLines(
                directory.resolve("main-output-copy"),
                List.of(
                        "gy.gov.moh.nphrl.labplatform.shared.internal.RefusedSettingFailureAnalyzer",
                        "gy.gov.moh.nphrl.labplatform.shared.internal.RefusedSettingValueFailureAnalyzer"));

        String output = run(Files.createDirectories(directory.resolve("control")), copy);

        assertThat(output).doesNotContain("the value is not shown here");
        MarkerAssertions.holds(output, SyntheticMarkers.CommandLine.REFUSED_SETTING);
    }

    /** The probe in a child JVM on {@code mainOutput} (null: the real main output); both streams, without colour. */
    private static String run(Path directory, Path mainOutput) throws Exception {
        String classPath =
                mainOutput == null ? ChildJvm.classPath(entry -> false) : ChildJvm.classPathWithMainOutput(mainOutput);
        ChildJvm.Run run = ChildJvm.run(
                directory,
                classPath,
                List.of(),
                List.of(),
                Map.of(),
                RefusedSettingProbe.class.getName(),
                List.of(),
                List.of(ARGUMENT));
        assertThat(run.exitCode())
                .as("exit code; %s", ChildJvm.tail(run.stderr(), 25, List.of()))
                .isZero();
        String output = ANSI.matcher(run.all()).replaceAll("");
        assertThat(output).as("the probe's own line").contains(RefusedSettingProbe.DONE);
        return output;
    }
}
