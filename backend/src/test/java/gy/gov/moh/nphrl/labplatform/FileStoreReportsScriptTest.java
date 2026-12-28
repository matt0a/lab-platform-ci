package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The gate's evidence check for the file store's Linux-only tests, {@code .github/scripts/check-file-store-reports.sh}
 * (main-application plan, Amendment 19, change (m); review finding 4), on planted Surefire reports: complete evidence
 * passes; a skipped case, a failure, an error, a missing case, a missing report and an artifact without reports each
 * fail. The reports here are written by the test; the real ones come from the unit's GitHub run.
 */
class FileStoreReportsScriptTest {

    static final Path SCRIPT = Path.of("..", ".github", "scripts", "check-file-store-reports.sh");

    static final String PACKAGE = "gy.gov.moh.nphrl.labplatform.files.internal";

    static final List<String> STORE_CASES = List.of(
            "readsDuringConcurrentOverwritesAlwaysReturnOneWholeVersion",
            "aLinkInsideObjectsToAFileOutsideTheRootIsRefusedForEveryOperation",
            "aSymbolicLinkFolderOnTheWayIsRefusedForEveryOperation",
            "aRootThatIsASymbolicLinkStopsTheStartWithAClearMessage",
            "anObjectsFolderThatIsASymbolicLinkStopsTheStart",
            "aLeftoverLinkInStagingIsJudgedByItsOwnTimeAndNeverFollowed",
            "foldersAreForcedOnLinuxAndNotWhereTheJdkCannotOpenAFolder");

    static final List<String> CONFIGURATION_CASES = List.of("aRootThatIsASymbolicLinkStopsTheStartWithAClearMessage");

    // Review round 2: the stored format's fixture and the folder chain's order are required from Linux too.
    static final List<String> FORMAT_CASES = List.of(
            "theReaderReadsTheIndependentFixture",
            "theWriterProducesExactlyTheFixturesBytes",
            "theStoreWritesExactlyTheFixtureAndReadsAFileHoldingIt");

    static final List<String> DURABILITY_CASES = List.of(
            "everyPutForcesItsWholeChainOutermostFirstThenMovesThenForcesTheFilesFolder",
            "aNestedFolderRemovedFromOutsideIsRecreatedWithItsWholeChainForced",
            "anObjectsFolderReplacedFromOutsideIsForcedFromTheRootAgain");

    @TempDir
    Path artifact;

    record Run(int exit, String output) {}

    @Test
    void completeEvidencePasses() throws Exception {
        Path reports = Files.createDirectories(artifact.resolve("surefire-reports"));
        report(reports, "FilesystemObjectStoreTest", 0, 0, 0, STORE_CASES, false);
        report(reports, "FilesConfigurationTest", 0, 0, 0, CONFIGURATION_CASES, false);
        report(reports, "ObjectFileFormatTest", 0, 0, 0, FORMAT_CASES, false);
        report(reports, "FilesystemDurabilityTest", 0, 0, 0, DURABILITY_CASES, false);

        Run run = run();

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(run.output()).contains("FILE STORE EVIDENCE PRESENT: run 42, commit abc123");
    }

    @Test
    void aSkippedCaseFails() throws Exception {
        Path reports = Files.createDirectories(artifact.resolve("surefire-reports"));
        report(reports, "FilesystemObjectStoreTest", 0, 0, 1, STORE_CASES, true);
        report(reports, "FilesConfigurationTest", 0, 0, 0, CONFIGURATION_CASES, false);

        Run run = run();

        assertThat(run.exit()).as(run.output()).isEqualTo(1);
        assertThat(run.output())
                .contains("FilesystemObjectStoreTest: skipped=1", "FilesystemObjectStoreTest: a skipped test case");
    }

    @Test
    void aSkippedElementAloneFails() throws Exception {
        Path reports = Files.createDirectories(artifact.resolve("surefire-reports"));
        report(reports, "FilesystemObjectStoreTest", 0, 0, 0, STORE_CASES, false);
        report(reports, "FilesConfigurationTest", 0, 0, 0, CONFIGURATION_CASES, true);

        Run run = run();

        assertThat(run.exit()).as(run.output()).isEqualTo(1);
        assertThat(run.output()).contains("FilesConfigurationTest: a skipped test case");
    }

