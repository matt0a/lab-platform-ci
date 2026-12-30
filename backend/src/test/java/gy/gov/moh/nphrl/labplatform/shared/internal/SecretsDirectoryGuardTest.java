package gy.gov.moh.nphrl.labplatform.shared.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;

/**
 * The secrets directory holds only the files the "Secrets" table of {@code backend/ENVIRONMENT.md} names (privacy and
 * security review of M2-U1, note N1). Every file there becomes a setting, so a file named {@code spring.profiles.active}
 * would switch the profile, {@code spring.config.import} would chain an import, a {@code logging.level...} file could
 * put identifiers in the logs, and {@code labplatform.security.jwt-secret} would outrank the {@code JWT_SECRET} variable.
 * Any other name stops the start before anything is bound, and the message names files only, never a value.
 *
 * <p>Each case is a real {@link SpringApplication} start (with the real {@code application.yaml} and its config tree
 * import) of an empty configuration, with the OS environment and system properties removed, so only the case's own
 * directory applies. The values are synthetic markers and are never printed.
 */
@ExtendWith(OutputCaptureExtension.class)
class SecretsDirectoryGuardTest {

    private static final String MARKER = "planted-guard-marker-zz47";

    @Test
    void aStrayFileStopsTheStartAndOnlyNamesAreShown(@TempDir Path secrets, CapturedOutput output) throws IOException {
        write(secrets, "JWT_SECRET");
        write(secrets, "spring.profiles.active");
        write(secrets, "logging.level.org.hibernate.orm.jdbc.bind");
        write(secrets, "labplatform.security.jwt-secret");

        Throwable failure = catchThrowable(() -> start(Map.of("LABPLATFORM_SECRETS_DIR", directory(secrets))));

        assertThat(failure).as("the start is stopped").isNotNull();
        assertThat(everythingSaidAbout(failure).contains(MARKER))
                .as("no value in the failure")
                .isFalse();
        assertThat(output.getAll().contains(MARKER))
                .as("no value in the output")
                .isFalse();
        assertThat(causeChain(failure))
                .anySatisfy(cause -> assertThat(cause.getMessage())
                        .contains("Files not allowed in the secrets directory: labplatform.security.jwt-secret,"
                                + " logging.level.org.hibernate.orm.jdbc.bind, spring.profiles.active.")
                        .contains("ENVIRONMENT.md"));
    }

    /**
     * Codex round 2 on M2-U1, finding 2: the names are checked before Spring Boot reads anything from the directory.
     * A stray, non-optional import whose content is a planted value would otherwise be followed, and Boot's own import
     * failure would quote it.
     */
    @Test
    void aStrayImportFileIsRefusedBeforeBootFollowsIt(@TempDir Path secrets, CapturedOutput output) throws IOException {
        write(secrets, "JWT_SECRET");
        Files.writeString(secrets.resolve("spring.config.import"), "file:/" + MARKER + "/settings.properties");

        assertStoppedByNamesOnly(
                catchThrowable(() -> start(Map.of("LABPLATFORM_SECRETS_DIR", directory(secrets)))),
                output,
                "Files not allowed in the secrets directory: spring.config.import.");
    }

    /**
     * Codex round 2 on M2-U1, finding 2: a stray profile file names a profile whose own configuration would load more
     * (here a further import that cannot be found and names a planted value). The start stops before that profile's
     * configuration is read.
     */
    @Test
    void aStrayProfileFileIsRefusedBeforeItsConfigurationIsRead(@TempDir Path root, CapturedOutput output)
            throws IOException {
        Path secrets = Files.createDirectories(root.resolve("secrets"));
        Path more = Files.createDirectories(root.resolve("more"));
        Files.writeString(secrets.resolve("spring.profiles.active"), "plantedextra");
        Files.writeString(
                more.resolve("application-plantedextra.yaml"),
                "planted:\n  value: " + MARKER + "\nspring:\n  config:\n    import: file:/" + MARKER + "/more.yaml\n");

        assertStoppedByNamesOnly(
                catchThrowable(() -> start(
                        Map.of("LABPLATFORM_SECRETS_DIR", directory(secrets)),
                        "--spring.config.additional-location=" + directory(more))),
                output,
                "Files not allowed in the secrets directory: spring.profiles.active.");
    }

