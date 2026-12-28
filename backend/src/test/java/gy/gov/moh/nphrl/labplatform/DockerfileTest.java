package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The backend's container image (plan M2.2), read from {@code backend/Dockerfile}: every base image is an
 * {@code eclipse-temurin} Java 21 JRE pinned by tag and digest, the image runs as a non-root user, no {@code ENV} or
 * {@code ARG} names a secret listed in {@code ENVIRONMENT.md} (and no instruction names one at all), no instruction
 * sets a Spring profile, and there is no {@code HEALTHCHECK} (the orchestrator probes liveness and readiness). Every
 * {@code ENTRYPOINT} passes {@value #NO_CORE_DUMP} to the Java runtime before {@code -jar}, and no instruction turns the
 * core dump back on (privacy review of unit M2-U2a, round 2: a core file holds the whole memory of the process).
 *
 * <p>Instructions are read the way Docker reads them: comment lines are dropped and a line ending in a backslash is
 * joined to the next. Names are compared in lower case without dots, dashes and underscores (the spellings Spring Boot
 * binds to the same setting), as in {@link CommittedSecretsScanTest}. {@link #thePlantedViolationsAreFound} proves the
 * same checks find each violation.
 */
class DockerfileTest {

    static final String DOCKERFILE = "Dockerfile";

    /** {@code FROM eclipse-temurin:<tag>@sha256:<digest> [AS name]}, the tag a Java 21 JRE. */
    private static final Pattern PINNED_BASE = Pattern.compile(
            "^FROM\\s+eclipse-temurin:(21[0-9A-Za-z._-]*-jre[0-9A-Za-z._-]*)@sha256:[0-9a-f]{64}(\\s+AS\\s+\\S+)?$",
            Pattern.CASE_INSENSITIVE);

    /** The Java runtime's option that stops its own core dump on a crash; in the exec form, before {@code -jar}. */
    static final String NO_CORE_DUMP = "-XX:-CreateCoredumpOnCrash";

    /** The option that turns it back on, refused in any instruction (an ENV such as JAVA_TOOL_OPTIONS included). */
    static final String CORE_DUMP_ON = "-XX:+CreateCoredumpOnCrash";

    /**
     * Never set in a deployment (ENVIRONMENT.md, privacy review of unit M2-U2c), normalised: the three options variables
     * the Java runtime prints whole on standard error ({@code javaoptions} covers {@code JDK_JAVA_OPTIONS} and
     * {@code _JAVA_OPTIONS}), and the switches that write outside the log ({@code javax.net.debug},
     * {@code spring.jpa.show-sql} and {@code hibernate.show_sql}, Java Flight Recorder).
     */
    static final List<String> OUTSIDE_THE_LOG =
            List.of("javatooloptions", "javaoptions", "javaxnetdebug", "showsql", "flightrecord");

    /** A Spring profile setting in any spelling, normalised (the property, the variable, an argument). */
    private static final String PROFILE_SETTING = "springprofiles";

    @Test
    void theDockerfileMeetsEveryRule() throws IOException {
        Path module = NoAiServiceInMvpTest.moduleDirectory();
        Set<String> secrets = CommittedSecretsScanTest.secretNames(
                Files.readString(module.resolve(CommittedSecretsScanTest.DOC), StandardCharsets.UTF_8));
        List<String> instructions = instructions(Files.readString(module.resolve(DOCKERFILE), StandardCharsets.UTF_8));

        // No assertion here prints the instructions themselves (a value written into one would be shown): counts and
        // booleans only, and the problems name keywords and keys.
        assertThat(instructions.size()).as("instructions read").isGreaterThanOrEqualTo(8);
        assertThat(problems(instructions, secrets)).isEmpty();
        // The parts the image needs, so the rules above are not met by an empty file.
        assertThat(instructions.stream().anyMatch(line -> line.startsWith("EXPOSE 8080")))
                .as("EXPOSE 8080")
                .isTrue();
        assertThat(instructions.stream().anyMatch(line -> line.startsWith("ENTRYPOINT ") && line.contains("\"java\"")))
                .as("a java ENTRYPOINT")
                .isTrue();
        assertThat(instructions.stream().anyMatch(line -> line.contains("-Djarmode=tools")))
                .as("the jar tools mode")
                .isTrue();
    }

    /**
     * The build context is the packaged jar alone (M2-U1 review, note N7a): {@code backend/.dockerignore} is exactly its
     * two rules, so no source, configuration file, {@code .env} or secrets folder can reach the image.
     */
    @Test
    void theBuildContextIsTheJarAlone() throws IOException {
        List<String> rules = Files.readAllLines(
                        NoAiServiceInMvpTest.moduleDirectory().resolve(".dockerignore"), StandardCharsets.UTF_8)
                .stream()
                .map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                .toList();

        assertThat(rules).containsExactly("**", "!target/lab-platform-*.jar");
    }

    @Test
    void thePlantedViolationsAreFound() {
        // As the secrets table of ENVIRONMENT.md names them: the variable, the file and the setting.
        Set<String> secrets = Set.of(
                "JWT_SECRET",
                "labplatform.security.jwt-secret",
                "SPRING_DATASOURCE_PASSWORD",
                "spring.datasource.password");
        String planted = """
                # A comment naming JWT_SECRET is not an instruction.
                FROM eclipse-temurin:21-jre AS build
                FROM eclipse-temurin:21.0.1_12-jre-noble@sha256:0123
                FROM eclipse-temurin:17.0.1_12-jre-noble@sha256:%1$s
                ENV LABPLATFORM_SECURITY_JWTSECRET=planted \\
                    OTHER=1
                ARG SPRING_DATASOURCE_PASSWORD
                ENV SPRING_PROFILES_ACTIVE=prod
                ENTRYPOINT ["java", "-Dspring.profiles.include=prod", "-jar", "application.jar"]
                HEALTHCHECK CMD true
                USER root
                """.formatted("a".repeat(64));

        assertThat(problems(instructions(planted), secrets))
                .containsExactlyInAnyOrder(
                        "base image not pinned by tag and digest to an eclipse-temurin 21 JRE:"
                                + " FROM eclipse-temurin:21-jre AS build",
                        "base image not pinned by tag and digest to an eclipse-temurin 21 JRE:"
                                + " FROM eclipse-temurin:21.0.1_12-jre-noble@sha256:0123",
                        "base image not pinned by tag and digest to an eclipse-temurin 21 JRE:"
                                + " FROM eclipse-temurin:17.0.1_12-jre-noble@sha256:" + "a".repeat(64),
                        "ENV or ARG names a secret: LABPLATFORM_SECURITY_JWTSECRET",
                        "ENV or ARG names a secret: SPRING_DATASOURCE_PASSWORD",
                        "an instruction names a secret: ENV",
                        "an instruction names a secret: ARG",
                        "an instruction sets a Spring profile: ENV",
                        "an instruction sets a Spring profile: ENTRYPOINT",
                        "the ENTRYPOINT does not pass -XX:-CreateCoredumpOnCrash before -jar",
                        "a HEALTHCHECK instruction",
                        "the last USER is root or missing");

        String noUser = "FROM eclipse-temurin:21.0.1_12-jre-noble@sha256:" + "b".repeat(64) + "\nEXPOSE 8080\n";
        assertThat(problems(instructions(noUser), secrets)).containsExactly("the last USER is root or missing");
        String rootById = noUser + "USER 10001\nUSER 0:0\n";
        assertThat(problems(instructions(rootById), secrets)).containsExactly("the last USER is root or missing");
        String nonRoot = noUser + "USER 10001:10001\n";
        assertThat(problems(instructions(nonRoot), secrets)).isEmpty();

        // The core dump: the option after -jar is a program argument, not the runtime's; the shell form is not read;
        // turning it back on anywhere is refused; the exec form with the option before -jar passes.
        String noCoreDumpMissing = nonRoot + "ENTRYPOINT [\"java\", \"-jar\", \"/application/application.jar\"]\n";
        assertThat(problems(instructions(noCoreDumpMissing), secrets))
                .containsExactly("the ENTRYPOINT does not pass -XX:-CreateCoredumpOnCrash before -jar");
        String afterJar = nonRoot
                + "ENTRYPOINT [\"java\", \"-jar\", \"/application/application.jar\", \"-XX:-CreateCoredumpOnCrash\"]\n";
        assertThat(problems(instructions(afterJar), secrets))
                .containsExactly("the ENTRYPOINT does not pass -XX:-CreateCoredumpOnCrash before -jar");
        String shellForm = nonRoot + "ENTRYPOINT java -XX:-CreateCoredumpOnCrash -jar /application/application.jar\n";
        assertThat(problems(instructions(shellForm), secrets))
                .containsExactly("the ENTRYPOINT does not pass -XX:-CreateCoredumpOnCrash before -jar");
        String turnedOn = nonRoot
                + "ENV JAVA_TOOL_OPTIONS=-XX:+CreateCoredumpOnCrash\n"
                + "ENTRYPOINT [\"java\", \"-XX:-CreateCoredumpOnCrash\", \"-jar\", \"/application/application.jar\"]\n";
        assertThat(problems(instructions(turnedOn), secrets))
                .containsExactlyInAnyOrder(
                        "an instruction turns the core dump on: ENV",
                        "an instruction names an option variable or a switch that writes outside the log: ENV");

        // Never set: each options variable and each switch that writes outside the log, alone, in any spelling.
        String outside = "an instruction names an option variable or a switch that writes outside the log: ";
        for (String instruction : List.of(
                "ENV JAVA_TOOL_OPTIONS=-Xmx512m",
                "ENV JDK_JAVA_OPTIONS=-Xmx512m",
                "ENV _JAVA_OPTIONS=-Xmx512m",
                "ENV SPRING_JPA_SHOW_SQL=true",
                "ENV SPRING_JPA_PROPERTIES_HIBERNATE_SHOW_SQL=true",
                "ENTRYPOINT [\"java\", \"-XX:-CreateCoredumpOnCrash\", \"-Djavax.net.debug=all\", \"-jar\","
                        + " \"/application/application.jar\"]",
                "ENTRYPOINT [\"java\", \"-XX:-CreateCoredumpOnCrash\", \"-XX:StartFlightRecording\", \"-jar\","
                        + " \"/application/application.jar\"]",
                "ENTRYPOINT [\"java\", \"-XX:-CreateCoredumpOnCrash\", \"-jar\", \"/application/application.jar\","
                        + " \"--spring.jpa.show-sql=true\"]")) {
            String keyword = instruction.split(" ", 2)[0];
            String file = nonRoot + instruction + "\n"
                    + (keyword.equals("ENV")
                            ? "ENTRYPOINT [\"java\", \"-XX:-CreateCoredumpOnCrash\", \"-jar\","
                                    + " \"/application/application.jar\"]\n"
                            : "");
            assertThat(problems(instructions(file), secrets)).as(instruction).containsExactly(outside + keyword);
        }
        String asBuilt = nonRoot
                + "ENTRYPOINT [\"java\", \"-XX:-CreateCoredumpOnCrash\", \"-jar\", \"/application/application.jar\"]\n";
        assertThat(problems(instructions(asBuilt), secrets)).isEmpty();
    }

    /** Every broken rule, by instruction keyword (never a value). */
    static List<String> problems(List<String> instructions, Set<String> secrets) {
        Set<String> secretNames = new TreeSet<>();
        secrets.forEach(name -> secretNames.add(normalised(name)));
        List<String> problems = new ArrayList<>();
        String lastUser = null;
        for (String line : instructions) {
            String keyword = line.split("\\s+", 2)[0].toUpperCase(Locale.ROOT);
            String arguments = line.length() > keyword.length()
                    ? line.substring(keyword.length()).strip()
                    : "";
            String normalisedLine = normalised(line);
            switch (keyword) {
                case "FROM" -> {
                    if (!PINNED_BASE.matcher(line).matches()) {
                        problems.add("base image not pinned by tag and digest to an eclipse-temurin 21 JRE: " + line);
                    }
                }
                case "ENV", "ARG" -> {
                    for (String key : keys(keyword, arguments)) {
                        if (secretNames.contains(normalised(key))) {
                            problems.add("ENV or ARG names a secret: " + key);
                        }
                    }
                }
                case "USER" -> lastUser = arguments;
                case "ENTRYPOINT" -> {
                    List<String> words = execWords(arguments);
                    int noCoreDump = words.indexOf(NO_CORE_DUMP);
                    int jar = words.indexOf("-jar");
                    if (noCoreDump < 0 || jar < 0 || noCoreDump > jar) {
                        problems.add("the ENTRYPOINT does not pass " + NO_CORE_DUMP + " before -jar");
                    }
                }
                case "HEALTHCHECK" -> problems.add("a HEALTHCHECK instruction");
                default -> {}
            }
            if (secretNames.stream().anyMatch(normalisedLine::contains)) {
                problems.add("an instruction names a secret: " + keyword);
            }
            if (line.contains(CORE_DUMP_ON)) {
                problems.add("an instruction turns the core dump on: " + keyword);
            }
            if (OUTSIDE_THE_LOG.stream().anyMatch(normalisedLine::contains)) {
                problems.add(
                        "an instruction names an option variable or a switch that writes outside the log: " + keyword);
            }
            if (normalisedLine.contains(PROFILE_SETTING)) {
                problems.add("an instruction sets a Spring profile: " + keyword);
            }
        }
        if (lastUser == null || isRoot(lastUser)) {
            problems.add("the last USER is root or missing");
        }
        return problems;
    }

    /** The keys an {@code ENV} ({@code KEY=value ...} or {@code KEY value}) or {@code ARG} ({@code KEY[=default]}) sets. */
    private static List<String> keys(String keyword, String arguments) {
        List<String> keys = new ArrayList<>();
        if (keyword.equals("ENV") && !arguments.contains("=")) {
            keys.add(arguments.split("\\s+", 2)[0]);
            return keys;
        }
        Matcher assignment = Pattern.compile("(?:^|\\s)([A-Za-z_][A-Za-z0-9_.\\-]*)(?:=|$|\\s)")
                .matcher(arguments);
        while (assignment.find()) {
            keys.add(assignment.group(1));
        }
        return keys;
    }

    /** The quoted words of an exec-form instruction ({@code ["java", "-jar", ...]}); empty for the shell form. */
    private static List<String> execWords(String arguments) {
        List<String> words = new ArrayList<>();
        if (arguments.startsWith("[")) {
            Matcher word = Pattern.compile("\"([^\"]*)\"").matcher(arguments);
            while (word.find()) {
                words.add(word.group(1));
            }
        }
        return words;
    }

    /** {@code root}, {@code 0}, or either with any group. */
    private static boolean isRoot(String user) {
        String name = user.split(":", 2)[0].strip();
        return name.isEmpty() || name.equals("root") || name.equals("0");
    }

    /** Docker's instructions: comment lines dropped, backslash continuations joined, blank lines dropped. */
    static List<String> instructions(String dockerfile) {
        List<String> instructions = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String raw : dockerfile.lines().toList()) {
            String line = raw.strip();
            if (line.startsWith("#")) {
                continue;
            }
            if (line.endsWith("\\")) {
                current.append(line, 0, line.length() - 1).append(' ');
                continue;
            }
            current.append(line);
            String instruction = current.toString().strip().replaceAll("\\s+", " ");
            if (!instruction.isEmpty()) {
                instructions.add(instruction);
            }
            current.setLength(0);
        }
        if (!current.isEmpty()) {
            instructions.add(current.toString().strip().replaceAll("\\s+", " "));
        }
        return instructions;
    }

    private static String normalised(String text) {
        return CommittedSecretsScanTest.normalised(text);
    }
}
