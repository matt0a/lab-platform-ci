package gy.gov.moh.nphrl.labplatform.alerts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.awaitility.Awaitility.await;

import gy.gov.moh.nphrl.labplatform.LockWaits;
import gy.gov.moh.nphrl.labplatform.jobs.JobsClock;
import gy.gov.moh.nphrl.labplatform.jobs.internal.JobsTestClock;
import gy.gov.moh.nphrl.labplatform.qc.QcEventOrigin;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectRulesAdded;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Queue isolation between tests (main-application plan M2.8), in the shared isolation context and database: what
 * {@code DepartmentIsolationIT} does before every test, and the queue helpers of {@link AlertsSupport}.
 *
 * <ul>
 *   <li><b>The reset</b> (methods 1 and 2, in this order): the first test leaves jobs in every state behind (the due
 *       {@code alert-email} jobs that the producer enqueued for real notifications of Haem/Chem, from M2.10, where
 *       one such job was planted before; the other jobs in Serology: a {@code FAILED} job, a retry due one second after
 *       the fixed time, a {@code RUNNING} job whose lease has expired, a queued job of a test-only kind, and a
 *       {@code DONE} job) and moves the queue clock forward; the second finds the queue empty,
 *       the clock back at {@link JobsTestClock#FIXED}, and a drain that claims nothing.
 *   <li><b>The quiescence wait, and the order "wait, then reset"</b> (methods 3 and 4, in this order): the third test
 *       ends while a QC alert delivery is held on a row lock, in a transaction that also holds an uncommitted job row
 *       (a late producer's job); a thread of its own commits that transaction {@link #RELEASE_AFTER} later, which
 *       releases the lock and makes the job visible in one step, before the delivery can finish. The fourth finds that
 *       the delivery was still running when its wait began, had completed before the test itself began, and that the
 *       late job is gone: the reset ran after the wait. Had the reset run first, it would not have seen the uncommitted
 *       row, and the row would still be there. A further test shows the time-out's message (listener and status only),
 *       and one pins the two listener ids the wait watches and that no incomplete alert publication has a NULL status
 *       (which the wait's query would not see).
 *   <li><b>The three assertions</b> on planted rows: {@code assertQueueEmpty}, {@code assertNothingPending} and
 *       {@code assertDeferredRetriesOnly}, each passing and failing exactly where its meaning says, and never naming a
 *       payload: every planted payload carries a patient-code-shaped synthetic marker ({@value #PAYLOAD_MARKER}) and a
 *       notification id, and no failure message holds either.
 *   <li><b>The fixed clock</b>: a planted retry is not due, although its time is weeks before the wall clock, until the
 *       test moves the queue clock.
 * </ul>
 *
 * <p>Rows are planted by plain SQL with the states the queue writes (V36, V37: a lease on {@code RUNNING} rows only,
 * {@code finished_at} on {@code DONE} and {@code FAILED} rows only, no {@code last_error} on a {@code DONE} row). The
 * only job these tests drain is of the test-only kind {@value #TEST_ONLY_KIND}, which no handler ever declares, so it
 * fails with {@code NO_HANDLER}; the planted {@code alert-email} rows are never drained. No test here deletes a job
 * row: the reset before the next test does.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class QueueIsolationIT extends AlertsSupport {

    static final String ALERT_EMAIL = "alert-email";
    static final String TEST_ONLY_KIND = "queue-isolation-test-only";

    /** Shaped like a patient code (synthetic): written into every planted payload, never into a failure message. */
    static final String PAYLOAD_MARKER = "P-7F3K9Q";

    static final Instant FIXED = JobsTestClock.FIXED;

    /**
     * How long the third test's transaction (its lock and its late job) is held after the test ends. The fourth test
     * proves something only if its wait begins before this, so the margin covers a stall of this laptop between two
     * tests (JUnit's and Spring's work between them is normally milliseconds). It must also end well inside the wait's
     * bound ({@code DepartmentIsolationIT.QUIESCENCE_BOUND}, 10 seconds), which starts no earlier than the third test's
     * end: 5 seconds leaves about 5 seconds for the released delivery to finish, which takes well under one. No other
     * number in this class depends on it.
     */
    static final Duration RELEASE_AFTER = Duration.ofSeconds(5);

    /** Set by the first test, read by the second: the second proves nothing unless the first ran before it. */
    private static volatile boolean firstLeftItsJobs;

    /** Set by the third test, read by the fourth. */
    private static volatile UUID inFlightEventId;

    private static volatile UUID inFlightRunId;

    /** Set by the third test's releasing thread once the late job is committed; read by the fourth. */
    private static volatile boolean lateJobCommitted;

    @Autowired
    private JobsClock contextJobsClock;

    // ---- the reset (methods 1 and 2) ----

    @Test
    @Order(1)
    void firstLeavesJobsInEveryStateAndTheQueueClockMovedForward() throws Exception {
        assertQueueEmpty();
        assertThat(jobsClock.now()).isEqualTo(FIXED);

        // A real notification of Haem/Chem, through the real QC entry and alert listener (as QcAlertsIT's first case).
        QcTest test = numericTest(HAEM_CHEM);
        UUID level1 = lot(test, 1);
        UUID level2 = lot(test, 2);
        UUID run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 103.5), reading(level2, 196.5)));
        assertThat(awaitDeliveries(run)).isOne();
        // From M2.10 the producer itself leaves the due alert-email jobs for the real notifications of Haem/Chem (one
        // per notification; planting another with the same dedupe key would be refused), so none is planted here.
        List<String> producerJobs = jdbc.sql("""
                        SELECT payload ->> 'notificationId' FROM job
                         WHERE kind = :kind AND department_id = :department AND status = 'QUEUED' AND attempts = 0
                        """)
                .param("kind", ALERT_EMAIL)
                .param("department", HAEM_CHEM)
                .query(String.class)
                .list();
        assertThat(producerJobs)
                .isNotEmpty()
                .containsExactlyInAnyOrderElementsOf(
                        notificationIdsOf(run).stream().map(UUID::toString).toList());

        plantFailed(SEROLOGY, TEST_ONLY_KIND, UUID.randomUUID());
        plantRetry(TEST_ONLY_KIND, UUID.randomUUID(), 1, FIXED.plusSeconds(1));
        plantRunning(SEROLOGY, TEST_ONLY_KIND, FIXED.minusSeconds(1));
        plantQueued(SEROLOGY, TEST_ONLY_KIND, UUID.randomUUID(), FIXED, 0, null, null);
        plantDone(SEROLOGY, TEST_ONLY_KIND, UUID.randomUUID());
        jobsClock.advance(Duration.ofHours(1));

        List<String> expectedStatuses =
                new java.util.ArrayList<>(java.util.Collections.nCopies(producerJobs.size(), "QUEUED"));
        expectedStatuses.addAll(List.of("QUEUED", "QUEUED", "RUNNING", "FAILED", "DONE"));
        assertThat(statuses()).containsExactlyInAnyOrderElementsOf(expectedStatuses);
        assertThat(jobsClock.now()).isEqualTo(FIXED.plus(Duration.ofHours(1)));
        firstLeftItsJobs = true;
    }

    @Test
    @Order(2)
    void secondStartsWithAnEmptyQueueTheClockAtItsFixedInstantAndNothingToRun() {
        assertThat(firstLeftItsJobs)
                .as("runs after the first test of this class (method order)")
                .isTrue();

        assertQueueEmpty();
        assertThat(jobsClock.now()).isEqualTo(FIXED);
        assertThat(contextJobsClock.now()).as("the clock the queue reads").isEqualTo(FIXED);
        assertThat(drainEmailJobs()).as("the drain attempts nothing").isZero();
        assertQueueEmpty();
    }

    // ---- the quiescence wait (methods 3 and 4) ----

    @Test
    @Order(3)
    void thirdEndsWhileAnAlertDeliveryIsStillRunning() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID run = sqlRun(test, T);
        QcRunRejectRulesAdded event = rejection(HAEM_CHEM, run, QcEventOrigin.ENTRY, "1-3s");
        Connection held = holdLock("SELECT id FROM qc_run WHERE id = ? FOR UPDATE", run);
        boolean handedOver = false;
        try {
            // A late producer's job, in the transaction that holds the lock: it becomes visible only when that
            // transaction commits, which is also what lets the delivery finish.
            UUID lateJob = insertUncommittedJob(held);
            assertThat(jdbc.sql("SELECT count(*) FROM job WHERE id = :id")
                            .param("id", lateJob)
                            .query(Long.class)
                            .single())
                    .as("not visible before its commit")
                    .isZero();

            publish(event);
            assertNoIncompleteAlertPublicationWithoutStatus();
            LockWaits.awaitBlockedBy(jdbc, held, "%INSERT INTO alert_event%", 1, Duration.ofSeconds(30));
            // The publication observed in flight has a status the wait reads (non-null: PROCESSING).
            await().atMost(WAIT).until(() -> "PROCESSING".equals(qcPublicationStatus(event.eventId())));
            assertThat(qcPublicationListenerId(event.eventId()))
                    .as("a real publication has the id the wait watches")
                    .isEqualTo(QC_ALERT_LISTENER_ID);
            assertNoIncompleteAlertPublicationWithoutStatus();

            inFlightEventId = event.eventId();
            inFlightRunId = run;
            lateJobCommitted = false;
            releaseLater(held);
            handedOver = true;
        } finally {
            if (!handedOver) {
                held.close(); // closing rolls back
            }
        }
    }

    @Test
    @Order(4)
    void fourthStartsOnlyOnceThatDeliveryHasSettled() {
        assertThat(inFlightEventId)
                .as("runs after the third test of this class (method order)")
                .isNotNull();

        assertThat(alertDeliveryWasInFlightAtStart())
                .as("the third test's delivery was still running when this test's wait began")
                .isTrue();
        assertThat(qcPublicationStatus(inFlightEventId))
                .as("completed before the test began: nothing waits here")
                .isEqualTo("COMPLETED");
        assertThat(alertRules(inFlightRunId)).containsExactly("1-3s");

        // The late job was committed (the releasing thread sets the flag just after its commit returns, so it may trail
        // the delivery by a moment) ...
        await().atMost(Duration.ofSeconds(5)).until(() -> lateJobCommitted);
        // ... and the reset, which runs after the wait, removed it.
        assertQueueEmpty();
    }

    @Test
    void theWaitFailsOnItsTimeOutNamingTheListenerAndTheStatusOnly() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID run = sqlRun(test, T);
        QcRunRejectRulesAdded event = rejection(HAEM_CHEM, run, QcEventOrigin.ENTRY, "1-3s");
        Throwable timedOut;
        Duration took;
        try (Connection held = holdLock("SELECT id FROM qc_run WHERE id = ? FOR UPDATE", run)) {
            publish(event);
            LockWaits.awaitBlockedBy(jdbc, held, "%INSERT INTO alert_event%", 1, Duration.ofSeconds(30));
            await().atMost(WAIT).until(() -> "PROCESSING".equals(qcPublicationStatus(event.eventId())));
            assertNoIncompleteAlertPublicationWithoutStatus();

            long started = System.nanoTime();
            timedOut = catchThrowable(() -> awaitAlertDeliveriesSettled(Duration.ofSeconds(1)));
            took = Duration.ofNanos(System.nanoTime() - started);
            held.rollback();
        }

        assertThat(timedOut)
                .isInstanceOf(AssertionError.class)
                .hasMessage("Alert deliveries still in flight after 1 s before the test: QcAlertListener PROCESSING");
        assertThat(timedOut.getMessage())
                .doesNotContain(run.toString())
                .doesNotContain(event.eventId().toString())
                .doesNotContain(HAEM_CHEM.toString())
                .doesNotContain(test.code());
        assertThat(took).as("it waited its bound").isGreaterThanOrEqualTo(Duration.ofSeconds(1));

        await().atMost(WAIT).until(() -> "COMPLETED".equals(qcPublicationStatus(event.eventId())));
        awaitAlertDeliveriesSettled(Duration.ofSeconds(1));
        assertThat(alertRules(run)).containsExactly("1-3s");
    }

    @Test
    void theWaitWatchesTheIdsOfBothAlertListeners() {
        assertThat(QC_ALERT_LISTENER_ID)
                .isEqualTo(QcAlertListener.class.getName() + ".on(" + QcRunRejectRulesAdded.class.getName() + ")");
        assertThat(CRE_ALERT_LISTENER_ID).isEqualTo(CRE_ALERT_LISTENER);
        // Over every publication this class and the tests before it in this database left (methods 3 and the time-out
        // test also check while their own delivery is in flight).
        assertNoIncompleteAlertPublicationWithoutStatus();
    }

    // ---- the three assertions, on planted rows ----

    @Test
    void withOnlyDoneRowsNothingIsPendingButTheQueueIsNotEmpty() {
        UUID notification = UUID.randomUUID();
        UUID done = plantDone(SEROLOGY, ALERT_EMAIL, notification);
        UUID other = plantDone(HAEM_CHEM, TEST_ONLY_KIND, UUID.randomUUID());

        assertNothingPending();
        assertDeferredRetriesOnly(List.of());

        Throwable thrown = catchThrowable(this::assertQueueEmpty);
        assertThat(thrown).isInstanceOf(AssertionError.class);
        assertThat(thrown.getMessage())
                .contains("job " + done + " (" + ALERT_EMAIL + ") DONE")
                .contains("job " + other + " (" + TEST_ONLY_KIND + ") DONE")
                .doesNotContain(PAYLOAD_MARKER)
                .doesNotContain(notification.toString());
    }

    /** The kinds of pending row, each planted alone beside {@code DONE} rows. */
    enum Pending {
        QUEUED_DUE,
        DEFERRED_RETRY,
        RUNNING,
        FAILED
    }

    @ParameterizedTest
    @EnumSource(Pending.class)
    void onePendingRowBesideDoneRowsFailsNothingPendingAndIsNamedByIdKindAndStatus(Pending pending) {
        UUID done = plantDone(SEROLOGY, ALERT_EMAIL, UUID.randomUUID());
        UUID otherDone = plantDone(HAEM_CHEM, ALERT_EMAIL, UUID.randomUUID());
        UUID notification = UUID.randomUUID();
        UUID planted = switch (pending) {
            case QUEUED_DUE -> plantQueued(SEROLOGY, TEST_ONLY_KIND, notification, FIXED, 0, null, null);
            case DEFERRED_RETRY -> plantRetry(TEST_ONLY_KIND, notification, 1, FIXED.plus(FIRST_RETRY_DELAY));
            case RUNNING -> plantRunning(SEROLOGY, TEST_ONLY_KIND, FIXED.plus(Duration.ofMinutes(5)));
            case FAILED -> plantFailed(SEROLOGY, TEST_ONLY_KIND, notification);
        };
        String status = switch (pending) {
            case QUEUED_DUE, DEFERRED_RETRY -> "QUEUED";
            case RUNNING -> "RUNNING";
            case FAILED -> "FAILED";
        };

        Throwable thrown = catchThrowable(this::assertNothingPending);

        assertThat(thrown).isInstanceOf(AssertionError.class);
        assertThat(thrown.getMessage())
                .contains("job " + planted + " (" + TEST_ONLY_KIND + ") " + status)
                .doesNotContain(done.toString())
                .doesNotContain(otherDone.toString())
                .doesNotContain(PAYLOAD_MARKER)
                .doesNotContain(notification.toString());
    }

    @Test
    void exactlyThePlantedDeferredRetryBesideDoneRowsPasses() {
        plantDone(SEROLOGY, ALERT_EMAIL, UUID.randomUUID());
        plantDone(HAEM_CHEM, ALERT_EMAIL, UUID.randomUUID());
        UUID notification = UUID.randomUUID();
        plantRetry(ALERT_EMAIL, notification, 1, FIXED.plus(FIRST_RETRY_DELAY));

        assertDeferredRetriesOnly(List.of(notification));
    }

    @Test
    void aMissingRetryFailsAndIsCountedWithoutItsNotification() {
        plantDone(SEROLOGY, ALERT_EMAIL, UUID.randomUUID());
        UUID present = UUID.randomUUID();
        UUID missing = UUID.randomUUID();
        plantRetry(ALERT_EMAIL, present, 1, FIXED.plus(FIRST_RETRY_DELAY));

        Throwable thrown = catchThrowable(() -> assertDeferredRetriesOnly(List.of(present, missing)));

        assertThat(thrown).isInstanceOf(AssertionError.class);
        assertThat(thrown.getMessage())
                .contains("1 expected deferred retry missing")
                .doesNotContain(present.toString())
                .doesNotContain(missing.toString())
                .doesNotContain(PAYLOAD_MARKER);
    }

    @Test
    void anExtraRetryFailsAndIsNamed() {
        UUID expected = UUID.randomUUID();
        UUID extraNotification = UUID.randomUUID();
        UUID kept = plantRetry(ALERT_EMAIL, expected, 1, FIXED.plus(FIRST_RETRY_DELAY));
        UUID extra = plantRetry(ALERT_EMAIL, extraNotification, 1, FIXED.plus(FIRST_RETRY_DELAY));

        Throwable thrown = catchThrowable(() -> assertDeferredRetriesOnly(List.of(expected)));

        assertThat(thrown).isInstanceOf(AssertionError.class);
        assertThat(thrown.getMessage())
                .contains("job " + extra + " (" + ALERT_EMAIL + ") QUEUED: not an expected retry")
                .doesNotContain(kept.toString())
                .doesNotContain(extraNotification.toString())
                .doesNotContain(PAYLOAD_MARKER);
    }

    @Test
    void aSecondRetryForTheSameNotificationFails() {
        UUID notification = UUID.randomUUID();
        UUID first = plantRetry(ALERT_EMAIL, notification, 1, FIXED.plus(FIRST_RETRY_DELAY));
        UUID second = plantRetry(ALERT_EMAIL, notification, 1, FIXED.plus(FIRST_RETRY_DELAY));

        Throwable thrown = catchThrowable(() -> assertDeferredRetriesOnly(List.of(notification)));

        assertThat(thrown).isInstanceOf(AssertionError.class);
        // Rows are read in id order; two UUIDv7 ids of the same millisecond have no set order, so either may be named.
        String suffix = " (" + ALERT_EMAIL + ") QUEUED: a second retry for the same notification";
        assertThat(thrown.getMessage())
                .containsAnyOf("job " + first + suffix, "job " + second + suffix)
                .doesNotContain(notification.toString());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 2, 5})
    void aRetryWithOtherAttemptsFails(int attempts) {
        UUID notification = UUID.randomUUID();
        UUID retry = plantRetry(ALERT_EMAIL, notification, attempts, FIXED.plus(FIRST_RETRY_DELAY));

        Throwable thrown = catchThrowable(() -> assertDeferredRetriesOnly(List.of(notification)));

        assertThat(thrown).isInstanceOf(AssertionError.class);
        assertThat(thrown.getMessage())
                .contains("job " + retry + " (" + ALERT_EMAIL + ") QUEUED: attempts is not 1")
                .doesNotContain(notification.toString());
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 29, 31, 3600})
    void aRetryDueAtAnotherTimeFails(long secondsAfterTheFixedTime) {
        UUID notification = UUID.randomUUID();
        UUID retry = plantRetry(ALERT_EMAIL, notification, 1, FIXED.plusSeconds(secondsAfterTheFixedTime));

        Throwable thrown = catchThrowable(() -> assertDeferredRetriesOnly(List.of(notification)));

        assertThat(thrown).isInstanceOf(AssertionError.class);
        assertThat(thrown.getMessage())
                .contains("job " + retry + " (" + ALERT_EMAIL + ") QUEUED: not due 30 seconds after the fixed time")
                .doesNotContain(notification.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"FAILED", "RUNNING"})
    void aFailedOrRunningRowBesideTheExpectedRetryFails(String status) {
        UUID notification = UUID.randomUUID();
        plantRetry(ALERT_EMAIL, notification, 1, FIXED.plus(FIRST_RETRY_DELAY));
        UUID other = UUID.randomUUID();
        UUID planted = status.equals("FAILED")
                ? plantFailed(SEROLOGY, ALERT_EMAIL, other)
                : plantRunning(SEROLOGY, ALERT_EMAIL, FIXED.plus(Duration.ofMinutes(5)));

        Throwable thrown = catchThrowable(() -> assertDeferredRetriesOnly(List.of(notification)));

        assertThat(thrown).isInstanceOf(AssertionError.class);
        assertThat(thrown.getMessage())
                .contains("job " + planted + " (" + ALERT_EMAIL + ") " + status)
                .doesNotContain(notification.toString())
                .doesNotContain(other.toString())
                .doesNotContain(PAYLOAD_MARKER);
    }

    // ---- the fixed clock ----

    /**
     * The planted retry's time is weeks before the wall clock, so a system clock would make it due at once; the fixed
     * queue clock keeps it waiting until the test moves the clock.
     */
    @Test
    void aRetryIsNotDueUntilTheQueueClockIsMoved() {
        assertThat(contextJobsClock)
                .as("the context's JobsClock is the fixed test clock (@Primary)")
                .isSameAs(jobsClock);
        assertThat(FIXED.plus(FIRST_RETRY_DELAY)).as("before the wall clock").isBefore(Instant.now());
        UUID retry = plantRetry(TEST_ONLY_KIND, UUID.randomUUID(), 1, FIXED.plus(FIRST_RETRY_DELAY));

        assertThat(drainEmailJobs()).as("at the fixed time").isZero();
        jobsClock.advance(FIRST_RETRY_DELAY.minusSeconds(1));
        assertThat(drainEmailJobs()).as("one second before it is due").isZero();
        assertThat(row(retry))
                .isEqualTo(Map.of("status", "QUEUED", "attempts", 1, "last_error", "IllegalStateException"));

        jobsClock.advance(Duration.ofSeconds(1));
        assertThat(drainEmailJobs()).as("due once the clock is moved").isOne();
        // No handler declares the test-only kind, so the job fails at once: its claim (attempts 2) is the proof.
        assertThat(row(retry)).isEqualTo(Map.of("status", "FAILED", "attempts", 2, "last_error", "NO_HANDLER"));
    }

    // ---- planted rows ----

    /** A {@code QUEUED} row: due at {@code runAfter}; with {@code attempts} of 1 or more it is a retry. */
    private UUID plantQueued(
            UUID department,
            String kind,
            UUID notification,
            Instant runAfter,
            int attempts,
            String lastError,
            String dedupeKey) {
        return plant(department, kind, notification, "QUEUED", attempts, runAfter, null, lastError, null, dedupeKey);
    }

    /** A deferred retry in Serology, as the runner leaves it after a failed first attempt. */
    private UUID plantRetry(String kind, UUID notification, int attempts, Instant runAfter) {
        return plantQueued(SEROLOGY, kind, notification, runAfter, attempts, "IllegalStateException", null);
    }

    /** A {@code RUNNING} row whose lease expires at {@code leaseExpiresAt}. */
    private UUID plantRunning(UUID department, String kind, Instant leaseExpiresAt) {
        return plant(
                department,
                kind,
                UUID.randomUUID(),
                "RUNNING",
                1,
                FIXED.minusSeconds(60),
                leaseExpiresAt,
                null,
                null,
                null);
    }

    /** A {@code DONE} row, finished before the fixed time, with no {@code last_error} (V37). */
    private UUID plantDone(UUID department, String kind, UUID notification) {
        return plant(
                department,
                kind,
                notification,
                "DONE",
                1,
                FIXED.minusSeconds(60),
                null,
                null,
                FIXED.minusSeconds(30),
                null);
    }

    /** A {@code FAILED} row, finished before the fixed time, with its error code. */
    private UUID plantFailed(UUID department, String kind, UUID notification) {
        return plant(
                department,
                kind,
                notification,
                "FAILED",
                5,
                FIXED.minusSeconds(60),
                null,
                "TEST_FAILURE",
                FIXED.minusSeconds(30),
                null);
    }

    private UUID plant(
            UUID department,
            String kind,
            UUID notification,
            String status,
            int attempts,
            Instant runAfter,
            Instant leaseExpiresAt,
            String lastError,
            Instant finishedAt,
            String dedupeKey) {
        UUID id = UuidV7.next();
        String payload = jsonMapper.writeValueAsString(
                Map.of("notificationId", notification.toString(), "marker", PAYLOAD_MARKER));
        jdbc.sql("""
                        INSERT INTO job (id, department_id, kind, payload, dedupe_key, status, attempts, run_after,
                                         lease_token, lease_expires_at, last_error, created_at, finished_at)
                        VALUES (:id, :department, :kind, CAST(:payload AS jsonb), :dedupeKey, :status, :attempts,
                                :runAfter, :token, :leaseExpires, :lastError, :createdAt, :finishedAt)
                        """)
                .param("id", id)
                .param("department", department)
                .param("kind", kind)
                .param("payload", payload)
                .param("dedupeKey", dedupeKey, Types.VARCHAR)
                .param("status", status)
                .param("attempts", attempts)
                .param("runAfter", utcTime(runAfter))
                .param("token", leaseExpiresAt == null ? null : UUID.randomUUID(), Types.OTHER)
                .param("leaseExpires", utcTime(leaseExpiresAt), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("lastError", lastError, Types.VARCHAR)
                .param("createdAt", utcTime(FIXED.minusSeconds(120)))
                .param("finishedAt", utcTime(finishedAt), Types.TIMESTAMP_WITH_TIMEZONE)
                .update();
        return id;
    }

    private static OffsetDateTime utcTime(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private List<String> statuses() {
        return jdbc.sql("SELECT status FROM job").query(String.class).list();
    }

    /** Status, attempts and last error of one job. */
    private Map<String, Object> row(UUID id) {
        return jdbc.sql("SELECT status, attempts, last_error FROM job WHERE id = :id")
                .param("id", id)
                .query()
                .singleRow();
    }

    // ---- the QC alert listener's publications ----

    private String qcPublicationStatus(UUID eventId) {
        return jdbc.sql("""
                        SELECT status FROM event_publication
                         WHERE strpos(serialized_event, :id) > 0 AND listener_id LIKE :listener
                        """)
                .param("id", eventId.toString())
                .param("listener", ALERT_LISTENER)
                .query(String.class)
                .single();
    }

    private String qcPublicationListenerId(UUID eventId) {
        return jdbc.sql("""
                        SELECT listener_id FROM event_publication
                         WHERE strpos(serialized_event, :id) > 0 AND listener_id LIKE :listener
                        """)
                .param("id", eventId.toString())
                .param("listener", ALERT_LISTENER)
                .query(String.class)
                .single();
    }

    /**
     * Pins the assumption of the wait's query ({@code DepartmentIsolationIT}: it waits for the statuses
     * {@code PUBLISHED}, {@code PROCESSING} and {@code RESUBMITTED}): no incomplete publication of the two alert
     * listeners has a NULL status, which the column allows (V1) and the query would never wait for.
     */
    private void assertNoIncompleteAlertPublicationWithoutStatus() {
        long withoutStatus = jdbc.sql("""
                        SELECT count(*) FROM event_publication
                         WHERE listener_id IN (:qc, :cre) AND completion_date IS NULL AND status IS NULL
                        """)
                .param("qc", QC_ALERT_LISTENER_ID)
                .param("cre", CRE_ALERT_LISTENER_ID)
                .query(Long.class)
                .single();
        assertThat(withoutStatus)
                .as("an incomplete alert-listener publication has a NULL status, which the quiescence wait does not"
                        + " see: widen the query of DepartmentIsolationIT.alertDeliveriesInFlight() to wait for it")
                .isZero();
    }

    /**
     * A {@code QUEUED} job of the test-only kind in Serology, inserted on {@code held} and not committed: a late
     * producer's job, visible to others only when {@link #releaseLater} commits. Synthetic payload, as every planted row.
     */
    private UUID insertUncommittedJob(Connection held) throws SQLException {
        UUID id = UuidV7.next();
        String payload = jsonMapper.writeValueAsString(
                Map.of("notificationId", UUID.randomUUID().toString(), "marker", PAYLOAD_MARKER));
        try (PreparedStatement insert = held.prepareStatement("""
                INSERT INTO job (id, department_id, kind, payload, status, attempts, run_after, created_at)
                VALUES (?, ?, ?, CAST(? AS jsonb), 'QUEUED', 0, ?, ?)
                """)) {
            insert.setObject(1, id);
            insert.setObject(2, SEROLOGY);
            insert.setString(3, TEST_ONLY_KIND);
            insert.setString(4, payload);
            insert.setObject(5, utcTime(FIXED));
            insert.setObject(6, utcTime(FIXED.minusSeconds(120)));
            assertThat(insert.executeUpdate()).isOne();
        }
        return id;
    }

    /**
     * Hands {@code held} to a thread of its own, which commits it and closes it after {@link #RELEASE_AFTER}: the third
     * test ends with the lock still held, so its alert delivery is still running when the fourth test's wait begins.
     * The commit releases the lock and makes the late job visible at once; the transaction wrote nothing else (its
     * {@code SELECT ... FOR UPDATE} changed no row), so the delivery runs exactly as after a rollback.
     */
    private static void releaseLater(Connection held) {
        Thread.ofPlatform().daemon().name("queue-isolation-release").start(() -> {
            try (held) {
                Thread.sleep(RELEASE_AFTER);
                held.commit();
                lateJobCommitted = true;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt(); // the connection is closed, which rolls back
            } catch (SQLException failure) {
                // Closing rolls back; the fourth test then finds the late job not committed and fails.
            }
        });
    }
}
