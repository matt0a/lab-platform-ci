package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Group;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers.Marker;
import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * A child JVM for the lift's tests (plan M2.6f), started the way {@code EnvironmentAiKeyIT} starts one: this JVM's
 * class path (filtered), in a JDK argument file because Windows limits a command line's length, a small heap, an
 * environment without the application's own variables, and the child's standard output and error read whole after it
 * ends. The child never reads a real secrets directory or the developer's {@code .env}.
 *
 * <p><b>Markers on the command line</b> (Amendment 14, correction 2, check 4 of the marker guard): the JVM options and
 * the program arguments are plain strings for settings, plus {@link Group#COMMAND_LINE} markers given as such. Before a
 * process starts, a plain string that holds the text of any other registry marker is refused with an
 * {@link IllegalArgumentException} naming the constant: a marker on the command line is printed by any line that
 * prints the command line (M2.6f's gate, second accident).
 */
@MarkerBoundary
final class ChildJvm {

    static final long TIMEOUT_SECONDS = 180;

    /** What a child printed and how it ended. */
    record Run(int exitCode, String stdout, String stderr) {

        String all() {
            return stdout + "\n" + stderr;
        }
    }

    private ChildJvm() {}

    /** This JVM's class path without {@code spring-boot-devtools}, and without the entries {@code drop} names. */
    static String classPath(Predicate<String> drop) {
        List<String> kept = Arrays.stream(System.getProperty("java.class.path").split(File.pathSeparator))
                .filter(entry -> !entry.isBlank())
                .filter(entry -> {
                    Path name = Path.of(entry).getFileName();
                    return name == null || !name.toString().startsWith("spring-boot-devtools");
                })
                .filter(drop.negate())
                .toList();
        assertThat(kept)
                .as("the class path holds the application's main classes")
                .anyMatch(entry -> normalised(entry).endsWith("target/classes"));
        return String.join(File.pathSeparator, kept);
    }

    /**
     * This JVM's class path without {@code spring-boot-devtools}, with the main output folder ({@code target/classes})
     * replaced by {@code replacement} (step M2.6l: a copy of the main output without the first configuration's service
     * descriptor). Exactly one main output entry is required before, and after the replacement exactly one main output
     * entry remains, the given one.
     */
    static String classPathWithMainOutput(Path replacement) {
        String given = replacement.toAbsolutePath().toString();
        List<String> entries = Arrays.stream(classPath(entry -> false).split(File.pathSeparator))
                .toList();
        assertThat(entries.stream().filter(ChildJvm::isMainOutput).count())
                .as("this JVM's class path holds exactly one main output folder")
                .isEqualTo(1);
        List<String> replaced = entries.stream()
                .map(entry -> isMainOutput(entry) ? given : entry)
                .toList();
        assertThat(replaced.stream()
                        .filter(entry ->
                                isMainOutput(entry) || normalised(entry).equals(normalised(given)))
                        .toList())
                .as("exactly one main output entry, the given one")
                .containsExactly(given);
        return String.join(File.pathSeparator, replaced);
    }

    /** True for the main output's entry of the class path ({@code target/classes}). */
    static boolean isMainOutput(String entry) {
        return normalised(entry).endsWith("target/classes");
    }

    /** True for the test classes' entry of the class path ({@code target/test-classes}). */
    static boolean isTestClasses(String entry) {
        return normalised(entry).endsWith("target/test-classes");
    }

    private static String normalised(String entry) {
        return entry.replace('\\', '/').replaceAll("/+$", "");
    }

    /**
     * Runs {@code mainClass} with {@code arguments} in a child JVM with {@code classPath} and the extra JVM options
     * {@code jvmOptions}; {@code environment} is added to the child's environment.
     */
    static Run run(
            Path directory,
            String classPath,
            List<String> jvmOptions,
            Map<String, String> environment,
            String mainClass,
            List<String> arguments)
            throws Exception {
        return run(directory, classPath, jvmOptions, List.of(), environment, mainClass, arguments, List.of());
    }

    /**
     * As {@link #run(Path, String, List, Map, String, List)}, with {@code markerOptions} added to the JVM options and
     * {@code markerArguments} to the program arguments: {@link Group#COMMAND_LINE} markers only, each made by
     * {@link SyntheticMarkers#systemPropertyOption} or {@link SyntheticMarkers#commandLineArgument}.
     */
    static Run run(
            Path directory,
            String classPath,
            List<String> jvmOptions,
            List<Marker> markerOptions,
            Map<String, String> environment,
            String mainClass,
            List<String> arguments,
            List<Marker> markerArguments)
            throws Exception {
        refuseMarkersIn(jvmOptions);
        refuseMarkersIn(arguments);
        requireCommandLine(markerOptions);
        requireCommandLine(markerArguments);
        Launched launched = launch(
                directory, classPath, jvmOptions, markerOptions, environment, mainClass, arguments, markerArguments);
        Process process = launched.process();
        try {
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor(30, TimeUnit.SECONDS);
                // Amendment 14, correction 1: a failure never attaches a child's whole output.
                throw new AssertionError(
                        "The child JVM did not finish in " + TIMEOUT_SECONDS + " seconds; its output is not attached.");
            }
            return new Run(process.exitValue(), read(launched.stdout()), read(launched.stderr()));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    /** How a child ended, with its two output files; nothing of them has been read into memory. */
    record Output(int exitCode, Path stdout, Path stderr) {}

    /**
     * As {@link #run(Path, String, List, Map, String, List)}, with a time-out of {@code timeoutSeconds}, for a child
     * whose output may be too large to hold (plan M2.6d1, the unprotected control, whose root logger is at TRACE): the
     * output stays in its two files, for the caller to read line by line. The command line is checked as for
     * {@link #run} (check 4 of the marker guard). On a time-out the child is destroyed and the error names the time
     * only, never the output.
     */
    static Output runToFiles(
            Path directory,
            String classPath,
            List<String> jvmOptions,
            Map<String, String> environment,
            String mainClass,
            List<String> arguments,
            long timeoutSeconds)
            throws Exception {
        refuseMarkersIn(jvmOptions);
        refuseMarkersIn(arguments);
        Launched launched =
                launch(directory, classPath, jvmOptions, List.of(), environment, mainClass, arguments, List.of());
        Process process = launched.process();
        try {
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor(30, TimeUnit.SECONDS);
                throw new AssertionError(
                        "The child JVM did not finish in " + timeoutSeconds + " seconds; its output is not attached.");
            }
            return new Output(process.exitValue(), launched.stdout(), launched.stderr());
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    /** A started child and the files its output goes to. */
    private record Launched(Process process, Path stdout, Path stderr) {}

    /**
     * Check 4 of the marker guard: a plain string that holds the text of a registry marker that is not a command-line
     * marker is refused, naming the constant (never the text).
     */
    static void refuseMarkersIn(List<String> plainStrings) {
        for (String plain : plainStrings) {
            for (Map.Entry<String, Marker> entry : SyntheticMarkers.registered().entrySet()) {
                if (entry.getValue().group() != Group.COMMAND_LINE
                        && plain.contains(entry.getValue().boundaryText())) {
                    throw new IllegalArgumentException(
                            "the synthetic marker " + entry.getKey() + " on a child's command line");
                }
            }
        }
    }

    private static void requireCommandLine(List<Marker> markers) {
        for (Marker marker : markers) {
            if (marker.group() != Group.COMMAND_LINE) {
                throw new IllegalArgumentException(
                        "only a command-line marker goes on a child's command line: " + marker.name());
            }
        }
    }

    private static Launched launch(
            Path directory,
            String classPath,
            List<String> jvmOptions,
            List<Marker> markerOptions,
            Map<String, String> environment,
            String mainClass,
            List<String> arguments,
            List<Marker> markerArguments)
            throws IOException {
        Path out = directory.resolve("child-stdout.txt");
        Path err = directory.resolve("child-stderr.txt");
        Path argumentFile = directory.resolve("child-java-arguments.txt");
        String nativeEncoding = System.getProperty("native.encoding");
        Charset launcherCharset = nativeEncoding == null ? Charset.defaultCharset() : Charset.forName(nativeEncoding);
        String secretsDirectory = System.getProperty(
                "LABPLATFORM_SECRETS_DIR",
                directory.resolve("no-secrets-directory").toAbsolutePath() + "/");
        List<String> options = new ArrayList<>(List.of(
                "-Xmx512m",
                "-Dspring.devtools.restart.enabled=false",
                "-DLABPLATFORM_SECRETS_DIR=" + quoted(secretsDirectory)));
        jvmOptions.stream().map(ChildJvm::quoted).forEach(options::add);
        for (Marker option : markerOptions) {
            options.add(quoted(option.boundaryText()));
        }
        options.add("-cp " + quoted(classPath));
        Files.writeString(argumentFile, String.join("\n", options) + "\n", launcherCharset);

        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "@" + argumentFile.toAbsolutePath(),
                mainClass));
        command.addAll(arguments);
        for (Marker argument : markerArguments) {
            command.add(argument.boundaryText());
        }
        ProcessBuilder builder = new ProcessBuilder(command);
        Map<String, String> childEnvironment = builder.environment();
        childEnvironment.keySet().removeIf(name -> {
            String upper = name.toUpperCase(Locale.ROOT);
            return upper.startsWith("LABPLATFORM_")
                    || upper.startsWith("SPRING_")
                    || upper.startsWith("LOGGING_")
                    || upper.equals("JWT_SECRET")
                    || upper.equals("SEED_USER_PASSWORD")
                    || upper.equals("JDK_JAVA_OPTIONS")
                    || upper.equals("JAVA_TOOL_OPTIONS")
                    || upper.equals("_JAVA_OPTIONS");
        });
        childEnvironment.putAll(environment);
        builder.directory(directory.toFile());
        builder.redirectOutput(out.toFile()).redirectError(err.toFile());
        return new Launched(builder.start(), out, err);
    }

    /** A value for the argument file: quoted, with a backslash and a quote escaped as the launcher reads them. */
    private static String quoted(String option) {
        int equals = option.indexOf('=');
        if (option.startsWith("-D") && equals > 0) {
            return option.substring(0, equals + 1) + "\"" + escaped(option.substring(equals + 1)) + "\"";
        }
        return option.startsWith("-") ? option : "\"" + escaped(option) + "\"";
    }

    private static String escaped(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /** Bytes as ISO-8859-1: never fails on the child's console encoding; every searched token is ASCII. */
    static String read(Path file) throws IOException {
        return Files.exists(file) ? new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1) : "";
    }

    /** Lines of {@code text} that hold {@code part}. */
    static List<String> linesWith(String text, String part) {
        return text.lines().filter(line -> line.contains(part)).collect(Collectors.toList());
    }

    /**
     * What a failure message may show of a child's output (Amendment 14, correction 1): its last {@code lines} lines,
     * without those that hold any of {@code hidden} or any of their parts, and how many were left out. Never the whole
     * output.
     */
    static String tail(String text, int lines, List<Marker> hidden) {
        // First, whatever the output: a check inside the stream below would not run for an empty output (code review of
        // M2-U2a, round 1, finding 2).
        for (Marker marker : hidden) {
            marker.expectedScrubbed();
        }
        List<String> all = text.lines().toList();
        List<String> last = all.subList(Math.max(0, all.size() - lines), all.size());
        List<String> shown = last.stream()
                .filter(line -> hidden.stream()
                        .flatMap(marker -> marker.parts().stream())
                        .noneMatch(part -> line.contains(part.boundaryText())))
                .toList();
        return "the last lines of standard error (" + (last.size() - shown.size()) + " left out for holding a value):\n"
                + String.join("\n", shown);
    }
}
