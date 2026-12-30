package gy.gov.moh.nphrl.labplatform.qc.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.zaxxer.hikari.HikariDataSource;
import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparationState;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcHistoryFixture.History;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcHistoryFixture.LotPlan;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcHistoryFixture.Plan;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Waits on the per-test QC lock are bounded (Codex review of S2.3b, round 1). Each test holds a conflicting lock from
 * a connection of its own for longer than the configured limit, on a small connection pool and a fresh database: the
 * waiter must fail without identifiers and give its connection back, other tests must keep being processed, and once
 * the blocker is gone the backfill must recover by itself. Readiness stays down meanwhile, liveness stays up.
 *
 * <p>Each test runs on a thread of its own under a hard limit: a wait on a database lock does not react to an
 * interrupt, so an unbounded wait must fail the test from outside instead of hanging the build.
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
@Timeout(value = 240, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class QcLockTimeoutIT {

    private static final UUID HAEM_CHEM = SeededDepartments.HAEM_CHEM_ID;

    private static final UUID FIRST = UUID.fromString("00000000-0000-7000-8000-000000000011");
    private static final UUID HELD = UUID.fromString("00000000-0000-7000-8000-000000000012");
    private static final UUID LAST = UUID.fromString("00000000-0000-7000-8000-000000000013");

    private static final String SHORT_LIMIT = "--labplatform.qc.lock-timeout=PT1S";
    private static final String LONG_LIMIT = "--labplatform.qc.lock-timeout=PT60S";

    private static final String[] SEED = {"--labplatform.seed.enabled=true", "--labplatform.seed.anchor=2026-11-16"};

    @Container
    final PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private JdbcClient outside;
    private QcHistoryFixture fixture;

    @BeforeEach
    void createTheSchemaAndLogins() {
        outside = JdbcClient.create(
                new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        try (ConfigurableApplicationContext first = start(LONG_LIMIT)) {
            UUID enteredBy = outside.sql("SELECT id FROM app_user WHERE username = 'haemchem.entry'")
                    .query(UUID.class)
                    .single();
            fixture = new QcHistoryFixture(outside, HAEM_CHEM, enteredBy);
        }
    }

    // ---- the backfill ----

    @Test
    void aTestHeldBeyondTheLimitFailsInTimeWhileTheOthersFinishAndRecoversByItself(CapturedOutput output)
            throws Exception {
        rawHistory(FIRST);
        History held = rawHistory(HELD);
        rawHistory(LAST);
        String raw = fixture.storedRows(held.testId());
        ConfigurableApplicationContext application = null;
        try {
            try (Blocker blocker = new Blocker(HELD)) {
                application = start(
                        SHORT_LIMIT,
                        "--labplatform.qc.backfill.retry-delay=PT0.2S",
                        "--labplatform.qc.backfill.max-attempts=1000");
                QcBackfill backfill = application.getBean(QcBackfill.class);
                HikariDataSource pool = application.getBean(DataSource.class).unwrap(HikariDataSource.class);

                awaitCondition(() -> checkpointed(FIRST) && checkpointed(LAST), 60);
                awaitCondition(() -> output.getAll().contains("QcLockTimeoutException"), 30);

                assertThat(checkpointed(HELD)).isFalse();
                assertThat(fixture.storedRows(held.testId())).isEqualTo(raw);
                assertThat(backfill.state()).isEqualTo(QcPreparationState.PREPARING);
                awaitCondition(() -> pool.getHikariPoolMXBean().getActiveConnections() == 0, 10);
                assertThat(lockTimeout(application.getBean(JdbcClient.class)))
                        .as("no setting left on the pooled connection")
                        .isEqualTo("0");
                assertThat(healthStatus(application, "readiness")).isEqualTo(503);
                assertThat(healthStatus(application, "liveness")).isEqualTo(200);
                assertThat(output.getAll()).doesNotContain(HELD.toString());
            }

            QcBackfill backfill = application.getBean(QcBackfill.class);
            awaitCondition(() -> backfill.state() == QcPreparationState.READY, 60);

            assertThat(checkpointed(HELD)).isTrue();
            assertThat(fixture.rejectRulesByDay(held.testId())).isEqualTo(Map.of(5, Set.of("1-3s")));
            assertThat(healthStatus(application, "readiness")).isEqualTo(200);
        } finally {
            if (application != null) {
                application.close();
            }
        }
    }

    @Test
    void exhaustedRetriesStayUnavailableUntilALaterPassSucceeds() throws Exception {
        rawHistory(HELD);
        ConfigurableApplicationContext application = null;
        try {
            try (Blocker blocker = new Blocker(HELD)) {
                application = start(
                        SHORT_LIMIT,
                        "--labplatform.qc.backfill.retry-delay=PT0.1S",
                        "--labplatform.qc.backfill.max-attempts=2",
                        "--labplatform.qc.backfill.exhausted-retry-delay=PT0.5S");
                QcBackfill backfill = application.getBean(QcBackfill.class);

                awaitCondition(() -> backfill.state() == QcPreparationState.FAILED, 60);

                assertThat(backfill.isReady()).isFalse();
                assertThat(checkpointed(HELD)).isFalse();
                assertThat(healthStatus(application, "readiness")).isEqualTo(503);
                assertThat(healthStatus(application, "liveness")).isEqualTo(200);
            }

            QcBackfill backfill = application.getBean(QcBackfill.class);
            awaitCondition(() -> backfill.state() == QcPreparationState.READY, 60);

            assertThat(checkpointed(HELD)).isTrue();
            assertThat(healthStatus(application, "readiness")).isEqualTo(200);
        } finally {
            if (application != null) {
                application.close();
            }
        }
    }

    // ---- the seed ----

    @Test
    void aSeedBlockedOnAQcLockRollsBackWithAClearErrorAndARestartSucceeds() throws Exception {
        UUID glucose = outside.sql("SELECT id FROM test_definition WHERE code = 'glucose'")
                .query(UUID.class)
                .single();
        // Autovacuum is kept off the two tables this test puts into a known state below: a vacuum between the
        // rollback and the restart would empty them and take that state away (the container is this test's own).
        for (String table : List.of("patient", "sample")) {
            outside.sql("ALTER TABLE " + table + " SET (autovacuum_enabled = false)")
                    .update();
        }
        ExecutorService thread = Executors.newSingleThreadExecutor();
        try (Blocker blocker = new Blocker(glucose)) {
            Future<ConfigurableApplicationContext> started = thread.submit(() -> start(SHORT_LIMIT, SEED));

            Throwable failure = catchThrowable(() -> started.get(90, TimeUnit.SECONDS));

            List<String> causes = new ArrayList<>();
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                causes.add(cause.getClass().getSimpleName());
            }
            assertThat(causes).contains("SeedLockTimeoutException");
        } finally {
            thread.shutdownNow();
        }
        for (String table : List.of("patient", "sample", "result", "qc_lot", "qc_run", "qc_measurement")) {
            assertThat(outside.sql("SELECT count(*) FROM " + table)
                            .query(Long.class)
                            .single())
                    .as("nothing of the seed is left in %s", table)
                    .isZero();
        }
        // What autovacuum's analyze does when it wakes between the rollback and the restart: it records every
        // demo-data table as holding no rows in many pages. A seed that then queries the rows it has just loaded
        // without refreshing the statistics gets a plan that takes minutes (this test timed out on CI twice, 22 Nov
        // 2026). Done here on purpose every time, with autovacuum off for these tables, so the restart is always
        // tested against exactly those statistics instead of waiting for autovacuum to produce them.
        outside.sql("ANALYZE").update();
        for (String table : List.of("patient", "sample")) {
            assertThat(outside.sql("SELECT reltuples = 0 AND relpages > 0 FROM pg_class WHERE relname = :table")
                            .param("table", table)
                            .query(Boolean.class)
                            .single())
                    .as("%s is recorded as no rows in many pages, the state the restart must cope with", table)
                    .isTrue();
        }

        long restarted = System.nanoTime();
        try (ConfigurableApplicationContext seeded = start(LONG_LIMIT, SEED)) {
            // The seed runs inside start(): about 10 to 30 seconds with fresh statistics, over 200 without.
            assertThat(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - restarted))
                    .as("seconds the restart took to start and load the seed")
                    .isLessThan(120);
            QcBackfill backfill = seeded.getBean(QcBackfill.class);
            awaitCondition(() -> backfill.state() == QcPreparationState.READY, 180);
        }
        assertThat(outside.sql("SELECT count(*) FROM qc_measurement WHERE evaluated_at IS NULL")
                        .query(Long.class)
                        .single())
                .isZero();
    }

    @Test
    void anInvalidationBlockedOnACheckpointedTestRollsBackAndKeepsTheCheckpoint() throws Exception {
        rawHistory(HELD);
        try (ConfigurableApplicationContext application = start(SHORT_LIMIT)) {
            QcBackfill backfill = application.getBean(QcBackfill.class);
            awaitCondition(() -> checkpointed(HELD) && backfill.isIdle(), 60);
            QcEvaluationService service = application.getBean(QcEvaluationService.class);
            TransactionTemplate transaction = transaction(application);

            try (Blocker blocker = new Blocker(HELD)) {
                Throwable failure = catchThrowable(() -> AccessContextHolder.runInSystemScope(
                        "qc-lock-test",
                        () -> transaction.executeWithoutResult(
                                status -> service.invalidateBackfillInCurrentTransaction())));

                assertThat(failure).isInstanceOf(QcLockTimeoutException.class);
            }

            assertThat(checkpointed(HELD)).as("the invalidation rolled back").isTrue();
            HikariDataSource pool = application.getBean(DataSource.class).unwrap(HikariDataSource.class);
            awaitCondition(() -> pool.getHikariPoolMXBean().getActiveConnections() == 0, 10);
        }
    }

    // ---- the setting stays inside the lock wait ----

    @Test
    void theLimitAppliesOnlyWhileWaitingForTheLock() throws Exception {
        History history = rawHistory(HELD);
        try (ConfigurableApplicationContext application = start(LONG_LIMIT)) {
            QcBackfill backfill = application.getBean(QcBackfill.class);
            awaitCondition(backfill::isIdle, 60);
            JdbcClient jdbc = application.getBean(JdbcClient.class);
            QcEvaluationService service = application.getBean(QcEvaluationService.class);

            AccessContextHolder.runInSystemScope(
                    "qc-lock-test",
                    () -> transaction(application).executeWithoutResult(status -> {
                        jdbc.sql("SET LOCAL lock_timeout = '7s'").update();

                        service.reevaluate(HAEM_CHEM, history.testId());
                        assertThat(lockTimeout(jdbc)).as("after an evaluation").isEqualTo("7s");

                        service.invalidateBackfillInCurrentTransaction();
                        assertThat(lockTimeout(jdbc))
                                .as("after an invalidation")
                                .isEqualTo("7s");
                    }));

            assertThat(lockTimeout(jdbc))
                    .as("on the pooled connection afterwards")
                    .isEqualTo("0");
        }
    }

    // ---- helpers ----

    private History rawHistory(UUID testId) {
        History history = fixture.install(testId, new LotPlan(1, 0, 100), new LotPlan(2, 0, 200));
        fixture.insertRaw(history, Plan.alternating(10).set(5, 1, "3.5"));
        return history;
    }

    private boolean checkpointed(UUID testId) {
        return outside.sql("SELECT count(*) FROM qc_backfill_progress WHERE test_definition_id = :test")
                        .param("test", testId)
                        .query(Long.class)
                        .single()
                == 1;
    }

    private ConfigurableApplicationContext start(String limit, String... extra) {
        SpringApplication application = new SpringApplication(LabPlatformApplication.class);
        application.setRegisterShutdownHook(false);
        List<String> args = new ArrayList<>(List.of(
                "--spring.profiles.active=ci",
                "--labplatform.identity.mode=local",
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--spring.datasource.hikari.maximum-pool-size=3",
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                limit,
                // Main-application plan M3.11a, section 5a (c), "The budget": the start refuses a request budget below
                // the longest lock wait plus 15 seconds, so the longer limit here (60 s) needs 75 s. No request here is
                // a session request, so the commit guard, the budget's only reader, checks nothing.
                "--labplatform.session.request-budget=PT75S",
                "--labplatform.security.jwt-secret=fake-test-only-qc-lock-timeout-jwt-secret-0000000000",
                "--labplatform.seed.user-password=fake-test-only-qc-lock-timeout-password"));
        args.addAll(List.of(extra));
        return application.run(args.toArray(String[]::new));
    }

    private static TransactionTemplate transaction(ConfigurableApplicationContext application) {
        return new TransactionTemplate(application.getBean(PlatformTransactionManager.class));
    }

    private static String lockTimeout(JdbcClient jdbc) {
        return jdbc.sql("SELECT current_setting('lock_timeout')")
                .query(String.class)
                .single();
    }

    private static int healthStatus(ConfigurableApplicationContext application, String group) throws Exception {
        String port = application.getEnvironment().getProperty("local.server.port");
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(
                            HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health/" + group))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.discarding())
                    .statusCode();
        }
    }

    private static void awaitCondition(BooleanSupplier condition, int seconds) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("condition not met in time").isLessThan(deadline);
            TimeUnit.MILLISECONDS.sleep(20);
        }
    }

    /** Holds a test's QC lock (the seed's and the service's key) in an open transaction until closed. */
    private final class Blocker implements AutoCloseable {

        private final Connection connection;

        Blocker(UUID testId) throws SQLException {
            connection =
                    DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            connection.setAutoCommit(false);
            UUID department = outside.sql("SELECT department_id FROM test_definition WHERE id = :test")
                    .param("test", testId)
                    .query(UUID.class)
                    .single();
            try (PreparedStatement lock =
                    connection.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
                lock.setString(1, "qc:" + department + ":" + testId);
                lock.execute();
            }
        }

        @Override
        public void close() throws SQLException {
            connection.rollback();
            connection.close();
        }
    }
}
