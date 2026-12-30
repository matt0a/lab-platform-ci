package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.identity.SessionEndReason;
import gy.gov.moh.nphrl.labplatform.identity.SessionMethod;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.StartedSession;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionService.Validity;
import jakarta.persistence.EntityManagerFactory;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.springframework.orm.jpa.EntityManagerFactoryInfo;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The session-check connections (main-application plan M3.10a, section 5a (c), "A fresh snapshot on its own
 * connection" and "Where the second pool lives"; Amendment 23 adds the close). Started with the existing
 * {@link TestcontainersConfiguration} ({@code @ServiceConnection}) and no {@code spring.datasource} URL, user or password
 * property, so the private pool can only have found the database through Spring Boot's {@link JdbcConnectionDetails}.
 * Its own context and database (the marker property), since some tests hold both check connections and one locks the
 * session table. Synthetic role-style logins only; the session clock is the system's unless a test sets it.
 */
// The default (mock) web environment: with none, the security configuration's filter chains find no HttpSecurity
// (as SessionServiceIT found in M3.10).
@SpringBootTest(
        properties = {
            "labplatform.jobs.worker.enabled=false",
            "labplatform.jobs.purge-cron=-",
            "labplatform.events.recovery-cron=-",
            "labplatform.test.fixture=session-check-connections"
        })
@Import({TestcontainersConfiguration.class, SessionCheckConnectionsIT.ClockBean.class})
class SessionCheckConnectionsIT {

    private static final String HASH = new BCryptPasswordEncoder(4).encode("synthetic-test-only");

    @Autowired
    private SessionCheckConnections connections;

    @Autowired
    private SessionService sessions;

    @Autowired
    private SettableClock clock;

    @Autowired
    private SessionCheckPoolProperties properties;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private JdbcConnectionDetails connectionDetails;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private Environment environment;

    @AfterEach
    void theSystemsClockAgain() {
        clock.set(null);
    }

    @Test
    void withoutAnyDatasourcePropertyBothPoolsReachTheSameDatabase() throws Exception {
        for (String property :
                new String[] {"spring.datasource.url", "spring.datasource.username", "spring.datasource.password"}) {
            assertThat(environment.getProperty(property)).as(property).isNull();
        }

        String main;
        try (Connection connection = dataSource.getConnection()) {
            main = whereConnected(connection);
        }
        try (Connection check = connections.borrowForTest()) {
            assertThat(whereConnected(check)).isEqualTo(main);
            assertThat(check.isReadOnly()).isTrue();
            assertThat(check.getAutoCommit()).isTrue();
            assertThat(check.getTransactionIsolation()).isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
        }
    }

    /**
     * Read-only in the database itself, not only in the driver's flag (PgJDBC's {@code readOnlyMode=always}, a choice of
     * the builder beyond the plan's "read-only"): the server reports the session read-only and refuses a write; a
     * connection of the main pool, the control, is not read-only.
     */
    @Test
    void aCheckConnectionIsReadOnlyInTheDatabase() throws Exception {
        try (Connection check = connections.borrowForTest()) {
            assertThat(show(check, "transaction_read_only")).isEqualTo("on");
            assertThat(show(check, "transaction_isolation")).isEqualTo("read committed");
            try (Statement write = check.createStatement()) {
                assertThat(catchSqlState(() -> write.execute("DELETE FROM user_session WHERE false")))
                        .as("read_only_sql_transaction")
                        .isEqualTo("25006");
            }
        }
        try (Connection main = dataSource.getConnection()) {
            assertThat(show(main, "transaction_read_only"))
                    .as("the main pool, the control")
                    .isEqualTo("off");
        }
    }

    @Test
    void aSessionEndedThroughTheMainPoolIsSeenEndedThroughTheCheckPool() {
        Instant now = clock.now();
        StartedSession started = sessions.start(user("check.ended"), SessionMethod.LOCAL, null, now);

        assertThat(sessions.stillValid(started.sessionId(), started.binding(), now))
                .as("positive control")
                .isEqualTo(Validity.VALID);
        assertThat(sessions.stillValid(started.sessionId(), SessionTokens.newValue(), now))
                .isEqualTo(Validity.CHANGED);
        clock.set(now.plus(Duration.ofDays(1)));
        assertThat(sessions.stillValid(started.sessionId(), started.binding(), now))
                .as("past its deadlines")
                .isEqualTo(Validity.ENDED);
        clock.set(null);

        sessions.end(started.sessionId(), SessionEndReason.SIGNED_OUT, now);

        assertThat(sessions.stillValid(started.sessionId(), started.binding(), now))
                .isEqualTo(Validity.ENDED);
        assertThat(sessions.stillValid(UUID.randomUUID(), started.binding(), now))
                .as("unknown")
                .isEqualTo(Validity.ENDED);
    }

    /**
     * A {@code REPEATABLE READ} transaction on the main pool that has already read the session keeps seeing it live
     * (the control that its snapshot is old), while the check, on its own connection, sees the sign-out and, in a
     * second case, the user's deactivation, each committed from another connection. Before the two commits the check
     * answers {@code VALID} for both (the positive control inside the transaction).
     */
    @Test
    void aRepeatableReadTransactionDoesNotHideASignOutOrADeactivationFromTheCheck() {
        Instant now = clock.now();
        StartedSession signedOut = sessions.start(user("check.rr-signout"), SessionMethod.LOCAL, null, now);
        UUID deactivatedUser = user("check.rr-deactivated");
        StartedSession deactivated = sessions.start(deactivatedUser, SessionMethod.LOCAL, null, now);
        TransactionTemplate repeatableRead = new TransactionTemplate(transactionManager);
        repeatableRead.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);

        repeatableRead.executeWithoutResult(status -> {
            assertThat(liveInThisSnapshot(signedOut.sessionId())).isTrue();
            assertThat(userEnabled(deactivatedUser)).isTrue();
            assertThat(sessions.stillValid(signedOut.sessionId(), signedOut.binding(), now))
                    .as("positive control, before the commits")
                    .isEqualTo(Validity.VALID);
            assertThat(sessions.stillValid(deactivated.sessionId(), deactivated.binding(), now))
                    .as("positive control, before the commits")
                    .isEqualTo(Validity.VALID);

            // Each in its own committed transaction: end() runs REQUIRES_NEW; the deactivation on a third connection.
            sessions.end(signedOut.sessionId(), SessionEndReason.SIGNED_OUT, now);
            disableOnAThirdConnection(deactivatedUser);

            assertThat(liveInThisSnapshot(signedOut.sessionId()))
                    .as("the business transaction's snapshot still shows it live")
                    .isTrue();
            assertThat(userEnabled(deactivatedUser)).as("and the user active").isTrue();
            assertThat(sessions.stillValid(signedOut.sessionId(), signedOut.binding(), now))
                    .isEqualTo(Validity.ENDED);
            assertThat(sessions.stillValid(deactivated.sessionId(), deactivated.binding(), now))
                    .isEqualTo(Validity.ENDED);
        });
    }

    /** With both check connections held, the check answers "unavailable" within the connection time-out, never valid. */
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void withEveryCheckConnectionHeldTheCheckAnswersUnavailableInTime() throws Exception {
        assertThat(properties.size()).isEqualTo(2);
        Instant now = clock.now();
        StartedSession started = sessions.start(user("check.held"), SessionMethod.LOCAL, null, now);

        try (Connection first = connections.borrowForTest();
                Connection second = connections.borrowForTest()) {
            long begun = System.nanoTime();
            Validity validity = sessions.stillValid(started.sessionId(), started.binding(), now);
            Duration waited = Duration.ofNanos(System.nanoTime() - begun);

            assertThat(validity).isEqualTo(Validity.UNAVAILABLE);
            assertThat(waited)
                    .as("waited for the connection time-out, and not much longer")
                    .isGreaterThanOrEqualTo(properties.connectionTimeout().minusMillis(100))
                    .isLessThan(properties.connectionTimeout().plusSeconds(2));
            assertThat(first.isValid(1)).isTrue();
            assertThat(second.isValid(1)).isTrue();
        }
        assertThat(sessions.stillValid(started.sessionId(), started.binding(), now))
                .as("positive control: the connections back, the check answers again")
                .isEqualTo(Validity.VALID);
    }

    /**
     * Codex's re-check of unit M3-U4 (28 Dec 2026): a check that waits for a connection while a deadline passes answers
     * {@code ENDED}, by the time after its read. Begun one second before the deadline with both connections held; the
     * clock moved one second past it once the check is waiting; one connection let go. The row is still not ended, so
     * only the time can tell. The idle deadline here; the absolute one below.
     */
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aCheckThatWaitsPastTheIdleDeadlineAnswersEnded() throws Exception {
        StartedSession started = sessions.start(user("check.wait-idle"), SessionMethod.LOCAL, null, clock.now());
        assertThat(started.idleDeadline()).isBefore(started.absoluteDeadline());

        assertEndedWhenTheWaitCrosses(started, started.idleDeadline());
    }

    /**
     * The absolute deadline: activity has brought the idle deadline up to the cap, so the two are the same instant (a row
     * never has an idle deadline after its absolute one) and the end would be recorded as {@code EXPIRED}.
     */
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aCheckThatWaitsPastTheAbsoluteDeadlineAnswersEnded() throws Exception {
        StartedSession started = sessions.start(user("check.wait-absolute"), SessionMethod.LOCAL, null, clock.now());
        Instant idle = started.idleDeadline();
        while (idle.isBefore(started.absoluteDeadline())) {
            idle = sessions.recordActivity(started.sessionId(), started.binding(), idle.minusSeconds(60))
                    .idleDeadline();
        }
        assertThat(idle).isEqualTo(started.absoluteDeadline());

        assertEndedWhenTheWaitCrosses(started, started.absoluteDeadline());
    }

    private void assertEndedWhenTheWaitCrosses(StartedSession started, Instant deadline) throws Exception {
        Instant admittedAt = deadline.minusSeconds(1);
        clock.set(admittedAt);
        assertThat(sessions.stillValid(started.sessionId(), started.binding(), admittedAt))
                .as("control: valid one second before the deadline")
                .isEqualTo(Validity.VALID);

        Connection second = connections.borrowForTest();
        try (Connection first = connections.borrowForTest();
                ExecutorService thread = Executors.newSingleThreadExecutor()) {
            Future<Validity> check =
                    thread.submit(() -> sessions.stillValid(started.sessionId(), started.binding(), admittedAt));
            SessionCheckWaits.awaitOneWaiting(connections);
            clock.set(deadline.plusSeconds(1));
            second.close();

            assertThat(check.get(10, TimeUnit.SECONDS)).isEqualTo(Validity.ENDED);
        } finally {
            second.close();
        }
        assertThat(jdbc.sql("SELECT ended_at IS NULL FROM user_session WHERE id = :id")
                        .param("id", started.sessionId())
                        .query(Boolean.class)
                        .single())
                .as("nobody had ended the row: the time alone decided")
                .isTrue();
    }

    /** The system's clock, or the instant a test sets. */
    static final class SettableClock extends SessionClock {

        private final AtomicReference<Instant> set = new AtomicReference<>();

        SettableClock() {
            super(Clock.systemUTC());
        }

        void set(Instant instant) {
            set.set(instant);
        }

        @Override
        public Instant now() {
            Instant instant = set.get();
            return instant == null ? super.now() : instant;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ClockBean {

        @Bean
        @Primary
        SettableClock settableSessionClock() {
            return new SettableClock();
        }
    }

    /** The query time-out reaches the statement: a check blocked by a table lock gives up within it. */
    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void theQueryTimeoutIsAppliedToTheStatement() throws Exception {
        Instant now = clock.now();
        StartedSession started = sessions.start(user("check.query-timeout"), SessionMethod.LOCAL, null, now);

        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (Statement lock = holder.createStatement()) {
                lock.execute("LOCK TABLE user_session IN ACCESS EXCLUSIVE MODE");
            }
            long begun = System.nanoTime();
            Validity validity = sessions.stillValid(started.sessionId(), started.binding(), now);
            Duration waited = Duration.ofNanos(System.nanoTime() - begun);
            holder.rollback();

            assertThat(validity).isEqualTo(Validity.UNAVAILABLE);
            assertThat(waited)
                    .isGreaterThanOrEqualTo(properties.queryTimeout().minusMillis(100))
                    .isLessThan(properties.queryTimeout().plusSeconds(3));
        }
        assertThat(sessions.stillValid(started.sessionId(), started.binding(), now))
                .as("positive control: the lock gone, the check answers")
                .isEqualTo(Validity.VALID);
    }

    /**
     * The private pool is not a bean: one {@code DataSource} bean, the one JPA and its transaction manager use; Flyway
     * migrates through Spring Boot's own choice, never through the check pool. Under this context's service connection
     * Boot also declares Flyway's own connection details and gives Flyway a {@link SimpleDriverDataSource} built from
     * them (Boot 4.1.4, {@code FlywayAutoConfiguration.getMigrationDataSource}), so the plan's "used by Flyway" holds in
     * this set-up as "Flyway's data source is the main one or Boot's driver data source for the same database" (found
     * at this step's first run; reported for the next erratum to section 5a).
     */
    @Test
    void theContextHasExactlyOneDataSourceUsedByJpaTheTransactionManagerAndFlywayNotTheCheckPool() throws Exception {
        assertThat(context.getBeansOfType(DataSource.class)).hasSize(1).containsValue(dataSource);
        EntityManagerFactory entityManagerFactory = context.getBean(EntityManagerFactory.class);
        assertThat(((EntityManagerFactoryInfo) entityManagerFactory).getDataSource())
                .isSameAs(dataSource);
        assertThat(context.getBean(JpaTransactionManager.class).getDataSource()).isSameAs(dataSource);

        DataSource flyway = context.getBean(Flyway.class).getConfiguration().getDataSource();
        if (flyway != dataSource) {
            assertThat(flyway)
                    .as("Flyway's own data source, from Boot's connection details")
                    .isInstanceOf(SimpleDriverDataSource.class);
            assertThat(((SimpleDriverDataSource) flyway).getUrl()).isEqualTo(connectionDetails.getJdbcUrl());
        }
        assertThat(flyway)
                .as("never a Hikari pool other than the main one")
                .satisfiesAnyOf(
                        same -> assertThat(same).isSameAs(dataSource),
                        other -> assertThat(other).isNotInstanceOf(HikariDataSource.class));
    }

    /** Amendment 23: the pool is closed when its context closes (it is a {@link DisposableBean}). */
    @Test
    void thePoolIsClosedAfterItsContextCloses() {
        AtomicReference<SessionCheckConnections> created = new AtomicReference<>();
        new ApplicationContextRunner()
                .withBean(JdbcConnectionDetails.class, () -> connectionDetails)
                .withBean(SessionCheckPoolProperties.class, () -> properties)
                .withBean(SessionCheckConnections.class)
                .run(started -> {
                    assertThat(started).hasNotFailed();
                    SessionCheckConnections pool = started.getBean(SessionCheckConnections.class);
                    created.set(pool);
                    assertThat(pool.isClosed())
                            .as("positive control: open while the context runs")
                            .isFalse();
                    try (Connection connection = pool.borrowForTest()) {
                        assertThat(connection.isValid(1)).isTrue();
                    }
                });

        assertThat(created.get()).isInstanceOf(DisposableBean.class);
        assertThat(created.get().isClosed()).isTrue();
    }

    /**
     * A context with no JDBC connection details (one that declares its own data source, so that Spring Boot declares
     * none) stops at the start with the pool's fixed message, not with a bare missing-bean error.
     */
    @Test
    void withoutConnectionDetailsTheStartStopsWithAMessageNamingTheSettings() {
        new ApplicationContextRunner()
                .withBean(SessionCheckPoolProperties.class, () -> properties)
                .withBean(SessionCheckConnections.class)
                .run(started -> assertThat(started)
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessage(SessionCheckConnections.NO_CONNECTION_DETAILS));
        assertThat(SessionCheckConnections.NO_CONNECTION_DETAILS)
                .contains("spring.datasource.url", "labplatform.session.check-pool", "JdbcConnectionDetails");
    }

    // ---- helpers ----

    /** A synthetic role-style login; dashes become dots, as V3's username CHECK requires (see {@code SessionServiceIT}). */
    private UUID user(String prefix) {
        UUID id = UUID.randomUUID();
        String login = prefix.replace('-', '.') + "."
                + Long.toString(System.nanoTime(), 36).toLowerCase(Locale.ROOT);
        jdbc.sql("""
                        INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                        VALUES (:id, :username, :hash, 'Synthetic session-check test login (test only)', true, now())
                        """)
                .param("id", id)
                .param("username", login)
                .param("hash", HASH)
                .update();
        return id;
    }

    /** Whether the session is live as the current transaction sees it (a boolean, so the read never returns null). */
    private boolean liveInThisSnapshot(UUID sessionId) {
        return Boolean.TRUE.equals(jdbc.sql("SELECT ended_at IS NULL FROM user_session WHERE id = :id")
                .param("id", sessionId)
                .query(Boolean.class)
                .single());
    }

    private Boolean userEnabled(UUID userId) {
        return jdbc.sql("SELECT enabled FROM app_user WHERE id = :id")
                .param("id", userId)
                .query(Boolean.class)
                .single();
    }

    /** The user disabled on a connection of the main pool taken directly (auto-commit), outside any Spring transaction. */
    private void disableOnAThirdConnection(UUID userId) {
        try (Connection third = dataSource.getConnection();
                PreparedStatement statement =
                        third.prepareStatement("UPDATE app_user SET enabled = false WHERE id = ?")) {
            third.setAutoCommit(true);
            statement.setObject(1, userId);
            assertThat(statement.executeUpdate()).isOne();
        } catch (SQLException failure) {
            throw new IllegalStateException("The third connection's statement failed.", failure);
        }
    }

    private static String show(Connection connection, String setting) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SHOW " + setting)) {
            rs.next();
            return rs.getString(1);
        }
    }

    /** The SQL state of the statement's failure, or null if it did not fail. */
    private static String catchSqlState(SqlAction action) {
        try {
            action.run();
            return null;
        } catch (SQLException failure) {
            return failure.getSQLState();
        }
    }

    @FunctionalInterface
    private interface SqlAction {
        void run() throws SQLException;
    }

    /** The database, server address and port a connection reached. */
    private static String whereConnected(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(
                        "SELECT current_database() || '|' || coalesce(inet_server_addr()::text, 'local') || '|'"
                                + " || coalesce(inet_server_port()::text, 'local')")) {
            rs.next();
            return rs.getString(1);
        }
    }
}
