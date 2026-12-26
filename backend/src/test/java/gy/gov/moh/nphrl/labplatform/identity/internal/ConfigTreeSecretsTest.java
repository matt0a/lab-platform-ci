package gy.gov.moh.nphrl.labplatform.identity.internal;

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
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;

/**
 * Secrets from a mounted directory (plan M2.1): {@code application.yaml} imports
 * {@code optional:configtree:${LABPLATFORM_SECRETS_DIR:/run/secrets/}}, so a file named {@code JWT_SECRET} in that
 * directory resolves {@code labplatform.security.jwt-secret: ${JWT_SECRET:}}.
 *
 * <p>The method of {@link JwtPropertiesTest}: each case runs a real {@link SpringApplication} start of the identity
 * configuration, including the production validator {@link IdentityConfiguration} (whose constructor calls
 * {@code requireValidSecret()}), with the real {@code application.yaml} and no datasource. The OS environment and the
 * system properties are removed, so neither the test profile's fake {@code jwt-secret} nor any shell value applies;
 * {@code LABPLATFORM_SECRETS_DIR} and {@code JWT_SECRET} are given as properties in the environment's first property
 * source, where Spring Boot looks for environment variables too. Every case points the secrets directory at its own
 * temporary directory, so a {@code /run/secrets/} on the machine running the tests cannot change the result.
 *
 * <p>The markers are synthetic and are never printed: values are compared without AssertJ's value-printing equality,
 * and the captured output is checked with a plain {@code contains}.
 */
@ExtendWith(OutputCaptureExtension.class)
class ConfigTreeSecretsTest {

    /** Synthetic, valid-length value written to a {@code JWT_SECRET} file. Never printed. */
    private static final String FILE_MARKER = "fake-test-only-config-tree-file-marker-00000000000";

    /** Synthetic, valid-length value given as the {@code JWT_SECRET} variable. Never printed. */
    private static final String VARIABLE_MARKER = "fake-test-only-variable-marker-0000000000000000000";

    private static final String SECRETS_DIR = "LABPLATFORM_SECRETS_DIR";

    /** Case 1: a {@code JWT_SECRET} file in the secrets directory is bound exactly, and startup succeeds. */
    @Test
    void aJwtSecretFileInTheSecretsDirectoryIsBound(@TempDir Path secrets, CapturedOutput output) throws IOException {
        Files.writeString(secrets.resolve("JWT_SECRET"), FILE_MARKER);

        try (ConfigurableApplicationContext context = start(Map.of(SECRETS_DIR, directory(secrets)))) {
            assertThat(FILE_MARKER.equals(context.getBean(JwtProperties.class).jwtSecret()))
                    .as("the bound secret equals the file's marker exactly")
                    .isTrue();
        }
        assertThat(output.getAll().contains(FILE_MARKER))
                .as("the marker is never printed")
                .isFalse();
    }

    /**
     * Case 2: no file and no {@code JWT_SECRET}, whether the secrets directory is empty or does not exist (the import is
     * optional, so a missing directory is skipped): startup fails with the same clear message as without the directory.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void withoutAFileOrAVariableStartupFailsWithAClearMessage(
            boolean directoryExists, @TempDir Path root, CapturedOutput output) {
        Path secrets = directoryExists ? root : root.resolve("not-there");

        Throwable failure = catchThrowable(() -> start(Map.of(SECRETS_DIR, directory(secrets))));

        assertThat(findCause(failure)).isNotNull().hasMessageContaining("JWT_SECRET is not set");
        FailureAnalysis analysis = new InvalidJwtSecretFailureAnalyzer().analyze(failure);
        assertThat(analysis).isNotNull();
        assertThat(analysis.getDescription()).contains("JWT_SECRET is not set");
        assertThat(analysis.getAction()).contains("env.example");
        assertThat(output.getAll()).contains("APPLICATION FAILED TO START").contains("JWT_SECRET is not set");
    }

    /** Case 3: {@code JWT_SECRET} given as a variable and no file (the CI path) is bound. */
    @Test
    void aJwtSecretVariableWithoutAFileIsBound(@TempDir Path secrets, CapturedOutput output) {
        try (ConfigurableApplicationContext context =
                start(Map.of(SECRETS_DIR, directory(secrets), "JWT_SECRET", VARIABLE_MARKER))) {
            assertThat(VARIABLE_MARKER.equals(
                            context.getBean(JwtProperties.class).jwtSecret()))
                    .as("the bound secret equals the variable's marker exactly")
                    .isTrue();
        }
        assertThat(output.getAll().contains(VARIABLE_MARKER))
                .as("the marker is never printed")
                .isFalse();
    }

    /** As {@code ENVIRONMENT.md} says: when both are given, the variable outranks the file. */
    @Test
    void aVariableOutranksAFile(@TempDir Path secrets, CapturedOutput output) throws IOException {
        Files.writeString(secrets.resolve("JWT_SECRET"), FILE_MARKER);

        try (ConfigurableApplicationContext context =
                start(Map.of(SECRETS_DIR, directory(secrets), "JWT_SECRET", VARIABLE_MARKER))) {
            assertThat(VARIABLE_MARKER.equals(
                            context.getBean(JwtProperties.class).jwtSecret()))
                    .as("the variable's marker, not the file's, is bound")
                    .isTrue();
        }
        assertThat(output.getAll().contains(FILE_MARKER) || output.getAll().contains(VARIABLE_MARKER))
                .as("no marker is ever printed")
                .isFalse();
    }

    /**
     * As {@code ENVIRONMENT.md} says: the directory must end with {@code /}. Spring Boot refuses a config tree location
     * without it, even an optional one ({@code ConfigTreeConfigDataLocationResolver}), so the start fails.
     */
    @Test
    void aSecretsDirectoryWithoutTheTrailingSlashFailsStartup(@TempDir Path secrets) throws IOException {
        Files.writeString(secrets.resolve("JWT_SECRET"), FILE_MARKER);
        String withoutSlash = directory(secrets).substring(0, directory(secrets).length() - 1);

        Throwable failure = catchThrowable(() -> start(Map.of(SECRETS_DIR, withoutSlash)));

        assertThat(failure).isNotNull();
        assertThat(causeChain(failure))
                .anySatisfy(cause -> assertThat(cause).hasMessageContaining("must end with '/'"));
        assertThat(everythingSaidAbout(failure).contains(FILE_MARKER))
                .as("the marker is never part of the failure")
                .isFalse();
    }

    /** The directory as a config tree location: absolute, forward slashes, ending with {@code /}. */
    private static String directory(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/') + "/";
    }

    private static ConfigurableApplicationContext start(Map<String, Object> variables) {
        StandardEnvironment environment = new StandardEnvironment();
        MutablePropertySources sources = environment.getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        sources.addFirst(new MapPropertySource("environmentLikeVariables", new HashMap<>(variables)));

        SpringApplication application = new SpringApplication(IdentityConfiguration.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setEnvironment(environment);
        application.setRegisterShutdownHook(false);
        return application.run();
    }

    private static InvalidJwtSecretException findCause(Throwable failure) {
        for (Throwable t : causeChain(failure)) {
            if (t instanceof InvalidJwtSecretException invalid) {
                return invalid;
            }
        }
        return null;
    }

    /** Messages and {@code toString()} of the whole cause chain, including suppressed exceptions. */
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
