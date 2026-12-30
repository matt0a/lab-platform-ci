package gy.gov.moh.nphrl.labplatform.jobs.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import gy.gov.moh.nphrl.labplatform.LoggingPins;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.jobs.JobHandler;
import gy.gov.moh.nphrl.labplatform.jobs.JobOutcome;
import gy.gov.moh.nphrl.labplatform.jobs.JobQueue;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * The background worker (main-application plan M2.7, with Amendment 11, Change 3): the one test context in which it is
 * switched on. Every other context that starts the application has {@code labplatform.jobs.worker.enabled=false}.
 *
 * <p><b>Its own small context</b>, like {@code JobRunnerIT}'s: a {@code @DataJpaTest} slice on its own PostgreSQL 17
 * container, with the application's Jackson configuration, {@code JobsConfiguration} (which enables scheduling),
 * {@code JdbcJobQueue}, the real {@link JobPoller} (imported, so its {@code @ConditionalOnProperty} is evaluated: the
 * switch is on here and the interval is {@value #INTERVAL}) and a runner. The runner is the real {@link JobRunner}
 * with two test handlers; the subclass {@link ArmedRunner} only adds the means to make one run throw before it starts.
 * The queue's clock is the system clock, so a queued job is due at once. The context is closed after the class
 * ({@code @DirtiesContext}), so the worker does not go on polling while later test classes run.
 *
 * <ul>
 *   <li>A queued job is run without any manual drain.
 *   <li>A run whose batch throws an exception, or an {@code Error}, is survived: the poller logs the throwable's simple
 *       class name only, nothing of its message or its stack, and the next run runs a queued job.
 *   <li>A run in which a handler throws an {@link AssertionError} whose message holds a patient-code-shaped and an
 *       accession-shaped value (synthetic): with the root logger and every parent of the transaction and data loggers
 *       at TRACE, the captured output holds the class name and neither value, and the next run runs a queued job.
 * </ul>
 */
@DataJpaTest(
        properties = {"labplatform.jobs.worker.enabled=true", "labplatform.jobs.poll-interval=" + JobPollerIT.INTERVAL})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@Import({
    TestcontainersConfiguration.class,
    JobsConfiguration.class,
    JdbcJobQueue.class,
    JobPoller.class,
    JobPollerIT.Beans.class
})
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext
class JobPollerIT {

    static final String INTERVAL = "PT0.1S";

    private static final Duration WAIT = Duration.ofSeconds(30);

    static final String DONE = "poller-it-done";
    static final String ERROR = "poller-it-error";

    /** Shaped like a patient code and an accession number (synthetic): must never reach the log. */
    static final String LEAKED_PATIENT_CODE = "P-7F3K9Q";

    static final String LEAKED_ACCESSION = "NPHRL-261116-0042";

    static final String LEAKING_MESSAGE =
            "poll failed for " + LEAKED_PATIENT_CODE + " / " + LEAKED_ACCESSION + " (test only)";

    /** The poller's line for a run that threw, up to the class name. */
    private static final String FAILED_RUN = "A run of the job worker failed (";

    /** The payload of every test job: a reference the handlers record. */
    record Probe(UUID ref) {}

    /** An exception thrown by a whole run, with a class name found nowhere else. */
    static final class LeakyRunException extends RuntimeException {
        LeakyRunException(String message) {
            super(message);
        }
    }

    /** An error thrown by a whole run, with a class name found nowhere else. */
    static final class LeakyRunError extends Error {
        LeakyRunError(String message) {
            super(message);
        }
    }

    /** What the handlers saw, and the error the {@code ERROR} handler throws. */
    static final class Recorder {

        final AtomicInteger doneCalls = new AtomicInteger();
        final AtomicInteger errorCalls = new AtomicInteger();
        final AtomicReference<Error> errorToThrow = new AtomicReference<>();

        void reset() {
            doneCalls.set(0);
            errorCalls.set(0);
            errorToThrow.set(null);
        }
    }

    /** A test handler: its kind and what it does. */
    record ScriptedHandler(String kind, Function<Probe, JobOutcome> body) implements JobHandler<Probe> {

        @Override
        public Set<Permission> taskPermissions() {
            return Set.of(Permission.ALERT_READ);
        }

        @Override
        public Class<Probe> payloadType() {
            return Probe.class;
        }

        @Override
        public JobOutcome handle(Probe payload) {
            return body.apply(payload);
        }
    }

    /**
     * The real runner; a run can be armed to throw before it starts (a stand-in for any failure of a whole run). Each
     * run first records, on the poller's own thread, whether an access scope was open when the poller called it.
     */
    static final class ArmedRunner extends JobRunner {

        final AtomicReference<Throwable> nextRunThrows = new AtomicReference<>();
        final AtomicInteger runs = new AtomicInteger();

        /** Whether an access scope was open when the latest run began; null until a run after {@link #resetScope}. */
        final AtomicReference<Boolean> scopeOpenAtLatestRun = new AtomicReference<>();

        /** How many runs since {@link #resetScope} began with an access scope open. */
        final AtomicInteger runsInAScope = new AtomicInteger();

        ArmedRunner(
                JdbcJobQueue queue,
                List<JobHandler<?>> handlers,
                JsonMapper json,
                PlatformTransactionManager transactionManager,
                JobsProperties properties) {
            super(queue, handlers, json, transactionManager, properties);
        }

        void resetScope() {
            scopeOpenAtLatestRun.set(null);
            runsInAScope.set(0);
        }

        @Override
        int runBatch(int max) {
            // Before anything else, and before the real runner (which itself refuses to claim inside a scope).
            boolean scopeOpen = AccessContextHolder.current().isPresent();
            if (scopeOpen) {
                runsInAScope.incrementAndGet();
            }
            scopeOpenAtLatestRun.set(scopeOpen);
            runs.incrementAndGet();
            Throwable armed = nextRunThrows.getAndSet(null);
            if (armed instanceof RuntimeException exception) {
                throw exception;
            }
            if (armed instanceof Error error) {
                throw error;
            }
            return super.runBatch(max);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Beans {

        @Bean
        Recorder recorder() {
            return new Recorder();
        }

        @Bean
        ArmedRunner armedRunner(
                JdbcJobQueue queue,
                Recorder recorder,
                JsonMapper json,
                PlatformTransactionManager transactionManager,
                JobsProperties properties) {
            List<JobHandler<?>> handlers = List.of(
                    new ScriptedHandler(DONE, probe -> {
                        recorder.doneCalls.incrementAndGet();
                        return JobOutcome.done();
                    }),
                    new ScriptedHandler(ERROR, probe -> {
                        recorder.errorCalls.incrementAndGet();
                        throw recorder.errorToThrow.get();
                    }));
            return new ArmedRunner(queue, handlers, json, transactionManager, properties);
        }
    }

    @Autowired
    private ApplicationContext context;

    @Autowired
    private JdbcJobQueue queue;

    @Autowired
    private ArmedRunner runner;

    @Autowired
    private Recorder recorder;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JobsProperties properties;

    private TransactionTemplate transaction;

    @BeforeEach
    void startClean() {
        transaction = new TransactionTemplate(transactionManager);
        runner.nextRunThrows.set(null);
        runner.resetScope();
        recorder.reset();
        jdbc.sql("DELETE FROM job").update();
    }

    @AfterEach
    void disarm() {
        runner.nextRunThrows.set(null);
    }

    @Test
    void theWorkerIsOnHereWithTheShortInterval() {
        assertThat(properties.worker().enabled()).isTrue();
        assertThat(properties.pollInterval()).isEqualTo(Duration.parse(INTERVAL));
        assertThat(context.getBeanNamesForType(JobPoller.class)).hasSize(1);
        int before = runner.runs.get();
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(runner.runs.get())
                        .as("runs follow one another without anyone calling them")
                        .isGreaterThan(before + 2));
        // Recorded on the poller's thread as each run began: the poller opens no access scope around a run. Checked
        // here too, where no job has to finish first, so a scope opened by the poller is named directly.
        assertThat(runner.runsInAScope).as("runs that began in an access scope").hasValue(0);
        assertThat(runner.scopeOpenAtLatestRun.get()).isFalse();
    }

    @Test
    void aQueuedJobIsRunWithoutAManualDrain() {
        UUID id = enqueue(DONE);

        await().atMost(WAIT).untilAsserted(() -> assertThat(status(id)).isEqualTo("DONE"));
        assertThat(recorder.doneCalls).hasValue(1);
    }

    @Test
    void aRunWhoseBatchThrowsAnExceptionIsSurvivedAndOnlyItsClassNameIsLogged(CapturedOutput output) {
        int start = output.getAll().length();
        runner.nextRunThrows.set(new LeakyRunException(LEAKING_MESSAGE));

        await().atMost(WAIT)
                .untilAsserted(
                        () -> assertThat(output.getAll().substring(start)).contains(FAILED_RUN + "LeakyRunException)"));
        assertThat(runner.nextRunThrows.get()).as("the armed run happened").isNull();

        UUID next = enqueue(DONE);
        await().atMost(WAIT).untilAsserted(() -> assertThat(status(next)).isEqualTo("DONE"));
        assertNothingOfTheThrowable(output.getAll().substring(start), LeakyRunException.class.getName());
    }

    @Test
    void aRunWhoseBatchThrowsAnErrorIsSurvivedAndOnlyItsClassNameIsLogged(CapturedOutput output) {
        int start = output.getAll().length();
        runner.nextRunThrows.set(new LeakyRunError(LEAKING_MESSAGE));

        await().atMost(WAIT)
                .untilAsserted(
                        () -> assertThat(output.getAll().substring(start)).contains(FAILED_RUN + "LeakyRunError)"));

        UUID next = enqueue(DONE);
        await().atMost(WAIT).untilAsserted(() -> assertThat(status(next)).isEqualTo("DONE"));
        assertNothingOfTheThrowable(output.getAll().substring(start), LeakyRunError.class.getName());
    }

    /**
     * Amendment 11, Change 3: a handler's {@link AssertionError} leaves {@code runBatch} (M2.6) and reaches the poller;
     * at TRACE nothing of it is logged but its class name, and the next run runs a queued job.
     */
    @Test
    void aHandlersAssertionErrorIsSurvivedAndNothingOfItsMessageIsLoggedAtTrace(CapturedOutput output) {
        recorder.errorToThrow.set(new AssertionError(LEAKING_MESSAGE));
        int start = output.getAll().length();

        atTrace(() -> {
            UUID failing = enqueue(ERROR);
            await().atMost(WAIT)
                    .untilAsserted(() ->
                            assertThat(output.getAll().substring(start)).contains(FAILED_RUN + "AssertionError)"));
            assertThat(recorder.errorCalls).hasValue(1);
            assertThat(status(failing))
                    .as("the batch stopped at the Error; the job is claimed again after its lease")
                    .isEqualTo("RUNNING");

            UUID next = enqueue(DONE);
            await().atMost(WAIT).untilAsserted(() -> assertThat(status(next)).isEqualTo("DONE"));
        });

        // Recorded on the poller's thread as each run began (the test thread's scope says nothing about the poller).
        assertThat(runner.scopeOpenAtLatestRun.get())
                .as("a run began during this test")
                .isNotNull();
        assertThat(runner.scopeOpenAtLatestRun.get())
                .as("a scope open when the latest run began")
                .isFalse();
        assertThat(runner.runsInAScope).as("runs that began in an access scope").hasValue(0);
        assertNothingOfTheThrowable(output.getAll().substring(start), AssertionError.class.getName());
    }

    // ---- helpers ----

    /** Neither value, nothing of the message, and no stack trace of the thrown class, in the output. */
    private static void assertNothingOfTheThrowable(String logged, String thrownClassFullName) {
        assertThat(logged).as("something was logged").isNotBlank();
        assertThat(logged)
                .doesNotContain(LEAKED_PATIENT_CODE)
                .doesNotContain(LEAKED_ACCESSION)
                .doesNotContain("poll failed")
                .doesNotContain(thrownClassFullName)
                .doesNotContain("at " + JobPollerIT.class.getName())
                .doesNotContain("at " + JobPoller.class.getName());
    }

    /** Runs {@code work} with the root logger and every parent of the transaction and data loggers at TRACE. */
    private static void atTrace(Runnable work) {
        LoggingSystem loggingSystem = LoggingSystem.get(JobPollerIT.class.getClassLoader());
        try (LoggingPins.Raised raised = LoggingPins.raise(
                loggingSystem,
                Map.of(
                        "org.springframework", LogLevel.TRACE,
                        "org.springframework.scheduling", LogLevel.TRACE,
                        "org.springframework.transaction", LogLevel.TRACE,
                        "org.springframework.transaction.support", LogLevel.TRACE,
                        "org.springframework.orm", LogLevel.TRACE,
                        "org.springframework.orm.jpa", LogLevel.TRACE,
                        "org.springframework.jdbc", LogLevel.TRACE,
                        "org.hibernate", LogLevel.TRACE,
                        "com.zaxxer.hikari", LogLevel.TRACE,
                        "gy.gov.moh.nphrl.labplatform", LogLevel.TRACE))) {
            raised.also(LoggingSystem.ROOT_LOGGER_NAME, LogLevel.TRACE);
            work.run();
        }
    }

    /** Enqueues one job as a producer does: in a task scope of the department, in a transaction. */
    private UUID enqueue(String kind) {
        JobQueue port = queue;
        UUID department = SeededDepartments.SEROLOGY_ID;
        return AccessContextHolder.callInDepartmentTask(
                department,
                "poller-it-enqueue",
                Set.of(Permission.ALERT_READ),
                () -> transaction.execute(status -> port.enqueue(department, kind, new Probe(UUID.randomUUID()), null)
                        .orElseThrow()));
    }

    private String status(UUID id) {
        return jdbc.sql("SELECT status FROM job WHERE id = :id")
                .param("id", id)
                .query(String.class)
                .single();
    }
}
