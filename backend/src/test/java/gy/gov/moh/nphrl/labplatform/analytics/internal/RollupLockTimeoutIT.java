package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.zaxxer.hikari.HikariDataSource;
import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
 * Waits on the rollup locks are bounded (Codex review of S2.4a, round 2). Each test holds a conflicting lock from a
 * connection of its own for longer than the configured limit, on a small connection pool and a fresh database: the
 * waiter must fail without identifiers and give its connection back, and once the blocker is gone the rollups must
 * recover by themselves.
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class RollupLockTimeoutIT {

    private static final String SHORT_LIMIT = "PT1S";

    private static final String LONG_LIMIT = "PT60S";

    private static final LocalDate DAY = LocalDate.parse("2026-03-10");

    private static final String BUILD_FAILED = "Daily rollup build incomplete (1 keys failed)";

    private static final String[] SEED = {"--labplatform.seed.enabled=true", "--labplatform.seed.anchor=2026-11-16"};

    @Container
    final PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private JdbcClient outside;

    @BeforeEach
    void connect() {
        outside = JdbcClient.create(
                new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
    }

    // ---- builds ----

    @Test
    void aBuildBlockedByAnInvalidationFailsTheKeyInTimeAndRecovers(CapturedOutput output) throws Exception {
        RollupKey key = oneUnbuiltKey();

        assertBoundedFailureAndRecovery(output, key, RollupJdbc.INVALIDATION_LOCK_NAME, false);
    }

    @Test
    void aBuildBlockedOnItsKeyFailsTheKeyInTimeAndRecovers(CapturedOutput output) throws Exception {
        RollupKey key = oneUnbuiltKey();

        assertBoundedFailureAndRecovery(output, key, key.lockName(), false);
    }

    @Test
    void aFullRebuildBlockedByARecomputeFailsInTimeAndRecovers(CapturedOutput output) throws Exception {
        RollupKey key = oneUnbuiltKey();

        assertBoundedFailureAndRecovery(
                output, key, RollupJdbc.INVALIDATION_LOCK_NAME, true, "--labplatform.rollups.rebuild=full");
    }

    // ---- the seed ----

    @Test
    void aSeedThatCannotInvalidateTheMarkersRollsBackAndReportsAClearError() throws Exception {
        ExecutorService thread = Executors.newSingleThreadExecutor();
        try (Blocker recompute = new Blocker(RollupJdbc.INVALIDATION_LOCK_NAME, true)) {
            Future<ConfigurableApplicationContext> started = thread.submit(() -> start(SHORT_LIMIT, SEED));

            Throwable failure = catchThrowable(() -> started.get(120, TimeUnit.SECONDS));

            List<String> causes = new ArrayList<>();
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                causes.add(cause.getClass().getSimpleName() + ": " + cause.getMessage());
            }
            assertThat(causes)
                    .anyMatch(cause -> cause.startsWith(
                            "RollupLockTimeoutException: Timed out waiting for a daily" + " rollup lock"));
        } finally {
            thread.shutdown();
        }

        for (String table : List.of("patient", "sample", "result", "qc_lot", "qc_run", "qc_measurement")) {
            assertThat(outside.sql("SELECT count(*) FROM " + table)
                            .query(Long.class)
                            .single())
                    .as("nothing of the seed is left in %s", table)
                    .isZero();
        }

        try (ConfigurableApplicationContext seeded = start(LONG_LIMIT, SEED)) {
            awaitCondition(seeded.getBean(RollupBuilds.class)::isReady, 180);
        }
        assertThat(RollupRawAggregate.stored(outside)).isNotEmpty().isEqualTo(RollupRawAggregate.raw(outside));
    }

    // ---- the setting stays inside the lock wait ----

    @Test
    void theLimitAppliesOnlyWhileWaitingForTheLocks() {
        try (ConfigurableApplicationContext application = start(LONG_LIMIT)) {
            JdbcClient jdbc = application.getBean(JdbcClient.class);
            UUID dengue = RollupSeedInterleavingIT.dengue(jdbc);
            RollupSeedInterleavingIT.result(jdbc, dengue, 1, "POS");
            RollupKey key = new RollupKey(SeededDepartments.SEROLOGY_ID, dengue, DAY);
            RollupService service = application.getBean(RollupService.class);

            AccessContextHolder.runInSystemScope(
                    "integration-test",
                    () -> transaction(application).executeWithoutResult(status -> {
                        jdbc.sql("SET LOCAL lock_timeout = '7s'").update();

                        service.recompute(key);
                        assertThat(lockTimeout(jdbc)).as("after a recompute").isEqualTo("7s");

                        service.invalidateInCurrentTransaction();
                        assertThat(lockTimeout(jdbc))
                                .as("after an invalidation")
                                .isEqualTo("7s");
                    }));

            assertThat(lockTimeout(jdbc))
                    .as("on the pooled connection afterwards")
                    .isEqualTo("0");
        }
    }

    // ---- a recompute that starts during an invalidation ----

    @Test
    void aRecomputeStartedDuringAnInvalidationWaitsAndReflectsTheCommittedData() throws Exception {
        CountDownLatch markersDeleted = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try (ConfigurableApplicationContext application = start(LONG_LIMIT)) {
            JdbcClient jdbc = application.getBean(JdbcClient.class);
            UUID dengue = RollupSeedInterleavingIT.dengue(jdbc);
            RollupSeedInterleavingIT.result(jdbc, dengue, 1, "POS");
            RollupKey key = new RollupKey(SeededDepartments.SEROLOGY_ID, dengue, DAY);
            RollupService service = application.getBean(RollupService.class);
            AccessContextHolder.runInSystemScope("integration-test", () -> service.recompute(key));
            assertThat(markerCount()).isOne();

            Future<?> invalidating = threads.submit(() -> AccessContextHolder.runInSystemScope(
                    "integration-test",
                    () -> transaction(application).executeWithoutResult(status -> {
                        RollupSeedInterleavingIT.result(jdbc, dengue, 2, "NEG");
                        service.invalidateInCurrentTransaction();
                        markersDeleted.countDown();
                        await(commit);
                    })));
            assertThat(markersDeleted.await(60, TimeUnit.SECONDS)).isTrue();

            Future<?> recompute = threads.submit(
                    () -> AccessContextHolder.runInSystemScope("integration-test", () -> service.recompute(key)));
            awaitCondition(() -> advisoryWaiters() > 0, 30);
            assertThat(recompute.isDone())
                    .as("the recompute waits for the invalidation")
                    .isFalse();

            commit.countDown();
            invalidating.get(60, TimeUnit.SECONDS);
            recompute.get(60, TimeUnit.SECONDS);

            List<String> raw = RollupRawAggregate.raw(outside);
            assertThat(raw).hasSize(1).allMatch(row -> row.endsWith("|4|2|2|1|0|0|0|0"));
            assertThat(RollupRawAggregate.stored(outside)).isEqualTo(raw);
            assertThat(markerCount()).isOne();
        } finally {
            commit.countDown();
            threads.shutdownNow();
        }
    }

    // ---- helpers ----

    /**
     * Starts the application with the blocker held: the build must fail in time, give its connection back and stay not
     * ready; after the blocker is released, the automatic retry must bring back correct rollups.
     */
    private void assertBoundedFailureAndRecovery(
            CapturedOutput output, RollupKey key, String lockName, boolean sharedBlocker, String... extra)
            throws Exception {
        ConfigurableApplicationContext application = null;
        try {
            try (Blocker blocker = new Blocker(lockName, sharedBlocker)) {
                application = start(SHORT_LIMIT, extra);
                RollupBuilds builds = application.getBean(RollupBuilds.class);
                HikariDataSource pool = application.getBean(DataSource.class).unwrap(HikariDataSource.class);

                awaitCondition(() -> output.getAll().contains(BUILD_FAILED), 30);

                assertThat(builds.isReady()).isFalse();
                awaitCondition(() -> pool.getHikariPoolMXBean().getActiveConnections() == 0, 10);
                assertThat(advisoryWaiters()).as("nobody is still waiting").isZero();
                assertThat(lockTimeout(application.getBean(JdbcClient.class)))
                        .as("no setting left on the pooled connection")
                        .isEqualTo("0");
                assertThat(output.getAll())
                        .contains("RollupLockTimeoutException")
                        .doesNotContain(key.lockName())
                        .doesNotContain(key.testDefinitionId().toString());
            }

            awaitCondition(application.getBean(RollupBuilds.class)::isReady, 90);

            List<String> raw = RollupRawAggregate.raw(outside);
            assertThat(raw).hasSize(1);
            assertThat(RollupRawAggregate.stored(outside)).isEqualTo(raw);
            assertThat(markerCount()).isOne();
        } finally {
            if (application != null) {
                application.close();
            }
        }
    }

    /** One raw result whose key has never been built; the application that created the schema is stopped again. */
    private RollupKey oneUnbuiltKey() {
        try (ConfigurableApplicationContext application = start(LONG_LIMIT)) {
            JdbcClient jdbc = application.getBean(JdbcClient.class);
            UUID dengue = RollupSeedInterleavingIT.dengue(jdbc);
            RollupSeedInterleavingIT.result(jdbc, dengue, 1, "POS");
            return new RollupKey(SeededDepartments.SEROLOGY_ID, dengue, DAY);
        }
    }

    private ConfigurableApplicationContext start(String lockTimeout, String... extra) {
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
                "--labplatform.rollups.lock-timeout=" + lockTimeout,
                "--labplatform.security.jwt-secret=fake-test-only-rollup-lock-timeout-jwt-secret-000000000",
                "--labplatform.seed.user-password=fake-test-only-rollup-lock-timeout-password"));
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

    private long advisoryWaiters() {
        return outside.sql("SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND NOT granted")
                .query(Long.class)
                .single();
    }

    private long markerCount() {
        return outside.sql("SELECT count(*) FROM rollup_build_progress")
                .query(Long.class)
                .single();
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(120, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch not released in time");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting");
        }
    }

    private static void awaitCondition(BooleanSupplier condition, int seconds) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("condition not met in time").isLessThan(deadline);
            TimeUnit.MILLISECONDS.sleep(20);
        }
    }

    /** Holds an advisory lock in an open transaction on a connection of its own until closed. */
    private final class Blocker implements AutoCloseable {

        private final Connection connection;

        Blocker(String lockName, boolean shared) throws SQLException {
            connection =
                    DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            connection.setAutoCommit(false);
            String function = shared ? "pg_advisory_xact_lock_shared" : "pg_advisory_xact_lock";
            try (PreparedStatement lock =
                    connection.prepareStatement("SELECT " + function + "(hashtextextended(?, 0))")) {
                lock.setString(1, lockName);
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
