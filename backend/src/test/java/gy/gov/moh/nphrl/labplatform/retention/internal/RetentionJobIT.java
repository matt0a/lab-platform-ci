package gy.gov.moh.nphrl.labplatform.retention.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalog;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.retention.RetentionClock;
import gy.gov.moh.nphrl.labplatform.retention.RetentionPeriods;
import gy.gov.moh.nphrl.labplatform.retention.internal.RetentionJob.Outcome;
import gy.gov.moh.nphrl.labplatform.retention.internal.RetentionJob.TargetRun;
import gy.gov.moh.nphrl.labplatform.shared.RetentionPeriod;
import gy.gov.moh.nphrl.labplatform.shared.RetentionTarget;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import gy.gov.moh.nphrl.labplatform.testsupport.AuditInsertFailure;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The retention job on PostgreSQL 17 (main-application plan, section 5d, part (g); step M4.16a, with Erratum 2, E2-6),
 * with a fixed {@link RetentionClock}, the real target {@code projection-acks}, and test-only targets whose periods a test
 * {@link RetentionPeriods} bean supplies, as stage 5's tests do for theirs.
 *
 * <ul>
 *   <li>Each target removes only rows older than its cutoff and writes one {@code RETENTION_PURGED} row with the count,
 *       also when the count is 0; a target set to {@code keep} is skipped with no row.
 *   <li>A failing target (a test target that throws) leaves the others' rows and records, writes no row, and is logged by
 *       its code and the failure's class name only; the run is not a success for the health contributor.
 *   <li>Two runs at once (two threads, a latch): the second finds the target's advisory lock taken, skips it and writes
 *       no row for it, so the target is purged and recorded once.
 *   <li>With the audit insert made to fail, the purge rolls back with its record: nothing is removed.
 *   <li>A period of years is subtracted in Guyana calendar time (E2-6): from {@code 2028-02-29T02:00:00Z} (22:00 on 28
 *       February in Guyana), {@code P2Y} gives {@code 2026-03-01T02:00:00Z} and {@code P7D} {@code 2028-02-22T02:00:00Z}.
 *   <li>The switch guard refuses {@code -} outside exactly {@code test} or exactly {@code ci}.
 *   <li>The health contributor {@code retention}: UP within 48 hours of a successful run, DOWN after.
 * </ul>
 *
 * <p>Its own context (the configuration below), so its own database: the purges delete across that database by design
 * and touch no other class's rows. Audit rows cannot be deleted (append-only), so each case reads the rows its own runs
 * added: those whose event id was not there before.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, RetentionJobIT.Targets.class})
@ExtendWith(OutputCaptureExtension.class)
class RetentionJobIT {

    /** The clock of most cases: 08:00 in Guyana. */
    static final Instant T0 = Instant.parse("2026-06-10T12:00:00Z");

    /** E2-6's clock: 22:00 on 28 February 2028 in Guyana, 02:00 on 29 February in UTC. */
    static final Instant LEAP_CLOCK = Instant.parse("2028-02-29T02:00:00Z");

    static final String DAYS = "test-days";
    static final String YEARS = "test-years";
    static final String FAILING = "test-failing";
    static final String KEPT = "test-kept";
    static final String BLOCKING = "test-blocking";
    static final String PROJECTION_ACKS = RetentionProperties.PROJECTION_ACKS;

    /** The test-only targets' periods; every other name is the settings'. */
    static final Map<String, RetentionPeriod> TEST_PERIODS = Map.of(
            DAYS, RetentionPeriod.parse("P7D"),
            YEARS, RetentionPeriod.parse("P2Y"),
            FAILING, RetentionPeriod.parse("P7D"),
            KEPT, RetentionPeriod.keep(),
            BLOCKING, RetentionPeriod.parse("P7D"));

    /** The text of the planted failure: must never reach the log. */
    static final String LEAKING_MESSAGE = "retention target failed with a marker text (test only)";

    /** A failure with a class name found nowhere else. */
    static final class PlantedRetentionFailure extends RuntimeException {
        PlantedRetentionFailure() {
            super(LEAKING_MESSAGE, null, false, false);
        }
    }

    /** The job's clock in this context, moved by the tests. */
    static final class MutableRetentionClock implements RetentionClock {

        private volatile Instant now = T0;

        @Override
        public Instant now() {
            return now;
        }

        void set(Instant instant) {
            now = instant;
        }
    }

