package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.testsupport.IdentityModeArguments;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Real application startups against one throwaway PostgreSQL 17 database (plan step S1.5):
 *
 * <ul>
 *   <li>the user seeder runs in the {@code ci} profile and not in the default or {@code test} profiles (dev and
 *       demo are covered by {@code DevUserSeederProfileTest}: starting them here would read the developer's
 *       {@code .env});
 *   <li>a missing or too short {@code SEED_USER_PASSWORD} fails startup with a clear report that never prints
 *       the value (sentinel);
 *   <li>a restart is idempotent: no new users, unchanged ids and hashes, and no password needed once every
 *       seed user exists.
 * </ul>
 *
 * The profile is passed as a command-line argument, which overrides the {@code spring.profiles.active=test}
 * system property set by Failsafe.
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class DevUserSeederStartupIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private static final String JWT_SECRET = "fake-test-only-startup-it-jwt-secret-000000000000000";
    private static final String VALID_PASSWORD = "fake-test-only-seed-password";
    private static final String SENTINEL = "SENTINEL-7q";

    @BeforeEach
    void removeUsers() throws SQLException {
        try (Connection connection = connect();
                Statement statement = connection.createStatement()) {
            // The schema exists only after the first startup has run Flyway.
            statement.execute("""
                    DO $$ BEGIN
                      IF to_regclass('public.app_user') IS NOT NULL THEN
                        DELETE FROM user_department_role;
                        DELETE FROM app_user;
                      END IF;
                    END $$""");
        }
    }

    /**
     * Main-application plan M3.9 (the compatibility table's M3.9 row): the default-profile start now states the
     * {@code oidc} identity mode with placeholder provider settings and no seed password ({@code local} is refused
     * without a profile, and {@code SEED_USER_PASSWORD} in {@code oidc}); the assertions are unchanged.
     */
    @ParameterizedTest
    @ValueSource(strings = {"", "test"})
    void seederDoesNotRunOutsideDevDemoAndCi(String profile) throws SQLException {
        try (ConfigurableApplicationContext context = start(profile, profile.isEmpty() ? "" : VALID_PASSWORD)) {
            assertThat(context.getEnvironment().getActiveProfiles())
                    .containsExactly(profile.isEmpty() ? new String[0] : new String[] {profile});
            assertThat(context.getBeanNamesForType(DevUserSeeder.class)).isEmpty();
        }
        assertThat(userCount()).isZero();
    }

    @Test
    void tooShortPasswordFailsStartupWithoutPrintingIt(CapturedOutput output) throws SQLException {
        Throwable failure = catchThrowable(() -> start("ci", SENTINEL).close());

        assertThat(failure).isNotNull();
        assertThat(causes(failure)).anyMatch(InvalidSeedPasswordException.class::isInstance);
        for (Throwable cause : causes(failure)) {
            assertThat(String.valueOf(cause.getMessage())).doesNotContain(SENTINEL);
        }
        assertThat(output.getAll())
                .contains("APPLICATION FAILED TO START")
                .contains("SEED_USER_PASSWORD is too short")
                .doesNotContain(SENTINEL);
        assertThat(userCount()).isZero();
    }

    @Test
    void missingPasswordFailsStartupWithAClearMessage(CapturedOutput output) throws SQLException {
        Throwable failure = catchThrowable(() -> start("ci", "").close());

        assertThat(causes(failure)).anyMatch(InvalidSeedPasswordException.class::isInstance);
        assertThat(output.getAll())
                .contains("APPLICATION FAILED TO START")
                .contains("SEED_USER_PASSWORD is not set")
                .contains("env.example");
        assertThat(userCount()).isZero();
    }

    @Test
    void ciStartupSeedsOnceAndARestartChangesNothing(CapturedOutput output) throws SQLException {
        try (ConfigurableApplicationContext context = start("ci", VALID_PASSWORD)) {
            assertThat(context.getEnvironment().getActiveProfiles()).containsExactly("ci");
        }
        Map<String, String> afterFirstStart = users();
        assertThat(afterFirstStart)
                .containsOnlyKeys(
                        "admin",
                        "director",
                        "haemchem.head",
                        "haemchem.entry",
                        "serology.head",
                        "serology.entry",
                        "micro.head",
                        "micro.entry");
        assertThat(output.getAll()).contains("Seed users: 8 created, 0 password updated, 0 unchanged");

        // Restart without any password: nothing to create, so none is needed.
        try (ConfigurableApplicationContext context = start("ci", "")) {
            assertThat(context.getBean(DevUserSeeder.class)).isNotNull();
        }
        assertThat(users()).isEqualTo(afterFirstStart);
        assertThat(output.getAll()).contains("Seed users: 0 created, 0 password updated, 8 unchanged");

        assertThat(output.getAll()).doesNotContain(VALID_PASSWORD).doesNotContain(JWT_SECRET);
        assertThat(output.getAll()).doesNotMatch("(?s).*\\$2[aby]\\$\\d\\d\\$.*");
    }

    /**
     * M3.9: the full application in the {@code oidc} identity mode (no profile) has no local-password bean at all (no
     * password encoder, no seeder, no local sign-in service or controller), creates no user, and its local sign-in path
     * answers 404. Positive control: the same path in a {@code ci} start answers something other than 404 (a refused
     * sign-in, 400).
     */
    @Test
    void theOidcModeHasNoLocalPasswordBeanAndTheLocalSignInPathAnswers404() throws Exception {
        try (ConfigurableApplicationContext context = start("", "")) {
            assertThat(context.getEnvironment().getProperty("labplatform.identity.mode"))
                    .isEqualTo("oidc");
            for (Class<?> local : List.of(
                    org.springframework.security.crypto.password.PasswordEncoder.class,
                    DevUserSeeder.class,
                    LoginService.class,
                    AuthController.class,
                    PasswordCheckGate.class,
                    LoginAttemptLimiter.class)) {
                assertThat(context.getBeanNamesForType(local))
                        .as(local.getSimpleName())
                        .isEmpty();
            }
            assertThat(postEmptyLogin(context))
                    .as("the local sign-in path in oidc mode")
                    .isEqualTo(404);
        }
        assertThat(userCount()).isZero();

        try (ConfigurableApplicationContext context = start("ci", VALID_PASSWORD)) {
            assertThat(postEmptyLogin(context))
                    .as("positive control: the path exists in local mode")
                    .isNotEqualTo(404);
        }
    }

    /**
     * The start of each case. Every start states its identity mode (M3.9): {@code local} with a profile ({@code ci},
     * {@code test}), {@code oidc} with placeholder provider settings (the {@code .invalid} domain names nothing real)
     * without one.
     */
    private static ConfigurableApplicationContext start(String profile, String seedPassword) {
        SpringApplication application = new SpringApplication(LabPlatformApplication.class);
        application.setRegisterShutdownHook(false);
        List<String> arguments = new ArrayList<>(List.of(
                "--spring.profiles.active=" + profile,
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.security.jwt-secret=" + JWT_SECRET));
        arguments.addAll(IdentityModeArguments.forProfile(profile));
        if (profile.isEmpty()) {
            // The oidc arguments carry the empty seed password; a second one would be joined to it with a comma.
            assertThat(seedPassword).as("no seed password in the oidc start").isEmpty();
        } else {
            arguments.add("--labplatform.seed.user-password=" + seedPassword);
        }
        return application.run(arguments.toArray(String[]::new));
    }

    /** The status of {@code POST /api/v1/auth/login} with an empty JSON object, on the started server. */
    private static int postEmptyLogin(ConfigurableApplicationContext context) throws Exception {
        String port = context.getEnvironment().getProperty("local.server.port");
        java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder(
                        java.net.URI.create("http://127.0.0.1:" + port + "/api/v1/auth/login"))
                .header("Content-Type", "application/json")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString("{}"))
                .build();
        try (java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient()) {
            return client.send(request, java.net.http.HttpResponse.BodyHandlers.discarding())
                    .statusCode();
        }
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static int userCount() throws SQLException {
        try (Connection connection = connect();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SELECT count(*) FROM app_user")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    /** username → id|hash|version|grant count. */
    private static Map<String, String> users() throws SQLException {
        Map<String, String> users = new TreeMap<>();
        try (Connection connection = connect();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("""
                        SELECT u.username, u.id::text || '|' || u.password_hash || '|' || u.version || '|'
                               || (SELECT count(*) FROM user_department_role g WHERE g.user_id = u.id)
                          FROM app_user u""")) {
            while (rs.next()) {
                users.put(rs.getString(1), rs.getString(2));
            }
        }
        return users;
    }

    private static List<Throwable> causes(Throwable failure) {
        List<Throwable> chain = new ArrayList<>();
        for (Throwable t = failure; t != null && !chain.contains(t); t = t.getCause()) {
            chain.add(t);
        }
        return chain;
    }
}
