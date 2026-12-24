package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;

/**
 * The packaged application cannot lift the library level floor (plan M2.6f, Amendment 14, D191): the application's jar
 * under {@code target/} holds {@code logback-spring.xml}, and holds neither {@code logback-dev-debug.xml} nor the
 * development marker class {@code DevDebugMarker}, at any path: not in its own entries and not in any nested jar of
 * {@code BOOT-INF/lib/}. (Amendment 14, correction 1:) Nor, at any root of its class path, a logging configuration that
 * Spring Boot would load in place of {@code logback-spring.xml} ({@code logback.xml}, {@code logback-test.xml},
 * {@code logback.groovy} and the rest of Spring Boot's search order). An integration test on purpose, as
 * {@code PackagedJarIT}: Failsafe runs after the {@code package} phase; the test FAILS, and is not skipped, if no jar is
 * found.
 */
class PackagedApplicationHasNoDebugLiftIT {

    static final String DEVELOPMENT_CONFIGURATION = "logback-dev-debug.xml";
    static final String MARKER = "DevDebugMarker.class";

    @Test
    void thePackagedJarHoldsTheOrdinaryConfigurationAndNoMeansToLift() throws IOException {
        Path jar = PackagedLibrariesIT.packagedJar(
                NoAiServiceInMvpTest.moduleDirectory().resolve("target"));
        List<String> names = entryNames(jar);

        // Not vacuous: the application's classes and its ordinary configuration are there, and nested jars were read.
        assertThat(names)
                .contains("BOOT-INF/classes/logback-spring.xml")
                .contains("BOOT-INF/classes/gy/gov/moh/nphrl/labplatform/shared/logging/DevDebugLift.class")
                .anyMatch(name -> name.startsWith("BOOT-INF/lib/") && name.contains("!/"));
        assertThat(names).as("a development configuration").noneMatch(name -> name.endsWith(DEVELOPMENT_CONFIGURATION));
        assertThat(names).as("the development marker").noneMatch(name -> name.endsWith(MARKER));
        // Amendment 14, correction 1: no logging configuration that Spring Boot would prefer to logback-spring.xml, at
        // any root of the class path (the jar's own root, BOOT-INF/classes/, the root of each nested jar). The list is
        // the whole of Spring Boot 4.1.2's search before logback-spring.xml: LogbackLoggingSystem's standard locations,
        // then their "-spring" variants in order (AbstractLoggingSystem.getSpringConfigLocations).
        List<String> preferred = names.stream()
                .filter(name -> PREFERRED_CONFIGURATIONS.stream()
                        .anyMatch(file -> name.equals(file)
                                || name.equals("BOOT-INF/classes/" + file)
                                || name.endsWith("!/" + file)))
                .toList();
        assertThat(preferred)
                .as("a logging configuration Spring Boot would load before logback-spring.xml")
                .isEmpty();
    }

    /** Every name Spring Boot 4.1.2 looks for before {@code logback-spring.xml}, in its order. */
    static final List<String> PREFERRED_CONFIGURATIONS = List.of(
            "logback-test.groovy",
            "logback-test.xml",
            "logback.groovy",
            "logback.xml",
            "logback-test-spring.groovy",
            "logback-test-spring.xml",
            "logback-spring.groovy");

    /** Every entry name of {@code jar}, and of each nested jar as {@code <nested jar>!/<entry>}. */
    static List<String> entryNames(Path jar) throws IOException {
        List<String> names = new ArrayList<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (ZipEntry entry : zip.stream().toList()) {
                names.add(entry.getName());
                if (!entry.isDirectory() && entry.getName().endsWith(".jar")) {
                    try (InputStream in = zip.getInputStream(entry);
                            ZipInputStream nested = new ZipInputStream(in)) {
                        for (ZipEntry inner = nested.getNextEntry(); inner != null; inner = nested.getNextEntry()) {
                            names.add(entry.getName() + "!/" + inner.getName());
                        }
                    }
                }
            }
        }
        return names;
    }
}
