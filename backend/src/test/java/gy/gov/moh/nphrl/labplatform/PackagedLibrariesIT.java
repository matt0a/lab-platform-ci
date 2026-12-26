package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The packaged application's libraries are the reviewed ones (plan M2.6c, Amendment 13, correction 4). The table of
 * known log lines ({@code LogTextRules}) and its "left on purpose" list rest on a sweep of exactly the jars in
 * {@code BOOT-INF/lib/} on 11 Dec 2026. This test reads the PACKAGED application itself,
 * {@code target/lab-platform-*.jar} (so a jar that only packaging adds is in it, and no jar's own metadata is needed),
 * lists every entry of
 * {@code BOOT-INF/lib/} with the SHA-256 of the nested jar's bytes, and compares the list with the committed
 * {@value PackagedLibraries#LIST}. A missing, extra, renamed or changed entry fails it with what to do
 * ({@link PackagedLibraries#WHAT_TO_DO}). Jars on the class path for tests only are not in the jar and not in the list.
 *
 * <p>An integration test on purpose, as {@code PackagedJarIT}: Failsafe runs after the {@code package} phase, so the
 * repackaged jar exists; if it does not, the test FAILS (it does not skip).
 *
 * <p><b>What this is and is not.</b> It forces an inventory REVIEW whenever anything in the packaged class path
 * changes, a changed build of the same version included. The reading of the changed library's sources is a procedure carried
 * out by a person or a reviewer, recorded in the evidence folder; this test cannot check that it was done well.
 */
class PackagedLibrariesIT {

    @Test
    void thePackagedLibrariesAreTheReviewedOnes() throws IOException {
        Path module = NoAiServiceInMvpTest.moduleDirectory();
        Path jar = packagedJar(module.resolve("target"));
        Path list = module.resolve(PackagedLibraries.LIST);
        assertThat(list)
                .as(
                        "the reviewed inventory %s; write it from a real build as PackagedLibraries' Javadoc says",
                        PackagedLibraries.LIST)
                .isRegularFile();

        List<PackagedLibraries.Entry> packaged = PackagedLibraries.read(jar);
        List<PackagedLibraries.Entry> reviewed =
                PackagedLibraries.parse(Files.readString(list, StandardCharsets.UTF_8));

        // Not vacuous: it is the Spring Boot jar, with its libraries.
        assertThat(packaged)
                .hasSizeGreaterThanOrEqualTo(100)
                .anyMatch(entry -> entry.fileName().startsWith("spring-boot-4."));
        assertThat(PackagedLibraries.compare(reviewed, packaged))
                .as(PackagedLibraries.WHAT_TO_DO)
                .isEmpty();
    }

    /** The one repackaged jar in {@code target/}; fails if there is none or more than one. */
    static Path packagedJar(Path target) throws IOException {
        assertThat(target)
                .as("target/ (run through ./mvnw verify, which packages before the integration tests)")
                .isDirectory();
        List<Path> jars;
        try (Stream<Path> files = Files.list(target)) {
            jars = files.filter(file -> {
                        String name = file.getFileName().toString();
                        return name.startsWith("lab-platform-") && name.endsWith(".jar");
                    })
                    .toList();
        }
        assertThat(jars).as("the repackaged jar target/lab-platform-*.jar").hasSize(1);
        return jars.getFirst();
    }
}
