package gy.gov.moh.nphrl.labplatform;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The one rule for which Jackson versions this build may use (plan Amendment 24, change (h); D223): only the release
 * lines this unit reviewed against three advisories, each from its fixed release. {@code JacksonFixedVersionTest}
 * applies it to the versions on the class path and {@code PackagedJacksonVersionIT} to the jars in the packaged
 * application.
 *
 * <ul>
 *   <li><b>Jackson 3</b> ({@code tools.jackson.core:jackson-core} and {@code jackson-databind}): the 3.1 line, from
 *       3.1.10. Pinned in {@code backend/pom.xml} by {@value #JACKSON_3_PIN}.
 *   <li><b>Jackson 2</b> ({@code com.fasterxml.jackson.core:jackson-core} and {@code jackson-databind}): the 2.21 line,
 *       from 2.21.10. Pinned by {@value #JACKSON_2_PIN}.
 * </ul>
 *
 * <p>A lower version on a reviewed line is refused with a text that names GHSA-qfgh-52x5-cx93 / CVE-2026-142547 (and,
 * for jackson-databind, CVE-2026-142546 and CVE-2026-150521) and says to restore the pin. Any other line (3.2.x, 3.3.x,
 * 2.22.x, 2.23.x and so on), a version with a suffix (a release candidate, a snapshot) and a text that is no plain
 * {@code major.minor.patch} are refused with "read the advisory for this line, then change this test": a later line
 * may be affected too (every 3.2.x and 2.22.x release is), so moving to one needs a reading of the advisories first,
 * and then a change here. The pom's comment says when the pins may go.
 */
final class JacksonFixedVersions {

    /** The pom property that pins Jackson 3. */
    static final String JACKSON_3_PIN = "jackson-bom.version";

    /** The pom property that pins Jackson 2. */
    static final String JACKSON_2_PIN = "jackson-2-bom.version";

    /** The advisory every refused lower version names. */
    static final String CORE_ADVISORY = "GHSA-qfgh-52x5-cx93 / CVE-2026-142547";

    /** The two further advisories a refused lower jackson-databind names. */
    static final String DATABIND_ADVISORIES = "CVE-2026-142546 and CVE-2026-150521";

    /** The instruction for a version on a line this unit did not review. */
    static final String READ_THE_ADVISORY = "read the advisory for this line, then change this test";

    /** The two artifacts the rule covers, in both generations. */
    static final String CORE = "jackson-core";

    static final String DATABIND = "jackson-databind";

    /** What is reviewed, as the refusals say it. */
    private static final String REVIEWED = "3.1.x from 3.1.10, 2.21.x from 2.21.10";

    private static final Pattern PLAIN =
            Pattern.compile("(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})");

    /** One reviewed release line: its generation's major, its minor, the first fixed patch, and its pin. */
    enum Line {
        JACKSON_3(3, 1, 10, JACKSON_3_PIN),
        JACKSON_2(2, 21, 10, JACKSON_2_PIN);

        final int major;
        final int minor;
        final int fixedPatch;
        final String pin;

        Line(int major, int minor, int fixedPatch, String pin) {
            this.major = major;
            this.minor = minor;
            this.fixedPatch = fixedPatch;
            this.pin = pin;
        }

        /** The first fixed version, for example {@code 3.1.10}. */
        String fixedVersion() {
            return major + "." + minor + "." + fixedPatch;
        }
    }

    private JacksonFixedVersions() {}

    /**
     * Why {@code version} of {@code artifact} ({@value #CORE} or {@value #DATABIND}) is refused on {@code line}, or
     * empty when it is accepted.
     */
    static Optional<String> problem(Line line, String artifact, String version) {
        requireCovered(artifact);
        Matcher plain = PLAIN.matcher(version);
        if (!plain.matches()) {
            return Optional.of(notPlain(artifact, version));
        }
        if (Integer.parseInt(plain.group(1)) != line.major || Integer.parseInt(plain.group(2)) != line.minor) {
            return Optional.of(otherLine(artifact, version));
        }
        if (Integer.parseInt(plain.group(3)) < line.fixedPatch) {
            return Optional.of(lower(line, artifact, version));
        }
        return Optional.empty();
    }

    /**
     * The same for a version read from a jar's file name, where the generation is not known beforehand: a version
     * whose major is 3 is judged on Jackson 3's line, 2 on Jackson 2's; any other major, or no plain version, is
     * refused.
     */
    static Optional<String> problemOfPackaged(String artifact, String version) {
        requireCovered(artifact);
        Matcher plain = PLAIN.matcher(version);
        if (!plain.matches()) {
            return Optional.of(notPlain(artifact, version));
        }
        int major = Integer.parseInt(plain.group(1));
        for (Line line : Line.values()) {
            if (line.major == major) {
                return problem(line, artifact, version);
            }
        }
        return Optional.of(otherLine(artifact, version));
    }

    private static String lower(Line line, String artifact, String version) {
        String advisories = DATABIND.equals(artifact) ? CORE_ADVISORY + ", " + DATABIND_ADVISORIES : CORE_ADVISORY;
        return "%s %s is affected by %s (fixed in %s on the reviewed %d.%d line): restore the pin %s %s in backend/pom.xml."
                .formatted(
                        artifact,
                        version,
                        advisories,
                        line.fixedVersion(),
                        line.major,
                        line.minor,
                        line.pin,
                        line.fixedVersion());
    }

    private static String otherLine(String artifact, String version) {
        return "%s %s is not on a reviewed Jackson line (%s): %s (JacksonFixedVersions), and the pom's comment on the pins."
                .formatted(artifact, version, REVIEWED, READ_THE_ADVISORY);
    }

    private static String notPlain(String artifact, String version) {
        return ("%s %s is not a plain major.minor.patch version (a release candidate, a snapshot or another text), and"
                        + " only %s are reviewed: %s (JacksonFixedVersions).")
                .formatted(artifact, version, REVIEWED, READ_THE_ADVISORY);
    }

    private static void requireCovered(String artifact) {
        if (!CORE.equals(artifact) && !DATABIND.equals(artifact)) {
            throw new IllegalArgumentException("not a Jackson artifact this rule covers: " + artifact);
        }
    }
}
