package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.modulith.core.ApplicationModules;

/**
 * The MVP build holds no code that can contact an AI service (plan D110, "S3.12 removed from the MVP build"): no AI
 * SDK on the class path, no {@code assistant} module, and no reference to the Anthropic SDK, its API host, its
 * environment variables or the old {@code labplatform.assistant} properties anywhere in the main sources, the main
 * resources or the POM.
 *
 * <p><strong>This test guards a decision, not a defect.</strong> Loosening or removing it (for example to bring the
 * shelved unit (b0) back, tag {@code mvp-s3.12-b0-shelved}) needs a decision by Matthias that replaces D110, recorded
 * in {@code plan.md}.
 *
 * <p><strong>Warning.</strong> The code on tag {@code mvp-s3.12-b0-shelved} / branch {@code s3.12-ai-box} has open
 * gating gaps ({@code .reviews/adversarial-stage3-s3.12-gating-round-1.md}, findings 1 to 6). Do not re-apply it
 * without building the shelved (b0) follow-up first, after a fresh plan review ({@code plan.md}, "S3.12 removed from
 * the MVP build", re-applying).
 *
 * <p>The scan reads every regular file under {@code src/main/java} and {@code src/main/resources}, whatever its
 * extension (so {@code META-INF/spring.factories} and {@code META-INF/services/...}, which can register beans, are
 * covered), plus {@code pom.xml}, as bytes, and looks for each exact token as ASCII bytes, and for {@code anthropic}
 * in any case (reported as {@link #ANY_CASE_HIT}). It refuses to run against any directory other than this module,
 * and it asserts how much it visited per root, so it cannot pass by scanning nothing.
 * {@link #theScanFindsAPlantedReference} proves the same scanner finds every token.
 */
class NoAiServiceInMvpTest {

    /** Case-sensitive tokens; a nested YAML key ({@code labplatform:} then {@code assistant:}) is checked by loading. */
    static final List<String> TOKENS =
            List.of("com.anthropic", "anthropic-java", "api.anthropic.com", "ANTHROPIC_", "labplatform.assistant");

    /** Matched ignoring ASCII case, so {@code Anthropic} or a lower-case {@code anthropic.api-key} is found too. */
    static final String ANY_CASE_TOKEN = "anthropic";

    /** How a case-insensitive match of {@link #ANY_CASE_TOKEN} is reported (the exact tokens are reported as well). */
    static final String ANY_CASE_HIT = "anthropic (any case)";

    static final String JAVA_ROOT = "src/main/java";
    static final String RESOURCES_ROOT = "src/main/resources";
    static final String POM = "pom.xml";

    @ParameterizedTest
    @ValueSource(
            strings = {"com.anthropic.client.AnthropicClient", "com.anthropic.client.okhttp.AnthropicOkHttpClient"})
    void noAiSdkOnTheClasspath(String className) {
        assertThatThrownBy(() -> Class.forName(className, false, getClass().getClassLoader()))
                .isInstanceOf(ClassNotFoundException.class);
    }

    @Test
    void noAssistantModule() {
        Path module = moduleDirectory();
        assertThat(module.resolve(JAVA_ROOT).resolve("gy/gov/moh/nphrl/labplatform/assistant"))
                .doesNotExist();

        ApplicationModules modules = ApplicationModules.of(LabPlatformApplication.class);
        assertThat(modules.getModuleByName("assistant")).isEmpty();
        // The lookup itself works (so the empty result above is not vacuous).
        assertThat(modules.getModuleByName("qc")).isPresent();
    }