    @Test
    void aFailureOrAnErrorFails() throws Exception {
        Path reports = Files.createDirectories(artifact.resolve("surefire-reports"));
        report(reports, "FilesystemObjectStoreTest", 0, 1, 0, STORE_CASES, false);
        report(reports, "FilesConfigurationTest", 1, 0, 0, CONFIGURATION_CASES, false);

        Run run = run();

        assertThat(run.exit()).as(run.output()).isEqualTo(1);
        assertThat(run.output()).contains("FilesystemObjectStoreTest: failures=1", "FilesConfigurationTest: errors=1");
    }

    @Test
    void aMissingCaseOrAMissingReportFails() throws Exception {
        Path reports = Files.createDirectories(artifact.resolve("surefire-reports"));
        report(reports, "FilesystemObjectStoreTest", 0, 0, 0, STORE_CASES.subList(1, STORE_CASES.size()), false);

        Run run = run();

        assertThat(run.exit()).as(run.output()).isEqualTo(1);
        assertThat(run.output())
                .contains(
                        "test case readsDuringConcurrentOverwritesAlwaysReturnOneWholeVersion missing",
                        "FilesConfigurationTest: report missing");
    }

    @Test
    void anArtifactWithoutReportsFails() throws Exception {
        Run run = run();

        assertThat(run.exit()).as(run.output()).isEqualTo(1);
        assertThat(run.output()).contains("no surefire-reports folder");
    }

    @Test
    void aReportOfARunOnWindowsFails() throws Exception {
        Path reports = Files.createDirectories(artifact.resolve("surefire-reports"));
        report(reports, "FilesystemObjectStoreTest", 0, 0, 0, STORE_CASES, false, "Windows 11");
        report(reports, "FilesConfigurationTest", 0, 0, 0, CONFIGURATION_CASES, false);

        Run run = run();

        assertThat(run.exit()).as(run.output()).isEqualTo(1);
        assertThat(run.output()).contains("FilesystemObjectStoreTest: not a report of a run on Linux");
    }

    /** Writes a Surefire-shaped report for one class, of a run on Linux. */
    private static void report(
            Path reports, String className, int errors, int failures, int skipped, List<String> cases, boolean element)
            throws IOException {
        report(reports, className, errors, failures, skipped, cases, element, "Linux");
    }

    /** Writes a Surefire-shaped report for one class, with the run's {@code os.name}. */
    private static void report(
            Path reports,
            String className,
            int errors,
            int failures,
            int skipped,
            List<String> cases,
            boolean element,
            String osName)
            throws IOException {
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        xml.append("<testsuite xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" version=\"3.0.2\" name=\"")
                .append(PACKAGE)
                .append('.')
                .append(className)
                .append("\" time=\"1.0\" tests=\"")
                .append(cases.size())
                .append("\" errors=\"")
                .append(errors)
                .append("\" skipped=\"")
                .append(skipped)
                .append("\" failures=\"")
                .append(failures)
                .append("\" flakes=\"0\">\n");
        xml.append("  <properties>\n    <property name=\"os.name\" value=\"")
                .append(osName)
                .append("\"/>\n  </properties>\n");
        for (String name : cases) {
            xml.append("  <testcase name=\"")
                    .append(name)
                    .append("\" classname=\"")
                    .append(PACKAGE)
                    .append('.')
                    .append(className)
                    .append("\" time=\"0.1\"");
            if (element && name.equals(cases.getFirst())) {
                xml.append(">\n    <skipped type=\"org.opentest4j.TestAbortedException\"/>\n  </testcase>\n");
            } else {
                xml.append("/>\n");
            }
        }
        xml.append("</testsuite>\n");
        Files.writeString(reports.resolve("TEST-" + PACKAGE + "." + className + ".xml"), xml);
    }

    private Run run() throws Exception {
        ProcessBuilder builder = new ProcessBuilder(
                        WaitForSeededBackendScriptTest.bashExecutable(),
                        slashes(SCRIPT.toAbsolutePath().normalize()),
                        slashes(artifact.toAbsolutePath()),
                        "42",
                        "abc123")
                .redirectErrorStream(true);
        Process process = builder.start();
        String output;
        try (InputStream stream = process.getInputStream()) {
            output = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("the script did not finish within 60 s");
        }
        return new Run(process.exitValue(), output);
    }

    private static String slashes(Path path) {
        return path.toString().replace('\\', '/');
    }
}