    /** Codex round 2 on M2-U1, finding 2: a stray file holding a malformed value is refused without the value. */
    @Test
    void aStrayFileWithAMalformedValueIsRefusedWithoutIt(@TempDir Path secrets, CapturedOutput output)
            throws IOException {
        Files.writeString(secrets.resolve("spring.profiles.active"), "not a profile! " + MARKER);

        assertStoppedByNamesOnly(
                catchThrowable(() -> start(Map.of("LABPLATFORM_SECRETS_DIR", directory(secrets)))),
                output,
                "Files not allowed in the secrets directory: spring.profiles.active.");
    }

    /** Stopped, with the names-only message, and no part of the planted value anywhere in the output or the failure. */
    private static void assertStoppedByNamesOnly(Throwable failure, CapturedOutput output, String expected) {
        assertThat(failure).as("the start is stopped").isNotNull();
        String said = everythingSaidAbout(failure);
        String printed = output.getAll();
        for (String part : List.of(MARKER, "planted-guard", "marker-zz47", "zz47")) {
            assertThat(said.contains(part))
                    .as("no part of the value in the failure")
                    .isFalse();
            assertThat(printed.contains(part))
                    .as("no part of the value in the output")
                    .isFalse();
        }
        assertThat(causeChain(failure).stream()
                        .anyMatch(cause -> String.valueOf(cause.getMessage()).contains(expected)))
                .as("the names-only message")
                .isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"JWT_SECRET", "SEED_USER_PASSWORD", "spring.datasource.password"})
    void eachAllowedFileAlonePasses(String name, @TempDir Path secrets, CapturedOutput output) throws IOException {
        write(secrets, name);

        try (ConfigurableApplicationContext context = start(Map.of("LABPLATFORM_SECRETS_DIR", directory(secrets)))) {
            assertThat(MARKER.equals(context.getEnvironment().getProperty(name)))
                    .as("the file is read")
                    .isTrue();
        }
        assertThat(output.getAll().contains(MARKER))
                .as("no value in the output")
                .isFalse();
    }

    @Test
    void anEmptyDirectoryPasses(@TempDir Path secrets) {
        try (ConfigurableApplicationContext context = start(Map.of("LABPLATFORM_SECRETS_DIR", directory(secrets)))) {
            assertThat(context.isActive()).isTrue();
        }
    }

    @Test
    void aMissingDirectoryPasses(@TempDir Path root) {
        Path missing = root.resolve("not-there");
        try (ConfigurableApplicationContext context = start(Map.of("LABPLATFORM_SECRETS_DIR", directory(missing)))) {
            assertThat(context.isActive()).isTrue();
        }
    }

    @Test
    void aNestedDirectoryIsRefused(@TempDir Path secrets) throws IOException {
        Files.createDirectories(secrets.resolve("JWT_SECRET"));
        write(secrets.resolve("JWT_SECRET"), "child");

        Throwable failure = catchThrowable(() -> start(Map.of("LABPLATFORM_SECRETS_DIR", directory(secrets))));

        assertThat(failure).as("the start is stopped").isNotNull();
        assertThat(everythingSaidAbout(failure).contains(MARKER))
                .as("no value in the failure")
                .isFalse();
        assertThat(causeChain(failure))
                .anySatisfy(cause -> assertThat(cause.getMessage()).contains("JWT_SECRET.child"));
    }

    /**
     * Plan Amendment 24, change (f), step F.2, case 1: a directory named through a path with a parent element
     * ({@code <tmp>/a/../secrets}), holding a file outside {@code ALLOWED_FILE_NAMES}, is refused by the check. The
     * guard lists names with Spring Boot's own config tree rules; since 4.1.3 they test a {@code ..} element on the
     * relative path only, so such a directory's names are listed. On 4.1.2 none was listed, nothing was refused, and
     * this case fails (fault 5 (i)). {@code ConfigTreeParentPathTest} is the positive case.
     */
    @Test
    void aDirectoryNamedThroughAParentElementIsRefused(@TempDir Path root) throws IOException {
        Files.createDirectories(root.resolve("a"));
        write(Files.createDirectories(root.resolve("secrets")), "spring.profiles.active");
        Path named = root.resolve("a").resolve("..").resolve("secrets");
        assertThat(named.toString()).as("the path keeps its parent element").contains("..");

        Throwable failure = catchThrowable(() -> SecretsDirectoryGuard.check(named));

        assertThat(failure)
                .as("the check of a/../secrets")
                .isInstanceOf(SecretsDirectoryGuard.SecretsDirectoryException.class);
        assertThat(failure.getMessage())
                .contains("Files not allowed in the secrets directory: spring.profiles.active.")
                .doesNotContain(MARKER);
    }

    /** The directory given as a command-line argument, as the demo start does (deferred item 21). */
    @Test
    void theGuardAlsoCoversADirectoryGivenOnTheCommandLine(@TempDir Path root) throws IOException {
        Path empty = Files.createDirectories(root.resolve("empty"));
        Path stray = Files.createDirectories(root.resolve("stray"));
        // A chained import of a file that does not exist: Spring Boot skips it (optional), and the guard stops the
        // start on the file's name. (One that Boot cannot skip fails inside Boot's own import, before the guard runs.)
        Files.writeString(
                stray.resolve("spring.config.import"), "optional:file:" + directory(root) + "not-there.properties");

        try (ConfigurableApplicationContext context =
                start(Map.of(), "--LABPLATFORM_SECRETS_DIR=" + directory(empty))) {
            assertThat(context.isActive()).isTrue();
        }
        Throwable failure = catchThrowable(() -> start(Map.of(), "--LABPLATFORM_SECRETS_DIR=" + directory(stray)));
        assertThat(failure).as("the start is stopped").isNotNull();
        assertThat(everythingSaidAbout(failure).contains(MARKER))
                .as("no value in the failure")
                .isFalse();
        assertThat(causeChain(failure))
                .anySatisfy(cause -> assertThat(cause.getMessage()).contains("spring.config.import"));
    }

    private static void write(Path directory, String name) throws IOException {
        Files.writeString(directory.resolve(name), MARKER);
    }

    /** The directory as a config tree location: absolute, forward slashes, ending with {@code /}. */
    private static String directory(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/') + "/";
    }

    private static ConfigurableApplicationContext start(Map<String, Object> variables, String... arguments) {
        StandardEnvironment environment = new StandardEnvironment();
        MutablePropertySources sources = environment.getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        sources.addFirst(new MapPropertySource("environmentLikeVariables", new HashMap<>(variables)));

        SpringApplication application = new SpringApplication(EmptyConfiguration.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setEnvironment(environment);
        application.setRegisterShutdownHook(false);
        return application.run(arguments);
    }

    @Configuration(proxyBeanMethods = false)
    static class EmptyConfiguration {}

    private static String everythingSaidAbout(Throwable failure) {
        StringBuilder text = new StringBuilder();
        for (Throwable t : causeChain(failure)) {
            text.append(t).append('\n').append(t.getMessage()).append('\n');
        }
        return text.toString();
    }

    private static List<Throwable> causeChain(Throwable failure) {
        List<Throwable> chain = new ArrayList<>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        collect(failure, chain, seen);
        return chain;
    }

    private static void collect(Throwable t, List<Throwable> chain, Set<Throwable> seen) {
        if (t == null || !seen.add(t)) {
            return;
        }
        chain.add(t);
        for (Throwable suppressed : t.getSuppressed()) {
            collect(suppressed, chain, seen);
        }
        collect(t.getCause(), chain, seen);
    }
}
