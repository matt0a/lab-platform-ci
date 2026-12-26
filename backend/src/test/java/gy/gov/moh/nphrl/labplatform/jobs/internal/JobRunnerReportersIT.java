package gy.gov.moh.nphrl.labplatform.jobs.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import ch.qos.logback.classic.Level;
import com.zaxxer.hikari.HikariDataSource;
import gy.gov.moh.nphrl.labplatform.FailingDataSource;
import gy.gov.moh.nphrl.labplatform.FailingDataSource.Seam;
import gy.gov.moh.nphrl.labplatform.ReporterWindow;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.TransactionSeams;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.jobs.JobHandler;
import gy.gov.moh.nphrl.labplatform.jobs.JobOutcome;
import gy.gov.moh.nphrl.labplatform.jobs.JobQueue;
import gy.gov.moh.nphrl.labplatform.jobs.JobsClock;
import gy.gov.moh.nphrl.labplatform.shared.logging.MarkerAssertions;
import gy.gov.moh.nphrl.labplatform.shared.logging.SyntheticMarkers;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The reporters, one by one: the job runner (main-application plan M2.6e with Amendment 13, correction 6, step M2.6e3;
 * review unit M2-U2b). Case 13, KIND E: the runner's own line is the reporter. On M2.6d1's harness:
 * {@link FailingDataSource} below the pool of a small context like {@code JobRunnerIT}'s (a {@code @DataJpaTest} slice
 * on its own PostgreSQL 17 container with the queue, the runner and this test's handlers, its per-test transaction
 * switched off), the library loggers at TRACE from the start, one {@link ReporterWindow} per case. Each handler arms its
 * own failure from inside its transaction, on the test's thread, so that exactly the handler transaction's commit or
 * rollback fails, not the claim's. Control section 13a of {@code UnprotectedControlIT} (same step) runs case 13a's seam
 * without the protections, through {@link ControlJobs}.
 *
 * <ul>
 *   <li>(a) A handler succeeds and {@code Connection.commit()} of its transaction fails: the job is not {@code DONE}
 *       (it stays claimed until its lease lapses), the handler's write is gone, the runner's line holds the job's id, its
 *       kind and a class name, and the next job runs.
 *   <li>(b) A handler throws an {@link AssertionError} with the values and {@code Connection.rollback()} of its
 *       transaction fails: {@code runBatch} throws the same object, the next job was neither claimed nor run (one
 *       claim per job, plan S5.J), the job's state is what the claim left, and the runner's one line for the
 *       completion's failure is there.
 * </ul>
 *
 * <p><b>Every window</b> asserts the harness event of rule (v) (counted, then absent: {@link ReporterWindow#read}),
 * that it holds none of the three values ({@code MarkerAssertions.lacks} with {@link SyntheticMarkers#REPORTER_VALUES},
 * the constant control section 13a's {@code holds} uses) and no line below INFO from a logger outside the application.
 *
 * <p><b>The rows of correction 6's classification for case 13, and where each is asserted:</b>
 *
 * <ul>
 *   <li><b>13: the values in the runner's own lines: "(ii) no emitter".</b> Source: {@code JobRunner} writes four
 *       lines, each with the job's id, its kind and either a constant code, an attempt number, a delay or a simple class
 *       name: {@code runBatch}'s per-job catch (lines 144-149), the missing handler (line 166), the completion that failed
 *       after a held {@code Error} (lines 194-198), and {@code recordFailure}'s two (lines 229 and 234, whose code is a
 *       constant or a class name by the writers' rule, {@code codeOf}). It never logs an exception, a message or a
 *       payload, and the transaction callback catches every throwable of the handler (lines 177-188), so the transaction
 *       infrastructure never receives one. (On the trial combination with unit M2-U3, {@code wip/combine-1}, the two
 *       class names go through {@code FailureNames.simpleName}, which returns the simple name or the fixed
 *       {@code anonymous class}; nothing else differs.) Evidence, asserted: in each case the runner's line is there and
 *       matches its fixed form, with the job's id, its kind and one Java identifier in brackets; and the window holds no
 *       value.
 *   <li><b>13a: {@value #ROLLBACK_AFTER_COMMIT_EXCEPTION}</b> (spring-tx 7.0.10,
 *       {@code AbstractPlatformTransactionManager.doRollbackOnCommitException}, line 957, DEBUG on
 *       {@code JpaTransactionManager}, the commit's translated exception attached, whose message and cause hold the
 *       injected failure's): <b>"(i) the floor, and the appender"</b>. Protected window: the fixed wording absent.
 *       <b>Control: section 13a</b> of {@code UnprotectedControlIT}, the SAME seam: the real {@code JobRunner} claims one
 *       job of {@link ControlJobs}' kind, whose handler writes a probe row, arms {@code Connection.commit()} to fail
 *       with {@value #COMMIT_STATE} and returns {@code done}; the commit seam is counted once and line 957 is asserted
 *       with {@link SyntheticMarkers#REPORTER_VALUES}, the constant of this window's absence. Path: the failed physical
 *       commit makes Hibernate throw a {@code TransactionException} with the commit's {@code SQLException} as its cause,
 *       which {@code JpaTransactionManager.doCommit} translates into a {@code DataAccessException}; {@code processCommit}
 *       takes the catch at line 824 and calls {@code doRollbackOnCommitException} (the path correction 6 settles for case
 *       3a). Checked for this path: with only the commit failing, Hibernate's own rollback attempt succeeds and
 *       {@code HHH100038} is not written; {@code TransactionTemplate.execute} calls {@code commit} at line 150, outside
 *       the callback's {@code try} (lines 136-148), so line 163 ({@code rollbackOnException}) is not reached either.
 *   <li><b>13b: Spring's and Hibernate's lines on the rollback-only completion whose rollback fails: "(ii) no emitter,
 *       settled from the sources".</b> Evidence, asserted: the rollback seam counted once, the runner's one line present,
 *       the {@code Error} rethrown (the same object). Source: {@code TransactionTemplate.execute} commits a callback that
 *       returned, so {@code rollbackOnException} (line 163, DEBUG, and the ERROR lines 168 and 173) is not called;
 *       {@code commit} goes to {@code processRollback} ({@code AbstractPlatformTransactionManager}, line 892:
 *       {@code Initiating transaction rollback}, no exception); {@code JpaTransactionManager.doRollback} (spring-orm
 *       7.0.10, lines 570-596) logs only its fixed DEBUG line and throws; Hibernate 7.4.13's
 *       {@code AbstractLogicalConnectionImplementor.rollback} (lines 136-151) throws {@code TransactionException} without
 *       logging, and {@code TransactionImpl} (lines 116 and 122) logs no exception. It would emit if a later Spring
 *       logged the rollback's failure, or if the runner's callback threw. The template's two wordings,
 *       {@value #ROLLBACK_ON_APPLICATION_EXCEPTION} and {@value #APPLICATION_OVERRIDDEN}, are asserted absent (the second
 *       is an ERROR line the floor would let through).
 *   <li><b>13, 13a, 13b: the floor: "(i)"</b>. The harness event of rule (v) in each window; control section 13a opens
 *       with it, like every section.
 * </ul>
 *
 * <p><b>A poller (unit M2-U3).</b> On this branch the application has no job poller. On the trial combination with
 * unit M2-U3 ({@code wip/combine-1}) the worker exists only while {@code labplatform.jobs.worker.enabled} is true;
 * this slice imports no {@code JobPoller} and sets the switch off as well, as that unit's {@code JobRunnerIT} does, so
 * nothing else claims the jobs of a case. On this branch the key binds to nothing and is ignored.
 */
@DataJpaTest(
        showSql = false,
        properties = {
            "logging.level.root=TRACE",
            "logging.level.org.springframework=TRACE",
            "logging.level.org.hibernate=TRACE",
            "logging.level.com.zaxxer.hikari=TRACE",
            "logging.level.org.postgresql=TRACE",
            "logging.level.org.apache=TRACE",
            "labplatform.jobs.worker.enabled=false"
        })
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@Import({
    TestcontainersConfiguration.class,
    FailingDataSource.Wiring.class,
    JobsConfiguration.class,
    JdbcJobQueue.class,
    JobRunner.class,
    JobRunnerReportersIT.Handlers.class
})
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext
class JobRunnerReportersIT {

    static final Instant T0 = Instant.parse("2026-12-01T12:00:00Z");

    static final UUID DEPARTMENT = SeededDepartments.SEROLOGY_ID;

    /*
     * The kinds hold no run of nine characters of the plain note (privacy review of M2-U2b, note 1: a window's
     * holdsNoValue refuses any): the runner opens each job's scope as "job-" + kind, and AccessContextHolder writes that
     * reason at DEBUG inside the window, so a kind beginning "reporter" would put the note's run "-reporter" there.
     */
    static final String COMMIT_FAILS = "runner-case-commit-fails";
    static final String ERROR_ROLLBACK_FAILS = "runner-case-error-rollback-fails";
    static final String NEXT = "runner-case-next";

    /** Case 13a's state: a serialization failure, which HikariCP does not treat as a broken connection. */
    static final String COMMIT_STATE = TransactionSeams.COMMIT_STATE;

    static final String ROLLBACK_STATE = TransactionSeams.ROLLBACK_STATE;

    static final String RUNNER = JobRunner.class.getName();

    static final String JPA_TRANSACTION_MANAGER = "org.springframework.orm.jpa.JpaTransactionManager";
    static final String TRANSACTION_TEMPLATE = "org.springframework.transaction.support.TransactionTemplate";

    /** spring-tx 7.0.10, {@code AbstractPlatformTransactionManager.doRollbackOnCommitException}, line 957 (DEBUG). */
    static final String ROLLBACK_AFTER_COMMIT_EXCEPTION = "Initiating transaction rollback after commit exception";

    /** spring-tx 7.0.10, {@code TransactionTemplate.rollbackOnException}, line 163 (DEBUG). */
    static final String ROLLBACK_ON_APPLICATION_EXCEPTION = "Initiating transaction rollback on application exception";

    /** spring-tx 7.0.10, {@code TransactionTemplate.rollbackOnException}, lines 168 and 173 (ERROR). */
    static final String APPLICATION_OVERRIDDEN = "Application exception overridden by rollback exception";

    /** The runner's per-job line ({@code JobRunner.runBatch}, lines 144-149). */
    static final String COULD_NOT_BE_FINISHED = "could not be finished";

    /** The runner's line after a held {@code Error} whose completion failed ({@code JobRunner.run}, lines 194-198). */
    static final String COULD_NOT_BE_COMPLETED = "the transaction after the handler's error could not be completed";

    /** The payload of every job of this test: the reference of the probe row a handler writes. */
    record Probe(UUID ref) {}

    /**
     * The {@code Error} case 13b's handler throws: an {@link AssertionError} whose message is the values, made through
     * {@link MarkerAssertions#exception} (which needs a public {@code (String)} constructor; {@code AssertionError} has
     * none of its own).
     */
    public static final class HandlerError extends AssertionError {

        public HandlerError(String message) {
            super(message, null);
        }
    }

    /** The queue's clock, moved by the tests so that the claim order is fixed. */
    static final class ReportersClock implements JobsClock {

        private volatile Instant now = T0;

        @Override
        public Instant now() {
            return now;
        }

        void set(Instant instant) {
            now = instant;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }
    }

    /** What the handlers did, in order, and the error the throwing one threw. */
    static final class Calls {

        final List<String> kinds = new CopyOnWriteArrayList<>();
        final AtomicReference<HandlerError> error = new AtomicReference<>();

        void reset() {
            kinds.clear();
            error.set(null);
        }
    }

    record ScriptedHandler(String kind, Set<Permission> taskPermissions, Function<Probe, JobOutcome> body)
            implements JobHandler<Probe> {

        @Override
        public Class<Probe> payloadType() {
            return Probe.class;
        }

        @Override
        public JobOutcome handle(Probe payload) {
            return body.apply(payload);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Handlers {

        @Bean
        @Primary
        ReportersClock reportersClock() {
            return new ReportersClock();
        }

        @Bean
        Calls reporterCalls() {
            return new Calls();
        }

        /**
         * Case 13a: writes a probe row, arms the failure of its own transaction's commit and succeeds, through
         * {@link ControlJobs#commitFails}, the body control section 13a's handler runs too.
         */
        @Bean
        ScriptedHandler commitFailsHandler(Calls calls, FailingDataSource.Control control, JdbcClient jdbc) {
            return new ScriptedHandler(COMMIT_FAILS, Set.of(Permission.ALERT_READ), probe -> {
                calls.kinds.add(COMMIT_FAILS);
                return ControlJobs.commitFails(control, jdbc, probe.ref());
            });
        }

        /** Case 13b: arms the failure of its own transaction's rollback, then throws an {@code Error} with the values. */
        @Bean
        ScriptedHandler errorRollbackFailsHandler(Calls calls, FailingDataSource.Control control) {
            return new ScriptedHandler(ERROR_ROLLBACK_FAILS, Set.of(Permission.ALERT_READ), probe -> {
                calls.kinds.add(ERROR_ROLLBACK_FAILS);
                control.fail(Seam.CONNECTION_ROLLBACK, ROLLBACK_STATE, 1);
                HandlerError error = MarkerAssertions.exception(HandlerError.class, SyntheticMarkers.REPORTER_VALUES);
                calls.error.set(error);
                throw error;
            });
        }

        @Bean
        ScriptedHandler nextHandler(Calls calls) {
            return new ScriptedHandler(NEXT, Set.of(Permission.ALERT_READ), probe -> {
                calls.kinds.add(NEXT);
                return JobOutcome.done();
            });
        }
    }

    @Autowired
    private JdbcJobQueue queue;

    @Autowired
    private JobRunner runner;

    @Autowired
    private Calls calls;

    @Autowired
    private ReportersClock clock;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private FailingDataSource.Control control;

    @Autowired
    private DataSource dataSource;

    /** An empty queue and probe table, the clock at {@link #T0}, the harness bound to this thread with nothing armed. */
    @BeforeEach
    void startClean() throws SQLException {
        assertThat(dataSource.unwrap(HikariDataSource.class).getDataSource())
                .as("the pool's connections come from the failing data source")
                .isInstanceOf(FailingDataSource.class);
        TransactionSeams.createProbeTable(jdbc);
        jdbc.sql("DELETE FROM reporter_probe").update();
        jdbc.sql("DELETE FROM job").update();
        clock.set(T0);
        calls.reset();
        control.reset();
    }

    @AfterEach
    void releaseTheHarness() {
        ReporterWindow.detachAll();
        control.release();
    }

    @AfterAll
    static void putTheLevelsBack() {
        ReporterWindow.restoreLevels();
    }

    @Test
    void case13aAHandlersCommitFailsAndTheNextJobRuns(CapturedOutput output) {
        UUID ref = UUID.randomUUID();
        UUID failing = enqueue(COMMIT_FAILS, ref);
        clock.advance(Duration.ofSeconds(1));
        UUID next = enqueue(NEXT, UUID.randomUUID());
        clock.advance(Duration.ofSeconds(1));

        int claimed;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 13a")) {
            claimed = runner.runBatch(10);
            closed = window.read();
        }

        assertThat(claimed).isEqualTo(2);
        assertThat(control.injections(Seam.CONNECTION_COMMIT))
                .as("the handler transaction's commit")
                .isOne();
        assertThat(calls.kinds).as("the next job ran after the failed one").containsExactly(COMMIT_FAILS, NEXT);
        Row failed = row(failing);
        assertThat(failed.status())
                .as("the failed job is not DONE: it stays claimed")
                .isEqualTo("RUNNING");
        assertThat(failed.leaseToken()).isNotNull();
        assertThat(failed.finishedAt()).isNull();
        assertThat(TransactionSeams.probeExists(jdbc, ref))
                .as("the handler's write did not commit")
                .isFalse();
        assertThat(row(next).status()).isEqualTo("DONE");
        // Row 13: the runner's own line, its fixed form only.
        List<ReporterWindow.Event> lines = closed.hasReporterLine(RUNNER, Level.WARN, COULD_NOT_BE_FINISHED);
        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst().message())
                .contains(failing.toString())
                .contains("(" + COMMIT_FAILS + ")")
                .matches("Job \\S+ \\(\\S+\\) could not be finished \\([A-Za-z_$][A-Za-z0-9_$]*\\); it is claimed again"
                        + " after its lease");
        // Row 13a: line 957, by its fixed wording (the floor); control section 13a shows it with the values.
        closed.hasNoLine(JPA_TRANSACTION_MANAGER, ROLLBACK_AFTER_COMMIT_EXCEPTION)
                .holdsNoValue(SyntheticMarkers.REPORTER_VALUES)
                .holdsNoLibraryLineBelowInfo();
    }

    @Test
    void case13bAnErrorWhoseRollbackFailsLeavesTheBatch(CapturedOutput output) {
        UUID failing = enqueue(ERROR_ROLLBACK_FAILS, UUID.randomUUID());
        clock.advance(Duration.ofSeconds(1));
        UUID next = enqueue(NEXT, UUID.randomUUID());
        clock.advance(Duration.ofSeconds(1));

        Throwable thrown;
        ReporterWindow.Closed closed;
        try (ReporterWindow window = ReporterWindow.open(output, "case 13b")) {
            thrown = catchThrowable(() -> runner.runBatch(10));
            closed = window.read();
        }

        // Row 13b's evidence: the handler threw, the rollback seam counted once, the same Error out of runBatch.
        assertThat(calls.error.get()).as("the handler threw").isNotNull();
        assertThat(thrown).as("runBatch throws the same object").isSameAs(calls.error.get());
        assertThat(control.injections(Seam.CONNECTION_ROLLBACK))
                .as("the handler transaction's rollback")
                .isOne();
        assertThat(calls.kinds).as("no later handler ran").containsExactly(ERROR_ROLLBACK_FAILS);
        Row claimedOnly = row(failing);
        assertThat(claimedOnly.status()).as("as the claim left it").isEqualTo("RUNNING");
        assertThat(claimedOnly.attempts()).isOne();
        assertThat(claimedOnly.leaseToken()).isNotNull();
        assertThat(claimedOnly.lastError()).isNull();
        assertThat(claimedOnly.finishedAt()).isNull();
        // One claim per job (plan S5.J): the batch stopped at the Error before it claimed the next job.
        Row neverClaimed = row(next);
        assertThat(neverClaimed.status()).as("the next job was never claimed").isEqualTo("QUEUED");
        assertThat(neverClaimed.attempts()).isZero();
        assertThat(neverClaimed.leaseToken()).isNull();
        assertThat(neverClaimed.lastError()).isNull();
        assertThat(neverClaimed.finishedAt()).isNull();
        List<ReporterWindow.Event> lines = closed.hasReporterLine(RUNNER, Level.WARN, COULD_NOT_BE_COMPLETED);
        assertThat(lines)
                .as("the runner's one line for the completion's failure")
                .hasSize(1);
        assertThat(lines.getFirst().message())
                .contains(failing.toString())
                .contains("(" + ERROR_ROLLBACK_FAILS + ")")
                .matches(".*could not be completed \\([A-Za-z_$][A-Za-z0-9_$]*\\)");
        assertThat(lines.getFirst().throwableClassNames())
                .as("nothing attached")
                .isEmpty();
        // "(ii) no emitter": the template's lines, by their fixed wording (see the class comment).
        closed.hasNoLine(TRANSACTION_TEMPLATE, ROLLBACK_ON_APPLICATION_EXCEPTION)
                .hasNoLine(TRANSACTION_TEMPLATE, APPLICATION_OVERRIDDEN)
                .holdsNoValue(SyntheticMarkers.REPORTER_VALUES)
                .holdsNoLibraryLineBelowInfo();
    }

    // ---- helpers ----

    /** Enqueues one job as a producer does: in a task scope of the department, in a transaction. */
    private UUID enqueue(String kind, UUID ref) {
        JobQueue port = queue;
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        return AccessContextHolder.callInDepartmentTask(
                DEPARTMENT,
                "runner-cases-enqueue",
                Set.of(Permission.ALERT_READ),
                () -> transaction.execute(status ->
                        port.enqueue(DEPARTMENT, kind, new Probe(ref), null).orElseThrow()));
    }

    private record Row(String status, int attempts, UUID leaseToken, Object finishedAt, String lastError) {}

    private Row row(UUID id) {
        return jdbc.sql("SELECT status, attempts, lease_token, finished_at, last_error FROM job WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> new Row(
                        rs.getString("status"),
                        rs.getInt("attempts"),
                        rs.getObject("lease_token", UUID.class),
                        rs.getObject("finished_at"),
                        rs.getString("last_error")))
                .single();
    }
}
