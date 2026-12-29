package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The Jackson jars in the PACKAGED application are on the release lines this unit reviewed, each from its fixed
 * release (plan Amendment 24, change (h); D223): the rule of {@link JacksonFixedVersions}, applied to every
 * {@code jackson-core-<version>.jar} and {@code jackson-databind-<version>.jar} in {@code BOOT-INF/lib/} of
 * {@code target/lab-platform-*.jar}, Jackson 3 and Jackson 2 alike (the version's major says which line applies).
 *
 * <p>{@code PackagedLibrariesIT} would also go red on a downgrade, but its text does not name the advisory, and its
 * instruction is to rewrite the list after a review; this one names GHSA-qfgh-52x5-cx93 / CVE-2026-142547 and says to
 * restore the pin. An integration test on purpose, as {@code PackagedLibrariesIT}: Failsafe runs after the
 * {@code package} phase, so the repackaged jar exists; if it does not, the test fails.
 */
class PackagedJacksonVersionIT {

    /** A jackson-core or jackson-databind jar and its version, from the file name as packaged. */
    private static final Pattern JACKSON_JAR = Pattern.compile("(jackson-core|jackson-databind)-(.+)\\.jar");

    @Test
    void thePackagedJacksonIsOnAReviewedLineFromItsFixedRelease() throws IOException {
        Path jar = PackagedLibrariesIT.packagedJar(
                NoAiServiceInMvpTest.moduleDirectory().resolve("target"));
        List<String> names = PackagedLibraries.read(jar).stream()
                .map(PackagedLibraries.Entry::fileName)
                .toList();

        // Not vacuous: Jackson 3's core and databind are packaged.
        assertThat(names).as("jackson-core 3 in BOOT-INF/lib/").anyMatch(name -> name.startsWith("jackson-core-3."));
        assertThat(names)
                .as("jackson-databind 3 in BOOT-INF/lib/")
                .anyMatch(name -> name.startsWith("jackson-databind-3."));

        List<String> checked = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        for (String name : names) {
            Matcher jackson = JACKSON_JAR.matcher(name);
            if (jackson.matches()) {
                checked.add(name);
                JacksonFixedVersions.problemOfPackaged(jackson.group(1), jackson.group(2))
                        .ifPresent(problem -> problems.add(name + ": " + problem));
            }
        }
        assertThat(checked).as("the Jackson jars checked").hasSizeGreaterThanOrEqualTo(2);
        assertThat(problems).as("the packaged Jackson jars %s", checked).isEmpty();
    }
}
