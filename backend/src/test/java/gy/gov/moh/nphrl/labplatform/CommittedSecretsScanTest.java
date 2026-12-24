package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.env.PropertiesPropertySourceLoader;
import org.springframework.boot.env.PropertySourceLoader;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.FileSystemResource;

/**
 * No configuration file in the repository holds a value for a secret (plan M2.1). The secrets are the names in the
 * "Variable", "File" and "Setting" columns of the table under {@code ## Secrets} in {@code backend/ENVIRONMENT.md}.
 *
 * <p>Every {@code .yaml}, {@code .yml} and {@code .properties} file under {@code src/main/resources} and
 * {@code src/test/resources}, at any depth, is loaded with Spring Boot's own loaders, so a nested YAML key is seen as
 * well as a flat one. A property is a secret when its name, in lower case and without dots, dashes and underscores,
 * equals a secret's name treated the same way: so {@code labplatform.security.jwt-secret},
 * {@code labplatform.security.jwtSecret}, {@code LABPLATFORM_SECURITY_JWTSECRET} and a top-level {@code JWT_SECRET} key
 * (which would feed the {@code ${JWT_SECRET:}} placeholder) are all caught. Its value is allowed only when it is
 * blank, or a placeholder without a default or with an empty one (such as {@code ${JWT_SECRET:}}), or, in test resources
 * only, a made-up test value starting {@value #TEST_ONLY_PREFIX} (such as {@code application-test.yaml}'s fake token
 * key).
 *
 * <p>A finding names the file and the property, never the value. The scan refuses a directory without
 * {@code ENVIRONMENT.md} and the two roots, and a secrets table it cannot read, and it asserts what it visited, so it
 * cannot pass by scanning nothing. {@link #theScanFindsPlantedSecrets} proves the same scanner finds every form above.
 */
class CommittedSecretsScanTest {

    static final String DOC = "ENVIRONMENT.md";
    static final String MAIN_RESOURCES = "src/main/resources";
    static final String TEST_RESOURCES = "src/test/resources";

    /** Made-up test values start with this; allowed in test resources only. */
    static final String TEST_ONLY_PREFIX = "fake-test-only-";

    /** A placeholder with no default ({@code ${NAME}}) or an empty one ({@code ${NAME:}}). */
    private static final Pattern PLACEHOLDER_WITHOUT_DEFAULT = Pattern.compile("^\\$\\{[A-Za-z0-9_.\\-\\[\\]]+:?\\}$");

    private static final Pattern CODE = Pattern.compile("`([^`]+)`");

    @Test
    void theSecretsTableNamesTheKnownSecrets() {
        Set<String> secrets =
                secretNames(read(NoAiServiceInMvpTest.moduleDirectory().resolve(DOC)));

        assertThat(secrets)
                .contains(
                        "JWT_SECRET",
                        "labplatform.security.jwt-secret",
                        "SEED_USER_PASSWORD",
                        "labplatform.seed.user-password",
                        "SPRING_DATASOURCE_PASSWORD",
                        "spring.datasource.password",
                        "POSTGRES_PASSWORD")
                .doesNotContain("none");
    }

    @Test
    void noConfigurationFileHoldsASecretValue() {
        Scan scan = scan(NoAiServiceInMvpTest.moduleDirectory());

        assertThat(scan.findings())
                .as("configuration files holding a secret's value (names only)")
                .isEmpty();
        assertThat(scan.visited().get(MAIN_RESOURCES))
                .contains("application.yaml", "application-dev.yaml", "application-demo.yaml");
        assertThat(scan.visited().get(TEST_RESOURCES)).contains("application-test.yaml");
        // application-test.yaml's fake token key is seen, and allowed only because of its prefix.
        assertThat(scan.allowedTestValues()).contains("application-test.yaml labplatform.security.jwt-secret");
    }