    /**
     * A test-only target over the table {@code retention_it_marker} (created by this class on its own database): deletes
     * its own marker rows older than the cutoff.
     */
    static final class MarkerTarget implements RetentionTarget {

        private final String name;
        private final JdbcClient jdbc;

        MarkerTarget(String name, JdbcClient jdbc) {
            this.name = name;
            this.jdbc = jdbc;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            return jdbc.sql("DELETE FROM retention_it_marker WHERE target = :target AND at < :cutoff")
                    .param("target", name)
                    .param("cutoff", cutoff.atOffset(ZoneOffset.UTC))
                    .update();
        }
    }

    /** A test-only target that throws while armed, and otherwise removes nothing. */
    static final class FailingTarget implements RetentionTarget {

        final AtomicBoolean armed = new AtomicBoolean();

        @Override
        public String name() {
            return FAILING;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            if (armed.get()) {
                throw new PlantedRetentionFailure();
            }
            return 0;
        }
    }

    /** A test-only target set to {@code keep}: must never be called. */
    static final class KeptTarget implements RetentionTarget {

        final AtomicBoolean called = new AtomicBoolean();

        @Override
        public String name() {
            return KEPT;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            called.set(true);
            return 0;
        }
    }

    /**
     * A test-only target that, while armed, holds its first call (and so its transaction and advisory lock) until the
     * test releases it; otherwise it removes nothing.
     */
    static final class BlockingTarget implements RetentionTarget {

        final AtomicBoolean armed = new AtomicBoolean();
        volatile CountDownLatch entered = new CountDownLatch(1);
        volatile CountDownLatch release = new CountDownLatch(1);

        @Override
        public String name() {
            return BLOCKING;
        }

