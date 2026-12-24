package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ConfiguratorRank;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Marker;
import gy.gov.moh.nphrl.labplatformtest.first.FailedConfigLoadProbe;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The first configuration in the packaged jar (main-application plan, Amendment 22, step M2.6m). An integration test on
 * purpose, as {@code PackagedJarIT}: Failsafe runs after the {@code package} phase, and the test FAILS, not skips, if
 * no jar is found.
 *
 * <ul>
 *   <li><b>The packaged route, in a process.</b> The built jar is started as {@code java -jar} starts it: on its own
 *       class path, through the main class its manifest names (the launcher), so logback is loaded by the launcher's
 *       class loader, which also sees {@code BOOT-INF/classes} (fact 11). The configuration name holds a marker and
 *       {@code *} (fact 10's failure, no database needed). The "Application run failed" line is in the console
 *       pattern's shape, a line holds the exception's class name and {@code [message withheld]}, no line is in
 *       {@code TTLLLayout}'s shape, and neither marker is printed: a positive signature only the first configuration can
 *       print, since Spring Boot's own configuration is never loaded on that path.
 *   <li><b>The jar's providers</b>, exactly as change (g) says: {@code BOOT-INF/classes} names the application's
 *       provider once (and holds the descriptor exactly once), the nested {@code spring-boot-4.1.2.jar} names Spring
 *       Boot's, no other nested jar names any. The ranks are read from the same classes on the test class path.
 * </ul>
 *
 * The packaged route's control is the class-folder route's control ({@code FirstConfigurationIT}), plus the planted
 * faults at the gate; rewriting the jar here would test this class's zip writing more than the product.
 */
@MarkerBoundary
class FirstConfigurationPackagedIT {

    static final String DESCRIPTOR = "META-INF/services/ch.qos.logback.classic.spi.Configurator";

    static final String APPLICATION_DESCRIPTOR = "BOOT-INF/classes/" + DESCRIPTOR;

    /** The packaged Spring Boot jar; its name carries the version (4.1.4 since plan Amendment 24, step F.1). */
    static final String SPRING_BOOT_JAR = "BOOT-INF/lib/spring-boot-4.1.4.jar";

    static final String SPRING_BOOT_PROVIDER = "org.springframework.boot.logging.logback.RootLogLevelConfigurator";

    /**
     * The configuration name reaches the child as an environment variable, not on its command line: a plain or
     * identifier-shaped marker never goes on a child's command line (check 4).
     */
    static final String CONFIG_NAME_VARIABLE = "SPRING_CONFIG_NAME";

    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;]*m");

    private static final String EXCEPTION = IllegalStateException.class.getName();

    // ==== The packaged route, in a process ====

    @ParameterizedTest
    @ValueSource(strings = {FailedConfigLoadProbe.PLAIN, FailedConfigLoadProbe.IDENTIFIER})
    void thePackagedJarPrintsAFailedConfigurationLoadThroughTheFirstConfiguration(String kind, @TempDir Path directory)
            throws Exception {
        Path jar = packagedJar();
        String mainClass;
        try (JarFile file = new JarFile(jar.toFile())) {
            mainClass = file.getManifest().getMainAttributes().getValue("Main-Class");
        }
        assertThat(mainClass).as("the jar's launcher").startsWith("org.springframework.boot.loader.");
        Marker name = FailedConfigLoadProbe.name(kind);

        ChildJvm.Run run = ChildJvm.run(
                directory, jar.toAbsolutePath().toString(), List.of(), configurationName(name), mainClass, List.of());

        String output = ANSI.matcher(run.all()).replaceAll("");
        assertThat(run.exitCode())
                .as("the start fails on the configuration name")
                .isNotZero();
        MarkerAssertions.lacks(output, name);
        assertThat(output.lines().anyMatch(line -> CONSOLE.matcher(line).matches()))
                .as("\"Application run failed\" in the console pattern's shape")
                .isTrue();
        assertThat(output.lines()
                        .anyMatch(line ->
                                line.contains(EXCEPTION) && line.contains(RedactedThrowableProxy.MESSAGE_WITHHELD)))
                .as("a line with %s and %s", EXCEPTION, RedactedThrowableProxy.MESSAGE_WITHHELD)
                .isTrue();
        assertThat(output.lines().noneMatch(line -> TTLL.matcher(line).find()))
                .as("no line in TTLLLayout's shape: logback's BasicConfigurator never ran")
                .isTrue();
    }

    /** {@code SpringApplication}'s failure line in the console pattern (as {@code FirstConfigurationIT}'s). */
    private static final Pattern CONSOLE = Pattern.compile(
            "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}(Z|[+-]\\d{2}:\\d{2}) +ERROR \\d+ --- \\[.*\\] \\S+ +: "
                    + Pattern.quote("Application run failed"));

    /** The start of any {@code TTLLLayout} line (logback-classic 1.5.38, {@code TTLLLayout}, lines 64 to 89). */
    private static final Pattern TTLL =
            Pattern.compile("^\\d{2}:\\d{2}:\\d{2}\\.\\d{3} \\[[^\\]]+\\] (ERROR|WARN|INFO|DEBUG|TRACE) \\S+ -");

    /** The child's environment: the configuration name, whole, by environment variable. */
    private static Map<String, String> configurationName(Marker name) {
        return Map.of(CONFIG_NAME_VARIABLE, name.boundaryText());
    }

    // ==== The jar's providers ====

    @Test
    void theJarHoldsTheDescriptorOnceAndExactlyTheTwoProviders() throws Exception {
        Map<String, List<String>> providers = providers(packagedJar());

        assertThat(providers)
                .as("the service files of the jar, by place, and the providers each names")
                .containsOnlyKeys(APPLICATION_DESCRIPTOR, SPRING_BOOT_JAR + "!/" + DESCRIPTOR)
                .containsEntry(APPLICATION_DESCRIPTOR, List.of(FirstLoggingConfigurator.class.getName()))
                .containsEntry(SPRING_BOOT_JAR + "!/" + DESCRIPTOR, List.of(SPRING_BOOT_PROVIDER));
        // The ranks, from the same classes on the test class path (change (g)): ours exactly 50, Spring Boot's none.
        assertThat(FirstLoggingConfigurator.class
                        .getAnnotation(ConfiguratorRank.class)
                        .value())
                .isEqualTo(50);
        assertThat(Class.forName(SPRING_BOOT_PROVIDER).getAnnotation(ConfiguratorRank.class))
                .isNull();
    }

    /** Not vacuous: the reader finds a provider at each kind of place, and a third one in another nested jar. */
    @Test
    void theReaderFindsEveryServiceFileOfAPlantedJar(@TempDir Path directory) throws IOException {
        Path planted = directory.resolve("planted.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(planted))) {
            put(zip, APPLICATION_DESCRIPTOR, "# a comment\n" + FirstLoggingConfigurator.class.getName() + "\n");
            put(zip, SPRING_BOOT_JAR, nested(SPRING_BOOT_PROVIDER));
            put(zip, "BOOT-INF/lib/invented-library-1.0.jar", nested("org.invented.ThirdConfigurator"));
        }

        assertThat(providers(planted))
                .containsOnlyKeys(
                        APPLICATION_DESCRIPTOR,
                        SPRING_BOOT_JAR + "!/" + DESCRIPTOR,
                        "BOOT-INF/lib/invented-library-1.0.jar!/" + DESCRIPTOR)
                .containsEntry(APPLICATION_DESCRIPTOR, List.of(FirstLoggingConfigurator.class.getName()))
                .containsEntry(
                        "BOOT-INF/lib/invented-library-1.0.jar!/" + DESCRIPTOR,
                        List.of("org.invented.ThirdConfigurator"));
    }

    // ==== Helpers ====

    /** The one repackaged jar {@code target/lab-platform-*.jar}; fails if there is none or more than one. */
    static Path packagedJar() throws IOException {
        Path target =
                Path.of(System.getProperty("basedir", "")).toAbsolutePath().resolve("target");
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

    /**
     * Every {@value #DESCRIPTOR} of {@code jar}, at its root, under {@code BOOT-INF/classes} and in each nested jar
     * (as {@code <nested jar>!/<entry>}), with the providers it names (comments and blank lines left out).
     */
    static Map<String, List<String>> providers(Path jar) throws IOException {
        Map<String, List<String>> found = new LinkedHashMap<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (ZipEntry entry : zip.stream().toList()) {
                if (entry.getName().endsWith(DESCRIPTOR)) {
                    try (InputStream in = zip.getInputStream(entry)) {
                        put(found, entry.getName(), in.readAllBytes());
                    }
                } else if (!entry.isDirectory() && entry.getName().endsWith(".jar")) {
                    try (InputStream in = zip.getInputStream(entry);
                            ZipInputStream nested = new ZipInputStream(in)) {
                        for (ZipEntry inner = nested.getNextEntry(); inner != null; inner = nested.getNextEntry()) {
                            if (inner.getName().endsWith(DESCRIPTOR)) {
                                put(found, entry.getName() + "!/" + inner.getName(), nested.readAllBytes());
                            }
                        }
                    }
                }
            }
        }
        return found;
    }

    private static void put(Map<String, List<String>> found, String place, byte[] content) {
        if (found.containsKey(place)) {
            throw new AssertionError("the service file " + place + " is in the jar more than once");
        }
        List<String> named = new ArrayList<>();
        new String(content, StandardCharsets.UTF_8)
                .lines()
                .map(line -> line.replaceFirst("#.*", "").trim())
                .filter(line -> !line.isEmpty())
                .forEach(named::add);
        found.put(place, named);
    }

    private static void put(ZipOutputStream zip, String name, String text) throws IOException {
        put(zip, name, text.getBytes(StandardCharsets.UTF_8));
    }

    private static void put(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(bytes);
        zip.closeEntry();
    }

    /** A nested jar's bytes holding one service file that names {@code provider}. */
    private static byte[] nested(String provider) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            put(zip, DESCRIPTOR, provider + "\n");
        }
        try (ZipInputStream check = new ZipInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            assertThat(check.getNextEntry()).isNotNull();
        }
        return bytes.toByteArray();
    }
}