    @Test
    void theScanFindsPlantedSecrets(@TempDir Path module) throws IOException {
        Path main = module.resolve(MAIN_RESOURCES);
        Path test = module.resolve(TEST_RESOURCES);
        Files.createDirectories(main.resolve("config"));
        Files.createDirectories(test);
        Files.writeString(module.resolve(DOC), """
                # Planted

                ## Secrets

                | Variable | File | Setting | Needed by | Notes |
                | --- | --- | --- | --- | --- |
                | `JWT_SECRET` | `JWT_SECRET` | `labplatform.security.jwt-secret` | `dev` | Not a secret name: `env.example`. |
                | `SPRING_DATASOURCE_PASSWORD` | `spring.datasource.password` | `spring.datasource.password` | all | |

                ## Next section

                | `NOT_A_SECRET` | `not.a.secret` | `not.a.secret` | | |
                """);
        // Compliant: placeholders without a default, blank values, other keys.
        Files.writeString(main.resolve("application.yaml"), """
                labplatform:
                  security:
                    jwt-secret: ${JWT_SECRET:}
                    access-token-ttl: PT8H
                spring:
                  datasource:
                    password: ${SPRING_DATASOURCE_PASSWORD}
                not:
                  a:
                    secret: planted-value-that-is-not-a-secret
                """);
        // Violations in main resources: a literal (nested key), a literal default, a relaxed spelling, the
        // environment-variable form, a top-level placeholder name, and the test-only prefix (not allowed in main).
        Files.writeString(main.resolve("application-planted.yaml"), """
                labplatform:
                  security:
                    jwtSecret: planted-value
                spring:
                  datasource:
                    password: ${SPRING_DATASOURCE_PASSWORD:planted-default}
                """);
        Files.writeString(main.resolve("config/application.yml"), "LABPLATFORM_SECURITY_JWTSECRET: planted-value\n");
        Files.writeString(main.resolve("planted.properties"), "JWT_SECRET=" + TEST_ONLY_PREFIX + "planted\n");
        // Test resources: the prefix is allowed there; any other literal is not.
        Files.writeString(test.resolve("application-test.yaml"), """
                labplatform:
                  security:
                    jwt-secret: %splanted
                """.formatted(TEST_ONLY_PREFIX));
        Files.writeString(test.resolve("other.yaml"), """
                spring.datasource.password: planted-value
                ---
                JWT_SECRET: ""
                """);
        Files.writeString(test.resolve("notes.txt"), "JWT_SECRET: planted-value\n");

        Scan scan = scan(module);

        assertThat(scan.findings())
                .containsOnlyKeys(
                        MAIN_RESOURCES + "/application-planted.yaml",
                        MAIN_RESOURCES + "/config/application.yml",
                        MAIN_RESOURCES + "/planted.properties",
                        TEST_RESOURCES + "/other.yaml");
        assertThat(scan.findings().get(MAIN_RESOURCES + "/application-planted.yaml"))
                .containsExactlyInAnyOrder("labplatform.security.jwtSecret", "spring.datasource.password");
        assertThat(scan.findings().get(MAIN_RESOURCES + "/config/application.yml"))
                .containsExactly("LABPLATFORM_SECURITY_JWTSECRET");
        assertThat(scan.findings().get(MAIN_RESOURCES + "/planted.properties")).containsExactly("JWT_SECRET");
        assertThat(scan.findings().get(TEST_RESOURCES + "/other.yaml")).containsExactly("spring.datasource.password");
        assertThat(scan.allowedTestValues()).containsExactly("application-test.yaml labplatform.security.jwt-secret");
        assertThat(scan.visited().get(MAIN_RESOURCES))
                .containsExactly(
                        "application-planted.yaml", "application.yaml", "config/application.yml", "planted.properties");
        assertThat(scan.visited().get(TEST_RESOURCES)).containsExactly("application-test.yaml", "other.yaml");
        // Findings name files and properties only, never a value.
        assertThat(scan.findings().toString()).doesNotContain("planted-value").doesNotContain("planted-default");
    }