        @Override
        public long purgeOlderThan(Instant cutoff) {
            if (armed.getAndSet(false)) {
                entered.countDown();
                try {
                    if (!release.await(60, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("the test never released the blocking target");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("interrupted");
                }
            }
            return 0;
        }

        void arm() {
            entered = new CountDownLatch(1);
            release = new CountDownLatch(1);
            armed.set(true);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Targets {

        @Bean
        @Primary
        MutableRetentionClock mutableRetentionClock() {
            return new MutableRetentionClock();
        }

        /** The test seam: the test-only names' periods, every other name from the settings record. */
        @Bean
        @Primary
        RetentionPeriods testPeriods(RetentionProperties properties) {
            return name ->
                    TEST_PERIODS.containsKey(name) ? Optional.of(TEST_PERIODS.get(name)) : properties.periodFor(name);
        }

        @Bean
        MarkerTarget daysTarget(JdbcClient jdbc) {
            return new MarkerTarget(DAYS, jdbc);
        }

        @Bean
        MarkerTarget yearsTarget(JdbcClient jdbc) {
            return new MarkerTarget(YEARS, jdbc);
        }

        @Bean
        FailingTarget failingTarget() {
            return new FailingTarget();
        }

        @Bean
        KeptTarget keptTarget() {
            return new KeptTarget();
        }

        @Bean
        BlockingTarget blockingTarget() {
            return new BlockingTarget();
        }
    }

    @Autowired
    private RetentionJob job;

    @Autowired
    private RetentionHealthIndicator health;

    @Autowired
    private MutableRetentionClock clock;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private FailingTarget failing;

    @Autowired
    private KeptTarget kept;

    @Autowired
    private BlockingTarget blocking;

    @Autowired
    private PlatformTransactionManager transactionManager;

    /** Every target of the context, the real {@code projection-acks} among them (its class is another module's). */
    @Autowired
    private List<RetentionTarget> targets;

    /** The job's refusal of a run inside a scope or a transaction. */
    static final String JOB_REFUSAL = RetentionJob.RUN_REFUSED;

    @BeforeEach
    void startClean() {
        jdbc.sql("CREATE TABLE IF NOT EXISTS retention_it_marker (target text NOT NULL, at timestamptz NOT NULL)")
                .update();
        jdbc.sql("DELETE FROM retention_it_marker").update();
        jdbc.sql("DELETE FROM projection_ack").update();
        clock.set(T0);
        failing.armed.set(false);
        blocking.armed.set(false);
        kept.called.set(false);
    }

    @AfterEach
    void leaveClean() {
        failing.armed.set(false);
        blocking.armed.set(false);
        blocking.release.countDown();
        assertThat(AccessContextHolder.current()).isEmpty();
        assertThat(AuditInsertFailure.isInstalled(jdbc)).isFalse();
    }

    // ==== Each target, its cutoff, its row ====

    @Test
    void eachTargetRemovesOnlyRowsOlderThanItsCutoffAndWritesOneRowAlsoWithZero() {
        Instant sevenDays = Instant.parse("2026-06-03T12:00:00Z");
        Instant twoYears = Instant.parse("2024-06-10T12:00:00Z");
        UUID ackOld = ack(sevenDays.minusSeconds(1));
        UUID ackAtTheCutoff = ack(sevenDays);
        UUID ackNewer = ack(sevenDays.plusSeconds(1));
        UUID ackPending = ack(null);
        UUID ackVeryOld = ack(Instant.parse("2020-01-01T00:00:00Z"));
        marker(DAYS, sevenDays.minusSeconds(1));
        marker(DAYS, sevenDays);
        marker(YEARS, twoYears.minusSeconds(1));
        marker(YEARS, sevenDays.minus(Duration.ofDays(30)));
        Set<UUID> before = retentionEventIds();

        List<TargetRun> runs = job.run();

        assertThat(outcomes(runs))
                .containsEntry(PROJECTION_ACKS, new TargetRun(PROJECTION_ACKS, Outcome.PURGED, 2))
                .containsEntry(DAYS, new TargetRun(DAYS, Outcome.PURGED, 1))
                .containsEntry(YEARS, new TargetRun(YEARS, Outcome.PURGED, 1))
                .containsEntry(FAILING, new TargetRun(FAILING, Outcome.PURGED, 0))
                .containsEntry(BLOCKING, new TargetRun(BLOCKING, Outcome.PURGED, 0))
                .containsEntry(KEPT, new TargetRun(KEPT, Outcome.KEPT, 0));
        assertThat(acks())
                .as("only acknowledgements that completed before the cutoff go; a pending one stays however old")
                .containsExactlyInAnyOrder(ackAtTheCutoff, ackNewer, ackPending)
                .doesNotContain(ackOld, ackVeryOld);
        assertThat(markers(DAYS)).containsExactly(sevenDays);
        assertThat(markers(YEARS)).containsExactly(sevenDays.minus(Duration.ofDays(30)));
        assertThat(retentionRowsSince(before))
                .as("one row per purged target, with its count, also 0; none for the kept target")
                .containsExactlyInAnyOrder(
                        new AuditRow(PROJECTION_ACKS, sevenDays, 2),
                        new AuditRow(DAYS, sevenDays, 1),
                        new AuditRow(YEARS, twoYears, 1),
                        new AuditRow(FAILING, sevenDays, 0),
                        new AuditRow(BLOCKING, sevenDays, 0));

        Set<UUID> beforeSecond = retentionEventIds();
        job.run();
        assertThat(retentionRowsSince(beforeSecond))
                .as("a run that removes nothing still writes a row per target")
                .extracting(AuditRow::rows)
                .containsOnly(0L)
                .hasSize(5);
    }

    @Test
    void aKeptTargetIsSkippedWithNoRow() {
        Set<UUID> before = retentionEventIds();

        List<TargetRun> runs = job.run();

        assertThat(outcomes(runs)).containsEntry(KEPT, new TargetRun(KEPT, Outcome.KEPT, 0));
        assertThat(kept.called).as("a kept target is never asked to purge").isFalse();
        assertThat(retentionRowsSince(before)).extracting(AuditRow::target).doesNotContain(KEPT);
    }

    // ==== A failing target ====

    @Test
    void aFailingTargetLeavesTheOthersAndIsLoggedByItsCodeAndClassNameOnly(CapturedOutput output) {
        UUID ackOld = ack(Instant.parse("2026-06-01T00:00:00Z"));
        failing.armed.set(true);
        Set<UUID> before = retentionEventIds();
        int start = output.getAll().length();

        List<TargetRun> runs = job.run();

        assertThat(outcomes(runs))
                .containsEntry(FAILING, new TargetRun(FAILING, Outcome.FAILED, 0))
                .containsEntry(PROJECTION_ACKS, new TargetRun(PROJECTION_ACKS, Outcome.PURGED, 1));
        assertThat(acks()).doesNotContain(ackOld);
        assertThat(retentionRowsSince(before))
                .extracting(AuditRow::target)
                .contains(PROJECTION_ACKS, DAYS, YEARS, BLOCKING)
                .doesNotContain(FAILING, KEPT);
        String logged = output.getAll().substring(start);
        List<String> lines = logged.lines()
                .filter(line -> line.contains("The retention target " + FAILING + " failed ("))
                .toList();
        assertThat(lines)
                .singleElement()
                .satisfies(line ->
                        assertThat(line).contains("(PlantedRetentionFailure)").contains("ERROR"));
        assertThat(logged.contains(LEAKING_MESSAGE))
                .as("the failure's message in the log")
                .isFalse();
        assertThat(logged.contains(PlantedRetentionFailure.class.getName()))
                .as("the failure's full class name in the log")
                .isFalse();
        assertThat(logged.contains("at " + RetentionJob.class.getName()))
                .as("a stack line in the log")
                .isFalse();
    }

    // ==== Two runs at once ====

    @Test
    void twoRunsAtOnceRecordALockedTargetOnce() throws Exception {
        blocking.arm();
        Set<UUID> before = retentionEventIds();
        ExecutorService first = Executors.newSingleThreadExecutor();
        try {
            Future<List<TargetRun>> held = first.submit(job::run);
            assertThat(blocking.entered.await(60, TimeUnit.SECONDS))
                    .as("the first run holds the blocking target's lock")
                    .isTrue();

            List<TargetRun> second = job.run();

            assertThat(outcomes(second))
                    .as("the second run finds the lock taken and skips the target")
                    .containsEntry(BLOCKING, new TargetRun(BLOCKING, Outcome.LOCKED, 0));
            blocking.release.countDown();
            assertThat(outcomes(held.get(60, TimeUnit.SECONDS)))
                    .containsEntry(BLOCKING, new TargetRun(BLOCKING, Outcome.PURGED, 0));
        } finally {
            blocking.release.countDown();
            first.shutdownNow();
        }

        assertThat(retentionRowsSince(before))
                .filteredOn(row -> row.target().equals(BLOCKING))
                .as("purged and recorded once")
                .hasSize(1);
    }

    // ==== A purge and its record commit together ====

    @Test
    void whenTheAuditRowCannotBeWrittenThePurgeRollsBack() {
        UUID ackOld = ack(Instant.parse("2026-06-01T00:00:00Z"));
        marker(DAYS, Instant.parse("2026-06-01T00:00:00Z"));
        List<TargetRun> runs;

        try (AuditInsertFailure refused = AuditInsertFailure.install(jdbc)) {
            runs = job.run();
        }

        assertThat(outcomes(runs))
                .containsEntry(PROJECTION_ACKS, new TargetRun(PROJECTION_ACKS, Outcome.FAILED, 0))
                .containsEntry(DAYS, new TargetRun(DAYS, Outcome.FAILED, 0));
        assertThat(acks()).as("the deletion rolled back with its record").contains(ackOld);
        assertThat(markers(DAYS)).hasSize(1);
    }

    // ==== The guards that refuse a run, and the first target's own (code review of unit M4-C1c, finding 3) ====

    /**
     * Inside a caller's transaction the job refuses with its own text. {@code AccessContextHolder}'s scope opening would
     * refuse too (a scope is never opened inside a transaction), with another text: the message isolates the job's line.
     */
    @Test
    void theJobRefusesInsideACallersTransactionAndDeletesNothing() {
        UUID ackOld = ack(Instant.parse("2026-06-01T00:00:00Z"));
        Set<UUID> before = retentionEventIds();

        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> job.run()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(JOB_REFUSAL);

        assertThat(acks()).contains(ackOld);
        assertThat(retentionRowsSince(before)).isEmpty();
    }

    /** Inside a user's scope the job refuses with its own text (the scope opening's "do not nest" is the second line). */
    @Test
    void theJobRefusesInsideAUsersScopeAndDeletesNothing() {
        UUID ackOld = ack(Instant.parse("2026-06-01T00:00:00Z"));
        Set<UUID> before = retentionEventIds();

        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(user())) {
            assertThatThrownBy(job::run)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage(JOB_REFUSAL);
        }

        assertThat(acks()).contains(ackOld);
        assertThat(retentionRowsSince(before)).isEmpty();
    }

    /** {@code projection-acks} outside a transaction, though in a system scope: refused, nothing deleted. */
    @Test
    void theFirstTargetRefusesOutsideATransaction() {
        UUID ackOld = ack(Instant.parse("2026-06-01T00:00:00Z"));
        RetentionTarget target = projectionAcks();

        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openSystemScope("retention-job-it")) {
            assertThatThrownBy(() -> target.purgeOlderThan(T0))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("The purge of projection acknowledgements runs inside a transaction.");
        }

        assertThat(acks()).contains(ackOld);
    }

    /** {@code projection-acks} in a transaction under a user's scope: refused, nothing deleted. */
    @Test
    void theFirstTargetRefusesOutsideASystemScope() {
        UUID ackOld = ack(Instant.parse("2026-06-01T00:00:00Z"));
        RetentionTarget target = projectionAcks();

        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(user())) {
            assertThatThrownBy(() -> new TransactionTemplate(transactionManager)
                            .executeWithoutResult(status -> target.purgeOlderThan(T0)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("The purge of projection acknowledgements runs only in a system scope.");
        }

        assertThat(acks()).contains(ackOld);
    }

    // ==== E2-6: years in Guyana calendar time ====

    @Test
    void aPeriodOfYearsIsSubtractedInGuyanaCalendarTime() {
        clock.set(LEAP_CLOCK);
        Set<UUID> before = retentionEventIds();

        List<TargetRun> runs = job.run();

        assertThat(outcomes(runs).get(YEARS).outcome()).as("P2Y runs").isEqualTo(Outcome.PURGED);
        List<AuditRow> rows = retentionRowsSince(before);
        assertThat(rows)
                .filteredOn(row -> row.target().equals(YEARS))
                .singleElement()
                .satisfies(row -> assertThat(row.cutoff()).isEqualTo(Instant.parse("2026-03-01T02:00:00Z")));
        assertThat(rows)
                .filteredOn(row -> row.target().equals(DAYS))
                .singleElement()
                .satisfies(row -> assertThat(row.cutoff()).isEqualTo(Instant.parse("2028-02-22T02:00:00Z")));
    }

    // ==== The switch guard ====

    @Test
    void theSwitchGuardRefusesDashOutsideExactlyTestOrExactlyCi() {
        RetentionProperties off = new RetentionProperties("-", null, null);
        for (String[] profiles : List.of(new String[] {}, new String[] {"ci", "test"}, new String[] {"staging"})) {
            MockEnvironment environment = new MockEnvironment();
            environment.setActiveProfiles(profiles);

            assertThatThrownBy(() -> new RetentionSwitchGuard(off, environment))
                    .as(String.join(",", profiles))
                    .isInstanceOf(RetentionStartRefusedException.class)
                    .hasMessage(RetentionSwitchGuard.SWITCH_REFUSED + " " + RetentionSwitchGuard.SWITCH_REFUSED_ACTION);
        }
        for (String profile : List.of("test", "ci")) {
            MockEnvironment environment = new MockEnvironment();
            environment.setActiveProfiles(profile);

            assertThatCode(() -> new RetentionSwitchGuard(off, environment))
                    .as(profile)
                    .doesNotThrowAnyException();
        }
        MockEnvironment none = new MockEnvironment();
        assertThatCode(() -> new RetentionSwitchGuard(new RetentionProperties(null, null, null), none))
                .as("scheduled: allowed with no profile")
                .doesNotThrowAnyException();
        MockEnvironment placeholderOff = new MockEnvironment().withProperty("labplatform.retention.cron", "-");
        assertThatThrownBy(() -> new RetentionSwitchGuard(new RetentionProperties(null, null, null), placeholderOff))
                .as("the schedule's own placeholder resolved to -")
                .isInstanceOf(RetentionStartRefusedException.class);
    }

    // ==== Health ====

    @Test
    void healthIsUpWithin48HoursOfASuccessfulRunAndDownAfter() {
        job.run();
        assertThat(health.health().getStatus()).isEqualTo(Status.UP);

        clock.set(T0.plus(RetentionJob.HEALTH_WINDOW));
        assertThat(health.health().getStatus()).as("exactly 48 hours").isEqualTo(Status.UP);

        clock.set(T0.plus(RetentionJob.HEALTH_WINDOW).plusSeconds(1));
        Health down = health.health();
        assertThat(down.getStatus()).isEqualTo(Status.DOWN);
        assertThat(down.getDetails()).as("no details").isEmpty();

        failing.armed.set(true);
        job.run();
        assertThat(health.health().getStatus())
                .as("a run with a failed target is no success")
                .isEqualTo(Status.DOWN);

        failing.armed.set(false);
        job.run();
        assertThat(health.health().getStatus()).isEqualTo(Status.UP);
    }

    // ==== Helpers ====

    /** A signed-in user's context (a role login's grant in one department): not a system scope. */
    private static AccessContext user() {
        return AccessContext.forUser(
                UUID.randomUUID(),
                List.of(AccessContext.Grant.inDepartment(
                        SeededDepartments.HAEM_CHEM_ID, EnumSet.of(Permission.RESULT_READ))),
                DepartmentCatalog.unrestricted(List.of(SeededDepartments.HAEM_CHEM_ID)));
    }

    /** The real first target, found by its name among the context's targets. */
    private RetentionTarget projectionAcks() {
        return targets.stream()
                .filter(target -> target.name().equals(PROJECTION_ACKS))
                .findFirst()
                .orElseThrow();
    }

    /** One {@code RETENTION_PURGED} row: its target, cutoff and count (actor, department, source and keys checked). */
    record AuditRow(String target, Instant cutoff, long rows) {}

    private UUID ack(Instant completedAt) {
        UUID eventId = UuidV7.next();
        jdbc.sql("INSERT INTO projection_ack (event_id, department_id, completed_at) VALUES (:event, :department, :at)")
                .param("event", eventId)
                .param("department", SeededDepartments.HAEM_CHEM_ID)
                .param(
                        "at",
                        completedAt == null ? null : completedAt.atOffset(ZoneOffset.UTC),
                        Types.TIMESTAMP_WITH_TIMEZONE)
                .update();
        return eventId;
    }

    private List<UUID> acks() {
        return jdbc.sql("SELECT event_id FROM projection_ack").query(UUID.class).list();
    }

    private void marker(String target, Instant at) {
        jdbc.sql("INSERT INTO retention_it_marker (target, at) VALUES (:target, :at)")
                .param("target", target)
                .param("at", at.atOffset(ZoneOffset.UTC))
                .update();
    }

    private List<Instant> markers(String target) {
        return jdbc.sql("SELECT at FROM retention_it_marker WHERE target = :target ORDER BY at")
                .param("target", target)
                .query((result, rowNumber) ->
                        result.getObject("at", OffsetDateTime.class).toInstant())
                .list();
    }

    private static Map<String, TargetRun> outcomes(List<TargetRun> runs) {
        return runs.stream().collect(Collectors.toMap(TargetRun::target, run -> run));
    }

    private Set<UUID> retentionEventIds() {
        return new HashSet<>(jdbc.sql("SELECT event_id FROM audit_event WHERE action = 'RETENTION_PURGED'")
                .query(UUID.class)
                .list());
    }

    /**
     * The {@code RETENTION_PURGED} rows whose event id is not in {@code before}. Each must also have no actor, no
     * department, no entity, entity type {@code RETENTION}, source {@code retention} and exactly the four keys.
     */
    private List<AuditRow> retentionRowsSince(Set<UUID> before) {
        List<AuditRow> rows = new ArrayList<>();
        jdbc.sql("""
                        SELECT event_id, entity_type, entity_id IS NULL AS no_entity, actor_id IS NULL AS no_actor,
                               department_id IS NULL AS no_department,
                               (SELECT array_agg(k ORDER BY k) FROM jsonb_object_keys(diff) AS k) AS keys,
                               diff ->> 'target' AS target, diff ->> 'cutoff' AS cutoff,
                               (diff ->> 'rows')::bigint AS row_count, diff ->> 'source' AS source
                          FROM audit_event
                         WHERE action = 'RETENTION_PURGED'
                        """).query(result -> {
            if (before.contains(result.getObject("event_id", UUID.class))) {
                return;
            }
            assertThat(result.getString("entity_type")).isEqualTo("RETENTION");
            assertThat(result.getBoolean("no_entity")).isTrue();
            assertThat(result.getBoolean("no_actor"))
                    .as("a system event: no actor")
                    .isTrue();
            assertThat(result.getBoolean("no_department")).isTrue();
            assertThat(result.getString("source")).isEqualTo("retention");
            assertThat(List.of((String[]) result.getArray("keys").getArray()))
                    .containsExactly("cutoff", "rows", "source", "target");
            rows.add(new AuditRow(
                    result.getString("target"),
                    Instant.parse(result.getString("cutoff")),
                    result.getLong("row_count")));
        });
        return rows;
    }
}
