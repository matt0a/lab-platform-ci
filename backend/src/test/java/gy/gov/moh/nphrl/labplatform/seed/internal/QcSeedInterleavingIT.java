package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparationState;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectRulesAdded;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcBackfillTestAccess;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * A QC evaluation overlapping the real seed transaction (Codex review of S2.3b, round 1), with the rollup and QC
 * bulk-load listeners both active. Latches hold each side at a known point inside its transaction, and the per-test
 * lock decides who goes first. Every test ends with a restart: the stored evaluations and checkpoints must then equal
 * the reviewed golden file, so a stale checkpoint (which would hide unevaluated readings) cannot go unnoticed.
 *
 * <p>Each test runs on a thread of its own under a hard limit: a deadlock must fail the test, not hang the build.
 */
@Testcontainers
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class QcSeedInterleavingIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private static final LocalDate ANCHOR = SeedEvaluationGolden.ANCHOR;

    private static final UUID HAEM_CHEM = SeededDepartments.HAEM_CHEM_ID;

    /**
     * S2.15 (D61): three control levels for haemoglobin and WBC, two for glucose and creatinine, two per kit; S3.13
     * U4a4b: four HIV ELISA limit controls on each of the golden window's 128 working days.
     */
    private static final long READINGS = (3 + 3 + 2 + 2 + 3 * 2) * 180L + 4 * 128L;

    /** Seven tests, and the HIV ELISA from S3.13 U4a4b. */
    private static final int QC_TESTS = 8;

    private static final SyntheticSeedIT.TestHook HOOK = new SyntheticSeedIT.TestHook();

    private static final EvaluationGate GATE = new EvaluationGate();

    private static JdbcClient outside;
    private static UUID creatinine;

    private final CountDownLatch reached = new CountDownLatch(1);
    private final CountDownLatch resume = new CountDownLatch(1);

    private ExecutorService threads;

    /** Runs an action once, inside the evaluation's transaction, at its first announced reject rule. */
    public static final class EvaluationGate {

        private final AtomicReference<Runnable> next = new AtomicReference<>();

        void armOnce(Runnable action) {
            next.set(action);
        }

        @EventListener
        public void on(QcRunRejectRulesAdded event) {
            Runnable action = next.getAndSet(null);
            if (action != null) {
                action.run();
            }
        }
    }

    @BeforeAll
    static void seedTheDatabase() {
        outside = JdbcClient.create(
                new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        try (ConfigurableApplicationContext seeded = start()) {
            awaitReady(seeded);
        }
        creatinine = outside.sql("SELECT id FROM test_definition WHERE code = 'creatinine'")
                .query(UUID.class)
                .single();
    }

    @BeforeEach
    void startThreads() {
        threads = Executors.newFixedThreadPool(2);
    }

    @AfterEach
    void releaseEverything() {
        resume.countDown();
        HOOK.onSeed = () -> {};
        GATE.armOnce(null);
        threads.shutdownNow();
    }

    // ---- both lock orders ----

    /** The evaluation holds the lock with old readings in memory; the seed waits, then replaces them. */
    @Test
    void anEvaluationHoldingTheLockFirstLeavesNoCheckpointForTheReadingsTheSeedReplaces() throws Exception {
        try (ConfigurableApplicationContext application = start()) {
            awaitReady(application);
            makeCreatinineRaw();
            GATE.armOnce(this::pause);

            Future<?> evaluation =
                    threads.submit(() -> QcBackfillTestAccess.backfillUnit(application, HAEM_CHEM, creatinine));
            assertThat(reached.await(60, TimeUnit.SECONDS)).isTrue();
            Future<?> seed = threads.submit(() -> seeder(application).run(ANCHOR, true));
            awaitCondition(() -> creatinineLockWaiters() == 1);

            assertThat(evaluation.isDone()).isFalse();
            assertThat(seed.isDone()).as("the seed waits for the evaluation").isFalse();
            resume.countDown();

            evaluation.get(120, TimeUnit.SECONDS);
            seed.get(120, TimeUnit.SECONDS);
            awaitReady(application);
        }

        assertCorrectAfterARestart();
    }

    /** The seed holds the lock with new readings uncommitted; the evaluation waits, then evaluates them. */
    @Test
    void anEvaluationWaitingBehindTheSeedEvaluatesTheCommittedReadings() throws Exception {
        try (ConfigurableApplicationContext application = start()) {
            awaitReady(application);
            HOOK.onSeed = this::pause;

            Future<?> seed = threads.submit(() -> seeder(application).run(ANCHOR, true));
            assertThat(reached.await(120, TimeUnit.SECONDS)).isTrue();
            Future<?> evaluation =
                    threads.submit(() -> QcBackfillTestAccess.backfillUnit(application, HAEM_CHEM, creatinine));
            awaitCondition(() -> creatinineLockWaiters() == 1);

            assertThat(evaluation.isDone())
                    .as("the evaluation waits for the seed")
                    .isFalse();
            resume.countDown();

            seed.get(120, TimeUnit.SECONDS);
            evaluation.get(120, TimeUnit.SECONDS);
            awaitReady(application);
        }

        assertCorrectAfterARestart();
    }

    // ---- rollback ----

    /** The seed fails after invalidating: its deletes and invalidation vanish, and the evaluation behind it is valid. */
    @Test
    void aSeedThatRollsBackAfterInvalidatingLeavesEverythingAsItWas() throws Exception {
        String before = QcSeedBackfillIT.storedRows(outside);
        try (ConfigurableApplicationContext application = start()) {
            awaitReady(application);
            HOOK.onSeed =
                    () -> TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override
                        public void beforeCommit(boolean readOnly) {
                            pause();
                            throw new IllegalStateException("injected seed failure");
                        }
                    });

            Future<?> seed = threads.submit(() -> seeder(application).run(ANCHOR, true));
            assertThat(reached.await(120, TimeUnit.SECONDS)).isTrue();
            assertThat(application.getBean(QcReadiness.class).state())
                    .as("not ready while the seed is replacing the readings")
                    .isEqualTo(QcPreparationState.PREPARING);
            Future<?> evaluation =
                    threads.submit(() -> QcBackfillTestAccess.backfillUnit(application, HAEM_CHEM, creatinine));
            awaitCondition(() -> creatinineLockWaiters() == 1);
            resume.countDown();

            assertThatThrownBy(() -> seed.get(120, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .hasRootCauseMessage("injected seed failure");
            evaluation.get(120, TimeUnit.SECONDS);
            awaitReady(application);

            assertThat(QcSeedBackfillIT.storedRows(outside)).isEqualTo(before);
        }

        assertCorrectAfterARestart();
    }

    // ---- interruption ----

    /** The seed commits and the application stops before the pass it requested can run: the next start finishes it. */
    @Test
    void anInterruptionBeforeTheRequestedPassRunsIsFinishedByTheNextStart() {
        try (ConfigurableApplicationContext application = start()) {
            awaitReady(application);
            HOOK.onSeed =
                    () -> TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            QcBackfillTestAccess.stopWorker(application);
                        }
                    });

            seeder(application).run(ANCHOR, true);

            assertThat(count("SELECT count(*) FROM qc_measurement WHERE evaluated_at IS NULL"))
                    .as("the requested pass never ran")
                    .isEqualTo(READINGS);
            assertThat(count("SELECT count(*) FROM qc_backfill_progress"))
                    .as("no checkpoint survives for the replaced readings")
                    .isZero();
            assertThat(application.getBean(QcReadiness.class).isReady()).isFalse();
        }

        assertCorrectAfterARestart();
    }

    // ---- helpers ----

    private void pause() {
        reached.countDown();
        try {
            if (!resume.await(120, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch not released in time");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while paused");
        }
    }

    /** Puts creatinine back to its unevaluated state, so an evaluation of it has work to do and announces a rule. */
    private static void makeCreatinineRaw() {
        outside.sql("""
                        UPDATE qc_measurement SET z_score = NULL, violations = '{}', evaluated_at = NULL
                         WHERE test_definition_id = :test
                        """).param("test", creatinine).update();
        outside.sql("""
                        UPDATE qc_run SET status = 'ACCEPTED', review_state = 'NONE', review_changed_at = NULL
                         WHERE test_definition_id = :test
                        """).param("test", creatinine).update();
        outside.sql("DELETE FROM qc_backfill_progress WHERE test_definition_id = :test")
                .param("test", creatinine)
                .update();
    }

    private static void assertCorrectAfterARestart() {
        HOOK.onSeed = () -> {};
        try (ConfigurableApplicationContext restarted = start()) {
            awaitReady(restarted);
        }
        assertThat(count("SELECT count(*) FROM qc_measurement")).isEqualTo(READINGS);
        assertThat(count("SELECT count(*) FROM qc_measurement WHERE evaluated_at IS NULL"))
                .isZero();
        assertThat(count("SELECT count(*) FROM qc_backfill_progress")).isEqualTo(QC_TESTS);
        assertThat(SeedEvaluationGolden.render(QcSeedBackfillIT.storedEvaluation(outside)))
                .isEqualTo(SeedEvaluationGolden.readFile());
    }

    private static long creatinineLockWaiters() {
        return outside.sql("""
                        SELECT count(*) FROM pg_locks
                         WHERE locktype = 'advisory' AND NOT granted AND objsubid = 1
                           AND ((classid::bigint << 32) | objid::bigint) = hashtextextended(
                               'qc:' || CAST(:department AS text) || ':' || CAST(:test AS text), 0)
                        """)
                .param("department", HAEM_CHEM)
                .param("test", creatinine)
                .query(Long.class)
                .single();
    }

    private static long count(String sql) {
        return outside.sql(sql).query(Long.class).single();
    }

    private static SyntheticSeeder seeder(ConfigurableApplicationContext application) {
        return application.getBean(SyntheticSeeder.class);
    }

    private static void awaitReady(ConfigurableApplicationContext application) {
        QcReadiness readiness = application.getBean(QcReadiness.class);
        awaitCondition(() -> readiness.state() == QcPreparationState.READY && QcBackfillTestAccess.isIdle(application));
    }

    private static void awaitCondition(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(180);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("condition not met in time");
            }
            try {
                TimeUnit.MILLISECONDS.sleep(20);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while waiting");
            }
        }
    }

    /** Starts the application with the seed on and both test hooks registered. */
    private static ConfigurableApplicationContext start() {
        SpringApplication application = new SpringApplication(LabPlatformApplication.class);
        application.setRegisterShutdownHook(false);
        application.addInitializers(context -> {
            GenericApplicationContext generic = (GenericApplicationContext) context;
            generic.registerBean("interleavingSeedHook", SeedComponent.class, () -> HOOK);
            generic.registerBean("interleavingEvaluationGate", EvaluationGate.class, () -> GATE);
        });
        return application.run(
                "--spring.profiles.active=ci",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.qc.lock-timeout=PT5M",
                // Main-application plan M3.11a, section 5a (c), "The budget": at least the longest lock wait plus 15 s.
                "--labplatform.session.request-budget=PT5M15S",
                "--labplatform.rollups.lock-timeout=PT5M",
                "--labplatform.security.jwt-secret=fake-test-only-qc-interleaving-jwt-secret-00000000000",
                "--labplatform.seed.user-password=fake-test-only-qc-interleaving-password",
                "--labplatform.seed.enabled=true",
                "--labplatform.seed.anchor=" + ANCHOR);
    }
}
