package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.github.benmanes.caffeine.cache.Ticker;
import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Plan step S1.5b (D28): the eight demo accounts follow {@code SEED_USER_PASSWORD}. Real {@code ci} startups
 * against one throwaway PostgreSQL 17 database (not the shared test database, whose seeded users the other
 * integration tests log in with):
 *
 * <ul>
 *   <li>a restart with a new password updates exactly the seeded accounts whose hash no longer matches (new
 *       BCrypt hash through the entity, version + 1), the old password stops working, a restart with the same
 *       password changes nothing, and a non-seeded user is never touched;
 *   <li>tokens issued before the change keep working (same signing key, D13);
 *   <li>an unset password with every account present changes nothing and logs a fixed-text warning;
 *   <li>a missing account with an unset password, or an invalid supplied password, fails startup with fixed-text
 *       diagnostics and writes nothing;
 *   <li>affected users are evicted from {@link IdentityLookup} only after a successful commit; a commit that
 *       fails keeps hashes and versions and evicts nothing;
 *   <li>the log never contains a username, a hash or the password (counts only).
 * </ul>
 *
 * All passwords and secrets are fake, test-only values.
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class DevUserSeederPasswordSyncIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private static final String JWT_SECRET = "fake-test-only-password-sync-jwt-secret-0000000000000";
    private static final String PASSWORD_A = "fake-test-only-password-A1";
    private static final String PASSWORD_B = "fake-test-only-password-B2";
    private static final String SENTINEL = "SENTINEL-5w";

    private static final List<String> SEEDED = List.of(
            "admin",
            "director",
            "haemchem.head",
            "haemchem.entry",
            "serology.head",
            "serology.entry",
            "micro.head",
            "micro.entry");
    private static final String PROBE = "probe.unseeded";
    private static final Pattern BCRYPT_HASH = Pattern.compile("\\$2[aby]\\$\\d\\d\\$");

    private final HttpClient http = HttpClient.newHttpClient();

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

    @Test
    void newPasswordReplacesTheOldOneAndTokensIssuedBeforeKeepWorking(CapturedOutput output) throws Exception {
        String tokenBefore;
        try (ConfigurableApplicationContext context = start(PASSWORD_A)) {
            assertThat(login(context, "haemchem.head", PASSWORD_A).statusCode()).isEqualTo(200);
            tokenBefore = accessToken(login(context, "serology.entry", PASSWORD_A));
        }
        insertProbeUser("probe-only-password-0000");
        Map<String, Row> before = users();

        try (ConfigurableApplicationContext context = start(PASSWORD_B)) {
            for (String username : SEEDED) {
                assertThat(login(context, username, PASSWORD_B).statusCode())
                        .as("new password")
                        .isEqualTo(200);
            }
            assertThat(login(context, "haemchem.head", PASSWORD_A).statusCode())
                    .as("old password")
                    .isEqualTo(401);
            assertThat(me(context, tokenBefore).statusCode())
                    .as("token issued before the change")
                    .isEqualTo(200);
        }

        Map<String, Row> after = users();
        PasswordEncoder encoder = new BCryptPasswordEncoder();
        for (String username : SEEDED) {
            Row old = before.get(username);
            Row now = after.get(username);
            assertThat(now.id()).isEqualTo(old.id());
            assertThat(now.version()).isEqualTo(old.version() + 1);
            assertThat(now.grants()).isEqualTo(old.grants());
            assertThat(now.hash()).isNotEqualTo(old.hash()).startsWith("$2a$10$");
            assertThat(encoder.matches(PASSWORD_B, now.hash())).isTrue();
            assertThat(encoder.matches(PASSWORD_A, now.hash())).isFalse();
        }
        assertThat(after.get(PROBE)).as("non-seeded user").isEqualTo(before.get(PROBE));
        assertThat(output.getAll()).contains("Seed users: 0 created, 8 password updated, 0 unchanged");
        assertNoSecretsOrUsernamesIn(output);
    }

    @Test
    void restartWithTheSamePasswordChangesNothing(CapturedOutput output) throws Exception {
        start(PASSWORD_B).close();
        Map<String, Row> before = users();

        start(PASSWORD_B).close();

        assertThat(users()).isEqualTo(before);
        assertThat(output.getAll())
                .contains("Seed users: 8 created, 0 password updated, 0 unchanged")
                .contains("Seed users: 0 created, 0 password updated, 8 unchanged");
        assertNoSecretsOrUsernamesIn(output);
    }

    @Test
    void onlyAccountsWhoseHashNoLongerMatchesAreUpdated(CapturedOutput output) throws Exception {
        start(PASSWORD_A).close();
        insertProbeUser(PASSWORD_A);
        // Two accounts still carry an older password: only they change.
        setHash("director", new BCryptPasswordEncoder().encode(PASSWORD_B));
        setHash("serology.head", new BCryptPasswordEncoder().encode(PASSWORD_B));
        Map<String, Row> before = users();

        start(PASSWORD_A).close();

        Map<String, Row> after = users();
        for (String username : SEEDED) {
            boolean stale = username.equals("director") || username.equals("serology.head");
            if (stale) {
                assertThat(after.get(username).version())
                        .isEqualTo(before.get(username).version() + 1);
                assertThat(new BCryptPasswordEncoder()
                                .matches(PASSWORD_A, after.get(username).hash()))
                        .isTrue();
            } else {
                assertThat(after.get(username)).isEqualTo(before.get(username));
            }
        }
        assertThat(after.get(PROBE))
                .as("non-seeded user with the same password")
                .isEqualTo(before.get(PROBE));
        assertThat(output.getAll()).contains("Seed users: 0 created, 2 password updated, 6 unchanged");
        assertNoSecretsOrUsernamesIn(output);
    }

    @Test
    void unsetPasswordWithEveryAccountPresentChangesNothingAndWarns(CapturedOutput output) throws Exception {
        start(PASSWORD_A).close();
        Map<String, Row> before = users();

        try (ConfigurableApplicationContext context = start("")) {
            assertThat(context.getBean(DevUserSeeder.class)).isNotNull();
        }

        assertThat(users()).isEqualTo(before);
        assertThat(output.getAll())
                .contains(DevUserSeeder.PASSWORD_NOT_SET_WARNING)
                .contains("Seed users: 0 created, 0 password updated, 8 unchanged");
        assertNoSecretsOrUsernamesIn(output);
    }

    @Test
    void missingAccountWithUnsetPasswordFailsStartupAndWritesNothing(CapturedOutput output) throws Exception {
        start(PASSWORD_A).close();
        deleteUser("serology.entry");
        Map<String, Row> before = users();

        Throwable failure = catchThrowable(() -> start("").close());

        assertThat(causes(failure)).anyMatch(InvalidSeedPasswordException.class::isInstance);
        assertThat(output.getAll())
                .contains("APPLICATION FAILED TO START")
                .contains("SEED_USER_PASSWORD is not set")
                .contains("env.example");
        assertThat(users()).isEqualTo(before).doesNotContainKey("serology.entry");
        assertNoSecretsOrUsernamesIn(output);
    }

    @Test
    void invalidSuppliedPasswordFailsStartupWithoutPrintingItAndWritesNothing(CapturedOutput output) throws Exception {
        start(PASSWORD_A).close();
        // One account missing too: it must not be created with the unusable value, nor anything else changed.
        deleteUser("haemchem.entry");
        Map<String, Row> before = users();
        assertThat(before).hasSize(7);

        Throwable tooShort = catchThrowable(() -> start(SENTINEL).close());
        String tooLongValue = SENTINEL + "z".repeat(80);
        Throwable tooLong = catchThrowable(() -> start(tooLongValue).close());

        for (Throwable failure : List.of(tooShort, tooLong)) {
            assertThat(causes(failure)).anyMatch(InvalidSeedPasswordException.class::isInstance);
            for (Throwable cause : causes(failure)) {
                assertThat(String.valueOf(cause.getMessage())).doesNotContain(SENTINEL);
            }
        }
        assertThat(output.getAll())
                .contains("APPLICATION FAILED TO START")
                .contains("SEED_USER_PASSWORD is too short")
                .contains("SEED_USER_PASSWORD is too long")
                .doesNotContain(SENTINEL);
        assertThat(users()).isEqualTo(before).doesNotContainKey("haemchem.entry");
        assertNoSecretsOrUsernamesIn(output);
    }

    @Test
    void affectedUsersAreEvictedOnlyAfterTheCommit() throws Exception {
        try (ConfigurableApplicationContext context = start(PASSWORD_A)) {
            RecordingIdentityLookup lookup = new RecordingIdentityLookup(context);
            Map<String, Row> before = users();
            UUID director = before.get("director").id();
            lookup.loadGrants(director); // cached before the change

            DevUserSeeder.Outcome outcome = seeder(context, lookup, PASSWORD_B).seedUsers();

            assertThat(outcome).isEqualTo(new DevUserSeeder.Outcome(0, 8, 0));
            List<UUID> seededIds =
                    SEEDED.stream().map(username -> before.get(username).id()).toList();
            assertThat(lookup.evictions).extracting(Eviction::userId).containsExactlyInAnyOrderElementsOf(seededIds);
            for (Eviction eviction : lookup.evictions) {
                // Read on a separate connection: only committed data is visible there.
                assertThat(eviction.committedVersion())
                        .as("version visible to other connections at eviction time")
                        .isEqualTo(eviction.versionBefore(before) + 1);
            }
        }
    }

    @Test
    void onlyTheUpdatedUsersAreEvicted() throws Exception {
        try (ConfigurableApplicationContext context = start(PASSWORD_A)) {
            RecordingIdentityLookup lookup = new RecordingIdentityLookup(context);
            // Exactly two accounts carry an older password.
            setHash("director", new BCryptPasswordEncoder().encode(PASSWORD_B));
            setHash("serology.head", new BCryptPasswordEncoder().encode(PASSWORD_B));
            Map<String, Row> before = users();

            DevUserSeeder.Outcome outcome = seeder(context, lookup, PASSWORD_A).seedUsers();

            assertThat(outcome).isEqualTo(new DevUserSeeder.Outcome(0, 2, 6));
            assertThat(lookup.evictions)
                    .extracting(Eviction::userId)
                    .containsExactlyInAnyOrder(
                            before.get("director").id(),
                            before.get("serology.head").id());
            for (Eviction eviction : lookup.evictions) {
                assertThat(eviction.committedVersion()).isEqualTo(eviction.versionBefore(before) + 1);
            }
        }
    }

    @Test
    void failedCommitKeepsHashesAndVersionsAndEvictsNothing(CapturedOutput output) throws Exception {
        try (ConfigurableApplicationContext context = start(PASSWORD_A)) {
            RecordingIdentityLookup lookup = new RecordingIdentityLookup(context);
            Map<String, Row> before = users();

            // A deferred constraint trigger fails the transaction at COMMIT, after the updates were flushed.
            installFailingCommitTrigger();
            Throwable failure;
            try {
                failure =
                        catchThrowable(() -> seeder(context, lookup, PASSWORD_B).seedUsers());
            } finally {
                dropFailingCommitTrigger();
            }

            assertThat(failure).isNotNull();
            assertThat(users()).isEqualTo(before);
            assertThat(lookup.evictions).isEmpty();
            for (Throwable cause : causes(failure)) {
                String text = cause + " " + cause.getMessage();
                assertThat(BCRYPT_HASH.matcher(text).find())
                        .as("BCrypt hash in the exception chain")
                        .isFalse();
                assertThat(text).doesNotContain(PASSWORD_A).doesNotContain(PASSWORD_B);
                for (String username : SEEDED) {
                    assertThat(text).doesNotContain(username);
                }
            }
        }
        assertNoSecretsOrUsernamesIn(output);
    }

    // --- helpers -------------------------------------------------------------------------------------------

    private static ConfigurableApplicationContext start(String seedPassword) {
        SpringApplication application = new SpringApplication(LabPlatformApplication.class);
        application.setRegisterShutdownHook(false);
        return application.run(
                "--spring.profiles.active=ci",
                "--labplatform.identity.mode=local",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.security.jwt-secret=" + JWT_SECRET,
                "--labplatform.seed.user-password=" + seedPassword);
    }

    /** A seeder over the running context's beans, with a recording lookup and the given password. */
    private static DevUserSeeder seeder(
            ConfigurableApplicationContext context, IdentityLookup lookup, String password) {
        return new DevUserSeeder(
                context.getBean(AppUserRepository.class),
                context.getBean(RoleRepository.class),
                context.getBean(UserDepartmentRoleRepository.class),
                context.getBean(DepartmentDirectory.class),
                context.getBean(PasswordEncoder.class),
                new SeedProperties(password),
                context.getBean(PlatformTransactionManager.class),
                lookup);
    }

    private HttpResponse<String> login(ConfigurableApplicationContext context, String username, String password)
            throws IOException, InterruptedException {
        String body = "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}";
        HttpRequest request = HttpRequest.newBuilder(uri(context, "/api/v1/auth/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> me(ConfigurableApplicationContext context, String token)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri(context, "/api/v1/me"))
                .header("Authorization", "Bearer " + token)
                .GET()
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static URI uri(ConfigurableApplicationContext context, String path) {
        return URI.create("http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port") + path);
    }

    private static String accessToken(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(200);
        Matcher matcher =
                Pattern.compile("\"accessToken\"\\s*:\\s*\"([^\"]+)\"").matcher(response.body());
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }

    /** Usernames (the four department logins are distinctive), hashes and passwords never reach the log. */
    private static void assertNoSecretsOrUsernamesIn(CapturedOutput output) {
        String all = output.getAll();
        assertThat(all)
                .doesNotContain(PASSWORD_A)
                .doesNotContain(PASSWORD_B)
                .doesNotContain(JWT_SECRET)
                .doesNotContain(PROBE)
                .doesNotContain("haemchem.head")
                .doesNotContain("haemchem.entry")
                .doesNotContain("serology.head")
                .doesNotContain("serology.entry");
        assertThat(BCRYPT_HASH.matcher(all).find()).as("BCrypt hash in the log").isFalse();
        // "admin" and "director" are common words; check the seeder's own lines for them.
        for (String line : all.lines().filter(l -> l.contains("DevUserSeeder")).toList()) {
            assertThat(line).doesNotContain("admin").doesNotContain("director");
        }
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static void insertProbeUser(String password) throws SQLException {
        try (Connection connection = connect();
                PreparedStatement insert = connection.prepareStatement("""
                        INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at, version)
                        VALUES (?, ?, ?, 'Probe user', true, now(), 0)""")) {
            insert.setObject(1, UUID.randomUUID());
            insert.setString(2, PROBE);
            insert.setString(3, new BCryptPasswordEncoder().encode(password));
            insert.executeUpdate();
        }
    }

    /** Direct SQL, no version change: simulates an account still carrying an older password. */
    private static void setHash(String username, String hash) throws SQLException {
        try (Connection connection = connect();
                PreparedStatement update =
                        connection.prepareStatement("UPDATE app_user SET password_hash = ? WHERE username = ?")) {
            update.setString(1, hash);
            update.setString(2, username);
            assertThat(update.executeUpdate()).isEqualTo(1);
        }
    }

    private static void deleteUser(String username) throws SQLException {
        try (Connection connection = connect();
                PreparedStatement grants = connection.prepareStatement(
                        "DELETE FROM user_department_role WHERE user_id = (SELECT id FROM app_user WHERE username = ?)");
                PreparedStatement user = connection.prepareStatement("DELETE FROM app_user WHERE username = ?")) {
            grants.setString(1, username);
            grants.executeUpdate();
            user.setString(1, username);
            assertThat(user.executeUpdate()).isEqualTo(1);
        }
    }

    private static void installFailingCommitTrigger() throws SQLException {
        try (Connection connection = connect();
                Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE FUNCTION test_fail_at_commit() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                      RAISE EXCEPTION 'forced failure at commit (test only)';
                    END $$""");
            statement.execute("""
                    CREATE CONSTRAINT TRIGGER test_fail_at_commit AFTER UPDATE ON app_user
                      DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION test_fail_at_commit()""");
        }
    }

    private static void dropFailingCommitTrigger() throws SQLException {
        try (Connection connection = connect();
                Statement statement = connection.createStatement()) {
            statement.execute("DROP TRIGGER IF EXISTS test_fail_at_commit ON app_user");
            statement.execute("DROP FUNCTION IF EXISTS test_fail_at_commit()");
        }
    }

    /** username → id, hash, version, grant count. */
    private static Map<String, Row> users() throws SQLException {
        Map<String, Row> users = new TreeMap<>();
        try (Connection connection = connect();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("""
                        SELECT u.username, u.id, u.password_hash, u.version,
                               (SELECT count(*) FROM user_department_role g WHERE g.user_id = u.id) AS grants
                          FROM app_user u""")) {
            while (rs.next()) {
                users.put(
                        rs.getString("username"),
                        new Row(
                                rs.getObject("id", UUID.class),
                                rs.getString("password_hash"),
                                rs.getLong("version"),
                                rs.getLong("grants")));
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

    private record Row(UUID id, String hash, long version, long grants) {}

    /** @param committedVersion the user's version as seen on a separate connection when evict ran */
    private record Eviction(UUID userId, long committedVersion) {
        long versionBefore(Map<String, Row> before) {
            return before.values().stream()
                    .filter(row -> row.id().equals(userId))
                    .findFirst()
                    .orElseThrow()
                    .version();
        }
    }

    /** A real {@link IdentityLookup} that records each eviction with the version other connections see. */
    private static final class RecordingIdentityLookup extends IdentityLookup {

        private final List<Eviction> evictions = new CopyOnWriteArrayList<>();

        RecordingIdentityLookup(ConfigurableApplicationContext context) {
            super(
                    context.getBean(JdbcClient.class),
                    context.getBean(PlatformTransactionManager.class),
                    Ticker.systemTicker());
        }

        @Override
        public void evict(UUID userId) {
            // A new physical connection (not the transaction's): sees committed rows only.
            try (Connection connection = connect();
                    PreparedStatement query =
                            connection.prepareStatement("SELECT version FROM app_user WHERE id = ?")) {
                query.setObject(1, userId);
                try (ResultSet rs = query.executeQuery()) {
                    rs.next();
                    evictions.add(new Eviction(userId, rs.getLong(1)));
                }
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
            super.evict(userId);
        }
    }
}