    @Test
    void mainSourcesNameNoAiService() {
        Scan scan = scan(moduleDirectory());

        assertThat(scan.hits()).as("files naming an AI service (D110)").isEmpty();

        List<String> java = scan.visited().get(JAVA_ROOT);
        assertThat(java.stream().filter(path -> path.endsWith(".java")).count())
                .as("Java files scanned")
                .isGreaterThanOrEqualTo(300);
        assertThat(java)
                .contains(
                        "gy/gov/moh/nphrl/labplatform/LabPlatformApplication.java",
                        "gy/gov/moh/nphrl/labplatform/qc/internal/QcBackfill.java");

        List<String> resources = scan.visited().get(RESOURCES_ROOT);
        assertThat(resources).as("resource files scanned").hasSizeGreaterThanOrEqualTo(50);
        assertThat(resources)
                .contains(
                        "application.yaml",
                        "application-dev.yaml",
                        "application-demo.yaml",
                        "logback-spring.xml",
                        "META-INF/spring.factories",
                        "config/departments/micro.json");

        assertThat(scan.visited().get(POM)).containsExactly(POM);
        assertThat(scan.pom()).isNotEmpty().contains("<artifactId>spring-boot-starter-parent</artifactId>");
    }

    @Test
    void theScanFindsAPlantedReference(@TempDir Path module) throws IOException {
        Path java = module.resolve(JAVA_ROOT).resolve("gy/gov/moh/nphrl/labplatform/planted/Planted.java");
        Path factories = module.resolve(RESOURCES_ROOT).resolve("META-INF/spring.factories");
        Path lowerCase = module.resolve(JAVA_ROOT).resolve("gy/gov/moh/nphrl/labplatform/planted/LowerCase.java");
        Path clean = module.resolve(RESOURCES_ROOT).resolve("clean.yaml");
        Files.createDirectories(java.getParent());
        Files.createDirectories(factories.getParent());
        Files.writeString(
                module.resolve(POM),
                "<project><artifactId>anthropic-java</artifactId><url>https://api.anthropic.com</url></project>\n");
        Files.writeString(
                java,
                "package gy.gov.moh.nphrl.labplatform.assistant;\n\nimport com.anthropic.client.AnthropicClient;\n");
        Files.writeString(factories, "# reads ANTHROPIC_API_KEY\nx=y\n");
        // No exact token: only the case-insensitive match finds it.
        Files.writeString(
                lowerCase,
                "package gy.gov.moh.nphrl.labplatform.planted;\n\nclass LowerCase {\n"
                        + "    @Value(\"${anthropic.api-key:}\")\n    String key;\n}\n");
        Files.writeString(clean, "labplatform:\n  qc:\n    enabled: true\n");

        Scan scan = scan(module);

        assertThat(scan.hits())
                .containsOnlyKeys(
                        POM,
                        "gy/gov/moh/nphrl/labplatform/planted/Planted.java",
                        "gy/gov/moh/nphrl/labplatform/planted/LowerCase.java",
                        "META-INF/spring.factories");
        assertThat(scan.hits().get(POM)).containsExactlyInAnyOrder("anthropic-java", "api.anthropic.com", ANY_CASE_HIT);
        assertThat(scan.hits().get("gy/gov/moh/nphrl/labplatform/planted/Planted.java"))
                .containsExactlyInAnyOrder("labplatform.assistant", "com.anthropic", ANY_CASE_HIT);
        assertThat(scan.hits().get("gy/gov/moh/nphrl/labplatform/planted/LowerCase.java"))
                .containsExactly(ANY_CASE_HIT);
        assertThat(scan.hits().get("META-INF/spring.factories")).containsExactlyInAnyOrder("ANTHROPIC_", ANY_CASE_HIT);
        Set<String> found = new TreeSet<>();
        scan.hits().values().forEach(found::addAll);
        List<String> expected = new ArrayList<>(TOKENS);
        expected.add(ANY_CASE_HIT);
        assertThat(found).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(scan.visited().get(RESOURCES_ROOT)).contains("clean.yaml");
    }

