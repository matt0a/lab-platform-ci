package gy.gov.moh.nphrl.labplatform.jobs.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.LoggingPins;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.jobs.JobHandler;
import gy.gov.moh.nphrl.labplatform.jobs.JobOutcome;
import gy.gov.moh.nphrl.labplatform.jobs.JobQueue;
import gy.gov.moh.nphrl.labplatform.jobs.JobsClock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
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
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Running a job (main-application plan M2.6, with Amendment 9): trusted permissions, scoped dispatch, retry and give
 * up, through the real {@link JobRunner}, {@link JdbcJobQueue} and {@link AccessContextHolder}.
 *
 * <p><b>Its own small context</b> (memory of this laptop): a {@code @DataJpaTest} slice on its own PostgreSQL 17
 * container (Flyway, JPA, the {@code JdbcClient}, the transaction manager), with the application's Jackson
 * configuration, the queue's {@code JobsConfiguration} (its settings at their defaults: a 5-minute lease, 5 attempts),
 * {@code JdbcJobQueue}, {@code JobRunner}, a {@code @Primary} mutable {@link JobsClock} and this test's handler beans. No
 * web layer, seed, rollups or QC backfill. The slice's per-test transaction is switched off: a job's scope must open
 * before any transaction. The access scopes are the real ones: {@code AccessContextHolder} is static and the task scope
 * is the application's {@code AccessContext.forDepartmentTask}, so the permission checks below are the application's.
 * Each test starts with an empty queue and probe table and the clock at {@link #T0}.
 *
 * <p>Startup refusals are tested on the runner's constructor, which is what fails the application's start.
 */
@DataJpaTest(properties = "labplatform.jobs.worker.enabled=false")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@Import({
    TestcontainersConfiguration.class,
    JobsConfiguration.class,
    JdbcJobQueue.class,
    JobRunner.class,
    JobRunnerIT.Handlers.class
})
@ExtendWith(OutputCaptureExtension.class)
class JobRunnerIT {

    static final Instant T0 = Instant.parse("2026-12-01T12:00:00Z");

    static final UUID HAEM_CHEM = SeededDepartments.HAEM_CHEM_ID;
    static final UUID SEROLOGY = SeededDepartments.SEROLOGY_ID;

    static final String DONE = "runner-it-done";
    static final String SKIPPED = "runner-it-skipped";
    static final String PERMISSIONS = "runner-it-permissions";
    static final String THROWS = "runner-it-throws";
    static final String NULL_OUTCOME = "runner-it-null-outcome";
    static final String LEAKY = "runner-it-leaky";
    static final String LEAKY_CODE = "runner-it-leaky-code";
    static final String LEAKY_ACCESSION = "runner-it-leaky-accession";
    static final String ANONYMOUS = "runner-it-anonymous";
    static final String BLOCKING = "runner-it-blocking";
    static final String BLOCKING_THROWS = "runner-it-blocking-throws";
    static final String LEAKY_TRACE = "runner-it-leaky-trace";
    static final String ERROR = "runner-it-error";
    static final String BATCH = "runner-it-batch";
    static final String UNKNOWN = "runner-it-unknown";

    /** A kind of exactly 60 characters: its scope reason, {@code "job-" + kind}, has 64. */
    static final String LONGEST = "runner-it-longest-" + "k".repeat(60 - "runner-it-longest-".length());

    /** Shaped like a patient code and an accession number (synthetic): must never reach the row or the log. */
    static final String LEAKED_PATIENT_CODE = "P-7F3K9Q";

    static final String LEAKED_ACCESSION = "NPHRL-261116-0042";

    private static final Duration LEASE = Duration.ofMinutes(5);

    /** The payload of every test job: a reference the handlers record, and whether a batch job must fail. */
    record Probe(UUID ref, boolean fail) {}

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

        void advance(Duration duration) {
            now = now.plus(duration);
        }
    }

    /** What the handlers saw: the calls per kind (payload references) and the access contexts. */
    static final class Recorder {

        final Map<String, List<UUID>> calls = new ConcurrentHashMap<>();
        final List<AccessContext> contexts = new CopyOnWriteArrayList<>();
        /** Each call's payload reference to the department of the scope it ran in. */
        final Map<UUID, UUID> departmentOfCall = new ConcurrentHashMap<>();
        /** The error the {@code ERROR} handler throws (the same object, so identity can be asserted). */
        final AtomicReference<Error> errorToThrow = new AtomicReference<>();

        final AtomicInteger blockingCalls = new AtomicInteger();
        volatile CountDownLatch blockingStarted = new CountDownLatch(1);
        volatile CountDownLatch blockingRelease = new CountDownLatch(1);
        final AtomicInteger throwingCalls = new AtomicInteger();
        volatile CountDownLatch firstThrowingStarted = new CountDownLatch(1);
        volatile CountDownLatch firstThrowingRelease = new CountDownLatch(1);
        volatile CountDownLatch secondThrowingStarted = new CountDownLatch(1);
        volatile CountDownLatch secondThrowingRelease = new CountDownLatch(1);

        void called(String kind, Probe probe) {
            calls.computeIfAbsent(kind, k -> new CopyOnWriteArrayList<>()).add(probe.ref());
            AccessContext access = AccessContextHolder.require();
            contexts.add(access);
            if (access.scope() instanceof ExecutionScope.DepartmentTaskScope task) {
                departmentOfCall.put(probe.ref(), task.departmentId());
            }
        }

        List<UUID> callsOf(String kind) {
            return calls.getOrDefault(kind, List.of());
        }

        void reset() {
            calls.clear();
            contexts.clear();
            departmentOfCall.clear();
            errorToThrow.set(null);
            blockingCalls.set(0);
            blockingStarted = new CountDownLatch(1);
            blockingRelease = new CountDownLatch(1);
            throwingCalls.set(0);
            firstThrowingStarted = new CountDownLatch(1);
            firstThrowingRelease = new CountDownLatch(1);
            secondThrowingStarted = new CountDownLatch(1);
            secondThrowingRelease = new CountDownLatch(1);
        }
    }

    /** A test handler: its kind, its permission set and what it does. */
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

    /** A handler's exception with a class name found nowhere else, so its stack trace can be searched for. */
    static final class LeakyHandlerException extends RuntimeException {
        LeakyHandlerException(String message) {
            super(message);
        }
    }

    /** The message every leaking throwable of tests (i) and (ii) carries: both identifier-shaped values. */
    static final String LEAKING_MESSAGE =
            "lookup failed for " + LEAKED_PATIENT_CODE + " / " + LEAKED_ACCESSION + " (test only)";

    /** An exception class without a simple name (anonymous): its code is {@code HANDLER_EXCEPTION}. */
    static RuntimeException anonymousFailure() {
        return new RuntimeException("anonymous failure (test only)") {};
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Handlers {

        @Bean
        @Primary
        MutableJobsClock mutableJobsClock() {
            return new MutableJobsClock();
        }

        @Bean
        Recorder recorder() {
            return new Recorder();
        }

        @Bean
        ScriptedHandler doneHandler(Recorder recorder) {
            return new ScriptedHandler(DONE, Set.of(Permission.ALERT_READ), probe -> {
                recorder.called(DONE, probe);
                return JobOutcome.done();
            });
        }

        @Bean
        ScriptedHandler skippedHandler(Recorder recorder) {
            return new ScriptedHandler(SKIPPED, Set.of(Permission.ALERT_READ), probe -> {
                recorder.called(SKIPPED, probe);
                return JobOutcome.doneWith("TEST_SKIPPED");
            });
        }

        @Bean
        ScriptedHandler permissionsHandler(Recorder recorder) {
            return new ScriptedHandler(PERMISSIONS, Set.of(Permission.QC_READ), probe -> {
                recorder.called(PERMISSIONS, probe);
                return JobOutcome.done();
            });
        }

        @Bean
        ScriptedHandler throwingHandler(Recorder recorder, JdbcClient jdbc) {
            return new ScriptedHandler(THROWS, Set.of(Permission.ALERT_READ), probe -> {
                recorder.called(THROWS, probe);
                writeProbe(jdbc, probe);
                throw new IllegalStateException("handler failure (test only)");
            });
        }

        @Bean
        ScriptedHandler nullOutcomeHandler(Recorder recorder, JdbcClient jdbc) {
            return new ScriptedHandler(NULL_OUTCOME, Set.of(Permission.ALERT_READ), probe -> {
                recorder.called(NULL_OUTCOME, probe);
                writeProbe(jdbc, probe);
                return null;
            });
        }

        @Bean
        ScriptedHandler leakyHandler(Recorder recorder) {
            return new ScriptedHandler(LEAKY, Set.of(Permission.ALERT_READ), probe -> {
                recorder.called(LEAKY, probe);
                throw new IllegalStateException(
                        "lookup failed for " + LEAKED_PATIENT_CODE + " / " + LEAKED_ACCESSION + " (test only)");
            });
        }

        @Bean
        ScriptedHandler leakyCodeHandler(Recorder recorder) {
            return new ScriptedHandler(LEAKY_CODE, Set.of(Permission.ALERT_READ), probe -> {
                recorder.called(LEAKY_CODE, probe);
                // The whole message has the form of a code: only the class name may be stored.
                throw new IllegalStateException(LEAKED_PATIENT_CODE);
            });
        }

        @Bean
        ScriptedHandler leakyAccessionHandler(Recorder recorder) {
            return new ScriptedHandler(LEAKY_ACCESSION, Set.of(Permission.ALERT_READ), probe -> {
                recorder.called(LEAKY_ACCESSION, probe);
                throw new IllegalStateException(LEAKED_ACCESSION);
            });
        }

        @Bean
        ScriptedHandler leakyTraceHandler(Recorder recorder) {
            return new ScriptedHandler(LEAKY_TRACE, Set.of(Permission.ALERT_READ), probe -> {
                recorder.called(LEAKY_TRACE, probe);
                throw new LeakyHandlerException(LEAKING_MESSAGE);
            });
        }

        @Bean
        ScriptedHandler errorHandler(Recorder recorder) {
            return new ScriptedHandler(ERROR, Set.of(Permission.ALERT_READ), probe -> {
                recorder.called(ERROR, probe);
                throw recorder.errorToThrow.get();
            });
        }

        @Bean
        ScriptedHandler anonymousHandler(Recorder recorder) {
            return new ScriptedHandler(ANONYMOUS, Set.of(Permission.ALERT_READ), probe -> {
                recorder.called(ANONYMOUS, probe);
                throw anonymousFailure();
            });
        }

        @Bean
        ScriptedHandler blockingHandler(Recorder recorder) {
            return new ScriptedHandler(BLOCKING, Set.of(Permission.ALERT_READ), probe -> {
                recorder.called(BLOCKING, probe);
                if (recorder.blockingCalls.incrementAndGet() > 1) {
                    return JobOutcome.doneWith("SECOND_RUN");
                }
                recorder.blockingStarted.countDown();
                try {
                    if (!recorder.blockingRelease.await(60, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("never released (test only)");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("interrupted (test only)");
                }
                return JobOutcome.doneWith("FIRST_RUN");
            });
        }

        /**
         * First call: waits, then throws (a stale worker's failure). Second call: waits, then returns done(). So the
         * stale worker's retry is written while the second run still holds the job.
         */
        @Bean
        ScriptedHandler blockingThrowingHandler(Recorder recorder) {
            return new ScriptedHandler(BLOCKING_THROWS, Set.of(Permission.ALERT_READ), probe -> {
                recorder.called(BLOCKING_THROWS, probe);
                if (recorder.throwingCalls.incrementAndGet() == 1) {
                    recorder.firstThrowingStarted.countDown();
                    await(recorder.firstThrowingRelease);
                    throw new IllegalStateException("stale failure (test only)");
                }
                recorder.secondThrowingStarted.countDown();
                await(recorder.secondThrowingRelease);
                return JobOutcome.done();
            });
        }

        private static void await(CountDownLatch latch) {
            try {
                if (!latch.await(60, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("never released (test only)");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted (test only)");
            }
        }

        @Bean
        ScriptedHandler batchHandler(Recorder recorder) {
            return new ScriptedHandler(BATCH, Set.of(Permission.ALERT_READ), probe -> {
                recorder.called(BATCH, probe);
                if (probe.fail()) {
                    throw new IllegalStateException("send failed (test only)");
                }
                return JobOutcome.done();
            });
        }

        @Bean
        ScriptedHandler longestKindHandler(Recorder recorder) {
            return new ScriptedHandler(LONGEST, Set.of(Permission.ALERT_READ), probe -> {
                recorder.called(LONGEST, probe);
                return JobOutcome.done();
            });
        }

        private static void writeProbe(JdbcClient jdbc, Probe probe) {
            jdbc.sql("INSERT INTO runner_it_probe (ref) VALUES (:ref)")
                    .param("ref", probe.ref())
                    .update();
        }
    }

    @Autowired
    private JdbcJobQueue queue;

    @Autowired
    private JobRunner runner;

    @Autowired
    private List<JobHandler<?>> handlers;

    @Autowired
    private Recorder recorder;

    @Autowired
    private MutableJobsClock clock;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JobsProperties properties;

    private TransactionTemplate transaction;

    /**
     * An empty queue, an empty probe table (created here: this context's database is its own) and the clock at T0.
     */
    @BeforeEach
    void startClean() {
        transaction = new TransactionTemplate(transactionManager);
        jdbc.sql("CREATE TABLE IF NOT EXISTS runner_it_probe (ref uuid PRIMARY KEY)")
                .update();
        jdbc.sql("DELETE FROM runner_it_probe").update();
        jdbc.sql("DELETE FROM job").update();
        clock.set(T0);
        recorder.reset();
        assertThat(properties.lease()).isEqualTo(LEASE);
        assertThat(properties.maxAttempts()).isEqualTo(5);
    }

    // ---- running and outcomes ----

    @Test
    void aJobRunsOnceAndEndsDoneWithoutACode() {
        UUID id = enqueue(DONE, SEROLOGY, probe());

        assertThat(runner.runBatch(10)).isOne();

        assertThat(recorder.callsOf(DONE)).hasSize(1);
        Row row = row(id);
        assertThat(row.status()).isEqualTo("DONE");
        assertThat(row.attempts()).isOne();
        assertThat(row.outcomeCode()).isNull();
        assertThat(row.lastError()).isNull();
        assertThat(row.finishedAt()).isEqualTo(T0);
        assertThat(runner.runBatch(10)).as("nothing left").isZero();
        assertThat(recorder.callsOf(DONE)).hasSize(1);
    }

    @Test
    void doneWithEndsDoneWithItsCodeAndIsNeverRetried() {
        UUID id = enqueue(SKIPPED, HAEM_CHEM, probe());

        JobDrains.drainAllDue(runner, 10);

        Row row = row(id);
        assertThat(row.status()).isEqualTo("DONE");
        assertThat(row.outcomeCode()).isEqualTo("TEST_SKIPPED");
        assertThat(row.attempts()).isOne();
        assertThat(row.lastError()).isNull();
        for (Duration later : List.of(Duration.ofMinutes(1), Duration.ofHours(2), Duration.ofDays(10))) {
            clock.set(T0.plus(later));
            assertThat(JobDrains.drainAllDue(runner, 10))
                    .as("no retry %s later", later)
                    .isZero();
        }
        assertThat(recorder.callsOf(SKIPPED)).hasSize(1);
        assertThat(row(id).attempts()).isOne();
    }

    // ---- the scope ----

    @Test
    void theHandlerHoldsExactlyItsDeclaredPermissionsInTheJobsDepartmentOnly() {
        enqueue(PERMISSIONS, SEROLOGY, probe());

        runner.runBatch(10);

        assertThat(recorder.contexts).singleElement().satisfies(access -> {
            assertThat(access.scope())
                    .isEqualTo(new ExecutionScope.DepartmentTaskScope(SEROLOGY, "job-" + PERMISSIONS));
            assertThat(access.hasPermission(SEROLOGY, Permission.QC_READ)).isTrue();
            assertThat(access.hasPermission(SEROLOGY, Permission.ALERT_READ)).isFalse();
            assertThat(access.hasPermission(SEROLOGY, Permission.RESULT_READ)).isFalse();
            assertThat(access.hasPermission(SEROLOGY, Permission.EXPORT)).isFalse();
            assertThat(access.permissionsIn(SEROLOGY)).containsExactly(Permission.QC_READ);
            for (Permission permission : Permission.values()) {
                assertThat(access.hasPermission(HAEM_CHEM, permission))
                        .as("%s in another department", permission)
                        .isFalse();
                assertThat(access.hasPermission(SeededDepartments.MICRO_ID, permission))
                        .as("%s in a restricted department", permission)
                        .isFalse();
            }
            assertThat(access.departmentIds()).containsExactly(SEROLOGY);
            assertThat(access.allDepartments()).isFalse();
            assertThat(access.canSeeDepartment(HAEM_CHEM)).isFalse();
            assertThat(access.userId()).isEmpty();
        });
        assertThat(AccessContextHolder.current())
                .as("the scope is closed after the job")
                .isEmpty();
    }

    @Test
    void aKindOfSixtyCharactersRunsWithTheReasonJobDashKind() {
        assertThat(LONGEST).hasSize(60);
        UUID id = enqueue(LONGEST, HAEM_CHEM, probe());

        runner.runBatch(10);

        assertThat(recorder.contexts).singleElement().satisfies(access -> {
            ExecutionScope.DepartmentTaskScope scope = (ExecutionScope.DepartmentTaskScope) access.scope();
            assertThat(scope.reason()).isEqualTo("job-" + LONGEST).hasSize(64);
            assertThat(scope.departmentId()).isEqualTo(HAEM_CHEM);
        });
        assertThat(row(id).status()).isEqualTo("DONE");
    }

    @Test
    void theRunnerRefusesToRunInsideAScopeOrATransaction() {
        enqueue(DONE, SEROLOGY, probe());

        assertThatThrownBy(() -> transaction.execute(status -> runner.runBatch(10)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> AccessContextHolder.callInDepartmentTask(
                        SEROLOGY, "runner-it-test", Set.of(Permission.ALERT_READ), () -> runner.runBatch(10)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(recorder.callsOf(DONE)).as("nothing claimed or run").isEmpty();
        assertThat(runner.runBatch(10)).isOne();
    }

    // ---- failures, rollback and retry ----

    @Test
    void aThrowingHandlersWritesRollBackAndTheRetryIsRecordedSeparately() {
        Probe probe = probe();
        UUID id = enqueue(THROWS, SEROLOGY, probe);

        runner.runBatch(10);

        assertThat(recorder.callsOf(THROWS)).containsExactly(probe.ref());
        assertThat(probeRows()).as("the handler's row rolled back").isZero();
        Row row = row(id);
        assertThat(row.status()).isEqualTo("QUEUED");
        assertThat(row.attempts()).isOne();
        assertThat(row.lastError()).isEqualTo("IllegalStateException");
        assertThat(row.runAfter()).isEqualTo(T0.plusSeconds(30));
        assertThat(row.leaseToken()).isNull();
        assertThat(row.finishedAt()).isNull();
        assertThat(AccessContextHolder.current())
                .as("the job's scope is closed after the exception")
                .isEmpty();
    }

    @Test
    void aNullOutcomeRollsBackTheHandlersWritesAndIsRetriedWithNoOutcome() {
        UUID id = enqueue(NULL_OUTCOME, HAEM_CHEM, probe());

        runner.runBatch(10);

        assertThat(recorder.callsOf(NULL_OUTCOME)).hasSize(1);
        assertThat(probeRows())
                .as("checked inside the handler's transaction, before it commits")
                .isZero();
        Row row = row(id);
        assertThat(row.status()).isEqualTo("QUEUED");
        assertThat(row.attempts()).isOne();
        assertThat(row.lastError()).isEqualTo("NO_OUTCOME");
        assertThat(row.runAfter()).isEqualTo(T0.plusSeconds(30));
        assertThat(row.outcomeCode()).isNull();
    }

    @Test
    void theBackOffIsThirtySecondsTwoMinutesTenMinutesAnHourThenTheJobFails() {
        UUID id = enqueue(THROWS, SEROLOGY, probe());
        List<Duration> waits =
                List.of(Duration.ofSeconds(30), Duration.ofMinutes(2), Duration.ofMinutes(10), Duration.ofHours(1));

        Instant attemptAt = T0;
        for (int attempt = 1; attempt <= 4; attempt++) {
            assertThat(JobDrains.drainAllDue(runner, 10))
                    .as("attempt %d", attempt)
                    .isOne();
            Row row = row(id);
            assertThat(row.status()).isEqualTo("QUEUED");
            assertThat(row.attempts()).isEqualTo(attempt);
            Instant due = attemptAt.plus(waits.get(attempt - 1));
            assertThat(row.runAfter()).as("after attempt %d", attempt).isEqualTo(due);

            clock.set(due.minusSeconds(1));
            assertThat(JobDrains.drainAllDue(runner, 10))
                    .as("not due before its back-off")
                    .isZero();
            clock.set(due);
            attemptAt = due;
        }

        assertThat(JobDrains.drainAllDue(runner, 10)).as("attempt 5").isOne();
        Row failed = row(id);
        assertThat(failed.status()).as("the attempt limit (5)").isEqualTo("FAILED");
        assertThat(failed.attempts()).isEqualTo(5);
        assertThat(failed.lastError()).isEqualTo("IllegalStateException");
        assertThat(failed.finishedAt()).isEqualTo(attemptAt);
        assertThat(failed.leaseToken()).isNull();

        clock.set(attemptAt.plus(Duration.ofDays(30)));
        assertThat(JobDrains.drainAllDue(runner, 10))
                .as("a failed job is never run again")
                .isZero();
        assertThat(recorder.callsOf(THROWS)).hasSize(5);
        assertThat(probeRows()).isZero();
    }

    @Test
    void theExceptionsMessageNeverReachesTheRowOrTheLog(CapturedOutput output) {
        int start = output.getAll().length();
        UUID id = enqueue(LEAKY, SEROLOGY, probe());

        runner.runBatch(10);

        Row row = row(id);
        assertThat(row.lastError()).isEqualTo("IllegalStateException");
        String wholeRow = jdbc.sql("SELECT CAST(j AS text) FROM job j WHERE id = :id")
                .param("id", id)
                .query(String.class)
                .single();
        assertThat(wholeRow).doesNotContain(LEAKED_PATIENT_CODE).doesNotContain(LEAKED_ACCESSION);
        String logged = output.getAll().substring(start);
        assertThat(logged).as("the attempt was logged").contains(id.toString()).contains("IllegalStateException");
        assertThat(logged)
                .doesNotContain(LEAKED_PATIENT_CODE)
                .doesNotContain(LEAKED_ACCESSION)
                .doesNotContain("lookup failed");
    }

    /**
     * M2-U2 privacy review: a message that is itself shaped like a code (a patient code, an accession number) must not
     * be stored either: the stored value is exactly the exception's simple class name.
     */
    @Test
    void aMessageThatIsItselfShapedLikeACodeIsNeverStoredOrLogged(CapturedOutput output) {
        int start = output.getAll().length();
        UUID patientCodeJob = enqueue(LEAKY_CODE, SEROLOGY, probe());
        UUID accessionJob = enqueue(LEAKY_ACCESSION, HAEM_CHEM, probe());

        assertThat(runner.runBatch(10)).isEqualTo(2);

        for (UUID id : List.of(patientCodeJob, accessionJob)) {
            assertThat(row(id).lastError()).isEqualTo("IllegalStateException");
            String wholeRow = jdbc.sql("SELECT CAST(j AS text) FROM job j WHERE id = :id")
                    .param("id", id)
                    .query(String.class)
                    .single();
            assertThat(wholeRow).doesNotContain(LEAKED_PATIENT_CODE).doesNotContain(LEAKED_ACCESSION);
        }
        String logged = output.getAll().substring(start);
        assertThat(logged).contains(patientCodeJob.toString()).contains(accessionJob.toString());
        assertThat(logged).doesNotContain(LEAKED_PATIENT_CODE).doesNotContain(LEAKED_ACCESSION);
    }

    @Test
    void anExceptionWithoutAUsableClassNameIsRecordedAsHandlerException() {
        assertThat(anonymousFailure().getClass().getSimpleName())
                .as("anonymous")
                .isEmpty();
        UUID id = enqueue(ANONYMOUS, SEROLOGY, probe());

        runner.runBatch(10);

        assertThat(row(id).lastError()).isEqualTo("HANDLER_EXCEPTION");
        assertThat(TooLongNameForACodeBecauseItGoesOnAndOnAndOnAndOnAndOnAndOnPastSixtyFour.class.getSimpleName())
                .hasSizeGreaterThan(64);
        assertThat(JobRunner.codeOf(new TooLongNameForACodeBecauseItGoesOnAndOnAndOnAndOnAndOnAndOnPastSixtyFour()))
                .isEqualTo("HANDLER_EXCEPTION");
        assertThat(JobRunner.codeOf(new IllegalArgumentException("x"))).isEqualTo("IllegalArgumentException");
        // The name the module's log lines give a throwable (the runner's included, review of M2-U3, note N9): a fixed
        // word for an anonymous class, never "()", and the simple name otherwise.
        assertThat(FailureNames.simpleName(anonymousFailure())).isEqualTo("anonymous class");
        assertThat(FailureNames.simpleName(new IllegalArgumentException("x"))).isEqualTo("IllegalArgumentException");
    }

    /** A simple name longer than a code may be (more than 64 characters). Never thrown by a handler. */
    static final class TooLongNameForACodeBecauseItGoesOnAndOnAndOnAndOnAndOnAndOnPastSixtyFour
            extends RuntimeException {}

    @Test
    void aJobWithoutAHandlerFailsWithNoHandler() {
        UUID id = enqueue(UNKNOWN, SEROLOGY, probe());

        assertThat(runner.runBatch(10)).isOne();

        Row row = row(id);
        assertThat(row.status()).isEqualTo("FAILED");
        assertThat(row.lastError()).isEqualTo("NO_HANDLER");
        assertThat(row.attempts()).isOne();
        assertThat(row.finishedAt()).isEqualTo(T0);
        clock.set(T0.plus(Duration.ofDays(1)));
        assertThat(runner.runBatch(10)).isZero();
    }

    // ---- leases ----

    @Test
    void aJobRunningPastItsLeaseIsReclaimedAndTheFirstRunnersCompletionWritesNothing() throws Exception {
        UUID id = enqueue(BLOCKING, SEROLOGY, probe());
        JobRunner second = new JobRunner(queue, handlers, jsonMapper, transactionManager, properties);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Integer> first = pool.submit(() -> runner.runBatch(10));
            assertThat(recorder.blockingStarted.await(30, TimeUnit.SECONDS))
                    .as("the first run is inside the handler")
                    .isTrue();

            clock.advance(LEASE.plusSeconds(1));
            assertThat(second.runBatch(10))
                    .as("the second runner reclaims the job")
                    .isOne();
            Row afterSecond = row(id);
            assertThat(afterSecond.status()).isEqualTo("DONE");
            assertThat(afterSecond.outcomeCode()).isEqualTo("SECOND_RUN");
            assertThat(afterSecond.attempts()).isEqualTo(2);

            recorder.blockingRelease.countDown();
            assertThat(first.get(60, TimeUnit.SECONDS)).isOne();
        } finally {
            recorder.blockingRelease.countDown();
            pool.shutdownNow();
        }
        Row row = row(id);
        assertThat(row.status()).isEqualTo("DONE");
        assertThat(row.outcomeCode()).as("the second runner's outcome stands").isEqualTo("SECOND_RUN");
        assertThat(row.attempts()).isEqualTo(2);
        assertThat(recorder.blockingCalls).hasValue(2);
    }

    /**
     * M2-U2 privacy review: a failure while WRITING an outcome (here a test-only queue whose completion fails for one job)
     * does not stop the batch. The jobs before and after it end DONE; it stays claimed, is logged with its id, kind and
     * the exception's class name only, and is claimed again after its lease.
     */
    @Test
    void aFailedOutcomeWriteDoesNotStopTheBatchAndTheJobIsClaimedAgain(CapturedOutput output) {
        int start = output.getAll().length();
        UUID before = enqueue(DONE, SEROLOGY, probe());
        UUID failing = enqueue(DONE, HAEM_CHEM, probe());
        UUID after = enqueue(DONE, SEROLOGY, probe());
        JdbcJobQueue failingWrites = new JdbcJobQueue(jdbc, jsonMapper, transactionManager, clock, properties) {
            @Override
            boolean complete(ClaimedJob job, JobOutcome outcome) {
                if (job.id().equals(failing)) {
                    throw new org.springframework.dao.DataAccessResourceFailureException(
                            "write failed for " + LEAKED_PATIENT_CODE + " (test only)");
                }
                return super.complete(job, outcome);
            }
        };
        JobRunner own = new JobRunner(failingWrites, handlers, jsonMapper, transactionManager, properties);

        assertThat(own.runBatch(10))
                .as("the batch still reports what it claimed")
                .isEqualTo(3);

        assertThat(row(before).status()).isEqualTo("DONE");
        assertThat(row(after).status())
                .as("the job after the failure still ran")
                .isEqualTo("DONE");
        assertThat(row(failing).status()).isEqualTo("RUNNING");
        assertThat(row(failing).attempts()).isOne();
        String logged = output.getAll().substring(start);
        assertThat(logged)
                .contains(failing.toString())
                .contains("DataAccessResourceFailureException")
                .doesNotContain(LEAKED_PATIENT_CODE)
                .doesNotContain("write failed");

        clock.advance(LEASE);
        assertThat(runner.runBatch(10)).as("claimed again after its lease").isOne();
        Row done = row(failing);
        assertThat(done.status()).isEqualTo("DONE");
        assertThat(done.attempts()).isEqualTo(2);
        assertThat(recorder.callsOf(DONE)).hasSize(4);
    }

    /**
     * Plan M2.5 with the runner (M2-U2 privacy review): a job abandoned at the attempt limit is failed by the claim and
     * its registered handler is never called.
     */
    @Test
    void aJobAbandonedUpToTheLimitIsFailedWithoutItsHandler() {
        UUID id = enqueue(DONE, SEROLOGY, probe());
        for (int attempt = 1; attempt <= properties.maxAttempts(); attempt++) {
            List<ClaimedJob> claimed = queue.claim(10);
            assertThat(claimed).extracting(ClaimedJob::id).containsExactly(id);
            assertThat(claimed.getFirst().attempts()).isEqualTo(attempt);
            // Abandoned: never run, never completed.
            clock.advance(LEASE);
        }

        assertThat(runner.runBatch(10)).as("nothing returned to the runner").isZero();

        assertThat(recorder.callsOf(DONE))
                .as("the registered handler is never called")
                .isEmpty();
        Row row = row(id);
        assertThat(row.status()).isEqualTo("FAILED");
        assertThat(row.lastError()).isEqualTo("LEASE_EXPIRED_AT_LIMIT");
        assertThat(row.attempts()).isEqualTo(5);
    }

    /**
     * The fence on the retry: a stale worker whose handler throws after its lease was reclaimed writes no retry while
     * the second run still holds the job, and the second run's outcome stands.
     */
    @Test
    void aStaleWorkersFailureWritesNoRetryOverTheNewOwner() throws Exception {
        UUID id = enqueue(BLOCKING_THROWS, SEROLOGY, probe());
        JobRunner second = new JobRunner(queue, handlers, jsonMapper, transactionManager, properties);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> stale = pool.submit(() -> runner.runBatch(10));
            assertThat(recorder.firstThrowingStarted.await(30, TimeUnit.SECONDS))
                    .isTrue();
            clock.advance(LEASE.plusSeconds(1));
            Future<Integer> current = pool.submit(() -> second.runBatch(10));
            assertThat(recorder.secondThrowingStarted.await(30, TimeUnit.SECONDS))
                    .isTrue();
            UUID currentToken = row(id).leaseToken();

            recorder.firstThrowingRelease.countDown();
            assertThat(stale.get(60, TimeUnit.SECONDS)).isOne();

            Row whileHeld = row(id);
            assertThat(whileHeld.status()).as("the stale retry wrote nothing").isEqualTo("RUNNING");
            assertThat(whileHeld.leaseToken()).isEqualTo(currentToken);
            assertThat(whileHeld.attempts()).isEqualTo(2);
            assertThat(whileHeld.lastError()).isNull();

            recorder.secondThrowingRelease.countDown();
            assertThat(current.get(60, TimeUnit.SECONDS)).isOne();
        } finally {
            recorder.firstThrowingRelease.countDown();
            recorder.secondThrowingRelease.countDown();
            pool.shutdownNow();
        }
        Row row = row(id);
        assertThat(row.status()).isEqualTo("DONE");
        assertThat(row.lastError()).isNull();
        assertThat(row.attempts()).isEqualTo(2);
    }

    // ---- nothing a handler throws reaches the transaction infrastructure or a log (Amendment 11, Change 6) ----

    /**
     * A test-only transaction manager around the context's. It counts its {@code commit()} and {@code rollback()} calls,
     * which are two separate entry points: Spring's transaction template calls {@code rollback()} only when its callback
     * throws, and {@code commit()} when the callback returns, which for a status marked rollback-only makes the real
     * manager roll back ({@code AbstractPlatformTransactionManager.commit} processes a local rollback-only as a
     * rollback). When armed, the next completion, by either entry point, first rolls the transaction back for real
     * through the delegate and then fails: with a {@code TransactionSystemException} whose message holds no identifier
     * ({@link #failNext}), or with the given {@code Error} ({@link #errorNext}, M2-U2 review round 1).
     */
    static final class FailingCompletion implements PlatformTransactionManager {

        private final PlatformTransactionManager delegate;
        final AtomicBoolean failNext = new AtomicBoolean();
        final AtomicReference<Error> errorNext = new AtomicReference<>();
        final AtomicInteger commitCalls = new AtomicInteger();
        final AtomicInteger rollbackCalls = new AtomicInteger();

        FailingCompletion(PlatformTransactionManager delegate) {
            this.delegate = delegate;
        }

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) throws TransactionException {
            return delegate.getTransaction(definition);
        }

        @Override
        public void commit(TransactionStatus status) throws TransactionException {
            commitCalls.incrementAndGet();
            failIfArmed(status);
            delegate.commit(status);
        }

        @Override
        public void rollback(TransactionStatus status) throws TransactionException {
            rollbackCalls.incrementAndGet();
            failIfArmed(status);
            delegate.rollback(status);
        }

        private void failIfArmed(TransactionStatus status) {
            Error error = errorNext.getAndSet(null);
            if (error != null) {
                delegate.rollback(status);
                throw error;
            }
            if (failNext.getAndSet(false)) {
                delegate.rollback(status);
                throw new TransactionSystemException("transaction completion failed (test only)");
            }
        }
    }

    /** Shaped like a second patient code and accession number (synthetic): carried by the completion's own Error. */
    static final String SECOND_PATIENT_CODE = "P-2M4N6Q";

    static final String SECOND_ACCESSION = "NPHRL-261117-0007";

    /** Runs {@code work} with the root logger and every parent of the transaction and data loggers at TRACE. */
    private static void atTrace(Runnable work) {
        LoggingSystem loggingSystem = LoggingSystem.get(JobRunnerIT.class.getClassLoader());
        try (LoggingPins.Raised raised = LoggingPins.raise(
                loggingSystem,
                Map.of(
                        "org.springframework", LogLevel.TRACE,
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

    /** Neither value, and no trace of the thrown class (its full name, or a stack frame of this test), in the output. */
    private static void assertNothingOfTheThrowable(String logged, String thrownClassFullName) {
        assertThat(logged).as("something was logged at TRACE").isNotBlank();
        assertThat(logged)
                .doesNotContain(LEAKED_PATIENT_CODE)
                .doesNotContain(LEAKED_ACCESSION)
                .doesNotContain("lookup failed")
                .doesNotContain(thrownClassFullName)
                .doesNotContain("at " + JobRunnerIT.class.getName());
    }

    /** (i) A handler's RuntimeException, with an ordinary rollback: nothing of it is logged, and the batch goes on. */
    @Test
    void aHandlersExceptionIsNeverLoggedOnAnOrdinaryRollback(CapturedOutput output) {
        FailingCompletion counting = new FailingCompletion(transactionManager);
        JobRunner own = new JobRunner(queue, handlers, jsonMapper, counting, properties);
        int start = output.getAll().length();
        UUID leaking = enqueue(LEAKY_TRACE, SEROLOGY, probe());
        clock.advance(Duration.ofMillis(1));
        UUID next = enqueue(DONE, HAEM_CHEM, probe());

        atTrace(() -> assertThat(own.runBatch(10)).isEqualTo(2));

        assertThat(counting.rollbackCalls)
                .as("the callback returned: completion through commit() only")
                .hasValue(0);
        assertThat(counting.commitCalls).hasValue(2);

        assertThat(row(leaking).status()).isEqualTo("QUEUED");
        assertThat(row(leaking).lastError()).isEqualTo("LeakyHandlerException");
        assertThat(row(next).status()).as("the batch continued").isEqualTo("DONE");
        assertNothingOfTheThrowable(output.getAll().substring(start), LeakyHandlerException.class.getName());
    }

    /** (i) The same with a rollback that fails: the job is not DONE, the batch goes on, nothing of the throwable. */
    @Test
    void aHandlersExceptionIsNeverLoggedWhenTheRollbackFails(CapturedOutput output) {
        FailingCompletion failing = new FailingCompletion(transactionManager);
        JobRunner own = new JobRunner(queue, handlers, jsonMapper, failing, properties);
        int start = output.getAll().length();
        UUID leaking = enqueue(LEAKY_TRACE, SEROLOGY, probe());
        clock.advance(Duration.ofMillis(1));
        UUID next = enqueue(DONE, HAEM_CHEM, probe());
        failing.failNext.set(true);

        atTrace(() -> assertThat(own.runBatch(10)).isEqualTo(2));

        assertThat(AccessContextHolder.current())
                .as("no scope left after the failed completion")
                .isEmpty();
        assertThat(failing.rollbackCalls)
                .as("the callback returned: completion through commit() only")
                .hasValue(0);
        assertThat(row(leaking).status())
                .as("not finished: its lease will lapse")
                .isEqualTo("RUNNING");
        assertThat(row(next).status()).as("the batch continued").isEqualTo("DONE");
        String logged = output.getAll().substring(start);
        assertNothingOfTheThrowable(logged, LeakyHandlerException.class.getName());
        assertThat(logged).contains(leaking.toString()).contains("TransactionSystemException");
    }

    /**
     * (ii) A handler's Error with an ordinary rollback: the same object leaves {@code runBatch}, the handler of a later
     * claimed job is not called, and nothing of the Error is logged.
     */
    @Test
    void aHandlersErrorLeavesTheBatchAsTheSameObjectOnAnOrdinaryRollback(CapturedOutput output) {
        AssertionError error = new AssertionError(LEAKING_MESSAGE);
        recorder.errorToThrow.set(error);
        int start = output.getAll().length();
        FailingCompletion counting = new FailingCompletion(transactionManager);
        JobRunner own = new JobRunner(queue, handlers, jsonMapper, counting, properties);
        UUID failing = enqueue(ERROR, SEROLOGY, probe());
        clock.advance(Duration.ofMillis(1));
        enqueue(DONE, HAEM_CHEM, probe());

        AtomicReference<Throwable> thrown = new AtomicReference<>();
        atTrace(() -> thrown.set(catchThrowable(() -> own.runBatch(10))));

        assertThat(recorder.callsOf(DONE)).as("the later claimed job's handler").isEmpty();
        assertThat(thrown.get()).isSameAs(error);
        assertThat(counting.rollbackCalls)
                .as("the callback returned: completion through commit() only")
                .hasValue(0);
        assertThat(row(failing).status()).isEqualTo("RUNNING");
        assertThat(AccessContextHolder.current()).isEmpty();
        assertNothingOfTheThrowable(output.getAll().substring(start), AssertionError.class.getName());
    }

    /** (ii) The same with a rollback that fails: the same object, and one line for the completion's failure. */
    @Test
    void aHandlersErrorLeavesTheBatchAsTheSameObjectWhenTheRollbackFails(CapturedOutput output) {
        AssertionError error = new AssertionError(LEAKING_MESSAGE);
        recorder.errorToThrow.set(error);
        FailingCompletion failingCompletion = new FailingCompletion(transactionManager);
        JobRunner own = new JobRunner(queue, handlers, jsonMapper, failingCompletion, properties);
        int start = output.getAll().length();
        UUID failing = enqueue(ERROR, SEROLOGY, probe());
        clock.advance(Duration.ofMillis(1));
        enqueue(DONE, HAEM_CHEM, probe());
        failingCompletion.failNext.set(true);

        AtomicReference<Throwable> thrown = new AtomicReference<>();
        atTrace(() -> thrown.set(catchThrowable(() -> own.runBatch(10))));

        assertThat(AccessContextHolder.current())
                .as("no scope left after the failed completion")
                .isEmpty();
        assertThat(recorder.callsOf(DONE)).as("the later claimed job's handler").isEmpty();
        assertThat(thrown.get()).isSameAs(error);
        assertThat(failingCompletion.rollbackCalls)
                .as("the callback returned: completion through commit() only")
                .hasValue(0);
        assertThat(error.getSuppressed())
                .as("the completion's failure is not attached")
                .isEmpty();
        assertThat(error.getCause()).isNull();
        assertThat(row(failing).status()).isEqualTo("RUNNING");
        String logged = output.getAll().substring(start);
        assertNothingOfTheThrowable(logged, AssertionError.class.getName());
        assertThat(logged.lines()
                        .filter(line ->
                                line.contains(failing.toString()) && line.contains("TransactionSystemException")))
                .as("one line for the completion's failure")
                .hasSize(1);
    }

    /**
     * M2-U2 review round 1 (BLOCKING): a handler's Error A is held, and the completion then fails with an Error B of its
     * own. A comes first: the same object leaves {@code runBatch}, with nothing attached; B's class name is logged once,
     * and nothing of either message; the scope is closed and no later claimed handler runs.
     */
    @Test
    void aHeldErrorTakesPrecedenceOverAnErrorFromTheCompletion(CapturedOutput output) {
        AssertionError handlersError = new AssertionError(LEAKING_MESSAGE);
        recorder.errorToThrow.set(handlersError);
        LinkageError completionsError = new LinkageError(
                "completion broke for " + SECOND_PATIENT_CODE + " / " + SECOND_ACCESSION + " (test only)");
        FailingCompletion failingCompletion = new FailingCompletion(transactionManager);
        JobRunner own = new JobRunner(queue, handlers, jsonMapper, failingCompletion, properties);
        int start = output.getAll().length();
        UUID failing = enqueue(ERROR, SEROLOGY, probe());
        clock.advance(Duration.ofMillis(1));
        enqueue(DONE, HAEM_CHEM, probe());
        failingCompletion.errorNext.set(completionsError);

        AtomicReference<Throwable> thrown = new AtomicReference<>();
        atTrace(() -> thrown.set(catchThrowable(() -> own.runBatch(10))));

        assertThat(AccessContextHolder.current())
                .as("no scope left after the failed completion")
                .isEmpty();
        assertThat(recorder.callsOf(DONE)).as("the later claimed job's handler").isEmpty();
        assertThat(thrown.get()).as("the handler's Error, not the completion's").isSameAs(handlersError);
        assertThat(handlersError.getSuppressed())
                .as("the completion's Error is not attached")
                .isEmpty();
        assertThat(handlersError.getCause()).isNull();
        assertThat(failingCompletion.errorNext.get())
                .as("the completion's Error was thrown")
                .isNull();
        assertThat(row(failing).status()).isEqualTo("RUNNING");
        String logged = output.getAll().substring(start);
        assertNothingOfTheThrowable(logged, AssertionError.class.getName());
        assertThat(logged)
                .doesNotContain(SECOND_PATIENT_CODE)
                .doesNotContain(SECOND_ACCESSION)
                .doesNotContain("completion broke")
                .doesNotContain(LinkageError.class.getName());
        assertThat(logged.split("LinkageError", -1))
                .as("the completion's Error named once, by its simple class name")
                .hasSize(2);
        assertThat(logged.lines().filter(line -> line.contains(failing.toString()) && line.contains("LinkageError")))
                .hasSize(1);
    }

    /** (iii) A handler that succeeds and a commit that fails: not DONE, the runner's line, and the next job runs. */
    @Test
    void aFailedCommitAfterASuccessfulHandlerIsLoggedAndTheBatchGoesOn(CapturedOutput output) {
        FailingCompletion failingCompletion = new FailingCompletion(transactionManager);
        JobRunner own = new JobRunner(queue, handlers, jsonMapper, failingCompletion, properties);
        int start = output.getAll().length();
        UUID first = enqueue(DONE, SEROLOGY, probe());
        clock.advance(Duration.ofMillis(1));
        UUID next = enqueue(DONE, HAEM_CHEM, probe());
        failingCompletion.failNext.set(true);

        assertThat(own.runBatch(10)).isEqualTo(2);

        assertThat(AccessContextHolder.current())
                .as("no scope left after the failed commit")
                .isEmpty();
        assertThat(row(first).status()).isEqualTo("RUNNING");
        assertThat(row(next).status()).isEqualTo("DONE");
        assertThat(output.getAll().substring(start).lines().filter(line -> line.contains(first.toString())))
                .singleElement()
                .satisfies(line -> assertThat(line)
                        .contains(DONE)
                        .contains("TransactionSystemException")
                        .doesNotContain("transaction completion failed"));
    }

    // ---- batches ----

    @Test
    void twentyFiveJobsWithOneFailingAreDrainedInBatchesOfTenAndOnlyTheFailingOneIsRetried() {
        List<UUID> refs = new ArrayList<>();
        Map<UUID, UUID> enqueuedIn = new java.util.HashMap<>();
        UUID failingId = null;
        UUID failingRef = null;
        for (int i = 0; i < 25; i++) {
            Probe probe = new Probe(UUID.randomUUID(), i == 12);
            refs.add(probe.ref());
            UUID department = i % 2 == 0 ? SEROLOGY : HAEM_CHEM;
            enqueuedIn.put(probe.ref(), department);
            UUID id = enqueue(BATCH, department, probe);
            if (probe.fail()) {
                failingId = id;
                failingRef = probe.ref();
            }
        }

        assertThat(JobDrains.drainAllDue(runner, 10))
                .as("three batches: 10, 10, 5")
                .isEqualTo(25);

        assertThat(recorder.callsOf(BATCH)).as("one call per job").containsExactlyInAnyOrderElementsOf(refs);
        assertThat(recorder.departmentOfCall)
                .as("every job of the mixed batches ran in the department it was enqueued for")
                .isEqualTo(enqueuedIn);
        Row failing = row(failingId);
        assertThat(failing.status()).isEqualTo("QUEUED");
        assertThat(failing.attempts()).isOne();
        assertThat(failing.runAfter()).isEqualTo(T0.plusSeconds(30));
        assertThat(jdbc.sql("SELECT count(*) FROM job WHERE status = 'DONE'")
                        .query(Long.class)
                        .single())
                .isEqualTo(24L);

        assertThat(JobDrains.drainAllDue(runner, 10))
                .as("a second drain at the same time")
                .isZero();
        assertThat(recorder.callsOf(BATCH)).hasSize(25);

        clock.advance(Duration.ofSeconds(30));
        assertThat(JobDrains.drainAllDue(runner, 10)).isOne();
        assertThat(recorder.callsOf(BATCH)).hasSize(26);
        assertThat(recorder.callsOf(BATCH).getLast()).isEqualTo(failingRef);
        assertThat(row(failingId).attempts()).isEqualTo(2);
    }

    @Test
    void oneBatchClaimsAtMostItsSize() {
        for (int i = 0; i < 25; i++) {
            enqueue(DONE, SEROLOGY, probe());
        }

        assertThat(runner.runBatch(10)).isEqualTo(10);
        assertThat(jdbc.sql("SELECT count(*) FROM job WHERE status = 'QUEUED'")
                        .query(Long.class)
                        .single())
                .isEqualTo(15L);
        assertThat(recorder.callsOf(DONE)).hasSize(10);
    }

    // ---- startup refusals (the runner's constructor) ----

    @Test
    void twoHandlersForOneKindStopStartup() {
        assertThatThrownBy(() -> startWith(
                        handler(DONE, Set.of(Permission.ALERT_READ)), handler(DONE, Set.of(Permission.QC_READ))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Two job handlers");
    }

    @Test
    void aKindThatIsTooLongOrNotKebabCaseStopsStartup() {
        String sixtyOne = LONGEST + "k";
        assertThat(sixtyOne).hasSize(61);
        for (String kind :
                List.of(sixtyOne, "Runner-it", "runner_it", "runner:it", "job:runner", "-runner", "runner-", "")) {
            assertThatThrownBy(() -> startWith(handler(kind, Set.of(Permission.ALERT_READ))))
                    .as("kind %s", kind)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("kebab-case code of at most 60 characters");
        }
        assertThatThrownBy(() -> startWith(handler(null, Set.of(Permission.ALERT_READ))))
                .isInstanceOf(IllegalStateException.class);
        assertThat(startWith(handler(LONGEST, Set.of(Permission.ALERT_READ)))).isNotNull();
    }

    @Test
    void anEmptyOrCrossDepartmentPermissionSetStopsStartup() {
        for (Set<Permission> permissions : List.of(
                Set.<Permission>of(),
                Set.of(Permission.AUDIT_READ),
                Set.of(Permission.RESTRICTED_DEPARTMENT_ACCESS),
                Set.of(Permission.HUB_READ),
                Set.of(Permission.AI_ASK),
                Set.of(Permission.ALERT_READ, Permission.AUDIT_READ))) {
            assertThatThrownBy(() -> startWith(handler("runner-it-set", permissions)))
                    .as("%s", permissions)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("department-level permissions only");
        }
        assertThatThrownBy(() -> startWith(handler("runner-it-set", null))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void thePermissionSetIsCopiedAtStartupSoAHandlerCannotWidenItLater() {
        Set<Permission> declared = java.util.EnumSet.of(Permission.QC_READ);
        JobRunner own = startWith(new ScriptedHandler(PERMISSIONS, declared, probe -> {
            recorder.called(PERMISSIONS, probe);
            return JobOutcome.done();
        }));
        declared.add(Permission.RESULT_ENTER);
        enqueue(PERMISSIONS, SEROLOGY, probe());

        own.runBatch(10);

        assertThat(recorder.contexts)
                .singleElement()
                .satisfies(access -> assertThat(access.permissionsIn(SEROLOGY)).containsExactly(Permission.QC_READ));
    }

    // ---- helpers ----

    private JobRunner startWith(ScriptedHandler... registered) {
        return new JobRunner(queue, List.<JobHandler<?>>of(registered), jsonMapper, transactionManager, properties);
    }

    private static ScriptedHandler handler(String kind, Set<Permission> permissions) {
        return new ScriptedHandler(kind, permissions, probe -> JobOutcome.done());
    }

    private static Probe probe() {
        return new Probe(UUID.randomUUID(), false);
    }

    /** Enqueues one job as a producer does: in a task scope of the department, in a transaction. */
    private UUID enqueue(String kind, UUID department, Probe payload) {
        JobQueue port = queue;
        return AccessContextHolder.callInDepartmentTask(
                department,
                "runner-it-enqueue",
                Set.of(Permission.ALERT_READ),
                () -> transaction.execute(
                        status -> port.enqueue(department, kind, payload, null).orElseThrow()));
    }

    private long probeRows() {
        return jdbc.sql("SELECT count(*) FROM runner_it_probe")
                .query(Long.class)
                .single();
    }

    private record Row(
            String status,
            int attempts,
            UUID leaseToken,
            Instant runAfter,
            Instant finishedAt,
            String lastError,
            String outcomeCode) {}

    private Row row(UUID id) {
        return jdbc.sql("""
                        SELECT status, attempts, lease_token, run_after, finished_at, last_error, outcome_code
                          FROM job WHERE id = :id
                        """)
                .param("id", id)
                .query((rs, n) -> new Row(
                        rs.getString("status"),
                        rs.getInt("attempts"),
                        rs.getObject("lease_token", UUID.class),
                        instant(rs.getObject("run_after", OffsetDateTime.class)),
                        instant(rs.getObject("finished_at", OffsetDateTime.class)),
                        rs.getString("last_error"),
                        rs.getString("outcome_code")))
                .single();
    }

    private static Instant instant(OffsetDateTime time) {
        return time == null ? null : time.toInstant();
    }
}
