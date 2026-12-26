package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.config.PositivityRules;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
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
 * A recompute that overlaps a seed's marker invalidation (Codex review of S2.4a, round 1). The recompute aggregates the
 * data from before the seed and is paused just before it writes its progress marker; the seed then writes new results
 * and invalidates the markers; the recompute continues. The application stops before any full rebuild was queued, so
 * the next start has only the markers to go on: a marker that survived would make it skip a stale key.
 */
@Testcontainers
class RollupSeedInterleavingIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private static final LocalDate DAY = LocalDate.parse("2026-03-10");

    private static final Instant RECEIVED_AT = Instant.parse("2026-03-10T16:00:00Z");

    @Test
    void aRecomputeOverlappingASeedInvalidationLeavesNoMarkerTheNextStartWouldTrust() throws Exception {
        JdbcClient outside = JdbcClient.create(
                new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        CountDownLatch aggregated = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(2);

        try (ConfigurableApplicationContext application = start()) {
            JdbcClient jdbc = application.getBean(JdbcClient.class);
            UUID dengue = dengue(jdbc);
            RollupKey key = new RollupKey(SeededDepartments.SEROLOGY_ID, dengue, DAY);
            result(jdbc, dengue, 1, "POS");

            RollupJdbc pausedBeforeTheMarker = new RollupJdbc(jdbc, application.getBean(RollupProperties.class)) {
                @Override
                void markBuilt(RollupKey built) {
                    aggregated.countDown();
                    await(resume);
                    super.markBuilt(built);
                }
            };
            RollupService overlapping =
                    new RollupService(pausedBeforeTheMarker, application.getBean(PositivityRules.class));
            RollupService service = application.getBean(RollupService.class);
            TransactionTemplate transaction =
                    new TransactionTemplate(application.getBean(PlatformTransactionManager.class));

            Future<?> recompute = threads.submit(() -> AccessContextHolder.runInSystemScope(
                    "integration-test", () -> transaction.executeWithoutResult(status -> overlapping.recompute(key))));
            assertThat(aggregated.await(60, TimeUnit.SECONDS)).isTrue();

            Future<?> seed = threads.submit(() -> AccessContextHolder.runInSystemScope(
                    "integration-test",
                    () -> transaction.executeWithoutResult(status -> {
                        result(jdbc, dengue, 2, "NEG");
                        service.invalidateInCurrentTransaction();
                    })));
            // Either the invalidation went straight through, or it is waiting for the recompute to finish.
            awaitCondition(() -> seed.isDone() || anAdvisoryLockIsAwaited(outside));

            resume.countDown();
            recompute.get(60, TimeUnit.SECONDS);
            seed.get(60, TimeUnit.SECONDS);
        } finally {
            resume.countDown();
            threads.shutdownNow();
        }

        try (ConfigurableApplicationContext restarted = start()) {
            awaitCondition(restarted.getBean(RollupBuilds.class)::isReady);
        }

        List<String> raw = RollupRawAggregate.raw(outside);
        assertThat(raw).hasSize(1);
        assertThat(RollupRawAggregate.stored(outside)).isEqualTo(raw);
    }

    private static boolean anAdvisoryLockIsAwaited(JdbcClient outside) {
        return outside.sql("SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND NOT granted")
                        .query(Long.class)
                        .single()
                > 0;
    }

    static UUID dengue(JdbcClient jdbc) {
        return jdbc.sql("SELECT id FROM test_definition WHERE department_id = :department AND code = 'dengue_ns1'")
                .param("department", SeededDepartments.SEROLOGY_ID)
                .query(UUID.class)
                .single();
    }

    /** One Dengue NS1 result of a new coded patient, received on {@link #DAY}. */
    static void result(JdbcClient jdbc, UUID dengue, int number, String interpretation) {
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        // The patient code alphabet has no 0 or 1.
        UUID patient = fixtures.patient("P-22222" + (number + 1));
        UUID sample = fixtures.sample(SeededDepartments.SEROLOGY_ID, patient, "NPHRL-260310-900" + number, RECEIVED_AT);
        jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, interpretation, status, entered_by, entered_at, released_at)
                        SELECT :id, :sample, :department, t.id, t.current_form_schema_id, :receivedAt, :interpretation,
                               'ENTERED', u.id, :receivedAt, :receivedAt
                          FROM test_definition t, app_user u
                         WHERE t.id = :test AND u.username = 'admin'
                        """)
                .param("id", UUID.randomUUID())
                .param("sample", sample)
                .param("department", SeededDepartments.SEROLOGY_ID)
                .param("receivedAt", SqlFixtures.utc(RECEIVED_AT))
                .param("interpretation", interpretation)
                .param("test", dengue)
                .update();
    }

    private static ConfigurableApplicationContext start() {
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
                "--labplatform.security.jwt-secret=fake-test-only-rollup-interleaving-jwt-secret-00000000",
                "--labplatform.seed.user-password=fake-test-only-rollup-interleaving-password");
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(60, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch not released in time");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting");
        }
    }

    private static void awaitCondition(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("condition not met in time").isLessThan(deadline);
            TimeUnit.MILLISECONDS.sleep(10);
        }
    }
}