    /** A directory without the three roots is refused, never reported as clean. */
    @Test
    void theScanRefusesADirectoryWithoutItsRoots(@TempDir Path empty) throws IOException {
        assertThatThrownBy(() -> scan(empty)).isInstanceOf(IllegalStateException.class);

        Files.createDirectories(empty.resolve(JAVA_ROOT));
        Files.createDirectories(empty.resolve(RESOURCES_ROOT));
        assertThatThrownBy(() -> scan(empty)).as("no pom.xml").isInstanceOf(IllegalStateException.class);
    }

    /** What one scan visited (relative paths, per root) and found (relative path to tokens). */
    record Scan(Map<String, List<String>> visited, Map<String, Set<String>> hits, String pom) {}

    /** The one scanner, used for this module and for the planted layout. */
    static Scan scan(Path module) {
        Path javaRoot = module.resolve(JAVA_ROOT);
        Path resourcesRoot = module.resolve(RESOURCES_ROOT);
        Path pom = module.resolve(POM);
        if (!Files.isDirectory(javaRoot) || !Files.isDirectory(resourcesRoot) || !Files.isRegularFile(pom)) {
            throw new IllegalStateException(
                    "Not a module directory (needs src/main/java, src/main/resources and pom.xml): " + module);
        }
        Map<String, List<String>> visited = new LinkedHashMap<>();
        Map<String, Set<String>> hits = new TreeMap<>();
        visited.put(JAVA_ROOT, scanTree(javaRoot, hits));
        visited.put(RESOURCES_ROOT, scanTree(resourcesRoot, hits));
        byte[] pomBytes = read(pom);
        scanFile(POM, pomBytes, hits);
        visited.put(POM, List.of(POM));
        return new Scan(visited, hits, new String(pomBytes, StandardCharsets.ISO_8859_1));
    }

    private static List<String> scanTree(Path root, Map<String, Set<String>> hits) {
        List<String> visited = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            files.filter(Files::isRegularFile).sorted().forEach(file -> {
                String relative = root.relativize(file).toString().replace('\\', '/');
                scanFile(relative, read(file), hits);
                visited.add(relative);
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return visited;
    }

    private static void scanFile(String relative, byte[] content, Map<String, Set<String>> hits) {
        for (String token : TOKENS) {
            if (contains(content, token.getBytes(StandardCharsets.US_ASCII))) {
                hits.computeIfAbsent(relative, key -> new TreeSet<>()).add(token);
            }
        }
        if (contains(lowerAscii(content), ANY_CASE_TOKEN.getBytes(StandardCharsets.US_ASCII))) {
            hits.computeIfAbsent(relative, key -> new TreeSet<>()).add(ANY_CASE_HIT);
        }
    }

    /** A copy with ASCII {@code A} to {@code Z} lowered; other bytes unchanged. */
    private static byte[] lowerAscii(byte[] content) {
        byte[] lower = content.clone();
        for (int i = 0; i < lower.length; i++) {
            if (lower[i] >= 'A' && lower[i] <= 'Z') {
                lower[i] = (byte) (lower[i] + ('a' - 'A'));
            }
        }
        return lower;
    }

    private static boolean contains(byte[] content, byte[] token) {
        outer:
        for (int i = 0; i <= content.length - token.length; i++) {
            for (int j = 0; j < token.length; j++) {
                if (content[i + j] != token[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static byte[] read(Path file) {
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * This module's directory, from the {@code basedir} system property Maven's Surefire sets. Fails at once unless it
     * really is this module, so a run from another working directory cannot pass by scanning nothing.
     */
    static Path moduleDirectory() {
        Path module = Path.of(System.getProperty("basedir", "")).toAbsolutePath();
        assertThat(module.resolve(POM))
                .as("pom.xml in the module directory " + module)
                .isRegularFile();
        assertThat(module.resolve(JAVA_ROOT).resolve("gy/gov/moh/nphrl/labplatform/LabPlatformApplication.java"))
                .as("LabPlatformApplication.java in the module directory " + module)
                .isRegularFile();
        return module;
    }
}
