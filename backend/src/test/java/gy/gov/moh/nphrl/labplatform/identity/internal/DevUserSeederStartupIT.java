package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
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

    @ParameterizedTest
    @ValueSource(strings = {"", "test"})
    void seederDoesNotRunOutsideDevDemoAndCi(String profile) throws SQLException {
        try (ConfigurableApplicationContext context = start(profile, VALID_PASSWORD)) {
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

    private static ConfigurableApplicationContext start(String profile, String seedPassword) {
        SpringApplication application = new SpringApplication(LabPlatformApplication.class);
        application.setRegisterShutdownHook(false);
        return application.run(
                "--spring.profiles.active=" + profile,
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.security.jwt-secret=" + JWT_SECRET,
                "--labplatform.seed.user-password=" + seedPassword);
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
