package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The jar the container image is built from (plan M2.2) holds no development-only library: no
 * {@code spring-boot-docker-compose} (it would try to start Docker Compose) and no {@code spring-boot-devtools} (a
 * restart class loader and dev defaults). Both are {@code optional} in the POM, which Spring Boot's repackaging leaves
 * out; this check makes that a tested fact. It also requires {@code spring-boot-jarmode-tools}, which the Dockerfile's
 * {@code -Djarmode=tools} extraction needs.
 *
 * <p>An integration test on purpose: Failsafe runs after the {@code package} phase, so the repackaged jar exists in
 * {@code target/} (a unit test runs before it). {@link #thePlantedLibrariesAreFound} proves the check finds each one.
 */
class PackagedJarIT {

    @Test
    void thePackagedJarHoldsNoDevelopmentLibrary() throws IOException {
        Path target = NoAiServiceInMvpTest.moduleDirectory().resolve("target");
        List<Path> jars;
        try (Stream<Path> files = Files.list(target)) {
            jars = files.filter(file -> {
                        String name = file.getFileName().toString();
                        return name.startsWith("lab-platform-") && name.endsWith(".jar");
                    })
                    .toList();
        }
        assertThat(jars)
                .as("the repackaged jar in target/ (run through ./mvnw verify)")
                .hasSize(1);

        List<String> libraries = libraries(jars.getFirst());
        // Not vacuous: it is the Spring Boot jar, with its libraries.
        assertThat(libraries).hasSizeGreaterThanOrEqualTo(50).anyMatch(name -> name.startsWith("spring-boot-4."));
        assertThat(problems(libraries)).isEmpty();
    }

    @Test
    void thePlantedLibrariesAreFound(@TempDir Path directory) throws IOException {
        Path planted = directory.resolve("planted.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(planted))) {
            for (String entry : List.of(
                    "BOOT-INF/lib/spring-boot-docker-compose-4.1.2.jar",
                    "BOOT-INF/lib/spring-boot-devtools-4.1.2.jar",
                    "BOOT-INF/classes/application.yaml")) {
                zip.putNextEntry(new ZipEntry(entry));
                zip.write('x');
                zip.closeEntry();
            }
        }

        assertThat(problems(libraries(planted)))
                .containsExactlyInAnyOrder(
                        "a development-only library: spring-boot-docker-compose-4.1.2.jar",
                        "a development-only library: spring-boot-devtools-4.1.2.jar",
                        "spring-boot-jarmode-tools is missing (the Dockerfile extracts the layers with it)");
        assertThat(problems(List.of("spring-boot-jarmode-tools-4.1.2.jar", "spring-boot-4.1.2.jar")))
                .isEmpty();
        assertThatThrownBy(() -> libraries(directory.resolve("missing.jar"))).isInstanceOf(IOException.class);
    }

    /** The file names under {@code BOOT-INF/lib/}. */
    static List<String> libraries(Path jar) throws IOException {
        List<String> libraries = new ArrayList<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            zip.stream()
                    .map(ZipEntry::getName)
                    .filter(name -> name.startsWith("BOOT-INF/lib/") && name.length() > "BOOT-INF/lib/".length())
                    .map(name -> name.substring("BOOT-INF/lib/".length()))
                    .forEach(libraries::add);
        }
        return libraries;
    }

    static List<String> problems(List<String> libraries) {
        List<String> problems = new ArrayList<>();
        for (String library : libraries) {
            if (library.startsWith("spring-boot-docker-compose") || library.startsWith("spring-boot-devtools")) {
                problems.add("a development-only library: " + library);
            }
        }
        if (libraries.stream().noneMatch(name -> name.startsWith("spring-boot-jarmode-tools"))) {
            problems.add("spring-boot-jarmode-tools is missing (the Dockerfile extracts the layers with it)");
        }
        return problems;
    }
}
