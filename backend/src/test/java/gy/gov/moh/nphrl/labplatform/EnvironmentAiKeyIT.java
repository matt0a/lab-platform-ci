package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * An {@code ANTHROPIC_API_KEY} has no effect on the MVP build and is never printed (plan D110, "S3.12 removed from
 * the MVP build", row 7): neither in the process environment (every profile) nor in a {@code .env} file the demo
 * profile imports.
 *
 * <p>A JVM cannot set its own environment variables, so each case starts a separate child JVM
 * ({@link EnvironmentAiKeyProbe}) with an environment built here: the inherited one minus every {@code ANTHROPIC*},
 * {@code LABPLATFORM_*}, {@code SPRING_*} and {@code LOGGING_*} name, {@code JWT_SECRET}, {@code SEED_USER_PASSWORD}
 * and the JVM option variables {@code JDK_JAVA_OPTIONS}, {@code JAVA_TOOL_OPTIONS} and {@code _JAVA_OPTIONS}, plus
 * this test's database and synthetic values. The key is a fresh synthetic marker per run ({@code d110-marker-<uuid>}),
 * never a real key. The child's class path is this JVM's without {@code spring-boot-devtools} (which would read the
 * developer's own devtools property files at the highest precedence, and restart {@code main} in a second thread);
 * {@code -Dspring.devtools.restart.enabled=false} stays as a second guard, and the probe refuses to run if devtools
 * is still loadable. The child never reads the developer's {@code .env}: it runs in a temporary directory, and the
 * dev and demo profiles are loaded without their {@code .env} import ({@link ProfileFilesWithoutDotEnv}), except in
 * the {@code .env} case, which imports a synthetic {@code .env} this test writes. The child also checks its started
 * environment ({@link ProfileFilesWithoutDotEnv#fromDotEnv}): nothing from a {@code .env} in the other cases, and the
 * synthetic one seen in the {@code .env} case.
 *
 * <p>Each case checks the exit code (each failure has its own, named by {@link EnvironmentAiKeyProbe#meaning}; 10
 * means the child halted itself at its own time limit, just below this test's wait), that standard output holds Spring Boot's
 * {@code Started LabPlatformApplication} line and after it the probe's closing line (so the whole run was captured),
 * and that neither output file holds the marker, "anthropic" or "question box". The control case prints the key on
 * purpose, through logging and to standard error, and must be found in both files: the search can fail.
 */
@Testcontainers
class EnvironmentAiKeyIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private static final String JWT_SECRET = "fake-test-only-environment-ai-key-it-jwt-secret-0000000";
    private static final String SEED_PASSWORD = "fake-test-only-environment-ai-key-it-password";
    private static final String STARTED = "Started LabPlatformApplication";
    private static final long TIMEOUT_SECONDS = 180;

    @ParameterizedTest
    @ValueSource(strings = {"default", "ci", "demo", "dev"})
    void aKeyInTheProcessEnvironmentHasNoEffectAndIsNeverPrinted(String profile, @TempDir Path directory)
            throws Exception {
        String marker = marker();

        ChildRun run = runChild(directory, directory, "check", profile, marker);

        assertCleanRun(run, marker);
    }

    @Test
    void aKeyInTheDotEnvTheDemoProfileImportsHasNoEffectAndIsNeverPrinted(@TempDir Path directory) throws Exception {
        String marker = marker();
        Path workingDirectory = Files.createDirectories(directory.resolve("backend"));
        // The demo profile imports optional:file:../.env[.properties], relative to the working directory.
        Files.writeString(
                directory.resolve(".env"),
                String.join(
                        "\n",
                        EnvironmentAiKeyProbe.KEY + "=" + marker,
                        "JWT_SECRET=" + JWT_SECRET,
                        "SEED_USER_PASSWORD=" + SEED_PASSWORD,
                        ""),
                StandardCharsets.US_ASCII);

        ChildRun run = runChild(directory, workingDirectory, "dotenv", "demo", marker);

        assertCleanRun(run, marker);
    }

    /** The probe prints the key on purpose: the search of both output files finds it, so it can fail. */
    @Test
    void aPrintedKeyWouldBeFoundInBothOutputFiles(@TempDir Path directory) throws Exception {
        String marker = marker();

        ChildRun run = runChild(directory, directory, "control", "demo", marker);

        assertRanThrough(run);
        assertThat(run.stdout()).as("standard output of the control case").contains(marker);
        assertThat(run.stderr()).as("standard error of the control case").contains(marker);
    }

    private static String marker() {
        return "d110-marker-" + UUID.randomUUID();
    }

    private static void assertCleanRun(ChildRun run, String marker) {
        assertRanThrough(run);
        for (Map.Entry<String, String> output : Map.of("standard output", run.stdout(), "standard error", run.stderr())
                .entrySet()) {
            String lower = output.getValue().toLowerCase(Locale.ROOT);
            assertThat(output.getValue()).as(output.getKey() + " holds the key").doesNotContain(marker);
            assertThat(lower).as(output.getKey() + " names anthropic").doesNotContain("anthropic");
            assertThat(lower).as(output.getKey() + " names the question box").doesNotContain("question box");
        }
    }

    private static void assertRanThrough(ChildRun run) {
        assertThat(run.exitCode())
                .as(
                        "child exit code %d (%s)%nstandard output:%n%s%nstandard error:%n%s",
                        run.exitCode(), EnvironmentAiKeyProbe.meaning(run.exitCode()), run.stdout(), run.stderr())
                .isZero();
        int started = run.stdout().indexOf(STARTED);
        assertThat(started).as("the Started line in standard output").isNotNegative();
        assertThat(run.stdout().indexOf(EnvironmentAiKeyProbe.CLOSED_LINE, started))
                .as("the probe's closing line after the Started line")
                .isGreaterThan(started);
    }

    private record ChildRun(int exitCode, String stdout, String stderr) {}

    private static ChildRun runChild(Path directory, Path workingDirectory, String mode, String profile, String marker)
            throws Exception {
        Path out = directory.resolve("child-stdout.txt");
        Path err = directory.resolve("child-stderr.txt");
        // The class path goes in a JDK argument file, not on the command line (Windows limits a command line to
        // 32,767 characters). Inside a quoted argument-file value a backslash is an escape, so it is doubled.
        Path arguments = directory.resolve("child-java-arguments.txt");
        String classPath = childClassPath().replace("\\", "\\\\").replace("\"", "\\\"");
        // The launcher reads an argument file in the platform's native encoding.
        String nativeEncoding = System.getProperty("native.encoding");
        Charset launcherCharset = nativeEncoding == null ? Charset.defaultCharset() : Charset.forName(nativeEncoding);
        // The child reads no real secrets directory either (M2-U1 review, note N2): the same folder that does not exist
        // as this test's own (set by Failsafe), or one under this test's temporary directory.
        String secretsDirectory = System.getProperty(
                        "LABPLATFORM_SECRETS_DIR",
                        directory.resolve("no-secrets-directory").toAbsolutePath() + "/")
                .replace("\\", "\\\\")
                .replace("\"", "\\\"");
        Files.writeString(
                arguments,
                "-Xmx512m\n-Dspring.devtools.restart.enabled=false\n-DLABPLATFORM_SECRETS_DIR=\"" + secretsDirectory
                        + "\"\n-cp \"" + classPath + "\"\n",
                launcherCharset);

        ProcessBuilder builder = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "@" + arguments.toAbsolutePath(),
                EnvironmentAiKeyProbe.class.getName(),
                mode,
                profile,
                marker);
        Map<String, String> environment = builder.environment();
        environment.keySet().removeIf(name -> {
            String upper = name.toUpperCase(Locale.ROOT);
            return upper.startsWith("ANTHROPIC")
                    || upper.startsWith("LABPLATFORM_")
                    || upper.startsWith("SPRING_")
                    || upper.startsWith("LOGGING_")
                    || upper.equals("JWT_SECRET")
                    || upper.equals("SEED_USER_PASSWORD")
                    || upper.equals("JDK_JAVA_OPTIONS")
                    || upper.equals("JAVA_TOOL_OPTIONS")
                    || upper.equals("_JAVA_OPTIONS");
        });
        environment.put("SPRING_DATASOURCE_URL", POSTGRES.getJdbcUrl());
        environment.put("SPRING_DATASOURCE_USERNAME", POSTGRES.getUsername());
        environment.put("SPRING_DATASOURCE_PASSWORD", POSTGRES.getPassword());
        if (!mode.equals("dotenv")) {
            environment.put(EnvironmentAiKeyProbe.KEY, marker);
            environment.put("JWT_SECRET", JWT_SECRET);
            environment.put("SEED_USER_PASSWORD", SEED_PASSWORD);
        }
        builder.directory(workingDirectory.toFile());
        builder.redirectOutput(out.toFile()).redirectError(err.toFile());

        Process process = builder.start();
        try {
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor(30, TimeUnit.SECONDS);
                throw new AssertionError("The child JVM (" + mode + ", " + profile + ") did not finish in "
                        + TIMEOUT_SECONDS + " seconds.\nstandard output:\n" + read(out) + "\nstandard error:\n"
                        + read(err));
            }
            return new ChildRun(process.exitValue(), read(out), read(err));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    /** This JVM's class path without spring-boot-devtools (see the class doc). */
    private static String childClassPath() {
        List<String> entries = Arrays.stream(
                        System.getProperty("java.class.path").split(File.pathSeparator))
                .filter(entry -> !entry.isBlank())
                .toList();
        List<String> kept = entries.stream()
                .filter(entry -> {
                    Path name = Path.of(entry).getFileName();
                    return name == null || !name.toString().startsWith("spring-boot-devtools");
                })
                .toList();
        assertThat(kept)
                .as("the test class path holds the application")
                .anyMatch(
                        entry -> entry.replace('\\', '/').replaceAll("/+$", "").endsWith("target/classes"));
        return kept.stream().collect(Collectors.joining(File.pathSeparator));
    }

    /** Bytes as ISO-8859-1: never fails on the child's console encoding; every searched token is ASCII. */
    private static String read(Path file) throws IOException {
        return Files.exists(file) ? new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1) : "";
    }
}
