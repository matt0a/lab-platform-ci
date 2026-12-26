package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.testsupport.IdentityModeArguments;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.util.StringUtils;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Who can read the OpenAPI description and Swagger UI, proved with real application startups on PostgreSQL 17
 * and real HTTP requests (plan step S1.11, privacy-security review of S1.5):
 *
 * <ul>
 *   <li>default, {@code ci} and {@code demo}: never public. Without a token 401, with a valid token 404 (springdoc
 *       is switched off);
 *   <li>{@code dev}: the description and Swagger UI answer without a token; the rest of the API still needs one.
 * </ul>
 *
 * <p>Tests never read the developer's {@code .env} (plan §2.1), but {@code application-dev.yaml} and
 * {@code application-demo.yaml} import it and start Docker Compose. For those two profiles the startup therefore
 * uses the shared stand-in {@link ProfileFilesWithoutDotEnv}: no configuration files are loaded by Spring Boot, and
 * the real {@code application.yaml} and {@code application-<profile>.yaml} contents are added instead, minus exactly
 * the {@code .env} import and the Compose settings (asserted here). Default and {@code ci} use Spring Boot's normal
 * file loading. Profiles are passed as command-line arguments, which override Failsafe's {@code test} profile.
 *
 * <p>The same four starts (default, {@code ci}, {@code demo}, {@code dev}) are the startup check of plan D110 ("S3.12
 * removed from the MVP build", row 6): no bean class is under {@code gy.gov.moh.nphrl.labplatform.assistant}, and the
 * captured output names neither "anthropic" nor "question box".
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class ApiDocsExposureIT {

    private static final String ASSISTANT_PACKAGE = "gy.gov.moh.nphrl.labplatform.assistant";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private static final String JWT_SECRET = "fake-test-only-api-docs-exposure-it-jwt-secret-000000000";
    private static final String SEED_PASSWORD = "fake-test-only-seed-password";

    /** Profiles whose configuration file imports {@code .env}: started from the file contents, see class doc. */
    private static final Set<String> DOT_ENV_PROFILES = Set.of("dev", "demo");

    private static final List<String> DOCS_PATHS = List.of(
            "/v3/api-docs",
            "/v3/api-docs.yaml",
            "/v3/api-docs/swagger-config",
            "/swagger-ui/index.html",
            "/swagger-ui.html");

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * A token of the seeded Admin, from the ci start below. Main-application plan M3.9: the default profile runs in the
     * {@code oidc} identity mode, which has no local sign-in, so its case uses this token (same database, same signing
     * key; the token path stays accepted until M3.28). Plumbing only: the assertions are unchanged.
     */
    private static String ciToken;

    /** The default profile seeds no users; one ci startup creates the role logins used for tokens. */
    @BeforeAll
    static void seedUsers() throws Exception {
        try (ConfigurableApplicationContext context = start("ci")) {
            ciToken = token(port(context));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "ci", "demo"})
    void neverPublicOutsideDev(String profile, CapturedOutput output) throws Exception {
        int startedBefore = started(output);
        try (ConfigurableApplicationContext context = start(profile)) {
            assertThat(context.getEnvironment().getActiveProfiles())
                    .containsExactly(profile.isEmpty() ? new String[0] : new String[] {profile});
            assertThat(context.getEnvironment().getProperty("springdoc.api-docs.enabled", Boolean.class))
                    .isFalse();
            assertThat(context.getEnvironment().getProperty("springdoc.swagger-ui.enabled", Boolean.class))
                    .isFalse();
            assertNoAiService(context, output, startedBefore);

            int port = port(context);
            String token = profile.isEmpty() ? ciToken : token(port);
            for (String path : DOCS_PATHS) {
                assertThat(get(port, path, null).statusCode())
                        .as(profile + " " + path + " without a token")
                        .isEqualTo(401);
                assertThat(get(port, path, token).statusCode())
                        .as(profile + " " + path + " with a token: switched off")
                        .isEqualTo(404);
            }
        }
    }

    @Test
    void publicInDev(CapturedOutput output) throws Exception {
        int startedBefore = started(output);
        try (ConfigurableApplicationContext context = start("dev")) {
            assertThat(context.getEnvironment().getActiveProfiles()).containsExactly("dev");
            assertThat(context.getEnvironment().getProperty("server.address")).isEqualTo("127.0.0.1");
            assertNoAiService(context, output, startedBefore);
            int port = port(context);

            HttpResponse<String> docs = get(port, "/v3/api-docs", null);
            assertThat(docs.statusCode()).isEqualTo(200);
            JsonNode api = JSON.readTree(docs.body());
            assertThat(api.get("openapi").asString()).startsWith("3.1");
            assertThat(api.get("paths").propertyNames()).contains("/api/v1/auth/login", "/api/v1/me");

            assertThat(get(port, "/v3/api-docs/swagger-config", null).statusCode())
                    .isEqualTo(200);
            HttpResponse<String> swaggerUi = get(port, "/swagger-ui/index.html", null);
            assertThat(swaggerUi.statusCode()).isEqualTo(200);
            assertThat(swaggerUi.body()).contains("swagger-ui");
            // A stale or forged token does not get in the way of reading the description.
            assertThat(get(port, "/v3/api-docs", "not-a-valid-token").statusCode())
                    .isEqualTo(200);

            // Only reading the docs is public: the API and other methods still need a token.
            assertThat(get(port, "/api/v1/me", null).statusCode()).isEqualTo(401);
            assertThat(send(HttpRequest.newBuilder()
                                    .uri(uri(port, "/v3/api-docs"))
                                    .POST(HttpRequest.BodyPublishers.noBody()))
                            .statusCode())
                    .isEqualTo(401);
            assertThat(get(port, "/actuator/env", null).statusCode()).isEqualTo(404);
        }
    }

    /** The shared dev/demo stand-in drops only the {@code .env} import and the Compose settings. */
    @ParameterizedTest
    @ValueSource(strings = {"dev", "demo"})
    void configFileStandInDropsOnlyDotEnvAndCompose(String profile) {
        Map<String, Object> dropped = ProfileFilesWithoutDotEnv.dropped(profile);

        List<String> expected = new ArrayList<>(List.of(
                "application-" + profile + ".yaml spring.config.import",
                "application-" + profile + ".yaml spring.docker.compose.enabled",
                "application-" + profile + ".yaml spring.docker.compose.arguments[0]",
                "application-" + profile + ".yaml spring.docker.compose.arguments[1]",
                // Plan M2.1: the base file's secrets-directory import. Properties added after startup are never
                // imported, so the stand-in leaves it out with the .env import.
                "application.yaml spring.config.import",
                "application.yaml spring.docker.compose.enabled"));
        if (profile.equals("demo")) {
            // The demo profile's rehearsal Compose project (plan S3.7): never started by a test.
            expected.add("application-demo.yaml spring.docker.compose.file");
        }
        assertThat(dropped).containsOnlyKeys(expected);
    }

    private static ConfigurableApplicationContext start(String profile) {
        SpringApplication application = new SpringApplication(LabPlatformApplication.class);
        application.setRegisterShutdownHook(false);
        List<String> args = new ArrayList<>(List.of(
                "--spring.profiles.active=" + profile,
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.security.jwt-secret=" + JWT_SECRET));
        // M3.9: every start states its identity mode. The default profile states oidc with placeholder settings and an
        // empty seed password (oidc refuses one), the others local with the seed password.
        args.addAll(IdentityModeArguments.forProfile(profile));
        if (!profile.isEmpty()) {
            args.add("--labplatform.seed.user-password=" + SEED_PASSWORD);
        }
        if (DOT_ENV_PROFILES.contains(profile)) {
            args.add("--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES);
            ProfileFilesWithoutDotEnv.apply(application, profile);
        }
        ConfigurableApplicationContext context = application.run(args.toArray(String[]::new));
        // The run-time check beside DotEnvStandInScanTest, on every start (default and ci load the real files).
        try {
            ProfileFilesWithoutDotEnv.assertNothingFromDotEnv(context.getEnvironment());
        } catch (AssertionError failure) {
            context.close();
            throw failure;
        }
        return context;
    }

    /**
     * Plan D110, row 6: nothing of the removed AI question box was built, and the output captured so far (since the
     * class started, so it includes this start's own log) names no AI service.
     */
    private static void assertNoAiService(
            ConfigurableApplicationContext context, CapturedOutput output, int startedBefore) {
        ConfigurableListableBeanFactory beans = context.getBeanFactory();
        assertThat(beans.getBeanDefinitionNames()).isNotEmpty().allSatisfy(name -> {
            Class<?> type = beans.getType(name, false);
            BeanDefinition definition = beans.getBeanDefinition(name);
            assertThat(type == null ? "" : type.getName()).as(name).doesNotStartWith(ASSISTANT_PACKAGE);
            assertThat(definition.getBeanClassName() == null ? "" : definition.getBeanClassName())
                    .as(name)
                    .doesNotStartWith(ASSISTANT_PACKAGE);
        });
        // The capture holds this start's own "Started ..." line (so the search below is not vacuous).
        assertThat(started(output)).as("Started lines captured").isGreaterThan(startedBefore);
        assertThat(output.getAll()).doesNotContainIgnoringCase("anthropic").doesNotContainIgnoringCase("question box");
    }

    private static int started(CapturedOutput output) {
        return StringUtils.countOccurrencesOf(output.getAll(), "Started ");
    }

    private static int port(ConfigurableApplicationContext context) {
        return context.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
    }

    private static String token(int port) throws Exception {
        String body = JSON.writeValueAsString(Map.of("username", "admin", "password", SEED_PASSWORD));
        HttpResponse<String> response = send(HttpRequest.newBuilder()
                .uri(uri(port, "/api/v1/auth/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
        assertThat(response.statusCode()).as("login").isEqualTo(200);
        return JSON.readTree(response.body()).get("accessToken").asString();
    }

    private static HttpResponse<String> get(int port, String path, String token) throws Exception {
        HttpRequest.Builder request =
                HttpRequest.newBuilder().uri(uri(port, path)).GET();
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return send(request);
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static URI uri(int port, String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }
}
