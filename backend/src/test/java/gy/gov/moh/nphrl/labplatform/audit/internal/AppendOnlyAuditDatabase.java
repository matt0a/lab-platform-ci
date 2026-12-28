package gy.gov.moh.nphrl.labplatform.audit.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * A PostgreSQL 17 container of one test class's own for the append-only audit log (main-application plan M4.2;
 * section 5d, Erratum 1, E6). Built before the shared two-account test support of M4.2c exists, so it creates its
 * accounts itself, as the container's superuser: the owner {@value #OWNER} (a login, not a superuser, {@code CREATE}
 * on schema {@code public}), the group role {@value #RUNTIME_GROUP} (no login), the runtime login {@value #RUNTIME}
 * (a member of the group, inheriting it, and nothing else) and {@value #DELETER} (a login that is no member of
 * anything; a test may grant it rights). It then runs every migration <strong>by hand as the owner</strong>, through
 * {@link Flyway#configure()} with the owner's credentials and the {@code app_role} placeholder set to the group role,
 * as {@code QcLimitMigrationIT} builds Flyway by hand. No Spring context and no {@code @ServiceConnection} are
 * involved. {@code TEMPORARY} is left to {@code PUBLIC}, as on a database nobody provisioned, so the shadowing case
 * can test the purge function on its own.
 *
 * <p>The passwords are made up per run and used only on this container.
 */
final class AppendOnlyAuditDatabase implements AutoCloseable {

    static final String OWNER = "labplatform_owner";
    static final String RUNTIME_GROUP = "labplatform_runtime";
    static final String RUNTIME = "labplatform_app";
    static final String DELETER = "labplatform_deleter";

    /** The error the trigger raises: RAISE EXCEPTION's SQLSTATE and the fixed text. */
    static final String RAISED = "P0001";

    /** A refused privilege (also "must be owner"). */
    static final String NO_PRIVILEGE = "42501";

    private final PostgreSQLContainer container;
    private final String password = "made-up-" + UUID.randomUUID();

    private AppendOnlyAuditDatabase(PostgreSQLContainer container) {
        this.container = container;
    }

    /** Starts the container, creates the accounts and migrates the database {@code test} as the owner. */
    static AppendOnlyAuditDatabase start() throws SQLException {
        PostgreSQLContainer container = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
                .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");
        container.start();
        AppendOnlyAuditDatabase database = new AppendOnlyAuditDatabase(container);
        // A step after the start that fails stops the container here (code review round 2, suggestion 12): the caller
        // never gets the handle, so its @AfterAll could not.
        try {
            try (Connection superuser = database.superuser()) {
                execute(superuser, "CREATE ROLE " + OWNER + " LOGIN NOSUPERUSER PASSWORD '" + database.password + "'");
                execute(superuser, "GRANT CREATE ON SCHEMA public TO " + OWNER);
                execute(superuser, "CREATE ROLE " + RUNTIME_GROUP + " NOLOGIN");
                execute(
                        superuser,
                        "CREATE ROLE " + RUNTIME + " LOGIN NOSUPERUSER PASSWORD '" + database.password + "'");
                execute(superuser, "GRANT " + RUNTIME_GROUP + " TO " + RUNTIME + " WITH INHERIT TRUE");
                execute(
                        superuser,
                        "CREATE ROLE " + DELETER + " LOGIN NOSUPERUSER PASSWORD '" + database.password + "'");
            }
            migrate(database.url("test"), OWNER, database.password, RUNTIME_GROUP);
        } catch (SQLException | RuntimeException failure) {
            container.stop();
            throw failure;
        }
        return database;
    }

    /** Every migration of {@code db/migration}, by hand, with the given account and {@code app_role}. */
    static void migrate(String url, String user, String password, String appRole) {
        Flyway.configure()
                .dataSource(url, user, password)
                .locations("classpath:db/migration")
                .placeholders(Map.of("app_role", appRole))
                .outputQueryResults(false)
                .load()
                .migrate();
    }

    String url(String database) {
        return "jdbc:postgresql://" + container.getHost() + ":" + container.getMappedPort(5432) + "/" + database;
    }

    Connection superuser() throws SQLException {
        return DriverManager.getConnection(url("test"), container.getUsername(), container.getPassword());
    }

    Connection superuser(String database) throws SQLException {
        return DriverManager.getConnection(url(database), container.getUsername(), container.getPassword());
    }

    String superuserName() {
        return container.getUsername();
    }

    String superuserPassword() {
        return container.getPassword();
    }

    /** A connection as {@code login} to the database {@code test}, with auto-commit off. */
    Connection as(String login) throws SQLException {
        Connection connection = DriverManager.getConnection(url("test"), login, password);
        connection.setAutoCommit(false);
        return connection;
    }

    @Override
    public void close() {
        container.stop();
    }

    // ---- SQL helpers ----

    static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    static long count(Connection connection, String sql, Object... parameters) throws SQLException {
        return Long.parseLong(one(connection, sql, parameters));
    }

    /** The first column of the first row as text (null for SQL NULL). */
    static String one(Connection connection, String sql, Object... parameters) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            try (ResultSet rows = statement.executeQuery()) {
                assertThat(rows.next()).as("a row from: " + sql).isTrue();
                return rows.getString(1);
            }
        }
    }

    static int update(Connection connection, String sql, Object... parameters) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            return statement.executeUpdate();
        }
    }

    /**
     * Inserts one audit row with no actor and no department, {@code occurred_at} given as an SQL expression on
     * {@code now()} (for example {@code now() - interval '3 years'}); returns its id.
     */
    static UUID insertAuditRow(Connection connection, String action, String occurredAt) throws SQLException {
        UUID id = UUID.randomUUID();
        update(
                connection,
                "INSERT INTO audit_event (id, event_id, occurred_at, actor_id, action, entity_type, entity_id,"
                        + " department_id, diff) VALUES (?, ?, " + occurredAt + ", NULL, ?, 'TEST', NULL, NULL, '{}')",
                id,
                UUID.randomUUID(),
                action);
        return id;
    }

    static boolean exists(Connection connection, UUID auditRow) throws SQLException {
        return count(connection, "SELECT count(*) FROM audit_event WHERE id = ?", auditRow) == 1;
    }

    /** Calls the purge function; {@code cutoff} is an SQL expression on {@code now()}. */
    static long purge(Connection connection, String category, String cutoff, UUID recordId, UUID eventId)
            throws SQLException {
        return count(
                connection, "SELECT labplatform_audit_purge(?, " + cutoff + ", ?, ?)", category, recordId, eventId);
    }

    /** The SQL error {@code sql} raises on {@code connection}, which is then rolled back. */
    static SQLException refusal(Connection connection, String sql, Object... parameters) throws SQLException {
        SQLException refused = catchThrowableOfType(SQLException.class, () -> update(connection, sql, parameters));
        connection.rollback();
        assertThat((Throwable) refused).as("refused: " + sql).isNotNull();
        return refused;
    }
}