    /**
     * Codex round 1 on M2-U1, finding 2: a file the loaders cannot read (malformed YAML, a duplicate key) is reported
     * by its name only. The parser's own message quotes the offending text, which may be a secret, so neither that
     * message nor its cause is kept.
     */
    @Test
    void aFileTheLoadersCannotReadIsReportedByItsNameOnly(@TempDir Path module) throws IOException {
        String marker = "planted-unreadable-marker-zz31";
        Map<String, String> unreadable = Map.of(
                "malformed.yaml", "JWT_SECRET: [" + marker + "\n",
                "duplicate.yaml", "JWT_SECRET: first\nJWT_SECRET: " + marker + "\n");
        for (Map.Entry<String, String> file : unreadable.entrySet()) {
            Path main = module.resolve(MAIN_RESOURCES);
            Files.createDirectories(main);
            Files.createDirectories(module.resolve(TEST_RESOURCES));
            Files.writeString(
                    module.resolve(DOC),
                    "## Secrets\n\n| `JWT_SECRET` | `JWT_SECRET` | `labplatform.security.jwt-secret` |\n");
            try (Stream<Path> old = Files.list(main)) {
                for (Path stale : old.toList()) {
                    Files.delete(stale);
                }
            }
            Files.writeString(main.resolve(file.getKey()), file.getValue());

            Throwable failure = catchThrowable(() -> scan(module));

            assertThat(failure).as(file.getKey() + ": a failure").isNotNull();
            // The parser may shorten the text it quotes, so any part of the marker counts.
            assertThat(everythingSaidAbout(failure).contains("planted-unreadable"))
                    .as(file.getKey() + ": the reported failure holds no value from the file")
                    .isFalse();
            assertThat(failure).as(file.getKey()).isInstanceOf(IllegalStateException.class);
            assertThat(failure.getCause()).as(file.getKey()).isNull();
            assertThat(failure.getSuppressed()).as(file.getKey()).isEmpty();
            assertThat(failure.getMessage()).as(file.getKey()).contains(MAIN_RESOURCES + "/" + file.getKey());
        }
    }

    @Test
    void theScanRefusesWhatItCannotRead(@TempDir Path module) throws IOException {
        assertThatThrownBy(() -> scan(module)).as("no roots").isInstanceOf(IllegalStateException.class);

        Files.createDirectories(module.resolve(MAIN_RESOURCES));
        Files.createDirectories(module.resolve(TEST_RESOURCES));
        assertThatThrownBy(() -> scan(module)).as("no ENVIRONMENT.md").isInstanceOf(IllegalStateException.class);

        Files.writeString(module.resolve(DOC), "# No secrets table\n\n| `JWT_SECRET` | | |\n");
        assertThatThrownBy(() -> scan(module)).as("no secrets table").isInstanceOf(IllegalStateException.class);

        Files.writeString(module.resolve(DOC), "## Secrets\n\n| Variable | File | Setting |\n| --- | --- | --- |\n");
        assertThatThrownBy(() -> scan(module)).as("an empty secrets table").isInstanceOf(IllegalStateException.class);
    }

    /**
     * What one scan visited (paths relative to each root), found (file to the secret properties holding a value) and
     * allowed in test resources because of {@link #TEST_ONLY_PREFIX} ({@code "<file> <property>"}).
     */
    record Scan(Map<String, List<String>> visited, Map<String, Set<String>> findings, Set<String> allowedTestValues) {}

    /** The one scanner, used for this module and for the planted layout. */
    static Scan scan(Path module) {
        Path mainRoot = module.resolve(MAIN_RESOURCES);
        Path testRoot = module.resolve(TEST_RESOURCES);
        Path doc = module.resolve(DOC);
        if (!Files.isDirectory(mainRoot) || !Files.isDirectory(testRoot) || !Files.isRegularFile(doc)) {
            throw new IllegalStateException(
                    "Not a module directory (needs src/main/resources, src/test/resources and ENVIRONMENT.md): "
                            + module);
        }
        Set<String> secrets = new TreeSet<>();
        secretNames(read(doc)).forEach(name -> secrets.add(normalised(name)));

        Map<String, List<String>> visited = new LinkedHashMap<>();
        Map<String, Set<String>> findings = new TreeMap<>();
        Set<String> allowedTestValues = new TreeSet<>();
        visited.put(MAIN_RESOURCES, scanRoot(mainRoot, MAIN_RESOURCES, false, secrets, findings, allowedTestValues));
        visited.put(TEST_RESOURCES, scanRoot(testRoot, TEST_RESOURCES, true, secrets, findings, allowedTestValues));
        return new Scan(visited, findings, allowedTestValues);
    }

