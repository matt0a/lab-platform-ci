package gy.gov.moh.nphrl.labplatform.qc.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import gy.gov.moh.nphrl.labplatform.ProfileFilesWithoutDotEnv;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalog;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparationState;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcHistoryFixture.History;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcHistoryFixture.LotPlan;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcHistoryFixture.Plan;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The QC backfill across real application starts on one PostgreSQL 17 database (plan S2.3b): raw readings written with
 * plain SQL are evaluated at startup, a pass stopped by a shutdown resumes at the next start without redoing finished
 * tests, and the staggered lot changes equal a full chronological entry.
 *
 * <p>A pass is held at a known test by taking that test's QC lock from the test, the lock every unit takes. The pass
 * walks tests in id order, so the fixed ids below decide where it stops. Each test runs on a thread of its own under a
 * hard limit, because a wait on a database lock does not react to an interrupt.
 */
@Testcontainers
@Timeout(value = 240, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class QcBackfillStartupIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private static final UUID HAEM_CHEM = SeededDepartments.HAEM_CHEM_ID;

    private static final UUID FIRST = UUID.fromString("00000000-0000-7000-8000-000000000001");
    private static final UUID HELD = UUID.fromString("00000000-0000-7000-8000-000000000002");
    private static final UUID LAST = UUID.fromString("00000000-0000-7000-8000-000000000003");
    private static final UUID REFERENCE = UUID.fromString("00000000-0000-7000-8000-000000000004");

    private static JdbcClient jdbc;
    private static UUID enteredBy;

    private QcHistoryFixture fixture;

    @BeforeAll
    static void createTheSchemaAndLogins() {
        jdbc = JdbcClient.create(
                new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        try (ConfigurableApplicationContext first = start()) {
            enteredBy = jdbc.sql("SELECT id FROM app_user WHERE username = 'haemchem.entry'")
                    .query(UUID.class)
                    .single();
        }
    }

    @BeforeEach
    void emptyTheQcTables() {
        fixture = new QcHistoryFixture(jdbc, HAEM_CHEM, enteredBy);
        jdbc.sql("DELETE FROM qc_backfill_progress").update();
        jdbc.sql("DELETE FROM qc_measurement").update();
        // Since S3.3 an entered rejection raises alerts, which reference their run: they go first.
        jdbc.sql("DELETE FROM notification").update();
        jdbc.sql("DELETE FROM alert_event").update();
        jdbc.sql("DELETE FROM qc_run").update();
        jdbc.sql("DELETE FROM qc_lot").update();
        jdbc.sql("DELETE FROM test_definition WHERE code LIKE 'hist%'").update();
    }

    // ---- interruption and the staggered lot changes ----

    /**
     * Level 1 changes lot on day 90 and level 2 on day 100. Level 2's 10x (days 84-93) spans level 1's change, 4-1s
     * restarts after each level's own change (a sequence that ignored the change would fire on the change day instead),
     * within-run rules sit on both change days, and level 1 of day 95, inside the gap between the changes, arrives only
     * after the restart. The pass is stopped by a shutdown while it waits for this test.
     */
    @Test
    void aPassStoppedByAShutdownResumesAndTheStaggeredLotChangesEqualChronologicalEntry() throws Exception {
        Plan complete = staggered();
        History first = reinstall(FIRST);
        fixture.insertRaw(first, simple());
        History held = fixture.install(HELD, staggeredLots());
        fixture.insertRaw(held, complete.without(95, 1));
        History last = reinstall(LAST);
        fixture.insertRaw(last, simple());
        String lastRaw = fixture.storedRows(last.testId());

        ConfigurableApplicationContext interrupted;
        CompletableFuture<Void> closing;
        try (HeldLock lock = new HeldLock(HELD)) {
            interrupted = start();
            await(() -> checkpoint(FIRST) != null);
            QcBackfill backfill = interrupted.getBean(QcBackfill.class);

            closing = CompletableFuture.runAsync(interrupted::close);
            await(backfill::isStopping);
        }
        closing.get(120, TimeUnit.SECONDS);

        String firstFinishedAt = checkpoint(FIRST);
        assertThat(checkpoint(HELD)).as("the test in progress finished").isNotNull();
        assertThat(checkpoint(LAST)).as("no further test was started").isNull();
        assertThat(fixture.storedRows(last.testId())).isEqualTo(lastRaw);

        try (ConfigurableApplicationContext resumed = start()) {
            awaitIdle(resumed);

            assertThat(checkpoint(LAST)).isNotNull();
            assertThat(checkpoint(FIRST)).as("a finished test is not redone").isEqualTo(firstFinishedAt);
            assertThat(fixture.rejectRulesByDay(held.testId()))
                    .isEqualTo(Map.of(
                            90, Set.of("2-2s"),
                            93, Set.of("4-1s", "10x"),
                            100, Set.of("R-4s"),
                            103, Set.of("4-1s")));

            QcEvaluationService service = resumed.getBean(QcEvaluationService.class);
            History reference = fixture.install(REFERENCE, staggeredLots());
            AccessContext entry = AccessContext.forUser(
                    enteredBy,
                    List.of(AccessContext.Grant.inDepartment(HAEM_CHEM, Set.of(Permission.QC_ENTER))),
                    DepartmentCatalog.EMPTY);
            try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(entry)) {
                UUID runOfDay95 = fixture.runDays(held.testId()).entrySet().stream()
                        .filter(run -> run.getValue() == 95)
                        .map(Map.Entry::getKey)
                        .findFirst()
                        .orElseThrow();
                service.addReading(runOfDay95, QcHistoryFixture.newReading(held, complete.reading(95, 1)));
                fixture.enterChronologically(service, reference, complete);
            }

            assertThat(fixture.rejectRulesByDay(held.testId()))
                    .isEqualTo(Map.of(
                            90, Set.of("2-2s"),
                            93, Set.of("4-1s", "10x"),
                            95, Set.of("2-2s"),
                            100, Set.of("R-4s"),
                            103, Set.of("4-1s")));
            assertThat(fixture.evaluation(held.testId())).isEqualTo(fixture.evaluation(reference.testId()));
        }
    }

    // ---- what a start does ----

    @Test
    void aStartEvaluatesRawReadingsAndASecondStartChangesNothing() {
        History history = reinstall(FIRST);
        fixture.insertRaw(history, simple());

        try (ConfigurableApplicationContext application = start()) {
            awaitIdle(application);
        }
        String rows = fixture.storedRows(history.testId());
        String finishedAt = checkpoint(FIRST);
        assertThat(fixture.rejectRulesByDay(history.testId())).isEqualTo(Map.of(5, Set.of("1-3s")));

        try (ConfigurableApplicationContext application = start()) {
            awaitIdle(application);
        }

        assertThat(fixture.storedRows(history.testId())).isEqualTo(rows);
        assertThat(checkpoint(FIRST)).isEqualTo(finishedAt);
    }

    @Test
    void aDeletedCheckpointMakesTheNextStartWalkThatTestAgainWithoutChangingIt() {
        History history = reinstall(FIRST);
        fixture.insertRaw(history, simple());
        try (ConfigurableApplicationContext application = start()) {
            awaitIdle(application);
        }
        String rows = fixture.storedRows(history.testId());
        String finishedAt = checkpoint(FIRST);

        jdbc.sql("DELETE FROM qc_backfill_progress WHERE test_definition_id = :test")
                .param("test", FIRST)
                .update();
        try (ConfigurableApplicationContext application = start()) {
            awaitIdle(application);
        }

        assertThat(checkpoint(FIRST)).isNotNull().isNotEqualTo(finishedAt);
        assertThat(fixture.storedRows(history.testId())).isEqualTo(rows);
    }

    @Test
    void aTestWithoutReadingsGetsNoCheckpoint() {
        reinstall(FIRST);

        try (ConfigurableApplicationContext application = start()) {
            awaitIdle(application);
        }

        assertThat(checkpoint(FIRST)).isNull();
    }

    @Test
    void theSwitchTurnsThePassesOff() {
        History history = reinstall(FIRST);
        fixture.insertRaw(history, simple());
        String raw = fixture.storedRows(history.testId());

        try (ConfigurableApplicationContext application = start("--labplatform.qc.backfill.enabled=false")) {
            QcBackfill backfill = application.getBean(QcBackfill.class);

            assertThat(backfill.isIdle()).isTrue();
            assertThat(backfill.state()).isEqualTo(QcPreparationState.DISABLED);
            assertThat(backfill.isReady())
                    .as("unevaluated runs must not look ready")
                    .isFalse();
        }

        assertThat(checkpoint(FIRST)).isNull();
        assertThat(fixture.storedRows(history.testId())).isEqualTo(raw);
    }

    /**
     * Only the throwaway ci database may run without the backfill: dev and demo refuse to start. The profile's own
     * configuration files are used without their {@code .env} import ({@link ProfileFilesWithoutDotEnv}), so no
     * developer secret is ever read here (plan §2.1).
     */
    @ParameterizedTest
    @ValueSource(strings = {"dev", "demo"})
    void theSwitchRefusesToStartOutsideTheCiProfile(String profile) {
        SpringApplication application = new SpringApplication(LabPlatformApplication.class);
        application.setRegisterShutdownHook(false);
        ProfileFilesWithoutDotEnv.apply(application, profile);
        // This start fails on purpose, so its environment is kept for the run-time check below.
        AtomicReference<ConfigurableEnvironment> environment = new AtomicReference<>();
        application.addInitializers(context -> environment.set(context.getEnvironment()));

        Throwable failure = catchThrowable(() -> application.run(
                "--spring.profiles.active=" + profile,
                "--labplatform.identity.mode=local",
                "--spring.config.name=" + ProfileFilesWithoutDotEnv.NO_CONFIG_FILES,
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.security.jwt-secret=fake-test-only-qc-backfill-startup-jwt-secret-0000000",
                "--labplatform.seed.user-password=fake-test-only-qc-backfill-password",
                "--labplatform.qc.backfill.enabled=false"));

        List<String> messages = new ArrayList<>();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            messages.add(String.valueOf(cause.getMessage()));
        }
        assertThat(messages).contains(QcBackfill.SWITCH_REFUSED);
        // The run-time check beside DotEnvStandInScanTest: nothing in this start's environment came from .env.
        assertThat(environment.get()).as("the environment of the refused start").isNotNull();
        ProfileFilesWithoutDotEnv.assertNothingFromDotEnv(environment.get());
    }

    /** One test failing does not stop the others, and it is completed once the cause is gone. */
    @Test
    void aFailingTestIsLeftUnmarkedWhileTheOthersFinishAndALaterPassCompletesIt() throws Exception {
        History first = reinstall(FIRST);
        fixture.insertRaw(first, simple());
        History failing = reinstall(HELD);
        fixture.insertRaw(failing, simple());
        History last = reinstall(LAST);
        fixture.insertRaw(last, simple());
        String failingRaw = fixture.storedRows(failing.testId());
        try {
            execute("""
                    CREATE FUNCTION qc_startup_test_fail() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN RAISE EXCEPTION 'injected checkpoint failure'; END $$
                    """);
            execute("""
                    CREATE TRIGGER qc_startup_test_fail BEFORE INSERT ON qc_backfill_progress FOR EACH ROW
                    WHEN (NEW.test_definition_id = '%s') EXECUTE FUNCTION qc_startup_test_fail()
                    """.formatted(HELD));

            try (ConfigurableApplicationContext application = start()) {
                await(() -> checkpoint(FIRST) != null && checkpoint(LAST) != null);

                assertThat(checkpoint(HELD)).isNull();
                assertThat(fixture.storedRows(failing.testId())).isEqualTo(failingRaw);

                execute("DROP TRIGGER qc_startup_test_fail ON qc_backfill_progress");
                application.getBean(QcBackfill.class).requestPass();
                await(() -> checkpoint(HELD) != null);
                awaitIdle(application);
            }

            assertThat(fixture.rejectRulesByDay(failing.testId())).isEqualTo(Map.of(5, Set.of("1-3s")));
        } finally {
            execute("DROP TRIGGER IF EXISTS qc_startup_test_fail ON qc_backfill_progress");
            execute("DROP FUNCTION IF EXISTS qc_startup_test_fail()");
        }
    }

    // ---- fixtures and helpers ----

    private History reinstall(UUID testId) {
        return fixture.install(testId, new LotPlan(1, 0, 100), new LotPlan(2, 0, 200));
    }

    private static LotPlan[] staggeredLots() {
        return new LotPlan[] {
            new LotPlan(1, 0, 100), new LotPlan(1, 90, 110), new LotPlan(2, 0, 200), new LotPlan(2, 100, 210)
        };
    }

    private static Plan simple() {
        return Plan.alternating(10).set(5, 1, "3.5");
    }

    private static Plan staggered() {
        return Plan.alternating(130)
                // Level 2: 10x on days 84-93, across level 1's lot change on day 90.
                .set(83, 2, "-0.5")
                .range(84, 93, 2, "0.6")
                // Level 1: three days before its change and four after: 4-1s only on the fourth day of the new lot.
                .range(87, 89, 1, "1.5")
                .range(90, 93, 1, "1.5")
                // Within-run 2-2s on level 1's change day, across two different lots.
                .set(90, 1, "2.5")
                .set(90, 2, "2.5")
                // Inside the gap: level 1 of this run is entered late and completes a within-run 2-2s.
                .set(95, 1, "2.2")
                .set(95, 2, "2.2")
                // Level 2: three days before its change and four after.
                .range(97, 99, 2, "1.5")
                .range(100, 103, 2, "1.5")
                // R-4s on level 2's change day.
                .set(100, 1, "-2.5")
                .set(100, 2, "2.5");
    }

    /** The checkpoint's completion time as text; null without a checkpoint. */
    private static String checkpoint(UUID testId) {
        return jdbc.sql("SELECT CAST(completed_at AS text) FROM qc_backfill_progress WHERE test_definition_id = :test")
                .param("test", testId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    /** Holds a test's QC lock on a connection of its own until closed, so a pass waits on that test. */
    private static final class HeldLock implements AutoCloseable {

        private final Connection connection;

        HeldLock(UUID testId) throws SQLException {
            connection =
                    DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
            connection.setAutoCommit(false);
            try (PreparedStatement lock =
                    connection.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
                lock.setString(1, "qc:" + HAEM_CHEM + ":" + testId);
                lock.execute();
            }
        }

        @Override
        public void close() throws SQLException {
            connection.rollback();
            connection.close();
        }
    }

    /** Starts the application on the shared database; the {@code ci} profile creates the logins. */
    private static ConfigurableApplicationContext start(String... extra) {
        SpringApplication application = new SpringApplication(LabPlatformApplication.class);
        application.setRegisterShutdownHook(false);
        List<String> args = new ArrayList<>(List.of(
                "--spring.profiles.active=ci",
                "--labplatform.identity.mode=local",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.jobs.worker.enabled=false",
                "--labplatform.security.jwt-secret=fake-test-only-qc-backfill-startup-jwt-secret-0000000",
                "--labplatform.seed.user-password=fake-test-only-qc-backfill-password",
                // These tests hold a test's lock on purpose; the limit itself is covered by QcLockTimeoutIT.
                "--labplatform.qc.lock-timeout=PT5M",
                // Main-application plan M3.11a, section 5a (c), "The budget": the start refuses a request budget below
                // the longest lock wait plus 15 seconds. No request here is a session request, so the commit guard,
                // the budget's only reader, checks nothing; the value only meets the start rule.
                "--labplatform.session.request-budget=PT5M15S"));
        args.addAll(List.of(extra));
        return application.run(args.toArray(String[]::new));
    }

    private static void awaitIdle(ConfigurableApplicationContext application) {
        await(application.getBean(QcBackfill.class)::isIdle);
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("condition not met in time");
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while waiting");
            }
        }
    }

    /** Runs test-only DDL on a connection of its own (plain JDBC: the text holds dollar quoting). */
    private static void execute(String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(
                        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
