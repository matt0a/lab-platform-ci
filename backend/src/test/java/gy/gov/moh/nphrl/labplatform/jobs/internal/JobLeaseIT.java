package gy.gov.moh.nphrl.labplatform.jobs.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.jobs.JobOutcome;
import gy.gov.moh.nphrl.labplatform.jobs.JobsClock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Claim, lease, fencing and the attempt limit (main-application plan M2.5), in the shared isolation context and
 * database, without a context of its own: the queue under test is built here on the context's own {@code JdbcClient},
 * mapper and transaction manager, with the production settings (a 5-minute lease, 5 attempts) and a mutable
 * {@link JobsClock} of this test. Its transactions are programmatic, so it behaves exactly as the bean does. That the
 * bean has the defaults and the system clock is {@code JobsStartupIT}'s since M2.7 (plan Amendment 9, correction 6):
 * this shared context's queue clock is the fixed {@code JobsTestClock} since M2.8.
 *
 * <p><b>Isolation from other rows.</b> A claim is cross-department and takes any due row. This test's clock stands in
 * the year 2000, so no row written by the application's own clock (2026, for example {@code JdbcJobQueueIT}'s) is ever
 * due or expired for it, and its own rows (all of kind {@value #KIND}, deleted after each test) are never touched by
 * anything else. Every claim result is also checked to hold only this test's kind.
 *
 * <ul>
 *   <li>A claim takes due jobs of every department, oldest first, under new leases, in a transaction committed before
 *       it returns; not-yet-due jobs and a batch's limit are respected.
 *   <li>Two concurrent claimers never claim the same row (a latch starts them together); a row locked by another
 *       transaction is skipped without waiting.
 *   <li>Death after claim: the lease passes; another claim takes the job with {@code attempts = 2} and a new token.
 *   <li>Stale completion: the old token writes nothing and leaves the new owner's outcome.
 *   <li>A fresh RUNNING row is not reclaimed before its lease expires (and is at the expiry).
 *   <li>Abandoned leases up to the limit: after five abandoned claims the next claim fails the job with
 *       {@code LEASE_EXPIRED_AT_LIMIT} and does not return it (that its handler is never called is proven with the
 *       runner, in {@code JobRunnerIT});
 *       later claims never return it; the last token's completion writes nothing.
 *   <li>The fenced outcomes: complete (which clears an earlier attempt's error code), retry and fail, and their
 *       refusals. From M2.5a a completion takes the handler's {@link JobOutcome}: {@code doneWith} stores its code in
 *       {@code outcome_code}, {@code done()} stores none, and a stale token stores nothing.
 * </ul>
 */
class JobLeaseIT extends DepartmentIsolationIT {

    private static final String KIND = "job-lease-it";
    private static final String REASON = "job-lease-test";
    private static final Duration LEASE = Duration.ofMinutes(5);
    private static final int MAX_ATTEMPTS = 5;

    /** This test's time: far before any row the application's own clock writes. */
    private static final Instant T0 = Instant.parse("2000-01-03T12:00:00Z");

    /** A payload with a marker that must never reach a log line. */
    record LeasePayload(UUID reference, String code) {}

    private static final String PAYLOAD_MARKER = "LEASE_TEST_PAYLOAD_MARKER";

    /** A {@link JobsClock} the test moves. */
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

    @Autowired
    private PlatformTransactionManager transactionManager;

    private final MutableJobsClock clock = new MutableJobsClock();
    private JdbcJobQueue queue;
    private TransactionTemplate transaction;

    private final Logger queueLogger = (Logger) LoggerFactory.getLogger(JdbcJobQueue.class);
    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

    @BeforeEach
    void buildTheQueueUnderTest() {
        queue = new JdbcJobQueue(
                jdbc, jsonMapper, transactionManager, clock, new JobsProperties(LEASE, MAX_ATTEMPTS, 10));
        transaction = new TransactionTemplate(transactionManager);
        logged.start();
        queueLogger.addAppender(logged);
    }

    @AfterEach
    void removeThisClassesJobs() {
        queueLogger.detachAppender(logged);
        logged.stop();
        jdbc.sql("DELETE FROM job WHERE kind = :kind").param("kind", KIND).update();
    }

    // ---- the claim ----

    @Test
    void aClaimTakesDueJobsOfEveryDepartmentOldestFirstUnderNewLeases() {
        UUID first = enqueue(SEROLOGY);
        clock.advance(Duration.ofSeconds(1));
        UUID second = enqueue(HAEM_CHEM);
        clock.advance(Duration.ofSeconds(1));
        UUID third = enqueue(SEROLOGY);
        clock.set(T0.plusSeconds(100));
        UUID notYetDue = enqueue(SEROLOGY);
        clock.set(T0.plusSeconds(10));

        List<ClaimedJob> claimed = claim(10);

        assertThat(claimed).extracting(ClaimedJob::id).containsExactly(first, second, third);
        assertThat(claimed).extracting(ClaimedJob::departmentId).containsExactly(SEROLOGY, HAEM_CHEM, SEROLOGY);
        assertThat(claimed).extracting(ClaimedJob::attempts).containsOnly(1);
        assertThat(claimed)
                .extracting(ClaimedJob::leaseToken)
                .doesNotHaveDuplicates()
                .doesNotContainNull();
        assertThat(claimed.getFirst().payloadJson()).contains(PAYLOAD_MARKER);
        for (ClaimedJob job : claimed) {
            Row row = row(job.id());
            assertThat(row.status()).isEqualTo("RUNNING");
            assertThat(row.leaseToken()).isEqualTo(job.leaseToken());
            assertThat(row.leaseExpiresAt()).isEqualTo(T0.plusSeconds(10).plus(LEASE));
            assertThat(row.attempts()).isOne();
        }
        assertThat(row(notYetDue).status()).as("not due yet").isEqualTo("QUEUED");

        clock.set(T0.plusSeconds(100));
        assertThat(claim(10)).extracting(ClaimedJob::id).containsExactly(notYetDue);
    }

    @Test
    void aBatchTakesAtMostItsSizeAndABatchSizeBelowOneIsRefused() {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ids.add(enqueue(SEROLOGY));
            clock.advance(Duration.ofMillis(1));
        }
        assertThat(claim(2)).extracting(ClaimedJob::id).containsExactly(ids.get(0), ids.get(1));
        assertThat(claim(2)).extracting(ClaimedJob::id).containsExactly(ids.get(2), ids.get(3));
        assertThat(claim(2)).extracting(ClaimedJob::id).containsExactly(ids.get(4));
        assertThat(claim(2)).isEmpty();
        assertThatThrownBy(() -> queue.claim(0)).isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * M2.6 (M2-U2 privacy review): the claim reads every department, so it refuses to run inside a caller's transaction
     * or access scope; it runs only as the worker does, and is committed when it returns. (In M2.5 this test claimed
     * inside a caller's transaction that rolled back; that call is now refused.)
     */
    @Test
    void theClaimRefusesACallersTransactionOrScopeAndIsCommittedWhenItReturns() {
        UUID id = enqueue(SEROLOGY);

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> queue.claim(10)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> AccessContextHolder.callInDepartmentTask(
                        SEROLOGY, REASON, Set.of(Permission.ALERT_READ), () -> queue.claim(10)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(row(id).status()).as("nothing claimed by the refused calls").isEqualTo("QUEUED");
        assertThat(row(id).attempts()).isZero();

        assertThat(claim(10)).extracting(ClaimedJob::id).containsExactly(id);
        assertThat(row(id).status())
                .as("read on another connection: the claim committed before it returned")
                .isEqualTo("RUNNING");
    }

    // ---- concurrent claimers ----

    @Test
    void twoConcurrentClaimersNeverClaimTheSameRow() throws Exception {
        Set<UUID> enqueued = new HashSet<>();
        for (int i = 0; i < 30; i++) {
            enqueued.add(enqueue(i % 2 == 0 ? SEROLOGY : HAEM_CHEM));
        }
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<List<UUID>>> claimers = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                claimers.add(pool.submit(() -> {
                    start.await();
                    List<UUID> mine = new ArrayList<>();
                    List<ClaimedJob> batch;
                    while (!(batch = claim(3)).isEmpty()) {
                        batch.forEach(job -> mine.add(job.id()));
                    }
                    return mine;
                }));
            }
            start.countDown();
            List<UUID> all = new ArrayList<>();
            for (Future<List<UUID>> claimer : claimers) {
                all.addAll(claimer.get(60, TimeUnit.SECONDS));
            }

            assertThat(all).as("no row claimed twice").doesNotHaveDuplicates();
            assertThat(all).containsExactlyInAnyOrderElementsOf(enqueued);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.sql("SELECT count(*) FROM job WHERE kind = :kind AND (status <> 'RUNNING' OR attempts <> 1)")
                        .param("kind", KIND)
                        .query(Long.class)
                        .single())
                .as("every job claimed exactly once")
                .isZero();
    }

    @Test
    void aRowLockedByAnotherTransactionIsSkippedWithoutWaiting() throws Exception {
        UUID locked = enqueue(SEROLOGY);
        clock.advance(Duration.ofMillis(1));
        UUID free = enqueue(HAEM_CHEM);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> holder = pool.submit(() -> transaction.executeWithoutResult(status -> {
                jdbc.sql("SELECT id FROM job WHERE id = :id FOR UPDATE")
                        .param("id", locked)
                        .query(UUID.class)
                        .single();
                held.countDown();
                try {
                    release.await(60, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();

            long started = System.nanoTime();
            List<ClaimedJob> claimed = claim(10);
            Duration took = Duration.ofNanos(System.nanoTime() - started);

            assertThat(claimed).extracting(ClaimedJob::id).containsExactly(free);
            assertThat(took).as("SKIP LOCKED: no wait for the held row").isLessThan(Duration.ofSeconds(10));
            release.countDown();
            holder.get(30, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(claim(10)).extracting(ClaimedJob::id).containsExactly(locked);
    }

    // ---- leases ----

    @Test
    void afterDeathAfterClaimTheLeasePassesAndAnotherClaimTakesTheJobWithANewToken() {
        UUID id = enqueue(SEROLOGY);
        ClaimedJob first = claimOnly(id);
        assertThat(first.attempts()).isOne();
        // The first worker dies here: the job is never run and never completed.

        clock.advance(LEASE);
        ClaimedJob second = claimOnly(id);

        assertThat(second.attempts()).isEqualTo(2);
        assertThat(second.leaseToken()).isNotEqualTo(first.leaseToken());
        Row row = row(id);
        assertThat(row.status()).isEqualTo("RUNNING");
        assertThat(row.leaseToken()).isEqualTo(second.leaseToken());
        assertThat(row.leaseExpiresAt()).isEqualTo(T0.plus(LEASE).plus(LEASE));
    }

    @Test
    void aStaleCompletionWritesNothingAndLeavesTheNewOwnersOutcome() {
        UUID id = enqueue(SEROLOGY);
        ClaimedJob stale = claimOnly(id);
        clock.advance(LEASE.plusSeconds(1));
        ClaimedJob current = claimOnly(id);

        assertThat(queue.complete(stale, JobOutcome.done())).as("old token").isFalse();
        assertThat(queue.retry(stale, Duration.ofSeconds(30), "STALE_RETRY")).isFalse();
        assertThat(queue.fail(stale, "STALE_FAIL")).isFalse();
        Row running = row(id);
        assertThat(running.status()).isEqualTo("RUNNING");
        assertThat(running.leaseToken()).isEqualTo(current.leaseToken());
        assertThat(running.lastError()).isNull();

        clock.advance(Duration.ofSeconds(2));
        assertThat(queue.complete(current, JobOutcome.done())).isTrue();
        assertThat(queue.complete(stale, JobOutcome.done()))
                .as("old token after the new owner's completion")
                .isFalse();
        assertThat(queue.complete(current, JobOutcome.done()))
                .as("a second completion")
                .isFalse();

        Row done = row(id);
        assertThat(done.status()).isEqualTo("DONE");
        assertThat(done.finishedAt()).isEqualTo(clock.now());
        assertThat(done.leaseToken()).isNull();
        assertThat(done.leaseExpiresAt()).isNull();
        assertThat(done.lastError()).isNull();
        assertThat(done.attempts()).isEqualTo(2);

        assertThat(lostLeaseLines())
                .hasSize(5)
                .allSatisfy(line -> assertThat(line)
                        .contains(id.toString())
                        .contains(KIND)
                        .doesNotContain(PAYLOAD_MARKER)
                        .doesNotContain(stale.leaseToken().toString())
                        .doesNotContain(current.leaseToken().toString()));
    }

    @Test
    void aFreshRunningRowIsNotReclaimedBeforeItsLeaseExpires() {
        UUID id = enqueue(SEROLOGY);
        ClaimedJob claimed = claimOnly(id);

        clock.advance(LEASE.minusSeconds(1));
        assertThat(claim(10)).isEmpty();
        clock.set(T0.plus(LEASE).minusNanos(1_000));
        assertThat(claim(10)).as("one microsecond before the expiry").isEmpty();

        Row row = row(id);
        assertThat(row.status()).isEqualTo("RUNNING");
        assertThat(row.leaseToken()).isEqualTo(claimed.leaseToken());
        assertThat(row.attempts()).isOne();

        clock.set(T0.plus(LEASE));
        assertThat(claim(10)).as("at the expiry").extracting(ClaimedJob::id).containsExactly(id);
    }

    @Test
    void abandonedLeasesUpToTheLimitFailTheJobWithoutAHandlerCall() {
        // The claim has no path to a handler, and the failed job is never returned. That a registered handler is really
        // never called is proven with the runner, in JobRunnerIT.aJobAbandonedUpToTheLimitIsFailedWithoutItsHandler
        // (M2.6).
        UUID id = enqueue(SEROLOGY);
        String dedupeKey = row(id).dedupeKey();

        ClaimedJob last = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            last = claimOnly(id);
            assertThat(last.attempts()).isEqualTo(attempt);
            clock.advance(LEASE);
        }

        List<ClaimedJob> afterLimit = claim(10);

        assertThat(afterLimit).as("not returned").isEmpty();
        Row failed = row(id);
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.lastError()).isEqualTo("LEASE_EXPIRED_AT_LIMIT");
        assertThat(failed.finishedAt()).isEqualTo(clock.now());
        assertThat(failed.leaseToken()).isNull();
        assertThat(failed.leaseExpiresAt()).isNull();
        assertThat(failed.attempts()).isEqualTo(MAX_ATTEMPTS);

        for (int i = 0; i < 3; i++) {
            clock.advance(LEASE);
            assertThat(claim(10)).as("never returned again").isEmpty();
        }
        assertThat(queue.complete(last, JobOutcome.done()))
                .as("the last token after the failure")
                .isFalse();
        assertThat(row(id).status()).isEqualTo("FAILED");

        List<String> warnings = logged.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .filter(line -> line.contains("attempt limit"))
                .toList();
        assertThat(warnings)
                .singleElement()
                .satisfies(line -> assertThat(line)
                        .contains(id.toString())
                        .contains(KIND)
                        .doesNotContain(PAYLOAD_MARKER)
                        .doesNotContain(dedupeKey));
    }

    @Test
    void aJobBelowTheLimitWithAFreshLeaseIsNotFailed() {
        UUID id = enqueue(SEROLOGY);
        for (int attempt = 1; attempt < MAX_ATTEMPTS; attempt++) {
            claimOnly(id);
            clock.advance(LEASE);
        }
        ClaimedJob fifth = claimOnly(id);
        assertThat(fifth.attempts()).isEqualTo(MAX_ATTEMPTS);

        clock.advance(LEASE.minusSeconds(1));
        assertThat(claim(10)).isEmpty();
        assertThat(row(id).status())
                .as("at the limit, but its lease has not expired: still the worker's")
                .isEqualTo("RUNNING");
        assertThat(queue.complete(fifth, JobOutcome.done())).isTrue();
        assertThat(row(id).status()).isEqualTo("DONE");
    }

    // ---- the fenced outcomes ----

    @Test
    void aRetryQueuesTheJobAgainAfterItsDelayWithItsCode() {
        UUID id = enqueue(SEROLOGY);
        ClaimedJob claimed = claimOnly(id);
        clock.advance(Duration.ofSeconds(3));

        assertThat(queue.retry(claimed, Duration.ofSeconds(30), "SEND_FAILED")).isTrue();

        Row queued = row(id);
        assertThat(queued.status()).isEqualTo("QUEUED");
        assertThat(queued.runAfter()).isEqualTo(clock.now().plusSeconds(30));
        assertThat(queued.lastError()).isEqualTo("SEND_FAILED");
        assertThat(queued.leaseToken()).isNull();
        assertThat(queued.leaseExpiresAt()).isNull();
        assertThat(queued.finishedAt()).isNull();
        assertThat(queued.attempts()).isOne();

        clock.advance(Duration.ofSeconds(29));
        assertThat(claim(10)).as("not due before its delay").isEmpty();
        clock.advance(Duration.ofSeconds(1));
        assertThat(claimOnly(id).attempts()).isEqualTo(2);
    }

    @Test
    void aFailureIsRecordedWithItsCode() {
        UUID id = enqueue(SEROLOGY);
        ClaimedJob claimed = claimOnly(id);
        clock.advance(Duration.ofSeconds(4));

        assertThat(queue.fail(claimed, "NO_HANDLER")).isTrue();

        Row failed = row(id);
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.lastError()).isEqualTo("NO_HANDLER");
        assertThat(failed.finishedAt()).isEqualTo(clock.now());
        assertThat(failed.leaseToken()).isNull();
        assertThat(failed.leaseExpiresAt()).isNull();
        clock.advance(LEASE.multipliedBy(2));
        assertThat(claim(10)).as("a failed job is never claimed").isEmpty();
    }

    @Test
    void aJobThatFailedOnceAndThenSucceededShowsNoError() {
        UUID id = enqueue(HAEM_CHEM);
        ClaimedJob first = claimOnly(id);
        assertThat(queue.retry(first, Duration.ofSeconds(30), "SEND_FAILED")).isTrue();
        assertThat(row(id).lastError()).isEqualTo("SEND_FAILED");

        clock.advance(Duration.ofSeconds(30));
        ClaimedJob second = claimOnly(id);
        clock.advance(Duration.ofSeconds(2));
        assertThat(queue.complete(second, JobOutcome.done())).isTrue();

        Row done = row(id);
        assertThat(done.status()).isEqualTo("DONE");
        assertThat(done.lastError()).as("the earlier attempt's code is cleared").isNull();
        assertThat(done.finishedAt()).isEqualTo(clock.now());
        assertThat(done.leaseToken()).isNull();
        assertThat(done.leaseExpiresAt()).isNull();
        assertThat(done.attempts()).isEqualTo(2);
    }

    // ---- a finished job's outcome (M2.5a) ----

    @Test
    void aCompletionWithAnOutcomeCodeStoresItAndClearsTheLastError() {
        UUID id = enqueue(SEROLOGY);
        ClaimedJob first = claimOnly(id);
        assertThat(queue.retry(first, Duration.ofSeconds(30), "SEND_FAILED")).isTrue();
        clock.advance(Duration.ofSeconds(30));
        ClaimedJob second = claimOnly(id);

        assertThat(queue.complete(second, JobOutcome.doneWith("TEST_SKIPPED"))).isTrue();

        Row done = row(id);
        assertThat(done.status()).isEqualTo("DONE");
        assertThat(done.outcomeCode()).isEqualTo("TEST_SKIPPED");
        assertThat(done.lastError()).as("an outcome is not an error").isNull();
        assertThat(done.finishedAt()).isEqualTo(clock.now());
        assertThat(done.leaseToken()).isNull();
        clock.advance(LEASE.multipliedBy(3));
        assertThat(claim(10)).as("a finished job is never claimed again").isEmpty();
    }

    @Test
    void aCompletionWithDoneStoresNoOutcomeCode() {
        UUID id = enqueue(HAEM_CHEM);
        ClaimedJob claimed = claimOnly(id);

        assertThat(queue.complete(claimed, JobOutcome.done())).isTrue();

        Row done = row(id);
        assertThat(done.status()).isEqualTo("DONE");
        assertThat(done.outcomeCode()).isNull();
        assertThat(done.lastError()).isNull();
    }

    @Test
    void aStaleCompletionWithAnOutcomeStoresNothing() {
        UUID id = enqueue(SEROLOGY);
        ClaimedJob stale = claimOnly(id);
        clock.advance(LEASE);
        ClaimedJob current = claimOnly(id);

        assertThat(queue.complete(stale, JobOutcome.doneWith("TEST_SKIPPED"))).isFalse();

        Row running = row(id);
        assertThat(running.status()).isEqualTo("RUNNING");
        assertThat(running.outcomeCode()).isNull();
        assertThat(running.leaseToken()).isEqualTo(current.leaseToken());
        assertThat(running.finishedAt()).isNull();

        assertThat(queue.complete(current, JobOutcome.done())).isTrue();
        assertThat(row(id).outcomeCode()).as("the current owner's outcome").isNull();
    }

    @Test
    void aCompletionWithoutAnOutcomeIsRefusedWithoutWriting() {
        UUID id = enqueue(SEROLOGY);
        ClaimedJob claimed = claimOnly(id);

        assertThatThrownBy(() -> queue.complete(claimed, null)).isInstanceOf(NullPointerException.class);

        Row row = row(id);
        assertThat(row.status()).isEqualTo("RUNNING");
        assertThat(row.leaseToken()).isEqualTo(claimed.leaseToken());
    }

    @Test
    void malformedCodesAndDelaysAreRefusedWithoutWriting() {
        UUID id = enqueue(SEROLOGY);
        ClaimedJob claimed = claimOnly(id);

        assertThatThrownBy(() -> queue.fail(claimed, "Connection refused (test only)"))
                .isInstanceOf(IllegalArgumentException.class)
                .message()
                .doesNotContain("Connection refused");
        assertThatThrownBy(() -> queue.fail(claimed, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> queue.retry(claimed, Duration.ofSeconds(30), "has space"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> queue.retry(claimed, Duration.ofSeconds(-1), "SEND_FAILED"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> queue.fail(claimed, "E".repeat(65))).isInstanceOf(IllegalArgumentException.class);

        Row row = row(id);
        assertThat(row.status()).isEqualTo("RUNNING");
        assertThat(row.leaseToken()).isEqualTo(claimed.leaseToken());
        assertThat(row.lastError()).isNull();
    }

    // ---- helpers ----

    /** Enqueues one job of this test's kind in a task scope of {@code department}, at the test's clock. */
    private UUID enqueue(UUID department) {
        String dedupeKey = KIND + "/" + UUID.randomUUID();
        return AccessContextHolder.callInDepartmentTask(
                department,
                REASON,
                Set.of(Permission.ALERT_READ),
                () -> transaction.execute(status -> queue.enqueue(
                                department, KIND, new LeasePayload(UUID.randomUUID(), PAYLOAD_MARKER), dedupeKey)
                        .orElseThrow()));
    }

    /** A claim of up to {@code batchSize} jobs, checked to hold only this test's kind (see the class comment). */
    private List<ClaimedJob> claim(int batchSize) {
        List<ClaimedJob> claimed = queue.claim(batchSize);
        // allSatisfy, not containsOnly: an empty claim is a valid result.
        assertThat(claimed).allSatisfy(job -> assertThat(job.kind()).isEqualTo(KIND));
        return claimed;
    }

    /** A claim that must return exactly the job {@code id}. */
    private ClaimedJob claimOnly(UUID id) {
        List<ClaimedJob> claimed = claim(10);
        assertThat(claimed).extracting(ClaimedJob::id).containsExactly(id);
        return claimed.getFirst();
    }

    private List<String> lostLeaseLines() {
        return logged.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .filter(line -> line.contains("lease lost"))
                .toList();
    }

    private record Row(
            String status,
            int attempts,
            UUID leaseToken,
            Instant leaseExpiresAt,
            Instant runAfter,
            Instant finishedAt,
            String lastError,
            String dedupeKey,
            String outcomeCode) {}

    private Row row(UUID id) {
        return jdbc.sql("""
                        SELECT status, attempts, lease_token, lease_expires_at, run_after, finished_at, last_error,
                               dedupe_key, outcome_code
                          FROM job WHERE id = :id
                        """)
                .param("id", id)
                .query((rs, n) -> new Row(
                        rs.getString("status"),
                        rs.getInt("attempts"),
                        rs.getObject("lease_token", UUID.class),
                        instant(rs.getObject("lease_expires_at", OffsetDateTime.class)),
                        instant(rs.getObject("run_after", OffsetDateTime.class)),
                        instant(rs.getObject("finished_at", OffsetDateTime.class)),
                        rs.getString("last_error"),
                        rs.getString("dedupe_key"),
                        rs.getString("outcome_code")))
                .single();
    }

    private static Instant instant(OffsetDateTime time) {
        return time == null ? null : time.toInstant();
    }
}
