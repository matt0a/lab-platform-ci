package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.shared.InstallationData;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.env.PropertiesPropertySourceLoader;
import org.springframework.boot.env.PropertySourceLoader;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;

/** Pins the profile wiring from plan §2.1: which configuration files import {@code .env} and start Compose. */
class ProfileConfigFilesTest {

    private static final String DOT_ENV_IMPORT = "optional:file:../.env[.properties]";

    /** The base file's only import (plan M2.1): a mounted secrets directory, never a {@code .env} or other file. */
    private static final String SECRETS_DIRECTORY_IMPORT =
            "optional:configtree:${LABPLATFORM_SECRETS_DIR:/run/secrets/}";

    @ParameterizedTest
    @ValueSource(strings = {"application-dev.yaml", "application-demo.yaml"})
    void devAndDemoImportDotEnvAndStartCompose(String file) throws IOException {
        PropertySource<?> source = load(file);

        assertThat(source.getProperty("spring.config.import")).hasToString(DOT_ENV_IMPORT);
        assertThat(source.getProperty("spring.docker.compose.enabled")).isEqualTo(true);
        // compose.yaml interpolates only POSTGRES_PASSWORD from .env; no env_file passes every secret.
        assertThat(source.getProperty("spring.docker.compose.arguments[0]")).hasToString("--env-file");
        assertThat(source.getProperty("spring.docker.compose.arguments[1]")).hasToString("../.env");
        assertThat(source.getProperty("labplatform.security.jwt-secret"))
                .as("secrets come from .env only")
                .isNull();
        assertThat(source.getProperty("labplatform.seed.user-password"))
                .as("secrets come from .env only")
                .isNull();
        assertThat(source.getProperty("server.address"))
                .as("local backend listens on loopback only")
                .hasToString("127.0.0.1");
    }

    /**
     * Plan S3.7 (D109, D111): the demo profile runs on the rehearsal Compose project, never the dev database; dev keeps
     * Spring Boot's default {@code compose.yaml}.
     */
    @Test
    void demoSelectsTheRehearsalComposeFileAndDevKeepsTheDefault() throws IOException {
        assertThat(load("application-demo.yaml").getProperty("spring.docker.compose.file"))
                .hasToString("compose.demo.yaml");
        assertThat(load("application-dev.yaml").getProperty("spring.docker.compose.file"))
                .isNull();
        assertThat(load("application.yaml").getProperty("spring.docker.compose.file"))
                .isNull();
    }

    /**
     * The rehearsal project has its own project name, volume and host port, so it can never share the dev database's
     * container, volume ({@code pgdata}) or port (5433); the demo scripts in {@code demo/} use the same names.
     */
    @Test
    void rehearsalComposeFileHasItsOwnProjectVolumeAndPort() throws IOException {
        String compose = Files.readString(Path.of("compose.demo.yaml"));

        assertThat(compose).containsOnlyOnce("\nname: nphrl-labplatform-rehearsal\n");
        // No second "name:" anywhere (an indented one under the volume could point it at the dev volume), and the
        // volumes block is exactly the bare key, at the end of the file.
        assertThat(compose.lines().filter(line -> line.strip().startsWith("name:")))
                .containsExactly("name: nphrl-labplatform-rehearsal");
        assertThat(compose).endsWith("\nvolumes:\n  rehearsal-pgdata:\n");
        assertThat(compose).contains("'127.0.0.1:5434:5432'").doesNotContain("5433:");
        assertThat(compose).contains("- rehearsal-pgdata:/var/lib/postgresql/data");
        assertThat(compose).contains("\nvolumes:\n  rehearsal-pgdata:\n");
        assertThat(compose).doesNotContain("- pgdata:").doesNotContain("\n  pgdata:");
        assertThat(compose).doesNotContain("env_file").doesNotContain("external:");
        assertThat(compose).contains("POSTGRES_PASSWORD: ${POSTGRES_PASSWORD:?");
        assertThat(compose).contains("image: 'postgres:17'");
        assertThat(compose).contains("command: ['postgres', '-c', 'log_error_verbosity=terse']");

        String lib = Files.readString(Path.of("../demo/lib.sh"));
        assertThat(lib)
                .contains("REHEARSAL_PROJECT=\"nphrl-labplatform-rehearsal\"")
                .contains("REHEARSAL_VOLUME_KEY=\"rehearsal-pgdata\"")
                .contains("DEV_PROJECT=\"nphrl-labplatform\"");
        assertThat(Files.readString(Path.of("compose.yaml"))).contains("\nname: nphrl-labplatform\n");
    }

