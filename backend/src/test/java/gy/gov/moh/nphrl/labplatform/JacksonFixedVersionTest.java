package gy.gov.moh.nphrl.labplatform;

import static gy.gov.moh.nphrl.labplatform.JacksonFixedVersions.CORE;
import static gy.gov.moh.nphrl.labplatform.JacksonFixedVersions.CORE_ADVISORY;
import static gy.gov.moh.nphrl.labplatform.JacksonFixedVersions.DATABIND;
import static gy.gov.moh.nphrl.labplatform.JacksonFixedVersions.DATABIND_ADVISORIES;
import static gy.gov.moh.nphrl.labplatform.JacksonFixedVersions.JACKSON_2_PIN;
import static gy.gov.moh.nphrl.labplatform.JacksonFixedVersions.JACKSON_3_PIN;
import static gy.gov.moh.nphrl.labplatform.JacksonFixedVersions.READ_THE_ADVISORY;
import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.JacksonFixedVersions.Line;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The Jackson versions on the class path are on the release lines this unit reviewed, each from its fixed release
 * (plan Amendment 24, change (h); D223; the rule is {@link JacksonFixedVersions}). Jackson 3.1.9 and 2.21.9, the
 * versions Spring Boot 4.1.4 manages, are affected by GHSA-qfgh-52x5-cx93 / CVE-2026-142547 (and jackson-databind by
 * CVE-2026-142546 and CVE-2026-150521); {@code backend/pom.xml} pins 3.1.10 and 2.21.10.
 *
 * <p><b>The comparison cases</b> show the rule on fixed texts: a lower version on a reviewed line, a later line, a
 * suffix and a text that is no version are refused, each with its text; the fixed release and a later patch on its
 * line are accepted. <b>The class-path cases</b> apply it to {@code PackageVersion.VERSION} of jackson-core and
 * jackson-databind, Jackson 3 and Jackson 2, read by reflection (no test source imports Jackson 2). With the pins
 * removed (fault 3 of step F.1), only the class-path cases fail, naming CVE-2026-142547 and saying to restore the pin.
 * {@code PackagedJacksonVersionIT} applies the same rule to the packaged application's jars.
 */
class JacksonFixedVersionTest {

    // ---- the comparison cases ----

    /** Accepted: the fixed release and a later patch on each reviewed line. */
    @ParameterizedTest
    @ValueSource(strings = {"3.1.10", "3.1.11", "2.21.10"})
    void theFixedReleaseAndALaterPatchOnAReviewedLineAreAccepted(String version) {
        assertThat(JacksonFixedVersions.problemOfPackaged(CORE, version)).isEmpty();
        assertThat(JacksonFixedVersions.problemOfPackaged(DATABIND, version)).isEmpty();
    }

    /** Refused, naming the advisories and the pin: a lower version on a reviewed line. */
    static Stream<Arguments> lowerVersions() {
        return Stream.of(
                Arguments.of(CORE, "3.1.9", JACKSON_3_PIN + " 3.1.10"),
                Arguments.of(DATABIND, "3.1.9", JACKSON_3_PIN + " 3.1.10"),
                Arguments.of(CORE, "2.21.9", JACKSON_2_PIN + " 2.21.10"),
                Arguments.of(DATABIND, "2.21.9", JACKSON_2_PIN + " 2.21.10"));
    }

    @ParameterizedTest
    @MethodSource("lowerVersions")
    void aLowerVersionOnAReviewedLineIsRefusedNamingTheAdvisoryAndThePin(String artifact, String version, String pin) {
        Optional<String> problem = JacksonFixedVersions.problemOfPackaged(artifact, version);
        assertThat(problem).isPresent();
        assertThat(problem.orElseThrow())
                .contains(artifact + " " + version)
                .contains(CORE_ADVISORY)
                .contains("restore the pin " + pin + " in backend/pom.xml")
                .doesNotContain(READ_THE_ADVISORY);
        if (DATABIND.equals(artifact)) {
            assertThat(problem.orElseThrow()).contains(DATABIND_ADVISORIES);
        } else {
            assertThat(problem.orElseThrow()).doesNotContain(DATABIND_ADVISORIES);
        }
    }

    /**
     * Refused, saying to read the advisory first: a later line (every 3.2.x and 2.22.x release is affected; 3.3.0 and
     * 2.23.0 are too), a suffix, and a text that is no version.
     */
    @ParameterizedTest
    @ValueSource(strings = {"3.2.0", "3.3.0", "2.22.0", "2.23.0", "3.1.10-rc1", "not-a-version"})
    void anotherLineASuffixAndNoVersionAreRefusedUntilTheAdvisoryIsRead(String version) {
        Optional<String> problem = JacksonFixedVersions.problemOfPackaged(CORE, version);
        assertThat(problem).isPresent();
        assertThat(problem.orElseThrow())
                .contains(CORE + " " + version)
                .contains(READ_THE_ADVISORY)
                .doesNotContain("restore the pin");
    }

    /** A version of the other generation is refused on a line: Jackson 2's version is no Jackson 3 version. */
    @ParameterizedTest
    @ValueSource(strings = {"2.21.10", "4.0.0"})
    void aVersionOfAnotherGenerationIsNotAcceptedOnJackson3sLine(String version) {
        assertThat(JacksonFixedVersions.problem(Line.JACKSON_3, CORE, version))
                .hasValueSatisfying(text -> assertThat(text).contains(READ_THE_ADVISORY));
    }

    // ---- the class-path cases ----

    /** jackson-core and jackson-databind, Jackson 3 and Jackson 2, as their {@code PackageVersion} classes report. */
    static Stream<Arguments> onTheClassPath() {
        return Stream.of(
                Arguments.of(Line.JACKSON_3, CORE, "tools.jackson.core.json.PackageVersion"),
                Arguments.of(Line.JACKSON_3, DATABIND, "tools.jackson.databind.cfg.PackageVersion"),
                Arguments.of(Line.JACKSON_2, CORE, "com.fasterxml.jackson.core.json.PackageVersion"),
                Arguments.of(Line.JACKSON_2, DATABIND, "com.fasterxml.jackson.databind.cfg.PackageVersion"));
    }

    @ParameterizedTest
    @MethodSource("onTheClassPath")
    void theJacksonOnTheClassPathIsOnAReviewedLineFromItsFixedRelease(Line line, String artifact, String className)
            throws ReflectiveOperationException {
        String version =
                String.valueOf(Class.forName(className).getField("VERSION").get(null));
        assertThat(version).as("%s's version text", className).isNotBlank();
        assertThat(JacksonFixedVersions.problem(line, artifact, version))
                .as("%s on the class path, version %s", artifact, version)
                .isEmpty();
    }
}
