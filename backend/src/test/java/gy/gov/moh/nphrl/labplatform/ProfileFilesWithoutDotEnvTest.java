package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.env.ConfigTreePropertySource;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.mock.env.MockEnvironment;

/**
 * The run-time check {@link ProfileFilesWithoutDotEnv#assertNothingFromDotEnv} (privacy note N2 of review unit M1-U3):
 * it fails on a property source named after a {@code .env} file and on any form of the configuration import except the
 * base file's secrets directory of plan M2.1 (deferred item 22), it passes on an environment without either or with
 * only that import, and its message names property sources only, never a value. Every name and value here is
 * artificial.
 */
class ProfileFilesWithoutDotEnvTest {

    private static final String PLANTED_VALUE = "fake-planted-value-zz00";

    @Test
    void anEnvironmentWithoutADotEnvSourceOrAnImportPasses() {
        MockEnvironment environment = new MockEnvironment().withProperty("labplatform.planted", PLANTED_VALUE);
        environment.getPropertySources().addLast(new MapPropertySource("stand-in application-dev.yaml", Map.of()));

        assertThat(ProfileFilesWithoutDotEnv.fromDotEnv(environment)).isEmpty();
        assertThatCode(() -> ProfileFilesWithoutDotEnv.assertNothingFromDotEnv(environment))
                .doesNotThrowAnyException();
    }

    @Test
    void aSourceNamedAfterADotEnvFileFailsAndOnlyItsNameIsPrinted() {
        String name = "Config resource 'file [planted/.ENV]' via location 'optional:file:planted/.ENV[.properties]'";
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource(name, Map.of("zz.planted", PLANTED_VALUE)));

