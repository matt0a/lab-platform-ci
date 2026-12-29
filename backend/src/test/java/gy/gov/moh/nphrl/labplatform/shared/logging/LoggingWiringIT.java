package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.ProfileFilesWithoutDotEnv;
import gy.gov.moh.nphrl.labplatform.shared.logging.LoggingWiring.Description;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The comparison of change (e) in a process (main-application plan, Amendment 22, step M2.6k): the two logging
 * configurations of one JVM, compared by {@link LoggingWiring}'s contract. A comparison inside a shared test JVM could
 * see another test's configuration (fact 6), so it is made in a CHILD JVM, on the real global logger context:
 * {@code LoggingWiringProbe} describes it right after its first SLF4J use (the first configuration, built by logback's
 * own auto-configuration) and again while a bare {@code SpringApplication} under default properties with no
 * configuration files is open (Spring Boot's, from {@code logback-spring.xml}). The parent compares the two:
 * equal apart from N1 to N5, each of which must find exactly what it names on Spring Boot's side.
 *
 * <p>The object-map keys that only Spring Boot's side may hold are written out here, each with the line that puts it,
 * and compared with what the process shows: they are not taken from {@link LoggingWiring#SPRING_BOOT_OBJECT_KEYS},
 * which N5 itself uses, so a key added to that constant is not excused here (the lesson of M2.6j's review). A further
 * key seen at the gate is added here and there with its line, or reported if no line explains it.
 *
 * <p><b>The charset (plan M2.6v).</b> Both sides' console encoders write UTF-8, whatever Spring Boot's
 * {@code logging.charset.console} or the child's default charset say: {@link #aCharsetSettingOfSpringBootIsIgnored}
 * and {@link #anotherDefaultCharsetLeavesBothSidesInUtf8}. Before M2.6v, Spring Boot's side would have reported the
 * setting's charset, and with {@code -Dfile.encoding=ISO-8859-1} both sides the JVM's default; now a configuration that
 * gave the encoder either would stop the start (the encoder refuses), so these cases also fail at the exit code if a
 * charset is ever given to it again, by {@code logback-spring.xml} or by the first configuration.
 *
 * <p>No failure message holds a child's whole output: only the differences (item names and their descriptions, which
 * hold class names, names, states, levels, the pattern and the charset) and the last lines of standard error.
 */
class LoggingWiringIT {

    static final String PROBE = "gy.gov.moh.nphrl.labplatformtest.wiring.LoggingWiringProbe";

    /** The probe's two files (its constants, written out: the probe's package is not this one's). */
    static final String FIRST = "wiring-first.properties";

    static final String SPRING_BOOT = "wiring-spring-boot.properties";

    /**
     * The object-map keys only Spring Boot's side holds after a bare start, each with the line that puts it (Spring
     * Boot 4.1.2 and logback-core 1.5.38):
     *
     * <ul>
     *   <li>{@code org.springframework.core.env.Environment}: {@code LogbackLoggingSystem.putInitializationContextObjects},
     *       line 350;
     *   <li>{@code org.springframework.boot.logging.LoggingSystem}: {@code LogbackLoggingSystem.markAsInitialized}, line
     *       458;
     *   <li>{@code SAFE_JORAN_CONFIGURATION}: {@code GenericXMLConfigurator.registerSafeConfiguration}, line 267.
     * </ul>
     *
     * Not expected: {@code CONFIGURATION_WATCH_LIST}, which Joran puts only for {@code scan="true"}
     * ({@code ConfigurationModelHandler}, lines 89 to 91; {@code logback-spring.xml} has no {@code scan}); Spring Boot's
     * AOT contribution and its {@code PATTERN_RULE_REGISTRY} ({@code SpringBootJoranConfigurator}, lines 129 and 387),
     * which are put only while AOT processing runs. {@code EVALUATOR_MAP} is on both sides ({@code LoggerContext}, lines
     * 83 and 378) and the conversion registry is described by its words.
     */
    static final List<String> SPRING_BOOT_ONLY_OBJECT_KEYS = List.of(
            "org.springframework.core.env.Environment",
            "org.springframework.boot.logging.LoggingSystem",
            "SAFE_JORAN_CONFIGURATION");

    @Test
    void theFirstConfigurationAndSpringBootsAreEqualApartFromN1ToN5(@TempDir Path directory) throws Exception {
        Path child = Files.createDirectories(directory.resolve("child"));
        ChildJvm.Run run = probe(child, List.of(), List.of());
        assertThat(run.exitCode())
                .as("exit code; %s", ChildJvm.tail(run.stderr(), 25, List.of()))
                .isZero();

        Description first = read(child.resolve(FIRST));
        Description springBoot = read(child.resolve(SPRING_BOOT));

        // Not vacuous: each side was described, with its chain, and the raw descriptions differ (N1 to N5 are there).
        assertThat(first.items())
                .as("the first configuration's description")
                .containsKey("topology.loggersWithAppenders");
        assertThat(first.get("logger[ROOT].appenders")).isEqualTo("[REDACTING]");
        assertThat(springBoot.get("logger[ROOT].appenders")).isEqualTo("[REDACTING]");
        assertThat(LoggingWiring.differences(first, springBoot))
                .as("without the normalisations the two sides differ")
                .isNotEmpty();

        // N5's keys, as the process shows them, against the keys written out above with their lines.
        assertThat(objectKeysOnlyIn(springBoot, first))
                .as("object-map keys only Spring Boot's side holds")
                .containsExactlyInAnyOrderElementsOf(SPRING_BOOT_ONLY_OBJECT_KEYS);

        // The contract: equal apart from N1 to N5, each found exactly as it names (a missing one is a difference).
        assertThat(LoggingWiring.differencesFromSpringBoot(first, springBoot))
                .as("differences of the two configurations after N1 to N5")
                .isEmpty();
    }

    /**
     * Spring Boot's {@code logging.charset.console} given another charset (plan M2.6v): it has no effect, so the start
     * succeeds and both encoders write UTF-8. Before M2.6v, Spring Boot's side would have reported {@code windows-1252}.
     */
    @Test
    void aCharsetSettingOfSpringBootIsIgnored(@TempDir Path directory) throws Exception {
        assertBothSidesInUtf8(directory, List.of(), List.of("--logging.charset.console=windows-1252"));
    }

    /**
     * The child JVM's default charset and its standard streams' charsets set to ISO-8859-1 (which JDK 21 accepts for
     * {@code file.encoding}, though outside its documented values): both encoders still write UTF-8. Before M2.6v both
     * sides would have taken ISO-8859-1 (the first configuration and Spring Boot both fall back to the JVM's default
     * when there is no console). This is the case the amendment named as able to tell a charset given back to the first
     * configuration (round 2, finding 10); it is planned here.
     */
    @Test
    void anotherDefaultCharsetLeavesBothSidesInUtf8(@TempDir Path directory) throws Exception {
        assertBothSidesInUtf8(
                directory,
                List.of("-Dfile.encoding=ISO-8859-1", "-Dstdout.encoding=ISO-8859-1", "-Dstderr.encoding=ISO-8859-1"),
                List.of());
    }

    /** The probe with {@code jvmOptions} and {@code extraArguments}: exit 0, both charsets UTF-8, only N1 to N5. */
    private static void assertBothSidesInUtf8(Path directory, List<String> jvmOptions, List<String> extraArguments)
            throws Exception {
        Path child = Files.createDirectories(directory.resolve("child"));
        ChildJvm.Run run = probe(child, jvmOptions, extraArguments);
        assertThat(run.exitCode())
                .as("exit code; %s", ChildJvm.tail(run.stderr(), 25, List.of()))
                .isZero();
        Description first = read(child.resolve(FIRST));
        Description springBoot = read(child.resolve(SPRING_BOOT));
        String charsetItem = "appender[ROOT/REDACTING/CONSOLE].encoder.charset";
        assertThat(first.get(charsetItem))
                .as("the first configuration's charset")
                .isEqualTo("UTF-8");
        assertThat(springBoot.get(charsetItem)).as("Spring Boot's charset").isEqualTo("UTF-8");
        assertThat(LoggingWiring.differencesFromSpringBoot(first, springBoot))
                .as("differences of the two configurations after N1 to N5")
                .isEmpty();
    }

    /**
     * The probe in a child JVM: no configuration files, no Compose; the description files go to {@code directory}.
     * {@code jvmOptions} and {@code extraArguments} are plain settings, never markers.
     */
    private static ChildJvm.Run probe(Path directory, List<String> jvmOptions, List<String> extraArguments)
            throws Exception {
        // DotEnvStandInScanTest's rule: the configuration name is joined alone, in an add(...) of the argument list.
        List<String> arguments = new ArrayList<>();
        arguments.add("--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES);
        // No configuration file is loaded, so application.yaml's "compose: enabled: false" is not either.
        arguments.add("--spring.docker.compose.enabled=false");
        arguments.addAll(extraArguments);
        return ChildJvm.run(directory, ChildJvm.classPath(entry -> false), jvmOptions, Map.of(), PROBE, arguments);
    }

    /** A description file written by the probe ({@link Properties#store}). */
    private static Description read(Path file) throws IOException {
        assertThat(file).as("the probe wrote %s", file.getFileName()).exists();
        Properties items = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            items.load(in);
        }
        TreeMap<String, String> map = new TreeMap<>();
        items.forEach((key, value) -> map.put((String) key, (String) value));
        return new Description(map);
    }

    /** The object-map keys of {@code side} that {@code other} does not hold. */
    private static List<String> objectKeysOnlyIn(Description side, Description other) {
        TreeSet<String> keys = new TreeSet<>();
        for (String item : side.items().keySet()) {
            if (item.startsWith("object[") && !other.items().containsKey(item)) {
                keys.add(item.substring("object[".length(), item.length() - 1));
            }
        }
        return List.copyOf(keys);
    }
}