    /**
     * Plan M2.1 changed the first assertion from "no import" to exactly the secrets-directory import: the base import is
     * still pinned to one exact value, and the protections this test exists for (no {@code .env}, Compose off) are kept
     * and the first is now asserted explicitly.
     */
    @Test
    void baseConfigurationNeverImportsDotEnvAndKeepsComposeOff() throws IOException {
        PropertySource<?> base = load("application.yaml");

        assertThat(base.getProperty("spring.config.import")).hasToString(SECRETS_DIRECTORY_IMPORT);
        assertThat(String.valueOf(base.getProperty("spring.config.import")))
                .as("the base import names no .env and no file: location")
                .doesNotContainIgnoringCase(".env")
                .doesNotContainIgnoringCase("file:");
        assertThat(base.getProperty("spring.docker.compose.enabled")).isEqualTo(false);
        assertThat(base.getProperty("labplatform.security.jwt-secret")).hasToString("${JWT_SECRET:}");
        assertThat(base.getProperty("labplatform.seed.user-password")).hasToString("${SEED_USER_PASSWORD:}");
        assertThat(base.getProperty("labplatform.security.access-token-ttl")).hasToString("PT8H");
        // Loopback binding is a dev/demo choice; ci and later deployments decide their own address.
        assertThat(base.getProperty("server.address")).isNull();
        assertThat(base.getProperty("spring.datasource.hikari.data-source-properties.logServerErrorDetail"))
                .isEqualTo(false);
    }

    @Test
    void baseConfigurationKeepsTheAgreedDefaults() throws IOException {
        PropertySource<?> base = load("application.yaml");

        assertThat(base.getProperty("management.endpoints.web.exposure.include"))
                .hasToString("health,info");
        assertThat(base.getProperty("spring.jpa.hibernate.ddl-auto")).hasToString("validate");
        assertThat(base.getProperty("spring.jpa.open-in-view")).isEqualTo(false);
        assertThat(base.getProperty("spring.jpa.properties.hibernate.jdbc.time_zone"))
                .hasToString("UTC");
        assertThat(base.getProperty("spring.threads.virtual.enabled")).isEqualTo(true);
        assertThat(base.getProperty("spring.mvc.problemdetails.enabled")).isEqualTo(true);
        // Main-application plan 5c, Erratum 1, E2 and E20 (S5.10g): multipart support off for the whole application.
        assertThat(base.getProperty("spring.servlet.multipart.enabled")).isEqualTo(false);
        // Error-response settings are checked as bound values in ErrorResponseConfigurationTest.
    }

    /**
     * Main-application plan 5c, Erratum 1, E20 (S5.10g): only the base file sets {@code spring.servlet.multipart.*},
     * and it switches it off. No profile file, packaged or test, at any depth, sets any multipart key, so no profile can
     * switch the parsing of multipart bodies back on.
     */
    @Test
    void noProfileFileSetsAMultipartProperty() throws IOException {
        List<Path> files = configurationFiles(List.of(Path.of("src/main/resources"), Path.of("src/test/resources")));
        assertThat(files)
                .extracting(file -> file.getFileName().toString())
                .contains("application.yaml", "application-dev.yaml", "application-demo.yaml", "application-test.yaml");

        for (Path file : files) {
            String name = file.getFileName().toString();
            if (name.equals("application.yaml") && file.startsWith(Path.of("src/main/resources"))) {
                continue;
            }
            PropertySourceLoader loader = name.endsWith(".properties")
                    ? new PropertiesPropertySourceLoader()
                    : new YamlPropertySourceLoader();
            for (PropertySource<?> source : loader.load(name, new FileSystemResource(file))) {
                assertThat(((EnumerablePropertySource<?>) source).getPropertyNames())
                        .as(file.toString())
                        .noneMatch(property -> property.startsWith("spring.servlet.multipart"));
            }
        }
    }