    /**
     * The names in the first three columns (variable, file, setting) of the table under {@code ## Secrets}, as written
     * in backticks. Refuses a document without that table or with no names in it.
     */
    static Set<String> secretNames(String document) {
        Set<String> names = new TreeSet<>();
        boolean inSection = false;
        boolean sectionFound = false;
        for (String line : document.lines().toList()) {
            if (line.startsWith("## ")) {
                inSection = line.strip().equals("## Secrets");
                sectionFound |= inSection;
                continue;
            }
            if (!inSection || !line.startsWith("|")) {
                continue;
            }
            String[] cells = line.split("\\|", -1);
            // cells[0] is the empty text before the first "|"; the names are in the next three cells.
            for (int i = 1; i <= 3 && i < cells.length; i++) {
                Matcher code = CODE.matcher(cells[i]);
                while (code.find()) {
                    names.add(code.group(1).strip());
                }
            }
        }
        if (!sectionFound || names.isEmpty()) {
            throw new IllegalStateException("ENVIRONMENT.md has no readable \"## Secrets\" table");
        }
        return names;
    }

    private static List<String> scanRoot(
            Path root,
            String rootName,
            boolean testResources,
            Set<String> secrets,
            Map<String, Set<String>> findings,
            Set<String> allowedTestValues) {
        List<String> visited = new ArrayList<>();
        try (Stream<Path> walked = Files.walk(root)) {
            for (Path file : walked.filter(Files::isRegularFile).sorted().toList()) {
                String name = file.getFileName().toString();
                boolean properties = name.endsWith(".properties");
                if (!properties && !name.endsWith(".yaml") && !name.endsWith(".yml")) {
                    continue;
                }
                String relative = root.relativize(file).toString().replace('\\', '/');
                visited.add(relative);
                for (PropertySource<?> source : load(file, rootName + "/" + relative, properties)) {
                    for (String property : ((EnumerablePropertySource<?>) source).getPropertyNames()) {
                        if (!secrets.contains(normalised(property))) {
                            continue;
                        }
                        String value = String.valueOf(source.getProperty(property));
                        if (value.isBlank()
                                || PLACEHOLDER_WITHOUT_DEFAULT.matcher(value).matches()) {
                            continue;
                        }
                        if (testResources && value.startsWith(TEST_ONLY_PREFIX)) {
                            allowedTestValues.add(relative + " " + property);
                            continue;
                        }
                        findings.computeIfAbsent(rootName + "/" + relative, key -> new TreeSet<>())
                                .add(property);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return visited;
    }

    /** Messages and {@code toString()} of a failure, its causes and suppressed exceptions. */
    private static String everythingSaidAbout(Throwable failure) {
        StringBuilder text = new StringBuilder();
        java.util.Set<Throwable> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        java.util.Deque<Throwable> pending = new java.util.ArrayDeque<>(List.of(failure));
        while (!pending.isEmpty()) {
            Throwable t = pending.pop();
            if (!seen.add(t)) {
                continue;
            }
            text.append(t).append('\n').append(t.getMessage()).append('\n');
            if (t.getCause() != null) {
                pending.push(t.getCause());
            }
            for (Throwable suppressed : t.getSuppressed()) {
                pending.push(suppressed);
            }
        }
        return text.toString();
    }

    /**
     * The file's property sources. A file the loader cannot read is reported by its name only: the parser's message
     * quotes the offending text, which may be a secret, so neither that message nor its cause is kept (Codex round 1
     * on M2-U1, finding 2).
     */
    private static List<PropertySource<?>> load(Path file, String name, boolean properties) {
        PropertySourceLoader loader =
                properties ? new PropertiesPropertySourceLoader() : new YamlPropertySourceLoader();
        try {
            return loader.load(name, new FileSystemResource(file));
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException(name + " could not be read as configuration ("
                    + e.getClass().getSimpleName()
                    + "; the parser's message is not shown because it can quote the file's values)");
        }
    }

    /** Lower case, without dots, dashes and underscores: the spellings Spring Boot binds to the same setting. */
    static String normalised(String name) {
        return name.toLowerCase(Locale.ROOT).replace(".", "").replace("-", "").replace("_", "");
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