        assertThat(ProfileFilesWithoutDotEnv.fromDotEnv(environment))
                .containsExactly(name + " (named after a .env file)");
        assertFailsWithoutTheValue(environment, name);
    }

    @Test
    void everyFormOfTheImportFailsAndOnlyTheSourceNameIsPrinted() {
        for (Map.Entry<String, MapPropertySource> form : Map.of(
                        "the property",
                        new MapPropertySource("planted import", Map.of("spring.config.import", PLANTED_VALUE)),
                        "a list element",
                        new MapPropertySource("planted list", Map.of("spring.config.import[0]", PLANTED_VALUE)),
                        "the environment variable",
                        new SystemEnvironmentPropertySource(
                                "planted variables", Map.of("SPRING_CONFIG_IMPORT", PLANTED_VALUE)))
                .entrySet()) {
            MockEnvironment environment = new MockEnvironment();
            environment.getPropertySources().addFirst(form.getValue());

            assertThat(ProfileFilesWithoutDotEnv.fromDotEnv(environment))
                    .as(form.getKey())
                    .containsExactly(form.getValue().getName() + " (sets the configuration import)");
            assertFailsWithoutTheValue(environment, form.getValue().getName());
        }
    }

    /**
     * Plan M2.1 (deferred item 22): the base file's secrets directory is the one import allowed, set as the single
     * property, holding exactly that value, whatever the directory resolves to.
     */
    @Test
    void theSecretsDirectoryImportAlonePasses() {
        for (String directory : new String[] {null, "/planted/secrets/"}) {
            MockEnvironment environment = new MockEnvironment();
            if (directory != null) {
                environment.setProperty("LABPLATFORM_SECRETS_DIR", directory);
            }
            environment.getPropertySources().addLast(baseFile(ProfileFilesWithoutDotEnv.SECRETS_DIRECTORY_IMPORT));

            assertThat(ProfileFilesWithoutDotEnv.fromDotEnv(environment))
                    .as(String.valueOf(directory))
                    .isEmpty();
            assertThatCode(() -> ProfileFilesWithoutDotEnv.assertNothingFromDotEnv(environment))
                    .doesNotThrowAnyException();
        }
    }

    /** Anything but exactly the secrets directory, set as the single property, is still reported. */
    @Test
    void everyOtherImportBesideOrInsteadOfTheSecretsDirectoryFails() {
        String base = ProfileFilesWithoutDotEnv.SECRETS_DIRECTORY_IMPORT;
        Map<String, MapPropertySource> forms = Map.of(
                "a second location after it",
                baseFile(base + ",optional:file:planted/" + PLANTED_VALUE + "[.properties]"),
                "another directory",
                baseFile("optional:configtree:${LABPLATFORM_SECRETS_DIR:/" + PLANTED_VALUE + "/}"),
                "not optional",
                baseFile(base.substring("optional:".length())),
                "as a list element",
                new MapPropertySource("planted list", Map.of("spring.config.import[0]", base)),
                "beside a list element",
                new MapPropertySource(
                        "planted both",
                        Map.of("spring.config.import", base, "spring.config.import[1]", PLANTED_VALUE)));
        for (Map.Entry<String, MapPropertySource> form : forms.entrySet()) {
            MockEnvironment environment = new MockEnvironment();
            environment.getPropertySources().addLast(form.getValue());

            assertThat(ProfileFilesWithoutDotEnv.fromDotEnv(environment))
                    .as(form.getKey())
                    .containsExactly(form.getValue().getName() + " (sets the configuration import)");
            assertFailsWithoutTheValue(environment, form.getValue().getName());
        }

        // The environment variable cannot carry even the exact value: only the base file sets it.
        MockEnvironment environment = new MockEnvironment();
        SystemEnvironmentPropertySource variables =
                new SystemEnvironmentPropertySource("planted variables", Map.of("SPRING_CONFIG_IMPORT", base));
        environment.getPropertySources().addFirst(variables);
        assertThat(ProfileFilesWithoutDotEnv.fromDotEnv(environment))
                .containsExactly("planted variables (sets the configuration import)");
    }

    /** A source that cannot list its names and outranks the base file's import is caught by the resolved value. */
    @Test
    void anUnlistableSourceOutrankingTheSecretsDirectoryFails() {
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addLast(baseFile(ProfileFilesWithoutDotEnv.SECRETS_DIRECTORY_IMPORT));
        environment.getPropertySources().addFirst(new PropertySource<>("planted opaque", new Object()) {
            @Override
            public Object getProperty(String name) {
                return "spring.config.import".equals(name) ? "optional:file:planted/" + PLANTED_VALUE : null;
            }
        });

        assertThat(ProfileFilesWithoutDotEnv.fromDotEnv(environment))
                .containsExactly(
                        "(the configuration import resolves to something other than the secrets directory alone)");
        Throwable failure = catchThrowable(() -> ProfileFilesWithoutDotEnv.assertNothingFromDotEnv(environment));
        assertThat(failure).isInstanceOf(AssertionError.class);
        assertThat(failure.getMessage()).doesNotContain(PLANTED_VALUE, "zz00");
    }

    /**
     * Codex round 1 on M2-U1, finding 1: the raw value is exactly the secrets directory, but the directory variable
     * expands to more than one location (or to something that is not a plain directory). Spring Boot binds the import as
     * a comma-separated list (and its standard resolver also splits a location on semicolons), so each of these would
     * import more than the secrets directory, or something else. Each is reported, and no value is printed.
     */
    @Test
    void placeholderExpansionCannotAddOrChangeALocation() {
        List<String> directories = List.of(
                "/planted/secrets/,optional:file:/planted/" + PLANTED_VALUE + ".properties",
                "/planted/secrets/, optional:file:/planted/" + PLANTED_VALUE + ".properties",
                "/planted/secrets/ ,classpath:/planted/" + PLANTED_VALUE + "/",
                "/planted/secrets/,optional:configtree:/planted/" + PLANTED_VALUE + "/",
                "/planted/secrets/;optional:file:/planted/" + PLANTED_VALUE + "/",
                "file:/planted/" + PLANTED_VALUE + "/",
                "classpath:/planted/" + PLANTED_VALUE + "/",
                "optional:/planted/" + PLANTED_VALUE + "/",
                "/planted/*/" + PLANTED_VALUE + "/",
                "/planted/" + PLANTED_VALUE);
        for (int index = 0; index < directories.size(); index++) {
            MockEnvironment environment = new MockEnvironment();
            environment.setProperty("LABPLATFORM_SECRETS_DIR", directories.get(index));
            environment.getPropertySources().addLast(baseFile(ProfileFilesWithoutDotEnv.SECRETS_DIRECTORY_IMPORT));

            assertThat(ProfileFilesWithoutDotEnv.fromDotEnv(environment))
                    .as("directory case %d (values not shown)", index)
                    .containsExactly(
                            "(the configuration import resolves to something other than the secrets directory alone)");
            Throwable failure = catchThrowable(() -> ProfileFilesWithoutDotEnv.assertNothingFromDotEnv(environment));
            assertThat(failure).isInstanceOf(AssertionError.class);
            assertThat(failure.getMessage()).doesNotContain(PLANTED_VALUE, "zz00", "planted");
        }
    }

    /**
     * Codex round 2 on M2-U1, finding 1: a source that cannot list its names outranks the base file with a valid
     * secrets directory of its own, while the directory variable expands the base file's import to a second location.
     * Spring Boot follows the imports of each configuration file, so the expansion would be loaded; the winning value
     * must not hide it.
     */
    @Test
    void anOpaqueOverrideCannotHideAnExpandedImport() {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("LABPLATFORM_SECRETS_DIR", "/planted/secrets/,optional:file:/planted/extra.yaml");
        environment.getPropertySources().addLast(baseFile(ProfileFilesWithoutDotEnv.SECRETS_DIRECTORY_IMPORT));
        environment.getPropertySources().addFirst(opaqueImport("optional:configtree:/planted/other/"));

        assertThat(ProfileFilesWithoutDotEnv.fromDotEnv(environment))
                .containsExactly(
                        "(the configuration import resolves to something other than the secrets directory alone)");
    }

    /**
     * The same in a real Spring Boot start with the real {@code application.yaml}: the expansion's file is actually
     * loaded (its planted setting is in the environment), and the check reports it.
     */
    @Test
    void anImportAddedByExpansionThatBootLoadsIsReported(@TempDir Path root) throws IOException {
        Path secrets = Files.createDirectories(root.resolve("secrets"));
        Path extra = root.resolve("extra.yaml");
        Files.writeString(extra, "planted:\n  extra: loaded\n");
        String expanded = location(secrets) + "/,optional:file:" + location(extra);

        for (boolean opaque : new boolean[] {false, true}) {
            StandardEnvironment environment = new StandardEnvironment();
            MutablePropertySources sources = environment.getPropertySources();
            sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
            sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
            sources.addFirst(
                    new MapPropertySource("environmentLikeVariables", Map.of("LABPLATFORM_SECRETS_DIR", expanded)));
            if (opaque) {
                sources.addFirst(opaqueImport("optional:configtree:" + location(root.resolve("other")) + "/"));
            }
            SpringApplication application = new SpringApplication(EmptyConfiguration.class);
            application.setWebApplicationType(WebApplicationType.NONE);
            application.setEnvironment(environment);
            application.setRegisterShutdownHook(false);
            try (ConfigurableApplicationContext context = application.run()) {
                assertThat(context.getEnvironment().getProperty("planted.extra"))
                        .as("Spring Boot loaded the expansion's file (opaque override %s)", opaque)
                        .isEqualTo("loaded");
                assertThat(ProfileFilesWithoutDotEnv.fromDotEnv(context.getEnvironment()))
                        .as("opaque override %s", opaque)
                        .isNotEmpty();
            }
        }
    }

    /** Review note N2: a secrets directory holding a file is reported (by its source name); an empty one is not. */
    @Test
    void aSecretsDirectoryHoldingFilesIsReported(@TempDir Path root) throws IOException {
        Path empty = Files.createDirectories(root.resolve("empty"));
        Path holding = Files.createDirectories(root.resolve("holding"));
        Files.writeString(holding.resolve("JWT_SECRET"), PLANTED_VALUE);

        MockEnvironment quiet = new MockEnvironment();
        quiet.getPropertySources().addLast(new ConfigTreePropertySource("Config tree 'empty'", empty));
        assertThat(ProfileFilesWithoutDotEnv.fromDotEnv(quiet)).isEmpty();

        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addLast(new ConfigTreePropertySource("Config tree 'holding'", holding));
        assertThat(ProfileFilesWithoutDotEnv.fromDotEnv(environment))
                .containsExactly("Config tree 'holding' (a secrets directory holding files)");
        assertFailsWithoutTheValue(environment, "Config tree 'holding'");
    }

    /** A source that cannot list its names and answers only the import, with {@code value}. */
    private static PropertySource<Object> opaqueImport(String value) {
        return new PropertySource<>("planted opaque import", new Object()) {
            @Override
            public Object getProperty(String name) {
                return "spring.config.import".equals(name) ? value : null;
            }
        };
    }

    /** A path in forward slashes, as a configuration location takes it (no trailing slash). */
    private static String location(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/');
    }

    /** No beans: only Spring Boot's environment preparation, with the real {@code application.yaml}. */
    @Configuration(proxyBeanMethods = false)
    static class EmptyConfiguration {}

    /** A source standing for {@code application.yaml} that sets the import to {@code value}. */
    private static MapPropertySource baseFile(String value) {
        return new MapPropertySource(
                "Config resource 'class path resource [application.yaml]' via location 'optional:classpath:/'",
                Map.of("spring.config.import", value));
    }

    private static void assertFailsWithoutTheValue(MockEnvironment environment, String sourceName) {
        Throwable failure = catchThrowable(() -> ProfileFilesWithoutDotEnv.assertNothingFromDotEnv(environment));

        assertThat(failure).isInstanceOf(AssertionError.class);
        assertThat(failure.getMessage()).contains(sourceName).doesNotContain(PLANTED_VALUE, "zz00");
    }
}