    /**
     * Main-application plan 5c (i), S5.10a: no configuration file, packaged or test, at any depth, sets
     * {@code labplatform.imports.open-outside-synthetic-profiles}. The gate keeps its default (closed) in every packaged
     * profile; opening it is a reviewed change after the conditions {@code ENVIRONMENT.md} names, never a file left
     * behind. The tests that need it open set it as a test property ({@code ImportGateProdAndCiOpenedIT},
     * {@code ImportGateNoSyntheticProfileOpenedIT}, {@code ImportGateContextTest}).
     */
    @Test
    void noConfigurationFileOpensImports() throws IOException {
        List<Path> files = configurationFiles(List.of(Path.of("src/main/resources"), Path.of("src/test/resources")));
        assertThat(files).extracting(file -> file.getFileName().toString()).contains("application.yaml");

        for (Path file : files) {
            String name = file.getFileName().toString();
            PropertySourceLoader loader = name.endsWith(".properties")
                    ? new PropertiesPropertySourceLoader()
                    : new YamlPropertySourceLoader();
            for (PropertySource<?> source : loader.load(name, new FileSystemResource(file))) {
                assertThat(((EnumerablePropertySource<?>) source).getPropertyNames())
                        .as(file.toString())
                        .noneMatch(property -> property.startsWith("labplatform.imports.open-outside"));
            }
        }
    }

    /**
     * The file import's bounds as settings (main-application plan 5c (c); S5.10b: the three deadlines): no configuration
     * file, packaged or test, at any depth, sets one, so the settings record's defaults (pinned by
     * {@code ImportsPropertiesTest}) are in force in every profile; a test that needs another value sets it as a test
     * property ({@code ImportUploadSocketIT}). Later steps add their settings to {@link #IMPORT_BOUNDS}.
     */
    @Test
    void noConfigurationFileSetsTheImportsBounds() throws IOException {
        List<Path> files = configurationFiles(List.of(Path.of("src/main/resources"), Path.of("src/test/resources")));
        assertThat(files).extracting(file -> file.getFileName().toString()).contains("application.yaml");

        for (Path file : files) {
            String name = file.getFileName().toString();
            PropertySourceLoader loader = name.endsWith(".properties")
                    ? new PropertiesPropertySourceLoader()
                    : new YamlPropertySourceLoader();
            for (PropertySource<?> source : loader.load(name, new FileSystemResource(file))) {
                assertThat(((EnumerablePropertySource<?>) source).getPropertyNames())
                        .as(file.toString())
                        .noneMatch(IMPORT_BOUNDS::contains);
            }
        }
    }

    /**
     * Main-application plan M4.32b: no packaged configuration file says what the installation holds. Each installation
     * states it itself ({@code ENVIRONMENT.md}, "Real or synthetic data"); a packaged word would decide it for every
     * installation that states nothing, whose start is refused today. The names are compared as Spring Boot binds them.
     * The control: the tests' own file states it, and the same reading finds it there.
     *
     * <p>That file takes its word from a name of the tests' own (M4.33d). No packaged file, of any kind, holds that name:
     * one could use it only through a placeholder, which holds the text whole. Its control is the tests' file too.
     */
    @Test
    void noPackagedFileStatesWhatTheInstallationHolds() throws IOException {
        List<Path> packaged = configurationFiles(List.of(Path.of("src/main/resources")));
        assertThat(packaged)
                .extracting(file -> file.getFileName().toString())
                .contains("application.yaml", "application-ci.yaml");

        assertThat(filesThatStateTheInstallation(packaged)).isEmpty();
        assertThat(filesThatStateTheInstallation(configurationFiles(List.of(Path.of("src/test/resources")))))
                .as("the control")
                .containsExactly("application-test.yaml");

        assertThat(filesThatHoldTheTestsName(Path.of("src/main/resources")))
                .as("packaged files that hold the tests' own name for the installation's word")
                .isEmpty();
        assertThat(filesThatHoldTheTestsName(Path.of("src/test/resources")))
                .as("the control: the same reading finds it in the tests' own file")
                .containsExactly("application-test.yaml");
    }

