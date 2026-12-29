package gy.gov.moh.nphrl.labplatform.jobs.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.audit.internal.AuditLogSlice;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.jobs.JobsClock;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import gy.gov.moh.nphrl.labplatform.testsupport.AuditInsertFailure;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Maintenance of the job table and the health contributor {@code jobs} (main-application plan M2.7, with Amendment 15),
 * through the real {@link JobMaintenance} and {@link JobsHealthIndicator} on PostgreSQL 17.
 *
 * <p><b>Its own small context</b>, like {@code JobRunnerIT}'s: a {@code @DataJpaTest} slice on its own container, so
 * the purge, which deletes across every department by design, can be asserted exactly against this class's rows and
 * removes no other test's. The queue's clock is a {@code @Primary} mutable one at {@link #T0}; the purge's schedule is
 * a real cron that never fires during a run ({@link #NEVER_DURING_A_TEST_RUN}, so its wiring can be checked) and the
 * purge is called directly. Rows are written by direct SQL with the states the claim,
 * the completion and the failure write (V36, V37), in three departments.
 *
 * <ul>
 *   <li>The purge removes {@code DONE} rows older than 7 days and {@code FAILED} rows older than 30 days, in every
 *       department; it keeps a {@code DONE} row of 6 days, a {@code FAILED} row of 29 days (and one of 8, older than
 *       the {@code DONE} period: each status has its own), a {@code DONE} row of exactly 7 days and a {@code FAILED}
 *       row of exactly 30 (only rows older than the period go), and {@code QUEUED} and {@code RUNNING} rows of any age.
 *       It logs two counts and nothing of a row (not its id, kind, department, payload, dedupe key or error code). The
 *       periods are the settings, not constants. It refuses to run inside a transaction or an access scope.
 *   <li>The scheduled purge survives whatever the purge throws, an {@link Error} included, and logs its class name
 *       only. (That the purge switched off is announced once at WARN is {@code PurgeSwitchGuardTest}'s since
 *       Amendment 18 moved the WARN into {@code PurgeSwitchGuard}.)
 *   <li>The health contributor is {@code UP} with no {@code FAILED} row younger than 24 hours, and {@code DOWN} with
 *       one: a {@code FAILED} row of 25 hours, which the purge keeps, is not counted, and one of 23 hours is. Its one
 *       detail is the count; rows of other statuses never count. A count that cannot be read, through an exception or
 *       an {@code Error}, gives {@code UNKNOWN} without details and a log line with the class name only.
 *   <li>(Main-application plan M4.16a.) Every purge writes TWO {@code RETENTION_PURGED} audit rows in its transaction,
 *       one per target ({@code jobs-done}, {@code jobs-failed}), each with its own cutoff and count, also when it
 *       removed nothing; no actor, no department, source {@code jobs}. The real audit listener is in this slice
 *       ({@link AuditLogSlice}). Audit rows cannot be deleted (append-only), so each case reads the rows its own purge
 *       added: those whose event id was not there before.
 * </ul>
 */
@DataJpaTest(
        properties = {
            "labplatform.jobs.worker.enabled=false",
            "labplatform.jobs.purge-cron=" + JobMaintenanceIT.NEVER_DURING_A_TEST_RUN
        })
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({
    TestcontainersConfiguration.class,
    JobsConfiguration.class,
    JobMaintenance.class,
    PurgeSwitchGuard.class,
    JobsHealthIndicator.class,
    JobMaintenanceIT.QueueClock.class,
    AuditLogSlice.class
})
@ExtendWith(OutputCaptureExtension.class)
class JobMaintenanceIT {

    static final Instant T0 = Instant.parse("2026-12-01T12:00:00Z");

    /**
     * A real purge schedule, so that its wiring can be checked: midnight on 29 February (next in 2028), so it never
     * fires while the tests run; they call {@link JobMaintenance#purge()} themselves.
     */
    static final String NEVER_DURING_A_TEST_RUN = "0 0 0 29 2 *";

    static final UUID HAEM_CHEM = SeededDepartments.HAEM_CHEM_ID;
    static final UUID SEROLOGY = SeededDepartments.SEROLOGY_ID;
    static final UUID MICRO = SeededDepartments.MICRO_ID;

    /** The kind of every row here: never to be seen in a log line. */
    static final String KIND = "maintenance-it-marker";

    /** Shaped like a patient code and an accession number (synthetic): must never reach the log. */
    static final String LEAKED_PATIENT_CODE = "P-7F3K9Q";

    static final String LEAKED_ACCESSION = "NPHRL-261116-0042";

    /** The message of every throwable thrown here: nothing of it may reach the log. */
    static final String LEAKING_MESSAGE =
            "maintenance failed for " + LEAKED_PATIENT_CODE + " / " + LEAKED_ACCESSION + " (test only)";

    /** The start of every dedupe key planted on a purged row (with a patient-code-shaped value): never in the log. */
    static final String DEDUPE_MARKER = "maintenance-it-key-" + LEAKED_PATIENT_CODE;

    /** The error code planted on purged {@code FAILED} rows: never in the log. */
    static final String ERROR_MARKER = "MAINTENANCE_IT_ERROR_MARKER";

    /** An error thrown by a purge, with a class name found nowhere else. */
    static final class LeakyPurgeError extends Error {
        LeakyPurgeError(String message) {
            super(message);
        }
    }

    /** An error thrown by the health count, with a class name found nowhere else. */
    static final class LeakyCountError extends Error {
        LeakyCountError(String message) {
            super(message);
        }
    }

    /** The queue's clock in this context, moved by the tests. */
    static final class MutableJobsClock implements JobsClock {

        private volatile Instant now = T0;

        @Override
        public Instant now() {
            return now;
        }

        void set(Instant instant) {
            now = instant;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class QueueClock {

        @Bean
        @Primary
        MutableJobsClock mutableJobsClock() {
            return new MutableJobsClock();
        }
    }

    @Autowired
    private ApplicationContext context;

    @Autowired
    private JobMaintenance maintenance;

    @Autowired
    private JobsHealthIndicator health;

    @Autowired
    private MutableJobsClock clock;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JobsProperties properties;

    /** Where the purges built by hand here publish their audit events (M4.16a). */
    @Autowired
    private ApplicationEventPublisher events;

    /** The purge's switch guard, which {@link JobMaintenance} takes in its constructor (review of M2-U3, round 1). */
    @Autowired
    private PurgeSwitchGuard purgeSwitch;

    @BeforeEach
    void startClean() {
        jdbc.sql("DELETE FROM job").update();
        clock.set(T0);
        assertThat(properties.purgeDoneAfter()).isEqualTo(Duration.ofDays(7));
        assertThat(properties.purgeFailedAfter()).isEqualTo(Duration.ofDays(30));
    }

    // ---- the purge ----

    @Test
    void oldDoneAndFailedRowsArePurgedAcrossDepartmentsAndEverythingElseIsKept(CapturedOutput output) {
        // The purged rows carry marker dedupe keys, and the failed ones a marker error code (a DONE row has none, V37).
        UUID done8Haem = row("DONE", HAEM_CHEM, ago(Duration.ofDays(8)), DEDUPE_MARKER + "-1", null);
        UUID done8Serology = row("DONE", SEROLOGY, ago(Duration.ofDays(8)), DEDUPE_MARKER + "-2", null);
        UUID doneJustOver7 = row("DONE", MICRO, ago(Duration.ofDays(7).plusSeconds(1)), DEDUPE_MARKER + "-3", null);
        UUID failed31Serology = row("FAILED", SEROLOGY, ago(Duration.ofDays(31)), DEDUPE_MARKER + "-4", ERROR_MARKER);
        UUID failed31Micro = row("FAILED", MICRO, ago(Duration.ofDays(31)), DEDUPE_MARKER + "-5", ERROR_MARKER);
        List<UUID> purgedIds = List.of(done8Haem, done8Serology, doneJustOver7, failed31Serology, failed31Micro);

        UUID done6 = row("DONE", HAEM_CHEM, ago(Duration.ofDays(6)));
        UUID doneJustUnder7 = row("DONE", SEROLOGY, ago(Duration.ofDays(7).minusSeconds(1)));
        UUID failed29 = row("FAILED", HAEM_CHEM, ago(Duration.ofDays(29)));
        UUID failed8 = row("FAILED", SEROLOGY, ago(Duration.ofDays(8)));
        UUID failedJustUnder30 = row("FAILED", MICRO, ago(Duration.ofDays(30).minusSeconds(1)));
        // Exactly at the keeping time: kept, since only rows that finished before "now minus the period" go (review of
        // M2-U3, round 1, suggestion 5).
        UUID doneExactly7 = row("DONE", HAEM_CHEM, ago(Duration.ofDays(7)));
        UUID failedExactly30 = row("FAILED", SEROLOGY, ago(Duration.ofDays(30)));
        UUID queuedOld = row("QUEUED", HAEM_CHEM, ago(Duration.ofDays(400)));
        UUID runningOld = row("RUNNING", MICRO, ago(Duration.ofDays(400)));
        UUID queuedNew = row("QUEUED", SEROLOGY, T0);
        int start = output.getAll().length();
        Set<UUID> auditBefore = retentionEventIds();

        JobMaintenance.Purged purged = maintenance.purge();

        assertThat(purged).isEqualTo(new JobMaintenance.Purged(3, 2));
        assertThat(retentionRowsSince(auditBefore))
                .as("M4.16a: one RETENTION_PURGED row per target, each with its own cutoff and count")
                .containsExactlyInAnyOrder(
                        new RetentionRow("jobs-done", ago(Duration.ofDays(7)), 3, "jobs", true, true),
                        new RetentionRow("jobs-failed", ago(Duration.ofDays(30)), 2, "jobs", true, true));
        assertThat(ids())
                .as("kept")
                .containsExactlyInAnyOrder(
                        done6,
                        doneJustUnder7,
                        doneExactly7,
                        failed29,
                        failed8,
                        failedJustUnder30,
                        failedExactly30,
                        queuedOld,
                        runningOld,
                        queuedNew)
                .doesNotContain(done8Haem, done8Serology, doneJustOver7, failed31Serology, failed31Micro);

        String logged = output.getAll().substring(start);
        assertThat(logged).contains("Purge of finished jobs: 3 done and 2 failed removed");
        assertCountsOnly(logged, purgedIds);

        Set<UUID> beforeSecond = retentionEventIds();
        assertThat(maintenance.purge()).as("nothing more to remove").isEqualTo(new JobMaintenance.Purged(0, 0));
        assertThat(retentionRowsSince(beforeSecond))
                .as("M4.16a: a purge that removed nothing still writes its two rows")
                .containsExactlyInAnyOrder(
                        new RetentionRow("jobs-done", ago(Duration.ofDays(7)), 0, "jobs", true, true),
                        new RetentionRow("jobs-failed", ago(Duration.ofDays(30)), 0, "jobs", true, true));
    }

    @Test
    void queuedAndRunningRowsAreKeptWhateverTheirAge() {
        List<UUID> kept = new ArrayList<>();
        for (Duration age : List.of(Duration.ofDays(8), Duration.ofDays(31), Duration.ofDays(3650))) {
            kept.add(row("QUEUED", HAEM_CHEM, ago(age)));
            kept.add(row("RUNNING", SEROLOGY, ago(age)));
        }

        Set<UUID> auditBefore = retentionEventIds();

        assertThat(maintenance.purge()).isEqualTo(new JobMaintenance.Purged(0, 0));
        assertThat(ids()).containsExactlyInAnyOrderElementsOf(kept);
        assertThat(retentionRowsSince(auditBefore))
                .as("M4.16a: two rows, with 0 each")
                .containsExactlyInAnyOrder(
                        new RetentionRow("jobs-done", ago(Duration.ofDays(7)), 0, "jobs", true, true),
                        new RetentionRow("jobs-failed", ago(Duration.ofDays(30)), 0, "jobs", true, true));
    }

    /** The periods are read from the settings, each status its own (Amendment 15). */
    @Test
    void thePurgeReadsItsPeriodsFromTheSettings() {
        JobsProperties shorter = new JobsProperties(
                Duration.ofMinutes(5), 5, 10, null, null, Duration.ofDays(1), Duration.ofDays(2), "-");
        JobMaintenance own = new JobMaintenance(jdbc, clock, shorter, transactionManager, purgeSwitch, events);
        UUID done30Hours = row("DONE", HAEM_CHEM, ago(Duration.ofHours(30)));
        UUID done20Hours = row("DONE", HAEM_CHEM, ago(Duration.ofHours(20)));
        UUID failed50Hours = row("FAILED", SEROLOGY, ago(Duration.ofHours(50)));
        UUID failed30Hours = row("FAILED", SEROLOGY, ago(Duration.ofHours(30)));

        Set<UUID> auditBefore = retentionEventIds();

        assertThat(own.purge()).isEqualTo(new JobMaintenance.Purged(1, 1));
        assertThat(retentionRowsSince(auditBefore))
                .as("M4.16a: the cutoffs of the settings, not of the defaults")
                .containsExactlyInAnyOrder(
                        new RetentionRow("jobs-done", ago(Duration.ofDays(1)), 1, "jobs", true, true),
                        new RetentionRow("jobs-failed", ago(Duration.ofDays(2)), 1, "jobs", true, true));
        assertThat(ids())
                .containsExactlyInAnyOrder(done20Hours, failed30Hours)
                .doesNotContain(done30Hours, failed50Hours);
    }

    @Test
    void thePurgeRefusesACallersTransactionOrScopeAndDeletesNothing() {
        row("DONE", HAEM_CHEM, ago(Duration.ofDays(8)));
        row("FAILED", HAEM_CHEM, ago(Duration.ofDays(31)));
        Set<UUID> auditBefore = retentionEventIds();

        assertThatThrownBy(() ->
                        new TransactionTemplate(transactionManager).executeWithoutResult(status -> maintenance.purge()))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> AccessContextHolder.runInDepartmentTask(
                        HAEM_CHEM, "maintenance-it", Set.of(Permission.ALERT_READ), maintenance::purge))
                .isInstanceOf(IllegalStateException.class);

        assertThat(ids()).hasSize(2);
        assertThat(retentionRowsSince(auditBefore))
                .as("M4.16a: a refused purge records nothing")
                .isEmpty();
    }

    /**
     * M4.16a (privacy review of unit M4-C1c, note 2): the purge and its two audit rows commit or roll back together.
     * With every audit insert refused, the purge fails, the old {@code DONE} and {@code FAILED} rows stay, and no
     * {@code RETENTION_PURGED} row is written. The listener's {@code MANDATORY} would catch a publication made outside
     * any transaction; this case also catches one moved into a second, new transaction after the deletion.
     */
    @Test
    void whenTheAuditRowsCannotBeWrittenThePurgeRollsBack() {
        UUID oldDone = row("DONE", HAEM_CHEM, ago(Duration.ofDays(8)));
        UUID oldFailed = row("FAILED", SEROLOGY, ago(Duration.ofDays(31)));
        Set<UUID> auditBefore = retentionEventIds();

        try (AuditInsertFailure refused = AuditInsertFailure.install(jdbc)) {
            assertThatThrownBy(maintenance::purge).isInstanceOf(DataAccessException.class);
        }

        assertThat(ids()).as("the deletions rolled back with their records").contains(oldDone, oldFailed);
        assertThat(retentionRowsSince(auditBefore)).isEmpty();
    }

    @Test
    void aFailedScheduledPurgeIsLoggedByItsClassNameOnly(CapturedOutput output) {
        UUID old = row("DONE", HAEM_CHEM, ago(Duration.ofDays(8)));
        int start = output.getAll().length();

        // Inside a transaction the purge refuses; the schedule's catch logs it and returns.
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> maintenance.scheduled());

        assertThat(output.getAll().substring(start))
                .contains("The purge of finished jobs failed (IllegalStateException)")
                .doesNotContain("outside any transaction")
                .doesNotContain("java.lang.IllegalStateException");
        assertOneLineAt(output.getAll().substring(start), "The purge of finished jobs failed (", "ERROR");
        assertThat(ids()).containsExactly(old);
    }

    /**
     * An {@link Error} inside the purge is caught by the schedule too (as by the poller, Amendment 11), so it never
     * reaches Spring's scheduler, whose handler would log its message and stack; only its class name is logged.
     */
    @Test
    void aScheduledPurgeThatThrowsAnErrorReturnsAndIsLoggedByItsClassNameOnly(CapturedOutput output) {
        JobMaintenance failing = new JobMaintenance(jdbc, clock, properties, transactionManager, purgeSwitch, events) {
            @Override
            Purged purge() {
                throw new LeakyPurgeError(LEAKING_MESSAGE);
            }
        };
        int start = output.getAll().length();

        Throwable thrown = catchThrowable(failing::scheduled);

        // A boolean, so that a failure message never repeats the throwable.
        assertThat(thrown == null)
                .as("the Error was not handed on to the scheduler")
                .isTrue();
        String logged = output.getAll().substring(start);
        assertThat(logged).contains("The purge of finished jobs failed (LeakyPurgeError)");
        assertOneLineAt(logged, "The purge of finished jobs failed (", "ERROR");
        assertNothingOfTheThrowable(logged, LeakyPurgeError.class.getName());
    }

    /**
     * The schedule is wired: the cron placeholder resolves to the setting and the purge is registered as a cron task in
     * Guyana time. (That {@code -} registers nothing is {@code JobsStartupIT}'s, under {@code application-test.yaml}.)
     */
    @Test
    void thePurgeIsScheduledOnTheConfiguredCron() {
        List<CronTask> purges = scheduledTasks().stream()
                .map(ScheduledTask::getTask)
                .filter(task -> task.toString().equals(JobMaintenance.class.getName() + ".scheduled"))
                .map(task -> (CronTask) task)
                .toList();

        // The zone (America/Guyana) is pinned on the annotation by JobsPropertiesTest.
        assertThat(purges)
                .singleElement()
                .satisfies(task -> assertThat(task.getExpression()).isEqualTo(NEVER_DURING_A_TEST_RUN));
    }

    private List<ScheduledTask> scheduledTasks() {
        return context.getBeansOfType(ScheduledTaskHolder.class).values().stream()
                .flatMap(holder -> holder.getScheduledTasks().stream())
                .toList();
    }

    // ---- the health contributor ----

    @Test
    void healthIsUpWithoutFailedRowsAndCountsOnlyFailedRowsYoungerThan24Hours() {
        assertThat(health.health())
                .isEqualTo(
                        Health.up().withDetail(JobsHealthIndicator.DETAIL, 0L).build());

        row("DONE", HAEM_CHEM, ago(Duration.ofMinutes(1)));
        row("QUEUED", SEROLOGY, T0);
        row("RUNNING", MICRO, T0);
        UUID failed25Hours = row("FAILED", SEROLOGY, ago(Duration.ofHours(25)));
        assertThat(maintenance.purge())
                .as("a FAILED row of 25 hours is kept")
                .isEqualTo(new JobMaintenance.Purged(0, 0));
        assertThat(ids()).contains(failed25Hours);
        assertThat(health.health())
                .as("rows of other statuses and a FAILED row of 25 hours are not counted")
                .isEqualTo(
                        Health.up().withDetail(JobsHealthIndicator.DETAIL, 0L).build());

        row("FAILED", HAEM_CHEM, ago(Duration.ofHours(23)));
        Health down = health.health();
        assertThat(down.getStatus()).isEqualTo(Status.DOWN);
        assertThat(down.getDetails()).containsExactly(Map.entry(JobsHealthIndicator.DETAIL, 1L));

        row("FAILED", MICRO, ago(Duration.ofMinutes(5)));
        assertThat(health.health().getDetails())
                .as("across departments")
                .containsExactly(Map.entry(JobsHealthIndicator.DETAIL, 2L));
    }

    @Test
    void healthIsUpAgainOnceTheFailureIsOlderThan24Hours() {
        // Failed one hour before T0: younger than 24 hours until T0 + 23 h.
        row("FAILED", SEROLOGY, ago(Duration.ofHours(1)));
        assertThat(health.health().getStatus()).isEqualTo(Status.DOWN);

        clock.set(T0.plus(Duration.ofHours(23)).minusSeconds(1));
        assertThat(health.health().getStatus())
                .as("one second short of 24 hours old")
                .isEqualTo(Status.DOWN);

        clock.set(T0.plus(Duration.ofHours(23)));
        assertThat(health.health())
                .as("24 hours old: no longer younger than the window")
                .isEqualTo(
                        Health.up().withDetail(JobsHealthIndicator.DETAIL, 0L).build());
    }

    @Test
    void aCountThatCannotBeReadIsUnknownWithoutDetailsAndLoggedByItsClassNameOnly(CapturedOutput output) {
        JobMaintenance failing = new JobMaintenance(jdbc, clock, properties, transactionManager, purgeSwitch, events) {
            @Override
            long recentFailures() {
                throw new IllegalStateException("count failed for " + LEAKED_PATIENT_CODE + " / " + LEAKED_ACCESSION);
            }
        };
        int start = output.getAll().length();

        Health unknown = new JobsHealthIndicator(failing).health();

        assertThat(unknown).isEqualTo(Health.unknown().build());
        assertThat(output.getAll().substring(start))
                .contains("The jobs health check could not read the queue (IllegalStateException)")
                .doesNotContain(LEAKED_PATIENT_CODE)
                .doesNotContain(LEAKED_ACCESSION)
                .doesNotContain("count failed");
        // An exception stays at WARN (M2.7); an Error is logged at ERROR (the next test).
        assertOneLineAt(output.getAll().substring(start), "The jobs health check could not read the queue (", "WARN");
    }

    /**
     * An {@link Error} from the count is handled as an exception is ({@code UNKNOWN}, and the class name only), but
     * logged at ERROR.
     */
    @Test
    void aCountThatThrowsAnErrorIsUnknownWithoutDetailsAndLoggedByItsClassNameOnly(CapturedOutput output) {
        JobMaintenance failing = new JobMaintenance(jdbc, clock, properties, transactionManager, purgeSwitch, events) {
            @Override
            long recentFailures() {
                throw new LeakyCountError(LEAKING_MESSAGE);
            }
        };
        JobsHealthIndicator indicator = new JobsHealthIndicator(failing);
        AtomicReference<Health> answered = new AtomicReference<>();
        int start = output.getAll().length();

        Throwable thrown = catchThrowable(() -> answered.set(indicator.health()));

        // A boolean, so that a failure message never repeats the throwable.
        assertThat(thrown == null)
                .as("the Error was not handed on by the health call")
                .isTrue();
        assertThat(answered.get()).isEqualTo(Health.unknown().build());
        String logged = output.getAll().substring(start);
        assertThat(logged).contains("The jobs health check could not read the queue (LeakyCountError)");
        assertOneLineAt(logged, "The jobs health check could not read the queue (", "ERROR");
        assertNothingOfTheThrowable(logged, LeakyCountError.class.getName());
    }

    // ---- helpers ----

    /**
     * Exactly one line holds {@code text}, and it carries the level {@code level} ({@code ERROR} or {@code WARN}) and
     * not the other one.
     */
    private static void assertOneLineAt(String logged, String text, String level) {
        String other = level.equals("ERROR") ? "WARN" : "ERROR";
        List<String> lines = logged.lines().filter(line -> line.contains(text)).toList();
        assertThat(lines).as("lines holding the text").hasSize(1);
        assertThat(lines.getFirst()).contains(level).doesNotContain(other);
    }

    /**
     * Neither marker value, nothing of the message, the thrown class's full name or a stack line in the output (the
     * pattern of {@code JobPollerIT}). Booleans with fixed descriptions, so that a failure never repeats a value.
     */
    private static void assertNothingOfTheThrowable(String logged, String thrownClassFullName) {
        assertThat(logged.contains(LEAKED_PATIENT_CODE))
                .as("a patient-code-shaped value in the log")
                .isFalse();
        assertThat(logged.contains(LEAKED_ACCESSION))
                .as("an accession-shaped value in the log")
                .isFalse();
        assertThat(logged.contains("maintenance failed"))
                .as("the message in the log")
                .isFalse();
        assertThat(logged.contains(thrownClassFullName))
                .as("the full class name in the log")
                .isFalse();
        for (Class<?> type : List.of(JobMaintenanceIT.class, JobMaintenance.class, JobsHealthIndicator.class)) {
            assertThat(logged.contains("at " + type.getName()))
                    .as("a stack line in the log")
                    .isFalse();
        }
    }

    /**
     * No job id (of a kept or a purged row), kind, department, payload, dedupe key or error code in the log: the
     * purge's line holds counts only. The descriptions name what was found, never the value.
     */
    private void assertCountsOnly(String logged, List<UUID> purgedIds) {
        assertThat(logged.contains(KIND)).as("a kind in the log").isFalse();
        assertThat(logged.contains("probe-payload")).as("a payload in the log").isFalse();
        assertThat(logged.contains(DEDUPE_MARKER)).as("a dedupe key in the log").isFalse();
        assertThat(logged.contains(LEAKED_PATIENT_CODE))
                .as("a patient-code-shaped value in the log")
                .isFalse();
        assertThat(logged.contains(ERROR_MARKER)).as("an error code in the log").isFalse();
        assertThat(logged.contains("TEST_FAILURE"))
                .as("an error code in the log")
                .isFalse();
        for (UUID department : List.of(HAEM_CHEM, SEROLOGY, MICRO)) {
            assertThat(logged.contains(department.toString()))
                    .as("a department in the log")
                    .isFalse();
        }
        List<UUID> ids = new ArrayList<>(purgedIds);
        ids.addAll(ids());
        for (UUID id : ids) {
            assertThat(logged.contains(id.toString())).as("a job id in the log").isFalse();
        }
    }

    private Instant ago(Duration age) {
        return T0.minus(age);
    }

    /**
     * One row of {@code status} in {@code department}, with the columns its status has: {@code finished} is
     * {@code finished_at} for {@code DONE} and {@code FAILED}, and {@code created_at} and {@code run_after} for
     * {@code QUEUED} and {@code RUNNING} (whose lease lapsed at that time).
     */
    private UUID row(String status, UUID department, Instant finished) {
        return row(status, department, finished, null, status.equals("FAILED") ? "TEST_FAILURE" : null);
    }

    /** {@link #row(String, UUID, Instant)} with the given dedupe key and {@code last_error} (null for none). */
    private UUID row(String status, UUID department, Instant finished, String dedupeKey, String lastError) {
        UUID id = UuidV7.next();
        boolean finalState = status.equals("DONE") || status.equals("FAILED");
        boolean running = status.equals("RUNNING");
        jdbc.sql("""
                        INSERT INTO job (id, department_id, kind, payload, dedupe_key, status, attempts, run_after,
                                         lease_token, lease_expires_at, last_error, created_at, finished_at)
                        VALUES (:id, :department, :kind, CAST(:payload AS jsonb), :dedupeKey, :status, :attempts,
                                :runAfter, :token, :leaseExpires, :lastError, :createdAt, :finishedAt)
                        """)
                .param("id", id)
                .param("department", department)
                .param("kind", KIND)
                .param("payload", "{\"ref\": \"probe-payload\"}")
                .param("dedupeKey", dedupeKey, Types.VARCHAR)
                .param("status", status)
                .param("attempts", status.equals("QUEUED") ? 0 : 1)
                .param("runAfter", (finalState ? finished.minusSeconds(60) : finished).atOffset(ZoneOffset.UTC))
                .param("token", running ? UUID.randomUUID() : null, Types.OTHER)
                .param(
                        "leaseExpires",
                        running ? finished.atOffset(ZoneOffset.UTC) : null,
                        Types.TIMESTAMP_WITH_TIMEZONE)
                .param("lastError", lastError, Types.VARCHAR)
                .param("createdAt", (finalState ? finished.minusSeconds(60) : finished).atOffset(ZoneOffset.UTC))
                .param(
                        "finishedAt",
                        finalState ? finished.atOffset(ZoneOffset.UTC) : null,
                        Types.TIMESTAMP_WITH_TIMEZONE)
                .update();
        return id;
    }

    private List<UUID> ids() {
        return jdbc.sql("SELECT id FROM job").query(UUID.class).list();
    }

    /**
     * One {@code RETENTION_PURGED} audit row as M4.16a defines it: its {@code diff}'s target, cutoff (read back as an
     * instant), count and source, and whether it has no actor and no department.
     */
    record RetentionRow(
            String target, Instant cutoff, long rows, String source, boolean noActor, boolean noDepartment) {}

    /** The event ids of every {@code RETENTION_PURGED} row now in the table. */
    private Set<UUID> retentionEventIds() {
        return new HashSet<>(jdbc.sql("SELECT event_id FROM audit_event WHERE action = 'RETENTION_PURGED'")
                .query(UUID.class)
                .list());
    }

    /**
     * The {@code RETENTION_PURGED} rows whose event id is not in {@code before}; each also has entity type
     * {@code RETENTION}, no entity and exactly the four keys of M4.16a in its {@code diff}.
     */
    private List<RetentionRow> retentionRowsSince(Set<UUID> before) {
        List<RetentionRow> rows = new ArrayList<>();
        jdbc.sql("""
                        SELECT event_id, entity_type, entity_id IS NULL AS no_entity,
                               (SELECT array_agg(k ORDER BY k) FROM jsonb_object_keys(diff) AS k) AS keys,
                               diff ->> 'target' AS target, diff ->> 'cutoff' AS cutoff,
                               (diff ->> 'rows')::bigint AS row_count, diff ->> 'source' AS source,
                               actor_id IS NULL AS no_actor, department_id IS NULL AS no_department
                          FROM audit_event
                         WHERE action = 'RETENTION_PURGED'
                        """)
                .query((result, rowNumber) -> {
                    if (before.contains(result.getObject("event_id", UUID.class))) {
                        return null;
                    }
                    assertThat(result.getString("entity_type")).isEqualTo("RETENTION");
                    assertThat(result.getBoolean("no_entity")).isTrue();
                    assertThat(List.of((String[]) result.getArray("keys").getArray()))
                            .containsExactly("cutoff", "rows", "source", "target");
                    return new RetentionRow(
                            result.getString("target"),
                            Instant.parse(result.getString("cutoff")),
                            result.getLong("row_count"),
                            result.getString("source"),
                            result.getBoolean("no_actor"),
                            result.getBoolean("no_department"));
                })
                .list()
                .forEach(row -> {
                    if (row != null) {
                        rows.add(row);
                    }
                });
        return rows;
    }
}
