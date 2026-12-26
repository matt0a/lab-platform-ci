package gy.gov.moh.nphrl.labplatform.identity.internal;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The session-check connections (main-application plan M3.10a, section 5a (c), "A fresh snapshot on its own connection"
 * and "Where the second pool lives"): a private {@link HikariDataSource}, <b>not a {@code DataSource} bean</b>, so Spring
 * Boot's data source, JPA, the JPA transaction manager, Flyway, the health indicators and the pool metrics stay exactly
 * as they are (each takes the {@code DataSource} beans only; {@code SessionCheckConnectionsIT} pins the first four).
 *
 * <ul>
 *   <li><b>Where it connects.</b> The URL, the user name, the password and the driver come from Spring Boot's effective
 *       {@link JdbcConnectionDetails} bean (Amendment 23: {@code org.springframework.boot.jdbc.autoconfigure}), the bean
 *       Boot builds its own pool from, never from the {@code spring.datasource.*} properties directly: in the tests the
 *       Testcontainers service connection's, in {@code dev} and {@code demo} Docker Compose's, in a deployment and CI
 *       the property-backed one (with the password from the variable or the secrets directory). Boot declares the
 *       property-backed one only while it builds the application's own pool, so a context that declares a
 *       {@code DataSource} bean of its own and no connection details stops at the start with
 *       {@link #NO_CONNECTION_DETAILS}, not with a bare missing-bean error.
 *   <li><b>What is its own.</b> Its size, its two time-outs ({@link SessionCheckPoolProperties}); read-only,
 *       {@code READ COMMITTED} and auto-commit, so a check sees what is committed at that moment, whatever the business
 *       transaction's isolation. PgJDBC's {@code readOnlyMode=always}, so that read-only is the database session's own
 *       state ({@code SET SESSION CHARACTERISTICS AS TRANSACTION READ ONLY}), not only the driver's flag: with the
 *       driver's default ({@code transaction}) a connection in auto-commit is read-only in name only. And PgJDBC's
 *       {@code logServerErrorDetail=false}, as the main pool has it. PgJDBC's {@code socketTimeout} (the query time-out
 *       plus 2 seconds) and {@code connectTimeout} (the connection time-out rounded up to whole seconds), so a check
 *       ends in bounded time even when the database host stops answering and the query time-out's cancel cannot reach
 *       it.
 *   <li><b>What it does.</b> One thing: {@link #read}, the single row of {@code SessionService.stillValid}'s query, which
 *       the service hands over (the SQL text lives in {@code SessionService}, the only class that names the session
 *       table). No connection within the connection time-out, or no answer within the query time-out, or any other
 *       failure the read throws (any {@link RuntimeException}, not only a database one): {@link Unavailable}, never an
 *       answer that could pass a check.
 *   <li><b>Who may use it.</b> Only {@code SessionService} ({@code ScopingArchitectureTest}). It is on
 *       {@code DataAccessArchitectureTest}'s native-SQL allow-list: it runs that one read of {@code user_session} joined
 *       to {@code app_user}, and nothing else.
 *   <li><b>Closed with the context</b> ({@link DisposableBean}, Amendment 23): the pool's connections and its thread are
 *       released on shutdown.
 * </ul>
 *
 * <p>Nothing here logs; Hikari's own start and close lines name the pool ({@value #POOL_NAME}) only.
 */
@Component
class SessionCheckConnections implements DisposableBean {

    static final String POOL_NAME = "session-check";

    /** The start's refusal when the context has no connection details (a fixed text: names settings, no value). */
    static final String NO_CONNECTION_DETAILS = "The session-check connections (labplatform.session.check-pool) take"
            + " the database's address and login from Spring Boot's JDBC connection details, and this application"
            + " context has none. Spring Boot declares them from spring.datasource.url, spring.datasource.username and"
            + " spring.datasource.password, or from a service connection, only while it builds the application's own"
            + " data source: a context that declares a DataSource bean of its own must also declare a"
            + " JdbcConnectionDetails bean.";

    private final HikariDataSource pool;
    private final JdbcClient jdbc;

    SessionCheckConnections(
            ObjectProvider<JdbcConnectionDetails> connectionDetails, SessionCheckPoolProperties properties) {
        JdbcConnectionDetails details = connectionDetails.getIfAvailable();
        if (details == null) {
            throw new IllegalStateException(NO_CONNECTION_DETAILS);
        }
        HikariConfig config = new HikariConfig();
        config.setPoolName(POOL_NAME);
        config.setJdbcUrl(details.getJdbcUrl());
        config.setUsername(details.getUsername());
        config.setPassword(details.getPassword());
        config.setDriverClassName(details.getDriverClassName());
        config.setMaximumPoolSize(properties.size());
        config.setMinimumIdle(0);
        config.setConnectionTimeout(properties.connectionTimeout().toMillis());
        config.setReadOnly(true);
        config.setAutoCommit(true);
        config.setTransactionIsolation("TRANSACTION_READ_COMMITTED");
        // Do not try a connection while the context starts: the main pool's start already reports a database that is
        // not there; a check that finds none answers "unavailable" (fail closed).
        config.setInitializationFailTimeout(-1);
        config.addDataSourceProperty("readOnlyMode", "always");
        config.addDataSourceProperty("logServerErrorDetail", "false");
        // Bounded on a broken network too (unit M3-U4, review 1, code finding 3 and privacy finding 2): the query
        // time-out is enforced by a cancel sent over a new connection, which cannot get through when the database host
        // stops answering, so the socket itself gives up shortly after it (PgJDBC 42.7 socketTimeout, in seconds; its
        // default 0 waits for ever), and opening a connection gives up within about the connection time-out
        // (connectTimeout, in seconds, default 10).
        config.addDataSourceProperty("socketTimeout", String.valueOf(socketTimeoutSeconds(properties)));
        config.addDataSourceProperty("connectTimeout", String.valueOf(connectTimeoutSeconds(properties)));
        this.pool = new HikariDataSource(config);
        JdbcTemplate template = new JdbcTemplate(pool);
        template.setQueryTimeout((int) properties.queryTimeout().toSeconds());
        this.jdbc = JdbcClient.create(template);
    }

    /** What a read answers. */
    sealed interface Answer permits Found, Missing, Unavailable {}

    /** The row was read. */
    record Found(SessionCheckRow row) implements Answer {}

    /** No such session. */
    record Missing() implements Answer {}

    /** No connection or no answer within the limits, or any other failure of the read: never "valid". */
    record Unavailable() implements Answer {}

    /**
     * Reads the one row of {@code sql} for {@code sessionId}: a plain {@code SELECT} with no lock, on this pool, in
     * auto-commit. The columns it must return: {@code binding}, {@code idle_deadline}, {@code absolute_deadline},
     * {@code ended_at} and {@code user_active}.
     */
    Answer read(String sql, UUID sessionId) {
        Objects.requireNonNull(sql, "sql");
        Objects.requireNonNull(sessionId, "sessionId");
        return unavailableOnFailure(() -> {
            Optional<SessionCheckRow> row = jdbc.sql(sql)
                    .param("id", sessionId)
                    .query((rs, n) -> new SessionCheckRow(
                            rs.getString("binding"),
                            instant(rs.getObject("idle_deadline", OffsetDateTime.class)),
                            instant(rs.getObject("absolute_deadline", OffsetDateTime.class)),
                            instant(rs.getObject("ended_at", OffsetDateTime.class)),
                            rs.getBoolean("user_active")))
                    .optional();
            return row.<Answer>map(Found::new).orElseGet(Missing::new);
        });
    }

    /**
     * The read's answer, or {@link Unavailable} if it threw any {@link RuntimeException}: a connection not obtained in
     * time ({@code CannotGetJdbcConnectionException}), a cancelled statement ({@code QueryTimeoutException}), anything
     * else from the database ({@code DataAccessException}), and also anything that is not a data access exception (unit
     * M3-U4, review 1, code finding 3), so the check never answers with an unexpected exception and never says "valid"
     * when it could not read. An {@link Error} is not caught: it goes up, and the guarded commit (M3.11a) rolls back.
     */
    static Answer unavailableOnFailure(Supplier<Answer> reading) {
        try {
            return reading.get();
        } catch (RuntimeException unavailable) {
            // M3.11a: one fixed, rate-limited line naming the exception's class only, so a check that refuses every
            // guarded write can be diagnosed (unit M3-U4's privacy review, "make refused checks visible").
            SessionCheckRefusals.failed(unavailable.getClass());
            return new Unavailable();
        }
    }

    /** PgJDBC's {@code socketTimeout} of the pool: the query time-out plus 2 seconds, in whole seconds. */
    static long socketTimeoutSeconds(SessionCheckPoolProperties properties) {
        return properties.queryTimeout().toSeconds() + 2;
    }

    /** PgJDBC's {@code connectTimeout} of the pool: the connection time-out rounded up to whole seconds, at least 1. */
    static long connectTimeoutSeconds(SessionCheckPoolProperties properties) {
        long millis = properties.connectionTimeout().toMillis();
        return Math.max(1, (millis + 999) / 1000);
    }

    /** The driver properties the pool was given, for tests only (a copy). */
    Properties driverPropertiesForTest() {
        Properties copy = new Properties();
        copy.putAll(pool.getDataSourceProperties());
        return copy;
    }

    /** True once the pool is closed. */
    boolean isClosed() {
        return pool.isClosed();
    }

    /**
     * A connection of this pool, for tests only: a test holds every connection to show that a check then answers
     * "unavailable" within the connection time-out, and compares where this pool and the main one connect.
     */
    Connection borrowForTest() throws SQLException {
        return pool.getConnection();
    }

    @Override
    public void destroy() {
        pool.close();
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