    /** The files of {@code root}, of any kind and at any depth, whose bytes hold the tests' own name. */
    private static List<String> filesThatHoldTheTestsName(Path root) throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                if (Files.readString(file, StandardCharsets.ISO_8859_1).contains("labplatform.test.installation")) {
                    found.add(file.getFileName().toString());
                }
            }
        }
        return found;
    }

    private static List<String> filesThatStateTheInstallation(List<Path> files) throws IOException {
        ConfigurationPropertyName setting = ConfigurationPropertyName.of(InstallationData.SETTING);
        List<String> found = new ArrayList<>();
        for (Path file : files) {
            String name = file.getFileName().toString();
            PropertySourceLoader loader = name.endsWith(".properties")
                    ? new PropertiesPropertySourceLoader()
                    : new YamlPropertySourceLoader();
            for (PropertySource<?> source : loader.load(name, new FileSystemResource(file))) {
                for (String property : ((EnumerablePropertySource<?>) source).getPropertyNames()) {
                    if (setting.equals(ConfigurationPropertyName.adapt(property, '.'))) {
                        found.add(name);
                    }
                }
            }
        }
        return found;
    }

    /** The file import's bounds that no configuration file may set ({@link #noConfigurationFileSetsTheImportsBounds}). */
    static final List<String> IMPORT_BOUNDS = List.of(
            "labplatform.imports.request-deadline",
            "labplatform.imports.receive-deadline",
            "labplatform.imports.write-allowance",
            // S5.10i.
            "labplatform.imports.uploads-at-once",
            // S5.10j.
            "labplatform.imports.body-limit-bytes",
            "labplatform.imports.max-rows",
            "labplatform.imports.max-cell-chars",
            "labplatform.imports.max-record-chars",
            "labplatform.imports.request-lock-timeout",
            // S5.10r.
            "labplatform.imports.uploads-per-person-per-hour");

    /** OpenAPI (S1.11): off unless a profile switches it on; springdoc's paths are not moved. */
    @Test
    void baseConfigurationSwitchesOpenApiOff() throws IOException {
        PropertySource<?> base = load("application.yaml");

        assertThat(base.getProperty("springdoc.api-docs.enabled")).isEqualTo(false);
        assertThat(base.getProperty("springdoc.swagger-ui.enabled")).isEqualTo(false);
        assertThat(base.getProperty("springdoc.default-produces-media-type")).hasToString("application/json");
        assertThat(base.getProperty("springdoc.writer-with-order-by-keys")).isEqualTo(true);
        // SecurityConfiguration's dev-only permit matches springdoc's default paths.
        assertThat(base.getProperty("springdoc.api-docs.path")).isNull();
        assertThat(base.getProperty("springdoc.swagger-ui.path")).isNull();
    }

    @Test
    void onlyDevSwitchesOnTheDescriptionAndSwaggerUi() throws IOException {
        PropertySource<?> dev = load("application-dev.yaml");
        assertThat(dev.getProperty("springdoc.api-docs.enabled")).isEqualTo(true);
        assertThat(dev.getProperty("springdoc.swagger-ui.enabled")).isEqualTo(true);
        assertThat(dev.getProperty("springdoc.api-docs.path")).isNull();
        assertThat(dev.getProperty("springdoc.swagger-ui.path")).isNull();

        // Demo inherits "off" from application.yaml and must never switch it on.
        PropertySource<?> demo = load("application-demo.yaml");
        assertThat(demo.getProperty("springdoc.api-docs.enabled")).isNull();
        assertThat(demo.getProperty("springdoc.swagger-ui.enabled")).isNull();
    }

    /**
     * The retention job's schedule (main-application plan M4.16a): no shipped file sets it, so the record's default
     * (03:45 Guyana time, pinned by {@code RetentionPropertiesTest}) runs in every deployment, and no shipped file sets a
     * keeping time either (they are the Director's, S4-Q1: the record's defaults are assumptions to confirm). The test
     * profile switches the job off, as it switches the purge of finished jobs off, so no run falls in the middle of a
     * test.
     */
    @Test
    void theRetentionScheduleIsTheDefaultEverywhereButOffInTheTestProfile() throws IOException {
        for (String file : List.of("application.yaml", "application-dev.yaml", "application-demo.yaml")) {
            PropertySource<?> shipped = load(file);
            assertThat(shipped.getProperty("labplatform.retention.cron"))
                    .as(file)
                    .isNull();
            assertThat(shipped.getProperty("labplatform.retention.projection-acks"))
                    .as(file)
                    .isNull();
            assertThat(shipped.getProperty("labplatform.retention.import-staging"))
                    .as(file)
                    .isNull();
        }

        PropertySource<?> test = load("application-test.yaml");
        assertThat(test.getProperty("labplatform.retention.cron")).hasToString("-");
        assertThat(test.getProperty("labplatform.jobs.purge-cron"))
                .as("switched off together with the purge of finished jobs")
                .hasToString("-");
    }

    @Test
    void testProfileEnablesTheDescriptionButNotSwaggerUi() throws IOException {
        PropertySource<?> test = load("application-test.yaml");

        assertThat(test.getProperty("springdoc.api-docs.enabled")).isEqualTo(true);
        assertThat(test.getProperty("springdoc.swagger-ui.enabled")).isNull();
    }

    /**
     * Main-application plan M3.9: the identity mode. {@code dev}, {@code demo}, {@code ci} and {@code test} state
     * {@code local}; the base file states none (a deployment must state {@code oidc}, or the start stops). The new
     * {@code application-ci.yaml} holds that one setting and nothing else, so the {@code ci} profile keeps the base
     * file's wiring.
     */
    @Test
    void eachSyntheticProfileStatesLocalAndTheBaseFileStatesNoMode() throws IOException {
        for (String file : List.of(
                "application-dev.yaml", "application-demo.yaml", "application-ci.yaml", "application-test.yaml")) {
            assertThat(load(file).getProperty("labplatform.identity.mode"))
                    .as(file)
                    .hasToString("local");
        }
        assertThat(load("application.yaml").getProperty("labplatform.identity.mode"))
                .isNull();
        assertThat(((EnumerablePropertySource<?>) load("application-ci.yaml")).getPropertyNames())
                .containsExactly("labplatform.identity.mode");
        for (String file : List.of("application.yaml", "application-ci.yaml", "application-test.yaml")) {
            assertThat(((EnumerablePropertySource<?>) load(file)).getPropertyNames())
                    .as("%s sets no provider setting", file)
                    .noneMatch(property -> property.startsWith("labplatform.identity.oidc"));
        }
    }

    /**
     * The AI question box is out of the MVP (plan D110): no configuration file, in main or test resources, sets any
     * {@code labplatform.assistant} property. Every {@code application*.yaml}, {@code .yml} or {@code .properties}
     * file on disk, at any depth (so Spring Boot's {@code config/} location is covered), is loaded (so a nested key is
     * seen as well as a flat one). The demo seed anchor stays commented out: it is passed on the command line.
     */
    @Test
    void noConfigurationFileSetsAnAssistantProperty() throws IOException {
        List<Path> files = configurationFiles(List.of(Path.of("src/main/resources"), Path.of("src/test/resources")));
        assertThat(files)
                .extracting(file -> file.getFileName().toString())
                .contains("application.yaml", "application-dev.yaml", "application-demo.yaml", "application-test.yaml");

        for (Path file : files) {
            String name = file.getFileName().toString();
            PropertySourceLoader loader = name.endsWith(".properties")
                    ? new PropertiesPropertySourceLoader()
                    : new YamlPropertySourceLoader();
            List<PropertySource<?>> sources = loader.load(name, new FileSystemResource(file));
            assertThat(sources).as(file.toString()).isNotEmpty();
            for (PropertySource<?> source : sources) {
                assertThat(((EnumerablePropertySource<?>) source).getPropertyNames())
                        .as(file.toString())
                        .isNotEmpty()
                        .noneMatch(property -> property.startsWith("labplatform.assistant"));
            }
        }

        // The seed anchor is never set in a file: demo/start.sh passes it on the command line for each seed (D109,
        // D111).
        assertThat(load("application-demo.yaml").getProperty("labplatform.seed.anchor"))
                .isNull();
    }

    /**
     * Plan S3.7 (review of the demo start): no packaged configuration file sets a property that decides where the
     * application connects other than through the Docker Compose service connection. {@code demo/start.sh} pins the
     * Compose settings on the command line; {@code spring.datasource.hikari.data-source-class-name} cannot be pinned
     * there without breaking the pool, so it must not be set anywhere.
     */
    @Test
    void noConfigurationFileSetsAConnectionTargetOutsideCompose() throws IOException {
        List<String> forbidden = List.of(
                "spring.datasource.url",
                "spring.datasource.username",
                "spring.datasource.password",
                "spring.datasource.jndi-name",
                "spring.datasource.type",
                "spring.datasource.hikari.jdbc-url",
                "spring.datasource.hikari.username",
                "spring.datasource.hikari.password",
                "spring.datasource.hikari.data-source-class-name",
                "spring.flyway.url",
                "spring.flyway.user",
                "spring.flyway.password",
                "spring.docker.compose.host",
                "spring.config.location",
                "spring.config.additional-location");
        List<Path> files = configurationFiles(List.of(Path.of("src/main/resources")));
        assertThat(files).isNotEmpty();
        for (Path file : files) {
            PropertySourceLoader loader = file.getFileName().toString().endsWith(".properties")
                    ? new PropertiesPropertySourceLoader()
                    : new YamlPropertySourceLoader();
            for (PropertySource<?> source : loader.load(file.toString(), new FileSystemResource(file))) {
                assertThat(((EnumerablePropertySource<?>) source).getPropertyNames())
                        .as(file.toString())
                        .noneMatch(property -> forbidden.contains(property)
                                || property.startsWith("spring.datasource.hikari.data-source-properties.server")
                                || property.startsWith("spring.datasource.hikari.data-source-properties.port"));
            }
        }
    }

    /**
     * Plan Amendment 24, change (f), step F.2: no configuration file, packaged or of the tests, sets an endpoint path
     * mapping ({@code management.endpoints.web.path-mapping.*}), the management base path
     * ({@code management.endpoints.web.base-path}) or a health group's additional path
     * ({@code management.endpoint.health.group.<name>.additional-path}). The trigger of CVE-2026-59414 is such a path
     * ending in {@code /}; the actuator chain's {@code EndpointRequest} opens health and info by their mapped paths, so a
     * new mapping changes what the chain grants and needs its own review ({@code EndpointRequestTrailingSlashTest} tests
     * Spring Boot's fix; {@code ActuatorChainDecisionIT} the chain's decisions on today's paths).
     */
    @Test
    void noConfigurationFileSetsAManagementPathMappingBasePathOrAdditionalPath() throws IOException {
        List<Path> roots = List.of(Path.of("src/main/resources"), Path.of("src/test/resources"));
        assertThat(configurationFiles(roots)).isNotEmpty();

        assertThat(managementPathSettings(roots)).isEmpty();
    }

    /**
     * The check above reads names as Spring Boot binds them (code review round 1 of unit F-U1, suggestion 1; privacy
     * review of F-U1, note 1): relaxed binding also accepts camelCase, underscores and upper case, so each name is
     * normalised ({@link ConfigurationPropertyName#adapt}) and compared in Spring Boot's uniform form. Planted files
     * in those forms are found; a setting beside them that is none of the three is not.
     */
    @Test
    void theManagementPathCheckFindsEveryFormSpringBootBinds(@TempDir Path root) throws IOException {
        Files.writeString(root.resolve("application-planted.yaml"), """
                management:
                  endpoints:
                    web:
                      basePath: /manage
                      pathMapping:
                        health: health/
                      exposure:
                        include: health
                  endpoint:
                    health:
                      group:
                        custom:
                          additional_path: "server:/ready"
                """);
        Files.writeString(
                root.resolve("application-planted.properties"),
                "management.endpoints.web.Base-Path=/other\nmanagement.endpoints.web.path_mapping.info=about\n");

        assertThat(managementPathSettings(List.of(root)))
                .containsExactlyInAnyOrder(
                        "application-planted.properties: management.endpoints.web.Base-Path",
                        "application-planted.properties: management.endpoints.web.path_mapping.info",
                        "application-planted.yaml: management.endpoints.web.basePath",
                        "application-planted.yaml: management.endpoints.web.pathMapping.health",
                        "application-planted.yaml: management.endpoint.health.group.custom.additional_path");
    }

    private static final ConfigurationPropertyName PATH_MAPPING =
            ConfigurationPropertyName.of("management.endpoints.web.path-mapping");
    private static final ConfigurationPropertyName BASE_PATH =
            ConfigurationPropertyName.of("management.endpoints.web.base-path");
    private static final ConfigurationPropertyName HEALTH_GROUPS =
            ConfigurationPropertyName.of("management.endpoint.health.group");

    /** Every name in the configuration files under {@code roots} that sets one of the three, as "file: name". */
    private static List<String> managementPathSettings(List<Path> roots) throws IOException {
        List<String> found = new ArrayList<>();
        for (Path file : configurationFiles(roots)) {
            PropertySourceLoader loader = file.getFileName().toString().endsWith(".properties")
                    ? new PropertiesPropertySourceLoader()
                    : new YamlPropertySourceLoader();
            for (PropertySource<?> source : loader.load(file.toString(), new FileSystemResource(file))) {
                for (String property : ((EnumerablePropertySource<?>) source).getPropertyNames()) {
                    if (setsAManagementPath(property)) {
                        found.add(file.getFileName() + ": " + property);
                    }
                }
            }
        }
        return found;
    }

    /**
     * Whether {@code property}, in whatever form Spring Boot binds it, is a path mapping, the base path or a health
     * group's additional path (compared in the uniform form: lower case, no dashes or underscores).
     */
    private static boolean setsAManagementPath(String property) {
        ConfigurationPropertyName name = ConfigurationPropertyName.adapt(property, '.');
        return PATH_MAPPING.equals(name)
                || PATH_MAPPING.isAncestorOf(name)
                || BASE_PATH.equals(name)
                || (HEALTH_GROUPS.isAncestorOf(name)
                        && "additionalpath".equals(name.getLastElement(ConfigurationPropertyName.Form.UNIFORM)));
    }

    /** The walk above finds configuration files in sub-folders such as {@code config/}, and only those. */
    @Test
    void theConfigurationFileWalkCoversTheConfigFolder(@TempDir Path root) throws IOException {
        Files.createDirectories(root.resolve("config/departments"));
        for (String file : List.of(
                "application.yaml",
                "config/application.yml",
                "config/application-demo.properties",
                "config/departments/micro.json",
                "applications.txt",
                "logback-spring.xml")) {
            Files.writeString(root.resolve(file), "x: y\n");
        }

        assertThat(configurationFiles(List.of(root)))
                .extracting(file -> root.relativize(file).toString().replace('\\', '/'))
                .containsExactlyInAnyOrder(
                        "application.yaml", "config/application.yml", "config/application-demo.properties");
    }

    /** Every {@code application*.yaml}, {@code .yml} or {@code .properties} file under the roots, at any depth. */
    private static List<Path> configurationFiles(List<Path> roots) throws IOException {
        List<Path> files = new ArrayList<>();
        for (Path root : roots) {
            try (Stream<Path> walked = Files.walk(root)) {
                walked.filter(Files::isRegularFile)
                        .filter(file -> {
                            String name = file.getFileName().toString();
                            return name.startsWith("application")
                                    && (name.endsWith(".yaml")
                                            || name.endsWith(".yml")
                                            || name.endsWith(".properties"));
                        })
                        .sorted()
                        .forEach(files::add);
            }
        }
        return files;
    }

    @Test
    void composeFilePassesOnlyTheDatabasePasswordAndAvoidsTheDefaultPort() throws IOException {
        String compose = java.nio.file.Files.readString(java.nio.file.Path.of("compose.yaml"));

        assertThat(compose).doesNotContain("env_file");
        assertThat(compose).contains("POSTGRES_PASSWORD: ${POSTGRES_PASSWORD:?");
        assertThat(compose).contains("'127.0.0.1:5433:5432'");
        assertThat(compose).contains("image: 'postgres:17'");
        assertThat(compose).contains("command: ['postgres', '-c', 'log_error_verbosity=terse']");
    }

    private static PropertySource<?> load(String file) throws IOException {
        List<PropertySource<?>> sources = new YamlPropertySourceLoader().load(file, new ClassPathResource(file));
        assertThat(sources).hasSize(1);
        return sources.getFirst();
    }
}
